package com.scell.moonlight.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scell.moonlight.PodcastManager
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Podcasts on the native side: the classic [PodcastManager] does the work (following channels, looking for new
 * videos, downloading episodes as mp3); this object shows its state to Compose and plays episodes.
 *
 * Listened episodes are hidden. Each channel has a stack of listened video ids (newest on top, at most [STACK_LIMIT]):
 * an episode that was played to its end is pushed on it, and when the stack is full the oldest entries fall off the
 * bottom. A channel shows at most the number set in Settings (3 to start with, 10 at most) of episodes at a time: the newest ones that are not on its stack.
 */
object PodcastHub {
    const val MAX_CHANNELS = 10
    private const val STACK_LIMIT = 60

    class Episode(
        val videoId: String, val title: String, val published: Long, val state: String,
        val path: String, val positionSec: Int, val durationSec: Int, val message: String,
    )

    class Channel(
        val id: String, val name: String, val notify: Boolean, val auto: Boolean, val wifi: Boolean,
        val keep: Int, val downloaded: Int, val bytes: Long, val shown: List<Episode>, val hidden: Int, val speed: Double = 1.0,
        /** When the channel's newest video came out (ms; 0 = unknown). The channel list is sorted by it. */
        val latest: Long = 0L,
    )

    var channels by mutableStateOf<List<Channel>>(emptyList())
        private set
    /** An episode that was just played to its end: the app asks whether to delete its file. */
    class Ended(val channelId: String, val videoId: String, val title: String)
    var ended by mutableStateOf<Ended?>(null)
        private set
    fun answerEnded(delete: Boolean) {
        val e = ended ?: return
        ended = null
        if (delete) Thread { try { manager().deleteEpisode(e.channelId, e.videoId) } catch (_: Exception) {}; main.post { refresh() } }.start()
    }

    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
        private set

    private var app: Context? = null
    private val main = Handler(Looper.getMainLooper())
    private val byPath = ConcurrentHashMap<String, Pair<String, Episode>>()      // episode file -> (channel name, episode)
    private val finished = java.util.Collections.synchronizedSet(HashSet<String>())

    private fun manager(): PodcastManager = PodcastManager.get(app!!)
    private fun prefs() = app!!.getSharedPreferences("podcast_listened", Context.MODE_PRIVATE)

    fun init(context: Context) {
        if (app != null) return
        app = context.applicationContext
        manager().pageEvents = { _, _ -> main.post { refresh() } }
        refresh()
    }

    // ---- listened stack ---------------------------------------------------------------------------

    private fun stackOf(channelId: String): List<String> =
        (prefs().getString("L_$channelId", "") ?: "").split('\n').filter { it.isNotEmpty() }

    /** Pushes a listened episode on the channel's stack; the oldest entries beyond the limit are dropped. */
    fun markListened(channelId: String, videoId: String) {
        val st = stackOf(channelId).filter { it != videoId } + videoId
        prefs().edit().putString("L_$channelId", st.takeLast(STACK_LIMIT).joinToString("\n")).apply()
        refresh()
    }

    // ---- state ------------------------------------------------------------------------------------

    fun refresh() {
        val ctx = app ?: return
        val playing = PlayerController.state.currentTrack?.id
        Thread {
            val json = try { manager().listJson() } catch (e: Exception) { "" }
            val list = try { parse(json) } catch (e: Exception) { emptyList() }
            sweepListened(json, playing)
            main.post { channels = list }
        }.start()
    }

    /**
     * A listened episode that is still downloaded is deleted (it left the list, so the file would only take room).
     * The one playing right now is left until playback has moved on; the next refresh deletes it.
     */
    private fun sweepListened(json: String, playing: String?) {
        try {
            val root = JSONObject(json).optJSONArray("channels") ?: return
            for (i in 0 until root.length()) {
                val c = root.optJSONObject(i) ?: continue
                val id = c.optString("id")
                val listened = stackOf(id).toSet()
                if (listened.isEmpty()) continue
                val eps = c.optJSONArray("eps") ?: continue
                for (k in 0 until eps.length()) {
                    val e = eps.optJSONObject(k) ?: continue
                    if (e.optString("s") != "done" || e.optString("v") !in listened || e.optString("v") in held) continue
                    if (e.optString("path") == playing) continue
                    manager().deleteEpisode(id, e.optString("v"))
                }
            }
        } catch (e: Exception) { /* the next refresh tries again */ }
    }

