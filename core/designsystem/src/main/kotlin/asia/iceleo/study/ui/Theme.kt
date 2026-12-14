package asia.iceleo.study.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class StudyAppearance(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色"),
    ;

    companion object {
        fun fromPreference(saved: String?): StudyAppearance =
            entries.firstOrNull { it.name == saved } ?: SYSTEM
    }
}

val LocalStudyDarkTheme = staticCompositionLocalOf { false }

private val LightColors = lightColorScheme(
    primary = Color(0xFF4F46DF),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE6E6FF),
    onPrimaryContainer = Color(0xFF332BA4),
    secondary = Color(0xFF435180),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE8EAFF),
    onSecondaryContainer = Color(0xFF3731BA),
    tertiary = Color(0xFF007563),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFCCF4E9),
    onTertiaryContainer = Color(0xFF085246),
    background = Color(0xFFF5F6FB),
    onBackground = Color(0xFF181C37),
    surface = Color.White,
    onSurface = Color(0xFF181C37),
    surfaceVariant = Color(0xFFEBEDF6),
    onSurfaceVariant = Color(0xFF58617B),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF8F9FE),
    surfaceContainer = Color(0xFFF2F3FB),
    surfaceContainerHigh = Color(0xFFEDEFF8),
    surfaceContainerHighest = Color(0xFFE6E9F5),
    outline = Color(0xFF8187A1),
    outlineVariant = Color(0xFFDFE2F0),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFBBB9FF),
    onPrimary = Color(0xFF211785),
    primaryContainer = Color(0xFF38337F),
    onPrimaryContainer = Color(0xFFE2DFFF),
    secondary = Color(0xFFB6C2F0),
    onSecondary = Color(0xFF1F2F5D),
    secondaryContainer = Color(0xFF34365F),
    onSecondaryContainer = Color(0xFFE2E1FF),
    tertiary = Color(0xFF79DCC6),
    onTertiary = Color(0xFF00392F),
    tertiaryContainer = Color(0xFF154F44),
    onTertiaryContainer = Color(0xFFB7F9EB),
    background = Color(0xFF101220),
    onBackground = Color(0xFFF0F1FF),
    surface = Color(0xFF1A1D31),
    onSurface = Color(0xFFF0F1FF),
    surfaceVariant = Color(0xFF2C314A),
    onSurfaceVariant = Color(0xFFBAC1DA),
    surfaceContainerLowest = Color(0xFF141626),
    surfaceContainerLow = Color(0xFF1A1D31),
    surfaceContainer = Color(0xFF21253B),
    surfaceContainerHigh = Color(0xFF292D44),
    surfaceContainerHighest = Color(0xFF313651),
    outline = Color(0xFF8991AE),
    outlineVariant = Color(0xFF363B56),
)

private val StudyShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private val StudyTypography = Typography().run {
    copy(
        headlineMedium = headlineMedium.copy(fontSize = 27.sp, fontWeight = FontWeight.Bold),
        titleLarge = titleLarge.copy(fontSize = 21.sp, fontWeight = FontWeight.SemiBold),
        titleMedium = titleMedium.copy(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
        bodyLarge = bodyLarge.copy(letterSpacing = 0.sp),
        bodyMedium = bodyMedium.copy(lineHeight = 22.sp, letterSpacing = 0.sp),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
}

@Composable
fun ZhixueTheme(
    appearance: StudyAppearance = StudyAppearance.SYSTEM,
    content: @Composable () -> Unit,
) {
    val dark = when (appearance) {
        StudyAppearance.SYSTEM -> isSystemInDarkTheme()
        StudyAppearance.LIGHT -> false
        StudyAppearance.DARK -> true
    }
    CompositionLocalProvider(LocalStudyDarkTheme provides dark) {
        MaterialTheme(
            colorScheme = if (dark) DarkColors else LightColors,
            typography = StudyTypography,
            shapes = StudyShapes,
            content = content,
        )
    }
}
