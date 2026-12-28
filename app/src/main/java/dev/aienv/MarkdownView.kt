package dev.aienv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val INLINE = Regex("`([^`\n]+)`|\\*\\*([^*\n]+)\\*\\*")

@Composable
private fun rich(text: String): AnnotatedString {
    val codeBack = MaterialTheme.colorScheme.surfaceContainerHigh
    return buildAnnotatedString {
        var at = 0
        INLINE.findAll(text).forEach { m ->
            append(text.substring(at, m.range.first))
            val code = m.groups[1]?.value
            if (code != null) withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, background = codeBack)) { append(code) }
            else withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(m.groupValues[2]) }
            at = m.range.last + 1
        }
        append(text.substring(at))
    }
}

@Composable
fun Markdown(text: String) {
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
        parseMarkdown(text).forEach { block ->
            when (block) {
                is Block.Paragraph -> Text(rich(block.text))
                is Block.Heading -> Text(rich(block.text), style = MaterialTheme.typography.titleMedium)
                is Block.Item -> Row(Modifier.padding(start = 4.dp), Arrangement.spacedBy(8.dp)) {
                    Text(block.marker)
                    Text(rich(block.text), Modifier.weight(1f))
                }
                is Block.Code -> CodeBlock(block.title, block.code)
                is Block.Table -> TableBlock(block.rows)
                is Block.Tool -> ToolBlock(block)
                is Block.Thought -> ThoughtBlock(block)
                is Block.Activity -> ActivityBlock(block)
            }
        }
    }
}

@Composable
private fun CodeBlock(title: String, code: String) {
    val c = MaterialTheme.colorScheme
    val clipboard = LocalClipboardManager.current
    Column(Modifier.fillMaxWidth().clip(CardShape).background(c.surfaceContainerLowest).border(outline(), CardShape)) {
        Row(Modifier.fillMaxWidth().background(c.surfaceContainerLow).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), color = c.onSurfaceVariant, fontFamily = FontFamily.Monospace,
                fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextButton({ clipboard.setText(AnnotatedString(code)) }) {
                Symbol(R.drawable.ic_copy, null, 15, c.onSurfaceVariant)
                Spacer(Modifier.width(4.dp))
                Text("Copy code", color = c.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            }
        }
        Text(code, Modifier.horizontalScroll(rememberScrollState()).padding(12.dp),
            fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp, softWrap = false)
    }
}

@Composable
private fun TableBlock(rows: List<List<String>>) {
    val c = MaterialTheme.colorScheme
    val columns = rows.maxOf { it.size }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Columns share the width, but never get too narrow to read.
        val cell = maxOf(maxWidth / columns, 110.dp)
        Column(Modifier.clip(CardShape).border(outline(), CardShape).horizontalScroll(rememberScrollState())) {
            rows.forEachIndexed { r, row ->
                if (r > 0) HorizontalDivider(Modifier.width(cell * columns), color = c.outlineVariant)
                Row(Modifier.background(if (r == 0) c.surfaceContainerLow else c.surface)) {
                    repeat(columns) { i ->
                        Text(rich(row.getOrElse(i) { "" }), Modifier.width(cell).padding(12.dp, 8.dp),
                            color = if (r == 0) c.onSurfaceVariant else c.onSurface, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun ActivityBlock(activity: Block.Activity) {
    var open by rememberSaveable { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 4.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            if (activity.running) CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp)
            Text((if (open) "− " else "+ ") + activity.summary, color = c.onSurfaceVariant,
                fontFamily = FontFamily.Monospace, fontSize = 13.sp)
        }
        // Closed, only what is running now stays in view.
        val shown = if (open) activity.steps else activity.steps.filter { it.isRunning() }
        shown.forEach { step ->
            if (step is Block.Tool) ToolBlock(step) else if (step is Block.Thought) ThoughtBlock(step)
        }
    }
}

@Composable
private fun ThoughtBlock(thought: Block.Thought) {
    var open by rememberSaveable(thought.title, thought.text.take(100)) { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    val live = thought.title == "Thinking"
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 4.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            if (live) CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp)
            else Text(if (open) "−" else "+", color = c.tertiary, fontFamily = FontFamily.Monospace)
            Text(thought.title, color = c.tertiary, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
        }
        // While it is still thinking, the newest lines show without a tap.
        val shown = if (open) thought.text else if (live) thought.text.lines().takeLast(3).joinToString("\n") else ""
        if (shown.isNotEmpty()) Text(shown, color = c.onSurfaceVariant, fontSize = 12.sp, lineHeight = 18.sp)
    }
}

@Composable
private fun ToolBlock(tool: Block.Tool) {
    // Keyed by the first line only, so new output does not close an opened block.
    val first = tool.detail.substringBefore('\n')
    var open by rememberSaveable(tool.name, first) { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    val command = first.startsWith("$ ")
    val lines = tool.detail.lines()
    Panel {
        Row(Modifier.fillMaxWidth().clickable(enabled = tool.detail.isNotEmpty()) { open = !open },
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            when (tool.status) {
                "done" -> Symbol(R.drawable.ic_check, null, 16, successColor())
                "failed" -> Symbol(R.drawable.ic_shield, null, 16, c.error)
                else -> CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            }
            Text("${tool.name} ${tool.status}" + if (command || first.isEmpty()) "" else ": $first", Modifier.weight(1f),
                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (tool.detail.isNotEmpty()) Symbol(R.drawable.ic_chevron, if (open) "Hide details" else "Show details", 18, c.onSurfaceVariant)
        }
        if (command) {
            // A command is always visible, with the newest output under it.
            Text(first, color = c.onSurface, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp,
                maxLines = if (open) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis)
            val rest = lines.drop(1)
            if (rest.isNotEmpty()) Text(tailLines(rest, if (open) Int.MAX_VALUE else 8), color = c.onSurfaceVariant,
                fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp)
        } else if (open) Text(tool.detail, color = c.onSurfaceVariant, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp)
    }
}
