package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val RiffDarkColorScheme = darkColorScheme(
    primary = StudioMint,
    onPrimary = ObsidianBackground,
    primaryContainer = StudioMintContainer,
    onPrimaryContainer = StudioMintSoft,
    secondary = StudioMintSoft,
    onSecondary = ObsidianBackground,
    secondaryContainer = StudioMintContainer,
    onSecondaryContainer = StudioMint,
    tertiary = TextSecondary,
    onTertiary = ObsidianBackground,
    background = ObsidianBackground,
    onBackground = TextPrimary,
    surface = CharcoalSurface,
    onSurface = TextPrimary,
    surfaceVariant = CardSurface,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = ObsidianBackground,
    surfaceContainerLow = CharcoalSurface,
    surfaceContainer = CardSurface,
    surfaceContainerHigh = CardSurfaceElevated,
    surfaceContainerHighest = CardSurfaceActive,
    outline = HairlineBorder,
    outlineVariant = HairlineSubtle,
    error = ErrorRed,
    onError = ObsidianBackground,
    errorContainer = ErrorContainer,
    onErrorContainer = ErrorRed
)

val RiffShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun KlipTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = RiffDarkColorScheme,
        typography = KlipTypography,
        shapes = RiffShapes,
        content = content
    )
}
