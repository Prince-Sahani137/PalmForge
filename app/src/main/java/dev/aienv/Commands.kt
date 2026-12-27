package dev.aienv

import org.json.JSONArray
import org.json.JSONObject

/** Name, what it does, and whether it needs text after it. */
val COMMANDS = listOf(
    Triple("/new", "Start a new chat", false),
    Triple("/model", "Choose a model", true),
    Triple("/provider", "Models from a connected provider", true),
    Triple("/connect", "Add a provider's API key", true),
    Triple("/compact", "Summarize this chat to shorten its context", false),
    Triple("/rename", "Rename this chat", true),
    Triple("/archive", "Archive this chat", false),
    Triple("/copy", "Copy the last reply", false),
    Triple("/chat", "Switch to Chat mode", false),
    Triple("/opencode", "Switch to OpenCode Agent mode", false),
    Triple("/remember", "Save a note (user:, pref:, project: or fact:)", true),
    Triple("/memory", "List or search saved notes", true),
    Triple("/forget", "Delete a note by its number", true),
    Triple("/phone", "Phone stats", false),
    Triple("/messaging", "Telegram and WhatsApp gateway", false),
    Triple("/device", "Device mode: diagnostics and phone actions", false),
    Triple("/settings", "Open settings", false),
    Triple("/help", "List commands", false),
)

/** The command and its argument, or null for an ordinary message (including a path like /etc/hosts). */
fun parseCommand(text: String): Pair<String, String>? {
    val parts = text.trim().split(Regex("\\s+"), limit = 2)
    if (!parts[0].matches(Regex("/[a-zA-Z]*"))) return null
    return parts[0].lowercase() to parts.getOrElse(1) { "" }
}

/** OpenCode's name for a model from our catalogue, or "" when it cannot use that provider. */
fun agentRef(provider: String, model: String): String {
    if (model.isEmpty()) return ""
    val id = when (provider) { "fireworks" -> "fireworks-ai"; "moonshot" -> "moonshotai"; else -> provider }
    return "$id/${model.removePrefix("models/")}"
}

/**
 * Environment lines that register the Custom endpoint with OpenCode as provider "custom".
 * The config only references the key by variable name. Local servers may have no key.
 */
fun customAgentEnv(url: String, key: String, models: List<String>): String {
    if (validateProviderBase(url) != null || models.isEmpty()) return ""
    val entries = JSONObject()
    models.map { it.removePrefix("models/") }.distinct().forEach {
        entries.put(it, JSONObject().put("name", it).put("tool_call", true))
    }
    val provider = JSONObject()
        .put("name", "Custom")
        .put("npm", "@ai-sdk/openai-compatible")
        .put("env", JSONArray().put("PALMFORGE_CUSTOM_KEY"))
        .put("options", JSONObject().put("baseURL", url).put("apiKey", "{env:PALMFORGE_CUSTOM_KEY}"))
        .put("models", entries)
    val config = JSONObject().put("provider", JSONObject().put(CUSTOM, provider))
    val secret = key.filterNot { it == '\n' || it == '\r' }.ifEmpty { "local" }
    return "PALMFORGE_CUSTOM_KEY=$secret\nOPENCODE_CONFIG_CONTENT=$config"
}

/** Environment variables OpenCode reads keys from. */
val KEY_ENV = mapOf(
    "openrouter" to "OPENROUTER_API_KEY", "google" to "GOOGLE_GENERATIVE_AI_API_KEY", "groq" to "GROQ_API_KEY",
    "nvidia" to "NVIDIA_API_KEY", "zai" to "ZHIPU_API_KEY", "cerebras" to "CEREBRAS_API_KEY",
    "mistral" to "MISTRAL_API_KEY", "huggingface" to "HF_TOKEN", "openai" to "OPENAI_API_KEY",
    "deepseek" to "DEEPSEEK_API_KEY", "xai" to "XAI_API_KEY", "fireworks" to "FIREWORKS_API_KEY",
    "deepinfra" to "DEEPINFRA_API_KEY", "sambanova" to "SAMBANOVA_API_KEY", "moonshot" to "MOONSHOT_API_KEY",
)

/** "Always allow" needs a specific target: the action on the first line, then resources without wildcards. */
fun canRemember(request: String): Boolean {
    val target = request.substringAfter('\n', "")
    return target.isNotBlank() && '*' !in target
}
