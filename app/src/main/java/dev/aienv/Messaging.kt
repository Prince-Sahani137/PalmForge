package dev.aienv

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom

const val TG = "telegram"
const val WA = "whatsapp"

/** A message received from a messaging channel. Pure data so parsing can be unit tested. */
data class IncomingMessage(
    val channel: String, val chatId: String, val senderId: String, val text: String,
    val updateId: Long = 0, val messageId: String = "", val seq: Long = 0, val senderName: String = "",
)

data class MessagingPeer(val channel: String, val peerId: String, val label: String = "", val added: Long = 0)
data class MessagingLink(val channel: String, val peerId: String, val conversationId: String, val projectId: String = "", val created: Long = 0, val updated: Long = 0)

/** Splits long replies to the size messaging APIs accept. */
fun splitMessage(text: String, limit: Int = 4000): List<String> {
    val clean = text.trim()
    if (clean.isEmpty()) return emptyList()
    if (clean.length <= limit) return listOf(clean)
    val out = mutableListOf<String>()
    var rest = clean
    while (rest.length > limit) {
        var cut = rest.lastIndexOf('\n', limit)
        if (cut < limit / 2) cut = rest.lastIndexOf(' ', limit)
        if (cut < limit / 2) cut = limit
        out += rest.substring(0, cut).trimEnd()
        rest = rest.substring(cut).trimStart()
    }
    if (rest.isNotEmpty()) out += rest
    return out
}

private const val PAIR_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

/** Unambiguous 8-character pairing code. */
fun generatePairCode(random: SecureRandom = SecureRandom()): String =
    (1..8).map { PAIR_ALPHABET[random.nextInt(PAIR_ALPHABET.length)] }.joinToString("")

/** Commands available from every messaging channel. Returns null when the text is an ordinary chat message. */
fun messagingCommand(text: String): Pair<String, String>? {
    val t = text.trim()
    if (!t.startsWith("/")) return null
    val head = t.substringBefore(' ').substringBefore('@').lowercase()
    if (!Regex("^/[a-z][a-z0-9_]*$").matches(head)) return null
    val arg = t.substringAfter(' ', "").trim()
    return when (head) {
        "/start" -> "/help" to arg
        "/models" -> "/model" to arg
        "/providers" -> "/provider" to arg
        else -> head to arg
    }
}

/** How many models /model lists before asking the user to search by name. */
const val GATEWAY_MODEL_LIMIT = 40

/** Result of matching a model or provider name typed in a chat. */
sealed interface PickResult {
    data class Ok(val value: String) : PickResult
    data class Ambiguous(val options: List<String>) : PickResult
    data class None(val message: String) : PickResult
}

/** Picks a model from a provider's list: a 1-based number, an exact name, or a unique part of a name. */
fun pickModel(arg: String, models: List<String>): PickResult {
    val q = arg.trim()
    if (q.isEmpty()) return PickResult.None("Type a model number or name after /model.")
    val n = q.toIntOrNull()
    if (n != null) {
        if (n in 1..models.size) return PickResult.Ok(models[n - 1])
        return PickResult.None("No model number $n. Send /model to see the list.")
    }
    models.firstOrNull { it.equals(q, ignoreCase = true) }?.let { return PickResult.Ok(it) }
    val low = q.lowercase()
    val hits = models.filter { it.lowercase().contains(low) }
    return when (hits.size) {
        0 -> PickResult.None("No model matches \"$q\". Send /model to see the list.")
        1 -> PickResult.Ok(hits[0])
        else -> PickResult.Ambiguous(hits)
    }
}

/** Exact id or name first, then providers whose id or name starts with [arg]. */
fun matchProviders(arg: String, list: List<ProviderInfo>): List<ProviderInfo> {
    val q = arg.trim()
    if (q.isEmpty()) return emptyList()
    val exact = list.filter { it.id.equals(q, ignoreCase = true) || it.name.equals(q, ignoreCase = true) }
    if (exact.isNotEmpty()) return exact.take(1)
    val low = q.lowercase()
    return list.filter { it.id.lowercase().startsWith(low) || it.name.lowercase().startsWith(low) }
}

