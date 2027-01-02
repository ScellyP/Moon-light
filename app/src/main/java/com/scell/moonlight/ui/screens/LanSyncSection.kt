package com.scell.moonlight.ui.screens

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.scell.moonlight.sync.DiscoveredPc
import com.scell.moonlight.sync.LanSyncClient
import com.scell.moonlight.sync.LanSyncCoordinator
import com.scell.moonlight.sync.LanSyncSchedule
import com.scell.moonlight.sync.PairedPcPeer
import com.scell.moonlight.sync.SyncPhase
import com.scell.moonlight.ui.activityViewModel
import com.scell.moonlight.ui.icons.MoonIcons
import com.scell.moonlight.ui.theme.LocalTint
import com.scell.moonlight.ui.theme.Tint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.DateFormat
import java.util.Date

/**
 * Phone Sync, styled like Spotify Connect's device picker: one hero block for the PC you're
 * actively synced with (or an empty-state prompt when none is paired yet), then a single clean
 * list of every other known or nearby PC - tap a row to connect or switch. Pairing (QR / manual /
 * PIN / pasted code), renaming this phone, and per-PC sync/disconnect are unchanged underneath;
 * they're just reached through lighter-weight taps and one small "Add a PC" entry point instead of
 * being laid out as separate always-visible cards and buttons.
 */
