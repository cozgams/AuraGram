package org.auragram;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.R;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * AuraGram Settings Hub — modeled directly after professional Telegram 13.4.6 clients (Nekogram):
 * - Floating glass back button + top-right Backup/Sync menu
 * - Centered AuraGram geometric squircle icon, title, and build version
 * - Clean monochrome outline icons on native rounded Telegram cards
 */
public class AuraSettingsActivity extends UniversalFragment {

    private static final int MENU_BACKUP = 10;

    private static final int ID_GENERAL = 1;
    private static final int ID_VAULT = 2;
    private static final int ID_CACHE = 3;
    private static final int ID_PRIVACY_PERF = 4;
    private static final int ID_CLOUD = 8;
    private static final int ID_EXPORT_ALL = 5;
    private static final int ID_IMPORT_SESSIONS = 6;
    private static final int ID_SOURCE_CODE = 7;
    private static final int ID_CHECK_UPDATES = 9;

    private View headerView;

    @Override
    protected boolean useSimpleActionBar() {
        return true;
    }

    @Override
    protected RecyclerListView getListViewForSimpleGlass() {
        return listView;
    }

    @Override
    public View createView(Context context) {
        AuraConfig.load(context);
        setHasOwnBackground(true);
        View v = super.createView(context);
        listView.setSections();
        listView.setSectionsDrawBackground(true);

        if (simpleActionBar != null) {
            simpleActionBar.setTitle("");
            simpleActionBar.createMenu().addItem(MENU_BACKUP, R.drawable.msg_archive);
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
            listView.adapter.update(false);
        }
        return v;
    }

