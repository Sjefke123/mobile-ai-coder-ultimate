package com.mobileaicoder.share

import com.mobileaicoder.agent.realPlace
import com.mobileaicoder.util.daemon
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

/**
 * A tiny web server on this phone (127.0.0.1 only) that serves one project folder, so a website the AI built opens in the real browser
 * with working links, CSS and JavaScript. Internal folders (.git, .mobileaicoder) are never served.
 */
class LocalWebServer(private val root: File) : Closeable {
    private val rootDir = realPlace(root)
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = server.localPort

    init {
        daemon("web-server") { while (!server.isClosed) { val s = try { server.accept() } catch (e: Exception) { break }; daemon("web-conn") { handle(s) } } }
    }

    private fun handle(s: Socket) = s.use {
        s.soTimeout = 10_000
        val reader = s.getInputStream().bufferedReader()
        val request = reader.readLine().orEmpty()                 // GET /path HTTP/1.1
        while (true) { val l = reader.readLine() ?: break; if (l.isEmpty()) break }
        val out = s.getOutputStream()
        fun send(code: String, type: String, body: ByteArray, head: Boolean = false) {
            out.write("HTTP/1.1 $code\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
            if (!head) out.write(body); out.flush()
        }
        val parts = request.split(" ")
        if (parts.size < 2 || parts[0] !in setOf("GET", "HEAD")) return@use send("405 Method Not Allowed", "text/plain", "Method not allowed".toByteArray())
        val rel = URLDecoder.decode(parts[1].substringBefore('?').substringBefore('#'), "UTF-8").trimStart('/')
        var f = try { realPlace(File(rootDir, rel)) } catch (e: java.io.IOException) { return@use send("404 Not Found", "text/plain", "Not found".toByteArray()) }
        if (f.isDirectory) f = File(f, "index.html")
        val inside = f.path == rootDir.path || f.path.startsWith(rootDir.path + File.separator)
        val hidden = f.relativeToOrNull(rootDir)?.path?.split(File.separatorChar)?.any { it == ".git" || it == ".mobileaicoder" } ?: true
        if (!inside || hidden || !f.isFile) return@use send("404 Not Found", "text/html; charset=utf-8", "<h2>Not found</h2><p>${rel.replace("<", "&lt;")}</p>".toByteArray())
        send("200 OK", mime(f.name), f.readBytes(), parts[0] == "HEAD")
    }

    override fun close() { runCatching { server.close() } }

    companion object {
        fun mime(name: String) = when (name.substringAfterLast('.', "").lowercase()) {
            "html", "htm" -> "text/html; charset=utf-8"; "css" -> "text/css; charset=utf-8"; "js", "mjs" -> "text/javascript; charset=utf-8"
            "json" -> "application/json"; "svg" -> "image/svg+xml"; "png" -> "image/png"; "jpg", "jpeg" -> "image/jpeg"; "gif" -> "image/gif"; "webp" -> "image/webp"
            "ico" -> "image/x-icon"; "txt", "md" -> "text/plain; charset=utf-8"; "woff2" -> "font/woff2"; "woff" -> "font/woff"; "mp3" -> "audio/mpeg"; "mp4" -> "video/mp4"
            else -> "application/octet-stream"
        }
    }
}
