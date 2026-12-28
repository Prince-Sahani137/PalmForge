package dev.aienv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.launch
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import android.os.Build
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import java.util.Calendar

class MainActivity : ComponentActivity() {
    private val model: ChatModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Notify.channels(this)
        NewsJob.schedule(this)
        NewsJob.checkAsync(this)
        setContent { PalmForgeTheme { Surface(Modifier.fillMaxSize()) { App(model) } } }
    }

    override fun onStart() {
        super.onStart()
        Notify.visible = true
        Notify.clearSeen(this)
        model.onAppForeground()
    }

    override fun onStop() {
        Notify.visible = false
        model.onAppBackground()
        super.onStop()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App(vm: ChatModel = viewModel()) {
    var page by remember { mutableStateOf(if (vm.keyed.isEmpty()) "Settings" else "") }
    var picking by remember { mutableStateOf(false) }
    val appContext = LocalContext.current
    val setupSettings = remember { Settings(appContext) }
    var firstSetup by remember { mutableStateOf(!setupSettings.agentSetupSeen) }
    if (firstSetup) AgentSetup(silentIfReady = true,
        onClose = { setupSettings.agentSetupSeen = true; firstSetup = false }, onReady = { vm.connectAgent() })
    // Ask for notifications once the setup screen is out of the way.
    val notifications = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(firstSetup) {
        if (!firstSetup && !Notify.allowed(appContext)) notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    fun go(to: String) { page = to; scope.launch { drawer.close() } }
    var search by remember { mutableStateOf("") }
    var connect by remember { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current
    fun pick(query: String) {
        search = query; picking = true
        vm.loadMissingModels()
    }
    fun provider(arg: String) = CATALOG.firstOrNull { arg.isNotBlank() && (it.id.startsWith(arg, true) || it.name.startsWith(arg, true)) }
    fun run(name: String, arg: String) {
        vm.notice = ""
        when (name) {
            "/new" -> vm.openChat(null)
            "/model" -> pick(arg)
            "/provider" -> provider(arg)?.let { pick(it.name) } ?: run { connect = ""; page = "Settings" }
            "/connect" -> { connect = provider(arg)?.id.orEmpty(); page = "Settings" }
            "/compact" -> vm.compact()
            "/rename" -> if (arg.isBlank()) vm.notice = "Type the new name after /rename." else vm.renameCurrent(arg)
            "/archive" -> vm.archiveCurrent()
            "/copy" -> vm.messages.lastOrNull { it.role == "assistant" }?.let { clipboard.setText(AnnotatedString(it.text)) }
            "/chat" -> vm.selectAgent(false)
            "/opencode" -> vm.selectAgent(true)
            "/remember" -> vm.remember(arg)
            "/memory" -> vm.showMemory(arg)
            "/forget" -> vm.forget(arg)
            "/phone" -> page = "Phone"
            "/settings" -> { connect = ""; page = "Settings" }
            "/messaging" -> page = "Messaging"
            "/device" -> page = "Device mode"
            else -> vm.notice = "Unknown command. Type / to see the list."
        }
    }
    val title = vm.chats.firstOrNull { vm.messages.isNotEmpty() && it.id == vm.currentChat }?.title
        ?: vm.messages.firstOrNull()?.text?.take(60) // a new chat is not in the list yet
    val colors = MaterialTheme.colorScheme
    val stateHolder = rememberSaveableStateHolder()
    val editorProject = vm.projects.firstOrNull { it.id == vm.editorProjectId } ?: vm.project
    BackHandler(page.isNotEmpty() && !vm.editorOpen) { page = "" }
    BackHandler(drawer.isOpen && !vm.editorOpen) { scope.launch { drawer.close() } }
    ModalNavigationDrawer(drawerState = drawer, gesturesEnabled = !vm.editorOpen, drawerContent = {
        ModalDrawerSheet(Modifier.width(300.dp), drawerContainerColor = colors.surfaceContainerLow) {
            Drawer(vm, page, { id -> vm.openChat(id); go("") }, ::go)
        }
    }) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            stateHolder.SaveableStateProvider(if (vm.editorOpen && editorProject != null) "editor" else "main") {
            if (vm.editorOpen && editorProject != null) {
                EditorScreen(vm, editorProject)
            } else {
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (page.isEmpty()) IconAction(R.drawable.ic_menu, "Open navigation drawer") { vm.refreshChats(); scope.launch { drawer.open() } }
                else IconAction(R.drawable.ic_back, "Back to chat") { page = "" }
                Box(Modifier.weight(1f), Alignment.Center) {
                    if (page.isNotEmpty()) Text(page, style = MaterialTheme.typography.titleMedium)
                    else Column(Modifier.clip(CardShape).clickable { pick("") }.padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(title ?: vm.project?.name ?: "PalmForge", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(listOfNotNull(vm.project?.name, shownModel(vm).ifEmpty { "Choose a model" }).joinToString(" · "), Modifier.weight(1f, fill = false), color = colors.onSurfaceVariant,
                                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Symbol(R.drawable.ic_chevron, null, 16, colors.onSurfaceVariant)
                        }
                    }
                }
                if (page.isEmpty()) {
                    IconAction(R.drawable.ic_new_chat, "New chat") { vm.openChat(null, vm.projectId) }
                    if (vm.messages.isNotEmpty()) ChatOptions(vm, title.orEmpty(), ::run)
                } else Spacer(Modifier.width(48.dp))
            }
            if (page.isEmpty() && vm.messages.isNotEmpty()) HorizontalDivider(color = colors.outlineVariant)
            Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
                if (vm.notice.isNotEmpty()) Row(Modifier.padding(top = 8.dp).fillMaxWidth().clip(CardShape)
                    .background(colors.surfaceContainer), verticalAlignment = Alignment.CenterVertically) {
                    Text(vm.notice, Modifier.weight(1f).heightIn(max = 120.dp).verticalScroll(rememberScrollState())
                        .padding(start = 12.dp, top = 12.dp, bottom = 12.dp),
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    TextButton({ vm.notice = "" }) { Text("Dismiss") }
                }
                if (page != "Settings") vm.update?.let { next ->
                    Row(Modifier.fillMaxWidth().clip(CardShape).background(colors.surfaceContainer).padding(start = 12.dp),
                        Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        Text(UpdateState.text.ifEmpty { "PalmForge ${next.version} is available" }, Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        TextButton({ vm.openUpdate() }) { Text("View update") }
                    }
                }
                Agent.asks.firstOrNull { it.chat != vm.currentChat || page.isNotEmpty() }?.let { ask ->
                    Row(Modifier.fillMaxWidth().clip(CardShape).background(colors.surfaceContainer)
                        .clickable { vm.openChat(ask.chat); page = "" }.padding(12.dp),
                        Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        Symbol(R.drawable.ic_shield, null, 18, warningColor())
                        Text("Approval needed in “${vm.chatTitle(ask.chat)}”", Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("Open", color = colors.primary, style = MaterialTheme.typography.labelMedium)
                    }
                }
                when (page) {
                    "Settings" -> Setup(vm, connect)
                    "Phone" -> Phone()
                    "Projects" -> Projects(vm) { page = "" }
                    "Integrations" -> Integrations(vm)
                    "Memory" -> MemoryScreen(vm)
                    "Messaging" -> MessagingScreen(vm)
                    "Device mode" -> DeviceScreen(vm)
                    else -> Chat(vm, ::run)
                }
            }
            }
            }
        }
    }
    if (picking) ModalBottomSheet({ picking = false }, containerColor = colors.surfaceContainerLow) {
        Picker(vm, search, { picking = false; connect = ""; page = "Settings" }) { picking = false }
    }
    vm.pending?.let { p ->
        val remaining = (p.expiresAt - System.currentTimeMillis()).coerceAtLeast(0L)
        LaunchedEffect(p.id, remaining) {
            kotlinx.coroutines.delay(remaining)
            vm.expireApprovals()
        }
        var details by rememberSaveable(p.id) { mutableStateOf(false) }
        val req = p.request
        AlertDialog(
            onDismissRequest = { vm.denyPending(p.id) },
            title = { Text("Allow this action?") },
            text = {
                Column(
                    Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("Requester: ${req.app}" + if (req.category.isNotEmpty()) " · ${req.category}" else "" +
                        if (req.tool.isNotEmpty()) " · ${req.tool}" else "")
                    Text("Session: ${p.sessionKey}", color = colors.onSurfaceVariant, fontSize = 12.sp)
                    Text("Risk: ${req.risk}", color = if (req.risk == RiskLevel.HIGH) colors.error else colors.onSurfaceVariant)
                    Text(req.riskExplanation(), color = colors.onSurfaceVariant, fontSize = 12.sp)
                    if (req.integration.isNotEmpty()) Text("Integration: ${req.integration}", color = colors.onSurfaceVariant, fontSize = 12.sp)
                    Text("Working directory: ${req.cwd.ifEmpty { "(not set)" }}", color = colors.onSurfaceVariant, fontSize = 12.sp)
                    Text("Full request:", style = MaterialTheme.typography.titleSmall)
                    SelectionContainer {
                        Text(p.label, modifier = Modifier.fillMaxWidth(), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                    }
                    Text("Target / affected resources:", style = MaterialTheme.typography.titleSmall)
                    SelectionContainer {
                        Text(req.target.ifEmpty { "(none specified)" }, modifier = Modifier.fillMaxWidth(),
                            fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    }
                    TextButton({ details = !details }) { Text(if (details) "Hide full details" else "Show full details") }
                    if (details) {
                        SelectionContainer {
                            Text(buildString {
                                appendLine("Request ID: ${p.id}")
                                appendLine("Application: ${req.app}")
                                appendLine("Project: ${req.projectId.ifEmpty { "(none)" }}")
                                appendLine("Integration: ${req.integration.ifEmpty { "(none)" }}")
                                appendLine("Tool: ${req.tool.ifEmpty { "(none)" }}")
                                appendLine("Category: ${req.category.ifEmpty { "(none)" }}")
                                appendLine("Risk: ${req.risk.name}")
                                appendLine("Working directory: ${req.cwd.ifEmpty { "(not set)" }}")
                                appendLine("Target:\n${req.target.ifEmpty { "(none)" }}")
                                appendLine("Label:\n${p.label}")
                                appendLine("Created: ${p.createdAt} · Expires: ${p.expiresAt}")
                                append("Binding key: ${p.operationKey.replace("\u0000", " | ")}")
                            }, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        }
                    }
                    if (vm.pendingApprovals.size > 1) Text("${vm.pendingApprovals.size - 1} more request(s) waiting.",
                        color = colors.onSurfaceVariant, fontSize = 11.sp)
                    Text(
                        if (canRememberApproval(req)) "Always allow covers only this exact action in this scope."
                        else "This action always needs approval and cannot be remembered.",
                        color = colors.onSurfaceVariant, fontSize = 11.sp,
                    )
                }
            },
            confirmButton = { Button({ vm.approvePending(false, p.id) }) { Text("Allow once") } },
            dismissButton = {
                Row {
                    if (canRememberApproval(req)) TextButton({ vm.approvePending(true, p.id) }) { Text("Always allow") }
                    TextButton({ vm.denyPending(p.id) }) { Text("Deny") }
                }
            },
        )
    }
}

@Composable
private fun RenameDialog(initial: String, dismiss: () -> Unit, rename: (String) -> Unit) {
    var draft by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Rename chat") },
        text = { OutlinedTextField(draft, { draft = it }, singleLine = true) },
        confirmButton = { TextButton({ rename(draft); dismiss() }) { Text("Rename") } },
        dismissButton = { TextButton(dismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ChatOptions(vm: ChatModel, title: String, run: (String, String) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    Box {
        IconAction(R.drawable.ic_more, "Conversation options") { menu = true }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text("Rename") }, { menu = false; renaming = true })
            DropdownMenuItem({ Text("Copy last reply") }, { menu = false; run("/copy", "") })
            DropdownMenuItem({ Text("Compact") }, { menu = false; run("/compact", "") }, enabled = !vm.busy)
            DropdownMenuItem({ Text("Archive") }, { menu = false; run("/archive", "") }, enabled = !vm.busy)
        }
    }
    if (renaming) RenameDialog(title, { renaming = false }) { vm.renameCurrent(it) }
}

private fun group(updated: Long): String {
    val day = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }
    if (updated >= day.timeInMillis) return "Today"
    day.add(Calendar.DAY_OF_YEAR, -7)
    return if (updated >= day.timeInMillis) "Previous 7 days" else "Older"
}

@Composable
private fun Drawer(vm: ChatModel, page: String, open: (String?) -> Unit, go: (String) -> Unit) {
    var search by remember { mutableStateOf("") }
    var archived by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val shown = vm.chats.filter { it.archived == archived && it.title.contains(search.trim(), true) }
    Column(Modifier.fillMaxHeight()) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
            Button({ open(null) }, Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = CardShape) {
                Symbol(R.drawable.ic_new_chat, null, 18)
                Spacer(Modifier.width(8.dp))
                Text("New chat")
            }
            Row(Modifier.fillMaxWidth().clip(CardShape).background(colors.surfaceContainer)
                .border(outline(), CardShape).padding(horizontal = 12.dp, vertical = 12.dp),
                Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Symbol(R.drawable.ic_search, null, 18, colors.onSurfaceVariant)
                BasicTextField(search, { search = it }, Modifier.weight(1f), singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary),
                    decorationBox = { inner ->
                        if (search.isEmpty()) Text("Search conversations", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        inner()
                    })
            }
            Segmented(listOf("Chats", "Archived"), if (archived) "Archived" else "Chats") { archived = it == "Archived" }
        }
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            if (shown.isEmpty()) item {
                Text(if (search.isNotBlank()) "No matching chats." else if (archived) "No archived chats." else "No chats yet.",
                    Modifier.padding(12.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            itemsIndexed(shown, key = { _, c -> c.id }) { i, c ->
                val label = group(c.updated)
                Column {
                    if (i == 0 || group(shown[i - 1].updated) != label) Text(label, Modifier.padding(start = 12.dp, top = 12.dp, bottom = 4.dp),
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                    ChatRow(vm, c, vm.messages.isNotEmpty() && c.id == vm.currentChat) { open(c.id) }
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        // Tools sit in a grid at the bottom so the chat list keeps most of the height.
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), Arrangement.spacedBy(4.dp)) {
            listOf(
                listOf(Triple(R.drawable.ic_folder, "Projects", "Projects"), Triple(R.drawable.ic_commands, "Memory", "Memory"),
                    Triple(R.drawable.ic_terminal, "Integrations", "Integrations")),
                listOf(Triple(R.drawable.ic_chat, "Messaging", "Messaging"), Triple(R.drawable.ic_shield, "Device", "Device mode"),
                    Triple(R.drawable.ic_phone, "Phone", "Phone")),
            ).forEach { row ->
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
                    row.forEach { (icon, label, target) ->
                        ToolTile(icon, label, page == target, Modifier.weight(1f)) { go(target) }
                    }
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Image(painterResource(R.drawable.logo), null, Modifier.size(32.dp))
            Column(Modifier.weight(1f)) {
                Text(Build.MODEL, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                val status = vm.agentStatus()
                Row(Modifier, Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).background(if (status == "Ready") successColor() else colors.outline, CircleShape))
                    Text(if (status.startsWith("Termux")) status else "Termux · $status",
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                }
            }
            IconAction(R.drawable.ic_settings, "Settings") { go("Settings") }
        }
    }
}

@Composable
private fun ToolTile(icon: Int, label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(modifier.clip(CardShape).background(if (selected) c.surfaceContainerHighest else Color.Transparent)
        .clickable(onClick = onClick).padding(vertical = 10.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
        Symbol(icon, null, 20, if (selected) c.tertiary else c.onSurfaceVariant)
        Text(label, style = MaterialTheme.typography.labelSmall, color = if (selected) c.onSurface else c.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ChatRow(vm: ChatModel, c: Conversation, selected: Boolean, open: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(CardShape).background(if (selected) colors.surfaceContainerHigh else Color.Transparent),
        verticalAlignment = Alignment.CenterVertically) {
        Text(c.title, Modifier.weight(1f).clickable(onClick = open).padding(12.dp),
            color = if (selected) colors.onSurface else colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (vm.isRunning(c.id)) {
            if (Agent.asks.any { it.chat == c.id }) Symbol(R.drawable.ic_shield, "Needs approval", 16, warningColor())
            else CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = colors.tertiary)
        }
        Box {
            IconAction(R.drawable.ic_more, "Options for ${c.title}", tint = colors.onSurfaceVariant) { menu = true }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Rename") }, { menu = false; renaming = true })
                DropdownMenuItem({ Text(if (c.archived) "Unarchive" else "Archive") },
                    { menu = false; vm.archiveChat(c.id, !c.archived) }, enabled = !vm.isRunning(c.id))
                if (vm.isRunning(c.id)) DropdownMenuItem({ Text("Stop") }, { menu = false; vm.stop(c.id) })
                DropdownMenuItem({ Text("Delete") }, { menu = false; deleting = true }, enabled = !vm.isRunning(c.id))
            }
        }
    }
    if (renaming) RenameDialog(c.title, { renaming = false }) { vm.renameChat(c.id, it) }
    if (deleting) Confirm("Delete this chat?", c.title, "Delete", { deleting = false }) { vm.deleteChat(c.id) }
}

private val LISTS = setOf("/model", "/provider", "/connect")

private class Option(val title: String, val detail: String, val pick: () -> Unit)

/** The list above the message box: commands first, then the chosen command's options. */
@Composable
private fun Suggestions(vm: ChatModel, draft: String, edit: (String) -> Unit, run: (String, String) -> Unit) {
    if (!draft.startsWith("/")) return
    val name = draft.substringBefore(' ')
    val words = draft.substringAfter(' ', "").split(' ').filter { it.isNotEmpty() }
    fun matches(text: String) = words.all { text.contains(it, true) }
    LaunchedEffect(name) { if (name == "/model") vm.loadMissingModels() }
    val options = if (' ' !in draft) COMMANDS.filter { it.first.startsWith(draft, true) }.map { (command, about, list) ->
        Option(command, about) {
            if (command == "/help") edit("/") else if (list) edit("$command ") else { edit(""); run(command, "") }
        }
    } else when (name) {
        "/model" -> CATALOG.flatMap { p ->
            vm.catalog[p.id].orEmpty().filter { matches("${p.name} $it") }.map { id ->
                Option(id, "${p.name} · ${costStatus(p.id, id).label}") { vm.choose(p.id, id); edit("") }
            }
        }
        "/provider" -> CATALOG.filter { it.id in vm.keyed && matches(it.name) }.map { p ->
            Option(p.name, "${vm.catalog[p.id].orEmpty().size} models") { edit("/model ${p.name} ") }
        }
        "/connect" -> CATALOG.filter { matches(it.name) }.map { p ->
            Option(p.name, if (p.id in vm.keyed) "Connected" else p.tier.label) { edit(""); run("/connect", p.id) }
        }
        else -> return
    }
    LazyColumn(Modifier.heightIn(max = 240.dp).fillMaxWidth().clip(CardShape)
        .background(MaterialTheme.colorScheme.surfaceContainerLow).border(outline(), CardShape)) {
        if (options.isEmpty()) item {
            Text(if (name == "/connect") "No match." else "Nothing here. Add a key with /connect.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(options) { o ->
            Column(Modifier.fillMaxWidth().clickable(onClick = o.pick).padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(o.title)
                Text(o.detail, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            }
        }
    }
}

/** The model the next message in this chat goes to. */
private fun shownModel(vm: ChatModel) = if (vm.agentSelected) vm.openCodeModel.ifEmpty { vm.model } else vm.model

private data class Choice(val provider: String, val id: String, val name: String, val detail: String, val free: Boolean)

@Composable
private fun Picker(vm: ChatModel, initial: String, providers: () -> Unit, close: () -> Unit) {
    var query by remember { mutableStateOf(initial) }
    var filter by remember { mutableStateOf("All") }
    val all = CATALOG.flatMap { p ->
        vm.catalog[p.id].orEmpty().map { id ->
            val cost = costStatus(p.id, id)
            Choice(p.id, id, id, p.name, cost == CostStatus.FREE_CONFIRMED)
        }
    }
    val typed = if (query.isBlank()) emptyList() else vm.keyed.filter { vm.catalog[it].isNullOrEmpty() }.map {
        Choice(it, query.trim(), "Use \"${query.trim()}\"", providerFor(it).name,
            costStatus(it, query.trim()) == CostStatus.FREE_CONFIRMED)
    }
    val shown = (typed + all.filter { (it.id.contains(query, true) || it.name.contains(query, true) || it.detail.contains(query, true)) }).filter {
        when (filter) { "Free only" -> it.free; "Custom" -> it.provider == CUSTOM; else -> true }
    }
    // Selected provider first, then Custom, then catalogue order. Free models lead each group.
    val groups = shown.groupBy { it.provider }.entries.sortedBy { if (it.key == vm.providerId) 0 else if (it.key == CUSTOM) 1 else 2 }
    val colors = MaterialTheme.colorScheme
    LaunchedEffect(Agent.ready) { vm.loadOwnModels() }
    val own = vm.ownModels.filter { (filter == "All" || (filter == "Free only" && it.free)) &&
        (it.ref.contains(query, true) || it.name.contains(query, true)) }
    Column(Modifier.fillMaxHeight(0.8f).padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Select model", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            Pill("Providers", icon = R.drawable.ic_settings, onClick = providers)
        }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search models") },
            singleLine = true, shape = RoundedCornerShape(10.dp))
        Row(Modifier, Arrangement.spacedBy(8.dp)) {
            listOf("All", "Free only", "Custom").forEach { f -> Pill(f, filter == f) { filter = f } }
        }
        if (shown.isEmpty() && own.isEmpty()) Text(if (filter == "Custom") "Add your server under Providers, then Custom." else if (vm.keyed.isEmpty()) "Add a provider key first." else "No models to show.", color = colors.onSurfaceVariant)
        if (shown.isEmpty() && own.isEmpty() && (filter == "Custom" || vm.keyed.isEmpty())) Button(providers) { Text("Set up a provider") }
        if (filter != "Custom" && !Agent.ready) OutlinedButton({ vm.connectAgent() }, Modifier.fillMaxWidth(),
            enabled = !vm.busy && !vm.starting) { Text(if (vm.starting) "Starting OpenCode…" else "Start OpenCode to see its models") }
        LazyColumn {
            if (filter != "Custom" && Agent.ready) item {
                Text("OpenCode · Agent mode only", Modifier.padding(top = 8.dp, bottom = 4.dp),
                    color = colors.primary, style = MaterialTheme.typography.labelLarge)
                Text(if (vm.ownModels.isEmpty()) "OpenCode listed none. In Termux, run opencode, type /connect and choose OpenCode, then restart the server here."
                    else "Free models may keep your prompts and code, and some use them for training.",
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            items(own) { m ->
                Row(Modifier.fillMaxWidth().clickable { vm.useOpenCodeModel(m.ref); close() }.padding(vertical = 12.dp),
                    Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                        Text(m.name, style = MaterialTheme.typography.titleSmall)
                        Text(if (m.free) "Free" else "Paid or unconfirmed", color = if (m.free) colors.primary else colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (vm.openCodeModel == m.ref) Symbol(R.drawable.ic_check, "Selected", tint = colors.primary)
                }
                HorizontalDivider(color = colors.outlineVariant)
            }
            groups.forEach { (provider, models) ->
            item {
                Text("${providerFor(provider).name} · ${models.size}", Modifier.padding(top = 16.dp, bottom = 4.dp),
                    color = colors.primary, style = MaterialTheme.typography.labelLarge)
            }
            items(models.sortedByDescending { it.free }) { c ->
                val selected = c.id == vm.model && c.provider == vm.providerId && !(vm.agentSelected && vm.openCodeModel.isNotEmpty())
                val cost = costStatus(c.provider, c.id)
                Row(Modifier.fillMaxWidth().clickable { vm.choose(c.provider, c.id); close() }.padding(vertical = 12.dp),
                    Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                        Text(c.name, style = MaterialTheme.typography.titleSmall)
                        Text(cost.label, color = if (c.free) colors.primary else colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (selected) Symbol(R.drawable.ic_check, "Selected", tint = colors.primary)
                }
                HorizontalDivider(color = colors.outlineVariant)
            }
            }
        }
    }
}

@Composable
fun ColumnScope.Setup(vm: ChatModel, initial: String) {
    var open by remember(initial) { mutableStateOf(initial) }
    var tab by remember(initial) { mutableStateOf("Providers") }
    var freeOnly by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp), Arrangement.spacedBy(12.dp)) {
        Segmented(listOf("Providers", "Agent", "Security"), tab) { tab = it }
        if (tab == "Agent") {
            Panel {
                Text("Coding agent", style = MaterialTheme.typography.titleMedium)
                Text("OpenCode runs in Termux. Install it once; restart it after changing providers.",
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                OpenCodeInstall()
                OutlinedButton({ vm.stopServer() }, enabled = !vm.busy && !vm.agentRunning) { Text("Stop OpenCode server") }
            }
            Panel {
                Text("Runtime", style = MaterialTheme.typography.titleMedium)
                RuntimeSupervisor.all().forEach { (component, state) ->
                    Column {
                        Row(Modifier.fillMaxWidth()) {
                            Text(component.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            Text("${state.state}", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        }
                        if (state.detail.isNotEmpty()) Text("${state.detail}", color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            GitCredentialCard(vm)
        }
        if (tab == "Security") SecuritySettings(vm)
        if (tab == "Providers") {
            Text("Model providers", style = MaterialTheme.typography.titleMedium)
            Text("Add a key for as many as you like. Terms checked $CHECKED.", color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search providers") },
                singleLine = true, shape = CardShape)
            Pill("Free only", freeOnly) { freeOnly = !freeOnly }
            val (connected, others) = CATALOG.filter { it.name.contains(search.trim(), true) }
                .filter { it.id in vm.keyed || !freeOnly || it.tier == Tier.FREE_MODELS || it.tier == Tier.FREE_TIER }
                .partition { it.id in vm.keyed }
            if (connected.isEmpty() && others.isEmpty()) Text("No provider matches.", color = colors.onSurfaceVariant)
            listOf("Connected" to connected, "Add a provider" to others).forEach { (heading, list) ->
                if (list.isNotEmpty()) Text("$heading (${list.size})", style = MaterialTheme.typography.labelLarge, color = colors.primary)
                list.forEach { p ->
                    key(p.id) { ProviderCard(vm, p, open == p.id) { open = if (open == p.id) "" else p.id } }
                }
            }
        }
        UpdatePanel(vm)
    }
}

@Composable
private fun UpdatePanel(vm: ChatModel) {
    val colors = MaterialTheme.colorScheme
    Panel {
        Text("App updates", style = MaterialTheme.typography.titleMedium)
        Text("Installed: ${vm.version}" + (vm.update?.let { " · ${it.version} available" } ?: ""),
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        vm.update?.notes?.takeIf { it.isNotEmpty() }?.let {
            Text(it, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                maxLines = 8, overflow = TextOverflow.Ellipsis)
        }
        if (UpdateState.text.isNotEmpty()) Text(UpdateState.text, style = MaterialTheme.typography.bodySmall)
        Row(Modifier, Arrangement.spacedBy(8.dp)) {
            if (vm.update != null) Button({ vm.openUpdate() }) { Text("View update") }
            OutlinedButton({ vm.checkForUpdate(asked = true) }) { Text("Check now") }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Check GitHub when the app opens", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Switch(vm.updateCheck, { vm.setAutoUpdateCheck(it) })
        }
    }
}

@Composable
private fun SecuritySettings(vm: ChatModel) {
    val colors = MaterialTheme.colorScheme
    var revoking by remember { mutableStateOf(false) }
    Panel {
        Text("Emergency stop", style = MaterialTheme.typography.titleMedium)
        Text("Stops OpenCode, the current reply, Telegram and WhatsApp. Nothing is deleted. Project commands keep running.",
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        // Red in both themes, and no confirmation: stopping has to be one tap.
        Button({ vm.emergencyStop() }, Modifier.fillMaxWidth().heightIn(min = 56.dp), shape = CardShape,
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F), contentColor = Color.White)) {
            Symbol(R.drawable.ic_stop, null, 20)
            Spacer(Modifier.width(8.dp))
            Text("Emergency stop", style = MaterialTheme.typography.titleMedium)
        }
    }
    Panel {
        Text("Approvals", style = MaterialTheme.typography.titleMedium)
        if (vm.policies.isEmpty() && vm.allowed.isEmpty()) Text("Nothing saved. PalmForge asks every time.",
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        if (vm.policies.isNotEmpty()) {
            Text("Saved approvals (${vm.policies.size})", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            vm.policies.take(20).forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(p.describe(), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    TextButton({ vm.revokePolicy(p.id) }) { Text("Revoke") }
                }
            }
        }
        if (vm.allowed.isNotEmpty()) {
            Text("Always allowed: ${vm.allowed.joinToString { it.substringAfter('\n').replace('\n', ' ') + " (in " + it.substringBefore('\n') + ")" }}",
                style = MaterialTheme.typography.bodySmall)
            TextButton({ vm.resetAllowed() }) { Text("Ask me again") }
        }
        OutlinedButton({ revoking = true }) { Text("Revoke all approvals", color = colors.error) }
    }
    Panel {
        Text("Approval timeout", style = MaterialTheme.typography.titleMedium)
        Text("How long a request waits for your answer. Applies to new requests.",
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        var current by remember { mutableStateOf(vm.settings.editorApprovalTtlMinutes.toString()) }
        var ttlText by remember { mutableStateOf(current) }
        var ttlError by remember { mutableStateOf("") }
        fun apply(minutes: Long) {
            vm.setApprovalTtlMinutes(minutes)
            current = minutes.toString(); ttlText = current; ttlError = ""
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(5L, 15L, 60L).forEach { m -> Pill("$m min", current == m.toString()) { apply(m) } }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = ttlText,
                onValueChange = { input -> ttlText = input.filter { it.isDigit() }.take(4); ttlError = "" },
                modifier = Modifier.weight(1f),
                label = { Text("Minutes (1–1440)") },
                singleLine = true,
                shape = CardShape,
            )
            Button({
                val minutes = ttlText.toLongOrNull()
                if (minutes == null || minutes !in 1L..1440L) ttlError = "Enter a number from 1 to 1440 minutes."
                else apply(minutes)
            }) { Text("Save") }
        }
        if (ttlError.isNotEmpty()) Text(ttlError, color = colors.error, style = MaterialTheme.typography.labelSmall)
    }
    if (revoking) Confirm("Revoke all approvals?", "PalmForge will ask again before every action.", "Revoke",
        { revoking = false }) { vm.revokeAllPermissions() }
}

@Composable
private fun GitCredentialCard(vm: ChatModel) {
    var token by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(vm.settings.hasSecret("git:github")) }
    Panel {
    Text("Git credentials", style = MaterialTheme.typography.titleMedium)
    Text("GitHub personal access token for clone, pull and push. It is encrypted in the vault and given to Git only through a helper, never in the URL or command line.",
        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
    OutlinedTextField(token, { token = it }, Modifier.fillMaxWidth(),
        label = { Text(if (saved) "Replace GitHub token (saved)" else "GitHub token (optional)") },
        singleLine = true, shape = CardShape, visualTransformation = PasswordVisualTransformation())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({ if (token.isNotBlank()) { vm.settings.setSecret("git:github", token.trim()); token = ""; saved = true; vm.notice = "GitHub token saved." } }) { Text("Save token") }
        if (saved) TextButton({ vm.settings.removeSecret("git:github"); saved = false; vm.notice = "GitHub token removed." }) { Text("Remove") }
    }
    }
}

@Composable
private fun ProviderCard(vm: ChatModel, p: ProviderInfo, expanded: Boolean, toggle: () -> Unit) {
    val links = LocalUriHandler.current
    var key by remember { mutableStateOf("") }
    var url by remember { mutableStateOf(vm.settings.customUrl) }
    val saved = p.id in vm.keyed
    var removing by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainerLow)
        .border(outline(), CardShape).padding(horizontal = 14.dp)) {
        Row(Modifier.fillMaxWidth().clickable { toggle() }.padding(vertical = 14.dp), Arrangement.spacedBy(10.dp),
            Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(if (saved) successColor() else MaterialTheme.colorScheme.outlineVariant, CircleShape))
            Column(Modifier.weight(1f)) {
                Text(p.name, style = MaterialTheme.typography.titleSmall)
                Text(if (saved) "${p.tier.label} · key saved" else p.tier.label,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            }
            Text(if (expanded) "Close" else if (saved) "Manage" else "Add key",
                color = accentColor(), style = MaterialTheme.typography.labelMedium)
        }
        if (expanded) {
            Text(p.note, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            vm.usage[p.id]?.takeIf { it.isNotEmpty() }?.let { Text(it, fontSize = 13.sp) }
            Row {
                if (p.keyPage.isNotEmpty()) TextButton({ links.openUri(p.keyPage) }) { Text("Get a key") }
                if (p.docs.isNotEmpty()) TextButton({ links.openUri(p.docs) }) { Text("Terms") }
            }
            if (p.id == CUSTOM) OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), label = { Text("Base URL") },
                singleLine = true, shape = CardShape)
            OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(),
                label = { Text(if (saved) "Replace key (optional)" else "API key") }, singleLine = true,
                shape = CardShape, visualTransformation = PasswordVisualTransformation())
            Row(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                Button({ vm.saveKey(p.id, url, key); key = "" }) { Text(if (saved) "Check again" else "Save and check") }
                if (saved) TextButton({ removing = true }) { Text("Remove") }
            }
        }
    }
    if (removing) Confirm("Remove the ${p.name} key?", "You will need to paste it again to use this provider.", "Remove",
        { removing = false }) { vm.removeKey(p.id) }
}

private val STARTERS = listOf(
    "Inspect a project" to "Inspect the project in this folder and explain how it is organised.",
    "Refactor Compose UI" to "Refactor my Compose UI to make it cleaner.",
    "Run the tests" to "Run the tests and explain any failures.",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.Chat(vm: ChatModel, run: (String, String) -> Unit) {
    var field by remember { mutableStateOf(TextFieldValue()) }
    val draft = field.text
    // Text set by the app puts the cursor at the end.
    fun setDraft(text: String) { field = TextFieldValue(text, TextRange(text.length)) }
    val colors = MaterialTheme.colorScheme
    if (vm.messages.isEmpty() && vm.partial.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
            Image(painterResource(R.drawable.logo), "PalmForge", Modifier.size(56.dp))
            Text("PalmForge", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            Text("Chat with your projects, or let OpenCode Agent edit files and run commands.",
                Modifier.widthIn(max = 280.dp), color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
            Column(Modifier.widthIn(max = 360.dp).fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                STARTERS.forEach { (label, prompt) ->
                    Column(Modifier.fillMaxWidth().clip(CardShape).background(colors.surfaceContainerLow)
                        .border(outline(), CardShape).clickable { setDraft(prompt) }.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Text(label, style = MaterialTheme.typography.titleSmall)
                        Text(prompt, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Text("Type / to see all commands.", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
        }
    } else LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 4.dp), reverseLayout = true) {
        if (vm.partial.isNotEmpty()) item(key = "partial") { Bubble(Message("assistant", vm.partial, if (vm.agentMode) "OpenCode" else vm.model)) }
        itemsIndexed(vm.messages.asReversed(), key = { i, _ -> vm.messages.size - i }) { _, m -> Bubble(m) }
    }
    val asks = Agent.asks.filter { it.chat == vm.currentChat }
    if (asks.isNotEmpty()) Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        asks.forEach { ask -> Approval(vm, ask) }
    }
    val context = LocalContext.current
    var setup by remember { mutableStateOf(false) }
    if (setup) AgentSetup(silentIfReady = false, onClose = { setup = false }, onReady = { vm.connectAgent() })
    if (vm.agentSelected) Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        val status = vm.agentStatus()
        Box(Modifier.size(8.dp).background(if (status == "Ready") colors.tertiary else colors.outline, CircleShape))
        val elsewhere = vm.runningCount - if (vm.busy) 1 else 0
        Text("OpenCode Agent · $status" + if (elsewhere > 0) " · $elsewhere in other chats" else "", Modifier.weight(1f).padding(start = 8.dp),
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
        TextButton({
            if (Device.termuxInstalled(context) && Device.termuxPermission(context)) vm.connectAgent() else setup = true
        }, enabled = !vm.busy && !vm.agentRunning && !vm.starting) { Text(if (Agent.ready) "Restart" else "Start") }
        if (Agent.ready && !vm.agentRunning) TextButton({ vm.stopServer() }, enabled = !vm.busy) { Text("Stop") }
    }
    Suggestions(vm, draft, ::setDraft, run)
    selectContinueTarget(vm.chats, vm.projects, vm.projectId)?.let { target ->
        if (shouldShowContinue(target, vm.messages.isNotEmpty(), vm.busy || vm.partial.isNotEmpty(), draft)) {
            ContinueRow(target, enabled = !vm.starting && !vm.working) {
                vm.openChat(target.conversation.id)
            }
        }
    }

    fun submit() {
        val command = parseCommand(draft)
        if (vm.busy) vm.stop()
        else if (command == null) { if (vm.send(draft)) setDraft("") }
        else if (command.first == "/help") setDraft("/")
        else if (command.first in LISTS && command.second.isEmpty()) setDraft("${command.first} ")
        else { setDraft(""); run(command.first, command.second) }
    }
    val box = RoundedCornerShape(16.dp)
    Column(Modifier.padding(bottom = 12.dp).fillMaxWidth().clip(box).background(colors.surfaceContainerLow)
        .border(outline(), box).padding(8.dp), Arrangement.spacedBy(4.dp)) {
        BasicTextField(field, { field = it }, Modifier.fillMaxWidth().padding(8.dp), maxLines = 5,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary),
            decorationBox = { inner ->
                if (draft.isEmpty()) Text(
                    if (vm.messages.isEmpty()) "Message PalmForge…" else if (vm.agentSelected) "Reply or guide OpenCode…" else "Ask follow-up…",
                    color = colors.onSurfaceVariant)
                inner()
            })
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconAction(R.drawable.ic_commands, "Commands", tint = colors.onSurfaceVariant) { setDraft("/") }
            // Both modes stay visible, so it is clear which one a message goes to.
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Pill("Chat", !vm.agentSelected, R.drawable.ic_chat, enabled = !vm.busy) { vm.selectAgent(false) }
                Pill("Agent", vm.agentSelected, R.drawable.ic_terminal, enabled = !vm.busy) { vm.selectAgent(true) }
            }
            Spacer(Modifier.weight(1f))
            FilledIconButton({ submit() }, enabled = vm.busy || draft.isNotBlank(), colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = colors.onSurface, contentColor = colors.surface,
                disabledContainerColor = colors.onSurface.copy(alpha = 0.4f), disabledContentColor = colors.surface)) {
                Symbol(if (vm.busy) R.drawable.ic_stop else R.drawable.ic_send, if (vm.busy) "Stop generation" else "Send message")
            }
        }
    }
}

@Composable
private fun ContinueRow(target: ContinueTarget, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val contentColor = if (enabled) colors.onSurface else colors.onSurface.copy(alpha = 0.45f)
    Row(
        Modifier.fillMaxWidth().padding(bottom = 6.dp).clip(CardShape)
            .background(colors.surfaceContainerLow).border(outline(), CardShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(if (target.projectName.isNotEmpty()) R.drawable.ic_folder else R.drawable.ic_chat, null, 18,
            if (enabled) colors.onSurfaceVariant else colors.onSurfaceVariant.copy(alpha = 0.45f))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Continue", color = if (enabled) colors.onSurfaceVariant else colors.onSurfaceVariant.copy(alpha = 0.45f),
                    style = MaterialTheme.typography.labelSmall)
                if (target.projectName.isNotEmpty()) {
                    Text("· ${target.projectName}", Modifier.weight(1f),
                        color = if (enabled) colors.primary else colors.primary.copy(alpha = 0.45f),
                        style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else Spacer(Modifier.weight(1f))
                val time = continueTimeLabel(target.conversation.updated)
                if (time.isNotEmpty()) Text(time, color = colors.onSurfaceVariant.copy(alpha = 0.75f),
                    style = MaterialTheme.typography.labelSmall)
            }
            Text(target.conversation.title.ifBlank { "Untitled chat" }, color = contentColor,
                style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Symbol(R.drawable.ic_chevron, null, 16,
            if (enabled) colors.onSurfaceVariant else colors.onSurfaceVariant.copy(alpha = 0.45f))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Approval(vm: ChatModel, ask: Ask) {
    val colors = MaterialTheme.colorScheme
    val action = ask.what.substringBefore('\n')
    val target = ask.what.substringAfter('\n', "")
    Panel {
        Row(Modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Symbol(R.drawable.ic_shield, null, 18, warningColor())
            Text("Allow $action?", style = MaterialTheme.typography.titleSmall)
        }
        if (target.isNotBlank()) Text(target, Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
            .background(colors.surfaceContainerLowest).heightIn(max = 140.dp).verticalScroll(rememberScrollState()).padding(12.dp, 8.dp),
            fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            if (canRemember(ask.what)) TextButton({ vm.allowAlways(ask) }) { Text("Always allow") }
            FilledTonalButton({ vm.answer(ask.id, false) }) { Text("Deny") }
            Button({ vm.answer(ask.id, true) }) { Text("Allow once") }
        }
        if (canRemember(ask.what)) Text("Always allow covers only this exact request.",
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
fun Bubble(m: Message) {
    val mine = m.role == "user"
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        SelectionContainer {
            if (mine) Text(m.text, Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(14.dp))
                .background(colors.surfaceContainerHigh).padding(16.dp, 12.dp))
            else Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                val clipboard = LocalClipboardManager.current
                var copied by remember { mutableStateOf(false) }
                LaunchedEffect(copied) { if (copied) { kotlinx.coroutines.delay(2000); copied = false } }
                Text(m.model, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                Markdown(m.text)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconAction(if (copied) R.drawable.ic_check else R.drawable.ic_copy, "Copy response",
                        tint = colors.onSurfaceVariant) { clipboard.setText(AnnotatedString(m.text)); copied = true }
                    if (copied) Text("Copied", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
