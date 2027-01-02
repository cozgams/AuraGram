import { DurableObject } from "cloudflare:workers";

/**
 * AuraGram Global MCP Relay + Instant WebSocket DO + Free Workers AI Gateway (v45.7.0)
 * Runs 100% on Cloudflare Free Tier (Workers + D1 + SQLite Durable Objects + Workers AI).
 *
 * Endpoints:
 *   GET  /phone/ws             Instant WebSocket Hibernation channel (<50ms command push, 0 D1 writes)
 *   GET  /phone/poll           HTTP long-poll fallback (D1-write-optimized for proxies blocking WS)
 *   POST /phone/result         HTTP fallback tool result delivery
 *   POST /phone/offline        Immediate phone disconnect (closes WS sockets + clears D1 heartbeat)
 *   GET  /phone/status         Live phone status (checks WebSocket DO first, falls back to D1 heartbeat)
 *   POST /mcp                  Standard Streamable-HTTP JSON-RPC 2.0 MCP (134 real tools)
 *   POST /v1/chat/completions  OpenAI-compatible Free Cloudflare AI Gateway
 *   POST /v1/images/generations Free Cloudflare Flux Image Generator
 *   GET  /health               Public liveness & capability check
 *
 * Security: Every authenticated route requires Authorization: Bearer <your-phone-token>.
 * Commands are strictly isolated by SHA-256(token) and auto-purged every 5 minutes.
 */

