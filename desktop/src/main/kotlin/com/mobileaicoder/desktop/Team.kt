package com.mobileaicoder.desktop

import com.mobileaicoder.agent.AgentEngine
import com.mobileaicoder.agent.AgentEvent
import com.mobileaicoder.agent.Mode
import com.mobileaicoder.agent.Workspace
import com.mobileaicoder.providers.AiProvider
import com.mobileaicoder.providers.Msg
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File
import java.util.concurrent.TimeUnit

data class TeamMember(val name: String, val task: String, val status: String)

/** One independent AI conversation: it gets a task and returns what it said. [write] allows it to make files in [dir]. */
interface TeamAi { suspend fun ask(prompt: String, dir: File, write: Boolean): String }

class EngineTeamAi(private val engine: Engine, private val exe: File, private val session: DSession, private val geminiKey: String?) : TeamAi {
    override suspend fun ask(prompt: String, dir: File, write: Boolean): String = withContext(Dispatchers.IO) {
        val pb = ProcessBuilder(Engines.launch(exe, Engines.runArgs(engine, write, false, false, chat = !write))).directory(dir)
        val err = File.createTempFile("team", ".err"); pb.redirectError(err)
        pb.environment()["NO_COLOR"] = "1"; Engines.setup.addToPath(pb.environment()); geminiKey?.let { pb.environment()["GEMINI_API_KEY"] = it }
        val p = pb.start(); session.processes += p
        val timer = Thread { if (!p.waitFor(15, TimeUnit.MINUTES)) { p.descendants().forEach { it.destroyForcibly() }; p.destroyForcibly() } }.apply { isDaemon = true; start() }
        try {
            runCatching { p.outputStream.use { it.write(prompt.toByteArray(Charsets.UTF_8)) } }
            val said = StringBuilder(); val piece = StringBuilder()
            p.inputStream.bufferedReader().forEachLine { line ->
                if (engine.id == "claude") Engines.parseClaude(line, dir).lines.forEach { if (it.kind == "ai") said.appendLine(it.text) }
                else { val g = Engines.parseGemini(line, dir); if (g == null) said.appendLine(line) else { g.text?.let { piece.append(it) }; if (g.tool != null) piece.clear() } }
            }
            if (p.waitFor() != 0) throw IllegalStateException(err.readText().trim().takeLast(400).ifBlank { "${engine.label} stopped with an error" })
            (said.toString() + piece).trim()
        } finally { session.processes -= p; err.delete(); timer.interrupt(); if (p.isAlive) { p.descendants().forEach { it.destroyForcibly() }; p.destroyForcibly() } }
    }
}

class AccountTeamAi(private val provider: AiProvider, private val platform: String, private val log: (String) -> Unit = {}) : TeamAi {
    override suspend fun ask(prompt: String, dir: File, write: Boolean): String {
        val said = StringBuilder(); var failed: String? = null
        withTimeoutOrNull(MAX_MINUTES * 60_000L) { AgentEngine(provider, Workspace(dir), platform = platform, maxSteps = 20, allowDelegate = false).run(mutableListOf<Msg>(), prompt, if (write) Mode.AGENT else Mode.CHAT,
            approve = { d -> write && (d.startsWith("Create ") || d.startsWith("Overwrite ") || d.startsWith("Edit ")) }) { e ->   // a team never runs commands on its own
            when (e) { is AgentEvent.Say -> said.appendLine(e.text); is AgentEvent.Failed -> { failed = e.message; log("Failed: ${e.message.take(120)}") }
                is AgentEvent.ToolStart -> log("${e.name} ${e.summary.take(120)}"); is AgentEvent.ToolEnd -> if (e.isError) log("Tool failed: ${e.output.take(120)}"); else -> {} }
        } } ?: run { failed = "it took longer than $MAX_MINUTES minutes" }
        failed?.let { if (said.isBlank()) throw IllegalStateException(it) }
        return said.toString().trim()
    }
    private companion object { const val MAX_MINUTES = 15 }
}

