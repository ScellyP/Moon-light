package com.scell.moonlight.player

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast

/**
 * Songs do not start while the media volume is 0: the tap, the notification button or the headset key is
 * refused and a short "Volume is 0" pop-up says why. Used by the in-app controls ([PlayerController]) and by
 * the media session itself ([com.scell.moonlight.PlaybackService]), so every way of pressing Play ends up here.
 */
object VolumeGuard {
    private val main = Handler(Looper.getMainLooper())
    private var lastToast = 0L

    /** True when the music volume is all the way down. Never throws: if it cannot be read, the music plays. */
    fun isZero(context: Context): Boolean = try {
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        am != null && am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
    } catch (e: Exception) { false }

    /** Shows the pop-up (from any thread, at most once a second so repeated taps do not pile them up). */
    fun notifyZero(context: Context) {
        val app = context.applicationContext
        main.post {
            val now = SystemClock.uptimeMillis()
            if (now - lastToast < 1000) return@post
            lastToast = now
            try { Toast.makeText(app, "Volume is 0", Toast.LENGTH_SHORT).show() } catch (e: Exception) { }
        }
    }

    /** True (after showing the pop-up) when playing must be refused right now. */
    fun refuse(context: Context?): Boolean {
        if (context == null || !isZero(context)) return false
        notifyZero(context)
        return true
    }
}
