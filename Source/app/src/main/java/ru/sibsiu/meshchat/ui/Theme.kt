package ru.sibsiu.meshchat.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val MeshGreen = Color(0xFF1F6F4A)
private val MeshGreenDark = Color(0xFF0E3D28)
private val MeshAmber = Color(0xFFB8860B)

private val LightColors = lightColorScheme(
    primary = MeshGreen,
    secondary = MeshAmber,
)

private val DarkColors = darkColorScheme(
    primary = MeshGreen,
    secondary = MeshAmber,
    background = MeshGreenDark,
)

@Composable
fun MeshTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        content = content,
    )
}
