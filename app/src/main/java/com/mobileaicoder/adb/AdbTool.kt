package com.mobileaicoder.adb

import com.mobileaicoder.agent.ExtraTool
import com.mobileaicoder.providers.ToolDef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** Lets the agent run `adb shell` commands on the configured ADB target. Always requires user approval. */
class AdbTool(private val target: String, private val run: (String) -> String) : ExtraTool {
    override val def = ToolDef("adb_shell", "Run a shell command on the connected ADB device ($target).", buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { putJsonObject("command") { put("type", "string"); put("description", "Command passed to 'adb shell'") } }
        putJsonArray("required") { add("command") }
    })
    override val modifies = true
    override fun describe(args: JsonObject) = "ADB shell on $target:\n${args["command"]?.jsonPrimitive?.contentOrNull}"
    override suspend fun run(args: JsonObject) = withContext(Dispatchers.IO) {
        run(args["command"]?.jsonPrimitive?.contentOrNull ?: throw IllegalArgumentException("Missing argument 'command'"))
    }
}