const TOOLS = [
  { name: "tg_list_chats", description: "List recent or unread Telegram chats (main + archived) on active account", inputSchema: { type: "object", properties: { limit: { type: "integer" }, unreadOnly: { type: "boolean" } } } },
  { name: "tg_resolve_username", description: "Resolve @username to Telegram dialogId, peer type, and title", inputSchema: { type: "object", properties: { username: { type: "string" } }, required: ["username"] } },
  { name: "tg_read_messages", description: "Read recent messages and bot buttons by dialogId or username (SQLite + MTProto fallback)", inputSchema: { type: "object", properties: { dialogId: { type: "integer" }, username: { type: "string" }, limit: { type: "integer" } } } },
  { name: "tg_search_messages", description: "Search local chats/messages and Telegram remote history by keyword", inputSchema: { type: "object", properties: { query: { type: "string" }, dialogId: { type: "integer" }, username: { type: "string" }, limit: { type: "integer" }, remote: { type: "boolean" } }, required: ["query"] } },
  { name: "tg_send_message", description: "Send a Telegram text message (or reply) to dialogId or username (requires Full Control)", inputSchema: { type: "object", properties: { dialogId: { type: "integer" }, username: { type: "string" }, text: { type: "string" }, replyToMsgId: { type: "integer" } }, required: ["text"] } },
  { name: "tg_send_file", description: "Send a file or image from aura_workspace/ to a non-protected Telegram chat (requires Full Control)", inputSchema: { type: "object", properties: { dialogId: { type: "integer" }, username: { type: "string" }, path: { type: "string" }, caption: { type: "string" }, asPhoto: { type: "boolean" } }, required: ["path"] } },
  { name: "tg_click_button", description: "Click an inline callback/URL/WebView button or reply keyboard button on a message", inputSchema: { type: "object", properties: { dialogId: { type: "integer" }, username: { type: "string" }, msgId: { type: "integer" }, buttonText: { type: "string" }, row: { type: "integer" }, col: { type: "integer" }, open: { type: "boolean" } } } },
  { name: "tg_edit_message", description: "Edit an existing Telegram message in dialogId or username (returns real Telegram RPC result)", inputSchema: { type: "object", properties: { dialogId: { type: "integer" }, username: { type: "string" }, messageId: { type: "integer" }, text: { type: "string" } }, required: ["messageId", "text"] } },
  { name: "tg_delete_message", description: "Delete a message by messageId in dialogId or username (returns real Telegram RPC result)", inputSchema: { type: "object", properties: { dialogId: { type: "integer" }, username: { type: "string" }, messageId: { type: "integer" }, forEveryone: { type: "boolean" } }, required: ["messageId"] } },
  { name: "tg_forward_message", description: "Forward a message from fromDialogId to toDialogId (optional noQuote)", inputSchema: { type: "object", properties: { fromDialogId: { type: "integer" }, toDialogId: { type: "integer" }, messageId: { type: "integer" }, noQuote: { type: "boolean" } }, required: ["fromDialogId", "toDialogId", "messageId"] } },
  { name: "tg_pin_message", description: "Pin or unpin a message in dialogId or username", inputSchema: { type: "object", properties: { dialogId: { type: "integer" }, username: { type: "string" }, messageId: { type: "integer" }, unpin: { type: "boolean" }, silent: { type: "boolean" } }, required: ["messageId"] } },
  { name: "tg_react_message", description: "Send an emoji reaction to a Telegram message", inputSchema: { type: "object", properties: { dialogId: { type: "integer" }, username: { type: "string" }, messageId: { type: "integer" }, emoticon: { type: "string" } }, required: ["messageId", "emoticon"] } },
  { name: "tg_join_chat", description: "Join a public @username channel/group or t.me/+ invite link", inputSchema: { type: "object", properties: { target: { type: "string" } }, required: ["target"] } },
  { name: "tg_leave_chat", description: "Leave a Telegram group or channel", inputSchema: { type: "object", properties: { dialogId: { type: "integer" }, username: { type: "string" } } } },
  { name: "tg_mute_chat", description: "Mute or unmute notifications for a dialog", inputSchema: { type: "object", properties: { dialogId: { type: "integer" }, username: { type: "string" }, mute: { type: "boolean" }, muteSeconds: { type: "integer" } } } },
  { name: "tg_archive_chat", description: "Move a chat to or from Archive", inputSchema: { type: "object", properties: { dialogId: { type: "integer" }, username: { type: "string" }, archive: { type: "boolean" } } } },
  { name: "tg_mark_chat_read", description: "Mark a single dialog as read (respects Ghost Read Mode unless force=true)", inputSchema: { type: "object", properties: { dialogId: { type: "integer" }, username: { type: "string" }, maxId: { type: "integer" }, force: { type: "boolean" } } } },
  { name: "tg_mark_all_read", description: "Mark all unread Telegram chats as read (respects Ghost Read Mode unless force=true)", inputSchema: { type: "object", properties: { force: { type: "boolean" } } } },
  { name: "tg_get_profile", description: "Get currently active Telegram account profile, ID, and username", inputSchema: { type: "object", properties: {} } },
  { name: "tg_login_status", description: "Check live login status of active slots 0 & 1, Vault count, and Firebase Cloud", inputSchema: { type: "object", properties: {} } },
  { name: "tg_login_send_code", description: "Send real Telegram MTProto login OTP code to phoneNumber (auto-handles DC migration)", inputSchema: { type: "object", properties: { phoneNumber: { type: "string" }, slot: { type: "integer" } }, required: ["phoneNumber"] } },
  { name: "tg_login_verify_code", description: "Verify Telegram OTP code via real TL_auth_signIn and complete remote login", inputSchema: { type: "object", properties: { phoneNumber: { type: "string" }, phoneCodeHash: { type: "string" }, code: { type: "string" }, slot: { type: "integer" } }, required: ["phoneNumber", "phoneCodeHash", "code"] } },
  { name: "tg_login_2fa_password", description: "Submit Telegram 2FA Cloud Password via official SRP math to complete remote login", inputSchema: { type: "object", properties: { password: { type: "string" }, slot: { type: "integer" } }, required: ["password"] } },
  { name: "tg_last_webapp_url", description: "Get recently opened Telegram Mini App URLs and extracted tgWebAppData", inputSchema: { type: "object", properties: {} } },
  { name: "tg_open_webapp", description: "Open a Telegram bot or Mini App deep link (t.me/bot/app) on the phone", inputSchema: { type: "object", properties: { botUsernameOrUrl: { type: "string" } }, required: ["botUsernameOrUrl"] } },
  { name: "tg_webapp_inspect", description: "Inspect structured DOM state of the active Mini App or Browser WebView", inputSchema: { type: "object", properties: {} } },
  { name: "tg_webapp_interact", description: "Click, type/fill, select, scroll, wait_for_text/wait, or reload inside the active Mini App or Browser WebView", inputSchema: { type: "object", properties: { action: { type: "string" }, selector: { type: "string" }, text: { type: "string" }, value: { type: "string" }, waitMs: { type: "integer" } }, required: ["action"] } },
  { name: "tg_webapp_eval_js", description: "Execute JavaScript/Promises inside the active Mini App or Browser WebView", inputSchema: { type: "object", properties: { script: { type: "string" } }, required: ["script"] } },
  { name: "aura_app_context", description: "Get full live AuraGram app & phone snapshot (active user, Vault, RAM, storage, Mini Apps, workspace, MCP, AI Team)", inputSchema: { type: "object", properties: {} } },
  { name: "aura_navigate", description: "Navigate app UI to a main tab (chats, ai, settings, profile), chat, or any AuraGram screen", inputSchema: { type: "object", properties: { screen: { type: "string" }, dialogId: { type: "integer" }, username: { type: "string" }, path: { type: "string" } }, required: ["screen"] } },
  { name: "aura_ui_state", description: "Inspect active account, fragment stack, visible tab, open Mini Apps, and running services", inputSchema: { type: "object", properties: {} } },
  { name: "aura_team_run", description: "Run AuraGram's multi-model AI Team (Architect + Builder + Cross-Model Reviewer) on a complex goal", inputSchema: { type: "object", properties: { task: { type: "string" } }, required: ["task"] } },
  { name: "aura_get_settings", description: "Read all AuraGram and Aura AI settings and performance flags", inputSchema: { type: "object", properties: {} } },
  { name: "aura_set_setting", description: "Toggle or update an AuraGram or AI setting", inputSchema: { type: "object", properties: { key: { type: "string" }, value: {} }, required: ["key", "value"] } },
  { name: "aura_vault_list", description: "List accounts in AuraGram 100+ Account Vault (optionally filter by group)", inputSchema: { type: "object", properties: { group: { type: "string" } } } },
  { name: "aura_vault_switch", description: "Switch active Telegram account to a Vault accountId cleanly", inputSchema: { type: "object", properties: { accountId: { type: "string" }, targetSlot: { type: "integer" } }, required: ["accountId"] } },
  { name: "aura_vault_next", description: "Cycle immediately to the next Telegram account in the 100+ Account Vault", inputSchema: { type: "object", properties: { group: { type: "string" } } } },
  { name: "aura_vault_prepare_new_slot", description: "Park an active slot into the 0 MB Vault to open an empty slot for logging in another Telegram account remotely", inputSchema: { type: "object", properties: { label: { type: "string" }, group: { type: "string" }, targetSlot: { type: "integer" } } } },
  { name: "aura_vault_note", description: "Update note or group on a Vault account", inputSchema: { type: "object", properties: { accountId: { type: "string" }, note: { type: "string" }, group: { type: "string" } }, required: ["accountId"] } },
  { name: "aura_vault_health", description: "Run All-Account Auto Monitor audit for idle risk, session issues, sync coverage, and storage", inputSchema: { type: "object", properties: {} } },
  { name: "aura_vault_mark_done", description: "Mark a Vault account daily routine done or undone today", inputSchema: { type: "object", properties: { accountId: { type: "string" }, done: { type: "boolean" } }, required: ["accountId"] } },
  { name: "aura_vault_next_undone", description: "Switch directly to the next account not marked Done today", inputSchema: { type: "object", properties: { group: { type: "string" } } } },
  { name: "aura_vault_clean_sleeping", description: "Clean bloated caches and chat DBs on sleeping Vault accounts safely", inputSchema: { type: "object", properties: {} } },
  { name: "aura_vault_batch_group", description: "Move multiple Vault accounts to a target group", inputSchema: { type: "object", properties: { accountIds: { type: "array", items: { type: "string" } }, group: { type: "string" } }, required: ["accountIds", "group"] } },
  { name: "aura_clean_cache", description: "Inspect or run AuraGram Auto-Clean (AI workspace strictly protected)", inputSchema: { type: "object", properties: { cleanNow: { type: "boolean" } } } },
  { name: "aura_cloud_sync", description: "Run real encrypted Firebase Cloud Sync now", inputSchema: { type: "object", properties: {} } },
  { name: "aura_cloud_restore", description: "Restore encrypted Vault accounts & AI settings from Firebase Cloud right now", inputSchema: { type: "object", properties: {} } },
  { name: "workspace_switch", description: "Switch active Aura AI project workspace folder", inputSchema: { type: "object", properties: { name: { type: "string" } }, required: ["name"] } },
  { name: "knowledge_search", description: "Search personal docs, notes, and exported chats inside aura_workspace/knowledge/", inputSchema: { type: "object", properties: { query: { type: "string" } }, required: ["query"] } },
  { name: "image_generate", description: "Generate an AI image using configured flagship API keys (Gemini Nano Banana, OpenAI, OpenRouter, HuggingFace, Fireworks, Together) or Cloudflare Flux 2 Klein 4B default + PNG/JPG format", inputSchema: { type: "object", properties: { prompt: { type: "string" }, provider: { type: "string" }, aspectRatio: { type: "string" }, format: { type: "string" } }, required: ["prompt"] } },
  { name: "shell_exec", description: "Run shell command in AuraGram workspace (or remote Colab/Cloud Shell bridge)", inputSchema: { type: "object", properties: { cmd: { type: "string" }, remote: { type: "boolean" } }, required: ["cmd"] } },
  { name: "file_list", description: "List files in AuraGram AI workspace", inputSchema: { type: "object", properties: { path: { type: "string" } } } },
  { name: "file_read", description: "Read a file inside AuraGram AI workspace (optional startLine/endLine)", inputSchema: { type: "object", properties: { path: { type: "string" }, startLine: { type: "integer" }, endLine: { type: "integer" } }, required: ["path"] } },
  { name: "file_grep", description: "Search text across files in AuraGram AI workspace (skips binary and hidden files)", inputSchema: { type: "object", properties: { query: { type: "string" }, path: { type: "string" }, maxResults: { type: "integer" } }, required: ["query"] } },
  { name: "file_write", description: "Create or overwrite a file in AuraGram AI workspace", inputSchema: { type: "object", properties: { path: { type: "string" }, content: { type: "string" } }, required: ["path", "content"] } },
  { name: "file_edit", description: "Replace target text inside a workspace file (records 1-tap Undo snapshot)", inputSchema: { type: "object", properties: { path: { type: "string" }, target: { type: "string" }, replacement: { type: "string" } }, required: ["path", "target", "replacement"] } },
  { name: "file_delete", description: "Delete a file in AuraGram AI workspace", inputSchema: { type: "object", properties: { path: { type: "string" } }, required: ["path"] } },
  { name: "file_undo", description: "Undo the last workspace file edit", inputSchema: { type: "object", properties: {} } },
  { name: "preview_open", description: "Verify and prepare a built HTML/SVG Mini App for Live Preview Studio", inputSchema: { type: "object", properties: { path: { type: "string" } }, required: ["path"] } },
  { name: "web_search", description: "Run free live web search from AuraGram", inputSchema: { type: "object", properties: { query: { type: "string" } }, required: ["query"] } },
  { name: "web_fetch", description: "Fetch and extract clean text or Markdown (Jina Reader / Cloud Browser Rendering) from a URL", inputSchema: { type: "object", properties: { url: { type: "string" }, reader: { type: "boolean" } }, required: ["url"] } },
  { name: "youtube_research", description: "Search YouTube natively or inspect video stats, description & full transcript (zero API key)", inputSchema: { type: "object", properties: { urlOrQuery: { type: "string" } }, required: ["urlOrQuery"] } },
  { name: "research_papers", description: "Search scientific papers and abstracts on arXiv & PubMed", inputSchema: { type: "object", properties: { query: { type: "string" }, source: { type: "string" } }, required: ["query"] } },
  { name: "crypto_prices", description: "Get live USD crypto & TON prices with 24h change via CoinGecko", inputSchema: { type: "object", properties: { coins: { type: "string" } }, required: ["coins"] } },
  { name: "weather_forecast", description: "Get current weather and 3-day forecast via Open-Meteo", inputSchema: { type: "object", properties: { city: { type: "string" } }, required: ["city"] } },
  { name: "github_public", description: "Search public GitHub repositories or inspect stars and latest releases", inputSchema: { type: "object", properties: { query: { type: "string" }, repo: { type: "string" } } } },
  { name: "app_open", description: "Open YouTube, Chrome, Colab, Cloud Shell, Drive, or any URL on the phone", inputSchema: { type: "object", properties: { target: { type: "string" }, queryOrUrl: { type: "string" } }, required: ["target"] } },
  { name: "memory_read", description: "Read active workspace MEMORY.md and global USER.md", inputSchema: { type: "object", properties: {} } },
  { name: "memory_save", description: "Append a persistent memory note to MEMORY.md or USER.md", inputSchema: { type: "object", properties: { note: { type: "string" }, file: { type: "string" } }, required: ["note"] } },
  { name: "memory_forget", description: "Remove matching notes from Hermes memory", inputSchema: { type: "object", properties: { keyword: { type: "string" } }, required: ["keyword"] } },
  { name: "skill_list", description: "List installed Hermes Markdown skills", inputSchema: { type: "object", properties: {} } },
  { name: "skill_read", description: "Read a Hermes skill file", inputSchema: { type: "object", properties: { name: { type: "string" } }, required: ["name"] } },
  { name: "skill_save", description: "Create or update a Hermes skill file", inputSchema: { type: "object", properties: { name: { type: "string" }, content: { type: "string" } }, required: ["name", "content"] } },
  { name: "skill_delete", description: "Delete a Hermes skill file", inputSchema: { type: "object", properties: { name: { type: "string" } }, required: ["name"] } },
  { name: "loop_list", description: "List saved /loop automations", inputSchema: { type: "object", properties: {} } },
  { name: "loop_create", description: "Create a repeating /loop automation", inputSchema: { type: "object", properties: { prompt: { type: "string" }, name: { type: "string" }, intervalMinutes: { type: "integer" }, workspace: { type: "string" }, notifyOnComplete: { type: "boolean" } }, required: ["prompt"] } },
  { name: "loop_run", description: "Execute a saved /loop automation immediately", inputSchema: { type: "object", properties: { id: { type: "string" } } } },
  { name: "loop_delete", description: "Delete a /loop automation by id", inputSchema: { type: "object", properties: { id: { type: "string" } }, required: ["id"] } },
  { name: "mcp_call", description: "Invoke a tool on an external MCP server registered in AuraGram", inputSchema: { type: "object", properties: { server: { type: "string" }, tool: { type: "string" }, args: { type: "object" } }, required: ["server", "tool"] } },
  { name: "plugin_call", description: "Invoke a custom HTTP plugin registered in AuraGram", inputSchema: { type: "object", properties: { name: { type: "string" }, args: { type: "object" }, input: { type: "string" } }, required: ["name"] } },
  { name: "aura_routine_list", description: "List saved Daily Bot Routine Mini Apps and today's completion status", inputSchema: { type: "object", properties: { accountId: { type: "string" } } } },
  { name: "aura_routine_manage", description: "Add, remove, mark_done, or reset_today (reset) Daily Bot Routine", inputSchema: { type: "object", properties: { action: { type: "string" }, title: { type: "string" }, url: { type: "string" }, accountId: { type: "string" } }, required: ["action"] } },
  { name: "aura_routine_run", description: "Launch the next undone (or specific) Daily Routine Mini App and mark it done today", inputSchema: { type: "object", properties: { accountId: { type: "string" }, url: { type: "string" }, resetToday: { type: "boolean" } } } },
  { name: "aura_vault_export_csv", description: "Export multi-account Fleet Summary CSV (metadata only, zero secrets)", inputSchema: { type: "object", properties: {} } },
  { name: "aura_workspace_backup", description: "Export AI Workspace ZIP or run encrypted Workspace Cloud Backup/Restore", inputSchema: { type: "object", properties: { action: { type: "string" } }, required: ["action"] } },
  { name: "aura_transcribe_audio", description: "Transcribe a workspace audio/voice file to text via Offline TinyASR (when pack installed), Groq, or free Cloudflare Whisper", inputSchema: { type: "object", properties: { path: { type: "string" }, language: { type: "string" } }, required: ["path"] } },
  { name: "aura_notify_push", description: "Send a free instant push notification to all subscribed devices via ntfy.sh", inputSchema: { type: "object", properties: { message: { type: "string" }, title: { type: "string" }, topic: { type: "string" }, priority: { type: "string" } }, required: ["message"] } },
  { name: "cloud_sandbox_run", description: "Execute Python or shell code in a free cloud sandbox (auto, node, colab, cloud_shell, modal, e2b, onlinecompiler, or bridge)", inputSchema: { type: "object", properties: { code: { type: "string" }, language: { type: "string" }, provider: { type: "string" } }, required: ["code"] } },
  { name: "aura_saved_backup", description: "Encrypt and back up (or restore) AI keys, MCPs, skills, memory, and settings to/from Telegram Saved Messages", inputSchema: { type: "object", properties: { action: { type: "string" }, passphrase: { type: "string" } }, required: ["action"] } },
  { name: "doc_to_markdown", description: "Extract clean Markdown text from PDF, Word (.docx), Excel (.xlsx), PPTX, CSV, HTML, or image files via Cloudflare AI", inputSchema: { type: "object", properties: { path: { type: "string" } }, required: ["path"] } },
  { name: "aura_text_to_speech", description: "Convert text to natural MP3 AI voice via Cloudflare Deepgram Aura-2 and save to workspace", inputSchema: { type: "object", properties: { text: { type: "string" }, voice: { type: "string" }, lang: { type: "string" } }, required: ["text"] } },
  { name: "site_publish", description: "Publish an HTML Mini App or website to a live HTTPS Cloudflare URL (auragram-hub)", inputSchema: { type: "object", properties: { path: { type: "string" }, html: { type: "string" }, title: { type: "string" }, slug: { type: "string" } } } },
  { name: "site_list", description: "List live published websites hosted from this AuraGram device", inputSchema: { type: "object", properties: {} } },
  { name: "site_delete", description: "Delete a live published site by slug", inputSchema: { type: "object", properties: { slug: { type: "string" } }, required: ["slug"] } },
  { name: "cloud_cron_create", description: "Create a 24/7 cloud cron automation (url_watch, crypto_alert, ai_digest) running even when phone is OFF", inputSchema: { type: "object", properties: { name: { type: "string" }, type: { type: "string" }, target: { type: "string" }, condition: { type: "string" }, ntfyTopic: { type: "string" }, intervalMinutes: { type: "integer" } }, required: ["name", "type", "target"] } },
  { name: "cloud_cron_list", description: "List 24/7 Cloudflare cloud cron automations on this device", inputSchema: { type: "object", properties: {} } },
  { name: "cloud_cron_delete", description: "Delete a 24/7 cloud cron automation by id", inputSchema: { type: "object", properties: { id: { type: "string" } }, required: ["id"] } },
  { name: "cloud_cron_run", description: "Trigger a 24/7 cloud cron automation immediately", inputSchema: { type: "object", properties: { id: { type: "string" } }, required: ["id"] } },
  { name: "currency_convert", description: "Convert live currency rates across 160+ currencies (USD, BDT, EUR, etc.) zero-key", inputSchema: { type: "object", properties: { amount: { type: "number" }, from: { type: "string" }, to: { type: "string" } }, required: ["from", "to"] } },
  { name: "wikipedia_search", description: "Search Wikipedia articles and summaries in any language zero-key", inputSchema: { type: "object", properties: { query: { type: "string" }, lang: { type: "string" } }, required: ["query"] } },
  { name: "chart_generate", description: "Generate a clean PNG data chart (bar/line/pie/doughnut) into workspace + Live Preview", inputSchema: { type: "object", properties: { chartJson: { type: "object" }, type: { type: "string" }, title: { type: "string" }, labels: { type: "array", items: { type: "string" } }, values: { type: "array", items: { type: "number" } }, datasetLabel: { type: "string" } } } },
  { name: "qr_generate", description: "Generate a crisp offline PNG QR code into workspace + Live Preview", inputSchema: { type: "object", properties: { content: { type: "string" }, filename: { type: "string" }, size: { type: "integer" } }, required: ["content"] } },
  { name: "mcp_list", description: "List installed MCP connectors, or inspect all tools and schemas on a specific server", inputSchema: { type: "object", properties: { server: { type: "string" }, query: { type: "string" } } } },
  { name: "mcp_search", description: "Search 48 curated official MCP connectors and the live Official MCP Registry (HTTP & SSE)", inputSchema: { type: "object", properties: { query: { type: "string" }, source: { type: "string" } } } },
  { name: "mcp_connect", description: "Connect an MCP server by URL, catalog name, or pasted mcpServers/VS Code/OpenCode JSON or CLI command", inputSchema: { type: "object", properties: { name: { type: "string" }, url: { type: "string" }, configJson: { type: "string" }, authToken: { type: "string" }, headerName: { type: "string" }, headers: { type: "object" }, transport: { type: "string" } } } },
  { name: "mcp_manage", description: "Enable, disable, refresh, or remove an installed MCP connector", inputSchema: { type: "object", properties: { action: { type: "string" }, server: { type: "string" } }, required: ["action", "server"] } },
  { name: "mcp_list_resources", description: "List available resources exposed by an external MCP connector", inputSchema: { type: "object", properties: { server: { type: "string" } }, required: ["server"] } },
  { name: "mcp_read_resource", description: "Read a resource URI from an external MCP connector", inputSchema: { type: "object", properties: { server: { type: "string" }, uri: { type: "string" } }, required: ["server", "uri"] } },
  { name: "mcp_list_prompts", description: "List prompt templates exposed by an external MCP connector", inputSchema: { type: "object", properties: { server: { type: "string" } }, required: ["server"] } },
  { name: "mcp_get_prompt", description: "Expand a prompt template on an external MCP connector", inputSchema: { type: "object", properties: { server: { type: "string" }, name: { type: "string" }, args: { type: "object" } }, required: ["server", "name"] } },
  { name: "cloud_browser_open", description: "Open a URL in Aura Cloud Browser (Built-in Phone Browser, Free Cloud Node Chrome on Colab/Cloud Shell/VPS, or Kernel/Steel/Hyperbrowser) with live chat card & Take over / Hand back", inputSchema: { type: "object", properties: { url: { type: "string" }, engine: { type: "string" }, status: { type: "string" }, openUi: { type: "boolean" } }, required: ["url"] } },
  { name: "cloud_browser_action", description: "Control active Aura Cloud Browser (inspect, click, type, scroll, back, reload, eval_js, wait_for_human, close)", inputSchema: { type: "object", properties: { action: { type: "string" }, selector: { type: "string" }, text: { type: "string" }, direction: { type: "string" }, script: { type: "string" }, prompt: { type: "string" }, submit: { type: "boolean" }, timeoutSeconds: { type: "integer" } }, required: ["action"] } },
  { name: "cloud_browser_screenshot", description: "Capture desktop or mobile PNG screenshot via Compute Node Chromium, On-Device Chromium (unlimited), or Cloudflare backup", inputSchema: { type: "object", properties: { url: { type: "string" }, fullPage: { type: "boolean" }, width: { type: "integer" }, height: { type: "integer" }, engine: { type: "string" } } } },
  { name: "cloud_browser_pdf", description: "Render a webpage URL or HTML into a downloadable PDF via Compute Node Chromium, On-Device Chromium (unlimited), or Cloudflare backup", inputSchema: { type: "object", properties: { url: { type: "string" }, html: { type: "string" }, landscape: { type: "boolean" }, engine: { type: "string" } } } },
  { name: "cloud_browser_extract", description: "Extract structured data from JS-heavy pages via Compute Node Chromium, On-Device Chromium (unlimited), or Cloudflare backup (scrape, links, json, content, markdown)", inputSchema: { type: "object", properties: { url: { type: "string" }, mode: { type: "string" }, selectors: { type: "array", items: { type: "string" } }, prompt: { type: "string" }, engine: { type: "string" } }, required: ["url"] } },
  { name: "cloud_browser_session", description: "Manage real Cloud Chrome sessions (start, status, stop, providers) on Free Cloud Nodes (Colab/Cloud Shell/VPS), Kernel, Steel.dev, or Hyperbrowser", inputSchema: { type: "object", properties: { action: { type: "string" }, provider: { type: "string" } }, required: ["action"] } },
  { name: "cloud_browser_profile", description: "Manage isolated Cloud Browser login profiles (list, create, switch, delete) for separate Google/Drive/site sessions", inputSchema: { type: "object", properties: { action: { type: "string" }, name: { type: "string" } }, required: ["action"] } },
  { name: "workflow_manage", description: "Manage 1-tap AI Workflow recipes (list, create, run, delete)", inputSchema: { type: "object", properties: { action: { type: "string" }, name: { type: "string" }, description: { type: "string" }, prompt: { type: "string" }, input: { type: "string" } }, required: ["action"] } },
  { name: "trigger_manage", description: "Manage smart incoming Telegram message trigger rules (list, create, toggle, delete, logs, clear_logs)", inputSchema: { type: "object", properties: { action: { type: "string" }, name: { type: "string" }, chatFilter: { type: "string" }, keywordFilter: { type: "string" }, actionType: { type: "string" }, instruction: { type: "string" }, cooldownSec: { type: "integer" }, enabled: { type: "boolean" } }, required: ["action"] } },
  { name: "vps_list", description: "List saved VPS / Instabox SSH servers and default AI VM status", inputSchema: { type: "object", properties: {} } },
  { name: "vps_exec", description: "Execute a Linux command on a saved VPS / Instabox over SSH2 and stream output to Aura Terminal", inputSchema: { type: "object", properties: { command: { type: "string" }, server: { type: "string" }, timeoutSeconds: { type: "integer" } }, required: ["command"] } },
  { name: "vps_upload", description: "Upload a file from aura_workspace/ to a saved VPS / Instabox via SFTP", inputSchema: { type: "object", properties: { localPath: { type: "string" }, remotePath: { type: "string" }, server: { type: "string" } }, required: ["localPath", "remotePath"] } },
  { name: "vps_download", description: "Download a file from a saved VPS / Instabox into aura_workspace/ via SFTP", inputSchema: { type: "object", properties: { remotePath: { type: "string" }, localPath: { type: "string" }, server: { type: "string" } }, required: ["remotePath", "localPath"] } },
  { name: "node_list", description: "List online Cloud Compute Nodes (Google Colab GPU, Cloud Shell, Kaggle, Codespaces, VPS) or get 1-line connect command", inputSchema: { type: "object", properties: {} } },
  { name: "node_exec", description: "Run a Linux shell command on an online Cloud Compute Node (Colab, Cloud Shell, Kaggle, VPS) and stream output to Aura Terminal", inputSchema: { type: "object", properties: { command: { type: "string" }, node: { type: "string" }, timeoutSeconds: { type: "integer" } }, required: ["command"] } },
  { name: "node_python", description: "Run a Python script (including GPU/ML/FFmpeg) on an online Cloud Compute Node (Colab, Cloud Shell, Kaggle, VPS)", inputSchema: { type: "object", properties: { code: { type: "string" }, node: { type: "string" }, timeoutSeconds: { type: "integer" } }, required: ["code"] } },
  { name: "node_upload", description: "Upload a workspace file (<= 6 MB) to an online Cloud Compute Node", inputSchema: { type: "object", properties: { localPath: { type: "string" }, remotePath: { type: "string" }, node: { type: "string" } }, required: ["localPath", "remotePath"] } },
  { name: "node_download", description: "Download a file (<= 6 MB) from an online Cloud Compute Node into aura_workspace/", inputSchema: { type: "object", properties: { remotePath: { type: "string" }, localPath: { type: "string" }, node: { type: "string" } }, required: ["remotePath", "localPath"] } },
  { name: "phone_ui_tree", description: "Read visible UI elements and active app on Android via opt-in Accessibility Phone Agent (password fields redacted)", inputSchema: { type: "object", properties: { maxNodes: { type: "integer" } } } },
  { name: "phone_tap", description: "Tap a button by visible text or screen (x, y) coordinates via opt-in Android Phone Agent (honors sensitive-screen approval)", inputSchema: { type: "object", properties: { text: { type: "string" }, x: { type: "integer" }, y: { type: "integer" } } } },
  { name: "phone_type", description: "Type text into a focused or labeled field on Android via opt-in Phone Agent", inputSchema: { type: "object", properties: { text: { type: "string" }, target: { type: "string" } }, required: ["text"] } },
  { name: "phone_swipe", description: "Swipe or scroll on Android screen (direction: up, down, left, right, or explicit x1/y1/x2/y2)", inputSchema: { type: "object", properties: { direction: { type: "string" }, x1: { type: "integer" }, y1: { type: "integer" }, x2: { type: "integer" }, y2: { type: "integer" }, durationMs: { type: "integer" } } } },
  { name: "phone_key", description: "Press Android global key/action (back, home, recents, notifications, quick_settings)", inputSchema: { type: "object", properties: { key: { type: "string" } }, required: ["key"] } },
  { name: "phone_open_app", description: "Launch an installed Android app by app name or package ID", inputSchema: { type: "object", properties: { app: { type: "string" } }, required: ["app"] } }
];

