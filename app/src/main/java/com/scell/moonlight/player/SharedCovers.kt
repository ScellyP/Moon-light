package com.scell.moonlight.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.scell.moonlight.SongLibrary
import java.io.File

/**
 * The songs of a playlist made from a video's chapters share ONE cover: the playlist's. Nothing is copied into the songs:
 * a song of such a playlist simply shows the playlist's cover, so choosing a new cover for the playlist (or taking it away)
 * changes every one of its songs at once, and the song files are never rewritten.
 */
object SharedCovers {
    private val root = File("/storage/emulated/0/Moonlight")
    private fun library() = SongLibrary(File("/storage/emulated/0/Novel/Audio"), File(root, "Songs"), File(root, "playlists"))

    /** Bumped whenever the shared covers may have changed: covers on screen reload (read it inside a composable). */
    var stamp by mutableIntStateOf(0)
        private set

    @Volatile private var owner: Map<String, String>? = null       // song file path -> playlist whose cover it shows

    /** Reads the playlists again the next time a cover is asked for. */
    fun invalidate() { owner = null }

    /** A cover changed (a playlist's cover, or a chapter playlist was made or removed): everything shown reloads. */
    fun changed() {
        owner = null
        ArtworkLoader.clearCache()
        stamp++
    }

    private fun build(): Map<String, String> {
        val out = HashMap<String, String>()
        try {
            val lib = library()
            for (m in lib.readAll()) {
                if (m.optString("source") == "curated") continue
                val ch = m.optJSONObject("chapters") ?: continue
                if (!ch.optBoolean("sharedCover", true)) continue
                val name = m.optString("name")
                val refs = ch.optJSONObject("offsets")?.keys() ?: continue
                while (refs.hasNext()) {
                    val f = lib.fileFor(refs.next()) ?: continue
                    out[f.absolutePath] = name
                }
            }
        } catch (e: Exception) { /* no shared covers this time: every song shows its own */ }
        return out
    }

    /** The playlist whose chosen cover the song at [path] shows, or null. Call off the main thread. */
    fun playlistFor(path: String): String? {
        val map = owner ?: build().also { owner = it }
        return map[path]
    }

    /** The shared cover for the song at [path]: the playlist's chosen cover, or null (the song's own cover is used). */
    fun coverFor(path: String): ByteArray? {
        val name = playlistFor(path) ?: return null
        return PlaylistCoverStore.bytesOf(name)
    }
}
