// Samap Print - Cloudflare Worker
// Person A uploads files on the website; person B's phone app polls for jobs and prints them.
import PAGE from "./page.html";

const MAX_FILE = 20 * 1024 * 1024;            // 20 MB
const ALLOWED_MIME = ["image/jpeg", "application/pdf"];
const STALE_CLAIM_MS = 5 * 60 * 1000;          // claimed but no news for 5 min -> give to phone again
const STALE_PRINTING_MS = 20 * 60 * 1000;      // printing with no news for 20 min -> failed
const ONLINE_MS = 60 * 1000;

export default {
  async fetch(req, env) {
    try {
      return await route(req, env);
    } catch (e) {
      return json({ error: String((e && e.message) || e) }, 500);
    }
  },
  async scheduled(_event, env) {
    await cleanup(env);
  },
};

async function route(req, env) {
  const url = new URL(req.url);
  const p = url.pathname;
  const m = req.method;

  if (m === "GET" && (p === "/" || p === "/index.html")) {
    return new Response(PAGE, {
      headers: { "content-type": "text/html; charset=utf-8", "cache-control": "no-store" },
    });
  }

  // ---------- Person A (website) ----------
  if (p.startsWith("/api/") && !p.startsWith("/api/device/")) {
    if (!(await pinOk(req, env))) return json({ error: "Wrong PIN" }, 401);

    if (m === "GET" && p === "/api/status") return status(env);
    if (m === "POST" && p === "/api/jobs") return createJob(req, env);

    let mm = p.match(/^\/api\/jobs\/([A-Za-z0-9-]+)\/(cancel|retry)$/);
    if (m === "POST" && mm) return mm[2] === "cancel" ? cancelJob(env, mm[1]) : retryJob(env, mm[1]);
    return json({ error: "Not found" }, 404);
  }

  // ---------- Person B's phone app ----------
  if (p.startsWith("/api/device/")) {
    if (!deviceOk(req, env)) return json({ error: "Wrong device key" }, 401);

    if (m === "POST" && p === "/api/device/poll") return devicePoll(req, env);
    let mm = p.match(/^\/api\/device\/file\/([A-Za-z0-9-]+)$/);
    if (m === "GET" && mm) return deviceFile(env, mm[1]);
    mm = p.match(/^\/api\/device\/jobs\/([A-Za-z0-9-]+)$/);
    if (m === "POST" && mm) return deviceReport(req, env, mm[1]);
    return json({ error: "Not found" }, 404);
  }

  return new Response("Not found", { status: 404 });
}

// ---------------- auth ----------------
function safeEqual(a, b) {
  a = String(a || "");
  b = String(b || "");
  if (!a || !b || a.length !== b.length) return false;
  let r = 0;
  for (let i = 0; i < a.length; i++) r |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return r === 0;
}

async function pinOk(req, env) {
  const ok = safeEqual(req.headers.get("x-pin"), env.PRINT_PIN);
  if (!ok) await new Promise((r) => setTimeout(r, 800)); // slows down PIN guessing
  return ok;
}

function deviceOk(req, env) {
  const h = req.headers.get("authorization") || "";
  return safeEqual(h.replace(/^Bearer\s+/i, ""), env.DEVICE_TOKEN);
}

// ---------------- helpers ----------------
function json(obj, status = 200) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: { "content-type": "application/json", "cache-control": "no-store" },
  });
}

function cleanOptions(o) {
  o = o || {};
  const pick = (v, list, d) => (list.includes(v) ? v : d);
  let copies = parseInt(o.copies, 10);
  if (!(copies >= 1 && copies <= 20)) copies = 1;
  let pages = String(o.pages || "").replace(/\s+/g, "");
  if (!/^(\d+(-\d+)?)(,\d+(-\d+)?)*$/.test(pages)) pages = "";
  return {
    color: pick(o.color, ["color", "monochrome"], "color"),
    effect: pick(o.effect, ["none", "gray", "sepia"], "none"),
    copies,
    pages,
    paper: pick(o.paper, ["A4", "A5", "4x6", "Letter"], "A4"),
    quality: pick(o.quality, ["draft", "normal", "high"], "normal"),
    fit: pick(o.fit, ["fit", "fill"], "fit"),
  };
}

function rowToJob(r) {
  return {
    id: r.id,
    created: r.created,
    updated: r.updated,
    filename: r.filename,
    mime: r.mime,
    size: r.size,
    options: JSON.parse(r.options),
    state: r.state,
    message: r.message,
  };
}

// ---------------- website API ----------------
async function status(env) {
  const dev = await env.DB.prepare("SELECT * FROM device WHERE id = 1").first();
  const { results } = await env.DB.prepare(
    "SELECT * FROM jobs ORDER BY created DESC LIMIT 15"
  ).all();
  const now = Date.now();
  return json({
    now,
    device: dev
      ? {
          online: now - dev.last_seen < ONLINE_MS,
          lastSeen: dev.last_seen,
          printer: dev.printer,
          printerState: dev.printer_state,
          reasons: dev.reasons ? dev.reasons.split(",") : [],
          app: dev.app,
        }
      : null,
    jobs: results.map(rowToJob),
  });
}

