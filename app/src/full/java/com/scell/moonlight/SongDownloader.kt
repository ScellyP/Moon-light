package com.scell.moonlight

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.scell.moonlight.player.AppSettings
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import org.json.JSONObject
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The native half of the "Download songs" wizard (song-download.js). yt-dlp and ffmpeg run inside
 * this app (the youtubedl-android library bundles Python, yt-dlp and ffmpeg), so nothing has to be
 * installed or allowed anywhere else.
 *
 * The page runs two kinds of job, and may have one of each at the same time (the next song
 * downloads while the current one is being named and placed):
 *   - stage: download one link into the staging folder, Audio/.staging/<run>/ (the music scan skips
 *            folders that start with a dot, so nothing shows up in the library yet). The answer's
 *            message is the downloaded file's full path.
 *   - place: give a staged song its final name (file name and title tag) and move it into its
 *            playlist folder, or Audio/ itself. The answer's message is the song's new full path.
 *
 *   page   -> AndroidBridge.stageSong(jobId, url)                       -> [stage]
 *             AndroidBridge.placeSong(jobId, path, name, folder)         -> [place]
 *             AndroidBridge.cancelSongDownload()                          -> [cancel]  (stops every job)
 *   native -> window.onSongDownloadStatus(jobId, "done"|"failed", message)   (via [onStatus])
 *
 * Exactly one done/failed is reported per accepted job.
 *
 * Downloads: yt-dlp is started by the library as a child process (best audio -> mp3, tags and cover
 * art embedded). Stop = the library's destroyProcessById. Placing needs no ffmpeg: the title tag is
 * rewritten by [Id3Title]. yt-dlp breaks now and then when a site changes; the first failure of
 * a session therefore updates yt-dlp from within the app (the library's updater, one request to
 * GitHub) and retries once.
 *
 * Needs the INTERNET permission, and `useLegacyPackaging` for the native libraries (app/build.gradle).
 *
 * Written without being run on a device: test it there.
 */
