package dev.aienv

import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

private enum class SetupStep { TERMUX, PERMISSION, ALLOW, OPENCODE, DONE }

// Exit 0 when OpenCode is in Termux or in its Debian.
private const val FIND_OPENCODE =
    "command -v opencode >/dev/null || proot-distro login debian -- bash -c 'command -v opencode' >/dev/null 2>&1; " +
        "echo palmforge:\$?"

/**
 * Walks through what Agent mode needs, one step at a time.
 * With [silentIfReady] nothing is drawn when everything is already in place.
 */
@Composable
fun AgentSetup(silentIfReady: Boolean, onClose: () -> Unit, onReady: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var step by remember { mutableStateOf<SetupStep?>(null) }
    var round by remember { mutableIntStateOf(0) }
    var checking by remember { mutableStateOf(false) }
    var asked by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        note = if (ok) "" else "Not allowed yet. You can allow it in Settings > Apps > PalmForge > Permissions > Additional permissions."
        round++
    }

    // Look again each time the person comes back from Termux, the browser or Android settings.
    val activity = context as? ComponentActivity
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) round++ }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
    }
    LaunchedEffect(round, InstallState.text) {
        checking = true
        step = when {
            !Device.termuxInstalled(context) -> SetupStep.TERMUX
            !Device.termuxPermission(context) -> SetupStep.PERMISSION
            else -> {
                val out = Termux.shell(context, FIND_OPENCODE)
                // Whole lines only: an error message must not pass for the answer.
                val answer = if (out.ok) out.text.lines().firstOrNull { it.startsWith("palmforge:") } else null
                when (answer) {
                    null -> SetupStep.ALLOW
                    "palmforge:0" -> SetupStep.DONE
                    else -> SetupStep.OPENCODE
                }
            }
        }
        checking = false
    }

    val now = step ?: return
    if (now == SetupStep.DONE && silentIfReady) {
        LaunchedEffect(Unit) { onClose() }
        return
    }
    // Android's own prompt, shown once without a tap.
    LaunchedEffect(now) {
        if (now == SetupStep.PERMISSION && !asked) {
            asked = true
            permission.launch(TERMUX_PERMISSION)
        }
    }
    val installing = InstallState.text.startsWith("Installing")

    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
                Arrangement.spacedBy(16.dp)) {
                Text("Set up Agent mode", style = MaterialTheme.typography.headlineSmall)
                Text("Chat works without this. The agent needs Termux to edit files and run commands.")
                if (now != SetupStep.DONE) Text("Step ${now.ordinal + 1} of 4", style = MaterialTheme.typography.labelMedium)
                when (now) {
                    SetupStep.TERMUX -> {
                        Text("Install Termux from F-Droid, open it once, then come back.")
                        Button({
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://f-droid.org/packages/com.termux/")))
                            }.onFailure { note = "No browser found. Get Termux from f-droid.org." }
                        }) { Text("Get Termux") }
                    }
                    SetupStep.PERMISSION -> {
                        Text("Allow PalmForge to send commands to Termux.")
                        Button({ permission.launch(TERMUX_PERMISSION) }) { Text("Allow") }
                    }
                    SetupStep.ALLOW -> {
                        Text("Termux is not answering yet. Run this in Termux once. Paste it, press Enter, then come back.")
                        SelectionContainer { Text(TERMUX_ENABLE, fontFamily = FontFamily.Monospace) }
                        Text("It lets apps you have permitted run commands in Termux.")
                        Button({
                            clipboard.setText(AnnotatedString(TERMUX_ENABLE))
                            context.packageManager.getLaunchIntentForPackage("com.termux")?.let(context::startActivity)
                        }) { Text("Copy command and open Termux") }
                    }
                    SetupStep.OPENCODE -> {
                        Text("Install OpenCode. This also downloads Debian and Node.js, so use Wi-Fi and keep the phone charged.")
                        Button({ installOpenCode(context) }, enabled = !installing) { Text("Install OpenCode") }
                        if (InstallState.text.isNotEmpty()) Text(InstallState.text)
                        if (installing) LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    SetupStep.DONE -> {
                        Text("Everything is ready.")
                        Button({ onReady(); onClose() }) { Text("Start the agent") }
                    }
                }
                if (note.isNotEmpty()) Text(note, color = MaterialTheme.colorScheme.error)
                if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (now != SetupStep.DONE) {
                    OutlinedButton({ round++ }, enabled = !checking) { Text("Check again") }
                    TextButton(onClose) { Text("Skip for now") }
                }
            }
        }
    }
}
