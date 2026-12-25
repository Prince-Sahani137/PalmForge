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
            (t.endsWith("/") && req.target.startsWith(t)) ||
            // Directory scope: "~/projects/foo" covers "~/projects/foo/a.txt".
            (!t.contains('\n') && req.target.startsWith(t + "/"))
        return targetOk
    }

    fun evaluate(req: PermissionRequest, policies: List<PermissionPolicy>, now: Long = System.currentTimeMillis()): PermissionDecision {
        val matching = policies.filter { matches(it, req, now) }
        if (matching.any { it.decision == "deny" }) return PermissionDecision.DENY
        if (matching.any { it.decision == "allow" }) return PermissionDecision.ALLOW
        return if (req.risk == RiskLevel.LOW && req.category in READ_ONLY) PermissionDecision.ALLOW else PermissionDecision.ASK
    }
}

/** Shell risk classification. Read-only inspection is LOW; state changes are MEDIUM; dangerous ones are HIGH. */
object ShellRisk {
    private val HIGH_WORDS = setOf("sudo", "su", "doas", "mkfs", "dd", "fdisk", "parted", "shutdown", "reboot", "halt", "poweroff", "mount", "umount", "insmod", "rmmod")
    private val HIGH_CMD = setOf("pkg", "apt", "apt-get", "dpkg", "pip", "pip3", "npm", "pnpm", "yarn", "gem", "cargo", "go", "chmod", "chown", "chgrp", "kill", "pkill", "killall", "termux-setup-storage", "ssh", "scp", "rsync", "nc", "ncat", "socat", "termux-reload-settings")
    private val LOW_CMD = setOf("ls", "ll", "la", "cat", "head", "tail", "less", "more", "pwd", "wc", "grep", "egrep", "fgrep", "rg", "find", "which", "whereis", "type", "stat", "file", "du", "df", "ps", "top", "free", "uname", "whoami", "id", "date", "cal", "env", "printenv", "sort", "uniq", "cut", "tr", "diff", "cmp", "tree", "realpath", "dirname", "basename", "echo", "printf", "test", "true", "false", "sleep", "clear", "history", "node", "python", "python3", "java", "gradle", "git")
    private val MEDIUM_CMD = setOf("mkdir", "rmdir", "touch", "cp", "mv", "ln", "tee", "tar", "zip", "unzip", "gzip", "gunzip", "sed", "awk", "xargs", "find", "curl", "wget", "bash", "sh", "zsh", "exec", "source")

    /** Splits a command line into simple commands, keeping quoted text together. */
    private fun segments(command: String): List<List<String>> {
        val out = mutableListOf<List<String>>()
        val cur = mutableListOf<String>()
        val sb = StringBuilder()
        var quote: Char? = null
        var i = 0
        val s = command
        fun endWord() { if (sb.isNotEmpty()) { cur.add(sb.toString()); sb.clear() } }
        fun endCmd() { endWord(); if (cur.isNotEmpty()) out.add(cur.toList()); cur.clear() }
        while (i < s.length) {
            val c = s[i]
            if (quote != null) {
                if (c == quote) quote = null else sb.append(c)
                i++; continue
            }
            when {
                c == '\'' || c == '"' -> { quote = c; i++ }
                c == '\\' && i + 1 < s.length -> { sb.append(s[i + 1]); i += 2 }
                c == ';' -> { endCmd(); i++ }
                c == '&' && i + 1 < s.length && s[i + 1] == '&' -> { endCmd(); i += 2 }
                c == '|' && i + 1 < s.length && s[i + 1] == '|' -> { endCmd(); i += 2 }
                c == '|' -> { endCmd(); i++ }
                c == '&' && (i == 0 || s[i - 1] != '>') && (i + 1 >= s.length || s[i + 1] != '>') -> { endCmd(); i++ }
                c == '\n' -> { endCmd(); i++ }
                c == '>' || c == '<' -> { endWord(); i++; if (i < s.length && s[i] == '>') i++ }
                c.isWhitespace() -> { endWord(); i++ }
                else -> { sb.append(c); i++ }
            }
        }
        endCmd()
        return out
    }

    /** Substitution like $(...) or `...` can hide any command, so it is always HIGH. */
    private fun hasSubstitution(command: String) = command.contains("\$(") || command.contains('`') || command.contains("<(") || command.contains(">(")

