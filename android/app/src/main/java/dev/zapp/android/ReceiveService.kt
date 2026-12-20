package dev.zapp.android

import android.app.*
import android.content.Intent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

/** Keeps the existing receiver reachable only while the user has enabled it. */
class ReceiveService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val core get() = (application as ZappApp).core
    private val manager get() = getSystemService(NotificationManager::class.java)

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        manager.createNotificationChannel(NotificationChannel("receive", "Receive files", NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel("offers", "Incoming transfers", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .setAction("receive"), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0, Intent(this, ReceiveService::class.java)
            .setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        startForeground(51, Notification.Builder(this, "receive")
            .setSmallIcon(R.drawable.ic_launcher_foreground).setContentTitle("Zapp is ready to receive")
            .setContentText("Visible to devices on this network").setContentIntent(open)
            .setOngoing(true).addAction(0, "Stop", stop).build())
        core.start()
        core.receiving.value = true
        scope.launch {
            core.incoming.collectLatest { offers ->
                if (offers.isEmpty()) manager.cancel(52)
                else manager.notify(52, Notification.Builder(this@ReceiveService, "offers")
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setContentTitle("Transfer from ${offers.first().offer.sender.name}")
                    .setContentText("Tap to accept or decline").setContentIntent(open).build())
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        manager.cancel(52)
        core.receiving.value = false
        core.stop()
        super.onDestroy()
    }
}
