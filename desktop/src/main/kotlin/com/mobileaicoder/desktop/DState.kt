package com.mobileaicoder.desktop

import com.mobileaicoder.agent.*
import com.mobileaicoder.git.GitManager
import com.mobileaicoder.providers.*
import com.mobileaicoder.skills.SkillManager
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.CopyOnWriteArrayList

@Serializable data class Config(val accounts: List<Account> = emptyList(), val activeId: String? = null, val autoEdit: Boolean = true)
data class Line(val kind: String, val text: String)
class PendingApproval(val id: String, val description: String, val result: CompletableDeferred<Boolean>)

/** One conversation: a chat or a code project. Several can run at the same time. */
class DSession(val kind: String, val name: String, val dir: File) {
    val lines = CopyOnWriteArrayList<Line>()
    val history = mutableListOf<Msg>()
    val activity = CopyOnWriteArrayList<String>()
    val changed = linkedSetOf<String>()
    @Volatile var running = false
    @Volatile var action = ""
    @Volatile var approval: PendingApproval? = null
    @Volatile var accountOverride: String? = null
    @Volatile var modelOverride: String? = null
    @Volatile var mode: Mode = if (kind == "code") Mode.AGENT else Mode.CHAT
    @Volatile var job: Job? = null
    @Volatile var process: Process? = null
    @Volatile var engine: String = "builtin"
    fun engineFile() = File(dir, ".mobileaicoder/engine.txt")
    val title: String get() = lines.firstOrNull { it.kind == "user" }?.text?.take(40) ?: prettyName(name)
    fun log(t: String) { activity += SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) + "  " + t; while (activity.size > 300) activity.removeAt(0) }
    companion object { fun prettyName(n: String) = Regex("chat-(\\d{2})(\\d{2})(\\d{2})-(\\d{2})(\\d{2})\\d*").matchEntire(n)?.destructured?.let { (_, mo, d, h, mi) -> "Chat $d/$mo $h:$mi" } ?: n }
}

