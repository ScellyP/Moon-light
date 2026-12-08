package com.scell.moonlight.ui.components

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

private val cache = object : LruCache<String, ImageBitmap>(16 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
}
private val failed = HashSet<String>()

/** A picture from an https address (YouTube Music covers and artist photos). Shows nothing until it has loaded. */
@Composable
fun UrlImage(url: String?, modifier: Modifier = Modifier, fallback: @Composable () -> Unit = {}) {
    val bitmap by produceState<ImageBitmap?>(url?.let { cache.get(it) }, url) {
        if (url.isNullOrEmpty() || !url.startsWith("https://")) { value = null; return@produceState }
        cache.get(url)?.let { value = it; return@produceState }
        if (synchronized(failed) { url in failed }) return@produceState
        value = withContext(Dispatchers.IO) {
            try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 8000
                val bytes = c.inputStream.use { it.readBytes() }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()?.also { cache.put(url, it) }
                    ?: run { synchronized(failed) { failed.add(url) }; null }
            } catch (e: Exception) {
                synchronized(failed) { failed.add(url) }
                null
            }
        }
    }
    val b = bitmap
    val fade = remember(url) { androidx.compose.animation.core.Animatable(if (url != null && cache.get(url) != null) 1f else 0f) }
    LaunchedEffect(b) { if (b != null) fade.animateTo(1f, androidx.compose.animation.core.tween(220)) }
    if (b != null) Image(b, null, modifier.graphicsLayer { alpha = fade.value }, contentScale = ContentScale.Crop) else fallback()
}
