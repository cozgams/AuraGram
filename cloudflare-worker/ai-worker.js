/**
 * AuraGram Dedicated Free AI Gateway Worker (v45.6.0)
 *
 * Strictly isolated from Telegram / Remote MCP relay (zero D1 binding, zero MCP tools):
 *   - Built-in Free Cloudflare Workers AI:
 *       * Chat / Coding / Reasoning / Vision (10 models incl. GPT-OSS 120B, Llama 4 Scout, GLM 4.7 Flash, Gemma 4 26B & Qwen 3.8 27B)
 *       * Image Generation (Flux 1 Schnell & Flux 2 Klein 4B)
 *       * Audio Transcription (Whisper Large v3 Turbo)
 *       * Natural Voice TTS (Deepgram Aura-2 EN/ES -> audio/mpeg)
 *       * Document to Markdown (env.AI.toMarkdown for PDF/Word/Excel/PPT/CSV/HTML/Images)
 *       * Multilingual Embeddings (BAAI BGE-M3)
 *   - Enforces fair per-device + secondary per-IP sliding-window rate limits with bounded memory
 *   - Every authenticated route requires Authorization: Bearer <ai-gateway-token> (min 12 chars)
 */

const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, Authorization, Accept"
};

const MAX_CHAT_PER_MIN = 15;
const MAX_IMG_PER_MIN = 4;
const MAX_AUDIO_PER_MIN = 8;
const MAX_TTS_PER_MIN = 15;
const MAX_DOC_PER_MIN = 12;
const MAX_EMBED_PER_MIN = 30;
const WINDOW_MS = 60_000;
const MAX_BODY_BYTES = 7_500_000;
const MAX_RATE_BUCKETS = 5000;
const PRUNE_INTERVAL_MS = 15_000;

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

const rateBuckets = new Map();
let lastPruneAt = 0;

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

async function getTokenHash(request) {
  const auth = request.headers.get("Authorization") || "";
  const bearerMatch = auth.match(/^Bearer\s+(.+)$/i);
  const raw = bearerMatch ? bearerMatch[1].trim() : "";
  if (!raw || raw.length < 12) return null;
  return await sha256Hex("auragram_ai_v1:" + raw);
}

async function getIpHash(request) {
  const ip = (request.headers.get("CF-Connecting-IP") || "").trim();
  if (!ip) return "unknown";
  return (await sha256Hex("auragram_ip_v1:" + ip)).slice(0, 24);
}

function touchRateBucket(key, stamps) {
  rateBuckets.delete(key);
  rateBuckets.set(key, stamps);
}

function pruneRateBucketsIfNeeded(now, forceSweep = false) {
  const cutoff = now - WINDOW_MS;
  if ((forceSweep || now - lastPruneAt >= PRUNE_INTERVAL_MS) && rateBuckets.size > 128) {
    lastPruneAt = now;
    for (const [k, stamps] of rateBuckets.entries()) {
      const fresh = stamps.filter(t => t > cutoff);
      if (fresh.length === 0) rateBuckets.delete(k);
      else if (fresh.length !== stamps.length) rateBuckets.set(k, fresh);
    }
  }
  if (rateBuckets.size > MAX_RATE_BUCKETS && !forceSweep) {
    pruneRateBucketsIfNeeded(now, true);
  }
  while (rateBuckets.size > MAX_RATE_BUCKETS) {
    const oldestKey = rateBuckets.keys().next().value;
    if (oldestKey === undefined) break;
    rateBuckets.delete(oldestKey);
  }
}

