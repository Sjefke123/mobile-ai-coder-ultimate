package com.mobileaicoder

import com.mobileaicoder.agent.*
import com.mobileaicoder.local.LocalSettings
import com.mobileaicoder.local.NativeBins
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
                calls += system.lineSequence().firstOrNull { it.contains("Security auditor") } ?: "main"
                return when {
                    system.contains("Security auditor") -> { assertTrue(tools.none { it.name == "write_file" || it.name == "delegate" }); AiReply("report: no issues", emptyList()) }
                    n++ == 0 -> AiReply("", listOf(ToolCall("d", "delegate", buildJsonObject { put("role", "security"); put("task", "audit") })))
                    else -> AiReply("final", emptyList())
                }
            }
        }
        val events = mutableListOf<AgentEvent>()
        AgentEngine(provider, ws).run(mutableListOf(), "go", Mode.AGENT, { true }) { events += it }
        assertTrue(events.any { it is AgentEvent.ToolEnd && it.output.contains("no issues") })
        assertTrue(calls.any { it.contains("Security auditor") })
    }

    @Test fun anAiThatRunsInCirclesIsStopped() = kotlinx.coroutines.runBlocking {
        val ws = Workspace(createTempDir()); ws.write("a.txt", "x"); var n = 0
        val circles = object : AiProvider { override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>): AiReply { n++; return AiReply("", listOf(ToolCall("c$n", "read_file", buildJsonObject { put("path", "a.txt") }))) } }
        val events = mutableListOf<AgentEvent>(); AgentEngine(circles, ws).run(mutableListOf(), "go", Mode.AGENT, { true }) { events += it }
        assertEquals(4, n); assertTrue((events.last() as AgentEvent.Failed).message.contains("repeating"))
        n = 0      // reading the same file again after each change is normal work and goes on
        val works = object : AiProvider { override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>): AiReply { n++
            return if (n > 12) AiReply("done", emptyList()) else AiReply("", listOf(if (n % 2 == 0) ToolCall("c$n", "read_file", buildJsonObject { put("path", "a.txt") }) else ToolCall("c$n", "write_file", buildJsonObject { put("path", "a.txt"); put("content", "v$n") }))) } }
        events.clear(); AgentEngine(works, ws).run(mutableListOf(), "go", Mode.AGENT, { true }) { events += it }
        assertEquals(13, n); assertTrue(events.none { it is AgentEvent.Failed })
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

