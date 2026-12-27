package org.auragram;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import org.telegram.messenger.BuildVars;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.SRPHelper;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_account;
import org.telegram.ui.ActionBar.INavigationLayout;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.MainTabsActivity;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 100% Real Native MTProto Remote Telegram Login Engine (v19):
 * Lets Antigravity, OpenCode, or Claude remotely log in Telegram accounts on AuraGram via:
 *   1. tg_login_status            (inspect slots 0 & 1 + Vault count)
 *   2. tg_login_send_code         (real TL_auth_sendCode + automatic PHONE_MIGRATE_X DC switch)
 *   3. tg_login_verify_code       (real TL_auth_signIn -> saves UserConfig + Vault + opens Home)
 *   4. tg_login_2fa_password      (real TL_account.getPassword + SRPHelper + TL_auth_checkPassword)
 *   5. aura_vault_prepare_new_slot (parks active slot to 0 MB Vault to open a fresh login slot)
 */
public final class AuraRemoteLogin {

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object AUTH_LOCK = new Object();
    private static volatile int pending2faSlot = -1;
    private static volatile int pendingLoginSlot = -1;
    private static final AtomicIntegerArray pendingDcBySlot = new AtomicIntegerArray(2);

    private AuraRemoteLogin() {
    }

    public static String getLoginStatus(Context ctx) {
        AuraConfig.ensureLoaded();
        StringBuilder sb = new StringBuilder();
        int maxSlots = Math.max(1, Math.min(2, AuraConfig.maxActiveSlots));
        sb.append("Max Active Slots: ").append(maxSlots).append("\n");
        for (int slot = 0; slot < Math.min(maxSlots, UserConfig.MAX_ACCOUNT_COUNT); slot++) {
            UserConfig uc = UserConfig.getInstance(slot);
            if (uc != null && uc.isClientActivated() && uc.getCurrentUser() != null) {
                TLRPC.User u = uc.getCurrentUser();
                String name = ((u.first_name != null ? u.first_name : "") + " " + (u.last_name != null ? u.last_name : "")).trim();
                sb.append("Slot ").append(slot).append(": LOGGED IN -> ")
                        .append(name)
                        .append(TextUtils.isEmpty(u.username) ? "" : (" (@" + u.username + ")"))
                        .append(" [id=").append(u.id).append("]")
                        .append(slot == UserConfig.selectedAccount ? " *ACTIVE*" : "")
                        .append("\n");
            } else {
                sb.append("Slot ").append(slot).append(": EMPTY (ready for remote login)\n");
            }
        }
        List<AuraVaultManager.AccountRecord> vault = AuraVaultManager.loadAccounts(ctx);
        sb.append("Vault Accounts Total: ").append(vault.size()).append("\n");
        sb.append("Firebase Cloud: ").append(AuraFirebaseCloud.isSignedIn(ctx) ? ("Signed in (" + AuraFirebaseCloud.getSignedInEmail(ctx) + ")") : "Not signed in");
        return sb.toString().trim();
    }

    private static int resolveTargetSlot(int requestedSlot, boolean requireEmpty) {
        if (requestedSlot >= 0 && requestedSlot < Math.min(2, AuraConfig.maxActiveSlots)) {
            if (!requireEmpty || !UserConfig.getInstance(requestedSlot).isClientActivated()) {
                return requestedSlot;
            }
            return -1;
        }
        if (requireEmpty) {
            for (int s = 0; s < Math.min(2, AuraConfig.maxActiveSlots); s++) {
                if (!UserConfig.getInstance(s).isClientActivated()) return s;
            }
            return -1;
        }
        return Math.max(0, Math.min(1, UserConfig.selectedAccount));
    }

    private static final class RpcResult {
        TLObject response;
        TLRPC.TL_error error;
        boolean timedOut;
    }

