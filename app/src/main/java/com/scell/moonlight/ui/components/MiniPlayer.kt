package com.scell.moonlight.ui.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.ArtworkLoader
import com.scell.moonlight.player.PlayerController
import com.scell.moonlight.player.PlayerState
import com.scell.moonlight.ui.icons.MoonIcons
import com.scell.moonlight.ui.theme.LocalTint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The bar above the dock (#sp-mini): 56 dp tall, 8 dp side margins, cover, "title • artist" on one line,
 * play/pause and a 2 dp progress line along the bottom. Tapping it opens Now playing.
 * Colour is the accent mixed 24% into the background; cover-art tinting arrives with Now playing (Stage 3).
 */
@Composable
fun MiniPlayer(state: PlayerState, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val track = state.currentTrack ?: return
    val shape = RoundedCornerShape(8.dp)
    val tint = LocalTint.current
    val bg = lerp(tint.bg, tint.accent, 0.24f)
    val textColor = tint.text

    Box(
        modifier = modifier
            .padding(start = 8.dp, end = 8.dp, bottom = 6.dp)
            .shadow(6.dp, shape)
            .clip(shape)
            .background(bg)
            .height(56.dp)
            .fillMaxWidth()
            .clickable(onClick = onOpen),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().height(54.dp).padding(start = 8.dp, end = 6.dp),
        ) {
            Cover(track.id, textColor)
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(
                    text = buildAnnotatedString {
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(track.title) }
                        if (track.artist.isNotEmpty()) {
                            withStyle(SpanStyle(color = textColor.copy(alpha = 0.7f))) { append(" • " + track.artist) }
                        }
                    },
                    color = textColor,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // 44 dp touch target, 26 dp icon, no ripple (same as the page's button).
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(44.dp).bounceClick(scaleTo = 0.82f) { PlayerController.togglePlay() },
            ) {
                if (state.loading) androidx.compose.material3.CircularProgressIndicator(
                    modifier = Modifier.size(22.dp), strokeWidth = 2.dp, color = textColor,
                ) else androidx.compose.animation.Crossfade(state.isPlaying, animationSpec = androidx.compose.animation.core.tween(140), label = "mini-play") { playing ->
                    Icon(
                        imageVector = if (playing) MoonIcons.PauseSolid else MoonIcons.PlaySolid,
                        contentDescription = if (playing) "Pause" else "Play",
                        tint = textColor,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
        }

        // Progress line. Position is read inside drawBehind, so a tick redraws this line only.
        Box(
            Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 8.dp)
                .fillMaxWidth()
                .height(2.dp)
                .drawBehind {
                    drawRect(textColor.copy(alpha = 0.28f))
                    val duration = state.durationMs
                    val fraction = if (duration > 0) (state.positionMs.toFloat() / duration).coerceIn(0f, 1f) else 0f
                    drawRect(textColor, topLeft = Offset.Zero, size = Size(size.width * fraction, size.height))
                },
        )
    }
}

@Composable
private fun Cover(trackId: String, textColor: Color) {
    val art by produceState<ImageBitmap?>(null, trackId) {
        value = withContext(Dispatchers.IO) {
            ArtworkLoader.load(trackId)?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
        }
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(40.dp).clip(RoundedCornerShape(4.dp)).background(textColor.copy(alpha = 0.15f)),
    ) {
        val bitmap = art
        if (bitmap != null) {
            Image(bitmap, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(40.dp))
        } else {
            Icon(MoonIcons.MoonMusic, contentDescription = null, tint = textColor, modifier = Modifier.size(20.dp))
        }
    }
}
