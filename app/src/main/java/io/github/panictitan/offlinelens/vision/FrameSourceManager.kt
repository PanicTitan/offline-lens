package io.github.panictitan.offlinelens.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Log
import io.github.panictitan.offlinelens.domain.model.FramePacket
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Stage 1: Unified Frame Ingestion.
 * Normalizes high-resolution Photo Picker / captured camera photos into upright
 * RGBA_8888 FramePackets and MediaPipe MPImage wrappers.
 */
class FrameSourceManager(private val context: Context) {

    /**
     * Decodes a Photo Picker or captured camera image URI with EXIF rotation correction and safe resolution bounding.
     */
    suspend fun fromImageUri(uri: Uri, maxLongEdge: Int = 1920): FramePacket? =
        withContext(Dispatchers.IO) {
            try {
                val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, boundsOpts)
                }
                val longest = max(boundsOpts.outWidth, boundsOpts.outHeight)
                val sampleSize = if (longest > maxLongEdge) {
                    var s = 1
                    while (longest / (s * 2) >= maxLongEdge) s *= 2
                    s
                } else {
                    1
                }

                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val decoded = context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, decodeOpts)
                } ?: return@withContext null

                val exifRotation = readExifRotation(uri)
                val normalized = normalizeBitmap(decoded, exifRotation, maxLongEdge)
                FramePacket(
                    bitmap = normalized,
                    rotationDegrees = 0,
                    timestampMs = System.currentTimeMillis()
                )
            } catch (t: Throwable) {
                Log.e(TAG, "Failed loading static image from URI", t)
                null
            }
        }

    /**
     * Wraps a FramePacket into an isolated MediaPipe MPImage for pipeline orchestration & metadata checks.
     * Always copies into a dedicated ARGB_8888 bitmap so calling MPImage.close() never recycles packet.bitmap.
     */
    fun toMpImage(packet: FramePacket): MPImage {
        check(!packet.bitmap.isRecycled) { "Cannot wrap a recycled FramePacket bitmap into MPImage" }
        val isolatedCopy = packet.bitmap.copy(Bitmap.Config.ARGB_8888, false)
            ?: throw IllegalStateException("Failed to allocate ARGB_8888 copy for MPImage")
        check(isolatedCopy !== packet.bitmap) { "Isolated MPImage copy aliased source bitmap" }
        return BitmapImageBuilder(isolatedCopy).build()
    }

    private fun readExifRotation(uri: Uri): Int {
        return try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                when (exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } ?: 0
        } catch (_: Exception) {
            0
        }
    }

    private fun normalizeBitmap(src: Bitmap, rotationDegrees: Int, maxLongEdge: Int): Bitmap {
        val longEdge = max(src.width, src.height)
        val scale = if (longEdge > maxLongEdge) maxLongEdge.toFloat() / longEdge.toFloat() else 1f
        val needsTransform = rotationDegrees != 0 || scale < 0.99f || src.config != Bitmap.Config.ARGB_8888

        if (!needsTransform) return src

        val matrix = Matrix()
        if (scale < 0.99f) {
            matrix.postScale(scale, scale)
        }
        if (rotationDegrees != 0) {
            matrix.postRotate(rotationDegrees.toFloat())
        }

        val transformed = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
        return if (transformed.config == Bitmap.Config.ARGB_8888) {
            transformed
        } else {
            transformed.copy(Bitmap.Config.ARGB_8888, false) ?: transformed
        }
    }

    companion object {
        private const val TAG = "FrameSourceManager"

        fun computeScaledSize(width: Int, height: Int, maxEdge: Int): Pair<Int, Int> {
            val longest = max(width, height)
            if (longest <= maxEdge) return width to height
            val ratio = maxEdge.toFloat() / longest.toFloat()
            return (width * ratio).roundToInt().coerceAtLeast(1) to
                (height * ratio).roundToInt().coerceAtLeast(1)
        }
    }
}