async function createJob(req, env) {
  const form = await req.formData();
  const file = form.get("file");
  if (!file || typeof file === "string") return json({ error: "No file" }, 400);
  if (!ALLOWED_MIME.includes(file.type)) return json({ error: "Only photos and PDF files" }, 400);
  if (file.size > MAX_FILE) return json({ error: "File is bigger than 20 MB" }, 400);
  if (file.size === 0) return json({ error: "File is empty" }, 400);

  let opts = {};
  try {
    opts = JSON.parse(form.get("options") || "{}");
  } catch (_) {}
  opts = cleanOptions(opts);

  const id = crypto.randomUUID();
  const now = Date.now();
  const name = String(file.name || "file").slice(0, 120);
  await env.FILES.put("f:" + id, await file.arrayBuffer(), { metadata: { mime: file.type } });
  await env.DB.prepare(
    "INSERT INTO jobs (id, created, updated, filename, mime, size, options, state, message) VALUES (?,?,?,?,?,?,?,'queued','')"
  )
    .bind(id, now, now, name, file.type, file.size, JSON.stringify(opts))
    .run();
  return json({ ok: true, id });
}

async function cancelJob(env, id) {
  const r = await env.DB.prepare(
    "UPDATE jobs SET state='canceled', message='Cancelled', updated=? WHERE id=? AND state IN ('queued','failed')"
  )
    .bind(Date.now(), id)
    .run();
  if (!r.meta.changes) return json({ error: "Too late to cancel (already sent to printer)" }, 409);
  await env.FILES.delete("f:" + id);
  return json({ ok: true });
}

async function retryJob(env, id) {
  const r = await env.DB.prepare(
    "UPDATE jobs SET state='queued', message='', updated=? WHERE id=? AND state='failed'"
  )
    .bind(Date.now(), id)
    .run();
  if (!r.meta.changes) return json({ error: "Only failed jobs can be retried" }, 409);
  return json({ ok: true });
}

// ---------------- device API ----------------
async function devicePoll(req, env) {
  let body = {};
  try {
    body = await req.json();
  } catch (_) {}
  const now = Date.now();
  const reasons = Array.isArray(body.reasons) ? body.reasons.slice(0, 10).join(",") : "";
  await env.DB.prepare(
    `INSERT INTO device (id, last_seen, printer, printer_state, reasons, app) VALUES (1,?,?,?,?,?)
     ON CONFLICT(id) DO UPDATE SET last_seen=excluded.last_seen, printer=excluded.printer,
       printer_state=excluded.printer_state, reasons=excluded.reasons, app=excluded.app`
  )
    .bind(now, String(body.printer || "").slice(0, 200), String(body.printerState || "").slice(0, 40),
      reasons.slice(0, 400), String(body.app || "").slice(0, 40))
    .run();

  if (!body.claim) return json({ job: null });

  // Atomically take the oldest waiting job (or one a phone took but never reported on).
  const row = await env.DB.prepare(
    `UPDATE jobs SET state='claimed', updated=?1, message='Phone received the job'
     WHERE id = (SELECT id FROM jobs WHERE state='queued' OR (state='claimed' AND updated < ?2)
                 ORDER BY created LIMIT 1)
     RETURNING *`
  )
    .bind(now, now - STALE_CLAIM_MS)
    .first();
  return json({ job: row ? rowToJob(row) : null });
}

async function deviceFile(env, id) {
  const { value, metadata } = await env.FILES.getWithMetadata("f:" + id, { type: "arrayBuffer" });
  if (!value) return json({ error: "File not found (yet)" }, 404);
  return new Response(value, {
    headers: { "content-type": (metadata && metadata.mime) || "application/octet-stream" },
  });
}

async function deviceReport(req, env, id) {
  let body = {};
  try {
    body = await req.json();
  } catch (_) {}
  const state = ["printing", "done", "failed"].includes(body.state) ? body.state : null;
  if (!state) return json({ error: "Bad state" }, 400);
  const msg = String(body.message || "").slice(0, 300);
  const r = await env.DB.prepare(
    "UPDATE jobs SET state=?, message=?, updated=? WHERE id=? AND state IN ('claimed','printing')"
  )
    .bind(state, msg, Date.now(), id)
    .run();
  if (state === "done") await env.FILES.delete("f:" + id);
  return json({ ok: true, changed: r.meta.changes });
}

// ---------------- cleanup (cron) ----------------
async function cleanup(env) {
  const now = Date.now();
  await env.DB.prepare(
    "UPDATE jobs SET state='failed', message='No news from the phone - press Retry', updated=? WHERE state='printing' AND updated < ?"
  )
    .bind(now, now - STALE_PRINTING_MS)
    .run();
  // Files of finished jobs older than 2 days, rows older than 7 days.
  const { results } = await env.DB.prepare(
    "SELECT id FROM jobs WHERE state IN ('done','failed','canceled') AND updated < ? LIMIT 200"
  )
    .bind(now - 2 * 86400000)
    .all();
  for (const r of results) await env.FILES.delete("f:" + r.id);
  await env.DB.prepare("DELETE FROM jobs WHERE updated < ?").bind(now - 7 * 86400000).run();
}
