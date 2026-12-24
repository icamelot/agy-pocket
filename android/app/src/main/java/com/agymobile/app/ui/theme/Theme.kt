package com.agymobile.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColors = darkColorScheme(
    primary = Color(0xFF10A37F),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF1F3B34),
    onPrimaryContainer = Color(0xFFD2F7EC),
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
    primary = Color(0xFF10A37F),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD8F5EC),
    onPrimaryContainer = Color(0xFF083D2F),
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
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}
