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
class DServer(private val state: DState, val token: String = newToken(), port: Int = 0, private val openLink: (String) -> Boolean = Launcher::openLink, private val onQuit: () -> Unit = { exitProcess(0) }) {
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 0)
    val port: Int get() = server.address.port
    val url: String get() = "http://127.0.0.1:$port/?t=$token"
    @Volatile var lastRequest = System.currentTimeMillis(); private set
    @Volatile var pageSeen = false; private set      // did a window really load the page?
    @Volatile private var loginStatus = ""
    @Volatile private var loginBusy = false
    @Volatile private var loginServer: OpenRouterAuth.CallbackServer? = null

    init {
        server.createContext("/") { ex -> try { handle(ex) } catch (e: Throwable) { AppLog.add("Request ${ex.requestURI.path}: ${e.message}"); runCatching { send(ex, 500, "text/plain", "Error: ${e.message}".toByteArray()) } } finally { ex.close() } }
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
    private fun resource(name: String): ByteArray? = DServer::class.java.getResourceAsStream(if (name == "icon.png") "/icon.png" else "/web/$name")?.readBytes()

    private fun handle(ex: HttpExchange) {
        val host = ex.requestHeaders.getFirst("Host").orEmpty()
        if (host != "127.0.0.1:$port" && host != "localhost:$port") return send(ex, 403, "text/plain", "Forbidden".toByteArray())
        val path = ex.requestURI.path
        val q = query(ex)
        if (path == "/" && q["t"] == token) return send(ex, 302, "text/plain", ByteArray(0), mapOf("Set-Cookie" to "mac=$token; Path=/; HttpOnly; SameSite=Strict", "Location" to "/"))
        if (hasCookie(ex)) { lastRequest = System.currentTimeMillis(); }
        if (!hasCookie(ex)) return send(ex, 403, "text/html", "<h2>Open the app with its own link</h2><p>Start Mobile AI Coder again; it opens its window by itself.</p>".toByteArray())
        if (!path.startsWith("/api/")) {
            val name = if (path == "/") "index.html" else path.trimStart('/')
            val data = if (name.contains("..")) null else resource(name)
            return if (data == null) send(ex, 404, "text/plain", "Not found".toByteArray())
            else send(ex, 200, when { name.endsWith(".html") -> "text/html; charset=utf-8"; name.endsWith(".js") -> "text/javascript; charset=utf-8"; name.endsWith(".css") -> "text/css; charset=utf-8"; name.endsWith(".png") -> "image/png"; else -> "application/octet-stream" }, data)
        }
        if (ex.requestMethod == "POST" && ex.requestHeaders.getFirst("Content-Type").orEmpty().lowercase().startsWith("application/json").not()) return fail(ex, 415, "JSON required")
        try { if (!extra(ex, path, q)) api(ex, path, q) } catch (e: IllegalArgumentException) { fail(ex, 400, e.message ?: "Bad request") } catch (e: IllegalStateException) { fail(ex, 400, e.message ?: "Not possible") }
    }

    private fun sessionOf(b: JsonObject) = state.session(b.str("kind") ?: "chat", b.str("name") ?: error("name missing"))

    private fun sessionJson(s: DSession) = buildJsonObject {
        put("kind", s.kind); put("name", s.name); put("title", s.title); put("running", s.running); put("action", s.action); put("partial", s.partial); put("teamSize", s.teamSize); putJsonArray("team") { s.team.forEach { m -> addJsonObject { put("name", m.name); put("task", m.task); put("status", m.status) } } }
        put("engine", s.engine); put("automatic", s.automatic); put("using", state.usingLabel(s)); put("accountOverride", s.accountOverride); put("modelOverride", s.modelOverride)
        putJsonArray("lines") { s.lines.toList().forEach { l -> addJsonObject { put("k", l.kind); put("t", l.text) } } }
        s.approval?.let { a -> putJsonObject("approval") { put("id", a.id); put("description", a.description) } }
        putJsonArray("activity") { s.activity.toList().takeLast(60).forEach { add(it) } }
    }

    private fun ok(ex: HttpExchange, more: JsonObjectBuilder.() -> Unit = {}) = json(ex, buildJsonObject { put("ok", true); more() })
    private fun projectDir(name: String) = state.session("code", name).dir
    private fun idle(name: String) = require(!state.session("code", name).running) { "Wait until the AI is finished, or press Stop" }

    /** Projects, local AI extras, diagnostics and the update center. */
    private fun extra(ex: HttpExchange, path: String, q: Map<String, String>): Boolean {
        val post = ex.requestMethod == "POST"; val b = if (post && path.startsWith("/api/x/")) body(ex) else JsonObject(emptyMap())
        fun p(k: String) = b.str(k) ?: q[k] ?: throw IllegalArgumentException("$k missing")
        when (ex.requestMethod + " " + path.removePrefix("/api/x/")) {
            "POST ui-ready" -> { pageSeen = true; Startup.mark("First screen drawn"); ok(ex) }
            "GET diagnostics" -> json(ex, buildJsonObject {
                putJsonArray("checks") { Diagnostics.run(state).forEach { c -> addJsonObject { put("title", c.title); put("ok", c.ok); put("detail", c.detail); put("fix", c.fix); put("fixLabel", c.fixLabel); put("ask", c.ask) } } }
                putJsonArray("startup") { Startup.report().forEach { (n, ms) -> addJsonObject { put("name", n); put("ms", ms) } } }
                putJsonArray("log") { AppLog.tail(60).forEach { add(it) } }
            })
            "POST fix" -> { val m = Diagnostics.fix(state, p("id")); ok(ex) { put("message", m) } }
            "GET update" -> json(ex, buildJsonObject {
                put("version", Version.current); put("previous", Updates.previousVersion())
                putJsonArray("history") { Updates.history().forEach { add(it) } }
            })
            "POST update" -> { Updates.start(mode = p("mode")); ok(ex) }
            "GET hardware" -> json(ex, buildJsonObject {
                state.local.hardware().forEach { (k, v) -> put(k, v) }
            })
            "GET local" -> json(ex, buildJsonObject {
                val s = state.local.settings(); put("ctx", s.ctx); put("threads", s.threads); put("gpu", s.gpu); put("folder", state.local.modelsDir.path)
                put("cores", Runtime.getRuntime().availableProcessors())
                putJsonArray("history") { state.local.history().forEach { add(it) } }
            })
            "POST local/settings" -> { state.local.saveSettings(p("ctx").toInt(), p("threads").toInt(), p("gpu") == "true"); ok(ex) }
            "POST local/import" -> { val id = state.local.import(p("path")); state.localInstalled(state.local.spec(id)); ok(ex) }
            "POST local/folder" -> { state.local.modelsDir.mkdirs(); Launcher.openFolder(state.local.modelsDir); ok(ex) }
            "POST local/stop" -> { state.local.stop(); ok(ex) }
            "POST engine/test" -> { val m = state.testEngine(p("id")); ok(ex) { put("message", m) } }
            "POST team" -> { state.session(p("kind"), p("name")).teamSize = p("size").toInt().let { if (it in 2..4) it else 0 }; ok(ex) }
            "POST term/send" -> { state.terminal(p("name")).send(p("line")); ok(ex) }
            "GET term" -> { val t = state.terminal(p("name")); val (text, next) = t.read(q["from"]?.toLongOrNull() ?: 0); json(ex, buildJsonObject { put("text", text); put("next", next); put("alive", t.alive) }) }
            "POST term/restart" -> { state.terminal(p("name"), restart = true); ok(ex) }
            "POST export" -> { val f = state.export(state.session(p("kind"), p("name"))); ok(ex) { put("path", f.path) } }
            "GET project" -> { val dir = projectDir(p("name")); json(ex, buildJsonObject {
                put("path", dir.path)
                putJsonArray("files") { state.projectFiles(p("name")).forEach { (f, n) -> addJsonObject { put("path", f); put("size", n) } } }
                putJsonArray("backups") { state.backups.list(p("name")).forEach { add(it.name) } }
                state.backups.list(p("name")).firstOrNull()?.let { last -> putJsonArray("changes") { state.backups.changes(last, dir).forEach { (f, w) -> addJsonObject { put("path", f); put("what", w) } } } }
                runCatching { ProjectGit.info(dir) }.getOrNull()?.let { (branch, lines) -> put("branch", branch); putJsonArray("git") { lines.forEach { add(it) } } }
            }) }
            "GET project/file" -> { val w = com.mobileaicoder.agent.Workspace(projectDir(p("name"))); val f = w.resolve(p("path")); require(f.isFile && f.length() < 500_000) { "This file is too big to open here" }
                val text = f.readText(); require('\u0000' !in text) { "This is not a text file" }; json(ex, buildJsonObject { put("text", text) }) }
            "POST project/save" -> { idle(p("name")); state.backups.make(p("name"), projectDir(p("name"))); com.mobileaicoder.agent.Workspace(projectDir(p("name"))).write(p("path"), p("text")); ok(ex) }
            "GET project/diff" -> { val last = state.backups.list(p("name")).firstOrNull() ?: throw IllegalStateException("No backup yet"); val d = state.backups.diff(last, projectDir(p("name")), p("path")); json(ex, buildJsonObject { put("diff", d) }) }
            "POST project/undo" -> { idle(p("name")); val n = state.backups.restore(p("name"), projectDir(p("name")), b.str("backup")?.takeIf { it.isNotBlank() }); ok(ex) { put("files", n) } }
            "POST project/backup" -> { checkNotNull(state.backups.make(p("name"), projectDir(p("name")))) { "The project is too big to back up" }; ok(ex) }
            "POST project/commit" -> { val r = ProjectGit.commit(projectDir(p("name")), b.str("message").orEmpty()); ok(ex) { put("message", r) } }
            else -> return false
        }
        return true
    }

    private fun api(ex: HttpExchange, path: String, q: Map<String, String>) {
        when (ex.requestMethod + " " + path) {
            "GET /api/state" -> json(ex, buildJsonObject {
                val c = state.cfg()
                put("activeId", c.activeId); put("autoEdit", c.autoEdit); put("onlyLocal", c.onlyLocal); put("automatic", state.automaticLabel()); put("home", state.homeDir.path); put("os", System.getProperty("os.name"))
                putJsonArray("accounts") { c.accounts.forEach { a -> addJsonObject { put("id", a.id); put("label", a.label); put("kind", a.kind.name); put("model", a.model); put("tier", a.tier.name); state.problemOf(a)?.let { put("problem", it) } } } }
                putJsonArray("chats") { state.listChats().forEach { s -> addJsonObject { put("name", s.name); put("title", s.title); put("running", s.running) } } }
                putJsonArray("projects") { state.listProjects().forEach { add(it) } }
                putJsonArray("providers") { ProviderKind.entries.filter { it != ProviderKind.LOCAL_PHONE }.forEach { k -> addJsonObject {
                    put("id", k.name); put("label", k.label); put("needsKey", k.needsKey); put("baseUrl", k.defaultBaseUrl); put("model", k.defaultModel); put("keyUrl", k.keyUrl); put("info", k.info) } } }
                state.updateInfo?.let { (v, n) -> putJsonObject("update") { put("version", v); put("notes", n); put("page", Updates.PAGE) } }; put("version", Version.current); put("loginBusy", loginBusy); putJsonArray("readyEngines") { state.readyEngines.orEmpty().forEach { id -> addJsonObject { put("id", id); put("label", Engines.byId(id)!!.label) } } }; put("loginStatus", loginStatus)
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
            "POST /api/settings" -> { val b = body(ex); b["autoEdit"]?.jsonPrimitive?.booleanOrNull?.let { state.setAutoEdit(it) }; b["onlyLocal"]?.jsonPrimitive?.booleanOrNull?.let { state.setOnlyLocal(it) }; json(ex, buildJsonObject { put("ok", true) }) }
            "POST /api/login/openrouter" -> {
                loginServer?.close()   // a new try replaces an old one that was left open
                val pkce = OpenRouterAuth.newPkce(); val cb = OpenRouterAuth.CallbackServer(); loginServer = cb
                loginBusy = true; loginStatus = "Log in in your browser. This screen changes by itself."
                Thread({
                    var result: String? = null
                    try {
                        val code = cb.awaitCode()
                        if (code == null) result = "Login was not finished. Try again."
                        else { val key = OpenRouterAuth.exchange(code, pkce); val k = ProviderKind.OPENROUTER
                            state.removeWhere { it.kind == k && it.label == "OpenRouter (logged in)" }
                            state.addWithoutCheck(Account("", "OpenRouter (logged in)", k, k.defaultBaseUrl, k.defaultModel, key, Tier.STRONG)); result = "Logged in ✓" }
                    } catch (e: Exception) { result = "Login failed: " + com.mobileaicoder.util.Net.explain(e.message) } finally { cb.close(); if (loginServer === cb) { loginStatus = result.orEmpty(); loginBusy = false } }
                }, "desktop-login").apply { isDaemon = true; start() }
                val link = OpenRouterAuth.loginUrl(cb.url, pkce); json(ex, buildJsonObject { put("url", link); put("opened", openLink(link)) })
            }
            "POST /api/open" -> { val u = java.net.URI(body(ex).str("url").orEmpty()); require(u.scheme == "https" || (u.scheme == "http" && u.host in setOf("localhost", "127.0.0.1"))) { "Not a web address" }; json(ex, buildJsonObject { put("opened", openLink(u.toString())) }) }
            "POST /api/update" -> { Updates.start(); json(ex, buildJsonObject { put("ok", true) }) }
            "POST /api/update/check" -> { val ok = Updates.check(state); json(ex, buildJsonObject { put("ok", ok); put("newer", state.updateInfo != null) }) }
            "POST /api/media/save" -> { val f = state.media.saveToDownloads(body(ex).str("name").orEmpty()); json(ex, buildJsonObject { put("path", f.path) }) }
            "GET /api/engine/login" -> json(ex, state.engineLogin?.let { l -> buildJsonObject { put("id", l.engineId); put("url", l.url); put("state", l.state); put("message", l.message) } } ?: buildJsonObject { put("state", "none") })
            "POST /api/engine/login/code" -> { state.engineLogin?.code(body(ex).str("code").orEmpty()); json(ex, buildJsonObject { put("ok", true) }) }
            "POST /api/engine/login/cancel" -> { state.engineLogin?.cancel(); json(ex, buildJsonObject { put("ok", true) }) }
            "POST /api/session/create" -> { val b = body(ex); val s = state.create(b.str("kind") ?: "chat", b.str("name")); json(ex, sessionJson(s)) }
            "GET /api/session" -> json(ex, sessionJson(state.session(q["kind"] ?: "chat", q["name"] ?: error("name missing"))))
            "POST /api/session/send" -> { val b = body(ex); val s = sessionOf(b); if (b.str("account") != null || b.str("model") != null) state.choose(s, b.str("account"), b.str("model")); val files = (b["files"] as? JsonArray)?.map { f -> f.jsonObject.let { (it.str("name") ?: "file") to (it.str("data") ?: "") } }.orEmpty()
                require(!s.running || files.isEmpty()) { "Wait until the AI is finished" }
                state.send(s, b.str("text").orEmpty(), Attachments.save(s.dir, files)); json(ex, buildJsonObject { put("ok", true) }) }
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
            "GET /api/local" -> json(ex, buildJsonObject { put("supported", state.local.supported); put("ramGb", Math.round(state.local.ram / 1e9)); putJsonArray("models") { state.local.rows().forEach { r -> addJsonObject {
                put("id", r.spec.id); put("label", r.spec.label); put("sizeMb", r.spec.sizeMb); put("category", r.spec.category); put("installed", r.installed); put("status", r.status); put("error", r.error); put("fits", r.fits); put("best", r.best); put("ramMb", state.local.settings().estimateRamMb(r.spec.sizeMb)); put("account", state.cfg().accounts.firstOrNull { it.kind == ProviderKind.LOCAL_PHONE && it.model == r.spec.id }?.id) } } } })
            "POST /api/local/install" -> { state.local.install(body(ex).str("id").orEmpty()); json(ex, buildJsonObject { put("ok", true) }) }
            "POST /api/local/cancel" -> { state.local.cancel(body(ex).str("id").orEmpty()); json(ex, buildJsonObject { put("ok", true) }) }
            "POST /api/local/delete" -> { val id = body(ex).str("id").orEmpty(); state.local.remove(id); state.removeWhere { it.kind == ProviderKind.LOCAL_PHONE && it.model == id }; json(ex, buildJsonObject { put("ok", true) }) }
            "GET /api/engines" -> json(ex, buildJsonArray { state.engines().forEach { i -> addJsonObject { put("id", i.engine.id); put("label", i.engine.label); put("installed", i.path != null); put("version", i.version); put("loggedIn", state.engineReady(i))
                put("site", i.engine.site); put("install", state.installLog[i.engine.id]); put("npm", "npm install -g ${i.engine.npmPackage}"); put("ownLogin", i.engine.loginArgs.isNotEmpty()) } } })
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
