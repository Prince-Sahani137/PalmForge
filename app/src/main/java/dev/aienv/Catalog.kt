package dev.aienv

enum class Tier(val label: String) {
    FREE_MODELS("Free models"), FREE_TIER("Free tier"), TRIAL("Trial credit"), PAID("Paid"), OWN("Your endpoint"), UNCHECKED("Check pricing")
}

data class ProviderInfo(
    val id: String, val name: String, val url: String, val tier: Tier,
    val note: String, val keyPage: String = "", val docs: String = "",
)

/** Checked against each provider's own pages. Terms change, so the app shows this date. */
const val CHECKED = "25 Dec 2026"

const val CUSTOM = "custom"

private val ZAI_FREE = listOf("glm-4.7-flash", "glm-4.5-flash", "glm-4.6v-flash")

val CATALOG = listOf(
    ProviderInfo("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", Tier.FREE_MODELS,
        "Models ending in :free cost nothing: 20 requests a minute, 50 a day (1,000 a day once you have bought 10 credits).",
        "https://openrouter.ai/keys", "https://openrouter.ai/docs/api/reference/limits"),
    ProviderInfo("google", "Google AI Studio", "https://generativelanguage.googleapis.com/v1beta/openai", Tier.FREE_TIER,
        "Some models only; Pro and image models are excluded. Google uses free-tier content to improve its products.",
        "https://aistudio.google.com/apikey", "https://ai.google.dev/gemini-api/docs/pricing"),
    ProviderInfo("groq", "Groq", "https://api.groq.com/openai/v1", Tier.FREE_TIER,
        "Free plan with per-model limits. Your exact limits are on your Groq account page.",
        "https://console.groq.com/keys", "https://console.groq.com/docs/rate-limits"),
    ProviderInfo("nvidia", "NVIDIA NIM", "https://integrate.api.nvidia.com/v1", Tier.FREE_TIER,
        "Free for Developer Program members, for testing and prototyping only. Limits vary by model.",
        "https://build.nvidia.com", "https://forums.developer.nvidia.com/t/nvidia-nim-faq/300317"),
    ProviderInfo("zai", "Z.ai", "https://api.z.ai/api/paas/v4", Tier.FREE_MODELS,
        "GLM-4.7-Flash, GLM-4.5-Flash and GLM-4.6V-Flash are free. Other models are paid.",
        "https://z.ai", "https://docs.z.ai/guides/overview/pricing"),
    ProviderInfo("cerebras", "Cerebras", "https://api.cerebras.ai/v1", Tier.TRIAL,
        "$5 of credit for 30 days, after adding a payment method. Not free after that.",
        "https://cloud.cerebras.ai", "https://inference-docs.cerebras.ai/support/rate-limits"),
    ProviderInfo("mistral", "Mistral", "https://api.mistral.ai/v1", Tier.PAID,
        "Free mode does not include API requests. Needs prepaid credit or a plan with API usage.",
        "https://console.mistral.ai", "https://docs.mistral.ai/admin/billing-usage/usage-limits"),
    ProviderInfo("huggingface", "Hugging Face", "https://router.huggingface.co/v1", Tier.PAID,
        "Free accounts get no monthly credit. Needs bought credit or PRO.",
        "https://huggingface.co/settings/tokens", "https://huggingface.co/docs/inference-providers/pricing"),
    ProviderInfo("openai", "OpenAI", "https://api.openai.com/v1", Tier.PAID,
        "Paid API. A ChatGPT subscription does not include it.", "https://platform.openai.com/api-keys"),
    ProviderInfo("deepseek", "DeepSeek", "https://api.deepseek.com/v1", Tier.UNCHECKED, "Pricing and limits have not been checked."),
    ProviderInfo("xai", "xAI", "https://api.x.ai/v1", Tier.UNCHECKED, "Pricing and limits have not been checked."),
    ProviderInfo("fireworks", "Fireworks", "https://api.fireworks.ai/inference/v1", Tier.UNCHECKED, "Pricing and limits have not been checked."),
    ProviderInfo("deepinfra", "DeepInfra", "https://api.deepinfra.com/v1/openai", Tier.UNCHECKED, "Pricing and limits have not been checked."),
    ProviderInfo("sambanova", "SambaNova", "https://api.sambanova.ai/v1", Tier.UNCHECKED, "Pricing and limits have not been checked."),
    ProviderInfo("moonshot", "Moonshot", "https://api.moonshot.ai/v1", Tier.UNCHECKED, "Pricing and limits have not been checked."),
    ProviderInfo(CUSTOM, "Custom", "", Tier.OWN, "Any OpenAI-compatible address. For a server on this phone use http://127.0.0.1."),
)

fun providerFor(id: String) = CATALOG.firstOrNull { it.id == id } ?: CATALOG.last()

/** The catalogue entry for a saved base URL, or Custom. */
fun providerIdForUrl(url: String) =
    CATALOG.firstOrNull { it.url.isNotEmpty() && it.url == url.trim().trimEnd('/') }?.id ?: CUSTOM

enum class CostStatus(val label: String) {
    FREE_CONFIRMED("Free"), FREE_TIER_LIMITED("Free tier, limits vary"), PAID("Paid"), UNKNOWN("Price unknown")
}

/** Only what the catalogue notes support. Anything else is UNKNOWN, which is never treated as free. */
fun costStatus(providerId: String, model: String): CostStatus = when {
    providerId == "openrouter" && model.endsWith(":free") -> CostStatus.FREE_CONFIRMED
    providerId == "zai" && model.lowercase() in ZAI_FREE -> CostStatus.FREE_CONFIRMED
    providerId == "groq" || providerId == "nvidia" -> CostStatus.FREE_TIER_LIMITED
    providerFor(providerId).tier == Tier.PAID -> CostStatus.PAID
    else -> CostStatus.UNKNOWN
}

/** Used when a provider will not list its models. */
fun knownModels(providerId: String): List<String> = if (providerId == "zai") ZAI_FREE else emptyList()
