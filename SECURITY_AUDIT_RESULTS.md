# Security Audit Results — PalmForge

Date: 2026-12-26  
Branch: `security/hardening-phase-1`  
Baseline: `main` at `69e18ae` (v0.21)  
Remediation log: `SECURITY_REMEDIATION.md`

## Scope and method

This is an engineering security review and remediation of the PalmForge Android app, its Termux
helper script, the WhatsApp Cloud API relay and the GitHub Actions release workflow. It is not a
full penetration test, a device-level security audit or a review of third-party dependencies.

Method: source review of the security-relevant paths (approvals, permissions, shell risk, MCP,
messaging/relay, ZIP import, credential handling, release configuration and CI), targeted fixes
with regression tests, a full JVM unit-test run, a Node relay test run, release lint, debug and
R8-minified release builds, and bytecode/manifest inspection of the release APK. Live provider
credentials, a real Telegram bot, Meta WhatsApp webhooks, an MCP server, GitHub Actions secrets
and an Android device were not exercised locally.

## Summary of findings

Allowed status values: `FIXED AND TESTED`, `FIXED, MANUAL TEST REQUIRED`, `PARTIALLY FIXED`,
`NOT FIXED`, `NOT REPRODUCED`.

| # | Severity | Area | Status | Evidence |
|---|----------|------|--------|----------|
| 1 | P0 | Approval races and operation binding | `FIXED AND TESTED` | `ApprovalTest` (9 tests), concurrent double-approval test, full suite |
| 2 | P0 | Shell command risk analysis | `FIXED AND TESTED` | `PlatformTest.shellRiskHandlesSyntaxAndDangerousOptions`, `ShellRisk.kt` |
| 3 | P0 | Approval dialog completeness | `FIXED AND TESTED` | `ApprovalTest.riskExplanationsAreSpecificAndKeepFullTarget`, UI source review |
| 4 | P0 | WhatsApp relay authentication and validation | `FIXED AND TESTED` | `relay/whatsapp-relay.test.mjs` (9 Node tests) |
| 5 | P0 | Telegram/WhatsApp sender authorization | `FIXED AND TESTED` | `MessagingTest` (19 tests), `MessagingAccess` / `PairingRateLimiter` |
| 6 | P0 | MCP schema validation and authorization | `FIXED AND TESTED` | `McpTest` (13 tests), pre-call recheck in `MainActivity.kt` |
| 7 | P1 | ZIP import path traversal and bombs | `FIXED AND TESTED` | `ZipGuardTest` (6 tests including end-to-end `project.sh` test) |
| 8 | P1 | Credential exposure in logs, URLs and argv | `FIXED AND TESTED` | `CredentialTest` (3 tests), targeted source review |
| 9 | P1 | CI/release secret exposure and action pinning | `FIXED, MANUAL TEST REQUIRED` | Workflow source review + YAML parse; live Actions run pending |
| 10 | P1 | Android release hardening | `FIXED, MANUAL TEST REQUIRED` | `AndroidHardeningTest` (3 tests), local R8 release build/`aapt2`/`apksigner`; on-device smoke test pending |

## Final verification run

Commands run from the repository root with `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`:

- `./gradlew --offline --no-daemon --max-workers=2 testDebugUnitTest lintRelease assembleDebug assembleRelease`
  — **BUILD SUCCESSFUL**.
- JVM unit tests: **89 tests, 0 failures, 0 errors, 0 skipped** across 15 test classes.
- `node --test relay/whatsapp-relay.test.mjs` — **9 tests, 9 passed**.
- `bash -n app/src/main/assets/project.sh` — passed.
- Release lint: **0 errors, 2 warnings** (`OldTargetApi` for targetSdk 35; `ObsoleteSdkInt` for
  `mipmap-anydpi-v26` with minSdk 26), plus 2 Compose informational notices
  (`AutoboxingStateCreation`). `SdCardPath` is intentionally disabled because Termux's
  `RUN_COMMAND` contract uses a fixed bash path.
- Release APK inspection with `aapt2`/`apksigner` (unsigned local build, no signing environment
  configured): package `dev.aienv`, versionCode 22 / versionName 0.21, minSdk 26, targetSdk 35,
  no `debuggable` flag, `allowBackup=false`, `fullBackupContent` and `dataExtractionRules` set,
  `usesCleartextTraffic=false`, `networkSecurityConfig` set, only `MainActivity` explicitly
  exported in the source manifest, the three app receivers non-exported, R8-minified
  `classes.dex`, 1.6 MB release APK. `apksigner verify` reports the local artifact as unsigned, as
  expected without signing secrets; the CI signing path was not run locally.
