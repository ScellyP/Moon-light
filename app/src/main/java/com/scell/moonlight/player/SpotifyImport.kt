package com.scell.moonlight.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scell.moonlight.SongNames
import com.scell.moonlight.YtMusicBrowse
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Brings a Spotify playlist (or album) into the app. Spotify's own player cannot be used here, so this only reads the
 * list of songs: the public embed page of a shared playlist lists its songs (names and artists, the first ~100 of
 * them) without any login. Each song is then looked up on YouTube Music and the matches are downloaded into a
 * playlist of the same name, like any other download. The playlist must be public (shared by link).
 */
object SpotifyImport {
    class Item(val title: String, val artist: String)

    var title by mutableStateOf("")
        private set
    var items by mutableStateOf<List<Item>>(emptyList())
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
        private set
    var matched by mutableIntStateOf(0)
        private set

    private val main = Handler(Looper.getMainLooper())
    private val linkPattern = Regex("""open\.spotify\.com/(?:intl-[a-z-]+/)?(playlist|album)/([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)
    private val uriPattern = Regex("""spotify:(playlist|album):([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)

    fun reset() { if (!busy) { title = ""; items = emptyList(); message = ""; matched = 0 } }

    /** Reads the songs of the playlist behind [link]. */
    fun load(link: String) {
        if (busy) return
        val m = linkPattern.find(link) ?: uriPattern.find(link)
        if (m == null) { message = "That is not a Spotify playlist or album link."; return }
        val kind = m.groupValues[1].lowercase(); val id = m.groupValues[2]
        busy = true; message = "Reading the playlist..."; items = emptyList(); title = ""
        Thread {
            var found: Pair<String, List<Item>>? = null
            var error = ""
            try { found = fetch(kind, id) } catch (e: Exception) { error = "Could not read it. Is the playlist public, and are you online?" }
            main.post {
                busy = false
                val f = found
                if (f == null || f.second.isEmpty()) message = error.ifEmpty { "No songs found in that link." }
                else { title = f.first; items = f.second; message = "${f.second.size} songs. Spotify shares about 100 at most." }
            }
        }.start()
    }

    private fun fetch(kind: String, id: String): Pair<String, List<Item>>? {
        val conn = URL("https://open.spotify.com/embed/$kind/$id").openConnection() as HttpURLConnection
        conn.connectTimeout = 15000; conn.readTimeout = 20000
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
        conn.setRequestProperty("Accept-Language", "en")
        val html = conn.inputStream.bufferedReader().use { it.readText() }
        val data = Regex("""<script id="__NEXT_DATA__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL).find(html)?.groupValues?.get(1)
            ?: return null
        val root = JSONObject(data)
        val entity = findEntity(root) ?: return null
        val list = entity.optJSONArray("trackList") ?: return null
        val name = entity.optString("name").ifEmpty { entity.optString("title") }.ifEmpty { "Spotify playlist" }
        val out = ArrayList<Item>()
        for (i in 0 until list.length()) {
            val t = list.optJSONObject(i) ?: continue
            val title = t.optString("title").ifEmpty { t.optString("name") }
            if (title.isBlank()) continue
            val artist = t.optString("subtitle").replace(' ', ' ').trim()
            out.add(Item(title.trim(), artist))
        }
        return name to out
    }

    /** The object that holds "trackList", wherever it sits in the page data. */
    private fun findEntity(node: Any?): JSONObject? {
        when (node) {
            is JSONObject -> {
                if (node.optJSONArray("trackList") != null) return node
                val keys = node.keys()
                while (keys.hasNext()) findEntity(node.opt(keys.next()))?.let { return it }
            }
            is JSONArray -> for (i in 0 until node.length()) findEntity(node.opt(i))?.let { return it }
        }
        return null
    }

    /** Looks every song up on YouTube Music, then downloads the matches into a playlist named like the Spotify one. */
    fun importAll(context: Context, library: List<Track>) {
        if (busy || items.isEmpty()) return
        val app = context.applicationContext
        val name = SongNames.cleanFolder(title).ifEmpty { "Spotify" }
        val snapshot = items
        busy = true; matched = 0; message = "Matching songs on YouTube Music..."
        Thread {
            val found = ArrayList<YtMusicBrowse.Track>()
            var missing = 0
            var have = 0
            for ((i, it) in snapshot.withIndex()) {
                // Already on the phone (same name and artist): not downloaded a second time.
                val owned = SongSimilarity.find(it.artist + " " + it.title, library, 1, 0.95).isNotEmpty() ||
                    SongSimilarity.find(it.title, library, 1, 0.95).firstOrNull { m -> m.track.artist.isBlank() || it.artist.contains(m.track.artist.substringBefore(';').trim(), true) } != null
                if (owned) { have++; main.post { message = "Matching songs on YouTube Music... ${i + 1} of ${snapshot.size}" }; continue }
                val hit = try { runBlocking { Ytm.findSong(app, it.title, it.artist) } } catch (e: Exception) { null }
                if (hit != null && found.none { f -> f.videoId == hit.videoId }) found.add(hit) else if (hit == null) missing++
                main.post { matched = found.size; message = "Matching songs on YouTube Music... ${i + 1} of ${snapshot.size}" }
            }
            val started = found.isNotEmpty() && Ytm.download(app, found, name)
            main.post {
                busy = false
                message = when {
                    found.isEmpty() && have > 0 -> "All $have songs are already on your phone."
                    found.isEmpty() -> "None of the songs could be matched."
                    !started -> "Could not start the download."
                    else -> "Downloading ${found.size} songs into \"$name\"" + (if (missing > 0) " ($missing not found)" else "") + (if (have > 0) ", $have already here." else ".")
                }
            }
        }.start()
    }
}
