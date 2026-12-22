package com.mobileaicoder.desktop

import com.mobileaicoder.util.Net
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/** Gets Node.js by itself when the computer has none (or an old one). Everything stays in the app's own folder: no admin rights, nothing else changes. */
class ToolSetup(private val base: File = File(System.getProperty("user.home"), ".mobileaicoder"), private val dist: String = "https://nodejs.org/dist/latest-v22.x") {
    val nodeDir = File(base, "node")
    val toolsDir = File(base, "tools")
    private fun bin(d: File) = if (Os.windows) d else File(d, "bin")
    fun binDirs() = listOf(bin(toolsDir), bin(nodeDir))
    /** Lets a started program find Node.js: ours first, then the normal PATH, then the usual places (apps started from a menu often get a very short PATH). */
    fun addToPath(env: MutableMap<String, String>) {
        val key = env.keys.firstOrNull { it.equals("PATH", true) } ?: "PATH"
        val own = binDirs().filter { it.isDirectory }.map { it.path }
        val usual = if (Os.windows) emptyList() else listOf("/usr/local/bin", "/opt/homebrew/bin").filter { File(it).isDirectory }
        env[key] = (own + env[key].orEmpty().split(File.pathSeparator).filter { it.isNotBlank() } + usual).distinct().joinToString(File.pathSeparator)
    }

    companion object {
        fun platform(os: String = Os.name, arch: String = System.getProperty("os.arch")): String {
            val a = if (arch in setOf("aarch64", "arm64")) "arm64" else "x64"
            return when { os.contains("win") -> "win-$a.zip"; os.contains("mac") -> "darwin-$a.tar.gz"; else -> "linux-$a.tar.gz" }
        }
        /** Line of SHASUMS256.txt for this computer → (checksum, file name). */
        fun pick(sums: String, platform: String): Pair<String, String>? = sums.lineSequence().map { it.trim().split(Regex("\\s+")) }
            .firstOrNull { it.size == 2 && Regex("node-v[0-9.]+-" + Regex.escape(platform)).matches(it[1]) && it[0].length == 64 }?.let { it[0] to it[1] }
        fun major(version: String?) = version?.trim()?.removePrefix("v")?.substringBefore('.')?.toIntOrNull() ?: 0
    }

    private fun run(cmd: List<String>): Pair<Int, String> {
        val p = ProcessBuilder(cmd).redirectErrorStream(true).also { addToPath(it.environment()) }.start(); p.outputStream.close()
        val t = p.inputStream.bufferedReader().readText(); return p.waitFor() to t
    }

    /** A working npm: the computer's own if Node.js is new enough, otherwise ours (downloaded once, checksum verified). */
    @Synchronized fun npm(systemDirs: List<File>, status: (String) -> Unit): File {
        Engines.find("npm", listOf(bin(nodeDir)))?.let { return it }
        val node = Engines.find("node", systemDirs); val sys = Engines.find("npm", systemDirs)
        if (node != null && sys != null && major(runCatching { run(listOf(node.path, "--version")).second }.getOrNull()) >= 20) return sys
        status("Getting Node.js…")
        val client = Net.builder().readTimeout(120, TimeUnit.SECONDS).build()
        fun open(name: String) = client.newCall(Request.Builder().url("$dist/$name").build()).execute()
        val sums = open("SHASUMS256.txt").use { r -> check(r.isSuccessful) { "Could not reach nodejs.org (HTTP ${r.code})" }; r.body!!.string() }
        val (want, name) = pick(sums, platform()) ?: throw IllegalStateException("There is no Node.js for this computer")
        val tmp = File(base, "node-download").also { it.deleteRecursively(); it.mkdirs() }
        try {
            val f = File(tmp, name); val md = MessageDigest.getInstance("SHA-256")
            open(name).use { r ->
                check(r.isSuccessful) { "Node.js download failed (HTTP ${r.code})" }
                val total = r.body!!.contentLength(); var done = 0L; val buf = ByteArray(1 shl 16)
                f.outputStream().use { out -> r.body!!.byteStream().use { i -> while (true) { val n = i.read(buf); if (n < 0) break; out.write(buf, 0, n); md.update(buf, 0, n); done += n; if (total > 0) status("Getting Node.js… ${done * 100 / total}%") } } }
            }
            check(md.digest().joinToString("") { "%02x".format(it) } == want) { "The Node.js download was damaged. Try again." }
            status("Unpacking Node.js…")
            val un = File(tmp, "un").also { it.mkdirs() }
            if (name.endsWith(".zip")) unzip(f, un) else { val (c, o) = run(listOf("tar", "-xzf", f.path, "-C", un.path)); check(c == 0) { "Could not unpack Node.js: ${o.take(200)}" } }
            val inner = un.listFiles()?.singleOrNull { it.isDirectory } ?: throw IllegalStateException("Unexpected Node.js package")
            nodeDir.deleteRecursively(); check(inner.renameTo(nodeDir)) { "Could not save Node.js in ${nodeDir.path}" }
        } finally { tmp.deleteRecursively() }
        return Engines.find("npm", listOf(bin(nodeDir))) ?: throw IllegalStateException("Node.js was unpacked but npm is missing")
    }

    fun unzip(zip: File, to: File) = ZipInputStream(zip.inputStream().buffered()).use { z ->
        while (true) {
            val e = z.nextEntry ?: break; val f = File(to, e.name)
            require(f.canonicalPath.startsWith(to.canonicalPath + File.separator)) { "Bad path in package" }
            if (e.isDirectory) f.mkdirs() else { f.parentFile.mkdirs(); f.outputStream().use { z.copyTo(it) } }
        }
    }

    fun install(e: Engine, systemDirs: List<File>, status: (String) -> Unit) {
        val npm = npm(systemDirs, status); status("Installing ${e.label}…"); toolsDir.mkdirs()
        val (c, out) = run(Engines.launch(npm, listOf("install", "-g", "--prefix", toolsDir.path, "--no-audit", "--no-fund", e.npmPackage)))
        check(c == 0) { out.lines().filter { it.isNotBlank() }.takeLast(4).joinToString("\n").take(500) }
        check(Engines.find(e.command, binDirs()) != null) { "${e.label} was installed but cannot be found" }
    }
}
