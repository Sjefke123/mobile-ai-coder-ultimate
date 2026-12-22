package com.mobileaicoder.providers

import kotlinx.serialization.json.*

class AnthropicProvider(private val baseUrl: String, private val apiKey: String, private val model: String) : AiProvider {

    internal fun buildBody(system: String, history: List<Msg>, tools: List<ToolDef>): JsonObject = buildJsonObject {
        put("model", model)
        put("max_tokens", 8192)
        if (system.isNotBlank()) put("system", system)
        putJsonArray("messages") {
            var i = 0
            while (i < history.size) {
                when (val m = history[i]) {
                    is Msg.User -> addJsonObject {
                        put("role", "user")
                        val pictures = m.images.mapNotNull { i -> i.base64()?.let { i.mime to it } }
                        if (pictures.isEmpty()) put("content", m.text) else putJsonArray("content") {
                            pictures.forEach { (mime, data) -> addJsonObject { put("type", "image"); putJsonObject("source") { put("type", "base64"); put("media_type", mime); put("data", data) } } }
                            addJsonObject { put("type", "text"); put("text", m.text) }
                        }
                    }
                    is Msg.Assistant -> addJsonObject {
                        put("role", "assistant")
                        putJsonArray("content") {
                            if (m.text.isNotBlank()) addJsonObject { put("type", "text"); put("text", m.text) }
                            m.toolCalls.forEach { c ->
                                addJsonObject { put("type", "tool_use"); put("id", c.id); put("name", c.name); put("input", c.args) }
                            }
                        }
                    }
                    is Msg.ToolResult -> {
                        // consecutive tool results must share one user message
                        addJsonObject {
                            put("role", "user")
                            putJsonArray("content") {
                                while (i < history.size && history[i] is Msg.ToolResult) {
                                    val r = history[i] as Msg.ToolResult
                                    addJsonObject {
                                        put("type", "tool_result"); put("tool_use_id", r.callId)
                                        put("content", r.content); if (r.isError) put("is_error", true)
                                    }
                                    i++
                                }
                            }
                        }
                        continue
                    }
                }
                i++
            }
        }
        if (tools.isNotEmpty()) putJsonArray("tools") {
            tools.forEach { t -> addJsonObject { put("name", t.name); put("description", t.description); put("input_schema", t.schema) } }
        }
    }

    internal fun parse(resp: JsonObject): AiReply {
        val text = StringBuilder()
        val calls = mutableListOf<ToolCall>()
        resp["content"]?.jsonArray?.forEach { b ->
            val o = b.jsonObject
            when (o["type"]?.jsonPrimitive?.content) {
                "text" -> text.append(o["text"]?.jsonPrimitive?.content.orEmpty())
                "tool_use" -> calls += ToolCall(
                    o["id"]!!.jsonPrimitive.content, o["name"]!!.jsonPrimitive.content,
                    o["input"]?.jsonObject ?: JsonObject(emptyMap())
                )
            }
        }
        return AiReply(text.toString(), calls)
    }

    override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>): AiReply {
        val url = baseUrl.trimEnd('/') + "/v1/messages"
        val headers = mapOf("x-api-key" to apiKey, "anthropic-version" to "2023-06-01", "content-type" to "application/json")
        return parse(postJson(url, headers, buildBody(system, history, tools).toString()))
    }
}
