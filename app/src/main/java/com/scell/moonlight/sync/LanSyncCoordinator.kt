package com.scell.moonlight.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scell.moonlight.SongLibrary
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Main-thread Compose state coordinator for Android Phone Sync:
 * - One-time pairing via QR code / 6-digit code
 * - Editable phone device name
 * - Automatic background sync on app open, local playlist/song changes, and PC changes over Wi-Fi
 */
object LanSyncCoordinator {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    private const val POLL_INTERVAL_MS = 20_000L
    private const val LOCAL_CHANGE_DEBOUNCE_MS = 2_000L

    private var discovery: LanSyncDiscovery? = null
    @Volatile private var activeEngine: AndroidSyncEngine? = null
    @Volatile private var appContext: Context? = null
    @Volatile private var libraryChangedCallback: (() -> Unit)? = null
    @Volatile private var foregroundActive = false
    @Volatile private var localChangeDirty = false
    @Volatile private var forceSyncOnForeground = false

    private val lastPcStamps = ConcurrentHashMap<String, String>()

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!foregroundActive) return
            val ctx = appContext ?: return
            checkAndAutoSync(ctx, force = false)
            main.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    private val localChangeRunnable = Runnable {
        val ctx = appContext ?: return@Runnable
        checkAndAutoSync(ctx, force = true)
    }

    var deviceName by mutableStateOf("")
        private set
    var discovered by mutableStateOf<List<DiscoveredPc>>(emptyList())
        private set
    var pairedPeers by mutableStateOf<List<PairedPcPeer>>(emptyList())
        private set

    fun isAlreadyPaired(pc: DiscoveredPc, peers: List<PairedPcPeer> = pairedPeers): Boolean =
        peers.any { peer ->
            (pc.deviceId.isNotBlank() && peer.deviceId == pc.deviceId) ||
                (peer.host == pc.host && peer.port == pc.port) ||
                (pc.certPrefix.isNotBlank() && peer.certSha256.startsWith(pc.certPrefix, ignoreCase = true))
        }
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
        val appCtx = context.applicationContext
        appContext = appCtx
        val store = LanSyncStore(appCtx)
        pairedPeers = store.listPeers()
        deviceName = store.deviceName()
        SongLibrary.onLibraryChanged = { notifyLocalLibraryChanged(appCtx) }
    }

    fun updateDeviceName(context: Context, name: String) {
        val appCtx = context.applicationContext
        val saved = LanSyncStore(appCtx).setDeviceName(name)
        deviceName = saved
        statusMessage = "Phone name updated to $saved"
        notifyLocalLibraryChanged(appCtx)
    }

    fun onAppForeground(context: Context, onLibraryChanged: () -> Unit) {
        val appCtx = context.applicationContext
        libraryChangedCallback = onLibraryChanged
        init(appCtx)
        foregroundActive = true
        forceSyncOnForeground = true
        startDiscovery(appCtx)
        main.removeCallbacks(pollRunnable)
        checkAndAutoSync(appCtx, force = true)
        main.postDelayed(pollRunnable, POLL_INTERVAL_MS)
    }

    fun onAppBackground() {
        foregroundActive = false
        main.removeCallbacks(pollRunnable)
        main.removeCallbacks(localChangeRunnable)
        stopDiscovery()
    }

    fun notifyLocalLibraryChanged(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        if (LanSyncStore(appCtx).listPeers().isEmpty()) return
        localChangeDirty = true
        main.removeCallbacks(localChangeRunnable)
        main.postDelayed(localChangeRunnable, LOCAL_CHANGE_DEBOUNCE_MS)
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
                        val store = LanSyncStore(context)
                        val oldPeer = store.listPeers().firstOrNull { it.deviceId == pc.deviceId }
                        if (oldPeer != null) {
                            store.savePeer(oldPeer.copy(host = pc.host, port = pc.port, deviceName = pc.deviceName.ifBlank { oldPeer.deviceName }))
                            pairedPeers = store.listPeers()
                            if (foregroundActive) checkAndAutoSync(context, force = false)
                        }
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

    fun pairFromJson(context: Context, rawJson: String) {
        try {
            val obj = JSONObject(rawJson.trim())
            val host = obj.getString("host")
            val port = obj.getInt("port")
            val pin = obj.getString("pin")
            val certSha = obj.optString("certSha256").ifBlank { null }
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
            errorMessage = "That doesn't look like a Moonlight code. Scan the QR code shown in Moonlight on your PC."
            phase = SyncPhase.ERROR
        }
    }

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
            errorMessage = "Please enter a valid address, port, and 6-digit code."
            return
        }
        val appCtx = context.applicationContext
        appContext = appCtx
        phase = SyncPhase.PAIRING
        errorMessage = ""
        statusMessage = "Connecting to your PC..."
        worker.execute {
            try {
                val store = LanSyncStore(appCtx)
                var found: PairedPcPeer? = null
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
                    } catch (_: java.io.IOException) {
                    }
                }
                val peer: PairedPcPeer = found ?: run {
                    throw IllegalStateException(
                        "Couldn't reach your PC. Make sure your phone and PC are on the same Wi-Fi.",
                    )
                }
                store.savePeer(peer)
                main.post {
                    pairedPeers = store.listPeers()
                    discovered = discovered.filterNot { it.deviceId == peer.deviceId }
                    statusMessage = "Connected to ${peer.deviceName}. Starting first sync..."
                }
                runSyncForPeer(appCtx, peer, showIdleErrors = true)
            } catch (e: Exception) {
                main.post {
                    phase = SyncPhase.ERROR
                    errorMessage = e.message ?: "Could not connect"
                }
            }
        }
    }

    fun unpair(context: Context, deviceId: String) {
        val store = LanSyncStore(context)
        store.removePeer(deviceId)
        lastPcStamps.remove(deviceId)
        pairedPeers = store.listPeers()
        if (pendingPlan?.peer?.deviceId == deviceId) {
            pendingPlan = null
            pendingConflicts = emptyList()
        }
        statusMessage = "Disconnected PC"
    }

    fun syncNow(context: Context, peer: PairedPcPeer, onLibraryChanged: () -> Unit = {}) {
        val appCtx = context.applicationContext
        appContext = appCtx
        libraryChangedCallback = libraryChangedCallback ?: onLibraryChanged
        val livePeer = livePeerFor(peer)
        phase = SyncPhase.SYNCING
        progressPercent = 0
        errorMessage = ""
        statusMessage = "Syncing with ${livePeer.deviceName}..."
        worker.execute {
            runSyncForPeer(appCtx, livePeer, showIdleErrors = true)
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

    private fun checkAndAutoSync(context: Context, force: Boolean) {
        val appCtx = context.applicationContext
        if (!isOnWifi(appCtx)) return
        val peers = LanSyncStore(appCtx).listPeers()
        if (peers.isEmpty()) return
        if (activeEngine != null) return

        val shouldForce = force || localChangeDirty || forceSyncOnForeground
        worker.execute {
            if (!isOnWifi(appCtx)) return@execute
            val client = LanSyncClient()
            val store = LanSyncStore(appCtx)
            var didAnySync = false
            for (peer in store.listPeers()) {
                val livePeer = livePeerFor(peer)
                val info = try {
                    client.fetchPublicInfo(livePeer.host, livePeer.port, expectedCertSha256 = livePeer.certSha256)
                } catch (_: Exception) {
                    continue
                }
                if (info.deviceName.isNotBlank() && info.deviceName != livePeer.deviceName) {
                    store.savePeer(livePeer.copy(deviceName = info.deviceName))
                    main.post { pairedPeers = store.listPeers() }
                }
                val prevStamp = lastPcStamps[livePeer.deviceId]
                val stampChanged = info.syncStamp.isNotBlank() && info.syncStamp != prevStamp
                if (shouldForce || prevStamp == null || stampChanged) {
                    didAnySync = true
                    runSyncForPeer(appCtx, livePeer.copy(deviceName = info.deviceName.ifBlank { livePeer.deviceName }), showIdleErrors = false)
                    try {
                        val after = client.fetchPublicInfo(livePeer.host, livePeer.port, expectedCertSha256 = livePeer.certSha256)
                        if (after.syncStamp.isNotBlank()) lastPcStamps[livePeer.deviceId] = after.syncStamp
                    } catch (_: Exception) {
                    }
                }
            }
            if (didAnySync || !shouldForce) {
                localChangeDirty = false
                forceSyncOnForeground = false
            }
        }
    }

    private fun runSyncForPeer(context: Context, peer: PairedPcPeer, showIdleErrors: Boolean) {
        val store = LanSyncStore(context)
        val engine = AndroidSyncEngine(context, store)
        activeEngine = engine
        main.post {
            phase = SyncPhase.SYNCING
            errorMessage = ""
        }
        try {
            val summary = engine.runAutoSync(peer) { pct, msg ->
                main.post {
                    progressPercent = pct
                    statusMessage = msg
                }
            }
            val changedLocally = summary.pullToPhoneCount > 0 ||
                summary.playlistPullCount > 0 ||
                summary.playlistDeletePhoneCount > 0
            try {
                val after = LanSyncClient().fetchPublicInfo(peer.host, peer.port, expectedCertSha256 = peer.certSha256)
                if (after.syncStamp.isNotBlank()) lastPcStamps[peer.deviceId] = after.syncStamp
            } catch (_: Exception) {
            }
            main.post {
                pairedPeers = store.listPeers()
                pendingPlan = null
                pendingConflicts = emptyList()
                phase = SyncPhase.DONE
                progressPercent = 100
                statusMessage = buildDoneMessage(peer.deviceName, summary)
                if (changedLocally) libraryChangedCallback?.invoke()
            }
        } catch (e: Exception) {
            main.post {
                if (showIdleErrors) {
                    phase = SyncPhase.ERROR
                    errorMessage = e.message ?: "Sync failed"
                } else {
                    phase = SyncPhase.IDLE
                }
            }
        } finally {
            activeEngine = null
        }
    }

    private fun buildDoneMessage(pcName: String, s: SyncDiffSummary): String {
        val parts = ArrayList<String>()
        if (s.playlistPullCount > 0 || s.playlistPushCount > 0) {
            parts.add("${s.playlistPullCount + s.playlistPushCount} playlist(s)")
        }
        if (s.pullToPhoneCount > 0) parts.add("${s.pullToPhoneCount} song(s) downloaded")
        if (s.pushToPcCount > 0) parts.add("${s.pushToPcCount} song(s) sent to PC")
        return if (parts.isEmpty()) {
            "Up to date with $pcName"
        } else {
            "Synced with $pcName: ${parts.joinToString(", ")}"
        }
    }

    private fun livePeerFor(peer: PairedPcPeer): PairedPcPeer =
        discovered.firstOrNull { it.deviceId == peer.deviceId }?.let {
            peer.copy(host = it.host, port = it.port, deviceName = it.deviceName.ifBlank { peer.deviceName })
        } ?: peer

    private fun isOnWifi(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }
}
