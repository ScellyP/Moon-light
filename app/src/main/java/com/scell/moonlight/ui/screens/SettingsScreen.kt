package com.scell.moonlight.ui.screens

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.AppSettings
import com.scell.moonlight.player.YtAccount
import com.scell.moonlight.ui.icons.MoonIcons
import com.scell.moonlight.ui.theme.LocalTint

/**
 * Settings as a full page (the layout Spotui uses for its own: a centred "Settings" bar with a back arrow, then
 * accent section titles over switch and button rows), instead of the WebView page's side drawer. Re-implemented
 * here, nothing copied. Holds what the classic drawer held and exists natively so far: your name, the sky
 * effects, cover colours, crossfade, volume normalisation, background downloads and the YouTube account. Light
 * theme and the rest follow in later stages.
 */
@Composable
fun SettingsScreen(onBack: () -> Unit, onOpenPodcasts: () -> Unit = {}, onOpenSpotify: () -> Unit = {}, onOpenDownloads: () -> Unit = {}) {
    val tint = LocalTint.current
    val context = LocalContext.current
    var page by rememberSaveable { mutableStateOf<String?>(null) }
    androidx.activity.compose.BackHandler(enabled = page != null) { page = null }
    var chooseFile by remember { mutableStateOf(false) }
    val filePicker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri: android.net.Uri? ->
        if (uri != null) Thread {
            val parsed = com.scell.moonlight.player.MoonlightFile.readUri(context.applicationContext, uri)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (parsed == null) android.widget.Toast.makeText(context, "That is not a Moonlight playlist file", android.widget.Toast.LENGTH_LONG).show()
                else com.scell.moonlight.player.MoonlightFile.pending = parsed
            }
        }.start()
    }
    if (chooseFile) androidx.compose.material3.AlertDialog(
        onDismissRequest = { chooseFile = false },
        title = { Text("Open a playlist file") },
        text = { Text("Choose the .moonlight file. If WhatsApp renamed it to .bin, choose that one: it is recognised by what is inside. Or paste playlist text you copied.") },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { chooseFile = false; filePicker.launch("*/*") }) { Text("Choose file") } },
        dismissButton = {
            Row {
                androidx.compose.material3.TextButton(onClick = { chooseFile = false }) { Text("Cancel") }
                androidx.compose.material3.TextButton(onClick = {
                    chooseFile = false
                    val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    val parsed = com.scell.moonlight.player.MoonlightFile.parse(text)
                    if (parsed == null) android.widget.Toast.makeText(context, "No playlist text on the clipboard", android.widget.Toast.LENGTH_LONG).show()
                    else com.scell.moonlight.player.MoonlightFile.pending = parsed
                }) { Text("Paste") }
            }
        },
    )

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(56.dp)) {
            Box(
                Modifier.align(Alignment.CenterStart).padding(start = 4.dp).size(48.dp).clickable(role = Role.Button) { if (page != null) page = null else onBack() },
                contentAlignment = Alignment.Center,
            ) { Icon(MoonIcons.ChevLeft, "Back", tint = tint.text, modifier = Modifier.size(26.dp)) }
            Text(
                page ?: "Settings", color = tint.text, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        androidx.compose.runtime.key(page) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            when (page) {
                null -> {
                    if (AppSettings.hasDownloader && !AppSettings.downloadInDock) MenuRow(MoonIcons.Link, "Download songs", "Paste a link, search and downloads", onOpenDownloads)
                    MenuRow(MoonIcons.Settings, "Content and display", "Your name • Sky effects • Light theme") { page = "Content and display" }
                    MenuRow(MoonIcons.MoonMusic, "Colours", "Cover colours • Accent colour") { page = "Colours" }
                    MenuRow(MoonIcons.Headphones, "Playback", "Crossfade • Volume • Bluetooth") { page = "Playback" }
                    MenuRow(MoonIcons.Download, "Downloads", if (AppSettings.hasDownloader) "Extension • Background downloads" else "Install Downloader extension") { page = "Downloads" }
                    MenuRow(MoonIcons.PlayCircle, "YouTube Music", "Sign in • Sync") { page = "YouTube Music" }
                    MenuRow(MoonIcons.Mic, "Podcasts", "Channels • Downloads • Notifications") { page = "Podcasts" }
                    if (AppSettings.hasDownloader) MenuRow(MoonIcons.Import, "Import from Spotify", "Bring a public playlist or album here", onOpenSpotify)
                    MenuRow(MoonIcons.File, "Open a playlist file", ".moonlight file or copied text") { chooseFile = true }
                    MenuRow(MoonIcons.Library, "Library", "Playlist covers • Duplicates • Backup") { page = "Library" }
                    MenuRow(MoonIcons.Monitor, "Phone Sync", "Auto-sync playlists and songs with your PC") { page = "Phone Sync" }
                    MenuRow(MoonIcons.Info, "About and updates", "Version • App updates • Credits") { page = "About and updates" }
                }
                "Content and display" -> {
                NameRow()
                var dockDialog by remember { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().clickable(role = androidx.compose.ui.semantics.Role.Button) { dockDialog = true }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Dock order", color = tint.text, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                        Text("Change the order of the buttons at the bottom.", color = tint.muted, fontSize = 13.sp)
                    }
                    Text("Change", color = tint.accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
                if (dockDialog) DockOrderDialog { dockDialog = false }
                SwitchRow("Star pattern", "Random starfield pattern in the background.", AppSettings.starPattern) { AppSettings.changeStarPattern(it) }
                SwitchRow("Twinkling stars", "Turn off for still stars. Calmer, and a little easier on the battery.", AppSettings.animatedSky) { AppSettings.changeAnimatedSky(it) }
                SwitchRow("Random comets", "Occasional shooting stars drifting across the night sky.", AppSettings.randomComets) { AppSettings.changeRandomComets(it) }
                SwitchRow("Light theme", "Light surfaces with dark text. The cover colours are not used while it is on.", AppSettings.lightMode) { AppSettings.changeLightMode(it) }
                }
                "Colours" -> {
                SwitchRow("Colours from the cover", "Tint the screens with the colours of the song that is playing.", AppSettings.coverTint) { AppSettings.changeCoverTint(it) }
                AccentPicker()
                }
                "Playback" -> {
                val xf = AppSettings.crossfadeSeconds
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Crossfade", color = tint.text, fontSize = 17.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Text(if (xf == 0) "Off" else "$xf s", color = tint.muted, fontSize = 14.sp)
                    }
                    Text("Overlap the end of a song with the start of the next. Not used on repeat one.", color = tint.muted, fontSize = 13.sp)
                    Spacer(Modifier.height(6.dp))
                    CrossfadeSlider(
                        value = xf,
                        range = 0..12,
                        color = tint.accent,
                        trackColor = tint.text.copy(alpha = 0.18f),
                        onValueChange = { AppSettings.changeCrossfade(it) },
                    )
                }
                GroupTitle("Volume normalisation")
                Text("Measures how loud each song really is and sets its volume to the level below. Songs not measured yet use their ReplayGain tags, if any.", color = tint.muted, fontSize = 13.sp)
                ChoiceRow("Off", AppSettings.gainMode == "off") { AppSettings.changeGainMode("off") }
                ChoiceRow("Track: every song the same loudness", AppSettings.gainMode == "track") { AppSettings.changeGainMode("track") }
                ChoiceRow("Album: keeps an album's own dynamics", AppSettings.gainMode == "album") { AppSettings.changeGainMode("album") }
                if (AppSettings.gainMode != "off") {
                    GroupTitle("Level")
                    ChoiceRow("Quiet (-19 LUFS)", AppSettings.loudLevel == "quiet") { AppSettings.changeLoudLevel("quiet") }
                    ChoiceRow("Normal (-14 LUFS)", AppSettings.loudLevel == "normal") { AppSettings.changeLoudLevel("normal") }
                    ChoiceRow("Loud (-11 LUFS, with a limiter)", AppSettings.loudLevel == "loud") { AppSettings.changeLoudLevel("loud") }
                    SwitchRow("Measure songs automatically", "New and unmeasured songs are measured in the background, one at a time.", AppSettings.autoAnalyse) { AppSettings.changeAutoAnalyse(it) }
                    SwitchRow("Save results in the song files", "MP3 only. Written to a copy and swapped in, so other tags and the picture stay. A new phone or a restore then needs no measuring.", AppSettings.writeLoudnessTags) { AppSettings.changeWriteLoudnessTags(it) }
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        val w = com.scell.moonlight.player.LoudnessWorker
                        Text(if (w.running) "Measuring ${w.done} of ${w.total}" else "${com.scell.moonlight.player.LoudnessStore.count()} songs measured", color = tint.text, fontSize = 14.sp)
                        if (w.running) androidx.compose.material3.LinearProgressIndicator(progress = { if (w.total == 0) 0f else w.done.toFloat() / w.total }, color = tint.accent, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
                        if (w.lastInfo.isNotEmpty()) Text("Last: ${w.lastInfo}", color = tint.muted, fontSize = 13.sp)
                        androidx.compose.material3.TextButton(onClick = { if (w.running) w.stop() else w.start(true) }) {
                            Text(if (w.running) "Stop" else "Measure library now", color = tint.accent)
                        }
                    }
                    SwitchRow("Prevent clipping", "Never raise a song past its own peak (Loud mode lets the limiter handle it).", AppSettings.preventClipping) { AppSettings.changePreventClipping(it) }
                }

                SwitchRow("Pause at zero volume", "Songs and podcasts pause by themselves when the volume is turned all the way down.", AppSettings.pauseAtZeroVolume) { AppSettings.changePauseAtZeroVolume(it) }
                SwitchRow("Start with Bluetooth", "When the app opens with headphones, a speaker or a car connected over Bluetooth, the last song starts by itself.", AppSettings.btAutoStart) { AppSettings.changeBtAutoStart(it) }
                if (AppSettings.btAutoStart) {
                    var blDialog by remember { mutableStateOf(false) }
                    MenuRow(MoonIcons.Headphones, "Never start by themselves", if (AppSettings.autoplayBlacklist.isEmpty()) "No playlists chosen" else "${AppSettings.autoplayBlacklist.size} playlists") { blDialog = true }
                    if (blDialog) {
                        val names = remember { (com.scell.moonlight.player.PlayerController.playlistNames() + AppSettings.autoplayBlacklist).distinctBy { it.lowercase() }.sortedBy { it.lowercase() } }
                        androidx.compose.material3.AlertDialog(
                            onDismissRequest = { blDialog = false },
                            title = { Text("Never start by themselves") },
                            text = {
                                androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                                    item { Text("A song that is only in the playlists ticked here is not started when Bluetooth connects.", color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp)) }
                                    items(names.size) { n ->
                                        val name = names[n]
                                        Row(Modifier.fillMaxWidth().clickable { AppSettings.toggleAutoplayBlacklist(name) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                            androidx.compose.material3.Checkbox(checked = name in AppSettings.autoplayBlacklist, onCheckedChange = { AppSettings.toggleAutoplayBlacklist(name) })
                                            Text(name, color = tint.text, fontSize = 16.sp, modifier = Modifier.padding(start = 8.dp))
                                        }
                                    }
                                }
                            },
                            confirmButton = { androidx.compose.material3.TextButton(onClick = { blDialog = false }) { Text("Done", color = tint.accent) } },
                        )
                    }
                }
                GroupTitle("Share button")
                Text("What the share button on Now playing sends.", color = tint.muted, fontSize = 13.sp)
                ChoiceRow("The song file", AppSettings.shareMode == "file") { AppSettings.changeShareMode("file") }
                ChoiceRow("Its YouTube link", AppSettings.shareMode == "link") { AppSettings.changeShareMode("link") }
                ChoiceRow("Its name and artist as text", AppSettings.shareMode == "name") { AppSettings.changeShareMode("name") }
                }
                "Downloads" -> {
                SectionTitle("Downloader extension")
                DownloaderExtensionCard()
                if (AppSettings.hasDownloader) {
                    SwitchRow(
                        "Keep Downloader on future updates",
                        "Automatically download the Downloader edition whenever you update Moonlight.",
                        AppSettings.preferDownloaderEdition,
                    ) { AppSettings.changePreferDownloaderEdition(it) }
                    SectionTitle("Download behaviour")
                    SwitchRow(
                        "Background downloads",
                        "Keep downloading when you switch to another app. Android will ask for notification permission the first time.",
                        AppSettings.backgroundDownloads,
                    ) { AppSettings.changeBackgroundDownloads(context, it) }
                    SwitchRow(
                        "Keep the full audio of chapter videos",
                        "A video with chapters becomes a playlist of songs. With this on, the whole video's audio is also kept (about 1 MB per minute), so a chapter song can be trimmed outside its own chapter. Applies to videos downloaded from now on.",
                        AppSettings.keepChapterSource,
                    ) { AppSettings.changeKeepChapterSource(it) }
                    SwitchRow(
                        "Log failed downloads",
                        "When a download fails or gets stuck, save what yt-dlp printed to Moonlight/download-errors.log, so a one-off problem can be looked at later. Off by default.",
                        AppSettings.logDownloads,
                    ) { AppSettings.changeLogDownloads(it) }
                    SectionTitle("yt-dlp engine")
                    var ytdlpBusy by remember { mutableStateOf(false) }
                    var ytdlpMsg by remember { mutableStateOf("") }
                    Text(
                        "Moonlight automatically refreshes yt-dlp nightly builds every 6 hours. You can also check manually if a download stops working.",
                        color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp),
                    )
                    TextButton(
                        if (ytdlpBusy) "Updating yt-dlp..." else "Update yt-dlp now",
                        if (ytdlpBusy) tint.muted else tint.accent,
                    ) {
                        if (!ytdlpBusy) {
                            ytdlpBusy = true
                            ytdlpMsg = ""
                            com.scell.moonlight.SongDownloader.getInstance(context.applicationContext)
                                .checkAndUpdateYtDlp { _, msg ->
                                    ytdlpBusy = false
                                    ytdlpMsg = msg
                                }
                        }
                    }
                    if (ytdlpMsg.isNotEmpty()) {
                        Text(ytdlpMsg, color = tint.muted, fontSize = 13.sp)
                    }
                }
                }
                "YouTube Music" -> {
                val signedIn = YtAccount.isSignedIn
                Text(
                    if (signedIn) "Signed in" else "Not signed in",
                    color = tint.text, fontSize = 17.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 8.dp),
                )
                Text(
                    "Sign in once if YouTube says “Sign in to confirm you’re not a bot”. The login stays on this phone.",
                    color = tint.muted, fontSize = 13.sp,
                )
                TextButton(if (signedIn) "Sign in again" else "Sign in to YouTube", tint.accent) { YtAccount.start() }
                if (signedIn) TextButton("Sign out", Color(0xFFE57373)) { YtAccount.signOut() }
                SwitchRow(
                    "Sync listening to YouTube Music",
                    "Adds the songs you play and like here to your YouTube Music history, so its recommendations follow what you listen to. Needs the sign-in above. Downloaded songs count when they came from YouTube.",
                    AppSettings.syncYtm && signedIn,
                ) { if (signedIn) AppSettings.changeSyncYtm(it) else YtAccount.start() }
                }
                "Podcasts" -> {
                    PodcastSettings(onOpenPodcasts)
                }
                "Library" -> {
                CoverSection()
                FitCoversSection()
                DuplicateSection()
                BackupSection()
                }
                "Phone Sync" -> {
                LanSyncSection()
                }
                "About and updates" -> {
                SectionTitle("App updates")
                val upStatus = com.scell.moonlight.player.AppUpdate.status
                val upBusy = upStatus == com.scell.moonlight.player.AppUpdate.Status.CHECKING ||
                    upStatus == com.scell.moonlight.player.AppUpdate.Status.DOWNLOADING || upStatus == com.scell.moonlight.player.AppUpdate.Status.INSTALLING
                when (upStatus) {
                    com.scell.moonlight.player.AppUpdate.Status.AVAILABLE -> TextButton("Download the update", tint.accent) { com.scell.moonlight.player.AppUpdate.download() }
                    com.scell.moonlight.player.AppUpdate.Status.READY, com.scell.moonlight.player.AppUpdate.Status.NEED_PERMISSION -> TextButton("Install the update", tint.accent) { com.scell.moonlight.player.AppUpdate.install() }
                    else -> TextButton(if (upBusy) "Working..." else "Check for updates", if (upBusy) tint.muted else tint.accent) { if (!upBusy) com.scell.moonlight.player.AppUpdate.check(true) }
                }
                if (com.scell.moonlight.player.AppUpdate.message.isNotEmpty()) Text(com.scell.moonlight.player.AppUpdate.message, color = tint.muted, fontSize = 13.sp)
                SwitchRow(
                    "Check for updates automatically",
                    "Looks for a newer build when the app opens (at most every 6 hours) and downloads it on Wi-Fi. Installing always waits for your tap.",
                    com.scell.moonlight.player.AppUpdate.auto,
                ) { com.scell.moonlight.player.AppUpdate.changeAuto(it) }
                val repoUrl = "https://github.com/${com.scell.moonlight.player.AppUpdate.repo}"
                TextButton("GitHub repository", tint.accent) {
                    try {
                        context.startActivity(
                            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(repoUrl))
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    } catch (_: Exception) { /* no browser installed */ }
                }
                Text("github.com/${com.scell.moonlight.player.AppUpdate.repo}", color = tint.muted, fontSize = 12.sp)

                SectionTitle("About")
                val version = remember(context) {
                    try { context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "" } catch (e: Exception) { "" }
                }
                Text(
                    if (com.scell.moonlight.BuildConfig.BUILD_VARIANT == "testing") "Moonlight Testing" else "Moonlight",
                    color = tint.text, fontSize = 17.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 8.dp),
                )
                if (version.isNotEmpty()) Text("Version $version", color = tint.muted, fontSize = 13.sp)
                Text(
                    if (AppSettings.hasDownloader) "Edition: Downloader included" else "Edition: Standard (no downloader)",
                    color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp),
                )
                var showCredits by remember { mutableStateOf(false) }
                TextButton("Credits", tint.accent) { showCredits = true }
                if (showCredits) CreditsDialog { showCredits = false }
                }
            }
            Spacer(Modifier.height(24.dp))      // no dock on this page, so only a little room at the end
        }
        }
    }
}

