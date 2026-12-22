package com.mobileaicoder

import com.mobileaicoder.local.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalModelTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun picksModelByRam() {
        assertEquals("q05", LocalModels.recommended(3_500_000_000L).id)
        assertEquals("q15", LocalModels.recommended(7_500_000_000L).id)
        assertEquals("q3", LocalModels.recommended(11_500_000_000L).id)
        assertEquals("q7", LocalModels.recommended(15_900_000_000L).id)                 // a 16 GB phone gets the 7B coder
        assertEquals("c7", LocalModels.recommended(15_900_000_000L, "Chat").id)          // ... and the 7B chat model for chats
        assertEquals("c3", LocalModels.recommended(9_000_000_000L, "Chat").id)
        assertEquals("l1", LocalModels.recommended(3_500_000_000L, "Chat").id)
    }

    private fun gguf(n: Int) = ByteArray(n) { if (it < 4) "GGUF"[it].code.toByte() else (it % 7).toByte() }

    @Test fun downloadResumesAndValidates() {
        val server = MockWebServer().apply { start() }
        val data = gguf(100_000)
        val dest = tmp.newFolder("m").resolve("model.gguf")
        // first attempt: connection drops after 40_000 bytes -> partial file kept
        server.enqueue(MockResponse().setBody(Buffer().write(data)).setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY).addHeader("Content-Length", "100000"))
        runCatching { ModelDownloader().download(server.url("/m").toString(), dest) { _, _ -> } }
        assertFalse(dest.exists())
        val have = java.io.File(dest.path + ".part").length()
        assertTrue(have in 1 until 100_000)
        // second attempt resumes with a Range request
        server.takeRequest()
        server.enqueue(MockResponse().setResponseCode(206).setBody(Buffer().write(data.copyOfRange(have.toInt(), data.size))))
        ModelDownloader().download(server.url("/m").toString(), dest) { _, _ -> }
        assertEquals("bytes=$have-", server.takeRequest().getHeader("Range"))
        assertArrayEquals(data, dest.readBytes())
        // garbage is rejected
        server.enqueue(MockResponse().setBody("<html>not a model</html>"))
        val bad = tmp.newFolder("b").resolve("x.gguf")
        assertThrows(IllegalStateException::class.java) { ModelDownloader().download(server.url("/m").toString(), bad) { _, _ -> } }
        assertFalse(bad.exists())
        server.shutdown()
    }

    @Test fun resolvesActualFileNameFromHub() {
        val server = MockWebServer().apply { start() }
        val spec = LocalModels.all[1]
        server.enqueue(MockResponse().setBody("""{"siblings":[{"rfilename":"README.md"},{"rfilename":"x-q8_0.gguf"},{"rfilename":"x-q4_k_m-00001-of-00002.gguf"},{"rfilename":"Qwen-renamed-Q4_K_M.gguf"}]}"""))
        val base = server.url("").toString().trimEnd('/')
        assertEquals("$base/${spec.repo}/resolve/main/Qwen-renamed-Q4_K_M.gguf", LocalModels.resolveUrl(spec, base = base))
        server.enqueue(MockResponse().setResponseCode(500))
        assertTrue(LocalModels.resolveUrl(spec, base = base).endsWith(spec.fileName))
        server.shutdown()
    }

    @Test fun healthCheckAndStartFailureReportsLog() {
        val server = MockWebServer().apply { start() }
        server.enqueue(MockResponse().setResponseCode(503)); server.enqueue(MockResponse().setBody("""{"status":"ok"}"""))
        val ls = LocalServer(tmp.newFile("none"), server.port)
        assertFalse(ls.isHealthy()); assertTrue(ls.isHealthy())
        server.shutdown()
        // a "server" that crashes immediately: error message contains its output
        val exe = tmp.newFile("fake.sh").apply { writeText("#!/bin/sh\necho model load failed: out of memory\nexit 3\n"); setExecutable(true) }
        val crashing = LocalServer(exe, 1)
        crashing.start(tmp.newFile("m.gguf"))
        val err = crashing.waitHealthy(5000)!!
        assertTrue(err, err.contains("out of memory"))
        assertThrows(IllegalArgumentException::class.java) { LocalServer(java.io.File("/nonexistent"), 1).start(tmp.newFile("m2.gguf")) }
    }

    @Test fun stoppingTheServerWhileItsOutputIsBeingReadDoesNotCrash() {
        val uncaught = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
        try {
            val exe = tmp.newFile("chatty.sh").apply { writeText("#!/bin/sh\nwhile true; do echo output; sleep 0.05; done\n"); setExecutable(true) }
            val ls = LocalServer(exe, 1)
            repeat(3) { ls.start(tmp.newFile("m$it.gguf")); Thread.sleep(300); ls.stop() }   // start/stop/restart like switching models
            Thread.sleep(500)
            assertTrue("helper thread crashed: $uncaught", uncaught.isEmpty())
        } finally { Thread.setDefaultUncaughtExceptionHandler(old) }
    }

    @Test fun downloadRetriesAfterConnectionLossAndChecksStorage() {
        val server = MockWebServer().apply { start() }
        val data = gguf(80_000)
        server.enqueue(MockResponse().setBody(Buffer().write(data)).setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY).addHeader("Content-Length", "80000"))
        server.enqueue(MockResponse().setBody(Buffer().write(data)))   // server ignores Range and sends everything again
        val dest = tmp.newFolder("r").resolve("m.gguf")
        ModelDownloader().download(server.url("/m").toString(), dest, retries = 2) { _, _ -> }
        assertArrayEquals(data, dest.readBytes())
        assertThrows(IllegalStateException::class.java) { ModelDownloader().download(server.url("/m").toString(), tmp.newFolder("s").resolve("x.gguf"), expectedBytes = 900_000_000_000_000L) { _, _ -> } }
        server.enqueue(MockResponse().setResponseCode(404))
        val e = runCatching { ModelDownloader().download(server.url("/m").toString(), tmp.newFolder("t").resolve("y.gguf")) { _, _ -> } }.exceptionOrNull()!!
        assertTrue(e.message!!.contains("not found"))
        server.shutdown()
    }
}
