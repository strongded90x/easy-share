package com.easyshare.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.InetAddress

/** A device that is ready to receive apps. */
data class Peer(val name: String, val host: String, val port: Int)

/** Announces this device on the local network while it waits for apps (mDNS / DNS-SD). */
class ServiceAdvertiser(context: Context) {
    private val nsd: NsdManager? = runCatching {
        context.applicationContext.getSystemService(NsdManager::class.java)
    }.getOrNull()
    private var listener: NsdManager.RegistrationListener? = null

    fun register(name: String, port: Int) {
        unregister()
        val info = NsdServiceInfo().apply {
            serviceName = name.take(60)
            serviceType = Protocol.SERVICE_TYPE
            setPort(port)
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
        }
        try {
            nsd?.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
            listener = l
        } catch (_: Exception) {
            // Discovery is a convenience: the sender can still type the IP address.
        }
    }

    fun unregister() {
        val l = listener ?: return
        listener = null
        runCatching { nsd?.unregisterService(l) }
    }
}

/** Finds devices that have the "Receive" screen open. All state changes happen on the main thread. */
class PeerDiscovery(context: Context) {
    private val nsd: NsdManager? = runCatching {
        context.applicationContext.getSystemService(NsdManager::class.java)
    }.getOrNull()
    private val wifi: WifiManager? = runCatching {
        context.applicationContext.getSystemService(WifiManager::class.java)
    }.getOrNull()
    private val main = Handler(Looper.getMainLooper())

    private val _peers = MutableStateFlow<List<Peer>>(emptyList())
    val peers: StateFlow<List<Peer>> = _peers.asStateFlow()

    private val _failed = MutableStateFlow(false)
    val failed: StateFlow<Boolean> = _failed.asStateFlow()

    private var listener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private val toResolve = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private val found = LinkedHashMap<String, Peer>()

    fun start() {
        if (listener != null) return
        val manager = nsd ?: run { _failed.value = true; return }
        _failed.value = false
        found.clear()
        publish()
        multicastLock = runCatching {
            wifi?.createMulticastLock("EasyShare:discovery")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                main.post {
                    if (listener === this) {
                        listener = null
                        _failed.value = true
                    }
                }
            }
            override fun onServiceFound(info: NsdServiceInfo) {
                main.post { if (listener === this) enqueue(info) }
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                main.post {
                    if (listener === this && found.remove(info.serviceName) != null) publish()
                }
            }
        }
        listener = l
        try {
            manager.discoverServices(Protocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l)
        } catch (_: Exception) {
            listener = null
            _failed.value = true
        }
    }

    fun stop() {
        val l = listener
        listener = null
        toResolve.clear()
        main.removeCallbacksAndMessages(null)
        resolving = false
        if (l != null) runCatching { nsd?.stopServiceDiscovery(l) }
        multicastLock?.let { runCatching { if (it.isHeld) it.release() } }
        multicastLock = null
    }

    fun restart() {
        stop()
        start()
    }

    private fun enqueue(info: NsdServiceInfo) {
        toResolve.removeAll { it.serviceName == info.serviceName }
        toResolve.addLast(info)
        resolveNext()
    }

    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolving || listener == null) return
        val info = toResolve.removeFirstOrNull() ?: return
        val manager = nsd ?: return
        resolving = true
        val owner = listener
        val resolveListener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                main.post {
                    if (listener !== owner) return@post
                    resolving = false
                    if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE) {
                        main.postDelayed({ if (listener === owner) enqueue(info) }, 400)
                    }
                    resolveNext()
                }
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                main.post {
                    if (listener !== owner) return@post
                    resolving = false
                    val host = hostOf(serviceInfo)
                    if (host != null) {
                        found[serviceInfo.serviceName] = Peer(serviceInfo.serviceName, host, serviceInfo.port)
                        publish()
                    }
                    resolveNext()
                }
            }
        }
        try {
            manager.resolveService(info, resolveListener)
        } catch (_: Exception) {
            resolving = false
            main.post { resolveNext() }
        }
    }

    private fun hostOf(info: NsdServiceInfo): String? {
        val addresses: List<InetAddress> = if (Build.VERSION.SDK_INT >= 34) {
            info.hostAddresses
        } else {
            @Suppress("DEPRECATION")
            listOfNotNull(info.host)
        }
        val best = addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull()
        return best?.hostAddress
    }

    private fun publish() {
        _peers.value = found.values.toList()
    }
}