    private fun parse(json: String): List<Channel> {
        val root = JSONObject(json).optJSONArray("channels") ?: return emptyList()
        val out = ArrayList<Channel>()
        for (i in 0 until root.length()) {
            val c = root.optJSONObject(i) ?: continue
            val id = c.optString("id")
            val listened = stackOf(id).toSet()
            val eps = c.optJSONArray("eps")
            val all = ArrayList<Episode>()
            if (eps != null) for (k in 0 until eps.length()) {
                val e = eps.optJSONObject(k) ?: continue
                all.add(
                    Episode(
                        e.optString("v"), e.optString("t"), e.optLong("p"), e.optString("s"), e.optString("path"),
                        e.optInt("pos", 0), e.optInt("d", 0), e.optString("m"),
                    ).also { ep -> if (ep.path.isNotEmpty()) trackFor(c.optString("name"), ep) },
                )
            }
            val unheard = all.filter { it.videoId !in listened }.sortedByDescending { it.published }
            out.add(
                Channel(
                    id, c.optString("name"), c.optBoolean("notify"), c.optBoolean("auto"), c.optBoolean("wifi", true),
                    c.optInt("keep", 0), c.optInt("downloaded", 0), c.optLong("bytes", 0L), unheard.take(AppSettings.podcastShown), all.size - unheard.size, c.optDouble("speed", 1.0),
                    all.maxOfOrNull { it.published } ?: 0L,
                ),
            )
        }
        // The channel with the newest video comes first (a stable sort: channels with no dates keep their own order).
        return out.sortedByDescending { it.latest }
    }

    // ---- actions ----------------------------------------------------------------------------------

    fun add(input: String) {
        if (busy || input.isBlank()) return
        if (channels.size >= MAX_CHANNELS) { message = "You can follow up to $MAX_CHANNELS channels. Remove one first."; return }
        manager().setEnabled(true)
        busy = true; message = "Adding the channel..."
        Thread {
            val err = try { manager().addChannel(input) } catch (e: Exception) { "Could not add that channel." }
            main.post { busy = false; message = err ?: "Channel added."; refresh() }
        }.start()
    }

    fun checkNow() {
        if (busy) return
        manager().setEnabled(true)
        busy = true; message = "Looking for new episodes..."
        Thread {
            val n = try { manager().checkAll() } catch (e: Exception) { -1 }
            main.post {
                busy = false
                message = when { n < 0 -> "The check failed. Try again later."; n == 0 -> "No new episodes."; n == 1 -> "1 new episode."; else -> "$n new episodes." }
                refresh()
            }
        }.start()
    }

    fun remove(channelId: String) { Thread { manager().removeChannel(channelId); main.post { refresh() } }.start() }
    /** Swiped away: the download (if any) is deleted and the episode counts as listened, so it is hidden. */
    /** Swipe: hidden at once; the download (if any) is deleted after the 5 seconds in which it can be undone. */
    fun dismissEpisode(channelId: String, ep: Episode) = markListenedUndoable(channelId, ep.videoId)

    // ---- undo (5 seconds) ----------------------------------------------------------------------------

    const val UNDO_MS = 5000L
    class Undo(val channelId: String, val videoId: String)
    /** The last "marked as listened" by hand, while it can still be taken back. */
    var undo by mutableStateOf<Undo?>(null)
        private set
    private val held = java.util.Collections.synchronizedSet(HashSet<String>())      // episodes whose download must survive the undo window
    private var undoExpire: Runnable? = null

    /** Marks an episode listened with a 5 second window to take it back (a swipe or the check button). */
    fun markListenedUndoable(channelId: String, videoId: String) {
        commitUndo()
        held.add(videoId)
        markListened(channelId, videoId)
        val u = Undo(channelId, videoId)
        undo = u
        val r = Runnable { if (undo === u) commitUndo() }
        undoExpire = r
        main.postDelayed(r, UNDO_MS)
    }

    /** The window is over (or another episode was marked): the change stays, and the sweep may delete the download. */
    private fun commitUndo() {
        val u = undo ?: return
        undoExpire?.let { main.removeCallbacks(it) }
        undoExpire = null
        undo = null
        held.remove(u.videoId)
        refresh()
    }

    /** UNDO: the episode comes back to the list, download and all. */
    fun undoListened() {
        val u = undo ?: return
        undoExpire?.let { main.removeCallbacks(it) }
        undoExpire = null
        undo = null
        val st = stackOf(u.channelId).filter { it != u.videoId }
        prefs().edit().putString("L_${u.channelId}", st.joinToString("\n")).apply()
        held.remove(u.videoId)
        refresh()
    }

    fun download(channelId: String, videoId: String) { Thread { manager().download(channelId, videoId); main.post { refresh() } }.start() }
    fun setAuto(channelId: String, on: Boolean) { Thread { manager().setAutoDownload(channelId, on); main.post { refresh() } }.start() }
    fun setWifi(channelId: String, on: Boolean) { Thread { manager().setWifiOnly(channelId, on); main.post { refresh() } }.start() }
    fun setKeep(channelId: String, count: Int) { Thread { manager().setKeep(channelId, count); main.post { refresh() } }.start() }
    fun deleteDownloads(channelId: String) { Thread { manager().deleteAllDownloads(channelId); main.post { refresh() } }.start() }
    fun setSpeed(channelId: String, speed: Double) {
        Thread {
            manager().setSpeed(channelId, speed)
            // Read the list again first, so the speed the player looks up is the new one.
            val list = try { parse(manager().listJson()) } catch (e: Exception) { null }
            main.post { if (list != null) channels = list; PlayerController.refreshSpeed() }
        }.start()
    }