    private static RpcResult sendAuthRpc(int slot, TLObject req, int timeoutSec, int dcId) {
        RpcResult out = new RpcResult();
        CountDownLatch latch = new CountDownLatch(1);
        int flags = ConnectionsManager.RequestFlagFailOnServerErrors | ConnectionsManager.RequestFlagWithoutLogin;
        ConnectionsManager cm = ConnectionsManager.getInstance(slot);
        try {
            cm.setAppPaused(false, false);
            cm.resumeNetworkMaybe();
        } catch (Throwable ignore) {
        }
        final int reqId;
        if (dcId > 0) {
            reqId = cm.sendRequest(
                    req,
                    (response, error) -> {
                        out.response = response;
                        out.error = error;
                        latch.countDown();
                    },
                    null,
                    null,
                    flags,
                    dcId,
                    ConnectionsManager.ConnectionTypeGeneric,
                    true
            );
        } else {
            reqId = cm.sendRequest(req, (response, error) -> {
                out.response = response;
                out.error = error;
                latch.countDown();
            }, flags);
        }
        try {
            if (!latch.await(timeoutSec, TimeUnit.SECONDS)) {
                out.timedOut = true;
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            out.timedOut = true;
        }
        if (out.timedOut && reqId > 0) {
            try {
                cm.cancelRequest(reqId, true);
            } catch (Throwable ignore) {
            }
        }
        return out;
    }

    private static RpcResult sendAuthRpcWithMigrate(int slot, TLObject req, int timeoutSec) {
        return sendAuthRpcWithMigrate(slot, req, timeoutSec, true);
    }

    private static RpcResult sendAuthRpcWithMigrate(int slot, TLObject req, int timeoutSec, boolean usePendingDc) {
        int startDc = (usePendingDc && slot >= 0 && slot < pendingDcBySlot.length()) ? pendingDcBySlot.get(slot) : 0;
        RpcResult res = sendAuthRpc(slot, req, timeoutSec, startDc);
        for (int hop = 0; hop < 2; hop++) {
            if (res.error != null && !TextUtils.isEmpty(res.error.text)
                    && (res.error.text.startsWith("PHONE_MIGRATE_")
                    || res.error.text.startsWith("NETWORK_MIGRATE_")
                    || res.error.text.startsWith("USER_MIGRATE_"))) {
                try {
                    int dc = Integer.parseInt(res.error.text.replaceAll("[^0-9]", ""));
                    if (dc >= 1 && dc <= 5) {
                        if (slot >= 0 && slot < pendingDcBySlot.length()) pendingDcBySlot.set(slot, dc);
                        ConnectionsManager.getInstance(slot).setDefaultDatacenterId(dc);
                        res = sendAuthRpc(slot, req, timeoutSec, dc);
                        continue;
                    }
                } catch (Throwable ignore) {
                }
            }
            break;
        }
        return res;
    }

    private static String normalizePhone(String phoneRaw) {
        if (TextUtils.isEmpty(phoneRaw)) return "";
        String digits = phoneRaw.replaceAll("[^0-9]", "");
        return digits.length() >= 7 ? ("+" + digits) : "";
    }

    public static String sendLoginCode(Context ctx, String phoneRaw, int requestedSlot) {
        synchronized (AUTH_LOCK) {
            AuraConfig.ensureLoaded();
            if (TextUtils.isEmpty(phoneRaw)) {
                return "ERROR: phoneNumber is required (international format, e.g. +15551234567).";
            }
            int slot = resolveTargetSlot(requestedSlot, true);
            if (slot < 0) {
                return "ERROR: All active slots (" + AuraConfig.maxActiveSlots + ") are currently logged in. Call aura_vault_prepare_new_slot first to move an active account safely to the sleeping Vault (0 MB RAM).";
            }
            String phone = normalizePhone(phoneRaw);
            if (TextUtils.isEmpty(phone)) {
                return "ERROR: Invalid phone number (include country code, e.g. +15551234567).";
            }
            pendingLoginSlot = slot;
            if (pending2faSlot == slot) pending2faSlot = -1;
            if (slot >= 0 && slot < pendingDcBySlot.length()) pendingDcBySlot.set(slot, 0);

        TLRPC.TL_auth_sendCode req = new TLRPC.TL_auth_sendCode();
        req.phone_number = phone;
        req.api_id = BuildVars.APP_ID;
        req.api_hash = BuildVars.APP_HASH;
        req.settings = new TLRPC.TL_codeSettings();

        RpcResult res = sendAuthRpcWithMigrate(slot, req, 15);

        if (res.timedOut) {
            return "ERROR: Timed out contacting Telegram servers (15s). Check phone internet connection.";
        }
        if (res.error != null) {
            return "TELEGRAM_ERROR (" + res.error.code + "): " + res.error.text;
        }
        if (res.response instanceof TLRPC.TL_auth_sentCodeSuccess) {
            TLRPC.TL_auth_sentCodeSuccess scs = (TLRPC.TL_auth_sentCodeSuccess) res.response;
            if (scs.authorization instanceof TLRPC.TL_auth_authorization) {
                return finalizeAuthorization(ctx, slot, (TLRPC.TL_auth_authorization) scs.authorization);
            }
        }
        if (res.response instanceof TLRPC.auth_SentCode) {
            TLRPC.auth_SentCode sc = (TLRPC.auth_SentCode) res.response;
            String delivery = sc.type != null ? sc.type.getClass().getSimpleName() : "Unknown";
            return "CODE_SENT\n"
                    + "slot: " + slot + "\n"
                    + "phoneNumber: " + phone + "\n"
                    + "phoneCodeHash: " + sc.phone_code_hash + "\n"
                    + "deliveryType: " + delivery + "\n"
                    + "timeoutSec: " + sc.timeout + "\n"
                    + "Next step: Ask the user for the OTP code and call tg_login_verify_code with phoneNumber, phoneCodeHash, code, and slot=" + slot + ".";
        }
        return "ERROR: Unexpected Telegram response: " + (res.response != null ? res.response.getClass().getSimpleName() : "null");
        }
    }

    public static String verifyLoginCode(Context ctx, String phoneRaw, String phoneCodeHash, String code, int requestedSlot) {
        synchronized (AUTH_LOCK) {
        AuraConfig.ensureLoaded();
        if (TextUtils.isEmpty(phoneRaw) || TextUtils.isEmpty(phoneCodeHash) || TextUtils.isEmpty(code)) {
            return "ERROR: phoneNumber, phoneCodeHash, and code are all required.";
        }
        int effReqSlot = (requestedSlot < 0 && pendingLoginSlot >= 0) ? pendingLoginSlot : requestedSlot;
        int slot = resolveTargetSlot(effReqSlot, true);
        if (slot < 0) {
            return "ERROR: Requested or all active slot(s) are already logged in. Call aura_vault_prepare_new_slot first so you don't overwrite an active account.";
        }

        String phone = normalizePhone(phoneRaw);
        if (TextUtils.isEmpty(phone)) {
            return "ERROR: Invalid phone number (include country code, e.g. +15551234567).";
        }
        String cleanCode = code.replaceAll("[\\s-]+", "").trim();
        if (TextUtils.isEmpty(cleanCode)) {
            return "ERROR: OTP code is empty.";
        }

        TLRPC.TL_auth_signIn req = new TLRPC.TL_auth_signIn();
        req.flags = 1; // FLAG_0 -> phone_code present
        req.phone_number = phone;
        req.phone_code_hash = phoneCodeHash.trim();
        req.phone_code = cleanCode;

        RpcResult res = sendAuthRpcWithMigrate(slot, req, 15);
        if (res.timedOut) {
            return "ERROR: Timed out verifying login code with Telegram (15s).";
        }
        if (res.error != null) {
            if ("SESSION_PASSWORD_NEEDED".equals(res.error.text)) {
                pending2faSlot = slot;
                String hint = fetch2faHint(slot);
                return "2FA_PASSWORD_REQUIRED\n"
                        + "slot: " + slot + "\n"
                        + "hint: " + hint + "\n"
                        + "Next step: Call tg_login_2fa_password with password and slot=" + slot + ".";
            }
            return "TELEGRAM_ERROR (" + res.error.code + "): " + res.error.text;
        }
        if (res.response instanceof TLRPC.TL_auth_authorization) {
            pending2faSlot = -1;
            pendingLoginSlot = -1;
            if (slot >= 0 && slot < pendingDcBySlot.length()) pendingDcBySlot.set(slot, 0);
            return finalizeAuthorization(ctx, slot, (TLRPC.TL_auth_authorization) res.response);
        }
        if (res.response instanceof TLRPC.TL_auth_authorizationSignUpRequired) {
            return "ERROR: This phone number is not registered on Telegram yet (sign-up required).";
        }
        return "ERROR: Unexpected Telegram response: " + (res.response != null ? res.response.getClass().getSimpleName() : "null");
        }
    }

    private static String fetch2faHint(int slot) {
        RpcResult pwRes = sendAuthRpcWithMigrate(slot, new TL_account.getPassword(), 10);
        if (pwRes.response instanceof TL_account.Password) {
            String h = ((TL_account.Password) pwRes.response).hint;
            return TextUtils.isEmpty(h) ? "(no hint set)" : h;
        }
        return "(unavailable)";
    }

    public static TLRPC.TL_auth_authorization check2faPasswordSync(int slot, String password, AtomicReference<String> errorOut) {
        return check2faPasswordSync(slot, password, errorOut, false);
    }

    private static TLRPC.TL_auth_authorization check2faPasswordSync(int slot, String password, AtomicReference<String> errorOut, boolean usePendingDc) {
        if (TextUtils.isEmpty(password)) {
            if (errorOut != null) errorOut.set("ERROR: 2FA cloud password is required.");
            return null;
        }
        int safeSlot = Math.max(0, Math.min(1, slot >= 0 ? slot : 0));
        RpcResult pwRes = sendAuthRpcWithMigrate(safeSlot, new TL_account.getPassword(), 15, usePendingDc);
        if (pwRes.timedOut) {
            if (errorOut != null) errorOut.set("ERROR: Timed out fetching 2FA SRP parameters.");
            return null;
        }
        if (pwRes.error != null) {
            if (errorOut != null) errorOut.set("TELEGRAM_ERROR (" + pwRes.error.code + "): " + pwRes.error.text);
            return null;
        }
        if (!(pwRes.response instanceof TL_account.Password)) {
            if (errorOut != null) errorOut.set("ERROR: Unexpected getPassword response.");
            return null;
        }

        TL_account.Password pwInfo = (TL_account.Password) pwRes.response;
        if (!(pwInfo.current_algo instanceof TLRPC.TL_passwordKdfAlgoSHA256SHA256PBKDF2HMACSHA512iter100000SHA256ModPow)) {
            if (errorOut != null) errorOut.set("ERROR: Unsupported 2FA KDF algorithm.");
            return null;
        }
        TLRPC.TL_passwordKdfAlgoSHA256SHA256PBKDF2HMACSHA512iter100000SHA256ModPow algo =
                (TLRPC.TL_passwordKdfAlgoSHA256SHA256PBKDF2HMACSHA512iter100000SHA256ModPow) pwInfo.current_algo;
        byte[] pwBytes = password.getBytes(StandardCharsets.UTF_8);
        byte[] xBytes = SRPHelper.getX(pwBytes, algo);
        TLRPC.TL_inputCheckPasswordSRP srp = SRPHelper.startCheck(xBytes, pwInfo.srp_id, pwInfo.srp_B, algo);
        if (srp == null) {
            if (errorOut != null) errorOut.set("ERROR: Failed to compute Telegram 2FA SRP proof.");
            return null;
        }

        TLRPC.TL_auth_checkPassword checkReq = new TLRPC.TL_auth_checkPassword();
        checkReq.password = srp;
        RpcResult authRes = sendAuthRpcWithMigrate(safeSlot, checkReq, 15, usePendingDc);
        if (authRes.timedOut) {
            if (errorOut != null) errorOut.set("ERROR: Timed out verifying 2FA password.");
            return null;
        }
        if (authRes.error != null) {
            if (errorOut != null) errorOut.set("TELEGRAM_ERROR (" + authRes.error.code + "): " + authRes.error.text);
            return null;
        }
        if (authRes.response instanceof TLRPC.TL_auth_authorization) {
            return (TLRPC.TL_auth_authorization) authRes.response;
        }
        if (errorOut != null) {
            errorOut.set("ERROR: Unexpected 2FA response: " + (authRes.response != null ? authRes.response.getClass().getSimpleName() : "null"));
        }
        return null;
    }

    public static String submit2faPassword(Context ctx, String password, int requestedSlot) {
        synchronized (AUTH_LOCK) {
            AuraConfig.ensureLoaded();
            int candidate = requestedSlot >= 0 ? requestedSlot : (pending2faSlot >= 0 ? pending2faSlot : -1);
            int slot = resolveTargetSlot(candidate, true);
            if (slot < 0) {
                return "ERROR: Target slot is already logged in or unavailable for 2FA.";
            }
            boolean usePendingDc = (slot == pending2faSlot);
            AtomicReference<String> errRef = new AtomicReference<>("");
            TLRPC.TL_auth_authorization auth = check2faPasswordSync(slot, password, errRef, usePendingDc);
            if (auth != null) {
                pending2faSlot = -1;
                pendingLoginSlot = -1;
                if (slot >= 0 && slot < pendingDcBySlot.length()) pendingDcBySlot.set(slot, 0);
                return finalizeAuthorization(ctx, slot, auth);
            }
            String err = errRef.get();
            return !TextUtils.isEmpty(err) ? err : "ERROR: 2FA verification failed.";
        }
    }

    static String finalizeAuthorization(Context ctx, int slot, TLRPC.TL_auth_authorization auth) {
        if (auth == null || auth.user == null) {
            return "ERROR: Empty user in Telegram authorization.";
        }
        pendingLoginSlot = -1;
        pending2faSlot = -1;
        if (slot >= 0 && slot < pendingDcBySlot.length()) pendingDcBySlot.set(slot, 0);
        TLRPC.User user = auth.user;
        AtomicReference<String> errRef = new AtomicReference<>("");
        CountDownLatch uiLatch = new CountDownLatch(1);
        MAIN.post(() -> {
            try {
                ConnectionsManager.getInstance(slot).setUserId(user.id);
                UserConfig uc = UserConfig.getInstance(slot);
                uc.clearConfig();
                MessagesController.getInstance(slot).cleanup();
                uc.syncContacts = !AuraConfig.disableAutoContactSync;
                uc.setCurrentUser(user);
                uc.saveConfig(true);
                MessagesStorage.getInstance(slot).cleanup(true);
                ArrayList<TLRPC.User> users = new ArrayList<>();
                users.add(user);
                MessagesStorage.getInstance(slot).putUsersAndChats(users, null, true, true);
                MessagesController.getInstance(slot).putUser(user, false);
                MessagesController.getInstance(slot).loadAppConfig();
                int prevSelected = UserConfig.selectedAccount;
                if (LaunchActivity.instance != null && !LaunchActivity.instance.isFinishing()
                        && (android.os.Build.VERSION.SDK_INT < 17 || !LaunchActivity.instance.isDestroyed())) {
                    if (prevSelected != slot) {
                        LaunchActivity.instance.switchToAccount(slot, true);
                    } else {
                        UserConfig.selectedAccount = slot;
                        UserConfig.getInstance(0).saveConfig(false);
                        INavigationLayout nav = LaunchActivity.instance.getActionBarLayout();
                        if (nav != null) {
                            nav.removeAllFragments();
                            MainTabsActivity mta = new MainTabsActivity();
                            mta.prepareDialogsActivity(new Bundle());
                            nav.addFragmentToStack(mta, INavigationLayout.FORCE_ATTACH_VIEW_AS_FIRST);
                            nav.rebuildFragments(INavigationLayout.REBUILD_FLAG_REBUILD_LAST);
                        }
                    }
                    ConnectionsManager.getInstance(slot).setAppPaused(false, false);
                } else {
                    UserConfig.selectedAccount = slot;
                    UserConfig.getInstance(0).saveConfig(false);
                }
                AuraVaultManager.syncActiveSlotsFromLive(ctx);
                NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.mainUserInfoChanged);
                NotificationCenter.getInstance(slot).postNotificationName(NotificationCenter.mainUserInfoChanged);
            } catch (Throwable e) {
                errRef.set(e.getMessage() != null ? e.getMessage() : "Unknown UI init error");
            } finally {
                uiLatch.countDown();
            }
        });
        boolean uiDone = false;
        try {
            uiDone = uiLatch.await(8, TimeUnit.SECONDS);
        } catch (InterruptedException ignore) {
            Thread.currentThread().interrupt();
        }
        String name = ((user.first_name != null ? user.first_name : "") + " " + (user.last_name != null ? user.last_name : "")).trim();
        String out = "LOGIN_SUCCESS\n"
                + "slot: " + slot + "\n"
                + "name: " + name + "\n"
                + "username: " + (TextUtils.isEmpty(user.username) ? "(none)" : "@" + user.username) + "\n"
                + "userId: " + user.id + "\n"
                + "Vault synced automatically.";
        if (!uiDone) {
            out += "\nNote: UI finalization timed out after 8s (session saved).";
        }
        if (!TextUtils.isEmpty(errRef.get())) {
            out += "\nNote: " + errRef.get();
        }
        return out;
    }

