package com.scell.moonlight.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.PlayerController
import com.scell.moonlight.player.PlayerViewModel
import com.scell.moonlight.player.Track
import com.scell.moonlight.ui.activityViewModel
import com.scell.moonlight.ui.components.SongRow
import com.scell.moonlight.ui.components.SongSheet
import com.scell.moonlight.ui.components.TrackCover
import com.scell.moonlight.ui.icons.MoonIcons
import com.scell.moonlight.ui.navigation.LocalBottomChromeHeight
import com.scell.moonlight.ui.theme.LocalTint
import kotlinx.coroutines.launch
import java.text.Normalizer

private fun fold(s: String): String =
    Normalizer.normalize(s, Normalizer.Form.NFKD).replace(Regex("\\p{M}+"), "").lowercase()

/** The song list ("All songs", or a playlist once Home can pick one): header, find box, rows. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun SongsScreen(onBack: () -> Unit, vm: PlayerViewModel = activityViewModel()) {
    val tint = LocalTint.current
    val tracks by vm.visibleTracks.collectAsState()
    val scanning by vm.scanning.collectAsState()
    val hasAccess by vm.hasAccess.collectAsState()
    val listName by vm.selectedList.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val state = vm.playerState
    val legacyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.refresh() }

    var query by remember { mutableStateOf("") }
    var sheetTrack by remember { mutableStateOf<Track?>(null) }
    var picked by remember { mutableStateOf(setOf<String>()) }              // multi-select: hold a song to start
    var pickSheet by remember { mutableStateOf<String?>(null) }             // "add" or "move"
    var confirmDelete by remember { mutableStateOf(false) }
    var showPlMenu by remember { mutableStateOf(false) }
    val allTracks by vm.tracks.collectAsState()
    androidx.compose.runtime.LaunchedEffect(listName) { picked = emptySet() }
    androidx.activity.compose.BackHandler(picked.isNotEmpty()) { picked = emptySet() }
    val selectedTracks = tracks.filter { it.id in picked }

    /** Runs [work] for every selected song off the main thread, says how it went, rescans and clears the selection. */
    fun bulk(ok: String, fail: String, work: (Track) -> Boolean) {
        val list = selectedTracks
        picked = emptySet()
        scope.launch {
            val done = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                list.count { try { work(it) } catch (e: Exception) { false } }
            }
            Toast.makeText(context, if (done == list.size) ok else "$fail ($done of ${list.size} done)", Toast.LENGTH_SHORT).show()
            vm.refresh()
        }
    }
    val q = fold(query.trim())
    val shown = remember(tracks, q) {
        if (q.isEmpty()) tracks else tracks.filter { fold("${it.title} ${it.artist} ${it.album}").contains(q) }
    }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Box(
            Modifier.padding(start = 4.dp, top = 4.dp).size(48.dp).clickable(role = Role.Button, onClick = onBack),
            contentAlignment = Alignment.Center,
        ) { Icon(MoonIcons.ChevLeft, contentDescription = "Back", tint = tint.text, modifier = Modifier.size(24.dp)) }

        if (!hasAccess) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Moonlight needs access to your music folders (Novel/Audio and Moonlight/Songs).", color = tint.text)
                Button(onClick = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        context.startActivity(
                            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + context.packageName))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    } else {
                        legacyPermission.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
                    }
                }) { Text("Allow access") }
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = LocalBottomChromeHeight.current)) {
                item(key = "header") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        TrackCover(
                            // The playlist's own picture, else its first song: never whatever happens to be playing.
                            (if (listName != null && !PlayerViewModel.isVirtual(listName) && com.scell.moonlight.player.PlaylistCoverStore.has(listName!!))
                                com.scell.moonlight.player.PlaylistCoverStore.coverId(listName!!) else tracks.firstOrNull()?.id) ?: "",
                            Modifier.fillMaxWidth(0.62f).widthIn(max = 232.dp).aspectRatio(1f),
                            72.dp,
                            RoundedCornerShape(6.dp),
                        )
                        Spacer(Modifier.height(18.dp))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(PlayerViewModel.listTitle(listName), color = tint.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                                Text("${tracks.size} songs", color = tint.muted, fontSize = 14.sp)
                                val desc = listName?.let { com.scell.moonlight.player.PlaylistOps.meta(it)?.description }.orEmpty()
                                if (desc.isNotBlank()) Text(desc, color = tint.muted, fontSize = 13.sp, maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                            }
                            if (listName != null && !PlayerViewModel.isVirtual(listName)) Box(
                                Modifier.size(48.dp).clickable(role = Role.Button) { showPlMenu = true },
                                contentAlignment = Alignment.Center,
                            ) { Icon(MoonIcons.More, "Playlist options", tint = tint.text, modifier = Modifier.size(24.dp)) }
                            Box(
                                Modifier.size(48.dp).clickable(role = Role.Button) {
                                    if (tracks.isNotEmpty()) {
                                        if (!state.shuffle) PlayerController.toggleShuffle()
                                        PlayerController.startShuffle(tracks.map { it.id }, source = listName)
                                    }
                                },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(MoonIcons.Shuffle, "Shuffle", tint = if (state.shuffle) tint.accent else tint.muted, modifier = Modifier.size(26.dp))
                            }
                            Box(
                                Modifier.size(56.dp).background(tint.accent, CircleShape).clickable(role = Role.Button) {
                                    if (state.currentTrack != null && tracks.any { it.id == state.currentTrack?.id }) PlayerController.togglePlay()
                                    else tracks.firstOrNull()?.let { vm.play(it) }
                                },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    if (state.isPlaying) MoonIcons.PauseSolid else MoonIcons.PlaySolid,
                                    if (state.isPlaying) "Pause" else "Play",
                                    tint = tint.accentInk, modifier = Modifier.size(28.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                }
                item(key = "find") {
                    Box(
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp).height(44.dp)
                            .background(tint.text.copy(alpha = 0.08f), RoundedCornerShape(6.dp))
                            .border(1.dp, tint.text.copy(alpha = 0.10f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (query.isEmpty()) Text("Find in playlist", color = tint.muted, fontSize = 15.sp)
                        BasicTextField(
                            value = query, onValueChange = { query = it }, singleLine = true,
                            textStyle = TextStyle(color = tint.text, fontSize = 15.sp),
                            cursorBrush = SolidColor(tint.accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                if (tracks.isEmpty()) {
                    item(key = "empty") {
                        val msg = when {
                            scanning -> "Reading your library..."
                            else -> "No audio files yet. Put music in /storage/emulated/0/Novel/Audio, then tap Scan the sky."
                        }
                        Text(msg, color = tint.muted, fontSize = 15.sp, modifier = Modifier.padding(20.dp))
                    }
                } else if (shown.isEmpty()) {
                    item(key = "nomatch") { Text("No songs match that.", color = tint.muted, fontSize = 15.sp, modifier = Modifier.padding(20.dp)) }
                } else {
                    items(shown, key = { it.id }) { track ->
                        SongRow(
                            track = track,
                            isCurrent = state.currentTrack?.id == track.id,
                            onClick = { if (picked.isNotEmpty()) picked = if (track.id in picked) picked - track.id else picked + track.id else vm.play(track) },
                            onMore = if (picked.isEmpty()) ({ sheetTrack = track }) else null,
                            onQueue = if (picked.isEmpty()) ({ queueToast(context, track) }) else null,
                            onLongClick = { picked = picked + track.id },
                            selected = if (picked.isNotEmpty()) track.id in picked else null,
                            modifier = Modifier.animateItemPlacement(),
                        )
                    }
                }
            }
        }
    }
    // The bar is drawn by the bottom bar, in the mini player's place; this just keeps it up to date.
    val ownSelection = remember {
        object {
            var actions: com.scell.moonlight.ui.components.SelectionActions? = null
        }
    }
    androidx.compose.runtime.SideEffect {
        val next = if (picked.isEmpty()) null else com.scell.moonlight.ui.components.SelectionActions(
            count = picked.size,
            onAddToPlaylist = { pickSheet = "add" },
            onQueue = {
                val ids = selectedTracks.map { it.id }
                ids.asReversed().forEach { PlayerController.addNext(it) }       // keeps their order after the playing song
                Toast.makeText(context, "Added ${ids.size} songs to queue", Toast.LENGTH_SHORT).show()
                picked = emptySet()
            },
            onDelete = { confirmDelete = true },
            onClose = { picked = emptySet() },
        )
        ownSelection.actions = next
        com.scell.moonlight.ui.components.SelectionHost.active = next
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            if (com.scell.moonlight.ui.components.SelectionHost.active === ownSelection.actions) {
                com.scell.moonlight.ui.components.SelectionHost.active = null
            }
        }
    }
    }

    pickSheet?.let {
        com.scell.moonlight.ui.components.PlaylistPickSheet(
            title = if (picked.size == 1) "Add 1 song to a playlist" else "Add ${picked.size} songs to a playlist",
            removeFrom = listName?.takeIf { !PlayerViewModel.isVirtual(it) && !com.scell.moonlight.SongLibrary.isUnsortedName(it) },
            names = com.scell.moonlight.player.PlaylistOps.namesByRecent(allTracks),
            onPick = { name, moving ->
                pickSheet = null
                val from = listName
                bulk(if (moving) "Moved to $name" else "Added to $name", "Some songs could not be changed") { t ->
                    val clean = name.trim()
                    val added = t.playlists.any { it.equals(clean, true) } ||
                        (com.scell.moonlight.player.SongOps.addToPlaylist(t, clean) || com.scell.moonlight.player.SongOps.addToNewPlaylist(t, clean))
                    added && (!moving || from == null || com.scell.moonlight.player.SongOps.removeFromPlaylist(t, from))
                }
            },
            onDismiss = { pickSheet = null },
        )
    }

    if (confirmDelete) androidx.compose.material3.AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete ${picked.size} songs?") },
        text = { Text("This deletes the song files from your phone for good.") },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
                confirmDelete = false
                val cur = state.currentTrack?.id
                if (cur != null && cur in picked) { if (state.queueSize > 1) PlayerController.next() else if (state.isPlaying) PlayerController.togglePlay() }
                bulk("Deleted", "Some songs could not be deleted") { com.scell.moonlight.player.SongOps.delete(it) }
            }) { Text("Delete", color = androidx.compose.ui.graphics.Color(0xFFE57373)) }
        },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )

    val menuFor = listName
    if (showPlMenu && menuFor != null) PlaylistMenu(
        name = menuFor, tracks = tracks, all = allTracks, vm = vm,
        onChanged = { vm.refresh() }, onClose = { showPlMenu = false },
    )

    sheetTrack?.let { t ->
        SongSheet(
            track = t,
            onDismiss = { sheetTrack = null },
            onAddToQueue = { sheetTrack = null; queueToast(context, t) },
            onGoToQueue = {
                sheetTrack = null
                val cur = state.currentTrack?.id
                val idx = shown.indexOfFirst { it.id == cur }
                if (idx >= 0) scope.launch { listState.animateScrollToItem(idx + 2) }
            },
        )
    }
}

private fun queueToast(context: android.content.Context, track: Track) {
    val added = PlayerController.addNext(track.id)
    Toast.makeText(context, if (added) "Added to queue" else "This song is playing now", Toast.LENGTH_SHORT).show()
}
