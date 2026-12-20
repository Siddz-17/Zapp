package dev.zapp.android.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.Inet4Address

/**
 * Advertises this phone as _zapp._tcp and finds Macs, PCs and other phones on the same network.
 * NsdManager can only resolve one service at a time on older Android versions, so resolves are queued.
 */
class Discovery(context: Context, private val me: Device) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    private val _peers = MutableStateFlow<List<Peer>>(emptyList())
    val peers: StateFlow<List<Peer>> = _peers

    private val found = LinkedHashMap<String, Peer>() // by service name
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var registeredName: String? = null
    private var lock: WifiManager.MulticastLock? = null
    private var regListener: NsdManager.RegistrationListener? = null
    private var discListener: NsdManager.DiscoveryListener? = null

    fun start(port: Int) = main.post {
        if (regListener != null) return@post
        lock = wifi.createMulticastLock("zapp-mdns").apply { setReferenceCounted(false); acquire() }

        val info = NsdServiceInfo().apply {
            serviceName = "${me.name} · ${me.id.take(6)}"
            serviceType = SERVICE_TYPE
            setPort(port)
            setAttribute("id", me.id)
            setAttribute("name", me.name)
            setAttribute("platform", me.platform)
            setAttribute("v", "1")
        }
        regListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(s: NsdServiceInfo) { registeredName = s.serviceName }
            override fun onRegistrationFailed(s: NsdServiceInfo, code: Int) { Log.w(TAG, "register failed $code") }
            override fun onServiceUnregistered(s: NsdServiceInfo) {}
            override fun onUnregistrationFailed(s: NsdServiceInfo, code: Int) {}
        }
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, regListener)

        discListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) { Log.w(TAG, "discovery failed $code") }
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
            override fun onServiceFound(s: NsdServiceInfo) = main.post {
                if (s.serviceName == registeredName) return@post
                queue.addLast(s); next()
            }.let {}
            override fun onServiceLost(s: NsdServiceInfo) = main.post {
                if (found.remove(s.serviceName) != null) publish()
            }.let {}
        }
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discListener)
    }

    private fun next() {
        if (resolving) return
        val s = queue.removeFirstOrNull() ?: return
        resolving = true
        @Suppress("DEPRECATION")
        nsd.resolveService(s, object : NsdManager.ResolveListener {
            override fun onServiceResolved(r: NsdServiceInfo) = main.post {
                resolving = false
                val attrs = r.attributes
                fun attr(k: String) = attrs[k]?.let { String(it, Charsets.UTF_8) }
                val id = attr("id")
                val host = hostOf(r)
                if (id != null && id != me.id && host != null) {
                    found[r.serviceName] = Peer(id, attr("name") ?: r.serviceName, attr("platform") ?: "unknown", host, r.port, r.serviceName)
                    publish()
                }
                next()
            }.let {}

            override fun onResolveFailed(s2: NsdServiceInfo, code: Int) = main.post {
                resolving = false
                if (code == NsdManager.FAILURE_ALREADY_ACTIVE) main.postDelayed({ queue.addLast(s2); next() }, 300)
                next()
            }.let {}
        })
    }

    @Suppress("DEPRECATION")
    private fun hostOf(r: NsdServiceInfo): String? {
        if (Build.VERSION.SDK_INT >= 34) {
            r.hostAddresses.firstOrNull { it is Inet4Address }?.let { return it.hostAddress }
        }
        return r.host?.hostAddress
    }

    private fun publish() {
        // de-duplicate by device id (a computer may briefly appear under two service names)
        _peers.value = found.values.groupBy { it.id }.map { it.value.last() }.sortedBy { it.name.lowercase() }
    }

    fun stop() = main.post {
        regListener?.let { runCatching { nsd.unregisterService(it) } }
        discListener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        regListener = null; discListener = null
        lock?.let { runCatching { it.release() } }; lock = null
        found.clear(); queue.clear(); resolving = false
        publish()
    }

    companion object { private const val TAG = "ZappDiscovery" }
}
