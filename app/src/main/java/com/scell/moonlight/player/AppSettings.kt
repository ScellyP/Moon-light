package com.scell.moonlight.player

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The on/off choices of the Settings screen (the classic "appSettings" feature). Stored in the app's own
 * preferences; every value is Compose state, so screens react the moment a switch flips.
 */
object AppSettings {
    private var prefs: SharedPreferences? = null

    var userName by mutableStateOf("")
        private set
    var starPattern by mutableStateOf(true)
        private set
    var animatedSky by mutableStateOf(true)
        private set
    var randomComets by mutableStateOf(true)
        private set
    var coverTint by mutableStateOf(true)
        private set
    /** Start the remembered song by itself when the app opens with Bluetooth audio connected. */
    /** How many unlistened episodes each podcast channel shows (1 to 10, 3 by default). */
    var podcastShown by mutableStateOf(3)
        private set
    /** What the share button sends: "file" (the song file), "link" (its YouTube link) or "name" (title and artist as text). */
    var shareMode by mutableStateOf("file")
        private set
    var btAutoStart by mutableStateOf(true)
        private set
    /** Songs and podcasts pause when the phone's media volume is turned all the way down. */
    var pauseAtZeroVolume by mutableStateOf(true)
        private set
    /** Chapter videos: keep the whole audio so a chapter song can be cut anywhere on the video's timeline (uses more storage). */
    var keepChapterSource by mutableStateOf(false)
        private set
    /** The light theme (the classic app's "Light mode"): fixed light colours, no cover tint. */
    var lightMode by mutableStateOf(false)
        private set
    /** The accent colour chosen in Settings > Colours, as ARGB; 0 = the default for the theme / cover. */
    var accentColor by mutableStateOf(0)
        private set
    var backgroundDownloads by mutableStateOf(true)
        private set
    /** Writes failed/stuck downloads, with the yt-dlp output that led to them, to Moonlight/download-errors.log. */
    var logDownloads by mutableStateOf(false)
        private set
    /** Crossfade length in seconds, 0 = off (the classic slider: 0 to 12). */
    var crossfadeSeconds by mutableStateOf(0)
        private set
    /** Volume normalisation by ReplayGain tags: "off", "track" or "album". */
    var gainMode by mutableStateOf("off")
        private set
    var preventClipping by mutableStateOf(true)
        private set
    /** True only in the `full` build where yt-dlp + FFmpeg are bundled. */
    val hasDownloader: Boolean get() = com.scell.moonlight.BuildConfig.HAS_DOWNLOADER
    /** Remember whether future app updates should fetch the Downloader edition APK. */
    var preferDownloaderEdition by mutableStateOf(com.scell.moonlight.BuildConfig.HAS_DOWNLOADER)
        private set
    /** False: the Download button leaves the dock and is opened from Settings instead. */
    var downloadInDock by mutableStateOf(true)
        private set
    /** The dock's tab order (route names). */
    /** Playlists whose songs never start by themselves when Bluetooth connects (by playlist name). */
    var autoplayBlacklist by mutableStateOf<Set<String>>(emptySet())
        private set
    var dockOrder by mutableStateOf(listOf("home", "songs", "search", "download"))
        private set
    /** Loudness target: "quiet" (-19 LUFS), "normal" (-14) or "loud" (-11). */
    var loudLevel by mutableStateOf("normal")
        private set
    /** Measure new and unmeasured songs in the background. */
    var autoAnalyse by mutableStateOf(true)
        private set
    /** Save each measured song's loudness inside the MP3 file as well (a safe copy, then swapped in). */
    var writeLoudnessTags by mutableStateOf(true)
        private set
    val targetLufs: Double get() = when (loudLevel) { "quiet" -> -19.0; "loud" -> -11.0; else -> -14.0 }
    /** Report plays and likes to the signed-in YouTube Music account (off by default). */
    var syncYtm by mutableStateOf(false)
        private set

