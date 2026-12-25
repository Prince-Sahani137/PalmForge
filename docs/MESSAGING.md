# Messaging gateway (Telegram and WhatsApp)

Chat with PalmForge from a messaging app through the same model, memory retrieval, MCP tools
and permission engine as the in-app Chat. Messages are stored in their own conversations, which
appear in the chat sidebar and can be moved into a project from the Messaging screen.

## Security model

- **Deny by default.** Only paired peers are answered. Unpaired chats get at most one reply per
  five minutes pointing to `/pair`; everything else is ignored and recorded as `messaging.blocked`.
- **Pairing.** Create a one-use 8-character code in PalmForge (valid 10 minutes) and send
  `/pair CODE` from the chat. Codes are stored in SQLite and marked used on the first match.
- **Revocation.** "Revoke" removes the peer and its conversation link immediately; "Revoke all"
  also clears pairing codes.
- **Credentials.** Bot tokens, access tokens and the relay secret are encrypted in the Android
  Keystore vault. They are never written to the audit table, notices or `opencode.json`.
- **Tools.** MCP tools called from a gateway use `app = telegram|whatsapp` in the permission
  matrix and the shared approval prompt. If the phone is locked or PalmForge is in the background,
  the request waits until you answer it in PalmForge (or until you press Emergency stop).
- **Audit.** Pairing, blocked senders, inbound messages, failed deliveries and MCP calls are
  appended to the audit table.

The gateway runs inside the PalmForge app process. Android may stop it when the app is closed;
there is no foreground service yet.

## Telegram

1. Create a bot with @BotFather and copy its token.
2. Messaging → Telegram → paste the token → Save token → Start.
3. PalmForge validates the token with `getMe`, shows the bot username and long-polls
   `getUpdates` (timeout 20 s). The offset is stored in app preferences.
4. New pairing code → send `/pair CODE` to the bot in Telegram.
5. Message the bot. PalmForge publishes the slash-command menu with Telegram's `setMyCommands`.
   Commands: `/help`, `/new`, `/rename`, `/status`, `/model [number|name]`,
   `/freemodel [number|name]`, `/provider [number|id]`, `/connect [provider key]`,
   `/disconnect <provider>`, `/opencode`, `/startopencode`, `/stopopencode`,
   `/remember <note>`, `/memory [search]`, `/forget <number>`, `/phone`, `/pair CODE`.

Gateway conversations are named "(topic) - telegram" or "(topic) - whatsapp" in the app's chat
list (the first message is the topic; `/rename Trip planning` changes it).

### Choosing a model or connecting a provider from chat

- `/provider` lists connected providers; `/provider <number|id>` switches provider and selects its
  first listed model (e.g. `/provider 2` or `/provider groq`).
- `/model` lists the current provider's models (first 40, numbered). `/model <number>` picks one;
  `/model <part of the name>` matches the full list and asks for more of the name if several match.
  If the provider has no saved model list, `/model <model-id>` sets the ID as typed.
- `/connect` explains both ways to add a key. `/connect <provider>` shows the provider's key page.
  `/connect <provider> <key>` checks the key against the provider, saves it in the vault and
  fetches the model list. The key is never audited, logged or echoed, but the message itself stays
  in the Telegram/WhatsApp chat history, so the reply reminds you to delete it. Adding keys in
  PalmForge → Settings is safer. Custom endpoints still need PalmForge → Settings because they
  need a base URL.
- `/disconnect <provider>` removes a saved key (same as Remove in Settings).
- `/freemodel` lists only free models for the current provider (OpenRouter `:free` models and
  Z.ai Flash models — the same rule as the app's "Free only" filter). `/freemodel <number|name>`
  picks one.
- `/opencode` lists the chat models reported by the running OpenCode server (when OpenCode is in
  Agent mode it uses the selected provider/model, mapped to OpenCode's provider id).
- `/startopencode` starts the OpenCode server in Termux with the selected provider's key
  (requires Termux + RUN_COMMAND and a saved key). `/stopopencode` stops it.

Limitations: only private-chat text (and captions) is handled; photos, voice and documents get
"Only text messages are supported." Replies are split at 4000 characters.

## WhatsApp Cloud API

Sending uses `POST https://graph.facebook.com/v24.0/{phone-number-id}/messages` with the access
token. Receiving needs a public HTTPS webhook, which a phone cannot provide, so PalmForge polls
a small relay.

1. Create a Meta app with WhatsApp, note the **phone number id** and create a **permanent
   access token**.
2. Deploy `relay/whatsapp-relay.js` as a Cloudflare Worker:
   ```
   cd relay
   npx wrangler kv namespace create INBOX     # put the id in wrangler.toml
   npx wrangler deploy
   npx wrangler secret put RELAY_VERIFY_TOKEN # also paste into Meta's webhook Verify token
   npx wrangler secret put RELAY_SECRET       # paste into PalmForge as the relay secret
   npx wrangler secret put WHATSAPP_APP_SECRET # optional: verifies X-Hub-Signature-256
   ```
3. In Meta's app dashboard, set the webhook URL to `https://<worker>/webhook`, subscribe to the
   `messages` field, and add your own number as a test recipient while the app is in test mode.
4. Messaging → WhatsApp: enter phone number id, access token, relay URL (`https://<worker>`) and
   relay secret → Save → Start.
5. New pairing code → send `/pair CODE` to the business number on WhatsApp.

Relay protocol (single-user, last 200 messages in KV):
- `GET /webhook?hub.mode=subscribe&hub.verify_token=...&hub.challenge=...` → echoes the challenge.
- `POST /webhook` → verifies the signature when `WHATSAPP_APP_SECRET` is set, appends parsed
  messages to KV.
- `GET /inbox?secret=...&after=<seq>&wait=<seconds>` → returns `{ "messages": [...], "cursor": n }`.
  The app stores the last `seq` as its cursor in preferences. KV is eventually consistent; a
  duplicated delivery is ignored only if its `seq` is not newer than the cursor.

Without a relay URL the gateway runs in "sending only" mode: it can send replies but does not
receive messages.
