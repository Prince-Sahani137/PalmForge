package dev.aienv

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Base64
import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.security.SecureRandom

// § stands for $ so Kotlin leaves shell variables alone. Secrets arrive on stdin, never as arguments.
private val SERVE = """
exec 2>&1
IFS= read -r PW; ENVS=§(cat)
DIR=§{1:-default}
mkdir -p "§HOME/projects/§DIR"
mkdir -p "§HOME/projects/default"
pkill -f 'serve --hostname 127.0.0.1 --port 4097§'; sleep 1
termux-wake-lock
trap termux-wake-unlock EXIT
RUN=§(cat <<'END'
IFS= read -r OPENCODE_PASSWORD
export OPENCODE_PASSWORD
while IFS= read -r KV; do [ -n "§KV" ] && export "§KV"; done
cd "§1" && exec opencode serve --hostname 127.0.0.1 --port 4097
END
)
TARGET=§{2:-TERMUX}
if [ "§TARGET" = "DEBIAN_PROOT" ]; then
  prefix="§{PREFIX:-/data/data/com.termux/files/usr}"
  [ -d "§prefix/var/lib/proot-distro/installed-rootfs/debian" ] && [ ! -L "§prefix/var/lib/proot-distro/installed-rootfs/debian" ] || { echo "Debian PRoot is not installed. Nothing was installed automatically."; exit 1; }
  command -v proot-distro >/dev/null || { echo "proot-distro is not installed."; exit 1; }
  printf '%s\n%s\n' "§PW" "§ENVS" | proot-distro login debian --bind "§HOME/projects:/root/projects" -- bash -c "§RUN" _ "/root/projects/§DIR"
else
  command -v opencode >/dev/null || { echo "OpenCode is not installed in Termux. Nothing was installed automatically."; exit 1; }
  printf '%s\n%s\n' "§PW" "§ENVS" | bash -c "§RUN" _ "§HOME/projects/§DIR"
fi
""".trimIndent().replace('§', '$')

data class Ask(
    val id: String, val what: String, val session: String, val action: String,
    val chat: String = "", val folder: String = "default",
)

data class OwnModel(val ref: String, val name: String, val free: Boolean)

/** One chat's OpenCode task. [session] may start subagents, which report back to it. */
class AgentRun(val chat: String, val folder: String) {
    @Volatile var session = ""
    @Volatile var stopped = false
    /** App messages the session has been given. */
    @Volatile var seen = 0
    var onText: (String) -> Unit = {}
    internal val live = Transcript()
    /** Shell steps whose output is already being read. */
    internal val following: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    internal fun publish() = synchronized(this) { onText(live.render()) }
}

class ServerExit : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.getIntExtra("run", 0) != Agent.run) return // an older server we replaced
        val r = intent.getBundleExtra("result")
        Agent.exit = redact("Server stopped. " + r?.getString("errmsg").orEmpty() + r?.getString("stdout").orEmpty().takeLast(500))
        Agent.ready = false
    }
}

/** OpenCode 2.x over its local server. Network calls block. */
object Agent {
    var ready by mutableStateOf(false)
    var exit by mutableStateOf("")
    var asks by mutableStateOf(listOf<Ask>())
    private val runs = java.util.concurrent.ConcurrentHashMap<String, AgentRun>()
    private val tree = SessionTree()
    /** Shared permission check for "Always allow". The app answers matching requests itself, one at a time. */
    @Volatile var allowed: (String) -> Boolean = { false }
    @Volatile var run = 0
    private val password = ByteArray(24).also { SecureRandom().nextBytes(it) }
        .let { Base64.encodeToString(it, Base64.NO_WRAP or Base64.URL_SAFE) }

    private fun open(path: String): HttpURLConnection {
        val c = URL("http://127.0.0.1:4097$path").openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        c.connectTimeout = 3_000
        c.readTimeout = if (path.endsWith("/wait")) 0 else 15_000
        c.setRequestProperty("Authorization", "Basic " + Base64.encodeToString("opencode:$password".toByteArray(), Base64.NO_WRAP))
        return c
    }

