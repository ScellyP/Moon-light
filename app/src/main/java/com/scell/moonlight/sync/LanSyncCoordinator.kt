package com.scell.moonlight.sync

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Main-thread Compose state coordinator for Android LAN Sync (NSD discovery, TLS pairing,
 * dry-run diff preview, conflict resolution, and resumable sync execution).
 */
object LanSyncCoordinator {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    private var discovery: LanSyncDiscovery? = null
    @Volatile private var activeEngine: AndroidSyncEngine? = null

    var discovered by mutableStateOf<List<DiscoveredPc>>(emptyList())
        private set
    var pairedPeers by mutableStateOf<List<PairedPcPeer>>(emptyList())
        private set
    var phase by mutableStateOf(SyncPhase.IDLE)
        private set
    var progressPercent by mutableIntStateOf(0)
        private set
    var statusMessage by mutableStateOf("")
        private set
    var errorMessage by mutableStateOf("")
        private set
    var pendingPlan by mutableStateOf<AndroidSyncEngine.PreparedPlan?>(null)
        private set
    var pendingConflicts by mutableStateOf<List<SyncConflictItem>>(emptyList())
        private set

    fun init(context: Context) {
        pairedPeers = LanSyncStore(context).listPeers()
    }

    fun startDiscovery(context: Context) {
        init(context)
        stopDiscovery()
        val disc = LanSyncDiscovery(context)
        discovery = disc
        disc.start(
            onFound = { pc ->
                main.post {
                    val existing = discovered.filterNot {
                        (pc.deviceId.isNotBlank() && it.deviceId == pc.deviceId) || it.serviceName == pc.serviceName
                    }
                    discovered = (existing + pc).sortedBy { it.deviceName.lowercase() }
                    if (pc.deviceId.isNotBlank()) {
                        LanSyncStore(context).updatePeerEndpoint(pc.deviceId, pc.host, pc.port)
                        pairedPeers = LanSyncStore(context).listPeers()
                    }
                }
            },
            onLost = { name ->
                main.post { discovered = discovered.filterNot { it.serviceName == name } }
            },
            onError = { msg ->
                main.post { errorMessage = msg }
            },
        )
    }

    fun stopDiscovery() {
        discovery?.stop()
        discovery = null
    }

    fun pairWithDiscovered(context: Context, pc: DiscoveredPc, pin: String) {
        pairInternal(context, pc.host, pc.port, pin, expectedCertSha256 = null, expectedCertPrefix = pc.certPrefix)
    }

    fun pairManual(context: Context, host: String, port: Int, pin: String) {
        pairInternal(context, host.trim(), port, pin, expectedCertSha256 = null, expectedCertPrefix = null)
    }

    /** Pairs from the PC's pairing QR code (or pasted JSON); both carry the same payload. */
    fun pairFromJson(context: Context, rawJson: String) {
        try {
            val obj = JSONObject(rawJson.trim())
            val host = obj.getString("host")
            val port = obj.getInt("port")
            val pin = obj.getString("pin")
            val certSha = obj.optString("certSha256").ifBlank { null }
            // If the QR's address is unreachable (e.g. PC has several adapters) try the address mDNS found for the same PC.
            val deviceId = obj.optString("deviceId")
            val alt = discovered.firstOrNull { deviceId.isNotBlank() && it.deviceId == deviceId }
                ?.let { it.host to it.port }
                ?.takeIf { it.first != host || it.second != port }
            pairInternal(
                context, host, port, pin,
                expectedCertSha256 = certSha,
                expectedCertPrefix = null,
                fallbackEndpoints = listOfNotNull(alt),
            )
        } catch (e: Exception) {
            errorMessage = "That doesn't look like a Moonlight pairing code. Scan the QR shown in Moonlight PC → Settings → LAN Sync."
            phase = SyncPhase.ERROR
        }
    }

    /** Called when the QR scanner was cancelled or could not start. */
    fun reportScanProblem(message: String) {
        errorMessage = message
        phase = SyncPhase.ERROR
    }

