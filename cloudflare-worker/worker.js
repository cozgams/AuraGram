/**
 * AuraGram Global MCP Remote Control Relay — Cloudflare Worker + D1 (100% Free Tier)
 *
 * Exposes standard JSON-RPC 2.0 Streamable-HTTP MCP at:
 *   POST /mcp          (Antigravity, OpenCode, Claude Code, Cursor)
 * Phone relay endpoints (called by AuraGram Android when Remote Control is ON):
 *   GET  /phone/poll   (fetch pending tool calls & update heartbeat)
 *   POST /phone/result (deliver tool result back to waiting AI client)
 *   GET  /health       (public liveness check)
 *
 * Security: Every request requires Authorization: Bearer <your-phone-token>.
 * Commands are strictly isolated by SHA-256(token) and auto-purged after 5 minutes.
 */

const TOOLS = [
  { name: "tg_list_chats", description: "List recent or unread Telegram chats on active account", inputSchema: { type: "object", properties: { limit: { type: "integer" }, unreadOnly: { type: "boolean" } } } },
  { name: "tg_read_messages", description: "Read recent messages from a Telegram chat dialogId", inputSchema: { type: "object", properties: { dialogId: { type: "integer" }, limit: { type: "integer" } }, required: ["dialogId"] } },
  { name: "tg_search_messages", description: "Search loaded Telegram chats and messages by keyword", inputSchema: { type: "object", properties: { query: { type: "string" } }, required: ["query"] } },
  { name: "tg_send_message", description: "Send a Telegram text message to dialogId (requires Full Control)", inputSchema: { type: "object", properties: { dialogId: { type: "integer" }, text: { type: "string" } }, required: ["dialogId", "text"] } },
  { name: "tg_mark_all_read", description: "Mark all unread Telegram chats as read", inputSchema: { type: "object", properties: {} } },
  { name: "tg_get_profile", description: "Get currently active Telegram account profile, ID, and username", inputSchema: { type: "object", properties: {} } },
  { name: "tg_last_webapp_url", description: "Get recently opened Telegram Mini App URLs and extracted tgWebAppData", inputSchema: { type: "object", properties: {} } },
  { name: "aura_get_settings", description: "Read all AuraGram settings and performance flags", inputSchema: { type: "object", properties: {} } },
  { name: "aura_set_setting", description: "Toggle or update an AuraGram setting", inputSchema: { type: "object", properties: { key: { type: "string" }, value: {} }, required: ["key", "value"] } },
  { name: "aura_vault_list", description: "List accounts in AuraGram 100+ Account Vault (optionally filter by group)", inputSchema: { type: "object", properties: { group: { type: "string" } } } },
  { name: "aura_vault_note", description: "Update note or group on a Vault account", inputSchema: { type: "object", properties: { accountId: { type: "string" }, note: { type: "string" }, group: { type: "string" } }, required: ["accountId"] } },
  { name: "aura_clean_cache", description: "Inspect or run AuraGram Auto-Clean (AI workspace strictly protected)", inputSchema: { type: "object", properties: { cleanNow: { type: "boolean" } } } },
  { name: "workspace_switch", description: "Switch active Aura AI project workspace folder", inputSchema: { type: "object", properties: { name: { type: "string" } }, required: ["name"] } },
  { name: "shell_exec", description: "Run shell command in AuraGram workspace (or remote Colab/Cloud Shell bridge)", inputSchema: { type: "object", properties: { cmd: { type: "string" }, remote: { type: "boolean" } }, required: ["cmd"] } },
  { name: "file_list", description: "List files in AuraGram AI workspace", inputSchema: { type: "object", properties: { path: { type: "string" } } } },
  { name: "file_read", description: "Read a file inside AuraGram AI workspace", inputSchema: { type: "object", properties: { path: { type: "string" } }, required: ["path"] } },
  { name: "file_write", description: "Create or overwrite a file in AuraGram AI workspace", inputSchema: { type: "object", properties: { path: { type: "string" }, content: { type: "string" } }, required: ["path", "content"] } },
  { name: "file_edit", description: "Replace target text inside a workspace file (records 1-tap Undo snapshot)", inputSchema: { type: "object", properties: { path: { type: "string" }, target: { type: "string" }, replacement: { type: "string" } }, required: ["path", "target", "replacement"] } },
  { name: "file_delete", description: "Delete a file in AuraGram AI workspace", inputSchema: { type: "object", properties: { path: { type: "string" } }, required: ["path"] } },
  { name: "file_undo", description: "Undo the last workspace file edit", inputSchema: { type: "object", properties: {} } },
  { name: "preview_open", description: "Verify and prepare a built Mini App / HTML project for Live Preview Studio", inputSchema: { type: "object", properties: { path: { type: "string" } }, required: ["path"] } },
  { name: "web_search", description: "Run free live web search from AuraGram", inputSchema: { type: "object", properties: { query: { type: "string" } }, required: ["query"] } },
  { name: "web_fetch", description: "Fetch and extract clean text from a URL", inputSchema: { type: "object", properties: { url: { type: "string" } }, required: ["url"] } },
  { name: "app_open", description: "Open YouTube, Chrome, Colab, Cloud Shell, Drive, or any URL on the phone", inputSchema: { type: "object", properties: { target: { type: "string" }, queryOrUrl: { type: "string" } }, required: ["target"] } },
  { name: "memory_read", description: "Read active workspace MEMORY.md and global USER.md", inputSchema: { type: "object", properties: {} } },
  { name: "memory_save", description: "Append a persistent memory note to MEMORY.md or USER.md", inputSchema: { type: "object", properties: { note: { type: "string" }, file: { type: "string" } }, required: ["note"] } },
  { name: "memory_forget", description: "Remove matching notes from Hermes memory", inputSchema: { type: "object", properties: { keyword: { type: "string" } }, required: ["keyword"] } },
  { name: "skill_list", description: "List installed Hermes Markdown skills", inputSchema: { type: "object", properties: {} } },
  { name: "skill_read", description: "Read a Hermes skill file", inputSchema: { type: "object", properties: { name: { type: "string" } }, required: ["name"] } },
  { name: "skill_save", description: "Create or update a Hermes skill file", inputSchema: { type: "object", properties: { name: { type: "string" }, content: { type: "string" } }, required: ["name", "content"] } },
  { name: "loop_list", description: "List saved /loop automations", inputSchema: { type: "object", properties: {} } },
  { name: "loop_create", description: "Create a repeating /loop automation", inputSchema: { type: "object", properties: { prompt: { type: "string" }, intervalMinutes: { type: "integer" } }, required: ["prompt"] } }
];

