package com.scell.moonlight.ui.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.scell.moonlight.player.ArtworkLoader
import com.scell.moonlight.ui.icons.MoonIcons
import com.scell.moonlight.ui.theme.LocalTint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A song's cover filling whatever size [modifier] gives it; the moon icon on a faint tile when it has none. */
@Composable
fun TrackCover(
    trackId: String?,
    modifier: Modifier = Modifier,
    iconSize: Dp = 24.dp,
    shape: Shape = RectangleShape,
) {
    val tint = LocalTint.current
    // Thumbnails (list rows) are decoded smaller than the big covers; both are kept decoded so a row that
    // scrolls back into view shows its cover on the first frame instead of flashing the placeholder.
    val maxPx = if (iconSize <= 30.dp) 256 else 512
    // The shared-cover stamp is part of the key: when a playlist's cover changes, the covers of its songs load again.
    val shared = com.scell.moonlight.player.SharedCovers.stamp
    val key = trackId?.let { "$it#$maxPx#$shared" }
    val art by produceState<ImageBitmap?>(key?.let { CoverBitmaps.get(it) }, key) {
        if (key == null || trackId == null) { value = null; return@produceState }
        val hit = CoverBitmaps.get(key)
        if (hit != null) { value = hit; return@produceState }
        value = withContext(Dispatchers.IO) {
            ArtworkLoader.load(trackId)?.let { bytes ->
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= maxPx && bounds.outHeight / (sample * 2) >= maxPx) sample *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                    ?.asImageBitmap()?.also { CoverBitmaps.put(key, it) }
            }
        }
    }
    // A cover that was already decoded shows at once; one that arrives later fades in.
    val fade = remember(key) { androidx.compose.animation.core.Animatable(if (key != null && CoverBitmaps.get(key) != null) 1f else 0f) }
    LaunchedEffect(art) { if (art != null) fade.animateTo(1f, androidx.compose.animation.core.tween(220)) }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.clip(shape).background(tint.text.copy(alpha = 0.12f)),
    ) {
        val bitmap = art
        if (bitmap != null) {
            Image(bitmap, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().graphicsLayer { alpha = fade.value })
        } else {
            Icon(MoonIcons.MoonMusic, contentDescription = null, tint = tint.muted, modifier = Modifier.size(iconSize))
        }
    }
}

/** Decoded covers shared by every list and screen, capped at about 32 MB. */
private object CoverBitmaps {
    private val cache = object : android.util.LruCache<String, ImageBitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }
    fun get(key: String): ImageBitmap? = cache.get(key)
    fun put(key: String, bitmap: ImageBitmap) { cache.put(key, bitmap) }
}
