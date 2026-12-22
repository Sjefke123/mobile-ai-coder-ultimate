package com.mobileaicoder.desktop

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request

object Version {
    val current: String = Version::class.java.getResourceAsStream("/version.txt")?.readBytes()?.toString(Charsets.UTF_8)?.trim() ?: "dev"
    /** "1.0.10" is newer than "1.0.9": compare number by number, never as text. */
    fun isNewer(candidate: String, installed: String): Boolean {
        val a = candidate.split('.').map { it.toIntOrNull() ?: return false }; val b = installed.split('.').map { it.toIntOrNull() ?: return false }
        for (i in 0 until maxOf(a.size, b.size)) { val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }; if (x != y) return x > y }
        return false
    }
}

/** Tells the user when a newer version exists. It only shows a message with the download page; it never replaces files by itself. */
object Updates {
    const val MANIFEST = "https://raw.githubusercontent.com/Sjefke123/mobile-ai-coder-ultimate/main/releases/desktop.json"
    const val PAGE = "https://github.com/Sjefke123/mobile-ai-coder-ultimate#desktop"

    fun check(state: DState, url: String = MANIFEST) {
        runCatching {
            val client = com.mobileaicoder.util.Net.client()
            client.newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (!r.isSuccessful) return
                val o = Json.parseToJsonElement(r.body!!.string()).jsonObject
                val v = o["version"]!!.jsonPrimitive.content
                if (Version.isNewer(v, Version.current)) state.updateInfo = v to (o["notes"]?.jsonPrimitive?.content ?: "")
            }
        }
    }
}
