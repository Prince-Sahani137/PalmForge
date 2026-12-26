package dev.aienv

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Saved records used to build the compact Project Resume section in Project Details. */
data class ProjectResume(
    val latestConversation: Conversation?,
    val lastActivity: Pair<Long, String>?,
    val recentOperations: List<RuntimeJob>,
    val latestBuildTestJob: RuntimeJob?,
    val unresolvedJobs: List<RuntimeJob>,
    val suggestedNextStep: String,
    val termuxAvailable: Boolean,
    val workspaceLinked: Boolean,
) {
    val hasHistory: Boolean
        get() = latestConversation != null || lastActivity != null || recentOperations.isNotEmpty()
}

sealed interface ResumeAction {
    data class OpenConversation(val conversationId: String) : ResumeAction
    data class NewChat(val projectId: String) : ResumeAction
}

/** Latest non-archived conversation that belongs to this project. */
fun selectLatestProjectConversation(conversations: List<Conversation>, projectId: String): Conversation? =
    conversations.filter { it.project == projectId && !it.archived }.maxByOrNull { it.updated }

/**
 * Builds Project Resume strictly from existing persisted records / known runtime facts.
 * Nothing here invents completed work or starts an operation.
 */
fun buildProjectResume(
    project: Project,
    conversations: List<Conversation>,
    audit: List<Pair<Long, String>>,
    jobs: List<RuntimeJob>,
    workspace: ProjectWorkspace?,
    termuxAvailable: Boolean = true,
): ProjectResume {
    val latest = selectLatestProjectConversation(conversations, project.id)
    val lastActivity = audit.firstOrNull()
    val recentOperations = jobs.take(4)
    val latestRun = jobs.firstOrNull { it.kind == "project.run" && isBuildOrTestCommand(jobCommand(it)) }
    val unresolved = jobs.filter { it.status == "failed" || it.status == "running" || it.status == "queued" || it.status == "interrupted" }.take(3)
    return ProjectResume(
        latestConversation = latest,
        lastActivity = lastActivity,
        recentOperations = recentOperations,
        latestBuildTestJob = latestRun,
        unresolvedJobs = unresolved,
        suggestedNextStep = suggestProjectNextStep(project, latest, lastActivity, unresolved, termuxAvailable),
        termuxAvailable = termuxAvailable,
        workspaceLinked = workspace != null && (workspace.sourceUri.isNotEmpty() || workspace.termuxPath.isNotEmpty()),
    )
}

/** Resume reuses an existing project chat, or opens a new chat bound to the project. */
fun projectResumeAction(resume: ProjectResume, projectId: String): ResumeAction =
    resume.latestConversation?.let { ResumeAction.OpenConversation(it.id) }
        ?: ResumeAction.NewChat(projectId)

fun jobOperationLabel(job: RuntimeJob): String = when {
    job.kind.startsWith("project.") -> job.kind.removePrefix("project.")
    job.kind.isNotBlank() -> job.kind
    else -> "operation"
}

fun jobStatusLabel(status: String): String = when (status) {
    "completed" -> "Completed"
    "succeeded" -> "Succeeded"
    "failed" -> "Failed"
    "running" -> "Running"
    "queued" -> "Queued"
    "cancelled" -> "Cancelled"
    "interrupted" -> "Interrupted"
    else -> status.replaceFirstChar { it.uppercase() }.ifBlank { "Unknown" }
}

/**
 * Recorded command for a run job. Newer finished run jobs store "cmd: <command>" on the first line;
 * legacy finished jobs only stored output, so they return blank rather than pretending output was a command.
 */
fun jobCommand(job: RuntimeJob): String {
    val first = job.detail.lineSequence().firstOrNull().orEmpty()
    return when {
        first.startsWith("cmd: ") -> first.removePrefix("cmd: ")
        job.status == "running" || job.status == "queued" -> first
        else -> ""
    }
}

/** Plain-language outcome that never treats a started/running job as a passed build or test. */
fun jobOutcomeNote(job: RuntimeJob): String = when (job.status) {
    "completed", "succeeded" -> "PalmForge recorded exit code 0 for this run."
    "failed" -> "PalmForge recorded this run as failed."
    "running" -> "Started, but no verified result has been recorded yet."
    "queued" -> "Queued; no result has been recorded yet."
    "cancelled" -> "Cancelled; no pass or fail result was recorded."
    "interrupted" -> "Interrupted when the app closed; no result was recorded."
    else -> "Status recorded as ${jobStatusLabel(job.status)}; the outcome is not verified."
}

/** Absolute local timestamp for saved activity records. */
fun resumeTimeLabel(time: Long): String =
    if (time <= 0L) "" else SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(time))

private val BUILD_TEST_WORDS = Regex(
    """(?i)(^|[^a-z0-9])(test|tests|pytest|unittest|jest|vitest|build|compile|compileall|assemble|gradle|mvn|make|cargo|ctest|lint|typecheck|check)([^a-z0-9]|$)"""
)

fun isBuildOrTestCommand(command: String): Boolean = BUILD_TEST_WORDS.containsMatchIn(command)

private fun suggestProjectNextStep(
    project: Project,
    latest: Conversation?,
    lastActivity: Pair<Long, String>?,
    unresolved: List<RuntimeJob>,
    termuxAvailable: Boolean,
): String {
    val failed = unresolved.firstOrNull { it.status == "failed" }
    if (failed != null) {
        return "Review the failed ${jobOperationLabel(failed)} operation and retry when ready."
    }
    val running = unresolved.firstOrNull { it.status == "running" || it.status == "queued" }
    if (running != null) {
        return "Wait for the running ${jobOperationLabel(running)} operation to finish."
    }
    val interrupted = unresolved.firstOrNull { it.status == "interrupted" }
    if (interrupted != null) {
        return "Review the interrupted ${jobOperationLabel(interrupted)} operation and retry when ready."
    }
    if (project.archived) return "This project is archived. Unarchive it before making changes."
    if (latest != null) {
        val title = latest.title.ifBlank { "the latest chat" }
        val resume = "Resume \"$title\" to continue where you left off."
        return if (termuxAvailable) resume else "$resume Termux is not installed, so project commands cannot run yet."
    }
    if (!termuxAvailable) return "Termux is not installed. Install it before running project commands."
    if (lastActivity != null) {
        return "Start a chat in this project to continue from the last recorded activity."
    }
    return "No project history yet. Start a new chat in this project."
}
