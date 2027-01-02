package org.auragram;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.text.Editable;
import android.text.InputType;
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
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Unified Aura Store (Discover · Connectors · Plugins · Skills):
 * - Clean mobile app-store UI matching modern Discover/Plugins/Connectors design
 * - Live Official MCP Registry search (filtered to phone-safe Streamable-HTTP remotes)
 * - Real OAuth 2.1 + PKCE, Bearer Key, Custom Header, and keyless MCP connectors
 * - Built-in free API plugins (Web Search, Fetch, YouTube, arXiv/PubMed, Crypto, Weather, GitHub)
 * - Custom HTTP Webhook plugins (with cURL importer), 1-tap Skills pack, and /loop Automations
 */
public class AuraAiStoreActivity extends BaseFragment {

    public static final int TAB_DISCOVER = 0;
    public static final int TAB_CONNECTORS = 1;
    public static final int TAB_PLUGINS = 2;
    public static final int TAB_SKILLS = 3;

    private static final int MENU_ADD = 1;
    private static final String[] TAB_LABELS = new String[]{"Discover", "Connectors", "Plugins", "Skills"};
    private static final ExecutorService IO_EXEC = Executors.newSingleThreadExecutor(AuraUiHelper.daemonFactory("AuraStoreIo"));

    private int currentTab;
    private String activeCategory = null;
    private String searchQuery = "";

    private LinearLayout tabsBar;
    private ImageView searchIconIv;
    private EditText searchBox;
    private TextView clearSearchBtn;
    private RecyclerView recyclerView;
    private StoreAdapter adapter;

    private final List<StoreRow> rows = new ArrayList<>();
    private final Map<String, AuraMcpClient.McpServer> mcpByUrl = new HashMap<>();
    private final List<AuraMcpClient.RegistryItem> registryResults = new ArrayList<>();
    private boolean registryLoading = false;
    private String registryError = "";
    private boolean testingAllMcps = false;
    private boolean installingStarter = false;

    private Activity activeParentActivity() {
        if (isFinished) return null;
        Activity act = getParentActivity();
        if (act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) {
            return null;
        }
        return act;
    }

    private static AuraMcpClient.McpServer copyMcpServer(AuraMcpClient.McpServer s) {
        AuraMcpClient.McpServer c = new AuraMcpClient.McpServer();
        c.id = s.id;
        c.name = s.name;
        c.url = s.url;
        c.authToken = s.authToken;
        c.authType = s.authType;
        c.transport = s.transport;
        c.customHeaderName = s.customHeaderName;
        c.extraHeaders = s.extraHeaders != null ? new java.util.LinkedHashMap<>(s.extraHeaders) : new java.util.LinkedHashMap<>();
        c.refreshToken = s.refreshToken;
        c.tokenEndpoint = s.tokenEndpoint;
        c.clientId = s.clientId;
        c.clientSecret = s.clientSecret;
        c.oauthResource = s.oauthResource;
        c.description = s.description;
        c.category = s.category;
        c.accentColor = s.accentColor;
        c.enabled = s.enabled;
        c.allowBackground = s.allowBackground;
        c.toolPermissions = s.toolPermissions != null ? new java.util.LinkedHashMap<>(s.toolPermissions) : new java.util.LinkedHashMap<>();
        c.lastStatus = s.lastStatus;
        c.tools = new ArrayList<>(s.tools);
        c.resources = new ArrayList<>(s.resources);
        c.prompts = new ArrayList<>(s.prompts);
        return c;
    }

    public AuraAiStoreActivity() {
        this(TAB_DISCOVER);
    }

    public AuraAiStoreActivity(int initialTab) {
        this.currentTab = Math.max(0, Math.min(3, initialTab));
    }

    private static final class StoreRow {
        static final int TYPE_HEADER = 0;
        static final int TYPE_CATALOG = 1;
        static final int TYPE_CUSTOM_MCP = 2;
        static final int TYPE_CUSTOM_PLUGIN = 3;
        static final int TYPE_CUSTOM_SKILL = 4;
        static final int TYPE_LOOP = 5;
        static final int TYPE_REGISTRY_BTN = 6;
        static final int TYPE_REGISTRY_ITEM = 7;
        static final int TYPE_INFO = 8;
        static final int TYPE_MCP_QUICK_BAR = 9;

        int type;
        String title;
        String subtitle;
        String categoryKey;
        AuraStoreCatalog.CatalogItem catalog;
        AuraMcpClient.McpServer mcp;
        AuraAiWorkspace.CustomPlugin customPlugin;
        File skillFile;
        AuraAiWorkspace.LoopTask loop;
        AuraMcpClient.RegistryItem regItem;
    }

