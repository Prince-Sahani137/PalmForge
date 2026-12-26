package dev.aienv

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val MCP_APPS = listOf(AppId.CHAT to "Chat", AppId.OPENCODE to "OpenCode", AppId.TELEGRAM to "Telegram", AppId.WHATSAPP to "WhatsApp")

/** Shows source, publisher, URL, the exact network request and an optional credential before installing. */
@Composable
private fun McpInstallDialog(
    name: String, description: String, source: String, url: String, publisher: String, version: String,
    tokenLabel: String, onDismiss: () -> Unit, onInstall: (String) -> Unit,
) {
    var token by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Install ${name}?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (description.isNotEmpty()) Text(description, style = MaterialTheme.typography.bodySmall)
                Text("Source: $source", style = MaterialTheme.typography.bodySmall)
                if (publisher.isNotEmpty()) Text("Publisher: $publisher", style = MaterialTheme.typography.bodySmall)
                if (version.isNotEmpty()) Text("Version: $version", style = MaterialTheme.typography.bodySmall)
                Text("Endpoint: $url", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                Text("Install command: none — no local code is executed. PalmForge only connects to this HTTPS endpoint.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (tokenLabel.isNotEmpty()) {
                    OutlinedTextField(token, { token = it }, Modifier.fillMaxWidth(), label = { Text("$tokenLabel (optional)") },
                        singleLine = true, visualTransformation = PasswordVisualTransformation())
                }
                Text("A registry listing is not a guarantee of safety. Tools are denied for every app until you grant access, and each call asks for approval unless you allow it.",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { Button({ onDismiss(); onInstall(token) }) { Text("Install and connect") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun McpDetail(vm: ChatModel, server: McpServer, back: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tools = vm.mcpTools.filter { it.serverId == server.id }
    val perms = vm.mcpPerms
    BackHandler { back() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(back) { Text("Integrations") }
        Spacer(Modifier.weight(1f))
        Text(if (server.enabled) "Enabled" else "Disabled", color = if (server.enabled) colors.primary else colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium)
    }
    Text(server.name, style = MaterialTheme.typography.titleLarge)
    if (server.description.isNotEmpty()) Text(server.description, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    Panel {
        Text("Source: ${server.source}" + if (server.publisher.isNotEmpty()) " · ${server.publisher}" else "", style = MaterialTheme.typography.bodySmall)
        if (server.version.isNotEmpty()) Text("Version: ${server.version}", style = MaterialTheme.typography.bodySmall)
        Text("Transport: ${server.transport}", style = MaterialTheme.typography.bodySmall)
        SelectionContainer { Text(server.url, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
        Text("Status: ${server.status}", style = MaterialTheme.typography.bodySmall,
            color = if (server.status == "connected") colors.primary else if (server.status.startsWith("error")) colors.error else colors.onSurfaceVariant)
        if (server.status == "connected") {
            Text("Verified: the server answered initialize and tools/list, and its tools are listed below.",
                style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill(if (server.status == "connected") "Reconnect / refresh tools" else "Connect & discover tools", enabled = !vm.mcpBusy) { vm.discoverMcp(server.id) }
        if (tools.isNotEmpty()) Pill(if (server.enabled) "Disable" else "Enable") { vm.setMcpEnabled(server.id, !server.enabled) }
        val p = vm.currentProject
        if (p != null) Pill("Use in OpenCode (project)") { vm.syncOpenCodeMcp(p) }
        Pill("Uninstall") { vm.uninstallMcp(server.id); back() }
    }
    if (server.status != "connected" && tools.isEmpty()) {
        Text("Connect first. Tools and permissions appear after the server answers.",
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
    Text("Application access", style = MaterialTheme.typography.titleMedium)
    Text("Every app is denied until you allow it. These permissions are checked before any MCP call, together with the shared approval prompt.",
        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MCP_APPS.forEach { (app, label) ->
            val on = McpAccess.allowed(perms, server.id, app, "")
            Pill(label, selected = on) { vm.setMcpPermission(server.id, app, "", !on) }
        }
    }
    if (tools.isNotEmpty()) {
        Text("Tools (${tools.size})", style = MaterialTheme.typography.titleMedium)
        tools.forEach { t ->
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(t.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                    val localRisk = McpAccess.localRisk(t.name, t.description)
                    Text("local risk: ${localRisk.name}", color = if (localRisk == RiskLevel.HIGH) colors.error else colors.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall)
                }
                if (t.description.isNotEmpty()) Text(t.description, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 4)
                val args = runCatching { org.json.JSONObject(t.schema).optJSONObject("properties")?.keys()?.asSequence()?.toList().orEmpty() }.getOrDefault(emptyList())
                if (args.isNotEmpty()) Text("Arguments: ${args.joinToString()}", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MCP_APPS.forEach { (app, label) ->
                        val on = McpAccess.allowed(perms, server.id, app, t.name)
                        TextButton({
                            // Tool-level override for this app, toggling the effective value.
                            vm.setMcpPermission(server.id, app, t.name, !on)
                        }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                            Text("$label: ${if (on) "on" else "off"}", color = if (on) colors.primary else colors.onSurfaceVariant, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
        TextButton({ MCP_APPS.forEach { (app, _) -> vm.resetMcpToolPermissions(server.id, app) } }) { Text("Clear per-tool permissions (use server access)") }
    }
    if (vm.notice.isNotEmpty()) Text(vm.notice, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.Integrations(vm: ChatModel) {
    val colors = MaterialTheme.colorScheme
    var tab by rememberSaveable { mutableStateOf("installed") }
    var selected by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var install by remember { mutableStateOf<RegistryEntry?>(null) }
    var installCurated by remember { mutableStateOf<CuratedMcp?>(null) }
    var addCustom by remember { mutableStateOf(false) }
    val server = vm.mcpServers.firstOrNull { it.id == selected }
    if (server != null) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
            McpDetail(vm, server) { selected = "" }
        }
    } else {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("installed" to "Installed", "browse" to "Registry", "curated" to "Curated", "custom" to "Custom").forEach { (id, label) ->
                Pill(label, selected = tab == id) { tab = id }
            }
        }
        if (vm.notice.isNotEmpty()) Text(vm.notice, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        when (tab) {
            "installed" -> {
                if (vm.mcpServers.isEmpty()) Text("No integrations installed. Search the official MCP Registry, pick a curated server or add a custom HTTPS endpoint.",
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                vm.mcpServers.forEach { s ->
                    val tools = vm.mcpTools.count { it.serverId == s.id }
                    Panel(Modifier.clickable { selected = s.id }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(s.name, style = MaterialTheme.typography.titleMedium)
                                Text("${s.source} · ${s.status} · $tools tool(s)" + if (s.version.isNotEmpty()) " · v${s.version}" else "",
                                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                            }
                            Text(if (s.enabled) "Enabled" else "Off", color = if (s.enabled) colors.primary else colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            "browse" -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(query, { query = it }, Modifier.weight(1f), placeholder = { Text("Search MCP Registry (e.g. github)") }, singleLine = true)
                    Button({ vm.searchRegistry(query) }, enabled = query.isNotBlank() && !vm.registryBusy) { Text("Search") }
                }
                if (vm.registryBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Results come from the official MCP Registry (registry.modelcontextprotocol.io). Only remote Streamable HTTP (https) servers can be installed here; local STDIO packages are shown for information and are not executed.",
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                vm.registryResults.forEach { e ->
                    Panel {
                        Text(e.title, style = MaterialTheme.typography.titleSmall)
                        Text("${e.name}${if (e.version.isNotEmpty()) " · v${e.version}" else ""}", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        if (e.description.isNotEmpty()) Text(e.description, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                        if (e.remoteUrl.isNotEmpty()) {
                            Pill("Inspect & install") { install = e }
                        } else {
                            Text("No remote endpoint." + if (e.packages.isNotEmpty()) " Package: ${e.packages.joinToString().take(140)}. STDIO via Termux is not supported yet." else "",
                                color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            "curated" -> {
                Text("Curated remote servers chosen for PalmForge. The same install, inspection and permission steps apply.",
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                CURATED_MCP.forEach { c ->
                    Panel {
                        Text(c.name, style = MaterialTheme.typography.titleMedium)
                        Text("${c.publisher} · ${c.source}", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        Text(c.description, style = MaterialTheme.typography.bodySmall)
                        Text(c.url, color = colors.onSurfaceVariant, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        Pill("Inspect & install") { installCurated = c }
                    }
                }
            }
            "custom" -> {
                Text("Add any remote MCP server by its HTTPS Streamable HTTP endpoint. Local commands are never run from here.",
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                Button({ addCustom = true }) { Text("Add custom server") }
            }
        }
    }
    install?.let { e ->
        McpInstallDialog(e.title, e.description, "registry (${e.publisher})", e.remoteUrl, e.publisher, e.version,
            "Access token", onDismiss = { install = null }) { token ->
            val sid = McpAccess.sanitizeId(e.name)
            vm.installMcp(sid, e.title, e.description, "registry", e.remoteUrl, e.publisher, e.version, token, "POST ${e.remoteUrl}")
            selected = sid
            vm.discoverMcp(sid)
        }
    }
    installCurated?.let { c ->
        McpInstallDialog(c.name, c.description, "curated (${c.publisher})", c.url, c.publisher, "", c.tokenHint, onDismiss = { installCurated = null }) { token ->
            val sid = McpAccess.sanitizeId(c.id)
            vm.installMcp(sid, c.name, c.description, "curated", c.url, c.publisher, "", token, "POST ${c.url}")
            selected = sid
            vm.discoverMcp(sid)
        }
    }
    if (addCustom) CustomMcpDialog(vm, onDismiss = { addCustom = false }) { sid -> selected = sid; vm.discoverMcp(sid) }
}

@Composable
private fun CustomMcpDialog(vm: ChatModel, onDismiss: () -> Unit, installed: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    val valid = name.isNotBlank() && McpAccess.validateEndpoint(url.trim()) == null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add custom MCP server") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(url, { url = it }, label = { Text("HTTPS endpoint") }, singleLine = true)
                OutlinedTextField(description, { description = it }, label = { Text("Description (optional)") })
                OutlinedTextField(token, { token = it }, label = { Text("Bearer token (optional)") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation())
                Text("PalmForge will POST JSON-RPC requests to this URL and list the tools it reports.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            }
        },
        confirmButton = { Button({ onDismiss(); val sid = McpAccess.sanitizeId(name)
            vm.installMcp(sid, name, description, "custom", url.trim(), "", "", token, "POST ${url.trim()}"); installed(sid)
        }, enabled = valid) { Text("Add and connect") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}
