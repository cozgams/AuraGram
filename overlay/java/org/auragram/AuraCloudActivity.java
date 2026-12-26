package org.auragram;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import com.google.android.gms.auth.api.signin.GoogleSignIn;
import com.google.android.gms.auth.api.signin.GoogleSignInAccount;
import com.google.android.gms.auth.api.signin.GoogleSignInClient;
import com.google.android.gms.auth.api.signin.GoogleSignInOptions;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.tasks.Task;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.IconBackgroundColors;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;

/**
 * AuraGram Cloud Account (Firebase Auth Email/Password + Google Sign-In)
 * & Encrypted Firestore Sync for 100+ Telegram Account Sessions + Settings.
 * Built on official Telegram 13.4.6 UniversalFragment with floating glass header & rounded cards.
 */
public class AuraCloudActivity extends AuraBaseFragment {

    private static final int RC_GOOGLE_SIGN_IN = 9412;

    private static final int ID_EMAIL_SIGNIN = 1;
    private static final int ID_EMAIL_SIGNUP = 2;
    private static final int ID_GOOGLE_SIGNIN = 3;
    private static final int ID_SYNC_NOW = 4;
    private static final int ID_RESTORE_NOW = 5;
    private static final int ID_OPEN_VAULT = 8;
    private static final int ID_AUTO_SYNC = 6;
    private static final int ID_SIGN_OUT = 7;
    private static final int ID_FORGOT_PW = 9;
    private static final int ID_AUTO_VAULT_BACKUP = 10;
    private static final int ID_AUTO_BACKUP_CHARGING = 11;
    private static final int ID_SAVED_BACKUP = 12;
    private static final int ID_SAVED_RESTORE = 13;

    private int busyActionId = 0;

    private void safeUpdateList() {
        if (!isFinished && listView != null && listView.adapter != null) {
            listView.adapter.update(true);
        }
    }

    private void showToastSafe(boolean ok, String msg) {
        if (!TextUtils.isEmpty(msg)) {
            if (ok) {
                AuraUiHelper.showSuccessBulletin(this, msg);
            } else {
                AuraUiHelper.showErrorBulletin(this, msg);
            }
        }
    }

