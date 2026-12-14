package com.scell.moonlight.sync

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import java.net.Inet4Address
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Discovers Moonlight Desktop PCs on local Wi-Fi via Android's built-in NsdManager (_moonlight._tcp.).
 */
class LanSyncDiscovery(context: Context) {
    companion object {
        const val SERVICE_TYPE = "_moonlight._tcp."
    }

    private val appContext = context.applicationContext
    private val nsd = appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var multicastLock: WifiManager.MulticastLock? = null

    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val resolveQueue = ConcurrentLinkedQueue<NsdServiceInfo>()
    private val resolving = AtomicBoolean(false)

    @Synchronized
    fun start(
        onFound: (DiscoveredPc) -> Unit,
        onLost: (String) -> Unit,
        onError: (String) -> Unit = {},
    ) {
        stop()
        val mgr = nsd ?: run {
            onError("Network service discovery unavailable on this device.")
            return
        }
        try {
            multicastLock = wifiManager?.createMulticastLock("moonlight-lan-sync")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                onError("Discovery start failed ($errorCode)")
                stop()
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                resolveQueue.add(serviceInfo)
                drainResolveQueue(onFound)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                onLost(serviceInfo.serviceName)
            }
        }
        discoveryListener = listener
        try {
            mgr.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            onError(e.message ?: "Failed to start Wi-Fi discovery")
            stop()
        }
    }

    private fun drainResolveQueue(onFound: (DiscoveredPc) -> Unit) {
        val mgr = nsd ?: return
        if (!resolving.compareAndSet(false, true)) return
        val next = resolveQueue.poll()
        if (next == null) {
            resolving.set(false)
            return
        }
        @Suppress("DEPRECATION")
        try { mgr.resolveService(
            next,
            object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    resolving.set(false)
                    if (resolveQueue.isNotEmpty()) drainResolveQueue(onFound)
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    try {
                        val host = resolveHostAddress(serviceInfo)
                        val port = serviceInfo.port
                        if (!host.isNullOrBlank() && port > 0) {
                            val attrs = serviceInfo.attributes
                            val deviceId = attrs["deviceId"]?.toString(Charsets.UTF_8).orEmpty()
                            val deviceName = attrs["deviceName"]?.toString(Charsets.UTF_8)
                                ?.ifBlank { serviceInfo.serviceName }
                                ?: serviceInfo.serviceName
                            val certPrefix = attrs["cert"]?.toString(Charsets.UTF_8).orEmpty()
                            onFound(
                                DiscoveredPc(
                                    serviceName = serviceInfo.serviceName,
                                    deviceId = deviceId,
                                    deviceName = deviceName,
                                    host = host,
                                    port = port,
                                    certPrefix = certPrefix,
                                ),
                            )
                        }
                    } finally {
                        resolving.set(false)
                        if (resolveQueue.isNotEmpty()) drainResolveQueue(onFound)
                    }
                }
            },
        ) } catch (_: Exception) {
            // e.g. "listener already in use": without this the queue would stay locked and discovery would silently die.
            resolving.set(false)
            if (resolveQueue.isNotEmpty()) drainResolveQueue(onFound)
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveHostAddress(info: NsdServiceInfo): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val addrs = info.hostAddresses
            val ipv4 = addrs.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            if (ipv4 != null) return ipv4.hostAddress
            val any = addrs.firstOrNull { !it.isLoopbackAddress }
            if (any != null) return any.hostAddress
        }
        return info.host?.hostAddress
    }

    @Synchronized
    fun stop() {
        resolveQueue.clear()
        discoveryListener?.let {
            try {
                nsd?.stopServiceDiscovery(it)
            } catch (_: Exception) {
            }
        }
        discoveryListener = null
        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        } catch (_: Exception) {
        }
        multicastLock = null
    }
}
