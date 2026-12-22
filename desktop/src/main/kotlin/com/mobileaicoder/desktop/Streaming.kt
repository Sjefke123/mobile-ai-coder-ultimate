package com.mobileaicoder.desktop

import com.mobileaicoder.providers.*
import com.mobileaicoder.util.Net
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Shows a chat answer while it is being written: OpenAI-style services (also the AI on this computer) and Claude with an API key.
 * Anything else (tools, an error, a server that cannot stream) goes to the normal provider, which explains errors well.
 */
@OptIn(InternalCoroutinesApi::class)
class StreamingChat(private val account: Account, private val normal: AiProvider, private val onText: (String) -> Unit) : AiProvider {
    private val client = Net.builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(180, TimeUnit.SECONDS).build()

    private fun request(system: String, history: List<Msg>): Request? {
        val base = account.baseUrl.trimEnd('/')
        fun make(url: String, body: JsonObject, headers: Map<String, String>) = Request.Builder().url(url).apply { headers.forEach { header(it.key, it.value) } }
            .post(JsonObject(body + ("stream" to JsonPrimitive(true))).toString().toRequestBody("application/json".toMediaType())).build()
        return when (normal) {
            is OpenAiCompatProvider -> make("$base/chat/completions", normal.buildBody(system, history, emptyList()), if (account.apiKey.isBlank()) emptyMap() else mapOf("Authorization" to "Bearer ${account.apiKey}"))
            is AnthropicProvider -> make("$base/v1/messages", normal.buildBody(system, history, emptyList()), mapOf("x-api-key" to account.apiKey, "anthropic-version" to "2023-06-01"))
            else -> null
        }
    }
    private fun piece(o: JsonObject): String? = runCatching {
        val delta = if (normal is AnthropicProvider) o["delta"]!!.jsonObject["text"] else o["choices"]!!.jsonArray[0].jsonObject["delta"]!!.jsonObject["content"]
        (delta as? JsonPrimitive)?.contentOrNull
    }.getOrNull()

    override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>): AiReply {
        val req = (if (tools.isEmpty()) request(system, history) else null) ?: return normal.chat(system, history, tools)
        val call = client.newCall(req)
        val stop = currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { call.cancel() }
        val text = StringBuilder()
        try {
            val whole: AiReply? = withContext(Dispatchers.IO) {
                call.execute().use { r ->
                    if (!r.isSuccessful) return@use null
                    val source = r.body!!.source()
                    if (r.header("Content-Type").orEmpty().contains("json")) return@use Json.parseToJsonElement(source.readUtf8()).jsonObject.let { o -> if (normal is AnthropicProvider) normal.parse(o) else (normal as OpenAiCompatProvider).parse(o) }
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        if (!line.startsWith("data:")) continue
                        val data = line.removePrefix("data:").trim(); if (data == "[DONE]") break
                        val more = runCatching { piece(Json.parseToJsonElement(data).jsonObject) }.getOrNull()
                        if (!more.isNullOrEmpty()) { text.append(more); onText(text.toString()) }
                    }
                    if (text.isEmpty()) null else AiReply(text.toString(), emptyList())
                }
            }
            return whole ?: normal.chat(system, history, tools)
        } catch (e: java.io.IOException) {
            currentCoroutineContext().ensureActive()
            throw ProviderException("Network error: ${Net.explain(e.message)}")
        } finally { stop?.dispose(); onText("") }
    }
}
