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
import com.example.model.ColorPalettePreset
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
        radarStroke = CrispPrimaryLight,
        radarGlow = CrispPrimaryContainerLight
    )
}

private val CyberMintDarkColorScheme = darkColorScheme(
    primary = CyberPrimaryDark,
    onPrimary = CyberOnPrimaryDark,
    primaryContainer = CyberPrimaryContainerDark,
    onPrimaryContainer = CyberOnPrimaryContainerDark,
    secondary = CyberSecondaryDark,
    onSecondary = CyberOnSecondaryDark,
    secondaryContainer = CyberSecondaryContainerDark,
    onSecondaryContainer = CyberOnSecondaryContainerDark,
    tertiary = AmberCheckpointDark,
    onTertiary = CyberOnPrimaryDark,
    tertiaryContainer = AmberContainerDark,
    onTertiaryContainer = AmberCheckpointDark,
    background = CyberCanvasDark,
    onBackground = CyberTextPrimaryDark,
    surface = CyberCardDark,
    onSurface = CyberTextPrimaryDark,
    surfaceVariant = CyberSurfaceVariantDark,
    onSurfaceVariant = CyberTextMutedDark,
    outline = CyberBorderDark,
    outlineVariant = CyberBorderSubtleDark,
    error = CoralErrorDark,
    onError = Color.White,
    errorContainer = CoralContainerDark,
    onErrorContainer = CoralErrorDark
)

private val ObsidianCobaltDarkColorScheme = darkColorScheme(
    primary = ObsidianPrimaryDark,
    onPrimary = ObsidianOnPrimaryDark,
    primaryContainer = ObsidianPrimaryContainerDark,
    onPrimaryContainer = ObsidianOnPrimaryContainerDark,
    secondary = ObsidianSecondaryDark,
    onSecondary = ObsidianOnSecondaryDark,
    secondaryContainer = ObsidianSecondaryContainerDark,
    onSecondaryContainer = ObsidianOnSecondaryContainerDark,
    tertiary = ObsidianWarningDark,
    onTertiary = ObsidianOnPrimaryDark,
    tertiaryContainer = ObsidianWarningContainerDark,
    onTertiaryContainer = ObsidianWarningDark,
    background = ObsidianCanvasDark,
    onBackground = ObsidianTextPrimaryDark,
    surface = ObsidianCardDark,
    onSurface = ObsidianTextPrimaryDark,
    surfaceVariant = ObsidianSurfaceVariantDark,
    onSurfaceVariant = ObsidianTextMutedDark,
    outline = ObsidianBorderDark,
    outlineVariant = ObsidianBorderSubtleDark,
    error = CoralErrorDark,
    onError = Color.White,
    errorContainer = CoralContainerDark,
    onErrorContainer = CoralErrorDark
)

private val NordicGlacierDarkColorScheme = darkColorScheme(
    primary = NordicPrimaryDark,
    onPrimary = NordicOnPrimaryDark,
    primaryContainer = NordicPrimaryContainerDark,
    onPrimaryContainer = NordicOnPrimaryContainerDark,
    secondary = NordicSecondaryDark,
    onSecondary = NordicOnSecondaryDark,
    secondaryContainer = NordicSecondaryContainerDark,
    onSecondaryContainer = NordicOnSecondaryContainerDark,
    tertiary = NordicWarningDark,
    onTertiary = NordicOnPrimaryDark,
    tertiaryContainer = NordicWarningContainerDark,
    onTertiaryContainer = NordicWarningDark,
    background = NordicCanvasDark,
    onBackground = NordicTextPrimaryDark,
    surface = NordicCardDark,
    onSurface = NordicTextPrimaryDark,
    surfaceVariant = NordicSurfaceVariantDark,
    onSurfaceVariant = NordicTextMutedDark,
    outline = NordicBorderDark,
    outlineVariant = NordicBorderSubtleDark,
    error = CoralErrorDark,
    onError = Color.White,
    errorContainer = CoralContainerDark,
    onErrorContainer = CoralErrorDark
)

