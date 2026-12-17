/**
 * AuraGram Dedicated Free AI Gateway Worker (v35.0.0)
 *
 * Strictly isolated from Telegram / Remote MCP relay (zero D1 binding, zero MCP tools):
 *   - Serves built-in Free Cloudflare Workers AI (7 chat/coding/reasoning models + Flux 1 Schnell + Whisper v3 Turbo)
 *   - Enforces fair per-device + secondary per-IP sliding-window rate limits with bounded memory
 *   - Validates request sizes and JSON payloads BEFORE consuming rate-limit quota
 *   - Every authenticated route requires Authorization: Bearer <ai-gateway-token> (min 12 chars)
 */

const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, Authorization, Accept"
};

const MAX_CHAT_PER_MIN = 12;
const MAX_IMG_PER_MIN = 3;
const MAX_AUDIO_PER_MIN = 6;
const WINDOW_MS = 60_000;
const MAX_BODY_BYTES = 6_500_000;
const MAX_RATE_BUCKETS = 5000;
const PRUNE_INTERVAL_MS = 15_000;

const ALLOWED_AI_MODELS = new Set([
  "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
  "@cf/qwen/qwen2.5-coder-32b-instruct",
  "@cf/deepseek-ai/deepseek-r1-distill-qwen-32b",
  "@cf/qwen/qwq-32b",
  "@cf/mistralai/mistral-small-3.1-24b-instruct",
  "@cf/google/gemma-3-12b-it",
  "@cf/meta/llama-3.1-8b-instruct-fast"
]);

const FREE_MODELS_LIST = [
  "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
  "@cf/qwen/qwen2.5-coder-32b-instruct",
  "@cf/deepseek-ai/deepseek-r1-distill-qwen-32b",
  "@cf/qwen/qwq-32b",
  "@cf/mistralai/mistral-small-3.1-24b-instruct",
  "@cf/google/gemma-3-12b-it",
  "@cf/meta/llama-3.1-8b-instruct-fast"
];

// In-isolate sliding-window timestamps keyed by "<bucket>:<tokenHash>" / "<bucket>:ip:<ipHash>"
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

function pruneRateBucketsIfNeeded(now) {
  const cutoff = now - WINDOW_MS;
  if (now - lastPruneAt >= PRUNE_INTERVAL_MS && rateBuckets.size > 128) {
    lastPruneAt = now;
    for (const [k, stamps] of rateBuckets.entries()) {
      const fresh = stamps.filter(t => t > cutoff);
      if (fresh.length === 0) rateBuckets.delete(k);
      else rateBuckets.set(k, fresh);
    }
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
    rateBuckets.set(tokKey, tokStamps);
    const retryAfterSec = Math.max(1, Math.ceil((tokStamps[0] + WINDOW_MS - now) / 1000));
    return { allowed: false, scope: "token", retryAfterSec };
  }

  const ipMax = maxPerMin * 4;
  const ipKey = ipHash && ipHash !== "unknown" ? (bucket + ":ip:" + ipHash) : null;
  const ipStamps = ipKey ? (rateBuckets.get(ipKey) || []).filter(t => t > cutoff) : null;
  if (ipKey && ipStamps.length >= ipMax) {
    rateBuckets.set(ipKey, ipStamps);
    const retryAfterSec = Math.max(1, Math.ceil((ipStamps[0] + WINDOW_MS - now) / 1000));
    return { allowed: false, scope: "ip", retryAfterSec };
  }

  tokStamps.push(now);
  rateBuckets.set(tokKey, tokStamps);
  if (ipKey) {
    ipStamps.push(now);
    rateBuckets.set(ipKey, ipStamps);
  }
  return { allowed: true, scope: "ok", retryAfterSec: 0 };
}

