package io.github.panictitan.offlinelens.ui.components

import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin geometry model for safe-framed image viewports across Detect, Translate,
 * Object Cutout, and Privacy Redact stages.
 *
 * Fits the default 1.0x photo strictly inside the unobstructed stage area between the top bar
 * and bottom dock while allowing smooth pinch zoom-out down to 0.5x, zoom-in up to 5.0x, and
 * free panning at every zoom level.
 */
data class StageImageFrame(
    val fitScale: Float,
    val drawnWidthPx: Float,
    val drawnHeightPx: Float,
    val offsetX: Float,
    val offsetY: Float,
    val safeTopPx: Float,
    val safeBottomPx: Float
)

object ViewportTransformMath {

    const val MIN_ZOOM_SCALE = 0.5f
    const val MAX_ZOOM_SCALE = 5.0f

    fun computeSafeFrame(
        viewWidthPx: Float,
        viewHeightPx: Float,
        imageWidthPx: Float,
        imageHeightPx: Float,
        topSafeInsetPx: Float,
        bottomSafeInsetPx: Float,
        horizontalPaddingPx: Float = 0f
    ): StageImageFrame {
        val safeW = (viewWidthPx - horizontalPaddingPx * 2f).coerceAtLeast(1f)
        val clampedTop = topSafeInsetPx.coerceIn(0f, viewHeightPx * 0.45f)
        val clampedBottom = bottomSafeInsetPx.coerceIn(0f, viewHeightPx * 0.55f)
        val safeH = (viewHeightPx - clampedTop - clampedBottom).coerceAtLeast(120f)
        val imgW = imageWidthPx.coerceAtLeast(1f)
        val imgH = imageHeightPx.coerceAtLeast(1f)

        val fitScale = min(safeW / imgW, safeH / imgH)
        val drawnW = imgW * fitScale
        val drawnH = imgH * fitScale
        val offsetX = horizontalPaddingPx + (safeW - drawnW) * 0.5f
        val offsetY = clampedTop + (safeH - drawnH) * 0.5f

        return StageImageFrame(
            fitScale = fitScale,
            drawnWidthPx = drawnW,
            drawnHeightPx = drawnH,
            offsetX = offsetX,
            offsetY = offsetY,
            safeTopPx = clampedTop,
            safeBottomPx = clampedBottom
        )
    }

    fun clampZoom(rawScale: Float): Float = rawScale.coerceIn(MIN_ZOOM_SCALE, MAX_ZOOM_SCALE)

    fun clampPan(
        rawPanX: Float,
        rawPanY: Float,
        viewWidthPx: Float,
        viewHeightPx: Float,
        frame: StageImageFrame,
        zoomScale: Float
    ): Offset {
        val scaledW = frame.drawnWidthPx * zoomScale
        val scaledH = frame.drawnHeightPx * zoomScale
        val safeH = (viewHeightPx - frame.safeTopPx - frame.safeBottomPx).coerceAtLeast(120f)
        val maxPanX = max((scaledW - viewWidthPx) * 0.5f, 0f) + viewWidthPx * 0.25f
        val maxPanY = max((scaledH - safeH) * 0.5f, 0f) + viewHeightPx * 0.30f
        return Offset(
            x = rawPanX.coerceIn(-maxPanX, maxPanX),
            y = rawPanY.coerceIn(-maxPanY, maxPanY)
        )
    }

    /**
     * Inverts Compose's default-centered graphicsLayer transform (scale around viewport center,
     * then translate by panOffset) back into original bitmap pixel coordinates.
     */
    fun screenToImage(
        screenX: Float,
        screenY: Float,
        viewWidthPx: Float,
        viewHeightPx: Float,
        frame: StageImageFrame,
        zoomScale: Float,
        panX: Float,
        panY: Float
    ): Offset {
        val cx = viewWidthPx * 0.5f
        val cy = viewHeightPx * 0.5f
        val unscaledX = (screenX - panX - cx) / zoomScale + cx
        val unscaledY = (screenY - panY - cy) / zoomScale + cy
        return Offset(
            x = (unscaledX - frame.offsetX) / frame.fitScale,
            y = (unscaledY - frame.offsetY) / frame.fitScale
        )
    }

    fun isTransformModified(zoomScale: Float, panX: Float, panY: Float): Boolean {
        return abs(zoomScale - 1f) > 0.03f || abs(panX) > 6f || abs(panY) > 6f
    }
}
