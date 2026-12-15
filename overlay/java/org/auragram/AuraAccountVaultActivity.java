package org.auragram;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.IconBackgroundColors;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.LoginActivity;
import org.telegram.ui.SettingsActivity;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Professional native Telegram 13.4.6 Account Vault built on UniversalFragment + floating glass header
 * + rounded section cards + ItemOptions menus. Supports 100+ isolated accounts & Session Export/Import.
 */
public class AuraAccountVaultActivity extends AuraBaseFragment {

    private static final int RC_IMPORT_ZIP = 9512;

    private static final int ID_ADD_ACCOUNT = 1;
    private static final int ID_EXPORT_IMPORT = 2;
    private static final int ID_FILTER_GROUP = 3;
    private static final int ID_SEARCH_PROMPT = 4;
    private static final int ID_OPEN_CACHE = 5;
    private static final int ID_OPEN_SETTINGS = 6;
    private static final int ID_ACCOUNT_BASE = 2000;

    private static final ExecutorService SIZE_EXEC = Executors.newSingleThreadExecutor();
    private static final ExecutorService IO_EXEC = Executors.newSingleThreadExecutor();
    private final ConcurrentHashMap<String, Long> cacheSizeMap = new ConcurrentHashMap<>();
    private String selectedGroup = "All";
    private String searchQuery = "";
    private List<AuraVaultManager.AccountRecord> displayedAccounts = new ArrayList<>();

    private void refreshCacheSizesAsync(Context ctx, List<AuraVaultManager.AccountRecord> list) {
        if (ctx == null || list == null || list.isEmpty()) return;
        final Context app = ctx.getApplicationContext();
        final List<AuraVaultManager.AccountRecord> copy = new ArrayList<>(list);
        SIZE_EXEC.execute(() -> {
            boolean changed = false;
            for (AuraVaultManager.AccountRecord r : copy) {
                long b = AuraCacheManager.getAccountCacheBytes(app, r);
                Long prev = cacheSizeMap.put(r.id, b);
                if (prev == null || prev != b) changed = true;
            }
            if (changed) {
                AndroidUtilities.runOnUIThread(() -> {
                    if (listView != null && listView.adapter != null && getParentActivity() != null) {
                        listView.adapter.update(false);
                    }
                });
            }
        });
    }

    @Override
    public View createView(Context context) {
        AuraVaultManager.syncActiveSlotsFromLive(context);
        return super.createView(context);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (getParentActivity() != null && listView != null && listView.adapter != null) {
            AuraVaultManager.syncActiveSlotsFromLive(getParentActivity());
            refreshCacheSizesAsync(getParentActivity(), AuraVaultManager.loadAccounts(getParentActivity()));
            listView.adapter.update(true);
        }
    }

