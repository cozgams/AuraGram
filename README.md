# AuraGram

**AuraGram** (`com.auragram.messenger`) is a personal lightweight Android Telegram client modified directly from **official Telegram Android 13.4.6** (`TelegramMessenger/Telegram-Android`) and its official native C++ engine (`libtmessages.49.so`, `libtwidget.so`), specifically engineered for managing **100+ accounts on a 4 GB RAM / 64 GB storage phone**.

---

## Key Features

### 1. Active-Slot Sandbox Vault (100+ Accounts, 0 MB RAM While Sleeping)
- Keeps only **1 or 2 accounts active in RAM** at any time (configurable in Settings).
- All remaining accounts stay frozen in isolated disk sandboxes (`auragram_vault/profiles/<id>/`) using **0 MB RAM, 0% CPU, and 0 background connections**.
- Clean native **Account Vault** screen (open via **Settings → AuraGram → Account Vault** or long-press the bottom **Profile** tab):
  - Instant search by name, phone number, `@username`, custom label, or group.
  - Organize 100+ accounts into groups (*General*, *Main*, *Work*, *Personal*, or custom groups) and pin favorites to the top.
  - Clean isolated-process swap (`:swap`) guarantees zero SQLite or session corruption.
  - One-tap **Export Vault Backup** creates a compact ZIP of sessions (excluding bulky media cache).

### 2. 100% Separate Per-Account Cache + Automatic Cleanup Engine
- Every active slot (`auragram_slots/slot_0`, `slot_1`) and every sleeping Vault account has its own completely isolated cache and media folder (`images`, `video`, `audio`, `documents`, `stories`, `cache`).
- **Cache & Auto-Clean** screen (**Settings → AuraGram → Cache & Auto-Clean**):
  - Shows exact MB used by every individual active and sleeping account with a one-tap **Clean** button per account.
  - **Auto-Clean on Account Switch** (ON by default): clears temporary media when an account goes to sleep while preserving login sessions.
  - **Per-Account Cache Limit** (default `100 MB`): trims oldest media automatically.
  - **Global Storage Guard** (default `500 MB`): protects 64 GB phone storage by trimming oldest sleeping accounts first.
  - **Auto-Delete Media Older Than** (default `3 Days`).

### 3. Low-RAM 4/64 Performance Tuning
- **Low-RAM Turbo Mode** (ON by default): tightens bitmap memory cache, skips eager widget engine prewarming (saves ~40–80 MB idle RAM), and aggressively clears image RAM when minimized.
- **Disable Camera Preview in Attach Menu** (ON by default): stops camera hardware wakeup when tapping Attach.
- **Disable Trending Stickers** (ON by default) & **Hide Stories Bar** option.
- Compact real-phone APK (`arm64-v8a` + `armeabi-v7a`, ~74 MB vs 94 MB official).

### 4. Adaptive Light & Dark Design (Zero Emojis)
- Follows Telegram's native Light & Dark theme seamlessly with crisp glass styling, squircle icons, and zero emojis across AuraGram screens.
- Custom minimalist geometric vector launcher icon (**AuraGram** "A" emblem with subtle concentric aura rings, zero emojis).
- Every AuraGram menu and screen uses official Telegram's native UI components.

### 5. Official Telegram 13.4.6 Parity & Free Open-Source Tools
- **Official Telegram 13.4.6 Unlocks (`v42+`):** Telegram Wallet (`@wallet` + native GramWallet when server-enabled), Passkeys, Stars, Gifts, Business, Premium, AI Compose, News Feed (for eligible/Premium accounts), Attach Camera, Trending Stickers, and Stories.
- **Optional Tweaks (default OFF so official behavior stays intact unless you turn them on):** Ghost Read Mode, Hide Typing Status, Anonymous Story Viewing, Block Sponsored Ads, Hide Premium Upsell Prompts, Keep Deleted Messages Locally (per-account isolated Anti-Delete), Hide Phone Number on Screen, Download Speed Boost, Disable Swipe to Next Channel, Exact Timestamps with Seconds, Skip 5-Second Undo Delay, and Confirm Before Calls.
- **Free Translator (MyMemory & Google Fallback + Aura AI Smart):** Translates individual messages and full chats for free on all accounts while respecting your Do-Not-Translate language list.
- **Show User / Chat ID & Datacenter (DC)** in profiles (configurable in Settings).

