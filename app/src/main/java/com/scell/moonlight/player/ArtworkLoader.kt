package com.scell.moonlight.player

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import java.io.ByteArrayOutputStream

/** Pulls the cover art out of a song file, scaled to at most 512 px, as JPEG bytes. Call off the main thread. */
object ArtworkLoader {
    private const val MAX_PX = 512

    // The mini-player, the cover pager and the colour tint all want the same cover: read each file once.
    private val cache = object : android.util.LruCache<String, ByteArray>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray) = value.size
    }
    private val withoutArt = java.util.Collections.synchronizedSet(HashSet<String>())

    fun load(path: String): ByteArray? {
        if (path.startsWith(PlaylistCoverStore.PREFIX)) return PlaylistCoverStore.bytesFor(path)
        if (path.startsWith(PodcastHub.IMAGE_PREFIX)) return PodcastHub.imageBytes(path)
        cache.get(path)?.let { return it }
        if (path in withoutArt) return null
        var bytes = read(path)
        if (bytes == null && PodcastHub.isEpisode(path)) {
            // A podcast episode has no cover inside its file: its video's thumbnail is the picture (and may still be on its way).
            bytes = PodcastHub.videoIdOf(path)?.let { PodcastHub.imageBytes(PodcastHub.imageId("v:$it")) }
            if (bytes != null) cache.put(path, bytes)
            return bytes
        }
        if (bytes != null) cache.put(path, bytes) else withoutArt.add(path)
        return bytes
    }

    private fun read(path: String): ByteArray? {
        if (YtStream.isOnline(path)) return YtStream.loadCover(path)
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(path)
            val raw = r.embeddedPicture ?: return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= MAX_PX && bounds.outHeight / (sample * 2) >= MAX_PX) sample *= 2
            val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return null
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
            out.toByteArray()
        } catch (e: Exception) {
            null
        } finally {
            try { r.release() } catch (e: Exception) { /* nothing to do */ }
        }
    }
}
