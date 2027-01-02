package org.auragram;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.FileProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.LoginActivity;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Telegraph-Style 100+ Account Vault with All-Account Auto Monitor, Keep-Alive Queue & Daily Routine Tracker:
 * - Supports Detailed Card view & Compact Dense view (10-12 accounts per screen) for 100+ accounts
 * - Real cached profile photos (0 MB idle RAM) + 8-color monogram fallback
 * - Lock Main Account in Slot 1 + Active RAM Slots strip + Next Account & Next Undone cyclers
 * - Collapsible 4-Tile Auto Monitor Dashboard + Scheduled Audit + Guided Keep-Alive Queue
 * - Long-press Multi-Select Batch Mode + Off-UI-thread ZIP & Cache operations
 * - Full Light & Dark Telegram Theme adaptive
 */
public class AuraAccountVaultActivity extends BaseFragment {

    private static final int RC_IMPORT_ZIP = 9512;
    private static final String VAULT_UI_PREFS = "auragram_vault_ui";
    private static final String KEY_COMPACT_MODE = "compact_view_mode";
    private static final String KEY_MONITOR_COLLAPSED = "monitor_collapsed_v2";

    private static final int MENU_DENSITY = 1;
    private static final int MENU_ADD = 2;
    private static final int MENU_SORT = 3;
    private static final int MENU_MONITOR_SETTINGS = 4;
    private static final int MENU_KEEP_ALIVE_QUEUE = 5;
    private static final int MENU_DUPLICATES = 6;
    private static final int MENU_SYNC_CLOUD = 7;
    private static final int MENU_RESTORE_CLOUD = 8;
    private static final int MENU_EXPORT_ALL = 9;
    private static final int MENU_IMPORT_ZIP = 10;
    private static final int MENU_CLEAN_SLEEPING = 11;
    private static final int MENU_CACHE_SETTINGS = 12;
    private static final int MENU_EXPORT_CSV = 13;
    private static final int MENU_SEARCH = 14;

    private static final int SORT_DEFAULT = 0;
    private static final int SORT_IDLE = 1;
    private static final int SORT_UNREAD = 2;
    private static final int SORT_NAME = 3;
    private static final int SORT_RECENT = 4;
    private static final int SORT_SWITCHED = 5;
    private static final int SORT_CACHE = 6;
    private static final int SORT_CUSTOM = 7;
    private static final String[] SORT_LABELS = new String[]{
            "Default (Active & Pinned)",
            "Most Idle First (Inactivity Guard)",
            "Most Unread First",
            "Name (A to Z)",
            "Recently Used",
            "Most Switched",
            "Largest Storage First",
            "Custom Manual Order"
    };

    private static final ExecutorService SCAN_EXEC = Executors.newSingleThreadExecutor(AuraUiHelper.daemonFactory("AuraVaultScan"));
    private static final ExecutorService IO_EXEC = Executors.newSingleThreadExecutor(AuraUiHelper.daemonFactory("AuraVaultIo"));

    private final boolean openAddOnStart;
    private final boolean resumeKeepAlive;
    private boolean handledStartAdd = false;

    private String selectedGroup = "All";
    private String searchQuery = "";
    private int sortMode = SORT_DEFAULT;
    private boolean compactMode = false;
    private boolean monitorCollapsed = true;
    private boolean searchExpanded = false;

    private boolean batchMode = false;
    private final Set<String> selectedIds = new HashSet<>();

    private List<AuraVaultManager.AccountRecord> allAccounts = new ArrayList<>();
    private final List<AuraVaultManager.AccountRecord> displayedAccounts = new ArrayList<>();
    private AuraVaultMonitor.VaultSummary monitorSummary = new AuraVaultMonitor.VaultSummary();

    private LinearLayout groupTabsContainer;
    private LinearLayout keepAliveBanner;
    private TextView keepAliveTitleTv;
    private TextView keepAliveTimerTv;
    private TextView keepAliveToggleBtn;
    private LinearLayout batchBar;
    private TextView batchCountTv;
    private RecyclerView recyclerView;
    private VaultAdapter adapter;

    private final Handler keepAliveHandler = new Handler(Looper.getMainLooper());
    private int keepAliveCountdownSec = 0;
    private Runnable keepAliveTickRunnable;
    private volatile boolean advancingKeepAlive = false;

    public AuraAccountVaultActivity() {
        this(false, false);
    }

    public AuraAccountVaultActivity(boolean openAddOnStart) {
        this(openAddOnStart, false);
    }

    public AuraAccountVaultActivity(boolean openAddOnStart, boolean resumeKeepAlive) {
        this.openAddOnStart = openAddOnStart;
        this.resumeKeepAlive = resumeKeepAlive;
    }

    private SharedPreferences uiPrefs(Context ctx) {
        return ctx.getSharedPreferences(VAULT_UI_PREFS, Context.MODE_PRIVATE);
    }

    private AuraUiHelper.FrostedHeaderScrim headerScrim;
    private LinearLayout topControlsBar;
    private LinearLayout vaultSearchWrap;
    private LinearLayout vaultSearchPill;
    private ImageView vaultSearchIconIv;
    private EditText vaultSearchEdit;
    private TextView vaultCloseSearchBtn;

    private Activity activeHostActivity() {
        if (isFinished) return null;
        Activity act = getParentActivity();
        if (act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) {
            return null;
        }
        return act;
    }

    private void setVaultSearchOpen(boolean open) {
        searchExpanded = open;
        if (vaultSearchWrap != null) {
            vaultSearchWrap.setVisibility(open ? View.VISIBLE : View.GONE);
        }
        if (open) {
            if (vaultSearchEdit != null) {
                vaultSearchEdit.requestFocus();
                AndroidUtilities.showKeyboard(vaultSearchEdit);
            }
        } else {
            if (vaultSearchEdit != null) {
                vaultSearchEdit.setText("");
                vaultSearchEdit.clearFocus();
                AndroidUtilities.hideKeyboard(vaultSearchEdit);
            }
            if (!TextUtils.isEmpty(searchQuery)) {
                searchQuery = "";
                applyFiltersAndNotify();
            }
        }
    }

    @Override
    protected boolean useFadeDrawableForActionBar() {
        return false;
    }

    @Override
    protected void onViewCreated(View view) {
        super.onViewCreated(view);
        if (view instanceof FrameLayout && actionBar != null) {
            actionBar.setBackgroundColor(Color.TRANSPARENT);
            getBaseSimpleGlass().setViews((FrameLayout) view, actionBar, getResourceProvider());
            actionBar.setCenterTitleAndGlass(false);
            if (headerScrim != null) headerScrim.detach();
            headerScrim = AuraUiHelper.attachFrostedHeaderScrim((FrameLayout) view, actionBar);
        }
    }