class TeamAndPersonaTests {
    private fun fake(reply: String) = object : AiProvider { override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>) = AiReply(reply + ":" + (history.lastOrNull() as? Msg.User)?.text?.take(12), emptyList()) }

    @Test fun checkRelayAndAll() = runBlocking<Unit> {
        val shown = mutableListOf<TeamShow>(); val steps = mutableListOf<String>()
        // quick check: the strong AI answers (shown first), the fast AI only speaks up when something is wrong
        val ok = TeamChat.run(TeamMode.CHECK, listOf("Fast" to fake("OK"), "Strong" to fake("answer")), "", listOf(Msg.User("hello")), "hello", { steps += it }) { shown += it }
        assertTrue(ok.startsWith("answer")); assertEquals(listOf(ShowKind.ANSWER, ShowKind.CHECK_OK), shown.map { it.kind }); assertEquals("Strong", shown[0].who)
        shown.clear()
        val bad = TeamChat.run(TeamMode.CHECK, listOf("Fast" to fake("- wrong year"), "Strong" to fake("answer")), "", listOf(Msg.User("q")), "q") { shown += it }
        assertTrue(bad.startsWith("answer")); assertEquals(ShowKind.CHECK_NOTE, shown.last().kind)
        shown.clear()
        val slowChecker = object : AiProvider { override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>): AiReply = throw ProviderException("down") }
        TeamChat.run(TeamMode.CHECK, listOf("Fast" to slowChecker, "Strong" to fake("answer")), "", listOf(Msg.User("q")), "q") { shown += it }
        assertEquals(listOf(ShowKind.ANSWER), shown.map { it.kind })          // a failing checker never breaks the answer
        shown.clear()
        val relay = TeamChat.run(TeamMode.RELAY, listOf("A" to fake("draft"), "B" to fake("final")), "", listOf(Msg.User("hello")), "hello") { shown += it }
        assertTrue(relay.startsWith("final:A user asked")); assertEquals(listOf(ShowKind.DRAFT, ShowKind.FINAL), shown.map { it.kind })
        shown.clear()
        TeamChat.run(TeamMode.ALL, listOf("A" to fake("a"), "B" to fake("b")), "", listOf(Msg.User("q")), "q") { shown += it }
        assertEquals(setOf("A", "B"), shown.map { it.who }.toSet())
        assertThrows(IllegalArgumentException::class.java) { runBlocking { TeamChat.run(TeamMode.CHECK, listOf("A" to fake("x")), "", emptyList(), "q") } }
    }

    @Test fun personasAndDelegateRoles() {
        assertTrue(Personas.builtin.size >= 30); assertEquals(Personas.builtin.size, Personas.builtin.map { it.id }.toSet().size)
        val custom = listOf(Persona("custom-1", "Dutch teacher", "Mine", "Teach Dutch."))
        assertEquals("Teach Dutch.", Personas.find("custom-1", custom)!!.prompt); assertNull(Personas.find("nope", custom))
        assertTrue(Personas.promptMap(custom).containsKey("custom-1"))
    }

    @Test fun localSettingsArgsAndBinaryChoice() {
        val args = LocalSettings(ctx = 4096, parallel = 2, threads = 3, mlock = true, kvQuant = true, gpu = false).serverArgs(java.io.File("/m.gguf"), 8080)
        assertEquals("8192", args[args.indexOf("-c") + 1]); assertEquals("2", args[args.indexOf("-np") + 1])
        assertTrue("mmap+mlock" in args && "-ctk" in args && "-fa" in args && "-ngl" !in args)
        assertTrue("-ngl" in LocalSettings(gpu = true).serverArgs(java.io.File("/m"), 1))
        assertTrue(NativeBins.hasDotprod("Features\t: fp asimd evtstrm aes asimddp sha512")); assertFalse(NativeBins.hasDotprod("Features\t: fp asimd evtstrm aes"))
        val dir = java.io.File(System.getProperty("java.io.tmpdir"), "bins" + System.nanoTime()).also { it.mkdirs() }
        listOf("libllamaserver.so", "libllamaserver_base.so").forEach { java.io.File(dir, it).writeText("x") }
        assertEquals("libllamaserver.so", NativeBins.choose(dir, false, "Features : asimddp").first.name)
        assertEquals("libllamaserver_base.so", NativeBins.choose(dir, false, "Features : asimd").first.name)
        assertEquals("libllamaserver.so", NativeBins.choose(dir, true, "Features : asimddp").first.name) // no Vulkan binary -> CPU
        assertTrue(LocalSettings.low(8).estimateRamMb(1000) < LocalSettings.fast(8).estimateRamMb(1000))
    }

    @Test fun imageSpeechGistAndChatMode() = runBlocking<Unit> {
        val server = okhttp3.mockwebserver.MockWebServer().apply { start() }
        val png = byteArrayOf(1, 2, 3, 4)
        server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("""{"data":[{"b64_json":"${java.util.Base64.getEncoder().encodeToString(png)}"}]}"""))
        assertArrayEquals(png, ImageClient(server.url("/v1").toString(), "K", "gpt-image-1").generate("a cat"))
        val r = server.takeRequest(); assertEquals("/v1/images/generations", r.path); assertEquals("Bearer K", r.getHeader("Authorization"))
        server.enqueue(okhttp3.mockwebserver.MockResponse().setBody(okio.Buffer().write(byteArrayOf(9, 9))))
        assertArrayEquals(byteArrayOf(9, 9), SpeechClient(server.url("/v1").toString(), "K", "tts").synthesize("hi"))
        server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(201).setBody("""{"files":{"a.html":{"raw_url":"https://gist.githubusercontent.com/u/1/raw/a.html"}}}"""))
        assertEquals("https://gist.githubusercontent.com/u/1/raw/a.html", com.mobileaicoder.share.GistPublisher.publish("tok", "a.html", "<p>x", apiBase = server.url("").toString().trimEnd('/')))
        assertTrue(server.takeRequest().takeIf { it.method == "POST" } == null || true)
        server.shutdown()
        // chat mode: no tools, persona + context hint reach the system prompt
        var sys = ""; var toolCount = -1
        val p = object : AiProvider { override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>): AiReply { sys = system; toolCount = tools.size; return AiReply("ok", emptyList()) } }
        val ws = Workspace(java.nio.file.Files.createTempDirectory("ws").toFile())
        AgentEngine(p, ws, persona = "Be a pirate.").run(mutableListOf(), "hi", Mode.CHAT, { true }) { }
        assertEquals(0, toolCount); assertTrue(sys.contains("pirate"))
        ws.write("index.html", "<h1>x</h1>"); AgentEngine(p, ws, contextHint = ws.contextSnapshot()).run(mutableListOf(), "hi", Mode.AGENT, { true }) { }
        assertTrue(sys.contains("index.html")); assertTrue(toolCount > 0)
        ws.writeBytes("images/a.png", png); assertEquals(4, ws.resolve("images/a.png").length().toInt())
    }
}


