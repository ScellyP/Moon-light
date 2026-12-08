package com.scell.moonlight.player

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scell.moonlight.YtMusicBrowse

/** The recommendation shelves from YouTube Music's home page, loaded once per app run (and again after a sign-in change). */
object YtHome {
    var shelves by mutableStateOf<List<YtMusicBrowse.Shelf>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    private var loadedFor: String? = null

    /** Loads the shelves unless they are already there for this sign-in state. [force]: always ask again. */
    suspend fun load(context: Context, force: Boolean = false) {
        val key = YtAccount.status
        if (loading || (!force && loadedFor == key)) return
        loading = true
        try {
            shelves = Ytm.homeShelves(context)
            loadedFor = key
        } catch (e: Exception) {
            // Offline or signed out: keep what is shown and try again next time the Home screen opens.
        } finally {
            loading = false
        }
    }
}
