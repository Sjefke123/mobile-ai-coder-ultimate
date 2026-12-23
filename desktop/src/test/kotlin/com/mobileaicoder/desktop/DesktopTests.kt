package com.mobileaicoder.desktop

import com.mobileaicoder.providers.*
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.HttpURLConnection
import java.net.URL

class DesktopTests {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var state: DState
    private lateinit var server: DServer
    private val opened = java.util.concurrent.CopyOnWriteArrayList<String>()
    private var cookie = ""
    private val script = ArrayDeque<AiReply>()

    private val fake = object : AiProvider {
        override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>): AiReply = script.removeFirstOrNull() ?: AiReply("hello from the fake AI", emptyList())
    }

    @Before fun start() {
        state = DState(tmp.newFolder("data"), tmp.newFolder("home"), providerFor = { fake })
        server = DServer(state, token = "tok123", openLink = { opened += it; true }, onQuit = {})
        cookie = "mac=tok123"
    }
    @After fun stop() { server.stop() }

    private fun call(method: String, path: String, body: JsonObject? = null, withCookie: Boolean = true, host: String? = null, type: String? = "application/json"): Pair<Int, JsonElement?> {
        val c = URL("http://127.0.0.1:${server.port}$path").openConnection() as HttpURLConnection
        c.requestMethod = method; c.instanceFollowRedirects = false
        if (withCookie) c.setRequestProperty("Cookie", cookie)
        host?.let { c.setRequestProperty("Host", it) }
        if (body != null) { c.doOutput = true; type?.let { c.setRequestProperty("Content-Type", it) }; c.outputStream.write(body.toString().toByteArray()) }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.readBytes()?.toString(Charsets.UTF_8).orEmpty()
        return code to runCatching { Json.parseToJsonElement(text) }.getOrNull()
    }
    private fun rawStatus(host: String): String = java.net.Socket("127.0.0.1", server.port).use { sk ->
        sk.getOutputStream().write("GET /api/state HTTP/1.1\r\nHost: $host\r\nCookie: $cookie\r\nConnection: close\r\n\r\n".toByteArray())
        sk.getInputStream().bufferedReader().readLine().orEmpty()
    }
    private fun obj(vararg p: Pair<String, String>) = buildJsonObject { p.forEach { put(it.first, it.second) } }
    private fun waitIdle(kind: String, name: String): JsonObject {
        repeat(100) { val j = call("GET", "/api/session?kind=$kind&name=$name").second!!.jsonObject; if (!j["running"]!!.jsonPrimitive.boolean) return j; Thread.sleep(50) }
        fail("session did not finish"); throw IllegalStateException()
    }

    @Test fun onlyTheAppWindowMayTalkToTheServer() {
        assertEquals(403, call("GET", "/api/state", withCookie = false).first)                                   // no token
        assertTrue(rawStatus("evil.example.com").contains("403"))                                              // DNS-rebinding style host (Java will not let HttpURLConnection fake it)
        assertTrue(rawStatus("127.0.0.1:${server.port}").contains("200"))
        assertEquals(302, call("GET", "/?t=tok123", withCookie = false).first)                                 // the start link sets the cookie
        assertEquals(403, call("GET", "/?t=wrong", withCookie = false).first)
        assertEquals(415, call("POST", "/api/settings", obj("autoEdit" to "true"), type = "text/plain").first) // form posts from other sites are refused
        assertEquals(200, call("GET", "/api/state").first)
    }

    @Test fun loginThenChatWorks() {
        assertEquals(200, call("POST", "/api/accounts", obj("kind" to "OPENAI", "key" to "sk-test-1234567890")).first)
        val st = call("GET", "/api/state").second!!.jsonObject
        assertEquals(1, st["accounts"]!!.jsonArray.size); assertFalse(st.toString().contains("sk-test"))      // keys never leave the server
        assertEquals(400, call("POST", "/api/accounts", obj("kind" to "OPENAI", "key" to "")).first)
        val name = call("POST", "/api/session/create", obj("kind" to "chat")).second!!.jsonObject["name"]!!.jsonPrimitive.content
        assertEquals(200, call("POST", "/api/session/send", obj("kind" to "chat", "name" to name, "text" to "hi")).first)
        val j = waitIdle("chat", name)
        assertEquals(listOf("user", "ai"), j["lines"]!!.jsonArray.map { it.jsonObject["k"]!!.jsonPrimitive.content })
        assertTrue(j["lines"]!!.jsonArray[1].jsonObject["t"]!!.jsonPrimitive.content.contains("hello from the fake AI"))
        assertTrue(java.io.File(tmp.root, "home/chats/$name/.mobileaicoder/session.json").isFile)           // the chat is saved
    }

    @Test fun codeProjectBuildsFilesAndOpensAsWebsite() {
        call("POST", "/api/accounts", obj("kind" to "OPENAI", "key" to "sk-test-1234567890"))
        script += AiReply("", listOf(com.mobileaicoder.providers.ToolCall("1", "write_file", buildJsonObject { put("path", "index.html"); put("content", "<h1>Hiking</h1>") })))
        script += AiReply("Made index.html.", emptyList())
        call("POST", "/api/session/create", obj("kind" to "code", "name" to "hobby"))
        assertEquals(200, call("POST", "/api/session/send", obj("kind" to "code", "name" to "hobby", "text" to "make a website")).first)
        val j = waitIdle("code", "hobby")
        val kinds = j["lines"]!!.jsonArray.map { it.jsonObject["k"]!!.jsonPrimitive.content }
        assertTrue(kinds.toString(), "summary" in kinds)
        assertEquals("<h1>Hiking</h1>", java.io.File(tmp.root, "home/projects/hobby/index.html").readText())
        val url = call("POST", "/api/website", obj("name" to "hobby", "entry" to "index.html")).second!!.jsonObject["url"]!!.jsonPrimitive.content
        assertEquals("<h1>Hiking</h1>", URL(url).readText())
    }

    @Test fun editsNeedApprovalWhenAutoEditIsOff() {
        call("POST", "/api/accounts", obj("kind" to "OPENAI", "key" to "sk-test-1234567890"))
        call("POST", "/api/settings", buildJsonObject { put("autoEdit", false) })
        script += AiReply("", listOf(com.mobileaicoder.providers.ToolCall("1", "write_file", buildJsonObject { put("path", "a.txt"); put("content", "x") })))
        script += AiReply("done", emptyList())
        call("POST", "/api/session/create", obj("kind" to "code", "name" to "p"))
        call("POST", "/api/session/send", obj("kind" to "code", "name" to "p", "text" to "write a file"))
        var id: String? = null
        repeat(100) { if (id == null) { id = call("GET", "/api/session?kind=code&name=p").second!!.jsonObject["approval"]?.takeIf { it !is JsonNull }?.jsonObject?.get("id")?.jsonPrimitive?.content; Thread.sleep(50) } }
        assertNotNull("an approval request should appear", id)
        assertFalse(java.io.File(tmp.root, "home/projects/p/a.txt").exists())                                 // nothing happened yet
        call("POST", "/api/session/approve", obj("kind" to "code", "name" to "p", "id" to id!!, "allow" to "true"))
        waitIdle("code", "p"); assertTrue(java.io.File(tmp.root, "home/projects/p/a.txt").isFile)
    }

    @Test fun staticPageIsServed() {
        val c = URL("http://127.0.0.1:${server.port}/").openConnection() as HttpURLConnection; c.setRequestProperty("Cookie", cookie)
        assertTrue(c.inputStream.readBytes().toString(Charsets.UTF_8).contains("Mobile AI Coder"))
        val js = URL("http://127.0.0.1:${server.port}/app.js").openConnection() as HttpURLConnection; js.setRequestProperty("Cookie", cookie); assertTrue(js.inputStream.readBytes().size > 1000)
    }

    @Test fun versionsAreComparedByNumber() {
        assertTrue(Version.isNewer("1.0.10", "1.0.9")); assertTrue(Version.isNewer("1.1", "1.0.9")); assertFalse(Version.isNewer("1.0.0", "1.0.0")); assertFalse(Version.isNewer("0.9", "1.0")); assertFalse(Version.isNewer("garbage", "1.0.0"))
    }
    @Test fun appClosesOnlyWhenNobodyUsesItAndNoAiRuns() {
        assertFalse(IdleRule.shouldQuit(now = 1_000_000, lastRequest = 999_000, aiRunning = false))
        assertTrue(IdleRule.shouldQuit(now = 1_000_000, lastRequest = 1_000_000 - IdleRule.IDLE_MS - 1, aiRunning = false))
        assertFalse(IdleRule.shouldQuit(now = 1_000_000, lastRequest = 0, aiRunning = true))   // a long AI job keeps the app alive
    }
    @Test fun updateNoticeShowsInState() {
        state.updateInfo = "9.9.9" to "Better"
        val u = call("GET", "/api/state").second!!.jsonObject["update"]!!.jsonObject
        assertEquals("9.9.9", u["version"]!!.jsonPrimitive.content)
    }

    // ---- real coding tools: tested with a stand-in "claude" program (nothing real is started) ----
    private fun fakeTool(name: String, body: String): java.io.File {
        val dir = tmp.newFolder("bin-$name-${System.nanoTime()}"); val f = java.io.File(dir, name); f.writeText("#!/bin/sh\n$body\n"); f.setExecutable(true); return dir
    }
    private val okClaude = """
if [ "${'$'}1" = "--version" ]; then echo "2.1.0 (Claude Code)"; exit 0; fi
if [ "${'$'}1" = "auth" ]; then echo '{"loggedIn": true}'; exit 0; fi
echo "${'$'}@" >> args.log; cat > prompt.log
echo '{"type":"assistant","message":{"content":[{"type":"text","text":"Building it."},{"type":"tool_use","name":"Write","input":{"file_path":"'"${'$'}PWD"'/index.html"}}]}}'
echo '<h1>Hi</h1>' > index.html
echo '{"type":"result","is_error":false,"result":"done"}'
"""
    private fun engineState(dir: java.io.File) = DState(tmp.newFolder("d2-${System.nanoTime()}"), tmp.newFolder("h2-${System.nanoTime()}"), engineDirs = listOf(dir))
    private fun waitDone(s: DSession) { repeat(200) { if (!s.running) return; Thread.sleep(50) }; fail("engine did not finish") }

    @Test fun claudeCodeEngineWorksWithoutAnyApiLoginAndKeepsTheChat() {
        org.junit.Assume.assumeFalse(Os.windows)
        val st = engineState(fakeTool("claude", okClaude)); val s = st.create("code", "site"); st.setEngine(s, "claude")
        st.send(s, "make a page"); waitDone(s)
        assertEquals(listOf("user", "ai", "tool", "summary"), s.lines.map { it.kind })
        assertEquals("<h1>Hi</h1>", java.io.File(s.dir, "index.html").readText().trim())
        assertTrue(s.lines.last().text.startsWith("index.html\nindex.html"))
        val args1 = java.io.File(s.dir, "args.log").readText()
        assertTrue(args1, args1.contains("acceptEdits") && args1.contains("stream-json") && !args1.contains("--continue"))
        st.send(s, "now change it"); waitDone(s)
        assertTrue(java.io.File(s.dir, "args.log").readLines().last().contains("--continue"))      // same conversation
        st.setEngine(s, "builtin"); assertEquals("builtin", st.session("code", "site").engine)
    }
    // ---- who answers: a chat on the AI of this computer may never move to an online one by itself ----
    private class Pc(val data: java.io.File, val home: java.io.File, val tools: java.io.File) {
        fun start() = DState(data, home, engineDirs = listOf(tools))
        fun claudeWasUsed(s: DSession) = java.io.File(s.dir, "args.log").exists()
    }
    private fun pcWithLocalAiAndClaude() = Pc(tmp.newFolder("cd-${System.nanoTime()}"), tmp.newFolder("ch-${System.nanoTime()}"), fakeTool("claude", okClaude))
    private fun localAi(st: DState, name: String = "Small AI") = st.addWithoutCheck(Account("x", name, ProviderKind.LOCAL_PHONE, "http://127.0.0.1:1/v1", "no-such-model"))

    @Test fun aChatOnTheLocalAiStaysThereAlsoAfterARestart() {
        org.junit.Assume.assumeFalse(Os.windows); val pc = pcWithLocalAiAndClaude()
        var st = pc.start(); val acc = localAi(st); val name = st.create("chat", null).also { st.choose(it, acc.id, "") }.name; st.close()
        st = pc.start(); val s = st.session("chat", name); assertEquals(acc.id, s.accountOverride); assertEquals("Small AI", st.usingLabel(s))
        st.send(s, "private text"); waitDone(s)
        assertEquals("builtin", s.engine); assertFalse(pc.claudeWasUsed(s))
        // the model is deleted: nothing is sent, the user is told, and only then Automatic takes over
        st.removeAccount(acc.id); val e = runCatching { st.send(s, "more private text") }.exceptionOrNull()
        assertTrue("$e", e is IllegalArgumentException && e.message!!.contains("Nothing was sent")); assertFalse(pc.claudeWasUsed(s)); assertFalse(s.running)
        st.send(s, "now it is fine"); waitDone(s); assertTrue(pc.claudeWasUsed(s)); st.close()
    }
    @Test fun automaticPrefersTheLoginAndSaysSoUnlessOnlyLocalIsOn() {
        org.junit.Assume.assumeFalse(Os.windows); val pc = pcWithLocalAiAndClaude(); val st = pc.start(); localAi(st); st.engines()
        assertEquals("Claude Code", st.automaticLabel())
        val s = st.create("code", "one"); st.send(s, "go"); waitDone(s); assertTrue(pc.claudeWasUsed(s)); assertTrue(s.automatic); assertEquals("Claude Code", st.usingLabel(s))
        st.setOnlyLocal(true); assertEquals("Small AI", st.automaticLabel()); val runs = java.io.File(s.dir, "args.log").readLines().size
        st.send(s, "again"); waitDone(s); assertEquals(runs, java.io.File(s.dir, "args.log").readLines().size); assertEquals("builtin", s.engine)      // also a chat that Automatic had given to Claude
        val picked = st.create("code", "two"); st.setEngine(picked, "claude"); st.send(picked, "go"); waitDone(picked); assertTrue(pc.claudeWasUsed(picked))   // picking it yourself still works
        st.close()
    }
    @Test fun thePickedBuiltInEngineIsKept() {
        org.junit.Assume.assumeFalse(Os.windows); val pc = pcWithLocalAiAndClaude(); val st = pc.start(); localAi(st)
        val s = st.create("code", "b"); st.setEngine(s, "builtin"); st.send(s, "go"); waitDone(s); assertFalse(pc.claudeWasUsed(s)); assertEquals("builtin", s.engine); assertEquals("Small AI", st.usingLabel(s))
        st.setEngine(s, "auto"); st.send(s, "go"); waitDone(s); assertTrue(pc.claudeWasUsed(s)); st.close()
    }

    @Test fun whatTheUserTypesCanNeverBecomeACommand() {
        org.junit.Assume.assumeFalse(Os.windows)
        val st = engineState(fakeTool("claude", okClaude)); val s = st.create("code", "inj"); st.setEngine(s, "claude")
        val evil = "hi \$(touch pwned) ; touch pwned2 `touch pwned3` \"quoted\" & echo x"
        st.send(s, evil); waitDone(s)
        assertEquals(evil, java.io.File(s.dir, "prompt.log").readText().trim())                     // arrives as plain text on stdin
        assertFalse(java.io.File(s.dir, "args.log").readText().contains("pwned"))                  // never on the command line
        assertTrue(listOf("pwned", "pwned2", "pwned3").none { java.io.File(s.dir, it).exists() })
    }
    @Test fun readOnlyWhenAutoEditIsOff() {
        org.junit.Assume.assumeFalse(Os.windows)
        val st = engineState(fakeTool("claude", okClaude)); st.setAutoEdit(false); val s = st.create("code", "ro"); st.setEngine(s, "claude")
        st.send(s, "look"); waitDone(s)
        val a = java.io.File(s.dir, "args.log").readText(); assertTrue(a, a.contains("plan") && !a.contains("acceptEdits"))
    }
    @Test fun notLoggedInGivesAClearNextStep() {
        org.junit.Assume.assumeFalse(Os.windows)
        val st = engineState(fakeTool("claude", "cat >/dev/null; echo '{\"type\":\"result\",\"is_error\":true,\"result\":\"Not logged in · Please run /login\"}'; exit 1"))
        val s = st.create("code", "nl"); st.setEngine(s, "claude"); st.send(s, "hi"); waitDone(s)
        val err = s.lines.first { it.kind == "error" }.text; assertTrue(err, err.contains("Login tab"))
    }
    @Test fun missingEngineSaysHowToInstallAndEnginesAreListed() {
        org.junit.Assume.assumeFalse(Os.windows)
        val st = engineState(fakeTool("claude", okClaude)); val s = st.create("code", "g"); st.setEngine(s, "gemini")
        val e = runCatching { st.send(s, "hi") }.exceptionOrNull(); assertTrue(e is IllegalArgumentException && e.message!!.contains("Install"))
        assertFalse(s.running)
        val list = st.engines().associateBy { it.engine.id }
        assertNotNull(list["claude"]!!.path); assertEquals(true, list["claude"]!!.loggedIn); assertTrue(list["claude"]!!.version!!.contains("2.1.0")); assertNull(list["gemini"]!!.path)
    }
    @Test fun claudeOutputIsParsedIntoSteps() {
        val root = java.io.File("/proj")
        val p = Engines.parseClaude("""{"type":"assistant","message":{"content":[{"type":"tool_use","name":"Edit","input":{"file_path":"/proj/src/a.kt"}},{"type":"text","text":"Fixed."}]}}""", root)
        assertEquals(listOf("tool", "ai"), p.lines.map { it.kind }); assertEquals(listOf("src/a.kt"), p.changed)
        assertTrue(Engines.parseClaude("not json", root).lines.isEmpty())
        assertTrue(Engines.parseClaude("""{"type":"assistant","message":{"content":[{"type":"tool_use","name":"Write","input":{"file_path":"/etc/passwd"}}]}}""", root).changed.isEmpty())  // never counts files outside the project
    }

    private fun waitMedia(j: MediaJob) { repeat(200) { if (!j.running) return; Thread.sleep(25) }; fail("media job did not finish: ${j.status}") }
    @Test fun filmIsMadeDownloadedAndTheKeyStaysWithItsOwnServer() {
        val google = okhttp3.mockwebserver.MockWebServer(); val storage = okhttp3.mockwebserver.MockWebServer(); google.start(); storage.start()
        fun r(s: String) = okhttp3.mockwebserver.MockResponse().setBody(s)
        google.enqueue(r("""{"name":"models/veo/operations/1"}""")); google.enqueue(r("""{"name":"models/veo/operations/1"}"""))
        google.enqueue(r("""{"done":true,"response":{"generateVideoResponse":{"generatedSamples":[{"video":{"uri":"${google.url("/v1beta/files/x:download")}"}}]}}}"""))
        google.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(302).setHeader("Location", storage.url("/film.mp4").toString())); storage.enqueue(r("FILMBYTES"))
        val st = DState(tmp.newFolder("md"), tmp.newFolder("mh"), mediaPollMs = 10)
        val j = st.media.start("video", Account("1", "G", ProviderKind.GEMINI, google.url("/v1beta/openai").toString(), "x", "secret-key"), "", "A cat on the moon"); waitMedia(j)
        assertNull(j.error, j.error); assertEquals("FILMBYTES", st.media.file(j.file!!).readText()); assertTrue(j.file!!.endsWith(".mp4"))
        val first = google.takeRequest(); assertEquals("/v1beta/models/veo-3.1-generate-preview:predictLongRunning", first.path); assertEquals("secret-key", first.getHeader("x-goog-api-key"))
        assertNull(storage.takeRequest().getHeader("x-goog-api-key"))
        assertTrue(runCatching { st.media.file("../config.json") }.isFailure)
        google.shutdown(); storage.shutdown()
    }
    @Test fun photoIsSavedAndErrorsAreShown() {
        val m = okhttp3.mockwebserver.MockWebServer(); m.start()
        m.enqueue(okhttp3.mockwebserver.MockResponse().setBody("""{"data":[{"b64_json":"iVBORw0KGgo="}]}""")); m.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(402).setBody("{}"))
        val a = Account("1", "O", ProviderKind.OPENAI, m.url("/v1").toString(), "x", "k")
        val st = DState(tmp.newFolder("pd"), tmp.newFolder("ph"))
        val ok = st.media.start("image", a, "", "a dog"); waitMedia(ok); assertTrue(ok.file!!.endsWith("a-dog.png"))
        val bad = st.media.start("image", a, "", "a dog"); waitMedia(bad); assertNotNull(bad.error)
        assertTrue(runCatching { st.media.start("video", a, "", "x") }.exceptionOrNull()!!.message!!.contains("Gemini")); m.shutdown()
    }

    @Test fun geminiMayEditRemembersTheChatAndShowsWhatItMade() {
        org.junit.Assume.assumeFalse(Os.windows)
        val st = engineState(fakeTool("gemini", "echo \"${'$'}@\" >> .mobileaicoder/g.log; cat >/dev/null; echo '<h1>G</h1>' >> index.html; echo Made it"))
        val s = st.create("code", "gem"); s.lines += Line("user", "asked the built-in AI before"); st.setEngine(s, "gemini")
        st.send(s, "make"); waitDone(s); st.send(s, "more"); waitDone(s)
        val a = java.io.File(s.dir, ".mobileaicoder/g.log").readLines()
        assertTrue(a[0], a[0].contains("auto_edit") && !a[0].contains("--resume")); assertTrue(a[1], a[1].contains("--resume latest"))
        assertEquals("index.html\nindex.html", s.lines.last { it.kind == "summary" }.text)
    }

    @Test fun theRightNodeIsChosenForEveryComputer() {
        val h = "a".repeat(64); val sums = listOf("linux-x64.tar.gz", "linux-x64.tar.xz", "win-x64.zip", "darwin-arm64.tar.gz").joinToString("\n") { "$h  node-v22.1.0-$it" }
        assertEquals("node-v22.1.0-linux-x64.tar.gz", ToolSetup.pick(sums, ToolSetup.platform("linux", "amd64"))!!.second)
        assertEquals("node-v22.1.0-win-x64.zip", ToolSetup.pick(sums, ToolSetup.platform("windows 11", "amd64"))!!.second)
        assertEquals("node-v22.1.0-darwin-arm64.tar.gz", ToolSetup.pick(sums, ToolSetup.platform("mac os x", "aarch64"))!!.second)
        assertEquals(22, ToolSetup.major("v22.3.1\n")); assertEquals(0, ToolSetup.major(null))
    }
    @Test fun aDamagedNodeDownloadIsRefused() {
        val m = okhttp3.mockwebserver.MockWebServer(); m.start()
        m.enqueue(okhttp3.mockwebserver.MockResponse().setBody("${"0".repeat(64)}  node-v22.1.0-${ToolSetup.platform()}")); m.enqueue(okhttp3.mockwebserver.MockResponse().setBody("not node"))
        val b = tmp.newFolder("nb"); val s = ToolSetup(b, m.url("/x").toString())
        val e = runCatching { s.npm(emptyList()) {} }.exceptionOrNull(); assertTrue(e.toString(), e!!.message!!.contains("damaged")); assertFalse(s.nodeDir.exists()); m.shutdown()
    }

    /** Real downloads from nodejs.org and npm; only runs with REAL_NODE=1. */
    @Test fun realNodeAndToolsInstallOnAnEmptyComputer() {
        org.junit.Assume.assumeTrue(System.getenv("REAL_NODE") != null)
        val s = ToolSetup(tmp.newFolder("empty")); val seen = mutableListOf<String>()
        Engines.all.forEach { e -> s.install(e, emptyList()) { seen += it }; assertNotNull(Engines.find(e.command, s.binDirs())) }
        assertTrue(java.io.File(s.nodeDir, "bin/node").isFile); assertTrue(seen.toString(), seen.any { it.contains("100%") })
    }

    private fun loginOf(body: String): Pair<DState, java.io.File> { val d = fakeTool("claude", body); return engineState(d) to d }
    private fun until(what: String, test: () -> Boolean) { repeat(200) { if (test()) return; Thread.sleep(25) }; fail(what) }
    private val loginClaude = """
F="${'$'}(dirname "${'$'}0")/loggedin"
if [ "${'$'}2" = "status" ]; then if [ -f "${'$'}F" ]; then echo '{ "loggedIn": true }'; else echo '{ "loggedIn": false }'; exit 1; fi; exit 0; fi
if [ "${'$'}2" = "login" ]; then echo "Opening browser"; echo "https://claude.ai/oauth/authorize?x=1"; printf "Paste code here if prompted > "; read C; [ "${'$'}C" = "good" ] && touch "${'$'}F" && exit 0; echo "Invalid code"; exit 1; fi
echo 2.1.0
"""
    @Test fun claudeLoginHappensInTheAppAndShowsTheResult() {
        org.junit.Assume.assumeFalse(Os.windows)
        val (st, _) = loginOf(loginClaude); assertFalse(st.engineReady(st.engines().first()))
        st.loginEngine("claude"); until("no link") { st.engineLogin!!.url != null }
        assertEquals("https://claude.ai/oauth/authorize?x=1", st.engineLogin!!.url); assertEquals("waiting", st.engineLogin!!.state)
        st.engineLogin!!.code("wrong"); until("no failure") { st.engineLogin!!.state == "failed" }; assertTrue(st.engineLogin!!.message, st.engineLogin!!.message.contains("Invalid code"))
        st.loginEngine("claude"); st.engineLogin!!.code("good"); until("not logged in") { st.engineLogin!!.state == "ok" }
        assertTrue(st.engineReady(st.engines().first()))
        st.loginEngine("claude"); val first = st.engineLogin!!; st.loginEngine("claude"); assertEquals("cancelled", first.state); st.close()   // trying again is always possible
    }
    @Test fun geminiUsesTheGoogleKeyOfTheUser() {
        org.junit.Assume.assumeFalse(Os.windows)
        val st = engineState(fakeTool("gemini", "cat >/dev/null; echo key=${'$'}GEMINI_API_KEY")); val s = st.create("code", "gk"); st.setEngine(s, "gemini")
        st.addWithoutCheck(Account("", "G", ProviderKind.GEMINI, "https://x", "m", "google-1"))
        assertTrue(st.engineReady(st.engines().last())); st.send(s, "hi"); waitDone(s); assertEquals("key=google-1", s.lines.first { it.kind == "ai" }.text)
    }
    @Test fun browserLoginCanBeRetriedAndOnlyWebLinksOpen() {
        assertEquals(200, call("POST", "/api/login/openrouter", obj()).first); assertEquals(200, call("POST", "/api/login/openrouter", obj()).first)   // no "already waiting"
        assertEquals(2, opened.size); Thread.sleep(200); assertTrue(call("GET", "/api/state").second!!.jsonObject["loginBusy"]!!.jsonPrimitive.boolean)
        assertEquals(400, call("POST", "/api/open", obj("url" to "file:///etc/passwd")).first); assertEquals(400, call("POST", "/api/open", obj("url" to "http://evil.example")).first)
        assertEquals(200, call("POST", "/api/open", obj("url" to "https://nodejs.org")).first); assertEquals("https://nodejs.org", opened.last())
    }
    @Test fun downloadsNeverReplaceAFile() {
        state.media.dir.mkdirs(); java.io.File(state.media.dir, "a.png").writeText("new"); val dl = tmp.newFolder("Downloads"); java.io.File(dl, "a.png").writeText("mine")
        assertEquals("a (2).png", state.media.saveToDownloads("a.png", dl).name); assertEquals("mine", java.io.File(dl, "a.png").readText())
    }
    @Test fun updateRunsTheOfficialInstallerAndDamagedWindowPartsAreRefused() {
        assertTrue(Updates.command(false).last().contains("mobile-ai-coder-ultimate/main/install.sh")); assertTrue(Updates.command(true).last().contains("install.ps1"))
        val m = okhttp3.mockwebserver.MockWebServer(); m.start(); m.enqueue(okhttp3.mockwebserver.MockResponse().setBody("bad"))
        val c = WindowParts.classifier() ?: return
        val w = WindowParts(tmp.newFolder("w"), m.url("/m").toString(), "${"0".repeat(64)}  javafx-base-21.0.5-$c.jar")
        assertTrue(runCatching { w.fetch() }.exceptionOrNull()!!.message!!.contains("damaged")); assertFalse(w.ready()); m.shutdown()
    }

    @Test fun aClaudeLoginIsEnoughForChatsAndCode() {
        org.junit.Assume.assumeFalse(Os.windows)
        val st = engineState(fakeTool("claude", okClaude))
        val c = st.create("chat", null); st.send(c, "hello"); waitDone(c)                              // no account, nothing chosen
        assertEquals("claude", c.engine); assertEquals("Building it.", c.lines.first { it.kind == "ai" }.text); assertTrue(c.lines.none { it.kind == "error" || it.kind == "summary" })
        val a = java.io.File(c.dir, "args.log").readText(); assertTrue(a, a.contains("--tools Read,WebSearch") && !a.contains("acceptEdits"))   // a chat may not change files
        val p = st.create("code", "p1"); st.send(p, "make"); waitDone(p); assertEquals("claude", p.engine); assertTrue(p.lines.any { it.kind == "summary" })
    }
    @Test fun anotherLoginStaysTheDefaultWhenThereIsOne() {
        call("POST", "/api/accounts", obj("kind" to "OPENAI", "key" to "sk-test-1234567890"))
        val c = state.create("chat", null); state.send(c, "hi"); waitDone(c); assertEquals("builtin", c.engine); assertTrue(c.lines.last().text.contains("fake AI"))
    }

    private fun gguf(n: Int = 5000) = okio.Buffer().write("GGUF".toByteArray()).write(ByteArray(n))
    @Test fun aLocalModelIsDownloadedStartedAndAnswersAndDamagedProgramsAreRefused() {
        org.junit.Assume.assumeTrue(!Os.windows && !Os.mac && System.getProperty("os.arch") == "amd64")
        // a stand-in for the official program: it reports healthy and answers with the key check of the real one
        val pack = tmp.newFolder("pack"); val inner = java.io.File(pack, "llama-x").also { it.mkdirs() }
        java.io.File(inner, "llama-server").also { it.writeText("""#!/usr/bin/env python3
import sys, os, json, http.server
if "none" not in sys.argv: sys.exit(3)
class H(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def out(self, c, o): b = json.dumps(o).encode(); self.send_response(c); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def do_GET(self): self.out(200, {})
    def do_POST(self):
        self.rfile.read(int(self.headers["Content-Length"])); ok = self.headers.get("Authorization") == "Bearer " + os.environ["LLAMA_API_KEY"]
        self.out(200 if ok else 401, {"choices": [{"message": {"role": "assistant", "content": "local hello"}}]})
http.server.HTTPServer(("127.0.0.1", int(sys.argv[sys.argv.index("--port") + 1])), H).serve_forever()
"""); it.setExecutable(true) }
        val tgz = java.io.File(tmp.root, "p.tgz"); ProcessBuilder("tar", "-czf", tgz.path, "-C", pack.path, "llama-x").start().waitFor()
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(tgz.readBytes()).joinToString("") { "%02x".format(it) }
        val m = okhttp3.mockwebserver.MockWebServer(); m.dispatcher = object : okhttp3.mockwebserver.Dispatcher() { override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
            val r = okhttp3.mockwebserver.MockResponse(); val p = request.path!!
            return when { p.startsWith("/gh/") -> r.setBody(okio.Buffer().write(tgz.readBytes())); p.startsWith("/hf/api/") -> r.setBody("{}"); else -> r.setBody(gguf()) } } }; m.start()
        fun make(sum: String): DState { lateinit var st: DState; val l = LocalAi(tmp.newFolder(), m.url("/hf").toString(), m.url("/gh").toString(), "$sum  b1/llama-b1-bin-ubuntu-vulkan-x64.tar.gz") { st.localInstalled(it) }
            st = DState(tmp.newFolder(), tmp.newFolder(), engineDirs = emptyList(), localAi = l); return st }
        val bad = make("0".repeat(64)); bad.local.install("q05"); until("no error") { bad.local.rows().any { it.error?.contains("damaged") == true } }; assertTrue(bad.cfg().accounts.isEmpty())
        val st = make(sha); st.local.install("q05"); until("not installed: " + st.local.rows().mapNotNull { it.error }) { st.cfg().accounts.size == 1 }
        val s = st.create("chat", null); st.send(s, "hi"); waitDone(s)
        assertEquals(s.lines.toString(), "local hello", s.lines.last().text)      // the graphics card try failed (exit 3), the processor took over
        st.local.remove("q05"); assertFalse(st.local.installed(st.local.spec("q05"))); st.close(); m.shutdown()
    }

    @Test fun theSuggestedModelStaysQuickOnANormalComputer() {
        assertEquals("c15", state.local.recommended("Chat", 8_300_000_000).id); assertEquals("c3", state.local.recommended("Chat", 16_600_000_000).id); assertEquals("c7", state.local.recommended("Chat", 33_000_000_000).id)
    }
}