class SongDownloader private constructor(
    private val appContext: Context,
) {

    companion object {
        @Volatile private var instance: SongDownloader? = null

        fun getInstance(context: Context): SongDownloader {
            return instance ?: synchronized(this) {
                instance ?: SongDownloader(context.applicationContext).also { instance = it }
            }
        }
        /**
         * Where downloads wait until they are named and placed: a hidden folder inside the shared Songs
         * folder (Moonlight/Songs/.staging). Folders starting with a dot are skipped by the music scan,
         * and the move into Songs/ stays on the same storage, so it is instant.
         */
        private const val BULK_KEY = "ytmbulk:"
        private const val UNSORTED = "Unsorted"      // the playlist for downloads with no playlist chosen
        const val STAGING_DIR = "/storage/emulated/0/Moonlight/Songs/.staging"

        /**
         * Optional: cookies exported from your own browser (Netscape cookies.txt format) for the days YouTube
         * answers "Sign in to confirm you're not a bot". Kept next to settings.txt in the Moonlight folder.
         * The file is only ever READ: yt-dlp gets a throw-away copy, because it rewrites the cookie file it is given.
         */
        const val COOKIES_FILE = "/storage/emulated/0/Moonlight/cookies.txt"

        /**
         * Player clients tried on a second go after the bot check. "web_embedded" and "android_vr" are the two
         * yt-dlp documents as working without a PO token; "default" stays first so nothing is lost.
         */
        const val FALLBACK_CLIENTS = "youtube:player_client=default,web_embedded,android_vr"

        /**
         * Seconds yt-dlp itself waits on a stalled network read before giving up (its own --socket-timeout).
         * This covers a slow/stuck connection to YouTube; it does not cover a stuck subprocess, which
         * [runWithTimeout] guards against separately.
         */
        const val SOCKET_TIMEOUT = "30"

        /**
         * Hard ceiling, in seconds, for a yt-dlp call that should return quickly (details/chapter lookup,
         * stream resolve) before this app gives up on it and kills the process by hand. --socket-timeout
         * alone is not enough: it only covers a stalled read, not a process wedged for some other reason.
         * A real download is not covered by a flat ceiling like this one (it can honestly take several
         * minutes depending on the video and the connection) - see [STALL_TIMEOUT_SEC] instead.
         */
        const val DETAILS_TIMEOUT_SEC = 45L

        /**
         * How long the download step may go with NO progress at all (no new yt-dlp output line) before it
         * is treated as stuck and killed. This is not a cap on the whole download - a song that is actively
         * downloading, however slowly, keeps resetting this clock every time a line comes in - only a
         * download that has gone completely silent trips it. A fresh process also gets this long to produce
         * its very first line (startup, resolving the format, etc.) before the clock starts being "no news".
         */
        const val STALL_TIMEOUT_SEC = 90L

        /**
         * mp3 bitrate for downloaded songs. YouTube's own audio is about 128-160 kbps, so "0" (the best VBR setting,
         * ~245 kbps) only re-encoded it into a file twice the size with no audible gain: ~10 MB per song. 160K is
         * ~4.8 MB for a 4-minute song (200 songs ~1 GB). Raise it here if you ever want bigger files.
         */
        const val AUDIO_QUALITY = "160K"

        /** Podcast episodes are long and mostly speech: a smaller mp3, and room for a few hours of source audio. */
        const val PODCAST_AUDIO_QUALITY = "96K"
        const val PODCAST_MAX_FILESIZE = "400m"

        /** Is this YouTube's "Sign in to confirm you're not a bot" check? */
        fun isBotCheck(message: String?): Boolean {
            val m = (message ?: "").lowercase()
            return m.contains("not a bot") || m.contains("sign in to confirm")
        }

        /** Does this failure say that a signed-in account could help? */
        fun needsAccount(message: String?): Boolean {
            val m = (message ?: "").lowercase()
            return isBotCheck(m) || m.contains("sign in") || m.contains("log in") || m.contains("age") && m.contains("restrict") ||
                m.contains("confirm your age") || m.contains("members-only") || m.contains("private video") || m.contains("members only")
        }

        /** The old music folder (one sub-folder per playlist). Still read, never written to by downloads. */
        const val AUDIO_DIR = "/storage/emulated/0/Novel/Audio"

        /** Is [path] a file inside the staging folder? (Nothing else may be moved or renamed.) */
        fun isStagedPath(path: String?): Boolean {
            if (path.isNullOrBlank()) return false
            return try {
                val file = File(path).canonicalFile
                val root = File(STAGING_DIR).canonicalFile
                file.path.startsWith(root.path + File.separator) && file.isFile
            } catch (e: Exception) {
                false
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val pool: ExecutorService = Executors.newCachedThreadPool()
    private val lock = Any()
    private val running = HashSet<String>()                         // every accepted, unanswered job
    private val downloading = LinkedHashSet<String>()               // the stage jobs among them (insertion-ordered)
    private val cancelled = Collections.synchronizedSet(HashSet<String>())
    // Jobs started by Podcasts (PodcastManager): the answer goes to this callback instead of the page, and the
    // download is allowed to be a long episode (bigger size limit, smaller mp3), see stageNative.
    private val nativeListeners = java.util.concurrent.ConcurrentHashMap<String, (String, String) -> Unit>()
    private val longJobs: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val jobProgress = java.util.concurrent.ConcurrentHashMap<String, ProgressMetrics>()
    private var engineReady = false
    // Tracks whether DownloadForegroundService is running so we start/stop it exactly once.
    @Volatile private var fgServiceRunning = false
    // Mirrors the "Background downloads" setting toggle. When false the foreground service is
    // never started, so downloads stop if the user switches away (original behaviour).
    @Volatile private var backgroundDownloadsEnabled = true

    // Unified playlist notification metadata (owned here so there is only ever ONE download notification).
    @Volatile private var playlistActive = false
    @Volatile private var playlistTitle = ""
    @Volatile private var playlistDone = 0
    @Volatile private var playlistTotal = 0
    @Volatile private var playlistSucceeded = 0
    @Volatile private var playlistCancelled = false
    @Volatile private var lastNotifUpdateMs = 0L

    @Volatile private var libraryProvider: (() -> SongLibrary)? = null
    @Volatile private var statusCallback: ((jobId: String, status: String, message: String) -> Unit)? = null
    @Volatile private var pageCallback: ((fn: String, args: String) -> Unit)? = null
    @Volatile private var jsReady: Boolean = false
    private val pendingResults = ArrayList<Triple<String, String, String>>()
    @Volatile private var cancelledWhileDetached: Boolean = false

    private val fallbackLibrary: SongLibrary by lazy {
        SongLibrary(
            File(AUDIO_DIR),
            File("/storage/emulated/0/Moonlight/Songs"),
            File("/storage/emulated/0/Moonlight/playlists")
        )
    }

    private fun getLibrary(): SongLibrary = libraryProvider?.invoke() ?: fallbackLibrary

    // The WebView may only be touched on the main thread (anything else throws and closes the app), and
    // bulk downloads report from a worker thread.
    private fun onPage(fn: String, args: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            pageCallback?.invoke(fn, args)
        } else {
            main.post { pageCallback?.invoke(fn, args) }
        }
    }

    fun attach(
        library: () -> SongLibrary,
        onStatus: (jobId: String, status: String, message: String) -> Unit,
        onPage: (fn: String, args: String) -> Unit,
    ) {
        synchronized(lock) {
            this.libraryProvider = library
            this.statusCallback = onStatus
            this.pageCallback = onPage
            this.jsReady = false
        }
    }

    fun detach() {
        synchronized(lock) {
            this.libraryProvider = null
            this.statusCallback = null
            this.pageCallback = null
            this.jsReady = false
        }
    }

    fun shouldKeepAliveOnDestroy(): Boolean = backgroundDownloadsEnabled && isBusy()

    fun consumeSyncStateJson(): String {
        val (activeList, resultsList, wasCancelled) = synchronized(lock) {
            jsReady = true
            val active = running.filterNot { it.startsWith(BULK_KEY) }
            val res = pendingResults.toList()
            pendingResults.clear()
            val c = cancelledWhileDetached
            cancelledWhileDetached = false
            Triple(active, res, c)
        }
        val activeArr = org.json.JSONArray()
        for (id in activeList) activeArr.put(id)
        val resArr = org.json.JSONArray()
        for ((id, status, message) in resultsList) {
            resArr.put(
                JSONObject()
                    .put("jobId", id)
                    .put("status", status)
                    .put("message", message)
            )
        }
        return JSONObject()
            .put("activeJobs", activeArr)
            .put("results", resArr)
            .put("cancelled", wasCancelled)
            .toString()
    }

    fun setBackgroundDownloadsEnabled(enabled: Boolean) {
        backgroundDownloadsEnabled = enabled
        // If the user just turned it OFF and the service is currently running, stop it now.
        val shouldStop = synchronized(lock) {
            if (!enabled && fgServiceRunning) {
                fgServiceRunning = false
                true
            } else {
                false
            }
        }
        if (shouldStop) {
            main.post { DownloadForegroundService.stop(appContext) }
        }
    }
    // Per staged song: the part of its thumbnail you chose for the cover (x, y, size: fractions, see CoverCrop), and
    // the web page it was downloaded from (written into the song as its source link when it is saved).
    private val crops = java.util.concurrent.ConcurrentHashMap<String, FloatArray>()
    private val sources = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val updateTried = AtomicBoolean(false)
    private val nightlyChecked = AtomicBoolean(false)

    init {
        DownloadForegroundService.isActiveCheck = { isDownloading() }
        DownloadForegroundService.cancelHandler = {
            val detached = synchronized(lock) { statusCallback == null || !jsReady }
            if (detached) {
                cancelledWhileDetached = true
            }
            cancel()
            try { File(STAGING_DIR).deleteRecursively() } catch (_: Exception) {}
            main.post { onPage("onDownloadCancelledFromNotification", "") }
        }
    }

    /** Gets the bundled Python/yt-dlp/ffmpeg unpacked in the background and refreshes yt-dlp nightly if due. */
    fun warmUp() {
        pool.execute {
            if (ensureEngine() == null) {
                refreshYtDlpIfDue()
            }
        }
    }

    /** Manually checks and updates bundled yt-dlp to the latest nightly build, reporting result on main thread. */
    fun checkAndUpdateYtDlp(onResult: (Boolean, String) -> Unit) {
        pool.execute {
            val err = ensureEngine()
            if (err != null) {
                main.post { onResult(false, err) }
                return@execute
            }
            val status = updateYtDlp()
            val (ok, msg) = when (status) {
                YoutubeDL.UpdateStatus.DONE -> {
                    appContext.getSharedPreferences("song_downloader", android.content.Context.MODE_PRIVATE)
                        .edit().putLong("ytdlpCheckedAt", System.currentTimeMillis()).apply()
                    true to "yt-dlp updated to the latest nightly build"
                }
                YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> {
                    appContext.getSharedPreferences("song_downloader", android.content.Context.MODE_PRIVATE)
                        .edit().putLong("ytdlpCheckedAt", System.currentTimeMillis()).apply()
                    true to "yt-dlp is already up to date"
                }
                else -> false to "Could not check yt-dlp updates (offline or blocked)"
            }
            main.post { onResult(ok, msg) }
        }
    }

    fun release() {
        detach()
        cancel()
        pool.shutdownNow()
        bulkPool.shutdownNow()
        DownloadForegroundService.isActiveCheck = null
        DownloadForegroundService.cancelHandler = null
        DownloadForegroundService.cancelAllDownloadNotifications(appContext)
        synchronized(Companion) {
            if (instance === this) instance = null
        }
    }

    /** True while a job is unanswered (the app must not close itself meanwhile). */
    fun isBusy(): Boolean = synchronized(lock) { running.isNotEmpty() }

    /** True while at least one stage (download) job is actively running. */
    fun isDownloading(): Boolean = synchronized(lock) { downloading.isNotEmpty() }

    /**
     * Accepts a download job. Returns false only when a job with this id is already running; every
     * other problem is reported to the page as a "failed" result with a message the user can act on.
     * May be called from the WebView's bridge thread.
     */
    fun stage(jobId: String, url: String): Boolean {
        if (!begin(jobId, isDownload = true)) return false
        pool.execute { runStage(jobId, url.trim()) }
        return true
    }

    /** Accepts a placement job: [path] is the staged file, [name] its final name ("" = keep it). */
    fun place(jobId: String, path: String, name: String, folder: String): Boolean {
        if (!begin(jobId, isDownload = false)) return false
        pool.execute { runPlace(jobId, path, SongNames.cleanSongName(name), folder) }
        return true
    }

    /**
     * Like [stage], for Podcasts: a long episode (up to 400 MB of source audio, mp3 at 96 kbps), and the answer
     * ("done" + the staged file's path, or "failed" + a message) goes to [onResult] on the main thread instead of the
     * page. False when a job with this id is already running.
     */
    fun stageNative(jobId: String, url: String, onResult: (status: String, message: String) -> Unit): Boolean {
        nativeListeners[jobId] = onResult
        longJobs.add(jobId)
        if (stage(jobId, url)) return true
        nativeListeners.remove(jobId)
        longJobs.remove(jobId)
        return false
    }

    /**
     * Podcasts: moves a staged episode into [destDir] (the channel's folder inside Moonlight/Podcasts) with its own
     * file name; "[idTag]" is added to the name when a file with that name is already there. Nothing is added to the
     * Songs folder or to a playlist: podcasts stay out of the music library. The answer ("done" + the new full path)
     * goes to [onResult] on the main thread.
     */
    fun placePodcastNative(jobId: String, path: String, destDir: String, idTag: String, onResult: (status: String, message: String) -> Unit): Boolean {
        nativeListeners[jobId] = onResult
        if (!begin(jobId, isDownload = false)) {
            nativeListeners.remove(jobId)
            return false
        }
        pool.execute { runPlacePodcast(jobId, path, destDir, idTag) }
        return true
    }

    /** One song of a bulk download, as the Download tab lists it. */
    private class BulkItem(name: String, val videoId: String, val cover: String) {
        @Volatile var name = name                // the pencil in the Download tab may change it while the song waits
        @Volatile var crop: FloatArray? = null   // corner and side of the part of the thumbnail chosen as cover
        @Volatile var state = "waiting"          // waiting | downloading | done | skipped | failed | cancelled
        @Volatile var error = ""
    }

    private class BulkBatch(val id: String, val folder: String, val items: List<BulkItem>) {
        val key = BULK_KEY + id                  // the batch's own entry in `running` and `downloading`
        @Volatile var cancelled = false
        @Volatile var finished = false
        @Volatile var currentJob = ""
    }

    private val bulkBatches = java.util.concurrent.CopyOnWriteArrayList<BulkBatch>()
    private val bulkParent = java.util.concurrent.ConcurrentHashMap<String, String>()   // song job id -> batch key
    private val bulkPool: ExecutorService = Executors.newSingleThreadExecutor()         // one batch at a time

    private fun stopBatch(batch: BulkBatch) {
        if (batch.finished) return
        batch.cancelled = true
        for (item in batch.items) if (item.state == "waiting") item.state = "cancelled"
        val job = batch.currentJob
        if (job.isNotEmpty()) {
            cancelled.add(job)
            try { YoutubeDL.getInstance().destroyProcessById(job) } catch (e: Exception) { /* already over */ }
        }
    }

    /** Cancels an active or waiting bulk download. */
    fun cancelBulkDownload(jobId: String): Boolean {
        val batch = bulkBatches.firstOrNull { it.id == jobId } ?: return false
        stopBatch(batch)
        return true
    }

    /** The bulk downloads of this app session, for the list in the Download tab. */
    /** Changes a song that is still waiting in a bulk download: its name and which part of the picture becomes the cover.
     *  [size] below 0 puts the whole picture back. Returns false when the song already started or is not found. */
    fun bulkEdit(batchId: String, index: Int, name: String, x: Float, y: Float, size: Float): Boolean {
        val item = bulkBatches.firstOrNull { it.id == batchId }?.items?.getOrNull(index) ?: return false
        if (item.state != "waiting") return false
        val clean = SongNames.cleanSongName(name)
        if (clean.isNotEmpty()) item.name = clean
        item.crop = when {
            size < 0f -> null
            x.isNaN() || y.isNaN() || size.isNaN() || x < 0f || y < 0f || x > 1f || y > 1f || size < 0.05f || size > 1f -> item.crop
            else -> floatArrayOf(x, y, size)
        }
        return true
    }

    fun bulkStateJson(): String {
        val out = org.json.JSONArray()
        for (batch in bulkBatches) {
            val items = org.json.JSONArray()
            for (item in batch.items) {
                items.put(
                    JSONObject()
                        .put("name", item.name)
                        .put("state", item.state)
                        .put("cover", item.cover)
                        .put("error", item.error)
                )
            }
            val progress = jobProgress[batch.key]
            val pct = progress?.percent ?: -1.0
            out.put(
                JSONObject()
                    .put("id", batch.id)
                    .put("folder", batch.folder)
                    .put("finished", batch.finished)
                    .put("cancelled", batch.cancelled)
                    .put("percent", if (pct >= 0.0) pct.toInt().coerceIn(0, 100) else -1)
                    .put("speed", progress?.speed ?: "")
                    .put("eta", progress?.eta ?: -1L)
                    .put("items", items)
            )
        }
        return out.toString()
    }

    /** Forgets the finished batches (the "Clear" button of the list). */
    fun clearFinishedBulk() {
        for (batch in bulkBatches) if (batch.finished) bulkBatches.remove(batch)
    }

    /**
     * Starts bulk download of tracks from a JSON array: [{"title":"...","artist":"...","videoId":"..."}, ...]
     * Saves files into `Moonlight/Songs/` and lists them in the "Unsorted" playlist, skipping songs already there.
     * [folder] (the artist) is only the batch's title. The batch is an active
     * download from this moment (progress notification, app stays alive) and is listed by [bulkStateJson].
     */
    fun startBulkDownload(tracksJson: String, folder: String, jobId: String): Boolean {
        val array = try { org.json.JSONArray(tracksJson) } catch (_: Exception) { return false }
        val items = ArrayList<BulkItem>()
        for (i in 0 until array.length()) {
            val track = array.optJSONObject(i) ?: continue
            val title = track.optString("title", "Unknown")
            val artist = track.optString("artist", "Unknown")
            val videoId = track.optString("videoId", "")
            val songName = if (artist.isNotEmpty() && artist != "Unknown") "$artist - $title" else title
            val cleanedName = SongNames.cleanSongName(songName)
                .ifEmpty { SongNames.cleanSongName(title) }
                .ifEmpty { videoId.ifEmpty { "Track_${i + 1}" } }
            val cover = track.optString("coverUrl", "").takeIf { it.startsWith("https://") } ?: ""
            items.add(BulkItem(cleanedName, videoId, cover))
        }
        if (items.isEmpty()) return false
        val batch = BulkBatch(jobId, SongNames.cleanFolder(folder).ifEmpty { "Songs" }, items)
        if (!begin(batch.key, isDownload = true)) return false
        bulkBatches.add(batch)
        bulkPool.execute { runBulkDownload(batch) }
        return true
    }

    private fun runBulkDownload(batch: BulkBatch) {
        val count = batch.items.size
        var completed = 0
        var failed = 0
        var skipped = 0
        fun report(status: String, current: String) {
            val json = JSONObject()
                .put("status", status).put("currentTrack", current).put("total", count)
                .put("completed", completed).put("skipped", skipped).put("failed", failed)
            onPage("onYtmBulkProgress", JSONObject.quote(batch.id) + ", " + json.toString())
        }
        try {
            val lib = getLibrary()
            val songsDir = lib.songsDir
            val storageOk = lib.ensureSongsDir()
            val artistDir = File(songsDir, batch.folder)   // where earlier versions saved them
            val engineError = if (storageOk) ensureEngine() else "Can't create ${songsDir.path}. Allow \"All files access\" for this app."
            if (engineError == null) refreshYtDlpIfDue()

            for ((i, item) in batch.items.withIndex()) {
                if (batch.cancelled) break
                if (engineError != null || item.videoId.isEmpty()) {
                    item.error = engineError ?: "Missing video ID"
                    item.state = "failed"
                    failed++
                    continue
                }
                if (File(artistDir, "${item.name}.mp3").exists() || File(songsDir, "${item.name}.mp3").exists()) {
                    item.state = "skipped"
                    skipped++
                    continue
                }

                val itemJobId = "bulk_${batch.id}_$i"
                val runDir = File(STAGING_DIR, itemJobId)
                val tmpDir = File(appContext.cacheDir, "ytdlp_$itemJobId")
                jobProgress.remove(batch.key)
                bulkParent[itemJobId] = batch.key
                batch.currentJob = itemJobId
                item.state = "downloading"
                updatePlaylistProgress(batch.folder, i, count)
                report("downloading", item.name)
                try {
                    if (!runDir.mkdirs() && !runDir.isDirectory) {
                        item.error = "Can't create $STAGING_DIR. Allow \"All files access\" for this app."
                        item.state = "failed"
                        failed++
                        continue
                    }
                    tmpDir.mkdirs()
                    val err = downloadWithRetries(itemJobId, "https://www.youtube.com/watch?v=${item.videoId}", runDir, tmpDir) {
                        batch.cancelled || itemJobId in cancelled
                    }
                    val song = runDir.listFiles { f -> f.isFile && f.extension.equals("mp3", ignoreCase = true) }
                        ?.maxByOrNull { it.lastModified() }
                    var saved = false
                    if (err == null && !batch.cancelled && song != null) {
                        val dest = File(songsDir, "${item.name}.mp3")
                        item.crop?.let { c -> cropCoverInPlace(song, c) }
                        saved = song.renameTo(dest) ||
                            try { song.copyTo(dest, true); song.delete(); true } catch (_: Exception) { false }
                        if (saved) addToUnsorted(dest, item.name)
                    }
                    when {
                        saved -> { item.state = "done"; completed++ }
                        batch.cancelled -> item.state = "cancelled"
                        else -> {
                            item.error = if (err != null) explainFailure(err) else "Could not save song file."
                            item.state = "failed"
                            failed++
                        }
                    }
                } catch (e: Exception) {
                    item.error = SongNames.failureReason(e.message).ifEmpty { "The download failed." }
                    item.state = "failed"
                    failed++
                } finally {
                    batch.currentJob = ""
                    bulkParent.remove(itemJobId)
                    cancelled.remove(itemJobId)
                    jobProgress.remove(itemJobId)
                    try { runDir.deleteRecursively() } catch (_: Exception) {}
                    try { tmpDir.deleteRecursively() } catch (_: Exception) {}
                }
            }
        } finally {
            endBulk(batch, completed, skipped, failed)
            report(if (batch.cancelled) "cancelled" else "done", "")
        }
    }

    /** Replaces the song's embedded picture with the chosen part of it. Best effort: on any problem the file stays as it was. */
    private fun cropCoverInPlace(song: File, c: FloatArray) {
        val temp = File(song.parentFile, ".crop_" + UUID.randomUUID().toString().take(8) + ".part")
        try {
            val cover = CoverCrop.crop(Id3Tag.readCover(song), c[0], c[1], c[2]) ?: return
            Id3Tag.copyWith(song, temp, null, cover, null)
            if (temp.length() > 0 && !(song.delete() && temp.renameTo(song))) {
                if (!song.exists()) temp.copyTo(song, true)
            }
        } catch (_: Exception) {
        } finally { temp.delete() }
    }

    /** Lists a new download in "Unsorted". Best effort: the song stays in Songs either way. */
    private fun addToUnsorted(file: File, title: String) {
        try {
            val lib = getLibrary()
            val ref = lib.refFor(file) ?: return
            synchronized(lib) {
                lib.migrateFolder(UNSORTED)                   // an old folder playlist of that name keeps its songs
                lib.addSong(UNSORTED, ref, title, file.length())
            }
        } catch (_: Exception) { /* the song is saved, only the playlist entry is missing */ }
    }

    /** Takes the batch off the active downloads and says how it went in a notification. */
    private fun endBulk(batch: BulkBatch, completed: Int, skipped: Int, failed: Int) {
        batch.finished = true
        jobProgress.remove(batch.key)
        val idle = synchronized(lock) {
            running.remove(batch.key)
            downloading.remove(batch.key)
            playlistActive = false
            playlistTitle = ""
            playlistDone = 0
            playlistTotal = 0
            if (downloading.isEmpty()) fgServiceRunning = false
            downloading.isEmpty()
        }
        if (idle) main.post { DownloadForegroundService.stop(appContext) } else postNotificationUpdate(force = true)
        if (batch.cancelled) return
        val allFailed = completed == 0 && failed > 0
        main.post {
            DownloadForegroundService.postResultNotification(
                appContext,
                title = if (allFailed) "Download failed" else "Download finished",
                body = "\u201c${batch.folder}\u201d: $completed saved, $skipped already there, $failed failed",
                isError = allFailed,
            )
        }
    }

    private fun runPlacePodcast(jobId: String, path: String, destDir: String, idTag: String) {
        if (!isStagedPath(path)) return report(jobId, "failed", "That episode is no longer there. Download it again.")
        try {
            val dir = File(destDir)
            if (!dir.mkdirs() && !dir.isDirectory) {
                return report(jobId, "failed", "Can't create $destDir. Allow \"All files access\" for this app.")
            }
            val staged = File(path)
            val stem = staged.nameWithoutExtension.ifEmpty { idTag }
            var target = File(dir, stem + "." + staged.extension)
            if (target.exists()) target = File(dir, "$stem [$idTag]." + staged.extension)
            if (target.exists()) return report(jobId, "failed", "That episode is already downloaded.")
            val moved = staged.renameTo(target) || try {
                staged.copyTo(target, overwrite = false)
                true
            } catch (e: Exception) {
                target.delete()
                false
            }
            if (!moved) return report(jobId, "failed", "Could not move the episode into Podcasts.")
            staged.delete()
            staged.parentFile?.delete()                       // the episode's own now-empty staging folder (only if empty)
            report(jobId, "done", target.absolutePath)
        } catch (e: Exception) {
            report(jobId, "failed", SongNames.failureReason(e.message).ifEmpty { "Could not save the episode." })
        }
    }

    /** Remembers which square of the staged song's thumbnail becomes its cover. False when [path] is not a staged song. */
    /**
     * Fetches the title and track URLs of a YouTube or Spotify playlist without downloading audio.
     * Calls window.onPlaylistInfo(jobId, json) on the page when done:
     *   json = { "title": "...", "tracks": ["url1", "url2", ...] }   on success
     *   json = { "error": "..." }                                     on failure
     */
    fun fetchPlaylistInfo(jobId: String, url: String): Boolean {
        if (!begin(jobId, isDownload = false)) return false
        pool.execute {
            val error = ensureEngine()
            if (error != null) {
                report(jobId, "failed", error)
                return@execute
            }
            try {
                val out = StringBuilder()
                // Without the account first; a private playlist (or a refusal) gets one more try with it.
                for (withAccount in listOf(false, true)) {
                    val request = YoutubeDLRequest(url)
                        .addOption("--flat-playlist")
                        .addOption("--dump-single-json")
                        .addOption("--no-warnings")
                    if (withAccount) {
                        val cookies = cookiesCopy(appContext.cacheDir) ?: break
                        request.addOption("--cookies", cookies.absolutePath)
                    }
                    out.setLength(0)
                    try {
                        YoutubeDL.getInstance().execute(request, jobId) { _, _, line -> out.appendLine(line) }
                        break
                    } catch (e: YoutubeDL.CanceledException) {
                        throw e
                    } catch (e: Exception) {
                        if (withAccount || cookiesCopy(appContext.cacheDir) == null) throw e
                    }
                }
                val json = org.json.JSONObject(out.toString().trim())
                val title = json.optString("title", "Playlist")
                val entries = json.optJSONArray("entries") ?: org.json.JSONArray()
                val tracks = org.json.JSONArray()
                val titles = org.json.JSONArray()
                val artists = org.json.JSONArray()
                for (i in 0 until entries.length()) {
                    val entry = entries.optJSONObject(i) ?: continue
                    val trackUrl = entry.optString("url").takeIf { it.isNotBlank() }
                        ?: entry.optString("webpage_url").takeIf { it.isNotBlank() }
                        ?: continue
                    // yt-dlp flat entries give a bare video id for YouTube; expand it
                    val full = if (trackUrl.startsWith("http")) trackUrl
                               else "https://www.youtube.com/watch?v=$trackUrl"
                    tracks.put(full)
                    titles.put(entry.optString("title", ""))
                    artists.put((entry.optString("uploader", "").ifEmpty { entry.optString("channel", "") }).removeSuffix(" - Topic"))
                }
                val result = org.json.JSONObject()
                    .put("title", cleanFolderNameKt(title))
                    .put("tracks", tracks)
                    .put("titles", titles)
                    .put("artists", artists)
                main.post {
                    onPage("onPlaylistInfo", "${org.json.JSONObject.quote(jobId)}, ${result}")
                }
            } catch (e: YoutubeDL.CanceledException) {
                main.post {
                    onPage("onPlaylistInfo", "${org.json.JSONObject.quote(jobId)}, {\"error\":\"Stopped\"}")
                }
            } catch (e: Exception) {
                val msg = SongNames.failureReason(e.message ?: e.cause?.message).ifEmpty { "Could not read the playlist." }
                main.post {
                    onPage("onPlaylistInfo", "${org.json.JSONObject.quote(jobId)}, {\"error\":${org.json.JSONObject.quote(msg)}}")
                }
            } finally {
                synchronized(lock) { running.remove(jobId) }
            }
        }
        return true
    }

    /** Kotlin-side helper matching cleanFolderName in song-download.js (letters, digits, space _ - ( ) . & ' ,). */
    private fun cleanFolderNameKt(name: String): String =
        name.replace(Regex("[^A-Za-z0-9 _\\-().&',]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimStart('.').trimEnd('.')
            .trim()
            .take(60)
            .ifEmpty { "Playlist" }

    /** The length (ms) of a staged song, or -1. Off the main thread. */
    fun stagedLengthMs(path: String): Long = if (isStagedPath(path)) Mp3Trim.durationMs(File(path)) else -1L

    /** Cuts a staged (not yet placed) song to [startMs]..[endMs]. Null when it worked, else the message to show. Off the main thread. */
    fun trimStaged(path: String, startMs: Long, endMs: Long): String? {
        if (!isStagedPath(path)) return "That song is no longer waiting here."
        return try {
            val f = File(path)
            val total = Mp3Trim.durationMs(f)
            if (total <= 0) return "The song could not be read."
            Mp3Trim.validate(startMs, endMs, total)?.let { return it }
            Mp3Trim.trimInPlace(f, startMs, Math.min(endMs, total))
            null
        } catch (e: Exception) { e.message ?: "The song could not be cut." }
    }

    fun setCrop(path: String, x: Float, y: Float, size: Float): Boolean {
        if (!isStagedPath(path)) return false
        if (size < 0f) { crops.remove(path); return true }                // back to the whole thumbnail
        if (x.isNaN() || y.isNaN() || size.isNaN() || x < 0f || y < 0f || x > 1f || y > 1f || size < 0.05f || size > 1f) return false
        crops[path] = floatArrayOf(x, y, size)
        return true
    }

    /** Stops one running download (Podcasts: an episode of a channel that was removed); it then reports "Stopped" by itself. */
    fun cancelJob(jobId: String) {
        val running = synchronized(lock) { jobId in downloading }
        if (!running) return
        cancelled.add(jobId)
        try { YoutubeDL.getInstance().destroyProcessById(jobId) } catch (e: Exception) { /* already over */ }
    }

    /** Stops every running download; each then reports "Stopped" by itself. */
    fun cancel() {
        val ids = synchronized(lock) {
            fgServiceRunning = false
            playlistActive = false
            playlistSucceeded = 0
            playlistCancelled = true
            pendingResults.clear()
            downloading.toList()
        }
        cancelled.addAll(ids.filterNot { it.startsWith(BULK_KEY) })
        for (batch in bulkBatches) stopBatch(batch)
        jobProgress.clear()
        main.post { DownloadForegroundService.cancelAllDownloadNotifications(appContext) }
        for (id in ids) {
            try { YoutubeDL.getInstance().destroyProcessById(id) } catch (e: Exception) { /* already over */ }
        }
    }

    /** Called by MainActivity when JS reports playlist download progress (done >= total dismisses). */
    fun updatePlaylistProgress(title: String, done: Int, total: Int) {
        if (total <= 0 || done >= total) {
            val (wasActive, wasCancelled, succeeded, anyDownloading) = synchronized(lock) {
                val active = playlistActive
                val cancelledFlag = playlistCancelled
                val ok = playlistSucceeded
                playlistActive = false
                playlistTitle = ""
                playlistDone = 0
                playlistTotal = 0
                playlistSucceeded = 0
                val stillDownloading = downloading.isNotEmpty()
                if (!stillDownloading) {
                    fgServiceRunning = false
                }
                listOf(active, cancelledFlag, ok, stillDownloading)
            }
            if (anyDownloading == false) {
                main.post { DownloadForegroundService.stop(appContext) }
            } else {
                postNotificationUpdate(force = true)
            }
            if (wasActive == true && wasCancelled == false && total > 0 && done >= total) {
                val safeTitle = title.ifBlank { "Playlist" }
                val okCount = succeeded as Int
                main.post {
                    if (okCount > 0) {
                        val noun = if (okCount == 1) "song" else "songs"
                        DownloadForegroundService.postResultNotification(
                            appContext,
                            title = "Playlist downloaded",
                            body = "\u201c$safeTitle\u201d ($okCount $noun) ready to save",
                            isError = false,
                        )
                    } else {
                        DownloadForegroundService.postResultNotification(
                            appContext,
                            title = "Playlist download failed",
                            body = "No songs could be downloaded from \u201c$safeTitle\u201d",
                            isError = true,
                        )
                    }
                }
            }
            return
        }
        synchronized(lock) {
            playlistActive = true
            playlistCancelled = false
            playlistTitle = title
            playlistDone = done
            playlistTotal = total
        }
        postNotificationUpdate(force = true)
    }

    private fun begin(jobId: String, isDownload: Boolean): Boolean = synchronized(lock) {
        val fresh = running.add(jobId)
        if (fresh) {
            cancelledWhileDetached = false
        }
        if (fresh && isDownload) {
            if (downloading.isEmpty()) {
                playlistCancelled = false
                if (!playlistActive) playlistSucceeded = 0
                main.post { DownloadForegroundService.clearResultNotification(appContext) }
            }
            downloading.add(jobId)
            val state = buildNotifStateLocked()
            if (!fgServiceRunning && backgroundDownloadsEnabled) {
                fgServiceRunning = true
                main.post { DownloadForegroundService.start(appContext, state) }
            } else if (fgServiceRunning) {
                main.post { DownloadForegroundService.updateProgress(appContext, state, showInShade = true) }
            }
        }
        fresh
    }

    private fun buildNotifStateLocked(): DownloadNotifState {
        if (downloading.isEmpty()) return DownloadNotifState(active = false)
        val firstMetric = downloading.firstNotNullOfOrNull { jobProgress[it] }
        val pct = firstMetric?.percent?.let { if (it >= 0.0) it.toInt().coerceIn(0, 100) else -1 } ?: -1
        var fracSum = 0.0
        for (id in downloading) {
            val p = jobProgress[id]?.percent ?: -1.0
            if (p >= 0.0) fracSum += (p.coerceIn(0.0, 100.0) / 100.0)
        }
        return DownloadNotifState(
            active = true,
            isPlaylist = playlistActive || downloading.any { it.startsWith("pl-dl-") },
            playlistTitle = playlistTitle,
            doneCount = playlistDone,
            totalCount = playlistTotal,
            activeCount = downloading.size,
            activeFractionSum = fracSum,
            percent = pct,
            speed = firstMetric?.speed ?: "",
            etaSeconds = firstMetric?.eta ?: -1L,
            downloaded = firstMetric?.downloaded ?: "",
            totalSize = firstMetric?.total ?: "",
            isPodcast = downloading.all { it.startsWith("pod-") },
        )
    }

    private fun postNotificationUpdate(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotifUpdateMs < 400L) return
        lastNotifUpdateMs = now
        val (state, showInShade) = synchronized(lock) {
            Pair(buildNotifStateLocked(), fgServiceRunning)
        }
        main.post {
            if (!state.active || !isDownloading()) {
                DownloadForegroundService.stop(appContext)
            } else {
                DownloadForegroundService.updateProgress(appContext, state, showInShade = showInShade)
            }
        }
    }

    // ---- worker threads from here on ---------------------------------------------------

    /**
     * Unpacks and starts the bundled tools. Returns null when ready, else a message for the user.
     *
     * yt-dlp and Python are loaded once per app session: after [engineReady] is true the init call
     * is skipped entirely, so each song in a playlist batch does NOT pay the cold-start cost again.
     * This is the main reason playlist downloads were slow — every song was re-initialising the
     * Python interpreter from scratch.
     */
    @Synchronized
    private fun ensureEngine(): String? {
        if (engineReady) return null
        return try {
            YoutubeDL.getInstance().init(appContext)
            FFmpeg.getInstance().init(appContext)
            engineReady = true
            null
        } catch (e: Exception) {
            "Could not start the built-in downloader (${e.message ?: e.cause?.message ?: "unknown error"})."
        }
    }

    /**
     * The direct audio link of a YouTube video, so it can be played without downloading it. Blocking (starts yt-dlp,
     * then talks to YouTube): call off the main thread. Null when it cannot be found. Links expire after a few hours.
     */
    fun resolveStreamUrl(videoId: String): String? {
        if (ensureEngine() != null) return null
        val streamUrl = "https://www.youtube.com/watch?v=$videoId"
        fun ask(fallbackClients: Boolean, withAccount: Boolean = false): String? = try {
            val request = YoutubeDLRequest(streamUrl)
                .addOption("--no-playlist")
                .addOption("-f", "bestaudio[ext=m4a]/bestaudio")
                .addOption("--no-warnings")
                .addOption("--socket-timeout", SOCKET_TIMEOUT)
            if (fallbackClients) request.addOption("--extractor-args", FALLBACK_CLIENTS)
            if (withAccount) cookiesCopy(appContext.cacheDir)?.let { request.addOption("--cookies", it.absolutePath) }
            runWithTimeout(videoId, "stream", streamUrl, DETAILS_TIMEOUT_SEC) {
                YoutubeDL.getInstance().getInfo(request).url?.takeIf { it.startsWith("http") }
            }?.let { it }
        } catch (e: Exception) {
            DownloadLog.record(videoId, "stream", streamUrl, "${e.javaClass.simpleName}: ${e.message ?: e.cause?.message ?: "unknown"}")
            null
        }
        // Streaming never used to refresh yt-dlp, so after YouTube changed something it stayed broken until a
        // download happened to update it. Refresh here too, and once more by force when everything failed.
        refreshYtDlpIfDue()
        ask(false)?.let { return it }
        ask(true)?.let { return it }
        // The signed-in account is the last resort (age-restricted or members-only videos).
        if (cookiesCopy(appContext.cacheDir) != null) ask(false, true)?.let { return it }
        val prefs = appContext.getSharedPreferences("song_downloader", android.content.Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - prefs.getLong("ytdlpForcedAt", 0L) < 30L * 60 * 1000) return null
        prefs.edit().putLong("ytdlpForcedAt", System.currentTimeMillis()).apply()
        if (updateYtDlp() == null) return null
        return ask(false) ?: ask(true)
    }

    private fun runStage(jobId: String, url: String) {
        if (!SongNames.isWebLink(url)) return report(jobId, "failed", "That doesn't look like a web link.")
        ensureEngine()?.let { return report(jobId, "failed", it) }
        if (jobId in cancelled) return report(jobId, "failed", "Stopped")

        val runDir = File(STAGING_DIR, "s_" + UUID.randomUUID().toString().take(8))
        // Half-finished downloads (.webm, .part, thumbnails) go to a cache folder, so the music scan
        // never sees them.
        val tmpDir = File(appContext.cacheDir, "song_dl_" + UUID.randomUUID().toString().take(8))
        try {
            if (!runDir.mkdirs() && !runDir.isDirectory) {
                return report(jobId, "failed", "Can't create $STAGING_DIR. Allow \"All files access\" for this app.")
            }
            tmpDir.mkdirs()

            refreshYtDlpIfDue()          // nightly yt-dlp, see above
            // Does the video have chapters (YouTube's own, time stamps in the description, or ones stored in the video)?
            // Then it becomes a playlist with one song per chapter; otherwise it is one ordinary song, as always.
            val chapterInfo = if (jobId in longJobs) null else probeChapters(jobId, url, tmpDir)
            val error = downloadWithRetries(jobId, url, runDir, tmpDir, chapters = chapterInfo != null) { jobId in cancelled }

            if (jobId in cancelled) {
                runDir.deleteRecursively()
                return report(jobId, "failed", "Stopped")
            }
            if (error != null) {
                runDir.deleteRecursively()
                return report(jobId, "failed", explainFailure(error))
            }
            if (chapterInfo != null) return finishChapterStage(jobId, url, chapterInfo, runDir)
            val song = runDir.listFiles { f -> f.isFile && f.extension.equals("mp3", ignoreCase = true) }
                ?.maxByOrNull { it.lastModified() }
            if (song == null) {
                runDir.deleteRecursively()
                return report(jobId, "failed", "The download finished but no song file was made.")
            }
            sources[song.absolutePath] = url                       // becomes the song's source link when it is saved
            report(jobId, "done", song.absolutePath)
        } catch (e: Exception) {
            runDir.deleteRecursively()
            report(jobId, "failed", SongNames.failureReason(e.message).ifEmpty { "The download failed." })
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ---- chapters -------------------------------------------------------------------------------

    /**
     * Looks for the chapters of the video at [url] without downloading it. Null when there are none (or the lookup failed:
     * the song is then downloaded as usual, and a real problem shows up there). YouTube Music links are not asked: a song
     * from there never has chapters.
     */
    private fun probeChapters(jobId: String, url: String, tmpDir: File): Chapters.Info? {
        if (url.contains("music.youtube.com", ignoreCase = true)) return null
        for (withAccount in listOf(false, true)) {
            val request = YoutubeDLRequest(url)
                .addOption("--no-playlist")
                .addOption("--dump-single-json")
                .addOption("--skip-download")
                .addOption("--no-warnings")
                .addOption("--socket-timeout", SOCKET_TIMEOUT)
            if (withAccount) {
                val cookies = cookiesCopy(tmpDir) ?: return null
                request.addOption("--cookies", cookies.absolutePath)
            }
            val out = StringBuilder()
            // A separate bounded copy of the same lines, for the log only: the full --dump-single-json
            // text itself is one huge blob of video metadata, not a useful "what yt-dlp printed" record.
            val output = if (AppSettings.logDownloads) DownloadLog.OutputBuffer() else null
            try {
                val finished = runWithTimeout(jobId, "details", url, DETAILS_TIMEOUT_SEC, output) {
                    YoutubeDL.getInstance().execute(request, jobId) { _, _, line -> out.appendLine(line); output?.add(line) }
                }
                if (finished == null) return null   // timed out; runWithTimeout already logged and killed it
                return Chapters.parse(out.toString())
            } catch (e: YoutubeDL.CanceledException) {
                return null
            } catch (e: Exception) {
                if (jobId in cancelled) return null
                if (!needsAccount(e.message ?: e.cause?.message)) {
                    DownloadLog.record(jobId, "details", url, "${e.javaClass.simpleName}: ${e.message ?: e.cause?.message ?: "unknown"}", output?.snapshot() ?: emptyList())
                    return null
                }
            }
        }
        return null
    }

    private val chapterFileName = Regex("chapter_\\d{3}\\.mp3")

    /**
     * The chapters are downloaded and cut into files in [runDir]. Checks that every chapter has its file (one missing and the
     * whole thing is thrown away: no half playlist), keeps the video's cover, writes chapters.json for the placing step and
     * tells the wizard: "chapters" + a JSON text, or "failed".
     */
    private fun finishChapterStage(jobId: String, url: String, info: Chapters.Info, runDir: File) {
        try {
            val files = runDir.listFiles { f -> f.isFile && chapterFileName.matches(f.name) }?.sortedBy { it.name } ?: emptyList()
            if (files.size != info.chapters.size || files.any { it.length() <= 0L }) {
                runDir.deleteRecursively()
                return report(jobId, "failed",
                    "Chapter extraction failed: ${files.size} of ${info.chapters.size} chapters could be made. Nothing was added to your library.")
            }
            val full = runDir.listFiles { f -> f.isFile && f.extension.equals("mp3", true) && !chapterFileName.matches(f.name) }
                ?.maxByOrNull { it.lastModified() }
            // One cover for every chapter song: the video's thumbnail, as embedded in the full file. The full file is not kept.
            val cover = full?.let { try { Id3Tag.readCover(it) } catch (e: Exception) { null } }
            if (cover != null) File(runDir, "cover.jpg").writeBytes(cover)
            // Every song must hold exactly its chapter. A cut that is off by more than a moment (the splitter can be inexact) is
            // made again from the full file, frame by frame, before the full file goes.
            val fullMs = full?.let { Mp3Trim.durationMs(it) } ?: -1L
            if (full != null && fullMs > 0) files.forEachIndexed { i, f ->
                val c = info.chapters[i]
                val end = Math.min(c.endMs, fullMs)
                val want = end - c.startMs
                if (want < 1000) return@forEachIndexed
                val got = Mp3Trim.durationMs(f)
                if (got > 0 && Math.abs(got - want) <= 1500) return@forEachIndexed
                val fixed = File(runDir, f.name + ".fix")
                try {
                    Mp3Trim.trim(full, fixed, c.startMs, end)
                    if (fixed.length() > 0 && f.delete() && !fixed.renameTo(f)) throw java.io.IOException("could not replace the cut")
                } catch (e: Exception) { fixed.delete() }
            }
            // With "keep the full audio" on, the whole audio waits next to the chapters and is filed away when they are placed.
            if (full != null && com.scell.moonlight.player.AppSettings.keepChapterSource && fullMs > 0) {
                if (!full.renameTo(File(runDir, "source.mp3"))) full.delete()
            } else full?.delete()

            val lib = getLibrary()
            val base = SongNames.cleanFolder(info.videoTitle).ifEmpty { "Chapters" }.take(55)
            val existing = lib.findChapterPlaylist(url)
            if (existing != null && existing.optJSONObject("chapters")?.optString("sig") == info.signature) {
                runDir.deleteRecursively()
                return report(jobId, "failed", "Already downloaded: the playlist \u201c${existing.optString("name")}\u201d already has these chapters.")
            }
            val items = org.json.JSONArray()
            files.forEachIndexed { i, f ->
                val c = info.chapters[i]
                items.put(org.json.JSONObject().put("file", f.name).put("title", c.title).put("startMs", c.startMs).put("endMs", c.endMs))
            }
            File(runDir, "chapters.json").writeText(
                org.json.JSONObject().put("url", url).put("sig", info.signature).put("title", base).put("items", items).toString()
            )
            val plan = org.json.JSONObject()
                .put("dir", runDir.absolutePath).put("title", info.videoTitle).put("playlist", base).put("count", files.size)
                .put("conflict", if (existing != null) "changed" else "none")
                .put("existing", existing?.optString("name") ?: "")
            report(jobId, "chapters", plan.toString())
        } catch (e: Exception) {
            runDir.deleteRecursively()
            report(jobId, "failed", "Chapter extraction failed (${e.message ?: "unknown error"}). Nothing was added to your library.")
        }
    }

    /** True for the folder of a staged chapter download (a "s_xxxx" folder inside the staging folder that holds chapters.json). */
    private fun isStagedChapterDir(dir: File): Boolean = try {
        val root = File(STAGING_DIR).canonicalFile
        val d = dir.canonicalFile
        d.isDirectory && d.parentFile?.path == root.path && File(d, "chapters.json").isFile
    } catch (e: Exception) { false }

    /**
     * Accepts the placing of staged chapters: [mode] "create" makes a new playlist (a number is added to the name when it is
     * taken), "update" replaces the songs of the chapter playlist that was made from the same video earlier.
     */
    fun placeChapters(jobId: String, dir: String, mode: String): Boolean {
        if (!begin(jobId, isDownload = false)) return false
        pool.execute { runPlaceChapters(jobId, File(dir), mode) }
        return true
    }

    private fun runPlaceChapters(jobId: String, dir: File, mode: String) {
        if (!isStagedChapterDir(dir)) return report(jobId, "failed", "Those chapters are no longer there. Download the video again.")
        val moved = ArrayList<File>()                      // new songs already in Songs (undone on a failure)
        val aside = ArrayList<Pair<File, File>>()          // old songs set aside while updating: (original place, where they wait)
        var createdPlaylist: String? = null
        try {
            val plan = org.json.JSONObject(File(dir, "chapters.json").readText())
            val url = plan.getString("url"); val sig = plan.getString("sig"); val base = plan.getString("title")
            val items = plan.getJSONArray("items")
            val lib = getLibrary()
            if (!lib.ensureSongsDir()) return report(jobId, "failed", "Can't create ${lib.songsDir.path}. Allow \"All files access\" for this app.")
            val cover = File(dir, "cover.jpg").takeIf { it.isFile }?.readBytes()

            // The playlist: the old one (update) or a new one.
            val old = if (mode == "update") lib.findChapterPlaylist(url) else null
            val playlist: String
            val oldRefs = ArrayList<String>()
            if (old != null) {
                playlist = old.optString("name")
                val offsets = old.optJSONObject("chapters")?.optJSONObject("offsets")
                val songs = old.optJSONArray("songs")
                if (songs != null) for (i in 0 until songs.length()) {
                    val ref = songs.optJSONObject(i)?.optString("ref") ?: continue
                    if (offsets != null && offsets.has(ref)) oldRefs.add(ref)
                }
            } else {
                var name = base; var n = 2
                while (lib.findByName(name) != null) name = base.take(50) + " (" + n++ + ")"
                playlist = name
                if (!lib.create(playlist, "")) return report(jobId, "failed", "Could not make the playlist \u201c$playlist\u201d.")
                createdPlaylist = playlist
            }
            // Old chapter songs wait inside the staging folder, so their names are free for the new ones.
            for ((i, ref) in oldRefs.withIndex()) {
                val f = lib.fileFor(ref) ?: continue
                if (!f.isFile) continue
                val wait = File(dir, "old_$i.mp3")
                if (f.renameTo(wait)) aside.add(f to wait)
                else throw java.io.IOException("An old chapter song could not be set aside.")
            }

            val titles = (0 until items.length()).map { items.getJSONObject(it).getString("title") }
            val names = Chapters.songNames(titles, { SongNames.cleanSongName(it) }) { File(lib.songsDir, "$it.mp3").exists() }
            val offsets = LinkedHashMap<String, LongArray>()
            val newRefs = ArrayList<String>()
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                val stem = names[i]
                val src = File(dir, item.getString("file"))
                // Tags first, into a copy: the chapter's name, the shared cover and the video's link.
                val temp = File(dir, ".retag_$i.part")
                var source = src
                try {
                    Id3Tag.copyWith(src, temp, stem, cover, Chapters.sourceFor(url, i + 1))
                    source = temp
                } catch (e: Exception) { temp.delete() }
                val target = File(lib.songsDir, "$stem.mp3")
                val ok = source.renameTo(target) || try { source.copyTo(target, overwrite = false); true } catch (e: Exception) { target.delete(); false }
                temp.takeIf { it.exists() }?.delete()
                if (!ok) throw java.io.IOException("A chapter song could not be moved into Songs.")
                moved.add(target)
                val ref = lib.refFor(target) ?: throw java.io.IOException("A chapter song has no place in the library.")
                if (!lib.addSong(playlist, ref, stem, target.length())) throw java.io.IOException("A chapter song could not be added to the playlist.")
                newRefs.add(ref)
                offsets[ref] = longArrayOf(item.getLong("startMs"), item.getLong("endMs"))
            }
            // Updating: old chapter songs leave every playlist; the new ones come first, anything the user added stays after them.
            if (old != null) {
                val extras = (lib.findByName(playlist)?.optJSONArray("songs")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("ref") } } ?: emptyList())
                    .filter { it !in newRefs && it !in oldRefs }
                oldRefs.forEach { lib.removeSongEverywhere(it) }
                // A new song with the name of an old one has the same ref: put it back where the clean-up took it out.
                newRefs.forEachIndexed { i, r -> lib.addSong(playlist, r, names[i], File(lib.songsDir, names[i] + ".mp3").length()) }
                lib.reorder(playlist, newRefs + extras)
            }
            val kept = ChapterSources.keep(File(dir, "source.mp3"), url)          // null when it was not kept
            if (!lib.setChapters(playlist, url, sig, offsets, sharedCover = true, source = kept)) throw java.io.IOException("The playlist could not be saved.")
            ChapterSources.prune(lib.chapterSources())
            com.scell.moonlight.player.SharedCovers.invalidate()
            if (cover != null) com.scell.moonlight.player.PlaylistCoverStore.save(playlist, cover)      // the one cover, shared by the songs
            aside.forEach { it.second.delete() }
            dir.deleteRecursively()
            report(jobId, "done", moved.first().absolutePath)
        } catch (e: Exception) {
            // Undo everything: no half playlist, no stray files.
            moved.forEach { try { it.delete() } catch (x: Exception) { /* nothing to undo */ } }
            aside.forEach { (original, wait) -> try { if (wait.exists()) wait.renameTo(original) } catch (x: Exception) { /* stays staged */ } }
            createdPlaylist?.let { try { getLibrary().deleteByName(it) } catch (x: Exception) { /* nothing to undo */ } }
            report(jobId, "failed", "Could not add the chapters (${e.message ?: "unknown error"}). Nothing was changed.")
        }
    }

    data class ProgressMetrics(
        val percent: Double = -1.0,
        val eta: Long = -1L,
        val speed: String = "",
        val downloaded: String = "",
        val total: String = ""
    )

    private fun parseYtDlpLine(line: String?): ProgressMetrics {
        if (line.isNullOrBlank()) return ProgressMetrics()
        var pct = -1.0
        var eta = -1L
        var speed = ""
        var downloaded = ""
        var total = ""
        try {
            val pctMatch = Regex("""(\d+(?:\.\d+)?)\s*%""").find(line)
            if (pctMatch != null) {
                pct = pctMatch.groupValues[1].toDoubleOrNull() ?: -1.0
            }
            val sizeMatch = Regex("""([0-9.]+\s*[kKMGT]?i?B)\s+of\s+~?\s*([0-9.]+\s*[kKMGT]?i?B)""").find(line)
            if (sizeMatch != null) {
                downloaded = sizeMatch.groupValues[1]
                total = sizeMatch.groupValues[2]
            }
            val speedMatch = Regex("""at\s+([0-9.]+\s*[kKMGT]?i?B/s)""").find(line)
            if (speedMatch != null) {
                speed = speedMatch.groupValues[1]
            }
            val etaMatch = Regex("""ETA\s+([0-9:]+)""").find(line)
            if (etaMatch != null) {
                val parts = etaMatch.groupValues[1].split(":")
                eta = when (parts.size) {
                    2 -> (parts[0].toLongOrNull() ?: 0L) * 60 + (parts[1].toLongOrNull() ?: 0L)
                    3 -> (parts[0].toLongOrNull() ?: 0L) * 3600 + (parts[1].toLongOrNull() ?: 0L) * 60 + (parts[2].toLongOrNull() ?: 0L)
                    else -> -1L
                }
            }
        } catch (_: Exception) {}
        return ProgressMetrics(percent = pct, eta = eta, speed = speed, downloaded = downloaded, total = total)
    }

    /** Runs yt-dlp, updating once per session on failure and retrying with fallback player clients on bot checks. */
    private inline fun downloadWithRetries(
        jobId: String,
        url: String,
        runDir: File,
        tmpDir: File,
        chapters: Boolean = false,
        isStopped: () -> Boolean,
    ): String? {
        var error = download(jobId, url, runDir, tmpDir, chapters = chapters)
        if (error != null && !isStopped() && updateTried.compareAndSet(false, true)) {
            if (updateYtDlp() == YoutubeDL.UpdateStatus.DONE) {
                runDir.listFiles()?.forEach { it.deleteRecursively() }
                error = download(jobId, url, runDir, tmpDir, chapters = chapters)
            }
        }
        if (error != null && !isStopped() && isBotCheck(error)) {
            runDir.listFiles()?.forEach { it.deleteRecursively() }
            if (download(jobId, url, runDir, tmpDir, fallbackClients = true, chapters = chapters) == null) error = null
        }
        // Last resort: the signed-in account (needed for age-restricted, members-only or private videos, or a bot check).
        if (error != null && !isStopped() && needsAccount(error) && cookiesCopy(tmpDir) != null) {
            for (clients in listOf(false, true)) {
                runDir.listFiles()?.forEach { it.deleteRecursively() }
                if (download(jobId, url, runDir, tmpDir, fallbackClients = clients, useCookies = true, chapters = chapters) == null) { error = null; break }
                if (isStopped()) break
            }
        }
        return error
    }

    /**
     * Runs [block] (a yt-dlp call that should finish in a few seconds: details/chapter lookup, stream
     * resolve) and waits up to [timeoutSec]. If it does not return in time, the underlying process is
     * killed by jobId and null is returned instead of hanging forever (this is what used to get stuck at
     * "getting details" with no error and no way out other than force-closing the app). A real timeout is
     * also written to the on-device log via [DownloadLog], since it never reaches the normal catch block
     * below (the call that is hanging never throws by itself).
     */
    private fun <T> runWithTimeout(
        jobId: String, stageName: String, url: String, timeoutSec: Long,
        output: DownloadLog.OutputBuffer? = null, block: () -> T,
    ): T? {
        val future = pool.submit<T> { block() }
        return try {
            future.get(timeoutSec, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            try { YoutubeDL.getInstance().destroyProcessById(jobId) } catch (ignored: Exception) {}
            DownloadLog.record(jobId, stageName, url, "Timed out after ${timeoutSec}s with no response; process killed.", output?.snapshot() ?: emptyList())
            null
        } catch (e: java.util.concurrent.ExecutionException) {
            // The real exception thrown inside block(); unwrap and rethrow so existing catch(Exception)
            // logic around each call site still sees it as before.
            throw (e.cause as? Exception) ?: e
        }
    }

    /**
     * A watchdog for the real download: [touch] must be called by the caller every time yt-dlp produces a
     * new line of output (progress or otherwise). If more than [stallTimeoutSec] passes with no call to
     * [touch], the process is killed and [onStall] runs. There is no ceiling on the download's total
     * length - only on a *silent* stretch in the middle of it - so a song that is slow but still actively
     * downloading is never killed. Call [cancel] once the download finishes (success or a normal failure)
     * so the watchdog thread does not outlive the job.
     */
    private class StallWatcher(
        private val jobId: String,
        private val stallTimeoutSec: Long,
        private val onStall: () -> Unit,
    ) {
        @Volatile private var lastActivity = System.currentTimeMillis()
        @Volatile private var stopped = false
        private val thread = Thread {
            while (!stopped) {
                val quietFor = System.currentTimeMillis() - lastActivity
                if (quietFor >= stallTimeoutSec * 1000L) {
                    if (!stopped) onStall()
                    return@Thread
                }
                try { Thread.sleep(1000L) } catch (e: InterruptedException) { return@Thread }
            }
        }.apply { isDaemon = true; start() }

        fun touch() { lastActivity = System.currentTimeMillis() }
        fun cancel() { stopped = true; thread.interrupt() }
    }

    /** Runs yt-dlp once. Returns null on success, else the message to show. */
    private fun download(jobId: String, url: String, runDir: File, tmpDir: File, fallbackClients: Boolean = false, useCookies: Boolean = false, chapters: Boolean = false): String? {
        // Same settings as the old script: best audio, converted to mp3 (quality 0), metadata and
        // cover art embedded, one video only.
        val request = YoutubeDLRequest(url)
            .addOption("--no-playlist")
            .addOption("-f", "bestaudio")
            .addOption("-x")
            .addOption("--audio-format", "mp3")
            .addOption("--audio-quality", if (jobId in longJobs) PODCAST_AUDIO_QUALITY else AUDIO_QUALITY)
            .addOption("--embed-metadata")
            .addOption("--embed-thumbnail")
            .addOption("--convert-thumbnails", "jpg")
            .addOption("--trim-filenames", "180")
            // Reject any source audio track over 60 MB before downloading it.
            // This protects against very long videos (concerts, mixes) in a playlist.
            .addOption("--max-filesize", if (jobId in longJobs || chapters) PODCAST_MAX_FILESIZE else "60m")
            .addOption("-P", "home:" + runDir.absolutePath)
            .addOption("-P", "temp:" + tmpDir.absolutePath)
            .addOption("-o", "%(title)s.%(ext)s")
            .addOption("--no-warnings")
            .addOption("--socket-timeout", SOCKET_TIMEOUT)
        // A video with chapters: yt-dlp also cuts the finished mp3 into one file per chapter (chapter_001.mp3, ...), with the
        // same audio quality as any other song. A story is long, so it gets the bigger size limit above.
        if (chapters) request.addOption("--split-chapters").addOption("-o", "chapter:chapter_%(section_number)03d.%(ext)s")
        // The account's cookies are a fallback, only used on a retry (see [needsAccount]): most songs need no sign-in.
        if (useCookies) cookiesCopy(tmpDir)?.let { request.addOption("--cookies", it.absolutePath) }
        if (fallbackClients) request.addOption("--extractor-args", FALLBACK_CLIENTS)
        var lastProgressAt = 0L
        val stalled = AtomicBoolean(false)
        // Only kept when the setting is on, so a download that is not being logged does not pay for it.
        val output = if (AppSettings.logDownloads) DownloadLog.OutputBuffer() else null
        val watcher = StallWatcher(jobId, STALL_TIMEOUT_SEC) {
            stalled.set(true)
            try { YoutubeDL.getInstance().destroyProcessById(jobId) } catch (ignored: Exception) {}
            DownloadLog.record(jobId, "download", url, "No progress for ${STALL_TIMEOUT_SEC}s; process killed.", output?.snapshot() ?: emptyList())
        }
        return try {
            YoutubeDL.getInstance().execute(request, jobId) { progress: Float, etaInSeconds: Long, line: String? ->
                watcher.touch()           // any output at all counts as "still alive", not just a progress line
                output?.add(line)
                if (jobId !in cancelled) {
                    val now = System.currentTimeMillis()
                    if (now - lastProgressAt >= 120L || progress >= 99.9f) {
                        lastProgressAt = now
                        val info = parseYtDlpLine(line)
                        val finalPct = if (progress >= 0f) progress.toDouble() else info.percent
                        val finalEta = if (etaInSeconds >= 0L) etaInSeconds else info.eta
                        if (finalPct >= 0.0 || info.speed.isNotEmpty() || info.downloaded.isNotEmpty()) {
                            jobProgress[bulkParent[jobId] ?: jobId] = ProgressMetrics(
                                percent = finalPct,
                                eta = finalEta,
                                speed = info.speed,
                                downloaded = info.downloaded,
                                total = info.total,
                            )
                            postNotificationUpdate(force = false)
                            val json = JSONObject().apply {
                                put("jobId", jobId)
                                put("percent", finalPct)
                                put("eta", finalEta)
                                put("speed", info.speed)
                                put("downloaded", info.downloaded)
                                put("total", info.total)
                                put("status", "downloading")
                            }.toString()
                            main.post {
                                onPage("onSongDownloadProgress", JSONObject.quote(jobId) + ", " + json)
                            }
                        }
                    }
                }
            }
            if (stalled.get()) "The download stopped making progress and was stopped. Check your connection and try again."
            else null
        } catch (e: YoutubeDL.CanceledException) {
            if (stalled.get()) "The download stopped making progress and was stopped. Check your connection and try again." else "Stopped"
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            "Stopped"
        } catch (e: Exception) {
            val reason = SongNames.failureReason(e.message ?: e.cause?.message).ifEmpty { "The download failed." }
            DownloadLog.record(jobId, "download", url, "${e.javaClass.simpleName}: ${e.message ?: e.cause?.message ?: "unknown"}", output?.snapshot() ?: emptyList())
            reason
        } finally {
            watcher.cancel()
        }
    }

    /**
     * The library's NIGHTLY update channel (yt-dlp's builds made after every change to its master branch, with
     * the newest YouTube fixes). The channel's constant has been spelled differently between library versions
     * (NIGHTLY / _NIGHTLY, enum entry or object), so it is looked up by name: null when it is not found, and the
     * update then simply uses the library's default channel instead of the build failing.
     */
    private fun nightlyChannel(): YoutubeDL.UpdateChannel? {
        return try {
            val cls = YoutubeDL.UpdateChannel::class.java
            val fromEnum = cls.enumConstants?.firstOrNull { c -> ((c as Any) as? Enum<*>)?.name?.trimStart('_') == "NIGHTLY" }
            fromEnum
                ?: listOf("NIGHTLY", "_NIGHTLY").firstNotNullOfOrNull { n ->
                    try { cls.getField(n).get(null) as? YoutubeDL.UpdateChannel } catch (e: Exception) { null }
                }
                ?: cls.declaredClasses.firstOrNull { it.simpleName.trimStart('_') == "NIGHTLY" }?.let { k ->
                    try { k.getField("INSTANCE").get(null) as? YoutubeDL.UpdateChannel } catch (e: Exception) { null }
                }
        } catch (e: Throwable) {
            null
        }
    }

    /** Updates the bundled yt-dlp to the nightly build. The update status, or null when it could not run (offline, ...). */
    private fun updateYtDlp(): YoutubeDL.UpdateStatus? {
        return try {
            val channel = nightlyChannel()
            if (channel != null) YoutubeDL.getInstance().updateYoutubeDL(appContext, channel)
            else YoutubeDL.getInstance().updateYoutubeDL(appContext)
        } catch (e: Throwable) {
            null
        }
    }

    /**
     * YouTube changes faster than yt-dlp's stable releases, so before the first download of an app run (and at
     * most every 6 hours) the bundled yt-dlp is brought up to the latest nightly. A failed check (offline) is
     * not remembered, so the next download tries again; the download itself never waits on more than this.
     */
    private fun refreshYtDlpIfDue() {
        if (!nightlyChecked.compareAndSet(false, true)) return
        val prefs = appContext.getSharedPreferences("song_downloader", android.content.Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("ytdlpCheckedAt", 0L) < 6L * 3600 * 1000) return
        if (updateYtDlp() != null) prefs.edit().putLong("ytdlpCheckedAt", now).apply()
        else nightlyChecked.set(false)
    }

    /**
     * A throw-away copy of the cookies for one yt-dlp run, or null when there are none (or they are unusable).
     * The cookies from "Sign in to YouTube" (private app storage, see YouTubeSignIn.kt) come first, then a
     * cookies.txt you put in the Moonlight folder yourself.
     */
    private fun cookiesCopy(tmpDir: File): File? {
        return try {
            val candidates = listOf(YouTubeSignIn.cookieFile(appContext.filesDir), File(COOKIES_FILE))
            val src = candidates.firstOrNull { it.isFile && it.length() > 0L && it.length() <= 2_000_000L } ?: return null
            val copy = File(tmpDir, "cookies.txt")
            src.copyTo(copy, overwrite = true)
            copy
        } catch (e: Exception) {
            null
        }
    }

    /** The message the page shows for a failed download: the bot check gets steps to follow, the rest stays as yt-dlp said it. */
    private fun explainFailure(error: String): String {
        if (!isBotCheck(error)) return error
        val usedCookies = YouTubeSignIn.cookieFile(appContext.filesDir).isFile || File(COOKIES_FILE).isFile
        return if (usedCookies) {
            "YouTube still says \u201cSign in to confirm you\u2019re not a bot\u201d even with your sign-in. " +
                "It may have expired: open Settings, sign out of YouTube and sign in again, or try another network (VPN off), then retry."
        } else {
            "YouTube says \u201cSign in to confirm you\u2019re not a bot\u201d and refused this download. " +
                "Open Settings and sign in to YouTube once, or try another network (switch Wi\u2011Fi / mobile data, VPN off), then retry."
        }
    }

    private fun runPlace(jobId: String, path: String, name: String, folder: String) {
        val cleanedFolder = SongNames.cleanFolder(folder)
        if (!isStagedPath(path)) return report(jobId, "failed", "That song is no longer there. Download it again.")
        if (folder.isNotBlank() && cleanedFolder.isEmpty()) {
            return report(jobId, "failed", "That playlist name has no usable letters or numbers.")
        }

        // Every song lands in the one shared Songs folder. The playlist the user chose only gets a
        // REFERENCE to it (a line in the playlist's file), never a folder or a second copy.
        val lib = getLibrary()
        val staged = File(path)
        val stem = name.ifEmpty { staged.nameWithoutExtension }
        if (!lib.ensureSongsDir()) {
            return report(jobId, "failed", "Can't create ${lib.songsDir.path}. Allow \"All files access\" for this app.")
        }
        val target = File(lib.songsDir, stem + "." + staged.extension)
        if (target.exists()) {
            return report(jobId, "failed",
                "A song called \u201c$stem\u201d is already in your Songs. Change the name.")
        }

        // The song's tags are rewritten into a second file first, so a failure leaves the staged song untouched:
        // the new title (when it was given a name), the cover cut from the thumbnail (when you chose a part of it)
        // and the source link. ".part" is not an audio extension, so the music scan ignores the copy.
        // Renaming needs the new title inside the file, so a failure there stops the save; the cover and the
        // source link are extras: without a rename a failure just leaves them out.
        var source = staged
        var copy: File? = null
        val crop = crops[path]
        // The page it came from: remembered when the download finished, or, if the app was closed in between (a staged
        // song waits across restarts), the "purl" tag yt-dlp already wrote into the file.
        val sourceUrl = sources[path] ?: Id3Tag.readSourceUrl(staged)
        if (name.isNotEmpty() || crop != null || sourceUrl != null) {
            val temp = File(staged.parentFile, ".retag_" + UUID.randomUUID().toString().take(8) + ".part")
            try {
                val cover = if (crop != null) CoverCrop.crop(Id3Tag.readCover(staged), crop[0], crop[1], crop[2]) else null
                Id3Tag.copyWith(staged, temp, name.ifEmpty { null }, cover, sourceUrl)
                copy = temp
                source = temp
            } catch (e: Exception) {
                temp.delete()
                if (name.isNotEmpty()) {
                    return report(jobId, "failed", "Could not change the song's title (${e.message ?: "unknown error"}).")
                }
            }
        }

        val moved = source.renameTo(target) || try {         // renameTo is an instant move on the same storage
            source.copyTo(target, overwrite = false)
            true
        } catch (e: Exception) {
            target.delete()
            false
        }
        copy?.let { if (it.exists()) it.delete() }
        if (!moved) return report(jobId, "failed", "Could not move the song into Songs.")

        if (cleanedFolder.isEmpty()) addToUnsorted(target, stem)

        // Register the song with the playlist. If that fails, undo the move so the staged song is back
        // and "Try again" works (a leftover copy in Songs would make the retry say "already there").
        if (cleanedFolder.isNotEmpty()) {
            val ref = lib.refFor(target)
            val added = try {
                lib.migrateFolder(cleanedFolder)              // an old folder playlist keeps its songs
                ref != null && lib.addSong(cleanedFolder, ref, stem, target.length())
            } catch (e: Exception) {
                false
            }
            if (!added) {
                if (!staged.exists()) {
                    if (!target.renameTo(staged)) {
                        try { target.copyTo(staged, overwrite = false); target.delete() } catch (e: Exception) { /* the song stays in Songs */ }
                    }
                } else {
                    target.delete()
                }
                return report(jobId, "failed", "Could not add the song to \u201c$cleanedFolder\u201d. Try again.")
            }
        }

        crops.remove(path)
        sources.remove(path)
        staged.delete()
        staged.parentFile?.delete()                           // the song's own now-empty staging folder (only if empty)
        report(jobId, "done", target.absolutePath)
    }

    /** Hands a result to the main thread; the page hears about it there. */
    private fun report(jobId: String, status: String, message: String) {
        main.post { finish(jobId, status, message) }
    }

    private fun finish(jobId: String, status: String, message: String) {
        jobProgress.remove(jobId)
        val nativeCb = nativeListeners.remove(jobId)
        longJobs.remove(jobId)
        val (mine, noMoreDownloads, cb, ready) = synchronized(lock) {
            downloading.remove(jobId)
            val mine = running.remove(jobId)
            if (mine && jobId.startsWith("pl-dl-") && status == "done") {
                playlistSucceeded++
            }
            val empty = downloading.isEmpty()
            if (empty) {
                fgServiceRunning = false
            }
            if (mine && nativeCb == null && (statusCallback == null || !jsReady)) {
                pendingResults.add(Triple(jobId, status, message))
            }
            listOf(mine, empty, statusCallback, jsReady)
        }
        @Suppress("UNCHECKED_CAST")
        val callback = cb as? ((String, String, String) -> Unit)
        cancelled.remove(jobId)
        if (mine != true) {
            if (noMoreDownloads == true) {
                main.post { DownloadForegroundService.stop(appContext) }
            }
            return                    // a late or repeated answer changes nothing
        }
        if (nativeCb != null) {
            nativeCb(status, message)
        } else if (callback != null && ready == true) {
            callback(jobId, status, message)
        }

        // Stop the foreground service immediately when the last download finishes.
        if (noMoreDownloads == true) {
            main.post { DownloadForegroundService.stop(appContext) }
        } else {
            postNotificationUpdate(force = true)
        }

        // Post a brief result notification for single-song downloads (never for cancelled jobs or playlist items).
        postSongResultNotification(jobId, status, message)
    }

    /** Posts a brief notification for a completed or failed single-song download. */
    private fun postSongResultNotification(jobId: String, status: String, message: String) {
        // Only for single-song stage jobs (s1, s2, ... or legacy dl-*), not place jobs or playlist items.
        val isSingleStage = jobId.startsWith("dl-") ||
            (jobId.length >= 2 && jobId[0] == 's' && jobId[1].isDigit())
        if (!isSingleStage) return
        if (status == "failed" && message == "Stopped") return
        val title = when (status) {
            "done"   -> "Song downloaded"
            "chapters" -> "Chapters downloaded"
            "failed" -> "Download failed"
            else     -> return
        }
        val songName = if (status == "done") {
            try { File(message).nameWithoutExtension } catch (e: Exception) { "" }
        } else ""
        val body = when {
            status == "failed"    -> message.take(120)
            songName.isNotBlank() -> "\u201c$songName\u201d ready to save"
            else                  -> "Tap to open Moonlight"
        }
        DownloadForegroundService.postResultNotification(
            appContext,
            title = title,
            body = body,
            isError = (status == "failed"),
        )
    }
}
