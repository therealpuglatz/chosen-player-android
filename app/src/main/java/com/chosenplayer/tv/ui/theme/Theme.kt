package com.chosenplayer.tv.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val NavyDeep = Color(0xFF090D16)
val NavyMain = Color(0xFF0E1420)
val NavyPanel = Color(0xFF141D2C)
val NavySurface = Color(0xFF1C293D)
val NavyBorder = Color(0xFF2D3E56)

val RoyalGold = Color(0xFFE8BC5A)
val RoyalGoldLight = Color(0xFFF5D88E)
val RoyalGoldDark = Color(0xFFB58C35)

val TurqAccent = Color(0xFF109894)
val TurqBright = Color(0xFF48E0C6)
val SportsOrange = Color(0xFFD97706)
val DangerRed = Color(0xFFDC2626)

val TextPrimary = Color(0xFFE6EDF7)
val TextMuted = Color(0xFF94A3B8)

private val ChosenDarkColors = darkColorScheme(
    primary = RoyalGold,
    onPrimary = NavyMain,
    secondary = TurqAccent,
    onSecondary = Color.White,
    background = NavyMain,
    onBackground = TextPrimary,
    surface = NavyPanel,
    onSurface = TextPrimary,
    surfaceVariant = NavySurface,
    onSurfaceVariant = TextMuted,
    outline = NavyBorder,
    error = DangerRed
)

@Composable
fun ChosenPlayerTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ChosenDarkColors,
        content = content
    )
}
