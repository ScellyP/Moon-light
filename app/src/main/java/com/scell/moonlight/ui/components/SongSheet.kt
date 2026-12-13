package com.scell.moonlight.ui.components

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.PlayerController
import com.scell.moonlight.player.PlayerViewModel
import com.scell.moonlight.player.Repeat
import com.scell.moonlight.player.SongMemory
import com.scell.moonlight.player.YtStream
import com.scell.moonlight.player.SongOps
import com.scell.moonlight.player.Track
import com.scell.moonlight.ui.activityViewModel
import com.scell.moonlight.ui.icons.MoonIcons
import com.scell.moonlight.ui.theme.LocalTint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Page { MENU, EDIT, ADD_TO, MOVE_TO, DELETE, SIMILAR, TRIM }

/**
 * The "..." menu of a song (#sp-sheet and song-menu.js): Edit song info, Share song, Like, Add to playlist, Move /
 * Remove (when opened inside a playlist), Add to Queue, Go to Queue, Play on loop and Delete. Sleep timer and
 * "Current playback order" come back with the Now Playing stage.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongSheet(
    track: Track,
    onDismiss: () -> Unit,
    onAddToQueue: () -> Unit,
    onGoToQueue: () -> Unit,
    vm: PlayerViewModel = activityViewModel(),
) {
    val tint = LocalTint.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val likedIds by SongMemory.liked.collectAsState()
    val liked = track.id in likedIds
    val allTracks by vm.tracks.collectAsState()
    val visible by vm.visibleTracks.collectAsState()
    val listName by vm.selectedList.collectAsState()
    val inPlaylist = listName != null && listName != PlayerViewModel.LIKED && listName != PlayerViewModel.RECENT &&
        track.playlists.any { it.equals(listName, true) }
    val state = PlayerController.state
    val looping = state.currentTrack?.id == track.id && state.repeat == Repeat.ONE
    var page by remember { mutableStateOf(Page.MENU) }
    val canTrim = !YtStream.isOnline(track.id) && track.id.endsWith(".mp3", ignoreCase = true)      // only an MP3 on the phone can be cut
    var canUndo by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(track.id) { if (canTrim) canUndo = withContext(Dispatchers.IO) { SongOps.canUndoTrim(track) } }
    var similar by remember { mutableStateOf<List<com.scell.moonlight.YtMusicBrowse.Track>?>(null) }
    androidx.compose.runtime.LaunchedEffect(page) {
        if (page == Page.SIMILAR && similar == null) {
            similar = try { YtStream.fetchSimilar(context.applicationContext, track) } catch (e: Exception) { emptyList() }
        }
    }

    fun say(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    /** Runs [work] off the main thread, tells the result, rescans the library and closes the sheet. */
    fun run(ok: String, fail: String, work: () -> Boolean) {
        scope.launch {
            val done = withContext(Dispatchers.IO) { try { work() } catch (e: Exception) { false } }
            say(if (done) ok else fail)
            if (done) vm.refresh()
            onDismiss()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = lerp(tint.bg, tint.text, 0.10f),
        contentColor = tint.text,
    ) {
        Column(Modifier.navigationBarsPadding().imePadding().padding(bottom = 12.dp).verticalScroll(rememberScrollState())) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TrackCover(track.id, Modifier.size(56.dp), 24.dp, RoundedCornerShape(4.dp))
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(track.title, color = tint.text, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (track.artist.isNotEmpty()) {
                        Text(track.artist, color = tint.muted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (!YtStream.isOnline(track.id)) {
                        val w = com.scell.moonlight.player.LoudnessWorker
                        val m = remember(w.done, w.lastInfo) { com.scell.moonlight.player.LoudnessStore.get(java.io.File(track.id)) }
                        Text(
                            if (m != null) "Loudness %.1f LUFS, peak %.1f dB".format(m.lufs, m.peakDb) else "Loudness not measured yet",
                            color = tint.muted, fontSize = 12.sp, maxLines = 1,
                        )
                    }
                }
            }
            when (page) {
                Page.MENU -> {
                    SheetRow(MoonIcons.Pencil, "Edit song info") { page = Page.EDIT }
                    if (canTrim) SheetRow(MoonIcons.Pencil, "Trim song") { page = Page.TRIM }
                    if (canUndo) SheetRow(MoonIcons.Refresh, "Undo last trim") {
                        scope.launch {
                            val problem = withContext(Dispatchers.IO) { SongOps.undoTrim(track) }
                            if (problem == null) { say("Trim undone"); vm.refresh(); onDismiss() } else say(problem)
                        }
                    }
                    if (!YtStream.isOnline(track.id) && com.scell.moonlight.player.LoudnessStore.get(java.io.File(track.id)) == null) {
                        SheetRow(MoonIcons.Refresh, "Measure loudness") {
                            com.scell.moonlight.player.LoudnessWorker.measureSoon(track.id, force = true)
                            say("Measuring in the background")
                            onDismiss()
                        }
                    }
                    SheetRow(MoonIcons.Share, "Share song") {
                        if (!SongOps.share(context, track)) say("Could not share this song")
                        onDismiss()
                    }
                    SheetRow(if (liked) MoonIcons.HeartFilled else MoonIcons.Heart, if (liked) "Remove from Liked" else "Like") {
                        SongMemory.toggleLike(track)
                        onDismiss()
                    }
                    SheetRow(MoonIcons.PlaylistAdd, "Add to playlist") { page = Page.ADD_TO }
                    if (inPlaylist) {
                        SheetRow(MoonIcons.Queue, "Move to another playlist") { page = Page.MOVE_TO }
                        SheetRow(MoonIcons.CircleMinus, "Remove from this playlist") {
                            run("Removed from this playlist", "Could not remove it from this playlist") { SongOps.removeFromPlaylist(track, listName!!) }
                        }
                    }
                    SheetRow(MoonIcons.MoonMusic, "Play similar songs") { page = Page.SIMILAR }
                    SheetRow(MoonIcons.QueueAdd, "Add to Queue", onAddToQueue)
                    SheetRow(MoonIcons.Queue, "Go to Queue", onGoToQueue)
                    SheetRow(MoonIcons.RepeatOne, if (looping) "Stop looping this song" else "Play on loop") {
                        val now = PlayerController.loopSong(track.id, visible.map { it.id })
                        say(if (now) "Playing this song on loop" else "Loop off")
                        onDismiss()
                    }
                    SheetRow(MoonIcons.Trash, "Delete") { page = Page.DELETE }
                }
                Page.TRIM -> {
                    BackRow("Trim song") { page = Page.MENU }
                    var plan by remember { mutableStateOf<SongOps.TrimPlan?>(null) }
                    var read by remember { mutableStateOf(false) }          // false while the file is being read
                    var busy by remember { mutableStateOf(false) }
                    androidx.compose.runtime.LaunchedEffect(track.id) { plan = withContext(Dispatchers.IO) { SongOps.trimPlan(track) }; read = true }
                    val p = plan
                    when {
                        !read -> Text("Reading the song…", color = tint.muted, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
                        p == null -> Text("This song could not be read, so it cannot be trimmed.", color = tint.muted, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
                        else -> TrimDialog(
                            title = track.title, durationMs = p.fullMs, busy = busy,
                            startAtMs = p.startAt, endAtMs = p.endAt, wideTimeline = p.onVideo,
                            note = if (p.onVideo) "This song is a chapter. Its video's whole audio was kept, so you can choose any part of the video."
                                else "The change cannot be undone. The cover and tags stay.",
                            onCancel = { page = Page.MENU },
                            onApply = { s, e ->
                                busy = true
                                scope.launch {
                                    val problem = withContext(Dispatchers.IO) { SongOps.trim(track, s, e, onVideo = p.onVideo) }
                                    busy = false
                                    if (problem == null) { say("Trimmed “${track.title}”"); vm.refresh(); onDismiss() } else say(problem)
                                }
                            },
                        )
                    }
                }
                Page.EDIT -> EditPage(track, onBack = { page = Page.MENU }, onTrim = if (canTrim) ({ page = Page.TRIM }) else null) { title, artist, album, reset ->
                    run(if (reset) "Back to the file's info" else "Saved", "Could not save the changes") {
                        if (reset) SongOps.resetEdit(track) else SongOps.saveEdit(track, title, artist, album)
                    }
                }
                Page.ADD_TO, Page.MOVE_TO -> {
                    val moving = page == Page.MOVE_TO
                    PlaylistPicker(
                        names = com.scell.moonlight.player.PlaylistOps.namesByRecent(allTracks),
                        member = track.playlists,
                        title = if (moving) "Move to playlist" else "Add to playlist",
                        onBack = { page = Page.MENU },
                        onPick = { name ->
                            if (!moving && track.playlists.any { it.equals(name, true) }) { say("Already in $name"); onDismiss() }
                            else run(if (moving) "Moved to $name" else "Added to $name", "Could not change the playlist") {
                                SongOps.addToPlaylist(track, name) && (!moving || SongOps.removeFromPlaylist(track, listName!!))
                            }
                        },
                        onCreate = { name ->
                            run(if (moving) "Moved to $name" else "Added to $name", "Could not make that playlist") {
                                SongOps.addToNewPlaylist(track, name) && (!moving || SongOps.removeFromPlaylist(track, listName!!))
                            }
                        },
                    )
                }
                Page.SIMILAR -> {
                    BackRow("Similar songs") { page = Page.MENU }
                    when {
                        similar == null -> Text("Finding similar songs...", color = tint.muted, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
                        similar!!.isEmpty() -> Text("No similar songs found. This needs an internet connection.", color = tint.muted, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
                        else -> {
                            val list = similar!!
                            ActionButton("Play these", primary = true) { YtStream.playSimilar(track, list); onDismiss() }
                            list.forEachIndexed { i, t ->
                                Row(
                                    Modifier.fillMaxWidth().height(60.dp).clickable(role = Role.Button) { YtStream.playSimilar(track, list, i); onDismiss() }
                                        .padding(horizontal = 20.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    androidx.compose.foundation.layout.Box(
                                        Modifier.size(48.dp).background(tint.text.copy(alpha = 0.12f), RoundedCornerShape(4.dp)),
                                    ) { com.scell.moonlight.ui.components.UrlImage(t.coverUrl, Modifier.size(48.dp)) }
                                    Spacer(Modifier.width(14.dp))
                                    Column {
                                        Text(t.title, color = tint.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(t.artist, color = tint.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
                Page.DELETE -> {
                    BackRow("Delete song") { page = Page.MENU }
                    Text(
                        "This deletes the song file from your phone for good. To only take it out of a playlist, use Remove from this playlist.",
                        color = tint.muted, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                    ActionButton("Delete forever", danger = true) {
                        val playingThis = state.currentTrack?.id == track.id
                        if (playingThis) { if (state.queueSize > 1) PlayerController.next() else if (state.isPlaying) PlayerController.togglePlay() }
                        run("Deleted “${track.title}”", "Could not delete the file") { SongOps.delete(track) }
                    }
                    ActionButton("Cancel") { page = Page.MENU }
                }
            }
        }
    }
}

@Composable
private fun EditPage(track: Track, onBack: () -> Unit, onTrim: (() -> Unit)? = null, onSave: (String, String, String, Boolean) -> Unit) {
    val tint = LocalTint.current
    var title by remember { mutableStateOf(track.title) }
    var artist by remember { mutableStateOf(track.artist) }
    var album by remember { mutableStateOf(track.album) }
    BackRow("Edit song info", onBack)
    Field("Title", title) { title = it }
    Field("Artist", artist) { artist = it }
    Field("Album", album) { album = it }
    Text(
        "This changes what Moonlight shows. The music file is never changed.",
        color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
    )
    ActionButton("Save", primary = true) { onSave(title, artist, album, false) }
    ActionButton("Reset to the file's info") { onSave("", "", "", true) }
    if (onTrim != null) ActionButton("Trim this song…") { onTrim() }
}

@Composable
private fun PlaylistPicker(
    names: List<String>, member: List<String>, title: String,
    onBack: () -> Unit, onPick: (String) -> Unit, onCreate: (String) -> Unit,
) {
    val tint = LocalTint.current
    var newName by remember { mutableStateOf("") }
    BackRow(title, onBack)
    Field("New playlist", newName, placeholder = "Name") { newName = it }
    if (newName.isNotBlank()) ActionButton("Create “${newName.trim()}” and add", primary = true) { onCreate(newName) }
    names.forEach { n ->
        val has = member.any { it.equals(n, true) }
        Row(
            Modifier.fillMaxWidth().height(52.dp).clickable(role = Role.Button) { onPick(n) }.padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(n, color = tint.text, fontSize = 16.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (has) Text("Added", color = tint.muted, fontSize = 13.sp)
        }
    }
}

@Composable
private fun BackRow(title: String, onBack: () -> Unit) {
    val tint = LocalTint.current
    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Box48(onBack) { Icon(MoonIcons.ChevLeft, "Back", tint = tint.text, modifier = Modifier.size(22.dp)) }
        Text(title, color = tint.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Box48(onClick: () -> Unit, content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.Box(
        Modifier.size(48.dp).bounceClick(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun Field(label: String, value: String, placeholder: String = "", onChange: (String) -> Unit) {
    val tint = LocalTint.current
    Column(Modifier.padding(horizontal = 20.dp, vertical = 5.dp)) {
        Text(label, color = tint.muted, fontSize = 12.sp)
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = true,
            textStyle = TextStyle(color = tint.text, fontSize = 16.sp),
            cursorBrush = SolidColor(tint.accent),
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp).background(tint.text.copy(alpha = 0.10f), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 12.dp),
            decorationBox = { inner ->
                if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, color = tint.muted, fontSize = 16.sp)
                inner()
            },
        )
    }
}

@Composable
private fun ActionButton(label: String, primary: Boolean = false, danger: Boolean = false, onClick: () -> Unit) {
    val tint = LocalTint.current
    val bg = when {
        primary -> tint.accent
        danger -> Color(0xFFB3261E)
        else -> tint.text.copy(alpha = 0.12f)
    }
    val fg = when { primary -> tint.accentInk; danger -> Color.White; else -> tint.text }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 5.dp).height(48.dp)
            .background(bg, RoundedCornerShape(24.dp)).bounceClick(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
    ) { Text(label, color = fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun SheetRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    val tint = LocalTint.current
    Row(
        Modifier.fillMaxWidth().height(52.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = tint.text, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(18.dp))
        Text(label, color = tint.text, fontSize = 16.sp)
    }
}
