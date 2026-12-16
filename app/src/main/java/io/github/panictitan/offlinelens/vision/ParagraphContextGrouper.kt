package io.github.panictitan.offlinelens.vision

import io.github.panictitan.offlinelens.domain.model.DetectedTextLine
import io.github.panictitan.offlinelens.domain.model.TextAlignment
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min

data class ParagraphGroup(
    val groupId: Int,
    val lines: List<DetectedTextLine>,
    val joinedText: String,
    val alignment: TextAlignment,
    val leftEdge: Float,
    val rightEdge: Float
)

/**
 * Spatial & linguistic paragraph grouper + proportional word-boundary line splitter.
 *
 * 1. Groups spatially connected OCR lines into logical paragraphs/utterances while respecting
 *    dialogue speaker turns (e.g., "Dad:", "Me:"), bullet lists, font-size changes, and column breaks.
 * 2. Detects each paragraph's natural horizontal alignment (LEFT / CENTER / RIGHT) and shared column bounds.
 * 3. After whole-paragraph translation, redistributes the coherent translated text back onto the
 *    original N lines proportionally on clean word (or CJK character) boundaries.
 */
object ParagraphContextGrouper {

    private val speakerPrefixRegex = Regex("""^[A-Za-zÀ-ÖØ-öø-ÿ0-9_'\- ]{1,20}:\s+\S""")
    private val listPrefixRegex = Regex("^([•\\-–\u2014*]|\\d{1,3}[.)])\\s+\\S")
    private val terminalPunctuationChars = setOf('.', '!', '?', '。', '！', '？', '…')

    /**
     * Groups [lines] into logical contextual paragraphs and populates alignment + column bounds.
     */
    fun groupLines(
        lines: List<DetectedTextLine>,
        frameWidth: Int
    ): List<ParagraphGroup> {
        if (lines.isEmpty()) return emptyList()

        // Sort into natural top-to-bottom, left-to-right reading order within similar vertical bands
        val sorted = lines.sortedWith { a, b ->
            val avgH = (a.boundingBox.height() + b.boundingBox.height()) * 0.5f
            val dy = a.boundingBox.centerY() - b.boundingBox.centerY()
            if (abs(dy) > avgH * 0.48f) {
                dy.compareTo(0f)
            } else {
                a.boundingBox.left.compareTo(b.boundingBox.left)
            }
        }

        // First cluster into spatial columns/stacks to know maximum line width in a local stack
        val rawGroups = mutableListOf<MutableList<DetectedTextLine>>()

        for (line in sorted) {
            var bestGroup: MutableList<DetectedTextLine>? = null
            var bestScore = Float.MAX_VALUE

            for (group in rawGroups) {
                val prev = group.last()
                if (shouldJoinIntoParagraph(prev, line, group)) {
                    val gap = abs(line.boundingBox.top - prev.boundingBox.bottom)
                    if (gap < bestScore) {
                        bestScore = gap
                        bestGroup = group
                    }
                }
            }

            if (bestGroup != null) {
                bestGroup.add(line)
            } else {
                rawGroups.add(mutableListOf(line))
            }
        }

        // Compute horizontal alignment and shared column bounds across groups
        val result = mutableListOf<ParagraphGroup>()
        for ((index, rawLines) in rawGroups.withIndex()) {
            val groupId = index + 1
            val alignment = inferGroupAlignment(rawLines, rawGroups, frameWidth)
            val leftEdge = rawLines.minOf { it.boundingBox.left }
            val rightEdge = computeColumnRightEdge(rawLines, rawGroups)

            val enrichedLines = rawLines.map { l ->
                l.copy(
                    paragraphGroupId = groupId,
                    alignment = alignment,
                    paragraphLeftEdge = leftEdge,
                    paragraphRightEdge = rightEdge
                )
            }
            val joined = joinLinesNaturally(enrichedLines)
            result.add(
                ParagraphGroup(
                    groupId = groupId,
                    lines = enrichedLines,
                    joinedText = joined,
                    alignment = alignment,
                    leftEdge = leftEdge,
                    rightEdge = rightEdge
                )
            )
        }
        return result
    }

