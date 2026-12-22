package com.mobileaicoder.providers

import com.mobileaicoder.agent.Mode

data class RoutingConfig(val auto: Boolean = false, val fallback: Boolean = true)

object Router {
    /**
     * The AIs to try for one message, in order. An AI the user picked in the chat is the only one (it stays; no silent switching);
     * on Automatic the best AI comes first, a free model of the same OpenRouter login next, then the rest, and AIs that just
     * failed with "no credit" / "key refused" go last. A stale choice (an account that no longer exists) is ignored.
     */
    fun chain(accounts: List<Account>, activeId: String?, roleId: String?, overrideId: String?, overrideModel: String?, prompt: String, mode: com.mobileaicoder.agent.Mode,
              cfg: RoutingConfig, isBroken: (Account) -> Boolean, openRouterFree: String): List<Account> {
        if (accounts.isEmpty()) return emptyList()
        val pick = overrideId?.takeIf { id -> accounts.any { it.id == id } }
        val preferred = pick ?: roleId?.takeIf { id -> accounts.any { it.id == id } } ?: activeId
        val base = order(accounts, preferred, prompt, mode, cfg).mapIndexed { i, a -> if (i == 0 && pick != null && a.kind == ProviderKind.OPENROUTER && overrideModel != null) a.copy(model = overrideModel) else a }
        val withFree = base.flatMap { a -> if (a.kind == ProviderKind.OPENROUTER && !a.model.endsWith(":free")) listOf(a, a.copy(id = a.id + "-free", label = a.label + " (free model)", model = openRouterFree)) else listOf(a) }
        return if (pick != null) withFree.take(1) else prioritize(withFree, isBroken)
    }

    /** Entries that are known not to work right now (no credit, key refused) go to the end of the list; everything still gets tried if nothing else works. */
    fun <T> prioritize(order: List<T>, isBroken: (T) -> Boolean): List<T> = order.filter { !isBroken(it) } + order.filter { isBroken(it) }

    private val heavy = listOf("architect", "refactor", "entire", "whole", "from scratch", "design", "complete app", "security", "review", "migrate", "bug", "debug", "fix")

    fun wantedTier(prompt: String, mode: Mode): Tier =
        if (mode == Mode.AGENT && prompt.length < 200 && heavy.none { prompt.contains(it, true) }) Tier.FAST else Tier.STRONG

    /** Accounts in the order they should be tried. */
    fun order(accounts: List<Account>, activeId: String?, prompt: String, mode: Mode, cfg: RoutingConfig): List<Account> {
        val active = accounts.firstOrNull { it.id == activeId }
        val first = if (cfg.auto) accounts.firstOrNull { it.tier == wantedTier(prompt, mode) } ?: active else active
        val chosen = listOfNotNull(first)
        if (chosen.isEmpty() && accounts.isNotEmpty()) return accounts
        return if (cfg.fallback) (chosen + listOfNotNull(active) + accounts).distinctBy { it.id } else chosen
    }
}

/** Tries accounts in order; moves on to the next one when a provider call fails. */
/** Reports errors of [inner] (so the app can remember "no credit") and passes them on. */
class ReportingProvider(private val inner: AiProvider, private val onError: (ProviderException) -> Unit) : AiProvider {
    override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>): AiReply = try { inner.chat(system, history, tools) } catch (e: ProviderException) { onError(e); throw e }
}

/** Runs [prepare] (for example "start the on-phone model") before every call of [inner]. */
class PreparedProvider(private val inner: AiProvider, private val prepare: suspend () -> Unit) : AiProvider {
    override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>): AiReply { prepare(); return inner.chat(system, history, tools) }
}

class FallbackProvider(private val accounts: List<Account>, private val onSwitch: (String) -> Unit = {}, private val onFail: (Account, ProviderException) -> Unit = { _, _ -> }, private val prepare: suspend (Account) -> Unit = {}, private val make: (Account) -> AiProvider = { it.toProvider() }) : AiProvider {
    override suspend fun chat(system: String, history: List<Msg>, tools: List<ToolDef>): AiReply {
        var last: ProviderException? = null; var lastAccount: Account? = null
        for ((i, a) in accounts.withIndex()) {
            try { prepare(a); return make(a).chat(system, history, tools) }
            catch (e: ProviderException) {
                last = e; lastAccount = a; onFail(a, e)
                if (i < accounts.lastIndex) onSwitch("${a.label} failed (${e.message?.take(80)}); trying ${accounts[i + 1].label}")
            }
        }
        val e = last ?: throw ProviderException("No AI account configured")
        throw ProviderException((lastAccount?.let { "${it.label}: " } ?: "") + e.message + if (accounts.size > 1) " (tried ${accounts.joinToString(" → ") { it.label }})" else "", e.httpStatus)
    }
}
