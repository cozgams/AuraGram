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
            items.add(UItem.asHeader("Sign In to AuraGram Cloud"));
            items.add(UItem.asButton(ID_EMAIL_SIGNIN, R.drawable.aura_ic_email, "Sign in with Email").accent());
            items.add(UItem.asButton(ID_EMAIL_SIGNUP, R.drawable.msg_add, "Create Account with Email"));
            items.add(UItem.asButton(ID_GOOGLE_SIGNIN, R.drawable.aura_ic_google, "Continue with Google"));
            items.add(UItem.asShadow("Sign in with Email or Google to store encrypted backups of your 100+ Telegram account sessions and AuraGram settings in your private Firebase Cloud."));
        } else {
            String email = AuraFirebaseCloud.getSignedInEmail(ctx);
            long lastMs = AuraFirebaseCloud.getLastSyncMs(ctx);
            int cloudCount = AuraFirebaseCloud.getLastCloudAccountCount(ctx);
            String lastText = lastMs > 0
                    ? new SimpleDateFormat("MMM d, HH:mm", Locale.US).format(new Date(lastMs))
                    : "Never";

            items.add(UItem.asHeader("Cloud Account"));
            items.add(UItem.asButton(9001, "Signed in as", !TextUtils.isEmpty(email) ? email : "Firebase User"));
            items.add(UItem.asButton(9002, "Last Sync", lastText));
            if (cloudCount >= 0) {
                items.add(UItem.asButton(9003, "Cloud Vault", cloudCount + " account(s)"));
            }
            items.add(UItem.asShadow(null));

            items.add(UItem.asHeader("Encrypted Vault Sync"));
            items.add(UItem.asButton(ID_SYNC_NOW, R.drawable.aura_ic_cloud_upload, busy ? "Syncing..." : "Sync Accounts to Cloud").accent());
            items.add(UItem.asButton(ID_RESTORE_NOW, R.drawable.aura_ic_cloud_download, busy ? "Restoring..." : "Restore Accounts from Cloud"));
            items.add(UItem.asButton(ID_OPEN_VAULT, R.drawable.aura_ic_vault, "Open Account Vault"));
            items.add(UItem.asButtonCheck(ID_AUTO_SYNC, "Auto Sync", "Sync settings automatically.").setChecked(AuraFirebaseCloud.isAutoSyncEnabled(ctx)));
            items.add(UItem.asShadow("Sessions are AES-256 encrypted before upload and locked strictly to your Firebase account. Restored accounts load into Account Vault at 0 MB RAM."));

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
            case ID_SYNC_NOW:
                busy = true;
                listView.adapter.update(true);
                AuraFirebaseCloud.syncAllToCloud(ctx, (ok, msg) -> {
                    busy = false;
                    Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show();
                    if (listView != null && listView.adapter != null) listView.adapter.update(true);
                });
                break;
            case ID_RESTORE_NOW:
                busy = true;
                listView.adapter.update(true);
                AuraFirebaseCloud.restoreAllFromCloud(ctx, (ok, msg) -> {
                    busy = false;
                    Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show();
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

    private void showEmailDialog(boolean isSignUp) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        LinearLayout layout = new LinearLayout(ctx);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(12), AndroidUtilities.dp(20), AndroidUtilities.dp(4));

        EditText emailEdit = new EditText(ctx);
        emailEdit.setHint("Email address");
        emailEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        emailEdit.setSingleLine(true);
        layout.addView(emailEdit);

        EditText passEdit = new EditText(ctx);
        passEdit.setHint("Password (min 6 characters)");
        passEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        passEdit.setSingleLine(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = AndroidUtilities.dp(10);
        layout.addView(passEdit, lp);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(isSignUp ? "Create AuraGram Cloud Account" : "Sign In with Email");
        b.setView(layout);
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
                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show();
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
                        Toast.makeText(getParentActivity(), msg, Toast.LENGTH_LONG).show();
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
