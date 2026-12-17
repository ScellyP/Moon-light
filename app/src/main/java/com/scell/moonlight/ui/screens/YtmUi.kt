package com.scell.moonlight.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import com.scell.moonlight.ui.components.bounceClick
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.YtMusicBrowse
import com.scell.moonlight.ui.components.UrlImage
import com.scell.moonlight.ui.icons.MoonIcons
import com.scell.moonlight.ui.theme.LocalTint
import com.scell.moonlight.ui.theme.Tint

@Composable
private fun ActionPill(label: String, primary: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val tint = LocalTint.current
    Text(
        label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
        color = if (primary) tint.accentInk else tint.text,
        modifier = Modifier.clip(CircleShape)
            .background(if (primary) tint.accent else tint.text.copy(alpha = 0.12f))
            .bounceClick(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 11.dp),
    )
}

private fun LazyListScope.failure(title: String, message: String, button: String, onClick: () -> Unit) {
    item(key = "ytm-fail") {
        val tint = LocalTint.current
        Column(Modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 6.dp)) {
            Text(title, color = tint.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(message, color = tint.muted, fontSize = 14.sp)
            Spacer(Modifier.height(16.dp))
            ActionPill(button, primary = false, onClick = onClick)
        }
    }
}

@Composable
private fun Thumb(url: String?, size: Int, round: Boolean, letter: String) {
    val tint = LocalTint.current
    val shape = if (round) CircleShape else RoundedCornerShape(4.dp)
    Box(Modifier.size(size.dp).clip(shape).background(tint.text.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
        UrlImage(url, Modifier.fillMaxSize()) {
            if (letter.isNotEmpty()) Text(letter, color = tint.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            else Icon(MoonIcons.MoonMusic, null, tint = tint.muted, modifier = Modifier.size((size / 2).dp))
        }
    }
}

@Composable
private fun TrackLine(
    t: YtMusicBrowse.Track, checked: Boolean?, onClick: () -> Unit, onDownload: (() -> Unit)?, onQueue: (() -> Unit)? = null,
) {
    val tint = LocalTint.current
    if (onQueue != null) {
        com.scell.moonlight.ui.components.SwipeToQueue(onQueue) { TrackLine(t, checked, onClick, onDownload) }
        return
    }
    Row(
        Modifier.fillMaxWidth().height(60.dp).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (checked != null) {
            Box(
                Modifier.padding(end = 10.dp).size(22.dp).clip(CircleShape)
                    .background(if (checked) tint.accent else tint.text.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) Text("✓", color = tint.accentInk, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
        Thumb(t.coverUrl, 48, false, "")
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(t.title, color = tint.text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = listOfNotNull(t.artist.takeIf { it.isNotEmpty() }, t.album?.takeIf { it.isNotEmpty() }, t.duration?.takeIf { it.isNotEmpty() }).joinToString(" • ")
            Text(sub.ifEmpty { "Song" }, color = tint.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onDownload != null) {
            Box(
                Modifier.padding(start = 6.dp).size(40.dp).clip(CircleShape).background(tint.text.copy(alpha = 0.10f))
                    .clickable(role = Role.Button, onClick = onDownload),
                contentAlignment = Alignment.Center,
            ) { Icon(MoonIcons.Download, "Download ${t.title}", tint = tint.text, modifier = Modifier.size(20.dp)) }
        }
    }
}

/** The "@" search: artists and songs found on YouTube Music. */
fun LazyListScope.ytmSearch(
    state: YtmState, term: String, tint: Tint,
    onArtist: (YtMusicBrowse.Artist) -> Unit, onDownload: ((YtMusicBrowse.Track) -> Unit)?,
    onDidYouMean: (String) -> Unit, onRetry: () -> Unit, onOpenClassic: () -> Unit,
) {
    when (state) {
        YtmState.Loading -> statusNote("ytm-loading", "Searching YouTube Music…", "Looking for “$term” online.")
        is YtmState.Expired -> failure(
            "YouTube Sign-In Required",
            state.message,
            "Sign in to YouTube", onOpenClassic,
        )
        is YtmState.Failed -> failure("Search Failed", state.message, "Retry", onRetry)
        is YtmState.Ready -> {
            val data = state.data
            data.didYouMean?.let { dym ->
                item(key = "ytm-dym") {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 10.dp).clip(RoundedCornerShape(12.dp)).background(tint.text.copy(alpha = 0.08f)).padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Did you mean: ", color = tint.muted, fontSize = 14.sp)
                        Text("@$dym", color = tint.accent, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { onDidYouMean(dym) })
                        Text("?", color = tint.muted, fontSize = 14.sp)
                    }
                }
            }
            if (data.artists.isEmpty() && data.tracks.isEmpty()) {
                statusNote("ytm-none", "No online results for “$term”", "Check the spelling, or try searching for another artist or song name.")
                return
            }
            if (data.artists.isNotEmpty()) {
                sectionTitle("ytm-artists-h", "Artists (${data.artists.size})")
                itemsIndexed(data.artists, key = { i, a -> "ytm-ar-$i-" + a.id }) { _, a ->
                    InfoRow(
                        { Thumb(a.avatarUrl, 48, true, (a.name.firstOrNull() ?: '?').uppercaseChar().toString()) },
                        AnnotatedString(a.name), "Artist • Tap to browse discography & songs",
                    ) { onArtist(a) }
                }
            }
            if (data.tracks.isNotEmpty()) {
                sectionTitle("ytm-songs-h", "Songs (${data.tracks.size})")
                itemsIndexed(data.tracks, key = { i, t -> "ytm-tr-$i-" + t.videoId }) { i, t ->
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    TrackLine(
                        t, null,
                        onClick = { com.scell.moonlight.player.YtStream.play(data.tracks, i) },
                        onDownload = onDownload?.let { cb -> { cb(t) } },
                        onQueue = {
                            val added = com.scell.moonlight.player.YtStream.addNext(t)
                            android.widget.Toast.makeText(ctx, if (added) "Added to queue" else "This song is playing now", android.widget.Toast.LENGTH_SHORT).show()
                        },
                    )
                }
            }
        }
    }
}

/** One artist's page: section chips, albums or tracks, "Load more". The Download bar is drawn by the screen. */
fun LazyListScope.ytmArtist(
    b: ArtistBrowse, tint: Tint, onBack: () -> Unit, onOpenClassic: () -> Unit,
) {
    val album = b.album
    item(key = "ytm-head") {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(CircleShape).bounceClick(role = Role.Button, onClick = onBack), contentAlignment = Alignment.Center) {
                Icon(MoonIcons.ChevLeft, "Back", tint = tint.text, modifier = Modifier.size(24.dp))
            }
            Column(Modifier.padding(start = 6.dp)) {
                Text(album?.title ?: b.artist.name, color = tint.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (album != null) b.artist.name + (album.subtitle?.let { " • $it" } ?: "") else "YouTube Music Discography",
                    color = tint.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    if (album == null && b.sections.size > 1) {
        item(key = "ytm-chips") {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (sec in b.sections) {
                    val on = b.activeSection?.let { it.id == sec.id && it.params == sec.params } == true
                    Text(
                        sec.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        color = if (on) tint.accentInk else tint.text,
                        modifier = Modifier.clip(CircleShape).background(if (on) tint.accent else tint.text.copy(alpha = 0.12f))
                            .bounceClick(role = Role.Tab, scaleTo = 0.94f) { b.openSection(sec) }.padding(horizontal = 14.dp, vertical = 7.dp),
                    )
                }
            }
        }
    }
    val expired = b.expired
    val error = b.error
    when {
        expired != null -> failure("YouTube Sign-In Required", expired, "Sign in to YouTube", onOpenClassic)
        error != null -> failure("Search Failed", error, "Retry") { b.retry() }
        b.loading -> statusNote("ytm-loading", if (album != null) "Loading album…" else "Loading tracks…",
            "Fetching catalog for ${album?.title ?: b.artist.name}.")
        b.tracks.isEmpty() && (album != null || b.albums.isEmpty()) -> statusNote("ytm-nothing", "Nothing found", "This section does not have any items available.")
        b.tracks.isEmpty() -> {
            itemsIndexed(b.albums.chunked(2), key = { i, pair -> "ytm-al-$i-" + pair.first().id }) { _, pair ->
                Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (al in pair) {
                        Column(Modifier.weight(1f).bounceClick(role = Role.Button) { b.openAlbum(al) }) {
                            Box(Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(6.dp)).background(tint.text.copy(alpha = 0.12f))) {
                                UrlImage(al.coverUrl, Modifier.fillMaxSize()) {
                                    Icon(MoonIcons.MoonMusic, null, tint = tint.muted, modifier = Modifier.align(Alignment.Center).size(48.dp))
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(al.title, color = tint.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            al.subtitle?.let { Text(it, color = tint.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            loadMore(b, tint, "Load more")
        }
        else -> {
            val canDownload = com.scell.moonlight.player.AppSettings.hasDownloader
            itemsIndexed(b.tracks, key = { i, t -> "ytm-t-$i-" + t.videoId }) { idx, t ->
                TrackLine(
                    t,
                    if (canDownload) t.videoId in b.selected else null,
                    onClick = {
                        if (canDownload) b.toggle(t.videoId)
                        else com.scell.moonlight.player.YtStream.play(b.tracks, idx)
                    },
                    onDownload = null,
                )
            }
            loadMore(b, tint, "Load more songs")
        }
    }
}

private fun LazyListScope.loadMore(b: ArtistBrowse, tint: Tint, label: String) {
    if (b.continuation == null) return
    item(key = "ytm-more") {
        Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
            ActionPill(if (b.moreLoading) "Loading more…" else label, primary = false, enabled = !b.moreLoading) { b.loadMore() }
        }
    }
}

/** The bar under an artist page's track list: Select all and Download (n) / Download All (n). */
@Composable
fun YtmDownloadBar(b: ArtistBrowse, onDownload: (List<YtMusicBrowse.Track>, String) -> Unit, modifier: Modifier = Modifier) {
    val count = b.selected.size
    val total = b.tracks.size
    Row(modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ActionPill(if (count == total && total > 0) "Deselect all" else "Select all", primary = false) { b.selectAll() }
        ActionPill(if (count > 0) "Download ($count)" else "Download All ($total)", primary = true) {
            val targets = if (count > 0) b.tracks.filter { it.videoId in b.selected } else b.tracks
            if (targets.isNotEmpty()) onDownload(targets, b.album?.title ?: b.artist.name.ifEmpty { "Songs" })
        }
    }
}

