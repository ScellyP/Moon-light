package com.scell.moonlight.player

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import com.scell.moonlight.PlaybackService
import com.scell.moonlight.ReplayGainReader
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * The native UI's handle on playback: owns the [PlayQueue], talks to PlaybackService through a Media3
 * MediaController (exactly like the WebView UI does) and publishes everything in [state].
 *
 * Like the WebView player, the service only ever holds ONE item; the queue lives here. All calls must be
 * made on the main thread.
 *
 * Crossfade and ReplayGain volume normalisation are here (settings in AppSettings). Not ported yet (they live in
 * the WebView player): A-B repeat, sleep timer, resume position, shuffle-round persistence.
 */
object PlayerController {

    val state = PlayerState()

    private val queue = PlayQueue()
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    private var controller: MediaController? = null
    private var connecting = false
    private var tracksById: Map<String, Track> = emptyMap()
    private var appContext: Context? = null
    /** The volume ReplayGain asks for; the sleep timer's fade-out scales it. */
    private var gainVolume = 1f
    private var resumeFor: Pair<String, Long>? = null
    private var saveTick = 0

    /** A library song or a YouTube Music one. */
    private fun find(id: String): Track? = tracksById[id] ?: YtStream.track(id) ?: PodcastHub.track(id)
    private var tracksByUri: Map<String, Track> = emptyMap()
    private var loadToken = 0
    private var lastShuffleStart = 0L
    private var lastToggleShuffle = 0L

    // ---- connection -------------------------------------------------------------------------------

    fun connect(context: Context) {
        if (controller != null || connecting) return
        connecting = true
        val app = context.applicationContext
        appContext = app
        ArtworkLoader.init(app.cacheDir)         // fitted cover copies are kept there
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val future = MediaController.Builder(app, token).buildAsync()
        future.addListener({
            connecting = false
            try {
                val c = future.get()
                controller = c
                c.addListener(listener)
                state.connected = true
                watchVolume(app)
                syncFromService()
                tryStartupPlay()
            } catch (e: Exception) {
                // Service could not be reached: the screens simply stay disconnected.
            }
        }, MoreExecutors.directExecutor())
    }

    private var watchingVolume = false