    @Override
    protected CharSequence getTitle() {
        return "Account Vault";
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        List<AuraVaultManager.AccountRecord> all = AuraVaultManager.loadAccounts(ctx);

        int activeCount = 0;
        for (AuraVaultManager.AccountRecord r : all) {
            if (r.activeSlot >= 0) activeCount++;
        }
        int sleepingCount = Math.max(0, all.size() - activeCount);

        // 1. Actions & Tools card
        items.add(UItem.asHeader("Workspace"));
        items.add(UItem.asButton(ID_ADD_ACCOUNT, R.drawable.msg_add, "Add New Account").accent());
        items.add(UItem.asButton(ID_EXPORT_IMPORT, R.drawable.aura_ic_cloud_upload, "Session Export & Import"));
        items.add(UItem.asButton(ID_FILTER_GROUP, "Group Filter", selectedGroup));
        items.add(UItem.asButton(ID_SEARCH_PROMPT, "Search Accounts", TextUtils.isEmpty(searchQuery) ? "All" : searchQuery));
        String countLabel = all.size() == 1 ? "1 account total" : (all.size() + " accounts total");
        items.add(UItem.asShadow(String.format(Locale.US, "%s · %d / %d active in RAM · %d sleeping (0 MB RAM).", countLabel, activeCount, AuraConfig.maxActiveSlots, sleepingCount)));

        // 2. Filtered Accounts card
        displayedAccounts = new ArrayList<>();
        for (AuraVaultManager.AccountRecord r : all) {
            if ("Active".equals(selectedGroup) && r.activeSlot < 0) continue;
            if ("Pinned".equals(selectedGroup) && !r.pinned) continue;
            if (!"All".equals(selectedGroup) && !"Active".equals(selectedGroup) && !"Pinned".equals(selectedGroup)) {
                String g = TextUtils.isEmpty(r.group) ? AuraVaultManager.DEFAULT_GROUP : r.group;
                if (!selectedGroup.equalsIgnoreCase(g)) continue;
            }
            if (!TextUtils.isEmpty(searchQuery)) {
                String hay = (r.getEffectiveTitle() + " " + r.displayName + " " + r.username + " " + r.phone + " " + r.group + " " + (r.note != null ? r.note : "")).toLowerCase(Locale.US);
                if (!hay.contains(searchQuery.toLowerCase(Locale.US))) continue;
            }
            displayedAccounts.add(r);
        }
        Collections.sort(displayedAccounts, (a, b) -> {
            boolean aAct = a.activeSlot >= 0;
            boolean bAct = b.activeSlot >= 0;
            if (aAct != bAct) return aAct ? -1 : 1;
            if (a.pinned != b.pinned) return a.pinned ? -1 : 1;
            return Long.compare(b.lastUsedMs, a.lastUsedMs);
        });

        items.add(UItem.asHeader("Accounts (" + displayedAccounts.size() + ")"));
        if (displayedAccounts.isEmpty()) {
            items.add(UItem.asButton(ID_ADD_ACCOUNT, "No accounts yet", "Tap to add"));
        } else {
            for (int i = 0; i < displayedAccounts.size(); i++) {
                AuraVaultManager.AccountRecord rec = displayedAccounts.get(i);
                Long cachedSz = cacheSizeMap.get(rec.id);
                String szStr = cachedSz != null ? AuraCacheManager.formatBytes(cachedSz) : "...";
                String grp = TextUtils.isEmpty(rec.group) ? AuraVaultManager.DEFAULT_GROUP : rec.group;
                String syncTag = rec.cloudSyncedMs > 0 ? "Synced" : "Local";
                String state = rec.activeSlot >= 0 ? ("Slot " + (rec.activeSlot + 1) + " · " + syncTag) : ("Sleeping · " + syncTag);
                String notePart = !TextUtils.isEmpty(rec.note) ? (" · " + rec.note) : "";
                String sub = rec.getEffectiveSubtitle() + " · " + grp + notePart + " · " + szStr;
                IconBackgroundColors col = colorForIndex(rec.colorIndex);
                items.add(SettingsActivity.SettingCell.Factory.of(
                        ID_ACCOUNT_BASE + i,
                        col.top,
                        col.bottom,
                        rec.pinned ? R.drawable.msg_pin : R.drawable.settings_account,
                        rec.getEffectiveTitle(),
                        sub,
                        state
                ));
            }
        }
        items.add(UItem.asShadow("Tap an account to switch or manage. Sleeping accounts consume zero RAM and keep isolated cache."));

        // 3. Quick links
        items.add(UItem.asHeader("Manage"));
        items.add(SettingsActivity.SettingCell.Factory.of(ID_OPEN_CACHE, IconBackgroundColors.BLUE_DEEP.top, IconBackgroundColors.BLUE_DEEP.bottom, R.drawable.settings_data, "Cache & Auto-Clean", "Manage per-account storage"));
        items.add(SettingsActivity.SettingCell.Factory.of(ID_OPEN_SETTINGS, IconBackgroundColors.GREEN.top, IconBackgroundColors.GREEN.bottom, R.drawable.settings_power, "AuraGram Settings", "Translator, Low-RAM & Privacy"));
        items.add(UItem.asShadow(null));
    }