### 6. What's New in AuraGram v45.3
- **Ask Aura AI About Page**: Inside the Cloud Browser `⋮` menu, tap **Ask Aura AI About Page** to send the active page title, URL, and visible text straight into Aura AI Chat.
- **1-Tap Cloud Browser Bookmarks**: Save favorite pages from the Cloud Browser `⋮` menu (**Bookmark Page** / **Remove Bookmark**) and jump back to them anytime inside **Tabs & Address Bar** (up to 24 saved bookmarks).
- **Rich Markdown & Translate in Summarize Unread**: Telegram **Summarize Unread** now renders formatted Markdown bullet lists, keeps the *newest* 14,000 characters in busy chats, strips internal AI `<think>` text, and adds a 1-tap **Translate / Original** button right beside **Copy** and **Aura AI**.
- **Instant In-Chat Search (`/search`)**: Search across your current and past AI chat sessions right from the Aura AI `⋮` menu, **Sessions & Branches**, or by typing `/search <word>`.
- **Reliability & Phone Polish**: Auto-recovery for Cloud Browser SPA `back`/`reload`, cleaner `eval_js` errors/function output, safe async cookie clearing and rapid profile switching, Steel URL validation, honest timed-out VPS SSH statuses, clean Share-to-AI temp-file handling, and untruncated input hints on 720px phones.

### 7. What's New in AuraGram v45.4
- **Crisp Sans-Serif Input & Token Fields**: Every password, API key, and token input across the app now keeps clean proportional typography instead of Android's wide monospace font, plus tightened hints on narrow dialogs (`Passphrase (optional)`, `Token override (optional)`, and more).
- **Aura AI Reply Translate & Share**: Every AI reply footer now scrolls horizontally on narrow phones and includes 1-tap **Translate / Original** and **Share** right beside **Copy**, **Retry**, and **Speak**.
- **Smarter In-Chat Search**: Added bold blue match highlighting and a 1-tap **✕ Clear** button inside **Search AI Chat**.
- **Cloud Browser Tab Persistence, Share & Instant Ask AI**: Open tabs persist across restarts and browser profiles (up to 12 public tabs per profile), the `⋮` menu adds **Share Page Link**, and **Ask Aura AI About Page** now auto-sends immediately.

### 8. What's New in AuraGram v45.5 — Unified Free Cloud Chrome (Colab · Cloud Shell · Kaggle · VPS) & Lightpanda
- **Zero-Docker Free Cloud Chrome (`/nodes/live-browser`)**: Turn **Google Colab, Google Cloud Shell, Kaggle, GitHub Codespaces, Instabox, or any Linux VPS** into a live Muse AI–style Cloud Chrome with persistent cookies, CDP control, mobile touch/keyboard Live View, and an automatic free `cloudflared` HTTPS tunnel — no Docker or root required.
- **1-Line Connect Toggle**: In **VPS & Cloud Nodes → 1-Line Connect**, toggle **Include Live Cloud Chrome (`--live-browser`)** ON/OFF for Colab, Cloud Shell / VPS, and Kaggle commands.
- **1-Tap Auto-Install on SSH VPS**: Long-tap or open any SSH server menu → **Install Free Cloud Chrome on VPS** — automatically deploys **Steel Browser** (if Docker is installed) or zero-Docker **Cloud Chrome** and saves the link straight into AuraGram.
- **Lightpanda Fast Scraper Support**: Tap any online node → **Install Lightpanda (Fast Scraper)** to add the ultra-light ~30 MB headless engine for instant JS page extraction before falling back to Chromium.
- **Unified Provider Sheet**: **Cloud Browser → `⋮` → Providers** now includes **Free Cloud Node (Colab · Shell · VPS)** with 1-tap **Launch on Node** and **Connect Colab / Shell** buttons, plus **Switch to Phone Browser** when returning from a remote session.

