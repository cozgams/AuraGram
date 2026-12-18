package org.auragram;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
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
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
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
    private static final ExecutorService IO_EXEC = Executors.newSingleThreadExecutor();

    private int currentTab;
    private String activeCategory = null;
    private String searchQuery = "";

    private LinearLayout tabsBar;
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
        c.customHeaderName = s.customHeaderName;
        c.refreshToken = s.refreshToken;
        c.tokenEndpoint = s.tokenEndpoint;
        c.clientId = s.clientId;
        c.clientSecret = s.clientSecret;
        c.description = s.description;
        c.category = s.category;
        c.accentColor = s.accentColor;
        c.enabled = s.enabled;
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

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(false);
        actionBar.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        actionBar.setTitleColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        actionBar.setSubtitleColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        actionBar.setItemsColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText), false);

        ActionBarMenu menu = actionBar.createMenu();
        final View addAnchor = menu.addItem(MENU_ADD, R.drawable.msg_add);

        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    if (activeCategory != null) {
                        activeCategory = null;
                        rebuildTabs(context);
                        rebuildRows(context);
                    } else {
                        finishFragment();
                    }
                } else if (id == MENU_ADD) {
                    showCreateMenu(context, addAnchor);
                }
            }
        });

        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(AuraUiHelper.pageBg());

        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);

        // Top Pill Tabs (Discover | Connectors | Plugins | Skills)
        tabsBar = new LinearLayout(context);
        tabsBar.setOrientation(LinearLayout.HORIZONTAL);
        tabsBar.setGravity(Gravity.CENTER_VERTICAL);
        tabsBar.setBackgroundColor(AuraUiHelper.cardBg());
        tabsBar.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(8), AndroidUtilities.dp(14), AndroidUtilities.dp(10));
        content.addView(tabsBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        View topDiv = new View(context);
        topDiv.setBackgroundColor(AuraUiHelper.dividerCol());
        content.addView(topDiv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1));

        final int navH = AndroidUtilities.navigationBarHeight;
        recyclerView = new RecyclerView(context);
        recyclerView.setLayoutManager(new LinearLayoutManager(context));
        recyclerView.setClipToPadding(false);
        recyclerView.setPadding(0, AndroidUtilities.dp(6), 0, AndroidUtilities.dp(92) + navH);
        adapter = new StoreAdapter();
        recyclerView.setAdapter(adapter);
        content.addView(recyclerView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(content, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        // Floating Bottom Search Pill (matching screenshots)
        final LinearLayout searchPill = new LinearLayout(context);
        searchPill.setOrientation(LinearLayout.HORIZONTAL);
        searchPill.setGravity(Gravity.CENTER_VERTICAL);
        searchPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), AuraUiHelper.cardBorder(), 26));
        searchPill.setElevation(AndroidUtilities.dp(6));
        searchPill.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(4), AndroidUtilities.dp(10), AndroidUtilities.dp(4));

        ImageView sIv = new ImageView(context);
        sIv.setImageResource(R.drawable.msg_search);
        sIv.setColorFilter(AuraUiHelper.textSecondary());
        searchPill.addView(sIv, LayoutHelper.createLinear(19, 19, Gravity.CENTER_VERTICAL));

        searchBox = new EditText(context);
        searchBox.setHint("Search plugins, MCPs & skills...");
        searchBox.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        searchBox.setTextColor(AuraUiHelper.textPrimary());
        searchBox.setHintTextColor(AuraUiHelper.textSecondary());
        searchBox.setBackground(null);
        searchBox.setSingleLine(true);
        searchBox.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(9), AndroidUtilities.dp(6), AndroidUtilities.dp(9));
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
                rebuildRows(context);
            }
        });
        searchPill.addView(searchBox, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        clearSearchBtn = new TextView(context);
        clearSearchBtn.setText("\u2715");
        clearSearchBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        clearSearchBtn.setTextColor(AuraUiHelper.textSecondary());
        clearSearchBtn.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(4), AndroidUtilities.dp(8), AndroidUtilities.dp(4));
        clearSearchBtn.setVisibility(View.GONE);
        clearSearchBtn.setOnClickListener(v -> {
            if (searchBox != null) searchBox.setText("");
        });
        searchPill.addView(clearSearchBtn);

        FrameLayout.LayoutParams searchLp = LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT,
                Gravity.BOTTOM, 16, 0, 16, 14);
        searchLp.bottomMargin += navH;
        root.addView(searchPill, searchLp);

        fragmentView = root;
        rebuildTabs(context);
        rebuildRows(context);
        return fragmentView;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (getParentActivity() != null) {
            rebuildRows(getParentActivity());
        }
    }

    @Override
    public boolean onBackPressed(boolean invoked) {
        if (activeCategory != null) {
            if (invoked) {
                activeCategory = null;
                if (getParentActivity() != null) {
                    rebuildTabs(getParentActivity());
                    rebuildRows(getParentActivity());
                }
            }
            return false;
        }
        return super.onBackPressed(invoked);
    }

    private void rebuildTabs(Context ctx) {
        if (tabsBar == null) return;
        tabsBar.removeAllViews();
        if (activeCategory != null) {
            tabsBar.setVisibility(View.GONE);
            return;
        }
        tabsBar.setVisibility(View.VISIBLE);
        HorizontalScrollView scroll = new HorizontalScrollView(ctx);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < TAB_LABELS.length; i++) {
            final int idx = i;
            boolean sel = currentTab == idx;
            TextView pill = new TextView(ctx);
            pill.setText(TAB_LABELS[idx]);
            pill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
            pill.setTypeface(sel ? AndroidUtilities.bold() : Typeface.DEFAULT);
            pill.setTextColor(sel ? AuraUiHelper.textPrimary() : AuraUiHelper.textSecondary());
            pill.setBackground(AuraUiHelper.makeRoundedDrawable(
                    sel ? AuraUiHelper.surfaceAltBg() : Color.TRANSPARENT,
                    sel ? AuraUiHelper.cardBorder() : 0, 18));
            pill.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(6), AndroidUtilities.dp(14), AndroidUtilities.dp(6));
            pill.setOnClickListener(v -> {
                currentTab = idx;
                rebuildTabs(ctx);
                rebuildRows(ctx);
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
                String norm = s.url.trim().toLowerCase(Locale.US);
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
                catalogUrls.add(ci.endpointOrFile.trim().toLowerCase(Locale.US));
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
                if (!catalogUrls.contains(s.url != null ? s.url.trim().toLowerCase(Locale.US) : "")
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
            List<AuraMcpClient.McpServer> extraMcps = new ArrayList<>();
            for (AuraMcpClient.McpServer s : installedMcps) {
                String u = s.url != null ? s.url.trim().toLowerCase(Locale.US) : "";
                if (!catalogUrls.contains(u)) extraMcps.add(s);
            }
            if (!extraMcps.isEmpty()) {
                addHeaderRow("Your Custom & Registry Connectors (" + extraMcps.size() + ")", null);
                for (AuraMcpClient.McpServer s : extraMcps) addCustomMcpRow(s);
            }
            addHeaderRow("Free & Built-In MCP Connectors", null);
            for (AuraStoreCatalog.CatalogItem ci : catalog) {
                if (ci.kind == AuraStoreCatalog.KIND_MCP && "none".equals(ci.authMode)) addCatalogRow(ci);
            }
            addHeaderRow("Popular App Connectors (OAuth / Key)", null);
            for (AuraStoreCatalog.CatalogItem ci : catalog) {
                if (ci.kind == AuraStoreCatalog.KIND_MCP && !"none".equals(ci.authMode)) addCatalogRow(ci);
            }
            appendRegistrySection();
        } else if (currentTab == TAB_PLUGINS) {
            addHeaderRow("Built-In Free Plugins (Zero Key)", null);
            for (AuraStoreCatalog.CatalogItem ci : catalog) {
                if (ci.kind == AuraStoreCatalog.KIND_PLUGIN) addCatalogRow(ci);
            }
            addHeaderRow("Custom HTTP & Webhook Plugins (" + customPlugins.size() + ")", null);
            if (customPlugins.isEmpty()) {
                addInfoRow("Tap + in the top right to add any HTTP API or paste a cURL command as a custom plugin.");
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
                addInfoRow("Tap + in the top right to schedule recurring AI prompts with /loop.");
            } else {
                for (AuraAiWorkspace.LoopTask lt : loops) addLoopRow(lt);
            }
        }

        if (adapter != null) adapter.notifyDataSetChanged();
    }

    private AuraMcpClient.McpServer findInstalledMcpByUrl(String url) {
        if (TextUtils.isEmpty(url)) return null;
        return mcpByUrl.get(url.trim().toLowerCase(Locale.US));
    }

    private void appendRegistrySection() {
        addHeaderRow("Official MCP Registry (Remote HTTP)", null);
        StoreRow btnRow = new StoreRow();
        btnRow.type = StoreRow.TYPE_REGISTRY_BTN;
        btnRow.title = registryLoading ? "Searching registry.modelcontextprotocol.io..."
                : (TextUtils.isEmpty(searchQuery) ? "Live MCP Registry" : ("Registry: \"" + searchQuery + "\""));
        btnRow.subtitle = TextUtils.isEmpty(registryError)
                ? "Finds phone-ready Streamable-HTTP MCP servers (filters out desktop stdio)"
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
            return new ItemHolder(ctx);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            StoreRow row = rows.get(position);
            if (holder instanceof HeaderHolder) {
                ((HeaderHolder) holder).bind(row);
            } else if (holder instanceof InfoHolder) {
                ((InfoHolder) holder).bind(row.title);
            } else if (holder instanceof ItemHolder) {
                ((ItemHolder) holder).bind(row);
            }
        }
    }

    private class HeaderHolder extends RecyclerView.ViewHolder {
        final TextView titleTv;

        HeaderHolder(Context ctx) {
            super(new FrameLayout(ctx));
            FrameLayout wrap = (FrameLayout) itemView;
            wrap.setLayoutParams(new RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT));
            wrap.setPadding(AndroidUtilities.dp(18), AndroidUtilities.dp(14), AndroidUtilities.dp(16), AndroidUtilities.dp(6));
            titleTv = new TextView(ctx);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f);
            titleTv.setTypeface(AndroidUtilities.bold());
            titleTv.setTextColor(AuraUiHelper.textSecondary());
            wrap.addView(titleTv);
        }

        void bind(final StoreRow row) {
            if (!TextUtils.isEmpty(row.categoryKey)) {
                titleTv.setText(row.title + "  \u203A");
                itemView.setOnClickListener(v -> {
                    activeCategory = row.categoryKey;
                    Context hCtx = itemView.getContext();
                    rebuildTabs(hCtx);
                    rebuildRows(hCtx);
                });
            } else {
                titleTv.setText(row.title);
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
            tagPill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10.5f);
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
            descTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            descTv.setSingleLine(true);
            descTv.setEllipsize(TextUtils.TruncateAt.END);
            descTv.setPadding(0, AndroidUtilities.dp(2), 0, 0);
            mid.addView(descTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            mLp.leftMargin = AndroidUtilities.dp(14);
            mLp.rightMargin = AndroidUtilities.dp(8);
            cardRow.addView(mid, mLp);

            actionBtn = new TextView(ctx);
            actionBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
            actionBtn.setTypeface(AndroidUtilities.bold());
            actionBtn.setGravity(Gravity.CENTER);
            cardRow.addView(actionBtn, LayoutHelper.createLinear(36, 36, Gravity.CENTER_VERTICAL));

            outer.addView(cardRow, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }

        void bind(final StoreRow row) {
            final Context ctx = cardRow.getContext();
            cardRow.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), AuraUiHelper.cardBorder(), 14));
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
                actionBtn.setText("\u203A");
                actionBtn.setTextColor(AuraUiHelper.accentBlue());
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
                tagPill.setText(installed ? (existing.tools.size() + " tools") : "v" + ri.version);
                tagPill.setTextColor(installed ? AuraUiHelper.softGreenText() : AuraUiHelper.softBlueText());
                tagPill.setBackground(AuraUiHelper.makeRoundedDrawable(installed ? AuraUiHelper.softGreenBg() : AuraUiHelper.softBlueBg(), 0, 8));
                actionBtn.setText(installed ? "\u2022\u2022\u2022" : "+");
                actionBtn.setTextColor(installed ? AuraUiHelper.textSecondary() : AuraUiHelper.textPrimary());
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
                actionBtn.setText(installed ? "\u2022\u2022\u2022" : "+");
                actionBtn.setTextColor(installed ? AuraUiHelper.textSecondary() : AuraUiHelper.textPrimary());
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
                actionBtn.setText(on ? "\u2022\u2022\u2022" : "+");
                actionBtn.setTextColor(on ? AuraUiHelper.textSecondary() : AuraUiHelper.textPrimary());
                View.OnClickListener click = v -> {
                    if (on) {
                        showBuiltInPluginOptions(ctx, actionBtn, ci);
                    } else {
                        AuraBuiltInPlugins.setEnabled(ctx, ci.endpointOrFile, true);
                        Toast.makeText(ctx, ci.title + " activated for Aura AI", Toast.LENGTH_SHORT).show();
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
                actionBtn.setText(exists ? "\u2022\u2022\u2022" : "+");
                actionBtn.setTextColor(exists ? AuraUiHelper.textSecondary() : AuraUiHelper.textPrimary());
                View.OnClickListener click = v -> {
                    if (exists) {
                        showSkillOptions(ctx, actionBtn, skillFile);
                    } else {
                        AuraAiWorkspace.writeFileInternal(ctx, "skills/" + ci.endpointOrFile, ci.skillContent, false);
                        AuraAiWorkspace.setSkillEnabled(ctx, ci.endpointOrFile, true);
                        Toast.makeText(ctx, "Installed skill: " + ci.title, Toast.LENGTH_SHORT).show();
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
                actionBtn.setText("\u203A");
                actionBtn.setTextColor(AuraUiHelper.accentBlue());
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
            actionBtn.setText("\u2022\u2022\u2022");
            actionBtn.setTextColor(AuraUiHelper.textSecondary());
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
            actionBtn.setText("\u2022\u2022\u2022");
            actionBtn.setTextColor(AuraUiHelper.textSecondary());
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
            actionBtn.setText("\u2022\u2022\u2022");
            actionBtn.setTextColor(AuraUiHelper.textSecondary());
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
            actionBtn.setText("\u2022\u2022\u2022");
            actionBtn.setTextColor(AuraUiHelper.textSecondary());
            View.OnClickListener click = v -> showLoopOptions(ctx, actionBtn, lt);
            cardRow.setOnClickListener(click);
            actionBtn.setOnClickListener(click);
        }

        private void setIconBadge(int iconRes, int accentColor) {
            int tintBg = (accentColor & 0x00FFFFFF) | (AuraUiHelper.isDarkSurface() ? 0x33000000 : 0x1A000000);
            iconBox.setBackground(AuraUiHelper.makeRoundedDrawable(tintBg, AuraUiHelper.cardBorder(), 12));
            iconIv.setImageResource(iconRes);
            iconIv.setColorFilter(AuraUiHelper.isDarkSurface() ? Color.WHITE : accentColor);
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
            Toast.makeText(ctx, "Connecting " + ci.title + "...", Toast.LENGTH_SHORT).show();
            AuraMcpClient.discoverToolsAsync(ctx, s, (ok, summary, tools) -> {
                Activity act = activeParentActivity();
                if (act == null) return;
                Toast.makeText(act, ci.title + ": " + summary, Toast.LENGTH_LONG).show();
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
        s.accentColor = 0xFF6366F1;
        s.enabled = true;
        AuraMcpClient.upsertServer(ctx, s);
        rebuildRows(ctx);
        Toast.makeText(ctx, "Testing " + ri.title + "...", Toast.LENGTH_SHORT).show();
        AuraMcpClient.discoverToolsAsync(ctx, s, (ok, summary, tools) -> {
            Activity act = activeParentActivity();
            if (act == null) return;
            if (!ok && (summary.contains("401") || summary.contains("403"))) {
                Toast.makeText(act, ri.title + " needs authentication — add API key", Toast.LENGTH_LONG).show();
                showEditMcpDialog(act, s, false);
            } else {
                Toast.makeText(act, ri.title + ": " + summary, Toast.LENGTH_LONG).show();
            }
            rebuildRows(act);
        });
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
            oauthBtn.setText("Sign In with Browser (OAuth 2.1 + PKCE)");
            oauthBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
            oauthBtn.setTypeface(AndroidUtilities.bold());
            oauthBtn.setGravity(Gravity.CENTER);
            oauthBtn.setTextColor(Color.WHITE);
            oauthBtn.setBackground(AuraUiHelper.makeRoundedDrawable(0xFF1E88E5, 0, 11));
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
        b.setPositiveButton("Connect & Test", (d, w) -> {
            String tok = tokEt.getText().toString().trim();
            if (tok.isEmpty()) {
                Toast.makeText(ctx, "oauth".equals(ci.authMode) ? "Paste a key or use Browser OAuth first" : "Paste an API key / token first", Toast.LENGTH_SHORT).show();
                return;
            }
            s.authType = TextUtils.isEmpty(ci.headerName) || "Authorization".equalsIgnoreCase(ci.headerName) ? "bearer" : "header";
            s.authToken = tok;
            s.enabled = true;
            AuraMcpClient.upsertServer(ctx, s);
            rebuildRows(ctx);
            AuraMcpClient.discoverToolsAsync(ctx, s, (ok, summary, tools) -> {
                Activity act = activeParentActivity();
                if (act == null) return;
                Toast.makeText(act, ci.title + ": " + summary, Toast.LENGTH_LONG).show();
                rebuildRows(act);
            });
        });
        b.setNegativeButton("Cancel", null);
        final AlertDialog dlg = b.create();
        if (oauthBtn != null) {
            oauthBtn.setOnClickListener(v -> {
                Toast.makeText(ctx, "Checking OAuth metadata...", Toast.LENGTH_SHORT).show();
                AuraMcpClient.startOAuthFlowAsync(ctx, s, new AuraMcpClient.OAuthStartCallback() {
                    @Override
                    public void onLaunchedBrowser() {
                        try {
                            if (dlg.isShowing()) dlg.dismiss();
                        } catch (Throwable ignore) {
                        }
                        Activity act = activeParentActivity();
                        if (act != null) {
                            Toast.makeText(act, "Finish sign-in in browser to connect " + ci.title, Toast.LENGTH_LONG).show();
                        }
                    }

                    @Override
                    public void onNeedsManualKey(String reason) {
                        Activity act = activeParentActivity();
                        if (act != null) {
                            Toast.makeText(act, reason, Toast.LENGTH_LONG).show();
                        }
                    }
                });
            });
        }
        showDialog(dlg);
    }

    private void showMcpOptions(View anchor, final AuraMcpClient.McpServer s) {
        final Context ctx = activeParentActivity();
        if (ctx == null) return;
        String authLabel = TextUtils.isEmpty(s.authType) ? "none" : s.authType.toUpperCase(Locale.US);
        String headerMsg = "Endpoint: " + s.url + "\n"
                + "Auth: " + authLabel + " · State: " + (s.enabled ? "Enabled" : "Paused") + "\n"
                + "Status: " + (TextUtils.isEmpty(s.lastStatus) ? "Not tested" : s.lastStatus) + "\n"
                + "Capabilities: " + s.tools.size() + " Tools · "
                + s.resources.size() + " Resources · "
                + s.prompts.size() + " Prompts";

        final java.util.List<String> labels = new ArrayList<>();
        final java.util.List<Runnable> actions = new ArrayList<>();
        labels.add("Test & Refresh (Tools / Resources / Prompts)");
        actions.add(() -> {
            if (!s.enabled) {
                Toast.makeText(ctx, "Connector is paused — enable it first", Toast.LENGTH_SHORT).show();
                return;
            }
            Toast.makeText(ctx, "Testing " + s.name + "...", Toast.LENGTH_SHORT).show();
            AuraMcpClient.discoverToolsAsync(ctx, s, (ok, summary, tools) -> {
                Activity act = activeParentActivity();
                if (act == null) return;
                Toast.makeText(act, s.name + ": " + summary, Toast.LENGTH_LONG).show();
                rebuildRows(act);
            });
        });
        labels.add("Browse Tools (" + s.tools.size() + ")");
        actions.add(() -> {
            StringBuilder sb = new StringBuilder();
            for (AuraMcpClient.McpTool t : s.tools) {
                sb.append("• ").append(t.name);
                if (!TextUtils.isEmpty(t.inputSchemaSummary)) sb.append("(").append(t.inputSchemaSummary).append(")");
                if (!TextUtils.isEmpty(t.description)) sb.append("\n  ").append(t.description);
                sb.append("\n\n");
            }
            AlertDialog.Builder b = new AlertDialog.Builder(ctx);
            b.setTitle(s.name + " Tools");
            b.setMessage(sb.length() > 0 ? sb.toString().trim() : "No tools discovered yet. Tap 'Test & Refresh'.");
            b.setPositiveButton("OK", null);
            showDialog(b.create());
        });
        if (!s.tools.isEmpty()) {
            labels.add("Test Tool Live");
            actions.add(() -> {
                if (!s.enabled) {
                    Toast.makeText(ctx, "Connector is paused — enable it first", Toast.LENGTH_SHORT).show();
                    return;
                }
                showTestMcpToolDialog(ctx, s);
            });
        }
        labels.add("Browse Resources (" + s.resources.size() + ")");
        actions.add(() -> showMcpResourcesDialog(ctx, s));
        labels.add("Browse Prompts (" + s.prompts.size() + ")");
        actions.add(() -> showMcpPromptsDialog(ctx, s));
        labels.add("Edit URL & Credentials");
        actions.add(() -> showEditMcpDialog(ctx, s, false));
        labels.add(s.enabled ? "Pause Connector" : "Enable Connector");
        actions.add(() -> {
            s.enabled = !s.enabled;
            AuraMcpClient.upsertServer(ctx, s);
            rebuildRows(ctx);
        });
        labels.add("Uninstall Connector");
        actions.add(() -> {
            AlertDialog.Builder cb = new AlertDialog.Builder(ctx);
            cb.setTitle("Uninstall Connector?");
            cb.setMessage("Remove \"" + s.name + "\" and its credentials from Aura Store?");
            cb.setPositiveButton("Uninstall", (d2, w2) -> {
                AuraMcpClient.deleteServer(ctx, s.id);
                rebuildRows(ctx);
            });
            cb.setNegativeButton("Cancel", null);
            showDialog(cb.create());
        });

        AlertDialog.Builder dlg = new AlertDialog.Builder(ctx);
        dlg.setTitle(s.name);
        dlg.setMessage(headerMsg);
        dlg.setItems(labels.toArray(new CharSequence[0]), (d, which) -> actions.get(which).run());
        dlg.setNegativeButton("Close", null);
        showDialog(dlg.create());
    }

    private void showMcpResourcesDialog(final Context ctx, final AuraMcpClient.McpServer s) {
        if (s.resources.isEmpty()) {
            if (!s.enabled) {
                Toast.makeText(ctx, "Connector is paused — enable it first", Toast.LENGTH_SHORT).show();
                return;
            }
            Toast.makeText(ctx, "Checking resources on " + s.name + "...", Toast.LENGTH_SHORT).show();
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
                Toast.makeText(ctx, "Connector is paused — enable it first", Toast.LENGTH_SHORT).show();
                return;
            }
            final AuraMcpClient.McpResource res = s.resources.get(idx);
            final String title = !TextUtils.isEmpty(res.name) ? res.name : res.uri;
            Toast.makeText(ctx, "Reading " + res.uri + "...", Toast.LENGTH_SHORT).show();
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
                Toast.makeText(ctx, "Connector is paused — enable it first", Toast.LENGTH_SHORT).show();
                return;
            }
            Toast.makeText(ctx, "Checking prompts on " + s.name + "...", Toast.LENGTH_SHORT).show();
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
                Toast.makeText(ctx, "Connector is paused — enable it first", Toast.LENGTH_SHORT).show();
                return;
            }
            final AuraMcpClient.McpPrompt pr = s.prompts.get(idx);
            EditText argsEt = AuraUiHelper.createStyledInput(ctx,
                    !TextUtils.isEmpty(pr.argsSummary) ? ("Args (" + pr.argsSummary + ")") : "JSON Args ({})", "{}", true);
            AlertDialog.Builder pb = new AlertDialog.Builder(ctx);
            pb.setTitle("Expand Prompt: " + pr.name);
            pb.setView(AuraUiHelper.wrapDialogField(ctx, argsEt));
            pb.setPositiveButton("Run", (d2, w2) -> {
                JSONObject obj;
                try {
                    String raw = argsEt.getText().toString().trim();
                    obj = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
                } catch (Throwable e) {
                    Toast.makeText(ctx, "Invalid JSON", Toast.LENGTH_SHORT).show();
                    return;
                }
                Toast.makeText(ctx, "Expanding " + pr.name + "...", Toast.LENGTH_SHORT).show();
                final Context app = ctx.getApplicationContext();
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
            pb.setNegativeButton("Cancel", null);
            showDialog(pb.create());
        });
        b.setNegativeButton("Close", null);
        showDialog(b.create());
    }

    private void showBuiltInPluginOptions(final Context ctx, View anchor, final AuraStoreCatalog.CatalogItem ci) {
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.aura_ic_sync, "Test Live", () -> {
            Toast.makeText(ctx, "Testing " + ci.title + "...", Toast.LENGTH_SHORT).show();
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
        });
        o.setGravity(Gravity.RIGHT).show();
    }

    private void showPluginKeyDialog(Context ctx, String title, String hint, String currentVal, java.util.function.Consumer<String> onSave) {
        EditText et = AuraUiHelper.createStyledInput(ctx, hint, currentVal, false);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(title);
        b.setView(AuraUiHelper.wrapDialogField(ctx, et));
        b.setPositiveButton("Save", (d, w) -> {
            String val = et.getText() != null ? et.getText().toString().trim() : "";
            onSave.accept(val);
            Toast.makeText(ctx, val.isEmpty() ? (title + " cleared") : (title + " saved"), Toast.LENGTH_SHORT).show();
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
            List<AuraAiWorkspace.CustomPlugin> all = AuraAiWorkspace.loadCustomPlugins(ctx);
            for (AuraAiWorkspace.CustomPlugin p : all) {
                if (cp.id.equals(p.id)) p.enabled = !p.enabled;
            }
            AuraAiWorkspace.saveCustomPlugins(ctx, all);
            rebuildRows(ctx);
        });
        o.add(R.drawable.msg_edit, "Edit Plugin", () -> showCustomPluginDialog(ctx, cp));
        o.add(R.drawable.msg_delete, "Delete", true, () -> {
            List<AuraAiWorkspace.CustomPlugin> all = AuraAiWorkspace.loadCustomPlugins(ctx);
            for (int i = all.size() - 1; i >= 0; i--) {
                if (cp.id.equals(all.get(i).id)) all.remove(i);
            }
            AuraAiWorkspace.saveCustomPlugins(ctx, all);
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
                Toast.makeText(ctx, "Ask Aura AI to build a Mini App or website first!", Toast.LENGTH_LONG).show();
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
                return;
            }
            registryResults.clear();
            if (ok) {
                registryResults.addAll(items);
                if (items.isEmpty()) {
                    registryError = "No remote HTTP servers matched \"" + querySnapshot + "\"";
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
        o.add(R.drawable.aura_ic_mcp, "Add Custom MCP Server", () -> showEditMcpDialog(ctx, new AuraMcpClient.McpServer(), true));
        o.add(R.drawable.aura_ic_sync, "Test All Connectors", () -> {
            if (testingAllMcps) {
                Toast.makeText(ctx, "Connector check already running...", Toast.LENGTH_SHORT).show();
                return;
            }
            testingAllMcps = true;
            Toast.makeText(ctx, "Testing enabled MCP connectors...", Toast.LENGTH_SHORT).show();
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
        });
        o.add(R.drawable.aura_ic_globe, "Search Official MCP Registry", () -> {
            currentTab = TAB_CONNECTORS;
            activeCategory = null;
            rebuildTabs(ctx);
            triggerRegistrySearch(ctx);
        });
        o.add(R.drawable.aura_ic_plugin, "Add HTTP Webhook Plugin", () -> showCustomPluginDialog(ctx, null));
        o.add(R.drawable.msg_copy, "Import Plugin from cURL", () -> showImportCurlDialog(ctx));
        o.add(R.drawable.aura_ic_skill, "Create Custom Skill (.md)", () -> showSkillEditorDialog(ctx, "", ""));
        o.add(R.drawable.aura_ic_timer, "Add /loop Automation", () -> showAddLoopDialog(ctx));
        o.setGravity(Gravity.RIGHT).show();
    }

    private void showEditMcpDialog(final Context ctx, final AuraMcpClient.McpServer s, final boolean isNew) {
        EditText nameEt = AuraUiHelper.createStyledInput(ctx, "Server Name", isNew ? "" : s.name, false);
        EditText urlEt = AuraUiHelper.createStyledInput(ctx, "Streamable-HTTP URL (https://...)", s.url, false);
        urlEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText tokEt = AuraUiHelper.createStyledInput(ctx, "Bearer Token / API Key (optional)", s.authToken, false);
        tokEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        EditText hdrEt = AuraUiHelper.createStyledInput(ctx, "Custom Header Name (optional, e.g. x-api-key)", s.customHeaderName, false);
        LinearLayout box = AuraUiHelper.wrapDialogField(ctx, nameEt, urlEt, tokEt, hdrEt);

        TextView oauthBtn = new TextView(ctx);
        oauthBtn.setText("Sign In with Browser (OAuth 2.1)");
        oauthBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        oauthBtn.setTypeface(AndroidUtilities.bold());
        oauthBtn.setGravity(Gravity.CENTER);
        oauthBtn.setTextColor(AuraUiHelper.softBlueText());
        oauthBtn.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 10));
        oauthBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(9), AndroidUtilities.dp(12), AndroidUtilities.dp(9));
        LinearLayout.LayoutParams oLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        oLp.topMargin = AndroidUtilities.dp(10);
        box.addView(oauthBtn, oLp);

        ScrollView scroll = new ScrollView(ctx);
        scroll.addView(box);

        final String origAuthType = s.authType;
        final String origToken = s.authToken != null ? s.authToken.trim() : "";

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(isNew ? "Add Custom MCP Server" : "Edit " + s.name);
        b.setView(scroll);
        b.setPositiveButton("Save & Connect", (d, w) -> {
            String u = urlEt.getText().toString().trim();
            if (!u.startsWith("http://") && !u.startsWith("https://")) {
                Toast.makeText(ctx, "Enter a valid http:// or https:// MCP URL", Toast.LENGTH_SHORT).show();
                return;
            }
            s.name = TextUtils.isEmpty(nameEt.getText().toString().trim()) ? "MCP Server" : nameEt.getText().toString().trim();
            s.url = u;
            String nextTok = tokEt.getText().toString().trim();
            s.authToken = nextTok;
            s.customHeaderName = hdrEt.getText().toString().trim();
            if ("oauth".equalsIgnoreCase(origAuthType)
                    && TextUtils.equals(nextTok, origToken)
                    && TextUtils.isEmpty(s.customHeaderName)
                    && !TextUtils.isEmpty(nextTok)) {
                s.authType = "oauth";
            } else {
                s.authType = TextUtils.isEmpty(s.authToken) ? "none" : (TextUtils.isEmpty(s.customHeaderName) ? "bearer" : "header");
            }
            s.enabled = true;
            AuraMcpClient.upsertServer(ctx, s);
            rebuildRows(ctx);
            AuraMcpClient.discoverToolsAsync(ctx, s, (ok, summary, tools) -> {
                Activity act = activeParentActivity();
                if (act == null) return;
                Toast.makeText(act, s.name + ": " + summary, Toast.LENGTH_LONG).show();
                rebuildRows(act);
            });
        });
        b.setNegativeButton("Cancel", null);
        final AlertDialog dlg = b.create();
        oauthBtn.setOnClickListener(v -> {
            String u = urlEt.getText().toString().trim();
            if (!u.startsWith("http://") && !u.startsWith("https://")) {
                Toast.makeText(ctx, "Enter an https:// MCP URL first", Toast.LENGTH_SHORT).show();
                return;
            }
            AuraMcpClient.McpServer oauthTarget = copyMcpServer(s);
            oauthTarget.name = TextUtils.isEmpty(nameEt.getText().toString().trim()) ? "MCP Server" : nameEt.getText().toString().trim();
            oauthTarget.url = u;
            Toast.makeText(ctx, "Checking OAuth metadata...", Toast.LENGTH_SHORT).show();
            AuraMcpClient.startOAuthFlowAsync(ctx, oauthTarget, new AuraMcpClient.OAuthStartCallback() {
                @Override
                public void onLaunchedBrowser() {
                    try {
                        if (dlg.isShowing()) dlg.dismiss();
                    } catch (Throwable ignore) {
                    }
                    Activity act = activeParentActivity();
                    if (act != null) {
                        Toast.makeText(act, "Complete sign-in in browser", Toast.LENGTH_LONG).show();
                    }
                }

                @Override
                public void onNeedsManualKey(String reason) {
                    Activity act = activeParentActivity();
                    if (act != null) {
                        Toast.makeText(act, reason, Toast.LENGTH_LONG).show();
                    }
                }
            });
        });
        showDialog(dlg);
    }

    private void showTestMcpToolDialog(final Context ctx, final AuraMcpClient.McpServer s) {
        if (!s.enabled) {
            Toast.makeText(ctx, "Connector is paused — enable it first", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] tNames = new String[s.tools.size()];
        for (int i = 0; i < s.tools.size(); i++) tNames[i] = s.tools.get(i).name;
        AlertDialog.Builder pick = new AlertDialog.Builder(ctx);
        pick.setTitle("Test Tool on " + s.name);
        pick.setItems(tNames, (d, idx) -> {
            final AuraMcpClient.McpTool t = s.tools.get(idx);
            String hint = !TextUtils.isEmpty(t.inputSchemaSummary) ? ("JSON Args (" + t.inputSchemaSummary + ")") : "JSON Args ({} or {\"query\":\"...\"})";
            EditText argsEt = AuraUiHelper.createStyledInput(ctx, hint, "{}", true);
            AlertDialog.Builder run = new AlertDialog.Builder(ctx);
            run.setTitle("Run " + t.name);
            run.setView(AuraUiHelper.wrapDialogField(ctx, argsEt));
            run.setPositiveButton("Execute", (d2, w2) -> {
                JSONObject obj;
                try {
                    String raw = argsEt.getText().toString().trim();
                    obj = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
                } catch (Throwable e) {
                    Toast.makeText(ctx, "Invalid JSON", Toast.LENGTH_SHORT).show();
                    return;
                }
                Toast.makeText(ctx, "Calling " + t.name + "...", Toast.LENGTH_SHORT).show();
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
            run.setNegativeButton("Cancel", null);
            showDialog(run.create());
        });
        showDialog(pick.create());
    }

    private void showCustomPluginDialog(final Context ctx, final AuraAiWorkspace.CustomPlugin existing) {
        EditText nameEt = AuraUiHelper.createStyledInput(ctx, "Plugin name", existing != null ? existing.name : "", false);
        EditText descEt = AuraUiHelper.createStyledInput(ctx, "Description for AI", existing != null ? existing.description : "", false);
        EditText urlEt = AuraUiHelper.createStyledInput(ctx, "URL (use {{query}} for input)", existing != null ? existing.url : "", false);
        urlEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText hdrEt = AuraUiHelper.createStyledInput(ctx, "Headers JSON (optional)", existing != null ? existing.headersJson : "", false);
        EditText bodyEt = AuraUiHelper.createStyledInput(ctx, "Body Template (optional JSON/text, use {{query}})", existing != null ? existing.bodyTemplate : "", true);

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
        scroll.addView(box);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(existing == null ? "Add HTTP Webhook Plugin" : "Edit " + existing.name);
        b.setView(scroll);
        b.setPositiveButton(existing == null ? "Add" : "Save", (d, w) -> {
            String n = nameEt.getText().toString().trim();
            String u = urlEt.getText().toString().trim();
            if (n.isEmpty()) {
                Toast.makeText(ctx, "Enter a plugin name", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!u.startsWith("http://") && !u.startsWith("https://")) {
                Toast.makeText(ctx, "URL must start with http:// or https://", Toast.LENGTH_SHORT).show();
                return;
            }
            List<AuraAiWorkspace.CustomPlugin> all = AuraAiWorkspace.loadCustomPlugins(ctx);
            AuraAiWorkspace.CustomPlugin target = null;
            if (existing != null) {
                for (AuraAiWorkspace.CustomPlugin p : all) {
                    if (existing.id.equals(p.id)) {
                        target = p;
                        break;
                    }
                }
            }
            if (target == null) {
                target = new AuraAiWorkspace.CustomPlugin();
                target.id = UUID.randomUUID().toString();
                all.add(target);
            }
            target.name = n;
            target.description = descEt.getText().toString().trim();
            target.url = u;
            target.headersJson = hdrEt.getText().toString().trim();
            target.bodyTemplate = bodyEt.getText().toString().trim();
            target.method = method[0];
            AuraAiWorkspace.saveCustomPlugins(ctx, all);
            rebuildRows(ctx);
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void showImportCurlDialog(final Context ctx) {
        EditText curlEt = AuraUiHelper.createStyledInput(ctx, "Paste curl -X POST https://... -H ... -d ...", "", true);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Import Plugin from cURL");
        b.setView(AuraUiHelper.wrapDialogField(ctx, curlEt));
        b.setPositiveButton("Parse & Review", (d, w) -> {
            AuraAiWorkspace.CustomPlugin parsed = AuraAiWorkspace.parseCurlToPlugin(curlEt.getText().toString());
            if (parsed == null || TextUtils.isEmpty(parsed.url)) {
                Toast.makeText(ctx, "Could not find an https:// URL in cURL", Toast.LENGTH_SHORT).show();
                return;
            }
            showCustomPluginDialog(ctx, parsed);
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void showSkillEditorDialog(final Context ctx, final String existingName, final String existingBody) {
        EditText nameEt = AuraUiHelper.createStyledInput(ctx, "Skill file (e.g. tone_helper.md)", existingName, false);
        EditText bodyEt = AuraUiHelper.createStyledInput(ctx, "Markdown instructions for Aura AI...", existingBody, true);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(TextUtils.isEmpty(existingName) ? "New AI Skill (.md)" : "Edit " + existingName);
        b.setView(AuraUiHelper.wrapDialogField(ctx, nameEt, bodyEt));
        b.setPositiveButton("Save", (d, w) -> {
            String n = nameEt.getText().toString().trim().replaceAll("[^a-zA-Z0-9._-]", "_").replaceAll("^\\.+", "");
            if (n.isEmpty()) {
                Toast.makeText(ctx, "Enter a skill filename", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!n.endsWith(".md")) n += ".md";
            AuraAiWorkspace.writeFileInternal(ctx, "skills/" + n, bodyEt.getText().toString(), false);
            if (!TextUtils.isEmpty(existingName) && !existingName.equals(n)) {
                AuraAiWorkspace.deleteFile(ctx, "skills/" + existingName);
            }
            AuraAiWorkspace.setSkillEnabled(ctx, n, true);
            rebuildRows(ctx);
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void showAddLoopDialog(final Context ctx) {
        EditText promptEt = AuraUiHelper.createStyledInput(ctx, "Prompt (e.g. Summarize my unread chats)", "", false);
        EditText minEt = AuraUiHelper.createStyledInput(ctx, "Interval in minutes (e.g. 60)", "60", false);
        minEt.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Add /loop Automation");
        b.setView(AuraUiHelper.wrapDialogField(ctx, promptEt, minEt));
        b.setPositiveButton("Save", (d, w) -> {
            String pr = promptEt.getText().toString().trim();
            if (pr.isEmpty()) {
                Toast.makeText(ctx, "Enter an automation prompt", Toast.LENGTH_SHORT).show();
                return;
            }
            int mins = 60;
            try { mins = Math.max(5, Integer.parseInt(minEt.getText().toString().trim())); } catch (Throwable ignore) {}
            AuraAiWorkspace.addLoop(ctx, pr, mins, AuraAiWorkspace.getActiveWorkspace(ctx), false);
            rebuildRows(ctx);
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }
}
