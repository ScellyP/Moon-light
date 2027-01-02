package com.scell.moonlight.player

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Screen-facing side of playback and the library. One instance for the whole activity (see
 * [com.scell.moonlight.ui.activityViewModel]), so every tab sees the same list and the same player.
 * The player itself is the [PlayerController] singleton, because the service outlives the activity.
 */
class PlayerViewModel(app: Application) : AndroidViewModel(app) {

    val player = PlayerController
    val playerState get() = PlayerController.state

    private val _tracks = MutableStateFlow<List<Track>>(emptyList())
    val tracks: StateFlow<List<Track>> = _tracks.asStateFlow()

    /** The playlist the Songs tab shows; null is "All songs". */
    private val _selectedList = MutableStateFlow<String?>(null)
    val selectedList: StateFlow<String?> = _selectedList.asStateFlow()

    /** The songs of the selected playlist, in library order. */
    val visibleTracks: StateFlow<List<Track>> = combine(_tracks, _selectedList, SongMemory.liked, SongMemory.recent) { all, list, liked, recent ->
        when {
            list == null -> all
            list == LIKED || list == RECENT -> {
                val byId = all.associateBy { it.id }
                (if (list == LIKED) liked else recent).mapNotNull { byId[it] }
            }
            else -> PlaylistOps.inOrder(list, all.filter { list in it.playlists })
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun selectList(name: String?) {
        _selectedList.value = name
    }

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val _hasAccess = MutableStateFlow(LibraryScanner.hasPermission(app))
    val hasAccess: StateFlow<Boolean> = _hasAccess.asStateFlow()

    init {
        SongMemory.load()
        PlayerController.connect(app)
    }

    private var lastScannedCount: Int = -1

    /** Re-reads the library. Safe to call often (resume, after granting access). */
    fun refresh() {
        val app = getApplication<Application>()
        _hasAccess.value = LibraryScanner.hasPermission(app)
        if (!_hasAccess.value) return
        SongMemory.load()                                        // storage may only have become readable now
        if (_scanning.value) { rescanQueued = true; return }      // something changed while scanning: scan once more after
        _scanning.value = true
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) { LibraryScanner(app).scan().also { PlaylistOps.reload() } }
            val prevCount = lastScannedCount
            lastScannedCount = list.size
            _tracks.value = list
            PlayerController.setLibrary(list)
            LoudnessWorker.onLibrary(list)
            _scanning.value = false
            if (prevCount >= 0 && list.size != prevCount) {
                com.scell.moonlight.sync.LanSyncCoordinator.notifyLocalLibraryChanged(app)
            }
            pendingPlay?.let { (path, playlist) ->
                val ids = (if (playlist.isEmpty()) list else list.filter { t -> t.playlists.any { it.equals(playlist, true) } }).map { it.id }
                if (path in ids) { pendingPlay = null; PlayerController.play(ids, path, source = playlist.ifBlank { null }) }
                else if (!rescanQueued) pendingPlay = null          // not found and no scan left to wait for
            }
            if (rescanQueued) { rescanQueued = false; refresh() }
        }
    }

    private var rescanQueued = false
    private var pendingPlay: Pair<String, String>? = null

    /** Re-reads the library, then plays [path] with the songs of [playlist] ("" = all songs) as its queue. */
    fun playAfterRescan(path: String, playlist: String) {
        pendingPlay = path to playlist
        refresh()
    }

    fun play(track: Track) = PlayerController.play(visibleTracks.value.map { it.id }, track.id, source = _selectedList.value)

    companion object {
        /** The two virtual lists the Songs tab can show besides All songs and the playlists. */
        const val LIKED = "@liked"
        const val RECENT = "@recent"
        fun isVirtual(name: String?) = name == LIKED || name == RECENT
        fun listTitle(name: String?) = when (name) {
            null -> "All songs"
            LIKED -> "Liked"
            RECENT -> "Recently played"
            else -> name
        }
    }
}
