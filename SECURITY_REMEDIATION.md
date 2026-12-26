# Security Remediation — PalmForge

Branch: `security/hardening-phase-1`  
Started: 2026-12-26  
Baseline: `main` at `69e18ae` (v0.21)

This document tracks findings verified against the current source before each change and the
staged fixes. It is an engineering remediation log, not a claim of a complete penetration test.

## Ground rules / threat model

- PalmForge runs on Android and can ask Termux to execute shell commands. PRoot is **not** a
  security sandbox: commands started through Termux run with Termux's Android permissions and
  project helpers do not restrict arbitrary shell commands.
- Approvals, policies and audit records are security boundaries. A user decision must apply to
  exactly the operation shown, exactly once.
- Network inputs (Telegram, WhatsApp, MCP responses, imported archives) are untrusted.
- Secrets must not appear in logs, audit rows, URLs, argv, crash messages or CI logs.
- Each stage is committed only after tests and a build pass.

## Findings and status

Status values: `PLANNED`, `IN PROGRESS`, `FIXED AND TESTED`, `FIXED, MANUAL TEST REQUIRED`,
`PARTIALLY FIXED`, `NOT FIXED`, `NOT REPRODUCED`.

| # | Severity | Area | Verified finding | Planned fix | Status |
|---|----------|------|------------------|-------------|--------|
| 1 | P0 | Approvals | `ChatModel` had one mutable `pending` slot and one global `permissionWaiter`; a second request overwrote the first, a late approval could resume the wrong waiter, and `approvePending` ran the stored closure without proving it still matched the displayed request. | Unique immutable IDs, per-request queue, atomic one-time claim, expiry, cancellation, session/operation binding, recheck before execution, per-call waiters. | FIXED AND TESTED (Stage 1) |
| 2 | P0 | Shell risk | `ShellRisk` missed many dangerous forms: `find -delete/-exec`, destructive Git options, many package-manager mutations, wrappers (`env`/`timeout`), redirections to sensitive paths, shell nesting and malformed syntax. | Conservative syntax-aware lexer/parser with recursive `-c` handling, dangerous option maps, path checks, unknown syntax HIGH. | FIXED AND TESTED (Stage 1) |
| 3 | P0 | Approval UI | The dialog showed only a label (often truncated to 120 chars in `projectOp`) and did not show full command, cwd, target resources or risk explanation; an approval could hide trailing dangerous arguments. | Show complete command/args, cwd, exact target/resources, requester/session, risk reason; expandable details. | FIXED AND TESTED (Stage 4) |
| 4 | P0 | WhatsApp relay | Relay accepted unsigned webhooks when `WHATSAPP_APP_SECRET` was unset, compared signatures non-constantly, accepted secrets in query strings, and lacked replay/body-size validation. | Fail closed without app secret, raw-body HMAC-SHA256 constant-time verification, replay protection, limits, auth headers, validation and tests. | FIXED AND TESTED (Stage 2) |
| 5 | P0 | Telegram/WhatsApp auth | Pairing/authorization needs per-sender IDs, private-chat restrictions for sensitive commands, expiring single-use pairing challenges and per-command revalidation. | Explicit sender authorization, private-chat gate, rate limits/cooldowns, expiry and revalidation on every sensitive command with tests. | FIXED AND TESTED (Stage 2) |
| 6 | P0 | MCP | Tool schema validation and authorization relied on remote `readOnlyHint` and did not detect schema/identity changes or recheck permission before the network call; audit/logging needed stronger credential redaction and response/time limits. | Strict local schema validator, fail-closed risk classification, permission bound to server+tool, schema fingerprint change forces reauth, pre-call recheck, URL/size/timeout/output handling and tests. | FIXED AND TESTED (Stage 3) |
| 7 | P1 | ZIP/import | `project.sh importzip` used `unzip -qo` directly into the project directory without validating paths, symlinks, entry sizes/counts, nesting, or preventing overwrite. | Validate every entry, block traversal/absolute/symlink/duplicates/oversized/bombs, stage in isolated dir, check final paths, atomic promotion, cleanup and archive tests. | FIXED AND TESTED (Stage 4) |
| 8 | P1 | Credentials | `redact()` covers a few patterns but not all query parameters, headers, JSON fields, URL credentials or exception paths; audit/log review across providers, relay, Git and MCP needed. | Central redaction for query/URL/header/token forms, no secrets in argv/logs/audit/exception text, tests. | FIXED AND TESTED (Stage 5) |
| 9 | P1 | CI/release | Workflow used mutable action tags, combined build/test/signing in one job with signing secrets exposed to that job, and did not explicitly separate validation from signing or inspect artifacts. | Pin third-party actions to commit SHAs, least-privilege permissions, separate validation and signing jobs, signing only on trusted refs, artifact checks, no secret output. | FIXED, MANUAL TEST REQUIRED (Stage 5; workflow not run live in Actions) |
| 10 | P1 | Android hardening | Release config had `lint { checkReleaseBuilds = false }`, R8/shrinking disabled, no explicit cleartext denial; manifest/backup/network security/exported components and WebView/FileProvider needed review. | Review R8/lint/manifest/backup/network config/exports/WebView/FileProvider, enable safe hardening without breaking OpenCode/Termux, document changes. | FIXED, MANUAL TEST REQUIRED (Stage 6; automated tests/release build pass, on-device smoke test pending) |

