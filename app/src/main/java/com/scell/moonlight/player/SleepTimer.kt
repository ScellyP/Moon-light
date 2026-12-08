package com.scell.moonlight.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The sleep timer (classic: Off, 15, 30, 60 minutes, or the end of the current track). The minute modes keep an
 * absolute deadline, so they stay right while the app is in the background; the last 20 seconds fade the volume out.
 */
object SleepTimer {
    const val OFF = 0
    const val END_OF_TRACK = -1
    const val FADE_MS = 20_000L

    /** 0 = off, -1 = stop when the current song ends, otherwise the minutes it was set to. */
    var minutes by mutableStateOf(OFF)
        private set
    private var deadlineMs = 0L

    fun set(value: Int) {
        minutes = value
        deadlineMs = if (value > 0) System.currentTimeMillis() + value * 60_000L else 0L
    }

    fun clear() = set(OFF)

    /** Milliseconds left for a minute mode; null when the timer is off or waits for the end of the track. */
    fun remainingMs(): Long? = if (minutes > 0) deadlineMs - System.currentTimeMillis() else null

    fun label(): String = when (minutes) {
        OFF -> "Off"
        END_OF_TRACK -> "End of track"
        else -> "$minutes min"
    }
}
