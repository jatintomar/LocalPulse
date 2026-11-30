package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.model.ThemeMode

@Immutable
data class PulseSemanticColors(
    val verified: Color,
    val verifiedContainer: Color,
    val checkpoint: Color,
    val checkpointContainer: Color,
    val danger: Color,
    val dangerContainer: Color,
    val radarStroke: Color,
    val radarGlow: Color
)

val LocalPulseColors = staticCompositionLocalOf {
    PulseSemanticColors(
        verified = EmeraldVerifiedLight,
        verifiedContainer = EmeraldContainerLight,
        checkpoint = AmberCheckpointLight,
        checkpointContainer = AmberContainerLight,
        danger = CoralErrorLight,
        dangerContainer = CoralContainerLight,
        radarStroke = SignalTeal,
        radarGlow = SignalTealContainerLight
    )
}

private val LightColorScheme = lightColorScheme(
    primary = SignalTeal,
    onPrimary = Color.White,
    primaryContainer = SignalTealContainerLight,
    onPrimaryContainer = SignalTealDark,
    secondary = SlateSecondary,
    onSecondary = Color.White,
    secondaryContainer = CardSurfaceVariantLight,
    onSecondaryContainer = SlateInk,
    tertiary = AmberCheckpointLight,
    onTertiary = Color.White,
    tertiaryContainer = AmberContainerLight,
    onTertiaryContainer = SlateInk,
    background = MistBackgroundLight,
    onBackground = SlateInk,
    surface = CardSurfaceLight,
    onSurface = SlateInk,
    surfaceVariant = CardSurfaceVariantLight,
    onSurfaceVariant = SlateSecondary,
    outline = SlateBorderLight,
    outlineVariant = Color(0xFFE2E8F0),
    error = CoralErrorLight,
    onError = Color.White,
    errorContainer = CoralContainerLight,
    onErrorContainer = CoralErrorLight
)

private val DarkColorScheme = darkColorScheme(
    primary = SignalTealBright,
    onPrimary = DeepCanvasDark,
    primaryContainer = SignalTealContainerDark,
    onPrimaryContainer = SignalTealBright,
    secondary = InkMutedDark,
    onSecondary = DeepCanvasDark,
    secondaryContainer = CardSurfaceVariantDark,
    onSecondaryContainer = InkLight,
    tertiary = AmberCheckpointDark,
    onTertiary = DeepCanvasDark,
    tertiaryContainer = AmberContainerDark,
    onTertiaryContainer = AmberCheckpointDark,
    background = DeepCanvasDark,
    onBackground = InkLight,
    surface = CardSurfaceDark,
    onSurface = InkLight,
    surfaceVariant = CardSurfaceVariantDark,
    onSurfaceVariant = InkMutedDark,
    outline = SlateBorderDark,
    outlineVariant = Color(0xFF1E2D3B),
    error = CoralErrorDark,
    onError = DeepCanvasDark,
    errorContainer = CoralContainerDark,
    onErrorContainer = CoralErrorDark
)

val LocalPulseShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun LocalPulseTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }

    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val semanticColors = if (darkTheme) {
        PulseSemanticColors(
            verified = EmeraldVerifiedDark,
            verifiedContainer = EmeraldContainerDark,
            checkpoint = AmberCheckpointDark,
            checkpointContainer = AmberContainerDark,
            danger = CoralErrorDark,
            dangerContainer = CoralContainerDark,
            radarStroke = SignalTealBright,
            radarGlow = SignalTealContainerDark
        )
    } else {
        PulseSemanticColors(
            verified = EmeraldVerifiedLight,
            verifiedContainer = EmeraldContainerLight,
            checkpoint = AmberCheckpointLight,
            checkpointContainer = AmberContainerLight,
            danger = CoralErrorLight,
            dangerContainer = CoralContainerLight,
            radarStroke = SignalTeal,
            radarGlow = SignalTealContainerLight
        )
    }

    CompositionLocalProvider(LocalPulseColors provides semanticColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = LocalPulseTypography,
            shapes = LocalPulseShapes,
            content = content
        )
    }
}
