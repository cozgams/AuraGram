# OpenCode Free in AuraGram — Implementation & Handoff

**Status:** implemented, compiled, built by GitHub Actions, installed, and launched on the Android emulator on 2026-12-15. The OpenCode wire client returned `200` on the emulator; the in-app Aura AI settings screen is not reachable in this sandbox because the Telegram test-backend login hangs at the code request.

**Important:** Do **not** add Antigravity. The owner explicitly forbade it because using it could put their Antigravity Pro account at risk. Do not add Kiro or MiniMax Code OAuth either unless the owner asks.

---

## 1. Goal

Add OpenCode Free as a built-in, **no-API-key** provider in AuraGram.

Requirements from the owner:

- No hardcoded model names.
- No fixed five-model rotation.
- Always show the latest models discovered from OpenCode at runtime.
- Research other OpenCode-like free providers (for example MiMo Code) before adding them.
- Do not integrate Antigravity.

The implementation therefore uses OpenCode's public live catalog and the same wire protocol as the OpenCode CLI. It does not ship a static model table.

---

## 2. Where the work is

| Item | Path |
| --- | --- |
| Main app repo | `/data/home/AURAGRAM/repo` (OpenCode changes applied) |
| Main repo base | `2868a99` — AuraGram v22 |
| Isolated worktree | `/data/tmp/auragram-opencode` |
| Worktree branch | `opencode-free` (kept as a clean reference) |
| New native client | `overlay/java/org/auragram/AuraOpenCodeClient.java` |
| Router changes | `overlay/java/org/auragram/AuraAiKeyRouter.java` |
| Add-key UI change | `overlay/java/org/auragram/AuraAiKeysActivity.java` |
| Android test app | `/data/tmp/android-tls-test` (package `org.test.tls`) |
| This document | `docs/OPENCODE_FREE.md` |

The main repo has uncommitted Antigravity changes. Do not reset, checkout, or overwrite that working tree. The OpenCode work is deliberately in a separate worktree based on `2868a99`.

---

## 3. User flow

1. Open **Aura AI → API Keys & Router**.
2. Tap **Add API Key**.
3. Choose **OpenCode Free**.
4. The key field is prefilled with `public` because OpenCode's free lane uses `Authorization: Bearer public`. It is not a secret.
5. The dialog automatically fetches the live free-model list from OpenCode.
6. Pick a model, or keep the first auto-selected model.
7. Tap **Save & Test**.

There is no hardcoded model list. **Switch Live Model** refetches the catalog. The searchable picker can filter by any text (`free`, `flint`, `deepseek`, context size, etc.).

If a model returns `429 FreeUsageLimitError`, `403`, `404`, `400`, or a provider `5xx`, `callOpenCode` falls back across the live catalog: it tries the selected model first, then the other zero-cost models discovered from `/zen/v1/models`. The list is fetched at runtime and deduplicated; there is no hardcoded model table and no fixed five-model rotation. On success the router updates `KeyEntry.model` to the model that actually answered. It stops on a transport failure or after a model has already streamed text, so a partial answer is never duplicated.

---

## 4. Why the app needs a native client

OpenCode's free gate is not just headers. It checks the transport fingerprint.

- Android's normal `HttpsURLConnection` request gets `HTTP 429`.
- A raw `SSLSocket` with the OpenCode/Bun cipher order gets `HTTP 200`.
- A raw socket must also send the CLI's body shape:
  - `Authorization: Bearer public`
  - OpenCode client/user-agent/session headers
  - gzip-compressed JSON body
  - `stream: true`
  - a system prompt containing the `<env>` marker with `Working directory:`
  - at least a `read` tool (the current implementation also sends `shell`)
  - a valid `ses_...` session ID

`AuraOpenCodeClient` implements all of that. It is self-contained and can be copied into the test app.

### 4.1 TLS

The client uses this cipher order, filtered against the device's supported suites:

```
TLS_AES_128_GCM_SHA256
TLS_AES_256_GCM_SHA384
TLS_CHACHA20_POLY1305_SHA256
TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256
TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256
TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384
TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384
TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256
TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256
TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA
TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA
TLS_ECDHE_ECDSA_WITH_AES_256_CBC_SHA
TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA
TLS_RSA_WITH_AES_128_GCM_SHA256
TLS_RSA_WITH_AES_256_GCM_SHA384
TLS_RSA_WITH_AES_128_CBC_SHA
TLS_RSA_WITH_AES_256_CBC_SHA
```

It enables TLS 1.3 and TLS 1.2, requests ALPN `http/1.1` through reflection, and connects with `createSocket("opencode.ai", 443)` so SNI is set. `SSLParameters.setEndpointIdentificationAlgorithm("HTTPS")` is also set so the Cloudflare certificate's hostname is verified, not just its chain.

### 4.2 Session ID

OpenCode accepts a `ses_` ID shaped like:

```
ses_<12 hex><14 base62>
```

