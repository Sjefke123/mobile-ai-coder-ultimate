package com.mobileaicoder

import com.mobileaicoder.agent.*
import com.mobileaicoder.git.GitManager
import com.mobileaicoder.mcp.*
import com.mobileaicoder.providers.*
import com.mobileaicoder.skills.SkillManager
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.eclipse.jgit.api.Git
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class FeatureTests {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun gitCommitDiffPushAndClone() {
        val bare = tmp.newFolder("remote.git"); Git.init().setBare(true).setDirectory(bare).setInitialBranch("main").call().close()
        val work = tmp.newFolder("work"); val g = GitManager(work); g.init(); g.setRemote(bare.toURI().toString())
        File(work, "a.txt").writeText("one")
        assertTrue(g.status().any { it.contains("a.txt") })
        assertTrue(g.diff().contains("a.txt"))
        g.commitAll("first", "T", "t@t"); assertEquals(1, g.log().size)
        assertEquals(1, g.unpushed().size)
        assertTrue(g.push(null).contains("OK"))
        assertEquals(0, GitManager(work).also { Git.open(work).use { x -> x.fetch().setRemote("origin").call() } }.unpushed().size)
        File(work, "a.txt").writeText("two"); assertTrue(g.diff().contains("-one"))
        val copy = File(tmp.newFolder("c"), "x"); GitManager.clone(bare.toURI().toString(), copy, null)
        assertEquals("one", File(copy, "a.txt").readText())
        assertFalse(g.status().any { it.contains(".mobileaicoder") })
    }

    @Test fun skillsParseCreateInstallToggle() {
        val glob = tmp.newFolder("g"); val proj = tmp.newFolder("p")
        val sm = SkillManager(glob, proj) { url -> assertTrue(url.startsWith("https://raw.githubusercontent.com/u/r/main/")); "---\nname: Pdf Helper\ndescription: Work with PDFs\n---\nStep 1" }
        val s = sm.installFromUrl("https://github.com/u/r/blob/main/SKILL.md")
        assertEquals("pdf-helper", s.name); assertEquals("Step 1", sm.find("pdf-helper")!!.body)
        sm.create("local", "d", "body", global = false); assertEquals(2, sm.all().size)
        sm.setEnabled(sm.all().first { it.name == "local" }, false); assertNull(sm.find("local"))
        assertFalse(sm.promptIndex().contains("local"))
        assertThrows(IllegalArgumentException::class.java) { SkillManager(glob, proj) { "no frontmatter" }.installFromUrl("https://x.y/SKILL.md") }
        assertThrows(IllegalArgumentException::class.java) { SkillManager.toRaw("http://insecure") }
    }

    @Test fun mcpJsonAndSse() {
        val server = MockWebServer().apply { start() }
        server.enqueue(MockResponse().setHeader("Mcp-Session-Id", "S1").setBody("""{"jsonrpc":"2.0","id":1,"result":{}}"""))
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(MockResponse().setBody("""{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"echo","description":"d","inputSchema":{"type":"object"}}]}}"""))
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"pong\"}]}}\n\n"))
        val c = McpClient(McpServer("1", "srv", server.url("/mcp").toString(), "TOK"))
        assertEquals("echo", c.listTools().single().name)
        assertEquals("pong", c.callTool("echo", buildJsonObject { put("x", "y") }))
        server.takeRequest(); server.takeRequest(); val third = server.takeRequest()
        assertEquals("S1", third.getHeader("Mcp-Session-Id")); assertEquals("Bearer TOK", third.getHeader("Authorization"))
        server.shutdown()
    }

    @Test fun routerAndFallback() = runBlocking {
        val fast = Account("f", "fast", ProviderKind.GROQ, "u", "m", "k", Tier.FAST)
        val strong = Account("s", "strong", ProviderKind.ANTHROPIC, "u", "m", "k", Tier.STRONG)
        val cfg = RoutingConfig(auto = true, fallback = true)
        assertEquals("f", Router.order(listOf(fast, strong), "s", "rename a variable", Mode.AGENT, cfg).first().id)
        assertEquals("s", Router.order(listOf(fast, strong), "f", "refactor the entire app", Mode.AGENT, cfg).first().id)
        assertEquals(listOf("s"), Router.order(listOf(fast, strong), "s", "x", Mode.AGENT, RoutingConfig(false, false)).map { it.id })
        val switched = mutableListOf<String>()
        val p = FallbackProvider(listOf(fast, strong), { switched += it }) { a ->
            object : AiProvider { override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>) = if (a.id == "f") throw ProviderException("down") else AiReply("from ${a.id}", emptyList()) }
        }
        assertEquals("from s", p.chat("", emptyList(), emptyList()).text); assertEquals(1, switched.size)
    }

    @Test fun sessionRoundTripAndZip() {
        val root = tmp.newFolder("s")
        val h = mutableListOf<Msg>(Msg.User("hi"), Msg.Assistant("t", listOf(ToolCall("1", "read_file", buildJsonObject { put("path", "a") }))), Msg.ToolResult("1", "read_file", "out", true))
        SessionStore.save(root, h, listOf(StoredLine("USER", "hi")))
        val (h2, l2) = SessionStore.load(root); assertEquals(h, h2); assertEquals("hi", l2.single().text)
        File(root, "src").mkdirs(); File(root, "src/a.txt").writeText("A")
        val bos = ByteArrayOutputStream(); ZipUtil.zip(root, bos)
        val dest = tmp.newFolder("d"); assertEquals(1, ZipUtil.unzip(ByteArrayInputStream(bos.toByteArray()), dest)); assertEquals("A", File(dest, "src/a.txt").readText())
        val evil = ByteArrayOutputStream().also { o -> java.util.zip.ZipOutputStream(o).use { z -> z.putNextEntry(java.util.zip.ZipEntry("../../evil.txt")); z.write(1); z.closeEntry() } }
        assertThrows(IllegalArgumentException::class.java) { ZipUtil.unzip(ByteArrayInputStream(evil.toByteArray()), tmp.newFolder("e")) }
    }

    @Test fun delegateAndExtrasInAgentLoop() = runBlocking {
        val ws = Workspace(tmp.newFolder("w"))
        val calls = mutableListOf<String>()
        val provider = object : AiProvider {
            var n = 0
            override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>): AiReply {
                calls += system.lineSequence().firstOrNull { it.contains("Security agent") } ?: "main"
                return when {
                    system.contains("Security agent") -> { assertTrue(tools.none { it.name == "write_file" || it.name == "delegate" }); AiReply("report: no issues", emptyList()) }
                    n++ == 0 -> AiReply("", listOf(ToolCall("d", "delegate", buildJsonObject { put("role", "security"); put("task", "audit") })))
                    else -> AiReply("final", emptyList())
                }
            }
        }
        val events = mutableListOf<AgentEvent>()
        AgentEngine(provider, ws).run(mutableListOf(), "go", Mode.AGENT, { true }) { events += it }
        assertTrue(events.any { it is AgentEvent.ToolEnd && it.output.contains("no issues") })
        assertTrue(calls.any { it.contains("Security agent") })
    }
}

