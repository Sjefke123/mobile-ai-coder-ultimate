package com.mobileaicoder.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mobileaicoder.adb.AdbClient
import com.mobileaicoder.adb.AdbTool
import com.mobileaicoder.agent.*
import com.mobileaicoder.git.GitManager
import com.mobileaicoder.local.LocalModelSpec
import com.mobileaicoder.local.LocalModels
import com.mobileaicoder.local.LocalServer
import com.mobileaicoder.local.ModelDownloader
import com.mobileaicoder.mcp.McpClient
import com.mobileaicoder.mcp.McpServer
import com.mobileaicoder.providers.*
import com.mobileaicoder.security.SecureStore
import com.mobileaicoder.skills.SkillManager
import com.mobileaicoder.update.UpdateInfo
import com.mobileaicoder.update.Updater
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyPair
import java.util.UUID

data class ChatLine(val kind: Kind, val text: String) { enum class Kind { USER, AI, TOOL, ERROR } }
class Approval(val description: String, val result: CompletableDeferred<Boolean>)

class AppState(app: Application) : AndroidViewModel(app) {
    private val store = SecureStore(app)
    private val json = Json { ignoreUnknownKeys = true }
    private val base = File(app.filesDir, "MobileAICoder")
    private val projectsDir = File(base, "projects").also { it.mkdirs() }
    private val globalSkills = File(base, "skills").also { it.mkdirs() }