### 9. What's New in AuraGram v45.6 — Free Cloud Chrome Hardening, Translate/Vault Fixes & 720p Polish
- **Free Cloud Chrome & Compute Node Hardening:** Eliminated 64 KB pipe deadlocks and blocking stdout reads with daemon drain queues, added RFC 6455 HTTP `101` + `Sec-WebSocket-Accept` handshake verification and fragmented frame reassembly, switched Live View auth to `HttpOnly; SameSite=Strict` cookies (stripping `?t=` from the URL bar), auto-recovered dead tunnels/stale Chromium locks, supported PEP 668 `--break-system-packages` / venv installs and Playwright 1.50+ `chrome-headless-shell`, and upgraded the mobile dock to a clean 2-row layout with swipe-scroll protection.
- **Remote Browser Toolbar & Lightpanda CLI Fix:** Cloud Browser `Back`, `Reload`, `Go`, Bookmarks, `Copy`, `Share`, `PDF`, and `Ask Aura AI` now target the real remote page URL and title instead of the Live View shell; fixed Lightpanda's `fetch --dump markdown|html` CLI invocation with HTML fallback.
- **Translator, Anti-Delete & AI Chat Fixes:** Added `Do-Not-Translate` language enforcement (including Telegram's `TranslateController.isLanguageRestricted`), isolated local Anti-Delete storage per account (`u<uid>`), fixed the inverted `rateLimited` flag in Summarize Unread and AI Reply Translate, improved Vision model fallback to Gemma 4 26B with white-canvas PNG->JPEG compositing, stopped promoting raw `<think>` text as final output, added auto-focus + debounce + scroll positioning in Search AI Chat, fixed short-tap voice mic & Markdown code-block highlighting, and preserved images on `Retry` plus `.md` sharing for long replies (>32 KB).
- **Vault, MCP, Store & 720p Phone Polish:** Added Keep-Alive invalid-session skipping and a 5s swap watchdog, fixed Bearer header preservation and multi-header `WWW-Authenticate` + JSON-RPC batch array handling in MCP, blocked custom AI Base URLs from targeting AuraGram's own MCP port (`8765`), fixed `ADJUST_RESIZE` keyboard double-padding across `Aura AI Chat`, `Cloud Browser`, and `Live Terminal` using window-overlap-aware dock insets, expanded the `1-Line Connect` command preview box so `--live-browser` is always visible on 720p phones, refreshed `docs/index.html` with concurrent GitHub freshness checks and collapsible release notes, and tightened 720x1280 layouts across Cloud Browser Providers, 1-Line Connect, Account Vault, AI Store, and Diagnostics.

### 10. What's New in AuraGram v45.7 — Full-App Hardening Across Workers, Browser, AI, Vault & Security
- **Cloud Workers & Free Cloud Chrome Fixes:** Eliminated the `CdpClient.ensure_cdp()` self-deadlock with `RLock` + safe handshake timeout, wrapped async `eval_js` in `Promise.resolve(...)`, added `LIVE_LOCK` thread safety and job timeouts in `aura-node.py`, stopped reasoning-text leaks into tool-call replies across `ai-worker.js` and `worker.js` (with full SSE chunk parity), rejected placeholder node tokens with HTTP `401`, and truncated stale tunnel logs before restarts.
- **Browser, SSH, Terminal & Workspace Fixes:** Unified Cloud Browser keyboard dock insets and remote screenshots, avoided `--headless=new` with `headless_shell`, added SSH keyboard-interactive password auth + pre-connect cancellation watcher, guarded raster previews from Mini App script injection, improved `tg_webapp_interact` typing on `contenteditable` fields, released approval latches in `onDestroy()`, and enabled exporting `research`/`triggers` workspace folders.
- **AI, Multilingual Translate/TTS & MCP Fixes:** Added chunked translation (2,400-char chunks) plus Persian/Turkish normalization, routed non-EN/ES replies straight to system TTS with per-language selection, persisted attached images for `Retry`, rejected binary text attachments in `@file`/Share/Attach, guarded hidden-tab keyboard listeners, fixed `/compact` & `/fork` transcript sync, and hardened MCP JSON-RPC batch/SSE parsing, OAuth header resets, and `isBlockedSelfMcpUrl` validation.
- **Security, Vault, Cloud Sync & Telegram Hooks:** Restricted `AuraEntryActivity` file handoffs strictly to `content://` URIs with race-safe cancellation, hardened `hasValidSleepingSession()` (`tgnet.dat` + `userconfing.xml` with `.bak` fallback) and in-place Cloud/ZIP repair, prevented distinct positive `userId` accounts from being flagged as phone duplicates, added secret-chat & topic-thread Summarize Unread support, guarded outgoing translate against stale drafts, respected `FLOOD_WAIT` in QR login, validated custom DC IPs, re-themed Vault batch chips, stopped overwriting own outgoing edits in Anti-Edit history, and added 4.5s timeout + immediate `./latest.json` rendering on `docs/index.html`.

---

## How to Install on Your Phone

1. Download `AuraGram-v13.4.6-personal.apk` from the **AuraGram Download Portal** (`https://auragram-dl.pages.dev/`) or **GitHub Releases** (`https://github.com/cozgams/AuraGram/releases`).
2. Tap the APK file on your Android phone and allow **Install unknown apps** if prompted.
3. Because AuraGram uses its own package ID (`com.auragram.messenger`), it installs safely alongside official Telegram without replacing it.
4. Log in with your first account, then open **Settings → AuraGram → Account Vault** (or long-press the bottom **Profile** tab) to add and manage 100+ accounts.

---

## How to Rebuild Automatically (GitHub Actions)

Every push to `main` (or clicking **Actions → Build AuraGram APK → Run workflow** on GitHub) automatically compiles, signs, verifies, and publishes a new `AuraGram-v13.4.6-personal.apk` to **GitHub Releases** using GitHub's cloud runners — using **0 MB of VM storage**.

Required GitHub Actions Secrets (already configured on `cozgams/AuraGram`):
- `TELEGRAM_API_ID`
- `TELEGRAM_API_HASH`
- `AURAGRAM_KEYSTORE_BASE64`
- `GOOGLE_SERVICES_JSON_BASE64`

---

## Local Files (VM Workspace `/data/home/AURAGRAM`)

- `releases/AuraGram-v13.4.6-personal.apk` — Verified signed APK ready to install
- `repo/` — Clean lightweight Git repository synced with `https://github.com/cozgams/AuraGram`
- `.env` — Local credentials (`chmod 600`, gitignored)
- `auragram.keystore` — Release signing keystore (`chmod 600`, gitignored)
- `README.md` — This documentation
- `MEMORY.md` — Isolated project memory
