package dev.aienv

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom

const val TG = "telegram"
const val WA = "whatsapp"

/** A message or button callback received from a messaging channel. Pure data so parsing can be unit tested. */
data class IncomingMessage(
    val channel: String, val chatId: String, val senderId: String, val text: String,
    val updateId: Long = 0, val messageId: String = "", val seq: Long = 0, val senderName: String = "",
    val callbackId: String = "", val callbackData: String = "", val chatType: String = "",
)

/**
 * Messaging authorization policy. The sender is the identity; a group chat ID is never an identity.
 * Private chats are required for every command (and for pairing). [chatType] is filled by the
 * Telegram parser; WhatsApp Cloud API messages are one-to-one by construction.
 */
object MessagingAccess {
    val SENSITIVE_COMMANDS = setOf(
        "/connect", "/disconnect", "/keys", "/remember", "/memory", "/forget", "/phone",
        "/startopencode", "/stopopencode", "/rename",
    )

    fun isPrivateChat(msg: IncomingMessage): Boolean = when (msg.channel) {
        TG -> (msg.chatType == "private" || msg.chatType.isEmpty()) && msg.senderId.isNotEmpty() && msg.senderId == msg.chatId
        WA -> msg.senderId.isNotEmpty() && msg.senderId == msg.chatId
        else -> false
    }

    fun isAuthorized(msg: IncomingMessage, allowedPeerIds: Set<String>): Boolean =
        isPrivateChat(msg) && msg.chatId == msg.senderId && msg.senderId in allowedPeerIds

    fun canPair(msg: IncomingMessage): Boolean = isPrivateChat(msg)

    /** All commands are private-chat only by default; sensitive commands are additionally listed here. */
    fun canRunCommand(msg: IncomingMessage, allowedPeerIds: Set<String>, command: String): Boolean =
        isAuthorized(msg, allowedPeerIds) && (command !in SENSITIVE_COMMANDS || isPrivateChat(msg))
}

/** Sliding-window pairing attempt limiter with per-sender and global cooldowns. Pure for JVM tests. */
class PairingRateLimiter(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val maxPerPeer: Int = 5,
    private val maxGlobal: Int = 30,
    private val windowMs: Long = 10 * 60_000L,
    private val cooldownMs: Long = 30_000L,
) {
    private val attempts = mutableMapOf<String, MutableList<Long>>()
    private val blockedUntil = mutableMapOf<String, Long>()
    private val global = ArrayDeque<Long>()

    private fun prune(times: MutableList<Long>, now: Long) = times.removeAll { now - it >= windowMs }

    @Synchronized
    fun allow(channel: String, senderId: String): Boolean {
        val now = clock()
        if (senderId.isEmpty()) return false
        val key = "$channel:$senderId"
        val times = attempts.getOrPut(key) { mutableListOf() }
        prune(times, now)
        val until = blockedUntil[key] ?: 0L
        while (global.isNotEmpty() && now - global.first() >= windowMs) global.removeFirst()
        if (now < until) return false
        if (global.size >= maxGlobal) return false
        return times.size < maxPerPeer
    }

    @Synchronized
    fun recordFailure(channel: String, senderId: String) {
        val now = clock()
        val key = "$channel:$senderId"
        val times = attempts.getOrPut(key) { mutableListOf() }
        prune(times, now)
        times += now
        if (times.size >= maxPerPeer) blockedUntil[key] = now + cooldownMs
        global.addLast(now)
        while (global.size > maxGlobal * 2) global.removeFirst()
    }

    @Synchronized
    fun recordSuccess(channel: String, senderId: String) {
        val key = "$channel:$senderId"
        attempts.remove(key)
        blockedUntil.remove(key)
    }
}

/** True only for an unused, unexpired, case-insensitively matching pairing code. */
fun pairCodeMatches(storedCode: String?, expires: Long, used: Boolean, input: String, now: Long): Boolean {
    if (used || storedCode.isNullOrEmpty() || expires <= now) return false
    val clean = input.trim().uppercase()
    return clean.isNotEmpty() && clean == storedCode.trim().uppercase()
}