    private static IconBackgroundColors colorForIndex(int idx) {
        IconBackgroundColors[] palette = new IconBackgroundColors[]{
                IconBackgroundColors.BLUE,
                IconBackgroundColors.GREEN,
                IconBackgroundColors.CYAN,
                IconBackgroundColors.PURPLE,
                IconBackgroundColors.ORANGE,
                IconBackgroundColors.BLUE_ALT,
                IconBackgroundColors.BLUE_DEEP,
                IconBackgroundColors.RED
        };
        return palette[Math.abs(idx) % palette.length];
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        Context ctx = getParentActivity();
        if (ctx == null) return;

        if (item.id >= ID_ACCOUNT_BASE && item.id < ID_ACCOUNT_BASE + displayedAccounts.size()) {
            AuraVaultManager.AccountRecord rec = displayedAccounts.get(item.id - ID_ACCOUNT_BASE);
            showAccountItemOptions(view, rec);
            return;
        }

        switch (item.id) {
            case ID_ADD_ACCOUNT:
                showAddAccountDialog();
                break;
            case ID_EXPORT_IMPORT:
                showExportImportOptions(view);
                break;
            case ID_FILTER_GROUP:
                showGroupFilterOptions(view);
                break;
            case ID_SEARCH_PROMPT:
                showSearchDialog();
                break;
            case ID_OPEN_CACHE:
                presentFragment(new AuraCacheManagerActivity());
                break;
            case ID_OPEN_SETTINGS:
                presentFragment(new AuraSettingsActivity());
                break;
        }
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        if (item.id >= ID_ACCOUNT_BASE && item.id < ID_ACCOUNT_BASE + displayedAccounts.size()) {
            showAccountItemOptions(view, displayedAccounts.get(item.id - ID_ACCOUNT_BASE));
            return true;
        }
        return false;
    }

