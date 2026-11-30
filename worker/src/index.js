// Attendance sync (phase 1: the phone uploads a snapshot; the website reads it).
//
//   GET  /api/health      -> { ok: true }                          (public)
//   PUT  /api/snapshot    -> phone uploads its full data           (Bearer SYNC_TOKEN)
//   GET  /api/snapshot    -> read it back from a script            (Bearer SYNC_TOKEN)
//   GET  /                -> the read-only calendar page           (Cloudflare Access login)
//   GET  /data/snapshot   -> the data that page shows              (Cloudflare Access login)
//   GET  /data/edits      -> edits waiting for the phone           (Cloudflare Access login)
//   POST /data/edit       -> queue one edit from the page          (Cloudflare Access login)
//   POST /data/edit/cancel-> take a queued edit back               (Cloudflare Access login)
//   GET  /api/edits?after -> the phone fetches queued edits        (Bearer SYNC_TOKEN)
// The phone applies queued edits, then uploads a snapshot with the header X-Applied-Upto: N,
// which stores the snapshot and clears edits up to N in one step.
//
// The page and its data are ALSO checked here (the Access login token is verified),
// so they stay private even if the Access setup is ever changed by mistake.

const MAX_BYTES = 1_500_000;                       // D1 rows max out at 2 MB
const TABLES = ["terms", "courses", "meetings", "occurrences", "offPeriods"];   // required lists
const OPTIONAL = ["missLimits"];                   // added in backup format 2

const json = (data, status = 200) =>
  new Response(JSON.stringify(data), {
    status,
    headers: { "content-type": "application/json", "cache-control": "no-store" },
  });

// Compare two strings without leaking, through timing, how many characters matched.
function safeEqual(a, b) {
  const x = new TextEncoder().encode(a);
  const y = new TextEncoder().encode(b);
  if (x.length !== y.length) return false;
  let diff = 0;
  for (let i = 0; i < x.length; i++) diff |= x[i] ^ y[i];
  return diff === 0;
}

// ---------- Cloudflare Access login check ----------

const b64 = (s) => { s = s.replace(/-/g, "+").replace(/_/g, "/"); while (s.length % 4) s += "="; return s; };
const bytesOf = (s) => Uint8Array.from(atob(b64(s)), (c) => c.charCodeAt(0));
const textOf = (s) => new TextDecoder().decode(bytesOf(s));

let certCache = { at: 0, keys: [] };
async function signingKeys(env, force) {
  if (!force && certCache.keys.length && Date.now() - certCache.at < 3_600_000) return certCache.keys;
  const r = await fetch(`https://${env.TEAM_DOMAIN}/cdn-cgi/access/certs`);
  if (!r.ok) throw new Error("could not load signing keys");
  certCache = { at: Date.now(), keys: (await r.json()).keys || [] };
  return certCache.keys;
}

/** Returns null when the visitor passed Cloudflare Access, otherwise a { status, msg } to send back. */
async function accessDenied(request, env) {
  if (!env.TEAM_DOMAIN || !env.POLICY_AUD) return { status: 503, msg: "Sign-in is not configured yet." };
  const jwt = request.headers.get("cf-access-jwt-assertion");
  if (!jwt) return { status: 403, msg: "Sign-in required." };
  try {
    const [h, p, s] = jwt.split(".");
    if (!h || !p || !s) throw new Error("bad token");
    const header = JSON.parse(textOf(h));
    const payload = JSON.parse(textOf(p));
    if (header.alg !== "RS256") throw new Error("bad alg");
    const jwk =
      (await signingKeys(env, false)).find((k) => k.kid === header.kid) ||
      (await signingKeys(env, true)).find((k) => k.kid === header.kid);
    if (!jwk) throw new Error("unknown key");
    const key = await crypto.subtle.importKey("jwk", jwk, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["verify"]);
    const good = await crypto.subtle.verify("RSASSA-PKCS1-v1_5", key, bytesOf(s), new TextEncoder().encode(`${h}.${p}`));
    const aud = Array.isArray(payload.aud) ? payload.aud : [payload.aud];
    if (!good) throw new Error("bad signature");
    if (!(payload.exp * 1000 > Date.now())) throw new Error("expired");
    if (payload.iss !== `https://${env.TEAM_DOMAIN}`) throw new Error("wrong team");
    if (!aud.includes(env.POLICY_AUD)) throw new Error("wrong app");
    return null;
  } catch {
    return { status: 403, msg: "Not allowed." };
  }
}

