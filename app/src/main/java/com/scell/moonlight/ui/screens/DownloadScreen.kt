package com.scell.moonlight.ui.screens

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.SongDownloader
import com.scell.moonlight.SongLibrary
import com.scell.moonlight.SongNames
import com.scell.moonlight.player.DownloadWizard
import com.scell.moonlight.player.DownloadWizard.Step
import com.scell.moonlight.player.PlayerViewModel
import com.scell.moonlight.ui.activityViewModel
import com.scell.moonlight.ui.components.TrackCover
import com.scell.moonlight.ui.components.UrlImage
import com.scell.moonlight.ui.icons.MoonIcons
import com.scell.moonlight.ui.navigation.LocalBottomChromeHeight
import com.scell.moonlight.ui.theme.LocalTint
import com.scell.moonlight.ui.theme.ScreenHorizontalPadding
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.io.File

private class QueueItem(val name: String, val state: String, val cover: String, val error: String)
private class QueueBatch(
    val id: String, val folder: String, val finished: Boolean, val cancelled: Boolean,
    val percent: Int, val speed: String, val eta: Long, val items: List<QueueItem>,
)

private fun readBatches(json: String): List<QueueBatch> = try {
    val arr = JSONArray(json)
    (0 until arr.length()).map { i ->
        val b = arr.getJSONObject(i)
        val its = b.getJSONArray("items")
        QueueBatch(
            b.getString("id"), b.optString("folder"), b.optBoolean("finished"), b.optBoolean("cancelled"),
            b.optInt("percent", -1), b.optString("speed"), b.optLong("eta", -1),
            (0 until its.length()).map { j ->
                val it = its.getJSONObject(j)
                QueueItem(it.optString("name"), it.optString("state"), it.optString("cover"), it.optString("error"))
            },
        )
    }
} catch (e: Exception) { emptyList() }