/** Picks from the connected-provider list: a 1-based number, an id, name or a unique prefix. */
fun pickProvider(arg: String, connected: List<ProviderInfo>): ProviderInfo? {
    val q = arg.trim()
    q.toIntOrNull()?.let { return connected.getOrNull(it - 1) }
    return matchProviders(q, connected).singleOrNull()
}

fun providerListReply(connected: List<ProviderInfo>, currentId: String): String {
    if (connected.isEmpty()) return "No providers are connected yet.\nSend /connect to see how to add an API key."
    return buildString {
        appendLine("Connected providers (${connected.size}). Switch with /provider <number|id>:")
        connected.forEachIndexed { i, p ->
            appendLine("${i + 1}. ${p.name} (${p.id})" + if (p.id == currentId) " — current" else "")
        }
        append("Change the model with /model.")
    }
}

fun modelListReply(provider: ProviderInfo, models: List<String>, current: String, limit: Int = GATEWAY_MODEL_LIMIT): String {
    if (models.isEmpty()) {
        return "${provider.name} has no model list saved. Send /model <model-id> to set one, or reconnect the key with /connect ${provider.id} <key>."
    }
    val shown = models.take(limit)
    val more = models.size - shown.size
    return buildString {
        appendLine("Models for ${provider.name} (${models.size}" + (if (more > 0) ", first ${shown.size}" else "") + "). Pick with /model <number> or /model <name>:")
        shown.forEachIndexed { i, m -> appendLine("${i + 1}. $m" + if (m == current) " — current" else "") }
        if (more > 0) append("Use /model <part of the name> to find one of the other $more.")
    }.trimEnd()
}

/** Parses Telegram getUpdates output. Skips bots, channels without a chat id and empty updates. */
fun parseTelegramUpdates(body: String): List<IncomingMessage> {
    val root = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList()
    if (!root.optBoolean("ok", false)) return emptyList()
    val arr = root.optJSONArray("result") ?: return emptyList()
    val out = mutableListOf<IncomingMessage>()
    for (i in 0 until arr.length()) {
        val update = arr.optJSONObject(i) ?: continue
        val id = update.optLong("update_id", 0)
        val msg = update.optJSONObject("message") ?: continue
        val from = msg.optJSONObject("from")
        if (from?.optBoolean("is_bot", false) == true) continue
        val chatId = msg.optJSONObject("chat")?.opt("id")?.toString()?.takeIf { it.isNotEmpty() && it != "null" } ?: continue
        val senderId = from?.opt("id")?.toString() ?: chatId
        val text = msg.optString("text").ifEmpty { msg.optString("caption") }
        val name = listOf(from?.optString("first_name").orEmpty(), from?.optString("last_name").orEmpty())
            .filter { it.isNotBlank() }.joinToString(" ").ifEmpty { from?.optString("username").orEmpty() }
        out += IncomingMessage(TG, chatId, senderId, text, updateId = id,
            messageId = msg.opt("message_id")?.toString().orEmpty(), senderName = name)
    }
    return out
}

