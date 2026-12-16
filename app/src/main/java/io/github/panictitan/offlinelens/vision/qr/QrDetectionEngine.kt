package io.github.panictitan.offlinelens.vision.qr

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import android.util.Log
import io.github.panictitan.offlinelens.domain.model.DetectedQrCode
import io.github.panictitan.offlinelens.domain.model.QrContentType
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.QRCodeDetector
import java.io.Closeable
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 100% Offline Official QR Code Detection & Silent Multi-Pass Auto-Repair Engine.
 *
 * Uses strictly official packages:
 * 1. Google ML Kit Barcode Scanning (bundled offline model) for fast, multi-QR detection.
 * 2. OpenCV 4.10.0 (`QRCodeDetector` + `Imgproc`) for visual QR finder localization and
 *    silent automatic multi-pass repair when a QR code is visually present but damaged:
 *    - 4-corner perspective unwarping (`getPerspectiveTransform` + `warpPerspective`)
 *    - Quiet-zone white border padding + contrast boost
 *    - Otsu adaptive binarization
 *    - Color inversion (light modules on dark backgrounds)
 *    - 3x3 morphological dot-matrix dilation & de-bleed erosion
 */
class QrDetectionEngine : Closeable {

    @Volatile
    private var scannerInitialized = false

    private val scanner: BarcodeScanner by lazy {
        scannerInitialized = true
        val options = BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        BarcodeScanning.getClient(options)
    }

    suspend fun detectQrCodes(
        bitmap: Bitmap,
        isOpenCvReady: Boolean
    ): List<DetectedQrCode> = withContext(Dispatchers.Default) {
        if (bitmap.isRecycled || bitmap.width < 24 || bitmap.height < 24) {
            return@withContext emptyList()
        }

        val results = mutableListOf<DetectedQrCode>()
        var nextId = 1

        // Pass 1: Official Google ML Kit direct multi-QR scan (fast path)
        val mlKitDirect = runMlKitScan(bitmap)
        for (barcode in mlKitDirect) {
            val raw = barcode.rawValue?.trim().orEmpty()
            if (raw.isEmpty()) continue
            val rect = barcode.boundingBox?.let { RectF(it) }
                ?: RectF(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat())
            val corners = barcode.cornerPoints
                ?.takeIf { it.size == 4 }
                ?.map { PointF(it.x.toFloat(), it.y.toFloat()) }
                ?: rectToCorners(rect)

            results.add(
                DetectedQrCode(
                    id = nextId++,
                    rawValue = raw,
                    displayValue = formatDisplayValue(raw, barcode.displayValue),
                    contentType = classifyContentType(raw, barcode.valueType),
                    boundingBox = rect,
                    cornerPoints = corners,
                    wasAutoRepaired = false
                )
            )
        }

        // Pass 2 & 3: Silent OpenCV QR candidate localization + multi-pass auto-repair
        // Runs automatically whenever OpenCV is ready to rescue damaged/inverted/dot-matrix QRs
        // that ML Kit could not decode directly.
        if (isOpenCvReady) {
            runSilentAutoRepairPass(bitmap, results) { repaired ->
                results.add(repaired.copy(id = nextId++))
            }
        }

        // Sort in reading order (top-to-bottom, left-to-right)
        results.sortedWith(compareBy<DetectedQrCode> { (it.boundingBox.top / 48f).toInt() }.thenBy { it.boundingBox.left })
    }

    private suspend fun runMlKitScan(bitmap: Bitmap): List<Barcode> {
        if (bitmap.isRecycled) return emptyList()
        return try {
            val input = InputImage.fromBitmap(bitmap, 0)
            scanner.process(input).await()
        } catch (t: Throwable) {
            Log.w(TAG, "ML Kit barcode scan failed: ${t.message}")
            emptyList()
        }
    }

