package com.mobileaicoder.agent

import com.mobileaicoder.providers.Msg
import com.mobileaicoder.providers.ToolCall
import kotlinx.serialization.json.*
import java.io.File

data class StoredLine(val kind: String, val text: String)

/** Saves the conversation of a project (display lines + provider history) so a session can be resumed. */
object SessionStore {
    private fun file(root: File) = File(root, ".mobileaicoder/session.json")

    fun save(root: File, history: List<Msg>, lines: List<StoredLine>) {
        val j = buildJsonObject {
            putJsonArray("lines") { lines.takeLast(300).forEach { l -> addJsonObject { put("k", l.kind); put("t", l.text) } } }
            putJsonArray("history") {
                history.forEach { m ->
                    addJsonObject {
                        when (m) {
                            is Msg.User -> { put("r", "u"); put("t", m.text); if (m.images.isNotEmpty()) putJsonArray("i") { m.images.forEach { i -> addJsonObject { put("p", i.path); put("m", i.mime) } } } }
                            is Msg.Assistant -> { put("r", "a"); put("t", m.text); putJsonArray("c") { m.toolCalls.forEach { c -> addJsonObject { put("id", c.id); put("n", c.name); put("a", c.args) } } } }
                            is Msg.ToolResult -> { put("r", "t"); put("id", m.callId); put("n", m.name); put("t", m.content); put("e", m.isError) }
                        }
                    }
                }
            }
        }
        file(root).apply { parentFile?.mkdirs(); writeText(j.toString()) }
    }

    fun load(root: File): Pair<MutableList<Msg>, List<StoredLine>> {
        val f = file(root)
        if (!f.isFile) return mutableListOf<Msg>() to emptyList()
        return runCatching {
            val j = Json.parseToJsonElement(f.readText()).jsonObject
            val hist = j["history"]!!.jsonArray.map { e ->
                val o = e.jsonObject
                when (o["r"]!!.jsonPrimitive.content) {
                    "u" -> Msg.User(o["t"]!!.jsonPrimitive.content, o["i"]?.jsonArray?.map { com.mobileaicoder.providers.Image(it.jsonObject["p"]!!.jsonPrimitive.content, it.jsonObject["m"]!!.jsonPrimitive.content) }.orEmpty())
                    "a" -> Msg.Assistant(o["t"]!!.jsonPrimitive.content, o["c"]!!.jsonArray.map { c -> ToolCall(c.jsonObject["id"]!!.jsonPrimitive.content, c.jsonObject["n"]!!.jsonPrimitive.content, c.jsonObject["a"]!!.jsonObject) })
                    else -> Msg.ToolResult(o["id"]!!.jsonPrimitive.content, o["n"]!!.jsonPrimitive.content, o["t"]!!.jsonPrimitive.content, o["e"]!!.jsonPrimitive.boolean)
                }
            }.toMutableList()
            hist to j["lines"]!!.jsonArray.map { StoredLine(it.jsonObject["k"]!!.jsonPrimitive.content, it.jsonObject["t"]!!.jsonPrimitive.content) }
        }.getOrElse { mutableListOf<Msg>() to emptyList() }
    }

    fun clear(root: File) { file(root).delete() }
}
