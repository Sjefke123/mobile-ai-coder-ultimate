package com.mobileaicoder.update

import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest

data class UpdateInfo(val versionCode: Int, val versionName: String, val apkUrl: String, val sha256: String, val notes: String)

/** Checks the project's GitHub repo for a newer APK, downloads it and verifies its SHA-256 before installation. */
object Updater {
    const val MANIFEST_URL = "https://raw.githubusercontent.com/Sjefke123/mobile-ai-coder-ultimate/main/releases/latest.json"

    /** Only download from this project's own GitHub locations. */
    fun trusted(url: String) = url.startsWith("https://github.com/Sjefke123/mobile-ai-coder-ultimate/") ||
        url.startsWith("https://raw.githubusercontent.com/Sjefke123/mobile-ai-coder-ultimate/")

    fun parse(text: String): UpdateInfo {
        val o = Json.parseToJsonElement(text).jsonObject
        fun s(k: String) = o[k]?.jsonPrimitive?.contentOrNull ?: throw IllegalArgumentException("latest.json is missing '$k'")
        return UpdateInfo(s("versionCode").toInt(), s("versionName"), s("apkUrl"), s("sha256").lowercase(), o["notes"]?.jsonPrimitive?.contentOrNull.orEmpty())
    }

    /** Blocking. Returns the update if a newer version exists, otherwise null. */
    fun check(currentCode: Int, client: OkHttpClient = com.mobileaicoder.util.Net.client(), manifestUrl: String = MANIFEST_URL): UpdateInfo? {
        client.newCall(Request.Builder().url(manifestUrl).header("Cache-Control", "no-cache").build()).execute().use { r ->
            require(r.isSuccessful) { "Update check failed (HTTP ${r.code})" }
            val info = parse(r.body!!.string())
            return info.takeIf { it.versionCode > currentCode }
        }
    }

    /** Blocking. Streams the APK to [dest]; deletes it and throws if the checksum does not match. */
    fun download(info: UpdateInfo, dest: File, client: OkHttpClient = com.mobileaicoder.util.Net.client(), trustCheck: (String) -> Boolean = ::trusted, onProgress: (Int) -> Unit = {}) {
        require(trustCheck(info.apkUrl)) { "Refusing to download from an untrusted address" }
        dest.parentFile?.mkdirs()
        val md = MessageDigest.getInstance("SHA-256")
        client.newCall(Request.Builder().url(info.apkUrl).build()).execute().use { r ->
            require(r.isSuccessful) { "Download failed (HTTP ${r.code})" }
            val body = r.body!!; val total = body.contentLength(); var done = 0L; var lastPct = -1
            body.byteStream().use { input ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        out.write(buf, 0, n); md.update(buf, 0, n); done += n
                        if (total > 0) { val pct = (done * 100 / total).toInt(); if (pct != lastPct) { lastPct = pct; onProgress(pct) } }
                    }
                }
            }
        }
        val got = md.digest().joinToString("") { "%02x".format(it) }
        if (got != info.sha256) { dest.delete(); throw IllegalStateException("Download is corrupt (checksum mismatch)") }
    }
}
