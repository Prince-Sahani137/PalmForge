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
| 3 | P0 | Approval UI | The dialog showed only a label (often truncated to 120 chars in `projectOp`) and did not show full command, cwd, target resources or risk explanation; an approval could hide trailing dangerous arguments. | Show complete command/args, cwd, exact target/resources, requester/session, risk reason; expandable details. | PLANNED (Stage 4) |
| 4 | P0 | WhatsApp relay | Relay accepted unsigned webhooks when `WHATSAPP_APP_SECRET` was unset, compared signatures non-constantly, accepted secrets in query strings, and lacked replay/body-size validation. | Fail closed without app secret, raw-body HMAC-SHA256 constant-time verification, replay protection, limits, auth headers, validation and tests. | PLANNED (Stage 2) |
| 5 | P0 | Telegram/WhatsApp auth | Pairing/authorization needs per-sender IDs, private-chat restrictions for sensitive commands, expiring single-use pairing challenges and per-command revalidation. | Explicit sender authorization, private-chat gate, rate limits/cooldowns, expiry and revalidation on every sensitive command with tests. | PLANNED (Stage 2) |
| 6 | P0 | MCP | Tool schema validation and authorization relied on remote `readOnlyHint` and did not detect schema/identity changes or recheck permission before the network call; audit/logging needed stronger credential redaction and response/time limits. | Strict local schema validator, fail-closed risk classification, permission bound to server+tool, schema fingerprint change forces reauth, pre-call recheck, URL/size/timeout/output handling and tests. | PLANNED (Stage 3) |
| 7 | P1 | ZIP/import | `project.sh importzip` used `unzip -qo` directly into the project directory without validating paths, symlinks, entry sizes/counts, nesting, or preventing overwrite. | Validate every entry, block traversal/absolute/symlink/duplicates/oversized/bombs, stage in isolated dir, check final paths, atomic promotion, cleanup and archive tests. | PLANNED (Stage 4) |
| 8 | P1 | Credentials | `redact()` covers a few patterns but not all query parameters, headers, JSON fields, URL credentials or exception paths; audit/log review across providers, relay, Git and MCP needed. | Central redaction for query/URL/header/token forms, no secrets in argv/logs/audit/exception text, tests. | PLANNED (Stage 5) |
| 9 | P1 | CI/release | Workflow used mutable action tags, combined build/test/signing in one job with signing secrets exposed to that job, and did not explicitly separate validation from signing or inspect artifacts. | Pin third-party actions to commit SHAs, least-privilege permissions, separate validation and signing jobs, signing only on trusted refs, artifact checks, no secret output. | PLANNED (Stage 5) |
| 10 | P1 | Android hardening | Release config had `lint { checkReleaseBuilds = false }`; manifest/backup/network security/exported components and WebView/FileProvider hardening need review. | Review R8/lint/manifest/backup/network config/exports/WebView/FileProvider, enable safe hardening without breaking OpenCode/Termux, document changes. | PLANNED (Stage 6) |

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
