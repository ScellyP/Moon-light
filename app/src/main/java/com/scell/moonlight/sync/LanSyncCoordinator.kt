package com.scell.moonlight.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scell.moonlight.SongLibrary
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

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
    @Volatile private var activeSyncIsBackground = false
    private val syncRunning = AtomicBoolean(false)
    @Volatile private var appContext: Context? = null
    @Volatile private var libraryChangedCallback: (() -> Unit)? = null
    @Volatile private var foregroundActive = false
    private val localChangeSeq = AtomicLong(0L)
    @Volatile private var localChangeDirty = false
    @Volatile private var forceSyncOnForeground = false
    private val networkCallbackLock = Any()
    @Volatile private var networkCallbackRegistered = false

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
    @Volatile private var discoveredSnapshot: List<DiscoveredPc> = emptyList()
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
    var nextScheduledCheckAtMs by mutableLongStateOf(0L)
        private set

    internal fun updateNextScheduledCheck(epochMs: Long) {
        main.post { nextScheduledCheckAtMs = epochMs }
    }

    fun init(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        val store = LanSyncStore(appCtx)
        pairedPeers = store.listPeers()
        deviceName = store.deviceName()
        SongLibrary.onLibraryChanged = { notifyLocalLibraryChanged(appCtx) }
    }

    /** Registers background Wi-Fi listener + periodic JobScheduler sync so paired PCs stay in sync even when closed. */
    fun initBackgroundSupport(context: Context) {
        val appCtx = context.applicationContext
        init(appCtx)
        registerNetworkCallback(appCtx)
        LanSyncJobService.schedulePeriodic(appCtx)
    }

    private fun registerNetworkCallback(context: Context) {
        synchronized(networkCallbackLock) {
            if (networkCallbackRegistered) return
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .build()
            try {
                cm.registerNetworkCallback(
                    req,
                    object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            val ctx = appContext ?: return
                            if (LanSyncStore(ctx).listPeers().isEmpty()) return
                            if (foregroundActive) {
                                main.postDelayed({ checkAndAutoSync(ctx, force = false) }, 1_500L)
                            }
                            LanSyncJobService.scheduleSoon(ctx, delayMs = 3_000L)
                        }
                    },
                )
                networkCallbackRegistered = true
            } catch (_: Exception) {
            }
        }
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
        initBackgroundSupport(appCtx)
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
        // Keep any in-progress sync alive and ensure background Wi-Fi sync stays scheduled.
        val ctx = appContext ?: return
        if (LanSyncStore(ctx).listPeers().isNotEmpty()) {
            LanSyncJobService.schedulePeriodic(ctx)
            if (localChangeDirty || activeEngine != null) {
                LanSyncJobService.scheduleSoon(ctx, delayMs = 5_000L)
            }
        }
    }

    fun notifyLocalLibraryChanged(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        if (LanSyncStore(appCtx).listPeers().isEmpty()) return
        localChangeSeq.incrementAndGet()
        localChangeDirty = true
        main.removeCallbacks(localChangeRunnable)
        main.postDelayed(localChangeRunnable, LOCAL_CHANGE_DEBOUNCE_MS)
        if (!foregroundActive) {
            LanSyncJobService.scheduleSoon(appCtx, delayMs = 5_000L)
        }
    }

    fun startDiscovery(context: Context) {
        val appCtx = context.applicationContext
        init(appCtx)
        stopDiscovery()
        val disc = LanSyncDiscovery(appCtx)
        discovery = disc
        disc.start(
            onFound = { pc ->
                main.post {
                    val existing = discovered.filterNot {
                        (pc.deviceId.isNotBlank() && it.deviceId == pc.deviceId) || it.serviceName == pc.serviceName
                    }
                    val nextDisc = (existing + pc).sortedBy { it.deviceName.lowercase() }
                    discoveredSnapshot = nextDisc
                    discovered = nextDisc
                    if (pc.deviceId.isNotBlank()) {
                        val store = LanSyncStore(appCtx)
                        val oldPeer = store.listPeers().firstOrNull { it.deviceId == pc.deviceId }
                        if (oldPeer != null) {
                            store.savePeer(oldPeer.copy(host = pc.host, port = pc.port, deviceName = pc.deviceName.ifBlank { oldPeer.deviceName }))
                            pairedPeers = store.listPeers()
                            if (foregroundActive) checkAndAutoSync(appCtx, force = false)
                        }
                    }
                }
            },
            onLost = { name ->
                main.post {
                    val nextDisc = discovered.filterNot { it.serviceName == name }
                    discoveredSnapshot = nextDisc
                    discovered = nextDisc
                }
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

    fun stopDiscoveryIfBackground() {
        if (!foregroundActive) {
            stopDiscovery()
        }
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
                LanSyncJobService.schedulePeriodic(appCtx)
                main.post {
                    pairedPeers = store.listPeers()
                    val nextDisc = discovered.filterNot { it.deviceId == peer.deviceId }
                    discoveredSnapshot = nextDisc
                    discovered = nextDisc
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
        if (pairedPeers.isEmpty()) {
            LanSyncJobService.cancelAll(context)
        }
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
        if (syncRunning.get()) {
            activeSyncIsBackground = false
            return
        }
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

    fun cancelActiveSync(onlyIfBackground: Boolean = false) {
        if (onlyIfBackground && !activeSyncIsBackground) return
        activeEngine?.cancelRequested = true
        if (!onlyIfBackground) {
            statusMessage = "Cancelling..."
        }
    }

    private fun checkAndAutoSync(context: Context, force: Boolean) {
        val appCtx = context.applicationContext
        if (!isWifiOrHotspotActive(appCtx)) return
        val peers = LanSyncStore(appCtx).listPeers()
        if (peers.isEmpty()) return
        if (syncRunning.get()) return

        val shouldForce = force || localChangeDirty || forceSyncOnForeground
        val seqAtStart = localChangeSeq.get()
        worker.execute {
            if (!isWifiOrHotspotActive(appCtx) || !syncRunning.compareAndSet(false, true)) return@execute
            try {
                val client = LanSyncClient()
                val store = LanSyncStore(appCtx)
                var didAnySync = false
                var allSucceeded = true
                for (peer in store.listPeers()) {
                    val livePeer = livePeerFor(peer)
                    val info = try {
                        client.fetchPublicInfo(livePeer.host, livePeer.port, expectedCertSha256 = livePeer.certSha256)
                    } catch (_: Exception) {
                        allSucceeded = false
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
                        val ok = runSyncForPeerLocked(
                            appCtx,
                            livePeer.copy(deviceName = info.deviceName.ifBlank { livePeer.deviceName }),
                            showIdleErrors = false,
                            isBackground = !foregroundActive,
                        )
                        if (!ok) allSucceeded = false
                    }
                }
                if (didAnySync && allSucceeded && localChangeSeq.get() == seqAtStart) {
                    localChangeDirty = false
                    forceSyncOnForeground = false
                }
            } finally {
                activeSyncIsBackground = false
                syncRunning.set(false)
            }
        }
    }

    private fun runSyncForPeer(
        context: Context,
        peer: PairedPcPeer,
        showIdleErrors: Boolean,
        isBackground: Boolean = false,
    ) {
        if (!syncRunning.compareAndSet(false, true)) return
        try {
            runSyncForPeerLocked(context, peer, showIdleErrors, isBackground)
        } finally {
            activeSyncIsBackground = false
            syncRunning.set(false)
        }
    }

    private fun runSyncForPeerLocked(
        context: Context,
        peer: PairedPcPeer,
        showIdleErrors: Boolean,
        isBackground: Boolean,
    ): Boolean {
        val store = LanSyncStore(context)
        val engine = AndroidSyncEngine(context, store)
        activeSyncIsBackground = isBackground
        activeEngine = engine
        main.post {
            phase = SyncPhase.SYNCING
            errorMessage = ""
        }
        return try {
            val summary = engine.runAutoSync(peer) { pct, msg ->
                main.post {
                    progressPercent = pct
                    statusMessage = msg
                }
            }
            val changedLocally = summary.pullToPhoneCount > 0 ||
                summary.playlistPullCount > 0 ||
                summary.playlistDeletePhoneCount > 0 ||
                summary.trashOnPhoneCount > 0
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
            true
        } catch (e: Exception) {
            main.post {
                if (showIdleErrors) {
                    phase = SyncPhase.ERROR
                    errorMessage = e.message ?: "Sync failed"
                } else {
                    phase = SyncPhase.IDLE
                }
            }
            false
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

    internal fun livePeerFor(peer: PairedPcPeer): PairedPcPeer =
        discoveredSnapshot.firstOrNull { it.deviceId == peer.deviceId }?.let {
            peer.copy(host = it.host, port = it.port, deviceName = it.deviceName.ifBlank { peer.deviceName })
        } ?: peer

    /**
     * Synchronous entry point invoked by [LanSyncJobService] when Moonlight is closed or backgrounded.
     * Falls back to a brief mDNS lookup if the PC's LAN IP changed while the app was closed.
     */
    fun runBackgroundSync(context: Context, isCancelled: () -> Boolean) {
        val appCtx = context.applicationContext
        appContext = appCtx
        if (!isWifiOrHotspotActive(appCtx) || isCancelled()) return
        val store = LanSyncStore(appCtx)
        val peers = store.listPeers()
        if (peers.isEmpty() || !syncRunning.compareAndSet(false, true)) return

        val seqAtStart = localChangeSeq.get()
        try {
            val client = LanSyncClient()
            var needsDiscovery = false
            val reachablePeers = ArrayList<Pair<PairedPcPeer, LanSyncClient.PublicInfo>>()
            for (peer in peers) {
                if (isCancelled()) return
                val live = livePeerFor(peer)
                val info = try {
                    client.fetchPublicInfo(live.host, live.port, expectedCertSha256 = live.certSha256)
                } catch (_: Exception) {
                    null
                }
                if (info != null) {
                    reachablePeers.add(live to info)
                } else {
                    needsDiscovery = true
                }
            }

            if (needsDiscovery && !isCancelled()) {
                val foundById = ConcurrentHashMap<String, DiscoveredPc>()
                val latch = java.util.concurrent.CountDownLatch(1)
                val targetIds = peers.map { it.deviceId }.toSet()
                val disc = LanSyncDiscovery(appCtx)
                try {
                    disc.start(
                        onFound = { pc ->
                            if (pc.deviceId.isNotBlank()) {
                                foundById[pc.deviceId] = pc
                                if (foundById.keys.containsAll(targetIds)) latch.countDown()
                            }
                        },
                        onLost = {},
                        onError = { latch.countDown() },
                    )
                    latch.await(5L, java.util.concurrent.TimeUnit.SECONDS)
                } catch (_: Exception) {
                } finally {
                    disc.stop()
                }
                for (peer in peers) {
                    if (reachablePeers.any { it.first.deviceId == peer.deviceId }) continue
                    val pc = foundById[peer.deviceId] ?: continue
                    val updated = peer.copy(host = pc.host, port = pc.port, deviceName = pc.deviceName.ifBlank { peer.deviceName })
                    val info = try {
                        client.fetchPublicInfo(updated.host, updated.port, expectedCertSha256 = updated.certSha256)
                    } catch (_: Exception) {
                        continue
                    }
                    store.savePeer(updated)
                    reachablePeers.add(updated to info)
                }
            }

            if (reachablePeers.isEmpty()) return

            var didAnySync = false
            var allSucceeded = reachablePeers.size == peers.size
            for ((peer, info) in reachablePeers) {
                if (isCancelled() || !isWifiOrHotspotActive(appCtx)) return
                val prevStamp = lastPcStamps[peer.deviceId]
                val stampChanged = info.syncStamp.isNotBlank() && info.syncStamp != prevStamp
                if (localChangeDirty || prevStamp == null || stampChanged) {
                    didAnySync = true
                    val ok = runSyncForPeerLocked(
                        appCtx,
                        peer.copy(deviceName = info.deviceName.ifBlank { peer.deviceName }),
                        showIdleErrors = false,
                        isBackground = true,
                    )
                    if (!ok) allSucceeded = false
                }
            }
            if (didAnySync && allSucceeded && !isCancelled() && localChangeSeq.get() == seqAtStart) {
                localChangeDirty = false
            }
        } finally {
            activeSyncIsBackground = false
            syncRunning.set(false)
        }
    }

    /**
     * Returns true when a local Wi-Fi/Ethernet network is connected OR the phone's own mobile
     * hotspot (SoftAP / tethering interface) is active.
     */
    internal fun isWifiOrHotspotActive(context: Context): Boolean {
        val appCtx = context.applicationContext
        val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null) {
            try {
                val activeCaps = cm.activeNetwork?.let(cm::getNetworkCapabilities)
                if (activeCaps != null && (
                        activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                            activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                        )
                ) {
                    return true
                }
            } catch (_: Exception) {
            }
            // Also scan all networks: local Wi-Fi without internet may not be the activeNetwork.
            try {
                @Suppress("DEPRECATION")
                for (net in cm.allNetworks) {
                    val caps = cm.getNetworkCapabilities(net) ?: continue
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    ) {
                        return true
                    }
                }
            } catch (_: Exception) {
            }
        }
        if (isMobileHotspotEnabled(appCtx)) return true
        return hasActiveLocalNetworkInterface()
    }

    private fun isMobileHotspotEnabled(appContext: Context): Boolean {
        val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return false
        try {
            val method = wifi.javaClass.getDeclaredMethod("isWifiApEnabled")
            method.isAccessible = true
            if (method.invoke(wifi) as? Boolean == true) return true
        } catch (_: Throwable) {
        }
        try {
            val method = wifi.javaClass.getDeclaredMethod("getWifiApState")
            method.isAccessible = true
            val state = method.invoke(wifi) as? Int
            if (state == WIFI_AP_STATE_ENABLED) return true
        } catch (_: Throwable) {
        }
        return false
    }

    private fun hasActiveLocalNetworkInterface(): Boolean {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return false
            var found = false
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                val matched = try {
                    val name = iface.name.orEmpty()
                    val isUp = iface.isUp
                    val isLoopback = iface.isLoopback
                    var hasSiteLocalIpv4 = false
                    if (isUp && !isLoopback && LanSyncSchedule.isLocalNetworkInterfaceName(name)) {
                        val addrs = iface.inetAddresses
                        while (addrs.hasMoreElements()) {
                            val addr = addrs.nextElement()
                            if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                                hasSiteLocalIpv4 = true
                                break
                            }
                        }
                    }
                    LanSyncSchedule.shouldCountInterface(
                        name = name,
                        isUp = isUp,
                        isLoopback = isLoopback,
                        hasSiteLocalIpv4 = hasSiteLocalIpv4,
                    )
                } catch (_: Exception) {
                    false
                }
                if (matched) {
                    found = true
                    break
                }
            }
            found
        } catch (_: Exception) {
            false
        }
    }

    private const val WIFI_AP_STATE_ENABLED = 13
}
