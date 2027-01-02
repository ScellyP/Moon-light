package com.scell.moonlight.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.scell.moonlight.SongDownloader
import com.scell.moonlight.YtMusicBrowse
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Songs from YouTube Music that are played straight from the network instead of from a file. They travel through
 * the app as ordinary [Track]s whose id is "yt:<videoId>"; this object keeps what is needed to play and show them:
 * the song details, the cover link and the (short-lived) stream link.
 */
object YtStream {
    const val PREFIX = "yt:"
    private const val LINK_LIFETIME_MS = 4 * 60 * 60 * 1000L          // YouTube links last about 6 hours

    fun isOnline(id: String?) = id != null && id.startsWith(PREFIX)
    fun videoIdOf(id: String) = id.removePrefix(PREFIX)

    private val tracks = ConcurrentHashMap<String, Track>()
    private val covers = ConcurrentHashMap<String, String>()
    private class Link(val url: String, val at: Long)
    private val links = ConcurrentHashMap<String, Link>()

    private val failed = java.util.Collections.synchronizedSet(HashSet<String>())
    private val locks = ConcurrentHashMap<String, Any>()

    /** True when the stream link is ready now (resolved and not stale). */
    fun hasLink(id: String): Boolean = links[id]?.let { System.currentTimeMillis() - it.at < LINK_LIFETIME_MS } == true

    /** Ready, or tried and failed: either way there is nothing more to wait for. */
    fun isSettled(id: String): Boolean = hasLink(id) || id in failed

    fun track(id: String): Track? = tracks[id]
    fun coverUrl(id: String): String? = covers[id]

    /** Makes (and remembers) the [Track] for a YouTube Music result. */
    fun register(t: YtMusicBrowse.Track): Track {
        val id = PREFIX + t.videoId
        val track = Track(
            id = id, uri = id, ref = "", title = t.title, artist = t.artist, album = t.album ?: "",
            durationSec = parseDuration(t.duration), playlists = emptyList(),
        )
        tracks[id] = track
        t.coverUrl?.let { covers[id] = it }
        return track
    }

    /** "3:41" or "1:02:03" to seconds; 0 when unknown (the player then learns it from the stream). */
    private fun parseDuration(text: String?): Double {
        if (text.isNullOrBlank()) return 0.0
        val parts = text.trim().split(':').mapNotNull { it.toIntOrNull() }
        if (parts.isEmpty() || parts.size > 3) return 0.0
        return parts.fold(0) { acc, n -> acc * 60 + n }.toDouble()
    }

    /** The stream link for a song id ("yt:..."), from memory or freshly resolved. Blocking: call off the main thread. */
    fun resolve(context: Context, id: String): String? = synchronized(locks.getOrPut(id) { Any() }) {
        val r = resolveLocked(context, id)
        if (r == null) failed.add(id) else failed.remove(id)
        r
    }

    private fun resolveLocked(context: Context, id: String): String? {
        val now = System.currentTimeMillis()
        links[id]?.let { if (now - it.at < LINK_LIFETIME_MS) return it.url }
        val vid = videoIdOf(id)
        // The quick way answers in well under a second; yt-dlp (slow, but thorough) is the safety net.
        val url = (if (id in slowOnly) null else fastLink(vid))
            ?: SongDownloader.getInstance(context.applicationContext).resolveStreamUrl(vid) ?: return null
        links[id] = Link(url, now)
        return url
    }

    private val slowOnly = java.util.Collections.synchronizedSet(HashSet<String>())

    /** The link did not play: forget it, and next time use the thorough way. */
    fun invalidate(id: String): Boolean {
        links.remove(id)
        return slowOnly.add(id)       // false when it already failed once the thorough way too
    }

    /** Resolves a song ahead of time so that it starts instantly. Blocking. */
    fun prefetch(context: Context, id: String) {
        if (isOnline(id)) resolve(context, id)
    }

