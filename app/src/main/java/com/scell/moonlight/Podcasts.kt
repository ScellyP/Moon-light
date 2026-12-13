package com.scell.moonlight

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Podcasts: YouTube channels that behave like podcast shows (page: podcasts.js; the "Podcast channels" section on Home).
 * It is a feature the person switches on in Settings (Podcast channels, off by default): see [PodcastManager.enabled].
 *
 * You add a channel (link, @name or channel id). From then on it is checked for new videos through YouTube's free
 * channel feed (see [PodcastFeed]; the "long videos only" feed keeps Shorts out):
 *   - about every 30 minutes while the app is closed, by [PodcastJobService] (Android's JobScheduler: it runs when
 *     Android allows, so "about" can be an hour on a phone in battery-saving), and when the app opens or "Check now"
 *     is pressed;
 *   - a new video is listed in the channel's page ("New"). With the channel's "Notify me" switch on, a notification with a
 *     Download button is shown too. With its "Download new videos automatically" switch on (off by default) the video is
 *     downloaded by itself, on Wi-Fi only unless the channel's Wi-Fi switch is turned off; one that was skipped on mobile
 *     data is tried again at the next check (3 per check at most);
 *   - Download saves the video as an mp3 (like the Download tab, with a bigger size limit and a smaller mp3) into
 *     Moonlight/Podcasts/<channel>/. That folder is not part of the music library: episodes show up only in their
 *     channel's page.
 * Adding a channel does not list its old videos as new: what is there at that moment counts as already seen, and the
 * latest three are listed so they can be downloaded by hand.
 *
 * Everything is kept in one SharedPreferences entry ("podcasts"): { channels: [ { id, name, icon, notify, added,
 * checked, auto, wifi, keep, speed, seen: [video ids], eps: [ { v: video id, t: title, p: published ms, s: state, n: tries,
 * m: message, path, d: length in seconds, pos: resume position, f: finished, w: waiting for Wi-Fi } ] } ] }. Episode states: idle (listed, not downloaded), new (found by a check), queued, downloading,
 * done, failed. Downloads run one at a time, through [SongDownloader.stageNative] / [SongDownloader.placePodcastNative].
 * Channel icons and thumbnails are fetched here (the page may not load pictures from the web) and kept as small
 * jpg files; [PodcastManager.imageDataUri] hands them to the page.
 *
 * Written without being run on a device: test it there.
 */
class PodcastManager private constructor(private val app: Context) {

    companion object {
        @Volatile private var instance: PodcastManager? = null

        fun get(context: Context): PodcastManager =
            instance ?: synchronized(this) {
                instance ?: PodcastManager(context.applicationContext).also { instance = it }
            }

        const val JOB_ID = 7201
        const val CHANNEL_ID = "podcasts"
        const val ACTION_DOWNLOAD = "com.scell.moonlight.PODCAST_DOWNLOAD"
        const val EXTRA_CHANNEL = "channel"
        const val EXTRA_VIDEO = "video"

        /** Where downloaded episodes live: one folder per channel. Not scanned by the music library. */
        const val PODCAST_DIR = "/storage/emulated/0/Moonlight/Podcasts"

        private const val PERIOD_MS = 30L * 60 * 1000
        private const val FLEX_MS = 10L * 60 * 1000
        private const val MAX_EPISODES = 30
        private const val MAX_SEEN = 150
        private const val SEED_EPISODES = 10
        private const val IMAGE_RETRY_MS = 10L * 60 * 1000
        private const val MAX_AUTO_PER_CHECK = 3
        private const val MAX_LENGTH_FETCH = 4
        private const val MAX_LENGTH_TRIES = 3
        private const val JOB_TIMEOUT_MIN = 240L
        private const val NOTIF_BASE = 20000
        private const val NOTIF_SPAN = 20000
        private const val UA = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/120.0.0.0 Mobile Safari/537.36"
    }

    private val prefs = app.getSharedPreferences("podcasts", Context.MODE_PRIVATE)
    private val lock = Any()
    private val worker = Executors.newSingleThreadExecutor()
    private val activeIds = java.util.Collections.synchronizedSet(HashSet<String>())
    private val pending = AtomicInteger(0)
    private val imageDir: File by lazy { File(app.filesDir, "podcast-img").also { it.mkdirs() } }
    private val imageWorker = Executors.newSingleThreadExecutor()
    private val fetchingImages = java.util.Collections.synchronizedSet(HashSet<String>())
    private val imageFailedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** The page hears about changes through this: (function name on window, its arguments). Set by MainActivity. */
    @Volatile var pageEvents: ((String, String) -> Unit)? = null

    // ---------------------------------------------------------------- stored data

    private fun load(): JSONObject =
        try { JSONObject(prefs.getString("data", null) ?: "{}") } catch (e: Exception) { JSONObject() }

    private fun save(root: JSONObject) {
        prefs.edit().putString("data", root.toString()).apply()
    }

    private fun channelsOf(root: JSONObject): JSONArray =
        root.optJSONArray("channels") ?: JSONArray().also { root.put("channels", it) }

