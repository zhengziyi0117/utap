package dev.utap.ui

import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.utap.data.AppI18n
import dev.utap.data.HighlightColor

enum class ThemeMode {
    SYSTEM, LIGHT, DARK;
    val label: String get() = when (this) {
        SYSTEM -> AppI18n.pick("System", "跟随系统", "跟隨系統", "システム")
        LIGHT -> AppI18n.pick("Light", "浅色", "淺色", "ライト")
        DARK -> AppI18n.pick("Dark", "深色", "深色", "ダーク")
    }
}

@ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
fun supportsDynamicColor(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

val Mono = FontFamily.Monospace

/** Each foreground can be used on its matching container or on a theme surface. */
@Immutable
data class UTapSemanticColors(
    val success: Color,
    val successContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val info: Color,
    val infoContainer: Color,
    val accent: Color,
    val accentContainer: Color,
)

private val LightSemanticColors = UTapSemanticColors(
    success = Color(0xFF125438),
    successContainer = Color(0xFFC9F2DC),
    warning = Color(0xFF704400),
    warningContainer = Color(0xFFFFE5B4),
    info = Color(0xFF194C88),
    infoContainer = Color(0xFFDAE9FF),
    accent = Color(0xFF5C4084),
    accentContainer = Color(0xFFEEDFFF),
)

private val DarkSemanticColors = UTapSemanticColors(
    success = Color(0xFF98DFB9),
    successContainer = Color(0xFF183E2D),
    warning = Color(0xFFF2CF87),
    warningContainer = Color(0xFF473416),
    info = Color(0xFFAFD0FB),
    infoContainer = Color(0xFF203953),
    accent = Color(0xFFD5BDF0),
    accentContainer = Color(0xFF3B2D4B),
)

val LocalUTapColors = staticCompositionLocalOf { LightSemanticColors }

@Composable
fun highlightStripeAndTint(color: HighlightColor): Pair<Color, Color> {
    val semantic = LocalUTapColors.current
    val scheme = MaterialTheme.colorScheme
    val stripe = when (color) {
        HighlightColor.RED -> scheme.error
        HighlightColor.AMBER -> semantic.warning
        HighlightColor.BLUE -> semantic.info
        HighlightColor.GREEN -> semantic.success
        HighlightColor.GRAY -> scheme.outline
    }
    return stripe to stripe.copy(alpha = .10f)
}

private val LightColors = lightColorScheme(
    primary = Color(0xFF204DB5),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE6FF),
    onPrimaryContainer = Color(0xFF132F6E),
    inversePrimary = Color(0xFFB4C8FF),
    secondary = Color(0xFF475675),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDE5F8),
    onSecondaryContainer = Color(0xFF25334D),
    tertiary = Color(0xFF634578),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF1DDFB),
    onTertiaryContainer = Color(0xFF432753),
    error = Color(0xFFA72B27),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD5),
    onErrorContainer = Color(0xFF641913),
    background = Color(0xFFF9F9FF),
    onBackground = Color(0xFF191C24),
    surface = Color(0xFFF9F9FF),
    onSurface = Color(0xFF191C24),
    surfaceVariant = Color(0xFFE1E5F0),
    onSurfaceVariant = Color(0xFF424958),
    surfaceTint = Color(0xFF204DB5),
    surfaceDim = Color(0xFFD8DAE2),
    surfaceBright = Color(0xFFF9F9FF),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF3F4FB),
    surfaceContainer = Color(0xFFEDEFF7),
    surfaceContainerHigh = Color(0xFFE7E9F2),
    surfaceContainerHighest = Color(0xFFE1E3EC),
    inverseSurface = Color(0xFF2E3039),
    inverseOnSurface = Color(0xFFF1F0F9),
    outline = Color(0xFF697181),
    outlineVariant = Color(0xFFC1C6D4),
    scrim = Color.Black,
    primaryFixed = Color(0xFFDCE6FF),
    primaryFixedDim = Color(0xFFB4C8FF),
    onPrimaryFixed = Color(0xFF0B204F),
    onPrimaryFixedVariant = Color(0xFF203F82),
    secondaryFixed = Color(0xFFDDE5F8),
    secondaryFixedDim = Color(0xFFBCC8E1),
    onSecondaryFixed = Color(0xFF142039),
    onSecondaryFixedVariant = Color(0xFF35435E),
    tertiaryFixed = Color(0xFFF1DDFB),
    tertiaryFixedDim = Color(0xFFD9BFE6),
    onTertiaryFixed = Color(0xFF2B173A),
    onTertiaryFixedVariant = Color(0xFF51345F),
)

