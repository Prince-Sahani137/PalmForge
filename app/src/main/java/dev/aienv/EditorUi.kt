@file:OptIn(ExperimentalLayoutApi::class)

package dev.aienv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class EditorPalette(
    val keyword: Color, val string: Color, val comment: Color, val number: Color,
    val typeColor: Color, val function: Color, val tag: Color, val attribute: Color,
    val property: Color, val constant: Color, val operator: Color,
    val heading: Color, val link: Color, val code: Color, val list: Color,
)

@Composable
private fun editorPalette(): EditorPalette {
    val dark = isSystemInDarkTheme()
    return remember(dark) {
        if (dark) EditorPalette(
            keyword = Color(0xFFC4B5FD), string = Color(0xFF86EFAC), comment = Color(0xFF9CA3AF),
            number = Color(0xFFFCD34D), typeColor = Color(0xFF93C5FD), function = Color(0xFF5EEAD4),
            tag = Color(0xFFFDA4AF), attribute = Color(0xFFC4B5FD), property = Color(0xFF7DD3FC),
            constant = Color(0xFFFDBA74), operator = Color(0xFFCBD5E1), heading = Color(0xFF93C5FD),
            link = Color(0xFF60A5FA), code = Color(0xFF6EE7B7), list = Color(0xFFFCD34D),
        ) else EditorPalette(
            keyword = Color(0xFF6D28D9), string = Color(0xFF047857), comment = Color(0xFF6B7280),
            number = Color(0xFFB45309), typeColor = Color(0xFF1D4ED8), function = Color(0xFF0F766E),
            tag = Color(0xFFBE123C), attribute = Color(0xFF7C3AED), property = Color(0xFF0369A1),
            constant = Color(0xFFC2410C), operator = Color(0xFF475569), heading = Color(0xFF1D4ED8),
            link = Color(0xFF2563EB), code = Color(0xFF047857), list = Color(0xFFB45309),
        )
    }
}

private fun EditorPalette.style(type: TokenType): SpanStyle = when (type) {
    TokenType.KEYWORD -> SpanStyle(color = keyword, fontWeight = FontWeight.Medium)
    TokenType.STRING -> SpanStyle(color = string)
    TokenType.COMMENT -> SpanStyle(color = comment, fontStyle = FontStyle.Italic)
    TokenType.NUMBER -> SpanStyle(color = number)
    TokenType.TYPE -> SpanStyle(color = typeColor)
    TokenType.FUNCTION -> SpanStyle(color = function)
    TokenType.TAG -> SpanStyle(color = tag)
    TokenType.ATTRIBUTE -> SpanStyle(color = attribute)
    TokenType.PROPERTY -> SpanStyle(color = property)
    TokenType.CONSTANT -> SpanStyle(color = constant)
    TokenType.OPERATOR -> SpanStyle(color = operator)
    TokenType.HEADING -> SpanStyle(color = heading, fontWeight = FontWeight.Bold)
    TokenType.LINK -> SpanStyle(color = link)
    TokenType.CODE -> SpanStyle(color = code)
    TokenType.LIST -> SpanStyle(color = list)
    TokenType.PLAIN -> SpanStyle()
}

/** Builds styled text from lexer spans. Spans outside the text are clipped; nothing can crash typing. */
private fun highlighted(text: String, spans: List<TokenSpan>, palette: EditorPalette, brackets: Pair<Int, Int>?, bracketColor: Color): AnnotatedString =
    buildAnnotatedString {
        append(text)
        for (s in spans) {
            val a = s.start.coerceIn(0, text.length)
            val b = s.end.coerceIn(0, text.length)
            if (b > a) addStyle(palette.style(s.type), a, b)
        }
        if (brackets != null) {
            val style = SpanStyle(background = bracketColor, fontWeight = FontWeight.Bold)
            for (i in listOf(brackets.first, brackets.second)) {
                if (i in text.indices) addStyle(style, i, i + 1)
            }
        }
    }

