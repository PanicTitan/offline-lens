package io.github.panictitan.offlinelens.vision.redact

import android.content.Context
import android.util.Log
import com.google.mediapipe.tasks.decision.BooleanQuestion
import com.google.mediapipe.tasks.decision.DecisionMaker
import com.google.mediapipe.tasks.decision.DecisionMakerOptions
import io.github.panictitan.offlinelens.domain.model.DetectedTextLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * Optional on-device semantic PII detector powered by MediaPipe Decision Maker
 * (`com.google.mediapipe:tasks-decision`) and EmbeddingGemma 2 Text 270M (or user-imported
 * Laya / GLiNER2.5-Decide `.task` / `.litertlm` models).
 *
 * Evaluates atomic privacy boolean conditions in a single forward pass with zero autoregressive
 * decoding so personal names, physical addresses, government/financial IDs, and private secrets
 * that regex alone cannot catch are automatically flagged for redaction.
 */
class DecisionMakerPrivacyEngine(
    private val context: Context
) : Closeable {

    @OptIn(ExperimentalCoroutinesApi::class)
    private val inferenceDispatcher = Dispatchers.IO.limitedParallelism(1)

    private val nativeLock = Any()

    @Volatile
    private var decisionMaker: DecisionMaker? = null

    @Volatile
    private var loadedModelPath: String? = null

    val isReady: Boolean
        get() = decisionMaker != null

    private val privacyQuestions: List<Pair<String, BooleanQuestion>> by lazy {
        listOf(
            "NAME" to BooleanQuestion(
                "The text contains a person's full name, personal handle, or private contact identity."
            ),
            "ADDRESS" to BooleanQuestion(
                "The text contains a street address, home location, apartment number, or postal code."
            ),
            "ID_FINANCE" to BooleanQuestion(
                "The text contains a bank account, tax ID, passport, license plate, or private document number."
            ),
            "CREDENTIAL" to BooleanQuestion(
                "The text contains a password, PIN, verification code, or confidential access credential."
            )
        )
    }

    suspend fun loadModel(modelFile: File?): Boolean = withContext(inferenceDispatcher) {
        synchronized(nativeLock) {
            if (modelFile == null || !modelFile.exists() || modelFile.length() < 1024L) {
                releaseInternalLocked()
                return@withContext false
            }
            if (loadedModelPath == modelFile.absolutePath && decisionMaker != null) {
                return@withContext true
            }
            releaseInternalLocked()

            try {
                val options = DecisionMakerOptions.builder()
                    .setModelPath(modelFile.absolutePath)
                    .setMaxNumTokens(256)
                    .build()
                val instance = DecisionMaker.createFromOptions(context, options)
                decisionMaker = instance
                loadedModelPath = modelFile.absolutePath
                Log.i(TAG, "MediaPipe DecisionMaker loaded from ${modelFile.name}")
                true
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to initialize MediaPipe DecisionMaker", t)
                releaseInternalLocked()
                false
            }
        }
    }

    /**
     * Evaluates OCR lines that were not already flagged by instant regex rules.
     * Returns a map of `trackingId -> categoryTag` for lines classified as sensitive PII.
     */
    suspend fun detectSemanticPiiLines(
        lines: List<DetectedTextLine>,
        alreadyFlaggedIds: Set<Int>
    ): Map<Int, String> = withContext(inferenceDispatcher) {
        val active = decisionMaker ?: return@withContext emptyMap()
        val flagged = linkedMapOf<Int, String>()

        for (line in lines) {
            coroutineContext.ensureActive()
            if (line.trackingId in alreadyFlaggedIds) continue
            val clean = line.text.trim()
            if (clean.length < 4 || clean.length > 220) continue
            // Skip purely punctuation or tiny single-token UI noise
            if (clean.count { it.isLetterOrDigit() } < 3) continue

            var bestTag: String? = null
            var bestProb = DECISION_THRESHOLD
            for ((tag, question) in privacyQuestions) {
                coroutineContext.ensureActive()
                val eval = synchronized(nativeLock) {
                    val current = decisionMaker ?: return@synchronized null
                    runCatching { current.evaluate(clean, question) }.getOrNull()
                } ?: continue
                if (eval.value && eval.probabilityTrue >= bestProb) {
                    bestProb = eval.probabilityTrue
                    bestTag = tag
                }
            }
            if (bestTag != null) {
                flagged[line.trackingId] = bestTag
            }
        }
        flagged
    }

    private fun releaseInternalLocked() {
        runCatching { decisionMaker?.close() }
        decisionMaker = null
        loadedModelPath = null
    }

    suspend fun unload() = withContext(inferenceDispatcher) {
        synchronized(nativeLock) {
            releaseInternalLocked()
        }
    }

    override fun close() {
        synchronized(nativeLock) {
            releaseInternalLocked()
        }
    }

    companion object {
        private const val TAG = "DecisionMakerPrivacy"
        private const val DECISION_THRESHOLD = 0.62f
    }
}
