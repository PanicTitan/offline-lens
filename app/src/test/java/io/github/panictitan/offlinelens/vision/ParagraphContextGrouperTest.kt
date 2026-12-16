package io.github.panictitan.offlinelens.vision

import android.graphics.PointF
import android.graphics.RectF
import io.github.panictitan.offlinelens.domain.model.DetectedTextLine
import io.github.panictitan.offlinelens.domain.model.TextAlignment
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ParagraphContextGrouperTest {

    private fun line(
        id: Int,
        text: String,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        blockIdx: Int = 0
    ): DetectedTextLine = DetectedTextLine(
        trackingId = id,
        text = text,
        cornerPoints = listOf(
            PointF(left, top),
            PointF(right, top),
            PointF(right, bottom),
            PointF(left, bottom)
        ),
        boundingBox = RectF(left, top, right, bottom),
        blockIndex = blockIdx
    )

    @Test
    fun groupsMemeDialogueTurnsAndSplitsProportionally() {
        val memeLines = listOf(
            line(1, "Dad: Son you're adopted", 20f, 100f, 560f, 142f),
            line(2, "Me: Wow, I wonder who my real", 20f, 154f, 730f, 196f),
            line(3, "parents are", 20f, 208f, 270f, 250f),
            line(4, "Dad: We are your real parents, your adopted", 20f, 262f, 980f, 304f),
            line(5, "parents are coming to pick you up", 20f, 316f, 760f, 358f)
        )

        val groups = ParagraphContextGrouper.groupLines(memeLines, frameWidth = 1080)
        assertEquals(3, groups.size)
        assertEquals("Dad: Son you're adopted", groups[0].joinedText)
        assertEquals("Me: Wow, I wonder who my real parents are", groups[1].joinedText)
        assertEquals(
            "Dad: We are your real parents, your adopted parents are coming to pick you up",
            groups[2].joinedText
        )

        // All 3 left-aligned meme paragraphs should be classified as LEFT
        groups.forEach { assertEquals(TextAlignment.LEFT, it.alignment) }

        // Proportional splitting of Portuguese translation across the 2 lines of paragraph 2
        val split2 = ParagraphContextGrouper.splitTranslationAcrossLines(
            translatedFull = "Eu: Uau, me pergunto quem são meus pais de verdade",
            originalLines = groups[1].lines
        )
        assertEquals(2, split2.size)
        assertEquals(
            "Eu: Uau, me pergunto quem são meus pais de verdade",
            split2.joinToString(" ")
        )
        assert(split2[0].length > split2[1].length)

        // Proportional splitting of Portuguese translation across the 2 lines of paragraph 3
        val split3 = ParagraphContextGrouper.splitTranslationAcrossLines(
            translatedFull = "Pai: Nós somos seus pais de verdade, seus pais adotivos estão vindo te buscar",
            originalLines = groups[2].lines
        )
        assertEquals(2, split3.size)
        assertEquals(
            "Pai: Nós somos seus pais de verdade, seus pais adotivos estão vindo te buscar",
            split3.joinToString(" ")
        )
    }
}