@Composable
private fun CrossfadeSlider(
    value: Int,
    range: IntRange,
    color: Color,
    trackColor: Color,
    onValueChange: (Int) -> Unit,
) {
    val span = (range.last - range.first).coerceAtLeast(1).toFloat()
    val fraction = ((value - range.first) / span).coerceIn(0f, 1f)
    fun snap(x: Float, width: Float): Int {
        val f = if (width > 0f) (x / width).coerceIn(0f, 1f) else 0f
        return (range.first + Math.round(f * span)).coerceIn(range.first, range.last)
    }
    androidx.compose.foundation.Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(32.dp)
            .pointerInput(range) {
                androidx.compose.foundation.gestures.detectTapGestures { offset ->
                    onValueChange(snap(offset.x, size.width.toFloat()))
                }
            }
            .pointerInput(range) {
                androidx.compose.foundation.gestures.detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    onValueChange(snap(change.position.x, size.width.toFloat()))
                }
            },
    ) {
        val trackH = 4.dp.toPx()
        val thumbR = 8.dp.toPx()
        val cy = size.height / 2f
        val radius = androidx.compose.ui.geometry.CornerRadius(trackH / 2f)
        val thumbX = thumbR + (size.width - thumbR * 2f) * fraction
        drawRoundRect(trackColor, androidx.compose.ui.geometry.Offset(0f, cy - trackH / 2f), androidx.compose.ui.geometry.Size(size.width, trackH), radius)
        drawRoundRect(color, androidx.compose.ui.geometry.Offset(0f, cy - trackH / 2f), androidx.compose.ui.geometry.Size(size.width * fraction, trackH), radius)
        drawCircle(color, thumbR, androidx.compose.ui.geometry.Offset(thumbX, cy))
    }
}