/** All the state and logic of the desktop app. The web page only displays it and sends commands. */
class DState(
    val dataDir: File,
    val homeDir: File = File(System.getProperty("user.home"), "MobileAICoder"),
    private val providerFor: (Account) -> AiProvider = { it.toProvider() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    val engineDirs: List<File>? = null,
    mediaPollMs: Long = 8_000,
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val configFile = File(dataDir, "config.json")
    private val chatsDir = File(homeDir, "chats").also { it.mkdirs() }
    private val projectsDir = File(homeDir, "projects").also { it.mkdirs() }
    val skillsDir = File(dataDir, "skills").also { it.mkdirs() }
    private val sessions = HashMap<String, DSession>()
    private val unavailable = HashMap<String, Pair<Long, String>>()
    val media = MediaStudio(File(homeDir, "media"), scope, mediaPollMs)
    @Volatile var updateInfo: Pair<String, String>? = null
    @Volatile private var config: Config = load()
    fun anyRunning() = media.anyRunning() || synchronized(this) { sessions.values.any { it.running } }
    val freeModel = "meta-llama/llama-3.3-70b-instruct:free"

    // ---------- config (keys are stored in a file only the current user can read) ----------
    private fun load(): Config = runCatching { json.decodeFromString<Config>(configFile.readText()) }.getOrDefault(Config())
    @Synchronized private fun save(c: Config) {
        config = c; dataDir.mkdirs()
        configFile.writeText(json.encodeToString(c))
        runCatching { Files.setPosixFilePermissions(configFile.toPath(), PosixFilePermissions.fromString("rw-------")) }
    }
    fun cfg() = config
    fun setAutoEdit(on: Boolean) = save(config.copy(autoEdit = on))
    fun setActive(id: String?) = save(config.copy(activeId = id))

    // ---------- accounts ----------
    suspend fun connect(a: Account): Account {
        withContext(Dispatchers.IO) { providerFor(a).chat("", listOf(Msg.User("Reply with the single word OK.")), emptyList()) }
        val saved = a.copy(id = UUID.randomUUID().toString())
        save(config.copy(accounts = config.accounts + saved, activeId = saved.id)); return saved
    }
    fun addWithoutCheck(a: Account): Account { val saved = a.copy(id = UUID.randomUUID().toString()); save(config.copy(accounts = config.accounts + saved, activeId = saved.id)); return saved }
    fun removeAccount(id: String) = save(config.copy(accounts = config.accounts.filter { it.id != id }, activeId = config.activeId?.takeIf { it != id } ?: config.accounts.firstOrNull { it.id != id }?.id))

    // ---------- "no credit" memory ----------
    private fun akey(a: Account) = a.id.removeSuffix("-free") + "|" + a.model
    fun isUnavailable(a: Account) = unavailable[akey(a)]?.let { it.first > System.currentTimeMillis() } ?: false
    fun markUnavailable(a: Account, e: ProviderException) {
        val (mins, why) = when (e.httpStatus) { 402 -> 30L to "no credit"; 401, 403 -> 60L to "key refused"; else -> return }
        unavailable[akey(a)] = (System.currentTimeMillis() + mins * 60_000) to why
    }
    fun problemOf(a: Account): String? = unavailable.entries.firstOrNull { it.key.startsWith(a.id + "|") && it.value.first > System.currentTimeMillis() }?.value?.second
    fun retry(id: String) { unavailable.keys.removeAll { it.startsWith("$id|") } }

    // ---------- sessions ----------
    private fun dirFor(kind: String, name: String) = File(if (kind == "code") projectsDir else chatsDir, name)
    fun listChats(): List<DSession> = (chatsDir.listFiles()?.filter { it.isDirectory }?.map { it.name }?.sortedDescending() ?: emptyList()).map { session("chat", it) }
    fun listProjects(): List<String> = projectsDir.listFiles()?.filter { it.isDirectory }?.map { it.name }?.sorted() ?: emptyList()

    @Synchronized fun session(kind: String, name: String): DSession {
        require(kind == "chat" || kind == "code") { "Unknown kind" }
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "-"); require(safe.isNotBlank() && !safe.startsWith(".")) { "Invalid name" }
        return sessions.getOrPut("$kind:$safe") {
            val s = DSession(kind, safe, dirFor(kind, safe).also { it.mkdirs() })
            val (h, l) = SessionStore.load(s.dir); s.history.addAll(h); s.lines.addAll(l.map { Line(it.kind, it.text) })
            if (kind == "code") s.engine = runCatching { s.engineFile().readText().trim() }.getOrNull()?.takeIf { it == "builtin" || Engines.byId(it) != null } ?: "builtin"
            s
        }
    }
    fun create(kind: String, name: String?): DSession =
        session(kind, if (kind == "chat") "chat-" + SimpleDateFormat("yyMMdd-HHmmssSSS", Locale.US).format(Date()) else name?.takeIf { it.isNotBlank() } ?: "project-${listProjects().size + 1}")
    @Synchronized fun delete(kind: String, name: String) { sessions.remove("$kind:$name")?.job?.cancel(); dirFor(kind, name).deleteRecursively() }

    fun stop(s: DSession) { s.job?.cancel(); s.approval?.result?.complete(false); s.process?.let { p -> p.descendants().forEach { it.destroyForcibly() }; p.destroyForcibly() } }
    fun setEngine(s: DSession, id: String) { require(s.kind == "code") { "Engines are for Code projects" }; require(id == "builtin" || Engines.byId(id) != null) { "Unknown engine" }; s.engine = id; runCatching { s.engineFile().also { it.parentFile.mkdirs() }.writeText(id) } }
    fun answer(s: DSession, id: String, allow: Boolean) { s.approval?.takeIf { it.id == id }?.result?.complete(allow) }
    fun choose(s: DSession, accountId: String?, model: String?) { s.accountOverride = accountId?.takeIf { it.isNotBlank() }; s.modelOverride = model?.takeIf { it.isNotBlank() } }

    private fun platform() = "the user's computer (" + System.getProperty("os.name") + ")"

    /** Starts one message. Returns at once; the run goes on in the background and the page polls the session. */
    fun send(s: DSession, text: String) {
        if (s.running || text.isBlank()) return
        val c = config
        if (s.kind == "code" && s.engine != "builtin") return sendWithEngine(s, text)
        require(c.accounts.isNotEmpty()) { "Log in first: open the Login tab." }
        val explicit = s.accountOverride?.let { id -> c.accounts.any { it.id == id } } == true
        if (s.accountOverride != null && !explicit) { s.accountOverride = null; s.modelOverride = null }
        val order = Router.chain(c.accounts, c.activeId, null, s.accountOverride, s.modelOverride, text, s.mode, RoutingConfig(auto = false, fallback = true), { isUnavailable(it) }, freeModel)
        s.lines += Line("user", text); s.running = true; s.action = "Thinking…"; s.changed.clear()
        s.log("Will try: " + order.joinToString(" → ") { "${it.label} (${it.model})" } + if (explicit) "  [your choice, no switching]" else "")
        s.job = scope.launch {
            val mark = s.history.size
            try {
                val provider = FallbackProvider(order, onSwitch = { m -> s.log(m); if (s.kind == "code") s.lines += Line("tool", "↪ $m") }, onFail = { a, e -> markUnavailable(a, e) }, make = providerFor)
                val code = s.kind == "code"
                val ws = Workspace(s.dir)
                val git = GitManager(ws.root)
                val skills = SkillManager(skillsDir, s.dir)
                val extras: List<ExtraTool> = if (code) listOf(GitStatusTool(git), GitDiffTool(git), GitCommitTool(git)) + (if (skills.enabled().isNotEmpty()) listOf(LoadSkillTool(skills)) else emptyList()) else emptyList()
                AgentEngine(provider, ws, extras, if (code) skills.promptIndex() else "", platform = platform()).run(s.history, text, s.mode, approve = { desc ->
                    if (config.autoEdit && (desc.startsWith("Create ") || desc.startsWith("Overwrite ") || desc.startsWith("Edit "))) return@run true
                    val a = PendingApproval(UUID.randomUUID().toString(), desc, CompletableDeferred()); s.approval = a; s.action = "Waiting for your approval"
                    try { a.result.await() } finally { s.approval = null }
                }) { e ->
                    when (e) {
                        is AgentEvent.Thinking -> { s.action = "Thinking… (step ${e.step})"; s.log("Thinking (step ${e.step})") }
                        is AgentEvent.Say -> { s.lines += Line("ai", e.text); s.log("Answered") }
                        is AgentEvent.ToolStart -> { s.action = "Running ${e.name}"; if (code) s.lines += Line("tool", "▸ ${e.name} ${e.summary}"); s.log("Tool: ${e.name}")
                            if (e.name in setOf("write_file", "edit_file")) e.args["path"]?.jsonPrimitive?.content?.let { p -> s.changed += p } }
                        is AgentEvent.ToolEnd -> { if (code) s.lines += Line(if (e.isError) "error" else "tool", e.output.take(600)); s.log(if (e.isError) "Tool failed" else "Tool done") }
                        is AgentEvent.Failed -> { s.lines += Line("error", e.message); s.log("Failed: ${e.message.take(80)}") }
                    }
                }
                if (code && s.changed.isNotEmpty()) {
                    val html = s.changed.filter { it.endsWith(".html", true) || it.endsWith(".htm", true) }
                    val entry = when { File(s.dir, "index.html").isFile -> "index.html"; html.isNotEmpty() -> html.first(); else -> "" }
                    s.lines += Line("summary", entry + "\n" + s.changed.joinToString(","))
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { s.lines += Line("error", (if (e is ProviderException) "No AI could answer: " else "Something went wrong: ") + e.message) }
            finally {
                if (s.history.lastOrNull() is Msg.Assistant && (s.history.last() as Msg.Assistant).toolCalls.isNotEmpty()) while (s.history.size > mark) s.history.removeAt(s.history.size - 1)
                s.running = false; s.approval = null; s.action = ""
                runCatching { SessionStore.save(s.dir, s.history, s.lines.map { StoredLine(it.kind, it.text) }) }
            }
        }
    }


    // ---------- real coding tools (Claude Code, Gemini CLI) ----------
    val installLog = java.util.concurrent.ConcurrentHashMap<String, String>()   // engine id -> last line of the install; "done" or "failed: …" at the end
    fun engines(): List<EngineInfo> = Engines.all.map { Engines.inspect(it, engineDirs ?: Engines.defaultSearch()) }

    private fun snapshot(dir: File): Map<String, Pair<Long, Long>> = dir.walkTopDown().onEnter { it.name !in setOf(".git", ".mobileaicoder", "node_modules", ".gemini", ".claude") }.filter { it.isFile }.take(5000)
        .associate { it.relativeTo(dir).path.replace(File.separatorChar, '/') to (it.lastModified() to it.length()) }

    private fun sendWithEngine(s: DSession, text: String) {
        val e = Engines.byId(s.engine) ?: error("Unknown engine")
        val exe = Engines.find(e.command, engineDirs ?: Engines.defaultSearch())
            ?: throw IllegalArgumentException("${e.label} is not installed yet. Open the Login tab → Code engines → Install.")
        val used = File(s.dir, ".mobileaicoder/used-${e.id}"); val again = used.isFile   // only continue a chat this tool itself has started here
        val cmd = Engines.launch(exe, Engines.runArgs(e, config.autoEdit, s.mode == Mode.PLAN, again))
        s.lines += Line("user", text); s.running = true; s.action = "${e.label} is working…"; s.changed.clear()
        s.log("Engine: ${e.label} (${exe.name}); " + (if (config.autoEdit && s.mode != Mode.PLAN) "may edit files" else "read-only plan") + if (again) "; continuing the chat" else "")
        s.job = scope.launch(Dispatchers.IO) {
            var produced = false
            val before = snapshot(s.dir)
            try {
                val pb = ProcessBuilder(cmd).directory(s.dir).redirectErrorStream(false)
                pb.environment()["NO_COLOR"] = "1"
                val p = pb.start(); s.process = p
                val errText = StringBuilder()
                Thread { runCatching { p.errorStream.bufferedReader().forEachLine { if (errText.length < 4000) errText.appendLine(it) } } }.apply { isDaemon = true; name = "bg-engine-err"; start() }
                // the question goes in through stdin, never on the command line
                runCatching { p.outputStream.use { it.write(text.toByteArray(Charsets.UTF_8)) } }
                val plain = StringBuilder()
                p.inputStream.bufferedReader().forEachLine { line ->
                    if (e.id == "claude") {
                        val r = Engines.parseClaude(line, s.dir)
                        r.lines.forEach { s.lines += it; produced = true; if (it.kind == "tool") { s.action = it.text.removePrefix("▸ ").take(60); s.log("Tool: " + it.text.removePrefix("▸ ").take(50)) } }
                        s.changed += r.changed
                    } else if (line.isNotBlank() || plain.isNotEmpty()) plain.appendLine(line)
                }
                if (e.id != "claude" && plain.isNotBlank()) { s.lines += Line("ai", plain.toString().trim()); produced = true }
                val code = p.waitFor()
                if (code == 0) runCatching { used.parentFile.mkdirs(); used.writeText("1") }
                val after = snapshot(s.dir); s.changed += after.keys.filter { after[it] != before[it] }.sorted()   // also finds files made by a tool that does not report them
                if (code != 0 && s.job?.isActive == true) s.lines += Line("error", Engines.friendly(errText.toString().trim().ifBlank { "${e.label} stopped with code $code." }))
                else if (!produced && s.job?.isActive == true) s.lines += Line("error", "${e.label} gave no answer." + errText.toString().trim().takeIf { it.isNotEmpty() }?.let { "\n" + Engines.friendly(it) }.orEmpty())
                if (s.changed.isNotEmpty()) {
                    val html = s.changed.filter { it.endsWith(".html", true) || it.endsWith(".htm", true) }
                    val entry = when { File(s.dir, "index.html").isFile -> "index.html"; html.isNotEmpty() -> html.first(); else -> "" }
                    s.lines += Line("summary", entry + "\n" + s.changed.joinToString(","))
                }
            } catch (ex: CancellationException) { throw ex }
            catch (ex: Exception) { s.lines += Line("error", "Could not start ${e.label}: ${ex.message}") }
            finally { s.process = null; s.running = false; s.action = ""; runCatching { SessionStore.save(s.dir, s.history, s.lines.map { StoredLine(it.kind, it.text) }) } }
        }
    }

    /** Installs the tool with npm (needs Node.js). Runs in the background; the page shows the last line. */
    fun installEngine(id: String) {
        val e = Engines.byId(id) ?: throw IllegalArgumentException("Unknown engine")
        val npm = Engines.find("npm", engineDirs ?: Engines.defaultSearch()) ?: throw IllegalStateException("Node.js is needed first. Install it from https://nodejs.org (the normal download), then press Install again.")
        if (installLog[id]?.let { !it.startsWith("done") && !it.startsWith("failed") } == true) return
        installLog[id] = "Installing…"
        Thread({
            try {
                val p = ProcessBuilder(Engines.launch(npm, listOf("install", "-g", e.npmPackage))).redirectErrorStream(true).start(); p.outputStream.close()
                p.inputStream.bufferedReader().forEachLine { if (it.isNotBlank()) installLog[id] = it.take(120) }
                installLog[id] = if (p.waitFor() == 0) "done" else "failed: ${installLog[id]}. If it says EACCES or permission, install Node.js again for your user, or run the command shown in the Login tab in a terminal."
            } catch (ex: Exception) { installLog[id] = "failed: ${ex.message}" }
        }, "bg-engine-install").apply { isDaemon = true; start() }
    }

    /** Opens a terminal window where the official tool asks the user to log in itself. */
    fun loginEngine(id: String) {
        val e = Engines.byId(id) ?: throw IllegalArgumentException("Unknown engine")
        val exe = Engines.find(e.command, engineDirs ?: Engines.defaultSearch()) ?: throw IllegalStateException("${e.label} is not installed yet.")
        val path = exe.absolutePath; require(Regex("[A-Za-z0-9 _./\\:()~-]+").matches(path)) { "Unusual install path; log in by running ${e.command} in a terminal." }
        val args = e.loginArgs.joinToString(" ")
        val ok = when {
            Os.windows -> runCatching { ProcessBuilder("cmd", "/c", "start", "\"${e.label}\"", "cmd", "/k", "\"$path\" $args").start(); true }.getOrDefault(false)
            Os.mac -> runCatching { ProcessBuilder("osascript", "-e", "tell application \"Terminal\" to do script \"'$path' $args\"", "-e", "tell application \"Terminal\" to activate").start(); true }.getOrDefault(false)
            else -> listOf(listOf("x-terminal-emulator", "-e"), listOf("gnome-terminal", "--"), listOf("konsole", "-e"), listOf("xfce4-terminal", "-e"), listOf("xterm", "-e")).any { t ->
                runCatching { ProcessBuilder(t + listOf("bash", "-c", "'$path' $args; echo; echo Press Enter to close; read")).start(); true }.getOrDefault(false) }
        }
        if (!ok) throw IllegalStateException("Could not open a terminal. Open one yourself and run: ${e.command} $args")
    }

    // ---------- websites made by the AI ----------
    private val sites = HashMap<String, com.mobileaicoder.share.LocalWebServer>()
    @Synchronized fun websiteUrl(project: String, entry: String): String {
        val dir = dirFor("code", project); require(dir.isDirectory) { "No such project" }
        val srv = sites.getOrPut(project) { com.mobileaicoder.share.LocalWebServer(dir) }
        return "http://localhost:${srv.port}/" + entry.trimStart('/')
    }
    fun projectFiles(project: String): List<Pair<String, Long>> =
        dirFor("code", project).let { d -> d.walkTopDown().onEnter { it.name != ".git" && it.name != ".mobileaicoder" }.filter { it.isFile }.take(500).map { it.relativeTo(d).path.replace(File.separatorChar, '/') to it.length() }.toList() }
    fun readProjectFile(project: String, path: String): String = Workspace(dirFor("code", project)).read(path, 200_000)
    fun folderOf(kind: String, name: String): File = dirFor(kind, name).also { it.mkdirs() }
    fun close() { scope.cancel(); sites.values.forEach { it.close() } }
}
