package com.scell.moonlight.player

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.scell.moonlight.SongEdits
import com.scell.moonlight.SongLibrary
import java.io.File

/**
 * What the song menu does to a song or its playlists. Same rules as the WebView page's bridge (MainActivity):
 * only files inside Moonlight/Songs or Novel/Audio can be touched; playlists are playlist files (an old folder
 * playlist is turned into one first); edits are an overlay and never rewrite the music file. Call off the main thread
 * (except [share]).
 */
object SongOps {
    private val root = File("/storage/emulated/0/Moonlight")
    private val songsRoot = File(root, "Songs")
    private val audioRoot = File("/storage/emulated/0/Novel/Audio")
    private fun library() = SongLibrary(audioRoot, songsRoot, File(root, "playlists"))
    private fun edits() = SongEdits(File(root, "song-edits.json"))

    private fun fileOf(track: Track): File? = try {
        val f = File(track.id).canonicalFile
        val ok = f.path.startsWith(audioRoot.canonicalFile.path + File.separator) ||
            f.path.startsWith(songsRoot.canonicalFile.path + File.separator)
        if (ok && f.isFile) f else null
    } catch (e: Exception) { null }

    fun addToPlaylist(track: Track, name: String): Boolean {
        val f = fileOf(track) ?: return false
        val lib = library()
        val ref = lib.refFor(f) ?: return false
        return try {
            lib.migrateFolder(name.trim())
            lib.addSong(name.trim(), ref, f.nameWithoutExtension, f.length())
        } catch (e: Exception) { false }
    }

    fun removeFromPlaylist(track: Track, name: String): Boolean {
        val f = fileOf(track) ?: return false
        val lib = library()
        val ref = lib.refFor(f) ?: return false
        return try {
            lib.migrateFolder(name.trim())
            lib.removeSong(name.trim(), ref)
        } catch (e: Exception) { false }
    }

    /** Makes the playlist (if new) and puts the song in it. */
    fun addToNewPlaylist(track: Track, name: String): Boolean {
        val clean = name.trim()
        if (clean.isEmpty()) return false
        return try {
            library().create(clean, "")
            addToPlaylist(track, clean)
        } catch (e: Exception) { false }
    }

    fun saveEdit(track: Track, title: String, artist: String, album: String): Boolean {
        val f = fileOf(track) ?: return false
        return edits().set(f, title, artist, album)
    }

    fun resetEdit(track: Track): Boolean {
        val f = fileOf(track) ?: return false
        return edits().clear(f)
    }

    /**
     * Cuts the song to [startMs]..[endMs] (the part kept), for good, in the same file: no re-encoding, tags and cover stay.
     * Null when it worked, else the message to show. A chapter song keeps its place in the video: the range it covers there is
     * moved with the cut.
     */
    fun trim(track: Track, startMs: Long, endMs: Long): String? {
        val f = fileOf(track) ?: return "The song file could not be found."
        if (!f.name.endsWith(".mp3", ignoreCase = true)) return "Only MP3 songs can be cut."
        return try {
            val total = com.scell.moonlight.Mp3Trim.durationMs(f)
            if (total <= 0) return "The song could not be read."
            com.scell.moonlight.Mp3Trim.validate(startMs, endMs, total)?.let { return it }
            val kept = com.scell.moonlight.Mp3Trim.trimInPlace(f, startMs, Math.min(endMs, total))
            try {
                val lib = library()
                val ref = lib.refFor(f)
                val range = if (ref != null) lib.chapterRangeOf(ref) else null
                if (ref != null && range != null) lib.setChapterRange(ref, range.second + startMs, range.second + startMs + kept)
            } catch (e: Exception) { /* the cut itself is done; only the chapter note is missing */ }
            null
        } catch (e: Exception) {
            e.message ?: "The song could not be cut."
        }
    }

    /** The length of the song file in ms (an MP3 is read frame by frame), or -1. Off the main thread. */
    fun lengthMs(track: Track): Long {
        val f = fileOf(track) ?: return -1L
        if (!f.name.endsWith(".mp3", ignoreCase = true)) return -1L
        return com.scell.moonlight.Mp3Trim.durationMs(f)
    }

    /** Deletes the song FILE for good and forgets it in the playlist files and edits. True when the file is gone. */
    fun delete(track: Track): Boolean {
        val f = fileOf(track) ?: return false
        val lib = library()
        val ref = lib.refFor(f)
        val key = SongEdits.keyFor(f)
        if (!f.delete() && f.exists()) return false
        try { edits().removeKey(key) } catch (e: Exception) { /* a stale edit does no harm */ }
        try { if (ref != null) lib.removeSongEverywhere(ref) } catch (e: Exception) { /* shown as unavailable until the next scan */ }
        return true
    }

    private val duplicatesRoot = File(root, "Duplicates")

    /**
     * [drop] is a copy of [keep]: its file is MOVED to Moonlight/Duplicates (nothing is deleted) and every playlist that
     * listed it lists [keep] instead. True when it was moved.
     */
    fun mergeDuplicate(keep: Track, drop: Track): Boolean {
        val keepFile = fileOf(keep) ?: return false
        val dropFile = fileOf(drop) ?: return false
        if (keepFile.canonicalPath == dropFile.canonicalPath) return false
        val lib = library()
        val keepRef = lib.refFor(keepFile) ?: return false
        val dropRef = lib.refFor(dropFile) ?: return false
        val editKey = SongEdits.keyFor(dropFile)
        var dest = File(duplicatesRoot, dropRef)
        var n = 2
        while (dest.exists()) dest = File(duplicatesRoot, dropRef.substringBeforeLast('.') + " (" + (n++) + ")." + dropFile.extension)
        dest.parentFile?.mkdirs()
        if (!dropFile.renameTo(dest)) {
            dropFile.copyTo(dest, overwrite = false)
            if (!dropFile.delete()) { dest.delete(); return false }
        }
        try { lib.replaceRef(dropRef, keepRef) } catch (e: Exception) { /* shown as unavailable until the next scan */ }
        try { edits().removeKey(editKey) } catch (e: Exception) { /* a stale edit does no harm */ }
        return true
    }

    /** Opens Android's share sheet with the song file (read-only content link through FileProvider). */
    fun share(context: Context, track: Track): Boolean {
        val f = fileOf(track) ?: return false
        return try {
            val uri = FileProvider.getUriForFile(context, context.packageName + ".songshare", f)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = when (f.extension.lowercase()) {
                    "mp3" -> "audio/mpeg"; "m4a" -> "audio/mp4"; "aac" -> "audio/aac"; "flac" -> "audio/flac"
                    "ogg", "opus" -> "audio/ogg"; "wav" -> "audio/wav"; else -> "application/octet-stream"
                }
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TITLE, f.nameWithoutExtension)
                clipData = ClipData.newRawUri(f.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(send, "Share song").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (e: Exception) { false }
    }

}