    /** Pauses the music when the media volume is turned all the way down (songs and podcasts alike). It never resumes by itself. */
    private fun watchVolume(app: Context) {
        if (watchingVolume) return
        watchingVolume = true
        val am = app.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return
        var last = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        fun check() {
            val v = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
            val wentToZero = v == 0 && last != 0
            last = v
            if (!wentToZero || !AppSettings.pauseAtZeroVolume) return
            val c = controller ?: return
            if (c.isPlaying) c.pause()
        }
        try {
            val filter = android.content.IntentFilter("android.media.VOLUME_CHANGED_ACTION")
            val receiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: android.content.Intent?) {
                    if (intent?.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) == android.media.AudioManager.STREAM_MUSIC) handler.post { check() }
                }
            }
            if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else app.registerReceiver(receiver, filter)
        } catch (e: Exception) { /* the volume observer below still works */ }
        // Some phones do not send that broadcast (Bluetooth volume, for one): the system settings change as well.
        try {
            app.contentResolver.registerContentObserver(
                android.provider.Settings.System.CONTENT_URI, true,
                object : android.database.ContentObserver(handler) { override fun onChange(selfChange: Boolean) { check() } },
            )
        } catch (e: Exception) { }
    }

    /** Notification / lock-screen / headset Next and Previous reach the queue through this. */
    fun attachMediaButtons() {
        PlaybackService.queueNavigationListener = object : PlaybackService.QueueNavigationListener {
            override fun onSkipToNext() { handler.post { next() } }
            override fun onSkipToPrevious() { handler.post { previous() } }
        }
    }

    /** Every playlist name in the library, sorted: the choices of the autoplay blacklist. */
    fun playlistNames(): List<String> =
        tracksById.values.flatMap { it.playlists }.filter { it.isNotBlank() }.distinctBy { it.lowercase() }.sortedBy { it.lowercase() }

    fun setLibrary(tracks: List<Track>) {
        tracksById = tracks.associateBy { it.id }
        tracksByUri = tracks.associateBy { it.uri }
        syncFromService()
        restoreResume()
        if (tracks.isNotEmpty()) libraryReady = true
        tryStartupPlay()
    }

    // ---- music that starts by itself --------------------------------------------------------------

    private var libraryReady = false
    private var startupDone = false

    /**
     * Once per launch, when both the library and the player are ready: with Bluetooth audio connected (headphones,
     * speaker, car) the remembered song starts on its own. Never on a later rescan or when the app is just brought back.
     */
    private fun tryStartupPlay() {
        if (startupDone || !libraryReady || controller == null) return
        startupDone = true
        val ctx = appContext ?: return
        val c = controller ?: return
        if (!AppSettings.btAutoStart || c.isPlaying || state.currentTrack == null) return
        if (!isBluetoothAudioConnected(ctx)) return
        // A song that belongs only to playlists on the blacklist (Settings > Playback) is left alone.
        val lists = state.currentTrack?.playlists.orEmpty()
        if (lists.isNotEmpty() && lists.all { it in AppSettings.autoplayBlacklist }) return
        handler.post { togglePlay() }
    }

    private fun isBluetoothAudioConnected(ctx: Context): Boolean = try {
        val am = ctx.getSystemService(android.media.AudioManager::class.java)
        am != null && am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).any {
            when (it.type) {
                android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> true
                android.media.AudioDeviceInfo.TYPE_HEARING_AID -> android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P
                android.media.AudioDeviceInfo.TYPE_BLE_HEADSET, android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER -> android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
                else -> false      // the phone-call link (SCO) is for calls, not for listening
            }
        }
    } catch (e: Exception) { false }

    /** A song that is already playing (started from the WebView UI, or before the app was closed). */
    private fun syncFromService() {
        val c = controller ?: return
        if (state.currentTrack != null) return
        val id = c.currentMediaItem?.mediaId ?: return
        val track = tracksByUri[id] ?: return
        state.currentTrack = track
        state.isPlaying = c.isPlaying
        state.durationMs = (track.durationSec * 1000).toLong()
        state.positionMs = c.currentPosition.coerceAtLeast(0L)
        if (c.isPlaying) startTicker()
    }

    // ---- commands ---------------------------------------------------------------------------------

    /** Plays [startId] and queues [ids] (the visible list) around it. */
    fun play(ids: List<String>, startId: String) {
        if (VolumeGuard.refuse(appContext)) return          // media volume is 0: nothing starts
        queue.buildFrom(ids, startId)
        if (!queue.shuffle) queue.jumpTo(startId)
        queue.current?.let { load(it) }
    }

    /** Plays [startId] (not in the library: a podcast episode, say) starting [ms] into it. */
    fun playFrom(ids: List<String>, startId: String, ms: Long) {
        resumeFor = startId to ms
        PodcastHub.played(startId)
        play(ids, startId)
    }

    /** Plays YouTube Music songs ([ids] are "yt:..." ids) straight from the network, from [startId] on. */
    fun playOnline(ids: List<String>, startId: String) = play(ids, startId)

    /** The shuffle button on a song list: a fresh shuffle of [ids] that does not open with the song just played. */
    fun startShuffle(ids: List<String>) {
        if (VolumeGuard.refuse(appContext)) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastShuffleStart < 600) return        // a double tap must not restart the shuffle twice
        lastShuffleStart = now
        val first = queue.startNewShuffle(ids, state.currentTrack?.id) ?: return
        publishQueue()
        load(first)
    }

    fun togglePlay() {
        val c = controller ?: return
        if (loadingStream && !c.isPlaying) return      // the chosen song is still loading; it starts by itself
        if (!c.isPlaying && VolumeGuard.refuse(appContext)) return      // Play at volume 0 is refused; Pause always works
        if (c.isPlaying) {
            c.pause()
        } else if (c.currentMediaItem != null && c.playbackState != Player.STATE_ENDED) {
            c.play()
        } else {
            queue.current?.let { load(it) }
        }
    }

    fun next() {
        if (VolumeGuard.refuse(appContext)) return
        if (!state.nextReady) {
            appContext?.let { android.widget.Toast.makeText(it, "Getting the next song ready...", android.widget.Toast.LENGTH_SHORT).show() }
            prefetchAhead()         // in case the last try failed: ask again
            return
        }
        val id = queue.advance(ignoreRepeatOne = true) ?: return
        load(id)
    }

    fun previous() {
        val c = controller
        if (c != null && c.currentPosition > 3000) {      // past ~3 s: restart this song, as every player does
            seekTo(0)
            return
        }
        if (VolumeGuard.refuse(appContext)) return      // another song would start: refused at volume 0
        queue.previous()?.let { load(it) }
    }

    /** The cover pager landed on position [index] of the play order. */
    fun playIndex(index: Int) {
        if (index == queue.index) return
        if (VolumeGuard.refuse(appContext)) return
        queue.seekIndex(index)?.let { load(it) }
    }

    fun trackById(id: String): Track? = find(id)

    fun seekTo(ms: Long) {
        controller?.seekTo(ms)
        state.positionMs = ms
    }

    fun toggleShuffle() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastToggleShuffle < 250) return
        lastToggleShuffle = now
        queue.setShuffle(!queue.shuffle, state.currentTrack?.id)
        publishQueue()
    }

    fun cycleRepeat() {
        queue.cycleRepeat()
        publishQueue()
    }

    /** "Play on loop": plays the song (within [contextIds]) and turns repeat-one on; again turns it off. */
    fun loopSong(id: String, contextIds: List<String>): Boolean {
        val looping = state.currentTrack?.id == id && state.repeat == Repeat.ONE
        if (looping) {
            var n = 0
            while (state.repeat != Repeat.OFF && n++ < 3) cycleRepeat()
            return false
        }
        if (state.currentTrack?.id != id) play(if (id in contextIds) contextIds else listOf(id), id)
        var n = 0
        while (state.repeat != Repeat.ONE && n++ < 3) cycleRepeat()
        return true
    }

    /** "Add to Queue": plays right after the current song. */
    fun addNext(id: String): Boolean {
        if (find(id) == null) return false
        val ok = queue.addNext(id)
        publishQueue()
        return ok
    }

    /** Drag and drop in the queue sheet. */
    fun moveInQueue(from: Int, to: Int) {
        if (queue.move(from, to)) { publishQueue(); prefetchAhead() }
    }

    /** Removes a song from the queue (not the one playing). */
    fun removeFromQueue(id: String): Boolean {
        val ok = queue.remove(id)
        publishQueue()
        prefetchAhead()
        return ok
    }

    // ---- internals --------------------------------------------------------------------------------

    /** A streamed song is still being looked up: Play must not bring the previous song back meanwhile. */
    @Volatile private var loadingStream = false

    /** A song was chosen and has not been handed to the player yet: the old one may still be playing and must not move the queue. */
    @Volatile private var loadPending = false

    /** Applies the channel's speed to the episode playing now (after it was changed in the channel options). */
    fun refreshSpeed() {
        val c = controller ?: return
        c.setPlaybackSpeed(PodcastHub.speedFor(state.currentTrack?.id))
    }

    private fun load(id: String) {
        val track = find(id) ?: return
        val c = controller ?: return
        enter(track)
        // A stream needs a moment to be found: stop the old song now, so the screen and the sound agree meanwhile.
        // The old item is dropped as well: otherwise Play (also the one on the notification) would resume the previous song.
        // Also when the link is already known: the cover is still fetched from the network, and the old song must not play on meanwhile.
        val waiting = YtStream.isOnline(track.id)
        if (waiting) { PlaybackService.crossfade?.cancel(); c.pause(); c.clearMediaItems() }
        loadingStream = waiting
        state.loading = waiting

        val myToken = ++loadToken
        loadPending = true
        worker.execute {
            val loaded = try {
                val l = if (YtStream.isOnline(track.id)) appContext?.let { YtStream.resolve(it, track.id) } else null
                // A cover that is slow to arrive must not hold the song back: the song starts without it (and the cover is kept for next time).
                val a = if (waiting) artWithin(track.id, 1500) else ArtworkLoader.load(track.id)
                Triple(l, a, computeGain(track.id))
            } catch (e: Exception) { null }
            if (loaded == null) {
                handler.post { if (myToken == loadToken) { loadPending = false; loadingStream = false; state.loading = false } }
                return@execute
            }
            val (link, art, gain) = loaded
            handler.post {
                if (myToken != loadToken) return@post       // a newer song was picked meanwhile
                loadPending = false
                loadingStream = false
                state.loading = false
                if (YtStream.isOnline(track.id) && link == null) {
                    appContext?.let { android.widget.Toast.makeText(it, "Could not stream \"${track.title}\"", android.widget.Toast.LENGTH_SHORT).show() }
                    c.pause()
                    return@post
                }
                PlaybackService.crossfade?.cancel()
                c.setMediaItem(buildItem(track, art, link))
                gainVolume = gain.volume.coerceIn(0f, 1f)
                c.volume = gainVolume
                c.setPlaybackSpeed(PodcastHub.speedFor(track.id))
                resumeFor?.let { (rid, ms) -> if (rid == track.id && ms > 0) c.seekTo(ms); resumeFor = null }
                PlaybackService.effects?.setBoostDb(gain.boostDb)
                c.prepare()
                c.play()
            }
        }
        prefetchAhead()
    }

    private val prefetcher = Executors.newSingleThreadExecutor()
    private val artFetcher = Executors.newCachedThreadPool()

    /** The cover of [id], or null when it takes longer than [ms] (the fetch carries on and fills the cache). */
    private fun artWithin(id: String, ms: Long): ByteArray? = try {
        artFetcher.submit<ByteArray?> { ArtworkLoader.load(id) }.get(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
    } catch (e: Exception) { null }

    /** Gets the links of the next few streamed songs ready in the background, so Next starts them without a wait. */
    private fun prefetchAhead() {
        refreshNextReady()
        val ctx = appContext ?: return
        val ahead = (1..3).mapNotNull { queue.order.getOrNull(queue.index + it) } + listOfNotNull(queue.peekNext())
        val ids = ahead.filter { YtStream.isOnline(it) && !YtStream.hasLink(it) }.distinct()
        if (ids.isEmpty()) return
        prefetcher.execute {
            for (id in ids) {
                val ok = try { YtStream.resolve(ctx, id) != null } catch (e: Exception) { false }
                handler.post {
                    refreshNextReady()
                    if (!ok) handler.postDelayed({ prefetchAhead() }, 5000)     // no link yet (offline?): try again shortly
                }
            }
        }
    }

    private fun refreshNextReady() {
        val n = queue.peekNext()
        state.nextReady = n == null || !YtStream.isOnline(n) || YtStream.hasLink(n)
    }

    /** The song that is now current: screen state, queue bookkeeping, history. */
    private fun enter(track: Track) {
        state.currentTrack = track
        state.positionMs = 0
        state.durationMs = (track.durationSec * 1000).toLong()
        xfArmedFor = null
        state.loopStartMs = null
        state.loopEndMs = null
        queue.noteStarted(track.id)
        publishQueue()
        saveResume()
        SongMemory.recordPlayed(track)
        YtSync.played(track)
    }

    // ---- volume normalisation (ReplayGain) --------------------------------------------------------

    private class Gain(val volume: Float, val boostDb: Float)
    private val noTags = ReplayGainReader.Result(null, null, null, null)
    private val tagCache = ConcurrentHashMap<String, ReplayGainReader.Result>()

    /** What the song's own ReplayGain tags ask for under the current mode. Reads the file: call off the main thread. */
    private fun computeGain(id: String): Gain {
        if (YtStream.isOnline(id)) return Gain(1f, 0f)
        val mode = AppSettings.gainMode
        if (mode == "off") return Gain(1f, 0f)
        val m = LoudnessStore.get(File(id))
        if (m != null) {
            val use = (if (mode == "album") LoudnessWorker.albumLoudness(id) else null) ?: LoudnessMeter.Result(m.lufs, m.peakDb)
            var db = AppSettings.targetLufs - use.lufs
            // Quiet/Normal keep peaks under -1 dB; Loud may go past it, the limiter (LoudnessEnhancer) catches the rest.
            if (AppSettings.preventClipping) db = minOf(db, (if (AppSettings.loudLevel == "loud") 2.0 else -1.0) - use.peakDb)
            db = db.coerceIn(-24.0, 12.0)
            return Gain(if (db < 0) Math.pow(10.0, db / 20.0).toFloat() else 1f, if (db > 0) db.toFloat() else 0f)
        }
        LoudnessWorker.measureSoon(id)
        val rg = tagCache.getOrPut(id) { (try { ReplayGainReader.read(File(id)) } catch (e: Exception) { null }) ?: noTags }
        val t = rg.trackDb
        val a = rg.albumDb
        val useAlbum = if (mode == "album") a != null else t == null && a != null
        var db = (if (useAlbum) a else t) ?: return Gain(1f, 0f)
        var peak = if (useAlbum) rg.albumPeak else rg.trackPeak
        if (peak == null || peak <= 0.0) peak = if (useAlbum) rg.trackPeak else rg.albumPeak
        if (AppSettings.preventClipping && peak != null && peak > 0.0) db = minOf(db, -20.0 * Math.log10(peak))
        db = db.coerceIn(-24.0, 12.0)
        return Gain(if (db < 0) Math.pow(10.0, db / 20.0).toFloat() else 1f, if (db > 0) db.toFloat() else 0f)
    }

    private fun applyGain(c: MediaController, g: Gain) {
        val xf = PlaybackService.crossfade
        gainVolume = g.volume.coerceIn(0f, 1f)
        if (xf != null && xf.isActive()) xf.setInGain(g.volume) else c.volume = gainVolume
        PlaybackService.effects?.setBoostDb(g.boostDb)
    }

    /** The normalisation setting changed: apply it to the song playing now. */
    fun refreshGain() {
        val id = state.currentTrack?.id ?: return
        worker.execute {
            val gain = computeGain(id)
            handler.post {
                val c = controller ?: return@post
                if (state.currentTrack?.id == id) applyGainSmooth(c, gain, id)
            }
        }
    }

    /** A correction that arrives mid-song (the song finished measuring): slide the volume over half a second. */
    private fun applyGainSmooth(c: MediaController, g: Gain, id: String) {
        val xf = PlaybackService.crossfade
        val target = g.volume.coerceIn(0f, 1f)
        if (xf != null && xf.isActive()) { applyGain(c, g); return }
        val start = c.volume
        gainVolume = target
        PlaybackService.effects?.setBoostDb(g.boostDb)
        for (i in 1..10) handler.postDelayed({
            if (state.currentTrack?.id == id && controller === c) c.volume = start + (target - start) * i / 10f
        }, i * 50L)
    }

    // ---- crossfade --------------------------------------------------------------------------------

    private var xfArmedFor: String? = null
    private var xfBusy = false

    /** Called from the position ticker: when the song is within the fade window of its end, hand the next one over. */
    private fun maybeCrossfade(c: MediaController, durationMs: Long) {
        val secs = AppSettings.crossfadeSeconds
        val cur = state.currentTrack ?: return
        if (secs <= 0 || xfBusy || xfArmedFor == cur.id || !state.isPlaying || durationMs <= 0) return
        if (queue.repeat == Repeat.ONE || SleepTimer.minutes == SleepTimer.END_OF_TRACK || state.loopEndMs != null) return
        val sec = minOf(secs.toDouble(), durationMs / 2000.0)
        SleepTimer.remainingMs()?.let { if (it < ((sec + 20) * 1000).toLong()) return }     // the timer is about to fade the music out
        val remainingMs = durationMs - c.currentPosition
        if (remainingMs <= 0 || remainingMs > ((sec + 0.5) * 1000).toLong()) return
        val nextId = queue.peekNext() ?: return
        val next = find(nextId) ?: return
        if (YtStream.isOnline(nextId) || YtStream.isOnline(cur.id)) return     // streamed songs are not crossfaded
        xfArmedFor = cur.id
        xfBusy = true
        val myToken = ++loadToken
        worker.execute {
            val art = ArtworkLoader.load(next.id)
            val outGain = computeGain(cur.id)
            val inGain = computeGain(next.id)
            handler.post {
                xfBusy = false
                if (myToken != loadToken || state.currentTrack?.id != cur.id) return@post     // the user picked something else
                val id = queue.advance() ?: return@post
                val now = find(id) ?: return@post
                enter(now)
                val item = buildItem(now, if (now.id == next.id) art else null)
                val xf = PlaybackService.crossfade
                PlaybackService.effects?.setBoostDb(inGain.boostDb)
                if (xf != null) {
                    xf.start(item, sec, outGain.volume.toDouble(), inGain.volume.toDouble())
                } else {
                    gainVolume = inGain.volume.coerceIn(0f, 1f)
                    c.setMediaItem(item); c.volume = gainVolume; c.prepare(); c.play()
                }
            }
        }
    }

    private fun buildItem(track: Track, art: ByteArray?, link: String? = null): MediaItem {
        val meta = MediaMetadata.Builder()
            .setTitle(track.title.ifBlank { null })
            .setArtist(track.artist.ifBlank { null })
            .setAlbumTitle(track.album.ifBlank { null })
        if (art != null) meta.setArtworkData(art, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
        return MediaItem.Builder()
            .setUri(link ?: track.uri)
            .setMediaId(track.uri)
            .setMediaMetadata(meta.build())
            .build()
    }

    private fun publishQueue() {
        state.shuffle = queue.shuffle
        state.repeat = queue.repeat
        state.queueIndex = queue.index
        state.queueSize = queue.order.size
        state.queueIds = queue.order
        refreshNextReady()
        scheduleSaveQueue()
    }

    // ---- the queue survives closing the app: order, shuffle round, shuffle and repeat ---------------------

    private val saveQueueRunnable = Runnable { saveQueue() }

    private fun scheduleSaveQueue() {
        handler.removeCallbacks(saveQueueRunnable)
        handler.postDelayed(saveQueueRunnable, 1500)
    }

    private fun saveQueue() {
        val snap = queue.snapshot()
        fun keep(l: List<String>) = l.filter { !YtStream.isOnline(it) }.joinToString("\n")
        resumePrefs()?.edit()
            ?.putString("q_orig", keep(snap.original))?.putString("q_order", keep(snap.order))?.putString("q_played", keep(snap.played))
            ?.putBoolean("q_shuffle", snap.shuffle)?.putString("q_repeat", snap.repeat.name)?.apply()
    }

    private fun savedList(p: android.content.SharedPreferences, key: String): List<String> =
        (p.getString(key, "") ?: "").split('\n').filter { it.isNotEmpty() }

    private fun onEnded() {
        // The old song ran out while the chosen one was still being fetched: the queue has already moved on.
        if (loadPending) return
        // An episode counts as finished only when it really played to its end (not after a stray "ended" from the player).
        val c = controller
        val dur = c?.duration ?: -1L
        val reachedEnd = c == null || dur <= 0 || c.currentPosition >= dur - 3000
        if (reachedEnd) state.currentTrack?.id?.let { PodcastHub.finish(it) }
        if (SleepTimer.minutes == SleepTimer.END_OF_TRACK) { SleepTimer.clear(); return }     // sleep timer: this was that song
        val id = queue.advance() ?: return       // end of queue with repeat off: stay stopped
        load(id)
    }

    private val ticker = object : Runnable {
        override fun run() {
            val c = controller ?: return
            state.positionMs = c.currentPosition.coerceAtLeast(0L)
            val d = c.duration
            if (d > 0) state.durationMs = d
            applySleepTimer(c)
            applyLoop(c)
            maybeCrossfade(c, if (d > 0) d else state.durationMs)
            if (++saveTick >= 16) { saveTick = 0; saveResume(); state.currentTrack?.id?.let { PodcastHub.progress(it, state.positionMs, state.durationMs) } }
            if (state.isPlaying) handler.postDelayed(this, 300)
        }
    }

    /** The minute modes: fade the volume out over the last 20 s, then pause. */
    private fun applySleepTimer(c: MediaController) {
        val left = SleepTimer.remainingMs() ?: return
        if (left <= 0) {
            PlaybackService.crossfade?.cancel()
            c.volume = gainVolume          // back to normal for the next time
            c.pause()
            SleepTimer.clear()
        } else if (left <= SleepTimer.FADE_MS && PlaybackService.crossfade?.isActive() != true) {
            c.volume = gainVolume * (left.toFloat() / SleepTimer.FADE_MS)
        }
    }

    // ---- A-B repeat -------------------------------------------------------------------------------

    /** The "A-B repeat" row: first tap sets A, second sets B (the loop starts), third clears it. */
    fun cycleLoop() {
        val pos = (controller?.currentPosition ?: state.positionMs).coerceAtLeast(0L)
        when {
            state.loopStartMs == null -> state.loopStartMs = pos
            state.loopEndMs == null -> if (pos > state.loopStartMs!! + 500) state.loopEndMs = pos
            else -> { state.loopStartMs = null; state.loopEndMs = null }
        }
    }

    private fun applyLoop(c: MediaController) {
        val a = state.loopStartMs ?: return
        val b = state.loopEndMs ?: return
        if (c.currentPosition >= b) { c.seekTo(a); state.positionMs = a }
    }

    // ---- resume position --------------------------------------------------------------------------

    private fun resumePrefs() = appContext?.getSharedPreferences("moonlight_resume", Context.MODE_PRIVATE)

    /** Remembers the song and the place in it, so the app can pick up there after a restart. */
    private fun saveResume() {
        val t = state.currentTrack ?: return
        if (YtStream.isOnline(t.id)) return
        resumePrefs()?.edit()?.putString("id", t.id)?.putLong("ms", state.positionMs)?.apply()
    }

    /** After a restart: shows the last song, paused, at the place it stopped; play carries on from there. */
    private fun restoreResume() {
        if (state.currentTrack != null) return
        val p = resumePrefs() ?: return
        val id = p.getString("id", null) ?: return
        val track = tracksById[id] ?: return
        val ms = p.getLong("ms", 0L)
        state.currentTrack = track
        state.durationMs = (track.durationSec * 1000).toLong()
        state.positionMs = ms
        val saved = savedList(p, "q_order")
        if (saved.isNotEmpty() && id in saved) {
            queue.restore(
                PlayQueue.Snapshot(
                    savedList(p, "q_orig"), saved, savedList(p, "q_played"), p.getBoolean("q_shuffle", false),
                    try { Repeat.valueOf(p.getString("q_repeat", "OFF") ?: "OFF") } catch (e: Exception) { Repeat.OFF },
                ),
                tracksById.keys, id,
            )
        } else {
            queue.buildFrom(listOf(id), id)
            queue.jumpTo(id)
        }
        publishQueue()
        resumeFor = id to ms
    }

    private fun startTicker() {
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    private var errorStreak = 0

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            state.isPlaying = isPlaying
            if (isPlaying) errorStreak = 0
            if (isPlaying) startTicker() else { handler.removeCallbacks(ticker); saveResume() }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val c = controller ?: return
            if (playbackState == Player.STATE_READY && c.duration > 0) state.durationMs = c.duration
            if (playbackState == Player.STATE_ENDED) onEnded()
        }

        override fun onPlayerError(error: PlaybackException) {
            // A streamed song whose link was refused is tried once more the thorough way before it is skipped.
            state.currentTrack?.id?.let { cur ->
                if (YtStream.isOnline(cur) && YtStream.invalidate(cur)) { load(cur); return }
            }
            // A file that cannot be played is skipped, as in the WebView player. When every song in a row fails (files
            // gone, no network) with repeat on, stop instead of cycling through the queue for ever.
            if (++errorStreak > maxOf(queue.order.size, 1)) { errorStreak = 0; return }
            val id = queue.advance(ignoreRepeatOne = true) ?: return
            load(id)
        }
    }
}
