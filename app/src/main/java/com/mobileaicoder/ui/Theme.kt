package com.mobileaicoder.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Emerald = Color(0xFF00FF88)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Emerald, onPrimary = Color.Black,
            background = Color.Black, onBackground = Color.White,
            surface = Color(0xFF0B0B0B), onSurface = Color.White,
            surfaceVariant = Color(0xFF161616), onSurfaceVariant = Color(0xFFBDBDBD),
            secondaryContainer = Color(0xFF0E2A1D), onSecondaryContainer = Emerald,
            error = Color(0xFFFF6B6B),
        ),
        content = content
    )
}