const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, Authorization, Accept, Mcp-Session-Id, MCP-Protocol-Version",
  "Access-Control-Expose-Headers": "Mcp-Session-Id, MCP-Protocol-Version"
};

let schemaInitialized = false;
let lastPurgeMs = 0;

const MAX_AI_BODY_BYTES = 7_500_000;
const aiRateBuckets = new Map();
let lastAiPruneAt = 0;

function jsonResp(obj, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", ...CORS, ...extraHeaders }
  });
}

async function sha256Hex(str) {
  const buf = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(str));
  return [...new Uint8Array(buf)].map(b => b.toString(16).padStart(2, "0")).join("");
}

const FREE_MODELS_LIST = [
  "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
  "@cf/google/gemma-4-26b-a4b-it",
  "@cf/qwen/qwen3.8-27b",
  "@cf/openai/gpt-oss-120b",
  "@cf/meta/llama-4-scout-17b-16e-instruct",
  "@cf/zai-org/glm-4.7-flash",
  "@cf/qwen/qwen2.5-coder-32b-instruct",
  "@cf/mistralai/mistral-small-3.1-24b-instruct",
  "@cf/openai/gpt-oss-20b",
  "@cf/meta/llama-3.1-8b-instruct-fast"
];

const ALLOWED_AI_MODELS = new Set(FREE_MODELS_LIST);

