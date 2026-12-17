package org.auragram;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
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
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;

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

    private boolean busy = false;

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
            items.add(UItem.asButton(ID_EMAIL_SIGNIN, R.drawable.aura_ic_email, "Sign in with Email").accent());
            items.add(UItem.asButton(ID_EMAIL_SIGNUP, R.drawable.msg_add, "Create Account with Email"));
            items.add(UItem.asButton(ID_GOOGLE_SIGNIN, R.drawable.aura_ic_google, "Continue with Google"));
            items.add(UItem.asButton(ID_FORGOT_PW, R.drawable.msg_retry, "Forgot Password? Reset by Email"));
            items.add(UItem.asHeader("Unlimited Free Backup (Saved Messages)"));
            items.add(UItem.asButton(ID_SAVED_BACKUP, R.drawable.aura_ic_cloud_upload, busy ? "Backing up..." : "Backup AI to Saved Messages", "Free · AES-256").accent());
            items.add(UItem.asButton(ID_SAVED_RESTORE, R.drawable.aura_ic_cloud_download, busy ? "Restoring..." : "Restore from Saved Messages", "Decrypt"));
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
            items.add(UItem.asButton(9001, R.drawable.aura_ic_email, "Account", !TextUtils.isEmpty(email) ? email : "Firebase User"));
            items.add(UItem.asButton(9002, R.drawable.aura_ic_timer, "Last Sync", lastText));
            if (cloudCount >= 0) {
                items.add(UItem.asButton(9003, R.drawable.aura_ic_vault, "Cloud Vault", cloudCount + " saved"));
            }
            items.add(UItem.asShadow(AuraFirebaseCloud.getLastBackupSummary(ctx)));

            items.add(UItem.asHeader("Encrypted Vault Sync"));
            items.add(UItem.asButton(ID_SYNC_NOW, R.drawable.aura_ic_cloud_upload, busy ? "Syncing..." : "Sync Accounts to Cloud").accent());
            items.add(UItem.asButton(ID_RESTORE_NOW, R.drawable.aura_ic_cloud_download, busy ? "Restoring..." : "Restore Accounts from Cloud"));
            items.add(UItem.asButton(ID_OPEN_VAULT, R.drawable.aura_ic_vault, "Open Account Vault"));
            items.add(UItem.asShadow("Sessions are AES-256 encrypted before upload and load into Account Vault at 0 MB RAM."));

            items.add(UItem.asHeader("Sync Preferences"));
            items.add(UItem.asButtonCheck(ID_AUTO_SYNC, "Auto Sync", "Sync settings automatically.").setChecked(AuraFirebaseCloud.isAutoSyncEnabled(ctx)));
            items.add(UItem.asButtonCheck(ID_AUTO_VAULT_BACKUP, "Auto-Backup Vault (24h Wi-Fi)", "Daily encrypted vault & AI backup.").setChecked(AuraFirebaseCloud.isAutoVaultBackupEnabled(ctx)));
            items.add(UItem.asButtonCheck(ID_AUTO_BACKUP_CHARGING, "Only While Charging", "Wait for charger before daily backup.").setChecked(AuraFirebaseCloud.isAutoBackupChargingOnly(ctx)));
            items.add(UItem.asShadow("Daily vault backups run on unmetered Wi-Fi via Android JobScheduler at 0 MB idle RAM."));

            items.add(UItem.asHeader("Unlimited Free Backup (Saved Messages)"));
            items.add(UItem.asButton(ID_SAVED_BACKUP, R.drawable.aura_ic_cloud_upload, busy ? "Backing up..." : "Backup AI to Saved Messages", "Free · AES-256").accent());
            items.add(UItem.asButton(ID_SAVED_RESTORE, R.drawable.aura_ic_cloud_download, busy ? "Restoring..." : "Restore from Saved Messages", "Decrypt"));
            items.add(UItem.asShadow("Stores AES-256 encrypted AI keys, MCPs, skills & memory directly in your Telegram Saved Messages (unlimited storage, $0)."));

            items.add(UItem.asButton(ID_SIGN_OUT, R.drawable.msg_leave, "Sign Out of AuraGram Cloud").red());
            items.add(UItem.asShadow(null));
        }
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        Context ctx = getParentActivity();
        if (ctx == null || busy) return;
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
                busy = true;
                listView.adapter.update(true);
                AuraFirebaseCloud.syncAllToCloud(ctx, (ok, msg) -> {
                    busy = false;
                    Context act = getParentActivity();
                    if (act != null) Toast.makeText(act, msg, Toast.LENGTH_LONG).show();
                    if (listView != null && listView.adapter != null) listView.adapter.update(true);
                });
                break;
            case ID_RESTORE_NOW:
                busy = true;
                listView.adapter.update(true);
                AuraFirebaseCloud.restoreAllFromCloud(ctx, (ok, msg) -> {
                    busy = false;
                    Context act = getParentActivity();
                    if (act != null) Toast.makeText(act, msg, Toast.LENGTH_LONG).show();
                    if (listView != null && listView.adapter != null) listView.adapter.update(true);
                });
                break;
            case ID_OPEN_VAULT:
                presentFragment(new AuraAccountVaultActivity());
                break;
            case ID_AUTO_SYNC:
                AuraFirebaseCloud.setAutoSyncEnabled(ctx, !AuraFirebaseCloud.isAutoSyncEnabled(ctx));
                listView.adapter.update(true);
                break;
            case ID_AUTO_VAULT_BACKUP: {
                boolean next = !AuraFirebaseCloud.isAutoVaultBackupEnabled(ctx);
                AuraFirebaseCloud.setAutoVaultBackupEnabled(ctx, next);
                Toast.makeText(ctx, next ? "24h Wi-Fi Auto-Backup scheduled" : "Auto-Backup disabled", Toast.LENGTH_SHORT).show();
                listView.adapter.update(true);
                break;
            }
            case ID_AUTO_BACKUP_CHARGING:
                AuraFirebaseCloud.setAutoBackupChargingOnly(ctx, !AuraFirebaseCloud.isAutoBackupChargingOnly(ctx));
                listView.adapter.update(true);
                break;
            case ID_SAVED_BACKUP:
                showSavedBackupDialog(ctx, false);
                break;
            case ID_SAVED_RESTORE:
                showSavedBackupDialog(ctx, true);
                break;
            case ID_SIGN_OUT:
                AuraFirebaseCloud.signOut(ctx);
                try {
                    GoogleSignIn.getClient(ctx, GoogleSignInOptions.DEFAULT_SIGN_IN).signOut();
                } catch (Throwable ignore) {
                }
                Toast.makeText(ctx, "Signed out of AuraGram Cloud", Toast.LENGTH_SHORT).show();
                listView.adapter.update(true);
                break;
        }
    }

    private void showSavedBackupDialog(Context ctx, boolean isRestore) {
        EditText passEdit = AuraUiHelper.createStyledInput(ctx, "Optional passphrase (blank = current Telegram account key)", "", false);
        passEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(isRestore ? "Restore from Saved Messages" : "Backup AI to Saved Messages");
        b.setView(AuraUiHelper.wrapDialogField(ctx, passEdit));
        b.setPositiveButton(isRestore ? "Restore" : "Backup Now", (d, w) -> {
            String pw = passEdit.getText().toString();
            busy = true;
            if (listView != null && listView.adapter != null) listView.adapter.update(true);
            AuraFirebaseCloud.CloudCallback cb = (ok, msg) -> {
                busy = false;
                Context act = getParentActivity();
                if (act != null) Toast.makeText(act, msg, Toast.LENGTH_LONG).show();
                if (listView != null && listView.adapter != null) listView.adapter.update(true);
            };
            if (isRestore) AuraFirebaseCloud.restoreFromSavedMessages(ctx, pw, cb);
            else AuraFirebaseCloud.backupToSavedMessages(ctx, pw, cb);
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void showForgotPasswordDialog(Context ctx) {
        EditText emailEdit = AuraUiHelper.createStyledInput(ctx, "Account email address", "", false);
        emailEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Reset Cloud Password");
        b.setView(AuraUiHelper.wrapDialogField(ctx, emailEdit));
        b.setPositiveButton("Send Reset Link", (d, w) -> {
            String em = emailEdit.getText().toString().trim();
            AuraFirebaseCloud.sendPasswordResetEmail(ctx, em, (ok, msg) -> {
                Context act = getParentActivity();
                if (act != null) Toast.makeText(act, msg, Toast.LENGTH_LONG).show();
            });
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void showEmailDialog(boolean isSignUp) {
        Context ctx = getParentActivity();
        if (ctx == null) return;

        EditText emailEdit = AuraUiHelper.createStyledInput(ctx, "Email address", "", false);
        emailEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);

        EditText passEdit = AuraUiHelper.createStyledInput(ctx, "Password (min 6 characters)", "", false);
        passEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(isSignUp ? "Create AuraGram Cloud Account" : "Sign In with Email");
        b.setView(AuraUiHelper.wrapDialogField(ctx, emailEdit, passEdit));
        b.setPositiveButton(isSignUp ? "Create Account" : "Sign In", (d, w) -> {
            String em = emailEdit.getText().toString().trim();
            String pw = passEdit.getText().toString();
            if (TextUtils.isEmpty(em) || pw.length() < 6) {
                Toast.makeText(ctx, "Enter a valid email and 6+ character password", Toast.LENGTH_SHORT).show();
                return;
            }
            busy = true;
            listView.adapter.update(true);
            AuraFirebaseCloud.CloudCallback cb = (ok, msg) -> {
                busy = false;
                Context act = getParentActivity();
                if (act != null) Toast.makeText(act, msg, Toast.LENGTH_LONG).show();
                if (listView != null && listView.adapter != null) listView.adapter.update(true);
            };
            if (isSignUp) AuraFirebaseCloud.signUpWithEmail(ctx, em, pw, cb);
            else AuraFirebaseCloud.signInWithEmail(ctx, em, pw, cb);
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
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
            try {
                Task<GoogleSignInAccount> task = GoogleSignIn.getSignedInAccountFromIntent(data);
                GoogleSignInAccount account = task.getResult(ApiException.class);
                if (account != null && !TextUtils.isEmpty(account.getIdToken())) {
                    busy = true;
                    listView.adapter.update(true);
                    AuraFirebaseCloud.signInWithGoogleIdToken(getParentActivity(), account.getIdToken(), (ok, msg) -> {
                        busy = false;
                        Context act = getParentActivity();
                        if (act != null) Toast.makeText(act, msg, Toast.LENGTH_LONG).show();
                        if (listView != null && listView.adapter != null) listView.adapter.update(true);
                    });
                }
            } catch (ApiException e) {
                int code = e.getStatusCode();
                String detail = code == 12501 ? "Google Sign-In cancelled" : ("Google Sign-In failed (code " + code + "). You can use Email Sign-In.");
                Toast.makeText(getParentActivity(), detail, Toast.LENGTH_LONG).show();
            } catch (Throwable e) {
                Toast.makeText(getParentActivity(), "Google Sign-In unavailable. Use Email Sign-In.", Toast.LENGTH_SHORT).show();
            }
        }
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