private val DarkColors = darkColorScheme(
    primary = LightColors.primaryFixedDim,
    onPrimary = Color(0xFF102D69),
    primaryContainer = Color(0xFF233F7B),
    onPrimaryContainer = LightColors.primaryFixed,
    inversePrimary = LightColors.primary,
    secondary = LightColors.secondaryFixedDim,
    onSecondary = Color(0xFF25314A),
    secondaryContainer = Color(0xFF35435D),
    onSecondaryContainer = LightColors.secondaryFixed,
    tertiary = LightColors.tertiaryFixedDim,
    onTertiary = Color(0xFF3B2549),
    tertiaryContainer = Color(0xFF50355E),
    onTertiaryContainer = LightColors.tertiaryFixed,
    error = Color(0xFFFFB4A9),
    onError = Color(0xFF5E1712),
    errorContainer = Color(0xFF782722),
    onErrorContainer = Color(0xFFFFDAD5),
    background = Color(0xFF11131A),
    onBackground = Color(0xFFE2E4ED),
    surface = Color(0xFF11131A),
    onSurface = Color(0xFFE2E4ED),
    surfaceVariant = Color(0xFF404652),
    onSurfaceVariant = Color(0xFFC1C7D6),
    surfaceTint = LightColors.primaryFixedDim,
    surfaceDim = Color(0xFF11131A),
    surfaceBright = Color(0xFF373A43),
    surfaceContainerLowest = Color(0xFF0C0E14),
    surfaceContainerLow = Color(0xFF191C24),
    surfaceContainer = Color(0xFF1E2029),
    surfaceContainerHigh = Color(0xFF282B35),
    surfaceContainerHighest = Color(0xFF333640),
    inverseSurface = Color(0xFFE2E4ED),
    inverseOnSurface = Color(0xFF2E3039),
    outline = Color(0xFF959CAE),
    outlineVariant = Color(0xFF424956),
    scrim = Color.Black,
    primaryFixed = LightColors.primaryFixed,
    primaryFixedDim = LightColors.primaryFixedDim,
    onPrimaryFixed = LightColors.onPrimaryFixed,
    onPrimaryFixedVariant = LightColors.onPrimaryFixedVariant,
    secondaryFixed = LightColors.secondaryFixed,
    secondaryFixedDim = LightColors.secondaryFixedDim,
    onSecondaryFixed = LightColors.onSecondaryFixed,
    onSecondaryFixedVariant = LightColors.onSecondaryFixedVariant,
    tertiaryFixed = LightColors.tertiaryFixed,
    tertiaryFixedDim = LightColors.tertiaryFixedDim,
    onTertiaryFixed = LightColors.onTertiaryFixed,
    onTertiaryFixedVariant = LightColors.onTertiaryFixedVariant,
)

val UTapShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(26.dp),
)

val UTapTypography = Typography().run {
    copy(
        headlineLarge = headlineLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
        headlineMedium = headlineMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.Medium),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.Medium),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
        bodyMedium = bodyMedium.copy(lineHeight = 22.sp),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
}

@Composable
fun UTapTheme(
    dark: Boolean,
    dynamicColor: Boolean = true,
    amoledBlack: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = if (dynamicColor && supportsDynamicColor()) {
        val context = LocalContext.current
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (dark) DarkColors else LightColors
    }
    CompositionLocalProvider(LocalUTapColors provides (if (dark) DarkSemanticColors else LightSemanticColors)) {
        MaterialTheme(
            colorScheme = if (dark && amoledBlack) colorScheme.copy(
                background = Color.Black,
                surface = Color.Black,
                surfaceDim = Color.Black,
                surfaceContainerLowest = Color.Black,
                surfaceContainerLow = Color(0xFF0A0A0E),
                surfaceContainer = Color(0xFF121218),
                surfaceContainerHigh = Color(0xFF1A1A22),
                surfaceContainerHighest = Color(0xFF23232D),
            ) else colorScheme,
            typography = UTapTypography,
            shapes = UTapShapes,
            content = content,
        )
    }
}
