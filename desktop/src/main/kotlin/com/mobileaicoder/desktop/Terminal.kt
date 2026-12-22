package com.mobileaicoder.desktop

import java.io.File

/** A shell that stays open in a project folder: cd, variables and programs that ask questions keep working between commands. */
class Terminal(dir: File) {
    private val buffer = StringBuilder()
    private var dropped = 0L
    private val process: Process = ProcessBuilder(if (Os.windows) listOf("cmd.exe", "/Q", "/K", "chcp 65001>nul") else listOf(if (File("/bin/bash").exists()) "/bin/bash" else "/bin/sh"))
        .directory(dir).redirectErrorStream(true).also { it.environment()["TERM"] = "dumb"; it.environment()["NO_COLOR"] = "1"; it.environment()["PYTHONUNBUFFERED"] = "1"; Engines.setup.addToPath(it.environment()) }.start()
    private val ansi = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]|\u001B\\][^\u0007]*\u0007|\r")

    init {
        Thread({
            runCatching {
                val r = process.inputStream.reader(Charsets.UTF_8); val chunk = CharArray(4096)
                while (true) { val n = r.read(chunk); if (n < 0) break; add(String(chunk, 0, n).replace(ansi, "")) }
            }
        }, "bg-terminal").apply { isDaemon = true; start() }
    }
    @Synchronized private fun add(text: String) { buffer.append(text); if (buffer.length > 200_000) { val cut = buffer.length - 150_000; buffer.delete(0, cut); dropped += cut } }
    val alive get() = process.isAlive
    fun send(line: String) { check(alive) { "The terminal is closed. Start it again." }; process.outputStream.apply { write((line + if (Os.windows) "\r\n" else "\n").toByteArray()); flush() } }
    /** The text after position [from], and the position to ask for next time. */
    @Synchronized fun read(from: Long): Pair<String, Long> { val start = (from - dropped).coerceIn(0, buffer.length.toLong()).toInt(); return buffer.substring(start) to dropped + buffer.length }
    fun close() { process.descendants().forEach { it.destroyForcibly() }; process.destroyForcibly() }
}
