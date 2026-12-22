package com.mobileaicoder

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Keeps the cause of a crash so it can be shown at the next start (instead of the app just "stopping"). */
object CrashReporter {
    private fun file(ctx: Context) = File(ctx.filesDir, "last_crash.txt")
    private fun logFile(ctx: Context) = File(ctx.filesDir, "problems.log")

    /** App, Android and phone details, so a report is useful without asking questions. Never contains keys or chat text. */
    fun deviceInfo(ctx: Context): String {
        val v = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrDefault("?")
        return "Mobile AI Coder $v · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}"
    }

    /** Adds one entry to the permanent log (kept until the user clears it; the newest 60 KB are kept). */
    @Synchronized fun record(ctx: Context, title: String, detail: String = "") {
        runCatching {
            val f = logFile(ctx)
            val old = if (f.isFile) f.readText() else ""
            val entry = "[${stamp()}] $title\n${detail.take(3000)}\n\n"
            f.writeText((entry + old).take(60_000))
        }
    }
    fun readLog(ctx: Context): String = logFile(ctx).takeIf { it.isFile }?.readText().orEmpty()
    fun clearLog(ctx: Context) { logFile(ctx).delete() }
    /** The text to send to the developer: device line + the whole log. */
    fun fullReport(ctx: Context): String = deviceInfo(ctx) + "\n\n" + readLog(ctx).ifBlank { "(no problems recorded)" }
    private fun stamp() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    fun install(ctx: Context) {
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            if (t.name.startsWith("bg-")) { record(ctx, "Helper thread error (ignored) ${t.name}", e.stackTraceToString().take(800)); return@setDefaultUncaughtExceptionHandler }   // helper threads must never take the app down
            runCatching { file(ctx).writeText("${stamp()}  thread ${t.name}\n${e.stackTraceToString().take(6000)}") }
            record(ctx, "CRASH on thread ${t.name}", e.stackTraceToString().take(2500))
            old?.uncaughtException(t, e)
        }
    }

    /** What went wrong last time: our own crash trace, or why Android ended the process (low memory, native crash, …). */
    fun pendingReport(ctx: Context): String? {
        val parts = mutableListOf<String>()
        file(ctx).takeIf { it.isFile }?.readText()?.let { parts += "Crash:\n$it" }
        if (Build.VERSION.SDK_INT >= 30) runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val seen = ctx.getSharedPreferences("diag", Context.MODE_PRIVATE)
            val last = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 3).firstOrNull { it.timestamp > seen.getLong("seen", 0) }
            if (last != null) {
                seen.edit().putLong("seen", last.timestamp).apply()
                val bad = setOf(ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_ANR,
                    ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE, ApplicationExitInfo.REASON_INITIALIZATION_FAILURE)
                if (last.reason in bad) { val m = "Android ended the app: ${reasonName(last.reason)} ${last.description.orEmpty()}\n(RAM at that time: ${last.pss / 1024} MB)"; parts += m; record(ctx, "App ended by Android", m) }
            }
        }
        return parts.joinToString("\n\n").ifBlank { null }
    }

    fun clear(ctx: Context) { file(ctx).delete() }

    private fun reasonName(r: Int) = when (r) {
        ApplicationExitInfo.REASON_CRASH -> "CRASH"; ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE CRASH"; ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW MEMORY (Android closed it to free RAM)"
        ApplicationExitInfo.REASON_ANR -> "NOT RESPONDING"; ApplicationExitInfo.REASON_SIGNALED -> "KILLED BY SIGNAL"; ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "TOO MUCH RESOURCE USE"; else -> "OTHER ($r)"
    }
}
