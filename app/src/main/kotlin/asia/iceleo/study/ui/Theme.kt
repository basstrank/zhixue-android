package asia.iceleo.study.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF126653),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCDECE0),
    onPrimaryContainer = Color(0xFF123D32),
    secondaryContainer = Color(0xFFDCEDE7),
    onSecondaryContainer = Color(0xFF18382E),
    background = Color(0xFFF4F7F5),
    onBackground = Color(0xFF162620),
    surface = Color.White,
    onSurface = Color(0xFF162620),
    surfaceVariant = Color(0xFFE7EEE9),
    onSurfaceVariant = Color(0xFF4D6158),
    outline = Color(0xFF788B81),
    outlineVariant = Color(0xFFD4E0D9),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF9CE0C5),
    onPrimary = Color(0xFF07392B),
    primaryContainer = Color(0xFF1A4D3E),
    onPrimaryContainer = Color(0xFFCBF5E2),
    secondaryContainer = Color(0xFF27473B),
    onSecondaryContainer = Color(0xFFD3F2E4),
    background = Color(0xFF101916),
    onBackground = Color(0xFFE0EFE8),
    surface = Color(0xFF18241F),
    onSurface = Color(0xFFE0EFE8),
    surfaceVariant = Color(0xFF25352D),
    onSurfaceVariant = Color(0xFFB6C9BE),
    outline = Color(0xFF80958A),
    outlineVariant = Color(0xFF364940),
)

@Composable
internal fun ZhixueTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        content = content,
    )
}