The 12 hex characters encode a descending timestamp/counter; the 14 base62 characters are random. `AuraOpenCodeClient` reuses one session per `KeyEntry.id` in a process-local map. A fresh session does not reset the free quota, but a stable session avoids burning new sessions unnecessarily.

### 4.3 Request

```
POST /inference/openai/v1/chat/completions HTTP/1.1
Host: opencode.ai
Authorization: Bearer public
Content-Type: application/json
Content-Encoding: gzip
User-Agent: opencode/latest/2.5.1/cli
x-opencode-client: cli
x-opencode-project: global
x-opencode-session: ses_...
x-opencode-session-id: ses_...
x-session-affinity: ses_...
x-session-id: ses_...
Accept: text/event-stream
Accept-Encoding: identity
Content-Length: ...
Connection: close
```

Body fields:

```json
{
  "model": "<live model id>",
  "messages": [...],
  "tools": [
    {"type":"function","function":{"name":"read", ...}},
    {"type":"function","function":{"name":"shell", ...}}
  ],
  "stream": true,
  "stream_options": {"include_usage": true},
  "max_completion_tokens": 8192,
  "store": false
}
```

The system message is appended with:

```
<env>
  Working directory: /
  Workspace root folder: /
  Is directory a git repo: no
  Platform: linux
</env>
```

### 4.4 Response

The response is HTTP/1.1 chunked SSE. `AuraOpenCodeClient`:

1. Reads the status line and headers.
2. De-chunks with `ChunkedInputStream`.
3. Handles optional gzip.
4. Parses `data:` lines.
5. Emits `choices[0].delta.content` through the listener on the router's main-thread relay.
6. Falls back to `reasoning_content` if a model returns only reasoning text.

The test response from `flint-v1.1-free` was:

```
client ok=true code=200 text=...CLIENT_OK
```

---

## 5. Dynamic model discovery

Model discovery uses the ordinary `HttpURLConnection` path because `/zen/v1/models` is public and does not have the inference gate.

- URL: `https://opencode.ai/zen/v1/models`
- The router adds `opencode` to `supportsPublicModelList`.
- `deriveModelsUrl()` returns the `/zen/v1/models` URL for `opencode`.
- `fetchOpenAiCompatModelsSync()` reads every model and keeps only:
  - `type` empty or `chat`
  - `cost.text.input.price == 0`
  - `cost.text.output.price == 0`
  - not an audio/image/embedding/rerank model
- Results are sorted by `release_date` descending for OpenCode.
- No model ID appears in the source.

At the time of testing this produced **10 free chat models**, including:

```
deepseek-v4.1-flash-free
muse-ember-1.1-free
subq-savant-1.4-free
flint-v1.1-free
hy4-flash-free
iceman-free
nemotron-3.5-super-vl-free
mimo-v2.6-flash-free
nemotron-3.5-lightning-free
big-pickle
```

Those names are **test output only**, not a hardcoded list. If OpenCode adds or removes models, the app follows the live catalog.

---

## 6. Code map

### `AuraOpenCodeClient.java`

- `complete(model, messages, sessionKey, listener, cancelled)` — opens the TLS socket, sends the request, parses SSE, returns `Result`.
- `buildBody()` — OpenAI-style body with `<env>`, `read`/`shell` tools, `stream:true`. It does not append a second `<env>` block if the system prompt already contains both `<env>` and `Working directory:`.
- `openSocket()` — TLS cipher/protocol/ALPN setup.
- `sessionFor()` / `newSessionId()` — stable `ses_` IDs.
- `ChunkedInputStream` — HTTP/1.1 de-chunking.
- All network work is off the main thread because `AuraAiKeyRouter` calls it from its executor.

### `AuraAiKeyRouter.java`

- Adds `ProviderPreset("opencode", ...)`.
- Adds `opencode` to `supportsPublicModelList`.
- `deriveModelsUrl()` returns `/zen/v1/models` for `opencode`.
- `fetchOpenAiCompatModelsSync()` filters zero-cost chat models and sorts by release date.
- `executeSingleKey()` routes `providerId == "opencode"` to `callOpenCode()`.
- `callOpenCode()`:
  - fetches a live model if the key has none; `buildCandidateOrder()` also keeps an OpenCode key with an empty model because discovery is valid for this provider,
  - tries the selected model, then falls back across the live zero-cost catalog on `429`/`403`/`404`/`400`/`5xx`,
  - deduplicates candidates and stops on a transport error or after streaming starts,
  - maps `ChatMsg` to `AuraOpenCodeClient.Msg`,
  - relays deltas to the existing `StreamListener` on `MAIN`,
  - stores the model that actually answered in `KeyEntry.model`,
  - returns the existing `CallOutcome`.

### `AuraAiKeysActivity.java`

- When the user picks OpenCode, prefills `apiKey = "public"` so the existing form validation and auto-fetch work without asking for a secret.

---

## 7. Verification performed

### Compile

- `AuraOpenCodeClient.java` compiles with `android.jar` (API 34).
- `AuraAiKeyRouter.java` compiles with Android API 34 plus stubs for `ApplicationLoader`, `AuraRemoteControl`, and `AuraAiWorkspace`.
- No compiler errors in either.

