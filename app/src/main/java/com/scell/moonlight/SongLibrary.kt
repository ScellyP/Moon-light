package com.scell.moonlight

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.util.Locale

/**
 * Storage foundation for the shared Songs folder and the playlists that point into it.
 *
 * LAYOUT (everything the app writes for this lives in ONE folder, /storage/emulated/0/Moonlight/):
 *   Moonlight/Songs/                    every song downloaded from now on (one shared folder), with the
 *                                       downloader's hidden staging folder Songs/.staging inside it.
 *   Moonlight/playlists/<id>.json       one readable JSON file per playlist.
 *   Moonlight/playlists/<id>.json.bak   the previous good copy, kept for recovery.
 *   Moonlight/settings.txt, downloads.txt, favorites.txt, recents.txt   (already there, see song-memory.js)
 * Copying the Moonlight folder to a new phone brings songs, playlists, likes and history along.
 * The old music folder (Novel/Audio, one sub-folder per playlist) is still read and never modified.
 *
 * SONG IDENTITY
 *   A song is referenced by a path with a root prefix and "/" separators:
 *     "Songs/Name.mp3"            -> Moonlight/Songs/Name.mp3
 *     "Audio/Lo-fi Focus/2AM.mp3" -> Novel/Audio/Lo-fi Focus/2AM.mp3   (a song still in an old folder)
 *   (A ref with no prefix is read as relative to the old music folder, for files written by an earlier
 *   build.) The page's track id stays the absolute path, so likes, history and the queue keep working.
 *
 * PLAYLIST FILE
 *   {
 *     "format": "moonlight-playlist", "version": 1,
 *     "id": "folder-lo-fi-focus", "name": "Lo-fi Focus", "description": "",
 *     "artwork": null,                      // a ref (song or image) or null
 *     "privacy": "private",
 *     "source": "folder" | "curated" | "user",
 *     "legacy": { "folder": "Lo-fi Focus" } | { "curatedId": "3" } | null,
 *     "createdAt": "...", "updatedAt": "...",
 *     "songs": [ { "ref": "Songs/x.mp3", "title": "x" }, ... ]     // ORDER IS THE PLAYLIST ORDER
 *   }
 *   "title" is only a last-known name, so a song whose file is missing can still be shown (as
 *   unavailable) instead of silently disappearing.
 *
 * MIGRATION (non-destructive, repeat-safe): [migrateFolders] writes a "folder" playlist for every old
 * folder playlist that has none yet. It never moves, renames, deletes or rewrites a music file, and never
 * overwrites a playlist file that exists. Curated playlists are migrated by the page (they live in its
 * prefs) through [save] with overwrite = false.
 *
 * No Android classes are used besides org.json, so this can be run on a plain JVM.
 */