    private fun findChannel(root: JSONObject, id: String): JSONObject? {
        val list = channelsOf(root)
        for (i in 0 until list.length()) {
            val c = list.optJSONObject(i) ?: continue
            if (c.optString("id") == id) return c
        }
        return null
    }

    private fun findEpisode(channel: JSONObject, videoId: String): JSONObject? {
        val list = channel.optJSONArray("eps") ?: return null
        for (i in 0 until list.length()) {
            val e = list.optJSONObject(i) ?: continue
            if (e.optString("v") == videoId) return e
        }
        return null
    }

    private fun episode(entry: PodcastFeed.Entry, state: String): JSONObject =
        JSONObject().put("v", entry.videoId).put("t", entry.title).put("p", entry.publishedMs).put("s", state)

    /** Newest first, only the latest [MAX_EPISODES]. */
    private fun trimEpisodes(channel: JSONObject) {
        val list = channel.optJSONArray("eps") ?: return
        val all = ArrayList<JSONObject>()
        for (i in 0 until list.length()) list.optJSONObject(i)?.let { all.add(it) }
        all.sortByDescending { it.optLong("p") }
        val out = JSONArray()
        all.take(MAX_EPISODES).forEach { out.put(it) }
        channel.put("eps", out)
    }

    private fun trimSeen(channel: JSONObject, seen: LinkedHashSet<String>) {
        val keep = seen.toList().takeLast(MAX_SEEN)
        val out = JSONArray()
        keep.forEach { out.put(it) }
        channel.put("seen", out)
    }

    /** Podcasts is a feature switched on in Settings; off by default. While off nothing is checked or scheduled. */
    fun enabled(): Boolean = prefs.getBoolean("enabled", false)

    fun setEnabled(on: Boolean) {
        prefs.edit().putBoolean("enabled", on).apply()
        ensureScheduled()
    }

    fun channelCount(): Int = synchronized(lock) { channelsOf(load()).length() }

    private fun folderFor(channelName: String): String = SongNames.cleanFolder(channelName).ifEmpty { "Channel" }

    /** What the page shows: the channels and their episodes (the list of seen ids stays here). */
    fun listJson(): String = synchronized(lock) {
        val root = load()
        var dirty = false
        val channels = JSONArray()
        val list = channelsOf(root)
        for (i in 0 until list.length()) {
            val c = list.optJSONObject(i) ?: continue
            val eps = c.optJSONArray("eps") ?: JSONArray()
            for (k in 0 until eps.length()) {
                val e = eps.optJSONObject(k) ?: continue
                // A downloaded episode whose file was deleted outside the app is simply available again.
                if (e.optString("s") == "done" && !File(e.optString("path")).isFile) {
                    e.put("s", "idle").remove("path")
                    dirty = true
                }
            }
            var bytes = 0L
            var downloaded = 0
            for (k in 0 until eps.length()) {
                val e = eps.optJSONObject(k) ?: continue
                if (e.optString("s") == "done") {
                    downloaded++
                    bytes += File(e.optString("path")).length()
                }
            }
            channels.put(
                JSONObject()
                    .put("id", c.optString("id"))
                    .put("name", c.optString("name"))
                    .put("notify", c.optBoolean("notify", false))
                    .put("auto", c.optBoolean("auto", false))
                    .put("wifi", c.optBoolean("wifi", true))
                    .put("keep", c.optInt("keep", 0))
                    .put("speed", c.optDouble("speed", 1.0))
                    .put("bytes", bytes)
                    .put("downloaded", downloaded)
                    .put("checked", c.optLong("checked", 0L))
                    .put("eps", eps)
            )
        }
        if (dirty) save(root)
        JSONObject().put("channels", channels).toString()
    }

    /** Portable channel snapshot for LAN sync (no local file paths). */
    fun exportForSync(): JSONArray = synchronized(lock) {
        val root = load()
        val list = channelsOf(root)
        val out = JSONArray()
        for (i in 0 until list.length()) {
            val c = list.optJSONObject(i) ?: continue
            val progress = JSONArray()
            val eps = c.optJSONArray("eps") ?: JSONArray()
            for (k in 0 until eps.length()) {
                val e = eps.optJSONObject(k) ?: continue
                val pos = e.optInt("pos", 0)
                val fin = e.optBoolean("f", false)
                if (pos > 0 || fin) {
                    progress.put(
                        JSONObject()
                            .put("videoId", e.optString("v"))
                            .put("positionSec", pos)
                            .put("finished", fin)
                            .put("updatedAtMs", c.optLong("checked", 0L)),
                    )
                }
            }
            out.put(
                JSONObject()
                    .put("id", c.optString("id"))
                    .put("name", c.optString("name"))
                    .put("auto", c.optBoolean("auto", false))
                    .put("wifiOnly", c.optBoolean("wifi", true))
                    .put("keep", c.optInt("keep", 0))
                    .put("speed", c.optDouble("speed", 1.0))
                    .put("seen", c.optJSONArray("seen") ?: JSONArray())
                    .put("listened", c.optJSONArray("listened") ?: JSONArray())
                    .put("progress", progress),
            )
        }
        out
    }

