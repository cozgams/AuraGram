/**
 * AuraGram Cloud Hub Worker (v40.0.0)
 * 100% Free Tier (Workers + D1 + Cron Triggers + Workers AI + Full Cloudflare Cloud Browser Rendering)
 *
 * Endpoints:
 *   GET  /health               Liveness & capabilities check
 *   POST /sites/publish        Publish up to 512 KB HTML/CSS/JS Mini App to instant HTTPS URL
 *   GET  /s/<slug>             Publicly serve published Mini App / website
 *   GET  /sites/list           List owner's published sites (Bearer isolated via SHA-256)
 *   DELETE /sites/<slug>       Delete an owner's published site
 *   POST /cron/create          Create 24/7 cloud automation (url_watch, crypto_alert, ai_digest)
 *   GET  /cron/list            List owner's cloud automations
 *   DELETE /cron/<id>          Delete an owner's cloud automation
 *   POST /cron/run/<id>        Execute an owner's cloud automation immediately
 *   POST /browser/render       Cloud Browser JS-rendered Markdown (Cloudflare Browser Rendering)
 *   POST /browser/screenshot   Cloud Browser desktop/mobile PNG screenshot
 *   POST /browser/pdf          Cloud Browser URL/HTML to downloadable PDF
 *   POST /browser/scrape       Cloud Browser CSS selector element extraction
 *   POST /browser/links        Cloud Browser page link extraction
 *   POST /browser/json         Cloud Browser AI-structured JSON extraction
 *   POST /browser/content      Cloud Browser post-JS rendered HTML
 *   scheduled()                15-minute Cloudflare Cron Trigger running due 24/7 automations -> ntfy.sh
 */

const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, DELETE, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, Authorization, Accept"
};

const MAX_SITE_BYTES = 524_288;
const MAX_SITES_PER_OWNER = 25;
const MAX_CRONS_PER_OWNER = 10;
const RESERVED_SLUGS = new Set(["api", "health", "admin", "sites", "cron", "browser", "s", "static", "assets"]);

const COIN_ALIASES = {
  btc: "bitcoin",
  eth: "ethereum",
  ton: "the-open-network",
  toncoin: "the-open-network",
  sol: "solana",
  not: "notcoin",
  dogs: "dogs-2",
  usdt: "tether",
  bnb: "binancecoin",
  trx: "tron",
  doge: "dogecoin",
  xrp: "ripple",
  ada: "cardano",
  sui: "sui"
};

const rateBuckets = new Map();
let lastPruneAt = 0;
let schemaInitialized = false;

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

async function getOwnerHash(request) {
  const auth = request.headers.get("Authorization") || "";
  const m = auth.match(/^Bearer\s+(.+)$/i);
  const raw = m ? m[1].trim() : "";
  if (!raw || raw.length < 12) return null;
  return await sha256Hex("auragram_hub_v1:" + raw);
}

async function getIpHash(request) {
  const ip = (request.headers.get("CF-Connecting-IP") || "").trim();
  if (!ip) return "unknown";
  return (await sha256Hex("auragram_hub_ip_v1:" + ip)).slice(0, 24);
}

function touchRate(k, arr) {
  rateBuckets.delete(k);
  rateBuckets.set(k, arr);
}

function pruneRates(now, force = false) {
  const cutoff = now - 60_000;
  if ((force || now - lastPruneAt >= 15_000) && rateBuckets.size > 128) {
    lastPruneAt = now;
    for (const [k, arr] of rateBuckets.entries()) {
      const fresh = arr.filter(t => t > cutoff);
      if (fresh.length === 0) rateBuckets.delete(k);
      else touchRate(k, fresh);
    }
  }
  if (rateBuckets.size > 4000 && !force) pruneRates(now, true);
  while (rateBuckets.size > 4000) {
    const oldest = rateBuckets.keys().next().value;
    if (oldest === undefined) break;
    rateBuckets.delete(oldest);
  }
}

function checkRate(bucket, ownerHash, maxPerMin, ipHash = "unknown") {
  const now = Date.now();
  const cutoff = now - 60_000;
  pruneRates(now);

  const k = bucket + ":" + ownerHash;
  const arr = (rateBuckets.get(k) || []).filter(t => t > cutoff);
  if (arr.length >= maxPerMin) {
    touchRate(k, arr);
    return Math.max(1, Math.ceil((arr[0] + 60_000 - now) / 1000));
  }

  const ipMax = maxPerMin * 4;
  const ipKey = ipHash && ipHash !== "unknown" ? (bucket + ":ip:" + ipHash) : null;
  const ipArr = ipKey ? (rateBuckets.get(ipKey) || []).filter(t => t > cutoff) : null;
  if (ipKey && ipArr.length >= ipMax) {
    touchRate(ipKey, ipArr);
    return Math.max(1, Math.ceil((ipArr[0] + 60_000 - now) / 1000));
  }

  arr.push(now);
  touchRate(k, arr);
  if (ipKey) {
    ipArr.push(now);
    touchRate(ipKey, ipArr);
  }
  return 0;
}