const DEPRECATED_MODEL_ALIASES = {
  "@cf/deepseek-ai/deepseek-r1-distill-qwen-32b": "@cf/openai/gpt-oss-120b",
  "@cf/qwen/qwq-32b": "@cf/zai-org/glm-4.7-flash",
  "@cf/google/gemma-3-12b-it": "@cf/meta/llama-4-scout-17b-16e-instruct"
};

const VISION_MODELS = new Set([
  "@cf/google/gemma-4-26b-a4b-it",
  "@cf/qwen/qwen3.8-27b",
  "@cf/meta/llama-4-scout-17b-16e-instruct",
  "@cf/mistralai/mistral-small-3.1-24b-instruct"
]);

const REASONING_MODELS = new Set([
  "@cf/google/gemma-4-26b-a4b-it",
  "@cf/qwen/qwen3.8-27b",
  "@cf/openai/gpt-oss-120b",
  "@cf/zai-org/glm-4.7-flash",
  "@cf/openai/gpt-oss-20b"
]);

const ALLOWED_IMAGE_MODELS = new Set([
  "@cf/black-forest-labs/flux-1-schnell",
  "@cf/black-forest-labs/flux-2-klein-4b"
]);

function touchAiBucket(k, arr) {
  aiRateBuckets.delete(k);
  aiRateBuckets.set(k, arr);
}

function pruneAiBuckets(now, force = false) {
  const cutoff = now - 60_000;
  if ((force || now - lastAiPruneAt >= 15_000) && aiRateBuckets.size > 128) {
    lastAiPruneAt = now;
    for (const [k, arr] of aiRateBuckets.entries()) {
      const fresh = arr.filter(t => t > cutoff);
      if (fresh.length === 0) aiRateBuckets.delete(k);
      else if (fresh.length !== arr.length) aiRateBuckets.set(k, fresh);
    }
  }
  if (aiRateBuckets.size > 4000 && !force) pruneAiBuckets(now, true);
  while (aiRateBuckets.size > 4000) {
    const oldest = aiRateBuckets.keys().next().value;
    if (oldest === undefined) break;
    aiRateBuckets.delete(oldest);
  }
}

function checkAiRateLimit(bucket, tokenHash, ipHash, maxPerMin) {
  const now = Date.now();
  const cutoff = now - 60_000;
  pruneAiBuckets(now);
  const k = bucket + ":" + tokenHash;
  const arr = (aiRateBuckets.get(k) || []).filter(t => t > cutoff);
  if (arr.length >= maxPerMin) {
    touchAiBucket(k, arr);
    return { allowed: false, scope: "token", retryAfterSec: Math.max(1, Math.ceil((arr[0] + 60_000 - now) / 1000)) };
  }
  const ipMax = maxPerMin * 4;
  const ipKey = ipHash && ipHash !== "unknown" ? (bucket + ":ip:" + ipHash) : null;
  const ipArr = ipKey ? (aiRateBuckets.get(ipKey) || []).filter(t => t > cutoff) : null;
  if (ipKey && ipArr.length >= ipMax) {
    touchAiBucket(ipKey, ipArr);
    return { allowed: false, scope: "ip", retryAfterSec: Math.max(1, Math.ceil((ipArr[0] + 60_000 - now) / 1000)) };
  }
  arr.push(now);
  touchAiBucket(k, arr);
  if (ipKey) {
    ipArr.push(now);
    touchAiBucket(ipKey, ipArr);
  }
  return { allowed: true, scope: "ok", retryAfterSec: 0 };
}

async function getIpHash(request) {
  const ip = (request.headers.get("CF-Connecting-IP") || "").trim();
  if (!ip) return "unknown";
  return (await sha256Hex("auragram_mcp_ip_v1:" + ip)).slice(0, 24);
}

async function readBoundedJson(request, maxBytes, allowArray = false) {
  const clHdr = request.headers.get("Content-Length");
  if (clHdr !== null) {
    const cl = Number(clHdr);
    if (Number.isFinite(cl) && cl > maxBytes) return { ok: false, status: 413, error: "Payload too large" };
  }
  let rawText;
  try {
    if (request.body && typeof request.body.getReader === "function") {
      const reader = request.body.getReader();
      const chunks = [];
      let total = 0;
      while (true) {
        const { value, done } = await reader.read();
        if (done) break;
        if (!value) continue;
        total += value.byteLength;
        if (total > maxBytes) {
          try { await reader.cancel(); } catch (_) {}
          return { ok: false, status: 413, error: "Payload too large" };
        }
        chunks.push(value);
      }
      const joined = new Uint8Array(total);
      let off = 0;
      for (const c of chunks) {
        joined.set(c, off);
        off += c.byteLength;
      }
      rawText = new TextDecoder("utf-8", { fatal: false }).decode(joined);
    } else {
      rawText = await request.text();
      if (new TextEncoder().encode(rawText).byteLength > maxBytes) {
        return { ok: false, status: 413, error: "Payload too large" };
      }
    }
  } catch (_) {
    return { ok: false, status: 400, error: "Failed to read request body", parseErr: true };
  }
  let parsed;
  try {
    parsed = JSON.parse(rawText);
  } catch (_) {
    return { ok: false, status: 400, error: "Parse error", parseErr: true };
  }
  if (!parsed || typeof parsed !== "object" || (!allowArray && Array.isArray(parsed))) {
    return { ok: false, status: 400, error: "Invalid JSON body" };
  }
  return { ok: true, data: parsed };
}

function messagesHaveMedia(messages) {
  if (!Array.isArray(messages)) return false;
  for (const m of messages) {
    if (m && Array.isArray(m.content) && m.content.some(p => p && (p.type === "image_url" || p.image_url))) {
      return true;
    }
  }
  return false;
}

async function normalizeBinaryOutput(res) {
  if (!res) return null;
  if (res instanceof Response) {
    if (!res.ok) {
      const errBody = await res.text().catch(() => "");
      throw new Error("Upstream HTTP " + res.status + ": " + errBody.slice(0, 180));
    }
    return new Uint8Array(await res.arrayBuffer());
  }
  if (res instanceof ReadableStream) return new Uint8Array(await new Response(res).arrayBuffer());
  if (res instanceof ArrayBuffer) return new Uint8Array(res);
  if (ArrayBuffer.isView(res)) return new Uint8Array(res.buffer, res.byteOffset, res.byteLength);
  return null;
}

function encodeBytesToBase64(bytes) {
  let bin = "";
  for (let i = 0; i < bytes.length; i += 8192) {
    bin += String.fromCharCode(...bytes.subarray(i, Math.min(bytes.length, i + 8192)));
  }
  return btoa(bin);
}

async function ensureD1(env) {
  if (!env.DB) {
    throw new Error("D1 database binding (DB) not enabled on this Worker.");
  }
  await ensureSchemaOnce(env.DB);
}

function isToolErrorText(out) {
  if (!out) return false;
  return out.startsWith("ERROR")
    || out.startsWith("Error:")
    || out.startsWith("Blocked:")
    || out.startsWith("TELEGRAM_ERROR")
    || out.startsWith("Unknown tool:")
    || out.startsWith("MCP_ERROR:")
    || out.startsWith("Tool '")
    || out.startsWith("Timed out")
    || out.startsWith("JS_ERROR:")
    || out.startsWith("TIMEOUT:")
    || out.startsWith("NOT_FOUND:")
    || out.startsWith("Unsupported ")
    || out.startsWith("Failed to ")
    || out.startsWith("Workspace backup failed:")
    || out.startsWith("Write failed:")
    || out.startsWith("Edit failed:")
    || out.startsWith("Delete failed:")
    || out.startsWith("Undo failed:")
    || out.startsWith("YouTube lookup failed:")
    || out.startsWith("Could not open app/URL:")
    || out.startsWith("Export failed:")
    || out.startsWith("File not found:")
    || out.startsWith("Preview file not found:")
    || out.startsWith("Not signed in to AuraGram Cloud.")
    || out.startsWith("Invalid or empty URL.")
    || out.startsWith("Loop not found:")
    || out.startsWith("Directory not found:")
    || out.startsWith("Directory or file not found:")
    || out.startsWith("Not found:")
    || out.startsWith("Refused:")
    || out.startsWith("Account not found in Vault:")
    || out.startsWith("Blocked by ")
    || out.startsWith("Unknown mode '")
    || out.startsWith("Target snippet not found in ")
    || out.startsWith("File too large for in-place edit")
    || out.startsWith("Empty URL.")
    || out.startsWith("Empty command.")
    || out.startsWith("Empty query.")
    || out.startsWith("Empty memory note.")
    || out.startsWith("Empty note.")
    || out.startsWith("Web search unavailable")
    || out.startsWith("City not found:")
    || out.startsWith("Invalid GitHub repository format")
    || out.startsWith("JS_BRIDGE_ERR:")
    || out.startsWith("INVALID_SELECTOR:")
    || out.startsWith("USER_IN_CONTROL:")
    || out.startsWith("Plugin error:")
    || out.startsWith("Custom plugin not found:")
    || out.startsWith("Shell error:")
    || out.startsWith("Fetch failed:")
    || out.startsWith("Transcription failed:")
    || out.startsWith("Push failed")
    || out.startsWith("Sandbox failed")
    || out.startsWith("Saved backup failed:")
    || out.startsWith("Remote bridge ")
    || out.startsWith("APPROVAL_REQUIRED_OR_DENIED:")
    || out.startsWith("PAUSED_USER_IN_CONTROL:")
    || out.startsWith("CANCELLED:")
    || out.startsWith("Cancelled")
    || out.startsWith("Interrupted ")
    || out.startsWith("[Command stopped]")
    || out.startsWith("[Timed out]")
    || out.endsWith("[Command stopped]")
    || out.endsWith("[Timed out]")
    || out.endsWith(" cancelled]");
}

async function getTokenHash(request) {
  const auth = request.headers.get("Authorization") || "";
  const bearerMatch = auth.match(/^Bearer\s+(.+)$/i);
  const raw = bearerMatch ? bearerMatch[1].trim() : "";
  if (!raw || raw.length < 12) return null;
  return await sha256Hex("auragram_mcp_v1:" + raw);
}

async function ensureSchemaOnce(db) {
  if (schemaInitialized) return;
  await db.batch([
    db.prepare(`CREATE TABLE IF NOT EXISTS commands (
      id TEXT PRIMARY KEY,
      token_hash TEXT NOT NULL,
      tool TEXT NOT NULL,
      args_json TEXT NOT NULL,
      status TEXT NOT NULL DEFAULT 'pending',
      result_text TEXT,
      created_ms INTEGER NOT NULL,
      updated_ms INTEGER NOT NULL
    )`),
    db.prepare(`CREATE INDEX IF NOT EXISTS idx_cmd_tok_status ON commands(token_hash, status)`),
    db.prepare(`CREATE TABLE IF NOT EXISTS heartbeats (
      token_hash TEXT PRIMARY KEY,
      last_seen_ms INTEGER NOT NULL,
      device_info TEXT
    )`)
  ]);
  schemaInitialized = true;
}

