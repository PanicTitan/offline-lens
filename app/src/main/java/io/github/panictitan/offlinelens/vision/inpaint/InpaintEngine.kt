package io.github.panictitan.offlinelens.vision.inpaint

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.util.Log
import io.github.panictitan.offlinelens.domain.model.DetectedTextLine
import io.github.panictitan.offlinelens.domain.model.InpaintBackend
import io.github.panictitan.offlinelens.domain.model.SampledRegionColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.photo.Photo
import java.io.Closeable
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class InpaintOutput(
    val cleanedBitmap: Bitmap,
    val sampledColors: List<SampledRegionColors>,
    val backendUsed: InpaintBackend
)

/**
 * Stage 4: Hybrid 3-Tier Text Removal and Otsu Color Sampling Engine.
 *
 * 1. Samples foreground stroke color (via Otsu luminance thresholding) and median perimeter
 *    background color + texture variance for every detected text line.
 * 2. Solid / low-variance backgrounds -> instant GPU/Canvas polygon fill.
 * 3. Textured backgrounds ->
 *    - Static Image Mode + loaded LaMa .tflite -> LiteRT GPU neural inpainting
 *    - Live Camera / Video -> Native C++ OpenCL GPU bridge (dlopen libOpenCL.so)
 *    - Automatic fallback -> Official OpenCV 4.10.0 Telea inpainting (Photo.INPAINT_TELEA)
 */
