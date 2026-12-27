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

private val RelayDarkColorScheme = darkColorScheme(
    primary = DarkPrimary,
    onPrimary = DarkOnPrimary,
    primaryContainer = DarkPrimaryContainer,
    onPrimaryContainer = DarkOnPrimaryContainer,
    secondary = DarkSecondary,
    onSecondary = DarkOnSecondary,
    secondaryContainer = DarkSecondaryContainer,
    onSecondaryContainer = DarkOnSecondaryContainer,
    tertiary = DarkTertiary,
    onTertiary = DarkOnTertiary,
    tertiaryContainer = DarkTertiaryContainer,
    onTertiaryContainer = DarkOnTertiaryContainer,
    error = DarkError,
    onError = DarkOnError,
    errorContainer = DarkErrorContainer,
    onErrorContainer = DarkOnErrorContainer,
    background = DarkBackground,
    onBackground = DarkOnBackground,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceHigh,
    onSurfaceVariant = DarkOnSurfaceVariant,
    surfaceContainerLowest = DarkBackground,
    surfaceContainerLow = DarkSurface,
    surfaceContainer = DarkSurfaceHigh,
    surfaceContainerHigh = DarkSurfaceHighest,
    surfaceContainerHighest = Color(0xFF253247),
    outline = DarkOutline,
    outlineVariant = DarkOutlineSoft,
)

private val RelayLightColorScheme = lightColorScheme(
    primary = LightPrimary,
    onPrimary = LightOnPrimary,
    primaryContainer = LightPrimaryContainer,
    onPrimaryContainer = LightOnPrimaryContainer,
    secondary = LightSecondary,
    onSecondary = LightOnSecondary,
    secondaryContainer = LightSecondaryContainer,
    onSecondaryContainer = LightOnSecondaryContainer,
    tertiary = LightTertiary,
    onTertiary = LightOnTertiary,
    tertiaryContainer = LightTertiaryContainer,
    onTertiaryContainer = LightOnTertiaryContainer,
    error = LightError,
    onError = LightOnError,
    errorContainer = LightErrorContainer,
    onErrorContainer = LightOnErrorContainer,
    background = LightBackground,
    onBackground = LightOnBackground,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceHigh,
    onSurfaceVariant = LightOnSurfaceVariant,
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = LightSurface,
    surfaceContainer = LightSurfaceHigh,
    surfaceContainerHigh = LightSurfaceHighest,
    surfaceContainerHighest = Color(0xFFD5DDE8),
    outline = LightOutline,
    outlineVariant = LightOutlineSoft,
)

val RelayShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Immutable
data class RelayExtendedColors(
    val running: Color,
    val runningBg: Color,
    val softOff: Color,
    val softOffBg: Color,
    val hardOff: Color,
    val hardOffBg: Color,
    val heroGlowStart: Color,
    val heroGlowEnd: Color,
    val isDark: Boolean,
)

val LocalRelayColors = staticCompositionLocalOf {
    RelayExtendedColors(
        running = DarkSecondary,
        runningBg = DarkSecondaryContainer,
        softOff = DarkTertiary,
        softOffBg = DarkTertiaryContainer,
        hardOff = DarkError,
        hardOffBg = DarkErrorContainer,
        heroGlowStart = Color(0xFF0C2A3B),
        heroGlowEnd = Color(0xFF0C1D2E),
        isDark = true,
    )
}

@Composable
fun RelayTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) RelayDarkColorScheme else RelayLightColorScheme
    val extendedColors = if (darkTheme) {
        RelayExtendedColors(
            running = DarkSecondary,
            runningBg = Color(0xFF063B2D),
            softOff = DarkTertiary,
            softOffBg = Color(0xFF3A2504),
            hardOff = DarkError,
            hardOffBg = Color(0xFF420D1B),
            heroGlowStart = Color(0xFF0E293A),
            heroGlowEnd = Color(0xFF101725),
            isDark = true,
        )
    } else {
        RelayExtendedColors(
            running = LightSecondary,
            runningBg = LightSecondaryContainer,
            softOff = LightTertiary,
            softOffBg = LightTertiaryContainer,
            hardOff = LightError,
            hardOffBg = LightErrorContainer,
            heroGlowStart = Color(0xFFE0F7FA),
            heroGlowEnd = Color(0xFFFFFFFF),
            isDark = false,
        )
    }

    CompositionLocalProvider(LocalRelayColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = RelayTypography,
            shapes = RelayShapes,
            content = content,
        )
    }
}
