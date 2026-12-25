# Status (phase 0 and first slice)

## Modules
UI (MainActivity) -> ChatModel -> Provider (HTTPS, SSE) and Store (SQLite) / Settings (Keystore)

## Data
messages(id, conversation_id, role, text, model, created). One conversation so far.

## Build (Linux PC: JDK 17+, Android SDK 35, Gradle 8.9+)
    export ANDROID_HOME=$HOME/Android/Sdk
    gradle wrapper && ./gradlew installDebug

## OpenCode install (untested)
Setup screen button. Needs allow-external-apps=true in Termux and the RUN_COMMAND permission. Does not start or connect to OpenCode yet.

## Not tested
The first chat slice was reported working by the owner. The install step has not been compiled or run.

## Not implemented
Onboarding, Home, Model Hub, Projects, Permissions, multiple conversations, event log, usage, free-model catalogue, OpenCode, Telegram.

## Known limits
A reply can be lost if Android kills the app mid-stream (no foreground service). Context is the last 30 messages. No Markdown rendering.

## Device checklist (Nord)
Bad key shows an error; reply streams; Stop works; history survives force-stop; `adb logcat` shows no key.

## Risks before OpenCode
- Termux RUN_COMMAND needs allow-external-apps=true and the com.termux.permission.RUN_COMMAND grant.
- Android may kill Termux during long tasks: measure with screen off.
- Verify `opencode serve` routes and password setting against your installed version.
- Cleartext localhost traffic needs a network security config limited to 127.0.0.1.

## Next
1. Build and run the checklist. 2. Conversations and event table. 3. Termux-home workspaces. 4. OpenCode adapter (send `opencode --version`).

License: Apache-2.0 proposed, awaiting your approval.

## OpenCode mode (0.3, not compiled or run)
Server on 127.0.0.1:4097 with a random password; 2.x only (formats read from a 2.6.5 server); a session rule asks before every tool. Replies arrive when finished, not streamed.
Workspace: ~/projects/default. The OpenRouter key is passed to the server's environment on stdin. Restarting the app restarts the server.

## 0.5.1 (not compiled or run)
Fixes from code review: the OpenCode picker says "Same as Chat" when that is what it sends; failed approval checks are shown; Stop in Chat closes the connection off the main thread; a stopped run no longer saves an empty-reply message.
Open risks: approval requests from a subagent's child session are probably not shown, so such a task would appear stuck. Stop pressed in the first moment of a new OpenCode session may not stop it.

## 0.5.2
OpenCode is now given Chat messages it missed (up to 20). Setup has "Stop OpenCode server".
Tests: `./gradlew testDebugUnitTest` (context assembly only).
Compiled and tested on a desktop JVM: Context.kt and its tests. Android code not compiled or run.

## 0.6
Formats checked against the owner's 2.6.5 openapi.json. OpenCode replies stream live (GET /api/event) with tool calls and output, then file diffs (session diff). Approvals are read from /api/permission/request, which covers subagent sessions (replaces the 0.5.1 subagent risk). The model picker lists enabled chat models only.
Not done: OpenCode questions (still denied), saved event log, reconnect after app restart.

## 0.7
Provider catalogue (Catalog.kt) with tier, note, links and check date; one encrypted key per provider; model picker across providers with "Free only"; OpenRouter key check and daily free usage. The old single key is migrated.
Idea taken from FreeLLMAPI (MIT); no code copied.
OpenCode still receives only the OpenRouter key.
Not done: routing and fallback, several keys per provider, usage for other providers, catalogue updates without an app release.

## 0.8 (not compiled or run)
Chat history drawer, new and delete chat, copy reply, phone stats, "Always allow" per action (answered by the app; reset in Settings). Six providers added with pricing unchecked.

## 0.10 (not compiled or run)
Database version 2 adds a conversations table, filled from existing messages. Rename and archive. Events and OpenCode sessions are not stored yet.

## 0.11 (not compiled or run)
Slash commands. /compact stores a summary message and Chat sends context from it; Chat mode only.

## 0.12 (not compiled or run)
One chat: OpenCode when connected, direct provider otherwise. Saved keys are passed to OpenCode by environment variable (names and provider ids untested). Inline command lists.

## 0.14 (not compiled or run)
OpenCode starts only from Start. Explicit Chat/Agent mode. Only the selected provider key is sent. Always allow matches the exact request. Cursor moves to the end of inserted commands.
Open: persisted sessions, events and approval records; StateFlow review; shared model metadata; Termux diagnostics; local AI.

## 0.15 (not compiled or run)
OpenCode is the default per conversation and starts on the first message. Session ids are saved per conversation and reattached. No fallback to Chat. Open: MCP, local AI, background-runtime setting, event log.

