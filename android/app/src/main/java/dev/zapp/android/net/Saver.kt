package dev.zapp.android.net

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.OutputStream

/**
 * Saves incoming files where people expect them: photos in Pictures/Zapp, videos in Movies/Zapp,
 * everything else in Download/Zapp. Files stay "pending" (invisible to other apps) until verified.
 */
class Saver(private val context: Context) {

    class Target(val uri: Uri, val out: OutputStream, internal val file: File?)

    fun create(name: String, mime: String): Target {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= 29) {
            val (collection, dir) = when {
                mime.startsWith("image/") -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_PICTURES
                mime.startsWith("video/") -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_MOVIES
                else -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_DOWNLOADS
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/Zapp")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values) ?: error("Could not create $name")
            val out = resolver.openOutputStream(uri) ?: error("Could not open $name")
            return Target(uri, out, null)
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Zapp").apply { mkdirs() }
            val file = unique(dir, name)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            return Target(uri, file.outputStream(), file)
        }
    }

    fun commit(t: Target) {
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            context.contentResolver.update(t.uri, v, null, null)
        } else t.file?.let {
            android.media.MediaScannerConnection.scanFile(context, arrayOf(it.absolutePath), null, null)
        }
    }

    fun discard(t: Target) {
        runCatching { t.out.close() }
        if (t.file != null) t.file.delete() else runCatching { context.contentResolver.delete(t.uri, null, null) }
    }

    private fun unique(dir: File, name: String): File {
        var f = File(dir, name)
        val stem = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "").let { if (it.isEmpty() || it == name) "" else ".$it" }
        var i = 1
        while (f.exists()) { f = File(dir, "$stem ($i)$ext"); i++ }
        return f
    }
}
