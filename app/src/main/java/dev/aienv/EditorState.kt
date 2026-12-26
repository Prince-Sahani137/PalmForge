package dev.aienv

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.util.Base64

/** Where an editor tab reads and writes its file. SAF trees and Termux copies are never mixed. */
enum class EditorSourceKind { TERMUX, SAF }

data class EditorSnapshot(val text: String, val selectionStart: Int, val selectionEnd: Int)

data class EditorTab(
    val id: String,
    val projectId: String,
    val source: EditorSourceKind,
    val treeUri: String = "",
    val path: String,
    val language: EditorLanguage,
    val value: TextFieldValue = TextFieldValue(""),
    val savedText: String = "",
    val originalSha: String = "",
    val originalModified: Long = 0,
    val encoding: TextEncoding = TextEncoding.UTF8,
    val eol: String = "\n",
    val writable: Boolean = true,
    val isNew: Boolean = false,
    val loading: Boolean = true,
    val error: String = "",
    val conflict: String = "",
    val externalChange: String = "",
    val saving: Boolean = false,
    val undoStack: List<EditorSnapshot> = emptyList(),
    val redoStack: List<EditorSnapshot> = emptyList(),
    val lastEditAt: Long = 0,
    val status: String = "",
    val scrollX: Int = 0,
    val scrollY: Int = 0,
) {
    val dirty: Boolean get() = !loading && error.isEmpty() && (isNew || value.text != savedText)
    val title: String get() = path.substringAfterLast('/')
    val directory: String get() = path.substringBeforeLast('/', "")
    val editable: Boolean get() = !loading && error.isEmpty()
}

data class RecentEditorFile(
    val projectId: String, val source: EditorSourceKind, val treeUri: String, val path: String, val openedAt: Long,
)

/** Structured metadata returned by project.sh editor operations. */
data class EditorStat(val size: Long, val modified: Long, val sha: String)

data class TermuxFileResult(val stat: EditorStat, val bytes: ByteArray)

fun parseEditorStat(text: String): EditorStat? {
    var size = -1L
    var modified = -1L
    var sha = ""
    for (line in text.lineSequence()) {
        val parts = line.split('\t')
        when (parts.firstOrNull()) {
            "PF_SIZE" -> size = parts.getOrNull(1)?.toLongOrNull() ?: -1L
            "PF_MTIME" -> modified = parts.getOrNull(1)?.toLongOrNull() ?: -1L
            "PF_SHA" -> sha = parts.getOrNull(1).orEmpty()
        }
    }
    if (size < 0 || modified < 0 || !Regex("^[0-9a-f]{64}$").matches(sha)) return null
    return EditorStat(size, modified, sha)
}

/** Parses `efile-read` output. A malformed or truncated base64 payload returns null. */
fun parseTermuxFileResult(text: String): TermuxFileResult? {
    if (!text.lineSequence().any { it == "PF_EDITOR_FILE" }) return null
    val stat = parseEditorStat(text) ?: return null
    val payload = text.lineSequence().firstOrNull { it.startsWith("PF_B64\t") }?.removePrefix("PF_B64\t") ?: ""
    val bytes = runCatching { Base64.getDecoder().decode(payload) }.getOrNull() ?: return null
    if (bytes.size.toLong() != stat.size) return null
    return TermuxFileResult(stat, bytes)
}

fun encodeBase64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

fun editorWriteArg(path: String, expectedSha: String, mode: String): String = "$path\n$expectedSha\n$mode"

/** Applies one text edit to a tab, preserving a bounded undo history with short typing-burst coalescing. */
fun EditorTab.editValue(newValue: TextFieldValue, now: Long, userTyping: Boolean = true): EditorTab {
    if (newValue.text == value.text && newValue.selection == value.selection) return this
    val old = EditorSnapshot(value.text, value.selection.start, value.selection.end)
    val singleTyping = userTyping && newValue.text.length == value.text.length + 1 &&
        newValue.selection.collapsed && value.selection.collapsed && newValue.selection.start == value.selection.start + 1
    val coalesce = singleTyping && now - lastEditAt in 0..700 && newValue.text[newValue.selection.start - 1] != '\n' && undoStack.isNotEmpty()
    val undo = when {
        coalesce -> undoStack
        undoStack.lastOrNull()?.text == old.text -> undoStack
        else -> (undoStack + old).takeLast(MAX_UNDO_STEPS)
    }
    return copy(
        value = newValue, undoStack = undo, redoStack = emptyList(), lastEditAt = now,
        conflict = if (newValue.text == savedText && !isNew) conflict else conflict,
    )
}

fun EditorTab.undo(): EditorTab {
    val prev = undoStack.lastOrNull() ?: return this
    val current = EditorSnapshot(value.text, value.selection.start, value.selection.end)
    return copy(
        value = TextFieldValue(prev.text, TextRange(prev.selectionStart.coerceIn(0, prev.text.length), prev.selectionEnd.coerceIn(0, prev.text.length))),
        undoStack = undoStack.dropLast(1), redoStack = (redoStack + current).takeLast(MAX_UNDO_STEPS), lastEditAt = 0,
    )
}

fun EditorTab.redo(): EditorTab {
    val next = redoStack.lastOrNull() ?: return this
    val current = EditorSnapshot(value.text, value.selection.start, value.selection.end)
    return copy(
        value = TextFieldValue(next.text, TextRange(next.selectionStart.coerceIn(0, next.text.length), next.selectionEnd.coerceIn(0, next.text.length))),
        undoStack = (undoStack + current).takeLast(MAX_UNDO_STEPS), redoStack = redoStack.dropLast(1), lastEditAt = 0,
    )
}

/** Default selection after replacing all matches or discarding changes. */
fun TextFieldValue.atStart(): TextFieldValue = copy(selection = TextRange(0))
