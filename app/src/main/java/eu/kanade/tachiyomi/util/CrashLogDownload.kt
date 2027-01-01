package eu.kanade.tachiyomi.util

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Saves a crash log into the public Download folder so it can be picked up
 * with a file manager after the app dies, without going through the share
 * sheet. Returns the saved file name, or null when saving failed.
 */
object CrashLogDownload {

    fun fileName(prefix: String = "tachirust_crash"): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        return "${prefix}_$stamp.txt"
    }

    fun save(context: Context, name: String, write: (OutputStream) -> Unit): String? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveToMediaStore(context, name, write)
            } else {
                saveToPublicDownloads(name, write)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun saveToMediaStore(context: Context, name: String, write: (OutputStream) -> Unit): String? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        try {
            val stream = resolver.openOutputStream(uri) ?: error("No output stream for $uri")
            stream.use(write)
        } catch (e: Throwable) {
            // Don't leave a pending ghost file behind
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return name
    }

    @Suppress("DEPRECATION")
    private fun saveToPublicDownloads(name: String, write: (OutputStream) -> Unit): String? {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!dir.exists() && !dir.mkdirs()) return null
        val file = File(dir, name)
        try {
            FileOutputStream(file).use(write)
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
        return name
    }
}
