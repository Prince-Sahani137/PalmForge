package dev.aienv

/** How many OpenCode tasks may run at once. A phone has little memory, and each task makes its own model calls. */
const val MAX_AGENT_RUNS = 3

/** Which session started which, so a subagent's steps and approvals reach the chat that owns it. */
class SessionTree {
    private val parents = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** [parent] is "" for a session that has none. */
    fun link(child: String, parent: String) { if (child != parent) parents[child] = parent }

    fun knows(id: String) = parents.containsKey(id)

    fun root(id: String): String {
        var at = id
        val visited = HashSet<String>()
        while (visited.add(at)) at = parents[at]?.takeIf { it.isNotEmpty() } ?: break
        return at
    }

    /** [root] and every session started under it. */
    fun members(root: String): Set<String> = parents.keys.filterTo(linkedSetOf(root)) { root(it) == root }
}

/**
 * Why another chat may not start an OpenCode task now, or null if it may.
 * [running] is the number of other chats with a task. [keysChanged] means the server must restart first.
 */
fun agentBlocker(running: Int, serverReady: Boolean, keysChanged: Boolean): String? = when {
    running >= MAX_AGENT_RUNS -> "$MAX_AGENT_RUNS OpenCode tasks are already running. Wait for one to finish or stop it."
    running > 0 && !serverReady -> "OpenCode is not ready, and other chats still have tasks. Stop them, then send again."
    running > 0 && keysChanged -> "A provider key changed, so OpenCode must restart. Wait for the other tasks or stop them first."
    else -> null
}

/**
 * A task's error lines, each once. A provider that is short of credit for requests running side by side
 * says so for every request, so the line also says what to do.
 */
fun taskErrors(errors: List<String>): List<String> {
    val unique = errors.distinct()
    if (unique.none { "in-flight" in it }) return unique
    val advice = "Your provider holds credit for every request still running. " +
        "Wait for the other tasks to finish, then send again, or add credits, or choose a free model."
    return unique + advice
}

/** The folder of another project, next to the folder the server started in. */
fun siblingFolder(serverDirectory: String, folder: String): String =
    serverDirectory.trimEnd('/').substringBeforeLast('/') + "/" + folder
