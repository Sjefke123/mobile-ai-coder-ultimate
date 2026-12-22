package com.mobileaicoder.local

import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.concurrent.TimeUnit

data class LocalModelSpec(val id: String, val label: String, val repo: String, val fileName: String, val sizeMb: Int, val category: String = "Code", val minRamGb: Int = 4)

object LocalModels {
    const val PORT = 8080
    const val BASE_URL = "http://127.0.0.1:$PORT/v1"
    const val HF_BASE = "https://huggingface.co"

    val all = listOf(
        LocalModelSpec("q05", "Qwen2.5-Coder 0.5B (tiny)", "Qwen/Qwen2.5-Coder-0.5B-Instruct-GGUF", "qwen2.5-coder-0.5b-instruct-q4_k_m.gguf", 400, "Code", 3),
        LocalModelSpec("q15", "Qwen2.5-Coder 1.5B", "Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF", "qwen2.5-coder-1.5b-instruct-q4_k_m.gguf", 1000, "Code", 5),
        LocalModelSpec("q3", "Qwen2.5-Coder 3B", "Qwen/Qwen2.5-Coder-3B-Instruct-GGUF", "qwen2.5-coder-3b-instruct-q4_k_m.gguf", 2000, "Code", 8),
        LocalModelSpec("c15", "Qwen2.5 1.5B (chat)", "Qwen/Qwen2.5-1.5B-Instruct-GGUF", "qwen2.5-1.5b-instruct-q4_k_m.gguf", 1000, "Chat", 5),
        LocalModelSpec("c3", "Qwen2.5 3B (chat)", "Qwen/Qwen2.5-3B-Instruct-GGUF", "qwen2.5-3b-instruct-q4_k_m.gguf", 2000, "Chat", 8),
        LocalModelSpec("l1", "Llama 3.2 1B (chat)", "bartowski/Llama-3.2-1B-Instruct-GGUF", "Llama-3.2-1B-Instruct-Q4_K_M.gguf", 800, "Chat", 4),
        LocalModelSpec("l3", "Llama 3.2 3B (chat)", "bartowski/Llama-3.2-3B-Instruct-GGUF", "Llama-3.2-3B-Instruct-Q4_K_M.gguf", 2000, "Chat", 8),
        LocalModelSpec("c7", "Qwen2.5 7B (chat, best answers)", "bartowski/Qwen2.5-7B-Instruct-GGUF", "Qwen2.5-7B-Instruct-Q4_K_M.gguf", 4700, "Chat", 12),
        LocalModelSpec("q7", "Qwen2.5-Coder 7B (best code)", "bartowski/Qwen2.5-Coder-7B-Instruct-GGUF", "Qwen2.5-Coder-7B-Instruct-Q4_K_M.gguf", 4700, "Code", 12),
    )

    /** The biggest model of the category that fits this phone's RAM (7B needs 12 GB, 3B 8 GB, 1.5B 5 GB). Bigger = fewer mistakes. */
    fun recommended(totalRamBytes: Long, category: String = "Code"): LocalModelSpec {
        val gb = totalRamBytes / 1_000_000_000.0
        val pool = all.filter { it.category == category }
        return pool.filter { gb >= it.minRamGb }.maxByOrNull { it.sizeMb } ?: pool.minBy { it.sizeMb }
    }

    /**
     * Asks Hugging Face which files the repo has and picks the single-file Q4_K_M quantisation, so a renamed file does not
     * break the download. Falls back to the expected name if the lookup fails.
     */
    fun resolveUrl(spec: LocalModelSpec, client: OkHttpClient = com.mobileaicoder.util.Net.client(), base: String = HF_BASE): String {
        val name = try {
            client.newCall(Request.Builder().url("$base/api/models/${spec.repo}").build()).execute().use { r ->
                val files = kotlinx.serialization.json.Json.parseToJsonElement(r.body!!.string()).jsonObject["siblings"]!!.jsonArray
                    .map { it.jsonObject["rfilename"]!!.jsonPrimitive.content }
                files.firstOrNull { it.endsWith(".gguf", true) && it.contains("q4_k_m", true) && !Regex("-\\d{5}-of-\\d{5}").containsMatchIn(it) } ?: spec.fileName
            }
        } catch (e: Exception) { spec.fileName }
        return "$base/${spec.repo}/resolve/main/$name"
    }

    fun looksLikeGguf(f: File): Boolean = f.isFile && f.length() > 4 && f.inputStream().use { i -> ByteArray(4).also { i.read(it) }.decodeToString() == "GGUF" }
}

