package io.github.panictitan.offlinelens.domain.model

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF

enum class ImageStudioStage {
    DETECT,
    TRANSLATE,
    SEGMENT,
    REDACT,
    CROP_ROTATE
}

enum class RedactionStyle {
    BLUR,
    BLACK_BAR,
    PIXELATE
}

enum class RedactionSource {
    REGEX,
    AI_DECISION,
    MANUAL
}

data class RedactedLineInfo(
    val lineId: Int,
    val source: RedactionSource,
    val reasonTag: String = ""
)

enum class SmartActionType {
    WIFI,
    URL,
    PHONE,
    EMAIL,
    ADDRESS,
    DATE
}

data class SmartActionItem(
    val id: String,
    val type: SmartActionType,
    val displayValue: String,
    val actionValue: String,
    val secondaryLabel: String? = null,
    val sourceRect: RectF
)

data class SmartActionCluster(
    val type: SmartActionType,
    val items: List<SmartActionItem>,
    val anchorRect: RectF
)

enum class SegmentBrushMode {
    ADD,
    ERASE
}

data class SegmentStrokePoint(
    val x: Float,
    val y: Float
)

data class SegmentUserStroke(
    val points: List<SegmentStrokePoint>,
    val brushMode: SegmentBrushMode
)

enum class AppLanguage(val languageTag: String?) {
    SYSTEM(null),
    ENGLISH("en"),
    PORTUGUESE_BR("pt-BR")
}

enum class LensTextSelectionMode(val label: String, val subtitle: String) {
    TAP_AND_SHEET(
        label = "Tap & Sheet (Default)",
        subtitle = "Tap highlighted lines on the image to select, or open the full text sheet"
    ),
    DIRECT_OVERLAY(
        label = "Lens Direct Select",
        subtitle = "Invisible text layer over the photo so you can long-press and drag native Android selection handles directly on the image"
    )
}

enum class QrContentType(val label: String) {
    URL("Link"),
    WIFI("Wi-Fi"),
    EMAIL("Email"),
    PHONE("Phone"),
    TEXT("QR Code")
}

data class DetectedQrCode(
    val id: Int,
    val rawValue: String,
    val displayValue: String,
    val contentType: QrContentType,
    val boundingBox: RectF,
    val cornerPoints: List<PointF>,
    val wasAutoRepaired: Boolean = false,
    val repairPassLabel: String? = null
)

enum class OcrScriptProfile(val label: String) {
    AUTO("Auto Multi-Script"),
    LATIN("Latin"),
    CHINESE("Chinese"),
    JAPANESE("Japanese"),
    KOREAN("Korean"),
    DEVANAGARI("Devanagari")
}

enum class TranslationBackend(val label: String) {
    ML_KIT("ML Kit Offline"),
    LITERT_LM("LiteRT-LM Nuance")
}

enum class InpaintBackend(val label: String) {
    SOLID_FILL("Solid-Fill Fast"),
    OPENCL_GPU("OpenCL GPU"),
    OPENCV_TELEA("OpenCV Telea"),
    LITERT_GPU_LAMA("LiteRT GPU LaMa"),
    ANDROID_FALLBACK("Canvas Inpaint")
}

enum class TextAlignment {
    LEFT,
    CENTER,
    RIGHT
}

enum class DetectedFontFamily(val label: String) {
    SANS_SERIF("Sans-Serif"),
    SERIF("Serif"),
    MONOSPACE("Monospace")
}

data class DetectedTextStyle(
    val fontFamily: DetectedFontFamily = DetectedFontFamily.SANS_SERIF,
    val fontWeight: Int = 400,
    val isItalic: Boolean = false,
    val slantDegrees: Float = 0f,
    val strokeWidthRatio: Float = 0.12f,
    val confidence: Float = 0f
) {
    val weightLabel: String
        get() = when {
            fontWeight >= 800 -> "ExtraBold"
            fontWeight >= 700 -> "Bold"
            fontWeight >= 600 -> "SemiBold"
            fontWeight >= 500 -> "Medium"
            fontWeight <= 350 -> "Light"
            else -> "Regular"
        }

    val summaryLabel: String
        get() = buildString {
            append(fontFamily.label)
            append(" • ")
            append(weightLabel)
            if (isItalic) {
                append(" • Italic")
                if (slantDegrees >= 4f) {
                    append(" (${slantDegrees.toInt()}°)")
                }
            }
        }
}

data class FramePacket(
    val bitmap: Bitmap,
    val rotationDegrees: Int = 0,
    val timestampMs: Long = System.currentTimeMillis()
)

data class DetectedTextLine(
    val trackingId: Int,
    val text: String,
    val cornerPoints: List<PointF>,
    val boundingBox: RectF,
    val languageCode: String = "und",
    val languageConfidence: Float = 0f,
    val scriptProfile: OcrScriptProfile = OcrScriptProfile.LATIN,
    val blockIndex: Int = -1,
    val paragraphGroupId: Int = -1,
    val alignment: TextAlignment = TextAlignment.LEFT,
    val paragraphLeftEdge: Float = boundingBox.left,
    val paragraphRightEdge: Float = boundingBox.right
)