private val CarbonCopperDarkColorScheme = darkColorScheme(
    primary = CarbonPrimaryDark,
    onPrimary = CarbonOnPrimaryDark,
    primaryContainer = CarbonPrimaryContainerDark,
    onPrimaryContainer = CarbonOnPrimaryContainerDark,
    secondary = CarbonSecondaryDark,
    onSecondary = CarbonOnSecondaryDark,
    secondaryContainer = CarbonSecondaryContainerDark,
    onSecondaryContainer = CarbonOnSecondaryContainerDark,
    tertiary = CarbonSecondaryDark,
    onTertiary = CarbonOnSecondaryDark,
    tertiaryContainer = CarbonSecondaryContainerDark,
    onTertiaryContainer = CarbonOnSecondaryContainerDark,
    background = CarbonCanvasDark,
    onBackground = CarbonTextPrimaryDark,
    surface = CarbonCardDark,
    onSurface = CarbonTextPrimaryDark,
    surfaceVariant = CarbonSurfaceVariantDark,
    onSurfaceVariant = CarbonTextMutedDark,
    outline = CarbonBorderDark,
    outlineVariant = CarbonBorderSubtleDark,
    error = CoralErrorDark,
    onError = Color.White,
    errorContainer = CoralContainerDark,
    onErrorContainer = CoralErrorDark
)

private val CrispLightColorScheme = lightColorScheme(
    primary = CrispPrimaryLight,
    onPrimary = CrispOnPrimaryLight,
    primaryContainer = CrispPrimaryContainerLight,
    onPrimaryContainer = CrispOnPrimaryContainerLight,
    secondary = CrispSecondaryLight,
    onSecondary = CrispOnSecondaryLight,
    secondaryContainer = CrispSecondaryContainerLight,
    onSecondaryContainer = CrispOnSecondaryContainerLight,
    tertiary = AmberCheckpointLight,
    onTertiary = Color.White,
    tertiaryContainer = AmberContainerLight,
    onTertiaryContainer = CrispTextPrimaryLight,
    background = CrispCanvasLight,
    onBackground = CrispTextPrimaryLight,
    surface = CrispCardLight,
    onSurface = CrispTextPrimaryLight,
    surfaceVariant = CrispSurfaceVariantLight,
    onSurfaceVariant = CrispTextMutedLight,
    outline = CrispBorderLight,
    outlineVariant = CrispBorderSubtleLight,
    error = CoralErrorLight,
    onError = Color.White,
    errorContainer = CoralContainerLight,
    onErrorContainer = CoralErrorLight
)

private val WarmPaperLightColorScheme = lightColorScheme(
    primary = WarmPaperPrimaryLight,
    onPrimary = WarmPaperOnPrimaryLight,
    primaryContainer = WarmPaperPrimaryContainerLight,
    onPrimaryContainer = WarmPaperOnPrimaryContainerLight,
    secondary = WarmPaperSecondaryLight,
    onSecondary = WarmPaperOnSecondaryLight,
    secondaryContainer = WarmPaperSecondaryContainerLight,
    onSecondaryContainer = WarmPaperOnSecondaryContainerLight,
    tertiary = AmberCheckpointLight,
    onTertiary = Color.White,
    tertiaryContainer = AmberContainerLight,
    onTertiaryContainer = WarmPaperTextPrimaryLight,
    background = WarmPaperCanvasLight,
    onBackground = WarmPaperTextPrimaryLight,
    surface = WarmPaperCardLight,
    onSurface = WarmPaperTextPrimaryLight,
    surfaceVariant = WarmPaperSurfaceVariantLight,
    onSurfaceVariant = WarmPaperTextMutedLight,
    outline = WarmPaperBorderLight,
    outlineVariant = WarmPaperBorderSubtleLight,
    error = CoralErrorLight,
    onError = Color.White,
    errorContainer = CoralContainerLight,
    onErrorContainer = CoralErrorLight
)

