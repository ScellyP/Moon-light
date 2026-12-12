package com.scell.moonlight.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.scell.moonlight.PlaylistCovers
import java.io.File

/**
 * The cover pictures chosen for playlists (small JPEGs in Moonlight/playlist-covers, the same folder the classic app
 * uses, so they are backed up with the rest). A chosen cover always wins over the first song's cover.
 */
object PlaylistCoverStore {
    private val covers = PlaylistCovers(File("/storage/emulated/0/Moonlight/playlist-covers"))
    const val PREFIX = "plcover:"

    /** Bumped on every change, so tiles showing a cover reload it. */
    var version by mutableIntStateOf(0)
        private set

    fun has(name: String): Boolean = try { covers.fileFor(name).let { it.isFile && it.length() > 0 } } catch (e: Exception) { false }

    /** The id a cover composable loads: "plcover:<version>:<name>". */
    fun coverId(name: String): String = "$PREFIX$version:$name"

    fun bytesFor(coverId: String): ByteArray? =
        covers.get(coverId.removePrefix(PREFIX).substringAfter(':'))?.let { ThumbnailFit.fitBytes(it) }

    /** The chosen cover of the playlist [name] as it is shown (made to fit its square), or null when it has none. */
    fun bytesOf(name: String): ByteArray? = covers.get(name)?.let { ThumbnailFit.fitBytes(it) }

    fun save(name: String, jpeg: ByteArray): Boolean = covers.save(name, jpeg).also { if (it) { version++; SharedCovers.changed() } }
    /** A renamed playlist keeps its chosen cover. */
    fun rename(old: String, new: String) {
        val bytes = try { covers.get(old) } catch (e: Exception) { null } ?: return
        if (covers.save(new, bytes)) { covers.clear(old); version++; SharedCovers.changed() }
    }
    fun clear(name: String): Boolean = covers.clear(name).also { if (it) { version++; SharedCovers.changed() } }
}
