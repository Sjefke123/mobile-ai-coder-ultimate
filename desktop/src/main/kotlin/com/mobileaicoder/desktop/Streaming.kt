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
 * Shows a chat answer while it is being written, for services that speak the OpenAI protocol (also the AI on this computer).
 * Anything else (tools, an error, a server that cannot stream) goes to the normal provider, which explains errors well.
 */
@OptIn(InternalCoroutinesApi::class)
class StreamingChat(private val account: Account, private val normal: OpenAiCompatProvider, private val onText: (String) -> Unit) : AiProvider {
    private val client = Net.builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(180, TimeUnit.SECONDS).build()

    override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>): AiReply {
        if (tools.isNotEmpty()) return normal.chat(system, history, tools)
        val body = JsonObject(normal.buildBody(system, history, tools) + ("stream" to JsonPrimitive(true))).toString()
        val req = Request.Builder().url(account.baseUrl.trimEnd('/') + "/chat/completions").apply { if (account.apiKey.isNotBlank()) header("Authorization", "Bearer ${account.apiKey}") }
            .post(body.toRequestBody("application/json".toMediaType())).build()
        val call = client.newCall(req)
        val stop = currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { call.cancel() }
        val text = StringBuilder()
        try {
            val whole: AiReply? = withContext(Dispatchers.IO) {
                call.execute().use { r ->
                    if (!r.isSuccessful) return@use null
                    val source = r.body!!.source()
                    if (r.header("Content-Type").orEmpty().contains("json")) return@use normal.parse(Json.parseToJsonElement(source.readUtf8()).jsonObject)
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        if (!line.startsWith("data:")) continue
                        val data = line.removePrefix("data:").trim(); if (data == "[DONE]") break
                        val piece = runCatching { (Json.parseToJsonElement(data).jsonObject["choices"]!!.jsonArray[0].jsonObject["delta"]!!.jsonObject["content"] as? JsonPrimitive)?.contentOrNull }.getOrNull()
                        if (!piece.isNullOrEmpty()) { text.append(piece); onText(text.toString()) }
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
