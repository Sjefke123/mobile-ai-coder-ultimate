package com.mobileaicoder.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mobileaicoder.adb.AdbClient
import com.mobileaicoder.adb.AdbMode
import com.mobileaicoder.adb.AdbTool
import com.mobileaicoder.adb.RootBackend
import com.mobileaicoder.adb.ShizukuBackend
import com.mobileaicoder.agent.*
import com.mobileaicoder.git.GitManager
import com.mobileaicoder.local.*
import com.mobileaicoder.mcp.McpClient
import com.mobileaicoder.mcp.McpServer
import com.mobileaicoder.providers.*
import com.mobileaicoder.security.SecureStore
import com.mobileaicoder.service.KeepAliveService
import com.mobileaicoder.share.GistPublisher
import com.mobileaicoder.share.Storage
import com.mobileaicoder.skills.SkillManager
import com.mobileaicoder.update.UpdateInfo
import com.mobileaicoder.update.Updater
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyPair
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class ChatLine(val kind: Kind, val text: String) { enum class Kind { USER, AI, TOOL, ERROR, FILE, SUMMARY } }
class Approval(val description: String, val result: CompletableDeferred<Boolean>)
enum class Role(val label: String, val hint: String) {
    CODE("Code AI", "Used in code projects"), CHAT("Chat AI", "Used in normal chats"),
    IMAGE("Photo AI", "Makes pictures"), VOICE("Voice AI", "Reads answers aloud (optional)"),
}

/** One conversation (a code project or a chat). Several can run at the same time, each with its own state. */
class Session(val kind: Kind, val name: String, val dir: File) {
    enum class Kind { CODE, CHAT }
    val key get() = "${kind.name}:$name"
    val lines = mutableStateListOf<ChatLine>()
    val history = mutableListOf<Msg>()
    var running by mutableStateOf(false)
    var action by mutableStateOf("")
    val activity = mutableStateListOf<String>()
    var approval by mutableStateOf<Approval?>(null)
    var mode by mutableStateOf(if (kind == Kind.CODE) Mode.AGENT else Mode.CHAT)
    var persona by mutableStateOf<String?>(null)
    var accountOverride by mutableStateOf<String?>(null)   // chosen in the chat header: which AI answers in this chat
    var localOverride by mutableStateOf<String?>(null)     // chosen on-phone model file for this chat
    var modelOverride by mutableStateOf<String?>(null)     // chosen model name (OpenRouter and similar) for this chat
    var job: Job? = null
    val changed = linkedSetOf<String>()
    val title: String get() = lines.firstOrNull { it.kind == ChatLine.Kind.USER }?.text?.take(40) ?: prettyName(name)
    fun log(text: String) { activity += SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) + "  " + text; if (activity.size > 300) activity.removeAt(0) }
    companion object {
        fun prettyName(n: String) = Regex("chat-(\\d{2})(\\d{2})(\\d{2})-(\\d{2})(\\d{2})").matchEntire(n)?.destructured?.let { (_, mo, d, h, mi) -> "Chat $d/$mo $h:$mi" } ?: n
    }
}

class AppState(private val app: Application) {
    /** An unexpected error in any background job becomes a message instead of closing the whole app. */
    private val errorHandler = CoroutineExceptionHandler { _, e -> notice = "Error: ${e.message?.take(140) ?: e.javaClass.simpleName}"; logProblem("Unexpected error in a background job", e.stackTraceToString()) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + errorHandler)
    private val store = SecureStore(app)
    private val json = Json { ignoreUnknownKeys = true }
    private val base = File(app.filesDir, "MobileAICoder").also { r -> listOf("projects", "chats", "models", "skills", "images").forEach { File(r, it).mkdirs() } }
    private val projectsDir = File(base, "projects")
    private val chatsDir = File(base, "chats")
    private val modelsDir = File(base, "models")
    private val globalSkills = File(base, "skills")
    private val imagesDir = File(base, "images")
    private val speaker = Speaker(app)

    // ---- accounts / roles ----
    val accounts = mutableStateListOf<Account>()
    var activeAccountId by mutableStateOf<String?>(null)
    var routing by mutableStateOf(RoutingConfig())
    val roleAccount = mutableStateMapOf<Role, String>()
    val roleModel = mutableStateMapOf<Role, String>()
    var autoEdit by mutableStateOf(true)
    var autoSave by mutableStateOf(true)
    var speakAnswers by mutableStateOf(false)
    var teamMode by mutableStateOf(TeamMode.OFF)
    val team = mutableStateListOf<String>()
    var teamAuto by mutableStateOf(true)
    fun changeTeamMode(m: TeamMode) { teamMode = m; store.put("teammode", m.name) }
    /** The app sets the team up by itself from the connected AIs; the user can switch this off in More → AI roles and choose members. */
    fun changeTeamAuto(on: Boolean) {
        if (!on) { team.clear(); team.addAll(TeamChat.autoPick(accounts.toList()).map { it.first.id }.distinct()) }
        teamAuto = on; store.put("teamauto", if (on) "1" else "0"); store.put("team", team.joinToString(","))
    }
    fun toggleTeamMember(id: String) { teamAuto = false; store.put("teamauto", "0"); if (id in team) team.remove(id) else team.add(id); store.put("team", team.joinToString(",")) }
    /** Chosen in the chat: the strong [writerId] answers, the fast [checkerId] checks. (Team order is fast → strong.) */
    fun setTeam(writerId: String, checkerId: String) { team.clear(); team.add(checkerId); team.add(writerId); teamAuto = false; store.put("teamauto", "0"); store.put("team", team.joinToString(",")) }
    fun teamWriter(): String? = teamMembers().lastOrNull()?.second
    fun teamChecker(): String? = teamMembers().firstOrNull()?.second
    /** Who is in the team right now, with a label for each. */
    fun teamMembers(): List<Pair<Account, String>> =
        if (teamAuto) TeamChat.autoPick(Router.prioritize(accounts.toList()) { isUnavailable(it) }.filter { !isUnavailable(it) }.ifEmpty { accounts.toList() }) else team.mapNotNull { id -> accounts.firstOrNull { it.id == id } }.map { it to it.label }
    /** Team needs two different AIs; with just one there is nothing to cooperate. */
    fun teamPossible(): Boolean = teamMembers().map { it.first.id }.distinct().size >= 2
    fun cycleTeamMode() {
        if (accounts.isEmpty()) { notice = "Connect an AI first"; return }
        changeTeamMode(TeamMode.entries[(teamMode.ordinal + 1) % TeamMode.entries.size])
        notice = if (teamMode == TeamMode.OFF) "Team off" else "Team: ${teamMode.label}"
    }
    val customPersonas = mutableStateListOf<Persona>()
    fun addPersona(label: String, prompt: String) { customPersonas += Persona("custom-" + UUID.randomUUID().toString().take(6), label.trim(), "Mine", prompt.trim()); store.put("personas", json.encodeToString(customPersonas.toList())) }
    fun removePersona(id: String) { customPersonas.removeAll { it.id == id }; store.put("personas", json.encodeToString(customPersonas.toList())) }
    var crashReport by mutableStateOf<String?>(null)
    fun dismissCrash() { com.mobileaicoder.CrashReporter.clear(app); crashReport = null }
    /** Keeps a permanent record that can be viewed and sent later (More → Problems & reports). */
    fun logProblem(title: String, detail: String = "") { com.mobileaicoder.CrashReporter.record(app, title, detail) }
    var problemLog by mutableStateOf("")
    fun refreshProblemLog() { problemLog = com.mobileaicoder.CrashReporter.readLog(app) }
    fun problemReport(): String = com.mobileaicoder.CrashReporter.fullReport(app)
    fun clearProblemLog() { com.mobileaicoder.CrashReporter.clearLog(app); problemLog = "" }
    var loginHintDismissed by mutableStateOf(false)
    fun dismissLoginHint() { loginHintDismissed = true; store.put("loginhint", "1") }
    fun hasCloudAccount() = accounts.any { it.kind != ProviderKind.LOCAL_PHONE }
    // an AI (account + model) that just failed with "no credit" / "key refused" is skipped in Auto mode for a while
    private val unavailable = HashMap<String, Pair<Long, String>>()
    var unavailableTick by mutableIntStateOf(0)
    private fun akey(a: Account) = a.id.removeSuffix("-free") + "|" + a.model
    fun isUnavailable(a: Account): Boolean = unavailable[akey(a)]?.let { it.first > System.currentTimeMillis() } ?: false
    fun markUnavailable(a: Account, e: ProviderException) {
        val (mins, why) = when (e.httpStatus) { 402 -> 30L to "no credit"; 401, 403 -> 60L to "key refused"; else -> return }
        unavailable[akey(a)] = (System.currentTimeMillis() + mins * 60_000) to why; unavailableTick++
    }
    /** Why this AI is skipped right now ("no credit" / "key refused"), or null. */
    fun accountProblem(a: Account): String? { unavailableTick; return unavailable.entries.firstOrNull { it.key.startsWith(a.id + "|") && it.value.first > System.currentTimeMillis() }?.value?.second }
    fun retryAccount(a: Account) { unavailable.keys.removeAll { it.startsWith(a.id + "|") }; unavailableTick++ }
    var notice by mutableStateOf<String?>(null)
    var fsVersion by mutableStateOf(0)