    public static String prepareNewSlot(Context ctx, String label, String group, int requestedSlot) {
        AuraConfig.ensureLoaded();
        LaunchActivity inst = LaunchActivity.instance;
        if (inst == null || inst.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && inst.isDestroyed())) {
            return "ERROR: Open AuraGram in foreground once before parking an active slot to Vault.";
        }
        int maxSlots = Math.min(2, Math.max(1, AuraConfig.maxActiveSlots));
        if (requestedSlot >= maxSlots) {
            return "ERROR: Requested slot " + requestedSlot + " is out of range (maxActiveSlots=" + maxSlots + ").";
        }
        int rawSlot = requestedSlot >= 0 ? requestedSlot : AuraVaultManager.pickTargetSlot(ctx);
        final int targetSlot = (rawSlot < 0 || rawSlot >= maxSlots) ? 0 : rawSlot;
        if (!UserConfig.getInstance(targetSlot).isClientActivated()) {
            return "Slot " + targetSlot + " is already empty and ready for tg_login_send_code.";
        }
        MAIN.postDelayed(() -> {
            LaunchActivity act = LaunchActivity.instance;
            if (act != null && !act.isFinishing() && (android.os.Build.VERSION.SDK_INT < 17 || !act.isDestroyed())) {
                AuraRemoteControl.markResumeAfterSwapIfRunning(ctx);
                AuraVaultManager.requestAddNewAccount(act, targetSlot, label, group);
            }
        }, 1200L);
        return "Triggered atomic Vault park on slot " + targetSlot + ". Wait 4 seconds, then call tg_login_status to confirm the slot is empty and ready for tg_login_send_code.";
    }
}
