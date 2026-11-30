package com.goshare.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// High-tech CLI Monospace Typography
val CliTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        letterSpacing = (-0.5).sp
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp
    ),
    displaySmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 18.sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 17.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 11.sp,
        lineHeight = 15.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 10.sp
    )
)

// Sharp Industrial Angles
val CliShapes = Shapes(
    extraSmall = RoundedCornerShape(2.dp),
    small = RoundedCornerShape(4.dp),
    medium = RoundedCornerShape(6.dp),
    large = RoundedCornerShape(8.dp),
    extraLarge = RoundedCornerShape(12.dp)
)

val CliColorScheme = darkColorScheme(
    primary = TerminalGreen,
    onPrimary = TerminalOnGreen,
    primaryContainer = TerminalGreenContainer,
    onPrimaryContainer = TerminalGreen,
    secondary = TerminalCyan,
    onSecondary = Color.Black,
    secondaryContainer = Color(0xFF003840),
    onSecondaryContainer = TerminalCyan,
    tertiary = TerminalBluePrompt,
    onTertiary = Color.Black,
    background = TerminalBackground,
    onBackground = TerminalText,
    surface = TerminalSurface,
    onSurface = TerminalText,
    surfaceVariant = TerminalSurfaceVariant,
    onSurfaceVariant = TerminalTextDim,
    outline = TerminalBorder,
    outlineVariant = Color(0xFF21262D),
    error = TerminalRed,
    onError = Color.White,
    errorContainer = Color(0xFF3C1618),
    onErrorContainer = Color(0xFFFF7B72)
)

@Composable
fun terminalSwitchColors(): SwitchColors = SwitchDefaults.colors(
    checkedThumbColor = TerminalGreen,
    checkedTrackColor = TerminalGreen.copy(alpha = 0.35f),
    checkedBorderColor = TerminalGreen,
    uncheckedThumbColor = TerminalCyan,
    uncheckedTrackColor = TerminalSurfaceVariant,
    uncheckedBorderColor = TerminalCyan.copy(alpha = 0.7f),
    disabledUncheckedThumbColor = TerminalTextDim.copy(alpha = 0.38f),
    disabledUncheckedTrackColor = Color.Transparent,
    disabledUncheckedBorderColor = TerminalBorder.copy(alpha = 0.38f),
    disabledCheckedThumbColor = TerminalGreen.copy(alpha = 0.5f),
    disabledCheckedTrackColor = TerminalGreen.copy(alpha = 0.2f)
)

@Composable
fun GoShareTheme(
    darkTheme: Boolean = true, // Force CLI terminal aesthetic
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = CliColorScheme,
        typography = CliTypography,
        shapes = CliShapes,
        content = content
    )
}
