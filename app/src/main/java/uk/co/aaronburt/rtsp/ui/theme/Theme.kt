package uk.co.aaronburt.rtsp.ui.theme

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** True where the dark palette is in use: the dark theme, and video areas in either theme. */
val LocalDarkPalette = staticCompositionLocalOf { true }

private val dark: Boolean
    @Composable @ReadOnlyComposable get() = LocalDarkPalette.current

val Amber = Color(0xFFFFB224)
val AmberContainer = Color(0xFF3A2E12)
val AmberBorder: Color
    @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF5A461A) else Color(0xFFE0B464)
val OnAmber = Color(0xFF1A1305)
val Danger = Color(0xFFFF5D52)
val DangerText: Color
    @Composable @ReadOnlyComposable get() = if (dark) Color(0xFFFF7A70) else Color(0xFFC62828)
val DangerContainer: Color
    @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF3A2224) else Color(0xFFFFDAD6)
val OnDangerContainer: Color
    @Composable @ReadOnlyComposable get() = if (dark) Color(0xFFFFD3CF) else Color(0xFF5F1410)
val OfflineSurface: Color
    @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF1E1415) else Color(0xFFFFF1F0)
val OfflineVideo = Color(0xFF241617)
val RecordingContainer: Color
    @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF2A1617) else Color(0xFFFFE4E1)
val RecordingText: Color
    @Composable @ReadOnlyComposable get() = if (dark) Color(0xFFFF9A92) else Color(0xFFB3261E)
val Success = Color(0xFF3DD68C)
val StatusPending = Color(0xFFFF9500)
val Scrim = Color(0x99000000)

private val Ink = Color(0xFF0E1012)
private val Raised = Color(0xFF16191C)
private val RaisedHigh = Color(0xFF1D2125)
private val RaisedHighest = Color(0xFF2A2F35)
private val Rail = Color(0xFF121518)
private val Outline = Color(0xFF2E343A)
private val Divider = Color(0xFF23282D)
private val OnInk = Color(0xFFECEEF0)
private val Muted = Color(0xFFA1A8B0)

internal val DarkColors = darkColorScheme(
    primary = Amber,
    onPrimary = OnAmber,
    primaryContainer = AmberContainer,
    onPrimaryContainer = Amber,
    secondary = Amber,
    onSecondary = OnAmber,
    secondaryContainer = AmberContainer,
    onSecondaryContainer = Amber,
    tertiary = Success,
    onTertiary = OnAmber,
    error = Danger,
    onError = Color.Black,
    errorContainer = Color(0xFF3A2224),
    onErrorContainer = Color(0xFFFFD3CF),
    background = Ink,
    onBackground = OnInk,
    surface = Ink,
    onSurface = OnInk,
    surfaceVariant = Raised,
    onSurfaceVariant = Muted,
    surfaceTint = Amber,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Rail,
    surfaceContainer = Raised,
    surfaceContainerHigh = RaisedHigh,
    surfaceContainerHighest = RaisedHighest,
    outline = Outline,
    outlineVariant = Divider,
    scrim = Color.Black,
)

internal val LightColors = lightColorScheme(
    primary = Color(0xFF8A5A00),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDDB0),
    onPrimaryContainer = Color(0xFF2C1A00),
    secondary = Color(0xFF8A5A00),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFDDB0),
    onSecondaryContainer = Color(0xFF2C1A00),
    tertiary = Color(0xFF1E8E5A),
    onTertiary = Color.White,
    error = Color(0xFFC62828),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF4F5F7),
    onBackground = Color(0xFF15181B),
    surface = Color(0xFFF4F5F7),
    onSurface = Color(0xFF15181B),
    surfaceVariant = Color(0xFFE6E9EC),
    onSurfaceVariant = Color(0xFF555C64),
    surfaceTint = Color(0xFF8A5A00),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFEDEFF2),
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFE9ECEF),
    surfaceContainerHighest = Color(0xFFE0E3E7),
    outline = Color(0xFFC2C8CF),
    outlineVariant = Color(0xFFDDE1E5),
    scrim = Color.Black,
)

@Composable
fun RtspTheme(darkTheme: Boolean = true, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalDarkPalette provides darkTheme) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            typography = RtspTypography,
            content = content,
        )
    }
}

/** Keeps video and its overlays on the dark palette, so white text over the picture stays readable in the light theme. */
@Composable
fun DarkVideoArea(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalDarkPalette provides true) {
        MaterialTheme(colorScheme = DarkColors, typography = MaterialTheme.typography) {
            CompositionLocalProvider(LocalContentColor provides DarkColors.onSurface, content = content)
        }
    }
}
