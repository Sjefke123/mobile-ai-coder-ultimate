package com.mobileaicoder.mcp

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

@Serializable
data class McpServer(val id: String, val name: String, val url: String, val token: String = "", val enabled: Boolean = true)
data class McpTool(val name: String, val description: String, val schema: JsonObject)

class McpException(msg: String) : Exception(msg)

/** Minimal MCP client for remote servers over Streamable HTTP (JSON or SSE replies): initialize, tools/list, tools/call. */
class McpClient(private val server: McpServer, private val http: OkHttpClient = com.mobileaicoder.util.Net.builder().readTimeout(120, TimeUnit.SECONDS).build()) {
    private var sessionId: String? = null
    private var nextId = 1
    private var ready = false
    private val json = Json { ignoreUnknownKeys = true }

    private fun post(body: JsonObject, expectReply: Boolean): JsonObject? {
        val rb = Request.Builder().url(server.url)
            .header("Accept", "application/json, text/event-stream")
            .header("Content-Type", "application/json")
        if (server.token.isNotBlank()) rb.header("Authorization", "Bearer ${server.token}")
        sessionId?.let { rb.header("Mcp-Session-Id", it) }
        http.newCall(rb.post(body.toString().toRequestBody("application/json".toMediaType())).build()).execute().use { r ->
            if (!r.isSuccessful) throw McpException("HTTP ${r.code}")
            r.header("Mcp-Session-Id")?.let { sessionId = it }
            if (!expectReply) return null
            val text = r.body?.string().orEmpty()
            val id = body["id"]
            val ct = r.header("Content-Type").orEmpty()
            val payload = if (ct.contains("event-stream")) {
                text.lines().filter { it.startsWith("data:") }.map { it.removePrefix("data:").trim() }
                    .mapNotNull { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }.firstOrNull { it["id"] == id }
            } else runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            val obj = payload ?: throw McpException("No reply from server")
            obj["error"]?.let { throw McpException(it.jsonObject["message"]?.jsonPrimitive?.content ?: "MCP error") }
            return obj["result"]?.jsonObject ?: JsonObject(emptyMap())
        }
    }

    private fun rpc(method: String, params: JsonObject = JsonObject(emptyMap())): JsonObject =
        post(buildJsonObject { put("jsonrpc", "2.0"); put("id", nextId++); put("method", method); put("params", params) }, true)!!

    @Synchronized fun connect() {
        if (ready) return
        rpc("initialize", buildJsonObject {
            put("protocolVersion", "2025-03-26"); putJsonObject("capabilities") {}
            putJsonObject("clientInfo") { put("name", "mobile-ai-coder"); put("version", "0.2.0") }
        })
        post(buildJsonObject { put("jsonrpc", "2.0"); put("method", "notifications/initialized") }, false)
        ready = true
    }

    @Synchronized fun listTools(): List<McpTool> {
        connect()
        return rpc("tools/list")["tools"]?.jsonArray?.map { t ->
            val o = t.jsonObject
            McpTool(o["name"]!!.jsonPrimitive.content, o["description"]?.jsonPrimitive?.contentOrNull.orEmpty(), o["inputSchema"]?.jsonObject ?: buildJsonObject { put("type", "object") })
        }.orEmpty()
    }

    @Synchronized fun callTool(name: String, args: JsonObject): String {
        connect()
        val r = rpc("tools/call", buildJsonObject { put("name", name); put("arguments", args) })
        val text = r["content"]?.jsonArray?.joinToString("\n") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull ?: "[${it.jsonObject["type"]?.jsonPrimitive?.contentOrNull} content]" }.orEmpty()
        if (r["isError"]?.jsonPrimitive?.booleanOrNull == true) throw McpException(text.ifBlank { "Tool reported an error" })
        return text.take(20_000)
    }
}
