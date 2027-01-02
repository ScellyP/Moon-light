package com.scell.moonlight.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import com.scell.moonlight.ui.components.bounceClick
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.Canvas
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.AppSettings
import com.scell.moonlight.player.MoonPhase
import com.scell.moonlight.player.SongMemory
import com.scell.moonlight.player.YtAccount
import com.scell.moonlight.player.YtHome
import com.scell.moonlight.player.YtStream
import com.scell.moonlight.ui.components.UrlImage
import com.scell.moonlight.player.PlayerViewModel
import com.scell.moonlight.ui.activityViewModel
import com.scell.moonlight.player.PlaylistCoverStore
import com.scell.moonlight.player.PodcastHub
import com.scell.moonlight.ui.components.TrackCover
import com.scell.moonlight.ui.icons.MoonIcons
import com.scell.moonlight.ui.navigation.LocalBottomChromeHeight
import com.scell.moonlight.ui.theme.LocalTint
import com.scell.moonlight.ui.theme.ScreenHorizontalPadding
import java.util.Calendar

private const val QUICK_TILES = 6
private const val HIDE_ALL_ABOVE = 5

private class HomeList(val name: String?, val title: String, val count: Int, val coverId: String?)

private fun greeting(): String = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
    in 5..11 -> "Good morning"
    in 12..17 -> "Good afternoon"
    in 18..21 -> "Good evening"
    else -> "Good night"
}

/**
 * The main screen: greeting, today's moon with the scan button, the two counts, quick-access tiles and the
 * constellations (playlists) shelf. Recently played and podcast channels come back with the stages that bring
 * podcasts over; "Made for you" holds All songs, Liked and Recently played.
 */