/** Resumable model download (HTTP Range) with automatic retries. Writes to `<dest>.part` and renames when complete and valid. */
class ModelDownloader(private val client: OkHttpClient = com.mobileaicoder.util.Net.builder().readTimeout(60, TimeUnit.SECONDS).build()) {
    /** [expectedBytes] (optional) is used to check free storage first. [retries] = extra attempts after a lost connection. */
    fun download(url: String, dest: File, expectedBytes: Long = 0, retries: Int = 0, onProgress: (done: Long, total: Long) -> Unit) {
        dest.parentFile?.mkdirs()
        val part = File(dest.path + ".part")
        if (expectedBytes > 0) {
            val need = expectedBytes - (if (part.exists()) part.length() else 0L)
            val free = dest.parentFile?.usableSpace ?: Long.MAX_VALUE
            if (free < need + 50_000_000L) throw IllegalStateException("Not enough free storage: this model needs about %.1f GB more, only %.1f GB is free. Delete files or a smaller model first.".format(need / 1e9, free / 1e9))
        }
        var attempt = 0
        while (true) {
            try { attemptOnce(url, part, onProgress); break }
            catch (e: java.io.IOException) { if (attempt++ >= retries) throw IllegalStateException("Connection problem: ${e.message ?: e.javaClass.simpleName}. Tap again to resume where it stopped.") ; Thread.sleep(1500L * attempt) }
            catch (e: IllegalStateException) { if (e.message?.startsWith("Connection lost") == true && attempt++ < retries) Thread.sleep(1500L * attempt) else throw e }
        }
        if (!LocalModels.looksLikeGguf(part)) { part.delete(); throw IllegalStateException("Downloaded file is not a valid model") }
        dest.delete(); part.renameTo(dest)
    }

    private fun attemptOnce(url: String, part: File, onProgress: (Long, Long) -> Unit) {
        val have = if (part.exists()) part.length() else 0L
        val req = Request.Builder().url(url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        client.newCall(req).execute().use { r ->
            if (r.code == 416) { part.delete(); throw IllegalStateException("The partial download was stale and has been cleared. Tap again.") }
            if (!r.isSuccessful) throw IllegalStateException(when (r.code) {
                401, 403 -> "Hugging Face refused the download (HTTP ${r.code}). The model may need a login; choose another model or import a .gguf file."
                404 -> "The model file was not found (HTTP 404). Its name on Hugging Face may have changed; choose another model."
                429 -> "Hugging Face asks to slow down (HTTP 429). Wait a minute and tap again."
                else -> "Download failed (HTTP ${r.code})"
            })
            val resumed = r.code == 206
            val body = r.body!!
            val total = (if (resumed) have else 0L) + body.contentLength()
            var done = if (resumed) have else 0L
            java.io.FileOutputStream(part, resumed).use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(128 * 1024)
                    while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); done += n; onProgress(done, total) }
                }
            }
            if (total > 0 && done < total) throw IllegalStateException("Connection lost at ${done * 100 / total}% — tap again to resume")
        }
    }
}

/** Runs the bundled llama-server binary as a child process on 127.0.0.1 (OpenAI-compatible, supports tool calls with --jinja). */
class LocalServer(private val exe: File, private val port: Int = LocalModels.PORT, private val client: OkHttpClient = OkHttpClient.Builder().callTimeout(2, TimeUnit.SECONDS).build()) {
    private var proc: Process? = null
    private var reader: Thread? = null
    private val tail = ArrayDeque<String>()

    val available: Boolean get() = exe.isFile

    fun isHealthy(): Boolean = try {
        client.newCall(Request.Builder().url("http://127.0.0.1:$port/health").build()).execute().use { it.code == 200 }
    } catch (e: Exception) { false }

    @Synchronized fun start(model: File, settings: LocalSettings = LocalSettings(), binary: File = exe) {
        stop()
        require(binary.isFile) { "On-device models are not supported on this phone's CPU type" }
        tail.clear()
        val p = ProcessBuilder(listOf(binary.path) + settings.serverArgs(model, port))
            .redirectErrorStream(true).start()
        proc = p
        reader = com.mobileaicoder.util.daemon("llama-log") { p.inputStream.bufferedReader().forEachLine { l -> synchronized(tail) { tail.addLast(l); if (tail.size > 40) tail.removeFirst() } } }
    }

    /** Waits until the model is loaded. Returns null when ready, otherwise an error message. */
    fun waitHealthy(timeoutMs: Long = 180_000): String? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (isHealthy()) return null
            val p = proc
            if (p == null || !p.isAlive) { reader?.join(2000); return "The model could not start (exit ${p?.let { runCatching { it.exitValue() }.getOrNull() }}).\n" + logTail().takeLast(400) }
            Thread.sleep(500)
        }
        return "The model took too long to load. Close other apps and try again."
    }

    fun logTail(): String = synchronized(tail) { tail.joinToString("\n") }
    @Synchronized fun stop() { proc?.let { p -> p.destroy(); runCatching { if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly() } }; proc = null }
}
