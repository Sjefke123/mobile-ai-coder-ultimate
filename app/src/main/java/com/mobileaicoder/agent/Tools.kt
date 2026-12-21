package com.mobileaicoder.agent

import com.mobileaicoder.providers.ToolCall
import com.mobileaicoder.providers.ToolDef
import kotlinx.serialization.json.*

enum class Mode(val label: String, val canModify: Boolean) {
    PLAN("Plan (read-only)", false),
    AGENT("Agent", true),
    CHAT("Chat", false),
}

class ToolBox(private val ws: Workspace, private val mode: Mode, private val extras: List<ExtraTool> = emptyList()) {

    private fun schema(vararg props: Pair<String, String>, required: List<String>) = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { props.forEach { (n, d) -> putJsonObject(n) { put("type", "string"); put("description", d) } } }
        putJsonArray("required") { required.forEach { add(it) } }
    }

    private val readOnly = listOf(
        ToolDef("list_dir", "List files in a project directory.", schema("path" to "Relative directory, '.' for root", required = listOf("path"))),
        ToolDef("read_file", "Read a text file.", schema("path" to "Relative file path", required = listOf("path"))),
        ToolDef("search", "Case-insensitive text search across project files.", schema("query" to "Text to find", required = listOf("query"))),
    )
    private val modifying = listOf(
        ToolDef("write_file", "Create or overwrite a file with the full content. Asks the user for approval.", schema("path" to "Relative file path", "content" to "Full file content", required = listOf("path", "content"))),
        ToolDef("edit_file", "Replace one exact, unique occurrence of old_text in a file. Asks the user for approval.", schema("path" to "Relative file path", "old_text" to "Exact text to replace (must be unique)", "new_text" to "Replacement text", required = listOf("path", "old_text", "new_text"))),
        ToolDef("delete_path", "Delete a file or directory. Asks the user for approval.", schema("path" to "Relative path", required = listOf("path"))),
        ToolDef("run_command", "Run a shell command in the project directory (60s timeout). Asks the user for approval.", schema("command" to "Shell command", required = listOf("command"))),
    )

    private val activeExtras = extras.filter { mode.canModify || !it.modifies }
    val definitions: List<ToolDef> = if (mode == Mode.CHAT) emptyList() else (if (mode.canModify) readOnly + modifying else readOnly) + activeExtras.map { it.def }

    private suspend fun <T> io(block: () -> T): T = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { block() }

    data class Outcome(val text: String, val isError: Boolean)

    /** [approve] receives a human-readable description of the action and returns whether the user allows it. */
    suspend fun execute(call: ToolCall, approve: suspend (String) -> Boolean): Outcome {
        fun s(k: String) = call.args[k]?.jsonPrimitive?.contentOrNull ?: throw IllegalArgumentException("Missing argument '$k'")
        return try {
            if (definitions.none { it.name == call.name }) return Outcome("Tool '${call.name}' is not available in ${mode.label} mode", true)
            activeExtras.firstOrNull { it.def.name == call.name }?.let { x ->
                if (x.modifies && !approve(x.describe(call.args))) return Outcome("User denied this action", true)
                return Outcome(x.run(call.args), false)
            }
            when (call.name) {
                "list_dir" -> Outcome(io { ws.list(s("path")) }, false)
                "read_file" -> Outcome(io { ws.read(s("path")) }, false)
                "search" -> Outcome(io { ws.search(s("query")) }, false)
                "write_file" -> {
                    val exists = ws.resolve(s("path")).exists()
                    if (!approve("${if (exists) "Overwrite" else "Create"} ${s("path")} (${s("content").length} chars)")) return Outcome("User denied this action", true)
                    io { ws.write(s("path"), s("content")) }; Outcome("Wrote ${s("path")}", false)
                }
                "edit_file" -> {
                    if (!approve("Edit ${s("path")}:\n- ${s("old_text").take(300)}\n+ ${s("new_text").take(300)}")) return Outcome("User denied this action", true)
                    io { ws.edit(s("path"), s("old_text"), s("new_text")) }; Outcome("Edited ${s("path")}", false)
                }
                "delete_path" -> {
                    if (!approve("DELETE ${s("path")}")) return Outcome("User denied this action", true)
                    io { ws.delete(s("path")) }; Outcome("Deleted ${s("path")}", false)
                }
                "run_command" -> {
                    if (!approve("Run command:\n${s("command")}")) return Outcome("User denied this action", true)
                    Outcome(io { ws.run(s("command")) }, false)
                }
                else -> Outcome("Unknown tool ${call.name}", true)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Outcome("Error: ${e.message}", true)
        }
    }
}