@Composable
private fun SectionTitle(text: String) = GroupTitle(text)

/** A heading inside a settings page: big, bold, with a thin line above it, so it never reads like a row. */
@Composable
internal fun GroupTitle(text: String) {
    val tint = LocalTint.current
    Column(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 6.dp)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(tint.text.copy(alpha = 0.14f)))
        Text(text, color = tint.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 18.dp))
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val tint = LocalTint.current
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = tint.text, fontSize = 17.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = tint.muted, fontSize = 13.sp)
        }
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White, checkedTrackColor = tint.accent,
                uncheckedThumbColor = tint.muted, uncheckedTrackColor = tint.text.copy(alpha = 0.18f),
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    val tint = LocalTint.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(role = Role.RadioButton, onClick = onClick).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(22.dp).border(2.dp, if (selected) tint.text else tint.muted, CircleShape).padding(5.dp),
            contentAlignment = Alignment.Center,
        ) { if (selected) Box(Modifier.fillMaxSize().background(tint.text, CircleShape)) }
        Text(label, color = tint.text, fontSize = 16.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.weight(1f).padding(start = 14.dp))
    }
}

@Composable
private fun NameRow() {
    val tint = LocalTint.current
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text("Your name", color = tint.text, fontSize = 17.sp, fontWeight = FontWeight.Medium)
        Text("Shown in the Home greeting.", color = tint.muted, fontSize = 13.sp)
        BasicTextField(
            value = AppSettings.userName, onValueChange = { AppSettings.changeName(it) }, singleLine = true,
            textStyle = TextStyle(color = tint.text, fontSize = 16.sp),
            cursorBrush = SolidColor(tint.accent),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(10.dp))
                .background(tint.text.copy(alpha = 0.10f)).padding(horizontal = 12.dp, vertical = 12.dp),
            decorationBox = { inner ->
                if (AppSettings.userName.isEmpty()) Text("Name", color = tint.muted, fontSize = 16.sp)
                inner()
            },
        )
    }
}