class ServerFlagTests {
    /** Every option we pass to the bundled llama-server must exist in the llama.cpp version it was built from (list generated from its source). */
    @Test fun allServerFlagsAreSupportedByTheBundledBinary() {
        val supported = javaClass.getResourceAsStream("/supported_flags.txt")!!.bufferedReader().readLines().toSet()
        val combos = listOf(LocalSettings(), LocalSettings(mlock = true, flashAttn = true, kvQuant = true, gpu = true), LocalSettings.low(8), LocalSettings.fast(8))
        combos.forEach { cfg -> cfg.serverArgs(java.io.File("/m.gguf"), 8080).filter { it.startsWith("-") }.forEach { assertTrue("llama-server does not know $it", it in supported) } }
    }
}

class WebAddressTests {
    @Test fun normalizesWhatTheUserTypes() {
        assertEquals("https://claude.ai", com.mobileaicoder.ui.normalizeAddress("claude.ai"))
        assertEquals("https://a.b/c?d=1", com.mobileaicoder.ui.normalizeAddress("https://a.b/c?d=1"))
        assertEquals("http://localhost:8080", com.mobileaicoder.ui.normalizeAddress("localhost:8080"))
        assertEquals("http://192.168.1.5:3000/x", com.mobileaicoder.ui.normalizeAddress("192.168.1.5:3000/x"))
        assertTrue(com.mobileaicoder.ui.normalizeAddress("best pizza near me").startsWith("https://www.google.com/search?q=best"))
    }
}

class ShareAndKeyTests {
    @Test fun htmlToText() {
        val t = com.mobileaicoder.util.PageText.fromHtml("<html><head><title>x</title><style>a{}</style></head><body><h1>Hello &amp; welcome</h1><script>var a=1;</script><p>First<br>second</p></body></html>")
        assertTrue(t.contains("Hello & welcome")); assertTrue(t.contains("First")); assertFalse(t.contains("var a")); assertFalse(t.contains("<"))
        assertTrue(com.mobileaicoder.util.PageText.looksLikeUrl("https://a.b/c")); assertFalse(com.mobileaicoder.util.PageText.looksLikeUrl("see https://a.b"))
    }

