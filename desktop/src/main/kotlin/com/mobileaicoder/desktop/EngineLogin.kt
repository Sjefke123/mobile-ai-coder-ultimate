package com.mobileaicoder.desktop

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Runs the official tool's own login command inside the app instead of in a terminal window that can disappear.
 * The tool opens its login page in the browser by itself; the app shows the link, passes on a code if the page gives one, and watches for the result.
 */
class EngineLogin(val engineId: String, command: List<String>, private val check: () -> Boolean) {
    @Volatile var url: String? = null; private set
    @Volatile var state = "waiting"; private set        // waiting | ok | failed | cancelled
    @Volatile var message = "Log in on the page in your browser. This screen changes by itself."; private set
    private val out = StringBuffer()
    private val p: Process = ProcessBuilder(command).redirectErrorStream(true).also { it.environment()["NO_COLOR"] = "1"; Engines.setup.addToPath(it.environment()) }.start()

    companion object { fun findUrl(text: String): String? = Regex("https://[^\\s\"'<>\\u001b\\u0007]+(?=\\s)").find(text)?.value }

    init {
        Thread({
            runCatching { val r = p.inputStream.reader(); val b = CharArray(512); while (true) { val n = r.read(b); if (n < 0) break; out.append(b, 0, n); if (url == null) url = findUrl(out.toString()) } }
            val code = p.waitFor()
            if (state == "waiting") {
                if (code == 0 && runCatching(check).getOrDefault(false)) end("ok", "Logged in ✓")
                else end("failed", "Login did not finish. " + (out.toString().lines().lastOrNull { it.isNotBlank() && "http" !in it }?.trim()?.take(200) ?: "Try again."))
            }
        }, "bg-engine-login").apply { isDaemon = true; start() }
        Thread({ if (!p.waitFor(10, TimeUnit.MINUTES)) cancel("The login took too long. Try again.") }, "bg-engine-login-limit").apply { isDaemon = true; start() }
    }
    fun code(text: String) { val c = text.trim(); require(c.isNotEmpty() && c.none { it.isISOControl() }) { "Paste the code first" }; synchronized(this) { if (state == "waiting") message = "Checking the code…" }; p.outputStream.write((c + "\n").toByteArray()); p.outputStream.flush() }
    /** The message first, so nobody can see the end with the text from before it. */
    @Synchronized private fun end(how: String, why: String) { if (state == "waiting") { message = why; state = how } }
    fun cancel(why: String = "Login cancelled.") { end("cancelled", why); p.descendants().forEach { it.destroyForcibly() }; p.destroyForcibly() }
}
