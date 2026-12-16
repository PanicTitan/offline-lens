package io.github.panictitan.offlinelens.data

import android.content.Context
import android.net.Uri
import android.util.Log
import io.github.panictitan.offlinelens.domain.model.OptionalModelKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Manages local offline storage, easy 1-tap streaming downloads, and zero-permission
 * Storage Access Framework (SAF) imports for optional .tflite and .litertlm models.
 * Once stored in app-private filesDir/models/, all engines run 100% offline.
 */
class LocalModelManager(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val activeCalls = ConcurrentHashMap<OptionalModelKind, Call>()

    val modelsDir: File
        get() = File(context.filesDir, "models").apply { if (!exists()) mkdirs() }

    fun getLocalFileIfInstalled(kind: OptionalModelKind, savedPath: String?): File? {
        val candidate = savedPath?.let(::File) ?: File(modelsDir, kind.defaultFileName)
        return candidate.takeIf { it.exists() && it.length() > 1024L }
    }

    /**
     * Streams a model file directly from [url] (or the kind's official default URL) into
     * app-private storage using an atomic .part -> final rename so partial downloads never
     * corrupt offline inference.
     */
    suspend fun downloadModel(
        kind: OptionalModelKind,
        customUrl: String? = null,
        onProgress: (Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val targetUrl = customUrl?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: kind.defaultUrl
        val destFile = File(modelsDir, kind.defaultFileName)
        val tempFile = File(modelsDir, "${kind.defaultFileName}.part")

        try {
            val request = Request.Builder()
                .url(targetUrl)
                .header("User-Agent", "OfflineLens-Android/1.0")
                .build()
            val call = client.newCall(request)
            activeCalls[kind] = call

            call.execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException("HTTP ${response.code}: Unable to fetch model from host.")
                    )
                }
                val body = response.body
                    ?: return@withContext Result.failure(IllegalStateException("Empty download stream."))
                val totalBytes = body.contentLength()
                var downloadedBytes = 0L

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var read: Int
                        var lastEmit = 0L
                        while (input.read(buffer).also { read = it } != -1) {
                            ensureActive()
                            output.write(buffer, 0, read)
                            downloadedBytes += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 120L) {
                                lastEmit = now
                                val fraction = if (totalBytes > 0L) {
                                    (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 0.99f)
                                } else {
                                    -1f // indeterminate
                                }
                                onProgress(fraction)
                            }
                        }
                        output.flush()
                    }
                }
            }

            if (tempFile.length() < 1024L) {
                tempFile.delete()
                return@withContext Result.failure(
                    IllegalStateException("Downloaded file is too small or invalid.")
                )
            }
            if (destFile.exists()) destFile.delete()
            if (!tempFile.renameTo(destFile)) {
                tempFile.copyTo(destFile, overwrite = true)
                tempFile.delete()
            }
            onProgress(1f)
            Result.success(destFile)
        } catch (e: Exception) {
            tempFile.delete()
            Log.e(TAG, "Failed downloading ${kind.name}", e)
            Result.failure(e)
        } finally {
            activeCalls.remove(kind)
        }
    }

    fun cancelDownload(kind: OptionalModelKind) {
        activeCalls.remove(kind)?.cancel()
    }

    /**
     * Imports a user-selected local model via Android SAF (OpenDocument) without requiring
     * broad storage permissions.
     */
    suspend fun importModelFromUri(
        kind: OptionalModelKind,
        uri: Uri
    ): Result<File> = withContext(Dispatchers.IO) {
        val destFile = File(modelsDir, kind.defaultFileName)
        val tempFile = File(modelsDir, "${kind.defaultFileName}.import")
        try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: return@withContext Result.failure(IllegalStateException("Could not open selected file."))
            stream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        ensureActive()
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
            if (tempFile.length() < 1024L) {
                tempFile.delete()
                return@withContext Result.failure(IllegalStateException("Selected model file is empty or corrupt."))
            }
            if (destFile.exists()) destFile.delete()
            if (!tempFile.renameTo(destFile)) {
                tempFile.copyTo(destFile, overwrite = true)
                tempFile.delete()
            }
            Result.success(destFile)
        } catch (e: Exception) {
            tempFile.delete()
            Log.e(TAG, "Failed importing ${kind.name}", e)
            Result.failure(e)
        }
    }

    suspend fun removeModel(kind: OptionalModelKind, savedPath: String?) = withContext(Dispatchers.IO) {
        cancelDownload(kind)
        savedPath?.let { File(it) }?.takeIf { it.exists() }?.delete()
        File(modelsDir, kind.defaultFileName).takeIf { it.exists() }?.delete()
    }

    companion object {
        private const val TAG = "LocalModelManager"
    }
}
