package com.scell.moonlight.player

import android.os.Process
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Semaphore

/** Measures songs in the background, one at a time, at low priority. Playback is never blocked. */
object LoudnessWorker {
    var running by mutableStateOf(false); private set
    var done by mutableStateOf(0); private set
    var total by mutableStateOf(0); private set
    var lastInfo by mutableStateOf(""); private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = Semaphore(1)
    private var job: Job? = null
    @Volatile private var library: List<Track> = emptyList()
    @Volatile private var albumPaths: Map<String, List<String>> = emptyMap()
    @Volatile private var albumOf: Map<String, String> = emptyMap()
    private val pending = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun onLibrary(list: List<Track>) {
        library = list
        val byAlbum = HashMap<String, MutableList<String>>(); val of = HashMap<String, String>()
        for (t in list) {
            if (t.album.isBlank()) continue
            val key = (t.albumArtist.ifBlank { t.artist } + "|" + t.album).lowercase()
            byAlbum.getOrPut(key) { ArrayList() }.add(t.id); of[t.id] = key
        }
        albumPaths = byAlbum; albumOf = of
        scope.launch { LoudnessStore.prune(list.map { File(it.id).absolutePath }.toSet()) }
        if (AppSettings.autoAnalyse && AppSettings.gainMode != "off") start(false)
    }

    /** One loudness for the album of [path] (energy mean of its measured songs) and its highest peak, or null. */
    fun albumLoudness(path: String): LoudnessMeter.Result? {
        val key = albumOf[path] ?: return null
        val ms = (albumPaths[key] ?: return null).mapNotNull { LoudnessStore.get(File(it)) }
        if (ms.isEmpty()) return null
        val mean = ms.map { Math.pow(10.0, it.lufs / 10.0) }.average()
        return LoudnessMeter.Result(10.0 * Math.log10(mean), ms.maxOf { it.peakDb })
    }

    private fun measureOne(path: String): Boolean {
        gate.acquireUninterruptibly()
        try {
            val f = File(path)
            if (!f.isFile || LoudnessStore.get(f) != null) return true
            val t0 = SystemClock.elapsedRealtime()
            val mp3 = f.extension.equals("mp3", true)
            if (mp3) com.scell.moonlight.Id3Tag.readLoudness(f)?.let { t ->
                if (t[2].toInt() == LoudnessStore.VERSION) {          // measured on an earlier install: no need to decode again
                    LoudnessStore.put(f, LoudnessMeter.Result(t[0], t[1]))
                    lastInfo = "${f.name}: %.1f LUFS (from the file's tag)".format(t[0])
                    return true
                }
            }
            val r = LoudnessMeter.measure(path)
            LoudnessStore.put(f, r)
            if (r != null && mp3 && AppSettings.writeLoudnessTags) writeTag(f, r)
            val secs = (SystemClock.elapsedRealtime() - t0) / 1000.0
            lastInfo = if (r == null) "${f.name}: could not be measured"
            else "${f.name}: %.1f LUFS, peak %.1f dB, %.1f s".format(r.lufs, r.peakDb, secs)
            return r != null
        } finally { gate.release() }
    }

    /**
     * Puts the measurement into the MP3's tag: a copy is written next to the song, checked by reading it back, given
     * the old file's date, then swapped in. Never while the song is playing (its file is open). Any problem leaves the
     * original untouched.
     */
    private fun writeTag(f: File, r: LoudnessMeter.Result) {
        if (PlayerController.state.currentTrack?.id == f.path) return
        val tmp = File(f.parentFile, "." + f.name + ".lufs.tmp")
        try {
            com.scell.moonlight.Id3Tag.copyWith(f, tmp, null, null, null, doubleArrayOf(r.lufs, r.peakDb, LoudnessStore.VERSION.toDouble()))
            val back = com.scell.moonlight.Id3Tag.readLoudness(tmp)
            val sane = back != null && Math.abs(back[0] - r.lufs) < 0.05 && tmp.length() > 0 && Math.abs(tmp.length() - f.length()) < 512 * 1024
            if (sane) {
                val date = f.lastModified()
                tmp.setLastModified(date)
                if (tmp.renameTo(f)) LoudnessStore.put(f, r)             // the file's size changed: record it so it is not measured again
            }
        } catch (e: Exception) {
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /** Measure every library song that has no measurement yet. */
    fun start(retryFailed: Boolean) {
        if (job?.isActive == true) return
        val list = library.map { it.id }.filter { LoudnessStore.needs(File(it), retryFailed) }
        total = list.size; done = 0
        if (list.isEmpty()) return
        running = true
        job = scope.launch {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                for (p in list) {
                    if (!isActive) break
                    measureOne(p)
                    done++
                    if (done % 10 == 0) LoudnessStore.save()
                }
            } finally {
                LoudnessStore.save(); running = false
                PlayerController.refreshGain()
            }
        }
    }

    fun stop() { job?.cancel() }

    /** A song is about to play without a measurement: measure it now (after the song being measured, if any). */
    fun measureSoon(path: String, force: Boolean = false) {
        if ((!force && !AppSettings.autoAnalyse) || !pending.add(path)) return
        scope.launch {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                if (!LoudnessStore.needs(File(path), force)) return@launch
                measureOne(path); LoudnessStore.save()
                PlayerController.refreshGain()
            } finally { pending.remove(path) }
        }
    }
}
