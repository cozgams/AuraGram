# AuraGram Browser (Muse-style agent browser)

Added a general in-app browser to AuraGram. It provides the browser part of the Muse feature set
without depending on Meta's account/backend or copying proprietary Muse code.

## What it does

- Full-screen WebView browser inside AuraGram (`AuraBrowserActivity`)
- URL/search bar (URLs or DuckDuckGo search), Back/Forward, Reload, Home
- Downloads through Android `DownloadManager`
- Share page URL, Open in external browser
- External schemes (`mailto:`, `tel:`, `intent:`, etc.) open the proper Android app
- Registers the WebView as AuraGram's active WebView with `AuraWebAppHelper`, so Aura AI can
  inspect and control the page with:
  - `tg_webapp_inspect`
  - `tg_webapp_interact` (click / fill / select / scroll / wait / reload)
  - `tg_webapp_eval_js`
- Aura AI opens a page with:
  - `aura_navigate { "screen": "browser", "path": "https://example.com" }`
- Available manually from Aura AI header menu and Aura AI `+` menu -> **Browser**

## Files

- New: `overlay/java/org/auragram/AuraBrowserActivity.java`
- Modified: `overlay/java/org/auragram/AuraAiAgent.java` (`aura_navigate` browser screen + prompt)
- Modified: `overlay/java/org/auragram/AuraAiChatFragment.java` (Browser menu entries)

## Muse mapping

Muse's `LocalBrowser*` / `HatchBrowser*` feature set is a Meta-native browser + cloud task engine.
AuraGram now has the equivalent local foundation:
- live WebView page
- user takeover via the browser UI
- agent access to the active page
- safe external-link handling

Not copied: Muse's proprietary native engine, Meta account auth, CVM/cloud browser task leases, and
Muse's backend endpoints.

## Takeover / hand-back control (Muse-style)

- Top status pill: **Aura Browser** + current page title / loading state
- Bottom control bar:
  - AI mode: **Aura AI is using the browser** + **Take over**
  - User mode: **You're in control** + **Hand back**
- While the user is in control, `tg_webapp_inspect` / `tg_webapp_interact` / `tg_webapp_eval_js`
  return `USER_IN_CONTROL` and do not act on the page.
- Aura AI opens the browser in AI-control mode (`aura_navigate { screen: "browser" }`).
- Manual **Browser** menu opens in user-control mode.
- This mirrors Muse's "Muse is using the browser / Take over" and "You're in control / Hand back"
  states, using AuraGram's own local WebView.

## Additional browser fixes

- File upload inputs now open Android's document picker (`onShowFileChooser` + `onActivityResultFragment`).
- Action bar subtitle now shows the page title instead of being overwritten by the raw URL.
- Top status pill does not intercept page touches.

## Bookmarks, history, and page permissions

- Browser menu now has **Bookmark Page**, **Bookmarks**, and **History** (saved locally in
  `auragram_browser` SharedPreferences, up to 80 entries each).
- History records visited pages with title and URL; Bookmarks can be added/removed for the current page.
- WebView camera/microphone requests are granted only when AuraGram already has the Android permission;
  geolocation is granted only when AuraGram has location permission. Otherwise the request is denied.