    private void showGroupFilterOptions(View anchor) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        List<String> groups = new ArrayList<>();
        groups.add("All");
        groups.add("Active");
        groups.add("Pinned");
        for (String g : AuraVaultManager.getAvailableGroups(ctx)) {
            if (!groups.contains(g)) groups.add(g);
        }
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        for (String g : groups) {
            o.addChecked(g.equals(selectedGroup), g, () -> {
                selectedGroup = g;
                listView.adapter.update(true);
            });
        }
        o.setGravity(Gravity.RIGHT).show();
    }

    private void showSearchDialog() {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        EditText edit = AuraUiHelper.createStyledInput(ctx, "Name, phone, @username, label, or group", searchQuery, false);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Search Accounts");
        b.setView(AuraUiHelper.wrapDialogField(ctx, edit));
        b.setPositiveButton("Search", (d, w) -> {
            searchQuery = edit.getText().toString().trim();
            listView.adapter.update(true);
        });
        b.setNeutralButton("Clear", (d, w) -> {
            searchQuery = "";
            listView.adapter.update(true);
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void showAccountItemOptions(View anchor, AuraVaultManager.AccountRecord rec) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        if (rec.activeSlot < 0) {
            o.add(R.drawable.msg_openin, "Switch to Account", () -> activateAccount(rec));
            if (AuraConfig.maxActiveSlots >= 2) {
                o.add(R.drawable.msg_groups, "Load in Active Slot 1", () -> AuraVaultManager.requestActivateAccount(getParentActivity(), rec.id, 0));
                o.add(R.drawable.msg_groups, "Load in Active Slot 2", () -> AuraVaultManager.requestActivateAccount(getParentActivity(), rec.id, 1));
            }
        } else {
            o.add(R.drawable.msg_openin, "Open Chats", () -> activateAccount(rec));
            o.add(R.drawable.msg_archive, "Put to Sleep (0 MB RAM)", () -> AuraVaultManager.requestSleepSlot(getParentActivity(), rec.activeSlot));
        }
        o.add(R.drawable.msg_edit, "Edit Label, Group & Note", () -> showEditMetadataDialog(rec));
        o.add(R.drawable.msg_pin, rec.pinned ? "Unpin Account" : "Pin to Top", () -> {
            AuraVaultManager.updateAccountMetadata(ctx, rec.id, rec.label, rec.group, !rec.pinned);
            listView.adapter.update(true);
        });
        o.add(R.drawable.msg_archive, "Export Session (.zip)", () -> {
            final Context app = ctx.getApplicationContext();
            Toast.makeText(ctx, "Exporting session...", Toast.LENGTH_SHORT).show();
            IO_EXEC.execute(() -> {
                File out = AuraVaultManager.exportSingleAccountSession(app, rec);
                AndroidUtilities.runOnUIThread(() -> {
                    Activity act = getParentActivity();
                    if (act == null || act.isFinishing()) return;
                    if (out != null) {
                        AlertDialog.Builder ok = new AlertDialog.Builder(act);
                        ok.setTitle("Session Exported");
                        ok.setMessage("Saved " + rec.getEffectiveTitle() + " (" + AuraCacheManager.formatBytes(out.length()) + ") to:\n" + out.getAbsolutePath());
                        ok.setPositiveButton("OK", null);
                        showDialog(ok.create());
                    } else {
                        Toast.makeText(act, "Export failed", Toast.LENGTH_SHORT).show();
                    }
                });
            });
        });
        o.add(R.drawable.msg_copy, "Copy Account Info (ID / Phone)", () -> {
            StringBuilder info = new StringBuilder();
            info.append("Name: ").append(rec.getEffectiveTitle());
            if (rec.userId > 0) info.append("\nUser ID: ").append(rec.userId);
            if (!TextUtils.isEmpty(rec.username)) info.append("\nUsername: @").append(rec.username);
            if (!TextUtils.isEmpty(rec.phone)) info.append("\nPhone: ").append(rec.phone);
            if (!TextUtils.isEmpty(rec.note)) info.append("\nNote: ").append(rec.note);
            AuraWebAppHelper.copyToClipboard(ctx, "Account Info", info.toString());
            Toast.makeText(ctx, "Copied account details", Toast.LENGTH_SHORT).show();
        });
        o.add(R.drawable.msg_clear, "Clean Account Cache", () -> {
            long freed = AuraCacheManager.cleanAccountCache(ctx, rec);
            cacheSizeMap.put(rec.id, 0L);
            Toast.makeText(ctx, "Cleaned " + AuraCacheManager.formatBytes(freed), Toast.LENGTH_SHORT).show();
            listView.adapter.update(true);
        });
        if (rec.activeSlot < 0) {
            o.add(R.drawable.msg_delete, "Remove from Vault", true, () -> confirmDeleteSleepingAccount(rec));
        }
        o.setGravity(Gravity.RIGHT).show();
    }

    private void showExportImportOptions(View anchor) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        List<File> backups = AuraVaultManager.listSessionBackups(ctx);
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.msg_archive, "Export All Sessions (.zip)", () -> {
            final Context app = ctx.getApplicationContext();
            Toast.makeText(ctx, "Exporting all sessions...", Toast.LENGTH_SHORT).show();
            IO_EXEC.execute(() -> {
                File out = AuraVaultManager.exportVaultBackup(app);
                AndroidUtilities.runOnUIThread(() -> {
                    Activity act = getParentActivity();
                    if (act == null || act.isFinishing()) return;
                    if (out != null) {
                        AlertDialog.Builder b = new AlertDialog.Builder(act);
                        b.setTitle("All Sessions Exported");
                        b.setMessage("Saved backup (" + AuraCacheManager.formatBytes(out.length()) + ") to:\n" + out.getAbsolutePath());
                        b.setPositiveButton("OK", null);
                        showDialog(b.create());
                    } else {
                        Toast.makeText(act, "Export failed", Toast.LENGTH_SHORT).show();
                    }
                });
            });
        });
        o.add(R.drawable.msg_openin, "Import Saved Backups (" + backups.size() + ")", () -> {
            if (backups.isEmpty()) {
                Toast.makeText(ctx, "No AuraGram_*.zip backups found", Toast.LENGTH_LONG).show();
                return;
            }
            String[] names = new String[backups.size()];
            for (int i = 0; i < backups.size(); i++) {
                File f = backups.get(i);
                names[i] = f.getName() + " (" + AuraCacheManager.formatBytes(f.length()) + ")";
            }
            AlertDialog.Builder pick = new AlertDialog.Builder(ctx);
            pick.setTitle("Import Session Backup");
            pick.setItems(names, (d2, idx) -> {
                final File targetZip = backups.get(idx);
                final Context app = ctx.getApplicationContext();
                Toast.makeText(ctx, "Importing backup...", Toast.LENGTH_SHORT).show();
                IO_EXEC.execute(() -> {
                    int count = AuraVaultManager.importVaultBackup(app, targetZip);
                    AndroidUtilities.runOnUIThread(() -> {
                        Activity act = getParentActivity();
                        if (act != null) Toast.makeText(act, "Imported " + count + " account session(s)", Toast.LENGTH_LONG).show();
                        if (listView != null && listView.adapter != null) listView.adapter.update(true);
                    });
                });
            });
            showDialog(pick.create());
        });
        o.add(R.drawable.aura_ic_cloud_download, "Browse Phone Files (.zip)", () -> {
            try {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/zip", "application/x-zip-compressed", "application/octet-stream"});
                startActivityForResult(intent, RC_IMPORT_ZIP);
            } catch (Throwable e) {
                Toast.makeText(ctx, "File picker unavailable on this device", Toast.LENGTH_SHORT).show();
            }
        });
        o.add(R.drawable.msg_folders, "Import From File Path", () -> {
            EditText pathEdit = AuraUiHelper.createStyledInput(ctx, "/sdcard/Download/AuraGram_Session.zip", "", false);
            AlertDialog.Builder inp = new AlertDialog.Builder(ctx);
            inp.setTitle("Import Session ZIP");
            inp.setView(AuraUiHelper.wrapDialogField(ctx, pathEdit));
            inp.setPositiveButton("Import", (d2, w2) -> {
                File f = new File(pathEdit.getText().toString().trim());
                if (!f.exists()) {
                    Toast.makeText(ctx, "File not found", Toast.LENGTH_LONG).show();
                    return;
                }
                final Context app = ctx.getApplicationContext();
                Toast.makeText(ctx, "Importing backup...", Toast.LENGTH_SHORT).show();
                IO_EXEC.execute(() -> {
                    int count = AuraVaultManager.importVaultBackup(app, f);
                    AndroidUtilities.runOnUIThread(() -> {
                        Activity act = getParentActivity();
                        if (act != null) Toast.makeText(act, "Imported " + count + " account session(s)", Toast.LENGTH_LONG).show();
                        if (listView != null && listView.adapter != null) listView.adapter.update(true);
                    });
                });
            });
            inp.setNegativeButton("Cancel", null);
            showDialog(inp.create());
        });
        o.setGravity(Gravity.RIGHT).show();
    }

    private void activateAccount(AuraVaultManager.AccountRecord rec) {
        if (getParentActivity() == null) return;
        if (rec.activeSlot >= 0) {
            if (rec.activeSlot == UserConfig.selectedAccount) {
                finishFragment();
            } else if (LaunchActivity.instance != null) {
                LaunchActivity.instance.switchToAccount(rec.activeSlot, true);
            }
            return;
        }
        int targetSlot = AuraVaultManager.pickTargetSlot(getParentActivity());
        AuraVaultManager.requestActivateAccount(getParentActivity(), rec.id, targetSlot);
    }

    private void showEditMetadataDialog(AuraVaultManager.AccountRecord rec) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        EditText labelEdit = AuraUiHelper.createStyledInput(ctx, "Custom Label", rec.label != null ? rec.label : "", false);
        EditText groupEdit = AuraUiHelper.createStyledInput(ctx, "Group (Main, Work, Personal)", TextUtils.isEmpty(rec.group) ? AuraVaultManager.DEFAULT_GROUP : rec.group, false);
        EditText noteEdit = AuraUiHelper.createStyledInput(ctx, "Private Note (optional, synced encrypted)", rec.note != null ? rec.note : "", false);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Edit Account");
        b.setView(AuraUiHelper.wrapDialogField(ctx, labelEdit, groupEdit, noteEdit));
        b.setPositiveButton("Save", (d, w) -> {
            AuraVaultManager.updateAccountMetadata(ctx, rec.id, labelEdit.getText().toString(), groupEdit.getText().toString(), noteEdit.getText().toString(), rec.pinned);
            listView.adapter.update(true);
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void confirmDeleteSleepingAccount(AuraVaultManager.AccountRecord rec) {
        if (getParentActivity() == null) return;
        AlertDialog.Builder b = new AlertDialog.Builder(getParentActivity());
        b.setTitle("Remove Account");
        b.setMessage("Remove " + rec.getEffectiveTitle() + " from this device? Cloud chats remain safe on Telegram.");
        b.setPositiveButton("Remove", (d, w) -> {
            AuraVaultManager.deleteSleepingAccount(getParentActivity(), rec.id);
            listView.adapter.update(true);
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void showAddAccountDialog() {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        for (int s = 0; s < AuraConfig.maxActiveSlots; s++) {
            if (!UserConfig.getInstance(s).isClientActivated()) {
                presentFragment(new LoginActivity(s));
                return;
            }
        }
        EditText labelEdit = AuraUiHelper.createStyledInput(ctx, "Optional Label (e.g., Work #15)", "", false);
        EditText groupEdit = AuraUiHelper.createStyledInput(ctx, "Group (General, Work, Personal)",
                !"All".equals(selectedGroup) && !"Active".equals(selectedGroup) && !"Pinned".equals(selectedGroup) ? selectedGroup : AuraVaultManager.DEFAULT_GROUP, false);

        int targetSlot = AuraVaultManager.pickTargetSlot(ctx);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Add Account to Vault");
        b.setMessage("Active slots are full (" + AuraConfig.maxActiveSlots + "/" + AuraConfig.maxActiveSlots + "). One active account will move safely into the sleeping Vault (0 MB RAM).");
        b.setView(AuraUiHelper.wrapDialogField(ctx, labelEdit, groupEdit));
        b.setPositiveButton("Continue to Login", (d, w) ->
                AuraVaultManager.requestAddNewAccount(getParentActivity(), targetSlot, labelEdit.getText().toString(), groupEdit.getText().toString())
        );
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        if (requestCode == RC_IMPORT_ZIP && resultCode == Activity.RESULT_OK && data != null && data.getData() != null && getParentActivity() != null) {
            Context ctx = getParentActivity();
            final Context app = ctx.getApplicationContext();
            final Uri uri = data.getData();
            Toast.makeText(ctx, "Importing session backup...", Toast.LENGTH_SHORT).show();
            IO_EXEC.execute(() -> {
                try (InputStream in = app.getContentResolver().openInputStream(uri)) {
                    int count = AuraVaultManager.importVaultBackupStream(app, in);
                    AndroidUtilities.runOnUIThread(() -> {
                        Activity act = getParentActivity();
                        if (act != null) Toast.makeText(act, count > 0 ? ("Imported " + count + " account session(s)") : "No valid AuraGram sessions found in ZIP", Toast.LENGTH_LONG).show();
                        if (listView != null && listView.adapter != null) listView.adapter.update(true);
                    });
                } catch (Throwable e) {
                    AndroidUtilities.runOnUIThread(() -> {
                        Activity act = getParentActivity();
                        if (act != null) Toast.makeText(act, "Import failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                    });
                }
            });
        }
    }
}
