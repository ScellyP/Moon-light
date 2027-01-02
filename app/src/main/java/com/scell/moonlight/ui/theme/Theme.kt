package com.scell.moonlight.ui.theme

import android.app.Activity
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/** Shared outer horizontal screen margin for top-level screens (Home, Search, Download). */
val ScreenHorizontalPadding = 20.dp

/** Colours follow the playing song's cover ([Tint]); dark scheme only until the light theme returns in Stage 6. */
@Composable
fun MoonlightTheme(tint: Tint = DefaultTint, content: @Composable () -> Unit) {
    val light = com.scell.moonlight.player.AppSettings.lightMode
    val scheme = if (light) lightColorScheme(
        primary = tint.accent, onPrimary = tint.accentInk, background = tint.bg, onBackground = tint.text,
        surface = tint.bg, onSurface = tint.text, surfaceVariant = tint.bg, onSurfaceVariant = tint.muted,
    ) else darkColorScheme(
        primary = tint.accent, onPrimary = tint.accentInk, background = tint.bg, onBackground = tint.text,
        surface = tint.bg, onSurface = tint.text, surfaceVariant = tint.bg, onSurfaceVariant = tint.muted,
    )
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = light
                isAppearanceLightNavigationBars = light
            }
        }
    }
    MaterialTheme(colorScheme = scheme, typography = Typography) {
        // Bare Text() reads LocalTextStyle, which MaterialTheme does not
        // derive from the typography, so set the tight display tracking once here for every screen.
        CompositionLocalProvider(LocalTint provides tint) {
        ProvideTextStyle(
            value = LocalTextStyle.current.copy(fontFamily = MoonBody, letterSpacing = (-0.2).sp),
            content = content,
        )
        }
    }
}
