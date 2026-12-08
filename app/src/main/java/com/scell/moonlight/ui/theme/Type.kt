package com.scell.moonlight.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

// One body family, one heavier title family.
// Moonlight's Manrope is shipped as .woff2 for the WebView, which Compose cannot load; when the .ttf
// files are added to res/font/ (Stage 6), swap these two values and nothing else needs to change.
val MoonBody = FontFamily.Default
val MoonTitle = FontFamily.Default

private val base = TextStyle(fontFamily = MoonBody)
private val title = TextStyle(fontFamily = MoonTitle, fontWeight = FontWeight.Bold)

val Typography = Typography(
    displayLarge = title, displayMedium = title, displaySmall = title,
    headlineLarge = title, headlineMedium = title, headlineSmall = title,
    titleLarge = base.copy(fontWeight = FontWeight.Bold),
    titleMedium = base.copy(fontWeight = FontWeight.Bold),
    titleSmall = base.copy(fontWeight = FontWeight.Bold),
    bodyLarge = base, bodyMedium = base, bodySmall = base,
    labelLarge = base, labelMedium = base, labelSmall = base,
)
