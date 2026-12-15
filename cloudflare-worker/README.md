# AuraGram Cloudflare Global MCP Relay (`auragram-mcp`)

Live deployed free-tier Cloudflare Worker + D1 MCP Server connecting **Antigravity, OpenCode, Claude Code, or Cursor** directly to **AuraGram** on your phone over 4G/5G anywhere in the world — with zero PC bridge script and zero credit card required.

## Live Endpoint
- **MCP URL:** `https://auragram-mcp.aaateam2.workers.dev/mcp`
- **Health Check:** `https://auragram-mcp.aaateam2.workers.dev/health`
- **D1 Database:** `auragram_mcp_relay` (commands auto-purged after 5 minutes; strictly isolated per SHA-256 hashed Bearer Token)

## How to Connect Antigravity / OpenCode / Claude
1. Open AuraGram on your phone -> **Aura AI Settings -> Remote AI Control**.
2. Turn **Remote AI Control** ON (set Access Level to **Full Control** or **Read-Only**).
3. Tap **Copy Antigravity MCP Config** (Cloudflare) and paste into your AI client's MCP config:

```json
{
  "mcpServers": {
    "auragram-phone": {
      "url": "https://auragram-mcp.aaateam2.workers.dev/mcp",
      "headers": {
        "Authorization": "Bearer YOUR_PHONE_TOKEN"
      }
    }
  }
}
```