    /** The playback speed chosen for the channel an episode belongs to; 1 for everything else. */
    fun speedFor(trackId: String?): Float {
        val name = trackId?.let { byPath[it]?.first } ?: return 1f
        return (channels.firstOrNull { it.name == name }?.speed ?: 1.0).toFloat().coerceIn(0.5f, 3f)
    }

    fun setNotify(channelId: String, on: Boolean) { Thread { manager().setNotify(channelId, on); main.post { refresh() } }.start() }

    /** Plays a downloaded episode, from where it was left. */
    fun play(channelName: String, ep: Episode) {
        val t = trackFor(channelName, ep)
        PlayerController.playFrom(listOf(t.id), t.id, ep.positionSec * 1000L)
    }

    private fun trackFor(channelName: String, ep: Episode) = Track(
        id = ep.path, uri = "file://" + ep.path, ref = "", title = ep.title, artist = channelName, album = "Podcast",
        durationSec = ep.durationSec.toDouble(), playlists = emptyList(),
    ).also { tracks[it.id] = it; byPath[ep.path] = channelName to ep }

    private val tracks = ConcurrentHashMap<String, Track>()

    const val IMAGE_PREFIX = "pcimg:"

    // Pictures are fetched one at a time by the manager, so a late one may miss the wait below. Such a picture gets a
    // new id (a higher retry number) a few seconds later, which makes its cover load again; a few tries at most.
    private val retries = androidx.compose.runtime.mutableStateMapOf<String, Int>()

    /** The id a cover composable loads for a channel icon ("c:<channel>") or an episode thumbnail ("v:<video>"). */
    fun imageId(key: String) = IMAGE_PREFIX + (retries[key] ?: 0) + ":" + key

    /** The picture bytes for [imageId]. The manager fetches it the first time, so this waits for it (call off the main thread). */
    fun imageBytes(id: String): ByteArray? {
        val rest = id.removePrefix(IMAGE_PREFIX)
        val key = rest.substringAfter(':')
        val tries = rest.substringBefore(':').toIntOrNull() ?: 0
        val m = app?.let { manager() } ?: return null
        repeat(40) {
            val uri = try { m.imageDataUri(key) } catch (e: Exception) { "" }
            if (uri.startsWith("data:")) return try { android.util.Base64.decode(uri.substringAfter(','), android.util.Base64.DEFAULT) } catch (e: Exception) { null }
            Thread.sleep(500)
        }
        if (tries < 3) main.postDelayed({ retries[key] = tries + 1 }, 2000)
        return null
    }

    /** The episode behind a track id (its file path), or null when it is not a podcast episode. */
    fun track(id: String): Track? = tracks[id]
    fun isEpisode(id: String?) = id != null && id.startsWith(PodcastManager.PODCAST_DIR)
    fun videoIdOf(id: String): String? = byPath[id]?.second?.videoId?.ifEmpty { null }

    /** Called every few seconds while a track plays: saves the place in an episode and notices that it was finished. */
    fun progress(id: String, positionMs: Long, durationMs: Long) {
        if (!isEpisode(id) || app == null) return
        val pos = (positionMs / 1000).toInt(); val dur = (durationMs / 1000).toInt()
        Thread { try { manager().saveProgress(id, pos, dur) } catch (e: Exception) { /* next time */ } }.start()
        if (durationMs > 0 && positionMs >= durationMs - 5000) finish(id)
    }

    /** The episode was played to its end: it is hidden from now on. */
    fun finish(id: String) {
        if (!isEpisode(id) || app == null || !finished.add(id)) return
        main.postDelayed({ refresh() }, 15000)    // once playback has moved on, the finished download is deleted
        val ep = byPath[id]?.second
        Thread {
            try { manager().markFinished(id) } catch (e: Exception) { /* the stack below still hides it */ }
            main.post {
                // Find the channel by the episode's video id.
                if (ep != null) {
                    val chan = ownerOf(ep.videoId)
                    if (chan != null) {
                        markListened(chan, ep.videoId)
                        // Asked only for a downloaded episode, and not when "keep the latest N" looks after the space.
                        val keep = channels.firstOrNull { it.id == chan }?.keep ?: 0
                        if (ended == null && keep == 0 && ep.path.isNotBlank()) ended = Ended(chan, ep.videoId, ep.title)
                    }
                }
            }
        }.start()
    }

    private fun ownerOf(videoId: String): String? {
        val json = try { JSONObject(manager().listJson()).optJSONArray("channels") } catch (e: Exception) { null } ?: return null
        for (i in 0 until json.length()) {
            val c = json.optJSONObject(i) ?: continue
            val eps = c.optJSONArray("eps") ?: continue
            for (k in 0 until eps.length()) if (eps.optJSONObject(k)?.optString("v") == videoId) return c.optString("id")
        }
        return null
    }

    /** Playing again after "finished": it may be listened to anew, and counts as finished again at its end. */
    fun played(id: String) { finished.remove(id) }
}
