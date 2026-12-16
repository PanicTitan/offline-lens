package io.github.panictitan.offlinelens.vision.translation

import android.content.Context
import android.util.Log
import io.github.panictitan.offlinelens.domain.model.DetectedTextLine
import io.github.panictitan.offlinelens.domain.model.LanguagePackItem
import io.github.panictitan.offlinelens.domain.model.TranslationBackend
import io.github.panictitan.offlinelens.vision.ParagraphGroup
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.text.languagedetector.LanguageDetector
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.fold
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class TranslationResult(
    val translatedText: String,
    val sourceLanguage: String,
    val confidence: Float,
    val backend: TranslationBackend,
    val skippedSameLanguage: Boolean = false
)

/**
 * Stage 3: Auto Language Identification and Contextual Offline Translation Coordinator.
 *
 * - Whole-Paragraph Language ID: ML Kit LanguageIdentification (100% offline) + MediaPipe
 *   tasks-text LanguageDetector ensemble backup (< 0.75 confidence) + frame-dominant language
 *   stabilization so short fragments don't mis-trigger spurious language downloads.
 * - Standard Fast Translation: Cached ML Kit offline Translator instances operating on full
 *   grouped paragraphs for grammatical coherence.
 * - Optional LLM Nuance Mode: Google AI Edge LiteRT-LM local Gemma/Qwen .litertlm engine
 *   translating full multi-paragraph scenes together in a single context-preserving pass.
 */
class AutoTranslationEngine(private val context: Context) : Closeable {

    private val languageIdentifier = LanguageIdentification.getClient(
        LanguageIdentificationOptions.Builder()
            .setConfidenceThreshold(0.35f)
            .build()
    )

    private val remoteModelManager = RemoteModelManager.getInstance()
    private val translatorCache = ConcurrentHashMap<String, Translator>()
    private val translationResultCache = ConcurrentHashMap<String, TranslationResult>()
    private val downloadedLanguageCodes = ConcurrentHashMap.newKeySet<String>()

    private val mediaPipeMutex = Mutex()
    private val mediaPipeNativeLock = Any()
    @Volatile
    private var mediaPipeDetector: LanguageDetector? = null
    private var loadedMediaPipePath: String? = null

    private val liteRtLmMutex = Mutex()
    private val liteRtLmNativeLock = Any()
    @Volatile
    private var liteRtLmEngine: Engine? = null
    private var loadedLiteRtLmPath: String? = null
    @Volatile
    private var registeredLiteRtLmFile: File? = null

    val isMediaPipeLangIdReady: Boolean
        get() = mediaPipeDetector != null

    val isLiteRtLmReady: Boolean
        get() = liteRtLmEngine != null

    val isLiteRtLmInstalled: Boolean
        get() = liteRtLmEngine != null || registeredLiteRtLmFile?.exists() == true

    /**
     * Registers a locally installed `.litertlm` file without immediately allocating 1.6+ GB
     * during app startup. The engine loads lazily when Nuance Mode or Refine is invoked.
     */
    fun registerLiteRtLmModelPath(modelFile: File?) {
        registeredLiteRtLmFile = modelFile?.takeIf { it.exists() }
        if (registeredLiteRtLmFile == null) {
            synchronized(liteRtLmNativeLock) {
                runCatching { liteRtLmEngine?.close() }
                liteRtLmEngine = null
                loadedLiteRtLmPath = null
            }
        }
    }

    /**
     * Ensures the registered `.litertlm` model is initialized on demand when Nuance Mode runs.
     */
    suspend fun ensureLiteRtLmLoaded(): Boolean {
        if (liteRtLmEngine != null) return true
        val file = registeredLiteRtLmFile?.takeIf { it.exists() } ?: return false
        return configureLiteRtLmModel(file)
    }

