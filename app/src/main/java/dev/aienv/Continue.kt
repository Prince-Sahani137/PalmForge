package dev.aienv

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The saved conversation offered by the compact Continue row on the empty chat home screen. */
data class ContinueTarget(val conversation: Conversation, val projectName: String = "")

/**
 * Picks the most recently updated eligible saved conversation.
 * Archived chats are ignored; a project-specific new chat prefers that project's latest chat.
 * A missing project row never produces a placeholder name.
 */
fun selectContinueTarget(
    chats: List<Conversation>,
    projects: List<Project>,
    currentProjectId: String = "",
): ContinueTarget? {
    val eligible = chats.filter { !it.archived }
    val preferred = if (currentProjectId.isNotBlank()) {
        eligible.filter { it.project == currentProjectId }.maxByOrNull { it.updated }
    } else null
    val conversation = preferred ?: eligible.maxByOrNull { it.updated } ?: return null
    val projectName = conversation.project
        .takeIf { it.isNotBlank() }
        ?.let { id -> projects.firstOrNull { it.id == id }?.name?.takeIf { it.isNotBlank() } }
        .orEmpty()
    return ContinueTarget(conversation, projectName)
}

/** Show Continue only on an empty, idle home composer with no draft text and a real saved chat. */
fun shouldShowContinue(
    target: ContinueTarget?,
    hasMessages: Boolean,
    generating: Boolean,
    draft: String,
): Boolean = target != null && !hasMessages && !generating && draft.isEmpty()

/** Short, subtle last-active label for the Continue row. */
fun continueTimeLabel(updated: Long, now: Long = System.currentTimeMillis()): String {
    if (updated <= 0L) return ""
    val diff = (now - updated).coerceAtLeast(0L)
    return when {
        diff < 60_000L -> "just now"
        diff < 3_600_000L -> "${diff / 60_000L}m ago"
        diff < 86_400_000L -> "${diff / 3_600_000L}h ago"
        diff < 7 * 86_400_000L -> "${diff / 86_400_000L}d ago"
        else -> SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(updated))
    }
}
