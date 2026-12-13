package com.scell.moonlight.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.util.concurrent.Executors

/**
 * "Fit all covers" (Settings > Library): goes through every song on the phone once and makes its cover fit, instead of each
 * cover being fitted the first time it is shown. A cover that was looked at before is skipped, so a second run is quick.
 * The picture inside a song file is never changed; see [ThumbnailFit].
 */
object CoverFixer {
    var running by mutableStateOf(false)
        private set
    var done by mutableIntStateOf(0)
        private set
    var total by mutableIntStateOf(0)
        private set
    var message by mutableStateOf("")
        private set

    @Volatile private var cancelled = false
    private val worker = Executors.newSingleThreadExecutor()

    fun start(tracks: List<Track>) {
        if (running) return
        val paths = tracks.map { it.id }.filter { !YtStream.isOnline(it) && File(it).isFile }
        running = true; cancelled = false; done = 0; total = paths.size
        message = "Fitting covers…"
        worker.execute {
            var adjusted = 0; var skipped = 0
            try {
                for (p in paths) {
                    if (cancelled) break
                    val f = File(p)
                    if (ThumbnailFit.checked(f)) skipped++
                    else {
                        ArtworkLoader.load(p)                       // fits the cover and remembers the result
                        if (ThumbnailFit.cached(f) != null) adjusted++
                    }
                    done++
                }
                // Covers on screen load again with the fitted pictures.
                SharedCovers.changed()
            } catch (e: Throwable) { /* the message below says how far it got */ }
            val text = when {
                cancelled -> "Stopped after $done of $total songs. $adjusted covers were adjusted."
                adjusted == 0 -> "All $total covers already fit."
                else -> "$adjusted of $total covers were adjusted to fit; the others already fit."
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post { message = text; running = false }
        }
    }

    fun cancel() { cancelled = true }
}
