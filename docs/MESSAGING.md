# Messaging gateway (Telegram and WhatsApp)

Chat with PalmForge from a messaging app through the same model, memory retrieval, MCP tools
and permission engine as the in-app Chat. Messages are stored in their own conversations, which
appear in the chat sidebar and can be moved into a project from the Messaging screen.

## Security model

- **Deny by default.** Only paired individual senders are answered. The sender ID is the
  identity; a group chat ID is never treated as an identity. Group chats and channels are
  rejected, and pairing only works in a private chat. Unpaired private chats get at most one
  reply per five minutes pointing to `/pair`; everything else is ignored and recorded as
  `messaging.blocked`.
- **Pairing.** Create a one-use 8-character code in PalmForge (valid 10 minutes) and send
  `/pair CODE` from a private chat with the bot. Codes are stored in SQLite, expire, and are
  marked used atomically on the first match. Pairing attempts are rate-limited per sender and
  globally with a cooldown; sender authorization is rechecked before every command and tool
  action.
- **Private-chat commands.** Sensitive commands (`/connect`, `/disconnect`, `/keys`, `/remember`,
  `/memory`, `/forget`, `/phone`, `/startopencode`, `/stopopencode`, `/rename`) are restricted
  to paired private chats.
- **WhatsApp webhook.** The relay fails closed unless `WHATSAPP_APP_SECRET` is configured. It
  verifies the HMAC-SHA256 `X-Hub-Signature-256` header over the exact raw body with a
  constant-time comparison, rejects missing/invalid signatures, wrong methods/content types,
  oversized or malformed payloads, deduplicates replayed message IDs, and applies rate limits.
  The app authenticates to `/inbox` with an `Authorization: Bearer` header; secrets are never
  put in query strings or logged.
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
   Commands: `/help`, `/new`, `/rename`, `/status`, `/models`, `/model [number|name]`,
   `/freemodel [number|name]`, `/provider [number|id]`, `/keys`, `/connect [provider key]`,
   `/disconnect <provider>`, `/opencode`, `/startopencode`, `/stopopencode`,
   `/remember <note>`, `/memory [search]`, `/forget <number>`, `/phone`, `/pair CODE`.
   Aliases: `/setkey` and `/addkey` → `/connect`; `/delkey` and `/removekey` → `/disconnect`.
   `getUpdates` subscribes to `message` and `callback_query` so inline buttons work.

Gateway conversations are named "(topic) - telegram" or "(topic) - whatsapp" in the app's chat
list (the first message is the topic; `/rename Trip planning` changes it).

### Inline model menus and key management

- `/models` (and `/model` with no argument on Telegram) opens a message with **Free** and **Paid**
  buttons. Menu pages edit the same message in place.
  - **Free** lists **OpenCode** plus only the connected providers that have confirmed free models
    (OpenRouter `:free`, Z.ai Flash — same rule as the app's Free only filter). OpenCode's list is
    filtered the same way. **Paid** lists every connected provider with all of its models, plus
    OpenCode when available.
  - Providers are paginated at 12 models per page. Tapping a model calls `choose(provider, model)`
    and confirms in the edited message. Selecting an OpenCode model stores it in
    `settings.opencodeModel`, selects Agent mode, and OpenCode uses that exact `providerID/model`
    ref from then on. Selecting a normal model clears that override.
  - The **OpenCode** entry is always visible in the tier menu. If the server is not running,
    tapping it shows a Telegram alert: "OpenCode is not running. Send /startopencode to start it."
    If it is running, it shows OpenCode's enabled chat models (paginated, Refresh/Back buttons).
  - Callback data is short (`mm:home`, `mm:tier:f|p`, `mm:p:<tier>:<provider>[:page]`,
    `mm:s:<tier>:<provider>:<index>`, `mm:o:<tier>[:page]`, `mm:so:<tier>:<index>`), and the
    model index is validated against the live list when tapped.
- `/keys` lists connected providers and shows **Remove** buttons with a two-step confirmation
  (`kk:rm:<id>` then `kk:rm!:<id>`). The message explains `/connect <provider> <api-key>` for
  adding or updating a key; keys are never displayed. `/connect` validates a new key, saves it to
  the vault, refreshes the model list and invalidates a running OpenCode server for that provider
  so the next Agent run restarts with the new key. `/disconnect` removes a key.
- `/opencode` returns the same OpenCode model menu on Telegram (all models) and the numbered text
  list on WhatsApp.
- WhatsApp has no inline buttons, so it keeps the numbered text commands (`/model`,
  `/freemodel`, `/keys`, `/connect`).

### Choosing a model or connecting a provider from chat

- `/provider` lists connected providers; `/provider <number|id>` switches provider and selects its
  first listed model (e.g. `/provider 2` or `/provider groq`).
- `/model` on WhatsApp lists the current provider's models (first 40, numbered). `/model <number>`
  picks one; `/model <part of the name>` matches the full list and asks for more of the name if
  several match. If the provider has no saved model list, `/model <model-id>` sets the ID as typed.
  On Telegram, `/model` with no argument opens the Free/Paid menu instead.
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
- `/startopencode` starts the OpenCode server in Termux (requires Termux + RUN_COMMAND and a saved
  key). The server receives every saved provider key, plus MCP credentials, through stdin so an
  OpenCode model from any connected provider can be used. `/stopopencode` stops it.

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
   npx wrangler secret put WHATSAPP_APP_SECRET # required: verifies X-Hub-Signature-256 (relay fails closed without it)
   ```
3. In Meta's app dashboard, set the webhook URL to `https://<worker>/webhook`, subscribe to the
   `messages` field, and add your own number as a test recipient while the app is in test mode.
4. Messaging → WhatsApp: enter phone number id, access token, relay URL (`https://<worker>`) and
   relay secret → Save → Start.
5. New pairing code → send `/pair CODE` to the business number on WhatsApp.

Relay protocol (single-user, last 200 messages in KV):
- `GET /webhook?hub.mode=subscribe&hub.verify_token=...&hub.challenge=...` → echoes the challenge.
- `POST /webhook` → requires a valid raw-body HMAC signature using `WHATSAPP_APP_SECRET`,
  validates the payload and size limits, deduplicates message IDs, then appends to KV.
- `GET /inbox?after=<seq>&wait=<seconds>` with `Authorization: Bearer <RELAY_SECRET>` → returns
  `{ "messages": [...], "cursor": n }`. Query-string secrets are rejected. The app stores the
  last `seq` as its cursor in preferences. KV is eventually consistent; the worker also keeps a
  bounded recent-message-ID set for webhook replay deduplication.

Without a relay URL the gateway runs in "sending only" mode: it can send replies but does not
receive messages.