/** The Download tab: downloads started from online search, then the paste-a-link wizard. */
@Composable
fun DownloadScreen(vm: PlayerViewModel = activityViewModel()) {
    val tint = LocalTint.current
    if (!com.scell.moonlight.player.AppSettings.hasDownloader) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = ScreenHorizontalPadding, vertical = 14.dp),
        ) {
            Text("Download songs", color = tint.text, fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 12.dp))
            DownloaderExtensionCard()
        }
        return
    }
    val context = LocalContext.current
    val downloader = remember { SongDownloader.getInstance(context.applicationContext) }
    var batches by remember { mutableStateOf(readBatches(downloader.bulkStateJson())) }
    val tracks by vm.tracks.collectAsState()
    LaunchedEffect(Unit) {
        while (true) {
            batches = readBatches(downloader.bulkStateJson())
            delay(800)
        }
    }
    val playlistNames = remember(tracks, DownloadWizard.step) {
        val onDisk = try {
            SongLibrary(File("/storage/emulated/0/Novel/Audio"), File("/storage/emulated/0/Moonlight/Songs"), File("/storage/emulated/0/Moonlight/playlists"))
                .readAll().map { it.optString("name") }
        } catch (e: Exception) { emptyList() }
        val recent = com.scell.moonlight.player.PlaylistOps.namesByRecent(tracks)
        val known = recent.map { it.lowercase() }.toSet()
        recent + onDisk.filter { it.isNotBlank() && it.lowercase() !in known }.distinctBy { it.lowercase() }.sortedBy { it.lowercase() }
    }
    val step = DownloadWizard.step
    val showCancel = step != Step.PASTE && step != Step.DONE

    var addFor by remember { mutableStateOf<String?>(null) }
    addFor?.let { songName ->
        com.scell.moonlight.ui.components.PlaylistPickSheet(
            title = "Add \"$songName\" to a playlist",
            names = com.scell.moonlight.player.PlaylistOps.namesByRecent(tracks),
            removeFrom = null,
            onPick = { name, _ ->
                addFor = null
                val track = tracks.firstOrNull { java.io.File(it.id).nameWithoutExtension == songName }
                val main = android.os.Handler(android.os.Looper.getMainLooper())
                if (track == null) android.widget.Toast.makeText(context, "The song is still being added to your library. Try again in a moment.", android.widget.Toast.LENGTH_LONG).show()
                else Thread {
                    val clean = name.trim()
                    val ok = track.playlists.any { it.equals(clean, true) } ||
                        com.scell.moonlight.player.SongOps.addToPlaylist(track, clean) || com.scell.moonlight.player.SongOps.addToNewPlaylist(track, clean)
                    main.post {
                        android.widget.Toast.makeText(context, if (ok) "Added to $clean" else "Could not add the song", android.widget.Toast.LENGTH_SHORT).show()
                        if (ok) vm.refresh()
                    }
                }.start()
            },
            onDismiss = { addFor = null },
        )
    }
    var editing by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val editItem = editing?.let { e -> batches.firstOrNull { it.id == e.first }?.items?.getOrNull(e.second) }
    if (editing != null && (editItem == null || editItem.state != "waiting")) editing = null   // it started downloading meanwhile
    val edit = editing
    if (edit != null && editItem != null) {
        BackHandler { editing = null }
        BulkSongEdit(downloader, edit.first, edit.second, editItem.name, editItem.cover) { editing = null }
        return
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = ScreenHorizontalPadding, end = if (showCancel) 8.dp else ScreenHorizontalPadding, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Download songs", color = tint.text, fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (showCancel) {
                Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button) { DownloadWizard.leave() }, contentAlignment = Alignment.Center) {
                    Icon(MoonIcons.Close, "Cancel download", tint = tint.text, modifier = Modifier.size(24.dp))
                }
            }
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = ScreenHorizontalPadding, end = ScreenHorizontalPadding, bottom = LocalBottomChromeHeight.current + 16.dp)) {
            // The paste button (or the wizard step in progress) comes first, so it is always in reach.
            item(key = "stage") { Stage(playlistNames, vm) }
            if (batches.isNotEmpty()) downloadsList(batches, downloader, { b, i -> editing = b to i }, { name -> addFor = name }) { batches = readBatches(downloader.bulkStateJson()) }
            else if (step == Step.PASTE) item(key = "dl-empty") { DownloadsEmptyState() }
        }
    }
}