    @Override
    protected CharSequence getTitle() {
        return "AuraGram Cloud";
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        boolean signedIn = AuraFirebaseCloud.isSignedIn(ctx);

        if (!signedIn) {
            items.add(UItem.asCustomShadow(AuraUiHelper.createStatusHeroCard(
                    ctx, R.drawable.aura_ic_cloud, 0xFF42A5F5, 0xFF1569CF,
                    "Encrypted Cloud Vault", "AES-256", AuraUiHelper.softBlueBg(), AuraUiHelper.softBlueText(),
                    "Back up 100+ Telegram sessions, settings & AI keys."
            )));
            items.add(UItem.asHeader("Sign In"));
            items.add(AuraUiHelper.colorRow(ID_EMAIL_SIGNIN, IconBackgroundColors.BLUE, R.drawable.aura_ic_email, busyActionId == ID_EMAIL_SIGNIN ? "Signing in..." : "Sign in with Email").accent());
            items.add(AuraUiHelper.colorRow(ID_EMAIL_SIGNUP, IconBackgroundColors.GREEN, R.drawable.msg_add, busyActionId == ID_EMAIL_SIGNUP ? "Creating account..." : "Create Account with Email"));
            items.add(AuraUiHelper.colorRow(ID_GOOGLE_SIGNIN, IconBackgroundColors.RED, R.drawable.aura_ic_google, busyActionId == ID_GOOGLE_SIGNIN ? "Signing in..." : "Continue with Google"));
            items.add(AuraUiHelper.colorRow(ID_FORGOT_PW, IconBackgroundColors.ORANGE, R.drawable.msg_retry, "Forgot Password? Reset by Email"));
            items.add(UItem.asShadow(null));
            items.add(UItem.asHeader("Unlimited Free Backup (Saved Messages)"));
            items.add(AuraUiHelper.colorRow(ID_SAVED_BACKUP, IconBackgroundColors.CYAN, R.drawable.aura_ic_cloud_upload, busyActionId == ID_SAVED_BACKUP ? "Backing up..." : "Backup to Saved Messages", "Free").accent());
            items.add(AuraUiHelper.colorRow(ID_SAVED_RESTORE, IconBackgroundColors.PURPLE, R.drawable.aura_ic_cloud_download, busyActionId == ID_SAVED_RESTORE ? "Restoring..." : "Restore Saved Messages", "Decrypt"));
            items.add(UItem.asShadow("Encrypted backups lock your sessions strictly to your private Firebase account, or save AI keys, MCPs & skills to Telegram Saved Messages ($0 unlimited)."));
        } else {
            String email = AuraFirebaseCloud.getSignedInEmail(ctx);
            long lastMs = AuraFirebaseCloud.getLastSyncMs(ctx);
            int cloudCount = AuraFirebaseCloud.getLastCloudAccountCount(ctx);
            String lastText = lastMs > 0
                    ? new SimpleDateFormat("MMM d, HH:mm", Locale.US).format(new Date(lastMs))
                    : "Never";

            items.add(UItem.asCustomShadow(AuraUiHelper.createStatusHeroCard(
                    ctx, R.drawable.aura_ic_cloud, 0xFF22C55E, 0xFF15803D,
                    "Cloud Connected", cloudCount >= 0 ? (cloudCount + " saved") : "Active", AuraUiHelper.softGreenBg(), AuraUiHelper.softGreenText(),
                    !TextUtils.isEmpty(email) ? email : "Firebase Account"
            )));

            items.add(UItem.asHeader("Cloud Account"));
            items.add(AuraUiHelper.colorRow(9001, IconBackgroundColors.BLUE, R.drawable.aura_ic_email, "Account", !TextUtils.isEmpty(email) ? email : "Firebase User"));
            items.add(AuraUiHelper.colorRow(9002, IconBackgroundColors.ORANGE, R.drawable.aura_ic_timer, "Last Sync", lastText));
            if (cloudCount >= 0) {
                items.add(AuraUiHelper.colorRow(9003, IconBackgroundColors.CYAN, R.drawable.aura_ic_vault, "Cloud Vault", cloudCount + " saved"));
            }
            items.add(UItem.asShadow(AuraFirebaseCloud.getLastBackupSummary(ctx)));

            items.add(UItem.asHeader("Encrypted Vault Sync"));
            items.add(AuraUiHelper.colorRow(ID_SYNC_NOW, IconBackgroundColors.BLUE, R.drawable.aura_ic_cloud_upload, busyActionId == ID_SYNC_NOW ? "Syncing..." : "Sync Accounts to Cloud").accent());
            items.add(AuraUiHelper.colorRow(ID_RESTORE_NOW, IconBackgroundColors.GREEN, R.drawable.aura_ic_cloud_download, busyActionId == ID_RESTORE_NOW ? "Restoring..." : "Restore Accounts from Cloud"));
            items.add(AuraUiHelper.colorRow(9010, IconBackgroundColors.PURPLE, R.drawable.msg_folders, busyActionId == 9010 ? "Backing up workspace..." : "Backup Workspace Files"));
            items.add(AuraUiHelper.colorRow(9011, IconBackgroundColors.ORANGE, R.drawable.msg_download, busyActionId == 9011 ? "Restoring workspace..." : "Restore Workspace Files"));
            items.add(AuraUiHelper.colorRow(ID_OPEN_VAULT, IconBackgroundColors.CYAN, R.drawable.aura_ic_vault, "Open Account Vault"));
            items.add(UItem.asShadow("Sessions are AES-256 encrypted before upload and load into Account Vault at 0 MB RAM."));

            items.add(UItem.asHeader("Sync Preferences"));
            items.add(UItem.asButtonCheck(ID_AUTO_SYNC, "Auto Sync", "Sync settings automatically.").setChecked(AuraFirebaseCloud.isAutoSyncEnabled(ctx)));
            items.add(UItem.asButtonCheck(ID_AUTO_VAULT_BACKUP, "Auto-Backup Vault (24h Wi-Fi)", "Daily encrypted vault & AI backup.").setChecked(AuraFirebaseCloud.isAutoVaultBackupEnabled(ctx)));
            items.add(UItem.asButtonCheck(ID_AUTO_BACKUP_CHARGING, "Only While Charging", "Wait for charger before daily backup.").setChecked(AuraFirebaseCloud.isAutoBackupChargingOnly(ctx)));
            items.add(UItem.asShadow("Daily vault backups run on unmetered Wi-Fi via Android JobScheduler at 0 MB idle RAM."));

            items.add(UItem.asHeader("Unlimited Free Backup (Saved Messages)"));
            items.add(AuraUiHelper.colorRow(ID_SAVED_BACKUP, IconBackgroundColors.CYAN, R.drawable.aura_ic_cloud_upload, busyActionId == ID_SAVED_BACKUP ? "Backing up..." : "Backup to Saved Messages", "Free").accent());
            items.add(AuraUiHelper.colorRow(ID_SAVED_RESTORE, IconBackgroundColors.PURPLE, R.drawable.aura_ic_cloud_download, busyActionId == ID_SAVED_RESTORE ? "Restoring..." : "Restore Saved Messages", "Decrypt"));
            items.add(UItem.asShadow("Stores AES-256 encrypted AI keys, MCPs, skills & memory directly in your Telegram Saved Messages (unlimited storage, $0)."));

            items.add(AuraUiHelper.colorRow(ID_SIGN_OUT, IconBackgroundColors.RED, R.drawable.msg_leave, "Sign Out of AuraGram Cloud").red());
            items.add(UItem.asShadow(null));
        }
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        Context ctx = getParentActivity();
        if (ctx == null || busyActionId != 0) return;
        final Context appCtx = ctx.getApplicationContext();
        switch (item.id) {
            case ID_EMAIL_SIGNIN:
                showEmailDialog(false);
                break;
            case ID_EMAIL_SIGNUP:
                showEmailDialog(true);
                break;
            case ID_GOOGLE_SIGNIN:
                startGoogleSignIn();
                break;
            case ID_FORGOT_PW:
                showForgotPasswordDialog(ctx);
                break;
            case ID_SYNC_NOW:
                busyActionId = ID_SYNC_NOW;
                safeUpdateList();
                AuraFirebaseCloud.syncAllToCloud(ctx, (ok, msg) -> {
                    busyActionId = 0;
                    showToastSafe(ok, msg);
                    safeUpdateList();
                });
                break;
            case ID_RESTORE_NOW:
                busyActionId = ID_RESTORE_NOW;
                safeUpdateList();
                AuraFirebaseCloud.restoreAllFromCloud(ctx, (ok, msg) -> {
                    busyActionId = 0;
                    showToastSafe(ok, msg);
                    safeUpdateList();
                });
                break;
            case ID_OPEN_VAULT:
                presentFragment(new AuraAccountVaultActivity());
                break;
            case ID_AUTO_SYNC:
                AuraFirebaseCloud.setAutoSyncEnabled(ctx, !AuraFirebaseCloud.isAutoSyncEnabled(ctx));
                safeUpdateList();
                break;
            case ID_AUTO_VAULT_BACKUP: {
                boolean next = !AuraFirebaseCloud.isAutoVaultBackupEnabled(ctx);
                AuraFirebaseCloud.setAutoVaultBackupEnabled(ctx, next);
                AuraUiHelper.showInfoBulletin(this, next ? "24h Wi-Fi Auto-Backup scheduled" : "Auto-Backup disabled");
                safeUpdateList();
                break;
            }
            case ID_AUTO_BACKUP_CHARGING:
                AuraFirebaseCloud.setAutoBackupChargingOnly(ctx, !AuraFirebaseCloud.isAutoBackupChargingOnly(ctx));
                safeUpdateList();
                break;
            case ID_SAVED_BACKUP:
                showSavedBackupDialog(ctx, false);
                break;
            case ID_SAVED_RESTORE:
                showSavedBackupDialog(ctx, true);
                break;
            case 9010:
                busyActionId = 9010;
                safeUpdateList();
                AuraFirebaseCloud.syncWorkspaceFilesToCloud(ctx, (ok, msg) -> {
                    busyActionId = 0;
                    showToastSafe(ok, msg);
                    safeUpdateList();
                });
                break;
            case 9011:
                busyActionId = 9011;
                safeUpdateList();
                AuraFirebaseCloud.restoreWorkspaceFilesFromCloud(ctx, (ok, msg) -> {
                    busyActionId = 0;
                    showToastSafe(ok, msg);
                    safeUpdateList();
                });
                break;
            case ID_SIGN_OUT: {
                AlertDialog.Builder sb = new AlertDialog.Builder(ctx);
                sb.setTitle("Sign Out of AuraGram Cloud?");
                sb.setMessage("Your cloud backups remain safe. Auto-backup will pause until you sign in again.");
                sb.setPositiveButton("Sign Out", (d, w) -> {
                    AuraFirebaseCloud.signOut(ctx);
                    try {
                        GoogleSignIn.getClient(ctx, GoogleSignInOptions.DEFAULT_SIGN_IN).signOut();
                    } catch (Throwable ignore) {
                    }
                    AuraUiHelper.showInfoBulletin(this, "Signed out of AuraGram Cloud");
                    safeUpdateList();
                });
                sb.setNegativeButton("Cancel", null);
                showDialog(sb.create());
                break;
            }
        }
    }