/** A lead divides the job, up to four members work at the same time on their own part, and the lead checks and joins the result. */
class Team(
    private val ai: TeamAi, private val dir: File, size: Int, private val write: Boolean, private val code: Boolean,
    private val board: (List<TeamMember>) -> Unit, private val status: (String) -> Unit, private val show: (Line) -> Unit,
) {
    private val size = size.coerceIn(2, 4)
    private var members = emptyList<TeamMember>()
    @Synchronized private fun set(i: Int, state: String) { members = members.mapIndexed { n, m -> if (n == i) m.copy(status = state) else m }; board(members) }

    suspend fun run(job: String) {
        status("The lead is dividing the work…")
        val plan = ai.ask("You lead a team of AI helpers. Divide the job below into at most $size separate parts that can be done at the same time" +
            (if (code) " by different people writing DIFFERENT files (name the files in each task)" else "") +
            ". Do not do the job yourself. Reply with only a JSON array like [{\"name\":\"Designer\",\"task\":\"…\"}].\n\nJOB:\n$job", dir, false)
        members = parsePlan(plan).take(size).map { TeamMember(it.first, it.second, "waiting") }
        check(members.size >= 1) { "The lead did not give a usable plan. Try again, or turn Team off." }
        board(members); show(Line("tool", "👥 Team of ${members.size}: " + members.joinToString(", ") { it.name }))
        status("${members.size} helpers are working…")
        val results = supervisorScope {
            members.mapIndexed { i, m ->
                async {
                    set(i, "working")
                    try {
                        val out = ai.ask("You are ${m.name} in a team. The whole job is:\n$job\n\nThe team and their parts:\n" + members.joinToString("\n") { "- ${it.name}: ${it.task}" } +
                            "\n\nDo ONLY your own part: ${m.task}" + (if (write) "\nMake your own files in the current folder. Do not touch files that belong to others. End with two sentences about what you made." else ""), dir, write)
                        set(i, "done"); show(Line("ai", "**${m.name}**\n\n$out")); m to out
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { set(i, "failed"); show(Line("error", "${m.name} could not finish: ${e.message?.take(200)}")); null }
                }
            }.awaitAll().filterNotNull()
        }
        check(results.isNotEmpty()) { "No team member could do their part." }
        if (!write && members.size == 1) return          // one part: its answer is already the whole answer
        status("The lead is checking and joining the work…")
        val report = results.joinToString("\n\n") { (m, out) -> "## ${m.name} (${m.task})\n${out.take(12_000)}" }
        val last = try { ai.ask("You lead a team. The job was:\n$job\n\nYour helpers reported:\n$report\n\n" +
            (if (write) "Look at the files in the current folder. Fix whatever does not fit together or is broken, so the job really works. Then say shortly what was made and what still needs attention."
             else "Join this into one clear, correct final answer for the user. Fix mistakes; do not mention the team."), dir, write)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { show(Line("error", "The last check could not be finished: ${e.message?.take(200)} The work of the helpers is kept.")); return }
        show(Line("ai", "**Result**\n\n$last"))
    }

    companion object {
        /** Finds the JSON list in the lead's reply, also when there is text or a code fence around it. */
        fun parsePlan(reply: String): List<Pair<String, String>> {
            val a = reply.indexOf('['); val b = reply.lastIndexOf(']'); if (a < 0 || b <= a) return emptyList()
            return runCatching {
                Json.parseToJsonElement(reply.substring(a, b + 1)).jsonArray.mapNotNull { e ->
                    val o = e as? JsonObject ?: return@mapNotNull null
                    val name = (o["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(30); val task = (o["task"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(1500)
                    if (name.isNullOrBlank() || task.isNullOrBlank()) null else name to task
                }
            }.getOrDefault(emptyList())
        }
    }
}