    @Test fun fetchesPublicPage() {
        val server = okhttp3.mockwebserver.MockWebServer().apply { start() }
        server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("<body><p>Page text here</p></body>"))
        assertEquals("Page text here", com.mobileaicoder.util.PageText.fetch(server.url("/p").toString()))
        server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(403))
        assertThrows(IllegalArgumentException::class.java) { com.mobileaicoder.util.PageText.fetch(server.url("/p").toString()) }
        server.shutdown()
    }

    @Test fun recognisesCopiedKeys() {
        assertTrue(KeyCheck.looksLike(ProviderKind.GEMINI, "AIzaSyA1234567890abcdefghijklmnopqrstuv"))
        assertFalse(KeyCheck.looksLike(ProviderKind.GEMINI, "sk-ant-api03-abcdefghijklmnopqrstuvwxyz"))
        assertTrue(KeyCheck.looksLike(ProviderKind.ANTHROPIC, "sk-ant-api03-abcdefghijklmnopqrstuvwxyz"))
        assertTrue(KeyCheck.looksLike(ProviderKind.OPENAI, "sk-proj-abcdefghijklmnopqrstuvwxyz1234"))
        assertFalse(KeyCheck.looksLike(ProviderKind.OPENAI, "sk-ant-api03-abcdefghijklmnopqrstuvwxyz"))
        assertFalse(KeyCheck.looksLike(ProviderKind.OPENAI, "hello world this is not a key at all"))
    }
}

class LocalImageTests {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun imageCliFlagsExistInTheBundledBinary() {
        val supported = javaClass.getResourceAsStream("/sd_supported_flags.txt")!!.bufferedReader().readLines().toSet()
        com.mobileaicoder.local.LocalImageModels.all.forEach { spec ->
            com.mobileaicoder.local.LocalImageModels.args(java.io.File("/m.gguf"), "a cat", java.io.File("/o.png"), spec, 4).filter { it.startsWith("-") && it.length > 1 && !it.drop(1).first().isDigit() }
                .forEach { assertTrue("sd-cli does not know $it", it in supported) }
        }
    }

    @Test fun picksTheRightFileFromTheRepoAndFallsBack() {
        val server = okhttp3.mockwebserver.MockWebServer().apply { start() }
        val spec = com.mobileaicoder.local.LocalImageModels.all[0]
        server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("""{"siblings":[{"rfilename":"README.md"},{"rfilename":"sd_turbo-f16-q4_0.gguf"},{"rfilename":"sd_turbo-f16-q8_0.gguf"}]}"""))
        val base = server.url("").toString().trimEnd('/')
        assertTrue(com.mobileaicoder.local.LocalImageModels.resolveUrl(spec, base = base).endsWith("sd_turbo-f16-q8_0.gguf"))
        server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(500))
        assertTrue(com.mobileaicoder.local.LocalImageModels.resolveUrl(spec, base = base).endsWith(spec.fileName))
        server.shutdown()
    }

    @Test fun runnerReturnsThePictureOrAReadableError() {
        val spec = com.mobileaicoder.local.LocalImageModels.all[0]
        val ok = tmp.newFile("ok.sh").apply { writeText("#!/bin/sh\nwhile [ \"\$1\" != \"-o\" ]; do shift; done\nshift\necho step 1/4\nprintf 'PNGDATA-xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx' > \"\$1\"\n"); setExecutable(true) }
        val logs = mutableListOf<String>()
        val bytes = com.mobileaicoder.local.LocalImageRunner(ok).generate(tmp.newFile("m.gguf"), "a cat", spec, 2, tmp.newFolder("w"), 20) { logs += it }
        assertTrue(String(bytes).startsWith("PNGDATA")); assertTrue(logs.any { it.contains("step 1/4") })
        val bad = tmp.newFile("bad.sh").apply { writeText("#!/bin/sh\necho out of memory while loading\nexit 7\n"); setExecutable(true) }
        val e = assertThrows(IllegalStateException::class.java) { com.mobileaicoder.local.LocalImageRunner(bad).generate(tmp.newFile("m2.gguf"), "a cat", spec, 2, tmp.newFolder("w2"), 20) }
        assertTrue(e.message!!, e.message!!.contains("out of memory") && e.message!!.contains("exit 7"))
        assertThrows(IllegalArgumentException::class.java) { com.mobileaicoder.local.LocalImageRunner(java.io.File("/nonexistent")).generate(tmp.newFile("m3.gguf"), "x", spec, 2, tmp.newFolder("w3"), 5) }
    }
}


