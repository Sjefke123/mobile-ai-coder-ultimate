package com.mobileaicoder.agent

import com.mobileaicoder.providers.AiProvider
import com.mobileaicoder.providers.Msg
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

sealed interface AgentEvent {
    data class Say(val text: String) : AgentEvent
    data class ToolStart(val name: String, val summary: String, val args: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap())) : AgentEvent
    data class ToolEnd(val name: String, val output: String, val isError: Boolean) : AgentEvent
    data class Failed(val message: String) : AgentEvent
    data class Thinking(val step: Int) : AgentEvent
}

class AgentEngine(
    private val provider: AiProvider,
    private val ws: Workspace,
    private val extras: List<ExtraTool> = emptyList(),
    private val skillsIndex: String = "",
    private val rolePrompt: String? = null,
    private val maxSteps: Int = 30,
    private val allowDelegate: Boolean = true,
    private val roles: Map<String, String> = Roles.prompts,
    private val persona: String? = null,
    private val contextHint: String = "",
) {

    private fun systemPrompt(mode: Mode): String = buildString {
        if (mode == Mode.CHAT) { appendLine("You are a friendly, concise assistant inside the Mobile AI Coder app. Answer in the user's language."); persona?.let { appendLine(it) }; return@buildString }
        appendLine("You are Mobile AI Coder, an autonomous coding agent running on an Android phone, working inside one project directory.")
        appendLine("Use the tools to inspect and change real files; never claim to have changed something you did not change with a tool.")
        appendLine("Paths are relative to the project root. Explore before editing, make focused changes, and verify with run_command when possible.")
        if (!mode.canModify) appendLine("You are in PLAN mode: you can only read. Produce a concrete step-by-step plan and do not attempt to modify files.")
        appendLine("The device is Android (toolbox shell only); a command may be unavailable — adapt and report it honestly.")
        persona?.let { appendLine(); appendLine(it) }
        rolePrompt?.let { appendLine(); appendLine(it); appendLine("Finish with a concise written report; do not ask questions.") }
        if (skillsIndex.isNotBlank()) { appendLine(); appendLine("Available skills (call load_skill with the name when one is relevant):"); appendLine(skillsIndex) }
        if (contextHint.isNotBlank()) { appendLine(); appendLine("Current project snapshot (you can still call tools for more):"); appendLine(contextHint) }
        val extra = ws.instructions()
        if (extra.isNotBlank()) { appendLine(); append(extra) }
    }

    suspend fun run(history: MutableList<Msg>, userText: String, mode: Mode, approve: suspend (String) -> Boolean, onEvent: (AgentEvent) -> Unit) {
        val all = if (allowDelegate) extras + DelegateTool(provider, ws, extras, roles) else extras
        val tools = ToolBox(ws, mode, all)
        history += Msg.User(userText)
        try {
            repeat(maxSteps) { step ->
                currentCoroutineContext().ensureActive()
                onEvent(AgentEvent.Thinking(step + 1))
                val reply = provider.chat(systemPrompt(mode), history, tools.definitions)
                history += Msg.Assistant(reply.text, reply.toolCalls)
                if (reply.text.isNotBlank()) onEvent(AgentEvent.Say(reply.text))
                if (reply.toolCalls.isEmpty()) return
                for (call in reply.toolCalls) {
                    onEvent(AgentEvent.ToolStart(call.name, call.args.toString().take(200), call.args))
                    val out = tools.execute(call, approve)
                    onEvent(AgentEvent.ToolEnd(call.name, out.text.take(4000), out.isError))
                    history += Msg.ToolResult(call.id, call.name, out.text, out.isError)
                }
            }
            onEvent(AgentEvent.Failed("Stopped after $maxSteps steps. Send another message to continue."))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            onEvent(AgentEvent.Failed(e.message ?: e.toString()))
        }
    }
}
