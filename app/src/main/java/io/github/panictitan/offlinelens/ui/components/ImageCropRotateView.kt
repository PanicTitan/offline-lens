package io.github.panictitan.offlinelens.ui.components

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateLeft
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.panictitan.offlinelens.R
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

private enum class CropDragTarget {
    NONE,
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_RIGHT,
    BOTTOM_LEFT,
    MOVE_BOX
}

/**
 * Interactive Crop & Rotate Editor for Image Mode.
 * Supports smooth 90-degree rotations, 4-corner draggable crop box with rule-of-thirds grid,
 * and center-box panning before applying directly to the Lens Detect / Translate pipeline.
 */
@Composable
fun ImageCropRotateView(
    sourceBitmap: Bitmap,
    onApplyCropRotate: (Bitmap) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    var rotationDegrees by remember(sourceBitmap) { mutableIntStateOf(0) }
    var cropLeft by remember(sourceBitmap) { mutableFloatStateOf(0.05f) }
    var cropTop by remember(sourceBitmap) { mutableFloatStateOf(0.05f) }
    var cropRight by remember(sourceBitmap) { mutableFloatStateOf(0.95f) }
    var cropBottom by remember(sourceBitmap) { mutableFloatStateOf(0.95f) }

    val rotatedBitmap = remember(sourceBitmap, rotationDegrees) {
        if (sourceBitmap.isRecycled || rotationDegrees == 0) {
            sourceBitmap
        } else {
            rotateBitmapBy(sourceBitmap, rotationDegrees)
        }
    }

    DisposableEffect(rotatedBitmap, sourceBitmap) {
        onDispose {
            if (rotatedBitmap !== sourceBitmap && !rotatedBitmap.isRecycled) {
                rotatedBitmap.recycle()
            }
        }
    }

    if (rotatedBitmap.isRecycled) {
        Box(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLowest))
        return
    }

    val imageBitmap = remember(rotatedBitmap) { rotatedBitmap.asImageBitmap() }
    val handleColor = MaterialTheme.colorScheme.primary
    val borderColor = Color.White

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .testTag("image_crop_rotate_view")
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 72.dp, bottom = 104.dp, start = 16.dp, end = 16.dp)
        ) {
            val density = LocalDensity.current
            val viewW = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
            val viewH = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
            val imgW = rotatedBitmap.width.toFloat().coerceAtLeast(1f)
            val imgH = rotatedBitmap.height.toFloat().coerceAtLeast(1f)
            val fitScale = min(viewW / imgW, viewH / imgH)
            val drawnW = imgW * fitScale
            val drawnH = imgH * fitScale
            val offsetX = (viewW - drawnW) * 0.5f
            val offsetY = (viewH - drawnH) * 0.5f
            val hitRadiusPx = with(density) { 42.dp.toPx() }
            val minFrac = 0.12f

            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(rotatedBitmap, drawnW, drawnH, offsetX, offsetY) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val lx = offsetX + cropLeft * drawnW
                            val rx = offsetX + cropRight * drawnW
                            val ty = offsetY + cropTop * drawnH
                            val by = offsetY + cropBottom * drawnH

                            val target = when {
                                hypot(down.position.x - lx, down.position.y - ty) <= hitRadiusPx -> CropDragTarget.TOP_LEFT
                                hypot(down.position.x - rx, down.position.y - ty) <= hitRadiusPx -> CropDragTarget.TOP_RIGHT
                                hypot(down.position.x - rx, down.position.y - by) <= hitRadiusPx -> CropDragTarget.BOTTOM_RIGHT
                                hypot(down.position.x - lx, down.position.y - by) <= hitRadiusPx -> CropDragTarget.BOTTOM_LEFT
                                down.position.x in lx..rx && down.position.y in ty..by -> CropDragTarget.MOVE_BOX
                                else -> CropDragTarget.NONE
                            }
                            if (target == CropDragTarget.NONE) return@awaitEachGesture
                            down.consume()

                            var prevPos = down.position
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    break
                                }
                                change.consume()
                                val dx = (change.position.x - prevPos.x) / drawnW
                                val dy = (change.position.y - prevPos.y) / drawnH
                                prevPos = change.position

                                when (target) {
                                    CropDragTarget.TOP_LEFT -> {
                                        cropLeft = (cropLeft + dx).coerceIn(0f, cropRight - minFrac)
                                        cropTop = (cropTop + dy).coerceIn(0f, cropBottom - minFrac)
                                    }
                                    CropDragTarget.TOP_RIGHT -> {
                                        cropRight = (cropRight + dx).coerceIn(cropLeft + minFrac, 1f)
                                        cropTop = (cropTop + dy).coerceIn(0f, cropBottom - minFrac)
                                    }
                                    CropDragTarget.BOTTOM_RIGHT -> {
                                        cropRight = (cropRight + dx).coerceIn(cropLeft + minFrac, 1f)
                                        cropBottom = (cropBottom + dy).coerceIn(cropTop + minFrac, 1f)
                                    }
                                    CropDragTarget.BOTTOM_LEFT -> {
                                        cropLeft = (cropLeft + dx).coerceIn(0f, cropRight - minFrac)
                                        cropBottom = (cropBottom + dy).coerceIn(cropTop + minFrac, 1f)
                                    }
                                    CropDragTarget.MOVE_BOX -> {
                                        val w = cropRight - cropLeft
                                        val h = cropBottom - cropTop
                                        val nl = (cropLeft + dx).coerceIn(0f, 1f - w)
                                        val nt = (cropTop + dy).coerceIn(0f, 1f - h)
                                        cropLeft = nl
                                        cropRight = nl + w
                                        cropTop = nt
                                        cropBottom = nt + h
                                    }
                                    CropDragTarget.NONE -> Unit
                                }
                            }
                        }
                    }
            ) {
                if (rotatedBitmap.isRecycled) return@Canvas
                drawImage(
                    image = imageBitmap,
                    dstOffset = IntOffset(offsetX.roundToInt(), offsetY.roundToInt()),
                    dstSize = IntSize(drawnW.roundToInt().coerceAtLeast(1), drawnH.roundToInt().coerceAtLeast(1))
                )

                val cl = offsetX + cropLeft * drawnW
                val ct = offsetY + cropTop * drawnH
                val cr = offsetX + cropRight * drawnW
                val cb = offsetY + cropBottom * drawnH
                val cw = (cr - cl).coerceAtLeast(1f)
                val ch = (cb - ct).coerceAtLeast(1f)

                // Darkened scrim outside the crop box
                val scrim = Color.Black.copy(alpha = 0.56f)
                drawRect(scrim, topLeft = Offset(offsetX, offsetY), size = Size(drawnW, (ct - offsetY).coerceAtLeast(0f)))
                drawRect(scrim, topLeft = Offset(offsetX, cb), size = Size(drawnW, (offsetY + drawnH - cb).coerceAtLeast(0f)))
                drawRect(scrim, topLeft = Offset(offsetX, ct), size = Size((cl - offsetX).coerceAtLeast(0f), ch))
                drawRect(scrim, topLeft = Offset(cr, ct), size = Size((offsetX + drawnW - cr).coerceAtLeast(0f), ch))

                // Rule-of-thirds grid inside crop rectangle
                val gridColor = Color.White.copy(alpha = 0.35f)
                for (i in 1..2) {
                    val gx = cl + cw * (i / 3f)
                    val gy = ct + ch * (i / 3f)
                    drawLine(gridColor, Offset(gx, ct), Offset(gx, cb), strokeWidth = 1.dp.toPx())
                    drawLine(gridColor, Offset(cl, gy), Offset(cr, gy), strokeWidth = 1.dp.toPx())
                }

                // Crisp crop outline
                drawRect(
                    color = borderColor,
                    topLeft = Offset(cl, ct),
                    size = Size(cw, ch),
                    style = Stroke(width = 1.8.dp.toPx())
                )

                // Bold corner L-brackets
                val arm = 20.dp.toPx().coerceAtMost(min(cw, ch) * 0.35f)
                val stroke = 4.dp.toPx()
                // Top-Left
                drawLine(handleColor, Offset(cl, ct), Offset(cl + arm, ct), strokeWidth = stroke)
                drawLine(handleColor, Offset(cl, ct), Offset(cl, ct + arm), strokeWidth = stroke)
                // Top-Right
                drawLine(handleColor, Offset(cr - arm, ct), Offset(cr, ct), strokeWidth = stroke)
                drawLine(handleColor, Offset(cr, ct), Offset(cr, ct + arm), strokeWidth = stroke)
                // Bottom-Right
                drawLine(handleColor, Offset(cr - arm, cb), Offset(cr, cb), strokeWidth = stroke)
                drawLine(handleColor, Offset(cr, cb - arm), Offset(cr, cb), strokeWidth = stroke)
                // Bottom-Left
                drawLine(handleColor, Offset(cl, cb), Offset(cl + arm, cb), strokeWidth = stroke)
                drawLine(handleColor, Offset(cl, cb - arm), Offset(cl, cb), strokeWidth = stroke)
            }
        }

        // Bottom Crop & Rotate Control Bar
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
            tonalElevation = 6.dp,
            shadowElevation = 6.dp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 16.dp, start = 14.dp, end = 14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
            ) {
                FilledTonalIconButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("crop_cancel_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.action_cancel)
                    )
                }
                FilledTonalIconButton(
                    onClick = {
                        rotationDegrees = (rotationDegrees + 270) % 360
                        cropLeft = 0.05f; cropTop = 0.05f; cropRight = 0.95f; cropBottom = 0.95f
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("crop_rotate_left_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.RotateLeft,
                        contentDescription = stringResource(R.string.action_rotate_left)
                    )
                }
                FilledTonalIconButton(
                    onClick = {
                        rotationDegrees = (rotationDegrees + 90) % 360
                        cropLeft = 0.05f; cropTop = 0.05f; cropRight = 0.95f; cropBottom = 0.95f
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("crop_rotate_right_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.RotateRight,
                        contentDescription = stringResource(R.string.action_rotate_right)
                    )
                }
                FilledTonalIconButton(
                    onClick = {
                        rotationDegrees = 0
                        cropLeft = 0.0f; cropTop = 0.0f; cropRight = 1.0f; cropBottom = 1.0f
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("crop_reset_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.action_reset_crop)
                    )
                }
                Button(
                    onClick = {
                        val cropped = cropBitmapNormalized(
                            source = rotatedBitmap,
                            left = cropLeft,
                            top = cropTop,
                            right = cropRight,
                            bottom = cropBottom
                        )
                        onApplyCropRotate(cropped)
                    },
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("crop_apply_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = stringResource(R.string.action_apply_crop), maxLines = 1)
                }
            }
        }
    }
}

private fun rotateBitmapBy(source: Bitmap, degrees: Int): Bitmap {
    if (degrees % 360 == 0 || source.isRecycled) return source
    val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
    return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
}

private fun cropBitmapNormalized(
    source: Bitmap,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float
): Bitmap {
    val w = source.width
    val h = source.height
    val x = (left * w).roundToInt().coerceIn(0, (w - 1).coerceAtLeast(0))
    val y = (top * h).roundToInt().coerceIn(0, (h - 1).coerceAtLeast(0))
    val cw = ((right - left) * w).roundToInt().coerceIn(16.coerceAtMost(w - x), (w - x).coerceAtLeast(1))
    val ch = ((bottom - top) * h).roundToInt().coerceIn(16.coerceAtMost(h - y), (h - y).coerceAtLeast(1))
    return Bitmap.createBitmap(source, x, y, cw, ch)
}