    private AuraUiHelper.FrostedHeaderScrim headerScrim;
    private LinearLayout contentCol;
    private LinearLayout searchWrapRef;
    private LinearLayout searchPillRef;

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
            if (headerScrim != null) headerScrim.detach();
            headerScrim = AuraUiHelper.attachFrostedHeaderScrim((FrameLayout) view, actionBar);
        }
    }

    private void refreshThemeSurface() {
        if (headerScrim != null) headerScrim.refresh();
        if (fragmentView != null) fragmentView.setBackgroundColor(AuraUiHelper.pageBg());
        if (contentCol != null) contentCol.setBackgroundColor(AuraUiHelper.pageBg());
        if (searchWrapRef != null) searchWrapRef.setBackgroundColor(AuraUiHelper.pageBg());
        if (tabsBar != null) tabsBar.setBackgroundColor(AuraUiHelper.pageBg());
        if (searchPillRef != null) searchPillRef.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), 0, 22));
        if (searchIconIv != null) searchIconIv.setColorFilter(AuraUiHelper.textSecondary(), PorterDuff.Mode.SRC_IN);
        if (clearSearchBtn != null) clearSearchBtn.setTextColor(AuraUiHelper.textSecondary());
        if (searchBox != null) {
            searchBox.setTextColor(AuraUiHelper.textPrimary());
            searchBox.setHintTextColor(AuraUiHelper.textSecondary());
        }
        if (actionBar != null) {
            actionBar.setTitleColor(AuraUiHelper.textPrimary());
            actionBar.setSubtitleColor(AuraUiHelper.textSecondary());
            actionBar.setItemsColor(AuraUiHelper.textPrimary(), false);
        }
        Activity act = getParentActivity();
        if (act != null) rebuildTabs(act);
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    @Override
    public ArrayList<org.telegram.ui.ActionBar.ThemeDescription> getThemeDescriptions() {
        ArrayList<org.telegram.ui.ActionBar.ThemeDescription> list = super.getThemeDescriptions();
        if (list == null) list = new ArrayList<>();
        list.add(new org.telegram.ui.ActionBar.ThemeDescription(null, 0, null, null, null,
                this::refreshThemeSurface, Theme.key_windowBackgroundGray));
        list.add(new org.telegram.ui.ActionBar.ThemeDescription(null, 0, null, null, null,
                this::refreshThemeSurface, Theme.key_featuredStickers_addButton));
        return list;
    }

    @Override
    public View createView(Context context) {
        actionBar.setAddToContainer(false);
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(false);
        actionBar.setCastShadows(false);
        actionBar.setBackgroundColor(Color.TRANSPARENT);
        actionBar.setTitleColor(AuraUiHelper.textPrimary());
        actionBar.setSubtitleColor(AuraUiHelper.textSecondary());
        actionBar.setItemsColor(AuraUiHelper.textPrimary(), false);

        ActionBarMenu menu = actionBar.createMenu();
        final View addAnchor = menu.addItem(MENU_ADD, R.drawable.msg_add);
        if (addAnchor != null) addAnchor.setContentDescription("Add custom MCP, plugin, or skill");

        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    if (!TextUtils.isEmpty(searchQuery)) {
                        if (searchBox != null) {
                            searchBox.setText("");
                            searchBox.clearFocus();
                            AndroidUtilities.hideKeyboard(searchBox);
                        }
                        return;
                    }
                    if (activeCategory != null) {
                        activeCategory = null;
                        rebuildTabs(context);
                        rebuildRows(context);
                        if (recyclerView != null) recyclerView.scrollToPosition(0);
                    } else {
                        finishFragment();
                    }
                } else if (id == MENU_ADD) {
                    showCreateMenu(context, addAnchor);
                }
            }
        });

        FrameLayout outerRoot = new FrameLayout(context);
        outerRoot.setBackgroundColor(AuraUiHelper.pageBg());
        final int headerTopInset = AndroidUtilities.statusBarHeight + ActionBar.getCurrentActionBarHeight() + AndroidUtilities.dp(6);

        LinearLayout content = new LinearLayout(context);
        contentCol = content;
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(AuraUiHelper.pageBg());
        content.setPadding(0, headerTopInset, 0, 0);
        content.setFocusable(true);
        content.setFocusableInTouchMode(true);

        // Integrated Floating Search Pill (Telegram 13.4.6 Chats-style white capsule on gray page)
        LinearLayout searchWrap = new LinearLayout(context);
        searchWrapRef = searchWrap;
        searchWrap.setOrientation(LinearLayout.VERTICAL);
        searchWrap.setBackgroundColor(AuraUiHelper.pageBg());
        searchWrap.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(4), AndroidUtilities.dp(12), AndroidUtilities.dp(8));

        final LinearLayout searchPill = new LinearLayout(context);
        searchPillRef = searchPill;
        searchPill.setOrientation(LinearLayout.HORIZONTAL);
        searchPill.setGravity(Gravity.CENTER_VERTICAL);
        searchPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), 0, 22));
        searchPill.setElevation(AndroidUtilities.dp(2));
        searchPill.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(2), AndroidUtilities.dp(8), AndroidUtilities.dp(2));

        searchIconIv = new ImageView(context);
        searchIconIv.setImageResource(R.drawable.msg_search);
        searchIconIv.setColorFilter(AuraUiHelper.textSecondary(), PorterDuff.Mode.SRC_IN);
        searchPill.addView(searchIconIv, LayoutHelper.createLinear(18, 18, Gravity.CENTER_VERTICAL));

        searchBox = new EditText(context);
        searchBox.setHint("Search plugins, MCPs & skills...");
        searchBox.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        searchBox.setTextColor(AuraUiHelper.textPrimary());
        searchBox.setHintTextColor(AuraUiHelper.textSecondary());
        searchBox.setBackground(null);
        searchBox.setSingleLine(true);
        searchBox.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH | android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        searchBox.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                AndroidUtilities.hideKeyboard(searchBox);
                searchBox.clearFocus();
                return true;
            }
            return false;
        });
        searchBox.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(6), AndroidUtilities.dp(8));
        searchBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                searchQuery = s != null ? s.toString().trim() : "";
                if (clearSearchBtn != null) {
                    clearSearchBtn.setVisibility(TextUtils.isEmpty(searchQuery) ? View.GONE : View.VISIBLE);
                }
                registryResults.clear();
                registryError = "";
                rebuildTabs(context);
                rebuildRows(context);
                if (recyclerView != null) {
                    recyclerView.scrollToPosition(0);
                }
            }
        });
        searchPill.addView(searchBox, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        clearSearchBtn = new TextView(context);
        clearSearchBtn.setText("\u2715");
        clearSearchBtn.setContentDescription("Clear search");
        clearSearchBtn.setGravity(Gravity.CENTER);
        clearSearchBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
        clearSearchBtn.setTextColor(AuraUiHelper.textSecondary());
        clearSearchBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(Color.TRANSPARENT, 0, 18));
        clearSearchBtn.setVisibility(View.GONE);
        clearSearchBtn.setOnClickListener(v -> {
            AuraUiHelper.hapticTap(v);
            if (searchBox != null) searchBox.setText("");
        });
        searchPill.addView(clearSearchBtn, LayoutHelper.createLinear(36, 36, Gravity.CENTER_VERTICAL));
        searchWrap.addView(searchPill, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        content.addView(searchWrap, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Floating Pill Tabs (Discover | Connectors | Plugins | Skills)
        tabsBar = new LinearLayout(context);
        tabsBar.setOrientation(LinearLayout.HORIZONTAL);
        tabsBar.setGravity(Gravity.CENTER_VERTICAL);
        tabsBar.setBackgroundColor(AuraUiHelper.pageBg());
        tabsBar.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(2), AndroidUtilities.dp(12), AndroidUtilities.dp(6));
        content.addView(tabsBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        final int navH = AndroidUtilities.navigationBarHeight;
        recyclerView = new RecyclerView(context);
        recyclerView.setLayoutManager(new LinearLayoutManager(context));
        recyclerView.setClipToPadding(false);
        recyclerView.setPadding(0, AndroidUtilities.dp(6), 0, AndroidUtilities.dp(18) + navH);
        adapter = new StoreAdapter();
        recyclerView.setAdapter(adapter);
        recyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(RecyclerView rv, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING && searchBox != null && searchBox.hasFocus()) {
                    AndroidUtilities.hideKeyboard(searchBox);
                    searchBox.clearFocus();
                }
            }
        });
        content.addView(recyclerView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        outerRoot.addView(content, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        fragmentView = outerRoot;
        org.telegram.ui.Components.Bulletin.addDelegate(this, new org.telegram.ui.Components.Bulletin.Delegate() {
            @Override
            public int getBottomOffset(int tag) {
                return AndroidUtilities.navigationBarHeight;
            }
        });
        AuraMcpClient.addServerChangeListener(mcpChangeListener);
        rebuildTabs(context);
        rebuildRows(context);
        return fragmentView;
    }

    private final AuraMcpClient.ServerChangeListener mcpChangeListener = () -> {
        Activity act = getParentActivity();
        if (!isFinished && act != null && !act.isFinishing()) {
            rebuildRows(act);
        }
    };

    @Override
    public void onFragmentDestroy() {
        if (headerScrim != null) {
            headerScrim.detach();
            headerScrim = null;
        }
        org.telegram.ui.Components.Bulletin.removeDelegate(this);
        AuraMcpClient.removeServerChangeListener(mcpChangeListener);
        super.onFragmentDestroy();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (headerScrim != null) headerScrim.refresh();
        if (getParentActivity() != null) {
            rebuildRows(getParentActivity());
        }
    }

    @Override
    public boolean onBackPressed(boolean invoked) {
        if (!TextUtils.isEmpty(searchQuery)) {
            if (invoked && searchBox != null) {
                searchBox.setText("");
                searchBox.clearFocus();
                AndroidUtilities.hideKeyboard(searchBox);
            }
            return false;
        }
        if (activeCategory != null) {
            if (invoked) {
                activeCategory = null;
                if (getParentActivity() != null) {
                    rebuildTabs(getParentActivity());
                    rebuildRows(getParentActivity());
                    if (recyclerView != null) recyclerView.scrollToPosition(0);
                }
            }
            return false;
        }
        return super.onBackPressed(invoked);
    }

    private void rebuildTabs(Context ctx) {
        if (tabsBar == null) return;
        tabsBar.removeAllViews();
        if (activeCategory != null || !TextUtils.isEmpty(searchQuery)) {
            tabsBar.setVisibility(View.GONE);
            return;
        }
        tabsBar.setVisibility(View.VISIBLE);
        HorizontalScrollView scroll = new HorizontalScrollView(ctx);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, AndroidUtilities.dp(2), 0, AndroidUtilities.dp(3));
        for (int i = 0; i < TAB_LABELS.length; i++) {
            final int idx = i;
            boolean sel = currentTab == idx;
            TextView pill = new TextView(ctx);
            pill.setText(TAB_LABELS[idx]);
            pill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
            pill.setTypeface(sel ? AndroidUtilities.bold() : Typeface.DEFAULT);
            pill.setTextColor(sel ? Color.WHITE : AuraUiHelper.textPrimary());
            pill.setBackground(AuraUiHelper.makeRippleRoundedDrawable(
                    sel ? AuraUiHelper.accentBlue() : AuraUiHelper.cardBg(), 0, 18));
            pill.setElevation(AndroidUtilities.dp(1));
            pill.setPadding(AndroidUtilities.dp(15), AndroidUtilities.dp(7), AndroidUtilities.dp(15), AndroidUtilities.dp(7));
            pill.setOnClickListener(v -> {
                AuraUiHelper.hapticTap(v);
                if (searchBox != null && searchBox.hasFocus()) {
                    AndroidUtilities.hideKeyboard(searchBox);
                    searchBox.clearFocus();
                }
                currentTab = idx;
                rebuildTabs(ctx);
                rebuildRows(ctx);
                if (recyclerView != null) recyclerView.scrollToPosition(0);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = AndroidUtilities.dp(6);
            row.addView(pill, lp);
        }
        scroll.addView(row);
        tabsBar.addView(scroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
    }

    private void rebuildRows(Context ctx) {
        if (ctx == null) return;

        List<AuraMcpClient.McpServer> installedMcps = AuraMcpClient.loadServers(ctx);
        mcpByUrl.clear();
        for (AuraMcpClient.McpServer s : installedMcps) {
            if (s.url != null) {
                String norm = AuraMcpClient.normalizeServerUrl(s.url);
                if (!norm.isEmpty() && !mcpByUrl.containsKey(norm)) {
                    mcpByUrl.put(norm, s);
                }
            }
        }
        List<AuraAiWorkspace.CustomPlugin> customPlugins = AuraAiWorkspace.loadCustomPlugins(ctx);
        List<File> installedSkills = AuraAiWorkspace.listSkillFiles(ctx);
        List<AuraAiWorkspace.LoopTask> loops = AuraAiWorkspace.loadLoops(ctx);
        List<AuraStoreCatalog.CatalogItem> catalog = AuraStoreCatalog.getAllItems();

        int activeConn = AuraMcpClient.countEnabledServers(ctx);
        int activePlug = AuraBuiltInPlugins.countEnabled(ctx);
        for (AuraAiWorkspace.CustomPlugin cp : customPlugins) {
            if (cp.enabled) activePlug++;
        }
        int activeSkills = 0;
        for (File sf : installedSkills) {
            if (AuraAiWorkspace.isSkillEnabled(ctx, sf.getName())) activeSkills++;
        }
        if (actionBar != null) {
            actionBar.setTitle(activeCategory != null ? activeCategory : "Aura Store");
            actionBar.setSubtitle(activeConn + " MCP \u00B7 " + activePlug + " plugins \u00B7 " + activeSkills + " skills");
        }

        rows.clear();
        String q = searchQuery != null ? searchQuery.toLowerCase(Locale.US) : "";

        // Track catalog endpoints/filenames so user-added items don't duplicate
        Set<String> catalogUrls = new HashSet<>();
        Set<String> catalogSkills = new HashSet<>();
        for (AuraStoreCatalog.CatalogItem ci : catalog) {
            if (ci.kind == AuraStoreCatalog.KIND_MCP && !TextUtils.isEmpty(ci.endpointOrFile)) {
                catalogUrls.add(AuraMcpClient.normalizeServerUrl(ci.endpointOrFile));
            } else if (ci.kind == AuraStoreCatalog.KIND_SKILL) {
                catalogSkills.add(ci.endpointOrFile.trim().toLowerCase(Locale.US));
            }
        }

        if (activeCategory != null) {
            int catMatches = 0;
            for (AuraStoreCatalog.CatalogItem ci : catalog) {
                if (!activeCategory.equals(ci.category)) continue;
                if (!matchesSearch(ci.title, ci.description, ci.category, q)) continue;
                addCatalogRow(ci);
                catMatches++;
            }
            if (catMatches == 0 && !q.isEmpty()) {
                addInfoRow("No items in " + activeCategory + " match \"" + searchQuery + "\"");
            }
        } else if (!q.isEmpty()) {
            // Unified live search across Discover, Custom MCP, Custom Plugins, Skills, Loops & Official Registry
            addHeaderRow("Matching Store Items", null);
            int matches = 0;
            for (AuraStoreCatalog.CatalogItem ci : catalog) {
                if (matchesSearch(ci.title, ci.description, ci.category, q)) {
                    addCatalogRow(ci);
                    matches++;
                }
            }
            for (AuraMcpClient.McpServer s : installedMcps) {
                if (!catalogUrls.contains(AuraMcpClient.normalizeServerUrl(s.url))
                        && matchesSearch(s.name, s.description + " " + s.url, "", q)) {
                    addCustomMcpRow(s);
                    matches++;
                }
            }
            for (AuraAiWorkspace.CustomPlugin cp : customPlugins) {
                if (matchesSearch(cp.name, cp.description + " " + cp.url, "", q)) {
                    addCustomPluginRow(cp);
                    matches++;
                }
            }
            for (File sf : installedSkills) {
                if (!catalogSkills.contains(sf.getName().toLowerCase(Locale.US))
                        && matchesSearch(sf.getName(), "", "", q)) {
                    addCustomSkillRow(sf);
                    matches++;
                }
            }
            for (AuraAiWorkspace.LoopTask lt : loops) {
                if (matchesSearch(lt.prompt, lt.workspace, "", q)) {
                    addLoopRow(lt);
                    matches++;
                }
            }
            if (matches == 0) {
                addInfoRow("No local matches — search the Official MCP Registry below for live remote servers.");
            }
            appendRegistrySection();
        } else if (currentTab == TAB_DISCOVER) {
            for (String cat : AuraStoreCatalog.CATEGORIES) {
                List<AuraStoreCatalog.CatalogItem> catItems = new ArrayList<>();
                for (AuraStoreCatalog.CatalogItem ci : catalog) {
                    if (cat.equals(ci.category)) catItems.add(ci);
                }
                if (catItems.isEmpty()) continue;
                addHeaderRow(cat, cat);
                int maxPreview = Math.min(4, catItems.size());
                for (int i = 0; i < maxPreview; i++) {
                    addCatalogRow(catItems.get(i));
                }
            }
        } else if (currentTab == TAB_CONNECTORS) {
            StoreRow qb = new StoreRow();
            qb.type = StoreRow.TYPE_MCP_QUICK_BAR;
            rows.add(qb);

            List<AuraMcpClient.McpServer> extraMcps = new ArrayList<>();
            for (AuraMcpClient.McpServer s : installedMcps) {
                String u = AuraMcpClient.normalizeServerUrl(s.url);
                if (!catalogUrls.contains(u)) extraMcps.add(s);
            }
            if (!extraMcps.isEmpty()) {
                addHeaderRow("Your Custom & Registry Connectors (" + extraMcps.size() + ")", null);
                for (AuraMcpClient.McpServer s : extraMcps) addCustomMcpRow(s);
            }
            List<AuraStoreCatalog.CatalogItem> freeMcps = new ArrayList<>();
            List<AuraStoreCatalog.CatalogItem> routerMcps = new ArrayList<>();
            List<AuraStoreCatalog.CatalogItem> appMcps = new ArrayList<>();
            for (AuraStoreCatalog.CatalogItem ci : catalog) {
                if (ci.kind != AuraStoreCatalog.KIND_MCP) continue;
                if ("none".equals(ci.authMode)) {
                    freeMcps.add(ci);
                } else if ("mcp_zapier".equals(ci.id) || "mcp_pipedream".equals(ci.id) || "mcp_apify".equals(ci.id)) {
                    routerMcps.add(ci);
                } else {
                    appMcps.add(ci);
                }
            }
            addHeaderRow("Free Ready-to-Use Connectors (" + freeMcps.size() + ")", null);
            for (AuraStoreCatalog.CatalogItem ci : freeMcps) addCatalogRow(ci);
            if (!routerMcps.isEmpty()) {
                addHeaderRow("Multi-App MCP Routers (Connect 8,000+ Apps)", null);
                for (AuraStoreCatalog.CatalogItem ci : routerMcps) addCatalogRow(ci);
            }
            addHeaderRow("Official App Connectors \u00B7 OAuth / Key (" + appMcps.size() + ")", null);
            for (AuraStoreCatalog.CatalogItem ci : appMcps) addCatalogRow(ci);
            appendRegistrySection();
        } else if (currentTab == TAB_PLUGINS) {
            addHeaderRow("Built-In Free Plugins (No Key Needed)", null);
            for (AuraStoreCatalog.CatalogItem ci : catalog) {
                if (ci.kind == AuraStoreCatalog.KIND_PLUGIN) addCatalogRow(ci);
            }
            addHeaderRow("Custom HTTP & Webhook Plugins (" + customPlugins.size() + ")", null);
            if (customPlugins.isEmpty()) {
                addInfoRow("Tap + in the top right to connect any web API or paste a cURL command.");
            } else {
                for (AuraAiWorkspace.CustomPlugin cp : customPlugins) addCustomPluginRow(cp);
            }
        } else if (currentTab == TAB_SKILLS) {
            addHeaderRow("Ready-to-Use Skills Pack", null);
            for (AuraStoreCatalog.CatalogItem ci : catalog) {
                if (ci.kind == AuraStoreCatalog.KIND_SKILL) addCatalogRow(ci);
            }
            List<File> customSkills = new ArrayList<>();
            for (File f : installedSkills) {
                if (!catalogSkills.contains(f.getName().toLowerCase(Locale.US))) customSkills.add(f);
            }
            if (!customSkills.isEmpty()) {
                addHeaderRow("Your Custom Skills (" + customSkills.size() + ")", null);
                for (File f : customSkills) addCustomSkillRow(f);
            }
            addHeaderRow("Saved /loop Automations (" + loops.size() + ")", null);
            if (loops.isEmpty()) {
                addInfoRow("Tap + in the top right to schedule automatic AI tasks.");
            } else {
                for (AuraAiWorkspace.LoopTask lt : loops) addLoopRow(lt);
            }
        }

        if (adapter != null) adapter.notifyDataSetChanged();
    }

    private AuraMcpClient.McpServer findInstalledMcpByUrl(String url) {
        String norm = AuraMcpClient.normalizeServerUrl(url);
        if (norm.isEmpty()) return null;
        return mcpByUrl.get(norm);
    }

    private void appendRegistrySection() {
        addHeaderRow("Official MCP Directory (Live Online)", null);
        StoreRow btnRow = new StoreRow();
        btnRow.type = StoreRow.TYPE_REGISTRY_BTN;
        btnRow.title = registryLoading ? "Searching registry.modelcontextprotocol.io..."
                : (TextUtils.isEmpty(searchQuery) ? "Live MCP Directory" : ("Directory: \"" + searchQuery + "\""));
        btnRow.subtitle = TextUtils.isEmpty(registryError)
                ? "Browse phone-compatible online tools from the official MCP directory"
                : ("Last check: " + registryError);
        rows.add(btnRow);
        for (AuraMcpClient.RegistryItem ri : registryResults) {
            StoreRow r = new StoreRow();
            r.type = StoreRow.TYPE_REGISTRY_ITEM;
            r.regItem = ri;
            rows.add(r);
        }
    }

    private boolean matchesSearch(String a, String b, String c, String q) {
        if (TextUtils.isEmpty(q)) return true;
        return ((a != null ? a : "") + " " + (b != null ? b : "") + " " + (c != null ? c : ""))
                .toLowerCase(Locale.US).contains(q);
    }

    private void addHeaderRow(String title, String categoryDrillKey) {
        StoreRow r = new StoreRow();
        r.type = StoreRow.TYPE_HEADER;
        r.title = title;
        r.categoryKey = categoryDrillKey;
        rows.add(r);
    }

    private void addCatalogRow(AuraStoreCatalog.CatalogItem ci) {
        StoreRow r = new StoreRow();
        r.type = StoreRow.TYPE_CATALOG;
        r.catalog = ci;
        rows.add(r);
    }

    private void addCustomMcpRow(AuraMcpClient.McpServer s) {
        StoreRow r = new StoreRow();
        r.type = StoreRow.TYPE_CUSTOM_MCP;
        r.mcp = s;
        rows.add(r);
    }

    private void addCustomPluginRow(AuraAiWorkspace.CustomPlugin cp) {
        StoreRow r = new StoreRow();
        r.type = StoreRow.TYPE_CUSTOM_PLUGIN;
        r.customPlugin = cp;
        rows.add(r);
    }

    private void addCustomSkillRow(File sf) {
        StoreRow r = new StoreRow();
        r.type = StoreRow.TYPE_CUSTOM_SKILL;
        r.skillFile = sf;
        rows.add(r);
    }

    private void addLoopRow(AuraAiWorkspace.LoopTask lt) {
        StoreRow r = new StoreRow();
        r.type = StoreRow.TYPE_LOOP;
        r.loop = lt;
        rows.add(r);
    }

    private void addInfoRow(String text) {
        StoreRow r = new StoreRow();
        r.type = StoreRow.TYPE_INFO;
        r.title = text;
        rows.add(r);
    }

    // ---- RecyclerView Adapter ----
    private class StoreAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

        @Override
        public int getItemCount() {
            return rows.size();
        }

        @Override
        public int getItemViewType(int position) {
            return rows.get(position).type;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context ctx = parent.getContext();
            if (viewType == StoreRow.TYPE_HEADER) return new HeaderHolder(ctx);
            if (viewType == StoreRow.TYPE_INFO) return new InfoHolder(ctx);
            if (viewType == StoreRow.TYPE_MCP_QUICK_BAR) return new QuickBarHolder(ctx);
            return new ItemHolder(ctx);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            StoreRow row = rows.get(position);
            if (holder instanceof HeaderHolder) {
                ((HeaderHolder) holder).bind(row);
            } else if (holder instanceof InfoHolder) {
                ((InfoHolder) holder).bind(row.title);
            } else if (holder instanceof QuickBarHolder) {
                ((QuickBarHolder) holder).bind();
            } else if (holder instanceof ItemHolder) {
                ((ItemHolder) holder).bind(row);
            }
        }
    }

    private class QuickBarHolder extends RecyclerView.ViewHolder {
        final LinearLayout card;
        final TextView titleTv;
        final TextView subTv;
        final TextView importBtn;
        final TextView starterBtn;
        final TextView testBtn;

        QuickBarHolder(Context ctx) {
            super(new FrameLayout(ctx));
            FrameLayout outer = (FrameLayout) itemView;
            outer.setLayoutParams(new RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT));
            outer.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(6), AndroidUtilities.dp(12), AndroidUtilities.dp(6));

            card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(12), AndroidUtilities.dp(14), AndroidUtilities.dp(12));

            titleTv = new TextView(ctx);
            titleTv.setText("Connect External Tools (MCP)");
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f);
            titleTv.setTypeface(AndroidUtilities.bold());
            card.addView(titleTv);

            subTv = new TextView(ctx);
            subTv.setText("Add 5 free tools in 1 tap, or paste any server link or config.");
            subTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.2f);
            subTv.setPadding(0, AndroidUtilities.dp(3), 0, AndroidUtilities.dp(10));
            card.addView(subTv);

            LinearLayout btnRow = new LinearLayout(ctx);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setGravity(Gravity.CENTER_VERTICAL);

            importBtn = makeQuickPill(ctx, "Import MCP");
            starterBtn = makeQuickPill(ctx, "Free Starter");
            testBtn = makeQuickPill(ctx, "Test All");

            LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, AndroidUtilities.dp(34), 1.35f);
            p1.rightMargin = AndroidUtilities.dp(6);
            btnRow.addView(importBtn, p1);
            LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, AndroidUtilities.dp(34), 1.0f);
            p2.rightMargin = AndroidUtilities.dp(6);
            btnRow.addView(starterBtn, p2);
            btnRow.addView(testBtn, new LinearLayout.LayoutParams(0, AndroidUtilities.dp(34), 0.78f));

            card.addView(btnRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
            outer.addView(card, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }

        private TextView makeQuickPill(Context ctx, String label) {
            TextView tv = new TextView(ctx);
            tv.setText(label);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
            tv.setTypeface(AndroidUtilities.bold());
            tv.setGravity(Gravity.CENTER);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setPadding(AndroidUtilities.dp(8), 0, AndroidUtilities.dp(8), 0);
            return tv;
        }

        void bind() {
            Context ctx = card.getContext();
            card.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), 0, 16));
            titleTv.setTextColor(AuraUiHelper.textPrimary());
            subTv.setTextColor(AuraUiHelper.textSecondary());
            importBtn.setTextColor(Color.WHITE);
            importBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 11));
            importBtn.setOnClickListener(v -> {
                AuraUiHelper.hapticTap(v);
                showImportMcpDialog(ctx);
            });
            starterBtn.setTextColor(AuraUiHelper.softGreenText());
            starterBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softGreenBg(), 0, 11));
            starterBtn.setOnClickListener(v -> {
                AuraUiHelper.hapticTap(v);
                installFreeStarterPack(ctx);
            });
            testBtn.setTextColor(AuraUiHelper.softBlueText());
            testBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 11));
            testBtn.setOnClickListener(v -> {
                AuraUiHelper.hapticTap(v);
                runTestAllMcps(ctx);
            });
        }
    }

    private class HeaderHolder extends RecyclerView.ViewHolder {
        final TextView titleTv;
        final TextView seeAllTv;

        HeaderHolder(Context ctx) {
            super(new LinearLayout(ctx));
            LinearLayout wrap = (LinearLayout) itemView;
            wrap.setOrientation(LinearLayout.HORIZONTAL);
            wrap.setGravity(Gravity.CENTER_VERTICAL);
            wrap.setLayoutParams(new RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT));
            wrap.setPadding(AndroidUtilities.dp(18), AndroidUtilities.dp(14), AndroidUtilities.dp(12), AndroidUtilities.dp(6));

            titleTv = new TextView(ctx);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
            titleTv.setTypeface(AndroidUtilities.bold());
            titleTv.setTextColor(AuraUiHelper.softBlueText());
            wrap.addView(titleTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            seeAllTv = new TextView(ctx);
            seeAllTv.setText("See all \u203A");
            seeAllTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            seeAllTv.setTypeface(AndroidUtilities.bold());
            seeAllTv.setTextColor(AuraUiHelper.accentBlue());
            seeAllTv.setBackground(AuraUiHelper.makeRippleRoundedDrawable(Color.TRANSPARENT, 0, 10));
            seeAllTv.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(3), AndroidUtilities.dp(8), AndroidUtilities.dp(3));
            wrap.addView(seeAllTv, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        }

        void bind(final StoreRow row) {
            titleTv.setText(row.title);
            titleTv.setTextColor(AuraUiHelper.softBlueText());
            seeAllTv.setTextColor(AuraUiHelper.accentBlue());
            if (!TextUtils.isEmpty(row.categoryKey)) {
                seeAllTv.setVisibility(View.VISIBLE);
                View.OnClickListener drill = v -> {
                    activeCategory = row.categoryKey;
                    Context hCtx = itemView.getContext();
                    rebuildTabs(hCtx);
                    rebuildRows(hCtx);
                    if (recyclerView != null) recyclerView.scrollToPosition(0);
                };
                itemView.setOnClickListener(drill);
                seeAllTv.setOnClickListener(drill);
            } else {
                seeAllTv.setVisibility(View.GONE);
                itemView.setOnClickListener(null);
            }
        }
    }

    private static class InfoHolder extends RecyclerView.ViewHolder {
        final TextView tv;

        InfoHolder(Context ctx) {
            super(new FrameLayout(ctx));
            FrameLayout wrap = (FrameLayout) itemView;
            wrap.setLayoutParams(new RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT));
            wrap.setPadding(AndroidUtilities.dp(18), AndroidUtilities.dp(8), AndroidUtilities.dp(18), AndroidUtilities.dp(8));
            tv = new TextView(ctx);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            tv.setTextColor(AuraUiHelper.textSecondary());
            wrap.addView(tv);
        }

        void bind(String txt) {
            tv.setText(txt);
            tv.setTextColor(AuraUiHelper.textSecondary());
        }
    }

    private class ItemHolder extends RecyclerView.ViewHolder {
        final LinearLayout cardRow;
        final FrameLayout iconBox;
        final ImageView iconIv;
        final TextView titleTv;
        final TextView tagPill;
        final TextView descTv;
        final TextView actionBtn;

        ItemHolder(Context ctx) {
            super(new FrameLayout(ctx));
            FrameLayout outer = (FrameLayout) itemView;
            outer.setLayoutParams(new RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT));
            outer.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(3), AndroidUtilities.dp(12), AndroidUtilities.dp(3));

            cardRow = new LinearLayout(ctx);
            cardRow.setOrientation(LinearLayout.HORIZONTAL);
            cardRow.setGravity(Gravity.CENTER_VERTICAL);
            cardRow.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(10), AndroidUtilities.dp(10));

            iconBox = new FrameLayout(ctx);
            iconIv = new ImageView(ctx);
            iconBox.addView(iconIv, LayoutHelper.createFrame(22, 22, Gravity.CENTER));
            cardRow.addView(iconBox, LayoutHelper.createLinear(44, 44, Gravity.CENTER_VERTICAL));

            LinearLayout mid = new LinearLayout(ctx);
            mid.setOrientation(LinearLayout.VERTICAL);

            LinearLayout top = new LinearLayout(ctx);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);

            titleTv = new TextView(ctx);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f);
            titleTv.setTypeface(AndroidUtilities.bold());
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            top.addView(titleTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            tagPill = new TextView(ctx);
            tagPill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            tagPill.setTypeface(AndroidUtilities.bold());
            tagPill.setSingleLine(true);
            tagPill.setMaxWidth(AndroidUtilities.dp(92));
            tagPill.setEllipsize(TextUtils.TruncateAt.END);
            tagPill.setPadding(AndroidUtilities.dp(7), AndroidUtilities.dp(2), AndroidUtilities.dp(7), AndroidUtilities.dp(2));
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            tLp.leftMargin = AndroidUtilities.dp(6);
            top.addView(tagPill, tLp);
            mid.addView(top, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            descTv = new TextView(ctx);
            descTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.8f);
            descTv.setSingleLine(false);
            descTv.setMaxLines(2);
            descTv.setLineSpacing(AndroidUtilities.dp(1.5f), 1.0f);
            descTv.setEllipsize(TextUtils.TruncateAt.END);
            descTv.setPadding(0, AndroidUtilities.dp(2), 0, 0);
            mid.addView(descTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            mLp.leftMargin = AndroidUtilities.dp(13);
            mLp.rightMargin = AndroidUtilities.dp(8);
            cardRow.addView(mid, mLp);

            actionBtn = new TextView(ctx);
            actionBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
            actionBtn.setTypeface(AndroidUtilities.bold());
            actionBtn.setGravity(Gravity.CENTER);
            actionBtn.setMinWidth(AndroidUtilities.dp(50));
            actionBtn.setPadding(AndroidUtilities.dp(10), 0, AndroidUtilities.dp(10), 0);
            cardRow.addView(actionBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 30, Gravity.CENTER_VERTICAL));

            outer.addView(cardRow, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }

        private void styleActionPill(String label, boolean installedOrMuted, boolean jump) {
            actionBtn.setText(label);
            if (jump) {
                actionBtn.setMinWidth(AndroidUtilities.dp(36));
                actionBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f);
                actionBtn.setTextColor(AuraUiHelper.softBlueText());
                actionBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 15));
            } else if (installedOrMuted) {
                actionBtn.setMinWidth(AndroidUtilities.dp(46));
                actionBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
                actionBtn.setTextColor(AuraUiHelper.textSecondary());
                actionBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softGrayBg(), 0, 15));
            } else {
                actionBtn.setMinWidth(AndroidUtilities.dp(52));
                actionBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
                actionBtn.setTextColor(AuraUiHelper.softBlueText());
                actionBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 15));
            }
        }

        void bind(final StoreRow row) {
            final Context ctx = cardRow.getContext();
            cardRow.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.cardBg(), 0, 16));
            titleTv.setTextColor(AuraUiHelper.textPrimary());
            descTv.setTextColor(AuraUiHelper.textSecondary());
            titleTv.setSingleLine(true);
            titleTv.setMaxLines(1);

            if (row.type == StoreRow.TYPE_CATALOG) {
                bindCatalog(ctx, row.catalog);
            } else if (row.type == StoreRow.TYPE_CUSTOM_MCP) {
                bindMcp(ctx, row.mcp);
            } else if (row.type == StoreRow.TYPE_CUSTOM_PLUGIN) {
                bindCustomPlugin(ctx, row.customPlugin);
            } else if (row.type == StoreRow.TYPE_CUSTOM_SKILL) {
                bindCustomSkill(ctx, row.skillFile);
            } else if (row.type == StoreRow.TYPE_LOOP) {
                bindLoop(ctx, row.loop);
            } else if (row.type == StoreRow.TYPE_REGISTRY_BTN) {
                setIconBadge(R.drawable.aura_ic_globe, 0xFF1E88E5);
                titleTv.setText(row.title);
                descTv.setText(row.subtitle);
                tagPill.setVisibility(View.VISIBLE);
                tagPill.setText("Live");
                tagPill.setTextColor(AuraUiHelper.softBlueText());
                tagPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 8));
                styleActionPill("\u203A", false, true);
                cardRow.setOnClickListener(v -> triggerRegistrySearch(ctx));
                actionBtn.setOnClickListener(v -> triggerRegistrySearch(ctx));
            } else if (row.type == StoreRow.TYPE_REGISTRY_ITEM) {
                final AuraMcpClient.RegistryItem ri = row.regItem;
                final AuraMcpClient.McpServer existing = findInstalledMcpByUrl(ri.remoteUrl);
                setIconBadge(R.drawable.aura_ic_mcp, 0xFF6366F1);
                titleTv.setSingleLine(false);
                titleTv.setMaxLines(2);
                titleTv.setText(ri.title);
                descTv.setText(ri.description);
                boolean installed = existing != null;
                tagPill.setVisibility(View.VISIBLE);
                String tLabel = "sse".equalsIgnoreCase(ri.transportType) ? ("SSE \u00B7 v" + ri.version) : ("HTTP \u00B7 v" + ri.version);
                tagPill.setText(installed ? (existing.tools.size() + " tools") : tLabel);
                tagPill.setTextColor(installed ? AuraUiHelper.softGreenText() : AuraUiHelper.softBlueText());
                tagPill.setBackground(AuraUiHelper.makeRoundedDrawable(installed ? AuraUiHelper.softGreenBg() : AuraUiHelper.softBlueBg(), 0, 8));
                styleActionPill(installed ? "\u2022\u2022\u2022" : "Get", installed, false);
                View.OnClickListener click = v -> {
                    if (existing != null) {
                        showMcpOptions(actionBtn, existing);
                    } else {
                        installRegistryItem(ctx, ri);
                    }
                };
                cardRow.setOnClickListener(click);
                actionBtn.setOnClickListener(click);
            }
        }

        private void bindCatalog(final Context ctx, final AuraStoreCatalog.CatalogItem ci) {
            setIconBadge(ci.iconRes, ci.accentColor);
            titleTv.setText(ci.title);
            descTv.setText(ci.description);

            if (ci.kind == AuraStoreCatalog.KIND_MCP) {
                final AuraMcpClient.McpServer existing = findInstalledMcpByUrl(ci.endpointOrFile);
                boolean installed = existing != null;
                tagPill.setVisibility(View.VISIBLE);
                if (installed) {
                    tagPill.setText(existing.enabled ? (existing.tools.size() + " tools") : "Paused");
                    tagPill.setTextColor(existing.enabled ? AuraUiHelper.softGreenText() : AuraUiHelper.softGrayText());
                    tagPill.setBackground(AuraUiHelper.makeRoundedDrawable(existing.enabled ? AuraUiHelper.softGreenBg() : AuraUiHelper.softGrayBg(), 0, 8));
                } else {
                    tagPill.setText(ci.badgeText);
                    boolean isFree = "Free".equalsIgnoreCase(ci.badgeText);
                    tagPill.setTextColor(isFree ? AuraUiHelper.softGreenText() : AuraUiHelper.softBlueText());
                    tagPill.setBackground(AuraUiHelper.makeRoundedDrawable(isFree ? AuraUiHelper.softGreenBg() : AuraUiHelper.softBlueBg(), 0, 8));
                }
                styleActionPill(installed ? "\u2022\u2022\u2022" : "Get", installed, false);
                View.OnClickListener click = v -> {
                    if (existing != null) {
                        showMcpOptions(actionBtn, existing);
                    } else {
                        installCatalogMcp(ctx, ci);
                    }
                };
                cardRow.setOnClickListener(click);
                actionBtn.setOnClickListener(click);
            } else if (ci.kind == AuraStoreCatalog.KIND_PLUGIN) {
                final boolean on = AuraBuiltInPlugins.isEnabled(ctx, ci.endpointOrFile);
                tagPill.setVisibility(View.VISIBLE);
                tagPill.setText(on ? "Active" : "Free");
                tagPill.setTextColor(on ? AuraUiHelper.softGreenText() : AuraUiHelper.softBlueText());
                tagPill.setBackground(AuraUiHelper.makeRoundedDrawable(on ? AuraUiHelper.softGreenBg() : AuraUiHelper.softBlueBg(), 0, 8));
                styleActionPill(on ? "\u2022\u2022\u2022" : "Get", on, false);
                View.OnClickListener click = v -> {
                    if (on) {
                        showBuiltInPluginOptions(ctx, actionBtn, ci);
                    } else {
                        AuraBuiltInPlugins.setEnabled(ctx, ci.endpointOrFile, true);
                        AuraUiHelper.showSuccessBulletin(AuraAiStoreActivity.this, ci.title + " activated for Aura AI");
                        rebuildRows(ctx);
                    }
                };
                cardRow.setOnClickListener(click);
                actionBtn.setOnClickListener(click);
            } else if (ci.kind == AuraStoreCatalog.KIND_SKILL) {
                final File skillFile = new File(new File(AuraAiWorkspace.getRoot(ctx), "skills"), ci.endpointOrFile);
                final boolean exists = skillFile.exists();
                final boolean on = exists && AuraAiWorkspace.isSkillEnabled(ctx, ci.endpointOrFile);
                tagPill.setVisibility(View.VISIBLE);
                tagPill.setText(exists ? (on ? "Active" : "Paused") : "Skill");
                tagPill.setTextColor(on ? AuraUiHelper.softGreenText() : AuraUiHelper.softGrayText());
                tagPill.setBackground(AuraUiHelper.makeRoundedDrawable(on ? AuraUiHelper.softGreenBg() : AuraUiHelper.softGrayBg(), 0, 8));
                styleActionPill(exists ? "\u2022\u2022\u2022" : "Get", exists, false);
                View.OnClickListener click = v -> {
                    if (exists) {
                        showSkillOptions(ctx, actionBtn, skillFile);
                    } else {
                        AuraAiWorkspace.writeFileInternal(ctx, "skills/" + ci.endpointOrFile, ci.skillContent, false);
                        AuraAiWorkspace.setSkillEnabled(ctx, ci.endpointOrFile, true);
                        AuraUiHelper.showSuccessBulletin(AuraAiStoreActivity.this, "Installed skill: " + ci.title);
                        rebuildRows(ctx);
                    }
                };
                cardRow.setOnClickListener(click);
                actionBtn.setOnClickListener(click);
            } else {
                tagPill.setVisibility(View.VISIBLE);
                if ("action_ntfy_push".equals(ci.id)) {
                    boolean active = !TextUtils.isEmpty(AuraBuiltInPlugins.getNtfyTopic(ctx));
                    tagPill.setText(active ? "Active" : "Free");
                    tagPill.setTextColor(active ? AuraUiHelper.softGreenText() : AuraUiHelper.softBlueText());
                    tagPill.setBackground(AuraUiHelper.makeRoundedDrawable(active ? AuraUiHelper.softGreenBg() : AuraUiHelper.softBlueBg(), 0, 8));
                } else if ("action_cloud_sandbox".equals(ci.id)) {
                    boolean hasSb = !TextUtils.isEmpty(AuraAiWorkspace.getModalSandboxUrl(ctx))
                            || !TextUtils.isEmpty(AuraAiWorkspace.getE2bApiKey(ctx))
                            || !TextUtils.isEmpty(AuraBuiltInPlugins.getOnlineCompilerApiKey(ctx));
                    tagPill.setText(hasSb ? "Configured" : "Modal \u00B7 E2B");
                    tagPill.setTextColor(hasSb ? AuraUiHelper.softGreenText() : AuraUiHelper.softBlueText());
                    tagPill.setBackground(AuraUiHelper.makeRoundedDrawable(hasSb ? AuraUiHelper.softGreenBg() : AuraUiHelper.softBlueBg(), 0, 8));
                } else {
                    tagPill.setText("Ready");
                    tagPill.setTextColor(AuraUiHelper.softBlueText());
                    tagPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 8));
                }
                styleActionPill("\u203A", false, true);
                View.OnClickListener click = v -> openBuiltInAction(ctx, ci.endpointOrFile);
                cardRow.setOnClickListener(click);
                actionBtn.setOnClickListener(click);
            }
        }

        private void bindMcp(final Context ctx, final AuraMcpClient.McpServer s) {
            setIconBadge(R.drawable.aura_ic_mcp, s.accentColor != 0 ? s.accentColor : 0xFF2563EB);
            titleTv.setText(s.name);
            descTv.setText(!TextUtils.isEmpty(s.description) ? s.description : s.url);
            tagPill.setVisibility(View.VISIBLE);
            tagPill.setText(s.enabled ? (s.tools.size() + " tools") : "Off");
            tagPill.setTextColor(s.enabled ? AuraUiHelper.softGreenText() : AuraUiHelper.softGrayText());
            tagPill.setBackground(AuraUiHelper.makeRoundedDrawable(s.enabled ? AuraUiHelper.softGreenBg() : AuraUiHelper.softGrayBg(), 0, 8));
            styleActionPill("\u2022\u2022\u2022", true, false);
            View.OnClickListener click = v -> showMcpOptions(actionBtn, s);
            cardRow.setOnClickListener(click);
            actionBtn.setOnClickListener(click);
        }

        private void bindCustomPlugin(final Context ctx, final AuraAiWorkspace.CustomPlugin cp) {
            setIconBadge(R.drawable.aura_ic_plugin, 0xFF0EA5E9);
            titleTv.setText(cp.name);
            descTv.setText(!TextUtils.isEmpty(cp.description) ? cp.description : cp.url);
            tagPill.setVisibility(View.VISIBLE);
            tagPill.setText(cp.enabled ? cp.method : "Off");
            tagPill.setTextColor(cp.enabled ? AuraUiHelper.softBlueText() : AuraUiHelper.softGrayText());
            tagPill.setBackground(AuraUiHelper.makeRoundedDrawable(cp.enabled ? AuraUiHelper.softBlueBg() : AuraUiHelper.softGrayBg(), 0, 8));
            styleActionPill("\u2022\u2022\u2022", true, false);
            View.OnClickListener click = v -> showCustomPluginOptions(ctx, actionBtn, cp);
            cardRow.setOnClickListener(click);
            actionBtn.setOnClickListener(click);
        }

        private void bindCustomSkill(final Context ctx, final File f) {
            setIconBadge(R.drawable.aura_ic_skill, 0xFF8B5CF6);
            titleTv.setText(f.getName());
            descTv.setText("Procedural AI Skill (.md)");
            boolean on = AuraAiWorkspace.isSkillEnabled(ctx, f.getName());
            tagPill.setVisibility(View.VISIBLE);
            tagPill.setText(on ? "Active" : "Paused");
            tagPill.setTextColor(on ? AuraUiHelper.softGreenText() : AuraUiHelper.softGrayText());
            tagPill.setBackground(AuraUiHelper.makeRoundedDrawable(on ? AuraUiHelper.softGreenBg() : AuraUiHelper.softGrayBg(), 0, 8));
            styleActionPill("\u2022\u2022\u2022", true, false);
            View.OnClickListener click = v -> showSkillOptions(ctx, actionBtn, f);
            cardRow.setOnClickListener(click);
            actionBtn.setOnClickListener(click);
        }

        private void bindLoop(final Context ctx, final AuraAiWorkspace.LoopTask lt) {
            setIconBadge(R.drawable.aura_ic_timer, 0xFF10B981);
            titleTv.setText(lt.prompt);
            descTv.setText("Every " + lt.intervalMinutes + " min (/loop automation)");
            tagPill.setVisibility(View.VISIBLE);
            tagPill.setText(lt.enabled ? "Active" : "Paused");
            tagPill.setTextColor(lt.enabled ? AuraUiHelper.softGreenText() : AuraUiHelper.softGrayText());
            tagPill.setBackground(AuraUiHelper.makeRoundedDrawable(lt.enabled ? AuraUiHelper.softGreenBg() : AuraUiHelper.softGrayBg(), 0, 8));
            styleActionPill("\u2022\u2022\u2022", true, false);
            View.OnClickListener click = v -> showLoopOptions(ctx, actionBtn, lt);
            cardRow.setOnClickListener(click);
            actionBtn.setOnClickListener(click);
        }

        private void setIconBadge(int iconRes, int accentColor) {
            boolean dark = AuraUiHelper.isDarkSurface();
            int safeColor = AuraStoreCatalog.resolveBadgeColor(accentColor, dark);
            int tintBg = (safeColor & 0x00FFFFFF) | (dark ? 0x3D000000 : 0x1A000000);
            iconBox.setBackground(AuraUiHelper.makeRoundedDrawable(tintBg, 0, 13));
            iconIv.setImageResource(iconRes);
            iconIv.setColorFilter(dark ? Color.WHITE : safeColor, PorterDuff.Mode.SRC_IN);
        }
    }

    // ---- Install & Management Flows ----
    private void installCatalogMcp(final Context ctx, final AuraStoreCatalog.CatalogItem ci) {
        if ("none".equals(ci.authMode)) {
            AuraMcpClient.McpServer s = new AuraMcpClient.McpServer();
            s.id = UUID.randomUUID().toString();
            s.name = ci.title;
            s.url = ci.endpointOrFile;
            s.authType = "none";
            s.description = ci.description;
            s.category = ci.category;
            s.accentColor = ci.accentColor;
            s.enabled = true;
            AuraMcpClient.upsertServer(ctx, s);
            rebuildRows(ctx);
            AuraUiHelper.showInfoBulletin(this, "Connecting " + ci.title + "...");
            AuraMcpClient.discoverToolsAsync(ctx, s, (ok, summary, tools) -> {
                Activity act = activeParentActivity();
                if (act == null) return;
                if (ok) {
                    AuraUiHelper.showSuccessBulletin(AuraAiStoreActivity.this, ci.title + ": " + summary);
                } else {
                    AuraUiHelper.showErrorBulletin(AuraAiStoreActivity.this, ci.title + ": " + summary);
                }
                rebuildRows(act);
            });
            return;
        }
        showConnectKeyOrOAuthDialog(ctx, ci);
    }

    private void installRegistryItem(final Context ctx, final AuraMcpClient.RegistryItem ri) {
        final AuraMcpClient.McpServer s = new AuraMcpClient.McpServer();
        s.id = UUID.randomUUID().toString();
        s.name = ri.title;
        s.url = ri.remoteUrl;
        s.description = ri.description;
        s.authType = "none";
        s.transport = "sse".equalsIgnoreCase(ri.transportType) ? "sse" : "auto";
        s.accentColor = 0xFF6366F1;
        s.enabled = true;
        AuraMcpClient.upsertServer(ctx, s);
        rebuildRows(ctx);
        AuraUiHelper.showInfoBulletin(this, "Testing " + ri.title + "...");
        AuraMcpClient.discoverToolsAsync(ctx, s, (ok, summary, tools) -> {
            Activity act = activeParentActivity();
            if (act == null) return;
            if (!ok && (summary.contains("401") || summary.contains("403"))) {
                promptAuthForMcpServer(act, s);
            } else if (ok) {
                AuraUiHelper.showSuccessBulletin(AuraAiStoreActivity.this, ri.title + ": " + summary);
            } else {
                AuraUiHelper.showErrorBulletin(AuraAiStoreActivity.this, ri.title + ": " + summary);
            }
            rebuildRows(act);
        });
    }

    private void promptAuthForMcpServer(final Activity act, final AuraMcpClient.McpServer s) {
        AlertDialog.Builder b = new AlertDialog.Builder(act);
        b.setTitle(s.name + " Needs Sign-In");
        b.setMessage("This connector requires sign-in. Sign in with your browser or paste an API key.");
        b.setPositiveButton("Browser OAuth", (d, w) -> {
            AuraUiHelper.showInfoBulletin(AuraAiStoreActivity.this, "Checking OAuth metadata...");
            AuraMcpClient.startOAuthFlowAsync(act, s, new AuraMcpClient.OAuthStartCallback() {
                @Override
                public void onLaunchedBrowser() {
                    if (activeParentActivity() != null) {
                        AuraUiHelper.showInfoBulletin(AuraAiStoreActivity.this, "Finish sign-in in browser to connect " + s.name);
                    }
                }

                @Override
                public void onNeedsManualKey(String reason) {
                    Activity a2 = activeParentActivity();
                    if (a2 != null) {
                        AuraUiHelper.showErrorBulletin(AuraAiStoreActivity.this, reason);
                        showEditMcpDialog(a2, s, false);
                    }
                }
            });
        });
        b.setNeutralButton("Add API Key", (d, w) -> AndroidUtilities.runOnUIThread(() -> {
            Activity a2 = activeParentActivity();
            if (a2 != null) showEditMcpDialog(a2, s, false);
        }));
        b.setNegativeButton("Later", null);
        showDialog(b.create());
    }

    private void installFreeStarterPack(final Context ctx) {
        if (installingStarter) {
            AuraUiHelper.showInfoBulletin(this, "Free Starter setup is already running...");
            return;
        }
        String[] starterUrls = new String[]{
                "https://mcp.context7.com/mcp",
                "https://mcp.deepwiki.com/mcp",
                "https://developerknowledge.googleapis.com/mcp",
                "https://mcp.exa.ai/mcp",
                "https://mcp.api.coingecko.com/mcp"
        };
        List<AuraStoreCatalog.CatalogItem> all = AuraStoreCatalog.getAllItems();
        List<AuraMcpClient.McpServer> toAdd = new ArrayList<>();
        for (String u : starterUrls) {
            if (findInstalledMcpByUrl(u) != null) continue;
            String normU = AuraMcpClient.normalizeServerUrl(u);
            for (AuraStoreCatalog.CatalogItem ci : all) {
                if (ci.kind == AuraStoreCatalog.KIND_MCP && normU.equals(AuraMcpClient.normalizeServerUrl(ci.endpointOrFile))) {
                    AuraMcpClient.McpServer s = new AuraMcpClient.McpServer();
                    s.id = UUID.randomUUID().toString();
                    s.name = ci.title;
                    s.url = ci.endpointOrFile;
                    s.authType = "none";
                    s.transport = "auto";
                    s.description = ci.description;
                    s.category = ci.category;
                    s.accentColor = ci.accentColor;
                    s.enabled = true;
                    AuraMcpClient.upsertServer(ctx, s);
                    toAdd.add(s);
                    break;
                }
            }
        }
        rebuildRows(ctx);
        if (toAdd.isEmpty()) {
            AuraUiHelper.showInfoBulletin(this, "All 5 Free Starter MCPs are already installed");
            return;
        }
        installingStarter = true;
        final int total = toAdd.size();
        final java.util.concurrent.atomic.AtomicInteger remaining = new java.util.concurrent.atomic.AtomicInteger(total);
        final java.util.concurrent.atomic.AtomicInteger okCount = new java.util.concurrent.atomic.AtomicInteger(0);
        AuraUiHelper.showInfoBulletin(this, "Connecting " + total + " free connectors...");
        for (AuraMcpClient.McpServer s : toAdd) {
            AuraMcpClient.discoverToolsAsync(ctx, s, (ok, summary, tools) -> {
                if (ok) okCount.incrementAndGet();
                int left = remaining.decrementAndGet();
                Activity act = activeParentActivity();
                if (act != null) rebuildRows(act);
                if (left == 0) {
                    installingStarter = false;
                    if (act != null) {
                        int okN = okCount.get();
                        String msg = "Free Starter ready: " + okN + "/" + total + " MCPs connected";
                        if (okN > 0) AuraUiHelper.showSuccessBulletin(AuraAiStoreActivity.this, msg);
                        else AuraUiHelper.showErrorBulletin(AuraAiStoreActivity.this, msg);
                    }
                }
            });
        }
    }

    private void runTestAllMcps(final Context ctx) {
        if (testingAllMcps) {
            AuraUiHelper.showInfoBulletin(this, "Connector check already running...");
            return;
        }
        testingAllMcps = true;
        AuraUiHelper.showInfoBulletin(this, "Testing enabled MCP connectors...");
        AuraMcpClient.testAllServersAsync(ctx, (okCount, totalCount, report) -> {
            testingAllMcps = false;
            Activity act = activeParentActivity();
            if (act == null) return;
            rebuildRows(act);
            AlertDialog.Builder b = new AlertDialog.Builder(act);
            b.setTitle("MCP Health Check (" + okCount + "/" + totalCount + " Online)");
            b.setMessage(report);
            b.setPositiveButton("OK", null);
            showDialog(b.create());
        });
    }

    private void showImportMcpDialog(final Context ctx) {
        EditText pasteEt = AuraUiHelper.createStyledInput(ctx,
                "Paste mcpServers JSON, VS Code/OpenCode JSON, claude mcp add command, or https:// URLs...", "", true);
        pasteEt.setMinLines(4);
        pasteEt.setMaxLines(6);
        ScrollView formSv = new ScrollView(ctx);
        formSv.addView(AuraUiHelper.wrapDialogField(ctx, pasteEt));
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Import MCP JSON / CLI / URL");
        b.setMessage("Works with Claude, Cursor, Antigravity, VS Code, OpenCode configs, terminal commands, and web connector links.");
        b.setView(formSv);
        b.setPositiveButton("Import & Connect", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog dlg = b.create();
        showDialog(dlg);
        View pos = dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (pos != null) {
            pos.setOnClickListener(v -> {
                String raw = pasteEt.getText() != null ? pasteEt.getText().toString() : "";
                AuraMcpClient.ParsedMcpImport parsed = AuraMcpClient.parseMcpImportInput(raw);
                if (!TextUtils.isEmpty(parsed.error)) {
                    AuraUiHelper.showErrorBulletin(this, parsed.error);
                    return;
                }
                dlg.dismiss();
                if (parsed.servers.isEmpty() && !parsed.skippedStdio.isEmpty()) {
                    AndroidUtilities.runOnUIThread(() -> {
                        Activity a2 = activeParentActivity();
                        if (a2 == null) return;
                        AlertDialog.Builder sb = new AlertDialog.Builder(a2);
                        sb.setTitle("Desktop-Only Connectors");
                        sb.setMessage("Skipped local command server(s): " + TextUtils.join(", ", parsed.skippedStdio)
                                + "\n\nPhones cannot run desktop npx/uvx commands directly. Search the Official MCP Registry for online versions or use Zapier/Pipedream MCP.");
                        sb.setPositiveButton("Search Registry", (d2, w2) -> {
                            currentTab = TAB_CONNECTORS;
                            activeCategory = null;
                            if (searchBox != null) searchBox.setText(parsed.skippedStdio.get(0));
                            triggerRegistrySearch(a2);
                        });
                        sb.setNegativeButton("Close", null);
                        showDialog(sb.create());
                    });
                    return;
                }
                List<AuraStoreCatalog.CatalogItem> catalogMcps = AuraStoreCatalog.searchMcpCatalog("");
                for (AuraMcpClient.McpServer s : parsed.servers) {
                    String normU = AuraMcpClient.normalizeServerUrl(s.url);
                    for (AuraStoreCatalog.CatalogItem ci : catalogMcps) {
                        if (normU.equals(AuraMcpClient.normalizeServerUrl(ci.endpointOrFile))) {
                            if (TextUtils.isEmpty(s.description)) s.description = ci.description;
                            if (TextUtils.isEmpty(s.category)) s.category = ci.category;
                            s.accentColor = ci.accentColor;
                            if (s.name != null && s.name.equalsIgnoreCase(AuraMcpClient.humanizeUrlName(s.url))) {
                                s.name = ci.title;
                            }
                            if (s.url != null && !s.url.contains("?")) {
                                s.url = ci.endpointOrFile;
                            }
                            break;
                        }
                    }
                    AuraMcpClient.upsertServer(ctx, s);
                }
                rebuildRows(ctx);
                String note = "Imported " + parsed.servers.size() + " connector(s)";
                if (!parsed.skippedStdio.isEmpty()) {
                    note += " (skipped " + parsed.skippedStdio.size() + " desktop-only)";
                }
                AuraUiHelper.showSuccessBulletin(this, note + " — testing...");
                final boolean single = parsed.servers.size() == 1;
                for (final AuraMcpClient.McpServer s : parsed.servers) {
                    AuraMcpClient.discoverToolsAsync(ctx, s, (ok, summary, tools) -> {
                        Activity act = activeParentActivity();
                        if (act == null) return;
                        rebuildRows(act);
                        if (single) {
                            if (!ok && (summary.contains("401") || summary.contains("403"))) {
                                promptAuthForMcpServer(act, s);
                            } else if (ok) {
                                AuraUiHelper.showSuccessBulletin(AuraAiStoreActivity.this, s.name + ": " + summary);
                            } else {
                                AuraUiHelper.showErrorBulletin(AuraAiStoreActivity.this, s.name + ": " + summary);
                            }
                        }
                    });
                }
            });
        }
    }

    private void showConnectKeyOrOAuthDialog(final Context ctx, final AuraStoreCatalog.CatalogItem ci) {
        final AuraMcpClient.McpServer s = new AuraMcpClient.McpServer();
        s.id = UUID.randomUUID().toString();
        s.name = ci.title;
        s.url = ci.endpointOrFile;
        s.description = ci.description;
        s.category = ci.category;
        s.accentColor = ci.accentColor;
        s.customHeaderName = ci.headerName;

        EditText tokEt = AuraUiHelper.createStyledInput(ctx, "Paste API Key / Bearer Token", "", false);
        tokEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        LinearLayout box = AuraUiHelper.wrapDialogField(ctx, tokEt);

        TextView oauthBtn = null;
        if ("oauth".equals(ci.authMode)) {
            oauthBtn = new TextView(ctx);
            oauthBtn.setText("Sign In with Browser");
            oauthBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
            oauthBtn.setTypeface(AndroidUtilities.bold());
            oauthBtn.setGravity(Gravity.CENTER);
            oauthBtn.setTextColor(Color.WHITE);
            oauthBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 12));
            oauthBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
            LinearLayout.LayoutParams oLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            oLp.topMargin = AndroidUtilities.dp(10);
            box.addView(oauthBtn, oLp);
        }

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Connect " + ci.title);
        b.setMessage(ci.description);
        b.setView(box);
        if (!TextUtils.isEmpty(ci.docsUrl)) {
            b.setNeutralButton("Get Key / Docs", (d, w) -> {
                try {
                    ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(ci.docsUrl)));
                } catch (Throwable ignore) {
                }
            });
        }
        b.setPositiveButton("Connect & Test", null);
        b.setNegativeButton("Cancel", null);
        final AlertDialog dlg = b.create();
        if (oauthBtn != null) {
            oauthBtn.setOnClickListener(v -> {
                AuraUiHelper.hapticTap(v);
                AuraUiHelper.showInfoBulletin(AuraAiStoreActivity.this, "Checking OAuth metadata...");
                AuraMcpClient.startOAuthFlowAsync(ctx, s, new AuraMcpClient.OAuthStartCallback() {
                    @Override
                    public void onLaunchedBrowser() {
                        try {
                            if (dlg.isShowing()) dlg.dismiss();
                        } catch (Throwable ignore) {
                        }
                        if (activeParentActivity() != null) {
                            AuraUiHelper.showInfoBulletin(AuraAiStoreActivity.this,
                                    "Finish sign-in in browser to connect " + ci.title);
                        }
                    }

                    @Override
                    public void onNeedsManualKey(String reason) {
                        if (activeParentActivity() != null) {
                            AuraUiHelper.showErrorBulletin(AuraAiStoreActivity.this, reason);
                        }
                    }
                });
            });
        }
        showDialog(dlg);
        View connPos = dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (connPos != null) {
            connPos.setOnClickListener(v -> {
                String tok = tokEt.getText().toString().trim();
                if (tok.isEmpty()) {
                    AuraUiHelper.showInfoBulletin(AuraAiStoreActivity.this,
                            "oauth".equals(ci.authMode) ? "Paste a key or use Browser OAuth first" : "Paste an API key / token first");
                    return;
                }
                dlg.dismiss();
                s.authType = TextUtils.isEmpty(ci.headerName) || "Authorization".equalsIgnoreCase(ci.headerName) ? "bearer" : "header";
                s.authToken = tok;
                s.enabled = true;
                AuraMcpClient.upsertServer(ctx, s);
                rebuildRows(ctx);
                AuraMcpClient.discoverToolsAsync(ctx, s, (ok, summary, tools) -> {
                    Activity act = activeParentActivity();
                    if (act == null) return;
                    if (ok) {
                        AuraUiHelper.showSuccessBulletin(AuraAiStoreActivity.this, ci.title + ": " + summary);
                    } else {
                        AuraUiHelper.showErrorBulletin(AuraAiStoreActivity.this, ci.title + ": " + summary);
                    }
                    rebuildRows(act);
                });
            });
        }
    }

    private View buildSheetStatTile(Context ctx, int count, String label, Runnable onClick) {
        LinearLayout tile = new LinearLayout(ctx);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.surfaceAltBg(), AuraUiHelper.cardBorder(), 14));
        tile.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(10));

        TextView numTv = new TextView(ctx);
        numTv.setText(String.valueOf(count));
        numTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        numTv.setTypeface(AndroidUtilities.bold());
        numTv.setTextColor(count > 0 ? AuraUiHelper.accentBlue() : AuraUiHelper.textPrimary());
        tile.addView(numTv);

        TextView lblTv = new TextView(ctx);
        lblTv.setText(label);
        lblTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        lblTv.setTextColor(AuraUiHelper.textSecondary());
        lblTv.setPadding(0, AndroidUtilities.dp(2), 0, 0);
        tile.addView(lblTv);

        tile.setOnClickListener(v -> onClick.run());
        return tile;
    }

    private View buildSheetActionRow(Context ctx, int iconRes, String title, String subtitle, boolean destructive, Runnable onClick) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int bg = destructive ? 0x10DC2626 : AuraUiHelper.pageBg();
        int border = destructive ? 0x33DC2626 : AuraUiHelper.cardBorder();
        row.setBackground(AuraUiHelper.makeRippleRoundedDrawable(bg, border, 13));
        row.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));

        ImageView iv = new ImageView(ctx);
        iv.setImageResource(iconRes);
        iv.setColorFilter(destructive ? 0xFFDC2626 : AuraUiHelper.accentBlue(), PorterDuff.Mode.SRC_IN);
        row.addView(iv, LayoutHelper.createLinear(20, 20, Gravity.CENTER_VERTICAL));

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView tTv = new TextView(ctx);
        tTv.setText(title);
        tTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        tTv.setTypeface(AndroidUtilities.bold());
        tTv.setTextColor(destructive ? 0xFFDC2626 : AuraUiHelper.textPrimary());
        col.addView(tTv);

        if (!TextUtils.isEmpty(subtitle)) {
            TextView sTv = new TextView(ctx);
            sTv.setText(subtitle);
            sTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            sTv.setTextColor(AuraUiHelper.textSecondary());
            sTv.setSingleLine(true);
            sTv.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(sTv);
        }
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        cLp.leftMargin = AndroidUtilities.dp(12);
        row.addView(col, cLp);

        TextView chev = new TextView(ctx);
        chev.setText("\u203A");
        chev.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        chev.setTypeface(AndroidUtilities.bold());
        chev.setTextColor(destructive ? 0xFFDC2626 : AuraUiHelper.textSecondary());
        row.addView(chev);

        row.setOnClickListener(v -> onClick.run());
        return row;
    }

    private void showMcpToolsSheet(final Context ctx, final AuraMcpClient.McpServer s) {
        if (s.tools.isEmpty()) {
            AuraUiHelper.showInfoBulletin(this, "No tools discovered yet. Tap Test & Refresh first.");
            return;
        }
        AuraUiHelper.SheetRootLayout container = AuraUiHelper.createBottomSheetRoot(ctx,
                s.name + " Tools",
                s.tools.size() + " tool" + (s.tools.size() == 1 ? "" : "s") + " exposed · tap any tool to run live");
        ScrollView scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, AndroidUtilities.dp(6), 0, AndroidUtilities.dp(4));
        scroll.addView(list, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        int displayH = ctx.getResources().getDisplayMetrics().heightPixels;
        int maxH = Math.min(AndroidUtilities.dp(380), (int) (displayH * 0.55f));
        container.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, maxH));
        container.setFlexChild(scroll, maxH);

        final BottomSheet sheet = new BottomSheet.Builder(ctx, true)
                .setApplyTopPadding(false)
                .setApplyBottomPadding(false)
                .setCustomView(container)
                .create();
        AuraUiHelper.configureScrollableSheet(sheet, scroll, true);

        for (final AuraMcpClient.McpTool t : s.tools) {
            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.pageBg(), AuraUiHelper.cardBorder(), 12));
            card.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));

            TextView nameTv = new TextView(ctx);
            nameTv.setText(t.name);
            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            nameTv.setTypeface(AndroidUtilities.bold());
            nameTv.setTextColor(AuraUiHelper.textPrimary());
            card.addView(nameTv);

            if (!TextUtils.isEmpty(t.inputSchemaSummary)) {
                TextView schTv = new TextView(ctx);
                schTv.setText("Args: " + t.inputSchemaSummary);
                schTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
                schTv.setTypeface(Typeface.MONOSPACE);
                schTv.setTextColor(AuraUiHelper.softBlueText());
                schTv.setPadding(0, AndroidUtilities.dp(2), 0, 0);
                card.addView(schTv);
            }
            if (!TextUtils.isEmpty(t.description)) {
                TextView descTv = new TextView(ctx);
                descTv.setText(t.description);
                descTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
                descTv.setTextColor(AuraUiHelper.textSecondary());
                descTv.setMaxLines(2);
                descTv.setEllipsize(TextUtils.TruncateAt.END);
                descTv.setPadding(0, AndroidUtilities.dp(2), 0, 0);
                card.addView(descTv);
            }
            card.setOnClickListener(v -> {
                sheet.dismiss();
                if (!s.enabled) {
                    AuraUiHelper.showInfoBulletin(AuraAiStoreActivity.this, "Connector is paused — enable it first");
                    return;
                }
                showSingleMcpToolDialog(ctx, s, t);
            });
            list.addView(card, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        }
        showDialog(sheet);
    }

    private void showMcpOptions(View anchor, final AuraMcpClient.McpServer s) {
        final Context ctx = activeParentActivity();
        if (ctx == null) return;
        String authLabel = TextUtils.isEmpty(s.authType) ? "KEYLESS" : s.authType.toUpperCase(Locale.US);

        AuraUiHelper.SheetRootLayout container = AuraUiHelper.createBottomSheetRoot(ctx, null, null);
        ScrollView outerScroll = new ScrollView(ctx);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        outerScroll.addView(body, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        int maxH = Math.min(AndroidUtilities.dp(560), (int) (ctx.getResources().getDisplayMetrics().heightPixels * 0.78f));
        container.addView(outerScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        container.setFlexChild(outerScroll, maxH);

        final BottomSheet sheet = new BottomSheet.Builder(ctx, true)
                .setApplyTopPadding(false)
                .setApplyBottomPadding(false)
                .setCustomView(container)
                .create();
        AuraUiHelper.configureScrollableSheet(sheet, outerScroll, true);

        // Hero Row: 48dp branded squircle + Name + Status & Auth pills
        LinearLayout heroRow = new LinearLayout(ctx);
        heroRow.setOrientation(LinearLayout.HORIZONTAL);
        heroRow.setGravity(Gravity.CENTER_VERTICAL);

        boolean dark = AuraUiHelper.isDarkSurface();
        int safeColor = AuraStoreCatalog.resolveBadgeColor(s.accentColor != 0 ? s.accentColor : 0xFF2563EB, dark);
        FrameLayout iconSq = new FrameLayout(ctx);
        iconSq.setBackground(AuraUiHelper.makeRoundedDrawable(safeColor, 0, 14));
        ImageView iconIv = new ImageView(ctx);
        iconIv.setImageResource(R.drawable.aura_ic_mcp);
        iconIv.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN);
        iconSq.addView(iconIv, LayoutHelper.createFrame(24, 24, Gravity.CENTER));
        heroRow.addView(iconSq, LayoutHelper.createLinear(48, 48, Gravity.CENTER_VERTICAL));

        LinearLayout titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView titleTv = new TextView(ctx);
        titleTv.setText(s.name);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17);
        titleTv.setTypeface(AndroidUtilities.bold());
        titleTv.setTextColor(AuraUiHelper.textPrimary());
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(titleTv);

        LinearLayout pillsRow = new LinearLayout(ctx);
        pillsRow.setOrientation(LinearLayout.HORIZONTAL);
        pillsRow.setGravity(Gravity.CENTER_VERTICAL);
        pillsRow.setPadding(0, AndroidUtilities.dp(4), 0, 0);

        TextView statusPill = new TextView(ctx);
        statusPill.setText(s.enabled ? "Enabled" : "Paused");
        statusPill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        statusPill.setTypeface(AndroidUtilities.bold());
        statusPill.setTextColor(s.enabled ? AuraUiHelper.softGreenText() : AuraUiHelper.softGrayText());
        statusPill.setBackground(AuraUiHelper.makeRoundedDrawable(s.enabled ? AuraUiHelper.softGreenBg() : AuraUiHelper.softGrayBg(), 0, 8));
        statusPill.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(2), AndroidUtilities.dp(8), AndroidUtilities.dp(2));
        pillsRow.addView(statusPill, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 6, 0));

        TextView authPill = new TextView(ctx);
        authPill.setText(authLabel);
        authPill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        authPill.setTypeface(AndroidUtilities.bold());
        authPill.setTextColor(AuraUiHelper.softBlueText());
        authPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 8));
        authPill.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(2), AndroidUtilities.dp(8), AndroidUtilities.dp(2));
        pillsRow.addView(authPill, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 6, 0));

        TextView trPill = new TextView(ctx);
        String trLabel = TextUtils.isEmpty(s.transport) ? "AUTO" : s.transport.toUpperCase(Locale.US);
        trPill.setText(trLabel);
        trPill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        trPill.setTypeface(AndroidUtilities.bold());
        trPill.setTextColor(AuraUiHelper.softGrayText());
        trPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softGrayBg(), 0, 8));
        trPill.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(2), AndroidUtilities.dp(8), AndroidUtilities.dp(2));
        pillsRow.addView(trPill);

        titleCol.addView(pillsRow);
        LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tcLp.leftMargin = AndroidUtilities.dp(12);
        heroRow.addView(titleCol, tcLp);
        body.addView(heroRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));

        // Tappable Endpoint Chip
        if (!TextUtils.isEmpty(s.url)) {
            TextView epChip = new TextView(ctx);
            epChip.setText(s.url);
            epChip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            epChip.setTypeface(Typeface.MONOSPACE);
            epChip.setTextColor(AuraUiHelper.textSecondary());
            epChip.setSingleLine(true);
            epChip.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            epChip.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.surfaceAltBg(), AuraUiHelper.cardBorder(), 10));
            epChip.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(7), AndroidUtilities.dp(10), AndroidUtilities.dp(7));
            epChip.setOnClickListener(v -> {
                AuraWebAppHelper.copyToClipboard(ctx, "MCP Endpoint", s.url);
                AuraUiHelper.showCopyBulletin(AuraAiStoreActivity.this, "Endpoint URL copied");
            });
            body.addView(epChip, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 6));
        }

        if (!TextUtils.isEmpty(s.lastStatus)) {
            TextView lastTv = new TextView(ctx);
            lastTv.setText("Status: " + s.lastStatus);
            lastTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            lastTv.setTextColor(AuraUiHelper.textSecondary());
            lastTv.setMaxLines(2);
            lastTv.setEllipsize(TextUtils.TruncateAt.END);
            body.addView(lastTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));
        }

        // 3 Interactive Capability Stat Tiles (Tools / Resources / Prompts)
        LinearLayout statsRow = new LinearLayout(ctx);
        statsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams t1Lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        t1Lp.rightMargin = AndroidUtilities.dp(6);
        statsRow.addView(buildSheetStatTile(ctx, s.tools.size(), "Tools", () -> {
            sheet.dismiss();
            showMcpToolsSheet(ctx, s);
        }), t1Lp);

        LinearLayout.LayoutParams t2Lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        t2Lp.rightMargin = AndroidUtilities.dp(6);
        statsRow.addView(buildSheetStatTile(ctx, s.resources.size(), "Resources", () -> {
            sheet.dismiss();
            showMcpResourcesDialog(ctx, s);
        }), t2Lp);

        statsRow.addView(buildSheetStatTile(ctx, s.prompts.size(), "Prompts", () -> {
            sheet.dismiss();
            showMcpPromptsDialog(ctx, s);
        }), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(statsRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 12));

        // Primary Control Pills: Test & Refresh + Pause/Enable
        LinearLayout primaryRow = new LinearLayout(ctx);
        primaryRow.setOrientation(LinearLayout.HORIZONTAL);

        TextView testBtn = new TextView(ctx);
        testBtn.setText("Test & Refresh");
        testBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        testBtn.setTypeface(AndroidUtilities.bold());
        testBtn.setTextColor(Color.WHITE);
        testBtn.setGravity(Gravity.CENTER);
        testBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 12));
        testBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
        testBtn.setOnClickListener(v -> {
            if (!s.enabled) {
                AuraUiHelper.showInfoBulletin(AuraAiStoreActivity.this, "Connector is paused — enable it first");
                return;
            }
            sheet.dismiss();
            AuraUiHelper.showInfoBulletin(AuraAiStoreActivity.this, "Testing " + s.name + "...");
            AuraMcpClient.discoverToolsAsync(ctx, s, (ok, summary, tools) -> {
                Activity act = activeParentActivity();
                if (act == null) return;
                if (ok) {
                    AuraUiHelper.showSuccessBulletin(AuraAiStoreActivity.this, s.name + ": " + summary);
                } else {
                    AuraUiHelper.showErrorBulletin(AuraAiStoreActivity.this, s.name + ": " + summary);
                }
                rebuildRows(act);
            });
        });
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.35f);
        tbLp.rightMargin = AndroidUtilities.dp(8);
        primaryRow.addView(testBtn, tbLp);

        TextView toggleBtn = new TextView(ctx);
        toggleBtn.setText(s.enabled ? "Pause" : "Enable");
        toggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        toggleBtn.setTypeface(AndroidUtilities.bold());
        toggleBtn.setTextColor(s.enabled ? AuraUiHelper.softGrayText() : AuraUiHelper.softGreenText());
        toggleBtn.setGravity(Gravity.CENTER);
        toggleBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(
                s.enabled ? AuraUiHelper.softGrayBg() : AuraUiHelper.softGreenBg(), 0, 12));
        toggleBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
        toggleBtn.setOnClickListener(v -> {
            AuraMcpClient.McpServer latest = AuraMcpClient.findServerById(ctx, s.id);
            AuraMcpClient.McpServer target = latest != null ? latest : s;
            target.enabled = !target.enabled;
            s.enabled = target.enabled;
            AuraMcpClient.upsertServer(ctx, target);
            rebuildRows(ctx);
            sheet.dismiss();
            AuraUiHelper.showInfoBulletin(AuraAiStoreActivity.this, target.name + (target.enabled ? " enabled" : " paused"));
        });
        primaryRow.addView(toggleBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.85f));
        body.addView(primaryRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 12));

        // Ripple Action Rows
        if (!s.tools.isEmpty()) {
            body.addView(buildSheetActionRow(ctx, R.drawable.aura_ic_terminal, "Test Tool Live",
                    "Invoke an MCP tool with custom JSON arguments", false, () -> {
                        sheet.dismiss();
                        if (!s.enabled) {
                            AuraUiHelper.showInfoBulletin(AuraAiStoreActivity.this, "Connector is paused — enable it first");
                            return;
                        }
                        showTestMcpToolDialog(ctx, s);
                    }), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        }

        boolean showOAuthRow = s.url != null && s.url.trim().startsWith("https://")
                && ((s.lastStatus != null && (s.lastStatus.contains("401") || s.lastStatus.contains("403")))
                || "oauth".equalsIgnoreCase(s.authType));
        if (showOAuthRow) {
            body.addView(buildSheetActionRow(ctx, R.drawable.aura_ic_key, "Sign In with Browser",
                    "Reconnect or sign in using your browser", false, () -> {
                        sheet.dismiss();
                        AuraUiHelper.showInfoBulletin(AuraAiStoreActivity.this, "Checking OAuth metadata...");
                        AuraMcpClient.startOAuthFlowAsync(ctx, s, new AuraMcpClient.OAuthStartCallback() {
                            @Override
                            public void onLaunchedBrowser() {
                                if (activeParentActivity() != null) {
                                    AuraUiHelper.showInfoBulletin(AuraAiStoreActivity.this, "Complete sign-in in browser");
                                }
                            }

                            @Override
                            public void onNeedsManualKey(String reason) {
                                Activity act = activeParentActivity();
                                if (act != null) {
                                    AuraUiHelper.showErrorBulletin(AuraAiStoreActivity.this, reason);
                                    showEditMcpDialog(act, s, false);
                                }
                            }
                        });
                    }), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        }

        int blockedPerms = s.countBlockedTools() + (s.allowBackground ? 0 : 1);
        String permSub = blockedPerms == 0
                ? "All Auto (Allow) \u2014 zero popups"
                : (blockedPerms + " blocked \u00B7 tap to manage");
        body.addView(buildSheetActionRow(ctx, R.drawable.aura_ic_shield, "Permissions",
                permSub, false, () -> {
                    sheet.dismiss();
                    showMcpPermissionsSheet(ctx, s);
                }), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        body.addView(buildSheetActionRow(ctx, R.drawable.msg_edit, "Edit URL & Credentials",
                "Update server URL, Bearer key, header, or OAuth", false, () -> {
                    sheet.dismiss();
                    showEditMcpDialog(ctx, s, false);
                }), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        body.addView(buildSheetActionRow(ctx, R.drawable.msg_delete, "Remove Connector",
                "Uninstall and clear stored credentials", true, () -> {
                    sheet.dismiss();
                    AlertDialog.Builder cb = new AlertDialog.Builder(ctx);
                    cb.setTitle("Remove Connector?");
                    cb.setMessage("Remove \"" + s.name + "\" and its credentials from Aura Store?");
                    cb.setPositiveButton("Remove", (d2, w2) -> {
                        AuraMcpClient.deleteServer(ctx, s.id);
                        rebuildRows(ctx);
                        AuraUiHelper.showDeleteBulletin(AuraAiStoreActivity.this, "Removed " + s.name);
                    });
                    cb.setNegativeButton("Cancel", null);
                    cb.makeRed(AlertDialog.BUTTON_POSITIVE);
                    showDialog(cb.create());
                }), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 4));

        showDialog(sheet);
    }

    private static String humanizeToolLabel(String rawName) {
        if (TextUtils.isEmpty(rawName)) return "Tool";
        String s = rawName.replace('_', ' ').replace('-', ' ').trim();
        s = s.replaceAll("([a-z])([A-Z])", "$1 $2");
        if (s.isEmpty()) return rawName;
        return Character.toUpperCase(s.charAt(0)) + s.substring(1).toLowerCase(Locale.US);
    }

    private LinearLayout buildPermissionCard(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), 0, 16));
        return card;
    }

    private View buildPermissionToggleRow(Context ctx, String label, boolean initiallyAllowed, boolean showDivider, Utilities.Callback<Boolean> onToggle) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(AuraUiHelper.makeRippleRoundedDrawable(Color.TRANSPARENT, 0, 0));
        row.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(13), AndroidUtilities.dp(14), AndroidUtilities.dp(13));

        TextView titleTv = new TextView(ctx);
        titleTv.setText(label);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        titleTv.setTextColor(AuraUiHelper.textPrimary());
        titleTv.setMaxLines(2);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(titleTv, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 12, 0));

        final TextView stateTv = new TextView(ctx);
        stateTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        stateTv.setTypeface(AndroidUtilities.bold());
        final boolean[] cur = new boolean[]{initiallyAllowed};
        Runnable renderState = () -> {
            stateTv.setText(cur[0] ? "Allow  \u2195" : "Block  \u2195");
            stateTv.setTextColor(cur[0] ? AuraUiHelper.accentBlue() : 0xFFDC2626);
        };
        renderState.run();
        row.addView(stateTv, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        row.setOnClickListener(v -> {
            AuraUiHelper.hapticTap(v);
            cur[0] = !cur[0];
            renderState.run();
            if (onToggle != null) onToggle.run(cur[0]);
        });
        wrap.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        if (showDivider) {
            View div = new View(ctx);
            div.setBackgroundColor(AuraUiHelper.dividerCol());
            wrap.addView(div, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1, 16, 0, 16, 0));
        }
        return wrap;
    }

    private void showMcpPermissionsSheet(final Context ctx, final AuraMcpClient.McpServer s) {
        AuraUiHelper.SheetRootLayout container = AuraUiHelper.createBottomSheetRoot(ctx, null, null);
        container.setBackgroundColor(AuraUiHelper.pageBg());
        ScrollView scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(AndroidUtilities.dp(4), AndroidUtilities.dp(6), AndroidUtilities.dp(4), AndroidUtilities.dp(8));
        scroll.addView(body, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        int displayH = ctx.getResources().getDisplayMetrics().heightPixels;
        int maxH = Math.min(AndroidUtilities.dp(560), (int) (displayH * 0.78f));
        container.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, maxH));
        container.setFlexChild(scroll, maxH);

        final BottomSheet sheet = new BottomSheet.Builder(ctx, true)
                .setApplyTopPadding(false)
                .setApplyBottomPadding(false)
                .setCustomView(container)
                .create();
        AuraUiHelper.configureScrollableSheet(sheet, scroll, true);

        // Muse-style centered brand header
        boolean dark = AuraUiHelper.isDarkSurface();
        int safeColor = AuraStoreCatalog.resolveBadgeColor(s.accentColor != 0 ? s.accentColor : 0xFF2563EB, dark);
        FrameLayout iconSq = new FrameLayout(ctx);
        iconSq.setBackground(AuraUiHelper.makeRoundedDrawable(safeColor, 0, 14));
        ImageView iconIv = new ImageView(ctx);
        iconIv.setImageResource(R.drawable.aura_ic_mcp);
        iconIv.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN);
        iconSq.addView(iconIv, LayoutHelper.createFrame(26, 26, Gravity.CENTER));
        LinearLayout.LayoutParams iconLp = LayoutHelper.createLinear(52, 52, Gravity.CENTER_HORIZONTAL);
        iconLp.bottomMargin = AndroidUtilities.dp(10);
        body.addView(iconSq, iconLp);

        TextView nameTv = new TextView(ctx);
        nameTv.setText(s.name);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 19);
        nameTv.setTypeface(AndroidUtilities.bold());
        nameTv.setTextColor(AuraUiHelper.textPrimary());
        nameTv.setGravity(Gravity.CENTER);
        body.addView(nameTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 4));

        TextView subTv = new TextView(ctx);
        subTv.setText(!TextUtils.isEmpty(s.description) ? s.description : "All actions run automatically by default (zero popups).");
        subTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        subTv.setTextColor(AuraUiHelper.textSecondary());
        subTv.setGravity(Gravity.CENTER);
        subTv.setPadding(AndroidUtilities.dp(12), 0, AndroidUtilities.dp(12), AndroidUtilities.dp(16));
        body.addView(subTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        List<AuraMcpClient.McpTool> readTools = new ArrayList<>();
        List<AuraMcpClient.McpTool> writeTools = new ArrayList<>();
        for (AuraMcpClient.McpTool t : s.tools) {
            if (AuraMcpClient.isReadOnlyToolName(t.name)) readTools.add(t);
            else writeTools.add(t);
        }

        final TextView resetBtn = new TextView(ctx);
        final Runnable syncResetLabel = () -> {
            int blk = s.countBlockedTools() + (s.allowBackground ? 0 : 1);
            resetBtn.setText(blk == 0 ? "All Auto (Allow)" : ("Allow All (" + blk + " blocked)"));
            resetBtn.setTextColor(blk == 0 ? AuraUiHelper.softGreenText() : Color.WHITE);
            resetBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(
                    blk == 0 ? AuraUiHelper.softGreenBg() : AuraUiHelper.accentBlue(), 0, 12));
        };

        if (!readTools.isEmpty()) {
            TextView h1 = new TextView(ctx);
            h1.setText("Read permissions");
            h1.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            h1.setTypeface(AndroidUtilities.bold());
            h1.setTextColor(AuraUiHelper.textSecondary());
            h1.setPadding(AndroidUtilities.dp(8), 0, AndroidUtilities.dp(8), AndroidUtilities.dp(6));
            body.addView(h1);

            LinearLayout c1 = buildPermissionCard(ctx);
            for (int i = 0; i < readTools.size(); i++) {
                final AuraMcpClient.McpTool t = readTools.get(i);
                c1.addView(buildPermissionToggleRow(ctx, humanizeToolLabel(t.name), s.isToolAllowed(t.name), i < readTools.size() - 1, allowed -> {
                    AuraMcpClient.McpServer latest = AuraMcpClient.findServerById(ctx, s.id);
                    AuraMcpClient.McpServer target = latest != null ? latest : s;
                    target.setToolAllowed(t.name, allowed);
                    s.setToolAllowed(t.name, allowed);
                    AuraMcpClient.upsertServer(ctx, target);
                    syncResetLabel.run();
                }));
            }
            body.addView(c1, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 16));
        }

        if (!writeTools.isEmpty()) {
            TextView h2 = new TextView(ctx);
            h2.setText("Write and delete permissions");
            h2.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            h2.setTypeface(AndroidUtilities.bold());
            h2.setTextColor(AuraUiHelper.textSecondary());
            h2.setPadding(AndroidUtilities.dp(8), 0, AndroidUtilities.dp(8), AndroidUtilities.dp(6));
            body.addView(h2);

            LinearLayout c2 = buildPermissionCard(ctx);
            for (int i = 0; i < writeTools.size(); i++) {
                final AuraMcpClient.McpTool t = writeTools.get(i);
                c2.addView(buildPermissionToggleRow(ctx, humanizeToolLabel(t.name), s.isToolAllowed(t.name), i < writeTools.size() - 1, allowed -> {
                    AuraMcpClient.McpServer latest = AuraMcpClient.findServerById(ctx, s.id);
                    AuraMcpClient.McpServer target = latest != null ? latest : s;
                    target.setToolAllowed(t.name, allowed);
                    s.setToolAllowed(t.name, allowed);
                    AuraMcpClient.upsertServer(ctx, target);
                    syncResetLabel.run();
                }));
            }
            body.addView(c2, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 16));
        }

        if (readTools.isEmpty() && writeTools.isEmpty()) {
            LinearLayout emptyCard = buildPermissionCard(ctx);
            TextView emptyTv = new TextView(ctx);
            emptyTv.setText("Tap Test & Refresh to list individual tools. Every tool defaults to Allow (Auto) so automations never pause.");
            emptyTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            emptyTv.setTextColor(AuraUiHelper.textSecondary());
            emptyTv.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(14), AndroidUtilities.dp(16), AndroidUtilities.dp(14));
            emptyCard.addView(emptyTv);
            body.addView(emptyCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 16));
        }

        TextView h3 = new TextView(ctx);
        h3.setText("Background actions");
        h3.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        h3.setTypeface(AndroidUtilities.bold());
        h3.setTextColor(AuraUiHelper.textSecondary());
        h3.setPadding(AndroidUtilities.dp(8), 0, AndroidUtilities.dp(8), AndroidUtilities.dp(6));
        body.addView(h3);

        LinearLayout c3 = buildPermissionCard(ctx);
        c3.addView(buildPermissionToggleRow(ctx, "Background automations", s.allowBackground, false, allowed -> {
            AuraMcpClient.McpServer latest = AuraMcpClient.findServerById(ctx, s.id);
            AuraMcpClient.McpServer target = latest != null ? latest : s;
            target.allowBackground = allowed;
            s.allowBackground = allowed;
            AuraMcpClient.upsertServer(ctx, target);
            syncResetLabel.run();
        }));
        body.addView(c3, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 16));

        resetBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        resetBtn.setTypeface(AndroidUtilities.bold());
        resetBtn.setGravity(Gravity.CENTER);
        resetBtn.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(11), AndroidUtilities.dp(14), AndroidUtilities.dp(11));
        syncResetLabel.run();
        resetBtn.setOnClickListener(v -> {
            AuraMcpClient.McpServer latest = AuraMcpClient.findServerById(ctx, s.id);
            AuraMcpClient.McpServer target = latest != null ? latest : s;
            target.allowAllTools();
            s.allowAllTools();
            AuraMcpClient.upsertServer(ctx, target);
            sheet.dismiss();
            AuraUiHelper.showSuccessBulletin(AuraAiStoreActivity.this, "All " + target.name + " permissions set to Allow (Auto)");
        });
        body.addView(resetBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 6));

        TextView footTv = new TextView(ctx);
        footTv.setText("Everything defaults to Allow (Auto) so Aura AI never interrupts your automations. Switch any action to Block anytime.");
        footTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        footTv.setTextColor(AuraUiHelper.textSecondary());
        footTv.setGravity(Gravity.CENTER);
        footTv.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(4), AndroidUtilities.dp(12), AndroidUtilities.dp(4));
        body.addView(footTv);

        showDialog(sheet);
    }

    private void showMcpResourcesDialog(final Context ctx, final AuraMcpClient.McpServer s) {
        if (s.resources.isEmpty()) {
            if (!s.enabled) {
                AuraUiHelper.showInfoBulletin(this, "Connector is paused — enable it first");
                return;
            }
            AuraUiHelper.showInfoBulletin(this, "Checking resources on " + s.name + "...");
            final Context app = ctx.getApplicationContext();
            IO_EXEC.execute(() -> {
                String out = AuraMcpClient.listResourcesSync(app, s.id);
                AndroidUtilities.runOnUIThread(() -> {
                    Activity act = activeParentActivity();
                    if (act == null) return;
                    rebuildRows(act);
                    AuraMcpClient.McpServer refreshed = AuraMcpClient.findByUrl(act, s.url);
                    if (refreshed != null && !refreshed.resources.isEmpty()) {
                        showMcpResourcesDialog(act, refreshed);
                    } else {
                        AlertDialog.Builder b = new AlertDialog.Builder(act);
                        b.setTitle(s.name + " Resources");
                        b.setMessage(out);
                        b.setPositiveButton("OK", null);
                        showDialog(b.create());
                    }
                });
            });
            return;
        }
        CharSequence[] items = new CharSequence[s.resources.size()];
        for (int i = 0; i < s.resources.size(); i++) {
            AuraMcpClient.McpResource r = s.resources.get(i);
            items[i] = (!TextUtils.isEmpty(r.name) ? r.name : r.uri) + "\n" + r.uri;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(s.name + " Resources (" + s.resources.size() + ")");
        b.setItems(items, (d, idx) -> {
            if (!s.enabled) {
                AuraUiHelper.showInfoBulletin(AuraAiStoreActivity.this, "Connector is paused — enable it first");
                return;
            }
            final AuraMcpClient.McpResource res = s.resources.get(idx);
            final String title = !TextUtils.isEmpty(res.name) ? res.name : res.uri;
            AuraUiHelper.showInfoBulletin(AuraAiStoreActivity.this, "Reading " + res.uri + "...");
            final Context app = ctx.getApplicationContext();
            IO_EXEC.execute(() -> {
                String content = AuraMcpClient.readResourceSync(app, s.id, res.uri);
                AndroidUtilities.runOnUIThread(() -> {
                    Activity act = activeParentActivity();
                    if (act == null) return;
                    AlertDialog.Builder rb = new AlertDialog.Builder(act);
                    rb.setTitle(title);
                    rb.setMessage(content);
                    rb.setPositiveButton("OK", null);
                    showDialog(rb.create());
                });
            });
        });
        b.setNegativeButton("Close", null);
        showDialog(b.create());
    }

    private void showMcpPromptsDialog(final Context ctx, final AuraMcpClient.McpServer s) {
        if (s.prompts.isEmpty()) {
            if (!s.enabled) {
                AuraUiHelper.showInfoBulletin(this, "Connector is paused — enable it first");
                return;
            }
            AuraUiHelper.showInfoBulletin(this, "Checking prompts on " + s.name + "...");
            final Context app = ctx.getApplicationContext();
            IO_EXEC.execute(() -> {
                String out = AuraMcpClient.listPromptsSync(app, s.id);
                AndroidUtilities.runOnUIThread(() -> {
                    Activity act = activeParentActivity();
                    if (act == null) return;
                    rebuildRows(act);
                    AuraMcpClient.McpServer refreshed = AuraMcpClient.findByUrl(act, s.url);
                    if (refreshed != null && !refreshed.prompts.isEmpty()) {
                        showMcpPromptsDialog(act, refreshed);
                    } else {
                        AlertDialog.Builder b = new AlertDialog.Builder(act);
                        b.setTitle(s.name + " Prompts");
                        b.setMessage(out);
                        b.setPositiveButton("OK", null);
                        showDialog(b.create());
                    }
                });
            });
            return;
        }
        CharSequence[] items = new CharSequence[s.prompts.size()];
        for (int i = 0; i < s.prompts.size(); i++) {
            AuraMcpClient.McpPrompt p = s.prompts.get(i);
            items[i] = p.name + (!TextUtils.isEmpty(p.argsSummary) ? ("(" + p.argsSummary + ")") : "")
                    + (!TextUtils.isEmpty(p.description) ? ("\n" + p.description) : "");
        }
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(s.name + " Prompts (" + s.prompts.size() + ")");
        b.setItems(items, (d, idx) -> {
            if (!s.enabled) {
                AuraUiHelper.showInfoBulletin(AuraAiStoreActivity.this, "Connector is paused — enable it first");
                return;
            }
            final AuraMcpClient.McpPrompt pr = s.prompts.get(idx);
            AndroidUtilities.runOnUIThread(() -> {
                Activity a2 = activeParentActivity();
                if (a2 == null) return;
                EditText argsEt = AuraUiHelper.createStyledInput(a2,
                        !TextUtils.isEmpty(pr.argsSummary) ? ("Args (" + pr.argsSummary + ")") : "JSON Args ({})", "{}", true);
                AlertDialog.Builder pb = new AlertDialog.Builder(a2);
                pb.setTitle("Expand Prompt: " + pr.name);
                pb.setView(AuraUiHelper.wrapDialogField(a2, argsEt));
                pb.setPositiveButton("Run", null);
                pb.setNegativeButton("Cancel", null);
                AlertDialog prDlg = pb.create();
                showDialog(prDlg);
                View prPos = prDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
                if (prPos != null) {
                    prPos.setOnClickListener(v -> {
                        JSONObject obj;
                        try {
                            String raw = argsEt.getText() != null ? argsEt.getText().toString().trim() : "";
                            obj = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
                        } catch (Throwable e) {
                            AuraUiHelper.showErrorBulletin(AuraAiStoreActivity.this, "Invalid JSON");
                            return;
                        }
                        prDlg.dismiss();
                        AuraUiHelper.showInfoBulletin(AuraAiStoreActivity.this, "Expanding " + pr.name + "...");
                        final Context app = a2.getApplicationContext();
                        IO_EXEC.execute(() -> {
                            String out = AuraMcpClient.getPromptSync(app, s.id, pr.name, obj);
                            AndroidUtilities.runOnUIThread(() -> {
                                Activity act = activeParentActivity();
                                if (act == null) return;
                                AlertDialog.Builder rb = new AlertDialog.Builder(act);
                                rb.setTitle("Prompt: " + pr.name);
                                rb.setMessage(out);
                                rb.setPositiveButton("OK", null);
                                showDialog(rb.create());
                            });
                        });
                    });
                }
            });
        });
        b.setNegativeButton("Close", null);
        showDialog(b.create());
    }

    private void showBuiltInPluginOptions(final Context ctx, View anchor, final AuraStoreCatalog.CatalogItem ci) {
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.aura_ic_sync, "Test Live", () -> {
            AuraUiHelper.showInfoBulletin(this, "Testing " + ci.title + "...");
            AuraBuiltInPlugins.testPluginAsync(ctx, ci.endpointOrFile, "", out -> {
                Activity act = activeParentActivity();
                if (act == null) return;
                AlertDialog.Builder b = new AlertDialog.Builder(act);
                b.setTitle(ci.title + " Live Test");
                b.setMessage(out);
                b.setPositiveButton("OK", null);
                showDialog(b.create());
            });
        });
        if (AuraBuiltInPlugins.ID_GITHUB.equals(ci.endpointOrFile)) {
            o.add(R.drawable.aura_ic_key, "Optional GitHub Token", () -> showPluginKeyDialog(
                    ctx, "GitHub Token", "GitHub PAT (optional for higher rate limits)",
                    AuraBuiltInPlugins.getGitHubToken(ctx), val -> AuraBuiltInPlugins.setGitHubToken(ctx, val)));
        } else if (AuraBuiltInPlugins.ID_WEB_SEARCH.equals(ci.endpointOrFile)) {
            o.add(R.drawable.aura_ic_key, "Optional Tavily Key (1,000/mo)", () -> showPluginKeyDialog(
                    ctx, "Tavily Search Key", "tvly-... (optional free key at tavily.com)",
                    AuraBuiltInPlugins.getTavilyApiKey(ctx), val -> AuraBuiltInPlugins.setTavilyApiKey(ctx, val)));
            o.add(R.drawable.aura_ic_key, "Optional Brave Search Key (2,000/mo)", () -> showPluginKeyDialog(
                    ctx, "Brave Search Key", "BSA... (optional free key at brave.com/search/api)",
                    AuraBuiltInPlugins.getBraveApiKey(ctx), val -> AuraBuiltInPlugins.setBraveApiKey(ctx, val)));
        } else if (AuraBuiltInPlugins.ID_WEB_FETCH.equals(ci.endpointOrFile)) {
            o.add(R.drawable.aura_ic_key, "Optional Jina Reader Key", () -> showPluginKeyDialog(
                    ctx, "Jina Reader Key", "jina_... (optional higher rate limit)",
                    AuraBuiltInPlugins.getJinaApiKey(ctx), val -> AuraBuiltInPlugins.setJinaApiKey(ctx, val)));
        }
        o.add(R.drawable.msg_delete, "Disable Plugin", true, () -> {
            AuraBuiltInPlugins.setEnabled(ctx, ci.endpointOrFile, false);
            rebuildRows(ctx);
            AuraUiHelper.showInfoBulletin(this, ci.title + " disabled");
        });
        o.setGravity(Gravity.RIGHT).show();
    }

    private void showPluginKeyDialog(Context ctx, String title, String hint, String currentVal, Utilities.Callback<String> onSave) {
        EditText et = AuraUiHelper.createStyledInput(ctx, hint, currentVal, false);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(title);
        b.setView(AuraUiHelper.wrapDialogField(ctx, et));
        b.setPositiveButton("Save", (d, w) -> {
            String val = et.getText() != null ? et.getText().toString().trim() : "";
            onSave.run(val);
            AuraUiHelper.showSuccessBulletin(this, val.isEmpty() ? (title + " cleared") : (title + " saved"));
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void showCustomPluginOptions(final Context ctx, View anchor, final AuraAiWorkspace.CustomPlugin cp) {
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.aura_ic_sync, "Test Plugin Live", () -> {
            EditText inp = AuraUiHelper.createStyledInput(ctx, "Sample {{query}} value", "test", false);
            AlertDialog.Builder b = new AlertDialog.Builder(ctx);
            b.setTitle("Test " + cp.name);
            b.setView(AuraUiHelper.wrapDialogField(ctx, inp));
            b.setPositiveButton("Run", (d, w) -> {
                final String q = inp.getText().toString();
                final Context app = ctx.getApplicationContext();
                IO_EXEC.execute(() -> {
                    JSONObject pArgs = new JSONObject();
                    try { pArgs.put("query", q); } catch (Throwable ignore) {}
                    String out = AuraAiWorkspace.runCustomPlugin(app, cp.name, pArgs);
                    AndroidUtilities.runOnUIThread(() -> {
                        Activity act = activeParentActivity();
                        if (act == null) return;
                        AlertDialog.Builder rb = new AlertDialog.Builder(act);
                        rb.setTitle(cp.name + " Output");
                        rb.setMessage(out);
                        rb.setPositiveButton("OK", null);
                        showDialog(rb.create());
                    });
                });
            });
            b.setNegativeButton("Cancel", null);
            showDialog(b.create());
        });
        o.add(R.drawable.aura_ic_general, cp.enabled ? "Pause" : "Enable", () -> {
            AuraAiWorkspace.toggleCustomPlugin(ctx, cp.id);
            rebuildRows(ctx);
        });
        o.add(R.drawable.msg_edit, "Edit Plugin", () -> showCustomPluginDialog(ctx, cp));
        o.add(R.drawable.msg_delete, "Delete", true, () -> {
            AuraAiWorkspace.deleteCustomPlugin(ctx, cp.id);
            rebuildRows(ctx);
        });
        o.setGravity(Gravity.RIGHT).show();
    }

    private void showSkillOptions(final Context ctx, View anchor, final File f) {
        final boolean on = AuraAiWorkspace.isSkillEnabled(ctx, f.getName());
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.aura_ic_general, on ? "Pause Skill" : "Enable Skill", () -> {
            AuraAiWorkspace.setSkillEnabled(ctx, f.getName(), !on);
            rebuildRows(ctx);
        });
        o.add(R.drawable.msg_edit, "View / Edit Skill", () -> showSkillEditorDialog(ctx, f.getName(), AuraAiWorkspace.readTextRaw(f, 8192)));
        o.add(R.drawable.msg_delete, "Uninstall Skill", true, () -> {
            AuraAiWorkspace.deleteFile(ctx, "skills/" + f.getName());
            rebuildRows(ctx);
        });
        o.setGravity(Gravity.RIGHT).show();
    }

    private void showLoopOptions(final Context ctx, View anchor, final AuraAiWorkspace.LoopTask lt) {
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.aura_ic_general, lt.enabled ? "Pause Automation" : "Resume Automation", () -> {
            AuraAiWorkspace.toggleLoopEnabled(ctx, lt.id);
            rebuildRows(ctx);
        });
        o.add(R.drawable.msg_delete, "Delete Automation", true, () -> {
            AuraAiWorkspace.deleteLoopsMatching(ctx, lt.id);
            rebuildRows(ctx);
        });
        o.setGravity(Gravity.RIGHT).show();
    }

    private void showNtfyConfigDialog(Context ctx) {
        AuraAiSettingsActivity.showNtfyDialog(this, ctx, () -> rebuildRows(ctx));
    }

    private void showCloudSandboxConfigDialog(Context ctx) {
        AuraAiSettingsActivity.showCloudSandboxDialog(this, ctx, () -> rebuildRows(ctx));
    }

    private void openBuiltInAction(Context ctx, String target) {
        if ("remote".equals(target)) {
            presentFragment(new AuraRemoteControlActivity());
        } else if ("ntfy_push".equals(target)) {
            showNtfyConfigDialog(ctx);
        } else if ("cloud_sandbox".equals(target)) {
            showCloudSandboxConfigDialog(ctx);
        } else if ("cloud_crons".equals(target)) {
            AuraAiSettingsActivity.showCloudCronsManagerDialog(this, ctx);
        } else if ("published_sites".equals(target)) {
            AuraAiSettingsActivity.showPublishedSitesManagerDialog(this, ctx);
        } else if ("ai_settings".equals(target)) {
            presentFragment(new AuraAiSettingsActivity());
        } else if ("preview".equals(target)) {
            List<File> projs = AuraAiWorkspace.listProjects(ctx);
            if (projs.isEmpty()) {
                AuraUiHelper.showInfoBulletin(this, "Ask Aura AI to build a Mini App or website first!");
            } else {
                File f = projs.get(0);
                String rel = f.isDirectory() ? ("projects/" + f.getName() + "/index.html") : ("projects/" + f.getName());
                presentFragment(new AuraPreviewActivity(rel));
            }
        } else {
            AuraAiChatFragment.openWithContext(this, "Generate a creative high-res image for me.");
        }
    }

    private void triggerRegistrySearch(final Context ctx) {
        if (registryLoading) return;
        registryLoading = true;
        registryError = "";
        final String querySnapshot = searchQuery;
        rebuildRows(ctx);
        AuraMcpClient.searchOfficialRegistryAsync(querySnapshot, (ok, error, items) -> {
            registryLoading = false;
            Activity act = activeParentActivity();
            if (act == null) return;
            if (!TextUtils.equals(querySnapshot, searchQuery)) {
                rebuildRows(act);
                return;
            }
            registryResults.clear();
            if (ok) {
                registryResults.addAll(items);
                if (items.isEmpty()) {
                    registryError = "No online connectors matched \"" + querySnapshot + "\"";
                }
            } else {
                registryError = error;
            }
            rebuildRows(act);
        });
    }

    // ---- Top-Right "+" Creation Menu & Dialogs ----
    private void showCreateMenu(final Context ctx, View anchor) {
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.msg_copy, "Import MCP JSON / CLI / URL", () -> showImportMcpDialog(ctx));
        o.add(R.drawable.aura_ic_mcp, "Add Custom MCP Server", () -> showEditMcpDialog(ctx, new AuraMcpClient.McpServer(), true));
        o.add(R.drawable.aura_ic_sync, "Test All Connectors", () -> runTestAllMcps(ctx));
        o.add(R.drawable.aura_ic_globe, "Search Official MCP Registry", () -> {
            currentTab = TAB_CONNECTORS;
            activeCategory = null;
            if (!TextUtils.isEmpty(searchQuery) && searchBox != null) {
                searchBox.setText("");
            }
            rebuildTabs(ctx);
            triggerRegistrySearch(ctx);
            if (recyclerView != null) {
                for (int i = 0; i < rows.size(); i++) {
                    if (rows.get(i).type == StoreRow.TYPE_REGISTRY_BTN) {
                        recyclerView.scrollToPosition(Math.max(0, i - 1));
                        break;
                    }
                }
            }
        });
        o.add(R.drawable.aura_ic_plugin, "Add HTTP Webhook Plugin", () -> showCustomPluginDialog(ctx, null));
        o.add(R.drawable.msg_copy, "Import Plugin from cURL", () -> showImportCurlDialog(ctx));
        o.add(R.drawable.aura_ic_skill, "Create Custom Skill (.md)", () -> showSkillEditorDialog(ctx, "", ""));
        o.add(R.drawable.aura_ic_timer, "Add /loop Automation", () -> showAddLoopDialog(ctx));
        o.setGravity(Gravity.RIGHT).show();
    }

    private void showEditMcpDialog(final Context ctx, final AuraMcpClient.McpServer s, final boolean isNew) {
        EditText nameEt = AuraUiHelper.createStyledInput(ctx, "Server Name", isNew ? "" : s.name, false);
        EditText urlEt = AuraUiHelper.createStyledInput(ctx, "Connector URL (https://...)", s.url, false);
        urlEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText tokEt = AuraUiHelper.createStyledInput(ctx, "Bearer Token / API Key (optional)", s.authToken, false);
        tokEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        EditText hdrEt = AuraUiHelper.createStyledInput(ctx, "Header name (e.g. x-api-key)", s.customHeaderName, false);
        String existingExtra = "";
        if (s.extraHeaders != null && !s.extraHeaders.isEmpty()) {
            try {
                existingExtra = new JSONObject(s.extraHeaders).toString();
            } catch (Throwable ignore) {
            }
        }
        EditText extraHdrEt = AuraUiHelper.createStyledInput(ctx, "Extra Headers JSON (optional, e.g. {\"X-Org\":\"123\"})", existingExtra, true);
        LinearLayout box = AuraUiHelper.wrapDialogField(ctx, nameEt, urlEt, tokEt, hdrEt, extraHdrEt);

        final String[] transportRef = new String[]{!TextUtils.isEmpty(s.transport) ? s.transport.toLowerCase(Locale.US) : "auto"};
        TextView trPill = new TextView(ctx);
        Runnable syncTrLabel = () -> {
            String lbl = "sse".equals(transportRef[0]) ? "Legacy SSE" : ("http".equals(transportRef[0]) ? "Streamable HTTP" : "Auto (HTTP / SSE)");
            trPill.setText("Transport: " + lbl + " (tap to switch)");
        };
        syncTrLabel.run();
        trPill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        trPill.setTypeface(AndroidUtilities.bold());
        trPill.setGravity(Gravity.CENTER);
        trPill.setTextColor(AuraUiHelper.textPrimary());
        trPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.surfaceAltBg(), AuraUiHelper.cardBorder(), 10));
        trPill.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(9), AndroidUtilities.dp(12), AndroidUtilities.dp(9));
        trPill.setOnClickListener(v -> {
            if ("auto".equals(transportRef[0])) transportRef[0] = "http";
            else if ("http".equals(transportRef[0])) transportRef[0] = "sse";
            else transportRef[0] = "auto";
            syncTrLabel.run();
        });
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        trLp.topMargin = AndroidUtilities.dp(10);
        box.addView(trPill, trLp);

        TextView oauthBtn = new TextView(ctx);
        oauthBtn.setText("Sign In with Browser");
        oauthBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        oauthBtn.setTypeface(AndroidUtilities.bold());
        oauthBtn.setGravity(Gravity.CENTER);
        oauthBtn.setTextColor(AuraUiHelper.softBlueText());
        oauthBtn.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 10));
        oauthBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(9), AndroidUtilities.dp(12), AndroidUtilities.dp(9));
        LinearLayout.LayoutParams oLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        oLp.topMargin = AndroidUtilities.dp(8);
        box.addView(oauthBtn, oLp);

        ScrollView scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(box);

        final String origUrl = s.url != null ? s.url : "";
        final String origAuthType = s.authType;
        final String origToken = s.authToken != null ? s.authToken.trim() : "";

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(isNew ? "Add Custom MCP Server" : "Edit " + s.name);
        b.setView(scroll);
        b.setPositiveButton("Save & Connect", null);
        b.setNegativeButton("Cancel", null);
        final AlertDialog dlg = b.create();
        oauthBtn.setOnClickListener(v -> {
            String u = urlEt.getText().toString().trim();
            if (!u.startsWith("https://")) {
                AuraUiHelper.showErrorBulletin(this, "Enter an https:// MCP URL first");
                return;
            }
            AuraMcpClient.McpServer oauthTarget = copyMcpServer(s);
            if (!AuraMcpClient.normalizeServerUrl(origUrl).equals(AuraMcpClient.normalizeServerUrl(u))) {
                oauthTarget.refreshToken = "";
                oauthTarget.tokenEndpoint = "";
                oauthTarget.clientId = "";
                oauthTarget.clientSecret = "";
                oauthTarget.oauthResource = "";
            }
            oauthTarget.name = TextUtils.isEmpty(nameEt.getText().toString().trim()) ? "MCP Server" : nameEt.getText().toString().trim();
            oauthTarget.url = u;
            oauthTarget.transport = transportRef[0];
            AuraUiHelper.showInfoBulletin(this, "Checking OAuth metadata...");
            AuraMcpClient.startOAuthFlowAsync(ctx, oauthTarget, new AuraMcpClient.OAuthStartCallback() {
                @Override
                public void onLaunchedBrowser() {
                    try {
                        if (dlg.isShowing()) dlg.dismiss();
                    } catch (Throwable ignore) {
                    }
                    if (activeParentActivity() != null) {
                        AuraUiHelper.showInfoBulletin(AuraAiStoreActivity.this, "Complete sign-in in browser");
                    }
                }

                @Override
                public void onNeedsManualKey(String reason) {
                    if (activeParentActivity() != null) {
                        AuraUiHelper.showErrorBulletin(AuraAiStoreActivity.this, reason);
                    }
                }
            });
        });
        showDialog(dlg);
        View mcpPos = dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (mcpPos != null) {
            mcpPos.setOnClickListener(v -> {
                String u = urlEt.getText().toString().trim();
                if (!u.startsWith("http://") && !u.startsWith("https://")) {
                    AuraUiHelper.showErrorBulletin(this, "Enter a valid http:// or https:// MCP URL");
                    return;
                }
                if (AuraMcpClient.isBlockedSelfMcpUrl(u)) {
                    AuraUiHelper.showErrorBulletin(this, "Cannot connect AuraGram MCP to its own local port 8765");
                    return;
                }
                java.util.LinkedHashMap<String, String> parsedExtra = new java.util.LinkedHashMap<>();
                String rawExtra = extraHdrEt.getText() != null ? extraHdrEt.getText().toString().trim() : "";
                if (!rawExtra.isEmpty()) {
                    try {
                        JSONObject eo = new JSONObject(rawExtra);
                        java.util.Iterator<String> keys = eo.keys();
                        while (keys.hasNext()) {
                            String k = keys.next();
                            String val = eo.isNull(k) ? "" : eo.optString(k, "").trim();
                            if (!TextUtils.isEmpty(k) && !TextUtils.isEmpty(val)) parsedExtra.put(k.trim(), val);
                        }
                    } catch (Throwable e) {
                        AuraUiHelper.showErrorBulletin(this, "Invalid Extra Headers JSON");
                        return;
                    }
                }
                dlg.dismiss();
                s.name = TextUtils.isEmpty(nameEt.getText().toString().trim()) ? "MCP Server" : nameEt.getText().toString().trim();
                s.url = u;
                s.transport = transportRef[0];
                s.extraHeaders = parsedExtra;
                String nextTok = tokEt.getText().toString().trim();
                s.authToken = nextTok;
                s.customHeaderName = hdrEt.getText().toString().trim();
                boolean urlChanged = !AuraMcpClient.normalizeServerUrl(origUrl).equals(AuraMcpClient.normalizeServerUrl(u));
                if ("oauth".equalsIgnoreCase(origAuthType)
                        && !urlChanged
                        && TextUtils.equals(nextTok, origToken)
                        && (TextUtils.isEmpty(s.customHeaderName) || "Authorization".equalsIgnoreCase(s.customHeaderName))
                        && !TextUtils.isEmpty(nextTok)) {
                    s.authType = "oauth";
                    s.customHeaderName = "";
                } else {
                    boolean looksLikeBearer = TextUtils.isEmpty(s.customHeaderName)
                            || ("Authorization".equalsIgnoreCase(s.customHeaderName)
                                && (!s.authToken.contains(" ") || s.authToken.regionMatches(true, 0, "Bearer ", 0, 7)));
                    s.authType = TextUtils.isEmpty(s.authToken)
                            ? (parsedExtra.isEmpty() ? "none" : "header")
                            : (looksLikeBearer ? "bearer" : "header");
                }
                if (urlChanged || !"oauth".equalsIgnoreCase(s.authType)) {
                    s.refreshToken = "";
                    s.tokenEndpoint = "";
                    s.clientId = "";
                    s.clientSecret = "";
                    s.oauthResource = "";
                }
                s.enabled = true;
                AuraMcpClient.upsertServer(ctx, s);
                rebuildRows(ctx);
                AuraMcpClient.discoverToolsAsync(ctx, s, (ok, summary, tools) -> {
                    Activity act = activeParentActivity();
                    if (act == null) return;
                    if (ok) {
                        AuraUiHelper.showSuccessBulletin(AuraAiStoreActivity.this, s.name + ": " + summary);
                    } else {
                        AuraUiHelper.showErrorBulletin(AuraAiStoreActivity.this, s.name + ": " + summary);
                    }
                    rebuildRows(act);
                });
            });
        }
    }

    private void showSingleMcpToolDialog(final Context ctx, final AuraMcpClient.McpServer s, final AuraMcpClient.McpTool t) {
        String hint = !TextUtils.isEmpty(t.inputSchemaSummary) ? ("JSON Args (" + t.inputSchemaSummary + ")") : "JSON Args ({} or {\"query\":\"...\"})";
        EditText argsEt = AuraUiHelper.createStyledInput(ctx, hint, "{}", true);
        AlertDialog.Builder run = new AlertDialog.Builder(ctx);
        run.setTitle("Run " + t.name);
        run.setView(AuraUiHelper.wrapDialogField(ctx, argsEt));
        run.setPositiveButton("Execute", null);
        run.setNegativeButton("Cancel", null);
        AlertDialog runDlg = run.create();
        showDialog(runDlg);
        View runPos = runDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (runPos != null) {
            runPos.setOnClickListener(v -> {
                JSONObject obj;
                try {
                    String raw = argsEt.getText() != null ? argsEt.getText().toString().trim() : "";
                    obj = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
                } catch (Throwable e) {
                    AuraUiHelper.showErrorBulletin(this, "Invalid JSON");
                    return;
                }
                runDlg.dismiss();
                AuraUiHelper.showInfoBulletin(this, "Calling " + t.name + "...");
                AuraMcpClient.callToolAsync(ctx, s.id, t.name, obj, out -> {
                    Activity act = activeParentActivity();
                    if (act == null) return;
                    AlertDialog.Builder res = new AlertDialog.Builder(act);
                    res.setTitle(t.name + " Output");
                    res.setMessage(out);
                    res.setPositiveButton("OK", null);
                    showDialog(res.create());
                });
            });
        }
    }

    private void showTestMcpToolDialog(final Context ctx, final AuraMcpClient.McpServer s) {
        if (!s.enabled) {
            AuraUiHelper.showInfoBulletin(this, "Connector is paused — enable it first");
            return;
        }
        String[] tNames = new String[s.tools.size()];
        for (int i = 0; i < s.tools.size(); i++) tNames[i] = s.tools.get(i).name;
        AlertDialog.Builder pick = new AlertDialog.Builder(ctx);
        pick.setTitle("Test Tool on " + s.name);
        pick.setItems(tNames, (d, idx) -> {
            final AuraMcpClient.McpTool tool = s.tools.get(idx);
            AndroidUtilities.runOnUIThread(() -> {
                Activity a2 = activeParentActivity();
                if (a2 != null) showSingleMcpToolDialog(a2, s, tool);
            });
        });
        showDialog(pick.create());
    }

    private void showCustomPluginDialog(final Context ctx, final AuraAiWorkspace.CustomPlugin existing) {
        EditText nameEt = AuraUiHelper.createStyledInput(ctx, "Plugin name", existing != null ? existing.name : "", false);
        EditText descEt = AuraUiHelper.createStyledInput(ctx, "Description for AI", existing != null ? existing.description : "", false);
        EditText urlEt = AuraUiHelper.createStyledInput(ctx, "URL (use {{query}} for input)", existing != null ? existing.url : "", false);
        urlEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText hdrEt = AuraUiHelper.createStyledInput(ctx, "Headers JSON (optional)", existing != null ? existing.headersJson : "", false);
        EditText bodyEt = AuraUiHelper.createStyledInput(ctx, "Body template (use {{query}})", existing != null ? existing.bodyTemplate : "", true);

        final String[] method = new String[]{existing != null && !TextUtils.isEmpty(existing.method) ? existing.method.toUpperCase(Locale.US) : "GET"};
        TextView methodPill = new TextView(ctx);
        methodPill.setText("HTTP Method: " + method[0] + " (tap to switch)");
        methodPill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        methodPill.setTypeface(AndroidUtilities.bold());
        methodPill.setTextColor(AuraUiHelper.softBlueText());
        methodPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 10));
        methodPill.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(9), AndroidUtilities.dp(12), AndroidUtilities.dp(9));
        methodPill.setOnClickListener(v -> {
            if ("GET".equals(method[0])) method[0] = "POST";
            else if ("POST".equals(method[0])) method[0] = "PUT";
            else if ("PUT".equals(method[0])) method[0] = "PATCH";
            else if ("PATCH".equals(method[0])) method[0] = "DELETE";
            else method[0] = "GET";
            methodPill.setText("HTTP Method: " + method[0] + " (tap to switch)");
        });

        LinearLayout box = AuraUiHelper.wrapDialogField(ctx, nameEt, descEt, urlEt, hdrEt, bodyEt);
        LinearLayout.LayoutParams mpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mpLp.topMargin = AndroidUtilities.dp(10);
        box.addView(methodPill, mpLp);

        ScrollView scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(box);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(existing == null ? "Add HTTP Webhook Plugin" : "Edit " + existing.name);
        b.setView(scroll);
        b.setPositiveButton(existing == null ? "Add" : "Save", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog plDlg = b.create();
        showDialog(plDlg);
        View plPos = plDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (plPos != null) {
            plPos.setOnClickListener(v -> {
                String n = nameEt.getText().toString().trim();
                String u = urlEt.getText().toString().trim();
                if (n.isEmpty()) {
                    AuraUiHelper.showErrorBulletin(this, "Enter a plugin name");
                    return;
                }
                if (!u.startsWith("http://") && !u.startsWith("https://")) {
                    AuraUiHelper.showErrorBulletin(this, "URL must start with http:// or https://");
                    return;
                }
                if (AuraMcpClient.isBlockedSelfMcpUrl(u)) {
                    AuraUiHelper.showErrorBulletin(this, "Cannot point plugin URL to AuraGram's own local MCP port (8765)");
                    return;
                }
                String rawHdr = hdrEt.getText().toString().trim();
                if (!rawHdr.isEmpty()) {
                    try {
                        new JSONObject(rawHdr);
                    } catch (Throwable ignore) {
                        AuraUiHelper.showErrorBulletin(this, "Invalid Headers JSON");
                        return;
                    }
                }
                plDlg.dismiss();
                AuraAiWorkspace.CustomPlugin target = new AuraAiWorkspace.CustomPlugin();
                target.id = existing != null && !TextUtils.isEmpty(existing.id) ? existing.id : UUID.randomUUID().toString();
                target.enabled = existing == null || existing.enabled;
                target.name = n;
                target.description = descEt.getText().toString().trim();
                target.url = u;
                target.headersJson = rawHdr;
                target.bodyTemplate = bodyEt.getText().toString().trim();
                target.method = method[0];
                AuraAiWorkspace.upsertCustomPlugin(ctx, target);
                rebuildRows(ctx);
            });
        }
    }

    private void showImportCurlDialog(final Context ctx) {
        EditText curlEt = AuraUiHelper.createStyledInput(ctx, "Paste cURL command (curl ...)", "", true);
        curlEt.setMinLines(4);
        curlEt.setMaxLines(6);
        ScrollView cSv = new ScrollView(ctx);
        cSv.addView(AuraUiHelper.wrapDialogField(ctx, curlEt));
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Import Plugin from cURL");
        b.setView(cSv);
        b.setPositiveButton("Parse & Review", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog cDlg = b.create();
        showDialog(cDlg);
        View cPos = cDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (cPos != null) {
            cPos.setOnClickListener(v -> {
                String rawCurl = curlEt.getText() != null ? curlEt.getText().toString() : "";
                AuraAiWorkspace.CustomPlugin parsed = AuraAiWorkspace.parseCurlToPlugin(rawCurl);
                if (parsed == null || TextUtils.isEmpty(parsed.url)) {
                    AuraUiHelper.showErrorBulletin(this, "Could not find an https:// URL in cURL");
                    return;
                }
                cDlg.dismiss();
                AndroidUtilities.runOnUIThread(() -> {
                    Activity a2 = activeParentActivity();
                    if (a2 != null) showCustomPluginDialog(a2, parsed);
                });
            });
        }
    }

    private void showSkillEditorDialog(final Context ctx, final String existingName, final String existingBody) {
        EditText nameEt = AuraUiHelper.createStyledInput(ctx, "Skill file (e.g. tone_helper.md)", existingName, false);
        EditText bodyEt = AuraUiHelper.createStyledInput(ctx, "Markdown instructions for Aura AI...", existingBody, true);
        bodyEt.setMinLines(4);
        bodyEt.setMaxLines(6);
        ScrollView skSv = new ScrollView(ctx);
        skSv.addView(AuraUiHelper.wrapDialogField(ctx, nameEt, bodyEt));
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(TextUtils.isEmpty(existingName) ? "New AI Skill (.md)" : "Edit " + existingName);
        b.setView(skSv);
        b.setPositiveButton("Save", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog skDlg = b.create();
        showDialog(skDlg);
        View skPos = skDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (skPos != null) {
            skPos.setOnClickListener(v -> {
                String n = nameEt.getText().toString().trim().replaceAll("[^a-zA-Z0-9._-]", "_").replaceAll("^\\.+", "");
                if (n.isEmpty()) {
                    AuraUiHelper.showErrorBulletin(this, "Enter a skill filename");
                    return;
                }
                skDlg.dismiss();
                if (!n.endsWith(".md")) n += ".md";
                AuraAiWorkspace.writeFileInternal(ctx, "skills/" + n, bodyEt.getText().toString(), false);
                if (!TextUtils.isEmpty(existingName) && !existingName.equals(n)) {
                    AuraAiWorkspace.deleteFile(ctx, "skills/" + existingName);
                }
                AuraAiWorkspace.setSkillEnabled(ctx, n, true);
                rebuildRows(ctx);
                AuraUiHelper.showSuccessBulletin(this, "Saved skill " + n);
            });
        }
    }

    private void showAddLoopDialog(final Context ctx) {
        EditText promptEt = AuraUiHelper.createStyledInput(ctx, "Prompt (e.g. Summarize unread)", "", false);
        EditText minEt = AuraUiHelper.createStyledInput(ctx, "Interval in minutes (e.g. 60)", "60", false);
        minEt.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Add /loop Automation");
        b.setView(AuraUiHelper.wrapDialogField(ctx, promptEt, minEt));
        b.setPositiveButton("Save", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog lpDlg = b.create();
        showDialog(lpDlg);
        View lpPos = lpDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (lpPos != null) {
            lpPos.setOnClickListener(v -> {
                String pr = promptEt.getText().toString().trim();
                if (pr.isEmpty()) {
                    AuraUiHelper.showErrorBulletin(this, "Enter an automation prompt");
                    return;
                }
                lpDlg.dismiss();
                int mins = 60;
                try { mins = Math.max(5, Integer.parseInt(minEt.getText().toString().trim())); } catch (Throwable ignore) {}
                AuraAiWorkspace.addLoop(ctx, pr, mins, AuraAiWorkspace.getActiveWorkspace(ctx), true);
                rebuildRows(ctx);
                AuraUiHelper.showSuccessBulletin(this, "Scheduled /loop every " + mins + " min");
            });
        }
    }
}
