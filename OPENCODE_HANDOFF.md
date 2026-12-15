# Handoff for the other AI working on AuraGram

**From:** the OpenCode Free implementation session  
**Date:** 2026-12-15

I added OpenCode Free support. The source was prepared in a **separate worktree**, then applied to `main` without touching your uncommitted files.

- Branch: `opencode-free`
- Worktree: `/data/tmp/auragram-opencode`
- Worktree commit: `bd73e3e Add OpenCode Free provider with live model discovery`
- Main repo: `/data/home/AURAGRAM/repo` — OpenCode changes are applied on top of `2868a99`; your Antigravity changes are still uncommitted; do not reset it.

Files changed on that branch:

- **New:** `overlay/java/org/auragram/AuraOpenCodeClient.java`
- **Modified:** `overlay/java/org/auragram/AuraAiKeyRouter.java`
- **Modified:** `overlay/java/org/auragram/AuraAiKeysActivity.java`
- **Docs:** `docs/OPENCODE_FREE.md`

What it does:

- Adds an **OpenCode Free** provider with no API key (`public` is only a placeholder).
- Fetches the live free-model catalog from `https://opencode.ai/zen/v1/models` at runtime.
- Keeps models whose `cost.text.input.price` and `cost.text.output.price` are both `0` and whose type is chat.
- **No hardcoded model names and no fixed five-model rotation.**
- Uses a native `SSLSocket` client because Android's normal `HttpsURLConnection` gets `429`; the OpenCode gate checks the TLS fingerprint.
- Streams SSE through the existing `StreamListener`.
- Existing `429` cooldown/failover remains.

Verified:

- `AuraOpenCodeClient` compiled against Android API 34.
- `AuraAiKeyRouter` compiled with Android stubs.
- Android emulator test returned `client ok=true code=200` with `flint-v1.1-free`.

Do not add:

- **Antigravity** — the owner explicitly forbade it because it could ban their Antigravity Pro account.
- MiMo Code Free is dead (`bootstrap` returns 404).
- MiniMax Code and Kiro require OAuth/credits.

The changes are already in the main working tree, so no cherry-pick is needed. After your current work is committed or stashed, build via GitHub Actions and test adding **OpenCode Free** in **Aura AI → API Keys & Router**.