    private CheckBox makeShowPassToggle(Context ctx, final EditText... edits) {
        CheckBox cb = new CheckBox(ctx);
        cb.setText("Show characters");
        cb.setTextColor(AuraUiHelper.textSecondary());
        cb.setTextSize(13f);
        cb.setOnCheckedChangeListener((btn, checked) -> {
            int type = checked
                    ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                    : (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            for (EditText e : edits) {
                if (e == null) continue;
                int sel = e.getSelectionEnd();
                e.setInputType(type);
                if (sel >= 0) e.setSelection(Math.min(sel, e.length()));
            }
        });
        return cb;
    }

    private void showSavedBackupDialog(Context ctx, boolean isRestore) {
        final Context appCtx = ctx.getApplicationContext();
        EditText passEdit = AuraUiHelper.createStyledInput(ctx, "Optional passphrase (optional)", "", false);
        passEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText confirmEdit = !isRestore
                ? AuraUiHelper.createStyledInput(ctx, "Confirm passphrase", "", false)
                : null;
        if (confirmEdit != null) {
            confirmEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        LinearLayout body = confirmEdit != null
                ? AuraUiHelper.wrapDialogField(ctx, passEdit, confirmEdit)
                : AuraUiHelper.wrapDialogField(ctx, passEdit);
        body.addView(makeShowPassToggle(ctx, passEdit, confirmEdit),
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(isRestore ? "Restore Saved Messages" : "Backup to Saved Messages");
        b.setSubtitle("Leave blank to encrypt with your current Telegram account UID key.");
        b.setView(body);
        b.setPositiveButton(isRestore ? "Restore" : "Backup Now", null);
        b.setNegativeButton("Cancel", null);
        final AlertDialog dlg = b.create();
        showDialog(dlg);
        View posBtn = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
        if (posBtn != null) {
            posBtn.setOnClickListener(v -> {
                String pw = passEdit.getText().toString();
                if (confirmEdit != null) {
                    String pw2 = confirmEdit.getText().toString();
                    if (!TextUtils.equals(pw.trim(), pw2.trim())) {
                        AuraUiHelper.showErrorBulletin(this, "Passphrases do not match");
                        return;
                    }
                }
                dlg.dismiss();
                busyActionId = isRestore ? ID_SAVED_RESTORE : ID_SAVED_BACKUP;
                safeUpdateList();
                AuraFirebaseCloud.CloudCallback cb = (ok, msg) -> {
                    busyActionId = 0;
                    showToastSafe(ok, msg);
                    safeUpdateList();
                };
                if (isRestore) AuraFirebaseCloud.restoreFromSavedMessages(ctx, pw, cb);
                else AuraFirebaseCloud.backupToSavedMessages(ctx, pw, cb);
            });
        }
    }

    private void showForgotPasswordDialog(Context ctx) {
        EditText emailEdit = AuraUiHelper.createStyledInput(ctx, "Account email address", "", false);
        emailEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Reset Cloud Password");
        b.setSubtitle("We will email a password reset link to your Firebase account address.");
        b.setView(AuraUiHelper.wrapDialogField(ctx, emailEdit));
        b.setPositiveButton("Send Reset Link", null);
        b.setNegativeButton("Cancel", null);
        final AlertDialog dlg = b.create();
        showDialog(dlg);
        View posBtn = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
        if (posBtn != null) {
            posBtn.setOnClickListener(v -> {
                String em = emailEdit.getText().toString().trim();
                if (TextUtils.isEmpty(em) || !em.contains("@") || !em.contains(".")) {
                    AuraUiHelper.showErrorBulletin(this, "Enter a valid email address");
                    return;
                }
                dlg.dismiss();
                AuraFirebaseCloud.sendPasswordResetEmail(ctx, em, (ok, msg) -> showToastSafe(ok, msg));
            });
        }
    }

    private void showEmailDialog(boolean isSignUp) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        final Context appCtx = ctx.getApplicationContext();

        EditText emailEdit = AuraUiHelper.createStyledInput(ctx, "Email address", "", false);
        emailEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);

        EditText passEdit = AuraUiHelper.createStyledInput(ctx, "Password (min 6 characters)", "", false);
        passEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);

        LinearLayout body = AuraUiHelper.wrapDialogField(ctx, emailEdit, passEdit);
        body.addView(makeShowPassToggle(ctx, passEdit),
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(isSignUp ? "Create AuraGram Cloud Account" : "Sign In with Email");
        b.setSubtitle("AES-256 encrypted Firebase sync for 100+ Vault accounts & AI settings.");
        b.setView(body);
        b.setPositiveButton(isSignUp ? "Create Account" : "Sign In", null);
        b.setNegativeButton("Cancel", null);
        final AlertDialog dlg = b.create();
        showDialog(dlg);
        View posBtn = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
        if (posBtn != null) {
            posBtn.setOnClickListener(v -> {
                String em = emailEdit.getText().toString().trim();
                String pw = passEdit.getText().toString();
                if (TextUtils.isEmpty(em) || !em.contains("@") || pw.length() < 6) {
                    AuraUiHelper.showErrorBulletin(this, "Enter a valid email and 6+ character password");
                    return;
                }
                dlg.dismiss();
                busyActionId = isSignUp ? ID_EMAIL_SIGNUP : ID_EMAIL_SIGNIN;
                safeUpdateList();
                AuraFirebaseCloud.CloudCallback cb = (ok, msg) -> {
                    busyActionId = 0;
                    showToastSafe(ok, msg);
                    safeUpdateList();
                };
                if (isSignUp) AuraFirebaseCloud.signUpWithEmail(ctx, em, pw, cb);
                else AuraFirebaseCloud.signInWithEmail(ctx, em, pw, cb);
            });
        }
    }

    private void startGoogleSignIn() {
        Activity act = getParentActivity();
        if (act == null) return;
        try {
            int webClientIdRes = act.getResources().getIdentifier("default_web_client_id", "string", act.getPackageName());
            if (webClientIdRes == 0) {
                Toast.makeText(act, "Enable Google provider in Firebase Console (aaa-aura) to activate Google Sign-In, or use Email Sign-In right now.", Toast.LENGTH_LONG).show();
                return;
            }
            String webClientId = act.getString(webClientIdRes);
            GoogleSignInOptions gso = new GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                    .requestIdToken(webClientId)
                    .requestEmail()
                    .build();
            GoogleSignInClient client = GoogleSignIn.getClient(act, gso);
            startActivityForResult(client.getSignInIntent(), RC_GOOGLE_SIGN_IN);
        } catch (Throwable e) {
            Toast.makeText(act, "Google Sign-In unavailable on this device. Use Email Sign-In.", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        if (requestCode == RC_GOOGLE_SIGN_IN && getParentActivity() != null) {
            final Activity act = getParentActivity();
            if (act == null || act.isFinishing()) return;
            try {
                Task<GoogleSignInAccount> task = GoogleSignIn.getSignedInAccountFromIntent(data);
                GoogleSignInAccount account = task.getResult(ApiException.class);
                if (account != null && !TextUtils.isEmpty(account.getIdToken())) {
                    busyActionId = ID_GOOGLE_SIGNIN;
                    safeUpdateList();
                    AuraFirebaseCloud.signInWithGoogleIdToken(act, account.getIdToken(), (ok, msg) -> {
                        busyActionId = 0;
                        showToastSafe(ok, msg);
                        safeUpdateList();
                    });
                } else {
                    Toast.makeText(act, "Google Sign-In did not return an ID token. Use Email Sign-In.", Toast.LENGTH_LONG).show();
                }
            } catch (ApiException e) {
                int code = e.getStatusCode();
                String detail = code == 12501 ? "Google Sign-In cancelled" : ("Google Sign-In failed (code " + code + "). You can use Email Sign-In.");
                Toast.makeText(act, detail, Toast.LENGTH_LONG).show();
            } catch (Throwable e) {
                Toast.makeText(act, "Google Sign-In unavailable. Use Email Sign-In.", Toast.LENGTH_SHORT).show();
            }
        }
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