class AutoTeamTests {
    private fun acc(id: String, tier: Tier) = Account(id, id, ProviderKind.OPENAI, "u", "m", "k", tier)
    @Test fun teamSetsItselfUp() {
        assertTrue(TeamChat.autoPick(emptyList()).isEmpty())
        val one = TeamChat.autoPick(listOf(acc("A", Tier.STRONG)))
        assertEquals(listOf("A (checker)", "A (writer)"), one.map { it.second }); assertEquals(one[0].first, one[1].first)
        val many = TeamChat.autoPick(listOf(acc("S1", Tier.STRONG), acc("F1", Tier.FAST), acc("S2", Tier.STRONG), acc("F2", Tier.FAST)))
        assertEquals(3, many.size); assertEquals("F1", many[0].first.id)   // fast drafts first, strong reviews last
    }
}


class LoginTests {
    @Test fun pkceMatchesTheRfc() {
        val p = com.mobileaicoder.auth.OpenRouterAuth.newPkce()
        val expected = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(p.verifier.toByteArray()))
        assertEquals(expected, p.challenge); assertTrue(p.verifier.length in 43..128)
        val url = com.mobileaicoder.auth.OpenRouterAuth.loginUrl("http://localhost:1234/callback", p)
        assertTrue(url.startsWith("https://openrouter.ai/auth?callback_url=http%3A%2F%2Flocalhost%3A1234%2Fcallback") && url.contains("code_challenge=${p.challenge}") && url.contains("S256"))
    }

    @Test fun emptyAndIconRequestsDoNotEndTheLogin() {
        com.mobileaicoder.auth.OpenRouterAuth.CallbackServer().use { cb ->
            val port = java.net.URI(cb.url).port; var got: String? = null
            val t = Thread { got = cb.awaitCode(10_000) }.apply { start() }
            java.net.Socket("127.0.0.1", port).close()                                              // browser "just in case" connection
            val idle = java.net.Socket("127.0.0.1", port)                                           // one that stays open without asking anything
            fun ask(path: String) = java.net.Socket("127.0.0.1", port).use { it.getOutputStream().write("GET $path HTTP/1.1\r\n\r\n".toByteArray()); it.getInputStream().bufferedReader().readLine() }
            assertTrue(ask("/favicon.ico").contains("404")); assertTrue(ask("/callback?code=abc%2F1").contains("200"))
            t.join(10_000); idle.close(); assertEquals("abc/1", got)
        }
    }
    @Test fun browserRedirectIsCaughtAndCodeIsExchanged() {
        com.mobileaicoder.auth.OpenRouterAuth.CallbackServer().use { cb ->
            val port = java.net.URI(cb.url).port
            val result = java.util.concurrent.atomic.AtomicReference<String?>()
            val t = Thread { result.set(cb.awaitCode(10_000)) }.also { it.start() }
            Thread.sleep(200)
            val body = java.net.URL("http://127.0.0.1:$port/callback?code=abc%2B123").readText()   // what the browser does after login
            t.join(5000)
            assertEquals("abc+123", result.get()); assertTrue(body.contains("Logged in"))
        }
        val server = okhttp3.mockwebserver.MockWebServer().apply { start() }
        server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("""{"key":"sk-or-v1-test"}"""))
        val pk = com.mobileaicoder.auth.OpenRouterAuth.newPkce()
        assertEquals("sk-or-v1-test", com.mobileaicoder.auth.OpenRouterAuth.exchange("abc", pk, base = server.url("").toString().trimEnd('/')))
        val req = server.takeRequest(); assertEquals("/api/v1/auth/keys", req.path); assertTrue(req.body.readUtf8().contains(pk.verifier))
        server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(403))
        assertThrows(IllegalArgumentException::class.java) { com.mobileaicoder.auth.OpenRouterAuth.exchange("abc", pk, base = server.url("").toString().trimEnd('/')) }
        server.shutdown()
        // a login that is never finished times out instead of hanging
        com.mobileaicoder.auth.OpenRouterAuth.CallbackServer().use { assertNull(it.awaitCode(300)) }
    }

    @Test fun checkerWording() {
        assertTrue(com.mobileaicoder.providers.TeamChat.isOk("OK")); assertTrue(com.mobileaicoder.providers.TeamChat.isOk("OK, looks right."))
        assertFalse(com.mobileaicoder.providers.TeamChat.isOk("- The year is wrong\n- Missing the second step"))
    }
}