- Diff/secret review: no credential literals or private keys were added to tracked files (the only
  matching test strings are deliberately fake redaction fixtures). Local ignored files
  `keystore.b64` and `palmforge-release.jks` exist in the working directory but are not tracked
  by Git and are covered by `.gitignore`; they must not be committed or shared.

## Detailed results

### 1. Approval race conditions and operation binding — `FIXED AND TESTED`

- **Original finding (P0):** `ChatModel` maintained a single mutable pending approval and a single
  global permission waiter. A second request could overwrite the first, a late approval could
  resume the wrong waiter, and the executed closure was not proven to match the request the user
  saw.
- **Root cause:** Mutable singleton approval state with no immutable request identity, no queue,
  no atomic claim and no binding between the displayed request and the executed action.
- **Changed files:** `app/src/main/java/dev/aienv/Approvals.kt` (new),
  `app/src/main/java/dev/aienv/MainActivity.kt`, `app/src/main/java/dev/aienv/Ui.kt`,
  `app/src/main/java/dev/aienv/Platform.kt`.
- **Implementation:** `ApprovalQueue` with synchronized `add`/`list`/`peek`/`decide`/`cancel`/
  `cancelSession`/`cancelAll`/`expireDue`, immutable UUID `PendingApproval` entries, 120-second
  TTL, bounded pending capacity (32) and consumed-ID memory (256). `PermissionRequest.bindingKey()`
  covers app, project, integration, tool, category, full target, risk and cwd. Each approval has
  its own action/waiter entry; `approvePending` consumes atomically, re-validates the binding,
  re-checks policy (a DENY wins), records audit, and only then completes its waiter or runs its
  action. Duplicate/replay decisions return `DUPLICATE`/`UNKNOWN`; expiry, cancellation and
  activity/process lifecycle handling are fail-closed.
- **Tests:** `ApprovalTest` (9 JVM tests): independent simultaneous approvals, approving A while B
  is pending, duplicate/replay rejection, reject-one-leaves-other, expiry cleanup, cancellation and
  session cleanup, exact command/cwd/target/session binding, 8-thread concurrent double approval
  executes exactly once, activity recreation retains the in-memory queue while process restart
  drops it safely, bounded pending capacity. All passed.
- **Remaining risk / manual test:** The queue is in memory by design; a process kill drops pending
  requests and waiters fail closed (the operation must be re-requested). UI behavior across real
  Android activity recreation/process death was not instrumented.

### 2. Shell command risk analysis — `FIXED AND TESTED`

- **Original finding (P0):** The shell risk classifier missed dangerous forms such as
  `find -delete/-exec`, destructive Git options, package-manager mutations, wrappers
  (`env`/`timeout`/`nice`/etc.), sensitive redirection targets, shell nesting and malformed syntax.
- **Root cause:** Pattern matching on a small set of command prefixes instead of parsing shell
  quoting, chaining, pipes, redirections and nested interpreters.
- **Changed files:** `app/src/main/java/dev/aienv/ShellRisk.kt` (new),
  `app/src/main/java/dev/aienv/Platform.kt`, `app/src/test/java/dev/aienv/PlatformTest.kt`.
- **Implementation:** Conservative lexer/parser for quotes, escapes, pipelines, `&&`/`||`/`;`,
  redirections, control structures, grouping, command/process substitution and here-docs. Unclosed
  quotes, substitution, control structure syntax and unknown syntax are HIGH. Recursive parsing of
  `-c` shells and wrapper commands; explicit dangerous option maps for `rm`, `find`, Git and
  package managers; sensitive/outside-cwd read/write target checks; unknown commands are MEDIUM.
  Legitimate read-only commands remain LOW.
- **Tests:** `PlatformTest.shellRiskHandlesSyntaxAndDangerousOptions` covers dangerous and
  legitimate commands, pipes/redirection/chaining, wrappers/nesting/substitution, malformed syntax
  and outside-cwd paths. Existing `PlatformTest` permission tests also pass.
