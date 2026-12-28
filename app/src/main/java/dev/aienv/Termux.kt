package dev.aienv

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

data class TermuxOut(val ok: Boolean, val code: Int, val text: String)

private val waiting = ConcurrentHashMap<Int, CompletableDeferred<TermuxOut>>()
private val ids = AtomicInteger(System.currentTimeMillis().toInt())

class TermuxResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val r = intent.getBundleExtra("result")
        val code = r?.getInt("exitCode", -1) ?: -1
        val raw = listOf("stdout", "stderr", "errmsg").map { r?.getString(it).orEmpty().trimEnd() }
            .filter { it.isNotEmpty() }.joinToString("\n")
        val text = raw.ifEmpty { if (code == 0) "Done." else "Failed (exit $code)." }
        waiting.remove(intent.getIntExtra("id", 0))?.complete(TermuxOut(code == 0, code, text))
    }
}

object Termux {
    /** Runs one short command. No answer usually means allow-external-apps is off. */
    suspend fun shell(context: Context, command: String, timeoutMs: Long = 20_000): TermuxOut {
        val id = ids.incrementAndGet()
        val answer = CompletableDeferred<TermuxOut>()
        waiting[id] = answer
        return try {
            val done = PendingIntent.getBroadcast(context, id, Intent(context, TermuxResult::class.java).putExtra("id", id),
                PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_MUTABLE)
            val run = Intent("com.termux.RUN_COMMAND")
                .setClassName("com.termux", "com.termux.app.RunCommandService")
                .putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
                .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-l", "-c", command))
                .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", done)
            val started = runCatching { context.startService(run) }.getOrNull()
            if (started == null) TermuxOut(false, -1, "Could not start Termux.")
            else withTimeoutOrNull(timeoutMs) { answer.await() } ?: TermuxOut(false, -1, "Termux did not answer.")
        } finally {
            waiting.remove(id)
        }
    }

    /**
     * Runs assets/project.sh in Termux and returns its exit status and output.
     * [input] is delivered on stdin (never in the command line) for Git tokens and ZIP imports.
     */
    suspend fun project(
        context: Context, op: String, slug: String, arg: String, input: String? = null,
        timeoutMs: Long = 660_000,
    ): TermuxOut {
        val script = context.assets.open("project.sh").bufferedReader().use { it.readText() }
        val id = ids.incrementAndGet()
        val answer = CompletableDeferred<TermuxOut>()
        waiting[id] = answer
        // For stdin operations a tiny wrapper reads one line and exports it as PALMFORGE_INPUT.
        val command = if (input == null) script else "IFS= read -r PALMFORGE_INPUT; export PALMFORGE_INPUT; $script"
        try {
            val done = PendingIntent.getBroadcast(context, id, Intent(context, TermuxResult::class.java).putExtra("id", id),
                PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_MUTABLE)
            val run = Intent("com.termux.RUN_COMMAND")
                .setClassName("com.termux", "com.termux.app.RunCommandService")
                .putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
                .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-l", "-c", command, "palmforge", op, slug, arg))
                .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", done)
            if (input != null) run.putExtra("com.termux.RUN_COMMAND_STDIN", "$input\n")
            checkNotNull(context.startService(run)) { "Termux was not found." }
            return withTimeoutOrNull(timeoutMs) { answer.await() }
                ?: TermuxOut(false, -1, "Termux did not answer. Check that allow-external-apps is enabled.")
        } finally {
            waiting.remove(id)
        }
    }
}
