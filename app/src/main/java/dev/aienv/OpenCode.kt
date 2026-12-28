package dev.aienv

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString

internal const val TERMUX_PERMISSION = "com.termux.permission.RUN_COMMAND"
internal const val TERMUX_ENABLE =
    "mkdir -p ~/.termux && echo 'allow-external-apps=true' >> ~/.termux/termux.properties && termux-reload-settings"

// Keeps an existing install. Otherwise installs inside Debian (proot-distro).
// --before skips releases newer than 14 days.
private val SCRIPT = """
set -e
exec 2>&1 </dev/null
export DEBIAN_FRONTEND=noninteractive
termux-wake-lock
trap termux-wake-unlock EXIT
if command -v opencode >/dev/null; then echo "Already installed:"; opencode --version; exit 0; fi
pkg update -y
pkg install -y proot-distro
proot-distro login debian -- true 2>/dev/null || proot-distro install debian
proot-distro login debian -- bash -c 'set -e
  if ! command -v opencode >/dev/null; then
    apt-get update
    apt-get install -y ca-certificates nodejs npm
    npm install -g @opencode/cli --before="${'$'}(date -d "14 days ago" +%F)"
  fi
  opencode --version'
""".trimIndent()

object InstallState { var text by mutableStateOf("") }

class InstallResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val r = intent.getBundleExtra("result")
        val code = r?.getInt("exitCode", -1)
        InstallState.text =
            if (code == 0) "OpenCode is ready."
            else "Install failed (exit $code). ${r?.getString("errmsg").orEmpty()}\n" +
                r?.getString("stdout").orEmpty().takeLast(600)
        Notify.show(context, Notify.TASK, 2, if (code == 0) "OpenCode is ready" else "OpenCode install failed", "Open PalmForge to continue.")
    }
}

internal fun installOpenCode(context: Context) {
    val result = PendingIntent.getBroadcast(
        context, System.currentTimeMillis().toInt(), Intent(context, InstallResult::class.java),
        PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_MUTABLE,
    )
    val run = Intent("com.termux.RUN_COMMAND")
        .setClassName("com.termux", "com.termux.app.RunCommandService")
        .putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
        .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-l", "-c", SCRIPT))
        .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
        .putExtra("com.termux.RUN_COMMAND_COMMAND_LABEL", "Install OpenCode")
        .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", result)
    InstallState.text = runCatching {
        checkNotNull(context.startService(run)) { "Termux was not found." }
        "Installing in the background. This can take several minutes."
    }.getOrElse { "Could not start Termux: ${redact(it.message ?: "unknown error")}" }
}

@Composable
fun OpenCodeInstall() {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var confirm by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) confirm = true
        else InstallState.text = "Allow it in Settings > Apps > PalmForge > Permissions > Additional permissions."
    }
    Column {
        Button({
            if (context.checkSelfPermission(TERMUX_PERMISSION) == PackageManager.PERMISSION_GRANTED) confirm = true
            else permission.launch(TERMUX_PERMISSION)
        }) { Text("Install OpenCode") }
        if (InstallState.text.isNotEmpty()) Text(InstallState.text)
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Install OpenCode in Termux?") },
        text = {
            Column {
                Text("Downloads proot-distro, Debian, Node.js and the @opencode/cli npm package. Run this in Termux once first:")
                SelectionContainer { Text(TERMUX_ENABLE) }
                TextButton({
                    clipboard.setText(AnnotatedString(TERMUX_ENABLE))
                    context.packageManager.getLaunchIntentForPackage("com.termux")?.let(context::startActivity)
                }) { Text("Copy and open Termux") }
                Text("It lets apps you have permitted run commands in Termux.")
            }
        },
        confirmButton = { TextButton({ confirm = false; installOpenCode(context) }) { Text("Install") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } },
    )
}
