package io.github.panictitan.offlinelens.vision.style

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.util.Log
import io.github.panictitan.offlinelens.domain.model.DetectedFontFamily
import io.github.panictitan.offlinelens.domain.model.DetectedTextLine
import io.github.panictitan.offlinelens.domain.model.DetectedTextStyle
import io.github.panictitan.offlinelens.domain.model.SampledRegionColors
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * OpenCV-powered on-device Typography Style Analyzer.
 *
 * Inspects each detected text line directly on the original (pre-erasure) frame to estimate:
 * 1. **Font Weight (300–800)**: Perspective-rectified Otsu mask -> OpenCV L2 Euclidean
 *    Distance Transform (`Imgproc.distanceTransform`) medial-axis stroke thickness / cap height.
 * 2. **Slant & Italic Angle**: Dual-signal detector fusing OpenCV Sobel near-vertical stem
 *    gradient orientation (`Imgproc.Sobel`) with multi-angle horizontal shear-projection sharpness.
 * 3. **Font Family (Sans-Serif / Serif / Monospace)**:
 *    - Monospace via OpenCV connected-component horizontal pitch regularity across wide + narrow glyphs.
 *    - Serif via lateral horizontal terminal-wing energy at baseline/cap-line relative to stem mid-body
 *      combined with Distance-Transform stroke width modulation (`p85 / p25`).
 */
class TextStyleAnalyzer {

    fun clearCache() {
        // No-op: each static image is analyzed at full precision
    }

    /**
     * Analyzes typography style for every line in [lines] using the original [sourceBitmap].
     * Converts the bitmap to an OpenCV Mat once per image and releases all native Mats deterministically.
     */
    fun analyzeLines(
        sourceBitmap: Bitmap,
        lines: List<DetectedTextLine>,
        sampledColors: List<SampledRegionColors>,
        isOpenCvReady: Boolean
    ): List<DetectedTextStyle> {
        if (lines.isEmpty() || sourceBitmap.isRecycled) {
            return List(lines.size) { DetectedTextStyle() }
        }
        if (!isOpenCvReady) {
            return lines.indices.map { idx ->
                fallbackFromSampledColors(sampledColors.getOrNull(idx))
            }
        }

        val fullRgba = Mat()
        return try {
            Utils.bitmapToMat(sourceBitmap, fullRgba)
            val warpH = 56

            lines.mapIndexed { idx, line ->
                val colors = sampledColors.getOrNull(idx)
                analyzeSingleLine(
                    fullRgba = fullRgba,
                    line = line,
                    colors = colors,
                    canonicalHeight = warpH
                )
            }
        } catch (t: Throwable) {
            Log.w(TAG, "OpenCV style analysis failed; falling back to stroke density", t)
            lines.indices.map { idx -> fallbackFromSampledColors(sampledColors.getOrNull(idx)) }
        } finally {
            fullRgba.release()
        }
    }

