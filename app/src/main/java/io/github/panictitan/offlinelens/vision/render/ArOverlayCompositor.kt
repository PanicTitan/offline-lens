package io.github.panictitan.offlinelens.vision.render

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.graphics.ColorUtils
import io.github.panictitan.offlinelens.domain.model.DetectedFontFamily
import io.github.panictitan.offlinelens.domain.model.DetectedTextStyle
import io.github.panictitan.offlinelens.domain.model.TextAlignment
import io.github.panictitan.offlinelens.domain.model.TranslatedOverlayBlock
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * Stage 5: Seamless Google Lens-Style Perspective AR Overlay Compositor.
 *
 * Key visual polish upgrades:
 * - Uniform font size harmonized across sibling lines of the same paragraph.
 * - Matched horizontal alignment (LEFT / CENTER / RIGHT) from original paragraph geometry.
 * - Matched font weight (400 Regular -> 700 Bold) sampled from Otsu foreground stroke density.
 * - Safe horizontal breathing room up to the paragraph's shared column edge on solid backgrounds
 *   so short tail lines (e.g., "parents are" -> "pais de verdade") stay full-sized and legible.
 * - Perspective warping via Matrix.setPolyToPoly() for tilted street signs & menus.
 * - Clean feathered live camera patches and zero borders unless actively selected.
 */
class ArOverlayCompositor {

