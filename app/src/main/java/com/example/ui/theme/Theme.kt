package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val OpenWiiDarkColorScheme = darkColorScheme(
  primary = StadiumEmerald,
  onPrimary = EmeraldTextOn,
  primaryContainer = EmeraldDim,
  onPrimaryContainer = StadiumEmerald,
  secondary = AmberCrease,
  onSecondary = AmberTextOn,
  secondaryContainer = AmberDim,
  onSecondaryContainer = AmberCrease,
  tertiary = CrimsonAppeal,
  onTertiary = CrimsonTextOn,
  tertiaryContainer = CrimsonDim,
  onTertiaryContainer = CrimsonAppeal,
  background = AmoledBlack,
  onBackground = ChalkWhite,
  surface = PitchSurface,
  onSurface = ChalkWhite,
  surfaceVariant = PitchSurfaceElevated,
  onSurfaceVariant = SlateMuted,
  outline = TurfBorder,
  outlineVariant = TurfBorderBright,
  error = CrimsonAppeal,
  onError = CrimsonTextOn,
  errorContainer = CrimsonDim,
  onErrorContainer = CrimsonAppeal,
)

private val OpenWiiShapes = Shapes(
  small = RoundedCornerShape(10.dp),
  medium = RoundedCornerShape(16.dp),
  large = RoundedCornerShape(24.dp),
  extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun OpenWiiCricketTheme(
  content: @Composable () -> Unit,
) {
  MaterialTheme(
    colorScheme = OpenWiiDarkColorScheme,
    typography = OpenWiiTypography,
    shapes = OpenWiiShapes,
    content = content,
  )
}
