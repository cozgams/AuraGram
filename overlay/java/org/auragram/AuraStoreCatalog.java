package org.auragram;

import org.telegram.messenger.R;

import java.util.ArrayList;
import java.util.List;

/**
 * Curated Store Catalog for Aura Store (Discover · Connectors · Plugins · Skills).
 * Every item maps either to:
 * - A verified live remote Streamable-HTTP MCP Connector (keyless, OAuth 2.1 + PKCE, or API Key/Header)
 * - A live free built-in REST Plugin (AuraBuiltInPlugins) or built-in AuraGram capability
 * - A 1-tap procedural Markdown Skill stored in filesDir/aura_workspace/skills/
 */
public final class AuraStoreCatalog {

    public static final int KIND_MCP = 1;
    public static final int KIND_PLUGIN = 2;
    public static final int KIND_SKILL = 3;
    public static final int KIND_ACTION = 4; // Built-in tool / jump to screen (Preview Studio, Remote Control)

    public static final String CAT_EVERYDAY = "Everyday Tools";
    public static final String CAT_PRODUCTIVITY = "Productivity";
    public static final String CAT_DEVELOPER = "Developer Tools";
    public static final String CAT_RESEARCH = "Data & Research";
    public static final String CAT_CREATIVE = "Creative & Media";
    public static final String CAT_TELEGRAM = "Telegram & Vault";

    public static final String[] CATEGORIES = new String[]{
            CAT_EVERYDAY, CAT_PRODUCTIVITY, CAT_DEVELOPER, CAT_RESEARCH, CAT_CREATIVE, CAT_TELEGRAM
    };

    public static final class CatalogItem {
        public final int kind;
        public final String id;
        public final String title;
        public final String description;
        public final String category;
        public final int iconRes;
        public final String badgeText;
        public final int accentColor;
        public final String endpointOrFile;
        public final String authMode; // "none", "oauth", "bearer", "header"
        public final String headerName;
        public final String docsUrl;
        public final String skillContent;

        public CatalogItem(int kind, String id, String title, String description, String category,
                           int iconRes, String badgeText, int accentColor,
                           String endpointOrFile, String authMode, String headerName, String docsUrl, String skillContent) {
            this.kind = kind;
            this.id = id;
            this.title = title;
            this.description = description;
            this.category = category;
            this.iconRes = iconRes;
            this.badgeText = badgeText;
            this.accentColor = accentColor;
            this.endpointOrFile = endpointOrFile;
            this.authMode = authMode;
            this.headerName = headerName;
            this.docsUrl = docsUrl;
            this.skillContent = skillContent;
        }
    }

    private AuraStoreCatalog() {
    }

    /** Lightens very dark brand colors on dark surfaces so squircle badges stay crisp. */
    public static int resolveBadgeColor(int accent, boolean darkSurface) {
        if (!darkSurface) {
            return accent;
        }
        int r = (accent >> 16) & 0xFF;
        int g = (accent >> 8) & 0xFF;
        int b = accent & 0xFF;
        double lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0;
        if (lum >= 0.28) {
            return accent;
        }
        int nr = Math.min(255, r + (int) ((220 - r) * 0.48f));
        int ng = Math.min(255, g + (int) ((225 - g) * 0.48f));
        int nb = Math.min(255, b + (int) ((235 - b) * 0.48f));
        return (0xFF << 24) | (nr << 16) | (ng << 8) | nb;
    }

