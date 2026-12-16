package io.github.panictitan.offlinelens.vision

import android.graphics.PointF
import android.graphics.RectF
import android.util.Log
import io.github.panictitan.offlinelens.domain.model.DetectedTextLine
import io.github.panictitan.offlinelens.domain.model.FramePacket
import io.github.panictitan.offlinelens.domain.model.OcrScriptProfile
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.Closeable
import kotlin.math.max
import kotlin.math.min

/**
 * Stage 2: Smart Multi-Script OCR Vision Engine.
 * Orchestrates official Google ML Kit recognizers across Latin, Chinese, Japanese, Korean,
 * and Devanagari scripts with majority-script voting so a stray misread non-Latin glyph
 * (such as Devanagari danda `।` misread from English `I`) never overwrites clean Latin text.
 */
class TextDetectorEngine(
    private val frameSourceManager: FrameSourceManager
) : Closeable {

    private val latinRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }
    private val chineseRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }
    private val japaneseRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    }
    private val koreanRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
    }
    private val devanagariRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
    }

    suspend fun detectLines(
        packet: FramePacket,
        scriptProfile: OcrScriptProfile,
        includeNonTranslatable: Boolean = false
    ): List<DetectedTextLine> = withContext(Dispatchers.Default) {
        val bitmap = packet.bitmap
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return@withContext emptyList()
        }

        val inputImage = try {
            InputImage.fromBitmap(bitmap, packet.rotationDegrees)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed wrapping InputImage for OCR: ${t.message}")
            return@withContext emptyList()
        }

        if (scriptProfile != OcrScriptProfile.AUTO) {
            val extracted = runSingleRecognizer(inputImage, scriptProfile, blockOffset = 0, includeNonTranslatable)
            return@withContext extracted
        }

        // AUTO mode with Smart Script Voting & Low-Memory Gating:
        // 1. Always run Latin first (fast, cleanest for Latin-script languages).
        val collected = runSingleRecognizer(inputImage, OcrScriptProfile.LATIN, blockOffset = 0, includeNonTranslatable)
            .toMutableList()

        // 2. Skip loading the 4 heavy CJK/Devanagari thick modules (~200 MB RAM) when Latin already
        //    detected substantial, clean Latin prose (e.g., English/Portuguese/Spanish memes/menus).
        if (hasStrongCleanLatinCoverage(collected)) {
            return@withContext collected
        }

        // 3. Run secondary non-Latin scripts sequentially (avoid spawning 4 TFLite pools at once
        //    while 1.6 GB Gemma + 104 MB LaMa may also be loaded in memory).
        val secondaryProfiles = listOf(
            OcrScriptProfile.JAPANESE,
            OcrScriptProfile.CHINESE,
            OcrScriptProfile.KOREAN,
            OcrScriptProfile.DEVANAGARI
        )

        secondaryProfiles.forEachIndexed { idx, profile ->
            if (bitmap.isRecycled) return@withContext collected
            val blockOffset = (idx + 1) * 1000
            val extracted = runSingleRecognizer(inputImage, profile, blockOffset, includeNonTranslatable)
            mergeWithSmartScriptVoting(collected, extracted, incomingProfile = profile)
        }

        collected
    }

    private fun hasStrongCleanLatinCoverage(lines: List<DetectedTextLine>): Boolean {
        if (lines.isEmpty()) return false
        var latinLetters = 0
        var totalLetters = 0
        for (line in lines) {
            val stats = analyzeScriptStats(line.text, OcrScriptProfile.LATIN)
            latinLetters += stats.latinLetters
            totalLetters += stats.totalLetters
        }
        val ratio = if (totalLetters == 0) 0f else latinLetters.toFloat() / totalLetters
        return latinLetters >= 16 && ratio >= 0.90f
    }

    private suspend fun runSingleRecognizer(
        inputImage: InputImage,
        profile: OcrScriptProfile,
        blockOffset: Int,
        includeNonTranslatable: Boolean
    ): List<DetectedTextLine> {
        return try {
            val result = recognizerFor(profile).process(inputImage).await()
            extractLines(result, profile, blockOffset, includeNonTranslatable)
        } catch (t: Throwable) {
            Log.w(TAG, "OCR failed for script $profile: ${t.message}")
            emptyList()
        }
    }

    private fun recognizerFor(profile: OcrScriptProfile): TextRecognizer = when (profile) {
        OcrScriptProfile.LATIN, OcrScriptProfile.AUTO -> latinRecognizer
        OcrScriptProfile.CHINESE -> chineseRecognizer
        OcrScriptProfile.JAPANESE -> japaneseRecognizer
        OcrScriptProfile.KOREAN -> koreanRecognizer
        OcrScriptProfile.DEVANAGARI -> devanagariRecognizer
    }

    private fun extractLines(
        visionText: Text,
        profile: OcrScriptProfile,
        blockOffset: Int,
        includeNonTranslatable: Boolean
    ): List<DetectedTextLine> {
        val out = mutableListOf<DetectedTextLine>()
        visionText.textBlocks.forEachIndexed { blockIdx, block ->
            for (line in block.lines) {
                val text = line.text.trim()
                if (includeNonTranslatable) {
                    if (text.isBlank()) continue
                } else {
                    if (!isTranslatableOcrLine(text)) continue
                }

                val rect = line.boundingBox ?: continue
                if (rect.width() < 12 || rect.height() < 8) continue

                val corners = line.cornerPoints
                    ?.takeIf { it.size == 4 }
                    ?.map { PointF(it.x.toFloat(), it.y.toFloat()) }
                    ?: listOf(
                        PointF(rect.left.toFloat(), rect.top.toFloat()),
                        PointF(rect.right.toFloat(), rect.top.toFloat()),
                        PointF(rect.right.toFloat(), rect.bottom.toFloat()),
                        PointF(rect.left.toFloat(), rect.bottom.toFloat())
                    )

                out.add(
                    DetectedTextLine(
                        trackingId = 0,
                        text = text,
                        cornerPoints = corners,
                        boundingBox = RectF(rect),
                        languageCode = line.recognizedLanguage.ifBlank { "und" },
                        languageConfidence = if (line.recognizedLanguage.isNotBlank() && line.recognizedLanguage != "und") 0.65f else 0f,
                        scriptProfile = profile,
                        blockIndex = blockOffset + blockIdx
                    )
                )
            }
        }
        return out
    }

    /**
     * Filters out non-translatable noise such as pure digits/timestamps, social media @handles,
     * URLs, or single punctuation characters.
     */
    private fun isTranslatableOcrLine(text: String): Boolean {
        if (text.length < 2) return false
        if (text.all { !it.isLetter() }) return false
        // Skip @handles (e.g. "@rosesinnnn") and raw URLs
        if (HANDLE_REGEX.matches(text)) return false
        if (URL_REGEX.matches(text)) return false
        // Skip tiny status-bar metrics like "4G", "5G", "LTE"
        if (text.length <= 3 && text.all { it.isDigit() || it == '%' || it == ':' || it == '.' }) return false
        return true
    }

    /**
     * Smart majority-script voting merge:
     * - A non-Latin recognizer result in AUTO mode is accepted ONLY when it contains genuine
     *   target-script letters (never stray punctuation like Devanagari danda `।` U+0964 or a single
     *   misread Hangul/Kanji glyph inside a Latin sentence).
     * - Overlapping boxes compare genuine script letter ratios instead of `any { it.code > 0x024F }`.
     */
    private fun mergeWithSmartScriptVoting(
        target: MutableList<DetectedTextLine>,
        incoming: List<DetectedTextLine>,
        incomingProfile: OcrScriptProfile
    ) {
        for (cand in incoming) {
            val candStats = analyzeScriptStats(cand.text, incomingProfile)
            // In AUTO mode, Latin already ran first. Non-Latin passes should only contribute genuine
            // non-Latin text (at least 35% genuine target-script letters, and >= 2 script letters if mixed with Latin).
            val candIsGenuineNonLatin = candStats.targetScriptLetters > 0 &&
                candStats.targetScriptRatio >= 0.35f &&
                (candStats.latinLetters < 3 || candStats.targetScriptLetters >= 2)

            if (!candIsGenuineNonLatin) continue

            val overlapIdx = target.indexOfFirst { existing ->
                computeIoU(existing.boundingBox, cand.boundingBox) > 0.45f ||
                    computeContainment(existing.boundingBox, cand.boundingBox) > 0.68f
            }

            if (overlapIdx == -1) {
                target.add(cand)
            } else {
                val existing = target[overlapIdx]
                val existStats = analyzeScriptStats(existing.text, existing.scriptProfile)
                val existingIsCleanLatin = existing.scriptProfile == OcrScriptProfile.LATIN &&
                    existStats.latinLetters >= 3 &&
                    existStats.latinRatio >= 0.70f

                // Only replace an existing clean Latin detection if the non-Latin recognizer found
                // an overwhelmingly genuine non-Latin script (>= 55% genuine non-Latin letters).
                if (existingIsCleanLatin) {
                    if (candStats.targetScriptRatio >= 0.55f && candStats.targetScriptLetters >= 2) {
                        target[overlapIdx] = cand
                    }
                } else {
                    // Both are non-Latin: prefer higher genuine script letter count / ratio
                    if (candStats.targetScriptLetters > existStats.targetScriptLetters ||
                        (candStats.targetScriptLetters == existStats.targetScriptLetters &&
                            candStats.targetScriptRatio > existStats.targetScriptRatio)
                    ) {
                        target[overlapIdx] = cand
                    }
                }
            }
        }
    }

    private data class ScriptStats(
        val latinLetters: Int,
        val targetScriptLetters: Int,
        val totalLetters: Int
    ) {
        val latinRatio: Float
            get() = if (totalLetters == 0) 0f else latinLetters.toFloat() / totalLetters
        val targetScriptRatio: Float
            get() = if (totalLetters == 0) 0f else targetScriptLetters.toFloat() / totalLetters
    }

    private fun analyzeScriptStats(text: String, profile: OcrScriptProfile): ScriptStats {
        var latin = 0
        var target = 0
        var total = 0
        for (ch in text) {
            if (!ch.isLetter()) continue
            total++
            if (isLatinLetter(ch)) {
                latin++
            }
            if (isGenuineScriptLetter(ch, profile)) {
                target++
            }
        }
        return ScriptStats(latinLetters = latin, targetScriptLetters = target, totalLetters = total)
    }

    private fun isLatinLetter(ch: Char): Boolean {
        val c = ch.code
        return (ch in 'A'..'Z') || (ch in 'a'..'z') || (c in 0x00C0..0x024F && ch.isLetter())
    }

    private fun isGenuineScriptLetter(ch: Char, profile: OcrScriptProfile): Boolean {
        val c = ch.code
        return when (profile) {
            OcrScriptProfile.JAPANESE ->
                (c in 0x3041..0x3096) || (c in 0x30A1..0x30FA) || (c in 0x4E00..0x9FFF) || (c in 0x3400..0x4DBF)
            OcrScriptProfile.CHINESE ->
                (c in 0x4E00..0x9FFF) || (c in 0x3400..0x4DBF)
            OcrScriptProfile.KOREAN ->
                (c in 0xAC00..0xD7AF) || (c in 0x1100..0x11FF) || (c in 0x3130..0x318F)
            OcrScriptProfile.DEVANAGARI ->
                // Explicitly exclude Devanagari danda (0x0964) & double danda (0x0965) punctuation!
                (c in 0x0904..0x0939) || (c in 0x0958..0x0961)
            OcrScriptProfile.LATIN, OcrScriptProfile.AUTO ->
                isLatinLetter(ch)
        }
    }

    private fun computeIoU(a: RectF, b: RectF): Float {
        val il = max(a.left, b.left)
        val it = max(a.top, b.top)
        val ir = min(a.right, b.right)
        val ib = min(a.bottom, b.bottom)
        val inter = max(0f, ir - il) * max(0f, ib - it)
        if (inter <= 0f) return 0f
        val union = max(1f, a.width() * a.height() + b.width() * b.height() - inter)
        return inter / union
    }

    private fun computeContainment(a: RectF, b: RectF): Float {
        val il = max(a.left, b.left)
        val it = max(a.top, b.top)
        val ir = min(a.right, b.right)
        val ib = min(a.bottom, b.bottom)
        val inter = max(0f, ir - il) * max(0f, ib - it)
        if (inter <= 0f) return 0f
        val smaller = min(a.width() * a.height(), b.width() * b.height()).coerceAtLeast(1f)
        return inter / smaller
    }

    override fun close() {
        runCatching { latinRecognizer.close() }
        runCatching { chineseRecognizer.close() }
        runCatching { japaneseRecognizer.close() }
        runCatching { koreanRecognizer.close() }
        runCatching { devanagariRecognizer.close() }
    }

    companion object {
        private const val TAG = "TextDetectorEngine"
        private val HANDLE_REGEX = Regex("""^@[A-Za-z0-9_.\-]{2,}$""")
        private val URL_REGEX = Regex("""^(https?://|www\.)\S+$""", RegexOption.IGNORE_CASE)
    }
}
