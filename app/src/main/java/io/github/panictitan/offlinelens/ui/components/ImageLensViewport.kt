package io.github.panictitan.offlinelens.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.panictitan.offlinelens.R
import io.github.panictitan.offlinelens.domain.model.DetectedQrCode
import io.github.panictitan.offlinelens.domain.model.DetectedTextLine
import io.github.panictitan.offlinelens.domain.model.LensTextSelectionMode
import io.github.panictitan.offlinelens.domain.model.QrContentType
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Offline Google Lens-style Detect Viewport:
 * - High-contrast interactive text highlight boxes over every detected line
 * - Two text selection modes (configurable in Settings):
 *   1. TAP_AND_SHEET (default): Tap lines to toggle selection, long-press to open Select Text sheet
 *   2. DIRECT_OVERLAY: Invisible selectable text layer aligned directly over every detected line
 *      inside Compose's native SelectionContainer so long-press + drag handles copy directly from the image
 * - Compact QR code Copy / Open button fitted directly INSIDE each QR code's bounding box
 *   so surrounding text is never covered
 * - Pinch-to-zoom, pan, and double-tap reset
 */
@Composable
fun ImageLensViewport(
    sourceBitmap: Bitmap,
    detectedLines: List<DetectedTextLine>,
    selectedLineIds: Set<Int>,
    detectedQrCodes: List<DetectedQrCode>,
    textSelectionMode: LensTextSelectionMode = LensTextSelectionMode.TAP_AND_SHEET,
    topSafeInsetPx: Float = 0f,
    bottomSafeInsetPx: Float = 0f,
    onToggleLineSelection: (Int) -> Unit,
    onClearLineSelection: () -> Unit,
    onOpenNativeTextSelection: () -> Unit,
    onCopyQrCode: (DetectedQrCode) -> Unit,
    onOpenQrUrl: (String) -> Unit,
    onZoomStateChanged: (Boolean) -> Unit = {},
    resetZoomTrigger: Int = 0,
    modifier: Modifier = Modifier
) {
    if (sourceBitmap.isRecycled) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
        )
        return
    }

    val sourceImage = remember(sourceBitmap) { sourceBitmap.asImageBitmap() }
    var zoomScale by remember(sourceBitmap, resetZoomTrigger) { mutableFloatStateOf(1f) }
    var panOffset by remember(sourceBitmap, resetZoomTrigger) { mutableStateOf(Offset.Zero) }

    LaunchedEffect(zoomScale, panOffset) {
        onZoomStateChanged(
            ViewportTransformMath.isTransformModified(zoomScale, panOffset.x, panOffset.y)
        )
    }

    // High-contrast text box styling so overlays stand out clearly on both white paper & dark photos
    val primaryColor = MaterialTheme.colorScheme.primary
    val selectedFill = primaryColor.copy(alpha = 0.40f)
    val selectedStroke = primaryColor
    val unselectedFill = primaryColor.copy(alpha = 0.16f)
    val unselectedHaloStroke = Color.Black.copy(alpha = 0.36f)
    val unselectedInnerStroke = Color.White.copy(alpha = 0.92f)
    val qrBorderColor = MaterialTheme.colorScheme.tertiary

    val readingOrderLines = remember(detectedLines) {
        detectedLines.sortedWith(
            compareBy<DetectedTextLine>(
                { it.paragraphGroupId },
                { it.boundingBox.top },
                { it.boundingBox.left }
            )
        )
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .testTag("lens_detect_viewport")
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

        val cx = viewWidthPx * 0.5f
        val cy = viewHeightPx * 0.5f

        val gestureModifier = if (textSelectionMode == LensTextSelectionMode.TAP_AND_SHEET) {
            Modifier
                .pointerInput(sourceBitmap, viewWidthPx, viewHeightPx) {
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
                .pointerInput(detectedLines, sourceBitmap, zoomScale, panOffset, selectedLineIds, frame) {
                    detectTapGestures(
                        onDoubleTap = {
                            zoomScale = 1f
                            panOffset = Offset.Zero
                        },
                        onLongPress = { tap ->
                            val hit = hitTestDetectedLine(
                                tap = tap,
                                lines = detectedLines,
                                cx = cx,
                                cy = cy,
                                panOffset = panOffset,
                                zoomScale = zoomScale,
                                offsetX = offsetX,
                                offsetY = offsetY,
                                fitScale = fitScale
                            )
                            if (hit != null || detectedLines.isNotEmpty()) {
                                onOpenNativeTextSelection()
                            }
                        },
                        onTap = { tap ->
                            val hit = hitTestDetectedLine(
                                tap = tap,
                                lines = detectedLines,
                                cx = cx,
                                cy = cy,
                                panOffset = panOffset,
                                zoomScale = zoomScale,
                                offsetX = offsetX,
                                offsetY = offsetY,
                                fitScale = fitScale
                            )
                            if (hit != null) {
                                onToggleLineSelection(hit.trackingId)
                            } else if (selectedLineIds.isNotEmpty()) {
                                onClearLineSelection()
                            }
                        }
                    )
                }
        } else {
            // In DIRECT_OVERLAY mode, only intercept 2-finger pinch/pan so 1-finger long-press
            // and native selection handle dragging pass unobstructed to SelectionContainer.
            Modifier.pointerInput(sourceBitmap, viewWidthPx, viewHeightPx) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        if (pressedCount >= 2) {
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val centroidSize = event.calculateCentroidSize(useCurrent = false)
                            if (centroidSize > 0f && (abs(zoomChange - 1f) > 0.002f || panChange != Offset.Zero)) {
                                val newScale = ViewportTransformMath.clampZoom(zoomScale * zoomChange)
                                zoomScale = newScale
                                panOffset = ViewportTransformMath.clampPan(
                                    rawPanX = panOffset.x + panChange.x,
                                    rawPanY = panOffset.y + panChange.y,
                                    viewWidthPx = viewWidthPx,
                                    viewHeightPx = viewHeightPx,
                                    frame = latestFrame,
                                    zoomScale = newScale
                                )
                                event.changes.forEach { change ->
                                    if (change.positionChanged()) change.consume()
                                }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(gestureModifier)
        ) {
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
                if (sourceBitmap.isRecycled) return@Canvas
                val dstOffset = IntOffset(offsetX.roundToInt(), offsetY.roundToInt())
                val dstSize = IntSize(
                    drawnW.roundToInt().coerceAtLeast(1),
                    drawnH.roundToInt().coerceAtLeast(1)
                )

                drawImage(
                    image = sourceImage,
                    dstOffset = dstOffset,
                    dstSize = dstSize
                )

                // Draw high-contrast interactive text highlight boxes
                val padPx = 3.5.dp.toPx() / zoomScale
                for (line in detectedLines) {
                    val isSelected = textSelectionMode == LensTextSelectionMode.TAP_AND_SHEET &&
                        line.trackingId in selectedLineIds
                    val pts = line.cornerPoints
                    val path = Path().apply {
                        if (pts.size == 4) {
                            moveTo(offsetX + pts[0].x * fitScale, offsetY + pts[0].y * fitScale)
                            for (i in 1..3) {
                                lineTo(offsetX + pts[i].x * fitScale, offsetY + pts[i].y * fitScale)
                            }
                            close()
                        } else {
                            val r = line.boundingBox
                            moveTo(offsetX + r.left * fitScale - padPx, offsetY + r.top * fitScale - padPx)
                            lineTo(offsetX + r.right * fitScale + padPx, offsetY + r.top * fitScale - padPx)
                            lineTo(offsetX + r.right * fitScale + padPx, offsetY + r.bottom * fitScale + padPx)
                            lineTo(offsetX + r.left * fitScale - padPx, offsetY + r.bottom * fitScale + padPx)
                            close()
                        }
                    }

                    if (isSelected) {
                        drawPath(path = path, color = selectedFill)
                        drawPath(
                            path = path,
                            color = selectedStroke,
                            style = Stroke(width = 2.6.dp.toPx() / zoomScale)
                        )
                    } else {
                        drawPath(path = path, color = unselectedFill)
                        // Dual-contrast outline (subtle dark halo + crisp light stroke) for instant visibility
                        drawPath(
                            path = path,
                            color = unselectedHaloStroke,
                            style = Stroke(width = 2.5.dp.toPx() / zoomScale)
                        )
                        drawPath(
                            path = path,
                            color = unselectedInnerStroke,
                            style = Stroke(width = 1.4.dp.toPx() / zoomScale)
                        )
                    }
                }

                // Draw crisp viewfinder quad outlines over every detected QR code
                for (qr in detectedQrCodes) {
                    val pts = qr.cornerPoints
                    if (pts.size == 4) {
                        val path = Path().apply {
                            moveTo(offsetX + pts[0].x * fitScale, offsetY + pts[0].y * fitScale)
                            for (i in 1..3) {
                                lineTo(offsetX + pts[i].x * fitScale, offsetY + pts[i].y * fitScale)
                            }
                            close()
                        }
                        drawPath(
                            path = path,
                            color = qrBorderColor.copy(alpha = 0.14f)
                        )
                        drawPath(
                            path = path,
                            color = qrBorderColor,
                            style = Stroke(width = 2.4.dp.toPx() / zoomScale)
                        )
                    }
                }
            }

            // Lens Direct Overlay Selection Layer: invisible native Android selectable text pixel-locked over photo
            if (textSelectionMode == LensTextSelectionMode.DIRECT_OVERLAY && readingOrderLines.isNotEmpty()) {
                val textMeasurer = rememberTextMeasurer(cacheSize = 64)
                val selectionColors = TextSelectionColors(
                    handleColor = primaryColor,
                    backgroundColor = primaryColor.copy(alpha = 0.36f)
                )
                CompositionLocalProvider(LocalTextSelectionColors provides selectionColors) {
                    SelectionContainer(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("direct_overlay_selection_container")
                    ) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            readingOrderLines.forEach { line ->
                                key(line.trackingId) {
                                    val orientedBox = remember(line.trackingId, line.cornerPoints, line.boundingBox) {
                                        computeOrientedLineBox(line)
                                    }
                                    val screenCenterX =
                                        (offsetX + orientedBox.centerX * fitScale - cx) * zoomScale + cx + panOffset.x
                                    val screenCenterY =
                                        (offsetY + orientedBox.centerY * fitScale - cy) * zoomScale + cy + panOffset.y
                                    val screenWidth = (orientedBox.width * fitScale * zoomScale).coerceAtLeast(18f)
                                    val screenHeight = (orientedBox.height * fitScale * zoomScale).coerceAtLeast(14f)
                                    val screenLeft = screenCenterX - screenWidth * 0.5f
                                    val screenTop = screenCenterY - screenHeight * 0.5f

                                    val widthKey = (screenWidth * 2f).roundToInt()
                                    val heightKey = (screenHeight * 2f).roundToInt()
                                    val fittedStyle = remember(
                                        line.text,
                                        widthKey,
                                        heightKey,
                                        density.density,
                                        density.fontScale
                                    ) {
                                        fitOverlayTextStyle(
                                            text = line.text,
                                            targetWidthPx = screenWidth,
                                            targetHeightPx = screenHeight,
                                            textMeasurer = textMeasurer,
                                            density = density
                                        )
                                    }

                                    val boxWidthDp = with(density) { (screenWidth + 2f).toDp() }
                                    val boxHeightDp = with(density) { screenHeight.toDp() }

                                    Box(
                                        contentAlignment = Alignment.CenterStart,
                                        modifier = Modifier
                                            .offset { IntOffset(screenLeft.roundToInt(), screenTop.roundToInt()) }
                                            .size(width = boxWidthDp, height = boxHeightDp)
                                            .then(
                                                if (orientedBox.angleDeg != 0f) {
                                                    Modifier.graphicsLayer { rotationZ = orientedBox.angleDeg }
                                                } else {
                                                    Modifier
                                                }
                                            )
                                    ) {
                                        Text(
                                            text = line.text,
                                            color = Color.Transparent,
                                            style = fittedStyle,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Visible
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Compact QR Code Copy / Open Overlay fitted directly INSIDE each QR code bounding box
        detectedQrCodes.forEach { qr ->
            val r = qr.boundingBox
            val qrLeftPx = (offsetX + r.left * fitScale - cx) * zoomScale + cx + panOffset.x
            val qrTopPx = (offsetY + r.top * fitScale - cy) * zoomScale + cy + panOffset.y
            val qrWidthPx = (r.width() * fitScale * zoomScale).coerceAtLeast(36f)
            val qrHeightPx = (r.height() * fitScale * zoomScale).coerceAtLeast(36f)

            val qrCenterX = qrLeftPx + qrWidthPx * 0.5f
            val qrCenterY = qrTopPx + qrHeightPx * 0.5f
            val qrWidthDp = with(density) { qrWidthPx.toDp() }
            val qrHeightDp = with(density) { qrHeightPx.toDp() }

            // Fit strictly inside the QR bounding box (with gentle clamp so tiny QRs stay tappable)
            val isUrl = qr.contentType == QrContentType.URL
            val showCopyLabel = qrWidthDp >= 92.dp && qrHeightDp >= 44.dp
            val badgeMaxWidthDp = (qrWidthDp - 8.dp).coerceIn(
                minimumValue = if (isUrl) 76.dp else 44.dp,
                maximumValue = if (isUrl) 138.dp else 108.dp
            )
            val badgeHeightDp = (qrHeightDp - 8.dp).coerceIn(34.dp, 42.dp)

            val badgeWpx = with(density) { badgeMaxWidthDp.toPx() }
            val badgeHpx = with(density) { badgeHeightDp.toPx() }
            val clampedX = (qrCenterX - badgeWpx * 0.5f)
                .coerceIn(8f, (viewWidthPx - badgeWpx - 8f).coerceAtLeast(8f))
            val clampedY = (qrCenterY - badgeHpx * 0.5f)
                .coerceIn(8f, (viewHeightPx - badgeHpx - 8f).coerceAtLeast(8f))

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .offset { IntOffset(clampedX.roundToInt(), clampedY.roundToInt()) }
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .widthIn(max = badgeMaxWidthDp)
                    .testTag("qr_overlay_badge_${qr.id}")
            ) {
                CompactQrInsideBadge(
                    qr = qr,
                    showCopyLabel = showCopyLabel,
                    badgeHeightDp = badgeHeightDp,
                    onCopy = { onCopyQrCode(qr) },
                    onOpenUrl = { onOpenQrUrl(qr.rawValue) }
                )
            }
        }
    }
}

@Composable
private fun CompactQrInsideBadge(
    qr: DetectedQrCode,
    showCopyLabel: Boolean,
    badgeHeightDp: androidx.compose.ui.unit.Dp,
    onCopy: () -> Unit,
    onOpenUrl: () -> Unit
) {
    val isUrl = qr.contentType == QrContentType.URL
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Surface(
            onClick = onCopy,
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.94f),
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            tonalElevation = 6.dp,
            shadowElevation = 6.dp,
            modifier = Modifier
                .height(badgeHeightDp)
                .testTag("qr_copy_${qr.id}")
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier.padding(horizontal = if (showCopyLabel) 10.dp else 9.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.ContentCopy,
                    contentDescription = stringResource(R.string.action_copy_qr),
                    modifier = Modifier.size(16.dp)
                )
                if (showCopyLabel) {
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = stringResource(R.string.label_qr_copy_short),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (isUrl) {
            Surface(
                onClick = onOpenUrl,
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.94f),
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                tonalElevation = 6.dp,
                shadowElevation = 6.dp,
                modifier = Modifier
                    .size(badgeHeightDp)
                    .testTag("qr_open_url_${qr.id}")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = stringResource(R.string.action_open_qr_link),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

private data class OrientedLineBox(
    val centerX: Float,
    val centerY: Float,
    val width: Float,
    val height: Float,
    val angleDeg: Float
)

/**
 * Extracts the tight oriented geometry from ML Kit's 4 corner points (top-left, top-right,
 * bottom-right, bottom-left) so slightly tilted lines align with the drawn quad, while falling
 * back cleanly to the axis-aligned bounding box for non-standard orientations.
 */
private fun computeOrientedLineBox(line: DetectedTextLine): OrientedLineBox {
    val pts = line.cornerPoints
    if (pts.size == 4) {
        val p0 = pts[0]
        val p1 = pts[1]
        val p2 = pts[2]
        val p3 = pts[3]
        val topDx = p1.x - p0.x
        val topDy = p1.y - p0.y
        val rawAngle = Math.toDegrees(atan2(topDy.toDouble(), topDx.toDouble())).toFloat()
        if (abs(rawAngle) <= 45f) {
            val topW = hypot(topDx, topDy)
            val botW = hypot(p2.x - p3.x, p2.y - p3.y)
            val leftH = hypot(p3.x - p0.x, p3.y - p0.y)
            val rightH = hypot(p2.x - p1.x, p2.y - p1.y)
            val width = ((topW + botW) * 0.5f).coerceAtLeast(1f)
            val height = ((leftH + rightH) * 0.5f).coerceAtLeast(1f)
            val centerX = (p0.x + p1.x + p2.x + p3.x) * 0.25f
            val centerY = (p0.y + p1.y + p2.y + p3.y) * 0.25f
            val effectiveAngle = if (abs(rawAngle) >= 1.2f) rawAngle else 0f
            return OrientedLineBox(
                centerX = centerX,
                centerY = centerY,
                width = width,
                height = height,
                angleDeg = effectiveAngle
            )
        }
    }
    val r = line.boundingBox
    return OrientedLineBox(
        centerX = r.centerX(),
        centerY = r.centerY(),
        width = r.width().coerceAtLeast(1f),
        height = r.height().coerceAtLeast(1f),
        angleDeg = 0f
    )
}

/**
 * Measures the real rendered pixel bounds of [text] using Compose's [TextMeasurer] and locks both
 * height (cancelling device DPI & system fontScale) and horizontal glyph span via
 * [TextGeometricTransform.scaleX] so native selection handles and highlights match the OCR box
 * pixel-for-pixel from the first character to the last.
 */
@Suppress("DEPRECATION")
private fun fitOverlayTextStyle(
    text: String,
    targetWidthPx: Float,
    targetHeightPx: Float,
    textMeasurer: TextMeasurer,
    density: Density
): TextStyle {
    val safeText = text.ifEmpty { " " }
    val platformStyle = PlatformTextStyle(includeFontPadding = false)
    val lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.Both
    )

    // Pass 1: measure natural glyph height at a reference sp size so density & fontScale cancel out
    val refFontSizeSp = 24f
    val refLayout = textMeasurer.measure(
        text = safeText,
        style = TextStyle(
            fontSize = refFontSizeSp.sp,
            platformStyle = platformStyle,
            lineHeightStyle = lineHeightStyle
        ),
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Visible
    )
    val refHeightPx = refLayout.size.height.toFloat().coerceAtLeast(1f)
    var fittedFontSizeSp = (refFontSizeSp * (targetHeightPx / refHeightPx)).coerceIn(4f, 120f)
    val targetLineHeightSp = with(density) { targetHeightPx.toSp() }.value.coerceAtLeast(4f)

    // Pass 2: measure exact unstretched advance width at the height-matched font size
    val heightMatchedLayout = textMeasurer.measure(
        text = safeText,
        style = TextStyle(
            fontSize = fittedFontSizeSp.sp,
            lineHeight = targetLineHeightSp.sp,
            platformStyle = platformStyle,
            lineHeightStyle = lineHeightStyle
        ),
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Visible
    )
    val naturalWidthPx = if (heightMatchedLayout.lineCount > 0) {
        max(
            heightMatchedLayout.size.width.toFloat(),
            heightMatchedLayout.getLineRight(0) - heightMatchedLayout.getLineLeft(0)
        )
    } else {
        heightMatchedLayout.size.width.toFloat()
    }.coerceAtLeast(1f)

    var scaleX = targetWidthPx / naturalWidthPx
    if (scaleX < 0.42f) {
        fittedFontSizeSp = (fittedFontSizeSp * (scaleX / 0.42f)).coerceAtLeast(4f)
        scaleX = 0.42f
    } else if (scaleX > 3.2f) {
        scaleX = 3.2f
    }

    // Pass 3: verify stretched advance width and correct any sub-pixel kerning/hinting drift
    val verifiedLayout = textMeasurer.measure(
        text = safeText,
        style = TextStyle(
            fontSize = fittedFontSizeSp.sp,
            lineHeight = targetLineHeightSp.sp,
            textGeometricTransform = TextGeometricTransform(scaleX = scaleX),
            platformStyle = platformStyle,
            lineHeightStyle = lineHeightStyle
        ),
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Visible
    )
    val verifiedWidthPx = if (verifiedLayout.lineCount > 0) {
        (verifiedLayout.getLineRight(0) - verifiedLayout.getLineLeft(0))
            .coerceAtLeast(verifiedLayout.size.width.toFloat())
    } else {
        verifiedLayout.size.width.toFloat()
    }.coerceAtLeast(1f)

    if (abs(verifiedWidthPx - targetWidthPx) > 1.5f) {
        scaleX = (scaleX * (targetWidthPx / verifiedWidthPx)).coerceIn(0.35f, 3.5f)
    }

    return TextStyle(
        fontSize = fittedFontSizeSp.sp,
        lineHeight = targetLineHeightSp.sp,
        textGeometricTransform = TextGeometricTransform(scaleX = scaleX),
        platformStyle = platformStyle,
        lineHeightStyle = lineHeightStyle
    )
}

private fun hitTestDetectedLine(
    tap: Offset,
    lines: List<DetectedTextLine>,
    cx: Float,
    cy: Float,
    panOffset: Offset,
    zoomScale: Float,
    offsetX: Float,
    offsetY: Float,
    fitScale: Float
): DetectedTextLine? {
    val unscaledX = (tap.x - panOffset.x - cx) / zoomScale + cx
    val unscaledY = (tap.y - panOffset.y - cy) / zoomScale + cy
    val imageX = (unscaledX - offsetX) / fitScale
    val imageY = (unscaledY - offsetY) / fitScale
    val hitPad = 14f / fitScale
    return lines.firstOrNull { line ->
        val r = line.boundingBox
        imageX >= r.left - hitPad &&
            imageX <= r.right + hitPad &&
            imageY >= r.top - hitPad &&
            imageY <= r.bottom + hitPad
    }
}