    // ---- sessions ----
    private val sessions = HashMap<String, Session>()
    val sessionList = mutableStateListOf<Session>()
    var currentChat by mutableStateOf<Session?>(null)
    var currentCode by mutableStateOf<Session?>(null)
    val projects = mutableStateListOf<String>()
    val chats = mutableStateListOf<String>()
    var currentProject by mutableStateOf<String?>(null)
    val terminal = mutableStateListOf<String>()

    // ---- misc state ----
    var gitToken by mutableStateOf("")
    val mcpServers = mutableStateListOf<McpServer>()
    val mcpStatus = mutableStateMapOf<String, String>()
    var update by mutableStateOf<UpdateInfo?>(null)
    var updateDismissed by mutableStateOf(false)
    var updateStatus by mutableStateOf("")
    var updateProgress by mutableStateOf(-1)
    private var updateFile: File? = null
    private val mcpClients = mutableMapOf<String, McpClient>()

    private fun bootstrap() {
        crashReport = com.mobileaicoder.CrashReporter.pendingReport(app)
        androidx.core.content.ContextCompat.registerReceiver(app, usbReceiver, android.content.IntentFilter(usbAction), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        store.get("accounts")?.let { runCatching { accounts.addAll(json.decodeFromString<List<Account>>(it)) } }
        activeAccountId = store.get("active") ?: accounts.firstOrNull()?.id
        store.get("routing")?.split(",")?.let { if (it.size == 2) routing = RoutingConfig(it[0] == "1", it[1] == "1") }
        store.get("roles")?.let { runCatching { json.decodeFromString<Map<String, String>>(it).forEach { (k, v) -> Role.valueOf(k).let { r -> roleAccount[r] = v } } } }
        store.get("rolemodels")?.let { runCatching { json.decodeFromString<Map<String, String>>(it).forEach { (k, v) -> roleModel[Role.valueOf(k)] = v } } }
        store.get("teammode")?.let { runCatching { teamMode = TeamMode.valueOf(it) } }; store.get("team")?.split(",")?.filter { it.isNotBlank() }?.let { team.addAll(it) }; teamAuto = store.get("teamauto") != "0"
        store.get("personas")?.let { runCatching { customPersonas.addAll(json.decodeFromString<List<Persona>>(it)) } }
        gitToken = store.get("gittoken").orEmpty()
        store.get("mcp")?.let { runCatching { mcpServers.addAll(json.decodeFromString<List<McpServer>>(it)) } }
        loginHintDismissed = store.get("loginhint") == "1"
        autoEdit = store.get("autoedit") != "0"; autoSave = store.get("autosave") != "0"; speakAnswers = store.get("speak") == "1"
        adbTarget = store.get("adbtarget"); adbMode = store.get("adbmode")?.let { runCatching { AdbMode.valueOf(it) }.getOrNull() } ?: AdbMode.SHIZUKU
        localImageActive = store.get("localimg")
        store.get("localcfg")?.let { runCatching { localSettings = json.decodeFromString(it) } } ?: run { localSettings = LocalSettings.balanced(cores) }
        refreshProjects(); refreshChats(); refreshLocalFiles()
        checkUpdate(silent = true)
        if (projects.isEmpty()) { File(projectsDir, "my-project").mkdirs(); refreshProjects() }
        openProject(store.get("lastproject")?.takeIf { it in projects } ?: projects.first())
        chats.firstOrNull()?.let { openChat(it) } ?: createChat()
    }

    val activeAccount: Account? get() = accounts.firstOrNull { it.id == activeAccountId }
    val workspace: Workspace? get() = currentProject?.let { Workspace(File(projectsDir, it)) }
    fun skills() = SkillManager(globalSkills, currentProject?.let { File(projectsDir, it) })
    fun git(): GitManager? = currentProject?.let { GitManager(File(projectsDir, it)) }
    fun pendingApproval(): Pair<Session, Approval>? = sessionList.firstOrNull { it.approval != null }?.let { it to it.approval!! }

    // ---- accounts / roles ----
    private fun persistAccounts() { store.put("accounts", json.encodeToString(accounts.toList())); activeAccountId?.let { store.put("active", it) } }
    fun addAccount(a: Account) { accounts += a.copy(id = UUID.randomUUID().toString()); if (activeAccountId == null) activeAccountId = accounts.last().id; persistAccounts() }
    fun removeAccount(id: String) { accounts.removeAll { it.id == id }; roleAccount.entries.removeAll { it.value == id }; persistRoles(); if (activeAccountId == id) activeAccountId = accounts.firstOrNull()?.id; persistAccounts() }
    fun activate(id: String) { activeAccountId = id; persistAccounts() }
    fun changeAutoEdit(on: Boolean) { autoEdit = on; store.put("autoedit", if (on) "1" else "0") }
    fun changeAutoSave(on: Boolean) { autoSave = on; store.put("autosave", if (on) "1" else "0") }
    fun changeSpeak(on: Boolean) { speakAnswers = on; store.put("speak", if (on) "1" else "0"); if (!on) speaker.stop() }
    fun updateRouting(r: RoutingConfig) { routing = r; store.put("routing", (if (r.auto) "1" else "0") + "," + (if (r.fallback) "1" else "0")) }
    private fun persistRoles() {
        store.put("roles", json.encodeToString(roleAccount.mapKeys { it.key.name }))
        store.put("rolemodels", json.encodeToString(roleModel.mapKeys { it.key.name }))
    }
    fun assignRole(role: Role, accountId: String?, model: String? = null) {
        if (accountId == null) roleAccount.remove(role) else roleAccount[role] = accountId
        if (model != null) roleModel[role] = model
        persistRoles()
    }
    private fun roleAccountFor(role: Role) = accounts.firstOrNull { it.id == roleAccount[role] }
    private fun roleModelFor(role: Role, a: Account) = roleModel[role]?.takeIf { it.isNotBlank() } ?: when (role) { Role.IMAGE -> RoleDefaults.imageModel(a.kind); Role.VOICE -> RoleDefaults.speechModel(a.kind); else -> a.model }

    /** One-step setup: validates the key with a tiny request and only then saves the account. */
    fun quickConnect(kind: ProviderKind, key: String, baseUrl: String = kind.defaultBaseUrl, model: String = kind.defaultModel, onResult: (String, Boolean) -> Unit) {
        val a = Account("", kind.label, kind, baseUrl.trim(), model.trim(), key.trim(), Tier.STRONG)
        scope.launch {
            try {
                withContext(Dispatchers.IO) { a.toProvider().chat("", listOf(Msg.User("Reply with the single word OK.")), emptyList()) }
                addAccount(a); activate(accounts.last().id); onResult("Connected!", true)
            } catch (e: ProviderException) {
                onResult(if (e.httpStatus == 401 || e.httpStatus == 403 || e.httpStatus == 400) "That key was not accepted. Copy it again and paste the whole key." else "Could not connect: ${e.message?.take(120)}", false)
            } catch (e: Exception) { onResult("Could not connect: ${e.message?.take(120)}", false) }
        }
    }
    fun testAccount(a: Account, onResult: (String) -> Unit) {
        scope.launch {
            val r = try {
                val reply = withContext(Dispatchers.IO) { a.toProvider().chat("", listOf(Msg.User("Reply with the single word OK.")), emptyList()) }
                "Connected: ${reply.text.take(60).ifBlank { "(empty reply)" }}"
            } catch (e: Exception) { "Failed: ${e.message?.take(200)}" }
            onResult(r)
        }
    }

    // ---- projects & chats ----
    fun refreshProjects() { projects.clear(); projects.addAll(projectsDir.listFiles()?.filter { it.isDirectory }?.map { it.name }?.sorted().orEmpty()) }
    fun refreshChats() { chats.clear(); chats.addAll(chatsDir.listFiles()?.filter { it.isDirectory }?.map { it.name }?.sortedDescending().orEmpty()) }
    private fun cleanName(n: String) = n.trim().replace(Regex("[^A-Za-z0-9._-]"), "-")

    private fun sessionFor(kind: Session.Kind, name: String): Session {
        val key = "${kind.name}:$name"
        return sessions.getOrPut(key) {
            val s = Session(kind, name, File(if (kind == Session.Kind.CODE) projectsDir else chatsDir, name).also { it.mkdirs() })
            val (h, lines) = SessionStore.load(s.dir)
            s.history.addAll(h); s.lines.addAll(lines.map { ChatLine(runCatching { ChatLine.Kind.valueOf(it.kind) }.getOrDefault(ChatLine.Kind.AI), it.text) })
            sessionList += s; s
        }
    }
    fun createProject(name: String): Boolean {
        val clean = cleanName(name)
        if (clean.isBlank() || clean.startsWith(".")) { notice = "Invalid project name"; return false }
        if (File(projectsDir, clean).exists()) { notice = "Project already exists"; return false }
        File(projectsDir, clean).mkdirs(); refreshProjects(); openProject(clean); return true
    }
    fun openProject(name: String) {
        store.put("lastproject", name)
        if (currentProject != name) terminal.clear()
        currentProject = name; currentCode = sessionFor(Session.Kind.CODE, name); fsVersion++
    }
    fun createChat() {
        val name = "chat-" + SimpleDateFormat("yyMMdd-HHmmss", Locale.US).format(Date())
        refreshChats(); chats.add(0, name); currentChat = sessionFor(Session.Kind.CHAT, name)
    }
    fun chatTitle(name: String) = sessions["CHAT:$name"]?.title ?: Session.prettyName(name)
    fun openChat(name: String) { currentChat = sessionFor(Session.Kind.CHAT, name) }
    fun deleteProject(name: String) {
        sessions.remove("CODE:$name")?.let { it.job?.cancel(); sessionList.remove(it) }
        File(projectsDir, name).deleteRecursively(); if (currentProject == name) currentProject = null
        refreshProjects(); if (currentProject == null) projects.firstOrNull()?.let { openProject(it) } ?: run { File(projectsDir, "my-project").mkdirs(); refreshProjects(); openProject("my-project") }
    }
    fun deleteChat(name: String) {
        sessions.remove("CHAT:$name")?.let { it.job?.cancel(); sessionList.remove(it); if (currentChat == it) currentChat = null }
        File(chatsDir, name).deleteRecursively(); refreshChats()
        if (currentChat == null) chats.firstOrNull()?.let { openChat(it) } ?: createChat()
    }
    fun newSession(s: Session) { SessionStore.clear(s.dir); s.lines.clear(); s.history.clear(); s.activity.clear() }
    fun projectDir(name: String) = File(projectsDir, name)

    fun exportZip(name: String, out: OutputStream) = scope.launch(Dispatchers.IO) {
        try { ZipUtil.zip(File(projectsDir, name), out); notice = "Exported $name.zip" } catch (e: Exception) { notice = "Export failed: ${e.message}" } finally { runCatching { out.close() } }
    }
    /** ZIP of a project → Documents/MobileAICoder and the share sheet. */
    fun zipAndShare(name: String) = scope.launch {
        try {
            val f = withContext(Dispatchers.IO) { File(app.cacheDir, "share/$name.zip").also { it.parentFile?.mkdirs(); it.outputStream().use { o -> ZipUtil.zip(File(projectsDir, name), o) }; Storage.saveToPhone(app, it, "", "$name.zip") } }
            notice = "Saved Documents/MobileAICoder/$name.zip"
            com.mobileaicoder.util.safeStart(app, Storage.shareIntent(app, f)) { notice = it }
        } catch (e: Exception) { notice = "Could not create ZIP: ${e.message}" }
    }
    fun importZip(fileName: String, input: InputStream) = scope.launch(Dispatchers.IO) {
        var name = cleanName(fileName.removeSuffix(".zip")).ifBlank { "imported" }
        while (File(projectsDir, name).exists()) name += "-1"
        try { val n = ZipUtil.unzip(input, File(projectsDir, name)); notice = "Imported $n files into $name" }
        catch (e: Exception) { File(projectsDir, name).deleteRecursively(); notice = "Import failed: ${e.message}" } finally { runCatching { input.close() } }
        withContext(Dispatchers.Main) { refreshProjects() }
    }
    fun cloneRepo(url: String) = scope.launch {
        val name = cleanName(url.trimEnd('/').substringAfterLast('/').removeSuffix(".git")).ifBlank { "repo" }
        val dest = File(projectsDir, name)
        if (dest.exists()) { notice = "Project '$name' already exists"; return@launch }
        notice = "Cloning…"
        try { withContext(Dispatchers.IO) { GitManager.clone(url.trim(), dest, gitToken) }; refreshProjects(); openProject(name); notice = "Cloned $name" }
        catch (e: Exception) { dest.deleteRecursively(); notice = "Clone failed: ${e.message?.take(200)}" }
    }

    // ---- sharing created files ----
    fun fileOf(s: Session, rel: String): File? = runCatching { Workspace(s.dir).resolve(rel) }.getOrNull()?.takeIf { it.isFile }
    fun saveToPhone(s: Session, rel: String) {
        val f = fileOf(s, rel) ?: run { notice = "File not found"; return }
        scope.launch(Dispatchers.IO) { notice = try { "Saved to " + Storage.saveToPhone(app, f, "${s.name}/${rel.substringBeforeLast('/', "")}", f.name) } catch (e: Exception) { "Save failed: ${e.message}" } }
    }
    fun share(s: Session, rel: String) { fileOf(s, rel)?.let { com.mobileaicoder.util.safeStart(app, Storage.shareIntent(app, it)) { m -> notice = m } } ?: run { notice = "File not found" } }
    /** Uploads one text file as a secret gist and returns the direct link. */
    fun publishLink(s: Session, rel: String, onResult: (String?, String?) -> Unit) {
        val f = fileOf(s, rel) ?: return onResult(null, "File not found")
        if (Storage.mimeOf(f.name).let { !it.startsWith("text/") && it != "application/json" }) return onResult(null, "Links work for text files. Use Share or Save for images and other files.")
        scope.launch {
            try { onResult(withContext(Dispatchers.IO) { GistPublisher.publish(gitToken, f.name, f.readText()) }, null) } catch (e: Exception) { onResult(null, e.message) }
        }
    }

    /** Text or a link that another app shared to this app; the UI asks what to do with it. */
    var incomingShare by mutableStateOf<String?>(null)

    /** Sends text — or the text of a public web page when [textOrUrl] is a link — to the user's AI in a new chat. */
    fun askAbout(textOrUrl: String, question: String) {
        if (accounts.isEmpty()) { notice = "Add an AI account first"; return }
        val t = textOrUrl.trim()
        createChat()
        val chat = currentChat ?: return
        if (!com.mobileaicoder.util.PageText.looksLikeUrl(t)) { send(chat, "$question\n\n${t.take(10_000)}"); return }
        chat.lines += ChatLine(ChatLine.Kind.TOOL, "▸ reading $t"); chat.action = "Reading the page…"
        scope.launch {
            val page = withContext(Dispatchers.IO) { runCatching { com.mobileaicoder.util.PageText.fetch(t) }.getOrNull() }
            if (page.isNullOrBlank() || page.length < 80) send(chat, "$question\n\nPage: $t\n\n(I could not read the text of this page, probably because it needs a login. Tell me what you can from the link and suggest sharing the text.)")
            else send(chat, "$question\n\nPage: $t\n\n${page.take(10_000)}")
        }
    }

    // ---- git ----
    fun saveGitToken(t: String) { gitToken = t.trim(); store.put("gittoken", gitToken) }
    fun gitOp(block: (GitManager) -> String, onResult: (String) -> Unit) {
        val g = git() ?: run { onResult("Open a project first"); return }
        scope.launch {
            val r = try { withContext(Dispatchers.IO) { block(g) } } catch (e: Exception) { "Error: ${e.message?.take(300)}" }
            fsVersion++; onResult(r)
        }
    }

    // ---- MCP ----
    private fun persistMcp() { store.put("mcp", json.encodeToString(mcpServers.toList())) }
    fun addMcp(name: String, url: String, token: String) { mcpServers += McpServer(UUID.randomUUID().toString(), name.trim().ifBlank { "server" }, url.trim(), token.trim()); persistMcp() }
    fun removeMcp(id: String) { mcpServers.removeAll { it.id == id }; mcpClients.remove(id); persistMcp() }
    fun testMcp(s: McpServer) = scope.launch {
        mcpStatus[s.id] = "Connecting…"
        mcpStatus[s.id] = try { val c = McpClient(s); val t = withContext(Dispatchers.IO) { c.listTools() }; mcpClients[s.id] = c; "OK · ${t.size} tools: " + t.take(5).joinToString { it.name } }
        catch (e: Exception) { "Failed: ${e.message?.take(150)}" }
    }

    // ---- ADB: Shizuku / root / network ----
    var adbTarget by mutableStateOf<String?>(null)
    var adbMode by mutableStateOf(AdbMode.SHIZUKU)
    private val shizuku = ShizukuBackend(app)
    private val root = RootBackend()
    var shizukuStatus by mutableStateOf("")
    var rootAvailable by mutableStateOf<Boolean?>(null)
    fun changeAdbMode(m: AdbMode) { adbMode = m; store.put("adbmode", m.name); refreshAdbStatus() }
    fun refreshAdbStatus() {
        refreshUsb()
        shizukuStatus = shizuku.status()
        scope.launch { rootAvailable = withContext(Dispatchers.IO) { root.available() } }
    }
    fun requestShizuku() = shizuku.requestPermission().also { scope.launch { delay(1500); refreshAdbStatus() } }
    fun shizukuInstalled() = shizuku.installed()
    private fun adbKey(): KeyPair { store.get("adbkey")?.let { return AdbClient.decodeKey(it) }; val k = AdbClient.generateKey(); store.put("adbkey", AdbClient.encodeKey(k)); return k }
    fun updateAdbTarget(hostPort: String?) { adbTarget = hostPort?.trim()?.takeIf { it.isNotBlank() }; if (adbTarget == null) store.remove("adbtarget") else store.put("adbtarget", adbTarget!!) }
    private val usbManager = app.getSystemService(android.content.Context.USB_SERVICE) as android.hardware.usb.UsbManager
    val usbDevices = mutableStateListOf<android.hardware.usb.UsbDevice>()
    var usbSelected by mutableStateOf<String?>(null)
    private val usbAction = "com.mobileaicoder.USB_PERMISSION"
    private val usbReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: android.content.Intent) {
            refreshUsb()
            if (i.getBooleanExtra(android.hardware.usb.UsbManager.EXTRA_PERMISSION_GRANTED, false)) i.getParcelableExtra<android.hardware.usb.UsbDevice>(android.hardware.usb.UsbManager.EXTRA_DEVICE)?.let { usbSelected = it.deviceName }
        }
    }
    fun refreshUsb() { usbDevices.clear(); usbDevices.addAll(usbManager.deviceList.values.filter { com.mobileaicoder.adb.UsbTransport.findAdbInterface(it) != null || true }) }
    fun hasAdbInterface(d: android.hardware.usb.UsbDevice) = com.mobileaicoder.adb.UsbTransport.findAdbInterface(d) != null
    fun selectUsb(d: android.hardware.usb.UsbDevice) {
        if (usbManager.hasPermission(d)) { usbSelected = d.deviceName; return }
        val pi = android.app.PendingIntent.getBroadcast(app, 0, android.content.Intent(usbAction).setPackage(app.packageName), android.app.PendingIntent.FLAG_MUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        usbManager.requestPermission(d, pi)
    }
    fun adbReady(): Boolean = when (adbMode) {
        AdbMode.SHIZUKU -> shizuku.running() && shizuku.permitted(); AdbMode.ROOT -> rootAvailable == true; AdbMode.TCP -> adbTarget != null
        AdbMode.USB -> usbDevices.any { it.deviceName == usbSelected }
    }
    fun adbLabel(): String = when (adbMode) { AdbMode.TCP -> "network $adbTarget"; AdbMode.USB -> "USB ${usbDevices.firstOrNull { it.deviceName == usbSelected }?.productName ?: ""}".trim(); else -> adbMode.label }

    // interactive ADB terminal
    val adbLines = mutableStateListOf<String>()
    val adbHistory = mutableListOf<String>()
    var adbCwd by mutableStateOf("")
    var adbBusy by mutableStateOf(false)
    fun clearAdbScreen() { adbLines.clear() }
    fun runAdbLine(cmd: String) {
        val c = cmd.trim(); if (c.isEmpty() || adbBusy) return
        if (c == "clear") { adbLines.clear(); return }
        adbHistory.remove(c); adbHistory.add(c)
        adbLines += "${adbPrompt()} $c"; adbBusy = true
        scope.launch {
            val script = (if (adbCwd.isNotBlank()) "cd '${adbCwd.replace("'", "'\\''")}' 2>/dev/null; " else "") + c + "\necho\necho __CWD__$(pwd)"
            val out = withContext(Dispatchers.IO) { runCatching { adbShell(script) }.getOrElse { "Error: ${it.message}" } }
            val lines = out.lines()
            val marker = lines.indexOfLast { it.startsWith("__CWD__") }
            if (marker >= 0) { adbCwd = lines[marker].removePrefix("__CWD__").trim(); adbLines += lines.take(marker).dropLastWhile { it.isBlank() } }
            else adbLines += lines
            adbBusy = false
        }
    }
    fun adbPrompt() = "${adbLabel()}:${adbCwd.ifBlank { "~" }} $"
    fun adbShell(cmd: String): String = when (adbMode) {
        AdbMode.SHIZUKU -> shizuku.shell(cmd)
        AdbMode.ROOT -> root.shell(cmd)
        AdbMode.TCP -> { val t = adbTarget ?: throw IllegalStateException("No ADB target. Use: adb connect <host>:<port>"); AdbClient(t.substringBeforeLast(':'), t.substringAfterLast(':').toIntOrNull() ?: 5555, adbKey()).shell(cmd) }
        AdbMode.USB -> { val d = usbDevices.firstOrNull { it.deviceName == usbSelected } ?: throw IllegalStateException("No USB device selected (More → ADB)"); AdbClient(adbKey(), { t -> com.mobileaicoder.adb.UsbTransport.open(usbManager, d, t) }).shell(cmd) }
    }
    private fun adbCommand(line: String): String {
        val args = line.trim().removePrefix("adb").trim()
        return when {
            args.startsWith("connect ") -> { val t = args.removePrefix("connect ").trim().let { if (':' in it) it else "$it:5555" }; updateAdbTarget(t); changeAdbMode(AdbMode.TCP); "connected to $t (${adbShell("getprop ro.product.model")})" }
            args == "devices" -> if (adbReady()) "List of devices attached\n${adbLabel()}\tdevice" else "No device ready (${adbMode.label}). Open More → ADB."
            args == "disconnect" -> { updateAdbTarget(null); "disconnected" }
            args.startsWith("shell ") -> adbShell(args.removePrefix("shell ").trim())
            args == "shell" -> "Interactive shell not supported; use: adb shell <command>"
            else -> "Supported: adb connect <host:port>, adb devices, adb disconnect, adb shell <command>."
        }
    }

    // ---- one login for many AIs (OpenRouter) ----
    var loginBusy by mutableStateOf(false)
    var loginStatus by mutableStateOf("")
    private var loginServer: com.mobileaicoder.auth.OpenRouterAuth.CallbackServer? = null
    /** Opens the browser login; when the user is back, the app has an OpenRouter key and a working account. */
    fun loginWithOpenRouter() {
        if (loginBusy) return
        val pkce = com.mobileaicoder.auth.OpenRouterAuth.newPkce()
        val server = try { com.mobileaicoder.auth.OpenRouterAuth.CallbackServer() } catch (e: Exception) { loginStatus = "Could not start the login: ${e.message}"; return }
        loginServer = server; loginBusy = true; loginStatus = "Log in in your browser, then come back here…"
        com.mobileaicoder.ui.openInBrowser(app, com.mobileaicoder.auth.OpenRouterAuth.loginUrl(server.url, pkce))
        scope.launch {
            try {
                val code = withContext(Dispatchers.IO) { server.awaitCode() }
                if (code == null) { loginStatus = "Login was not finished. Tap the button to try again."; return@launch }
                loginStatus = "Almost done…"
                val key = withContext(Dispatchers.IO) { com.mobileaicoder.auth.OpenRouterAuth.exchange(code, pkce) }
                val kind = ProviderKind.OPENROUTER
                accounts.removeAll { it.kind == kind && it.label.startsWith("OpenRouter (logged in") }
                addAccount(Account("", "OpenRouter (logged in)", kind, kind.defaultBaseUrl, kind.defaultModel, key, Tier.STRONG)); activate(accounts.last().id)
                loginStatus = "Logged in ✓ — you can now chat with many AIs. Pick a model under More → Accounts, or leave it automatic."
                notice = "Logged in"
            } catch (e: Exception) { loginStatus = "Login failed: ${com.mobileaicoder.util.Net.explain(e.message).take(200)}"; logProblem("Browser login failed", e.message.orEmpty()) }
            finally { loginBusy = false; server.close(); loginServer = null }
        }
    }
    fun cancelLogin() { loginServer?.close(); loginBusy = false; loginStatus = "Login cancelled." }

    // ---- images & voice ----
    var imageBytes by mutableStateOf<ByteArray?>(null)
    var imageStatus by mutableStateOf("")
    var imageBusy by mutableStateOf(false)
    private fun imageSetup(): Pair<Account, String>? { val a = roleAccountFor(Role.IMAGE) ?: return null; val m = roleModelFor(Role.IMAGE, a); return if (m.isBlank()) null else a to m }
    val imageConfigured: Boolean get() = (imageIsLocal && localImageActiveSpec() != null) || imageSetup() != null

    // ---- local picture AI (stable-diffusion.cpp) ----
    val LOCAL_IMAGE_ID = "local-image"
    private val imageRunner = LocalImageRunner(File(app.applicationInfo.nativeLibraryDir, "libsd.so"))
    private val imageDir = File(base, "models/images").also { it.mkdirs() }
    val localImageSupported: Boolean get() = imageRunner.available && NativeBins.hasDotprod(NativeBins.cpuInfo())
    val imageIsLocal: Boolean get() = roleAccount[Role.IMAGE] == LOCAL_IMAGE_ID
    var localImageStatus by mutableStateOf("")
    var localImageProgress by mutableIntStateOf(-1)
    var localImageBusy by mutableStateOf(false)
    var localImageActive by mutableStateOf<String?>(null)     // id of the picture model used for "On this phone"
    fun imageFile(spec: ImageModelSpec) = File(imageDir, spec.fileName)
    fun imageInstalled(spec: ImageModelSpec) = LocalModels.looksLikeGguf(imageFile(spec))
    fun localImageActiveSpec(): ImageModelSpec? = LocalImageModels.all.firstOrNull { it.id == localImageActive && imageInstalled(it) } ?: LocalImageModels.all.firstOrNull { imageInstalled(it) }
    /** Which AI makes pictures, in plain words. */
    fun imageLabel(): String = when {
        imageIsLocal -> localImageActiveSpec()?.let { "On this phone · ${it.label}" } ?: "On this phone · no picture model installed (More → Local AI)"
        else -> imageSetup()?.let { "${it.first.label} · ${it.second}" } ?: "not set (More → Which AI for what)"
    }
    fun useLocalImageAi(spec: ImageModelSpec?) { spec?.let { localImageActive = it.id; store.put("localimg", it.id) }; assignRole(Role.IMAGE, LOCAL_IMAGE_ID) }
    fun downloadImageModel(spec: ImageModelSpec): Job? {
        if (localImageBusy) return null
        if (!localImageSupported) { localImageStatus = "Picture AI on this phone needs a recent 64-bit ARM phone."; return null }
        localImageBusy = true; refreshBackground()
        return scope.launch {
            try {
                val f = imageFile(spec)
                if (!LocalModels.looksLikeGguf(f)) {
                    localImageStatus = "Downloading ${spec.label} (~${spec.sizeMb} MB). You can leave the app; it keeps going."
                    withContext(Dispatchers.IO) { ModelDownloader().download(LocalImageModels.resolveUrl(spec), f, expectedBytes = spec.sizeMb * 1_000_000L, retries = 3) { d, t -> if (t > 0) localImageProgress = (d * 100 / t).toInt() } }
                }
                useLocalImageAi(spec); localImageStatus = "Ready — ${spec.label} is now your Photo AI."
            } catch (e: Exception) { localImageStatus = "Failed: ${e.message?.take(200)}"; logProblem("Picture model download failed (${spec.label})", e.stackTraceToString().take(1500)) } finally { localImageBusy = false; localImageProgress = -1; refreshBackground() }
        }
    }
    fun deleteImageModel(spec: ImageModelSpec) {
        imageFile(spec).delete(); File(imageFile(spec).path + ".part").delete()
        if (localImageActive == spec.id) localImageActive = null
        if (imageIsLocal && localImageActiveSpec() == null) assignRole(Role.IMAGE, null)
        localImageStatus = "Removed ${spec.label}."
    }
    private suspend fun generate(prompt: String): ByteArray {
        if (imageIsLocal) {
            val spec = localImageActiveSpec() ?: throw IllegalStateException("No picture model on this phone yet: More → Local AI → Picture AI")
            return withContext(Dispatchers.IO) {
                imageRunner.generate(imageFile(spec), prompt, spec, localSettings.threads, File(base, "cache")) { l -> imageStatus = "Making the picture… $l"; localImageStatus = "Making the picture… $l" }
            }
        }
        val (a, m) = imageSetup() ?: throw IllegalStateException("Choose a Photo AI first (More → AI roles)")
        return ImageClient(a.baseUrl, a.apiKey, m).generate(prompt)
    }

    fun makeImage(prompt: String) {
        if (imageBusy) return
        imageBusy = true; imageStatus = "Creating your picture…"
        scope.launch {
            try {
                val bytes = generate(prompt); imageBytes = bytes
                val name = prompt.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(30).ifBlank { "image" } + "-" + System.currentTimeMillis() % 10000 + ".png"
                val f = withContext(Dispatchers.IO) { File(imagesDir, name).also { it.writeBytes(bytes) } }
                val saved = withContext(Dispatchers.IO) { if (autoSave) Storage.saveToPhone(app, f, "images", name) else null }
                imageStatus = if (saved != null) "Done. Saved to $saved" else "Done."
                lastImage = f
            } catch (e: Exception) { imageStatus = "Failed: ${e.message?.take(200)}"; logProblem("Picture generation failed", e.message.orEmpty()) } finally { imageBusy = false }
        }
    }
    var lastImage: File? = null
    fun shareLastImage() { lastImage?.let { com.mobileaicoder.util.safeStart(app, Storage.shareIntent(app, it)) { m -> notice = m } } }
    fun saveImageToProject() {
        val f = lastImage ?: return; val ws = workspace ?: return
        runCatching { ws.writeBytes("images/${f.name}", f.readBytes()); fsVersion++; notice = "Saved to project: images/${f.name}" }.onFailure { notice = it.message }
    }

    fun speak(text: String) {
        val a = roleAccountFor(Role.VOICE)
        val m = a?.let { roleModelFor(Role.VOICE, it) }.orEmpty()
        if (a != null && m.isNotBlank()) scope.launch {
            try { speaker.playMp3(SpeechClient(a.baseUrl, a.apiKey, m).synthesize(Speaker.clean(text))) } catch (e: Exception) { speaker.speakSystem(text) }
        } else speaker.speakSystem(text)
    }
    fun stopSpeaking() = speaker.stop()

    // ---- on-device AI ----
    private val nativeDir = File(app.applicationInfo.nativeLibraryDir)
    private val localServer = LocalServer(File(nativeDir, "libllamaserver.so"))
    val cores: Int = Runtime.getRuntime().availableProcessors()
    var localSettings by mutableStateOf(LocalSettings())
    var localStatus by mutableStateOf("")
    var localProgress by mutableStateOf(-1)
    var localBusy by mutableStateOf(false)
    var localActiveModel by mutableStateOf<String?>(null)
    var localBackendLabel by mutableStateOf("")
    val localFiles = mutableStateListOf<File>()
    val localSupported: Boolean get() = localServer.available
    val totalRamBytes: Long by lazy { android.app.ActivityManager.MemoryInfo().also { (app.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(it) }.totalMem }
    fun gpuBinaryPresent() = File(nativeDir, "libllamaserver_vk.so").isFile
    fun cpuDescription() = if (NativeBins.hasDotprod(NativeBins.cpuInfo())) "fast CPU build (dot-product)" else "compatible CPU build"
    fun localSpec(category: String = "Chat"): LocalModelSpec = LocalModels.recommended(totalRamBytes, category)
    private fun categoryOf(f: File) = LocalModels.all.firstOrNull { fileOf(it).name == f.name }?.category ?: "Chat"
    /** Small models (under about 1.5 GB) make more mistakes; the UI warns about them. */
    /** The on-phone model a chat uses: the one picked for the chat, else a model of the right kind, else whatever is loaded or installed. */
    fun preferredLocalFile(kind: Session.Kind, sess: Session?): File? {
        val want = if (kind == Session.Kind.CODE) "Code" else "Chat"
        return localFiles.firstOrNull { it.name == sess?.localOverride } ?: localFiles.filter { categoryOf(it) == want }.maxByOrNull { it.length() }
            ?: localFiles.firstOrNull { it.name == localActiveModel } ?: localFiles.maxByOrNull { it.length() }
    }
    /** True when a chat would use an on-phone model of the wrong kind (a coder model for normal chat). */
    fun localKindMismatch(kind: Session.Kind, sess: Session?): Boolean = preferredLocalFile(kind, sess)?.let { categoryOf(it) != (if (kind == Session.Kind.CODE) "Code" else "Chat") } ?: false
    /** Which AI answers in this kind of chat, in plain words (also names the on-phone model). */
    fun aiLabel(kind: Session.Kind, sess: Session? = null): String {
        val role = if (kind == Session.Kind.CODE) Role.CODE else Role.CHAT
        val a = accounts.firstOrNull { it.id == sess?.accountOverride } ?: roleAccountFor(role) ?: activeAccount ?: return "No AI connected"
        if (a.kind != ProviderKind.LOCAL_PHONE) return "${a.label} · ${if (a.id == sess?.accountOverride) sess.modelOverride ?: a.model else a.model}"
        val f = preferredLocalFile(kind, sess)
        val name = f?.let { fl -> LocalModels.all.firstOrNull { fileOf(it).name == fl.name }?.label ?: fl.name } ?: "no model installed"
        return "On this phone · $name"
    }
    private val OPENROUTER_FREE = "meta-llama/llama-3.3-70b-instruct:free"
    private val OPENROUTER_MODELS = listOf("Claude Sonnet" to "anthropic/claude-sonnet-4.5", "GPT" to "openai/gpt-4.1", "Gemini Flash (cheap)" to "google/gemini-2.5-flash", "DeepSeek (cheap)" to "deepseek/deepseek-chat", "Llama 3.3 70B (free)" to "meta-llama/llama-3.3-70b-instruct:free")
    /** Everything the user can pick in a chat: cloud AIs and installed on-phone models. */
    class AiChoice(val label: String, val accountId: String, val localFile: String?, val model: String? = null)
    fun aiChoices(): List<AiChoice> = buildList {
        accounts.filter { it.kind != ProviderKind.LOCAL_PHONE }.forEach { a ->
            if (a.kind == ProviderKind.OPENROUTER) OPENROUTER_MODELS.forEach { (label, model) -> add(AiChoice("$label (OpenRouter)", a.id, null, model)) }
            else add(AiChoice("${a.label} · ${a.model}", a.id, null))
        }
        accounts.firstOrNull { it.kind == ProviderKind.LOCAL_PHONE }?.let { loc ->
            localFiles.forEach { f -> add(AiChoice("On this phone · " + (LocalModels.all.firstOrNull { fileOf(it).name == f.name }?.label ?: f.name), loc.id, f.name)) }
        }
    }
    fun chooseAi(s: Session, c: AiChoice?) { s.accountOverride = c?.accountId; s.localOverride = c?.localFile; s.modelOverride = c?.model }
    fun localActiveSmall(): Boolean = localFiles.firstOrNull { it.name == localActiveModel }?.let { it.length() < 1_500_000_000L } ?: false
    fun refreshLocalFiles() { localFiles.clear(); localFiles.addAll(modelsDir.listFiles()?.filter { it.name.endsWith(".gguf") && LocalModels.looksLikeGguf(it) }?.sortedBy { it.name }.orEmpty()) }
    fun fileOf(spec: LocalModelSpec) = File(modelsDir, spec.fileName)
    val localInstalled: Boolean get() = localFiles.isNotEmpty()
    fun changeLocalSettings(s: LocalSettings, restart: Boolean = true) {
        localSettings = s; store.put("localcfg", json.encodeToString(s))
        if (restart && localActiveModel != null && !localBusy) localFiles.firstOrNull { it.name == localActiveModel }?.let { startLocal(it) }
    }

    private suspend fun launchLocalServer(file: File): String? = withContext(Dispatchers.IO) {
        var (exe, label) = NativeBins.choose(nativeDir, localSettings.gpu)
        localServer.start(file, localSettings, exe)
        var err = localServer.waitHealthy(if (localSettings.gpu) 120_000 else 240_000)
        if (err != null && localSettings.gpu) {
            localServer.stop(); val (cpu, cpuLabel) = NativeBins.choose(nativeDir, false)
            localServer.start(file, localSettings.copy(gpu = false), cpu); err = localServer.waitHealthy(); label = "$cpuLabel (GPU failed, fell back)"
        }
        if (err == null) { localBackendLabel = label; localActiveModel = file.name }
        err
    }

    private fun ensureLocalAccount() {
        if (accounts.none { it.kind == ProviderKind.LOCAL_PHONE }) { addAccount(Account("", "On this phone", ProviderKind.LOCAL_PHONE, LocalModels.BASE_URL, "local", "", Tier.FAST)); activate(accounts.last().id) }
    }

    /** Starts (loads) a model that is already on the phone. */
    fun startLocal(file: File) {
        if (localBusy) return
        localBusy = true; refreshBackground(); localStatus = "Starting ${file.name}… (the first start can take a minute)"
        scope.launch {
            try {
                val err = launchLocalServer(file)
                if (err != null) localStatus = err else { ensureLocalAccount(); localStatus = "Ready — running on ${localBackendLabel}." }
            } catch (e: Exception) { localStatus = "Failed: ${e.message?.take(160)}" } finally { localBusy = false; refreshBackground() }
        }
    }

    /** One tap: download (resumable, continues in the background), start, and connect. */
    fun installLocalModel(spec: LocalModelSpec = localSpec(), start: Boolean = true): Job? {
        if (localBusy) return null
        if (!localSupported) { localStatus = "On-device AI needs a 64-bit ARM phone; this device is not supported."; return null }
        localBusy = true; refreshBackground()
        return scope.launch {
            try {
                val file = fileOf(spec)
                if (!LocalModels.looksLikeGguf(file)) {
                    localStatus = "Downloading ${spec.label} (~${spec.sizeMb} MB). You can leave the app; it keeps going."
                    withContext(Dispatchers.IO) { ModelDownloader().download(LocalModels.resolveUrl(spec), file, expectedBytes = spec.sizeMb * 1_000_000L, retries = 3) { d, t -> if (t > 0) { val p = (d * 100 / t).toInt(); if (p != localProgress) { localProgress = p; if (p % 5 == 0) refreshBackground() } } } }
                    refreshLocalFiles()
                }
                if (!start) { localProgress = -1; ensureLocalAccount(); localStatus = "Downloaded ${spec.label}."; return@launch }
                localProgress = -1; localStatus = "Starting the model… (the first start can take a minute)"
                val err = launchLocalServer(file)
                if (err != null) { localStatus = err; return@launch }
                ensureLocalAccount(); localStatus = "Ready — the AI now runs on this phone (${localBackendLabel})."
            } catch (e: Exception) { localProgress = -1; localStatus = "Failed: ${e.message?.take(160)}"; logProblem("On-phone model install/start failed (${spec.label})", e.stackTraceToString().take(1500)) } finally { localBusy = false; localProgress = -1; refreshBackground() }
        }
    }
    fun importLocalModel(fileName: String, input: InputStream) = scope.launch {
        localStatus = "Importing…"
        try {
            val name = fileName.substringAfterLast('/').let { if (it.endsWith(".gguf")) it else "$it.gguf" }
            val f = File(modelsDir, name)
            withContext(Dispatchers.IO) { input.use { i -> f.outputStream().use { i.copyTo(it) } } }
            if (!LocalModels.looksLikeGguf(f)) { f.delete(); localStatus = "That file is not a GGUF model." } else { refreshLocalFiles(); localStatus = "Imported $name" }
        } catch (e: Exception) { localStatus = "Import failed: ${e.message?.take(120)}" }
    }
    fun deleteLocalModel(file: File) {
        if (localActiveModel == file.name) { localServer.stop(); localActiveModel = null }
        file.delete(); File(file.path + ".part").delete(); refreshLocalFiles()
        if (localFiles.isEmpty()) accounts.filter { it.kind == ProviderKind.LOCAL_PHONE }.forEach { removeAccount(it.id) }
        localStatus = "Model removed."
    }
    fun stopLocal() { localServer.stop(); localActiveModel = null; localStatus = "Stopped."; refreshBackground() }

    /**
     * Makes sure the right on-device model is loaded for this chat: a chat model for Chats, a coder model for Code.
     * Android may have stopped the model while the app was away, so it is restarted here. Never throws.
     */
    private suspend fun ensureLocalRunning(s: Session): String? = withContext(Dispatchers.IO) {
        try {
            val want = if (s.kind == Session.Kind.CODE) "Code" else "Chat"
            val preferred = preferredLocalFile(s.kind, s) ?: return@withContext "The on-phone model is not installed. Open More → Local AI."
            if (localServer.isHealthy() && (localActiveModel == preferred.name || localActiveModel == null)) return@withContext null
            s.action = "Loading the on-phone model…"; s.log("Loading ${preferred.name}${if (localActiveModel != null && localActiveModel != preferred.name) " (better suited for ${want.lowercase()})" else ""}")
            launchLocalServer(preferred)
        } catch (e: Exception) { "The on-phone model could not be started: ${e.message?.take(160)}" }
    }

    // ---- setup & components: find what is missing and install it in one go ----
    class SetupItem(val id: String, val label: String, val sizeMb: Int, val installed: Boolean, val note: String)
    val setupSelected = mutableStateMapOf<String, Boolean>()
    var setupBusy by mutableStateOf(false)
    var setupStatus by mutableStateOf("")
    fun setupItems(): List<SetupItem> {
        val chat = localSpec("Chat"); val code = localSpec("Code"); val img = LocalImageModels.all[0]
        return listOf(
            SetupItem("chat", "Chat AI on this phone: ${chat.label}", chat.sizeMb, LocalModels.looksLikeGguf(fileOf(chat)), "Answers questions without internet"),
            SetupItem("code", "Code AI on this phone: ${code.label}", code.sizeMb, LocalModels.looksLikeGguf(fileOf(code)), "Helps build projects without internet"),
            SetupItem("image", "Picture AI on this phone: ${img.label}", img.sizeMb, imageInstalled(img), "Draws pictures without internet"),
        )
    }
    fun setupMissingCount() = setupItems().count { !it.installed }
    fun isSetupSelected(i: SetupItem) = !i.installed && (setupSelected[i.id] ?: (i.id != "code"))
    fun onWifi(): Boolean = runCatching { val cm = app.getSystemService(android.net.ConnectivityManager::class.java); cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true }.getOrDefault(false)
    /** Downloads every selected, missing component one after the other (resumable, keeps going in the background). */
    fun installSetup() {
        if (setupBusy) return
        val todo = setupItems().filter { isSetupSelected(it) }
        if (todo.isEmpty()) { setupStatus = "Nothing selected."; return }
        setupBusy = true; setupStatus = "Starting…"
        scope.launch {
            val problems = mutableListOf<String>()
            try {
                todo.forEachIndexed { i, it ->
                    setupStatus = "(${i + 1}/${todo.size}) Installing: ${it.label}"
                    val job = when (it.id) { "chat" -> installLocalModel(localSpec("Chat"), start = false); "code" -> installLocalModel(localSpec("Code"), start = false); else -> downloadImageModel(LocalImageModels.all[0]) }
                    if (job == null) problems += "${it.label}: busy or not supported" else job.join()
                    val st = if (it.id == "image") localImageStatus else localStatus
                    if (st.startsWith("Failed") || st.contains("not enough", true) || st.contains("Not enough")) problems += "${it.label}: $st"
                }
            } finally {
                setupBusy = false
                setupStatus = if (problems.isEmpty()) "All done. Everything you selected is installed." else "Finished with problems:\n" + problems.joinToString("\n")
            }
        }
    }

    // ---- background work (foreground service) ----
    fun refreshBackground() {
        val running = sessionList.filter { it.running }
        val text = when {
            localBusy && localProgress >= 0 -> "Downloading AI model… $localProgress%"
            localBusy -> "Starting on-device AI…"
            localImageBusy && localImageProgress >= 0 -> "Downloading picture model… $localImageProgress%"
            imageBusy && imageIsLocal -> "Making a picture on this phone…"
            running.isNotEmpty() -> (if (running.size > 1) "${running.size} chats working · " else "") + running.first().action.ifBlank { "Working…" }
            localActiveModel != null && localSettings.keepRunning -> "On-device AI is running"
            else -> null
        }
        KeepAliveService.set(app, text)
    }

    // ---- agent ----
    private suspend fun buildExtras(s: Session, ws: Workspace): List<ExtraTool> = withContext(Dispatchers.IO) {
        val l = mutableListOf<ExtraTool>()
        val sm = SkillManager(globalSkills, s.dir); if (sm.enabled().isNotEmpty()) l += LoadSkillTool(sm)
        val g = GitManager(ws.root); l += GitStatusTool(g); l += GitDiffTool(g); l += GitCommitTool(g)
        if (adbReady()) l += AdbTool(adbLabel()) { c -> adbShell(c) }
        if (imageConfigured) l += GenerateImageTool(ws) { p -> generate(p) }
        mcpServers.filter { it.enabled }.forEach { m ->
            try { val c = mcpClients.getOrPut(m.id) { McpClient(m) }; c.listTools().forEach { l += McpToolAdapter(c, m, it) } }
            catch (e: Exception) { s.lines += ChatLine(ChatLine.Kind.ERROR, "MCP '${m.name}' unavailable: ${e.message?.take(120)}") }
        }
        l
    }

    fun send(s: Session, text: String) {
        if (s.running || text.isBlank()) return
        if (accounts.isEmpty()) { notice = "Add an AI account first (Chat tab)"; return }
        val role = if (s.kind == Session.Kind.CODE) Role.CODE else Role.CHAT
        val order0 = Router.order(accounts.toList(), s.accountOverride?.takeIf { id -> accounts.any { it.id == id } } ?: roleAccount[role] ?: activeAccountId, text, s.mode, routing)
        val order1 = order0.mapIndexed { i, a -> if (i == 0 && a.kind == ProviderKind.OPENROUTER && s.modelOverride != null && a.id == s.accountOverride) a.copy(model = s.modelOverride!!) else a }
        // if a paid OpenRouter model cannot be used (no credit, bad key), try a free model of the same login before anything else
        val explicit = s.accountOverride != null     // the user picked an AI: it stays, the app never switches behind their back
        val chain = order1.flatMap { a -> if (a.kind == ProviderKind.OPENROUTER && !a.model.endsWith(":free")) listOf(a, a.copy(id = a.id + "-free", label = a.label + " (free model)", model = OPENROUTER_FREE)) else listOf(a) }
        val order = if (explicit) chain.take(1) else Router.prioritize(chain) { isUnavailable(it) }
        val ws = Workspace(s.dir)
        s.lines += ChatLine(ChatLine.Kind.USER, text); s.running = true; s.changed.clear(); s.action = "Thinking…"; s.log("You: ${text.take(80)}"); refreshBackground()
        val mark = s.history.size
        val shown = linkedSetOf<String>()
        s.job = scope.launch {
            try {
                val provider = FallbackProvider(order, { s.lines += ChatLine(ChatLine.Kind.TOOL, "↪ $it"); s.log(it) }, onFail = { a, e -> markUnavailable(a, e) }, prepare = { a ->
                    if (a.kind == ProviderKind.LOCAL_PHONE) ensureLocalRunning(s)?.let { throw ProviderException(it) }   // an on-phone fallback starts the model by itself
                })
                if (order.first().kind == ProviderKind.LOCAL_PHONE) ensureLocalRunning(s)?.let { s.lines += ChatLine(ChatLine.Kind.ERROR, it); return@launch }
                s.log("Using ${aiLabel(s.kind, s)}")
                if (order.first().kind == ProviderKind.LOCAL_PHONE) s.lines += ChatLine(ChatLine.Kind.TOOL, "▸ ${aiLabel(s.kind, s)}")
                val code = s.kind == Session.Kind.CODE
                val members = teamMembers()
                if (!code && teamMode != TeamMode.OFF && !teamPossible()) s.lines += ChatLine(ChatLine.Kind.TOOL, "▸ Team needs two different AIs. Log in to another AI in the Login tab; answering with one AI for now.")
                if (!code && teamMode != TeamMode.OFF && teamPossible()) {
                    val persona = Personas.find(s.persona, customPersonas.toList())?.prompt.orEmpty()
                    s.history += Msg.User(text)
                    val finalText = TeamChat.run(teamMode, members.map { (a, label) -> label to (if (a.kind == ProviderKind.LOCAL_PHONE) PreparedProvider(a.toProvider()) { ensureLocalRunning(s)?.let { m -> throw ProviderException(m) } } else ReportingProvider(a.toProvider()) { e -> markUnavailable(a, e) }) }, "You are a friendly, concise assistant. Reply in the user's language. $persona", s.history.toList(), text,
                        onStep = { st -> s.action = st; s.log(st); refreshBackground() },
                        onShow = { sh -> s.lines += when (sh.kind) {
                            ShowKind.ANSWER -> ChatLine(ChatLine.Kind.AI, sh.text)
                            ShowKind.DRAFT -> ChatLine(ChatLine.Kind.TOOL, "✎ Draft by ${sh.who}:\n${sh.text.take(600)}")
                            ShowKind.FINAL -> ChatLine(ChatLine.Kind.AI, sh.text)
                            ShowKind.CHECK_OK -> ChatLine(ChatLine.Kind.TOOL, "✓ Checked by ${sh.who}")
                            ShowKind.CHECK_NOTE -> ChatLine(ChatLine.Kind.TOOL, "⚠ ${sh.who} suggests:\n${sh.text}")
                            ShowKind.ALT -> if (sh.text.startsWith("Failed")) ChatLine(ChatLine.Kind.TOOL, "↪ ${sh.who} could not answer (${sh.text.removePrefix("Failed: ").take(80)})") else ChatLine(ChatLine.Kind.AI, "【${sh.who}】\n${sh.text}") } })
                    s.history += Msg.Assistant(finalText, emptyList())
                    if (speakAnswers) speak(finalText)
                    return@launch
                }
                val extras = if (code) buildExtras(s, ws) else emptyList()
                val idx = if (code) SkillManager(globalSkills, s.dir).promptIndex() else ""
                var lastAnswer = ""
                AgentEngine(provider, ws, extras, idx, roles = Personas.promptMap(customPersonas.toList()), persona = Personas.find(s.persona, customPersonas.toList())?.prompt, contextHint = if (code && order.first().kind == ProviderKind.LOCAL_PHONE) withContext(Dispatchers.IO) { ws.contextSnapshot() } else "").run(s.history, text, s.mode, approve = { desc ->
                    if (autoEdit && (desc.startsWith("Create ") || desc.startsWith("Overwrite ") || desc.startsWith("Edit "))) return@run true
                    val a = Approval(desc, CompletableDeferred()); s.approval = a; s.action = "Waiting for your approval"; s.log("Waiting for approval: ${desc.lineSequence().first().take(60)}"); refreshBackground()
                    try { a.result.await() } finally { s.approval = null }
                }) { e ->
                    when (e) {
                        is AgentEvent.Thinking -> { s.action = "Thinking… (step ${e.step})"; s.log("Thinking (step ${e.step})") }
                        is AgentEvent.Say -> { s.lines += ChatLine(ChatLine.Kind.AI, e.text); lastAnswer = e.text; s.log("Answered") }
                        is AgentEvent.ToolStart -> { s.action = "Running ${e.name}"; s.lines += ChatLine(ChatLine.Kind.TOOL, "▸ ${e.name} ${e.summary}"); s.log("Tool: ${e.name}")
                            if (e.name in setOf("write_file", "edit_file", "generate_image")) e.args["path"]?.jsonPrimitive?.content?.let { p -> s.changed += p } }
                        is AgentEvent.ToolEnd -> { s.lines += ChatLine(if (e.isError) ChatLine.Kind.ERROR else ChatLine.Kind.TOOL, e.output.take(600)); s.log(if (e.isError) "Tool failed" else "Tool done")
                          }
                        is AgentEvent.Failed -> { s.lines += ChatLine(ChatLine.Kind.ERROR, e.message); s.log("Failed: ${e.message.take(80)}"); logProblem("AI request failed (${aiLabel(s.kind, s)})", e.message) }
                    }
                    fsVersion++; refreshBackground()
                }
                if (speakAnswers && lastAnswer.isNotBlank()) speak(lastAnswer)
                if (code && s.changed.isNotEmpty()) addSummary(s, ws)
                if (code && autoSave && s.changed.isNotEmpty()) autoExport(s, ws)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { s.lines += ChatLine(ChatLine.Kind.ERROR, (if (e is ProviderException) "No AI could answer: " else "Something went wrong: ") + (e.message?.take(240) ?: e.javaClass.simpleName) + (if (e is ProviderException && s.accountOverride != null) "\nYou chose this AI yourself, so the app did not switch. Choose \"Automatic\" in the AI menu to let it pick another one." else "") + (if (e is ProviderException && !localInstalled) "\nTip: install the AI on this phone (More → Setup & components) so there is always a fallback that needs no credit or internet." else "")); s.log("Error: ${e.message?.take(80)}"); logProblem("Chat error", e.stackTraceToString().take(1500)) }
            finally {
                // never leave a dangling tool_use in the history that the API would reject next turn
                if (s.history.lastOrNull() is Msg.Assistant && (s.history.last() as Msg.Assistant).toolCalls.isNotEmpty()) while (s.history.size > mark) s.history.removeAt(s.history.size - 1)
                s.running = false; s.approval = null; s.action = ""
                withContext(NonCancellable + Dispatchers.IO) { runCatching { SessionStore.save(s.dir, s.history, s.lines.map { StoredLine(it.kind.name, it.text) }) } }
                refreshBackground()
            }
        }
    }

    /** One card at the end of a build: what was made, a one-tap "Open website" and the project folder. */
    private fun addSummary(s: Session, ws: Workspace) {
        val files = s.changed.toList()
        val html = files.filter { it.endsWith(".html", true) || it.endsWith(".htm", true) }
        val entry = when { File(s.dir, "index.html").isFile -> "index.html"; html.isNotEmpty() -> html.first(); else -> "" }
        s.lines += ChatLine(ChatLine.Kind.SUMMARY, entry + "\n" + files.joinToString(","))
    }

    private val siteServers = mutableMapOf<String, com.mobileaicoder.share.LocalWebServer>()
    /** Opens the website of a project in the real browser through a small server on this phone. */
    fun openWebsite(s: Session, entry: String) {
        try {
            val server = synchronized(siteServers) { siteServers.getOrPut(s.name) { com.mobileaicoder.share.LocalWebServer(s.dir) } }
            com.mobileaicoder.ui.openInBrowser(app, "http://localhost:${server.port}/" + entry.trimStart('/'))
        } catch (e: Exception) { notice = "Could not open the website: ${e.message?.take(100)}"; logProblem("Open website failed", e.message.orEmpty()) }
    }
    /** Opens the project's folder in the Files app (Documents/MobileAICoder/<project>). */
    fun openFolder(s: Session) {
        val path = "Documents/MobileAICoder/${s.name}"
        val uri = android.net.Uri.parse("content://com.android.externalstorage.documents/document/primary%3A" + android.net.Uri.encode(path))
        com.mobileaicoder.util.safeStart(app, android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, "vnd.android.document/directory")) { notice = "Your files are in $path — open your Files app." }
    }

    /** Copies what this run created or changed into Documents/MobileAICoder/<project>/… automatically. */
    private suspend fun autoExport(s: Session, ws: Workspace) = withContext(Dispatchers.IO) {
        var n = 0
        s.changed.toList().forEach { rel ->
            val f = runCatching { ws.resolve(rel) }.getOrNull()?.takeIf { it.isFile } ?: return@forEach
            runCatching { Storage.saveToPhone(app, f, "${s.name}/${rel.substringBeforeLast('/', "")}", f.name); n++ }
        }
        if (n > 0) { s.lines += ChatLine(ChatLine.Kind.TOOL, "📁 Saved $n file(s) to Documents/MobileAICoder/${s.name}"); s.log("Saved $n files to Downloads") }
    }

    fun stop(s: Session) { s.job?.cancel(); s.approval?.result?.complete(false) }
    fun answer(s: Session, allow: Boolean) { s.approval?.result?.complete(allow) }
    fun undo() { val ws = workspace ?: return; notice = ws.undoLast() ?: "Nothing to undo"; fsVersion++ }

    // ---- terminal ----
    fun runTerminal(cmd: String) {
        val ws = workspace ?: run { notice = "Open a project first"; return }
        terminal += "$ $cmd"
        scope.launch {
            terminal += withContext(Dispatchers.IO) {
                runCatching { if (cmd.trim() == "adb" || cmd.trim().startsWith("adb ")) adbCommand(cmd) else ws.run(cmd, 120) }.getOrElse { "Error: ${it.message}" }
            }
            fsVersion++
        }
    }

    // ---- in-app update ----
    fun currentVersion(): Pair<Int, String> {
        val pi = app.packageManager.getPackageInfo(app.packageName, 0)
        return pi.longVersionCode.toInt() to (pi.versionName ?: "")
    }
    fun checkUpdate(silent: Boolean) {
        scope.launch {
            if (!silent) updateStatus = "Checking…"
            try {
                val info = withContext(Dispatchers.IO) { Updater.check(currentVersion().first) }
                update = info; updateDismissed = false; updateFile = null
                if (!silent) updateStatus = if (info == null) "You have the latest version (${currentVersion().second})." else "Version ${info.versionName} is available."
            } catch (e: Exception) { if (!silent) updateStatus = "Could not check: ${e.message?.take(100)}" }
        }
    }
    fun downloadAndInstall() {
        val info = update ?: return
        scope.launch {
            try {
                var f = updateFile
                if (f == null || !f.exists()) {
                    f = File(app.cacheDir, "updates/update.apk"); updateProgress = 0; updateStatus = "Downloading…"
                    withContext(Dispatchers.IO) { Updater.download(info, f, onProgress = { updateProgress = it }) }
                    updateFile = f
                }
                updateProgress = -1
                if (!app.packageManager.canRequestPackageInstalls()) {
                    updateStatus = "Allow \"install unknown apps\" for Mobile AI Coder in the screen that opens, go back, then tap Install again."
                    com.mobileaicoder.util.safeStart(app, android.content.Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:${app.packageName}")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) { notice = it }
                    return@launch
                }
                val uri = androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", f)
                com.mobileaicoder.util.safeStart(app, android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)) { updateStatus = it }
                updateStatus = "Tap Install in the Android screen. Your projects and keys are kept."
            } catch (e: Exception) { updateProgress = -1; updateStatus = "Update failed: ${e.message?.take(150)}" }
        }
    }

    init { bootstrap() }
}
