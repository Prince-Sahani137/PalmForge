package dev.aienv

import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private const val PERMISSION = "com.termux.permission.RUN_COMMAND"

private class Prompt(
    val title: String, val fields: List<String>, val confirm: String, val note: String = "",
    val initial: List<String> = emptyList(), val done: (List<String>) -> Unit,
)

@Composable
private fun PromptDialog(prompt: Prompt, close: () -> Unit) {
    var values by remember(prompt) { mutableStateOf(List(prompt.fields.size) { prompt.initial.getOrElse(it) { "" } }) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(prompt.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (prompt.note.isNotEmpty()) Text(prompt.note)
                prompt.fields.forEachIndexed { i, label ->
                    OutlinedTextField(values[i], { v -> values = values.toMutableList().also { it[i] = v } }, label = { Text(label) })
                }
            }
        },
        confirmButton = { TextButton({ close(); prompt.done(values) }) { Text(prompt.confirm) } },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}

@Composable
private fun NewProjectDialog(onDismiss: () -> Unit, onDone: (String, String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var type by remember { mutableStateOf("blank") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New project") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(description, { description = it }, label = { Text("Description (optional)") })
                Text("Template", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PROJECT_TYPES.forEach { t -> FilterChip(type == t, { type = t }, label = { Text(t) }) }
                }
                Text("The project is created in ~/projects in Termux with Git initialised.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            }
        },
        confirmButton = { Button({ onDismiss(); onDone(name, description, type) }, enabled = name.isNotBlank()) { Text("Create") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

/** Browses a SAF folder the user linked to a project. Files open in the dedicated code editor. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SafBrowser(vm: ChatModel, project: Project, treeUri: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val uri = remember(treeUri) { android.net.Uri.parse(treeUri) }
    var relative by remember(treeUri) { mutableStateOf("") }
    var entries by remember(treeUri) { mutableStateOf<List<Workspace.Entry>>(emptyList()) }
    var message by remember(treeUri) { mutableStateOf("") }
    var prompt by remember { mutableStateOf<Prompt?>(null) }
    val colors = MaterialTheme.colorScheme

    fun refresh() {
        message = ""
        entries = Workspace.list(context, uri, relative)
    }
    LaunchedEffect(relative) { refresh() }

    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Linked folder", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            TextButton(onClose) { Text("Close") }
        }
        Text(Workspace.displayName(context, uri) + (if (relative.isEmpty()) "" else " / $relative"),
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        Text("Files open in the code editor. The linked folder is never mixed with a Termux copy.", color = colors.onSurfaceVariant, fontSize = 12.sp)
        if (message.isNotEmpty()) Text(message, color = colors.onSurfaceVariant, fontSize = 12.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (relative.isNotEmpty()) TextButton({ relative = relative.substringBeforeLast('/', "") }) { Text("Up") }
            TextButton({
                prompt = Prompt("New file in ${relative.ifEmpty { "linked folder" }}", listOf("File path"), "Open",
                    "Opens a new unsaved file in the editor. It is created in the linked folder only when you save.") { v ->
                    if (v[0].isNotBlank()) {
                        val path = v[0].trim()
                        val full = if (relative.isEmpty()) path else "$relative/$path"
                        vm.openNewSafFile(project, treeUri, full)
                    }
                }
            }) { Text("New file") }
            TextButton({
                prompt = Prompt("New folder", listOf("Folder name"), "Create") { v ->
                    if (v[0].isNotBlank()) {
                        if (Workspace.createDir(context, uri, relative, v[0]) != null) refresh() else message = "Could not create the folder. The folder may be read-only."
                    }
                }
            }) { Text("New folder") }
        }
        if (entries.isEmpty()) Text("This folder is empty.", color = colors.onSurfaceVariant)
        entries.forEach { e ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f).clickable {
                        if (e.isDir) relative = if (relative.isEmpty()) e.name else "$relative/${e.name}"
                        else {
                            val path = if (relative.isEmpty()) e.name else "$relative/${e.name}"
                            vm.openSafFile(project, treeUri, path)
                        }
                    }.padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (e.isDir) Symbol(R.drawable.ic_folder, null, 16, colors.onSurfaceVariant)
                    Text(if (e.isDir) "${e.name}/" else e.name, Modifier.weight(1f),
                        fontFamily = if (e.isDir) FontFamily.Default else FontFamily.Monospace, fontSize = 13.sp)
                }
                if (!e.isDir) TextButton({
                    val path = if (relative.isEmpty()) e.name else "$relative/${e.name}"
                    prompt = Prompt("Delete $path?", emptyList(), "Delete", "This removes the file from the linked folder.") {
                        val resolved = Workspace.resolve(context, uri, path)
                        if (resolved != null && Workspace.delete(context, resolved.second)) {
                            vm.notice = "Deleted $path"; refresh()
                        } else message = "Could not delete the file. The folder may be read-only."
                    }
                }) { Text("Delete") }
            }
        }
    }
    prompt?.let { PromptDialog(it) { prompt = null } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.Projects(vm: ChatModel, toChat: () -> Unit) {
    val context = LocalContext.current
    var selected by rememberSaveable { mutableStateOf(vm.projectId) }
    var prompt by remember { mutableStateOf<Prompt?>(null) }
    var newProject by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    var browsing by remember { mutableStateOf(false) }
    var safTree by remember { mutableStateOf("") }
    var syncReport by remember { mutableStateOf<SyncReport?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { denied = !it; vm.invalidateExecutionCache() }
    // System folder picker. The permission is persisted so the linked folder survives restarts.
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val p = vm.projects.firstOrNull { it.id == selected }
        if (uri != null && p != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }.onFailure { vm.notice = "Android did not grant write access; editing may fail." }
            vm.linkWorkspace(p, uri.toString())
        }
    }
    fun allowed(): Boolean {
        val ok = context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
        if (!ok) ask.launch(PERMISSION)
        return ok
    }
    val colors = MaterialTheme.colorScheme
    val project = vm.projects.firstOrNull { it.id == selected }
    BackHandler(project != null && !browsing) { selected = "" }
    val control = RoundedCornerShape(8.dp)

    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 24.dp), Arrangement.spacedBy(24.dp)) {
        if (denied) Text("Allow PalmForge to run Termux commands in Android's app settings.", color = colors.error)
        val result = vm.result
        if (project == null) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button({ if (allowed()) newProject = true }, enabled = !vm.working, shape = control) { Text("New project") }
                    TextButton({ if (allowed()) prompt = Prompt("Clone repository", listOf("https:// address", "Name (optional)"), "Clone",
                        "Private repositories work when a GitHub token is saved in Settings.") { v ->
                        if (v[0].isNotBlank()) vm.createProject(v[1], v[0]) { selected = it.id }
                    } }, enabled = !vm.working) { Text("Clone repository") }
                }
                if (vm.working) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (result != null && !result.ok) Text(result.text, color = colors.error)
                if (vm.projects.isEmpty()) {
                    Column(
                        Modifier.fillMaxWidth().clip(CardShape).background(colors.surfaceContainerLow)
                            .border(outline(), CardShape).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("No projects yet", style = MaterialTheme.typography.titleMedium)
                        Text("Create a project to give OpenCode its own folder in Termux.",
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    Column(
                        Modifier.fillMaxWidth().clip(CardShape).background(colors.surfaceContainerLow)
                            .border(outline(), CardShape),
                    ) {
                        vm.projects.sortedBy { it.archived }.forEachIndexed { index, p ->
                            if (index > 0) HorizontalDivider(color = colors.outlineVariant)
                            Row(
                                Modifier.fillMaxWidth().clickable { selected = p.id; browsing = false }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(p.name, style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        if (p.archived) Text("Archived", color = colors.onSurfaceVariant,
                                            style = MaterialTheme.typography.labelSmall)
                                    }
                                    Text(p.termuxPath, color = colors.onSurfaceVariant,
                                        fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (p.description.isNotBlank()) Text(p.description,
                                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                Text(p.workspaceKind, color = colors.onSurfaceVariant,
                                    fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                                Symbol(R.drawable.ic_chevron, null, 16, colors.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        } else {
            LaunchedEffect(project.id, project.slug, vm.working) { vm.loadProjectProfile(project) }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton({ selected = ""; browsing = false },
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp)) {
                    Symbol(R.drawable.ic_back, null, 16, colors.onSurfaceVariant)
                    Spacer(Modifier.width(4.dp))
                    Text("All projects", color = colors.onSurfaceVariant)
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(project.name, style = MaterialTheme.typography.headlineMedium)
                    if (project.description.isNotBlank()) Text(project.description,
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(project.termuxPath, color = colors.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("· ${project.workspaceKind} workspace", color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            val resume = remember(project.id, project, vm.chats, vm.jobsList, vm.result, vm.working, vm.notice) {
                vm.projectResume(project)
            }
            ProjectResumeCard(project, resume, enabled = !vm.busy) {
                when (val action = projectResumeAction(resume, project.id)) {
                    is ResumeAction.OpenConversation -> if (!vm.busy) { vm.openChat(action.conversationId); toChat() }
                    is ResumeAction.NewChat -> if (!vm.busy) { vm.openChat(null, action.projectId); toChat() }
                }
            }
            TimeMachineCard(vm, project, vm.workspaceOf(project), enabled = !vm.busy && !vm.working, allowed = { allowed() })
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ vm.openChat(null, project.id); toChat() }, enabled = !vm.busy,
                    shape = control, border = outline()) { Text("New chat in project") }
                val chats = vm.chats.filter { it.project == project.id && !it.archived }
                if (chats.isNotEmpty()) {
                    Column(
                        Modifier.fillMaxWidth().clip(CardShape).background(colors.surfaceContainerLow)
                            .border(outline(), CardShape),
                    ) {
                        chats.forEachIndexed { index, c ->
                            if (index > 0) HorizontalDivider(color = colors.outlineVariant)
                            Row(
                                Modifier.fillMaxWidth().clickable(enabled = !vm.busy) { vm.openChat(c.id); toChat() }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(c.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Symbol(R.drawable.ic_chevron, null, 16, colors.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            fun op(name: String, arg: String = "") { if (allowed()) vm.projectOp(project, name, arg) }
            val free = !vm.working
            val ws = vm.workspaceOf(project)
            Panel {
                Text("Workspace", style = MaterialTheme.typography.titleMedium)
                if (ws != null && ws.sourceUri.isNotEmpty()) {
                    Text("Linked folder: ${Workspace.displayName(context, android.net.Uri.parse(ws.sourceUri))}",
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    Text(if (ws.kind == "managed") "Managed copy active at ${project.termuxPath}" else "Not copied to Termux yet",
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill("Browse folder", enabled = free) { safTree = ws.sourceUri; browsing = true }
                        Pill("Copy to Termux", enabled = free) { vm.importWorkspace(project, ws.sourceUri) { syncReport = null } }
                        if (ws.kind == "managed") {
                            Pill("Check sync", enabled = free) { syncReport = vm.workspaceSync(project) }
                            Pill("Sync from folder", enabled = free) { vm.syncWorkspace(project, overwrite = false) }
                        }
                        Pill("Unlink", enabled = free) { vm.unlinkWorkspace(project); browsing = false }
                    }
                    val report = syncReport
                    if (report != null) {
                        if (report.clean) Text("Snapshots match. Run Check sync again after changing files.",
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        else {
                            Text("Linked folder changed: ${report.sourceChanged.size} · Termux copy changed: ${report.copyChanged.size}",
                                style = MaterialTheme.typography.bodySmall)
                            if (report.conflicts.isNotEmpty()) {
                                Text("Both sides changed ${report.conflicts.size} file(s): ${report.conflicts.take(5).joinToString()}",
                                    color = colors.error, style = MaterialTheme.typography.bodySmall)
                                TextButton({ vm.syncWorkspace(project, overwrite = true) { syncReport = null } }) { Text("Overwrite Termux copy from linked folder") }
                            }
                        }
                    }
                    if (vm.notice.isNotEmpty()) Text(vm.notice, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                } else {
                    Text("Folders are copied into ~/projects in Termux so OpenCode can work in them. Pick any folder Android lets you choose.",
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill("Choose folder (SAF)", enabled = free) { pickFolder.launch(null) }
                    }
                }
            }
            if (browsing && ws != null && ws.sourceUri.isNotEmpty()) {
                SafBrowser(vm, project, ws.sourceUri) { browsing = false }
                if (vm.notice.isNotEmpty()) Text(vm.notice, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                ToolGroup("Files") {
                    val unsaved = vm.editorTabsFor(project.id).count { it.dirty }
                    Pill(if (unsaved > 0) "Editor ($unsaved unsaved)" else "Editor", enabled = true) { vm.showEditor(project) }
                    Pill("New file", enabled = free) { prompt = Prompt("New file", listOf("Path"), "Open",
                        "Opens a new unsaved file in the code editor.") { v ->
                        if (v[0].isNotBlank()) vm.openNewEditorFile(project, v[0].trim())
                    } }
                    Pill("Files", enabled = free) { op("list") }
                    Pill("Git status", enabled = free) { op("status") }
                    Pill("Changes", enabled = free) { op("diff") }
                    Pill("History", enabled = free) { op("log") }
                    Pill("Commit", enabled = free) { prompt = Prompt("Commit all changes", listOf("Message"), "Commit") { op("commit", it[0]) } }
                    Pill("Details", enabled = free) { prompt = Prompt("Project details", listOf("Name", "Description"), "Save", initial = listOf(project.name, project.description)) { v ->
                        if (v[0].isNotBlank()) vm.updateProject(project.copy(name = v[0].trim(), description = v[1].trim()))
                    } }
                }
                ToolGroup("Repository") {
                    Pill(if (project.archived) "Unarchive" else "Archive", enabled = free) { vm.archiveProject(project, !project.archived) }
                    Pill("Branches", enabled = free) { op("branches") }
                    Pill("Switch branch", enabled = free) { prompt = Prompt("Switch branch", listOf("Branch"), "Switch") { op("switch", it[0]) } }
                    Pill("New branch", enabled = free) { prompt = Prompt("New branch", listOf("Name"), "Create") { op("branch", it[0]) } }
                    Pill("Set remote", enabled = free) { prompt = Prompt("Set origin", listOf("https:// address"), "Save") { op("remote", it[0]) } }
                    Pill("Pull", enabled = free) { op("pull") }
                    Pill("Push", enabled = free) { prompt = Prompt("Push this branch?", emptyList(), "Push", "Sends your commits to origin. A saved GitHub token is used if present.") { op("push") } }
                }
                ToolGroup("Build and run") {
                    Pill("Tools", enabled = free) { op("tools") }
                    val profile = vm.projectProfiles[project.id]
                    val testCmd = profile?.firstCommand("test")?.command.orEmpty()
                    val buildCmd = profile?.firstCommand("build")?.command.orEmpty()
                    val profileText = when {
                        profile == null -> "Detecting project ecosystem and available tools…"
                        profile.ecosystems.isEmpty() -> profile.notes.firstOrNull() ?: "No supported project configuration was detected."
                        else -> buildString {
                            append("Detected: " + profile.ecosystems.joinToString(", ") { it.label })
                            profile.notes.forEach { append("\n" + it) }
                            if (profile.missingCapabilities.isNotEmpty()) append("\nMissing: " + profile.missingCapabilities.joinToString(", "))
                        }
                    }
                    Text(profileText, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    Pill("Run tests", enabled = free && testCmd.isNotEmpty()) {
                        prompt = Prompt("Run tests", listOf("Command"), "Run",
                            "Runs in the locally selected environment after you approve it. Nothing is installed automatically.",
                            initial = listOf(testCmd)) {
                            if (it[0].isNotBlank()) op("run", it[0])
                        }
                    }
                    Pill("Build", enabled = free && buildCmd.isNotEmpty()) {
                        prompt = Prompt("Build project", listOf("Command"), "Run",
                            "Runs in the locally selected environment after you approve it. Nothing is installed automatically.",
                            initial = listOf(buildCmd)) {
                            if (it[0].isNotBlank()) op("run", it[0])
                        }
                    }
                    Pill("Run command", enabled = free) {
                        prompt = Prompt("Run command", listOf("Command"), "Run", "Runs in the selected local environment. It is not limited to this folder.") { op("run", it[0]) }
                    }
                }
                ToolGroup("Output") {
                    Pill("Export ZIP", enabled = free) { op("export") }
                    Pill("Activity", enabled = free) { vm.showActivity(project) }
                    Pill("Jobs", enabled = free) { vm.showJobs() }
                }
                ToolGroup("Danger") {
                    TextButton({
                        prompt = Prompt("Delete ${project.name}?", emptyList(), "Delete",
                            "This permanently removes ${project.termuxPath} and its files. Chats are kept.") {
                            if (allowed()) vm.deleteProject(project) { selected = "" }
                        }
                    }, enabled = free && !vm.busy, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant)) { Text("Delete") }
                }
            }
            if (result != null && result.project == project.id) {
                if (vm.working) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (result.op == "run") TextButton({ vm.cancelRun(project) }) { Text("Cancel command") }
                } else if (result.op == "list" && result.ok) {
                    if (result.arg.isNotEmpty()) TextButton({ op("list", result.arg.substringBeforeLast('/', "")) }) { Text("Up from ${result.arg}") }
                    val entries = result.text.lines().filter { '\t' in it }
                    if (entries.isEmpty()) Text("This folder is empty.", color = colors.onSurfaceVariant)
                    Column(
                        Modifier.fillMaxWidth().clip(CardShape).background(colors.surfaceContainerLow)
                            .border(outline(), CardShape),
                    ) {
                        entries.forEachIndexed { index, line ->
                            if (index > 0) HorizontalDivider(color = colors.outlineVariant)
                            val folder = line.startsWith("d")
                            val name = line.substringAfter('\t')
                            val path = if (result.arg.isEmpty()) name else "${result.arg}/$name"
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    if (folder) op("list", path) else vm.openTermuxFile(project, path)
                                }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                if (folder) Symbol(R.drawable.ic_folder, null, 16, colors.onSurfaceVariant)
                                Text(if (folder) "$name/" else name, Modifier.weight(1f),
                                    fontFamily = if (folder) FontFamily.Default else FontFamily.Monospace,
                                    fontSize = 13.sp, lineHeight = 18.sp)
                                Symbol(R.drawable.ic_chevron, null, 16, colors.onSurfaceVariant)
                            }
                        }
                    }
                } else {
                    Panel {
                        if (result.op == "run" && result.arg.isNotEmpty()) Text("Command: ${result.arg.take(200)}", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                        if (result.target.isNotEmpty()) Text("Environment: ${result.target}", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                        if (result.reason.isNotEmpty()) Text("Why: ${result.reason}", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        if (result.requiredTools.isNotEmpty()) Text("Required tools: ${result.requiredTools.joinToString(", ")}", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        if (result.missingTools.isNotEmpty()) Text("Missing dependencies: ${result.missingTools.joinToString(", ")}", color = colors.error, style = MaterialTheme.typography.bodySmall)
                        result.resourceWarnings.forEach { Text("Resource warning: $it", color = warningColor(), style = MaterialTheme.typography.bodySmall) }
                        if (result.arg.isNotEmpty() && result.op != "run") Text(result.arg, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                        if (result.op == "run") Text(if (result.ok) "Exit code 0" else "Failed", color = if (result.ok) colors.tertiary else colors.error, style = MaterialTheme.typography.labelMedium)
                        SelectionContainer {
                            Text(result.text, Modifier.horizontalScroll(rememberScrollState()), softWrap = false,
                                color = if (result.ok) colors.onSurface else colors.error,
                                fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp)
                        }
                    }
                }
            }
        }
    }
    if (newProject) NewProjectDialog({ newProject = false }) { name, desc, type ->
        if (allowed()) vm.createProject(name, "", desc, type) { selected = it.id }
    }
    prompt?.let { PromptDialog(it) { prompt = null } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolGroup(title: String, content: @Composable FlowRowScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

@Composable
private fun ProjectResumeCard(project: Project, resume: ProjectResume, enabled: Boolean, onResume: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var showHistory by remember(project.id) { mutableStateOf(false) }
    val historyCount = (if (resume.lastActivity != null) 1 else 0) +
        resume.recentOperations.size +
        (if (resume.latestBuildTestJob != null) 1 else 0) +
        resume.unresolvedJobs.size
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Project Resume", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (project.archived) Text("Archived", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
        }
        if (!resume.hasHistory) {
            Text("No project history yet. Resume opens a new chat in this project; nothing is inferred from missing records.",
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Latest conversation", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                    val latest = resume.latestConversation
                    if (latest != null) {
                        Text(latest.title.ifBlank { "Untitled chat" }, style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val time = continueTimeLabel(latest.updated)
                        Text(if (time.isEmpty()) "Saved project chat" else "Updated $time",
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                    } else {
                        Text("No active project conversation. Archived chats are not offered here.",
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Suggested next step", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                    Text(resume.suggestedNextStep, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onResume, enabled = enabled, shape = RoundedCornerShape(8.dp)) { Text("Resume") }
                    val latest = resume.latestConversation
                    Text(if (latest != null) "Opens \"${latest.title.ifBlank { "Untitled chat" }}\"" else "Opens a new chat in this project",
                        Modifier.weight(1f), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (historyCount > 0) {
                    HorizontalDivider(color = colors.outlineVariant)
                    TextButton({ showHistory = !showHistory },
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp)) {
                        Text(if (showHistory) "Hide history" else "History ($historyCount)",
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.width(4.dp))
                        Symbol(R.drawable.ic_chevron, null, 14, colors.onSurfaceVariant)
                    }
                    if (showHistory) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            resume.lastActivity?.let { (time, text) ->
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("Last recorded activity", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                                    val stamp = resumeTimeLabel(time)
                                    Text((if (stamp.isEmpty()) "" else "$stamp · ") + text.take(220),
                                        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text("The activity log records an operation when it starts; it does not confirm the outcome.",
                                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            if (resume.recentOperations.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Recent operations", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                                    resume.recentOperations.forEach { job ->
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Text("${jobOperationLabel(job)} · ${jobStatusLabel(job.status)}", Modifier.weight(1f),
                                                    color = if (job.status == "failed") colors.error else colors.onSurface,
                                                    style = MaterialTheme.typography.bodySmall)
                                                val time = continueTimeLabel(job.created)
                                                if (time.isNotEmpty()) Text(time, color = colors.onSurfaceVariant,
                                                    style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                                            }
                                            val command = jobCommand(job)
                                            if (command.isNotBlank()) Text(command, color = colors.onSurfaceVariant,
                                                style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            else if (job.detail.isNotBlank()) Text(job.detail.lineSequence().first(), color = colors.onSurfaceVariant,
                                                style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                            resume.latestBuildTestJob?.let { job ->
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("Latest build/test job", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                                    Text("${jobOperationLabel(job)} · ${jobStatusLabel(job.status)}",
                                        color = if (job.status == "failed") colors.error else colors.onSurface,
                                        style = MaterialTheme.typography.bodySmall)
                                    val command = jobCommand(job)
                                    if (command.isNotBlank()) Text("Command: $command", color = colors.onSurfaceVariant,
                                        style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(jobOutcomeNote(job), color = if (job.status == "failed") colors.error else colors.onSurfaceVariant,
                                        style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            if (resume.unresolvedJobs.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("Failed or unfinished work", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                                    resume.unresolvedJobs.forEach { job ->
                                        val command = jobCommand(job)
                                        Text("${jobOperationLabel(job)} — ${jobStatusLabel(job.status)}" +
                                            if (command.isBlank()) "" else ": $command",
                                            color = if (job.status == "failed") colors.error else colors.onSurface,
                                            style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (!resume.termuxAvailable) Text("Termux is not installed on this device, so project commands cannot run.",
            color = colors.error, style = MaterialTheme.typography.bodySmall)
        if (!resume.workspaceLinked && project.workspaceKind != "termux") Text("No linked workspace record was found for this project.",
            color = colors.error, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SnapshotPaths(
    title: String,
    paths: List<String>,
    badge: String,
    enabled: Boolean,
    onOpen: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val badgeColor = when (badge) {
        "A" -> successColor()
        "M" -> warningColor()
        else -> colors.error
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            Text(paths.size.toString(), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace)
        }
        if (paths.isEmpty()) {
            Text("None", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        } else {
            var expanded by remember(title, paths) { mutableStateOf(false) }
            val limit = 8
            val shown = if (expanded) paths else paths.take(limit)
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).border(outline(), RoundedCornerShape(8.dp))) {
                shown.forEachIndexed { index, path ->
                    if (index > 0) HorizontalDivider(color = colors.outlineVariant)
                    Row(
                        Modifier.fillMaxWidth().clickable(enabled = enabled) { onOpen(path) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            Modifier.size(20.dp).background(badgeColor.copy(alpha = 0.12f), RoundedCornerShape(4.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(badge, color = badgeColor, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        }
                        Text(path, Modifier.weight(1f), fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                            lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Symbol(R.drawable.ic_chevron, null, 14,
                            colors.onSurfaceVariant.copy(alpha = if (enabled) 0.7f else 0.3f))
                    }
                }
                if (paths.size > limit) {
                    HorizontalDivider(color = colors.outlineVariant)
                    TextButton({ expanded = !expanded }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                        Text(if (expanded) "Show fewer" else "Show all ${paths.size} files",
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun SnapshotTimelineRow(
    snapshot: ProjectSnapshot,
    newest: Boolean,
    isLast: Boolean,
    isAnchor: Boolean,
    comparing: Boolean,
    enabled: Boolean,
    isUndoCheckpoint: Boolean,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
    onCompare: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val title = snapshotTitle(snapshot)
    val detail = snapshotDetail(snapshot)
    val files = if (snapshot.fileCount == 1) "1 file" else "${snapshot.fileCount} files"
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            Modifier.width(8.dp).fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(6.dp))
            Box(Modifier.size(8.dp).clip(CircleShape).background(
                if (newest || isAnchor) colors.tertiary else colors.outlineVariant
            ))
            if (!isLast) Box(Modifier.width(1.dp).weight(1f).background(colors.outlineVariant))
        }
        Column(
            Modifier.weight(1f).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail.isNotBlank()) Text(detail, color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(
                    snapshotDayLabel(snapshot.created),
                    files,
                    DeviceFormat.bytes(snapshotStoredBytes(snapshot)),
                ).filter { it.isNotBlank() }.joinToString(" · "),
                color = colors.onSurfaceVariant, fontFamily = FontFamily.Monospace,
                fontSize = 11.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                snapshot.id + when {
                    isUndoCheckpoint -> " · undo checkpoint"
                    isAnchor -> " · selected"
                    else -> ""
                },
                color = colors.onSurfaceVariant.copy(alpha = 0.65f), fontFamily = FontFamily.Monospace,
                fontSize = 11.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(onRestore, enabled = enabled,
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)) { Text("Restore") }
                TextButton(onCompare, enabled = enabled,
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant)) {
                    Text(if (isAnchor) "Cancel compare" else if (comparing) "Compare with selected" else "Compare")
                }
                Spacer(Modifier.weight(1f))
                TextButton(
                    onDelete, enabled = enabled,
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant.copy(alpha = 0.65f)),
                ) { Text("Delete", style = MaterialTheme.typography.labelMedium) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimeMachineCard(
    vm: ChatModel, project: Project, workspace: ProjectWorkspace?, enabled: Boolean, allowed: () -> Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val ruleShape = RoundedCornerShape(8.dp)
    val control = RoundedCornerShape(8.dp)
    val support = remember(project.workspaceKind, workspace?.kind, workspace?.sourceUri) {
        timeMachineSupport(project, workspace)
    }
    var creating by remember(project.id) { mutableStateOf(false) }
    var pendingRestore by remember(project.id) { mutableStateOf<ProjectSnapshot?>(null) }
    var pendingUndo by remember(project.id) { mutableStateOf<ProjectSnapshot?>(null) }
    var pendingDelete by remember(project.id) { mutableStateOf<ProjectSnapshot?>(null) }
    var anchor by remember(project.id) { mutableStateOf<String?>(null) }
    var showRules by remember(project.id) { mutableStateOf(false) }
    LaunchedEffect(project.id, support) {
        anchor = null
        if (support is TimeMachineSupport.Supported) vm.loadSnapshots(project)
    }
    val busy = vm.snapshotBusy || vm.working
    val free = enabled && !busy

    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Time Machine", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (vm.snapshotsLoading && vm.snapshotsProjectId == project.id) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = colors.tertiary)
            }
        }
        when (support) {
            is TimeMachineSupport.SafOnly -> {
                Text("Snapshots are not available for SAF-only projects. This folder stays in Android's folder picker and has not been copied to Termux, so no snapshot was created.",
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                Text("Use Copy to Termux in Workspace below to create a Termux copy, then return here for snapshots.",
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            is TimeMachineSupport.MissingWorkspace -> {
                Text("Snapshots are unavailable until this project has a reachable Termux workspace. Link or copy the folder to Termux first. No snapshot was created.",
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            is TimeMachineSupport.Supported -> {
                Text("Local only · ~/.palmforge/snapshots/${project.slug} · never uploaded",
                    color = colors.onSurfaceVariant, fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp, lineHeight = 16.sp)
                val forProject = vm.snapshotsProjectId == project.id
                val snaps = if (forProject) vm.snapshots else emptyList()
                val usedBytes = snapshotStorageUsed(snaps)
                val atCountLimit = snaps.size >= TimeMachineLimits.MAX_SNAPSHOTS
                val atStorageLimit = usedBytes >= TimeMachineLimits.STORAGE_LIMIT_BYTES
                val atLimit = atCountLimit || atStorageLimit
                val storageFraction = (usedBytes.toFloat() / TimeMachineLimits.STORAGE_LIMIT_BYTES).coerceIn(0f, 1f)
                val storagePercent = (storageFraction * 100).toInt()
                if (forProject) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("Storage", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                            Spacer(Modifier.weight(1f))
                            Text(
                                "${DeviceFormat.bytes(usedBytes)} of ${DeviceFormat.bytes(TimeMachineLimits.STORAGE_LIMIT_BYTES)}",
                                color = colors.onSurfaceVariant, fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp, lineHeight = 16.sp,
                            )
                        }
                        Box(
                            Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp))
                                .background(colors.surfaceContainerHigh),
                        ) {
                            if (storageFraction > 0f) {
                                Box(
                                    Modifier.fillMaxWidth(storageFraction).height(3.dp)
                                        .background(if (atStorageLimit || storagePercent >= 80) warningColor() else colors.tertiary),
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("${snaps.size} of ${TimeMachineLimits.MAX_SNAPSHOTS} snapshots",
                                color = colors.onSurfaceVariant, fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp, lineHeight = 16.sp)
                        }
                        when {
                            atCountLimit -> Text(
                                "Snapshot limit reached (${snaps.size}/${TimeMachineLimits.MAX_SNAPSHOTS}). Delete an old snapshot to make room. Snapshots are never deleted automatically.",
                                color = warningColor(), style = MaterialTheme.typography.bodySmall,
                            )
                            atStorageLimit -> Text(
                                "Storage limit reached (${DeviceFormat.bytes(usedBytes)} of ${DeviceFormat.bytes(TimeMachineLimits.STORAGE_LIMIT_BYTES)}). Delete an old snapshot to make room. Snapshots are never deleted automatically.",
                                color = warningColor(), style = MaterialTheme.typography.bodySmall,
                            )
                            storagePercent >= 80 -> Text(
                                "Storage is $storagePercent% full. Old snapshots are never deleted automatically.",
                                color = warningColor(), style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ if (allowed()) creating = true }, enabled = free && !atLimit, shape = control) {
                        Text("Create snapshot")
                    }
                    TextButton({ showRules = !showRules },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant)) {
                        Text(if (showRules) "Hide rules" else "Snapshot rules")
                        Spacer(Modifier.width(4.dp))
                        Symbol(R.drawable.ic_chevron, null, 14, colors.onSurfaceVariant)
                    }
                }
                if (showRules) {
                    Column(
                        Modifier.fillMaxWidth().clip(ruleShape)
                            .background(colors.surfaceContainerLowest).border(outline(), ruleShape).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("Excluded at every depth", style = MaterialTheme.typography.labelMedium)
                            Text(".git, node_modules, build, dist, target, caches and virtualenvs",
                                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("Limits", style = MaterialTheme.typography.labelMedium)
                            Text("1000 files · 20 MB per file · 100 MB per snapshot",
                                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        }
                        Text("Symlinks, special files and unreadable files make a snapshot fail instead of being skipped.",
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                }
                val error = if (forProject) vm.snapshotsError else ""
                if (error.isNotBlank()) Text(error, color = colors.error, style = MaterialTheme.typography.bodySmall)
                if (vm.snapshotMessage.isNotBlank()) Text(vm.snapshotMessage,
                    color = if (vm.snapshotMessageIsError) colors.error else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)

                val undo = vm.snapshotUndo?.takeIf { it.projectId == project.id && forProject }
                val undoSnapshot = undo?.let { u -> snaps.firstOrNull { it.id == u.safetyId } }
                if (undo != null && undoSnapshot != null) {
                    Row(
                        Modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(ruleShape)
                            .background(colors.surfaceContainerLowest).border(outline(), ruleShape),
                    ) {
                        Box(Modifier.width(2.dp).fillMaxHeight().background(colors.tertiary))
                        Column(
                            Modifier.weight(1f).padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text("Restored \"${undo.restoredTitle}\"", style = MaterialTheme.typography.bodyMedium)
                            Text("Undo returns to the safety checkpoint created just before that restore.",
                                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                            TextButton({ pendingUndo = undoSnapshot }, enabled = free,
                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                                colors = ButtonDefaults.textButtonColors(contentColor = colors.tertiary)) {
                                Text("Undo restore")
                            }
                        }
                    }
                }

                if (anchor != null) {
                    Text("Select another snapshot to compare with the selected one.",
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                }
                when {
                    !forProject -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = colors.tertiary)
                        Text("Loading snapshots…", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    vm.snapshotsLoading && snaps.isEmpty() -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = colors.tertiary)
                        Text("Loading snapshots…", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    snaps.isEmpty() && error.isBlank() -> Text(
                        "No snapshots yet. Create one to save a restorable checkpoint; Git history is kept separately and is never changed by snapshots.",
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                    )
                    else -> Column(Modifier.padding(top = 4.dp)) {
                        snaps.forEachIndexed { index, s ->
                            val isAnchor = anchor == s.id
                            SnapshotTimelineRow(
                                snapshot = s,
                                newest = index == 0,
                                isLast = index == snaps.lastIndex,
                                isAnchor = isAnchor,
                                comparing = anchor != null,
                                enabled = free,
                                isUndoCheckpoint = undo?.safetyId == s.id,
                                onRestore = { pendingRestore = s },
                                onDelete = { pendingDelete = s },
                                onCompare = {
                                    if (isAnchor) anchor = null
                                    else if (anchor == null) anchor = s.id
                                    else {
                                        val first = snaps.firstOrNull { it.id == anchor }
                                        anchor = null
                                        if (first != null && first.id != s.id && allowed()) {
                                            vm.compareSnapshots(project, first, s)
                                        }
                                    }
                                },
                            )
                        }
                    }
                }

                val comparison = vm.snapshotComparison
                if (comparison != null && forProject) {
                    HorizontalDivider(color = colors.outlineVariant)
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Compare snapshots", style = MaterialTheme.typography.titleMedium)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("${snapshotTitle(comparison.first)} → ${snapshotTitle(comparison.second)}",
                                color = colors.onSurface, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${snapshotDayLabel(comparison.first.created)} → ${snapshotDayLabel(comparison.second.created)}",
                                color = colors.onSurfaceVariant, fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp, lineHeight = 16.sp,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (comparison.diff.added.isNotEmpty()) Text("+${comparison.diff.added.size} added",
                                color = successColor(), fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelMedium)
                            if (comparison.diff.modified.isNotEmpty()) Text("~${comparison.diff.modified.size} modified",
                                color = warningColor(), fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelMedium)
                            if (comparison.diff.removed.isNotEmpty()) Text("−${comparison.diff.removed.size} removed",
                                color = colors.error, fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelMedium)
                        }
                        if (comparison.diff.totalChanges == 0) {
                            Text("No file content changes between these snapshots.", color = colors.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall)
                        } else {
                            Text("Open a file for side-by-side changes.", color = colors.onSurfaceVariant,
                                style = MaterialTheme.typography.labelSmall)
                            SnapshotPaths("Added", comparison.diff.added, "A", enabled = free) { path ->
                                vm.openSnapshotFilePreview(project, comparison.first, comparison.second, path)
                            }
                            SnapshotPaths("Modified", comparison.diff.modified, "M", enabled = free) { path ->
                                vm.openSnapshotFilePreview(project, comparison.first, comparison.second, path)
                            }
                            SnapshotPaths("Removed", comparison.diff.removed, "D", enabled = free) { path ->
                                vm.openSnapshotFilePreview(project, comparison.first, comparison.second, path)
                            }
                        }
                    }
                }
            }
        }
    }

    if (creating) {
        PromptDialog(Prompt("Create snapshot", listOf("Description (optional)"), "Create",
            "Stored on this device only. .git and generated dependency/build folders are excluded. Snapshot files are never executed.") { v ->
            if (allowed()) vm.createSnapshot(project, v.getOrElse(0) { "" })
        }) { creating = false }
    }
    pendingRestore?.let { s ->
        AlertDialog(
            onDismissRequest = { pendingRestore = null },
            title = { Text("Restore snapshot?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Snapshot: ${snapshotTitle(s)}")
                    Text("Date: ${snapshotDayLabel(s.created)}")
                    Text("Files: ${s.fileCount} (${DeviceFormat.bytes(s.totalBytes)}), stored ${DeviceFormat.bytes(snapshotStoredBytes(s))}")
                    Text("The snapshot is validated first. Then a safety checkpoint is created before current files in ${project.termuxPath} are replaced; restore aborts if either fails. .git and excluded generated folders are kept. Snapshot files are not executed. High-risk approval is required.",
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton({
                    val target = s
                    pendingRestore = null
                    if (allowed()) vm.restoreSnapshot(project, target)
                }) { Text("Restore") }
            },
            dismissButton = { TextButton({ pendingRestore = null }) { Text("Cancel") } },
        )
    }
    pendingUndo?.let { s ->
        AlertDialog(
            onDismissRequest = { pendingUndo = null },
            title = { Text("Undo restore?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Restore the safety checkpoint: ${snapshotTitle(s)}")
                    Text("Date: ${snapshotDayLabel(s.created)}")
                    Text("This replaces the current files with the state from before the last restore. The checkpoint is validated first, then a new safety checkpoint is created. .git and excluded generated folders are kept. High-risk approval is required.",
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton({
                    val target = s
                    pendingUndo = null
                    if (allowed()) vm.restoreSnapshot(project, target)
                }) { Text("Restore checkpoint") }
            },
            dismissButton = { TextButton({ pendingUndo = null }) { Text("Cancel") } },
        )
    }
    pendingDelete?.let { s ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete snapshot?") },
            text = {
                Text("Permanently delete \"${snapshotTitle(s)}\" (${snapshotDayLabel(s.created)}, ${s.fileCount} file(s))? The project files are not changed. This cannot be undone.")
            },
            confirmButton = {
                TextButton({
                    val target = s
                    pendingDelete = null
                    if (allowed()) vm.deleteSnapshot(project, target)
                }) { Text("Delete") }
            },
            dismissButton = { TextButton({ pendingDelete = null }) { Text("Cancel") } },
        )
    }
    vm.snapshotFilePreview?.let { state ->
        SnapshotFilePreviewDialog(state) { vm.closeSnapshotFilePreview() }
    }
}

@Composable
private fun PreviewSideNotice(label: String, side: SnapshotPreviewSide) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(colors.surfaceContainerLow)
            .border(outline(), RoundedCornerShape(8.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(label, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
        Text(
            when (side.state) {
                SnapshotPreviewSideState.MISSING -> "File did not exist in this snapshot."
                SnapshotPreviewSideState.LARGE ->
                    "Too large to preview (limit ${TimeMachineLimits.MAX_PREVIEW_BYTES / 1024} KB)."
                SnapshotPreviewSideState.BINARY -> "Binary or non-text file — a text preview is not available."
                SnapshotPreviewSideState.TEXT -> "Text preview is unavailable."
            },
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun DiffCell(
    cell: DiffLine?,
    kind: DiffSideKind,
    modifier: Modifier,
    addedBg: Color,
    addedFg: Color,
    removedBg: Color,
    removedFg: Color,
) {
    val colors = MaterialTheme.colorScheme
    val background = when (kind) {
        DiffSideKind.REMOVED -> removedBg
        DiffSideKind.ADDED -> addedBg
        DiffSideKind.EMPTY -> colors.surfaceContainerLowest
        DiffSideKind.SAME -> Color.Transparent
    }
    val marker = when (kind) {
        DiffSideKind.REMOVED -> "−"
        DiffSideKind.ADDED -> "+"
        else -> ""
    }
    val markerColor = when (kind) {
        DiffSideKind.REMOVED -> removedFg
        DiffSideKind.ADDED -> addedFg
        else -> colors.onSurfaceVariant
    }
    Row(
        modifier.background(background).padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            cell?.number?.toString() ?: "",
            Modifier.width(24.dp),
            color = colors.onSurfaceVariant.copy(alpha = 0.7f),
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            lineHeight = 18.sp,
            textAlign = TextAlign.End,
        )
        Text(
            marker,
            Modifier.width(14.dp),
            color = markerColor,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            textAlign = TextAlign.Center,
        )
        Text(
            cell?.text ?: "",
            Modifier.weight(1f),
            color = colors.onSurface,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            softWrap = true,
        )
    }
}

@Composable
private fun SnapshotFilePreviewDialog(state: SnapshotFilePreviewState, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dark = isSystemInDarkTheme()
    val addedBg = if (dark) Color(0xFF142B1E) else Color(0xFFEAF6EE)
    val addedFg = if (dark) Color(0xFF7DD3A0) else Color(0xFF0F6B2F)
    val removedBg = if (dark) Color(0xFF2F1719) else Color(0xFFFDEDEC)
    val removedFg = if (dark) Color(0xFFF08A8F) else Color(0xFFB42318)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            Modifier.fillMaxWidth().fillMaxHeight(0.96f).padding(4.dp),
            shape = RoundedCornerShape(16.dp),
            color = colors.surface,
            tonalElevation = 0.dp,
            border = outline(),
        ) {
            Column(
                Modifier.fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(state.path, fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 18.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${snapshotTitle(state.first)} → ${snapshotTitle(state.second)}",
                            color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(onDismiss, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant)) { Text("Close") }
                }
                when {
                    state.loading -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = colors.tertiary)
                            Text("Reading snapshot files…", color = colors.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    state.error.isNotBlank() -> Box(Modifier.fillMaxWidth().weight(1f)) {
                        Text(state.error, color = colors.error, style = MaterialTheme.typography.bodySmall)
                    }
                    state.preview != null -> {
                        val preview = state.preview
                        val blocked = preview.old.state == SnapshotPreviewSideState.LARGE ||
                            preview.new.state == SnapshotPreviewSideState.LARGE ||
                            preview.old.state == SnapshotPreviewSideState.BINARY ||
                            preview.new.state == SnapshotPreviewSideState.BINARY
                        if (blocked) {
                            Column(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                PreviewSideNotice("Before · ${snapshotDayLabel(state.first.created)}", preview.old)
                                PreviewSideNotice("After · ${snapshotDayLabel(state.second.created)}", preview.new)
                            }
                        } else {
                            val diff = remember(preview) { sideBySideDiff(preview.old.text, preview.new.text) }
                            Column(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text("+${diff.addedLines} added", color = addedFg,
                                        fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelMedium)
                                    Text("−${diff.removedLines} removed", color = removedFg,
                                        fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelMedium)
                                }
                                if (diff.truncatedOld || diff.truncatedNew) {
                                    Text(
                                        "Long file: showing the first ${TimeMachineLimits.MAX_DIFF_LINES} lines of each version.",
                                        color = warningColor(), style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                                if (diff.addedLines == 0 && diff.removedLines == 0) {
                                    Text("No textual line differences.", color = colors.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall)
                                }
                                Column(
                                    Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(10.dp))
                                        .border(outline(), RoundedCornerShape(10.dp)),
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().background(colors.surfaceContainerLow),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp)) {
                                            Text("Before", style = MaterialTheme.typography.labelMedium)
                                            Text(snapshotDayLabel(state.first.created), color = colors.onSurfaceVariant,
                                                style = MaterialTheme.typography.labelSmall, maxLines = 1,
                                                fontFamily = FontFamily.Monospace)
                                        }
                                        Box(Modifier.width(1.dp).height(36.dp).background(colors.outlineVariant))
                                        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp)) {
                                            Text("After", style = MaterialTheme.typography.labelMedium)
                                            Text(snapshotDayLabel(state.second.created), color = colors.onSurfaceVariant,
                                                style = MaterialTheme.typography.labelSmall, maxLines = 1,
                                                fontFamily = FontFamily.Monospace)
                                        }
                                    }
                                    HorizontalDivider(color = colors.outlineVariant)
                                    LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                                        itemsIndexed(diff.rows) { _, row ->
                                            if (row.collapsedCount > 0) {
                                                Row(
                                                    Modifier.fillMaxWidth().background(colors.surfaceContainerLow)
                                                        .padding(vertical = 8.dp),
                                                    horizontalArrangement = Arrangement.Center,
                                                ) {
                                                    Text(
                                                        "${row.collapsedCount} unchanged lines",
                                                        color = colors.onSurfaceVariant,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontFamily = FontFamily.Monospace,
                                                    )
                                                }
                                            } else {
                                                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                                                    DiffCell(
                                                        row.left, row.leftKind, Modifier.weight(1f).fillMaxHeight(),
                                                        addedBg, addedFg, removedBg, removedFg,
                                                    )
                                                    Box(
                                                        Modifier.width(1.dp).fillMaxHeight()
                                                            .background(colors.outlineVariant)
                                                    )
                                                    DiffCell(
                                                        row.right, row.rightKind, Modifier.weight(1f).fillMaxHeight(),
                                                        addedBg, addedFg, removedBg, removedFg,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Text(
                    "Local snapshots only · never executed",
                    color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}
