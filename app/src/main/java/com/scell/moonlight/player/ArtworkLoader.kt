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

    /** Where the fitted copies are kept (the app's cache folder). Called once at start. */
    fun init(cacheRoot: java.io.File) { ThumbnailFit.init(cacheRoot) }

    /** Forgets what was read, so covers are read (and fitted) again: after a shared cover changed. */
    fun clearCache() { cache.evictAll(); withoutArt.clear() }

    fun load(path: String): ByteArray? {
        if (path.startsWith(PlaylistCoverStore.PREFIX)) return PlaylistCoverStore.bytesFor(path)
        if (path.startsWith(PodcastHub.IMAGE_PREFIX)) return PodcastHub.imageBytes(path)
        cache.get(path)?.let { return it }
        // A song of a chapter playlist shows the playlist's cover, so one change reaches every song.
        if (!YtStream.isOnline(path)) SharedCovers.coverFor(path)?.let { cache.put(path, it); return it }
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
        if (YtStream.isOnline(path)) return YtStream.loadCover(path)?.let { ThumbnailFit.fitBytes(it) }
        val file = java.io.File(path)
        ThumbnailFit.cached(file)?.let { return it }                 // a copy that was made to fit earlier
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
            // Made to fit its square box (frame bars off, the subject kept): the picture in the file stays as it is.
            val fitted = ThumbnailFit.fit(bmp)
            val out = ByteArrayOutputStream()
            (fitted ?: bmp).compress(Bitmap.CompressFormat.JPEG, if (fitted != null) 90 else 88, out)
            val jpeg = out.toByteArray()
            if (fitted != null) ThumbnailFit.remember(file, jpeg) else ThumbnailFit.rememberFits(file)
            jpeg
        } catch (e: Exception) {
            null
        } finally {
            try { r.release() } catch (e: Exception) { /* nothing to do */ }
        }
    }
}
