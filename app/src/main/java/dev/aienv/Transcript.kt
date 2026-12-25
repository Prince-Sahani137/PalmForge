package dev.aienv

/** An OpenCode reply built up from its parts, in the order they first appear. */
class Transcript {
    private class Tool(val name: String) {
        var input = ""
        var output = ""
        var status = "running"
    }

    private val parts = LinkedHashMap<String, Any>()

    fun delta(key: String, more: String) {
        (parts.getOrPut(key) { StringBuilder() } as StringBuilder).append(more)
    }

    fun text(key: String, whole: String) { parts[key] = StringBuilder(whole) }

    private fun at(id: String, name: String = "tool") = parts.getOrPut("tool:$id") { Tool(name) } as Tool

    fun tool(id: String, name: String) { at(id, name) }
    fun input(id: String, input: String) { at(id).input = input }
    fun done(id: String, output: String) { at(id).apply { this.output = output; status = "done" } }
    fun failed(id: String, why: String) { at(id).apply { output = why; status = "failed" } }

    fun render(): String = parts.values.mapNotNull { part ->
        if (part is Tool) buildString {
            append("▸ ${part.name}: ${part.status}")
            val body = listOf(clip(part.input, 300), clipEnd(part.output, 800))
                .filter { it.isNotBlank() }.joinToString("\n")
            if (body.isNotEmpty()) append("\n").append(fence(body))
        } else part.toString().trim().ifEmpty { null }
    }.joinToString("\n\n")
}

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
