package com.chosenplayer.tv.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val NavyDeep = Color(0xFF0E1626)
val NavyMain = Color(0xFF131E33)
val NavyPanel = Color(0xFF1A2842)
val NavySurface = Color(0xFF233554)
val NavyCardIdle = Color(0xFF1D2C47)
val NavyBorder = Color(0xFF425A80)

val RoyalGold = Color(0xFFF0C45E)
val RoyalGoldLight = Color(0xFFFCE39D)
val RoyalGoldDark = Color(0xFFC6993B)

val TurqAccent = Color(0xFF14A8A3)
val TurqBright = Color(0xFF5EEAD4)
val SportsOrange = Color(0xFFF59E0B)
val DangerRed = Color(0xFFEF4444)

val TextPrimary = Color(0xFFF8FAFC)
val TextSecondary = Color(0xFFDCE6F4)
val TextMuted = Color(0xFFBAC8DC)

private val ChosenDarkColors = darkColorScheme(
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
        colorScheme = ChosenDarkColors,
        content = content
    )
}
