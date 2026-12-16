package io.github.panictitan.offlinelens.vision.segment

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import io.github.panictitan.offlinelens.domain.model.SegmentBrushMode
import io.github.panictitan.offlinelens.domain.model.SegmentUserStroke
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.components.containers.NormalizedKeypoint
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.interactivesegmenter.InteractiveSegmenter
import com.google.mediapipe.tasks.vision.interactivesegmenter.InteractiveSegmenterOptions
import com.google.mediapipe.tasks.vision.interactivesegmenter.Stroke
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class SegmentationOutput(
    val previewOverlayBitmap: Bitmap,
    val cutoutBitmap: Bitmap,
    val foregroundRatio: Float,
    val processingTimeMs: Long
)

/**
 * Stateful on-device MediaPipe Interactive Segmenter (MagicTouch) engine.
 * - Loads the optional `.task` bundle from app-private filesDir via `setModelAssetPath(absolutePath)`
 *   (with a non-direct `ByteBuffer.wrap` `file_content` fallback; direct `file_pointer_meta` is not
 *   forwarded by `tasks-vision:1.2.3` `InteractiveSegmenter.nativeCreate`).
 * - Uses CPU delegate by default (official MagicTouch benchmarks are ~2.5x faster on CPU than GPU).
 * - Pins the active photo once via `setImage(mpImage)` and evaluates cumulative positive/negative
 *   strokes interactively, producing:
 *     1. A dimmed-backdrop + glowing-contour preview overlay bitmap for Samsung/Pixel-style visual lift
 *     2. A tightly cropped, soft-feathered RGBA transparent PNG cutout ready for clipboard or Downloads
 */