const plain = (d) => new Response(d.msg, { status: d.status, headers: { "content-type": "text/plain", "cache-control": "no-store" } });


// ---------- edits queued from the web page ----------

const EDIT_MAX = 400;                               // queued edits waiting for the phone
const STATUSES = ["UPCOMING", "UNCONFIRMED", "ATTENDED", "MISSED", "REVIEW", "CANCELLED"];
const KINDS = ["CLASS", "MIDTERM", "QUIZ", "EXTRA_LAB", "OTHER"];
const COMPONENTS = ["LECTURE", "LABORATORY", "TUTORIAL", "OTHER"];
const RE_DATE = /^\d{4}-\d{2}-\d{2}$/;
const RE_TIME = /^([01]\d|2[0-3]):[0-5]\d$/;
const isInt = (v) => Number.isSafeInteger(v);
const isStr = (v, max) => typeof v === "string" && v.length <= max;

let editsReady = false;
async function ensureEdits(env) {
  if (editsReady) return;
  await env.DB.prepare("CREATE TABLE IF NOT EXISTS edits (seq INTEGER PRIMARY KEY AUTOINCREMENT, op TEXT NOT NULL, at TEXT NOT NULL)").run();
  editsReady = true;
}

// Each edit type: required fields, optional fields, and (for "set"-style edits) whether at least one optional field is needed.
const ref = (v) => isInt(v) && v !== 0;                       // a real id, or a temporary (negative) id of something queued earlier
const tmpId = (v) => isInt(v) && v < 0;
const name = (n) => (v) => isStr(v, n) && v.trim() !== "";
const text = (n) => (v) => isStr(v, n);
const date = (v) => typeof v === "string" && RE_DATE.test(v) && !Number.isNaN(Date.parse(v));
const time = (v) => typeof v === "string" && RE_TIME.test(v);
const oneOf = (list) => (v) => list.includes(v);
const bool = (v) => typeof v === "boolean";
const color = (v) => isInt(v) && v >= -2147483648 && v <= 2147483647;
const limitList = (v) => Array.isArray(v) && v.length <= 8 && v.every((l) => l && typeof l === "object"
  && typeof l.components === "string" && l.components.split(",").length >= 1 && l.components.split(",").every((c) => COMPONENTS.includes(c))
  && isInt(l.max) && l.max >= 0 && l.max <= 99);

const SPEC = {
  "occ.set":   { req: { id: ref }, opt: { status: oneOf(STATUSES), caughtUp: bool, ignored: bool, priority: (v) => isInt(v) && v >= 0 && v <= 3, note: text(2000) }, some: true },
  "occ.edit":  { req: { id: ref }, opt: { title: name(200), date, start: time, end: time, room: text(100) }, some: true },
  "occ.add":   { req: { tmp: tmpId, courseId: ref, kind: oneOf(KINDS), component: oneOf(COMPONENTS), title: name(200), date, start: time, end: time, room: text(100) } },
  "occ.del":   { req: { id: ref } },
  "course.add":  { req: { tmp: tmpId, termId: ref, code: name(30), title: text(200), color } },
  "course.edit": { req: { id: ref }, opt: { code: name(30), title: text(200), color }, some: true },
  "course.del":  { req: { id: ref } },
  "limits.set":  { req: { courseId: ref, limits: limitList } },
  "term.add":  { req: { tmp: tmpId, name: name(60), start: date, end: date } },
  "term.edit": { req: { id: ref }, opt: { name: name(60), start: date, end: date }, some: true },
  "term.del":  { req: { id: ref } },
  "off.add":   { req: { tmp: tmpId, label: text(100), start: date, end: date } },
  "off.del":   { req: { id: ref } },
  "meeting.add":   { req: { tmp: tmpId, courseId: ref, component: oneOf(COMPONENTS), section: text(20), dow: (v) => isInt(v) && v >= 1 && v <= 7,
                            start: time, end: time, room: text(100), from: date, to: date } },
  "meeting.times": { req: { id: ref, from: date, start: time, end: time, room: text(100) } },
  "meeting.del":   { req: { id: ref } },
};

