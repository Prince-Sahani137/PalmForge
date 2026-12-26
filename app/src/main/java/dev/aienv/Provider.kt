package dev.aienv

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** A function offered to a compatible chat model. */
data class ChatTool(val name: String, val description: String, val parameters: JSONObject)

/** A tool call requested by the model. */
data class ToolCall(val id: String, val name: String, val arguments: String)

/** Why a finished stream must be rejected, or null. A finish_reason counts as an ending without [DONE]. */
fun streamProblem(done: Boolean, finish: String, hasToolCalls: Boolean): String? = when {
    !done && finish.isEmpty() -> "The reply was cut off before it finished."
    hasToolCalls && finish == "length" -> "The tool call was cut off by the length limit, so it was not run."
    else -> null
}

/** OpenAI-compatible adapter. All calls block, so run them off the main thread. */
class Provider(private val base: String, private val key: String) {
    init {
        validateProviderBase(base)?.let { throw IllegalArgumentException(it) }
    }

    @Volatile private var active: HttpURLConnection? = null

    private fun open(path: String): HttpURLConnection {
        validateProviderBase(base)?.let { throw IllegalArgumentException(it) }
        return (URL(base.trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false // never forward the key elsewhere
            connectTimeout = 15_000
            readTimeout = 90_000
            setRequestProperty("Authorization", "Bearer $key")
        }
    }

    private fun HttpURLConnection.check() {
        val code = responseCode
        if (code == 200) return
        error(when (code) {
            401, 403 -> "The provider rejected the API key ($code)."
            429 -> "Rate limit or quota reached (429). Try later or pick another model."
            else -> "Provider error $code: " + redact(errorStream?.bufferedReader()?.readText()?.let { if (key.isEmpty()) it else it.replace(key, "[key]") } ?: "")
        })
    }

    /** OpenRouter lists models without a key, so its key is checked here. Returns today's free usage. */
    fun openRouterUsage(): String {
        val c = open("/key").apply { check() }
        val free = JSONObject(c.inputStream.bufferedReader().readText()).optJSONObject("data")
            ?.optJSONObject("free_model_daily_requests") ?: return ""
        return "Free requests today: ${free.optInt("used")} of ${free.optInt("limit")}"
    }

    fun models(): List<String> {
        val c = open("/models").apply { check() }
        val data = JSONObject(c.inputStream.bufferedReader().readText()).getJSONArray("data")
        return List(data.length()) { data.getJSONObject(it).getString("id") }.sorted()
    }

    fun stream(model: String, history: List<Message>, onDelta: (String) -> Unit) {
        val messages = JSONArray()
        // Simple context window for now: the last 30 messages.
        history.takeLast(30).forEach { messages.put(JSONObject().put("role", it.role).put("content", it.text)) }
        streamMessages(model, messages, emptyList(), {}, onDelta)
    }

    /** Streaming request that may also return tool calls. Existing callers use [stream]. */
    fun streamMessages(model: String, messages: JSONArray, tools: List<ChatTool>, onToolCalls: (List<ToolCall>) -> Unit, onDelta: (String) -> Unit) {
        val c = open("/chat/completions")
        active = c
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        val body = JSONObject().put("model", model).put("messages", messages).put("stream", true)
        if (tools.isNotEmpty()) {
            val arr = JSONArray()
            tools.forEach { t ->
                arr.put(JSONObject().put("type", "function").put("function", JSONObject()
                    .put("name", t.name).put("description", t.description.take(300)).put("parameters", t.parameters)))
            }
            body.put("tools", arr)
        }
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        c.check()
        var done = false
        var finish = ""
        val calls = sortedMapOf<Int, CallBuilder>()
        c.inputStream.bufferedReader().useLines { lines ->
            for (line in lines) {
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") { done = true; break }
                val json = JSONObject(data)
                json.optJSONObject("error")?.let { error(it.optString("message", "Stream failed")) }
                val choice = json.optJSONArray("choices")?.optJSONObject(0) ?: continue
                if (!choice.isNull("finish_reason")) finish = choice.optString("finish_reason")
                val delta = choice.optJSONObject("delta") ?: continue
                if (!delta.isNull("content")) delta.optString("content").takeIf { it.isNotEmpty() }?.let(onDelta)
                delta.optJSONArray("tool_calls")?.let { tc ->
                    for (i in 0 until tc.length()) {
                        val part = tc.optJSONObject(i) ?: continue
                        val idx = part.optInt("index", i)
                        val b = calls.getOrPut(idx) { CallBuilder() }
                        part.optString("id").takeIf { it.isNotEmpty() }?.let { b.id = it }
                        val fn = part.optJSONObject("function")
                        if (fn != null) {
                            fn.optString("name").takeIf { it.isNotEmpty() }?.let { b.name.append(it) }
                            fn.optString("arguments").takeIf { it.isNotEmpty() }?.let { b.args.append(it) }
                        }
                    }
                }
            }
        }
        active = null
        // Some providers end with finish_reason without sending [DONE].
        streamProblem(done, finish, calls.isNotEmpty())?.let { error(it) }
        if (calls.isNotEmpty()) {
            onToolCalls(calls.values.map { c ->
                ToolCall(c.id.ifEmpty { "call_${c.name.hashCode()}" }, c.name.toString(), c.args.toString().ifEmpty { "{}" })
            })
        }
    }

    private class CallBuilder { var id = ""; val name = StringBuilder(); val args = StringBuilder() }

    fun cancel() { active?.disconnect() }
}
