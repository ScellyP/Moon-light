package com.scell.moonlight.sync

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Persists Android's sync identity, paired PC credentials, SHA-256 hash cache,
 * and per-PC 3-way baselines in app-private storage (filesDir).
 */
class LanSyncStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("lan_sync_store", Context.MODE_PRIVATE)
    private val hashCacheFile = File(appContext.filesDir, "lan-sync-hash-cache.json")
    private val baselineFile = File(appContext.filesDir, "lan-sync-state.json")

    @Synchronized
    fun getOrCreateDeviceId(): String {
        val existing = prefs.getString("device_id", null)
        if (!existing.isNullOrBlank()) return existing
        val created = "and-" + UUID.randomUUID().toString().replace("-", "").take(16)
        prefs.edit().putString("device_id", created).apply()
        return created
    }

    fun deviceName(): String {
        val custom = prefs.getString("device_name", null)?.trim()
        if (!custom.isNullOrBlank()) return custom.take(60)
        return (Build.MODEL ?: "Android Phone").trim().ifBlank { "Android Phone" }.take(60)
    }

    @Synchronized
    fun setDeviceName(name: String): String {
        val clean = name.trim().take(60)
        if (clean.isEmpty()) {
            prefs.edit().remove("device_name").apply()
        } else {
            prefs.edit().putString("device_name", clean).apply()
        }
        return deviceName()
    }

    @Synchronized
    fun listPeers(): List<PairedPcPeer> {
        val raw = prefs.getString("peers_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("deviceId")
                val token = o.optString("token")
                if (id.isBlank() || token.isBlank()) return@mapNotNull null
                PairedPcPeer(
                    deviceId = id,
                    deviceName = o.optString("deviceName", "Moonlight PC"),
                    host = o.optString("host"),
                    port = o.optInt("port", 28443),
                    certSha256 = o.optString("certSha256"),
                    token = token,
                    lastSyncAtMs = o.optLong("lastSyncAtMs", 0L),
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun savePeer(peer: PairedPcPeer) {
        val next = listPeers().filterNot { it.deviceId == peer.deviceId } + peer
        writePeers(next)
    }

    @Synchronized
    fun updatePeerEndpoint(deviceId: String, host: String, port: Int) {
        val next = listPeers().map { if (it.deviceId == deviceId) it.copy(host = host, port = port) else it }
        writePeers(next)
    }

    @Synchronized
    fun markSynced(deviceId: String, timestampMs: Long = System.currentTimeMillis()) {
        val next = listPeers().map { if (it.deviceId == deviceId) it.copy(lastSyncAtMs = timestampMs) else it }
        writePeers(next)
    }

    @Synchronized
    fun removePeer(deviceId: String) {
        writePeers(listPeers().filterNot { it.deviceId == deviceId })
        val all = loadBaselines()
        all.remove(deviceId)
        writeAtomic(baselineFile, all.toString())
    }

    private fun writePeers(peers: List<PairedPcPeer>) {
        val arr = JSONArray()
        for (p in peers) {
            arr.put(
                JSONObject()
                    .put("deviceId", p.deviceId)
                    .put("deviceName", p.deviceName)
                    .put("host", p.host)
                    .put("port", p.port)
                    .put("certSha256", p.certSha256)
                    .put("token", p.token)
                    .put("lastSyncAtMs", p.lastSyncAtMs),
            )
        }
        prefs.edit().putString("peers_json", arr.toString()).apply()
    }

    @Synchronized
    fun loadHashCache(): JSONObject = readJson(hashCacheFile)

    @Synchronized
    fun saveHashCache(obj: JSONObject) {
        writeAtomic(hashCacheFile, obj.toString())
    }

    data class Baseline(
        val audioHashes: Map<String, String> = emptyMap(),
        val playlistHashes: Map<String, String> = emptyMap(),
        val remotePlaylistHashes: Map<String, String> = emptyMap(),
        val deletedSongs: Map<String, Long> = emptyMap(),
        val remoteDeletedSongs: Map<String, Long> = emptyMap(),
        val coverHashes: Map<String, String> = emptyMap(),
        val editKeys: Map<String, String> = emptyMap(),
    )

    @Synchronized
    fun getBaseline(peerDeviceId: String): Baseline? {
        val root = loadBaselines()
        val obj = root.optJSONObject(peerDeviceId) ?: return null
        fun toMap(key: String): Map<String, String> {
            val m = HashMap<String, String>()
            val sub = obj.optJSONObject(key) ?: return m
            val keys = sub.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                m[k] = sub.optString(k)
            }
            return m
        }
        fun toLongMap(key: String): Map<String, Long> {
            val m = HashMap<String, Long>()
            val sub = obj.optJSONObject(key) ?: return m
            val keys = sub.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = sub.optLong(k, 0L)
                if (v > 0L) m[k] = v
            }
            return m
        }
        return Baseline(
            audioHashes = toMap("audio"),
            playlistHashes = toMap("playlists"),
            remotePlaylistHashes = toMap("remotePlaylists"),
            deletedSongs = toLongMap("deletedSongs"),
            remoteDeletedSongs = toLongMap("remoteDeletedSongs"),
            coverHashes = toMap("covers"),
            editKeys = toMap("edits"),
        )
    }

    @Synchronized
    fun saveBaseline(
        peerDeviceId: String,
        manifestJson: JSONObject,
        remoteManifestJson: JSONObject? = null,
    ) {
        val root = loadBaselines()
        val playlists = JSONObject()
        val pArr = manifestJson.optJSONArray("playlists") ?: JSONArray()
        for (i in 0 until pArr.length()) {
            val o = pArr.optJSONObject(i) ?: continue
            playlists.put(o.optString("id"), o.optString("sha256"))
        }
        val remotePlaylists = JSONObject()
        val rpArr = remoteManifestJson?.optJSONArray("playlists") ?: JSONArray()
        for (i in 0 until rpArr.length()) {
            val o = rpArr.optJSONObject(i) ?: continue
            remotePlaylists.put(o.optString("id"), o.optString("sha256"))
        }
        val deletedSongs = JSONObject()
        val dsArr = manifestJson.optJSONArray("deletedSongs") ?: JSONArray()
        for (i in 0 until dsArr.length()) {
            val o = dsArr.optJSONObject(i) ?: continue
            val ref = o.optString("ref")
            val ts = o.optLong("deletedAtMs", 0L)
            if (ref.isNotBlank() && ts > 0L) deletedSongs.put(ref, ts)
        }
        val remoteDeletedSongs = JSONObject()
        val rdsArr = remoteManifestJson?.optJSONArray("deletedSongs") ?: JSONArray()
        for (i in 0 until rdsArr.length()) {
            val o = rdsArr.optJSONObject(i) ?: continue
            val ref = o.optString("ref")
            val ts = o.optLong("deletedAtMs", 0L)
            if (ref.isNotBlank() && ts > 0L) remoteDeletedSongs.put(ref, ts)
        }
        root.put(
            peerDeviceId,
            JSONObject()
                .put("lastSyncAtMs", System.currentTimeMillis())
                .put("playlists", playlists)
                .put("remotePlaylists", remotePlaylists)
                .put("deletedSongs", deletedSongs)
                .put("remoteDeletedSongs", remoteDeletedSongs),
        )
        writeAtomic(baselineFile, root.toString())
    }

    private fun loadBaselines(): JSONObject = readJson(baselineFile)

    private fun readJson(file: File): JSONObject {
        for (f in listOf(file, File(file.path + ".bak"))) {
            if (f.isFile && f.length() > 0L) {
                try {
                    return JSONObject(f.readText(Charsets.UTF_8))
                } catch (_: Exception) {
                }
            }
        }
        return JSONObject()
    }

    private fun writeAtomic(file: File, text: String) {
        try {
            file.parentFile?.mkdirs()
            if (file.isFile && file.length() > 0L) file.copyTo(File(file.path + ".bak"), overwrite = true)
            val tmp = File(file.path + ".tmp")
            tmp.writeText(text, Charsets.UTF_8)
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                file.writeText(text, Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }
}
