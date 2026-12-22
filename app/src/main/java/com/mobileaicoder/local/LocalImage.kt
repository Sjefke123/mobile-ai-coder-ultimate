package com.mobileaicoder.local

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/** A picture-making model that runs on the phone (stable-diffusion.cpp, GGUF). */
data class ImageModelSpec(
    val id: String, val label: String, val repo: String, val pattern: String, val fileName: String,
    val sizeMb: Int, val minRamGb: Int, val steps: Int, val cfg: Double, val sampler: String, val hint: String,
)

object LocalImageModels {
    val all = listOf(
        ImageModelSpec("sdturbo", "SD-Turbo — fast", "Green-Sky/SD-Turbo-GGUF", "q8_0", "sd_turbo-f16-q8_0.gguf", 1500, 6, 4, 1.0, "euler_a", "Makes a 512×512 picture in 4 steps: usually 10–60 seconds on a fast phone."),
        ImageModelSpec("sd15", "Stable Diffusion 1.5 — more detail", "second-state/stable-diffusion-v1-5-GGUF", "q8_0", "stable-diffusion-v1-5-pruned-emaonly-Q8_0.gguf", 1800, 6, 20, 7.0, "euler_a", "20 steps: better detail but 2–6 minutes per picture on a phone."),
    )

    fun recommended(totalRamBytes: Long): ImageModelSpec = if (totalRamBytes / 1e9 >= 6) all[0] else all[0]

    /** Command-line arguments for the bundled `sd-cli` (names verified against its source: native/SD_SUPPORTED_FLAGS.txt). */
    fun args(model: File, prompt: String, out: File, spec: ImageModelSpec, threads: Int, seed: Long = -1): List<String> = listOf(
        "-m", model.path, "-p", prompt, "-o", out.path, "-W", "512", "-H", "512", "--steps", spec.steps.toString(), "--cfg-scale", spec.cfg.toString(),
        "--sampling-method", spec.sampler, "-t", threads.toString(), "--vae-tiling", "-s", seed.toString(),
    )

    /** Picks the right GGUF file of the repo at download time, so a renamed file does not break the download. */
    fun resolveUrl(spec: ImageModelSpec, client: OkHttpClient = com.mobileaicoder.util.Net.client(), base: String = LocalModels.HF_BASE): String {
        val name = try {
            client.newCall(Request.Builder().url("$base/api/models/${spec.repo}").build()).execute().use { r ->
                val files = kotlinx.serialization.json.Json.parseToJsonElement(r.body!!.string()).jsonObject["siblings"]!!.jsonArray.map { it.jsonObject["rfilename"]!!.jsonPrimitive.content }
                files.firstOrNull { it.endsWith(".gguf", true) && it.contains(spec.pattern, true) } ?: files.firstOrNull { it.endsWith(".gguf", true) } ?: spec.fileName
            }
        } catch (e: Exception) { spec.fileName }
        return "$base/${spec.repo}/resolve/main/$name"
    }
}

/** Runs the bundled stable-diffusion.cpp binary to make one picture. */
class LocalImageRunner(private val exe: File) {
    @Volatile private var proc: Process? = null
    val available: Boolean get() = exe.isFile

    fun cancel() { proc?.destroyForcibly() }

    /** Blocking: returns the PNG bytes. [onLog] receives progress lines such as "|==>  | 2/4". */
    fun generate(model: File, prompt: String, spec: ImageModelSpec, threads: Int, workDir: File, timeoutSec: Long = 1200, onLog: (String) -> Unit = {}): ByteArray {
        require(exe.isFile) { "Local picture AI is not supported on this phone's processor" }
        require(prompt.isNotBlank()) { "Describe the picture first" }
        val out = File(workDir, "local-image.png").also { it.parentFile?.mkdirs(); it.delete() }
        val tail = ArrayDeque<String>()
        val p = ProcessBuilder(listOf(exe.path) + LocalImageModels.args(model, prompt, out, spec, threads)).redirectErrorStream(true).start()
        proc = p
        val reader = com.mobileaicoder.util.daemon("sd-log") {
            p.inputStream.bufferedReader().forEachLine { l -> synchronized(tail) { tail.addLast(l); if (tail.size > 30) tail.removeFirst() }; if (l.isNotBlank()) onLog(l.trim().takeLast(80)) }
        }
        val done = p.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!done) { p.destroyForcibly(); throw IllegalStateException("The picture took too long (over ${timeoutSec / 60} minutes). Try the faster model.") }
        reader.join(2000); proc = null
        if (p.exitValue() != 0 || !out.isFile || out.length() < 100) {
            val log = synchronized(tail) { tail.joinToString("\n") }.takeLast(400)
            throw IllegalStateException("The picture could not be made (exit ${p.exitValue()}).\n$log")
        }
        return out.readBytes()
    }
}