class AdbTests {
    /** A tiny fake adbd: demands signature, then falls back to the public-key prompt, then runs the shell. */
    @Test fun adbHandshakeAndShell() {
        val key = com.mobileaicoder.adb.AdbClient.generateKey()
        val server = java.net.ServerSocket(0)
        var verified = false; var blobOk = false
        val t = Thread {
            server.accept().use { s ->
                val i = java.io.DataInputStream(s.getInputStream()); val o = s.getOutputStream()
                fun rd(): Triple<Int, Pair<Int, Int>, ByteArray> {
                    val b = java.nio.ByteBuffer.wrap(ByteArray(24).also { i.readFully(it) }).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    val c = b.int; val a0 = b.int; val a1 = b.int; val l = b.int; b.int; b.int
                    return Triple(c, a0 to a1, ByteArray(l).also { i.readFully(it) })
                }
                fun wr(c: Int, a0: Int, a1: Int, d: ByteArray = ByteArray(0)) {
                    val b = java.nio.ByteBuffer.allocate(24 + d.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    b.putInt(c).putInt(a0).putInt(a1).putInt(d.size).putInt(0).putInt(c xor -1).put(d); o.write(b.array()); o.flush()
                }
                rd(); val token = ByteArray(20) { it.toByte() }
                wr(com.mobileaicoder.adb.AdbClient.A_AUTH, 1, 0, token)
                val sig = rd(); val v = java.security.Signature.getInstance("NONEwithRSA"); v.initVerify(key.public)
                v.update(com.mobileaicoder.adb.AdbClient.SHA1_PREFIX + token); verified = v.verify(sig.third)
                wr(com.mobileaicoder.adb.AdbClient.A_AUTH, 1, 0, token)          // "unknown key" -> client must send public key
                val pk = rd().third; blobOk = java.util.Base64.getDecoder().decode(pk.copyOf(pk.size - 1).decodeToString().substringBefore(' ')).size == 524
                wr(com.mobileaicoder.adb.AdbClient.A_CNXN, 0x01000001, 4096, "device::\u0000".toByteArray())
                val open = rd(); assertEquals("shell:echo hi\u0000", open.third.decodeToString())
                wr(com.mobileaicoder.adb.AdbClient.A_OKAY, 7, 1); wr(com.mobileaicoder.adb.AdbClient.A_WRTE, 7, 1, "hi\n".toByteArray()); rd()
                wr(com.mobileaicoder.adb.AdbClient.A_CLSE, 7, 1)
            }
        }.also { it.start() }
        val out = com.mobileaicoder.adb.AdbClient("127.0.0.1", server.localPort, key).shell("echo hi", 5000)
        t.join(5000); server.close()
        assertEquals("hi", out); assertTrue("signature must verify", verified); assertTrue("public key blob must be 524 bytes", blobOk)
        val restored = com.mobileaicoder.adb.AdbClient.decodeKey(com.mobileaicoder.adb.AdbClient.encodeKey(key))
        assertEquals((key.public as java.security.interfaces.RSAPublicKey).modulus, (restored.public as java.security.interfaces.RSAPublicKey).modulus)
    }
}