    private fun pairInternal(
        context: Context,
        host: String,
        port: Int,
        pin: String,
        expectedCertSha256: String?,
        expectedCertPrefix: String?,
        fallbackEndpoints: List<Pair<String, Int>> = emptyList(),
    ) {
        if (host.isBlank() || port !in 1..65535 || pin.trim().length != 6) {
            errorMessage = "Enter a valid host, port, and 6-digit PIN."
            return
        }
        val appCtx = context.applicationContext
        phase = SyncPhase.PAIRING
        errorMessage = ""
        statusMessage = "Pairing with $host:$port..."
        worker.execute {
            try {
                val store = LanSyncStore(appCtx)
                var found: PairedPcPeer? = null
                var unreachable: java.io.IOException? = null
                for ((h, p) in listOf(host to port) + fallbackEndpoints) {
                    try {
                        found = LanSyncClient().pair(
                            host = h,
                            port = p,
                            androidDeviceId = store.getOrCreateDeviceId(),
                            androidDeviceName = store.deviceName(),
                            pin = pin,
                            expectedCertSha256 = expectedCertSha256,
                            expectedCertPrefix = expectedCertPrefix,
                        )
                        break
                    } catch (e: java.io.IOException) {
                        unreachable = e // network problem: try the next known address
                    }
                }
                val peer: PairedPcPeer = found ?: run {
                    throw IllegalStateException(
                        "Couldn't reach the PC at $host:$port. Make sure the phone and PC are on the same Wi-Fi " +
                            "(and that Windows Firewall allows Moonlight). ${unreachable?.message.orEmpty()}".trim(),
                    )
                }
                store.savePeer(peer)
                main.post {
                    pairedPeers = store.listPeers()
                    phase = SyncPhase.DONE
                    statusMessage = "Paired with ${peer.deviceName}"
                    discovered = discovered.filterNot { it.deviceId == peer.deviceId }
                }
            } catch (e: Exception) {
                main.post {
                    phase = SyncPhase.ERROR
                    errorMessage = e.message ?: "Pairing failed"
                }
            }
        }
    }

    fun unpair(context: Context, deviceId: String) {
        val store = LanSyncStore(context)
        store.removePeer(deviceId)
        pairedPeers = store.listPeers()
        if (pendingPlan?.peer?.deviceId == deviceId) {
            pendingPlan = null
            pendingConflicts = emptyList()
        }
        statusMessage = "Unpaired PC"
    }

    fun previewSync(context: Context, peer: PairedPcPeer) {
        val appCtx = context.applicationContext
        val livePeer = discovered.firstOrNull { it.deviceId == peer.deviceId }?.let {
            peer.copy(host = it.host, port = it.port)
        } ?: peer

        phase = SyncPhase.PREVIEWING
        errorMessage = ""
        statusMessage = "Comparing libraries with ${livePeer.deviceName}..."
        pendingPlan = null
        pendingConflicts = emptyList()

        worker.execute {
            try {
                val store = LanSyncStore(appCtx)
                val engine = AndroidSyncEngine(appCtx, store)
                activeEngine = engine
                val plan = engine.prepareSync(livePeer)
                main.post {
                    pendingPlan = plan
                    pendingConflicts = plan.conflicts
                    phase = SyncPhase.PREVIEW_READY
                    statusMessage = "Ready to sync with ${livePeer.deviceName}"
                }
            } catch (e: Exception) {
                main.post {
                    phase = SyncPhase.ERROR
                    errorMessage = e.message ?: "Could not connect to ${livePeer.deviceName}"
                }
            } finally {
                activeEngine = null
            }
        }
    }

    fun setConflictResolution(kind: String, id: String, choice: SyncResolutionChoice) {
        pendingConflicts = pendingConflicts.map {
            if (it.kind == kind && it.id == id) it.copy(resolution = choice) else it
        }
    }

    fun cancelPendingPlan() {
        pendingPlan = null
        pendingConflicts = emptyList()
        phase = SyncPhase.IDLE
        statusMessage = ""
    }

    fun cancelActiveSync() {
        activeEngine?.cancelRequested = true
        statusMessage = "Cancelling..."
    }

    fun executePendingSync(context: Context, onLibraryChanged: () -> Unit) {
        val plan = pendingPlan ?: return
        val conflicts = pendingConflicts
        val appCtx = context.applicationContext

        phase = SyncPhase.SYNCING
        progressPercent = 0
        errorMessage = ""
        statusMessage = "Starting sync..."

        worker.execute {
            try {
                val store = LanSyncStore(appCtx)
                val engine = AndroidSyncEngine(appCtx, store)
                activeEngine = engine
                engine.executeSync(plan, conflicts) { pct, msg ->
                    main.post {
                        progressPercent = pct
                        statusMessage = msg
                    }
                }
                main.post {
                    pairedPeers = store.listPeers()
                    pendingPlan = null
                    pendingConflicts = emptyList()
                    phase = SyncPhase.DONE
                    progressPercent = 100
                    statusMessage = "Synced with ${plan.peer.deviceName}"
                    onLibraryChanged()
                }
            } catch (e: Exception) {
                main.post {
                    phase = SyncPhase.ERROR
                    errorMessage = e.message ?: "Sync failed"
                }
            } finally {
                activeEngine = null
            }
        }
    }
}