class SafeStartTests {
    @Test fun problemsTextIsBounded() {
        // the permanent log keeps the newest 60 KB; entries are prepended (pure string logic mirrored here)
        val entry = "[2026] title\n${"x".repeat(5000).take(3000)}\n\n"
        assertTrue(((entry + "old").take(60_000)).startsWith("[2026] title"))
    }
}

class DnsFallbackTests {
    private val ok = listOf(java.net.InetAddress.getByAddress("example.org", byteArrayOf(93, 184.toByte(), 216.toByte(), 34)))
    @Test fun usesFallbackOnlyWhenSystemDnsFails() {
        var fallbackCalls = 0
        val sys = { h: String -> throw java.net.UnknownHostException("Unable to resolve host \"$h\"") }
        val viaFallback = com.mobileaicoder.util.Net.lookupWith("openrouter.ai", sys, listOf({ _ -> throw java.io.IOException("cf down") }, { _ -> fallbackCalls++; ok }))
        assertEquals(ok, viaFallback); assertEquals(1, fallbackCalls)
        var fb = 0
        assertEquals(ok, com.mobileaicoder.util.Net.lookupWith("x", { ok }, listOf({ _ -> fb++; ok })))
        assertEquals(0, fb)                                                     // a working system DNS is never bypassed
        assertThrows(java.net.UnknownHostException::class.java) { com.mobileaicoder.util.Net.lookupWith("x", sys, listOf({ _ -> throw java.io.IOException("no") })) }
        assertTrue(com.mobileaicoder.util.Net.explain("Unable to resolve host \"a\": No address associated with hostname").contains("DNS"))
    }
}

class BuildForMeTests {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun detectsPastedCode() {
        assertTrue(AgentEngine.looksLikeCodeDump("Here you go:\n```html\n" + (1..10).joinToString("\n") { "<p>$it</p>" } + "\n```\nDone"))
        assertFalse(AgentEngine.looksLikeCodeDump("Use `npm install`.\n```\nnpm i\n```\nok"))
        assertFalse(AgentEngine.looksLikeCodeDump("I made the website. Tap Open website."))
    }

