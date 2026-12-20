package com.mobileaicoder.agent

import com.mobileaicoder.git.GitManager
import com.mobileaicoder.mcp.McpClient
import com.mobileaicoder.mcp.McpServer
import com.mobileaicoder.mcp.McpTool
import com.mobileaicoder.providers.AiProvider
import com.mobileaicoder.providers.ToolDef
import com.mobileaicoder.skills.SkillManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** Extra capabilities (skills, git, MCP, specialist agents) plugged into the agent loop. Modifying tools always ask the user first. */
interface ExtraTool {
    val def: ToolDef
    val modifies: Boolean
    fun describe(args: JsonObject): String
    suspend fun run(args: JsonObject): String
}

private fun obj(vararg props: Pair<String, String>, required: List<String> = props.map { it.first }) = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") { props.forEach { (n, d) -> putJsonObject(n) { put("type", "string"); put("description", d) } } }
    putJsonArray("required") { required.forEach { add(it) } }
}
private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.contentOrNull ?: throw IllegalArgumentException("Missing argument '$k'")

class LoadSkillTool(private val skills: SkillManager) : ExtraTool {
    override val def = ToolDef("load_skill", "Load the full instructions of one of the available skills by name.", obj("name" to "Skill name"))
    override val modifies = false
    override fun describe(args: JsonObject) = "Load skill ${args["name"]}"
    override suspend fun run(args: JsonObject) = withContext(Dispatchers.IO) { skills.find(args.str("name"))?.body ?: "No enabled skill named '${args.str("name")}'" }
}

class GitStatusTool(private val git: GitManager) : ExtraTool {
    override val def = ToolDef("git_status", "Show branch, changed files and recent commits of the project's git repository.", obj())
    override val modifies = false
    override fun describe(args: JsonObject) = "git status"
    override suspend fun run(args: JsonObject) = withContext(Dispatchers.IO) {
        if (!git.isRepo) "Not a git repository" else "branch: ${git.branch()}\n" + git.status().joinToString("\n").ifBlank { "(clean)" } + "\n\nrecent:\n" + git.log(5).joinToString("\n")
    }
}

class GitDiffTool(private val git: GitManager) : ExtraTool {
    override val def = ToolDef("git_diff", "Show the unified diff of uncommitted changes.", obj())
    override val modifies = false
    override fun describe(args: JsonObject) = "git diff"
    override suspend fun run(args: JsonObject) = withContext(Dispatchers.IO) { if (!git.isRepo) "Not a git repository" else git.diff() }
}

class GitCommitTool(private val git: GitManager) : ExtraTool {
    override val def = ToolDef("git_commit", "Stage all changes and commit them locally. Pushing is done only by the user.", obj("message" to "Commit message"))
    override val modifies = true
    override fun describe(args: JsonObject) = "git commit -a -m \"${args["message"]?.jsonPrimitive?.contentOrNull}\""
    override suspend fun run(args: JsonObject) = withContext(Dispatchers.IO) {
        if (!git.isRepo) git.init()
        git.commitAll(args.str("message"), "Mobile AI Coder", "agent@mobile-ai-coder.local")
    }
}

/** Exposes one remote MCP tool to the agent. Names are namespaced and always require approval. */
class McpToolAdapter(private val client: McpClient, private val server: McpServer, private val tool: McpTool) : ExtraTool {
    private val full = "mcp_${server.name}_${tool.name}".replace(Regex("[^A-Za-z0-9_-]"), "_").take(64)
    override val def = ToolDef(full, "[MCP:${server.name}] ${tool.description}".take(1000), tool.schema)
    override val modifies = true
    override fun describe(args: JsonObject) = "MCP ${server.name} → ${tool.name}\n$args".take(600)
    override suspend fun run(args: JsonObject) = withContext(Dispatchers.IO) { client.callTool(tool.name, args) }
}

/** Specialist advisers. They work read-only on the shared project and report back, so they can never overwrite each other's files. */
object Roles {
    val prompts = mapOf(
        "architect" to "You are the Architect agent. Analyse the project and propose structure, modules and a stepwise plan.",
        "debugger" to "You are the Debugger agent. Find the root cause of the problem by reading code; explain it and the minimal fix.",
        "tester" to "You are the Tester agent. Identify missing tests and edge cases and write out concrete test cases.",
        "security" to "You are the Security agent. Audit for vulnerabilities, secrets, unsafe input handling and risky dependencies.",
        "reviewer" to "You are the Code Review agent. Review for correctness, readability and maintainability; list concrete issues.",
        "performance" to "You are the Performance agent. Find hot spots and wasteful patterns and suggest measurable improvements.",
        "docs" to "You are the Documentation agent. Draft the documentation (README sections, comments) the project needs.",
        "ui" to "You are the UI Designer agent. Critique and propose UI/UX improvements with concrete layouts.",
    )
}

class DelegateTool(private val provider: AiProvider, private val ws: Workspace, private val extras: List<ExtraTool>) : ExtraTool {
    override val def = ToolDef("delegate", "Ask a specialist agent (${Roles.prompts.keys.joinToString()}) to analyse something read-only and report. You apply any changes yourself.",
        obj("role" to "One of: ${Roles.prompts.keys.joinToString()}", "task" to "What the specialist should analyse"))
    override val modifies = false
    override fun describe(args: JsonObject) = "delegate to ${args["role"]}"
    override suspend fun run(args: JsonObject): String {
        val role = Roles.prompts[args.str("role")] ?: return "Unknown role. Available: ${Roles.prompts.keys.joinToString()}"
        val said = mutableListOf<String>()
        AgentEngine(provider, ws, extras.filter { !it.modifies }, rolePrompt = role, maxSteps = 12, allowDelegate = false)
            .run(mutableListOf(), args.str("task"), Mode.PLAN, approve = { false }) { e ->
                if (e is AgentEvent.Say) said += e.text
                if (e is AgentEvent.Failed) said += "[specialist failed: ${e.message}]"
            }
        return said.lastOrNull() ?: "(no report)"
    }
}