function sleep(ms, signal) {
  if (signal && signal.aborted) return Promise.resolve();
  return new Promise(resolve => {
    let settled = false;
    let timer = null;
    const onAbort = () => finish();
    const finish = () => {
      if (settled) return;
      settled = true;
      if (timer !== null) clearTimeout(timer);
      if (signal) signal.removeEventListener("abort", onAbort);
      resolve();
    };
    timer = setTimeout(finish, ms);
    if (signal) signal.addEventListener("abort", onAbort, { once: true });
  });
}

async function cleanupOldRows(db, now) {
  await db.batch([
    db.prepare(`DELETE FROM commands WHERE created_ms < ?`).bind(now - 300000),
    db.prepare(`DELETE FROM commands WHERE status = 'done' AND updated_ms < ?`).bind(now - 300000),
    db.prepare(`DELETE FROM heartbeats WHERE last_seen_ms < ?`).bind(now - 30 * 86400000),
    db.prepare(`UPDATE commands SET status = 'done', result_text = 'Timed out waiting for AuraGram phone response (stale running task).', updated_ms = ? WHERE status = 'running' AND updated_ms < ?`).bind(now, now - 65000)
  ]);
}

async function claimPendingCommands(db, tokenHash, now) {
  const rows = await db.prepare(
    `SELECT id, tool, args_json FROM commands WHERE token_hash = ? AND status = 'pending' ORDER BY created_ms ASC LIMIT 5`
  ).bind(tokenHash).all();
  const cmds = rows.results || [];
  const claimed = [];
  for (const c of cmds) {
    const upd = await db.prepare(
      `UPDATE commands SET status = 'running', updated_ms = ? WHERE id = ? AND status = 'pending'`
    ).bind(now, c.id).run();
    if (upd && upd.meta && upd.meta.changes > 0) {
      claimed.push(c);
    }
  }
  return claimed;
}

async function handlePhonePoll(request, env, url, tokenHash) {
  if (!env.DB) return jsonResp({ error: "D1 database binding not available" }, 503);
  if (request.signal && request.signal.aborted) {
    return new Response(null, { status: 499 });
  }
  const rawDevice = url.searchParams.get("device") || "AuraGram Android";
  const deviceId = (url.searchParams.get("deviceId") || "").trim().slice(0, 24);
  const sessionId = (url.searchParams.get("sessionId") || "").trim().replace(/[^A-Za-z0-9_-]/g, "").slice(0, 32);
  let deviceLabel = deviceId ? (rawDevice.slice(0, 48) + " [" + deviceId + "]") : rawDevice.slice(0, 64);
  if (sessionId) deviceLabel += " {sid:" + sessionId + "}";
  const writeHb = url.searchParams.get("hb") !== "0";
  const waitSec = Math.min(20, Math.max(0, Number(url.searchParams.get("wait")) || 0));
  const now = Date.now();

  if (writeHb) {
    await env.DB.prepare(
      `INSERT INTO heartbeats (token_hash, last_seen_ms, device_info) VALUES (?, ?, ?)
       ON CONFLICT(token_hash) DO UPDATE SET last_seen_ms = excluded.last_seen_ms, device_info = excluded.device_info`
    ).bind(tokenHash, now, deviceLabel).run();
  }

  if (now - lastPurgeMs > 60000) {
    lastPurgeMs = now;
    await cleanupOldRows(env.DB, now);
  }

  if (request.signal && request.signal.aborted) {
    return new Response(null, { status: 499 });
  }
  let claimed = await claimPendingCommands(env.DB, tokenHash, now);
  if (claimed.length === 0 && waitSec > 0 && !(request.signal && request.signal.aborted)) {
    const deadline = now + waitSec * 1000;
    const pollSteps = [600, 1000, 1500, 2000, 2500];
    let step = 0;
    while (Date.now() < deadline && !(request.signal && request.signal.aborted)) {
      const waitMs = Math.min(step < pollSteps.length ? pollSteps[step++] : 3000, Math.max(150, deadline - Date.now()));
      await sleep(waitMs, request.signal);
      if (request.signal && request.signal.aborted) {
        return new Response(null, { status: 499 });
      }
      claimed = await claimPendingCommands(env.DB, tokenHash, Date.now());
      if (claimed.length > 0) break;
    }
  }
  return jsonResp({ ok: true, commands: claimed, serverTimeMs: Date.now() });
}

// ---- SQLite Durable Object Instant WebSocket Relay ----
export class McpRelayDO extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.pending = new Map();
    if (typeof this.ctx.setWebSocketAutoResponse === "function") {
      this.ctx.setWebSocketAutoResponse(
        new WebSocketRequestResponsePair('{"type":"ping"}', '{"type":"pong"}')
      );
    }
  }

  getOpenSockets() {
    return this.ctx.getWebSockets().filter(s => s.readyState === WebSocket.OPEN);
  }

  async fetch(request) {
    const url = new URL(request.url);
    const path = url.pathname;

    if (path === "/ws") {
      if ((request.headers.get("Upgrade") || "").toLowerCase() !== "websocket") {
        return new Response("Expected Upgrade: websocket", { status: 426 });
      }
      const rawDevice = url.searchParams.get("device") || "AuraGram Android";
      const deviceId = (url.searchParams.get("deviceId") || "").trim().slice(0, 24);
      const sessionId = (url.searchParams.get("sessionId") || "").trim().replace(/[^A-Za-z0-9_-]/g, "").slice(0, 32);
      const tag = deviceId || "default";
      const deviceLabel = deviceId ? (rawDevice.slice(0, 48) + " [" + deviceId + "]") : rawDevice.slice(0, 64);

      for (const oldWs of this.ctx.getWebSockets(tag)) {
        try { oldWs.close(1000, "Replaced by newer connection"); } catch (_) {}
        this.gracePendingForSocket(oldWs, "Replaced by newer connection");
      }

      const openNow = this.getOpenSockets();
      while (openNow.length >= 8) {
        const oldest = openNow.shift();
        if (!oldest) break;
        try { oldest.close(1000, "Socket cap reached"); } catch (_) {}
        this.gracePendingForSocket(oldest, "Closed by socket limit");
      }

      const pair = new WebSocketPair();
      const [client, server] = Object.values(pair);
      this.ctx.acceptWebSocket(server, [tag]);
      server.serializeAttachment({ device: deviceLabel, deviceId, sessionId, connectedAt: Date.now() });
      if (sessionId) {
        for (const entry of this.pending.values()) {
          if (entry.ws === null && entry.sessionId === sessionId) {
            entry.ws = server;
            if (entry.graceTimer) {
              clearTimeout(entry.graceTimer);
              entry.graceTimer = null;
            }
          }
        }
      }
      return new Response(null, { status: 101, webSocket: client });
    }

    if (path === "/status") {
      const sockets = this.getOpenSockets();
      let device = null;
      let connectedAt = null;
      if (sockets.length > 0) {
        try {
          const att = sockets[sockets.length - 1].deserializeAttachment();
          if (att) {
            device = att.device || null;
            connectedAt = att.connectedAt || null;
          }
        } catch (_) {}
      }
      return jsonResp({ wsCount: sockets.length, device, connectedAt });
    }

    if (path === "/offline") {
      const body = await request.json().catch(() => ({}));
      const connectedBeforeMs = Number(body && body.connectedBeforeMs) || 0;
      const sessionId = String((body && body.sessionId) || "").trim().replace(/[^A-Za-z0-9_-]/g, "").slice(0, 32);
      for (const ws of this.ctx.getWebSockets()) {
        let att = null;
        try { att = ws.deserializeAttachment(); } catch (_) {}
        if (sessionId) {
          if (att && att.sessionId && att.sessionId !== sessionId) continue;
        } else if (connectedBeforeMs > 0) {
          if (att && att.connectedAt && att.connectedAt > connectedBeforeMs) continue;
        }
        try { ws.close(1000, "Phone went offline"); } catch (_) {}
        this.rejectPendingForSocket(ws, "AuraGram phone went offline.", sessionId);
      }
      // Also cancel already-graced (ws === null) pending requests belonging to this offline session!
      for (const [id, entry] of this.pending.entries()) {
        if (entry.ws === null && (!sessionId || !entry.sessionId || entry.sessionId === sessionId)) {
          entry.reject("AuraGram phone went offline.");
        }
      }
      return jsonResp({ ok: true });
    }

    if (path === "/result" && request.method === "POST") {
      const body = await request.json().catch(() => null);
      if (!body || typeof body !== "object" || Array.isArray(body)) {
        return jsonResp({ resolved: false });
      }
      const id = String(body.id || "");
      const entry = id ? this.pending.get(id) : null;
      if (!entry) {
        return jsonResp({ resolved: false });
      }
      entry.resolve(String(body.result != null ? body.result : "").slice(0, 60000));
      return jsonResp({ resolved: true });
    }

    if (path === "/dispatch" && request.method === "POST") {
      const sockets = this.getOpenSockets();
      if (!sockets || sockets.length === 0) {
        return jsonResp({ handled: false });
      }
      const body = await request.json().catch(() => null);
      if (!body || typeof body !== "object" || Array.isArray(body)) {
        return jsonResp({ handled: false });
      }
      const id = String(body.id || "");
      const tool = String(body.tool || "");
      const argsJson = String(body.args_json || "{}");
      if (!id || !tool) {
        return jsonResp({ handled: false });
      }
      if (request.signal && request.signal.aborted) {
        return jsonResp({ handled: true, aborted: true, result: "ERROR: Client disconnected before dispatch." });
      }

      const payload = JSON.stringify({ type: "cmd", id, tool, args_json: argsJson });
      let chosenWs = null;
      for (let i = sockets.length - 1; i >= 0; i--) {
        const cand = sockets[i];
        try {
          cand.send(payload);
          chosenWs = cand;
          break;
        } catch (_) {
          try { cand.close(1011, "Send failed"); } catch (__) {}
          this.gracePendingForSocket(cand, "WebSocket send failed");
        }
      }
      if (!chosenWs) {
        return jsonResp({ handled: false, reason: "All WebSocket sockets failed to send" });
      }

      return await new Promise(resolve => {
        let settled = false;
        let onAbort = null;
        const cleanup = () => {
          clearTimeout(timer);
          if (entry && entry.graceTimer) {
            clearTimeout(entry.graceTimer);
            entry.graceTimer = null;
          }
          this.pending.delete(id);
          if (request.signal && onAbort) {
            try { request.signal.removeEventListener("abort", onAbort); } catch (_) {}
          }
        };
        const timer = setTimeout(() => {
          if (settled) return;
          settled = true;
          cleanup();
          resolve(jsonResp({ handled: true, result: "Timed out waiting for AuraGram phone response (55s)." }));
        }, 55000);

        let chosenSessionId = "";
        try {
          const att = chosenWs.deserializeAttachment();
          if (att && att.sessionId) chosenSessionId = String(att.sessionId);
        } catch (_) {}
        const entry = {
          ws: chosenWs,
          sessionId: chosenSessionId,
          delivered: true,
          timer,
          resolve: (outText) => {
            if (settled) return;
            settled = true;
            cleanup();
            resolve(jsonResp({ handled: true, result: String(outText || "").slice(0, 60000) }));
          },
          reject: (reason) => {
            if (settled) return;
            settled = true;
            cleanup();
            if (entry.delivered) {
              resolve(jsonResp({
                handled: true,
                result: "ERROR: " + String(reason || "WebSocket disconnected") + " while running command; result unknown."
              }));
            } else {
              resolve(jsonResp({ handled: false, reason: String(reason || "WebSocket closed") }));
            }
          }
        };

        if (request.signal) {
          onAbort = () => {
            if (settled) return;
            settled = true;
            cleanup();
            resolve(jsonResp({ handled: true, aborted: true, result: "ERROR: Client disconnected before tool completed." }));
          };
          request.signal.addEventListener("abort", onAbort, { once: true });
        }
        this.pending.set(id, entry);
      });
    }

    return new Response("Not found", { status: 404 });
  }

  rejectPendingForSocket(targetWs, reason, sessionId = "") {
    for (const [id, entry] of this.pending.entries()) {
      if (targetWs && entry.ws !== targetWs) {
        if (!(entry.ws === null && sessionId && entry.sessionId === sessionId)) continue;
      }
      entry.reject(reason);
    }
  }

  // Keep in-flight tool calls alive for a 15s grace window on transient WS blips so POST /phone/result can settle them.
  gracePendingForSocket(targetWs, reason) {
    for (const [id, entry] of this.pending.entries()) {
      if (targetWs && entry.ws !== targetWs) continue;
      if (entry.graceTimer) continue;
      entry.ws = null;
      entry.graceTimer = setTimeout(() => {
        if (this.pending.get(id) === entry) {
          entry.reject(reason);
        }
      }, 15000);
    }
  }

  webSocketMessage(ws, message) {
    let raw = "";
    if (typeof message === "string") {
      raw = message;
    } else if (message instanceof ArrayBuffer) {
      raw = new TextDecoder().decode(message);
    } else {
      return;
    }
    let msg;
    try {
      msg = JSON.parse(raw);
    } catch (_) {
      return;
    }
    if (!msg || typeof msg !== "object") return;
    if (msg.type === "ping") {
      try { ws.send('{"type":"pong"}'); } catch (_) {}
      return;
    }
    if (msg.type === "offline") {
      try { ws.close(1000, "Client requested offline"); } catch (_) {}
      this.rejectPendingForSocket(ws, "Phone closed WebSocket connection");
      return;
    }
    if (msg.type === "result" && msg.id) {
      const id = String(msg.id);
      const entry = this.pending.get(id);
      if (entry) {
        entry.resolve(String(msg.result != null ? msg.result : "").slice(0, 60000));
      }
    }
  }

  webSocketClose(ws, code, reason) {
    try { ws.close(code || 1000, reason || ""); } catch (_) {}
    this.gracePendingForSocket(ws, "WebSocket disconnected");
  }

  webSocketError(ws) {
    try { ws.close(1011, "WebSocket error"); } catch (_) {}
    this.gracePendingForSocket(ws, "WebSocket error");
  }
}

