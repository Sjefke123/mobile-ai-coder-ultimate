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
    private fun run(vararg cmd: String) = runCatching { ProcessBuilder(*cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start(); true }.getOrDefault(false)   // never leave output unread: a chatty browser would freeze on a full pipe

    /** Chrome-like browsers can show a page as a real app window (no tabs or address bar). */
    fun appBrowser(): String? {
        val fixed = when {
            Os.windows -> listOf(System.getenv("ProgramFiles(x86)"), System.getenv("ProgramFiles"), System.getenv("LOCALAPPDATA")).filterNotNull().flatMap { b -> listOf("$b\\Microsoft\\Edge\\Application\\msedge.exe", "$b\\Google\\Chrome\\Application\\chrome.exe", "$b\\BraveSoftware\\Brave-Browser\\Application\\brave.exe") }
            Os.mac -> listOf("Google Chrome", "Microsoft Edge", "Brave Browser", "Chromium").map { "/Applications/$it.app/Contents/MacOS/$it" }
            else -> {
                val dirs = System.getenv("PATH").orEmpty().split(':').filter { it.isNotBlank() } + listOf("/usr/bin", "/snap/bin")
                val flat = listOf("/var/lib/flatpak/exports/bin", System.getProperty("user.home") + "/.local/share/flatpak/exports/bin")
                listOf("google-chrome", "google-chrome-stable", "chromium", "chromium-browser", "microsoft-edge", "microsoft-edge-stable", "brave-browser", "vivaldi").flatMap { n -> dirs.map { "$it/$n" } } +
                    listOf("com.google.Chrome", "org.chromium.Chromium", "com.microsoft.Edge", "com.brave.Browser").flatMap { n -> flat.map { "$it/$n" } }
            }
        }
        return fixed.firstOrNull { File(it).isFile }
    }

    /** A browser that was never used before would first show its own welcome questions, and the app would stay out of sight. */
    fun browserArgs(url: String) = arrayOf("--app=$url", "--window-size=1100,800", "--no-first-run", "--no-default-browser-check")

    /** Opens the app in its own window. Returns the window's process when the app can watch it, so closing the window closes the app. */
    fun openApp(url: String, parts: WindowParts = WindowParts(), ownWindow: Boolean = false): Process? {
        if (!ownWindow) appBrowser()?.let { b -> if (run(b, *browserArgs(url))) return null }
        if (!ownWindow && !parts.ready() && openLink(url)) {   // show something at once; the own window is fetched for next time
            Thread { runCatching { parts.fetch {} } }.apply { isDaemon = true; start() }
            return null
        }
        if (!parts.ready()) runCatching { parts.fetch { println(it) } }.onFailure { println("Own window not available: ${it.message}") }
        parts.open(url)?.let { return it }
        openLink(url); return null
    }

    fun openLink(url: String): Boolean {
        if (run(*when { Os.windows -> arrayOf("rundll32", "url.dll,FileProtocolHandler", url); Os.mac -> arrayOf("open", url); else -> arrayOf("xdg-open", url) })) return true
        return runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(url)); true }.getOrDefault(false)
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

/** Used by the updater right after installing: does this copy really start and serve its page? */
fun selfTest(): Boolean = runCatching {
    val tmp = java.nio.file.Files.createTempDirectory("mac-selftest").toFile()
    try {
        val server = DServer(DState(tmp, java.io.File(tmp, "home")), onQuit = {})
        val c = URL("http://127.0.0.1:${server.port}/app.js").openConnection() as HttpURLConnection
        c.setRequestProperty("Cookie", "mac=${server.token}"); val ok = c.responseCode == 200; server.stop(); ok
    } finally { tmp.deleteRecursively() }
}.getOrDefault(false)

fun main(args: Array<String>) {
    if ("--self-test" in args) { val ok = selfTest(); println(if (ok) "OK ${Version.current}" else "FAILED"); kotlin.system.exitProcess(if (ok) 0 else 1) }
    if ("--prepare-window" in args) { if (Launcher.appBrowser() == null) runCatching { WindowParts().fetch { println(it) } }.onFailure { println("The app will use your browser: ${it.message}") }; return }
    val dataDir = File(System.getProperty("user.home"), ".mobileaicoder").also { it.mkdirs() }
    val lock = File(dataDir, "running.url")
    val noBrowser = "--no-browser" in args
    if (!noBrowser) alreadyRunning(lock)?.let { println("Mobile AI Coder is already running; opening its window."); Launcher.openApp(it); return }
    val port = args.firstOrNull { it.startsWith("--port=") }?.substringAfter('=')?.toIntOrNull() ?: 0
    AppLog.file = File(dataDir, "app.log")
    Thread.setDefaultUncaughtExceptionHandler { t, e -> AppLog.add("Crash in ${t.name}: ${e.stackTraceToString().take(1500)}") }
    Startup.mark("Program loaded")
    val marker = File(dataDir, "open.marker"); val crashed = marker.isFile; marker.writeText("1")
    Runtime.getRuntime().addShutdownHook(Thread { marker.delete() })
    val state = DState(dataDir); state.crashedBefore = crashed; Startup.mark("Settings and chats ready")
    val server = DServer(state, port = port); Startup.mark("Local server ready")
    runCatching { lock.writeText(server.url); lock.deleteOnExit() }
    println("Mobile AI Coder ${Version.current} is running. Your files are in ${state.homeDir}")
    println("If no window opened, open this link: ${server.url}")
    Thread { while (true) { Updates.check(state); Thread.sleep(6 * 3600_000L) } }.apply { isDaemon = true; start() }
    Thread { state.local.cleanOld() }.apply { isDaemon = true; start() }
    Thread { state.engines() }.apply { isDaemon = true; start() }   // so Chats knows at once that Claude Code is logged in
    val window = if (!noBrowser) Launcher.openApp(server.url, ownWindow = "--own-window" in args) else null
    Startup.mark("Window opened")
    if (!noBrowser && window == null && "--own-window" !in args && Launcher.appBrowser() != null) Thread {   // the browser started but the page never came up: open it the ordinary way
        Thread.sleep(25_000); if (!server.pageSeen) { AppLog.add("The app window did not show; opening the normal browser"); Launcher.openLink(server.url) }
    }.apply { isDaemon = true; start() }
    while (true) {
        if (window != null) window.waitFor(15, java.util.concurrent.TimeUnit.SECONDS) else Thread.sleep(15_000)
        if (window != null && !window.isAlive && !state.anyRunning()) { runCatching { lock.delete() }; server.stop(); return }
        if ("--keep-running" !in args && IdleRule.shouldQuit(System.currentTimeMillis(), server.lastRequest, state.anyRunning())) { println("Window closed; stopping."); runCatching { lock.delete() }; server.stop(); return }
    }
}
