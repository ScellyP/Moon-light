package com.scell.moonlight.player

import com.scell.moonlight.SongLibrary
import java.io.File
import java.util.Locale

/** Playlist management beyond adding a song: order, rename, description, delete. Call off the main thread unless noted. */
object PlaylistOps {
    private val root = File("/storage/emulated/0/Moonlight")
    private fun lib() = SongLibrary(File("/storage/emulated/0/Novel/Audio"), File(root, "Songs"), File(root, "playlists"))

    class Meta(val source: String, val description: String, val refs: List<String>)

    @Volatile private var metas: Map<String, Meta> = emptyMap()
    private fun key(name: String) = name.trim().lowercase(Locale.ROOT)

    /** Re-reads every playlist file (called after each library scan). */
    fun reload() {
        try {
            val m = HashMap<String, Meta>()
            for (j in lib().readAll()) {
                if (j.optString("source") == "curated") continue
                val songs = j.optJSONArray("songs")
                val refs = ArrayList<String>()
                if (songs != null) for (i in 0 until songs.length()) songs.optJSONObject(i)?.optString("ref")?.let { refs.add(it) }
                m[key(j.optString("name"))] = Meta(j.optString("source"), j.optString("description"), refs)
            }
            metas = m
        } catch (e: Exception) {}
    }

    /** Safe on the main thread: reads the copy kept by [reload]. */
    fun meta(name: String): Meta? = metas[key(name)]
    fun canRenameOrDelete(name: String) = meta(name)?.source == "user" && !SongLibrary.isUnsortedName(name)

    /**
     * The playlist names found on [tracks], the ones listened to most recently first (the newest play of any of their
     * songs counts); playlists never played follow in alphabetical order.
     */
    fun namesByRecent(tracks: List<Track>, includeUnsorted: Boolean = false): List<String> {
        val shown = LinkedHashMap<String, String>()
        val latest = HashMap<String, Long>()
        for (t in tracks) {
            val at = SongMemory.lastPlayedAt(t.id)
            for (p in t.playlists) {
                if (p.isBlank()) continue
                if (!includeUnsorted && SongLibrary.isUnsortedName(p)) continue
                val k = p.lowercase()
                shown.putIfAbsent(k, p)
                if (at > (latest[k] ?: 0L)) latest[k] = at
            }
        }
        return shown.keys.sortedWith(compareByDescending<String> { latest[it] ?: 0L }.thenBy { it }).map { shown.getValue(it) }
    }

    /** [tracks] in the order the playlist file lists them; songs it does not list keep their place at the end. */
    fun inOrder(name: String, tracks: List<Track>): List<Track> {
        val refs = metas[key(name)]?.refs ?: return tracks
        val index = HashMap<String, Int>(); refs.forEachIndexed { i, r -> index.putIfAbsent(r, i) }
        return tracks.sortedBy { index[it.ref] ?: Int.MAX_VALUE }
    }

    fun rename(old: String, new: String): Boolean = try {
        val ok = lib().rename(old, new)
        if (ok) PlaylistCoverStore.rename(old, new.trim().take(60))
        ok
    } catch (e: Exception) { false }

    fun setDescription(name: String, text: String): Boolean = try { lib().setDescription(name, text) } catch (e: Exception) { false }

    fun delete(name: String): Boolean = try {
        val lib = lib()
        val songs = lib.findByName(name)?.optJSONArray("songs")
        val deletedRefs = ArrayList<Triple<String, String, Long>>()
        if (songs != null) {
            for (i in 0 until songs.length()) {
                val s = songs.optJSONObject(i) ?: continue
                val r = s.optString("ref")
                if (r.isNotEmpty()) deletedRefs.add(Triple(r, s.optString("title"), s.optLong("size", 0L)))
            }
        }
        val ok = lib.deleteByName(name)
        if (ok) {
            for ((r, t, sz) in deletedRefs) {
                lib.ensureUnsortedStateForRef(r, t, sz)
            }
        }
        ok
    } catch (e: Exception) { false }

    /** Saves the order of [kept] and takes [removed] out of the playlist. Song files are never touched. */
    fun apply(name: String, kept: List<Track>, removed: List<Track>): Boolean = try {
        var ok = true
        for (t in removed) if (!SongOps.removeFromPlaylist(t, name)) ok = false
        lib().migrateFolder(name.trim())
        if (!lib().reorder(name, kept.map { it.ref })) ok = false
        ok
    } catch (e: Exception) { false }

    fun addAll(name: String, tracks: List<Track>): Int = tracks.count { try { SongOps.addToPlaylist(it, name) } catch (e: Exception) { false } }
}
