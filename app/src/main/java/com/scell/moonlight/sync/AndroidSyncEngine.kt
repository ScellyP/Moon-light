package com.scell.moonlight.sync

import android.content.Context
import com.scell.moonlight.SongLibrary
import com.scell.moonlight.player.LibraryScanner
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Bidirectional Android LAN sync engine speaking Moonlight Desktop's playlist-JSON sync protocol:
 * 1. Builds local playlist manifest from `<Moonlight Root>/playlists/<id>.json` and `.deleted/` tombstones
 * 2. Computes dry-run 3-way diff preview + detects playlist conflicts
 * 3. Creates pre-sync snapshots in `.sync-backup/` and applies two-way playlist JSON updates/deletions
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

    data class PlaylistItem(
        val id: String,
        val name: String,
        val updatedAtMs: Long,
        val updatedAtIso: String,
        val sha256: String,
        val rawJson: String,
    )

    data class DeletedItem(val id: String, val deletedAtMs: Long)

    data class PreparedPlan(
        val peer: PairedPcPeer,
        val localManifest: JSONObject,
        val remoteManifest: JSONObject,
        val pullPlaylists: List<PlaylistItem>,
        val pushPlaylists: List<PlaylistItem>,
        val deleteLocalPlaylists: List<DeletedItem>,
        val deleteRemotePlaylists: List<DeletedItem>,
        val conflictLocalPlaylists: Map<String, PlaylistItem>,
        val conflictRemotePlaylists: Map<String, PlaylistItem>,
        val conflicts: List<SyncConflictItem>,
        val summary: SyncDiffSummary,
    )

    private val moonlightRoot = LibraryScanner.playerRoot
    private val audioRoot = LibraryScanner.audioRoot
    private val songsRoot = LibraryScanner.songsRoot
    private val playlistsDir = File(moonlightRoot, "playlists")
    private val backupDir = File(moonlightRoot, ".sync-backup")

    @Volatile
    var cancelRequested: Boolean = false

    fun buildLocalManifest(): JSONObject {
        val nowMs = System.currentTimeMillis()
        val lib = SongLibrary(audioRoot, songsRoot, playlistsDir)
        val playlistsArr = JSONArray()
        val activeIds = HashSet<String>()

        for (obj in lib.readAll()) {
            val id = obj.optString("id")
            if (id.isBlank()) continue
            activeIds.add(id)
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

        return JSONObject()
            .put("protocolVersion", PROTOCOL_VERSION)
            .put("deviceId", store.getOrCreateDeviceId())
            .put("deviceName", store.deviceName())
            .put("generatedAtMs", nowMs)
            .put("playlists", playlistsArr)
            .put("deletedPlaylists", deletedArr)
    }

    fun prepareSync(peer: PairedPcPeer): PreparedPlan {
        cancelRequested = false
        val remote = client.fetchManifest(peer)
        val local = buildLocalManifest()
        val baseline = store.getBaseline(peer.deviceId)
        val conflicts = ArrayList<SyncConflictItem>()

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
                        !lChanged && !rChanged -> Unit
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
                    if (lDel != null && lDel.deletedAtMs >= r.updatedAtMs) {
                        delRemotePl.add(lDel)
                    } else if (bRemote != null && r.sha256 == bRemote) {
                        delRemotePl.add(DeletedItem(id, lDel?.deletedAtMs ?: System.currentTimeMillis()))
                    } else {
                        pullPl.add(r)
                    }
                }
                l != null && r == null -> {
                    if (rDel != null && rDel.deletedAtMs >= l.updatedAtMs) {
                        delLocalPl.add(rDel)
                    } else if (bLocal != null && l.sha256 == bLocal) {
                        delLocalPl.add(DeletedItem(id, rDel?.deletedAtMs ?: System.currentTimeMillis()))
                    } else {
                        pushPl.add(l)
                    }
                }
            }
        }

        val summary = SyncDiffSummary(
            playlistPullCount = pullPl.size,
            playlistPushCount = pushPl.size,
            playlistDeletePhoneCount = delLocalPl.size,
            playlistDeletePcCount = delRemotePl.size,
        )

        return PreparedPlan(
            peer = peer,
            localManifest = local,
            remoteManifest = remote,
            pullPlaylists = pullPl,
            pushPlaylists = pushPl,
            deleteLocalPlaylists = delLocalPl,
            deleteRemotePlaylists = delRemotePl,
            conflictLocalPlaylists = conflictLocalPl,
            conflictRemotePlaylists = conflictRemotePl,
            conflicts = conflicts,
            summary = summary,
        )
    }

    fun executeSync(
        plan: PreparedPlan,
        resolvedConflicts: List<SyncConflictItem>,
        onProgress: (percent: Int, status: String) -> Unit,
    ) {
        if (cancelRequested) throw InterruptedException("Sync cancelled")

        // 1. Pre-sync playlist snapshot on Android
        onProgress(10, "Creating playlist safety snapshot...")
        snapshotLocalMetadata()

        // 2. Resolve playlist conflicts
        onProgress(35, "Resolving playlist changes...")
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

        if (cancelRequested) throw InterruptedException("Sync cancelled")

        // 3. Apply playlist JSON updates and deletions locally on Android
        onProgress(55, "Applying playlists on Phone...")
        val lib = SongLibrary(audioRoot, songsRoot, playlistsDir)
        for (pl in localPlaylistsToApply) {
            try {
                lib.save(JSONObject(pl.rawJson), overwrite = true, preserveUpdatedAt = true)
            } catch (_: Exception) {
            }
        }
        for (del in plan.deleteLocalPlaylists) {
            lib.softDeleteById(del.id)
        }

        if (cancelRequested) throw InterruptedException("Sync cancelled")

        // 4. Send playlist JSON updates and deletions to PC
        onProgress(75, "Sending playlist JSONs to PC...")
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
        }
        client.postJson(plan.peer, "/api/v1/metadata", pcMetaPayload)

        // 5. Save baselines on both sides (recording both local and remote hashes to handle formatting diffs)
        onProgress(92, "Finalizing sync state...")
        client.postJson(plan.peer, "/api/v1/baseline", JSONObject())
        val freshLocal = buildLocalManifest()
        val freshRemote = try {
            client.fetchManifest(plan.peer)
        } catch (_: Exception) {
            null
        }
        store.saveBaseline(plan.peer.deviceId, freshLocal, freshRemote)
        store.markSynced(plan.peer.deviceId)
        onProgress(100, "Playlist sync complete!")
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
