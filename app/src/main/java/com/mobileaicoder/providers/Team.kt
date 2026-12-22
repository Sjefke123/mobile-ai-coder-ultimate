package com.mobileaicoder.providers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class TeamMode(val label: String, val hint: String) {
    OFF("Off", "One AI answers."),
    CHECK("Quick check", "The best AI answers right away; a small fast AI checks it and only speaks up if something is wrong."),
    RELAY("Draft → rewrite", "A fast AI writes a draft (shown at once), then the strongest AI rewrites it."),
    ALL("Ask everyone", "All team members answer at the same time."),
}

enum class ShowKind { ANSWER, DRAFT, FINAL, CHECK_OK, CHECK_NOTE, ALT }
data class TeamShow(val who: String, val text: String, val kind: ShowKind)

/** Lets several AI accounts work on one chat message. Everything is shown as soon as it exists, so the first answer is never delayed by the team. */
object TeamChat {
    /**
     * Picks the team automatically: up to three connected AIs, ordered fast/cheap first and strong last.
     * With only one AI connected it works as a team of two roles (writer, then reviewer) so Team always works.
     */
    fun autoPick(accounts: List<Account>): List<Pair<Account, String>> {
        val sorted = accounts.sortedBy { it.tier.ordinal }.take(3)
        return when (sorted.size) {
            0 -> emptyList()
            1 -> listOf(sorted[0] to "${sorted[0].label} (checker)", sorted[0] to "${sorted[0].label} (writer)")
            else -> sorted.map { it to it.label }
        }
    }

    /** Asks the candidates one after the other until one answers. Tells [onStep] when it moves on. */
    private suspend fun firstAnswer(candidates: List<Pair<String, AiProvider>>, system: String, history: List<Msg>, onStep: (String) -> Unit): Pair<String, String> {
        var last: ProviderException? = null
        for ((i, c) in candidates.withIndex()) {
            try { return c.first to c.second.chat(system, history, emptyList()).text }
            catch (e: ProviderException) { last = e; if (i < candidates.lastIndex) onStep("${c.first} failed (${e.message?.take(70)}); trying ${candidates[i + 1].first}") }
        }
        throw last ?: ProviderException("No AI available")
    }

    /** A short reply that starts with "OK" (also "OK.", "OK, looks right") means the answer is fine. */
    internal fun isOk(reply: String): Boolean = reply.trim().let { it.length < 3 || (it.length < 40 && Regex("^ok\\b", RegexOption.IGNORE_CASE).containsMatchIn(it)) }

    private fun checkPrompt(question: String, answer: String) =
        "A user asked:\n$question\n\nAn assistant answered:\n$answer\n\nCheck the answer for factual mistakes or missing important points. If it is fine, reply with exactly: OK\nOtherwise reply with at most 3 short bullet points of corrections. Do not rewrite the answer."

    /** Returns the text to keep in the conversation history. [members] must be ordered fast → strong. */
    suspend fun run(mode: TeamMode, members: List<Pair<String, AiProvider>>, system: String, history: List<Msg>, question: String,
                    onStep: (String) -> Unit = {}, onShow: (TeamShow) -> Unit = {}): String {
        require(members.size >= 2) { "A team needs at least two AIs" }
        val fast = members.first(); val strong = members.last()
        return when (mode) {
            TeamMode.OFF -> throw IllegalArgumentException("Team mode is off")
            TeamMode.CHECK -> {
                onStep("${strong.first} is answering")
                val (writerName, answer) = firstAnswer(members.reversed(), system, history, onStep)   // strongest first; if it fails the next one writes
                onShow(TeamShow(writerName, answer, ShowKind.ANSWER))               // the user can read the answer already
                val checker = members.firstOrNull { it.first != writerName }
                if (checker != null) {
                    onStep("${checker.first} is checking it")
                    val check = withTimeoutOrNull(60_000) { runCatching { checker.second.chat(system, listOf(Msg.User(checkPrompt(question, answer))), emptyList()).text.trim() }.getOrNull() }
                    if (check == null) { /* checker too slow or failed: say nothing, the answer stands */ }
                    else if (isOk(check)) onShow(TeamShow(checker.first, "", ShowKind.CHECK_OK))
                    else onShow(TeamShow(checker.first, check, ShowKind.CHECK_NOTE))
                }
                answer
            }
            TeamMode.RELAY -> {
                onStep("${fast.first} is writing a draft")
                val (draftName, draft) = firstAnswer(members, system, history, onStep)
                onShow(TeamShow(draftName, draft, ShowKind.DRAFT))
                onStep("${strong.first} is rewriting it")
                val prompt = "A user asked:\n$question\n\nA colleague wrote this draft answer:\n$draft\n\nImprove it: fix mistakes, fill gaps, keep it clear. Reply with the final answer only."
                val final = withTimeoutOrNull(180_000) { strong.second.chat(system, listOf(Msg.User(prompt)), emptyList()).text } ?: draft
                onShow(TeamShow(strong.first, final, ShowKind.FINAL))
                final
            }
            TeamMode.ALL -> {
                onStep("Asking ${members.size} AIs at the same time")
                val answers = coroutineScope {
                    members.map { (name, p) -> async(Dispatchers.IO) {
                        val t = runCatching { p.chat(system, history, emptyList()).text }.getOrElse { "Failed: ${it.message?.take(100)}" }
                        onShow(TeamShow(name, t, ShowKind.ALT)); t
                    } }.awaitAll()
                }
                answers.firstOrNull { !it.startsWith("Failed") } ?: answers.first()
            }
        }
    }
}
