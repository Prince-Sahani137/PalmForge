/**
 * PalmForge WhatsApp relay — a tiny Cloudflare Worker.
 *
 * Meta's WhatsApp Cloud API delivers incoming messages to a public HTTPS webhook.
 * This worker accepts those webhooks and keeps the latest messages in Workers KV so the
 * PalmForge app can collect them by polling /inbox. Replies are sent by the app directly
 * through the Graph API; this relay never stores the WhatsApp access token.
 *
 * Required secrets (wrangler secret put ...):
 *   RELAY_VERIFY_TOKEN   random string; also paste it into Meta's webhook "Verify token"
 *   RELAY_SECRET         random string; paste it into PalmForge as the relay secret
 *   WHATSAPP_APP_SECRET  Meta app secret; REQUIRED to verify X-Hub-Signature-256
 * KV binding: INBOX (create a KV namespace and bind it as INBOX)
 *
 * Routes:
 *   GET  /webhook  — Meta verification handshake
 *   POST /webhook  — Meta message notifications (raw-body HMAC required, fail closed)
 *   GET  /inbox?after=<seq>&wait=<seconds 0-25> — PalmForge polls with Authorization: Bearer RELAY_SECRET
 */
const MAX_QUEUE = 200;
export const MAX_BODY_BYTES = 1024 * 1024;
const MAX_ENTRIES = 50;
const MAX_CHANGES = 100;
const MAX_MESSAGES = 100;
const MAX_TEXT = 4096;
const MAX_ID = 256;
const SEEN_TTL_MS = 10 * 60 * 1000;
const MAX_SEEN = 500;
const RATE_LIMIT = 120;
const RATE_WINDOW_MS = 60 * 1000;

const rateBuckets = new Map();

/** Simple per-isolate sliding-window limiter. Exported for deterministic tests. */
export function allowRequest(key, limit = RATE_LIMIT, windowMs = RATE_WINDOW_MS, now = Date.now()) {
  let raw = rateBuckets.get(key);
  if (!raw || !Array.isArray(raw) || now < 0 || raw.some((t) => t > now)) raw = [];
  const fresh = raw.filter((t) => now - t < windowMs);
  if (fresh.length >= limit) {
    rateBuckets.set(key, fresh);
    return false;
  }
  fresh.push(now);
  rateBuckets.set(key, fresh);
  return true;
}

export function resetRateLimits() {
  rateBuckets.clear();
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === "/webhook") {
      if (request.method === "GET") return verifyWebhook(url, env);
      if (request.method === "POST") return receiveWebhook(request, env);
      return new Response("Method not allowed", { status: 405, headers: { allow: "GET, POST" } });
    }
    if (url.pathname === "/inbox") {
      if (request.method !== "GET") return new Response("Method not allowed", { status: 405, headers: { allow: "GET" } });
      return readInbox(request, url, env);
    }
    return new Response("Not found", { status: 404 });
  },
};

function verifyWebhook(url, env) {
  const mode = url.searchParams.get("hub.mode");
  const token = url.searchParams.get("hub.verify_token") || "";
  const challenge = url.searchParams.get("hub.challenge") || "";
  if (mode === "subscribe" && env.RELAY_VERIFY_TOKEN && constantTimeString(token, env.RELAY_VERIFY_TOKEN)) {
    return new Response(challenge, { status: 200, headers: { "content-type": "text/plain" } });
  }
  return new Response("Forbidden", { status: 403 });
}

