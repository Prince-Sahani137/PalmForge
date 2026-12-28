package dev.aienv

import androidx.compose.runtime.mutableStateMapOf
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Risk of an operation. Higher risk needs explicit approval. */
enum class RiskLevel { LOW, MEDIUM, HIGH }

enum class PermissionDecision { ALLOW, DENY, ASK }

/** Who is asking. Chat, OpenCode, Telegram, WhatsApp and device operations share one engine. */
object AppId {
    const val CHAT = "chat"
    const val OPENCODE = "opencode"
    const val TELEGRAM = "telegram"
    const val WHATSAPP = "whatsapp"
    const val DEVICE = "device"
    val ALL = listOf(CHAT, OPENCODE, TELEGRAM, WHATSAPP, DEVICE)
}

/**
 * A permission question. Every field is part of the scope: an approval for reading project files
 * never matches a shell command because category, target and risk differ.
 */
data class PermissionRequest(
    val app: String,
    val projectId: String = "",
    val integration: String = "",
    val tool: String = "",
    val category: String = "",
    val target: String = "",
    val risk: RiskLevel = RiskLevel.MEDIUM,
    /** Working directory the operation will run in, when it is known. */
    val cwd: String = "",
    /** Locally selected execution environment, when it is known (for example TERMUX or DEBIAN_PROOT). */
    val environment: String = "",
)

data class PermissionPolicy(
    val id: Long = 0, val app: String, val projectId: String = "", val integration: String = "",
    val tool: String = "", val category: String = "", val target: String = "",
    val risk: String = "", val decision: String = "allow", val expires: Long = 0, val created: Long = 0,
) {
    fun describe(): String {
        val scope = buildList {
            add(app)
            if (category.isNotEmpty()) add(category)
            if (integration.isNotEmpty()) add(integration)
            if (tool.isNotEmpty()) add(tool)
            if (projectId.isNotEmpty()) add("project $projectId")
        }.joinToString(" · ")
        val until = if (expires > 0) " until " + java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(expires)) else ""
        return "$scope — ${target.lineSequence().first().take(80)}$until"
    }
}

/** Categories whose low-risk reads are allowed without asking. Anything that changes state asks. */
private val READ_ONLY = setOf("file.read", "project.read", "memory.read", "device.read", "opencode.status")

/**
 * Policy matching is pure so it can be tested on a plain JVM.
 * A matching DENY always wins; otherwise a matching ALLOW; otherwise low-risk reads pass and the rest ask.
 */
object PermissionRules {
    fun matches(policy: PermissionPolicy, req: PermissionRequest, now: Long): Boolean {
        if (policy.decision != "allow" && policy.decision != "deny") return false
        if (policy.expires != 0L && policy.expires <= now) return false
        fun dim(p: String, r: String) = p.isEmpty() || p == "*" || p == r
        if (!dim(policy.app, req.app)) return false
        if (!dim(policy.projectId, req.projectId)) return false
        if (!dim(policy.integration, req.integration)) return false
        if (!dim(policy.tool, req.tool)) return false
        if (!dim(policy.category, req.category)) return false
        if (policy.risk.isNotEmpty() && policy.risk != "*" && policy.risk != req.risk.name) return false
        val t = policy.target
        val targetOk = t.isEmpty() || t == "*" || t == req.target ||
            (req.category.startsWith("file.") && t.endsWith("/") && req.target.startsWith(t)) ||
            // Directory scope: "~/projects/foo" covers "~/projects/foo/a.txt".
            (req.category.startsWith("file.") && !t.contains('\n') && req.target.startsWith(t + "/"))
        return targetOk
    }

    fun evaluate(req: PermissionRequest, policies: List<PermissionPolicy>, now: Long = System.currentTimeMillis()): PermissionDecision {
        val matching = policies.filter { matches(it, req, now) }
        if (matching.any { it.decision == "deny" }) return PermissionDecision.DENY
        if (matching.any { it.decision == "allow" }) return PermissionDecision.ALLOW
        return if (req.risk == RiskLevel.LOW && req.category in READ_ONLY) PermissionDecision.ALLOW else PermissionDecision.ASK
    }
}