@Composable
fun HomeScreen(onOpenList: (String?) -> Unit, onOpenSettings: () -> Unit, onOpenPodcasts: (String) -> Unit = {}, vm: PlayerViewModel = activityViewModel()) {
    val tint = LocalTint.current
    val tracks by vm.tracks.collectAsState()
    val scanning by vm.scanning.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current
    var moonDayKey by remember { mutableIntStateOf(MoonPhase.dayKey()) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val nowKey = MoonPhase.dayKey()
                if (nowKey != moonDayKey) moonDayKey = nowKey
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val moon = remember(moonDayKey) { MoonPhase.now() }
    val appContext = LocalContext.current.applicationContext
    LaunchedEffect(YtAccount.status) { YtHome.load(appContext) }
    val likedIds by SongMemory.liked.collectAsState()
    val recentIds by SongMemory.recent.collectAsState()
    val byId = remember(tracks) { tracks.associateBy { it.id } }
    val likedSongs = remember(likedIds, byId) { likedIds.mapNotNull { byId[it] } }
    val recentSongs = remember(recentIds, byId) { recentIds.mapNotNull { byId[it] } }

    val coverVersion = PlaylistCoverStore.version
    val lists = remember(tracks, coverVersion, recentIds) {
        val names = com.scell.moonlight.player.PlaylistOps.namesByRecent(tracks)
        names.map { n ->
            val songs = tracks.filter { n in it.playlists }
            HomeList(n, n, songs.size, if (PlaylistCoverStore.has(n)) PlaylistCoverStore.coverId(n) else songs.firstOrNull()?.id)
        }
    }
    val all = HomeList(null, "All songs", tracks.size, tracks.firstOrNull()?.id)
    // With many playlists of their own the "All songs" tile makes way for them (a playlist that is itself called
    // "All songs" counts as that tile).
    val tiles = (if (lists.size > HIDE_ALL_ABOVE) lists.filter { !it.title.equals("All songs", true) } else listOf(all) + lists).take(QUICK_TILES)

    LazyColumn(
        Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(bottom = LocalBottomChromeHeight.current + 8.dp),
    ) {
        item(key = "greeting") {
            Row(Modifier.fillMaxWidth().padding(start = ScreenHorizontalPadding, end = 8.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    greeting() + if (AppSettings.userName.isNotBlank()) ", ${AppSettings.userName.trim()}" else "",
                    color = tint.text, fontSize = 25.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                Box(Modifier.size(48.dp).bounceClick(role = Role.Button, onClick = onOpenSettings), contentAlignment = Alignment.Center) {
                    Icon(MoonIcons.Settings, "Settings", tint = tint.text, modifier = Modifier.size(24.dp))
                }
            }
        }
        item(key = "hero") {
            Column(Modifier.padding(start = ScreenHorizontalPadding, end = ScreenHorizontalPadding, top = 4.dp, bottom = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MoonBadge(moon.fraction, Modifier.size(48.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(moon.name, color = tint.muted, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    Row(
                        Modifier
                            .border(1.dp, tint.text.copy(alpha = 0.35f), CircleShape)
                            .bounceClick(enabled = !scanning, role = Role.Button) { vm.refresh() }
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(MoonIcons.Refresh, null, tint = tint.text, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (scanning) "Scanning..." else "Scan the sky", color = tint.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                    Stat(lists.size, "CONSTELLATIONS")
                    Stat(tracks.size, "STARS")
                }
            }
        }
        if (tiles.isNotEmpty()) {
            item(key = "tiles") {
                Column(Modifier.padding(horizontal = ScreenHorizontalPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    tiles.chunked(2).forEach { pair ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            pair.forEach { l ->
                                Tile(l, Modifier.weight(1f)) { onOpenList(l.name) }
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        if (lists.isNotEmpty()) {
            item(key = "lists-h") { ShelfTitle("Constellations") }
            item(key = "lists") {
                LazyRow(contentPadding = PaddingValues(horizontal = ScreenHorizontalPadding), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(lists, key = { it.name ?: "" }) { l ->
                        Card(l, if (l.count == 0) "No songs yet" else "${l.count} ${if (l.count == 1) "song" else "songs"}") { onOpenList(l.name) }
                    }
                }
            }
        }
        item(key = "made-h") { ShelfTitle("Built-in") }
        item(key = "made") {
            val unsortedSongs = remember(tracks) {
                tracks.filter { t -> t.playlists.any { com.scell.moonlight.SongLibrary.isUnsortedName(it) } }
            }
            val unsortedCover = if (PlaylistCoverStore.has(com.scell.moonlight.SongLibrary.UNSORTED_PLAYLIST)) {
                PlaylistCoverStore.coverId(com.scell.moonlight.SongLibrary.UNSORTED_PLAYLIST)
            } else {
                unsortedSongs.firstOrNull()?.id
            }
            LazyRow(contentPadding = PaddingValues(horizontal = ScreenHorizontalPadding), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Card(all, "Your whole sky") { onOpenList(null) } }
                item {
                    Card(
                        HomeList(
                            com.scell.moonlight.SongLibrary.UNSORTED_PLAYLIST,
                            "Unsorted",
                            unsortedSongs.size,
                            unsortedCover,
                        ),
                        if (unsortedSongs.isEmpty()) "All songs sorted" else "${unsortedSongs.size} ${if (unsortedSongs.size == 1) "song" else "songs"}",
                    ) { onOpenList(com.scell.moonlight.SongLibrary.UNSORTED_PLAYLIST) }
                }
                if (likedSongs.isNotEmpty()) {
                    item { Card(HomeList(PlayerViewModel.LIKED, "Liked", likedSongs.size, likedSongs.last().id), "${likedSongs.size} ${if (likedSongs.size == 1) "song" else "songs"}") { onOpenList(PlayerViewModel.LIKED) } }
                }
                if (recentSongs.isNotEmpty()) {
                    item { Card(HomeList(PlayerViewModel.RECENT, "Recently played", recentSongs.size, recentSongs.first().id), "${recentSongs.size} ${if (recentSongs.size == 1) "song" else "songs"}") { onOpenList(PlayerViewModel.RECENT) } }
                }
            }
        }
        if (PodcastHub.channels.isNotEmpty()) {
            item(key = "podcast-h") { ShelfTitle("Podcasts") }
            item(key = "podcast-shelf") {
                LazyRow(contentPadding = PaddingValues(horizontal = ScreenHorizontalPadding), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(PodcastHub.channels, key = { it.id }) { c ->
                        val n = c.shown.size
                        Card(HomeList(c.id, c.name, n, PodcastHub.imageId("c:" + c.id)), if (n == 0) "Nothing new" else "$n to listen to") { onOpenPodcasts(c.id) }
                    }
                }
            }
        }
        for ((si, shelf) in YtHome.shelves.withIndex()) {
            item(key = "ytm-h-$si") { ShelfTitle(shelf.title) }
            item(key = "ytm-$si") {
                LazyRow(contentPadding = PaddingValues(horizontal = ScreenHorizontalPadding), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    itemsIndexed(shelf.tracks, key = { i, t -> "$i-" + t.videoId }) { i, t ->
                        Column(Modifier.width(138.dp).bounceClick(role = Role.Button, scaleTo = 0.95f) { YtStream.play(shelf.tracks, i) }) {
                            Box(Modifier.size(138.dp).clip(RoundedCornerShape(6.dp)).background(tint.text.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                                UrlImage(t.coverUrl, Modifier.fillMaxSize()) {
                                    Icon(MoonIcons.MoonMusic, null, tint = tint.muted, modifier = Modifier.size(52.dp))
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(t.title, color = tint.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(t.artist, color = tint.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShelfTitle(text: String) {
    Text(
        text, color = LocalTint.current.text, fontSize = 20.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = ScreenHorizontalPadding, end = ScreenHorizontalPadding, top = 22.dp, bottom = 10.dp),
    )
}

@Composable
private fun Stat(value: Int, label: String) {
    val tint = LocalTint.current
    Row(verticalAlignment = Alignment.Bottom) {
        Text(value.toString(), color = tint.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.width(6.dp))
        Text(label, color = tint.muted, fontSize = 10.sp, letterSpacing = 1.sp)
    }
}

@Composable
private fun Tile(list: HomeList, modifier: Modifier, onClick: () -> Unit) {
    val tint = LocalTint.current
    Row(
        modifier.height(56.dp).background(tint.text.copy(alpha = 0.09f), RoundedCornerShape(6.dp))
            .clip(RoundedCornerShape(6.dp)).bounceClick(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TrackCover(list.coverId ?: "", Modifier.size(56.dp), 26.dp, RoundedCornerShape(0.dp))
        Text(
            list.title, color = tint.text, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 10.dp),
        )
    }
}

@Composable
private fun Card(list: HomeList, caption: String, onClick: () -> Unit) {
    val tint = LocalTint.current
    Column(Modifier.width(138.dp).bounceClick(role = Role.Button, scaleTo = 0.95f, onClick = onClick)) {
        TrackCover(list.coverId ?: "", Modifier.size(138.dp), 52.dp, RoundedCornerShape(6.dp))
        Spacer(Modifier.height(8.dp))
        Text(list.title, color = tint.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(caption, color = tint.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The moon: a faint disc with its rim, and the lit part of today's phase (viewBox 200, as in moon-theme.js). */
@Composable
private fun MoonBadge(fraction: Double, modifier: Modifier) {
    val color = LocalTint.current.text
    val lit = remember(fraction) {
        val d = MoonPhase.litPath(fraction, 100.0, 100.0, 85.0)
        if (d.isEmpty()) null else PathParser().parsePathString(d).toPath()
    }
    Canvas(modifier) {
        val k = size.minDimension / 200f
        scale(k, k, pivot = Offset.Zero) {
            drawCircle(color.copy(alpha = 0.12f), radius = 88f, center = Offset(100f, 100f))
            drawCircle(color.copy(alpha = 0.5f), radius = 88f, center = Offset(100f, 100f), style = Stroke(6f))
            lit?.let { drawPath(it, color) }
        }
    }
}
