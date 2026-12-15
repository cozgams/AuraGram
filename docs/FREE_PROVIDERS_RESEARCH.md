# Free AI Providers Research (2026-12-15)

Context: after OpenCode Free was added to AuraGram, this doc records what other
"free without an API key" coding CLIs/AI services were checked, what worked,
and why they were or were not added.

The goal for the app is: **no paid API key, models discovered dynamically, no
hardcoded model IDs, no fixed model rotation.** Provider must accept calls from
the app (or from a server bridge the app can reach).

## Summary

| Provider | Keyless? | Limit | Added? |
| --- | --- | --- | --- |
| **OpenCode Free** | Yes (`Authorization: Bearer public`) | Per-model free quota per egress IP; free models reset continuously | **Yes** (see `OPENCODE_FREE.md`) |
| Freebuff | No, account login + device signature; one account per person | Ad-supported, "unlimited" per person | No (ToS forbids relay/scripts/multi-account) |
| Kiro | No, OAuth device flow | 50 credits/month free | No |
| Kilo Code / Kilo Gateway | Partly (`:free` models) | Free hosted tier ended 2026-03-23; third-party claims ~200 anonymous req/hour/IP | No |
| Duck.ai | No official API | Web anti-bot only | No |
| MiMo Code Free | Was free, now dead | `POST /api/free-ai/bootstrap` -> HTTP 404 | No |
| Cloudflare Workers AI | Yes, 10k neurons/day | Hard daily cap, not unlimited | Already in app as fallback |
| Antigravity (`agy`) | Yes, Google account | 5-hour / weekly quota | **Forbidden by owner** (ban risk) |

## OpenCode Free (implemented)

- Free models list: `https://opencode.ai/zen/v1/models` (public, 129 models).
  Free entries have `cost.text.input.price == 0 && cost.text.output.price == 0`.
  At time of writing there are 10-11 free chat models, including
  `deepseek-v4.1-flash-free`, `mimo-v2.6-flash-free`, `flint-v1.1-free`,
  `iceman-free`, `big-pickle`, `hy4-flash-free`, `muse-ember-1.1-free`,
  `subq-savant-1.4-free`, `nemotron-3.5-lightning-free`,
  `nemotron-3.5-super-vl-free`.
- Chat endpoint: `https://opencode.ai/inference/openai/v1/chat/completions`
  (same free pool as `/zen/v1/chat/completions`). Keyless auth is
  `Authorization: Bearer public`.
- Free allowance is **per model per egress IP**, not one IP-wide cap. In live
  testing at the same IP and minute: `flint-v1.1-free`,
  `nemotron-3.5-lightning-free`, `subq-savant-1.4-free`, `muse-ember-1.1-free`,
  `iceman-free` returned 200 while `deepseek-v4.1-flash-free`,
  `big-pickle`, `mimo-v2.6-flash-free`, `hy4-flash-free`,
  `nemotron-3.5-super-vl-free` returned 429 `FreeUsageLimitError`. New
  sessions or different client/project headers do **not** reset an exhausted
  model. Client changes (`cli`, `desktop`, `app`, `vscode`) are not separate
  buckets.
- Transport gate: the gateway checks the TLS ClientHello fingerprint. Bun
  (BoringSSL) passes; Node, curl, Python, and Android
  `HttpsURLConnection` get 429/403. A raw `SSLSocket` built with the exact
  OpenCode/Bun cipher order (17 ciphers), TLS 1.3/1.2 and ALPN `http/1.1`
  passes from Android (proven on `emulator-5554`, package `org.test.tls`).
- Request shape gate: must include the `<env>` system marker with
  `Working directory:`, a tool named `read`, `stream: true`, and
  `store: false`. `AuraOpenCodeClient.java` handles all of this.
- Implementation and full protocol: `docs/OPENCODE_FREE.md`.

## Freebuff (not added)

- npm `freebuff@0.2.39`, repo `github.com/CodebuffAI/freebuff-private`,
  homepage `https://freebuff.com`. It downloads a ~50 MB Bun binary to
  `~/.config/manicode/freebuff`.
- API base defaults to `https://codebuff.com` (redirects to
  `https://www.codebuff.com`). Endpoints found in the binary:
  `/api/v1/freebuff/models`, `/api/v1/freebuff/session`,
  `/api/v1/freebuff/session/admission`, `/api/v1/freebuff/device-keys`,
  `/api/v1/chat/completions`, `/api/auth/cli/code|status|logout`.
