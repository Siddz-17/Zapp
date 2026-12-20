package dev.zapp.android

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import dev.zapp.android.net.Decision
import dev.zapp.android.net.Device
import dev.zapp.android.net.Discovery
import dev.zapp.android.net.Offer
import dev.zapp.android.net.OfferItem
import dev.zapp.android.net.ReceiverHost
import dev.zapp.android.net.Received
import dev.zapp.android.net.Saver
import dev.zapp.android.net.ZappServer
import dev.zapp.android.net.Peer
import dev.zapp.android.net.connectLocal
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

data class IncomingOffer(val id: String, val offer: Offer, val deferred: CompletableDeferred<Decision>)

data class Inbound(val sessionId: String, val from: String, val bytes: Long, val total: Long)

sealed class CoreEvent {
    data class OpenUrls(val urls: List<String>) : CoreEvent()
    data class Toast(val text: String) : CoreEvent()
}

/** App-wide state: who we are, who's nearby, what's arriving. */
class ZappCore(private val app: Application) : ReceiverHost {
    private val prefs = app.getSharedPreferences("zapp", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())

    override val me: Device = Device(
        id = prefs.getString("id", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("id", it).apply() },
        name = prefs.getString("name", null)
            ?: Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() }
            ?: "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}",
        platform = "android",
    )

    val lastComputer get() = prefs.getString("computer", null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val direct = MutableStateFlow<Peer?>(null)
    private var heartbeat: Job? = null
    val receiving = MutableStateFlow(false)

    fun remember(peer: Peer) {
        if (peer.platform !in listOf("mac", "windows")) return
        prefs.edit().putString("computer", peer.id).putString("computerName", peer.name)
            .putString("address", "${peer.host}:${peer.port}").apply()
        scope.launch { reconnect() }
    }

    suspend fun connect(address: String): Peer {
        val peer = connectLocal(address.trim(), me, requireNotNull(server).listeningPort)
        direct.value = peer
        return peer
    }

    fun forgetComputer() {
        heartbeat?.cancel()
        direct.value = null
        prefs.edit().remove("computer").remove("computerName").remove("address").apply()
    }

    private fun reconnect() {
        heartbeat?.cancel()
        val port = server?.listeningPort ?: return
        val id = lastComputer ?: return
        heartbeat = scope.launch {
            while (isActive) {
                val found = discovery.peers.value.firstOrNull { it.id == id }
                val address = found?.let { "${it.host}:${it.port}" } ?: prefs.getString("address", null)
                if (address != null) {
                    val peer = runCatching { connectLocal(address, me, port, id) }.getOrNull()
                    ensureActive()
                    direct.value = peer
                    if (peer != null && address != prefs.getString("address", null))
                        prefs.edit().putString("address", address).apply()
                }
                delay(20000)
            }
        }
    }

    val computerName get() = prefs.getString("computerName", null) ?: "your computer"

    val discovery = Discovery(app, me)
    val peers = combine(discovery.peers, direct) { nearby, linked ->
        (listOfNotNull(linked) + nearby).distinctBy { it.id }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())
    private val saver = Saver(app)
    private var server: ZappServer? = null

    private val _incoming = MutableStateFlow<List<IncomingOffer>>(emptyList())
    val incoming: StateFlow<List<IncomingOffer>> = _incoming
    private val _received = MutableStateFlow<List<Received>>(emptyList())
    val received: StateFlow<List<Received>> = _received
    private val _inbound = MutableStateFlow<Inbound?>(null)
    val inbound: StateFlow<Inbound?> = _inbound
    private val _events = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<CoreEvent> = _events

    private val sessionUrls = HashMap<String, MutableList<String>>()

    private var users = 0
    @Synchronized
    fun start() {
        users++
        if (server != null) return
        val s = ZappServer(this, saver)
        s.start(60_000, true)
        server = s
        discovery.start(s.listeningPort)
        reconnect()
    }

    @Synchronized
    fun stop() {
        if (--users > 0) return
        heartbeat?.cancel()
        direct.value = null
        discovery.stop()
        server?.stop()
        server = null
        _incoming.value.forEach { it.deferred.complete(Decision(false)) }
        _incoming.value = emptyList()
        _inbound.value = null
    }

    /* ---------- trust ---------- */
    private fun trustedIds(): Set<String> = prefs.getStringSet("trusted", emptySet()) ?: emptySet()
    override fun isTrusted(id: String) = id in trustedIds()
    override fun trust(d: Device) { prefs.edit().putStringSet("trusted", trustedIds() + d.id).apply() }
    fun forgetTrusted() { prefs.edit().remove("trusted").apply() }
    val hasTrusted get() = trustedIds().isNotEmpty()

    /* ---------- offers ---------- */
    override fun ask(offerId: String, offer: Offer): CompletableDeferred<Decision> {
        val d = CompletableDeferred<Decision>()
        _incoming.update { it + IncomingOffer(offerId, offer, d) }
        return d
    }

    fun answer(offerId: String, decision: Decision) {
        val o = _incoming.value.firstOrNull { it.id == offerId } ?: return
        _incoming.update { list -> list.filterNot { it.id == offerId } }
        o.deferred.complete(decision)
    }

    override fun offerClosed(offerId: String) {
        _incoming.update { list -> list.filterNot { it.id == offerId } }
    }

    /* ---------- sessions ---------- */
    override fun sessionStarted(s: ZappServer.Session) {
        val total = s.items.filter { it.isFile }.sumOf { it.size }
        if (total > 0) _inbound.value = Inbound(s.id, s.sender.name, 0, total)
        sessionUrls[s.id] = mutableListOf()
    }

    override fun progress(s: ZappServer.Session, itemId: String, bytes: Long, total: Long) {
        val finished = s.items.filter { it.isFile && it.id in s.received }.sumOf { it.size }
        val cur = _inbound.value
        if (cur != null && cur.sessionId == s.id) _inbound.value = cur.copy(bytes = finished + bytes)
    }

    override fun itemReceived(s: ZappServer.Session, item: OfferItem, target: Saver.Target?) {
        val entry = Received(
            key = "${s.id}/${item.id}",
            from = s.sender.name,
            kind = item.kind,
            name = if (item.isFile) item.name else item.text.orEmpty(),
            mime = item.mime,
            size = item.size,
            uri = target?.uri,
            text = item.text,
        )
        _received.update { listOf(entry) + it }
        when (item.kind) {
            "text" -> main.post {
                app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Zapp", item.text))
                _events.tryEmit(CoreEvent.Toast("Text from ${s.sender.name} copied"))
            }
            "url" -> synchronized(sessionUrls) { sessionUrls[s.id]?.add(item.text.orEmpty()) }
        }
    }

    override fun sessionDone(s: ZappServer.Session) {
        if (_inbound.value?.sessionId == s.id) _inbound.value = null
        val urls = synchronized(sessionUrls) { sessionUrls.remove(s.id) }.orEmpty()
        if (s.received.isNotEmpty() && lastComputer == null) {
            peers.value.firstOrNull { it.id == s.sender.id }?.let { remember(it) }
        }
        val files = s.items.count { it.isFile && it.id in s.received }
        if (urls.isNotEmpty() && files == 0 && urls.size == s.items.size && urls.size <= 3) {
            _events.tryEmit(CoreEvent.OpenUrls(urls))
        } else if (files > 0) {
            _events.tryEmit(CoreEvent.Toast("$files item${if (files == 1) "" else "s"} from ${s.sender.name} saved"))
        }
    }

    override fun sessionCancelled(s: ZappServer.Session) {
        if (_inbound.value?.sessionId == s.id) _inbound.value = null
        synchronized(sessionUrls) { sessionUrls.remove(s.id) }
        _events.tryEmit(CoreEvent.Toast("${s.sender.name} stopped sending"))
    }
}