    private fun shouldJoinIntoParagraph(
        prev: DetectedTextLine,
        curr: DetectedTextLine,
        currentGroup: List<DetectedTextLine>
    ): Boolean {
        val prevBox = prev.boundingBox
        val currBox = curr.boundingBox

        val prevH = prevBox.height().coerceAtLeast(1f)
        val currH = currBox.height().coerceAtLeast(1f)
        val avgH = (prevH + currH) * 0.5f

        // 1. Must have compatible font size / line height
        val heightRatio = min(prevH, currH) / max(prevH, currH)
        if (heightRatio < 0.62f) return false

        // 2. Must have similar baseline tilt angle (< 12 deg difference)
        val prevAngle = estimateAngleDeg(prev)
        val currAngle = estimateAngleDeg(curr)
        if (abs(prevAngle - currAngle) > 12f) return false

        // 3. Vertical proximity check (must be directly below prev, not side-by-side or far away)
        val verticalGap = currBox.top - prevBox.bottom
        val sameMlKitBlock = prev.blockIndex >= 0 && prev.blockIndex == curr.blockIndex
        val maxGapFactor = if (sameMlKitBlock) 1.35f else 1.05f
        if (verticalGap < -avgH * 0.35f || verticalGap > avgH * maxGapFactor) return false

        // Reject side-by-side lines on the same row
        val centerDy = currBox.centerY() - prevBox.centerY()
        if (centerDy < avgH * 0.55f) return false

        // 4. Horizontal overlap or shared left/center/right alignment
        val horizOverlap = min(prevBox.right, currBox.right) - max(prevBox.left, currBox.left)
        val leftDiff = abs(prevBox.left - currBox.left)
        val centerDiff = abs(prevBox.centerX() - currBox.centerX())
        val rightDiff = abs(prevBox.right - currBox.right)
        val horizontallyAligned = horizOverlap > avgH * 0.4f ||
            leftDiff <= avgH * 1.8f ||
            centerDiff <= avgH * 2.0f ||
            rightDiff <= avgH * 1.8f
        if (!horizontallyAligned) return false

        // 5. Linguistic utterance / dialogue / list boundaries
        val currTrimmed = curr.text.trim()
        val prevTrimmed = prev.text.trim()

        // Explicit speaker label ("Dad: ...", "Me: ...") or bullet item always starts a new utterance
        if (speakerPrefixRegex.containsMatchIn(currTrimmed)) return false
        if (listPrefixRegex.containsMatchIn(currTrimmed)) return false

        // If previous line ended a complete sentence AND was noticeably shorter than the group's
        // normal line width, it was a paragraph break rather than a line wrap
        val groupMaxW = currentGroup.maxOf { it.boundingBox.width() }
        val prevEndsSentence = prevTrimmed.lastOrNull() in terminalPunctuationChars
        if (prevEndsSentence && prevBox.width() < groupMaxW * 0.72f && currBox.width() > prevBox.width() * 1.15f) {
            return false
        }

        // If previous line ended a complete sentence AND vertical gap is noticeably larger than line spacing
        if (prevEndsSentence && verticalGap > avgH * 0.65f) {
            return false
        }

        return true
    }

    private fun inferGroupAlignment(
        groupLines: List<DetectedTextLine>,
        allGroups: List<List<DetectedTextLine>>,
        frameWidth: Int
    ): TextAlignment {
        val avgH = groupLines.map { it.boundingBox.height() }.average().toFloat().coerceAtLeast(12f)

        if (groupLines.size >= 2) {
            val lefts = groupLines.map { it.boundingBox.left }
            val centers = groupLines.map { it.boundingBox.centerX() }
            val rights = groupLines.map { it.boundingBox.right }

            val leftSpread = (lefts.maxOrNull() ?: 0f) - (lefts.minOrNull() ?: 0f)
            val centerSpread = (centers.maxOrNull() ?: 0f) - (centers.minOrNull() ?: 0f)
            val rightSpread = (rights.maxOrNull() ?: 0f) - (rights.minOrNull() ?: 0f)

            // Check if lines actually differ in width (otherwise alignment is ambiguous)
            val widths = groupLines.map { it.boundingBox.width() }
            val widthDiff = (widths.maxOrNull() ?: 0f) - (widths.minOrNull() ?: 0f)

            if (widthDiff > avgH * 0.7f) {
                return when {
                    leftSpread <= avgH * 0.65f && leftSpread <= centerSpread * 0.85f -> TextAlignment.LEFT
                    rightSpread <= avgH * 0.65f && rightSpread <= centerSpread * 0.85f -> TextAlignment.RIGHT
                    centerSpread <= avgH * 0.85f && centerSpread < leftSpread && centerSpread < rightSpread -> TextAlignment.CENTER
                    leftSpread <= centerSpread && leftSpread <= rightSpread -> TextAlignment.LEFT
                    rightSpread < leftSpread && rightSpread < centerSpread -> TextAlignment.RIGHT
                    else -> TextAlignment.CENTER
                }
            }
        }

        // Single-line (or uniform-width) block: check if it shares a left column edge with nearby groups
        val first = groupLines.first()
        val sharesLeftColumn = allGroups.any { other ->
            other !== groupLines && other.any { peer ->
                val vertDist = abs(peer.boundingBox.centerY() - first.boundingBox.centerY())
                vertDist < avgH * 8f && abs(peer.boundingBox.left - first.boundingBox.left) <= avgH * 0.8f
            }
        }
        if (sharesLeftColumn) return TextAlignment.LEFT

        val sharesRightColumn = allGroups.any { other ->
            other !== groupLines && other.any { peer ->
                val vertDist = abs(peer.boundingBox.centerY() - first.boundingBox.centerY())
                vertDist < avgH * 8f && abs(peer.boundingBox.right - first.boundingBox.right) <= avgH * 0.8f
            }
        }
        if (sharesRightColumn) return TextAlignment.RIGHT

        // Isolated single line near horizontal frame center -> centered sign/title
        if (frameWidth > 0) {
            val frameCenter = frameWidth * 0.5f
            val centerOffset = abs(first.boundingBox.centerX() - frameCenter)
            if (centerOffset <= frameWidth * 0.08f && first.boundingBox.left > frameWidth * 0.08f) {
                return TextAlignment.CENTER
            }
        }

        return TextAlignment.LEFT
    }