async function readJsonObject(request, maxBytes = 600_000) {
  const clHdr = request.headers.get("Content-Length");
  if (clHdr !== null) {
    const cl = Number(clHdr);
    if (Number.isFinite(cl) && cl > maxBytes) {
      return { ok: false, resp: jsonResp({ ok: false, error: `Payload exceeds ${Math.round(maxBytes / 1024)} KB limit` }, 413) };
    }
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
          return { ok: false, resp: jsonResp({ ok: false, error: `Payload exceeds ${Math.round(maxBytes / 1024)} KB limit` }, 413) };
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
        return { ok: false, resp: jsonResp({ ok: false, error: `Payload exceeds ${Math.round(maxBytes / 1024)} KB limit` }, 413) };
      }
    }
  } catch (_) {
    return { ok: false, resp: jsonResp({ ok: false, error: "Failed to read request body" }, 400) };
  }
  let body;
  try {
    body = JSON.parse(rawText);
  } catch (_) {
    return { ok: false, resp: jsonResp({ ok: false, error: "Invalid JSON body" }, 400) };
  }
  if (!body || typeof body !== "object" || Array.isArray(body)) {
    return { ok: false, resp: jsonResp({ ok: false, error: "Invalid JSON body" }, 400) };
  }
  return { ok: true, body };
}

async function ensureSchemaOnce(db) {
  if (schemaInitialized) return;
  await db.batch([
    db.prepare(`CREATE TABLE IF NOT EXISTS sites (
      slug TEXT PRIMARY KEY,
      owner_hash TEXT NOT NULL,
      title TEXT,
      html TEXT NOT NULL,
      size_bytes INTEGER NOT NULL,
      created_ms INTEGER NOT NULL,
      updated_ms INTEGER NOT NULL
    )`),
    db.prepare(`CREATE INDEX IF NOT EXISTS idx_sites_owner ON sites(owner_hash)`),
    db.prepare(`CREATE TABLE IF NOT EXISTS crons (
      id TEXT PRIMARY KEY,
      owner_hash TEXT NOT NULL,
      name TEXT NOT NULL,
      job_type TEXT NOT NULL,
      target TEXT NOT NULL,
      condition_expr TEXT,
      ntfy_topic TEXT NOT NULL,
      interval_minutes INTEGER NOT NULL,
      enabled INTEGER NOT NULL DEFAULT 1,
      last_state TEXT,
      last_status TEXT,
      last_run_ms INTEGER DEFAULT 0,
      next_run_ms INTEGER NOT NULL,
      created_ms INTEGER NOT NULL
    )`),
    db.prepare(`CREATE INDEX IF NOT EXISTS idx_crons_due ON crons(enabled, next_run_ms)`)
  ]);
  schemaInitialized = true;
}

function isPublicHttpUrl(rawUrl) {
  try {
    const u = new URL(String(rawUrl || "").trim());
    if (u.protocol !== "http:" && u.protocol !== "https:") return false;
    if (u.username || u.password) return false;
    const host = (u.hostname || "").toLowerCase().replace(/^\[|\]$/g, "");
    if (!host) return false;
    if (host === "localhost" || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal")) {
      return false;
    }
    if (host.includes(":")) {
      if (host === "::1" || host === "::" || /^(0+:){1,7}0*1?$/.test(host)
          || /^fe[89ab][0-9a-f]{0,2}:/.test(host) || /^f[cd][0-9a-f]{0,2}:/.test(host)) {
        return false;
      }
      if (host.startsWith("::ffff:")) {
        const mapped = host.slice(7);
        if (!isPublicHttpUrl("http://" + mapped + "/")) return false;
      }
      return true;
    }
    const ipv4 = host.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);
    if (ipv4) {
      const a = Number(ipv4[1]);
      const b = Number(ipv4[2]);
      if (a === 0 || a === 10 || a === 127 || a >= 224) return false;
      if (a === 169 && b === 254) return false;
      if (a === 172 && b >= 16 && b <= 31) return false;
      if (a === 192 && b === 168) return false;
      if (a === 100 && b >= 64 && b <= 127) return false;
    }
    // Reject decimal/hex/octal single-integer hostnames (e.g., 2130706433, 0x7f000001)
    if (/^(0x[0-9a-f]+|0[0-7]+|\d+)$/i.test(host)) return false;
    return host.includes(".");
  } catch (_) {
    return false;
  }
}

