package com.shiro.reband.ui.theme

import androidx.compose.material3.Shapes
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val EnvoyDarkColorScheme = darkColorScheme(
    primary = EnvoyPrimary,
    onPrimary = Color.White,
    primaryContainer = EnvoySurfaceVariant,
    onPrimaryContainer = EnvoySecondary,
    secondary = EnvoySecondary,
    onSecondary = Color.Black,
    secondaryContainer = EnvoySurfaceElevated,
    onSecondaryContainer = Color.White,
    tertiary = EnvoyTertiary,
    onTertiary = Color.White,
    background = EnvoyBackground,
    onBackground = EnvoyTextPrimary,
    surface = EnvoySurface,
    onSurface = EnvoyTextPrimary,
    surfaceVariant = EnvoySurfaceVariant,
    onSurfaceVariant = EnvoyTextSecondary,
    surfaceTint = Color.Transparent,
    outline = EnvoyBorder,
    outlineVariant = EnvoyBorderSubtle,
)

private fun android.content.Context.findActivity(): Activity? {
    var ctx = this
    while (ctx is android.content.ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

@Composable
fun ReBandTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = EnvoyDarkColorScheme
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            @Suppress("DEPRECATION")
            window.statusBarColor = colorScheme.background.toArgb()
            @Suppress("DEPRECATION")
            window.navigationBarColor = colorScheme.background.toArgb()
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = false
            WindowCompat.getInsetsController(window, view).isAppearanceLightNavigationBars = false
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = Shapes(extraSmall = RoundedCornerShape(4.dp), small = RoundedCornerShape(6.dp),
            medium = RoundedCornerShape(8.dp), large = RoundedCornerShape(12.dp), extraLarge = RoundedCornerShape(16.dp)),
        content = content
    )
}

