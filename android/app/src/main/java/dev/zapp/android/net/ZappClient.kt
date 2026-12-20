package dev.zapp.android.net

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Something the user picked to send. */
sealed class Pick {
    data class FileUri(val uri: Uri, val name: String, val mime: String, val size: Long) : Pick()
    data class Text(val text: String) : Pick() {
        val isUrl get() = Regex("^https?://\\S+$", RegexOption.IGNORE_CASE).matches(text.trim())
    }
}

sealed class SendEvent {
    data class Preparing(val index: Int, val count: Int, val name: String) : SendEvent()
    data object Waiting : SendEvent()
    data object Accepted : SendEvent()
    data class Progress(val bytes: Long, val total: Long) : SendEvent()
    data object Done : SendEvent()
}

class SendException(message: String) : IOException(message)

class ZappClient(private val context: Context) {

    /** Reads name, size and type for a content Uri (from the photo picker, Files or a share intent). */
    fun describe(uri: Uri): Pick.FileUri {
        val cr = context.contentResolver
        var name = uri.lastPathSegment ?: "file"
        var size = -1L
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { c.getString(it)?.let { n -> name = n } }
                c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let { size = c.getLong(it) }
            }
        }
        val mime = cr.getType(uri) ?: "application/octet-stream"
        return Pick.FileUri(uri, sanitizeName(name), mime, size)
    }

    suspend fun send(peer: Peer, me: Device, picks: List<Pick>, beforeOffer: suspend () -> Unit = {}, onEvent: (SendEvent) -> Unit) = withContext(Dispatchers.IO) {
        // 1) prepare: hash every file first so the receiver can verify the original arrived intact
        val items = ArrayList<OfferItem>()
        val uris = HashMap<String, Uri>()
        picks.forEachIndexed { i, p ->
            ensureActive()
            val id = "i$i"
            when (p) {
                is Pick.Text -> items += OfferItem(id, if (p.isUrl) "url" else "text", text = p.text.trim())
                is Pick.FileUri -> {
                    onEvent(SendEvent.Preparing(i + 1, picks.size, p.name))
                    val (sha, size) = hash(p.uri)
                    items += OfferItem(id, "file", p.name, size, p.mime, sha)
                    uris[id] = p.uri
                }
            }
        }
        if (items.isEmpty()) throw SendException("Nothing to send")

        // 2) offer and wait for the other side to accept
        beforeOffer()
        ensureActive()
        onEvent(SendEvent.Waiting)
        val offerRes = post(peer, "/offer", Offer(me, items).toJson().toString(), readTimeoutMs = 75_000)
        if (!offerRes.optBoolean("accepted")) {
            throw SendException(when (offerRes.optString("reason")) {
                "timeout" -> "No answer from ${peer.name}"
                "busy" -> "${peer.name} is busy"
                else -> "${peer.name} declined"
            })
        }
        val sid = offerRes.getString("sessionId")
        val token = offerRes.getString("token")
        onEvent(SendEvent.Accepted)

        // 3) upload originals
        val total = items.filter { it.isFile }.sumOf { it.size }
        var sent = 0L
        try {
            for (item in items) {
                if (!item.isFile) continue
                ensureActive()
                upload(peer, sid, token, item, uris.getValue(item.id)) { n -> onEvent(SendEvent.Progress(sent + n, total)) }
                sent += item.size
            }
        } catch (e: Exception) {
            runCatching { post(peer, "/cancel/$sid", "", token = token) }
            throw e
        }
        post(peer, "/done/$sid", "", token = token)
        onEvent(SendEvent.Done)
    }

    private suspend fun hash(uri: Uri): Pair<String, Long> {
        val md = MessageDigest.getInstance("SHA-256")
        var size = 0L
        val input = context.contentResolver.openInputStream(uri) ?: throw SendException("Can't read a file")
        input.use {
            val buf = ByteArray(64 * 1024)
            while (true) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val n = it.read(buf)
                if (n < 0) break
                md.update(buf, 0, n); size += n
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) } to size
    }

    private suspend fun upload(peer: Peer, sid: String, token: String, item: OfferItem, uri: Uri, onBytes: (Long) -> Unit) {
        val conn = open(peer, "/upload/$sid/${item.id}", "PUT", token, readTimeoutMs = 120_000)
        conn.setRequestProperty("Content-Type", "application/octet-stream")
        conn.setFixedLengthStreamingMode(item.size)
        try {
            conn.outputStream.use { out ->
                context.contentResolver.openInputStream(uri)?.use { input ->
                    val buf = ByteArray(64 * 1024)
                    var n: Int
                    var done = 0L
                    var last = 0L
                    while (input.read(buf).also { n = it } >= 0) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        out.write(buf, 0, n); done += n
                        val now = System.currentTimeMillis()
                        if (now - last > 100) { last = now; onBytes(done) }
                    }
                    onBytes(done)
                } ?: throw SendException("Can't read ${item.name}")
            }
            val code = conn.responseCode
            if (code != 200) throw SendException("${item.name} didn't arrive ($code)")
        } finally {
            conn.disconnect()
        }
    }

    private fun post(peer: Peer, path: String, body: String, token: String? = null, readTimeoutMs: Int = 30_000): JSONObject {
        val conn = open(peer, path, "POST", token, readTimeoutMs)
        val bytes = body.toByteArray()
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setFixedLengthStreamingMode(bytes.size)
        try {
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val text = (if (code < 400) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code != 200) throw SendException("${peer.name} answered $code")
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun open(peer: Peer, path: String, method: String, token: String?, readTimeoutMs: Int): HttpURLConnection {
        val host = if (peer.host.contains(':')) "[${peer.host}]" else peer.host
        val conn = URL("http://$host:${peer.port}$API$path").openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.doOutput = true
        conn.connectTimeout = 8_000
        conn.readTimeout = readTimeoutMs
        conn.useCaches = false
        if (token != null) conn.setRequestProperty("X-Zapp-Token", token)
        return conn
    }
}
