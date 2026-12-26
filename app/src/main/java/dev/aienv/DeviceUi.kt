package dev.aienv

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private fun openSystem(context: Context, intent: Intent): Boolean = runCatching {
    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}.isSuccess

@Composable
private fun AppPicker(vm: ChatModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val apps = remember { Device.launchableApps(context) }
    var query by remember { mutableStateOf("") }
    val shown = apps.filter { query.isBlank() || it.label.contains(query.trim(), true) || it.packageName.contains(query.trim(), true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Open an app") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search apps") }, singleLine = true)
                Text("${shown.size} of ${apps.size} launchable apps. Each launch is approved through the permission dialog.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(shown, key = { it.packageName }) { app ->
                        Column(Modifier.fillMaxWidth().clickable { onDismiss(); vm.launchDeviceApp(app.packageName, app.label) }.padding(vertical = 10.dp)) {
                            Text(app.label, style = MaterialTheme.typography.bodyMedium)
                            Text(app.packageName, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        }
                    }
                }
                if (shown.isEmpty()) Text("No launchable apps found.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Close") } },
    )
}

/** Minimal SAF browser for Device Mode: view, edit, create and delete files in a folder the user picked. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceFiles(context: Context, tree: Uri, onChangeFolder: () -> Unit, onClose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var relative by remember(tree) { mutableStateOf("") }
    var entries by remember(tree) { mutableStateOf<List<Workspace.Entry>>(emptyList()) }
    var shown by remember(tree) { mutableStateOf<Pair<String, String>?>(null) }
    var message by remember(tree) { mutableStateOf("") }
    var editing by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    val file = shown
    LaunchedEffect(relative, tree, message) {
        if (message.isEmpty() || message.startsWith("Saved") || message.startsWith("Created") || message.startsWith("Deleted")) {
            entries = Workspace.list(context, tree, relative)
        }
    }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Device files", style = MaterialTheme.typography.titleSmall)
                Text(Workspace.displayName(context, tree) + if (relative.isNotEmpty()) " / $relative" else "", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onChangeFolder) { Text("Folder") }
            TextButton(onClose) { Text("Close") }
        }
        if (message.isNotEmpty()) Text(message, color = if (message.startsWith("Could not")) colors.error else colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        if (file != null) {
            Text(file.first, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
            SelectionContainer {
                Text(file.second.take(20_000), Modifier.horizontalScroll(rememberScrollState()), softWrap = false,
                    fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton({ editing = true }) { Text("Edit") }
                TextButton({
                    val resolved = Workspace.resolve(context, tree, file.first)
                    if (resolved != null && Workspace.delete(context, resolved.second)) {
                        shown = null; message = "Deleted ${file.first}."; entries = Workspace.list(context, tree, relative)
                    } else message = "Could not delete the file."
                }) { Text("Delete") }
                TextButton({ shown = null }) { Text("Back to files") }
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (relative.isNotEmpty()) TextButton({ relative = relative.substringBeforeLast('/', "") }) { Text("Up") }
                TextButton({ creating = true }) { Text("New file") }
            }
            if (entries.isEmpty()) Text("This folder is empty.", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            entries.forEach { e ->
                Text(if (e.isDir) "${e.name}/" else e.name, Modifier.fillMaxWidth().clickable {
                    if (e.isDir) { message = ""; relative = if (relative.isEmpty()) e.name else "$relative/${e.name}" }
                    else {
                        val text = Workspace.read(context, e.uri)
                        if (text == null) message = "Could not open ${e.name}: binary or larger than 200 KB."
                        else shown = (if (relative.isEmpty()) e.name else "$relative/${e.name}") to text
                    }
                }.padding(vertical = 12.dp))
            }
        }
    }
    if (editing && file != null) {
        var draft by remember(file) { mutableStateOf(file.second) }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("Edit ${file.first}") },
            text = { OutlinedTextField(draft, { draft = it }, Modifier.fillMaxWidth().heightIn(min = 120.dp), label = { Text("Content") }) },
            confirmButton = { Button({
                editing = false
                val resolved = Workspace.resolve(context, tree, file.first)
                if (resolved != null && Workspace.write(context, resolved.second, draft)) {
                    shown = file.first to draft; message = "Saved ${file.first}."
                } else message = "Could not save. The file may be read-only."
            }) { Text("Save") } },
            dismissButton = { TextButton({ editing = false }) { Text("Cancel") } },
        )
    }
    if (creating) {
        var name by remember { mutableStateOf("") }
        var content by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { creating = false },
            title = { Text("New file") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("File name") }, singleLine = true)
                    OutlinedTextField(content, { content = it }, Modifier.fillMaxWidth(), label = { Text("Content (optional)") })
                }
            },
            confirmButton = { Button({
                val n = name.trim()
                creating = false
                if (n.isNotEmpty()) {
                    if (Workspace.createFile(context, tree, relative, n, content) != null) {
                        message = "Created $n."; entries = Workspace.list(context, tree, relative)
                    } else message = "Could not create the file."
                }
            }, enabled = name.isNotBlank()) { Text("Create") } },
            dismissButton = { TextButton({ creating = false }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.DeviceScreen(vm: ChatModel) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    var tick by remember { mutableStateOf(0) }
    var diag by remember { mutableStateOf(Device.diagnostics(context)) }
    LaunchedEffect(tick) { diag = Device.diagnostics(context) }
    var showApps by remember { mutableStateOf(false) }
    var folder by remember { mutableStateOf<Uri?>(null) }
    var pendingApk by remember { mutableStateOf<Pair<Uri, String>?>(null) }
    val termuxPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++; vm.invalidateExecutionCache() }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            folder = uri; tick++
        }
    }
    val pickApk = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pendingApk = uri to Device.apkName(context, uri)
    }
    val termuxOk = Device.termuxInstalled(context) && Device.termuxPermission(context)
    val caps = listOf(
        Capability("termux", "Termux bridge",
            if (termuxOk) "Ready" else if (!Device.termuxInstalled(context)) "Unavailable" else "Needs permission",
            if (termuxOk) "PalmForge can run project operations in Termux."
            else if (!Device.termuxInstalled(context)) "Install Termux from F-Droid to use projects and OpenCode. Device Mode itself still works."
            else "Grant Termux's RUN_COMMAND permission. Also set allow-external-apps=true in ~/.termux/termux.properties."),
        Capability("saf", "Files (SAF)", "Ready",
            "Browse and edit files in any folder Android's picker lets you choose. Access is limited to the folder you picked."),
        Capability("apps", "Open an app", "Ready",
            "List apps with a launcher icon and open one. Every launch is asked through the permission engine and can be remembered for that app only."),
        Capability("apk", "Install APK",
            if (Device.canInstallPackages(context)) "Ready" else "Needs permission",
            "Pick an APK and hand it to Android's package installer. The system installer asks for final confirmation; nothing is installed silently."),
        Capability("battery", "Background reliability",
            if (!Device.batteryOptimized(context)) "Ready" else "Needs setup",
            "Android may stop long jobs or the messaging gateway when PalmForge is not exempt from battery optimization. Choose PalmForge as unrestricted in system settings."),
        Capability("a11y", "Accessibility",
            if (Device.accessibilityEnabled(context)) "Enabled" else "Not enabled",
            "PalmForge does not ship an accessibility service, so it cannot read or tap other apps' screens. This only reports whether accessibility is on."),
        Capability("adb", "ADB debugging",
            if (Device.adbEnabled(context)) "Enabled" else "Off",
            "Detected from system settings. PalmForge does not open ADB ports or run adb commands; use Termux and wireless debugging manually if needed."),
        Capability("root", "Root",
            if (Device.rootBinaryPresent()) "Detected (not used)" else "Not available",
            "PalmForge never runs root commands. This is a read-only check for a su binary on common paths."),
    )

    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Device Mode", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton({ tick++ }) { Text("Refresh") }
        }
        Text("Diagnostics and phone actions. Sensitive actions use the shared approval dialog and audit log. Termux project tools stay in the Projects screen.",
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        Panel {
            Text("Diagnostics", style = MaterialTheme.typography.titleSmall)
            diag.forEach { (k, v) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Text(k, Modifier.width(140.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                    Text(v, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Text("Capabilities", style = MaterialTheme.typography.titleMedium)
        caps.forEach { c ->
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(c.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Text(c.status, color = when {
                        c.status.startsWith("Ready") || c.status == "Enabled" -> colors.primary
                        c.status.startsWith("Unavailable") || c.status == "Off" -> colors.onSurfaceVariant
                        else -> colors.error
                    }, style = MaterialTheme.typography.labelMedium)
                }
                Text(c.detail, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    when (c.id) {
                        "termux" -> {
                            if (Device.termuxInstalled(context) && !Device.termuxPermission(context))
                                OutlinedButton({ termuxPermission.launch("com.termux.permission.RUN_COMMAND") }) { Text("Grant Termux permission") }
                            if (Device.termuxInstalled(context))
                                OutlinedButton({
                                    val i = context.packageManager.getLaunchIntentForPackage("com.termux")
                                    if (i == null || !openSystem(context, i)) vm.notice = "Could not open Termux."
                                }) { Text("Open Termux") }
                        }
                        "saf" -> {
                            OutlinedButton({ pickFolder.launch(null) }) { Text(if (folder == null) "Choose folder" else "Change folder") }
                            if (folder != null) OutlinedButton({ folder = null }) { Text("Close browser") }
                        }
                        "apps" -> OutlinedButton({ showApps = true }) { Text("Choose app") }
                        "apk" -> {
                            if (!Device.canInstallPackages(context))
                                OutlinedButton({
                                    openSystem(context, Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
                                }) { Text("Allow installs") }
                            OutlinedButton({ pickApk.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }) { Text("Pick APK") }
                        }
                        "battery" -> OutlinedButton({ openSystem(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }) { Text("Open battery settings") }
                        "a11y" -> OutlinedButton({ openSystem(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("Open accessibility settings") }
                        "adb" -> OutlinedButton({ openSystem(context, Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }) { Text("Open developer options") }
                    }
                }
            }
        }
        folder?.let { tree -> DeviceFiles(context, tree, onChangeFolder = { pickFolder.launch(null) }, onClose = { folder = null }) }
    }

    if (showApps) AppPicker(vm) { showApps = false }
    pendingApk?.let { (uri, name) ->
        val size = remember(uri) { Device.apkSize(context, uri) }
        AlertDialog(
            onDismissRequest = { pendingApk = null },
            title = { Text("Install this APK?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(DeviceFormat.apkSummary(name, size), style = MaterialTheme.typography.bodyMedium)
                    Text("Android's package installer will open and ask you to confirm. PalmForge does not install silently and cannot verify the APK's safety.",
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    if (!Device.canInstallPackages(context)) Text("PalmForge is not allowed to install unknown apps yet. Tap Allow installs first, then try again.",
                        color = colors.error, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { Button({
                val item = pendingApk; pendingApk = null
                if (item != null) {
                    if (!Device.canInstallPackages(context)) openSystem(context, Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
                    else vm.installDeviceApk(item.first, item.second)
                }
            }) { Text("Open installer") } },
            dismissButton = { TextButton({ pendingApk = null }) { Text("Cancel") } },
        )
    }
}