    /** Reads everything from storage again (after a restore). */
    fun reload(context: Context) { prefs = null; init(context) }

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("moonlight_settings", Context.MODE_PRIVATE)
        prefs = p
        userName = p.getString("userName", "") ?: ""
        starPattern = p.getBoolean("starPattern", true)
        animatedSky = p.getBoolean("animatedSky", true)
        randomComets = p.getBoolean("randomComets", true)
        coverTint = p.getBoolean("coverTint", true)
        btAutoStart = p.getBoolean("btAutoStart", true)
        pauseAtZeroVolume = p.getBoolean("pauseAtZeroVolume", true)
        keepChapterSource = p.getBoolean("keepChapterSource", false)
        shareMode = p.getString("shareMode", "file") ?: "file"
        podcastShown = p.getInt("podcastShown", 3).coerceIn(1, 10)
        lightMode = p.getBoolean("lightMode", false)
        accentColor = p.getInt("accentColor", 0)
        backgroundDownloads = p.getBoolean("backgroundDownloads", true)
        logDownloads = p.getBoolean("logDownloads", false)
        crossfadeSeconds = p.getInt("crossfadeSeconds", 0).coerceIn(0, 12)
        gainMode = p.getString("gainMode", "off").let { if (it == "track" || it == "album") it!! else "off" }
        preventClipping = p.getBoolean("preventClipping", true)
        loudLevel = p.getString("loudLevel", "normal").let { if (it == "quiet" || it == "loud") it!! else "normal" }
        autoAnalyse = p.getBoolean("autoAnalyse", true)
        preferDownloaderEdition = p.getBoolean("preferDownloaderEdition", hasDownloader)
        downloadInDock = p.getBoolean("downloadInDock", true)
        autoplayBlacklist = (p.getStringSet("autoplayBlacklist", emptySet()) ?: emptySet()).toSet()
        dockOrder = (p.getString("dockOrder", "") ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("home", "songs", "search", "download") }
        writeLoudnessTags = p.getBoolean("writeLoudnessTags", true)
        LoudnessStore.init(context)
        syncYtm = p.getBoolean("syncYtm", false)
        YtSync.init(context)
    }

    fun changeName(value: String) { userName = value.take(16); prefs?.edit()?.putString("userName", userName.trim())?.apply() }
    fun changeStarPattern(on: Boolean) { starPattern = on; prefs?.edit()?.putBoolean("starPattern", on)?.apply() }
    fun changeAnimatedSky(on: Boolean) { animatedSky = on; prefs?.edit()?.putBoolean("animatedSky", on)?.apply() }
    fun changeRandomComets(on: Boolean) { randomComets = on; prefs?.edit()?.putBoolean("randomComets", on)?.apply() }
    fun changeLightMode(on: Boolean) { lightMode = on; prefs?.edit()?.putBoolean("lightMode", on)?.apply() }
    fun changeAccentColor(argb: Int) { accentColor = argb; prefs?.edit()?.putInt("accentColor", argb)?.apply() }
    fun changePodcastShown(n: Int) { podcastShown = n.coerceIn(1, 10); prefs?.edit()?.putInt("podcastShown", podcastShown)?.apply() }
    fun changeShareMode(m: String) { shareMode = m; prefs?.edit()?.putString("shareMode", m)?.apply() }
    fun changePauseAtZeroVolume(on: Boolean) { pauseAtZeroVolume = on; prefs?.edit()?.putBoolean("pauseAtZeroVolume", on)?.apply() }
    fun changeKeepChapterSource(on: Boolean) { keepChapterSource = on; prefs?.edit()?.putBoolean("keepChapterSource", on)?.apply() }
    fun changeBtAutoStart(on: Boolean) { btAutoStart = on; prefs?.edit()?.putBoolean("btAutoStart", on)?.apply() }
    fun changeCoverTint(on: Boolean) { coverTint = on; prefs?.edit()?.putBoolean("coverTint", on)?.apply() }
    fun changeCrossfade(seconds: Int) { crossfadeSeconds = seconds.coerceIn(0, 12); prefs?.edit()?.putInt("crossfadeSeconds", crossfadeSeconds)?.apply() }
    fun changeGainMode(mode: String) {
        gainMode = if (mode == "track" || mode == "album") mode else "off"
        prefs?.edit()?.putString("gainMode", gainMode)?.apply()
        PlayerController.refreshGain()
    }
    fun changePreventClipping(on: Boolean) { preventClipping = on; prefs?.edit()?.putBoolean("preventClipping", on)?.apply(); PlayerController.refreshGain() }
    fun changeLoudLevel(v: String) {
        loudLevel = if (v == "quiet" || v == "loud") v else "normal"
        prefs?.edit()?.putString("loudLevel", loudLevel)?.apply(); PlayerController.refreshGain()
    }
    fun changeWriteLoudnessTags(on: Boolean) { writeLoudnessTags = on; prefs?.edit()?.putBoolean("writeLoudnessTags", on)?.apply() }
    fun changePreferDownloaderEdition(on: Boolean) { preferDownloaderEdition = on; prefs?.edit()?.putBoolean("preferDownloaderEdition", on)?.apply() }
    fun changeDownloadInDock(on: Boolean) { downloadInDock = on; prefs?.edit()?.putBoolean("downloadInDock", on)?.apply() }
    fun toggleAutoplayBlacklist(name: String) {
        autoplayBlacklist = if (name in autoplayBlacklist) autoplayBlacklist - name else autoplayBlacklist + name
        prefs?.edit()?.putStringSet("autoplayBlacklist", autoplayBlacklist.toSet())?.apply()
    }
    fun changeDockOrder(order: List<String>) { dockOrder = order; prefs?.edit()?.putString("dockOrder", order.joinToString(","))?.apply() }
    fun changeAutoAnalyse(on: Boolean) { autoAnalyse = on; prefs?.edit()?.putBoolean("autoAnalyse", on)?.apply() }
    fun changeSyncYtm(on: Boolean) { syncYtm = on; prefs?.edit()?.putBoolean("syncYtm", on)?.apply() }
    fun changeLogDownloads(on: Boolean) { logDownloads = on; prefs?.edit()?.putBoolean("logDownloads", on)?.apply() }
    fun changeBackgroundDownloads(context: Context, on: Boolean) {
        backgroundDownloads = on
        prefs?.edit()?.putBoolean("backgroundDownloads", on)?.apply()
        com.scell.moonlight.SongDownloader.getInstance(context.applicationContext).setBackgroundDownloadsEnabled(on)
    }
}

/** The YouTube sign-in used by downloads and online search; the activity binds the real actions. */
object YtAccount {
    var status by mutableStateOf("signed-out")
        private set
    private var starter: (() -> Unit)? = null
    private var leaver: (() -> Boolean)? = null

    fun bind(signedIn: String, start: () -> Unit, signOut: () -> Boolean) {
        status = signedIn; starter = start; leaver = signOut
    }
    fun unbind() { starter = null; leaver = null }
    fun changed(newStatus: String) { status = newStatus }

    val isSignedIn: Boolean get() = status == "signed-in"
    fun start() { starter?.invoke() }
    fun signOut() { if (leaver?.invoke() == true) status = "signed-out" }
}
