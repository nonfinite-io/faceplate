package io.nonfinite.faceplate.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Scheme = darkColorScheme(
    primary = Color(0xFF4FB3FF),
    onPrimary = Color(0xFF00284A),
    secondary = Color(0xFF9CC9F0),
    background = Color(0xFF0E141B),
    onBackground = Color(0xFFE6EBF0),
    surface = Color(0xFF151D26),
    onSurface = Color(0xFFE6EBF0),
    surfaceVariant = Color(0xFF223040),
    onSurfaceVariant = Color(0xFFB7C3CF),
    outline = Color(0xFF55657A),
)

/** Always dark: a wall tablet in a dim room. */
@Composable
fun FaceplateTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, content = content)
}