### Android emulator

- Device: `adb -s emulator-5554`, Android 34, x86_64.
- Test app: `/data/tmp/android-tls-test`.
- Test mode: `client`.
- Model: `flint-v1.1-free`.
- Result: `client ok=true code=200` with streamed content.
- The final client, with TLS hostname verification enabled and the duplicate-`<env>` guard in place, returned `200` and clean text (`... CLIENT_OK`). It ignores JSON `null` delta values, which `org.json.optString` would otherwise turn into literal `"null"` suffixes.
- The earlier raw-socket test also returned `HTTP/1.1 200 OK`; default `HttpsURLConnection` returned `429`.

### Full APK

- GitHub Actions run `49554568089` succeeded: `OpenCode: fall back across live free models and verify TLS hostname`.
- GitHub Actions run `49555791225` succeeded: `OpenCode: retry other free models when the chosen model is limited`.
- The signed APK was downloaded with `gh run download` and installed with `adb -s emulator-5554 install -r`.
- `LaunchActivity` starts and renders the AuraGram intro/login screen with no crash in logcat.

### In-app UI test (temporary bypass, removed from main)

The sandbox emulator has no Telegram account, so a **separate test-only branch** was built with an in-memory fake `UserConfig` triggered by a private intent extra. That branch was deleted after testing; `main` has no login bypass.

Results from that build:

- Bottom tabs render: Chats, Aura AI, Settings, Profile.
- **Aura AI → gear → API Keys & Router → Add API Key → OpenCode Free**.
- The label is auto-filled `OpenCode Free #1`, the key field is `public`, and the model field is auto-filled from the live catalog.
- The picker showed **10 free models**; the first auto-selected model was `deepseek-v4.1-flash-free` (already limited).
- **Save & Test** returned `OK · 1513 ms`, proving the live-catalog fallback moved to a working model.
- Chat test: sent `APP_OK`; reply was `APP_OK received. Ready.` with the badge **`muse-ember-1.1-free · 1.7s`**.
- On success the router now persists the model that actually answered (`updateKeyModel`), so the top bar and key editor can refresh away from the originally selected limited model.

### Not yet verified

- Real-device behavior on the owner's phone.
- Behavior after an OpenCode gate change.

---

## 8. Other providers researched

| Provider | Status | Decision |
| --- | --- | --- |
| **OpenCode Free** | Live, keyless, dynamic catalog | Added |
| **MiMo Code (Xiaomi)** | `POST https://api.xiaomimimo.com/api/free-ai/bootstrap` returns 404; free channel ended | Not added |
| **MiniMax Code** | OAuth device flow, subscription credits | Not added |
| **Kiro** | OAuth, 50 credits/month | Not added |
| **Antigravity** | OAuth, quota; owner forbids due to Pro-account ban risk | **Do not add** |
| **Cloudflare Workers AI** | Existing built-in, 10,000 neurons/day | Keep as fallback |
| **Groq / OpenRouter / Cerebras / Gemini / etc.** | Require API keys; already presets | Keep existing |

There is currently no second live **keyless** OpenCode-like provider. If one appears, add it as a provider-specific adapter; do not fake a model list.

---

## 9. Known limitations and maintenance

- **Transport gate drift.** OpenCode can change the cipher list, headers, tools, or body marker. If Android starts returning `429` or `403`, compare against a fresh OpenCode CLI request and update `AuraOpenCodeClient`. The 9router source at `/data/tmp/9router` has a reference implementation (`open-sse/executors/opencode.js`, `open-sse/utils/opencodeFingerprint.js`).
- **Per-model quota.** Some free models are exhausted while others work. This is expected. The app should show the live list and let the user switch, not rotate a hardcoded five.
- **Android version.** TLS 1.3 cipher support is required for the current fingerprint. Old Android versions may only support TLS 1.2; test on the target device.
- **Tool schema.** The client sends minimal `read` and `shell` definitions. If the gate starts requiring exact descriptions/schemas, copy the definitions from 9router's `opencodeFingerprint.js`.
- **Reasoning text.** Some models put reasoning in `content` rather than `reasoning_content`; the app may show it. This is a model behavior, not a transport bug.
- **Images.** The client currently sends text only. Multimodal support can be added later by mapping image parts into the OpenAI content array.

---

## 10. Next steps for the other AI

1. Read `AuraOpenCodeClient.java` and the OpenCode-specific branches in `AuraAiKeyRouter.java`.
2. Merge the `opencode-free` worktree changes into `main` **after** preserving Antigravity's uncommitted work. Do not reset the main tree.
3. Build through GitHub Actions; the overlay patch and CI workflow are in `repo/scripts` and `repo/.github`.
4. Test on the phone:
   - Add OpenCode Free.
   - Confirm the live model picker shows multiple free models.
   - Send a short chat and confirm streaming.
   - Exhaust one model and confirm the user can switch to another live free model.
5. If OpenCode returns 429 for every free model, wait or use a different egress IP; do not add Antigravity as a workaround.
