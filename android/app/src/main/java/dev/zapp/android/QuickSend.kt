package dev.zapp.android

import android.app.*
import android.content.Intent
import android.net.Uri
import android.os.*
import android.widget.Toast
import androidx.core.content.IntentCompat
import dev.zapp.android.net.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** One explicit Share action owns the URI grants and gyro until sent, cancelled or expired. */
class QuickSend : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val core get() = (application as ZappApp).core
    private val notices get() = getSystemService(NotificationManager::class.java)
    private val flick = CompletableDeferred<Unit>()
    private val detector by lazy { FlickDetector(this) { trigger() } }
    private var active = false
    private var armed = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent, flags: Int, startId: Int): Int {
        when {
            intent.action == "cancel" -> stopSelf()
            intent.action == "send" -> trigger()
            active -> toast("Finish the current share first")
            else -> {
                notices.createNotificationChannel(NotificationChannel("share", "Quick share", NotificationManager.IMPORTANCE_DEFAULT))
                startForeground(41, notice("Finding ${core.computerName}…"))
                active = true
                core.start()
                scope.launch {
                    try {
                        transfer(intent)
                        toast("Sent to ${core.computerName}")
                    } catch (e: TimeoutCancellationException) {
                        toast(if (armed) "Flick expired" else "Computer unavailable. Check Wi-Fi and Zapp.")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        toast(e.message ?: "Share failed")
                    } finally {
                        stopSelf()
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun transfer(intent: Intent) {
        val client = ZappClient(applicationContext)
        val id = requireNotNull(core.lastComputer)
        val uris = IntentCompat.getParcelableArrayListExtra(intent, "uris", Uri::class.java).orEmpty()
        val picks = withContext(Dispatchers.IO) {
            if (uris.isEmpty()) listOf(Pick.Text(requireNotNull(intent.getStringExtra("text"))))
            else uris.map { client.describe(it) }
        }
        val peer = withTimeout(12000) {
            core.discovery.peers.first { peers -> peers.any { it.id == id } }.first { it.id == id }
        }
        armed = true
        update("Flick to send ${picks.size} to ${peer.name}")
        toast("Flick to send to ${peer.name}")
        detector.start()
        val expiry = scope.launch {
            delay(20000)
            if (armed) {
                toast("Flick expired")
                stopSelf()
            }
        }
        client.send(peer, core.me, picks, beforeOffer = {
            flick.await()
            expiry.cancel()
            check(core.discovery.peers.value.any { it.id == id && it.host == peer.host && it.port == peer.port }) {
                "Computer disconnected"
            }
        }) { event ->
            when (event) {
                SendEvent.Waiting -> update("Waiting for ${peer.name}")
                SendEvent.Accepted -> update("Sending to ${peer.name}")
                else -> Unit
            }
        }
    }

    private fun trigger() {
        if (!armed) return
        armed = false
        detector.stop()
        update("Preparing transfer…")
        flick.complete(Unit)
    }

    private fun notice(message: String): Notification {
        fun action(name: String) = PendingIntent.getService(this, 0,
            Intent(this, QuickSend::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "share").setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Zapp").setContentText(message).setOnlyAlertOnce(true).setOngoing(true)
            .apply { if (armed) addAction(0, "Send", action("send")) }
            .addAction(0, "Cancel", action("cancel")).build()
    }

    private fun update(message: String) = notices.notify(41, notice(message))
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    override fun onTimeout(startId: Int, fgsType: Int) { stopSelf() }

    override fun onDestroy() {
        armed = false
        detector.stop()
        scope.cancel()
        if (active) core.stop()
        super.onDestroy()
    }
}
