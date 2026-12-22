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
        assertTrue(call("POST", "/api/x/project/run", """{"name":"w","command":"echo terminal-works"}""").second.contains("terminal-works"))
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
}
