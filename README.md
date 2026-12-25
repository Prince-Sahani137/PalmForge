<p align="center">
  <img src="docs/assets/banner.svg" alt="PalmForge — Your AI workspace and coding agent, on your phone." width="820">
</p>

<p align="center">
  <img src="docs/assets/logo.svg" alt="PalmForge logo" width="88">
</p>

<p align="center">
  <a href="#features"><img alt="Android 8.0+" src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white"></a>
  <a href="#tech-stack"><img alt="Kotlin 2.0" src="https://img.shields.io/badge/Kotlin-2.0-7F52FF?logo=kotlin&logoColor=white"></a>
  <a href="#tech-stack"><img alt="Jetpack Compose" src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white"></a>
  <img alt="Version 0.21" src="https://img.shields.io/badge/version-0.21-FF8A3D">
  <img alt="55 unit tests" src="https://img.shields.io/badge/unit%20tests-55%20passing-brightgreen">
  <img alt="Android APK workflow" src="https://img.shields.io/badge/CI-Android%20APK-2088FF?logo=githubactions&logoColor=white">
</p>

**PalmForge turns an Android phone into a private AI workspace and coding agent.** Chat with frontier or free models, let OpenCode edit and run code in a real project folder, give it tools and long-term memory, reach it from Telegram or WhatsApp, and control the phone itself — all from one app with a shared permission gate and an encrypted key vault.

No account. No PalmForge server. Keys, chats and notes stay on the device.

---

## Features

| Module | What you get |
|---|---|
| **Chat & Providers** | 15 built-in providers plus any OpenAI-compatible HTTPS endpoint. Streaming replies, model picker with a **Free only** filter, per-chat mode (direct Chat or OpenCode Agent), slash commands, Markdown rendering, multiple chats. |
| **OpenCode Agent** | Runs OpenCode (`opencode serve`, 2.x) in Termux — natively or inside Debian via `proot-distro`. Live-streamed tool calls and file diffs, per-action approvals, session reuse per conversation, workspace synced to `~/projects/<slug>`. |
| **Project Manager** | Create projects from templates, link a device folder through Android's file picker (SAF), browse/edit/upload/download and sync files with conflict detection, run build/test presets, and manage Git branches, remotes, pull and push. |
| **MCP Marketplace** | Search the official MCP Registry or install curated remote servers. Remote Streamable HTTP only, per-app permission matrix and per-tool overrides, untrusted-output wrapping, and config merge into OpenCode (`mcp.servers`). |
| **Persistent Memory** | Four categories (user, preference, project, fact), pinning, search, automatic retrieval into chat context, slash commands, and optional one-way Markdown export to an Obsidian folder. |
| **Messaging Gateway** | Talk to PalmForge from Telegram or WhatsApp with the same model, memory and tools. One-time pairing codes, deny-by-default allowlist, inline **Free / Paid** model menus in Telegram (including OpenCode when it is running), provider key management from chat, chat commands for providers/OpenCode/memory, and project-scoped conversations. |
| **Full Device Mode** | Live capability diagnostics, launch installed apps, open Android's APK installer, browse SAF folders, and jump to relevant system settings — every action permission-gated. No accessibility service, no root or ADB execution. |
| **Phone Stats** | A live dashboard with ring gauges for battery, memory and storage, sparkline charts for memory usage, CPU load and battery temperature, and hardware details. |

---

## Security & Privacy

All sensitive operations go through the **same permission engine** and approval dialog:

- **Deny by default.** Project writes, shell commands, MCP tool calls, app launches, APK installs and Device Mode actions are evaluated by `PermissionRules` (deny wins → allow → low-risk read-only → ask). Policies are scoped by app, project, integration, tool, category, target, risk and expiry.
- **Encrypted vault.** Provider API keys, Git tokens, MCP tokens, relay secrets and messaging tokens are stored with Android Keystore AES-GCM (`Settings`). Nothing is stored in plaintext preferences.
- **No secret leakage.** Secrets are never written to the audit log, notices, process arguments or `opencode.json` (OpenCode gets `{env:...}` references only; Termux receives secrets on stdin). Tokens, bearer headers and Telegram bot URLs are redacted from error messages.
- **Audit & emergency stop.** Sensitive actions are recorded in the audit table. **Emergency stop** cancels runs, stops OpenCode and the gateways, and denies a pending approval.
- **Revocable approvals.** Saved "Always allow" rules are listed in Settings and can be revoked one by one or all at once.
- **Path traversal protection.** Both the Kotlin workspace bridge and `project.sh` refuse paths outside the project workspace.
- **Gateway safety.** Only paired peers are answered. A new bot receives at most one rate-limited pointer to `/pair CODE`. Keys sent with `/connect` are validated against the provider, encrypted in the vault, and never logged, audited or echoed — the reply reminds you to delete the message from chat history (adding keys in Settings is safer).