## 0.18 (not compiled or run)
Database version 4: notes saved with /remember, listed with /memory, deleted with /forget. Personal or per project; sent to Chat and OpenCode.

## 0.19 (app not compiled or run)
Projects: create/edit/delete files, rename, list/create/switch branches, set origin, pull (fast-forward), push. project.sh write/branch/remove paths tested in bash.

## 0.20 — shared foundation and the five modules (compiled on desktop; 50 unit tests pass; smoke-tested on a phone)

Build: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ./gradlew --offline testDebugUnitTest compileDebugKotlin` passes.
Database version 9 with additive migrations only (v5 permissions/jobs/workspaces, v6 MCP, v7 memory, v8 messaging, v9 gateway chat titles); existing chats, notes and keys are kept.

### Shared foundation
- Permission engine (Platform.kt): pure deny-wins → allow → low-risk read-only → ask evaluation, policies scoped by app, project, integration, tool, category, target, risk and expiry. "Always allow" from older versions is migrated. OpenCode, native Chat tools, project operations, MCP calls, messaging apps and Device Mode all use the same approval dialog (`vm.pending`). Setup lists saved approvals and can revoke one or all; Emergency stop cancels runs, stops OpenCode and the gateways, and denies a pending prompt.
- Vault: `Settings.secret/hasSecret/setSecret/removeSecret/clearSecrets` (Keystore AES-GCM, `sec_` prefix), corrupt entries removed. Secrets never written to audit.
- Runtime supervisor (`RuntimeSupervisor`), persistent jobs table (`JobManager`), audit log, redaction of tokens/bearer headers/userinfo/Telegram bot URLs.
- Workspace bridge (`Workspace.kt`, `WorkspaceSync.kt`): SAF tree browsing/editing, ZIP copy into `~/projects/<slug>` through `project.sh importzip` (stdin base64), manifest snapshots, conflict-aware sync, unlink. Path traversal is refused in both Kotlin and `project.sh`.

### Project Manager
- Extended Project fields (description, type, archive, git remote), templates (blank/node/web/python), build/test presets, Tools and Jobs views, per-operation permissions and job records, timeline audit.
- Linked SAF folder: choose folder (persisted tree URI), browse/edit/create/delete inside it, copy to Termux, check sync (source changed / copy changed / conflicts), overwrite only after explicit confirmation, unlink.
- Git credentials: GitHub PAT encrypted in the vault, delivered through Termux stdin (`PALMFORGE_INPUT`) to an askpass helper; never in URL, argv or logs. HTTPS-only; embedded userinfo rejected.
- `project.sh` checked with `bash -n` and exercised under bash: create, templates, manifest, importzip via stdin, read traversal refusal, run, token clone failure path.

### MCP Marketplace (Stage 3)
- Official MCP Registry search (`GET https://registry.modelcontextprotocol.io/v0.1/servers`), curated list (GitHub remote MCP, Context7) and custom HTTPS endpoint. Install dialog shows source, publisher, URL and install command (no local code runs; remote Streamable HTTP only).
- Streamable HTTP JSON-RPC client (`initialize`, `tools/list` with pagination and cursor, `tools/call`, SSE and JSON responses, `Mcp-Session-Id`), status becomes `connected` only after a real answer; tool schemas stored.
- Per-app permission matrix (Chat/OpenCode/Telegram/WhatsApp), deny by default, tool-level overrides. Native Chat tool-calling loop with JSON schema validation, shared permission gate, audit, and untrusted-output wrapper. OpenCode config merged into `mcp.servers.palmforge-*` with tokens only as `{env:...}` references; existing entries kept.
- Not tested against a live MCP server or a device. Local STDIO servers are not executed.

### Persistent Memory (Stage 4)
- Four categories (user, preference, project, fact), pinning, source, edit/delete, FTS5 index with LIKE fallback.
- Retrieval: user profile, preferences and pinned notes always included; project notes and facts only when words match the current message (Chat, OpenCode and gateway chats).
- Memory screen with search, filters, add/edit/pin/delete, project scope; optional one-way Markdown export to an Obsidian folder; `/remember` accepts `user:`, `pref:`, `project:` prefixes; `/memory [query]`.
- On-device migration to v7 and FTS rebuild not run.