private val CobaltLightColorScheme = lightColorScheme(
    primary = CobaltPrimaryLight,
    onPrimary = Color.White,
    primaryContainer = CobaltPrimaryContainerLight,
    onPrimaryContainer = CobaltOnPrimaryContainerLight,
    secondary = CobaltSecondaryLight,
    onSecondary = Color.White,
    secondaryContainer = CobaltSecondaryContainerLight,
    onSecondaryContainer = CobaltOnSecondaryContainerLight,
    tertiary = AmberCheckpointLight,
    onTertiary = Color.White,
    tertiaryContainer = AmberContainerLight,
    onTertiaryContainer = CrispTextPrimaryLight,
    background = CobaltCanvasLight,
    onBackground = CrispTextPrimaryLight,
    surface = CrispCardLight,
    onSurface = CrispTextPrimaryLight,
    surfaceVariant = Color(0xFFE7ECF5),
    onSurfaceVariant = CrispTextMutedLight,
    outline = Color(0xFFCBD5E1),
    outlineVariant = Color(0xFFDCE3EE),
    error = CoralErrorLight,
    onError = Color.White,
    errorContainer = CoralContainerLight,
    onErrorContainer = CoralErrorLight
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
    colorPalette: ColorPalettePreset = ColorPalettePreset.CYBER_MINT,
    content: @Composable () -> Unit
) {
    val darkTheme = when {
        colorPalette.isLightOnly -> false
        themeMode == ThemeMode.DARK -> true
        themeMode == ThemeMode.LIGHT -> false
        else -> isSystemInDarkTheme()
    }

    val colorScheme = when (colorPalette) {
        ColorPalettePreset.CYBER_MINT -> {
            if (darkTheme) CyberMintDarkColorScheme else CrispLightColorScheme
        }
        ColorPalettePreset.OBSIDIAN_COBALT -> {
            if (darkTheme) ObsidianCobaltDarkColorScheme else CobaltLightColorScheme
        }
        ColorPalettePreset.CRISP_LIGHT -> CrispLightColorScheme
        ColorPalettePreset.NORDIC_GLACIER -> {
            if (darkTheme) NordicGlacierDarkColorScheme else WarmPaperLightColorScheme
        }
        ColorPalettePreset.CARBON_COPPER -> {
            if (darkTheme) CarbonCopperDarkColorScheme else WarmPaperLightColorScheme
        }
        ColorPalettePreset.WARM_PAPER -> WarmPaperLightColorScheme
    }

    val semanticColors = when {
        darkTheme && colorPalette == ColorPalettePreset.OBSIDIAN_COBALT -> PulseSemanticColors(
            verified = ObsidianSecondaryDark,
            verifiedContainer = ObsidianSecondaryContainerDark,
            checkpoint = ObsidianWarningDark,
            checkpointContainer = ObsidianWarningContainerDark,
            danger = CoralErrorDark,
            dangerContainer = CoralContainerDark,
            radarStroke = ObsidianPrimaryDark,
            radarGlow = ObsidianPrimaryContainerDark
        )
        darkTheme && colorPalette == ColorPalettePreset.NORDIC_GLACIER -> PulseSemanticColors(
            verified = NordicPrimaryDark,
            verifiedContainer = NordicPrimaryContainerDark,
            checkpoint = NordicWarningDark,
            checkpointContainer = NordicWarningContainerDark,
            danger = CoralErrorDark,
            dangerContainer = CoralContainerDark,
            radarStroke = NordicPrimaryDark,
            radarGlow = NordicPrimaryContainerDark
        )
        darkTheme && colorPalette == ColorPalettePreset.CARBON_COPPER -> PulseSemanticColors(
            verified = CarbonPrimaryDark,
            verifiedContainer = CarbonPrimaryContainerDark,
            checkpoint = CarbonSecondaryDark,
            checkpointContainer = CarbonSecondaryContainerDark,
            danger = CoralErrorDark,
            dangerContainer = CoralContainerDark,
            radarStroke = CarbonPrimaryDark,
            radarGlow = CarbonPrimaryContainerDark
        )
        darkTheme -> PulseSemanticColors(
            verified = EmeraldVerifiedDark,
            verifiedContainer = EmeraldContainerDark,
            checkpoint = AmberCheckpointDark,
            checkpointContainer = AmberContainerDark,
            danger = CoralErrorDark,
            dangerContainer = CoralContainerDark,
            radarStroke = CyberPrimaryDark,
            radarGlow = CyberPrimaryContainerDark
        )
        colorPalette == ColorPalettePreset.OBSIDIAN_COBALT -> PulseSemanticColors(
            verified = CobaltSecondaryLight,
            verifiedContainer = CobaltSecondaryContainerLight,
            checkpoint = AmberCheckpointLight,
            checkpointContainer = AmberContainerLight,
            danger = CoralErrorLight,
            dangerContainer = CoralContainerLight,
            radarStroke = CobaltPrimaryLight,
            radarGlow = CobaltPrimaryContainerLight
        )
        colorPalette == ColorPalettePreset.WARM_PAPER -> PulseSemanticColors(
            verified = WarmPaperPrimaryLight,
            verifiedContainer = WarmPaperPrimaryContainerLight,
            checkpoint = AmberCheckpointLight,
            checkpointContainer = AmberContainerLight,
            danger = CoralErrorLight,
            dangerContainer = CoralContainerLight,
            radarStroke = WarmPaperPrimaryLight,
            radarGlow = WarmPaperPrimaryContainerLight
        )
        else -> PulseSemanticColors(
            verified = EmeraldVerifiedLight,
            verifiedContainer = EmeraldContainerLight,
            checkpoint = AmberCheckpointLight,
            checkpointContainer = AmberContainerLight,
            danger = CoralErrorLight,
            dangerContainer = CoralContainerLight,
            radarStroke = CrispPrimaryLight,
            radarGlow = CrispPrimaryContainerLight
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
