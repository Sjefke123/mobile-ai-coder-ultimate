package com.mobileaicoder

import android.app.Application
import com.mobileaicoder.ui.AppState

/** The app state lives as long as the process, so chats and downloads keep running when the screen is closed. */
class MobileApp : Application() {
    val state: AppState by lazy { AppState(this) }
    override fun onCreate() { super.onCreate(); CrashReporter.install(this) }
}