    val accounts = mutableStateListOf<Account>()
    var activeAccountId by mutableStateOf<String?>(null)
    var routing by mutableStateOf(RoutingConfig())
    val projects = mutableStateListOf<String>()
    var currentProject by mutableStateOf<String?>(null)
    val chat = mutableStateListOf<ChatLine>()
    var running by mutableStateOf(false)
    var mode by mutableStateOf(Mode.AGENT)
    var approval by mutableStateOf<Approval?>(null)
    var notice by mutableStateOf<String?>(null)
    val terminal = mutableStateListOf<String>()
    var autoEdit by mutableStateOf(true)
    var gitToken by mutableStateOf("")
    val mcpServers = mutableStateListOf<McpServer>()
    val mcpStatus = mutableStateMapOf<String, String>()
    var adbTarget by mutableStateOf<String?>(null)
    var update by mutableStateOf<UpdateInfo?>(null)
    var updateDismissed by mutableStateOf(false)
    var updateStatus by mutableStateOf("")
    var updateProgress by mutableStateOf(-1)
    private var updateFile: File? = null
    // ---- on-device model ----
    private val modelsDir = File(base, "models").also { it.mkdirs() }
    private val localServer = LocalServer(File(app.applicationInfo.nativeLibraryDir, "libllamaserver.so"))
    var localStatus by mutableStateOf("")
    var localProgress by mutableStateOf(-1)
    var localBusy by mutableStateOf(false)
    val localSupported: Boolean get() = localServer.available
    fun localSpec(): LocalModelSpec {
        val mi = android.app.ActivityManager.MemoryInfo()
        (getApplication<Application>().getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(mi)
        return LocalModels.recommended(mi.totalMem)
    }
    private fun installedLocalModel(): File? = LocalModels.all.map { File(modelsDir, it.fileName) }.firstOrNull { LocalModels.looksLikeGguf(it) }
    val localInstalled: Boolean get() = installedLocalModel() != null
    var fsVersion by mutableStateOf(0)   // bumped whenever files change so lists refresh

    private val history = mutableListOf<Msg>()
    private var job: Job? = null
    private val mcpClients = mutableMapOf<String, McpClient>()

    init {
        store.get("accounts")?.let { runCatching { accounts.addAll(json.decodeFromString<List<Account>>(it)) } }
        activeAccountId = store.get("active") ?: accounts.firstOrNull()?.id
        store.get("routing")?.split(",")?.let { if (it.size == 2) routing = RoutingConfig(it[0] == "1", it[1] == "1") }
        gitToken = store.get("gittoken").orEmpty()
        store.get("mcp")?.let { runCatching { mcpServers.addAll(json.decodeFromString<List<McpServer>>(it)) } }
        adbTarget = store.get("adbtarget")
        autoEdit = store.get("autoedit") != "0"
        checkUpdate(silent = true)
        refreshProjects()
        // zero-setup: always have a project open
        if (projects.isEmpty()) { File(projectsDir, "my-project").mkdirs(); refreshProjects() }
        openProject(store.get("lastproject")?.takeIf { it in projects } ?: projects.first())
    }

    val activeAccount: Account? get() = accounts.firstOrNull { it.id == activeAccountId }
    val workspace: Workspace? get() = currentProject?.let { Workspace(File(projectsDir, it)) }
    fun projectDir(name: String) = File(projectsDir, name)
    fun skills() = SkillManager(globalSkills, currentProject?.let { File(projectsDir, it) })
    fun git(): GitManager? = currentProject?.let { GitManager(File(projectsDir, it)) }

    // ---- accounts / routing ----
    private fun persistAccounts() { store.put("accounts", json.encodeToString(accounts.toList())); activeAccountId?.let { store.put("active", it) } }
    fun addAccount(a: Account) { accounts += a.copy(id = UUID.randomUUID().toString()); if (activeAccountId == null) activeAccountId = accounts.last().id; persistAccounts() }
    fun removeAccount(id: String) { accounts.removeAll { it.id == id }; if (activeAccountId == id) activeAccountId = accounts.firstOrNull()?.id; persistAccounts() }
    fun activate(id: String) { activeAccountId = id; persistAccounts() }
    fun changeAutoEdit(on: Boolean) { autoEdit = on; store.put("autoedit", if (on) "1" else "0") }

    /** One-step setup: validates the key with a tiny request and only then saves the account. */
    fun quickConnect(kind: ProviderKind, key: String, baseUrl: String = kind.defaultBaseUrl, model: String = kind.defaultModel, onResult: (String, Boolean) -> Unit) {
        val a = Account("", kind.label, kind, baseUrl.trim(), model.trim(), key.trim(), Tier.STRONG)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { a.toProvider().chat("", listOf(Msg.User("Reply with the single word OK.")), emptyList()) }
                addAccount(a); activate(accounts.last().id); onResult("Connected!", true)
            } catch (e: ProviderException) {
                onResult(if (e.httpStatus == 401 || e.httpStatus == 403 || e.httpStatus == 400) "That key was not accepted. Copy it again and paste the whole key." else "Could not connect: ${e.message?.take(120)}", false)
            } catch (e: Exception) { onResult("Could not connect: ${e.message?.take(120)}", false) }
        }
    }

    fun updateRouting(r: RoutingConfig) { routing = r; store.put("routing", (if (r.auto) "1" else "0") + "," + (if (r.fallback) "1" else "0")) }
    fun testAccount(a: Account, onResult: (String) -> Unit) {
        viewModelScope.launch {
            val r = try {
                val reply = withContext(Dispatchers.IO) { a.toProvider().chat("", listOf(Msg.User("Reply with the single word OK.")), emptyList()) }
                "Connected: ${reply.text.take(60).ifBlank { "(empty reply)" }}"
            } catch (e: Exception) { "Failed: ${e.message?.take(200)}" }
            onResult(r)
        }
    }

    // ---- projects ----
    fun refreshProjects() { projects.clear(); projects.addAll(projectsDir.listFiles()?.filter { it.isDirectory }?.map { it.name }?.sorted().orEmpty()) }
    private fun cleanName(n: String) = n.trim().replace(Regex("[^A-Za-z0-9._-]"), "-")
    fun createProject(name: String): Boolean {
        val clean = cleanName(name)
        if (clean.isBlank() || clean.startsWith(".")) { notice = "Invalid project name"; return false }
        if (File(projectsDir, clean).exists()) { notice = "Project already exists"; return false }
        File(projectsDir, clean).mkdirs(); refreshProjects(); openProject(clean); return true
    }
    fun openProject(name: String) {
        store.put("lastproject", name)
        currentProject = name; chat.clear(); history.clear(); terminal.clear(); fsVersion++
        val (h, lines) = SessionStore.load(File(projectsDir, name))
        history.addAll(h); chat.addAll(lines.map { ChatLine(runCatching { ChatLine.Kind.valueOf(it.kind) }.getOrDefault(ChatLine.Kind.AI), it.text) })
    }
    fun deleteProject(name: String) { File(projectsDir, name).deleteRecursively(); if (currentProject == name) currentProject = null; refreshProjects() }
    fun newSession() { workspace?.let { SessionStore.clear(it.root) }; chat.clear(); history.clear() }

    fun exportZip(name: String, out: OutputStream) = viewModelScope.launch(Dispatchers.IO) {
        try { ZipUtil.zip(File(projectsDir, name), out); notice = "Exported $name.zip" } catch (e: Exception) { notice = "Export failed: ${e.message}" } finally { runCatching { out.close() } }
    }
    fun importZip(fileName: String, input: InputStream) = viewModelScope.launch(Dispatchers.IO) {
        var name = cleanName(fileName.removeSuffix(".zip")).ifBlank { "imported" }
        while (File(projectsDir, name).exists()) name += "-1"
        try { val n = ZipUtil.unzip(input, File(projectsDir, name)); notice = "Imported $n files into $name" }
        catch (e: Exception) { File(projectsDir, name).deleteRecursively(); notice = "Import failed: ${e.message}" } finally { runCatching { input.close() } }
        withContext(Dispatchers.Main) { refreshProjects() }
    }
    fun cloneRepo(url: String) = viewModelScope.launch {
        val name = cleanName(url.trimEnd('/').substringAfterLast('/').removeSuffix(".git")).ifBlank { "repo" }
        val dest = File(projectsDir, name)
        if (dest.exists()) { notice = "Project '$name' already exists"; return@launch }
        notice = "Cloning…"
        try { withContext(Dispatchers.IO) { GitManager.clone(url.trim(), dest, gitToken) }; refreshProjects(); openProject(name); notice = "Cloned $name" }
        catch (e: Exception) { dest.deleteRecursively(); notice = "Clone failed: ${e.message?.take(200)}" }
    }

    // ---- git ----
    fun saveGitToken(t: String) { gitToken = t.trim(); store.put("gittoken", gitToken) }
    fun gitOp(block: (GitManager) -> String, onResult: (String) -> Unit) {
        val g = git() ?: run { onResult("Open a project first"); return }
        viewModelScope.launch {
            val r = try { withContext(Dispatchers.IO) { block(g) } } catch (e: Exception) { "Error: ${e.message?.take(300)}" }
            fsVersion++; onResult(r)
        }
    }

    /** One tap: download the recommended model (resumable), start it, and add the account. */
    fun installLocalModel() {
        if (localBusy) return
        if (!localSupported) { localStatus = "On-device AI needs a 64-bit ARM phone; this device is not supported."; return }
        localBusy = true
        viewModelScope.launch {
            try {
                val spec = localSpec()
                var file = installedLocalModel() ?: File(modelsDir, spec.fileName)
                if (!LocalModels.looksLikeGguf(file)) {
                    localStatus = "Downloading ${spec.label} (~${spec.sizeMb} MB). Keep the app open; use Wi-Fi."
                    withContext(Dispatchers.IO) { ModelDownloader().download(LocalModels.resolveUrl(spec), file) { d, t -> if (t > 0) localProgress = (d * 100 / t).toInt() } }
                }
                localProgress = -1; localStatus = "Starting the model… (the first start can take a minute)"
                val err = withContext(Dispatchers.IO) { localServer.start(file, threads = 4); localServer.waitHealthy() }
                if (err != null) { localStatus = err; return@launch }
                if (accounts.none { it.kind == ProviderKind.LOCAL_PHONE }) addAccount(Account("", "On this phone", ProviderKind.LOCAL_PHONE, LocalModels.BASE_URL, "local", "", Tier.FAST))
                activate(accounts.first { it.kind == ProviderKind.LOCAL_PHONE }.id)
                localStatus = "Ready — the AI now runs on this phone."
            } catch (e: Exception) { localProgress = -1; localStatus = "Failed: ${e.message?.take(160)}" }
            finally { localBusy = false }
        }
    }

    fun removeLocalModel() {
        localServer.stop()
        LocalModels.all.forEach { File(modelsDir, it.fileName).delete(); File(modelsDir, it.fileName + ".part").delete() }
        accounts.filter { it.kind == ProviderKind.LOCAL_PHONE }.forEach { removeAccount(it.id) }
        localStatus = "Model removed."
    }

    /** Android may have stopped the model while the app was in the background; bring it back before using it. */
    private suspend fun ensureLocalRunning(): String? = withContext(Dispatchers.IO) {
        if (localServer.isHealthy()) return@withContext null
        val f = installedLocalModel() ?: return@withContext "The on-phone model is not installed. Open More → Accounts to install it."
        chat += ChatLine(ChatLine.Kind.TOOL, "▸ starting the on-phone model…")
        localServer.start(f, threads = 4); localServer.waitHealthy()
    }

    override fun onCleared() { localServer.stop(); super.onCleared() }

    // ---- in-app update ----
    fun currentVersion(): Pair<Int, String> {
        val app = getApplication<Application>()
        val pi = app.packageManager.getPackageInfo(app.packageName, 0)
        return pi.longVersionCode.toInt() to (pi.versionName ?: "")
    }

    fun checkUpdate(silent: Boolean) {
        viewModelScope.launch {
            if (!silent) updateStatus = "Checking…"
            try {
                val info = withContext(Dispatchers.IO) { Updater.check(currentVersion().first) }
                update = info; updateDismissed = false; updateFile = null
                if (!silent) updateStatus = if (info == null) "You have the latest version (${currentVersion().second})." else "Version ${info.versionName} is available."
            } catch (e: Exception) { if (!silent) updateStatus = "Could not check: ${e.message?.take(100)}" }
        }
    }

    /** Downloads (once) and verifies the new APK, then opens Android's installer. */
    fun downloadAndInstall() {
        val info = update ?: return
        val app = getApplication<Application>()
        viewModelScope.launch {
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
                    app.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:${app.packageName}")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    return@launch
                }
                val uri = androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", f)
                app.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION))
                updateStatus = "Tap Install in the Android screen. Your projects and keys are kept."
            } catch (e: Exception) { updateProgress = -1; updateStatus = "Update failed: ${e.message?.take(150)}" }
        }
    }

    // ---- MCP ----
    private fun persistMcp() { store.put("mcp", json.encodeToString(mcpServers.toList())) }
    fun addMcp(name: String, url: String, token: String) { mcpServers += McpServer(UUID.randomUUID().toString(), name.trim().ifBlank { "server" }, url.trim(), token.trim()); persistMcp() }
    fun removeMcp(id: String) { mcpServers.removeAll { it.id == id }; mcpClients.remove(id); persistMcp() }
    fun testMcp(s: McpServer) = viewModelScope.launch {
        mcpStatus[s.id] = "Connecting…"
        mcpStatus[s.id] = try { val c = McpClient(s); val t = withContext(Dispatchers.IO) { c.listTools() }; mcpClients[s.id] = c; "OK · ${t.size} tools: " + t.take(5).joinToString { it.name } }
        catch (e: Exception) { "Failed: ${e.message?.take(150)}" }
    }

    // ---- ADB ----
    private fun adbKey(): KeyPair { store.get("adbkey")?.let { return AdbClient.decodeKey(it) }; val k = AdbClient.generateKey(); store.put("adbkey", AdbClient.encodeKey(k)); return k }
    fun updateAdbTarget(hostPort: String?) { adbTarget = hostPort?.trim()?.takeIf { it.isNotBlank() }; if (adbTarget == null) store.remove("adbtarget") else store.put("adbtarget", adbTarget!!) }
    fun adbShell(cmd: String): String {
        val t = adbTarget ?: throw IllegalStateException("No ADB target. Use: adb connect <host>:<port>")
        val host = t.substringBeforeLast(':'); val port = t.substringAfterLast(':').toIntOrNull() ?: 5555
        return AdbClient(host, port, adbKey()).shell(cmd)
    }
    /** Handles `adb ...` typed in the terminal. */
    private fun adbCommand(line: String): String {
        val args = line.trim().removePrefix("adb").trim()
        return when {
            args.startsWith("connect ") -> { val t = args.removePrefix("connect ").trim().let { if (':' in it) it else "$it:5555" }; updateAdbTarget(t); val who = adbShell("getprop ro.product.model"); "connected to $t ($who)" }
            args == "devices" -> adbTarget?.let { "List of devices attached\n$it\tdevice" } ?: "List of devices attached\n(none — use: adb connect host:port)"
            args == "disconnect" -> { updateAdbTarget(null); "disconnected" }
            args.startsWith("shell ") -> adbShell(args.removePrefix("shell ").trim())
            args == "shell" -> "Interactive shell not supported; use: adb shell <command>"
            else -> "Supported: adb connect <host:port>, adb devices, adb disconnect, adb shell <command>. (install/push/pull/USB/Wi-Fi pairing are not supported.)"
        }
    }

    // ---- agent ----
    private suspend fun buildExtras(ws: Workspace): List<ExtraTool> = withContext(Dispatchers.IO) {
        val l = mutableListOf<ExtraTool>()
        val sm = skills(); if (sm.enabled().isNotEmpty()) l += LoadSkillTool(sm)
        val g = GitManager(ws.root); l += GitStatusTool(g); l += GitDiffTool(g); l += GitCommitTool(g)
        adbTarget?.let { t -> l += AdbTool(t) { c -> adbShell(c) } }
        mcpServers.filter { it.enabled }.forEach { s ->
            try { val c = mcpClients.getOrPut(s.id) { McpClient(s) }; c.listTools().forEach { l += McpToolAdapter(c, s, it) } }
            catch (e: Exception) { chat += ChatLine(ChatLine.Kind.ERROR, "MCP '${s.name}' unavailable: ${e.message?.take(120)}") }
        }
        l
    }

    fun send(text: String) {
        val ws = workspace ?: run { notice = "Open a project first"; return }
        if (accounts.isEmpty()) { notice = "Add an AI account first (Settings → Accounts)"; return }
        if (running || text.isBlank()) return
        val order = Router.order(accounts.toList(), activeAccountId, text, mode, routing)
        chat += ChatLine(ChatLine.Kind.USER, text)
        running = true
        val mark = history.size
        job = viewModelScope.launch {
            try {
                val provider = FallbackProvider(order, { chat += ChatLine(ChatLine.Kind.TOOL, "↪ $it") })
                if (order.first().kind == ProviderKind.LOCAL_PHONE) ensureLocalRunning()?.let { chat += ChatLine(ChatLine.Kind.ERROR, it); return@launch }
                chat += ChatLine(ChatLine.Kind.TOOL, "▸ using ${order.first().label} · ${order.first().model}")
                val extras = buildExtras(ws)
                val sm = skills()
                AgentEngine(provider, ws, extras, sm.promptIndex()).run(history, text, mode, approve = { desc ->
                    // file edits are auto-approved when "Auto-edit" is on (still undoable); deletes, commands, git, adb, MCP always ask
                    if (autoEdit && (desc.startsWith("Create ") || desc.startsWith("Overwrite ") || desc.startsWith("Edit "))) return@run true
                    val a = Approval(desc, CompletableDeferred()); approval = a
                    try { a.result.await() } finally { approval = null }
                }) { e ->
                    chat += when (e) {
                        is AgentEvent.Say -> ChatLine(ChatLine.Kind.AI, e.text)
                        is AgentEvent.ToolStart -> ChatLine(ChatLine.Kind.TOOL, "▸ ${e.name} ${e.summary}")
                        is AgentEvent.ToolEnd -> ChatLine(if (e.isError) ChatLine.Kind.ERROR else ChatLine.Kind.TOOL, e.output.take(600))
                        is AgentEvent.Failed -> ChatLine(ChatLine.Kind.ERROR, e.message)
                    }
                    fsVersion++
                }
            } finally {
                // never leave a dangling tool_use in the history that the API would reject next turn
                if (history.lastOrNull() is Msg.Assistant && (history.last() as Msg.Assistant).toolCalls.isNotEmpty()) while (history.size > mark) history.removeAt(history.size - 1)
                running = false; approval = null
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { runCatching { SessionStore.save(ws.root, history, chat.map { StoredLine(it.kind.name, it.text) }) } }
            }
        }
    }
    fun stop() { job?.cancel(); approval?.result?.complete(false) }
    fun answer(allow: Boolean) { approval?.result?.complete(allow) }
    fun undo() { val ws = workspace ?: return; notice = ws.undoLast() ?: "Nothing to undo"; fsVersion++ }

    // ---- terminal ----
    fun runTerminal(cmd: String) {
        val ws = workspace ?: run { notice = "Open a project first"; return }
        terminal += "$ $cmd"
        viewModelScope.launch {
            terminal += withContext(Dispatchers.IO) {
                runCatching { if (cmd.trim() == "adb" || cmd.trim().startsWith("adb ")) adbCommand(cmd) else ws.run(cmd, 120) }.getOrElse { "Error: ${it.message}" }
            }
            fsVersion++
        }
    }
}
