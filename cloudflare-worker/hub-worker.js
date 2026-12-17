/**
 * AuraGram Cloud Hub Worker (v36.0.0)
 * 100% Free Tier (Workers + D1 + Cron Triggers + Workers AI + optional Browser Rendering)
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
 *   POST /browser/render       Optional JS-rendered Markdown proxy (Cloudflare Browser Rendering)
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

function checkRate(bucket, ownerHash, maxPerMin) {
  const now = Date.now();
  const cutoff = now - 60_000;
  if (rateBuckets.size > 4000) rateBuckets.clear();
  const k = bucket + ":" + ownerHash;
  const arr = (rateBuckets.get(k) || []).filter(t => t > cutoff);
  if (arr.length >= maxPerMin) {
    rateBuckets.set(k, arr);
    return Math.max(1, Math.ceil((arr[0] + 60_000 - now) / 1000));
  }
  arr.push(now);
  rateBuckets.set(k, arr);
  return 0;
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
    if (host === "::1" || host === "::" || host.startsWith("fe80:") || host.startsWith("fc") || host.startsWith("fd")) {
      return false;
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
  const resp = await fetch("https://ntfy.sh", {
    method: "POST",
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "User-Agent": "AuraGram-Hub/36.0.0"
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
      const res = await fetch(cgUrl, { headers: { "User-Agent": "AuraGram-Hub/36.0.0" } });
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
        const chg = typeof p.usd_24h_change === "number" ? ` (${p.usd_24h_change >= 0 ? "+" : ""}${p.usd_24h_change.toFixed(2)}%)` : "";
        lines.push(`${cid}: $${p.usd}${chg}`);
      }
      const lowerCond = cond.toLowerCase();
      if (lowerCond.startsWith("above:")) {
        const thresh = Number(lowerCond.slice(6).trim());
        triggered = Number.isFinite(thresh) && price > thresh;
        statusText = triggered ? `Triggered > ${thresh} ($${price})` : `Holding $${price} (target > ${thresh})`;
      } else if (lowerCond.startsWith("below:")) {
        const thresh = Number(lowerCond.slice(6).trim());
        triggered = Number.isFinite(thresh) && price < thresh;
        statusText = triggered ? `Triggered < ${thresh} ($${price})` : `Holding $${price} (target < ${thresh})`;
      } else {
        triggered = true;
        statusText = `Price check: $${price}`;
      }
      alertBody = `${statusText}\n${lines.join("\n")}`;
    } else if (jobType === "url_watch") {
      if (!isPublicHttpUrl(target)) throw new Error("URL blocked or invalid");
      const res = await fetch(target, {
        redirect: "follow",
        headers: { "User-Agent": "AuraGram-Hub/36.0.0" }
      });
      if (!res.ok) throw new Error("Fetch HTTP " + res.status);
      const raw = (await res.text()).slice(0, 128_000);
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
      if (!isPublicHttpUrl(target)) throw new Error("URL blocked or invalid");
      if (!env.AI) throw new Error("Workers AI not enabled");
      const res = await fetch(target, {
        redirect: "follow",
        headers: { "User-Agent": "AuraGram-Hub/36.0.0" }
      });
      if (!res.ok) throw new Error("Fetch HTTP " + res.status);
      const raw = (await res.text()).slice(0, 96_000);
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
      statusText = "AI digest sent";
      alertBody = `${target}\n\n${summary}`;
    } else {
      throw new Error("Unsupported job type: " + jobType);
    }

    if (triggered && alertBody && job.ntfy_topic) {
      await sendNtfy(job.ntfy_topic, alertTitle, alertBody, 3);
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
        version: "36.0.0",
        d1Ready: Boolean(env.DB),
        aiReady: Boolean(env.AI),
        browserRenderingReady: Boolean(env.CF_BR_TOKEN && env.CF_ACCOUNT_ID)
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
          "Content-Security-Policy": "default-src 'self' 'unsafe-inline' 'unsafe-eval' https: data: blob:; frame-ancestors https://web.telegram.org https://*.telegram.org 'self';"
        }
      });
    }

    // ---- Authenticated Routes (Bearer token -> SHA-256 owner isolation) ----
    const ownerHash = await getOwnerHash(request);
    if (!ownerHash) {
      return jsonResp({ ok: false, error: "Missing or invalid Bearer token (min 12 chars)" }, 401);
    }
    if (!env.DB) {
      return jsonResp({ ok: false, error: "D1 binding not available" }, 503);
    }
    await ensureSchemaOnce(env.DB);

    // ---- Publish Site / Mini App ----
    if (path === "/sites/publish" && request.method === "POST") {
      const waitSec = checkRate("site_pub", ownerHash, 15);
      if (waitSec > 0) return jsonResp({ ok: false, error: `Rate limit reached. Retry in ${waitSec}s.` }, 429);

      let body;
      try {
        body = await request.json();
      } catch (_) {
        return jsonResp({ ok: false, error: "Invalid JSON body" }, 400);
      }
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
      await env.DB.prepare(
        `INSERT INTO sites (slug, owner_hash, title, html, size_bytes, created_ms, updated_ms) VALUES (?, ?, ?, ?, ?, ?, ?)
         ON CONFLICT(slug) DO UPDATE SET title = excluded.title, html = excluded.html, size_bytes = excluded.size_bytes, updated_ms = excluded.updated_ms`
      ).bind(slug, ownerHash, title, html, byteLen, now, now).run();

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
      let body;
      try {
        body = await request.json();
      } catch (_) {
        return jsonResp({ ok: false, error: "Invalid JSON body" }, 400);
      }
      const name = String(body.name || "").replace(/[\r\n]+/g, " ").trim().slice(0, 64);
      const jobType = String(body.type || "").trim().toLowerCase();
      const target = String(body.target || "").trim().slice(0, 500);
      const condition = String(body.condition || "").trim().slice(0, 120);
      const ntfyTopic = String(body.ntfyTopic || "").trim();
      const intervalMin = Math.min(1440, Math.max(15, Number(body.intervalMinutes) || 60));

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
      const id = path.slice(10).trim();
      const job = await env.DB.prepare(`SELECT * FROM crons WHERE id = ? AND owner_hash = ?`).bind(id, ownerHash).first();
      if (!job) return jsonResp({ ok: false, error: "Cloud cron not found" }, 404);
      const outcome = await executeCronJob(env, job);
      const now = Date.now();
      const nextMs = now + (Number(job.interval_minutes) || 60) * 60_000;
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

    // ---- Optional Cloudflare Browser Rendering Markdown Proxy ----
    if (path === "/browser/render" && request.method === "POST") {
      if (!env.CF_BR_TOKEN || !env.CF_ACCOUNT_ID) {
        return jsonResp({ ok: false, error: "Browser Rendering not enabled" }, 503);
      }
      const waitSec = checkRate("br", ownerHash, 10);
      if (waitSec > 0) return jsonResp({ ok: false, error: `Browser Rendering rate limit reached. Retry in ${waitSec}s.` }, 429);

      let body;
      try {
        body = await request.json();
      } catch (_) {
        return jsonResp({ ok: false, error: "Invalid JSON body" }, 400);
      }
      const targetUrl = String(body.url || "").trim();
      if (!isPublicHttpUrl(targetUrl)) {
        return jsonResp({ ok: false, error: "Invalid or blocked URL" }, 400);
      }
      try {
        const cfResp = await fetch(
          `https://api.cloudflare.com/client/v4/accounts/${env.CF_ACCOUNT_ID}/browser-rendering/markdown`,
          {
            method: "POST",
            headers: {
              "Authorization": `Bearer ${env.CF_BR_TOKEN}`,
              "Content-Type": "application/json"
            },
            body: JSON.stringify({ url: targetUrl })
          }
        );
        const raw = await cfResp.json().catch(() => null);
        if (!cfResp.ok || !raw || !raw.success || !raw.result) {
          return jsonResp({ ok: false, error: "Browser Rendering unavailable or quota exhausted" }, 503);
        }
        return jsonResp({ ok: true, markdown: String(raw.result).slice(0, 60_000) });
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
    for (const job of jobs) {
      const outcome = await executeCronJob(env, job);
      const nextMs = Date.now() + Math.max(15, Number(job.interval_minutes) || 60) * 60_000;
      await env.DB.prepare(
        `UPDATE crons SET last_state = ?, last_status = ?, last_run_ms = ?, next_run_ms = ? WHERE id = ?`
      ).bind(outcome.newState, outcome.statusText.slice(0, 160), Date.now(), nextMs, job.id).run();
    }
  }
};