    /**
     * Computes a safe right margin for a paragraph by looking at the widest line in the paragraph
     * and any closely stacked sibling paragraphs sharing the same left column (e.g., meme dialogue).
     */
    private fun computeColumnRightEdge(
        groupLines: List<DetectedTextLine>,
        allGroups: List<List<DetectedTextLine>>
    ): Float {
        var maxRight = groupLines.maxOf { it.boundingBox.right }
        val groupLeft = groupLines.minOf { it.boundingBox.left }
        val avgH = groupLines.map { it.boundingBox.height() }.average().toFloat().coerceAtLeast(12f)
        val groupTop = groupLines.minOf { it.boundingBox.top }
        val groupBottom = groupLines.maxOf { it.boundingBox.bottom }

        for (other in allGroups) {
            if (other === groupLines) continue
            val otherLeft = other.minOf { it.boundingBox.left }
            val otherTop = other.minOf { it.boundingBox.top }
            val otherBottom = other.maxOf { it.boundingBox.bottom }
            val vertGap = max(0f, max(otherTop - groupBottom, groupTop - otherBottom))
            if (abs(otherLeft - groupLeft) <= avgH * 1.1f && vertGap <= avgH * 4.5f) {
                maxRight = max(maxRight, other.maxOf { it.boundingBox.right })
            }
        }
        return maxRight
    }

    private fun estimateAngleDeg(line: DetectedTextLine): Float {
        if (line.cornerPoints.size != 4) return 0f
        val p0 = line.cornerPoints[0]
        val p1 = line.cornerPoints[1]
        return Math.toDegrees(atan2((p1.y - p0.y).toDouble(), (p1.x - p0.x).toDouble())).toFloat()
    }

    private fun joinLinesNaturally(lines: List<DetectedTextLine>): String {
        if (lines.size == 1) return lines[0].text.trim()
        val sb = StringBuilder()
        for (i in lines.indices) {
            val part = lines[i].text.trim()
            if (part.isEmpty()) continue
            if (sb.isEmpty()) {
                sb.append(part)
            } else {
                val prevLast = sb.last()
                val currFirst = part.first()
                when {
                    // Dehyphenate wrapped English/Latin word breaks ("adopt-\ned")
                    prevLast == '-' && sb.length >= 2 && sb[sb.length - 2].isLetter() && currFirst.isLetter() -> {
                        sb.deleteCharAt(sb.length - 1)
                        sb.append(part)
                    }
                    // Space-less CJK/Japanese/Chinese joins directly
                    isCjkNoSpaceChar(prevLast) && isCjkNoSpaceChar(currFirst) -> {
                        sb.append(part)
                    }
                    else -> {
                        sb.append(' ')
                        sb.append(part)
                    }
                }
            }
        }
        return sb.toString().trim()
    }

