package com.scell.moonlight.ui.screens

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.delay
import com.scell.moonlight.YtMusicBrowse
import com.scell.moonlight.player.Ytm
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.PlayerController
import com.scell.moonlight.player.PlayerViewModel
import com.scell.moonlight.player.SongSearch
import com.scell.moonlight.player.SongSearch.PlaylistRow
import com.scell.moonlight.player.Track
import com.scell.moonlight.ui.activityViewModel
import com.scell.moonlight.ui.components.SongRow
import com.scell.moonlight.ui.components.SongSheet
import com.scell.moonlight.ui.components.TrackCover
import com.scell.moonlight.ui.components.highlighted
import com.scell.moonlight.ui.icons.MoonIcons
import com.scell.moonlight.ui.navigation.LocalBottomChromeHeight
import com.scell.moonlight.player.PlaylistCoverStore
import com.scell.moonlight.ui.theme.LocalTint
import com.scell.moonlight.ui.theme.ScreenHorizontalPadding
import org.json.JSONArray

private const val PREFS = "moonlight_compose_ui"
private const val RECENT_KEY = "recentSearches"
private const val SONGS_IN_ALL = 5
private const val SONGS_MAX = 100
private const val BROWSE_SONGS_MAX = 300

/** A category page opened from the landing cards (kind: songs, artists, albums, genres, album, genre). */
private data class Browse(val kind: String, val name: String = "")

private val FILTERS = listOf("all" to "All", "songs" to "Songs", "playlists" to "Playlists", "artists" to "Artists", "albums" to "Albums", "genres" to "Genres")

internal fun songsText(n: Int) = "$n ${if (n == 1) "song" else "songs"}"

private fun loadRecent(context: Context): List<String> = try {
    val arr = JSONArray(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(RECENT_KEY, "[]"))
    (0 until arr.length()).map { arr.getString(it) }.take(3)
} catch (e: Exception) { emptyList() }

private fun saveRecent(context: Context, list: List<String>) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(RECENT_KEY, JSONArray(list).toString()).apply()
}

