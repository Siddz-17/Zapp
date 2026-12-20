package dev.zapp.android.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

/** Announce our return port to a private LAN address when multicast is unavailable. */
suspend fun connectLocal(address: String, me: Device, returnPort: Int, expected: String? = null): Peer =
    withContext(Dispatchers.IO) {
        val host = address.substringBefore(':')
        val port = address.substringAfter(':', "").toIntOrNull() ?: 0
        require(host.matches(Regex("""\d{1,3}(\.\d{1,3}){3}""")) && port in 1024..65535 &&
            InetAddress.getByName(host).isSiteLocalAddress) { "Enter the private Wi-Fi address and port shown in Zapp" }
        val conn = URL("http://$host:$port$API/connect").openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 2500
            conn.readTimeout = 3000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            val bytes = me.toJson().put("port", returnPort).toString().toByteArray()
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            check(conn.responseCode == 200 && conn.contentLength in 1..4096) { "Update Zapp on the computer" }
            val data = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val id = data.getString("id")
            val platform = data.getString("platform")
            check(id.isNotBlank() && id != me.id && (expected == null || expected == id) &&
                platform in listOf("mac", "windows")) { "This is a different device" }
            Peer(id, data.getString("name").take(80), platform, host, port, "direct")
        } finally {
            conn.disconnect()
        }
    }
