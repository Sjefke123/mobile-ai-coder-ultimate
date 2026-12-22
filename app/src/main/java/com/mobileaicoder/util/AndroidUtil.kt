package com.mobileaicoder.util

/** Opens another app/screen; shows a message instead of crashing when nothing on the phone can handle it. */
fun safeStart(ctx: android.content.Context, intent: android.content.Intent, onFail: (String) -> Unit = {}) {
    try { ctx.startActivity(intent.also { if (ctx !is android.app.Activity) it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }) }
    catch (e: android.content.ActivityNotFoundException) { onFail("No app on this phone can open this.") }
    catch (e: SecurityException) { onFail("Not allowed to open this.") }
}
