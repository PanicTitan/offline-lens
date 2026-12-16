package io.github.panictitan.offlinelens.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.HideSource
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.panictitan.offlinelens.R
import io.github.panictitan.offlinelens.domain.model.DetectedTextLine
import io.github.panictitan.offlinelens.domain.model.RedactionStyle
import io.github.panictitan.offlinelens.ui.AppLocaleHelper
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Dedicated Privacy Redact Studio Screen.
 *
 * Features:
 * - Auto-flags sensitive text using instant offline regex + optional MediaPipe Decision Maker AI
 * - Live irreversible preview in Blur, Black Bar, or Pixelate style
 * - Tap any OCR text box on the photo to add or remove redaction manually
 * - Pinch-to-zoom, pan, double-tap reset, and full-res Copy PNG / Save PNG / Share export
 */
@Composable
fun ImageRedactView(
    sourceBitmap: Bitmap,
    redactedPreviewBitmap: Bitmap?,
    detectedLines: List<DetectedTextLine>,
    redactedLineIds: Set<Int>,
    redactionStyle: RedactionStyle,
    isScanningPii: Boolean,
    isDecisionMakerReady: Boolean,
    showStatsBar: Boolean,
    lastProcessingMs: Long,
    onToggleLineRedaction: (Int) -> Unit,
    onSelectRedactionStyle: (RedactionStyle) -> Unit,
    onAutoDetectPii: () -> Unit,
    onClearRedactions: () -> Unit,
    onOpenDecisionMakerSettings: () -> Unit,
    onCopyRedactedPng: () -> Unit,
    onSaveRedactedPng: () -> Unit,
    onShareRedactedPng: () -> Unit,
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

    val displayBitmap = remember(sourceBitmap, redactedPreviewBitmap) {
        redactedPreviewBitmap?.takeIf { !it.isRecycled } ?: sourceBitmap
    }
    val displayImageBitmap = remember(displayBitmap) { displayBitmap.asImageBitmap() }

    var zoomScale by remember(sourceBitmap) { mutableFloatStateOf(1f) }
    var panOffset by remember(sourceBitmap) { mutableStateOf(Offset.Zero) }

    val activeBorderColor = MaterialTheme.colorScheme.primary
    val unredactedHaloColor = Color.Black.copy(alpha = 0.32f)
    val unredactedInnerColor = Color.White.copy(alpha = 0.68f)
    val redactedCount = redactedLineIds.size

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .testTag("image_redact_view")
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
        ) {
            val density = LocalDensity.current
            val viewW = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
            val viewH = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
            val imgW = sourceBitmap.width.toFloat().coerceAtLeast(1f)
            val imgH = sourceBitmap.height.toFloat().coerceAtLeast(1f)
            val statusTopPx = WindowInsets.statusBars.getTop(density).toFloat()
            val topSafePx = statusTopPx + with(density) {
                (if (showStatsBar && lastProcessingMs > 0L) 104.dp else 74.dp).toPx()
            }
            val bottomSafePx = with(density) {
                (if (!isDecisionMakerReady) 226.dp else 184.dp).toPx()
            }
            val frame = ViewportTransformMath.computeSafeFrame(
                viewWidthPx = viewW,
                viewHeightPx = viewH,
                imageWidthPx = imgW,
                imageHeightPx = imgH,
                topSafeInsetPx = topSafePx,
                bottomSafeInsetPx = bottomSafePx
            )
            val latestFrame by rememberUpdatedState(frame)
            val fitScale = frame.fitScale
            val drawnW = frame.drawnWidthPx
            val drawnH = frame.drawnHeightPx
            val offsetX = frame.offsetX
            val offsetY = frame.offsetY

            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(sourceBitmap, viewW, viewH) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val newScale = ViewportTransformMath.clampZoom(zoomScale * zoom)
                            zoomScale = newScale
                            panOffset = ViewportTransformMath.clampPan(
                                rawPanX = panOffset.x + pan.x,
                                rawPanY = panOffset.y + pan.y,
                                viewWidthPx = viewW,
                                viewHeightPx = viewH,
                                frame = latestFrame,
                                zoomScale = newScale
                            )
                        }
                    }
                    .pointerInput(detectedLines, sourceBitmap, zoomScale, panOffset, frame) {
                        detectTapGestures(
                            onDoubleTap = {
                                zoomScale = 1f
                                panOffset = Offset.Zero
                            },
                            onTap = { tap ->
                                val imagePt = ViewportTransformMath.screenToImage(
                                    screenX = tap.x,
                                    screenY = tap.y,
                                    viewWidthPx = viewW,
                                    viewHeightPx = viewH,
                                    frame = frame,
                                    zoomScale = zoomScale,
                                    panX = panOffset.x,
                                    panY = panOffset.y
                                )
                                val hitPad = 14f / fitScale
                                val hit = detectedLines.firstOrNull { line ->
                                    val r = line.boundingBox
                                    imagePt.x >= r.left - hitPad &&
                                        imagePt.x <= r.right + hitPad &&
                                        imagePt.y >= r.top - hitPad &&
                                        imagePt.y <= r.bottom + hitPad
                                }
                                if (hit != null) {
                                    onToggleLineRedaction(hit.trackingId)
                                }
                            }
                        )
                    }
                    .graphicsLayer {
                        scaleX = zoomScale
                        scaleY = zoomScale
                        translationX = panOffset.x
                        translationY = panOffset.y
                    }
            ) {
                if (displayBitmap.isRecycled) return@Canvas
                val dstOffset = IntOffset(offsetX.roundToInt(), offsetY.roundToInt())
                val dstSize = IntSize(
                    drawnW.roundToInt().coerceAtLeast(1),
                    drawnH.roundToInt().coerceAtLeast(1)
                )
                drawImage(
                    image = displayImageBitmap,
                    dstOffset = dstOffset,
                    dstSize = dstSize
                )

                val padPx = 3.5.dp.toPx() / zoomScale
                val dashPx = 6.dp.toPx() / zoomScale
                val dashedStroke = Stroke(
                    width = 1.4.dp.toPx() / zoomScale,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(dashPx, dashPx * 0.7f), 0f)
                )

                for (line in detectedLines) {
                    val isRedacted = line.trackingId in redactedLineIds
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

                    if (isRedacted) {
                        drawPath(
                            path = path,
                            color = activeBorderColor.copy(alpha = 0.88f),
                            style = Stroke(width = 2.dp.toPx() / zoomScale)
                        )
                    } else {
                        drawPath(
                            path = path,
                            color = unredactedHaloColor,
                            style = Stroke(width = 2.2.dp.toPx() / zoomScale)
                        )
                        drawPath(
                            path = path,
                            color = unredactedInnerColor,
                            style = dashedStroke
                        )
                    }
                }
            }
        }

        // Floating Top Bar (Back, Privacy Redact Title, Reset Zoom, Settings)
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
                        .testTag("redact_back_button")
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
                            imageVector = Icons.Filled.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.stage_redact),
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
                                .testTag("redact_reset_zoom_button")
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
                            .testTag("redact_open_settings_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = stringResource(R.string.action_open_model_manager)
                        )
                    }
                }
            }

            // Optional stats pill
            AnimatedVisibility(
                visible = showStatsBar && lastProcessingMs > 0L,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.88f),
                    modifier = Modifier.padding(top = 6.dp)
                ) {
                    val engineTag = if (isDecisionMakerReady) {
                        stringResource(R.string.redact_engine_hybrid)
                    } else {
                        stringResource(R.string.redact_engine_regex)
                    }
                    Text(
                        text = "$lastProcessingMs ms • $engineTag • ${
                            if (redactedCount == 1) stringResource(R.string.redact_count_one)
                            else stringResource(R.string.redact_count_many, redactedCount)
                        }",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            // Gentle guidance pill when nothing is redacted yet
            AnimatedVisibility(
                visible = redactedCount == 0 && !isScanningPii && detectedLines.isNotEmpty(),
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
                            imageVector = Icons.Filled.PrivacyTip,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = stringResource(R.string.redact_hint_tap_lines),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }
        }

        // Scanning indicator while Decision Maker AI evaluates semantic PII
        AnimatedVisibility(
            visible = isScanningPii,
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
                        text = stringResource(R.string.redact_scanning_pii),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

        // Bottom Floating Redact Studio Dock
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 14.dp, start = 12.dp, end = 12.dp)
                .widthIn(max = 480.dp)
                .fillMaxWidth()
        ) {
            // Optional inline AI upgrade pill when only regex is active
            if (!isDecisionMakerReady) {
                Surface(
                    onClick = onOpenDecisionMakerSettings,
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.95f),
                    tonalElevation = 4.dp,
                    modifier = Modifier.testTag("redact_enable_ai_pii_pill")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoFixHigh,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = stringResource(R.string.redact_enable_ai_prompt),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.95f),
                tonalElevation = 6.dp,
                shadowElevation = 6.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    // Row 1: Redaction Style chips (Blur / Black Bar / Pixelate)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        RedactionStyle.entries.forEach { style ->
                            val icon = when (style) {
                                RedactionStyle.BLUR -> Icons.Filled.BlurOn
                                RedactionStyle.BLACK_BAR -> Icons.Filled.HideSource
                                RedactionStyle.PIXELATE -> Icons.Filled.GridOn
                            }
                            FilterChip(
                                selected = style == redactionStyle,
                                onClick = { onSelectRedactionStyle(style) },
                                label = {
                                    Text(
                                        text = stringResource(AppLocaleHelper.redactionStyleLabelRes(style)),
                                        maxLines = 1
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .testTag("redact_style_chip_${style.name.lowercase()}")
                            )
                        }
                    }

                    // Row 2: Redacted count + Auto-Detect + Clear + Share
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (redactedCount == 1) {
                                stringResource(R.string.redact_count_one)
                            } else {
                                stringResource(R.string.redact_count_many, redactedCount)
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 6.dp)
                        )

                        FilledTonalIconButton(
                            onClick = onAutoDetectPii,
                            enabled = detectedLines.isNotEmpty() && !isScanningPii,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("redact_auto_detect_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.AutoFixHigh,
                                contentDescription = stringResource(R.string.action_redact_auto_detect)
                            )
                        }

                        FilledTonalIconButton(
                            onClick = onClearRedactions,
                            enabled = redactedCount > 0 && !isScanningPii,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("redact_clear_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteSweep,
                                contentDescription = stringResource(R.string.action_redact_clear)
                            )
                        }

                        FilledTonalIconButton(
                            onClick = onShareRedactedPng,
                            enabled = !isScanningPii,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("redact_share_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Share,
                                contentDescription = stringResource(R.string.action_share_redacted)
                            )
                        }
                    }

                    // Row 3: Primary Export Actions (Copy PNG + Save PNG)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        FilledTonalButton(
                            onClick = onCopyRedactedPng,
                            enabled = !isScanningPii,
                            contentPadding = PaddingValues(horizontal = 14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("redact_copy_png_button")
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
                            onClick = onSaveRedactedPng,
                            enabled = !isScanningPii,
                            contentPadding = PaddingValues(horizontal = 14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("redact_save_png_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Download,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.action_save_image),
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}