## Stage 1 — approvals and shell execution

### Changes
- Added `Approvals.kt`: immutable `PendingApproval` IDs, `ApprovalQueue` with synchronized
  add/list/expire/decide/cancel/cancelSession/cancelAll, duplicate/replay tracking, bounded queue,
  TTL, and `PermissionRequest.bindingKey()` covering app, project, integration, tool, category,
  full target, risk and cwd.
- `ChatModel`: independent pending list, per-request action/waiter map (no global waiter),
  consume-then-recheck approval path, session-scoped cancellation, expiry timer, cancellation on
  emergency stop, exact binding validation before executing. `PermissionRequest` now carries
  `cwd`; shell requests bind the full untruncated command and project directory.
- Replaced `ShellRisk` with a conservative lexer/parser: quotes/escapes, chaining, pipes,
  redirections, control structures, command substitution/nesting (`bash -c`, wrappers), dangerous
  `rm`/`find`/Git/package-manager options, dangerous/outside-cwd targets, unknown syntax => HIGH.
- Approval UI passes the immutable request ID to allow/deny and expires the dialog on timeout.

### Tests added
- `ApprovalTest` (8 tests): independent simultaneous approvals, approve A while B pending, replay
  and duplicate handling, reject, expiry cleanup, cancellation/session cleanup, exact
  command/cwd/scope binding, 8-thread concurrent double-approval (exactly one execution), activity
  recreation vs process restart behavior, bounded queue.
- `PlatformTest.shellRiskHandlesSyntaxAndDangerousOptions`: pipes/redirection/chaining, dangerous
  find/rm/Git/package options, substitution/nesting/wrappers, legitimate commands, malformed
  syntax and outside-cwd targets.

### Verification
- `./gradlew --offline testDebugUnitTest` — passed (see stage commit).
- `./gradlew --offline assembleDebug` — passed.

## Stage 2 — WhatsApp relay and Telegram/WhatsApp authorization

### Changes
- `relay/whatsapp-relay.js`: fails closed (`503`) if `WHATSAPP_APP_SECRET` is missing; verifies
  `X-Hub-Signature-256` over the exact raw byte body with constant-time comparison; requires
  POST + `application/json`; enforces 1 MiB body, entry/change/message counts, sender/id/type
  validation and 4096-char text limit; deduplicates message IDs in a bounded 10-minute seen set;
  rate-limits webhook and inbox requests; removes query-string secrets from `/inbox` and requires
  `Authorization: Bearer RELAY_SECRET`; constant-time verify-token check; 404/405 handling; no
  logging of secrets or message content. `docs/MESSAGING.md` and `wrangler.toml` updated.
- `Messaging.kt`: `IncomingMessage.chatType`; Telegram parser requires sender `from`, records
  `chat.type`, and callback sender IDs. Added `MessagingAccess` (sender identity, private-chat
  required, sensitive-command set), `PairingRateLimiter` (per-sender/global windows + cooldown),
  `pairCodeMatches` used by `Store.consumePairCode` (unused, unexpired, matching code), and
  `relayInboxUrl` (HTTPS, no userinfo/query/fragment; secret only in Authorization header).
