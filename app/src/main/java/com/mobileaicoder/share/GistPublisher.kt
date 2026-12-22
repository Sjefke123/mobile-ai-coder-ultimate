package com.mobileaicoder.share

import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Publishes one text file as a *secret* GitHub gist (anyone with the link can read it) and returns its direct raw link. */
object GistPublisher {
    fun publish(token: String, fileName: String, content: String, client: OkHttpClient = com.mobileaicoder.util.Net.client(), apiBase: String = "https://api.github.com"): String {
        require(token.isNotBlank()) { "Add a GitHub token first (More → Git)" }
        require(content.isNotEmpty()) { "The file is empty" }
        require(content.length <= 1_000_000) { "File too large for a gist (max 1 MB). Use Share instead." }
        val body = buildJsonObject {
            put("description", "Shared from Mobile AI Coder"); put("public", false)
            putJsonObject("files") { putJsonObject(fileName) { put("content", content) } }
        }.toString()
        val req = Request.Builder().url("$apiBase/gists").header("Authorization", "Bearer $token").header("Accept", "application/vnd.github+json")
            .post(body.toRequestBody("application/json".toMediaType())).build()
        client.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            require(r.isSuccessful) { if (r.code == 401 || r.code == 403) "GitHub refused the token (it needs the \"gist\" permission)" else "GitHub error HTTP ${r.code}" }
            val files = Json.parseToJsonElement(text).jsonObject["files"]!!.jsonObject
            return files.values.first().jsonObject["raw_url"]!!.jsonPrimitive.content
        }
    }
}
