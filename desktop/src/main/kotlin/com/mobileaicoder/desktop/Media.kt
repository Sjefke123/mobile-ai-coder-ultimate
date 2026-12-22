package com.mobileaicoder.desktop

import com.mobileaicoder.providers.*
import com.mobileaicoder.util.Net
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** Text-to-video through Google's official Gemini API (Veo). Starts a job, waits for it, then downloads the MP4. */
class VeoClient(baseUrl: String, private val apiKey: String, private val model: String, private val pollMs: Long = 8_000, private val maxWaitMs: Long = 15 * 60_000) {
    private val root = baseUrl.trimEnd('/').removeSuffix("/openai")
    private val client: OkHttpClient = Net.builder().readTimeout(120, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build()

    private fun call(url: String, body: JsonObject? = null): JsonObject {
        val rb = Request.Builder().url(url).header("x-goog-api-key", apiKey)
        if (body != null) rb.post(body.toString().toRequestBody("application/json".toMediaType()))
        client.newCall(rb.build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            val o = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
            if (!r.isSuccessful) throw ProviderException(o?.get("error")?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull?.take(300) ?: "HTTP ${r.code}", r.code)
            return o ?: throw ProviderException("Unreadable answer from the video service")
        }
    }

    suspend fun generate(prompt: String, onStatus: (String) -> Unit): ByteArray = withContext(Dispatchers.IO) {
        val job = call("$root/models/$model:predictLongRunning", buildJsonObject { putJsonArray("instances") { addJsonObject { put("prompt", prompt) } } })
        val name = job["name"]?.jsonPrimitive?.contentOrNull ?: throw ProviderException("The video service did not start a job")
        val start = System.currentTimeMillis()
        while (true) {
            delay(pollMs)
            val s = call("$root/$name")
            if (s["done"]?.jsonPrimitive?.booleanOrNull == true) {
                s["error"]?.jsonObject?.let { throw ProviderException(it["message"]?.jsonPrimitive?.contentOrNull ?: "The video could not be made") }
                val res = s["response"]?.jsonObject?.get("generateVideoResponse")?.jsonObject
                val uri = res?.get("generatedSamples")?.jsonArray?.firstOrNull()?.jsonObject?.get("video")?.jsonObject?.get("uri")?.jsonPrimitive?.contentOrNull
                    ?: throw ProviderException("No video came back. The service may have refused this description; try other words.")
                onStatus("Downloading the film…")
                return@withContext download(uri)
            }
            val sec = (System.currentTimeMillis() - start) / 1000
            if (sec * 1000 > maxWaitMs) throw ProviderException("The film took too long. Try again later.")
            onStatus("Making the film… ${sec}s (usually 1–5 minutes)")
        }
        @Suppress("UNREACHABLE_CODE") ByteArray(0)
    }

    /** The key only goes to the server it belongs to, also when that server redirects the download elsewhere. */
    private fun download(first: String): ByteArray {
        var url = first.toHttpUrl(); val home = root.toHttpUrl()
        repeat(6) {
            val rb = Request.Builder().url(url)
            if (url.host == home.host && url.port == home.port && url.scheme == home.scheme) rb.header("x-goog-api-key", apiKey)
            client.newCall(rb.build()).execute().use { r ->
                if (r.isRedirect) { url = url.resolve(r.header("Location").orEmpty()) ?: throw ProviderException("Bad download address"); return@repeat }
                if (!r.isSuccessful) throw ProviderException("Film download failed (HTTP ${r.code})", r.code)
                return r.body!!.bytes()
            }
        }
        throw ProviderException("Film download failed (too many redirects)")
    }
}

class MediaJob(val id: String, val type: String, val prompt: String) {
    @Volatile var status = "Starting…"; @Volatile var error: String? = null; @Volatile var file: String? = null; @Volatile var job: Job? = null
    val running get() = error == null && file == null
}

/** The Create tab: photos and films. Results are kept in MobileAICoder/media on the computer. */
class MediaStudio(val dir: File, private val scope: CoroutineScope, private val pollMs: Long = 8_000) {
    val jobs = CopyOnWriteArrayList<MediaJob>()
    fun anyRunning() = jobs.any { it.running }