const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, Authorization, Accept, Mcp-Session-Id"
};

function jsonResp(obj, status = 200) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", ...CORS }
  });
}

async function sha256Hex(str) {
  const buf = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(str));
  return [...new Uint8Array(buf)].map(b => b.toString(16).padStart(2, "0")).join("");
}

async function getTokenHash(request) {
  const auth = request.headers.get("Authorization") || "";
  const url = new URL(request.url);
  let raw = auth.startsWith("Bearer ") ? auth.slice(7).trim() : (url.searchParams.get("token") || "").trim();
  if (!raw || raw.length < 12) return null;
  return await sha256Hex("auragram_mcp_v1:" + raw);
}

async function ensureSchema(db) {
  await db.batch([
    db.prepare(`CREATE TABLE IF NOT EXISTS commands (
      id TEXT PRIMARY KEY,
      token_hash TEXT NOT NULL,
      tool TEXT NOT NULL,
      args_json TEXT NOT NULL,
      status TEXT NOT NULL DEFAULT 'pending',
      result_text TEXT,
      created_ms INTEGER NOT NULL,
      updated_ms INTEGER NOT NULL
    )`),
    db.prepare(`CREATE INDEX IF NOT EXISTS idx_cmd_tok_status ON commands(token_hash, status)`),
    db.prepare(`CREATE TABLE IF NOT EXISTS heartbeats (
      token_hash TEXT PRIMARY KEY,
      last_seen_ms INTEGER NOT NULL,
      device_info TEXT
    )`)
  ]);
}

function sleep(ms) {
  return new Promise(r => setTimeout(r, ms));
}

