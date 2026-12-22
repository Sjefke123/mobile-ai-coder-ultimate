package com.mobileaicoder.util

/**
 * Starts a helper thread that can never take the app down: any error inside it (for example "read interrupted by close()"
 * when a process is stopped while its output is being read) is swallowed. Names start with "bg-" so the crash handler knows.
 */
fun daemon(name: String, block: () -> Unit): Thread =
    Thread({ try { block() } catch (_: Throwable) { } }, "bg-$name").apply { isDaemon = true; start() }


/** Opens another app/screen; shows a message instead of crashing when nothing on the phone can handle it. */
fun safeStart(ctx: android.content.Context, intent: android.content.Intent, onFail: (String) -> Unit = {}) {
    try { ctx.startActivity(intent.also { if (ctx !is android.app.Activity) it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }) }
    catch (e: android.content.ActivityNotFoundException) { onFail("No app on this phone can open this.") }
    catch (e: SecurityException) { onFail("Not allowed to open this.") }
}
