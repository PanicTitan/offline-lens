package io.github.panictitan.offlinelens.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewportTransformMathTest {

    @Test
    fun `computeSafeFrame keeps tall portrait screenshots strictly between top and bottom bars`() {
        val viewW = 1080f
        val viewH = 2200f
        val topSafe = 240f
        val bottomSafe = 420f

        val frame = ViewportTransformMath.computeSafeFrame(
            viewWidthPx = viewW,
            viewHeightPx = viewH,
            imageWidthPx = 1080f,
            imageHeightPx = 2400f,
            topSafeInsetPx = topSafe,
            bottomSafeInsetPx = bottomSafe
        )

        assertTrue("Top of framed image must sit at or below top bar", frame.offsetY >= topSafe - 0.5f)
        assertTrue(
            "Bottom of framed image must sit at or above bottom dock",
            frame.offsetY + frame.drawnHeightPx <= viewH - bottomSafe + 0.5f
        )
        assertTrue("Width must stay within viewport", frame.drawnWidthPx <= viewW + 0.5f)
    }

    @Test
    fun `zoom clamps down to 0_5x and allows free pan when zoomed out`() {
        val frame = ViewportTransformMath.computeSafeFrame(
            viewWidthPx = 1080f,
            viewHeightPx = 2200f,
            imageWidthPx = 1080f,
            imageHeightPx = 1920f,
            topSafeInsetPx = 220f,
            bottomSafeInsetPx = 360f
        )

        assertEquals(0.5f, ViewportTransformMath.clampZoom(0.2f), 0.001f)
        assertEquals(5.0f, ViewportTransformMath.clampZoom(8.0f), 0.001f)

        val pannedAtHalfScale = ViewportTransformMath.clampPan(
            rawPanX = 120f,
            rawPanY = -180f,
            viewWidthPx = 1080f,
            viewHeightPx = 2200f,
            frame = frame,
            zoomScale = 0.5f
        )
        assertEquals(120f, pannedAtHalfScale.x, 0.01f)
        assertEquals(-180f, pannedAtHalfScale.y, 0.01f)
        assertTrue(ViewportTransformMath.isTransformModified(0.5f, 0f, 0f))
        assertTrue(ViewportTransformMath.isTransformModified(1.0f, 40f, 0f))
        assertFalse(ViewportTransformMath.isTransformModified(1.0f, 0f, 0f))
    }

    @Test
    fun `screenToImage accurately inverts 0_5x zoom-out and pan back to bitmap pixels`() {
        val viewW = 1080f
        val viewH = 2200f
        val frame = ViewportTransformMath.computeSafeFrame(
            viewWidthPx = viewW,
            viewHeightPx = viewH,
            imageWidthPx = 1000f,
            imageHeightPx = 2000f,
            topSafeInsetPx = 200f,
            bottomSafeInsetPx = 400f
        )

        val targetImgX = 320f
        val targetImgY = 1480f
        val zoom = 0.65f
        val panX = -85f
        val panY = 110f

        // Forward transform matching Compose graphicsLayer centered at (viewW/2, viewH/2)
        val cx = viewW * 0.5f
        val cy = viewH * 0.5f
        val baseScreenX = frame.offsetX + targetImgX * frame.fitScale
        val baseScreenY = frame.offsetY + targetImgY * frame.fitScale
        val transformedX = (baseScreenX - cx) * zoom + cx + panX
        val transformedY = (baseScreenY - cy) * zoom + cy + panY

        val recovered = ViewportTransformMath.screenToImage(
            screenX = transformedX,
            screenY = transformedY,
            viewWidthPx = viewW,
            viewHeightPx = viewH,
            frame = frame,
            zoomScale = zoom,
            panX = panX,
            panY = panY
        )

        assertEquals(targetImgX, recovered.x, 0.1f)
        assertEquals(targetImgY, recovered.y, 0.1f)
    }
}