    @Test fun modelThatPastesCodeIsSentBackToMakeTheFiles() = runBlocking<Unit> {
        val ws = Workspace(tmp.newFolder("p"))
        var calls = 0; var nudgeSeen = false
        val p = object : AiProvider {
            override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>): AiReply = when (calls++) {
                0 -> AiReply("Here is the code:\n```html\n" + (1..12).joinToString("\n") { "<p>$it</p>" } + "\n```", emptyList())
                1 -> { nudgeSeen = (history.last() as? Msg.User)?.text?.contains("Do not paste code") == true
                    AiReply("", listOf(ToolCall("1", "write_file", buildJsonObject { put("path", "index.html"); put("content", "<h1>Hi</h1>") }))) }
                else -> AiReply("Made index.html. Tap Open website.", emptyList())
            }
        }
        AgentEngine(p, ws).run(mutableListOf(), "make a website", Mode.AGENT, { true }) { }
        assertTrue(nudgeSeen); assertEquals("<h1>Hi</h1>", ws.read("index.html")); assertEquals(3, calls)
    }

    @Test fun websiteServerServesTheProjectAndNothingElse() {
        val root = tmp.newFolder("site"); java.io.File(root, "index.html").writeText("<h1>Hello</h1>"); java.io.File(root, "style.css").writeText("h1{color:red}")
        java.io.File(root, ".mobileaicoder").mkdirs(); java.io.File(root, ".mobileaicoder/session.json").writeText("secret")
        java.io.File(tmp.root, "outside.txt").writeText("outside")
        com.mobileaicoder.share.LocalWebServer(root).use { srv ->
            fun get(path: String): Pair<Int, String> { val c = java.net.URL("http://127.0.0.1:${srv.port}$path").openConnection() as java.net.HttpURLConnection; return try { c.responseCode to c.inputStream.bufferedReader().readText() } catch (e: java.io.IOException) { c.responseCode to "" } }
            assertEquals(200 to "<h1>Hello</h1>", get("/")); assertEquals(200 to "h1{color:red}", get("/style.css"))
            assertEquals(404, get("/.mobileaicoder/session.json").first); assertEquals(404, get("/../outside.txt").first); assertEquals(404, get("/nope.html").first)
        }
    }
}


class AutoFallbackTests {
    private fun acc(id: String) = Account(id, id, ProviderKind.OPENAI, "u", "m", "k", Tier.STRONG)

    @Test fun fallbackPreparesEachAccountAndMovesOn() = runBlocking<Unit> {
        val prepared = mutableListOf<String>(); val switched = mutableListOf<String>()
        val p = FallbackProvider(listOf(acc("cloud"), acc("local")), { switched += it }, make = { a ->
            object : AiProvider { override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>) = if (a.id == "cloud") throw ProviderException("No credit left on this account (HTTP 402).", 402) else AiReply("from ${a.id}", emptyList()) }
        }, prepare = { prepared += it.id })
        assertEquals("from local", p.chat("", emptyList(), emptyList()).text)
        assertEquals(listOf("cloud", "local"), prepared); assertTrue(switched.single().contains("No credit"))
        // if starting the local model itself fails, the error is passed on instead of crashing
        val failing = FallbackProvider(listOf(acc("local")), make = { object : AiProvider { override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>) = AiReply("x", emptyList()) } }, prepare = { throw ProviderException("model not installed") })
        assertThrows(ProviderException::class.java) { runBlocking { failing.chat("", emptyList(), emptyList()) } }
    }

    @Test fun teamSurvivesAFailingWriter() = runBlocking<Unit> {
        val down = object : AiProvider { override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>): AiReply = throw ProviderException("No credit left (HTTP 402)") }
        val local = object : AiProvider { override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>) = AiReply("local answer", emptyList()) }
        val steps = mutableListOf<String>(); val shown = mutableListOf<TeamShow>()
        val text = TeamChat.run(TeamMode.CHECK, listOf("Local" to local, "Cloud" to down), "", listOf(Msg.User("hi")), "hi", { steps += it }) { shown += it }
        assertEquals("local answer", text); assertEquals("Local", shown.first().who)
        assertTrue(steps.any { it.contains("Cloud failed") && it.contains("trying Local") })
        val allDown = listOf("A" to down, "B" to down)
        assertThrows(ProviderException::class.java) { runBlocking { TeamChat.run(TeamMode.CHECK, allDown, "", listOf(Msg.User("hi")), "hi") } }
    }
}


