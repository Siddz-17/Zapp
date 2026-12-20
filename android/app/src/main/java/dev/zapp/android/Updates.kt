package dev.zapp.android

import android.app.AlertDialog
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
        val tag = withContext(Dispatchers.IO) {
            runCatching {
                val conn = URL("https://api.github.com/repos/Siddz-17/Zapp/releases/latest").openConnection()
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                JSONObject(conn.getInputStream().bufferedReader().use { it.readText() }).getString("tag_name")
            }.getOrNull()
        } ?: return@launch
        val build = Regex("""v1\.1\.(\d+)""").matchEntire(tag)?.groupValues?.get(1)?.toIntOrNull() ?: return@launch
        if (build <= installed.versionCode || !hasWindowFocus()) return@launch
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
