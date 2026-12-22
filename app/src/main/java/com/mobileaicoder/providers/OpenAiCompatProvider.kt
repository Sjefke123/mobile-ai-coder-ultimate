package com.mobileaicoder.providers

import kotlinx.serialization.json.*

/** Works with OpenAI, Gemini (OpenAI endpoint), OpenRouter, DeepSeek, Mistral, Groq, Together, xAI, Ollama, LM Studio and custom servers. */
class OpenAiCompatProvider(private val baseUrl: String, private val apiKey: String, private val model: String, private val temperature: Double? = null) : AiProvider {

    internal fun buildBody(system: String, history: List<Msg>, tools: List<ToolDef>): JsonObject = buildJsonObject {
        put("model", model)
        temperature?.let { put("temperature", it); put("top_p", 0.9) }
        putJsonArray("messages") {
            if (system.isNotBlank()) addJsonObject { put("role", "system"); put("content", system) }
            history.forEach { m ->
                when (m) {
                    is Msg.User -> addJsonObject {
                        put("role", "user")
                        val pictures = m.images.mapNotNull { i -> i.base64()?.let { "data:${i.mime};base64,$it" } }
                        if (pictures.isEmpty()) put("content", m.text) else putJsonArray("content") {
                            addJsonObject { put("type", "text"); put("text", m.text) }
                            pictures.forEach { url -> addJsonObject { put("type", "image_url"); putJsonObject("image_url") { put("url", url) } } }
                        }
                    }
                    is Msg.Assistant -> addJsonObject {
                        put("role", "assistant")
                        if (m.text.isNotBlank()) put("content", m.text) else put("content", JsonNull)
                        if (m.toolCalls.isNotEmpty()) putJsonArray("tool_calls") {
                            m.toolCalls.forEach { c ->
                                addJsonObject {
                                    put("id", c.id); put("type", "function")
                                    putJsonObject("function") { put("name", c.name); put("arguments", c.args.toString()) }
                                }
                            }
                        }
                    }
                    is Msg.ToolResult -> addJsonObject {
                        put("role", "tool"); put("tool_call_id", m.callId); put("content", m.content)
                    }
                }
            }
        }
        if (tools.isNotEmpty()) putJsonArray("tools") {
            tools.forEach { t ->
                addJsonObject {
                    put("type", "function")
                    putJsonObject("function") { put("name", t.name); put("description", t.description); put("parameters", t.schema) }
                }
            }
        }
    }

    internal fun parse(resp: JsonObject): AiReply {
        val msg = resp["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject
            ?: throw ProviderException("Response has no choices")
        val text = (msg["content"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content.orEmpty()
        val calls = msg["tool_calls"]?.jsonArray?.map { c ->
            val f = c.jsonObject["function"]!!.jsonObject
            val raw = f["arguments"]?.jsonPrimitive?.content.orEmpty().ifBlank { "{}" }
            val args = try { jsonCodec.parseToJsonElement(raw).jsonObject } catch (e: Exception) { JsonObject(emptyMap()) }
            ToolCall(c.jsonObject["id"]?.jsonPrimitive?.content ?: f["name"]!!.jsonPrimitive.content, f["name"]!!.jsonPrimitive.content, args)
        }.orEmpty()
        return AiReply(text, calls)
    }

    override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>): AiReply {
        val url = baseUrl.trimEnd('/') + "/chat/completions"
        val headers = buildMap {
            put("content-type", "application/json")
            if (apiKey.isNotBlank()) put("Authorization", "Bearer $apiKey")
        }
        return parse(postJson(url, headers, buildBody(system, history, tools).toString()))
    }
}
