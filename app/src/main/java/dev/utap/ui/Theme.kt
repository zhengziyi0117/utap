package dev.utap.ui

import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val Blue = Color(0xFF2463D4)
val Green = Color(0xFF18815D)
val Amber = Color(0xFFD97706)
val Purple = Color(0xFF7C3AED)

private val LightColors = lightColorScheme(
    primary = Blue, onPrimary = Color.White, primaryContainer = Color(0xFFE0EBFF),
    onPrimaryContainer = Color(0xFF16469E), secondary = Color(0xFF54627A),
    secondaryContainer = Color(0xFFE7EDF7), onSecondaryContainer = Color(0xFF263B5B),
    background = Color(0xFFF8FAFD), onBackground = Color(0xFF202631),
    surface = Color.White, onSurface = Color(0xFF202631),
    surfaceVariant = Color(0xFFF0F3F8), onSurfaceVariant = Color(0xFF717A89),
    outline = Color(0xFFB9C2D0), outlineVariant = Color(0xFFE8ECF2),
    surfaceContainer = Color(0xFFF1F4F9), surfaceContainerLow = Color(0xFFF6F8FC),
    surfaceContainerHigh = Color(0xFFEAF0F9), error = Color(0xFFB64343),
)
private val DarkColors = darkColorScheme(
    primary = Color(0xFFA8C7FA), onPrimary = Color(0xFF153769), primaryContainer = Color(0xFF233F69),
    onPrimaryContainer = Color(0xFFD5E3FF), secondaryContainer = Color(0xFF303C50),
    background = Color(0xFF11151C), surface = Color(0xFF191E27),
    onSurface = Color(0xFFE3E7EF), onBackground = Color(0xFFE3E7EF),
    surfaceVariant = Color(0xFF242B36), onSurfaceVariant = Color(0xFF9DA9BC),
    outlineVariant = Color(0xFF303744), surfaceContainer = Color(0xFF202733),
    surfaceContainerLow = Color(0xFF1C222C), surfaceContainerHigh = Color(0xFF283244),
)

@Composable fun UTapTheme(dark: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if(dark) DarkColors else LightColors, typography = Typography(
        headlineLarge = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.8).sp),
        headlineMedium = TextStyle(fontSize = 27.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
        titleLarge = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.Medium),
        titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium),
        bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 24.sp),
        bodyMedium = TextStyle(fontSize = 13.sp, lineHeight = 21.sp),
        bodySmall = TextStyle(fontSize = 11.sp, lineHeight = 17.sp),
        labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
        labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
        labelSmall = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Medium),
    ), content = content)
}

val Mono = FontFamily.Monospace
