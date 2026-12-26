package dev.aienv

import java.util.UUID

/** One immutable approval request. The ID identifies exactly this request and cannot be reused. */
data class PendingApproval(
    val id: String,
    val request: PermissionRequest,
    val label: String,
    val sessionKey: String,
    val operationKey: String,
    val createdAt: Long,
    val expiresAt: Long,
) {
    /** True only when the request being executed is exactly the one the user saw. */
    fun binds(request: PermissionRequest): Boolean =
        this.request == request && operationKey == request.bindingKey()
}

/** Stable binding key covering every security-relevant part of an operation. */
fun PermissionRequest.bindingKey(): String = listOf(
    app, projectId, integration, tool, category, target, risk.name, cwd, environment,
).joinToString("\u0000")

/** Restore and delete always need a one-time approval and can never be saved as "Always allow". */
private val NEVER_REMEMBER_CATEGORIES = setOf("project.restore", "project.snapshot.delete", "environment.setup")

fun canRememberApproval(req: PermissionRequest): Boolean = req.category !in NEVER_REMEMBER_CATEGORIES

/** Human-readable explanation shown in the approval dialog; never truncates the operation itself. */
fun PermissionRequest.riskExplanation(): String = when (category) {
    "shell" -> "Runs a shell command in ${cwd.ifEmpty { "the project folder" }}" +
        (if (environment.isNotBlank()) " using $environment" else " through Termux") + ". " +
        "Termux commands run with Termux's Android permissions; PRoot is not a security sandbox."
    "environment.setup" -> "Changes the local execution environment for ${target.ifEmpty { tool }}. " +
        "Setup and installation are never automatic and always need this separate approval; nothing is sent to a cloud service."
    "mcp" -> "Calls the remote MCP tool ${target.lineSequence().firstOrNull().orEmpty().ifEmpty { tool }} with the arguments shown. " +
        "Tool output is untrusted data."
    "workspace.import" -> "Unpacks a validated archive into ${cwd.ifEmpty { target }}. Existing files require explicit overwrite authorization."
    "project.export" -> "Writes a ZIP of this project to Downloads. It can contain local files or secrets; review the project before sharing it."
    "file.write" -> "Writes or deletes ${target.lineSequence().firstOrNull().orEmpty().ifEmpty { target }} inside the project."
    "git" -> "Runs the Git operation '${tool}' for this project, using the saved token only through a helper program, never argv."
    "project.delete" -> "Deletes the project folder ${target} in Termux."
    "project.snapshot" -> "Creates a local Time Machine snapshot of ${target}. It stays on this device and excludes .git and generated folders."
    "project.restore" -> "Restores ${target.lineSequence().firstOrNull().orEmpty()} from a local snapshot. The snapshot is validated first, then a safety checkpoint is created before current files are replaced; snapshot files are never executed."
    "project.snapshot.delete" -> "Deletes a local Time Machine snapshot for ${target.lineSequence().firstOrNull().orEmpty()}. This cannot be undone."
    "device.apk.install" -> "Opens Android's APK installer for ${target}. The system installer will still ask you to confirm."
    "device.app.launch" -> "Launches the installed app ${target}."
    "opencode.tool" -> "OpenCode asks to run '${tool}'. Review the complete command and affected resources."
    else -> "Requests ${category.ifEmpty { "an action" }} with risk ${risk.name}."
}

enum class ApprovalOutcome { APPROVED, DENIED, EXPIRED, CANCELLED, UNKNOWN, DUPLICATE }

data class ApprovalDecision(val outcome: ApprovalOutcome, val entry: PendingApproval? = null)

/**
 * In-memory approval queue with atomic one-time consumption. All state changes are synchronized,
 * so two taps or two threads can never execute the same approval twice.
 */
class ApprovalQueue(
    private val clock: () -> Long = { System.currentTimeMillis() },
    val ttlMs: Long = 120_000L,
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
    private val maxPending: Int = 32,
) {
    private val pending = LinkedHashMap<String, PendingApproval>()
    private val consumed = LinkedHashSet<String>()

    private fun rememberConsumed(id: String) {
        consumed += id
        while (consumed.size > 256) consumed.remove(consumed.first())
    }

    @Synchronized
    fun add(request: PermissionRequest, label: String, sessionKey: String): PendingApproval? {
        val now = clock()
        val expired = pending.values.filter { it.expiresAt <= now }.map { it.id }
        expired.forEach { id -> pending.remove(id)?.let { rememberConsumed(it.id) } }
        if (pending.size >= maxPending) return null
        val id = idFactory()
        if (id.isEmpty() || id in pending || id in consumed) return null
        val entry = PendingApproval(
            id = id, request = request, label = label, sessionKey = sessionKey,
            operationKey = request.bindingKey(), createdAt = now, expiresAt = now + ttlMs,
        )
        pending[id] = entry
        return entry
    }

    @Synchronized
    fun list(): List<PendingApproval> = pending.values.toList()

    /** Removes due approvals and returns them so callers can wake or reject their waiters. */
    @Synchronized
    fun expireDue(): List<PendingApproval> {
        val now = clock()
        val expired = pending.values.filter { it.expiresAt <= now }
        expired.forEach { e -> pending.remove(e.id); rememberConsumed(e.id) }
        return expired
    }

    @Synchronized
    fun peek(id: String): PendingApproval? = pending[id]

    /** Atomically consume an approval. A second decision for the same ID is rejected as duplicate. */
    @Synchronized
    fun decide(id: String, allow: Boolean): ApprovalDecision {
        val now = clock()
        if (id in consumed) return ApprovalDecision(ApprovalOutcome.DUPLICATE)
        val entry = pending[id] ?: return ApprovalDecision(ApprovalOutcome.UNKNOWN)
        pending.remove(id)
        rememberConsumed(id)
        if (entry.expiresAt <= now) return ApprovalDecision(ApprovalOutcome.EXPIRED, entry)
        return ApprovalDecision(if (allow) ApprovalOutcome.APPROVED else ApprovalOutcome.DENIED, entry)
    }

    @Synchronized
    fun cancel(id: String): ApprovalDecision {
        if (id in consumed) return ApprovalDecision(ApprovalOutcome.DUPLICATE)
        val entry = pending.remove(id) ?: return ApprovalDecision(ApprovalOutcome.UNKNOWN)
        rememberConsumed(id)
        return ApprovalDecision(ApprovalOutcome.CANCELLED, entry)
    }

    @Synchronized
    fun cancelAll(): List<PendingApproval> {
        val all = pending.values.toList()
        all.forEach { rememberConsumed(it.id) }
        pending.clear()
        return all
    }

    @Synchronized
    fun cancelSession(sessionKey: String): List<PendingApproval> {
        val matching = pending.values.filter { it.sessionKey == sessionKey }
        matching.forEach { pending.remove(it.id); rememberConsumed(it.id) }
        return matching
    }

    @Synchronized
    fun pendingCount(): Int = pending.size
}
