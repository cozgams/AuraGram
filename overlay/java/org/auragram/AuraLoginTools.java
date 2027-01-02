package org.auragram;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Base64;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.zxing.EncodeHintType;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.PasskeysController;
import org.telegram.messenger.R;
import org.telegram.messenger.TelegramQRCodeWriter;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.InputSerializedData;
import org.telegram.tgnet.OutputSerializedData;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.LanguageSelectActivity;
import org.telegram.ui.ProxyListActivity;

import java.util.HashMap;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Nagram-Style Login Power Menu for LoginActivity:
 * - Proxy (global Telegram ProxyListActivity)
 * - Language (LanguageSelectActivity)
 * - Bot Login (real MTProto auth.importBotAuthorization)
 * - QR Login (real MTProto auth.exportLoginToken + DC migration + polling)
 * - Passkey QR (official Telegram PasskeysController + guided fallback)
 * - Custom API (override APP_ID / APP_HASH cleanly in AuraConfig)
 * - Custom Backend (Production / Test DC / Custom Datacenter IP:Port)
 */
public final class AuraLoginTools {

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "AuraLoginTools");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public interface AuthCallback {
        void onAuthSuccess(TLRPC.TL_auth_authorization auth);
    }

    /**
     * Real MTProto TL_auth_importBotAuthorization#67a3ff2c constructor.
     */
    public static class TL_auth_importBotAuthorization extends TLObject {
        public static final int constructor = 0x67a3ff2c;

        public int flags;
        public int api_id;
        public String api_hash;
        public String bot_auth_token;

        @Override
        public TLObject deserializeResponse(InputSerializedData stream, int constructor, boolean exception) {
            return TLRPC.auth_Authorization.TLdeserialize(stream, constructor, exception);
        }

        @Override
        public void serializeToStream(OutputSerializedData stream) {
            stream.writeInt32(constructor);
            stream.writeInt32(flags);
            stream.writeInt32(api_id);
            stream.writeString(api_hash);
            stream.writeString(bot_auth_token);
        }
    }

    private AuraLoginTools() {
    }

    public static void showLoginOptionsMenu(final BaseFragment fragment, View anchor, final int currentAccount, final AuthCallback authCallback) {
        if (fragment == null || anchor == null || fragment.getParentActivity() == null) return;
        final Activity act = fragment.getParentActivity();

        ItemOptions o = ItemOptions.makeOptions(fragment, anchor);
        o.add(R.drawable.aura_ic_general, "Proxy", () -> fragment.presentFragment(new ProxyListActivity()));
        o.add(R.drawable.msg_translate, "Language", () -> fragment.presentFragment(new LanguageSelectActivity()));
        o.add(R.drawable.aura_ic_ai, "Bot Login", () -> showBotLoginDialog(fragment, act, currentAccount, authCallback));
        o.add(R.drawable.aura_ic_qr, "QR Login", () -> showQrLoginDialog(fragment, act, currentAccount, authCallback));
        o.add(R.drawable.aura_ic_qr, "Passkey QR", () -> triggerPasskeyLogin(fragment, act, currentAccount, authCallback));
        o.add(R.drawable.aura_ic_key, "Custom API", () -> showCustomApiDialog(fragment, act));
        o.add(R.drawable.aura_ic_sync, "Custom Backend", () -> showCustomBackendDialog(fragment, act, currentAccount));
        o.setGravity(Gravity.RIGHT).show();
    }

    // ---- 1. Bot Token Login ----
    private static void showBotLoginDialog(final BaseFragment fragment, final Activity act, final int currentAccount, final AuthCallback authCallback) {
        EditText tokenEt = AuraUiHelper.createStyledInput(act, "Bot Token (123456:ABC...)", "", false);
        AlertDialog.Builder b = new AlertDialog.Builder(act);
        b.setTitle("Bot Token Login");
        b.setMessage("Sign in directly with a @BotFather bot token (limited to Telegram bot API account actions).");
        b.setView(AuraUiHelper.wrapDialogField(act, tokenEt));
        b.setPositiveButton("Sign In", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog botDlg = b.create();
        fragment.showDialog(botDlg);
        android.view.View botPos = botDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (botPos != null) {
            botPos.setOnClickListener(v -> {
                String tok = tokenEt.getText() != null ? tokenEt.getText().toString().trim() : "";
                int colon = tok.indexOf(':');
                if (colon <= 0 || colon >= tok.length() - 1) {
                    AuraUiHelper.showErrorBulletin(fragment, "Enter a valid bot token (id:secret)");
                    return;
                }
                botDlg.dismiss();
                AuraUiHelper.showInfoBulletin(fragment, "Authorizing bot token...");
                sendBotAuthRequest(fragment, act, currentAccount, tok, authCallback, true, 0);
            });
        }
    }

    private static boolean isDead(BaseFragment fragment, Activity act) {
        return act == null || act.isFinishing()
                || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())
                || fragment == null || fragment.getParentActivity() == null;
    }

    private static void sendBotAuthRequest(final BaseFragment fragment, final Activity act, final int currentAccount,
                                           final String tok, final AuthCallback authCallback, final boolean allowMigrate, final int dcId) {
        TL_auth_importBotAuthorization req = new TL_auth_importBotAuthorization();
        req.flags = 0;
        req.api_id = BuildVars.APP_ID;
        req.api_hash = BuildVars.APP_HASH;
        req.bot_auth_token = tok;
        int reqFlags = ConnectionsManager.RequestFlagFailOnServerErrors | ConnectionsManager.RequestFlagWithoutLogin;
        org.telegram.tgnet.RequestDelegate delegate = (resp, err) -> AndroidUtilities.runOnUIThread(() -> {
            if (isDead(fragment, act)) return;
            if (err != null) {
                if (allowMigrate && err.text != null && (err.text.startsWith("USER_MIGRATE_")
                        || err.text.startsWith("PHONE_MIGRATE_") || err.text.startsWith("NETWORK_MIGRATE_"))) {
                    try {
                        int dc = Integer.parseInt(err.text.replaceAll("[^0-9]", ""));
                        if (dc >= 1 && dc <= 5) {
                            ConnectionsManager.getInstance(currentAccount).setDefaultDatacenterId(dc);
                            sendBotAuthRequest(fragment, act, currentAccount, tok, authCallback, false, dc);
                            return;
                        }
                    } catch (Throwable ignore) {
                    }
                }
                showErrorDialog(fragment, act, "Bot Login Failed", friendlyLoginError(err, "Could not sign in with this bot token."));
            } else if (resp instanceof TLRPC.TL_auth_authorization) {
                if (authCallback != null) authCallback.onAuthSuccess((TLRPC.TL_auth_authorization) resp);
            } else {
                showErrorDialog(fragment, act, "Bot Login", "Unexpected server response.");
            }
        });
        if (dcId >= 1 && dcId <= 5) {
            ConnectionsManager.getInstance(currentAccount).sendRequest(
                    req, delegate, null, null, reqFlags, dcId, ConnectionsManager.ConnectionTypeGeneric, true);
        } else {
            ConnectionsManager.getInstance(currentAccount).sendRequest(req, delegate, reqFlags);
        }
    }

    private static String friendlyLoginError(TLRPC.TL_error err, String fallback) {
        String txt = (err != null && err.text != null) ? err.text : "";
        if (txt.contains("ACCESS_TOKEN_INVALID")) return "Invalid bot token — copy the exact token from @BotFather.";
        if (txt.contains("TOKEN_INVALID")) return "Invalid login token — please try again.";
        if (txt.contains("AUTH_TOKEN_EXPIRED")) return "QR code expired — refreshing...";
        if (txt.startsWith("FLOOD_WAIT_")) {
            String secs = txt.replaceAll("[^0-9]", "");
            return secs.isEmpty() ? "Too many attempts — wait a moment." : ("Too many attempts — wait " + secs + "s.");
        }
        return fallback;
    }

    // ---- 2. QR Code Login ----
    public static void showQrLoginDialog(final BaseFragment fragment, final Activity act, final int currentAccount, final AuthCallback authCallback) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(12), AndroidUtilities.dp(20), AndroidUtilities.dp(8));

        FrameLayout qrFrame = new FrameLayout(act);
        qrFrame.setBackground(AuraUiHelper.makeRoundedDrawable(Color.WHITE, 0xFFE2E8F0, 16));
        qrFrame.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(12), AndroidUtilities.dp(12), AndroidUtilities.dp(12));
        final ImageView qrIv = new ImageView(act);
        qrIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrFrame.addView(qrIv, LayoutHelper.createFrame(210, 210, Gravity.CENTER));
        box.addView(qrFrame, LayoutHelper.createLinear(234, 234, Gravity.CENTER_HORIZONTAL));

        final TextView statusTv = new TextView(act);
        statusTv.setText("Requesting QR login token from Telegram...");
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        statusTv.setTypeface(AndroidUtilities.bold());
        statusTv.setTextColor(AuraUiHelper.softBlueText());
        statusTv.setGravity(Gravity.CENTER);
        statusTv.setPadding(0, AndroidUtilities.dp(12), 0, AndroidUtilities.dp(4));
        box.addView(statusTv);

        TextView helpTv = new TextView(act);
        helpTv.setText("On another logged-in Telegram app:\nSettings \u2192 Devices \u2192 Link Desktop Device \u2192 Scan QR");
        helpTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        helpTv.setTextColor(AuraUiHelper.textSecondary());
        helpTv.setGravity(Gravity.CENTER);
        box.addView(helpTv);

        final String[] currentLink = new String[]{""};
        final String[] lastRenderedLink = new String[]{""};
        final boolean[] dismissed = new boolean[]{false};
        final Runnable[] pollTask = new Runnable[1];
        final int[] activeReqId = new int[]{0};

        AlertDialog.Builder b = new AlertDialog.Builder(act);
        b.setTitle("QR Code Login");
        b.setView(box);
        b.setNeutralButton("Copy Link", null);
        b.setNegativeButton("Cancel", null);
        final AlertDialog dlg = b.create();
        fragment.showDialog(dlg, false, d -> {
            dismissed[0] = true;
            if (pollTask[0] != null) MAIN.removeCallbacks(pollTask[0]);
            if (activeReqId[0] != 0) {
                try {
                    ConnectionsManager.getInstance(currentAccount).cancelRequest(activeReqId[0], true);
                } catch (Throwable ignore) {
                }
                activeReqId[0] = 0;
            }
        });
        View copyBtn = dlg.getButton(android.content.DialogInterface.BUTTON_NEUTRAL);
        if (copyBtn != null) {
            copyBtn.setOnClickListener(v -> {
                if (!TextUtils.isEmpty(currentLink[0])) {
                    AuraWebAppHelper.copyToClipboard(act, "Telegram QR Login", currentLink[0]);
                    AuraUiHelper.showCopyBulletin(fragment, "Copied tg://login link");
                } else {
                    AuraUiHelper.showInfoBulletin(fragment, "Waiting for QR link...");
                }
            });
        }

        pollTask[0] = new Runnable() {
            @Override
            public void run() {
                if (dismissed[0] || isDead(fragment, act)) return;
                TLRPC.TL_auth_exportLoginToken req = new TLRPC.TL_auth_exportLoginToken();
                req.api_id = BuildVars.APP_ID;
                req.api_hash = BuildVars.APP_HASH;
                for (int s = 0; s < UserConfig.MAX_ACCOUNT_COUNT; s++) {
                    try {
                        UserConfig uc = UserConfig.getInstance(s);
                        if (uc != null && uc.isClientActivated()) {
                            req.except_ids.add(uc.getClientUserId());
                        }
                    } catch (Throwable ignore) {
                    }
                }

                activeReqId[0] = ConnectionsManager.getInstance(currentAccount).sendRequest(req, (resp, err) -> AndroidUtilities.runOnUIThread(() -> {
                    activeReqId[0] = 0;
                    if (dismissed[0] || isDead(fragment, act)) return;
                    if (err != null) {
                        if (err.text != null && err.text.contains("SESSION_PASSWORD_NEEDED")) {
                            dlg.dismiss();
                            show2faPasswordDialog(fragment, act, currentAccount, authCallback);
                        } else {
                            int waitSec = 3;
                            if (err.text != null && err.text.startsWith("FLOOD_WAIT_")) {
                                try {
                                    waitSec = Math.max(3, Math.min(300, Integer.parseInt(err.text.replaceAll("[^0-9]", ""))));
                                } catch (Throwable ignore) {
                                }
                            }
                            statusTv.setTextColor(AuraUiHelper.softRedText());
                            statusTv.setText(friendlyLoginError(err, "Temporary Telegram error") + "\nRetrying in " + waitSec + "s...");
                            MAIN.postDelayed(this, waitSec * 1000L);
                        }
                        return;
                    }
                    if (resp instanceof TLRPC.TL_auth_loginToken) {
                        TLRPC.TL_auth_loginToken lt = (TLRPC.TL_auth_loginToken) resp;
                        String b64 = Base64.encodeToString(lt.token, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
                        String link = "tg://login?token=" + b64;
                        currentLink[0] = link;
                        if (!link.equals(lastRenderedLink[0])) {
                            lastRenderedLink[0] = link;
                            EXEC.execute(() -> {
                                Bitmap bmp = encodeQrBitmap(link);
                                MAIN.post(() -> {
                                    if (!dismissed[0] && !isDead(fragment, act) && bmp != null) {
                                        qrIv.setImageBitmap(bmp);
                                    } else if (bmp != null) {
                                        bmp.recycle();
                                    }
                                });
                            });
                        }
                        int remSec = Math.max(0, lt.expires - ConnectionsManager.getInstance(currentAccount).getCurrentTime());
                        statusTv.setTextColor(AuraUiHelper.softBlueText());
                        statusTv.setText("Waiting for QR scan... (" + remSec + "s)");
                        MAIN.postDelayed(pollTask[0], 2500L);
                    } else if (resp instanceof TLRPC.TL_auth_loginTokenMigrateTo) {
                        TLRPC.TL_auth_loginTokenMigrateTo mig = (TLRPC.TL_auth_loginTokenMigrateTo) resp;
                        statusTv.setText("Scanned! Importing from DC " + mig.dc_id + "...");
                        ConnectionsManager.getInstance(currentAccount).setDefaultDatacenterId(mig.dc_id);
                        TLRPC.TL_auth_importLoginToken imp = new TLRPC.TL_auth_importLoginToken();
                        imp.token = mig.token;
                        activeReqId[0] = ConnectionsManager.getInstance(currentAccount).sendRequest(
                                imp,
                                (r2, e2) -> AndroidUtilities.runOnUIThread(() -> {
                                    activeReqId[0] = 0;
                                    if (dismissed[0] || isDead(fragment, act)) return;
                                    if (e2 != null) {
                                        if (e2.text != null && e2.text.contains("SESSION_PASSWORD_NEEDED")) {
                                            dlg.dismiss();
                                            show2faPasswordDialog(fragment, act, currentAccount, authCallback);
                                        } else {
                                            statusTv.setTextColor(AuraUiHelper.softRedText());
                                            statusTv.setText(friendlyLoginError(e2, "DC import failed") + "\nRefreshing QR in 3s...");
                                            MAIN.postDelayed(pollTask[0], 3000L);
                                        }
                                    } else if (r2 instanceof TLRPC.TL_auth_loginTokenSuccess) {
                                        dlg.dismiss();
                                        TLRPC.TL_auth_loginTokenSuccess ok = (TLRPC.TL_auth_loginTokenSuccess) r2;
                                        if (ok.authorization instanceof TLRPC.TL_auth_authorization && authCallback != null) {
                                            authCallback.onAuthSuccess((TLRPC.TL_auth_authorization) ok.authorization);
                                        }
                                    }
                                }),
                                null, null,
                                ConnectionsManager.RequestFlagFailOnServerErrors | ConnectionsManager.RequestFlagWithoutLogin,
                                mig.dc_id,
                                ConnectionsManager.ConnectionTypeGeneric,
                                true
                        );
                    } else if (resp instanceof TLRPC.TL_auth_loginTokenSuccess) {
                        dlg.dismiss();
                        TLRPC.TL_auth_loginTokenSuccess ok = (TLRPC.TL_auth_loginTokenSuccess) resp;
                        if (ok.authorization instanceof TLRPC.TL_auth_authorization && authCallback != null) {
                            authCallback.onAuthSuccess((TLRPC.TL_auth_authorization) ok.authorization);
                        }
                    }
                }), ConnectionsManager.RequestFlagFailOnServerErrors | ConnectionsManager.RequestFlagWithoutLogin);
            }
        };
        MAIN.post(pollTask[0]);
    }

    private static Bitmap encodeQrBitmap(String link) {
        try {
            HashMap<EncodeHintType, Object> hints = new HashMap<>();
            hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
            hints.put(EncodeHintType.MARGIN, 0);
            TelegramQRCodeWriter writer = new TelegramQRCodeWriter();
            return writer.encode(link, 560, 560, hints, null);
        } catch (Throwable e) {
            return null;
        }
    }

    // ---- 3. Passkey QR / Android Credential Manager ----
    private static void triggerPasskeyLogin(final BaseFragment fragment, final Activity act, final int currentAccount, final AuthCallback authCallback) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            AuraUiHelper.showInfoBulletin(fragment, "Passkey requires Android 9 or newer");
            return;
        }
        AuraUiHelper.showInfoBulletin(fragment, "Opening Passkey selector...");
        try {
            PasskeysController.login(act, currentAccount, true, (userId, authObject, err) -> AndroidUtilities.runOnUIThread(() -> {
                if (isDead(fragment, act)) return;
                if (authObject instanceof TLRPC.TL_auth_authorization && authCallback != null) {
                    authCallback.onAuthSuccess((TLRPC.TL_auth_authorization) authObject);
                    return;
                }
                if (err != null && err.contains("SESSION_PASSWORD_NEEDED")) {
                    show2faPasswordDialog(fragment, act, currentAccount, authCallback);
                    return;
                }
                if (err != null && !"CANCELLED".equals(err)) {
                    AlertDialog.Builder b = new AlertDialog.Builder(act);
                    b.setTitle("Passkey Sign-In");
                    String msg = "AURA_PASSKEY_RESTRICTED".equalsIgnoreCase(err)
                            ? "Google Password Manager restricts passkeys to official Telegram. Use a third-party passkey manager (Bitwarden, KeePassDX, Proton Pass, or 1Password), or sign in via QR Login right now."
                            : ("Passkey returned: " + err + "\n\nYou can sign in via QR Login right now.");
                    b.setMessage(msg);
                    b.setPositiveButton("Use QR Login", (d, w) -> MAIN.post(() -> {
                        if (!isDead(fragment, act)) showQrLoginDialog(fragment, act, currentAccount, authCallback);
                    }));
                    b.setNegativeButton("Close", null);
                    fragment.showDialog(b.create());
                }
            }));
        } catch (Throwable e) {
            showErrorDialog(fragment, act, "Passkey Error", AuraUiHelper.friendlyNetworkError(e, "Could not open Passkey sign-in. Try QR Login instead."));
        }
    }

    // ---- 4. Custom API ID & Hash Override ----
    private static void showCustomApiDialog(final BaseFragment fragment, final Activity act) {
        EditText idEt = AuraUiHelper.createStyledInput(act, "API ID (numeric)", AuraConfig.customApiId > 0 ? String.valueOf(AuraConfig.customApiId) : String.valueOf(BuildVars.APP_ID), false);
        idEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText hashEt = AuraUiHelper.createStyledInput(act, "API Hash (32 hex chars)", !TextUtils.isEmpty(AuraConfig.customApiHash) ? AuraConfig.customApiHash : BuildVars.APP_HASH, false);

        AlertDialog.Builder b = new AlertDialog.Builder(act);
        b.setTitle("Custom Telegram API");
        b.setMessage("Override APP_ID & APP_HASH from my.telegram.org for login & transport.");
        b.setView(AuraUiHelper.wrapDialogField(act, idEt, hashEt));
        b.setNeutralButton("Reset Default", (d, w) -> {
            AuraConfig.setCustomApi(act, 0, "");
            AuraUiHelper.showSuccessBulletin(fragment, "Restored default AuraGram API credentials");
        });
        b.setPositiveButton("Save", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog apiDlg = b.create();
        fragment.showDialog(apiDlg);
        android.view.View apiPos = apiDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (apiPos != null) {
            apiPos.setOnClickListener(v -> {
                int parsedId = 0;
                try { parsedId = Integer.parseInt(idEt.getText().toString().trim()); } catch (Throwable ignore) {}
                String h = hashEt.getText().toString().trim();
                if (parsedId <= 0 || !h.matches("^[0-9a-fA-F]{32}$")) {
                    AuraUiHelper.showErrorBulletin(fragment, "Enter a valid numeric API ID and 32-hex API Hash");
                    return;
                }
                apiDlg.dismiss();
                AuraConfig.setCustomApi(act, parsedId, h);
                AuraUiHelper.showSuccessBulletin(fragment, "Saved Custom API ID " + parsedId + " (restart app to apply)");
            });
        }
    }

    // ---- 5. Custom Backend / Datacenter Switcher ----
    private static void showCustomBackendDialog(final BaseFragment fragment, final Activity act, final int currentAccount) {
        final ConnectionsManager cm = ConnectionsManager.getInstance(currentAccount);
        final boolean isTest = cm.isTestBackend();
        String[] opts = new String[]{
                (!isTest && AuraConfig.customDcId <= 0 ? "\u25CF " : "   ") + "Official Production Servers",
                (isTest ? "\u25CF " : "   ") + "Telegram Test Backend (Test DC · +99966X)",
                (AuraConfig.customDcId > 0 ? "\u25CF " : "   ") + "Custom Datacenter IP & Port..."
        };
        AlertDialog.Builder b = new AlertDialog.Builder(act);
        b.setTitle("Custom Backend");
        b.setItems(opts, (d, which) -> {
            if (which == 0) {
                AuraConfig.setCustomBackendDc(act, 0, "", 443);
                if (isTest) {
                    cm.switchBackend(false);
                } else {
                    cm.updateDcSettings();
                }
                AuraUiHelper.showSuccessBulletin(fragment, "Switched to Production Telegram servers");
            } else if (which == 1) {
                AuraConfig.setCustomBackendDc(act, 0, "", 443);
                if (!isTest) {
                    cm.switchBackend(false);
                }
                AuraUiHelper.showInfoBulletin(fragment, "Switched to Test Backend (+999661/2/3XXXX)");
            } else {
                MAIN.post(() -> {
                    if (!isDead(fragment, act)) showCustomDcEndpointDialog(fragment, act, cm);
                });
            }
        });
        b.setNegativeButton("Cancel", null);
        fragment.showDialog(b.create());
    }

    private static void showCustomDcEndpointDialog(final BaseFragment fragment, final Activity act, final ConnectionsManager cm) {
        EditText dcEt = AuraUiHelper.createStyledInput(act, "Datacenter ID (1..5)", AuraConfig.customDcId > 0 ? String.valueOf(AuraConfig.customDcId) : "2", false);
        dcEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText ipEt = AuraUiHelper.createStyledInput(act, "IP Address (e.g. 149.154.167.40)", AuraConfig.customDcIp, false);
        EditText portEt = AuraUiHelper.createStyledInput(act, "Port (default 443)", String.valueOf(AuraConfig.customDcPort > 0 ? AuraConfig.customDcPort : 443), false);
        portEt.setInputType(InputType.TYPE_CLASS_NUMBER);

        AlertDialog.Builder b = new AlertDialog.Builder(act);
        b.setTitle("Custom Datacenter Endpoint");
        b.setView(AuraUiHelper.wrapDialogField(act, dcEt, ipEt, portEt));
        b.setPositiveButton("Apply", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog dcDlg = b.create();
        fragment.showDialog(dcDlg);
        android.view.View dcPos = dcDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (dcPos != null) {
            dcPos.setOnClickListener(v -> {
                int dcId = 2;
                int port = 443;
                try { dcId = Integer.parseInt(dcEt.getText().toString().trim()); } catch (Throwable ignore) {}
                try { port = Integer.parseInt(portEt.getText().toString().trim()); } catch (Throwable ignore) {}
                String ip = ipEt.getText().toString().trim();
                boolean validIp = !TextUtils.isEmpty(ip) && (android.util.Patterns.IP_ADDRESS.matcher(ip).matches()
                        || ip.matches("^[0-9a-fA-F:]{2,45}$") && ip.contains(":"));
                if (dcId < 1 || dcId > 5 || port < 1 || port > 65535 || !validIp) {
                    AuraUiHelper.showErrorBulletin(fragment, "Enter valid DC ID (1..5), IP address, and port (1..65535)");
                    return;
                }
                dcDlg.dismiss();
                AuraConfig.setCustomBackendDc(act, dcId, ip, port);
                cm.applyDatacenterAddress(dcId, ip, port);
                cm.setDefaultDatacenterId(dcId);
                cm.checkConnection();
                AuraUiHelper.showSuccessBulletin(fragment, String.format(Locale.US, "Applied DC%d -> %s:%d", dcId, ip, port));
            });
        }
    }

    // ---- Shared 2FA Password Prompt (for QR / Passkey accounts with 2FA enabled) ----
    private static void show2faPasswordDialog(final BaseFragment fragment, final Activity act, final int currentAccount, final AuthCallback authCallback) {
        EditText pwEt = AuraUiHelper.createStyledInput(act, "Two-Step Verification Password", "", false);
        pwEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        android.widget.CheckBox showCb = new android.widget.CheckBox(act);
        showCb.setText("Show password");
        showCb.setTextColor(AuraUiHelper.textSecondary());
        showCb.setTextSize(13f);
        showCb.setOnCheckedChangeListener((btn, checked) -> {
            int sel = pwEt.getSelectionEnd();
            pwEt.setInputType(checked
                    ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                    : (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD));
            if (sel >= 0) pwEt.setSelection(Math.min(sel, pwEt.length()));
        });
        android.widget.LinearLayout body = AuraUiHelper.wrapDialogField(act, pwEt);
        body.addView(showCb);
        AlertDialog.Builder b = new AlertDialog.Builder(act);
        b.setTitle("2FA Cloud Password");
        b.setMessage("This account has Two-Step Verification enabled. Enter your password to finish login.");
        b.setView(body);
        b.setPositiveButton("Verify", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog pwDlg = b.create();
        fragment.showDialog(pwDlg);
        android.view.View pwPos = pwDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (pwPos != null) {
            pwPos.setOnClickListener(v -> {
                final String pw = pwEt.getText().toString();
                if (TextUtils.isEmpty(pw)) {
                    AuraUiHelper.showInfoBulletin(fragment, "Enter your 2FA password first");
                    return;
                }
                pwDlg.dismiss();
                AuraUiHelper.showInfoBulletin(fragment, "Verifying 2FA password...");
                EXEC.execute(() -> {
                    java.util.concurrent.atomic.AtomicReference<String> errRef = new java.util.concurrent.atomic.AtomicReference<>("");
                    TLRPC.TL_auth_authorization auth = AuraRemoteLogin.check2faPasswordSync(currentAccount, pw, errRef);
                    if (auth != null && authCallback == null) {
                        AuraRemoteLogin.finalizeAuthorization(act.getApplicationContext(), currentAccount, auth);
                    }
                    MAIN.post(() -> {
                        if (isDead(fragment, act)) return;
                        if (auth != null) {
                            if (authCallback != null) {
                                authCallback.onAuthSuccess(auth);
                            }
                        } else {
                            String err = errRef.get();
                            AlertDialog.Builder eb = new AlertDialog.Builder(act);
                            eb.setTitle("2FA Failed");
                            eb.setMessage(!TextUtils.isEmpty(err) ? err : "2FA verification failed");
                            eb.setPositiveButton("Try Again", (ed, ew) -> MAIN.post(() -> {
                                if (!isDead(fragment, act)) show2faPasswordDialog(fragment, act, currentAccount, authCallback);
                            }));
                            eb.setNegativeButton("Cancel", null);
                            fragment.showDialog(eb.create());
                        }
                    });
                });
            });
        }
    }

    private static void showErrorDialog(BaseFragment fragment, Activity act, String title, String msg) {
        if (isDead(fragment, act)) return;
        AlertDialog.Builder b = new AlertDialog.Builder(act);
        b.setTitle(title);
        b.setMessage(!TextUtils.isEmpty(msg) ? msg : "Unknown error");
        b.setPositiveButton("OK", null);
        fragment.showDialog(b.create());
    }
}
