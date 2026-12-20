package com.mobileaicoder.providers

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

sealed interface Msg {
    data class User(val text: String) : Msg
    data class Assistant(val text: String, val toolCalls: List<ToolCall>) : Msg
    data class ToolResult(val callId: String, val name: String, val content: String, val isError: Boolean) : Msg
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
    if (kind.anthropicStyle) AnthropicProvider(baseUrl, apiKey, model) else OpenAiCompatProvider(baseUrl, apiKey, model)