    private suspend fun runSilentAutoRepairPass(
        sourceBitmap: Bitmap,
        existingResults: List<DetectedQrCode>,
        onDecoded: (DetectedQrCode) -> Unit
    ) {
        val rgba = Mat()
        val gray = Mat()
        try {
            Utils.bitmapToMat(sourceBitmap, rgba)
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)

            val detector = QRCodeDetector()
            val candidateQuads = mutableListOf<List<PointF>>()

            // Locate candidate QR quadrilaterals on normal grayscale
            collectDetectedQuads(detector, gray, candidateQuads)

            // Also check contrast-boosted & inverted grayscale (catches dark-mode / low-contrast QRs)
            if (candidateQuads.isEmpty() && existingResults.isEmpty()) {
                val inverted = Mat()
                val boosted = Mat()
                val padded = Mat()
                try {
                    Core.bitwise_not(gray, inverted)
                    inverted.convertTo(boosted, -1, 1.6, -75.0)
                    val pad = max(16, (min(gray.cols(), gray.rows()) * 0.06).toInt())
                    Core.copyMakeBorder(
                        boosted,
                        padded,
                        pad,
                        pad,
                        pad,
                        pad,
                        Core.BORDER_CONSTANT,
                        Scalar(255.0)
                    )
                    val shiftedQuads = mutableListOf<List<PointF>>()
                    collectDetectedQuads(detector, padded, shiftedQuads)
                    for (q in shiftedQuads) {
                        val unshifted = q.map { pt ->
                            PointF(
                                (pt.x - pad).coerceIn(0f, (sourceBitmap.width - 1).toFloat()),
                                (pt.y - pad).coerceIn(0f, (sourceBitmap.height - 1).toFloat())
                            )
                        }
                        candidateQuads.add(unshifted)
                    }
                } finally {
                    inverted.release()
                    boosted.release()
                    padded.release()
                }
            }

            // Repair and decode each candidate quad that isn't already covered by Pass 1
            for (quad in candidateQuads) {
                val quadRect = cornersToRect(quad)
                if (quadRect.width() < 24f || quadRect.height() < 24f) continue
                if (overlapsExisting(quadRect, existingResults)) continue

                // Perspective-unwarp the detected QR quad into a flat 384x384 square
                val unwarpedGray = warpQuadToSquareGray(gray, quad, outputSize = 384)
                try {
                    val decoded = tryAutoRepairPasses(unwarpedGray, detector)
                    if (decoded != null) {
                        val (rawText, passName) = decoded
                        if (!isDuplicateTextNear(rawText, quadRect, existingResults)) {
                            onDecoded(
                                DetectedQrCode(
                                    id = 0,
                                    rawValue = rawText,
                                    displayValue = formatDisplayValue(rawText, null),
                                    contentType = classifyContentType(rawText, Barcode.TYPE_UNKNOWN),
                                    boundingBox = quadRect,
                                    cornerPoints = quad,
                                    wasAutoRepaired = true,
                                    repairPassLabel = passName
                                )
                            )
                        }
                    }
                } finally {
                    unwarpedGray.release()
                }
            }

            // Final silent rescue if an entire cropped/square image IS a damaged QR code
            // whose finder patterns were too degraded for detectMulti (e.g. dot-matrix + zero quiet zone)
            if (existingResults.isEmpty() && candidateQuads.isEmpty()) {
                val aspect = max(sourceBitmap.width, sourceBitmap.height).toFloat() /
                    min(sourceBitmap.width, sourceBitmap.height).toFloat().coerceAtLeast(1f)
                if (aspect <= 1.85f) {
                    val decodedFull = tryAutoRepairPasses(gray, detector)
                    if (decodedFull != null) {
                        val (rawText, passName) = decodedFull
                        val fullRect = RectF(
                            sourceBitmap.width * 0.08f,
                            sourceBitmap.height * 0.08f,
                            sourceBitmap.width * 0.92f,
                            sourceBitmap.height * 0.92f
                        )
                        onDecoded(
                            DetectedQrCode(
                                id = 0,
                                rawValue = rawText,
                                displayValue = formatDisplayValue(rawText, null),
                                contentType = classifyContentType(rawText, Barcode.TYPE_UNKNOWN),
                                boundingBox = fullRect,
                                cornerPoints = rectToCorners(fullRect),
                                wasAutoRepaired = true,
                                repairPassLabel = passName
                            )
                        )
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Silent QR auto-repair pass skipped: ${t.message}")
        } finally {
            rgba.release()
            gray.release()
        }
    }

    private fun collectDetectedQuads(
        detector: QRCodeDetector,
        grayMat: Mat,
        outQuads: MutableList<List<PointF>>
    ) {
        val points = Mat()
        try {
            val found = runCatching { detector.detectMulti(grayMat, points) }.getOrDefault(false)
            if (!found || points.empty()) return

            // OpenCV detectMulti returns (N x 4) CV_32FC2 matrix (each row is 4 corners of one QR)
            val rows = points.rows()
            val cols = points.cols()
            if (cols == 4 && points.channels() == 2) {
                for (r in 0 until rows) {
                    val quad = (0 until 4).map { c ->
                        val v = points.get(r, c)
                        PointF(v[0].toFloat(), v[1].toFloat())
                    }
                    outQuads.add(quad)
                }
            } else if (rows == 4 && cols == 1 && points.channels() == 2) {
                val quad = (0 until 4).map { r ->
                    val v = points.get(r, 0)
                    PointF(v[0].toFloat(), v[1].toFloat())
                }
                outQuads.add(quad)
            }
        } finally {
            points.release()
        }
    }

    private fun warpQuadToSquareGray(
        gray: Mat,
        quad: List<PointF>,
        outputSize: Int
    ): Mat {
        val srcPts = MatOfPoint2f(
            Point(quad[0].x.toDouble(), quad[0].y.toDouble()),
            Point(quad[1].x.toDouble(), quad[1].y.toDouble()),
            Point(quad[2].x.toDouble(), quad[2].y.toDouble()),
            Point(quad[3].x.toDouble(), quad[3].y.toDouble())
        )
        val s = (outputSize - 1).toDouble()
        val dstPts = MatOfPoint2f(
            Point(0.0, 0.0),
            Point(s, 0.0),
            Point(s, s),
            Point(0.0, s)
        )
        val transform = Imgproc.getPerspectiveTransform(srcPts, dstPts)
        val warped = Mat()
        try {
            Imgproc.warpPerspective(
                gray,
                warped,
                transform,
                Size(outputSize.toDouble(), outputSize.toDouble()),
                Imgproc.INTER_LINEAR,
                Core.BORDER_CONSTANT,
                Scalar(255.0)
            )
            return warped
        } finally {
            srcPts.release()
            dstPts.release()
            transform.release()
        }
    }

    private enum class RepairPass(val label: String) {
        QUIET_ZONE_CONTRAST("Quiet Zone + Contrast"),
        OTSU_BINARIZE("Otsu Binarization"),
        INVERTED_OTSU("Inverted + Otsu"),
        DOT_DILATION("Dot-Matrix Repair"),
        INVERTED_DOT_DILATION("Inverted Dot-Matrix Repair"),
        DEBLEED_EROSION("De-Bleed Sharpen")
    }

    /**
     * Silent 6-pass repair cascade ported from Local QR Fixer (`qr-fixer.ts`):
     * Automatically repairs missing quiet zones, low contrast, inverted colors,
     * separated artistic dots, and overexposed ink bleed.
     */
    private suspend fun tryAutoRepairPasses(
        baseGray: Mat,
        detector: QRCodeDetector
    ): Pair<String, String>? {
        val quietPad = max(24, (min(baseGray.cols(), baseGray.rows()) * 0.10).toInt()).coerceAtMost(64)
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))

        try {
            for (pass in RepairPass.entries) {
                val repaired = buildRepairedGrayMat(baseGray, pass, quietPad, kernel)
                val bmp = matGrayToArgbBitmap(repaired)
                try {
                    // 1. Try official ML Kit Barcode Scanner on repaired candidate
                    val mlKitHits = runMlKitScan(bmp)
                    val firstHit = mlKitHits.firstOrNull { !it.rawValue.isNullOrBlank() }
                    if (firstHit != null) {
                        return firstHit.rawValue!!.trim() to pass.label
                    }
                    // 2. Also try official OpenCV QRCodeDetector.detectAndDecode on repaired Mat
                    val cvDecoded = runCatching { detector.detectAndDecode(repaired) }.getOrNull()
                    if (!cvDecoded.isNullOrBlank()) {
                        return cvDecoded.trim() to pass.label
                    }
                } finally {
                    repaired.release()
                    if (!bmp.isRecycled) bmp.recycle()
                }
            }
            return null
        } finally {
            kernel.release()
        }
    }