    /**
     * Unloads the active LiteRT-LM native engine from RAM/GPU while keeping the local model file
     * registered on disk so it can be re-enabled offline without re-downloading.
     */
    suspend fun unloadLiteRtLmRuntime() = withContext(Dispatchers.IO) {
        liteRtLmMutex.withLock {
            synchronized(liteRtLmNativeLock) {
                runCatching { liteRtLmEngine?.close() }
                liteRtLmEngine = null
                loadedLiteRtLmPath = null
            }
            Log.i(TAG, "LiteRT-LM Engine unloaded from RAM (model file kept on disk)")
        }
    }

    /**
     * Loads or reloads the optional offline MediaPipe LanguageDetector .tflite model.
     */
    suspend fun configureMediaPipeLanguageDetector(modelFile: File?): Boolean =
        withContext(Dispatchers.IO) {
            mediaPipeMutex.withLock {
                synchronized(mediaPipeNativeLock) {
                    if (modelFile == null || !modelFile.exists()) {
                        runCatching { mediaPipeDetector?.close() }
                        mediaPipeDetector = null
                        loadedMediaPipePath = null
                        return@withLock false
                    }
                    if (loadedMediaPipePath == modelFile.absolutePath && mediaPipeDetector != null) {
                        return@withLock true
                    }
                    runCatching { mediaPipeDetector?.close() }
                    mediaPipeDetector = null
                    try {
                        val baseOptions = BaseOptions.builder()
                            .setModelAssetPath(modelFile.absolutePath)
                            .build()
                        val options = LanguageDetector.LanguageDetectorOptions.builder()
                            .setBaseOptions(baseOptions)
                            .setMaxResults(3)
                            .build()
                        mediaPipeDetector = LanguageDetector.createFromOptions(context, options)
                        loadedMediaPipePath = modelFile.absolutePath
                        Log.i(TAG, "MediaPipe LanguageDetector initialized offline from ${modelFile.name}")
                        true
                    } catch (t: Throwable) {
                        Log.w(TAG, "MediaPipe LanguageDetector init failed, falling back to ML Kit only", t)
                        mediaPipeDetector = null
                        loadedMediaPipePath = null
                        false
                    }
                }
            }
        }

    /**
     * Loads or reloads the optional offline LiteRT-LM local LLM (.litertlm) for Nuance Mode.
     */
    suspend fun configureLiteRtLmModel(modelFile: File?): Boolean =
        withContext(Dispatchers.IO) {
            liteRtLmMutex.withLock {
                if (modelFile == null || !modelFile.exists()) {
                    runCatching { liteRtLmEngine?.close() }
                    liteRtLmEngine = null
                    loadedLiteRtLmPath = null
                    registeredLiteRtLmFile = null
                    return@withLock false
                }
                registeredLiteRtLmFile = modelFile
                if (loadedLiteRtLmPath == modelFile.absolutePath && liteRtLmEngine != null) {
                    return@withLock true
                }
                runCatching { liteRtLmEngine?.close() }
                liteRtLmEngine = null
                try {
                    // Prefer GPU backend, gracefully fall back to CPU backend
                    val initialized = tryInitLiteRtLm(modelFile.absolutePath, Backend.GPU())
                        ?: tryInitLiteRtLm(modelFile.absolutePath, Backend.CPU())
                    if (initialized != null) {
                        liteRtLmEngine = initialized
                        loadedLiteRtLmPath = modelFile.absolutePath
                        Log.i(TAG, "LiteRT-LM Engine initialized offline from ${modelFile.name}")
                        true
                    } else {
                        false
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "LiteRT-LM initialization failed", t)
                    false
                }
            }
        }

    private fun tryInitLiteRtLm(path: String, backend: Backend): Engine? {
        return try {
            val config = EngineConfig(
                modelPath = path,
                backend = backend
            )
            val engine = Engine(config)
            engine.initialize()
            engine
        } catch (t: Throwable) {
            Log.w(TAG, "LiteRT-LM backend $backend unavailable: ${t.message}")
            null
        }
    }

