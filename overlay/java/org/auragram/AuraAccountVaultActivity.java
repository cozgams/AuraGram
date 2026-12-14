package org.auragram;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.LoginActivity;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Native-matching AuraGram Account Vault UI for managing 100+ sandboxed accounts.
 * Zero emojis, clean light surface hierarchy matching official Telegram.
 */
public class AuraAccountVaultActivity extends BaseFragment {

    private static final int MENU_ADD_ACCOUNT = 1;
    private static final int MENU_BACKUP = 2;
    private static final int MENU_STORAGE = 3;

    private static final int[] AVATAR_PALETTE = new int[]{
            0xFF2684E8, 0xFF1F9D7A, 0xFF5A7CE2, 0xFF2FA4C4,
            0xFF3E9E56, 0xFF756AD1, 0xFFCE7B34, 0xFF4F7FA8
    };

    private LinearLayout listContainer;
    private LinearLayout groupChipsContainer;
    private TextView summaryTitleView;
    private TextView summarySubtitleView;
    private EditText searchInput;

    private String selectedGroup = "All";
    private String searchQuery = "";
    private List<AuraVaultManager.AccountRecord> allAccounts = new ArrayList<>();

    @Override
    public View createView(Context context) {
        AuraConfig.load(context);
        AuraVaultManager.syncActiveSlotsFromLive(context);

        actionBar.setBackButtonImage(org.telegram.messenger.R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setBackgroundColor(Theme.getColor(Theme.key_actionBarDefault));
        actionBar.setTitleColor(Theme.getColor(Theme.key_actionBarDefaultTitle));
        actionBar.setItemsColor(Theme.getColor(Theme.key_actionBarDefaultIcon), false);
        actionBar.setItemsBackgroundColor(Theme.getColor(Theme.key_actionBarDefaultSelector), false);
        actionBar.setTitle("Account Vault");
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == MENU_ADD_ACCOUNT) {
                    showAddAccountDialog();
                } else if (id == MENU_BACKUP) {
                    runBackupExport();
                } else if (id == MENU_STORAGE) {
                    presentFragment(new AuraCacheManagerActivity());
                }
            }
        });

        ActionBarMenu menu = actionBar.createMenu();
        menu.addItem(MENU_ADD_ACCOUNT, org.telegram.messenger.R.drawable.msg_add);
        menu.addItem(MENU_STORAGE, org.telegram.messenger.R.drawable.msg_clear);
        menu.addItem(MENU_BACKUP, org.telegram.messenger.R.drawable.msg_archive);

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));

        // Top Overview Card
        LinearLayout headerCard = new LinearLayout(context);
        headerCard.setOrientation(LinearLayout.VERTICAL);
        headerCard.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        headerCard.setPadding(dp(16), dp(14), dp(16), dp(14));

        summaryTitleView = new TextView(context);
        summaryTitleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        summaryTitleView.setTypeface(AndroidUtilities.bold());
        summaryTitleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        headerCard.addView(summaryTitleView);

        summarySubtitleView = new TextView(context);
        summarySubtitleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        summarySubtitleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        summarySubtitleView.setPadding(0, dp(3), 0, dp(10));
        headerCard.addView(summarySubtitleView);

        // Clean search bar
        searchInput = new EditText(context);
        searchInput.setHint("Search by name, phone, @username, label, or group");
        searchInput.setSingleLine(true);
        searchInput.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        searchInput.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        searchInput.setHintTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteHintText));
        searchInput.setPadding(dp(14), dp(10), dp(14), dp(10));
        GradientDrawable searchBg = new GradientDrawable();
        searchBg.setColor(0xFFF2F5F9);
        searchBg.setCornerRadius(dp(10));
        searchBg.setStroke(dp(1), 0xFFE2E8F0);
        searchInput.setBackground(searchBg);
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                searchQuery = s != null ? s.toString().trim().toLowerCase(Locale.US) : "";
                renderAccountList();
            }
            @Override
            public void afterTextChanged(Editable s) {}
        });
        headerCard.addView(searchInput, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Group filter chips
        HorizontalScrollView chipScroll = new HorizontalScrollView(context);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setPadding(0, dp(10), 0, 0);
        groupChipsContainer = new LinearLayout(context);
        groupChipsContainer.setOrientation(LinearLayout.HORIZONTAL);
        chipScroll.addView(groupChipsContainer);
        headerCard.addView(chipScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        root.addView(headerCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Action strip (+ Add Account & Manage Cache)
        LinearLayout actionsRow = new LinearLayout(context);
        actionsRow.setOrientation(LinearLayout.HORIZONTAL);
        actionsRow.setPadding(dp(16), dp(10), dp(16), dp(6));

        TextView addBtn = buildPrimaryPill(context, "Add New Account", 0xFF2684E8, Color.WHITE);
        addBtn.setOnClickListener(v -> showAddAccountDialog());
        actionsRow.addView(addBtn, new LinearLayout.LayoutParams(0, dp(40), 1f));

        View spacer = new View(context);
        actionsRow.addView(spacer, new LinearLayout.LayoutParams(dp(10), 1));

        TextView cacheBtn = buildPrimaryPill(context, "Cache & Cleanup", Color.WHITE, 0xFF1E72CE);
        cacheBtn.setOnClickListener(v -> presentFragment(new AuraCacheManagerActivity()));
        actionsRow.addView(cacheBtn, new LinearLayout.LayoutParams(0, dp(40), 1f));

        View spacer2 = new View(context);
        actionsRow.addView(spacer2, new LinearLayout.LayoutParams(dp(8), 1));

        TextView settingsBtn = buildPrimaryPill(context, "Settings", Color.WHITE, 0xFF334155);
        settingsBtn.setOnClickListener(v -> presentFragment(new AuraSettingsActivity()));
        actionsRow.addView(settingsBtn, new LinearLayout.LayoutParams(dp(84), dp(40)));

        root.addView(actionsRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Scrollable Accounts List
        ScrollView scrollView = new ScrollView(context);
        listContainer = new LinearLayout(context);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.setPadding(dp(12), dp(6), dp(12), dp(28) + AndroidUtilities.navigationBarHeight);
        scrollView.addView(listContainer, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(scrollView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 0, 1f));

        fragmentView = root;
        reloadData();
        return fragmentView;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (getParentActivity() != null) {
            AuraVaultManager.syncActiveSlotsFromLive(getParentActivity());
            reloadData();
        }
    }

    private void reloadData() {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        allAccounts = AuraVaultManager.loadAccounts(ctx);

        int activeCount = 0;
        for (AuraVaultManager.AccountRecord r : allAccounts) {
            if (r.activeSlot >= 0) activeCount++;
        }
        int sleepingCount = Math.max(0, allAccounts.size() - activeCount);
        summaryTitleView.setText(String.format(Locale.US, "%d Accounts in Vault  (%d / %d Active)", allAccounts.size(), activeCount, AuraConfig.maxActiveSlots));
        summarySubtitleView.setText(String.format(Locale.US, "%d sleeping accounts using 0 MB RAM · Isolated per-account cache active", sleepingCount));

        renderGroupChips();
        renderAccountList();
    }

    private void renderGroupChips() {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        groupChipsContainer.removeAllViews();

        List<String> groups = new ArrayList<>();
        groups.add("All");
        groups.add("Active");
        groups.add("Pinned");
        for (String g : AuraVaultManager.getAvailableGroups(ctx)) {
            if (!groups.contains(g)) {
                groups.add(g);
            }
        }

        for (String g : groups) {
            boolean selected = g.equals(selectedGroup);
            TextView chip = new TextView(ctx);
            chip.setText(g);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            chip.setTypeface(selected ? AndroidUtilities.bold() : Typeface.DEFAULT);
            chip.setTextColor(selected ? Color.WHITE : 0xFF334155);
            chip.setPadding(dp(14), dp(7), dp(14), dp(7));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(selected ? 0xFF2684E8 : 0xFFEFF4FA);
            bg.setCornerRadius(dp(16));
            chip.setBackground(bg);
            chip.setOnClickListener(v -> {
                selectedGroup = g;
                renderGroupChips();
                renderAccountList();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            groupChipsContainer.addView(chip, lp);
        }
    }

    private void renderAccountList() {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        listContainer.removeAllViews();

        List<AuraVaultManager.AccountRecord> filtered = new ArrayList<>();
        for (AuraVaultManager.AccountRecord r : allAccounts) {
            if ("Active".equals(selectedGroup) && r.activeSlot < 0) continue;
            if ("Pinned".equals(selectedGroup) && !r.pinned) continue;
            if (!"All".equals(selectedGroup) && !"Active".equals(selectedGroup) && !"Pinned".equals(selectedGroup)) {
                String g = TextUtils.isEmpty(r.group) ? AuraVaultManager.DEFAULT_GROUP : r.group;
                if (!selectedGroup.equalsIgnoreCase(g)) continue;
            }
            if (!TextUtils.isEmpty(searchQuery)) {
                String hay = (r.getEffectiveTitle() + " " + r.displayName + " " + r.username + " " + r.phone + " " + r.group).toLowerCase(Locale.US);
                if (!hay.contains(searchQuery)) continue;
            }
            filtered.add(r);
        }

        // Sort: Active first -> Pinned -> Most recently used
        Collections.sort(filtered, (a, b) -> {
            boolean aAct = a.activeSlot >= 0;
            boolean bAct = b.activeSlot >= 0;
            if (aAct != bAct) return aAct ? -1 : 1;
            if (a.pinned != b.pinned) return a.pinned ? -1 : 1;
            return Long.compare(b.lastUsedMs, a.lastUsedMs);
        });

        if (filtered.isEmpty()) {
            TextView empty = new TextView(ctx);
            empty.setText("No matching accounts found.\nTap Add New Account to add up to 100+ isolated accounts.");
            empty.setGravity(Gravity.CENTER);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            empty.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
            empty.setPadding(dp(24), dp(36), dp(24), dp(36));
            listContainer.addView(empty);
            return;
        }

        for (AuraVaultManager.AccountRecord rec : filtered) {
            listContainer.addView(createAccountCard(ctx, rec));
        }
    }

    private View createAccountCard(Context ctx, AuraVaultManager.AccountRecord rec) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.WHITE);
        cardBg.setCornerRadius(dp(12));
        cardBg.setStroke(dp(1), rec.activeSlot >= 0 ? 0xFFBFDBFE : 0xFFE8EEF5);
        card.setBackground(cardBg);

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(8);
        card.setLayoutParams(cardLp);

        // Monogram avatar circle (no emojis)
        TextView avatar = new TextView(ctx);
        avatar.setText(getInitials(rec.getEffectiveTitle()));
        avatar.setTextColor(Color.WHITE);
        avatar.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        avatar.setTypeface(AndroidUtilities.bold());
        avatar.setGravity(Gravity.CENTER);
        GradientDrawable avatarBg = new GradientDrawable();
        avatarBg.setShape(GradientDrawable.OVAL);
        avatarBg.setColor(AVATAR_PALETTE[Math.abs(rec.colorIndex) % AVATAR_PALETTE.length]);
        avatar.setBackground(avatarBg);
        LinearLayout.LayoutParams avatarLp = new LinearLayout.LayoutParams(dp(44), dp(44));
        avatarLp.rightMargin = dp(12);
        card.addView(avatar, avatarLp);

        // Info column
        LinearLayout info = new LinearLayout(ctx);
        info.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(ctx);
        String prefix = rec.pinned ? "[Pinned] " : "";
        title.setText(prefix + rec.getEffectiveTitle());
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        title.setTypeface(AndroidUtilities.bold());
        title.setTextColor(0xFF101828);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(title);

        TextView sub = new TextView(ctx);
        sub.setText(rec.getEffectiveSubtitle());
        sub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        sub.setTextColor(0xFF667085);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(sub);

        long cacheBytes = AuraCacheManager.getAccountCacheBytes(ctx, rec);
        TextView meta = new TextView(ctx);
        String groupText = TextUtils.isEmpty(rec.group) ? AuraVaultManager.DEFAULT_GROUP : rec.group;
        String statusText;
        int statusColor;
        if (rec.activeSlot >= 0) {
            boolean isCurrent = rec.activeSlot == UserConfig.selectedAccount;
            statusText = "ACTIVE SLOT " + (rec.activeSlot + 1) + (isCurrent ? " (CURRENT)" : "") + " · " + groupText + " · Cache " + AuraCacheManager.formatBytes(cacheBytes);
            statusColor = 0xFF1E72CE;
        } else {
            statusText = "SLEEPING (0 MB RAM) · " + groupText + " · Cache " + AuraCacheManager.formatBytes(cacheBytes);
            statusColor = 0xFF0F8B6D;
        }
        meta.setText(statusText);
        meta.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        meta.setTypeface(AndroidUtilities.bold());
        meta.setTextColor(statusColor);
        meta.setPadding(0, dp(3), 0, 0);
        info.addView(meta);

        card.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Tap to switch / activate immediately
        card.setOnClickListener(v -> activateAccount(rec));
        // Long press for edit / group / clean / sleep / delete menu
        card.setOnLongClickListener(v -> {
            showAccountOptionsDialog(rec);
            return true;
        });

        // Subtle "Manage" text action
        TextView moreBtn = new TextView(ctx);
        moreBtn.setText("Options");
        moreBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        moreBtn.setTypeface(AndroidUtilities.bold());
        moreBtn.setTextColor(0xFF1E72CE);
        moreBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        GradientDrawable moreBg = new GradientDrawable();
        moreBg.setColor(0xFFEFF6FF);
        moreBg.setCornerRadius(dp(8));
        moreBtn.setBackground(moreBg);
        moreBtn.setOnClickListener(v -> showAccountOptionsDialog(rec));
        LinearLayout.LayoutParams moreLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        moreLp.leftMargin = dp(8);
        card.addView(moreBtn, moreLp);

        return card;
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

    private void showAccountOptionsDialog(AuraVaultManager.AccountRecord rec) {
        if (getParentActivity() == null) return;
        AlertDialog.Builder builder = new AlertDialog.Builder(getParentActivity());
        builder.setTitle(rec.getEffectiveTitle());

        List<String> items = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();

        if (rec.activeSlot < 0) {
            items.add("Switch to This Account (Activate)");
            actions.add(() -> activateAccount(rec));
            if (AuraConfig.maxActiveSlots >= 2) {
                items.add("Load into Active Slot 1");
                actions.add(() -> AuraVaultManager.requestActivateAccount(getParentActivity(), rec.id, 0));
                items.add("Load into Active Slot 2");
                actions.add(() -> AuraVaultManager.requestActivateAccount(getParentActivity(), rec.id, 1));
            }
        } else {
            items.add("Open Account Chats");
            actions.add(() -> activateAccount(rec));
            items.add("Put to Sleep in Vault (Free RAM)");
            actions.add(() -> AuraVaultManager.requestSleepSlot(getParentActivity(), rec.activeSlot));
        }

        items.add("Edit Custom Label & Group");
        actions.add(() -> showEditMetadataDialog(rec));

        items.add(rec.pinned ? "Unpin Account" : "Pin Account to Top");
        actions.add(() -> {
            AuraVaultManager.updateAccountMetadata(getParentActivity(), rec.id, rec.label, rec.group, !rec.pinned);
            reloadData();
        });

        items.add("Clean This Account's Cache");
        actions.add(() -> {
            long freed = AuraCacheManager.cleanAccountCache(getParentActivity(), rec);
            Toast.makeText(getParentActivity(), "Cleaned " + AuraCacheManager.formatBytes(freed), Toast.LENGTH_SHORT).show();
            reloadData();
        });

        items.add("Export This Account Session (.zip)");
        actions.add(() -> {
            File out = AuraVaultManager.exportSingleAccountSession(getParentActivity(), rec);
            if (out != null) {
                AlertDialog.Builder ok = new AlertDialog.Builder(getParentActivity());
                ok.setTitle("Account Session Exported");
                ok.setMessage("Exported " + rec.getEffectiveTitle() + " (" + AuraCacheManager.formatBytes(out.length()) + ") to:\n" + out.getAbsolutePath());
                ok.setPositiveButton("OK", null);
                showDialog(ok.create());
            } else {
                Toast.makeText(getParentActivity(), "Export failed", Toast.LENGTH_SHORT).show();
            }
        });

        if (rec.activeSlot < 0) {
            items.add("Remove Account from Vault");
            actions.add(() -> confirmDeleteSleepingAccount(rec));
        }

        builder.setItems(items.toArray(new CharSequence[0]), (dialog, which) -> {
            if (which >= 0 && which < actions.size()) {
                actions.get(which).run();
            }
        });
        showDialog(builder.create());
    }

    private void showEditMetadataDialog(AuraVaultManager.AccountRecord rec) {
        Context ctx = getParentActivity();
        if (ctx == null) return;

        LinearLayout layout = new LinearLayout(ctx);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(20), dp(12), dp(20), dp(4));

        EditText labelEdit = new EditText(ctx);
        labelEdit.setHint("Custom Label (e.g., Support 01)");
        labelEdit.setText(rec.label != null ? rec.label : "");
        labelEdit.setSingleLine(true);
        layout.addView(labelEdit);

        EditText groupEdit = new EditText(ctx);
        groupEdit.setHint("Group (e.g., Main, Work, Personal)");
        groupEdit.setText(TextUtils.isEmpty(rec.group) ? AuraVaultManager.DEFAULT_GROUP : rec.group);
        groupEdit.setSingleLine(true);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.topMargin = dp(10);
        layout.addView(groupEdit, glp);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Organize Account");
        b.setView(layout);
        b.setPositiveButton("Save", (d, w) -> {
            AuraVaultManager.updateAccountMetadata(ctx, rec.id, labelEdit.getText().toString(), groupEdit.getText().toString(), rec.pinned);
            reloadData();
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void confirmDeleteSleepingAccount(AuraVaultManager.AccountRecord rec) {
        if (getParentActivity() == null) return;
        AlertDialog.Builder b = new AlertDialog.Builder(getParentActivity());
        b.setTitle("Remove Sleeping Account");
        b.setMessage("Remove " + rec.getEffectiveTitle() + " and its local session from this device? Your cloud Telegram data stays safe on Telegram servers.");
        b.setPositiveButton("Remove", (d, w) -> {
            AuraVaultManager.deleteSleepingAccount(getParentActivity(), rec.id);
            reloadData();
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void showAddAccountDialog() {
        Context ctx = getParentActivity();
        if (ctx == null) return;

        // Check if an empty active slot is immediately available within maxActiveSlots
        int emptySlot = -1;
        for (int s = 0; s < AuraConfig.maxActiveSlots; s++) {
            if (!UserConfig.getInstance(s).isClientActivated()) {
                emptySlot = s;
                break;
            }
        }
        if (emptySlot >= 0) {
            presentFragment(new LoginActivity(emptySlot));
            return;
        }

        // All active slots full -> sandbox-park one slot cleanly and open real Telegram login!
        LinearLayout layout = new LinearLayout(ctx);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(20), dp(12), dp(20), dp(4));

        TextView note = new TextView(ctx);
        note.setText("Active slots are full (" + AuraConfig.maxActiveSlots + "/" + AuraConfig.maxActiveSlots + "). AuraGram will safely park one active account into the sleeping Vault (0 MB RAM) and open a clean slot for your new login.");
        note.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        note.setTextColor(0xFF475467);
        layout.addView(note);

        EditText labelEdit = new EditText(ctx);
        labelEdit.setHint("Optional Label (e.g., Work #15)");
        labelEdit.setSingleLine(true);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp1.topMargin = dp(12);
        layout.addView(labelEdit, lp1);

        EditText groupEdit = new EditText(ctx);
        groupEdit.setHint("Group (General, Work, Personal)");
        groupEdit.setText(!"All".equals(selectedGroup) && !"Active".equals(selectedGroup) && !"Pinned".equals(selectedGroup) ? selectedGroup : AuraVaultManager.DEFAULT_GROUP);
        groupEdit.setSingleLine(true);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp2.topMargin = dp(8);
        layout.addView(groupEdit, lp2);

        int targetSlot = AuraVaultManager.pickTargetSlot(ctx);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Add Account to Vault");
        b.setView(layout);
        b.setPositiveButton("Continue to Login", (d, w) ->
                AuraVaultManager.requestAddNewAccount(getParentActivity(), targetSlot, labelEdit.getText().toString(), groupEdit.getText().toString())
        );
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void runBackupExport() {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        List<File> backups = AuraVaultManager.listSessionBackups(ctx);
        AlertDialog.Builder menu = new AlertDialog.Builder(ctx);
        menu.setTitle("Session Export & Import");
        List<String> opts = new ArrayList<>();
        opts.add("Export All Account Sessions (.zip)");
        opts.add("Import Sessions From Saved Backups (" + backups.size() + " found)");
        opts.add("Import Session ZIP From Custom File Path");

        menu.setItems(opts.toArray(new CharSequence[0]), (d, which) -> {
            if (which == 0) {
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
            } else if (which == 1) {
                if (backups.isEmpty()) {
                    Toast.makeText(ctx, "No AuraGram_*.zip session backups found yet", Toast.LENGTH_LONG).show();
                    return;
                }
                String[] names = new String[backups.size()];
                for (int i = 0; i < backups.size(); i++) {
                    File f = backups.get(i);
                    names[i] = f.getName() + " (" + AuraCacheManager.formatBytes(f.length()) + ")";
                }
                AlertDialog.Builder pick = new AlertDialog.Builder(ctx);
                pick.setTitle("Choose Session Backup to Import");
                pick.setItems(names, (d2, idx) -> {
                    int count = AuraVaultManager.importVaultBackup(ctx, backups.get(idx));
                    Toast.makeText(ctx, "Imported " + count + " account session(s) into Vault", Toast.LENGTH_LONG).show();
                    reloadData();
                });
                showDialog(pick.create());
            } else if (which == 2) {
                EditText pathEdit = new EditText(ctx);
                pathEdit.setHint("/sdcard/Download/AuraGram_Session.zip");
                pathEdit.setSingleLine(true);
                LinearLayout wrap = new LinearLayout(ctx);
                wrap.setPadding(dp(20), dp(12), dp(20), dp(4));
                wrap.addView(pathEdit, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                AlertDialog.Builder inp = new AlertDialog.Builder(ctx);
                inp.setTitle("Import Session ZIP Path");
                inp.setView(wrap);
                inp.setPositiveButton("Import", (d2, w2) -> {
                    File f = new File(pathEdit.getText().toString().trim());
                    if (!f.exists()) {
                        Toast.makeText(ctx, "File not found: " + f.getAbsolutePath(), Toast.LENGTH_LONG).show();
                        return;
                    }
                    int count = AuraVaultManager.importVaultBackup(ctx, f);
                    Toast.makeText(ctx, "Imported " + count + " account session(s) into Vault", Toast.LENGTH_LONG).show();
                    reloadData();
                });
                inp.setNegativeButton("Cancel", null);
                showDialog(inp.create());
            }
        });
        showDialog(menu.create());
    }

    private TextView buildPrimaryPill(Context ctx, String label, int bgColor, int textColor) {
        TextView btn = new TextView(ctx);
        btn.setText(label);
        btn.setGravity(Gravity.CENTER);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        btn.setTypeface(AndroidUtilities.bold());
        btn.setTextColor(textColor);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(10));
        if (bgColor == Color.WHITE) {
            bg.setStroke(dp(1), 0xFFCBD5E1);
        }
        btn.setBackground(bg);
        return btn;
    }

    private static String getInitials(String name) {
        if (TextUtils.isEmpty(name)) return "A";
        String[] parts = name.trim().split("\\s+");
        if (parts.length >= 2) {
            return (parts[0].substring(0, 1) + parts[1].substring(0, 1)).toUpperCase(Locale.US);
        }
        return name.trim().substring(0, Math.min(2, name.trim().length())).toUpperCase(Locale.US);
    }

    private static int dp(float v) {
        return AndroidUtilities.dp(v);
    }
}
