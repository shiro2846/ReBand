package com.shiro.reband.ui.theme

import androidx.compose.ui.graphics.Color

// ─── GRAPHITE INSTRUMENT DESIGN TOKENS (UNSLOP) ──────────────────────────────

val EnvoyBackground = Color(0xFF141415)         // Page background
val EnvoySurface = Color(0xFF19191B)            // Card surface
val EnvoySurfaceVariant = Color(0xFF232325)     // Raised surface / input / active row
val EnvoySurfaceElevated = Color(0xFF2B2B2E)    // Elevated flyout / pressed state
val EnvoyBorder = Color(0x14EDEDED)             // 8% primary hairline
val EnvoyBorderSubtle = Color(0x0FEDEDED)       // 6% subtle hairline

// ─── QUIET SURFACE TOKENS (SOLID GRAPHITE, NO TRANSLUCENT GLASS) ─────────────
val FluentMicaBackground = Color(0xFF0F0F10)    // Deepest surface (nav bar / chrome)
val FluentMicaCanvas = Color(0xFF141415)

// Solid graphite surfaces (replaces translucent smoked glass)
val FluentAcrylicCard = Color(0xFF19191B)
val FluentAcrylicCardElevated = Color(0xFF232325)
val FluentAcrylicSurface = Color(0xFF0F0F10)
val FluentAcrylicFlyout = Color(0xFF232325)

// Quiet Hairline Strokes (8% / 6% primary text)
val FluentStrokeCard = Color(0x14EDEDED)        // 8% hairline
val FluentStrokeSubtle = Color(0x0FEDEDED)      // 6% subtle hairline
val FluentStrokeAccent = Color(0x4D4CA6FF)      // 30% restrained accent hairline

// Brand & Accent Colors (Restrained Microsoft Band Blue)
val EnvoyPrimary = Color(0xFF0078D7)            // Band Blue (4.6:1 with white text)
val EnvoyPrimaryDark = Color(0xFF005A9E)        // Deep Band Blue
val EnvoyPrimaryLight = Color(0xFF58A6FF)       // Accessible accent ink on dark (7.8:1)
val EnvoySecondary = Color(0xFFA1A1A6)
val EnvoyTertiary = Color(0xFFE5484D)           // Semantic negative / alert

// Metric & Vitals Accents (Muted for chrome; semantic only where meaningful)
val EnvoyCalories = Color(0xFFA1A1A6)
val EnvoyHeartRate = Color(0xFFE5484D)
val EnvoyDistance = Color(0xFFA1A1A6)
val EnvoySteps = Color(0xFF58A6FF)
val EnvoyConnected = Color(0xFF4CC38A)          // Semantic positive (toned emerald)
val EnvoyWarning = Color(0xFFE5A93C)            // Semantic warning (toned amber)

// Sleep Hypnogram Stages (Physiological Moment — toned for graphite)
val EnvoySleepAwake = Color(0xFFE56B6F)         // Awake (muted coral)
val EnvoySleepRem = Color(0xFF7B93DB)           // REM (slate blue)
val EnvoySleepLight = Color(0xFF58A6FF)         // Light Sleep (sky)
val EnvoySleepDeep = Color(0xFF2B5B9E)          // Deep Sleep (deep cobalt)

// Typography & Content (Three Roles from Graphite Ramp)
val EnvoyTextPrimary = Color(0xFFEDEDED)
val EnvoyTextSecondary = Color(0xFFA1A1A6)
val EnvoyTextMuted = Color(0xFF85858B)

// Backward Compatibility Aliases
val Primary80 = EnvoyPrimaryLight
val Primary40 = EnvoyPrimary
val Secondary80 = EnvoySecondary
val Secondary40 = EnvoyPrimaryDark
val Tertiary80 = EnvoyTertiary
val Tertiary40 = Color(0xFF9D174D)
val BackgroundDark = EnvoyBackground
val SurfaceDark = EnvoySurface
val BackgroundLight = EnvoyBackground
val SurfaceLight = EnvoySurface
val MicrosoftBlue = Color(0xFF0078D7)
val MicrosoftBlueDark = Color(0xFF005A9E)