/** Keeps only known, well-formed fields. Returns the cleaned edit, or null if it is not acceptable. */
function cleanOp(op) {
  if (!op || typeof op !== "object" || typeof op.t !== "string" || !Object.hasOwn(SPEC, op.t)) return null;
  const spec = SPEC[op.t];
  const out = { t: op.t };
  for (const [k, ok] of Object.entries(spec.req)) { if (op[k] === undefined || !ok(op[k])) return null; out[k] = op[k]; }
  let extra = 0;
  for (const [k, ok] of Object.entries(spec.opt || {})) {
    if (op[k] === undefined) continue;
    if (!ok(op[k])) return null;
    out[k] = op[k]; extra++;
  }
  if (spec.some && extra === 0) return null;
  if (out.start && out.end) {
    if (op.t.startsWith("term.") || op.t.startsWith("off.")) { if (out.end < out.start) return null; }
    else if (out.end <= out.start) return null;
  }
  if (op.t === "meeting.add" && out.to < out.from) return null;
  if (op.t === "term.edit" && out.start && out.end && out.end < out.start) return null;
  if (op.t === "limits.set") out.limits = op.limits.map((l) => ({ components: l.components, max: l.max }));
  return out;
}

// A page on another site must not be able to queue edits using your login cookie.
function sameSiteRequest(request) {
  if (request.headers.get("x-requested-with") !== "attendance-web") return false;
  const origin = request.headers.get("origin");
  return !origin || origin === new URL(request.url).origin;
}

