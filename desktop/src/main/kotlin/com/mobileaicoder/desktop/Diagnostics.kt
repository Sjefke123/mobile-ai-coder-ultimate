package com.mobileaicoder.desktop

import com.mobileaicoder.local.LocalModels
import java.io.File

/** One thing that was checked. [fix] is the id of a safe repair; [ask] means the user must agree first. */
class Check(val title: String, val ok: Boolean, val detail: String, val fix: String? = null, val fixLabel: String? = null, val ask: Boolean = false)

object Diagnostics {
    fun run(state: DState): List<Check> = buildList {
        val free = state.dataDir.usableSpace / 1_000_000_000.0
        add(Check("Free disk space", free > 2, "%.1f GB free".format(java.util.Locale.US, free)))
        val probe = File(state.homeDir, ".write-test")
        val writable = runCatching { probe.writeText("x"); probe.delete() }.getOrDefault(false)
        add(Check("Your files folder", writable, state.homeDir.path + if (writable) "" else " cannot be written to"))
        add(state.configProblem?.let { Check("Settings file", false, it, "config", "Restore the last good copy") } ?: Check("Settings file", true, "Readable"))
        val locked = state.cfg().accounts.any { state.secrets.isSealed(it.apiKey) }
        add(Check("Your keys", !locked, if (locked) "Some keys cannot be unlocked (is the keyring locked?). Log in to the system and start the app again." else if (state.secrets.store == "not used yet") "No keys saved yet" else "Encrypted; the main key is kept in " + state.secrets.storeName))
        val partial = state.local.partialFiles()
        add(Check("Unfinished downloads", partial.isEmpty(), if (partial.isEmpty()) "None" else partial.joinToString { "${it.name} (${it.length() / 1_000_000} MB)" }, partial.takeIf { it.isNotEmpty() }?.let { "partial" }, "Delete them", ask = true))
        val bad = state.local.modelsDir.listFiles()?.filter { it.name.endsWith(".gguf") && !LocalModels.looksLikeGguf(it) }.orEmpty()
        add(Check("Model files", bad.isEmpty(), if (bad.isEmpty()) "All readable" else "Not valid: " + bad.joinToString { it.name }, bad.takeIf { it.isNotEmpty() }?.let { "models" }, "Delete the damaged files", ask = true))
        val engine = state.local.programCheck()
        add(Check("Local AI program", engine.first, engine.second, if (engine.first) null else "program", "Get it again"))
        state.engines().forEach { i ->
            val ready = state.engineReady(i)
            add(Check(i.engine.label, i.path == null || ready, when { i.path == null -> "Not installed (optional)"; state.loginBroken(i.engine.id) -> "The login did not work the last time it was used. Log in again."; ready -> "Installed and logged in"; else -> "Installed, not logged in" }))
        }
        val crashed = state.crashedBefore
        add(Check("Last time", !crashed, if (crashed) "The app did not close normally. Nothing is lost; see the log below if something was wrong." else "Closed normally"))
        val update = File(state.dataDir, "update.log").takeIf { it.isFile }?.readText().orEmpty()
        val failed = "Not installed" in update || "not complete" in update
        add(Check("Last update", !failed, if (failed) update.lines().filter { it.isNotBlank() }.takeLast(2).joinToString(" ") else "No problem recorded"))
    }

    fun fix(state: DState, id: String): String = when (id) {
        "config" -> { state.restoreConfig(); "The settings were restored" }
        "partial" -> { if (state.local.isBusy()) throw IllegalStateException("A download is running. Stop it first."); state.local.partialFiles().forEach { it.delete() }; "Unfinished downloads deleted" }
        "models" -> { state.local.modelsDir.listFiles()?.filter { it.name.endsWith(".gguf") && !LocalModels.looksLikeGguf(it) }?.forEach { it.delete() }; "Damaged files deleted" }
        "program" -> { state.local.removeProgram(); "It will be downloaded again the next time you use a local AI" }
        else -> throw IllegalArgumentException("Unknown repair")
    }
}
