<p align="center">
  <img src="docs/assets/banner.svg" alt="PalmForge — Your AI workspace and coding agent, on your phone." width="820">
</p>

<p align="center">
  <img src="docs/assets/logo.svg" alt="PalmForge logo" width="88">
</p>

<p align="center">
  <a href="https://github.com/Prince-Sahani137/PalmForge/releases/latest"><img alt="Download latest APK" src="https://img.shields.io/badge/Download-latest%20APK-FF8A3D?logo=android&logoColor=white"></a>
  <a href="#requirements"><img alt="Android 8.0 or newer" src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white"></a>
  <img alt="Version 0.21" src="https://img.shields.io/badge/version-0.22-FF8A3D">
  <img alt="No account needed" src="https://img.shields.io/badge/account-not%20needed-6C7A89">
  <img alt="No telemetry" src="https://img.shields.io/badge/telemetry-none-brightgreen">
  <a href="LICENSE"><img alt="License Apache 2.0" src="https://img.shields.io/badge/license-Apache%202.0-blue"></a>
</p>

# PalmForge — your own AI workspace, right on your phone

**PalmForge is an Android app that turns your phone into a personal AI assistant.** You can chat with an AI, save notes it remembers, let an AI helper work on coding projects, and even talk to it from Telegram or WhatsApp.

There is **no PalmForge account to create** and **no PalmForge server in the middle**. Your chats, notes and API keys stay on your phone. The app only talks to the AI services *you* choose.

