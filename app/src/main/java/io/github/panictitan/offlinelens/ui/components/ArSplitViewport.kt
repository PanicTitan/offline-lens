package io.github.panictitan.offlinelens.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import io.github.panictitan.offlinelens.R
import io.github.panictitan.offlinelens.domain.model.TranslatedOverlayBlock
import io.github.panictitan.offlinelens.vision.render.ArOverlayCompositor
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Interactive AR Viewport supporting:
 * - Seamless Google Lens-style translated rendering (zero permanent wireframe borders)
 * - Finger-locked horizontal Split-Wipe comparison slider
 * - Pinch-to-zoom, pan, and double-tap reset (enabled for Image Mode & Frozen Camera)
 * - Accurate aspect-fit tap-to-inspect hit-testing on detected text polygons
 */
@Composable
fun ArSplitViewport(
    sourceBitmap: Bitmap,
    translatedBitmap: Bitmap,
    blocks: List<TranslatedOverlayBlock>,
    compositor: ArOverlayCompositor,
    isSplitWipeEnabled: Boolean,
    splitWipeRatio: Float,
    onSplitWipeRatioChange: (Float) -> Unit,
    onBlockTapped: (TranslatedOverlayBlock) -> Unit,
    selectedBlockId: Int?,
    enableZoomPan: Boolean,
    topSafeInsetPx: Float = 0f,
    bottomSafeInsetPx: Float = 0f,
    onZoomStateChanged: (Boolean) -> Unit = {},
    resetZoomTrigger: Int = 0,
    modifier: Modifier = Modifier
) {
    if (sourceBitmap.isRecycled || translatedBitmap.isRecycled) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
        )
        return
    }

    val sourceImage = remember(sourceBitmap) { sourceBitmap.asImageBitmap() }
    val translatedImage = remember(translatedBitmap) { translatedBitmap.asImageBitmap() }

    var zoomScale by remember(sourceBitmap, resetZoomTrigger) { mutableFloatStateOf(1f) }
    var panOffset by remember(sourceBitmap, resetZoomTrigger) { mutableStateOf(Offset.Zero) }

    LaunchedEffect(zoomScale, panOffset) {
        onZoomStateChanged(
            ViewportTransformMath.isTransformModified(zoomScale, panOffset.x, panOffset.y)
        )
    }

    val highlightColor = MaterialTheme.colorScheme.tertiary

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .testTag("ar_split_viewport")
    ) {
        val density = LocalDensity.current
        val viewWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val viewHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)

        val imgW = sourceBitmap.width.toFloat().coerceAtLeast(1f)
        val imgH = sourceBitmap.height.toFloat().coerceAtLeast(1f)
        val frame = ViewportTransformMath.computeSafeFrame(
            viewWidthPx = viewWidthPx,
            viewHeightPx = viewHeightPx,
            imageWidthPx = imgW,
            imageHeightPx = imgH,
            topSafeInsetPx = topSafeInsetPx,
            bottomSafeInsetPx = bottomSafeInsetPx
        )
        val latestFrame by rememberUpdatedState(frame)
        val fitScale = frame.fitScale
        val drawnW = frame.drawnWidthPx
        val drawnH = frame.drawnHeightPx
        val offsetX = frame.offsetX
        val offsetY = frame.offsetY

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(enableZoomPan, sourceBitmap, viewWidthPx, viewHeightPx) {
                    if (enableZoomPan) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val newScale = ViewportTransformMath.clampZoom(zoomScale * zoom)
                            zoomScale = newScale
                            panOffset = ViewportTransformMath.clampPan(
                                rawPanX = panOffset.x + pan.x,
                                rawPanY = panOffset.y + pan.y,
                                viewWidthPx = viewWidthPx,
                                viewHeightPx = viewHeightPx,
                                frame = latestFrame,
                                zoomScale = newScale
                            )
                        }
                    }
                }
                .pointerInput(blocks, sourceBitmap, zoomScale, panOffset, frame) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (enableZoomPan) {
                                zoomScale = 1f
                                panOffset = Offset.Zero
                            }
                        },
                        onTap = { tap ->
                            val imagePt = ViewportTransformMath.screenToImage(
                                screenX = tap.x,
                                screenY = tap.y,
                                viewWidthPx = viewWidthPx,
                                viewHeightPx = viewHeightPx,
                                frame = frame,
                                zoomScale = zoomScale,
                                panX = panOffset.x,
                                panY = panOffset.y
                            )
                            compositor.hitTestBlock(imagePt.x, imagePt.y, blocks)?.let(onBlockTapped)
                        }
                    )
                }
        ) {
            // Unified guarded Canvas for both Original (base) and Translated (clipped) layers.
            // Checking isRecycled inside DrawScope guarantees main-thread Canvas draw crashes never occur.
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = zoomScale
                        scaleY = zoomScale
                        translationX = panOffset.x
                        translationY = panOffset.y
                    }
            ) {
                if (sourceBitmap.isRecycled || translatedBitmap.isRecycled) return@Canvas
                val dstOffset = IntOffset(offsetX.roundToInt(), offsetY.roundToInt())
                val dstSize = androidx.compose.ui.unit.IntSize(
                    drawnW.roundToInt().coerceAtLeast(1),
                    drawnH.roundToInt().coerceAtLeast(1)
                )

                // Base layer: Original untouched image (visible on left side of split-wipe)
                drawImage(
                    image = sourceImage,
                    dstOffset = dstOffset,
                    dstSize = dstSize
                )

                // Foreground layer: Translated AR composited image (clipped when split-wipe is active)
                val clipLeft = if (isSplitWipeEnabled) size.width * splitWipeRatio else 0f
                clipRect(left = clipLeft, top = 0f, right = size.width, bottom = size.height) {
                    drawImage(
                        image = translatedImage,
                        dstOffset = dstOffset,
                        dstSize = dstSize
                    )
                }

                // Seamless Lens style with no permanent wireframe boxes, highlighting only the actively tapped block
                if (selectedBlockId != null) {
                    val selected = blocks.firstOrNull { it.trackingId == selectedBlockId }
                    if (selected != null && selected.cornerPoints.size == 4) {
                        val path = Path().apply {
                            val p0 = selected.cornerPoints[0]
                            moveTo(offsetX + p0.x * fitScale, offsetY + p0.y * fitScale)
                            for (i in 1..3) {
                                val pt = selected.cornerPoints[i]
                                lineTo(offsetX + pt.x * fitScale, offsetY + pt.y * fitScale)
                            }
                            close()
                        }
                        drawPath(
                            path = path,
                            color = highlightColor,
                            style = Stroke(width = 2.5.dp.toPx())
                        )
                    }
                }
            }
        }

        // Interactive Split-Wipe Divider & Drag Handle (tracks absolute finger X in stationary space)
        if (isSplitWipeEnabled) {
            SplitWipeDividerOverlay(
                viewWidthPx = viewWidthPx,
                splitWipeRatio = splitWipeRatio,
                onSplitWipeRatioChange = onSplitWipeRatioChange,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

/**
 * Finger-locked horizontal Split-Wipe comparison slider overlay.
 * Captures horizontal drags initiated within 44dp of the divider line in stationary viewport
 * coordinates (never suffering stale closure values or moving-child offset jitter), while letting
 * touches outside the divider pass through untouched for zoom/pan and block tap-to-inspect.
 */
@Composable
fun SplitWipeDividerOverlay(
    viewWidthPx: Float,
    splitWipeRatio: Float,
    onSplitWipeRatioChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val hitSlopPx = with(density) { 44.dp.toPx() }
    val halfHandlePx = with(density) { 24.dp.roundToPx() }
    val dividerColor = MaterialTheme.colorScheme.primary

    val latestRatio by rememberUpdatedState(splitWipeRatio)
    val latestOnChange by rememberUpdatedState(onSplitWipeRatioChange)

    Box(
        modifier = modifier
            .testTag("split_wipe_slider")
            .pointerInput(viewWidthPx) {
                awaitEachGesture {
                    // Observe initial press on Initial pass so divider wins over underlying zoom/pan
                    val down = awaitFirstDown(
                        requireUnconsumed = false,
                        pass = PointerEventPass.Initial
                    )
                    val currentHandleX = latestRatio * viewWidthPx
                    if (abs(down.position.x - currentHandleX) > hitSlopPx) {
                        // Touch started away from divider: leave unconsumed for zoom/pan/tap
                        return@awaitEachGesture
                    }
                    down.consume()

                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id }
                            ?: event.changes.firstOrNull()
                            ?: break
                        if (!change.pressed) {
                            change.consume()
                            break
                        }
                        change.consume()
                        val updatedRatio = (change.position.x / viewWidthPx).coerceIn(0.04f, 0.96f)
                        latestOnChange(updatedRatio)
                    }
                }
            }
    ) {
        val handleX = (viewWidthPx * splitWipeRatio).roundToInt()

        // Visual vertical divider + circular drag thumb
        Box(
            modifier = Modifier
                .offset { IntOffset(handleX - halfHandlePx, 0) }
                .width(48.dp)
                .fillMaxHeight(),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .fillMaxHeight()
                    .background(dividerColor)
            )
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                tonalElevation = 6.dp,
                shadowElevation = 6.dp,
                modifier = Modifier.size(48.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.CompareArrows,
                        contentDescription = stringResource(R.string.action_toggle_split_wipe),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }

        // Original / Translated side pills (positioned cleanly below floating top HUD & telemetry pill)
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.88f),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 16.dp, top = 118.dp)
        ) {
            Text(
                text = stringResource(R.string.label_original),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.92f),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(end = 16.dp, top = 118.dp)
        ) {
            Text(
                text = stringResource(R.string.label_translated),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }
    }
}
