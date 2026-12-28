package dev.aienv

/** An OpenCode reply built up from its parts, in the order they first appear. */
class Transcript(private val clock: () -> Long = System::currentTimeMillis) {
    private class Tool(val name: String) {
        var input = ""
        var output = ""
        var dropped = 0 // whole lines cut from a running command
        var status = "running"
    }

    private class Thought(val started: Long) {
        val text = StringBuilder()
        var done = false
        var millis: Long? = null
    }

    // The event reader and the shell output readers write from different threads.
    private val parts = LinkedHashMap<String, Any>()

    @Synchronized fun delta(key: String, more: String) {
        (parts.getOrPut(key) { StringBuilder() } as StringBuilder).append(more)
    }

    @Synchronized fun text(key: String, whole: String) { parts[key] = StringBuilder(whole) }

    private fun thoughtAt(key: String) = parts.getOrPut("think:$key") { Thought(clock()) } as Thought

    @Synchronized fun reasoning(key: String, more: String) { thoughtAt(key).text.append(more) }

    /** The full reasoning text. [millis] is how long it took, when the server says. */
    @Synchronized fun thought(key: String, whole: String, millis: Long? = null) {
        val live = "think:$key" in parts
        thoughtAt(key).apply {
            if (whole.isNotEmpty()) { text.clear(); text.append(whole) }
            done = true
            this.millis = millis ?: if (live) clock() - started else null
        }
    }

    private fun at(id: String, name: String = "tool") = parts.getOrPut("tool:$id") { Tool(name) } as Tool

    @Synchronized fun tool(id: String, name: String) { at(id, name) }
    @Synchronized fun input(id: String, input: String) { at(id).input = input }
    @Synchronized fun running(id: String) = (parts["tool:$id"] as? Tool)?.status == "running"

    /** Output of a command that is still running. Only the end is kept. */
    @Synchronized fun stream(id: String, chunk: String) {
        val t = at(id)
        if (t.status != "running") return
        val all = t.output + chunk
        val cut = (all.length - 4_000).coerceAtLeast(0)
        t.dropped += all.take(cut).count { it == '\n' }
        t.output = all.drop(cut)
    }

    @Synchronized fun done(id: String, output: String) { at(id).apply { this.output = output; dropped = 0; status = "done" } }
    @Synchronized fun failed(id: String, why: String) { at(id).apply { output = why; dropped = 0; status = "failed" } }

    @Synchronized fun render(): String = parts.values.mapNotNull { part ->
        when (part) {
            is Tool -> buildString {
                append("▸ ${part.name}: ${part.status}")
                val shell = part.name.removePrefix("↳ ") in setOf("shell", "bash")
                val input = if (shell && part.input.isNotEmpty()) "$ " + part.input else part.input
                val body = listOf(clip(input, 600), lastLines(plain(part.output).trimEnd(), part.dropped))
                    .filter { it.isNotBlank() }.joinToString("\n")
                if (body.isNotEmpty()) append("\n").append(fence(body))
            }
            is Thought -> if (part.text.isBlank()) null else {
                val took = part.millis?.let { " · " + "%.1f".format(java.util.Locale.US, it / 1000.0) + "s" }.orEmpty()
                (if (part.done) "◆ Thought$took" else "◆ Thinking") + "\n" + fence(clipEnd(part.text.toString().trim(), 4_000))
            }
            else -> part.toString().trim().ifEmpty { null }
        }
    }.joinToString("\n\n")
}

// Keeps the end of a command's output and counts what was left out.
private fun lastLines(s: String, dropped: Int): String {
    val lines = s.split('\n')
    val hidden = dropped + (lines.size - 40).coerceAtLeast(0)
    val body = clipEnd(lines.takeLast(40).joinToString("\n"), 4_000)
    return if (hidden > 0) "($hidden earlier lines)\n$body" else body
}

private val ANSI = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")
private fun plain(s: String) = s.replace(ANSI, "").replace("\r\n", "\n")

private val THOUGHT = Regex("(?m)^◆ (Thinking|Thought[^\n]*)\n```\n[\\s\\S]*?\n```\n*")

/** A reply without its thinking blocks, for sending back to a model. */
fun withoutThoughts(text: String) = text.replace(THOUGHT, "").trim()

data class Change(val file: String, val status: String, val added: Int, val removed: Int, val patch: String)

fun describeChanges(changes: List<Change>): String {
    if (changes.isEmpty()) return ""
    val shown = changes.take(5).joinToString("\n\n") {
        "${it.file} (${it.status}, +${it.added} −${it.removed})" +
            if (it.patch.isBlank()) "" else "\n" + fence(clip(it.patch, 1500))
    }
    val more = if (changes.size > 5) "\n\nand ${changes.size - 5} more files" else ""
    return "Files changed:\n\n$shown$more"
}

private fun clip(s: String, max: Int) = if (s.length <= max) s else s.take(max) + "\n…"
private fun clipEnd(s: String, max: Int) = if (s.length <= max) s else "…\n" + s.takeLast(max)

// The chat view treats ``` as a code fence, so content must not contain one.
private fun fence(s: String) = "```\n" + s.replace("```", "'''").trimEnd() + "\n```"