/** Search over your own library: results as you type, filter chips, and a landing page with recent searches and browse cards. */
@Composable
fun SearchScreen(onOpenList: (String?) -> Unit, vm: PlayerViewModel = activityViewModel()) {
    val tint = LocalTint.current
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val tracks by vm.tracks.collectAsState()
    val scanning by vm.scanning.collectAsState()
    val state = vm.playerState

    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("all") }
    var browse by remember { mutableStateOf<Browse?>(null) }
    var recent by remember { mutableStateOf(loadRecent(context)) }
    var sheetTrack by remember { mutableStateOf<Track?>(null) }

    val index = remember(tracks) { SongSearch.index(tracks) }
    val recentIds by com.scell.moonlight.player.SongMemory.recent.collectAsState()
    val coverVersion = PlaylistCoverStore.version
    val rows = remember(tracks, recentIds, coverVersion) {
        val names = com.scell.moonlight.player.PlaylistOps.namesByRecent(tracks, includeUnsorted = true)
        listOf(PlaylistRow(null, "All songs", tracks.size, tracks.firstOrNull()?.id)) + names.map { n ->
            val songs = tracks.filter { n in it.playlists }
            val coverId = if (PlaylistCoverStore.has(n)) PlaylistCoverStore.coverId(n) else songs.firstOrNull()?.id
            PlaylistRow(n, n, songs.size, coverId)
        }
    }
    val q = query.trim()
    val online = q.startsWith("@")                       // "@name" searches YouTube Music instead of the library
    val ytmTerm = if (online) q.drop(1).trim() else ""
    val found = remember(q, index, rows) { if (q.isEmpty() || online) null else SongSearch.search(q, index, rows) }

    val scope = rememberCoroutineScope()
    val ytmCache = remember { HashMap<String, YtMusicBrowse.SearchResult>() }
    var ytm by remember { mutableStateOf<YtmState>(YtmState.Loading) }
    var ytmRetry by remember { mutableStateOf(0) }
    var artist by remember { mutableStateOf<ArtistBrowse?>(null) }
    LaunchedEffect(ytmTerm, ytmRetry) {
        if (ytmTerm.isEmpty()) return@LaunchedEffect
        val hit = ytmCache[ytmTerm.lowercase()]
        if (hit != null) { ytm = YtmState.Ready(hit); return@LaunchedEffect }
        ytm = YtmState.Loading
        delay(450)                                       // wait for the typing to pause
        ytm = try {
            val data = Ytm.search(context, ytmTerm)
            ytmCache[ytmTerm.lowercase()] = data
            YtmState.Ready(data)
        } catch (e: Ytm.Expired) {
            YtmState.Expired(e.message ?: "Your YouTube session is missing or expired.")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            YtmState.Failed(e.message ?: "Could not connect to YouTube Music. Check your connection or try again.")
        }
    }
    fun download(list: List<YtMusicBrowse.Track>, folder: String) {
        val ok = Ytm.download(context, list, folder)
        Toast.makeText(context, if (ok) "Downloading" else "Could not start download", Toast.LENGTH_SHORT).show()
    }
    val openClassic = { com.scell.moonlight.player.YtAccount.start() }

    fun rememberQuery(text: String) {
        recent = SongSearch.addRecent(recent, text)
        saveRecent(context, recent)
    }
    fun play(list: List<Track>, track: Track) {
        rememberQuery(query)
        PlayerController.play(list.map { it.id }, track.id)
    }
    fun openList(row: PlaylistRow) { rememberQuery(query); onOpenList(row.name) }
    fun openArtist(name: String) { rememberQuery(name); query = name; filter = "songs" }
    fun openCollection(kind: String, name: String) { rememberQuery(name); browse = Browse(kind, name); query = ""; filter = "all" }

    BackHandler(enabled = browse != null) { browse = null }
    BackHandler(enabled = artist != null) {
        val a = artist
        if (a != null && !a.closeAlbum()) { a.cancel(); artist = null }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        // The search box: a light pill, as on the page.
        Row(
            Modifier.fillMaxWidth().padding(horizontal = ScreenHorizontalPadding, vertical = 10.dp).height(48.dp)
                .background(Color(0xFFF1F2F6), RoundedCornerShape(8.dp)).padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(MoonIcons.Search, null, tint = Color(0xFF12141F), modifier = Modifier.size(22.dp))
            Box(Modifier.weight(1f).padding(horizontal = 10.dp), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) Text("What do you want to play?", color = Color(0xFF12141F).copy(alpha = 0.6f), fontSize = 15.sp)
                BasicTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        if (it.isNotBlank()) browse = null
                        if (!it.trim().startsWith("@")) { artist?.cancel(); artist = null }
                    },
                    singleLine = true, textStyle = TextStyle(color = Color(0xFF12141F), fontSize = 15.sp),
                    cursorBrush = SolidColor(Color(0xFF12141F)),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { rememberQuery(query); focus.clearFocus() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) {
                Box(Modifier.size(40.dp).clip(CircleShape).clickable(role = Role.Button) { query = ""; filter = "all"; artist?.cancel(); artist = null }, contentAlignment = Alignment.Center) {
                    Icon(MoonIcons.Close, "Clear search", tint = Color(0xFF12141F), modifier = Modifier.size(20.dp))
                }
            }
        }
        if (q.isNotEmpty() && !online) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = ScreenHorizontalPadding).padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((key, label) in FILTERS) {
                    val on = filter == key
                    Text(
                        label, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold,
                        color = if (on) tint.accentInk else tint.text,
                        modifier = Modifier.clip(CircleShape)
                            .background(if (on) tint.accent else tint.text.copy(alpha = 0.12f))
                            .clickable(role = Role.Tab) { filter = key }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    )
                }
            }
        }

        val page = artist
        val hasDownloader = com.scell.moonlight.player.AppSettings.hasDownloader
        val showBar = hasDownloader && page != null && !page.loading && page.tracks.isNotEmpty() && page.expired == null && page.error == null
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(start = ScreenHorizontalPadding, end = ScreenHorizontalPadding, bottom = if (showBar) 8.dp else LocalBottomChromeHeight.current + 16.dp),
        ) {
            val b = browse
            when {
                page != null -> ytmArtist(page, tint, onBack = { if (!page.closeAlbum()) { page.cancel(); artist = null } }, onOpenClassic = { openClassic() })
                online && ytmTerm.isNotEmpty() -> ytmSearch(
                    ytm, ytmTerm, tint,
                    onArtist = { a -> ArtistBrowse(a, context, scope).also { it.start(); artist = it } },
                    onDownload = if (hasDownloader) ({ t -> download(listOf(t), t.artist.takeIf { it.isNotEmpty() && it != "Unknown" } ?: "Songs") }) else null,
                    onDidYouMean = { query = "@$it" },
                    onRetry = { ytmCache.remove(ytmTerm.lowercase()); ytmRetry++ },
                    onOpenClassic = { openClassic() },
                )
                online -> statusNote(
                    "ytm-hint",
                    "Search YouTube Music",
                    if (hasDownloader) "Type an artist or song name after the @ to find it online and download it."
                    else "Type an artist or song name after the @ to search and stream online.",
                )
                found != null -> results(found, filter, q, tint, state.currentTrack?.id, tracks.isEmpty() && scanning,
                    onFilter = { filter = it }, onPlay = { list, t -> play(list, t) }, onMore = { sheetTrack = it },
                    onQueue = { toast(context, it) }, onList = ::openList, onArtist = ::openArtist,
                    onCollection = ::openCollection)
                b != null -> browsePage(b, index, tracks, tint, state.currentTrack?.id,
                    onBack = { browse = null }, onPlay = { list, t -> play(list, t) }, onMore = { sheetTrack = it },
                    onQueue = { toast(context, it) }, onArtist = ::openArtist, onCollection = ::openCollection)
                else -> landing(recent, rows, index, tint, tracks.isEmpty() && scanning,
                    onRecent = { query = it; filter = "all" },
                    onRemoveRecent = { r -> recent = recent.filter { it != r }; saveRecent(context, recent) },
                    onClearRecent = { recent = emptyList(); saveRecent(context, recent) },
                    onList = ::openList, onCollection = ::openCollection)
            }
        }
        if (showBar && page != null) {
            YtmDownloadBar(page, onDownload = { list, folder -> download(list, folder) }, modifier = Modifier.padding(bottom = LocalBottomChromeHeight.current))
        }
    }

    sheetTrack?.let { t ->
        SongSheet(
            track = t, onDismiss = { sheetTrack = null },
            onAddToQueue = { sheetTrack = null; toast(context, t) },
            onGoToQueue = { sheetTrack = null },
        )
    }
}

