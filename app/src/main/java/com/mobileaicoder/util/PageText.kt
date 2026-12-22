package com.mobileaicoder.util

import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

object PageText {
    /** Turns HTML into readable text (drops scripts/styles/tags, decodes the common entities, collapses whitespace). */
    fun fromHtml(html: String): String {
        var t = html.replace(Regex("(?is)<(script|style|noscript|svg|head)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("(?i)<(br|/p|/div|/li|/h[1-6]|/tr)[^>]*>"), "\n").replace(Regex("(?s)<[^>]+>"), " ")
        t = t.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
        return t.lines().map { it.replace(Regex("\\s+"), " ").trim() }.filter { it.isNotEmpty() }.joinToString("\n")
    }

    fun looksLikeUrl(s: String) = s.trim().let { (it.startsWith("http://") || it.startsWith("https://")) && ' ' !in it && '\n' !in it }

    /** Downloads a public web page and returns its text. Logged-in pages cannot be read this way (share the text instead). */
    fun fetch(url: String, client: OkHttpClient = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()): String =
        client.newCall(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36").build()).execute().use { r ->
            require(r.isSuccessful) { "HTTP ${r.code}" }
            fromHtml(r.body!!.string().take(2_000_000))
        }
}