    private void refreshThemeSurface() {
        if (headerScrim != null) headerScrim.refresh();
        if (fragmentView != null) fragmentView.setBackgroundColor(AuraUiHelper.pageBg());
        if (topControlsBar != null) topControlsBar.setBackgroundColor(AuraUiHelper.pageBg());
        if (vaultSearchPill != null) vaultSearchPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), 0, 22));
        if (vaultSearchIconIv != null) vaultSearchIconIv.setColorFilter(AuraUiHelper.textSecondary(), PorterDuff.Mode.SRC_IN);
        if (vaultCloseSearchBtn != null) vaultCloseSearchBtn.setTextColor(AuraUiHelper.textSecondary());
        if (vaultSearchEdit != null) {
            vaultSearchEdit.setTextColor(AuraUiHelper.textPrimary());
            vaultSearchEdit.setHintTextColor(AuraUiHelper.textSecondary());
        }
        if (keepAliveBanner != null) keepAliveBanner.setBackgroundColor(AuraUiHelper.softAmberBg());
        if (keepAliveTitleTv != null) keepAliveTitleTv.setTextColor(AuraUiHelper.softAmberText());
        if (keepAliveTimerTv != null) keepAliveTimerTv.setTextColor(AuraUiHelper.textSecondary());
        if (keepAliveToggleBtn != null) {
            keepAliveToggleBtn.setTextColor(AuraUiHelper.softAmberText());
            keepAliveToggleBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.cardBg(), 0, 12));
        }
        if (batchBar != null) batchBar.setBackgroundColor(AuraUiHelper.softBlueBg());
        if (batchCountTv != null) batchCountTv.setTextColor(AuraUiHelper.softBlueText());
        if (batchBar != null && batchBar.getChildCount() > 1 && batchBar.getChildAt(1) instanceof HorizontalScrollView) {
            HorizontalScrollView hsv = (HorizontalScrollView) batchBar.getChildAt(1);
            if (hsv.getChildCount() > 0 && hsv.getChildAt(0) instanceof LinearLayout) {
                LinearLayout row = (LinearLayout) hsv.getChildAt(0);
                for (int i = 0; i < row.getChildCount(); i++) {
                    View ch = row.getChildAt(i);
                    if (ch instanceof TextView) {
                        TextView tv = (TextView) ch;
                        CharSequence lbl = tv.getText();
                        String s = lbl != null ? lbl.toString() : "";
                        if (s.startsWith("Done")) {
                            tv.setTextColor(AuraUiHelper.softGreenText());
                            tv.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softGreenBg(), 0, 10));
                        } else if (s.startsWith("Overdue")) {
                            tv.setTextColor(AuraUiHelper.softAmberText());
                            tv.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.cardBg(), 0, 10));
                        } else if (s.startsWith("Del") || s.startsWith("Remove")) {
                            tv.setTextColor(AuraUiHelper.softRedText());
                            tv.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softRedBg(), 0, 10));
                        } else {
                            tv.setTextColor(AuraUiHelper.softBlueText());
                            tv.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.cardBg(), 0, 10));
                        }
                    }
                }
            }
        }
        if (actionBar != null) {
            actionBar.setTitleColor(AuraUiHelper.textPrimary());
            actionBar.setSubtitleColor(AuraUiHelper.textSecondary());
            actionBar.setItemsColor(AuraUiHelper.textPrimary(), false);
        }
        Activity act = getParentActivity();
        if (act != null) rebuildGroupTabs(act);
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    @Override
    public ArrayList<org.telegram.ui.ActionBar.ThemeDescription> getThemeDescriptions() {
        ArrayList<org.telegram.ui.ActionBar.ThemeDescription> list = super.getThemeDescriptions();
        if (list == null) list = new ArrayList<>();
        list.add(new org.telegram.ui.ActionBar.ThemeDescription(null, 0, null, null, null,
                this::refreshThemeSurface, org.telegram.ui.ActionBar.Theme.key_windowBackgroundGray));
        list.add(new org.telegram.ui.ActionBar.ThemeDescription(null, 0, null, null, null,
                this::refreshThemeSurface, org.telegram.ui.ActionBar.Theme.key_featuredStickers_addButton));
        return list;
    }

    @Override
    public View createView(Context context) {
        compactMode = uiPrefs(context).getBoolean(KEY_COMPACT_MODE, false);
        monitorCollapsed = uiPrefs(context).getBoolean(KEY_MONITOR_COLLAPSED, true);
        sortMode = uiPrefs(context).getInt("sort_mode", SORT_DEFAULT);

        actionBar.setAddToContainer(false);
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(false);
        actionBar.setCastShadows(false);
        actionBar.setBackgroundColor(Color.TRANSPARENT);
        actionBar.setTitleColor(AuraUiHelper.textPrimary());
        actionBar.setSubtitleColor(AuraUiHelper.textSecondary());
        actionBar.setItemsColor(AuraUiHelper.textPrimary(), false);
        actionBar.setSearchTextColor(AuraUiHelper.textPrimary(), false);
        actionBar.setSearchTextColor(AuraUiHelper.textSecondary(), true);
        actionBar.setTitle("Account Vault");
        actionBar.setSubtitle("Scanning accounts...");

        ActionBarMenu menu = actionBar.createMenu();
        View searchBtn = menu.addItem(MENU_SEARCH, R.drawable.msg_search);
        if (searchBtn != null) searchBtn.setContentDescription("Search accounts");
        View addBtn = menu.addItem(MENU_ADD, R.drawable.msg_add);
        if (addBtn != null) addBtn.setContentDescription("Add Telegram account");
        ActionBarMenuItem more = menu.addItem(0, R.drawable.ic_ab_other);
        if (more != null) more.setContentDescription("More vault options");
        final org.telegram.ui.ActionBar.ActionBarMenuSubItem densitySubItem = more.addSubItem(
                MENU_DENSITY, R.drawable.aura_ic_density, compactMode ? "Detailed Card View" : "Compact 100+ View");
        more.addSubItem(MENU_SORT, R.drawable.aura_ic_general, "Sort Accounts");
        more.addSubItem(MENU_MONITOR_SETTINGS, R.drawable.aura_ic_monitor, "Auto Monitor Rules & Log");
        more.addSubItem(MENU_KEEP_ALIVE_QUEUE, R.drawable.aura_ic_keepalive, "Start Keep-Alive Queue");
        more.addSubItem(MENU_DUPLICATES, R.drawable.aura_ic_shield, "Find Duplicates & Ghosts");
        more.addSubItem(MENU_SYNC_CLOUD, R.drawable.aura_ic_cloud_upload, "Sync All to Firebase Cloud");
        more.addSubItem(MENU_RESTORE_CLOUD, R.drawable.aura_ic_cloud_download, "Restore from Firebase Cloud");
        more.addSubItem(MENU_EXPORT_ALL, R.drawable.msg_archive, "Export All Sessions (.zip)");
        more.addSubItem(MENU_EXPORT_CSV, R.drawable.msg_info, "Export Fleet Summary (.csv)");
        more.addSubItem(MENU_IMPORT_ZIP, R.drawable.msg_folders, "Import Sessions (.zip)");
        more.addSubItem(MENU_CLEAN_SLEEPING, R.drawable.msg_clear, "Clean Sleeping Caches");
        more.addSubItem(MENU_CACHE_SETTINGS, R.drawable.settings_data, "Cache & Auto-Clean Settings");

        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                Context act = getParentActivity();
                if (id == -1) {
                    if (searchExpanded) {
                        setVaultSearchOpen(false);
                        return;
                    }
                    if (batchMode) {
                        exitBatchMode();
                    } else {
                        finishFragment();
                    }
                    return;
                }
                if (act == null) return;
                switch (id) {
                    case MENU_SEARCH:
                        setVaultSearchOpen(!searchExpanded);
                        break;
                    case MENU_DENSITY:
                        compactMode = !compactMode;
                        uiPrefs(act).edit().putBoolean(KEY_COMPACT_MODE, compactMode).apply();
                        if (densitySubItem != null) {
                            densitySubItem.setText(compactMode ? "Detailed Card View" : "Compact 100+ View");
                        }
                        AuraUiHelper.showInfoBulletin(AuraAccountVaultActivity.this,
                                compactMode ? "Compact 100+ View" : "Detailed Card View");
                        if (adapter != null) adapter.notifyDataSetChanged();
                        break;
                    case MENU_ADD:
                        showAddAccountDialog();
                        break;
                    case MENU_SORT:
                        showSortDialog(act);
                        break;
                    case MENU_MONITOR_SETTINGS:
                        showAutoMonitorDialog(act);
                        break;
                    case MENU_KEEP_ALIVE_QUEUE:
                        showKeepAliveSetupDialog(act);
                        break;
                    case MENU_DUPLICATES:
                        showDuplicatesAndGhostsDialog(act);
                        break;
                    case MENU_SYNC_CLOUD:
                        triggerCloudSync(act);
                        break;
                    case MENU_RESTORE_CLOUD:
                        triggerCloudRestore(act);
                        break;
                    case MENU_EXPORT_ALL:
                        runExportAllAsync(act);
                        break;
                    case MENU_EXPORT_CSV:
                        runExportCsvAsync(act);
                        break;
                    case MENU_IMPORT_ZIP:
                        showImportOptions(act);
                        break;
                    case MENU_CLEAN_SLEEPING:
                        runCleanSleepingAsync(act);
                        break;
                    case MENU_CACHE_SETTINGS:
                        presentFragment(new AuraCacheManagerActivity());
                        break;
                }
            }
        });

        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(AuraUiHelper.pageBg());
        final int headerTopInset = AndroidUtilities.statusBarHeight + ActionBar.getCurrentActionBarHeight() + AndroidUtilities.dp(6);

        LinearLayout contentCol = new LinearLayout(context);
        contentCol.setOrientation(LinearLayout.VERTICAL);
        contentCol.setPadding(0, headerTopInset, 0, 0);

        // 1. Pinned Search + Telegraph Group Tabs + Daily Routine Strip
        topControlsBar = buildTopControlsBar(context);
        contentCol.addView(topControlsBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // 2. Keep-Alive Active Queue Banner
        keepAliveBanner = buildKeepAliveBanner(context);
        keepAliveBanner.setVisibility(View.GONE);
        contentCol.addView(keepAliveBanner, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // 3. Multi-Select Batch Action Bar
        batchBar = buildBatchBar(context);
        batchBar.setVisibility(View.GONE);
        contentCol.addView(batchBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // 4. Recycling List for 100+ accounts (clear ActionBar top +, zero overlapping FAB)
        recyclerView = new RecyclerView(context);
        recyclerView.setLayoutManager(new LinearLayoutManager(context));
        recyclerView.setClipToPadding(false);
        recyclerView.setPadding(0, AndroidUtilities.dp(8), 0, AndroidUtilities.dp(18) + AndroidUtilities.navigationBarHeight);
        adapter = new VaultAdapter();
        recyclerView.setAdapter(adapter);
        recyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(RecyclerView rv, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING && searchExpanded) {
                    AndroidUtilities.hideKeyboard(rv);
                }
            }
        });
        contentCol.addView(recyclerView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(contentCol, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        fragmentView = root;
        org.telegram.ui.Components.Bulletin.addDelegate(this, new org.telegram.ui.Components.Bulletin.Delegate() {
            @Override
            public int getBottomOffset(int tag) {
                return AndroidUtilities.navigationBarHeight;
            }
        });
        refreshVaultAsync(context);
        return fragmentView;
    }

    @Override
    public boolean onBackPressed(boolean invoked) {
        if (searchExpanded) {
            if (invoked) setVaultSearchOpen(false);
            return false;
        }
        if (batchMode) {
            if (invoked) exitBatchMode();
            return false;
        }
        return super.onBackPressed(invoked);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (headerScrim != null) headerScrim.refresh();
        Activity act = getParentActivity();
        if (act != null) {
            refreshVaultAsync(act);
            syncKeepAliveBanner(act);
            if (openAddOnStart && !handledStartAdd) {
                handledStartAdd = true;
                AndroidUtilities.runOnUIThread(this::showAddAccountDialog, 150);
            }
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        stopKeepAliveTicker();
    }

    @Override
    public void onFragmentDestroy() {
        if (vaultSearchEdit != null) {
            try { AndroidUtilities.hideKeyboard(vaultSearchEdit); } catch (Throwable ignore) {}
        }
        if (headerScrim != null) {
            headerScrim.detach();
            headerScrim = null;
        }
        org.telegram.ui.Components.Bulletin.removeDelegate(this);
        stopKeepAliveTicker();
        super.onFragmentDestroy();
    }

    private LinearLayout buildTopControlsBar(Context ctx) {
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(AuraUiHelper.pageBg());

        // Toggleable Floating White Search Capsule (matches Telegram Search Chats & Aura Store)
        vaultSearchWrap = new LinearLayout(ctx);
        vaultSearchWrap.setOrientation(LinearLayout.VERTICAL);
        vaultSearchWrap.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(2), AndroidUtilities.dp(12), AndroidUtilities.dp(6));
        vaultSearchWrap.setVisibility(View.GONE);

        vaultSearchPill = new LinearLayout(ctx);
        vaultSearchPill.setOrientation(LinearLayout.HORIZONTAL);
        vaultSearchPill.setGravity(Gravity.CENTER_VERTICAL);
        vaultSearchPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), 0, 22));
        vaultSearchPill.setElevation(AndroidUtilities.dp(2));
        vaultSearchPill.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(2), AndroidUtilities.dp(8), AndroidUtilities.dp(2));

        vaultSearchIconIv = new ImageView(ctx);
        vaultSearchIconIv.setImageResource(R.drawable.msg_search);
        vaultSearchIconIv.setColorFilter(AuraUiHelper.textSecondary(), PorterDuff.Mode.SRC_IN);
        vaultSearchPill.addView(vaultSearchIconIv, LayoutHelper.createLinear(18, 18, Gravity.CENTER_VERTICAL));

        vaultSearchEdit = new EditText(ctx);
        vaultSearchEdit.setHint("Search name, @user, phone, group...");
        vaultSearchEdit.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        vaultSearchEdit.setTextColor(AuraUiHelper.textPrimary());
        vaultSearchEdit.setHintTextColor(AuraUiHelper.textSecondary());
        vaultSearchEdit.setBackground(null);
        vaultSearchEdit.setSingleLine(true);
        vaultSearchEdit.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH | android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        vaultSearchEdit.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(6), AndroidUtilities.dp(8));
        vaultSearchEdit.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                AndroidUtilities.hideKeyboard(vaultSearchEdit);
                vaultSearchEdit.clearFocus();
                return true;
            }
            return false;
        });
        vaultSearchEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                searchQuery = s != null ? s.toString().trim() : "";
                applyFiltersAndNotify();
            }
        });
        vaultSearchPill.addView(vaultSearchEdit, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        vaultCloseSearchBtn = new TextView(ctx);
        vaultCloseSearchBtn.setText("\u2715");
        vaultCloseSearchBtn.setContentDescription("Close search");
        vaultCloseSearchBtn.setGravity(Gravity.CENTER);
        vaultCloseSearchBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
        vaultCloseSearchBtn.setTextColor(AuraUiHelper.textSecondary());
        vaultCloseSearchBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(Color.TRANSPARENT, 0, 18));
        vaultCloseSearchBtn.setOnClickListener(v -> {
            AuraUiHelper.hapticTap(v);
            if (!TextUtils.isEmpty(searchQuery) && vaultSearchEdit != null) {
                vaultSearchEdit.setText("");
            } else {
                setVaultSearchOpen(false);
            }
        });
        vaultSearchPill.addView(vaultCloseSearchBtn, LayoutHelper.createLinear(36, 36, Gravity.CENTER_VERTICAL));
        vaultSearchWrap.addView(vaultSearchPill, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        bar.addView(vaultSearchWrap, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Clean floating filter pills directly on page background (Telegram 13.4.6 style)
        HorizontalScrollView tabsScroll = new HorizontalScrollView(ctx);
        tabsScroll.setHorizontalScrollBarEnabled(false);
        tabsScroll.setClipToPadding(false);
        groupTabsContainer = new LinearLayout(ctx);
        groupTabsContainer.setOrientation(LinearLayout.HORIZONTAL);
        groupTabsContainer.setGravity(Gravity.CENTER_VERTICAL);
        groupTabsContainer.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(2), AndroidUtilities.dp(12), AndroidUtilities.dp(6));
        tabsScroll.addView(groupTabsContainer, new HorizontalScrollView.LayoutParams(
                HorizontalScrollView.LayoutParams.WRAP_CONTENT, HorizontalScrollView.LayoutParams.WRAP_CONTENT));
        bar.addView(tabsScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        return bar;
    }

    private LinearLayout buildKeepAliveBanner(Context ctx) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.CENTER_VERTICAL);
        wrap.setBackgroundColor(AuraUiHelper.softAmberBg());
        wrap.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(10), AndroidUtilities.dp(8));

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);

        keepAliveTitleTv = new TextView(ctx);
        keepAliveTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        keepAliveTitleTv.setTypeface(AndroidUtilities.bold());
        keepAliveTitleTv.setTextColor(AuraUiHelper.softAmberText());
        keepAliveTitleTv.setSingleLine(true);
        keepAliveTitleTv.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(keepAliveTitleTv);

        keepAliveTimerTv = new TextView(ctx);
        keepAliveTimerTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        keepAliveTimerTv.setTextColor(AuraUiHelper.textSecondary());
        keepAliveTimerTv.setSingleLine(true);
        keepAliveTimerTv.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(keepAliveTimerTv);

        wrap.addView(textCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        keepAliveToggleBtn = makeActionChip(ctx, "Auto", AuraUiHelper.cardBg(), AuraUiHelper.softAmberText(), v -> {
            boolean next = !AuraVaultMonitor.isKeepAliveAutoCycle(ctx);
            AuraVaultMonitor.setKeepAliveAutoCycle(ctx, next);
            syncKeepAliveBanner(ctx);
        });
        wrap.addView(keepAliveToggleBtn);

        wrap.addView(makeActionChip(ctx, "Next \u203A", 0xFFD97706, Color.WHITE, v -> advanceKeepAliveStep(ctx)));
        wrap.addView(makeActionChip(ctx, "Stop", AuraUiHelper.softRedBg(), AuraUiHelper.softRedText(), v -> {
            AuraVaultMonitor.stopKeepAliveQueue(ctx);
            stopKeepAliveTicker();
            syncKeepAliveBanner(ctx);
        }));
        return wrap;
    }

    private void syncKeepAliveBanner(Context ctx) {
        if (keepAliveBanner == null) return;
        if (!AuraVaultMonitor.isKeepAliveActive(ctx)) {
            keepAliveBanner.setVisibility(View.GONE);
            stopKeepAliveTicker();
            return;
        }
        keepAliveBanner.setVisibility(View.VISIBLE);
        int[] prog = AuraVaultMonitor.getKeepAliveProgress(ctx);
        String curId = AuraVaultMonitor.getKeepAliveCurrentId(ctx);
        String title = curId;
        for (AuraVaultManager.AccountRecord r : allAccounts) {
            if (curId.equals(r.id)) {
                title = r.getEffectiveTitle();
                break;
            }
        }
        keepAliveTitleTv.setText("Queue " + prog[0] + "/" + prog[1] + " · " + title);
        boolean auto = AuraVaultMonitor.isKeepAliveAutoCycle(ctx);
        keepAliveToggleBtn.setText(auto ? "Auto" : "Paused");

        if (!auto) {
            stopKeepAliveTicker();
            keepAliveTimerTv.setText("Paused · Tap Next when ready");
        } else if (keepAliveTickRunnable == null) {
            keepAliveCountdownSec = AuraVaultMonitor.getKeepAliveDelaySec(ctx);
            startKeepAliveTicker(ctx);
        } else {
            keepAliveTimerTv.setText("Syncing dialogs · " + keepAliveCountdownSec + "s");
        }
    }

    private void startKeepAliveTicker(Context ctx) {
        stopKeepAliveTicker();
        final Context app = ctx.getApplicationContext();
        keepAliveTickRunnable = new Runnable() {
            @Override
            public void run() {
                if (!AuraVaultMonitor.isKeepAliveActive(app) || getParentActivity() == null) {
                    stopKeepAliveTicker();
                    return;
                }
                if (!AuraVaultMonitor.isKeepAliveAutoCycle(app)) {
                    if (keepAliveTimerTv != null) keepAliveTimerTv.setText("Paused · Tap Next when ready");
                    return;
                }
                if (keepAliveCountdownSec > 0) {
                    if (keepAliveTimerTv != null) {
                        keepAliveTimerTv.setText("Refreshing Telegram session · " + keepAliveCountdownSec + "s");
                    }
                    keepAliveCountdownSec--;
                    keepAliveHandler.postDelayed(this, 1000L);
                } else {
                    advanceKeepAliveStep(app);
                }
            }
        };
        keepAliveHandler.post(keepAliveTickRunnable);
    }

    private void stopKeepAliveTicker() {
        if (keepAliveTickRunnable != null) {
            keepAliveHandler.removeCallbacks(keepAliveTickRunnable);
            keepAliveTickRunnable = null;
        }
    }

    private void advanceKeepAliveStep(Context ctx) {
        if (advancingKeepAlive || ctx == null) return;
        advancingKeepAlive = true;
        stopKeepAliveTicker();
        final Context app = ctx.getApplicationContext();
        IO_EXEC.execute(() -> {
            String nextId = "";
            try {
                String curId = AuraVaultMonitor.getKeepAliveCurrentId(app);
                if (!TextUtils.isEmpty(curId)) {
                    AuraVaultManager.syncActiveSlotsFromLive(app);
                    synchronized (AuraVaultManager.class) {
                        List<AuraVaultManager.AccountRecord> list = AuraVaultManager.loadAccounts(app);
                        for (AuraVaultManager.AccountRecord r : list) {
                            if (curId.equals(r.id)) {
                                r.lastUsedMs = System.currentTimeMillis();
                                break;
                            }
                        }
                        AuraVaultManager.saveAccounts(app, list);
                    }
                }
                nextId = AuraVaultMonitor.markKeepAliveCurrentDoneAndPeekNext(app);
                while (!TextUtils.isEmpty(nextId) && !AuraVaultManager.hasValidSleepingSession(app, nextId)) {
                    String skipped = AuraVaultMonitor.markKeepAliveCurrentDoneAndPeekNext(app);
                    if (TextUtils.equals(skipped, nextId)) { nextId = ""; break; }
                    nextId = skipped;
                }
            } catch (Throwable ignore) {
            }
            final String finalNextId = nextId;
            AndroidUtilities.runOnUIThread(() -> {
                advancingKeepAlive = false;
                Activity act = getParentActivity();
                if (isFinished || act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
                if (TextUtils.isEmpty(finalNextId)) {
                    AuraUiHelper.showSuccessBulletin(AuraAccountVaultActivity.this, "Keep-Alive Queue finished!");
                    refreshVaultAsync(act);
                    syncKeepAliveBanner(act);
                    return;
                }
                int slot = AuraVaultManager.pickTargetSlot(act);
                AuraVaultManager.requestActivateForKeepAlive(act, finalNextId, slot);
            });
        });
    }

    private LinearLayout buildBatchBar(Context ctx) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.CENTER_VERTICAL);
        wrap.setBackgroundColor(AuraUiHelper.softBlueBg());
        wrap.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(12), AndroidUtilities.dp(8));

        batchCountTv = new TextView(ctx);
        batchCountTv.setText("0 sel");
        batchCountTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        batchCountTv.setTypeface(AndroidUtilities.bold());
        batchCountTv.setTextColor(AuraUiHelper.softBlueText());
        wrap.addView(batchCountTv, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 8, 0));

        HorizontalScrollView actionsScroll = new HorizontalScrollView(ctx);
        actionsScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout actions = new LinearLayout(ctx);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.addView(makeActionChip(ctx, "All", AuraUiHelper.cardBg(), AuraUiHelper.softBlueText(), v -> {
            for (AuraVaultManager.AccountRecord r : displayedAccounts) selectedIds.add(r.id);
            updateBatchUi();
        }));
        actions.addView(makeActionChip(ctx, "Overdue", AuraUiHelper.cardBg(), AuraUiHelper.softAmberText(), v -> {
            for (AuraVaultManager.AccountRecord r : allAccounts) {
                AuraVaultMonitor.AccountHealth h = monitorSummary.byId.get(r.id);
                if (h != null && h.idleWarning) selectedIds.add(r.id);
            }
            updateBatchUi();
        }));
        actions.addView(makeActionChip(ctx, "Unsynced", AuraUiHelper.cardBg(), AuraUiHelper.softBlueText(), v -> {
            for (AuraVaultManager.AccountRecord r : allAccounts) {
                if (r.cloudSyncedMs <= 0) selectedIds.add(r.id);
            }
            updateBatchUi();
        }));
        actions.addView(makeActionChip(ctx, "Group", AuraUiHelper.cardBg(), AuraUiHelper.softBlueText(), v -> batchMoveGroupDialog(ctx)));
        actions.addView(makeActionChip(ctx, "Note", AuraUiHelper.cardBg(), AuraUiHelper.softBlueText(), v -> batchSetNoteDialog(ctx)));
        actions.addView(makeActionChip(ctx, "Pin", AuraUiHelper.cardBg(), AuraUiHelper.softBlueText(), v -> {
            int n = AuraVaultManager.batchSetPinned(ctx, selectedIds, true);
            AuraUiHelper.showSuccessBulletin(AuraAccountVaultActivity.this, "Pinned " + n + " account(s)");
            exitBatchMode();
            refreshVaultAsync(ctx);
        }));
        actions.addView(makeActionChip(ctx, "Done \u2713", AuraUiHelper.softGreenBg(), AuraUiHelper.softGreenText(), v -> {
            int n = AuraVaultManager.batchSetDoneToday(ctx, selectedIds, true);
            AuraUiHelper.showSuccessBulletin(AuraAccountVaultActivity.this, "Marked " + n + " done today");
            exitBatchMode();
            refreshVaultAsync(ctx);
        }));
        actions.addView(makeActionChip(ctx, "Reset \u2713", AuraUiHelper.cardBg(), AuraUiHelper.softAmberText(), v -> {
            int n = AuraVaultManager.batchSetDoneToday(ctx, selectedIds, false);
            AuraUiHelper.showInfoBulletin(AuraAccountVaultActivity.this, "Reset daily status for " + n + " account(s)");
            exitBatchMode();
            refreshVaultAsync(ctx);
        }));
        actions.addView(makeActionChip(ctx, "Clean", AuraUiHelper.cardBg(), AuraUiHelper.softBlueText(), v -> batchCleanCachesAsync(ctx)));
        actions.addView(makeActionChip(ctx, "Export ZIP", AuraUiHelper.cardBg(), AuraUiHelper.softBlueText(), v -> batchExportAsync(ctx)));
        actions.addView(makeActionChip(ctx, "Delete", AuraUiHelper.softRedBg(), AuraUiHelper.softRedText(), v -> batchDeleteDialog(ctx)));
        actions.addView(makeActionChip(ctx, "Exit", AuraUiHelper.accentBlue(), Color.WHITE, v -> exitBatchMode()));

        actionsScroll.addView(actions);
        wrap.addView(actionsScroll, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return wrap;
    }

    private TextView makeActionChip(Context ctx, String label, int bgCol, int txtCol, View.OnClickListener onClick) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setSingleLine(true);
        tv.setMaxWidth(AndroidUtilities.dp(110));
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setTextColor(txtCol);
        tv.setBackground(AuraUiHelper.makeRippleRoundedDrawable(bgCol, AuraUiHelper.cardBorder(), 10));
        tv.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(5), AndroidUtilities.dp(10), AndroidUtilities.dp(5));
        tv.setOnClickListener(onClick);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = AndroidUtilities.dp(6);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void refreshVaultAsync(Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        SCAN_EXEC.execute(() -> {
            AuraVaultManager.syncActiveSlotsFromLive(app);
            List<AuraVaultManager.AccountRecord> loaded = AuraVaultManager.loadAccounts(app);
            AuraVaultMonitor.VaultSummary sum = AuraVaultMonitor.scanAllSync(app);
            AuraVaultMonitor.maybePostIdleAlertWithSummaryAsync(app, sum);
            AndroidUtilities.runOnUIThread(() -> {
                Activity act = getParentActivity();
                if (act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
                allAccounts = loaded;
                monitorSummary = sum;
                if (actionBar != null) {
                    String sub = sum.totalCount + (sum.totalCount == 1 ? " account \u00B7 " : " accounts \u00B7 ")
                            + sum.activeCount + "/" + AuraConfig.maxActiveSlots + " active";
                    actionBar.setSubtitle(sub);
                }
                rebuildGroupTabs(act);
                applyFiltersAndNotify();
                syncKeepAliveBanner(act);
            });
        });
    }

    private void rebuildGroupTabs(Context ctx) {
        if (groupTabsContainer == null) return;
        groupTabsContainer.removeAllViews();

        int pinnedCount = 0;
        int undoneCount = 0;
        Map<String, Integer> groupCounts = new LinkedHashMap<>();
        for (AuraVaultManager.AccountRecord r : allAccounts) {
            if (r.pinned) pinnedCount++;
            if (!AuraVaultManager.isDoneToday(ctx, r)) undoneCount++;
            String g = TextUtils.isEmpty(r.group) ? AuraVaultManager.DEFAULT_GROUP : r.group;
            Integer cur = groupCounts.get(g);
            groupCounts.put(g, cur == null ? 1 : cur + 1);
        }

        addGroupTab(ctx, "All", "All (" + allAccounts.size() + ")", false);
        addGroupTab(ctx, "Active", "Active (" + monitorSummary.activeCount + ")", false);
        addGroupTab(ctx, "Pinned", "Pinned (" + pinnedCount + ")", false);

        int attn = monitorSummary.attentionCount();
        if (attn > 0 || "Attention".equals(selectedGroup)) {
            addGroupTab(ctx, "Attention", "Attention (" + attn + ")", true);
        }
        addGroupTab(ctx, "Undone", "Undone (" + undoneCount + ")", false);
        if (monitorSummary.unsyncedCount > 0 || "Unsynced".equals(selectedGroup)) {
            addGroupTab(ctx, "Unsynced", "Unsynced (" + monitorSummary.unsyncedCount + ")", false);
        }
        boolean matchedGroup = "All".equalsIgnoreCase(selectedGroup)
                || "Active".equalsIgnoreCase(selectedGroup)
                || "Pinned".equalsIgnoreCase(selectedGroup)
                || "Attention".equalsIgnoreCase(selectedGroup)
                || "Undone".equalsIgnoreCase(selectedGroup)
                || "Unsynced".equalsIgnoreCase(selectedGroup);
        for (Map.Entry<String, Integer> e : groupCounts.entrySet()) {
            addGroupTab(ctx, e.getKey(), e.getKey() + " (" + e.getValue() + ")", false);
            if (e.getKey().equalsIgnoreCase(selectedGroup)) matchedGroup = true;
        }
        if (!matchedGroup && !TextUtils.isEmpty(selectedGroup)) {
            addGroupTab(ctx, selectedGroup, selectedGroup + " (0)", false);
        }

        TextView newGrp = new TextView(ctx);
        newGrp.setText("+ Group");
        newGrp.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        newGrp.setTypeface(AndroidUtilities.bold());
        newGrp.setTextColor(AuraUiHelper.softBlueText());
        newGrp.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 15));
        newGrp.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(6), AndroidUtilities.dp(12), AndroidUtilities.dp(6));
        newGrp.setOnClickListener(v -> promptCreateGroupFilter(ctx));
        groupTabsContainer.addView(newGrp);
    }

    private void addGroupTab(Context ctx, String key, String label, boolean warningStyle) {
        boolean sel = key.equalsIgnoreCase(selectedGroup);
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        tv.setTypeface(sel ? AndroidUtilities.bold() : Typeface.DEFAULT);
        int bgCol = sel
                ? (warningStyle ? 0xFFD97706 : AuraUiHelper.accentBlue())
                : (warningStyle ? AuraUiHelper.softAmberBg() : AuraUiHelper.cardBg());
        int txtCol = sel
                ? Color.WHITE
                : (warningStyle ? AuraUiHelper.softAmberText() : AuraUiHelper.textPrimary());
        tv.setTextColor(txtCol);
        tv.setBackground(AuraUiHelper.makeRippleRoundedDrawable(bgCol, 0, 16));
        tv.setElevation(sel ? AndroidUtilities.dp(1) : AndroidUtilities.dp(1));
        tv.setPadding(AndroidUtilities.dp(13), AndroidUtilities.dp(6.5f), AndroidUtilities.dp(13), AndroidUtilities.dp(6.5f));
        tv.setOnClickListener(v -> {
            selectedGroup = key;
            rebuildGroupTabs(ctx);
            applyFiltersAndNotify();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = AndroidUtilities.dp(6);
        groupTabsContainer.addView(tv, lp);
    }

    private void applyFiltersAndNotify() {
        Context ctx = getParentActivity();
        displayedAccounts.clear();
        String q = searchQuery != null ? searchQuery.toLowerCase(Locale.US) : "";
        for (AuraVaultManager.AccountRecord r : allAccounts) {
            AuraVaultMonitor.AccountHealth h = monitorSummary.byId.get(r.id);
            if ("Active".equals(selectedGroup) && r.activeSlot < 0) continue;
            if ("Pinned".equals(selectedGroup) && !r.pinned) continue;
            if ("Attention".equals(selectedGroup) && (h == null || !h.needsAttention())) continue;
            if ("Undone".equals(selectedGroup) && ctx != null && AuraVaultManager.isDoneToday(ctx, r)) continue;
            if ("Unsynced".equals(selectedGroup) && r.cloudSyncedMs > 0) continue;
            if (!"All".equals(selectedGroup) && !"Active".equals(selectedGroup) && !"Pinned".equals(selectedGroup)
                    && !"Attention".equals(selectedGroup) && !"Undone".equals(selectedGroup) && !"Unsynced".equals(selectedGroup)) {
                String g = TextUtils.isEmpty(r.group) ? AuraVaultManager.DEFAULT_GROUP : r.group;
                if (!selectedGroup.equalsIgnoreCase(g)) continue;
            }
            if (!q.isEmpty()) {
                String hay = (r.getEffectiveTitle() + " " + r.displayName + " " + r.username + " "
                        + r.phone + " " + r.group + " " + (r.note != null ? r.note : "")).toLowerCase(Locale.US);
                if (!hay.contains(q)) continue;
            }
            displayedAccounts.add(r);
        }

        Collections.sort(displayedAccounts, (a, b) -> {
            AuraVaultMonitor.AccountHealth ha = monitorSummary.byId.get(a.id);
            AuraVaultMonitor.AccountHealth hb = monitorSummary.byId.get(b.id);
            if (sortMode == SORT_CUSTOM) {
                return Integer.compare(a.sortOrder, b.sortOrder);
            }
            if (sortMode == SORT_NAME) {
                return a.getEffectiveTitle().compareToIgnoreCase(b.getEffectiveTitle());
            }
            if (sortMode == SORT_IDLE) {
                int ia = ha != null ? ha.idleDays : 0;
                int ib = hb != null ? hb.idleDays : 0;
                if (ia != ib) return Integer.compare(ib, ia);
            }
            if (sortMode == SORT_UNREAD) {
                int ua = ha != null ? ha.unreadCount : a.lastUnreadCount;
                int ub = hb != null ? hb.unreadCount : b.lastUnreadCount;
                if (ua != ub) return Integer.compare(ub, ua);
            }
            if (sortMode == SORT_SWITCHED) {
                if (a.switchCount != b.switchCount) return Integer.compare(b.switchCount, a.switchCount);
            }
            if (sortMode == SORT_CACHE) {
                long ca = ha != null ? (ha.cacheBytes + ha.dbBytes) : 0L;
                long cb = hb != null ? (hb.cacheBytes + hb.dbBytes) : 0L;
                if (ca != cb) return Long.compare(cb, ca);
            }
            if (sortMode == SORT_RECENT) {
                return Long.compare(b.lastUsedMs, a.lastUsedMs);
            }
            boolean aAct = a.activeSlot >= 0;
            boolean bAct = b.activeSlot >= 0;
            if (aAct != bAct) return aAct ? -1 : 1;
            if (a.pinned != b.pinned) return a.pinned ? -1 : 1;
            return Long.compare(b.lastUsedMs, a.lastUsedMs);
        });

        if (adapter != null) adapter.notifyDataSetChanged();
    }

    private void exitBatchMode() {
        batchMode = false;
        selectedIds.clear();
        updateBatchUi();
    }

    private void updateBatchUi() {
        if (batchBar != null) {
            batchBar.setVisibility(batchMode ? View.VISIBLE : View.GONE);
        }
        if (batchCountTv != null) {
            batchCountTv.setText(selectedIds.size() + " sel");
        }
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    // ---- Adapter ----
    private class VaultAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

        private static final int TYPE_HEADER = 0;
        private static final int TYPE_ACCOUNT_DETAILED = 1;
        private static final int TYPE_ACCOUNT_COMPACT = 2;
        private static final int TYPE_EMPTY = 3;

        @Override
        public int getItemCount() {
            return 1 + Math.max(1, displayedAccounts.size());
        }

        @Override
        public int getItemViewType(int position) {
            if (position == 0) return TYPE_HEADER;
            if (displayedAccounts.isEmpty()) return TYPE_EMPTY;
            return compactMode ? TYPE_ACCOUNT_COMPACT : TYPE_ACCOUNT_DETAILED;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context ctx = parent.getContext();
            if (viewType == TYPE_HEADER) return new SimpleHolder(buildDashboardHeader(ctx));
            if (viewType == TYPE_EMPTY) return new SimpleHolder(buildEmptyView(ctx));
            if (viewType == TYPE_ACCOUNT_COMPACT) return new CompactHolder(ctx);
            return new AccountHolder(ctx);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            int type = getItemViewType(position);
            if (type == TYPE_HEADER) {
                bindDashboardHeader((LinearLayout) holder.itemView);
            } else if (type == TYPE_EMPTY) {
                bindEmptyView((LinearLayout) holder.itemView);
            } else if (type == TYPE_ACCOUNT_COMPACT) {
                ((CompactHolder) holder).bind(displayedAccounts.get(position - 1));
            } else {
                ((AccountHolder) holder).bind(displayedAccounts.get(position - 1));
            }
        }
    }

    private static class SimpleHolder extends RecyclerView.ViewHolder {
        SimpleHolder(@NonNull View itemView) {
            super(itemView);
        }
    }

    private View buildDashboardHeader(Context ctx) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(2), AndroidUtilities.dp(12), AndroidUtilities.dp(6));
        return wrap;
    }

    private void bindDashboardHeader(LinearLayout wrap) {
        Context ctx = wrap.getContext();
        wrap.removeAllViews();

        // Card 1: Active RAM Slots + Slot-1 Lock + Next Account
        LinearLayout slotsCard = new LinearLayout(ctx);
        slotsCard.setOrientation(LinearLayout.VERTICAL);
        slotsCard.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), 0, 16));
        slotsCard.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(12), AndroidUtilities.dp(14), AndroidUtilities.dp(12));

        LinearLayout scTop = new LinearLayout(ctx);
        scTop.setOrientation(LinearLayout.HORIZONTAL);
        scTop.setGravity(Gravity.CENTER_VERTICAL);

        TextView scTitle = new TextView(ctx);
        scTitle.setText("Active Slots (" + monitorSummary.activeCount + "/" + AuraConfig.maxActiveSlots + ")");
        scTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        scTitle.setTypeface(AndroidUtilities.bold());
        scTitle.setSingleLine(true);
        scTitle.setEllipsize(TextUtils.TruncateAt.END);
        scTitle.setTextColor(AuraUiHelper.textPrimary());
        scTop.addView(scTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (AuraConfig.maxActiveSlots >= 2) {
            boolean locked = AuraVaultManager.isSlotOneLocked(ctx);
            TextView lockBtn = new TextView(ctx);
            lockBtn.setText(locked ? "Slot 1 Locked" : "Lock Slot 1");
            lockBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            lockBtn.setTypeface(AndroidUtilities.bold());
            lockBtn.setTextColor(locked ? AuraUiHelper.softGreenText() : AuraUiHelper.textSecondary());
            lockBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(
                    locked ? AuraUiHelper.softGreenBg() : AuraUiHelper.surfaceAltBg(), AuraUiHelper.cardBorder(), 10));
            lockBtn.setPadding(AndroidUtilities.dp(9), AndroidUtilities.dp(4), AndroidUtilities.dp(9), AndroidUtilities.dp(4));
            lockBtn.setOnClickListener(v -> {
                AuraVaultManager.setSlotOneLocked(ctx, !locked);
                AuraUiHelper.showInfoBulletin(AuraAccountVaultActivity.this,
                        !locked ? "Main Slot 1 locked \u00B7 accounts rotate in Slot 2" : "Slot 1 unlocked");
                adapter.notifyItemChanged(0);
            });
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT);
            lLp.rightMargin = AndroidUtilities.dp(6);
            scTop.addView(lockBtn, lLp);
        }

        TextView nextBtn = new TextView(ctx);
        nextBtn.setText("Next \u203A");
        nextBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        nextBtn.setTypeface(AndroidUtilities.bold());
        nextBtn.setTextColor(AuraUiHelper.softBlueText());
        nextBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 10));
        nextBtn.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(4), AndroidUtilities.dp(10), AndroidUtilities.dp(4));
        nextBtn.setOnClickListener(v -> cycleNextInGroup(ctx));
        scTop.addView(nextBtn);
        slotsCard.addView(scTop, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        LinearLayout slotTilesRow = new LinearLayout(ctx);
        slotTilesRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        srLp.topMargin = AndroidUtilities.dp(10);

        int maxSlots = Math.max(1, Math.min(2, AuraConfig.maxActiveSlots));
        boolean slot1Locked = AuraVaultManager.isSlotOneLocked(ctx);
        for (int s = 0; s < maxSlots; s++) {
            final int slotIdx = s;
            final AuraVaultManager.AccountRecord slotRec = findRecordInSlot(slotIdx);
            LinearLayout tile = new LinearLayout(ctx);
            tile.setOrientation(LinearLayout.HORIZONTAL);
            tile.setGravity(Gravity.CENTER_VERTICAL);
            boolean isFocused = slotRec != null && slotIdx == UserConfig.selectedAccount;
            tile.setBackground(AuraUiHelper.makeRippleRoundedDrawable(
                    isFocused ? AuraUiHelper.softGreenBg() : AuraUiHelper.surfaceAltBg(),
                    isFocused ? 0xFF22C55E : AuraUiHelper.cardBorder(), 12));
            tile.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(10), AndroidUtilities.dp(8));

            if (slotRec != null) {
                tile.addView(AuraUiHelper.createAccountAvatar(ctx, slotRec, 32, true, slotIdx == 0 && slot1Locked, 0),
                        LayoutHelper.createLinear(32, 32, Gravity.CENTER_VERTICAL));

                LinearLayout tc = new LinearLayout(ctx);
                tc.setOrientation(LinearLayout.VERTICAL);
                TextView tName = new TextView(ctx);
                tName.setText(slotRec.getEffectiveTitle());
                tName.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
                tName.setTypeface(AndroidUtilities.bold());
                tName.setTextColor(AuraUiHelper.textPrimary());
                tName.setSingleLine(true);
                tName.setEllipsize(TextUtils.TruncateAt.END);
                tc.addView(tName);

                TextView tSub = new TextView(ctx);
                String tag = (slotIdx == 0 && slot1Locked) ? " · Locked" : (isFocused ? " · Current" : " · Warm");
                tSub.setText("Slot " + (slotIdx + 1) + tag);
                tSub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
                tSub.setTextColor(AuraUiHelper.softGreenText());
                tSub.setSingleLine(true);
                tSub.setEllipsize(TextUtils.TruncateAt.END);
                tc.addView(tSub);

                LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                tcLp.leftMargin = AndroidUtilities.dp(8);
                tile.addView(tc, tcLp);
                tile.setOnClickListener(v -> activateAccount(slotRec));
            } else {
                TextView emptyTv = new TextView(ctx);
                emptyTv.setText("+ Slot " + (slotIdx + 1) + " \u00B7 Empty\nTap to sign in");
                emptyTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
                emptyTv.setTextColor(AuraUiHelper.textSecondary());
                tile.addView(emptyTv);
                tile.setOnClickListener(v -> presentFragment(new LoginActivity(slotIdx)));
            }

            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (s > 0) tLp.leftMargin = AndroidUtilities.dp(8);
            slotTilesRow.addView(tile, tLp);
        }
        slotsCard.addView(slotTilesRow, srLp);
        wrap.addView(slotsCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Card 2: Sleek Collapsible Auto Monitor (default 1-line bar; hairline metrics when expanded)
        int warnDays = AuraVaultMonitor.getIdleWarnDays(ctx);
        int attnCount = monitorSummary.attentionCount();
        boolean hasIssues = attnCount > 0;

        LinearLayout monCard = new LinearLayout(ctx);
        monCard.setOrientation(LinearLayout.VERTICAL);
        monCard.setBackground(AuraUiHelper.makeRoundedDrawable(
                AuraUiHelper.cardBg(),
                hasIssues ? 0xFFF59E0B : 0, 16));
        monCard.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(11), AndroidUtilities.dp(14), AndroidUtilities.dp(11));

        LinearLayout mTop = new LinearLayout(ctx);
        mTop.setOrientation(LinearLayout.HORIZONTAL);
        mTop.setGravity(Gravity.CENTER_VERTICAL);

        TextView mTitle = new TextView(ctx);
        mTitle.setText("Auto Monitor");
        mTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        mTitle.setTypeface(AndroidUtilities.bold());
        mTitle.setTextColor(AuraUiHelper.textPrimary());
        mTop.addView(mTitle);

        TextView mStatus = new TextView(ctx);
        mStatus.setText(hasIssues ? (attnCount + " Alert") : "All Healthy");
        mStatus.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        mStatus.setTypeface(AndroidUtilities.bold());
        mStatus.setTextColor(hasIssues ? AuraUiHelper.softAmberText() : AuraUiHelper.softGreenText());
        mStatus.setBackground(AuraUiHelper.makeRoundedDrawable(hasIssues ? AuraUiHelper.softAmberBg() : AuraUiHelper.softGreenBg(), 0, 9));
        mStatus.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(2), AndroidUtilities.dp(8), AndroidUtilities.dp(2));
        LinearLayout.LayoutParams msLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        msLp.leftMargin = AndroidUtilities.dp(8);
        mTop.addView(mStatus, msLp);

        View mSpacer = new View(ctx);
        mTop.addView(mSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView cfgBtn = new TextView(ctx);
        cfgBtn.setText("Rules & Log");
        cfgBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        cfgBtn.setTypeface(AndroidUtilities.bold());
        cfgBtn.setTextColor(AuraUiHelper.softBlueText());
        cfgBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(Color.TRANSPARENT, 0, 8));
        cfgBtn.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(4), AndroidUtilities.dp(8), AndroidUtilities.dp(4));
        cfgBtn.setOnClickListener(v -> showAutoMonitorDialog(ctx));
        mTop.addView(cfgBtn);

        TextView collapseBtn = new TextView(ctx);
        collapseBtn.setText(monitorCollapsed ? "\u25BE" : "\u25B4");
        collapseBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        collapseBtn.setTextColor(AuraUiHelper.textSecondary());
        collapseBtn.setPadding(AndroidUtilities.dp(6), AndroidUtilities.dp(2), AndroidUtilities.dp(2), AndroidUtilities.dp(2));
        mTop.addView(collapseBtn);

        mTop.setOnClickListener(v -> {
            monitorCollapsed = !monitorCollapsed;
            uiPrefs(ctx).edit().putBoolean(KEY_MONITOR_COLLAPSED, monitorCollapsed).apply();
            adapter.notifyItemChanged(0);
        });
        monCard.addView(mTop, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        if (!monitorCollapsed) {
            LinearLayout metricsRow = new LinearLayout(ctx);
            metricsRow.setOrientation(LinearLayout.HORIZONTAL);
            metricsRow.setGravity(Gravity.CENTER_VERTICAL);
            metricsRow.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.surfaceAltBg(), 0, 12));
            metricsRow.setPadding(AndroidUtilities.dp(4), AndroidUtilities.dp(8), AndroidUtilities.dp(4), AndroidUtilities.dp(8));
            LinearLayout.LayoutParams mrLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            mrLp.topMargin = AndroidUtilities.dp(10);

            int syncedCount = Math.max(0, monitorSummary.totalCount - monitorSummary.unsyncedCount);
            metricsRow.addView(makeMetricTile(
                    ctx,
                    monitorSummary.idleWarnCount > 0 ? (monitorSummary.idleWarnCount + " due") : "0 due",
                    warnDays + "d Guard",
                    monitorSummary.idleWarnCount > 0 ? AuraUiHelper.softAmberText() : AuraUiHelper.softGreenText(),
                    v -> {
                        selectedGroup = monitorSummary.idleWarnCount > 0 ? "Attention" : "All";
                        rebuildGroupTabs(ctx);
                        applyFiltersAndNotify();
                    }), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            metricsRow.addView(makeMetricDivider(ctx));

            int sessAlerts = monitorSummary.sessionIssueCount + monitorSummary.duplicateGhostCount;
            metricsRow.addView(makeMetricTile(
                    ctx,
                    sessAlerts == 0 ? (monitorSummary.totalCount + " OK") : (sessAlerts + " Issue"),
                    "Sessions",
                    sessAlerts > 0 ? AuraUiHelper.softRedText() : AuraUiHelper.softGreenText(),
                    v -> {
                        if (monitorSummary.duplicateGhostCount > 0) {
                            showDuplicatesAndGhostsDialog(ctx);
                        } else {
                            refreshVaultAsync(ctx);
                            AuraUiHelper.showInfoBulletin(AuraAccountVaultActivity.this,
                                    "Rescanned " + monitorSummary.totalCount + " accounts");
                        }
                    }), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            metricsRow.addView(makeMetricDivider(ctx));

            metricsRow.addView(makeMetricTile(
                    ctx,
                    syncedCount + "/" + monitorSummary.totalCount,
                    "Cloud Sync",
                    AuraUiHelper.softBlueText(),
                    v -> {
                        if (AuraFirebaseCloud.isSignedIn(ctx)) {
                            triggerCloudSync(ctx);
                        } else {
                            presentFragment(new AuraCloudActivity());
                        }
                    }), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            metricsRow.addView(makeMetricDivider(ctx));

            metricsRow.addView(makeMetricTile(
                    ctx,
                    AuraCacheManager.formatBytes(monitorSummary.totalCacheBytes + monitorSummary.totalDbBytes),
                    "Vault Size",
                    AuraUiHelper.textPrimary(),
                    v -> runCleanSleepingAsync(ctx)), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            monCard.addView(metricsRow, mrLp);

            // Action row: Start Keep-Alive Queue + Audit Scan
            LinearLayout kaRow = new LinearLayout(ctx);
            kaRow.setOrientation(LinearLayout.HORIZONTAL);
            kaRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams kaLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            kaLp.topMargin = AndroidUtilities.dp(10);

            TextView kaBtn = new TextView(ctx);
            kaBtn.setText(monitorSummary.idleWarnCount > 0
                    ? ("Keep-Alive Queue (" + monitorSummary.idleWarnCount + " due)")
                    : "Keep-Alive Queue");
            kaBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            kaBtn.setSingleLine(true);
            kaBtn.setEllipsize(TextUtils.TruncateAt.END);
            kaBtn.setMaxWidth(AndroidUtilities.dp(200));
            kaBtn.setTypeface(AndroidUtilities.bold());
            kaBtn.setTextColor(monitorSummary.idleWarnCount > 0 ? AuraUiHelper.softAmberText() : AuraUiHelper.softBlueText());
            kaBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(
                    monitorSummary.idleWarnCount > 0 ? AuraUiHelper.softAmberBg() : AuraUiHelper.softBlueBg(), 0, 10));
            kaBtn.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(6), AndroidUtilities.dp(10), AndroidUtilities.dp(6));
            kaBtn.setOnClickListener(v -> showKeepAliveSetupDialog(ctx));
            kaRow.addView(kaBtn);

            View sp2 = new View(ctx);
            kaRow.addView(sp2, new LinearLayout.LayoutParams(0, 1, 1f));

            TextView scanNow = new TextView(ctx);
            String lastStr = monitorSummary.lastScanMs > 0 ? AuraVaultMonitor.formatRelativeTime(monitorSummary.lastScanMs) : "Now";
            scanNow.setText("Scan \u00B7 " + lastStr);
            scanNow.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            scanNow.setTextColor(AuraUiHelper.textSecondary());
            scanNow.setBackground(AuraUiHelper.makeRippleRoundedDrawable(Color.TRANSPARENT, 0, 8));
            scanNow.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(4), AndroidUtilities.dp(4), AndroidUtilities.dp(4));
            scanNow.setOnClickListener(v -> {
                SCAN_EXEC.execute(() -> {
                    AuraVaultMonitor.runScheduledAuditSync(ctx.getApplicationContext());
                    AndroidUtilities.runOnUIThread(() -> {
                        Activity act = activeHostActivity();
                        if (act != null) {
                            refreshVaultAsync(act);
                            AuraUiHelper.showSuccessBulletin(AuraAccountVaultActivity.this, "Audit scan complete");
                        }
                    });
                });
            });
            kaRow.addView(scanNow);
            monCard.addView(kaRow, kaLp);
        }

        LinearLayout.LayoutParams mcLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mcLp.topMargin = AndroidUtilities.dp(8);
        wrap.addView(monCard, mcLp);

        // Card 3: Scrollable Daily Routine Strip (replaces pinned chrome clutter)
        if (!allAccounts.isEmpty()) {
            LinearLayout routineCard = new LinearLayout(ctx);
            routineCard.setOrientation(LinearLayout.HORIZONTAL);
            routineCard.setGravity(Gravity.CENTER_VERTICAL);
            routineCard.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), 0, 16));
            routineCard.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(9), AndroidUtilities.dp(10), AndroidUtilities.dp(9));

            TextView progTv = new TextView(ctx);
            progTv.setText(monitorSummary.doneTodayCount + "/" + monitorSummary.totalCount + " done");
            progTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            progTv.setTypeface(AndroidUtilities.bold());
            progTv.setTextColor(AuraUiHelper.textSecondary());
            progTv.setSingleLine(true);
            progTv.setEllipsize(TextUtils.TruncateAt.END);
            routineCard.addView(progTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView routineBtn = new TextView(ctx);
            routineBtn.setText("Routine");
            routineBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            routineBtn.setTypeface(AndroidUtilities.bold());
            routineBtn.setTextColor(AuraUiHelper.softGreenText());
            routineBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softGreenBg(), 0, 10));
            routineBtn.setPadding(AndroidUtilities.dp(9), AndroidUtilities.dp(4), AndroidUtilities.dp(9), AndroidUtilities.dp(4));
            routineBtn.setOnClickListener(v -> {
                AuraVaultManager.AccountRecord cur = findRecordInSlot(UserConfig.selectedAccount);
                if (cur == null && !allAccounts.isEmpty()) cur = allAccounts.get(0);
                showDailyBotRoutineDialog(ctx, cur);
            });
            LinearLayout.LayoutParams rbLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rbLp.rightMargin = AndroidUtilities.dp(5);
            routineCard.addView(routineBtn, rbLp);

            TextView sortBtn = new TextView(ctx);
            sortBtn.setText("Sort \u25BE");
            sortBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            sortBtn.setTypeface(AndroidUtilities.bold());
            sortBtn.setTextColor(AuraUiHelper.textPrimary());
            sortBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.surfaceAltBg(), AuraUiHelper.cardBorder(), 10));
            sortBtn.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(4), AndroidUtilities.dp(8), AndroidUtilities.dp(4));
            sortBtn.setOnClickListener(v -> showSortDialog(ctx));
            LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            sbLp.rightMargin = AndroidUtilities.dp(5);
            routineCard.addView(sortBtn, sbLp);

            TextView nextUndoneBtn = new TextView(ctx);
            nextUndoneBtn.setText("Next \u203A");
            nextUndoneBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            nextUndoneBtn.setTypeface(AndroidUtilities.bold());
            nextUndoneBtn.setTextColor(AuraUiHelper.softBlueText());
            nextUndoneBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 10));
            nextUndoneBtn.setPadding(AndroidUtilities.dp(9), AndroidUtilities.dp(4), AndroidUtilities.dp(9), AndroidUtilities.dp(4));
            nextUndoneBtn.setOnClickListener(v -> jumpNextUndone(ctx));
            routineCard.addView(nextUndoneBtn);

            LinearLayout.LayoutParams rcLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rcLp.topMargin = AndroidUtilities.dp(8);
            wrap.addView(routineCard, rcLp);
        }
    }

    private View makeMetricDivider(Context ctx) {
        View d = new View(ctx);
        d.setBackgroundColor(AuraUiHelper.dividerCol());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(1, AndroidUtilities.dp(28));
        lp.gravity = Gravity.CENTER_VERTICAL;
        d.setLayoutParams(lp);
        return d;
    }

    private LinearLayout makeMetricTile(Context ctx, String value, String label, int valColor, View.OnClickListener onClick) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackground(AuraUiHelper.makeRippleRoundedDrawable(Color.TRANSPARENT, 0, 10));
        box.setPadding(AndroidUtilities.dp(4), AndroidUtilities.dp(4), AndroidUtilities.dp(4), AndroidUtilities.dp(4));
        box.setOnClickListener(onClick);

        TextView vTv = new TextView(ctx);
        vTv.setText(value);
        vTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        vTv.setTypeface(AndroidUtilities.bold());
        vTv.setTextColor(valColor);
        vTv.setSingleLine(true);
        vTv.setEllipsize(TextUtils.TruncateAt.END);
        vTv.setGravity(Gravity.CENTER);
        box.addView(vTv);

        TextView lTv = new TextView(ctx);
        lTv.setText(label);
        lTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        lTv.setTextColor(AuraUiHelper.textSecondary());
        lTv.setSingleLine(true);
        lTv.setEllipsize(TextUtils.TruncateAt.END);
        lTv.setGravity(Gravity.CENTER);
        lTv.setPadding(0, AndroidUtilities.dp(2), 0, 0);
        box.addView(lTv);
        return box;
    }

    private View buildEmptyView(Context ctx) {
        LinearLayout empty = new LinearLayout(ctx);
        empty.setOrientation(LinearLayout.VERTICAL);
        empty.setLayoutParams(new RecyclerView.LayoutParams(
                RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT));
        return empty;
    }

    private void bindEmptyView(LinearLayout empty) {
        empty.removeAllViews();
        final Context ctx = empty.getContext();
        if (allAccounts.isEmpty()) {
            empty.addView(AuraUiHelper.createEmptyStateCard(
                    ctx,
                    R.drawable.aura_ic_vault,
                    "Your Account Vault is empty",
                    "Manage 100+ Telegram accounts smoothly while only keeping " + AuraConfig.maxActiveSlots + " active in memory.",
                    "Add Account", this::showAddAccountDialog,
                    "Restore Cloud", () -> triggerCloudRestore(ctx)
            ));
        } else {
            String title = !TextUtils.isEmpty(searchQuery)
                    ? ("No accounts match \"" + searchQuery.trim() + "\"")
                    : ("No accounts in \"" + selectedGroup + "\"");
            empty.addView(AuraUiHelper.createEmptyStateCard(
                    ctx,
                    R.drawable.msg_search,
                    title,
                    "Try another search term or switch back to all accounts.",
                    "Show All Accounts", () -> {
                        selectedGroup = "All";
                        setVaultSearchOpen(false);
                        rebuildGroupTabs(ctx);
                        applyFiltersAndNotify();
                    },
                    null, null
            ));
        }
    }

    // ---- Detailed Card Holder (Zero Clipping) ----
    private class AccountHolder extends RecyclerView.ViewHolder {
        final LinearLayout card;
        final FrameLayout avatarSlot;
        final TextView titleTv;
        final TextView doneBtn;
        final TextView subTv;
        final LinearLayout pillsRow;
        final TextView noteTv;
        final TextView actionBtn;
        final TextView moreBtn;

        AccountHolder(Context ctx) {
            super(new FrameLayout(ctx));
            FrameLayout outer = (FrameLayout) itemView;
            outer.setLayoutParams(new RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT));
            outer.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(4), AndroidUtilities.dp(12), AndroidUtilities.dp(4));

            card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(10), AndroidUtilities.dp(10));

            LinearLayout topRow = new LinearLayout(ctx);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);

            avatarSlot = new FrameLayout(ctx);
            topRow.addView(avatarSlot, LayoutHelper.createLinear(46, 46, Gravity.CENTER_VERTICAL));

            LinearLayout center = new LinearLayout(ctx);
            center.setOrientation(LinearLayout.VERTICAL);

            LinearLayout titleRow = new LinearLayout(ctx);
            titleRow.setOrientation(LinearLayout.HORIZONTAL);
            titleRow.setGravity(Gravity.CENTER_VERTICAL);

            titleTv = new TextView(ctx);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.2f);
            titleTv.setTypeface(AndroidUtilities.bold());
            titleTv.setTextColor(AuraUiHelper.textPrimary());
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            titleRow.addView(titleTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            center.addView(titleRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            subTv = new TextView(ctx);
            subTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.2f);
            subTv.setTextColor(AuraUiHelper.textSecondary());
            subTv.setSingleLine(true);
            subTv.setEllipsize(TextUtils.TruncateAt.END);
            subTv.setPadding(0, AndroidUtilities.dp(2), 0, 0);
            center.addView(subTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            cLp.leftMargin = AndroidUtilities.dp(11);
            cLp.rightMargin = AndroidUtilities.dp(6);
            topRow.addView(center, cLp);

            actionBtn = new TextView(ctx);
            actionBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            actionBtn.setTypeface(AndroidUtilities.bold());
            actionBtn.setSingleLine(true);
            actionBtn.setMaxWidth(AndroidUtilities.dp(88));
            actionBtn.setEllipsize(TextUtils.TruncateAt.END);
            actionBtn.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(6), AndroidUtilities.dp(10), AndroidUtilities.dp(6));
            topRow.addView(actionBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));

            doneBtn = new TextView(ctx);
            doneBtn.setText("\u2713");
            doneBtn.setContentDescription("Toggle done today");
            doneBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
            doneBtn.setTypeface(AndroidUtilities.bold());
            doneBtn.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                    AndroidUtilities.dp(28), AndroidUtilities.dp(28));
            dLp.leftMargin = AndroidUtilities.dp(6);
            dLp.gravity = Gravity.CENTER_VERTICAL;
            topRow.addView(doneBtn, dLp);

            moreBtn = new TextView(ctx);
            moreBtn.setText("\u22EE");
            moreBtn.setContentDescription("Account options");
            moreBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
            moreBtn.setTypeface(AndroidUtilities.bold());
            moreBtn.setTextColor(AuraUiHelper.textSecondary());
            moreBtn.setGravity(Gravity.CENTER);
            moreBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(Color.TRANSPARENT, 0, 14));
            moreBtn.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(4), AndroidUtilities.dp(6), AndroidUtilities.dp(4));
            topRow.addView(moreBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));

            card.addView(topRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            // Full-width metadata & pills row so pills/storage/time never crush on 720x1280 phones!
            pillsRow = new LinearLayout(ctx);
            pillsRow.setOrientation(LinearLayout.HORIZONTAL);
            pillsRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            prLp.topMargin = AndroidUtilities.dp(7);
            prLp.leftMargin = AndroidUtilities.dp(55);
            card.addView(pillsRow, prLp);

            noteTv = new TextView(ctx);
            noteTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            noteTv.setTextColor(AuraUiHelper.textSecondary());
            noteTv.setSingleLine(true);
            noteTv.setEllipsize(TextUtils.TruncateAt.END);
            noteTv.setPadding(AndroidUtilities.dp(55), AndroidUtilities.dp(4), 0, 0);
            card.addView(noteTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            outer.addView(card, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }

        void bind(final AuraVaultManager.AccountRecord rec) {
            Context ctx = card.getContext();
            boolean isSel = batchMode && selectedIds.contains(rec.id);
            AuraVaultMonitor.AccountHealth health = monitorSummary.byId.get(rec.id);

            int cardFill = isSel ? AuraUiHelper.softBlueBg() : AuraUiHelper.cardBg();
            int cardStroke = isSel ? AuraUiHelper.accentBlue() : 0;
            card.setBackground(AuraUiHelper.makeRippleRoundedDrawable(cardFill, cardStroke, 16));

            int alertDot = 0;
            if (health != null) {
                if (!health.sessionValid) alertDot = 0xFFEF4444;
                else if (health.idleWarning || health.isDuplicateOrGhost) alertDot = 0xFFF59E0B;
            }
            avatarSlot.removeAllViews();
            avatarSlot.addView(AuraUiHelper.createAccountAvatar(ctx, rec, 46, rec.activeSlot >= 0, rec.pinned, alertDot),
                    LayoutHelper.createFrame(46, 46, Gravity.CENTER));
            if (isSel) {
                TextView chk = new TextView(ctx);
                chk.setText("\u2713");
                chk.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
                chk.setTypeface(AndroidUtilities.bold());
                chk.setTextColor(Color.WHITE);
                chk.setGravity(Gravity.CENTER);
                GradientDrawable cb = new GradientDrawable();
                cb.setShape(GradientDrawable.OVAL);
                cb.setColor(0xDD1E88E5);
                chk.setBackground(cb);
                avatarSlot.addView(chk, LayoutHelper.createFrame(46, 46, Gravity.CENTER));
            }

            titleTv.setText(rec.getEffectiveTitle());
            titleTv.setTextColor(AuraUiHelper.textPrimary());
            noteTv.setTextColor(AuraUiHelper.textSecondary());
            moreBtn.setTextColor(AuraUiHelper.textSecondary());

            final boolean done = AuraVaultManager.isDoneToday(ctx, rec);
            doneBtn.setText("\u2713");
            if (done) {
                doneBtn.setTextColor(Color.WHITE);
                doneBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(0xFF16A34A, 0, 13));
            } else {
                int sCol = AuraUiHelper.textSecondary();
                doneBtn.setTextColor(Color.argb(115, Color.red(sCol), Color.green(sCol), Color.blue(sCol)));
                doneBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(Color.TRANSPARENT, AuraUiHelper.cardBorder(), 13));
            }
            doneBtn.setOnClickListener(v -> {
                if (batchMode) {
                    handleCardClick(rec);
                    return;
                }
                AuraVaultManager.setDoneToday(ctx, rec.id, !done);
                refreshVaultAsync(ctx);
            });

            String sub = rec.getEffectiveSubtitle();
            if (rec.switchCount > 0) {
                sub = sub + " \u00B7 " + rec.switchCount + "x";
            }
            subTv.setText(sub);
            subTv.setTextColor(AuraUiHelper.textSecondary());

            // Cap to <= 2 pills so @username and MB · time never truncate on 720px phones
            pillsRow.removeAllViews();
            String alertText = null;
            int alertBg = 0;
            int alertTxt = 0;
            if (health != null) {
                if (!health.sessionValid) {
                    alertText = "No Session";
                    alertBg = AuraUiHelper.softRedBg();
                    alertTxt = AuraUiHelper.softRedText();
                } else if (health.isDuplicateOrGhost) {
                    alertText = "Duplicate";
                    alertBg = AuraUiHelper.softAmberBg();
                    alertTxt = AuraUiHelper.softAmberText();
                } else if (health.idleWarning) {
                    alertText = health.idleDays + "d idle";
                    alertBg = health.idleCritical ? AuraUiHelper.softRedBg() : AuraUiHelper.softAmberBg();
                    alertTxt = health.idleCritical ? AuraUiHelper.softRedText() : AuraUiHelper.softAmberText();
                } else if (health.bloatedCache) {
                    alertText = "Large Cache";
                    alertBg = AuraUiHelper.softAmberBg();
                    alertTxt = AuraUiHelper.softAmberText();
                }
            }
            if (alertText != null) {
                addMetaPill(ctx, pillsRow, alertText, alertBg, alertTxt);
            } else {
                if (rec.activeSlot >= 0) {
                    addMetaPill(ctx, pillsRow, "S" + (rec.activeSlot + 1), AuraUiHelper.softGreenBg(), AuraUiHelper.softGreenText());
                } else {
                    addMetaPill(ctx, pillsRow, "Sleep", AuraUiHelper.softGrayBg(), AuraUiHelper.softGrayText());
                }
                String grp = TextUtils.isEmpty(rec.group) ? AuraVaultManager.DEFAULT_GROUP : rec.group;
                if (rec.cloudSyncedMs > 0) {
                    addMetaPill(ctx, pillsRow, "Cloud", AuraUiHelper.softBlueBg(), AuraUiHelper.softBlueText());
                } else if (!AuraVaultManager.DEFAULT_GROUP.equalsIgnoreCase(grp)) {
                    addMetaPill(ctx, pillsRow, grp, AuraUiHelper.softGrayBg(), AuraUiHelper.softGrayText());
                } else {
                    addMetaPill(ctx, pillsRow, "Local", AuraUiHelper.softGrayBg(), AuraUiHelper.textSecondary());
                }
            }

            long bytes = health != null ? (health.cacheBytes + health.dbBytes) : 0L;
            String when = rec.activeSlot >= 0 ? "Active" : AuraVaultMonitor.formatRelativeTime(rec.lastUsedMs > 0 ? rec.lastUsedMs : rec.createdMs);
            TextView tail = new TextView(ctx);
            tail.setText(bytes > 0 ? (AuraCacheManager.formatBytes(bytes) + " \u00B7 " + when) : when);
            tail.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            tail.setTextColor(AuraUiHelper.textSecondary());
            tail.setSingleLine(true);
            tail.setEllipsize(TextUtils.TruncateAt.END);
            pillsRow.addView(tail, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            if (!TextUtils.isEmpty(rec.note)) {
                noteTv.setVisibility(View.VISIBLE);
                noteTv.setText(rec.note);
            } else {
                noteTv.setVisibility(View.GONE);
            }

            int unread = health != null ? health.unreadCount : rec.lastUnreadCount;
            if (rec.activeSlot >= 0) {
                if (unread > 0) {
                    actionBtn.setText(unread + " new");
                    actionBtn.setTextColor(Color.WHITE);
                    actionBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 10));
                } else {
                    actionBtn.setText(rec.activeSlot == UserConfig.selectedAccount ? "Current" : "Open");
                    actionBtn.setTextColor(AuraUiHelper.softGreenText());
                    actionBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softGreenBg(), 0, 10));
                }
            } else {
                actionBtn.setText("Switch");
                actionBtn.setTextColor(AuraUiHelper.softBlueText());
                actionBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 10));
            }
            actionBtn.setOnClickListener(v -> handleCardClick(rec));

            moreBtn.setOnClickListener(v -> showAccountItemOptions(moreBtn, rec));
            card.setOnClickListener(v -> handleCardClick(rec));
            card.setOnLongClickListener(v -> handleCardLongClick(rec));
        }
    }

    // ---- Compact Dense Holder (100+ Accounts Fast Scan) ----
    private class CompactHolder extends RecyclerView.ViewHolder {
        final LinearLayout row;
        final FrameLayout avatarSlot;
        final TextView nameTv;
        final TextView statusPill;
        final TextView actionBtn;
        final TextView moreBtn;

        CompactHolder(Context ctx) {
            super(new FrameLayout(ctx));
            FrameLayout outer = (FrameLayout) itemView;
            outer.setLayoutParams(new RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT));
            outer.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(2.5f), AndroidUtilities.dp(12), AndroidUtilities.dp(2.5f));

            row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(8), AndroidUtilities.dp(8));

            avatarSlot = new FrameLayout(ctx);
            row.addView(avatarSlot, LayoutHelper.createLinear(34, 34, Gravity.CENTER_VERTICAL));

            nameTv = new TextView(ctx);
            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
            nameTv.setTypeface(AndroidUtilities.bold());
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            nLp.leftMargin = AndroidUtilities.dp(10);
            nLp.rightMargin = AndroidUtilities.dp(6);
            row.addView(nameTv, nLp);

            statusPill = new TextView(ctx);
            statusPill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            statusPill.setTypeface(AndroidUtilities.bold());
            statusPill.setSingleLine(true);
            statusPill.setMaxWidth(AndroidUtilities.dp(92));
            statusPill.setEllipsize(TextUtils.TruncateAt.END);
            statusPill.setPadding(AndroidUtilities.dp(7), AndroidUtilities.dp(3), AndroidUtilities.dp(7), AndroidUtilities.dp(3));
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            sLp.rightMargin = AndroidUtilities.dp(6);
            row.addView(statusPill, sLp);

            actionBtn = new TextView(ctx);
            actionBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            actionBtn.setTypeface(AndroidUtilities.bold());
            actionBtn.setSingleLine(true);
            actionBtn.setMaxWidth(AndroidUtilities.dp(86));
            actionBtn.setEllipsize(TextUtils.TruncateAt.END);
            actionBtn.setPadding(AndroidUtilities.dp(9), AndroidUtilities.dp(4), AndroidUtilities.dp(9), AndroidUtilities.dp(4));
            row.addView(actionBtn);

            moreBtn = new TextView(ctx);
            moreBtn.setText("\u22EE");
            moreBtn.setContentDescription("Account options");
            moreBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17);
            moreBtn.setTextColor(AuraUiHelper.textSecondary());
            moreBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(Color.TRANSPARENT, 0, 12));
            moreBtn.setPadding(AndroidUtilities.dp(7), AndroidUtilities.dp(2), AndroidUtilities.dp(5), AndroidUtilities.dp(2));
            row.addView(moreBtn);

            outer.addView(row, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }

        void bind(final AuraVaultManager.AccountRecord rec) {
            Context ctx = row.getContext();
            boolean isSel = batchMode && selectedIds.contains(rec.id);
            AuraVaultMonitor.AccountHealth health = monitorSummary.byId.get(rec.id);
            row.setBackground(AuraUiHelper.makeRippleRoundedDrawable(
                    isSel ? AuraUiHelper.softBlueBg() : AuraUiHelper.cardBg(),
                    isSel ? AuraUiHelper.accentBlue() : 0, 14));

            avatarSlot.removeAllViews();
            int alertDot = (health != null && !health.sessionValid) ? 0xFFEF4444
                    : ((health != null && health.idleWarning) ? 0xFFF59E0B : 0);
            avatarSlot.addView(AuraUiHelper.createAccountAvatar(ctx, rec, 34, rec.activeSlot >= 0, rec.pinned, alertDot),
                    LayoutHelper.createFrame(34, 34, Gravity.CENTER));
            if (isSel) {
                TextView chk = new TextView(ctx);
                chk.setText("\u2713");
                chk.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
                chk.setTypeface(AndroidUtilities.bold());
                chk.setTextColor(Color.WHITE);
                chk.setGravity(Gravity.CENTER);
                GradientDrawable cb = new GradientDrawable();
                cb.setShape(GradientDrawable.OVAL);
                cb.setColor(0xDD1E88E5);
                chk.setBackground(cb);
                avatarSlot.addView(chk, LayoutHelper.createFrame(34, 34, Gravity.CENTER));
            }

            nameTv.setText(rec.getEffectiveTitle());
            nameTv.setTextColor(AuraUiHelper.textPrimary());
            moreBtn.setTextColor(AuraUiHelper.textSecondary());

            boolean done = AuraVaultManager.isDoneToday(ctx, rec);
            if (health != null && !health.sessionValid) {
                statusPill.setText("Alert");
                statusPill.setTextColor(AuraUiHelper.softRedText());
                statusPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softRedBg(), 0, 8));
            } else if (health != null && health.idleWarning) {
                statusPill.setText(health.idleDays + "d idle");
                statusPill.setTextColor(AuraUiHelper.softAmberText());
                statusPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softAmberBg(), 0, 8));
            } else if (done) {
                statusPill.setText("\u2713 Done");
                statusPill.setTextColor(AuraUiHelper.softGreenText());
                statusPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softGreenBg(), 0, 8));
            } else {
                statusPill.setText(TextUtils.isEmpty(rec.group) ? "General" : rec.group);
                statusPill.setTextColor(AuraUiHelper.softGrayText());
                statusPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softGrayBg(), 0, 8));
            }

            if (rec.activeSlot >= 0) {
                int unread = health != null ? health.unreadCount : rec.lastUnreadCount;
                actionBtn.setText(unread > 0 ? String.valueOf(unread) : ("S" + (rec.activeSlot + 1)));
                actionBtn.setTextColor(unread > 0 ? Color.WHITE : AuraUiHelper.softGreenText());
                actionBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(unread > 0 ? AuraUiHelper.accentBlue() : AuraUiHelper.softGreenBg(), 0, 8));
            } else {
                actionBtn.setText("Wake");
                actionBtn.setTextColor(AuraUiHelper.softBlueText());
                actionBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 8));
            }
            actionBtn.setOnClickListener(v -> {
                AuraUiHelper.hapticTap(v);
                handleCardClick(rec);
            });
            moreBtn.setOnClickListener(v -> {
                AuraUiHelper.hapticTap(v);
                showAccountItemOptions(moreBtn, rec);
            });
            row.setOnClickListener(v -> {
                AuraUiHelper.hapticTap(v);
                handleCardClick(rec);
            });
            row.setOnLongClickListener(v -> {
                AuraUiHelper.hapticLongPress(v);
                return handleCardLongClick(rec);
            });
        }
    }

    private void handleCardClick(AuraVaultManager.AccountRecord rec) {
        if (batchMode) {
            if (selectedIds.contains(rec.id)) selectedIds.remove(rec.id);
            else selectedIds.add(rec.id);
            updateBatchUi();
        } else {
            activateAccount(rec);
        }
    }

    private boolean handleCardLongClick(AuraVaultManager.AccountRecord rec) {
        if (!batchMode) batchMode = true;
        if (selectedIds.contains(rec.id)) selectedIds.remove(rec.id);
        else selectedIds.add(rec.id);
        updateBatchUi();
        return true;
    }

    private void addMetaPill(Context ctx, LinearLayout row, String text, int bgCol, int txtCol) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setTextColor(txtCol);
        tv.setSingleLine(true);
        tv.setMaxWidth(AndroidUtilities.dp(110));
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setBackground(AuraUiHelper.makeRoundedDrawable(bgCol, 0, 7));
        tv.setPadding(AndroidUtilities.dp(6), AndroidUtilities.dp(2), AndroidUtilities.dp(6), AndroidUtilities.dp(2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = AndroidUtilities.dp(5);
        row.addView(tv, lp);
    }

    // ---- Actions & Dialogs ----
    private AuraVaultManager.AccountRecord findRecordInSlot(int slot) {
        for (AuraVaultManager.AccountRecord r : allAccounts) {
            if (r.activeSlot == slot) return r;
        }
        return null;
    }

    private void cycleNextInGroup(Context ctx) {
        List<AuraVaultManager.AccountRecord> pool = displayedAccounts.isEmpty() ? allAccounts : displayedAccounts;
        if (pool.size() <= 1) {
            AuraUiHelper.showInfoBulletin(this, "Add more accounts to cycle between them");
            return;
        }
        int curIdx = -1;
        for (int i = 0; i < pool.size(); i++) {
            if (pool.get(i).activeSlot == UserConfig.selectedAccount) {
                curIdx = i;
                break;
            }
        }
        AuraVaultManager.AccountRecord next = pool.get((curIdx + 1) % pool.size());
        activateAccount(next);
    }

    private void jumpNextUndone(Context ctx) {
        AuraVaultManager.AccountRecord next = null;
        // Smart tabs (Active / Pinned / Attention / Undone / Unsynced) are not real groups, so pick from the visible list first.
        AuraVaultManager.AccountRecord fallback = null;
        for (AuraVaultManager.AccountRecord r : new ArrayList<>(displayedAccounts)) {
            if (AuraVaultManager.isDoneToday(ctx, r)) continue;
            if (r.activeSlot == UserConfig.selectedAccount) {
                if (fallback == null) fallback = r;
                continue;
            }
            if (next == null || (r.pinned && !next.pinned)) next = r;
        }
        if (next == null && fallback == null && !"All".equals(selectedGroup)) {
            next = AuraVaultManager.pickNextUndoneAccount(ctx, selectedGroup);
        }
        if (next == null) next = fallback;
        if (next == null) {
            AuraUiHelper.showSuccessBulletin(this, "All accounts are marked Done today!");
            return;
        }
        activateAccount(next);
    }

    private void activateAccount(AuraVaultManager.AccountRecord rec) {
        Activity act = getParentActivity();
        if (act == null || rec == null) return;
        if (rec.activeSlot >= 0) {
            if (rec.activeSlot == UserConfig.selectedAccount) {
                finishFragment();
            } else if (LaunchActivity.instance != null) {
                LaunchActivity.instance.switchToAccount(rec.activeSlot, true);
            }
            return;
        }
        if (!AuraVaultManager.hasValidSleepingSession(act, rec.id)) {
            AuraUiHelper.showErrorBulletin(this, "Session files missing for " + rec.getEffectiveTitle() + " — restore from Cloud or log in again.");
            return;
        }
        int targetSlot = AuraVaultManager.pickTargetSlot(act);
        AuraVaultManager.requestActivateAccount(act, rec.id, targetSlot);
    }

    private void showSortDialog(Context ctx) {
        sortMode = uiPrefs(ctx).getInt("sort_mode", SORT_DEFAULT);
        String[] items = new String[SORT_LABELS.length];
        for (int i = 0; i < SORT_LABELS.length; i++) {
            items[i] = (i == sortMode ? "\u25CF " : "   ") + SORT_LABELS[i];
        }
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Sort Accounts");
        b.setItems(items, (d, which) -> {
            sortMode = which;
            uiPrefs(ctx).edit().putInt("sort_mode", sortMode).apply();
            applyFiltersAndNotify();
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void showAutoMonitorDialog(Context ctx) {
        boolean on = AuraVaultMonitor.isAutoMonitorEnabled(ctx);
        int days = AuraVaultMonitor.getIdleWarnDays(ctx);
        int hrs = AuraVaultMonitor.getScanIntervalHours(ctx);
        boolean autoClean = AuraVaultMonitor.isAutoCleanSleepingCacheEnabled(ctx);
        boolean utcReset = AuraVaultManager.isDailyResetUtc(ctx);

        String[] opts = new String[]{
                (on ? "\u25CF " : "   ") + "Background Auto Monitor: " + (on ? "ON" : "OFF"),
                "Idle Warning Threshold: " + days + " days (tap to cycle 7/14/30/60/90)",
                "Background Scan Interval: Every " + hrs + "h (tap to toggle 12h/24h)",
                (autoClean ? "\u25CF " : "   ") + "Auto-Clean Bloated Sleeping Caches: " + (autoClean ? "ON" : "OFF"),
                "Daily Check-In Reset: " + (utcReset ? "00:00 UTC" : "Local Midnight"),
                "Run Full Audit Scan Now",
                "View Monitor Activity Log",
                "Start Keep-Alive Queue"
        };
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("All-Account Auto Monitor");
        b.setItems(opts, (d, which) -> {
            if (which == 0) {
                AuraVaultMonitor.setAutoMonitorEnabled(ctx, !on);
            } else if (which == 1) {
                int next = days == 7 ? 14 : (days == 14 ? 30 : (days == 30 ? 60 : (days == 60 ? 90 : 7)));
                AuraVaultMonitor.setIdleWarnDays(ctx, next);
            } else if (which == 2) {
                AuraVaultMonitor.setScanIntervalHours(ctx, hrs <= 12 ? 24 : 12);
            } else if (which == 3) {
                AuraVaultMonitor.setAutoCleanSleepingCacheEnabled(ctx, !autoClean);
            } else if (which == 4) {
                AuraVaultManager.setDailyResetUtc(ctx, !utcReset);
            } else if (which == 5) {
                SCAN_EXEC.execute(() -> {
                    AuraVaultMonitor.runScheduledAuditSync(ctx.getApplicationContext());
                    AndroidUtilities.runOnUIThread(() -> {
                        Activity act = activeHostActivity();
                        if (act != null) {
                            refreshVaultAsync(act);
                            AuraUiHelper.showSuccessBulletin(AuraAccountVaultActivity.this, "Audit scan finished");
                        }
                    });
                });
                return;
            } else if (which == 6) {
                AndroidUtilities.runOnUIThread(() -> {
                    Activity a = activeHostActivity();
                    if (a != null) showMonitorLogsDialog(a);
                });
                return;
            } else if (which == 7) {
                AndroidUtilities.runOnUIThread(() -> {
                    Activity a = activeHostActivity();
                    if (a != null) showKeepAliveSetupDialog(a);
                });
                return;
            }
            refreshVaultAsync(ctx);
            AuraUiHelper.showSuccessBulletin(AuraAccountVaultActivity.this, "Auto Monitor settings updated");
        });
        b.setNegativeButton("Close", null);
        showDialog(b.create());
    }

    private void showMonitorLogsDialog(Context ctx) {
        List<String> logs = AuraVaultMonitor.loadLogs(ctx);
        String msg = logs.isEmpty() ? "No Auto Monitor activity logged yet." : TextUtils.join("\n\n", logs);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Auto Monitor Activity Log");
        b.setMessage(msg);
        b.setNeutralButton("Clear Log", (d, w) -> {
            AuraVaultMonitor.clearLogs(ctx);
            AuraUiHelper.showDeleteBulletin(AuraAccountVaultActivity.this, "Activity log cleared");
        });
        b.setPositiveButton("OK", null);
        showDialog(b.create());
    }

    private void showKeepAliveSetupDialog(Context ctx) {
        final List<String> overdueIds = new ArrayList<>();
        final List<String> groupIds = new ArrayList<>();
        for (AuraVaultManager.AccountRecord r : allAccounts) {
            AuraVaultMonitor.AccountHealth h = monitorSummary.byId.get(r.id);
            if (r.activeSlot < 0 && h != null && h.idleWarning && h.sessionValid) {
                overdueIds.add(r.id);
            }
        }
        for (AuraVaultManager.AccountRecord r : displayedAccounts) {
            AuraVaultMonitor.AccountHealth h = monitorSummary.byId.get(r.id);
            if (r.activeSlot < 0 && h != null && h.sessionValid) groupIds.add(r.id);
        }

        String[] opts = new String[]{
                "Refresh Overdue Accounts (" + overdueIds.size() + ") · Auto-Cycle (12s each)",
                "Refresh Overdue Accounts (" + overdueIds.size() + ") · Manual Next Step",
                "Refresh Current Tab Sleeping (" + groupIds.size() + ") · Auto-Cycle (12s)"
        };
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Safe Keep-Alive Queue");
        b.setItems(opts, (d, which) -> {
            List<String> target = which == 2 ? groupIds : overdueIds;
            boolean auto = which != 1;
            if (target.isEmpty()) {
                AuraUiHelper.showInfoBulletin(AuraAccountVaultActivity.this, "No sleeping accounts need Keep-Alive right now!");
                return;
            }
            AuraVaultMonitor.startKeepAliveQueue(ctx, target, auto, 12);
            Activity act = getParentActivity();
            if (act != null) {
                AuraVaultManager.requestActivateForKeepAlive(act, target.get(0), AuraVaultManager.pickTargetSlot(act));
            }
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void showDuplicatesAndGhostsDialog(Context ctx) {
        Set<String> flagged = AuraVaultManager.findDuplicateOrGhostIds(ctx);
        if (flagged.isEmpty()) {
            AuraUiHelper.showSuccessBulletin(this, "Zero duplicates or ghost entries found!");
            return;
        }
        StringBuilder names = new StringBuilder();
        int shown = 0;
        for (AuraVaultManager.AccountRecord r : allAccounts) {
            if (flagged.contains(r.id)) {
                if (shown < 10) {
                    names.append("\n\u2022 ").append(r.getEffectiveTitle());
                    if (r.userId > 0) names.append(" (ID ").append(r.userId).append(")");
                }
                shown++;
            }
        }
        if (shown > 10) names.append("\n\u2022 ...and ").append(shown - 10).append(" more");
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Duplicates & Ghosts (" + flagged.size() + ")");
        b.setMessage("Found " + flagged.size() + " sleeping duplicate or empty pending-login ghost account(s):" + names + "\n\nSafely clean up sleeping entries without touching active accounts?");
        b.setPositiveButton("Clean Now", (d, w) -> {
            final Context app = ctx.getApplicationContext();
            AuraUiHelper.showInfoBulletin(AuraAccountVaultActivity.this, "Cleaning duplicates & ghosts...");
            IO_EXEC.execute(() -> {
                int n = AuraVaultManager.cleanGhostAccounts(app);
                AuraVaultMonitor.appendLog(app, "Cleaned " + n + " duplicate/ghost entries");
                AndroidUtilities.runOnUIThread(() -> {
                    Activity act = getParentActivity();
                    if (act != null && !act.isFinishing()) {
                        AuraUiHelper.showDeleteBulletin(AuraAccountVaultActivity.this, "Cleaned " + n + " account(s)");
                        refreshVaultAsync(act);
                    }
                });
            });
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void promptCreateGroupFilter(Context ctx) {
        EditText et = AuraUiHelper.createStyledInput(ctx, "Group name (e.g. Mini Apps, Work)", "", false);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Filter or View Group");
        b.setView(AuraUiHelper.wrapDialogField(ctx, et));
        b.setPositiveButton("Apply", (d, w) -> {
            String g = et.getText().toString().trim();
            if (!g.isEmpty()) {
                selectedGroup = g;
                rebuildGroupTabs(ctx);
                applyFiltersAndNotify();
            }
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void showAccountItemOptions(View anchor, final AuraVaultManager.AccountRecord rec) {
        final Context ctx = getParentActivity();
        if (ctx == null) return;
        AuraVaultMonitor.AccountHealth health = monitorSummary.byId.get(rec.id);
        final boolean doneToday = AuraVaultManager.isDoneToday(ctx, rec);

        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        if (rec.activeSlot < 0) {
            o.add(R.drawable.msg_openin, "Switch to Account", () -> activateAccount(rec));
            if (AuraConfig.maxActiveSlots >= 2) {
                o.add(R.drawable.msg_groups, "Load in Slot 1", () -> {
                    Activity act = getParentActivity();
                    if (act != null && !act.isFinishing()) AuraVaultManager.requestActivateAccount(act, rec.id, 0);
                });
                o.add(R.drawable.msg_groups, "Load in Slot 2", () -> {
                    Activity act = getParentActivity();
                    if (act != null && !act.isFinishing()) AuraVaultManager.requestActivateAccount(act, rec.id, 1);
                });
            }
        } else {
            o.add(R.drawable.msg_openin, "Open Chats", () -> activateAccount(rec));
            o.add(R.drawable.msg_archive, "Put to Sleep (0 MB RAM)", () -> {
                Activity act = getParentActivity();
                if (act != null && !act.isFinishing()) AuraVaultManager.requestSleepSlot(act, rec.activeSlot);
            });
        }
        o.add(R.drawable.aura_ic_skill, doneToday ? "Mark Undone Today" : "Mark Done Today \u2713", () -> {
            AuraVaultManager.setDoneToday(ctx, rec.id, !doneToday);
            refreshVaultAsync(ctx);
        });
        o.add(R.drawable.aura_ic_preview, "Run Daily Bot Routine", () -> showDailyBotRoutineDialog(ctx, rec));
        o.add(R.drawable.msg_edit, "Edit Label, Group, Note & Color", () -> showEditMetadataDialog(rec));
        o.add(R.drawable.msg_pin, rec.pinned ? "Unpin Account" : "Pin to Top", () -> {
            AuraVaultManager.updateAccountMetadata(ctx, rec.id, rec.label, rec.group, !rec.pinned);
            refreshVaultAsync(ctx);
        });
        o.add(R.drawable.aura_ic_general, "Move Up in Custom Order", () -> {
            AuraVaultManager.moveAccountOrder(ctx, rec.id, true);
            sortMode = SORT_CUSTOM;
            uiPrefs(ctx).edit().putInt("sort_mode", sortMode).apply();
            refreshVaultAsync(ctx);
        });
        o.add(R.drawable.aura_ic_general, "Move Down in Custom Order", () -> {
            AuraVaultManager.moveAccountOrder(ctx, rec.id, false);
            sortMode = SORT_CUSTOM;
            uiPrefs(ctx).edit().putInt("sort_mode", sortMode).apply();
            refreshVaultAsync(ctx);
        });
        o.add(R.drawable.aura_ic_monitor, "Account Health Details", () -> {
            StringBuilder info = new StringBuilder();
            info.append("Title: ").append(rec.getEffectiveTitle()).append("\n");
            info.append("State: ").append(rec.activeSlot >= 0 ? ("Active Slot " + (rec.activeSlot + 1)) : "Sleeping Vault").append("\n");
            info.append("Session Valid: ").append(health == null || health.sessionValid ? "Yes" : "Missing / Alert").append("\n");
            if (health != null) {
                info.append("Idle Days: ").append(health.idleDays).append("d\n");
                info.append("Unread Snapshot: ").append(health.unreadCount).append("\n");
                info.append("Storage: ").append(AuraCacheManager.formatBytes(health.cacheBytes + health.dbBytes)).append("\n");
            }
            info.append("Cloud Backup: ").append(rec.cloudSyncedMs > 0 ? "Synced" : "Not synced yet").append("\n");
            info.append("Switches: ").append(rec.switchCount).append("\n");
            info.append("Done Today: ").append(doneToday ? "Yes" : "No");
            AlertDialog.Builder hb = new AlertDialog.Builder(ctx);
            hb.setTitle("Account Health");
            hb.setMessage(info.toString());
            hb.setPositiveButton("OK", null);
            showDialog(hb.create());
        });
        o.add(R.drawable.msg_archive, "Export Session (.zip)", () -> {
            final Context app = ctx.getApplicationContext();
            AuraUiHelper.showInfoBulletin(AuraAccountVaultActivity.this, "Exporting session...");
            IO_EXEC.execute(() -> {
                File out = AuraVaultManager.exportSingleAccountSession(app, rec);
                AndroidUtilities.runOnUIThread(() -> {
                    Activity act = getParentActivity();
                    if (act == null || act.isFinishing()) return;
                    if (out != null) {
                        AlertDialog.Builder ok = new AlertDialog.Builder(act);
                        ok.setTitle("Session Exported");
                        ok.setMessage("Saved " + rec.getEffectiveTitle() + " (" + AuraCacheManager.formatBytes(out.length()) + ") to:\n" + out.getAbsolutePath());
                        ok.setNeutralButton("Share ZIP", (d2, w2) -> shareZipFile(act, out));
                        ok.setPositiveButton("OK", null);
                        showDialog(ok.create());
                    } else {
                        AuraUiHelper.showErrorBulletin(AuraAccountVaultActivity.this, "Export failed");
                    }
                });
            });
        });
        o.add(R.drawable.msg_copy, "Copy Account Info", () -> {
            StringBuilder info = new StringBuilder();
            info.append("Name: ").append(rec.getEffectiveTitle());
            if (rec.userId > 0) info.append("\nUser ID: ").append(rec.userId);
            if (!TextUtils.isEmpty(rec.username)) info.append("\nUsername: @").append(rec.username);
            if (!TextUtils.isEmpty(rec.phone)) info.append("\nPhone: ").append(rec.phone);
            if (!TextUtils.isEmpty(rec.note)) info.append("\nNote: ").append(rec.note);
            AuraWebAppHelper.copyToClipboard(ctx, "Account Info", info.toString());
            AuraUiHelper.showCopyBulletin(AuraAccountVaultActivity.this, "Copied account details");
        });
        o.add(R.drawable.msg_clear, "Clean Account Cache", () -> {
            final Context app = ctx.getApplicationContext();
            IO_EXEC.execute(() -> {
                long freed = AuraCacheManager.cleanAccountCache(app, rec);
                AndroidUtilities.runOnUIThread(() -> {
                    Activity act = activeHostActivity();
                    if (act == null) return;
                    AuraUiHelper.showSuccessBulletin(AuraAccountVaultActivity.this,
                            "Cleaned " + AuraCacheManager.formatBytes(freed));
                    refreshVaultAsync(act);
                });
            });
        });
        if (rec.activeSlot < 0) {
            o.add(R.drawable.msg_delete, "Remove from Vault", true, () -> confirmDeleteSleepingAccount(rec));
        }
        o.setGravity(Gravity.RIGHT).show();
    }

    private void showEditMetadataDialog(final AuraVaultManager.AccountRecord rec) {
        final Context ctx = getParentActivity();
        if (ctx == null) return;
        EditText labelEdit = AuraUiHelper.createStyledInput(ctx, "Custom Label", rec.label != null ? rec.label : "", false);
        EditText groupEdit = AuraUiHelper.createStyledInput(ctx, "Group (General, Mini Apps, Work)", TextUtils.isEmpty(rec.group) ? AuraVaultManager.DEFAULT_GROUP : rec.group, false);
        EditText noteEdit = AuraUiHelper.createStyledInput(ctx, "Note (optional, synced encrypted)", rec.note != null ? rec.note : "", false);

        final int[] chosenColor = new int[]{Math.abs(rec.colorIndex) % AuraUiHelper.AVATAR_GRADIENTS.length};
        LinearLayout box = AuraUiHelper.wrapDialogField(ctx, labelEdit, groupEdit, noteEdit);

        LinearLayout swatchRow = new LinearLayout(ctx);
        swatchRow.setOrientation(LinearLayout.HORIZONTAL);
        swatchRow.setGravity(Gravity.CENTER_VERTICAL);
        swatchRow.setPadding(0, AndroidUtilities.dp(10), 0, AndroidUtilities.dp(2));
        final View[] dots = new View[AuraUiHelper.AVATAR_GRADIENTS.length];
        for (int i = 0; i < AuraUiHelper.AVATAR_GRADIENTS.length; i++) {
            final int idx = i;
            View d = new View(ctx);
            swatchRow.addView(d, LayoutHelper.createLinear(26, 26, 0, 0, 8, 0));
            dots[i] = d;
            d.setOnClickListener(v -> {
                chosenColor[0] = idx;
                updateSwatches(dots, idx);
            });
        }
        updateSwatches(dots, chosenColor[0]);
        HorizontalScrollView swatchScroll = new HorizontalScrollView(ctx);
        swatchScroll.setHorizontalScrollBarEnabled(false);
        swatchScroll.addView(swatchRow);
        box.addView(swatchScroll);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Edit Account");
        b.setView(box);
        b.setPositiveButton("Save", (d, w) -> {
            AuraVaultManager.updateAccountMetadata(
                    ctx, rec.id,
                    labelEdit.getText().toString(),
                    groupEdit.getText().toString(),
                    noteEdit.getText().toString(),
                    rec.pinned,
                    chosenColor[0]
            );
            refreshVaultAsync(ctx);
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void updateSwatches(View[] dots, int selected) {
        int ringCol = AuraUiHelper.textPrimary();
        for (int i = 0; i < dots.length; i++) {
            int[] cols = AuraUiHelper.AVATAR_GRADIENTS[i];
            GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TL_BR, cols);
            gd.setShape(GradientDrawable.OVAL);
            if (i == selected) {
                gd.setStroke(AndroidUtilities.dp(3), ringCol);
            }
            dots[i].setBackground(gd);
        }
    }

    private void confirmDeleteSleepingAccount(final AuraVaultManager.AccountRecord rec) {
        final Context ctx = getParentActivity();
        if (ctx == null) return;
        String extra = rec.cloudSyncedMs <= 0
                ? "\n\nWarning: This account has NOT been synced to Firebase Cloud yet!"
                : "";
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Remove Account");
        b.setMessage("Remove " + rec.getEffectiveTitle() + " from this device? Cloud chats remain safe on Telegram." + extra);
        b.setPositiveButton("Remove", (d, w) -> {
            final Context app = ctx.getApplicationContext();
            IO_EXEC.execute(() -> {
                AuraVaultManager.deleteSleepingAccount(app, rec.id);
                AndroidUtilities.runOnUIThread(() -> {
                    Activity act = getParentActivity();
                    if (act != null && !act.isFinishing()) {
                        refreshVaultAsync(act);
                    }
                });
            });
        });
        b.setNegativeButton("Cancel", null);
        b.makeRed(AlertDialog.BUTTON_POSITIVE);
        showDialog(b.create());
    }

    private void showAddAccountDialog() {
        final Context ctx = getParentActivity();
        if (ctx == null) return;
        for (int s = 0; s < AuraConfig.maxActiveSlots; s++) {
            if (!UserConfig.getInstance(s).isClientActivated()) {
                presentFragment(new LoginActivity(s));
                return;
            }
        }
        EditText labelEdit = AuraUiHelper.createStyledInput(ctx, "Optional Label (e.g., Mini App #15)", "", false);
        String defaultGroup = (!"All".equals(selectedGroup) && !"Active".equals(selectedGroup)
                && !"Pinned".equals(selectedGroup) && !"Attention".equals(selectedGroup)
                && !"Undone".equals(selectedGroup) && !"Unsynced".equals(selectedGroup))
                ? selectedGroup : AuraVaultManager.DEFAULT_GROUP;
        EditText groupEdit = AuraUiHelper.createStyledInput(ctx, "Group (General, Mini Apps, Work)", defaultGroup, false);

        final int targetSlot = AuraVaultManager.pickTargetSlot(ctx);
        AuraVaultManager.AccountRecord occupant = findRecordInSlot(targetSlot);
        String occName = occupant != null ? occupant.getEffectiveTitle() : ("Slot " + (targetSlot + 1));

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Add Account to Vault");
        b.setMessage("Active RAM slots are full (" + AuraConfig.maxActiveSlots + "/" + AuraConfig.maxActiveSlots
                + "). " + occName + " will move safely to the sleeping Vault (0 MB RAM).");
        b.setView(AuraUiHelper.wrapDialogField(ctx, labelEdit, groupEdit));
        b.setPositiveButton("Sleep " + occName + " & Add", (d, w) -> {
            Activity act = getParentActivity();
            if (act != null && !act.isFinishing()) {
                AuraVaultManager.requestAddNewAccount(act, targetSlot, labelEdit.getText().toString(), groupEdit.getText().toString());
            }
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    // ---- Batch Actions ----
    private void batchMoveGroupDialog(final Context ctx) {
        if (selectedIds.isEmpty()) return;
        EditText et = AuraUiHelper.createStyledInput(ctx, "Target Group (e.g. Mini Apps, Work)", AuraVaultManager.DEFAULT_GROUP, false);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Move " + selectedIds.size() + " Account(s) to Group");
        b.setView(AuraUiHelper.wrapDialogField(ctx, et));
        b.setPositiveButton("Move", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog mvDlg = b.create();
        showDialog(mvDlg);
        View mvPos = mvDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (mvPos != null) {
            mvPos.setOnClickListener(v -> {
                String grp = et.getText() != null ? et.getText().toString().trim() : "";
                if (TextUtils.isEmpty(grp)) {
                    AuraUiHelper.showErrorBulletin(AuraAccountVaultActivity.this, "Enter a target group name");
                    return;
                }
                mvDlg.dismiss();
                int n = AuraVaultManager.batchMoveGroup(ctx, selectedIds, grp);
                AuraUiHelper.showSuccessBulletin(AuraAccountVaultActivity.this, "Moved " + n + " account(s)");
                exitBatchMode();
                refreshVaultAsync(ctx);
            });
        }
    }

    private void batchCleanCachesAsync(final Context ctx) {
        if (selectedIds.isEmpty()) return;
        final Set<String> copy = new HashSet<>(selectedIds);
        final Context app = ctx.getApplicationContext();
        AuraUiHelper.showInfoBulletin(this, "Cleaning selected caches...");
        IO_EXEC.execute(() -> {
            long freed = 0L;
            for (AuraVaultManager.AccountRecord r : AuraVaultManager.loadAccounts(app)) {
                if (copy.contains(r.id)) freed += AuraCacheManager.cleanAccountCache(app, r);
            }
            final long total = freed;
            AndroidUtilities.runOnUIThread(() -> {
                if (getParentActivity() != null && !isFinishing()) {
                    AuraUiHelper.showSuccessBulletin(AuraAccountVaultActivity.this,
                            "Freed " + AuraCacheManager.formatBytes(total));
                    exitBatchMode();
                    refreshVaultAsync(app);
                }
            });
        });
    }

    private void batchExportAsync(final Context ctx) {
        if (selectedIds.isEmpty()) return;
        final Set<String> copy = new HashSet<>(selectedIds);
        final Context app = ctx.getApplicationContext();
        AuraUiHelper.showInfoBulletin(this, "Exporting " + copy.size() + " session(s)...");
        IO_EXEC.execute(() -> {
            File out = AuraVaultManager.exportSelectedAccounts(app, copy);
            AndroidUtilities.runOnUIThread(() -> {
                Activity act = getParentActivity();
                if (act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
                if (out != null) {
                    AlertDialog.Builder ok = new AlertDialog.Builder(act);
                    ok.setTitle("Selected Sessions Exported");
                    ok.setMessage("Saved " + copy.size() + " account(s) (" + AuraCacheManager.formatBytes(out.length()) + ") to:\n" + out.getAbsolutePath());
                    ok.setNeutralButton("Share ZIP", (d2, w2) -> shareZipFile(act, out));
                    ok.setPositiveButton("OK", null);
                    showDialog(ok.create());
                } else {
                    AuraUiHelper.showErrorBulletin(AuraAccountVaultActivity.this, "Export failed");
                }
                exitBatchMode();
            });
        });
    }

    private void batchDeleteDialog(final Context ctx) {
        if (selectedIds.isEmpty()) return;
        final Set<String> copy = new HashSet<>(selectedIds);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Remove Sleeping Accounts");
        b.setMessage("Remove selected sleeping accounts from this device? Active RAM slots stay untouched.");
        b.setPositiveButton("Remove", (d, w) -> {
            final Context app = ctx.getApplicationContext();
            exitBatchMode();
            AuraUiHelper.showInfoBulletin(AuraAccountVaultActivity.this, "Removing sleeping accounts...");
            IO_EXEC.execute(() -> {
                int n = AuraVaultManager.batchDeleteSleeping(app, copy);
                AndroidUtilities.runOnUIThread(() -> {
                    Activity act = getParentActivity();
                    if (act != null && !act.isFinishing()) {
                        AuraUiHelper.showDeleteBulletin(AuraAccountVaultActivity.this,
                                "Removed " + n + " sleeping account(s)");
                        refreshVaultAsync(act);
                    }
                });
            });
        });
        b.setNegativeButton("Cancel", null);
        b.makeRed(AlertDialog.BUTTON_POSITIVE);
        showDialog(b.create());
    }

    // ---- Cloud Sync & Import / Export Async ----
    private void triggerCloudSync(final Context ctx) {
        if (!AuraFirebaseCloud.isSignedIn(ctx)) {
            presentFragment(new AuraCloudActivity());
            return;
        }
        AuraUiHelper.showInfoBulletin(this, "Syncing Vault to encrypted Cloud...");
        AuraFirebaseCloud.syncAllToCloud(ctx, (ok, msg) -> {
            Activity act = activeHostActivity();
            if (act != null) {
                if (ok) {
                    AuraUiHelper.showSuccessBulletin(AuraAccountVaultActivity.this, msg);
                } else {
                    AuraUiHelper.showErrorBulletin(AuraAccountVaultActivity.this, msg);
                }
                if (ok) refreshVaultAsync(act);
            }
        });
    }

    private void triggerCloudRestore(final Context ctx) {
        if (!AuraFirebaseCloud.isSignedIn(ctx)) {
            presentFragment(new AuraCloudActivity());
            return;
        }
        AuraUiHelper.showInfoBulletin(this, "Restoring from encrypted Cloud...");
        AuraFirebaseCloud.restoreAllFromCloud(ctx, (ok, msg) -> {
            Activity act = activeHostActivity();
            if (act != null) {
                if (ok) {
                    AuraUiHelper.showSuccessBulletin(AuraAccountVaultActivity.this, msg);
                } else {
                    AuraUiHelper.showErrorBulletin(AuraAccountVaultActivity.this, msg);
                }
                refreshVaultAsync(act);
            }
        });
    }

    private void runCleanSleepingAsync(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        AuraUiHelper.showInfoBulletin(this, "Cleaning sleeping account caches...");
        IO_EXEC.execute(() -> {
            long freed = AuraCacheManager.cleanAllSleepingCaches(app);
            if (AuraConfig.trimSleepingDb) {
                freed += AuraCacheManager.trimSleepingChatDatabases(app);
            }
            if (freed > 0) {
                AuraVaultMonitor.appendLog(app, "Manual clean freed " + AuraCacheManager.formatBytes(freed));
            }
            final long total = freed;
            AndroidUtilities.runOnUIThread(() -> {
                if (getParentActivity() != null && !isFinishing()) {
                    AuraUiHelper.showSuccessBulletin(AuraAccountVaultActivity.this,
                            "Cleaned " + AuraCacheManager.formatBytes(total));
                    refreshVaultAsync(app);
                }
            });
        });
    }

    private void batchSetNoteDialog(final Context ctx) {
        if (selectedIds.isEmpty()) return;
        EditText noteEdit = AuraUiHelper.createStyledInput(ctx, "Note (blank to clear)", "", false);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Batch Edit Note (" + selectedIds.size() + ")");
        b.setView(AuraUiHelper.wrapDialogField(ctx, noteEdit));
        b.setPositiveButton("Apply", (d, w) -> {
            int n = AuraVaultManager.batchSetNote(ctx, selectedIds, noteEdit.getText().toString());
            AuraUiHelper.showSuccessBulletin(AuraAccountVaultActivity.this, "Updated notes for " + n + " account(s)");
            exitBatchMode();
            refreshVaultAsync(ctx);
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void showDailyBotRoutineDialog(final Context ctx, final AuraVaultManager.AccountRecord rec) {
        final List<AuraWebAppHelper.RoutineBot> bots = AuraWebAppHelper.loadRoutineBots(ctx);
        if (bots.isEmpty()) {
            AlertDialog.Builder b = new AlertDialog.Builder(ctx);
            b.setTitle("Daily Bot Routine");
            b.setMessage("No routine bots configured yet. Add daily Mini App bots in Mini App Hub, then check them off across all 100+ accounts here.");
            b.setPositiveButton("Open Mini App Hub", (d, w) -> presentFragment(new AuraMiniAppsActivity()));
            b.setNegativeButton("Close", null);
            showDialog(b.create());
            return;
        }
        String accName = rec != null ? rec.getEffectiveTitle() : "Active Account";
        String accId = rec != null ? rec.id : "";
        String[] items = new String[bots.size() + 2];
        for (int i = 0; i < bots.size(); i++) {
            AuraWebAppHelper.RoutineBot rb = bots.get(i);
            boolean done = !TextUtils.isEmpty(accId) && AuraWebAppHelper.isRoutineBotDoneToday(ctx, accId, rb.url);
            items[i] = (done ? "\u2713 " : "\u25CB ") + rb.title;
        }
        items[bots.size()] = "Mark Account Done & Jump Next Undone \u203A";
        items[bots.size() + 1] = "Manage Routine Bots (Mini App Hub)";

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Routine · " + accName);
        b.setItems(items, (d, which) -> {
            if (which == bots.size()) {
                if (!TextUtils.isEmpty(accId)) {
                    AuraVaultManager.setDoneToday(ctx, accId, true);
                }
                jumpNextUndone(ctx);
            } else if (which == bots.size() + 1) {
                presentFragment(new AuraMiniAppsActivity());
            } else if (which >= 0 && which < bots.size()) {
                AuraWebAppHelper.RoutineBot rb = bots.get(which);
                if (rec != null && rec.activeSlot < 0) {
                    Activity hostAct = getParentActivity();
                    if (hostAct != null) {
                        AlertDialog.Builder wb = new AlertDialog.Builder(hostAct);
                        wb.setTitle("Wake account first?");
                        wb.setMessage(rec.getEffectiveTitle() + " is sleeping. Wake it now, then open \"" + rb.title + "\" again so the bot runs on the right account.");
                        wb.setPositiveButton("Wake", (d2, w2) -> AuraVaultManager.requestActivateAccount(hostAct, rec.id, AuraVaultManager.pickTargetSlot(hostAct)));
                        wb.setNegativeButton("Cancel", null);
                        showDialog(wb.create());
                    }
                    return;
                }
                if (!TextUtils.isEmpty(accId)) {
                    AuraWebAppHelper.setRoutineBotDoneToday(ctx, accId, rb.url, true);
                    if (AuraWebAppHelper.countRoutineDoneToday(ctx, accId) >= bots.size()) {
                        AuraVaultManager.setDoneToday(ctx, accId, true);
                    }
                    refreshVaultAsync(ctx);
                }
                if (rec != null && rec.activeSlot != UserConfig.selectedAccount && rec.activeSlot >= 0 && LaunchActivity.instance != null) {
                    LaunchActivity.instance.switchToAccount(rec.activeSlot, true);
                }
                Context host = LaunchActivity.instance != null ? LaunchActivity.instance : ctx;
                Browser.openUrl(host, rb.url);
            }
        });
        b.setNegativeButton("Close", null);
        showDialog(b.create());
    }

    private void runExportCsvAsync(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        AuraUiHelper.showInfoBulletin(this, "Generating Fleet CSV...");
        IO_EXEC.execute(() -> {
            File out = AuraVaultManager.exportFleetCsv(app);
            AndroidUtilities.runOnUIThread(() -> {
                Activity act = getParentActivity();
                if (act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
                if (out != null) {
                    AlertDialog.Builder b = new AlertDialog.Builder(act);
                    b.setTitle("Fleet CSV Exported");
                    b.setMessage("Saved account summary (" + AuraCacheManager.formatBytes(out.length()) + ") to:\n" + out.getAbsolutePath());
                    b.setNeutralButton("Share CSV", (d2, w2) -> shareFile(act, out, "text/csv"));
                    b.setPositiveButton("OK", null);
                    showDialog(b.create());
                } else {
                    AuraUiHelper.showErrorBulletin(AuraAccountVaultActivity.this, "CSV export failed");
                }
            });
        });
    }

    private void runExportAllAsync(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        AuraUiHelper.showInfoBulletin(this, "Exporting all sessions...");
        IO_EXEC.execute(() -> {
            File out = AuraVaultManager.exportVaultBackup(app);
            AndroidUtilities.runOnUIThread(() -> {
                Activity act = getParentActivity();
                if (act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
                if (out != null) {
                    AlertDialog.Builder b = new AlertDialog.Builder(act);
                    b.setTitle("All Sessions Exported");
                    b.setMessage("Saved backup (" + AuraCacheManager.formatBytes(out.length()) + ") to:\n" + out.getAbsolutePath());
                    b.setNeutralButton("Share ZIP", (d2, w2) -> shareZipFile(act, out));
                    b.setPositiveButton("OK", null);
                    showDialog(b.create());
                } else {
                    AuraUiHelper.showErrorBulletin(AuraAccountVaultActivity.this, "Export failed");
                }
            });
        });
    }

    private void shareZipFile(Context ctx, File zipFile) {
        shareFile(ctx, zipFile, "application/zip");
    }

    private void shareFile(Context ctx, File file, String mimeType) {
        if (ctx == null || file == null || !file.exists()) return;
        try {
            Uri uri = FileProvider.getUriForFile(ctx, ApplicationLoader.getApplicationId() + ".provider", file);
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType(mimeType);
            i.putExtra(Intent.EXTRA_STREAM, uri);
            i.putExtra(Intent.EXTRA_SUBJECT, file.getName());
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            ctx.startActivity(Intent.createChooser(i, "Share " + file.getName()));
        } catch (Throwable e) {
            AuraUiHelper.showErrorBulletin(this, "Could not share backup");
        }
    }

    private void showImportOptions(final Context ctx) {
        final List<File> backups = AuraVaultManager.listSessionBackups(ctx);
        String[] opts = new String[backups.size() + 2];
        opts[0] = "Browse Phone Files (.zip)...";
        opts[1] = "Enter Custom File Path...";
        for (int i = 0; i < backups.size(); i++) {
            File f = backups.get(i);
            opts[i + 2] = f.getName() + " (" + AuraCacheManager.formatBytes(f.length()) + ")";
        }
        AlertDialog.Builder pick = new AlertDialog.Builder(ctx);
        pick.setTitle("Import Sessions (.zip)");
        pick.setItems(opts, (d, idx) -> {
            if (idx == 0) {
                try {
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("*/*");
                    intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/zip", "application/x-zip-compressed", "application/octet-stream"});
                    startActivityForResult(intent, RC_IMPORT_ZIP);
                } catch (Throwable e) {
                    AuraUiHelper.showErrorBulletin(this, "File picker unavailable on this device");
                }
            } else if (idx == 1) {
                AndroidUtilities.runOnUIThread(() -> {
                    Activity a = activeHostActivity();
                    if (a == null) return;
                    EditText pathEdit = AuraUiHelper.createStyledInput(a, "/sdcard/Download/AuraGram_Session.zip", "", false);
                    AlertDialog.Builder inp = new AlertDialog.Builder(a);
                    inp.setTitle("Import Session ZIP");
                    inp.setView(AuraUiHelper.wrapDialogField(a, pathEdit));
                    inp.setPositiveButton("Import", null);
                    inp.setNegativeButton("Cancel", null);
                    AlertDialog impDlg = inp.create();
                    showDialog(impDlg);
                    View impPos = impDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
                    if (impPos != null) {
                        impPos.setOnClickListener(v -> {
                            String rawPath = pathEdit.getText() != null ? pathEdit.getText().toString().trim() : "";
                            File f = new File(rawPath);
                            if (rawPath.isEmpty() || !f.exists() || !f.isFile()) {
                                AuraUiHelper.showErrorBulletin(AuraAccountVaultActivity.this, "File not found");
                                return;
                            }
                            impDlg.dismiss();
                            importZipFileAsync(a, f);
                        });
                    }
                });
            } else {
                importZipFileAsync(ctx, backups.get(idx - 2));
            }
        });
        showDialog(pick.create());
    }

    private void importZipFileAsync(final Context ctx, final File zipFile) {
        final Context app = ctx.getApplicationContext();
        AuraUiHelper.showInfoBulletin(this, "Importing backup...");
        IO_EXEC.execute(() -> {
            int count = AuraVaultManager.importVaultBackup(app, zipFile);
            AndroidUtilities.runOnUIThread(() -> {
                if (!isFinished && getParentActivity() != null) {
                    if (count > 0) {
                        AuraUiHelper.showSuccessBulletin(AuraAccountVaultActivity.this,
                                "Imported " + count + " account session(s)");
                    } else {
                        AuraUiHelper.showErrorBulletin(AuraAccountVaultActivity.this,
                                "No new accounts imported (empty, duplicate, or invalid ZIP)");
                    }
                    refreshVaultAsync(app);
                }
            });
        });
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
                        if (activeHostActivity() != null) {
                            if (count > 0) {
                                AuraUiHelper.showSuccessBulletin(AuraAccountVaultActivity.this,
                                        "Imported " + count + " account session(s)");
                            } else {
                                AuraUiHelper.showInfoBulletin(AuraAccountVaultActivity.this,
                                        "No valid AuraGram sessions found in ZIP");
                            }
                            refreshVaultAsync(app);
                        }
                    });
                } catch (Throwable e) {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (activeHostActivity() != null) {
                            AuraUiHelper.showErrorBulletin(AuraAccountVaultActivity.this, "Could not import backup \u2014 make sure it's a valid AuraGram ZIP");
                        }
                    });
                }
            });
        }
    }
}
