/**
 * PalmForge WhatsApp relay — a tiny Cloudflare Worker.
 *
 * Meta's WhatsApp Cloud API delivers incoming messages to a public HTTPS webhook.
 * This worker accepts those webhooks and keeps the latest messages in Workers KV so the
 * PalmForge app can collect them by polling /inbox. Replies are sent by the app directly
 * through the Graph API; this relay never stores the WhatsApp access token.
 *
 * Variables / secrets (wrangler secret put ...):
 *   RELAY_VERIFY_TOKEN  random string; also paste it into Meta's webhook "Verify token"
 *   RELAY_SECRET        random string; paste it into PalmForge as the relay secret
 *   WHATSAPP_APP_SECRET Meta app secret (optional but recommended: verifies X-Hub-Signature-256)
 * KV binding: INBOX (create a KV namespace and bind it as INBOX)
 *
 * Routes:
 *   GET  /webhook  — Meta verification handshake
 *   POST /webhook  — Meta message notifications (signature checked when the secret is set)
 *   GET  /inbox?secret=...&after=<seq>&wait=<seconds 0-25> — PalmForge polls this
 */
const MAX_QUEUE = 200;

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === "/webhook" && request.method === "GET") {
      const mode = url.searchParams.get("hub.mode");
      const token = url.searchParams.get("hub.verify_token");
      const challenge = url.searchParams.get("hub.challenge");
      if (mode === "subscribe" && env.RELAY_VERIFY_TOKEN && token === env.RELAY_VERIFY_TOKEN) {
        return new Response(challenge || "", { status: 200 });
      }
      return new Response("Forbidden", { status: 403 });
    }

    if (url.pathname === "/webhook" && request.method === "POST") {
      const raw = await request.text();
      if (env.WHATSAPP_APP_SECRET) {
        const ok = await validSignature(raw, request.headers.get("x-hub-signature-256"), env.WHATSAPP_APP_SECRET);
        if (!ok) return new Response("Bad signature", { status: 401 });
      }
      let payload = null;
      try { payload = JSON.parse(raw); } catch { return new Response("Bad JSON", { status: 400 }); }
      const incoming = extractMessages(payload);
      if (incoming.length > 0) await append(env, incoming);
      return new Response("ok", { status: 200 });
    }

    if (url.pathname === "/inbox" && request.method === "GET") {
      const secret = url.searchParams.get("secret") || "";
      if (!env.RELAY_SECRET || secret !== env.RELAY_SECRET) return new Response("Forbidden", { status: 403 });
      const after = Number(url.searchParams.get("after") || "0");
      const waitMs = Math.min(25, Math.max(0, Number(url.searchParams.get("wait") || "0"))) * 1000;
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

    return new Response("PalmForge WhatsApp relay", { status: 200 });
  },
};

async function readBox(env) {
  const raw = await env.INBOX.get("inbox");
  if (!raw) return { seq: 0, messages: [] };
  try { return JSON.parse(raw); } catch { return { seq: 0, messages: [] }; }
}

async function append(env, incoming) {
  const box = await readBox(env);
  for (const m of incoming) {
    box.seq += 1;
    box.messages.push({ seq: box.seq, ...m });
  }
  if (box.messages.length > MAX_QUEUE) box.messages = box.messages.slice(-MAX_QUEUE);
  await env.INBOX.put("inbox", JSON.stringify(box));
}

function extractMessages(payload) {
  const out = [];
  for (const entry of payload.entry || []) {
    for (const change of entry.changes || []) {
      const value = change.value || {};
      const names = {};
      for (const c of value.contacts || []) names[c.wa_id] = (c.profile && c.profile.name) || "";
      for (const m of value.messages || []) {
        let text = "";
        if (m.type === "text") text = (m.text && m.text.body) || "";
        else if (m.type === "button") text = (m.button && m.button.text) || "";
        else if (m.type === "interactive") text = (m.interactive && m.interactive.button_reply && m.interactive.button_reply.title) || "";
        out.push({ id: m.id || "", from: m.from || "", name: names[m.from] || "", text, timestamp: m.timestamp || "" });
      }
    }
  }
  return out.filter((m) => m.from);
}

async function validSignature(raw, header, appSecret) {
  if (!header || !header.startsWith("sha256=")) return false;
  const enc = new TextEncoder();
  const key = await crypto.subtle.importKey("raw", enc.encode(appSecret), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  const sig = await crypto.subtle.sign("HMAC", key, enc.encode(raw));
  const hex = [...new Uint8Array(sig)].map((b) => b.toString(16).padStart(2, "0")).join("");
  const expected = header.slice("sha256=".length);
  // Constant-time comparison.
  if (hex.length !== expected.length) return false;
  let diff = 0;
  for (let i = 0; i < hex.length; i++) diff |= hex.charCodeAt(i) ^ expected.charCodeAt(i);
  return diff === 0;
}

function json(obj) {
  return new Response(JSON.stringify(obj), { headers: { "content-type": "application/json" } });
}