- `MainActivity.kt` / `Messaging.kt`: group/channel messages are never authorized or paired;
  pairing and all commands require a private chat and the sender ID in the allowlist; auth is
  rechecked immediately before every command and callback; pairing attempts are rate-limited;
  relay polling sends `Authorization: Bearer` with no secret in the URL.
- `Data.kt`: `consumePairCode` verifies stored code/expiry/used with the pure helper before the
  atomic conditional update.

### Tests added
- `relay/whatsapp-relay.test.mjs` (9 Node tests): valid raw-body signature, missing/wrong/modified
  signature, missing app secret fail-closed, method/content-type/malformed/oversized payloads,
  malformed shapes, replay dedupe, inbox header auth + query-secret rejection, rate limiting and
  verify handshake.
- `MessagingTest`: private sender identity, group chat ID never identity, paired sender still
  rejected in groups, sensitive commands private-only, Telegram chat type parsing and missing
  sender rejection, pairing rate limit/cooldown/global cap, pairing code expiry/reuse/wrong input,
  relay URL rejects credentials/query/http and URL never contains secret.

### Verification
- `node --test relay/whatsapp-relay.test.mjs` — 9 passed.
- `./gradlew --offline testDebugUnitTest` — passed.
- `./gradlew --offline assembleDebug` — passed.

## Stage 3 — MCP validation and authorization

### Changes
- `Mcp.kt` (`McpAccess`):
  - Strict local schema validation: malformed/non-object schemas fail closed; validates
    `type` (string or type array), `properties` must be an object, `required` must be an array of
    strings, nested schemas/`items`/`additionalProperties`/`enum`, nesting depth and property count.
  - Strict argument validation: missing required, explicit `null` unless the schema allows
    `null`, wrong primitive/number/integer/boolean/array/object types, unexpected properties
    rejected unless schema allows them (`additionalProperties: true` or schema), nested
    objects/arrays, enum values and item limits.
  - `localRisk(name, description)` classifies risk locally (HIGH for mutating/exec/send-style
    names, LOW for clearly read-only verbs, MEDIUM otherwise). The server-provided
    `readOnlyHint` is never used for authorization; UI shows the local risk.
  - `validateEndpoint(url)` requires HTTPS, a host, rejects userinfo credentials, fragments,
    whitespace/control characters and malformed URLs; `McpClient`, installation, registry parsing
    and custom server dialog use it.
  - `canonicalJson`, `schemaFingerprint`, `toolsChanged`, `reauthRequired` bind tool identity and
    schema to permissions. Tool argument JSON is part of the approval `PermissionRequest.target`,
    so an "always allow" applies only to the exact approved arguments.
  - `McpLimits`: connect/read timeouts, a 1 MiB response read limit (`readLimited`) and 12,000
    character tool-output cap.
- `McpClient`: validates endpoints; reads error and success bodies through the bounded reader;
  missing `inputSchema` normalises to an empty object schema (invalid ones fail closed); server
  error text redacted/truncated; outputs still wrapped as untrusted.
- `McpAccess.allowed` now fails closed if conflicting rows exist (deny wins), tool row overrides
  server row; permissions remain keyed by server + app + tool.
- `MainActivity`:
  - `discoverMcp` compares previously stored tools with freshly listed tools; if permissions
    existed and any tool was added/removed/renamed or its schema changed, all permissions for the
    server are revoked, the server is disabled with status `reauth required`, and an
    `mcp.reauth` audit row is written.
  - `executeMcpTool` resolves the function name uniquely (ambiguous/duplicate names refused),
    re-checks the app permission matrix, validates schema/arguments before approval, uses local
    risk, includes canonical arguments in the bound request, and after approval (immediately
    before the network call) reloads the server, tool schema, app permissions and permission
    policy, refusing if anything changed or was revoked. Failure output is redacted and wrapped
    as untrusted.
  - `chatMcpTools` does not offer tools with malformed schemas.
- `Data.kt`: `revokeMcpPermissions(serverId)`.
- `McpUi.kt`: shows locally computed risk instead of trusting the server's read-only badge;
  custom URL validation uses the shared endpoint validator.