### Messaging Gateway (Stage 5)
- Telegram: long polling (`getMe`, `getUpdates`, offset persisted), command menu via `setMyCommands`, chunked replies, status/backoff in the supervisor. Chat commands: `/help`, `/new`, `/rename`, `/status`, `/pair CODE`, `/model [number|name]`, `/freemodel [number|name]` (only confirmed-free models), `/provider [number|id]`, `/connect [provider key]` (validates against the provider, saves to vault, never audits/echoes the key, reminds the user to delete the message), `/disconnect`, `/opencode`, `/startopencode`, `/stopopencode`, `/remember`, `/memory`, `/forget`, `/phone`. Gateway chats are titled "(topic) - telegram"/"(topic) - whatsapp" in the sidebar (DB v9 migration adds the suffix to existing links). Untested with a real bot token.
- Phone stats screen redesigned: live ring gauges for battery, memory and storage; 2-minute sparkline charts (memory usage, CPU load, battery temperature) with min/avg/high; detail rows. Sample history is in memory only, so it starts fresh each time the screen opens.
- WhatsApp Cloud API: Graph v24.0 send, plus client for `relay/whatsapp-relay.js` (Cloudflare Worker with verification handshake, optional X-Hub-Signature-256, KV inbox, cursor). Without a relay it runs "sending only". Untested against Meta.
- Pairing codes: 8 chars, one use, 10 minutes, stored in SQLite; allowlist + links tables; unknown chats ignored with one rate-limited reply per 5 minutes; revoke one/all; conversation links shown in the sidebar and can be moved to a project.
- Gateways run only while the app process is alive (no foreground service). Replies from gateway chats use the selected provider/model, memory retrieval, MCP tools with the channel's app id, and the shared approval prompt.

### Full Device Mode (Stage 6)
- Capability registry with live status: Termux bridge, SAF files, open an app, APK install flow, battery optimization, accessibility, ADB, root detection. Diagnostics: device, Android, memory, storage, battery/temperature, network, CPU, Termux, battery optimization, ADB, root.
- Actions: grant Termux permission, open Termux, browse/edit/create/delete in a SAF folder, pick a launchable app (permission-gated MEDIUM), pick an APK and open Android's package installer after a HIGH approval (system confirmation still required; `REQUEST_INSTALL_PACKAGES` added), open relevant system settings.
- Honest limits: no accessibility service is bundled; ADB and root are detection only; Device Mode never runs su or adb.

### 0.20 additions after the first device smoke test
- Chat gateway commands `/freemodel`, `/opencode`, `/startopencode`, `/stopopencode`; `/rename` keeps the " - channel" suffix.
- Gateway chats named "(topic) - <channel>"; DB v9 migration renames existing linked chats.
- Phone stats screen with live gauges and sparkline charts (Phone.kt).

### Not verified
- 0.20 debug APK installed on a OnePlus CPH2381 (Android 14, API 34) over adb. Smoke-tested: app launch with existing chats kept, drawer, Messaging, Memory, Integrations and Device Mode pages render; live diagnostics on the phone read real values (Termux installed with RUN_COMMAND, battery, network, storage). Fixed after the first device run: ChatModel initialized `pairCodes` before its backing property (startup crash), and Device Mode needed `ACCESS_NETWORK_STATE` (crash opening diagnostics).
- Still not exercised on the phone: Telegram/WhatsApp with real credentials, MCP discovery/tool calls, SAF folder browsing/sync, APK installer, app launch approval, project operations, Obsidian export, FTS5 migration. No live MCP, Telegram or WhatsApp server tested. Security review of the new network and SAF code is still pending.


## 0.21 — Telegram model menus and key management (55 unit tests pass)

- `/models` (and `/model` with no argument on Telegram) opens inline **Free** / **Paid** buttons.
  Free shows only confirmed free models per connected provider (OpenRouter `:free`, Z.ai Flash);
  Paid shows all models from connected providers. Both tier menus include an **OpenCode** entry:
  when the server is running it lists OpenCode's chat models (free tier filters them to confirmed
  free refs); when it is not running, tapping it shows an alert to send `/startopencode`.
  Provider/model lists are paginated (12 per page) and edit the same message.
- Selecting an OpenCode model stores `settings.opencodeModel` and selects Agent mode; `sendAgent`
  uses that ref and `startServer` now passes all saved provider keys on stdin (never argv).
  Choosing a regular model clears the OpenCode override.
- `/keys` lists connected providers with two-step **Remove** buttons and explains `/connect`;
  `/connect` adds or updates a key, validates it, refreshes models and invalidates a running
  OpenCode server for that provider. `/setkey`, `/addkey`, `/delkey`, `/removekey` aliases added.
  Telegram `getUpdates` now subscribes to `callback_query`; `TelegramApi` sends inline keyboards,
  edits menu messages, and answers callback queries (toast or modal alert).
- Bot command menu (`setMyCommands`) includes `/models` and `/keys`.
- Unit tests added for callback parsing, free/paid tier filtering, pagination and callback data
  limits, OpenCode free filtering, key menu text/buttons, and command aliases.
- README updated with the Telegram menu flow and an "If Termux is not installed" section.
- Not verified live: real Telegram button taps and `/keys` removal from a device; covered by JVM
  tests and compilation, not instrumented UI tests. The Termux-absent UI audit items from the
  previous review are still open (deferred).
