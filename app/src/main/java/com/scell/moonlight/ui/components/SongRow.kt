package com.scell.moonlight.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.lerp
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.Track
import com.scell.moonlight.ui.icons.MoonIcons
import com.scell.moonlight.ui.theme.LocalTint
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * One song in a list (#audio-queue li): title and artist, length, a "..." button.
 *
 * Swiping the row to the right slides it over an accent strip showing the queue icon; letting go past the
 * threshold adds the song to the queue ([onQueue]), and the row always springs back to rest.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun SongRow(
    track: Track,
    isCurrent: Boolean,
    onClick: () -> Unit,
    onMore: (() -> Unit)?,
    onQueue: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onRemove: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    selected: Boolean? = null,
    tokens: List<String> = emptyList(),
    showCover: Boolean = false,
    containerColor: Color = Color.Unspecified,
    trailing: (@Composable () -> Unit)? = null,
) {
    val tint = LocalTint.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val offset = remember(track.id) { Animatable(0f) }
    val threshold = with(density) { 96.dp.toPx() }
    val maxPull = with(density) { 140.dp.toPx() }
    val lowest = rememberUpdatedState(if (onRemove != null) -maxPull else 0f)
    val highest = rememberUpdatedState(if (onQueue != null) maxPull else 0f)
    val currentOnQueue = rememberUpdatedState(onQueue)
    val currentOnRemove = rememberUpdatedState(onRemove)
    // The row darkens a touch under the finger.
    val pressSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by pressSource.collectIsPressedAsState()
    val baseBg = if (containerColor != Color.Unspecified) containerColor else tint.bg
    val rowBg by animateColorAsState(
        if (pressed) lerp(baseBg, tint.text, 0.08f) else baseBg,
        androidx.compose.animation.core.tween(if (pressed) 60 else 220), label = "row-press",
    )

    Box(modifier.fillMaxWidth()) {
        // The strip that is uncovered as the row slides right.
        Box(
            Modifier
                .matchParentSize()
                .drawBehind {
                    if (offset.value > 0f) drawRect(tint.accent, size = Size(offset.value, size.height))
                    else if (offset.value < 0f) drawRect(Color(0xFFE57373), topLeft = Offset(size.width + offset.value, 0f), size = Size(-offset.value, size.height))
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            if (onRemove != null) Icon(
                MoonIcons.Trash,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 24.dp)
                    .size(24.dp)
                    .graphicsLayer { alpha = (-offset.value / threshold).coerceIn(0f, 1f) },
            )
            Icon(
                MoonIcons.QueueAdd,
                contentDescription = null,
                tint = tint.accentInk,
                modifier = Modifier
                    .padding(start = 24.dp)
                    .size(24.dp)
                    .graphicsLayer { alpha = (offset.value / threshold).coerceIn(0f, 1f) },
            )
        }

        Row(
            Modifier
                .offset { IntOffset(offset.value.roundToInt(), 0) }
                .fillMaxWidth()
                .background(rowBg)
                .pointerInput(track.id) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            scope.launch {
                                if (offset.value >= threshold) currentOnQueue.value?.invoke()
                                if (offset.value <= -threshold) currentOnRemove.value?.invoke()
                                offset.animateTo(0f, spring())
                            }
                        },
                        onDragCancel = { scope.launch { offset.animateTo(0f, spring()) } },
                        onHorizontalDrag = { change, dx ->
                            change.consume()
                            scope.launch { offset.snapTo((offset.value + dx).coerceIn(lowest.value, highest.value)) }
                        },
                    )
                }
                .combinedClickable(interactionSource = pressSource, indication = null, role = Role.Button, onClick = onClick, onLongClick = onLongClick)
                .heightIn(min = 58.dp)
                .padding(start = 20.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selected != null) {
                val checkBg by animateColorAsState(if (selected) tint.accent else tint.text.copy(alpha = 0.18f), androidx.compose.animation.core.tween(160), label = "check-bg")
                val checkScale by androidx.compose.animation.core.animateFloatAsState(
                    if (selected) 1f else 0.88f, spring(dampingRatio = 0.45f, stiffness = 500f), label = "check-scale",
                )
                Box(
                    Modifier.padding(end = 12.dp).size(22.dp).graphicsLayer { scaleX = checkScale; scaleY = checkScale }
                        .background(checkBg, androidx.compose.foundation.shape.CircleShape),
                    contentAlignment = Alignment.Center,
                ) { if (selected) Text("✓", color = tint.accentInk, fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold) }
            }
            if (showCover) {
                TrackCover(track.id, Modifier.padding(vertical = 6.dp).size(48.dp), 22.dp, RoundedCornerShape(4.dp))
                Spacer(Modifier.width(12.dp))
            }
            val titleColor by animateColorAsState(if (isCurrent) tint.accent else tint.text, androidx.compose.animation.core.tween(240), label = "title-tint")
            Column(Modifier.weight(1f).padding(vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isCurrent) {
                        PlayingBars(tint.accent)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        highlighted(track.title, tokens, tint.accent),
                        color = titleColor,
                        fontSize = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (track.artist.isNotEmpty()) {
                    Text(highlighted(track.artist, tokens, tint.accent), color = tint.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (track.durationSec > 0) {
                Text(formatDuration(track.durationSec), color = tint.muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 8.dp))
            }
            if (onMore != null) Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(44.dp).bounceClick(scaleTo = 0.8f, onClick = onMore),
            ) {
                Icon(MoonIcons.More, contentDescription = "More options", tint = tint.muted, modifier = Modifier.size(24.dp))
            } else if (trailing == null) Spacer(Modifier.width(12.dp))
            trailing?.invoke()
        }
    }
}