    private fun analyzeSingleLine(
        fullRgba: Mat,
        line: DetectedTextLine,
        colors: SampledRegionColors?,
        canonicalHeight: Int
    ): DetectedTextStyle {
        val corners = line.cornerPoints
        if (corners.size != 4) return fallbackFromSampledColors(colors)

        val imgW = fullRgba.cols()
        val imgH = fullRgba.rows()
        if (imgW < 8 || imgH < 8) return fallbackFromSampledColors(colors)

        val topW = hypot(corners[1].x - corners[0].x, corners[1].y - corners[0].y)
        val botW = hypot(corners[2].x - corners[3].x, corners[2].y - corners[3].y)
        val leftH = hypot(corners[3].x - corners[0].x, corners[3].y - corners[0].y)
        val rightH = hypot(corners[2].x - corners[1].x, corners[2].y - corners[1].y)
        val rawW = (topW + botW) * 0.5f
        val rawH = (leftH + rightH) * 0.5f
        if (rawW < 10f || rawH < 8f) return fallbackFromSampledColors(colors)

        val targetH = canonicalHeight
        val targetW = ((rawW / rawH) * targetH).roundToInt().coerceIn(32, 640)

        // Tight axis-aligned ROI around the 4 corners (with 4px margin) to keep perspective warp cheap
        val minX = floor(corners.minOf { it.x }).toInt().coerceIn(0, imgW - 1)
        val minY = floor(corners.minOf { it.y }).toInt().coerceIn(0, imgH - 1)
        val maxX = ceil(corners.maxOf { it.x }).toInt().coerceIn(minX + 1, imgW)
        val maxY = ceil(corners.maxOf { it.y }).toInt().coerceIn(minY + 1, imgH)
        val pad = 4
        val roiX = max(0, minX - pad)
        val roiY = max(0, minY - pad)
        val roiW = min(imgW - roiX, (maxX - minX) + pad * 2)
        val roiH = min(imgH - roiY, (maxY - minY) + pad * 2)
        if (roiW < 4 || roiH < 4) return fallbackFromSampledColors(colors)

        val subRgba = fullRgba.submat(Rect(roiX, roiY, roiW, roiH))
        val subGray = Mat()
        val warpedGray = Mat()
        val fgMask = Mat()
        val srcPts = MatOfPoint2f(
            Point((corners[0].x - roiX).toDouble(), (corners[0].y - roiY).toDouble()),
            Point((corners[1].x - roiX).toDouble(), (corners[1].y - roiY).toDouble()),
            Point((corners[2].x - roiX).toDouble(), (corners[2].y - roiY).toDouble()),
            Point((corners[3].x - roiX).toDouble(), (corners[3].y - roiY).toDouble())
        )
        val dstPts = MatOfPoint2f(
            Point(0.0, 0.0),
            Point((targetW - 1).toDouble(), 0.0),
            Point((targetW - 1).toDouble(), (targetH - 1).toDouble()),
            Point(0.0, (targetH - 1).toDouble())
        )
        val perspMat = Imgproc.getPerspectiveTransform(srcPts, dstPts)

        return try {
            Imgproc.cvtColor(subRgba, subGray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.warpPerspective(
                subGray,
                warpedGray,
                perspMat,
                Size(targetW.toDouble(), targetH.toDouble()),
                Imgproc.INTER_LINEAR,
                Core.BORDER_REPLICATE
            )

            // Determine ink polarity (dark ink on light bg vs light ink on dark bg)
            val fgIsDark = determineInkIsDark(warpedGray, colors)
            val threshType = if (fgIsDark) {
                Imgproc.THRESH_BINARY_INV or Imgproc.THRESH_OTSU
            } else {
                Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU
            }
            Imgproc.threshold(warpedGray, fgMask, 0.0, 255.0, threshType)

            val totalPx = targetW * targetH
            val fgCount = Core.countNonZero(fgMask)
            val fgRatio = fgCount.toFloat() / totalPx.toFloat()
            if (fgRatio < 0.025f || fgRatio > 0.85f) {
                return fallbackFromSampledColors(colors)
            }

            // Extract binary mask bytes once for fast row/column & shear analytics
            val maskBytes = ByteArray(totalPx)
            fgMask.get(0, 0, maskBytes)

            // Locate actual ink cap/baseline band [inkTop, inkBottom] inside the rectified strip
            val (inkTop, inkBottom) = findVerticalInkBounds(maskBytes, targetW, targetH)
            val inkH = (inkBottom - inkTop + 1).coerceAtLeast(10)

            // 1. Font Weight & Stroke Width Modulation via OpenCV L2 Distance Transform
            val strokeMetrics = measureStrokeMetricsOpenCv(fgMask, inkH)
            val fontWeight = mapStrokeRatioToWeight(
                strokeRatio = strokeMetrics.medianStrokeRatio,
                fgRatio = fgRatio,
                rawLineH = rawH
            )

            // 2. Font Slant & Italic Detection via OpenCV Sobel Stem Gradients + Shear Projection
            val slantMetrics = detectSlantAndItalic(
                warpedGray = warpedGray,
                maskBytes = maskBytes,
                width = targetW,
                height = targetH,
                inkTop = inkTop,
                inkBottom = inkBottom,
                fgIsDark = fgIsDark
            )

            // 3. Font Family (Monospace / Serif / Sans-Serif)
            val fontFamily = detectFontFamily(
                fgMask = fgMask,
                maskBytes = maskBytes,
                width = targetW,
                height = targetH,
                inkTop = inkTop,
                inkBottom = inkBottom,
                lineText = line.text,
                slantDegrees = if (slantMetrics.isItalic) slantMetrics.slantDegrees else 0f,
                strokeModulation = strokeMetrics.p85ToP25Ratio,
                rawLineH = rawH
            )

            val confidence = (
                (min(rawH, 36f) / 36f) * 0.5f +
                    (min(line.text.length, 16) / 16f) * 0.3f +
                    (if (colors?.isSolidBackground == true) 0.2f else 0.1f)
                ).coerceIn(0.2f, 0.98f)

            DetectedTextStyle(
                fontFamily = fontFamily,
                fontWeight = fontWeight,
                isItalic = slantMetrics.isItalic,
                slantDegrees = slantMetrics.slantDegrees,
                strokeWidthRatio = strokeMetrics.medianStrokeRatio,
                confidence = confidence
            )
        } finally {
            subRgba.release()
            subGray.release()
            warpedGray.release()
            fgMask.release()
            srcPts.release()
            dstPts.release()
            perspMat.release()
        }
    }

    private fun determineInkIsDark(warpedGray: Mat, colors: SampledRegionColors?): Boolean {
        if (colors != null) {
            val fgLum = (77 * Color.red(colors.foregroundArgb) +
                150 * Color.green(colors.foregroundArgb) +
                29 * Color.blue(colors.foregroundArgb)) shr 8
            val bgLum = (77 * Color.red(colors.backgroundArgb) +
                150 * Color.green(colors.backgroundArgb) +
                29 * Color.blue(colors.backgroundArgb)) shr 8
            if (abs(fgLum - bgLum) >= 18) {
                return fgLum < bgLum
            }
        }
        // Fallback: compare border mean luminance to overall mean luminance
        val meanVal = Core.mean(warpedGray).`val`[0]
        return meanVal >= 120.0
    }

    private fun findVerticalInkBounds(mask: ByteArray, w: Int, h: Int): Pair<Int, Int> {
        val rowCounts = IntArray(h)
        var maxRow = 0
        for (y in 0 until h) {
            var count = 0
            val off = y * w
            for (x in 0 until w) {
                if (mask[off + x].toInt() != 0) count++
            }
            rowCounts[y] = count
            if (count > maxRow) maxRow = count
        }
        val thresh = max(2, (maxRow * 0.08f).roundToInt())
        var top = 0
        while (top < h - 1 && rowCounts[top] < thresh) top++
        var bottom = h - 1
        while (bottom > top && rowCounts[bottom] < thresh) bottom--
        if (bottom - top < 8) return 0 to (h - 1)
        return top to bottom
    }

    private data class StrokeMetrics(
        val medianStrokeRatio: Float,
        val p85ToP25Ratio: Float
    )

    /**
     * Uses OpenCV L2 Distance Transform + 3x3 morphological local-maxima ridge extraction
     * to measure true medial-axis stroke thickness and stroke-width modulation.
     */
    private fun measureStrokeMetricsOpenCv(fgMask: Mat, inkH: Int): StrokeMetrics {
        val distMat = Mat()
        val dilatedDist = Mat()
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
        return try {
            Imgproc.distanceTransform(fgMask, distMat, Imgproc.DIST_L2, 3)
            Imgproc.dilate(distMat, dilatedDist, kernel)

            val total = distMat.rows() * distMat.cols()
            val distArr = FloatArray(total)
            val dilArr = FloatArray(total)
            distMat.get(0, 0, distArr)
            dilatedDist.get(0, 0, dilArr)

            val ridgeRadii = ArrayList<Float>(total / 10 + 16)
            for (i in 0 until total) {
                val d = distArr[i]
                if (d >= 0.85f && d >= dilArr[i] - 0.05f) {
                    ridgeRadii.add(d)
                }
            }
            if (ridgeRadii.size < 8) {
                // Very thin strokes (radius ~0.5..1.0px): collect all positive distance pixels
                for (i in 0 until total) {
                    val d = distArr[i]
                    if (d > 0.4f) ridgeRadii.add(d)
                }
            }
            if (ridgeRadii.isEmpty()) {
                return StrokeMetrics(medianStrokeRatio = 0.12f, p85ToP25Ratio = 1.2f)
            }

            ridgeRadii.sort()
            val n = ridgeRadii.size
            val medRadius = ridgeRadii[n / 2]
            val p25 = ridgeRadii[(n * 0.25f).toInt().coerceIn(0, n - 1)].coerceAtLeast(0.5f)
            val p85 = ridgeRadii[(n * 0.85f).toInt().coerceIn(0, n - 1)]

            // True stroke diameter is approximately 2 * ridgeRadius - 0.5 (accounting for discrete grid)
            val strokeThicknessPx = max(1.0f, medRadius * 2.0f - 0.4f)
            val ratio = (strokeThicknessPx / inkH.toFloat()).coerceIn(0.04f, 0.42f)
            val modulation = (p85 / p25).coerceIn(1.0f, 4.0f)

            StrokeMetrics(medianStrokeRatio = ratio, p85ToP25Ratio = modulation)
        } finally {
            distMat.release()
            dilatedDist.release()
            kernel.release()
        }
    }

    /**
     * Maps normalized medial-axis stroke width ratio (`strokeThickness / inkHeight`)
     * to authentic CSS / Android typography weights (300..800).
     */
    private fun mapStrokeRatioToWeight(
        strokeRatio: Float,
        fgRatio: Float,
        rawLineH: Float
    ): Int {
        // Slightly attenuate stroke ratio for very small low-res text where anti-aliasing widens 1px strokes
        val lowResAdjustment = if (rawLineH < 20f) 0.86f else 1.0f
        val effective = strokeRatio * lowResAdjustment
        val baseWeight = when {
            effective >= 0.255f -> 800
            effective >= 0.195f -> 700
            effective >= 0.158f -> 600
            effective >= 0.128f -> 500
            effective <= 0.082f -> 300
            else -> 400
        }
        // Sanity check: bold/extrabold text rarely has ultra-sparse foreground coverage
        return if (baseWeight >= 700 && fgRatio < 0.14f) 600 else baseWeight
    }

    private data class SlantMetrics(
        val isItalic: Boolean,
        val slantDegrees: Float
    )

    /**
     * Fuses two independent OpenCV/geometric signals to detect italic/oblique slant without
     * false positives from curved letters or camera tilt:
     * 1. Sobel gradient orientation on strong near-vertical strokes (`atan(gy / gx)`).
     * 2. Vertical column-projection sharpness under candidate horizontal shear angles.
     */
    private fun detectSlantAndItalic(
        warpedGray: Mat,
        maskBytes: ByteArray,
        width: Int,
        height: Int,
        inkTop: Int,
        inkBottom: Int,
        fgIsDark: Boolean
    ): SlantMetrics {
        // Signal 1: OpenCV Sobel gradient orientation on near-vertical strokes
        val gxMat = Mat()
        val gyMat = Mat()
        val sobelAngleDeg: Float
        val sobelEdgeCount: Int
        try {
            Imgproc.Sobel(warpedGray, gxMat, CvType.CV_32F, 1, 0, 3)
            Imgproc.Sobel(warpedGray, gyMat, CvType.CV_32F, 0, 1, 3)

            val total = width * height
            val gxArr = FloatArray(total)
            val gyArr = FloatArray(total)
            gxMat.get(0, 0, gxArr)
            gyMat.get(0, 0, gyArr)

            // Focus on the central 70% vertical body (stems, excluding horizontal serifs & baselines)
            val bodyTop = max(1, inkTop + ((inkBottom - inkTop) * 0.16f).roundToInt())
            val bodyBot = min(height - 2, inkBottom - ((inkBottom - inkTop) * 0.16f).roundToInt())

            // Build magnitude-weighted histogram across [-24..+28] degrees (1-degree bins)
            val binMin = -24
            val binMax = 28
            val bins = FloatArray(binMax - binMin + 1)
            var count = 0

            for (y in bodyTop..bodyBot) {
                val rowOff = y * width
                for (x in 1 until width - 1) {
                    val idx = rowOff + x
                    val gx = gxArr[idx]
                    val gy = gyArr[idx]
                    val absGx = abs(gx)
                    val absGy = abs(gy)
                    // Select strong near-vertical stroke edges (|theta| <= ~32 deg)
                    if (absGx < 28f || absGy > absGx * 0.62f) continue
                    // Confirm pixel sits on/adjacent to foreground ink
                    if (maskBytes[idx].toInt() == 0 &&
                        maskBytes[idx - 1].toInt() == 0 &&
                        maskBytes[idx + 1].toInt() == 0
                    ) {
                        continue
                    }
                    // For a right-leaning italic stroke (x + y*tan(theta) = c), gy/gx = +tan(theta)
                    val angleRad = atan((gy / gx).toDouble())
                    val deg = (angleRad * 180.0 / PI).toFloat()
                    val bin = deg.roundToInt()
                    if (bin in binMin..binMax) {
                        bins[bin - binMin] += absGx
                        count++
                    }
                }
            }
            sobelEdgeCount = count

            // Compute weighted median & peak angle from histogram
            val totalWeight = bins.sum()
            sobelAngleDeg = if (totalWeight > 0f && count >= 18) {
                val half = totalWeight * 0.5f
                var acc = 0f
                var med = 0f
                for (i in bins.indices) {
                    acc += bins[i]
                    if (acc >= half) {
                        med = (binMin + i).toFloat()
                        break
                    }
                }
                med
            } else {
                0f
            }
        } finally {
            gxMat.release()
            gyMat.release()
        }

        // Signal 2: Multi-angle horizontal shear projection sharpness
        val candidateAngles = floatArrayOf(-8f, -4f, 0f, 3f, 6f, 9f, 12f, 15f, 18f, 21f)
        val centerY = (inkTop + inkBottom) * 0.5f
        val colProj = IntArray(width)
        var zeroScore = 0.0
        var bestScore = -1.0
        var bestAngle = 0f

        for (deg in candidateAngles) {
            colProj.fill(0)
            val tanVal = tan(deg * PI / 180.0).toFloat()
            for (y in inkTop..inkBottom) {
                val shift = ((y - centerY) * tanVal).roundToInt()
                val rowOff = y * width
                for (x in 0 until width) {
                    if (maskBytes[rowOff + x].toInt() != 0) {
                        val sx = x + shift
                        if (sx in 0 until width) {
                            colProj[sx]++
                        }
                    }
                }
            }
            // Sharpness = column energy (sum of squares) + edge contrast (sum of squared diffs)
            var energy = 0.0
            var edgeContrast = 0.0
            for (x in 0 until width) {
                val c = colProj[x].toDouble()
                energy += c * c
                if (x > 0) {
                    val d = c - colProj[x - 1].toDouble()
                    edgeContrast += d * d
                }
            }
            val score = energy + edgeContrast * 0.75
            if (deg == 0f) zeroScore = score
            if (score > bestScore) {
                bestScore = score
                bestAngle = deg
            }
        }

        val shearGain = if (zeroScore > 0.0) ((bestScore - zeroScore) / zeroScore).toFloat() else 0f

        // Fuse both signals conservatively so upright text never falsely turns italic
        val strongDualAgreement = sobelEdgeCount >= 18 &&
            sobelAngleDeg >= 5.5f &&
            bestAngle >= 6f &&
            shearGain >= 0.06f
        val veryStrongSobel = sobelEdgeCount >= 24 &&
            sobelAngleDeg >= 8.5f &&
            bestAngle >= 3f &&
            shearGain >= 0.02f
        val veryStrongShear = bestAngle >= 9f &&
            shearGain >= 0.16f &&
            sobelAngleDeg >= 4.0f

        val isItalic = strongDualAgreement || veryStrongSobel || veryStrongShear
        val finalSlant = if (isItalic) {
            (sobelAngleDeg * 0.6f + bestAngle * 0.4f).coerceIn(7f, 22f)
        } else {
            0f
        }
        return SlantMetrics(isItalic = isItalic, slantDegrees = finalSlant)
    }

    /**
     * Classifies font family into MONOSPACE, SERIF, or SANS_SERIF using:
     * 1. Connected-component pitch regularity (for Monospace, when wide + narrow glyphs coexist).
     * 2. Baseline/cap-line horizontal serif-foot energy relative to mid-stem body + stroke modulation.
     */
    private fun detectFontFamily(
        fgMask: Mat,
        maskBytes: ByteArray,
        width: Int,
        height: Int,
        inkTop: Int,
        inkBottom: Int,
        lineText: String,
        slantDegrees: Float,
        strokeModulation: Float,
        rawLineH: Float
    ): DetectedFontFamily {
        val inkH = (inkBottom - inkTop + 1).coerceAtLeast(10)

        // 1. Check MONOSPACE via OpenCV connected-component horizontal pitch consistency
        if (isLikelyMonospace(fgMask, width, inkH, lineText)) {
            return DetectedFontFamily.MONOSPACE
        }

        // 2. Check SERIF via OpenCV vertical-stem isolation + baseline/cap-line lateral serif wings
        // Require decent resolution so compression artifacts don't mimic tiny serifs
        if (rawLineH >= 18f && inkH >= 18 && lineText.count { it.isLetter() } >= 4) {
            if (isLikelySerif(fgMask, maskBytes, width, height, inkTop, inkBottom, slantDegrees, strokeModulation)) {
                return DetectedFontFamily.SERIF
            }
        }

        return DetectedFontFamily.SANS_SERIF
    }

    private fun isLikelyMonospace(
        fgMask: Mat,
        width: Int,
        inkH: Int,
        lineText: String
    ): Boolean {
        val nonSpace = lineText.filter { !it.isWhitespace() }
        if (nonSpace.length < 7) return false
        // Must contain both narrow ('i','l','1','t','r') and normal/wide letters to distinguish from proportional
        val hasNarrow = nonSpace.any { it in "ilI1|!.,:;ft" }
        val hasWide = nonSpace.any { it in "mwMWoaeunhdbpgqHANOE" }
        if (!hasNarrow || !hasWide) return false

        val labels = Mat()
        val stats = Mat()
        val centroids = Mat()
        return try {
            val count = Imgproc.connectedComponentsWithStats(fgMask, labels, stats, centroids)
            if (count < 7) return false

            data class CompBox(val left: Int, val right: Int, val top: Int, val height: Int, val area: Int)
            val boxes = ArrayList<CompBox>(count)
            for (i in 1 until count) {
                val area = stats.get(i, Imgproc.CC_STAT_AREA)[0].toInt()
                val bw = stats.get(i, Imgproc.CC_STAT_WIDTH)[0].toInt()
                val bh = stats.get(i, Imgproc.CC_STAT_HEIGHT)[0].toInt()
                val bx = stats.get(i, Imgproc.CC_STAT_LEFT)[0].toInt()
                val by = stats.get(i, Imgproc.CC_STAT_TOP)[0].toInt()
                // Ignore tiny dots (i/j tittles, noise) and merged multi-glyph ligatures
                if (area < 12 || bh < inkH * 0.35f || bw > inkH * 1.35f) continue
                boxes.add(CompBox(bx, bx + bw, by, bh, area))
            }
            if (boxes.size < 6) return false
            boxes.sortBy { it.left }

            // Merge horizontally overlapping pieces of the same glyph (e.g., '=', ':', '"')
            val glyphs = mutableListOf<Pair<Float, Float>>() // (centerX, width)
            var curL = boxes[0].left
            var curR = boxes[0].right
            for (i in 1 until boxes.size) {
                val b = boxes[i]
                if (b.left <= curR - 1) {
                    curR = max(curR, b.right)
                } else {
                    glyphs.add(((curL + curR) * 0.5f) to (curR - curL).toFloat())
                    curL = b.left
                    curR = b.right
                }
            }
            glyphs.add(((curL + curR) * 0.5f) to (curR - curL).toFloat())
            if (glyphs.size < 6) return false

            val rawDiffs = ArrayList<Float>(glyphs.size - 1)
            for (i in 1 until glyphs.size) {
                val dx = glyphs[i].first - glyphs[i - 1].first
                if (dx > inkH * 0.25f) rawDiffs.add(dx)
            }
            if (rawDiffs.size < 5) return false

            val sortedDiffs = rawDiffs.sorted()
            val medPitch = sortedDiffs[sortedDiffs.size / 2]
            // Keep single-character advances (exclude multi-space word gaps)
            val charAdvances = rawDiffs.filter { it in (medPitch * 0.65f)..(medPitch * 1.40f) }
            if (charAdvances.size < 5) return false

            val mean = charAdvances.average().toFloat()
            val variance = charAdvances.map { (it - mean) * (it - mean) }.average().toFloat()
            val cv = sqrt(variance) / mean.coerceAtLeast(1f)

            // Also verify total advance spans match character count * pitch reasonably
            val estimatedCharSpan = (lineText.length * mean)
            val spanRatio = width.toFloat() / estimatedCharSpan.coerceAtLeast(1f)

            cv < 0.115f && spanRatio in 0.84f..1.18f
        } finally {
            labels.release()
            stats.release()
            centroids.release()
        }
    }

    /**
     * Detects Serif typography by isolating vertical stems with OpenCV morphological opening
     * and comparing lateral horizontal terminal extensions (serif feet) at the baseline/cap-line
     * against the mid-body of those exact stems, combined with stroke-width modulation.
     */
    private fun isLikelySerif(
        fgMask: Mat,
        maskBytes: ByteArray,
        width: Int,
        height: Int,
        inkTop: Int,
        inkBottom: Int,
        slantDegrees: Float,
        strokeModulation: Float
    ): Boolean {
        val inkH = (inkBottom - inkTop + 1).coerceAtLeast(12)
        // Deskew mask if italic so vertical morphological opening cleanly isolates stems
        val workingMask = Mat()
        val vertStems = Mat()
        val stemH = max(5, (inkH * 0.34f).roundToInt())
        val vertKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(1.0, stemH.toDouble()))

        return try {
            if (slantDegrees >= 5f) {
                val tanVal = tan(slantDegrees * PI / 180.0)
                val centerY = (inkTop + inkBottom) * 0.5
                val affine = Mat.zeros(2, 3, CvType.CV_64F)
                try {
                    affine.put(0, 0, 1.0, tanVal, -centerY * tanVal)
                    affine.put(1, 0, 0.0, 1.0, 0.0)
                    Imgproc.warpAffine(
                        fgMask,
                        workingMask,
                        affine,
                        Size(width.toDouble(), height.toDouble()),
                        Imgproc.INTER_NEAREST
                    )
                } finally {
                    affine.release()
                }
            } else {
                fgMask.copyTo(workingMask)
            }

            Imgproc.morphologyEx(workingMask, vertStems, Imgproc.MORPH_OPEN, vertKernel)

            val wBytes = ByteArray(width * height)
            val stemBytes = ByteArray(width * height)
            workingMask.get(0, 0, wBytes)
            vertStems.get(0, 0, stemBytes)

            // Find baseline row (last dense ink row in lower quarter of ink band)
            val baseSearchTop = inkTop + (inkH * 0.62f).roundToInt()
            var baselineY = inkBottom - 1
            var maxBaseDensity = 0
            for (y in baseSearchTop..min(height - 1, inkBottom)) {
                var c = 0
                val off = y * width
                for (x in 0 until width) {
                    if (wBytes[off + x].toInt() != 0) c++
                }
                if (c >= maxBaseDensity) {
                    maxBaseDensity = c
                    baselineY = y
                }
            }

            // Locate vertical stem runs at mid-body (around 50% of inkH)
            val midY = (inkTop + inkBottom) / 2
            val stemCenters = mutableListOf<Triple<Int, Int, Int>>() // (leftX, rightX, centerX)
            var x = 2
            while (x < width - 2) {
                if (stemBytes[midY * width + x].toInt() != 0) {
                    val startX = x
                    while (x < width - 2 && stemBytes[midY * width + x].toInt() != 0) x++
                    val endX = x - 1
                    val stemW = endX - startX + 1
                    if (stemW in 1..max(6, (inkH * 0.28f).roundToInt())) {
                        stemCenters.add(Triple(startX, endX, (startX + endX) / 2))
                    }
                }
                x++
            }
            if (stemCenters.size < 4) return false

            // For each stem that reaches down to the baseline, measure lateral wing ink
            // right next to the stem (1..4px outside [startX, endX]) at baseline vs at mid-body.
            val wingReach = max(2, (inkH * 0.09f).roundToInt()).coerceAtMost(5)
            var baselineStems = 0
            var stemsWithSerifFeet = 0
            var totalBaseWing = 0f
            var totalMidWing = 0f

            for ((sLeft, sRight, sCenter) in stemCenters) {
                // Verify stem actually reaches the baseline
                var reachesBase = false
                for (by in max(0, baselineY - 2)..min(height - 1, baselineY + 1)) {
                    if (wBytes[by * width + sCenter].toInt() != 0) {
                        reachesBase = true
                        break
                    }
                }
                if (!reachesBase) continue
                baselineStems++

                var baseWingHits = 0
                var midWingHits = 0
                var wingSamples = 0

                for (dx in 1..wingReach) {
                    val lx = sLeft - dx
                    val rx = sRight + dx
                    for (sideX in intArrayOf(lx, rx)) {
                        if (sideX !in 0 until width) continue
                        wingSamples++
                        // Check 3px band right around baseline for horizontal serif foot
                        val hasBaseFoot = (max(0, baselineY - 1)..min(height - 1, baselineY + 1)).any { by ->
                            wBytes[by * width + sideX].toInt() != 0
                        }
                        // Check just above the foot (serif feet are thin, so 3..5px above baseline should be empty!)
                        val aboveY = (baselineY - max(3, (inkH * 0.14f).roundToInt())).coerceAtLeast(inkTop)
                        val isCleanAboveFoot = wBytes[aboveY * width + sideX].toInt() == 0
                        if (hasBaseFoot && isCleanAboveFoot) baseWingHits++

                        if (wBytes[midY * width + sideX].toInt() != 0) midWingHits++
                    }
                }
                if (wingSamples > 0) {
                    val baseRatio = baseWingHits.toFloat() / wingSamples.toFloat()
                    val midRatio = midWingHits.toFloat() / wingSamples.toFloat()
                    totalBaseWing += baseRatio
                    totalMidWing += midRatio
                    if (baseRatio >= 0.35f && baseRatio > midRatio + 0.20f) {
                        stemsWithSerifFeet++
                    }
                }
            }

            if (baselineStems < 3) return false
            val avgBaseWing = totalBaseWing / baselineStems
            val avgMidWing = totalMidWing / baselineStems
            val serifStemFraction = stemsWithSerifFeet.toFloat() / baselineStems.toFloat()
            val wingExcess = avgBaseWing - avgMidWing

            // Require clear horizontal baseline serif feet AND supportive stroke contrast
            (serifStemFraction >= 0.42f && wingExcess >= 0.22f && strokeModulation >= 1.32f) ||
                (serifStemFraction >= 0.55f && wingExcess >= 0.28f)
        } finally {
            workingMask.release()
            vertStems.release()
            vertKernel.release()
        }
    }

    private fun fallbackFromSampledColors(colors: SampledRegionColors?): DetectedTextStyle {
        val density = colors?.strokeDensity ?: 0.20f
        val weight = when {
            density >= 0.30f -> 700
            density >= 0.21f -> 600
            density >= 0.14f -> 500
            else -> 400
        }
        return DetectedTextStyle(
            fontFamily = DetectedFontFamily.SANS_SERIF,
            fontWeight = weight,
            isItalic = false,
            slantDegrees = 0f,
            strokeWidthRatio = density * 0.5f,
            confidence = 0.25f
        )
    }

    companion object {
        private const val TAG = "TextStyleAnalyzer"
        private const val LIVE_CACHE_TTL_MS = 350L
    }
}