    private class DrawScratch {
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val featherPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            maskFilter = BlurMaskFilter(4f, BlurMaskFilter.Blur.NORMAL)
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG)
        val polyMatrix = Matrix()
    }

    private data class PreparedLineGeometry(
        val block: TranslatedOverlayBlock,
        val drawCorners: List<PointF>,
        val canonicalW: Float,
        val canonicalH: Float,
        val innerPadX: Float,
        val availW: Int,
        val availH: Float,
        val fittedMaxSizePx: Float,
        val style: DetectedTextStyle
    )

    private val scratchLocal = object : ThreadLocal<DrawScratch>() {
        override fun initialValue(): DrawScratch = DrawScratch()
    }

    /**
     * Produces a fully baked AR translated Bitmap from an already-inpainted [cleanedBackground]
     * and the list of [blocks]. Used for Static Image Mode, PNG export, and MP4 video rendering.
     */
    fun composeBitmap(
        cleanedBackground: Bitmap,
        blocks: List<TranslatedOverlayBlock>,
        selectedBlockId: Int? = null
    ): Bitmap {
        if (cleanedBackground.isRecycled) {
            return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        }
        val output = cleanedBackground.copy(Bitmap.Config.ARGB_8888, true) ?: return cleanedBackground
        val canvas = Canvas(output)
        drawBlocksOntoCanvas(
            canvas = canvas,
            blocks = blocks,
            drawSolidPatch = false,
            selectedBlockId = selectedBlockId,
            canvasWidth = output.width.toFloat(),
            canvasHeight = output.height.toFloat()
        )
        return output
    }

    /**
     * Draws translated text overlays onto an arbitrary [canvas] in image coordinate space.
     * Harmonizes font size and font weight across lines belonging to the same paragraph group.
     */
    fun drawBlocksOntoCanvas(
        canvas: Canvas,
        blocks: List<TranslatedOverlayBlock>,
        drawSolidPatch: Boolean,
        selectedBlockId: Int? = null,
        canvasWidth: Float = canvas.width.toFloat(),
        canvasHeight: Float = canvas.height.toFloat()
    ) {
        if (blocks.isEmpty()) return
        val scratch = scratchLocal.get() ?: DrawScratch()

        // Group blocks by paragraphGroupId so sibling lines share uniform font size, weight, and ink color
        val grouped = blocks.groupBy { it.paragraphGroupId }

        for ((_, rawGroupBlocks) in grouped) {
            val groupBlocks = harmonizeParagraphForegroundColors(rawGroupBlocks)
            // Harmonize OpenCV-detected typography (family, weight, italic/slant) across the paragraph
            val paragraphStyle = harmonizeParagraphTextStyle(groupBlocks)

            val prepared = groupBlocks.mapNotNull { block ->
                if (block.cornerPoints.size != 4 || block.translatedText.isBlank()) return@mapNotNull null
                prepareLineGeometry(
                    block = block,
                    paragraphStyle = paragraphStyle,
                    canvasWidth = canvasWidth,
                    scratch = scratch
                )
            }
            if (prepared.isEmpty()) continue

            // Harmonize font size across sibling lines in the paragraph:
            // Use the tightest line's safe fitted size, with a soft cap based on median line height
            // so short lines never look oversized compared to adjacent lines.
            val medianH = medianFloat(prepared.map { it.canonicalH })
            val naturalCap = medianH * 0.86f
            val minFitted = prepared.minOf { it.fittedMaxSizePx }
            val harmonizedSize = min(minFitted, naturalCap).coerceAtLeast(8f)

            for (item in prepared) {
                // Allow a very tight line to gently step down slightly if it still overflows at harmonizedSize
                val finalSize = min(harmonizedSize, item.fittedMaxSizePx)
                drawPreparedLine(
                    canvas = canvas,
                    item = item,
                    fontSizePx = finalSize,
                    drawSolidPatch = drawSolidPatch,
                    isSelected = selectedBlockId != null && item.block.trackingId == selectedBlockId,
                    scratch = scratch
                )
            }
        }
    }

    /**
     * Keeps ink color consistent across sibling lines of the same paragraph when they sit on
     * similar-luminance backgrounds (e.g., chat bubbles, slides, meme blocks), preventing one
     * slightly shadowed line from flipping between black and white.
     */
    private fun harmonizeParagraphForegroundColors(
        groupBlocks: List<TranslatedOverlayBlock>
    ): List<TranslatedOverlayBlock> {
        if (groupBlocks.size <= 1) return groupBlocks
        val bgLums = groupBlocks.map { ColorUtils.calculateLuminance(it.backgroundColor).toFloat() }
        val minBg = bgLums.minOrNull() ?: 0f
        val maxBg = bgLums.maxOrNull() ?: 0f
        if (maxBg - minBg > 0.24f) return groupBlocks

        val resolvedColors = groupBlocks.map { ensureLegibleContrast(it.foregroundColor, it.backgroundColor) }
        val darkIndices = resolvedColors.indices.filter { ColorUtils.calculateLuminance(resolvedColors[it]) < 0.42 }
        val lightIndices = resolvedColors.indices.filter { ColorUtils.calculateLuminance(resolvedColors[it]) >= 0.42 }

        val medianBgLum = medianFloat(bgLums)
        val useDark = when {
            darkIndices.size > lightIndices.size -> true
            lightIndices.size > darkIndices.size -> false
            else -> medianBgLum > 0.36f
        }
        val majorityColors = if (useDark) {
            darkIndices.map { resolvedColors[it] }
        } else {
            lightIndices.map { resolvedColors[it] }
        }
        if (majorityColors.isEmpty()) return groupBlocks

        val r = majorityColors.map { Color.red(it) }.sorted()[majorityColors.size / 2]
        val g = majorityColors.map { Color.green(it) }.sorted()[majorityColors.size / 2]
        val b = majorityColors.map { Color.blue(it) }.sorted()[majorityColors.size / 2]
        val unifiedFg = Color.rgb(r, g, b)

        return groupBlocks.map { it.copy(foregroundColor = unifiedFg) }
    }

    /**
     * Harmonizes OpenCV-detected font family, weight, and italic slant across sibling lines
     * of the same paragraph so connected sentences share cohesive typography without flicker.
     */
    private fun harmonizeParagraphTextStyle(
        groupBlocks: List<TranslatedOverlayBlock>
    ): DetectedTextStyle {
        if (groupBlocks.size == 1) return groupBlocks[0].textStyle

        val familyVotes = mutableMapOf<DetectedFontFamily, Float>()
        var italicVote = 0f
        var uprightVote = 0f
        val weights = ArrayList<Int>(groupBlocks.size)
        val italicSlants = ArrayList<Float>(groupBlocks.size)

        for (block in groupBlocks) {
            val st = block.textStyle
            val voteWeight = st.confidence.coerceAtLeast(0.2f) * max(1, block.originalText.length).toFloat()
            familyVotes[st.fontFamily] = (familyVotes[st.fontFamily] ?: 0f) + voteWeight
            weights.add(st.fontWeight)
            if (st.isItalic) {
                italicVote += voteWeight
                italicSlants.add(st.slantDegrees)
            } else {
                uprightVote += voteWeight
            }
        }

        val chosenFamily = familyVotes.entries
            .maxWithOrNull(
                compareBy<Map.Entry<DetectedFontFamily, Float>> { it.value }
                    .thenBy { if (it.key == DetectedFontFamily.SANS_SERIF) 1 else 0 }
            )?.key ?: DetectedFontFamily.SANS_SERIF

        weights.sort()
        val medianWeight = weights[weights.size / 2]
        val isItalic = italicVote > uprightVote
        val slantDeg = if (isItalic && italicSlants.isNotEmpty()) {
            medianFloat(italicSlants)
        } else {
            0f
        }
        val avgStrokeRatio = groupBlocks.map { it.textStyle.strokeWidthRatio }.average().toFloat()
        val avgConfidence = groupBlocks.map { it.textStyle.confidence }.average().toFloat()

        return DetectedTextStyle(
            fontFamily = chosenFamily,
            fontWeight = medianWeight,
            isItalic = isItalic,
            slantDegrees = slantDeg,
            strokeWidthRatio = avgStrokeRatio,
            confidence = avgConfidence
        )
    }

    private fun prepareLineGeometry(
        block: TranslatedOverlayBlock,
        paragraphStyle: DetectedTextStyle,
        canvasWidth: Float,
        scratch: DrawScratch
    ): PreparedLineGeometry {
        val rawCorners = block.cornerPoints
        val expandedCorners = expandCornersSafelyIfSolid(block, rawCorners, canvasWidth)

        val topWidth = hypot(expandedCorners[1].x - expandedCorners[0].x, expandedCorners[1].y - expandedCorners[0].y)
        val bottomWidth = hypot(expandedCorners[2].x - expandedCorners[3].x, expandedCorners[2].y - expandedCorners[3].y)
        val leftHeight = hypot(expandedCorners[3].x - expandedCorners[0].x, expandedCorners[3].y - expandedCorners[0].y)
        val rightHeight = hypot(expandedCorners[2].x - expandedCorners[1].x, expandedCorners[2].y - expandedCorners[1].y)

        val canonicalW = max(24f, (topWidth + bottomWidth) * 0.5f)
        val canonicalH = max(14f, (leftHeight + rightHeight) * 0.5f)

        val innerPadX = if (block.alignment == TextAlignment.CENTER) {
            max(2f, canonicalW * 0.02f)
        } else {
            1f
        }
        val availW = max(12, (canonicalW - innerPadX * 2f).roundToInt())
        val availH = max(10f, canonicalH * 1.04f)

        applyTypography(
            textPaint = scratch.textPaint,
            style = paragraphStyle,
            foregroundColor = ensureLegibleContrast(block.foregroundColor, block.backgroundColor),
            backgroundColor = block.backgroundColor,
            addSubtleShadow = !block.isSolidBackground
        )

        val fittedSize = findBestSingleLineOrWrappedSize(
            text = block.translatedText,
            maxWidthPx = availW,
            maxHeightPx = availH,
            alignment = toLayoutAlignment(block.alignment),
            textPaint = scratch.textPaint
        )

        return PreparedLineGeometry(
            block = block,
            drawCorners = expandedCorners,
            canonicalW = canonicalW,
            canonicalH = canonicalH,
            innerPadX = innerPadX,
            availW = availW,
            availH = availH,
            fittedMaxSizePx = fittedSize,
            style = paragraphStyle
        )
    }

    /**
     * When a nearly horizontal line sits on a clean solid background (like meme captions or signs)
     * and the translated text for a short tail line needs slightly more width, safely expand the
     * line's text box up to the paragraph's shared column edge so font size stays uniform.
     */
    private fun expandCornersSafelyIfSolid(
        block: TranslatedOverlayBlock,
        corners: List<PointF>,
        canvasWidth: Float
    ): List<PointF> {
        if (!block.isSolidBackground || corners.size != 4) return corners
        val angleDeg = Math.toDegrees(
            atan2((corners[1].y - corners[0].y).toDouble(), (corners[1].x - corners[0].x).toDouble())
        ).toFloat()
        if (abs(angleDeg) > 5.5f) return corners

        val safeMaxX = if (canvasWidth > 0f) canvasWidth - 8f else Float.MAX_VALUE
        val safeMinX = 8f
        val extraMargin = (block.boundingBox.height() * 0.65f).coerceAtMost(32f)

        return when (block.alignment) {
            TextAlignment.LEFT -> {
                val targetRight = min(safeMaxX, max(block.boundingBox.right + extraMargin, block.paragraphRightEdge))
                if (targetRight > corners[1].x + 2f) {
                    listOf(
                        corners[0],
                        PointF(targetRight, corners[1].y),
                        PointF(targetRight, corners[2].y),
                        corners[3]
                    )
                } else {
                    corners
                }
            }
            TextAlignment.RIGHT -> {
                val targetLeft = max(safeMinX, min(block.boundingBox.left - extraMargin, block.paragraphLeftEdge))
                if (targetLeft < corners[0].x - 2f) {
                    listOf(
                        PointF(targetLeft, corners[0].y),
                        corners[1],
                        corners[2],
                        PointF(targetLeft, corners[3].y)
                    )
                } else {
                    corners
                }
            }
            TextAlignment.CENTER -> {
                val paraW = max(block.boundingBox.width(), block.paragraphRightEdge - block.paragraphLeftEdge)
                val half = paraW * 0.5f
                val cx = (corners[0].x + corners[1].x) * 0.5f
                val targetLeft = max(safeMinX, min(corners[0].x, cx - half))
                val targetRight = min(safeMaxX, max(corners[1].x, cx + half))
                if (targetRight - targetLeft > (corners[1].x - corners[0].x) + 4f) {
                    listOf(
                        PointF(targetLeft, corners[0].y),
                        PointF(targetRight, corners[1].y),
                        PointF(targetRight, corners[2].y),
                        PointF(targetLeft, corners[3].y)
                    )
                } else {
                    corners
                }
            }
        }
    }

    private fun drawPreparedLine(
        canvas: Canvas,
        item: PreparedLineGeometry,
        fontSizePx: Float,
        drawSolidPatch: Boolean,
        isSelected: Boolean,
        scratch: DrawScratch
    ) {
        val block = item.block
        val corners = item.drawCorners
        val canonicalW = item.canonicalW
        val canonicalH = item.canonicalH

        val srcPoly = floatArrayOf(
            0f, 0f,
            canonicalW, 0f,
            canonicalW, canonicalH,
            0f, canonicalH
        )
        val dstPoly = floatArrayOf(
            corners[0].x, corners[0].y,
            corners[1].x, corners[1].y,
            corners[2].x, corners[2].y,
            corners[3].x, corners[3].y
        )

        if (!scratch.polyMatrix.setPolyToPoly(srcPoly, 0, dstPoly, 0, 4)) {
            return
        }

        val resolvedFg = ensureLegibleContrast(block.foregroundColor, block.backgroundColor)
        val layoutAlign = toLayoutAlignment(block.alignment)

        canvas.save()
        canvas.concat(scratch.polyMatrix)

        // Seamless feathered background patch when rendering live camera overlay directly over PreviewView
        if (drawSolidPatch) {
            val padX = max(3f, canonicalH * 0.14f)
            val padY = max(2f, canonicalH * 0.14f)
            val cornerRadius = min(canonicalH * 0.25f, 10f)
            scratch.featherPaint.color = block.backgroundColor
            scratch.featherPaint.alpha = if (block.isSolidBackground) 248 else 224
            canvas.drawRoundRect(
                -padX,
                -padY,
                canonicalW + padX,
                canonicalH + padY,
                cornerRadius,
                cornerRadius,
                scratch.featherPaint
            )
            scratch.fillPaint.color = block.backgroundColor
            scratch.fillPaint.alpha = if (block.isSolidBackground) 252 else 228
            canvas.drawRoundRect(
                -padX * 0.5f,
                -padY * 0.5f,
                canonicalW + padX * 0.5f,
                canonicalH + padY * 0.5f,
                cornerRadius,
                cornerRadius,
                scratch.fillPaint
            )
        }

        applyTypography(
            textPaint = scratch.textPaint,
            style = item.style,
            foregroundColor = resolvedFg,
            backgroundColor = block.backgroundColor,
            addSubtleShadow = !block.isSolidBackground
        )
        scratch.textPaint.textSize = fontSizePx

        val layout = buildStaticLayout(
            text = block.translatedText,
            widthPx = item.availW,
            alignment = layoutAlign,
            textPaint = scratch.textPaint
        )

        val verticalOffset = ((canonicalH - layout.height) * 0.5f)
        val italicClipPadX = if (item.style.isItalic) max(4f, canonicalH * 0.25f) else 2f
        canvas.save()
        // Allow gentle vertical headroom (descenders/accents) and italic overhang without clipping
        canvas.clipRect(
            -italicClipPadX,
            -canonicalH * 0.15f,
            canonicalW + italicClipPadX,
            canonicalH * 1.15f
        )
        canvas.translate(item.innerPadX, verticalOffset)
        layout.draw(canvas)
        canvas.restore()

        if (isSelected) {
            scratch.strokePaint.color = Color.argb(235, 96, 165, 250)
            scratch.strokePaint.strokeWidth = max(2.5f, canonicalH * 0.06f)
            canvas.drawRoundRect(
                -3f,
                -3f,
                canonicalW + 3f,
                canonicalH + 3f,
                6f,
                6f,
                scratch.strokePaint
            )
        }

        canvas.restore()
    }

    /**
     * Binary-searches the largest font size that fits [text] cleanly onto 1 line inside
     * [maxWidthPx] x [maxHeightPx] (allowing 2-line wrap only if a single line would be too tiny).
     */
    private fun findBestSingleLineOrWrappedSize(
        text: String,
        maxWidthPx: Int,
        maxHeightPx: Float,
        alignment: Layout.Alignment,
        textPaint: TextPaint
    ): Float {
        // First try fitting on a single clean line (matches original 1-line geometry best)
        var low = 8f
        var high = max(14f, maxHeightPx * 1.05f)
        var bestSingle = low

        repeat(9) {
            val mid = (low + high) * 0.5f
            textPaint.textSize = mid
            val layout = buildStaticLayout(text, maxWidthPx, alignment, textPaint)
            val fitsSingleLine = layout.lineCount == 1 &&
                layout.height <= maxHeightPx * 1.08f &&
                layout.getLineWidth(0) <= maxWidthPx * 1.01f
            if (fitsSingleLine) {
                bestSingle = mid
                low = mid
            } else {
                high = mid
            }
        }

        // If single-line size is comfortably readable (>= 56% of box height), prefer crisp 1-line fit
        if (bestSingle >= maxHeightPx * 0.54f) {
            return bestSingle
        }

        // Otherwise allow graceful wrapping inside the box height
        var wLow = bestSingle
        var wHigh = max(14f, maxHeightPx * 0.95f)
        var bestWrapped = bestSingle
        repeat(8) {
            val mid = (wLow + wHigh) * 0.5f
            textPaint.textSize = mid
            val layout = buildStaticLayout(text, maxWidthPx, alignment, textPaint)
            val fitsHeight = layout.height <= maxHeightPx * 1.04f
            val fitsWidth = (0 until layout.lineCount).all { idx ->
                layout.getLineWidth(idx) <= maxWidthPx * 1.02f
            }
            if (fitsHeight && fitsWidth) {
                bestWrapped = mid
                wLow = mid
            } else {
                wHigh = mid
            }
        }
        return bestWrapped
    }

    private fun buildStaticLayout(
        text: String,
        widthPx: Int,
        alignment: Layout.Alignment,
        textPaint: TextPaint
    ): StaticLayout {
        return StaticLayout.Builder
            .obtain(text, 0, text.length, textPaint, max(1, widthPx))
            .setAlignment(alignment)
            .setIncludePad(false)
            .setLineSpacing(0f, 0.95f)
            .build()
    }

    private fun applyTypography(
        textPaint: TextPaint,
        style: DetectedTextStyle,
        foregroundColor: Int,
        backgroundColor: Int,
        addSubtleShadow: Boolean
    ) {
        textPaint.color = foregroundColor
        textPaint.letterSpacing = when (style.fontFamily) {
            DetectedFontFamily.SANS_SERIF -> -0.01f
            DetectedFontFamily.SERIF -> 0f
            DetectedFontFamily.MONOSPACE -> 0f
        }

        val baseFamily = when (style.fontFamily) {
            DetectedFontFamily.SERIF -> Typeface.SERIF
            DetectedFontFamily.MONOSPACE -> Typeface.MONOSPACE
            DetectedFontFamily.SANS_SERIF -> Typeface.SANS_SERIF
        }
        val clampedWeight = style.fontWeight.coerceIn(300, 900)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            textPaint.typeface = Typeface.create(baseFamily, clampedWeight, style.isItalic)
            textPaint.isFakeBoldText = false
        } else {
            val legacyStyle = when {
                clampedWeight >= 600 && style.isItalic -> Typeface.BOLD_ITALIC
                clampedWeight >= 600 -> Typeface.BOLD
                style.isItalic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
            textPaint.typeface = Typeface.create(baseFamily, legacyStyle)
            textPaint.isFakeBoldText = clampedWeight in 500..599
        }

        // Native italic Typeface already carries ~12° italic slant; only add subtle residual skew
        // for steeper oblique angles (> 16°) and always reset to 0f for upright text.
        textPaint.textSkewX = if (style.isItalic && style.slantDegrees > 16f) {
            val extraDeg = (style.slantDegrees - 12f).coerceIn(0f, 10f)
            -(tan(extraDeg * PI / 180.0).toFloat() * 0.55f).coerceAtMost(0.12f)
        } else {
            0f
        }

        if (addSubtleShadow) {
            val shadowColor = ColorUtils.setAlphaComponent(backgroundColor, 180)
            textPaint.setShadowLayer(2.4f, 0f, 0.8f, shadowColor)
        } else {
            textPaint.clearShadowLayer()
        }
    }

    private fun toLayoutAlignment(alignment: TextAlignment): Layout.Alignment = when (alignment) {
        TextAlignment.LEFT -> Layout.Alignment.ALIGN_NORMAL
        TextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
        TextAlignment.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
    }

    /**
     * Ensures readable contrast (>= 4.0:1) between sampled foreground stroke color and
     * sampled background color while preserving hue whenever possible.
     */
    private fun ensureLegibleContrast(fgColor: Int, bgColor: Int): Int {
        val ratio = ColorUtils.calculateContrast(fgColor, bgColor)
        if (ratio >= 4.0) return fgColor
        val bgLum = ColorUtils.calculateLuminance(bgColor)
        return if (bgLum > 0.45) {
            Color.rgb(18, 22, 28)
        } else {
            Color.rgb(248, 250, 252)
        }
    }

    private fun medianFloat(values: List<Float>): Float {
        if (values.isEmpty()) return 20f
        val sorted = values.sorted()
        return sorted[sorted.size / 2]
    }

    /**
     * Hit-tests an image-space tap coordinate against all translated overlay polygons.
     */
    fun hitTestBlock(
        imageX: Float,
        imageY: Float,
        blocks: List<TranslatedOverlayBlock>
    ): TranslatedOverlayBlock? {
        return blocks.firstOrNull { block ->
            val pad = 14f
            imageX >= block.boundingBox.left - pad &&
                imageX <= block.boundingBox.right + pad &&
                imageY >= block.boundingBox.top - pad &&
                imageY <= block.boundingBox.bottom + pad
        }
    }
}