    /**
     * Splits a contextually translated paragraph [translatedFull] cleanly back across its
     * [originalLines] proportionally to each original line's character share and visual width,
     * preserving natural word boundaries (or character boundaries for space-less CJK scripts).
     */
    fun splitTranslationAcrossLines(
        translatedFull: String,
        originalLines: List<DetectedTextLine>
    ): List<String> {
        val clean = translatedFull.trim().replace(Regex("\\s+"), " ")
        val n = originalLines.size
        if (n <= 1) return listOf(clean)
        if (clean.isBlank()) return List(n) { "" }

        // Compute normalized proportional target share for each original line
        val charWeights = originalLines.map { it.text.trim().length.coerceAtLeast(1).toFloat() }
        val widthWeights = originalLines.map { it.boundingBox.width().coerceAtLeast(10f) }
        val totalChars = charWeights.sum().coerceAtLeast(1f)
        val totalWidths = widthWeights.sum().coerceAtLeast(1f)

        val rawShares = List(n) { i ->
            val blended = 0.62f * (charWeights[i] / totalChars) + 0.38f * (widthWeights[i] / totalWidths)
            blended.coerceAtLeast(0.08f)
        }
        val shareSum = rawShares.sum().coerceAtLeast(1f)
        val targetShares = rawShares.map { it / shareSum }

        // Tokenize: space-separated words for spaced languages, or character chunks for space-less CJK
        val hasSpaces = clean.contains(' ')
        val tokens: List<String> = if (hasSpaces) {
            clean.split(' ').filter { it.isNotEmpty() }
        } else {
            clean.map { it.toString() }
        }
        val joiner = if (hasSpaces) " " else ""

        if (tokens.size <= n) {
            // Fewer tokens than lines: distribute 1 token per line from top, remaining empty
            return List(n) { idx -> tokens.getOrElse(idx) { "" } }
        }

        // Dynamic programming to find the optimal N-1 split boundaries minimizing deviation from targetShares
        val m = tokens.size
        // Prefix character length (including joiner spaces)
        val prefixLen = IntArray(m + 1)
        for (i in 0 until m) {
            prefixLen[i + 1] = prefixLen[i] + tokens[i].length + if (i > 0 && hasSpaces) 1 else 0
        }
        val totalTransLen = prefixLen[m].coerceAtLeast(1).toFloat()

        // dp[k][j] = min cost of splitting first j tokens into k lines
        val inf = 1e9f
        val dp = Array(n + 1) { FloatArray(m + 1) { inf } }
        val prevSplit = Array(n + 1) { IntArray(m + 1) { -1 } }
        dp[0][0] = 0f

        for (k in 1..n) {
            val targetLen = targetShares[k - 1] * totalTransLen
            val minJ = k
            val maxJ = m - (n - k)
            for (j in minJ..maxJ) {
                val minPrev = k - 1
                val maxPrev = j - 1
                for (p in minPrev..maxPrev) {
                    if (dp[k - 1][p] >= inf) continue
                    val segLen = (prefixLen[j] - prefixLen[p] - if (p > 0 && hasSpaces) 1 else 0).toFloat()
                    val diff = (segLen - targetLen) / totalTransLen
                    var cost = diff * diff

                    // Slight bonus for breaking right after comma/colon/semicolon/dash
                    if (k < n && j > 0) {
                        val endChar = tokens[j - 1].lastOrNull()
                        if (endChar == ',' || endChar == ';' || endChar == ':' || endChar == '\u2014') {
                            cost -= 0.0025f
                        }
                    }

                    val totalCost = dp[k - 1][p] + cost
                    if (totalCost < dp[k][j]) {
                        dp[k][j] = totalCost
                        prevSplit[k][j] = p
                    }
                }
            }
        }

        // Backtrack optimal token boundaries
        val bounds = IntArray(n + 1)
        bounds[n] = m
        var cur = m
        for (k in n downTo 1) {
            val p = prevSplit[k][cur]
            if (p < 0) {
                // Fallback greedy proportional split if DP had degenerate state
                return fallbackProportionalSplit(tokens, targetShares, joiner)
            }
            bounds[k - 1] = p
            cur = p
        }

        return List(n) { i ->
            tokens.subList(bounds[i], bounds[i + 1]).joinToString(joiner)
        }
    }

    private fun fallbackProportionalSplit(
        tokens: List<String>,
        targetShares: List<Float>,
        joiner: String
    ): List<String> {
        val n = targetShares.size
        val totalChars = tokens.sumOf { it.length + joiner.length }.coerceAtLeast(1).toFloat()
        val result = mutableListOf<String>()
        var cursor = 0
        for (lineIdx in 0 until n) {
            if (lineIdx == n - 1) {
                result.add(tokens.subList(cursor, tokens.size).joinToString(joiner))
            } else {
                val remainingLines = n - lineIdx - 1
                val maxEnd = tokens.size - remainingLines
                val desiredChars = targetShares[lineIdx] * totalChars
                var acc = 0
                var end = cursor + 1
                while (end < maxEnd) {
                    val nextLen = acc + tokens[end - 1].length + joiner.length
                    if (abs(nextLen - desiredChars) > abs(acc - desiredChars) && acc > 0) {
                        break
                    }
                    acc = nextLen
                    end++
                }
                result.add(tokens.subList(cursor, end).joinToString(joiner))
                cursor = end
            }
        }
        return result
    }

    private fun isCjkNoSpaceChar(ch: Char): Boolean {
        val code = ch.code
        return code in 0x3040..0x30FF ||
            code in 0x4E00..0x9FFF ||
            code in 0x3400..0x4DBF ||
            code in 0x3000..0x303F
    }
}
