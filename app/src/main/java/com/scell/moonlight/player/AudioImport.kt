package com.scell.moonlight.player

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.scell.moonlight.SongLibrary
import com.scell.moonlight.SongNames
import java.io.File

/**
 * Handles an mp3 (or other supported audio file) opened or shared into Moonlight from outside the
 * app - a file manager's "Open with", or a chat app's "Share" on a file sent as a document (not its
 * own in-app audio-message player, which never reaches this). The file is copied into
 * Moonlight/Songs, the one shared folder every other import/download already writes into, so the
 * existing scan and SongLibrary.ensureUnsortedStateForRef logic (every song starts in Unsorted,
 * and leaves it automatically once it is added to any non-built-in playlist) applies unchanged -
 * nothing here needs to know about playlists at all.
 */
object AudioImport {
    data class Result(val fileName: String, val message: String)

    /**
     * Copies the audio at [uri] into Moonlight/Songs under a safe, non-colliding name, registers it
     * in the library, and returns what happened (for a toast) - or null if [uri] is not a file this
     * app can import (caller should fall back to treating it as a possible .moonlight playlist).
     */
    fun importFrom(context: Context, uri: Uri, mimeType: String?): Result? {
        if (!looksLikeAudio(context, uri, mimeType)) return null
        val displayName = queryDisplayName(context, uri)
        val base = SongNames.cleanSongName(displayName?.substringBeforeLast('.'))
            .ifEmpty { "Imported song" }
        val ext = displayName?.substringAfterLast('.', missingDelimiterValue = "mp3")?.lowercase()
            ?.takeIf { it.isNotEmpty() && it.length <= 5 } ?: "mp3"

        val songsDir = File("/storage/emulated/0/Moonlight/Songs").apply { mkdirs() }
        val dest = uniqueFile(songsDir, base, ext)

        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            } ?: return Result(dest.name, "Couldn't read that file.")

            if (dest.length() == 0L) {
                dest.delete()
                return Result(dest.name, "That file was empty.")
            }

            // Single-file equivalent of the full LibraryScanner pass: registers this one song and
            // puts it in Unsorted unless it is already in some other, non-built-in playlist.
            val lib = SongLibrary(
                File("/storage/emulated/0/Novel/Audio"),
                songsDir,
                File("/storage/emulated/0/Moonlight/playlists"),
            )
            val ref = lib.refFor(dest) ?: "${SongLibrary.SONGS_PREFIX}/${dest.name}"
            lib.ensureUnsortedStateForRef(ref, dest.nameWithoutExtension, dest.length())
            SongLibrary.onLibraryChanged?.invoke()
            Result(dest.name, "Added \"${dest.nameWithoutExtension}\" to your songs.")
        } catch (e: Exception) {
            dest.delete()
            Result(dest.name, "Couldn't import that file.")
        }
    }

    /** True if this is something we should treat as a song rather than (say) a .moonlight playlist. */
    private fun looksLikeAudio(context: Context, uri: Uri, mimeType: String?): Boolean {
        val type = mimeType ?: context.contentResolver.getType(uri)
        if (type != null && type.startsWith("audio/")) return true
        val name = queryDisplayName(context, uri)?.lowercase() ?: uri.lastPathSegment?.lowercase() ?: return false
        return AUDIO_EXTENSIONS.any { name.endsWith(".$it") }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx) else null
            } else null
        } ?: uri.lastPathSegment
    } catch (e: Exception) {
        uri.lastPathSegment
    }

    /** Appends " (2)", " (3)", ... until the name is free, so importing never silently overwrites a song. */
    private fun uniqueFile(dir: File, base: String, ext: String): File {
        var candidate = File(dir, "$base.$ext")
        var n = 2
        while (candidate.exists()) {
            candidate = File(dir, "$base ($n).$ext")
            n++
        }
        return candidate
    }

    // The same set SongLibrary itself scans Moonlight/Songs for - reused directly so an imported
    // file is always one SongLibrary will actually pick up, not just one this check approves of.
    private val AUDIO_EXTENSIONS = SongLibrary.AUDIO_EXTENSIONS
}