async function safeFetchText(rawUrl, maxBytes = 128_000, timeoutMs = 10_000) {
  let current = String(rawUrl || "").trim();
  for (let hop = 0; hop < 5; hop++) {
    if (!isPublicHttpUrl(current)) {
      throw new Error(hop === 0 ? "URL blocked or invalid" : "Redirect target blocked or invalid");
    }
    const res = await fetch(current, {
      redirect: "manual",
      signal: AbortSignal.timeout(timeoutMs),
      headers: { "User-Agent": "AuraGram-Hub/37.0.0" }
    });
    if (res.status >= 300 && res.status < 400) {
      try { await res.body?.cancel(); } catch (_) {}
      const loc = res.headers.get("Location");
      if (!loc) throw new Error("Redirect missing Location");
      current = new URL(loc, current).toString();
      continue;
    }
    if (!res.ok) {
      try { await res.body?.cancel(); } catch (_) {}
      throw new Error("Fetch HTTP " + res.status);
    }
    if (!res.body || typeof res.body.getReader !== "function") {
      return (await res.text()).slice(0, maxBytes);
    }
    const reader = res.body.getReader();
    const chunks = [];
    let total = 0;
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      if (!value) continue;
      const room = maxBytes - total;
      if (room <= 0) {
        try { await reader.cancel(); } catch (_) {}
        break;
      }
      if (value.byteLength > room) {
        chunks.push(value.subarray(0, room));
        total += room;
        try { await reader.cancel(); } catch (_) {}
        break;
      }
      chunks.push(value);
      total += value.byteLength;
    }
    const out = new Uint8Array(total);
    let off = 0;
    for (const c of chunks) {
      out.set(c, off);
      off += c.byteLength;
    }
    return new TextDecoder("utf-8", { fatal: false }).decode(out);
  }
  throw new Error("Too many redirects");
}

function isValidNtfyTopic(topic) {
  const t = String(topic || "").trim();
  return !t.includes("..") && /^[A-Za-z0-9][A-Za-z0-9._-]{1,63}$/.test(t);
}

function sanitizeSlug(raw) {
  if (!raw) return "";
  return String(raw).trim().toLowerCase()
    .replace(/[^a-z0-9-]+/g, "-")
    .replace(/^-+|-+$/g, "")
    .slice(0, 48);
}

function stripHtmlSimple(html) {
  return String(html || "")
    .replace(/<script\b[^>]*>[\s\S]*?<\/script>/gi, " ")
    .replace(/<style\b[^>]*>[\s\S]*?<\/style>/gi, " ")
    .replace(/<[^>]+>/g, " ")
    .replace(/&nbsp;/gi, " ")
    .replace(/&amp;/gi, "&")
    .replace(/&lt;/gi, "<")
    .replace(/&gt;/gi, ">")
    .replace(/\s+/g, " ")
    .trim();
}

async function sendNtfy(topic, title, message, priority = 3) {
  if (!isValidNtfyTopic(topic) || !message) return false;
  try {
    const resp = await fetch("https://ntfy.sh", {
      method: "POST",
      signal: AbortSignal.timeout(8000),
      headers: {
        "Content-Type": "application/json; charset=utf-8",
        "User-Agent": "AuraGram-Hub/37.0.0"
      },
      body: JSON.stringify({
        topic: topic.trim(),
        title: String(title || "AuraGram Cloud Cron").slice(0, 120),
        message: String(message).slice(0, 3800),
        priority,
        tags: ["robot", "cloud"]
      })
    });
    return resp.ok;
  } catch (_) {
    return false;
  }
}

