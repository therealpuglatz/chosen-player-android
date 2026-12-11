package com.chosenplayer.tv.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Lighter, neutral-cool Slate-Teal palette (pleasant on TV eyes, zero dark purple cast)
val NavyDeep = Color(0xFF1E2D38)
val NavyMain = Color(0xFF273947)
val NavyPanel = Color(0xFF314657)
val NavySurface = Color(0xFF3B5468)
val NavyCardIdle = Color(0xFF364D60)
val NavyBorder = Color(0xFF5D7B94)

val RoyalGold = Color(0xFFF6CE6E)
val RoyalGoldLight = Color(0xFFFEE8A6)
val RoyalGoldDark = Color(0xFFD4A742)

val TurqAccent = Color(0xFF17A59D)
val TurqBright = Color(0xFF67F3DF)
val SportsOrange = Color(0xFFF59E0B)
val DangerRed = Color(0xFFEF4444)

val TextPrimary = Color(0xFFFFFFFF)
val TextSecondary = Color(0xFFEDF4FA)
val TextMuted = Color(0xFFC8DAE8)

private val ChosenSlateColors = darkColorScheme(
    primary = RoyalGold,
    onPrimary = NavyDeep,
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
        colorScheme = ChosenSlateColors,
        content = content
    )
}
