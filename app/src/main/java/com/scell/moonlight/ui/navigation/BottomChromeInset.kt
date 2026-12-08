package com.scell.moonlight.ui.navigation

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Height of everything floating at the bottom (mini-player + dock + system bar). Scrolling lists add it as
 * bottom content padding so their last row can scroll clear of it.
 */
val LocalBottomChromeHeight = compositionLocalOf { 0.dp }
