package com.mobileaicoder.desktop

import com.mobileaicoder.util.Net
import javafx.application.Application
import javafx.application.Platform
import javafx.scene.Scene
import javafx.scene.control.Alert
import javafx.scene.control.ButtonType
import javafx.scene.control.TextInputDialog
import javafx.scene.image.Image
import javafx.scene.web.WebView
import javafx.stage.Stage
import okhttp3.Request
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.MessageDigest

/** The app's own window, used when there is no Chrome/Edge-like browser. Its parts (OpenJFX) are fetched once, with pinned checksums. */
class WindowParts(private val dir: File = File(System.getProperty("user.home"), ".mobileaicoder/window"), private val base: String = "https://repo1.maven.org/maven2/org/openjfx", sums: String? = null) {
    companion object {
        const val VERSION = "21.0.5"
        fun classifier(os: String = Os.name, arch: String = System.getProperty("os.arch")): String? {
            val arm = arch in setOf("aarch64", "arm64")
            return when { os.contains("win") -> "win"; os.contains("mac") -> if (arm) "mac-aarch64" else "mac"; arm -> null; else -> "linux" }
        }
    }
    private val all = (sums ?: WindowParts::class.java.getResourceAsStream("/window.sums")!!.readBytes().toString(Charsets.UTF_8)).lines().filter { it.isNotBlank() }.map { it.trim().split(Regex("\\s+")).let { p -> p[1] to p[0] } }
    private val needed = classifier()?.let { c -> all.filter { it.first.endsWith("-$VERSION-$c.jar") } } ?: emptyList()
    fun ready() = needed.isNotEmpty() && needed.all { File(dir, it.first).isFile }
    fun path(): String = needed.joinToString(File.pathSeparator) { File(dir, it.first).path }

    fun fetch(status: (String) -> Unit = {}) {
        check(needed.isNotEmpty()) { "No own window for this kind of computer" }
        dir.mkdirs()
        for ((i, part) in needed.withIndex()) {
            val (name, want) = part; val f = File(dir, name); if (f.isFile) continue
            status("Getting the app window… ${i + 1}/${needed.size}")
            val artifact = name.substringBefore("-$VERSION"); val tmp = File(dir, "$name.part")
            Net.client().newCall(Request.Builder().url("$base/$artifact/$VERSION/$name").build()).execute().use { r ->
                check(r.isSuccessful) { "Download failed (HTTP ${r.code})" }; tmp.outputStream().use { o -> r.body!!.byteStream().copyTo(o) }
            }
            val got = MessageDigest.getInstance("SHA-256").digest(tmp.readBytes()).joinToString("") { "%02x".format(it) }
            if (got != want) { tmp.delete(); throw IllegalStateException("The download was damaged. Try again.") }
            check(tmp.renameTo(f)) { "Could not save $name" }
        }
    }

    /** Starts the window as its own program; null when it cannot run here. */
    fun open(url: String, title: String = "Mobile AI Coder"): Process? {
        if (!ready()) return null
        val javaBin = File(System.getProperty("java.home"), if (Os.windows) "bin/javaw.exe" else "bin/java").path
        val cp = File(WindowParts::class.java.protectionDomain.codeSource.location.toURI()).path
        val log = File(dir, "window.log")
        return runCatching {
            val p = ProcessBuilder(javaBin, "--module-path", path(), "--add-modules", "javafx.web", "-cp", cp, "com.mobileaicoder.desktop.WindowMain")
                .also { it.environment()["MAC_WINDOW_URL"] = url; it.environment()["MAC_WINDOW_TITLE"] = title }   // not on the command line: other users could read the secret there
                .redirectErrorStream(true).redirectOutput(log).start()
            if (p.waitFor(4, java.util.concurrent.TimeUnit.SECONDS)) null else p   // stopped at once = no screen or a missing system library
        }.getOrNull()
    }
}

object WindowMain { @JvmStatic fun main(args: Array<String>) = Application.launch(AppWindow::class.java) }

class AppWindow : Application() {
    override fun start(stage: Stage) {
        val url = System.getenv("MAC_WINDOW_URL"); val home = URI(url)
        val view = WebView(); val web = view.engine
        web.setConfirmHandler { m -> Alert(Alert.AlertType.CONFIRMATION, m, ButtonType.OK, ButtonType.CANCEL).also { it.headerText = null; it.initOwner(stage) }.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK }
        web.setPromptHandler { p -> TextInputDialog(p.defaultValue).also { it.headerText = p.message; it.initOwner(stage) }.showAndWait().orElse(null) }
        web.setOnAlert { e -> Alert(Alert.AlertType.INFORMATION, e.data).also { it.headerText = null; it.initOwner(stage) }.show() }
        web.setCreatePopupHandler { null }
        web.locationProperty().addListener { _, _, now ->   // this window only ever shows the app itself
            if (now != null && now.startsWith("http") && URI(now).let { it.host != home.host || it.port != home.port }) { Launcher.openLink(now); Platform.runLater { web.load(url) } }
        }
        web.load(url)
        AppWindow::class.java.getResourceAsStream("/icon.png")?.let { stage.icons.add(Image(it)) }
        stage.title = System.getenv("MAC_WINDOW_TITLE") ?: "Mobile AI Coder"; stage.scene = Scene(view, 1100.0, 800.0); stage.show()
        Thread {   // close the window when the program behind it has stopped (for example during an update)
            var missed = 0
            while (missed < 3) { Thread.sleep(700); missed = if (runCatching { Socket().use { it.connect(InetSocketAddress(home.host, home.port), 500) } }.isSuccess) 0 else missed + 1 }
            Platform.runLater { Platform.exit() }
        }.apply { isDaemon = true; start() }
    }
}
