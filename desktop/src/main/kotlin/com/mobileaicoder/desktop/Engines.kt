package com.mobileaicoder.desktop

import kotlinx.serialization.json.*
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Real, official coding tools that the user can pick as the "engine" of a Code project (computer version only).
 * The app does not log in for the user and does not touch their account: it starts the official tool, which handles its own login and terms.
 */
class Engine(val id: String, val label: String, val command: String, val npmPackage: String, val authArgs: List<String>?, val loginArgs: List<String>, val site: String)

class EngineInfo(val engine: Engine, val path: String?, val version: String?, val loggedIn: Boolean?)

object Engines {
    val setup = ToolSetup()
    val all = listOf(
        Engine("claude", "Claude Code", "claude", "@anthropic-ai/claude-code", listOf("auth", "status"), listOf("auth", "login"), "https://claude.com/claude-code"),
        Engine("gemini", "Gemini CLI", "gemini", "@google/gemini-cli", null, emptyList(), "https://github.com/google-gemini/gemini-cli"),
    )
    fun byId(id: String) = all.firstOrNull { it.id == id }

    fun defaultSearch(): List<File> = defaultDirs()
    private fun defaultDirs(): List<File> {
        val home = System.getProperty("user.home")
        val path = System.getenv("PATH").orEmpty().split(File.pathSeparator).filter { it.isNotBlank() }.map { File(it) }
        val extra = listOf("$home/.local/bin", "$home/.npm-global/bin", "$home/.claude/local", "/usr/local/bin", "/opt/homebrew/bin", "/usr/bin", "/snap/bin") +
            (System.getenv("APPDATA")?.let { listOf("$it\\npm") } ?: emptyList()) + (System.getenv("LOCALAPPDATA")?.let { listOf("$it\\Programs\\claude", "$it\\npm") } ?: emptyList())
        return (path + extra.map { File(it) } + setup.binDirs()).distinct()
    }

    fun find(command: String, dirs: List<File> = defaultDirs()): File? {
        val names = if (Os.windows) listOf("$command.cmd", "$command.exe", "$command.bat") else listOf(command)
        return dirs.asSequence().flatMap { d -> names.asSequence().map { File(d, it) } }.firstOrNull { it.isFile && (Os.windows || it.canExecute()) }
    }

    /** Windows runs npm's .cmd files through cmd.exe. The prompt never goes on the command line (it goes through stdin), so nothing typed by the user can be read as a command. */
    fun launch(exe: File, args: List<String>): List<String> = if (Os.windows && exe.name.endsWith(".cmd", true)) listOf("cmd", "/c", exe.absolutePath) + args else listOf(exe.absolutePath) + args

    private fun quick(cmd: List<String>, seconds: Long = 12): Pair<Int, String>? = runCatching {
        val p = ProcessBuilder(cmd).redirectErrorStream(true).also { it.environment()["NO_COLOR"] = "1"; setup.addToPath(it.environment()) }.start(); p.outputStream.close()
        val out = StringBuilder(); val t = Thread { runCatching { out.append(p.inputStream.bufferedReader().readText()) } }.apply { isDaemon = true; start() }
        if (!p.waitFor(seconds, TimeUnit.SECONDS)) { p.destroyForcibly(); return null }
        t.join(1000); p.exitValue() to out.toString().trim()
    }.getOrNull()

    fun inspect(e: Engine, dirs: List<File> = defaultDirs()): EngineInfo {
        val exe = find(e.command, dirs) ?: return EngineInfo(e, null, null, null)
        val version = quick(launch(exe, listOf("--version")))?.second?.lineSequence()?.firstOrNull()?.take(60)
        val login = e.authArgs?.let { a -> quick(launch(exe, a))?.let { (code, out) -> code == 0 && !out.contains("not logged in", true) && !out.contains("\"loggedIn\": false", true) && !out.contains("\"loggedIn\":false", true) } }
        return EngineInfo(e, exe.absolutePath, version, login)
    }

    /** Arguments for one question. Claude gets its answer as a stream of JSON lines so the app can show each step. */
    fun runArgs(e: Engine, autoEdit: Boolean, plan: Boolean, continueChat: Boolean, chat: Boolean = false): List<String> = when (e.id) {
        "claude" -> buildList {
            addAll(listOf("-p", "--output-format", "stream-json", "--verbose", "--include-partial-messages", "--permission-mode", if (chat) "default" else if (plan || !autoEdit) "plan" else "acceptEdits"))
            if (continueChat) add("--continue")
            if (chat) addAll(listOf("--tools", "Read,WebSearch", "--allowedTools", "WebSearch", "--strict-mcp-config"))   // a plain chat: it may look things up, but not touch files or run commands
        }
        else -> buildList {   // gemini: the question comes in through stdin, this fixed text is added after it. The folder is the user's own project, made by this app.
            addAll(listOf("--skip-trust", "--output-format", "stream-json", "--approval-mode", if (chat || plan || !autoEdit) "plan" else "auto_edit"))
            if (continueChat) addAll(listOf("--resume", "latest"))
            addAll(listOf("-p", if (chat) "Answer the message above." else "Do what is asked above. Work in the current folder."))
        }
    }