    /**
     * Queries all supported ML Kit offline translation languages and their current local install state.
     */
    suspend fun getAllLanguagePacks(
        displayLocale: Locale = Locale.getDefault()
    ): List<LanguagePackItem> = withContext(Dispatchers.IO) {
        val installed = runCatching {
            remoteModelManager.getDownloadedModels(TranslateRemoteModel::class.java)
                .await()
                .map { it.language }
                .toSet()
        }.getOrDefault(emptySet())

        downloadedLanguageCodes.clear()
        downloadedLanguageCodes.addAll(installed)

        TranslateLanguage.getAllLanguages()
            .map { code ->
                val locale = Locale.forLanguageTag(code)
                val name = locale.getDisplayLanguage(displayLocale)
                    .replaceFirstChar { if (it.isLowerCase()) it.titlecase(displayLocale) else it.toString() }
                LanguagePackItem(
                    code = code,
                    displayName = name.ifBlank { code.uppercase(Locale.ROOT) },
                    isDownloaded = code in installed
                )
            }
            .sortedWith(compareByDescending<LanguagePackItem> { it.isDownloaded }.thenBy { it.displayName })
    }

    /**
     * Downloads a single ML Kit language model pack once so all future translations run 100% offline.
     */
    suspend fun downloadLanguagePack(languageCode: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val model = TranslateRemoteModel.Builder(languageCode).build()
            val conditions = DownloadConditions.Builder().build()
            remoteModelManager.download(model, conditions).await()
            downloadedLanguageCodes.add(languageCode)
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Failed downloading ML Kit model for $languageCode", e)
            Result.failure(e)
        }
    }

    suspend fun deleteLanguagePack(languageCode: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val model = TranslateRemoteModel.Builder(languageCode).build()
            remoteModelManager.deleteDownloadedModel(model).await()
            downloadedLanguageCodes.remove(languageCode)
            translatorCache.entries.removeIf { (key, translator) ->
                if (key.startsWith("${languageCode}_") || key.endsWith("_${languageCode}")) {
                    runCatching { translator.close() }
                    true
                } else {
                    false
                }
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Identifies the language of [text] using ML Kit first, and falls back to MediaPipe
     * LanguageDetector ensemble scoring whenever confidence < 0.75.
     */
    suspend fun detectLanguageEnsemble(text: String): Pair<String, Float> = withContext(Dispatchers.Default) {
        val candidates = runCatching {
            languageIdentifier.identifyPossibleLanguages(text).await()
        }.getOrDefault(emptyList())

        val topMlKit = candidates.firstOrNull()
        val mlLang = topMlKit?.languageTag ?: "und"
        val mlConf = topMlKit?.confidence ?: 0f

        if (mlLang != "und" && mlConf >= 0.75f) {
            return@withContext normalizeLangCode(mlLang) to mlConf
        }

        // Ensemble check via MediaPipe tasks-text LanguageDetector when available (serialized for JNI safety)
        val mpPrediction = if (text.isNotBlank() && mediaPipeDetector != null) {
            mediaPipeMutex.withLock {
                synchronized(mediaPipeNativeLock) {
                    runCatching {
                        mediaPipeDetector?.detect(text)?.languagesAndScores()?.firstOrNull()
                    }.getOrNull()
                }
            }
        } else {
            null
        }

        if (mpPrediction != null) {
            val mpLang = normalizeLangCode(mpPrediction.languageCode())
            val mpConf = mpPrediction.probability()
            if (mpLang != "und" && (mlLang == "und" || mpConf > mlConf)) {
                return@withContext mpLang to mpConf
            }
        }

        // Script heuristic fallback for short CJK / Devanagari signs (1-3 glyphs)
        val heuristic = inferScriptLanguageHeuristic(text)
        if (mlLang == "und" && heuristic != null) {
            return@withContext heuristic to 0.72f
        }

        normalizeLangCode(mlLang) to mlConf
    }

    /**
     * Translates a list of grouped paragraphs together while preserving full scene context.
     *
     * 1. Runs whole-paragraph Language ID and stabilizes ambiguous short fragments against
     *    the dominant language of the scene (preventing false Romanian/Icelandic guesses).
     * 2. When LiteRT-LM Nuance Mode is enabled and loaded, translates all non-target paragraphs
     *    in a single scene-wide LLM pass so multi-turn dialogue, jokes, and menus keep full context.
     * 3. Falls back cleanly to whole-paragraph offline ML Kit Translation.
     */
    suspend fun translateParagraphsWithContext(
        paragraphs: List<ParagraphGroup>,
        targetLanguageCode: String,
        useNuanceMode: Boolean,
        allowAutoModelDownload: Boolean = true
    ): List<TranslationResult> = withContext(Dispatchers.Default) {
        if (paragraphs.isEmpty()) return@withContext emptyList()

        val normalizedTarget = TranslateLanguage.fromLanguageTag(targetLanguageCode)
            ?: TranslateLanguage.ENGLISH

        // Step 1: Detect language on each complete paragraph
        val rawDetections = paragraphs.map { group ->
            detectLanguageEnsemble(group.joinedText)
        }

        // Compute dominant high-confidence frame language (weighted by text length)
        val langVotes = mutableMapOf<String, Float>()
        paragraphs.forEachIndexed { idx, group ->
            val (lang, conf) = rawDetections[idx]
            if (lang != "und" && conf >= 0.65f && TranslateLanguage.fromLanguageTag(lang) != null) {
                langVotes[lang] = (langVotes[lang] ?: 0f) + group.joinedText.length * conf
            }
        }
        val dominantFrameLang = langVotes.maxByOrNull { it.value }?.key

        // Stabilize short or low-confidence Latin fragments against the dominant scene language
        val stabilizedDetections = paragraphs.mapIndexed { idx, group ->
            val (lang, conf) = rawDetections[idx]
            val hasNonLatinScript = inferScriptLanguageHeuristic(group.joinedText) != null
            if (!hasNonLatinScript && dominantFrameLang != null &&
                (lang == "und" || (group.joinedText.length < 18 && conf < 0.72f))
            ) {
                dominantFrameLang to maxOf(conf, 0.70f)
            } else {
                lang to conf
            }
        }

        // Step 2: Check cache & identify which paragraphs still need translation
        val results = arrayOfNulls<TranslationResult>(paragraphs.size)
        val pendingIndices = mutableListOf<Int>()
        if (useNuanceMode && liteRtLmEngine == null && isLiteRtLmInstalled) {
            ensureLiteRtLmLoaded()
        }
        val nuanceActive = useNuanceMode && liteRtLmEngine != null

        for (i in paragraphs.indices) {
            val text = paragraphs[i].joinedText
            val (detectedLang, confidence) = stabilizedDetections[i]
            val sourceTranslateLang = TranslateLanguage.fromLanguageTag(detectedLang)

            // Skip paragraphs already in the target language
            if (sourceTranslateLang != null && sourceTranslateLang == normalizedTarget) {
                results[i] = TranslationResult(
                    translatedText = text,
                    sourceLanguage = sourceTranslateLang,
                    confidence = confidence,
                    backend = TranslationBackend.ML_KIT,
                    skippedSameLanguage = true
                )
                continue
            }

            // Skip very short ambiguous fragments with low confidence so we don't trigger bogus downloads
            val hasNonLatin = inferScriptLanguageHeuristic(text) != null
            if (!hasNonLatin && text.length < 14 && confidence < 0.52f && !nuanceActive) {
                results[i] = TranslationResult(
                    translatedText = text,
                    sourceLanguage = detectedLang,
                    confidence = confidence,
                    backend = TranslationBackend.ML_KIT,
                    skippedSameLanguage = true
                )
                continue
            }

            val sceneTag = if (nuanceActive && paragraphs.size > 1) {
                paragraphs.joinToString("|") { it.joinedText }.hashCode().toString()
            } else {
                "single"
            }
            val cacheKey = "${sourceTranslateLang ?: detectedLang}->$normalizedTarget|$nuanceActive|$sceneTag|$text"
            val cached = translationResultCache[cacheKey]
            if (cached != null) {
                results[i] = cached
            } else {
                pendingIndices.add(i)
            }
        }

        if (pendingIndices.isEmpty()) {
            return@withContext results.mapNotNull { it }
        }

        // Step 3: Scene-Context Batch LiteRT-LM Nuance Translation (when enabled & loaded)
        val remainingIndices = mutableListOf<Int>()
        if (nuanceActive && pendingIndices.isNotEmpty()) {
            val batchItems = pendingIndices.map { idx ->
                idx to paragraphs[idx].joinedText
            }
            val batchTranslated = translateSceneBatchWithLiteRtLm(
                items = batchItems,
                targetLang = normalizedTarget
            )
            val sceneTag = if (paragraphs.size > 1) {
                paragraphs.joinToString("|") { it.joinedText }.hashCode().toString()
            } else {
                "single"
            }
            for (idx in pendingIndices) {
                val llmText = batchTranslated[idx]
                if (!llmText.isNullOrBlank()) {
                    val (detectedLang, confidence) = stabilizedDetections[idx]
                    val sourceTranslateLang = TranslateLanguage.fromLanguageTag(detectedLang)
                    val res = TranslationResult(
                        translatedText = llmText,
                        sourceLanguage = sourceTranslateLang ?: detectedLang,
                        confidence = confidence,
                        backend = TranslationBackend.LITERT_LM
                    )
                    val cacheKey = "${sourceTranslateLang ?: detectedLang}->$normalizedTarget|true|$sceneTag|${paragraphs[idx].joinedText}"
                    putCache(cacheKey, res)
                    results[idx] = res
                } else {
                    remainingIndices.add(idx)
                }
            }
        } else {
            remainingIndices.addAll(pendingIndices)
        }

        // Step 4: Whole-Paragraph Offline ML Kit Translation for remaining items
        val fullSceneContext = if (paragraphs.size > 1) {
            paragraphs.joinToString("\n") { it.joinedText }
        } else {
            null
        }
        for (idx in remainingIndices) {
            val text = paragraphs[idx].joinedText
            val (detectedLang, confidence) = stabilizedDetections[idx]
            val sourceTranslateLang = TranslateLanguage.fromLanguageTag(detectedLang)

            // If nuance mode is active but batch missed a single entry, retry single paragraph with context
            if (nuanceActive) {
                val singleLlm = translateWithLiteRtLm(
                    text = text,
                    sourceLang = detectedLang,
                    targetLang = normalizedTarget,
                    surroundingContext = fullSceneContext
                )
                if (!singleLlm.isNullOrBlank()) {
                    val res = TranslationResult(
                        translatedText = singleLlm,
                        sourceLanguage = sourceTranslateLang ?: detectedLang,
                        confidence = confidence,
                        backend = TranslationBackend.LITERT_LM
                    )
                    results[idx] = res
                    continue
                }
            }

            if (sourceTranslateLang == null) {
                results[idx] = TranslationResult(
                    translatedText = text,
                    sourceLanguage = detectedLang,
                    confidence = confidence,
                    backend = TranslationBackend.ML_KIT,
                    skippedSameLanguage = true
                )
                continue
            }

            val translated = translateWithMlKit(
                text = text,
                sourceLang = sourceTranslateLang,
                targetLang = normalizedTarget,
                allowAutoDownload = allowAutoModelDownload
            )
            val res = TranslationResult(
                translatedText = translated ?: text,
                sourceLanguage = sourceTranslateLang,
                confidence = confidence,
                backend = TranslationBackend.ML_KIT
            )
            if (translated != null) {
                val cacheKey = "$sourceTranslateLang->$normalizedTarget|false|single|$text"
                putCache(cacheKey, res)
            }
            results[idx] = res
        }

        results.mapIndexed { idx, res ->
            res ?: TranslationResult(
                translatedText = paragraphs[idx].joinedText,
                sourceLanguage = stabilizedDetections[idx].first,
                confidence = stabilizedDetections[idx].second,
                backend = TranslationBackend.ML_KIT,
                skippedSameLanguage = true
            )
        }
    }

    /**
     * Convenience wrapper for single-line translation callers.
     */
    suspend fun translateLine(
        line: DetectedTextLine,
        targetLanguageCode: String,
        useNuanceMode: Boolean,
        allowAutoModelDownload: Boolean = true
    ): TranslationResult {
        val group = ParagraphGroup(
            groupId = line.trackingId,
            lines = listOf(line),
            joinedText = line.text,
            alignment = line.alignment,
            leftEdge = line.boundingBox.left,
            rightEdge = line.boundingBox.right
        )
        return translateParagraphsWithContext(
            paragraphs = listOf(group),
            targetLanguageCode = targetLanguageCode,
            useNuanceMode = useNuanceMode,
            allowAutoModelDownload = allowAutoModelDownload
        ).first()
    }

    /**
     * Explicit refinement call from the Text Block Inspector using LiteRT-LM when available.
     * Refines the entire contextual paragraph (with optional surrounding scene lines).
     */
    suspend fun refineBlockWithNuance(
        originalText: String,
        sourceLang: String,
        targetLang: String,
        surroundingContext: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        if (liteRtLmEngine == null && isLiteRtLmInstalled) {
            ensureLiteRtLmLoaded()
        }
        if (liteRtLmEngine == null) {
            return@withContext Result.failure(
                IllegalStateException("No local .litertlm model loaded. Download or import one in Model Manager.")
            )
        }
        val refined = translateWithLiteRtLm(
            text = originalText,
            sourceLang = sourceLang,
            targetLang = targetLang,
            surroundingContext = surroundingContext
        )
        if (refined.isNullOrBlank()) {
            Result.failure(IllegalStateException("LiteRT-LM returned an empty response."))
        } else {
            Result.success(refined)
        }
    }

    private suspend fun translateWithMlKit(
        text: String,
        sourceLang: String,
        targetLang: String,
        allowAutoDownload: Boolean
    ): String? {
        val pairKey = "${sourceLang}_${targetLang}"
        val translator = translatorCache.getOrPut(pairKey) {
            val options = TranslatorOptions.Builder()
                .setSourceLanguage(sourceLang)
                .setTargetLanguage(targetLang)
                .build()
            Translation.getClient(options)
        }

        return try {
            val bothInstalled = sourceLang in downloadedLanguageCodes && targetLang in downloadedLanguageCodes
            if (!bothInstalled && allowAutoDownload) {
                translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
                downloadedLanguageCodes.add(sourceLang)
                downloadedLanguageCodes.add(targetLang)
            }
            translator.translate(text).await()
        } catch (e: Exception) {
            Log.w(TAG, "ML Kit offline translation unavailable for $pairKey: ${e.message}")
            null
        }
    }

    /**
     * Translates an entire scene's paragraphs in ONE single LiteRT-LM inference turn so the local
     * Gemma model preserves dialogue turns, punchlines, idioms, and cross-block context.
     */
    private suspend fun translateSceneBatchWithLiteRtLm(
        items: List<Pair<Int, String>>,
        targetLang: String
    ): Map<Int, String> = withContext(Dispatchers.IO) {
        if (items.size == 1) {
            val (idx, text) = items.first()
            val single = translateWithLiteRtLm(text, "auto", targetLang, surroundingContext = null)
            return@withContext if (single != null) mapOf(idx to single) else emptyMap()
        }
        if (items.size > 10) {
            // Very dense document: let per-paragraph calls handle cleanly
            return@withContext emptyMap()
        }

        liteRtLmMutex.withLock {
            val engine = liteRtLmEngine ?: return@withLock emptyMap()
            try {
                val targetName = Locale.forLanguageTag(targetLang).getDisplayLanguage(Locale.ENGLISH)
                    .ifBlank { targetLang }
                val conversationConfig = ConversationConfig(
                    systemInstruction = Contents.of(
                        "You are an expert visual translator for memes, street signs, menus, and comics. " +
                            "Translate EVERY numbered text block into natural, idiomatic $targetName. " +
                            "Use the full scene for context so dialogue turns, pronouns, humor, and idioms flow naturally. " +
                            "Keep speaker labels translated naturally (e.g., Dad: -> Pai:, Me: -> Eu:). " +
                            "Keep each translation roughly similar in length to the original so it fits on the image. " +
                            "Output ONLY the numbered translations using exact [1], [2], ... prefixes, one per line. " +
                            "No explanations, no markdown, no extra text."
                    )
                )
                val prompt = buildString {
                    items.forEachIndexed { order, (_, text) ->
                        append('[')
                        append(order + 1)
                        append("] ")
                        append(text.replace('\n', ' '))
                        if (order < items.lastIndex) append('\n')
                    }
                }
                val rawOutput = engine.createConversation(conversationConfig).use { conversation ->
                    conversation.sendMessageAsync(prompt)
                        .fold(StringBuilder()) { acc, chunk ->
                            acc.append(chunk.toString())
                        }
                        .toString()
                }
                val sanitized = stripThinkingAndMarkdown(rawOutput)
                Log.d(TAG, "LiteRT-LM batch output:\n$sanitized")
                parseNumberedBatchResponse(sanitized, items)
            } catch (t: Throwable) {
                Log.w(TAG, "LiteRT-LM batch inference failed, falling back: ${t.message}")
                emptyMap()
            }
        }
    }

    private fun parseNumberedBatchResponse(
        sanitized: String,
        items: List<Pair<Int, String>>
    ): Map<Int, String> {
        val parsed = mutableMapOf<Int, String>()
        val lines = sanitized.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val numberedRegex = Regex("""^\[?(\d{1,2})[\].):]\s*(.+)$""")

        for (line in lines) {
            val match = numberedRegex.matchEntire(line) ?: continue
            val orderNum = match.groupValues[1].toIntOrNull() ?: continue
            val value = cleanSingleTranslation(match.groupValues[2])
            if (orderNum in 1..items.size && value.isNotBlank()) {
                val originalIdx = items[orderNum - 1].first
                parsed[originalIdx] = value
            }
        }

        // Fallback if model returned exact N clean lines without numbers
        if (parsed.isEmpty() && lines.size == items.size) {
            lines.forEachIndexed { order, line ->
                val cleaned = cleanSingleTranslation(line)
                if (cleaned.isNotBlank()) {
                    parsed[items[order].first] = cleaned
                }
            }
        }
        return parsed
    }

    private suspend fun translateWithLiteRtLm(
        text: String,
        sourceLang: String,
        targetLang: String,
        surroundingContext: String? = null
    ): String? = withContext(Dispatchers.IO) {
        liteRtLmMutex.withLock {
            val engine = liteRtLmEngine ?: return@withLock null
            try {
                val targetName = Locale.forLanguageTag(targetLang).getDisplayLanguage(Locale.ENGLISH)
                    .ifBlank { targetLang }
                val conversationConfig = ConversationConfig(
                    systemInstruction = Contents.of(
                        "You are an expert on-device visual translator for memes, signs, menus, and text overlays. " +
                            "Translate the target text naturally and idiomatically into $targetName, " +
                            "preserving tone, humor, speaker labels, and concise length. " +
                            "Output ONLY the final translation with no quotes, no markdown, and no explanation."
                    )
                )
                engine.createConversation(conversationConfig).use { conversation ->
                    val prompt = buildString {
                        if (!surroundingContext.isNullOrBlank() && surroundingContext != text) {
                            append("Full scene context (for meaning only, do NOT translate this):\n")
                            append(surroundingContext.take(400))
                            append("\n\n")
                        }
                        append("Translate into $targetName")
                        if (sourceLang.isNotBlank() && sourceLang != "und" && sourceLang != "auto") {
                            append(" (from $sourceLang)")
                        }
                        append(":\n")
                        append(text)
                    }
                    val raw = conversation.sendMessageAsync(prompt)
                        .fold(StringBuilder()) { acc, chunk ->
                            acc.append(chunk.toString())
                        }
                        .toString()
                    val cleaned = cleanSingleTranslation(stripThinkingAndMarkdown(raw))
                    cleaned.takeIf { it.isNotBlank() }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "LiteRT-LM nuance inference failed, falling back to ML Kit", t)
                null
            }
        }
    }

    /**
     * Strips reasoning/thought blocks (e.g., `<thought>...</thought>` from Gemma 4 reasoning models)
     * and outer markdown fences so only clean translated text reaches the AR compositor.
     */
    private fun stripThinkingAndMarkdown(raw: String): String {
        var s = raw
            .replace(Regex("""<thought>[\s\S]*?</thought>""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""```[a-zA-Z]*\n?"""), "")
            .replace("```", "")
            .trim()
        // If an unclosed <thought> appeared before a newline, keep only text after last blank line if present
        if (s.startsWith("<thought>", ignoreCase = true)) {
            s = s.substringAfterLast("\n\n", "").trim()
        }
        return s
    }

    private fun cleanSingleTranslation(raw: String): String {
        return raw.trim()
            .replace(Regex("""^(Translation|Tradução|Translated)\s*:\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\*\*(.+?)\*\*"""), "$1")
            .removeSurrounding("\"")
            .removeSurrounding("“", "”")
            .trim()
    }

    private fun normalizeLangCode(raw: String): String {
        val lower = raw.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("zh") -> TranslateLanguage.CHINESE
            lower.contains("-") -> lower.substringBefore("-")
            else -> lower
        }
    }

    private fun inferScriptLanguageHeuristic(text: String): String? {
        var hiraganaKatakana = 0
        var hangul = 0
        var cjk = 0
        var devanagari = 0
        for (ch in text) {
            val code = ch.code
            when {
                code in 0x3040..0x30FF -> hiraganaKatakana++
                code in 0xAC00..0xD7AF -> hangul++
                code in 0x4E00..0x9FFF -> cjk++
                code in 0x0904..0x0939 -> devanagari++
            }
        }
        return when {
            hiraganaKatakana > 0 -> TranslateLanguage.JAPANESE
            hangul > 0 -> TranslateLanguage.KOREAN
            devanagari > 0 -> TranslateLanguage.HINDI
            cjk > 0 -> TranslateLanguage.CHINESE
            else -> null
        }
    }

    private fun putCache(key: String, value: TranslationResult) {
        if (translationResultCache.size > 500) {
            translationResultCache.clear()
        }
        translationResultCache[key] = value
    }

    fun clearResultCache() {
        translationResultCache.clear()
    }

    override fun close() {
        runCatching { languageIdentifier.close() }
        translatorCache.values.forEach { runCatching { it.close() } }
        translatorCache.clear()
        synchronized(mediaPipeNativeLock) {
            runCatching { mediaPipeDetector?.close() }
            mediaPipeDetector = null
            loadedMediaPipePath = null
        }
        synchronized(liteRtLmNativeLock) {
            runCatching { liteRtLmEngine?.close() }
            liteRtLmEngine = null
            loadedLiteRtLmPath = null
        }
    }

    companion object {
        private const val TAG = "AutoTranslationEngine"
    }
}
