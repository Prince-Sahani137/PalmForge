import test from "node:test";
import assert from "node:assert/strict";
import worker, { validSignature, allowRequest, resetRateLimits, MAX_BODY_BYTES } from "./whatsapp-relay.js";

function env(extra = {}) {
  const kv = new Map();
  return {
    INBOX: {
      async get(key) { return kv.has(key) ? kv.get(key) : null; },
      async put(key, value) { kv.set(key, String(value)); },
    },
    RELAY_VERIFY_TOKEN: "verify-token",
    RELAY_SECRET: "relay-secret-xyz",
    WHATSAPP_APP_SECRET: "app-secret-123",
    ...extra,
  };
}

const payload = (id = "wamid.1", body = "hello") => JSON.stringify({
  object: "whatsapp_business_account",
  entry: [{ changes: [{ field: "messages", value: {
    messaging_product: "whatsapp",
    contacts: [{ wa_id: "15551234", profile: { name: "Prince" } }],
    messages: [{ from: "15551234", id, timestamp: "1", type: "text", text: { body } }],
  } }] }],
});

async function sign(raw, secret = "app-secret-123") {
  const bytes = new TextEncoder().encode(raw);
  const key = await crypto.subtle.importKey("raw", new TextEncoder().encode(secret), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  const sig = await crypto.subtle.sign("HMAC", key, bytes);
  return "sha256=" + [...new Uint8Array(sig)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

async function post(body, opts = {}) {
  const headers = { "content-type": "application/json", ...(opts.headers || {}) };
  if (opts.sign !== false && !headers["x-hub-signature-256"]) headers["x-hub-signature-256"] = await sign(body, opts.secret || "app-secret-123");
  return worker.fetch(new Request("https://relay.example/webhook", {
    method: "POST", headers, body: opts.bodyBytes || body,
  }), opts.env || env());
}

async function inbox(e, headers = { authorization: "Bearer relay-secret-xyz" }, query = "after=0&wait=0") {
  return worker.fetch(new Request("https://relay.example/inbox?" + query, { headers }), e);
}

test("valid raw-body signature is accepted and message is queued", async () => {
  resetRateLimits();
  const e = env();
  const r = await post(payload("wamid.valid"), { env: e });
  assert.equal(r.status, 200);
  const body = await (await inbox(e)).json();
  assert.equal(body.messages.length, 1);
  assert.equal(body.messages[0].text, "hello");
  assert.equal(body.messages[0].id, "wamid.valid");
});

test("missing signature, wrong signature, wrong secret and modified body are rejected", async () => {
  resetRateLimits();
  assert.equal((await post(payload(), { sign: false })).status, 401);
  assert.equal((await post(payload(), { headers: { "x-hub-signature-256": "sha256=" + "0".repeat(64) } })).status, 401);
  assert.equal((await post(payload(), { secret: "wrong-secret" })).status, 401);
  const original = payload("wamid.modified", "hello");
  const sig = await sign(original);
  const modified = payload("wamid.modified", "tampered");
  assert.equal((await post(modified, { sign: false, headers: { "x-hub-signature-256": sig } })).status, 401);
  assert.equal(await validSignature(new TextEncoder().encode(original), sig, "app-secret-123"), true);
  assert.equal(await validSignature(new TextEncoder().encode(modified), sig, "app-secret-123"), false);
});

test("missing WHATSAPP_APP_SECRET fails closed", async () => {
  resetRateLimits();
  const e = env({ WHATSAPP_APP_SECRET: undefined });
  assert.equal((await post(payload(), { env: e })).status, 503);
});

test("method, content-type, malformed JSON and oversized payload are rejected", async () => {
  resetRateLimits();
  const e = env();
  assert.equal((await worker.fetch(new Request("https://relay.example/webhook", { method: "DELETE" }), e)).status, 405);
  assert.equal((await post(payload(), { headers: { "content-type": "text/plain" } })).status, 415);
  assert.equal((await post("not json")).status, 400);
  const huge = JSON.stringify({ pad: "x".repeat(MAX_BODY_BYTES + 1) });
  assert.equal((await post(huge, { env: e })).status, 413);
  const bigText = payload("wamid.big", "x".repeat(5000));
  assert.equal((await post(bigText, { env: e })).status, 400);
});

test("malformed payload shapes are rejected", async () => {
  resetRateLimits();
  assert.equal((await post("[]")).status, 400);
  assert.equal((await post(JSON.stringify({ entry: "nope" }))).status, 400);
  assert.equal((await post(JSON.stringify({ entry: [{ changes: [{ value: { messages: [{ from: "abc", id: "1", type: "text", text: { body: "x" } }] } }] }] }))).status, 400);
  assert.equal((await post(JSON.stringify({ entry: [{ changes: [{ value: { messages: [{ from: "15551234", type: "text", text: { body: "x" } }] } }] }] }))).status, 400);
});

test("replayed valid webhook is deduplicated by message id", async () => {
  resetRateLimits();
  const e = env();
  const body = payload("wamid.replay");
  assert.equal((await post(body, { env: e })).status, 200);
  assert.equal((await post(body, { env: e })).status, 200);
  const got = await (await inbox(e)).json();
  assert.equal(got.messages.length, 1);
  assert.equal(got.cursor, 1);
});

test("inbox requires Authorization header and never accepts a query secret", async () => {
  resetRateLimits();
  const e = env();
  await post(payload("wamid.auth"), { env: e });
  assert.equal((await inbox(e, {})).status, 403);
  assert.equal((await inbox(e, { authorization: "Bearer wrong" })).status, 403);
  assert.equal((await inbox(e, {}, "secret=relay-secret-xyz")).status, 400);
  const ok = await inbox(e);
  assert.equal(ok.status, 200);
  assert.equal((await ok.json()).messages.length, 1);
});

test("rate limiter blocks bursts and recovers in the next window", () => {
  resetRateLimits();
  const t = 1000000;
  for (let i = 0; i < 3; i++) assert.equal(allowRequest("k", 3, 1000, t + i), true);
  assert.equal(allowRequest("k", 3, 1000, t + 4), false);
  assert.equal(allowRequest("k", 3, 1000, t + 1001), true);
});

test("webhook burst gets 429, verify handshake checks token", async () => {
  resetRateLimits();
  const e = env();
  const bad = await worker.fetch(new Request("https://relay.example/webhook?hub.mode=subscribe&hub.verify_token=wrong&hub.challenge=x"), e);
  assert.equal(bad.status, 403);
  const good = await worker.fetch(new Request("https://relay.example/webhook?hub.mode=subscribe&hub.verify_token=verify-token&hub.challenge=x"), e);
  assert.equal(good.status, 200);
  assert.equal(await good.text(), "x");
  let last = 0;
  for (let i = 0; i < 125; i++) last = (await post(payload("wamid.rl." + i), { env: e })).status;
  assert.equal(last, 429);
});