    fun classify(command: String): RiskLevel {
        val command = command.trim()
        if (command.isEmpty()) return RiskLevel.LOW
        if (hasSubstitution(command)) return RiskLevel.HIGH
        var risk = RiskLevel.LOW
        val rawSegments = segments(command)
        for (words in rawSegments) {
            // Skip leading VAR=value assignments.
            val w = words.dropWhile { Regex("^[A-Za-z_][A-Za-z0-9_]*=").containsMatchIn(it) }
            if (w.isEmpty()) continue
            val cmd = w[0].substringAfterLast('/')
            val text = words.joinToString(" ")
            // Classic dangerous patterns.
            if (cmd == "rm" && w.any { it == "-rf" || it == "-fr" || it == "-r" || it == "--recursive" || it == "-R" }) return RiskLevel.HIGH
            if (cmd == "rm" && w.any { it == "/" || it == "~" || it == "\$HOME" || it.endsWith("/*") }) return RiskLevel.HIGH
            if ((cmd == "curl" || cmd == "wget") && rawSegments.any { it.firstOrNull()?.substringAfterLast('/') in setOf("sh", "bash", "zsh") }) return RiskLevel.HIGH
            if (cmd in HIGH_WORDS) return RiskLevel.HIGH
            if (cmd in HIGH_CMD) {
                // Version checks are harmless; package installs and permission changes are not.
                val harmless = w.size > 1 && w[1] in setOf("--version", "-v", "-V", "version", "--help", "-h")
                if (!harmless) {
                    if (cmd == "npm" && w.getOrNull(1) in setOf("ls", "list", "outdated", "view", "audit", "run")) { risk = maxRisk(risk, RiskLevel.MEDIUM) }
                    else if (cmd == "pip" || cmd == "pip3" || cmd == "npm" || cmd == "pkg" || cmd == "apt" || cmd == "apt-get") return RiskLevel.HIGH
                    else risk = maxRisk(risk, RiskLevel.MEDIUM)
                }
            }
            if (cmd == "git") {
                val sub = w.getOrNull(1) ?: ""
                risk = maxRisk(risk, when (sub) {
                    in setOf("status", "diff", "log", "branch", "show", "rev-parse", "remote", "ls-files", "blame", "grep", "tag") -> RiskLevel.LOW
                    in setOf("push", "reset", "clean", "rebase", "config", "filter-branch", "update-ref") -> if (sub == "push") RiskLevel.HIGH else RiskLevel.MEDIUM
                    else -> RiskLevel.MEDIUM
                })
            }
            if (text.contains(" >") || text.contains(">>")) risk = maxRisk(risk, RiskLevel.MEDIUM)
            if (cmd in LOW_CMD) {
                // node/python/gradle/java can execute arbitrary project code.
                val harmless = w.size > 1 && w[1] in setOf("--version", "-v", "-V", "--help", "-h")
                if (cmd in setOf("node", "python", "python3", "gradle", "java") && w.size > 1 && !harmless) risk = maxRisk(risk, RiskLevel.MEDIUM)
            } else if (cmd in MEDIUM_CMD) risk = maxRisk(risk, RiskLevel.MEDIUM)
            else if (cmd !in HIGH_CMD && cmd !in HIGH_WORDS) risk = maxRisk(risk, RiskLevel.MEDIUM)
        }
        return risk
    }

    private fun maxRisk(a: RiskLevel, b: RiskLevel) = if (b.ordinal > a.ordinal) b else a
}

/** Shared permission store backed by SQLite. All modules ask this engine before sensitive work. */
class PermissionEngine(private val store: Store) {
    fun decide(req: PermissionRequest, now: Long = System.currentTimeMillis()): PermissionDecision =
        PermissionRules.evaluate(req, store.policies(), now)

    /** Remembers an approval. [expires] is epoch millis, 0 for no expiry. */
    fun allow(req: PermissionRequest, expires: Long = 0): Long =
        store.addPolicy(PermissionPolicy(
            app = req.app, projectId = req.projectId, integration = req.integration, tool = req.tool,
            category = req.category, target = req.target, risk = req.risk.name, decision = "allow", expires = expires))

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
    s = s.replace(Regex("(?i)(token|password|passwd|secret|api[_-]?key|authorization)\\s*[=:]\\s*(?:bearer\\s+)?\\S+"), "$1=[secret]")
    s = s.replace(Regex("(?i)bearer\\s+[A-Za-z0-9._-]+"), "Bearer [secret]")
    s = s.replace(Regex("gh[pousr]_[A-Za-z0-9]{20,}"), "[secret]")
    s = s.replace(Regex("bot\\d+:[A-Za-z0-9_-]{10,}"), "bot[redacted]")
    s = s.replace(Regex("https://[^/@\\s]+:[^/@\\s]+@"), "https://[secret]@")
    return s.take(500)
}

// ---- Jobs ----

data class RuntimeJob(
    val id: String, val kind: String, val title: String, val projectId: String,
    val status: String, val progress: Int, val detail: String, val created: Long, val updated: Long,
)

/** Long-running operations get a persistent ID and survive an app restart as failed/interrupted records. */
class JobManager(private val store: Store) {
    private val counter = AtomicInteger(0)

    fun start(kind: String, title: String, projectId: String = "", detail: String = ""): RuntimeJob {
        val now = System.currentTimeMillis()
        val job = RuntimeJob("job-${now.toString(36)}-${counter.incrementAndGet()}", kind, title, projectId, "running", 0, redact(detail), now, now)
        store.insertJob(job)
        return job
    }

    fun progress(id: String, progress: Int, detail: String = "") = store.updateJob(id, "running", progress.coerceIn(0, 100), redact(detail))
    fun complete(id: String, detail: String = "") = store.updateJob(id, "completed", 100, redact(detail))
    fun fail(id: String, detail: String = "") = store.updateJob(id, "failed", 0, redact(detail))
    fun cancel(id: String, detail: String = "Cancelled by user") = store.updateJob(id, "cancelled", 0, detail)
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