- **Remaining risk / manual test:** Shell risk classification is approval UX, **not a sandbox**.
  Commands run through Termux with Termux's Android permissions; PRoot is not a security boundary.
  The parser is conservative and may misclassify unusual syntax; unknown or complex syntax is
  treated as high risk, and the approval always shows the exact command.

### 3. Approval dialog completeness — `FIXED AND TESTED`

- **Original finding (P0):** The dialog showed only a label (often truncated by `projectOp`) and
  did not show full command/arguments, cwd, affected resources or risk explanation, allowing
  trailing arguments to be hidden.
- **Root cause:** Label-only approval UI plus truncation in `projectOp`, and no risk explanation
  bound to the displayed request.
- **Changed files:** `app/src/main/java/dev/aienv/Ui.kt`,
  `app/src/main/java/dev/aienv/Approvals.kt`,
  `app/src/main/java/dev/aienv/MainActivity.kt`.
- **Implementation:** Scrollable approval dialog shows requester app/category/tool, session key,
  risk level and category-specific explanation, integration, cwd, complete label/command with
  selectable text, complete target/affected resources, and an expandable details section with
  request ID, project, tool, category, risk, cwd, full target, full label, timestamps and binding
  key. `projectOp` no longer truncates write/other arguments; the full argument is part of the
  bound target. "Always allow" only applies to the exact bound scope.
- **Tests:** `ApprovalTest.riskExplanationsAreSpecificAndKeepFullTarget` verifies specific
  explanations (Termux/not-a-sandbox, MCP untrusted, device installer, import overwrite) and full
  target binding, including `project.export` explanation in `ApprovalTest`. Passed.
- **Remaining risk / manual test:** Visual layout and scroll/expand behavior on a small screen
  were not instrumented; manual device inspection recommended.

### 4. WhatsApp relay authentication and validation — `FIXED AND TESTED`

- **Original finding (P0):** The relay accepted unsigned webhooks when `WHATSAPP_APP_SECRET` was
  unset, compared signatures non-constantly, accepted secrets in query strings, and lacked replay,
  body-size and payload validation.
- **Root cause:** Missing fail-closed check, hand-rolled comparison and missing input limits/auth
  transport.
- **Changed files:** `relay/whatsapp-relay.js`, `relay/whatsapp-relay.test.mjs` (new),
  `relay/wrangler.toml`, `docs/MESSAGING.md`, `app/src/main/java/dev/aienv/Messaging.kt`.
- **Implementation:** Webhook fails closed with `503` when `WHATSAPP_APP_SECRET` is missing; reads
  the exact raw request bytes; validates `X-Hub-Signature-256` HMAC-SHA256 with constant-time
  verification; requires `POST` + `application/json`; enforces a 1 MiB body limit, entry/change/
  message counts, sender/id/type formats and 4096-character text limit; rejects malformed JSON and
  invalid UTF-8; deduplicates message IDs in a bounded 10-minute seen set; rate-limits webhook and
  inbox requests; removes query-string secrets from `/inbox` and requires
  `Authorization: Bearer RELAY_SECRET`; constant-time verify-token check; no logging of secrets or
  message content.
- **Tests:** `node --test relay/whatsapp-relay.test.mjs` — 9/9 passed: valid raw-body signature,
  missing/wrong secret/signature and modified body rejected, missing app secret fail-closed,
  method/content-type/malformed/oversized payloads rejected, malformed shapes rejected, replay
  dedupe, inbox header auth and query-secret rejection, rate limiting, verify handshake.
- **Remaining risk / manual test:** Rate limits and replay dedupe live in a Worker isolate/KV and
  are best-effort rather than a strongly consistent global store; concurrent KV read-modify-write
  can race. Live Meta webhook delivery and real Cloudflare secrets were not tested.

### 5. Telegram and WhatsApp sender authorization — `FIXED AND TESTED`

- **Original finding (P0):** Authorization did not clearly bind to individual sender IDs, did not
  restrict sensitive operations to private chats, could treat group chat IDs as identity, lacked
  pairing rate limits/cooldowns, expiring one-time pairing codes and per-command revalidation.
- **Root cause:** Chat/peer checks were conflated with sender identity and applied inconsistently;
  pairing and command paths lacked consistent gates.
- **Changed files:** `app/src/main/java/dev/aienv/Messaging.kt`,
  `app/src/main/java/dev/aienv/MainActivity.kt`, `app/src/main/java/dev/aienv/Data.kt`,
  `app/src/test/java/dev/aienv/MessagingTest.kt`.
