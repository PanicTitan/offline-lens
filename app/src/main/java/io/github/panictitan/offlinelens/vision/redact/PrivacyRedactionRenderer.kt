package io.github.panictitan.offlinelens.vision.redact

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.util.Log
import io.github.panictitan.offlinelens.domain.model.DetectedTextLine
import io.github.panictitan.offlinelens.domain.model.RedactionStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Renders irreversible pixel-level privacy redactions (Gaussian Blur, Solid Black Bar, or Mosaic
 * Pixelate) over selected OCR lines at full image resolution.
 * Uses native OpenCV when initialized for ultra-fast smooth Gaussian blur, with a crisp pure-Android
 * fallback so redaction works reliably on every device.
 */
object PrivacyRedactionRenderer {

    private const val TAG = "PrivacyRedactionRender"

    suspend fun renderRedactedBitmap(
        sourceBitmap: Bitmap,
        linesToRedact: List<DetectedTextLine>,
        style: RedactionStyle,
        isOpenCvReady: Boolean
    ): Bitmap = withContext(Dispatchers.Default) {
        if (sourceBitmap.isRecycled || sourceBitmap.width <= 0 || sourceBitmap.height <= 0) {
            return@withContext sourceBitmap
        }
        val out = sourceBitmap.copy(Bitmap.Config.ARGB_8888, true) ?: return@withContext sourceBitmap
        if (linesToRedact.isEmpty()) return@withContext out

        val w = out.width
        val h = out.height
        val canvas = Canvas(out)

        when (style) {
            RedactionStyle.BLACK_BAR -> {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.BLACK
                    this.style = Paint.Style.FILL
                }
                for (line in linesToRedact) {
                    val pad = computePaddingPx(line)
                    val path = buildLineMaskPath(line, pad, w, h)
                    canvas.drawPath(path, paint)
                }
            }

            RedactionStyle.PIXELATE -> {
                val paint = Paint().apply {
                    isFilterBitmap = false
                    isAntiAlias = false
                }
                for (line in linesToRedact) {
                    val pad = computePaddingPx(line)
                    val roi = computeRoiRect(line, pad, w, h) ?: continue
                    val crop = Bitmap.createBitmap(out, roi.left, roi.top, roi.width(), roi.height())
                    val blockPx = (min(roi.width(), roi.height()) / 4.2f).roundToInt().coerceIn(8, 28)
                    val smallW = (roi.width() / blockPx).coerceAtLeast(2)
                    val smallH = (roi.height() / blockPx).coerceAtLeast(2)
                    val tiny = Bitmap.createScaledBitmap(crop, smallW, smallH, false)
                    val pixelated = Bitmap.createScaledBitmap(tiny, roi.width(), roi.height(), false)
                    canvas.save()
                    canvas.clipPath(buildLineMaskPath(line, pad, w, h))
                    canvas.drawBitmap(pixelated, roi.left.toFloat(), roi.top.toFloat(), paint)
                    canvas.restore()
                    tiny.recycle()
                    pixelated.recycle()
                    crop.recycle()
                }
            }

            RedactionStyle.BLUR -> {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                for (line in linesToRedact) {
                    val pad = computePaddingPx(line)
                    val roi = computeRoiRect(line, pad, w, h) ?: continue
                    val crop = Bitmap.createBitmap(out, roi.left, roi.top, roi.width(), roi.height())
                    val blurred = blurRegion(crop, isOpenCvReady)
                    canvas.save()
                    canvas.clipPath(buildLineMaskPath(line, pad, w, h))
                    canvas.drawBitmap(blurred, roi.left.toFloat(), roi.top.toFloat(), paint)
                    canvas.restore()
                    if (blurred !== crop) blurred.recycle()
                    crop.recycle()
                }
            }
        }
        out
    }

    private fun blurRegion(crop: Bitmap, isOpenCvReady: Boolean): Bitmap {
        if (isOpenCvReady) {
            try {
                val srcMat = Mat()
                val dstMat = Mat()
                try {
                    Utils.bitmapToMat(crop, srcMat)
                    val base = max(15, (min(crop.width, crop.height) * 0.55f).roundToInt())
                    val kernel = (if (base % 2 == 0) base + 1 else base).coerceIn(15, 65)
                    Imgproc.GaussianBlur(srcMat, dstMat, Size(kernel.toDouble(), kernel.toDouble()), 0.0)
                    val result = Bitmap.createBitmap(crop.width, crop.height, Bitmap.Config.ARGB_8888)
                    Utils.matToBitmap(dstMat, result)
                    return result
                } finally {
                    srcMat.release()
                    dstMat.release()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "OpenCV blur fallback triggered", t)
            }
        }
        // Fast high-strength multi-pass downscale + bilinear upscale blur fallback (irreversible)
        val scaleDiv = (min(crop.width, crop.height) / 5.5f).coerceIn(4f, 18f)
        val smallW = (crop.width / scaleDiv).roundToInt().coerceAtLeast(3)
        val smallH = (crop.height / scaleDiv).roundToInt().coerceAtLeast(2)
        val small = Bitmap.createScaledBitmap(crop, smallW, smallH, true)
        val expanded = Bitmap.createScaledBitmap(small, crop.width, crop.height, true)
        small.recycle()
        return expanded
    }

    private fun computePaddingPx(line: DetectedTextLine): Float {
        val h = line.boundingBox.height().coerceAtLeast(8f)
        return (h * 0.16f).coerceIn(4f, 18f)
    }

    private fun computeRoiRect(line: DetectedTextLine, pad: Float, maxW: Int, maxH: Int): Rect? {
        val r = line.boundingBox
        val left = floor((r.left - pad).toDouble()).toInt().coerceIn(0, maxW - 1)
        val top = floor((r.top - pad).toDouble()).toInt().coerceIn(0, maxH - 1)
        val right = ceil((r.right + pad).toDouble()).toInt().coerceIn(left + 1, maxW)
        val bottom = ceil((r.bottom + pad).toDouble()).toInt().coerceIn(top + 1, maxH)
        return if (right > left && bottom > top) Rect(left, top, right, bottom) else null
    }

    private fun buildLineMaskPath(
        line: DetectedTextLine,
        pad: Float,
        maxW: Int,
        maxH: Int
    ): Path {
        val pts = line.cornerPoints
        if (pts.size == 4) {
            val cx = (pts[0].x + pts[1].x + pts[2].x + pts[3].x) * 0.25f
            val cy = (pts[0].y + pts[1].y + pts[2].y + pts[3].y) * 0.25f
            return Path().apply {
                pts.forEachIndexed { idx, pt ->
                    val dx = pt.x - cx
                    val dy = pt.y - cy
                    val len = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
                    val ex = (pt.x + (dx / len) * pad).coerceIn(0f, maxW.toFloat())
                    val ey = (pt.y + (dy / len) * pad).coerceIn(0f, maxH.toFloat())
                    if (idx == 0) moveTo(ex, ey) else lineTo(ex, ey)
                }
                close()
            }
        }
        val r = line.boundingBox
        val left = (r.left - pad).coerceIn(0f, maxW.toFloat())
        val top = (r.top - pad).coerceIn(0f, maxH.toFloat())
        val right = (r.right + pad).coerceIn(left + 1f, maxW.toFloat())
        val bottom = (r.bottom + pad).coerceIn(top + 1f, maxH.toFloat())
        val corner = ((bottom - top) * 0.14f).coerceIn(2f, 10f)
        return Path().apply {
            addRoundRect(left, top, right, bottom, corner, corner, Path.Direction.CW)
        }
    }
}
