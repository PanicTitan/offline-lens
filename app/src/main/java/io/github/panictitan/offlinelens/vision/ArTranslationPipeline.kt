package io.github.panictitan.offlinelens.vision

import android.graphics.Bitmap
import io.github.panictitan.offlinelens.domain.model.DetectedTextLine
import io.github.panictitan.offlinelens.domain.model.FramePacket
import io.github.panictitan.offlinelens.domain.model.InpaintBackend
import io.github.panictitan.offlinelens.domain.model.OcrScriptProfile
import io.github.panictitan.offlinelens.domain.model.TranslatedOverlayBlock
import io.github.panictitan.offlinelens.vision.inpaint.InpaintEngine
import io.github.panictitan.offlinelens.vision.render.ArOverlayCompositor
import io.github.panictitan.offlinelens.vision.style.TextStyleAnalyzer
import io.github.panictitan.offlinelens.vision.translation.AutoTranslationEngine
import io.github.panictitan.offlinelens.vision.translation.TranslationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable

data class PipelineFrameResult(
    val sourceBitmap: Bitmap,
    val compositedBitmap: Bitmap,
    val cleanedBackground: Bitmap,
    val blocks: List<TranslatedOverlayBlock>,
    val inpaintBackend: InpaintBackend,
    val processingTimeMs: Long
)

data class DetectOnlyResult(
    val sourceBitmap: Bitmap,
    val lines: List<DetectedTextLine>,
    val paragraphTexts: List<String>,
    val processingTimeMs: Long
)

/**
 * Unified 5-Stage Contextual AR Visual Translation Pipeline connecting:
 * Stage 1 (FrameSourceManager) ->
 * Stage 2 (Smart Multi-Script TextDetectorEngine + ParagraphContextGrouper) ->
 * Stage 3 (Whole-Paragraph & Scene-Context AutoTranslationEngine + Proportional Line Splitter) ->
 * Stage 4 (Hybrid LiteRT GPU LaMa / OpenCL / OpenCV Telea InpaintEngine + Otsu Color & Stroke Density) ->
 * Stage 5 (Seamless Paragraph-Harmonized ArOverlayCompositor).
 */
