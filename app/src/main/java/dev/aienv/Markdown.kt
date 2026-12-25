package dev.aienv

/** The small part of Markdown that replies use, plus the agent's tool activity lines. */
sealed interface Block {
    data class Paragraph(val text: String) : Block
    data class Heading(val text: String) : Block
    data class Item(val marker: String, val text: String) : Block
    data class Code(val title: String, val code: String) : Block
    data class Table(val rows: List<List<String>>) : Block
    data class Tool(val name: String, val status: String, val detail: String) : Block
}

private val TOOL = Regex("^▸ (.+): (running|done|failed)$")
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
        val item = ITEM.find(line)
        val heading = HEADING.find(trimmed)
        when {
            tool != null -> {
                flush(); i++
                val detail = if (i < lines.size && lines[i].trim().startsWith("```")) fenced().second else ""
                out.add(Block.Tool(tool.groupValues[1], tool.groupValues[2], detail))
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
    return out
}
