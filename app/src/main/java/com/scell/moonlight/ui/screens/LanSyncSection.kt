package com.scell.moonlight.ui.screens

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.sync.DiscoveredPc
import com.scell.moonlight.sync.LanSyncCoordinator
import com.scell.moonlight.sync.PairedPcPeer
import com.scell.moonlight.sync.SyncPhase
import com.scell.moonlight.sync.SyncResolutionChoice
import com.scell.moonlight.ui.activityViewModel
import com.scell.moonlight.ui.theme.LocalTint
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.text.DateFormat
import java.util.Date

@Composable
fun LanSyncSection() {
    val tint = LocalTint.current
    val context = LocalContext.current
    val vm = activityViewModel()

    DisposableEffect(Unit) {
        LanSyncCoordinator.startDiscovery(context)
        onDispose { LanSyncCoordinator.stopDiscovery() }
    }

    var pinDialogPc by remember { mutableStateOf<DiscoveredPc?>(null) }
    var showManualDialog by remember { mutableStateOf(false) }
    var showPasteJsonDialog by remember { mutableStateOf(false) }
    var confirmUnpair by remember { mutableStateOf<PairedPcPeer?>(null) }

    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val text = result.contents
        if (!text.isNullOrBlank()) {
            LanSyncCoordinator.pairFromJson(context, text)
        } else if (result.originalIntent?.getBooleanExtra(com.google.zxing.client.android.Intents.Scan.MISSING_CAMERA_PERMISSION, false) == true) {
            LanSyncCoordinator.reportScanProblem("Camera permission is needed to scan the QR code. You can still use Enter IP & PIN.")
        }
    }
    val startScan = {
        scanLauncher.launch(
            ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt("Scan the QR code in Moonlight PC → Settings → LAN Sync → Pair Phone")
                .setBeepEnabled(false)
                .setOrientationLocked(false),
        )
    }

    val phase = LanSyncCoordinator.phase
    val busy = phase == SyncPhase.PAIRING || phase == SyncPhase.PREVIEWING || phase == SyncPhase.SYNCING

    Text(
        "Sync playlist JSON files (playlists/*.json) and playlist deletions over local Wi-Fi using pinned TLS.",
        color = tint.muted,
        fontSize = 13.sp,
        modifier = Modifier.padding(bottom = 10.dp),
    )

    if (LanSyncCoordinator.errorMessage.isNotBlank()) {
        Text(
            LanSyncCoordinator.errorMessage,
            color = Color(0xFFEB5757),
            fontSize = 13.sp,
            modifier = Modifier.padding(bottom = 8.dp),
        )
    }
    if (LanSyncCoordinator.statusMessage.isNotBlank()) {
        Text(
            LanSyncCoordinator.statusMessage,
            color = tint.text,
            fontSize = 13.sp,
            modifier = Modifier.padding(bottom = 6.dp),
        )
    }
    if (phase == SyncPhase.SYNCING) {
        LinearProgressIndicator(
            progress = { LanSyncCoordinator.progressPercent / 100f },
            color = tint.accent,
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        )
        TextButton(onClick = { LanSyncCoordinator.cancelActiveSync() }) {
            Text("Cancel sync", color = Color(0xFFEB5757))
        }
    }

    // Dry-run diff preview card
    LanSyncCoordinator.pendingPlan?.let { plan ->
        val s = plan.summary
        val nothingToDo = s.playlistPullCount == 0 &&
            s.playlistPushCount == 0 &&
            s.playlistDeletePhoneCount == 0 &&
            s.playlistDeletePcCount == 0 &&
            LanSyncCoordinator.pendingConflicts.isEmpty()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(tint.text.copy(alpha = 0.08f))
                .border(1.dp, tint.accent.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("Playlist Sync Preview — ${plan.peer.deviceName}", color = tint.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            if (nothingToDo) {
                Text("• Playlists are already up to date.", color = tint.muted, fontSize = 13.sp)
            } else {
                Text("• Pull to Phone: ${s.playlistPullCount} playlist(s)", color = tint.text, fontSize = 13.sp)
                Text("• Push to PC: ${s.playlistPushCount} playlist(s)", color = tint.text, fontSize = 13.sp)
                if (s.playlistDeletePhoneCount > 0 || s.playlistDeletePcCount > 0) {
                    Text(
                        "• Deletions: ${s.playlistDeletePhoneCount} on Phone, ${s.playlistDeletePcCount} on PC",
                        color = tint.muted,
                        fontSize = 13.sp,
                    )
                }
            }

            if (LanSyncCoordinator.pendingConflicts.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Conflicts (${LanSyncCoordinator.pendingConflicts.size})",
                    color = Color(0xFFF2C94C),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                LanSyncCoordinator.pendingConflicts.forEach { c ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(tint.bg.copy(alpha = 0.45f))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(c.title, color = tint.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text("Phone: ${c.phoneSummary} • PC: ${c.pcSummary}", color = tint.muted, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val opts = buildList {
                                add(SyncResolutionChoice.KEEP_PHONE to "Keep Phone")
                                add(SyncResolutionChoice.KEEP_PC to "Keep PC")
                                if (c.kind == "PLAYLIST") add(SyncResolutionChoice.MERGE_BOTH to "Merge")
                            }
                            opts.forEach { (choice, label) ->
                                val selected = c.resolution == choice
                                Text(
                                    label,
                                    color = if (selected) Color.Black else tint.text,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(if (selected) tint.accent else tint.text.copy(alpha = 0.14f))
                                        .clickable { LanSyncCoordinator.setConflictResolution(c.kind, c.id, choice) }
                                        .padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = { LanSyncCoordinator.executePendingSync(context) { vm.refresh() } },
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = tint.accent, contentColor = Color.Black),
                ) {
                    Text("Start Sync", fontWeight = FontWeight.Bold)
                }
                TextButton(onClick = { LanSyncCoordinator.cancelPendingPlan() }, enabled = !busy) {
                    Text("Cancel", color = tint.muted)
                }
            }
        }
    }

    Button(
        onClick = startScan,
        enabled = !busy,
        colors = ButtonDefaults.buttonColors(containerColor = tint.accent, contentColor = Color.Black),
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
    ) {
        Text("Scan QR code from PC", fontWeight = FontWeight.Bold)
    }
    Text(
        "On the PC open Settings → LAN Sync → Pair Phone, then scan the code.",
        color = tint.muted,
        fontSize = 12.sp,
    )

    GroupTitle("Paired PCs")
    if (LanSyncCoordinator.pairedPeers.isEmpty()) {
        Text("No PCs paired yet.", color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 6.dp))
    } else {
        LanSyncCoordinator.pairedPeers.forEach { peer ->
            val last = if (peer.lastSyncAtMs > 0L) {
                "Last synced ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(peer.lastSyncAtMs))}"
            } else {
                "Never synced"
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(peer.deviceName, color = tint.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${peer.host}:${peer.port} • $last", color = tint.muted, fontSize = 12.sp)
                }
                TextButton(enabled = !busy, onClick = { LanSyncCoordinator.previewSync(context, peer) }) {
                    Text("Sync", color = tint.accent, fontWeight = FontWeight.Bold)
                }
                TextButton(enabled = !busy, onClick = { confirmUnpair = peer }) {
                    Text("Unpair", color = Color(0xFFEB5757))
                }
            }
        }
    }

    GroupTitle("Nearby PCs on Wi-Fi")
    if (LanSyncCoordinator.discovered.isEmpty()) {
        Text(
            "Searching local network for Moonlight PC...",
            color = tint.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(vertical = 6.dp),
        )
    } else {
        LanSyncCoordinator.discovered.forEach { pc ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = !busy) { pinDialogPc = pc }
                    .padding(vertical = 10.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(pc.deviceName, color = tint.text, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    Text("${pc.host}:${pc.port}", color = tint.muted, fontSize = 12.sp)
                }
                Text("Pair", color = tint.accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
    }

    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(enabled = !busy, onClick = { showPasteJsonDialog = true }) {
            Text("Paste pairing code", color = tint.accent, fontWeight = FontWeight.SemiBold)
        }
        TextButton(enabled = !busy, onClick = { showManualDialog = true }) {
            Text("Enter IP & PIN", color = tint.accent, fontWeight = FontWeight.SemiBold)
        }
    }

    pinDialogPc?.let { pc ->
        var pin by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pinDialogPc = null },
            title = { Text("Pair with ${pc.deviceName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Enter the 6-digit PIN shown in Moonlight PC Settings → LAN Sync.", fontSize = 13.sp)
                    OutlinedTextField(
                        value = pin,
                        onValueChange = { pin = it.filter(Char::isDigit).take(6) },
                        label = { Text("6-digit PIN") },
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
                ) { Text("Pair", color = tint.accent) }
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
            title = { Text("Pair Manually") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = host, onValueChange = { host = it }, label = { Text("PC IP address") }, singleLine = true)
                    OutlinedTextField(value = portText, onValueChange = { portText = it.filter(Char::isDigit).take(5) }, label = { Text("Port (28443)") }, singleLine = true)
                    OutlinedTextField(value = pin, onValueChange = { pin = it.filter(Char::isDigit).take(6) }, label = { Text("6-digit PIN") }, singleLine = true)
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
                ) { Text("Pair", color = tint.accent) }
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
            title = { Text("Paste Pairing JSON") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Use Copy Pairing JSON on Moonlight PC and paste it here (includes pinned TLS cert hash).", fontSize = 13.sp)
                    OutlinedTextField(value = jsonText, onValueChange = { jsonText = it }, label = { Text("Pairing JSON") }, maxLines = 6)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = jsonText.isNotBlank(),
                    onClick = {
                        showPasteJsonDialog = false
                        LanSyncCoordinator.pairFromJson(context, jsonText)
                    },
                ) { Text("Pair", color = tint.accent) }
            },
            dismissButton = { TextButton(onClick = { showPasteJsonDialog = false }) { Text("Cancel") } },
        )
    }

    confirmUnpair?.let { peer ->
        AlertDialog(
            onDismissRequest = { confirmUnpair = null },
            title = { Text("Unpair ${peer.deviceName}?") },
            text = { Text("Removes saved pairing token and pinned TLS fingerprint for this PC.") },
            confirmButton = {
                TextButton(onClick = {
                    val id = peer.deviceId
                    confirmUnpair = null
                    LanSyncCoordinator.unpair(context, id)
                }) { Text("Unpair", color = Color(0xFFEB5757)) }
            },
            dismissButton = { TextButton(onClick = { confirmUnpair = null }) { Text("Cancel") } },
        )
    }
}
