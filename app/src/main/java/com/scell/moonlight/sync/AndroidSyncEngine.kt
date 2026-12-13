package com.scell.moonlight.sync

import android.content.Context
import com.scell.moonlight.PodcastManager
import com.scell.moonlight.SongEdits
import com.scell.moonlight.SongLibrary
import com.scell.moonlight.player.AppSettings
import com.scell.moonlight.player.LibraryScanner
import com.scell.moonlight.player.SettingsBackup
import com.scell.moonlight.player.SongMemory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Bidirectional Android LAN sync engine speaking the exact protocol of Moonlight Desktop's LanSyncServer:
 * 1. Builds canonical Android manifest with cached SHA-256 hashes
 * 2. Computes dry-run 3-way diff preview + detects playlist/edit conflicts
 * 3. Executes resumable TLS transfers (.sync-staging + SHA-256 verification), pre-sync snapshots,
 *    safe .sync-trash/ deletions, and atomic metadata updates on both Phone and PC.
 */
class AndroidSyncEngine(
    private val context: Context,
    private val store: LanSyncStore,
    private val client: LanSyncClient = LanSyncClient(),
) {
    companion object {
        private const val PROTOCOL_VERSION = 1
        private val DELETED_TOMBSTONE_RE = Regex("^([a-z0-9][a-z0-9-]{0,79})-(\\d{10,16})\\.json$")
        private val COVER_NAME_RE = Regex("^[a-zA-Z0-9._-]{1,120}\\.(jpg|jpeg|png|webp)$", RegexOption.IGNORE_CASE)
    }

    data class AudioItem(val ref: String, val sizeBytes: Long, val mtimeMs: Long, val sha256: String)
    data class CoverItem(val fileName: String, val sizeBytes: Long, val sha256: String)
    data class PlaylistItem(val id: String, val name: String, val updatedAtMs: Long, val updatedAtIso: String, val sha256: String, val rawJson: String)
    data class DeletedItem(val id: String, val deletedAtMs: Long)

    data class PreparedPlan(
        val peer: PairedPcPeer,
        val localManifest: JSONObject,
        val remoteManifest: JSONObject,
        val pullAudio: List<AudioItem>,
        val pushAudio: List<AudioItem>,
        val trashLocalRefs: List<String>,
        val trashRemoteRefs: List<String>,
        val pullCovers: List<CoverItem>,
        val pushCovers: List<CoverItem>,
        val pullPlaylists: List<PlaylistItem>,
        val pushPlaylists: List<PlaylistItem>,
        val deleteLocalPlaylists: List<DeletedItem>,
        val deleteRemotePlaylists: List<DeletedItem>,
        val conflictLocalPlaylists: Map<String, PlaylistItem>,
        val conflictRemotePlaylists: Map<String, PlaylistItem>,
        val mergedLikes: JSONArray,
        val mergedRecents: JSONArray,
        val baseMergedEdits: MutableMap<String, JSONObject>,
        val conflictLocalEdits: Map<String, JSONObject>,
        val conflictRemoteEdits: Map<String, JSONObject>,
        val mergedSettingsJson: String?,
        val mergedPodcasts: JSONArray,
        val conflicts: List<SyncConflictItem>,
        val summary: SyncDiffSummary,
    )

    private val appContext = context.applicationContext
    private val moonlightRoot = LibraryScanner.playerRoot
    private val audioRoot = LibraryScanner.audioRoot
    private val songsRoot = LibraryScanner.songsRoot
    private val playlistsDir = File(moonlightRoot, "playlists")
    private val stagingDir = File(moonlightRoot, ".sync-staging")
    private val backupDir = File(moonlightRoot, ".sync-backup")
    private val trashDir = File(moonlightRoot, ".sync-trash")

    @Volatile
    var cancelRequested: Boolean = false

    fun buildLocalManifest(): JSONObject {
        SettingsBackup.write(appContext)
        val nowMs = System.currentTimeMillis()
        val prevCache = store.loadHashCache()
        val nextCache = JSONObject()

        val audioArr = JSONArray()
        val roots = listOf(
            "Songs" to songsRoot,
            "Audio" to audioRoot,
            "ChapterSources" to File(moonlightRoot, "ChapterSources"),
            "Podcasts" to File(moonlightRoot, "Podcasts"),
        )
        for ((prefix, dir) in roots) {
            if (!dir.isDirectory) continue
            dir.walkTopDown()
                .onEnter { d -> !d.name.startsWith(".") }
                .filter { f ->
                    f.isFile &&
                        !f.name.startsWith(".") &&
                        f.extension.lowercase(Locale.ROOT) in LanSyncRefs.AUDIO_EXTENSIONS
                }
                .forEach { file ->
                    val rel = file.toRelativeString(dir).replace(File.separatorChar, '/')
                    val ref = "$prefix/$rel"
                    if (!SongLibrary.isSafeRef(ref)) return@forEach
                    val size = file.length()
                    val mtime = file.lastModified()
                    val cached = prevCache.optJSONObject(ref)
                    val sha = if (cached != null && cached.optLong("s") == size && cached.optLong("m") == mtime) {
                        cached.optString("h")
                    } else {
                        LanSyncRefs.sha256File(file)
                    }
                    nextCache.put(ref, JSONObject().put("s", size).put("m", mtime).put("h", sha))
                    audioArr.put(
                        JSONObject()
                            .put("ref", ref)
                            .put("sizeBytes", size)
                            .put("mtimeMs", mtime)
                            .put("sha256", sha),
                    )
                }
        }

        val coversArr = JSONArray()
        val coversDir = File(moonlightRoot, "playlist-covers")
        if (coversDir.isDirectory) {
            coversDir.listFiles()?.forEach { file ->
                if (!file.isFile || file.name.startsWith(".")) return@forEach
                val ext = file.extension.lowercase(Locale.ROOT)
                if (ext !in LanSyncRefs.IMAGE_EXTENSIONS) return@forEach
                val key = "playlist-covers/${file.name}"
                val size = file.length()
                val mtime = file.lastModified()
                val cached = prevCache.optJSONObject(key)
                val sha = if (cached != null && cached.optLong("s") == size && cached.optLong("m") == mtime) {
                    cached.optString("h")
                } else {
                    LanSyncRefs.sha256File(file)
                }
                nextCache.put(key, JSONObject().put("s", size).put("m", mtime).put("h", sha))
                coversArr.put(JSONObject().put("fileName", file.name).put("sizeBytes", size).put("sha256", sha))
            }
        }
        store.saveHashCache(nextCache)

        val lib = SongLibrary(audioRoot, songsRoot, playlistsDir)
        val playlistsArr = JSONArray()
        for (obj in lib.readAll()) {
            val id = obj.optString("id")
            if (id.isBlank()) continue
            val raw = obj.toString(2)
            val updatedIso = obj.optString("updatedAt")
            val updatedMs = parseIsoTimestampMs(updatedIso).takeIf { it > 0L }
                ?: File(playlistsDir, "$id.json").lastModified()
            playlistsArr.put(
                JSONObject()
                    .put("id", id)
                    .put("name", obj.optString("name"))
                    .put("updatedAtMs", updatedMs)
                    .put("updatedAtIso", updatedIso)
                    .put("sha256", LanSyncRefs.sha256Hex(raw))
                    .put("rawJson", raw),
            )
        }

        val deletedArr = JSONArray()
        val trashPl = File(playlistsDir, ".deleted")
        if (trashPl.isDirectory) {
            val maxById = HashMap<String, Long>()
            trashPl.listFiles()?.forEach { f ->
                val m = DELETED_TOMBSTONE_RE.matchEntire(f.name) ?: return@forEach
                val id = m.groupValues[1]
                val ts = m.groupValues[2].toLongOrNull() ?: f.lastModified()
                val prev = maxById[id] ?: 0L
                if (ts > prev) maxById[id] = ts
            }
            maxById.forEach { (id, ts) -> deletedArr.put(JSONObject().put("id", id).put("deletedAtMs", ts)) }
        }

        val likesArr = readMemoryFileAsCanonical("favorites.txt")
        val recentsArr = readMemoryFileAsCanonical("recents.txt")

        val editsArr = JSONArray()
        val editsObj = SongEdits(File(moonlightRoot, "song-edits.json")).allEntries()
        val editKeys = editsObj.keys()
        while (editKeys.hasNext()) {
            val k = editKeys.next()
            val e = editsObj.optJSONObject(k) ?: continue
            editsArr.put(
                JSONObject()
                    .put("key", k)
                    .put("title", e.optString("title"))
                    .put("artist", e.optString("artist"))
                    .put("album", e.optString("album")),
            )
        }

        val settingsFile = File(moonlightRoot, SettingsBackup.FILE_NAME)
        val settingsStr = if (settingsFile.isFile && settingsFile.length() in 1..2_000_000L) {
            settingsFile.readText(Charsets.UTF_8)
        } else {
            null
        }

        val podcastsArr = PodcastManager.get(appContext).exportForSync()

        return JSONObject()
            .put("protocolVersion", PROTOCOL_VERSION)
            .put("deviceId", store.getOrCreateDeviceId())
            .put("deviceName", store.deviceName())
            .put("generatedAtMs", nowMs)
            .put("audioFiles", audioArr)
            .put("playlistCovers", coversArr)
            .put("playlists", playlistsArr)
            .put("deletedPlaylists", deletedArr)
            .put("likes", likesArr)
            .put("recents", recentsArr)
            .put("songEdits", editsArr)
            .apply { if (settingsStr != null) put("settingsJson", settingsStr) }
            .put("podcastChannels", podcastsArr)
    }

    fun prepareSync(peer: PairedPcPeer): PreparedPlan {
        cancelRequested = false
        val remote = client.fetchManifest(peer)
        val local = buildLocalManifest()
        val baseline = store.getBaseline(peer.deviceId)
        val conflicts = ArrayList<SyncConflictItem>()

        // 1. Audio 3-way diff
        val localAudio = parseAudioMap(local.optJSONArray("audioFiles"))
        val remoteAudio = parseAudioMap(remote.optJSONArray("audioFiles"))
        val baseAudio = baseline?.audioHashes.orEmpty()
        val pullAudio = ArrayList<AudioItem>()
        val pushAudio = ArrayList<AudioItem>()
        val trashLocal = ArrayList<String>()
        val trashRemote = ArrayList<String>()

        for (ref in (localAudio.keys + remoteAudio.keys).sorted()) {
            val l = localAudio[ref]
            val r = remoteAudio[ref]
            val b = baseAudio[ref]
            when {
                l != null && r != null -> if (l.sha256 != r.sha256) {
                    when {
                        b != null && l.sha256 == b && r.sha256 != b -> pullAudio.add(r)
                        b != null && r.sha256 == b && l.sha256 != b -> pushAudio.add(l)
                        r.mtimeMs > l.mtimeMs -> pullAudio.add(r)
                        else -> pushAudio.add(l)
                    }
                }
                l == null && r != null -> if (b != null && r.sha256 == b) trashRemote.add(ref) else pullAudio.add(r)
                l != null && r == null -> if (b != null && l.sha256 == b) trashLocal.add(ref) else pushAudio.add(l)
            }
        }

        // 2. Covers 3-way diff
        val localCovers = parseCoverMap(local.optJSONArray("playlistCovers"))
        val remoteCovers = parseCoverMap(remote.optJSONArray("playlistCovers"))
        val baseCovers = baseline?.coverHashes.orEmpty()
        val pullCovers = ArrayList<CoverItem>()
        val pushCovers = ArrayList<CoverItem>()
        for (name in (localCovers.keys + remoteCovers.keys).sorted()) {
            val l = localCovers[name]
            val r = remoteCovers[name]
            val b = baseCovers[name]
            when {
                l != null && r != null && l.sha256 != r.sha256 -> if (b != null && l.sha256 == b) pullCovers.add(r) else pushCovers.add(l)
                l == null && r != null && (b == null || r.sha256 != b) -> pullCovers.add(r)
                l != null && r == null && (b == null || l.sha256 != b) -> pushCovers.add(l)
            }
        }

        // 3. Playlists + tombstones
        val localPl = parsePlaylistMap(local.optJSONArray("playlists"))
        val remotePl = parsePlaylistMap(remote.optJSONArray("playlists"))
        val localDel = parseDeletedMap(local.optJSONArray("deletedPlaylists"))
        val remoteDel = parseDeletedMap(remote.optJSONArray("deletedPlaylists"))
        val basePl = baseline?.playlistHashes.orEmpty()

        val pullPl = ArrayList<PlaylistItem>()
        val pushPl = ArrayList<PlaylistItem>()
        val delLocalPl = ArrayList<DeletedItem>()
        val delRemotePl = ArrayList<DeletedItem>()
        val conflictLocalPl = HashMap<String, PlaylistItem>()
        val conflictRemotePl = HashMap<String, PlaylistItem>()

        for (id in (localPl.keys + remotePl.keys).sorted()) {
            val l = localPl[id]
            val r = remotePl[id]
            val lDel = localDel[id]
            val rDel = remoteDel[id]
            val b = basePl[id]
            when {
                l != null && r != null -> if (l.sha256 != r.sha256) {
                    val lChanged = b == null || l.sha256 != b
                    val rChanged = b == null || r.sha256 != b
                    when {
                        !lChanged && rChanged -> pullPl.add(r)
                        lChanged && !rChanged -> pushPl.add(l)
                        else -> {
                            conflictLocalPl[id] = l
                            conflictRemotePl[id] = r
                            conflicts.add(
                                SyncConflictItem(
                                    kind = "PLAYLIST",
                                    id = id,
                                    title = l.name.ifBlank { r.name.ifBlank { id } },
                                    phoneSummary = playlistSongCount(l.rawJson),
                                    pcSummary = playlistSongCount(r.rawJson),
                                    phoneTimestampMs = l.updatedAtMs,
                                    pcTimestampMs = r.updatedAtMs,
                                ),
                            )
                        }
                    }
                }
                l == null && r != null -> {
                    if (lDel != null && lDel.deletedAtMs >= r.updatedAtMs) delRemotePl.add(lDel)
                    else if (b != null && r.sha256 == b) delRemotePl.add(DeletedItem(id, lDel?.deletedAtMs ?: System.currentTimeMillis()))
                    else pullPl.add(r)
                }
                l != null && r == null -> {
                    if (rDel != null && rDel.deletedAtMs >= l.updatedAtMs) delLocalPl.add(rDel)
                    else if (b != null && l.sha256 == b) delLocalPl.add(DeletedItem(id, rDel?.deletedAtMs ?: System.currentTimeMillis()))
                    else pushPl.add(l)
                }
            }
        }

        // 4. Likes & Recents
        val mergedLikes = mergeLikes(local.optJSONArray("likes"), remote.optJSONArray("likes"))
        val mergedRecents = mergeRecents(local.optJSONArray("recents"), remote.optJSONArray("recents"))

        // 5. Song edits
        val localEdits = parseEditsMap(local.optJSONArray("songEdits"))
        val remoteEdits = parseEditsMap(remote.optJSONArray("songEdits"))
        val baseEdits = baseline?.editKeys.orEmpty()
        val baseMergedEdits = LinkedHashMap<String, JSONObject>()
        val conflictLocalEdits = HashMap<String, JSONObject>()
        val conflictRemoteEdits = HashMap<String, JSONObject>()

        for (key in (localEdits.keys + remoteEdits.keys).sorted()) {
            val l = localEdits[key]
            val r = remoteEdits[key]
            val bSig = baseEdits[key]
            when {
                l != null && r != null -> {
                    val lSig = editSignature(l)
                    val rSig = editSignature(r)
                    when {
                        lSig == rSig -> baseMergedEdits[key] = l
                        bSig != null && lSig == bSig -> baseMergedEdits[key] = r
                        bSig != null && rSig == bSig -> baseMergedEdits[key] = l
                        else -> {
                            conflictLocalEdits[key] = l
                            conflictRemoteEdits[key] = r
                            baseMergedEdits[key] = l
                            conflicts.add(
                                SyncConflictItem(
                                    kind = "SONG_EDIT",
                                    id = key,
                                    title = l.optString("title").ifBlank { r.optString("title").ifBlank { key } },
                                    phoneSummary = "${l.optString("title")} — ${l.optString("artist")}".trim(' ', '—'),
                                    pcSummary = "${r.optString("title")} — ${r.optString("artist")}".trim(' ', '—'),
                                    phoneTimestampMs = local.optLong("generatedAtMs"),
                                    pcTimestampMs = remote.optLong("generatedAtMs"),
                                ),
                            )
                        }
                    }
                }
                l != null -> if (bSig == null || editSignature(l) != bSig) baseMergedEdits[key] = l
                r != null -> if (bSig == null || editSignature(r) != bSig) baseMergedEdits[key] = r
            }
        }

        val localSettings = local.optString("settingsJson", "").ifBlank { null }
        val remoteSettings = remote.optString("settingsJson", "").ifBlank { null }
        val mergedSettings = when {
            localSettings == null -> remoteSettings
            remoteSettings == null -> localSettings
            remote.optLong("generatedAtMs") > local.optLong("generatedAtMs") -> remoteSettings
            else -> localSettings
        }

        val mergedPodcasts = mergePodcasts(
            local.optJSONArray("podcastChannels"),
            remote.optJSONArray("podcastChannels"),
        )

        val summary = SyncDiffSummary(
            pullToPhoneCount = pullAudio.size,
            pullToPhoneBytes = pullAudio.sumOf { it.sizeBytes },
            pushToPcCount = pushAudio.size,
            pushToPcBytes = pushAudio.sumOf { it.sizeBytes },
            trashOnPhoneCount = trashLocal.size,
            trashOnPcCount = trashRemote.size,
            playlistPullCount = pullPl.size,
            playlistPushCount = pushPl.size,
            playlistDeletePhoneCount = delLocalPl.size,
            playlistDeletePcCount = delRemotePl.size,
            likesMergedCount = mergedLikes.length(),
            recentsMergedCount = mergedRecents.length(),
            editsMergedCount = baseMergedEdits.size,
            podcastsMergedCount = mergedPodcasts.length(),
        )

        return PreparedPlan(
            peer = peer,
            localManifest = local,
            remoteManifest = remote,
            pullAudio = pullAudio,
            pushAudio = pushAudio,
            trashLocalRefs = trashLocal,
            trashRemoteRefs = trashRemote,
            pullCovers = pullCovers,
            pushCovers = pushCovers,
            pullPlaylists = pullPl,
            pushPlaylists = pushPl,
            deleteLocalPlaylists = delLocalPl,
            deleteRemotePlaylists = delRemotePl,
            conflictLocalPlaylists = conflictLocalPl,
            conflictRemotePlaylists = conflictRemotePl,
            mergedLikes = mergedLikes,
            mergedRecents = mergedRecents,
            baseMergedEdits = baseMergedEdits,
            conflictLocalEdits = conflictLocalEdits,
            conflictRemoteEdits = conflictRemoteEdits,
            mergedSettingsJson = mergedSettings,
            mergedPodcasts = mergedPodcasts,
            conflicts = conflicts,
            summary = summary,
        )
    }

    fun executeSync(
        plan: PreparedPlan,
        resolvedConflicts: List<SyncConflictItem>,
        onProgress: (percent: Int, status: String) -> Unit,
    ) {
        val totalBytes = (plan.summary.pullToPhoneBytes + plan.summary.pushToPcBytes).coerceAtLeast(1L)
        var transferredBytes = 0L

        fun reportBytes(delta: Long, label: String) {
            transferredBytes += delta
            val pct = ((transferredBytes.toDouble() / totalBytes.toDouble()) * 90.0).toInt().coerceIn(0, 90)
            onProgress(pct, label)
        }

        // 1. Pre-sync metadata snapshot on Android
        onProgress(0, "Creating safety snapshot...")
        snapshotLocalMetadata()

        // 2. Pull audio files from PC (with Range resume + SHA-256 verification)
        for ((idx, item) in plan.pullAudio.withIndex()) {
            if (cancelRequested) throw InterruptedException("Sync cancelled")
            val dest = LanSyncRefs.resolveSafeAudioFile(moonlightRoot, audioRoot, item.ref) ?: continue
            val encRef = URLEncoder.encode(item.ref, "UTF-8")
            val label = "Downloading ${idx + 1}/${plan.pullAudio.size}: ${dest.name}"
            onProgress(((transferredBytes * 90L) / totalBytes).toInt().coerceIn(0, 90), label)
            client.downloadWithResume(
                peer = plan.peer,
                urlPath = "/api/v1/file?ref=$encRef",
                stagingDir = stagingDir,
                targetFile = dest,
                expectedSha256 = item.sha256,
                expectedSize = item.sizeBytes,
                onBytes = { delta -> reportBytes(delta, label) },
            )
        }

        // 3. Push audio files to PC
        for ((idx, item) in plan.pushAudio.withIndex()) {
            if (cancelRequested) throw InterruptedException("Sync cancelled")
            val src = LanSyncRefs.resolveSafeAudioFile(moonlightRoot, audioRoot, item.ref)
                ?.takeIf { it.isFile } ?: continue
            val encRef = URLEncoder.encode(item.ref, "UTF-8")
            val label = "Uploading ${idx + 1}/${plan.pushAudio.size}: ${src.name}"
            onProgress(((transferredBytes * 90L) / totalBytes).toInt().coerceIn(0, 90), label)
            client.uploadFile(
                peer = plan.peer,
                urlPath = "/api/v1/file?ref=$encRef&sha256=${item.sha256}&size=${item.sizeBytes}",
                sourceFile = src,
                onBytes = { delta -> reportBytes(delta, label) },
            )
        }

        // 4. Pull & Push covers
        val coversDir = File(moonlightRoot, "playlist-covers")
        for (c in plan.pullCovers) {
            if (cancelRequested) throw InterruptedException("Sync cancelled")
            if (!COVER_NAME_RE.matches(c.fileName)) continue
            val enc = URLEncoder.encode(c.fileName, "UTF-8")
            client.downloadWithResume(
                peer = plan.peer,
                urlPath = "/api/v1/cover?fileName=$enc",
                stagingDir = stagingDir,
                targetFile = File(coversDir, c.fileName),
                expectedSha256 = c.sha256,
                expectedSize = c.sizeBytes,
            )
        }
        for (c in plan.pushCovers) {
            if (cancelRequested) throw InterruptedException("Sync cancelled")
            if (!COVER_NAME_RE.matches(c.fileName)) continue
            val src = File(coversDir, c.fileName).takeIf { it.isFile } ?: continue
            val enc = URLEncoder.encode(c.fileName, "UTF-8")
            client.uploadFile(
                peer = plan.peer,
                urlPath = "/api/v1/cover?fileName=$enc&sha256=${c.sha256}",
                sourceFile = src,
            )
        }

        // 5. Resolve conflicts
        onProgress(92, "Merging playlists, likes & edits...")
        val resByKey = resolvedConflicts.associateBy { "${it.kind}:${it.id}" }
        val localPlaylistsToApply = ArrayList(plan.pullPlaylists)
        val remotePlaylistsToSend = ArrayList(plan.pushPlaylists)

        for ((id, lItem) in plan.conflictLocalPlaylists) {
            val rItem = plan.conflictRemotePlaylists[id] ?: continue
            when (resByKey["PLAYLIST:$id"]?.resolution ?: SyncResolutionChoice.MERGE_BOTH) {
                SyncResolutionChoice.KEEP_PHONE -> remotePlaylistsToSend.add(lItem)
                SyncResolutionChoice.KEEP_PC -> localPlaylistsToApply.add(rItem)
                SyncResolutionChoice.MERGE_BOTH -> {
                    val mergedRaw = mergePlaylistJson(lItem.rawJson, rItem.rawJson)
                    val mergedEntry = lItem.copy(
                        sha256 = LanSyncRefs.sha256Hex(mergedRaw),
                        rawJson = mergedRaw,
                    )
                    localPlaylistsToApply.add(mergedEntry)
                    remotePlaylistsToSend.add(mergedEntry)
                }
            }
        }

        val finalEdits = LinkedHashMap(plan.baseMergedEdits)
        for ((key, lEdit) in plan.conflictLocalEdits) {
            val rEdit = plan.conflictRemoteEdits[key] ?: continue
            val chosen = when (resByKey["SONG_EDIT:$key"]?.resolution ?: SyncResolutionChoice.KEEP_PHONE) {
                SyncResolutionChoice.KEEP_PC -> rEdit
                else -> lEdit
            }
            finalEdits[key] = chosen
        }

        // 6. Apply changes locally on Android
        val lib = SongLibrary(audioRoot, songsRoot, playlistsDir)
        for (pl in localPlaylistsToApply) {
            try {
                lib.save(JSONObject(pl.rawJson), overwrite = true)
            } catch (_: Exception) {
            }
        }
        for (del in plan.deleteLocalPlaylists) {
            lib.softDeleteById(del.id)
        }
        for (ref in plan.trashLocalRefs) {
            trashLocalAudio(ref)
        }

        // Likes & Recents
        val likePairs = jsonArrayToMemoryPairs(plan.mergedLikes, "likedAtMs")
        val recentPairs = jsonArrayToMemoryPairs(plan.mergedRecents, "playedAtMs")
        SongMemory.replaceFromSync(likePairs, recentPairs)

        // Edits
        val editsJson = JSONObject()
        finalEdits.forEach { (k, v) -> editsJson.put(k, v) }
        SongEdits(File(moonlightRoot, "song-edits.json")).replaceAll(editsJson)

        // Settings & Podcasts
        plan.mergedSettingsJson?.let { raw ->
            try {
                val target = File(moonlightRoot, SettingsBackup.FILE_NAME)
                val tmp = File(moonlightRoot, ".${SettingsBackup.FILE_NAME}.sync.tmp")
                tmp.writeText(raw, Charsets.UTF_8)
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    target.writeText(raw, Charsets.UTF_8)
                    tmp.delete()
                }
            } catch (_: Exception) {
            }
        }
        PodcastManager.get(appContext).mergeFromSync(plan.mergedPodcasts)

        // 7. Send merged metadata to PC
        onProgress(96, "Updating PC library metadata...")
        val pcMetaPayload = JSONObject().apply {
            val plArr = JSONArray()
            remotePlaylistsToSend.forEach { p ->
                plArr.put(
                    JSONObject()
                        .put("id", p.id)
                        .put("name", p.name)
                        .put("updatedAtMs", p.updatedAtMs)
                        .put("updatedAtIso", p.updatedAtIso)
                        .put("sha256", p.sha256)
                        .put("rawJson", p.rawJson),
                )
            }
            put("playlists", plArr)

            val delPlArr = JSONArray()
            plan.deleteRemotePlaylists.forEach { d ->
                delPlArr.put(JSONObject().put("id", d.id).put("deletedAtMs", d.deletedAtMs))
            }
            put("deletedPlaylistIds", delPlArr)
            put("likes", plan.mergedLikes)
            put("recents", plan.mergedRecents)

            val editsPayload = JSONObject()
            val editsList = JSONArray()
            finalEdits.forEach { (k, v) ->
                editsList.put(
                    JSONObject()
                        .put("key", k)
                        .put("title", v.optString("title"))
                        .put("artist", v.optString("artist"))
                        .put("album", v.optString("album")),
                )
            }
            put("songEdits", editsList)
            if (plan.mergedSettingsJson != null) put("settingsJson", plan.mergedSettingsJson)
            put("podcastChannels", plan.mergedPodcasts)

            val delAudioArr = JSONArray()
            plan.trashRemoteRefs.forEach { delAudioArr.put(it) }
            put("deleteAudioRefs", delAudioArr)
        }
        client.postJson(plan.peer, "/api/v1/metadata", pcMetaPayload)

        // 8. Save baselines on both sides
        onProgress(99, "Finalizing sync state...")
        val freshLocal = buildLocalManifest()
        store.saveBaseline(plan.peer.deviceId, freshLocal)
        store.markSynced(plan.peer.deviceId)
        client.postJson(plan.peer, "/api/v1/baseline", JSONObject())
        onProgress(100, "Sync complete!")
    }

    private fun snapshotLocalMetadata() {
        try {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val snap = File(backupDir, stamp).apply { mkdirs() }
            for (name in listOf("favorites.txt", "recents.txt", "song-edits.json", SettingsBackup.FILE_NAME)) {
                val f = File(moonlightRoot, name)
                if (f.isFile) f.copyTo(File(snap, name), overwrite = true)
            }
            val outPl = File(snap, "playlists").apply { mkdirs() }
            playlistsDir.listFiles()?.forEach { f ->
                if (f.isFile && f.name.endsWith(".json")) f.copyTo(File(outPl, f.name), overwrite = true)
            }
            backupDir.listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.name }?.drop(10)
                ?.forEach { it.deleteRecursively() }
        } catch (_: Exception) {
        }
    }

    private fun trashLocalAudio(ref: String) {
        val src = LanSyncRefs.resolveSafeAudioFile(moonlightRoot, audioRoot, ref) ?: return
        if (!src.isFile) return
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val dest = ref.split('/').fold(File(trashDir, stamp)) { acc, part -> File(acc, part) }
        dest.parentFile?.mkdirs()
        if (!src.renameTo(dest)) {
            src.copyTo(dest, overwrite = true)
            src.delete()
        }
    }

    private fun readMemoryFileAsCanonical(name: String): JSONArray {
        val out = JSONArray()
        val file = File(moonlightRoot, name)
        if (!file.isFile) return out
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val tsKey = if (name.startsWith("fav")) "likedAtMs" else "playedAtMs"
        try {
            file.readLines(Charsets.UTF_8).forEach { line ->
                if (line.isBlank() || line.startsWith("#")) return@forEach
                val p = line.split('\t')
                if (p.size < 7) return@forEach
                val rawPath = p.drop(6).joinToString("\t").trim()
                val ref = LanSyncRefs.phonePathToRef(rawPath) ?: return@forEach
                val ts = try { fmt.parse(p[0].trim())?.time ?: 0L } catch (_: Exception) { 0L }
                out.put(
                    JSONObject()
                        .put("ref", ref)
                        .put(tsKey, ts)
                        .put("title", p[1].trim())
                        .put("artist", p[2].trim())
                        .put("album", p[3].trim())
                        .put("playlist", p[4].trim())
                        .put("length", p[5].trim()),
                )
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun jsonArrayToMemoryPairs(arr: JSONArray, tsKey: String): List<Pair<String, Array<String>>> {
        val out = ArrayList<Pair<String, Array<String>>>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val ref = o.optString("ref")
            val phonePath = LanSyncRefs.refToPhonePath(ref) ?: continue
            val cols = arrayOf(
                o.optLong(tsKey, 0L).toString(),
                o.optString("title"),
                o.optString("artist"),
                o.optString("album"),
                o.optString("playlist"),
                o.optString("length"),
            )
            out.add(phonePath to cols)
        }
        return out
    }

    private fun mergePlaylistJson(localRaw: String, remoteRaw: String): String {
        val lObj = JSONObject(localRaw)
        val rObj = JSONObject(remoteRaw)
        val mergedSongs = JSONArray()
        val seenRefs = HashSet<String>()
        for (arr in listOf(lObj.optJSONArray("songs"), rObj.optJSONArray("songs"))) {
            if (arr == null) continue
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val ref = item.optString("ref")
                if (!SongLibrary.isSafeRef(ref) || !seenRefs.add(ref)) continue
                mergedSongs.put(JSONObject(item.toString()))
            }
        }
        val mergedExcluded = JSONArray()
        val exSeen = HashSet<String>()
        for (arr in listOf(lObj.optJSONArray("excluded"), rObj.optJSONArray("excluded"))) {
            if (arr == null) continue
            for (i in 0 until arr.length()) {
                val r = arr.optString(i)
                if (SongLibrary.isSafeRef(r) && exSeen.add(r)) mergedExcluded.put(r)
            }
        }
        val lTime = parseIsoTimestampMs(lObj.optString("updatedAt"))
        val rTime = parseIsoTimestampMs(rObj.optString("updatedAt"))
        val primary = if (rTime > lTime) JSONObject(rObj.toString()) else JSONObject(lObj.toString())
        primary.put("songs", mergedSongs)
        if (mergedExcluded.length() > 0) primary.put("excluded", mergedExcluded)
        return primary.toString(2)
    }

    private fun mergeLikes(local: JSONArray?, remote: JSONArray?): JSONArray {
        val byRef = LinkedHashMap<String, JSONObject>()
        for (arr in listOf(local, remote)) {
            if (arr == null) continue
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val ref = o.optString("ref")
                if (!SongLibrary.isSafeRef(ref)) continue
                val prev = byRef[ref]
                if (prev == null) {
                    byRef[ref] = JSONObject(o.toString())
                } else {
                    prev.put("likedAtMs", maxOf(prev.optLong("likedAtMs"), o.optLong("likedAtMs")))
                    for (k in listOf("title", "artist", "album", "playlist", "length")) {
                        if (prev.optString(k).isBlank() && o.optString(k).isNotBlank()) prev.put(k, o.optString(k))
                    }
                }
            }
        }
        return JSONArray(byRef.values.toList())
    }

    private fun mergeRecents(local: JSONArray?, remote: JSONArray?): JSONArray {
        val byRef = LinkedHashMap<String, JSONObject>()
        for (arr in listOf(local, remote)) {
            if (arr == null) continue
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val ref = o.optString("ref")
                if (!SongLibrary.isSafeRef(ref)) continue
                val prev = byRef[ref]
                if (prev == null || o.optLong("playedAtMs") > prev.optLong("playedAtMs")) {
                    byRef[ref] = JSONObject(o.toString())
                }
            }
        }
        val sorted = byRef.values.sortedByDescending { it.optLong("playedAtMs") }.take(100)
        return JSONArray(sorted)
    }

    private fun mergePodcasts(local: JSONArray?, remote: JSONArray?): JSONArray {
        val byId = LinkedHashMap<String, JSONObject>()
        for (arr in listOf(local, remote)) {
            if (arr == null) continue
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isBlank()) continue
                val prev = byId[id]
                if (prev == null) {
                    byId[id] = JSONObject(o.toString())
                } else {
                    val seenSet = LinkedHashSet<String>()
                    for (src in listOf(prev.optJSONArray("seen"), o.optJSONArray("seen"))) {
                        if (src != null) for (k in 0 until src.length()) src.optString(k).takeIf { it.isNotBlank() }?.let(seenSet::add)
                    }
                    prev.put("seen", JSONArray(seenSet.toList().takeLast(150)))

                    val lisSet = LinkedHashSet<String>()
                    for (src in listOf(prev.optJSONArray("listened"), o.optJSONArray("listened"))) {
                        if (src != null) for (k in 0 until src.length()) src.optString(k).takeIf { it.isNotBlank() }?.let(lisSet::add)
                    }
                    prev.put("listened", JSONArray(lisSet.toList().takeLast(60)))

                    val progByVid = LinkedHashMap<String, JSONObject>()
                    for (src in listOf(prev.optJSONArray("progress"), o.optJSONArray("progress"))) {
                        if (src == null) continue
                        for (k in 0 until src.length()) {
                            val p = src.optJSONObject(k) ?: continue
                            val vid = p.optString("videoId")
                            val old = progByVid[vid]
                            if (old == null) {
                                progByVid[vid] = JSONObject(p.toString())
                            } else {
                                val fin = old.optBoolean("finished") || p.optBoolean("finished")
                                val pos = if (p.optLong("updatedAtMs") > old.optLong("updatedAtMs")) p.optInt("positionSec") else maxOf(old.optInt("positionSec"), p.optInt("positionSec"))
                                old.put("finished", fin).put("positionSec", pos)
                            }
                        }
                    }
                    prev.put("progress", JSONArray(progByVid.values.toList()))
                }
            }
        }
        return JSONArray(byId.values.toList())
    }

    private fun parseAudioMap(arr: JSONArray?): Map<String, AudioItem> {
        val m = HashMap<String, AudioItem>()
        if (arr == null) return m
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val ref = o.optString("ref")
            if (SongLibrary.isSafeRef(ref)) {
                m[ref] = AudioItem(ref, o.optLong("sizeBytes"), o.optLong("mtimeMs"), o.optString("sha256"))
            }
        }
        return m
    }

    private fun parseCoverMap(arr: JSONArray?): Map<String, CoverItem> {
        val m = HashMap<String, CoverItem>()
        if (arr == null) return m
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("fileName")
            if (COVER_NAME_RE.matches(name)) {
                m[name] = CoverItem(name, o.optLong("sizeBytes"), o.optString("sha256"))
            }
        }
        return m
    }

    private fun parsePlaylistMap(arr: JSONArray?): Map<String, PlaylistItem> {
        val m = HashMap<String, PlaylistItem>()
        if (arr == null) return m
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isNotBlank()) {
                m[id] = PlaylistItem(id, o.optString("name"), o.optLong("updatedAtMs"), o.optString("updatedAtIso"), o.optString("sha256"), o.optString("rawJson"))
            }
        }
        return m
    }

    private fun parseDeletedMap(arr: JSONArray?): Map<String, DeletedItem> {
        val m = HashMap<String, DeletedItem>()
        if (arr == null) return m
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isNotBlank()) m[id] = DeletedItem(id, o.optLong("deletedAtMs"))
        }
        return m
    }

    private fun parseEditsMap(arr: JSONArray?): Map<String, JSONObject> {
        val m = HashMap<String, JSONObject>()
        if (arr == null) return m
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val key = o.optString("key")
            if (key.isNotBlank()) m[key] = o
        }
        return m
    }

    private fun editSignature(o: JSONObject): String =
        LanSyncRefs.sha256Hex("${o.optString("title")}\u0000${o.optString("artist")}\u0000${o.optString("album")}")

    private fun playlistSongCount(rawJson: String): String {
        val count = try { JSONObject(rawJson).optJSONArray("songs")?.length() ?: 0 } catch (_: Exception) { 0 }
        return "$count song(s)"
    }

    private fun parseIsoTimestampMs(iso: String): Long {
        if (iso.isBlank()) return 0L
        for (pattern in listOf("yyyy-MM-dd'T'HH:mm:ssZ", "yyyy-MM-dd'T'HH:mm:ssX", "yyyy-MM-dd'T'HH:mm:ss.SSSX")) {
            try {
                return SimpleDateFormat(pattern, Locale.ROOT).parse(iso)?.time ?: continue
            } catch (_: Exception) {
            }
        }
        return 0L
    }
}
