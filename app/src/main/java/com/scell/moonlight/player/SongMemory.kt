package com.scell.moonlight.player

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Liked songs and Recently played, kept in the same two files the classic app uses
 * (/storage/emulated/0/Moonlight/favorites.txt and recents.txt, tab separated, see song-memory.js), so the
 * lists are shared with it and survive reinstalling. A song is identified by its file path.
 *
 * Main-thread API. The files are read once (until then nothing is ever written, so a failed read can never
 * wipe a list) and rewritten a moment after each change, off the main thread.
 */
object SongMemory {
    private const val MAX_RECENT = 100
    private const val WRITE_DELAY_MS = 800L
    private val dir = File("/storage/emulated/0/Moonlight")

    private class Row(val t: Long, val title: String, val artist: String, val album: String, val playlist: String, val length: String)

    private val _liked = MutableStateFlow<List<String>>(emptyList())
    /** Liked song ids, in the order of favorites.txt. */
    val liked: StateFlow<List<String>> = _liked.asStateFlow()
    private val _recent = MutableStateFlow<List<String>>(emptyList())
    /** Recently played song ids, newest first. */
    val recent: StateFlow<List<String>> = _recent.asStateFlow()

    private val likedAt = HashMap<String, Long>()
    private val playedAt = HashMap<String, Long>()
    private val details = HashMap<String, Row>()       // what the files said about songs that are not in the library right now
    private var loaded = false
    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val dateFormat get() = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)

    /** Reads the files once. Safe to call again (it returns at once when done, and retries after a failed read). */
    fun load() {
        if (loaded) return
        val fav = readRows("favorites.txt") ?: return
        val rec = readRows("recents.txt") ?: return
        fav.forEach { (path, row) -> details[path] = row; if (row.t > 0) likedAt[path] = row.t }
        rec.forEach { (path, row) -> details[path] = row; if (row.t > 0) playedAt[path] = row.t }
        loaded = true
        _liked.value = fav.map { it.first }.distinct()
        _recent.value = rec.map { it.first }.distinct().take(MAX_RECENT)
    }

    fun isLiked(id: String) = id in _liked.value

    fun likedAtMs(id: String): Long = likedAt[id] ?: 0L

    fun detailsSnapshot(id: String): Array<String>? = details[id]?.let {
        arrayOf(it.t.toString(), it.title, it.artist, it.album, it.playlist, it.length)
    }

    /** Clears memory cache and reloads favorites.txt and recents.txt from disk. */
    fun reload() {
        loaded = false
        likedAt.clear()
        playedAt.clear()
        details.clear()
        load()
    }

    /** Atomically replaces liked & recent lists from LAN sync and flushes to disk. */
    fun replaceFromSync(
        likes: List<Pair<String, Array<String>>>,
        recents: List<Pair<String, Array<String>>>,
    ) {
        val favRows = likes.distinctBy { it.first }.map { (path, cols) ->
            val t = cols.getOrNull(0)?.toLongOrNull() ?: 0L
            path to Row(
                t = t,
                title = cols.getOrNull(1).orEmpty(),
                artist = cols.getOrNull(2).orEmpty(),
                album = cols.getOrNull(3).orEmpty(),
                playlist = cols.getOrNull(4).orEmpty(),
                length = cols.getOrNull(5).orEmpty(),
            )
        }
        val recRows = recents.distinctBy { it.first }.take(MAX_RECENT).map { (path, cols) ->
            val t = cols.getOrNull(0)?.toLongOrNull() ?: 0L
            path to Row(
                t = t,
                title = cols.getOrNull(1).orEmpty(),
                artist = cols.getOrNull(2).orEmpty(),
                album = cols.getOrNull(3).orEmpty(),
                playlist = cols.getOrNull(4).orEmpty(),
                length = cols.getOrNull(5).orEmpty(),
            )
        }
        write(
            "favorites.txt",
            "# Moonlight favourites: the songs you liked. One song per line, separated by tabs:\n" +
                "# date liked <TAB> title <TAB> artist <TAB> album <TAB> playlist <TAB> length <TAB> file path\n",
            favRows,
        )
        write(
            "recents.txt",
            "# Moonlight recently played songs, newest first (up to 100). One song per line, separated by tabs:\n" +
                "# date last played <TAB> title <TAB> artist <TAB> album <TAB> playlist <TAB> length <TAB> file path\n",
            recRows,
        )
        handler.post {
            likedAt.clear()
            playedAt.clear()
            details.clear()
            favRows.forEach { (p, r) -> details[p] = r; if (r.t > 0) likedAt[p] = r.t }
            recRows.forEach { (p, r) -> details[p] = r; if (r.t > 0) playedAt[p] = r.t }
            loaded = true
            _liked.value = favRows.map { it.first }
            _recent.value = recRows.map { it.first }
        }
    }

    fun toggleLike(track: Track) {
        if (YtStream.isOnline(track.id)) return
        load()
        if (!loaded) return
        val list = _liked.value
        val nowLiked = track.id !in list
        if (!nowLiked) {
            _liked.value = list - track.id
            likedAt.remove(track.id)
        } else {
            _liked.value = list + track.id
            likedAt[track.id] = System.currentTimeMillis()
        }
        schedule()
        YtSync.liked(track, nowLiked)
    }

    /** A song started playing: newest first, one entry per song, at most 100. */
    /** When the song was last played (milliseconds), 0 when never or unknown. */
    fun lastPlayedAt(id: String): Long = playedAt[id] ?: 0L

    fun recordPlayed(track: Track) {
        if (YtStream.isOnline(track.id)) return
        load()
        if (!loaded) return
        playedAt[track.id] = System.currentTimeMillis()
        _recent.value = (listOf(track.id) + _recent.value.filter { it != track.id }).take(MAX_RECENT)
        schedule()
    }

    private fun schedule() {
        handler.removeCallbacks(writeRunnable)
        handler.postDelayed(writeRunnable, WRITE_DELAY_MS)
    }

    private val writeRunnable = Runnable {
        val now = System.currentTimeMillis()
        val fav = _liked.value.map { it to rowFor(it, likedAt[it] ?: now) }
        val rec = _recent.value.map { it to rowFor(it, playedAt[it] ?: now) }
        (fav + rec).forEach { (p, r) -> details[p] = r }
        io.execute {
            write("favorites.txt", "# Moonlight favourites: the songs you liked. One song per line, separated by tabs:\n" +
                "# date liked <TAB> title <TAB> artist <TAB> album <TAB> playlist <TAB> length <TAB> file path\n", fav)
            write("recents.txt", "# Moonlight recently played songs, newest first (up to 100). One song per line, separated by tabs:\n" +
                "# date last played <TAB> title <TAB> artist <TAB> album <TAB> playlist <TAB> length <TAB> file path\n", rec)
        }
    }

    private fun rowFor(id: String, t: Long): Row {
        val track = PlayerController.trackById(id)
        val old = details[id]
        if (track != null) {
            val sec = Math.round(track.durationSec).toInt()
            return Row(t, track.title.ifBlank { stem(id) }, track.artist, track.album,
                track.playlists.firstOrNull() ?: "", if (sec > 0) "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}" else "")
        }
        return Row(t, old?.title?.ifBlank { null } ?: stem(id), old?.artist ?: "", old?.album ?: "", old?.playlist ?: "", old?.length ?: "")
    }

    private fun stem(path: String) = path.substringAfterLast('/').substringBeforeLast('.')

    private fun clean(s: String) = s.replace(Regex("[\\u0000-\\u001f]+"), " ").trim()

    private fun write(name: String, header: String, rows: List<Pair<String, Row>>) {
        try {
            dir.mkdirs()
            val fmt = dateFormat
            val text = StringBuilder(header)
            for ((path, r) in rows) {
                text.append(listOf(fmt.format(Date(r.t)), clean(r.title), clean(r.artist), clean(r.album), clean(r.playlist), clean(r.length), clean(path))
                    .joinToString("\t")).append('\n')
            }
            val tmp = File(dir, "$name.tmp")
            tmp.writeText(text.toString())
            if (!tmp.renameTo(File(dir, name))) { File(dir, name).writeText(text.toString()); tmp.delete() }
        } catch (e: Exception) { /* storage not writable right now: the next change writes again */ }
    }

    /** Null when storage cannot be read yet; an empty list when the file does not exist. */
    private fun readRows(name: String): List<Pair<String, Row>>? {
        return try {
            val f = File(dir, name)
            if (!f.exists()) return emptyList()
            val fmt = dateFormat
            f.readLines().mapNotNull { line ->
                if (line.isBlank() || line.startsWith("#")) return@mapNotNull null
                val p = line.split('\t')
                if (p.size < 7) return@mapNotNull null
                val path = p.drop(6).joinToString("\t").trim()
                if (path.isEmpty()) return@mapNotNull null
                val t = try { fmt.parse(p[0].trim())?.time ?: 0L } catch (e: Exception) { 0L }
                path to Row(t, p[1].trim(), p[2].trim(), p[3].trim(), p[4].trim(), p[5].trim())
            }
        } catch (e: Exception) { null }
    }
}
