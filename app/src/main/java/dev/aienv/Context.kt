package dev.aienv

data class Message(val role: String, val text: String, val model: String = "")

/**
 * Text to send OpenCode for the last message in [history].
 * [seen] is how many messages its session has already been given (0 for a new session).
 * Anything said in Chat since then is included, so switching modes keeps the context.
 */
fun agentPrompt(history: List<Message>, seen: Int): String {
    val request = history.last().text
    val missed = history.dropLast(1).drop(seen)
        // An existing session already has its own replies.
        .filter { seen == 0 || it.model != "OpenCode" }
        .takeLast(20)
    if (missed.isEmpty()) return request
    val past = missed.joinToString("\n") { "${it.role}: ${withoutThoughts(it.text)}" }
    return "Earlier conversation:\n$past\n\nRequest:\n$request"
}

const val COMPACT = "Summary"

/** What Chat sends: the latest summary, if any, then the messages after it. */
fun chatContext(history: List<Message>, max: Int = 30): List<Message> {
    // Thinking is for the screen only.
    val history = history.map { if (it.model == "OpenCode") it.copy(text = withoutThoughts(it.text)) else it }
    val i = history.indexOfLast { it.model == COMPACT }
    if (i < 0) return history.takeLast(max)
    return listOf(Message("system", "Summary of the earlier conversation:\n${history[i].text}")) +
        history.drop(i + 1).takeLast(max - 1)
}