    private View buildBrandHeader(Context ctx) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);
        wrap.setPadding(0, AndroidUtilities.dp(10), 0, AndroidUtilities.dp(18));

        // Crisp 76dp rounded squircle geometric AuraGram logo (zero emojis)
        FrameLayout iconCard = new FrameLayout(ctx);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF67C7FF, 0xFF359CF5, 0xFF1C7CE0}
        );
        bg.setCornerRadius(AndroidUtilities.dp(20));
        iconCard.setBackground(bg);
        iconCard.setElevation(AndroidUtilities.dp(3));

        ImageView fg = new ImageView(ctx);
        fg.setImageResource(R.drawable.auragram_icon_foreground);
        fg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iconCard.addView(fg, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        wrap.addView(iconCard, LayoutHelper.createLinear(76, 76, Gravity.CENTER_HORIZONTAL));

        TextView title = new TextView(ctx);
        title.setText("AuraGram");
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 21);
        title.setTypeface(AndroidUtilities.bold());
        title.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, AndroidUtilities.dp(12), 0, AndroidUtilities.dp(2));
        wrap.addView(title, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));

        TextView ver = new TextView(ctx);
        ver.setText(BuildVars.BUILD_VERSION_STRING + " (7421)");
        ver.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        ver.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        ver.setGravity(Gravity.CENTER);
        wrap.addView(ver, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));

        return wrap;
    }

    @Override
    protected CharSequence getTitle() {
        return "";
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        if (headerView != null) {
            items.add(UItem.asCustomShadow(headerView));
        }

        Context ctx = getParentActivity();
        int totalAccounts = ctx != null ? AuraVaultManager.loadAccounts(ctx).size() : 0;

        // Card 1: Clean monochrome outline categories (matching Nekogram 13.4.6)
        items.add(UItem.asButton(ID_GENERAL, R.drawable.msg_actions, "General"));
        items.add(UItem.asButton(ID_VAULT, R.drawable.msg_groups, "Account Vault", totalAccounts + " accounts"));
        items.add(UItem.asButton(ID_CACHE, R.drawable.msg_clear, "Cache & Auto-Clean", AuraConfig.globalCacheLimitMb > 0 ? AuraConfig.globalCacheLimitMb + " MB" : "Off"));
        items.add(UItem.asButton(ID_PRIVACY_PERF, R.drawable.msg_secret, "Privacy & Performance"));
        items.add(UItem.asShadow(null));

        // Card 2: Firebase Cloud, Session Backup & Info (clean monochrome icons + right-aligned blue values)
        String cloudStatus = (ctx != null && AuraFirebaseCloud.isSignedIn(ctx)) ? "Connected" : "Email / Google";
        items.add(UItem.asButton(ID_CLOUD, R.drawable.msg_openprofile, "AuraGram Cloud", cloudStatus));
        items.add(UItem.asButton(ID_EXPORT_ALL, R.drawable.msg_archive, "Export All Sessions", "ZIP"));
        items.add(UItem.asButton(ID_IMPORT_SESSIONS, R.drawable.msg_openin, "Import Sessions", "Restore"));
        items.add(UItem.asButton(ID_CHECK_UPDATES, R.drawable.msg_download, "Check for Updates", "GitHub"));
        items.add(UItem.asButton(ID_SOURCE_CODE, R.drawable.msg_link2, "View source code", "GitHub"));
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
            case ID_VAULT:
                presentFragment(new AuraAccountVaultActivity());
                break;
            case ID_CACHE:
                presentFragment(new AuraCacheManagerActivity());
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
            case ID_CHECK_UPDATES:
                AuraUpdateChecker.checkForUpdates(getParentActivity());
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
            o.add(R.drawable.msg_archive, "Sync to Cloud", "Upload encrypted vault & settings", () ->
                    AuraFirebaseCloud.syncAllToCloud(ctx, (ok, msg) -> Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()));
            o.add(R.drawable.msg_openin, "Restore from Cloud", "Restore accounts & settings", () ->
                    AuraFirebaseCloud.restoreAllFromCloud(ctx, (ok, msg) -> {
                        Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show();
                        if (listView != null && listView.adapter != null) listView.adapter.update(true);
                    }));
            o.addGap();
            o.addChecked(AuraFirebaseCloud.isAutoSyncEnabled(ctx), "Auto Sync", () -> {
                AuraFirebaseCloud.setAutoSyncEnabled(ctx, !AuraFirebaseCloud.isAutoSyncEnabled(ctx));
                Toast.makeText(ctx, "Auto Sync: " + (AuraFirebaseCloud.isAutoSyncEnabled(ctx) ? "ON" : "OFF"), Toast.LENGTH_SHORT).show();
            });
            o.add(R.drawable.msg_openprofile, "Cloud Account", AuraFirebaseCloud.getSignedInEmail(ctx), () -> presentFragment(new AuraCloudActivity()));
        } else {
            o.add(R.drawable.msg_openprofile, "Sign in to AuraGram Cloud", "Email / Password or Google", () -> presentFragment(new AuraCloudActivity()));
            o.addGap();
            o.add(R.drawable.msg_archive, "Export Local Sessions (.zip)", () -> runExportAll(ctx));
            o.add(R.drawable.msg_openin, "Import Local Sessions (.zip)", () -> runImportPicker(ctx));
        }
        o.setGravity(Gravity.RIGHT).show();
    }

    private void runExportAll(Context ctx) {
        File out = AuraVaultManager.exportVaultBackup(ctx);
        if (out != null) {
            AlertDialog.Builder b = new AlertDialog.Builder(ctx);
            b.setTitle("All Sessions Exported");
            b.setMessage("Saved compact session backup (" + AuraCacheManager.formatBytes(out.length()) + ") to:\n" + out.getAbsolutePath());
            b.setPositiveButton("OK", null);
            showDialog(b.create());
        } else {
            Toast.makeText(ctx, "Export failed", Toast.LENGTH_SHORT).show();
        }
    }

    private void runImportPicker(Context ctx) {
        List<File> backups = AuraVaultManager.listSessionBackups(ctx);
        if (backups.isEmpty()) {
            Toast.makeText(ctx, "No AuraGram_*.zip backups found yet", Toast.LENGTH_LONG).show();
            return;
        }
        String[] names = new String[backups.size()];
        for (int i = 0; i < backups.size(); i++) {
            File f = backups.get(i);
            names[i] = f.getName() + " (" + AuraCacheManager.formatBytes(f.length()) + ")";
        }
        AlertDialog.Builder pick = new AlertDialog.Builder(ctx);
        pick.setTitle("Import Session Backup");
        pick.setItems(names, (d, idx) -> {
            int count = AuraVaultManager.importVaultBackup(ctx, backups.get(idx));
            Toast.makeText(ctx, "Imported " + count + " account session(s)", Toast.LENGTH_LONG).show();
            if (listView != null && listView.adapter != null) {
                listView.adapter.update(true);
            }
        });
        showDialog(pick.create());
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
