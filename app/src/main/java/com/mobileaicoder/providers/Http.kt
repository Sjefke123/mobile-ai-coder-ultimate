package com.mobileaicoder.providers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal val http: OkHttpClient = com.mobileaicoder.util.Net.builder()
    .connectTimeout(20, TimeUnit.SECONDS)
    .readTimeout(180, TimeUnit.SECONDS)
    .build()

internal val jsonCodec = Json { ignoreUnknownKeys = true }

/** POSTs JSON and returns the parsed object. Cancels the network call if the coroutine is cancelled. Never logs headers. */
internal suspend fun postJson(url: String, headers: Map<String, String>, body: String): JsonObject =
    suspendCancellableCoroutine { cont ->
        val req = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }
            .post(body.toRequestBody("application/json".toMediaType())).build()
        val call = http.newCall(req)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(ProviderException("Network error: ${com.mobileaicoder.util.Net.explain(e.message)}"))
            }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    val text = it.body?.string().orEmpty()
                    if (!it.isSuccessful) {
                        cont.resumeWithException(ProviderException(when (it.code) {
                            402 -> "No credit left on this account (HTTP 402). Add credit on the provider's website, or pick a free model."
                            401, 403 -> "The key was refused (HTTP ${it.code}). Log in again or paste a new key."
                            429 -> "Too many requests right now (HTTP 429). Wait a moment and try again."
                            else -> "HTTP ${it.code}: ${text.take(500)}" }, it.code))
                    } else try {
                        cont.resume(jsonCodec.parseToJsonElement(text).jsonObject)
                    } catch (e: Exception) {
                        cont.resumeWithException(ProviderException("Invalid response: ${text.take(200)}"))
                    }
                }
            }
        })
    }
