package io.github.panictitan.offlinelens.vision.smart

import io.github.panictitan.offlinelens.domain.model.SmartActionType
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Pure geometric bounding rectangle (framework-independent so placement math is 100% JVM-testable).
 */
data class BoxBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f

    fun expanded(pad: Float): BoxBounds = BoxBounds(
        left = left - pad,
        top = top - pad,
        right = right + pad,
        bottom = bottom + pad
    )

    fun intersectionArea(other: BoxBounds): Float {
        val overlapW = min(right, other.right) - max(left, other.left)
        val overlapH = min(bottom, other.bottom) - max(top, other.top)
        return if (overlapW > 0f && overlapH > 0f) overlapW * overlapH else 0f
    }
}

data class ClusterAnchorInput(
    val type: SmartActionType,
    val anchorCenterX: Float,
    val anchorCenterY: Float
)

data class PlacedSmartIcon(
    val type: SmartActionType,
    val leftPx: Float,
    val topPx: Float,
    val usedEdgeFallback: Boolean
)

/**
 * Deterministic collision-avoiding layout solver for Smart Action Floating Icons.
 *
 * Strategy:
 * 1. Respects top HUD and bottom dock safe insets so floating icons never collide with controls.
 * 2. Treats every OCR line box (padded) and QR code box (padded) as strict obstacles.
 * 3. Samples candidate slots across open letterbox bands, left/right margin rails, anchor perimeter
 *    offsets, and a coarse open-space viewport grid.
 * 4. Strictly prefers ZERO-overlap slots closest to each entity's source location while enforcing
 *    minimum icon-to-icon spacing.
 * 5. If wall-to-wall text leaves no zero-overlap whitespace anywhere, falls back cleanly to a tidy
 *    vertical rail tucked along whichever side edge has less obstacle overlap.
 */
object SmartIconPlacementSolver {

    fun solvePlacements(
        viewportWidthPx: Float,
        viewportHeightPx: Float,
        imageBoundsPx: BoxBounds,
        topSafeInsetPx: Float,
        bottomSafeInsetPx: Float,
        edgeMarginPx: Float,
        iconSizePx: Float,
        minSpacingPx: Float,
        obstacleRectsPx: List<BoxBounds>,
        anchors: List<ClusterAnchorInput>
    ): List<PlacedSmartIcon> {
        if (anchors.isEmpty() || viewportWidthPx <= iconSizePx || viewportHeightPx <= iconSizePx) {
            return emptyList()
        }

        val minX = edgeMarginPx
        val maxX = (viewportWidthPx - edgeMarginPx - iconSizePx).coerceAtLeast(minX)
        val minY = topSafeInsetPx
        val maxY = (viewportHeightPx - bottomSafeInsetPx - iconSizePx).coerceAtLeast(minY)
        if (maxY < minY) return emptyList()

        val candidates = buildCandidateSlots(
            minX = minX,
            maxX = maxX,
            minY = minY,
            maxY = maxY,
            imageBounds = imageBoundsPx,
            iconSize = iconSizePx,
            minSpacing = minSpacingPx,
            anchors = anchors
        )

        val placedBoxes = mutableListOf<BoxBounds>()
        val results = mutableListOf<PlacedSmartIcon>()
        val spacingRadius = iconSizePx + minSpacingPx

        // Determine clearest fallback rail side (right edge preferred on ties for right-thumb reach)
        val rightEdgeBox = BoxBounds(maxX, minY, maxX + iconSizePx, maxY + iconSizePx)
        val leftEdgeBox = BoxBounds(minX, minY, minX + iconSizePx, maxY + iconSizePx)
        val rightEdgeOverlap = obstacleRectsPx.sumOf { it.intersectionArea(rightEdgeBox).toDouble() }
        val leftEdgeOverlap = obstacleRectsPx.sumOf { it.intersectionArea(leftEdgeBox).toDouble() }
        val fallbackRailX = if (leftEdgeOverlap + 1.0 < rightEdgeOverlap * 0.85) minX else maxX
        var fallbackRailIndex = 0

        for (anchor in anchors) {
            var bestZeroOverlapSlot: Pair<Float, Float>? = null
            var bestZeroScore = Float.MAX_VALUE

            for ((cx, cy) in candidates) {
                val box = BoxBounds(cx, cy, cx + iconSizePx, cy + iconSizePx)
                val collidesPlaced = placedBoxes.any { existing ->
                    box.expanded(minSpacingPx * 0.5f).intersectionArea(existing.expanded(minSpacingPx * 0.5f)) > 0f
                }
                if (collidesPlaced) continue

                val overlapArea = totalOverlapArea(box, obstacleRectsPx)
                if (overlapArea <= 0.5f) {
                    val dist = hypot(
                        (box.centerX - anchor.anchorCenterX).toDouble(),
                        (box.centerY - anchor.anchorCenterY).toDouble()
                    ).toFloat()
                    // Slight preference for neat outer margins & letterbox bands so icons look poised
                    val inLetterbox = box.bottom <= imageBoundsPx.top + 2f || box.top >= imageBoundsPx.bottom - 2f
                    val nearSideEdge = cx <= minX + 6f || cx >= maxX - 6f
                    val neatnessBonus = when {
                        inLetterbox -> -28f
                        nearSideEdge -> -16f
                        else -> 0f
                    }
                    val score = dist + neatnessBonus
                    if (score < bestZeroScore) {
                        bestZeroScore = score
                        bestZeroOverlapSlot = cx to cy
                    }
                }
            }

            if (bestZeroOverlapSlot != null) {
                val (px, py) = bestZeroOverlapSlot
                placedBoxes.add(BoxBounds(px, py, px + iconSizePx, py + iconSizePx))
                results.add(
                    PlacedSmartIcon(
                        type = anchor.type,
                        leftPx = px,
                        topPx = py,
                        usedEdgeFallback = false
                    )
                )
            } else {
                // Wall-to-wall text fallback: stack neatly on the clearest vertical side rail
                val preferredY = (maxY - fallbackRailIndex * spacingRadius).coerceIn(minY, maxY)
                var chosenY = preferredY
                var step = 0
                while (step < 12) {
                    val testY = if (step % 2 == 0) {
                        (preferredY - (step / 2) * spacingRadius).coerceIn(minY, maxY)
                    } else {
                        (preferredY + ((step + 1) / 2) * spacingRadius).coerceIn(minY, maxY)
                    }
                    val testBox = BoxBounds(fallbackRailX, testY, fallbackRailX + iconSizePx, testY + iconSizePx)
                    val overlapsPlaced = placedBoxes.any { existing ->
                        testBox.expanded(minSpacingPx * 0.4f).intersectionArea(existing.expanded(minSpacingPx * 0.4f)) > 0f
                    }
                    if (!overlapsPlaced) {
                        chosenY = testY
                        break
                    }
                    step++
                }
                fallbackRailIndex++
                placedBoxes.add(BoxBounds(fallbackRailX, chosenY, fallbackRailX + iconSizePx, chosenY + iconSizePx))
                results.add(
                    PlacedSmartIcon(
                        type = anchor.type,
                        leftPx = fallbackRailX,
                        topPx = chosenY,
                        usedEdgeFallback = true
                    )
                )
            }
        }

        return results
    }

