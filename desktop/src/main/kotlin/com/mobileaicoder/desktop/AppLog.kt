package com.mobileaicoder.desktop

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Error log on this computer only. Keys and tokens are blanked before anything is written. Nothing is sent anywhere. */
object AppLog {
    @Volatile var file: File? = null
    private val secrets = Regex("(sk-[A-Za-z0-9_\\-]{8,}|AIza[0-9A-Za-z_\\-]{20,}|gsk_[A-Za-z0-9]{20,}|xai-[A-Za-z0-9]{20,}|(?i:bearer)\\s+\\S+|[?&](t|key|token|code)=[^\\s&]+)")
    fun clean(text: String) = secrets.replace(text, "[hidden]")
    @Synchronized fun add(text: String) {
        val f = file ?: return
        runCatching {
            if (f.length() > 1_000_000) f.writeText(f.readText().takeLast(300_000))
            f.appendText(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()) + "  " + clean(text).take(2000) + "\n")
        }
    }
    fun tail(lines: Int = 100) = file?.takeIf { it.isFile }?.readLines()?.takeLast(lines).orEmpty()
}

/** How long each part of starting took, shown in Diagnostics. */
object Startup {
    private val begin = runCatching { java.lang.management.ManagementFactory.getRuntimeMXBean().startTime }.getOrDefault(System.currentTimeMillis())
    private val steps = LinkedHashMap<String, Long>()
    @Synchronized fun mark(name: String) { if (name !in steps) steps[name] = System.currentTimeMillis() - begin }
    @Synchronized fun report(): List<Pair<String, Long>> = steps.toList()
}