- **Implementation:** `IncomingMessage.chatType` populated by the Telegram parser; sender `from`
  required. `MessagingAccess` treats sender ID as identity, requires private chat for all
  commands/pairing (group/channel chat ID is never identity), `isAuthorized` requires
  `chatId == senderId` and allowlist membership, and sensitive commands
  (`/connect`, `/disconnect`, `/keys`, `/remember`, `/memory`, `/forget`, `/phone`,
  `/startopencode`, `/stopopencode`, `/rename`) are private-only. Sender authorization is
  rechecked before every command and callback. `PairingRateLimiter` adds per-sender/global
  sliding windows and cooldown; `pairCodeMatches` requires unused, unexpired, case-insensitive
  matching with expiry enforced in `Store.consumePairCode`. Relay polling sends the secret only in
  an `Authorization` header; `relayInboxUrl` requires HTTPS and rejects userinfo/query/fragment.
- **Tests:** `MessagingTest` (19 JVM tests) covers private sender identity, group chat ID never
  identity, paired sender still rejected in groups, sensitive commands private-only, Telegram chat
  type parsing and missing sender rejection, pairing rate limit/cooldown/global cap, pairing code
  expiry/reuse/wrong input, relay URL/header behavior and bot token redaction. All passed.
- **Remaining risk / manual test:** Live Telegram/WhatsApp interaction (including real group
  updates and callback taps) was not run. Telegram Bot API requires the bot token in the request
  URL path by design; error/audit sanitization redacts it but the token still necessarily travels
  to Telegram over HTTPS.

### 6. MCP schema validation and authorization — `FIXED AND TESTED`

- **Original finding (P0):** Tool input schema validation and authorization relied on remote
  `readOnlyHint`, did not detect schema/identity changes or recheck permission before the network
  call, and lacked stronger credential redaction and response/time limits.
- **Root cause:** Trusting server-supplied schema/risk metadata, no schema fingerprint/reauth
  flow, no pre-call revalidation, unbounded response reader and insufficient endpoint validation.
- **Changed files:** `app/src/main/java/dev/aienv/Mcp.kt`,
  `app/src/main/java/dev/aienv/MainActivity.kt`, `app/src/main/java/dev/aienv/McpUi.kt`,
  `app/src/main/java/dev/aienv/Data.kt`, `app/src/test/java/dev/aienv/McpTest.kt`.
- **Implementation:** Strict local schema validation (root must be object, malformed schemas fail
  closed, validates properties/required/items/additionalProperties/enum/nesting/depth/counts) and
  strict argument validation (missing/null/wrong type/unexpected properties, nested
  objects/arrays, enum, item limits). Local risk classification `localRisk(name, description)`
  ignores remote `readOnlyHint`. Endpoint validation requires HTTPS, rejects userinfo, fragments,
  whitespace and malformed URLs. Canonical JSON schema fingerprints and tool identity lists detect
  changed/renamed/added/removed tools; any change revokes permissions, disables the server and
  marks `reauth required`. Approval target includes canonical argument JSON. Immediately before
  the network call, `executeMcpTool` reloads the server (enabled + unchanged URL), tool schema
  fingerprint, app permission matrix and policy decision, and refuses on any change/revocation.
  Ambiguous tool names are refused. `McpAccess.allowed` fails closed with deny-wins conflicts.
  `McpLimits` enforces connect/read timeouts, 1 MiB response read limit and 12,000-character output
  cap; server errors are redacted and outputs are wrapped as untrusted.
- **Tests:** `McpTest` (13 JVM tests): malformed schemas, strict args/unexpected/bad nulls, local
  risk ignoring remote `readOnlyHint`, permission matrix defaults-deny/tool-overrides-server,
  identity/schema change requiring reauth, permission binding, endpoint rejection, response size
  limit and error redaction, untrusted output wrapper, safe ids/tool names, registry parsing and
  OpenCode config never storing tokens. All passed.
- **Remaining risk / manual test:** Schema validation is structural, not semantic; a malicious
  server can still offer dangerous tools, which is why local risk/approval and permission
  revocation exist. Live MCP server discovery/tool execution with real network timeouts was not
  tested. Tool output is treated as untrusted text, but an LLM may still be influenced by
  malicious output; user approval remains the boundary.

### 7. ZIP import hardening — `FIXED AND TESTED`

