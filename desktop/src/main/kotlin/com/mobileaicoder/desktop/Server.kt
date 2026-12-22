package com.mobileaicoder.desktop

import com.mobileaicoder.agent.Mode
import com.mobileaicoder.auth.OpenRouterAuth
import com.mobileaicoder.providers.*
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.*
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.concurrent.Executors
import kotlin.system.exitProcess

/**
 * The local web server behind the desktop app. It listens on 127.0.0.1 only, and every request needs the secret token that was given to
 * the app window at start (cookie), the right Host header (blocks DNS-rebinding), and JSON for every change (blocks form posts from other sites).
 */
class DServer(private val state: DState, val token: String = newToken(), port: Int = 0, private val onQuit: () -> Unit = { exitProcess(0) }) {
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 0)
    val port: Int get() = server.address.port
    val url: String get() = "http://127.0.0.1:$port/?t=$token"
    @Volatile var lastRequest = System.currentTimeMillis(); private set
    private var loginStatus = ""
    private var loginBusy = false

    init {
        server.createContext("/") { ex -> try { handle(ex) } catch (e: Throwable) { runCatching { send(ex, 500, "text/plain", "Error: ${e.message}".toByteArray()) } } finally { ex.close() } }
        server.executor = Executors.newCachedThreadPool { r -> Thread(r, "desktop-http").apply { isDaemon = true } }
        server.start()
    }
    fun stop() { server.stop(0); state.close() }

    private fun send(ex: HttpExchange, code: Int, type: String, body: ByteArray, extra: Map<String, String> = emptyMap()) {
        ex.responseHeaders.add("Content-Type", type); ex.responseHeaders.add("Cache-Control", "no-store"); ex.responseHeaders.add("X-Content-Type-Options", "nosniff")
        extra.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
        ex.sendResponseHeaders(code, if (ex.requestMethod == "HEAD") -1 else body.size.toLong()); if (ex.requestMethod != "HEAD") ex.responseBody.write(body)
    }
    private fun json(ex: HttpExchange, o: JsonElement, code: Int = 200) = send(ex, code, "application/json; charset=utf-8", o.toString().toByteArray())
    private fun fail(ex: HttpExchange, code: Int, msg: String) = json(ex, buildJsonObject { put("ok", false); put("error", msg) }, code)
    private fun query(ex: HttpExchange) = (ex.requestURI.rawQuery ?: "").split('&').filter { it.contains('=') }.associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
    private fun body(ex: HttpExchange): JsonObject = ex.requestBody.readBytes().toString(Charsets.UTF_8).takeIf { it.isNotBlank() }?.let { Json.parseToJsonElement(it).jsonObject } ?: JsonObject(emptyMap())
    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.contentOrNull
    private fun hasCookie(ex: HttpExchange) = ex.requestHeaders["Cookie"].orEmpty().joinToString(";").split(';').map { it.trim() }.any { it == "mac=$token" }
    private fun resource(name: String): ByteArray? = DServer::class.java.getResourceAsStream("/web/$name")?.readBytes()

    private fun handle(ex: HttpExchange) {
        val host = ex.requestHeaders.getFirst("Host").orEmpty()
        if (host != "127.0.0.1:$port" && host != "localhost:$port") return send(ex, 403, "text/plain", "Forbidden".toByteArray())
        val path = ex.requestURI.path
        val q = query(ex)
        if (path == "/" && q["t"] == token) return send(ex, 302, "text/plain", ByteArray(0), mapOf("Set-Cookie" to "mac=$token; Path=/; HttpOnly; SameSite=Strict", "Location" to "/"))
        if (hasCookie(ex)) lastRequest = System.currentTimeMillis()
        if (!hasCookie(ex)) return send(ex, 403, "text/html", "<h2>Open the app with its own link</h2><p>Start Mobile AI Coder again; it opens its window by itself.</p>".toByteArray())
        if (!path.startsWith("/api/")) {
            val name = if (path == "/") "index.html" else path.trimStart('/')
            val data = if (name.contains("..")) null else resource(name)
            return if (data == null) send(ex, 404, "text/plain", "Not found".toByteArray())
            else send(ex, 200, when { name.endsWith(".html") -> "text/html; charset=utf-8"; name.endsWith(".js") -> "text/javascript; charset=utf-8"; name.endsWith(".css") -> "text/css; charset=utf-8"; else -> "application/octet-stream" }, data)
        }
        if (ex.requestMethod == "POST" && ex.requestHeaders.getFirst("Content-Type").orEmpty().lowercase().startsWith("application/json").not()) return fail(ex, 415, "JSON required")
        try { api(ex, path, q) } catch (e: IllegalArgumentException) { fail(ex, 400, e.message ?: "Bad request") } catch (e: IllegalStateException) { fail(ex, 400, e.message ?: "Not possible") }
    }

    private fun sessionOf(b: JsonObject) = state.session(b.str("kind") ?: "chat", b.str("name") ?: error("name missing"))

    private fun sessionJson(s: DSession) = buildJsonObject {
        put("kind", s.kind); put("name", s.name); put("title", s.title); put("running", s.running); put("action", s.action)
        put("engine", s.engine); put("accountOverride", s.accountOverride); put("modelOverride", s.modelOverride)
        putJsonArray("lines") { s.lines.toList().forEach { l -> addJsonObject { put("k", l.kind); put("t", l.text) } } }
        s.approval?.let { a -> putJsonObject("approval") { put("id", a.id); put("description", a.description) } }
        putJsonArray("activity") { s.activity.toList().takeLast(60).forEach { add(it) } }
    }

    private fun api(ex: HttpExchange, path: String, q: Map<String, String>) {
        when (ex.requestMethod + " " + path) {
            "GET /api/state" -> json(ex, buildJsonObject {
                val c = state.cfg()
                put("activeId", c.activeId); put("autoEdit", c.autoEdit); put("home", state.homeDir.path); put("os", System.getProperty("os.name"))
                putJsonArray("accounts") { c.accounts.forEach { a -> addJsonObject { put("id", a.id); put("label", a.label); put("kind", a.kind.name); put("model", a.model); put("tier", a.tier.name); state.problemOf(a)?.let { put("problem", it) } } } }
                putJsonArray("chats") { state.listChats().forEach { s -> addJsonObject { put("name", s.name); put("title", s.title); put("running", s.running) } } }
                putJsonArray("projects") { state.listProjects().forEach { add(it) } }
                putJsonArray("providers") { ProviderKind.entries.filter { it != ProviderKind.LOCAL_PHONE }.forEach { k -> addJsonObject {
                    put("id", k.name); put("label", k.label); put("needsKey", k.needsKey); put("baseUrl", k.defaultBaseUrl); put("model", k.defaultModel); put("keyUrl", k.keyUrl); put("info", k.info) } } }
                state.updateInfo?.let { (v, n) -> putJsonObject("update") { put("version", v); put("notes", n); put("page", Updates.PAGE) } }; put("version", Version.current); put("loginBusy", loginBusy); put("loginStatus", loginStatus)
            })
            "POST /api/accounts" -> {
                val b = body(ex); val kind = ProviderKind.valueOf(b.str("kind") ?: error("provider missing"))
                val a = Account("", b.str("label")?.takeIf { it.isNotBlank() } ?: kind.label, kind, (b.str("baseUrl")?.takeIf { it.isNotBlank() } ?: kind.defaultBaseUrl).trim(), (b.str("model")?.takeIf { it.isNotBlank() } ?: kind.defaultModel).trim(), b.str("key").orEmpty().trim())
                require(!kind.needsKey || a.apiKey.isNotBlank()) { "Paste the key first" }
                try { kotlinx.coroutines.runBlocking { state.connect(a) }; json(ex, buildJsonObject { put("ok", true) }) }
                catch (e: ProviderException) { fail(ex, 400, if (e.httpStatus == 401 || e.httpStatus == 403 || e.httpStatus == 400) "That key was not accepted. Copy it again and paste the whole key." else e.message ?: "Could not connect") }
            }
            "POST /api/accounts/delete" -> { state.removeAccount(body(ex).str("id").orEmpty()); json(ex, buildJsonObject { put("ok", true) }) }
            "POST /api/accounts/retry" -> { state.retry(body(ex).str("id").orEmpty()); json(ex, buildJsonObject { put("ok", true) }) }
            "POST /api/active" -> { state.setActive(body(ex).str("id")); json(ex, buildJsonObject { put("ok", true) }) }
            "POST /api/settings" -> { body(ex)["autoEdit"]?.jsonPrimitive?.booleanOrNull?.let { state.setAutoEdit(it) }; json(ex, buildJsonObject { put("ok", true) }) }
            "POST /api/login/openrouter" -> {
                check(!loginBusy) { "A login is already waiting" }
                val pkce = OpenRouterAuth.newPkce(); val cb = OpenRouterAuth.CallbackServer()
                loginBusy = true; loginStatus = "Log in in the new browser tab, then come back here…"
                Thread({
                    try {
                        val code = cb.awaitCode()
                        if (code == null) loginStatus = "Login was not finished. Try again."
                        else { val key = OpenRouterAuth.exchange(code, pkce); val k = ProviderKind.OPENROUTER
                            state.addWithoutCheck(Account("", "OpenRouter (logged in)", k, k.defaultBaseUrl, k.defaultModel, key, Tier.STRONG)); loginStatus = "Logged in ✓" }
                    } catch (e: Exception) { loginStatus = "Login failed: " + com.mobileaicoder.util.Net.explain(e.message) } finally { loginBusy = false; cb.close() }
                }, "desktop-login").apply { isDaemon = true; start() }
                json(ex, buildJsonObject { put("url", OpenRouterAuth.loginUrl(cb.url, pkce)) })
            }
            "POST /api/session/create" -> { val b = body(ex); val s = state.create(b.str("kind") ?: "chat", b.str("name")); json(ex, sessionJson(s)) }
            "GET /api/session" -> json(ex, sessionJson(state.session(q["kind"] ?: "chat", q["name"] ?: error("name missing"))))
            "POST /api/session/send" -> { val b = body(ex); val s = sessionOf(b); if (b.str("account") != null || b.str("model") != null) state.choose(s, b.str("account"), b.str("model")); state.send(s, b.str("text").orEmpty()); json(ex, buildJsonObject { put("ok", true) }) }
            "POST /api/session/choose" -> { val b = body(ex); state.choose(sessionOf(b), b.str("account"), b.str("model")); json(ex, buildJsonObject { put("ok", true) }) }
            "POST /api/session/mode" -> { val b = body(ex); sessionOf(b).let { s -> if (s.kind == "code") s.mode = if (b.str("plan") == "true") Mode.PLAN else Mode.AGENT }; json(ex, buildJsonObject { put("ok", true) }) }
            "POST /api/session/stop" -> { state.stop(sessionOf(body(ex))); json(ex, buildJsonObject { put("ok", true) }) }
            "POST /api/session/approve" -> { val b = body(ex); state.answer(sessionOf(b), b.str("id").orEmpty(), b.str("allow") == "true"); json(ex, buildJsonObject { put("ok", true) }) }
            "POST /api/session/delete" -> { val b = body(ex); state.delete(b.str("kind") ?: "chat", b.str("name").orEmpty()); json(ex, buildJsonObject { put("ok", true) }) }
            "GET /api/media" -> json(ex, buildJsonObject {
                putJsonArray("jobs") { state.media.jobs.toList().asReversed().filter { it.file == null }.forEach { j -> addJsonObject { put("id", j.id); put("type", j.type); put("prompt", j.prompt); put("status", j.status); put("error", j.error) } } }
                putJsonArray("files") { state.media.files().forEach { f -> addJsonObject { put("name", f.name); put("video", f.name.endsWith(".mp4")); put("size", f.length()) } } }
                putJsonArray("makers") { state.cfg().accounts.forEach { a -> listOf("image", "video").filter { MediaStudio.canMake(it, a.kind) }.forEach { t -> addJsonObject { put("id", a.id); put("label", a.label); put("type", t); put("model", MediaStudio.defaultModel(t, a.kind)) } } } }
                put("folder", state.media.dir.path)
            })
            "POST /api/media/make" -> { val b = body(ex); val a = state.cfg().accounts.firstOrNull { it.id == b.str("account") }; require(a != null) { "Log in first: open the Login tab." }
                state.media.start(b.str("type").orEmpty(), a, b.str("model").orEmpty(), b.str("prompt").orEmpty()); json(ex, buildJsonObject { put("ok", true) }) }
            "POST /api/media/stop" -> { state.media.stop(body(ex).str("id").orEmpty()); json(ex, buildJsonObject { put("ok", true) }) }
            "POST /api/media/folder" -> { state.media.dir.mkdirs(); Launcher.openFolder(state.media.dir); json(ex, buildJsonObject { put("path", state.media.dir.path) }) }
            "GET /api/media/file" -> { val f = state.media.file(q["name"].orEmpty()); send(ex, 200, state.media.type(f.name)!!, f.readBytes(), if (q["download"] == "1") mapOf("Content-Disposition" to "attachment; filename=\"${f.name}\"") else emptyMap()) }
            "GET /api/engines" -> json(ex, buildJsonArray { state.engines().forEach { i -> addJsonObject { put("id", i.engine.id); put("label", i.engine.label); put("installed", i.path != null); put("version", i.version); put("loggedIn", i.loggedIn?.let { v -> JsonPrimitive(v) } ?: JsonNull)
                put("site", i.engine.site); put("install", state.installLog[i.engine.id]); put("npm", "npm install -g ${i.engine.npmPackage}"); put("canCheckLogin", i.engine.authArgs != null) } } })
            "POST /api/engine/install" -> { state.installEngine(body(ex).str("id").orEmpty()); json(ex, buildJsonObject { put("ok", true) }) }
            "POST /api/engine/login" -> { state.loginEngine(body(ex).str("id").orEmpty()); json(ex, buildJsonObject { put("ok", true) }) }
            "POST /api/session/engine" -> { val b = body(ex); state.setEngine(sessionOf(b), b.str("engine") ?: "builtin"); json(ex, buildJsonObject { put("ok", true) }) }
            "GET /api/files" -> json(ex, buildJsonArray { state.projectFiles(q["name"] ?: error("name missing")).forEach { (p, n) -> addJsonObject { put("path", p); put("size", n) } } })
            "GET /api/file" -> json(ex, buildJsonObject { put("text", state.readProjectFile(q["name"] ?: error("name missing"), q["path"] ?: error("path missing"))) })
            "POST /api/website" -> { val b = body(ex); json(ex, buildJsonObject { put("url", state.websiteUrl(b.str("name").orEmpty(), b.str("entry") ?: "index.html")) }) }
            "POST /api/folder" -> { val b = body(ex); val f = state.folderOf(b.str("kind") ?: "code", b.str("name").orEmpty()); Launcher.openFolder(f); json(ex, buildJsonObject { put("path", f.path) }) }
            "POST /api/quit" -> { json(ex, buildJsonObject { put("ok", true) }); Thread { Thread.sleep(300); onQuit() }.start() }
            else -> fail(ex, 404, "Unknown request")
        }
    }

    companion object { fun newToken(): String = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) } }
}