async function executeCronJob(env, job) {
  const jobType = job.job_type;
  const target = String(job.target || "").trim();
  const cond = String(job.condition_expr || "").trim();
  const prevState = String(job.last_state || "");
  let triggered = false;
  let newState = prevState;
  let statusText = "OK";
  let alertTitle = job.name;
  let alertBody = "";

  try {
    if (jobType === "crypto_alert") {
      const tokens = target.split(/[,\s]+/).filter(Boolean).slice(0, 5);
      const ids = tokens.map(t => COIN_ALIASES[t.toLowerCase()] || t.toLowerCase()).join(",");
      if (!ids) throw new Error("No coin specified");
      const cgUrl = `https://api.coingecko.com/api/v3/simple/price?ids=${encodeURIComponent(ids)}&vs_currencies=usd&include_24hr_change=true`;
      const res = await fetch(cgUrl, {
        signal: AbortSignal.timeout(10000),
        headers: { "User-Agent": "AuraGram-Hub/37.0.0" }
      });
      if (!res.ok) throw new Error("CoinGecko HTTP " + res.status);
      const data = await res.json();
      const firstId = ids.split(",")[0];
      const firstObj = data[firstId];
      if (!firstObj || typeof firstObj.usd !== "number") {
        throw new Error("Coin not found: " + firstId);
      }
      const price = firstObj.usd;
      newState = String(price);
      const lines = [];
      for (const cid of Object.keys(data)) {
        const p = data[cid];
        if (!p || typeof p.usd !== "number") continue;
        const chg = typeof p.usd_24h_change === "number" ? ` (${p.usd_24h_change >= 0 ? "+" : ""}${p.usd_24h_change.toFixed(2)}%)` : "";
        lines.push(`${cid}: $${p.usd}${chg}`);
      }
      const lowerCond = cond.toLowerCase();
      if (lowerCond.startsWith("above:")) {
        const rawVal = lowerCond.slice(6).trim();
        const thresh = rawVal ? Number(rawVal) : NaN;
        if (!Number.isFinite(thresh)) throw new Error("Invalid price threshold");
        triggered = price > thresh;
        statusText = triggered ? `Triggered > ${thresh} ($${price})` : `Holding $${price} (target > ${thresh})`;
      } else if (lowerCond.startsWith("below:")) {
        const rawVal = lowerCond.slice(6).trim();
        const thresh = rawVal ? Number(rawVal) : NaN;
        if (!Number.isFinite(thresh)) throw new Error("Invalid price threshold");
        triggered = price < thresh;
        statusText = triggered ? `Triggered < ${thresh} ($${price})` : `Holding $${price} (target < ${thresh})`;
      } else {
        triggered = true;
        statusText = `Price check: $${price}`;
      }
      alertBody = `${statusText}\n${lines.join("\n")}`;
    } else if (jobType === "url_watch") {
      const raw = await safeFetchText(target, 128_000, 10_000);
      const text = stripHtmlSimple(raw);
      newState = await sha256Hex(text);
      const lowerCond = cond.toLowerCase();
      if (lowerCond.startsWith("contains:")) {
        const needle = cond.slice(9).trim();
        const found = needle.length > 0 && text.toLowerCase().includes(needle.toLowerCase());
        triggered = found && prevState !== ("matched:" + needle);
        if (found) newState = "matched:" + needle;
        statusText = found ? `Matched "${needle}"` : `Waiting for "${needle}"`;
        alertBody = `${statusText} on ${target}`;
      } else {
        if (!prevState) {
          statusText = "Baseline snapshot saved";
        } else if (prevState !== newState) {
          triggered = true;
          statusText = "Page content changed!";
          alertBody = `Change detected at ${target}\nSnippet: ${text.slice(0, 280)}`;
        } else {
          statusText = "Unchanged";
        }
      }
    } else if (jobType === "ai_digest") {
      if (!env.AI) throw new Error("Workers AI not enabled");
      const raw = await safeFetchText(target, 96_000, 10_000);
      const text = stripHtmlSimple(raw).slice(0, 6000);
      const hash = await sha256Hex(text);
      newState = hash;
      const aiRes = await env.AI.run("@cf/meta/llama-3.1-8b-instruct-fast", {
        messages: [
          { role: "system", content: "Summarize the key updates or facts from this web page in 3 ultra-concise bullet points." },
          { role: "user", content: (cond ? `Focus: ${cond}\n\n` : "") + text }
        ],
        max_tokens: 350
      });
      const summary = String((aiRes && aiRes.response) || "").trim();
      triggered = Boolean(summary);
      statusText = summary ? (job.ntfy_topic ? "AI digest sent" : "AI digest ready (no ntfy topic)") : "Empty AI summary";
      alertBody = `${target}\n\n${summary}`;
    } else {
      throw new Error("Unsupported job type: " + jobType);
    }

    if (triggered && alertBody && job.ntfy_topic) {
      const sent = await sendNtfy(job.ntfy_topic, alertTitle, alertBody, 3);
      if (!sent) {
        return {
          ok: false,
          triggered: false,
          newState: prevState,
          statusText: "Alert delivery failed (ntfy)",
          detail: "ntfy.sh delivery failed"
        };
      }
    }
    return { ok: true, triggered, newState, statusText, detail: alertBody || statusText };
  } catch (err) {
    return { ok: false, triggered: false, newState: prevState, statusText: "Error: " + String(err && err.message || err), detail: String(err && err.message || err) };
  }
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
        service: "auragram-hub",
        version: "40.0.0",
        d1Ready: Boolean(env.DB),
        aiReady: Boolean(env.AI),
        browserRenderingReady: Boolean(env.CF_BR_TOKEN && env.CF_ACCOUNT_ID),
        browserEndpoints: ["render", "screenshot", "pdf", "scrape", "links", "json", "content"]
      });
    }

    // ---- Public Live Site Serving (GET /s/<slug>) ----
    if (path.startsWith("/s/") && request.method === "GET") {
      if (!env.DB) return new Response("Database unavailable", { status: 503 });
      await ensureSchemaOnce(env.DB);
      const slug = sanitizeSlug(path.slice(3));
      if (!slug || RESERVED_SLUGS.has(slug)) {
        return new Response("Site not found", { status: 404 });
      }
      const row = await env.DB.prepare(`SELECT html, title FROM sites WHERE slug = ?`).bind(slug).first();
      if (!row) {
        return new Response("<h1>404 · Site Not Found</h1><p>No published AuraGram app exists at this URL.</p>", {
          status: 404,
          headers: { "Content-Type": "text/html; charset=utf-8" }
        });
      }
      return new Response(row.html, {
        status: 200,
        headers: {
          "Content-Type": "text/html; charset=utf-8",
          "Cache-Control": "public, max-age=30",
          "X-Content-Type-Options": "nosniff",
          "Referrer-Policy": "no-referrer",
          "Cross-Origin-Opener-Policy": "same-origin",
          "Content-Security-Policy": "sandbox allow-scripts allow-forms allow-popups allow-downloads; default-src 'self' 'unsafe-inline' 'unsafe-eval' https: data: blob:; frame-ancestors https://web.telegram.org https://*.telegram.org;"
        }
      });
    }

    // ---- Authenticated Routes (Bearer token -> SHA-256 owner isolation) ----
    const ownerHash = await getOwnerHash(request);
    if (!ownerHash) {
      return jsonResp({ ok: false, error: "Missing or invalid Bearer token (min 12 chars)" }, 401);
    }
    const ipHash = await getIpHash(request);
    if (!env.DB) {
      return jsonResp({ ok: false, error: "D1 binding not available" }, 503);
    }
    await ensureSchemaOnce(env.DB);

    // ---- Publish Site / Mini App ----
    if (path === "/sites/publish" && request.method === "POST") {
      const waitSec = checkRate("site_pub", ownerHash, 15, ipHash);
      if (waitSec > 0) return jsonResp({ ok: false, error: `Rate limit reached. Retry in ${waitSec}s.` }, 429, { "Retry-After": String(waitSec) });

      const parsed = await readJsonObject(request, MAX_SITE_BYTES + 32_768);
      if (!parsed.ok) return parsed.resp;
      const body = parsed.body;
      const html = typeof body.html === "string" ? body.html : "";
      if (!html.trim()) return jsonResp({ ok: false, error: "Missing HTML content" }, 400);
      const byteLen = new TextEncoder().encode(html).length;
      if (byteLen > MAX_SITE_BYTES) {
        return jsonResp({ ok: false, error: `HTML exceeds ${MAX_SITE_BYTES / 1024} KB free limit` }, 413);
      }

      let slug = sanitizeSlug(body.slug);
      if (body.slug && (!slug || slug.length < 3 || RESERVED_SLUGS.has(slug))) {
        return jsonResp({ ok: false, error: "Invalid slug (use 3-48 lowercase letters, digits, hyphens)" }, 400);
      }
      if (!slug) {
        slug = "app-" + crypto.randomUUID().slice(0, 8);
      }
      const title = String(body.title || slug).replace(/[\r\n]+/g, " ").trim().slice(0, 80) || slug;

      const existing = await env.DB.prepare(`SELECT owner_hash FROM sites WHERE slug = ?`).bind(slug).first();
      if (existing && existing.owner_hash !== ownerHash) {
        return jsonResp({ ok: false, error: `Slug '${slug}' is already claimed by another device.` }, 409);
      }
      if (!existing) {
        const cnt = await env.DB.prepare(`SELECT COUNT(*) AS c FROM sites WHERE owner_hash = ?`).bind(ownerHash).first();
        if (cnt && Number(cnt.c) >= MAX_SITES_PER_OWNER) {
          return jsonResp({ ok: false, error: `Free limit of ${MAX_SITES_PER_OWNER} published sites reached. Delete an old site first.` }, 429);
        }
      }

      const now = Date.now();
      const upRes = await env.DB.prepare(
        `INSERT INTO sites (slug, owner_hash, title, html, size_bytes, created_ms, updated_ms) VALUES (?, ?, ?, ?, ?, ?, ?)
         ON CONFLICT(slug) DO UPDATE SET title = excluded.title, html = excluded.html, size_bytes = excluded.size_bytes, updated_ms = excluded.updated_ms
         WHERE sites.owner_hash = excluded.owner_hash`
      ).bind(slug, ownerHash, title, html, byteLen, now, now).run();
      if (!upRes || !upRes.meta || (upRes.meta.changes || 0) === 0) {
        return jsonResp({ ok: false, error: `Slug '${slug}' is already claimed by another device.` }, 409);
      }

      return jsonResp({
        ok: true,
        slug,
        title,
        sizeBytes: byteLen,
        url: `${url.origin}/s/${slug}`
      });
    }

    if (path === "/sites/list" && request.method === "GET") {
      const rows = await env.DB.prepare(
        `SELECT slug, title, size_bytes, created_ms, updated_ms FROM sites WHERE owner_hash = ? ORDER BY updated_ms DESC LIMIT 50`
      ).bind(ownerHash).all();
      const sites = (rows.results || []).map(r => ({
        slug: r.slug,
        title: r.title,
        sizeBytes: r.size_bytes,
        updatedMs: r.updated_ms,
        url: `${url.origin}/s/${r.slug}`
      }));
      return jsonResp({ ok: true, sites });
    }

    if (path.startsWith("/sites/") && request.method === "DELETE") {
      const slug = sanitizeSlug(path.slice(7));
      if (!slug) return jsonResp({ ok: false, error: "Invalid slug" }, 400);
      const res = await env.DB.prepare(`DELETE FROM sites WHERE slug = ? AND owner_hash = ?`).bind(slug, ownerHash).run();
      const changes = (res && res.meta && res.meta.changes) || 0;
      if (changes === 0) return jsonResp({ ok: false, error: "Site not found or not owned by this device" }, 404);
      return jsonResp({ ok: true, slug, deleted: true });
    }

    // ---- 24/7 Cloud Cron Automations ----
    if (path === "/cron/create" && request.method === "POST") {
      const waitSec = checkRate("cron_create", ownerHash, 10, ipHash);
      if (waitSec > 0) return jsonResp({ ok: false, error: `Rate limit reached. Retry in ${waitSec}s.` }, 429, { "Retry-After": String(waitSec) });

      const parsed = await readJsonObject(request, 32_768);
      if (!parsed.ok) return parsed.resp;
      const body = parsed.body;
      const name = String(body.name || "").replace(/[\r\n]+/g, " ").trim().slice(0, 64);
      const jobType = String(body.type || "").trim().toLowerCase();
      const target = String(body.target || "").trim().slice(0, 500);
      const condition = String(body.condition || "").trim().slice(0, 120);
      const ntfyTopic = String(body.ntfyTopic || "").trim();
      const intervalMin = Math.round(Math.min(1440, Math.max(15, Number(body.intervalMinutes) || 60)));

      if (!name || !target) return jsonResp({ ok: false, error: "name and target are required" }, 400);
      if (jobType !== "url_watch" && jobType !== "crypto_alert" && jobType !== "ai_digest") {
        return jsonResp({ ok: false, error: "type must be url_watch, crypto_alert, or ai_digest" }, 400);
      }
      if ((jobType === "url_watch" || jobType === "ai_digest") && !isPublicHttpUrl(target)) {
        return jsonResp({ ok: false, error: "target must be a valid public http(s) URL" }, 400);
      }
      if (ntfyTopic && !isValidNtfyTopic(ntfyTopic)) {
        return jsonResp({ ok: false, error: "Invalid ntfyTopic format" }, 400);
      }
      if (jobType === "crypto_alert") {
        const lc = condition.toLowerCase();
        if (lc.startsWith("above:") || lc.startsWith("below:")) {
          const rawVal = lc.slice(6).trim();
          const thresh = rawVal ? Number(rawVal) : NaN;
          if (!Number.isFinite(thresh)) {
            return jsonResp({ ok: false, error: "Condition 'above:<num>' / 'below:<num>' requires a numeric threshold" }, 400);
          }
        }
      }

      const cnt = await env.DB.prepare(`SELECT COUNT(*) AS c FROM crons WHERE owner_hash = ?`).bind(ownerHash).first();
      if (cnt && Number(cnt.c) >= MAX_CRONS_PER_OWNER) {
        return jsonResp({ ok: false, error: `Maximum ${MAX_CRONS_PER_OWNER} 24/7 cloud crons allowed per device.` }, 429);
      }

      const id = "cron_" + crypto.randomUUID().slice(0, 8);
      const now = Date.now();
      const nextRunMs = now + intervalMin * 60_000;
      await env.DB.prepare(
        `INSERT INTO crons (id, owner_hash, name, job_type, target, condition_expr, ntfy_topic, interval_minutes, enabled, last_state, last_status, last_run_ms, next_run_ms, created_ms)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, '', 'Scheduled (waiting first tick)', 0, ?, ?)`
      ).bind(id, ownerHash, name, jobType, target, condition, ntfyTopic, intervalMin, nextRunMs, now).run();

      return jsonResp({
        ok: true,
        id,
        name,
        type: jobType,
        target,
        intervalMinutes: intervalMin,
        nextRunMs
      });
    }

    if (path === "/cron/list" && request.method === "GET") {
      const rows = await env.DB.prepare(
        `SELECT id, name, job_type, target, condition_expr, ntfy_topic, interval_minutes, enabled, last_status, last_run_ms, next_run_ms
         FROM crons WHERE owner_hash = ? ORDER BY created_ms DESC LIMIT 30`
      ).bind(ownerHash).all();
      return jsonResp({ ok: true, crons: rows.results || [] });
    }

    if (path.startsWith("/cron/run/") && request.method === "POST") {
      const waitSec = checkRate("cron_run", ownerHash, 6, ipHash);
      if (waitSec > 0) return jsonResp({ ok: false, error: `Cron run rate limit reached. Retry in ${waitSec}s.` }, 429, { "Retry-After": String(waitSec) });

      const id = path.slice(10).trim();
      const job = await env.DB.prepare(`SELECT * FROM crons WHERE id = ? AND owner_hash = ?`).bind(id, ownerHash).first();
      if (!job) return jsonResp({ ok: false, error: "Cloud cron not found" }, 404);
      const outcome = await executeCronJob(env, job);
      const now = Date.now();
      const nextMs = now + Math.max(15, Number(job.interval_minutes) || 60) * 60_000;
      await env.DB.prepare(
        `UPDATE crons SET last_state = ?, last_status = ?, last_run_ms = ?, next_run_ms = ? WHERE id = ?`
      ).bind(outcome.newState, outcome.statusText.slice(0, 160), now, nextMs, job.id).run();
      return jsonResp({ ok: outcome.ok, id: job.id, triggered: outcome.triggered, status: outcome.statusText, detail: outcome.detail });
    }

    if (path.startsWith("/cron/") && request.method === "DELETE") {
      const id = path.slice(6).trim();
      if (!id) return jsonResp({ ok: false, error: "Invalid cron id" }, 400);
      const res = await env.DB.prepare(`DELETE FROM crons WHERE id = ? AND owner_hash = ?`).bind(id, ownerHash).run();
      const changes = (res && res.meta && res.meta.changes) || 0;
      if (changes === 0) return jsonResp({ ok: false, error: "Cloud cron not found" }, 404);
      return jsonResp({ ok: true, id, deleted: true });
    }

    // ---- Cloudflare Cloud Browser Rendering Suite (Zero-Key Free 10 min/day) ----
    if (path.startsWith("/browser/") && request.method === "POST") {
      if (!env.CF_BR_TOKEN || !env.CF_ACCOUNT_ID) {
        return jsonResp({ ok: false, error: "Browser Rendering not enabled" }, 503);
      }
      const waitSec = checkRate("br", ownerHash, 10, ipHash);
      if (waitSec > 0) return jsonResp({ ok: false, error: `Browser Rendering rate limit reached. Retry in ${waitSec}s.` }, 429, { "Retry-After": String(waitSec) });

      const sub = path.slice(9).trim();
      const maxReqBytes = sub === "pdf" ? 262_144 : 32_768;
      const parsed = await readJsonObject(request, maxReqBytes);
      if (!parsed.ok) return parsed.resp;
      const body = parsed.body;
      const targetUrl = String(body.url || "").trim();
      const rawHtml = typeof body.html === "string" ? body.html.slice(0, 220_000) : "";

      if (sub !== "pdf" || !rawHtml) {
        if (!isPublicHttpUrl(targetUrl)) {
          return jsonResp({ ok: false, error: "Invalid or blocked URL" }, 400);
        }
      }

      const cfBase = `https://api.cloudflare.com/client/v4/accounts/${env.CF_ACCOUNT_ID}/browser-rendering`;
      const cfHeaders = {
        "Authorization": `Bearer ${env.CF_BR_TOKEN}`,
        "Content-Type": "application/json"
      };
      const bytesToB64 = (u8) => {
        let bin = "";
        for (let i = 0; i < u8.length; i += 0x8000) {
          bin += String.fromCharCode(...u8.subarray(i, i + 0x8000));
        }
        return btoa(bin);
      };

      try {
        if (sub === "render") {
          const cfResp = await fetch(`${cfBase}/markdown`, {
            method: "POST",
            signal: AbortSignal.timeout(22000),
            headers: cfHeaders,
            body: JSON.stringify({ url: targetUrl })
          });
          const raw = await cfResp.json().catch(() => null);
          if (!cfResp.ok || !raw || !raw.success || !raw.result) {
            return jsonResp({ ok: false, error: "Browser Rendering unavailable or daily free quota exhausted" }, 503);
          }
          return jsonResp({ ok: true, markdown: String(raw.result).slice(0, 60_000) });
        }

        if (sub === "screenshot") {
          const w = Math.min(1440, Math.max(320, Math.trunc(Number(body.width) || 1280)));
          const h = Math.min(1440, Math.max(480, Math.trunc(Number(body.height) || 800)));
          const fullPage = Boolean(body.fullPage);
          const payload = {
            url: targetUrl,
            viewport: { width: w, height: h },
            screenshotOptions: { fullPage, type: "png" },
            gotoOptions: { waitUntil: "networkidle2", timeout: 18000 }
          };
          const cfResp = await fetch(`${cfBase}/screenshot`, {
            method: "POST",
            signal: AbortSignal.timeout(25000),
            headers: cfHeaders,
            body: JSON.stringify(payload)
          });
          if (!cfResp.ok) {
            const errTxt = await cfResp.text().catch(() => "");
            return jsonResp({ ok: false, error: "Cloud screenshot failed (HTTP " + cfResp.status + "): " + errTxt.slice(0, 180) }, 503);
          }
          const buf = new Uint8Array(await cfResp.arrayBuffer());
          if (buf.byteLength === 0 || buf.byteLength > 4_500_000) {
            return jsonResp({ ok: false, error: "Screenshot empty or exceeds 4.5 MB cap" }, 502);
          }
          return jsonResp({
            ok: true,
            contentType: "image/png",
            width: w,
            height: h,
            sizeBytes: buf.byteLength,
            base64: bytesToB64(buf)
          });
        }

        if (sub === "pdf") {
          const payload = rawHtml
            ? { html: rawHtml, pdfOptions: { printBackground: true, landscape: Boolean(body.landscape) } }
            : { url: targetUrl, pdfOptions: { printBackground: true, landscape: Boolean(body.landscape) }, gotoOptions: { waitUntil: "networkidle2", timeout: 18000 } };
          const cfResp = await fetch(`${cfBase}/pdf`, {
            method: "POST",
            signal: AbortSignal.timeout(25000),
            headers: cfHeaders,
            body: JSON.stringify(payload)
          });
          if (!cfResp.ok) {
            const errTxt = await cfResp.text().catch(() => "");
            return jsonResp({ ok: false, error: "Cloud PDF failed (HTTP " + cfResp.status + "): " + errTxt.slice(0, 180) }, 503);
          }
          const buf = new Uint8Array(await cfResp.arrayBuffer());
          if (buf.byteLength === 0 || buf.byteLength > 5_000_000) {
            return jsonResp({ ok: false, error: "PDF empty or exceeds 5 MB cap" }, 502);
          }
          return jsonResp({
            ok: true,
            contentType: "application/pdf",
            sizeBytes: buf.byteLength,
            base64: bytesToB64(buf)
          });
        }

        if (sub === "links") {
          const cfResp = await fetch(`${cfBase}/links`, {
            method: "POST",
            signal: AbortSignal.timeout(22000),
            headers: cfHeaders,
            body: JSON.stringify({
              url: targetUrl,
              visibleLinksOnly: body.visibleLinksOnly !== false,
              excludeExternalLinks: Boolean(body.excludeExternalLinks)
            })
          });
          const raw = await cfResp.json().catch(() => null);
          if (!cfResp.ok || !raw || !raw.success) {
            return jsonResp({ ok: false, error: "Cloud links extraction failed" }, 503);
          }
          const links = Array.isArray(raw.result) ? raw.result.slice(0, 150) : [];
          return jsonResp({ ok: true, count: links.length, links });
        }

        if (sub === "scrape") {
          const rawSels = Array.isArray(body.selectors) ? body.selectors : (body.selector ? [body.selector] : ["h1, h2, h3, p, a"]);
          const elements = rawSels.slice(0, 12).map(s => ({ selector: String(s || "").trim().slice(0, 160) })).filter(e => e.selector);
          const cfResp = await fetch(`${cfBase}/scrape`, {
            method: "POST",
            signal: AbortSignal.timeout(22000),
            headers: cfHeaders,
            body: JSON.stringify({ url: targetUrl, elements })
          });
          const raw = await cfResp.json().catch(() => null);
          if (!cfResp.ok || !raw || !raw.success) {
            return jsonResp({ ok: false, error: "Cloud scrape failed" }, 503);
          }
          return jsonResp({ ok: true, result: raw.result });
        }

        if (sub === "json") {
          const prompt = String(body.prompt || "Extract the main title, key facts, and structured items from this page.").trim().slice(0, 600);
          const cfResp = await fetch(`${cfBase}/json`, {
            method: "POST",
            signal: AbortSignal.timeout(25000),
            headers: cfHeaders,
            body: JSON.stringify({ url: targetUrl, prompt })
          });
          const raw = await cfResp.json().catch(() => null);
          if (!cfResp.ok || !raw || !raw.success) {
            return jsonResp({ ok: false, error: "Cloud JSON extraction failed" }, 503);
          }
          return jsonResp({ ok: true, result: raw.result });
        }

        if (sub === "content") {
          const cfResp = await fetch(`${cfBase}/content`, {
            method: "POST",
            signal: AbortSignal.timeout(22000),
            headers: cfHeaders,
            body: JSON.stringify({ url: targetUrl })
          });
          const raw = await cfResp.json().catch(() => null);
          if (!cfResp.ok || !raw || !raw.success) {
            return jsonResp({ ok: false, error: "Cloud HTML content failed" }, 503);
          }
          return jsonResp({ ok: true, html: String(raw.result || "").slice(0, 120_000) });
        }

        return jsonResp({ ok: false, error: "Unknown /browser/ endpoint: " + sub }, 404);
      } catch (err) {
        return jsonResp({ ok: false, error: "Browser Rendering error: " + String(err && err.message || err) }, 503);
      }
    }

    return jsonResp({ ok: false, error: "Not found" }, 404);
  },

  async scheduled(event, env, ctx) {
    if (!env.DB) return;
    await ensureSchemaOnce(env.DB);
    const now = Date.now();
    const due = await env.DB.prepare(
      `SELECT * FROM crons WHERE enabled = 1 AND next_run_ms <= ? ORDER BY next_run_ms ASC LIMIT 12`
    ).bind(now).all();
    const jobs = due.results || [];
    if (jobs.length === 0) return;

    // Advance next_run_ms up front so a hanging or crashing target cannot starve other users' crons.
    await env.DB.batch(jobs.map(job => {
      const nextMs = now + Math.max(15, Number(job.interval_minutes) || 60) * 60_000;
      return env.DB.prepare(`UPDATE crons SET next_run_ms = ? WHERE id = ?`).bind(nextMs, job.id);
    }));

    for (let i = 0; i < jobs.length; i += 4) {
      const chunk = jobs.slice(i, i + 4);
      await Promise.allSettled(chunk.map(async job => {
        const outcome = await executeCronJob(env, job);
        const finishMs = Date.now();
        await env.DB.prepare(
          `UPDATE crons SET last_state = ?, last_status = ?, last_run_ms = ? WHERE id = ?`
        ).bind(outcome.newState, outcome.statusText.slice(0, 160), finishMs, job.id).run();
      }));
    }
  }
};
