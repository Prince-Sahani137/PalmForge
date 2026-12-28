package dev.aienv

/** The small part of Markdown that replies use, plus the agent's tool activity lines. */
sealed interface Block {
    data class Paragraph(val text: String) : Block
    data class Heading(val text: String) : Block
    data class Item(val marker: String, val text: String) : Block
    data class Code(val title: String, val code: String) : Block
    data class Table(val rows: List<List<String>>) : Block
    data class Tool(val name: String, val status: String, val detail: String) : Block
    data class Thought(val title: String, val text: String) : Block
    /** Steps in a row, shown under one summary line. */
    data class Activity(val steps: List<Block>) : Block {
        val running get() = steps.any { it.isRunning() }
        val summary: String get() {
            val commands = steps.count { it is Tool && it.name.removePrefix("↳ ") in setOf("shell", "bash") }
            val thoughts = steps.count { it is Thought }
            return listOf(commands to "command", thoughts to "thought", steps.size - commands - thoughts to "tool")
                .filter { it.first > 0 }.joinToString(", ") { (n, word) -> "$n $word" + if (n == 1) "" else "s" }
        }
    }
}

fun Block.isRunning() = (this is Block.Tool && status == "running") || (this is Block.Thought && title == "Thinking")

private fun group(blocks: List<Block>): List<Block> {
    val out = mutableListOf<Block>()
    val steps = mutableListOf<Block>()
    fun flush() {
        if (steps.size > 1) out.add(Block.Activity(steps.toList())) else out.addAll(steps)
        steps.clear()
    }
    for (b in blocks) if (b is Block.Tool || b is Block.Thought) steps.add(b) else { flush(); out.add(b) }
    flush()
    return out
}

/** The last [count] lines of [lines], saying how many came before them. */
fun tailLines(lines: List<String>, count: Int): String {
    val before = lines.firstOrNull()?.let { EARLIER.matchEntire(it) }?.groupValues?.get(1)?.toInt()
    val body = if (before == null) lines else lines.drop(1)
    val hidden = (before ?: 0) + (body.size - count).coerceAtLeast(0)
    val shown = body.takeLast(count)
    return (if (hidden > 0) listOf("($hidden earlier lines)") + shown else shown).joinToString("\n")
}

private val EARLIER = Regex("^\\((\\d+) earlier lines\\)$")
private val TOOL = Regex("^▸ (.+): (running|done|failed)$")
private val THINK = Regex("^◆ (Thinking|Thought.*)$")
private val ITEM = Regex("^\\s*([-*]|\\d+\\.)\\s+(.*)$")
private val HEADING = Regex("^#{1,6}\\s+(.*)$")
private val RULE = Regex("^\\|?[\\s:|-]*-[\\s:|-]*\\|?$")
private val CHANGED = Regex("^.+ \\(.*\\+\\d+ −\\d+\\)$") // from describeChanges

private fun cells(line: String) = line.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim() }

fun parseMarkdown(text: String): List<Block> {
    val lines = text.split('\n')
    val out = mutableListOf<Block>()
    val para = mutableListOf<String>()
    fun flush() {
        if (para.isNotEmpty()) out.add(Block.Paragraph(para.joinToString("\n")))
        para.clear()
    }
    var i = 0
    /** Reads a fenced block starting at [i]; an unfinished one (still streaming) runs to the end. */
    fun fenced(): Pair<String, String> {
        val language = lines[i].trim().removePrefix("```").trim()
        val body = mutableListOf<String>()
        i++
        while (i < lines.size && !lines[i].trim().startsWith("```")) body.add(lines[i++])
        i++
        return language to body.joinToString("\n").trimEnd()
    }
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        val tool = TOOL.find(trimmed)
        val think = THINK.find(trimmed)
        val item = ITEM.find(line)
        val heading = HEADING.find(trimmed)
        when {
            tool != null -> {
                flush(); i++
                val detail = if (i < lines.size && lines[i].trim().startsWith("```")) fenced().second else ""
                out.add(Block.Tool(tool.groupValues[1], tool.groupValues[2], detail))
            }
            think != null && i + 1 < lines.size && lines[i + 1].trim().startsWith("```") -> {
                flush(); i++
                out.add(Block.Thought(think.groupValues[1], fenced().second))
            }
            trimmed.startsWith("```") -> {
                val last = para.lastOrNull()?.trim()
                val changed = last?.takeIf { CHANGED.matches(it) }
                if (changed != null) para.removeAt(para.lastIndex)
                flush()
                val (language, code) = fenced()
                out.add(Block.Code(changed ?: language.ifEmpty { "Code" }, code))
            }
            trimmed.startsWith("|") && i + 1 < lines.size && RULE.matches(lines[i + 1].trim()) -> {
                flush()
                val rows = mutableListOf(cells(trimmed))
                i += 2
                while (i < lines.size && lines[i].trim().startsWith("|")) rows.add(cells(lines[i++]))
                out.add(Block.Table(rows))
            }
            heading != null -> { flush(); out.add(Block.Heading(heading.groupValues[1])); i++ }
            item != null -> {
                flush()
                val marker = item.groupValues[1]
                out.add(Block.Item(if (marker.endsWith(".")) marker else "•", item.groupValues[2]))
                i++
            }
            trimmed.isEmpty() -> { flush(); i++ }
            else -> { para.add(line); i++ }
        }
    }
    flush()
    return group(out)
}