### Tests added (`McpTest`)
- Malformed schemas fail closed (bad JSON, wrong root type, properties not object, bad required,
  bad nested type, bad additionalProperties, `{}`).
- Strict arguments: unexpected params, nulls, integers, arrays with item schema, nested objects,
  explicit `additionalProperties: true`, enums.
- Remote `readOnlyHint` not trusted; local risk classification for destructive/read/send/unknown.
- Tool identity/schema changes and reauth requirement (canonical key-order insensitivity, changed
  schema/property, renamed/added tool, first discovery with existing permissions).
- Permission binding across server/app/tool and deny-wins conflicts.
- Endpoint validation and `McpClient` constructor rejection for http/userinfo.
- Bounded response reader and redaction of query/header/URL credentials.

### Verification
- `./gradlew --offline testDebugUnitTest` — passed.
- `./gradlew --offline assembleDebug` — passed.

## Stage 4 — approval UI and ZIP import

### Changes
- `Approvals.kt`: `PermissionRequest.riskExplanation()` gives category-specific explanations
  (Termux permissions / PRoot is not a sandbox, MCP output untrusted, import overwrite, device
  installer, Git, file writes, OpenCode).
- `Ui.kt` approval dialog: scrollable, shows requester app/category/tool, session key, risk level
  and explanation, integration, working directory, the complete request label (no truncation,
  monospace selectable), the complete target/affected resources, and an expandable "Show full
  details" section with request ID, project, tool, category, risk, cwd, full target, full label,
  timestamps and operation binding key. "Always allow" remains limited to the exact bound scope.
- `MainActivity.kt`: `projectOp` no longer truncates `write`/other arguments in labels or targets
  (`target` now includes the full argument so the approval binding covers it); all labels keep
  the complete operation. Workspace import/sync validate archives with `ZipGuard` before sending
  to Termux; import into a non-empty project folder now requires an explicit approval prompt
  listing existing files (bound as `workspace.import`), otherwise the caller must pass `replace`;
  sync requires explicit overwrite when the Termux copy has local changes.
- `ZipGuard.kt` (new, pure JVM): parses the ZIP central directory with configurable `ZipLimits`
  (2000 entries, 2 MB per entry, 12 MB total, compression ratio 100 for files > 64 KiB, depth 20,
  name/segment limits). Rejects path traversal, absolute/backslash/colon/control characters,
  `.git` entries, symlinks and special file modes, encrypted entries, unsupported methods/ZIP64,
  duplicates (case-insensitive), file/directory conflicts, empty archives, oversized entries,
  total expansion and compression bombs. Malformed archives fail closed.
- `project.sh importzip`: independently validates the archive with `unzip -Z -l` (entry type,
  sizes, count, compression ratio) and `unzip -Z1` (names, traversal, duplicates, depth, `.git`,
  file/dir conflicts) before extraction; extracts into an isolated staging directory, re-verifies
  the extracted tree has only regular files/directories, all real paths inside staging, and
  bounded file count/size; refuses to overwrite a non-empty project folder unless called with
  `replace`; promotes atomically with directory swap, preserving `.git`, restoring on failure;
  cleans staging/archive via `trap` on every failure path.

### Tests added
- `ZipGuardTest` (6 JVM tests): valid archive, traversal/absolute/invalid names (including `.git`,
  control chars, long names), duplicates and file/dir conflicts, symlink/special-file Unix modes
  (patched external attributes), size/count/depth/compression-bomb/empty/truncated limits.
- `ZipGuardTest.projectScriptHardensZipImportEndToEnd` runs the real `project.sh importzip`
  with bash/unzip (skipped if unavailable): valid import, refusal to overwrite without
  authorization, authorized atomic replace preserving `.git`, traversal and symlink rejection
  with no escaped/partial files and cleanup of staging/archive files.
- `ApprovalTest.riskExplanationsAreSpecificAndKeepFullTarget`: shell explanation includes
  Termux/not-a-sandbox, MCP untrusted, device installer, import overwrite, full target binding.

### Verification
- `./gradlew --offline testDebugUnitTest` — passed.
- `./gradlew --offline assembleDebug` — passed.

## Stage 5 — credential handling and CI/release hardening

