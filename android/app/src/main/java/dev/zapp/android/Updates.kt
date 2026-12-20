package dev.zapp.android

import android.app.*
import android.app.job.*
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.net.URL

private const val releases = "https://github.com/Siddz-17/Zapp/releases"

@Suppress("DEPRECATION")
fun MainActivity.checkUpdate() {
    lifecycleScope.launch {
        val installed = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
        val build = availableBuild(installed.versionCode) ?: return@launch
        if (isFinishing || isDestroyed || !hasWindowFocus()) return@launch
        val tag = "v1.1.$build"
        AlertDialog.Builder(this@checkUpdate).setTitle("Zapp $tag is available")
            .setMessage("Download the update and continue in Android’s installer?")
            .setNegativeButton("Later", null)
            .setPositiveButton("Update") { _, _ ->
                lifecycleScope.launch {
                    try {
                        val apk = withContext(Dispatchers.IO) {
                            val file = File(cacheDir, "updates/Zapp-$build.apk")
                            file.parentFile?.mkdirs()
                            val conn = URL("$releases/download/$tag/Zapp-android.apk").openConnection()
                            conn.connectTimeout = 10000
                            conn.readTimeout = 60000
                            conn.getInputStream().use { input -> file.outputStream().use { input.copyTo(it) } }
                            val info = packageManager.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNATURES)
                            check(info != null && info.packageName == packageName && info.versionCode == build &&
                                !installed.signatures.isNullOrEmpty() && installed.signatures.contentEquals(info.signatures))
                            file
                        }
                        val uri = FileProvider.getUriForFile(this@checkUpdate, "$packageName.files", apk)
                        startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    } catch (e: Exception) {
                        Toast.makeText(this@checkUpdate, "Could not verify or open update", Toast.LENGTH_LONG).show()
                    }
                }
            }.show()
    }
}

private suspend fun availableBuild(current: Int): Int? = withContext(Dispatchers.IO) {
    runCatching {
        val conn = URL("https://api.github.com/repos/Siddz-17/Zapp/releases/latest").openConnection()
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        val tag = JSONObject(conn.getInputStream().bufferedReader().use { it.readText() }).getString("tag_name")
        Regex("""v1\.1\.(\d+)""").matchEntire(tag)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > current }
    }.getOrNull()
}

class UpdateCheck : JobService() {
    private var check: Job? = null

    @Suppress("DEPRECATION")
    override fun onStartJob(params: JobParameters): Boolean {
        val manager = getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return false
        check = CoroutineScope(Dispatchers.Main).launch {
            val build = availableBuild(packageManager.getPackageInfo(packageName, 0).versionCode)
            if (build != null) {
                manager.createNotificationChannel(NotificationChannel("updates", "App updates", NotificationManager.IMPORTANCE_LOW))
                val open = PendingIntent.getActivity(this@UpdateCheck, 0,
                    Intent(this@UpdateCheck, MainActivity::class.java).setAction(Intent.ACTION_MAIN),
                    PendingIntent.FLAG_IMMUTABLE)
                manager.notify(42, Notification.Builder(this@UpdateCheck, "updates")
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setContentTitle("Zapp 1.1.$build is ready")
                    .setContentText("Tap to update").setOnlyAlertOnce(true)
                    .setContentIntent(open).setAutoCancel(true).build())
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        check?.cancel()
        return false
    }

    companion object {
        fun schedule(app: Application) {
            val scheduler = app.getSystemService(JobScheduler::class.java)
            if (scheduler.getPendingJob(42) == null) {
                scheduler.schedule(JobInfo.Builder(42, ComponentName(app, UpdateCheck::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(15 * 60 * 1000L).build())
            }
        }
    }
}