// ---------- routes ----------

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const path = url.pathname;

    // the calendar page (login required)
    if (request.method === "GET" && (path === "/" || path === "/index.html")) {
      const denied = await accessDenied(request, env);
      if (denied) return plain(denied);
      const page = await env.ASSETS.fetch(new Request(new URL("/", request.url)));
      const res = new Response(page.body, page);
      res.headers.set("cache-control", "no-store");
      res.headers.set("x-content-type-options", "nosniff");
      res.headers.set("referrer-policy", "no-referrer");
      res.headers.set("content-security-policy",
        "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; img-src data:; base-uri 'none'; form-action 'none'");
      return res;
    }

    // the page's data (login required)
    if (request.method === "GET" && path === "/data/snapshot") {
      const denied = await accessDenied(request, env);
      if (denied) return plain(denied);
      const row = await env.DB.prepare("SELECT json, updated_at FROM snapshot WHERE id = 1").first();
      if (!row) return json({ error: "no data synced yet" }, 404);
      return json({ updatedAt: row.updated_at, data: JSON.parse(row.json) });
    }


    // edits waiting for the phone (login required)
    if (path === "/data/edits" && request.method === "GET") {
      const denied = await accessDenied(request, env);
      if (denied) return plain(denied);
      await ensureEdits(env);
      const { results } = await env.DB.prepare("SELECT seq, op FROM edits ORDER BY seq").all();
      return json({ edits: results.map((r) => ({ seq: r.seq, op: JSON.parse(r.op) })) });
    }

    if (path === "/data/edit" && request.method === "POST") {
      const denied = await accessDenied(request, env);
      if (denied) return plain(denied);
      if (!sameSiteRequest(request)) return json({ error: "not allowed" }, 403);
      const text = await request.text();
      if (text.length > 10_000) return json({ error: "edit too large" }, 413);
      let body; try { body = JSON.parse(text); } catch { return json({ error: "invalid JSON" }, 400); }
      const op = cleanOp(body && body.op);
      if (!op) return json({ error: "that edit is not valid" }, 400);
      await ensureEdits(env);
      const n = await env.DB.prepare("SELECT COUNT(*) AS n FROM edits").first();
      if (n.n >= EDIT_MAX) return json({ error: "too many edits are waiting for the phone; open the app to sync" }, 429);
      const r = await env.DB.prepare("INSERT INTO edits (op, at) VALUES (?1, ?2)").bind(JSON.stringify(op), new Date().toISOString()).run();
      return json({ ok: true, seq: r.meta.last_row_id });
    }

    if (path === "/data/edit/cancel" && request.method === "POST") {
      const denied = await accessDenied(request, env);
      if (denied) return plain(denied);
      if (!sameSiteRequest(request)) return json({ error: "not allowed" }, 403);
      let body; try { body = JSON.parse(await request.text()); } catch { return json({ error: "invalid JSON" }, 400); }
      if (!body || !isInt(body.seq)) return json({ error: "bad request" }, 400);
      await ensureEdits(env);
      await env.DB.prepare("DELETE FROM edits WHERE seq = ?1").bind(body.seq).run();
      return json({ ok: true });
    }

    if (path === "/api/health") return json({ ok: true });
    if (!path.startsWith("/api/")) return json({ error: "not found" }, 404);

    // everything below is for the phone / scripts: secret token required
    if (!env.SYNC_TOKEN) return json({ error: "server has no SYNC_TOKEN set" }, 500);
    const auth = request.headers.get("authorization") || "";
    if (!safeEqual(auth, `Bearer ${env.SYNC_TOKEN}`)) return json({ error: "unauthorized" }, 401);

    if (path === "/api/snapshot" && request.method === "PUT") {
      const text = await request.text();
      if (text.length > MAX_BYTES) return json({ error: "snapshot too large" }, 413);

      let data;
      try { data = JSON.parse(text); } catch { return json({ error: "invalid JSON" }, 400); }
      for (const t of TABLES) {
        if (!Array.isArray(data[t])) return json({ error: `missing list: ${t}` }, 400);
      }

      const updatedAt = new Date().toISOString();
      const save = env.DB.prepare(
        `INSERT INTO snapshot (id, json, updated_at) VALUES (1, ?1, ?2)
         ON CONFLICT(id) DO UPDATE SET json = excluded.json, updated_at = excluded.updated_at`
      ).bind(text, updatedAt);
      const upto = parseInt(request.headers.get("x-applied-upto") || "0", 10);
      if (Number.isSafeInteger(upto) && upto > 0) {
        await ensureEdits(env);
        // one step: store the snapshot AND clear the edits it already contains
        await env.DB.batch([save, env.DB.prepare("DELETE FROM edits WHERE seq <= ?1").bind(upto)]);
      } else {
        await save.run();
      }

      const counts = Object.fromEntries([...TABLES, ...OPTIONAL].filter((t) => Array.isArray(data[t])).map((t) => [t, data[t].length]));
      return json({ ok: true, updatedAt, counts });
    }


    if (path === "/api/edits" && request.method === "GET") {
      await ensureEdits(env);
      const after = Math.max(0, parseInt(url.searchParams.get("after") || "0", 10) || 0);
      const { results } = await env.DB.prepare("SELECT seq, op FROM edits WHERE seq > ?1 ORDER BY seq LIMIT 200").bind(after).all();
      return json({ edits: results.map((r) => ({ seq: r.seq, op: JSON.parse(r.op) })) });
    }

    if (path === "/api/snapshot" && request.method === "GET") {
      const row = await env.DB.prepare("SELECT json, updated_at FROM snapshot WHERE id = 1").first();
      if (!row) return json({ error: "no data synced yet" }, 404);
      return json({ updatedAt: row.updated_at, data: JSON.parse(row.json) });
    }

    return json({ error: "not found" }, 404);
  },
};