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
            val ok = lib.removeSong(name.trim(), ref)
            if (ok && !SongLibrary.isUnsortedName(name)) {
                lib.ensureUnsortedStateForRef(ref, f.nameWithoutExtension, f.length())
            }
            ok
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
    fun trim(track: Track, startMs: Long, endMs: Long, onVideo: Boolean = false): String? {
        val f = fileOf(track) ?: return "The song file could not be found."
        if (!f.name.endsWith(".mp3", ignoreCase = true)) return "Only MP3 songs can be cut."
        // A copy of the song as it is now is kept for a week, so "Undo last trim" can bring it back.
        val before = try { val l = library(); l.refFor(f)?.let { l.chapterRangeOf(it) } } catch (e: Exception) { null }
        val kept = com.scell.moonlight.TrimUndo.standard.keep(f, before?.second ?: -1L, before?.third ?: -1L)
        val problem = if (onVideo) try { trimFromVideo(f, startMs, endMs) } catch (e: Exception) { e.message ?: "The song could not be cut." }
            else cutOwnRange(f, startMs, endMs)
        if (problem != null && kept) com.scell.moonlight.TrimUndo.standard.discard(f)      // nothing changed: nothing to undo
        return problem
    }

    private fun cutOwnRange(f: File, startMs: Long, endMs: Long): String? {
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

    /**
     * What the Trim dialog works on. [fullMs] is the length of the timeline shown, [startAt]..[endAt] what is kept now.
     * Normally the song itself. A chapter song whose video's whole audio was kept (Settings > Downloads) is trimmed on the
     * VIDEO's timeline instead ([onVideo]): its range can then grow back or move outside its own chapter.
     */
    class TrimPlan(val fullMs: Long, val startAt: Long, val endAt: Long, val onVideo: Boolean)

    /** Null when the song cannot be trimmed. Off the main thread. */
    fun trimPlan(track: Track): TrimPlan? {
        val f = fileOf(track) ?: return null
        if (!f.name.endsWith(".mp3", ignoreCase = true)) return null
        try {
            val lib = library()
            val ref = lib.refFor(f)
            val src = if (ref != null) lib.chapterSourceOf(ref) else null
            val range = if (ref != null) lib.chapterRangeOf(ref) else null
            val whole = src?.let { com.scell.moonlight.ChapterSources.file(it.first) }
            if (whole != null && range != null) {
                val full = com.scell.moonlight.Mp3Trim.durationMs(whole)
                if (full > 0) return TrimPlan(full, range.second.coerceIn(0, full), Math.min(range.third, full), true)
            }
        } catch (e: Exception) { /* the song itself can still be trimmed */ }
        val own = com.scell.moonlight.Mp3Trim.durationMs(f)
        return if (own > 0) TrimPlan(own, 0, own, false) else null
    }

    /**
     * Makes a chapter song from [startMs]..[endMs] of the kept whole audio: the cut is made first, tagged like the song
     * (its name, the shared cover, its source link) and only then swapped in for the file. Null when it worked.
     */
    private fun trimFromVideo(f: File, startMs: Long, endMs: Long): String? {
        val lib = library()
        val ref = lib.refFor(f) ?: return "The song is not in the library."
        val src = lib.chapterSourceOf(ref) ?: return "The whole audio of this video is not kept."
        val whole = com.scell.moonlight.ChapterSources.file(src.first) ?: return "The whole audio of this video is gone. Download the video again."
        val total = com.scell.moonlight.Mp3Trim.durationMs(whole)
        if (total <= 0) return "The whole audio could not be read."
        com.scell.moonlight.Mp3Trim.validate(startMs, endMs, total)?.let { return it }
        val dir = f.absoluteFile.parentFile ?: return "The song has no folder."
        val cut = File(dir, ".crop_" + System.nanoTime() + ".part")
        val tagged = File(dir, ".crop_" + System.nanoTime() + ".part")
        val aside = File(dir, ".crop_" + System.nanoTime() + ".bak")
        try {
            val kept = com.scell.moonlight.Mp3Trim.trim(whole, cut, startMs, Math.min(endMs, total))
            val cover = try { com.scell.moonlight.Id3Tag.readCover(f) } catch (e: Exception) { null }
            val link = try { com.scell.moonlight.Id3Tag.readSourceUrl(f) } catch (e: Exception) { null }
            com.scell.moonlight.Id3Tag.copyWith(cut, tagged, f.nameWithoutExtension, cover, link)
            val check = com.scell.moonlight.Mp3Trim.durationMs(tagged)
            if (check <= 0 || Math.abs(check - kept) > 200) return "The cut song could not be checked."
            if (!f.renameTo(aside)) return "The song could not be replaced."
            if (!tagged.renameTo(f)) { aside.renameTo(f); return "The song could not be replaced." }
            aside.delete()
            lib.setChapterRange(ref, startMs, startMs + kept)
            return null
        } finally {
            cut.delete(); tagged.delete()
        }
    }

    /** True when the last trim of this song can still be undone (a kept copy, at most a week old). Off the main thread. */
    fun canUndoTrim(track: Track): Boolean {
        val f = fileOf(track) ?: return false
        return com.scell.moonlight.TrimUndo.standard.info(f) != null
    }

    /** Puts the song back as it was before its last trim. Null when it worked, else the message to show. */
    fun undoTrim(track: Track): String? {
        val f = fileOf(track) ?: return "The song file could not be found."
        return try {
            val info = com.scell.moonlight.TrimUndo.standard.restore(f)
            try {
                val lib = library()
                val ref = lib.refFor(f)
                if (ref != null && info.rangeStartMs >= 0 && info.rangeEndMs > info.rangeStartMs) lib.setChapterRange(ref, info.rangeStartMs, info.rangeEndMs)
            } catch (e: Exception) { /* the song itself is back; only the chapter note is missing */ }
            null
        } catch (e: Exception) { e.message ?: "The trim could not be undone." }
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