PalmForge has **no analytics, no ads and no telemetry**. Network calls go only to endpoints you configure.

---

## Messaging Commands

Supported from Telegram (slash-command menu published automatically) and WhatsApp. Gateway conversations appear in the app as **`(topic) - telegram`** / **`(topic) - whatsapp`**.

| Command | Description |
|---|---|
| `/help` | List commands |
| `/pair CODE` | Pair this chat with a one-time code from the app |
| `/new` | Start a fresh conversation |
| `/rename <topic>` | Rename the conversation (keeps the channel suffix) |
| `/status` | Show provider, model and project |
| `/models` | Telegram buttons: **Free** or **Paid** → **OpenCode** (if running) or any connected provider → model list |
| `/model [number\|name]` | Same Free/Paid menu on Telegram with no argument, or pick a model of the current provider directly |
| `/freemodel [number\|name]` | Show or pick only free models of the current provider |
| `/provider [number\|id]` | List connected providers or switch |
| `/keys` | Telegram buttons: list connected providers and remove keys; shows how to add or update one |
| `/connect <provider> <api-key>` | Add or update a provider key (validated, encrypted, never echoed) |
| `/disconnect <provider>` | Remove a provider key |
| `/opencode` | Telegram buttons / list of models reported by the running OpenCode server |
| `/startopencode` | Start the OpenCode server in Termux |
| `/stopopencode` | Stop the OpenCode server |
| `/remember <note>` | Save a memory (`user:`, `pref:`, `project:`, `fact:`) |
| `/memory [search]` | List or search memories |
| `/forget <number>` | Delete a memory by number |
| `/phone` | Phone diagnostics snapshot |

### Choosing a model and managing keys from Telegram

`/models` opens two inline buttons: **Free** and **Paid**.

- **Free** lists OpenCode and only the connected providers that have confirmed free models (OpenRouter `:free` models and Z.ai Flash models). OpenCode's own list is filtered to confirmed-free models here too. Tap **OpenCode**: if the server is running you get its models; if it is not running, Telegram shows an alert telling you to send `/startopencode`.
- **Paid** lists OpenCode and every connected provider with all of their models. The OpenCode entry behaves the same way.
- Lists are paginated (12 models per page) and update the same message in place. Selecting a model sets it immediately; selecting an OpenCode model switches the chat to Agent mode and makes OpenCode use that exact model. The next OpenCode start receives every saved provider key so any connected provider's model can be used.
- `/keys` opens a key menu: connected providers are shown with **Remove** buttons (two-step confirmation) and the text explains `/connect <provider> <api-key>` for adding or updating a key. Keys are validated against the provider, encrypted in the vault and never shown, logged, audited or echoed; delete the key message from chat history afterwards. You can also use `/connect`, `/setkey` / `/addkey`, `/disconnect` or `/delkey` / `/removekey`.

WhatsApp has no inline buttons, so it keeps the numbered text commands (`/model`, `/freemodel`, `/keys`, `/connect`).

See [docs/MESSAGING.md](docs/MESSAGING.md) for Telegram bot and WhatsApp Cloud API + relay setup.

---

## If Termux is not installed

Termux is **optional**. PalmForge installs and runs without it, and these parts still work:

- **Chat & Providers** — streaming chat, model picker, chats and history.
- **Memory** — notes, search, retrieval and Obsidian export.
- **Messaging Gateway** — Telegram/WhatsApp chat, pairings, model menus and key management.
- **Phone Stats** — live battery, memory, storage and chart dashboard.
- **Device Mode** — diagnostics, browsing SAF folders, launching installed apps, APK installer and system shortcuts. The Termux capability is shown as unavailable and the OpenCode status reads `Termux is not installed`.

These parts need Termux and will show an error or guidance instead of running:

