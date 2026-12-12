package com.scell.moonlight.player

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scell.moonlight.Id3Tag
import java.io.File
import java.text.Normalizer
import java.util.concurrent.Executors

/**
 * Songs that are copies of each other (the same song downloaded twice). Two songs are copies when they have the same
 * title and artists and play for about the same time (within 2 seconds), or came from the same source link. Of each
 * group the song you most likely care about stays: the one playing now, a liked one, the one in the most playlists,
 * then the oldest file. The others are MOVED to Moonlight/Duplicates after you say so; nothing is deleted.
 */
object DuplicateReview {
    class Pair(val keep: Track, val drop: Track)

    /** The copies waiting for a decision (the first one is shown); empty when no review is open. */
    var queue by mutableStateOf<List<Pair>>(emptyList())
        private set
    var message by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    private var moved = 0

    private val io = Executors.newSingleThreadExecutor()
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("moonlight_dupes", Context.MODE_PRIVATE)
    private fun pairKey(a: String, b: String) = if (a < b) "$a\u0001$b" else "$b\u0001$a"

    private fun norm(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun sourceKey(url: String?): String {
        if (url.isNullOrBlank()) return ""
        val m = Regex("(?:youtube\\.com/watch\\?[^#]*\\bv=|youtu\\.be/|youtube\\.com/shorts/)([\\w-]{11})", RegexOption.IGNORE_CASE).find(url)
        // A song cut from a video's chapters is "the video, chapter N": the other chapters of the same video are not its copies.
        val chapter = com.scell.moonlight.Chapters.chapterNumber(url)?.let { ":c$it" } ?: ""
        return (if (m != null) "yt:" + m.groupValues[1] else com.scell.moonlight.Chapters.plainUrl(url).trim().lowercase().substringBefore('#')) + chapter
    }

    /** Looks for copies in the library; shows the first one to decide. */
    fun scan(context: Context, tracks: List<Track>) {
        if (busy) return
        busy = true
        message = "Looking for duplicate songs..."
        val ignored = prefs(context).getStringSet("ignored", emptySet()) ?: emptySet()
        val liked = SongMemory.liked.value.toSet()
        val current = PlayerController.state.currentTrack?.id
        io.execute {
            val found = try { find(tracks, ignored, liked, current) } catch (e: Exception) { emptyList() }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                busy = false
                moved = 0
                queue = found
                message = if (found.isEmpty()) "No duplicate songs found." else ""
            }
        }
    }

    private fun find(tracks: List<Track>, ignored: Set<String>, liked: Set<String>, current: String?): List<Pair> {
        val n = tracks.size
        val parent = IntArray(n) { it }
        fun root(i: Int): Int { var x = i; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
        fun join(a: Int, b: Int) { val x = root(a); val y = root(b); if (x != y) parent[y] = x }

        // Each song's source link is read once: it tells a chapter song (which is only ever a copy of the same chapter of the
        // same video, never of another song with a similar name) and it is the second way copies are found.
        val sources = Array(n) { i -> try { Id3Tag.readSourceUrl(File(tracks[i].id)) } catch (e: Exception) { null } }
        // A chapter song cut before the links carried a chapter number is recognised by its playlist: it is left out altogether.
        val oldChapter = BooleanArray(n) { i ->
            com.scell.moonlight.Chapters.chapterNumber(sources[i]) == null && SharedCovers.playlistFor(File(tracks[i].id).absolutePath) != null
        }
        val byKey = HashMap<String, MutableList<Int>>()
        tracks.forEachIndexed { i, t ->
            if (t.durationSec <= 0 || oldChapter[i]) return@forEachIndexed
            if (com.scell.moonlight.Chapters.chapterNumber(sources[i]) != null) return@forEachIndexed
            val title = norm(t.title)
            if (title.isEmpty()) return@forEachIndexed
            val names = t.artist.split(';').map { norm(it) }.filter { it.isNotEmpty() }.sorted()
            if (names.isEmpty()) return@forEachIndexed
            byKey.getOrPut(title + "\u0001" + names.joinToString("|")) { ArrayList() }.add(i)
        }
        byKey.values.forEach { idx ->
            if (idx.size < 2) return@forEach
            idx.sortBy { tracks[it].durationSec }
            for (k in 1 until idx.size) if (tracks[idx[k]].durationSec - tracks[idx[k - 1]].durationSec <= 2) join(idx[k - 1], idx[k])
        }
        val bySource = HashMap<String, MutableList<Int>>()
        tracks.forEachIndexed { i, t ->
            val key = if (oldChapter[i]) "" else sourceKey(sources[i])
            if (key.isNotEmpty()) bySource.getOrPut(key) { ArrayList() }.add(i)
        }
        bySource.values.forEach { idx -> for (k in 1 until idx.size) join(idx[0], idx[k]) }

        val groups = HashMap<Int, MutableList<Int>>()
        for (i in 0 until n) groups.getOrPut(root(i)) { ArrayList() }.add(i)
        fun score(t: Track): Int = (if (t.id == current) 1000 else 0) + (if (t.id in liked) 100 else 0) + t.playlists.size
        val out = ArrayList<Pair>()
        groups.values.forEach { idx ->
            if (idx.size < 2) return@forEach
            val group = idx.map { tracks[it] }.sortedWith(
                compareByDescending<Track> { score(it) }.thenBy { File(it.id).lastModified() },
            )
            val keep = group[0]
            for (d in group.drop(1)) {
                if (d.id == current) continue
                if (group.any { it !== d && pairKey(it.id, d.id) in ignored }) continue
                if (out.size < 100) out.add(Pair(keep, d))
            }
        }
        return out
    }

    private fun next(done: Boolean) {
        queue = queue.drop(1)
        if (queue.isEmpty()) {
            message = if (moved == 0) "Nothing moved." else if (moved == 1) "Moved 1 duplicate song." else "Moved $moved duplicate songs."
        }
    }

    /** Move the copy to Moonlight/Duplicates and let [onChanged] re-read the library when the last one is done. */
    fun moveCurrent(onChanged: () -> Unit) {
        val p = queue.firstOrNull() ?: return
        io.execute {
            val ok = try { SongOps.mergeDuplicate(p.keep, p.drop) } catch (e: Exception) { false }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (ok) {
                    moved++
                    if (p.drop.id in SongMemory.liked.value && p.keep.id !in SongMemory.liked.value) SongMemory.toggleLike(p.keep)
                }
                next(ok)
                if (queue.isEmpty()) onChanged()
            }
        }
    }

    /** "Keep both": this pair is not asked about again. */
    fun keepBoth(context: Context) {
        val p = queue.firstOrNull() ?: return
        val pr = prefs(context)
        pr.edit().putStringSet("ignored", (pr.getStringSet("ignored", emptySet()) ?: emptySet()) + pairKey(p.keep.id, p.drop.id)).apply()
        next(false)
    }

    fun close() { queue = emptyList() }
}