    /** Merges synced channel metadata, seen/listened stacks, and episode progress without touching local paths. */
    fun mergeFromSync(incoming: JSONArray) {
        var addedAny = false
        synchronized(lock) {
            val root = load()
            val list = channelsOf(root)
            for (i in 0 until incoming.length()) {
                val inc = incoming.optJSONObject(i) ?: continue
                val id = inc.optString("id")
                if (id.isBlank()) continue
                val existing = findChannel(root, id)
                val incSeen = inc.optJSONArray("seen") ?: JSONArray()
                val incListened = inc.optJSONArray("listened") ?: JSONArray()
                val incProgress = inc.optJSONArray("progress") ?: JSONArray()
                if (existing == null) {
                    val eps = JSONArray()
                    for (k in 0 until incProgress.length()) {
                        val p = incProgress.optJSONObject(k) ?: continue
                        val vid = p.optString("videoId")
                        if (vid.isBlank()) continue
                        eps.put(
                            JSONObject()
                                .put("v", vid)
                                .put("t", vid)
                                .put("p", 0L)
                                .put("s", "idle")
                                .put("pos", p.optInt("positionSec", 0))
                                .put("f", p.optBoolean("finished", false)),
                        )
                    }
                    val ch = JSONObject()
                        .put("id", id)
                        .put("name", inc.optString("name", id))
                        .put("icon", "")
                        .put("notify", false)
                        .put("auto", inc.optBoolean("auto", false))
                        .put("wifi", inc.optBoolean("wifiOnly", true))
                        .put("keep", inc.optInt("keep", 0).coerceIn(0, 50))
                        .put("speed", inc.optDouble("speed", 1.0).coerceIn(0.5, 3.0))
                        .put("added", System.currentTimeMillis())
                        .put("checked", 0L)
                        .put("seen", incSeen)
                        .put("listened", incListened)
                        .put("eps", eps)
                    list.put(ch)
                    addedAny = true
                } else {
                    val seenSet = LinkedHashSet<String>()
                    (existing.optJSONArray("seen") ?: JSONArray()).let { a ->
                        for (k in 0 until a.length()) a.optString(k).takeIf { it.isNotBlank() }?.let(seenSet::add)
                    }
                    for (k in 0 until incSeen.length()) incSeen.optString(k).takeIf { it.isNotBlank() }?.let(seenSet::add)
                    trimSeen(existing, seenSet)

                    val lisList = ArrayList<String>()
                    (existing.optJSONArray("listened") ?: JSONArray()).let { a ->
                        for (k in 0 until a.length()) a.optString(k).takeIf { it.isNotBlank() && it !in lisList }?.let(lisList::add)
                    }
                    for (k in 0 until incListened.length()) incListened.optString(k).takeIf { it.isNotBlank() && it !in lisList }?.let(lisList::add)
                    val lisArr = JSONArray()
                    lisList.takeLast(60).forEach { lisArr.put(it) }
                    existing.put("listened", lisArr)

                    val lisSet = lisList.toSet()
                    for (k in 0 until incProgress.length()) {
                        val p = incProgress.optJSONObject(k) ?: continue
                        val vid = p.optString("videoId")
                        val ep = findEpisode(existing, vid) ?: continue
                        val oldPos = ep.optInt("pos", 0)
                        val newPos = p.optInt("positionSec", 0)
                        if (newPos > oldPos) ep.put("pos", newPos)
                        if (p.optBoolean("finished", false) || vid in lisSet) ep.put("f", true)
                    }
                }
            }
            save(root)
        }
        if (addedAny) ensureScheduled()
        changed(false)
    }

    // ---------------------------------------------------------------- the person's choices

    /** Adds a channel. Blocks on the network: call it from a background thread. Returns null on success, else a message. */
    fun addChannel(input: String): String? {
        val text = input.trim()
        var id = PodcastFeed.channelIdFromInput(text)
        if (id == null) {
            val pageUrl = PodcastFeed.pageUrlFor(text) ?: return "Paste a YouTube channel link or an @name."
            val html = httpGet(pageUrl, page = true) ?: return "Could not open that page. Check the link and your connection."
            id = PodcastFeed.channelIdFromPage(html) ?: return "Could not find a channel at that link."
        }
        val channelId: String = id
        if (synchronized(lock) { findChannel(load(), channelId) != null }) return "That channel is already added."

        val normalXml = httpGet(PodcastFeed.channelFeedUrl(channelId)) ?: return "Could not read that channel. Try again in a moment."
        val normal = PodcastFeed.parse(normalXml)
        val entries = fetchEntries(channelId, normal.entries) ?: return "Could not read that channel's videos. Try again in a moment."
        val name = normal.title.ifEmpty { "Channel" }
        val icon = PodcastFeed.avatarFromPage(httpGet("https://www.youtube.com/channel/$channelId", page = true))

        val newest = entries.sortedByDescending { it.publishedMs }
        val channel = JSONObject()
            .put("id", channelId).put("name", name).put("icon", icon ?: "").put("notify", false)
            .put("auto", false).put("wifi", true).put("keep", 0).put("speed", 1.0)
            .put("added", System.currentTimeMillis()).put("checked", System.currentTimeMillis())
        val seen = LinkedHashSet<String>()
        entries.forEach { seen.add(it.videoId) }
        trimSeen(channel, seen)
        val eps = JSONArray()
        newest.take(SEED_EPISODES).forEach { eps.put(episode(it, "idle")) }
        channel.put("eps", eps)
        synchronized(lock) {
            val root = load()
            if (findChannel(root, channelId) != null) return "That channel is already added."
            channelsOf(root).put(channel)
            save(root)
        }
        ensureScheduled()
        changed(false)
        Thread { try { fillLengths() } catch (e: Exception) { /* next check */ } }.start()
        return null
    }

