package com.mobileaicoder

import com.mobileaicoder.update.UpdateInfo
import com.mobileaicoder.update.Updater
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest

class UpdaterTest {
    @get:Rule val tmp = TemporaryFolder()
    private val manifest = """{"versionCode":5,"versionName":"0.5.0","apkUrl":"https://github.com/Sjefke123/mobile-ai-coder-ultimate/raw/main/releases/x.apk","sha256":"ABC","notes":"n"}"""

    @Test fun checkOnlyReportsNewer() {
        val server = MockWebServer().apply { start() }
        repeat(2) { server.enqueue(MockResponse().setBody(manifest)) }
        val url = server.url("/latest.json").toString()
        assertEquals("0.5.0", Updater.check(4, manifestUrl = url)!!.versionName)
        assertNull(Updater.check(5, manifestUrl = url))
        server.shutdown()
    }

    @Test fun downloadVerifiesChecksum() {
        val server = MockWebServer().apply { start() }
        val bytes = ByteArray(200_000) { (it % 251).toByte() }
        val good = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        val url = server.url("/a.apk").toString()
        val dest = tmp.newFile("ok.apk"); var last = 0
        Updater.download(UpdateInfo(5, "0.5.0", url, good, ""), dest, trustCheck = { true }) { last = it }
        assertEquals(bytes.size.toLong(), dest.length()); assertEquals(100, last)
        val bad = tmp.newFile("bad.apk")
        assertThrows(IllegalStateException::class.java) { Updater.download(UpdateInfo(5, "0.5.0", url, "00", ""), bad, trustCheck = { true }) }
        assertFalse(bad.exists())
        server.shutdown()
    }

    @Test fun onlyOwnRepoIsTrusted() {
        assertTrue(Updater.trusted("https://github.com/Sjefke123/mobile-ai-coder-ultimate/raw/main/releases/a.apk"))
        assertFalse(Updater.trusted("https://evil.example.com/a.apk"))
        assertFalse(Updater.trusted("https://github.com/Sjefke123/other/raw/main/a.apk"))
        assertThrows(IllegalArgumentException::class.java) { Updater.download(UpdateInfo(5, "x", "https://evil.example.com/a.apk", "00", ""), tmp.newFile("e.apk")) }
    }
}
