package com.mobileaicoder.providers

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

sealed interface Msg {
    data class User(val text: String, val images: List<Image> = emptyList()) : Msg
    data class Assistant(val text: String, val toolCalls: List<ToolCall>) : Msg
    data class ToolResult(val callId: String, val name: String, val content: String, val isError: Boolean) : Msg
}

/** A picture sent along with a message: the file it is in and its type, for example image/png. */
data class Image(val path: String, val mime: String) {
    fun base64(): String? = java.io.File(path).takeIf { it.isFile && it.length() < 8_000_000 }?.let { java.util.Base64.getEncoder().encodeToString(it.readBytes()) }
}

data class ToolCall(val id: String, val name: String, val args: JsonObject)
data class ToolDef(val name: String, val description: String, val schema: JsonObject)
data class AiReply(val text: String, val toolCalls: List<ToolCall>)

class ProviderException(message: String, val httpStatus: Int? = null) : Exception(message)

interface AiProvider {
    suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>): AiReply
}

enum class ProviderKind(val label: String, val defaultBaseUrl: String, val defaultModel: String, val needsKey: Boolean = true, val anthropicStyle: Boolean = false) {
    ANTHROPIC("Anthropic Claude", "https://api.anthropic.com", "claude-sonnet-4-5", anthropicStyle = true),
    OPENAI("OpenAI", "https://api.openai.com/v1", "gpt-4.1"),
    GEMINI("Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash"),
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1", "anthropic/claude-sonnet-4.5"),
    DEEPSEEK("DeepSeek", "https://api.deepseek.com", "deepseek-chat"),
    MISTRAL("Mistral", "https://api.mistral.ai/v1", "codestral-latest"),
    GROQ("Groq", "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile"),
    TOGETHER("Together AI", "https://api.together.xyz/v1", "Qwen/Qwen2.5-Coder-32B-Instruct"),
    XAI("xAI", "https://api.x.ai/v1", "grok-code-fast-1"),
    LOCAL_PHONE("On this phone (local model)", "http://127.0.0.1:8080/v1", "local", needsKey = false),
    OLLAMA("Ollama (server on your network)", "http://192.168.1.10:11434/v1", "qwen2.5-coder", needsKey = false),
    LMSTUDIO("LM Studio (server on your network)", "http://192.168.1.10:1234/v1", "local-model", needsKey = false),
    CUSTOM_OPENAI("Custom OpenAI-compatible", "https://", "model-name"),
    CUSTOM_ANTHROPIC("Custom Anthropic-compatible", "https://", "model-name", anthropicStyle = true),
}

@Serializable
data class Account(
    val id: String,
    val label: String,
    val kind: ProviderKind,
    val baseUrl: String,
    val model: String,
    val apiKey: String = "",
    val tier: Tier = Tier.STRONG,
)

enum class Tier(val label: String) { FAST("Fast / cheap"), STRONG("Strong / reasoning") }

fun Account.toProvider(): AiProvider =
    if (kind.anthropicStyle) AnthropicProvider(baseUrl, apiKey, model) else OpenAiCompatProvider(baseUrl, apiKey, model, if (kind == ProviderKind.LOCAL_PHONE) 0.3 else null)

/** Plain-language explanation shown under each provider: how to get access and how it works. */
val ProviderKind.info: String get() = when (this) {
    ProviderKind.ANTHROPIC -> "Claude, by Anthropic — very good at coding.\nHow: go to console.anthropic.com → Settings → API keys → Create key, then paste it. You pay per use. A Claude Pro/Max chat subscription does not include API access."
    ProviderKind.OPENAI -> "GPT models by OpenAI.\nHow: go to platform.openai.com/api-keys → Create new secret key, then paste it. You pay per use. A ChatGPT Plus subscription does not include API access."
    ProviderKind.GEMINI -> "Google Gemini — has a free tier, the easiest start.\nHow: open aistudio.google.com/apikey, sign in with your Google account, tap Create API key, copy it and paste it. The free tier has daily limits."
    ProviderKind.OPENROUTER -> "One key for many models (Claude, GPT, Llama, free models…).\nHow: sign up at openrouter.ai → Keys → Create key. Pick a model name from their list, for example one ending in :free."
    ProviderKind.DEEPSEEK -> "DeepSeek — cheap and good at code.\nHow: platform.deepseek.com → API keys → Create. Top up a few dollars of credit."
    ProviderKind.MISTRAL -> "Mistral — model \"codestral-latest\" is made for code.\nHow: console.mistral.ai → API keys → Create key (free tier available)."
    ProviderKind.GROQ -> "Groq — extremely fast, has a free tier.\nHow: console.groq.com/keys → Create API key."
    ProviderKind.TOGETHER -> "Together AI — many open-source models.\nHow: api.together.ai → Settings → API keys."
    ProviderKind.XAI -> "xAI Grok models.\nHow: console.x.ai → API keys → Create."
    ProviderKind.LOCAL_PHONE -> "An AI model that runs inside this app, on your phone — no other app needed. One tap downloads a model (about 0.4–2 GB, use Wi-Fi); after that it works offline, free and private.\nIt is slower and less capable than cloud models, uses battery and RAM, and the phone may get warm. Best for small edits; use a cloud key for big projects.\nAdvanced: to use your own server (Termux, Ollama) pick Ollama or Custom instead."
    ProviderKind.OLLAMA -> "A model running on another computer in your home Wi-Fi.\nHow: install Ollama there, start it with OLLAMA_HOST=0.0.0.0, and put that computer's IP address in the Base URL."
    ProviderKind.LMSTUDIO -> "A model running in LM Studio on another computer in your Wi-Fi.\nHow: in LM Studio start the Local Server with 'Serve on local network', and put the computer's IP address in the Base URL."
    ProviderKind.CUSTOM_OPENAI -> "Any server that speaks the OpenAI API (vLLM, LiteLLM, your own).\nHow: enter its base URL (ending in /v1), model name and key."
    ProviderKind.CUSTOM_ANTHROPIC -> "Any server that speaks the Anthropic API.\nHow: enter its base URL, model name and key."
}

/** The page where a user creates a key for this provider. */
val ProviderKind.keyUrl: String get() = when (this) {
    ProviderKind.GEMINI -> "https://aistudio.google.com/apikey"
    ProviderKind.ANTHROPIC -> "https://console.anthropic.com/settings/keys"
    ProviderKind.OPENAI -> "https://platform.openai.com/api-keys"
    ProviderKind.DEEPSEEK -> "https://platform.deepseek.com/api_keys"
    ProviderKind.GROQ -> "https://console.groq.com/keys"
    ProviderKind.MISTRAL -> "https://console.mistral.ai/api-keys"
    ProviderKind.OPENROUTER -> "https://openrouter.ai/keys"
    ProviderKind.TOGETHER -> "https://api.together.ai/settings/api-keys"
    ProviderKind.XAI -> "https://console.x.ai"
    else -> ""
}