class ArTranslationPipeline(
    val frameSourceManager: FrameSourceManager,
    val textDetectorEngine: TextDetectorEngine,
    val translationEngine: AutoTranslationEngine,
    val inpaintEngine: InpaintEngine,
    val compositor: ArOverlayCompositor,
    val textStyleAnalyzer: TextStyleAnalyzer = TextStyleAnalyzer()
) : Closeable {

    fun resetTracking() {
        textStyleAnalyzer.clearCache()
    }

    /**
     * Fast Google Lens-style Detect-only pass: runs Multi-Script OCR + paragraph grouping
     * (including phone numbers, URLs, codes, and @handles) without translation or inpainting.
     */
    suspend fun detectTextOnly(
        packet: FramePacket,
        scriptProfile: OcrScriptProfile
    ): DetectOnlyResult = withContext(Dispatchers.Default) {
        val startNs = System.nanoTime()
        val rawDetections = textDetectorEngine.detectLines(
            packet = packet,
            scriptProfile = scriptProfile,
            includeNonTranslatable = true
        )
        val indexed = rawDetections.mapIndexed { idx, line ->
            line.copy(trackingId = idx + 1)
        }
        val groups = if (indexed.isNotEmpty()) {
            ParagraphContextGrouper.groupLines(
                lines = indexed,
                frameWidth = packet.bitmap.width
            )
        } else {
            emptyList()
        }
        val groupedLines = groups.flatMap { group ->
            group.lines.map { line ->
                line.copy(
                    paragraphGroupId = group.groupId,
                    alignment = group.alignment,
                    paragraphLeftEdge = group.leftEdge,
                    paragraphRightEdge = group.rightEdge
                )
            }
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        DetectOnlyResult(
            sourceBitmap = packet.bitmap,
            lines = groupedLines,
            paragraphTexts = groups.map { it.joinedText },
            processingTimeMs = elapsedMs
        )
    }

    suspend fun processFrame(
        packet: FramePacket,
        targetLanguageCode: String,
        scriptProfile: OcrScriptProfile,
        nuanceModeEnabled: Boolean,
        bakeFullBitmap: Boolean = true
    ): PipelineFrameResult = withContext(Dispatchers.Default) {
        val startNs = System.nanoTime()

        // Stage 2A: Smart Multi-Script OCR
        val rawDetections = textDetectorEngine.detectLines(packet, scriptProfile)
        val trackedLines = rawDetections.mapIndexed { idx, line -> line.copy(trackingId = idx + 1) }

        if (trackedLines.isEmpty()) {
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            return@withContext PipelineFrameResult(
                sourceBitmap = packet.bitmap,
                compositedBitmap = packet.bitmap,
                cleanedBackground = packet.bitmap,
                blocks = emptyList(),
                inpaintBackend = InpaintBackend.SOLID_FILL,
                processingTimeMs = elapsedMs
            )
        }

        // Stage 2B: Group spatially connected lines into contextual paragraphs/utterances
        val paragraphGroups = ParagraphContextGrouper.groupLines(
            lines = trackedLines,
            frameWidth = packet.bitmap.width
        )

        // Stage 3A: Translate all paragraphs with whole-paragraph & scene-wide context
        val paragraphTranslations = translationEngine.translateParagraphsWithContext(
            paragraphs = paragraphGroups,
            targetLanguageCode = targetLanguageCode,
            useNuanceMode = nuanceModeEnabled,
            allowAutoModelDownload = true
        )

        // Stage 3B: Split each translated paragraph cleanly back onto its original line geometry
        data class LineTranslationEntry(
            val line: DetectedTextLine,
            val lineTranslatedText: String,
            val paragraphGroup: ParagraphGroup,
            val paragraphTranslation: TranslationResult,
            val lineIndexInParagraph: Int
        )

        val activeEntries = mutableListOf<LineTranslationEntry>()
        paragraphGroups.forEachIndexed { pIdx, group ->
            val tr = paragraphTranslations.getOrNull(pIdx) ?: return@forEachIndexed
            if (tr.skippedSameLanguage || tr.translatedText.isBlank()) return@forEachIndexed

            val splitLines = ParagraphContextGrouper.splitTranslationAcrossLines(
                translatedFull = tr.translatedText,
                originalLines = group.lines
            )
            group.lines.forEachIndexed { lIdx, line ->
                val lineTrans = splitLines.getOrElse(lIdx) { "" }
                activeEntries.add(
                    LineTranslationEntry(
                        line = line,
                        lineTranslatedText = lineTrans,
                        paragraphGroup = group,
                        paragraphTranslation = tr,
                        lineIndexInParagraph = lIdx
                    )
                )
            }
        }

        if (activeEntries.isEmpty()) {
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            return@withContext PipelineFrameResult(
                sourceBitmap = packet.bitmap,
                compositedBitmap = packet.bitmap,
                cleanedBackground = packet.bitmap,
                blocks = emptyList(),
                inpaintBackend = InpaintBackend.SOLID_FILL,
                processingTimeMs = elapsedMs
            )
        }

        val activeLines = activeEntries.map { it.line }

        // Stage 4A: Hybrid Inpainting + Otsu foreground/background color & stroke density extraction
        val inpaintOutput = inpaintEngine.eraseTextAndSampleColors(
            sourceBitmap = packet.bitmap,
            lines = activeLines
        )

        // Stage 4B: OpenCV Typography Style Analysis (font family, weight & italic/slant) on original frame
        val detectedStyles = textStyleAnalyzer.analyzeLines(
            sourceBitmap = packet.bitmap,
            lines = activeLines,
            sampledColors = inpaintOutput.sampledColors,
            isOpenCvReady = inpaintEngine.isOpenCvInitialized
        )

        val blocks = activeEntries.mapIndexed { index, entry ->
            val line = entry.line
            val tr = entry.paragraphTranslation
            val group = entry.paragraphGroup
            val colors = inpaintOutput.sampledColors[index]
            val style = detectedStyles[index]
            TranslatedOverlayBlock(
                trackingId = line.trackingId,
                originalText = line.text,
                translatedText = entry.lineTranslatedText,
                sourceLanguage = tr.sourceLanguage,
                targetLanguage = targetLanguageCode,
                languageConfidence = tr.confidence,
                cornerPoints = line.cornerPoints,
                boundingBox = line.boundingBox,
                foregroundColor = colors.foregroundArgb,
                backgroundColor = colors.backgroundArgb,
                backgroundVariance = colors.backgroundVariance,
                isSolidBackground = colors.isSolidBackground,
                backend = tr.backend,
                paragraphGroupId = group.groupId,
                paragraphOriginalText = group.joinedText,
                paragraphTranslatedText = tr.translatedText,
                alignment = group.alignment,
                strokeDensity = colors.strokeDensity,
                paragraphLeftEdge = group.leftEdge,
                paragraphRightEdge = group.rightEdge,
                lineIndexInParagraph = entry.lineIndexInParagraph,
                lineCountInParagraph = group.lines.size,
                textStyle = style
            )
        }

        // Stage 5: Seamless Paragraph-Harmonized Perspective AR Compositor
        val composited = if (bakeFullBitmap) {
            compositor.composeBitmap(inpaintOutput.cleanedBitmap, blocks)
        } else {
            inpaintOutput.cleanedBitmap
        }

        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        PipelineFrameResult(
            sourceBitmap = packet.bitmap,
            compositedBitmap = composited,
            cleanedBackground = inpaintOutput.cleanedBitmap,
            blocks = blocks,
            inpaintBackend = inpaintOutput.backendUsed,
            processingTimeMs = elapsedMs
        )
    }

    /**
     * Re-composites existing cleaned background after a paragraph or block was refined via LLM Nuance.
     */
    fun recomposeWithUpdatedBlock(
        cleanedBackground: Bitmap,
        updatedBlocks: List<TranslatedOverlayBlock>
    ): Bitmap {
        return compositor.composeBitmap(cleanedBackground, updatedBlocks)
    }

    override fun close() {
        textDetectorEngine.close()
        translationEngine.close()
        inpaintEngine.close()
    }
}