    private fun buildCandidateSlots(
        minX: Float,
        maxX: Float,
        minY: Float,
        maxY: Float,
        imageBounds: BoxBounds,
        iconSize: Float,
        minSpacing: Float,
        anchors: List<ClusterAnchorInput>
    ): List<Pair<Float, Float>> {
        val slots = ArrayList<Pair<Float, Float>>(96)
        val step = (iconSize + minSpacing).coerceAtLeast(iconSize)

        // 1. Open bottom letterbox band (between image bottom and bottom dock)
        val bottomBandTop = imageBounds.bottom + minSpacing * 0.5f
        if (bottomBandTop <= maxY) {
            val y = bottomBandTop.coerceIn(minY, maxY)
            var x = maxX
            while (x >= minX - 1f) {
                slots.add(x.coerceIn(minX, maxX) to y)
                x -= step
            }
        }

        // 2. Open top letterbox band (between top HUD and image top)
        val topBandMaxY = imageBounds.top - iconSize - minSpacing * 0.5f
        if (topBandMaxY >= minY) {
            val y = topBandMaxY.coerceIn(minY, maxY)
            var x = maxX
            while (x >= minX - 1f) {
                slots.add(x.coerceIn(minX, maxX) to y)
                x -= step
            }
        }

        // 3. Left & right margin rails along the safe viewport height
        var y = minY
        while (y <= maxY + 1f) {
            val cy = y.coerceIn(minY, maxY)
            slots.add(maxX to cy)
            slots.add(minX to cy)
            y += step
        }
        slots.add(maxX to maxY)
        slots.add(minX to maxY)

        // 4. Local perimeter offsets around each anchor (allows placing icon in nearby whitespace)
        val offsetDist = iconSize * 1.25f
        for (anchor in anchors) {
            val ax = anchor.anchorCenterX - iconSize * 0.5f
            val ay = anchor.anchorCenterY - iconSize * 0.5f
            val localOffsets = arrayOf(
                ax + offsetDist to ay,
                ax - offsetDist to ay,
                ax to ay - offsetDist,
                ax to ay + offsetDist,
                ax + offsetDist to ay - offsetDist * 0.7f,
                ax - offsetDist to ay - offsetDist * 0.7f,
                ax + offsetDist to ay + offsetDist * 0.7f,
                ax - offsetDist to ay + offsetDist * 0.7f
            )
            for ((lx, ly) in localOffsets) {
                if (lx in minX..maxX && ly in minY..maxY) {
                    slots.add(lx to ly)
                }
            }
        }

        // 5. Coarse interior open-space grid for photos with generous blank sky/wall/margin areas
        val cols = 5
        val rows = 6
        val dx = if (cols > 1) (maxX - minX) / (cols - 1) else 0f
        val dy = if (rows > 1) (maxY - minY) / (rows - 1) else 0f
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                slots.add((minX + c * dx) to (minY + r * dy))
            }
        }

        return slots
    }

    private fun totalOverlapArea(box: BoxBounds, obstacles: List<BoxBounds>): Float {
        var sum = 0f
        for (obs in obstacles) {
            sum += box.intersectionArea(obs)
        }
        return sum
    }
}
