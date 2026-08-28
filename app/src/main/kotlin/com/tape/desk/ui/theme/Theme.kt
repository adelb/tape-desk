package com.tape.desk.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val scheme = darkColorScheme(
    primary = Carbon.buttonPrimary,
    onPrimary = Carbon.textOnColor,
    primaryContainer = Carbon.highlight,
    onPrimaryContainer = Carbon.textPrimary,
    secondary = Carbon.interactive,
    onSecondary = Carbon.textOnColor,
    tertiary = Carbon.link,
    background = Carbon.background,
    onBackground = Carbon.textPrimary,
    surface = Carbon.background,
    onSurface = Carbon.textPrimary,
    surfaceVariant = Carbon.layer01,
    onSurfaceVariant = Carbon.textSecondary,
    surfaceContainer = Carbon.layer01,
    surfaceContainerHigh = Carbon.layer02,
    surfaceContainerHighest = Carbon.layer03,
    surfaceContainerLow = Carbon.layer01,
    surfaceContainerLowest = Carbon.background,
    outline = Carbon.borderStrong,
    outlineVariant = Carbon.borderSubtle00,
    error = Carbon.error,
    onError = Carbon.textOnColor,
    scrim = Carbon.background
)

/** Carbon is square. Every Material corner collapses to the same 0dp. */
private val squareShapes = Shapes(
    extraSmall = RoundedCornerShape(0.dp),
    small = RoundedCornerShape(0.dp),
    medium = RoundedCornerShape(0.dp),
    large = RoundedCornerShape(0.dp),
    extraLarge = RoundedCornerShape(0.dp)
)

@Composable
fun TapeTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = TapeTypography, shapes = squareShapes, content = content)
}

/** Carbon's 8px spacing scale. */
object Space {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
}