- **Original finding (P1):** `project.sh importzip` used `unzip -qo` directly into the project
  directory without validating paths, symlinks, entry sizes/counts, nesting or preventing
  overwrite.
- **Root cause:** Trusting archive contents and extracting in place with overwrite.
- **Changed files:** `app/src/main/java/dev/aienv/ZipGuard.kt` (new),
  `app/src/main/assets/project.sh`, `app/src/main/java/dev/aienv/MainActivity.kt`,
  `app/src/test/java/dev/aienv/ZipGuardTest.kt` (new).
- **Implementation:** Pure-JVM `ZipGuard` central-directory validator with configurable
  `ZipLimits` (2000 entries, 2 MB/entry, 12 MB total, compression ratio 100 above 64 KiB, depth
  20, name/segment limits). Rejects traversal, absolute/backslash/colon/control characters,
  `.git`, symlinks and special files, encryption, unsupported methods/ZIP64, duplicates
  (case-insensitive), file/directory conflicts, empty archives and oversized/bomb archives.
  `project.sh` independently validates via `unzip -Z -l` and `unzip -Z1`, extracts into an isolated
  staging directory, verifies the extracted tree contains only regular files/directories with all
  real paths inside staging and bounded counts/sizes, refuses overwrite of non-empty project
  folders without explicit `replace`, promotes atomically with directory swap preserving `.git`
  and restoring on failure, and cleans staging/archive via `trap`. Workspace import requires
  explicit approval when overwriting existing files, and sync requires explicit overwrite on
  local changes.
- **Tests:** `ZipGuardTest` (6 JVM tests): valid archive, traversal/absolute/invalid names
  (including `.git`, control chars, long names), duplicates/file-directory conflicts,
  symlink/special-file Unix modes, size/count/depth/bomb limits, and an end-to-end test running
  real `project.sh importzip` with bash/unzip (valid import, unauthorized overwrite refusal,
  authorized atomic replace preserving `.git`, traversal/symlink rejection with no escaped files
  and cleanup of staging/archive). All passed.
- **Remaining risk / manual test:** The end-to-end test ran on Linux; Android/Termux `unzip`
  versions may differ in metadata parsing and should be smoke-tested on-device. Archive extraction
  is limited to regular files/directories, but imported project files are still untrusted content
  that the user may later execute; approval/display remains relevant.

### 8. Credential handling — `FIXED AND TESTED`

- **Original finding (P1):** `redact()` covered only a few patterns, missing query parameters,
  headers, JSON fields, URL credentials and exception paths; credential exposure across provider,
  relay, Git, MCP, audit and exported artifacts needed review.
- **Root cause:** Narrow regex redaction and scattered logging/audit/error paths accepting raw
  URLs, headers or exception messages.
- **Changed files:** `app/src/main/java/dev/aienv/Platform.kt`,
  `app/src/main/java/dev/aienv/Provider.kt`, `app/src/main/java/dev/aienv/Data.kt`,
  `app/src/main/java/dev/aienv/MainActivity.kt`, `app/src/main/java/dev/aienv/Agent.kt`,
  `app/src/main/java/dev/aienv/OpenCode.kt`, `app/src/main/assets/project.sh`,
  `app/src/main/AndroidManifest.xml`, `app/src/main/res/xml/backup_rules.xml`,
  `app/src/main/res/xml/data_extraction_rules.xml`,
  `app/src/test/java/dev/aienv/CredentialTest.kt` (new).
- **Implementation:** Central `redact()` handles Authorization/Proxy-Authorization and
  Cookie/Set-Cookie headers, Bearer/Basic schemes, sensitive query params, JSON/assignment/form
  fields, URL userinfo, GitHub classic/fine-grained tokens, `sk-` keys, Telegram bot tokens, JWTs
  and PEM private keys, bounded to 500 characters. `validateProviderBase()` requires HTTPS/host
  and rejects userinfo/query/fragment/whitespace, enforced at `Provider` construction and every
  request (before any credential is sent); provider errors are redacted. `Store.audit()` centrally
  redacts all details. User-visible exception notices and Agent/OpenCode errors are redacted.
  `project.export` requires explicit approval with a secret-exposure explanation. `project.sh`
  uses mode 700 state dir, umask 077/chmod 600 archives, mode 700 staging, removes the Git askpass
  helper via exit trap, and rejects Git URLs with userinfo/query/fragment/whitespace. Backup is
  disabled (`allowBackup=false`) and all backup/device-transfer domains are excluded; credential
  vault remains Android Keystore AES-GCM with legacy plaintext migration/removal; provider keys
  and MCP tokens reach OpenCode/Git via stdin/environment, not argv or config values.
