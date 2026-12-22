package com.mobileaicoder.desktop

import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object Os {
    val name: String = System.getProperty("os.name").orEmpty().lowercase()
    val windows get() = name.contains("win")
    val mac get() = name.contains("mac")
}

/** Opens things with the operating system itself (no AWT needed, so it also works on minimal Linux systems). */
object Launcher {
    private fun run(vararg cmd: String) = runCatching { ProcessBuilder(*cmd).redirectErrorStream(true).start(); true }.getOrDefault(false)

    /** The app in its own window (Edge/Chrome app mode, no tabs or address bar) when such a browser exists, else the normal browser. */
    fun openApp(url: String) {
        val browsers = when {
            Os.windows -> listOf("C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe", "C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe", "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe", "C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe")
            Os.mac -> listOf("/Applications/Google Chrome.app/Contents/MacOS/Google Chrome", "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge", "/Applications/Chromium.app/Contents/MacOS/Chromium")
            else -> listOf("/usr/bin/google-chrome", "/usr/bin/google-chrome-stable", "/usr/bin/chromium", "/usr/bin/chromium-browser", "/usr/bin/microsoft-edge", "/snap/bin/chromium")
        }
        browsers.firstOrNull { File(it).isFile }?.let { b -> if (run(b, "--app=$url", "--window-size=1100,800")) return }
        openLink(url)
    }

    fun openLink(url: String) {
        if (run(*when { Os.windows -> arrayOf("rundll32", "url.dll,FileProtocolHandler", url); Os.mac -> arrayOf("open", url); else -> arrayOf("xdg-open", url) })) return
        runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(url)) }
    }

    fun openFolder(f: File) {
        if (run(*when { Os.windows -> arrayOf("explorer", f.absolutePath); Os.mac -> arrayOf("open", f.absolutePath); else -> arrayOf("xdg-open", f.absolutePath) })) return
        runCatching { java.awt.Desktop.getDesktop().open(f) }
    }
}

/** Closes the program when its window has been closed: nobody asked anything for a while and no AI is working. */
object IdleRule {
    const val IDLE_MS = 5 * 60_000L
    fun shouldQuit(now: Long, lastRequest: Long, aiRunning: Boolean, idleMs: Long = IDLE_MS) = !aiRunning && now - lastRequest > idleMs
}

private fun alreadyRunning(lock: File): String? {
    val url = runCatching { lock.readText().trim() }.getOrNull()?.takeIf { it.startsWith("http://127.0.0.1:") } ?: return null
    return runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false; c.connectTimeout = 800; c.readTimeout = 800
        if (c.responseCode == 302) url else null
    }.getOrNull()
}

fun main(args: Array<String>) {
    val dataDir = File(System.getProperty("user.home"), ".mobileaicoder").also { it.mkdirs() }
    val lock = File(dataDir, "running.url")
    val noBrowser = "--no-browser" in args
    if (!noBrowser) alreadyRunning(lock)?.let { println("Mobile AI Coder is already running; opening its window."); Launcher.openApp(it); return }
    val port = args.firstOrNull { it.startsWith("--port=") }?.substringAfter('=')?.toIntOrNull() ?: 0
    val state = DState(dataDir)
    val server = DServer(state, port = port)
    runCatching { lock.writeText(server.url); lock.deleteOnExit() }
    println("Mobile AI Coder ${Version.current} is running. Your files are in ${state.homeDir}")
    println("If no window opened, open this link: ${server.url}")
    Thread { Updates.check(state) }.apply { isDaemon = true; start() }
    if (!noBrowser) Launcher.openApp(server.url)
    while (true) {
        Thread.sleep(15_000)
        if ("--keep-running" !in args && IdleRule.shouldQuit(System.currentTimeMillis(), server.lastRequest, state.anyRunning())) { println("Window closed; stopping."); runCatching { lock.delete() }; server.stop(); return }
    }
}