async function receiveWebhook(request, env) {
  if (!env.WHATSAPP_APP_SECRET) return new Response("Webhook signing secret is not configured", { status: 503 });
  const ip = request.headers.get("cf-connecting-ip") || "unknown";
  if (!allowRequest("webhook:" + ip)) return new Response("Too many requests", { status: 429 });

  const contentType = (request.headers.get("content-type") || "").split(";")[0].trim().toLowerCase();
  if (contentType !== "application/json") return new Response("Content-Type must be application/json", { status: 415 });
  const declared = Number(request.headers.get("content-length") || "0");
  if (Number.isFinite(declared) && declared > MAX_BODY_BYTES) return new Response("Payload too large", { status: 413 });

  const buffer = await request.arrayBuffer();
  if (buffer.byteLength > MAX_BODY_BYTES) return new Response("Payload too large", { status: 413 });
  const raw = new Uint8Array(buffer);
  const signature = request.headers.get("x-hub-signature-256");
  if (!signature || !(await validSignature(raw, signature, env.WHATSAPP_APP_SECRET))) {
    return new Response("Bad signature", { status: 401 });
  }

  let text;
  try {
    text = new TextDecoder("utf-8", { fatal: true }).decode(raw);
  } catch {
    return new Response("Bad encoding", { status: 400 });
  }
  let payload;
  try { payload = JSON.parse(text); } catch { return new Response("Bad JSON", { status: 400 }); }
  const problem = validatePayload(payload);
  if (problem) return new Response(problem, { status: 400 });
  const incoming = extractMessages(payload);
  if (incoming.length > 0) await append(env, incoming);
  return new Response("ok", { status: 200 });
}

async function readInbox(request, url, env) {
  // Secrets must never travel in query strings; reject legacy links that still do.
  if (url.searchParams.has("secret")) return new Response("Use the Authorization header", { status: 400 });
  const auth = request.headers.get("authorization") || "";
  const token = auth.startsWith("Bearer ") ? auth.slice(7) : "";
  if (!env.RELAY_SECRET || !constantTimeString(token, env.RELAY_SECRET)) {
    return new Response("Forbidden", { status: 403 });
  }
  const ip = request.headers.get("cf-connecting-ip") || "inbox";
  if (!allowRequest("inbox:" + ip)) return new Response("Too many requests", { status: 429 });
  const afterRaw = Number(url.searchParams.get("after") || "0");
  const waitRaw = Number(url.searchParams.get("wait") || "0");
  const after = Number.isFinite(afterRaw) && afterRaw >= 0 ? Math.floor(afterRaw) : 0;
  const waitMs = Math.min(25, Math.max(0, Number.isFinite(waitRaw) ? waitRaw : 0)) * 1000;
  const deadline = Date.now() + waitMs;
  while (true) {
    const box = await readBox(env);
    const fresh = box.messages.filter((m) => m.seq > after);
    if (fresh.length > 0 || Date.now() >= deadline) {
      return json({ messages: fresh, cursor: box.seq });
    }
    await new Promise((r) => setTimeout(r, 1000));
  }
}

async function readBox(env) {
  const raw = await env.INBOX.get("inbox");
  if (!raw) return { seq: 0, messages: [] };
  try {
    const box = JSON.parse(raw);
    if (!box || !Array.isArray(box.messages)) return { seq: 0, messages: [] };
    return { seq: Number.isFinite(box.seq) ? box.seq : 0, messages: box.messages };
  } catch { return { seq: 0, messages: [] }; }
}

async function append(env, incoming) {
  const now = Date.now();
  let seen = {};
  try {
    const parsed = JSON.parse((await env.INBOX.get("seen")) || "{}");
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) seen = parsed;
  } catch { seen = {}; }
  for (const [id, at] of Object.entries(seen)) {
    if (!Number.isFinite(at) || now - at > SEEN_TTL_MS) delete seen[id];
  }
  const fresh = incoming.filter((m) => {
    if (!m.id || Object.prototype.hasOwnProperty.call(seen, m.id)) return false;
    seen[m.id] = now;
    return true;
  });
  if (fresh.length === 0) return;
  const entries = Object.entries(seen);
  if (entries.length > MAX_SEEN) {
    entries.sort((a, b) => a[1] - b[1]);
    for (const [id] of entries.slice(0, entries.length - MAX_SEEN)) delete seen[id];
  }
  const box = await readBox(env);
  for (const m of fresh) {
    box.seq += 1;
    box.messages.push({ seq: box.seq, ...m });
  }
  if (box.messages.length > MAX_QUEUE) box.messages = box.messages.slice(-MAX_QUEUE);
  await env.INBOX.put("inbox", JSON.stringify(box));
  await env.INBOX.put("seen", JSON.stringify(seen));
}