- **Tests:** `CredentialTest` (3 JVM tests): redaction of query params/JSON/headers/URL
  credentials/token shapes/JWTs/PEM with preservation and length bound;
  `Provider` and `validateProviderBase` rejection for bad schemes/credentials/query/fragment/
  whitespace without network; real `project.sh` rejection of embedded git credentials/query tokens
  and acceptance of clean HTTPS URLs. Existing `PlatformTest.secretsAreRedacted` also passes.
- **Remaining risk / manual test:** Redaction is pattern-based; an unrecognized secret format
  embedded in an arbitrary error message could still be displayed, so secrets should never be
  interpolated into error text in new code. Live provider key validation/migration on a real
  device was not tested. Ignored local files `keystore.b64` and `palmforge-release.jks` are not
  tracked but should be kept outside or removed from the repository working directory.

### 9. CI and release pipeline — `FIXED, MANUAL TEST REQUIRED`

- **Original finding (P1):** The workflow used mutable action tags, combined building/testing/
  signing in one job with signing secrets exposed to that job, and did not separate validation
  from signing or inspect artifacts.
- **Root cause:** Single-job workflow with tag-referenced actions and secrets available during
  untrusted build steps.
- **Changed files:** `.github/workflows/android-apk.yml`.
- **Implementation:** All third-party actions pinned to full commit SHAs with version comments;
  `persist-credentials: false`; explicit per-job minimal permissions (`contents: read`, and
  `contents: write` only in the release job) and timeouts; separate `validate` job (tests + debug
  APK, no secrets, runs on PR/push/dispatch) from `sign` job (only trusted `main`/`master`/version
  tag pushes; secrets scoped per step; PRs never receive signing secrets). Missing signing secrets
  on a version tag fail the job. Signing material decoded under `umask 077` to `$RUNNER_TEMP`,
  chmod 600, removed in an `always()` cleanup step; no secret values echoed or passed in argv.
  Release APK verified with `apksigner`, package/non-debuggable checked with `aapt2`, SHA-256
  generated and uploaded as an artifact; `release` job downloads the signed artifact and attaches
  APK + checksum to the GitHub release. Workflow YAML parsed successfully with PyYAML.
- **Tests / evidence:** YAML parse and full source review only in this environment. Local
  unsigned release build passed with R8/shrinking/lint.
- **Remaining risk / manual test:** The workflow has not been executed on GitHub Actions with
  repository secrets, and the signed release build path has not been run with a real keystore
  locally (the local artifact is intentionally unsigned). A dry-run on a branch/tag and a
  verified signed release are required before relying on it. Pinned SHAs correspond to the
  indicated action versions as reviewed; their upstream integrity was not independently audited.

### 10. Android release hardening — `FIXED, MANUAL TEST REQUIRED`

- **Original finding (P1):** Release lint was disabled (`checkReleaseBuilds = false`), R8/app
  shrinking disabled, cleartext not explicitly denied; manifest/backup/network/exported
  components and WebView/FileProvider needed review.
- **Root cause:** Deliberately skipped release checks for build speed and left release build
  unminified/unshrunk; network security config lacked a base deny.
- **Changed files:** `app/build.gradle.kts`, `app/proguard-rules.pro` (new),
  `app/src/main/res/xml/net.xml`, `app/src/main/AndroidManifest.xml`,
  `app/src/test/java/dev/aienv/AndroidHardeningTest.kt` (new), backup rules from Stage 5.
