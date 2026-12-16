package io.github.panictitan.offlinelens.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.panictitan.offlinelens.R
import io.github.panictitan.offlinelens.domain.model.SegmentBrushMode
import io.github.panictitan.offlinelens.domain.model.SegmentStrokePoint
import io.github.panictitan.offlinelens.domain.model.SegmentUserStroke
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Interactive Object Cutout (Segmentation) Studio Screen powered by MediaPipe MagicTouch.
 *
 * Interaction model:
 * - Single-finger tap OR freehand brush drag in ADD mode lifts the tapped/brushed object with a
 *   luminous glowing contour on a subtly dimmed photo backdrop.
 * - Switch to ERASE brush to paint out unwanted areas; Undo and Clear refine strokes cleanly.
 * - Two-finger pinch-to-zoom & pan for fine boundary touch-ups (plus 1-tap reset zoom chip).
 * - Copy transparent tightly-cropped PNG cutout directly to clipboard, Save PNG to Downloads, or Share.
 */
@Composable
fun ImageSegmentView(
    sourceBitmap: Bitmap,
    previewOverlayBitmap: Bitmap?,
    cutoutBitmap: Bitmap?,
    brushMode: SegmentBrushMode,
    strokeCount: Int,
    coveragePct: Int,
    lastProcessingMs: Long,
    showStatsBar: Boolean,
    isSegmenting: Boolean,
    onSelectBrushMode: (SegmentBrushMode) -> Unit,
    onAddStroke: (SegmentUserStroke, Int) -> Unit,
    onUndoStroke: (Int) -> Unit,
    onClearStrokes: () -> Unit,
    onCopyCutout: () -> Unit,
    onSaveCutoutPng: () -> Unit,
    onShareCutout: () -> Unit,
    onBackToDetect: () -> Unit,
    onOpenModelManager: () -> Unit,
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

    val sourceImageBitmap = remember(sourceBitmap) { sourceBitmap.asImageBitmap() }
    val overlayImageBitmap = remember(previewOverlayBitmap) {
        previewOverlayBitmap?.takeIf { !it.isRecycled }?.asImageBitmap()
    }
    val overlayAlpha by animateFloatAsState(
        targetValue = if (overlayImageBitmap != null) 1f else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "segment_overlay_alpha"
    )

    val glowColor = MaterialTheme.colorScheme.primary
    val glowColorArgb = glowColor.toArgb()
    val addStrokeColor = MaterialTheme.colorScheme.primary
    val eraseStrokeColor = MaterialTheme.colorScheme.error

    var zoomScale by remember(sourceBitmap) { mutableFloatStateOf(1f) }
    var panOffset by remember(sourceBitmap) { mutableStateOf(Offset.Zero) }

    // Live trail drawn under the user's finger while brushing
    val activeTrailNorm = remember { mutableStateListOf<SegmentStrokePoint>() }
    var activeTrailBrush by remember { mutableStateOf(brushMode) }

    val latestBrushMode by rememberUpdatedState(brushMode)
    val latestGlowColorArgb by rememberUpdatedState(glowColorArgb)
    val latestOnAddStroke by rememberUpdatedState(onAddStroke)
    val hasCutout = cutoutBitmap != null && !cutoutBitmap.isRecycled

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .testTag("image_segment_view")
    ) {
        // Safe-framed interactive photo + glowing cutout canvas
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val density = LocalDensity.current
            val viewW = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
            val viewH = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
            val imgW = sourceBitmap.width.toFloat().coerceAtLeast(1f)
            val imgH = sourceBitmap.height.toFloat().coerceAtLeast(1f)
            val statusTopPx = WindowInsets.statusBars.getTop(density).toFloat()
            val topSafePx = statusTopPx + with(density) {
                (if (showStatsBar && lastProcessingMs > 0L) 104.dp else 74.dp).toPx()
            }
            val bottomSafePx = with(density) { 190.dp.toPx() }
            val frame = ViewportTransformMath.computeSafeFrame(
                viewWidthPx = viewW,
                viewHeightPx = viewH,
                imageWidthPx = imgW,
                imageHeightPx = imgH,
                topSafeInsetPx = topSafePx,
                bottomSafeInsetPx = bottomSafePx
            )
            val latestFrame by rememberUpdatedState(frame)
            val baseW = frame.drawnWidthPx
            val baseH = frame.drawnHeightPx
            val stageCenterX = frame.offsetX + baseW * 0.5f
            val stageCenterY = frame.offsetY + baseH * 0.5f

            val drawnW = baseW * zoomScale
            val drawnH = baseH * zoomScale
            val drawnLeft = stageCenterX - drawnW * 0.5f + panOffset.x
            val drawnTop = stageCenterY - drawnH * 0.5f + panOffset.y

            val minSampleDistPx = with(density) { 8.dp.toPx() }
            val latestDrawnLeft by rememberUpdatedState(drawnLeft)
            val latestDrawnTop by rememberUpdatedState(drawnTop)
            val latestDrawnW by rememberUpdatedState(drawnW)
            val latestDrawnH by rememberUpdatedState(drawnH)

            fun clampPan(rawPan: Offset, targetScale: Float): Offset {
                return ViewportTransformMath.clampPan(
                    rawPanX = rawPan.x,
                    rawPanY = rawPan.y,
                    viewWidthPx = viewW,
                    viewHeightPx = viewH,
                    frame = latestFrame,
                    zoomScale = targetScale
                )
            }

            fun screenToNorm(pos: Offset): SegmentStrokePoint? {
                val left = latestDrawnLeft
                val top = latestDrawnTop
                val w = latestDrawnW
                val h = latestDrawnH
                if (w <= 0f || h <= 0f) return null
                val nx = (pos.x - left) / w
                val ny = (pos.y - top) / h
                if (nx < -0.02f || nx > 1.02f || ny < -0.02f || ny > 1.02f) return null
                return SegmentStrokePoint(
                    x = nx.coerceIn(0f, 1f),
                    y = ny.coerceIn(0f, 1f)
                )
            }

            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(sourceBitmap, viewW, viewH) {
                        awaitEachGesture {
                            val firstDown = awaitFirstDown(requireUnconsumed = false)
                            val startNorm = screenToNorm(firstDown.position)
                            var isMultiTouch = false
                            var lastScreenPos = firstDown.position

                            activeTrailNorm.clear()
                            activeTrailBrush = latestBrushMode
                            if (startNorm != null) {
                                activeTrailNorm.add(startNorm)
                            }

                            while (true) {
                                val event = awaitPointerEvent()
                                val pressedChanges = event.changes.filter { it.pressed }
                                if (pressedChanges.isEmpty()) {
                                    event.changes.forEach { it.consume() }
                                    break
                                }

                                if (pressedChanges.size >= 2) {
                                    if (!isMultiTouch) {
                                        isMultiTouch = true
                                        activeTrailNorm.clear()
                                    }
                                    val zoomChange = event.calculateZoom()
                                    val panChange = event.calculatePan()
                                    val centroid = event.calculateCentroid(useCurrent = false)
                                    val oldScale = zoomScale
                                    val newScale = ViewportTransformMath.clampZoom(oldScale * zoomChange)
                                    val centerOffset = Offset(
                                        latestFrame.offsetX + latestFrame.drawnWidthPx * 0.5f,
                                        latestFrame.offsetY + latestFrame.drawnHeightPx * 0.5f
                                    )
                                    val relCentroid = centroid - centerOffset - panOffset
                                    val scaleFactor = newScale / oldScale
                                    val adjusted = panOffset + panChange - relCentroid * (scaleFactor - 1f)
                                    val updatedPan = clampPan(adjusted, newScale)

                                    zoomScale = newScale
                                    panOffset = updatedPan
                                    event.changes.forEach { it.consume() }
                                } else if (!isMultiTouch) {
                                    val primary = pressedChanges.first()
                                    primary.consume()
                                    val dist = hypot(
                                        (primary.position.x - lastScreenPos.x).toDouble(),
                                        (primary.position.y - lastScreenPos.y).toDouble()
                                    ).toFloat()
                                    if (dist >= minSampleDistPx && activeTrailNorm.size < 64) {
                                        screenToNorm(primary.position)?.let { pt ->
                                            activeTrailNorm.add(pt)
                                            lastScreenPos = primary.position
                                        }
                                    }
                                }
                            }

                            if (!isMultiTouch && activeTrailNorm.isNotEmpty()) {
                                val pointsCopy = activeTrailNorm.toList()
                                val mode = activeTrailBrush
                                activeTrailNorm.clear()
                                latestOnAddStroke(
                                    SegmentUserStroke(points = pointsCopy, brushMode = mode),
                                    latestGlowColorArgb
                                )
                            } else {
                                activeTrailNorm.clear()
                            }
                        }
                    }
            ) {
                if (sourceBitmap.isRecycled) return@Canvas
                val dstOffset = IntOffset(drawnLeft.roundToInt(), drawnTop.roundToInt())
                val dstSize = IntSize(
                    drawnW.roundToInt().coerceAtLeast(1),
                    drawnH.roundToInt().coerceAtLeast(1)
                )
                drawImage(
                    image = sourceImageBitmap,
                    dstOffset = dstOffset,
                    dstSize = dstSize
                )

                val overlay = overlayImageBitmap
                if (overlay != null && overlayAlpha > 0.01f) {
                    drawImage(
                        image = overlay,
                        dstOffset = dstOffset,
                        dstSize = dstSize,
                        alpha = overlayAlpha
                    )
                }

                // Live brush stroke preview while user taps or draws
                if (activeTrailNorm.isNotEmpty()) {
                    val strokeColor = if (activeTrailBrush == SegmentBrushMode.ADD) {
                        addStrokeColor
                    } else {
                        eraseStrokeColor
                    }
                    if (activeTrailNorm.size == 1) {
                        val pt = activeTrailNorm.first()
                        val sx = drawnLeft + pt.x * drawnW
                        val sy = drawnTop + pt.y * drawnH
                        drawCircle(
                            color = strokeColor.copy(alpha = 0.35f),
                            radius = 22.dp.toPx(),
                            center = Offset(sx, sy)
                        )
                        drawCircle(
                            color = Color.White,
                            radius = 8.dp.toPx(),
                            center = Offset(sx, sy),
                            style = Stroke(width = 2.5.dp.toPx())
                        )
                    } else {
                        val path = Path().apply {
                            val first = activeTrailNorm.first()
                            moveTo(drawnLeft + first.x * drawnW, drawnTop + first.y * drawnH)
                            for (i in 1 until activeTrailNorm.size) {
                                val p = activeTrailNorm[i]
                                lineTo(drawnLeft + p.x * drawnW, drawnTop + p.y * drawnH)
                            }
                        }
                        drawPath(
                            path = path,
                            color = strokeColor.copy(alpha = 0.42f),
                            style = Stroke(
                                width = 18.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round
                            )
                        )
                        drawPath(
                            path = path,
                            color = Color.White.copy(alpha = 0.92f),
                            style = Stroke(
                                width = 4.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round
                            )
                        )
                    }
                }
            }
        }

        // Minimal Floating Top Bar (Back, Stage Title/Optional Stats, Reset Zoom, Settings)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                FilledTonalIconButton(
                    onClick = onBackToDetect,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("segment_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.action_back_to_detect)
                    )
                }

                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                    tonalElevation = 6.dp,
                    shadowElevation = 4.dp,
                    modifier = Modifier.height(44.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 16.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCut,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.stage_segment),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (ViewportTransformMath.isTransformModified(zoomScale, panOffset.x, panOffset.y)) {
                        FilledTonalIconButton(
                            onClick = {
                                zoomScale = 1f
                                panOffset = Offset.Zero
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("segment_reset_zoom_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.CenterFocusStrong,
                                contentDescription = stringResource(R.string.action_reset_zoom)
                            )
                        }
                    }

                    FilledTonalIconButton(
                        onClick = onOpenModelManager,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("segment_open_settings_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = stringResource(R.string.action_open_model_manager)
                        )
                    }
                }
            }

            // Optional stats telemetry pill (respects Settings -> Show stats bar)
            AnimatedVisibility(
                visible = showStatsBar && hasCutout && lastProcessingMs > 0L,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.88f),
                    modifier = Modifier.padding(top = 6.dp)
                ) {
                    Text(
                        text = stringResource(
                            R.string.stats_segment_cutout,
                            lastProcessingMs,
                            coveragePct
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            // First-run / zero-stroke instruction pill (tucked below top bar so subject stays clear)
            AnimatedVisibility(
                visible = strokeCount == 0 && !isSegmenting,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.94f),
                    tonalElevation = 4.dp,
                    modifier = Modifier.padding(top = 10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.TouchApp,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = stringResource(R.string.segment_hint_tap_or_draw),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }
        }

        // Compact processing pill while MagicTouch evaluates strokes
        AnimatedVisibility(
            visible = isSegmenting,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
                tonalElevation = 6.dp
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.5.dp
                    )
                    Text(
                        text = stringResource(R.string.segment_processing),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

        // Bottom Floating Cutout Control Dock
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.95f),
            tonalElevation = 6.dp,
            shadowElevation = 6.dp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 14.dp, start = 12.dp, end = 12.dp)
                .widthIn(max = 480.dp)
                .fillMaxWidth()
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                // Row 1: Add / Erase brush toggle chips + Undo / Clear / Share
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    FilterChip(
                        selected = brushMode == SegmentBrushMode.ADD,
                        onClick = { onSelectBrushMode(SegmentBrushMode.ADD) },
                        label = {
                            Text(
                                text = stringResource(R.string.segment_brush_add),
                                maxLines = 1
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        modifier = Modifier
                            .height(44.dp)
                            .testTag("segment_brush_add_chip")
                    )

                    FilterChip(
                        selected = brushMode == SegmentBrushMode.ERASE,
                        onClick = { onSelectBrushMode(SegmentBrushMode.ERASE) },
                        label = {
                            Text(
                                text = stringResource(R.string.segment_brush_erase),
                                maxLines = 1
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.Remove,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.errorContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onErrorContainer,
                            selectedLeadingIconColor = MaterialTheme.colorScheme.onErrorContainer
                        ),
                        modifier = Modifier
                            .height(44.dp)
                            .testTag("segment_brush_erase_chip")
                    )

                    Spacer(modifier = Modifier.weight(1f))

                    FilledTonalIconButton(
                        onClick = { onUndoStroke(glowColorArgb) },
                        enabled = strokeCount > 0 && !isSegmenting,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("segment_undo_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Undo,
                            contentDescription = stringResource(R.string.action_undo_stroke)
                        )
                    }

                    FilledTonalIconButton(
                        onClick = onClearStrokes,
                        enabled = strokeCount > 0 && !isSegmenting,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("segment_clear_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteSweep,
                            contentDescription = stringResource(R.string.action_clear_strokes)
                        )
                    }

                    FilledTonalIconButton(
                        onClick = onShareCutout,
                        enabled = hasCutout && !isSegmenting,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("segment_share_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Share,
                            contentDescription = stringResource(R.string.action_share_cutout)
                        )
                    }
                }

                // Row 2: Primary Export Actions for copying PNG to Clipboard and saving PNG to Downloads
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    FilledTonalButton(
                        onClick = onCopyCutout,
                        enabled = hasCutout && !isSegmenting,
                        contentPadding = PaddingValues(horizontal = 14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("segment_copy_cutout_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.action_copy_cutout),
                            maxLines = 1
                        )
                    }

                    Button(
                        onClick = onSaveCutoutPng,
                        enabled = hasCutout && !isSegmenting,
                        contentPadding = PaddingValues(horizontal = 14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("segment_save_cutout_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.action_save_cutout_png),
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}