@Composable
fun LanSyncSection() {
    val tint = LocalTint.current
    val context = LocalContext.current
    val vm = activityViewModel()

    DisposableEffect(Unit) {
        LanSyncCoordinator.startDiscovery(context)
        onDispose { LanSyncCoordinator.stopDiscoveryIfBackground() }
    }

    var pinDialogPc by remember { mutableStateOf<DiscoveredPc?>(null) }
    var showManualDialog by remember { mutableStateOf(false) }
    var showPasteJsonDialog by remember { mutableStateOf(false) }
    var confirmUnpair by remember { mutableStateOf<PairedPcPeer?>(null) }
    var showAddOptions by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var expandedPeerId by remember { mutableStateOf<String?>(null) }

    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val text = result.contents
        if (!text.isNullOrBlank()) {
            LanSyncCoordinator.pairFromJson(context, text)
        } else if (result.originalIntent?.getBooleanExtra(com.google.zxing.client.android.Intents.Scan.MISSING_CAMERA_PERMISSION, false) == true) {
            LanSyncCoordinator.reportScanProblem("Camera permission is needed to scan the QR code. You can still use Add a PC → Paste code.")
        }
    }
    val startScan = {
        showAddOptions = false
        scanLauncher.launch(
            ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt("Scan the QR code in Moonlight on your PC (Settings → Phone Sync → Connect Phone)")
                .setBeepEnabled(false)
                .setOrientationLocked(false),
        )
    }

    val phase = LanSyncCoordinator.phase
    val busy = phase == SyncPhase.PAIRING || phase == SyncPhase.PREVIEWING || phase == SyncPhase.SYNCING
    val peers = LanSyncCoordinator.pairedPeers
    val nearbyPcs = LanSyncCoordinator.discovered.filterNot { LanSyncCoordinator.isAlreadyPaired(it, peers) }

    // Which paired PCs answer right now, asked again every 5 s while this screen is open.
    // reachable == null means the first check has not finished yet; always times out so it never stays stuck on "Checking...".
    val probeState by produceState<Pair<Boolean, Set<String>?>>(initialValue = true to null, peers) {
        while (true) {
            val result = withTimeoutOrNull(4_000L) {
                withContext(Dispatchers.IO) {
                    val active = LanSyncCoordinator.isWifiOrHotspotActive(context.applicationContext)
                    val found = if (!active) emptySet() else peers.filter { peer ->
                        val live = LanSyncCoordinator.livePeerFor(peer)
                        runCatching {
                            LanSyncClient().fetchPublicInfo(
                                live.host,
                                live.port,
                                expectedCertSha256 = live.certSha256,
                                connectTimeoutMs = 2_500,
                                readTimeoutMs = 2_500,
                            )
                        }.getOrNull()?.deviceId == peer.deviceId
                    }.map { it.deviceId }.toSet()
                    active to found
                }
            }
            value = result ?: (value.first to emptySet())
            delay(5_000)
        }
    }
    val lanOn = probeState.first
    val reachable = probeState.second
    val online = peers.filter { reachable?.contains(it.deviceId) == true }
    val statusChecking = Color(0xFFF2C94C)
    val statusOnline = Color(0xFF1DB954)
    val statusOffline = Color(0xFFEB5757)

    fun peerState(deviceId: String): Int = when {
        !lanOn -> 0 // offline
        reachable == null -> 1 // checking
        reachable?.contains(deviceId) == true -> 2 // online
        else -> 0 // offline
    }

    val heroState = when {
        !lanOn -> 0
        busy || (reachable == null && peers.isNotEmpty()) -> 1
        online.isNotEmpty() -> 2
        else -> 0
    }
    val statusColor = when (heroState) {
        1 -> statusChecking
        2 -> statusOnline
        else -> statusOffline
    }

    // --- Hero: the device picker's headline, the way Spotify Connect leads with what you're
    // listening through before showing anything else you could switch to.
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp),
    ) {
        Box(
            modifier = Modifier
                .size(96.dp)
                .clip(CircleShape)
                .background(if (peers.isNotEmpty()) tint.accentSoft else tint.text.copy(alpha = 0.06f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                MoonIcons.Monitor,
                contentDescription = null,
                tint = if (peers.isNotEmpty()) tint.accent else tint.muted,
                modifier = Modifier.size(40.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = if (peers.isNotEmpty()) (LanSyncCoordinator.statusMessage.takeIf { busy && it.isNotBlank() } ?: (online.firstOrNull() ?: peers.first()).deviceName) else "No PC connected",
            color = tint.text,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(statusColor))
            Text(
                text = when {
                    !lanOn -> "Wi-Fi and hotspot are off"
                    LanSyncCoordinator.errorMessage.isNotBlank() -> LanSyncCoordinator.errorMessage
                    peers.isEmpty() -> "Connect a PC to start syncing"
                    reachable == null -> "Checking..."
                    online.isEmpty() -> "Not connected \u2022 PC not reachable"
                    online.size > 1 -> "${online.size} PCs connected"
                    else -> "Connected \u2022 syncs automatically"
                },
                color = if (LanSyncCoordinator.errorMessage.isNotBlank()) Color(0xFFEB5757) else tint.muted,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
            )
        }
        if (peers.isNotEmpty() && LanSyncCoordinator.nextScheduledCheckAtMs > 0L && !busy) {
            Text(
                text = "Next check ${LanSyncSchedule.formatLocalTime(LanSyncCoordinator.nextScheduledCheckAtMs)}",
                color = tint.muted,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (phase == SyncPhase.SYNCING) {
            Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                LinearProgressIndicator(
                    progress = { LanSyncCoordinator.progressPercent / 100f },
                    color = tint.accent,
                    trackColor = tint.text.copy(alpha = 0.12f),
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(onClick = { LanSyncCoordinator.cancelActiveSync() }, modifier = Modifier.align(Alignment.End)) {
                    Text("Cancel", color = Color(0xFFEB5757), fontSize = 12.sp)
                }
            }
        }
    }

    // --- Device list: every paired PC, then every nearby unpaired one, as one uniform tappable
    // list - the part of Spotify Connect this screen is modeled on. Tap a paired row to expand its
    // Sync now / Disconnect actions; tap a nearby row to start pairing with it.
    GroupTitle("Devices")
    if (peers.isEmpty() && nearbyPcs.isEmpty()) {
        Text(
            "Looking for your PC on this Wi-Fi...",
            color = tint.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(vertical = 6.dp),
        )
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            peers.forEach { peer ->
                val expanded = expandedPeerId == peer.deviceId
                val subtitle = if (peer.lastSyncAtMs > 0L) {
                    "Last synced ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(peer.lastSyncAtMs))}"
                } else {
                    "Waiting for first sync"
                }
                Surface(
                    color = tint.text.copy(alpha = 0.06f),
                    shape = RoundedCornerShape(12.dp),
                    border = if (expanded) BorderStroke(1.dp, tint.accentLine) else BorderStroke(1.dp, tint.text.copy(alpha = 0.12f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = !busy) { expandedPeerId = if (expanded) null else peer.deviceId }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            val pState = peerState(peer.deviceId)
                            DeviceRowIcon(connected = pState == 2, tint = tint)
                            Column(Modifier.weight(1f)) {
                                Text(
                                    peer.deviceName,
                                    color = tint.text,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(subtitle, color = tint.muted, fontSize = 12.sp)
                            }
                            when (pState) {
                                2 -> Icon(MoonIcons.Check, contentDescription = "Connected", tint = statusOnline, modifier = Modifier.size(18.dp))
                                1 -> Box(Modifier.size(8.dp).clip(CircleShape).background(statusChecking))
                                else -> Box(Modifier.size(8.dp).clip(CircleShape).background(statusOffline))
                            }
                        }
                        AnimatedVisibility(visible = expanded, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Button(
                                    enabled = !busy,
                                    onClick = { LanSyncCoordinator.syncNow(context, peer) { vm.refresh() } },
                                    shape = RoundedCornerShape(50),
                                    colors = ButtonDefaults.buttonColors(containerColor = tint.accent, contentColor = Color.Black),
                                ) { Text("Sync Now", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                                OutlinedButton(
                                    enabled = !busy,
                                    onClick = { confirmUnpair = peer },
                                    shape = RoundedCornerShape(50),
                                    border = BorderStroke(1.dp, tint.text.copy(alpha = 0.2f)),
                                ) { Text("Disconnect", color = Color(0xFFEB5757), fontSize = 12.sp) }
                            }
                        }
                    }
                }
            }
            nearbyPcs.forEach { pc ->
                Surface(
                    color = tint.text.copy(alpha = 0.06f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, tint.text.copy(alpha = 0.12f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = !busy) { pinDialogPc = pc },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        DeviceRowIcon(connected = false, tint = tint)
                        Column(Modifier.weight(1f)) {
                            Text(
                                pc.deviceName,
                                color = tint.text,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text("Tap to connect", color = tint.muted, fontSize = 12.sp)
                        }
                        Text("Connect", color = tint.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    Spacer(Modifier.height(16.dp))
    Button(
        onClick = { showAddOptions = !showAddOptions },
        enabled = !busy,
        shape = RoundedCornerShape(50),
        colors = ButtonDefaults.buttonColors(containerColor = tint.accent, contentColor = Color.Black),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(MoonIcons.Plus, contentDescription = null, tint = Color.Black, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("Add a PC", fontWeight = FontWeight.Bold)
    }
    AnimatedVisibility(visible = showAddOptions, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
        Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                "On your PC, open Settings → Phone Sync → Connect Phone.",
                color = tint.muted,
                fontSize = 12.sp,
            )
            AddOptionRow("Scan QR code", tint) { startScan() }
            AddOptionRow("Paste code", tint) { showAddOptions = false; showPasteJsonDialog = true }
            AddOptionRow("Enter PC address manually", tint) { showAddOptions = false; showManualDialog = true }
        }
    }

    Spacer(Modifier.height(20.dp))
    GroupTitle("This phone")
    Surface(
        color = tint.text.copy(alpha = 0.06f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, tint.text.copy(alpha = 0.12f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { showRenameDialog = true },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(LanSyncCoordinator.deviceName, color = tint.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("Shown on your PC when connected", color = tint.muted, fontSize = 12.sp)
            }
            Icon(MoonIcons.Pencil, contentDescription = "Rename this phone", tint = tint.muted, modifier = Modifier.size(18.dp))
        }
    }

    if (showRenameDialog) {
        var nameInput by remember { mutableStateOf(LanSyncCoordinator.deviceName) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Rename this phone") },
            text = {
                BasicTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it.take(60) },
                    singleLine = true,
                    textStyle = TextStyle(color = tint.text, fontSize = 14.sp),
                    cursorBrush = SolidColor(tint.accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(tint.text.copy(alpha = 0.10f))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    decorationBox = { inner ->
                        if (nameInput.isEmpty()) Text("Android Phone", color = tint.muted, fontSize = 14.sp)
                        inner()
                    },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = nameInput.trim().isNotEmpty(),
                    onClick = {
                        LanSyncCoordinator.updateDeviceName(context, nameInput)
                        showRenameDialog = false
                    },
                ) { Text("Save", color = tint.accent) }
            },
            dismissButton = { TextButton(onClick = { showRenameDialog = false }) { Text("Cancel") } },
        )
    }

    pinDialogPc?.let { pc ->
        var pin by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pinDialogPc = null },
            title = { Text("Connect to ${pc.deviceName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Enter the 6-digit code shown on your PC.", fontSize = 13.sp)
                    OutlinedTextField(
                        value = pin,
                        onValueChange = { pin = it.filter(Char::isDigit).take(6) },
                        label = { Text("6-digit code") },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = pin.length == 6,
                    onClick = {
                        val target = pc
                        pinDialogPc = null
                        LanSyncCoordinator.pairWithDiscovered(context, target, pin)
                    },
                ) { Text("Connect", color = tint.accent) }
            },
            dismissButton = { TextButton(onClick = { pinDialogPc = null }) { Text("Cancel") } },
        )
    }

    if (showManualDialog) {
        var host by remember { mutableStateOf("") }
        var portText by remember { mutableStateOf("28443") }
        var pin by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showManualDialog = false },
            title = { Text("Connect Manually") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = host, onValueChange = { host = it }, label = { Text("PC address") }, singleLine = true)
                    OutlinedTextField(value = portText, onValueChange = { portText = it.filter(Char::isDigit).take(5) }, label = { Text("Port (usually 28443)") }, singleLine = true)
                    OutlinedTextField(value = pin, onValueChange = { pin = it.filter(Char::isDigit).take(6) }, label = { Text("6-digit code") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = host.isNotBlank() && pin.length == 6,
                    onClick = {
                        val p = portText.toIntOrNull() ?: 28443
                        showManualDialog = false
                        LanSyncCoordinator.pairManual(context, host, p, pin)
                    },
                ) { Text("Connect", color = tint.accent) }
            },
            dismissButton = { TextButton(onClick = { showManualDialog = false }) { Text("Cancel") } },
        )
    }

    if (showPasteJsonDialog) {
        var jsonText by remember {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            mutableStateOf(if (clip.trim().startsWith("{")) clip else "")
        }
        AlertDialog(
            onDismissRequest = { showPasteJsonDialog = false },
            title = { Text("Paste Code from PC") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Click Copy Code on your PC, then paste it here.", fontSize = 13.sp)
                    OutlinedTextField(value = jsonText, onValueChange = { jsonText = it }, label = { Text("Code") }, maxLines = 6)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = jsonText.isNotBlank(),
                    onClick = {
                        showPasteJsonDialog = false
                        LanSyncCoordinator.pairFromJson(context, jsonText)
                    },
                ) { Text("Connect", color = tint.accent) }
            },
            dismissButton = { TextButton(onClick = { showPasteJsonDialog = false }) { Text("Cancel") } },
        )
    }

    confirmUnpair?.let { peer ->
        AlertDialog(
            onDismissRequest = { confirmUnpair = null },
            title = { Text("Disconnect ${peer.deviceName}?") },
            text = { Text("You will need to scan the code again to sync with this PC.") },
            confirmButton = {
                TextButton(onClick = {
                    val id = peer.deviceId
                    confirmUnpair = null
                    if (expandedPeerId == id) expandedPeerId = null
                    LanSyncCoordinator.unpair(context, id)
                }) { Text("Disconnect", color = Color(0xFFEB5757)) }
            },
            dismissButton = { TextButton(onClick = { confirmUnpair = null }) { Text("Cancel") } },
        )
    }
}

/** The small round device glyph each device row leads with, matching Spotify Connect's device list. */
@Composable
private fun DeviceRowIcon(connected: Boolean, tint: Tint) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(if (connected) tint.accentSoft else tint.text.copy(alpha = 0.08f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            MoonIcons.Monitor,
            contentDescription = null,
            tint = if (connected) tint.accent else tint.muted,
            modifier = Modifier.size(18.dp),
        )
    }
}

/** One row of the "Add a PC" expanded menu - a lighter-weight tap target than a standalone button. */
@Composable
private fun AddOptionRow(label: String, tint: Tint, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = tint.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}