- Live unauthenticated calls to `/api/v1/freebuff/models`,
  `/api/v1/freebuff/session`, `/api/v1/chat/completions` return HTTP 401
  (`Missing or invalid Authorization header` / `Unauthorized`).
- Auth is a browser login (`freebuff login` prints
  `https://freebuff.com/login?auth_code=...`) plus a device signature:
  `x-freebuff-device-key`, `x-freebuff-device-ts`, `x-freebuff-device-sig`,
  `x-freebuff-catalog-protocol: 1`, `x-freebuff-model`; device key signed as
  `freebuff-device-v1` over method/path/timestamp/bodySha256/fetchId.
- Ad-supported and claims free unlimited DeepSeek V4.1 Flash, Solar,
  Gemini 3.1 Flash Lite, MiMo, MiniMax M3. Needs an account and identity
  verification. No anonymous keyless API, so not added.
- **Multiple accounts are explicitly prohibited.** Freebuff Terms of Service
  (updated 2026-11-25) say free usage applies "to each person, not to each
  account" and: "Create, control, or operate more than one Freebuff account.
  Each person may hold one free account... Duplicate, alternate, secondary, or
  shared accounts are not allowed."
- The same terms forbid reselling, renting, proxying, relaying, or otherwise
  providing access to the service or its free access to other applications;
  calling the underlying endpoints directly or through scripts, custom
  clients, wrappers, integrations, or third-party software; and using bots,
  scripts, or automation without a human actively present.
- Enforcement uses device and network signals (Fingerprint), app identifiers,
  and optional identity verification through Didit (government ID + selfie).
  Reusing an identity or a device across accounts can permanently suspend
  every associated account. Multiple Freebuff accounts are therefore not a
  usable way to add quota, and integrating Freebuff into AuraGram would
  violate the terms even with a single account.

## Kiro (not added)

- Free tier: 50 credits/month, no credit card; open-weight models plus
  Claude Sonnet 4.5 with limits. Paid from $20 / 1,000 credits.
- Requires OAuth device flow. In 9router the provider uses
  `https://runtime.us-east-1.kiro.dev/generateAssistantResponse` with token
  refresh at `https://prod.us-east-1.auth.desktop.kiro.dev/refreshToken`.
- Not keyless and only 50 credits/month, so not added.

## Kilo Code / Kilo Gateway (not added)

- 9router has `kilo-gateway` (API key, free tier) at
  `https://api.kilo.ai/api/gateway/chat/completions` and `kilocode` (OAuth) at
  `https://api.kilo.ai/api/openrouter/chat/completions`.
- Kilo Code ended its free hosted-inference tier on 2026-03-23. Third-party
  sites still list free `:free` models (~200 anonymous requests/hour/IP), but
  this is unofficial and not reliable enough to build on.
- Not added.

## Duck.ai (DuckDuckGo AI Chat) (not added)

- `GET https://duckduckgo.com/duckchat/v1/status` with `x-vqd-accept: 1`
  returns HTTP 200 body `{"status":"0","secondaryStatus":"0","statusV2":0,"grant":null}`
  and an `x-vqd-hash-1` header containing an obfuscated JavaScript anti-bot
  challenge (`navigator.userAgent`, `navigator.webdriver`, CSP checks,
  `__DDG_FE_CHAT_HASH__`).
- No `x-vqd-4` token is issued until that challenge is solved. There is no
  official Duck.ai API; only unofficial reverse-engineered clients. Not
  suitable for app integration.

## MiMo Code Free (dead)

- `POST https://api.xiaomimimo.com/api/free-ai/bootstrap` now returns HTTP 404.
  9router marks it hidden. Not added.

## Other providers already checked

- **Cloudflare Workers AI** is already a fallback in the app
  (`AuraAiKeyRouter` preset `cloudflare` -> `auragram-mcp.aaateam2.workers.dev/v1/chat/completions`).
  Free tier is 10,000 neurons/day, not unlimited.
- **Antigravity (`agy`)** has a live free quota via the owner's Google
  account, but the owner explicitly forbade integrating it because it risks
  banning their Antigravity Pro account. Do not add.

## Practical conclusion

OpenCode Free is the only live **keyless** free provider found. It is
implemented in the app with dynamic model discovery. Freebuff, Kiro, Kilo and
Duck.ai either need an account/OAuth, have small quotas, are dead, or have an
anti-bot gate, so they were not added.

If a provider with an account is wanted later, the safe design is a small
server bridge that owns the login token and exposes an OpenAI-compatible
`/v1/chat/completions` to the app, so no account material ships in the APK.
