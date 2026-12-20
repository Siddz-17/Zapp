package dev.zapp.android.net

import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.InputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class Decision(val accepted: Boolean, val always: Boolean = false)

/** What the server needs from the rest of the app. */
interface ReceiverHost {
    val me: Device
    fun isTrusted(id: String): Boolean
    fun trust(d: Device)
    /** Show the offer to the user. Complete the deferred with their decision. */
    fun ask(offerId: String, offer: Offer): CompletableDeferred<Decision>
    fun offerClosed(offerId: String)
    fun sessionStarted(s: ZappServer.Session)
    fun progress(s: ZappServer.Session, itemId: String, bytes: Long, total: Long)
    fun itemReceived(s: ZappServer.Session, item: OfferItem, target: Saver.Target?)
    fun sessionDone(s: ZappServer.Session)
    fun sessionCancelled(s: ZappServer.Session)
}

/** Zapp receiver on the phone. Runs while the app is open, like a walkie-talkie. */
class ZappServer(private val host: ReceiverHost, private val saver: Saver) : NanoHTTPD(0) {

    class Session(val id: String, val token: String, val sender: Device, val items: List<OfferItem>) {
        val photoBatch = java.time.LocalDateTime.now()
            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm-ss", java.util.Locale.ROOT)) +
            " - " + id.take(8)
        val received: MutableSet<String> = ConcurrentHashMap.newKeySet()
        @Volatile var done = false
    }

    private val sessions = ConcurrentHashMap<String, Session>()
    private val random = SecureRandom()

    override fun serve(session: IHTTPSession): Response {
        val path = session.uri ?: ""
        if (!path.startsWith(API)) return json(404, JSONObject().put("error", "not found"))
        val route = path.removePrefix(API).split('/').filter { it.isNotEmpty() }
        return try {
            when {
                session.method == Method.GET && route == listOf("info") ->
                    json(200, host.me.toJson().put("v", 1))
                session.method == Method.POST && route == listOf("offer") -> offer(session)
                session.method == Method.PUT && route.size == 3 && route[0] == "upload" -> upload(session, route[1], route[2])
                session.method == Method.POST && route.size == 2 && route[0] == "done" -> done(session, route[1])
                session.method == Method.POST && route.size == 2 && route[0] == "cancel" -> cancel(session, route[1])
                else -> json(404, JSONObject().put("error", "not found"))
            }
        } catch (e: Exception) {
            json(500, JSONObject().put("error", e.message ?: "error"))
        }
    }

    private fun offer(http: IHTTPSession): Response {
        val len = http.headers["content-length"]?.toLongOrNull() ?: -1
        if (len <= 0 || len > MAX_OFFER_BYTES) return json(400, JSONObject().put("error", "bad length"))
        val body = readExactly(http.inputStream, len.toInt()).toString(Charsets.UTF_8)
        val offer = Offer.parse(body) ?: return json(400, JSONObject().put("error", "invalid offer"))

        val decision = if (host.isTrusted(offer.sender.id)) Decision(true) else {
            val offerId = UUID.randomUUID().toString()
            val deferred = host.ask(offerId, offer)
            val d = runBlocking { withTimeoutOrNull(60_000) { deferred.await() } }
            if (d == null) host.offerClosed(offerId)
            d ?: return json(200, JSONObject().put("accepted", false).put("reason", "timeout"))
        }
        if (!decision.accepted) return json(200, JSONObject().put("accepted", false).put("reason", "declined"))
        if (decision.always) host.trust(offer.sender)

        val tokenBytes = ByteArray(24).also { random.nextBytes(it) }
        val s = Session(UUID.randomUUID().toString(), tokenBytes.joinToString("") { "%02x".format(it) }, offer.sender, offer.items)
        sessions[s.id] = s
        host.sessionStarted(s)
        for (item in s.items) if (!item.isFile) { s.received += item.id; host.itemReceived(s, item, null) }
        val res = json(200, JSONObject().put("accepted", true).put("sessionId", s.id).put("token", s.token))
        if (s.items.none { it.isFile }) finish(s)
        return res
    }

    private fun auth(http: IHTTPSession, sid: String): Session? {
        val s = sessions[sid] ?: return null
        val tok = http.headers["x-zapp-token"] ?: return null
        return if (MessageDigest.isEqual(tok.toByteArray(), s.token.toByteArray())) s else null
    }

    private fun upload(http: IHTTPSession, sid: String, itemId: String): Response {
        val s = auth(http, sid) ?: return json(401, JSONObject().put("error", "bad session or token"))
        val item = s.items.firstOrNull { it.id == itemId && it.isFile } ?: return json(404, JSONObject().put("error", "no item"))
        if (itemId in s.received) return json(409, JSONObject().put("error", "already received"))
        val len = http.headers["content-length"]?.toLongOrNull()
        if (len != item.size) return json(422, JSONObject().put("error", "size mismatch"))

        val target = saver.create(item.name, item.mime, s.photoBatch)
        val md = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        var lastEmit = 0L
        try {
            val buf = ByteArray(64 * 1024)
            val input = http.inputStream
            while (bytes < item.size) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), item.size - bytes).toInt())
                if (n < 0) break
                target.out.write(buf, 0, n)
                md.update(buf, 0, n)
                bytes += n
                val now = System.currentTimeMillis()
                if (now - lastEmit > 120) { lastEmit = now; host.progress(s, itemId, bytes, item.size) }
            }
            target.out.close()
        } catch (e: Exception) {
            saver.discard(target)
            return json(422, JSONObject().put("error", "transfer interrupted"))
        }
        val digest = md.digest().joinToString("") { "%02x".format(it) }
        if (bytes != item.size || (item.sha256 != null && digest != item.sha256)) {
            saver.discard(target)
            return json(422, JSONObject().put("error", "size or hash mismatch"))
        }
        saver.commit(target)
        s.received += itemId
        host.progress(s, itemId, bytes, item.size)
        host.itemReceived(s, item, target)
        return json(200, JSONObject().put("ok", true))
    }

    private fun done(http: IHTTPSession, sid: String): Response {
        val s = auth(http, sid) ?: return json(401, JSONObject().put("error", "bad session or token"))
        finish(s)
        return json(200, JSONObject().put("ok", true))
    }

    private fun cancel(http: IHTTPSession, sid: String): Response {
        val s = auth(http, sid) ?: return json(401, JSONObject().put("error", "bad session or token"))
        sessions.remove(sid)
        host.sessionCancelled(s)
        return json(200, JSONObject().put("ok", true))
    }

    private fun finish(s: Session) {
        if (s.done) return
        s.done = true
        host.sessionDone(s)
        // Clients still POST /done after inline-only offers.
        if (s.items.any { it.isFile }) sessions.remove(s.id)
        else android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ sessions.remove(s.id) }, 60000)
    }

    private fun readExactly(input: InputStream, n: Int): ByteArray {
        val out = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(out, off, n - off)
            if (r < 0) break
            off += r
        }
        return out.copyOf(off)
    }

    private fun json(code: Int, obj: JSONObject): Response =
        NanoHTTPD.newFixedLengthResponse(status(code), "application/json", obj.toString()).also {
            // If we answer without reading an upload body, don't let the connection be reused.
            if (code != 200) it.addHeader("Connection", "close")
        }

    private fun status(code: Int) = object : Response.IStatus {
        override fun getRequestStatus() = code
        override fun getDescription() = "$code " + when (code) {
            200 -> "OK"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 404 -> "Not Found"
            409 -> "Conflict"; 422 -> "Unprocessable Entity"; else -> "Error"
        }
    }
}
