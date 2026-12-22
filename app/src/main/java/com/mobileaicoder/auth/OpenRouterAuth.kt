package com.mobileaicoder.auth

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * "Log in once in the browser, then use many AIs": OpenRouter's official OAuth-style PKCE login. The user signs in on openrouter.ai
 * (Google, GitHub or e-mail); the app receives an API key for the user's own OpenRouter account. No password or browser session is ever read.
 */
object OpenRouterAuth {
    const val BASE = "https://openrouter.ai"
    private val b64 = Base64.getUrlEncoder().withoutPadding()

    class Pkce(val verifier: String, val challenge: String)

    fun newPkce(): Pkce {
        val raw = ByteArray(48).also { SecureRandom().nextBytes(it) }
        val verifier = b64.encodeToString(raw)
        return Pkce(verifier, b64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))))
    }

    fun loginUrl(callback: String, pkce: Pkce, base: String = BASE) =
        "$base/auth?callback_url=${java.net.URLEncoder.encode(callback, "UTF-8")}&code_challenge=${pkce.challenge}&code_challenge_method=S256"

    /** Turns the one-time code into the user's API key. */
    fun exchange(code: String, pkce: Pkce, client: OkHttpClient = com.mobileaicoder.util.Net.client(), base: String = BASE): String {
        val body = """{"code":"$code","code_verifier":"${pkce.verifier}","code_challenge_method":"S256"}"""
        client.newCall(Request.Builder().url("$base/api/v1/auth/keys").post(body.toRequestBody("application/json".toMediaType())).build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            require(r.isSuccessful) { "Login failed (HTTP ${r.code}). Try again." }
            return Json.parseToJsonElement(text).jsonObject["key"]?.jsonPrimitive?.content ?: throw IllegalStateException("No key in the answer")
        }
    }

    /** A tiny web server on this phone (127.0.0.1) that catches the redirect after the browser login and reads `?code=`. */
    class CallbackServer : java.io.Closeable {
        private val server = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
        val url: String get() = "http://localhost:${server.localPort}/callback"

        /**
         * Blocks until the browser comes back (or the time is up). Returns the code, or null on timeout, refusal or close().
         * Browsers also open empty "just in case" connections and ask for icons; those are answered and ignored, they must not end the login.
         */
        fun awaitCode(timeoutMs: Int = 300_000): String? {
            val end = System.currentTimeMillis() + timeoutMs
            while (true) {
                val left = end - System.currentTimeMillis(); if (left <= 0) return null
                val s = try { server.soTimeout = left.toInt().coerceAtLeast(1); server.accept() } catch (e: java.io.IOException) { return null }
                val line = try { s.soTimeout = 1500; s.getInputStream().bufferedReader().readLine().orEmpty() } catch (e: java.io.IOException) { "" }   // GET /callback?code=xyz HTTP/1.1
                val callback = line.startsWith("GET /callback")
                val code = if (callback) Regex("[?&]code=([^&\\s]+)").find(line)?.groupValues?.get(1)?.let { URLDecoder.decode(it, "UTF-8") } else null
                val page = if (code != null) "<h2>Logged in ✓</h2><p>You can close this tab and go back to Mobile AI Coder.</p>" else "<h2>Login did not finish</h2><p>Go back to the app and try again.</p>"
                try {
                    if (line.isNotEmpty()) s.getOutputStream().apply {
                        write((if (callback) "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nConnection: close\r\n\r\n<html><body style=\"font-family:sans-serif;padding:24px\">$page</body></html>" else "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").toByteArray()); flush()
                    }
                } catch (_: java.io.IOException) { } finally { runCatching { s.close() } }
                if (code != null) return code
                if (callback && Regex("[?&]error=").containsMatchIn(line)) return null
            }
        }
        override fun close() { runCatching { server.close() } }
    }
}