async function readValidatedJsonBody(request) {
  const clHeader = request.headers.get("Content-Length");
  if (clHeader !== null) {
    const cl = Number(clHeader);
    if (Number.isFinite(cl) && cl > MAX_BODY_BYTES) {
      return { ok: false, resp: jsonResp({ error: { message: "Payload exceeds 6.5 MB limit" } }, 413) };
    }
  }
  let rawText;
  try {
    rawText = await request.text();
  } catch (_) {
    return { ok: false, resp: jsonResp({ error: { message: "Failed to read request body" } }, 400) };
  }
  if (rawText.length > MAX_BODY_BYTES) {
    return { ok: false, resp: jsonResp({ error: { message: "Payload exceeds 6.5 MB limit" } }, 413) };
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
        version: "35.0.0",
        workersAiReady: Boolean(env.AI),
        rateLimits: { chatPerMin: MAX_CHAT_PER_MIN, imagesPerMin: MAX_IMG_PER_MIN, audioPerMin: MAX_AUDIO_PER_MIN },
        freeModels: [...FREE_MODELS_LIST, "@cf/black-forest-labs/flux-1-schnell", "@cf/openai/whisper-large-v3-turbo"]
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

    // ---- Free Cloudflare Flux 1 Schnell Image Generator ----
    if (path === "/v1/images/generations" && request.method === "POST") {
      if (!env.AI) return jsonResp({ error: { message: "Workers AI binding not enabled." } }, 503);
      const parsed = await readValidatedJsonBody(request);
      if (!parsed.ok) return parsed.resp;
      const body = parsed.body;
      const prompt = String(body.prompt || "").trim();
      if (!prompt) return jsonResp({ error: { message: "Missing prompt" } }, 400);

      const rl = checkRateLimit("img", tokenHash, ipHash, MAX_IMG_PER_MIN);
      if (!rl.allowed) {
        return jsonResp(
          { error: { message: `Image rate limit reached (${rl.scope}). Wait ${rl.retryAfterSec}s or configure an external AI key.` } },
          429,
          { "Retry-After": String(rl.retryAfterSec) }
        );
      }
      try {
        const steps = Math.min(Math.max(Number(body.steps) || 4, 1), 8);
        const res = await env.AI.run("@cf/black-forest-labs/flux-1-schnell", { prompt, steps });
        const b64 = res && res.image ? String(res.image) : "";
        if (!b64) return jsonResp({ error: { message: "Empty image output from Flux" } }, 500);
        return jsonResp({ created: Math.floor(Date.now() / 1000), data: [{ b64_json: b64 }] });
      } catch (err) {
        return jsonResp({ error: { message: "Flux error: " + String(err && err.message || err) } }, 500);
      }
    }

    // ---- Free Cloudflare Whisper Large v3 Turbo Audio Transcription ----
    if (path === "/v1/audio/transcriptions" && request.method === "POST") {
      if (!env.AI) return jsonResp({ error: { message: "Workers AI binding not enabled." } }, 503);
      const parsed = await readValidatedJsonBody(request);
      if (!parsed.ok) return parsed.resp;
      const body = parsed.body;

      const rawAudio = typeof body.audio === "string"
        ? body.audio
        : (typeof body.audio_base64 === "string" ? body.audio_base64 : "");
      if (!rawAudio.trim()) {
        return jsonResp({ error: { message: "Missing base64 audio" } }, 400);
      }
      const cleanB64 = rawAudio
        .trim()
        .replace(/^data:audio\/[^;,]+(?:;[^;,]+)*;base64,/i, "")
        .replace(/\s+/g, "");
      if (cleanB64.length > 6_000_000) {
        return jsonResp({ error: { message: "Audio payload exceeds 6 MB limit" } }, 413);
      }
      if (cleanB64.length < 16 || cleanB64.length % 4 === 1 || !/^[A-Za-z0-9+/]+=*$/.test(cleanB64)) {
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

    // ---- Free Cloudflare Multi-Model OpenAI-Compatible AI Gateway ----
    if ((path === "/v1/chat/completions" || path === "/ai/chat/completions") && request.method === "POST") {
      if (!env.AI) {
        return jsonResp({ error: { message: "Workers AI binding not enabled on this Worker." } }, 503);
      }
      const parsed = await readValidatedJsonBody(request);
      if (!parsed.ok) return parsed.resp;
      const body = parsed.body;

      const model = String(body.model || "@cf/meta/llama-3.3-70b-instruct-fp8-fast").trim();
      if (!ALLOWED_AI_MODELS.has(model)) {
        return jsonResp({ error: { message: "Model not allowed: " + model } }, 400);
      }
      if (!Array.isArray(body.messages) || body.messages.length === 0
          || !body.messages.every(m => m && typeof m === "object" && !Array.isArray(m))) {
        return jsonResp({ error: { message: "messages must be a non-empty array of message objects" } }, 400);
      }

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
              const hasMedia = m.content.some(p => p && (p.type === "image_url" || p.image_url));
              if (hasMedia) {
                outMsg.content = m.content;
              } else {
                outMsg.content = m.content.map(p => (p && typeof p.text === "string" ? p.text : "")).join("\n");
              }
            } else {
              outMsg.content = JSON.stringify(m.content || "");
            }
            if (Array.isArray(m.tool_calls)) outMsg.tool_calls = m.tool_calls;
            if (m.tool_call_id !== undefined) outMsg.tool_call_id = m.tool_call_id;
            return outMsg;
          }),
          max_tokens: Math.min(Math.max(Number(body.max_tokens) || 2400, 1), 4096)
        };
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
                const c0 = chunk.choices && chunk.choices[0];
                const d0 = c0 && c0.delta;
                const delta = (d0 && typeof d0.content === "string")
                  ? d0.content
                  : (typeof chunk.response === "string" ? chunk.response : "");
                const reasoningDelta = (d0 && typeof d0.reasoning_content === "string")
                  ? d0.reasoning_content
                  : (d0 && typeof d0.reasoning === "string" ? d0.reasoning : "");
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
          const text = typeof res === "string"
            ? res
            : (res && res.response != null
              ? (typeof res.response === "string" ? res.response : JSON.stringify(res.response))
              : (m0 ? (m0.content || m0.reasoning_content || m0.reasoning || "") : ""));
          const sseObj = {
            id: "cf-" + crypto.randomUUID().slice(0, 12),
            object: "chat.completion.chunk",
            created: Math.floor(Date.now() / 1000),
            model,
            choices: [{ index: 0, delta: { role: "assistant", content: text || "" }, finish_reason: "stop" }]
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
        const text = typeof res === "string"
          ? res
          : (res && res.response != null
            ? (typeof res.response === "string" ? res.response : JSON.stringify(res.response))
            : (m0 ? (m0.content || m0.reasoning_content || m0.reasoning || "") : ""));
        const msg = { role: "assistant", content: text || "" };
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
          model,
          choices: [{ index: 0, message: msg, finish_reason: finishReason }]
        });
      } catch (err) {
        return jsonResp({ error: { message: "Cloudflare Workers AI error: " + String(err && err.message || err) } }, 500);
      }
    }

    return jsonResp({ error: { message: "Not found" } }, 404);
  }
};
