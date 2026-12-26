package dev.aienv

/** A project workspace. [slug] is its folder under ~/projects in Termux. */
data class Project(
    val id: String, val name: String, val slug: String,
    val description: String = "", val projectType: String = "blank",
    val workspaceKind: String = "termux", val directoryUri: String = "",
    val gitRepository: String = "", val status: String = "active",
    val created: Long = 0, val updated: Long = 0, val archived: Boolean = false,
) {
    val termuxPath: String get() = "~/projects/$slug"
}

/** How a project's files are reachable: a SAF source and/or a managed copy in Termux. */
data class ProjectWorkspace(
    val id: String, val projectId: String, val kind: String,
    val sourceUri: String = "", val termuxPath: String = "",
    val lastSync: Long = 0, val snapshot: String = "",
)

/** Project templates offered on creation. Names match project.sh's template operation. */
val PROJECT_TYPES = listOf("blank", "node", "web", "python")

data class OpResult(
    val project: String, val op: String, val arg: String, val ok: Boolean, val text: String,
    /** Selected execution environment and router facts for visibility in the result panel. */
    val target: String = "", val reason: String = "",
    val requiredTools: List<String> = emptyList(), val missingTools: List<String> = emptyList(),
    val resourceWarnings: List<String> = emptyList(),
)

/** Operations recorded in the project's activity log. */
val LOGGED = setOf("create", "clone", "commit", "run", "export", "delete", "write", "remove", "switch", "branch", "remote", "pull", "push")

/** A safe folder name that project.sh accepts; the suffix keeps two equal names apart. */
fun slugFor(name: String, now: Long): String {
    val base = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(32).trim('-')
    return base.ifEmpty { "project" } + "-" + now.toString(36).takeLast(4)
}

fun repoName(url: String): String = url.trim().trimEnd('/').substringAfterLast('/').removeSuffix(".git")