/** Parses the messages array of a WhatsApp Cloud API webhook payload. */
fun parseWhatsAppWebhook(body: String): List<IncomingMessage> {
    val root = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList()
    val out = mutableListOf<IncomingMessage>()
    val entries = root.optJSONArray("entry") ?: return emptyList()
    for (i in 0 until entries.length()) {
        val changes = entries.optJSONObject(i)?.optJSONArray("changes") ?: continue
        for (j in 0 until changes.length()) {
            val value = changes.optJSONObject(j)?.optJSONObject("value") ?: continue
            val names = mutableMapOf<String, String>()
            value.optJSONArray("contacts")?.let { c ->
                for (k in 0 until c.length()) c.optJSONObject(k)?.let { n ->
                    names[n.optString("wa_id")] = n.optJSONObject("profile")?.optString("name").orEmpty()
                }
            }
            val msgs = value.optJSONArray("messages") ?: continue
            for (k in 0 until msgs.length()) {
                val m = msgs.optJSONObject(k) ?: continue
                val from = m.optString("from").takeIf { it.isNotEmpty() } ?: continue
                val text = when (m.optString("type")) {
                    "text" -> m.optJSONObject("text")?.optString("body").orEmpty()
                    "button" -> m.optJSONObject("button")?.optString("text").orEmpty()
                    "interactive" -> m.optJSONObject("interactive")?.optJSONObject("button_reply")?.optString("title").orEmpty()
                    else -> ""
                }
                out += IncomingMessage(WA, from, from, text, messageId = m.optString("id"),
                    senderName = names[from].orEmpty())
            }
        }
    }
    return out
}

/** Parses the inbox response of PalmForge's WhatsApp relay worker (see relay/whatsapp-relay.js). */
fun parseRelayInbox(body: String): List<IncomingMessage> {
    val root = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList()
    val arr = root.optJSONArray("messages") ?: return emptyList()
    val out = mutableListOf<IncomingMessage>()
    for (i in 0 until arr.length()) {
        val m = arr.optJSONObject(i) ?: continue
        val from = m.optString("from").takeIf { it.isNotEmpty() } ?: continue
        val text = m.optString("text")
        out += IncomingMessage(WA, from, from, text, messageId = m.optString("id"), seq = m.optLong("seq", 0),
            senderName = m.optString("name"))
    }
    return out
}

fun pairingReply(allowed: Boolean, alreadyPaired: Boolean): String = when {
    alreadyPaired -> "This chat is already paired with PalmForge."
    allowed -> "Paired with PalmForge. Send a message to start chatting, or /help for commands."
    else -> "Invalid or expired pairing code. Create a new code in PalmForge under Messaging."
}

fun helpReply(channel: String): String =
    "PalmForge via $channel\n" +
        "Send a message to chat with your model.\n" +
        "/model [number|name] — list or choose a model\n" +
        "/freemodel [number|name] — list or pick only free models\n" +
        "/provider [number|id] — list or switch the connected provider\n" +
        "/connect [provider key] — connect a provider or see how\n" +
        "/disconnect <provider> — remove a provider's key\n" +
        "/new — start a fresh conversation\n" +
        "/rename <title> — name this conversation\n" +
        "/remember <note> — save a note (user:, pref:, project: or fact:)\n" +
        "/memory [search] — list or search saved notes\n" +
        "/forget <number> — delete a note\n" +
        "/opencode — list OpenCode's models (server must be running)\n" +
        "/startopencode — start the OpenCode server\n" +
        "/stopopencode — stop the OpenCode server\n" +
        "/status — show provider, model and project\n" +
        "/phone — phone diagnostics\n" +
        "/pair CODE — pair this chat (only before pairing)\n" +
        "/help — this list"

const val PRIVATE_BOT_REPLY = "This bot is private. Ask the owner for a pairing code and send /pair CODE."

/** Models marked Free (same rule as the app's "Free only" filter): OpenRouter ":free" and Z.ai Flash. */
fun freeModels(providerId: String, models: List<String>): List<String> =
    models.filter { costStatus(providerId, it) == CostStatus.FREE_CONFIRMED }