    /**
     * Removes a channel: its downloads in progress are stopped, its queued episodes dropped, and its downloaded
     * episodes (and cached pictures) deleted from the phone.
     */
    fun removeChannel(id: String): Boolean {
        val paths = ArrayList<String>()
        val videos = ArrayList<String>()
        val running = ArrayList<String>()
        val removed = synchronized(lock) {
            val root = load()
            val list = channelsOf(root)
            val out = JSONArray()
            var found = false
            for (i in 0 until list.length()) {
                val c = list.optJSONObject(i) ?: continue
                if (c.optString("id") == id) {
                    found = true
                    val eps = c.optJSONArray("eps") ?: JSONArray()
                    for (k in 0 until eps.length()) {
                        val e = eps.optJSONObject(k) ?: continue
                        videos.add(e.optString("v"))
                        if (e.optString("path").isNotEmpty()) paths.add(e.optString("path"))
                        val state = e.optString("s")
                        if (state == "queued" || state == "downloading") running.add(e.optString("v"))
                    }
                } else {
                    out.put(c)
                }
            }
            if (found) {
                root.put("channels", out)
                save(root)
            }
            found
        }
        if (removed) {
            // Stop what is running (a queued episode finds the channel gone when its turn comes), then delete.
            val downloader = SongDownloader.getInstance(app)
            running.forEach { downloader.cancelJob("pod-$it") }
            paths.forEach { deleteFileSafely(it) }
            videos.forEach {
                dismissNotification(it)
                File(imageDir, "v_$it.jpg").delete()
            }
            File(imageDir, "c_$id.jpg").delete()
            ensureScheduled()
            changed(paths.isNotEmpty())
        }
        return removed
    }

    /** The "Notify me" switch of a channel. */
    fun setNotify(id: String, on: Boolean): Boolean {
        val ok = synchronized(lock) {
            val root = load()
            val c = findChannel(root, id)
            if (c != null) {
                c.put("notify", on)
                save(root)
            }
            c != null
        }
        if (ok) changed(false)
        return ok
    }

    private fun editChannel(id: String, change: (JSONObject) -> Unit): Boolean {
        val ok = synchronized(lock) {
            val root = load()
            val c = findChannel(root, id)
            if (c != null) {
                change(c)
                save(root)
            }
            c != null
        }
        if (ok) changed(false)
        return ok
    }

    /** "Download new videos automatically" for a channel (off by default). */
    fun setAutoDownload(id: String, on: Boolean): Boolean = editChannel(id) { it.put("auto", on) }

    /** Auto-download only over an unmetered connection (Wi-Fi); on by default, per channel. */
    fun setWifiOnly(id: String, on: Boolean): Boolean = editChannel(id) { it.put("wifi", on) }

    /** The playback speed remembered for a channel's episodes (0.5 to 3). */
    fun setSpeed(id: String, speed: Double): Boolean = editChannel(id) { it.put("speed", speed.coerceIn(0.5, 3.0)) }

    /** Keep only the latest [count] downloaded episodes (0 = all): older ones that were finished are deleted. */
    fun setKeep(id: String, count: Int): Boolean {
        val ok = editChannel(id) { it.put("keep", count.coerceIn(0, 50)) }
        if (ok) applyKeep(id)
        return ok
    }

    /** Deletes every downloaded episode of a channel (they stay listed and can be downloaded again). */
    fun deleteAllDownloads(id: String): Boolean {
        val paths = ArrayList<String>()
        val ok = synchronized(lock) {
            val root = load()
            val channel = findChannel(root, id)
            if (channel != null) {
                val eps = channel.optJSONArray("eps") ?: JSONArray()
                for (k in 0 until eps.length()) {
                    val e = eps.optJSONObject(k) ?: continue
                    if (e.optString("s") != "done") continue
                    paths.add(e.optString("path"))
                    e.put("s", "idle")
                    e.remove("path")
                    e.put("f", false)
                    e.put("pos", 0)
                }
                save(root)
            }
            channel != null
        }
        paths.forEach { deleteFileSafely(it) }
        if (ok) changed(true)
        return ok
    }

    private fun locate(root: JSONObject, path: String): Pair<JSONObject, JSONObject>? {
        if (path.isEmpty()) return null
        val list = channelsOf(root)
        for (i in 0 until list.length()) {
            val c = list.optJSONObject(i) ?: continue
            val eps = c.optJSONArray("eps") ?: continue
            for (k in 0 until eps.length()) {
                val e = eps.optJSONObject(k) ?: continue
                if (e.optString("path") == path) return Pair(c, e)
            }
        }
        return null
    }

