package io.github.panictitan.offlinelens.vision.export

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Zero-permission MediaStore & FileProvider image export engine for:
 * 1. High-resolution translated PNG snapshots saved directly to Downloads
 * 2. Shareable temporary PNG URIs for Android Share Sheet & Chrome Visual Web Search
 */
class MediaExportEngine(private val context: Context) {

    private fun currentTimestamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    /**
     * Saves a composited Bitmap as a high-resolution PNG directly to the Downloads folder via MediaStore.
     */
    suspend fun saveBitmapAsPng(bitmap: Bitmap, prefix: String = "OfflineLens"): Result<String> =
        withContext(Dispatchers.IO) {
            if (bitmap.isRecycled) {
                return@withContext Result.failure(IllegalStateException("Bitmap is recycled"))
            }
            val fileName = "${prefix}_${currentTimestamp()}.png"
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                        put(MediaStore.Downloads.MIME_TYPE, "image/png")
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val resolver = context.contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: return@withContext Result.failure(IllegalStateException("MediaStore Downloads insert failed"))

                    try {
                        resolver.openOutputStream(uri)?.use { out ->
                            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                        } ?: throw IllegalStateException("Unable to open MediaStore stream")

                        values.clear()
                        values.put(MediaStore.Downloads.IS_PENDING, 0)
                        resolver.update(uri, values, null, null)
                        Result.success(fileName)
                    } catch (e: Exception) {
                        runCatching { resolver.delete(uri, null, null) }
                        throw e
                    }
                } else {
                    val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                        ?.apply { if (!exists()) mkdirs() }
                        ?: return@withContext Result.failure(IllegalStateException("Downloads directory unavailable"))
                    val outFile = File(dir, fileName)
                    FileOutputStream(outFile).use { out ->
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                    Result.success(outFile.name)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed saving PNG snapshot", e)
                Result.failure(e)
            }
        }

    /**
     * Writes a composited Bitmap into app cache and returns a zero-permission FileProvider content URI
     * ready to pass into Android's system share sheet or Chrome visual image search intent.
     */
    suspend fun createShareablePngUri(bitmap: Bitmap, prefix: String = "OfflineLens"): Result<Uri> =
        withContext(Dispatchers.IO) {
            if (bitmap.isRecycled) {
                return@withContext Result.failure(IllegalStateException("Bitmap is recycled"))
            }
            try {
                val shareDir = File(context.cacheDir, "shared_media").apply {
                    if (!exists()) mkdirs()
                }
                val now = System.currentTimeMillis()
                shareDir.listFiles()?.forEach { oldFile ->
                    if (now - oldFile.lastModified() > 10 * 60 * 1000L) {
                        oldFile.delete()
                    }
                }
                val fileName = "${prefix}_${currentTimestamp()}.png"
                val outFile = File(shareDir, fileName)
                FileOutputStream(outFile).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                val contentUri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    outFile
                )
                Result.success(contentUri)
            } catch (e: Exception) {
                Log.e(TAG, "Failed creating shareable PNG URI", e)
                Result.failure(e)
            }
        }

    companion object {
        private const val TAG = "MediaExportEngine"
    }
}