private class EditorHighlightTransformation(
    private val spans: List<TokenSpan>, private val palette: EditorPalette,
    private val brackets: Pair<Int, Int>?, private val bracketColor: Color, private val textChanged: Boolean,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText =
        TransformedText(highlighted(text.text, spans, palette, brackets, bracketColor), OffsetMapping.Identity)
}

/** Adjusts spans after a local edit so large files keep approximate colours while re-lexing runs in the background. */
internal fun shiftTokenSpans(oldText: String, newText: String, spans: List<TokenSpan>): List<TokenSpan> {
    if (oldText == newText) return spans
    var prefix = 0
    val maxPrefix = minOf(oldText.length, newText.length)
    while (prefix < maxPrefix && oldText[prefix] == newText[prefix]) prefix++
    var suffix = 0
    while (suffix < maxPrefix - prefix && oldText[oldText.length - 1 - suffix] == newText[newText.length - 1 - suffix]) suffix++
    val oldEditEnd = oldText.length - suffix
    val delta = newText.length - oldText.length
    val out = ArrayList<TokenSpan>(spans.size)
    for (s in spans) {
        val a: Int
        val b: Int
        when {
            s.end <= prefix -> { a = s.start; b = s.end }
            s.start >= oldEditEnd -> { a = s.start + delta; b = s.end + delta }
            else -> {
                a = s.start.coerceAtMost(prefix)
                b = (s.end + delta).coerceAtLeast(prefix)
            }
        }
        val ca = a.coerceIn(0, newText.length)
        val cb = b.coerceIn(0, newText.length)
        if (cb > ca) out += TokenSpan(ca, cb, s.type)
    }
    return out
}

