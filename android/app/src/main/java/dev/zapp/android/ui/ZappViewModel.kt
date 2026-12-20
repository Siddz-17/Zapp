package dev.zapp.android.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.zapp.android.ZappApp
import dev.zapp.android.net.Decision
import dev.zapp.android.net.Peer
import dev.zapp.android.net.Pick
import dev.zapp.android.net.SendEvent
import dev.zapp.android.net.ZappClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed class SendState {
    data object Idle : SendState()
    data class Preparing(val index: Int, val count: Int, val name: String) : SendState()
    data class Waiting(val peer: String) : SendState()
    data class Sending(val peer: String, val fraction: Float) : SendState()
    data class Sent(val peer: String) : SendState()
    data class Failed(val message: String) : SendState()

    val busy get() = this is Preparing || this is Waiting || this is Sending
}

class ZappViewModel(app: Application) : AndroidViewModel(app) {
    val core = (app as ZappApp).core
    private val client = ZappClient(app)

    val me get() = core.me
    val peers = core.peers
    val incoming = core.incoming
    val received = core.received
    val inbound = core.inbound
    val events = core.events

    private val _picks = MutableStateFlow<List<Pick>>(emptyList())
    val picks: StateFlow<List<Pick>> = _picks

    private val _chosenId = MutableStateFlow<String?>(core.lastComputer)
    /** The chosen device, or the only one nearby. */
    val target: StateFlow<Peer?> = combine(peers, _chosenId) { list, id ->
        if (id == null) list.singleOrNull() else list.firstOrNull { it.id == id }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _send = MutableStateFlow<SendState>(SendState.Idle)
    val send: StateFlow<SendState> = _send
    private var sendJob: Job? = null

    fun forgetComputer() {
        core.forgetComputer()
        _chosenId.value = null
    }

    fun choose(peer: Peer) { _chosenId.value = peer.id; core.remember(peer) }

    fun addUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val described = withContext(Dispatchers.IO) { uris.mapNotNull { runCatching { client.describe(it) }.getOrNull() } }
            _picks.update { cur -> (cur + described.filter { d -> cur.none { it is Pick.FileUri && it.uri == d.uri } }).take(MAX_PICKS) }
            if (_send.value is SendState.Sent || _send.value is SendState.Failed) _send.value = SendState.Idle
        }
    }

    fun addText(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        _picks.update { (it + Pick.Text(t)).take(MAX_PICKS) }
        if (_send.value is SendState.Sent || _send.value is SendState.Failed) _send.value = SendState.Idle
    }

    fun remove(p: Pick) { _picks.update { it - p } }
    fun clear() { _picks.value = emptyList(); _send.value = SendState.Idle }

    val canFlick get() = _picks.value.isNotEmpty() && target.value != null && !_send.value.busy

    /** Flick! Sends everything picked to the target device. Returns false if not ready. */
    fun flick(): Boolean {
        val peer = target.value ?: return false
        val items = _picks.value
        if (items.isEmpty() || _send.value.busy) return false
        sendJob = viewModelScope.launch {
            try {
                client.send(peer, me, items) { ev ->
                    _send.value = when (ev) {
                        is SendEvent.Preparing -> SendState.Preparing(ev.index, ev.count, ev.name)
                        SendEvent.Waiting -> SendState.Waiting(peer.name)
                        SendEvent.Accepted -> SendState.Sending(peer.name, 0f)
                        is SendEvent.Progress -> SendState.Sending(peer.name, if (ev.total > 0) ev.bytes.toFloat() / ev.total else 1f)
                        SendEvent.Done -> SendState.Sent(peer.name)
                    }
                }
                core.remember(peer)
                _picks.value = emptyList()
                delay(2500)
                if (_send.value is SendState.Sent) _send.value = SendState.Idle
            } catch (e: kotlinx.coroutines.CancellationException) {
                _send.value = SendState.Idle
                throw e
            } catch (e: Exception) {
                _send.value = SendState.Failed(e.message ?: "Couldn't send")
            }
        }
        return true
    }

    fun cancelSend() { sendJob?.cancel() }

    fun answer(offerId: String, accept: Boolean, always: Boolean) = core.answer(offerId, Decision(accept, always))

    companion object { const val MAX_PICKS = 100 }
}