@Composable
private fun TextButton(label: String, color: Color, onClick: () -> Unit) {
    Text(
        label, color = color, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = onClick).padding(vertical = 12.dp),
    )
}

@Composable
internal fun DownloaderExtensionCard() {
    val tint = LocalTint.current
    val upStatus = com.scell.moonlight.player.AppUpdate.status
    val isExtFlow = com.scell.moonlight.player.AppUpdate.extensionDownloadActive
    val busy = isExtFlow && (upStatus == com.scell.moonlight.player.AppUpdate.Status.CHECKING ||
        upStatus == com.scell.moonlight.player.AppUpdate.Status.DOWNLOADING ||
        upStatus == com.scell.moonlight.player.AppUpdate.Status.INSTALLING)

    if (AppSettings.hasDownloader) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 8.dp).clip(RoundedCornerShape(14.dp))
                .background(tint.text.copy(alpha = 0.08f)).padding(14.dp),
        ) {
            Text("Downloader extension is installed", color = tint.accent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(
                "Song downloads, Spotify playlist importing, chapter downloads, and offline podcast saving are active. This version bundles yt-dlp and FFmpeg.",
                color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp),
            )
        }
        return
    }

    Column(
        Modifier.fillMaxWidth().padding(vertical = 8.dp).clip(RoundedCornerShape(14.dp))
            .background(tint.text.copy(alpha = 0.08f)).padding(14.dp),
    ) {
        Text("Downloader not installed", color = tint.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text(
            "By default, Moonlight does not include downloading tools so the app stays small and simple. " +
                "Download the Downloader extension to save songs, chapters, podcasts, and Spotify playlists offline. " +
                "Future app updates will keep the Downloader included automatically.",
            color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp),
        )
        if (busy) {
            if (upStatus == com.scell.moonlight.player.AppUpdate.Status.DOWNLOADING) {
                val frac = (com.scell.moonlight.player.AppUpdate.percent / 100f).coerceIn(0f, 1f)
                Box(
                    Modifier.fillMaxWidth().padding(top = 12.dp).height(6.dp).clip(CircleShape)
                        .background(tint.text.copy(alpha = 0.14f)),
                ) {
                    Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(tint.accent))
                }
            }
            Text(
                com.scell.moonlight.player.AppUpdate.message.ifEmpty { "Working..." },
                color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp),
            )
        } else if (isExtFlow && (upStatus == com.scell.moonlight.player.AppUpdate.Status.READY ||
                upStatus == com.scell.moonlight.player.AppUpdate.Status.NEED_PERMISSION)
        ) {
            Text(
                com.scell.moonlight.player.AppUpdate.message.ifEmpty { "Extension ready to install." },
                color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp),
            )
            TextButton("Install Downloader extension", tint.accent) { com.scell.moonlight.player.AppUpdate.install() }
        } else {
            if (com.scell.moonlight.player.AppUpdate.message.isNotEmpty()) {
                Text(com.scell.moonlight.player.AppUpdate.message, color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
            }
            TextButton("Download Downloader", tint.accent) { com.scell.moonlight.player.AppUpdate.installDownloaderExtension() }
        }
    }
}

