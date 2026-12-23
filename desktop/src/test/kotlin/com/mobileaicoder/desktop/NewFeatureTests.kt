package com.mobileaicoder.desktop

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NewFeatureTests {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun aProjectCanBePutBackAndThatCanBeUndoneToo() {
        val dir = tmp.newFolder("p"); val b = Backups(tmp.newFolder("b"))
        File(dir, "a.txt").writeText("one\ntwo\n"); File(dir, "gone.txt").writeText("x")
        val first = b.make("p", dir)!!
        File(dir, "a.txt").writeText("one\nthree\n"); File(dir, "new.txt").writeText("n"); File(dir, "gone.txt").delete()
        assertEquals(listOf("a.txt" to "changed", "gone.txt" to "deleted", "new.txt" to "new"), b.changes(first, dir))
        assertTrue(b.diff(first, dir, "a.txt").let { "- two" in it && "+ three" in it })
        Thread.sleep(5)
        assertEquals(3, b.restore("p", dir, first.name))
        assertEquals("one\ntwo\n", File(dir, "a.txt").readText()); assertFalse(File(dir, "new.txt").exists()); assertEquals("x", File(dir, "gone.txt").readText())
        Thread.sleep(5); b.restore("p", dir)                        // the newest backup is the state from before the restore
        assertEquals("one\nthree\n", File(dir, "a.txt").readText()); assertTrue(File(dir, "new.txt").exists())
        assertThrows(IllegalArgumentException::class.java) { b.diff(first, dir, "../../etc/passwd") }
    }

    @Test fun aTooBigProjectIsNotHalfCopied() {
        val dir = tmp.newFolder("big"); repeat(5) { File(dir, "$it.txt").writeText("x") }
        val b = Backups(tmp.newFolder("bb"), maxFiles = 3)
        assertNull(b.make("big", dir)); assertTrue(b.list("big").isEmpty())
    }

    @Test fun keysNeverReachTheLog() {
        val out = AppLog.clean("key sk-abcdefgh12345678 AIzaSyA1234567890123456789012 Authorization: Bearer abc.def http://x/?t=0123456789abcdef0123")
        listOf("abcdefgh12345678", "AIzaSy", "abc.def", "0123456789abcdef").forEach { assertFalse(out, out.contains(it)) }
    }

    @Test fun aDamagedSettingsFileIsRecoveredFromTheCopy() {
        val data = tmp.newFolder(); val home = tmp.newFolder()
        DState(data, home, engineDirs = emptyList()).apply { setAutoEdit(false); close() }
        File(data, "config.json").writeText("{ broken")
        val st = DState(data, home, engineDirs = emptyList())
        assertFalse(st.cfg().autoEdit); assertTrue(Diagnostics.run(st).any { it.title == "Settings file" && !it.ok && it.fix == "config" })
        Diagnostics.fix(st, "config"); assertTrue(Diagnostics.run(st).any { it.title == "Settings file" && it.ok }); st.close()
    }

    @Test fun ownModelsAreImportedCheckedAndListed() {
        val l = LocalAi(tmp.newFolder())
        val good = tmp.newFile("Mine-7B-Q5_K_M.gguf").apply { writeText("GGUF0000") }
        val bad = tmp.newFile("bad.gguf").apply { writeText("nope") }
        assertThrows(IllegalArgumentException::class.java) { l.import(bad.path) }
        val id = l.import(good.path); assertEquals("file:Mine-7B-Q5_K_M.gguf", id)
        assertTrue(l.rows().first { it.spec.id == id }.installed); assertEquals("Q5_K_M", l.quantisation(l.spec(id)))
        l.saveSettings(4096, 1, false); assertEquals(4096, l.settings().ctx); assertFalse(l.settings().gpu)
        l.remove(id); assertTrue(l.rows().none { it.spec.id == id })
    }

    @Test fun theNewPagesGetTheirDataFromTheServer() {
        val st = DState(tmp.newFolder(), tmp.newFolder(), engineDirs = emptyList()); val srv = DServer(st, onQuit = {})
        fun call(method: String, path: String, body: String? = null): Pair<Int, String> {
            val c = java.net.URL("http://127.0.0.1:${srv.port}$path").openConnection() as java.net.HttpURLConnection
            c.requestMethod = method; c.setRequestProperty("Cookie", "mac=${srv.token}")
            if (body != null) { c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toByteArray()) } }
            val code = c.responseCode; return code to (if (code < 400) c.inputStream else c.errorStream).bufferedReader().readText()
        }
        call("POST", "/api/session/create", """{"kind":"code","name":"w"}""")
        assertEquals(200, call("POST", "/api/x/project/save", """{"name":"w","path":"index.html","text":"<h1>hi</h1>"}""").first)
        assertTrue(call("GET", "/api/x/project?name=w").second.contains("index.html"))
        assertTrue(call("GET", "/api/x/project/file?name=w&path=index.html").second.contains("<h1>hi</h1>"))
        assertEquals(400, call("GET", "/api/x/project/file?name=w&path=../../config.json").first)
        assertEquals(200, call("POST", "/api/x/term/send", """{"name":"w","line":"echo terminal-works"}""").first)
        until("terminal output") { "terminal-works" in call("GET", "/api/x/term?name=w&from=0").second }
        assertEquals(200, call("POST", "/api/x/team", """{"kind":"code","name":"w","size":"3"}""").first)
        assertEquals(200, call("POST", "/api/x/project/commit", """{"name":"w","message":"first"}""").first)
        assertTrue(call("GET", "/api/x/project?name=w").second.contains("first"))
        for (p in listOf("/api/x/diagnostics", "/api/x/update", "/api/x/local", "/api/x/hardware")) assertEquals(p, 200, call("GET", p).first)
        assertEquals(400, call("POST", "/api/x/update", """{"mode":"x; rm"}""").first)
        srv.stop()
    }

    @Test fun theUpdaterOnlyKnowsItsOwnActions() {
        assertTrue(Updates.command(false, "rollback").last().contains("MAC_MODE=rollback bash"))
        assertTrue(Updates.command(true, "repair").last().startsWith("\$env:MAC_MODE='repair'; irm "))
        assertThrows(IllegalArgumentException::class.java) { Updates.command(false, "anything") }
    }

    @Test fun theSelfTestOfAGoodCopyPasses() { assertTrue(selfTest()) }

    private fun sse(vararg words: String) = okhttp3.mockwebserver.MockResponse().setHeader("Content-Type", "text/event-stream")
        .setBody(words.joinToString("") { "data: {\"choices\":[{\"delta\":{\"content\":\"$it\"}}]}\n\n" } + "data: [DONE]\n\n")

    @Test fun aChatAnswerArrivesInPiecesAndErrorsStillExplainThemselves() {
        val m = okhttp3.mockwebserver.MockWebServer(); m.start()
        val a = com.mobileaicoder.providers.Account("1", "t", com.mobileaicoder.providers.ProviderKind.OPENAI, m.url("/v1").toString(), "x", "k")
        val normal = com.mobileaicoder.providers.OpenAiCompatProvider(a.baseUrl, "k", "x"); val seen = mutableListOf<String>()
        m.enqueue(sse("Hel", "lo"))
        val r = kotlinx.coroutines.runBlocking { StreamingChat(a, normal) { seen += it }.chat("", listOf(com.mobileaicoder.providers.Msg.User("hi")), emptyList()) }
        assertEquals("Hello", r.text); assertEquals(listOf("Hel", "Hello", ""), seen)
        assertTrue(m.takeRequest().body.readUtf8().contains("\"stream\":true"))
        repeat(2) { m.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(402)) }
        val e = assertThrows(com.mobileaicoder.providers.ProviderException::class.java) { kotlinx.coroutines.runBlocking { StreamingChat(a, normal) {}.chat("", listOf(com.mobileaicoder.providers.Msg.User("hi")), emptyList()) } }
        assertEquals(402, e.httpStatus); m.shutdown()
    }

    @Test fun claudeWordsAreRecognisedWhileItWrites() {
        assertEquals("Hi", Engines.partialText("""{"type":"stream_event","event":{"type":"content_block_delta","delta":{"type":"text_delta","text":"Hi"}}}"""))
        assertNull(Engines.partialText("""{"type":"assistant","message":{"content":[{"type":"text","text":"text_delta"}]}}"""))
    }

    @Test fun onlyOldHalfDownloadsAreRemoved() {
        val l = LocalAi(tmp.newFolder()); l.modelsDir.mkdirs()
        val part = File(l.modelsDir, "m.gguf.part").apply { writeText("x") }
        l.cleanOld(); assertTrue(part.exists()); l.cleanOld(System.currentTimeMillis() + 20L * 24 * 3600_000); assertFalse(part.exists())
    }

    private fun until(what: String, seconds: Int = 30, ok: () -> Boolean) { val end = System.currentTimeMillis() + seconds * 1000; while (!ok()) { check(System.currentTimeMillis() < end) { what }; Thread.sleep(100) } }

    @Test fun keysAreEncryptedOnDiskAndOldPlainOnesAreConverted() {
        val data = tmp.newFolder(); val home = tmp.newFolder()
        java.io.File(data, "config.json").writeText("""{"accounts":[{"id":"1","label":"o","kind":"OPENAI","baseUrl":"http://x","model":"m","apiKey":"sk-old-plain-key-123456"}]}""")
        val st = DState(data, home, engineDirs = emptyList()); assertEquals("sk-old-plain-key-123456", st.cfg().accounts[0].apiKey)
        for (f in listOf("config.json", "config.json.bak")) assertFalse(f, java.io.File(data, f).readText().contains("sk-old-plain"))
        assertTrue(java.io.File(data, "config.json").readText().contains(Secrets.PREFIX)); st.close()
        val again = DState(data, home, engineDirs = emptyList()); assertEquals("sk-old-plain-key-123456", again.cfg().accounts[0].apiKey); again.close()
    }

    @Test fun aKeyThatCannotBeUnlockedIsKeptAsItIs() {
        val a = Secrets(tmp.newFolder(), useSystem = false); val sealed = a.seal("secret-value"); assertEquals("secret-value", a.open(sealed))
        val other = Secrets(tmp.newFolder(), useSystem = false); other.seal("x"); assertEquals(sealed, other.open(sealed)); assertEquals(sealed, other.seal(sealed))
    }

    /** The real key store of the system this test runs on: DPAPI on Windows, the Keychain on a Mac. */
    @Test fun theSystemKeyStoreGivesTheSameKeyBack() {
        val dir = tmp.newFolder(); val sealed = Secrets(dir).seal("abc-123")
        assertEquals("abc-123", Secrets(dir).open(sealed))
        println("keys are kept in: " + Secrets(dir).storeName)
        if (Os.windows) assertEquals("dpapi", Secrets(dir).store)
        if (System.getenv("MAC_EXPECT_KEYCHAIN") == "1") assertEquals("keychain", Secrets(dir).store)   // set on a Mac with an open keychain
    }

    @Test fun filesAreRecognisedWhenTheProjectIsReachedThroughAShortcut() {
        val real = tmp.newFolder(); java.io.File(real, "p").mkdirs(); val link = java.io.File(tmp.root, "link-${System.nanoTime()}")
        org.junit.Assume.assumeTrue(runCatching { java.nio.file.Files.createSymbolicLink(link.toPath(), real.toPath()) }.isSuccess)   // Windows needs extra rights for this
        val root = java.io.File(link, "p")
        assertEquals("src/a.kt", Engines.inProject(java.io.File(real.toPath().toRealPath().toFile(), "p/src/a.kt").path, root))
        assertEquals("src/a.kt", Engines.inProject(java.io.File(root, "src/a.kt").path, root)); assertEquals("a.kt", Engines.inProject("a.kt", root))
        assertNull(Engines.inProject("../x.kt", root)); assertNull(Engines.inProject(java.io.File(real, "other.kt").path, root)); assertNull(Engines.inProject("sub/../../x.kt", root))
    }

    @Test fun aLinkedFolderCannotLeadOutOfTheProject() {
        val root = tmp.newFolder(); val outside = tmp.newFolder(); java.io.File(outside, "secret.txt").writeText("s")
        fun link(name: String, to: java.io.File) = runCatching { java.nio.file.Files.createSymbolicLink(java.io.File(root, name).toPath(), to.toPath()) }.isSuccess
        org.junit.Assume.assumeTrue(link("out", outside)); link("nowhere", java.io.File(outside, "new.txt")); java.io.File(root, "src").mkdirs(); link("in", java.io.File(root, "src"))
        val ws = com.mobileaicoder.agent.Workspace(root)
        for (p in listOf("out/secret.txt", "out/new.txt", "nowhere", "../x.txt")) assertTrue(p, runCatching { ws.write(p, "x") }.isFailure)
        assertTrue(runCatching { ws.read("out/secret.txt") }.isFailure); assertEquals("s", java.io.File(outside, "secret.txt").readText()); assertEquals(1, outside.list()!!.size)
        ws.write("in/deep/a.txt", "ok"); assertEquals("ok", java.io.File(root, "src/deep/a.txt").readText())
        // the Windows way of looking gives the same answers here
        assertEquals(outside.canonicalFile.resolve("secret.txt"), com.mobileaicoder.agent.realPlace(java.io.File(root, "out/secret.txt"), windows = true))
        assertEquals(root.canonicalFile.resolve("a/b/c.txt"), com.mobileaicoder.agent.realPlace(java.io.File(root, "a/b/c.txt"), windows = true))
    }

    @Test fun aNewBrowserDoesNotAskItsOwnQuestionsFirst() { assertTrue(Launcher.browserArgs("http://x").toList().containsAll(listOf("--app=http://x", "--no-first-run", "--no-default-browser-check"))) }

    @Test fun theWindowHasItsOwnIcon() {
        assertTrue(DServer::class.java.getResourceAsStream("/web/index.html")!!.readBytes().toString(Charsets.UTF_8).contains("/icon.png")); assertNotNull(DServer::class.java.getResourceAsStream("/icon.png"))
    }

    @Test fun theTerminalRemembersWhereItIsBetweenCommands() {
        val dir = tmp.newFolder(); java.io.File(dir, "sub").mkdirs(); val t = Terminal(dir)
        var all = ""; var at = 0L; fun pull(): String { val (x, n) = t.read(at); at = n; all += x; return all }
        t.send("cd sub"); t.send("echo made-here> here.txt"); t.send("echo done-marker")
        until("terminal: " + pull()) { "done-marker" in pull() }
        until("file in sub folder") { java.io.File(dir, "sub/here.txt").isFile }
        t.close(); until("closed") { !t.alive }
    }

    @Test fun attachmentsAreSavedSafelyAndSorted() {
        val dir = tmp.newFolder(); fun b64(s: ByteArray) = java.util.Base64.getEncoder().encodeToString(s)
        val pdf = java.io.ByteArrayOutputStream().also { out -> org.apache.pdfbox.pdmodel.PDDocument().use { d -> val page = org.apache.pdfbox.pdmodel.PDPage(); d.addPage(page)
            org.apache.pdfbox.pdmodel.PDPageContentStream(d, page).use { c -> c.beginText(); c.setFont(org.apache.pdfbox.pdmodel.font.PDType1Font(org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 12f); c.newLineAtOffset(50f, 700f); c.showText("banana bread"); c.endText() }; d.save(out) } }.toByteArray()
        val a = Attachments.save(dir, listOf("../../evil.txt" to b64("hello".toByteArray()), "p.png" to b64(byteArrayOf(1, 2, 3)), "r.pdf" to b64(pdf)))
        assertTrue(java.io.File(dir, "attachments/evil.txt").isFile); assertEquals(1, a.images.size)
        assertTrue(a.forModel("q").let { "hello" in it && "banana bread" in it }); assertTrue(a.forTool("q").contains("attachments/p.png"))
        assertThrows(IllegalArgumentException::class.java) { Attachments.save(dir, listOf("a.bin" to b64(byteArrayOf(0, 1, 0)))) }
        val body = com.mobileaicoder.providers.OpenAiCompatProvider("http://x", "k", "m").buildBody("", listOf(com.mobileaicoder.providers.Msg.User("q", a.images)), emptyList()).toString()
        assertTrue(body, body.contains("data:image/png;base64,AQID"))
        val claude = com.mobileaicoder.providers.AnthropicProvider("http://x", "k", "m").buildBody("", listOf(com.mobileaicoder.providers.Msg.User("q", a.images)), emptyList()).toString()
        assertTrue(claude, claude.contains("\"media_type\":\"image/png\""))
    }

    @Test fun claudeWithAKeyStreamsToo() {
        val m = okhttp3.mockwebserver.MockWebServer(); m.start()
        val a = com.mobileaicoder.providers.Account("1", "c", com.mobileaicoder.providers.ProviderKind.ANTHROPIC, m.url("/").toString(), "x", "k")
        m.enqueue(okhttp3.mockwebserver.MockResponse().setHeader("Content-Type", "text/event-stream").setBody("event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"Yo\"}}\n\n"))
        val seen = mutableListOf<String>()
        val r = kotlinx.coroutines.runBlocking { StreamingChat(a, com.mobileaicoder.providers.AnthropicProvider(a.baseUrl, "k", "x")) { seen += it }.chat("", listOf(com.mobileaicoder.providers.Msg.User("hi")), emptyList()) }
        assertEquals("Yo", r.text); assertEquals("Yo", seen.first()); assertEquals("/v1/messages", m.takeRequest().path); m.shutdown()
    }

    @Test fun geminiEventsAreReadLineByLine() {
        val dir = tmp.newFolder()
        assertEquals("Hi", Engines.parseGemini("""{"type":"message","role":"assistant","content":"Hi","delta":true}""", dir)!!.text)
        assertNull(Engines.parseGemini("""{"type":"message","role":"user","content":"q"}""", dir)!!.text)
        assertEquals("a.html", Engines.parseGemini("""{"type":"tool_use","tool_name":"write_file","parameters":{"file_path":"a.html"}}""", dir)!!.changed)
        assertNull(Engines.parseGemini("plain words", dir))
    }

    @Test fun aTeamPlansWorksTogetherAndJoins() {
        assertEquals(listOf("A" to "x"), Team.parsePlan("Sure!\n```json\n[{\"name\":\"A\",\"task\":\"x\"},{\"bad\":1}]\n```"))
        val running = java.util.concurrent.atomic.AtomicInteger(); var together = 0; val lines = mutableListOf<Line>(); var board = emptyList<TeamMember>()
        val ai = object : TeamAi {
            override suspend fun ask(prompt: String, dir: java.io.File, write: Boolean): String = when {
                "Divide the job" in prompt -> """[{"name":"One","task":"first"},{"name":"Two","task":"second"},{"name":"Three","task":"breaks"}]"""
                "You are Three" in prompt -> throw IllegalStateException("boom")
                "You are " in prompt -> { together = maxOf(together, running.incrementAndGet()); kotlinx.coroutines.delay(150); running.decrementAndGet(); "part" }
                else -> "joined"
            }
        }
        kotlinx.coroutines.runBlocking { Team(ai, tmp.newFolder(), 3, false, false, { board = it }, {}, { synchronized(lines) { lines += it } }).run("job") }
        assertEquals(2, together); assertEquals(listOf("done", "done", "failed"), board.map { it.status }); assertTrue(lines.last().text.contains("joined"))
    }

    @Test fun theWorkOfATeamIsKeptWhenTheLastCheckFails() {
        fun team(parts: String, write: Boolean): List<Line> {
            val lines = java.util.Collections.synchronizedList(mutableListOf<Line>()); val dir = tmp.newFolder()
            val ai = object : TeamAi { override suspend fun ask(prompt: String, dir: java.io.File, write: Boolean): String = when { "Divide the job" in prompt -> parts; "You are " in prompt -> "my part"; else -> throw IllegalStateException("ran in circles") } }
            kotlinx.coroutines.runBlocking { Team(ai, dir, 2, write, write, {}, {}, { lines += it }).run("job") }; return lines
        }
        val two = """[{"name":"One","task":"a"},{"name":"Two","task":"b"}]"""
        team(two, true).let { l -> assertEquals(2, l.count { it.kind == "ai" }); assertTrue(l.last().text, l.last().kind == "error" && l.last().text.contains("work of the helpers is kept")) }
        team("""[{"name":"One","task":"a"}]""", false).let { l -> assertEquals("ai", l.last().kind); assertEquals(1, l.count { it.kind == "ai" }) }      // one part needs no joining
    }
}