class InteractiveSegmenterEngine(
    private val context: Context
) : Closeable {

    @OptIn(ExperimentalCoroutinesApi::class)
    private val inferenceDispatcher = Dispatchers.IO.limitedParallelism(1)

    private val nativeLock = Any()

    @Volatile
    private var segmenter: InteractiveSegmenter? = null

    @Volatile
    private var loadedModelPath: String? = null

    @Volatile
    private var pinnedBitmapId: Int = 0

    val isReady: Boolean
        get() = segmenter != null

    suspend fun loadModel(modelFile: File?): Boolean = withContext(inferenceDispatcher) {
        synchronized(nativeLock) {
            if (modelFile == null || !modelFile.exists() || modelFile.length() < 1024L) {
                releaseInternalLocked()
                return@withContext false
            }
            if (loadedModelPath == modelFile.absolutePath && segmenter != null) {
                return@withContext true
            }
            releaseInternalLocked()

            try {
                segmenter = createSegmenterFromFile(modelFile)
                loadedModelPath = modelFile.absolutePath
                pinnedBitmapId = 0
                Log.i(TAG, "MediaPipe InteractiveSegmenter (MagicTouch) loaded from ${modelFile.name}")
                true
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to initialize MediaPipe InteractiveSegmenter", t)
                releaseInternalLocked()
                false
            }
        }
    }

    private fun createSegmenterFromFile(modelFile: File): InteractiveSegmenter {
        // Primary: absolute file path (ExternalFile.file_name) with zero extra heap copy, directly mmapped by C++
        val pathAttempt = runCatching {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath(modelFile.absolutePath)
                .setDelegate(Delegate.CPU)
                .build()
            val options = InteractiveSegmenterOptions.builder()
                .setBaseOptions(baseOptions)
                .build()
            InteractiveSegmenter.createFromOptions(context, options)
        }
        pathAttempt.getOrNull()?.let { return it }

        val firstErr = pathAttempt.exceptionOrNull()
        Log.w(TAG, "setModelAssetPath failed (${firstErr?.message}); retrying with non-direct ByteBuffer")

        // Fallback: non-direct heap ByteBuffer (ExternalFile.file_content), avoiding direct file_pointer_meta
        val heapBuffer = ByteBuffer.wrap(modelFile.readBytes())
        val fallbackBaseOptions = BaseOptions.builder()
            .setModelAssetBuffer(heapBuffer)
            .setDelegate(Delegate.CPU)
            .build()
        val fallbackOptions = InteractiveSegmenterOptions.builder()
            .setBaseOptions(fallbackBaseOptions)
            .build()
        return InteractiveSegmenter.createFromOptions(context, fallbackOptions)
    }

    suspend fun pinImage(bitmap: Bitmap): Boolean = withContext(inferenceDispatcher) {
        synchronized(nativeLock) {
            val active = segmenter ?: return@withContext false
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return@withContext false
            val id = System.identityHashCode(bitmap)
            if (pinnedBitmapId == id) return@withContext true
            val argb = ensureArgb8888(bitmap) ?: return@withContext false
            try {
                val mpImage = BitmapImageBuilder(argb).build()
                active.setImage(mpImage)
                pinnedBitmapId = id
                true
            } catch (t: Throwable) {
                Log.e(TAG, "Failed pinning image into InteractiveSegmenter", t)
                pinnedBitmapId = 0
                false
            } finally {
                if (argb !== bitmap && !argb.isRecycled) {
                    argb.recycle()
                }
            }
        }
    }

    suspend fun segment(
        sourceBitmap: Bitmap,
        strokes: List<SegmentUserStroke>,
        glowColorArgb: Int
    ): SegmentationOutput? = withContext(inferenceDispatcher) {
        if (sourceBitmap.isRecycled || sourceBitmap.width <= 0 || sourceBitmap.height <= 0 || strokes.isEmpty()) {
            return@withContext null
        }

        val startNs = System.nanoTime()
        val id = System.identityHashCode(sourceBitmap)
        val argbSource = ensureArgb8888(sourceBitmap) ?: return@withContext null
        try {
            val mpStrokes = strokes.mapNotNull { userStroke ->
                if (userStroke.points.isEmpty()) return@mapNotNull null
                val mode = when (userStroke.brushMode) {
                    SegmentBrushMode.ADD -> Stroke.BrushMode.POSITIVE
                    SegmentBrushMode.ERASE -> Stroke.BrushMode.NEGATIVE
                }
                val keypoints = userStroke.points.map { pt ->
                    NormalizedKeypoint.create(
                        pt.x.coerceIn(0f, 1f),
                        pt.y.coerceIn(0f, 1f)
                    )
                }
                Stroke.builder()
                    .setBrushMode(mode)
                    .setPoints(keypoints)
                    .setCompleted(true)
                    .build()
            }
            if (mpStrokes.isEmpty()) return@withContext null

            val (maskW, maskH, confidence) = synchronized(nativeLock) {
                val active = segmenter ?: return@withContext null
                if (argbSource.isRecycled) return@withContext null
                if (pinnedBitmapId != id) {
                    val mpImage = BitmapImageBuilder(argbSource).build()
                    active.setImage(mpImage)
                    pinnedBitmapId = id
                }

                val maskImage = active.segment(mpStrokes)
                try {
                    val w = maskImage.width
                    val h = maskImage.height
                    val rawBuf = ByteBufferExtractor.extract(maskImage)
                        .duplicate()
                        .order(ByteOrder.nativeOrder())
                    rawBuf.rewind()
                    val floatBuf = rawBuf.asFloatBuffer()
                    val conf = FloatArray(floatBuf.remaining())
                    floatBuf.get(conf)
                    Triple(w, h, conf)
                } finally {
                    runCatching { maskImage.close() }
                }
            }

            if (maskW <= 0 || maskH <= 0 || confidence.size < maskW * maskH) {
                return@withContext null
            }

            val result = buildPreviewAndCutout(
                source = argbSource,
                confidence = confidence,
                maskW = maskW,
                maskH = maskH,
                glowColorArgb = glowColorArgb,
                elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            )
            result
        } catch (t: Throwable) {
            Log.e(TAG, "Interactive segmentation inference failed", t)
            null
        } finally {
            if (argbSource !== sourceBitmap && !argbSource.isRecycled) {
                argbSource.recycle()
            }
        }
    }

    /**
     * Converts the float32 confidence mask into:
     * 1) A glowing subject-lift overlay (dims background + draws luminous white/accent contour)
     * 2) A tightly cropped RGBA transparent PNG cutout with smoothstep-feathered alpha edges.
     */
    private fun buildPreviewAndCutout(
        source: Bitmap,
        confidence: FloatArray,
        maskW: Int,
        maskH: Int,
        glowColorArgb: Int,
        elapsedMs: Long
    ): SegmentationOutput? {
        val w = source.width
        val h = source.height
        val total = w * h
        val alphaMask = ByteArray(total)
        val fgBinary = BooleanArray(total)

        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1
        var fgCount = 0

        val sameDims = (maskW == w && maskH == h)
        val lowEdge = 0.36f
        val highEdge = 0.66f
        val invSpan = 1f / (highEdge - lowEdge)

        for (y in 0 until h) {
            val rowOffset = y * w
            val maskRowOffset = if (sameDims) rowOffset else ((y * maskH) / h) * maskW
            for (x in 0 until w) {
                val mx = if (sameDims) x else (x * maskW) / w
                val c = confidence[maskRowOffset + mx]
                val t = ((c - lowEdge) * invSpan).coerceIn(0f, 1f)
                // Smoothstep for soft, anti-aliased cutout edges
                val smooth = t * t * (3f - 2f * t)
                val alpha = (smooth * 255f + 0.5f).toInt().coerceIn(0, 255)
                val idx = rowOffset + x
                alphaMask[idx] = alpha.toByte()
                if (alpha >= 128) {
                    fgBinary[idx] = true
                    fgCount++
                }
                if (alpha > 10) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }

        if (maxX < minX || maxY < minY || fgCount < 16) {
            return null
        }

        // Compute fast O(W*H) outer glow halo + crisp inner rim using separable box dilation/erosion
        val minDim = min(w, h)
        val outerRadius = (minDim * 0.0065f).roundToInt().coerceIn(2, 9)
        val innerRadius = (minDim * 0.0028f).roundToInt().coerceIn(1, 4)

        val outerHalo = dilateBinary(fgBinary, w, h, outerRadius)
        val innerCore = erodeBinary(fgBinary, w, h, innerRadius)

        val glowR = Color.red(glowColorArgb)
        val glowG = Color.green(glowColorArgb)
        val glowB = Color.blue(glowColorArgb)
        // Bright pastel-white blended inner rim for Samsung/Pixel luminous sticker feel
        val rimR = (glowR + 255 * 2) / 3
        val rimG = (glowG + 255 * 2) / 3
        val rimB = (glowB + 255 * 2) / 3

        val previewPixels = IntArray(total)
        val outerGlowPixel = Color.argb(175, glowR, glowG, glowB)
        val innerRimPixel = Color.argb(235, rimR, rimG, rimB)

        for (i in 0 until total) {
            val a = alphaMask[i].toInt() and 0xFF
            val isFg = fgBinary[i]
            previewPixels[i] = when {
                isFg && !innerCore[i] -> innerRimPixel
                !isFg && outerHalo[i] -> outerGlowPixel
                isFg -> Color.TRANSPARENT
                else -> {
                    val dimAlpha = ((148 * (255 - a)) / 255).coerceIn(0, 148)
                    (dimAlpha shl 24) or 0x00080A10
                }
            }
        }

        val previewBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        previewBitmap.setPixels(previewPixels, 0, w, 0, 0, w, h)

        // Build tightly cropped transparent PNG cutout with 4px breathing margin
        val pad = 4
        val cropLeft = (minX - pad).coerceAtLeast(0)
        val cropTop = (minY - pad).coerceAtLeast(0)
        val cropRight = (maxX + pad).coerceAtMost(w - 1)
        val cropBottom = (maxY + pad).coerceAtMost(h - 1)
        val cropW = (cropRight - cropLeft + 1).coerceAtLeast(1)
        val cropH = (cropBottom - cropTop + 1).coerceAtLeast(1)

        val srcCropPixels = IntArray(cropW * cropH)
        source.getPixels(srcCropPixels, 0, cropW, cropLeft, cropTop, cropW, cropH)

        for (cy in 0 until cropH) {
            val maskRow = (cropTop + cy) * w + cropLeft
            val dstRow = cy * cropW
            for (cx in 0 until cropW) {
                val mAlpha = alphaMask[maskRow + cx].toInt() and 0xFF
                val px = srcCropPixels[dstRow + cx]
                val outAlpha = (mAlpha * Color.alpha(px)) / 255
                srcCropPixels[dstRow + cx] = if (outAlpha <= 2) {
                    Color.TRANSPARENT
                } else {
                    (outAlpha shl 24) or (px and 0x00FFFFFF)
                }
            }
        }

        val cutoutBitmap = Bitmap.createBitmap(cropW, cropH, Bitmap.Config.ARGB_8888)
        cutoutBitmap.setPixels(srcCropPixels, 0, cropW, 0, 0, cropW, cropH)

        return SegmentationOutput(
            previewOverlayBitmap = previewBitmap,
            cutoutBitmap = cutoutBitmap,
            foregroundRatio = fgCount.toFloat() / total.toFloat(),
            processingTimeMs = elapsedMs
        )
    }

    private fun dilateBinary(src: BooleanArray, w: Int, h: Int, r: Int): BooleanArray {
        if (r <= 0) return src
        val horiz = BooleanArray(src.size)
        for (y in 0 until h) {
            val row = y * w
            var count = 0
            val initEnd = min(w - 1, r)
            for (x in 0..initEnd) {
                if (src[row + x]) count++
            }
            for (x in 0 until w) {
                horiz[row + x] = count > 0
                val leaving = x - r
                val entering = x + r + 1
                if (leaving >= 0 && src[row + leaving]) count--
                if (entering < w && src[row + entering]) count++
            }
        }
        val out = BooleanArray(src.size)
        for (x in 0 until w) {
            var count = 0
            val initEnd = min(h - 1, r)
            for (y in 0..initEnd) {
                if (horiz[y * w + x]) count++
            }
            for (y in 0 until h) {
                out[y * w + x] = count > 0
                val leaving = y - r
                val entering = y + r + 1
                if (leaving >= 0 && horiz[leaving * w + x]) count--
                if (entering < h && horiz[entering * w + x]) count++
            }
        }
        return out
    }

    private fun erodeBinary(src: BooleanArray, w: Int, h: Int, r: Int): BooleanArray {
        if (r <= 0) return src
        val horiz = BooleanArray(src.size)
        for (y in 0 until h) {
            val row = y * w
            var zeros = 0
            val initEnd = min(w - 1, r)
            for (x in 0..initEnd) {
                if (!src[row + x]) zeros++
            }
            for (x in 0 until w) {
                // Edges of image treated as boundary so border-touching subjects get crisp edges
                val touchesEdge = (x - r < 0) || (x + r >= w)
                horiz[row + x] = !touchesEdge && zeros == 0
                val leaving = x - r
                val entering = x + r + 1
                if (leaving >= 0 && !src[row + leaving]) zeros--
                if (entering < w && !src[row + entering]) zeros++
            }
        }
        val out = BooleanArray(src.size)
        for (x in 0 until w) {
            var zeros = 0
            val initEnd = min(h - 1, r)
            for (y in 0..initEnd) {
                if (!horiz[y * w + x]) zeros++
            }
            for (y in 0 until h) {
                val touchesEdge = (y - r < 0) || (y + r >= h)
                out[y * w + x] = !touchesEdge && zeros == 0
                val leaving = y - r
                val entering = y + r + 1
                if (leaving >= 0 && !horiz[leaving * w + x]) zeros--
                if (entering < h && !horiz[entering * w + x]) zeros++
            }
        }
        return out
    }

    private fun ensureArgb8888(bitmap: Bitmap): Bitmap? {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
        return if (bitmap.config == Bitmap.Config.ARGB_8888) {
            bitmap
        } else {
            runCatching { bitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
        }
    }

    private fun releaseInternalLocked() {
        runCatching { segmenter?.close() }
        segmenter = null
        loadedModelPath = null
        pinnedBitmapId = 0
    }

    suspend fun unload() = withContext(inferenceDispatcher) {
        synchronized(nativeLock) {
            releaseInternalLocked()
        }
    }

    override fun close() {
        synchronized(nativeLock) {
            releaseInternalLocked()
        }
    }

    companion object {
        private const val TAG = "InteractiveSegmenter"
    }
}
