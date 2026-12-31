package org.auragram;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Environment;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.FileProvider;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.IconBackgroundColors;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * AuraGram Settings Hub — flagship Telegram 13.4.6 / Nekogram-grade design:
 * - Frosted floating glass header + top-right Cloud Sync menu
 * - Centered geometric AuraGram prism emblem + version
 * - Crisp custom 24dp monochrome outline icons on native rounded cards
 */
public class AuraSettingsActivity extends AuraBaseFragment {

    private static final int MENU_BACKUP = 10;
    private static final int RC_IMPORT_ZIP = 9511;

    private static final int ID_GENERAL = 1;
    private static final int ID_AI_SETTINGS = 11;
    private static final int ID_VAULT = 2;
    private static final int ID_CACHE = 3;
    private static final int ID_PRIVACY_PERF = 4;
    private static final int ID_CLOUD = 8;
    private static final int ID_EXPORT_ALL = 5;
    private static final int ID_IMPORT_SESSIONS = 6;
    private static final int ID_DIAGNOSTICS = 12;
    private static final int ID_CHECK_UPDATES = 9;
    private static final int ID_SOURCE_CODE = 7;
    private static final ExecutorService IO_EXEC = Executors.newSingleThreadExecutor(AuraUiHelper.daemonFactory("AuraSettingsIo"));

    private View headerView;
    private TextView brandTitleTv;
    private TextView brandVerTv;
    private TextView statsPill;