    public static List<CatalogItem> getAllItems() {
        List<CatalogItem> list = new ArrayList<>();

        // ---- 1. EVERYDAY TOOLS ----
        list.add(new CatalogItem(
                KIND_PLUGIN, AuraBuiltInPlugins.ID_WEB_SEARCH,
                "Live Web Search", "Search the web free with DuckDuckGo, Tavily, or Brave",
                CAT_EVERYDAY, R.drawable.aura_ic_globe, "Free", 0xFF2563EB,
                AuraBuiltInPlugins.ID_WEB_SEARCH, "none", "", "", ""));
        list.add(new CatalogItem(
                KIND_PLUGIN, AuraBuiltInPlugins.ID_WEB_FETCH,
                "Web Page Reader", "Read any webpage cleanly with Cloud Browser",
                CAT_EVERYDAY, R.drawable.aura_ic_plugin, "Free", 0xFF0EA5E9,
                AuraBuiltInPlugins.ID_WEB_FETCH, "none", "", "", ""));
        list.add(new CatalogItem(
                KIND_PLUGIN, AuraBuiltInPlugins.ID_CURRENCY,
                "Currency Converter", "Live exchange rates for 160+ currencies (USD, BDT, EUR)",
                CAT_EVERYDAY, R.drawable.aura_ic_globe, "Free", 0xFF059669,
                AuraBuiltInPlugins.ID_CURRENCY, "none", "", "", ""));
        list.add(new CatalogItem(
                KIND_PLUGIN, AuraBuiltInPlugins.ID_QR,
                "Offline QR Generator", "Create crisp QR codes offline \u2014 no account needed",
                CAT_EVERYDAY, R.drawable.aura_ic_sparkle, "Free", 0xFF1E88E5,
                AuraBuiltInPlugins.ID_QR, "none", "", "", ""));
        list.add(new CatalogItem(
                KIND_PLUGIN, AuraBuiltInPlugins.ID_WEATHER,
                "Weather & Forecast", "3-day forecast & live conditions via Open-Meteo",
                CAT_EVERYDAY, R.drawable.aura_ic_cloud, "Free", 0xFF0284C7,
                AuraBuiltInPlugins.ID_WEATHER, "none", "", "", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_zapier",
                "Zapier (8,000+ Apps)", "Connect Gmail, Drive, Sheets, Calendar, Discord & 8,000+ apps",
                CAT_EVERYDAY, R.drawable.aura_ic_mcp, "OAuth / Key", 0xFFFF4A00,
                "https://mcp.zapier.com/api/mcp/mcp", "oauth", "Authorization", "https://zapier.com/mcp", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_pipedream",
                "Pipedream (2,400+ Apps)", "2,400+ app connectors via Pipedream MCP API key",
                CAT_EVERYDAY, R.drawable.aura_ic_mcp, "API Key", 0xFF1F2937,
                "https://remote.mcp.pipedream.net", "bearer", "Authorization", "https://pipedream.com/docs/connect/mcp", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_todoist",
                "Todoist", "Create, complete & organize Todoist tasks and projects",
                CAT_EVERYDAY, R.drawable.aura_ic_mcp, "OAuth / Key", 0xFFE44332,
                "https://ai.todoist.net/mcp", "oauth", "Authorization", "https://todoist.com", ""));
        list.add(new CatalogItem(
                KIND_ACTION, "action_ntfy_push",
                "Push Alerts (ntfy.sh)", "Free instant cross-device push notifications for AI & /loop",
                CAT_EVERYDAY, R.drawable.aura_ic_remote, "Free", 0xFF0EA5E9,
                "ntfy_push", "none", "", "", ""));
        list.add(new CatalogItem(
                KIND_SKILL, "focus_energy.md",
                "Focus Your Energy", "Prioritize your daily tasks and trim distractions",
                CAT_EVERYDAY, R.drawable.aura_ic_skill, "Skill", 0xFF1E88E5,
                "focus_energy.md", "none", "", "",
                "# Focus Your Energy\nWhen helping the user organize their day or chats:\n1. Identify the highest-impact 3 priorities.\n2. Spot low-value distractions or noisy chats.\n3. Propose a calm 30-minute time-boxed plan."));
        list.add(new CatalogItem(
                KIND_SKILL, "fresh_ideas.md",
                "Generate Fresh Ideas", "Turn an existing note or topic into 5 creative angles",
                CAT_EVERYDAY, R.drawable.aura_ic_sparkle, "Skill", 0xFFF59E0B,
                "fresh_ideas.md", "none", "", "",
                "# Generate Fresh Ideas\nBrainstorm 5 distinct, practical variations starting from the user's input — from safe to bold — with concrete next steps."));
        list.add(new CatalogItem(
                KIND_SKILL, "multiple_perspectives.md",
                "Get More Perspectives", "Analyze pros, risks, and 3 distinct viewpoints first",
                CAT_EVERYDAY, R.drawable.aura_ic_team, "Skill", 0xFF7C3AED,
                "multiple_perspectives.md", "none", "", "",
                "# Multiple Perspectives\nBefore concluding on decisions or designs, compare at least 3 angles (speed, cost, long-term safety) with clear trade-offs."));
        list.add(new CatalogItem(
                KIND_SKILL, "match_writing_style.md",
                "Match Writing Style", "Adapt tone, length, and phrasing cleanly to match yours",
                CAT_EVERYDAY, R.drawable.msg_edit, "Skill", 0xFF10B981,
                "match_writing_style.md", "none", "", "",
                "# Match Writing Style\nKeep replies concise, natural, and jargon-free unless technical precision is requested. Match the user's preferred greeting and cadence."));
        list.add(new CatalogItem(
                KIND_SKILL, "prep_meetings.md",
                "Prep for Calls & Chats", "Summarize threads and draft talking points before a talk",
                CAT_EVERYDAY, R.drawable.aura_ic_general, "Skill", 0xFFEC4899,
                "prep_meetings.md", "none", "", "",
                "# Prep for Calls & Chats\nSummarize the latest unread context in a thread, highlight open questions, and write 3 concise talking points."));

        // ---- 2. PRODUCTIVITY ----
        list.add(new CatalogItem(
                KIND_MCP, "mcp_notion",
                "Notion", "Create docs, tasks, and search Notion databases",
                CAT_PRODUCTIVITY, R.drawable.aura_ic_mcp, "OAuth / Key", 0xFF111827,
                "https://mcp.notion.com/mcp", "oauth", "Authorization", "https://developers.notion.com/docs/mcp", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_firecrawl",
                "Firecrawl", "Search, crawl, and extract clean Markdown from the web",
                CAT_PRODUCTIVITY, R.drawable.aura_ic_globe, "API Key", 0xFFF97316,
                "https://mcp.firecrawl.dev/v2/mcp", "bearer", "Authorization", "https://firecrawl.dev", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_linear",
                "Linear", "Track issues, sprints, and project status via MCP",
                CAT_PRODUCTIVITY, R.drawable.aura_ic_mcp, "OAuth / Key", 0xFF5E6AD2,
                "https://mcp.linear.app/mcp", "oauth", "Authorization", "https://linear.app/docs/mcp", ""));
        list.add(new CatalogItem(
                KIND_ACTION, "action_sites",
                "Sites & Preview Studio", "Build & run interactive Mini Apps and sites on phone",
                CAT_PRODUCTIVITY, R.drawable.aura_ic_preview, "Built-In", 0xFF0EA5E9,
                "preview", "none", "", "", ""));
        list.add(new CatalogItem(
                KIND_ACTION, "action_cloud_crons",
                "24/7 Cloud Automations", "Always-on Cloudflare triggers running when phone is OFF",
                CAT_PRODUCTIVITY, R.drawable.aura_ic_cloud, "24/7 Free", 0xFFF38020,
                "cloud_crons", "none", "", "", ""));
        list.add(new CatalogItem(
                KIND_ACTION, "action_published_sites",
                "Live Published Sites", "Manage instant HTTPS web apps hosted on AuraGram Hub",
                CAT_PRODUCTIVITY, R.drawable.aura_ic_globe, "Free HTTPS", 0xFF1569CF,
                "published_sites", "none", "", "", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_slack",
                "Slack", "Read channels, search messages & reply via Slack token",
                CAT_PRODUCTIVITY, R.drawable.aura_ic_mcp, "API Key", 0xFF4A154B,
                "https://mcp.slack.com/mcp", "bearer", "Authorization", "https://api.slack.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_atlassian",
                "Atlassian Jira & Confluence", "Search Jira issues and Confluence pages via official MCP",
                CAT_PRODUCTIVITY, R.drawable.aura_ic_mcp, "OAuth / Key", 0xFF0052CC,
                "https://mcp.atlassian.com/v1/mcp", "oauth", "Authorization", "https://support.atlassian.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_stripe",
                "Stripe", "Inspect payments, customers & subscriptions via official MCP",
                CAT_PRODUCTIVITY, R.drawable.aura_ic_mcp, "OAuth / Key", 0xFF635BFF,
                "https://mcp.stripe.com", "oauth", "Authorization", "https://docs.stripe.com/mcp", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_paypal",
                "PayPal", "Track orders, invoices & transactions via official MCP",
                CAT_PRODUCTIVITY, R.drawable.aura_ic_mcp, "OAuth / Key", 0xFF003087,
                "https://mcp.paypal.com/mcp", "oauth", "Authorization", "https://developer.paypal.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_asana",
                "Asana", "Manage Asana tasks, projects & portfolios via PAT",
                CAT_PRODUCTIVITY, R.drawable.aura_ic_mcp, "API Key", 0xFFF06A6A,
                "https://mcp.asana.com/v2/mcp", "bearer", "Authorization", "https://developers.asana.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_monday",
                "Monday.com", "Manage Monday boards, items, updates & workflows",
                CAT_PRODUCTIVITY, R.drawable.aura_ic_mcp, "OAuth / Key", 0xFFFF3D57,
                "https://mcp.monday.com/mcp", "oauth", "Authorization", "https://monday.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_box",
                "Box Cloud Storage", "Search, inspect & organize Box files via Developer Token",
                CAT_PRODUCTIVITY, R.drawable.aura_ic_mcp, "API Key", 0xFF0061D5,
                "https://mcp.box.com", "bearer", "Authorization", "https://developer.box.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_hubspot",
                "HubSpot CRM", "Query contacts, companies, deals & tickets via Private App token",
                CAT_PRODUCTIVITY, R.drawable.aura_ic_mcp, "API Key", 0xFFFF7A59,
                "https://mcp.hubspot.com", "bearer", "Authorization", "https://developers.hubspot.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_intercom",
                "Intercom", "Search customer conversations, contacts & help articles",
                CAT_PRODUCTIVITY, R.drawable.aura_ic_mcp, "OAuth / Key", 0xFF286EFA,
                "https://mcp.intercom.com/mcp", "oauth", "Authorization", "https://developers.intercom.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_square",
                "Square", "Inspect Square catalog, orders, payments & customers",
                CAT_PRODUCTIVITY, R.drawable.aura_ic_mcp, "OAuth / Key", 0xFF1F2937,
                "https://mcp.squareup.com/mcp", "oauth", "Authorization", "https://developer.squareup.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_opentable",
                "OpenTable", "Find restaurants and book reservations via OpenTable",
                CAT_PRODUCTIVITY, R.drawable.aura_ic_globe, "OAuth / Key", 0xFFDA3743,
                "https://cotlet.dev/mcp/v1/opentable/connect", "oauth", "Authorization", "https://www.opentable.com", ""));

        // ---- 3. DEVELOPER TOOLS ----
        list.add(new CatalogItem(
                KIND_MCP, "mcp_context7",
                "Context7 Docs", "Up-to-date docs for React, Android, Python, JS SDKs",
                CAT_DEVELOPER, R.drawable.aura_ic_mcp, "Free", 0xFF059669,
                "https://mcp.context7.com/mcp", "none", "", "https://context7.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_deepwiki",
                "DeepWiki MCP", "Ask questions & explore any public GitHub repository",
                CAT_DEVELOPER, R.drawable.aura_ic_mcp, "Free", 0xFF2563EB,
                "https://mcp.deepwiki.com/mcp", "none", "", "https://deepwiki.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_cloudflare_docs",
                "Cloudflare Docs", "Official Cloudflare Workers, D1 & Pages docs",
                CAT_DEVELOPER, R.drawable.aura_ic_cloud, "Free", 0xFFF38020,
                "https://docs.mcp.cloudflare.com/mcp", "none", "", "https://developers.cloudflare.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_google_dev_docs",
                "Google Dev Docs", "Official Android, Firebase, Chrome, Flutter & Cloud docs",
                CAT_DEVELOPER, R.drawable.aura_ic_mcp, "Free", 0xFF4285F4,
                "https://developerknowledge.googleapis.com/mcp", "none", "", "https://developers.google.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_ms_learn",
                "Microsoft Learn", "Official Azure, TypeScript, .NET, Windows & VS Code docs",
                CAT_DEVELOPER, R.drawable.aura_ic_mcp, "Free", 0xFF0078D4,
                "https://learn.microsoft.com/api/mcp", "none", "", "https://learn.microsoft.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_aws_knowledge",
                "AWS Knowledge", "Official AWS docs, service guides & region reference",
                CAT_DEVELOPER, R.drawable.aura_ic_cloud, "Free", 0xFFFF9900,
                "https://knowledge-mcp.global.api.aws", "none", "", "https://aws.amazon.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_astro_docs",
                "Astro Docs", "Official Astro web framework docs \u2014 ready to use",
                CAT_DEVELOPER, R.drawable.aura_ic_mcp, "Free", 0xFFFF5D01,
                "https://mcp.docs.astro.build/mcp", "none", "", "https://docs.astro.build", ""));
        list.add(new CatalogItem(
                KIND_PLUGIN, AuraBuiltInPlugins.ID_GITHUB,
                "GitHub Public Explorer", "Search public repos, stars & latest releases",
                CAT_DEVELOPER, R.drawable.aura_ic_plugin, "Free", 0xFF334155,
                AuraBuiltInPlugins.ID_GITHUB, "none", "", "", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_github_copilot",
                "GitHub MCP", "Official GitHub issues, PRs, code & releases via PAT",
                CAT_DEVELOPER, R.drawable.aura_ic_mcp, "API Key", 0xFF24292F,
                "https://api.githubcopilot.com/mcp/", "bearer", "Authorization", "https://github.com/settings/tokens", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_sentry",
                "Sentry", "Inspect live crash traces, issues & error releases via MCP",
                CAT_DEVELOPER, R.drawable.aura_ic_shield, "OAuth / Key", 0xFF362D59,
                "https://mcp.sentry.dev/mcp", "oauth", "Authorization", "https://docs.sentry.io", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_semgrep",
                "Semgrep Security", "Scan code for bugs and security issues via MCP",
                CAT_DEVELOPER, R.drawable.aura_ic_shield, "OAuth / Key", 0xFF10B981,
                "https://mcp.semgrep.ai/mcp", "oauth", "Authorization", "https://semgrep.dev", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_cf_obs",
                "Cloudflare Observability", "Inspect Workers logs, errors & metrics via MCP",
                CAT_DEVELOPER, R.drawable.aura_ic_cloud, "OAuth / Key", 0xFFF38020,
                "https://observability.mcp.cloudflare.com/mcp", "oauth", "Authorization", "https://developers.cloudflare.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_cf_bindings",
                "Cloudflare Bindings", "Manage Workers, D1 databases, R2 & KV via MCP",
                CAT_DEVELOPER, R.drawable.aura_ic_cloud, "OAuth / Key", 0xFFF38020,
                "https://bindings.mcp.cloudflare.com/mcp", "oauth", "Authorization", "https://developers.cloudflare.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_supabase",
                "Supabase", "Manage Postgres databases, schemas & queries via MCP",
                CAT_DEVELOPER, R.drawable.aura_ic_mcp, "OAuth / Key", 0xFF3ECF8E,
                "https://mcp.supabase.com/mcp", "oauth", "Authorization", "https://supabase.com/docs/guides/getting-started/mcp", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_vercel",
                "Vercel", "Inspect deployments, build logs & web projects via MCP",
                CAT_DEVELOPER, R.drawable.aura_ic_mcp, "OAuth / Key", 0xFF111827,
                "https://mcp.vercel.com", "oauth", "Authorization", "https://vercel.com/docs/mcp", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_neon",
                "Neon Postgres", "Manage serverless Postgres databases, branches & SQL",
                CAT_DEVELOPER, R.drawable.aura_ic_mcp, "OAuth / Key", 0xFF00E599,
                "https://mcp.neon.tech/mcp", "oauth", "Authorization", "https://neon.tech/docs/ai/neon-mcp-server", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_netlify",
                "Netlify", "Manage Netlify sites, deployments, builds & env vars",
                CAT_DEVELOPER, R.drawable.aura_ic_mcp, "OAuth / Key", 0xFF00C7B7,
                "https://netlify-mcp.netlify.app/mcp", "oauth", "Authorization", "https://docs.netlify.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_render",
                "Render Cloud", "Inspect Render services, deploys, logs & databases (API key)",
                CAT_DEVELOPER, R.drawable.aura_ic_cloud, "API Key", 0xFF46E3B7,
                "https://mcp.render.com/mcp", "bearer", "Authorization", "https://render.com/docs/mcp-server", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_prisma",
                "Prisma", "Manage Prisma Postgres databases & schema workflows",
                CAT_DEVELOPER, R.drawable.aura_ic_mcp, "OAuth / Key", 0xFF2D3748,
                "https://mcp.prisma.io/mcp", "oauth", "Authorization", "https://www.prisma.io/docs", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_cf_browser",
                "Cloudflare Browser MCP", "Fetch & render web pages via Cloudflare Browser MCP",
                CAT_DEVELOPER, R.drawable.aura_ic_globe, "OAuth / Key", 0xFFF38020,
                "https://browser.mcp.cloudflare.com/mcp", "oauth", "Authorization", "https://developers.cloudflare.com", ""));
        list.add(new CatalogItem(
                KIND_ACTION, "action_remote_bridge",
                "Remote Computer & Shell", "Run commands on your PC/Colab or connect Antigravity",
                CAT_DEVELOPER, R.drawable.aura_ic_terminal, "Built-In", 0xFF6366F1,
                "remote", "none", "", "", ""));
        list.add(new CatalogItem(
                KIND_ACTION, "action_cloud_sandbox",
                "Cloud Sandboxes (Modal / E2B)", "Run heavy Python/GPU code in free cloud sandboxes",
                CAT_DEVELOPER, R.drawable.aura_ic_terminal, "Modal \u00B7 E2B", 0xFF10B981,
                "cloud_sandbox", "none", "", "", ""));
        list.add(new CatalogItem(
                KIND_SKILL, "mini_app_builder.md",
                "Mini App & Site Builder", "Design responsive single-file Telegram Mini Apps cleanly",
                CAT_DEVELOPER, R.drawable.aura_ic_preview, "Skill", 0xFF0EA5E9,
                "mini_app_builder.md", "none", "", "",
                "# Mini App & Site Builder\nBuild complete interactive HTML/CSS/JS apps in projects/<name>/index.html, mobile-first (safe areas, Telegram WebApp theme vars, smooth buttons), then call preview_open so the user can test live."));
        list.add(new CatalogItem(
                KIND_SKILL, "code_reviewer.md",
                "Code Reviewer & Debugger", "Audit code carefully for bugs, edge cases & fixes",
                CAT_DEVELOPER, R.drawable.aura_ic_shield, "Skill", 0xFF4F46E5,
                "code_reviewer.md", "none", "", "",
                "# Code Reviewer & Debugger\nInspect full code around bugs before editing, verify error paths, avoid duplicating logic, and explain root causes clearly."));

        // ---- 4. DATA & RESEARCH ----
        list.add(new CatalogItem(
                KIND_MCP, "mcp_huggingface",
                "HuggingFace MCP", "Search HF models, datasets, Spaces & papers free",
                CAT_RESEARCH, R.drawable.aura_ic_mcp, "Free", 0xFFFFB000,
                "https://huggingface.co/mcp", "none", "", "https://huggingface.co/mcp", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_exa",
                "Exa AI Search", "Neural semantic web & code search for AI agents",
                CAT_RESEARCH, R.drawable.aura_ic_globe, "Free", 0xFF1D4ED8,
                "https://mcp.exa.ai/mcp", "none", "", "https://exa.ai", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_coingecko",
                "CoinGecko MCP", "Live crypto prices & token data \u2014 no API key needed",
                CAT_RESEARCH, R.drawable.aura_ic_general, "Free", 0xFF8DC63F,
                "https://mcp.api.coingecko.com/mcp", "none", "", "https://docs.coingecko.com", ""));
        list.add(new CatalogItem(
                KIND_PLUGIN, AuraBuiltInPlugins.ID_WIKIPEDIA,
                "Wikipedia Research", "Search Wikipedia articles & summaries in any language",
                CAT_RESEARCH, R.drawable.aura_ic_plugin, "Free", 0xFF475569,
                AuraBuiltInPlugins.ID_WIKIPEDIA, "none", "", "", ""));
        list.add(new CatalogItem(
                KIND_PLUGIN, AuraBuiltInPlugins.ID_CHARTS,
                "Charts & Graphs", "Generate bar, line & pie chart PNGs + Live Preview",
                CAT_RESEARCH, R.drawable.aura_ic_sparkle, "Free", 0xFF7C3AED,
                AuraBuiltInPlugins.ID_CHARTS, "none", "", "", ""));
        list.add(new CatalogItem(
                KIND_PLUGIN, AuraBuiltInPlugins.ID_PAPERS,
                "Scientific Papers", "Search research preprints & biomedical literature",
                CAT_RESEARCH, R.drawable.aura_ic_plugin, "Free", 0xFF0891B2,
                AuraBuiltInPlugins.ID_PAPERS, "none", "", "", ""));
        list.add(new CatalogItem(
                KIND_PLUGIN, AuraBuiltInPlugins.ID_CRYPTO,
                "Crypto & TON Prices", "Real-time BTC, TON, NOT & altcoin prices via CoinGecko",
                CAT_RESEARCH, R.drawable.aura_ic_general, "Free", 0xFF16A34A,
                AuraBuiltInPlugins.ID_CRYPTO, "none", "", "", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_agentapigate",
                "GitHub & arXiv AI MCP", "Trending AI models, GitHub repos & arXiv search",
                CAT_RESEARCH, R.drawable.aura_ic_mcp, "Free", 0xFF7C3AED,
                "https://mcp.agentapigate.ai/mcp", "none", "", "https://agentapigate.ai", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_tavily",
                "Tavily AI Search MCP", "Agent-ready web search & extract (1,000 free/mo)",
                CAT_RESEARCH, R.drawable.aura_ic_globe, "OAuth / Key", 0xFF2563EB,
                "https://mcp.tavily.com/mcp", "oauth", "Authorization", "https://tavily.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_apify",
                "Apify (4,000+ Scrapers)", "Run 4,000+ cloud web scrapers & data extraction actors",
                CAT_RESEARCH, R.drawable.aura_ic_globe, "OAuth / Key", 0xFF00A859,
                "https://mcp.apify.com", "oauth", "Authorization", "https://mcp.apify.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_cf_radar",
                "Cloudflare Radar", "Global internet traffic, DNS & security trend insights",
                CAT_RESEARCH, R.drawable.aura_ic_cloud, "OAuth / Key", 0xFFF38020,
                "https://radar.mcp.cloudflare.com/mcp", "oauth", "Authorization", "https://developers.cloudflare.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_posthog",
                "PostHog Analytics", "Query product funnels, events & analytics insights",
                CAT_RESEARCH, R.drawable.aura_ic_mcp, "OAuth / Key", 0xFFF54E00,
                "https://mcp.posthog.com/mcp", "oauth", "Authorization", "https://posthog.com/docs/model-context-protocol", ""));

        // ---- 5. CREATIVE & MEDIA ----
        list.add(new CatalogItem(
                KIND_MCP, "mcp_figma",
                "Figma", "Inspect Figma frames, design tokens & specs via MCP",
                CAT_CREATIVE, R.drawable.aura_ic_mcp, "OAuth / Key", 0xFFA259FF,
                "https://mcp.figma.com/mcp", "oauth", "Authorization", "https://help.figma.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_canva",
                "Canva", "Search, generate & export Canva designs via MCP",
                CAT_CREATIVE, R.drawable.aura_ic_mcp, "OAuth / Key", 0xFF00C4CC,
                "https://mcp.canva.com/mcp", "oauth", "Authorization", "https://www.canva.dev", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_webflow",
                "Webflow", "Manage Webflow sites, CMS collections & pages",
                CAT_CREATIVE, R.drawable.aura_ic_globe, "OAuth / Key", 0xFF4353FF,
                "https://mcp.webflow.com/mcp", "oauth", "Authorization", "https://developers.webflow.com", ""));
        list.add(new CatalogItem(
                KIND_MCP, "mcp_wix",
                "Wix", "Manage Wix sites, collections & business data",
                CAT_CREATIVE, R.drawable.aura_ic_globe, "OAuth / Key", 0xFF0C6EFC,
                "https://mcp.wix.com/mcp", "oauth", "Authorization", "https://dev.wix.com", ""));
        list.add(new CatalogItem(
                KIND_PLUGIN, AuraBuiltInPlugins.ID_YOUTUBE,
                "YouTube Research", "Search YouTube, read video stats & transcripts — free",
                CAT_CREATIVE, R.drawable.aura_ic_plugin, "Free", 0xFFDC2626,
                AuraBuiltInPlugins.ID_YOUTUBE, "none", "", "", ""));
        list.add(new CatalogItem(
                KIND_ACTION, "action_flux_images",
                "Free AI Images (Flux)", "Cloudflare Flux 1 Schnell + Pollinations Flux fallback",
                CAT_CREATIVE, R.drawable.aura_ic_sparkle, "Built-In", 0xFFDB2777,
                "flux", "none", "", "", ""));
        list.add(new CatalogItem(
                KIND_SKILL, "translator_rewriter.md",
                "Smart Translator & Rewriter", "Natural multilingual translation & concise summaries",
                CAT_CREATIVE, R.drawable.aura_ic_general, "Skill", 0xFF2563EB,
                "translator_rewriter.md", "none", "", "",
                "# Smart Translator & Rewriter\nTranslate naturally while preserving tone, formatting, and technical names. Offer concise plain-language breakdowns when requested."));

        // ---- 6. TELEGRAM & VAULT ----
        list.add(new CatalogItem(
                KIND_SKILL, "daily_briefing.md",
                "Daily Telegram Briefing", "Summarize unread chats and flag important messages",
                CAT_TELEGRAM, R.drawable.aura_ic_ai, "Skill", 0xFF1569CF,
                "daily_briefing.md", "none", "", "",
                "# Daily Telegram Briefing\nUse tg_list_chats {unreadOnly:true} to group urgent messages, payments/alerts, and unread Mini App bots cleanly without noise."));
        list.add(new CatalogItem(
                KIND_SKILL, "vault_monitor_helper.md",
                "Account Vault Assistant", "Monitor 100+ account idle risks, backups & daily checks",
                CAT_TELEGRAM, R.drawable.aura_ic_vault, "Skill", 0xFF0D9488,
                "vault_monitor_helper.md", "none", "", "",
                "# Account Vault Assistant\nUse aura_vault_health and aura_vault_list to spot idle accounts near 30+ days, unsynced accounts, or undone daily checks cleanly."));

        return list;
    }

    /** Returns curated official remote MCP catalog entries matching an optional search query. */
    public static List<CatalogItem> searchMcpCatalog(String query) {
        String q = query != null ? query.trim().toLowerCase(java.util.Locale.US) : "";
        List<CatalogItem> out = new ArrayList<>();
        for (CatalogItem ci : getAllItems()) {
            if (ci.kind != KIND_MCP) continue;
            if (q.isEmpty() || (ci.title + " " + ci.description + " " + ci.category + " " + ci.endpointOrFile)
                    .toLowerCase(java.util.Locale.US).contains(q)) {
                out.add(ci);
            }
        }
        return out;
    }
}