fun freeModelListReply(provider: ProviderInfo, free: List<String>, current: String, limit: Int = GATEWAY_MODEL_LIMIT): String {
    if (free.isEmpty()) {
        return "${provider.name} has no models marked Free. Free is confirmed for OpenRouter's :free models and Z.ai's Flash models. Switch provider with /provider, or see /model."
    }
    val shown = free.take(limit)
    val more = free.size - shown.size
    return buildString {
        appendLine("Free models for ${provider.name} (${free.size}" + (if (more > 0) ", first ${shown.size}" else "") + "). Pick with /freemodel <number> or /freemodel <name>:")
        shown.forEachIndexed { i, m -> appendLine("${i + 1}. $m" + if (m == current) " — current" else "") }
        if (more > 0) append("Use /freemodel <part of the name> to find one of the other $more.")
    }.trimEnd()
}

/** Formats the list returned by OpenCode's /api/model. */
fun openCodeListReply(models: List<Pair<String, String>>, current: String, limit: Int = 60): String {
    if (models.isEmpty()) return "OpenCode reported no chat models. Check Setup → OpenCode."
    val shown = models.take(limit)
    val more = models.size - shown.size
    return buildString {
        appendLine("OpenCode models (${models.size}" + (if (more > 0) ", first ${shown.size}" else "") + "). OpenCode picks from this list when you chat in Agent mode:")
        shown.forEachIndexed { i, (id, name) ->
            appendLine("${i + 1}. $id" + (if (name.isNotEmpty() && name != id) " — $name" else "") + (if (id == current) " — current" else ""))
        }
        if (more > 0) append("…and $more more. Open PalmForge's model picker to see the full list.")
    }.trimEnd()
}

/** Chat-list title for a gateway conversation: "(topic) - channel", e.g. "Trip planning - telegram". */
fun gatewayChatTitle(topic: String, channel: String, limit: Int = 48): String {
    val suffix = if (channel.isBlank()) "" else " - $channel"
    var base = topic.replace(Regex("\\s+"), " ").trim()
    if (suffix.isNotEmpty() && base.endsWith(suffix, ignoreCase = true)) base = base.dropLast(suffix.length).trim()
    if (base.isEmpty()) base = "New chat"
    if (base.length > limit) base = base.take(limit).trimEnd() + "…"
    return base + suffix
}

/** Commands shown in Telegram's slash-command menu (Bot API setMyCommands). */
val TELEGRAM_COMMANDS: List<Pair<String, String>> = listOf(
    "model" to "List or choose a model",
    "freemodel" to "List or pick only free models",
    "provider" to "List or switch the connected provider",
    "connect" to "Connect a provider key or see how",
    "disconnect" to "Remove a provider key",
    "new" to "Start a new conversation",
    "rename" to "Rename this conversation",
    "remember" to "Save a note (user:, pref:, project:, fact:)",
    "memory" to "List or search saved notes",
    "forget" to "Delete a note by its number",
    "opencode" to "List OpenCode models",
    "startopencode" to "Start the OpenCode server",
    "stopopencode" to "Stop the OpenCode server",
    "status" to "Show provider, model and project",
    "phone" to "Phone diagnostics",
    "help" to "List commands",
    "pair" to "Pair this chat with a code",
)

// ---- Telegram Bot API ----

/** Minimal Telegram Bot API client (long polling). Blocking; call from IO. Never puts the token in errors. */
class TelegramApi(private val token: String) {
    @Volatile private var active: HttpURLConnection? = null

    private fun sanitize(s: String) = redact(s.replace(token, "[telegram-token]").replace(Regex("""bot\d+:[A-Za-z0-9_-]+"""), "bot[redacted]"))

