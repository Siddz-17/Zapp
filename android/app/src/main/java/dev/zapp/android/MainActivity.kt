package dev.zapp.android

import android.Manifest
import android.app.NotificationManager
import android.content.ClipData
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import dev.zapp.android.ui.ZappScreen
import dev.zapp.android.ui.ZappTheme
import dev.zapp.android.ui.ZappViewModel

class MainActivity : ComponentActivity() {
    private val vm: ZappViewModel by viewModels()

    private var pending: Intent? = null
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        dispatchShare()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            if (intent.action == Intent.ACTION_MAIN) checkUpdate()
            else pending = intent
        }
        if (Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        }
        setContent { ZappTheme { ZappScreen(vm) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_MAIN) checkUpdate() else pending = intent
    }

    override fun onPostResume() {
        super.onPostResume()
        val core = (application as ZappApp).core
        if (pending?.action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE) && core.lastComputer != null && Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        else dispatchShare()
    }

    private fun dispatchShare() {
        val share = pending ?: return
        pending = null
        val uris = when (share.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(share, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(share, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return
        }.distinct()
        val text = share.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        if (uris.isEmpty() && text.isEmpty()) return
        if (uris.any { it.scheme != "content" || it.authority == "$packageName.files" }) return
        val core = (application as ZappApp).core
        if (core.lastComputer != null && uris.size <= ZappViewModel.MAX_PICKS &&
            vm.picks.value.isEmpty() && !vm.send.value.busy && FlickDetector(this) {}.available &&
            getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        ) {
            val job = Intent(this, QuickSend::class.java).putExtra("text", text)
                .putParcelableArrayListExtra("uris", ArrayList(uris))
            if (uris.isNotEmpty()) {
                job.clipData = ClipData.newRawUri("Zapp", uris.first()).apply {
                    uris.drop(1).forEach { addItem(ClipData.Item(it)) }
                }
                job.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (runCatching { startForegroundService(job) }.isSuccess) {
                moveTaskToBack(true)
                return
            }
        }
        if (uris.isEmpty()) vm.addText(text) else vm.addUris(uris)
    }
}