    private fun call(path: String, body: JSONObject? = null): String {
        val c = open(path)
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        check(c.responseCode in 200..299) { "OpenCode error ${c.responseCode}" }
        return c.inputStream.bufferedReader().readText()
    }

    /** The project folder the server runs in. "Always allow" applies only within it. */
    @Volatile var folder = "default"
        private set

    suspend fun start(
        context: Context, keys: String, directory: String,
        target: ExecutionTarget = ExecutionTarget.TERMUX,
    ) {
        require(target == ExecutionTarget.TERMUX || target == ExecutionTarget.DEBIAN_PROOT) {
            "OpenCode needs Termux or an existing Debian PRoot environment."
        }
        require(validateProjectSlug(directory, allowDefault = true)) { "Invalid project folder name." }
        folder = directory
        exit = ""; ready = false
        run = System.currentTimeMillis().toInt()
        val done = PendingIntent.getBroadcast(context, run,
            Intent(context, ServerExit::class.java).putExtra("run", run), PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_MUTABLE)
        context.startService(Intent("com.termux.RUN_COMMAND")
            .setClassName("com.termux", "com.termux.app.RunCommandService")
            .putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-l", "-c", SERVE, "serve", directory, target.name))
            .putExtra("com.termux.RUN_COMMAND_STDIN", "$password\n$keys\n")
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", done))
            ?: error("Termux was not found.")
        var last = ""
        repeat(60) {
            delay(2_000)
            check(exit.isEmpty()) { exit }
            val health = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { JSONObject(call("/api/info")) }.onFailure { last = redact(it.message.orEmpty()) }.getOrNull()
            }
            if (health != null) {
                val v = health.optString("version")
                check(v.startsWith("2.")) { "OpenCode $v found. This app needs 2.x." }
                ready = true
                return
            }
        }
        error("OpenCode did not answer. $last")
    }