function validatePayload(payload) {
  if (!payload || typeof payload !== "object" || Array.isArray(payload)) return "Invalid payload";
  if (payload.entry !== undefined && !Array.isArray(payload.entry)) return "Invalid entries";
  const entries = payload.entry || [];
  if (entries.length > MAX_ENTRIES) return "Too many entries";
  for (const entry of entries) {
    if (!entry || typeof entry !== "object" || Array.isArray(entry)) return "Invalid entry";
    if (entry.changes !== undefined && !Array.isArray(entry.changes)) return "Invalid changes";
    const changes = entry.changes || [];
    if (changes.length > MAX_CHANGES) return "Too many changes";
    for (const change of changes) {
      if (!change || typeof change !== "object" || Array.isArray(change)) return "Invalid change";
      const value = change.value;
      if (!value || typeof value !== "object" || Array.isArray(value)) return "Invalid value";
      if (value.messages !== undefined && !Array.isArray(value.messages)) return "Invalid messages";
      const messages = value.messages || [];
      if (messages.length > MAX_MESSAGES) return "Too many messages";
      if (value.contacts !== undefined && !Array.isArray(value.contacts)) return "Invalid contacts";
      for (const m of messages) {
        if (!m || typeof m !== "object" || Array.isArray(m)) return "Invalid message";
        if (typeof m.from !== "string" || !/^[0-9]{5,20}$/.test(m.from)) return "Invalid sender";
        if (typeof m.id !== "string" || m.id.length < 1 || m.id.length > MAX_ID) return "Invalid message id";
        if (typeof m.type !== "string" || m.type.length > 32) return "Invalid message type";
        let body = "";
        if (m.type === "text") body = (m.text && m.text.body) || "";
        else if (m.type === "button") body = (m.button && m.button.text) || "";
        else if (m.type === "interactive") body = (m.interactive && m.interactive.button_reply && m.interactive.button_reply.title) || "";
        if (typeof body !== "string" || body.length > MAX_TEXT) return "Invalid or oversized message text";
      }
    }
  }
  return "";
}

function extractMessages(payload) {
  const out = [];
  for (const entry of payload.entry || []) {
    for (const change of entry.changes || []) {
      const value = change.value || {};
      const names = {};
      for (const c of value.contacts || []) {
        if (c && typeof c === "object" && typeof c.wa_id === "string") {
          names[c.wa_id] = c.profile && typeof c.profile.name === "string" ? c.profile.name.slice(0, 120) : "";
        }
      }
      for (const m of value.messages || []) {
        let text = "";
        if (m.type === "text") text = (m.text && m.text.body) || "";
        else if (m.type === "button") text = (m.button && m.button.text) || "";
        else if (m.type === "interactive") text = (m.interactive && m.interactive.button_reply && m.interactive.button_reply.title) || "";
        out.push({ id: m.id, from: m.from, name: names[m.from] || "", text, timestamp: typeof m.timestamp === "string" ? m.timestamp.slice(0, 32) : "" });
      }
    }
  }
  return out.filter((m) => m.from);
}

async function hmacHex(secret, bytes) {
  const enc = new TextEncoder();
  const key = await crypto.subtle.importKey("raw", enc.encode(secret), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  const sig = await crypto.subtle.sign("HMAC", key, bytes);
  return [...new Uint8Array(sig)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

export async function validSignature(bytes, header, appSecret) {
  if (!appSecret || typeof header !== "string" || !header.startsWith("sha256=")) return false;
  const expected = header.slice("sha256=".length);
  if (!/^[0-9a-f]{64}$/.test(expected)) return false;
  const actual = await hmacHex(appSecret, bytes);
  return constantTimeString(actual, expected);
}

function constantTimeString(a, b) {
  if (typeof a !== "string" || typeof b !== "string") return false;
  const ae = new TextEncoder().encode(a);
  const be = new TextEncoder().encode(b);
  if (ae.length !== be.length || ae.length === 0) return false;
  let diff = 0;
  for (let i = 0; i < ae.length; i++) diff |= ae[i] ^ be[i];
  return diff === 0;
}

function json(obj) {
  return new Response(JSON.stringify(obj), { headers: { "content-type": "application/json", "cache-control": "no-store" } });
}
