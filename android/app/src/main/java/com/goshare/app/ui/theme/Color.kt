package com.goshare.app.ui.theme

import androidx.compose.ui.graphics.Color

// Terminal / Command Line Core Colors
val TerminalBlack = Color(0xFF090D12)          // Deepest terminal backdrop
val TerminalBackground = Color(0xFF0D1117)     // Main console background (GitHub dark / terminal)
val TerminalSurface = Color(0xFF161B22)        // Card and window surface
val TerminalSurfaceVariant = Color(0xFF21262D) // Interactive element container / chip background
val TerminalBorder = Color(0xFF30363D)         // Terminal pane border

// Phosphor Accents & Status
val TerminalGreen = Color(0xFF00FF66)          // Bright phosphor matrix green
val TerminalGreenDim = Color(0xFF238636)       // Solid console green
val TerminalGreenContainer = Color(0xFF0E4429) // Translucent green highlight
val TerminalOnGreen = Color(0xFF001A09)        // Text on bright green

val TerminalCyan = Color(0xFF00E5FF)           // Command prompt / link cyan
val TerminalBluePrompt = Color(0xFF58A6FF)     // Shell prompt blue
val TerminalAmber = Color(0xFFFFB800)          // Warning / caution amber
val TerminalRed = Color(0xFFFF5555)            // Error / abort red
val TerminalRedDim = Color(0xFFDA3633)         // Solid console red

// Console Typography Colors
val TerminalText = Color(0xFFE6EDF3)           // Pure crisp console text
val TerminalTextDim = Color(0xFF8B949E)        // Muted comments and secondary info
val TerminalTextMuted = Color(0xFF6E7681)      // De-emphasized lines / borders

// Backward compatibility aliases
val GreenPrimary = TerminalGreen
val GreenOnPrimary = TerminalOnGreen
val GreenPrimaryContainer = TerminalGreenContainer
val DarkSurface = TerminalSurface
val DarkSurfaceVariant = TerminalSurfaceVariant
val DarkBackground = TerminalBackground
val AccentCyan = TerminalCyan
val ErrorRed = TerminalRed
val WarningOrange = TerminalAmber