let lastStatusCleanupMs = 0;

export default {
  async fetch(request, env, ctx) {
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS });
    }
    const url = new URL(request.url);
    const path = url.pathname;

    if (path === "/" || path === "/health") {
      return jsonResp({
        ok: true,
        service: "auragram-mcp",
        version: "45.7.0",
        protocol: "2025-03-26",
        toolsCount: TOOLS.length,
        workersAiReady: Boolean(env.AI),
        d1Ready: Boolean(env.DB),
        wsRelayReady: Boolean(env.MCP_RELAY),
        freeModels: [
          ...FREE_MODELS_LIST,
          "@cf/black-forest-labs/flux-1-schnell",
          "@cf/black-forest-labs/flux-2-klein-4b"
        ]
      });
    }

    if ((path === "/v1/models" || path === "/models") && request.method === "GET") {
      const nowSec = Math.floor(Date.now() / 1000);
      const cfModels = FREE_MODELS_LIST.map((id, idx) => ({
        id,
        object: "model",
        created: nowSec - idx,
        owned_by: "cloudflare-free"
      }));
      return jsonResp({ object: "list", data: cfModels });
    }

    const tokenHash = await getTokenHash(request);
    if (!tokenHash) {
      if (path.startsWith("/v1/") || path === "/ai/chat/completions") {
        return jsonResp({ error: { message: "Missing or invalid Bearer token (min 12 chars)", type: "authentication_error" } }, 401);
      }
      return jsonResp({ error: "Missing or invalid Bearer token (min 12 chars)" }, 401);
    }

    // ---- Instant WebSocket Hibernation Endpoint (/phone/ws) ----
    if (path === "/phone/ws") {
      if (!env.MCP_RELAY) {
        return jsonResp({ error: "WebSocket relay binding not available" }, 503);
      }
      if ((request.headers.get("Upgrade") || "").toLowerCase() !== "websocket") {
        return jsonResp({ error: "Upgrade: websocket required" }, 426);
      }
      const ipHash = await getIpHash(request);
      const rl = checkAiRateLimit("ws", tokenHash, ipHash, 30);
      if (!rl.allowed) {
        return jsonResp({ error: "Rate limit exceeded" }, 429, { "Retry-After": String(rl.retryAfterSec) });
      }
      const stub = env.MCP_RELAY.get(env.MCP_RELAY.idFromName(tokenHash));
      const doUrl = new URL(request.url);
      doUrl.pathname = "/ws";
      return await stub.fetch(new Request(doUrl.toString(), request));
    }

    // ---- Built-in Free Cloudflare Flux 1 Schnell / Flux 2 Klein Image Generator ----
    if (path === "/v1/images/generations" && request.method === "POST") {
      if (!env.AI) return jsonResp({ error: { message: "Workers AI binding not enabled." } }, 503);
      const ipHash = await getIpHash(request);
      const preRl = checkAiRateLimit("pre_img", tokenHash, ipHash, 30);
      if (!preRl.allowed) {
        return jsonResp({ error: { message: `Rate limit reached. Wait ${preRl.retryAfterSec}s.` } }, 429, { "Retry-After": String(preRl.retryAfterSec) });
      }
      const parsed = await readBoundedJson(request, 65_536);
      if (!parsed.ok) return jsonResp({ error: { message: parsed.error } }, parsed.status);
      const body = parsed.data;
      const prompt = String(body.prompt || "").trim();
      if (!prompt) return jsonResp({ error: { message: "Missing prompt" } }, 400);
      if (prompt.length > 2000) return jsonResp({ error: { message: "Prompt exceeds 2000 character limit" } }, 400);
      const reqModel = String(body.model || "@cf/black-forest-labs/flux-1-schnell").trim();
      const imgModel = ALLOWED_IMAGE_MODELS.has(reqModel) ? reqModel : "@cf/black-forest-labs/flux-1-schnell";
      const rl = checkAiRateLimit("img", tokenHash, ipHash, 4);
      if (!rl.allowed) {
        return jsonResp({ error: { message: `Image rate limit reached (${rl.scope}). Wait ${rl.retryAfterSec}s.` } }, 429, { "Retry-After": String(rl.retryAfterSec) });
      }
      try {
        const steps = Math.round(Math.min(Math.max(Number(body.steps) || 4, 1), 8));
        let res;
        if (imgModel.includes("flux-2-klein")) {
          const form = new FormData();
          form.append("prompt", prompt);
          if (body.steps !== undefined) form.append("steps", String(steps));
          if (body.width !== undefined && Number(body.width) >= 256) form.append("width", String(Math.round(Math.min(Number(body.width), 1536))));
          if (body.height !== undefined && Number(body.height) >= 256) form.append("height", String(Math.round(Math.min(Number(body.height), 1536))));
          const formResp = new Response(form);
          res = await env.AI.run(imgModel, {
            multipart: { body: formResp.body, contentType: formResp.headers.get("content-type") }
          });
        } else {
          res = await env.AI.run(imgModel, { prompt, steps });
        }
        let b64 = res && res.image ? String(res.image) : "";
        if (!b64) {
          const bin = await normalizeBinaryOutput(res);
          if (bin && bin.length > 100) b64 = encodeBytesToBase64(bin);
        }
        if (!b64) return jsonResp({ error: { message: "Empty image output from Flux" } }, 500);
        return jsonResp({ created: Math.floor(Date.now() / 1000), model: imgModel, data: [{ b64_json: b64 }] });
      } catch (err) {
        return jsonResp({ error: { message: "Flux error: " + String(err && err.message || err) } }, 500);
      }
    }

    // ---- Built-in Zero-Key Free Cloudflare Multi-Model AI Gateway ----
    if ((path === "/v1/chat/completions" || path === "/ai/chat/completions") && request.method === "POST") {
      if (!env.AI) {
        return jsonResp({ error: { message: "Workers AI binding not enabled on this Worker." } }, 503);
      }
      const ipHash = await getIpHash(request);
      const preRl = checkAiRateLimit("pre_chat", tokenHash, ipHash, 45);
      if (!preRl.allowed) {
        return jsonResp({ error: { message: `Rate limit reached. Wait ${preRl.retryAfterSec}s.` } }, 429, { "Retry-After": String(preRl.retryAfterSec) });
      }
      const parsed = await readBoundedJson(request, MAX_AI_BODY_BYTES);
      if (!parsed.ok) return jsonResp({ error: { message: parsed.error } }, parsed.status);
      const body = parsed.data;
      try {
        const rawRequestedModel = String(body.model || "@cf/meta/llama-3.3-70b-instruct-fp8-fast").trim();
        const requestedModel = DEPRECATED_MODEL_ALIASES[rawRequestedModel] || rawRequestedModel;
        if (!ALLOWED_AI_MODELS.has(requestedModel)) {
          return jsonResp({ error: { message: "Model not allowed: " + rawRequestedModel } }, 400);
        }
        if (!Array.isArray(body.messages) || body.messages.length === 0
            || !body.messages.every(m => m && typeof m === "object" && !Array.isArray(m))) {
          return jsonResp({ error: { message: "messages must be a non-empty array of message objects" } }, 400);
        }
        const rl = checkAiRateLimit("chat", tokenHash, ipHash, 15);
        if (!rl.allowed) {
          return jsonResp({ error: { message: `AI rate limit reached (${rl.scope}). Wait ${rl.retryAfterSec}s.` } }, 429, { "Retry-After": String(rl.retryAfterSec) });
        }
        const hasMedia = messagesHaveMedia(body.messages);
        const model = (hasMedia && !VISION_MODELS.has(requestedModel))
          ? "@cf/google/gemma-4-26b-a4b-it"
          : requestedModel;
        const messages = body.messages;
        const aiReq = {
          messages: messages.map(m => {
            const outMsg = { role: m.role || "user" };
            if (typeof m.content === "string") {
              outMsg.content = m.content;
            } else if (Array.isArray(m.content)) {
              const msgHasMedia = m.content.some(p => p && (p.type === "image_url" || p.image_url));
              if (msgHasMedia) {
                outMsg.content = m.content;
              } else {
                outMsg.content = m.content.map(p => (p && typeof p.text === "string" ? p.text : "")).join("\n");
              }
            } else {
              outMsg.content = m.content == null ? "" : JSON.stringify(m.content);
            }
            if (Array.isArray(m.tool_calls)) outMsg.tool_calls = m.tool_calls;
            if (m.tool_call_id !== undefined) outMsg.tool_call_id = m.tool_call_id;
            return outMsg;
          }),
          max_tokens: Math.trunc(Math.min(Math.max(Number(body.max_tokens) || (REASONING_MODELS.has(model) ? 3600 : 2400), 1), 4096))
        };
        if (body.temperature !== undefined && Number.isFinite(Number(body.temperature))) {
          aiReq.temperature = Math.min(Math.max(Number(body.temperature), 0), 2);
        }
        if (body.top_p !== undefined && Number.isFinite(Number(body.top_p))) {
          aiReq.top_p = Math.min(Math.max(Number(body.top_p), 0), 1);
        }
        if (Array.isArray(body.tools) && body.tools.length > 0) {
          aiReq.tools = body.tools;
        }
        const wantsStream = body.stream === true && !(Array.isArray(body.tools) && body.tools.length > 0);
        if (wantsStream) {
          const cfStream = await env.AI.run(model, { ...aiReq, stream: true });
          if (cfStream && typeof cfStream.getReader === "function") {
            const streamId = "cf-" + crypto.randomUUID().slice(0, 12);
            const created = Math.floor(Date.now() / 1000);
            const decoder = new TextDecoder();
            const encoder = new TextEncoder();
            let buf = "";
            let doneSent = false;
            const processLine = (controller, rawLine) => {
              const line = rawLine.replace(/\r$/, "");
              if (!line.startsWith("data:")) return;
              const payload = line.slice(5).trim();
              if (!payload) return;
              if (payload === "[DONE]") {
                if (!doneSent) {
                  doneSent = true;
                  controller.enqueue(encoder.encode("data: [DONE]\n\n"));
                }
                return;
              }
              try {
                const chunk = JSON.parse(payload);
                if (chunk && chunk.error) {
                  controller.enqueue(encoder.encode("data: " + JSON.stringify({ error: chunk.error }) + "\n\n"));
                  return;
                }
                const c0 = chunk.choices && chunk.choices[0];
                const d0 = c0 && c0.delta;
                const delta = (d0 && typeof d0.content === "string")
                  ? d0.content
                  : (typeof chunk.response === "string" ? chunk.response : "");
                const reasoningDelta = (d0 && typeof d0.reasoning_content === "string")
                  ? d0.reasoning_content
                  : ((d0 && typeof d0.reasoning === "string")
                    ? d0.reasoning
                    : (typeof chunk.reasoning === "string" ? chunk.reasoning : ""));
                const finishReason = (c0 && c0.finish_reason) ? c0.finish_reason : null;
                if (delta || reasoningDelta || finishReason) {
                  const outDelta = {};
                  if (delta) outDelta.content = delta;
                  if (reasoningDelta) outDelta.reasoning_content = reasoningDelta;
                  const sseObj = {
                    id: streamId,
                    object: "chat.completion.chunk",
                    created,
                    model,
                    choices: [{ index: 0, delta: outDelta, finish_reason: finishReason }]
                  };
                  controller.enqueue(encoder.encode("data: " + JSON.stringify(sseObj) + "\n\n"));
                }
              } catch (_) {}
            };
            const ts = new TransformStream({
              transform(chunk, controller) {
                buf += decoder.decode(chunk, { stream: true });
                let idx;
                while ((idx = buf.indexOf("\n")) >= 0) {
                  const line = buf.slice(0, idx);
                  buf = buf.slice(idx + 1);
                  processLine(controller, line);
                }
              },
              flush(controller) {
                buf += decoder.decode();
                if (buf) processLine(controller, buf);
                if (!doneSent) {
                  doneSent = true;
                  controller.enqueue(encoder.encode("data: [DONE]\n\n"));
                }
              }
            });
            return new Response(cfStream.pipeThrough(ts), {
              status: 200,
              headers: { "Content-Type": "text/event-stream; charset=utf-8", "Cache-Control": "no-cache", ...CORS }
            });
          }
          const res = cfStream;
          const m0 = res && res.choices && res.choices[0] && res.choices[0].message;
          const contentText = (m0 && typeof m0.content === "string" && m0.content.trim()) ? m0.content : "";
          const reasoningText = (m0 && typeof m0.reasoning_content === "string" && m0.reasoning_content.trim())
            ? m0.reasoning_content
            : ((m0 && typeof m0.reasoning === "string" && m0.reasoning.trim()) ? m0.reasoning : "");
          const outDelta = {
            role: "assistant",
            content: typeof res === "string"
              ? res
              : (contentText || (res && res.response != null ? (typeof res.response === "string" ? res.response : JSON.stringify(res.response)) : ""))
          };
          if (reasoningText) outDelta.reasoning_content = reasoningText;
          const sseObj = {
            id: "cf-" + crypto.randomUUID().slice(0, 12),
            object: "chat.completion.chunk",
            created: Math.floor(Date.now() / 1000),
            model,
            choices: [{ index: 0, delta: outDelta, finish_reason: "stop" }]
          };
          const sseBody = "data: " + JSON.stringify(sseObj) + "\n\ndata: [DONE]\n\n";
          return new Response(sseBody, {
            status: 200,
            headers: { "Content-Type": "text/event-stream; charset=utf-8", "Cache-Control": "no-cache", ...CORS }
          });
        }
        const res = await env.AI.run(model, aiReq);
        const c0 = res && res.choices && res.choices[0];
        const m0 = c0 && c0.message;
        const contentText = (m0 && typeof m0.content === "string" && m0.content.trim()) ? m0.content : "";
        const reasoningText = (m0 && typeof m0.reasoning_content === "string" && m0.reasoning_content.trim())
          ? m0.reasoning_content
          : ((m0 && typeof m0.reasoning === "string" && m0.reasoning.trim()) ? m0.reasoning : "");
        const rawToolCalls = (res && Array.isArray(res.tool_calls) && res.tool_calls.length > 0)
          ? res.tool_calls
          : (m0 && Array.isArray(m0.tool_calls) && m0.tool_calls.length > 0 ? m0.tool_calls : null);
        const text = typeof res === "string"
          ? res
          : (contentText
            ? contentText
            : (res && res.response != null
              ? (typeof res.response === "string" ? res.response : JSON.stringify(res.response))
              : (rawToolCalls ? "" : reasoningText)));
        const msg = { role: "assistant", content: text || "" };
        if (reasoningText) msg.reasoning_content = reasoningText;
        if (rawToolCalls) {
          msg.tool_calls = rawToolCalls.map((tc, idx) => {
            const rawArgs = tc.arguments !== undefined ? tc.arguments : (tc.function && tc.function.arguments);
            return {
              id: tc.id || ("cf_call_" + idx),
              type: "function",
              function: {
                name: tc.name || (tc.function && tc.function.name) || "",
                arguments: typeof rawArgs === "string" ? rawArgs : JSON.stringify(rawArgs || {})
              }
            };
          });
        }
        const finishReason = (c0 && c0.finish_reason) || (msg.tool_calls ? "tool_calls" : "stop");
        return jsonResp({
          id: "cf-" + crypto.randomUUID().slice(0, 12),
          object: "chat.completion",
          created: Math.floor(Date.now() / 1000),
          model,
          choices: [{ index: 0, message: msg, finish_reason: finishReason }]
        });
      } catch (err) {
        return jsonResp({ error: { message: "Cloudflare Workers AI error: " + String(err && err.message || err) } }, 500);
      }
    }

    // ---- Phone Relay: HTTP Long-Poll Fallback ----
    if (path === "/phone/poll" && request.method === "GET") {
      const ipHash = await getIpHash(request);
      const rl = checkAiRateLimit("poll", tokenHash, ipHash, 60);
      if (!rl.allowed) return jsonResp({ error: "Rate limit exceeded" }, 429, { "Retry-After": String(rl.retryAfterSec) });
      try {
        await ensureD1(env);
        return await handlePhonePoll(request, env, url, tokenHash);
      } catch (dbErr) {
        return jsonResp({ error: "D1 poll error: " + String(dbErr && dbErr.message || dbErr) }, 503);
      }
    }

    // ---- Phone Relay: Deliver tool execution result (DO WS fallback first -> D1) ----
    if (path === "/phone/result" && request.method === "POST") {
      const ipHash = await getIpHash(request);
      const rl = checkAiRateLimit("result", tokenHash, ipHash, 90);
      if (!rl.allowed) return jsonResp({ error: "Rate limit exceeded" }, 429, { "Retry-After": String(rl.retryAfterSec) });
      const parsed = await readBoundedJson(request, 262_144);
      if (!parsed.ok) return jsonResp({ error: parsed.error }, parsed.status);
      const body = parsed.data;
      const id = String(body.id || "");
      const resultText = String(body.result != null ? body.result : "");
      if (!id) return jsonResp({ error: "Missing id" }, 400);

      if (env.MCP_RELAY) {
        try {
          const stub = env.MCP_RELAY.get(env.MCP_RELAY.idFromName(tokenHash));
          const doResp = await stub.fetch("https://do/result", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ id, result: resultText.slice(0, 60000) })
          });
          const doData = await doResp.json().catch(() => null);
          if (doData && doData.resolved) {
            return jsonResp({ ok: true, transport: "websocket-fallback" });
          }
        } catch (_) {}
      }

      try {
        await ensureD1(env);
        await env.DB.prepare(
          `UPDATE commands SET status = 'done', result_text = ?, updated_ms = ? WHERE id = ? AND token_hash = ?`
        ).bind(resultText.slice(0, 60000), Date.now(), id, tokenHash).run();
        return jsonResp({ ok: true });
      } catch (dbErr) {
        return jsonResp({ error: "D1 result update error: " + String(dbErr && dbErr.message || dbErr) }, 503);
      }
    }

    // ---- Phone Explicit Offline Notification ----
    if (path === "/phone/offline" && request.method === "POST") {
      const ipHash = await getIpHash(request);
      const rl = checkAiRateLimit("offline", tokenHash, ipHash, 30);
      if (!rl.allowed) return jsonResp({ error: "Rate limit exceeded" }, 429, { "Retry-After": String(rl.retryAfterSec) });
      const offParsed = await readBoundedJson(request, 8192);
      const body = offParsed.ok ? offParsed.data : null;
      const connectedBeforeMs = (body && typeof body === "object" && !Array.isArray(body))
        ? (Number(body.connectedBeforeMs) || 0) : 0;
      const sessionId = (body && typeof body === "object" && !Array.isArray(body))
        ? String(body.sessionId || "").trim().replace(/[^A-Za-z0-9_-]/g, "").slice(0, 32) : "";
      if (env.MCP_RELAY) {
        try {
          const stub = env.MCP_RELAY.get(env.MCP_RELAY.idFromName(tokenHash));
          await stub.fetch("https://do/offline", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ connectedBeforeMs, sessionId })
          });
        } catch (_) {}
      }
      if (env.DB) {
        try {
          await ensureSchemaOnce(env.DB);
          if (sessionId) {
            await env.DB.prepare(`DELETE FROM heartbeats WHERE token_hash = ? AND (device_info LIKE ? OR device_info NOT LIKE '%{sid:%')`)
              .bind(tokenHash, `%{sid:${sessionId}}%`).run();
          } else if (connectedBeforeMs > 0) {
            await env.DB.prepare(`DELETE FROM heartbeats WHERE token_hash = ? AND last_seen_ms <= ?`)
              .bind(tokenHash, connectedBeforeMs).run();
          } else {
            await env.DB.prepare(`DELETE FROM heartbeats WHERE token_hash = ?`).bind(tokenHash).run();
          }
        } catch (_) {}
      }
      return jsonResp({ ok: true, phoneOnline: false });
    }

    // ---- Phone Status Check (Instant WS DO first -> D1 Poll fallback) ----
    if (path === "/phone/status" && request.method === "GET") {
      const ipHash = await getIpHash(request);
      const rl = checkAiRateLimit("status", tokenHash, ipHash, 60);
      if (!rl.allowed) return jsonResp({ error: "Rate limit exceeded" }, 429, { "Retry-After": String(rl.retryAfterSec) });
      if (env.DB && ctx && typeof ctx.waitUntil === "function" && Date.now() - lastStatusCleanupMs > 1_800_000) {
        lastStatusCleanupMs = Date.now();
        ctx.waitUntil((async () => {
          try {
            await ensureSchemaOnce(env.DB);
            await cleanupOldRows(env.DB, Date.now());
          } catch (_) {}
        })());
      }
      if (env.MCP_RELAY) {
        try {
          const stub = env.MCP_RELAY.get(env.MCP_RELAY.idFromName(tokenHash));
          const stResp = await stub.fetch("https://do/status");
          const stData = await stResp.json().catch(() => null);
          if (stData && stData.wsCount > 0) {
            return jsonResp({
              ok: true,
              phoneOnline: true,
              transport: "websocket",
              wsClients: stData.wsCount,
              lastSeenSecAgo: 0,
              device: stData.device,
              toolsCount: TOOLS.length,
              workersAiReady: Boolean(env.AI),
              d1Ready: Boolean(env.DB),
              wsRelayReady: true
            });
          }
        } catch (_) {}
      }
      try {
        await ensureD1(env);
        const hb = await env.DB.prepare(`SELECT last_seen_ms, device_info FROM heartbeats WHERE token_hash = ?`).bind(tokenHash).first();
        const ageMs = hb ? (Date.now() - hb.last_seen_ms) : -1;
        const online = hb != null && ageMs < 135000;
        return jsonResp({
          ok: true,
          phoneOnline: online,
          transport: online ? "http-poll" : "offline",
          wsClients: 0,
          lastSeenSecAgo: hb ? Math.round(ageMs / 1000) : null,
          device: hb && hb.device_info ? String(hb.device_info).replace(/\s*\{sid:[^}]*\}$/, "") : null,
          toolsCount: TOOLS.length,
          workersAiReady: Boolean(env.AI),
          d1Ready: true,
          wsRelayReady: Boolean(env.MCP_RELAY)
        });
      } catch (dbErr) {
        return jsonResp({ error: "D1 status error: " + String(dbErr && dbErr.message || dbErr) }, 503);
      }
    }

    // ---- Standard Streamable-HTTP MCP Endpoint (Antigravity / OpenCode / Claude / Cursor) ----
    if (path === "/mcp" && (request.method === "GET" || request.method === "DELETE")) {
      return new Response(JSON.stringify({ error: "Method Not Allowed. Use POST /mcp" }), {
        status: 405,
        headers: { "Content-Type": "application/json; charset=utf-8", "Allow": "POST, OPTIONS", ...CORS }
      });
    }
    if (path === "/mcp" && request.method === "POST") {
      const ipHash = await getIpHash(request);
      const rl = checkAiRateLimit("mcp", tokenHash, ipHash, 90);
      if (!rl.allowed) {
        return jsonResp({ jsonrpc: "2.0", id: null, error: { code: -32000, message: `Rate limit exceeded. Retry in ${rl.retryAfterSec}s.` } }, 429, { "Retry-After": String(rl.retryAfterSec) });
      }
      const bounded = await readBoundedJson(request, 1_048_576, true);
      if (!bounded.ok) {
        if (bounded.status === 413) {
          return jsonResp({ jsonrpc: "2.0", id: null, error: { code: -32600, message: "Request body exceeds 1 MB limit" } }, 413);
        }
        return jsonResp({
          jsonrpc: "2.0",
          id: null,
          error: {
            code: bounded.parseErr ? -32700 : -32600,
            message: bounded.parseErr ? "Parse error" : "Invalid Request"
          }
        }, 400);
      }
      const parsed = bounded.data;
      if (Array.isArray(parsed)) {
        if (parsed.length === 0 || parsed.length > 20) {
          return jsonResp({ jsonrpc: "2.0", id: null, error: { code: -32600, message: "Invalid JSON-RPC batch (must contain 1..20 items)" } }, 400);
        }
        const toolCallCount = parsed.filter(it => it && typeof it === "object" && it.method === "tools/call").length;
        if (toolCallCount > 2) {
          return jsonResp({
            jsonrpc: "2.0",
            id: null,
            error: { code: -32600, message: "Batch contains too many tools/call requests (max 2 per batch)" }
          }, 400);
        }
        const results = [];
        for (const item of parsed) {
          const out = await handleSingleMcpRpc(item, env, tokenHash, request.signal);
          if (out !== null) results.push(out);
        }
        if (results.length === 0) {
          return new Response(null, { status: 202, headers: CORS });
        }
        return jsonResp(results);
      }
      if (!parsed || typeof parsed !== "object") {
        return jsonResp({ jsonrpc: "2.0", id: null, error: { code: -32600, message: "Invalid JSON-RPC request" } }, 400);
      }
      const singleOut = await handleSingleMcpRpc(parsed, env, tokenHash, request.signal);
      if (singleOut === null) {
        return new Response(null, { status: 202, headers: CORS });
      }
      return jsonResp(singleOut);
    }

    return jsonResp({ error: "Not found" }, 404);
  }
};

