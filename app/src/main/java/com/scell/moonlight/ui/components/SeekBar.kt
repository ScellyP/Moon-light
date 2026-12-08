package com.scell.moonlight.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Seek bar with a 4 dp track and a 12 dp thumb, like the page's range input.
 *
 * Scrubbing never fights the player: while a finger is down the thumb follows the finger and the player's
 * position ticks are ignored; after release the thumb stays on the chosen spot until the player reports a
 * position near it (or 1.5 s pass), so it does not jump back to the old position before the seek lands.
 *
 * [onScrub] reports the time under the thumb while dragging (null when not), so the time label can follow it.
 */
@Composable
fun SeekBar(
    positionMs: Long,
    durationMs: Long,
    color: Color,
    enabled: Boolean,
    onSeek: (Long) -> Unit,
    onScrub: (Long?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    var heldFraction by remember { mutableStateOf<Float?>(null) }
    var holdToken by remember { mutableStateOf(0) }

    val playerFraction = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f

    // Release the held thumb once the player has caught up with it.
    LaunchedEffect(playerFraction, heldFraction) {
        val held = heldFraction
        if (held != null && kotlin.math.abs(playerFraction - held) < 0.01f) heldFraction = null
    }
    LaunchedEffect(holdToken) {
        if (holdToken > 0) {
            delay(1500)
            heldFraction = null
        }
    }

    val shown = dragFraction ?: heldFraction ?: playerFraction
    // The thumb and track swell while a finger is on the bar.
    val grow by androidx.compose.animation.core.animateFloatAsState(
        if (dragFraction != null) 1f else 0f,
        androidx.compose.animation.core.spring(dampingRatio = 0.6f, stiffness = 500f), label = "seek-grow",
    )

    fun commit(fraction: Float) {
        val f = fraction.coerceIn(0f, 1f)
        heldFraction = f
        holdToken += 1
        onSeek((f * durationMs).toLong())
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(28.dp)
            .pointerInput(enabled, durationMs) {
                if (!enabled || durationMs <= 0) return@pointerInput
                detectTapGestures { offset -> commit(offset.x / size.width) }
            }
            .pointerInput(enabled, durationMs) {
                if (!enabled || durationMs <= 0) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val f = (offset.x / size.width).coerceIn(0f, 1f)
                        dragFraction = f
                        onScrub((f * durationMs).toLong())
                    },
                    onDragEnd = {
                        dragFraction?.let { commit(it) }
                        dragFraction = null
                        onScrub(null)
                    },
                    onDragCancel = {
                        dragFraction = null
                        onScrub(null)
                    },
                    onHorizontalDrag = { change, _ ->
                        val f = (change.position.x / size.width).coerceIn(0f, 1f)
                        dragFraction = f
                        onScrub((f * durationMs).toLong())
                    },
                )
            },
    ) {
        val trackH = 4.dp.toPx() + 2.dp.toPx() * grow
        val thumbR = 6.dp.toPx()
        val cy = size.height / 2
        val left = thumbR
        val width = size.width - thumbR * 2
        val radius = CornerRadius(trackH / 2)
        drawRoundRect(color.copy(alpha = 0.30f), Offset(left, cy - trackH / 2), Size(width, trackH), radius)
        drawRoundRect(color, Offset(left, cy - trackH / 2), Size(width * shown, trackH), radius)
        if (enabled) drawCircle(color, thumbR + 3.dp.toPx() * grow, Offset(left + width * shown, cy))
    }
}
