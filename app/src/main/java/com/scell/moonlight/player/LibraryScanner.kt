package com.scell.moonlight.player

import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import com.scell.moonlight.SongEdits
import com.scell.moonlight.SongLibrary
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Reads the music library for the native UI: the same two folders, the same ordering, the same
 * title/artist/album edits and the same playlist membership as the WebView UI's scan, but without
 * touching anything on disk (no migration, no playlist rewriting). The WebView UI keeps doing that.
 */
class LibraryScanner(private val context: Context) {

    companion object {
        val playerRoot = File("/storage/emulated/0/Moonlight")
        val audioRoot = File("/storage/emulated/0/Novel/Audio")
        val songsRoot = File(playerRoot, "Songs")
        private val extensions = setOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav")

        fun hasPermission(context: Context): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Environment.isExternalStorageManager()
            } else {
                ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_EXTERNAL_STORAGE) ==
                    PackageManager.PERMISSION_GRANTED
            }
    }

    fun scan(): List<Track> {
        if (!hasPermission(context)) return emptyList()

        // Sorted by path relative to its folder, case-insensitive; dot-folders (.staging) are skipped.
        fun walk(root: File): List<File> = if (!root.isDirectory) emptyList() else root.walkTopDown()
            .filter { it.isFile && extensions.contains(it.extension.lowercase()) }
            .filter { f -> f.toRelativeString(root).split(File.separatorChar).none { it.startsWith(".") } }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.toRelativeString(root) })
            .toList()

        val files = (walk(audioRoot) + walk(songsRoot))
            .distinctBy { try { it.canonicalPath } catch (e: Exception) { it.absolutePath } }

        val library = SongLibrary(audioRoot, songsRoot, File(playerRoot, "playlists"))
        // Same housekeeping as the classic scan (non-destructive, repeat-safe): folder playlists get their files,
        // and songs moved between folders keep their playlists.
        try {
            library.ensureSongsDir()
            library.migrateFolders(files)
            library.relinkAndBackfill(files)
            library.reconcileUnsorted(files)
        } catch (e: Exception) {
            // Playlist files are an addition: the scan works without them.
        }
        val membership = try { library.membership() } catch (e: Exception) { emptyMap() }
        val exclusions = try { library.exclusions() } catch (e: Exception) { emptyMap() }
        val edits = SongEdits(File(playerRoot, "song-edits.json"))

        val cacheFile = File(context.cacheDir, "compose-tags2.json")
        val cache = loadCache(cacheFile)
        val results = arrayOfNulls<Track>(files.size)
        val pool = Executors.newFixedThreadPool(4)
        files.forEachIndexed { i, f ->
            pool.execute {
                results[i] = try { build(f, library, membership, exclusions, edits, cache) } catch (e: Exception) { null }
            }
        }
        pool.shutdown()
        pool.awaitTermination(15, TimeUnit.MINUTES)
        saveCache(cacheFile, cache, files)
        return results.filterNotNull()
    }

    private fun build(
        f: File,
        library: SongLibrary,
        membership: Map<String, List<String>>,
        exclusions: Map<String, Set<String>>,
        edits: SongEdits,
        cache: ConcurrentHashMap<String, JSONObject>,
    ): Track {
        val size = f.length()
        val modified = f.lastModified()
        val hit = cache[f.absolutePath]
        val tags = if (hit != null && hit.optLong("s", -1L) == size && hit.optLong("m", -1L) == modified) {
            hit
        } else {
            readTags(f).put("s", size).put("m", modified).also { cache[f.absolutePath] = it }
        }

        var title = tags.optString("title")
        var artist = tags.optString("artist")
        var album = tags.optString("album")
        edits.get(f)?.let { e ->
            e.optString("title").takeIf { it.isNotEmpty() }?.let { title = it }
            e.optString("artist").takeIf { it.isNotEmpty() }?.let { artist = it }
            e.optString("album").takeIf { it.isNotEmpty() }?.let { album = it }
        }

        val inSongs = f.absolutePath.startsWith(songsRoot.absolutePath + File.separator)
        val root = if (inSongs) songsRoot else audioRoot
        val relative = f.toRelativeString(root).replace(File.separatorChar, '/')
        val albumArtist = tags.optString("albumArtist")
        val ref = library.refFor(f) ?: ((if (inSongs) "Songs/" else "Audio/") + relative)

        // Old folder playlist (first folder under the root) plus every playlist file that lists the song.
        val names = LinkedHashSet<String>()
        val slash = relative.indexOf('/')
        if (slash > 0) {
            val folder = relative.substring(0, slash)
            // Taken out of its folder's playlist ("Remove from this playlist"): the folder no longer counts.
            if (exclusions[folder.lowercase()]?.contains(ref) != true) names.add(folder)
        }
        membership[ref]?.let { names.addAll(it) }

        return Track(
            id = f.absolutePath,
            uri = Uri.fromFile(f).toString(),
            ref = ref,
            title = title.ifEmpty { f.nameWithoutExtension },
            artist = artist,
            album = album,
            durationSec = tags.optDouble("dur", 0.0),
            playlists = names.toList(),
            albumArtist = albumArtist,
            genre = tags.optString("genre"),
            artists = distinctArtists(artist, albumArtist),
        )
    }

    /** One entry per distinct person, "A; B" split, accents and case ignored, first spelling wins. */
    private fun distinctArtists(vararg tags: String): List<String> {
        val seen = LinkedHashMap<String, String>()
        for (t in tags) for (part in t.split(';', '\n', '\u0000')) {
            val name = part.trim()
            if (name.isEmpty()) continue
            val key = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{M}+"), "").lowercase(java.util.Locale.ROOT)
            if (!seen.containsKey(key)) seen[key] = name
        }
        return seen.values.toList()
    }

    private fun readTags(f: File): JSONObject {
        val out = JSONObject()
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(f.absolutePath)
            fun tag(key: Int): String = r.extractMetadata(key)?.trim() ?: ""
            out.put("title", tag(MediaMetadataRetriever.METADATA_KEY_TITLE))
            out.put("artist", tag(MediaMetadataRetriever.METADATA_KEY_ARTIST))
            out.put("album", tag(MediaMetadataRetriever.METADATA_KEY_ALBUM))
            out.put("albumArtist", tag(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST))
            out.put("genre", tag(MediaMetadataRetriever.METADATA_KEY_GENRE))
            val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            out.put("dur", ms / 1000.0)
        } catch (e: Exception) {
            // Unreadable tags: the file stays in the list with its file name as the title.
        } finally {
            try { r.release() } catch (e: Exception) { /* nothing to do */ }
        }
        return out
    }

    private fun loadCache(file: File): ConcurrentHashMap<String, JSONObject> {
        val map = ConcurrentHashMap<String, JSONObject>()
        try {
            if (file.isFile) {
                val root = JSONObject(file.readText())
                for (k in root.keys()) root.optJSONObject(k)?.let { map[k] = it }
            }
        } catch (e: Exception) {
            // A damaged cache is only a slower scan.
        }
        return map
    }

    private fun saveCache(file: File, cache: ConcurrentHashMap<String, JSONObject>, files: List<File>) {
        try {
            val keep = files.map { it.absolutePath }.toHashSet()
            val root = JSONObject()
            for ((k, v) in cache) if (k in keep) root.put(k, v)
            file.writeText(root.toString())
        } catch (e: Exception) {
            // Cache is optional.
        }
    }
}
