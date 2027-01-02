package com.scell.moonlight.ui.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import com.scell.moonlight.ui.components.TrackCover
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.PodcastHub
import com.scell.moonlight.ui.icons.MoonIcons
import com.scell.moonlight.ui.navigation.LocalBottomChromeHeight
import com.scell.moonlight.ui.theme.LocalTint
import java.text.DateFormat
import java.util.Date

/** One channel: its episodes (as many as set in Settings, the ones you have not listened to). The "..." button opens the channel's options. */
@Composable
fun PodcastChannelScreen(channelId: String, onBack: () -> Unit) {
    val tint = LocalTint.current
    var options by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { PodcastHub.refresh() }
    val c = PodcastHub.channels.firstOrNull { it.id == channelId }
    if (c == null) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Box(Modifier.size(56.dp).clickable(role = Role.Button, onClick = onBack), contentAlignment = Alignment.Center) { Icon(MoonIcons.ChevLeft, "Back", tint = tint.text, modifier = Modifier.size(26.dp)) }
        }
        return
    }
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(64.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.padding(start = 4.dp).size(48.dp).clickable(role = Role.Button, onClick = onBack), contentAlignment = Alignment.Center) {
                Icon(MoonIcons.ChevLeft, "Back", tint = tint.text, modifier = Modifier.size(26.dp))
            }
            TrackCover(PodcastHub.imageId("c:" + c.id), Modifier.size(44.dp), 20.dp, CircleShape)
            Spacer(Modifier.width(12.dp))
            Text(c.name, color = tint.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Box(Modifier.size(48.dp).clickable(role = Role.Button) { options = true }, contentAlignment = Alignment.Center) {
                Icon(MoonIcons.More, "Options", tint = tint.text, modifier = Modifier.size(24.dp))
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, bottom = LocalBottomChromeHeight.current + 16.dp)) {
            item {
                Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Column(Modifier.fillMaxWidth().padding(top = 18.dp)) {
                        if (c.shown.isEmpty()) Text("Nothing new to listen to.", color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
                        c.shown.forEach { ep ->
                            val playable = ep.state == "done" && ep.path.isNotEmpty()
                            val hasDownloader = com.scell.moonlight.player.AppSettings.hasDownloader
                            val status = when (ep.state) {
                                "done" -> if (ep.positionSec > 0) "Continue at ${ep.positionSec / 60}:${"%02d".format(ep.positionSec % 60)}" else "Downloaded"
                                "queued" -> "Waiting to download"
                                "downloading" -> "Downloading..."
                                "failed" -> "Failed: " + ep.message.ifEmpty { "tap to try again" }
                                else -> if (hasDownloader) "Tap to download" else "Downloader extension required"
                            }
                            val ctx = androidx.compose.ui.platform.LocalContext.current
                            androidx.compose.runtime.key(ep.videoId) {
                            EpisodeSwipe(c.id, ep) {
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                    .clickable(role = Role.Button) {
                                        if (playable) PodcastHub.play(c.name, ep)
                                        else if (!hasDownloader) {
                                            android.widget.Toast.makeText(ctx, "Install the Downloader extension in Settings → Downloads", android.widget.Toast.LENGTH_SHORT).show()
                                        } else if (ep.state != "queued" && ep.state != "downloading") PodcastHub.download(c.id, ep.videoId)
                                    }.padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TrackCover(PodcastHub.imageId("v:" + ep.videoId), Modifier.size(width = 80.dp, height = 45.dp), 20.dp, RoundedCornerShape(6.dp))
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(ep.title, color = tint.text, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    val date = if (ep.published > 0) DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ep.published)) + " · " else ""
                                    Text(date + status, color = if (playable) tint.accent else tint.muted, fontSize = 12.sp)
                                }
                                // A button, not a status: it marks the episode as listened, downloaded or not (5 seconds to undo).
                                Box(
                                    Modifier.padding(start = 6.dp).size(38.dp).clip(CircleShape)
                                        .border(1.5.dp, tint.muted, CircleShape)
                                        .clickable(role = Role.Button, onClickLabel = "Mark as listened") { PodcastHub.markListenedUndoable(c.id, ep.videoId) },
                                    contentAlignment = Alignment.Center,
                                ) { Icon(MoonIcons.Check, "Mark as listened", tint = tint.muted, modifier = Modifier.size(20.dp)) }
                            }
                            }
                            }
                        }
                        if (c.hidden > 0) Text("${c.hidden} listened, hidden", color = tint.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
    UndoBar(Modifier.align(Alignment.BottomCenter))
    }
    if (options) PodcastOptionsSheet(c) { options = false }
}

/** "Marked as listened  UNDO": stays for 5 seconds with a thin line that runs out; UNDO brings the episode back. */
@Composable
private fun UndoBar(modifier: Modifier = Modifier) {
    val tint = LocalTint.current
    val u = PodcastHub.undo
    val progress = remember { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(u) {
        if (u != null) {
            progress.snapTo(1f)
            progress.animateTo(0f, androidx.compose.animation.core.tween(PodcastHub.UNDO_MS.toInt(), easing = androidx.compose.animation.core.LinearEasing))
        }
    }
    androidx.compose.animation.AnimatedVisibility(
        visible = u != null,
        modifier = modifier,
        enter = androidx.compose.animation.slideInVertically(androidx.compose.animation.core.tween(220)) { it } + androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(180)),
        exit = androidx.compose.animation.slideOutVertically(androidx.compose.animation.core.tween(180)) { it } + androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(150)),
    ) {
        val shape = RoundedCornerShape(12.dp)
        Box(
            Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 16.dp).fillMaxWidth()
                .clip(shape).background(androidx.compose.ui.graphics.lerp(tint.bg, tint.text, 0.16f))
                .border(1.dp, tint.text.copy(alpha = 0.15f), shape),
        ) {
            Row(Modifier.fillMaxWidth().height(52.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Marked as listened", color = tint.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Text(
                    "UNDO", color = tint.accent, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable(role = Role.Button) { PodcastHub.undoListened() }.padding(horizontal = 16.dp, vertical = 16.dp),
                )
            }
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(progress.value).height(2.dp).background(tint.accent))
        }
    }
}

