import { DurableObject } from "cloudflare:workers";

/**
 * AuraGram Cloud Hub Worker (v45.2.0)
 * 100% Free Tier (Workers + D1 + SQLite Durable Objects + Cron Triggers + Workers AI + Cloud Browser Rendering)
 *
 * Endpoints:
 *   GET  /health               Liveness & capabilities check
 *   GET  /nodes/script         Public zero-dependency Python 3 agent (aura-node.py) for Colab/Cloud Shell/VPS
 *   GET  /nodes/colab.ipynb    Public 1-click Google Colab starter notebook (.ipynb)
 *   POST /nodes/register       Register a heavy Linux/GPU compute node (Bearer isolated)
 *   GET  /nodes/poll           Instant in-memory HTTP long-poll for compute node jobs (0 D1 reads/writes)
 *   POST /nodes/result         Deliver compute node job result back to waiting AuraGram phone
 *   POST /nodes/offline        Gracefully disconnect compute node on exit
 *   GET  /nodes/list           List online Colab / Cloud Shell / Kaggle / Codespaces / VPS nodes
 *   POST /nodes/exec           Run shell or Python job on an online compute node
 *   POST /nodes/upload         Upload workspace file (<= 6 MB) to an online compute node
 *   POST /nodes/download       Download file (<= 6 MB) from an online compute node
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
const RESERVED_SLUGS = new Set(["api", "health", "admin", "sites", "cron", "browser", "nodes", "s", "static", "assets"]);
const MAX_NODE_FILE_B64 = 8_400_000; // ~6 MB binary decoded
const MAX_NODES_PER_OWNER = 8;
const NODE_STALE_MS = 48_000;
const NODE_BUSY_STALE_MS = 90_000;

const AURA_NODE_SCRIPT = `#!/usr/bin/env python3
"""
AuraGram Cloud Compute Node Agent (v45.2.0)
Zero-dependency Python 3 reverse-connect bridge for:
  - Google Colab (free T4 GPU / 12 GB RAM)
  - Google Cloud Shell (free 5 GB persistent $HOME)
  - Kaggle Notebooks (30 hrs/wk free GPU)
  - GitHub Codespaces (60 hrs/mo free Linux)
  - Any Linux VPS, Instabox, Termux, or PC (no public IP or SSH ports needed!)

Usage:
  curl -sSL https://auragram-hub.aaateam2.workers.dev/nodes/script | python3 - --token YOUR_TOKEN --name my-node
"""
import argparse, base64, json, os, platform, shutil, signal, socket, subprocess, sys, tempfile, threading, time, urllib.error, urllib.parse, urllib.request, uuid

DEFAULT_HUB = "https://auragram-hub.aaateam2.workers.dev"
MAX_FILE_BYTES = 6 * 1024 * 1024
MAX_OUTPUT_CHARS = 60000
STOP_EVENT = threading.Event()


def detect_kind():
    env = os.environ
    if env.get("COLAB_RELEASE_TAG") or env.get("COLAB_GPU") or os.path.isdir("/content"):
        return "colab"
    if env.get("CLOUD_SHELL") or env.get("DEVSHELL_PROJECT_ID"):
        return "cloud_shell"
    if env.get("KAGGLE_KERNEL_RUN_TYPE") or os.path.isdir("/kaggle/working"):
        return "kaggle"
    if env.get("CODESPACES"):
        return "codespaces"
    if env.get("TERMUX_VERSION"):
        return "termux"
    return "vps"


def detect_ram_gb():
    try:
        with open("/proc/meminfo", "r", encoding="utf-8", errors="ignore") as f:
            for line in f:
                if line.startswith("MemTotal:"):
                    kb = int(line.split()[1])
                    return round(kb / (1024 * 1024), 1)
    except Exception:
        pass
    return 0.0


def detect_gpu():
    try:
        r = subprocess.run(
            ["nvidia-smi", "--query-gpu=name,memory.total", "--format=csv,noheader"],
            capture_output=True, text=True, timeout=4
        )
        if r.returncode == 0 and r.stdout.strip():
            return r.stdout.strip().splitlines()[0].strip()[:80]
    except Exception:
        pass
    return ""


def detect_capabilities(gpu):
    caps = ["shell", "python", "files"]
    if gpu:
        caps.append("gpu")
    if shutil.which("ffmpeg"):
        caps.append("ffmpeg")
    if shutil.which("node"):
        caps.append("node")
    if any(shutil.which(b) for b in ("playwright", "chromium", "chromium-browser", "google-chrome", "chrome")):
        caps.append("browser")
    return caps


def http_json(hub, token, method, path, payload=None, timeout=30):
    url = hub.rstrip("/") + path
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    headers = {
        "Authorization": "Bearer " + token,
        "User-Agent": "AuraNode/45.2.0",
        "Accept": "application/json"
    }
    if data is not None:
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        raw = resp.read().decode("utf-8", errors="replace")
        return json.loads(raw) if raw.strip() else {}


def run_subprocess_safe(argv_or_cmd, shell, workdir, timeout):
    p = subprocess.Popen(
        argv_or_cmd,
        shell=shell,
        cwd=workdir,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        start_new_session=True
    )
    try:
        out_b, err_b = p.communicate(timeout=timeout)
        return p.returncode, (out_b or b"").decode("utf-8", errors="replace"), (err_b or b"").decode("utf-8", errors="replace"), False
    except KeyboardInterrupt:
        try:
            os.killpg(p.pid, signal.SIGKILL)
        except Exception:
            try:
                p.kill()
            except Exception:
                pass
        raise
    except subprocess.TimeoutExpired:
        try:
            os.killpg(p.pid, signal.SIGKILL)
        except Exception:
            try:
                p.kill()
            except Exception:
                pass
        try:
            out_b, err_b = p.communicate(timeout=3)
        except Exception:
            try:
                p.wait(timeout=1)
            except Exception:
                pass
            out_b, err_b = b"", b""
        return 124, (out_b or b"").decode("utf-8", errors="replace"), (err_b or b"").decode("utf-8", errors="replace") + "\\n[Command timed out]", True


def run_job(job, workdir):
    jtype = str(job.get("type") or "exec").lower()
    t0 = time.time()
    try:
        if jtype == "exec":
            cmd = str(job.get("command") or "")
            timeout = max(5, min(50, int(job.get("timeoutSeconds") or 35)))
            rc, out_s, err_s, _ = run_subprocess_safe(cmd, True, workdir, timeout)
            return {
                "ok": True,
                "exitCode": rc,
                "stdout": out_s[:MAX_OUTPUT_CHARS],
                "stderr": err_s[:MAX_OUTPUT_CHARS],
                "durationMs": int((time.time() - t0) * 1000)
            }

        if jtype == "python":
            code = str(job.get("code") or job.get("command") or "")
            timeout = max(5, min(50, int(job.get("timeoutSeconds") or 40)))
            tf = tempfile.NamedTemporaryFile("w", suffix=".py", dir=workdir, delete=False, encoding="utf-8")
            try:
                tf.write(code)
                tf.close()
                rc, out_s, err_s, _ = run_subprocess_safe([sys.executable, tf.name], False, workdir, timeout)
                return {
                    "ok": True,
                    "exitCode": rc,
                    "stdout": out_s[:MAX_OUTPUT_CHARS],
                    "stderr": err_s[:MAX_OUTPUT_CHARS],
                    "durationMs": int((time.time() - t0) * 1000)
                }
            finally:
                try:
                    os.unlink(tf.name)
                except Exception:
                    pass

        if jtype == "upload":
            rpath = os.path.expanduser(str(job.get("remotePath") or "").strip())
            if not rpath:
                return {"ok": False, "error": "remotePath is required"}
            if not os.path.isabs(rpath):
                rpath = os.path.join(workdir, rpath)
            raw = base64.b64decode(str(job.get("base64") or ""))
            if len(raw) > MAX_FILE_BYTES:
                return {"ok": False, "error": "File exceeds 6 MB limit"}
            parent = os.path.dirname(rpath)
            if parent:
                os.makedirs(parent, exist_ok=True)
            with open(rpath, "wb") as f:
                f.write(raw)
            return {
                "ok": True,
                "path": rpath,
                "sizeBytes": len(raw),
                "durationMs": int((time.time() - t0) * 1000)
            }

        if jtype == "download":
            rpath = os.path.expanduser(str(job.get("remotePath") or "").strip())
            if not rpath:
                return {"ok": False, "error": "remotePath is required"}
            if not os.path.isabs(rpath):
                rpath = os.path.join(workdir, rpath)
            if not os.path.isfile(rpath):
                return {"ok": False, "error": "Remote file not found: " + rpath}
            sz = os.path.getsize(rpath)
            if sz > MAX_FILE_BYTES:
                return {"ok": False, "error": f"File exceeds 6 MB cap ({sz} bytes)"}
            with open(rpath, "rb") as f:
                data = f.read()
            return {
                "ok": True,
                "path": rpath,
                "sizeBytes": len(data),
                "base64": base64.b64encode(data).decode("ascii"),
                "durationMs": int((time.time() - t0) * 1000)
            }

        return {"ok": False, "error": "Unknown job type: " + jtype}
    except subprocess.TimeoutExpired as e:
        return {
            "ok": True,
            "exitCode": 124,
            "stdout": (e.stdout.decode("utf-8", errors="replace") if isinstance(e.stdout, bytes) else (e.stdout or ""))[:MAX_OUTPUT_CHARS],
            "stderr": ((e.stderr.decode("utf-8", errors="replace") if isinstance(e.stderr, bytes) else (e.stderr or "")) + "\\n[Command timed out]")[:MAX_OUTPUT_CHARS],
            "durationMs": int((time.time() - t0) * 1000)
        }
    except Exception as e:
        return {"ok": False, "error": str(e), "durationMs": int((time.time() - t0) * 1000)}


def main():
    ap = argparse.ArgumentParser(description="AuraGram Cloud Compute Node Agent")
    ap.add_argument("--token", default=os.environ.get("AURA_NODE_TOKEN", ""), help="AuraGram Compute Node Bearer token")
    ap.add_argument("--name", default="", help="Friendly node name (e.g. colab-gpu, cloud-shell, my-vps)")
    ap.add_argument("--hub", default=os.environ.get("AURA_HUB_URL", DEFAULT_HUB), help="AuraGram Cloud Hub URL")
    ap.add_argument("--kind", default="", help="Override node kind (colab, cloud_shell, kaggle, codespaces, vps)")
    ap.add_argument("--cwd", default="", help="Working directory (default: current directory)")
    args = ap.parse_args()

    token = args.token.strip()
    if len(token) < 12:
        print("[AuraNode] ERROR: Provide --token <YOUR_AURA_NODE_TOKEN> (copy it from AuraGram -> VPS & Cloud Nodes -> 1-Line Connect).", flush=True)
        sys.exit(2)

    kind = (args.kind or detect_kind()).strip().lower()
    host = socket.gethostname() or "linux"
    name = (args.name or f"{kind}-{host[:10]}").strip()[:40]
    workdir = os.path.abspath(os.path.expanduser(args.cwd)) if args.cwd else os.getcwd()
    os.makedirs(workdir, exist_ok=True)
    gpu = detect_gpu()
    ram = detect_ram_gb()
    cpus = os.cpu_count() or 1
    caps = detect_capabilities(gpu)
    node_id = f"{kind}_{uuid.uuid4().hex[:8]}"

    meta = {
        "nodeId": node_id,
        "name": name,
        "kind": kind,
        "hostname": host[:64],
        "os": f"{platform.system()} {platform.release()}"[:64],
        "arch": platform.machine()[:24],
        "cpu": cpus,
        "ramGb": ram,
        "gpu": gpu,
        "python": platform.python_version(),
        "cwd": workdir[:240],
        "capabilities": caps
    }

    def handle_stop(signum, frame):
        STOP_EVENT.set()
        raise KeyboardInterrupt()

    for sig in (signal.SIGINT, signal.SIGTERM):
        try:
            signal.signal(sig, handle_stop)
        except Exception:
            pass

    print(f"[AuraNode] Registering '{name}' ({kind}) | CPU={cpus} RAM={ram}GB GPU={gpu or 'none'} | caps={','.join(caps)}", flush=True)
    try:
        http_json(args.hub, token, "POST", "/nodes/register", meta, timeout=15)
        print(f"[AuraNode] ONLINE as {node_id} -> {args.hub}", flush=True)
        print("[AuraNode] Ready! Leave this running while using AuraGram on your phone. Press Ctrl+C to stop.", flush=True)
    except Exception as e:
        print(f"[AuraNode] Registration failed: {e}", flush=True)
        sys.exit(1)

    last_reg = time.time()
    backoff = 1.0
    try:
        while not STOP_EVENT.is_set():
            try:
                now = time.time()
                if now - last_reg >= 120:
                    http_json(args.hub, token, "POST", "/nodes/register", meta, timeout=12)
                    last_reg = now
                q = urllib.parse.urlencode({"nodeId": node_id, "wait": "22"})
                res = http_json(args.hub, token, "GET", f"/nodes/poll?{q}", timeout=32)
                backoff = 1.0
                job = res.get("job") if isinstance(res, dict) else None
                if job and isinstance(job, dict) and job.get("id"):
                    jid = job["id"]
                    jtype = job.get("type", "exec")
                    preview = str(job.get("command") or job.get("remotePath") or jtype)[:70].replace("\\n", " ")
                    print(f"[AuraNode] Running {jtype} ({jid}): {preview}", flush=True)
                    if jtype == "stop":
                        try:
                            http_json(args.hub, token, "POST", "/nodes/result", {"jobId": jid, "nodeId": node_id, "ok": True, "stdout": "disconnecting"}, timeout=8)
                        except Exception:
                            pass
                        print("[AuraNode] Disconnect requested by AuraGram. Exiting cleanly.", flush=True)
                        STOP_EVENT.set()
                        break
                    out = run_job(job, workdir)
                    out["jobId"] = jid
                    out["nodeId"] = node_id
                    # Retry result upload up to 2 times on transient network/5xx errors (never retry 401)
                    for attempt in range(3):
                        try:
                            http_json(args.hub, token, "POST", "/nodes/result", out, timeout=20)
                            break
                        except urllib.error.HTTPError as re_err:
                            if re_err.code == 401 or attempt == 2:
                                raise
                            time.sleep(1.5)
                        except Exception:
                            if attempt == 2:
                                raise
                            time.sleep(1.5)
                    print(f"[AuraNode] Done {jid} (ok={out.get('ok')} exit={out.get('exitCode', '-')}, {out.get('durationMs', 0)}ms)", flush=True)
            except urllib.error.HTTPError as e:
                if e.code == 401:
                    print("[AuraNode] Unauthorized (401) — token rotated or invalid. Exiting.", flush=True)
                    break
                if e.code == 410:
                    print("[AuraNode] Disconnected by AuraGram (410). Exiting.", flush=True)
                    break
                if e.code == 404:
                    if not STOP_EVENT.is_set():
                        time.sleep(2.0)
                    try:
                        http_json(args.hub, token, "POST", "/nodes/register", meta, timeout=12)
                        last_reg = time.time()
                        continue
                    except Exception:
                        pass
                if not STOP_EVENT.is_set():
                    time.sleep(min(10.0, backoff))
                    backoff = min(10.0, backoff * 1.5)
            except KeyboardInterrupt:
                STOP_EVENT.set()
                break
            except Exception:
                if not STOP_EVENT.is_set():
                    time.sleep(min(10.0, backoff))
                    backoff = min(10.0, backoff * 1.5)
    except KeyboardInterrupt:
        STOP_EVENT.set()

    try:
        http_json(args.hub, token, "POST", "/nodes/offline", {"nodeId": node_id}, timeout=6)
    except Exception:
        pass
    print("[AuraNode] Disconnected cleanly.", flush=True)


if __name__ == "__main__":
    main()
`;

function buildColabNotebookJson(origin) {
  const scriptUrl = `${origin}/nodes/script`;
  return {
    nbformat: 4,
    nbformat_minor: 0,
    metadata: {
      colab: { name: "AuraGram_Compute_Node.ipynb", provenance: [], gpuType: "T4" },
      kernelspec: { name: "python3", display_name: "Python 3" },
      accelerator: "GPU"
    },
    cells: [
      {
        cell_type: "markdown",
        metadata: {},
        source: [
          "# AuraGram Cloud Compute Node (Google Colab)\n",
          "Paste your **AuraGram Node Token** below (from **AuraGram -> AI Settings -> VPS & Cloud Nodes -> 1-Line Connect**) and click **Run** to give AuraGram on your phone instant access to this Colab Linux/GPU runtime."
        ]
      },
      {
        cell_type: "code",
        metadata: { cellView: "form" },
        execution_count: null,
        outputs: [],
        source: [
          "#@title Connect Colab to AuraGram\n",
          "AURA_NODE_TOKEN = \"PASTE_YOUR_AURA_NODE_TOKEN_HERE\" #@param {type:\"string\"}\n",
          "NODE_NAME = \"colab-gpu\" #@param {type:\"string\"}\n",
          `!curl -sSL ${scriptUrl} | python3 - --hub ${origin} --token "$AURA_NODE_TOKEN" --name "$NODE_NAME"`
        ]
      }
    ]
  };
}

export class ComputeNodeDO extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.nodes = new Map();
    this.pollWaiters = new Map();
    this.pendingQueues = new Map();
    this.jobWaiters = new Map();
    this.stoppingNodes = new Map();
  }

  pruneStoppingNodes(now = Date.now()) {
    for (const [nid, exp] of this.stoppingNodes.entries()) {
      if (exp <= now) this.stoppingNodes.delete(nid);
    }
  }

  hasActiveJobWaiter(nid) {
    for (const jw of this.jobWaiters.values()) {
      if (jw.nodeId === nid) return true;
    }
    return false;
  }

  evictNode(nid, reason = "Compute node disconnected") {
    this.nodes.delete(nid);
    this.pendingQueues.delete(nid);
    const pw = this.pollWaiters.get(nid);
    if (pw) {
      clearTimeout(pw.timer);
      this.pollWaiters.delete(nid);
      pw.resolve(null);
    }
    for (const [jid, jw] of this.jobWaiters.entries()) {
      if (jw.nodeId === nid) {
        clearTimeout(jw.timer);
        this.jobWaiters.delete(jid);
        jw.resolve({ ok: false, error: reason });
      }
    }
  }

  pruneStaleNodes(now = Date.now()) {
    for (const [nid, info] of this.nodes.entries()) {
      const hasPoll = this.pollWaiters.has(nid);
      const activeJob = Boolean(info.busy) || this.hasActiveJobWaiter(nid);
      const staleLimit = activeJob ? NODE_BUSY_STALE_MS : NODE_STALE_MS;
      if (!hasPoll && now - (info.lastSeenMs || 0) > staleLimit) {
        this.evictNode(nid, "Compute node timed out (stale)");
      }
    }
  }

  resolveOnlineNode(hint, preferGpu = false) {
    this.pruneStaleNodes();
    const list = [...this.nodes.values()];
    if (list.length === 0) return null;
    const q = String(hint || "").trim().toLowerCase();
    if (q && q !== "auto") {
      if (q === "gpu") {
        const gpuNode = list.find(n => n.gpu && !n.busy) || list.find(n => n.gpu);
        if (gpuNode) return gpuNode;
      }
      const exact = list.find(n =>
        n.nodeId.toLowerCase() === q ||
        n.name.toLowerCase() === q ||
        n.kind.toLowerCase() === q
      );
      if (exact) return exact;
      const partial = list.find(n =>
        n.name.toLowerCase().includes(q) ||
        n.kind.toLowerCase().includes(q) ||
        (n.gpu && n.gpu.toLowerCase().includes(q))
      );
      if (partial) return partial;
      return null;
    }
    if (preferGpu) {
      const gpuIdle = list.find(n => n.gpu && !n.busy);
      if (gpuIdle) return gpuIdle;
    }
    list.sort((a, b) => {
      if (Boolean(a.busy) !== Boolean(b.busy)) return a.busy ? 1 : -1;
      return (b.lastSeenMs || 0) - (a.lastSeenMs || 0);
    });
    return list[0];
  }

  async fetch(request) {
    const url = new URL(request.url);
    const p = url.pathname;
    const now = Date.now();

    if (p === "/register" && request.method === "POST") {
      const body = await request.json().catch(() => null);
      if (!body || !body.nodeId) return jsonResp({ ok: false, error: "nodeId required" }, 400);
      this.pruneStaleNodes(now);
      this.pruneStoppingNodes(now);
      const nid = String(body.nodeId).slice(0, 64);
      if (this.stoppingNodes.has(nid)) {
        this.stoppingNodes.delete(nid);
        return jsonResp({ ok: false, error: "Node disconnected by user", disconnected: true }, 410);
      }
      if (!this.nodes.has(nid) && this.nodes.size >= MAX_NODES_PER_OWNER) {
        // Evict oldest IDLE node first before considering busy nodes
        const oldest = [...this.nodes.values()].sort((a, b) => {
          const ab = a.busy ? 1 : 0, bb = b.busy ? 1 : 0;
          if (ab !== bb) return ab - bb;
          return (a.lastSeenMs || 0) - (b.lastSeenMs || 0);
        })[0];
        if (oldest) {
          this.evictNode(oldest.nodeId, "Evicted due to max node limit");
        }
      }
      const prev = this.nodes.get(nid);
      const entry = {
        nodeId: nid,
        name: String(body.name || nid).slice(0, 48),
        kind: String(body.kind || "vps").toLowerCase().slice(0, 24),
        hostname: String(body.hostname || "").slice(0, 64),
        os: String(body.os || "").slice(0, 64),
        arch: String(body.arch || "").slice(0, 24),
        cpu: Math.max(1, Math.min(256, Math.trunc(Number(body.cpu) || 1))),
        ramGb: Math.max(0, Math.min(2048, Number(body.ramGb) || 0)),
        gpu: String(body.gpu || "").slice(0, 80),
        python: String(body.python || "").slice(0, 24),
        cwd: String(body.cwd || "").slice(0, 240),
        capabilities: Array.isArray(body.capabilities) ? body.capabilities.slice(0, 12).map(s => String(s).slice(0, 24)) : ["shell", "python", "files"],
        connectedAt: prev ? prev.connectedAt : now,
        lastSeenMs: now,
        busy: prev ? prev.busy : false,
        activeTask: prev ? prev.activeTask : "",
        activeJobId: prev ? (prev.activeJobId || "") : ""
      };
      this.nodes.set(nid, entry);
      return jsonResp({ ok: true, nodeId: nid, onlineCount: this.nodes.size });
    }

    if (p === "/poll" && request.method === "GET") {
      const nid = String(url.searchParams.get("nodeId") || "").slice(0, 64);
      this.pruneStoppingNodes(now);
      if (nid && this.stoppingNodes.has(nid)) {
        this.stoppingNodes.delete(nid);
        return jsonResp({ ok: true, job: { id: "stop_" + now, type: "stop" } });
      }
      if (!nid || !this.nodes.has(nid)) {
        return jsonResp({ ok: false, error: "Node not registered" }, 404);
      }
      const node = this.nodes.get(nid);
      node.lastSeenMs = now;
      // Single-threaded aura-node.py polling guarantees any previous job finished (even if /result failed)
      node.busy = false;
      node.activeTask = "";
      node.activeJobId = "";

      const queue = this.pendingQueues.get(nid);
      if (queue && queue.length > 0) {
        const nextJob = queue.shift();
        node.busy = true;
        node.activeTask = nextJob.type;
        node.activeJobId = nextJob.id;
        return jsonResp({ ok: true, job: nextJob });
      }

      if (request.signal && request.signal.aborted) {
        return jsonResp({ ok: true, job: null });
      }

      // Cancel any prior poll waiter for the same node
      const oldWaiter = this.pollWaiters.get(nid);
      if (oldWaiter) {
        clearTimeout(oldWaiter.timer);
        this.pollWaiters.delete(nid);
        oldWaiter.resolve(null);
      }

      const waitSec = Math.max(2, Math.min(24, Math.trunc(Number(url.searchParams.get("wait")) || 20)));
      let aborted = false;
      const job = await new Promise((resolve) => {
        const timer = setTimeout(() => {
          this.pollWaiters.delete(nid);
          resolve(null);
        }, waitSec * 1000);
        this.pollWaiters.set(nid, { resolve, timer });
        if (request.signal) {
          request.signal.addEventListener("abort", () => {
            if (this.pollWaiters.get(nid)?.timer === timer) {
              aborted = true;
              clearTimeout(timer);
              this.pollWaiters.delete(nid);
              resolve(null);
            }
          }, { once: true });
        }
      });

      const live = this.nodes.get(nid);
      if (live && !aborted) live.lastSeenMs = Date.now();
      if (job) {
        if (live) {
          live.busy = true;
          live.activeTask = job.type;
          live.activeJobId = job.id;
        }
        return jsonResp({ ok: true, job });
      }
      return jsonResp({ ok: true, job: null });
    }

    if (p === "/result" && request.method === "POST") {
      const body = await request.json().catch(() => null);
      if (!body || !body.jobId) return jsonResp({ ok: false, error: "jobId required" }, 400);
      const jid = String(body.jobId);
      const waiter = this.jobWaiters.get(jid);
      const reqNid = String(body.nodeId || "").slice(0, 64);
      if (waiter && reqNid && waiter.nodeId && waiter.nodeId !== reqNid) {
        return jsonResp({ ok: false, error: "Node mismatch for jobId" }, 403);
      }
      const nid = reqNid || (waiter ? waiter.nodeId : "");
      const node = nid ? this.nodes.get(nid) : null;
      if (node) {
        node.lastSeenMs = now;
        if (!node.activeJobId || node.activeJobId === jid) {
          node.busy = false;
          node.activeTask = "";
          node.activeJobId = "";
        }
      }
      if (waiter) {
        clearTimeout(waiter.timer);
        this.jobWaiters.delete(jid);
        const safeOut = { ok: Boolean(body.ok) };
        if (typeof body.exitCode === "number") safeOut.exitCode = body.exitCode;
        if (typeof body.stdout === "string") safeOut.stdout = body.stdout;
        if (typeof body.stderr === "string") safeOut.stderr = body.stderr;
        if (typeof body.error === "string") safeOut.error = body.error;
        if (typeof body.path === "string") safeOut.path = body.path;
        if (typeof body.sizeBytes === "number") safeOut.sizeBytes = body.sizeBytes;
        if (typeof body.base64 === "string") safeOut.base64 = body.base64;
        if (typeof body.durationMs === "number") safeOut.durationMs = body.durationMs;
        waiter.resolve(safeOut);
        return jsonResp({ ok: true, delivered: true });
      }
      return jsonResp({ ok: true, delivered: false });
    }

    if (p === "/offline" && request.method === "POST") {
      const body = await request.json().catch(() => ({}));
      const nid = String((body && body.nodeId) || "").slice(0, 64);
      if (nid) {
        this.evictNode(nid, "Compute node went offline during job");
      }
      return jsonResp({ ok: true, offline: true });
    }

    if (p === "/disconnect" && request.method === "POST") {
      const body = await request.json().catch(() => ({}));
      const nid = String((body && body.nodeId) || "").slice(0, 64);
      if (!nid) return jsonResp({ ok: false, error: "nodeId required" }, 400);
      const node = this.nodes.get(nid);
      if (!node) return jsonResp({ ok: false, error: "Node not found or already offline" }, 404);
      const stopJob = { id: "stop_" + Date.now(), type: "stop" };
      const pw = this.pollWaiters.get(nid);
      if (pw) {
        clearTimeout(pw.timer);
        this.pollWaiters.delete(nid);
        pw.resolve(stopJob);
      } else {
        this.stoppingNodes.set(nid, now + 120_000);
      }
      this.evictNode(nid, "Disconnected by user");
      return jsonResp({ ok: true, nodeId: nid, disconnected: true });
    }

    if (p === "/list" && request.method === "GET") {
      this.pruneStaleNodes(now);
      const nodes = [...this.nodes.values()].map(n => ({
        nodeId: n.nodeId,
        name: n.name,
        kind: n.kind,
        hostname: n.hostname,
        os: n.os,
        arch: n.arch,
        cpu: n.cpu,
        ramGb: n.ramGb,
        gpu: n.gpu,
        python: n.python,
        cwd: n.cwd,
        capabilities: n.capabilities,
        busy: Boolean(n.busy),
        activeTask: n.activeTask || "",
        ageSec: Math.max(0, Math.round((now - (n.lastSeenMs || now)) / 1000)),
        connectedAt: n.connectedAt
      }));
      return jsonResp({ ok: true, count: nodes.length, nodes });
    }

    if (p === "/dispatch" && request.method === "POST") {
      const body = await request.json().catch(() => null);
      if (!body || !body.type) return jsonResp({ ok: false, error: "Job type required" }, 400);
      const preferGpu = Boolean(body.preferGpu);
      const node = this.resolveOnlineNode(body.node || "", preferGpu);
      if (!node) {
        const hint = String(body.node || "").trim();
        return jsonResp({
          ok: false,
          error: hint && hint !== "auto"
            ? `No online compute node matched '${hint}'.`
            : "No online Cloud Compute Nodes connected. Paste the 1-line command in Google Colab, Cloud Shell, or any VPS."
        }, 503);
      }

      const jobId = "job_" + crypto.randomUUID().slice(0, 10);
      const timeoutSec = Math.max(6, Math.min(52, Math.trunc(Number(body.timeoutSeconds) || 40)));
      const job = {
        id: jobId,
        type: String(body.type),
        command: body.command,
        code: body.code,
        remotePath: body.remotePath,
        base64: body.base64,
        timeoutSeconds: Math.max(5, timeoutSec - 3)
      };

      const dequeueJob = () => {
        const q = this.pendingQueues.get(node.nodeId);
        if (!q) return;
        const idx = q.findIndex(j => j.id === jobId);
        if (idx >= 0) q.splice(idx, 1);
      };

      if (request.signal && request.signal.aborted) {
        return jsonResp({ ok: false, error: "CANCELLED: Request aborted by client" }, 499);
      }

      const waiterPromise = new Promise((resolve) => {
        const settle = (val) => {
          const w = this.jobWaiters.get(jobId);
          if (w) {
            clearTimeout(w.timer);
            this.jobWaiters.delete(jobId);
          }
          resolve(val);
        };
        const timer = setTimeout(() => {
          dequeueJob();
          const n = this.nodes.get(node.nodeId);
          if (n && n.activeJobId === jobId) {
            n.busy = false;
            n.activeTask = "";
            n.activeJobId = "";
          }
          settle({ ok: false, error: `Compute node '${node.name}' timed out after ${timeoutSec}s` });
        }, timeoutSec * 1000);
        this.jobWaiters.set(jobId, { resolve: settle, timer, nodeId: node.nodeId });
        if (request.signal) {
          request.signal.addEventListener("abort", () => {
            // Only dequeue if not yet delivered; do NOT clear busy on an already-running node job.
            dequeueJob();
            settle({ ok: false, error: "CANCELLED: Request aborted by client" });
          }, { once: true });
        }
      });

      const pollWaiter = this.pollWaiters.get(node.nodeId);
      if (pollWaiter) {
        clearTimeout(pollWaiter.timer);
        this.pollWaiters.delete(node.nodeId);
        node.busy = true;
        node.activeTask = job.type;
        node.activeJobId = jobId;
        node.lastSeenMs = Date.now();
        pollWaiter.resolve(job);
      } else {
        const q = this.pendingQueues.get(node.nodeId) || [];
        if (q.length >= 6) {
          const w = this.jobWaiters.get(jobId);
          if (w) { clearTimeout(w.timer); this.jobWaiters.delete(jobId); }
          return jsonResp({ ok: false, error: `Compute node '${node.name}' queue is full` }, 429);
        }
        q.push(job);
        this.pendingQueues.set(node.nodeId, q);
      }

      const result = await waiterPromise;
      return jsonResp({
        ...result,
        nodeName: node.name,
        nodeKind: node.kind,
        nodeGpu: node.gpu || ""
      }, result && result.ok === false && typeof result.exitCode !== "number" ? 502 : 200);
    }

    return jsonResp({ ok: false, error: "Not found" }, 404);
  }
}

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
  avax: "avalanche-2",
  ltc: "litecoin",
  link: "chainlink",
  sui: "sui",
  pepe: "pepe",
  shib: "shiba-inu",
  dot: "polkadot",
  pol: "matic-network",
  matic: "matic-network",
  uni: "uniswap",
  near: "near",
  apt: "aptos",
  arb: "arbitrum",
  op: "optimism",
  xlm: "stellar",
  hbar: "hedera-hashgraph",
  bch: "bitcoin-cash"
};

const COINGECKO_TO_SYMBOL = {
  bitcoin: "BTC",
  ethereum: "ETH",
  "the-open-network": "TON",
  solana: "SOL",
  notcoin: "NOT",
  "dogs-2": "DOGS",
  tether: "USDT",
  binancecoin: "BNB",
  tron: "TRX",
  dogecoin: "DOGE",
  ripple: "XRP",
  cardano: "ADA",
  "avalanche-2": "AVAX",
  litecoin: "LTC",
  chainlink: "LINK",
  sui: "SUI",
  pepe: "PEPE",
  "shiba-inu": "SHIB",
  polkadot: "DOT",
  "matic-network": "POL",
  uniswap: "UNI",
  near: "NEAR",
  aptos: "APT",
  arbitrum: "ARB",
  optimism: "OP",
  stellar: "XLM",
  "hedera-hashgraph": "HBAR",
  "bitcoin-cash": "BCH"
};

async function fetchCryptoPricesWithFallback(idList) {
  const uniqueIds = [...new Set(idList.map(x => String(x || "").trim().toLowerCase()).filter(Boolean))].slice(0, 5);
  if (!uniqueIds.length) throw new Error("No coin specified");
  const firstId = uniqueIds[0];
  const out = {};

  // 1. Primary: CoinGecko
  try {
    const cgUrl = `https://api.coingecko.com/api/v3/simple/price?ids=${encodeURIComponent(uniqueIds.join(","))}&vs_currencies=usd&include_24hr_change=true`;
    const res = await fetch(cgUrl, {
      signal: AbortSignal.timeout(6000),
      headers: { "User-Agent": "AuraGram-Hub/45.2.0", "Accept": "application/json" }
    });
    if (res.ok) {
      const data = await res.json();
      if (data && data[firstId] && typeof data[firstId].usd === "number" && Number.isFinite(data[firstId].usd)) {
        return { data, provider: "CoinGecko" };
      }
    }
  } catch (_) {}

  // 2. Fallback 1: Binance Market Data CDN (no US geo-block, no shared CF 429)
  const providersUsed = new Set();
  const pairToCid = new Map();
  const pairs = [];
  for (const cid of uniqueIds) {
    const sym = (COINGECKO_TO_SYMBOL[cid] || cid).toUpperCase();
    if (cid === "tether" || sym === "USDT") {
      out[cid] = { usd: 1.0, usd_24h_change: 0 };
      continue;
    }
    if (/^[A-Z0-9]{2,12}$/.test(sym)) {
      const pair = `${sym}USDT`;
      if (!pairToCid.has(pair)) {
        pairToCid.set(pair, cid);
        pairs.push(pair);
      }
    }
  }
  if (pairs.length > 0) {
    const applyTickerRow = (row) => {
      if (!row || !row.symbol) return;
      const cid = pairToCid.get(String(row.symbol).toUpperCase());
      if (!cid) return;
      const price = Number(row.lastPrice);
      const chg = Number(row.priceChangePercent);
      if (Number.isFinite(price) && price > 0) {
        out[cid] = Number.isFinite(chg) ? { usd: price, usd_24h_change: chg } : { usd: price };
        providersUsed.add("Binance Data");
      }
    };
    try {
      const bUrl = `https://data-api.binance.vision/api/v3/ticker/24hr?symbols=${encodeURIComponent(JSON.stringify(pairs))}`;
      const bRes = await fetch(bUrl, {
        signal: AbortSignal.timeout(7000),
        headers: { "User-Agent": "AuraGram-Hub/45.2.0", "Accept": "application/json" }
      });
      if (bRes.ok) {
        const rows = await bRes.json();
        if (Array.isArray(rows)) rows.forEach(applyTickerRow);
      } else if (bRes.status === 400 && pairs.length > 1) {
        for (const pair of pairs) {
          try {
            const oneRes = await fetch(`https://data-api.binance.vision/api/v3/ticker/24hr?symbol=${encodeURIComponent(pair)}`, {
              signal: AbortSignal.timeout(5000),
              headers: { "User-Agent": "AuraGram-Hub/45.2.0", "Accept": "application/json" }
            });
            if (oneRes.ok) applyTickerRow(await oneRes.json());
          } catch (_) {}
        }
      }
    } catch (_) {}
  }

  // 3. Fallback 2: Coinbase Spot API for any coin still missing
  for (const cid of uniqueIds) {
    if (out[cid] && typeof out[cid].usd === "number" && Number.isFinite(out[cid].usd)) continue;
    const sym = (COINGECKO_TO_SYMBOL[cid] || cid).toUpperCase();
    if (!/^[A-Z0-9]{2,12}$/.test(sym)) continue;
    try {
      const cbRes = await fetch(`https://api.coinbase.com/v2/prices/${encodeURIComponent(sym)}-USD/spot`, {
        signal: AbortSignal.timeout(6000),
        headers: { "User-Agent": "AuraGram-Hub/45.2.0", "Accept": "application/json" }
      });
      if (cbRes.ok) {
        const j = await cbRes.json();
        const amt = Number(j?.data?.amount);
        if (Number.isFinite(amt) && amt > 0) {
          out[cid] = { usd: amt };
          providersUsed.add("Coinbase");
        }
      }
    } catch (_) {}
  }

  if (!out[firstId] || typeof out[firstId].usd !== "number" || !Number.isFinite(out[firstId].usd)) {
    throw new Error("Coin not found or price providers unavailable: " + firstId);
  }
  return { data: out, provider: providersUsed.size > 0 ? [...providersUsed].join("/") : "fallback" };
}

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
      else if (fresh.length !== arr.length) rateBuckets.set(k, fresh);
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
    const host = (u.hostname || "").toLowerCase().replace(/^\[|\]$/g, "").replace(/\.+$/, "");
    if (!host) return false;
    if (host === "localhost" || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal")) {
      return false;
    }
    if (host.includes(":")) {
      if (host === "::1" || host === "::" || /^0+:/.test(host)
          || /^::[0-9a-f]{1,4}(:[0-9a-f]{1,4})?$/.test(host)
          || /^::ffff:/i.test(host)
          || /^64:ff9b:/i.test(host)
          || /^100::/i.test(host)
          || /^fe[89abcdef][0-9a-f]{0,2}:/i.test(host)
          || /^f[cd][0-9a-f]{0,2}:/i.test(host)
          || /^ff[0-9a-f]{2}:/i.test(host)) {
        return false;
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
      if (a === 198 && (b === 18 || b === 19)) return false;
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
      headers: { "User-Agent": "AuraGram-Hub/45.2.0" }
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
        "User-Agent": "AuraGram-Hub/45.2.0"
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

async function executeCronJob(env, job, force = false) {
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
      const idList = tokens.map(t => COIN_ALIASES[t.toLowerCase()] || t.toLowerCase()).filter(Boolean);
      if (!idList.length) throw new Error("No coin specified");
      const { data, provider } = await fetchCryptoPricesWithFallback(idList);
      const firstId = idList[0];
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
      if (provider && provider !== "CoinGecko") {
        lines.push(`(via ${provider})`);
      }
      const lowerCond = cond.toLowerCase();
      if (lowerCond.startsWith("above:")) {
        const rawVal = lowerCond.slice(6).trim().replace(/^\$/, "").replace(/,/g, "");
        const thresh = rawVal ? Number(rawVal) : NaN;
        if (!Number.isFinite(thresh)) throw new Error("Invalid price threshold");
        const hit = price > thresh;
        const armedKey = "triggered:above:" + thresh;
        triggered = hit && prevState !== armedKey;
        newState = hit ? armedKey : "armed";
        statusText = hit ? (triggered ? `Triggered > ${thresh} ($${price})` : `Above ${thresh} ($${price}, alerted)`) : `Holding $${price} (target > ${thresh})`;
      } else if (lowerCond.startsWith("below:")) {
        const rawVal = lowerCond.slice(6).trim().replace(/^\$/, "").replace(/,/g, "");
        const thresh = rawVal ? Number(rawVal) : NaN;
        if (!Number.isFinite(thresh)) throw new Error("Invalid price threshold");
        const hit = price < thresh;
        const armedKey = "triggered:below:" + thresh;
        triggered = hit && prevState !== armedKey;
        newState = hit ? armedKey : "armed";
        statusText = hit ? (triggered ? `Triggered < ${thresh} ($${price})` : `Below ${thresh} ($${price}, alerted)`) : `Holding $${price} (target < ${thresh})`;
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
      if (!force && prevState && prevState === hash) {
        return { ok: true, triggered: false, newState: hash, statusText: "Unchanged (skipped AI)", detail: "Page unchanged" };
      }
      const aiRes = await env.AI.run("@cf/meta/llama-3.1-8b-instruct-fast", {
        messages: [
          { role: "system", content: "Summarize the key updates or facts from this web page in 3 ultra-concise bullet points." },
          { role: "user", content: (cond ? `Focus: ${cond}\n\n` : "") + text }
        ],
        max_tokens: 350
      });
      const summary = String((aiRes && (aiRes.response || (aiRes.choices && aiRes.choices[0] && aiRes.choices[0].message && aiRes.choices[0].message.content))) || "").trim();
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
        version: "45.2.0",
        d1Ready: Boolean(env.DB),
        aiReady: Boolean(env.AI),
        browserRenderingReady: Boolean(env.CF_BR_TOKEN && env.CF_ACCOUNT_ID),
        computeNodesReady: Boolean(env.COMPUTE_NODES),
        browserEndpoints: ["render", "screenshot", "pdf", "scrape", "links", "json", "content"]
      });
    }

    // ---- Public Compute Node Script & Colab Starter Notebook ----
    if (path === "/nodes/script" && request.method === "GET") {
      const dynamicScript = AURA_NODE_SCRIPT.replace(
        'DEFAULT_HUB = "https://auragram-hub.aaateam2.workers.dev"',
        `DEFAULT_HUB = ${JSON.stringify(url.origin)}`
      );
      return new Response(dynamicScript, {
        status: 200,
        headers: {
          "Content-Type": "text/x-python; charset=utf-8",
          "Cache-Control": "public, max-age=60",
          ...CORS
        }
      });
    }

    if (path === "/nodes/colab.ipynb" && request.method === "GET") {
      return new Response(JSON.stringify(buildColabNotebookJson(url.origin), null, 2), {
        status: 200,
        headers: {
          "Content-Type": "application/json; charset=utf-8",
          "Content-Disposition": "attachment; filename=\"AuraGram_Compute_Node.ipynb\"",
          "Cache-Control": "public, max-age=60",
          ...CORS
        }
      });
    }

    // ---- Public Live Site Serving (GET /s/<slug>) ----
    if (path.startsWith("/s/") && request.method === "GET") {
      if (!env.DB) return new Response("Database unavailable", { status: 503 });
      const pubIpHash = await getIpHash(request);
      const waitSec = checkRate("site_get", pubIpHash, 120, "unknown");
      if (waitSec > 0) return new Response("Rate limit exceeded", { status: 429, headers: { "Retry-After": String(waitSec) } });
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
          "Content-Security-Policy": "sandbox allow-scripts allow-forms allow-popups allow-downloads; default-src 'self' 'unsafe-inline' 'unsafe-eval' https: data: blob:; form-action https:; base-uri 'none'; frame-ancestors https://web.telegram.org https://*.telegram.org;"
        }
      });
    }

    // ---- Authenticated Routes (Bearer token -> SHA-256 owner isolation) ----
    const ownerHash = await getOwnerHash(request);
    if (!ownerHash) {
      return jsonResp({ ok: false, error: "Missing or invalid Bearer token (min 12 chars)" }, 401);
    }
    const ipHash = await getIpHash(request);

    // ---- Cloud Compute Nodes Bridge (Colab · Cloud Shell · Kaggle · Codespaces · VPS) ----
    if (path.startsWith("/nodes/")) {
      if (!env.COMPUTE_NODES) {
        return jsonResp({ ok: false, error: "Compute Nodes Durable Object binding not enabled" }, 503);
      }
      const sub = path.slice(7).trim();
      const stub = env.COMPUTE_NODES.get(env.COMPUTE_NODES.idFromName(ownerHash));

      if (sub === "register" && request.method === "POST") {
        const waitSec = checkRate("node_reg", ownerHash, 30, ipHash);
        if (waitSec > 0) return jsonResp({ ok: false, error: `Rate limit reached. Retry in ${waitSec}s.` }, 429, { "Retry-After": String(waitSec) });
        const parsed = await readJsonObject(request, 16_384);
        if (!parsed.ok) return parsed.resp;
        return await stub.fetch("https://do/register", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify(parsed.body)
        });
      }

      if (sub === "poll" && request.method === "GET") {
        const waitSec = checkRate("node_poll", ownerHash, 90, ipHash);
        if (waitSec > 0) return jsonResp({ ok: false, error: `Rate limit reached. Retry in ${waitSec}s.` }, 429, { "Retry-After": String(waitSec) });
        return await stub.fetch(`https://do/poll${url.search}`, {
          method: "GET",
          signal: request.signal
        });
      }

      if (sub === "result" && request.method === "POST") {
        const waitSec = checkRate("node_res", ownerHash, 60, ipHash);
        if (waitSec > 0) return jsonResp({ ok: false, error: `Rate limit reached. Retry in ${waitSec}s.` }, 429, { "Retry-After": String(waitSec) });
        const parsed = await readJsonObject(request, MAX_NODE_FILE_B64 + 131_072);
        if (!parsed.ok) return parsed.resp;
        return await stub.fetch("https://do/result", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify(parsed.body)
        });
      }

      if (sub === "offline" && request.method === "POST") {
        const waitSec = checkRate("node_off", ownerHash, 30, ipHash);
        if (waitSec > 0) return jsonResp({ ok: false, error: `Rate limit reached. Retry in ${waitSec}s.` }, 429, { "Retry-After": String(waitSec) });
        const parsed = await readJsonObject(request, 4_096);
        if (!parsed.ok) return parsed.resp;
        return await stub.fetch("https://do/offline", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify(parsed.body)
        });
      }

      if (sub === "disconnect" && request.method === "POST") {
        const waitSec = checkRate("node_disc", ownerHash, 30, ipHash);
        if (waitSec > 0) return jsonResp({ ok: false, error: `Rate limit reached. Retry in ${waitSec}s.` }, 429, { "Retry-After": String(waitSec) });
        const parsed = await readJsonObject(request, 4_096);
        if (!parsed.ok) return parsed.resp;
        return await stub.fetch("https://do/disconnect", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify(parsed.body)
        });
      }

      if (sub === "list" && request.method === "GET") {
        const waitSec = checkRate("node_list", ownerHash, 60, ipHash);
        if (waitSec > 0) return jsonResp({ ok: false, error: `Rate limit reached. Retry in ${waitSec}s.` }, 429, { "Retry-After": String(waitSec) });
        return await stub.fetch("https://do/list", { method: "GET" });
      }

      if (sub === "exec" && request.method === "POST") {
        const waitSec = checkRate("node_exec", ownerHash, 30, ipHash);
        if (waitSec > 0) return jsonResp({ ok: false, error: `Compute Node rate limit reached. Retry in ${waitSec}s.` }, 429, { "Retry-After": String(waitSec) });
        const parsed = await readJsonObject(request, 160_000);
        if (!parsed.ok) return parsed.resp;
        const b = parsed.body;
        const isPy = String(b.language || b.type || "").toLowerCase() === "python";
        const payload = {
          type: isPy ? "python" : "exec",
          node: String(b.node || "auto"),
          command: isPy ? undefined : String(b.command || ""),
          code: isPy ? String(b.code || b.command || "") : undefined,
          preferGpu: Boolean(b.preferGpu || isPy),
          timeoutSeconds: Number(b.timeoutSeconds) || 40
        };
        if (isPy ? !payload.code.trim() : !payload.command.trim()) {
          return jsonResp({ ok: false, error: isPy ? "code is required" : "command is required" }, 400);
        }
        return await stub.fetch("https://do/dispatch", {
          method: "POST",
          signal: request.signal,
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify(payload)
        });
      }

      if (sub === "upload" && request.method === "POST") {
        const waitSec = checkRate("node_io", ownerHash, 20, ipHash);
        if (waitSec > 0) return jsonResp({ ok: false, error: `Rate limit reached. Retry in ${waitSec}s.` }, 429, { "Retry-After": String(waitSec) });
        const parsed = await readJsonObject(request, MAX_NODE_FILE_B64 + 32_768);
        if (!parsed.ok) return parsed.resp;
        const b = parsed.body;
        if (!b.remotePath || typeof b.base64 !== "string") {
          return jsonResp({ ok: false, error: "remotePath and base64 are required" }, 400);
        }
        if (b.base64.length > MAX_NODE_FILE_B64) {
          return jsonResp({ ok: false, error: "File exceeds 6 MB limit" }, 413);
        }
        return await stub.fetch("https://do/dispatch", {
          method: "POST",
          signal: request.signal,
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            type: "upload",
            node: String(b.node || "auto"),
            remotePath: String(b.remotePath),
            base64: b.base64,
            timeoutSeconds: 40
          })
        });
      }

      if (sub === "download" && request.method === "POST") {
        const waitSec = checkRate("node_io", ownerHash, 20, ipHash);
        if (waitSec > 0) return jsonResp({ ok: false, error: `Rate limit reached. Retry in ${waitSec}s.` }, 429, { "Retry-After": String(waitSec) });
        const parsed = await readJsonObject(request, 8_192);
        if (!parsed.ok) return parsed.resp;
        const b = parsed.body;
        if (!b.remotePath) {
          return jsonResp({ ok: false, error: "remotePath is required" }, 400);
        }
        return await stub.fetch("https://do/dispatch", {
          method: "POST",
          signal: request.signal,
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            type: "download",
            node: String(b.node || "auto"),
            remotePath: String(b.remotePath),
            timeoutSeconds: 40
          })
        });
      }

      return jsonResp({ ok: false, error: "Unknown /nodes/ endpoint: " + sub }, 404);
    }

    // ---- Cloudflare Cloud Browser Rendering Suite (Zero D1 dependency, Free 10 min/day) ----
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
      const hasHtmlInput = typeof body.html === "string" && body.html.trim().length > 0;
      let sanitizedPdfBody = hasHtmlInput ? rawHtml : "";
      if (hasHtmlInput) {
        // Fixed-point loop defeats nested reconstruction (e.g. <scr<script>ipt>) and HTML5 slash/adjacent-quote handlers
        for (let pass = 0; pass < 6; pass++) {
          const prev = sanitizedPdfBody;
          sanitizedPdfBody = sanitizedPdfBody
            .replace(/<script\b[^>]*>[\s\S]*?<\/script\s*>/gi, "")
            .replace(/<\/?script\b[^>]*>/gi, "")
            .replace(/<iframe\b[^>]*>[\s\S]*?<\/iframe\s*>/gi, "")
            .replace(/<\/?iframe\b[^>]*>/gi, "")
            .replace(/<frame\b[^>]*>[\s\S]*?<\/frame\s*>/gi, "")
            .replace(/<\/?frame\b[^>]*>/gi, "")
            .replace(/<frameset\b[^>]*>[\s\S]*?<\/frameset\s*>/gi, "")
            .replace(/<\/?frameset\b[^>]*>/gi, "")
            .replace(/<object\b[^>]*>[\s\S]*?<\/object\s*>/gi, "")
            .replace(/<\/?object\b[^>]*>/gi, "")
            .replace(/<svg\b[^>]*>[\s\S]*?<\/svg\s*>/gi, "")
            .replace(/<\/?svg\b[^>]*>/gi, "")
            .replace(/<\/?(?:meta|embed|link|base)\b[^>]*>/gi, "")
            .replace(/(?:[\s/"'`])on[a-z]+\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+)/gi, "")
            .replace(/(?:[\s/"'`])(?:xlink:)?(?:src|href|formaction|action|poster|data)\s*=\s*(?:"(?!data:)[^"]*"|'(?!data:)[^']*'|(?!(?:"|')?data:)[^\s>]+)/gi, "");
          if (sanitizedPdfBody === prev) break;
        }
        sanitizedPdfBody = sanitizedPdfBody.trim();
      }
      const meaningfulPdfText = sanitizedPdfBody
        .replace(/<!--[\s\S]*?-->/g, "")
        .replace(/<[^>]*>/g, "")
        .replace(/&nbsp;|&#160;/gi, " ")
        .trim();
      const hasDataImg = /<img\b[^>]*\ssrc\s*=\s*["']?data:image\//i.test(sanitizedPdfBody);
      const pdfCspMeta = `<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'none'; style-src 'unsafe-inline'; img-src data:; font-src data:;">`;
      let safePdfHtml = "";
      if (sanitizedPdfBody && (meaningfulPdfText.length > 0 || hasDataImg)) {
        if (/<head(?:\s[^>]*)?>/i.test(sanitizedPdfBody)) {
          safePdfHtml = sanitizedPdfBody.replace(/<head(?:\s[^>]*)?>/i, (m) => m + "\n" + pdfCspMeta);
        } else if (/^\s*<!doctype\b/i.test(sanitizedPdfBody)) {
          safePdfHtml = sanitizedPdfBody.replace(/^\s*<!doctype[^>]*>/i, (m) => m + "\n<head>" + pdfCspMeta + "</head>");
        } else {
          safePdfHtml = `<!DOCTYPE html><html><head>${pdfCspMeta}</head><body>\n${sanitizedPdfBody}\n</body></html>`;
        }
      }

      if (sub === "pdf" && hasHtmlInput) {
        if (!safePdfHtml) {
          return jsonResp({ ok: false, error: "PDF html content is empty after sanitization" }, 400);
        }
      } else {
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
        for (let i = 0; i < u8.length; i += 8192) {
          bin += String.fromCharCode(...u8.subarray(i, i + 8192));
        }
        return btoa(bin);
      };

      const browserUpstreamError = (cfResp, label, detail) => {
        if (cfResp && cfResp.status === 429) {
          return jsonResp({ ok: false, error: "Cloud Browser rate limit reached (free tier allows 6 requests/min) — wait 10s and retry." }, 429);
        }
        const suffix = cfResp ? ` (HTTP ${cfResp.status})` : "";
        const det = detail ? `: ${String(detail).slice(0, 180)}` : "";
        return jsonResp({ ok: false, error: label + suffix + det }, 503);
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
            return browserUpstreamError(cfResp, "Browser Rendering unavailable or daily free quota exhausted");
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
            return browserUpstreamError(cfResp, "Cloud screenshot failed", errTxt);
          }
          const cl = Number(cfResp.headers.get("Content-Length") || 0);
          if (cl > 8_000_000) return jsonResp({ ok: false, error: "Screenshot exceeds 8 MB cap" }, 502);
          const buf = new Uint8Array(await cfResp.arrayBuffer());
          if (buf.byteLength === 0 || buf.byteLength > 4_500_000) {
            return jsonResp({ ok: false, error: "Screenshot empty or exceeds 4.5 MB cap" }, 502);
          }
          return jsonResp({ ok: true, contentType: "image/png", width: w, height: h, sizeBytes: buf.byteLength, base64: bytesToB64(buf) });
        }

        if (sub === "pdf") {
          const payload = hasHtmlInput
            ? {
                html: safePdfHtml,
                pdfOptions: { printBackground: true, landscape: Boolean(body.landscape) },
                rejectRequestPattern: ["^(?!data:|about:blank)"]
              }
            : { url: targetUrl, pdfOptions: { printBackground: true, landscape: Boolean(body.landscape) }, gotoOptions: { waitUntil: "networkidle2", timeout: 14000 } };
          const cfResp = await fetch(`${cfBase}/pdf`, {
            method: "POST",
            signal: AbortSignal.timeout(25000),
            headers: cfHeaders,
            body: JSON.stringify(payload)
          });
          if (!cfResp.ok) {
            const errTxt = await cfResp.text().catch(() => "");
            return browserUpstreamError(cfResp, "Cloud PDF failed", errTxt);
          }
          const cl = Number(cfResp.headers.get("Content-Length") || 0);
          if (cl > 8_000_000) return jsonResp({ ok: false, error: "PDF exceeds 8 MB cap" }, 502);
          const buf = new Uint8Array(await cfResp.arrayBuffer());
          if (buf.byteLength === 0 || buf.byteLength > 5_000_000) {
            return jsonResp({ ok: false, error: "PDF empty or exceeds 5 MB cap" }, 502);
          }
          return jsonResp({ ok: true, contentType: "application/pdf", sizeBytes: buf.byteLength, base64: bytesToB64(buf) });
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
            return browserUpstreamError(cfResp, "Cloud links extraction failed");
          }
          const links = Array.isArray(raw.result) ? raw.result.slice(0, 150) : [];
          return jsonResp({ ok: true, count: links.length, links });
        }

        if (sub === "scrape") {
          const rawSels = Array.isArray(body.selectors) ? body.selectors : (body.selector ? [body.selector] : ["h1, h2, h3, p, a"]);
          let elements = rawSels.slice(0, 12).map(s => ({ selector: String(s || "").trim().slice(0, 160) })).filter(e => e.selector);
          if (elements.length === 0) elements = [{ selector: "h1, h2, h3, p, a" }];
          const cfResp = await fetch(`${cfBase}/scrape`, {
            method: "POST",
            signal: AbortSignal.timeout(22000),
            headers: cfHeaders,
            body: JSON.stringify({ url: targetUrl, elements })
          });
          const raw = await cfResp.json().catch(() => null);
          if (!cfResp.ok || !raw || !raw.success) {
            return browserUpstreamError(cfResp, "Cloud scrape failed");
          }
          const scrapeStr = JSON.stringify(raw.result ?? null);
          return jsonResp({ ok: true, result: scrapeStr.length > 262_144 ? (scrapeStr.slice(0, 262_144) + "...[truncated]") : raw.result });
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
            return browserUpstreamError(cfResp, "Cloud JSON extraction failed");
          }
          const jsonStr = JSON.stringify(raw.result ?? null);
          return jsonResp({ ok: true, result: jsonStr.length > 262_144 ? (jsonStr.slice(0, 262_144) + "...[truncated]") : raw.result });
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
            return browserUpstreamError(cfResp, "Cloud HTML content failed");
          }
          return jsonResp({ ok: true, html: String(raw.result || "").slice(0, 120_000) });
        }

        return jsonResp({ ok: false, error: "Unknown /browser/ endpoint: " + sub }, 404);
      } catch (err) {
        return jsonResp({ ok: false, error: "Browser Rendering error: " + String(err && err.message || err) }, 503);
      }
    }

    if (!env.DB) {
      return jsonResp({ ok: false, error: "D1 binding not available" }, 503);
    }
    await ensureSchemaOnce(env.DB);

    // ---- Publish Site / Mini App ----
    if (path === "/sites/publish" && request.method === "POST") {
      const waitSec = checkRate("site_pub", ownerHash, 15, ipHash);
      if (waitSec > 0) return jsonResp({ ok: false, error: `Rate limit reached. Retry in ${waitSec}s.` }, 429, { "Retry-After": String(waitSec) });

      const parsed = await readJsonObject(request, 786_432);
      if (!parsed.ok) return parsed.resp;
      const body = parsed.body;
      const html = typeof body.html === "string" ? body.html : "";
      if (!html.trim()) return jsonResp({ ok: false, error: "Missing HTML content" }, 400);
      const byteLen = new TextEncoder().encode(html).length;
      if (byteLen > MAX_SITE_BYTES) {
        return jsonResp({ ok: false, error: `HTML exceeds ${MAX_SITE_BYTES / 1024} KB free limit` }, 413);
      }

      const rawSlug = String(body.slug || "").trim();
      let slug = sanitizeSlug(rawSlug);
      if (rawSlug && (!slug || slug.length < 3 || RESERVED_SLUGS.has(slug))) {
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
        const gCnt = await env.DB.prepare(`SELECT COUNT(*) AS c FROM sites`).first();
        if (gCnt && Number(gCnt.c) >= 5000) {
          return jsonResp({ ok: false, error: "Global free hub capacity reached" }, 503);
        }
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
      const waitSec = checkRate("site_list", ownerHash, 30, ipHash);
      if (waitSec > 0) return jsonResp({ ok: false, error: `Rate limit reached. Retry in ${waitSec}s.` }, 429, { "Retry-After": String(waitSec) });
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
      const waitSec = checkRate("site_del", ownerHash, 30, ipHash);
      if (waitSec > 0) return jsonResp({ ok: false, error: `Rate limit reached. Retry in ${waitSec}s.` }, 429, { "Retry-After": String(waitSec) });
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
      if (jobType === "url_watch" && condition.toLowerCase().startsWith("contains:") && condition.slice(9).trim().length === 0) {
        return jsonResp({ ok: false, error: "Condition 'contains:<text>' requires non-empty search text" }, 400);
      }
      if (ntfyTopic && !isValidNtfyTopic(ntfyTopic)) {
        return jsonResp({ ok: false, error: "Invalid ntfyTopic format" }, 400);
      }
      if (jobType === "crypto_alert") {
        const lc = condition.toLowerCase();
        if (lc.startsWith("above:") || lc.startsWith("below:")) {
          const rawVal = lc.slice(6).trim().replace(/^\$/, "").replace(/,/g, "");
          const thresh = rawVal ? Number(rawVal) : NaN;
          if (!Number.isFinite(thresh)) {
            return jsonResp({ ok: false, error: "Condition 'above:<num>' / 'below:<num>' requires a numeric threshold" }, 400);
          }
        }
      }

      const gCronCnt = await env.DB.prepare(`SELECT COUNT(*) AS c FROM crons`).first();
      if (gCronCnt && Number(gCronCnt.c) >= 2000) {
        return jsonResp({ ok: false, error: "Global free hub capacity reached" }, 503);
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
      const waitSec = checkRate("cron_list", ownerHash, 30, ipHash);
      if (waitSec > 0) return jsonResp({ ok: false, error: `Rate limit reached. Retry in ${waitSec}s.` }, 429, { "Retry-After": String(waitSec) });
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
      const outcome = await executeCronJob(env, job, true);
      const now = Date.now();
      const nextMs = now + Math.max(15, Number(job.interval_minutes) || 60) * 60_000;
      await env.DB.prepare(
        `UPDATE crons SET last_state = ?, last_status = ?, last_run_ms = ?, next_run_ms = ? WHERE id = ?`
      ).bind(outcome.newState, outcome.statusText.slice(0, 160), now, nextMs, job.id).run();
      return jsonResp({ ok: outcome.ok, id: job.id, triggered: outcome.triggered, status: outcome.statusText, detail: outcome.detail });
    }

    if (path.startsWith("/cron/") && request.method === "DELETE") {
      const waitSec = checkRate("cron_del", ownerHash, 30, ipHash);
      if (waitSec > 0) return jsonResp({ ok: false, error: `Rate limit reached. Retry in ${waitSec}s.` }, 429, { "Retry-After": String(waitSec) });
      const id = path.slice(6).trim();
      if (!id) return jsonResp({ ok: false, error: "Invalid cron id" }, 400);
      const res = await env.DB.prepare(`DELETE FROM crons WHERE id = ? AND owner_hash = ?`).bind(id, ownerHash).run();
      const changes = (res && res.meta && res.meta.changes) || 0;
      if (changes === 0) return jsonResp({ ok: false, error: "Cloud cron not found" }, 404);
      return jsonResp({ ok: true, id, deleted: true });
    }

    return jsonResp({ ok: false, error: "Not found" }, 404);
  },

  async scheduled(event, env, ctx) {
    if (!env.DB) return;
    await ensureSchemaOnce(env.DB);
    const now = Date.now();
    const due = await env.DB.prepare(
      `SELECT * FROM (
         SELECT *, ROW_NUMBER() OVER (PARTITION BY owner_hash ORDER BY next_run_ms ASC) AS rn
         FROM crons
         WHERE enabled = 1 AND next_run_ms <= ?
       )
       WHERE rn <= 3
       ORDER BY rn ASC, next_run_ms ASC
       LIMIT 24`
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
        const outcome = await executeCronJob(env, job, false);
        const finishMs = Date.now();
        await env.DB.prepare(
          `UPDATE crons SET last_state = ?, last_status = ?, last_run_ms = ? WHERE id = ?`
        ).bind(outcome.newState, outcome.statusText.slice(0, 160), finishMs, job.id).run();
      }));
    }
  }
};
