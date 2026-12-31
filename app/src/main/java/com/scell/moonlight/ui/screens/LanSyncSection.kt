package com.scell.moonlight.ui.screens

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.scell.moonlight.sync.DiscoveredPc
import com.scell.moonlight.sync.LanSyncCoordinator
import com.scell.moonlight.sync.LanSyncSchedule
import com.scell.moonlight.sync.PairedPcPeer
import com.scell.moonlight.sync.SyncPhase
import com.scell.moonlight.ui.activityViewModel
import com.scell.moonlight.ui.theme.LocalTint
import java.text.DateFormat
import java.util.Date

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
    var showTroubleOptions by remember { mutableStateOf(false) }

    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val text = result.contents
        if (!text.isNullOrBlank()) {
            LanSyncCoordinator.pairFromJson(context, text)
        } else if (result.originalIntent?.getBooleanExtra(com.google.zxing.client.android.Intents.Scan.MISSING_CAMERA_PERMISSION, false) == true) {
            LanSyncCoordinator.reportScanProblem("Camera permission is needed to scan the QR code. You can still use Having trouble connecting? → Paste code.")
        }
    }
    val startScan = {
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

    Text(
        "Connect your PC once. After that, playlists and any missing songs in them check and sync automatically every 15 min (GMT: :00, :15, :30, :45) whenever Wi-Fi or mobile hotspot is on — even when Moonlight is closed or in the background.",
        color = tint.muted,
        fontSize = 13.sp,
        modifier = Modifier.padding(bottom = 12.dp),
    )

    // Live status card matching Windows Phone Sync status pill & panel style
    val dotColor = when {
        LanSyncCoordinator.errorMessage.isNotBlank() || phase == SyncPhase.ERROR -> Color(0xFFEB5757)
        phase == SyncPhase.PAIRING || phase == SyncPhase.SYNCING || phase == SyncPhase.PREVIEWING -> Color(0xFFF2C94C)
        LanSyncCoordinator.pairedPeers.isNotEmpty() -> Color(0xFF1DB954)
        else -> tint.muted
    }
    val statusHeadline = when {
        LanSyncCoordinator.errorMessage.isNotBlank() -> LanSyncCoordinator.errorMessage
        LanSyncCoordinator.statusMessage.isNotBlank() -> LanSyncCoordinator.statusMessage
        LanSyncCoordinator.pairedPeers.isNotEmpty() -> "Auto-sync is on (${LanSyncCoordinator.pairedPeers.size} PC connected)"
        else -> "Not connected to a PC yet"
    }
    Surface(
        color = tint.text.copy(alpha = 0.06f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, tint.text.copy(alpha = 0.12f)),
        modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Text(
                    text = statusHeadline,
                    color = if (LanSyncCoordinator.errorMessage.isNotBlank()) Color(0xFFEB5757) else tint.text,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
            }
            if (LanSyncCoordinator.pairedPeers.isNotEmpty() && LanSyncCoordinator.nextScheduledCheckAtMs > 0L) {
                Text(
                    text = "Next GMT check: ${LanSyncSchedule.formatGmtTime(LanSyncCoordinator.nextScheduledCheckAtMs)} (Wi-Fi or hotspot)",
                    color = tint.muted,
                    fontSize = 11.sp,
                )
            }
            if (phase == SyncPhase.SYNCING) {
                LinearProgressIndicator(
                    progress = { LanSyncCoordinator.progressPercent / 100f },
                    color = tint.accent,
                    trackColor = tint.text.copy(alpha = 0.12f),
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(
                    onClick = { LanSyncCoordinator.cancelActiveSync() },
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text("Cancel", color = Color(0xFFEB5757), fontSize = 12.sp)
                }
            }
        }
    }

    // Editable device name displayed in Settings
    var nameInput by remember(LanSyncCoordinator.deviceName) { mutableStateOf(LanSyncCoordinator.deviceName) }
    Surface(
        color = tint.text.copy(alpha = 0.06f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, tint.text.copy(alpha = 0.12f)),
        modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "This phone (${LanSyncCoordinator.deviceName})",
                color = tint.text,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Shown on your PC when connected.",
                color = tint.muted,
                fontSize = 12.sp,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                BasicTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it.take(60) },
                    singleLine = true,
                    textStyle = TextStyle(color = tint.text, fontSize = 14.sp),
                    cursorBrush = SolidColor(tint.accent),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(tint.text.copy(alpha = 0.10f))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    decorationBox = { inner ->
                        if (nameInput.isEmpty()) Text("Android Phone", color = tint.muted, fontSize = 14.sp)
                        inner()
                    },
                )
                if (nameInput.trim().isNotEmpty() && nameInput.trim() != LanSyncCoordinator.deviceName) {
                    Button(
                        onClick = { LanSyncCoordinator.updateDeviceName(context, nameInput) },
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(containerColor = tint.accent, contentColor = Color.Black),
                    ) {
                        Text("Save", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }
            }
        }
    }

    Button(
        onClick = startScan,
        enabled = !busy,
        shape = RoundedCornerShape(50),
        colors = ButtonDefaults.buttonColors(containerColor = tint.accent, contentColor = Color.Black),
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
    ) {
        Text("Scan QR code on PC", fontWeight = FontWeight.Bold)
    }
    Text(
        "On your PC, open Settings → Phone Sync → Connect Phone, then scan the code.",
        color = tint.muted,
        fontSize = 12.sp,
    )

    GroupTitle("Connected PCs")
    if (LanSyncCoordinator.pairedPeers.isEmpty()) {
        Text("No PCs connected yet.", color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 6.dp))
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LanSyncCoordinator.pairedPeers.forEach { peer ->
                val last = if (peer.lastSyncAtMs > 0L) {
                    "Last synced ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(peer.lastSyncAtMs))}"
                } else {
                    "Waiting for first sync"
                }
                Surface(
                    color = tint.text.copy(alpha = 0.06f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, tint.text.copy(alpha = 0.12f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                peer.deviceName,
                                color = tint.text,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(last, color = tint.muted, fontSize = 12.sp)
                        }
                        Button(
                            enabled = !busy,
                            onClick = { LanSyncCoordinator.syncNow(context, peer) { vm.refresh() } },
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(containerColor = tint.accent, contentColor = Color.Black),
                        ) {
                            Text("Sync Now", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                        OutlinedButton(
                            enabled = !busy,
                            onClick = { confirmUnpair = peer },
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, tint.text.copy(alpha = 0.2f)),
                        ) {
                            Text("Disconnect", color = Color(0xFFEB5757), fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }

    GroupTitle("Nearby PCs on Wi-Fi")
    val nearbyPcs = LanSyncCoordinator.discovered.filterNot { LanSyncCoordinator.isAlreadyPaired(it, LanSyncCoordinator.pairedPeers) }
    if (nearbyPcs.isEmpty()) {
        Text(
            if (LanSyncCoordinator.pairedPeers.isNotEmpty()) "No other PCs found on this Wi-Fi." else "Looking for your PC on this Wi-Fi...",
            color = tint.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(vertical = 6.dp),
        )
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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

    Spacer(Modifier.height(10.dp))
    TextButton(enabled = !busy, onClick = { showTroubleOptions = !showTroubleOptions }) {
        Text(
            if (showTroubleOptions) "Hide extra options" else "Having trouble connecting?",
            color = tint.muted,
            fontWeight = FontWeight.Medium,
        )
    }
    if (showTroubleOptions) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(enabled = !busy, onClick = { showPasteJsonDialog = true }) {
                Text("Paste code", color = tint.accent, fontWeight = FontWeight.SemiBold)
            }
            TextButton(enabled = !busy, onClick = { showManualDialog = true }) {
                Text("Enter PC address manually", color = tint.accent, fontWeight = FontWeight.SemiBold)
            }
        }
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
                    LanSyncCoordinator.unpair(context, id)
                }) { Text("Disconnect", color = Color(0xFFEB5757)) }
            },
            dismissButton = { TextButton(onClick = { confirmUnpair = null }) { Text("Cancel") } },
        )
    }
}