@Composable
private fun eqBar(t: androidx.compose.animation.core.InfiniteTransition, ms: Int, offset: Int) = t.animateFloat(
    initialValue = 0.3f, targetValue = 1f,
    animationSpec = androidx.compose.animation.core.infiniteRepeatable(
        androidx.compose.animation.core.tween(ms, easing = androidx.compose.animation.core.FastOutSlowInEasing),
        androidx.compose.animation.core.RepeatMode.Reverse,
        androidx.compose.animation.core.StartOffset(offset),
    ),
    label = "eq-bar",
)

/** The three little bars before the playing song's title. */
@Composable
private fun PlayingBars(color: androidx.compose.ui.graphics.Color) {
    // The bars dance while the music plays and hold still when it is paused.
    val playing = com.scell.moonlight.player.PlayerController.state.isPlaying
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "eq")
    val a = eqBar(t, 430, 0)
    val b = eqBar(t, 560, 140)
    val c = eqBar(t, 490, 280)
    Canvas(Modifier.size(width = 14.dp, height = 12.dp)) {
        val u = size.width / 14f
        val r = CornerRadius(u)
        val ha = if (playing) a.value else 0.58f
        val hb = if (playing) b.value else 1f
        val hc = if (playing) c.value else 0.75f
        drawRoundRect(color, Offset(0f, 12 * u * (1 - ha)), Size(3 * u, 12 * u * ha), r)
        drawRoundRect(color, Offset(5.5f * u, 12 * u * (1 - hb)), Size(3 * u, 12 * u * hb), r)
        drawRoundRect(color, Offset(11 * u, 12 * u * (1 - hc)), Size(3 * u, 12 * u * hc), r)
    }
}

/** [text] with the letters that match the typed [tokens] in bold and accent colour. */
fun highlighted(text: String, tokens: List<String>, hit: androidx.compose.ui.graphics.Color): androidx.compose.ui.text.AnnotatedString =
    androidx.compose.ui.text.buildAnnotatedString {
        if (tokens.isEmpty()) { append(text); return@buildAnnotatedString }
        for ((piece, isHit) in com.scell.moonlight.player.SongSearch.highlight(text, tokens)) {
            if (isHit) withStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = hit)) { append(piece) }
            else append(piece)
        }
    }

fun formatDuration(seconds: Double): String {
    val total = seconds.toLong().coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}

/** Wraps any list row: swiping it to the right adds the song to the queue ([onQueue]); the row springs back. */
@Composable
fun SwipeToQueue(onQueue: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val tint = LocalTint.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    val currentOnQueue = rememberUpdatedState(onQueue)
    val threshold = with(density) { 96.dp.toPx() }
    val maxPull = with(density) { 140.dp.toPx() }
    Box(modifier.fillMaxWidth()) {
        Box(
            Modifier.matchParentSize().drawBehind { drawRect(tint.accent, size = Size(offset.value, size.height)) },
            contentAlignment = Alignment.CenterStart,
        ) {
            Icon(
                MoonIcons.QueueAdd, contentDescription = null, tint = tint.accentInk,
                modifier = Modifier.padding(start = 24.dp).size(24.dp)
                    .graphicsLayer { alpha = (offset.value / threshold).coerceIn(0f, 1f) },
            )
        }
        Box(
            Modifier
                .offset { IntOffset(offset.value.roundToInt(), 0) }
                .fillMaxWidth()
                .background(if (offset.value > 0f) tint.bg else Color.Transparent)
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragEnd = { scope.launch { if (offset.value >= threshold) currentOnQueue.value(); offset.animateTo(0f, spring()) } },
                        onDragCancel = { scope.launch { offset.animateTo(0f, spring()) } },
                        onHorizontalDrag = { change, dx -> change.consume(); scope.launch { offset.snapTo((offset.value + dx).coerceIn(0f, maxPull)) } },
                    )
                },
        ) { content() }
    }
}
