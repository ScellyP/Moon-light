package com.scell.moonlight.player

import android.content.Context
import com.scell.moonlight.Id3Tag
import com.scell.moonlight.YtMusicAuth
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Optional: tells YouTube Music what is played and liked here, so its history and recommendations follow the
 * listening done in this app. Off unless the Settings switch is on and the YouTube sign-in is present.
 * Everything runs in the background and silently gives up on any error.
 */
object YtSync {
    private const val BASE = "https://music.youtube.com/youtubei/v1"
    private val CLIENT: String
        get() = "\"client\":{\"clientName\":\"WEB_REMIX\",\"clientVersion\":\"" + com.scell.moonlight.YtMusicBrowse.remixVersion + "\",\"hl\":\"en\",\"gl\":\"US\"}"

    private var appContext: Context? = null
    private val worker = Executors.newSingleThreadExecutor()
    private val idOfFile = ConcurrentHashMap<String, String>()      // song path -> video id ("" = has none)
    private val idPattern = Regex("""(?:[?&]v=|youtu\.be/|/shorts/)([A-Za-z0-9_-]{11})""")

    fun init(context: Context) { appContext = context.applicationContext }

    private fun enabled() = AppSettings.syncYtm && appContext != null

    /** The YouTube video a song came from (streamed id, or the link inside a downloaded file's tags); null if unknown. */
    fun videoIdFor(track: Track): String? {
        if (YtStream.isOnline(track.id)) return YtStream.videoIdOf(track.id)
        val cached = idOfFile[track.id]
        if (cached != null) return cached.ifEmpty { null }
        val found = try {
            Id3Tag.readSourceUrl(File(track.id))?.let { idPattern.find(it)?.groupValues?.get(1) }
        } catch (e: Exception) { null }
        idOfFile[track.id] = found ?: ""
        return found
    }

    /** A song started: it goes into the YouTube Music history. */
    fun played(track: Track) {
        if (!enabled()) return
        worker.execute {
            try {
                val vid = videoIdFor(track) ?: return@execute
                val auth = auth() ?: return@execute
                val player = post("$BASE/player?prettyPrint=false", """{"context":{$CLIENT},"videoId":"$vid","contentCheckOk":true,"racyCheckOk":true}""", auth)
                val base = JSONObject(player).optJSONObject("playbackTracking")?.optJSONObject("videostatsPlaybackUrl")?.optString("baseUrl")
                if (base.isNullOrEmpty()) return@execute
                val cpn = (1..16).map { "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".random() }.joinToString("")
                get("$base&ver=2&c=WEB_REMIX&cpn=$cpn&cmt=0&el=detailpage&st=0&et=0", auth)
            } catch (e: Exception) { /* history is a nicety: never bother the player */ }
        }
    }

    /** A song was liked or un-liked in this app: the same on YouTube Music. */
    fun liked(track: Track, nowLiked: Boolean) {
        if (!enabled()) return
        worker.execute {
            try {
                val vid = videoIdFor(track) ?: return@execute
                val auth = auth() ?: return@execute
                post("$BASE/like/${if (nowLiked) "like" else "removelike"}?prettyPrint=false",
                    """{"context":{$CLIENT},"target":{"videoId":"$vid"}}""", auth)
            } catch (e: Exception) { /* nothing to do */ }
        }
    }

    private fun auth(): Map<String, String>? =
        (YtMusicAuth.buildHeaders(appContext!!.filesDir) as? YtMusicAuth.Result.Success)?.headers

    private fun open(url: String, method: String, auth: Map<String, String>): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method; connectTimeout = 10000; readTimeout = 10000
            auth.forEach { (k, v) -> setRequestProperty(k, v) }
        }

    private fun post(url: String, body: String, auth: Map<String, String>): String {
        val c = open(url, "POST", auth).apply { doOutput = true }
        try {
            c.outputStream.use { it.write(body.toByteArray()) }
            if (c.responseCode != 200) return ""
            return c.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
        } finally { c.disconnect() }
    }

    private fun get(url: String, auth: Map<String, String>) {
        val c = open(url, "GET", auth.filterKeys { it != "Content-Type" })
        try { c.responseCode } finally { c.disconnect() }
    }
}