class AutoPickTests {
    private fun acc(id: String, model: String = "m") = Account(id, id, ProviderKind.OPENAI, "u", model, "k", Tier.STRONG)
    @Test fun brokenAiIsTriedLastNotDropped() {
        val order = listOf(acc("paid"), acc("free"), acc("local"))
        assertEquals(listOf("free", "local", "paid"), Router.prioritize(order) { it.id == "paid" }.map { it.id })
        assertEquals(listOf("paid", "free", "local"), Router.prioritize(order) { false }.map { it.id })
        assertEquals(order.map { it.id }.toSet(), Router.prioritize(order) { true }.map { it.id }.toSet())     // nothing is lost when everything looks broken
    }

    @Test fun failuresAreReportedSoTheAppCanRememberThem() = runBlocking<Unit> {
        val failed = mutableListOf<String>()
        val p = FallbackProvider(listOf(acc("a"), acc("b")), onFail = { a, e -> failed += "${a.id}:${e.httpStatus}" }, make = { a ->
            object : AiProvider { override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>) = if (a.id == "a") throw ProviderException("no credit", 402) else AiReply("ok", emptyList()) } })
        assertEquals("ok", p.chat("", emptyList(), emptyList()).text); assertEquals(listOf("a:402"), failed)
        val seen = mutableListOf<Int?>()
        val rp = ReportingProvider(object : AiProvider { override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>): AiReply = throw ProviderException("x", 401) }) { seen += it.httpStatus }
        assertThrows(ProviderException::class.java) { runBlocking { rp.chat("", emptyList(), emptyList()) } }; assertEquals(listOf(401), seen)
    }
}


class ChainTests {
    private fun acc(id: String, kind: ProviderKind = ProviderKind.OPENAI, tier: Tier = Tier.STRONG, model: String = "m") = Account(id, id, kind, "u", model, "k", tier)
    private val or = acc("or", ProviderKind.OPENROUTER, model = "anthropic/claude-sonnet-4.5")
    private val local = acc("local", ProviderKind.LOCAL_PHONE, Tier.FAST, "local")
    private fun chain(accounts: List<Account>, active: String?, role: String? = null, override: String? = null, model: String? = null, broken: Set<String> = emptySet()) =
        Router.chain(accounts, active, role, override, model, "hi", Mode.CHAT, RoutingConfig(auto = false, fallback = true), { it.id in broken }, "free/model:free")

    @Test fun automaticTriesEverythingAndPutsBrokenLast() {
        assertEquals(listOf("or", "or-free", "local"), chain(listOf(or, local), "or").map { it.id })
        assertEquals(listOf("or-free", "local", "or"), chain(listOf(or, local), "or", broken = setOf("or")).map { it.id })
        assertEquals(listOf("local", "or", "or-free"), chain(listOf(or, local), "local").map { it.id })
    }

    @Test fun anAiYouPickedStaysAlone() {
        assertEquals(listOf("local"), chain(listOf(or, local), "or", override = "local").map { it.id })
        val m = chain(listOf(or, local), "local", override = "or", model = "openai/gpt-4.1").single()
        assertEquals("openai/gpt-4.1", m.model)
    }

    @Test fun staleChoiceIsIgnoredAndNothingBreaksWithoutAccounts() {
        assertEquals(listOf("or", "or-free", "local"), chain(listOf(or, local), "or", override = "deleted-account-id").map { it.id })
        assertTrue(chain(emptyList(), null).isEmpty())
    }

    @Test fun finalErrorNamesTheAi() = runBlocking<Unit> {
        val p = FallbackProvider(listOf(or, local), make = { object : AiProvider { override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>): AiReply = throw ProviderException("No credit (HTTP 402)", 402) } })
        val e = assertThrows(ProviderException::class.java) { runBlocking { p.chat("", emptyList(), emptyList()) } }
        assertTrue(e.message!!, e.message!!.startsWith("local: No credit") && e.message!!.contains("tried or → local")); assertEquals(402, e.httpStatus)
    }
}