    /** Where the player is in a downloaded episode (about every 5 seconds from the page), so playing it again continues there. */
    fun saveProgress(path: String, positionSec: Int, durationSec: Int) {
        synchronized(lock) {
            val root = load()
            val ep = locate(root, path)?.second ?: return
            val pos = if (durationSec > 0 && positionSec >= durationSec - 5) 0 else positionSec.coerceAtLeast(0)
            var dirty = false
            if (ep.optInt("pos", 0) != pos) {
                ep.put("pos", pos)
                dirty = true
            }
            if (durationSec > 0 && ep.optInt("d", 0) != durationSec) {
                ep.put("d", durationSec)
                dirty = true
            }
            if (dirty) save(root)
        }
    }

    /** An episode played to its end: it counts as finished (so "keep the latest N" may delete it later). */
    fun markFinished(path: String) {
        var channelId = ""
        synchronized(lock) {
            val root = load()
            val hit = locate(root, path) ?: return
            hit.second.put("f", true)
            hit.second.put("pos", 0)
            channelId = hit.first.optString("id")
            save(root)
        }
        applyKeep(channelId)
        changed(false)
    }

    /** "Keep the latest N": deletes the finished episodes beyond the newest N downloaded ones (never an unfinished one). */
    private fun applyKeep(channelId: String) {
        val paths = ArrayList<String>()
        synchronized(lock) {
            val root = load()
            val channel = findChannel(root, channelId) ?: return
            val keep = channel.optInt("keep", 0)
            if (keep <= 0) return
            val eps = channel.optJSONArray("eps") ?: return
            val held = ArrayList<PodcastFeed.Held>()
            for (i in 0 until eps.length()) {
                val e = eps.optJSONObject(i) ?: continue
                if (e.optString("s") == "done") held.add(PodcastFeed.Held(e.optString("v"), e.optLong("p"), e.optBoolean("f", false)))
            }
            val victims = PodcastFeed.toPrune(held, keep)
            if (victims.isEmpty()) return
            for (v in victims) {
                val e = findEpisode(channel, v) ?: continue
                paths.add(e.optString("path"))
                e.put("s", "idle")
                e.remove("path")
                e.put("f", false)
                e.put("pos", 0)
            }
            save(root)
        }
        paths.forEach { deleteFileSafely(it) }
        changed(true)
    }

    /** Deletes the downloaded file of one episode; the episode stays listed and can be downloaded again. */
    fun deleteEpisode(channelId: String, videoId: String): Boolean {
        val path = synchronized(lock) {
            val root = load()
            val ep = findChannel(root, channelId)?.let { findEpisode(it, videoId) } ?: return false
            val old = ep.optString("path")
            ep.put("s", "idle")
            ep.remove("path")
            ep.remove("m")
            save(root)
            old
        }
        deleteFileSafely(path)
        changed(true)
        return true
    }

    /** Only files inside Moonlight/Podcasts may be deleted by the app on the page's say-so. */
    private fun deleteFileSafely(path: String): Boolean {
        if (path.isBlank()) return false
        return try {
            val file = File(path).canonicalFile
            val root = File(PODCAST_DIR).canonicalFile
            if (!file.path.startsWith(root.path + File.separator)) return false
            val gone = file.delete() || !file.exists()
            val folder = file.parentFile
            if (folder != null && folder != root && folder.list()?.isEmpty() == true) folder.delete()
            gone
        } catch (e: Exception) {
            false
        }
    }

    // ---------------------------------------------------------------- checking for new videos

    /** Looks at every channel once. Blocks on the network. Returns how many new videos were found. */
    fun checkAll(): Int {
        if (!enabled()) return 0
        val ids = ArrayList<String>()
        synchronized(lock) {
            val list = channelsOf(load())
            for (i in 0 until list.length()) list.optJSONObject(i)?.let { ids.add(it.optString("id")) }
        }
        var found = 0
        for (id in ids) found += checkChannel(id)
        try { fillLengths() } catch (e: Exception) { /* next check */ }
        changed(false)
        return found
    }