- **OpenCode Agent** — the status line shows `Termux is not installed`; `/startopencode` in chat replies that Termux is required. Nothing is executed automatically without Termux.
- **Project Manager** — project creation, templates, file sync, Git actions and workspace copies run through Termux's `RUN_COMMAND` service, so they cannot run until Termux is installed and permitted.
- **Setup → OpenCode installer** — the install script and `RUN_COMMAND` permission are Termux features.

To enable the Termux-backed features:

1. Install **Termux from F-Droid** (do not use the outdated Play Store build): <https://f-droid.org/packages/com.termux/>.
2. Open Termux once and run:
   ```bash
   pkg update && pkg install bash git
   mkdir -p ~/.termux && echo 'allow-external-apps=true' >> ~/.termux/termux.properties && termux-reload-settings
   ```
3. In PalmForge open **Device mode → Termux** and grant `RUN_COMMAND` (or allow it in Android Settings → Apps → PalmForge → Additional permissions).
4. Go to **Setup → OpenCode** and tap **Install OpenCode** (it installs Debian via `proot-distro` and `@opencode/cli` inside Termux, or reuses an existing `opencode`).

Without Termux, Termux-backed actions fail or show that Termux is missing instead of running.

---

## Requirements

- **Phone:** Android 8.0 (API 26) or newer.
- **Optional — OpenCode Agent mode:** [Termux](https://f-droid.org/packages/com.termux/) with `allow-external-apps=true`, `RUN_COMMAND` permission granted from PalmForge's Device mode, and the OpenCode CLI (the app's Setup screen installs it into Debian via `proot-distro`, or uses an existing `opencode`). The phone talks to `opencode serve` on `127.0.0.1:4097`.
- **Optional — WhatsApp gateway:** a Meta WhatsApp Cloud API app and a Cloudflare Worker relay (files in [`relay/`](relay)).
- **To build:** JDK 17 or 21, Android SDK 35. Gradle wrapper 8.11.1.

---

## Build from Source

```bash
export ANDROID_HOME="$HOME/Android/Sdk"
# Use JDK 17 or 21. JDK 25 is not supported by Gradle 8.11.1.
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64

./gradlew testDebugUnitTest compileDebugKotlin   # unit tests + compile
./gradlew assembleDebug                          # debug APK

# install on a connected device
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. No API keys are needed to build or run tests.

### Signed release APK with GitHub Actions

[`.github/workflows/android-apk.yml`](.github/workflows/android-apk.yml) runs the unit tests on every push and pull request, builds the debug APK, and — when signing secrets are configured — builds and verifies a signed release APK. Pushing a `v*` tag creates a GitHub Release with `PalmForge-<tag>.apk` attached.

Create a release keystore once (keep it safe; never commit it):

```bash
keytool -genkeypair -v -keystore palmforge-release.jks -alias palmforge \
  -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 palmforge-release.jks > keystore.b64   # macOS: base64 -i palmforge-release.jks -o keystore.b64
```

Add four repository secrets (Settings → Secrets and variables → Actions, or `gh secret set`):

| Secret | Value |
|---|---|
| `KEYSTORE_BASE64` | contents of `keystore.b64` |
| `KEYSTORE_PASSWORD` | keystore password |
| `KEY_ALIAS` | key alias (e.g. `palmforge`) |
| `KEY_PASSWORD` | key password |

Then publish a release:

```bash
git tag v0.21 && git push origin v0.21
```

For a local signed release build, set `PALMFORGE_KEYSTORE`, `PALMFORGE_KEYSTORE_PASSWORD`, `PALMFORGE_KEY_ALIAS` and `PALMFORGE_KEY_PASSWORD` and run `./gradlew assembleRelease`. Without them the workflow still builds the debug APK, and tag releases fail with a reminder to add the secrets.

### First run

1. Open **Settings** and paste an API key for any provider (or add a custom OpenAI-compatible endpoint). Keys are encrypted on save.
2. Pick a model from the header chip. Use **Free only** to filter confirmed-free models.
3. Optional: open **Setup → OpenCode**, install OpenCode in Termux, and switch a chat to Agent mode. Without Termux, use the **Chat** mode instead — see [If Termux is not installed](#if-termux-is-not-installed).
4. Optional: on Telegram send `/models` to browse Free and Paid models with buttons, or `/keys` to manage API keys from chat.
5. Optional: create a project, link a SAF folder, and open **Messaging** to connect Telegram or WhatsApp.
6. Open **Device mode** for diagnostics and capability setup, or tap **Phone** in the drawer for live stats.

---

## Tech Stack

- **Language:** Kotlin 2.0
- **UI:** Jetpack Compose + Material 3 (single-activity)
- **Platform:** Android minSdk 26, targetSdk/compileSdk 35
- **Storage:** SQLite (`Store`, additive migrations to v9, FTS5 for memory with LIKE fallback) + Android Keystore AES-GCM vault + SharedPreferences for non-secret state
- **Networking:** `HttpURLConnection` against OpenAI-compatible APIs, OpenCode's local HTTP/SSE server, Telegram Bot API, WhatsApp Graph API and MCP Streamable HTTP
- **Agent runtime:** Termux `RUN_COMMAND` service; OpenCode 2.x; `assets/project.sh` for workspace and Git operations
- **WhatsApp relay:** Cloudflare Worker (`relay/whatsapp-relay.js`) with KV inbox
- **Tests:** JUnit 4 (55 tests covering permissions, MCP, memory, messaging, Telegram menu callbacks, device logic and helpers)

### Project layout

```
app/src/main/java/dev/aienv/
  MainActivity.kt   ChatModel, chat/agent/gateway orchestration, setup
  Ui.kt             App shell, drawer, chat, model picker, approvals
  Catalog.kt        Provider catalogue and cost status
  Provider.kt       OpenAI-compatible HTTP + SSE client
  Agent.kt          OpenCode server lifecycle, live events, sessions
  OpenCode.kt       OpenCode installer in Termux
  Termux.kt         Termux RUN_COMMAND bridge
  Data.kt           SQLite store, migrations, keystore-backed Settings
  Platform.kt       Permission engine, redaction, jobs, audit, supervisor
  Projects.kt / ProjectUi.kt   Projects, SAF workspace bridge, Git
  Mcp.kt / McpUi.kt MCP registry, client, per-app permissions
  Memory.kt / MemoryUi.kt      Memory store, retrieval, screen, export
  Messaging.kt / MessagingUi.kt  Telegram, WhatsApp, commands, pairing
  Device.kt / DeviceUi.kt      Device capabilities and diagnostics
  Phone.kt          Live phone stats gauges and charts
  Workspace.kt / WorkspaceSync.kt  SAF sync and conflicts
  Context.kt, Commands.kt, Markdown.kt, Theme.kt, Transcript.kt
app/src/main/assets/project.sh   Termux workspace + Git helper
relay/                           WhatsApp Cloud API relay (Cloudflare Worker)
docs/                            Status, messaging guide, assets
```

---

## Status & Testing

**Version 0.21** — adds Telegram inline Free/Paid model menus, OpenCode model selection from chat, key management via `/keys` and `/connect` updates, and the Termux-absent guide above. All six planned stages (shared foundation + five modules) are implemented; the 0.20 debug APK was smoke-tested on a OnePlus CPH2381 (Android 14 / API 34): launch with existing chats preserved, drawer, Messaging, Memory, Integrations, Device Mode and live diagnostics. The 0.21 Telegram menus are unit-tested; live button taps need a paired Telegram chat.

Honest limits:

- **55 JVM unit tests pass** (`./gradlew testDebugUnitTest`); UI and Android-specific code is verified by compilation and on-device smoke tests, not instrumented tests.
- **Not yet exercised with live credentials:** live Telegram inline-button taps and key updates from chat (the parsing, menus and callbacks are unit-tested), WhatsApp delivery, MCP discovery and tool calls, SAF sync, APK installer, app-launch approval, project Git operations, Obsidian export, and real provider key validation flows.
- Gateways run inside the app process (no foreground service yet), so Android may stop them when the app is closed.
- OpenCode's Android support depends on the Termux/Debian environment; Android does not allow reading per-core CPU usage, so CPU load uses the 1-minute load average divided by core count.
- Custom providers require a base URL and must be added in Settings (not via chat).

Full release notes and known gaps are tracked in [docs/STATUS.md](docs/STATUS.md).

---

## Documentation

- [docs/STATUS.md](docs/STATUS.md) — release history, what was tested, and open risks
- [docs/MESSAGING.md](docs/MESSAGING.md) — Telegram bot and WhatsApp Cloud API + relay setup

## License

Apache License 2.0 — see [LICENSE](LICENSE).

<p align="center">
  <img src="docs/assets/logo.png" alt="PalmForge app icon" width="72">
</p>

<p align="center"><sub>PalmForge — your AI workspace and coding agent, on your phone.</sub></p>
