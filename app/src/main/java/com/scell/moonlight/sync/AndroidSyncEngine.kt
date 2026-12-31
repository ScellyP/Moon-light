package com.scell.moonlight.sync

import android.content.Context
import com.scell.moonlight.SongLibrary
import com.scell.moonlight.player.LibraryScanner
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Bidirectional Android LAN sync engine speaking Moonlight Desktop's playlist-JSON sync protocol:
 * 1. Builds local playlist manifest (`playlists/<id>.json` + `.deleted/` tombstones) and hashes
 *    only the audio files referenced by those playlists.
 * 2. Computes 3-way playlist diff and finds missing referenced songs in either direction.
 * 3. Transfers missing songs with Range resume + SHA-256 verification and applies playlist updates.
 */
class AndroidSyncEngine(
    context: Context,
    private val store: LanSyncStore,
    private val client: LanSyncClient = LanSyncClient(),
) {
    companion object {
        private const val PROTOCOL_VERSION = 1
        private const val MAX_PLAYLIST_JSON_BYTES = 2_000_000L
        private val DELETED_TOMBSTONE_RE = Regex("^([a-z0-9][a-z0-9-]{0,79})-(\\d{10,16})\\.json$")
    }

    data class AudioItem(val ref: String, val sizeBytes: Long, val mtimeMs: Long, val sha256: String)

    data class PlaylistItem(
        val id: String,
        val name: String,
        val updatedAtMs: Long,
        val updatedAtIso: String,
        val sha256: String,
        val rawJson: String,
    )

    data class DeletedItem(val id: String, val deletedAtMs: Long)

    data class DeletedSongItem(val ref: String, val deletedAtMs: Long)

    data class PreparedPlan(
        val peer: PairedPcPeer,
        val localManifest: JSONObject,
        val remoteManifest: JSONObject,
        val pullAudio: List<AudioItem>,
        val pushAudio: List<AudioItem>,
        val pullPlaylists: List<PlaylistItem>,
        val pushPlaylists: List<PlaylistItem>,
        val deleteLocalPlaylists: List<DeletedItem>,
        val deleteRemotePlaylists: List<DeletedItem>,
        val deletedSongsToPush: List<DeletedSongItem> = emptyList(),
        val deletedSongsToRecordLocal: List<DeletedSongItem> = emptyList(),
        val deletedSongsToClearLocal: List<String> = emptyList(),
        val deletedSongsToClearRemote: List<String> = emptyList(),
        val deletedSongRefs: Set<String> = emptySet(),
        val hasCompletedFirstSync: Boolean = false,
        val conflictLocalPlaylists: Map<String, PlaylistItem>,
        val conflictRemotePlaylists: Map<String, PlaylistItem>,
        val conflicts: List<SyncConflictItem>,
        val summary: SyncDiffSummary,
    ) {
        val isEmpty: Boolean
            get() = pullAudio.isEmpty() &&
                pushAudio.isEmpty() &&
                pullPlaylists.isEmpty() &&
                pushPlaylists.isEmpty() &&
                deleteLocalPlaylists.isEmpty() &&
                deleteRemotePlaylists.isEmpty() &&
                deletedSongsToPush.isEmpty() &&
                deletedSongsToRecordLocal.isEmpty() &&
                deletedSongsToClearLocal.isEmpty() &&
                deletedSongsToClearRemote.isEmpty() &&
                conflicts.isEmpty()
    }

    private val moonlightRoot = LibraryScanner.playerRoot
    private val audioRoot = LibraryScanner.audioRoot
    private val songsRoot = LibraryScanner.songsRoot
    private val playlistsDir = File(moonlightRoot, "playlists")
    private val stagingDir = File(moonlightRoot, ".sync-staging")
    private val backupDir = File(moonlightRoot, ".sync-backup")

    @Volatile
    var cancelRequested: Boolean = false

    fun buildLocalManifest(): JSONObject {
        val nowMs = System.currentTimeMillis()
        val lib = SongLibrary(audioRoot, songsRoot, playlistsDir)
        val playlistsArr = JSONArray()
        val activeIds = HashSet<String>()
        val referencedRefs = LinkedHashSet<String>()

        for (obj in lib.readAll()) {
            val id = obj.optString("id")
            if (id.isBlank()) continue
            activeIds.add(id)
            val songs = obj.optJSONArray("songs")
            if (songs != null) {
                for (i in 0 until songs.length()) {
                    val ref = songs.optJSONObject(i)?.optString("ref").orEmpty()
                    if (SongLibrary.isSafeRef(ref)) referencedRefs.add(ref)
                }
            }
            val diskFile = File(playlistsDir, "$id.json")
            val raw = readValidRawJson(diskFile, id) ?: obj.toString(2)
            val updatedIso = obj.optString("updatedAt")
            val updatedMs = parseIsoTimestampMs(updatedIso).takeIf { it > 0L }
                ?: diskFile.lastModified()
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

        val audioArr = buildReferencedAudioArray(referencedRefs)

        val deletedArr = JSONArray()
        val trashPl = File(playlistsDir, ".deleted")
        if (trashPl.isDirectory) {
            val maxById = HashMap<String, Long>()
            trashPl.listFiles()?.forEach { f ->
                if (!f.isFile) return@forEach
                val m = DELETED_TOMBSTONE_RE.matchEntire(f.name) ?: return@forEach
                val id = m.groupValues[1]
                if (id in activeIds) return@forEach
                val ts = m.groupValues[2].toLongOrNull() ?: f.lastModified()
                val prev = maxById[id] ?: 0L
                if (ts > prev) maxById[id] = ts
            }
            maxById.forEach { (id, ts) ->
                deletedArr.put(JSONObject().put("id", id).put("deletedAtMs", ts))
            }
        }

        val deletedSongsArr = JSONArray()
        for ((ref, ts) in lib.readDeletedSongs().entries.sortedBy { it.key }) {
            if (SongLibrary.isSafeRef(ref) && ts > 0L) {
                deletedSongsArr.put(JSONObject().put("ref", ref).put("deletedAtMs", ts))
            }
        }

        return JSONObject()
            .put("protocolVersion", PROTOCOL_VERSION)
            .put("deviceId", store.getOrCreateDeviceId())
            .put("deviceName", store.deviceName())
            .put("generatedAtMs", nowMs)
            .put("audioFiles", audioArr)
            .put("playlists", playlistsArr)
            .put("deletedPlaylists", deletedArr)
            .put("deletedSongs", deletedSongsArr)
    }

    private fun buildReferencedAudioArray(referencedRefs: Set<String>): JSONArray {
        val audioArr = JSONArray()
        if (referencedRefs.isEmpty()) return audioArr
        val prevCache = store.loadHashCache()
        val nextCache = JSONObject(prevCache.toString())
        var cacheDirty = false

        for (ref in referencedRefs.sorted()) {
            val file = LanSyncRefs.resolveSafeAudioFile(moonlightRoot, audioRoot, ref)
                ?.takeIf { it.isFile } ?: continue
            val size = file.length()
            val mtime = file.lastModified()
            val cached = prevCache.optJSONObject(ref)
            val sha = if (cached != null && cached.optLong("s") == size && cached.optLong("m") == mtime) {
                cached.optString("h")
            } else {
                cacheDirty = true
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
        if (cacheDirty) store.saveHashCache(nextCache)
        return audioArr
    }

    fun prepareSync(peer: PairedPcPeer): PreparedPlan {
        cancelRequested = false
        val remote = client.fetchManifest(peer)
        val local = buildLocalManifest()
        val baseline = store.getBaseline(peer.deviceId)
        val hasCompletedFirstSync = baseline != null
        val conflicts = ArrayList<SyncConflictItem>()

        val localDelSongs = parseDeletedSongsMap(local.optJSONArray("deletedSongs"))
        val remoteDelSongs = parseDeletedSongsMap(remote.optJSONArray("deletedSongs"))
        val baseLocalDelSongs = baseline?.deletedSongs.orEmpty()
        val baseRemoteDelSongs = baseline?.remoteDeletedSongs.orEmpty()
        val deletedSongsToPush = ArrayList<DeletedSongItem>()
        val deletedSongsToRecordLocal = ArrayList<DeletedSongItem>()
        val deletedSongsToClearLocal = ArrayList<String>()
        val deletedSongsToClearRemote = ArrayList<String>()
        val deletedSongRefs = HashSet<String>()
        if (hasCompletedFirstSync) {
            for (ref in (localDelSongs.keys + remoteDelSongs.keys).sorted()) {
                val lItem = localDelSongs[ref]
                val rItem = remoteDelSongs[ref]
                val bLocal = baseLocalDelSongs[ref]
                val bRemote = baseRemoteDelSongs[ref]
                when {
                    lItem != null && rItem == null -> {
                        if (bRemote != null && bRemote >= lItem.deletedAtMs) {
                            deletedSongsToClearLocal.add(ref)
                        } else {
                            deletedSongRefs.add(ref)
                            deletedSongsToPush.add(lItem)
                        }
                    }
                    lItem == null && rItem != null -> {
                        if (bLocal != null && bLocal >= rItem.deletedAtMs) {
                            deletedSongsToClearRemote.add(ref)
                        } else {
                            deletedSongRefs.add(ref)
                            deletedSongsToRecordLocal.add(rItem)
                        }
                    }
                    lItem != null && rItem != null -> {
                        deletedSongRefs.add(ref)
                        if (lItem.deletedAtMs > rItem.deletedAtMs) {
                            deletedSongsToPush.add(lItem)
                        } else if (rItem.deletedAtMs > lItem.deletedAtMs) {
                            deletedSongsToRecordLocal.add(rItem)
                        }
                    }
                }
            }
        }

        val localPl = parsePlaylistMap(local.optJSONArray("playlists"))
        val remotePl = parsePlaylistMap(remote.optJSONArray("playlists"))
        val localDel = parseDeletedMap(local.optJSONArray("deletedPlaylists"))
        val remoteDel = parseDeletedMap(remote.optJSONArray("deletedPlaylists"))
        val baseLocalPl = baseline?.playlistHashes.orEmpty()
        val baseRemotePl = baseline?.remotePlaylistHashes.orEmpty().ifEmpty { baseLocalPl }

        val pullPl = ArrayList<PlaylistItem>()
        val pushPl = ArrayList<PlaylistItem>()
        val delLocalPl = ArrayList<DeletedItem>()
        val delRemotePl = ArrayList<DeletedItem>()
        val conflictLocalPl = HashMap<String, PlaylistItem>()
        val conflictRemotePl = HashMap<String, PlaylistItem>()
        val resultingRawJson = ArrayList<String>()

        for (id in (localPl.keys + remotePl.keys).sorted()) {
            val l = localPl[id]
            val r = remotePl[id]
            val lDel = localDel[id]
            val rDel = remoteDel[id]
            val bLocal = baseLocalPl[id]
            val bRemote = baseRemotePl[id]

            when {
                l != null && r != null -> if (l.sha256 != r.sha256) {
                    val lChanged = bLocal == null || l.sha256 != bLocal
                    val rChanged = bRemote == null || r.sha256 != bRemote
                    when {
                        !lChanged && !rChanged -> resultingRawJson.add(l.rawJson)
                        !lChanged && rChanged -> {
                            pullPl.add(r)
                            resultingRawJson.add(r.rawJson)
                        }
                        lChanged && !rChanged -> {
                            pushPl.add(l)
                            resultingRawJson.add(l.rawJson)
                        }
                        else -> {
                            conflictLocalPl[id] = l
                            conflictRemotePl[id] = r
                            resultingRawJson.add(mergePlaylistJson(l.rawJson, r.rawJson, deletedSongRefs))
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
                } else {
                    resultingRawJson.add(l.rawJson)
                }
                l == null && r != null -> {
                    if (lDel != null && lDel.deletedAtMs >= r.updatedAtMs) {
                        delRemotePl.add(lDel)
                    } else if (bRemote != null && r.sha256 == bRemote) {
                        delRemotePl.add(DeletedItem(id, lDel?.deletedAtMs ?: System.currentTimeMillis()))
                    } else {
                        pullPl.add(r)
                        resultingRawJson.add(r.rawJson)
                    }
                }
                l != null && r == null -> {
                    if (rDel != null && rDel.deletedAtMs >= l.updatedAtMs) {
                        delLocalPl.add(rDel)
                    } else if (bLocal != null && l.sha256 == bLocal) {
                        delLocalPl.add(DeletedItem(id, rDel?.deletedAtMs ?: System.currentTimeMillis()))
                    } else {
                        pushPl.add(l)
                        resultingRawJson.add(l.rawJson)
                    }
                }
            }
        }

        // Collect every non-deleted song ref referenced by the resulting playlists
        val referencedRefs = LinkedHashSet<String>()
        for (raw in resultingRawJson) {
            try {
                val arr = JSONObject(raw).optJSONArray("songs") ?: continue
                for (i in 0 until arr.length()) {
                    val ref = arr.optJSONObject(i)?.optString("ref").orEmpty()
                    if (SongLibrary.isSafeRef(ref) && ref !in deletedSongRefs) referencedRefs.add(ref)
                }
            } catch (_: Exception) {
            }
        }

        val localAudio = parseAudioMap(local.optJSONArray("audioFiles")).toMutableMap()
        val remoteAudio = parseAudioMap(remote.optJSONArray("audioFiles"))
        val pullAudio = ArrayList<AudioItem>()
        val pushAudio = ArrayList<AudioItem>()

        for (ref in referencedRefs.sorted()) {
            val localFile = LanSyncRefs.resolveSafeAudioFile(moonlightRoot, audioRoot, ref)?.takeIf { it.isFile }
            val r = remoteAudio[ref]
            if (localFile == null && r != null) {
                pullAudio.add(r)
            } else if (localFile != null && r == null) {
                val item = localAudio[ref] ?: run {
                    val size = localFile.length()
                    val mtime = localFile.lastModified()
                    val sha = LanSyncRefs.sha256File(localFile)
                    AudioItem(ref, size, mtime, sha).also { localAudio[ref] = it }
                }
                pushAudio.add(item)
            }
        }

        val summary = SyncDiffSummary(
            pullToPhoneCount = pullAudio.size,
            pullToPhoneBytes = pullAudio.sumOf { it.sizeBytes },
            pushToPcCount = pushAudio.size,
            pushToPcBytes = pushAudio.sumOf { it.sizeBytes },
            trashOnPhoneCount = deletedSongsToRecordLocal.size,
            trashOnPcCount = deletedSongsToPush.size,
            playlistPullCount = pullPl.size,
            playlistPushCount = pushPl.size,
            playlistDeletePhoneCount = delLocalPl.size,
            playlistDeletePcCount = delRemotePl.size,
        )

        return PreparedPlan(
            peer = peer,
            localManifest = local,
            remoteManifest = remote,
            pullAudio = pullAudio,
            pushAudio = pushAudio,
            pullPlaylists = pullPl,
            pushPlaylists = pushPl,
            deleteLocalPlaylists = delLocalPl,
            deleteRemotePlaylists = delRemotePl,
            deletedSongsToPush = deletedSongsToPush,
            deletedSongsToRecordLocal = deletedSongsToRecordLocal,
            deletedSongsToClearLocal = deletedSongsToClearLocal,
            deletedSongsToClearRemote = deletedSongsToClearRemote,
            deletedSongRefs = deletedSongRefs,
            hasCompletedFirstSync = hasCompletedFirstSync,
            conflictLocalPlaylists = conflictLocalPl,
            conflictRemotePlaylists = conflictRemotePl,
            conflicts = conflicts,
            summary = summary,
        )
    }

    fun runAutoSync(
        peer: PairedPcPeer,
        onProgress: (percent: Int, status: String) -> Unit,
    ): SyncDiffSummary {
        val plan = prepareSync(peer)
        if (plan.isEmpty) {
            store.markSynced(peer.deviceId)
            onProgress(100, "Everything is up to date")
            return plan.summary
        }
        return executeSync(plan, plan.conflicts, onProgress)
    }

    fun executeSync(
        plan: PreparedPlan,
        resolvedConflicts: List<SyncConflictItem>,
        onProgress: (percent: Int, status: String) -> Unit,
    ): SyncDiffSummary {
        if (cancelRequested) throw InterruptedException("Sync cancelled")
        val totalBytes = (plan.summary.pullToPhoneBytes + plan.summary.pushToPcBytes).coerceAtLeast(1L)
        var transferredBytes = 0L

        fun reportBytes(delta: Long, label: String) {
            transferredBytes += delta
            val pct = 10 + ((transferredBytes.toDouble() / totalBytes.toDouble()) * 75.0).toInt().coerceIn(0, 75)
            onProgress(pct, label)
        }

        // 1. Pre-sync playlist snapshot on Android
        onProgress(5, "Saving a backup copy...")
        snapshotLocalMetadata()

        val lib = SongLibrary(audioRoot, songsRoot, playlistsDir)

        // 1b. After the 1st sync, share deleted items with PC FIRST before downloading/uploading songs.
        if (plan.hasCompletedFirstSync && (
                plan.deletedSongsToPush.isNotEmpty() ||
                    plan.deleteRemotePlaylists.isNotEmpty() ||
                    plan.deletedSongsToClearRemote.isNotEmpty()
                )
        ) {
            if (cancelRequested) throw InterruptedException("Sync cancelled")
            onProgress(7, "Sharing deleted items with PC...")
            val deletedPayload = JSONObject().apply {
                val dsArr = JSONArray()
                plan.deletedSongsToPush.forEach { d ->
                    dsArr.put(JSONObject().put("ref", d.ref).put("deletedAtMs", d.deletedAtMs))
                }
                put("deletedSongs", dsArr)

                val dpArr = JSONArray()
                plan.deleteRemotePlaylists.forEach { d ->
                    dpArr.put(JSONObject().put("id", d.id).put("deletedAtMs", d.deletedAtMs))
                }
                put("deletedPlaylistIds", dpArr)

                if (plan.deletedSongsToClearRemote.isNotEmpty()) {
                    val clearArr = JSONArray()
                    plan.deletedSongsToClearRemote.forEach { clearArr.put(it) }
                    put("clearedDeletedSongs", clearArr)
                }
            }
            client.postJsonAllowNotFound(plan.peer, "/api/v1/deleted", deletedPayload)
        }

        // Apply deleted-song tombstones received from PC (and clear tombstones removed on PC) after 1st sync.
        if (plan.hasCompletedFirstSync) {
            for (ref in plan.deletedSongsToClearLocal) {
                lib.clearDeletedSong(ref)
            }
            if (plan.deletedSongsToRecordLocal.isNotEmpty()) {
                val remoteDeletedMap = plan.deletedSongsToRecordLocal.associate { it.ref to it.deletedAtMs }
                lib.recordDeletedSongs(remoteDeletedMap)
                for (ref in remoteDeletedMap.keys) {
                    lib.removeSongEverywhere(ref, recordDeletion = false)
                }
            }
        }

        // 2. Resolve playlist conflicts (auto-merge by default, excluding deleted songs)
        val resByKey = resolvedConflicts.associateBy { "${it.kind}:${it.id}" }
        val localPlaylistsToApply = ArrayList(plan.pullPlaylists)
        val remotePlaylistsToSend = ArrayList(plan.pushPlaylists)

        for ((id, lItem) in plan.conflictLocalPlaylists) {
            val rItem = plan.conflictRemotePlaylists[id] ?: continue
            when (resByKey["PLAYLIST:$id"]?.resolution ?: SyncResolutionChoice.MERGE_BOTH) {
                SyncResolutionChoice.KEEP_PHONE -> remotePlaylistsToSend.add(lItem)
                SyncResolutionChoice.KEEP_PC -> localPlaylistsToApply.add(rItem)
                SyncResolutionChoice.MERGE_BOTH -> {
                    val mergedRaw = mergePlaylistJson(lItem.rawJson, rItem.rawJson, plan.deletedSongRefs)
                    val mergedEntry = lItem.copy(
                        sha256 = LanSyncRefs.sha256Hex(mergedRaw),
                        rawJson = mergedRaw,
                    )
                    localPlaylistsToApply.add(mergedEntry)
                    remotePlaylistsToSend.add(mergedEntry)
                }
            }
        }

        // 3. Download missing referenced songs from PC
        for ((idx, item) in plan.pullAudio.withIndex()) {
            if (cancelRequested) throw InterruptedException("Sync cancelled")
            val dest = LanSyncRefs.resolveSafeAudioFile(moonlightRoot, audioRoot, item.ref) ?: continue
            if (dest.isFile) continue
            val encRef = URLEncoder.encode(item.ref, "UTF-8")
            val label = "Downloading song ${idx + 1}/${plan.pullAudio.size}: ${dest.name}"
            onProgress(10 + ((transferredBytes * 75L) / totalBytes).toInt().coerceIn(0, 75), label)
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

        // 4. Upload missing referenced songs to PC (skip if PC already has the file on disk)
        for ((idx, item) in plan.pushAudio.withIndex()) {
            if (cancelRequested) throw InterruptedException("Sync cancelled")
            val src = LanSyncRefs.resolveSafeAudioFile(moonlightRoot, audioRoot, item.ref)
                ?.takeIf { it.isFile } ?: continue
            val encRef = URLEncoder.encode(item.ref, "UTF-8")
            if (client.headExists(plan.peer, "/api/v1/file?ref=$encRef")) continue
            val label = "Sending song ${idx + 1}/${plan.pushAudio.size}: ${src.name}"
            onProgress(10 + ((transferredBytes * 75L) / totalBytes).toInt().coerceIn(0, 75), label)
            client.uploadFile(
                peer = plan.peer,
                urlPath = "/api/v1/file?ref=$encRef&sha256=${item.sha256}&size=${item.sizeBytes}",
                sourceFile = src,
                onBytes = { delta -> reportBytes(delta, label) },
            )
        }

        if (cancelRequested) throw InterruptedException("Sync cancelled")

        // 5. Apply playlist JSON updates and deletions locally on Android
        onProgress(88, "Updating playlists on your phone...")
        for (pl in localPlaylistsToApply) {
            try {
                lib.save(JSONObject(pl.rawJson), overwrite = true, preserveUpdatedAt = true)
            } catch (_: Exception) {
            }
        }
        for (del in plan.deleteLocalPlaylists) {
            lib.softDeleteById(del.id, notifyChange = false)
        }

        if (cancelRequested) throw InterruptedException("Sync cancelled")

        // 6. Send playlist JSON updates and deletions to PC
        onProgress(93, "Sending playlists to your PC...")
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

            if (plan.hasCompletedFirstSync && plan.deletedSongsToPush.isNotEmpty()) {
                val dsArr = JSONArray()
                plan.deletedSongsToPush.forEach { d ->
                    dsArr.put(JSONObject().put("ref", d.ref).put("deletedAtMs", d.deletedAtMs))
                }
                put("deletedSongs", dsArr)
            }
        }
        client.postJson(plan.peer, "/api/v1/metadata", pcMetaPayload)

        // 7. Save baselines on both sides & notify PC of current phone name
        onProgress(97, "Finishing up...")
        client.postJson(
            plan.peer,
            "/api/v1/baseline",
            JSONObject().put("deviceName", store.deviceName()),
        )
        val freshLocal = buildLocalManifest()
        val freshRemote = try {
            client.fetchManifest(plan.peer)
        } catch (_: Exception) {
            null
        }
        store.saveBaseline(plan.peer.deviceId, freshLocal, freshRemote)
        store.markSynced(plan.peer.deviceId)
        onProgress(100, "Sync complete!")
        return plan.summary
    }

    private fun readValidRawJson(file: File, expectedId: String): String? {
        if (!file.isFile || file.length() !in 1..MAX_PLAYLIST_JSON_BYTES) return null
        return try {
            val text = file.readText(Charsets.UTF_8)
            val parsed = JSONObject(text)
            if (parsed.optString("id") == expectedId) text else null
        } catch (_: Exception) {
            null
        }
    }

    private fun snapshotLocalMetadata() {
        try {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val snap = File(backupDir, stamp).apply { mkdirs() }
            val outPl = File(snap, "playlists").apply { mkdirs() }
            playlistsDir.listFiles()?.forEach { f ->
                if (f.isFile && f.name.endsWith(".json")) f.copyTo(File(outPl, f.name), overwrite = true)
            }
            backupDir.listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.name }?.drop(10)
                ?.forEach { it.deleteRecursively() }
        } catch (_: Exception) {
        }
    }

    private fun mergePlaylistJson(
        localRaw: String,
        remoteRaw: String,
        excludedRefs: Set<String> = emptySet(),
    ): String {
        val lObj = JSONObject(localRaw)
        val rObj = JSONObject(remoteRaw)
        val mergedSongs = JSONArray()
        val seenRefs = HashSet<String>()
        for (arr in listOf(lObj.optJSONArray("songs"), rObj.optJSONArray("songs"))) {
            if (arr == null) continue
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val ref = item.optString("ref")
                if (!SongLibrary.isSafeRef(ref) || ref in excludedRefs || !seenRefs.add(ref)) continue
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

    private fun parsePlaylistMap(arr: JSONArray?): Map<String, PlaylistItem> {
        val m = HashMap<String, PlaylistItem>()
        if (arr == null) return m
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isNotBlank()) {
                m[id] = PlaylistItem(
                    id = id,
                    name = o.optString("name"),
                    updatedAtMs = o.optLong("updatedAtMs"),
                    updatedAtIso = o.optString("updatedAtIso"),
                    sha256 = o.optString("sha256"),
                    rawJson = o.optString("rawJson"),
                )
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

    private fun parseDeletedSongsMap(arr: JSONArray?): Map<String, DeletedSongItem> {
        val m = HashMap<String, DeletedSongItem>()
        if (arr == null) return m
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val ref = o.optString("ref")
            val ts = o.optLong("deletedAtMs", 0L)
            if (SongLibrary.isSafeRef(ref) && ts > 0L) {
                val prev = m[ref]
                if (prev == null || ts > prev.deletedAtMs) {
                    m[ref] = DeletedSongItem(ref, ts)
                }
            }
        }
        return m
    }

    private fun playlistSongCount(rawJson: String): String {
        val count = try {
            JSONObject(rawJson).optJSONArray("songs")?.length() ?: 0
        } catch (_: Exception) {
            0
        }
        return "$count song(s)"
    }

    private fun parseIsoTimestampMs(iso: String): Long {
        if (iso.isBlank()) return 0L
        val utcPatterns = setOf("yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
        for (pattern in listOf(
            "yyyy-MM-dd'T'HH:mm:ssZ",
            "yyyy-MM-dd'T'HH:mm:ss.SSSZ",
            "yyyy-MM-dd'T'HH:mm:ssX",
            "yyyy-MM-dd'T'HH:mm:ss.SSSX",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        )) {
            try {
                val fmt = SimpleDateFormat(pattern, Locale.ROOT)
                if (pattern in utcPatterns) fmt.timeZone = TimeZone.getTimeZone("UTC")
                return fmt.parse(iso)?.time ?: continue
            } catch (_: Exception) {
            }
        }
        return 0L
    }
}