/** Builds the relay inbox URL; the secret is sent in an Authorization header, never in the URL. */
fun relayInboxUrl(baseUrl: String, after: Long, waitSec: Int): URL {
    val base = baseUrl.trim()
    val uri = runCatching { java.net.URI(base) }.getOrElse { throw IllegalArgumentException("Invalid relay URL") }
    require(uri.scheme.equals("https", ignoreCase = true)) { "Relay URL must start with https://" }
    require(!uri.host.isNullOrBlank()) { "Invalid relay URL" }
    require(uri.userInfo == null) { "Relay URL must not contain credentials" }
    require(uri.query == null && uri.fragment == null) { "Relay URL must not contain a query or fragment" }
    return URL(base.trimEnd('/') + "/inbox?after=${after.coerceAtLeast(0)}&wait=${waitSec.coerceIn(0, 25)}")
}

data class MessagingPeer(val channel: String, val peerId: String, val label: String = "", val added: Long = 0)
data class MessagingLink(val channel: String, val peerId: String, val conversationId: String, val projectId: String = "", val created: Long = 0, val updated: Long = 0)

/** One inline keyboard button. [data] is sent back as a callback query; [url] opens a link instead. */
data class MenuButton(val text: String, val data: String = "", val url: String = "")

/** A gateway reply: plain text plus optional inline keyboard rows and a callback toast/alert. */
data class GatewayReply(
    val text: String, val buttons: List<List<MenuButton>> = emptyList(),
    val toast: String = "", val alert: String = "",
)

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
    val end = t.indexOfFirst { it.isWhitespace() }.let { if (it < 0) t.length else it }
    val head = t.substring(0, end).substringBefore('@').lowercase()
    if (!Regex("^/[a-z][a-z0-9_]*$").matches(head)) return null
    val arg = t.substring(end).trim()
    return when (head) {
        "/start" -> "/help" to arg
        "/models" -> "/models" to arg
        "/providers" -> "/provider" to arg
        "/keys", "/apikeys" -> "/keys" to arg
        "/setkey", "/addkey" -> "/connect" to arg
        "/delkey", "/removekey" -> "/disconnect" to arg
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

/** Parses Telegram getUpdates output, including inline keyboard callbacks. Skips bots and malformed updates. */
fun parseTelegramUpdates(body: String): List<IncomingMessage> {
    val root = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList()
    if (!root.optBoolean("ok", false)) return emptyList()
    val arr = root.optJSONArray("result") ?: return emptyList()
    fun personName(from: JSONObject?) = listOf(from?.optString("first_name").orEmpty(), from?.optString("last_name").orEmpty())
        .filter { it.isNotBlank() }.joinToString(" ").ifEmpty { from?.optString("username").orEmpty() }
    val out = mutableListOf<IncomingMessage>()
    for (i in 0 until arr.length()) {
        val update = arr.optJSONObject(i) ?: continue
        val id = update.optLong("update_id", 0)
        val callback = update.optJSONObject("callback_query")
        if (callback != null) {
            val from = callback.optJSONObject("from") ?: continue
            if (from.optBoolean("is_bot", false)) continue
            val senderId = from.opt("id")?.toString()?.takeIf { it.isNotEmpty() && it != "null" } ?: continue
            val msg = callback.optJSONObject("message")
            val chat = msg?.optJSONObject("chat")
            val chatId = chat?.opt("id")?.toString()?.takeIf { it.isNotEmpty() && it != "null" } ?: senderId
            val data = callback.optString("data").takeIf { it.isNotEmpty() } ?: continue
            out += IncomingMessage(TG, chatId, senderId, "", updateId = id,
                messageId = msg?.opt("message_id")?.toString().orEmpty(), senderName = personName(from),
                callbackId = callback.optString("id"), callbackData = data,
                chatType = chat?.optString("type").orEmpty())
            continue
        }
        val msg = update.optJSONObject("message") ?: continue
        val from = msg.optJSONObject("from") ?: continue
        if (from.optBoolean("is_bot", false)) continue
        val senderId = from.opt("id")?.toString()?.takeIf { it.isNotEmpty() && it != "null" } ?: continue
        val chat = msg.optJSONObject("chat")
        val chatId = chat?.opt("id")?.toString()?.takeIf { it.isNotEmpty() && it != "null" } ?: continue
        val text = msg.optString("text").ifEmpty { msg.optString("caption") }
        out += IncomingMessage(TG, chatId, senderId, text, updateId = id,
            messageId = msg.opt("message_id")?.toString().orEmpty(), senderName = personName(from),
            chatType = chat?.optString("type").orEmpty())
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
        "/models — Free or Paid model menus" + (if (channel == TG) " (buttons)" else "") + "\n" +
        "/model [number|name] — same menu, or pick a model directly\n" +
        "/freemodel [number|name] — list or pick only free models\n" +
        "/provider [number|id] — list or switch the connected provider\n" +
        "/keys — list, add, update or remove API keys\n" +
        "/connect <provider> <api-key> — add or update a provider key\n" +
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

// ---- Telegram inline model and key menus ----

/** How many models one menu page shows. */
const val MENU_PAGE = 12

/** One connected provider with the models shown in a tier: confirmed free only, or all. */
data class TierEntry(val provider: ProviderInfo, val models: List<String>)

/** Connected providers that have at least one model in the chosen tier. Free never falls back to paid models. */
fun tierEntries(connected: List<Pair<ProviderInfo, List<String>>>, free: Boolean): List<TierEntry> =
    connected.mapNotNull { (p, all) ->
        val list = if (free) freeModels(p.id, all) else all
        if (list.isEmpty()) null else TierEntry(p, list)
    }

/** Callback data for the /models buttons. Kept short so it fits Telegram's 64-byte limit. */
object ModelMenus {
    const val HOME = "mm:home"
    const val FREE = "mm:tier:f"
    const val PAID = "mm:tier:p"
    fun provider(tier: String, id: String, page: Int = 0) = if (page > 0) "mm:p:$tier:$id:$page" else "mm:p:$tier:$id"
    fun select(tier: String, id: String, index: Int) = "mm:s:$tier:$id:$index"
    fun openCode(tier: String, page: Int = 0) = if (page > 0) "mm:o:$tier:$page" else "mm:o:$tier"
    fun openCodeSelect(tier: String, index: Int) = "mm:so:$tier:$index"
}

/** Callback data for the /keys buttons. */
object KeyMenus {
    const val LIST = "kk:list"
    fun remove(id: String) = "kk:rm:$id"
    fun removeConfirm(id: String) = "kk:rm!:$id"
}

fun modelHomeReply(): GatewayReply = GatewayReply(
    "Choose a model group:\nFree — only confirmed free models.\nPaid — every model from connected providers.",
    listOf(listOf(MenuButton("Free", ModelMenus.FREE), MenuButton("Paid", ModelMenus.PAID))),
)

fun modelTierReply(
    free: Boolean, entries: List<TierEntry>, openCodeRunning: Boolean, currentProvider: String, currentModel: String,
): GatewayReply {
    val tier = if (free) "f" else "p"
    val title = if (free) "Free models" else "Paid and all models"
    val current = if (currentModel.isNotEmpty()) "Current: ${providerFor(currentProvider).name} / $currentModel" else "No model selected yet."
    val rows = mutableListOf<List<MenuButton>>()
    rows += listOf(MenuButton(if (openCodeRunning) "OpenCode (running)" else "OpenCode (not running)", ModelMenus.openCode(tier)))
    entries.forEach { e ->
        val isCurrent = e.provider.id == currentProvider
        val label = "${e.provider.name} (${e.models.size})" + if (isCurrent) " · current" else ""
        rows += listOf(MenuButton(label, ModelMenus.provider(tier, e.provider.id)))
    }
    rows += listOf(listOf(MenuButton("Back", ModelMenus.HOME)))
    val text = buildString {
        appendLine(title)
        appendLine(current)
        if (entries.isEmpty()) {
            appendLine(if (free) "No connected provider has confirmed free models yet. OpenRouter :free and Z.ai Flash are free. Add a key with /keys or /connect."
            else "No providers are connected yet. Send /keys to see how to add a key, or /connect <provider> <api-key>.")
        } else appendLine(if (free) "Only confirmed free models are listed." else "All models from connected providers are listed.")
        append(if (openCodeRunning) "OpenCode is running. Tap OpenCode to pick one of its models."
        else "Tap OpenCode to check its models (it must be running).")
    }
    return GatewayReply(text, rows)
}

fun providerModelsReply(
    free: Boolean, provider: ProviderInfo, models: List<String>, currentProvider: String, currentModel: String, page: Int = 0,
): GatewayReply {
    val tier = if (free) "f" else "p"
    val back = listOf(MenuButton("Back", "mm:tier:$tier"), MenuButton("Models", ModelMenus.HOME))
    if (models.isEmpty()) {
        val text = if (free) "${provider.name} has no models marked Free. Free is confirmed for OpenRouter's :free models and Z.ai's Flash models."
        else "${provider.name} has no model list saved. Send /connect ${provider.id} <api-key> to refresh models, or /model <model-id> to set one."
        return GatewayReply(text, listOf(back))
    }
    val pages = (models.size + MENU_PAGE - 1) / MENU_PAGE
    val p = page.coerceIn(0, pages - 1)
    val start = p * MENU_PAGE
    val rows = mutableListOf<List<MenuButton>>()
    models.drop(start).take(MENU_PAGE).forEachIndexed { i, m ->
        val mark = if (provider.id == currentProvider && m == currentModel) "✓ " else ""
        rows += listOf(MenuButton(mark + m, ModelMenus.select(tier, provider.id, start + i)))
    }
    val nav = mutableListOf<MenuButton>()
    if (p > 0) nav += MenuButton("‹ Prev", ModelMenus.provider(tier, provider.id, p - 1))
    if (p < pages - 1) nav += MenuButton("Next ›", ModelMenus.provider(tier, provider.id, p + 1))
    if (nav.isNotEmpty()) rows += nav.toList()
    rows += listOf(back)
    val title = if (free) "${provider.name} · free models (${models.size})" else "${provider.name} · all models (${models.size})"
    val extra = (if (pages > 1) "\nPage ${p + 1} of $pages" else "") +
        (if (provider.id == currentProvider && currentModel.isNotEmpty()) "\nCurrent: $currentModel" else "")
    return GatewayReply("$title$extra\nTap a model to use it.", rows)
}

/** Only confirmed-free OpenCode models are shown under Free. */
fun openCodeIsFree(model: String): Boolean {
    val slash = model.indexOf('/')
    if (slash <= 0 || slash == model.lastIndex) return false
    val provider = model.substring(0, slash).lowercase()
    val name = model.substring(slash + 1)
    val pid = when (provider) {
        "zhipuai", "zhipu", "zai" -> "zai"
        "google-ai", "googlegenerativeai" -> "google"
        else -> provider
    }
    return costStatus(pid, name) == CostStatus.FREE_CONFIRMED
}

fun openCodeTierModels(models: List<Pair<String, String>>, free: Boolean): List<Pair<String, String>> =
    if (free) models.filter { openCodeIsFree(it.first) } else models

fun openCodeMenuReply(free: Boolean, models: List<Pair<String, String>>, current: String, page: Int = 0): GatewayReply {
    val tier = if (free) "f" else "p"
    val back = listOf(MenuButton("Back", "mm:tier:$tier"), MenuButton("Models", ModelMenus.HOME))
    val list = openCodeTierModels(models, free)
    if (list.isEmpty()) {
        val text = if (free) "OpenCode has no confirmed free models. Try Paid, or pick another provider."
        else "OpenCode reported no chat models. Check Setup → OpenCode."
        return GatewayReply(text, listOf(back))
    }
    val pages = (list.size + MENU_PAGE - 1) / MENU_PAGE
    val p = page.coerceIn(0, pages - 1)
    val start = p * MENU_PAGE
    val rows = mutableListOf<List<MenuButton>>()
    list.drop(start).take(MENU_PAGE).forEachIndexed { i, (id, name) ->
        val label = (if (id == current) "✓ " else "") + id + if (name.isNotEmpty() && name != id) " — $name" else ""
        rows += listOf(MenuButton(label, ModelMenus.openCodeSelect(tier, start + i)))
    }
    val nav = mutableListOf<MenuButton>()
    if (p > 0) nav += MenuButton("‹ Prev", ModelMenus.openCode(tier, p - 1))
    if (p < pages - 1) nav += MenuButton("Next ›", ModelMenus.openCode(tier, p + 1))
    if (nav.isNotEmpty()) rows += nav.toList()
    rows += listOf(MenuButton("Refresh", ModelMenus.openCode(tier, p)), back[0], back[1])
    val title = if (free) "OpenCode · free models (${list.size})" else "OpenCode · all models (${list.size})"
    val pageLine = if (pages > 1) "\nPage ${p + 1} of $pages" else ""
    return GatewayReply("$title$pageLine\nTap a model to use it in Agent mode.", rows)
}

/** /keys: never shows a key; /connect adds or updates one and /disconnect removes one. */
fun keysReply(connected: List<ProviderInfo>): GatewayReply {
    val text = buildString {
        appendLine("API keys")
        if (connected.isEmpty()) appendLine("No providers are connected yet.")
        else appendLine("Connected: " + connected.joinToString(", ") { "${it.name} (${it.id})" })
        appendLine("Add or update: /connect <provider> <api-key>")
        appendLine("Remove: tap a button below, or /disconnect <provider>.")
        append("Provider ids: " + CATALOG.filter { it.id != CUSTOM }.joinToString(", ") { it.id })
    }
    return GatewayReply(text, connected.map { p -> listOf(MenuButton("Remove ${p.name}", KeyMenus.remove(p.id))) })
}

fun keyRemoveConfirmReply(p: ProviderInfo): GatewayReply = GatewayReply(
    "Remove ${p.name}'s API key from the encrypted vault? You can add it again with /connect ${p.id} <api-key>.",
    listOf(listOf(MenuButton("Remove key", KeyMenus.removeConfirm(p.id)), MenuButton("Cancel", KeyMenus.LIST))),
)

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
    "models" to "Browse free or paid models",
    "model" to "Model menu or pick by name",
    "freemodel" to "Pick only free models",
    "provider" to "List or switch the connected provider",
    "keys" to "Add, update or remove API keys",
    "connect" to "Add or update a provider key",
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

    /** Long poll for new messages and inline-button callbacks. */
    fun getUpdates(offset: Long, timeoutSec: Int = 20): List<IncomingMessage> {
        val result = call("getUpdates", JSONObject().put("offset", offset).put("timeout", timeoutSec)
            .put("allowed_updates", JSONArray().put("message").put("callback_query")), (timeoutSec + 15) * 1000)
        return parseTelegramUpdates(result.put("ok", true).toString())
    }

    private fun keyboard(rows: List<List<MenuButton>>): JSONObject {
        val keyboard = JSONArray()
        for (row in rows) {
            val line = JSONArray()
            for (b in row) {
                val text = b.text.replace(Regex("\\s+"), " ").trim().take(60).ifEmpty { "Open" }
                val button = JSONObject().put("text", text)
                if (b.url.isNotEmpty()) button.put("url", b.url)
                else button.put("callback_data", b.data.take(64))
                line.put(button)
            }
            if (line.length() > 0) keyboard.put(line)
        }
        return JSONObject().put("inline_keyboard", keyboard)
    }

    fun sendMessage(chatId: String, reply: GatewayReply): List<String> {
        val sent = mutableListOf<String>()
        val chunks = splitMessage(reply.text, 4000)
        for ((i, chunk) in chunks.withIndex()) {
            val payload = JSONObject().put("chat_id", chatId).put("text", chunk).put("disable_web_page_preview", true)
            if (i == chunks.lastIndex && reply.buttons.isNotEmpty()) payload.put("reply_markup", keyboard(reply.buttons))
            call("sendMessage", payload, 20_000)
            sent += chunk
        }
        return sent
    }

    fun sendMessage(chatId: String, text: String): List<String> = sendMessage(chatId, GatewayReply(text))

    /** Replaces a menu message with the next menu page. Falls back to a new message if Telegram refuses the edit. */
    fun editMessage(chatId: String, messageId: String, reply: GatewayReply): Boolean {
        val mid = messageId.toLongOrNull() ?: return false
        val payload = JSONObject().put("chat_id", chatId).put("message_id", mid)
            .put("text", reply.text.take(4096)).put("disable_web_page_preview", true)
        payload.put("reply_markup", keyboard(reply.buttons))
        val r = runCatching { call("editMessageText", payload, 15_000) }
        if (r.isSuccess) return true
        val err = r.exceptionOrNull()?.message.orEmpty()
        if (err.contains("message is not modified")) return true
        runCatching { sendMessage(chatId, reply) }
        return false
    }

    /** Answers a button tap: a toast by default, or a modal alert when [GatewayReply.alert] is set. */
    fun answerCallback(callbackId: String, reply: GatewayReply) {
        if (callbackId.isEmpty()) return
        val text = reply.alert.ifEmpty { reply.toast }.take(200)
        val payload = JSONObject().put("callback_query_id", callbackId)
        if (text.isNotEmpty()) payload.put("text", text)
        if (reply.alert.isNotEmpty()) payload.put("show_alert", true)
        runCatching { call("answerCallbackQuery", payload, 10_000) }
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
        require(secret.isNotBlank()) { "Relay secret is required" }
        relayInboxUrl(baseUrl, 0, 0)
    }

    fun cancel() { runCatching { active?.disconnect() } }

    fun inbox(after: Long, waitSec: Int = 15): List<IncomingMessage> {
        val url = relayInboxUrl(baseUrl, after, waitSec).toString()
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = 15_000
            readTimeout = (waitSec + 20) * 1000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer $secret")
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