private fun lineAtY(layout: TextLayoutResult, y: Float): Int {
    var low = 0
    var high = layout.lineCount - 1
    val target = y.coerceAtLeast(0f)
    while (low < high) {
        val mid = (low + high + 1) / 2
        if (layout.getLineTop(mid) <= target) low = mid else high = mid - 1
    }
    return low.coerceIn(0, layout.lineCount - 1)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorScreen(vm: ChatModel, project: Project) {
    val colors = MaterialTheme.colorScheme
    val palette = editorPalette()
    val tabs = vm.editorTabsFor(project.id)
    val active = tabs.firstOrNull { it.id == vm.activeEditorTabId } ?: tabs.firstOrNull()

    var findVisible by remember(active?.id) { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var replaceQuery by remember { mutableStateOf("") }
    var caseSensitive by remember { mutableStateOf(false) }
    var replaceVisible by remember { mutableStateOf(false) }
    var closeRequest by remember { mutableStateOf<EditorTab?>(null) }
    var closeAllRequest by remember { mutableStateOf(false) }
    var renameRequest by remember { mutableStateOf<EditorTab?>(null) }
    var deleteRequest by remember { mutableStateOf<EditorTab?>(null) }
    var newFileRequest by remember { mutableStateOf(false) }
    var reloadConfirm by remember { mutableStateOf<EditorTab?>(null) }
    var conflictDismissedFor by remember { mutableStateOf("") }
    var textFocused by remember { mutableStateOf(false) }
    var scrollTick by remember(active?.id) { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    fun requestClose(tab: EditorTab) {
        if (tab.dirty) closeRequest = tab else vm.forceCloseEditorTab(tab.id)
    }
    fun requestReload(tab: EditorTab) {
        if (tab.dirty) reloadConfirm = tab else vm.reloadEditorTab(project, tab.id)
    }
    fun leaveEditor() {
        if (tabs.any { it.dirty }) closeAllRequest = true else vm.hideEditor()
    }

    BackHandler { leaveEditor() }

    // Detect external changes when the app returns to the foreground and when a tab finishes loading/switches.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, project.id) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.editorTabsFor(project.id).forEach { t ->
                    if (!t.isNew && !t.loading && !t.saving && t.error.isEmpty()) vm.checkEditorTabOnDisk(project, t.id)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(active?.id, active?.loading) {
        val t = active
        if (t != null && !t.isNew && !t.loading && !t.saving && t.error.isEmpty()) vm.checkEditorTabOnDisk(project, t.id)
    }

    Box(
        Modifier.fillMaxSize().background(colors.surface)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown || active == null) return@onPreviewKeyEvent false
                if (event.isCtrlPressed) {
                    when (event.key) {
                        Key.S -> { vm.saveEditorTab(project, active.id); true }
                        Key.Z -> { if (event.isShiftPressed) vm.redoEditor(active.id) else vm.undoEditor(active.id); true }
                        Key.Y -> { vm.redoEditor(active.id); true }
                        Key.F -> { findVisible = true; true }
                        Key.H -> { findVisible = true; replaceVisible = true; true }
                        else -> false
                    }
                } else if (event.key == Key.Tab && textFocused && active.editable) {
                    val sel = active.value.selection
                    val text = active.value.text
                    val start = sel.min.coerceIn(0, text.length)
                    val end = sel.max.coerceIn(start, text.length)
                    val insert = "  "
                    val next = text.substring(0, start) + insert + text.substring(end)
                    vm.onEditorValueChange(active.id, TextFieldValue(next, TextRange(start + insert.length)))
                    true
                } else false
            },
    ) {
        Column(Modifier.fillMaxSize()) {
            // Top bar: back, file identity, save. Always visible above the scrolling text.
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconAction(R.drawable.ic_back, "Back to project") { leaveEditor() }
                Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(active?.title ?: project.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val subtitle = when {
                        active == null -> project.name
                        else -> listOf(
                            active.language.label,
                            active.encoding.label,
                            if (active.eol == "\r\n") "CRLF" else if (active.eol == "\r") "CR" else "LF",
                        ).joinToString(" · ")
                    }
                    Text(subtitle, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (active != null && !active.loading && active.error.isEmpty()) {
                    Text(
                        if (active.saving) "Saving…" else if (active.dirty) "Unsaved" else "Saved",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (active.dirty) warningColor() else colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 6.dp),
                    )
                    Button(
                        onClick = { vm.saveEditorTab(project, active.id) },
                        enabled = active.dirty && active.writable && !active.saving,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    ) { Text("Save") }
                }
            }
            if (active != null && active.error.isEmpty()) {
                Text(active.path, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            HorizontalDivider(color = colors.outlineVariant)

            if (tabs.isNotEmpty()) {
                // Tabs: horizontally scrollable, each with a large close target and a dirty marker.
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEach { tab ->
                        val selected = tab.id == active?.id
                        Row(
                            Modifier.padding(vertical = 4.dp, horizontal = 2.dp).clip(CardShape)
                                .background(if (selected) colors.surfaceContainerHigh else Color.Transparent)
                                .border(if (selected) outline() else androidx.compose.foundation.BorderStroke(1.dp, Color.Transparent), CardShape),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                (if (tab.dirty) "● " else "") + tab.title,
                                Modifier.clickable { vm.focusEditorTab(tab.id) }.padding(start = 12.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (tab.dirty) warningColor() else colors.onSurface,
                                maxLines = 1,
                            )
                            Text(
                                "×", Modifier.clickable { requestClose(tab) }.padding(horizontal = 10.dp, vertical = 10.dp),
                                style = MaterialTheme.typography.titleMedium, color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // Contextual actions wrap instead of hiding behind a long horizontal strip.
            if (active != null) {
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (active.error.isEmpty() && !active.loading) {
                        TextButton({ findVisible = !findVisible }) { Text("Find") }
                        TextButton({ vm.undoEditor(active.id) }, enabled = active.undoStack.isNotEmpty() && active.editable) { Text("Undo") }
                        TextButton({ vm.redoEditor(active.id) }, enabled = active.redoStack.isNotEmpty() && active.editable) { Text("Redo") }
                    }
                    TextButton({ newFileRequest = true }) { Text("New file") }
                    if (active.error.isEmpty()) {
                        if (!active.isNew) TextButton({ renameRequest = active }, enabled = !active.saving) { Text("Rename") }
                        if (!active.isNew) TextButton({ deleteRequest = active }, enabled = !active.saving && !active.loading) { Text("Delete") }
                        TextButton({ requestReload(active) }, enabled = !active.saving && !active.loading) { Text("Reload") }
                        TextButton({ vm.discardEditorChanges(active.id) }, enabled = active.dirty && !active.saving) { Text("Discard") }
                    }
                }
            }

            if (active != null && !active.loading && active.error.isEmpty()) {
                if (!active.writable) {
                    BannerText("Read-only folder — this file cannot be saved here.", colors.onSurfaceVariant, colors.surfaceContainer)
                }
                if (active.externalChange.isNotEmpty()) {
                    BannerRow(
                        active.externalChange, warningColor(), colors.surfaceContainer,
                        actions = {
                            TextButton({ requestReload(active) }) { Text("Reload") }
                            TextButton({ vm.clearEditorExternalChange(active.id) }) { Text("Dismiss") }
                        },
                    )
                }
                if (active.conflict.isNotEmpty()) {
                    BannerRow(
                        "Conflict: the file changed on disk. Your edits are still in the editor.",
                        colors.error, colors.errorContainer,
                        actions = {
                            TextButton({ requestReload(active) }) { Text("Reload") }
                            if (active.writable) TextButton({ vm.saveEditorTab(project, active.id, overwrite = true) }) { Text("Overwrite") }
                        },
                    )
                }
                if (findVisible) {
                    FindPanel(
                        text = active.value.text,
                        query = findQuery, onQuery = { findQuery = it },
                        replacement = replaceQuery, onReplacement = { replaceQuery = it },
                        caseSensitive = caseSensitive, onCase = { caseSensitive = !caseSensitive },
                        replaceVisible = replaceVisible, onToggleReplace = { replaceVisible = !replaceVisible },
                        onClose = { findVisible = false },
                        onSelect = { start, end ->
                            // Select the match; scrolling happens in the editor via scrollTick.
                            vm.setEditorSelection(active.id, start, end)
                            scrollTick++
                        },
                        onReplace = { start, end, text ->
                            vm.setEditorSelection(active.id, start, end)
                            vm.replaceEditorSelection(active.id, replaceQuery)
                        },
                        onReplaceAll = { vm.replaceAllEditor(active.id, findQuery, replaceQuery, caseSensitive) },
                    )
                }
                if (active.status.isNotEmpty()) {
                    Text(active.status, Modifier.padding(horizontal = 12.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    active == null -> EmptyEditor(vm, project, colors, onNewFile = { newFileRequest = true })
                    active.loading -> Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Spacer(Modifier.height(12.dp))
                        Text("Loading file…", color = colors.onSurfaceVariant)
                    }
                    active.error.isNotEmpty() -> Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(active.path, style = MaterialTheme.typography.titleSmall)
                        Text(active.error, color = colors.error)
                        Text("The file was not converted or modified.", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!active.isNew) Button({ vm.reloadEditorTab(project, active.id) }) { Text("Retry") }
                            OutlinedButton({ vm.forceCloseEditorTab(active.id) }) { Text("Close tab") }
                        }
                    }
                    else -> key(active.id) {
                        EditorBody(
                            vm = vm,
                            tab = active,
                            palette = palette,
                            scrollTick = scrollTick,
                            onFocusChange = { textFocused = it },
                        )
                    }
                }
            }
        }
    }

    // ---- Dialogs ----
    closeRequest?.let { tab ->
        AlertDialog(
            onDismissRequest = { closeRequest = null },
            title = { Text("Unsaved changes") },
            text = { Text("Close ${tab.path}? Your unsaved changes will be lost.") },
            confirmButton = {
                TextButton({
                    closeRequest = null
                    vm.forceCloseEditorTab(tab.id)
                }) { Text("Discard & close", color = colors.error) }
            },
            dismissButton = {
                Row {
                    TextButton({ closeRequest = null }) { Text("Cancel") }
                    if (tab.writable && !tab.isNew) TextButton({
                        closeRequest = null
                        vm.saveEditorTab(project, tab.id)
                    }) { Text("Save") }
                }
            },
        )
    }
    if (closeAllRequest) {
        val dirtyCount = tabs.count { it.dirty }
        AlertDialog(
            onDismissRequest = { closeAllRequest = false },
            title = { Text("Unsaved changes") },
            text = { Text("$dirtyCount editor tab(s) have unsaved changes. Discarding closes them without saving.") },
            confirmButton = {
                TextButton({
                    closeAllRequest = false
                    vm.discardAndCloseAll(project)
                }) { Text("Discard all & close", color = colors.error) }
            },
            dismissButton = { TextButton({ closeAllRequest = false }) { Text("Keep editing") } },
        )
    }
    renameRequest?.let { tab ->
        PathDialog(
            title = "Rename file",
            initial = tab.path,
            confirm = "Rename",
            note = "The file is renamed in the ${if (tab.source == EditorSourceKind.SAF) "linked SAF folder" else "Termux workspace"}.",
            onDismiss = { renameRequest = null },
            onConfirm = { path ->
                renameRequest = null
                vm.renameEditorTab(project, tab.id, path)
            },
        )
    }
    deleteRequest?.let { tab ->
        AlertDialog(
            onDismissRequest = { deleteRequest = null },
            title = { Text("Delete file?") },
            text = {
                Text(
                    "Delete ${tab.path} from ${if (tab.source == EditorSourceKind.SAF) "the linked SAF folder" else "the Termux workspace"}? This cannot be undone here and does not create a Time Machine snapshot."
                )
            },
            confirmButton = {
                TextButton({
                    deleteRequest = null
                    vm.deleteEditorTabFile(project, tab.id)
                }) { Text("Delete", color = colors.error) }
            },
            dismissButton = { TextButton({ deleteRequest = null }) { Text("Cancel") } },
        )
    }
    if (newFileRequest) {
        val base = active
        val source = base?.source ?: EditorSourceKind.TERMUX
        val treeUri = base?.treeUri.orEmpty()
        val parent = base?.directory.orEmpty()
        val suggestion = if (parent.isEmpty()) "notes.txt" else "$parent/notes.txt"
        PathDialog(
            title = "New file",
            initial = suggestion,
            confirm = "Open",
            note = if (source == EditorSourceKind.SAF) "Created in the linked SAF folder only when you save in the editor."
            else "Created in the Termux workspace only when you save in the editor.",
            onDismiss = { newFileRequest = false },
            onConfirm = { path ->
                newFileRequest = false
                if (source == EditorSourceKind.SAF) vm.openNewSafFile(project, treeUri, path) else vm.openNewEditorFile(project, path)
            },
        )
    }
    reloadConfirm?.let { tab ->
        AlertDialog(
            onDismissRequest = { reloadConfirm = null },
            title = { Text("Reload from disk?") },
            text = { Text("Reloading ${tab.path} discards your unsaved changes and loads the file currently on disk.") },
            confirmButton = {
                TextButton({
                    reloadConfirm = null
                    vm.reloadEditorTab(project, tab.id)
                }) { Text("Discard & reload", color = colors.error) }
            },
            dismissButton = { TextButton({ reloadConfirm = null }) { Text("Cancel") } },
        )
    }
    if (active != null && active.conflict.isNotEmpty() && active.error.isEmpty()) {
        val key = active.id + ":" + active.conflict
        if (conflictDismissedFor != key) {
            AlertDialog(
                onDismissRequest = { conflictDismissedFor = key },
                title = { Text("File changed on disk") },
                text = {
                    Text("${active.conflict}\n\nYour editor changes are still open. Reload from disk to take the external version, or explicitly overwrite the file with your version.")
                },
                confirmButton = {
                    if (active.writable) TextButton({
                        conflictDismissedFor = key
                        vm.saveEditorTab(project, active.id, overwrite = true)
                    }) { Text("Overwrite") }
                },
                dismissButton = {
                    Row {
                        TextButton({
                            conflictDismissedFor = key
                            requestReload(active)
                        }) { Text("Reload") }
                        TextButton({ conflictDismissedFor = key }) { Text("Keep editing") }
                    }
                },
            )
        }
    }
}

@Composable
private fun BannerText(text: String, color: Color, background: Color) {
    Text(
        text,
        Modifier.fillMaxWidth().background(background).padding(horizontal = 12.dp, vertical = 6.dp),
        color = color, style = MaterialTheme.typography.labelSmall,
    )
}

@Composable
private fun BannerRow(text: String, color: Color, background: Color, actions: @Composable RowScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(background)) {
        Text(text, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), color = color, style = MaterialTheme.typography.labelSmall)
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

@Composable
private fun PathDialog(
    title: String, initial: String, confirm: String, note: String,
    onDismiss: () -> Unit, onConfirm: (String) -> Unit,
) {
    var path by remember { mutableStateOf(initial) }
    var error by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    path.trim(), { path = it; error = "" },
                    label = { Text("Project-relative path") }, singleLine = true,
                    isError = error.isNotEmpty(),
                    supportingText = if (error.isNotEmpty()) ({ Text(error) }) else null,
                )
                Text(note, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Button({
                val clean = path.trim()
                val problem = validateEditorPath(clean)
                if (problem != null) error = problem else onConfirm(clean)
            }) { Text(confirm) }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun EmptyEditor(vm: ChatModel, project: Project, colors: ColorScheme, onNewFile: () -> Unit) {
    val recents = vm.editorRecentsFor(project.id).take(12)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("No file open", style = MaterialTheme.typography.titleMedium)
        Text(
            "Open a file from the project browser, or continue a recently edited file. Files are read only when opened and are never loaded with the whole folder.",
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
        )
        Button(onNewFile) { Text("New file") }
        if (recents.isNotEmpty()) {
            Text("Recently edited in this session", style = MaterialTheme.typography.titleSmall)
            recents.forEach { recent ->
                Row(
                    Modifier.fillMaxWidth().clip(CardShape).background(colors.surfaceContainerLow)
                        .border(outline(), CardShape).clickable { vm.openEditorRecent(project, recent) }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(recent.path, fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            (if (recent.source == EditorSourceKind.SAF) "Linked SAF folder" else "Termux workspace") +
                                " · " + detectLanguage(recent.path).label,
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    Symbol(R.drawable.ic_chevron, null, 16, colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun FindPanel(
    text: String, query: String, onQuery: (String) -> Unit,
    replacement: String, onReplacement: (String) -> Unit,
    caseSensitive: Boolean, onCase: () -> Unit,
    replaceVisible: Boolean, onToggleReplace: () -> Unit, onClose: () -> Unit,
    onSelect: (Int, Int) -> Unit,
    onReplace: (Int, Int, String) -> Unit,
    onReplaceAll: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val matches = remember(text, query, caseSensitive) { findMatches(text, query, caseSensitive, limit = 999) }
    var index by remember(text, query, caseSensitive) { mutableIntStateOf(0) }
    LaunchedEffect(matches.size) { if (index >= matches.size) index = 0 }
    val current = matches.getOrNull(index)
    Column(
        Modifier.fillMaxWidth().background(colors.surfaceContainerLow).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedTextField(
                query, { onQuery(it); index = 0 },
                Modifier.weight(1f), singleLine = true,
                label = { Text("Find") }, textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
            )
            Text(
                if (query.isEmpty()) "" else if (matches.isEmpty()) "0/${matches.size}" else "${index + 1}/${matches.size}",
                style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            TextButton({
                if (matches.isNotEmpty()) {
                    index = (index - 1 + matches.size) % matches.size
                    matches[index].let { onSelect(it.start, it.end) }
                }
            }, enabled = matches.isNotEmpty(), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) { Text("Previous") }
            TextButton({
                if (matches.isNotEmpty()) {
                    index = (index + 1) % matches.size
                    matches[index].let { onSelect(it.start, it.end) }
                }
            }, enabled = matches.isNotEmpty(), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) { Text("Next") }
            TextButton(onCase, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                Text(if (caseSensitive) "Aa ✓" else "Aa", color = if (caseSensitive) colors.primary else colors.onSurfaceVariant)
            }
            TextButton(onToggleReplace, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) { Text(if (replaceVisible) "Hide replace" else "Replace") }
            TextButton(onClose, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) { Text("Close") }
        }
        if (replaceVisible) {
            OutlinedTextField(
                replacement, onReplacement,
                Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Replace with") }, textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton({
                    val m = current
                    if (m != null) onReplace(m.start, m.end, replacement)
                }, enabled = current != null, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) { Text("Replace") }
                TextButton(onReplaceAll, enabled = matches.isNotEmpty(), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) { Text("Replace all") }
            }
        }
    }
}

@Composable
private fun EditorBody(
    vm: ChatModel, tab: EditorTab, palette: EditorPalette, scrollTick: Int, onFocusChange: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val text = tab.value.text
    val density = LocalDensity.current
    val lineHeightPx = with(density) { 20.sp.toPx() }
    val horizontalPadding = 8.dp
    val scope = rememberCoroutineScope()

    // Small files are lexed synchronously (fast) and cached by text+language. Large files keep the
    // previous spans adjusted for the edit and re-lex on a background dispatcher after a short pause.
    val small = text.length <= 20_000
    val immediateTokens = if (small) remember(text, tab.language) { tokenizeCode(text, tab.language) } else emptyList()
    var largeLexed by remember(tab.id, tab.language) { mutableStateOf<Pair<String, List<TokenSpan>>?>(null) }
    LaunchedEffect(text, tab.language) {
        if (!small) {
            delay(160)
            val result = withContext(Dispatchers.Default) { tokenizeCode(text, tab.language) }
            largeLexed = text to result
        }
    }
    val tokens = if (small) immediateTokens else {
        val cached = largeLexed
        remember(text, cached) {
            when {
                cached == null -> emptyList()
                cached.first == text -> cached.second
                else -> shiftTokenSpans(cached.first, text, cached.second)
            }
        }
    }
    val brackets = remember(text, tokens, tab.value.selection.start, tab.value.selection.end) {
        if (tab.value.selection.collapsed) matchingBracket(text, tab.value.selection.start, tokens) else null
    }
    val transformation = remember(tokens, brackets, palette) {
        EditorHighlightTransformation(tokens, palette, brackets, colors.primary.copy(alpha = 0.25f), false)
    }

    val vScroll = rememberScrollState(initial = tab.scrollY)
    val hScroll = rememberScrollState(initial = tab.scrollX)
    DisposableEffect(tab.id) {
        onDispose { vm.setEditorScroll(tab.id, hScroll.value, vScroll.value) }
    }
    var layoutResult by remember(tab.id) { mutableStateOf<TextLayoutResult?>(null) }
    LaunchedEffect(scrollTick) {
        if (scrollTick > 0) {
            val lr = layoutResult ?: return@LaunchedEffect
            val sel = tab.value.selection.start.coerceIn(0, text.length)
            val line = text.substring(0, sel).count { it == '\n' }
            val target = ((line - 2).coerceAtLeast(0) * lineHeightPx).toInt()
            vScroll.animateScrollTo(target.coerceAtMost(vScroll.maxValue.coerceAtLeast(0)))
        }
    }

    val lineCount = layoutResult?.lineCount ?: (text.count { it == '\n' } + 1)
    val digits = lineCount.coerceAtLeast(1).toString().length
    val gutterWidth = (digits * 8 + 18).dp
    val lineBg = colors.primary.copy(alpha = if (isSystemInDarkTheme()) 0.10f else 0.06f)

    BoxWithConstraints(Modifier.fillMaxSize().background(colors.surface)) {
        val viewportHeightPx = with(density) { maxHeight.toPx() }
        val minTextWidth: Dp = (maxWidth - gutterWidth).coerceAtLeast(0.dp)
        Column(Modifier.fillMaxSize().verticalScroll(vScroll)) {
            Row(Modifier.height(IntrinsicSize.Min)) {
                LineGutter(
                    layout = layoutResult,
                    lineCount = lineCount,
                    digits = digits,
                    width = gutterWidth,
                    vScroll = vScroll,
                    viewportHeightPx = viewportHeightPx,
                    cursor = tab.value.selection.start,
                )
                BasicTextField(
                    value = tab.value,
                    onValueChange = { vm.onEditorValueChange(tab.id, it) },
                    modifier = Modifier.weight(1f).horizontalScroll(hScroll).widthIn(min = minTextWidth)
                        .onFocusChanged { onFocusChange(it.isFocused) },
                    enabled = tab.editable,
                    textStyle = TextStyle(
                        fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 20.sp,
                        color = colors.onSurface,
                    ),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                    ),
                    visualTransformation = transformation,
                    onTextLayout = { layoutResult = it },
                    cursorBrush = SolidColor(colors.primary),
                    decorationBox = { innerTextField ->
                        Box(
                            Modifier.drawBehind {
                                val lr = layoutResult
                                if (lr != null && lr.lineCount > 0) {
                                    val cursor = tab.value.selection.start.coerceIn(0, lr.layoutInput.text.length)
                                    val line = lr.getLineForOffset(cursor).coerceIn(0, lr.lineCount - 1)
                                    val top = lr.getLineTop(line)
                                    val bottom = lr.getLineBottom(line)
                                    drawRect(lineBg, topLeft = Offset(0f, top), size = Size(size.width, bottom - top))
                                }
                            }.padding(start = horizontalPadding, end = 24.dp, top = 8.dp, bottom = 48.dp),
                        ) { innerTextField() }
                    },
                )
            }
        }
    }
}

@Composable
private fun LineGutter(
    layout: TextLayoutResult?, lineCount: Int, digits: Int, width: Dp,
    vScroll: androidx.compose.foundation.ScrollState, viewportHeightPx: Float, cursor: Int,
) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val gutterBg = colors.surfaceContainerLow
    val baseStyle = remember(colors) {
        TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 20.sp, color = colors.onSurfaceVariant.copy(alpha = 0.8f))
    }
    val currentStyle = remember(colors) { baseStyle.copy(color = colors.primary, fontWeight = FontWeight.Medium) }
    Canvas(Modifier.width(width).fillMaxHeight().background(gutterBg)) {
            val lr = layout ?: return@Canvas
            if (lr.lineCount <= 0) return@Canvas
            val top = (vScroll.value.toFloat()).coerceAtLeast(0f)
            val bottom = top + viewportHeightPx
            val first = lineAtY(lr, top)
            val last = lineAtY(lr, bottom).coerceAtMost(lr.lineCount - 1)
            val cursorLine = lr.getLineForOffset(cursor.coerceIn(0, lr.layoutInput.text.length))
            val padding = 6.dp.toPx()
            val dividerX = size.width - 0.5f
            drawLine(colors.outlineVariant, Offset(dividerX, 0f), Offset(dividerX, size.height), 1f)
            for (line in first..last) {
                val style = if (line == cursorLine) currentStyle else baseStyle
                val measured = textMeasurer.measure(AnnotatedString((line + 1).toString()), style = style)
                val y = lr.getLineBaseline(line) - measured.firstBaseline
                val x = (size.width - padding - measured.size.width).coerceAtLeast(0f)
                drawText(measured, topLeft = Offset(x, y))
            }
    }
}
