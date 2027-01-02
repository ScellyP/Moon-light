package com.scell.moonlight.ui.screens

import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.AnimatedVisibility
import android.graphics.BitmapFactory
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.ArtworkLoader
import com.scell.moonlight.player.PlayerController
import com.scell.moonlight.player.SongMemory
import com.scell.moonlight.player.Repeat
import com.scell.moonlight.ui.components.SeekBar
import com.scell.moonlight.ui.components.bounceClick
import com.scell.moonlight.ui.icons.MoonIcons
import com.scell.moonlight.ui.theme.LocalTint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import com.scell.moonlight.ui.components.PlayerSheet

/**
 * Now playing (#sp-view-track): top bar, big cover you can swipe to skip, title and artist, seek bar and the
 * five transport buttons. Like, Add to playlist, the "..." sheet, A-B repeat, volume and sleep come back with
 * the song menu and settings stages.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NowPlayingScreen(onBack: () -> Unit) {
    val state = PlayerController.state
    val tint = LocalTint.current
    val track = state.currentTrack
    var showMore by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    var showSleep by remember { mutableStateOf(false) }

    val context = androidx.compose.ui.platform.LocalContext.current
    Column(
        Modifier.fillMaxSize()
            .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(androidx.compose.ui.graphics.lerp(tint.bg, tint.accent, 0.35f), tint.bg)))
            .statusBarsPadding().navigationBarsPadding(),
    ) {
        // Top bar: back chevron, the list the song is playing from, and a spacer where "..." goes later.
        Row(
            Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconTap(MoonIcons.ChevDown, "Back to songs", tint.text, onBack)
            val episode = track != null && com.scell.moonlight.player.PodcastHub.isEpisode(track.id)
            val sourceList = state.sourceList
            val isVirtualList = com.scell.moonlight.player.PlayerViewModel.isVirtual(sourceList)
            val source = when {
                track == null -> ""
                episode -> "Playing from Podcast"
                com.scell.moonlight.player.YtStream.isOnline(track.id) -> "Playing from YouTube Music"
                sourceList != null && !isVirtualList -> "Playing from Playlist"
                else -> "Playing from Library"
            }
            val sourceName = when {
                track == null -> ""
                episode -> track.artist
                com.scell.moonlight.player.YtStream.isOnline(track.id) -> "Similar songs"
                isVirtualList -> com.scell.moonlight.player.PlayerViewModel.listTitle(sourceList)
                else -> sourceList ?: "All songs"
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(source, color = tint.text, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(sourceName, color = tint.text, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconTap(MoonIcons.More, "More", tint.text) { showMore = true }
        }
        if (showMore) PlayerSheet(onDismiss = { showMore = false }, onOpenQueue = { showMore = false; showQueue = true })
        if (showQueue) com.scell.moonlight.ui.components.QueueSheet(onDismiss = { showQueue = false })
        if (showSleep) com.scell.moonlight.ui.components.SleepTimerSheet(onDismiss = { showSleep = false })

        Column(
            Modifier.weight(1f, fill = false).widthIn(max = 440.dp).fillMaxWidth().align(Alignment.CenterHorizontally).padding(horizontal = 24.dp),
        ) {
            androidx.compose.foundation.layout.BoxWithConstraints(
                Modifier.weight(1f, fill = false).fillMaxWidth().padding(top = 12.dp, bottom = 28.dp),
                contentAlignment = Alignment.Center,
            ) {
                val side = minOf(maxWidth, maxHeight)
                CoverPager(Modifier.size(side))
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        track?.title ?: "The sky is quiet",
                        color = tint.text,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 27.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Clip,
                        modifier = Modifier.basicMarquee(),
                    )
                    Text(
                        if (track != null) track.artist else "Pick a star below",
                        color = tint.muted,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
                if (track != null) {
                    val likedIds by SongMemory.liked.collectAsState()
                    val liked = track.id in likedIds
                    // Only a liked song shows the green check (tap to remove); there is no plus.
                    AnimatedVisibility(
                        visible = liked,
                        enter = androidx.compose.animation.scaleIn(androidx.compose.animation.core.spring(dampingRatio = 0.45f, stiffness = 400f)) + androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(120)),
                        exit = androidx.compose.animation.scaleOut(androidx.compose.animation.core.tween(140)) + androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(140)),
                    ) { Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(40.dp).clip(CircleShape)
                            .background(if (liked) tint.accent else Color.Transparent)
                            .border(2.dp, if (liked) tint.accent else tint.text, CircleShape)
                            .clickable(role = Role.Button) { SongMemory.toggleLike(track) },
                    ) {
                        Icon(if (liked) MoonIcons.Check else MoonIcons.Plus, if (liked) "Remove from Liked" else "Like", tint = if (liked) tint.bg else tint.text, modifier = Modifier.size(22.dp))
                    } }
                }
            }

            var scrubMs by remember { mutableStateOf<Long?>(null) }
            Column(Modifier.padding(top = 14.dp)) {
                SeekBar(
                    positionMs = state.positionMs,
                    durationMs = state.durationMs,
                    color = tint.text,
                    enabled = track != null,
                    onSeek = { PlayerController.seekTo(it) },
                    onScrub = { scrubMs = it },
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(formatTime(scrubMs ?: state.positionMs), color = tint.muted, fontSize = 11.sp)
                    Text(formatTime(state.durationMs), color = tint.muted, fontSize = 11.sp)
                }
            }
        }

        Row(
            Modifier.widthIn(max = 440.dp).fillMaxWidth().align(Alignment.CenterHorizontally)
                .padding(top = 10.dp).padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val idle = if (track == null) 0.3f else 1f
            TransportButton(
                MoonIcons.Shuffle, "Shuffle", 24.dp,
                if (state.shuffle) tint.accent else tint.text,
            ) { PlayerController.toggleShuffle() }
            TransportButton(MoonIcons.PrevSolid, "Previous track", 32.dp, tint.text, Modifier.alpha(idle)) { PlayerController.previous() }
            val playSrc = remember { MutableInteractionSource() }
            val playPressed by playSrc.collectIsPressedAsState()
            val playScale by androidx.compose.animation.core.animateFloatAsState(
                if (playPressed) 0.9f else 1f, androidx.compose.animation.core.spring(dampingRatio = 0.5f, stiffness = 500f), label = "play-press",
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(66.dp)
                    .graphicsLayer { scaleX = playScale; scaleY = playScale }
                    .clip(CircleShape)
                    .background(tint.text)
                    .alpha(idle)
                    .clickable(
                        interactionSource = playSrc,
                        indication = null,
                        role = Role.Button,
                        onClick = { PlayerController.togglePlay() },
                    ),
            ) {
                if (state.loading) ButtonSpinner(color = tint.bg, modifier = Modifier.size(30.dp))
                else androidx.compose.animation.Crossfade(state.isPlaying, animationSpec = androidx.compose.animation.core.tween(160), label = "play-pause") { playing ->
                    Icon(
                        if (playing) MoonIcons.PauseSolid else MoonIcons.PlaySolid,
                        contentDescription = if (playing) "Pause" else "Play",
                        tint = tint.bg,
                        modifier = Modifier.size(32.dp),
                    )
                }
            }
            TransportButton(MoonIcons.NextSolid, "Next track", 32.dp, tint.text, Modifier.alpha(if (state.nextReady) idle else 0.3f)) { PlayerController.next() }
            TransportButton(
                if (state.repeat == Repeat.ONE) MoonIcons.RepeatOne else MoonIcons.Repeat,
                "Repeat", 24.dp,
                if (state.repeat == Repeat.OFF) tint.text else tint.accent,
            ) { PlayerController.cycleRepeat() }
        }
        Row(
            Modifier.widthIn(max = 440.dp).fillMaxWidth().align(Alignment.CenterHorizontally).padding(top = 22.dp).padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // A streamed song gets Download here; the sleep timer is hidden while streaming.
                if (com.scell.moonlight.player.AppSettings.hasDownloader && track != null && com.scell.moonlight.player.YtStream.isOnline(track.id)) IconTap(MoonIcons.Download, "Download", tint.text) {
                    val t = com.scell.moonlight.YtMusicBrowse.Track(
                        track.title, track.artist, track.album.ifBlank { null }, null,
                        com.scell.moonlight.player.YtStream.videoIdOf(track.id), com.scell.moonlight.player.YtStream.coverUrl(track.id),
                    )
                    val folder = track.artist.takeIf { it.isNotEmpty() && it != "Unknown" } ?: "Songs"
                    val ok = com.scell.moonlight.player.Ytm.download(context.applicationContext, listOf(t), folder)
                    android.widget.Toast.makeText(context, if (ok) "Download started" else "Could not start the download", android.widget.Toast.LENGTH_SHORT).show()
                } else TransportButton(
                    MoonIcons.Timer, "Sleep timer", 24.dp,
                    if (com.scell.moonlight.player.SleepTimer.minutes == com.scell.moonlight.player.SleepTimer.OFF) tint.text else tint.accent,
                ) { showSleep = true }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (track != null) IconTap(MoonIcons.Share, "Share", tint.text) { com.scell.moonlight.player.ShareAction.share(context, track) }
                IconTap(MoonIcons.Queue, "Queue", tint.text) { showQueue = true }
            }
        }
    }
}

/** The cover. Swiping it left or right skips songs: the pager runs over the play order. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CoverPager(modifier: Modifier = Modifier) {
    val state = PlayerController.state
    val tint = LocalTint.current
    val ids = state.queueIds
    val index = state.queueIndex
    val pager = rememberPagerState(initialPage = index.coerceAtLeast(0)) { ids.size.coerceAtLeast(1) }

    // The queue moved on its own (song ended, Next, notification button): bring the pager along.
    // This is a jump, not an animation, and the settle listener below ignores it: animating across hundreds of
    // pages (shuffle reorders the whole queue) made every page passed on the way count as a song the user chose.
    var programmatic by remember { mutableStateOf(false) }
    LaunchedEffect(index, ids.size) {
        if (index >= 0 && index < ids.size && pager.currentPage != index) {
            programmatic = true
            try {
                if (kotlin.math.abs(pager.currentPage - index) == 1) pager.animateScrollToPage(index) else pager.scrollToPage(index)
            } finally {
                programmatic = false
            }
        }
    }
    // The finger moved the pager: play the song it settled on.
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.distinctUntilChanged().collect { page ->
            if (!programmatic && state.queueIds.isNotEmpty() && page != state.queueIndex) PlayerController.playIndex(page)
        }
    }

    HorizontalPager(
        state = pager,
        pageSpacing = 16.dp,
        userScrollEnabled = ids.size > 1 && state.nextReady,
        modifier = modifier.fillMaxWidth().aspectRatio(1f),
    ) { page ->
        val id = ids.getOrNull(page)
        val context = androidx.compose.ui.platform.LocalContext.current
        // An episode's picture is a 16:9 video thumbnail: it gets a wide frame of its own instead of being cropped square.
        val wide = id != null && com.scell.moonlight.player.PodcastHub.isEpisode(id)
        // The cover eases down a little while the music is paused, and back up when it plays.
        val coverScale by androidx.compose.animation.core.animateFloatAsState(
            if (state.isPlaying) 1f else 0.9f,
            androidx.compose.animation.core.spring(dampingRatio = 0.7f, stiffness = 260f), label = "cover-scale",
        )
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = (if (wide) Modifier.fillMaxWidth().aspectRatio(16f / 9f) else Modifier.fillMaxSize())
                .graphicsLayer { scaleX = coverScale; scaleY = coverScale }
                .androidxPointerDoubleTap { openOnYouTube(context) }
                .shadow(14.dp, RoundedCornerShape(12.dp))
                .clip(RoundedCornerShape(12.dp))
                .background(tint.text.copy(alpha = 0.12f)),
        ) {
            val art by produceState<ImageBitmap?>(null, id) {
                value = if (id == null) null else withContext(Dispatchers.IO) {
                    ArtworkLoader.load(id)?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
                }
            }
            val bitmap = art
            val artAlpha by androidx.compose.animation.core.animateFloatAsState(if (bitmap != null) 1f else 0f, androidx.compose.animation.core.tween(260), label = "art-fade")
            if (bitmap != null) {
                Image(bitmap, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().graphicsLayer { alpha = artAlpha })
            } else {
                Icon(MoonIcons.MoonMusic, contentDescription = null, tint = tint.muted, modifier = Modifier.size(72.dp))
            }
        }
        }
    }
}

@Composable
private fun ButtonSpinner(color: Color, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "play-spinner")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(850, easing = LinearEasing)),
        label = "play-spinner-angle",
    )
    Canvas(modifier) {
        val strokePx = 3.dp.toPx()
        drawCircle(color = color.copy(alpha = 0.25f), style = Stroke(width = strokePx))
        drawArc(
            color = color,
            startAngle = angle,
            sweepAngle = 220f,
            useCenter = false,
            style = Stroke(width = strokePx, cap = StrokeCap.Round),
        )
    }
}

@Composable
private fun IconTap(icon: ImageVector, description: String, color: Color, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(48.dp).clip(CircleShape).bounceClick(onClick = onClick),
    ) {
        Icon(icon, contentDescription = description, tint = color, modifier = Modifier.size(24.dp))
    }
}

@Composable
private fun TransportButton(
    icon: ImageVector,
    description: String,
    iconSize: androidx.compose.ui.unit.Dp,
    color: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    // Shuffle and repeat change colour smoothly when switched.
    val shownColor by androidx.compose.animation.animateColorAsState(color, androidx.compose.animation.core.tween(220), label = "transport-tint")
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(48.dp).bounceClick(onClick = onClick),
    ) {
        Icon(icon, contentDescription = description, tint = shownColor, modifier = Modifier.size(iconSize))
    }
}

private fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}

/** Double tap on the cover: [action] runs (the page of the playing video on YouTube, 3 seconds before where it is now). */
private fun Modifier.androidxPointerDoubleTap(action: () -> Unit): Modifier =
    this.pointerInput(Unit) { detectTapGestures(onDoubleTap = { action() }) }

/** Opens the playing song or episode on YouTube at (position - 3 s). Says so when it has no YouTube page. */
private fun openOnYouTube(context: android.content.Context) {
    val track = PlayerController.state.currentTrack ?: return
    val at = (PlayerController.state.positionMs / 1000 - 3).coerceAtLeast(0)
    val main = android.os.Handler(android.os.Looper.getMainLooper())
    Thread {
        val videoId = com.scell.moonlight.player.PodcastHub.videoIdOf(track.id) ?: try { com.scell.moonlight.player.YtSync.videoIdFor(track) } catch (e: Exception) { null }
        main.post {
            if (videoId == null) {
                android.widget.Toast.makeText(context, "This song has no YouTube page", android.widget.Toast.LENGTH_SHORT).show()
            } else {
                val uri = android.net.Uri.parse("https://www.youtube.com/watch?v=$videoId&t=${at}s")
                try { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                catch (e: Exception) { android.widget.Toast.makeText(context, "Could not open YouTube", android.widget.Toast.LENGTH_SHORT).show() }
            }
        }
    }.start()
}