@Composable
private fun CreditsDialog(onClose: () -> Unit) {
    val tint = LocalTint.current
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Credits", fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Moonlight is built with these open-source projects:",
                    color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 10.dp),
                )
                CreditLine("Jetpack Compose & Material 3", "Native Android UI toolkit")
                CreditLine("Media3 / ExoPlayer & Session", "Audio playback, notifications, and lock-screen controls")
                CreditLine("AndroidX", "Activity, Core, SplashScreen, DocumentFile, Lifecycle, and Navigation")
                CreditLine("ZXing & zxing-android-embedded", "QR code scanning for phone-to-PC pairing")
                CreditLine(
                    "yt-dlp, youtubedl-android & FFmpeg",
                    "Optional Downloader extension (only bundled when you install the Downloader edition); youtubedl-android by JunkFood02 and originally by yausername",
                )
                CreditLine("Spotui (GPL-3.0)", "Visual UI reference only; no Spotui code or assets are included")
                CreditLine("Moonlight for Windows", "Companion PC desktop app (in testing; github.com/ScellyP/Moon-light-Windows)")
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = onClose) { Text("Close") }
        },
    )
}

@Composable
private fun CreditLine(name: String, detail: String) {
    val tint = LocalTint.current
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Text(name, color = tint.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text(detail, color = tint.muted, fontSize = 12.sp)
    }
}

@Composable
private fun MenuRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    val tint = LocalTint.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick).padding(vertical = 14.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = tint.text, modifier = Modifier.size(28.dp))
        Column(Modifier.padding(start = 20.dp)) {
            Text(title, color = tint.text, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = tint.muted, fontSize = 14.sp, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}
