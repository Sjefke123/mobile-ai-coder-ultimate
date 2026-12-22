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

/** Looks for a newer version. The user starts the update with one button; the normal installer then replaces the app and opens it again. */
object Updates {
    private const val RAW = "https://raw.githubusercontent.com/Sjefke123/mobile-ai-coder-ultimate/main"
    const val MANIFEST = "$RAW/releases/desktop.json"
    const val PAGE = "https://github.com/Sjefke123/mobile-ai-coder-ultimate#desktop"

    /** True when the check itself worked. */
    fun check(state: DState, url: String = MANIFEST): Boolean = runCatching {
        com.mobileaicoder.util.Net.client().newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) return false
            val o = Json.parseToJsonElement(r.body!!.string()).jsonObject; val v = o["version"]!!.jsonPrimitive.content
            state.updateInfo = if (Version.isNewer(v, Version.current)) v to (o["notes"]?.jsonPrimitive?.content ?: "") else null
        }
        true
    }.getOrDefault(false)

    val MODES = setOf("update", "repair", "rollback")
    fun command(windows: Boolean = Os.windows, mode: String = "update"): List<String> {
        require(mode in MODES) { "Unknown action" }
        return if (windows) listOf("powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-Command", "\$env:MAC_MODE='$mode'; irm $RAW/install.ps1 | iex")
        else listOf("bash", "-c", "set -o pipefail; curl -fsSL $RAW/install.sh | MAC_MODE=$mode bash")
    }
    private val data get() = java.io.File(System.getProperty("user.home"), ".mobileaicoder")
    fun history(): List<String> = java.io.File(data, "update-history.log").takeIf { it.isFile }?.readLines()?.takeLast(30)?.reversed().orEmpty()
    fun previousVersion(): String? = java.io.File(data, "previous-version").takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }

    /** The installer runs on its own and closes this app when the download is complete, so a failed download changes nothing. */
    fun start(cmd: List<String>? = null, mode: String = "update") {
        val run = cmd ?: command(mode = mode)
        val log = java.io.File(System.getProperty("user.home"), ".mobileaicoder/update.log").also { it.parentFile.mkdirs() }
        ProcessBuilder(run).redirectErrorStream(true).redirectOutput(log).redirectInput(ProcessBuilder.Redirect.from(java.io.File(if (Os.windows) "NUL" else "/dev/null"))).start()
    }
}
