package com.scell.moonlight.ui.screens

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scell.moonlight.YtMusicBrowse
import com.scell.moonlight.player.Ytm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What the "@" search shows: loading, results, or one of the two failures. */
sealed interface YtmState {
    object Loading : YtmState
    class Ready(val data: YtMusicBrowse.SearchResult) : YtmState
    class Failed(val message: String) : YtmState
    class Expired(val message: String) : YtmState
}

/**
 * One YouTube Music artist page: its sections (Songs, Albums, ...), the tracks or albums of the active
 * section, an album opened from it, and the tracks ticked for download. Every load cancels the one before it.
 */
class ArtistBrowse(val artist: YtMusicBrowse.Artist, private val context: Context, private val scope: CoroutineScope) {

    private class Cached(val tracks: List<YtMusicBrowse.Track>, val albums: List<YtMusicBrowse.AlbumItem>, val continuation: String?)

    var sections by mutableStateOf<List<YtMusicBrowse.Section>>(emptyList()); private set
    var activeSection by mutableStateOf<YtMusicBrowse.Section?>(null); private set
    var album by mutableStateOf<YtMusicBrowse.AlbumItem?>(null); private set
    var tracks by mutableStateOf<List<YtMusicBrowse.Track>>(emptyList()); private set
    var albums by mutableStateOf<List<YtMusicBrowse.AlbumItem>>(emptyList()); private set
    var continuation by mutableStateOf<String?>(null); private set
    var loading by mutableStateOf(true); private set
    var moreLoading by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var expired by mutableStateOf<String?>(null); private set
    var selected by mutableStateOf<Set<String>>(emptySet()); private set

    private val cache = HashMap<String, Cached>()
    private var job: Job? = null

    private fun key(s: YtMusicBrowse.Section) = s.id + "|" + (s.params ?: "")

    private fun launch(block: suspend () -> Unit) {
        job?.cancel()
        error = null
        expired = null
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Ytm.Expired) {
                expired = e.message ?: "YouTube sign-in required"
                loading = false; moreLoading = false
            } catch (e: Exception) {
                error = e.message ?: "Could not connect to YouTube Music."
                loading = false; moreLoading = false
            }
        }
    }

    private suspend fun fetch(id: String, params: String?, more: String?) {
        val page = Ytm.sectionTracks(context, id, more, params)
        if (more != null) {
            tracks = tracks + page.tracks
            albums = albums + page.albums
        } else {
            tracks = page.tracks
            albums = page.albums
            selected = emptySet()
        }
        continuation = page.continuation
        loading = false
        moreLoading = false
        val sec = activeSection
        if (album == null && sec != null) cache[key(sec)] = Cached(tracks, albums, continuation)
    }

    fun start() {
        loading = true
        launch {
            val list = Ytm.artistSections(context, artist.id)
            sections = list
            val first = list.firstOrNull()
            activeSection = first
            if (first != null) fetch(first.id, first.params, null) else loading = false
        }
    }

    fun openSection(sec: YtMusicBrowse.Section) {
        if (activeSection?.let { key(it) } == key(sec)) return
        activeSection = sec
        val hit = cache[key(sec)]
        if (hit != null) {
            job?.cancel()
            tracks = hit.tracks; albums = hit.albums; continuation = hit.continuation
            selected = emptySet(); loading = false; moreLoading = false; error = null; expired = null
        } else {
            loading = true
            launch { fetch(sec.id, sec.params, null) }
        }
    }

    fun openAlbum(al: YtMusicBrowse.AlbumItem) {
        album = al
        loading = true
        tracks = emptyList(); albums = emptyList(); continuation = null; selected = emptySet()
        launch { fetch(al.id, al.params, null) }
    }

    /** Back from an album to the section it was opened from. True when it was open. */
    fun closeAlbum(): Boolean {
        if (album == null) return false
        album = null
        val sec = activeSection
        val hit = sec?.let { cache[key(it)] }
        if (hit != null) {
            job?.cancel()
            tracks = hit.tracks; albums = hit.albums; continuation = hit.continuation
            selected = emptySet(); loading = false; moreLoading = false; error = null; expired = null
        } else if (sec != null) {
            loading = true
            launch { fetch(sec.id, sec.params, null) }
        }
        return true
    }

    fun loadMore() {
        val target = album?.let { it.id to it.params } ?: activeSection?.let { it.id to it.params } ?: return
        val more = continuation ?: return
        moreLoading = true
        launch { fetch(target.first, target.second, more) }
    }

    fun retry() {
        when {
            album != null -> album?.let { al -> loading = true; launch { fetch(al.id, al.params, null) } }
            activeSection != null -> activeSection?.let { sec -> loading = true; launch { fetch(sec.id, sec.params, null) } }
            else -> start()
        }
    }

    fun toggle(videoId: String) {
        selected = if (videoId in selected) selected - videoId else selected + videoId
    }

    fun selectAll() {
        selected = if (selected.size == tracks.size) emptySet() else tracks.map { it.videoId }.toSet()
    }

    fun cancel() { job?.cancel() }
}