    @Override
    public View createView(Context context) {
        View v = super.createView(context);

        if (simpleActionBar != null) {
            simpleActionBar.setTitle("");
            simpleActionBar.createMenu().addItem(MENU_BACKUP, R.drawable.aura_ic_cloud);
            simpleActionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
                @Override
                public void onItemClick(int id) {
                    if (id == -1) {
                        finishFragment();
                    } else if (id == MENU_BACKUP) {
                        View anchor = simpleActionBar.createMenu().getItem(MENU_BACKUP);
                        showCloudBackupMenu(anchor != null ? anchor : simpleActionBar);
                    }
                }
            });
        }

        headerView = buildBrandHeader(context);
        if (listView.adapter != null) {
            safeUpdateList(false);
        }
        return v;
    }

    private View buildBrandHeader(Context ctx) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);
        wrap.setPadding(0, AndroidUtilities.dp(10), 0, AndroidUtilities.dp(18));

        FrameLayout iconCard = new FrameLayout(ctx);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF65CAFF, 0xFF2991F2, 0xFF1569CF}
        );
        bg.setCornerRadius(AndroidUtilities.dp(20));
        iconCard.setBackground(bg);
        iconCard.setClipToOutline(true);
        iconCard.setElevation(AndroidUtilities.dp(4));

        ImageView fg = new ImageView(ctx);
        fg.setImageResource(R.drawable.auragram_icon_foreground);
        fg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iconCard.addView(fg, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        wrap.addView(iconCard, LayoutHelper.createLinear(78, 78, Gravity.CENTER_HORIZONTAL));

        brandTitleTv = new TextView(ctx);
        brandTitleTv.setText("AuraGram");
        brandTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 22);
        brandTitleTv.setTypeface(AndroidUtilities.bold());
        brandTitleTv.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        brandTitleTv.setGravity(Gravity.CENTER);
        brandTitleTv.setPadding(0, AndroidUtilities.dp(12), 0, AndroidUtilities.dp(2));
        wrap.addView(brandTitleTv, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));

        brandVerTv = new TextView(ctx);
        brandVerTv.setText(AuraConfig.getVersionSummary());
        brandVerTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        brandVerTv.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        brandVerTv.setGravity(Gravity.CENTER);
        wrap.addView(brandVerTv, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));

        statsPill = new TextView(ctx);
        statsPill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        statsPill.setTypeface(AndroidUtilities.bold());
        statsPill.setTextColor(AuraUiHelper.softBlueText());
        statsPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 11));
        statsPill.setPadding(AndroidUtilities.dp(11), AndroidUtilities.dp(4), AndroidUtilities.dp(11), AndroidUtilities.dp(4));
        statsPill.setText("RAM: " + AuraCacheManager.formatDeviceRam(ctx));
        wrap.addView(statsPill, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 8, 0, 0));

        return wrap;
    }

    @Override
    protected CharSequence getTitle() {
        return "";
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        if (brandTitleTv != null) {
            brandTitleTv.setTextColor(AuraUiHelper.textPrimary());
        }
        if (brandVerTv != null) {
            brandVerTv.setTextColor(AuraUiHelper.textSecondary());
        }
        if (statsPill != null) {
            statsPill.setTextColor(AuraUiHelper.softBlueText());
            statsPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 11));
        }
        if (headerView != null) {
            items.add(UItem.asCustomShadow(headerView));
        }

        Context ctx = getParentActivity();
        int totalAccounts = ctx != null ? AuraVaultManager.loadAccounts(ctx).size() : 0;
        if (ctx != null && statsPill != null) {
            statsPill.setText((totalAccounts == 1 ? "1 account" : (totalAccounts + " accounts")) + " · RAM " + AuraCacheManager.formatDeviceRam(ctx));
            statsPill.setTextColor(AuraUiHelper.softBlueText());
            statsPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 11));
        }

        // Card 1: Core categories with native Telegram gradient squircles
        items.add(AuraUiHelper.colorRow(ID_GENERAL, IconBackgroundColors.BLUE, R.drawable.aura_ic_general, "General"));
        int aiKeys = ctx != null ? AuraAiKeyRouter.getEnabledCount(ctx) : 0;
        items.add(AuraUiHelper.colorRow(ID_AI_SETTINGS, IconBackgroundColors.PURPLE, R.drawable.aura_ic_ai, "Aura AI", aiKeys > 0 ? (aiKeys + " key(s)") : "Free AI"));
        items.add(AuraUiHelper.colorRow(ID_VAULT, IconBackgroundColors.CYAN, R.drawable.aura_ic_vault, "Account Vault", totalAccounts == 1 ? "1 account" : (totalAccounts + " accounts")));
        items.add(AuraUiHelper.colorRow(ID_CACHE, IconBackgroundColors.ORANGE, R.drawable.msg_clear, "Cache & Auto-Clean", AuraConfig.globalCacheLimitMb > 0 ? AuraConfig.globalCacheLimitMb + " MB" : "Off"));
        items.add(AuraUiHelper.colorRow(9055, IconBackgroundColors.BLUE_LIGHT, R.drawable.aura_ic_globe, "Mini App Hub", "Keep-Alive"));
        items.add(AuraUiHelper.colorRow(ID_PRIVACY_PERF, IconBackgroundColors.GREEN, R.drawable.msg_secret, "Privacy & Performance"));
        items.add(UItem.asShadow(null));

        // Card 2: Cloud Backup, Local ZIP, Updates & Source
        String cloudStatus = (ctx != null && AuraFirebaseCloud.isSignedIn(ctx)) ? "Connected" : "Email / Google";
        items.add(AuraUiHelper.colorRow(ID_CLOUD, IconBackgroundColors.BLUE_DEEP, R.drawable.aura_ic_cloud, "AuraGram Cloud", cloudStatus));
        items.add(AuraUiHelper.colorRow(ID_EXPORT_ALL, IconBackgroundColors.BLUE_ALT, R.drawable.aura_ic_cloud_upload, "Export All Sessions", "ZIP"));
        items.add(AuraUiHelper.colorRow(ID_IMPORT_SESSIONS, IconBackgroundColors.BLUE_LIGHT, R.drawable.aura_ic_cloud_download, "Import Sessions", "Restore"));
        items.add(AuraUiHelper.colorRow(ID_DIAGNOSTICS, IconBackgroundColors.CYAN, R.drawable.aura_ic_monitor, "System Diagnostics", ctx != null ? AuraCacheManager.formatDeviceFreeStorage(ctx) : "Health"));
        items.add(AuraUiHelper.colorRow(ID_CHECK_UPDATES, IconBackgroundColors.GREEN, R.drawable.msg_download, "Check for Updates", "Check"));
        items.add(AuraUiHelper.colorRow(ID_SOURCE_CODE, IconBackgroundColors.GRAY, R.drawable.msg_link2, "Open Source", "GitHub"));
        items.add(UItem.asShadow(null));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        switch (item.id) {
            case ID_GENERAL:
                presentFragment(new AuraGeneralSettingsActivity());
                break;
            case ID_AI_SETTINGS:
                presentFragment(new AuraAiSettingsActivity());
                break;
            case ID_VAULT:
                presentFragment(new AuraAccountVaultActivity());
                break;
            case ID_CACHE:
                presentFragment(new AuraCacheManagerActivity());
                break;
            case 9055:
                presentFragment(new AuraMiniAppsActivity());
                break;
            case ID_PRIVACY_PERF:
                presentFragment(new AuraPrivacyPerfActivity());
                break;
            case ID_CLOUD:
                presentFragment(new AuraCloudActivity());
                break;
            case ID_EXPORT_ALL:
                runExportAll(ctx);
                break;
            case ID_IMPORT_SESSIONS:
                runImportPicker(ctx);
                break;
            case ID_DIAGNOSTICS:
                presentFragment(new AuraSystemDiagnosticsActivity());
                break;
            case ID_CHECK_UPDATES:
                AuraUpdateChecker.checkForUpdates(this);
                break;
            case ID_SOURCE_CODE:
                Browser.openUrl(ctx, "https://github.com/cozgams/AuraGram");
                break;
        }
    }

    private void showCloudBackupMenu(View anchor) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        boolean signedIn = AuraFirebaseCloud.isSignedIn(ctx);
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        if (signedIn) {
            o.add(R.drawable.aura_ic_cloud_upload, "Sync to Cloud", "Upload encrypted vault & settings", () -> {
                AuraUiHelper.showInfoBulletin(this, "Syncing to encrypted Cloud...");
                AuraFirebaseCloud.syncAllToCloud(ctx, (ok, msg) -> {
                    if (isFinished || getParentActivity() == null) return;
                    if (ok) AuraUiHelper.showSuccessBulletin(this, msg);
                    else AuraUiHelper.showErrorBulletin(this, msg);
                });
            });
            o.add(R.drawable.aura_ic_cloud_download, "Restore from Cloud", "Restore accounts & settings", () -> {
                AuraUiHelper.showInfoBulletin(this, "Restoring from encrypted Cloud...");
                AuraFirebaseCloud.restoreAllFromCloud(ctx, (ok, msg) -> {
                    if (isFinished || getParentActivity() == null) return;
                    if (ok) AuraUiHelper.showSuccessBulletin(this, msg);
                    else AuraUiHelper.showErrorBulletin(this, msg);
                    safeUpdateList(true);
                });
            });
            o.addGap();
            boolean autoOn = AuraFirebaseCloud.isAutoSyncEnabled(ctx);
            o.add(R.drawable.aura_ic_sync, "Auto Sync · " + (autoOn ? "On" : "Off"), () -> {
                boolean next = !AuraFirebaseCloud.isAutoSyncEnabled(ctx);
                AuraFirebaseCloud.setAutoSyncEnabled(ctx, next);
                AuraUiHelper.showInfoBulletin(this, "Auto Sync: " + (next ? "ON" : "OFF"));
            });
            o.add(R.drawable.aura_ic_cloud, "Cloud Account", AuraFirebaseCloud.getSignedInEmail(ctx), () -> presentFragment(new AuraCloudActivity()));
            o.addText("Encrypted backups stored in Firebase Cloud.", 12);
        } else {
            o.add(R.drawable.aura_ic_cloud, "Sign in to AuraGram Cloud", "Email / Password or Google", () -> presentFragment(new AuraCloudActivity()));
            o.addGap();
            o.add(R.drawable.aura_ic_cloud_upload, "Export Local Sessions (.zip)", () -> runExportAll(ctx));
            o.add(R.drawable.aura_ic_cloud_download, "Import Local Sessions (.zip)", () -> runImportPicker(ctx));
            o.addText("Back up 100+ Telegram sessions encrypted to your Firebase Cloud.", 12);
        }
        o.setGravity(Gravity.RIGHT).show();
    }

    private void runExportAll(Context ctx) {
        final Context app = ctx.getApplicationContext();
        AuraUiHelper.showInfoBulletin(this, "Exporting all sessions...");
        IO_EXEC.execute(() -> {
            File out = AuraVaultManager.exportVaultBackup(app);
            AndroidUtilities.runOnUIThread(() -> {
                Activity act = getParentActivity();
                if (isFinished || act == null || act.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
                if (out != null) {
                    AlertDialog.Builder b = new AlertDialog.Builder(act);
                    b.setTitle("All Sessions Exported");
                    b.setMessage("Saved compact session backup (" + AuraCacheManager.formatBytes(out.length()) + ") to:\n" + out.getAbsolutePath());
                    b.setNeutralButton("Share ZIP", (d, w) -> shareBackupZip(act, out));
                    b.setPositiveButton("OK", null);
                    showDialog(b.create());
                } else {
                    AuraUiHelper.showErrorBulletin(this, "Export failed");
                }
            });
        });
    }

    private void runImportPicker(Context ctx) {
        List<File> backups = AuraVaultManager.listSessionBackups(ctx);
        AlertDialog.Builder pick = new AlertDialog.Builder(ctx);
        pick.setTitle("Import Session Backup");
        String[] options = new String[backups.size() + 1];
        options[0] = "Browse Phone Files (.zip)...";
        for (int i = 0; i < backups.size(); i++) {
            File f = backups.get(i);
            options[i + 1] = f.getName() + " (" + AuraCacheManager.formatBytes(f.length()) + ")";
        }
        pick.setItems(options, (d, idx) -> {
            if (idx == 0) {
                openSystemZipPicker();
            } else {
                final File targetZip = backups.get(idx - 1);
                final Context app = ctx.getApplicationContext();
                AuraUiHelper.showInfoBulletin(this, "Importing backup...");
                IO_EXEC.execute(() -> {
                    int count = AuraVaultManager.importVaultBackup(app, targetZip);
                    AndroidUtilities.runOnUIThread(() -> {
                        Activity act = getParentActivity();
                        if (isFinished || act == null || act.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
                        if (count > 0) {
                            AuraUiHelper.showSuccessBulletin(AuraSettingsActivity.this, "Imported " + count + " account session(s)");
                        } else {
                            AuraUiHelper.showErrorBulletin(AuraSettingsActivity.this, "No new accounts imported (empty, duplicate, or invalid ZIP)");
                        }
                        safeUpdateList(true);
                    });
                });
            }
        });
        showDialog(pick.create());
    }

    private void openSystemZipPicker() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/zip", "application/x-zip-compressed", "application/octet-stream"});
            startActivityForResult(intent, RC_IMPORT_ZIP);
        } catch (Throwable e) {
            AuraUiHelper.showErrorBulletin(this, "File picker unavailable on this device");
        }
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        if (requestCode == RC_IMPORT_ZIP && resultCode == Activity.RESULT_OK && data != null && data.getData() != null && getParentActivity() != null) {
            Context ctx = getParentActivity();
            final Context app = ctx.getApplicationContext();
            final Uri uri = data.getData();
            AuraUiHelper.showInfoBulletin(this, "Importing session backup...");
            IO_EXEC.execute(() -> {
                try (InputStream in = app.getContentResolver().openInputStream(uri)) {
                    int count = AuraVaultManager.importVaultBackupStream(app, in);
                    AndroidUtilities.runOnUIThread(() -> {
                        Activity act = getParentActivity();
                        if (isFinished || act == null || act.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
                        if (count > 0) {
                            AuraUiHelper.showSuccessBulletin(AuraSettingsActivity.this, "Imported " + count + " account session(s)");
                        } else {
                            AuraUiHelper.showErrorBulletin(AuraSettingsActivity.this, "No valid AuraGram sessions found in ZIP");
                        }
                        safeUpdateList(true);
                    });
                } catch (Throwable e) {
                    AndroidUtilities.runOnUIThread(() -> {
                        Activity act = getParentActivity();
                        if (isFinished || act == null || act.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
                        AuraUiHelper.showErrorBulletin(AuraSettingsActivity.this, "Import failed: " + AuraUiHelper.friendlyNetworkError(e, "Please try again."));
                    });
                }
            });
        }
    }

    private void shareBackupZip(Activity act, File out) {
        if (act == null || out == null) return;
        final Context app = act.getApplicationContext();
        // v31: copy the ZIP off the UI thread (large backups used to freeze the screen), then open the chooser.
        IO_EXEC.execute(() -> {
            File target = out;
            Throwable err = null;
            try {
                File extDl = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (extDl != null && !out.getAbsolutePath().startsWith(extDl.getAbsolutePath())) {
                    if (!extDl.exists()) extDl.mkdirs();
                    File copy = new File(extDl, out.getName());
                    try (java.io.InputStream in = new java.io.FileInputStream(out);
                         java.io.OutputStream os = new java.io.FileOutputStream(copy)) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                    }
                    target = copy;
                }
            } catch (Throwable e) {
                err = e;
            }
            final File finalTarget = target;
            final Throwable finalErr = err;
            AndroidUtilities.runOnUIThread(() -> {
                if (isFinished || act == null || act.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
                if (finalErr != null) {
                    AuraUiHelper.showErrorBulletin(AuraSettingsActivity.this, "Share failed: " + AuraUiHelper.friendlyNetworkError(finalErr, "Please try again."));
                    return;
                }
                try {
                    Uri uri = FileProvider.getUriForFile(act, ApplicationLoader.getApplicationId() + ".provider", finalTarget);
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType("application/zip");
                    i.putExtra(Intent.EXTRA_STREAM, uri);
                    i.putExtra(Intent.EXTRA_SUBJECT, finalTarget.getName());
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    act.startActivity(Intent.createChooser(i, "Share " + finalTarget.getName()));
                } catch (Throwable e) {
                    AuraUiHelper.showErrorBulletin(AuraSettingsActivity.this, "Share failed: " + AuraUiHelper.friendlyNetworkError(e, "Please try again."));
                }
            });
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        if (listView != null && listView.adapter != null) {
            safeUpdateList(false);
        }
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