    private fun buildRepairedGrayMat(
        srcGray: Mat,
        pass: RepairPass,
        quietPad: Int,
        kernel: Mat
    ): Mat {
        val work = Mat()
        val temp = Mat()
        val padded = Mat()
        try {
            when (pass) {
                RepairPass.QUIET_ZONE_CONTRAST -> {
                    srcGray.convertTo(work, CvType.CV_8U, 1.5, -64.0)
                }
                RepairPass.OTSU_BINARIZE -> {
                    srcGray.convertTo(temp, CvType.CV_8U, 1.25, -32.0)
                    Imgproc.threshold(temp, work, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
                }
                RepairPass.INVERTED_OTSU -> {
                    Core.bitwise_not(srcGray, temp)
                    val boosted = Mat()
                    try {
                        temp.convertTo(boosted, CvType.CV_8U, 1.45, -58.0)
                        Imgproc.threshold(boosted, work, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
                    } finally {
                        boosted.release()
                    }
                }
                RepairPass.DOT_DILATION -> {
                    srcGray.convertTo(temp, CvType.CV_8U, 1.3, -38.0)
                    val bin = Mat()
                    try {
                        Imgproc.threshold(temp, bin, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
                        // In standard grayscale where dark modules = 0, Imgproc.erode expands dark pixels
                        Imgproc.erode(bin, work, kernel)
                    } finally {
                        bin.release()
                    }
                }
                RepairPass.INVERTED_DOT_DILATION -> {
                    Core.bitwise_not(srcGray, temp)
                    val boosted = Mat()
                    val bin = Mat()
                    try {
                        temp.convertTo(boosted, CvType.CV_8U, 1.5, -64.0)
                        Imgproc.threshold(boosted, bin, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
                        Imgproc.erode(bin, work, kernel)
                    } finally {
                        boosted.release()
                        bin.release()
                    }
                }
                RepairPass.DEBLEED_EROSION -> {
                    srcGray.convertTo(temp, CvType.CV_8U, 1.3, -38.0)
                    val bin = Mat()
                    try {
                        Imgproc.threshold(temp, bin, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
                        // In standard grayscale where dark modules = 0, Imgproc.dilate shrinks dark bleed
                        Imgproc.dilate(bin, work, kernel)
                    } finally {
                        bin.release()
                    }
                }
            }

            Core.copyMakeBorder(
                work,
                padded,
                quietPad,
                quietPad,
                quietPad,
                quietPad,
                Core.BORDER_CONSTANT,
                Scalar(255.0)
            )
            return padded
        } finally {
            work.release()
            temp.release()
        }
    }

    private fun matGrayToArgbBitmap(gray: Mat): Bitmap {
        val rgba = Mat()
        try {
            Imgproc.cvtColor(gray, rgba, Imgproc.COLOR_GRAY2RGBA)
            val bmp = Bitmap.createBitmap(rgba.cols(), rgba.rows(), Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(rgba, bmp)
            return bmp
        } finally {
            rgba.release()
        }
    }

    private fun overlapsExisting(rect: RectF, existing: List<DetectedQrCode>): Boolean {
        return existing.any { item ->
            val il = max(rect.left, item.boundingBox.left)
            val it = max(rect.top, item.boundingBox.top)
            val ir = min(rect.right, item.boundingBox.right)
            val ib = min(rect.bottom, item.boundingBox.bottom)
            val inter = max(0f, ir - il) * max(0f, ib - it)
            if (inter <= 0f) return@any false
            val smaller = min(rect.width() * rect.height(), item.boundingBox.width() * item.boundingBox.height())
                .coerceAtLeast(1f)
            inter / smaller > 0.45f
        }
    }

    private fun isDuplicateTextNear(
        rawValue: String,
        rect: RectF,
        existing: List<DetectedQrCode>
    ): Boolean {
        val cx = rect.centerX()
        val cy = rect.centerY()
        return existing.any { item ->
            if (item.rawValue != rawValue) return@any false
            val dist = hypot((cx - item.boundingBox.centerX()).toDouble(), (cy - item.boundingBox.centerY()).toDouble())
            dist < max(36.0, min(rect.width(), item.boundingBox.width()) * 0.75)
        }
    }

    private fun classifyContentType(raw: String, mlKitType: Int): QrContentType {
        if (mlKitType == Barcode.TYPE_URL || raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
            return QrContentType.URL
        }
        if (mlKitType == Barcode.TYPE_WIFI || raw.startsWith("WIFI:", ignoreCase = true)) {
            return QrContentType.WIFI
        }
        if (mlKitType == Barcode.TYPE_EMAIL || raw.startsWith("mailto:", ignoreCase = true)) {
            return QrContentType.EMAIL
        }
        if (mlKitType == Barcode.TYPE_PHONE || raw.startsWith("tel:", ignoreCase = true)) {
            return QrContentType.PHONE
        }
        return QrContentType.TEXT
    }

    private fun formatDisplayValue(raw: String, mlKitDisplay: String?): String {
        if (raw.startsWith("WIFI:", ignoreCase = true)) {
            val ssid = Regex("""S:([^;]+)""").find(raw)?.groupValues?.getOrNull(1)
            val pass = Regex("""P:([^;]+)""").find(raw)?.groupValues?.getOrNull(1)
            if (!ssid.isNullOrBlank()) {
                return if (!pass.isNullOrBlank()) "Wi-Fi: $ssid • $pass" else "Wi-Fi: $ssid"
            }
        }
        val clean = mlKitDisplay?.takeIf { it.isNotBlank() } ?: raw
        return clean.replace("\n", " ").trim()
    }

    private fun rectToCorners(r: RectF): List<PointF> = listOf(
        PointF(r.left, r.top),
        PointF(r.right, r.top),
        PointF(r.right, r.bottom),
        PointF(r.left, r.bottom)
    )

    private fun cornersToRect(corners: List<PointF>): RectF {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = Float.MIN_VALUE
        var maxY = Float.MIN_VALUE
        for (p in corners) {
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
        }
        return RectF(minX, minY, maxX, maxY)
    }

    override fun close() {
        if (scannerInitialized) {
            runCatching { scanner.close() }
        }
    }

    companion object {
        private const val TAG = "QrDetectionEngine"
    }
}
