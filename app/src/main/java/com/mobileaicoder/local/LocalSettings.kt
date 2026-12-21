package com.mobileaicoder.local

import kotlinx.serialization.Serializable
import java.io.File

/** User-tunable settings for the on-device model. Defaults suit a mid-range phone. */
@Serializable
data class LocalSettings(
    val ctx: Int = 8192,            // tokens of context per chat
    val threads: Int = 4,
    val batch: Int = 512,
    val parallel: Int = 2,          // how many chats the model can serve at the same time
    val mlock: Boolean = false,     // pin the model in RAM (faster, uses more RAM, can be killed by Android)
    val flashAttn: Boolean = false,
    val kvQuant: Boolean = false,   // 8-bit KV cache: about half the context memory
    val gpu: Boolean = false,       // Vulkan GPU offload (experimental, falls back to CPU)
    val keepRunning: Boolean = false, // keep the model loaded in the background
) {
    fun serverArgs(model: File, port: Int): List<String> = buildList {
        addAll(listOf("-m", model.path, "--host", "127.0.0.1", "--port", port.toString(), "-c", (ctx * parallel).toString(),
            "-t", threads.toString(), "-b", batch.toString(), "-np", parallel.toString(), "--jinja", "--no-webui"))
        if (mlock) addAll(listOf("-lm", "mmap+mlock"))   // newer llama.cpp replaced --mlock by --load-mode
        if (flashAttn || kvQuant) addAll(listOf("-fa", "on"))
        if (kvQuant) addAll(listOf("-ctk", "q8_0", "-ctv", "q8_0"))
        if (gpu) addAll(listOf("-ngl", "99"))
    }

    /** Rough RAM need in MB: model file + KV cache for all slots + overhead. */
    fun estimateRamMb(modelMb: Int): Int = modelMb + ctx * parallel / 1024 * (if (kvQuant) 20 else 40) + 250

    companion object {
        fun low(cores: Int) = LocalSettings(ctx = 4096, threads = (cores / 2).coerceAtLeast(2), batch = 256, parallel = 1, kvQuant = true, flashAttn = true)
        fun balanced(cores: Int) = LocalSettings(threads = (cores / 2).coerceIn(2, 4))
        fun fast(cores: Int) = LocalSettings(threads = (cores - 2).coerceIn(2, 6), batch = 1024, mlock = true, flashAttn = true)
    }
}

/** Chooses which bundled llama-server binary fits this phone. */
object NativeBins {
    fun hasDotprod(cpuinfo: String) = cpuinfo.lineSequence().any { it.startsWith("Features") && " asimddp" in it }
    fun cpuInfo(): String = runCatching { File("/proc/cpuinfo").readText() }.getOrDefault("")

    /** Returns the binary and a label. GPU falls back to CPU when the Vulkan binary is missing. */
    fun choose(dir: File, gpu: Boolean, cpuinfo: String = cpuInfo()): Pair<File, String> {
        val vk = File(dir, "libllamaserver_vk.so"); val fast = File(dir, "libllamaserver.so"); val base = File(dir, "libllamaserver_base.so")
        if (gpu && vk.isFile) return vk to "GPU (Vulkan)"
        return if (hasDotprod(cpuinfo) && fast.isFile) fast to "CPU (fast)" else if (base.isFile) base to "CPU (compatible)" else fast to "CPU"
    }
}