    private fun checkChannel(id: String): Int {
        val entries = fetchEntries(id, null) ?: return 0          // no network or YouTube said no: try again next time
        val unmetered = isUnmetered()
        val fresh = ArrayList<PodcastFeed.Entry>()
        val waiting = ArrayList<String>()          // skipped earlier because the phone was on mobile data
        var name = ""
        var notify = false
        var autoNow = false
        synchronized(lock) {
            val root = load()
            val channel = findChannel(root, id) ?: return 0
            name = channel.optString("name")
            notify = channel.optBoolean("notify", false)
            val auto = channel.optBoolean("auto", false)
            autoNow = auto && (!channel.optBoolean("wifi", true) || unmetered)
            val seen = LinkedHashSet<String>()
            val seenList = channel.optJSONArray("seen") ?: JSONArray()
            for (i in 0 until seenList.length()) seen.add(seenList.optString(i))
            val eps = channel.optJSONArray("eps") ?: JSONArray().also { channel.put("eps", it) }

            val held = ArrayList<JSONObject>()
            for (i in 0 until eps.length()) {
                val e = eps.optJSONObject(i) ?: continue
                val state = e.optString("s")
                // A download that was left unfinished (the app was closed, the phone restarted): not running any more.
                if ((state == "queued" || state == "downloading") && e.optString("v") !in activeIds) {
                    e.put("s", "failed").put("m", "Interrupted")
                }
                if (e.optBoolean("w", false) && e.optString("s") == "new") held.add(e)
            }
            if (autoNow) held.sortedBy { it.optLong("p") }.forEach { waiting.add(it.optString("v")) }

            for (entry in entries.sortedBy { it.publishedMs }) {
                if (entry.videoId in seen) continue
                seen.add(entry.videoId)
                val ep = episode(entry, "new")
                if (auto && !autoNow) ep.put("w", true)        // wanted, but not on Wi-Fi: tried again at the next check
                eps.put(ep)
                fresh.add(entry)
            }
            trimSeen(channel, seen)
            trimEpisodes(channel)
            channel.put("checked", System.currentTimeMillis())
            save(root)
        }

        val started = HashSet<String>()
        if (autoNow) {
            val order = ArrayList<String>(waiting)
            fresh.forEach { order.add(it.videoId) }
            for (videoId in order) {
                if (started.size >= MAX_AUTO_PER_CHECK) break
                if (download(id, videoId)) started.add(videoId)
            }
        }
        if (notify) fresh.filter { it.videoId !in started }.forEach { notifyNew(name, it.title, id, it.videoId) }
        return fresh.size
    }

    /** The length of episodes that have none yet, from their watch pages (a few at a time, newest first). */
    fun fillLengths() {
        val missing = ArrayList<Pair<String, String>>()
        synchronized(lock) {
            val list = channelsOf(load())
            for (i in 0 until list.length()) {
                val c = list.optJSONObject(i) ?: continue
                val eps = c.optJSONArray("eps") ?: continue
                val rows = ArrayList<JSONObject>()
                for (k in 0 until eps.length()) eps.optJSONObject(k)?.let { rows.add(it) }
                for (e in rows.sortedByDescending { it.optLong("p") }) {
                    if (missing.size >= MAX_LENGTH_FETCH) break
                    if (e.optInt("d", 0) == 0 && e.optInt("dn", 0) < MAX_LENGTH_TRIES) missing.add(Pair(c.optString("id"), e.optString("v")))
                }
            }
        }
        var any = false
        for ((channelId, videoId) in missing) {
            val seconds = PodcastFeed.lengthFromWatchPage(httpGet("https://www.youtube.com/watch?v=$videoId", page = true))
            synchronized(lock) {
                val root = load()
                val ep = findChannel(root, channelId)?.let { findEpisode(it, videoId) }
                if (ep != null) {
                    if (seconds > 0) {
                        ep.put("d", seconds)
                        any = true
                    } else {
                        ep.put("dn", ep.optInt("dn", 0) + 1)
                    }
                    save(root)
                }
            }
        }
        if (any) changed(false)
    }

    /**
     * The channel's recent long videos, newest first or in any order (callers sort). The "long videos only" feed
     * first; when a channel has none, the normal feed with every video asked "are you a Short?".
     */
    private fun fetchEntries(channelId: String, normalEntries: List<PodcastFeed.Entry>?): List<PodcastFeed.Entry>? {
        val longXml = httpGet(PodcastFeed.longVideosFeedUrl(channelId))
        if (longXml != null) return PodcastFeed.parse(longXml).entries
        val normal = normalEntries
            ?: httpGet(PodcastFeed.channelFeedUrl(channelId))?.let { PodcastFeed.parse(it).entries }
            ?: return null
        return normal.filter { !isShort(it.videoId) }
    }

    // ---------------------------------------------------------------- downloading

    /** Queues one episode. False when it is unknown or already queued, running or done. */
    fun download(channelId: String, videoId: String): Boolean {
        var title = ""
        var channelName = ""
        synchronized(lock) {
            val root = load()
            val channel = findChannel(root, channelId) ?: return false
            val ep = findEpisode(channel, videoId) ?: return false
            val state = ep.optString("s")
            if (state == "queued" || state == "downloading" || state == "done") return false
            ep.put("s", "queued").put("n", ep.optInt("n", 0) + 1)
            ep.remove("m")
            ep.remove("w")
            title = ep.optString("t")
            channelName = channel.optString("name")
            save(root)
        }
        activeIds.add(videoId)
        pending.incrementAndGet()
        changed(false)
        worker.execute {
            try {
                runDownload(channelId, videoId, title, channelName)
            } catch (e: Exception) {
                finishEpisode(channelId, videoId, "failed", e.message ?: "The download failed.", title)
            } finally {
                activeIds.remove(videoId)
                pending.decrementAndGet()
            }
        }
        return true
    }

    private fun channelExists(channelId: String): Boolean = synchronized(lock) { findChannel(load(), channelId) != null }

