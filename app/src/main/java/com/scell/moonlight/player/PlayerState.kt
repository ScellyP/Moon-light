package com.scell.moonlight.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * What the screens observe. Written only from the main thread (by [PlayerController]); Compose reads
 * each field separately, so a position tick recomposes only what shows the position.
 */
class PlayerState {
    var currentTrack by mutableStateOf<Track?>(null)
    var isPlaying by mutableStateOf(false)
    var positionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)
    var shuffle by mutableStateOf(false)
    var repeat by mutableStateOf(Repeat.OFF)
    var queueIndex by mutableIntStateOf(-1)
    var queueSize by mutableIntStateOf(0)
    /** The play order, as song ids. Replaced (never edited) on every change. */
    var queueIds by mutableStateOf<List<String>>(emptyList())
    /** The playlist (or virtual list like "@liked") the current queue was started from, or null for All songs / Search. */
    var sourceList by mutableStateOf<String?>(null)
    var connected by mutableStateOf(false)
    /** A streamed song was chosen and is being looked up; it starts by itself. */
    var loading by mutableStateOf(false)
    /** A-B repeat: the loop start and end in ms (null = not set). Cleared when the song changes. */
    /** False while the next song is a stream whose link is still being fetched (Next waits). */
    var nextReady by mutableStateOf(true)
    var loopStartMs by mutableStateOf<Long?>(null)
    var loopEndMs by mutableStateOf<Long?>(null)
}
