package com.mobileaicoder.providers

import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Base64

/** Text-to-image through an OpenAI-compatible `/images/generations` endpoint (OpenAI gpt-image-1, Gemini imagen, …). */
class ImageClient(private val baseUrl: String, private val apiKey: String, private val model: String, private val client: OkHttpClient = http) {
    suspend fun generate(prompt: String): ByteArray {
        val body = buildJsonObject { put("model", model); put("prompt", prompt); put("n", 1); put("size", "1024x1024") }
        val resp = postJson(baseUrl.trimEnd('/') + "/images/generations", mapOf("Authorization" to "Bearer $apiKey", "content-type" to "application/json"), body.toString())
        val first = resp["data"]?.jsonArray?.firstOrNull()?.jsonObject ?: throw ProviderException("No image in response")
        first["b64_json"]?.jsonPrimitive?.contentOrNull?.let { return Base64.getMimeDecoder().decode(it) }
        val url = first["url"]?.jsonPrimitive?.contentOrNull ?: throw ProviderException("No image data in response")
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            client.newCall(Request.Builder().url(url).build()).execute().use { r -> if (!r.isSuccessful) throw ProviderException("Image download failed (HTTP ${r.code})"); r.body!!.bytes() }
        }
    }
}

/** Text-to-speech through an OpenAI-compatible `/audio/speech` endpoint. Returns MP3 bytes. */
class SpeechClient(private val baseUrl: String, private val apiKey: String, private val model: String, private val voice: String = "alloy", private val client: OkHttpClient = http) {
    suspend fun synthesize(text: String): ByteArray = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val body = buildJsonObject { put("model", model); put("input", text.take(4000)); put("voice", voice) }.toString()
        val req = Request.Builder().url(baseUrl.trimEnd('/') + "/audio/speech").header("Authorization", "Bearer $apiKey")
            .post(body.toRequestBody("application/json".toMediaType())).build()
        client.newCall(req).execute().use { r -> if (!r.isSuccessful) throw ProviderException("HTTP ${r.code}: ${r.body?.string()?.take(200)}", r.code); r.body!!.bytes() }
    }
}

/** Default model names per provider for the special roles. The user can override them. */
object RoleDefaults {
    fun imageModel(kind: ProviderKind) = when (kind) { ProviderKind.OPENAI -> "gpt-image-1"; ProviderKind.GEMINI -> "imagen-3.0-generate-002"; else -> "" }
    fun speechModel(kind: ProviderKind) = when (kind) { ProviderKind.OPENAI -> "gpt-4o-mini-tts"; else -> "" }
}
