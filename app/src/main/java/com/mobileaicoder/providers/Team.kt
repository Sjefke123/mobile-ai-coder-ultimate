package com.mobileaicoder.providers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

enum class TeamMode(val label: String) { OFF("Off"), RELAY("Draft → review"), ALL("Ask everyone") }

/** Lets several AI accounts work on one chat message: one drafts and another improves it, or everyone answers. */
object TeamChat {
    /**
     * Picks the team automatically: up to three connected AIs, fast/cheap ones first (they draft) and strong ones last (they review).
     * With only one AI connected it works as a team of two roles (writer, then reviewer) so Team always works.
     */
    fun autoPick(accounts: List<Account>): List<Pair<Account, String>> {
        val sorted = accounts.sortedBy { it.tier.ordinal }.take(3)
        return when (sorted.size) {
            0 -> emptyList()
            1 -> listOf(sorted[0] to "${sorted[0].label} (writer)", sorted[0] to "${sorted[0].label} (reviewer)")
            else -> sorted.map { it to it.label }
        }
    }

    /** Returns (who, text) pairs to show. In RELAY mode the last pair is the final answer; in ALL mode every answer is returned. */
    suspend fun run(mode: TeamMode, members: List<Pair<String, AiProvider>>, system: String, history: List<Msg>, question: String, onStep: (String) -> Unit = {}): List<Pair<String, String>> {
        require(members.size >= 2) { "A team needs at least two AI accounts (More → AI roles)" }
        return when (mode) {
            TeamMode.OFF -> throw IllegalArgumentException("Team mode is off")
            TeamMode.RELAY -> {
                onStep("${members[0].first} is writing a draft")
                val draft = members[0].second.chat(system, history, emptyList()).text
                onStep("${members[1].first} is reviewing and improving it")
                val reviewPrompt = "A user asked:\n$question\n\nA colleague wrote this draft answer:\n$draft\n\nImprove it: fix mistakes, fill gaps, keep it clear. Reply with the final answer only."
                val final = members[1].second.chat(system, listOf(Msg.User(reviewPrompt)), emptyList()).text
                listOf("${members[0].first} (draft)" to draft, "${members[1].first} (final)" to final)
            }
            TeamMode.ALL -> {
                onStep("Asking ${members.size} AIs at the same time")
                coroutineScope {
                    members.map { (name, p) -> async(Dispatchers.IO) { name to runCatching { p.chat(system, history, emptyList()).text }.getOrElse { "Failed: ${it.message?.take(100)}" } } }.awaitAll()
                }
            }
        }
    }
}