class SongLibrary(
    private val audioRoot: File,      // the old music folder: Novel/Audio
    private val songsRoot: File,      // the shared Songs folder: Moonlight/Songs
    private val playlistsDir: File,   // Moonlight/playlists
) {

    companion object {
        const val SONGS_PREFIX = "Songs"      // ref prefix of the shared Songs folder
        const val AUDIO_PREFIX = "Audio"      // ref prefix of the old music folder
        const val UNSORTED_PLAYLIST = "Unsorted"
        const val FORMAT = "moonlight-playlist"
        const val VERSION = 1
        const val MAX_MANIFEST_BYTES = 2_000_000L
        const val MAX_SONGS = 20_000

        val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav")

        fun isUnsortedName(name: String): Boolean =
            name.trim().equals(UNSORTED_PLAYLIST, ignoreCase = true)

        private val ID_RE = Regex("^[a-z0-9][a-z0-9-]{0,79}$")

        @Volatile
        var onLibraryChanged: (() -> Unit)? = null

        /** ASCII id fragment for a playlist name; names with no ASCII letters get a stable hash. */
        fun slug(name: String): String {
            val folded = Normalizer.normalize(name.trim(), Normalizer.Form.NFD)
                .replace(Regex("\\p{M}+"), "")
                .lowercase(Locale.ROOT)
                .replace(Regex("[^a-z0-9]+"), "-")
                .trim('-')
                .take(60)
                .trim('-')
            return if (folded.isNotEmpty()) folded
            else "p-" + Integer.toHexString(name.trim().lowercase(Locale.ROOT).hashCode())
        }

        /** A ref must stay inside the Audio root: relative, no "..", no empty parts, no dot folders' tricks. */
        fun isSafeRef(ref: String?): Boolean {
            if (ref.isNullOrBlank() || ref.length > 1000) return false
            if (ref.startsWith("/") || ref.contains('\\') || ref.contains('\u0000')) return false
            return ref.split('/').none { it.isEmpty() || it == "." || it == ".." }
        }

        private fun nowIso(): String =
            java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.ROOT).format(java.util.Date())
    }

    val songsDir: File get() = songsRoot

    /** Creates Moonlight/Songs when missing. Returns whether the folder exists afterwards. */
    fun ensureSongsDir(): Boolean = songsRoot.isDirectory || songsRoot.mkdirs() || songsRoot.isDirectory

    private fun under(root: File, file: File): String? = try {
        val r = root.canonicalFile
        val f = file.canonicalFile
        if (f.path.startsWith(r.path + File.separator)) f.toRelativeString(r).replace(File.separatorChar, '/') else null
    } catch (e: Exception) {
        null
    }

    /** The ref of a file ("Songs/a.mp3" or "Audio/Folder/a.mp3"), or null when it lies in neither folder. */
    fun refFor(file: File): String? =
        under(songsRoot, file)?.let { "$SONGS_PREFIX/$it" } ?: under(audioRoot, file)?.let { "$AUDIO_PREFIX/$it" }

    /** The file a ref points to, or null when the ref is unsafe. The file may not exist (missing song). */
    fun fileFor(ref: String): File? {
        if (!isSafeRef(ref)) return null
        val slash = ref.indexOf('/')
        val head = if (slash > 0) ref.substring(0, slash) else ""
        val rest = if (slash > 0) ref.substring(slash + 1) else ref
        val candidates = when (head) {
            SONGS_PREFIX -> listOf(File(songsRoot, rest), File(audioRoot, ref))   // 2nd: an earlier build's Audio/Songs
            AUDIO_PREFIX -> listOf(File(audioRoot, rest), File(audioRoot, ref))
            else -> listOf(File(audioRoot, ref))
        }
        for (c in candidates) {
            val inside = under(songsRoot, c) != null || under(audioRoot, c) != null
            if (inside && c.isFile) return c.canonicalFile
        }
        // None exists: report the first candidate if it is a safe place (so a missing song can be shown).
        val first = candidates.first()
        return if (under(songsRoot, first) != null || under(audioRoot, first) != null) first else null
    }

    /* ------------------------------------------------------------------ reading */

    private fun fileOf(id: String) = File(playlistsDir, "$id.json")

    private fun deletedSongsFile() = File(playlistsDir, ".deleted-songs.json")

    /** Reads deleted-song tombstones (`ref -> deletedAtMs`) persisted next to the playlist manifests. */
    @Synchronized
    fun readDeletedSongs(): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        for (candidate in listOf(deletedSongsFile(), File(deletedSongsFile().path + ".bak"))) {
            if (!candidate.isFile || candidate.length() !in 1..MAX_MANIFEST_BYTES) continue
            try {
                val obj = JSONObject(candidate.readText(Charsets.UTF_8))
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (!isSafeRef(key)) continue
                    val ts = obj.optLong(key, 0L)
                    if (ts > 0L) out[key] = ts
                }
                return out
            } catch (_: Exception) {
            }
        }
        return out
    }

    private fun writeDeletedSongs(map: Map<String, Long>): Boolean {
        return try {
            playlistsDir.mkdirs()
            val target = deletedSongsFile()
            if (target.isFile && target.length() > 0L) {
                try {
                    target.copyTo(File(target.path + ".bak"), overwrite = true)
                } catch (_: Exception) {
                }
            }
            val obj = JSONObject()
            for (k in map.keys.sorted()) {
                val ts = map[k] ?: continue
                if (isSafeRef(k) && ts > 0L) obj.put(k, ts)
            }
            val text = obj.toString(2)
            val tmp = File(target.path + ".tmp")
            tmp.writeText(text, Charsets.UTF_8)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                target.writeText(text, Charsets.UTF_8)
                tmp.delete()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    @Synchronized
    fun recordDeletedSong(ref: String, deletedAtMs: Long = System.currentTimeMillis()): Boolean {
        if (!isSafeRef(ref) || deletedAtMs <= 0L) return false
        val current = readDeletedSongs().toMutableMap()
        val prev = current[ref] ?: 0L
        if (deletedAtMs <= prev) return false
        current[ref] = deletedAtMs
        return writeDeletedSongs(current)
    }

    @Synchronized
    fun recordDeletedSongs(entries: Map<String, Long>): Int {
        if (entries.isEmpty()) return 0
        val current = readDeletedSongs().toMutableMap()
        var recorded = 0
        for ((ref, ts) in entries) {
            if (!isSafeRef(ref) || ts <= 0L) continue
            val prev = current[ref] ?: 0L
            if (ts > prev) {
                current[ref] = ts
                recorded++
            }
        }
        if (recorded > 0 && !writeDeletedSongs(current)) return 0
        return recorded
    }

    @Synchronized
    fun clearDeletedSong(ref: String): Boolean {
        if (!isSafeRef(ref)) return false
        val current = readDeletedSongs().toMutableMap()
        if (current.remove(ref) == null) return false
        return writeDeletedSongs(current)
    }

    private fun parse(f: File): JSONObject? = try {
        if (!f.isFile || f.length() > MAX_MANIFEST_BYTES) null
        else JSONObject(f.readText()).takeIf { it.optString("format") == FORMAT && validId(it.optString("id")) }
    } catch (e: Exception) {
        null
    }

    private fun validId(id: String) = ID_RE.matches(id)

    /** Reads one playlist; a damaged file falls back to its .bak copy. */
    @Synchronized
    fun read(id: String): JSONObject? {
        if (!validId(id)) return null
        val main = fileOf(id)
        return parse(main) ?: parse(File(playlistsDir, "$id.json.bak"))
    }

    /** Every readable playlist, sorted by id so the result is stable. */
    @Synchronized
    fun readAll(): List<JSONObject> {
        val names = playlistsDir.list() ?: return emptyList()
        val ids = names.filter { it.endsWith(".json") || it.endsWith(".json.bak") }
            .map { it.removeSuffix(".bak").removeSuffix(".json") }
            .filter { validId(it) }
            .distinct().sorted()
        return ids.mapNotNull { read(it) }
    }

    /**
     * The playlists as JSON for the page. Missing songs whose files no longer exist are excluded.
     */
    @Synchronized
    fun listJson(): String {
        val out = JSONArray()
        for (m in readAll()) {
            val copy = JSONObject(m.toString())
            val songs = copy.optJSONArray("songs") ?: JSONArray().also { copy.put("songs", it) }
            val cleanSongs = JSONArray()
            for (i in 0 until songs.length()) {
                val s = songs.optJSONObject(i) ?: continue
                val f = fileFor(s.optString("ref"))
                if (f != null && f.isFile) {
                    s.put("available", true)
                    cleanSongs.put(s)
                }
            }
            copy.put("songs", cleanSongs)
            out.put(copy)
        }
        return out.toString()
    }

    /** ref -> names of the playlists holding it. Curated lists are left out: the page already shows them. */
    @Synchronized
    fun membership(): Map<String, List<String>> {
        val map = LinkedHashMap<String, MutableList<String>>()
        for (m in readAll()) {
            if (m.optString("source") == "curated") continue
            val name = m.optString("name")
            if (name.isBlank()) continue
            val songs = m.optJSONArray("songs") ?: continue
            for (i in 0 until songs.length()) {
                val ref = songs.optJSONObject(i)?.optString("ref") ?: continue
                val list = map.getOrPut(ref) { mutableListOf() }
                if (!list.contains(name)) list.add(name)
            }
        }
        return map
    }

    /* ------------------------------------------------------------------ writing */

    /**
     * Checks a playlist coming from the page (it is not trusted) and returns a clean copy,
     * or null when it is unusable. Unknown fields are dropped; every song ref must be safe.
     */
    fun sanitize(raw: JSONObject, preserveUpdatedAt: Boolean = false): JSONObject? {
        val id = raw.optString("id")
        val name = raw.optString("name").trim().take(60)
        if (!validId(id) || name.isEmpty()) return null
        val source = raw.optString("source").let { if (it == "folder" || it == "curated") it else "user" }
        val now = nowIso()
        val incomingUpdatedAt = raw.optString("updatedAt").takeIf { preserveUpdatedAt && it.isNotBlank() }
        val clean = JSONObject()
        clean.put("format", FORMAT)
        clean.put("version", VERSION)
        clean.put("id", id)
        clean.put("name", name)
        clean.put("description", raw.optString("description").take(500))
        val art = raw.optString("artwork")
        clean.put("artwork", if (isSafeRef(art)) art else JSONObject.NULL)
        clean.put("privacy", if (raw.optString("privacy") == "public") "public" else "private")
        clean.put("source", source)
        val legacy = raw.optJSONObject("legacy")
        clean.put("legacy", if (legacy == null) JSONObject.NULL else JSONObject().apply {
            if (legacy.has("folder")) put("folder", legacy.optString("folder").take(200))
            if (legacy.has("curatedId")) put("curatedId", legacy.optString("curatedId").take(40))
        })
        clean.put("createdAt", raw.optString("createdAt").ifBlank { now })
        clean.put("updatedAt", incomingUpdatedAt ?: now)
        val songs = JSONArray()
        val seen = HashSet<String>()
        val src = raw.optJSONArray("songs") ?: JSONArray()
        for (i in 0 until minOf(src.length(), MAX_SONGS)) {
            val s = src.optJSONObject(i) ?: continue
            val ref = s.optString("ref")
            if (!isSafeRef(ref) || !seen.add(ref)) continue          // no duplicates, nothing outside the Audio root
            val entry = JSONObject().put("ref", ref).put("title", s.optString("title").take(200))
            val size = s.optLong("size", 0L)                       // the file's size in bytes: how a moved song is recognised again
            if (size > 0L) entry.put("size", size)
            songs.put(entry)
        }
        clean.put("songs", songs)
        // Songs taken out of a playlist that is still backed by a folder: without this the folder would
        // put them straight back, because a song in the folder belongs to that playlist by location.
        val excluded = JSONArray()
        val exSeen = HashSet<String>()
        val exSrc = raw.optJSONArray("excluded") ?: JSONArray()
        for (i in 0 until minOf(exSrc.length(), MAX_SONGS)) {
            val r = exSrc.optString(i)
            if (isSafeRef(r) && exSeen.add(r)) excluded.put(r)
        }
        if (excluded.length() > 0) clean.put("excluded", excluded)
        // A playlist made from a video's chapters remembers where it came from (see [setChapters]).
        raw.optJSONObject("chapters")?.let { ch ->
            val meta = JSONObject()
                .put("url", ch.optString("url").take(500))
                .put("sig", ch.optString("sig").take(64))
                .put("sharedCover", ch.optBoolean("sharedCover", true))
            ch.optString("source").takeIf { Regex("[0-9a-f]{40}\\.mp3").matches(it) }?.let { meta.put("source", it) }
            val off = ch.optJSONObject("offsets")
            val offsets = JSONObject()
            if (off != null) {
                val keys = off.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val a = off.optJSONArray(k)
                    if (isSafeRef(k) && a != null && a.length() == 2 && offsets.length() < MAX_SONGS) {
                        offsets.put(k, JSONArray().put(a.optLong(0)).put(a.optLong(1)))
                    }
                }
            }
            meta.put("offsets", offsets)
            clean.put("chapters", meta)
        }
        return clean
    }

    // ---- chapter playlists ------------------------------------------------------------------------

    /**
     * Marks the playlist called [name] as made from the chapters of the video at [url]: [sig] is the fingerprint of the chapter
     * list (a later download with another fingerprint is a changed video), [offsets] gives, per song ref, where in the video's
     * own timeline the song starts and ends (milliseconds), and [sharedCover] says that the playlist's cover is every song's cover.
     */
    @Synchronized
    fun setChapters(name: String, url: String, sig: String, offsets: Map<String, LongArray>, sharedCover: Boolean = true, source: String? = null): Boolean {
        val m = findByName(name) ?: return false
        val off = JSONObject()
        for ((ref, range) in offsets) off.put(ref, JSONArray().put(range[0]).put(range[1]))
        val meta = JSONObject().put("url", url).put("sig", sig).put("sharedCover", sharedCover).put("offsets", off)
        if (source != null) meta.put("source", source)        // the kept whole audio (see ChapterSources)
        m.put("chapters", meta)
        return save(m, overwrite = true)
    }

    /** The names of the kept whole-audio files that chapter playlists point to. */
    @Synchronized
    fun chapterSources(): Set<String> = readAll().mapNotNull { it.optJSONObject("chapters")?.optString("source")?.takeIf { s -> s.isNotEmpty() } }.toSet()

    /** The kept whole audio of the chapter playlist that holds the song [ref]: (file name, playlist, url), or null. */
    @Synchronized
    fun chapterSourceOf(ref: String): Triple<String, String, String>? {
        for (m in readAll()) {
            if (m.optString("source") == "curated") continue
            val ch = m.optJSONObject("chapters") ?: continue
            val src = ch.optString("source")
            if (src.isNotEmpty() && ch.optJSONObject("offsets")?.has(ref) == true) return Triple(src, m.optString("name"), ch.optString("url"))
        }
        return null
    }

    /** The "chapters" record of the playlist called [name], or null for an ordinary playlist. */
    @Synchronized
    fun chaptersOf(name: String): JSONObject? = findByName(name)?.optJSONObject("chapters")

    /** The chapter playlist that was made from the video at [url], if there is one. */
    @Synchronized
    fun findChapterPlaylist(url: String): JSONObject? =
        readAll().firstOrNull { it.optString("source") != "curated" && it.optJSONObject("chapters")?.optString("url") == url }

    /** The chapter playlists that hold the song [ref]: (playlist name, start ms, end ms) in the video's timeline. */
    @Synchronized
    fun chapterRangeOf(ref: String): Triple<String, Long, Long>? {
        for (m in readAll()) {
            if (m.optString("source") == "curated") continue
            val a = m.optJSONObject("chapters")?.optJSONObject("offsets")?.optJSONArray(ref) ?: continue
            if (a.length() == 2) return Triple(m.optString("name"), a.optLong(0), a.optLong(1))
        }
        return null
    }

    /** After a song of a chapter playlist was cut, its range in the video's timeline follows. */
    @Synchronized
    fun setChapterRange(ref: String, startMs: Long, endMs: Long): Boolean {
        var ok = false
        for (m in readAll()) {
            val off = m.optJSONObject("chapters")?.optJSONObject("offsets") ?: continue
            if (!off.has(ref)) continue
            off.put(ref, JSONArray().put(startMs).put(endMs))
            if (save(m, overwrite = true)) ok = true
        }
        return ok
    }

    /** True when the playlist called [name] shares one cover between all its songs. */
    @Synchronized
    fun hasSharedCover(name: String): Boolean = findByName(name)?.optJSONObject("chapters")?.optBoolean("sharedCover", false) == true

    /**
     * Writes one playlist file next to a .bak of the previous copy (write to .tmp, then rename, so a crash
     * half-way never leaves a broken file). With [overwrite] false an existing playlist is never touched.
     * Returns true when the playlist is on disk afterwards in the form given (or already existed, if not overwriting).
     */
    @Synchronized
    fun save(manifest: JSONObject, overwrite: Boolean, preserveUpdatedAt: Boolean = false): Boolean {
        val clean = sanitize(manifest, preserveUpdatedAt = preserveUpdatedAt) ?: return false
        val id = clean.getString("id")
        return try {
            playlistsDir.mkdirs()
            val target = fileOf(id)
            if (target.exists()) {
                if (!overwrite && parse(target) != null) return true
                if (parse(target) != null) target.copyTo(File(playlistsDir, "$id.json.bak"), overwrite = true)
            }
            val tmp = File(playlistsDir, "$id.json.tmp")
            tmp.writeText(clean.toString(2))
            if (!tmp.renameTo(target)) {
                target.writeText(clean.toString(2))
                tmp.delete()
            }
            if (!preserveUpdatedAt) onLibraryChanged?.invoke()
            true
        } catch (e: Exception) {
            false
        }
    }

    /** An unused id for a new playlist called [name]. */
    private fun freeId(prefix: String, name: String): String {
        val base = (prefix + slug(name)).take(70).trim('-')
        var id = base
        var n = 2
        while (fileOf(id).exists() || File(playlistsDir, "$id.json.bak").exists()) id = "$base-${n++}"
        return id
    }

    /** The playlist called [name] (case-insensitive, any source but "curated"), if any. */
    @Synchronized
    fun findByName(name: String): JSONObject? {
        val key = name.trim().lowercase(Locale.ROOT)
        return readAll().firstOrNull { it.optString("source") != "curated" && it.optString("name").trim().lowercase(Locale.ROOT) == key }
    }

    /**
     * Makes a new, empty playlist file called [name] (with an optional description). A name that is already
     * taken (any case) never overwrites the existing playlist: returns false and nothing is written.
     */
    @Synchronized
    fun create(name: String, description: String): Boolean {
        val clean = name.trim().take(60)
        if (clean.isEmpty() || findByName(clean) != null) return false
        val m = JSONObject()
            .put("id", freeId("pl-", clean)).put("name", clean).put("source", "user")
            .put("description", description.trim().take(500))
            .put("songs", JSONArray())
        return save(m, overwrite = false)
    }

    /**
     * Deletes the playlist called [name]: its file is MOVED to playlists/.deleted/ (so it can be put back by
     * hand), never removed, and no song file is touched. Only playlists made in the app (source "user") can go;
     * a playlist that follows a folder would just be made again from the folder.
     */
    @Synchronized
    fun softDeleteById(id: String, notifyChange: Boolean = true): Boolean {
        if (!validId(id)) return false
        return try {
            val trash = File(playlistsDir, ".deleted")
            trash.mkdirs()
            val stamp = System.currentTimeMillis()
            var ok = true
            for (suffix in listOf(".json", ".json.bak")) {
                val f = File(playlistsDir, id + suffix)
                if (f.exists() && !f.renameTo(File(trash, "$id-$stamp$suffix"))) ok = false
            }
            val deleted = ok && !fileOf(id).exists()
            if (deleted && notifyChange) onLibraryChanged?.invoke()
            deleted
        } catch (e: Exception) {
            false
        }
    }

    @Synchronized
    fun deleteByName(name: String): Boolean {
        if (isUnsortedName(name)) return false
        val m = findByName(name) ?: return false
        if (m.optString("source") != "user") return false
        val id = m.optString("id")
        if (!validId(id)) return false
        return softDeleteById(id, notifyChange = true)
    }

    /** Renames a playlist made in the app (source "user"). False when the name is empty, taken, or the playlist follows a folder. */
    @Synchronized
    fun rename(old: String, new: String): Boolean {
        if (isUnsortedName(old) || isUnsortedName(new)) return false
        val m = findByName(old) ?: return false
        if (m.optString("source") != "user") return false
        val clean = new.trim().take(60)
        if (clean.isEmpty()) return false
        val other = findByName(clean)
        if (other != null && other.optString("id") != m.optString("id")) return false
        m.put("name", clean)
        return save(m, overwrite = true)
    }

    @Synchronized
    fun setDescription(name: String, text: String): Boolean {
        val m = findByName(name) ?: return false
        m.put("description", text.trim().take(500))
        return save(m, overwrite = true)
    }

    /** Puts the playlist's songs in the order of [refs]; any song not named keeps its place at the end. */
    @Synchronized
    fun reorder(name: String, refs: List<String>): Boolean {
        val m = findByName(name) ?: return false
        val songs = m.optJSONArray("songs") ?: return false
        val byRef = LinkedHashMap<String, JSONObject>()
        for (i in 0 until songs.length()) songs.optJSONObject(i)?.let { byRef[it.optString("ref")] = it }
        val out = JSONArray()
        for (r in refs) byRef.remove(r)?.let { out.put(it) }
        for ((_, s) in byRef) out.put(s)
        m.put("songs", out)
        return save(m, overwrite = true)
    }

    /**
     * Adds a reference to [ref] at the END of the playlist called [name], creating the playlist when it
     * does not exist. No song file is created, moved or copied. Returns true when the reference is saved
     * (also when it was already there).
     */
    @Synchronized
    fun addSong(name: String, ref: String, title: String, size: Long = 0L): Boolean {
        if (!isSafeRef(ref) || name.isBlank()) return false
        val existing = findByName(name)
        val m = existing ?: JSONObject()
            .put("id", freeId("pl-", name)).put("name", name.trim().take(60)).put("source", "user")
            .put("songs", JSONArray())
        val songs = m.optJSONArray("songs") ?: JSONArray().also { m.put("songs", it) }
        var changed = false
        // Adding a song that was taken out of this folder-backed playlist brings it back.
        val ex = m.optJSONArray("excluded")
        if (ex != null) {
            val keep = JSONArray()
            for (i in 0 until ex.length()) if (ex.optString(i) != ref) keep.put(ex.optString(i)) else changed = true
            if (changed) m.put("excluded", keep)
        }
        var present = false
        for (i in 0 until songs.length()) if (songs.optJSONObject(i)?.optString("ref") == ref) present = true
        if (!present) {
            val entry = JSONObject().put("ref", ref).put("title", title.take(200))
            if (size > 0L) entry.put("size", size)
            songs.put(entry)
            changed = true
        }
        if (!changed) {
            clearDeletedSong(ref)
            if (!isUnsortedName(name)) removeSong(UNSORTED_PLAYLIST, ref)
            return true
        }
        val ok = save(m, overwrite = true)
        if (ok) {
            clearDeletedSong(ref)
            if (!isUnsortedName(name)) {
                removeSong(UNSORTED_PLAYLIST, ref)
            }
        }
        return ok
    }

    /**
     * Takes a song out of the playlist called [name]. No file is deleted. When the playlist is still backed by a
     * folder and the song lies in that folder, it is also recorded as excluded, so the folder does not put it
     * back. Also used to undo a failed placement. True when the playlist file is in the wanted state.
     */
    @Synchronized
    fun removeSong(name: String, ref: String): Boolean {
        val m = findByName(name) ?: return true
        val songs = m.optJSONArray("songs") ?: JSONArray()
        val kept = JSONArray()
        var changed = false
        for (i in 0 until songs.length()) {
            val s = songs.optJSONObject(i)
            if (s != null && s.optString("ref") == ref) changed = true else if (s != null) kept.put(s)
        }
        val folder = m.optJSONObject("legacy")?.optString("folder").orEmpty()
        val inFolder = folder.isNotEmpty() && (ref.startsWith("$AUDIO_PREFIX/$folder/") || ref.startsWith("$SONGS_PREFIX/$folder/"))
        if (inFolder) {
            val ex = m.optJSONArray("excluded") ?: JSONArray().also { m.put("excluded", it) }
            var has = false
            for (i in 0 until ex.length()) if (ex.optString(i) == ref) has = true
            if (!has) { ex.put(ref); changed = true }
        }
        if (!changed) return true
        m.put("songs", kept)
        return save(m, overwrite = true)
    }

    /**
     * Forgets a song that was deleted from the phone: takes its entry out of EVERY playlist file (and out of their
     * "excluded" lists). Returns how many playlist files changed. No music file is touched here.
     */
    @Synchronized
    fun removeSongEverywhere(
        ref: String,
        recordDeletion: Boolean = true,
        deletedAtMs: Long = System.currentTimeMillis(),
    ): Int {
        var changedFiles = 0
        for (m in readAll()) {
            var changed = false
            val songs = m.optJSONArray("songs")
            val kept = JSONArray()
            if (songs != null) {
                for (i in 0 until songs.length()) {
                    val s = songs.optJSONObject(i)
                    if (s != null && s.optString("ref") == ref) changed = true else if (s != null) kept.put(s)
                }
            }
            val ex = m.optJSONArray("excluded")
            val keptEx = JSONArray()
            if (ex != null) {
                for (i in 0 until ex.length()) {
                    if (ex.optString(i) == ref) changed = true else keptEx.put(ex.optString(i))
                }
            }
            if (!changed) continue
            m.put("songs", kept)
            if (ex != null) m.put("excluded", keptEx)
            if (save(m, overwrite = true)) changedFiles++
        }
        if (recordDeletion && isSafeRef(ref)) {
            val recorded = recordDeletedSong(ref, deletedAtMs)
            if (recorded && changedFiles == 0) {
                onLibraryChanged?.invoke()
            }
        }
        return changedFiles
    }

    /**
     * A duplicate song was taken out of the library and [keep] stands in for it: every playlist that listed [drop]
     * now lists [keep] at the same place (once: a playlist that already had it just loses the extra entry). Returns
     * how many playlist files changed. No music file is touched here.
     */
    @Synchronized
    fun replaceRef(drop: String, keep: String): Int {
        var changedFiles = 0
        for (m in readAll()) {
            var changed = false
            val songs = m.optJSONArray("songs")
            val out = JSONArray()
            val seen = HashSet<String>()
            if (songs != null) {
                for (i in 0 until songs.length()) {
                    val s = songs.optJSONObject(i) ?: continue
                    var ref = s.optString("ref")
                    if (ref == drop) { ref = keep; s.put("ref", keep); s.remove("size"); changed = true }
                    if (seen.add(ref)) out.put(s) else changed = true
                }
            }
            val ex = m.optJSONArray("excluded")
            if (ex != null) {
                val keptEx = JSONArray()
                for (i in 0 until ex.length()) {
                    if (ex.optString(i) == drop) changed = true else keptEx.put(ex.optString(i))
                }
                if (changed) m.put("excluded", keptEx)
            }
            if (!changed) continue
            m.put("songs", out)
            if (save(m, overwrite = true)) changedFiles++
        }
        return changedFiles
    }

    /** playlist name (lower case) -> refs taken out of it (see [removeSong]). Used by the scan. */
    @Synchronized
    fun exclusions(): Map<String, Set<String>> {
        val out = HashMap<String, Set<String>>()
        for (m in readAll()) {
            val ex = m.optJSONArray("excluded") ?: continue
            val set = HashSet<String>()
            for (i in 0 until ex.length()) set.add(ex.optString(i))
            if (set.isNotEmpty()) out[m.optString("name").trim().lowercase(Locale.ROOT)] = set
        }
        return out
    }

    /* ------------------------------------------------------------------ migration */

    /**
     * Creates a "folder" playlist for every old folder playlist that has none yet, keeping the scan order
     * (the caller passes the files already sorted). Files directly in the Audio root and dot folders are skipped. Nothing is moved, renamed, deleted or overwritten. Returns how many
     * playlists were created, so repeating the call does nothing.
     */
    @Synchronized
    fun migrateFolders(sortedFiles: List<File>): Int {
        // A folder playlist is the first folder under Novel/Audio, or under Moonlight/Songs when a whole
        // playlist folder was moved there. Entries are (ref, size).
        val byFolder = LinkedHashMap<String, MutableList<Pair<String, Long>>>()
        for (f in sortedFiles) {
            val inSongs = under(songsRoot, f)
            val inAudio = under(audioRoot, f)
            val prefix: String
            val inside: String
            if (inSongs != null) { prefix = SONGS_PREFIX; inside = inSongs }
            else if (inAudio != null) { prefix = AUDIO_PREFIX; inside = inAudio }
            else continue
            val slash = inside.indexOf('/')
            if (slash <= 0) continue
            val folder = inside.substring(0, slash)
            if (folder.startsWith(".")) continue
            byFolder.getOrPut(folder) { mutableListOf() }.add("$prefix/$inside" to f.length())
        }
        if (byFolder.isEmpty()) return 0
        val known = readAll()
        var created = 0
        for ((folder, entries) in byFolder) {
            val done = known.any { it.optJSONObject("legacy")?.optString("folder") == folder }
            if (done) continue
            val songs = JSONArray()
            for ((ref, size) in entries) songs.put(JSONObject().put("ref", ref).put("title", File(ref).nameWithoutExtension).put("size", size))
            val m = JSONObject()
                .put("id", freeId("folder-", folder)).put("name", folder).put("source", "folder")
                .put("legacy", JSONObject().put("folder", folder)).put("songs", songs)
            if (save(m, overwrite = false)) created++
        }
        return created
    }

    /**
     * [migrateFolders] for one folder name only (what the downloader needs before it adds a song to a
     * playlist that is still just a folder, so the folder's existing songs are not left out of the new
     * playlist file). True when a playlist file was created.
     */
    @Synchronized
    fun migrateFolder(folder: String): Boolean {
        if (folder.isEmpty() || folder.startsWith(".")) return false
        val files = listOf(audioRoot, songsRoot).flatMap { root ->
            val dir = File(root, folder)
            if (!dir.isDirectory) emptyList<File>() else dir.walkTopDown()
                .filter { it.isFile && AUDIO_EXTENSIONS.contains(it.extension.lowercase()) }
                .filter { f -> f.toRelativeString(root).split(File.separatorChar).none { it.startsWith(".") } }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.toRelativeString(root) })
                .toList()
        }
        return migrateFolders(files) > 0
    }

    /**
     * Keeps playlists working when songs are moved (for example from Novel/Audio into Moonlight/Songs).
     * Run after every scan with the files the scan found.
     *  - A playlist entry whose file is no longer where it was is pointed at the same song's new place. A song is
     *    recognised by its file name, and by its size when the playlist file knows it (a moved file keeps its size).
     *    Without a size the new place must be inside Moonlight/Songs, which keeps a deleted song from being
     *    matched to an unrelated file that happens to share a name. Only ONE match counts: two or more are
     *    ambiguous, so the entry is left alone (shown as unavailable) rather than guessed.
     *  - An entry that still has its file gets its size filled in, so a later move can be followed by size too.
     *  - Two entries that end up on the same file are merged into the first one.
     * No song file is touched; only playlist files change, and only when something changed. Returns how many
     * entries were pointed at a new place.
     */
    @Synchronized
    fun relinkAndBackfill(files: List<File>): Int {
        if (files.isEmpty()) return 0                    // nothing was scanned (storage not ready): change nothing
        val byName = HashMap<String, MutableList<Pair<String, Long>>>()
        val present = HashSet<String>()
        for (f in files) {
            val ref = refFor(f) ?: continue
            present.add(ref)
            byName.getOrPut(f.name.lowercase(Locale.ROOT)) { mutableListOf() }.add(ref to f.length())
        }
        var relinked = 0
        for (m in readAll()) {
            val songs = m.optJSONArray("songs") ?: continue
            val kept = JSONArray()
            val seen = HashSet<String>()
            var changed = false
            for (i in 0 until songs.length()) {
                val s = songs.optJSONObject(i) ?: continue
                var ref = s.optString("ref")
                val size = s.optLong("size", 0L)
                if (ref in present) {
                    if (size == 0L) {
                        val f = fileFor(ref)
                        if (f != null && f.isFile) { s.put("size", f.length()); changed = true }
                    }
                } else {
                    val candidates = (byName[ref.substringAfterLast('/').lowercase(Locale.ROOT)] ?: emptyList<Pair<String, Long>>())
                        .filter { c -> if (size > 0L) c.second == size else c.first.startsWith("$SONGS_PREFIX/") }
                    if (candidates.size == 1) {
                        ref = candidates[0].first
                        s.put("ref", ref)
                        s.put("size", candidates[0].second)
                        changed = true
                        relinked++
                    }
                }
                if (ref !in present) {
                    val f = fileFor(ref)
                    if (f == null || !f.exists()) {
                        changed = true
                        continue
                    }
                }
                if (!seen.add(ref)) { changed = true; continue }
                kept.put(s)
            }
            val art = m.optString("artwork")
            if (art.isNotBlank() && isSafeRef(art) && art !in present) {
                val f = fileFor(art)
                if (f == null || !f.exists()) {
                    m.put("artwork", JSONObject.NULL)
                    changed = true
                }
            }
            if (changed) {
                m.put("songs", kept)
                save(m, overwrite = true)
            }
        }
        return relinked
    }

    /**
     * Ensures [ref] is in Unsorted if and only if it belongs to zero other non-curated playlists.
     */
    @Synchronized
    fun ensureUnsortedStateForRef(ref: String, title: String, size: Long = 0L): Boolean {
        if (!isSafeRef(ref)) return false
        val inOtherPlaylist = readAll().any { m ->
            if (m.optString("source") == "curated") return@any false
            if (isUnsortedName(m.optString("name"))) return@any false
            val songs = m.optJSONArray("songs") ?: return@any false
            (0 until songs.length()).any { i -> songs.optJSONObject(i)?.optString("ref") == ref }
        }
        return if (inOtherPlaylist) {
            removeSong(UNSORTED_PLAYLIST, ref)
        } else {
            addSong(UNSORTED_PLAYLIST, ref, title.ifBlank { File(ref).nameWithoutExtension }, size)
        }
    }

    /**
     * Reconciles the built-in Unsorted playlist against [sortedFiles]:
     * removes songs that belong to any other playlist and adds any unassigned library songs into Unsorted.
     */
    @Synchronized
    fun reconcileUnsorted(sortedFiles: List<File>): Boolean {
        val assignedRefs = HashSet<String>()
        var unsortedManifest: JSONObject? = null
        for (m in readAll()) {
            if (m.optString("source") == "curated") continue
            if (isUnsortedName(m.optString("name"))) {
                if (unsortedManifest == null) unsortedManifest = m
                continue
            }
            val songs = m.optJSONArray("songs") ?: continue
            for (i in 0 until songs.length()) {
                val r = songs.optJSONObject(i)?.optString("ref").orEmpty()
                if (r.isNotEmpty()) assignedRefs.add(r)
            }
        }

        val m = unsortedManifest ?: JSONObject()
            .put("id", freeId("pl-", UNSORTED_PLAYLIST))
            .put("name", UNSORTED_PLAYLIST)
            .put("source", "user")
            .put("songs", JSONArray())

        val oldSongs = m.optJSONArray("songs") ?: JSONArray()
        val kept = JSONArray()
        val inUnsorted = HashSet<String>()
        var changed = false

        for (i in 0 until oldSongs.length()) {
            val s = oldSongs.optJSONObject(i) ?: continue
            val r = s.optString("ref")
            if (r.isEmpty() || r in assignedRefs || !inUnsorted.add(r)) {
                changed = true
            } else {
                kept.put(s)
            }
        }

        for (f in sortedFiles) {
            val ref = refFor(f) ?: continue
            if (ref !in assignedRefs && inUnsorted.add(ref)) {
                val entry = JSONObject()
                    .put("ref", ref)
                    .put("title", f.nameWithoutExtension.take(200))
                val sz = f.length()
                if (sz > 0L) entry.put("size", sz)
                kept.put(entry)
                changed = true
            }
        }

        if (!changed && unsortedManifest != null) return false
        if (unsortedManifest == null && kept.length() == 0) return false
        m.put("songs", kept)
        return save(m, overwrite = unsortedManifest != null)
    }
}