function checkRateLimit(bucket, tokenHash, ipHash, maxPerMin) {
  const now = Date.now();
  const cutoff = now - WINDOW_MS;
  pruneRateBucketsIfNeeded(now);

  const tokKey = bucket + ":" + tokenHash;
  const tokStamps = (rateBuckets.get(tokKey) || []).filter(t => t > cutoff);
  if (tokStamps.length >= maxPerMin) {
    touchRateBucket(tokKey, tokStamps);
    const retryAfterSec = Math.max(1, Math.ceil((tokStamps[0] + WINDOW_MS - now) / 1000));
    return { allowed: false, scope: "token", retryAfterSec };
  }

  const ipMax = maxPerMin * 4;
  const ipKey = ipHash && ipHash !== "unknown" ? (bucket + ":ip:" + ipHash) : null;
  const ipStamps = ipKey ? (rateBuckets.get(ipKey) || []).filter(t => t > cutoff) : null;
  if (ipKey && ipStamps.length >= ipMax) {
    touchRateBucket(ipKey, ipStamps);
    const retryAfterSec = Math.max(1, Math.ceil((ipStamps[0] + WINDOW_MS - now) / 1000));
    return { allowed: false, scope: "ip", retryAfterSec };
  }

  tokStamps.push(now);
  touchRateBucket(tokKey, tokStamps);
  if (ipKey) {
    ipStamps.push(now);
    touchRateBucket(ipKey, ipStamps);
  }
  return { allowed: true, scope: "ok", retryAfterSec: 0 };
}

async function readValidatedJsonBody(request) {
  const clHeader = request.headers.get("Content-Length");
  if (clHeader !== null) {
    const cl = Number(clHeader);
    if (Number.isFinite(cl) && cl > MAX_BODY_BYTES) {
      return { ok: false, resp: jsonResp({ error: { message: "Payload exceeds 7.5 MB limit" } }, 413) };
    }
  }
  let rawText;
  try {
    if (request.body && typeof request.body.getReader === "function") {
      const reader = request.body.getReader();
      const chunks = [];
      let totalBytes = 0;
      while (true) {
        const { value, done } = await reader.read();
        if (done) break;
        if (!value) continue;
        totalBytes += value.byteLength;
        if (totalBytes > MAX_BODY_BYTES) {
          try { await reader.cancel(); } catch (_) {}
          return { ok: false, resp: jsonResp({ error: { message: "Payload exceeds 7.5 MB limit" } }, 413) };
        }
        chunks.push(value);
      }
      const combined = new Uint8Array(totalBytes);
      let off = 0;
      for (const c of chunks) {
        combined.set(c, off);
        off += c.byteLength;
      }
      rawText = new TextDecoder("utf-8", { fatal: false }).decode(combined);
    } else {
      rawText = await request.text();
      if (new TextEncoder().encode(rawText).byteLength > MAX_BODY_BYTES) {
        return { ok: false, resp: jsonResp({ error: { message: "Payload exceeds 7.5 MB limit" } }, 413) };
      }
    }
  } catch (_) {
    return { ok: false, resp: jsonResp({ error: { message: "Failed to read request body" } }, 400) };
  }
  let body;
  try {
    body = JSON.parse(rawText);
  } catch (_) {
    return { ok: false, resp: jsonResp({ error: { message: "Invalid JSON body" } }, 400) };
  }
  if (!body || typeof body !== "object" || Array.isArray(body)) {
    return { ok: false, resp: jsonResp({ error: { message: "Invalid JSON body" } }, 400) };
  }
  return { ok: true, body };
}

function normalizeAndValidateBase64(input) {
  let clean = String(input || "").trim().replace(/\s+/g, "");
  if (!clean) return null;
  const rem = clean.length % 4;
  if (rem === 1) return null;
  if (!clean.includes("=") && (rem === 2 || rem === 3)) {
    clean += rem === 2 ? "==" : "=";
  }
  if (clean.length % 4 !== 0) return null;
  if (!/^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/.test(clean)) {
    return null;
  }
  return clean;
}

function decodeBase64ToBytes(b64) {
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) {
    out[i] = bin.charCodeAt(i);
  }
  return out;
}

function encodeBytesToBase64(bytes) {
  let bin = "";
  const chunk = 8192;
  for (let i = 0; i < bytes.length; i += chunk) {
    const sub = bytes.subarray(i, Math.min(bytes.length, i + chunk));
    bin += String.fromCharCode(...sub);
  }
  return btoa(bin);
}

