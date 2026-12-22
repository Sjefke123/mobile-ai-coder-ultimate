package com.mobileaicoder.desktop

import com.mobileaicoder.local.LocalModelSpec
import com.mobileaicoder.local.LocalModels
import com.mobileaicoder.local.LocalSettings
import com.mobileaicoder.local.ModelDownloader
import com.mobileaicoder.providers.Account
import com.mobileaicoder.providers.ProviderException
import com.mobileaicoder.providers.ProviderKind
import com.mobileaicoder.util.Net
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Free AI on the computer itself: gets the official llama.cpp program (pinned checksum) and a model with one click, and starts it when a chat needs it. */
class LocalAi(
    private val base: File, private val hf: String = LocalModels.HF_BASE, private val releases: String = "https://github.com/ggml-org/llama.cpp/releases/download",
    sums: String? = null, private val onInstalled: (LocalModelSpec) -> Unit = {},
) {
    val modelsDir = File(base, "models")
    private val engineDir = File(base, "llama")
    private val settingsFile = File(base, "local.json")
    private val history = File(base, "downloads.log")
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    fun settings(): LocalSettings = runCatching { json.decodeFromString(LocalSettings.serializer(), settingsFile.readText()) }.getOrElse {
        LocalSettings(ctx = 8192, threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 12), parallel = if (ram > 12e9) 2 else 1, gpu = true)
    }
    @Synchronized fun saveSettings(ctx: Int, threads: Int, gpu: Boolean) {
        val s = settings().copy(ctx = ctx.coerceIn(1024, 65536), threads = threads.coerceIn(1, Runtime.getRuntime().availableProcessors()), gpu = gpu)
        base.mkdirs(); settingsFile.writeText(json.encodeToString(LocalSettings.serializer(), s)); stop()
    }
    /** Half downloads nobody has touched for two weeks are only taking up space. */
    fun cleanOld(now: Long = System.currentTimeMillis()) { partialFiles().filter { now - it.lastModified() > 14L * 24 * 3600_000 }.forEach { it.delete(); note("Removed an old half download: " + it.name) } }
    private fun note(text: String) { runCatching { history.appendText(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date()) + "  " + text + "\n") } }
    fun history(): List<String> = history.takeIf { it.isFile }?.readLines()?.takeLast(30)?.reversed().orEmpty()

    /** The built-in list plus every .gguf file the user put in the models folder. */
    fun catalog(): List<LocalModelSpec> {
        val known = LocalModels.all.map { it.fileName }.toSet()
        val own = modelsDir.listFiles()?.filter { it.isFile && it.name.endsWith(".gguf", true) && it.name !in known }?.sortedBy { it.name }?.map { f ->
            val mb = (f.length() / 1_000_000).toInt()
            LocalModelSpec("file:" + f.name, f.name.removeSuffix(".gguf"), "", f.name, mb, "Your own", (mb * 1.6 / 1000).toInt().coerceAtLeast(2))
        }.orEmpty()
        return LocalModels.all + own
    }
    fun quantisation(s: LocalModelSpec) = Regex("(?i)(iq\\d[a-z0-9_]*|q\\d[a-z0-9_]*|f16|f32)(?=\\.gguf$)").find(s.fileName)?.value?.uppercase() ?: "?"
    fun partialFiles(): List<File> = modelsDir.listFiles()?.filter { it.name.endsWith(".part") }.orEmpty()

    /** Takes in a model file the user already has. */
    fun import(path: String): String {
        val from = File(path.trim().removeSurrounding("\""))
        require(from.isFile && from.name.endsWith(".gguf", true)) { "Give the full path of a .gguf file" }
        require(LocalModels.looksLikeGguf(from)) { "This file is not a valid GGUF model" }
        modelsDir.mkdirs(); val to = File(modelsDir, from.name)
        require(!to.exists()) { "A model with this name is already there" }
        require(modelsDir.usableSpace > from.length() + 200_000_000) { "Not enough free disk space" }
        val part = File(modelsDir, from.name + ".import"); from.copyTo(part, true); check(part.renameTo(to)) { "Could not save the model" }
        note("Imported " + from.name); return "file:" + from.name
    }

    fun hardware(): Map<String, String> = linkedMapOf(
        "Processor" to (System.getProperty("os.arch") + ", " + Runtime.getRuntime().availableProcessors() + " threads"),
        "Instruction sets" to (runCatching { File("/proc/cpuinfo").readLines().first { it.startsWith("flags") }.split(" ").filter { it in setOf("sse4_2", "avx", "avx2", "avx512f", "fma", "f16c") }.joinToString(" ") }.getOrNull() ?: "picked automatically by the AI program"),
        "Memory (RAM)" to "%.0f GB".format(java.util.Locale.US, ram / 1e9),
        "Graphics" to graphics(),
        "Free disk space" to "%.1f GB".format(java.util.Locale.US, base.usableSpace / 1e9),
    )
    private fun quick(exe: File, arg: String): Pair<Int, String>? = runCatching {
        val out = File.createTempFile("mac", ".txt"); try {
            val pb = ProcessBuilder(exe.path, arg).directory(exe.parentFile).redirectErrorStream(true).redirectOutput(out); windowsPath(pb)
            val p = pb.start(); if (!p.waitFor(15, TimeUnit.SECONDS)) { p.destroyForcibly(); null } else p.exitValue() to out.readText()
        } finally { out.delete() }
    }.getOrNull()
    private fun windowsPath(pb: ProcessBuilder) { if (Os.windows) { val k = pb.environment().keys.firstOrNull { it.equals("PATH", true) } ?: "PATH"; pb.environment()[k] = File(System.getProperty("java.home"), "bin").path + ";" + pb.environment()[k].orEmpty() } }
    private fun graphics(): String {
        val e = exe() ?: return "shown after the first local AI is installed"
        val lines = quick(e, "--list-devices")?.second?.lines()?.dropWhile { "Available devices" !in it }?.drop(1)?.map { it.trim() }?.filter { it.isNotEmpty() && it != "(none)" }.orEmpty()
        return lines.joinToString("; ").ifEmpty { "no usable graphics card found; the processor is used" }
    }
    fun programCheck(): Pair<Boolean, String> {
        val e = exe() ?: return true to "Not downloaded yet (happens with the first model)"
        val r = quick(e, "--version"); return if (r?.first == 0) true to "Starts normally" else false to "It does not start"
    }
    @Synchronized fun removeProgram() { stop(); engineDir.deleteRecursively() }
    private class Busy { @Volatile var text = "Starting…"; @Volatile var error: String? = null; @Volatile var stop = false }
    private class Stopped : RuntimeException()
    private val work = ConcurrentHashMap<String, Busy>()
    private val pkg: Pair<String, String>? = run {
        val arm = System.getProperty("os.arch") in setOf("aarch64", "arm64")
        val want = when { Os.windows -> "win-vulkan-x64.zip"; Os.mac -> if (arm) "macos-arm64.tar.gz" else "macos-x64.tar.gz"; arm -> "none"; else -> "ubuntu-vulkan-x64.tar.gz" }
        (sums ?: LocalAi::class.java.getResourceAsStream("/llama.sums")!!.readBytes().toString(Charsets.UTF_8)).lines().map { it.trim().split(Regex("\\s+")) }.firstOrNull { it.size == 2 && it[1].endsWith(want) }?.let { it[1] to it[0] }
    }
    val supported get() = pkg != null
    val ram: Long = runCatching { (java.lang.management.ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean).totalMemorySize }.getOrDefault(8_000_000_000L)

    private fun fileOf(s: LocalModelSpec) = File(modelsDir, s.fileName)
    fun installed(s: LocalModelSpec) = fileOf(s).isFile
    fun spec(id: String) = catalog().firstOrNull { it.id == id } ?: throw IllegalArgumentException("Unknown model")
    fun isBusy() = work.values.any { it.error == null }
    fun recommended(category: String, memory: Long = ram) = LocalModels.recommended((memory * 0.65).toLong(), category)   // leaves room for other programs, and keeps answers quick without a graphics card

    class Row(val spec: LocalModelSpec, val installed: Boolean, val status: String?, val error: String?, val fits: Boolean, val best: Boolean, val pausedMb: Long)
    fun rows() = catalog().map { s -> val w = work[s.id]; Row(s, installed(s), w?.takeIf { it.error == null }?.text, w?.error, ram / 1e9 >= s.minRamGb, s.repo.isNotEmpty() && s == recommended(s.category), File(fileOf(s).path + ".part").let { if (w == null && it.isFile) it.length() / 1_000_000 else 0L }) }.sortedByDescending { it.best }

    fun install(id: String) {
        val s = spec(id); check(supported) { "There is no local AI for this kind of computer yet." }
        if (work[id]?.error == null && work.containsKey(id)) return
        val b = Busy(); work[id] = b
        Thread({
            try {
                program { b.text = it; if (b.stop) throw Stopped() }
                if (!installed(s)) {
                    b.text = "Looking for the model…"
                    var since = System.currentTimeMillis(); var from = -1L; var speed = ""
                    ModelDownloader().download(LocalModels.resolveUrl(s, base = hf), fileOf(s), s.sizeMb * 1_000_000L, retries = 5) { done, total ->
                        if (b.stop) throw Stopped()
                        val now = System.currentTimeMillis(); if (from < 0) from = done
                        if (now - since >= 1000) { speed = " · %.1f MB/s".format(java.util.Locale.US, (done - from) / 1000.0 / (now - since)); since = now; from = done }
                        b.text = (if (total > 0) "Downloading… ${done * 100 / total}% of ${"%.1f".format(java.util.Locale.US, total / 1e9)} GB" else "Downloading… ${done / 1_000_000} MB") + speed
                    }
                }
                work.remove(id); note("Downloaded " + s.label); onInstalled(s)
            } catch (e: Stopped) { work.remove(id); note("Paused " + s.label) }   // the part that is already here is kept, so a next try goes on from there
            catch (e: Exception) { note("Failed " + s.label); AppLog.add("Model download: ${e.message}"); b.error = Net.explain(e.message).replace("The phone", "The computer").replace("Tap again", "Click Download again").replace("tap again", "click Download again") }
        }, "bg-local-ai").apply { isDaemon = true; start() }
    }
    fun cancel(id: String) { work[id]?.let { if (it.error != null) work.remove(id) else it.stop = true } }
    @Synchronized fun remove(id: String) { val s = spec(id); if (running == id) stop(); fileOf(s).delete(); File(fileOf(s).path + ".part").delete(); work.remove(id) }

    // ---- the program ----
    private fun exe(): File? = pkg?.let { (p, _) -> File(engineDir, p.substringBefore('/')).walkTopDown().maxDepth(3).firstOrNull { it.isFile && it.name == if (Os.windows) "llama-server.exe" else "llama-server" } }
    @Synchronized private fun program(status: (String) -> Unit): File {
        exe()?.let { return it }
        val (path, want) = pkg ?: throw IllegalStateException("There is no local AI for this kind of computer yet.")
        val tag = path.substringBefore('/'); val name = path.substringAfter('/'); engineDir.mkdirs()
        val tmp = File(engineDir, "$tag.tmp").also { it.deleteRecursively(); it.mkdirs() }
        try {
            val f = File(tmp, name); val md = MessageDigest.getInstance("SHA-256")
            Net.builder().readTimeout(60, TimeUnit.SECONDS).build().newCall(Request.Builder().url("$releases/$path").build()).execute().use { r ->
                check(r.isSuccessful) { "Could not get the AI program (HTTP ${r.code}). Try again." }
                val total = r.body!!.contentLength(); var done = 0L; val buf = ByteArray(1 shl 16)
                f.outputStream().use { o -> r.body!!.byteStream().use { i -> while (true) { val n = i.read(buf); if (n < 0) break; o.write(buf, 0, n); md.update(buf, 0, n); done += n; if (total > 0) status("Getting the AI program… ${done * 100 / total}%") } } }
            }
            check(md.digest().joinToString("") { "%02x".format(it) } == want) { "The download was damaged. Try again." }
            val un = File(tmp, "un").also { it.mkdirs() }
            if (name.endsWith(".zip")) ToolSetup(tmp).unzip(f, un)
            else { val p = ProcessBuilder("tar", "-xzf", f.path, "-C", un.path).redirectErrorStream(true).start(); val o = p.inputStream.bufferedReader().readText(); check(p.waitFor() == 0) { "Could not unpack: ${o.take(200)}" } }
            val to = File(engineDir, tag); to.deleteRecursively(); check(un.renameTo(to)) { "Could not save the AI program" }
        } finally { tmp.deleteRecursively() }
        return exe() ?: throw IllegalStateException("The AI program was unpacked but cannot be found")
    }

    // ---- running ----
    private var proc: Process? = null
    @Volatile private var running: String? = null
    private var port = 0
    private val key = DServer.newToken()   // other programs and websites cannot use the model
    private val tail = ArrayDeque<String>()
    private val probe = OkHttpClient.Builder().callTimeout(2, TimeUnit.SECONDS).build()
    init { Runtime.getRuntime().addShutdownHook(Thread { proc?.destroyForcibly() }) }

    private fun launch(exe: File, model: File, gpu: Boolean): String? {
        port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val args = settings().copy(gpu = gpu).serverArgs(model, port) + if (gpu) emptyList() else listOf("--device", "none")
        val pb = ProcessBuilder(listOf(exe.path) + args).directory(exe.parentFile).redirectErrorStream(true)
        pb.environment()["LLAMA_API_KEY"] = key
        windowsPath(pb)   // the Microsoft C++ files it needs come with our Java
        synchronized(tail) { tail.clear() }
        val p = pb.start(); proc = p; p.outputStream.close()
        val reader = Thread({ runCatching { p.inputStream.bufferedReader().forEachLine { l -> synchronized(tail) { tail.addLast(l); if (tail.size > 40) tail.removeFirst() } } } }, "bg-local-log").apply { isDaemon = true; start() }
        val end = System.currentTimeMillis() + 240_000
        while (System.currentTimeMillis() < end) {
            if (!p.isAlive) { reader.join(1000); return synchronized(tail) { tail.joinToString("\n") }.takeLast(400).ifBlank { "stopped (code ${p.exitValue()})" } }
            if (runCatching { probe.newCall(Request.Builder().url("http://127.0.0.1:$port/health").build()).execute().use { it.code == 200 } }.getOrDefault(false)) return null
            Thread.sleep(300)
        }
        p.destroyForcibly(); return "it took too long to start"
    }

    /** Makes sure this model runs (one at a time) and returns the account with its real address. */
    @Synchronized fun ready(a: Account): Account {
        val s = catalog().firstOrNull { it.id == a.model } ?: throw ProviderException("This model no longer exists. Choose another one in the Login tab.")
        if (!installed(s)) throw ProviderException("${s.label} is not on this computer. Download it in the Login tab.")
        if (running != s.id || proc?.isAlive != true) {
            stop()
            val exe = try { program {} } catch (e: Exception) { throw ProviderException(Net.explain(e.message)) }
            val first = if (settings().gpu) launch(exe, fileOf(s), gpu = true) else "off"   // graphics card if wanted…
            val err = if (first == null) null else launch(exe, fileOf(s), gpu = false)   // …otherwise, or when that fails, the processor
            if (err != null) { stop(); throw ProviderException("The AI on this computer could not start: $err") }
            running = s.id
        }
        return a.copy(baseUrl = "http://127.0.0.1:$port/v1", apiKey = key)
    }
    @Synchronized fun stop() { proc?.let { p -> p.destroy(); if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly() }; proc = null; running = null }

    fun account(s: LocalModelSpec) = Account("", "On this computer · ${s.label}", ProviderKind.LOCAL_PHONE, "", s.id, "")
}