class InpaintEngine(
    val liteRtInpaintEngine: LiteRtInpaintEngine
) : Closeable {

    val isOpenCvInitialized: Boolean = try {
        val ok = OpenCVLoader.initLocal()
        Log.i(TAG, "OpenCV 4.10.0 local initialization: $ok")
        ok
    } catch (t: Throwable) {
        Log.w(TAG, "OpenCV initialization error", t)
        false
    }

    val isOpenClGpuAvailable: Boolean
        get() = OpenClNativeBridge.isOpenClGpuAvailable()

    val openClDeviceSummary: String
        get() = if (OpenClNativeBridge.isNativeLibraryLoaded) {
            OpenClNativeBridge.getOpenClDeviceInfo()
        } else if (isOpenCvInitialized) {
            "OpenCV 4.10.0 Native Telea (CPU)"
        } else {
            "Canvas Fallback"
        }

    suspend fun eraseTextAndSampleColors(
        sourceBitmap: Bitmap,
        lines: List<DetectedTextLine>
    ): InpaintOutput = withContext(Dispatchers.Default) {
        if (sourceBitmap.isRecycled || lines.isEmpty()) {
            val safeCopy = if (!sourceBitmap.isRecycled) {
                sourceBitmap.copy(Bitmap.Config.ARGB_8888, false) ?: sourceBitmap
            } else {
                Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            }
            return@withContext InpaintOutput(
                cleanedBitmap = safeCopy,
                sampledColors = emptyList(),
                backendUsed = InpaintBackend.SOLID_FILL
            )
        }

        val width = sourceBitmap.width
        val height = sourceBitmap.height

        // Step 1: Sample foreground/background colors + perimeter variance for every line
        val sampledList = lines.map { line ->
            sampleRegionColorsOtsu(sourceBitmap, line.boundingBox)
        }

        val texturedIndices = sampledList.mapIndexedNotNull { idx, colors ->
            if (!colors.isSolidBackground) idx else null
        }

        // Fast path: if all regions sit on solid/low-variance backgrounds (signs, slides, menus)
        if (texturedIndices.isEmpty()) {
            val cleaned = safeMutableArgbCopy(sourceBitmap)
            paintSolidRegions(cleaned, lines, sampledList, indices = lines.indices.toList())
            return@withContext InpaintOutput(
                cleanedBitmap = cleaned,
                sampledColors = sampledList,
                backendUsed = InpaintBackend.SOLID_FILL
            )
        }

        // Step 2: Build binary mask for textured regions
        val maskBytes = buildBinaryPolygonMask(width, height, lines, texturedIndices)

        // Tier 3 (Static Photos): High-precision LiteRT GPU Neural Inpainting (LaMa .tflite)
        if (liteRtInpaintEngine.isReady) {
            val avgLineH = texturedIndices
                .map { lines[it].boundingBox.height() }
                .average()
                .toFloat()
                .coerceAtLeast(16f)
            val adaptiveRadius = (avgLineH * 0.16f).roundToInt().coerceIn(6, 14)
            val dilatedMask = dilateMaskBytes(maskBytes, width, height, radius = adaptiveRadius)
            val neuralResult = liteRtInpaintEngine.inpaintHighPrecision(sourceBitmap, dilatedMask)
            if (neuralResult != null) {
                val solidIndices = sampledList.indices.filter { it !in texturedIndices }
                if (solidIndices.isNotEmpty()) {
                    paintSolidRegions(neuralResult, lines, sampledList, solidIndices)
                }
                return@withContext InpaintOutput(
                    cleanedBitmap = neuralResult,
                    sampledColors = sampledList,
                    backendUsed = InpaintBackend.LITERT_GPU_LAMA
                )
            }
        }

        // Tier 2A: Native C++ OpenCL GPU Inpainting Bridge
        if (OpenClNativeBridge.isOpenClGpuAvailable()) {
            val working = safeMutableArgbCopy(sourceBitmap)
            val rects = IntArray(lines.size * 4)
            lines.forEachIndexed { idx, line ->
                rects[idx * 4] = line.boundingBox.left.roundToInt()
                rects[idx * 4 + 1] = line.boundingBox.top.roundToInt()
                rects[idx * 4 + 2] = line.boundingBox.right.roundToInt()
                rects[idx * 4 + 3] = line.boundingBox.bottom.roundToInt()
            }
            val nativeColors = OpenClNativeBridge.inpaintAndSampleColors(
                bitmap = working,
                maskBytes = maskBytes,
                boxRects = rects,
                dilateRadius = 4,
                iterations = 18
            )
            if (nativeColors != null) {
                val solidIndices = sampledList.indices.filter { it !in texturedIndices }
                if (solidIndices.isNotEmpty()) {
                    paintSolidRegions(working, lines, sampledList, solidIndices)
                }
                return@withContext InpaintOutput(
                    cleanedBitmap = working,
                    sampledColors = sampledList,
                    backendUsed = InpaintBackend.OPENCL_GPU
                )
            } else {
                working.recycle()
            }
        }

        // Tier 2B: Official OpenCV 4.10.0 Telea Inpainting (with mask dilation)
        if (isOpenCvInitialized) {
            val cvCleaned = inpaintWithOpenCvTelea(
                sourceBitmap = sourceBitmap,
                lines = lines,
                texturedIndices = texturedIndices,
                dilatePx = 7,
                inpaintRadius = 4.0
            )
            if (cvCleaned != null) {
                val solidIndices = sampledList.indices.filter { it !in texturedIndices }
                if (solidIndices.isNotEmpty()) {
                    paintSolidRegions(cvCleaned, lines, sampledList, solidIndices)
                }
                return@withContext InpaintOutput(
                    cleanedBitmap = cvCleaned,
                    sampledColors = sampledList,
                    backendUsed = InpaintBackend.OPENCV_TELEA
                )
            }
        }

        // Guaranteed Canvas Fallback
        val fallback = safeMutableArgbCopy(sourceBitmap)
        paintSolidRegions(fallback, lines, sampledList, lines.indices.toList())
        InpaintOutput(
            cleanedBitmap = fallback,
            sampledColors = sampledList,
            backendUsed = InpaintBackend.ANDROID_FALLBACK
        )
    }

    private fun safeMutableArgbCopy(sourceBitmap: Bitmap): Bitmap {
        sourceBitmap.copy(Bitmap.Config.ARGB_8888, true)?.let { return it }
        val fallback = Bitmap.createBitmap(
            sourceBitmap.width.coerceAtLeast(1),
            sourceBitmap.height.coerceAtLeast(1),
            Bitmap.Config.ARGB_8888
        )
        Canvas(fallback).drawBitmap(sourceBitmap, 0f, 0f, null)
        return fallback
    }

    /**
     * Runs OpenCV 4.10.0 polygon mask rasterization -> elliptical dilation -> Photo.INPAINT_TELEA.
     */
    private fun inpaintWithOpenCvTelea(
        sourceBitmap: Bitmap,
        lines: List<DetectedTextLine>,
        texturedIndices: List<Int>,
        dilatePx: Int,
        inpaintRadius: Double
    ): Bitmap? {
        val rgbaMat = Mat()
        val rgbMat = Mat()
        val maskMat = Mat.zeros(sourceBitmap.height, sourceBitmap.width, CvType.CV_8UC1)
        val dilatedMask = Mat()
        val inpaintedRgb = Mat()
        val outputRgba = Mat()
        val kernel = Imgproc.getStructuringElement(
            Imgproc.MORPH_ELLIPSE,
            Size(dilatePx.toDouble(), dilatePx.toDouble())
        )
        return try {
            Utils.bitmapToMat(sourceBitmap, rgbaMat)
            Imgproc.cvtColor(rgbaMat, rgbMat, Imgproc.COLOR_RGBA2RGB)

            val polygons = texturedIndices.mapNotNull { idx ->
                val expanded = expandQuadUniformly(
                    line = lines[idx],
                    imgWidth = sourceBitmap.width,
                    imgHeight = sourceBitmap.height,
                    padXFraction = 0.22f,
                    padYFraction = 0.12f
                )
                if (expanded.size == 4) {
                    MatOfPoint(
                        *expanded.map { Point(it.x.toDouble(), it.y.toDouble()) }.toTypedArray()
                    )
                } else {
                    null
                }
            }
            if (polygons.isNotEmpty()) {
                Imgproc.fillPoly(maskMat, polygons, Scalar(255.0))
                polygons.forEach { it.release() }
            }

            Imgproc.dilate(maskMat, dilatedMask, kernel)
            Photo.inpaint(rgbMat, dilatedMask, inpaintedRgb, inpaintRadius, Photo.INPAINT_TELEA)
            Imgproc.cvtColor(inpaintedRgb, outputRgba, Imgproc.COLOR_RGB2RGBA)

            val outBitmap = Bitmap.createBitmap(
                sourceBitmap.width,
                sourceBitmap.height,
                Bitmap.Config.ARGB_8888
            )
            Utils.matToBitmap(outputRgba, outBitmap)
            outBitmap
        } catch (e: Exception) {
            Log.w(TAG, "OpenCV Telea inpainting failed", e)
            null
        } finally {
            rgbaMat.release()
            rgbMat.release()
            maskMat.release()
            dilatedMask.release()
            inpaintedRgb.release()
            outputRgba.release()
            kernel.release()
        }
    }

    /**
     * Extracts dominant text foreground color using Otsu luminance thresholding inside the box,
     * and background color + variance from median perimeter pixels just outside the box.
     */
    fun sampleRegionColorsOtsu(bitmap: Bitmap, box: RectF): SampledRegionColors {
        val w = bitmap.width
        val h = bitmap.height
        val left = box.left.roundToInt().coerceIn(0, w - 1)
        val top = box.top.roundToInt().coerceIn(0, h - 1)
        val right = box.right.roundToInt().coerceIn(left + 1, w)
        val bottom = box.bottom.roundToInt().coerceIn(top + 1, h)

        val pad = max(3, ((bottom - top) * 0.14f).roundToInt()).coerceAtMost(10)
        val pLeft = max(0, left - pad)
        val pTop = max(0, top - pad)
        val pRight = min(w - 1, right + pad)
        val pBottom = min(h - 1, bottom + pad)

        // 1. Sample perimeter pixels for median background color & texture variance
        val bgR = mutableListOf<Int>()
        val bgG = mutableListOf<Int>()
        val bgB = mutableListOf<Int>()
        val stepX = max(1, (pRight - pLeft) / 28)
        val stepY = max(1, (pBottom - pTop) / 14)

        var x = pLeft
        while (x <= pRight) {
            val topPx = bitmap.getPixel(x, pTop)
            val botPx = bitmap.getPixel(x, pBottom)
            bgR.add(Color.red(topPx)); bgG.add(Color.green(topPx)); bgB.add(Color.blue(topPx))
            bgR.add(Color.red(botPx)); bgG.add(Color.green(botPx)); bgB.add(Color.blue(botPx))
            x += stepX
        }
        var y = pTop
        while (y <= pBottom) {
            val lPx = bitmap.getPixel(pLeft, y)
            val rPx = bitmap.getPixel(pRight, y)
            bgR.add(Color.red(lPx)); bgG.add(Color.green(lPx)); bgB.add(Color.blue(lPx))
            bgR.add(Color.red(rPx)); bgG.add(Color.green(rPx)); bgB.add(Color.blue(rPx))
            y += stepY
        }

        val medBgR = median(bgR, 240)
        val medBgG = median(bgG, 240)
        val medBgB = median(bgB, 240)

        // Outlier-resistant background uniformity (65th-percentile RGB squared deviation from median).
        // Even if top/bottom perimeter samples clip a neighboring text line in a tight multi-line
        // paragraph, >=65% of perimeter samples remain pure background on solid captions/bubbles,
        // preventing false LaMa triggers and blurry ghosting on white/solid panels.
        val sqDeviations = DoubleArray(bgR.size)
        for (i in bgR.indices) {
            val dr = (bgR[i] - medBgR).toDouble()
            val dg = (bgG[i] - medBgG).toDouble()
            val db = (bgB[i] - medBgB).toDouble()
            sqDeviations[i] = (dr * dr + dg * dg + db * db) / 3.0
        }
        val variance = if (sqDeviations.isNotEmpty()) {
            sqDeviations.sort()
            sqDeviations[((sqDeviations.size - 1) * 0.65).roundToInt()].roundToInt()
        } else {
            0
        }

        // 2. Build luminance histogram inside ROI for Otsu optimal threshold
        val roiW = right - left
        val roiH = bottom - top
        val strideX = max(1, roiW / 40)
        val strideY = max(1, roiH / 20)
        val hist = IntArray(256)
        var total = 0

        var ry = top
        while (ry < bottom) {
            var rx = left
            while (rx < right) {
                val px = bitmap.getPixel(rx, ry)
                val lum = (77 * Color.red(px) + 150 * Color.green(px) + 29 * Color.blue(px)) shr 8
                hist[lum]++
                total++
                rx += strideX
            }
            ry += strideY
        }

        val otsuThreshold = computeOtsuThreshold(hist, total)
        val bgLum = (77 * medBgR + 150 * medBgG + 29 * medBgB) shr 8

        // Compute the two Otsu class populations & mean luminances so ink polarity never flips
        // on soft grey/blue bubbles or shadowed gradients.
        var wDark = 0
        var sumDark = 0L
        var wLight = 0
        var sumLight = 0L
        for (l in 0..255) {
            val c = hist[l]
            if (c == 0) continue
            if (l < otsuThreshold) {
                wDark += c
                sumDark += l.toLong() * c
            } else {
                wLight += c
                sumLight += l.toLong() * c
            }
        }
        val meanDark = if (wDark > 0) sumDark.toDouble() / wDark else 24.0
        val meanLight = if (wLight > 0) sumLight.toDouble() / wLight else 232.0
        val distDark = kotlin.math.abs(bgLum.toDouble() - meanDark)
        val distLight = kotlin.math.abs(bgLum.toDouble() - meanLight)

        // Foreground ink is the Otsu class farthest from the perimeter background (or the minority
        // stroke population when distances are close on subtle gradients).
        val fgIsDark = when {
            distDark > distLight + 10.0 -> true
            distLight > distDark + 10.0 -> false
            wDark != wLight -> wDark < wLight
            else -> bgLum >= 128
        }

        // Collect foreground stroke pixels with luminance so we can sample the core 30% ink
        // (darkest 30% for dark text, brightest 30% for light text) instead of anti-aliased edge gray.
        val fgSamples = ArrayList<Int>(total / 3 + 16)
        val fgLums = ArrayList<Int>(total / 3 + 16)
        ry = top
        while (ry < bottom) {
            var rx = left
            while (rx < right) {
                val px = bitmap.getPixel(rx, ry)
                val r = Color.red(px)
                val g = Color.green(px)
                val b = Color.blue(px)
                val lum = (77 * r + 150 * g + 29 * b) shr 8
                val isFg = if (fgIsDark) lum < otsuThreshold else lum >= otsuThreshold
                if (isFg) {
                    fgSamples.add(px)
                    fgLums.add(lum)
                }
                rx += strideX
            }
            ry += strideY
        }

        val fallbackFg = if (fgIsDark) 20 else 245
        val (medFgR, medFgG, medFgB) = if (fgSamples.isNotEmpty()) {
            val order = fgSamples.indices.sortedBy { fgLums[it] }
            val coreCount = max(1, (order.size * 0.35f).roundToInt())
            val coreIndices = if (fgIsDark) {
                order.take(coreCount)
            } else {
                order.takeLast(coreCount)
            }
            val cR = MutableList(coreIndices.size) { Color.red(fgSamples[coreIndices[it]]) }
            val cG = MutableList(coreIndices.size) { Color.green(fgSamples[coreIndices[it]]) }
            val cB = MutableList(coreIndices.size) { Color.blue(fgSamples[coreIndices[it]]) }
            Triple(median(cR, fallbackFg), median(cG, fallbackFg), median(cB, fallbackFg))
        } else {
            Triple(fallbackFg, fallbackFg, fallbackFg)
        }
        val strokeDensity = if (total > 0) (fgSamples.size.toFloat() / total.toFloat()).coerceIn(0.05f, 0.75f) else 0.28f

        return SampledRegionColors(
            foregroundArgb = Color.rgb(medFgR, medFgG, medFgB),
            backgroundArgb = Color.rgb(medBgR, medBgG, medBgB),
            backgroundVariance = variance,
            strokeDensity = strokeDensity
        )
    }

    private fun computeOtsuThreshold(hist: IntArray, total: Int): Int {
        if (total <= 0) return 128
        var sumAll = 0.0
        for (i in 0..255) sumAll += i * hist[i]
        var sumB = 0.0
        var wB = 0
        var maxBetween = -1.0
        var bestT = 128
        for (t in 0..255) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += t * hist[t]
            val mB = sumB / wB
            val mF = (sumAll - sumB) / wF
            val between = wB.toDouble() * wF.toDouble() * (mB - mF) * (mB - mF)
            if (between > maxBetween) {
                maxBetween = between
                bestT = t
            }
        }
        return bestT
    }

    private fun median(values: MutableList<Int>, fallback: Int): Int {
        if (values.isEmpty()) return fallback
        values.sort()
        return values[values.size / 2]
    }

    private fun paintSolidRegions(
        target: Bitmap,
        lines: List<DetectedTextLine>,
        sampled: List<SampledRegionColors>,
        indices: List<Int>
    ) {
        val canvas = Canvas(target)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        val featherPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            maskFilter = android.graphics.BlurMaskFilter(3.0f, android.graphics.BlurMaskFilter.Blur.NORMAL)
        }
        val path = Path()
        for (idx in indices) {
            val line = lines[idx]
            if (line.cornerPoints.size != 4) continue
            val colors = sampled[idx]
            val bgColor = colors.backgroundArgb
            val lineH = line.boundingBox.height().coerceAtLeast(12f)
            val expanded = expandSolidQuadWithInkScan(target, line, colors)
            val expandStroke = (lineH * 0.16f).coerceIn(4f, 12f)

            paint.color = bgColor
            strokePaint.color = bgColor
            strokePaint.strokeWidth = expandStroke
            featherPaint.color = bgColor
            featherPaint.strokeWidth = expandStroke + 3.5f

            path.reset()
            path.moveTo(expanded[0].x, expanded[0].y)
            path.lineTo(expanded[1].x, expanded[1].y)
            path.lineTo(expanded[2].x, expanded[2].y)
            path.lineTo(expanded[3].x, expanded[3].y)
            path.close()
            canvas.drawPath(path, featherPaint)
            canvas.drawPath(path, paint)
            canvas.drawPath(path, strokePaint)
        }
    }

    /**
     * Expands a solid-background text quad by scanning outward along its baseline (left/right)
     * and normal (top/bottom) for clipped foreground ink (e.g. half of a wide leading 'w'/'M',
     * missed quotes/punctuation, or clipped descenders) while stopping strictly before colorful
     * photo edges or solid panel borders.
     */
    private fun expandSolidQuadWithInkScan(
        bitmap: Bitmap,
        line: DetectedTextLine,
        colors: SampledRegionColors
    ): List<PointF> {
        val c = line.cornerPoints
        if (c.size != 4) return c
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 2 || h <= 2) return c

        val dx = ((c[1].x - c[0].x) + (c[2].x - c[3].x)) * 0.5f
        val dy = ((c[1].y - c[0].y) + (c[2].y - c[3].y)) * 0.5f
        val lineW = hypot(dx, dy).coerceAtLeast(1f)
        val ux = dx / lineW
        val uy = dy / lineW

        val hx = ((c[3].x - c[0].x) + (c[2].x - c[1].x)) * 0.5f
        val hy = ((c[3].y - c[0].y) + (c[2].y - c[1].y)) * 0.5f
        val lineH = hypot(hx, hy).coerceAtLeast(12f)
        val nx = hx / lineH
        val ny = hy / lineH

        val bgR = Color.red(colors.backgroundArgb)
        val bgG = Color.green(colors.backgroundArgb)
        val bgB = Color.blue(colors.backgroundArgb)
        val bgLum = (77 * bgR + 150 * bgG + 29 * bgB) shr 8

        val fgR = Color.red(colors.foregroundArgb)
        val fgG = Color.green(colors.foregroundArgb)
        val fgB = Color.blue(colors.foregroundArgb)
        val fgLum = (77 * fgR + 150 * fgG + 29 * fgB) shr 8
        val fgIsDark = fgLum < bgLum

        fun classifyPixel(px: Int): Int {
            // 0 = background, 1 = matching foreground ink, 2 = foreign/photo edge
            val r = Color.red(px)
            val g = Color.green(px)
            val b = Color.blue(px)
            val distBg = abs(r - bgR) + abs(g - bgG) + abs(b - bgB)
            if (distBg <= 46) return 0
            val lum = (77 * r + 150 * g + 29 * b) shr 8
            val polarityMatches = if (fgIsDark) lum < bgLum - 18 else lum > bgLum + 18
            if (!polarityMatches) return 2
            val distFg = abs(r - fgR) + abs(g - fgG) + abs(b - fgB)
            // Accept anti-aliased gray/blended ink along the bg->fg line, reject vivid unrelated hues
            val maxSatBg = max(bgR, max(bgG, bgB)) - min(bgR, min(bgG, bgB))
            val maxSatFg = max(fgR, max(fgG, fgB)) - min(fgR, min(fgG, fgB))
            val pxSat = max(r, max(g, b)) - min(r, min(g, b))
            val allowedSat = max(maxSatBg, maxSatFg) + 55
            return if (pxSat <= allowedSat || distFg <= 140) 1 else 2
        }

        fun scanHorizontal(isLeft: Boolean): Float {
            val basePad = (lineH * 0.22f).coerceIn(6f, 18f)
            val extraMargin = (lineH * 0.18f).coerceIn(5f, 14f)
            val maxScan = (lineH * 1.35f).roundToInt().coerceIn(24, 110)
            val maxGap = (lineH * 0.48f).roundToInt().coerceIn(10, 34)
            val dir = if (isLeft) -1f else 1f
            val anchorTopX = if (isLeft) c[0].x else c[1].x
            val anchorTopY = if (isLeft) c[0].y else c[1].y
            val verticalSamples = 11

            var farthestInk = 0
            var gapSinceInk = 0
            var consecutiveForeign = 0
            var safeBgExtent = maxScan

            for (s in 1..maxScan) {
                val colBaseX = anchorTopX + ux * dir * s
                val colBaseY = anchorTopY + uy * dir * s
                var inkHits = 0
                var foreignHits = 0
                var validSamples = 0
                for (k in 0 until verticalSamples) {
                    val t = 0.12f + (0.76f * k / (verticalSamples - 1))
                    val sx = (colBaseX + hx * t).roundToInt()
                    val sy = (colBaseY + hy * t).roundToInt()
                    if (sx !in 0 until w || sy !in 0 until h) continue
                    validSamples++
                    when (classifyPixel(bitmap.getPixel(sx, sy))) {
                        1 -> inkHits++
                        2 -> foreignHits++
                    }
                }
                if (validSamples == 0) {
                    safeBgExtent = min(safeBgExtent, s - 1)
                    break
                }
                if (foreignHits >= 3) {
                    consecutiveForeign++
                    if (consecutiveForeign >= 2) {
                        safeBgExtent = min(safeBgExtent, max(0, s - 2))
                        break
                    }
                } else {
                    consecutiveForeign = 0
                }

                // Full-height solid dark bar (like a vertical panel divider) is not text ink
                val isSolidDivider = inkHits >= validSamples && validSamples >= 8
                if (inkHits >= 1 && !isSolidDivider && foreignHits <= 2) {
                    farthestInk = s
                    gapSinceInk = 0
                } else if (isSolidDivider) {
                    safeBgExtent = min(safeBgExtent, max(0, s - 1))
                    break
                } else {
                    gapSinceInk++
                    if (gapSinceInk > maxGap) break
                }
            }

            // Confirm the scan returns to clean background right past farthestInk (so we never
            // eat into a dark grayscale photo or black frame adjacent to the text).
            var verifiedInk = 0
            if (farthestInk > 0) {
                var cleanColsAfter = 0
                val checkEnd = min(maxScan + 6, farthestInk + 6)
                for (s in (farthestInk + 1)..checkEnd) {
                    val colBaseX = anchorTopX + ux * dir * s
                    val colBaseY = anchorTopY + uy * dir * s
                    var bgHits = 0
                    var valid = 0
                    for (k in 0 until verticalSamples) {
                        val t = 0.12f + (0.76f * k / (verticalSamples - 1))
                        val sx = (colBaseX + hx * t).roundToInt()
                        val sy = (colBaseY + hy * t).roundToInt()
                        if (sx !in 0 until w || sy !in 0 until h) continue
                        valid++
                        if (classifyPixel(bitmap.getPixel(sx, sy)) == 0) bgHits++
                    }
                    if (valid == 0 || bgHits >= (valid * 0.72f).roundToInt()) {
                        cleanColsAfter++
                    }
                }
                if (cleanColsAfter >= 2) {
                    verifiedInk = farthestInk
                }
            }

            val desired = if (verifiedInk > 0) {
                max(basePad, verifiedInk + extraMargin)
            } else {
                basePad
            }
            return desired.coerceAtMost(safeBgExtent.toFloat().coerceAtLeast(4f))
        }

        fun scanVertical(isTop: Boolean): Float {
            val basePad = (lineH * 0.10f).coerceIn(3f, 8f)
            val maxScan = (lineH * 0.28f).roundToInt().coerceIn(4, 18)
            val dir = if (isTop) -1f else 1f
            val anchorLeftX = if (isTop) c[0].x else c[3].x
            val anchorLeftY = if (isTop) c[0].y else c[3].y
            val horizontalSamples = 18

            var farthestInk = 0
            var gap = 0
            for (s in 0..maxScan) {
                val rowBaseX = anchorLeftX + nx * dir * s
                val rowBaseY = anchorLeftY + ny * dir * s
                var inkHits = 0
                var foreignHits = 0
                for (k in 0 until horizontalSamples) {
                    val t = 0.05f + (0.90f * k / (horizontalSamples - 1))
                    val sx = (rowBaseX + dx * t).roundToInt()
                    val sy = (rowBaseY + dy * t).roundToInt()
                    if (sx !in 0 until w || sy !in 0 until h) continue
                    when (classifyPixel(bitmap.getPixel(sx, sy))) {
                        1 -> inkHits++
                        2 -> foreignHits++
                    }
                }
                if (foreignHits >= 4) break
                if (inkHits >= 1) {
                    farthestInk = s
                    gap = 0
                } else {
                    gap++
                    // Only follow ink directly connected to the box edge (descenders/ascenders);
                    // stop immediately on a 2px gap so we never cross into an adjacent line.
                    if (gap >= 2) break
                }
            }
            return if (farthestInk > 0) max(basePad, farthestInk + 3f) else basePad
        }

        val padLeft = scanHorizontal(isLeft = true)
        val padRight = scanHorizontal(isLeft = false)
        val padTop = scanVertical(isTop = true)
        val padBottom = scanVertical(isTop = false)

        return listOf(
            PointF(
                (c[0].x - ux * padLeft - nx * padTop).coerceIn(0f, w.toFloat()),
                (c[0].y - uy * padLeft - ny * padTop).coerceIn(0f, h.toFloat())
            ),
            PointF(
                (c[1].x + ux * padRight - nx * padTop).coerceIn(0f, w.toFloat()),
                (c[1].y + uy * padRight - ny * padTop).coerceIn(0f, h.toFloat())
            ),
            PointF(
                (c[2].x + ux * padRight + nx * padBottom).coerceIn(0f, w.toFloat()),
                (c[2].y + uy * padRight + ny * padBottom).coerceIn(0f, h.toFloat())
            ),
            PointF(
                (c[3].x - ux * padLeft + nx * padBottom).coerceIn(0f, w.toFloat()),
                (c[3].y - uy * padLeft + ny * padBottom).coerceIn(0f, h.toFloat())
            )
        )
    }

    /**
     * Expands a 4-corner text polygon proportionally along its baseline and height normal
     * so textured-background inpainting masks also cover slightly clipped leading/trailing glyphs.
     */
    private fun expandQuadUniformly(
        line: DetectedTextLine,
        imgWidth: Int,
        imgHeight: Int,
        padXFraction: Float,
        padYFraction: Float
    ): List<PointF> {
        val c = line.cornerPoints
        if (c.size != 4) return c
        val dx = ((c[1].x - c[0].x) + (c[2].x - c[3].x)) * 0.5f
        val dy = ((c[1].y - c[0].y) + (c[2].y - c[3].y)) * 0.5f
        val lineW = hypot(dx, dy).coerceAtLeast(1f)
        val ux = dx / lineW
        val uy = dy / lineW

        val hx = ((c[3].x - c[0].x) + (c[2].x - c[1].x)) * 0.5f
        val hy = ((c[3].y - c[0].y) + (c[2].y - c[1].y)) * 0.5f
        val lineH = hypot(hx, hy).coerceAtLeast(12f)
        val nx = hx / lineH
        val ny = hy / lineH

        val padX = (lineH * padXFraction).coerceIn(6f, 20f)
        val padY = (lineH * padYFraction).coerceIn(3f, 12f)
        val maxW = imgWidth.toFloat()
        val maxH = imgHeight.toFloat()

        return listOf(
            PointF((c[0].x - ux * padX - nx * padY).coerceIn(0f, maxW), (c[0].y - uy * padX - ny * padY).coerceIn(0f, maxH)),
            PointF((c[1].x + ux * padX - nx * padY).coerceIn(0f, maxW), (c[1].y + uy * padX - ny * padY).coerceIn(0f, maxH)),
            PointF((c[2].x + ux * padX + nx * padY).coerceIn(0f, maxW), (c[2].y + uy * padX + ny * padY).coerceIn(0f, maxH)),
            PointF((c[3].x - ux * padX + nx * padY).coerceIn(0f, maxW), (c[3].y - uy * padX + ny * padY).coerceIn(0f, maxH))
        )
    }

    private fun buildBinaryPolygonMask(
        width: Int,
        height: Int,
        lines: List<DetectedTextLine>,
        indices: List<Int>
    ): ByteArray {
        val maskBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
        val canvas = Canvas(maskBitmap)
        val paint = Paint().apply {
            color = Color.WHITE
            style = Paint.Style.FILL_AND_STROKE
            strokeWidth = 4f
            isAntiAlias = false
        }
        val path = Path()
        for (idx in indices) {
            val expanded = expandQuadUniformly(
                line = lines[idx],
                imgWidth = width,
                imgHeight = height,
                padXFraction = 0.22f,
                padYFraction = 0.12f
            )
            if (expanded.size != 4) continue
            path.reset()
            path.moveTo(expanded[0].x, expanded[0].y)
            path.lineTo(expanded[1].x, expanded[1].y)
            path.lineTo(expanded[2].x, expanded[2].y)
            path.lineTo(expanded[3].x, expanded[3].y)
            path.close()
            canvas.drawPath(path, paint)
        }
        val bytes = ByteArray(width * height)
        val buf = java.nio.ByteBuffer.wrap(bytes)
        maskBitmap.copyPixelsToBuffer(buf)
        maskBitmap.recycle()
        return bytes
    }

    private fun dilateMaskBytes(src: ByteArray, width: Int, height: Int, radius: Int): ByteArray {
        val dst = ByteArray(src.size)
        for (y in 0 until height) {
            val yStart = max(0, y - radius)
            val yEnd = min(height - 1, y + radius)
            for (x in 0 until width) {
                val xStart = max(0, x - radius)
                val xEnd = min(width - 1, x + radius)
                var hit = false
                var ny = yStart
                while (ny <= yEnd && !hit) {
                    val rowOff = ny * width
                    var nx = xStart
                    while (nx <= xEnd) {
                        if (src[rowOff + nx].toInt() != 0) {
                            hit = true
                            break
                        }
                        nx++
                    }
                    ny++
                }
                if (hit) dst[y * width + x] = 0xFF.toByte()
            }
        }
        return dst
    }

    override fun close() {
        liteRtInpaintEngine.close()
    }

    companion object {
        private const val TAG = "InpaintEngine"
    }
}