function guessMimeFromFilename(name) {
  const lower = String(name || "").toLowerCase();
  if (lower.endsWith(".pdf")) return "application/pdf";
  if (lower.endsWith(".docx")) return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
  if (lower.endsWith(".xlsx")) return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
  if (lower.endsWith(".pptx")) return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
  if (lower.endsWith(".ods")) return "application/vnd.oasis.opendocument.spreadsheet";
  if (lower.endsWith(".odt")) return "application/vnd.oasis.opendocument.text";
  if (lower.endsWith(".odp")) return "application/vnd.oasis.opendocument.presentation";
  if (lower.endsWith(".csv")) return "text/csv";
  if (lower.endsWith(".html") || lower.endsWith(".htm")) return "text/html";
  if (lower.endsWith(".xml")) return "application/xml";
  if (lower.endsWith(".png")) return "image/png";
  if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
  if (lower.endsWith(".webp")) return "image/webp";
  return "application/octet-stream";
}

function messagesHaveMedia(messages) {
  if (!Array.isArray(messages)) return false;
  for (const m of messages) {
    if (m && Array.isArray(m.content)) {
      if (m.content.some(p => p && (p.type === "image_url" || p.image_url))) {
        return true;
      }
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
  if (res instanceof ReadableStream) {
    return new Uint8Array(await new Response(res).arrayBuffer());
  }
  if (res instanceof ArrayBuffer) {
    return new Uint8Array(res);
  }
  if (ArrayBuffer.isView(res)) {
    return new Uint8Array(res.buffer, res.byteOffset, res.byteLength);
  }
  return null;
}

export default {
  async fetch(request, env) {
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS });
    }
    const url = new URL(request.url);
    const path = url.pathname;

    if (path === "/" || path === "/health") {
      return jsonResp({
        ok: true,
        service: "auragram-ai",
        role: "ai-gateway",
        version: "45.6.0",
        workersAiReady: Boolean(env.AI),
        capabilities: {
          chat: true,
          vision: true,
          images: true,
          stt: true,
          tts: true,
          toMarkdown: true,
          embeddings: true
        },
        rateLimits: {
          chatPerMin: MAX_CHAT_PER_MIN,
          imagesPerMin: MAX_IMG_PER_MIN,
          audioPerMin: MAX_AUDIO_PER_MIN,
          ttsPerMin: MAX_TTS_PER_MIN,
          docsPerMin: MAX_DOC_PER_MIN,
          embeddingsPerMin: MAX_EMBED_PER_MIN
        },
        freeModels: [
          ...FREE_MODELS_LIST,
          "@cf/black-forest-labs/flux-1-schnell",
          "@cf/black-forest-labs/flux-2-klein-4b",
          "@cf/openai/whisper-large-v3-turbo",
          "@cf/deepgram/aura-2-en",
          "@cf/deepgram/aura-2-es",
          "@cf/baai/bge-m3"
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
      return jsonResp({ error: { message: "Missing or invalid Bearer token (min 12 chars)", type: "authentication_error" } }, 401);
    }
    const ipHash = await getIpHash(request);

    // ---- Free Cloudflare Image Generator (Flux 1 Schnell / Flux 2 Klein 4B) ----
    if (path === "/v1/images/generations" && request.method === "POST") {
      if (!env.AI) return jsonResp({ error: { message: "Workers AI binding not enabled." } }, 503);
      const preRl = checkRateLimit("pre_img", tokenHash, ipHash, 30);
      if (!preRl.allowed) {
        return jsonResp({ error: { message: `Rate limit reached. Wait ${preRl.retryAfterSec}s.` } }, 429, { "Retry-After": String(preRl.retryAfterSec) });
      }
      const parsed = await readValidatedJsonBody(request);
      if (!parsed.ok) return parsed.resp;
      const body = parsed.body;
      const prompt = String(body.prompt || "").trim();
      if (!prompt) return jsonResp({ error: { message: "Missing prompt" } }, 400);
      if (prompt.length > 2000) return jsonResp({ error: { message: "Prompt exceeds 2000 character limit" } }, 400);
      const reqModel = String(body.model || "@cf/black-forest-labs/flux-1-schnell").trim();
      const imgModel = ALLOWED_IMAGE_MODELS.has(reqModel) ? reqModel : "@cf/black-forest-labs/flux-1-schnell";

      const rl = checkRateLimit("img", tokenHash, ipHash, MAX_IMG_PER_MIN);
      if (!rl.allowed) {
        return jsonResp(
          { error: { message: `Image rate limit reached (${rl.scope}). Wait ${rl.retryAfterSec}s or configure an external AI key.` } },
          429,
          { "Retry-After": String(rl.retryAfterSec) }
        );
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
            multipart: {
              body: formResp.body,
              contentType: formResp.headers.get("content-type")
            }
          });
        } else {
          res = await env.AI.run(imgModel, { prompt, steps });
        }
        let b64 = res && res.image ? String(res.image) : "";
        if (!b64) {
          const bin = await normalizeBinaryOutput(res);
          if (bin && bin.length > 100) {
            b64 = encodeBytesToBase64(bin);
          }
        }
        if (!b64) return jsonResp({ error: { message: "Empty image output from Flux" } }, 500);
        return jsonResp({ created: Math.floor(Date.now() / 1000), model: imgModel, data: [{ b64_json: b64 }] });
      } catch (err) {
        return jsonResp({ error: { message: "Flux error: " + String(err && err.message || err) } }, 500);
      }
    }

    // ---- Free Cloudflare Natural AI Voice TTS (Deepgram Aura-2) ----
    if (path === "/v1/audio/speech" && request.method === "POST") {
      if (!env.AI) return jsonResp({ error: { message: "Workers AI binding not enabled." } }, 503);
      const preRl = checkRateLimit("pre_tts", tokenHash, ipHash, 45);
      if (!preRl.allowed) {
        return jsonResp({ error: { message: `Rate limit reached. Wait ${preRl.retryAfterSec}s.` } }, 429, { "Retry-After": String(preRl.retryAfterSec) });
      }
      const parsed = await readValidatedJsonBody(request);
      if (!parsed.ok) return parsed.resp;
      const body = parsed.body;
      const input = String(body.input || body.text || "").trim().slice(0, 1500);
      if (!input) return jsonResp({ error: { message: "Missing input text" } }, 400);

      const voiceRaw = String(body.voice || "en").trim().toLowerCase();
      const ttsModel = (voiceRaw === "es" || voiceRaw.includes("aura-2-es"))
        ? "@cf/deepgram/aura-2-es"
        : "@cf/deepgram/aura-2-en";
      const speaker = typeof body.speaker === "string" ? body.speaker.trim().slice(0, 32) : "";

      const rl = checkRateLimit("tts", tokenHash, ipHash, MAX_TTS_PER_MIN);
      if (!rl.allowed) {
        return jsonResp(
          { error: { message: `TTS rate limit reached (${rl.scope}). Wait ${rl.retryAfterSec}s.` } },
          429,
          { "Retry-After": String(rl.retryAfterSec) }
        );
      }
      try {
        const reqObj = { text: input, encoding: "mp3" };
        if (speaker) reqObj.speaker = speaker;
        const res = await env.AI.run(ttsModel, reqObj);
        let bytes = await normalizeBinaryOutput(res);
        if (!bytes && res && typeof res.audio === "string" && res.audio.length > 0) {
          bytes = decodeBase64ToBytes(res.audio);
        }
        if (!bytes || bytes.length < 32) {
          return jsonResp({ error: { message: "Empty TTS audio output" } }, 500);
        }
        return new Response(bytes, {
          status: 200,
          headers: {
            "Content-Type": "audio/mpeg",
            "X-Aura-Model": ttsModel,
            ...CORS
          }
        });
      } catch (err) {
        return jsonResp({ error: { message: "Aura-2 TTS error: " + String(err && err.message || err) } }, 500);
      }
    }

    // ---- Free Cloudflare Document-to-Markdown Converter (PDF/DOCX/XLSX/PPTX/CSV/HTML/Images) ----
    if (path === "/v1/documents/markdown" && request.method === "POST") {
      if (!env.AI) return jsonResp({ error: { message: "Workers AI binding not enabled." } }, 503);
      const preRl = checkRateLimit("pre_doc", tokenHash, ipHash, 36);
      if (!preRl.allowed) {
        return jsonResp({ error: { message: `Rate limit reached. Wait ${preRl.retryAfterSec}s.` } }, 429, { "Retry-After": String(preRl.retryAfterSec) });
      }
      const parsed = await readValidatedJsonBody(request);
      if (!parsed.ok) return parsed.resp;
      const body = parsed.body;
      const filename = String(body.filename || "document.txt").replace(/[/\\]+/g, "_").slice(0, 120) || "document.txt";
      const rawStripped = String(body.data_base64 || body.base64 || "").trim()
        .replace(/^data:[^;,]+(?:;[^;,]+)*;base64,/i, "");
      if (!rawStripped) return jsonResp({ error: { message: "Missing data_base64" } }, 400);
      if (rawStripped.length > 6_900_000) {
        return jsonResp({ error: { message: "Document exceeds 5 MB limit" } }, 413);
      }
      const rawB64 = normalizeAndValidateBase64(rawStripped);
      if (!rawB64) {
        return jsonResp({ error: { message: "Invalid base64 payload" } }, 400);
      }

      const rl = checkRateLimit("doc", tokenHash, ipHash, MAX_DOC_PER_MIN);
      if (!rl.allowed) {
        return jsonResp(
          { error: { message: `Document reader rate limit reached (${rl.scope}). Wait ${rl.retryAfterSec}s.` } },
          429,
          { "Retry-After": String(rl.retryAfterSec) }
        );
      }
      try {
        const bytes = decodeBase64ToBytes(rawB64);
        if (bytes.length > 5_000_000) {
          return jsonResp({ error: { message: "Decoded document exceeds 5 MB limit" } }, 413);
        }
        const mime = (typeof body.mime_type === "string" && body.mime_type.trim())
          ? body.mime_type.trim()
          : guessMimeFromFilename(filename);
        const blob = new Blob([bytes], { type: mime });
        const rawRes = await env.AI.toMarkdown([{ name: filename, blob }]);
        const item = Array.isArray(rawRes) ? rawRes[0] : rawRes;
        if (!item) {
          return jsonResp({ error: { message: "Empty response from toMarkdown" } }, 500);
        }
        if (item.format === "error" || item.error) {
          return jsonResp({ error: { message: "toMarkdown error: " + String(item.error || "unsupported format") } }, 422);
        }
        let markdown = String(item.data || item.markdown || "").trim();
        if (markdown.length > 60_000) {
          markdown = markdown.slice(0, 60_000) + "\n\n... [truncated at 60,000 chars]";
        }
        return jsonResp({
          ok: true,
          name: item.name || filename,
          format: item.format || "markdown",
          tokens: Number(item.tokens) || 0,
          markdown
        });
      } catch (err) {
        return jsonResp({ error: { message: "Document reader error: " + String(err && err.message || err) } }, 500);
      }
    }

    // ---- Free Cloudflare Multilingual Embeddings (BAAI BGE-M3) ----
    if (path === "/v1/embeddings" && request.method === "POST") {
      if (!env.AI) return jsonResp({ error: { message: "Workers AI binding not enabled." } }, 503);
      const preRl = checkRateLimit("pre_embed", tokenHash, ipHash, 90);
      if (!preRl.allowed) {
        return jsonResp({ error: { message: `Rate limit reached. Wait ${preRl.retryAfterSec}s.` } }, 429, { "Retry-After": String(preRl.retryAfterSec) });
      }
      const parsed = await readValidatedJsonBody(request);
      if (!parsed.ok) return parsed.resp;
      const body = parsed.body;
      const rawIn = body.input;
      if (Array.isArray(rawIn) && rawIn.length > 16) {
        return jsonResp({ error: { message: "Maximum 16 inputs per embeddings request" } }, 400);
      }
      const texts = Array.isArray(rawIn) ? rawIn.map(x => String(x || "").slice(0, 8192)) : (rawIn != null ? [String(rawIn).slice(0, 8192)] : []);
      if (texts.length === 0 || texts.every(t => !t.trim())) {
        return jsonResp({ error: { message: "Missing input text(s)" } }, 400);
      }

      const rl = checkRateLimit("embed", tokenHash, ipHash, MAX_EMBED_PER_MIN);
      if (!rl.allowed) {
        return jsonResp(
          { error: { message: `Embeddings rate limit reached (${rl.scope}). Wait ${rl.retryAfterSec}s.` } },
          429,
          { "Retry-After": String(rl.retryAfterSec) }
        );
      }
      try {
        const res = await env.AI.run("@cf/baai/bge-m3", { text: texts });
        const vecs = (res && Array.isArray(res.data)) ? res.data : [];
        return jsonResp({
          object: "list",
          model: "@cf/baai/bge-m3",
          data: vecs.map((embedding, index) => ({ object: "embedding", index, embedding }))
        });
      } catch (err) {
        return jsonResp({ error: { message: "Embeddings error: " + String(err && err.message || err) } }, 500);
      }
    }

    // ---- Free Cloudflare Whisper Large v3 Turbo Audio Transcription ----
    if (path === "/v1/audio/transcriptions" && request.method === "POST") {
      if (!env.AI) return jsonResp({ error: { message: "Workers AI binding not enabled." } }, 503);
      const preRl = checkRateLimit("pre_audio", tokenHash, ipHash, 30);
      if (!preRl.allowed) {
        return jsonResp({ error: { message: `Rate limit reached. Wait ${preRl.retryAfterSec}s.` } }, 429, { "Retry-After": String(preRl.retryAfterSec) });
      }
      const parsed = await readValidatedJsonBody(request);
      if (!parsed.ok) return parsed.resp;
      const body = parsed.body;

      const rawAudio = typeof body.audio === "string"
        ? body.audio
        : (typeof body.audio_base64 === "string" ? body.audio_base64 : "");
      if (!rawAudio.trim()) {
        return jsonResp({ error: { message: "Missing base64 audio" } }, 400);
      }
      const strippedAudio = rawAudio
        .trim()
        .replace(/^data:audio\/[^;,]+(?:;[^;,]+)*;base64,/i, "");
      if (strippedAudio.length > 6_000_000) {
        return jsonResp({ error: { message: "Audio payload exceeds 6 MB limit" } }, 413);
      }
      const cleanB64 = normalizeAndValidateBase64(strippedAudio);
      if (!cleanB64 || cleanB64.length < 16) {
        return jsonResp({ error: { message: "Invalid base64 audio payload" } }, 400);
      }

      const reqObj = { audio: cleanB64 };
      const rawLang = typeof body.language === "string" ? body.language.trim() : "";
      if (rawLang) {
        const iso2 = rawLang.split(/[-_]/)[0].trim().toLowerCase();
        if (/^[a-z]{2}$/.test(iso2)) {
          reqObj.language = iso2;
        }
      }
      if (body.task === "translate") {
        reqObj.task = "translate";
      }

      const rl = checkRateLimit("audio", tokenHash, ipHash, MAX_AUDIO_PER_MIN);
      if (!rl.allowed) {
        return jsonResp(
          { error: { message: `Audio transcription rate limit reached (${rl.scope}). Wait ${rl.retryAfterSec}s or configure a Groq key.` } },
          429,
          { "Retry-After": String(rl.retryAfterSec) }
        );
      }
      try {
        const res = await env.AI.run("@cf/openai/whisper-large-v3-turbo", reqObj);
        return jsonResp({
          text: String((res && res.text) || "").trim(),
          model: "@cf/openai/whisper-large-v3-turbo"
        });
      } catch (err) {
        return jsonResp({ error: { message: "Whisper error: " + String(err && err.message || err) } }, 500);
      }
    }

    // ---- Free Cloudflare Multi-Model OpenAI-Compatible AI Gateway (Text + Multimodal Vision) ----
    if ((path === "/v1/chat/completions" || path === "/ai/chat/completions") && request.method === "POST") {
      if (!env.AI) {
        return jsonResp({ error: { message: "Workers AI binding not enabled on this Worker." } }, 503);
      }
      const preRl = checkRateLimit("pre_chat", tokenHash, ipHash, 45);
      if (!preRl.allowed) {
        return jsonResp({ error: { message: `Rate limit reached. Wait ${preRl.retryAfterSec}s.` } }, 429, { "Retry-After": String(preRl.retryAfterSec) });
      }
      const parsed = await readValidatedJsonBody(request);
      if (!parsed.ok) return parsed.resp;
      const body = parsed.body;

      const rawRequestedModel = String(body.model || "@cf/meta/llama-3.3-70b-instruct-fp8-fast").trim();
      const requestedModel = DEPRECATED_MODEL_ALIASES[rawRequestedModel] || rawRequestedModel;
      if (!ALLOWED_AI_MODELS.has(requestedModel)) {
        return jsonResp({ error: { message: "Model not allowed: " + rawRequestedModel } }, 400);
      }
      if (!Array.isArray(body.messages) || body.messages.length === 0
          || !body.messages.every(m => m && typeof m === "object" && !Array.isArray(m))) {
        return jsonResp({ error: { message: "messages must be a non-empty array of message objects" } }, 400);
      }

      const hasMedia = messagesHaveMedia(body.messages);
      const effectiveModel = (hasMedia && !VISION_MODELS.has(requestedModel))
        ? "@cf/google/gemma-4-26b-a4b-it"
        : requestedModel;

      const rl = checkRateLimit("chat", tokenHash, ipHash, MAX_CHAT_PER_MIN);
      if (!rl.allowed) {
        return jsonResp(
          { error: { message: `AI rate limit reached (${rl.scope}). Wait ${rl.retryAfterSec}s or use OpenCode Free / your own API key.` } },
          429,
          { "Retry-After": String(rl.retryAfterSec) }
        );
      }
      try {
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
          max_tokens: Math.trunc(Math.min(Math.max(Number(body.max_tokens) || (REASONING_MODELS.has(effectiveModel) ? 3600 : 2400), 1), 4096))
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
          const cfStream = await env.AI.run(effectiveModel, { ...aiReq, stream: true });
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
                    model: effectiveModel,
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
          const text = typeof res === "string"
            ? res
            : (contentText
              ? contentText
              : (res && res.response != null
                ? (typeof res.response === "string" ? res.response : JSON.stringify(res.response))
                : reasoningText));
          const outDelta = { role: "assistant", content: contentText || (res && res.response != null ? (typeof res.response === "string" ? res.response : JSON.stringify(res.response)) : "") };
          if (reasoningText) outDelta.reasoning_content = reasoningText;
          const sseObj = {
            id: "cf-" + crypto.randomUUID().slice(0, 12),
            object: "chat.completion.chunk",
            created: Math.floor(Date.now() / 1000),
            model: effectiveModel,
            choices: [{ index: 0, delta: outDelta, finish_reason: "stop" }]
          };
          const sseBody = "data: " + JSON.stringify(sseObj) + "\n\ndata: [DONE]\n\n";
          return new Response(sseBody, {
            status: 200,
            headers: { "Content-Type": "text/event-stream; charset=utf-8", "Cache-Control": "no-cache", ...CORS }
          });
        }
        const res = await env.AI.run(effectiveModel, aiReq);
        const c0 = res && res.choices && res.choices[0];
        const m0 = c0 && c0.message;
        const contentText = (m0 && typeof m0.content === "string" && m0.content.trim()) ? m0.content : "";
        const reasoningText = (m0 && typeof m0.reasoning_content === "string" && m0.reasoning_content.trim())
          ? m0.reasoning_content
          : ((m0 && typeof m0.reasoning === "string" && m0.reasoning.trim()) ? m0.reasoning : "");
        const text = typeof res === "string"
          ? res
          : (contentText
            ? contentText
            : (res && res.response != null
              ? (typeof res.response === "string" ? res.response : JSON.stringify(res.response))
              : reasoningText));
        const msg = { role: "assistant", content: text || "" };
        if (reasoningText) msg.reasoning_content = reasoningText;
        const rawToolCalls = (res && Array.isArray(res.tool_calls) && res.tool_calls.length > 0)
          ? res.tool_calls
          : (m0 && Array.isArray(m0.tool_calls) && m0.tool_calls.length > 0 ? m0.tool_calls : null);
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
          model: effectiveModel,
          choices: [{ index: 0, message: msg, finish_reason: finishReason }]
        });
      } catch (err) {
        return jsonResp({ error: { message: "Cloudflare Workers AI error: " + String(err && err.message || err) } }, 500);
      }
    }

    return jsonResp({ error: { message: "Not found" } }, 404);
  }
};