export default {
  async fetch(request, env) {
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS });
    }
    const url = new URL(request.url);
    const path = url.pathname;

    if (path === "/" || path === "/health") {
      return jsonResp({ ok: true, service: "auragram-mcp", protocol: "2024-11-05", toolsCount: TOOLS.length });
    }

    const tokenHash = await getTokenHash(request);
    if (!tokenHash) {
      return jsonResp({ error: "Missing or invalid Bearer token (min 12 chars)" }, 401);
    }

    await ensureSchema(env.DB);
    const now = Date.now();

    // ---- Phone Relay: Poll pending commands ----
    if (path === "/phone/poll" && request.method === "GET") {
      const deviceInfo = url.searchParams.get("device") || "AuraGram Android";
      await env.DB.prepare(
        `INSERT INTO heartbeats (token_hash, last_seen_ms, device_info) VALUES (?, ?, ?)
         ON CONFLICT(token_hash) DO UPDATE SET last_seen_ms = excluded.last_seen_ms, device_info = excluded.device_info`
      ).bind(tokenHash, now, deviceInfo).run();

      // Auto-purge commands older than 5 minutes
      await env.DB.prepare(`DELETE FROM commands WHERE created_ms < ?`).bind(now - 300000).run();

      const rows = await env.DB.prepare(
        `SELECT id, tool, args_json FROM commands WHERE token_hash = ? AND status = 'pending' ORDER BY created_ms ASC LIMIT 5`
      ).bind(tokenHash).all();

      const cmds = rows.results || [];
      if (cmds.length > 0) {
        const stmts = cmds.map(c =>
          env.DB.prepare(`UPDATE commands SET status = 'running', updated_ms = ? WHERE id = ?`).bind(now, c.id)
        );
        await env.DB.batch(stmts);
      }
      return jsonResp({ ok: true, commands: cmds });
    }

    // ---- Phone Relay: Deliver tool execution result ----
    if (path === "/phone/result" && request.method === "POST") {
      const body = await request.json().catch(() => ({}));
      const id = String(body.id || "");
      const resultText = String(body.result || "");
      if (!id) return jsonResp({ error: "Missing id" }, 400);
      await env.DB.prepare(
        `UPDATE commands SET status = 'done', result_text = ?, updated_ms = ? WHERE id = ? AND token_hash = ?`
      ).bind(resultText.slice(0, 60000), Date.now(), id, tokenHash).run();
      return jsonResp({ ok: true });
    }

    // ---- Phone Status Check ----
    if (path === "/phone/status" && request.method === "GET") {
      const hb = await env.DB.prepare(`SELECT last_seen_ms, device_info FROM heartbeats WHERE token_hash = ?`).bind(tokenHash).first();
      const ageMs = hb ? (Date.now() - hb.last_seen_ms) : -1;
      return jsonResp({
        ok: true,
        phoneOnline: hb != null && ageMs < 15000,
        lastSeenSecAgo: hb ? Math.round(ageMs / 1000) : null,
        device: hb ? hb.device_info : null
      });
    }

    // ---- Standard Streamable-HTTP MCP Endpoint (Antigravity / OpenCode / Claude / Cursor) ----
    if (path === "/mcp" && request.method === "POST") {
      const rpc = await request.json().catch(() => null);
      if (!rpc || !rpc.method) {
        return jsonResp({ jsonrpc: "2.0", id: null, error: { code: -32600, message: "Invalid JSON-RPC request" } }, 400);
      }
      const id = rpc.id !== undefined ? rpc.id : null;
      const method = rpc.method;

      if (method === "initialize") {
        return jsonResp({
          jsonrpc: "2.0",
          id,
          result: {
            protocolVersion: "2024-11-05",
            capabilities: { tools: {} },
            serverInfo: { name: "auragram-mcp", version: "15.0.0" }
          }
        });
      }

      if (method === "notifications/initialized") {
        return new Response(null, { status: 202, headers: CORS });
      }

      if (method === "tools/list") {
        return jsonResp({ jsonrpc: "2.0", id, result: { tools: TOOLS } });
      }

      if (method === "tools/call") {
        const params = rpc.params || {};
        const toolName = String(params.name || "");
        const argsObj = params.arguments || {};
        if (!toolName) {
          return jsonResp({ jsonrpc: "2.0", id, error: { code: -32602, message: "Missing tool name" } });
        }

        // Check phone heartbeat first for fast feedback
        const hb = await env.DB.prepare(`SELECT last_seen_ms FROM heartbeats WHERE token_hash = ?`).bind(tokenHash).first();
        if (!hb || (Date.now() - hb.last_seen_ms) > 25000) {
          return jsonResp({
            jsonrpc: "2.0",
            id,
            result: {
              isError: true,
              content: [{ type: "text", text: "AuraGram phone is offline or Remote AI Control is turned OFF. Open AuraGram -> Aura AI Settings -> Remote AI Control and turn it ON." }]
            }
          });
        }

        const cmdId = crypto.randomUUID();
        const t0 = Date.now();
        await env.DB.prepare(
          `INSERT INTO commands (id, token_hash, tool, args_json, status, created_ms, updated_ms) VALUES (?, ?, ?, ?, 'pending', ?, ?)`
        ).bind(cmdId, tokenHash, toolName, JSON.stringify(argsObj), t0, t0).run();

        // Wait up to 22 seconds for phone to execute and post result
        while (Date.now() - t0 < 22000) {
          await sleep(450);
          const row = await env.DB.prepare(`SELECT status, result_text FROM commands WHERE id = ?`).bind(cmdId).first();
          if (row && row.status === "done") {
            await env.DB.prepare(`DELETE FROM commands WHERE id = ?`).bind(cmdId).run();
            return jsonResp({
              jsonrpc: "2.0",
              id,
              result: {
                content: [{ type: "text", text: row.result_text || "(empty result)" }]
              }
            });
          }
        }

        await env.DB.prepare(`DELETE FROM commands WHERE id = ?`).bind(cmdId).run();
        return jsonResp({
          jsonrpc: "2.0",
          id,
          result: {
            isError: true,
            content: [{ type: "text", text: "Timed out waiting for AuraGram phone response (22s)." }]
          }
        });
      }

      return jsonResp({ jsonrpc: "2.0", id, error: { code: -32601, message: "Method not found: " + method } });
    }

    return jsonResp({ error: "Not found" }, 404);
  }
};