private fun toast(context: Context, track: Track) {
    val added = PlayerController.addNext(track.id)
    Toast.makeText(context, if (added) "Added to queue" else "This song is playing now", Toast.LENGTH_SHORT).show()
}

// ---- pieces -----------------------------------------------------------------------------------

internal fun androidx.compose.foundation.lazy.LazyListScope.sectionTitle(key: String, title: String, action: Pair<String, () -> Unit>? = null) {
    item(key = key) {
        val tint = LocalTint.current
        Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = tint.text, fontSize = 19.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (action != null) {
                Text(action.first, color = tint.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable(role = Role.Button, onClick = action.second).padding(vertical = 8.dp, horizontal = 2.dp))
            }
        }
    }
}

internal fun androidx.compose.foundation.lazy.LazyListScope.statusNote(key: String, title: String, sub: String) {
    item(key = key) {
        val tint = LocalTint.current
        Column(Modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 6.dp)) {
            Text(title, color = tint.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(sub, color = tint.muted, fontSize = 14.sp)
        }
    }
}

@Composable
internal fun InfoRow(thumb: @Composable () -> Unit, title: androidx.compose.ui.text.AnnotatedString, sub: String, onClick: () -> Unit) {
    val tint = LocalTint.current
    Row(
        Modifier.fillMaxWidth().heightIn60().clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        thumb()
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = tint.text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, color = tint.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun Modifier.heightIn60() = this.then(Modifier.height(60.dp))

@Composable
internal fun Avatar(text: String, tone: Int) {
    val tint = LocalTint.current
    Box(
        Modifier.size(48.dp).clip(CircleShape).background(lerp(tint.bg, tint.accent, listOf(0.34f, 0.52f, 0.42f, 0.28f)[tone % 4])),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = tint.text, fontSize = 20.sp, fontWeight = FontWeight.Bold) }
}

private fun androidx.compose.foundation.lazy.LazyListScope.songRows(
    songs: List<Track>, tokens: List<String>, currentId: String?,
    onPlay: (List<Track>, Track) -> Unit, onMore: (Track) -> Unit, onQueue: (Track) -> Unit,
) {
    items(songs, key = { "song-" + it.id }) { t ->
        SongRow(
            track = t, isCurrent = currentId == t.id, tokens = tokens, showCover = true,
            onClick = { onPlay(songs, t) }, onMore = { onMore(t) }, onQueue = { onQueue(t) },
        )
    }
}

// ---- results ----------------------------------------------------------------------------------

private fun androidx.compose.foundation.lazy.LazyListScope.results(
    found: SongSearch.Result, filter: String, q: String, tint: com.scell.moonlight.ui.theme.Tint, currentId: String?, indexing: Boolean,
    onFilter: (String) -> Unit, onPlay: (List<Track>, Track) -> Unit, onMore: (Track) -> Unit, onQueue: (Track) -> Unit,
    onList: (PlaylistRow) -> Unit, onArtist: (String) -> Unit, onCollection: (String, String) -> Unit,
) {
    if (found.total == 0) {
        if (indexing) statusNote("none", "Indexing your library…", "Search is ready as soon as your music has been read.")
        else statusNote("none", "No results for “$q”", "Check the spelling, or try fewer or different words.")
        return
    }
    val tokens = found.tokens
    val all = filter == "all"
    var shownAny = false

    if (all && found.top != null) {
        shownAny = true
        sectionTitle("top-h", "Top result")
        item(key = "top") {
            val top = found.top
            when (top) {
                is SongSearch.Top.Song -> TopCard(
                    { TrackCover(top.track.id, Modifier.size(72.dp), 30.dp, RoundedCornerShape(4.dp)) },
                    highlighted(top.track.title, tokens, tint.accent),
                    "Song" + if (top.track.artist.isNotEmpty()) " • " + top.track.artist else "",
                ) { onPlay(found.songs.map { it.track }, top.track) }
                is SongSearch.Top.Playlist -> TopCard(
                    { TrackCover(top.row.coverId ?: "", Modifier.size(72.dp), 30.dp, RoundedCornerShape(4.dp)) },
                    highlighted(top.row.title, tokens, tint.accent), "Playlist • ${songsText(top.row.count)}",
                ) { onList(top.row) }
                is SongSearch.Top.Artist -> TopCard(
                    { Avatar((top.hit.name.firstOrNull() ?: '?').uppercaseChar().toString(), 2) },
                    highlighted(top.hit.name, tokens, tint.accent), "Artist • ${songsText(top.hit.count)}",
                ) { onArtist(top.hit.name) }
                null -> {}
            }
        }
    }
    if ((all || filter == "songs") && found.songs.isNotEmpty()) {
        shownAny = true
        val limit = if (all) SONGS_IN_ALL else SONGS_MAX
        sectionTitle("songs-h", "Songs", if (all && found.songs.size > SONGS_IN_ALL) ("Show all ${found.songs.size}" to { onFilter("songs") }) else null)
        songRows(found.songs.take(limit).map { it.track }, tokens, currentId, { _, t -> onPlay(found.songs.map { it.track }, t) }, onMore, onQueue)
    }
    val few = if (all) 3 else 50
    if ((all || filter == "playlists") && found.playlists.isNotEmpty()) {
        shownAny = true
        sectionTitle("lists-h", "Playlists")
        items(found.playlists.take(few), key = { "pl-" + (it.row.name ?: "") }) { r ->
            InfoRow({ TrackCover(r.row.coverId ?: "", Modifier.size(48.dp), 22.dp, RoundedCornerShape(4.dp)) },
                highlighted(r.row.title, tokens, tint.accent), "Playlist • ${songsText(r.row.count)}") { onList(r.row) }
        }
    }
    if ((all || filter == "artists") && found.artists.isNotEmpty()) {
        shownAny = true
        sectionTitle("artists-h", "Artists")
        items(found.artists.take(few), key = { "ar-" + it.name }) { a ->
            InfoRow({ Avatar((a.name.firstOrNull() ?: '?').uppercaseChar().toString(), 0) },
                highlighted(a.name, tokens, tint.accent), "Artist • ${songsText(a.count)}") { onArtist(a.name) }
        }
    }
    if ((all || filter == "albums") && found.albums.isNotEmpty()) {
        shownAny = true
        sectionTitle("albums-h", "Albums")
        items(found.albums.take(few), key = { "al-" + it.name }) { a ->
            InfoRow({ TrackCover(a.first.id, Modifier.size(48.dp), 22.dp, RoundedCornerShape(4.dp)) },
                highlighted(a.name, tokens, tint.accent),
                "Album" + (if (a.artist.isNotEmpty()) " • " + a.artist else "") + " • " + songsText(a.count)) { onCollection("album", a.name) }
        }
    }
    if ((all || filter == "genres") && found.genres.isNotEmpty()) {
        shownAny = true
        sectionTitle("genres-h", "Genres")
        items(found.genres.take(few), key = { "ge-" + it.name }) { g ->
            InfoRow({ Avatar("#", 1) }, highlighted(g.name, tokens, tint.accent), "Genre • ${songsText(g.count)}") { onCollection("genre", g.name) }
        }
    }
    if (!shownAny) statusNote("none", "No results for “$q”", "Check the spelling, or try fewer or different words.")
}

@Composable
private fun TopCard(thumb: @Composable () -> Unit, title: androidx.compose.ui.text.AnnotatedString, sub: String, onClick: () -> Unit) {
    val tint = LocalTint.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(tint.text.copy(alpha = 0.09f))
            .clickable(role = Role.Button, onClick = onClick).padding(16.dp),
    ) {
        thumb()
        Spacer(Modifier.height(12.dp))
        Text(title, color = tint.text, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(4.dp))
        Text(sub, color = tint.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ---- browse pages -----------------------------------------------------------------------------

private fun androidx.compose.foundation.lazy.LazyListScope.browsePage(
    b: Browse, index: SongSearch.Index, tracks: List<Track>, tint: com.scell.moonlight.ui.theme.Tint, currentId: String?,
    onBack: () -> Unit, onPlay: (List<Track>, Track) -> Unit, onMore: (Track) -> Unit, onQueue: (Track) -> Unit,
    onArtist: (String) -> Unit, onCollection: (String, String) -> Unit,
) {
    fun head(title: String, sub: String) = item(key = "page-head") {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onBack), contentAlignment = Alignment.Center) {
                Icon(MoonIcons.ChevLeft, "Back", tint = tint.text, modifier = Modifier.size(24.dp))
            }
            Column(Modifier.padding(start = 6.dp)) {
                Text(title, color = tint.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (sub.isNotEmpty()) Text(sub, color = tint.muted, fontSize = 13.sp)
            }
        }
    }
    when (b.kind) {
        "artists" -> {
            val artists = index.allArtists()
            head("Artists", "${artists.size} ${if (artists.size == 1) "artist" else "artists"}")
            items(artists, key = { "ar-" + it.name }) { a ->
                InfoRow({ Avatar((a.name.firstOrNull() ?: '?').uppercaseChar().toString(), 0) },
                    androidx.compose.ui.text.AnnotatedString(a.name), "Artist • ${songsText(a.count)}") { onArtist(a.name) }
            }
        }
        "albums" -> {
            val albums = index.albums.sortedBy { it.name.lowercase() }
            head("Albums", "${albums.size} ${if (albums.size == 1) "album" else "albums"}")
            items(albums, key = { "al-" + it.name }) { a ->
                InfoRow({ TrackCover(a.first.id, Modifier.size(48.dp), 22.dp, RoundedCornerShape(4.dp)) },
                    androidx.compose.ui.text.AnnotatedString(a.name),
                    "Album" + (if (a.artist.isNotEmpty()) " • " + a.artist else "") + " • " + songsText(a.count)) { onCollection("album", a.name) }
            }
        }
        "genres" -> {
            val genres = index.genres.sortedWith(compareByDescending<SongSearch.Genre> { it.count }.thenBy { it.name.lowercase() })
            head("Genres", "${genres.size} ${if (genres.size == 1) "genre" else "genres"}")
            items(genres, key = { "ge-" + it.name }) { g ->
                InfoRow({ Avatar("#", 1) }, androidx.compose.ui.text.AnnotatedString(g.name), "Genre • ${songsText(g.count)}") { onCollection("genre", g.name) }
            }
        }
        else -> {
            val (title, list, sub) = when (b.kind) {
                "album", "genre" -> {
                    val l = index.tracksOf(b.kind, b.name)
                    Triple(b.name, l, (if (b.kind == "album") "Album" else "Genre") + " • " + songsText(l.size))
                }
                else -> {
                    val l = tracks.sortedBy { it.title.lowercase() }
                    Triple("All songs", l, songsText(l.size))
                }
            }
            head(title, sub)
            if (list.isEmpty()) statusNote("empty", "Nothing here yet.", "")
            else {
                songRows(list.take(BROWSE_SONGS_MAX), emptyList(), currentId, { _, t -> onPlay(list, t) }, onMore, onQueue)
                if (list.size > BROWSE_SONGS_MAX) statusNote("cap", "Showing the first $BROWSE_SONGS_MAX.", "Type in the search box to find the rest.")
            }
        }
    }
}

// ---- landing ----------------------------------------------------------------------------------

private fun androidx.compose.foundation.lazy.LazyListScope.landing(
    recent: List<String>, rows: List<PlaylistRow>, index: SongSearch.Index, tint: com.scell.moonlight.ui.theme.Tint, indexing: Boolean,
    onRecent: (String) -> Unit, onRemoveRecent: (String) -> Unit, onClearRecent: () -> Unit,
    onList: (PlaylistRow) -> Unit, onCollection: (String, String) -> Unit,
) {
    if (indexing) {
        statusNote("indexing", "Indexing your library…", "Search is ready as soon as your music has been read.")
        return
    }
    if (recent.isNotEmpty()) {
        sectionTitle("recent-h", "Recent searches", "Clear all" to onClearRecent)
        items(recent, key = { "recent-" + it }) { text ->
            Row(
                Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { onRecent(text) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(MoonIcons.Search, null, tint = tint.muted, modifier = Modifier.padding(horizontal = 12.dp).size(20.dp))
                Text(text, color = tint.text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Box(Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button) { onRemoveRecent(text) }, contentAlignment = Alignment.Center) {
                    Icon(MoonIcons.Close, "Remove from recent searches", tint = tint.muted, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
    val realLists = rows.filter { it.count > 0 || it.name == null }
    if (rows.size > 1 || realLists.isNotEmpty()) {
        sectionTitle("browse-h", "Browse all")
        items(rows.chunked(2), key = { "browse-" + (it.first().name ?: "") }) { pair ->
            Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                pair.forEachIndexed { i, row ->
                    val flat = rows.indexOf(row)
                    Box(
                        Modifier.weight(1f).height(84.dp).clip(RoundedCornerShape(8.dp))
                            .background(lerp(tint.bg, tint.accent, listOf(0.30f, 0.42f, 0.22f, 0.50f, 0.36f, 0.26f)[flat % 6]))
                            .clickable(role = Role.Button) { onList(row) }.padding(12.dp),
                    ) {
                        Text(row.title, color = tint.text, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(0.62f))
                        if (row.count > 0) Text(songsText(row.count), color = tint.text.copy(alpha = 0.75f), fontSize = 12.sp, modifier = Modifier.align(Alignment.BottomStart))
                        TrackCover(row.coverId ?: "", Modifier.size(52.dp).align(Alignment.BottomEnd), 24.dp, RoundedCornerShape(4.dp))
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }

    // "From your library": the biggest albums and genres, plus the category pages.
    val albums = index.albums.sortedWith(compareByDescending<SongSearch.Album> { it.count }.thenBy { it.name.lowercase() }).take(8)
    val genres = index.genres.sortedWith(compareByDescending<SongSearch.Genre> { it.count }.thenBy { it.name.lowercase() }).take(6)
    if (albums.size + genres.size >= 2) {
        sectionTitle("discover-h", "From your library")
        item(key = "discover") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(albums, key = { "d-al-" + it.name }) { al ->
                    Column(Modifier.width(138.dp).clickable(role = Role.Button) { onCollection("album", al.name) }) {
                        TrackCover(al.first.id, Modifier.size(138.dp), 52.dp, RoundedCornerShape(6.dp))
                        Spacer(Modifier.height(8.dp))
                        Text(al.name, color = tint.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(songsText(al.count), color = tint.muted, fontSize = 12.sp)
                    }
                }
                items(genres, key = { "d-ge-" + it.name }) { g ->
                    Box(
                        Modifier.size(138.dp).clip(RoundedCornerShape(6.dp)).background(lerp(tint.bg, tint.accent, 0.35f))
                            .clickable(role = Role.Button) { onCollection("genre", g.name) }.padding(12.dp),
                    ) {
                        Text("#" + g.name.lowercase().replace(Regex("\\s+"), ""), color = tint.text, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                            maxLines = 3, overflow = TextOverflow.Ellipsis)
                        Text(songsText(g.count), color = tint.text.copy(alpha = 0.75f), fontSize = 12.sp, modifier = Modifier.align(Alignment.BottomStart))
                    }
                }
            }
        }
    }
    if (index.entries.isNotEmpty()) {
        sectionTitle("more-h", "Browse")
        item(key = "more") {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((kind, label) in listOf("songs" to "All songs", "artists" to "Artists", "albums" to "Albums", "genres" to "Genres")) {
                    Text(label, color = tint.text, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(CircleShape).background(tint.text.copy(alpha = 0.12f))
                            .clickable(role = Role.Button) { onCollection(kind, "") }.padding(horizontal = 16.dp, vertical = 9.dp))
                }
            }
        }
    } else {
        statusNote("nothing", "Search your songs, artists and playlists.", "Add some music first, then tap Scan the sky on Home.")
    }
}