/** Shared permission store backed by SQLite. All modules ask this engine before sensitive work. */
class PermissionEngine(private val store: Store) {
    fun decide(req: PermissionRequest, now: Long = System.currentTimeMillis()): PermissionDecision =
        PermissionRules.evaluate(req, store.policies(), now)

    /** Remembers an approval. [expires] is epoch millis, 0 for no expiry. Restore/delete are never remembered. */
    fun allow(req: PermissionRequest, expires: Long = 0): Long {
        if (!canRememberApproval(req)) return 0
        return store.addPolicy(PermissionPolicy(
            app = req.app, projectId = req.projectId, integration = req.integration, tool = req.tool,
            category = req.category, target = req.target, risk = req.risk.name, decision = "allow", expires = expires))
    }

    fun deny(req: PermissionRequest, expires: Long = 0): Long =
        store.addPolicy(PermissionPolicy(
            app = req.app, projectId = req.projectId, integration = req.integration, tool = req.tool,
            category = req.category, target = req.target, risk = req.risk.name, decision = "deny", expires = expires))

    fun revoke(app: String = "", category: String = "") = store.revokePolicies(app, category)
    fun revokePolicy(id: Long) = store.deletePolicy(id)
    fun policies(): List<PermissionPolicy> = store.policies()
    fun record(req: PermissionRequest, decision: String) {
        store.logApproval(req, decision)
        store.audit(req.projectId, "approval.$decision", redact("${req.app} ${req.category} ${req.tool} ${req.target}"))
    }
}

/** Removes obvious secret values before writing to logs or the audit table. */
fun redact(text: String): String {
    var s = text
    // Authorization and Cookie headers often use a space-separated scheme or several cookies.
    s = s.replace(Regex("(?i)\\b(authorization|proxy-authorization)(\\s*[:=]\\s*)(?:(?:bearer|basic)\\s+)?[^\\s,;]+"), "$1$2[secret]")
    s = s.replace(Regex("(?i)\\b(cookie|set-cookie)\\s*:\\s*[^\\r\\n]+"), "$1: [secret]")
    s = s.replace(Regex("(?i)\\b(bearer|basic)\\s+[A-Za-z0-9._~+/=-]+"), "$1 [secret]")
    // Query strings, form fields, JSON keys and assignment-style logs.
    s = s.replace(Regex("(?i)([?&](?:token|access_token|refresh_token|id_token|key|api_key|apikey|secret|client_secret|password|passwd|sig|signature|auth|code)=)[^&#\\s]+"), "$1[secret]")
    s = s.replace(Regex("(?i)([\"']?(?:token|access_token|refresh_token|id_token|password|passwd|pwd|secret|client_secret|api[_-]?key|apikey|x-api-key|auth|signature|sig)[\"']?\\s*[:=]\\s*[\"']?)[^\"'\\s&,;}]+"), "$1[secret]")
    // URL credentials (both https and other schemes).
    s = s.replace(Regex("(?i)\\b(https?://)[^/@\\s]+@"), "$1[secret]@")
    // Common credential shapes.
    s = s.replace(Regex("gh[pousr]_[A-Za-z0-9]{20,}"), "[secret]")
    s = s.replace(Regex("github_pat_[A-Za-z0-9_]{20,}"), "[secret]")
    s = s.replace(Regex("sk-[A-Za-z0-9_-]{16,}"), "[secret]")
    s = s.replace(Regex("bot\\d+:[A-Za-z0-9_-]{10,}"), "bot[redacted]")
    s = s.replace(Regex("eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}"), "[jwt]")
    s = s.replace(Regex("(?s)-----BEGIN [A-Z ]*PRIVATE KEY-----.*?-----END [A-Z ]*PRIVATE KEY-----"), "[private key]")
    return s.take(500)
}