@Composable
private fun DownloadsEmptyState() {
    val tint = LocalTint.current
    Column(Modifier.fillMaxWidth().padding(top = 28.dp)) {
        Text("Downloads", color = tint.text, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(tint.text.copy(alpha = 0.06f))
                .padding(horizontal = 20.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(MoonIcons.Download, contentDescription = null, tint = tint.muted, modifier = Modifier.size(32.dp))
            Text("No downloads yet", color = tint.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            Text(
                "Paste a YouTube or Spotify link above, or search with @ in Search.",
                color = tint.muted, fontSize = 13.sp, textAlign = TextAlign.Center,
            )
        }
    }
}

/** All downloads started from search as one compact list: a summary line, then one row per song. */
private fun androidx.compose.foundation.lazy.LazyListScope.downloadsList(batches: List<QueueBatch>, downloader: SongDownloader, onEdit: (String, Int) -> Unit, onAddToPlaylist: (String) -> Unit, onChange: () -> Unit) {
    val rows = batches.flatMap { b -> b.items.mapIndexed { i, it -> Triple(b, i, it) } }
    item(key = "dl-head") {
        val tint = LocalTint.current
        val active = rows.count { it.third.state == "downloading" }
        val queued = rows.count { it.third.state != "downloading" && it.third.state != "done" && it.third.state != "skipped" && it.third.state != "failed" && it.third.state != "cancelled" }
        val done = rows.count { it.third.state == "done" || it.third.state == "skipped" }
        val failed = rows.count { it.third.state == "failed" }
        val summary = listOfNotNull(
            "$active downloading".takeIf { active > 0 }, "$queued waiting".takeIf { queued > 0 },
            "$done done".takeIf { done > 0 }, "$failed failed".takeIf { failed > 0 },
        ).joinToString(" · ").ifEmpty { "Nothing running" }
        val running = batches.any { !it.finished }
        Column(Modifier.fillMaxWidth().padding(top = 28.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Downloads", color = tint.text, fontSize = 19.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (running) Text(
                    "Cancel all", color = tint.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable(role = Role.Button) {
                        batches.filter { !it.finished && !it.cancelled }.forEach { downloader.cancelBulkDownload(it.id) }; onChange()
                    }.padding(vertical = 8.dp, horizontal = 4.dp),
                )
                if (batches.any { it.finished }) Text(
                    "Clear", color = tint.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable(role = Role.Button) { downloader.clearFinishedBulk(); onChange() }.padding(vertical = 8.dp, horizontal = 4.dp),
                )
            }
            Text(summary, color = tint.muted, fontSize = 13.sp)
        }
    }
    items(rows.size, key = { "dl-" + rows[it].first.id + "-" + rows[it].second }) { n ->
        val (b, index, it) = rows[n]
        val tint = LocalTint.current
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (it.state == "waiting") {
                Box(Modifier.size(36.dp).clip(CircleShape).clickable(role = Role.Button) { onEdit(b.id, index) }, contentAlignment = Alignment.Center) {
                    Icon(MoonIcons.Pencil, "Edit ${it.name}", tint = tint.text, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.width(4.dp))
            }
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(4.dp)).background(tint.text.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                UrlImage(it.cover, Modifier.fillMaxSize()) { Icon(MoonIcons.MoonMusic, null, tint = tint.muted, modifier = Modifier.size(22.dp)) }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(it.name, color = tint.text, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val status = when (it.state) {
                    "downloading" -> if (b.percent >= 0) "${b.percent}%" + (if (b.speed.isNotEmpty()) " · ${b.speed}" else "") +
                        (if (b.eta > 0) " · ${b.eta / 60}:${"%02d".format(b.eta % 60)} left" else "") else "Downloading…"
                    "done" -> "Saved to ${b.folder}"
                    "skipped" -> "Already on your phone"
                    "failed" -> "Failed" + if (it.error.isNotEmpty()) " · ${it.error}" else ""
                    "cancelled" -> "Cancelled"
                    else -> "Waiting · ${b.folder}"
                }
                Text(status, color = if (it.state == "failed") tint.accent else tint.muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (it.state == "downloading") {
                    Spacer(Modifier.height(5.dp))
                    Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(tint.text.copy(alpha = 0.18f))) {
                        if (b.percent >= 0) Box(Modifier.fillMaxWidth(b.percent / 100f).height(3.dp).background(tint.accent))
                    }
                }
            }
            Spacer(Modifier.width(10.dp))
            when (it.state) {
                "downloading" -> CircularProgressIndicator(Modifier.size(18.dp), color = tint.accent, strokeWidth = 2.dp)
                "done" -> Box(Modifier.size(36.dp).clip(CircleShape).clickable(role = Role.Button) { onAddToPlaylist(it.name) }, contentAlignment = Alignment.Center) {
                    Icon(MoonIcons.PlaylistAdd, "Add ${it.name} to a playlist", tint = tint.accent, modifier = Modifier.size(22.dp))
                }
                "skipped" -> Text("✓", color = tint.accent, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                "failed" -> Text("!", color = tint.accent, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun Pill(label: String, primary: Boolean, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val tint = LocalTint.current
    // A centred box: the label stays in the middle of the button, and the button itself is centred by its row (below).
    Box(
        modifier = modifier.clip(CircleShape)
            .background(if (primary) tint.accent.copy(alpha = if (enabled) 1f else 0.4f) else tint.text.copy(alpha = if (enabled) 0.12f else 0.06f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
            color = if (primary) tint.accentInk else tint.text,
        )
    }
}

@Composable
private fun StepTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, color = LocalTint.current.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = modifier)
}

@Composable
private fun Stage(playlists: List<String>, vm: PlayerViewModel) {
    val tint = LocalTint.current
    val context = LocalContext.current
    val w = DownloadWizard
    val item = w.current
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        when (w.step) {
            Step.PASTE -> {
                Pill("Paste a link", primary = true, modifier = Modifier.fillMaxWidth()) {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString() ?: ""
                    w.pasteText(text)
                }
                if (w.message.isNotEmpty()) Text(w.message, color = tint.muted, fontSize = 14.sp, textAlign = TextAlign.Center)
            }
            Step.DOWNLOAD -> {
                if (item != null && item.state == "failed") {
                    StepTitle("Download failed")
                    Text(item.error, color = tint.accent, fontSize = 14.sp, textAlign = TextAlign.Center)
                    if (Regex("not a bot|sign in to confirm", RegexOption.IGNORE_CASE).containsMatchIn(item.error)) {
                        Pill("Sign in to YouTube", primary = false) { com.scell.moonlight.player.YtAccount.start() }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) {
                        Pill("Retry", primary = true) { w.retryDownload() }
                        Pill("Skip", primary = false) { w.skip() }
                    }
                } else {
                    CircularProgressIndicator(color = tint.accent, modifier = Modifier.size(36.dp))
                    val pct = item?.percent?.takeIf { it >= 0 }?.toInt()?.coerceIn(0, 100)
                    StepTitle(if (pct != null) "Downloading… $pct%" else "Downloading…")
                    Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(tint.text.copy(alpha = 0.18f))) {
                        if (pct != null) Box(Modifier.fillMaxWidth(pct / 100f).height(4.dp).background(tint.accent))
                    }
                    val meta = listOfNotNull(
                        item?.let { if (it.downloaded.isNotEmpty() && it.total.isNotEmpty()) "${it.downloaded} of ${it.total}" else it.downloaded.takeIf { d -> d.isNotEmpty() } },
                        item?.speed?.takeIf { it.isNotEmpty() },
                        item?.eta?.takeIf { it > 0 }?.let { "ETA " + w.formatEta(it) },
                    ).joinToString(" · ")
                    if (meta.isNotEmpty()) Text(meta, color = tint.muted, fontSize = 13.sp)
                    if (item != null) Text(w.shortLink(item.url), color = tint.muted, fontSize = 13.sp)
                }
            }
            Step.NAME -> if (item != null) {
                // Only a single song downloaded here gets this: tap the picture to choose which part becomes the cover.
                var cropOpen by remember(item) { mutableStateOf(false) }
                val cut = remember(item.cropped) { item.cropped?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
                Box(Modifier.size(200.dp).clip(RoundedCornerShape(8.dp)).clickable(role = androidx.compose.ui.semantics.Role.Button) { cropOpen = true }) {
                    if (cut != null) androidx.compose.foundation.Image(cut, null, modifier = Modifier.fillMaxSize())
                    else TrackCover(item.path, Modifier.fillMaxSize(), 72.dp, RoundedCornerShape(8.dp))
                }
                Text("Tap the picture to choose the cover", color = tint.muted, fontSize = 13.sp)
                // Cut the song before it is saved: the start and the end can be chosen (the file in the staging folder is cut).
                var trimOpen by remember(item) { mutableStateOf(false) }
                var trimLength by remember(item) { mutableStateOf(-1L) }
                var trimBusy by remember(item) { mutableStateOf(false) }
                val trimScope = androidx.compose.runtime.rememberCoroutineScope()
                Pill("Trim song", primary = false) {
                    trimScope.launch {
                        trimLength = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.scell.moonlight.SongDownloader.getInstance(context.applicationContext).stagedLengthMs(item.path)
                        }
                        if (trimLength > 0) trimOpen = true
                        else android.widget.Toast.makeText(context, "This song could not be read, so it cannot be trimmed", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
                if (trimOpen) com.scell.moonlight.ui.components.TrimDialog(
                    title = "Trim song", durationMs = trimLength, busy = trimBusy,
                    onCancel = { trimOpen = false },
                    onApply = { s, e ->
                        trimBusy = true
                        trimScope.launch {
                            val problem = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                com.scell.moonlight.SongDownloader.getInstance(context.applicationContext).trimStaged(item.path, s, e)
                            }
                            trimBusy = false
                            if (problem == null) { trimOpen = false; android.widget.Toast.makeText(context, "Song trimmed", android.widget.Toast.LENGTH_SHORT).show() }
                            else android.widget.Toast.makeText(context, problem, android.widget.Toast.LENGTH_LONG).show()
                        }
                    },
                )
                if (cropOpen) {
                    val full = remember(item.path) { try { com.scell.moonlight.Id3Tag.readCover(java.io.File(item.path)) } catch (e: Exception) { null } }
                    if (full == null) { cropOpen = false; android.widget.Toast.makeText(context, "This song has no picture to choose from", android.widget.Toast.LENGTH_SHORT).show() }
                    else CoverCropDialog(
                        full,
                        onSave = { jpeg -> item.cropped = jpeg; cropOpen = false },
                        onCancel = { cropOpen = false },
                        onRect = { x, y, s -> com.scell.moonlight.SongDownloader.getInstance(context.applicationContext).setCrop(item.path, x, y, s) },
                        onReset = {
                            com.scell.moonlight.SongDownloader.getInstance(context.applicationContext).setCrop(item.path, 0f, 0f, -1f)
                            item.cropped = null; cropOpen = false
                        },
                    )
                }
                var text by remember(item) { mutableStateOf(item.name) }
                Box(
                    Modifier.fillMaxWidth().height(52.dp).background(tint.text.copy(alpha = 0.10f), RoundedCornerShape(8.dp)).padding(horizontal = 14.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (text.isEmpty()) Text("Song name", color = tint.muted, fontSize = 16.sp)
                    BasicTextField(
                        value = text, onValueChange = { if (it.length <= 120) { text = it; w.rename(it) } }, singleLine = true,
                        textStyle = TextStyle(color = tint.text, fontSize = 16.sp), cursorBrush = SolidColor(tint.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { w.save() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                val cleaned = SongNames.cleanSongName(text)
                val hint = when {
                    cleaned.isEmpty() -> "Empty: the song keeps its own name."
                    cleaned != text.trim() -> "Will be saved as “$cleaned”."
                    else -> ""
                }
                if (hint.isNotEmpty()) Text(hint, color = tint.muted, fontSize = 13.sp)
                val allTracks by vm.tracks.collectAsState()
                // Looking for similar songs is slow on a big library, so it must not run on the main thread for every letter:
                // the library is prepared once in the background, and the search waits for a short pause in typing.
                var index by remember { mutableStateOf<com.scell.moonlight.player.SongSimilarity.Index?>(null) }
                LaunchedEffect(allTracks) {
                    index = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { com.scell.moonlight.player.SongSimilarity.Index(allTracks) }
                }
                var similar by remember { mutableStateOf(emptyList<com.scell.moonlight.player.SongSimilarity.Match>()) }
                LaunchedEffect(text, index) {
                    val ready = index ?: return@LaunchedEffect
                    delay(300)
                    similar = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { com.scell.moonlight.player.SongSimilarity.find(text, ready) }
                }
                if (similar.isNotEmpty()) {
                    val same = similar.firstOrNull { it.exact }
                    Text(
                        if (same != null) "“${same.track.title}” is already on your phone. Saving adds another copy." else "Similar songs already here",
                        color = if (same != null) tint.accent else tint.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    similar.forEach { m ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(m.track.title, color = tint.text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val sub = listOf(m.track.artist, m.track.playlists.firstOrNull().orEmpty()).filter { it.isNotEmpty() }.joinToString(" • ")
                                if (sub.isNotEmpty()) Text(sub, color = tint.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text(if (m.exact) "Same song" else "Similar", color = if (m.exact) tint.accent else tint.muted, fontSize = 12.sp)
                        }
                    }
                    Pill("Don’t keep this song", primary = false, modifier = Modifier.fillMaxWidth()) { w.dropCurrent() }
                }
                Pill("Save", primary = true, modifier = Modifier.fillMaxWidth()) { w.save() }
            }
            Step.PLAYLIST -> {
                Text("Choose playlist", color = tint.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth())
                val tiles = buildList {
                    add(Triple("New playlist", "", null as String?))
                    playlists.forEach { add(Triple(it, "", it)) }
                    add(Triple("No playlist", "All songs", ""))
                }
                tiles.chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) {
                        pair.forEach { (title, sub, target) ->
                            Row(
                                Modifier.weight(1f).height(60.dp).clip(RoundedCornerShape(8.dp)).background(tint.text.copy(alpha = 0.09f))
                                    .clickable(role = Role.Button) { if (target == null) w.chooseNew() else w.choose(target) }.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(if (target == null) MoonIcons.QueueAdd else MoonIcons.MoonMusic, null, tint = tint.text, modifier = Modifier.size(22.dp))
                                Spacer(Modifier.width(10.dp))
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(title, color = tint.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                                    if (sub.isNotEmpty()) Text(sub, color = tint.muted, fontSize = 12.sp, textAlign = TextAlign.Center)
                                }
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
            Step.NEWPLAYLIST -> {
                Text("New playlist", color = tint.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth())
                var typed by remember { mutableStateOf("") }
                val cleaned = SongNames.cleanFolder(typed)
                Box(
                    Modifier.fillMaxWidth().height(52.dp).background(tint.text.copy(alpha = 0.10f), RoundedCornerShape(8.dp)).padding(horizontal = 14.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (typed.isEmpty()) Text("Playlist name", color = tint.muted, fontSize = 16.sp)
                    BasicTextField(
                        value = typed, onValueChange = { if (it.length <= 60) typed = it }, singleLine = true,
                        textStyle = TextStyle(color = tint.text, fontSize = 16.sp), cursorBrush = SolidColor(tint.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (cleaned.isNotEmpty()) w.choose(typed) }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                val hint = when {
                    typed.isBlank() -> "Letters, numbers and spaces."
                    cleaned.isEmpty() -> "Use letters, numbers and spaces."
                    playlists.any { it.equals(cleaned, true) } -> "That playlist already exists: the song will go in it."
                    cleaned != typed.trim() -> "Will be saved as “$cleaned”."
                    else -> ""
                }
                if (hint.isNotEmpty()) Text(hint, color = tint.muted, fontSize = 13.sp, modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) {
                    Pill("Back", primary = false) { w.backToPlaylists() }
                    Pill("Create", primary = true, enabled = cleaned.isNotEmpty()) { w.choose(typed) }
                }
            }
            Step.CHAPTERCHOICE -> {
                val plan = w.current?.chapters
                StepTitle("This video has changed")
                Text(
                    "\u201c${plan?.title ?: ""}\u201d now has ${plan?.count ?: 0} chapters, different from the playlist \u201c${plan?.existing ?: ""}\u201d you made from it before. " +
                        "Update that playlist (its chapter songs are replaced) or make a new playlist and keep the old one?",
                    color = tint.muted, fontSize = 14.sp, textAlign = TextAlign.Center,
                )
                Pill("Update the playlist", primary = true, modifier = Modifier.fillMaxWidth()) { w.chooseChapters(true) }
                Pill("Make a new playlist", primary = false, modifier = Modifier.fillMaxWidth()) { w.chooseChapters(false) }
                Pill("Don\u2019t keep these", primary = false, modifier = Modifier.fillMaxWidth()) { w.dropCurrent() }
            }
            Step.PLACING -> {
                CircularProgressIndicator(color = tint.accent, modifier = Modifier.size(36.dp))
                StepTitle(if (w.currentIsChapters) "Adding chapters…" else "Adding song…")
                Text(if (w.folder.isNotEmpty()) "To ${w.folder}" else "To All songs", color = tint.muted, fontSize = 14.sp, textAlign = TextAlign.Center)
            }
            Step.PLACEFAIL -> {
                StepTitle("Couldn’t add the song")
                Text(w.error, color = tint.accent, fontSize = 14.sp, textAlign = TextAlign.Center)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) {
                    Pill("Try again", primary = true) { w.retryPlace() }
                    Pill(if (w.currentIsChapters) "Skip" else "Change name", primary = false) { w.backToName() }
                }
            }
            Step.DONE -> {
                val placed = w.items.count { it.state == "placed" }
                StepTitle(if (placed > 0) "All done" else "No songs were added")
                Pill("Paste more", primary = true) {
                    w.again()
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString() ?: ""
                    w.pasteText(text)
                }
            }
        }
    }
}

/** The single-song edit page, opened from the pencil on a waiting song of a bulk download. Save or Back returns to the list. */
@Composable
private fun BulkSongEdit(downloader: SongDownloader, batchId: String, index: Int, startName: String, coverUrl: String, onClose: () -> Unit) {
    val tint = LocalTint.current
    val context = LocalContext.current
    var text by remember { mutableStateOf(startName) }
    var cropOpen by remember { mutableStateOf(false) }
    var rect by remember { mutableStateOf<FloatArray?>(null) }
    var cut by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    val full by produceState<ByteArray?>(null, coverUrl) {
        value = if (!coverUrl.startsWith("https://")) null else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try { java.net.URL(coverUrl).openStream().use { it.readBytes() } } catch (e: Exception) { null }
        }
    }
    Column(
        Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Edit song", color = tint.text, fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button) { onClose() }, contentAlignment = Alignment.Center) {
                Icon(MoonIcons.Close, "Back to the list", tint = tint.text, modifier = Modifier.size(24.dp))
            }
        }
        Box(
            Modifier.size(200.dp).clip(RoundedCornerShape(8.dp)).background(tint.text.copy(alpha = 0.12f))
                .clickable(role = Role.Button) {
                    if (full == null) android.widget.Toast.makeText(context, "The picture is not available", android.widget.Toast.LENGTH_SHORT).show()
                    else cropOpen = true
                },
            contentAlignment = Alignment.Center,
        ) {
            val shown = cut
            if (shown != null) androidx.compose.foundation.Image(shown, null, modifier = Modifier.fillMaxSize())
            else UrlImage(coverUrl, Modifier.fillMaxSize()) { Icon(MoonIcons.MoonMusic, null, tint = tint.muted, modifier = Modifier.size(48.dp)) }
        }
        Text("Tap the picture to choose the cover", color = tint.muted, fontSize = 13.sp)
        val picture = full
        if (cropOpen && picture != null) CoverCropDialog(
            picture,
            onSave = { jpeg -> cut = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.asImageBitmap(); cropOpen = false },
            onCancel = { cropOpen = false },
            onRect = { x, y, s -> rect = floatArrayOf(x, y, s) },
            onReset = { rect = floatArrayOf(0f, 0f, -1f); cut = null; cropOpen = false },
        )
        Box(
            Modifier.fillMaxWidth().height(52.dp).background(tint.text.copy(alpha = 0.10f), RoundedCornerShape(8.dp)).padding(horizontal = 14.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (text.isEmpty()) Text("Song name", color = tint.muted, fontSize = 16.sp)
            BasicTextField(
                value = text, onValueChange = { if (it.length <= 120) text = it }, singleLine = true,
                textStyle = TextStyle(color = tint.text, fontSize = 16.sp), cursorBrush = SolidColor(tint.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        val cleaned = SongNames.cleanSongName(text)
        Text(
            when {
                cleaned.isEmpty() -> "Empty: the song keeps its name."
                cleaned != text.trim() -> "Will be saved as “$cleaned”."
                else -> "Saved as “$cleaned”."
            },
            color = tint.muted, fontSize = 13.sp, textAlign = TextAlign.Center,
        )
        Pill("Save", primary = true, modifier = Modifier.fillMaxWidth()) {
            val r = rect
            downloader.bulkEdit(batchId, index, text, r?.get(0) ?: 0f, r?.get(1) ?: 0f, r?.get(2) ?: 2f)
            onClose()
        }
    }
}
