package com.scell.moonlight.ui.theme

import androidx.compose.ui.graphics.Color

// Surfaces. AppBackground matches res/values/colors.xml "ink" (#0b0d12) so the OS launch window and the
// first Compose frame are one continuous surface, exactly like the HTML splash used to be.
val AppBackground = Color(0xFF0B0D12)
val Surface1 = Color(0xFF14171E)
val Surface2 = Color(0xFF1C2029)

// Default accent until cover-art tinting is ported (Stage 3: Palette API).
val MoonAccent = Color(0xFF9DB7FF)
val OnMoonAccent = Color(0xFF0B0D12)
val TextPrimary = Color(0xFFF2F4F8)
val TextMuted = Color(0xFFA6ADBB)