    private fun runDownload(channelId: String, videoId: String, title: String, channelName: String) {
        if (!channelExists(channelId)) return                 // the channel was removed while this episode waited
        setState(channelId, videoId, "downloading", "")
        val downloader = SongDownloader.getInstance(app)
        val url = "https://www.youtube.com/watch?v=$videoId"
        val staged = awaitJob { cb -> downloader.stageNative("pod-$videoId", url, cb) }
        if (staged.first != "done") return finishEpisode(channelId, videoId, "failed", staged.second, title)

        if (!channelExists(channelId)) {                       // removed while it was downloading: throw the file away
            try {
                if (SongDownloader.isStagedPath(staged.second)) File(staged.second).parentFile?.deleteRecursively()
            } catch (e: Exception) { /* a leftover in the hidden staging folder is harmless */ }
            return
        }
        val destination = PODCAST_DIR + "/" + folderFor(channelName)
        val placed = awaitJob { cb -> downloader.placePodcastNative("podp-$videoId", staged.second, destination, videoId, cb) }
        if (placed.first != "done") {
            try {
                if (SongDownloader.isStagedPath(staged.second)) File(staged.second).parentFile?.deleteRecursively()
            } catch (e: Exception) { /* a leftover in the hidden staging folder is harmless */ }
            return finishEpisode(channelId, videoId, "failed", placed.second, title)
        }
        if (!channelExists(channelId)) {                       // removed while it was being saved
            deleteFileSafely(placed.second)
            return
        }
        finishEpisode(channelId, videoId, "done", placed.second, title)
    }

    private fun awaitJob(start: ((String, String) -> Unit) -> Boolean): Pair<String, String> {
        val latch = CountDownLatch(1)
        val result = AtomicReference(Pair("failed", "The download did not finish."))
        val accepted = start { status, message ->
            result.set(Pair(status, message))
            latch.countDown()
        }
        if (!accepted) return Pair("failed", "That episode is already being downloaded.")
        latch.await(JOB_TIMEOUT_MIN, TimeUnit.MINUTES)
        return result.get()
    }

    private fun setState(channelId: String, videoId: String, state: String, message: String) {
        synchronized(lock) {
            val root = load()
            val ep = findChannel(root, channelId)?.let { findEpisode(it, videoId) } ?: return
            ep.put("s", state)
            if (message.isNotEmpty()) ep.put("m", message.take(160)) else ep.remove("m")
            save(root)
        }
        changed(false)
    }

    private fun finishEpisode(channelId: String, videoId: String, state: String, message: String, title: String) {
        synchronized(lock) {
            val root = load()
            val ep = findChannel(root, channelId)?.let { findEpisode(it, videoId) }
            if (ep != null) {
                ep.put("s", state)
                if (state == "done") {
                    ep.put("path", message)
                    ep.remove("m")
                    ep.put("f", false)
                    ep.put("pos", 0)
                } else {
                    ep.put("m", message.take(160))
                }
                save(root)
            }
        }
        changed(state == "done")
        if (state == "done") {
            applyKeep(channelId)
            notifySimple(videoId, "Episode ready", title)
        } else if (message != "Stopped") {
            notifySimple(videoId, "Episode download failed", title + " \u2014 " + message.take(100))
        }
    }

    /** Lets the background job stay alive while episodes are still downloading (up to [maxMs]). */
    fun awaitDownloads(maxMs: Long) {
        val end = System.currentTimeMillis() + maxMs
        while (pending.get() > 0 && System.currentTimeMillis() < end) {
            try { Thread.sleep(1000) } catch (e: InterruptedException) { return }
        }
    }

    // ---------------------------------------------------------------- scheduling