data class SampledRegionColors(
    val foregroundArgb: Int,
    val backgroundArgb: Int,
    val backgroundVariance: Int,
    val strokeDensity: Float = 0.28f
) {
    /**
     * Only truly flat/uniform surfaces (memes, clean signs, slides) use solid-fill fast path;
     * subtle gradients and textured photo backgrounds route to LiteRT GPU LaMa / OpenCL / OpenCV Telea.
     */
    val isSolidBackground: Boolean
        get() = backgroundVariance <= 115
}

data class TranslatedOverlayBlock(
    val trackingId: Int,
    val originalText: String,
    val translatedText: String,
    val sourceLanguage: String,
    val targetLanguage: String,
    val languageConfidence: Float,
    val cornerPoints: List<PointF>,
    val boundingBox: RectF,
    val foregroundColor: Int,
    val backgroundColor: Int,
    val backgroundVariance: Int,
    val isSolidBackground: Boolean,
    val backend: TranslationBackend,
    val paragraphGroupId: Int = trackingId,
    val paragraphOriginalText: String = originalText,
    val paragraphTranslatedText: String = translatedText,
    val alignment: TextAlignment = TextAlignment.LEFT,
    val strokeDensity: Float = 0.28f,
    val paragraphLeftEdge: Float = boundingBox.left,
    val paragraphRightEdge: Float = boundingBox.right,
    val lineIndexInParagraph: Int = 0,
    val lineCountInParagraph: Int = 1,
    val textStyle: DetectedTextStyle = DetectedTextStyle()
)

data class LanguagePackItem(
    val code: String,
    val displayName: String,
    val isDownloaded: Boolean = false,
    val isDownloading: Boolean = false
)

enum class OptionalModelKind(
    val prefKey: String,
    val displayName: String,
    val subtitle: String,
    val defaultFileName: String,
    val defaultUrl: String,
    val sizeHint: String,
    val fileExtension: String
) {
    MEDIAPIPE_LANG_ID(
        prefKey = "mediapipe_lang_id_path",
        displayName = "MediaPipe Language Detector",
        subtitle = "Ensemble backup when ML Kit confidence < 0.75 (110+ languages)",
        defaultFileName = "language_detector.tflite",
        defaultUrl = "https://storage.googleapis.com/mediapipe-models/language_detector/language_detector/float32/latest/language_detector.tflite",
        sizeHint = "~315 KB",
        fileExtension = ".tflite"
    ),
    LITERT_LAMA_INPAINT(
        prefKey = "litert_lama_inpaint_path",
        displayName = "LaMa Neural Inpainting (LiteRT GPU)",
        subtitle = "High-precision 512x512 neural texture removal for complex static photos",
        defaultFileName = "lama_512_fp16.tflite",
        defaultUrl = "https://huggingface.co/Dineshsoudagar/big-lama-512-LiteRT/resolve/main/lama_512_fp16.tflite",
        sizeHint = "~104 MB",
        fileExtension = ".tflite"
    ),
    LITERT_LM_NUANCE(
        prefKey = "litert_lm_nuance_path",
        displayName = "Gemma LiteRT-LM (Nuance Mode)",
        subtitle = "On-device context-aware translation for menus, idioms & multi-line signs",
        defaultFileName = "gemma-4-E2B-it.litertlm",
        defaultUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
        sizeHint = "~1.6 GB",
        fileExtension = ".litertlm"
    ),
    MEDIAPIPE_INTERACTIVE_SEGMENTER(
        prefKey = "mediapipe_interactive_segmenter_path",
        displayName = "MagicTouch Interactive Segmenter",
        subtitle = "On-device tap & brush object cutout for transparent PNG stickers and clipboard copy",
        defaultFileName = "interactive_segmentation.task",
        defaultUrl = "https://storage.googleapis.com/mediapipe-models/interactive_segmenter_v2/magic_touch/int8/1/interactive_segmentation.task",
        sizeHint = "~17 MB",
        fileExtension = ".task"
    ),
    MEDIAPIPE_DECISION_MAKER(
        prefKey = "mediapipe_decision_maker_path",
        displayName = "Privacy Decision AI (EmbeddingGemma 2)",
        subtitle = "On-device semantic PII detection for names, addresses & secrets in Privacy Redact mode",
        defaultFileName = "embeddinggemma-2-text-270m.litertlm",
        defaultUrl = "https://huggingface.co/litert-community/embeddinggemma-2-text-270m-litert-lm/resolve/main/embeddinggemma-2-text-270m.litertlm",
        sizeHint = "~165 MB",
        fileExtension = ".litertlm"
    )
}

data class OptionalModelStatus(
    val kind: OptionalModelKind,
    val localPath: String? = null,
    val isInstalled: Boolean = false,
    val isEnabled: Boolean = false,
    val isSwitching: Boolean = false,
    val fileSizeBytes: Long = 0L,
    val isDownloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val errorMessage: String? = null
)

data class HardwareDiagnostics(
    val openCvReady: Boolean = false,
    val openClNativeLoaded: Boolean = false,
    val openClGpuReady: Boolean = false,
    val openClDeviceInfo: String = "OpenCV CPU Fallback",
    val liteRtInpaintReady: Boolean = false,
    val liteRtAccelerator: String = "Standby (OpenCV Telea)",
    val liteRtLmInstalled: Boolean = false,
    val liteRtLmReady: Boolean = false,
    val mediaPipeLangIdReady: Boolean = false,
    val interactiveSegmenterReady: Boolean = false,
    val decisionMakerReady: Boolean = false
)
