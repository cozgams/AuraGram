# Meta Model API (Muse) provider

AuraGram now has an official Meta Model API preset for Muse models.

- Provider: **Meta Model API (Muse)**
- Base URL: `https://api.meta.ai/v1`
- Default model: `muse-spark-1.3`
- Live models: fetched from `https://api.meta.ai/v1/models`
- Auth: Meta Model API key (`LLM_...`) from `https://dev.meta.ai` -> API keys
- Request format: OpenAI-compatible `/chat/completions` with Bearer token

## Important

- This is Meta's official Model API, not the Muse app's private cloud VM or the browser extension.
- Meta Model API is pay-as-you-go; there is no permanent free tier as of December 2026.
- The Muse Chrome extension uses a Muse account session and is not an API key. AuraGram cannot reuse
  that session as a Model API key.
- Do not put the API key in source code. Paste it into Aura AI -> API Keys -> Meta Model API (Muse).

## Files

- `overlay/java/org/auragram/AuraAiKeyRouter.java`: `meta` preset + Muse model ranking.