    companion object {
        fun defaultModel(type: String, kind: ProviderKind) = when {
            type == "video" && kind == ProviderKind.GEMINI -> "veo-3.1-generate-preview"
            type == "image" -> RoleDefaults.imageModel(kind)
            else -> ""
        }
        fun canMake(type: String, kind: ProviderKind) = if (type == "video") kind == ProviderKind.GEMINI else kind in setOf(ProviderKind.OPENAI, ProviderKind.GEMINI, ProviderKind.TOGETHER, ProviderKind.CUSTOM_OPENAI)
        fun extension(type: String, b: ByteArray): String = when {
            type == "video" -> "mp4"
            b.size > 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() -> "jpg"
            b.size > 12 && String(b, 8, 4, Charsets.ISO_8859_1) == "WEBP" -> "webp"
            else -> "png"
        }
    }

    fun start(type: String, a: Account, model: String, prompt: String): MediaJob {
        require(type == "image" || type == "video") { "Unknown type" }
        require(prompt.isNotBlank()) { "Describe what you want to see first" }
        require(canMake(type, a.kind)) { if (type == "video") "Films need a Google Gemini key (Login tab)." else "This login cannot make photos. Use OpenAI or Google Gemini." }
        val m = model.trim().ifBlank { defaultModel(type, a.kind) }
        require(Regex("[A-Za-z0-9._/:-]+").matches(m)) { "Fill in the model name" }
        val j = MediaJob(UUID.randomUUID().toString(), type, prompt.trim()); jobs += j
        while (jobs.size > 30) jobs.removeAt(0)
        j.status = if (type == "video") "Making the film…" else "Making the photo…"
        j.job = scope.launch {
            try {
                val bytes = if (type == "video") VeoClient(a.baseUrl, a.apiKey, m, pollMs).generate(j.prompt) { j.status = it } else ImageClient(a.baseUrl, a.apiKey, m).generate(j.prompt)
                if (bytes.isEmpty()) throw ProviderException("The service sent an empty file")
                dir.mkdirs()
                val slug = j.prompt.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(30).ifBlank { type }
                val f = File(dir, SimpleDateFormat("yyyyMMdd-HHmmssSSS", Locale.US).format(Date()) + "-$slug." + extension(type, bytes))
                f.writeBytes(bytes); j.file = f.name
            } catch (e: CancellationException) { j.error = "Stopped"; throw e }
            catch (e: Exception) { j.error = Net.explain(e.message) }
        }
        return j
    }
    fun stop(id: String) { jobs.firstOrNull { it.id == id }?.job?.cancel() }
    fun files(): List<File> = dir.listFiles()?.filter { it.isFile && type(it.name) != null }?.sortedByDescending { it.name }?.take(200) ?: emptyList()
    fun type(name: String): String? = when (name.substringAfterLast('.').lowercase()) { "png" -> "image/png"; "jpg" -> "image/jpeg"; "webp" -> "image/webp"; "mp4" -> "video/mp4"; else -> null }
    /** Copies a photo or film to the user's Downloads folder; never replaces a file that is already there. */
    fun saveToDownloads(name: String, target: File = downloads()): File {
        val src = file(name); target.mkdirs(); var f = File(target, src.name); var n = 2
        while (f.exists()) f = File(target, "${src.nameWithoutExtension} ($n).${src.extension}").also { n++ }
        return src.copyTo(f)
    }
    private fun downloads(): File {
        val home = File(System.getProperty("user.home"))
        val xdg = if (Os.windows || Os.mac) null else runCatching { ProcessBuilder("xdg-user-dir", "DOWNLOAD").start().inputStream.bufferedReader().readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { File(it) }?.takeIf { it.isDirectory && it != home }
        return xdg ?: File(home, "Downloads")
    }
    /** Only files that are really in the media folder; no paths. */
    fun file(name: String): File { val f = files().firstOrNull { it.name == name }; require(f != null) { "No such file" }; return f }
}