    class Parsed(val lines: List<Line>, val changed: List<String> = emptyList())

    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.contentOrNull

    /** A file named by an AI, as a path inside the project, or null when it lies outside. Tools report real paths, so shortcuts to folders are followed. */
    fun inProject(path: String, root: File): String? {
        val f = File(path); val full = if (f.isAbsolute || f.path.startsWith(File.separator)) f else File(root, path)
        val real = runCatching { com.mobileaicoder.agent.realPlace(full) to com.mobileaicoder.agent.realPlace(root) }.getOrNull()
        return listOfNotNull(full to root, real).firstNotNullOfOrNull { (x, r) ->
            runCatching { x.normalize().relativeTo(r.normalize()).path.replace(File.separatorChar, '/') }.getOrNull()?.takeIf { it.isNotEmpty() && it != ".." && !it.startsWith("../") }
        }
    }

    class GeminiEvent(val text: String? = null, val tool: String? = null, val changed: String? = null, val error: String? = null)

    /** One line of Gemini CLI's stream-json output; null when the line is not one of its events. */
    fun parseGemini(line: String, root: File): GeminiEvent? {
        if (!line.startsWith("{")) return null
        val o = runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull() ?: return null
        return when (o.str("type")) {
            "message" -> GeminiEvent(text = if (o.str("role") == "assistant") o.str("content") else null)
            "tool_use" -> {
                val input = o["parameters"] as? JsonObject
                val target = input?.str("file_path") ?: input?.str("path") ?: input?.str("command") ?: input?.str("pattern") ?: ""
                val name = o.str("tool_name").orEmpty()
                val file = if (name in setOf("write_file", "replace")) input?.str("file_path")?.let { inProject(it, root) } else null
                GeminiEvent(tool = "▸ $name ${target.take(120)}".trim(), changed = file)
            }
            "error" -> GeminiEvent(error = o.str("message"))
            "init", "tool_result", "result" -> GeminiEvent()
            else -> null
        }
    }

    /** The next few words of an answer that is still being written, or null when the line is something else. */
    fun partialText(line: String): String? {
        if ("text_delta" !in line) return null
        return runCatching { val o = Json.parseToJsonElement(line).jsonObject; if (o.str("type") != "stream_event") null else o["event"]!!.jsonObject["delta"]!!.jsonObject.str("text") }.getOrNull()
    }

    /** One line of Claude Code's stream-json output → what to show. Unknown lines are ignored, never shown as noise. */
    fun parseClaude(line: String, root: File): Parsed {
        val o = runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull() ?: return Parsed(emptyList())
        when (o.str("type")) {
            "assistant" -> {
                val out = mutableListOf<Line>(); val changed = mutableListOf<String>()
                o["message"]?.jsonObject?.get("content")?.jsonArray?.forEach { part ->
                    val p = part.jsonObject
                    when (p.str("type")) {
                        "text" -> p.str("text")?.takeIf { it.isNotBlank() }?.let { out += Line("ai", it) }
                        "tool_use" -> {
                            val input = p["input"]?.jsonObject
                            val target = input?.str("file_path") ?: input?.str("path") ?: input?.str("command") ?: input?.str("pattern") ?: ""
                            out += Line("tool", "▸ ${p.str("name")} ${target.take(120)}".trim())
                            if (p.str("name") in setOf("Write", "Edit", "MultiEdit", "NotebookEdit")) input?.str("file_path")?.let { inProject(it, root) }?.let { changed += it }
                        }
                    }
                }
                return Parsed(out, changed)
            }
            "result" -> if (o["is_error"]?.jsonPrimitive?.booleanOrNull == true) return Parsed(listOf(Line("error", friendly(o.str("result").orEmpty()))))
        }
        return Parsed(emptyList())
    }

    fun friendly(msg: String): String {
        val m = msg.lowercase()
        return if (listOf("not logged in", "/login", "log in", "login", "authenticate", "invalid api key", "unauthorized", "oauth").any { it in m })
            "${msg.take(200)}\n\nLog in first: open the Login tab → Code engines → Log in."
        else msg.take(600)
    }
}