    /** Asks YouTube's player endpoint, as its VR app does, for the audio link: one request, no external process. */
    private fun fastLink(videoId: String): String? = try {
        val body = org.json.JSONObject().apply {
            put("videoId", videoId)
            put("contentCheckOk", true); put("racyCheckOk", true)
            put("context", org.json.JSONObject().put("client", org.json.JSONObject().apply {
                put("clientName", "ANDROID_VR"); put("clientVersion", VR_VERSION)
                put("deviceMake", "Oculus"); put("deviceModel", "Quest 3")
                put("osName", "Android"); put("osVersion", "12L"); put("androidSdkVersion", 32)
                put("hl", "en"); put("gl", "US")
            }))
        }.toString()
        val conn = (URL("https://www.youtube.com/youtubei/v1/player?prettyPrint=false").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; doOutput = true; connectTimeout = 5000; readTimeout = 6000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("User-Agent", VR_AGENT)
            setRequestProperty("X-YouTube-Client-Name", "28"); setRequestProperty("X-YouTube-Client-Version", VR_VERSION)
        }
        conn.outputStream.use { it.write(body.toByteArray()) }
        if (conn.responseCode != 200) null else {
            val root = org.json.JSONObject(conn.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8))
            if (root.optJSONObject("playabilityStatus")?.optString("status") != "OK") null else {
                val formats = root.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats")
                var best: String? = null; var bestRate = -1
                for (i in 0 until (formats?.length() ?: 0)) {
                    val f = formats!!.getJSONObject(i)
                    val url = f.optString("url")
                    if (url.isEmpty() || !f.optString("mimeType").startsWith("audio/mp4")) continue     // m4a only: plays everywhere
                    val rate = f.optInt("bitrate")
                    if (rate > bestRate) { bestRate = rate; best = url }
                }
                best
            }
        }
    } catch (e: Exception) { null }

    private const val VR_VERSION = "1.60.19"
    private const val VR_AGENT = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"

    /** Upgrades low-resolution Googleusercontent / YouTube Music thumbnail URLs (e.g. w120-h120) for Now Playing. */
    private fun highResCoverUrl(url: String): String {
        if (!url.contains("googleusercontent.com") && !url.contains("ggpht.com")) return url
        val resizedW = Regex("""=w\d+-h\d+""").replace(url, "=w1080-h1080")
        return if (resizedW != url) resizedW else Regex("""=s\d+""").replace(url, "=s1080")
    }

    /** The cover as JPEG bytes (at most 1080 px), fetched from the network. Blocking. */
    fun loadCover(id: String): ByteArray? {
        val rawLink = covers[id] ?: return null
        val link = highResCoverUrl(rawLink)
        return try {
            val conn = (URL(link).openConnection() as HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 8000 }
            val raw = conn.inputStream.use { it.readBytes() }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 1080 && bounds.outHeight / (sample * 2) >= 1080) sample *= 2
            val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
            out.toByteArray()
        } catch (e: Exception) { null }
    }

    /** YouTube Music's radio for [seed] (what "similar songs" shows). Empty when none were found. Call from a coroutine. */
    suspend fun fetchSimilar(context: Context, seed: Track): List<YtMusicBrowse.Track> {
        val vid = YtSync.videoIdFor(seed)
            ?: (Ytm.findSong(context, seed.title, seed.artist) ?: return emptyList()).videoId
        return Ytm.radio(context, vid).filter { it.videoId != vid }
    }

    /** Plays [seed] first, then [similar] after it; [from] >= 0 starts at that similar song instead of the seed. */
    fun playSimilar(seed: Track, similar: List<YtMusicBrowse.Track>, from: Int = -1) {
        val ids = (listOf(seed.id) + similar.map { register(it).id }).distinct()
        val start = if (from in similar.indices) PREFIX + similar[from].videoId else seed.id
        PlayerController.play(ids, start)
    }

    /** "Add to Queue" for a YouTube Music result: it plays right after the current song. */
    fun addNext(t: YtMusicBrowse.Track): Boolean = PlayerController.addNext(register(t).id)

    /** Plays [list] (YouTube Music results) from [index]; the rest of the list becomes the queue. */
    fun play(list: List<YtMusicBrowse.Track>, index: Int) {
        val ids = list.map { register(it).id }
        val start = ids.getOrNull(index) ?: return
        PlayerController.playOnline(ids.distinct(), start)
    }
}
