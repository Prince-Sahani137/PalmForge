package dev.aienv

import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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

/** Browses and edits a SAF folder the user linked to a project. Every operation stays inside that tree. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SafBrowser(vm: ChatModel, project: Project, treeUri: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val uri = remember(treeUri) { android.net.Uri.parse(treeUri) }
    var relative by remember(treeUri) { mutableStateOf("") }
    var entries by remember(treeUri) { mutableStateOf<List<Workspace.Entry>>(emptyList()) }
    var message by remember(treeUri) { mutableStateOf("") }
    var shown by remember(treeUri) { mutableStateOf<Pair<String, String>?>(null) }
    var prompt by remember { mutableStateOf<Prompt?>(null) }
    val colors = MaterialTheme.colorScheme

    fun refresh() {
        message = ""
        entries = Workspace.list(context, uri, relative)
    }
    LaunchedEffect(relative) { refresh() }
    BackHandler(shown != null) { shown = null }

    Panel {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("Linked folder", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            TextButton(onClose) { Text("Close") }
        }
        Text(Workspace.displayName(context, uri) + (if (relative.isEmpty()) "" else " / $relative"),
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        if (message.isNotEmpty()) Text(message, color = colors.onSurfaceVariant, fontSize = 12.sp)
        val file = shown
        if (file != null) {
            Text(file.first, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
            SelectionContainer {
                Text(file.second, Modifier.horizontalScroll(rememberScrollState()), softWrap = false,
                    fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp)
            }
            Row {
                TextButton({
                    prompt = Prompt("Edit ${file.first}", listOf("Content"), "Save", initial = listOf(file.second)) { v ->
                        val resolved = Workspace.resolve(context, uri, file.first)
                        if (resolved != null && Workspace.write(context, resolved.second, v[0])) {
                            vm.notice = "Saved ${file.first}"
                            shown = file.first to v[0]
                        } else message = "Could not save. The file may be read-only."
                    }
                }) { Text("Edit") }
                TextButton({
                    prompt = Prompt("Delete ${file.first}?", emptyList(), "Delete", "This removes the file from the linked folder.") {
                        val resolved = Workspace.resolve(context, uri, file.first)
                        if (resolved != null && Workspace.delete(context, resolved.second)) {
                            vm.notice = "Deleted ${file.first}"; shown = null; refresh()
                        } else message = "Could not delete the file."
                    }
                }) { Text("Delete") }
                TextButton({ shown = null }) { Text("Back to files") }
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (relative.isNotEmpty()) TextButton({ shown = null; relative = relative.substringBeforeLast('/', "") }) { Text("Up") }
                TextButton({
                    prompt = Prompt("New file in ${relative.ifEmpty { "folder" }}", listOf("File name", "Content"), "Save") { v ->
                        if (v[0].isNotBlank()) {
                            if (Workspace.createFile(context, uri, relative, v[0], v[1]) != null) refresh() else message = "Could not create the file."
                        }
                    }
                }) { Text("New file") }
                TextButton({
                    prompt = Prompt("New folder", listOf("Folder name"), "Create") { v ->
                        if (v[0].isNotBlank()) {
                            if (Workspace.createDir(context, uri, relative, v[0]) != null) refresh() else message = "Could not create the folder."
                        }
                    }
                }) { Text("New folder") }
            }
            if (entries.isEmpty()) Text("This folder is empty.", color = colors.onSurfaceVariant)
            entries.forEach { e ->
                Text(if (e.isDir) "${e.name}/" else e.name, Modifier.fillMaxWidth().clickable {
                    if (e.isDir) { shown = null; relative = if (relative.isEmpty()) e.name else "$relative/${e.name}" }
                    else {
                        val text = Workspace.read(context, e.uri)
                        if (text == null) message = "${e.name} is binary or too large to preview." else shown = (if (relative.isEmpty()) e.name else "$relative/${e.name}") to text
                    }
                }.padding(vertical = 12.dp))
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
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { denied = !it }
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

    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        if (denied) Text("Allow PalmForge to run Termux commands in Android's app settings.", color = colors.error)
        val result = vm.result
        if (project == null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ if (allowed()) newProject = true }, enabled = !vm.working) { Text("New project") }
                TextButton({ if (allowed()) prompt = Prompt("Clone repository", listOf("https:// address", "Name (optional)"), "Clone",
                    "Private repositories work when a GitHub token is saved in Settings.") { v ->
                    if (v[0].isNotBlank()) vm.createProject(v[1], v[0]) { selected = it.id }
                } }, enabled = !vm.working) { Text("Clone repository") }
            }
            if (vm.working) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (result != null && !result.ok) Text(result.text, color = colors.error)
            if (vm.projects.isEmpty()) Text("No projects yet. Create one to give OpenCode its own folder.", color = colors.onSurfaceVariant)
            vm.projects.sortedBy { it.archived }.forEach { p ->
                Panel(Modifier.clickable { selected = p.id; browsing = false }) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name + if (p.archived) " (archived)" else "", style = MaterialTheme.typography.titleMedium)
                            Text(p.termuxPath + (if (p.description.isNotBlank()) " · ${p.description}" else ""),
                                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                        }
                        Text(p.workspaceKind, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        } else {
            TextButton({ selected = ""; browsing = false }) { Text("All projects") }
            Text(project.name, style = MaterialTheme.typography.titleLarge)
            if (project.description.isNotBlank()) Text(project.description, color = colors.onSurfaceVariant)
            Text("Termux folder: ${project.termuxPath} · ${project.workspaceKind} workspace", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            val resume = remember(project.id, project, vm.chats, vm.jobsList, vm.result, vm.working, vm.notice) {
                vm.projectResume(project)
            }
            ProjectResumeCard(project, resume, enabled = !vm.busy) {
                when (val action = projectResumeAction(resume, project.id)) {
                    is ResumeAction.OpenConversation -> if (!vm.busy) { vm.openChat(action.conversationId); toChat() }
                    is ResumeAction.NewChat -> if (!vm.busy) { vm.openChat(null, action.projectId); toChat() }
                }
            }
            Button({ vm.openChat(null, project.id); toChat() }, enabled = !vm.busy) { Text("New chat in project") }
            vm.chats.filter { it.project == project.id && !it.archived }.forEach { c ->
                Panel(Modifier.clickable(enabled = !vm.busy) { vm.openChat(c.id); toChat() }) { Text(c.title, maxLines = 1) }
            }
            fun op(name: String, arg: String = "") { if (allowed()) vm.projectOp(project, name, arg) }
            val free = !vm.working
            val ws = vm.workspaceOf(project)
            Panel {
                Text("Workspace", style = MaterialTheme.typography.titleSmall)
                if (ws != null && ws.sourceUri.isNotEmpty()) {
                    Text("Linked folder: ${Workspace.displayName(context, android.net.Uri.parse(ws.sourceUri))}",
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    Text(if (ws.kind == "managed") "Managed copy active at ${project.termuxPath}" else "Not copied to Termux yet",
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Files", enabled = free) { op("list") }
                Pill("Git status", enabled = free) { op("status") }
                Pill("Changes", enabled = free) { op("diff") }
                Pill("History", enabled = free) { op("log") }
                Pill("Commit", enabled = free) { prompt = Prompt("Commit all changes", listOf("Message"), "Commit") { op("commit", it[0]) } }
                Pill("Details", enabled = free) { prompt = Prompt("Project details", listOf("Name", "Description"), "Save", initial = listOf(project.name, project.description)) { v ->
                    if (v[0].isNotBlank()) vm.updateProject(project.copy(name = v[0].trim(), description = v[1].trim()))
                } }
                Pill(if (project.archived) "Unarchive" else "Archive", enabled = free) { vm.archiveProject(project, !project.archived) }
                Pill("Branches", enabled = free) { op("branches") }
                Pill("Switch branch", enabled = free) { prompt = Prompt("Switch branch", listOf("Branch"), "Switch") { op("switch", it[0]) } }
                Pill("New branch", enabled = free) { prompt = Prompt("New branch", listOf("Name"), "Create") { op("branch", it[0]) } }
                Pill("Set remote", enabled = free) { prompt = Prompt("Set origin", listOf("https:// address"), "Save") { op("remote", it[0]) } }
                Pill("Pull", enabled = free) { op("pull") }
                Pill("Push", enabled = free) { prompt = Prompt("Push this branch?", emptyList(), "Push", "Sends your commits to origin. A saved GitHub token is used if present.") { op("push") } }
                Pill("New file", enabled = free) { prompt = Prompt("New file", listOf("Path", "Content"), "Save") { v ->
                    if (v[0].isNotBlank()) op("write", "${v[0].trim()}\n${v[1]}")
                } }
                Pill("Tools", enabled = free) { op("tools") }
                val testCmd = when (project.projectType) {
                    "node" -> "npm test"
                    "python" -> "python -m unittest discover -v"
                    else -> ""
                }
                Pill("Run tests", enabled = free) {
                    prompt = Prompt("Run tests", listOf("Command"), "Run", "Runs in Termux. You will be asked to approve it.", initial = listOf(testCmd)) {
                        if (it[0].isNotBlank()) op("run", it[0])
                    }
                }
                Pill("Build", enabled = free) {
                    prompt = Prompt("Build project", listOf("Command"), "Run", "Runs in Termux. You will be asked to approve it.",
                        initial = listOf(when (project.projectType) { "node" -> "npm run build"; "python" -> "python -m compileall ."; else -> "" })) {
                        if (it[0].isNotBlank()) op("run", it[0])
                    }
                }
                Pill("Run command", enabled = free) {
                    prompt = Prompt("Run command", listOf("Command"), "Run", "Runs in Termux. It is not limited to this folder.") { op("run", it[0]) }
                }
                Pill("Export ZIP", enabled = free) { op("export") }
                Pill("Activity", enabled = free) { vm.showActivity(project) }
                Pill("Jobs", enabled = free) { vm.showJobs() }
                Pill("Delete", enabled = free && !vm.busy) {
                    prompt = Prompt("Delete ${project.name}?", emptyList(), "Delete",
                        "This permanently removes ${project.termuxPath} and its files. Chats are kept.") {
                        if (allowed()) vm.deleteProject(project) { selected = "" }
                    }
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
                    entries.forEach { line ->
                        val folder = line.startsWith("d")
                        val name = line.substringAfter('\t')
                        val path = if (result.arg.isEmpty()) name else "${result.arg}/$name"
                        Text(if (folder) "$name/" else name,
                            Modifier.fillMaxWidth().clickable { op(if (folder) "list" else "read", path) }.padding(vertical = 12.dp))
                    }
                } else {
                    if (result.op == "read") TextButton({ op("list", result.arg.substringBeforeLast('/', "")) }) { Text("Back to files") }
                    if (result.op == "read" && result.ok) Row {
                        TextButton({ prompt = Prompt("Edit ${result.arg}", listOf("Content"), "Save",
                            initial = listOf(if (result.text == "Done.") "" else result.text)) { op("write", "${result.arg}\n${it[0]}") } }) { Text("Edit") }
                        TextButton({ prompt = Prompt("Delete ${result.arg}?", emptyList(), "Delete", "This cannot be undone here.") { op("remove", result.arg) } }) { Text("Delete file") }
                    }
                    Panel {
                        if (result.op == "run" && result.arg.isNotEmpty()) Text("Command: ${result.arg.take(200)}", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                        if (result.arg.isNotEmpty() && result.op != "run") Text(result.arg, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                        if (result.op == "run") Text(if (result.ok) "Exit code 0" else "Failed", color = if (result.ok) colors.primary else colors.error, style = MaterialTheme.typography.labelMedium)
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

@Composable
private fun ProjectResumeCard(project: Project, resume: ProjectResume, enabled: Boolean, onResume: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Symbol(R.drawable.ic_chat, null, 16, colors.primary)
            Text("Project Resume", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            if (project.archived) Text("Archived", color = colors.error, style = MaterialTheme.typography.labelSmall)
        }
        if (!resume.hasHistory) {
            Text("No project history yet. Resume opens a new chat in this project; nothing is inferred from missing records.",
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        } else {
            Text("Latest conversation", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            val latest = resume.latestConversation
            if (latest != null) {
                Text(latest.title.ifBlank { "Untitled chat" }, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                val time = continueTimeLabel(latest.updated)
                Text(if (time.isEmpty()) "Saved project chat" else "Updated $time",
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            } else {
                Text("No active project conversation. Archived chats are not offered here.",
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            resume.lastActivity?.let { (time, text) ->
                Text("Last recorded activity", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                val stamp = resumeTimeLabel(time)
                Text((if (stamp.isEmpty()) "" else "$stamp · ") + text.take(220),
                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("The activity log records an operation when it starts; it does not confirm the outcome.",
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            }
            if (resume.recentOperations.isNotEmpty()) {
                Text("Recent operations", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                resume.recentOperations.forEach { job ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("${jobOperationLabel(job)} · ${jobStatusLabel(job.status)}", Modifier.weight(1f),
                            color = if (job.status == "failed") colors.error else colors.onSurface,
                            style = MaterialTheme.typography.bodySmall)
                        val time = continueTimeLabel(job.created)
                        if (time.isNotEmpty()) Text(time, color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall)
                    }
                    val command = jobCommand(job)
                    if (command.isNotBlank()) Text(command, color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    else if (job.detail.isNotBlank()) Text(job.detail.lineSequence().first(), color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            resume.latestBuildTestJob?.let { job ->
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
            if (resume.unresolvedJobs.isNotEmpty()) {
                Text("Failed or unfinished work", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                resume.unresolvedJobs.forEach { job ->
                    val command = jobCommand(job)
                    Text("${jobOperationLabel(job)} — ${jobStatusLabel(job.status)}" +
                        if (command.isBlank()) "" else ": $command",
                        color = if (job.status == "failed") colors.error else colors.onSurface,
                        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Text("Suggested next step", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            Text(resume.suggestedNextStep, style = MaterialTheme.typography.bodySmall)
        }
        if (!resume.termuxAvailable) Text("Termux is not installed on this device, so project commands cannot run.",
            color = colors.error, style = MaterialTheme.typography.bodySmall)
        if (!resume.workspaceLinked && project.workspaceKind != "termux") Text("No linked workspace record was found for this project.",
            color = colors.error, style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onResume, enabled = enabled) { Text("Resume") }
            val latest = resume.latestConversation
            Text(if (latest != null) "Opens \"${latest.title.ifBlank { "Untitled chat" }}\"" else "Opens a new chat in this project",
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