/** Podcasts: the channels you follow, listed like playlists, and a field to add one. */
@Composable
fun PodcastsScreen(onBack: () -> Unit, onOpen: (String) -> Unit = {}) {
    val tint = LocalTint.current
    var input by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { PodcastHub.refresh() }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(56.dp)) {
            Box(
                Modifier.align(Alignment.CenterStart).padding(start = 4.dp).size(48.dp).clickable(role = Role.Button, onClick = onBack),
                contentAlignment = Alignment.Center,
            ) { Icon(MoonIcons.ChevLeft, "Back", tint = tint.text, modifier = Modifier.size(26.dp)) }
            Text("Podcasts", color = tint.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center))
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, bottom = LocalBottomChromeHeight.current + 16.dp)) {
            item {
                Text("Add a channel", color = tint.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
                Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(tint.text.copy(alpha = 0.14f))
                            .border(1.dp, tint.text.copy(alpha = 0.35f), RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 14.dp),
                    ) {
                        if (input.isEmpty()) Text("Channel link, @name or id", color = tint.muted, fontSize = 16.sp)
                        BasicTextField(
                            value = input, onValueChange = { input = it }, singleLine = true,
                            textStyle = TextStyle(color = tint.text, fontSize = 16.sp), cursorBrush = SolidColor(tint.accent),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { PodcastHub.add(input); input = "" }),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Text(
                        "Add", color = tint.bg, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 10.dp).clip(RoundedCornerShape(12.dp))
                            .background(if (PodcastHub.busy) tint.muted else tint.text)
                            .clickable(enabled = !PodcastHub.busy, role = Role.Button) { PodcastHub.add(input); input = "" }
                            .padding(horizontal = 22.dp, vertical = 14.dp),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(PodcastHub.message.ifEmpty { "Each channel shows its ${com.scell.moonlight.player.AppSettings.podcastShown} newest episodes you have not listened to." }, color = tint.muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Text(
                        "Check now", color = if (PodcastHub.busy) tint.muted else tint.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable(enabled = !PodcastHub.busy, role = Role.Button) { PodcastHub.checkNow() }.padding(start = 8.dp, top = 8.dp, bottom = 8.dp),
                    )
                }
            }
            if (PodcastHub.channels.isEmpty()) item {
                Text("No channels yet. Add a YouTube channel above.", color = tint.muted, fontSize = 14.sp, modifier = Modifier.padding(vertical = 24.dp))
            }
            items(PodcastHub.channels, key = { it.id }) { c -> PodcastChannelRow(c, onClick = { onOpen(c.id) }) }
        }
    }
}

/** A channel as a list row, like a playlist: round picture, name, and how many episodes wait. */
@Composable
fun PodcastChannelRow(c: PodcastHub.Channel, trailing: @Composable () -> Unit = {}, onClick: (() -> Unit)? = null) {
    val tint = LocalTint.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).let { if (onClick != null) it.clickable(role = Role.Button, onClick = onClick) else it }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TrackCover(PodcastHub.imageId("c:" + c.id), Modifier.size(56.dp), 24.dp, CircleShape)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(c.name, color = tint.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val n = c.shown.size
            val latest = if (c.latest > 0) " · latest " + DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(c.latest)) else ""
            Text((if (n == 0) "Nothing new" else "$n to listen to") + latest, color = tint.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}


/**
 * Swipe an episode: to the left downloads it; to the right deletes the download (if there is one) and marks the episode
 * listened, which hides it and lets the next older one take its place.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun EpisodeSwipe(channelId: String, ep: PodcastHub.Episode, content: @Composable () -> Unit) {
    val tint = LocalTint.current
    val hasDownloader = com.scell.moonlight.player.AppSettings.hasDownloader
    val canDownload = hasDownloader && ep.state != "done" && ep.state != "queued" && ep.state != "downloading"
    val state = androidx.compose.material3.rememberSwipeToDismissBoxState(
        confirmValueChange = { v ->
            when (v) {
                androidx.compose.material3.SwipeToDismissBoxValue.EndToStart -> { if (canDownload) PodcastHub.download(channelId, ep.videoId); false }
                androidx.compose.material3.SwipeToDismissBoxValue.StartToEnd -> { PodcastHub.dismissEpisode(channelId, ep); true }
                else -> false
            }
        },
    )
    androidx.compose.material3.SwipeToDismissBox(
        state = state,
        backgroundContent = {
            val toRight = state.dismissDirection == androidx.compose.material3.SwipeToDismissBoxValue.StartToEnd
            Box(
                Modifier.fillMaxSize().padding(horizontal = 20.dp),
                contentAlignment = if (toRight) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                if (state.dismissDirection != androidx.compose.material3.SwipeToDismissBoxValue.Settled) {
                    Icon(if (toRight) MoonIcons.Check else MoonIcons.Download, if (toRight) "Mark listened" else "Download", tint = tint.accent, modifier = Modifier.size(26.dp))
                }
            }
        },
    ) {
        Box(Modifier.background(tint.bg)) { content() }
    }
}
