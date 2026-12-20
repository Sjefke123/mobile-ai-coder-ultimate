package com.mobileaicoder.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val Terracotta = Color(0xFFD97757)

private val Dark = darkColorScheme(
    primary = Terracotta, onPrimary = Color(0xFF1A0E09),
    background = Color(0xFF262624), onBackground = Color(0xFFFAF9F5),
    surface = Color(0xFF262624), onSurface = Color(0xFFFAF9F5),
    surfaceVariant = Color(0xFF30302E), onSurfaceVariant = Color(0xFFB7B5A9),
    surfaceContainer = Color(0xFF1F1E1D), secondaryContainer = Color(0xFF3D3A36), onSecondaryContainer = Color(0xFFFAF9F5),
    outline = Color(0xFF4A4945), error = Color(0xFFE5806F),
)
private val Light = lightColorScheme(
    primary = Color(0xFFC6613F), onPrimary = Color.White,
    background = Color(0xFFFAF9F5), onBackground = Color(0xFF141413),
    surface = Color(0xFFFAF9F5), onSurface = Color(0xFF141413),
    surfaceVariant = Color(0xFFF0EEE6), onSurfaceVariant = Color(0xFF5E5D59),
    surfaceContainer = Color(0xFFF0EEE6), secondaryContainer = Color(0xFFE8E4D8), onSecondaryContainer = Color(0xFF141413),
    outline = Color(0xFFD3D0C4), error = Color(0xFFB3412F),
)

private val Serif = FontFamily.Serif
private val Type = Typography().let {
    it.copy(
        headlineSmall = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Medium, fontSize = 26.sp),
        titleMedium = it.titleMedium.copy(fontWeight = FontWeight.Medium),
    )
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, typography = Type, content = content)
}
