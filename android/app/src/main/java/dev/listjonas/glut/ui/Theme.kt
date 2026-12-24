package dev.listjonas.glut.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.data.ThemeMode

val Ember = Color(0xFFFF6A2B)

private val Dark = darkColorScheme(
    primary = Color(0xFFFF8A5B), onPrimary = Color(0xFF3B1100), primaryContainer = Color(0xFF6A2608), onPrimaryContainer = Color(0xFFFFDBCD),
    secondary = Color(0xFFE2BFB1), onSecondary = Color(0xFF412B22), secondaryContainer = Color(0xFF3A302C), onSecondaryContainer = Color(0xFFF6DED5),
    tertiary = Color(0xFFFFB95C), onTertiary = Color(0xFF462A00), tertiaryContainer = Color(0xFF4A3410), onTertiaryContainer = Color(0xFFFFDDB3),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005), errorContainer = Color(0xFF7A1A14), onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF111112), onBackground = Color(0xFFE9E6E5), surface = Color(0xFF111112), onSurface = Color(0xFFE9E6E5),
    surfaceVariant = Color(0xFF2B2A2A), onSurfaceVariant = Color(0xFFC3BDBA), outline = Color(0xFF8C8784), outlineVariant = Color(0xFF3B3938),
    surfaceContainerLowest = Color(0xFF0B0B0C), surfaceContainerLow = Color(0xFF19191A), surfaceContainer = Color(0xFF1E1D1E),
    surfaceContainerHigh = Color(0xFF282728), surfaceContainerHighest = Color(0xFF333132), inverseSurface = Color(0xFFE9E6E5), inverseOnSurface = Color(0xFF2F2E2E), inversePrimary = Color(0xFFA63C0B),
)

private val Light = lightColorScheme(
    primary = Color(0xFFB2410E), onPrimary = Color.White, primaryContainer = Color(0xFFFFDBCD), onPrimaryContainer = Color(0xFF380D00),
    secondary = Color(0xFF75574B), onSecondary = Color.White, secondaryContainer = Color(0xFFF3E3DC), onSecondaryContainer = Color(0xFF2B160D),
    tertiary = Color(0xFF7D5700), onTertiary = Color.White, tertiaryContainer = Color(0xFFFFDDB3), onTertiaryContainer = Color(0xFF281800),
    background = Color(0xFFFBF9F8), onBackground = Color(0xFF1C1B1B), surface = Color(0xFFFBF9F8), onSurface = Color(0xFF1C1B1B),
    surfaceVariant = Color(0xFFEAE5E3), onSurfaceVariant = Color(0xFF524D4A), outline = Color(0xFF83796F), outlineVariant = Color(0xFFD6CFCB),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF5F2F1), surfaceContainer = Color(0xFFF0EDEB),
    surfaceContainerHigh = Color(0xFFEAE7E5), surfaceContainerHighest = Color(0xFFE4E1DF),
)

private val GlutShapes = Shapes(small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(22.dp), extraLarge = RoundedCornerShape(30.dp))

private val GlutType = Typography().run {
    copy(
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
        titleSmall = titleSmall.copy(fontWeight = FontWeight.SemiBold),
    )
}

@Composable
fun isDark(s: Settings) = when (s.theme) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.DARK -> true; ThemeMode.LIGHT -> false }

@Composable
fun GlutTheme(settings: Settings, dark: Boolean = isDark(settings), content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scheme: ColorScheme = remember(dark, settings.dynamicColor) {
        if (settings.dynamicColor && Build.VERSION.SDK_INT >= 31) { if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context) }
        else if (dark) Dark else Light
    }
    MaterialTheme(colorScheme = scheme, shapes = GlutShapes, typography = GlutType, content = content)
}
