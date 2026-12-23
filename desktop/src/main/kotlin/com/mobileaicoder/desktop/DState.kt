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

@Serializable data class Config(val accounts: List<Account> = emptyList(), val activeId: String? = null, val autoEdit: Boolean = true, val onlyLocal: Boolean = false)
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
    @Volatile var pickedLocal = false      // the user picked an AI on this computer: this chat must never move to an online one by itself
    @Volatile var automatic = true         // nobody picked an AI or engine for this chat yet
    @Volatile var mode: Mode = if (kind == "code") Mode.AGENT else Mode.CHAT
    @Volatile var job: Job? = null
    @Volatile var process: Process? = null
    val processes: MutableSet<Process> = java.util.concurrent.ConcurrentHashMap.newKeySet()   // the members of a team
    @Volatile var team: List<TeamMember> = emptyList()
    @Volatile var teamSize: Int = 0   // 0 = one AI
    @Volatile var engine: String = "builtin"
    @Volatile var partial: String = ""   // the answer while it is still being written
    fun engineFile() = File(dir, ".mobileaicoder/engine.txt")
    fun choiceFile() = File(dir, ".mobileaicoder/ai.txt")     // the picked AI: account, model, "local"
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
    localAi: LocalAi? = null,
    val secrets: Secrets = Secrets(dataDir),
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val configFile = File(dataDir, "config.json")
    private val configCopy = File(dataDir, "config.json.bak")
    @Volatile var configProblem: String? = null; private set
    private val chatsDir = File(homeDir, "chats").also { it.mkdirs() }
    private val projectsDir = File(homeDir, "projects").also { it.mkdirs() }
    val skillsDir = File(dataDir, "skills").also { it.mkdirs() }
    private val sessions = HashMap<String, DSession>()
    private val unavailable = HashMap<String, Pair<Long, String>>()
    val local: LocalAi = localAi ?: LocalAi(dataDir, onInstalled = ::localInstalled)
    /** A downloaded model becomes a normal choice in every chat. It only becomes the standard AI when there is nothing else. */
    fun localInstalled(m: com.mobileaicoder.local.LocalModelSpec) {
        val before = config.activeId
        if (config.accounts.none { it.kind == ProviderKind.LOCAL_PHONE && it.model == m.id }) { addWithoutCheck(local.account(m)); if (before != null) setActive(before) }
    }
    private fun real(a: Account): AiProvider = if (a.kind == ProviderKind.LOCAL_PHONE) providerFor(local.ready(a)) else providerFor(a)
    val media = MediaStudio(File(homeDir, "media"), scope, mediaPollMs)
    @Volatile var updateInfo: Pair<String, String>? = null
    @Volatile private var config: Config = load()
    val backups = Backups(File(dataDir, "backups"))
    init { sealOldKeys() }
    private val terminals = HashMap<String, Terminal>()
    @Synchronized fun terminal(project: String, restart: Boolean = false): Terminal {
        val name = session("code", project).name
        if (restart) terminals.remove(name)?.close()
        return terminals[name]?.takeIf { it.alive } ?: Terminal(dirFor("code", name)).also { terminals[name] = it }
    }
    @Volatile var crashedBefore = false
    private val broken = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()   // engines whose login failed when really used
    fun loginBroken(id: String) = id in broken
    private fun backupBeforeAi(s: DSession) {
        if (s.kind != "code" || s.mode == Mode.PLAN) return
        if (runCatching { backups.make(s.name, s.dir) }.getOrElse { AppLog.add("Backup failed: ${it.message}"); null } == null) s.log("No backup of this project (too big or not possible)")
    }
    fun anyRunning() = local.isBusy() || installing() || media.anyRunning() || synchronized(this) { sessions.values.any { it.running } }
    val freeModel = "meta-llama/llama-3.3-70b-instruct:free"

    // ---------- config (keys are stored in a file only the current user can read) ----------
    private fun load(): Config {
        if (!configFile.isFile) return Config()
        return runCatching { opened(json.decodeFromString<Config>(configFile.readText())) }.getOrElse {
            configProblem = "The settings file is damaged."; AppLog.add("config.json is damaged")
            runCatching { configFile.copyTo(File(dataDir, "config.damaged.json"), true) }
            runCatching { opened(json.decodeFromString<Config>(configCopy.readText())) }.getOrDefault(Config())
        }
    }
    private fun opened(c: Config) = c.copy(accounts = c.accounts.map { it.copy(apiKey = secrets.open(it.apiKey)) })
    private fun sealedText(c: Config) = json.encodeToString(c.copy(accounts = c.accounts.map { it.copy(apiKey = secrets.seal(it.apiKey)) }))
    /** Keys saved by an older version are still readable text: write them again, encrypted. */
    private fun sealOldKeys() {
        if (!configFile.isFile) return
        val onDisk = runCatching { json.decodeFromString<Config>(configFile.readText()) }.getOrNull() ?: return
        if (onDisk.accounts.any { it.apiKey.isNotEmpty() && !secrets.isSealed(it.apiKey) }) save(config)
    }
    @Synchronized fun restoreConfig() { val c = runCatching { opened(json.decodeFromString<Config>(configCopy.readText())) }.getOrDefault(config); save(c); configProblem = null }
    private fun private_(f: File) { runCatching { Files.setPosixFilePermissions(f.toPath(), PosixFilePermissions.fromString("rw-------")) } }
    @Synchronized private fun save(c: Config) {
        config = c; dataDir.mkdirs()
        val text = sealedText(c); val tmp = File(dataDir, "config.json.tmp"); tmp.writeText(text); private_(tmp)   // written beside it and swapped in, so a crash cannot leave half a file
        Files.move(tmp.toPath(), configFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        configCopy.writeText(text); private_(configCopy)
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
    fun removeWhere(test: (Account) -> Boolean) { config.accounts.filter(test).forEach { removeAccount(it.id) } }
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
            runCatching { s.engineFile().readText().trim() }.getOrNull()?.let { t -> val id = t.removePrefix("auto:"); if (id == "builtin" || Engines.byId(id) != null) { s.engine = id; s.automatic = id != t } }
            runCatching { s.choiceFile().readLines() }.getOrNull()?.takeIf { it.isNotEmpty() && it[0].isNotBlank() }?.let { s.accountOverride = it[0]; s.modelOverride = it.getOrNull(1)?.takeIf { m -> m.isNotBlank() }; s.pickedLocal = it.getOrNull(2) == "local"; s.automatic = false }
            s
        }
    }
    fun create(kind: String, name: String?): DSession =
        session(kind, if (kind == "chat") "chat-" + SimpleDateFormat("yyMMdd-HHmmssSSS", Locale.US).format(Date()) else name?.takeIf { it.isNotBlank() } ?: "project-${listProjects().size + 1}")
    @Synchronized fun delete(kind: String, name: String) { sessions.remove("$kind:$name")?.job?.cancel(); if (kind == "code") terminals.remove(name)?.close(); dirFor(kind, name).deleteRecursively() }

    fun stop(s: DSession) { s.job?.cancel(); s.approval?.result?.complete(false); (s.processes + listOfNotNull(s.process)).forEach { p -> p.descendants().forEach { it.destroyForcibly() }; p.destroyForcibly() } }
    /** [id] "auto" gives the choice back to the app; [byApp] means the app itself made this choice. */
    fun setEngine(s: DSession, id: String, byApp: Boolean = false) {
        if (id == "auto") { s.engine = "builtin"; s.automatic = true; s.engineFile().delete(); return }
        require(id == "builtin" || Engines.byId(id) != null) { "Unknown engine" }; s.engine = id; s.automatic = byApp
        runCatching { s.engineFile().also { it.parentFile.mkdirs() }.writeText(if (byApp) "auto:$id" else id) }
    }
    fun answer(s: DSession, id: String, allow: Boolean) { s.approval?.takeIf { it.id == id }?.result?.complete(allow) }
    /** The picked AI is kept with the chat, so it is still the same one after a restart. */
    fun choose(s: DSession, accountId: String?, model: String?) {
        s.accountOverride = accountId?.takeIf { it.isNotBlank() }; s.modelOverride = model?.takeIf { it.isNotBlank() }
        s.pickedLocal = s.accountOverride != null && config.accounts.any { it.id == s.accountOverride && it.kind == ProviderKind.LOCAL_PHONE }
        if (s.accountOverride == null) s.choiceFile().delete()
        else { s.automatic = false; runCatching { s.choiceFile().also { it.parentFile.mkdirs() }.writeText(listOf(s.accountOverride, s.modelOverride.orEmpty(), if (s.pickedLocal) "local" else "").joinToString("\n")) } }
    }
    private fun localAccount(c: Config) = c.accounts.filter { it.kind == ProviderKind.LOCAL_PHONE }.let { l -> l.firstOrNull { it.id == c.activeId } ?: l.firstOrNull() }
    private fun readyEngine() = (readyEngines ?: run { engines(); readyEngines })?.firstOrNull()
    /** Is an official tool (Claude Code, Gemini CLI) the best choice when nobody picked one? Yes when there is nothing else than a small AI on this computer. */
    private fun engineIsBest(c: Config) = c.accounts.all { it.kind == ProviderKind.LOCAL_PHONE } && !(c.onlyLocal && c.accounts.isNotEmpty())
    /** What "Automatic" uses now, to show on the screen. */
    fun automaticLabel(): String? { val c = config
        if (engineIsBest(c)) (readyEngines ?: return null).firstOrNull()?.let { return Engines.byId(it)?.label }
        return accountLabel(c)
    }
    private fun accountLabel(c: Config) = ((if (c.onlyLocal) localAccount(c) else null) ?: c.accounts.firstOrNull { it.id == c.activeId } ?: c.accounts.firstOrNull())?.label
    fun usingLabel(s: DSession): String? = Engines.byId(s.engine)?.label ?: s.accountOverride?.let { id -> config.accounts.firstOrNull { it.id == id }?.label } ?: (if (s.automatic) null else accountLabel(config)) ?: automaticLabel()
    fun setOnlyLocal(on: Boolean) = save(config.copy(onlyLocal = on))
    /** Decides who answers: the picked AI, or the best one when it is left on Automatic. */
    private fun settleAi(s: DSession, c: Config) {
        if (s.automatic && s.engine != "builtin" && (c.onlyLocal && localAccount(c) != null || s.engine in broken)) setEngine(s, "auto")     // the app's own choice no longer fits: choose again
        if (s.engine != "builtin") return
        if (s.accountOverride != null && c.accounts.none { it.id == s.accountOverride }) {
            val wasLocal = s.pickedLocal; choose(s, null, null); setEngine(s, "auto")
            require(!wasLocal) { "The AI on this computer that you picked for this chat is gone. Nothing was sent. Pick an AI at the top, or press Send again to use Automatic (${automaticLabel() ?: "nothing connected"})." }
        }
        if (s.accountOverride == null && engineIsBest(c) && (s.automatic || c.accounts.isEmpty())) readyEngine()?.let { setEngine(s, it, byApp = true) }
    }
    /** The AI this chat must use without switching to another, or null when it may switch. */
    private fun fixedAi(s: DSession, c: Config) = s.accountOverride ?: if (c.onlyLocal) localAccount(c)?.id else null

    private fun platform() = "the user's computer (" + System.getProperty("os.name") + ")"

    /** Starts one message. Returns at once; the run goes on in the background and the page polls the session. */
    fun send(s: DSession, text: String, files: Attachments = Attachments.NONE) {
        if (s.running || (text.isBlank() && files.isEmpty)) return
        val c = config
        settleAi(s, c)
        if (s.teamSize > 1) return sendWithTeam(s, text, files)
        if (s.engine != "builtin") return sendWithEngine(s, text, files)
        require(c.accounts.isNotEmpty()) { "Log in first: open the Login tab." }
        val fixed = fixedAi(s, c); val explicit = fixed != null
        val order = Router.chain(c.accounts, c.activeId, null, fixed, s.modelOverride, text, s.mode, RoutingConfig(auto = false, fallback = true), { isUnavailable(it) }, freeModel)
        s.lines += Line("user", files.shown(text)); s.running = true; s.action = "Thinking…"; s.changed.clear()
        s.log("Will try: " + order.joinToString(" → ") { "${it.label} (${it.model})" } + if (explicit) "  [your choice, no switching]" else "")
        s.job = scope.launch {
            val mark = s.history.size
            try {
                backupBeforeAi(s)
                val provider = FallbackProvider(order, onSwitch = { m -> s.log(m); if (s.kind == "code") s.lines += Line("tool", "↪ $m") }, onFail = { a, e -> markUnavailable(a, e) }, prepare = { a -> if (a.kind == ProviderKind.LOCAL_PHONE) s.action = "Thinking… (the first answer takes longer)" }, make = { a -> if (s.kind != "chat") real(a) else { val ready = if (a.kind == ProviderKind.LOCAL_PHONE) local.ready(a) else a; StreamingChat(ready, providerFor(ready)) { s.partial = it } } })
                val code = s.kind == "code"
                val ws = Workspace(s.dir)
                val git = GitManager(ws.root)
                val skills = SkillManager(skillsDir, s.dir)
                val extras: List<ExtraTool> = if (code) listOf(GitStatusTool(git), GitDiffTool(git), GitCommitTool(git)) + (if (skills.enabled().isNotEmpty()) listOf(LoadSkillTool(skills)) else emptyList()) else emptyList()
                AgentEngine(provider, ws, extras, if (code) skills.promptIndex() else "", platform = platform()).also { it.images = files.images }.run(s.history, files.forModel(text), s.mode, approve = { desc ->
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
            catch (e: Exception) { AppLog.add("AI run: ${e.message}"); s.lines += Line("error", (if (e is ProviderException) "No AI could answer: " else "Something went wrong: ") + e.message) }
            finally {
                if (s.history.lastOrNull() is Msg.Assistant && (s.history.last() as Msg.Assistant).toolCalls.isNotEmpty()) while (s.history.size > mark) s.history.removeAt(s.history.size - 1)
                s.running = false; s.approval = null; s.action = ""
                runCatching { SessionStore.save(s.dir, s.history, s.lines.map { StoredLine(it.kind, it.text) }) }
            }
        }
    }


    // ---------- real coding tools (Claude Code, Gemini CLI) ----------
    val installLog = java.util.concurrent.ConcurrentHashMap<String, String>()   // engine id -> last line of the install; "done" or "failed: …" at the end
    @Volatile var readyEngines: List<String>? = null; private set      // installed and logged in; null = not looked yet
    fun engines(): List<EngineInfo> = Engines.all.map { Engines.inspect(it, engineDirs ?: Engines.defaultSearch()) }.also { l -> readyEngines = l.filter { engineReady(it) }.map { it.engine.id } }

    private fun snapshot(dir: File): Map<String, Pair<Long, Long>> = dir.walkTopDown().onEnter { it.name !in setOf(".git", ".mobileaicoder", "node_modules", ".gemini", ".claude") }.filter { it.isFile }.take(5000)
        .associate { it.relativeTo(dir).path.replace(File.separatorChar, '/') to (it.lastModified() to it.length()) }

    private fun sendWithEngine(s: DSession, text: String, files: Attachments) {
        val e = Engines.byId(s.engine) ?: error("Unknown engine")
        val exe = Engines.find(e.command, engineDirs ?: Engines.defaultSearch())
            ?: throw IllegalArgumentException("${e.label} is not installed yet. Open the Login tab → Code engines → Install.")
        val used = File(s.dir, ".mobileaicoder/used-${e.id}"); val again = used.isFile   // only continue a chat this tool itself has started here
        val cmd = Engines.launch(exe, Engines.runArgs(e, config.autoEdit, s.mode == Mode.PLAN, again, s.kind == "chat"))
        s.lines += Line("user", files.shown(text)); s.running = true; s.action = "${e.label} is working…"; s.changed.clear()
        s.log("Engine: ${e.label} (${exe.name}); " + (if (s.kind == "chat") "chat only" else if (config.autoEdit && s.mode != Mode.PLAN) "may edit files" else "read-only plan") + if (again) "; continuing the chat" else "")
        s.job = scope.launch(Dispatchers.IO) {
            var produced = false
            backupBeforeAi(s)
            val before = snapshot(s.dir)
            try {
                val pb = ProcessBuilder(cmd).directory(s.dir).redirectErrorStream(false)
                pb.environment()["NO_COLOR"] = "1"; Engines.setup.addToPath(pb.environment())
                if (e.id == "gemini") geminiKey()?.let { pb.environment()["GEMINI_API_KEY"] = it }   // the user's own Google key, only for Google's own tool
                val p = pb.start(); s.process = p
                val errText = StringBuilder()
                Thread { runCatching { p.errorStream.bufferedReader().forEachLine { if (errText.length < 4000) errText.appendLine(it) } } }.apply { isDaemon = true; name = "bg-engine-err"; start() }
                // the question goes in through stdin, never on the command line
                runCatching { p.outputStream.use { it.write(files.forTool(text).toByteArray(Charsets.UTF_8)) } }
                val plain = StringBuilder()
                p.inputStream.bufferedReader().forEachLine { line ->
                    if (e.id == "claude") {
                        val piece = Engines.partialText(line)
                        if (piece != null) { s.partial += piece; return@forEachLine }
                        val r = Engines.parseClaude(line, s.dir); if (r.lines.isNotEmpty()) s.partial = ""
                        r.lines.forEach { s.lines += it; produced = true; if (it.kind == "tool") { s.action = it.text.removePrefix("▸ ").take(60); s.log("Tool: " + it.text.removePrefix("▸ ").take(50)) } }
                        s.changed += r.changed
                    } else {
                        val g = Engines.parseGemini(line, s.dir)
                        if (g == null) { if (line.isNotBlank() || plain.isNotEmpty()) plain.appendLine(line) }
                        else {
                            g.text?.let { s.partial += it }
                            g.tool?.let { if (s.partial.isNotBlank()) { s.lines += Line("ai", s.partial.trim()); produced = true }; s.partial = ""; s.lines += Line("tool", it); s.action = it.removePrefix("▸ ").take(60) }
                            g.changed?.let { s.changed += it }
                            g.error?.let { s.log("Gemini: " + it.take(80)) }
                        }
                    }
                }
                if (e.id != "claude" && s.partial.isNotBlank()) { s.lines += Line("ai", s.partial.trim()); produced = true; s.partial = "" }
                if (e.id != "claude" && plain.isNotBlank()) { s.lines += Line("ai", plain.toString().trim()); produced = true }
                val code = p.waitFor()
                if (code == 0) { runCatching { used.parentFile.mkdirs(); used.writeText("1") }; broken.remove(e.id) }
                else if (authProblem(errText.toString() + s.lines.lastOrNull()?.text.orEmpty())) { broken.add(e.id); readyEngines = readyEngines?.filter { it != e.id } }
                if (s.kind == "code") { val after = snapshot(s.dir); s.changed += after.keys.filter { after[it] != before[it] }.sorted()   // also finds files made by a tool that does not report them
                } else s.changed.clear()
                if (code != 0 && s.job?.isActive == true) s.lines += Line("error", Engines.friendly(errText.toString().trim().ifBlank { "${e.label} stopped with code $code." }))
                else if (!produced && s.job?.isActive == true) s.lines += Line("error", "${e.label} gave no answer." + errText.toString().trim().takeIf { it.isNotEmpty() }?.let { "\n" + Engines.friendly(it) }.orEmpty())
                if (s.changed.isNotEmpty()) {
                    val html = s.changed.filter { it.endsWith(".html", true) || it.endsWith(".htm", true) }
                    val entry = when { File(s.dir, "index.html").isFile -> "index.html"; html.isNotEmpty() -> html.first(); else -> "" }
                    s.lines += Line("summary", entry + "\n" + s.changed.joinToString(","))
                }
            } catch (ex: CancellationException) { throw ex }
            catch (ex: Exception) { s.lines += Line("error", "Could not start ${e.label}: ${ex.message}") }
            finally { s.process = null; s.running = false; s.action = ""; s.partial = ""; runCatching { SessionStore.save(s.dir, s.history, s.lines.map { StoredLine(it.kind, it.text) }) } }
        }
    }

    private fun authProblem(text: String) = text.lowercase().let { m -> listOf("not logged in", "/login", "please log in", "authentication_error", "invalid api key", "invalid x-api-key", "401", "oauth token").any { it in m } }

    /** Really asks the tool one tiny question: the only proof that a login works. */
    fun testEngine(id: String): String {
        val e = Engines.byId(id) ?: throw IllegalArgumentException("Unknown engine")
        val exe = Engines.find(e.command, engineDirs ?: Engines.defaultSearch()) ?: throw IllegalStateException("${e.label} is not installed yet.")
        val dir = File(dataDir, "test").also { it.mkdirs() }; val out = File(dir, "answer.txt")
        val pb = ProcessBuilder(Engines.launch(exe, Engines.runArgs(e, false, false, false, true))).directory(dir).redirectErrorStream(true).redirectOutput(out)
        Engines.setup.addToPath(pb.environment()); if (e.id == "gemini") geminiKey()?.let { pb.environment()["GEMINI_API_KEY"] = it }
        val p = pb.start(); runCatching { p.outputStream.use { it.write("Reply with the single word OK.".toByteArray()) } }
        if (!p.waitFor(90, java.util.concurrent.TimeUnit.SECONDS)) { p.descendants().forEach { it.destroyForcibly() }; p.destroyForcibly(); throw IllegalStateException("${e.label} did not answer within 90 seconds") }
        val text = out.readText()
        if (p.exitValue() != 0 || "\"is_error\":true" in text) { if (authProblem(text)) broken.add(id); readyEngines = null; throw IllegalStateException("${e.label} could not answer: " + AppLog.clean(text).trim().takeLast(300)) }
        broken.remove(id); engines(); return "${e.label} answered: the login works"
    }

    /** Saves a chat as a text file (Markdown) in the Downloads folder. */
    fun export(s: DSession): File {
        val dl = File(System.getProperty("user.home"), "Downloads").also { it.mkdirs() }
        val f = File(dl, s.name + ".md")
        f.writeText("# ${s.title}\n\n" + s.lines.filter { it.kind in setOf("user", "ai", "error") }.joinToString("\n\n") { (if (it.kind == "user") "**You:**" else if (it.kind == "ai") "**AI:**" else "**Error:**") + "\n\n" + it.text } + "\n")
        return f
    }

    // ---------- team: a lead AI divides the work, members do their part, the lead finishes it ----------
    private fun teamAi(s: DSession): TeamAi {
        if (s.engine != "builtin") {
            val e = Engines.byId(s.engine) ?: error("Unknown engine")
            val exe = Engines.find(e.command, engineDirs ?: Engines.defaultSearch()) ?: throw IllegalArgumentException("${e.label} is not installed yet.")
            return EngineTeamAi(e, exe, s, if (e.id == "gemini") geminiKey() else null)
        }
        val c = config
        require(c.accounts.isNotEmpty()) { "Log in first: open the Login tab." }
        val order = Router.chain(c.accounts, c.activeId, null, fixedAi(s, c), s.modelOverride, "", s.mode, RoutingConfig(auto = false, fallback = true), { isUnavailable(it) }, freeModel)
        return AccountTeamAi(FallbackProvider(order, onSwitch = { s.log(it) }, onFail = { a, e -> markUnavailable(a, e) }, make = ::real), platform(), s::log)
    }

    private fun sendWithTeam(s: DSession, text: String, files: Attachments) {
        val ai = teamAi(s); val write = s.kind == "code" && s.mode != Mode.PLAN && config.autoEdit
        s.lines += Line("user", files.shown(text)); s.running = true; s.action = "The team is planning…"; s.changed.clear(); s.team = emptyList()
        s.job = scope.launch(Dispatchers.IO) {
            try {
                backupBeforeAi(s); val before = snapshot(s.dir)
                Team(ai, s.dir, s.teamSize, write, s.kind == "code", { s.team = it }, { s.action = it }, { s.lines += it }).run(files.forTool(text))
                if (s.kind == "code") {
                    val after = snapshot(s.dir); s.changed += after.keys.filter { after[it] != before[it] }.sorted()
                    if (s.changed.isNotEmpty()) s.lines += Line("summary", (if (File(s.dir, "index.html").isFile) "index.html" else s.changed.firstOrNull { it.endsWith(".html") }.orEmpty()) + "\n" + s.changed.joinToString(","))
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { AppLog.add("Team: ${e.message}"); s.lines += Line("error", "The team stopped: " + Engines.friendly(e.message.orEmpty())) }
            finally { s.processes.clear(); s.running = false; s.action = ""; runCatching { SessionStore.save(s.dir, s.history, s.lines.map { StoredLine(it.kind, it.text) }) } }
        }
    }

    /** One click: gets Node.js if needed and installs the tool, all in the app's own folder. The page shows the progress. */
    fun installEngine(id: String) {
        val e = Engines.byId(id) ?: throw IllegalArgumentException("Unknown engine")
        if (installLog[id]?.let { it != "done" && !it.startsWith("failed") } == true) return
        installLog[id] = "Starting…"
        Thread({
            try { Engines.setup.install(e, engineDirs ?: Engines.defaultSearch()) { installLog[id] = it }; installLog[id] = "done" }
            catch (ex: Exception) { installLog[id] = "failed: ${com.mobileaicoder.util.Net.explain(ex.message)}" }
        }, "bg-engine-install").apply { isDaemon = true; start() }
    }
    fun installing() = installLog.values.any { it != "done" && !it.startsWith("failed") }

    @Volatile var engineLogin: EngineLogin? = null
    /** Starts the official tool's own login; the page follows it with engineLogin. */
    @Synchronized fun loginEngine(id: String) {
        val e = Engines.byId(id) ?: throw IllegalArgumentException("Unknown engine")
        require(e.loginArgs.isNotEmpty()) { "${e.label} uses your Google Gemini key. Add it below under Google Gemini." }
        val dirs = engineDirs ?: Engines.defaultSearch()
        val exe = Engines.find(e.command, dirs) ?: throw IllegalStateException("${e.label} is not installed yet.")
        broken.remove(id); engineLogin?.cancel(); engineLogin = EngineLogin(id, Engines.launch(exe, e.loginArgs)) { Engines.inspect(e, dirs).loggedIn == true }
    }
    private fun geminiKey() = config.accounts.firstOrNull { it.kind == ProviderKind.GEMINI && it.apiKey.isNotBlank() }?.apiKey
    fun engineReady(i: EngineInfo): Boolean = i.path != null && i.engine.id !in broken && (i.loggedIn ?: (geminiKey() != null || System.getenv("GEMINI_API_KEY") != null || File(System.getProperty("user.home"), ".gemini/oauth_creds.json").isFile))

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
    fun close() { engineLogin?.cancel(); terminals.values.forEach { it.close() }; local.stop(); scope.cancel(); sites.values.forEach { it.close() } }
}