### Changes
- `Platform.kt`:
  - `redact()` now covers Authorization/Proxy-Authorization and Cookie/Set-Cookie headers,
    Bearer/Basic schemes, query parameters (token/access_token/key/api_key/secret/password/sig/
    signature/auth/code), assignment/JSON/form fields, URL userinfo credentials, GitHub classic
    and fine-grained tokens, `sk-` API keys, Telegram bot tokens, JWTs and PEM private keys;
    output stays bounded to 500 characters.
  - `validateProviderBase()` requires HTTPS, a host, no userinfo credentials, no query/fragment
    and no whitespace/control characters.
- `Provider.kt`: validates the base URL on construction and on every request (fails before any
  credential is sent), redacts provider error bodies with the central helper while still
  replacing the saved key if echoed.
- `Data.kt`: `Store.audit()` redacts every detail centrally before truncating/persisting, so all
  audit call sites are protected. Existing credential storage remains AES-GCM with a
  non-exportable Android Keystore key; legacy plaintext keys are migrated and removed, and
  corrupt/unreadable vault entries are dropped.
- `MainActivity.kt`: user-visible exception notices and provider connection errors are redacted;
  `project.export` now asks for explicit approval (it copies the whole project, potentially
  including local secrets, to Downloads) with a category-specific explanation; write-path audit
  labels are redacted too.
- `Agent.kt` / `OpenCode.kt`: server-exit and connection errors are redacted. Provider keys and
  MCP tokens still reach OpenCode and Git only via stdin/environment (never argv or `opencode.json`
  values; the config uses `{env:...}` references).
- `project.sh`: state directory is `chmod 700`; import archive is created under `umask 077` and
  chmod 600; ZIP staging directory is created under `umask 077` and chmod 700; the Git askpass
  helper is removed on exit via `trap`; Git URLs reject embedded userinfo, whitespace, queries and
  fragments.
- `AndroidManifest.xml` + `res/xml/backup_rules.xml` + `res/xml/data_extraction_rules.xml`:
  alongside `allowBackup=false`, all backup/device-transfer domains (root/file/database/sharedpref/
  external) are explicitly excluded so encrypted vault blobs, chat history and settings are not
  exported by Android backup/transfer.
- `.github/workflows/android-apk.yml`:
  - All third-party actions pinned to full commit SHAs with version comments
    (`checkout` v4.4.0, `setup-java` v4.9.1, `setup-gradle` v4.4.3, `upload-artifact` v4.6.2,
    `download-artifact` v4.3.0); `persist-credentials: false` on checkouts; explicit per-job read
    permissions and timeouts; `contents: write` only in the release job.
  - Separate `validate` job (tests + debug APK, no secrets, runs on PR/push/dispatch) from `sign`
    job (only trusted `main`/`master`/version-tag pushes; secrets scoped per step, never at job or
    workflow level, PRs never receive signing secrets). Version tags fail if signing secrets are
    missing.
  - Signing material is decoded with `umask 077` to `$RUNNER_TEMP`, chmod 600, and removed in an
    `always()` cleanup step; no secret values are echoed or passed in argv. Release APK is
    verified with `apksigner`, `aapt2 dump badging` checks the package and non-debuggable status,
    and a checksum is generated; `release` job only downloads the signed artifact and attaches the
    APK plus SHA-256 to the GitHub release.

### Tests added
- `CredentialTest`:
  - `redactsQueryParametersHeadersJsonAndCredentialShapes`: query params, JSON fields, auth/cookie
    headers, URL credentials, `ghp_`/`github_pat_`/`sk-` keys, Telegram bot tokens, JWTs, PEM private
    keys, ordinary text preservation and 500-char output bound.
  - `providerBaseRejectsCredentialsAndBadSchemes`: HTTPS/host/userinfo/query/fragment/whitespace
    validation and `Provider` constructor rejection (no network).
  - `projectScriptRejectsEmbeddedCredentialsAndQueryTokensInGitUrls`: runs the real
    `project.sh` and confirms URLs with user:pass, bare `@`, query token and fragment are rejected
    while a clean HTTPS URL succeeds (skipped if bash/git unavailable).
- `ApprovalTest`: `project.export` explanation mentions Downloads and secrets.