    private fun call(method: String, payload: JSONObject?, timeoutMs: Int = 30_000): JSONObject {
        val c = (URL("https://api.telegram.org/bot$token/$method").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            instanceFollowRedirects = false
            connectTimeout = 15_000
            readTimeout = timeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        active = c
        try {
            c.outputStream.use { it.write((payload ?: JSONObject()).toString().toByteArray()) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull()
            if (code !in 200..299 || json == null || !json.optBoolean("ok", false)) {
                val desc = json?.optString("description").orEmpty().ifEmpty { "HTTP $code" }
                error(sanitize(desc).take(200))
            }
            return json
        } finally {
            if (active === c) active = null
        }
    }

    fun cancel() { runCatching { active?.disconnect() } }

    /** Returns the bot username. Throws with a readable message for a bad token. */
    fun getMe(): String = call("getMe", null, 15_000).optJSONObject("result")?.optString("username").orEmpty()

    /** Publishes the slash-command menu Telegram shows next to the text field. Best effort. */
    fun setCommands(commands: List<Pair<String, String>>) {
        val arr = JSONArray()
        for ((command, description) in commands) arr.put(JSONObject().put("command", command).put("description", description))
        runCatching { call("setMyCommands", JSONObject().put("commands", arr), 10_000) }
    }

    /** Long poll for new messages. Returns updates and the next offset. */
    fun getUpdates(offset: Long, timeoutSec: Int = 20): List<IncomingMessage> {
        val result = call("getUpdates", JSONObject().put("offset", offset).put("timeout", timeoutSec)
            .put("allowed_updates", JSONArray().put("message")), (timeoutSec + 15) * 1000)
        return parseTelegramUpdates(result.put("ok", true).toString())
    }

    fun sendMessage(chatId: String, text: String): List<String> {
        val sent = mutableListOf<String>()
        for (chunk in splitMessage(text, 4000)) {
            call("sendMessage", JSONObject().put("chat_id", chatId).put("text", chunk)
                .put("disable_web_page_preview", true), 20_000)
            sent += chunk
        }
        return sent
    }
}

/** Verifies a token and returns the bot username. Blocking. */
fun checkTelegramToken(token: String): String = TelegramApi(token.trim()).getMe()

// ---- WhatsApp Cloud API + relay ----

/** Sends text through the WhatsApp Cloud API. Receiving needs the small relay in relay/whatsapp-relay.js. */
class WhatsAppApi(private val phoneNumberId: String, private val token: String) {
    private fun sanitize(s: String) = redact(s.replace(token, "[whatsapp-token]")).take(300)

    fun sendText(to: String, text: String): List<String> {
        val sent = mutableListOf<String>()
        for (chunk in splitMessage(text, 4000)) {
            val c = (URL("https://graph.facebook.com/$WA_GRAPH_VERSION/$phoneNumberId/messages").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "application/json")
            }
            val body = JSONObject().put("messaging_product", "whatsapp").put("recipient_type", "individual")
                .put("to", to).put("type", "text").put("text", JSONObject().put("preview_url", false).put("body", chunk))
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            val reply = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(reply).optJSONObject("error")?.optString("message") }.getOrNull().orEmpty()
                error(sanitize(msg.ifEmpty { "HTTP $code" }))
            }
            sent += chunk
        }
        return sent
    }
}

const val WA_GRAPH_VERSION = "v24.0"

/**
 * Polls the relay's inbox. The relay (relay/whatsapp-relay.js) is the webhook endpoint Meta calls;
 * the app collects messages from it and remembers the last sequence number it handled.
 */
class WhatsAppRelay(private val baseUrl: String, private val secret: String) {
    @Volatile private var active: HttpURLConnection? = null

    init {
        require(baseUrl.startsWith("https://")) { "Relay URL must start with https://" }
    }

    fun cancel() { runCatching { active?.disconnect() } }

    fun inbox(after: Long, waitSec: Int = 15): List<IncomingMessage> {
        val url = baseUrl.trimEnd('/') + "/inbox?after=$after&wait=${waitSec.coerceIn(0, 25)}&secret=" + URLEncoder.encode(secret, "UTF-8")
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = 15_000
            readTimeout = (waitSec + 20) * 1000
            setRequestProperty("Accept", "application/json")
        }
        active = c
        try {
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) error("Relay answered $code" + (if (code == 401 || code == 403) " (check the relay secret)" else ""))
            return parseRelayInbox(text)
        } finally {
            if (active === c) active = null
        }
    }
}