    /** Stops the server, which also releases Termux's wake lock. False if the port still answers. */
    suspend fun shutdown(context: Context): Boolean {
        run = 0 // so the exit of this server is not reported as a failure
        context.startService(Intent("com.termux.RUN_COMMAND")
            .setClassName("com.termux", "com.termux.app.RunCommandService")
            .putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS",
                arrayOf("-l", "-c", "pkill -f 'serve --hostname 127.0.0.1 --port 4097\$'"))
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true))
            ?: error("Termux was not found.")
        ready = false
        asks = emptyList()
        delay(2_000)
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", 4097), 1_000) } }.isFailure
        }
    }

    private fun rule(action: String, effect: String) =
        JSONObject().put("action", action).put("resource", "*").put("effect", effect)

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    private fun replies(session: String, promptId: String): List<JSONObject> =
        JSONObject(call("/api/session/$session/message?order=desc&limit=50")).getJSONArray("data")
            .objects().takeWhile { it.optString("id") != promptId }.reversed()

    private fun JSONObject.summary(): String =
        listOf("command", "path", "filePath", "file_path", "pattern", "url")
            .map { optString(it) }.firstOrNull { it.isNotEmpty() } ?: if (length() == 0) "" else toString()

    private fun JSONArray?.texts(): String =
        this?.objects()?.filter { it.optString("type") == "text" }?.joinToString("\n") { it.optString("text") }.orEmpty()

    fun register(chat: String, folder: String) = AgentRun(chat, folder).also { runs[chat] = it }

    fun close(run: AgentRun) {
        runs.remove(run.chat, run)
        asks = asks.filter { it.chat != run.chat }
    }

    /** Finds which session started [id], when the live events did not say. Blocks. */
    private fun learn(id: String) {
        if (tree.knows(id) || runs.values.any { it.session == id }) return
        val parent = runCatching {
            JSONObject(call("/api/session/$id")).getJSONObject("data").optString("parentID")
        }.getOrNull() ?: return
        tree.link(id, parent)
        if (parent.isNotEmpty()) learn(parent)
    }

    /** Sessions the server is running right now. */
    private fun active(): List<String> =
        JSONObject(call("/api/session/active")).getJSONObject("data").keys().asSequence().toList()
            .onEach { learn(it) }

    /** Subagents of [session] that are still working. */
    private fun helpers(session: String): List<String> = active().filter { it != session && tree.root(it) == session }

    @Volatile private var stream: HttpURLConnection? = null

    /** Reads the server's live events for every task until [unwatch]. Final replies are still fetched by [prompt]. */
    fun watch() {
        val c = open("/api/event")
        c.readTimeout = 0
        stream = c
        c.inputStream.bufferedReader().useLines { lines ->
            for (line in lines) {
                if (stream !== c) break
                if (line.startsWith("data:")) runCatching { apply(JSONObject(line.removePrefix("data:").trim())) }
            }
        }
    }

    fun unwatch() {
        val c = stream
        stream = null
        c?.disconnect()
    }

    private fun apply(event: JSONObject) {
        val d = event.optJSONObject("data") ?: return
        val from = d.optString("sessionID")
        if (from.isEmpty()) return
        val type = event.optString("type")
        if (type == "session.created") {
            tree.link(from, d.optString("parentID"))
            return
        }
        val root = tree.root(from)
        val run = runs.values.firstOrNull { it.session == root } ?: return
        val helper = from != root
        // A subagent's words return to its parent as a result, so only its tool steps are shown.
        if (helper && (type.startsWith("session.text") || type.startsWith("session.reasoning"))) return
        val live = run.live
        val text = d.optString("assistantMessageID") + ":" + d.optInt("ordinal")
        val tool = from + ":" + d.optString("id")
        when (type) {
            "session.text.delta" -> live.delta(text, d.optString("delta"))
            "session.text.ended" -> live.text(text, d.optString("text"))
            "session.reasoning.delta" -> live.reasoning(text, d.optString("delta"))
            "session.reasoning.ended" -> live.thought(text, d.optString("text"))
            "session.tool.progress" -> {
                val shell = d.optJSONObject("metadata")?.optString("shellID").orEmpty()
                if (shell.isNotEmpty()) follow(run, tool, shell)
                return
            }
            "session.tool.input.started" -> live.tool(tool, (if (helper) "↳ " else "") + d.optString("name"))
            "session.tool.called" -> live.input(tool, d.optJSONObject("input")?.summary().orEmpty())
            "session.tool.success" -> live.done(tool, d.optJSONArray("content").texts())
            "session.tool.failed" -> live.failed(tool, d.optJSONObject("error")?.optString("message").orEmpty())
            else -> return
        }
        run.publish()
    }

    /** Copies a running command's output into the live view until the step ends. */
    private fun follow(run: AgentRun, tool: String, shell: String) {
        if (!run.following.add(tool)) return
        kotlin.concurrent.thread(isDaemon = true) {
            runCatching {
                // Commands belong to a project folder, which may not be the server's own.
                val where = if (run.folder == folder) "" else {
                    val here = JSONObject(call("/api/location")).getString("directory")
                    "&location%5Bdirectory%5D=" + java.net.URLEncoder.encode(siblingFolder(here, run.folder), "UTF-8")
                }
                var cursor = 0L
                while (runs[run.chat] === run && !run.stopped && run.live.running(tool)) {
                    val page = JSONObject(call("/api/shell/$shell/output?cursor=$cursor&limit=16384$where")).getJSONObject("data")
                    val chunk = page.optString("output")
                    cursor = page.optLong("cursor", cursor)
                    if (chunk.isNotEmpty()) {
                        run.live.stream(tool, chunk)
                        run.publish()
                    }
                    if (cursor >= page.optLong("size")) Thread.sleep(500)
                }
            }
        }
    }

    private fun changes(session: String, promptId: String): String = describeChanges(
        JSONObject(call("/api/session/$session/diff?from=$promptId&context=3")).getJSONArray("data").objects().map {
            Change(it.getString("file"), it.optString("status"), it.optInt("additions"), it.optInt("deletions"), it.optString("patch"))
        })

    /** Pairs of "provider/model" and display name. */
    fun models(): List<Pair<String, String>> =
        JSONObject(call("/api/model")).getJSONArray("data").objects()
            .filter { it.optBoolean("enabled", true) && it.optString("type", "chat") == "chat" }
            .map {
                val key = it.getString("providerID") + "/" + it.getString("id")
                key to it.optString("name", key)
            }.sortedBy { it.first }

    /** OpenCode's own models (Zen and Go), which need no key from this app's provider list. */
    fun ownModels(): List<OwnModel> =
        JSONObject(call("/api/model")).getJSONArray("data").objects()
            .filter { it.optBoolean("enabled", true) && it.optString("type", "chat") == "chat" }
            .filter { it.optString("providerID") in setOf("opencode", "opencode-go") }
            .map {
                val key = it.getString("providerID") + "/" + it.getString("id")
                val cost = it.optJSONArray("cost")?.objects().orEmpty()
                val noCharge = cost.isNotEmpty() && cost.all { c -> c.optDouble("input", 1.0) == 0.0 && c.optDouble("output", 1.0) == 0.0 }
                OwnModel(key, it.optString("name", key), noCharge)
            }.sortedWith(compareBy({ !it.free }, { it.name }))

    /** Reattaches a saved "sessionId|seen" if the server still has that session. Blocks. */
    fun restore(run: AgentRun, saved: String) {
        if (run.session.isNotEmpty() || saved.isEmpty()) return
        val id = saved.substringBefore('|')
        if (runCatching { call("/api/session/$id/message?order=desc&limit=1") }.isSuccess) {
            run.session = id
            run.seen = saved.substringAfter('|').toIntOrNull() ?: 0
        }
    }

    private fun newSession(folder: String): String {
        // Ask before every tool. Subagent sessions inherit these rules.
        val rules = JSONArray().put(rule("*", "ask")).put(rule("question", "deny"))
        val body = JSONObject().put("permissions", rules)
        // One server can work in several project folders at once.
        if (folder != this.folder) {
            val here = JSONObject(call("/api/location")).getString("directory")
            body.put("location", JSONObject().put("directory", siblingFolder(here, folder)))
        }
        return JSONObject(call("/api/session", body)).getJSONObject("data").getString("id")
    }

    fun prompt(run: AgentRun, history: List<Message>, model: String): String {
        if (run.session.isEmpty()) {
            run.session = newSession(run.folder)
            run.seen = 0
        }
        val session = run.session
        val text = agentPrompt(history, run.seen)
        if (model.isNotEmpty()) call("/api/session/$session/model",
            JSONObject().put("model", JSONObject().put("providerID", model.substringBefore("/")).put("id", model.substringAfter("/"))))
        if (run.stopped) return ""
        val id = JSONObject(call("/api/session/$session/prompt", JSONObject().put("text", text)))
            .getJSONObject("data").getString("id")
        run.seen = history.size
        if (run.stopped) abort(run) // Stop was pressed while the request was on its way.
        var found = listOf<JSONObject>()
        var tries = 0
        // The run may not have started when the first wait returns.
        while (found.none { it.optString("type") == "assistant" || it.has("error") } && tries < 5) {
            call("/api/experimental/session/$session/wait", JSONObject())
            val busy = if (run.stopped) emptyList() else runCatching { helpers(session) }.getOrDefault(emptyList())
            if (busy.isNotEmpty()) {
                // A finished subagent wakes its parent, so wait for both before reading the reply.
                busy.forEach { runCatching { call("/api/experimental/session/$it/wait", JSONObject()) } }
                Thread.sleep(1_500)
                found = emptyList()
                continue
            }
            found = replies(session, id)
            tries++
            if (found.isEmpty()) Thread.sleep(1_000)
        }
        val done = Transcript()
        val errors = mutableListOf<String>()
        for (m in found) {
            val content = m.optJSONArray("content")
            if (m.optString("type") == "assistant" && content != null) content.objects().forEachIndexed { i, part ->
                when (part.optString("type")) {
                    "text" -> done.text(m.optString("id") + ":" + i, part.optString("text"))
                    "reasoning" -> {
                        val time = part.optJSONObject("time")
                        val took = time?.optLong("completed")?.minus(time.optLong("created"))?.takeIf { it > 0 }
                        done.thought(m.optString("id") + ":" + i, part.optString("text"), took)
                    }
                    "tool" -> {
                        val tool = part.optString("id")
                        val state = part.optJSONObject("state")
                        done.tool(tool, part.optString("name"))
                        done.input(tool, state?.optJSONObject("input")?.summary().orEmpty())
                        when (state?.optString("status")) {
                            "completed" -> done.done(tool, state.optJSONArray("content").texts())
                            "error" -> done.failed(tool, state.optJSONObject("error")?.optString("message").orEmpty())
                        }
                    }
                }
            }
            m.optJSONObject("error")?.let { errors += "Error: " + it.optString("message", it.toString()) }
        }
        // A missing diff must not lose the reply.
        val diff = runCatching { changes(session, id) }.getOrElse { "Could not load file changes: ${redact(it.message ?: "unknown error")}" }
        val reply = (listOf(done.render()) + taskErrors(errors)).filter { it.isNotBlank() }.joinToString("\n\n")
        return listOf(reply.ifBlank { "No readable reply. Raw: " + found.toString().take(800) }, diff)
            .filter { it.isNotBlank() }.joinToString("\n\n")
    }

    /** Approvals waiting in any task, including its subagents. */
    @Synchronized
    fun poll() {
        val current = runs.values.filter { it.session.isNotEmpty() }
        if (current.isEmpty()) return
        runCatching { active() } // learns about new subagents
        var failure: Throwable? = null
        val found = mutableListOf<Ask>()
        for (run in current) for (session in tree.members(run.session)) {
            runCatching {
                JSONObject(call("/api/session/$session/permission")).getJSONArray("data").objects().map {
                    Ask(it.getString("id"), it.optString("action") + "\n" + (it.optJSONArray("resources")?.join("\n") ?: ""),
                        it.getString("sessionID"), it.optString("action"), run.chat, run.folder)
                }
            }.onSuccess { found += it }.onFailure { e -> failure = e; found += asks.filter { it.session == session } }
        }
        val (auto, manual) = found.partition { allowed("${it.folder}\n${it.what}") }
        auto.forEach { send(it, true) }
        asks = manual
        failure?.let { throw it }
    }

    private fun send(ask: Ask, allow: Boolean) {
        call("/api/session/${ask.session}/permission/${ask.id}/reply", JSONObject().put("decision", if (allow) "once" else "reject"))
    }

    fun reply(id: String, allow: Boolean) { asks.firstOrNull { it.id == id }?.let { send(it, allow) } }

    /** Stops one task and its subagents. Other tasks keep running. */
    fun abort(run: AgentRun) {
        run.stopped = true
        val session = run.session
        if (session.isEmpty()) return
        val running = runCatching { helpers(session) }.getOrDefault(emptyList())
        // Subagents first: one that finishes would wake its parent again.
        (tree.members(session) - session + running).forEach { child ->
            runCatching { call("/api/session/$child/interrupt", JSONObject()) }
        }
        call("/api/session/$session/interrupt", JSONObject())
    }
}
