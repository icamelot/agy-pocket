package com.agymobile.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

private val DarkColors = darkColorScheme(
    primary = Color(0xFF3186FF),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF1A2F4F),
    onPrimaryContainer = Color(0xFFD6E6FF),
    secondary = Color(0xFF8E9BA8),
    background = Color(0xFF0F1115),
    onBackground = Color(0xFFECEFF4),
    surface = Color(0xFF161920),
    onSurface = Color(0xFFECEFF4),
    surfaceVariant = Color(0xFF232833),
    onSurfaceVariant = Color(0xFFA7B0BE),
    outline = Color(0xFF323947),
    error = Color(0xFFF87171),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF2563EB),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF1E3A8A),
    secondary = Color(0xFF5A6572),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF111418),
    surface = Color(0xFFF7F8FA),
    onSurface = Color(0xFF111418),
    surfaceVariant = Color(0xFFECEFF4),
    onSurfaceVariant = Color(0xFF5A6572),
    outline = Color(0xFFD5DCE5),
    error = Color(0xFFDC2626),
)

@Composable
fun AgyMobileTheme(
    themeMode: String = "system",
    fontScalePreset: String = "normal",
    content: @Composable () -> Unit,
) {
    val isDark = when (themeMode) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    val density = LocalDensity.current
    val fontMultiplier = when (fontScalePreset) {
        "small" -> 0.9f
        "large" -> 1.15f
        else -> 1.0f
    }

    CompositionLocalProvider(
        LocalDensity provides Density(
            density = density.density,
            fontScale = density.fontScale * fontMultiplier,
        )
    ) {
        MaterialTheme(
            colorScheme = if (isDark) DarkColors else LightColors,
            content = content,
        )
    }
}
