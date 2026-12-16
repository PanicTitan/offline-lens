package io.github.panictitan.offlinelens.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.panictitan.offlinelens.R
import io.github.panictitan.offlinelens.data.LocalModelManager
import io.github.panictitan.offlinelens.data.PreferencesRepository
import io.github.panictitan.offlinelens.domain.model.AppLanguage
import io.github.panictitan.offlinelens.domain.model.DetectedQrCode
import io.github.panictitan.offlinelens.domain.model.DetectedTextLine
import io.github.panictitan.offlinelens.domain.model.FramePacket
import io.github.panictitan.offlinelens.domain.model.HardwareDiagnostics
import io.github.panictitan.offlinelens.domain.model.ImageStudioStage
import io.github.panictitan.offlinelens.domain.model.InpaintBackend
import io.github.panictitan.offlinelens.domain.model.LanguagePackItem
import io.github.panictitan.offlinelens.domain.model.LensTextSelectionMode
import io.github.panictitan.offlinelens.domain.model.OcrScriptProfile
import io.github.panictitan.offlinelens.domain.model.OptionalModelKind
import io.github.panictitan.offlinelens.domain.model.OptionalModelStatus
import io.github.panictitan.offlinelens.domain.model.RedactionStyle
import io.github.panictitan.offlinelens.domain.model.SegmentBrushMode
import io.github.panictitan.offlinelens.domain.model.SegmentUserStroke
import io.github.panictitan.offlinelens.domain.model.SmartActionCluster
import io.github.panictitan.offlinelens.domain.model.SmartActionType
import io.github.panictitan.offlinelens.domain.model.TranslatedOverlayBlock
import io.github.panictitan.offlinelens.domain.model.TranslationBackend
import io.github.panictitan.offlinelens.vision.ArTranslationPipeline
import io.github.panictitan.offlinelens.vision.FrameSourceManager
import io.github.panictitan.offlinelens.vision.ParagraphContextGrouper
import io.github.panictitan.offlinelens.vision.TextDetectorEngine
import io.github.panictitan.offlinelens.vision.export.MediaExportEngine
import io.github.panictitan.offlinelens.vision.inpaint.InpaintEngine
import io.github.panictitan.offlinelens.vision.inpaint.LiteRtInpaintEngine
import io.github.panictitan.offlinelens.vision.inpaint.OpenClNativeBridge
import io.github.panictitan.offlinelens.vision.qr.QrDetectionEngine
import io.github.panictitan.offlinelens.vision.redact.DecisionMakerPrivacyEngine
import io.github.panictitan.offlinelens.vision.redact.PrivacyRedactionRenderer
import io.github.panictitan.offlinelens.vision.redact.RegexPiiDetector
import io.github.panictitan.offlinelens.vision.render.ArOverlayCompositor
import io.github.panictitan.offlinelens.vision.segment.InteractiveSegmenterEngine
import io.github.panictitan.offlinelens.vision.smart.SmartEntityExtractor
import io.github.panictitan.offlinelens.vision.translation.AutoTranslationEngine
import com.google.mlkit.nl.translate.TranslateLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

data class ShareMediaRequest(
    val uri: Uri,
    val mimeType: String,
    val chooserTitle: String
)

data class WebSearchImageRequest(
    val uri: Uri
)

data class ClipboardImageRequest(
    val uri: Uri,
    val label: String,
    val successMessage: String? = null,
    val failureMessage: String? = null
)

data class TranslatorUiState(
    val appLanguage: AppLanguage = AppLanguage.SYSTEM,
    val targetLanguageCode: String = TranslateLanguage.ENGLISH,
    val targetLanguageName: String = "English",
    val ocrScriptProfile: OcrScriptProfile = OcrScriptProfile.AUTO,
    val nuanceModeEnabled: Boolean = false,
    val showStatsBar: Boolean = false,
    val smartActionIconsEnabled: Boolean = true,
    val defaultRedactionStyle: RedactionStyle = RedactionStyle.BLUR,
    val lensTextSelectionMode: LensTextSelectionMode = LensTextSelectionMode.TAP_AND_SHEET,
    val isSplitWipeEnabled: Boolean = false,
    val splitWipeRatio: Float = 0.5f,
    val isProcessingFrame: Boolean = false,

    // Image Lens Studio Mode (Detect First -> Optional Translate / Cutout / Redact / Crop & Rotate)
    val imageStage: ImageStudioStage = ImageStudioStage.DETECT,
    val staticSourceBitmap: Bitmap? = null,
    val staticCompositedBitmap: Bitmap? = null,
    val staticCleanedBackground: Bitmap? = null,
    val detectedLines: List<DetectedTextLine> = emptyList(),
    val detectedParagraphs: List<String> = emptyList(),
    val selectedLineIds: Set<Int> = emptySet(),
    val detectedQrCodes: List<DetectedQrCode> = emptyList(),
    val smartActionClusters: List<SmartActionCluster> = emptyList(),
    val activeSmartActionType: SmartActionType? = null,
    val showTextSelectionSheet: Boolean = false,
    val staticBlocks: List<TranslatedOverlayBlock> = emptyList(),

    // Interactive Object Segmentation (MagicTouch)
    val segmentBrushMode: SegmentBrushMode = SegmentBrushMode.ADD,
    val segmentStrokes: List<SegmentUserStroke> = emptyList(),
    val segmentPreviewOverlay: Bitmap? = null,
    val segmentCutoutBitmap: Bitmap? = null,
    val segmentCoveragePct: Int = 0,
    val isSegmenting: Boolean = false,

    // Privacy Redact Studio (Instant Regex + Optional MediaPipe Decision Maker AI)
    val activeRedactionStyle: RedactionStyle = RedactionStyle.BLUR,
    val redactedLineIds: Set<Int> = emptySet(),
    val redactedPreviewBitmap: Bitmap? = null,
    val isScanningPii: Boolean = false,
    val hasRunRedactAutoScanForCurrentImage: Boolean = false,

    // Telemetry & Offline Status
    val lastProcessingMs: Long = 0L,
    val activeInpaintBackend: InpaintBackend = InpaintBackend.SOLID_FILL,
    val isTargetPackOfflineReady: Boolean = false,
    val isDownloadingTargetPack: Boolean = false,

    // Sheets & Modals
    val showLanguageSheet: Boolean = false,
    val showModelManagerSheet: Boolean = false,
    val modelManagerScrollTarget: OptionalModelKind? = null,
    val inspectedBlock: TranslatedOverlayBlock? = null,
    val isRefiningInspectedBlock: Boolean = false,
    val languagePacks: List<LanguagePackItem> = emptyList(),
    val optionalModels: List<OptionalModelStatus> = OptionalModelKind.entries.map {
        OptionalModelStatus(kind = it)
    },
    val hardwareDiagnostics: HardwareDiagnostics = HardwareDiagnostics()
)

class TranslatorViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val prefsRepo = PreferencesRepository(appContext)
    private val localModelManager = LocalModelManager(appContext)
    private val frameSourceManager = FrameSourceManager(appContext)
    private val textDetectorEngine = TextDetectorEngine(frameSourceManager)
    private val qrDetectionEngine = QrDetectionEngine()
    private val interactiveSegmenterEngine = InteractiveSegmenterEngine(appContext)
    private val decisionMakerPrivacyEngine = DecisionMakerPrivacyEngine(appContext)
    private val translationEngine = AutoTranslationEngine(appContext)
    private val liteRtInpaintEngine = LiteRtInpaintEngine()
    private val inpaintEngine = InpaintEngine(liteRtInpaintEngine)
    val compositor = ArOverlayCompositor()
    private val pipeline = ArTranslationPipeline(
        frameSourceManager = frameSourceManager,
        textDetectorEngine = textDetectorEngine,
        translationEngine = translationEngine,
        inpaintEngine = inpaintEngine,
        compositor = compositor
    )
    private val mediaExportEngine = MediaExportEngine(appContext)

    private val _uiState = MutableStateFlow(
        TranslatorUiState(
            appLanguage = AppLanguage.SYSTEM,
            targetLanguageCode = prefsRepo.defaultSystemLanguage,
            targetLanguageName = displayNameForCode(
                prefsRepo.defaultSystemLanguage,
                AppLocaleHelper.resolveLocale(AppLanguage.SYSTEM)
            )
        )
    )
    val uiState: StateFlow<TranslatorUiState> = _uiState.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    private val _shareEvents = MutableSharedFlow<ShareMediaRequest>(extraBufferCapacity = 4)
    val shareEvents: SharedFlow<ShareMediaRequest> = _shareEvents.asSharedFlow()

    private val _webSearchEvents = MutableSharedFlow<WebSearchImageRequest>(extraBufferCapacity = 4)
    val webSearchEvents: SharedFlow<WebSearchImageRequest> = _webSearchEvents.asSharedFlow()

    private val _clipboardImageEvents = MutableSharedFlow<ClipboardImageRequest>(extraBufferCapacity = 4)
    val clipboardImageEvents: SharedFlow<ClipboardImageRequest> = _clipboardImageEvents.asSharedFlow()

    private var staticJob: Job? = null
    private var segmentJob: Job? = null
    private var redactJob: Job? = null
    private val modelDownloadJobs = mutableMapOf<OptionalModelKind, Job>()
    private val prefsInitialized = CompletableDeferred<Unit>()

    init {
        initializeOfflineState()
    }

    private fun currentUiLocale(): Locale = AppLocaleHelper.resolveLocale(_uiState.value.appLanguage)

    private fun localizedContext(): Context =
        AppLocaleHelper.localizedContext(appContext, _uiState.value.appLanguage)

    private fun str(@StringRes resId: Int, vararg args: Any): String {
        val ctx = localizedContext()
        return if (args.isEmpty()) ctx.getString(resId) else ctx.getString(resId, *args)
    }

    private fun modelDisplayName(kind: OptionalModelKind): String =
        str(AppLocaleHelper.optionalModelTitleRes(kind))

    private fun initializeOfflineState() {
        viewModelScope.launch {
            val prefs = try {
                val loaded = prefsRepo.preferencesFlow.first()
                val uiLocale = AppLocaleHelper.resolveLocale(loaded.appLanguage)
                _uiState.update {
                    it.copy(
                        appLanguage = loaded.appLanguage,
                        targetLanguageCode = loaded.targetLanguageCode,
                        targetLanguageName = displayNameForCode(loaded.targetLanguageCode, uiLocale),
                        ocrScriptProfile = loaded.ocrScriptProfile,
                        nuanceModeEnabled = loaded.nuanceModeEnabled,
                        showStatsBar = loaded.showStatsBar,
                        smartActionIconsEnabled = loaded.smartActionIconsEnabled,
                        defaultRedactionStyle = loaded.defaultRedactionStyle,
                        activeRedactionStyle = loaded.defaultRedactionStyle,
                        lensTextSelectionMode = loaded.lensTextSelectionMode
                    )
                }
                loaded
            } finally {
                prefsInitialized.complete(Unit)
            }

            // Populate UI statuses & language packs immediately without blocking on heavy 1.6 GB model init
            refreshOptionalModelStatuses(prefs.modelPaths, prefs.modelEnabled)
            refreshHardwareDiagnostics()
            refreshLanguagePacks()

            // Ensure target language offline pack is ready on first run
            launch {
                ensureTargetLanguageDownloaded(prefs.targetLanguageCode, silentIfOffline = true)
            }

            // Bind enabled lightweight offline models (MediaPipe LangID, LiteRT LaMa, MagicTouch, Decision Maker)
            launch(Dispatchers.IO) {
                val mpFile = localModelManager.getLocalFileIfInstalled(
                    OptionalModelKind.MEDIAPIPE_LANG_ID,
                    prefs.modelPaths[OptionalModelKind.MEDIAPIPE_LANG_ID]
                )
                if (mpFile != null && prefs.modelEnabled[OptionalModelKind.MEDIAPIPE_LANG_ID] == true) {
                    bindOptionalModelToEngine(OptionalModelKind.MEDIAPIPE_LANG_ID, mpFile)
                    refreshHardwareDiagnostics()
                }

                val lamaFile = localModelManager.getLocalFileIfInstalled(
                    OptionalModelKind.LITERT_LAMA_INPAINT,
                    prefs.modelPaths[OptionalModelKind.LITERT_LAMA_INPAINT]
                )
                if (lamaFile != null && prefs.modelEnabled[OptionalModelKind.LITERT_LAMA_INPAINT] == true) {
                    bindOptionalModelToEngine(OptionalModelKind.LITERT_LAMA_INPAINT, lamaFile)
                    refreshHardwareDiagnostics()
                }

                val segFile = localModelManager.getLocalFileIfInstalled(
                    OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER,
                    prefs.modelPaths[OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER]
                )
                if (segFile != null && prefs.modelEnabled[OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER] == true) {
                    bindOptionalModelToEngine(OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER, segFile)
                    refreshHardwareDiagnostics()
                }

                val decisionFile = localModelManager.getLocalFileIfInstalled(
                    OptionalModelKind.MEDIAPIPE_DECISION_MAKER,
                    prefs.modelPaths[OptionalModelKind.MEDIAPIPE_DECISION_MAKER]
                )
                if (decisionFile != null && prefs.modelEnabled[OptionalModelKind.MEDIAPIPE_DECISION_MAKER] == true) {
                    bindOptionalModelToEngine(OptionalModelKind.MEDIAPIPE_DECISION_MAKER, decisionFile)
                    refreshHardwareDiagnostics()
                }
            }

            // Register heavy 1.6 GB LiteRT-LM Gemma path lazily so startup never stalls or spikes RAM.
            // Only warm it up in the background if the user explicitly enabled Gemma.
            val lmFile = localModelManager.getLocalFileIfInstalled(
                OptionalModelKind.LITERT_LM_NUANCE,
                prefs.modelPaths[OptionalModelKind.LITERT_LM_NUANCE]
            )
            translationEngine.registerLiteRtLmModelPath(lmFile)
            if (lmFile != null && prefs.modelEnabled[OptionalModelKind.LITERT_LM_NUANCE] == true) {
                launch(Dispatchers.IO) {
                    bindOptionalModelToEngine(OptionalModelKind.LITERT_LM_NUANCE, lmFile)
                    refreshHardwareDiagnostics()
                }
            }
        }
    }

    fun setAppLanguage(language: AppLanguage) {
        viewModelScope.launch {
            prefsRepo.setAppLanguage(language)
            val uiLocale = AppLocaleHelper.resolveLocale(language)
            _uiState.update { state ->
                state.copy(
                    appLanguage = language,
                    targetLanguageName = displayNameForCode(state.targetLanguageCode, uiLocale)
                )
            }
            refreshLanguagePacks()
        }
    }

    fun setShowStatsBar(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setShowStatsBar(enabled)
            _uiState.update { it.copy(showStatsBar = enabled) }
        }
    }

    fun setSmartActionIconsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setSmartActionIconsEnabled(enabled)
            _uiState.update {
                it.copy(
                    smartActionIconsEnabled = enabled,
                    activeSmartActionType = if (enabled) it.activeSmartActionType else null
                )
            }
        }
    }

    fun selectSmartActionCluster(type: SmartActionType?) {
        _uiState.update { state ->
            val next = if (state.activeSmartActionType == type) null else type
            state.copy(activeSmartActionType = next)
        }
    }

    fun dismissSmartActionPopover() {
        _uiState.update { it.copy(activeSmartActionType = null) }
    }

    fun setDefaultRedactionStyle(style: RedactionStyle) {
        viewModelScope.launch {
            prefsRepo.setDefaultRedactionStyle(style)
            val wasInRedact = _uiState.value.imageStage == ImageStudioStage.REDACT
            _uiState.update {
                it.copy(
                    defaultRedactionStyle = style,
                    activeRedactionStyle = style
                )
            }
            if (wasInRedact) {
                renderCurrentRedactionPreview()
            }
        }
    }

    fun openModelManagerAt(kind: OptionalModelKind) {
        _uiState.update {
            it.copy(
                showModelManagerSheet = true,
                modelManagerScrollTarget = kind
            )
        }
        viewModelScope.launch {
            val prefs = prefsRepo.preferencesFlow.first()
            refreshOptionalModelStatuses(prefs.modelPaths, prefs.modelEnabled)
            refreshHardwareDiagnostics()
        }
    }

    fun openFreshLandingScreen() {
        clearLoadedImage()
        _uiState.update {
            it.copy(
                showLanguageSheet = false,
                showModelManagerSheet = false,
                showTextSelectionSheet = false,
                inspectedBlock = null,
                activeSmartActionType = null
            )
        }
    }

    fun setLensTextSelectionMode(mode: LensTextSelectionMode) {
        viewModelScope.launch {
            prefsRepo.setLensTextSelectionMode(mode)
            _uiState.update {
                it.copy(
                    lensTextSelectionMode = mode,
                    selectedLineIds = emptySet()
                )
            }
        }
    }

    fun toggleSplitWipe() {
        _uiState.update {
            it.copy(
                isSplitWipeEnabled = !it.isSplitWipeEnabled,
                splitWipeRatio = if (!it.isSplitWipeEnabled) 0.5f else it.splitWipeRatio
            )
        }
    }

    fun updateSplitWipeRatio(ratio: Float) {
        _uiState.update { it.copy(splitWipeRatio = ratio.coerceIn(0.05f, 0.95f)) }
    }

    fun openLanguageSheet() {
        _uiState.update { it.copy(showLanguageSheet = true) }
        viewModelScope.launch { refreshLanguagePacks() }
    }

    fun dismissLanguageSheet() {
        _uiState.update { it.copy(showLanguageSheet = false) }
    }

    fun openModelManagerSheet() {
        _uiState.update { it.copy(showModelManagerSheet = true, modelManagerScrollTarget = null) }
        viewModelScope.launch {
            val prefs = prefsRepo.preferencesFlow.first()
            refreshOptionalModelStatuses(prefs.modelPaths, prefs.modelEnabled)
            refreshHardwareDiagnostics()
        }
    }

    fun dismissModelManagerSheet() {
        _uiState.update { it.copy(showModelManagerSheet = false, modelManagerScrollTarget = null) }
    }

    fun consumeModelManagerScrollTarget() {
        _uiState.update { it.copy(modelManagerScrollTarget = null) }
    }

    fun inspectBlock(block: TranslatedOverlayBlock) {
        _uiState.update { it.copy(inspectedBlock = block) }
    }

    fun dismissBlockInspector() {
        _uiState.update { it.copy(inspectedBlock = null, isRefiningInspectedBlock = false) }
    }

    fun emitSnackbar(message: String) {
        _snackbarEvents.tryEmit(message)
    }

    /**
     * Handles an incoming image shared to OfflineLens (ACTION_SEND / ACTION_VIEW).
     * Opens directly in fast Detect-first Lens mode (OCR + QR detection + auto-repair).
     */
    fun handleSharedImage(uri: Uri) {
        pipeline.resetTracking()
        staticJob?.cancel()
        _uiState.update {
            it.copy(
                imageStage = ImageStudioStage.DETECT,
                isProcessingFrame = true,
                isSplitWipeEnabled = false,
                inspectedBlock = null,
                showLanguageSheet = false,
                showModelManagerSheet = false,
                showTextSelectionSheet = false
            )
        }
        staticJob = viewModelScope.launch {
            prefsInitialized.await()
            val packet = frameSourceManager.fromImageUri(uri, maxLongEdge = 1920)
            if (packet == null) {
                _uiState.update { it.copy(isProcessingFrame = false) }
                emitSnackbar(str(R.string.msg_decode_shared_failed))
                return@launch
            }
            runLensDetectionOnPacket(packet)
        }
    }

    fun onPhotoPicked(uri: Uri) {
        staticJob?.cancel()
        staticJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isProcessingFrame = true,
                    imageStage = ImageStudioStage.DETECT,
                    isSplitWipeEnabled = false,
                    showTextSelectionSheet = false
                )
            }
            prefsInitialized.await()
            val packet = frameSourceManager.fromImageUri(uri, maxLongEdge = 1920)
            if (packet == null) {
                _uiState.update { it.copy(isProcessingFrame = false) }
                emitSnackbar(str(R.string.msg_decode_selected_failed))
                return@launch
            }
            runLensDetectionOnPacket(packet)
        }
    }

    /**
     * Fast Google Lens-style default detection pass:
     * Runs Multi-Script OCR + Official ML Kit/OpenCV QR Detection (with silent multi-pass auto-repair)
     * in parallel, without running heavy translation or inpainting until the user taps Translate.
     */
    private suspend fun runLensDetectionOnPacket(packet: FramePacket) {
        if (packet.bitmap.isRecycled) {
            _uiState.update { it.copy(isProcessingFrame = false) }
            return
        }
        segmentJob?.cancel()
        segmentJob = null
        redactJob?.cancel()
        redactJob = null
        _uiState.update {
            it.copy(
                imageStage = ImageStudioStage.DETECT,
                isProcessingFrame = true,
                isSplitWipeEnabled = false,
                staticSourceBitmap = packet.bitmap,
                staticCompositedBitmap = null,
                staticCleanedBackground = null,
                staticBlocks = emptyList(),
                detectedLines = emptyList(),
                detectedParagraphs = emptyList(),
                selectedLineIds = emptySet(),
                detectedQrCodes = emptyList(),
                smartActionClusters = emptyList(),
                activeSmartActionType = null,
                inspectedBlock = null,
                segmentBrushMode = SegmentBrushMode.ADD,
                segmentStrokes = emptyList(),
                segmentPreviewOverlay = null,
                segmentCutoutBitmap = null,
                segmentCoveragePct = 0,
                isSegmenting = false,
                activeRedactionStyle = it.defaultRedactionStyle,
                redactedLineIds = emptySet(),
                redactedPreviewBitmap = null,
                isScanningPii = false,
                hasRunRedactAutoScanForCurrentImage = false
            )
        }
        try {
            val state = _uiState.value
            val startNs = System.nanoTime()
            val (ocrResult, qrCodes) = coroutineScope {
                val ocrDeferred = async {
                    pipeline.detectTextOnly(packet, state.ocrScriptProfile)
                }
                val qrDeferred = async {
                    qrDetectionEngine.detectQrCodes(
                        bitmap = packet.bitmap,
                        isOpenCvReady = inpaintEngine.isOpenCvInitialized
                    )
                }
                ocrDeferred.await() to qrDeferred.await()
            }
            val smartClusters = SmartEntityExtractor.extractClusters(
                lines = ocrResult.lines,
                qrCodes = qrCodes
            )
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            refreshHardwareDiagnostics()
            _uiState.update {
                it.copy(
                    isProcessingFrame = false,
                    imageStage = ImageStudioStage.DETECT,
                    staticSourceBitmap = packet.bitmap,
                    detectedLines = ocrResult.lines,
                    detectedParagraphs = ocrResult.paragraphTexts,
                    selectedLineIds = emptySet(),
                    detectedQrCodes = qrCodes,
                    smartActionClusters = smartClusters,
                    activeSmartActionType = null,
                    lastProcessingMs = elapsedMs
                )
            }
            val repairedCount = qrCodes.count { it.wasAutoRepaired }
            if (repairedCount > 0) {
                emitSnackbar(
                    if (repairedCount == 1) str(R.string.msg_qr_repaired_one)
                    else str(R.string.msg_qr_repaired_many, repairedCount)
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            _uiState.update { it.copy(isProcessingFrame = false) }
            emitSnackbar(
                str(R.string.msg_scan_failed, t.localizedMessage ?: str(R.string.msg_low_memory))
            )
        }
    }

    fun toggleDetectedLineSelection(lineId: Int) {
        _uiState.update { state ->
            val updated = if (lineId in state.selectedLineIds) {
                state.selectedLineIds - lineId
            } else {
                state.selectedLineIds + lineId
            }
            state.copy(selectedLineIds = updated)
        }
    }

    fun clearDetectedLineSelection() {
        _uiState.update { it.copy(selectedLineIds = emptySet()) }
    }

    fun openTextSelectionSheet() {
        _uiState.update { it.copy(showTextSelectionSheet = true) }
    }

    fun dismissTextSelectionSheet() {
        _uiState.update { it.copy(showTextSelectionSheet = false) }
    }

    fun enterCropRotateStage() {
        if (_uiState.value.staticSourceBitmap == null) return
        _uiState.update {
            it.copy(
                imageStage = ImageStudioStage.CROP_ROTATE,
                isSplitWipeEnabled = false,
                inspectedBlock = null,
                showTextSelectionSheet = false
            )
        }
    }

    fun cancelCropRotateStage() {
        val hasTranslation = _uiState.value.staticCompositedBitmap != null
        _uiState.update {
            it.copy(
                imageStage = if (hasTranslation) ImageStudioStage.TRANSLATE else ImageStudioStage.DETECT
            )
        }
    }

    fun applyCropAndRotate(croppedBitmap: Bitmap) {
        if (croppedBitmap.isRecycled) return
        staticJob?.cancel()
        staticJob = viewModelScope.launch {
            runLensDetectionOnPacket(
                FramePacket(
                    bitmap = croppedBitmap,
                    rotationDegrees = 0,
                    timestampMs = System.currentTimeMillis()
                )
            )
            emitSnackbar(str(R.string.msg_cropped_rescanned))
        }
    }

    fun switchImageToDetect() {
        _uiState.update {
            it.copy(
                imageStage = ImageStudioStage.DETECT,
                isSplitWipeEnabled = false,
                inspectedBlock = null
            )
        }
    }

    /**
     * Clears the currently loaded image and returns the workspace to the empty
     * photo picker and camera capture landing screen.
     */
    fun clearLoadedImage() {
        staticJob?.cancel()
        staticJob = null
        segmentJob?.cancel()
        segmentJob = null
        redactJob?.cancel()
        redactJob = null
        pipeline.resetTracking()
        _uiState.update {
            it.copy(
                imageStage = ImageStudioStage.DETECT,
                isProcessingFrame = false,
                isSplitWipeEnabled = false,
                staticSourceBitmap = null,
                staticCompositedBitmap = null,
                staticCleanedBackground = null,
                detectedLines = emptyList(),
                detectedParagraphs = emptyList(),
                selectedLineIds = emptySet(),
                detectedQrCodes = emptyList(),
                smartActionClusters = emptyList(),
                activeSmartActionType = null,
                staticBlocks = emptyList(),
                inspectedBlock = null,
                isRefiningInspectedBlock = false,
                showTextSelectionSheet = false,
                segmentBrushMode = SegmentBrushMode.ADD,
                segmentStrokes = emptyList(),
                segmentPreviewOverlay = null,
                segmentCutoutBitmap = null,
                segmentCoveragePct = 0,
                isSegmenting = false,
                redactedLineIds = emptySet(),
                redactedPreviewBitmap = null,
                isScanningPii = false,
                hasRunRedactAutoScanForCurrentImage = false,
                lastProcessingMs = 0L
            )
        }
    }

    fun switchImageToTranslate() {
        val state = _uiState.value
        val src = state.staticSourceBitmap
        if (src == null || src.isRecycled) return

        // If we already translated this exact bitmap for the current target language, flip instantly!
        if (state.staticCompositedBitmap != null && !state.staticCompositedBitmap.isRecycled) {
            _uiState.update { it.copy(imageStage = ImageStudioStage.TRANSLATE) }
            return
        }

        _uiState.update {
            it.copy(
                imageStage = ImageStudioStage.TRANSLATE,
                selectedLineIds = emptySet(),
                showTextSelectionSheet = false
            )
        }
        processStaticBitmap(src)
    }

    fun searchCurrentImageOnWeb() {
        val state = _uiState.value
        val bitmapToSearch = state.staticSourceBitmap ?: state.staticCompositedBitmap
        if (bitmapToSearch == null || bitmapToSearch.isRecycled) {
            emitSnackbar(str(R.string.msg_pick_photo_for_web_search))
            return
        }
        viewModelScope.launch {
            val result = mediaExportEngine.createShareablePngUri(bitmapToSearch, prefix = "OfflineLens_Search")
            result.onSuccess { uri ->
                _webSearchEvents.emit(WebSearchImageRequest(uri))
            }.onFailure {
                emitSnackbar(str(R.string.msg_prepare_web_search_failed))
            }
        }
    }

    // --- Interactive Object Segmentation (MediaPipe MagicTouch) ---

    fun openSegmentStage() {
        val state = _uiState.value
        val src = state.staticSourceBitmap
        if (src == null || src.isRecycled) return

        val segStatus = state.optionalModels.firstOrNull {
            it.kind == OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER
        }
        if (segStatus == null || !segStatus.isInstalled || !segStatus.isEnabled) {
            _uiState.update {
                it.copy(
                    showModelManagerSheet = true,
                    modelManagerScrollTarget = OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER
                )
            }
            viewModelScope.launch {
                val prefs = prefsRepo.preferencesFlow.first()
                refreshOptionalModelStatuses(prefs.modelPaths, prefs.modelEnabled)
                refreshHardwareDiagnostics()
            }
            emitSnackbar(str(R.string.msg_segmenter_download_needed))
            return
        }

        _uiState.update {
            it.copy(
                imageStage = ImageStudioStage.SEGMENT,
                isSplitWipeEnabled = false,
                inspectedBlock = null,
                showTextSelectionSheet = false,
                selectedLineIds = emptySet()
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            if (!interactiveSegmenterEngine.isReady) {
                val prefs = prefsRepo.preferencesFlow.first()
                val segFile = localModelManager.getLocalFileIfInstalled(
                    OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER,
                    prefs.modelPaths[OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER]
                )
                if (segFile != null) {
                    bindOptionalModelToEngine(OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER, segFile)
                    refreshHardwareDiagnostics()
                }
            }
            if (interactiveSegmenterEngine.isReady && !src.isRecycled) {
                interactiveSegmenterEngine.pinImage(src)
            }
        }
    }

    fun setSegmentBrushMode(mode: SegmentBrushMode) {
        _uiState.update { it.copy(segmentBrushMode = mode) }
    }

    fun addSegmentStroke(stroke: SegmentUserStroke, glowColorArgb: Int) {
        if (stroke.points.isEmpty()) return
        val updated = _uiState.value.segmentStrokes + stroke
        _uiState.update { it.copy(segmentStrokes = updated) }
        runInteractiveSegmentation(updated, glowColorArgb)
    }

    fun undoLastSegmentStroke(glowColorArgb: Int) {
        val current = _uiState.value.segmentStrokes
        if (current.isEmpty()) return
        val updated = current.dropLast(1)
        if (updated.isEmpty()) {
            clearSegmentStrokes()
        } else {
            _uiState.update { it.copy(segmentStrokes = updated) }
            runInteractiveSegmentation(updated, glowColorArgb)
        }
    }

    fun clearSegmentStrokes() {
        segmentJob?.cancel()
        segmentJob = null
        _uiState.update {
            it.copy(
                segmentStrokes = emptyList(),
                segmentPreviewOverlay = null,
                segmentCutoutBitmap = null,
                segmentCoveragePct = 0,
                isSegmenting = false
            )
        }
    }

    private fun runInteractiveSegmentation(
        strokes: List<SegmentUserStroke>,
        glowColorArgb: Int
    ) {
        val src = _uiState.value.staticSourceBitmap
        if (src == null || src.isRecycled) return

        segmentJob?.cancel()
        segmentJob = viewModelScope.launch {
            _uiState.update { it.copy(isSegmenting = true) }
            try {
                if (!interactiveSegmenterEngine.isReady) {
                    val prefs = prefsRepo.preferencesFlow.first()
                    val segFile = localModelManager.getLocalFileIfInstalled(
                        OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER,
                        prefs.modelPaths[OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER]
                    )
                    if (segFile != null && prefs.modelEnabled[OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER] == true) {
                        bindOptionalModelToEngine(OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER, segFile)
                        refreshHardwareDiagnostics()
                    }
                }
                val output = interactiveSegmenterEngine.segment(
                    sourceBitmap = src,
                    strokes = strokes,
                    glowColorArgb = glowColorArgb
                )
                if (output != null) {
                    _uiState.update {
                        it.copy(
                            isSegmenting = false,
                            segmentPreviewOverlay = output.previewOverlayBitmap,
                            segmentCutoutBitmap = output.cutoutBitmap,
                            segmentCoveragePct = (output.foregroundRatio * 100f).roundToInt().coerceIn(1, 100),
                            lastProcessingMs = output.processingTimeMs
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            isSegmenting = false,
                            segmentPreviewOverlay = null,
                            segmentCutoutBitmap = null,
                            segmentCoveragePct = 0
                        )
                    }
                    if (strokes.any { it.brushMode == SegmentBrushMode.ADD }) {
                        emitSnackbar(str(R.string.msg_no_object_found))
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update { it.copy(isSegmenting = false) }
                emitSnackbar(
                    str(R.string.msg_segment_failed, t.localizedMessage ?: str(R.string.msg_unknown_error))
                )
            }
        }
    }

    fun copyCurrentCutoutToClipboard() {
        val cutout = _uiState.value.segmentCutoutBitmap
        if (cutout == null || cutout.isRecycled) {
            emitSnackbar(str(R.string.msg_no_cutout_yet))
            return
        }
        viewModelScope.launch {
            val result = mediaExportEngine.createShareablePngUri(cutout, prefix = "OfflineLens_Cutout")
            result.onSuccess { uri ->
                _clipboardImageEvents.emit(
                    ClipboardImageRequest(
                        uri = uri,
                        label = str(R.string.stage_segment)
                    )
                )
            }.onFailure {
                emitSnackbar(str(R.string.msg_cutout_copy_failed))
            }
        }
    }

    fun exportCurrentCutoutPng() {
        val cutout = _uiState.value.segmentCutoutBitmap
        if (cutout == null || cutout.isRecycled) {
            emitSnackbar(str(R.string.msg_no_cutout_yet))
            return
        }
        viewModelScope.launch {
            val result = mediaExportEngine.saveBitmapAsPng(cutout, prefix = "OfflineLens_Cutout")
            result.onSuccess { fileName -> emitSnackbar(str(R.string.msg_saved_png_file, fileName)) }
                .onFailure {
                    emitSnackbar(
                        str(
                            R.string.msg_png_export_failed,
                            it.localizedMessage ?: str(R.string.msg_unknown_error)
                        )
                    )
                }
        }
    }

    fun shareCurrentCutoutPng() {
        val cutout = _uiState.value.segmentCutoutBitmap
        if (cutout == null || cutout.isRecycled) {
            emitSnackbar(str(R.string.msg_no_cutout_yet))
            return
        }
        viewModelScope.launch {
            val result = mediaExportEngine.createShareablePngUri(cutout, prefix = "OfflineLens_Cutout")
            result.onSuccess { uri ->
                _shareEvents.emit(
                    ShareMediaRequest(
                        uri = uri,
                        mimeType = "image/png",
                        chooserTitle = str(R.string.chooser_share_cutout)
                    )
                )
            }.onFailure {
                emitSnackbar(
                    str(
                        R.string.msg_prepare_share_failed,
                        it.localizedMessage ?: str(R.string.msg_unknown_error)
                    )
                )
            }
        }
    }

    // --- Privacy Redact Studio (Instant Regex + Optional MediaPipe Decision Maker AI) ---

    fun openRedactStage() {
        val state = _uiState.value
        val src = state.staticSourceBitmap
        if (src == null || src.isRecycled) return

        val shouldRunAutoScan = false // !state.hasRunRedactAutoScanForCurrentImage
        _uiState.update {
            it.copy(
                imageStage = ImageStudioStage.REDACT,
                isSplitWipeEnabled = false,
                inspectedBlock = null,
                showTextSelectionSheet = false,
                selectedLineIds = emptySet(),
                activeSmartActionType = null,
                activeRedactionStyle = it.defaultRedactionStyle
            )
        }

        if (shouldRunAutoScan) {
            runPrivacyAutoScan(announceResult = true)
        } else {
            renderCurrentRedactionPreview()
        }
    }

    fun runPrivacyAutoScan(announceResult: Boolean = true) {
        val state = _uiState.value
        val src = state.staticSourceBitmap
        if (src == null || src.isRecycled) return
        val lines = state.detectedLines
        if (lines.isEmpty()) {
            _uiState.update {
                it.copy(
                    redactedLineIds = emptySet(),
                    redactedPreviewBitmap = src,
                    hasRunRedactAutoScanForCurrentImage = true,
                    isScanningPii = false
                )
            }
            if (announceResult) {
                emitSnackbar(str(R.string.label_no_text_detected))
            }
            return
        }

        redactJob?.cancel()
        redactJob = viewModelScope.launch {
            val startNs = System.nanoTime()
            // Stage 1: Instant zero-download offline regex PII detection
            val regexFlagged = RegexPiiDetector.detectSensitiveLines(lines)
            val initialIds = regexFlagged.keys.toSet()

            val initialPreview = PrivacyRedactionRenderer.renderRedactedBitmap(
                sourceBitmap = src,
                linesToRedact = lines.filter { it.trackingId in initialIds },
                style = _uiState.value.activeRedactionStyle,
                isOpenCvReady = inpaintEngine.isOpenCvInitialized
            )
            val regexMs = (System.nanoTime() - startNs) / 1_000_000L
            _uiState.update {
                it.copy(
                    redactedLineIds = initialIds,
                    redactedPreviewBitmap = initialPreview,
                    hasRunRedactAutoScanForCurrentImage = true,
                    lastProcessingMs = regexMs
                )
            }

            // Stage 2: Optional MediaPipe Decision Maker AI semantic PII scan (names, addresses, IDs, secrets)
            val decisionStatus = _uiState.value.optionalModels.firstOrNull {
                it.kind == OptionalModelKind.MEDIAPIPE_DECISION_MAKER
            }
            val shouldRunAi = decisionStatus?.isInstalled == true && decisionStatus.isEnabled
            if (shouldRunAi) {
                _uiState.update { it.copy(isScanningPii = true) }
                try {
                    if (!decisionMakerPrivacyEngine.isReady) {
                        val prefs = prefsRepo.preferencesFlow.first()
                        val modelFile = localModelManager.getLocalFileIfInstalled(
                            OptionalModelKind.MEDIAPIPE_DECISION_MAKER,
                            prefs.modelPaths[OptionalModelKind.MEDIAPIPE_DECISION_MAKER]
                        )
                        if (modelFile != null) {
                            bindOptionalModelToEngine(OptionalModelKind.MEDIAPIPE_DECISION_MAKER, modelFile)
                            refreshHardwareDiagnostics()
                        }
                    }
                    if (decisionMakerPrivacyEngine.isReady) {
                        val aiFlagged = decisionMakerPrivacyEngine.detectSemanticPiiLines(
                            lines = lines,
                            alreadyFlaggedIds = initialIds
                        )
                        val combinedIds = _uiState.value.redactedLineIds + aiFlagged.keys
                        val finalPreview = PrivacyRedactionRenderer.renderRedactedBitmap(
                            sourceBitmap = src,
                            linesToRedact = lines.filter { it.trackingId in combinedIds },
                            style = _uiState.value.activeRedactionStyle,
                            isOpenCvReady = inpaintEngine.isOpenCvInitialized
                        )
                        val totalMs = (System.nanoTime() - startNs) / 1_000_000L
                        _uiState.update {
                            it.copy(
                                redactedLineIds = combinedIds,
                                redactedPreviewBitmap = finalPreview,
                                isScanningPii = false,
                                lastProcessingMs = totalMs
                            )
                        }
                    } else {
                        _uiState.update { it.copy(isScanningPii = false) }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    _uiState.update { it.copy(isScanningPii = false) }
                }
            }

            if (announceResult) {
                val totalFlagged = _uiState.value.redactedLineIds.size
                emitSnackbar(
                    when (totalFlagged) {
                        0 -> str(R.string.msg_redact_auto_none)
                        1 -> str(R.string.msg_redact_auto_found_one)
                        else -> str(R.string.msg_redact_auto_found_many, totalFlagged)
                    }
                )
            }
        }
    }

    fun toggleLineRedaction(lineId: Int) {
        _uiState.update { state ->
            val updated = if (lineId in state.redactedLineIds) {
                state.redactedLineIds - lineId
            } else {
                state.redactedLineIds + lineId
            }
            state.copy(redactedLineIds = updated)
        }
        renderCurrentRedactionPreview()
    }

    fun selectActiveRedactionStyle(style: RedactionStyle) {
        _uiState.update { it.copy(activeRedactionStyle = style) }
        renderCurrentRedactionPreview()
    }

    fun clearAllRedactions() {
        redactJob?.cancel()
        val src = _uiState.value.staticSourceBitmap
        _uiState.update {
            it.copy(
                redactedLineIds = emptySet(),
                redactedPreviewBitmap = src,
                isScanningPii = false
            )
        }
    }

    private fun renderCurrentRedactionPreview() {
        val state = _uiState.value
        val src = state.staticSourceBitmap
        if (src == null || src.isRecycled) return
        val activeIds = state.redactedLineIds
        val activeStyle = state.activeRedactionStyle
        val lines = state.detectedLines.filter { it.trackingId in activeIds }

        redactJob?.cancel()
        redactJob = viewModelScope.launch {
            val startNs = System.nanoTime()
            val preview = PrivacyRedactionRenderer.renderRedactedBitmap(
                sourceBitmap = src,
                linesToRedact = lines,
                style = activeStyle,
                isOpenCvReady = inpaintEngine.isOpenCvInitialized
            )
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            _uiState.update {
                it.copy(
                    redactedPreviewBitmap = preview,
                    lastProcessingMs = elapsedMs
                )
            }
        }
    }

    fun copyCurrentRedactedPngToClipboard() {
        val target = _uiState.value.redactedPreviewBitmap ?: _uiState.value.staticSourceBitmap
        if (target == null || target.isRecycled) {
            emitSnackbar(str(R.string.msg_redacted_copy_failed))
            return
        }
        viewModelScope.launch {
            val result = mediaExportEngine.createShareablePngUri(target, prefix = "OfflineLens_Redacted")
            result.onSuccess { uri ->
                _clipboardImageEvents.emit(
                    ClipboardImageRequest(
                        uri = uri,
                        label = str(R.string.stage_redact),
                        successMessage = str(R.string.msg_redacted_copied_clipboard),
                        failureMessage = str(R.string.msg_redacted_copy_failed)
                    )
                )
            }.onFailure {
                emitSnackbar(str(R.string.msg_redacted_copy_failed))
            }
        }
    }

    fun exportCurrentRedactedPng() {
        val target = _uiState.value.redactedPreviewBitmap ?: _uiState.value.staticSourceBitmap
        if (target == null || target.isRecycled) {
            emitSnackbar(str(R.string.msg_no_image_to_save))
            return
        }
        viewModelScope.launch {
            val result = mediaExportEngine.saveBitmapAsPng(target, prefix = "OfflineLens_Redacted")
            result.onSuccess { fileName -> emitSnackbar(str(R.string.msg_saved_png_file, fileName)) }
                .onFailure {
                    emitSnackbar(
                        str(
                            R.string.msg_png_export_failed,
                            it.localizedMessage ?: str(R.string.msg_unknown_error)
                        )
                    )
                }
        }
    }

    fun shareCurrentRedactedPng() {
        val target = _uiState.value.redactedPreviewBitmap ?: _uiState.value.staticSourceBitmap
        if (target == null || target.isRecycled) {
            emitSnackbar(str(R.string.msg_no_image_to_share))
            return
        }
        viewModelScope.launch {
            val result = mediaExportEngine.createShareablePngUri(target, prefix = "OfflineLens_Redacted")
            result.onSuccess { uri ->
                _shareEvents.emit(
                    ShareMediaRequest(
                        uri = uri,
                        mimeType = "image/png",
                        chooserTitle = str(R.string.chooser_share_redacted)
                    )
                )
            }.onFailure {
                emitSnackbar(
                    str(
                        R.string.msg_prepare_share_failed,
                        it.localizedMessage ?: str(R.string.msg_unknown_error)
                    )
                )
            }
        }
    }

    private fun processStaticBitmap(bitmap: Bitmap) {
        if (bitmap.isRecycled) return
        staticJob?.cancel()
        staticJob = viewModelScope.launch {
            processStaticPacket(
                FramePacket(
                    bitmap = bitmap,
                    rotationDegrees = 0,
                    timestampMs = System.currentTimeMillis()
                )
            )
        }
    }

    private suspend fun processStaticPacket(packet: FramePacket) {
        if (packet.bitmap.isRecycled) {
            _uiState.update { it.copy(isProcessingFrame = false) }
            return
        }
        _uiState.update {
            it.copy(
                imageStage = ImageStudioStage.TRANSLATE,
                isProcessingFrame = true,
                staticSourceBitmap = packet.bitmap,
                staticCompositedBitmap = null,
                staticCleanedBackground = null,
                staticBlocks = emptyList(),
                inspectedBlock = null
            )
        }
        try {
            val state = _uiState.value
            val result = pipeline.processFrame(
                packet = packet,
                targetLanguageCode = state.targetLanguageCode,
                scriptProfile = state.ocrScriptProfile,
                nuanceModeEnabled = state.nuanceModeEnabled,
                bakeFullBitmap = true
            )
            refreshHardwareDiagnostics()
            _uiState.update {
                it.copy(
                    isProcessingFrame = false,
                    imageStage = ImageStudioStage.TRANSLATE,
                    staticSourceBitmap = result.sourceBitmap,
                    staticCompositedBitmap = result.compositedBitmap,
                    staticCleanedBackground = result.cleanedBackground,
                    staticBlocks = result.blocks,
                    lastProcessingMs = result.processingTimeMs,
                    activeInpaintBackend = result.inpaintBackend
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            _uiState.update { it.copy(isProcessingFrame = false) }
            emitSnackbar(
                str(R.string.msg_process_failed, t.localizedMessage ?: str(R.string.msg_low_memory))
            )
        }
    }

    fun reprocessCurrentActiveScene() {
        val state = _uiState.value
        val bmp = state.staticSourceBitmap?.takeIf { !it.isRecycled } ?: return
        when (state.imageStage) {
            ImageStudioStage.TRANSLATE -> processStaticBitmap(bmp)
            ImageStudioStage.DETECT -> {
                // Invalidate stale cached translation so next Translate tap uses new language/model settings
                _uiState.update {
                    it.copy(
                        staticCompositedBitmap = null,
                        staticCleanedBackground = null,
                        staticBlocks = emptyList()
                    )
                }
                staticJob?.cancel()
                staticJob = viewModelScope.launch {
                    runLensDetectionOnPacket(
                        FramePacket(
                            bitmap = bmp,
                            rotationDegrees = 0,
                            timestampMs = System.currentTimeMillis()
                        )
                    )
                }
            }
            ImageStudioStage.CROP_ROTATE -> Unit
            ImageStudioStage.SEGMENT -> {
                if (!interactiveSegmenterEngine.isReady) {
                    clearSegmentStrokes()
                    switchImageToDetect()
                }
            }
            ImageStudioStage.REDACT -> {
                runPrivacyAutoScan(announceResult = false)
            }
        }
    }

    fun exportCurrentTranslatedPng() {
        val targetBitmap = _uiState.value.staticCompositedBitmap ?: _uiState.value.staticSourceBitmap
        if (targetBitmap == null || targetBitmap.isRecycled) {
            emitSnackbar(str(R.string.msg_no_image_to_save))
            return
        }
        viewModelScope.launch {
            val result = mediaExportEngine.saveBitmapAsPng(targetBitmap)
            result.onSuccess { fileName -> emitSnackbar(str(R.string.msg_saved_png_file, fileName)) }
                .onFailure {
                    emitSnackbar(
                        str(
                            R.string.msg_png_export_failed,
                            it.localizedMessage ?: str(R.string.msg_unknown_error)
                        )
                    )
                }
        }
    }

    fun shareCurrentTranslatedPng() {
        val targetBitmap = _uiState.value.staticCompositedBitmap ?: _uiState.value.staticSourceBitmap
        if (targetBitmap == null || targetBitmap.isRecycled) {
            emitSnackbar(str(R.string.msg_no_image_to_share))
            return
        }
        viewModelScope.launch {
            val result = mediaExportEngine.createShareablePngUri(targetBitmap)
            result.onSuccess { uri ->
                _shareEvents.emit(
                    ShareMediaRequest(
                        uri = uri,
                        mimeType = "image/png",
                        chooserTitle = str(R.string.chooser_share_image)
                    )
                )
            }.onFailure {
                emitSnackbar(
                    str(
                        R.string.msg_prepare_share_failed,
                        it.localizedMessage ?: str(R.string.msg_unknown_error)
                    )
                )
            }
        }
    }

    // --- Target Language & Offline ML Kit Language Pack Management ---

    fun selectTargetLanguage(code: String) {
        viewModelScope.launch {
            prefsRepo.setTargetLanguage(code)
            translationEngine.clearResultCache()
            _uiState.update {
                it.copy(
                    targetLanguageCode = code,
                    targetLanguageName = displayNameForCode(code, currentUiLocale()),
                    showLanguageSheet = false
                )
            }
            ensureTargetLanguageDownloaded(code, silentIfOffline = false)
            reprocessCurrentActiveScene()
        }
    }

    fun downloadLanguagePack(code: String) {
        viewModelScope.launch {
            markLanguagePackDownloading(code, true)
            val result = translationEngine.downloadLanguagePack(code)
            markLanguagePackDownloading(code, false)
            refreshLanguagePacks()
            val langName = displayNameForCode(code, currentUiLocale())
            result.onSuccess {
                emitSnackbar(str(R.string.msg_lang_pack_downloaded, langName))
                if (code == _uiState.value.targetLanguageCode) {
                    _uiState.update { it.copy(isTargetPackOfflineReady = true) }
                    reprocessCurrentActiveScene()
                }
            }.onFailure {
                emitSnackbar(str(R.string.msg_lang_pack_download_failed, langName))
            }
        }
    }

    fun deleteLanguagePack(code: String) {
        viewModelScope.launch {
            translationEngine.deleteLanguagePack(code)
            refreshLanguagePacks()
            emitSnackbar(str(R.string.msg_lang_pack_removed, displayNameForCode(code, currentUiLocale())))
        }
    }

    fun downloadCommonLanguagePacks() {
        val common = listOf(
            TranslateLanguage.ENGLISH,
            TranslateLanguage.SPANISH,
            TranslateLanguage.FRENCH,
            TranslateLanguage.GERMAN,
            TranslateLanguage.JAPANESE,
            TranslateLanguage.CHINESE,
            TranslateLanguage.KOREAN,
            TranslateLanguage.PORTUGUESE
        )
        viewModelScope.launch {
            emitSnackbar(str(R.string.msg_downloading_common_packs))
            var okCount = 0
            for (code in common) {
                markLanguagePackDownloading(code, true)
                val res = translationEngine.downloadLanguagePack(code)
                markLanguagePackDownloading(code, false)
                if (res.isSuccess) okCount++
            }
            refreshLanguagePacks()
            emitSnackbar(str(R.string.msg_common_packs_ready, okCount))
        }
    }

    private suspend fun ensureTargetLanguageDownloaded(code: String, silentIfOffline: Boolean) {
        val packs = translationEngine.getAllLanguagePacks(currentUiLocale())
        val alreadyInstalled = packs.any { it.code == code && it.isDownloaded }
        if (alreadyInstalled) {
            _uiState.update { it.copy(isTargetPackOfflineReady = true, isDownloadingTargetPack = false) }
            return
        }
        _uiState.update { it.copy(isDownloadingTargetPack = true) }
        val result = translationEngine.downloadLanguagePack(code)
        refreshLanguagePacks()
        _uiState.update {
            it.copy(
                isDownloadingTargetPack = false,
                isTargetPackOfflineReady = result.isSuccess
            )
        }
        if (result.isSuccess && !silentIfOffline) {
            emitSnackbar(str(R.string.msg_lang_pack_ready, displayNameForCode(code, currentUiLocale())))
        }
    }

    private fun markLanguagePackDownloading(code: String, downloading: Boolean) {
        _uiState.update { state ->
            state.copy(
                languagePacks = state.languagePacks.map { pack ->
                    if (pack.code == code) pack.copy(isDownloading = downloading) else pack
                }
            )
        }
    }

    private suspend fun refreshLanguagePacks() {
        val packs = translationEngine.getAllLanguagePacks(currentUiLocale())
        val targetReady = packs.any { it.code == _uiState.value.targetLanguageCode && it.isDownloaded }
        _uiState.update {
            it.copy(
                languagePacks = packs,
                isTargetPackOfflineReady = targetReady
            )
        }
    }

    // --- OCR Script, Nuance Mode & Block Inspector ---

    fun selectOcrScriptProfile(profile: OcrScriptProfile) {
        viewModelScope.launch {
            prefsRepo.setOcrScriptProfile(profile)
            pipeline.resetTracking()
            _uiState.update { it.copy(ocrScriptProfile = profile) }
            reprocessCurrentActiveScene()
        }
    }

    fun setNuanceModeEnabled(enabled: Boolean) {
        setOptionalModelEnabled(OptionalModelKind.LITERT_LM_NUANCE, enabled)
    }

    /**
     * Enables or disables an individual downloaded optional AI model without deleting its file.
     * Disabling immediately unloads the native runtime from RAM/GPU so live AR stays smooth.
     */
    fun setOptionalModelEnabled(kind: OptionalModelKind, enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setModelEnabled(kind, enabled)
            updateOptionalModelStatus(kind) {
                it.copy(isEnabled = enabled, isSwitching = true, errorMessage = null)
            }
            if (kind == OptionalModelKind.LITERT_LM_NUANCE) {
                translationEngine.clearResultCache()
                _uiState.update { it.copy(nuanceModeEnabled = enabled) }
            } else if (kind == OptionalModelKind.MEDIAPIPE_LANG_ID) {
                translationEngine.clearResultCache()
            }

            val prefs = prefsRepo.preferencesFlow.first()
            val file = localModelManager.getLocalFileIfInstalled(kind, prefs.modelPaths[kind])

            val modelName = modelDisplayName(kind)
            if (enabled) {
                if (file == null) {
                    prefsRepo.setModelEnabled(kind, false)
                    if (kind == OptionalModelKind.LITERT_LM_NUANCE) {
                        _uiState.update { it.copy(nuanceModeEnabled = false) }
                    }
                    updateOptionalModelStatus(kind) { it.copy(isEnabled = false, isSwitching = false) }
                    emitSnackbar(str(R.string.msg_model_download_first, modelName))
                    return@launch
                }
                val bound = bindOptionalModelToEngine(kind, file)
                updateOptionalModelStatus(kind) {
                    it.copy(
                        isEnabled = bound,
                        isSwitching = false,
                        errorMessage = if (bound) null else str(R.string.msg_model_init_failed, modelName)
                    )
                }
                if (!bound) {
                    prefsRepo.setModelEnabled(kind, false)
                    if (kind == OptionalModelKind.LITERT_LM_NUANCE) {
                        _uiState.update { it.copy(nuanceModeEnabled = false) }
                    }
                }
                val latestPrefs = prefsRepo.preferencesFlow.first()
                refreshOptionalModelStatuses(latestPrefs.modelPaths, latestPrefs.modelEnabled)
                refreshHardwareDiagnostics()
                if (bound) {
                    emitSnackbar(str(R.string.msg_model_enabled, modelName))
                    reprocessCurrentActiveScene()
                }
            } else {
                unloadOptionalModelRuntime(kind)
                updateOptionalModelStatus(kind) { it.copy(isEnabled = false, isSwitching = false) }
                val latestPrefs = prefsRepo.preferencesFlow.first()
                refreshOptionalModelStatuses(latestPrefs.modelPaths, latestPrefs.modelEnabled)
                refreshHardwareDiagnostics()
                emitSnackbar(str(R.string.msg_model_disabled, modelName))
                reprocessCurrentActiveScene()
            }
        }
    }

    /**
     * 1-tap toggle to disable/unload all downloaded optional models for maximum live AR FPS,
     * or re-enable all downloaded optional models at once.
     */
    fun setAllInstalledModelsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setAllModelsEnabled(enabled)
            translationEngine.clearResultCache()

            val prefs = prefsRepo.preferencesFlow.first()
            val installedByKind = OptionalModelKind.entries.associateWith { kind ->
                localModelManager.getLocalFileIfInstalled(kind, prefs.modelPaths[kind])
            }
            val lmInstalled = installedByKind[OptionalModelKind.LITERT_LM_NUANCE] != null
            _uiState.update { it.copy(nuanceModeEnabled = enabled && lmInstalled) }

            OptionalModelKind.entries.forEach { kind ->
                if (installedByKind[kind] != null) {
                    updateOptionalModelStatus(kind) {
                        it.copy(isEnabled = enabled, isSwitching = true, errorMessage = null)
                    }
                }
            }

            if (enabled) {
                OptionalModelKind.entries.forEach { kind ->
                    val file = installedByKind[kind]
                    if (file != null) {
                        val bound = bindOptionalModelToEngine(kind, file)
                        if (!bound) {
                            prefsRepo.setModelEnabled(kind, false)
                            if (kind == OptionalModelKind.LITERT_LM_NUANCE) {
                                _uiState.update { it.copy(nuanceModeEnabled = false) }
                            }
                        }
                        updateOptionalModelStatus(kind) { it.copy(isEnabled = bound, isSwitching = false) }
                    }
                }
            } else {
                OptionalModelKind.entries.forEach { kind ->
                    unloadOptionalModelRuntime(kind)
                    updateOptionalModelStatus(kind) { it.copy(isEnabled = false, isSwitching = false) }
                }
            }

            val latestPrefs = prefsRepo.preferencesFlow.first()
            refreshOptionalModelStatuses(latestPrefs.modelPaths, latestPrefs.modelEnabled)
            refreshHardwareDiagnostics()
            emitSnackbar(
                if (enabled) {
                    str(R.string.msg_all_models_enabled)
                } else {
                    str(R.string.msg_all_models_disabled)
                }
            )
            reprocessCurrentActiveScene()
        }
    }

    fun refineSelectedBlockWithNuance() {
        val block = _uiState.value.inspectedBlock ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isRefiningInspectedBlock = true) }
            val activeBlocks = _uiState.value.staticBlocks
            val sceneContext = activeBlocks
                .distinctBy { it.paragraphGroupId }
                .joinToString("\n") { it.paragraphOriginalText }

            val result = translationEngine.refineBlockWithNuance(
                originalText = block.paragraphOriginalText,
                sourceLang = block.sourceLanguage,
                targetLang = block.targetLanguage,
                surroundingContext = sceneContext
            )
            result.onSuccess { refinedParagraph ->
                applyRefinedParagraphToCurrentMode(block, refinedParagraph)
                emitSnackbar(str(R.string.msg_paragraph_refined))
            }.onFailure { err ->
                _uiState.update { it.copy(isRefiningInspectedBlock = false) }
                emitSnackbar(err.localizedMessage ?: str(R.string.msg_litert_lm_not_loaded))
            }
        }
    }

    private fun applyRefinedParagraphToCurrentMode(
        targetBlock: TranslatedOverlayBlock,
        refinedParagraph: String
    ) {
        fun updateList(blocks: List<TranslatedOverlayBlock>): Pair<List<TranslatedOverlayBlock>, TranslatedOverlayBlock> {
            val siblings = blocks
                .filter { it.paragraphGroupId == targetBlock.paragraphGroupId }
                .sortedBy { it.lineIndexInParagraph }
            val syntheticLines = siblings.map {
                DetectedTextLine(
                    trackingId = it.trackingId,
                    text = it.originalText,
                    cornerPoints = it.cornerPoints,
                    boundingBox = it.boundingBox
                )
            }
            val splitLines = ParagraphContextGrouper.splitTranslationAcrossLines(
                translatedFull = refinedParagraph,
                originalLines = syntheticLines
            )
            val splitById = siblings.mapIndexed { idx, sib ->
                sib.trackingId to splitLines.getOrElse(idx) { "" }
            }.toMap()

            val updatedList = blocks.map { item ->
                if (item.paragraphGroupId == targetBlock.paragraphGroupId) {
                    item.copy(
                        translatedText = splitById[item.trackingId] ?: item.translatedText,
                        paragraphTranslatedText = refinedParagraph,
                        backend = TranslationBackend.LITERT_LM
                    )
                } else {
                    item
                }
            }
            val updatedInspected = updatedList.firstOrNull { it.trackingId == targetBlock.trackingId }
                ?: targetBlock.copy(
                    paragraphTranslatedText = refinedParagraph,
                    backend = TranslationBackend.LITERT_LM
                )
            return updatedList to updatedInspected
        }

        _uiState.update { state ->
            val (newList, newInspected) = updateList(state.staticBlocks)
            val recomposed = state.staticCleanedBackground?.let {
                pipeline.recomposeWithUpdatedBlock(it, newList)
            } ?: state.staticCompositedBitmap
            state.copy(
                staticBlocks = newList,
                staticCompositedBitmap = recomposed,
                inspectedBlock = newInspected,
                isRefiningInspectedBlock = false
            )
        }
    }

    // --- Easy 1-Tap Downloads & SAF Imports for Optional Local AI Models ---

    fun downloadOptionalModel(kind: OptionalModelKind, customUrl: String? = null) {
        modelDownloadJobs[kind]?.cancel()
        modelDownloadJobs[kind] = viewModelScope.launch {
            updateOptionalModelStatus(kind) {
                it.copy(isDownloading = true, downloadProgress = 0f, errorMessage = null)
            }
            val result = localModelManager.downloadModel(kind, customUrl) { progress ->
                updateOptionalModelStatus(kind) {
                    it.copy(isDownloading = true, downloadProgress = progress)
                }
            }
            result.onSuccess { file ->
                prefsRepo.setModelPath(kind, file.absolutePath)
                prefsRepo.setModelEnabled(kind, true)
                if (kind == OptionalModelKind.LITERT_LM_NUANCE) {
                    _uiState.update { it.copy(nuanceModeEnabled = true) }
                }
                val bound = bindOptionalModelToEngine(kind, file)
                if (!bound) {
                    prefsRepo.setModelEnabled(kind, false)
                    if (kind == OptionalModelKind.LITERT_LM_NUANCE) {
                        _uiState.update { it.copy(nuanceModeEnabled = false) }
                    }
                }
                updateOptionalModelStatus(kind) {
                    it.copy(isDownloading = false, downloadProgress = 1f)
                }
                val prefs = prefsRepo.preferencesFlow.first()
                refreshOptionalModelStatuses(prefs.modelPaths, prefs.modelEnabled)
                refreshHardwareDiagnostics()
                val modelName = modelDisplayName(kind)
                if (bound) {
                    emitSnackbar(str(R.string.msg_model_downloaded_enabled, modelName))
                    reprocessCurrentActiveScene()
                } else {
                    updateOptionalModelStatus(kind) {
                        it.copy(
                            isDownloading = false,
                            errorMessage = str(R.string.msg_model_format_rejected)
                        )
                    }
                }
            }.onFailure { err ->
                if (err !is CancellationException) {
                    updateOptionalModelStatus(kind) {
                        it.copy(
                            isDownloading = false,
                            downloadProgress = 0f,
                            errorMessage = err.localizedMessage ?: str(R.string.msg_download_failed_generic)
                        )
                    }
                    emitSnackbar(str(R.string.msg_download_failed_for, modelDisplayName(kind)))
                } else {
                    updateOptionalModelStatus(kind) {
                        it.copy(isDownloading = false, downloadProgress = 0f)
                    }
                }
            }
        }
    }

    fun cancelOptionalModelDownload(kind: OptionalModelKind) {
        localModelManager.cancelDownload(kind)
        modelDownloadJobs.remove(kind)?.cancel()
        updateOptionalModelStatus(kind) {
            it.copy(isDownloading = false, downloadProgress = 0f)
        }
    }

    fun importOptionalModelFromUri(kind: OptionalModelKind, uri: Uri) {
        viewModelScope.launch {
            updateOptionalModelStatus(kind) {
                it.copy(isDownloading = true, downloadProgress = -1f, errorMessage = null)
            }
            val result = localModelManager.importModelFromUri(kind, uri)
            result.onSuccess { file ->
                prefsRepo.setModelPath(kind, file.absolutePath)
                prefsRepo.setModelEnabled(kind, true)
                if (kind == OptionalModelKind.LITERT_LM_NUANCE) {
                    _uiState.update { it.copy(nuanceModeEnabled = true) }
                }
                val bound = bindOptionalModelToEngine(kind, file)
                if (!bound) {
                    prefsRepo.setModelEnabled(kind, false)
                    if (kind == OptionalModelKind.LITERT_LM_NUANCE) {
                        _uiState.update { it.copy(nuanceModeEnabled = false) }
                    }
                }
                updateOptionalModelStatus(kind) {
                    it.copy(isDownloading = false, downloadProgress = 1f)
                }
                val prefs = prefsRepo.preferencesFlow.first()
                refreshOptionalModelStatuses(prefs.modelPaths, prefs.modelEnabled)
                refreshHardwareDiagnostics()
                val modelName = modelDisplayName(kind)
                if (bound) {
                    emitSnackbar(str(R.string.msg_model_imported_enabled, modelName))
                    reprocessCurrentActiveScene()
                } else {
                    updateOptionalModelStatus(kind) {
                        it.copy(
                            isDownloading = false,
                            errorMessage = str(R.string.msg_model_import_init_failed, modelName)
                        )
                    }
                }
            }.onFailure { err ->
                updateOptionalModelStatus(kind) {
                    it.copy(
                        isDownloading = false,
                        errorMessage = err.localizedMessage ?: str(R.string.msg_import_failed_generic)
                    )
                }
            }
        }
    }

    fun removeOptionalModel(kind: OptionalModelKind) {
        viewModelScope.launch {
            val prefs = prefsRepo.preferencesFlow.first()
            localModelManager.removeModel(kind, prefs.modelPaths[kind])
            prefsRepo.setModelPath(kind, null)
            if (kind == OptionalModelKind.LITERT_LM_NUANCE) {
                prefsRepo.setModelEnabled(kind, false)
                _uiState.update { it.copy(nuanceModeEnabled = false) }
            }
            bindOptionalModelToEngine(kind, null)
            val updated = prefsRepo.preferencesFlow.first()
            refreshOptionalModelStatuses(updated.modelPaths, updated.modelEnabled)
            refreshHardwareDiagnostics()
            emitSnackbar(str(R.string.msg_model_removed_fallback, modelDisplayName(kind)))
            reprocessCurrentActiveScene()
        }
    }

    private suspend fun bindOptionalModelToEngine(kind: OptionalModelKind, file: File?): Boolean {
        return when (kind) {
            OptionalModelKind.MEDIAPIPE_LANG_ID ->
                translationEngine.configureMediaPipeLanguageDetector(file)
            OptionalModelKind.LITERT_LAMA_INPAINT ->
                liteRtInpaintEngine.loadModel(file)
            OptionalModelKind.LITERT_LM_NUANCE ->
                translationEngine.configureLiteRtLmModel(file)
            OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER ->
                interactiveSegmenterEngine.loadModel(file)
            OptionalModelKind.MEDIAPIPE_DECISION_MAKER ->
                decisionMakerPrivacyEngine.loadModel(file)
        }
    }

    private suspend fun unloadOptionalModelRuntime(kind: OptionalModelKind) {
        when (kind) {
            OptionalModelKind.MEDIAPIPE_LANG_ID ->
                translationEngine.configureMediaPipeLanguageDetector(null)
            OptionalModelKind.LITERT_LAMA_INPAINT ->
                liteRtInpaintEngine.loadModel(null)
            OptionalModelKind.LITERT_LM_NUANCE ->
                translationEngine.unloadLiteRtLmRuntime()
            OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER ->
                interactiveSegmenterEngine.unload()
            OptionalModelKind.MEDIAPIPE_DECISION_MAKER ->
                decisionMakerPrivacyEngine.unload()
        }
    }

    private fun updateOptionalModelStatus(
        kind: OptionalModelKind,
        transform: (OptionalModelStatus) -> OptionalModelStatus
    ) {
        _uiState.update { state ->
            state.copy(
                optionalModels = state.optionalModels.map { status ->
                    if (status.kind == kind) transform(status) else status
                }
            )
        }
    }

    private fun refreshOptionalModelStatuses(
        savedPaths: Map<OptionalModelKind, String>,
        enabledMap: Map<OptionalModelKind, Boolean>
    ) {
        _uiState.update { state ->
            state.copy(
                optionalModels = OptionalModelKind.entries.map { kind ->
                    val existing = state.optionalModels.firstOrNull { it.kind == kind }
                    val file = localModelManager.getLocalFileIfInstalled(kind, savedPaths[kind])
                    val prefEnabled = enabledMap[kind] ?: (kind != OptionalModelKind.LITERT_LM_NUANCE)
                    OptionalModelStatus(
                        kind = kind,
                        localPath = file?.absolutePath,
                        isInstalled = file != null,
                        isEnabled = file != null && prefEnabled,
                        isSwitching = existing?.isSwitching == true,
                        fileSizeBytes = file?.length() ?: 0L,
                        isDownloading = existing?.isDownloading == true,
                        downloadProgress = existing?.downloadProgress ?: 0f,
                        errorMessage = existing?.errorMessage
                    )
                }
            )
        }
    }

    private fun refreshHardwareDiagnostics() {
        _uiState.update {
            it.copy(
                hardwareDiagnostics = HardwareDiagnostics(
                    openCvReady = inpaintEngine.isOpenCvInitialized,
                    openClNativeLoaded = OpenClNativeBridge.isNativeLibraryLoaded,
                    openClGpuReady = inpaintEngine.isOpenClGpuAvailable,
                    openClDeviceInfo = inpaintEngine.openClDeviceSummary,
                    liteRtInpaintReady = liteRtInpaintEngine.isReady,
                    liteRtAccelerator = liteRtInpaintEngine.acceleratorStatus,
                    liteRtLmInstalled = translationEngine.isLiteRtLmInstalled,
                    liteRtLmReady = translationEngine.isLiteRtLmReady,
                    mediaPipeLangIdReady = translationEngine.isMediaPipeLangIdReady,
                    interactiveSegmenterReady = interactiveSegmenterEngine.isReady,
                    decisionMakerReady = decisionMakerPrivacyEngine.isReady
                )
            )
        }
    }

    private fun displayNameForCode(
        code: String,
        displayLocale: Locale = currentUiLocale()
    ): String {
        val locale = Locale.forLanguageTag(code)
        val name = locale.getDisplayLanguage(displayLocale)
        return name.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(displayLocale) else it.toString()
        }.ifBlank { code.uppercase(Locale.ROOT) }
    }

    override fun onCleared() {
        super.onCleared()
        segmentJob?.cancel()
        redactJob?.cancel()
        modelDownloadJobs.values.forEach { it.cancel() }
        interactiveSegmenterEngine.close()
        decisionMakerPrivacyEngine.close()
        qrDetectionEngine.close()
        pipeline.close()
    }
}