### Verification
- `./gradlew --offline testDebugUnitTest` — passed.
- `./gradlew --offline assembleDebug` — passed.
- `.github/workflows/android-apk.yml` parsed with PyYAML.
- `bash -n app/src/main/assets/project.sh` — passed.


## Stage 6 — Android release hardening and regression tests

### Review findings
- `app/build.gradle.kts` explicitly disabled release lint (`checkReleaseBuilds = false`) and the
  release build used `isMinifyEnabled = false` with no resource shrinking.
- `net.xml` had no base config and allowed cleartext to `127.0.0.1` without restricting
  subdomains; `usesCleartextTraffic` was not explicitly denied on the application.
- Manifest review: only `MainActivity` is exported (required for the launcher intent-filter); the
  three app receivers (`TermuxResult`, `InstallResult`, `ServerExit`) are `exported=false`.
  There is no WebView and no app-declared `FileProvider`/provider. The merged release manifest
  adds AndroidX's non-exported `androidx.startup.InitializationProvider` and
  `androidx.profileinstaller.ProfileInstallReceiver`, which is protected by the signature/privileged
  `android.permission.DUMP` permission. The mutable `PendingIntent` used for Termux
  `RUN_COMMAND` is required by Termux's API and delivered only to non-exported receivers.
- Backup hardening from Stage 5 (`allowBackup=false`, `fullBackupContent`, `dataExtractionRules`
  excluding every data domain) remains in place.

### Changes
- `app/build.gradle.kts`: release build now sets `isDebuggable=false`, `isJniDebuggable=false`,
  `isMinifyEnabled=true`, `isShrinkResources=true`, uses `proguard-android-optimize.txt` plus
  `app/proguard-rules.pro`, and enables release lint (`checkReleaseBuilds=true`, `abortOnError=true`,
  `warningsAsErrors=false`). Only the intentional Termux `SdCardPath` warning is disabled.
- `app/proguard-rules.pro` (new): keeps `SourceFile`/`LineNumberTable` attributes for readable
  crash reports with renamed source files; no reflection/native keep rules are needed (the app has
  none and AndroidX/Compose ship consumer rules).
- `app/src/main/res/xml/net.xml`: explicit base config with cleartext denied and system trust
  anchors; only `127.0.0.1` (no subdomains) gets a cleartext exception for the local OpenCode
  server.
- `app/src/main/AndroidManifest.xml`: explicit `android:usesCleartextTraffic="false"` alongside
  the network security config and existing backup exclusions.
- `app/src/test/java/dev/aienv/AndroidHardeningTest.kt` (new): regression checks for release
  R8/shrink/non-debuggable/lint/signing-from-env config, manifest exports/backup/cleartext config
  and absence of WebView/FileProvider, loopback-only network config and complete backup exclusions.

### Tests and verification
- `./gradlew --offline testDebugUnitTest` — 89 tests, 0 failures (includes 3 new
  `AndroidHardeningTest` tests).
- `node --test relay/whatsapp-relay.test.mjs` — 9 passed.
- `./gradlew --offline lintRelease` — 0 errors, 2 warnings (`OldTargetApi` for targetSdk 35 and
  `ObsoleteSdkInt` for `mipmap-anydpi-v26` with minSdk 26), plus 2 Compose informational notices.
- `./gradlew --offline assembleDebug assembleRelease` — passed. Release APK is R8-minified and
  resource-shrunk; produced `app-release-unsigned.apk` locally because no signing environment was
  configured. `aapt2` inspection confirmed package `dev.aienv` v0.21 (versionCode 22), minSdk 26,
  targetSdk 35, no `debuggable` flag, `allowBackup=false`, backup/data-extraction rules,
  `usesCleartextTraffic=false` and the network security config; `apksigner verify` confirms the
  local artifact is unsigned as expected.
- `bash -n app/src/main/assets/project.sh` — passed.

### Manual / residual test limitations
- No instrumented or on-device runtime test was run for this stage; R8-shrunk release behavior
  (OpenCode/Termux flows, Compose UI) must be smoke-tested on a device and the signed-release CI
  workflow must run with real repository secrets before release.
- Existing non-blocking lint warnings remain (`OldTargetApi`, `ObsoleteSdkInt`); the release
  signing path with a real keystore and the CI signing/release jobs were not executed locally.