async function handleSingleMcpRpc(rpc, env, tokenHash, signal) {
  if (!rpc || typeof rpc !== "object" || Array.isArray(rpc)) {
    return { jsonrpc: "2.0", id: null, error: { code: -32600, message: "Invalid JSON-RPC request" } };
  }
  if (rpc.method === undefined && Object.prototype.hasOwnProperty.call(rpc, "id")
      && (rpc.result !== undefined || rpc.error !== undefined)) {
    return null;
  }
  const hasId = Object.prototype.hasOwnProperty.call(rpc, "id");
  const id = hasId ? rpc.id : null;
  if (rpc.jsonrpc !== "2.0" || typeof rpc.method !== "string" || !rpc.method) {
    return { jsonrpc: "2.0", id, error: { code: -32600, message: "Invalid JSON-RPC request" } };
  }
  const method = rpc.method;
  if (method.startsWith("notifications/") || !hasId) {
    return null;
  }
  if (method === "initialize") {
    return {
      jsonrpc: "2.0",
      id,
      result: {
        protocolVersion: "2025-03-26",
        capabilities: { tools: {} },
        serverInfo: { name: "auragram-mcp", version: "45.7.0" }
      }
    };
  }
  if (method === "ping") {
    return { jsonrpc: "2.0", id, result: {} };
  }
  if (method === "tools/list") {
    return { jsonrpc: "2.0", id, result: { tools: TOOLS } };
  }
  if (method === "tools/call") {
    const params = (rpc.params && typeof rpc.params === "object" && !Array.isArray(rpc.params)) ? rpc.params : null;
    if (!params || typeof params.name !== "string" || !params.name.trim()) {
      return { jsonrpc: "2.0", id, error: { code: -32602, message: "Invalid params: missing tool name" } };
    }
    const toolName = params.name.trim();
    const rawArgs = params.arguments;
    if (rawArgs !== undefined && rawArgs !== null && (typeof rawArgs !== "object" || Array.isArray(rawArgs))) {
      return { jsonrpc: "2.0", id, error: { code: -32602, message: "Invalid params: arguments must be a JSON object" } };
    }
    const argsObj = rawArgs || {};
    const cmdId = crypto.randomUUID();
    const argsJson = JSON.stringify(argsObj);

    // 1. Instant WebSocket Durable Object Push (<50ms, 0 D1 reads/writes)
    if (env.MCP_RELAY) {
      try {
        const stub = env.MCP_RELAY.get(env.MCP_RELAY.idFromName(tokenHash));
        const doResp = await stub.fetch("https://do/dispatch", {
          method: "POST",
          signal,
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ id: cmdId, tool: toolName, args_json: argsJson })
        });
        const doData = await doResp.json().catch(() => null);
        if (doData && doData.handled) {
          if (doData.aborted) {
            return { jsonrpc: "2.0", id, error: { code: -32000, message: "Client disconnected before tool completed" } };
          }
          const outText = doData.result || "(empty result)";
          const resPayload = { content: [{ type: "text", text: outText }] };
          if (isToolErrorText(outText)) resPayload.isError = true;
          return { jsonrpc: "2.0", id, result: resPayload };
        }
      } catch (_) {
        if (signal && signal.aborted) {
          return { jsonrpc: "2.0", id, error: { code: -32000, message: "Client disconnected before tool completed" } };
        }
      }
    }

    // 2. HTTP Long-Poll D1 Fallback
    try {
      await ensureD1(env);
      const hb = await env.DB.prepare(`SELECT last_seen_ms FROM heartbeats WHERE token_hash = ?`).bind(tokenHash).first();
      if (!hb || (Date.now() - hb.last_seen_ms) > 135000) {
        return {
          jsonrpc: "2.0",
          id,
          result: {
            isError: true,
            content: [{ type: "text", text: "AuraGram phone is offline or Remote AI Control is turned OFF. Open AuraGram -> Remote AI Control and turn it ON." }]
          }
        };
      }

      const t0 = Date.now();
      await env.DB.prepare(
        `INSERT INTO commands (id, token_hash, tool, args_json, status, created_ms, updated_ms) VALUES (?, ?, ?, ?, 'pending', ?, ?)`
      ).bind(cmdId, tokenHash, toolName, argsJson, t0, t0).run();

      const backoffMs = [300, 500, 800, 1200];
      let checks = 0;
      while (Date.now() - t0 < 55000) {
        if (signal && signal.aborted) {
          await env.DB.prepare(`DELETE FROM commands WHERE id = ? AND status IN ('pending', 'running')`).bind(cmdId).run();
          return {
            jsonrpc: "2.0",
            id,
            error: { code: -32000, message: "Client disconnected before tool completed" }
          };
        }
        const waitMs = checks < backoffMs.length ? backoffMs[checks] : 1500;
        await sleep(waitMs, signal);
        if (signal && signal.aborted) {
          await env.DB.prepare(`DELETE FROM commands WHERE id = ? AND status IN ('pending', 'running')`).bind(cmdId).run();
          return {
            jsonrpc: "2.0",
            id,
            error: { code: -32000, message: "Client disconnected before tool completed" }
          };
        }
        checks++;
        const row = await env.DB.prepare(`SELECT status, result_text FROM commands WHERE id = ?`).bind(cmdId).first();
        if (!row) break;
        if (row.status === "done") {
          await env.DB.prepare(`DELETE FROM commands WHERE id = ?`).bind(cmdId).run();
          const outText = row.result_text || "(empty result)";
          const resPayload = {
            content: [{ type: "text", text: outText }]
          };
          if (isToolErrorText(outText)) {
            resPayload.isError = true;
          }
          return {
            jsonrpc: "2.0",
            id,
            result: resPayload
          };
        }
      }

      await env.DB.prepare(`DELETE FROM commands WHERE id = ?`).bind(cmdId).run();
      return {
        jsonrpc: "2.0",
        id,
        result: {
          isError: true,
          content: [{ type: "text", text: "Timed out waiting for AuraGram phone response (55s)." }]
        }
      };
    } catch (dbErr) {
      return {
        jsonrpc: "2.0",
        id,
        error: { code: -32603, message: "D1 internal error: " + String(dbErr && dbErr.message || dbErr) }
      };
    }
  }

  return { jsonrpc: "2.0", id, error: { code: -32601, message: "Method not found: " + method } };
}
