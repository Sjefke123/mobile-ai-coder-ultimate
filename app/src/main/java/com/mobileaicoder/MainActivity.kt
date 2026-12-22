package com.mobileaicoder

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.mobileaicoder.ui.AppRoot
import com.mobileaicoder.ui.AppTheme

class MainActivity : ComponentActivity() {
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private fun handleShare(i: android.content.Intent?) {
        if (i?.action == android.content.Intent.ACTION_SEND) i.getStringExtra(android.content.Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }?.let { (application as MobileApp).state.incomingShare = it }
    }

    override fun onNewIntent(intent: android.content.Intent) { super.onNewIntent(intent); handleShare(intent) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // so the "AI is working" notification can show while the app runs in the background
        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        val state = (application as MobileApp).state
        handleShare(intent)
        setContent { AppTheme { AppRoot(state) } }
    }
}