/** Validates a provider base URL before any request or credential is attached. Pure for JVM tests. */
fun validateProviderBase(base: String): String? {
    if (base.isEmpty() || base.length > 2048) return "Base URL is empty or too long."
    if (base != base.trim() || base.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7f }) {
        return "Base URL contains invalid characters."
    }
    val uri = runCatching { java.net.URI(base) }.getOrNull() ?: return "Invalid base URL."
    val https = uri.scheme.equals("https", ignoreCase = true)
    if (!https && !uri.scheme.equals("http", ignoreCase = true)) return "Base URL must start with https://"
    if (uri.host.isNullOrBlank()) return "Base URL must include a host."
    if (!https && uri.host != "127.0.0.1") return "Base URL must start with https:// (http is allowed only for 127.0.0.1)."
    if (uri.userInfo != null) return "Base URL must not contain a username or password."
    if (uri.query != null || uri.fragment != null) return "Base URL must not contain a query or fragment."
    return null
}

// ---- Jobs ----

data class RuntimeJob(
    val id: String, val kind: String, val title: String, val projectId: String,
    val status: String, val progress: Int, val detail: String, val created: Long, val updated: Long,
    /** Locally selected execution environment for this job, empty for legacy jobs. */
    val target: String = "",
)

/** Long-running operations get a persistent ID and survive an app restart as failed/interrupted records. */
class JobManager(private val store: Store) {
    private val counter = AtomicInteger(0)

    fun start(kind: String, title: String, projectId: String = "", detail: String = "", target: String = ""): RuntimeJob {
        val now = System.currentTimeMillis()
        val job = RuntimeJob("job-${now.toString(36)}-${counter.incrementAndGet()}", kind, title, projectId, JobLifecycle.RUNNING, 0, redact(detail), now, now, target)
        store.insertJob(job)
        return job
    }

    /** A job that is accepted but still waiting for capability checks or approval. It is not running yet. */
    fun enqueue(kind: String, title: String, projectId: String = "", detail: String = "", target: String = ""): RuntimeJob {
        val now = System.currentTimeMillis()
        val job = RuntimeJob("job-${now.toString(36)}-${counter.incrementAndGet()}", kind, title, projectId, JobLifecycle.QUEUED, 0, redact(detail), now, now, target)
        store.insertJob(job)
        return job
    }

    fun markRunning(id: String, target: String = "") = store.markJobRunning(id, target)
    fun setTarget(id: String, target: String) = store.setJobTarget(id, target)
    fun progress(id: String, progress: Int, detail: String = "") = store.updateJob(id, JobLifecycle.RUNNING, progress.coerceIn(0, 100), redact(detail))
    fun complete(id: String, detail: String = "") = store.updateJob(id, JobLifecycle.SUCCEEDED, 100, redact(detail))
    fun fail(id: String, detail: String = "") = store.updateJob(id, JobLifecycle.FAILED, 0, redact(detail))
    fun cancel(id: String, detail: String = "Cancelled by user") = store.updateJob(id, JobLifecycle.CANCELLED, 0, redact(detail))
    fun interruptRunning(): Int = store.interruptRunningJobs()
    fun all(limit: Int = 50): List<RuntimeJob> = store.jobs(limit)
}

// ---- Runtime supervisor ----

enum class RuntimeComponent(val label: String) {
    OPENCODE("OpenCode server"), LOCAL_MCP("Local MCP servers"), AGENT_JOBS("Background jobs"),
    TELEGRAM("Telegram gateway"), WHATSAPP("WhatsApp gateway"), MEMORY("Memory indexing"),
}

data class ComponentState(val state: String, val detail: String = "")

/** One place that knows what background parts of the app are running. */
object RuntimeSupervisor {
    private val components = mutableStateMapOf<RuntimeComponent, ComponentState>()

    @Synchronized
    fun set(component: RuntimeComponent, state: String, detail: String = "") {
        components[component] = ComponentState(state, detail)
    }

    @Synchronized
    fun get(component: RuntimeComponent): ComponentState = components[component] ?: ComponentState("Stopped")

    fun all(): List<Pair<RuntimeComponent, ComponentState>> =
        RuntimeComponent.entries.map { it to get(it) }
}
