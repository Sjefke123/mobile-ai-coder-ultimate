package com.mobileaicoder.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mobileaicoder.agent.AgentEngine
import com.mobileaicoder.agent.AgentEvent
import com.mobileaicoder.agent.Mode
import com.mobileaicoder.agent.Workspace
import com.mobileaicoder.providers.Account
import com.mobileaicoder.providers.Msg
import com.mobileaicoder.providers.toProvider
import com.mobileaicoder.security.SecureStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

data class ChatLine(val kind: Kind, val text: String) { enum class Kind { USER, AI, TOOL, ERROR } }
class Approval(val description: String, val result: CompletableDeferred<Boolean>)

class AppState(app: Application) : AndroidViewModel(app) {
    private val store = SecureStore(app)
    private val json = Json { ignoreUnknownKeys = true }
    private val projectsDir = File(app.filesDir, "MobileAICoder/projects").also { it.mkdirs() }

    val accounts = mutableStateListOf<Account>()
    var activeAccountId by mutableStateOf<String?>(null)
    val projects = mutableStateListOf<String>()
    var currentProject by mutableStateOf<String?>(null)
    val chat = mutableStateListOf<ChatLine>()
    var running by mutableStateOf(false)
    var mode by mutableStateOf(Mode.AGENT)
    var approval by mutableStateOf<Approval?>(null)
    var notice by mutableStateOf<String?>(null)
    val terminal = mutableStateListOf<String>()

    private val history = mutableListOf<Msg>()
    private var job: Job? = null

    init {
        store.get("accounts")?.let { runCatching { accounts.addAll(json.decodeFromString<List<Account>>(it)) } }
        activeAccountId = store.get("active") ?: accounts.firstOrNull()?.id
        refreshProjects()
    }

    val activeAccount: Account? get() = accounts.firstOrNull { it.id == activeAccountId }
    val workspace: Workspace? get() = currentProject?.let { Workspace(File(projectsDir, it)) }

    // ---- accounts ----
    private fun persistAccounts() { store.put("accounts", json.encodeToString(accounts.toList())); activeAccountId?.let { store.put("active", it) } }
    fun addAccount(a: Account) { accounts += a.copy(id = UUID.randomUUID().toString()); if (activeAccountId == null) activeAccountId = accounts.last().id; persistAccounts() }
    fun removeAccount(id: String) { accounts.removeAll { it.id == id }; if (activeAccountId == id) activeAccountId = accounts.firstOrNull()?.id; persistAccounts() }
    fun activate(id: String) { activeAccountId = id; persistAccounts() }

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
    fun createProject(name: String): Boolean {
        val clean = name.trim().replace(Regex("[^A-Za-z0-9._-]"), "-")
        if (clean.isBlank() || clean.startsWith(".")) { notice = "Invalid project name"; return false }
        if (File(projectsDir, clean).exists()) { notice = "Project already exists"; return false }
        File(projectsDir, clean).mkdirs(); refreshProjects(); openProject(clean); return true
    }
    fun openProject(name: String) { currentProject = name; chat.clear(); history.clear(); terminal.clear() }
    fun deleteProject(name: String) { File(projectsDir, name).deleteRecursively(); if (currentProject == name) currentProject = null; refreshProjects() }

    // ---- agent ----
    fun send(text: String) {
        val ws = workspace ?: run { notice = "Open a project first"; return }
        val acc = activeAccount ?: run { notice = "Add an AI account first (Accounts tab)"; return }
        if (running || text.isBlank()) return
        chat += ChatLine(ChatLine.Kind.USER, text)
        running = true
        val mark = history.size
        job = viewModelScope.launch {
            try {
                AgentEngine(acc.toProvider(), ws).run(history, text, mode, approve = { desc ->
                    val a = Approval(desc, CompletableDeferred()); approval = a
                    try { a.result.await() } finally { approval = null }
                }) { e ->
                    chat += when (e) {
                        is AgentEvent.Say -> ChatLine(ChatLine.Kind.AI, e.text)
                        is AgentEvent.ToolStart -> ChatLine(ChatLine.Kind.TOOL, "▸ ${e.name} ${e.summary}")
                        is AgentEvent.ToolEnd -> ChatLine(if (e.isError) ChatLine.Kind.ERROR else ChatLine.Kind.TOOL, e.output.take(600))
                        is AgentEvent.Failed -> ChatLine(ChatLine.Kind.ERROR, e.message)
                    }
                }
            } finally {
                // never leave a dangling tool_use in the history that the API would reject next turn
                if (history.lastOrNull() is Msg.Assistant && (history.last() as Msg.Assistant).toolCalls.isNotEmpty()) while (history.size > mark) history.removeAt(history.size - 1)
                running = false; approval = null
            }
        }
    }
    fun stop() { job?.cancel(); approval?.result?.complete(false) }
    fun answer(allow: Boolean) { approval?.result?.complete(allow) }
    fun undo() { val ws = workspace ?: return; notice = ws.undoLast() ?: "Nothing to undo" }

    // ---- terminal (user-typed commands, run directly) ----
    fun runTerminal(cmd: String) {
        val ws = workspace ?: run { notice = "Open a project first"; return }
        terminal += "$ $cmd"
        viewModelScope.launch { terminal += withContext(Dispatchers.IO) { runCatching { ws.run(cmd, 120) }.getOrElse { "Error: ${it.message}" } } }
    }
}