- **Implementation:** Release build enables `isMinifyEnabled=true`, `isShrinkResources=true`,
  `isDebuggable=false`, `isJniDebuggable=false`, uses
  `proguard-android-optimize.txt` + `proguard-rules.pro` (keeps `SourceFile`/`LineNumberTable`
  unobfuscated attributes only), and release lint (`checkReleaseBuilds=true`, `abortOnError=true`,
  `warningsAsErrors=false`), disabling only the intentional Termux `SdCardPath` warning. Network
  security config denies cleartext by default with system trust anchors and allows cleartext only
  to `127.0.0.1` with `includeSubdomains=false` for the local OpenCode server;
  `android:usesCleartextTraffic="false"` is explicit. Manifest source declares only
  `MainActivity` exported (launcher requirement); `TermuxResult`, `InstallResult` and
  `ServerExit` receivers are non-exported; no WebView and no app-declared FileProvider/provider.
  The mutable `PendingIntent` for Termux `RUN_COMMAND` is required by Termux's contract and
  targets non-exported receivers. The merged release manifest adds AndroidX's non-exported
  `androidx.startup.InitializationProvider` and `androidx.profileinstaller.ProfileInstallReceiver`
  guarded by the signature/privileged `android.permission.DUMP` permission. Backup remains
  disabled with full data-domain exclusions.
- **Tests / evidence:** `AndroidHardeningTest` (3 JVM tests) passed: Gradle release minify/shrink/
  non-debuggable/lint/env-only signing assertions, manifest exports/backup/cleartext/no WebView/
  no provider assertions, loopback-only network config and complete backup exclusion assertions.
  `lintRelease` 0 errors / 2 benign warnings; `assembleRelease` passed offline with R8 + resource
  shrinking; `aapt2` inspection confirmed merged manifest flags and no debuggable flag.
- **Remaining risk / manual test:** No instrumented or on-device runtime test of the R8-shrunk
  release build was performed; OpenCode/Termux/Compose flows and the signed release path need
  device/CI smoke testing. ProfileInstaller receiver is exported but permission-protected by
  Android's signature-level `DUMP`; keep that in mind if dependencies/config change. Non-blocking
  lint warnings (`OldTargetApi`, `ObsoleteSdkInt`) remain.

## Unfixed / residual findings and limitations

No open P0/P1 finding from the reviewed list was left unimplemented. The following are accepted
residual risks or verification gaps rather than unfixed code defects:

- **PRoot/Termux is not a sandbox.** Shell commands run with Termux's Android permissions and
  project helpers do not confine arbitrary commands. Approval prompts and shell risk labels are
  UX/authorization controls, not isolation. This is documented in the app explanation and must
  not be represented as sandboxing.
- **In-memory approvals.** Pending approvals do not survive process death; losing them is
  fail-closed. Concurrent or background process handling was unit-tested, not instrumented on a
  device.
- **Runtime/integration validation.** No live secrets, real bot/webhook/MCP server, real GitHub
  Actions run, signed release with a real keystore, or on-device release smoke test was executed.
  These are marked manual-test-required in findings 9 and 10.
- **Heuristic boundaries.** Shell risk parsing and secret redaction are pattern/structure based;
  they reduce accidental dangerous operations and obvious secret leaks but cannot guarantee
  detection of every obfuscated command or unrecognized secret format. Unknown shell syntax is
  classified conservatively and approvals remain exact-operation bound.
- **Relay consistency.** Cloudflare Worker rate limiting/dedupe is best-effort per isolate/KV,
  not a globally atomic store; a determined attacker with valid Meta signature could still race
  KV updates. Signature validation and fail-closed secret requirements are in place.
- **Third-party components.** Transitive AndroidX components add a non-exported startup provider
  and a `DUMP`-permission ProfileInstaller receiver; dependency updates could change the merged
  manifest and should be re-reviewed. CI action pins were reviewed by version comment/SHA but not
  independently provenance-audited.
- **Local workspace hygiene.** Ignored keystore files exist locally (`keystore.b64`,
  `palmforge-release.jks`) and are not tracked; they were not read or committed. Ensure they are
  removed or kept out of any shared workspace/archive.

## Manual test checklist before release

1. Run the GitHub Actions `validate` job on a PR and a branch; run `sign` on `main` with real
   signing secrets; verify artifact signatures/checksum and the release job on a test tag.
2. Install the signed R8-minified release APK on a device; smoke-test onboarding, chat/provider
   calls, OpenCode start/stop, Termux RUN_COMMAND results, approvals (full detail/expand/deny/
   expire/activity recreation), project import/ZIP/export, Git, MCP discovery/tool call, Telegram
   private/group behavior, WhatsApp relay polling, device screen and backup exclusion behavior.
3. Confirm exported/compatibility manifest after any dependency update (especially
   `androidx.profileinstaller`/`androidx.startup`).
4. Keep `docs/STATUS.md`, keystores and signing base64 out of version control and archives.
