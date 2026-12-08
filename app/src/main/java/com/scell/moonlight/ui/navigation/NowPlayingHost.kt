package com.scell.moonlight.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.scell.moonlight.ui.screens.NowPlayingScreen
import com.scell.moonlight.ui.theme.LocalTint
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Now playing is a sheet that lies over the app and follows the finger, like Spotify's: drag it down and the page
 * (with the mini player) shows underneath; drag the mini player up to pull it open. [fraction] is 0 when fully
 * open and 1 when closed.
 */
object NowPlayingSheet {
    var open by mutableStateOf(false)
        private set
    val fraction = Animatable(1f)
    var heightPx = 1f

    fun show() { open = true }
    fun hide() { open = false }

    suspend fun dragBy(dy: Float) { fraction.snapTo((fraction.value + dy / heightPx).coerceIn(0f, 1f)) }

    /** The finger let go: finish opening or closing, going by how far it moved and how fast. */
    suspend fun settle(velocity: Float) {
        val close = when {
            velocity > 1200f -> true
            velocity < -1200f -> false
            open -> fraction.value > 0.25f
            else -> fraction.value > 0.75f
        }
        open = !close
        fraction.animateTo(if (close) 1f else 0f, tween(200))
    }
}

@Composable
fun NowPlayingHost() {
    val tint = LocalTint.current
    val scope = rememberCoroutineScope()
    val f = NowPlayingSheet.fraction
    LaunchedEffect(NowPlayingSheet.open) { f.animateTo(if (NowPlayingSheet.open) 0f else 1f, tween(260)) }
    BackHandler(enabled = f.value < 1f) { NowPlayingSheet.hide() }
    Box(Modifier.fillMaxSize().onSizeChanged { NowPlayingSheet.heightPx = it.height.toFloat().coerceAtLeast(1f) }) {
        if (f.value < 1f) {
            Box(
                Modifier.fillMaxSize()
                    .offset { IntOffset(0, (f.value * NowPlayingSheet.heightPx).roundToInt()) }
                    // Grows out of the mini player: narrower and rounder while it is low, full size when open.
                    .graphicsLayer {
                        val grow = 1f - f.value
                        val sc = 0.92f + 0.08f * grow
                        scaleX = sc; scaleY = sc
                        transformOrigin = TransformOrigin(0.5f, 0f)
                    }
                    .clip(RoundedCornerShape(topStart = (18f + 10f * f.value).dp, topEnd = (18f + 10f * f.value).dp))
                    .background(tint.bg)
                    .draggable(
                        rememberDraggableState { d -> scope.launch { NowPlayingSheet.dragBy(d) } },
                        Orientation.Vertical,
                        onDragStopped = { v -> scope.launch { NowPlayingSheet.settle(v) } },
                    ),
            ) {
                // The page fades in as the sheet rises, so the first moments show just the card growing.
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = ((1f - f.value) * 2.2f - 0.2f).coerceIn(0f, 1f) }) {
                    NowPlayingScreen(onBack = { NowPlayingSheet.hide() })
                }
            }
        }
    }
}