    /** Makes sure the background check exists (or is gone when there is no channel). Safe on every launch. */
    fun ensureScheduled() {
        val scheduler = app.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        try {
            if (!enabled() || channelCount() == 0) {
                scheduler.cancel(JOB_ID)
                return
            }
            if (scheduler.getPendingJob(JOB_ID) != null) return
            val info = JobInfo.Builder(JOB_ID, ComponentName(app, PodcastJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(PERIOD_MS, FLEX_MS)
                .setPersisted(true)
                .build()
            scheduler.schedule(info)
        } catch (e: Exception) {
            // The next launch tries again.
        }
    }

    private fun changed(libraryChanged: Boolean) {
        pageEvents?.invoke("onPodcastChanged", if (libraryChanged) "true" else "false")
    }

    // ---------------------------------------------------------------- network

    private fun httpGet(address: String, page: Boolean = false): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(address).openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Accept-Language", "en-US,en;q=0.8")
            if (page) conn.setRequestProperty("Cookie", "CONSENT=YES+1; SOCS=CAI")
            if (conn.responseCode != 200) null else conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /** YouTube answers /shorts/<id> with the page itself for a Short and with a redirect to /watch for a normal video. */
    private fun isShort(videoId: String): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL("https://www.youtube.com/shorts/$videoId").openConnection() as HttpURLConnection
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", UA)
            conn.responseCode == 200
        } catch (e: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    private fun httpGetBytes(address: String): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(address).openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.setRequestProperty("User-Agent", UA)
            if (conn.responseCode != 200) return null
            val out = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > 6 * 1024 * 1024) return null          // not a picture
                }
            }
            out.toByteArray()
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun isUnmetered(): Boolean {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    // ---------------------------------------------------------------- pictures

    private fun safeKey(key: String): String = key.replace(Regex("[^A-Za-z0-9_-]"), "_")

    /**
     * A channel icon ("c:<channel id>") or an episode thumbnail ("v:<video id>") as a data: URI, or "" while it is
     * not here yet (it is then fetched in the background and the page is told through onPodcastChanged).
     */
    fun imageDataUri(key: String): String {
        if (!key.startsWith("c:") && !key.startsWith("v:")) return ""
        val file = File(imageDir, safeKey(key) + ".jpg")
        if (file.isFile && file.length() > 0L) {
            return "data:image/jpeg;base64," + Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
        }
        val failed = imageFailedAt[key] ?: 0L
        if (System.currentTimeMillis() - failed < IMAGE_RETRY_MS) return ""
        if (fetchingImages.add(key)) {
            imageWorker.execute {
                try {
                    if (!fetchImage(key, file)) imageFailedAt[key] = System.currentTimeMillis()
                } catch (e: Exception) {
                    imageFailedAt[key] = System.currentTimeMillis()
                } finally {
                    fetchingImages.remove(key)
                }
            }
        }
        return ""
    }

    private fun iconOf(channelId: String): String? = synchronized(lock) {
        findChannel(load(), channelId)?.optString("icon")?.takeIf { it.startsWith("https://") }
    }

    private fun fetchImage(key: String, file: File): Boolean {
        val isIcon = key.startsWith("c:")
        val id = key.substring(2)
        val urls = if (isIcon) listOfNotNull(iconOf(id)) else PodcastFeed.thumbnailUrls(id)
        val wanted = if (isIcon) 240 else 640
        for (url in urls) {
            val bytes = httpGetBytes(url) ?: continue
            val jpg = scaledJpeg(bytes, wanted, minWidth = if (isIcon) 48 else 300) ?: continue
            file.writeBytes(jpg)
            changed(false)
            return true
        }
        return false
    }

    /** The picture as a jpg no wider than [maxWidth]; null when it is not a picture or is smaller than [minWidth] (a placeholder). */
    private fun scaledJpeg(bytes: ByteArray, maxWidth: Int, minWidth: Int): ByteArray? {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        if (bitmap.width < minWidth) return null
        val scaled = if (bitmap.width > maxWidth) {
            Bitmap.createScaledBitmap(bitmap, maxWidth, bitmap.height * maxWidth / bitmap.width, true)
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 84, out)
        return out.toByteArray()
    }

    // ---------------------------------------------------------------- notifications

    private fun builder(nm: NotificationManager): Notification.Builder {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Podcasts", NotificationManager.IMPORTANCE_DEFAULT))
            Notification.Builder(app, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(app)
        }
    }

    private fun notifId(videoId: String): Int = NOTIF_BASE + ((videoId.hashCode() and 0x7fffffff) % NOTIF_SPAN)

    private fun openApp(): PendingIntent =
        PendingIntent.getActivity(
            app, 3, Intent(app, com.scell.moonlight.ui.ComposeActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun notifyNew(channelName: String, title: String, channelId: String, videoId: String) {
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val download = PendingIntent.getBroadcast(
            app, notifId(videoId),
            Intent(app, PodcastActionReceiver::class.java).setAction(ACTION_DOWNLOAD)
                .putExtra(EXTRA_CHANNEL, channelId).putExtra(EXTRA_VIDEO, videoId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val action = Notification.Action.Builder(Icon.createWithResource(app, R.drawable.ic_stat_music), "Download", download).build()
        val n = builder(nm)
            .setSmallIcon(R.drawable.ic_stat_music)
            .setColor(DownloadForegroundService.getAccentColor(app))
            .setContentTitle("New from $channelName")
            .setContentText(title)
            .setStyle(Notification.BigTextStyle().bigText(title))
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .addAction(action)
            .build()
        try { nm.notify(notifId(videoId), n) } catch (e: Exception) { /* no notification permission */ }
    }

    private fun notifySimple(videoId: String, heading: String, text: String) {
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val n = builder(nm)
            .setSmallIcon(R.drawable.ic_stat_music)
            .setColor(DownloadForegroundService.getAccentColor(app))
            .setContentTitle(heading)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()
        try { nm.notify(notifId(videoId), n) } catch (e: Exception) { /* no notification permission */ }
    }

    fun dismissNotification(videoId: String) {
        (app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(notifId(videoId))
    }
}

/** Wakes up about every 30 minutes (see [PodcastManager.ensureScheduled]), looks for new videos and, if needed, waits for the downloads. */
class PodcastJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val manager = PodcastManager.get(this)
        Thread {
            try {
                manager.checkAll()
                manager.awaitDownloads(8L * 60 * 1000)
            } catch (e: Exception) {
                // The next run tries again.
            } finally {
                jobFinished(params, false)
            }
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false
}

/** The "Download" button of a "New from ..." notification. */
class PodcastActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != PodcastManager.ACTION_DOWNLOAD) return
        val channelId = intent.getStringExtra(PodcastManager.EXTRA_CHANNEL) ?: return
        val videoId = intent.getStringExtra(PodcastManager.EXTRA_VIDEO) ?: return
        val manager = PodcastManager.get(context)
        manager.dismissNotification(videoId)
        manager.download(channelId, videoId)
    }
}
