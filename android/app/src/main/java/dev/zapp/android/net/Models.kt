package dev.zapp.android.net

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

const val API = "/zapp/v1"
const val SERVICE_TYPE = "_zapp._tcp"
const val MAX_ITEMS = 500
const val MAX_OFFER_BYTES = 2 * 1024 * 1024
const val MAX_TEXT = 256 * 1024

data class Device(val id: String, val name: String, val platform: String) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("platform", platform)
}

data class Peer(
    val id: String,
    val name: String,
    val platform: String,
    val host: String,
    val port: Int,
    val serviceName: String,
)

/** One entry of an offer. kind = "file" | "url" | "text" */
data class OfferItem(
    val id: String,
    val kind: String,
    val name: String = "",
    val size: Long = 0,
    val mime: String = "application/octet-stream",
    val sha256: String? = null,
    val text: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("kind", kind)
        if (kind == "file") {
            put("name", name); put("size", size); put("mime", mime)
            if (sha256 != null) put("sha256", sha256)
        } else put("text", text)
    }

    val isFile get() = kind == "file"
}

data class Offer(val sender: Device, val items: List<OfferItem>) {
    fun toJson(): JSONObject = JSONObject()
        .put("sender", sender.toJson())
        .put("items", JSONArray().apply { items.forEach { put(it.toJson()) } })

    val totalBytes get() = items.filter { it.isFile }.sumOf { it.size }

    companion object {
        private val SHA = Regex("^[0-9a-f]{64}$")

        /** Validate and clean an incoming offer. Returns null if it is malformed. */
        fun parse(body: String): Offer? = try {
            val o = JSONObject(body)
            val s = o.getJSONObject("sender")
            val sid = s.optString("id")
            if (sid.isEmpty() || sid.length > 100) null else {
                val arr = o.getJSONArray("items")
                if (arr.length() == 0 || arr.length() > MAX_ITEMS) null else {
                    val seen = HashSet<String>()
                    val items = ArrayList<OfferItem>()
                    var bad = false
                    for (i in 0 until arr.length()) {
                        val it = arr.getJSONObject(i)
                        val id = it.optString("id")
                        if (id.isEmpty() || id.length > 64 || !seen.add(id)) { bad = true; break }
                        when (it.optString("kind")) {
                            "file" -> {
                                val size = it.optLong("size", -1)
                                val sha = if (it.isNull("sha256")) null else it.optString("sha256").ifEmpty { null }
                                if (size < 0 || (sha != null && !SHA.matches(sha))) { bad = true; break }
                                items += OfferItem(id, "file", sanitizeName(it.optString("name")), size,
                                    it.optString("mime", "application/octet-stream").take(120), sha)
                            }
                            "url", "text" -> {
                                val text = it.optString("text")
                                if (text.isEmpty() || text.length > MAX_TEXT) { bad = true; break }
                                items += OfferItem(id, it.getString("kind"), text = text)
                            }
                            else -> { bad = true; break }
                        }
                    }
                    if (bad) null else Offer(
                        Device(sid, s.optString("name", "Unknown device").take(80), s.optString("platform", "unknown").take(20)),
                        items,
                    )
                }
            }
        } catch (e: Exception) {
            null
        }
    }
}

fun sanitizeName(raw: String): String {
    var base = raw.substringAfterLast('/').substringAfterLast('\\')
        .replace(Regex("[\\u0000-\\u001f<>:\"/\\\\|?*]"), "_").trim().trimStart('.')
    if (base.isEmpty()) base = "file"
    if (base.length > 180) {
        val ext = base.substringAfterLast('.', "").take(20)
        base = base.take(180 - ext.length - 1) + if (ext.isNotEmpty()) ".$ext" else ""
    }
    return base
}

/** Something received, shown in the Received sheet. */
data class Received(
    val key: String,
    val from: String,
    val kind: String, // file | url | text
    val name: String,
    val mime: String,
    val size: Long,
    val uri: Uri?,
    val text: String?,
    val time: Long = System.currentTimeMillis(),
)