> **New here?** Start with [Install PalmForge in 5 minutes](#install-palmforge-in-5-minutes). You do **not** need a computer, and the basic chat features do **not** need Termux.

<p align="center">
  <img src="docs/assets/screenshots/homepage.jpg" alt="PalmForge home screen" width="19%">
  <img src="docs/assets/screenshots/selectmodels.jpg" alt="Model picker with Free only filter" width="19%">
  <img src="docs/assets/screenshots/providers.jpg" alt="Provider list with free and paid labels" width="19%">
  <img src="docs/assets/screenshots/allowedit.jpg" alt="Agent asks before editing a file" width="19%">
  <img src="docs/assets/screenshots/donehi.jpg" alt="Agent created a file after approval" width="19%">
  <br>
  <img src="docs/assets/screenshots/projects.jpg" alt="Projects screen" width="19%">
  <img src="docs/assets/screenshots/integration.jpg" alt="Curated MCP servers" width="19%">
  <img src="docs/assets/screenshots/memory.jpg" alt="Persistent memory screen" width="19%">
  <img src="docs/assets/screenshots/messaging.jpg" alt="Telegram messaging gateway" width="19%">
  <img src="docs/assets/screenshots/stats.jpg" alt="Phone stats dashboard" width="19%">
</p>
<p align="center"><sub>Home · Free models · Providers · Approval prompt · File written<br>Projects · MCP servers · Memory · Telegram gateway · Phone stats</sub></p>

---

## What can you do with PalmForge?

| What you want to do | How PalmForge helps | Needs Termux? |
|---|---|---|
| **Ask an AI anything** | Chat with models from 15 AI providers, including free models. Replies stream in as they are written. | No |
| **Remember things** | Save notes like "I prefer short answers" or "project X uses Kotlin". PalmForge recalls them in later chats. | No |
| **Chat from Telegram** | Send messages to your own Telegram bot and get replies with the same model, memory and tools. Use `/models` and `/keys` with buttons. | No |
| **Check your phone** | See live battery, memory, storage, CPU and temperature graphs on the **Phone** screen. | No |
| **Use phone tools safely** | Device mode shows what your phone can do, can open apps or an APK installer, and asks permission before anything sensitive. | No |
| **Let AI help with code** | OpenCode Agent can read files, edit code and run commands inside a project folder, with your approval for each action. | **Yes** |
| **Manage projects** | Create projects, link a folder, edit files, run build/test presets and use Git. | **Yes** |
| **Edit code on your phone** | Built-in editor with tabs, syntax highlighting, undo/redo and find and replace. | **Yes** |
| **Work with GitHub** | Clone, commit, pull and push from the Projects screen. The optional GitHub MCP server adds issues and pull requests. | **Yes** (Git) |
| **Roll back changes** | Take a project snapshot, compare snapshots and restore one. | **Yes** |
| **Connect extra tools** | The MCP Marketplace adds remote tool servers so the AI can use more services. | Optional |
| **Chat from WhatsApp** | Send replies with WhatsApp Cloud API; receiving messages needs a small relay (advanced). | No |

---

## How it works at a glance

```mermaid
flowchart LR
    You(["You, on your Android phone"])

    subgraph Phone[Your phone]
        App["PalmForge app"]
        Vault["Encrypted vault<br/>(API keys, tokens)"]
        Data["Chats, notes and projects<br/>stored on the phone"]
        Termux["Termux + OpenCode<br/>(optional, for coding)"]
    end

    AI["AI provider you choose<br/>(OpenRouter, Google, Z.ai, ...)"]
    ChatApps["Telegram or WhatsApp"]
    Tools["MCP remote tools<br/>(optional)"]

    You --> App
    App <--> Vault
    App <--> Data
    App <-->|"HTTPS: questions and answers"| AI
    ChatApps <-->|"messages"| App
    App <-->|"optional"| Termux
    App <-->|"optional"| Tools

    style App fill:#FF8A3D,color:#17181A,stroke:#17181A,stroke-width:2px
    style Vault fill:#2E3135,color:#F2F0EB
    style Data fill:#2E3135,color:#F2F0EB
    style Termux fill:#2E3135,color:#F2F0EB
    style AI fill:#F2F0EB,color:#17181A
    style ChatApps fill:#F2F0EB,color:#17181A
    style Tools fill:#F2F0EB,color:#17181A
    style You fill:#17181A,color:#F2F0EB
```

**In simple words:**

1. You type a message in PalmForge.
2. PalmForge sends it directly to the AI provider whose **API key** you added.
3. The answer comes straight back to your phone.
4. Anything sensitive (file changes, shell commands, app launches, tool calls) asks for your permission first.

---

## Requirements

| You need | Details |
|---|---|
| **An Android phone** | Android 8.0 or newer. No computer required. |
| **Internet** | Wi-Fi or mobile data. |
| **An API key from an AI provider** | Free keys are available from providers like OpenRouter, Google AI Studio and Z.ai. See [Get an API key](#step-3-add-an-ai-key). |
| **Optional: Termux** | Only for OpenCode Agent and Projects. Install it from [F-Droid](https://f-droid.org/packages/com.termux/), not the Play Store. |
| **Optional: Telegram** | A free Telegram account if you want to chat through a bot. |

---

## Install PalmForge in 5 minutes

### Step 1 — Download the app

Open this link on your phone:

**➡️ [Download the latest PalmForge APK](https://github.com/Prince-Sahani137/PalmForge/releases/latest)**

On the release page, tap the file named **`PalmForge-v0.22.apk`** (or the newest version listed). The file is about 7 MB.

### Step 2 — Install it on your phone

1. Open your phone's **Downloads** (or the notification that says the download finished).
2. Tap **PalmForge-v0.22.apk**.
3. Android may say *"For your security, your phone is not allowed to install unknown apps from this source."* Tap **Settings**, turn on **Allow from this source**, then go back.
4. Tap **Install**.
5. If Play Protect shows a warning, tap **More details → Install anyway**. PalmForge is signed by the project's release key and built automatically by GitHub Actions from this repository.
6. Tap **Open**.

### Step 3: Add an API key

1. In PalmForge, open the menu (☰) and go to **Settings**.
2. Under **Model providers**, pick a provider and paste your key.
3. Tap **Save and check**. PalmForge checks the key and fetches the provider's model list.
4. The key is encrypted and saved on your phone.

**Easiest free options:**

| Provider | Where to get a key | Good to know |
|---|---|---|
| **OpenRouter** | [openrouter.ai/keys](https://openrouter.ai/keys) | Models whose names end in **`:free`** cost nothing (rate-limited). Many free models are available. |
| **Google AI Studio** | [aistudio.google.com/apikey](https://aistudio.google.com/apikey) | Free tier has limits. Google uses free-tier content to improve its products. |
| **Z.ai** | [z.ai](https://z.ai) | **GLM-4.7-Flash**, **GLM-4.5-Flash** and **GLM-4.6V-Flash** are free. Other models are paid. |

> **Free models change.** The app shows the pricing check date in Settings. Only models marked **Free** in PalmForge are confirmed free (OpenRouter `:free` and Z.ai Flash). A provider may still change its limits or pricing — check their page before using a paid model. PalmForge itself never charges you.

### Step 4 — Pick a model and say hello

1. At the top of the chat, tap the **model chip**.
2. Turn on **Free only** if you want to see confirmed-free models.
3. Pick a model.
4. Type a message like *"Explain what this app can do in 3 simple sentences"* and tap send.

That is it — you are chatting with AI from your phone. 🎉

---

## Using PalmForge — a simple tour

### 💬 Chat

- **Model chip at the top:** shows the current model. Tap it to search models and switch providers.
- **Free only:** filters the list to confirmed-free models.
- **Drawer (☰):** start a new chat, switch chats, rename or archive them, and open all the other screens.
- **Stop button:** while the AI is writing, the send button becomes a stop button.
- **Mode pill (Chat / Agent):** choose **Chat** for normal conversation. Choose **Agent** to let OpenCode work on a coding project (needs Termux).
- **Slash commands:** type `/` in the message box to see the list, for example `/help`, `/model`, `/remember`, `/phone`.

### 🤖 Chat vs Agent — what is the difference?

```mermaid
flowchart LR
    Q{"What do you want?"}
    Q -->|"Ask questions, write text,<br/>brainstorm, use memory"| C["Chat mode<br/>Simple and fast<br/>No Termux needed"]
    Q -->|"Edit files, run commands,<br/>work inside a project folder"| A["Agent mode (OpenCode)<br/>Needs Termux<br/>Asks approval for actions"]

    style C fill:#3DDC84,color:#17181A
    style A fill:#FF8A3D,color:#17181A
```

### 🛠️ OpenCode Agent (optional, needs Termux)

OpenCode Agent lets the AI inspect a real project folder, make edits, run commands and show you the changes.

1. Install Termux and OpenCode — see [If you do NOT have Termux installed](#if-you-do-not-have-termux-installed).
2. In PalmForge go to **Setup → OpenCode** and tap **Install OpenCode** if you have not installed it yet.
3. Switch a chat to **Agent** (or open Setup and use **Start**).
4. Send a message. When the agent wants to edit a file or run a command, an **approval card** appears. You can allow it once, allow that exact action always, or deny it.
5. Use **Stop** to stop a run, or **Setup → Emergency stop** to stop everything at once.

> **Be careful with approvals.** An AI can make mistakes. Read what an action will do before you allow it, especially commands and file changes. Only use "Always allow" for actions you truly trust.

### 📁 Projects (needs Termux)

The **Projects** screen keeps coding work organised in folders under `~/projects` inside Termux.

- **Create a project** from a blank folder or a template (Node, web, Python).
- **Link a folder** from your phone's file picker, browse and edit files, and copy the folder into Termux.
- **Sync** changes between your phone folder and Termux, with conflict checks.
- **Git:** connect a GitHub token in Settings, then clone, pull, push and manage branches/remotes. The token is kept in the encrypted vault and never put in a URL or command line.

- **Run tests and builds** from the project screen, and follow them under **Jobs** and **Activity**.
- **Export ZIP** to take a copy of your project with you.

### ⏪ Time Machine (project snapshots)

- **Create a snapshot** before a risky change, such as a large agent task. Snapshots are not a replacement for Git or backups.
- **Compare** two snapshots to see added, modified and removed files.
- **Restore** a snapshot. PalmForge first makes a safety checkpoint, so you can undo the restore.
- Snapshots stay on your phone and skip `.git` and generated folders such as `node_modules` and `build`. They are never deleted automatically.

### 📝 Code editor

Edit project files directly on your phone.

- Syntax highlighting.
- Open several files in tabs, with undo and redo.
- Find and replace, with an optional case-sensitive match.
- Create, rename and delete files.
- If a file changes on disk, choose to reload it or overwrite it.

### 🧠 Memory

Memory is PalmForge's notebook. The AI can remember things across chats.

- Add a note with `/remember I prefer short answers` or in the **Memory** screen.
- Categories: **user** (about you), **preference** (how you like answers), **project** (about one project) and **fact** (general facts).
- Use `/memory [search]` to look notes up and `/forget <number>` to delete one.
- **Pin** important notes; pinned notes are always included. Relevant notes are added to a chat automatically.
- Optionally export your notes as Markdown files to an Obsidian folder on your phone.

### 🧩 Integrations / MCP Marketplace (advanced, optional)

MCP lets the AI use extra remote tools (for example a documentation lookup service). Think of it as adding plugins.

- Search the official MCP Registry, pick a curated server or add your own HTTPS endpoint.
- Curated servers: **GitHub** (repositories, issues, pull requests; needs a personal access token) and **Context7** (library documentation).
- PalmForge shows the server's source, publisher and the exact URL before you install.
- Each app (Chat, OpenCode, Telegram, WhatsApp) has its own permission switches, denied by default.
- Only remote HTTPS servers are supported; local server programs are never downloaded or run.
- Tool results are treated as untrusted data, and every tool call asks permission unless you allow it.
- Tool schemas and arguments are validated locally before any call; malformed schemas fail closed, the server's "read-only" claim is not trusted, and changed tools or schemas revoke app permissions until you re-grant them.

### 📱 Device mode

Device mode shows what your phone can do and offers safe, permission-gated actions:

- **Diagnostics:** device model, Android version, memory, storage, battery, network, CPU, Termux status, battery optimisation, ADB and root detection.
- **Open an installed app** after you approve it.
- **Open Android's APK installer** for a downloaded APK after you approve it; Android still asks you to confirm.
- **Browse a folder** through Android's file picker.
- **Grant Termux permission** and **open Termux**.
- **Open system settings** such as battery optimisation.

PalmForge does **not** use an accessibility service, does **not** run `su`/root commands, and ADB/root are only detected and displayed.

### 📊 Phone

The **Phone** screen is a live dashboard:

- Ring gauges for **battery**, **memory** and **storage**.
- Two-minute charts for **memory use**, **CPU load** and **battery temperature**, with low/average/high values.
- A details card with hardware and network information.

Charts start fresh each time you open the screen; history is kept only in memory.

### 📨 Messaging — Telegram and WhatsApp

Chat with PalmForge from another app using the same AI model, memory and tools.

**Telegram setup (about 3 minutes):**

1. In Telegram, open **@BotFather**, send `/newbot`, follow the prompts, and copy the bot token it gives you.
2. In PalmForge open **Messaging → Telegram**, paste the token, tap **Save token**, then **Start**. Status should say **Running**.
3. Tap **New pairing code**, then send `/pair CODE` to your bot from your own Telegram chat.
4. Now message the bot like a normal chat. Send `/help` to see commands.

**Choosing a model from Telegram with buttons:**

```mermaid
flowchart TD
    M["Send /models"] --> T{"Free or Paid?"}
    T -->|"Free"| F["OpenCode (if running)<br/>+ connected providers with free models"]
    T -->|"Paid"| P["OpenCode (if running)<br/>+ every connected provider"]
    F --> O{"Tap OpenCode"}
    O -->|"Server running"| OM["List OpenCode models<br/>(free-only in Free)"]
    O -->|"Not running"| OA["Alert: send /startopencode"]
    F --> PM["Pick a provider -> pick a model"]
    P --> PM
    PM --> Done["Model is set immediately"]

    style M fill:#FF8A3D,color:#17181A
    style Done fill:#3DDC84,color:#17181A
```

- **Free** shows **only confirmed free models**. **Paid** shows **all models** from connected providers.
- Menus update in the same message and page through 12 models at a time.
- Choosing an **OpenCode** model makes Agent mode use that exact model. Choosing a normal model clears that override.
- If OpenCode is not running, tapping it tells you to send `/startopencode` (which needs Termux).

**Managing API keys from Telegram:**

- Send **`/keys`** to see connected providers with **Remove** buttons (two-step confirmation).
- **Add or update a key:** send `/connect <provider> <api-key>`, for example `/connect openrouter sk-or-...`. PalmForge checks the key before saving it, refreshes the model list and never shows the key again.
- **Remove a key:** use the `/keys` button or `/disconnect <provider>`.
- **Your safety:** a message containing a key stays in Telegram's chat history. Delete that message after the bot confirms the key is saved. Adding keys in **Settings** is safer because the key never goes through chat.
- Aliases: `/setkey` or `/addkey` (same as `/connect`), `/delkey` or `/removekey` (same as `/disconnect`).

**WhatsApp (advanced):** PalmForge can send replies with the WhatsApp Cloud API. Receiving messages needs a free Cloudflare Worker relay because phones cannot host a public webhook. See [docs/MESSAGING.md](docs/MESSAGING.md) for the step-by-step setup. WhatsApp uses numbered text commands instead of buttons.

---

## If you do NOT have Termux installed

Termux is a free terminal app that lets PalmForge run the OpenCode coding agent and project tools on your phone. **It is completely optional.** PalmForge works without it.

```mermaid
flowchart TD
    Start{"Do you have Termux installed?"}
    Start -->|"No"| Works["These still work:<br/>Chat with AI<br/>Memory notes<br/>Telegram / WhatsApp<br/>Phone stats<br/>Device mode<br/>MCP tools"]
    Start -->|"No"| Needs["These need Termux:<br/>OpenCode Agent<br/>Projects, file sync and Git<br/>OpenCode installer"]
    Start -->|"Yes"| All["Everything works<br/>(grant RUN_COMMAND first)"]

    style Works fill:#3DDC84,color:#17181A
    style Needs fill:#FF8A3D,color:#17181A
    style All fill:#3DDC84,color:#17181A
```

**What you see without Termux:**

- The Agent status line says **`Termux is not installed`**.
- Sending `/startopencode` in chat replies that Termux is required.
- **Device mode** shows the Termux capability as unavailable.
- Project actions cannot run until Termux is installed and permitted.
- Normal **Chat** mode, **Memory**, **Messaging**, **Phone**, **Device mode** and **Settings** continue to work.

**To enable the Termux features:**

1. Install **Termux from F-Droid**: <https://f-droid.org/packages/com.termux/>. (Avoid the outdated Play Store build.)
2. Open Termux once. Copy and paste this line, then press Enter:
   ```bash
   pkg update && pkg install bash git
   ```
3. Copy and paste this line too, to allow PalmForge to send it commands:
   ```bash
   mkdir -p ~/.termux && echo 'allow-external-apps=true' >> ~/.termux/termux.properties && termux-reload-settings
   ```
4. In PalmForge open **Device mode → Termux** and tap **Grant** for `RUN_COMMAND`. If the button does not appear, allow it in Android **Settings → Apps → PalmForge → Additional permissions**.
5. In PalmForge open **Setup → OpenCode** and tap **Install OpenCode**. It installs Debian and the OpenCode command-line tool inside Termux (or reuses an existing `opencode`).

---

## Permissions and safety, explained simply

PalmForge is built so that the AI cannot quietly do sensitive things on your phone.

```mermaid
flowchart LR
    A["AI wants to do something sensitive:<br/>edit a file, run a command,<br/>launch an app, call a tool"] --> B{"Permission engine"}
    B -->|"You saved a Deny rule"| D["Blocked"]
    B -->|"You saved an Allow rule"| C["Allowed and recorded"]
    B -->|"Low-risk read-only action"| C
    B -->|"Anything else"| P["Approval card appears<br/>Allow once / Always allow / Deny"]
    P -->|"Allow"| C
    P -->|"Deny"| D

    style P fill:#FF8A3D,color:#17181A
    style C fill:#3DDC84,color:#17181A
    style D fill:#E5484D,color:#F2F0EB
```

- **Permission gate:** file writes, shell commands, MCP tool calls, app launches, APK installs, project operations and gateway actions all use the same approval system.
- **Shell risk checks:** shell commands are analysed for risk as part of the permission system.
- **Revocable approvals:** saved "Always allow" rules are listed in **Setup** and can be revoked one at a time or all at once.
- **Emergency stop:** **Setup → Emergency stop** stops the current run, the OpenCode server and the messaging gateways, and denies any waiting approval.
- **Encrypted vault:** API keys, Git tokens, MCP tokens and messaging tokens are encrypted with an Android Keystore key (AES-GCM). They are not kept in plain settings.
- **No secret leaks:** keys are never written to logs, audit records, notices, command arguments or `opencode.json`. Error messages redact tokens and passwords.
- **Audit log:** sensitive actions are recorded on your phone so you can review what happened.
- **Messaging safety:** only paired Telegram chats or WhatsApp numbers get replies. Unknown senders get at most one rate-limited message pointing to `/pair`. You can revoke a peer or all peers at any time.
- **Path protection:** project tools refuse paths that try to escape outside the project folder.
- **No tracking:** PalmForge has no analytics, no ads and no telemetry. It only contacts AI providers and services you configure.

**Honest limits:** AI models can be wrong or make mistakes. Review approvals before allowing them. Free-tier limits and prices are set by the providers, not PalmForge. Gateways run while the app process is alive; Android may stop them if you close the app. Chats and notes are stored only on this phone — uninstalling the app removes them.

---

## Common problems and fixes

| Problem | What to do |
|---|---|
| **Phone will not install the APK** | When Android asks about "unknown apps", tap **Settings** and allow installs from your browser or Files app. Then go back and tap **Install**. |
| **Play Protect warning** | Tap **More details → Install anyway**. Only install APKs from this repository's Releases page. |
| **"Add a key and pick a model first"** | Go to **Settings**, paste an API key for a provider, tap **Save and check**, then tap the model chip at the top and pick a model. |
| **Provider says the key was rejected** | Copy the key again (no extra spaces), make sure it belongs to the selected provider, and check your account has credit or free-tier access. |
| **No free models appear** | With **Free only** on, OpenRouter shows models ending in `:free` and Z.ai shows Flash models. Other providers may not have confirmed-free models. |
| **`Termux is not installed`** | Install Termux from F-Droid and follow [these steps](#if-you-do-not-have-termux-installed). Chat mode works without it. |
| **Termux says `RUN_COMMAND` permission denied** | Open **Device mode → Termux → Grant**, or Android **Settings → Apps → PalmForge → Additional permissions** and allow `RUN_COMMAND`. |
| **Termux says `allow-external-apps` is missing** | Open Termux and run the `mkdir -p ~/.termux ... termux-reload-settings` command from [the Termux steps](#if-you-do-not-have-termux-installed). |
| **OpenCode will not start** | Check that Termux is installed, `RUN_COMMAND` is granted, `allow-external-apps=true` is set, and **Setup → Install OpenCode** finished. Then tap **Start** again. |
| **Telegram bot does not reply** | In **Messaging → Telegram** make sure status says **Running** and your chat is paired with `/pair CODE`. Keep PalmForge alive in the background; Android may stop gateways when the process is killed. |
| **Telegram says OpenCode is not running** | Send `/startopencode` in chat while Termux is set up, or pick one of your connected provider models instead. |
| **WhatsApp does not receive messages** | Receiving needs the HTTPS relay from [docs/MESSAGING.md](docs/MESSAGING.md). Without it, WhatsApp is "sending only". |
| **I entered a key in Telegram by mistake** | Delete that Telegram message immediately. The key is saved encrypted in the vault, but the message stays in chat history until you delete it. You can remove the key any time with `/keys`. |
| **I want to remove a key** | In **Settings** open the provider and tap **Remove**, or send `/disconnect <provider>` / use `/keys` on Telegram. |
| **Does PalmForge cost money?** | PalmForge is free and open source. AI providers have their own prices and free limits. Use **Free only** models to stay free. |
| **Is my data sent to a PalmForge server?** | No — there is no PalmForge server. Messages go only to the AI provider or service you configured. Chats disappear if you uninstall the app. |
| **Where do I see what the AI did?** | Sensitive actions are recorded in the audit log shown in the project's timeline; approval rules are listed in **Setup**. |

---

## Command cheat sheet

### In the PalmForge app

| Command | What it does |
|---|---|
| `/help` | Show available commands |
| `/new` | Start a new chat |
| `/model` | Search and choose a model |
| `/provider` | Show models from a connected provider |
| `/connect` | Add a provider API key |
| `/compact` | Summarise the chat to shorten its context |
| `/rename <name>` | Rename this chat |
| `/archive` | Archive this chat |
| `/copy` | Copy the last reply |
| `/chat` | Switch this chat to normal Chat mode |
| `/opencode` | Switch this chat to OpenCode Agent mode |
| `/remember <note>` | Save a memory (`user:`, `pref:`, `project:`, `fact:`) |
| `/memory [search]` | List or search memories |
| `/forget <number>` | Delete a memory by number |
| `/phone` | Show phone stats |
| `/messaging` | Open Telegram/WhatsApp gateway |
| `/device` | Open Device mode |
| `/settings` | Open Settings |

### In Telegram and WhatsApp

Telegram also shows these in its slash-command menu. Gateway chats appear in the app as **`(topic) - telegram`** or **`(topic) - whatsapp`**.

| Command | What it does |
|---|---|
| `/help` | List commands |
| `/pair CODE` | Pair this chat using a one-time code from PalmForge |
| `/models` | Telegram buttons: **Free** or **Paid** → OpenCode or a connected provider → model |
| `/model [number\|name]` | Same menu on Telegram with no argument, or pick a model by number/name |
| `/freemodel [number\|name]` | Pick only free models of the current provider |
| `/provider [number\|id]` | List or switch connected provider |
| `/keys` | Telegram buttons to view/remove keys; shows how to add or update |
| `/connect <provider> <api-key>` | Add or update a provider key (validated, encrypted, never echoed) |
| `/disconnect <provider>` | Remove a provider key |
| `/opencode` | Show OpenCode models (Telegram buttons when running) |
| `/startopencode` | Start OpenCode in Termux |
| `/stopopencode` | Stop OpenCode |
| `/new` | Start a fresh conversation |
| `/rename <topic>` | Rename the conversation (keeps the channel suffix) |
| `/status` | Show provider, model and project |
| `/remember <note>` | Save a memory |
| `/memory [search]` | List or search memories |
| `/forget <number>` | Delete a memory by number |
| `/phone` | Phone diagnostics snapshot |

---

## For developers

<details>
<summary><strong>Build from source, release workflow, tech stack and project layout</strong> (click to expand)</summary>

### Build from source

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

Add four repository secrets (**Settings → Secrets and variables → Actions**, or `gh secret set`):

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

### Tech stack

- **Language:** Kotlin 2.0
- **UI:** Jetpack Compose + Material 3 (single activity)
- **Platform:** Android minSdk 26, targetSdk/compileSdk 35
- **Storage:** SQLite (`Store`, additive migrations to v9, FTS5 for memory with LIKE fallback) + Android Keystore AES-GCM vault + SharedPreferences for non-secret state
- **Networking:** `HttpURLConnection` against OpenAI-compatible APIs, OpenCode's local HTTP/SSE server, Telegram Bot API, WhatsApp Graph API and MCP Streamable HTTP
- **Agent runtime:** Termux `RUN_COMMAND` service; OpenCode 2.x; `assets/project.sh` for workspace and Git operations
- **WhatsApp relay:** Cloudflare Worker (`relay/whatsapp-relay.js`) with KV inbox
- **Tests:** JUnit 4, 89 JVM tests (plus 9 Node relay tests) covering approvals, permissions, shell risk, MCP, memory, messaging, credentials, ZIP import, Android hardening, device logic and helpers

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
docs/                            Messaging guide and assets
```

### Status and testing

**Version 0.21** — all six planned stages (shared foundation + five modules) are implemented. The 0.20 debug APK was smoke-tested on a OnePlus CPH2381 (Android 14 / API 34); the 0.21 release passed all 55 JVM unit tests and the signed-release workflow.

Honest limits:

- **89 JVM unit tests pass** (`./gradlew testDebugUnitTest`) and **9 relay tests pass** (`node --test relay/whatsapp-relay.test.mjs`); UI and Android-specific code is verified by compilation and on-device smoke tests, not instrumented tests.
- **Not yet exercised with live credentials:** live Telegram inline-button taps and key updates from chat (parsing, menus and callbacks are unit-tested), MCP discovery and tool calls, SAF sync, APK installer, app-launch approval, project Git operations, Obsidian export, and real provider key validation flows.
- Gateways run inside the app process (no foreground service yet), so Android may stop them when the app is closed.
- OpenCode's Android support depends on the Termux/Debian environment; Android does not allow reading per-core CPU usage, so CPU load uses the 1-minute load average divided by core count.
- Custom providers require a base URL and must be added in Settings (not via chat).

</details>

---

## Documentation

- [Messaging setup guide](docs/MESSAGING.md) — Telegram bot and WhatsApp Cloud API + relay instructions

## License

Apache License 2.0 — see [LICENSE](LICENSE). You are free to use, modify and share PalmForge under the terms of that license.

<p align="center">
  <img src="docs/assets/logo.png" alt="PalmForge app icon" width="72">
</p>

<p align="center"><sub>PalmForge — your AI workspace and coding agent, on your phone.</sub></p>
