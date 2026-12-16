package io.github.panictitan.offlinelens.ui

import android.app.StatusBarManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon as AndroidIcon
import android.net.Uri
import android.os.Build
import android.provider.CalendarContract
import androidx.activity.compose.BackHandler
import androidx.core.content.ContextCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.panictitan.offlinelens.MainActivity
import io.github.panictitan.offlinelens.R
import io.github.panictitan.offlinelens.domain.model.ImageStudioStage
import io.github.panictitan.offlinelens.domain.model.OptionalModelKind
import io.github.panictitan.offlinelens.domain.model.SmartActionItem
import io.github.panictitan.offlinelens.domain.model.SmartActionType
import io.github.panictitan.offlinelens.domain.model.TranslationBackend
import io.github.panictitan.offlinelens.qs.OfflineLensTileService
import io.github.panictitan.offlinelens.ui.components.BlockInspectorSheet
import io.github.panictitan.offlinelens.ui.components.ImageModeView
import io.github.panictitan.offlinelens.ui.components.LanguagePickerSheet
import io.github.panictitan.offlinelens.ui.components.ModelManagerSheet
import io.github.panictitan.offlinelens.ui.components.TextSelectionSheet
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Primary Edge-to-Edge Material 3 OfflineLens Studio Screen.
 * Dedicated offline Google Lens-style visual scanner & translator with:
 * - Detect-first OCR & official ML Kit/OpenCV QR scanning (with silent auto-repair)
 * - Configurable text selection modes (Tap & Sheet default, or Lens Direct Overlay)
 * - Interactive Crop & Rotate, Chrome Visual Web Search, and On-Demand Offline Translation
 * - Optional processing stats telemetry pill (hidden by default; toggleable in Settings)
 */
@Composable
fun TranslatorScreen(
    viewModel: TranslatorViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var isViewportZoomModified by remember(uiState.staticSourceBitmap, uiState.imageStage) {
        mutableStateOf(false)
    }
    var resetZoomTrigger by remember { mutableIntStateOf(0) }
    val webSearchChooserTitle = stringResource(R.string.chooser_search_image_web)
    val msgCopiedQr = stringResource(R.string.msg_copied_qr)
    val msgCopiedQrRepaired = stringResource(R.string.msg_copied_qr_repaired)
    val msgCopiedAllText = stringResource(R.string.msg_copied_all_text)
    val msgNoBrowser = stringResource(R.string.msg_no_browser)
    val msgNoShareApp = stringResource(R.string.msg_no_share_app)
    val msgNoBrowserImageSearch = stringResource(R.string.msg_no_browser_image_search)
    val msgCutoutCopiedClipboard = stringResource(R.string.msg_cutout_copied_clipboard)
    val msgCutoutCopyFailed = stringResource(R.string.msg_cutout_copy_failed)
    val msgSmartActionNoApp = stringResource(R.string.msg_smart_action_no_app)
    val appNameLabel = stringResource(R.string.app_name)
    val msgQsTileAdded = stringResource(R.string.msg_qs_tile_added)
    val msgQsTileAlreadyAdded = stringResource(R.string.msg_qs_tile_already_added)
    val msgQsTileNotAdded = stringResource(R.string.msg_qs_tile_not_added)

    fun copyTextToClipboard(text: String, feedbackMessage: String) {
        if (text.isBlank()) return
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("OfflineLens", text))
        viewModel.emitSnackbar(feedbackMessage)
    }

    fun openQrUrlSafely(rawUrl: String) {
        val trimmed = rawUrl.trim()
        val normalized = when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("www.", ignoreCase = true) -> "https://$trimmed"
            else -> null
        }
        if (normalized == null) {
            copyTextToClipboard(trimmed, msgCopiedQr)
            return
        }
        val uri = runCatching { Uri.parse(normalized) }.getOrNull()
        val scheme = uri?.scheme?.lowercase(Locale.ROOT)
        if (uri == null || (scheme != "http" && scheme != "https")) {
            copyTextToClipboard(trimmed, msgCopiedQr)
            return
        }
        runCatching {
            val viewIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
            }
            context.startActivity(viewIntent)
        }.onFailure {
            viewModel.emitSnackbar(msgNoBrowser)
        }
    }

    fun copySmartAction(item: SmartActionItem) {
        val textToCopy = item.actionValue.ifBlank { item.displayValue }
        val feedback = context.getString(R.string.msg_smart_action_copied, item.displayValue)
        copyTextToClipboard(textToCopy, feedback)
    }

    fun executeSmartAction(item: SmartActionItem) {
        viewModel.dismissSmartActionPopover()
        when (item.type) {
            SmartActionType.WIFI -> copySmartAction(item)
            SmartActionType.URL -> openQrUrlSafely(item.actionValue)
            SmartActionType.PHONE -> {
                val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(item.actionValue)}"))
                runCatching { context.startActivity(dialIntent) }
                    .onFailure { viewModel.emitSnackbar(msgSmartActionNoApp) }
            }
            SmartActionType.EMAIL -> {
                val mailIntent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${Uri.encode(item.actionValue)}"))
                runCatching { context.startActivity(mailIntent) }
                    .onFailure { viewModel.emitSnackbar(msgSmartActionNoApp) }
            }
            SmartActionType.ADDRESS -> {
                val mapIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(item.actionValue)}"))
                runCatching { context.startActivity(mapIntent) }
                    .onFailure { viewModel.emitSnackbar(msgSmartActionNoApp) }
            }
            SmartActionType.DATE -> {
                val calIntent = Intent(Intent.ACTION_INSERT).apply {
                    data = CalendarContract.Events.CONTENT_URI
                    putExtra(CalendarContract.Events.TITLE, item.displayValue)
                    parseDateToMillis(item.actionValue)?.let { startMs ->
                        putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
                        putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
                    }
                }
                runCatching { context.startActivity(calIntent) }
                    .onFailure { viewModel.emitSnackbar(msgSmartActionNoApp) }
            }
        }
    }

    fun requestAddQuickSettingsTile() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val statusBarManager = context.getSystemService(StatusBarManager::class.java)
        if (statusBarManager == null) {
            viewModel.emitSnackbar(msgQsTileNotAdded)
            return
        }
        val componentName = ComponentName(context, OfflineLensTileService::class.java)
        val tileIcon = AndroidIcon.createWithResource(context, R.drawable.ic_qs_offlinelens)
        runCatching {
            statusBarManager.requestAddTileService(
                componentName,
                appNameLabel,
                tileIcon,
                ContextCompat.getMainExecutor(context)
            ) { resultCode ->
                val message = when (resultCode) {
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> msgQsTileAdded
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> msgQsTileAlreadyAdded
                    else -> msgQsTileNotAdded
                }
                viewModel.emitSnackbar(message)
            }
        }.onFailure {
            viewModel.emitSnackbar(msgQsTileNotAdded)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.snackbarEvents.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    LaunchedEffect(context, msgNoShareApp) {
        viewModel.shareEvents.collect { req ->
            runCatching {
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = req.mimeType
                    putExtra(Intent.EXTRA_STREAM, req.uri)
                    clipData = ClipData.newRawUri(req.chooserTitle, req.uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(sendIntent, req.chooserTitle).apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        putExtra(
                            Intent.EXTRA_EXCLUDE_COMPONENTS,
                            arrayOf(ComponentName(context, MainActivity::class.java))
                        )
                    }
                }
                context.startActivity(chooser)
            }.onFailure {
                viewModel.emitSnackbar(msgNoShareApp)
            }
        }
    }

    // Search Image on Web via Chrome visual search intent (with safe fallback chain)
    LaunchedEffect(context, webSearchChooserTitle, msgNoBrowserImageSearch) {
        viewModel.webSearchEvents.collect { req ->
            launchChromeImageSearch(
                context = context,
                imageUri = req.uri,
                chooserTitle = webSearchChooserTitle,
                failureMessage = msgNoBrowserImageSearch,
                onFailure = { viewModel.emitSnackbar(it) }
            )
        }
    }

    // Copy transparent PNG cutout to Android clipboard via FileProvider ClipData.newUri
    LaunchedEffect(context, msgCutoutCopiedClipboard, msgCutoutCopyFailed) {
        viewModel.clipboardImageEvents.collect { req ->
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val copied = runCatching {
                val clip = ClipData.newUri(context.contentResolver, req.label, req.uri)
                clipboard?.setPrimaryClip(clip)
                clipboard != null
            }.getOrDefault(false)
            viewModel.emitSnackbar(
                if (copied) {
                    req.successMessage ?: msgCutoutCopiedClipboard
                } else {
                    req.failureMessage ?: msgCutoutCopyFailed
                }
            )
        }
    }

    // Layered BackHandler (later enabled handlers take precedence):
    // 1. Detect stage with a loaded image removes the image and returns to the Pick/Take Photo screen
    //    (on the empty Pick/Take Photo screen no BackHandler is active, so Back exits the app normally)
    // 2. Detect stage with an open Smart Action popover dismisses the popover first
    // 3. Translate, Segment, or Redact stage returns to Detect stage
    // 4. Crop & Rotate stage cancels back to the previous stage
    BackHandler(
        enabled = uiState.imageStage == ImageStudioStage.DETECT &&
            (uiState.staticSourceBitmap != null || uiState.isProcessingFrame)
    ) {
        viewModel.clearLoadedImage()
    }
    BackHandler(
        enabled = uiState.imageStage == ImageStudioStage.DETECT &&
            uiState.activeSmartActionType != null
    ) {
        viewModel.dismissSmartActionPopover()
    }
    BackHandler(enabled = uiState.imageStage == ImageStudioStage.TRANSLATE) {
        viewModel.switchImageToDetect()
    }
    BackHandler(enabled = uiState.imageStage == ImageStudioStage.SEGMENT) {
        viewModel.switchImageToDetect()
    }
    BackHandler(enabled = uiState.imageStage == ImageStudioStage.REDACT) {
        viewModel.switchImageToDetect()
    }
    BackHandler(enabled = uiState.imageStage == ImageStudioStage.CROP_ROTATE) {
        viewModel.cancelCropRotateStage()
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = 8.dp)
            )
        },
        modifier = modifier.fillMaxSize()
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
        ) {
            ImageModeView(
                uiState = uiState,
                compositor = viewModel.compositor,
                onPhotoPicked = viewModel::onPhotoPicked,
                onSplitWipeRatioChange = viewModel::updateSplitWipeRatio,
                onBlockTapped = viewModel::inspectBlock,
                onToggleLineSelection = viewModel::toggleDetectedLineSelection,
                onClearLineSelection = viewModel::clearDetectedLineSelection,
                onOpenTextSelection = viewModel::openTextSelectionSheet,
                onCopyText = { text, feedback -> copyTextToClipboard(text, feedback) },
                onCopyQrCode = { qr ->
                    copyTextToClipboard(
                        qr.rawValue,
                        if (qr.wasAutoRepaired) msgCopiedQrRepaired else msgCopiedQr
                    )
                },
                onOpenQrUrl = { url -> openQrUrlSafely(url) },
                onSelectSmartActionCluster = viewModel::selectSmartActionCluster,
                onDismissSmartActionPopover = viewModel::dismissSmartActionPopover,
                onExecuteSmartAction = ::executeSmartAction,
                onCopySmartAction = ::copySmartAction,
                onEnterCropRotate = viewModel::enterCropRotateStage,
                onApplyCropRotate = viewModel::applyCropAndRotate,
                onCancelCropRotate = viewModel::cancelCropRotateStage,
                onSwitchToTranslate = viewModel::switchImageToTranslate,
                onSwitchToDetect = viewModel::switchImageToDetect,
                onOpenSegment = viewModel::openSegmentStage,
                onSelectSegmentBrushMode = viewModel::setSegmentBrushMode,
                onAddSegmentStroke = viewModel::addSegmentStroke,
                onUndoSegmentStroke = viewModel::undoLastSegmentStroke,
                onClearSegmentStrokes = viewModel::clearSegmentStrokes,
                onCopySegmentCutout = viewModel::copyCurrentCutoutToClipboard,
                onSaveSegmentCutoutPng = viewModel::exportCurrentCutoutPng,
                onShareSegmentCutout = viewModel::shareCurrentCutoutPng,
                onOpenRedact = viewModel::openRedactStage,
                onToggleLineRedaction = viewModel::toggleLineRedaction,
                onSelectRedactionStyle = viewModel::selectActiveRedactionStyle,
                onAutoDetectPii = { viewModel.runPrivacyAutoScan(announceResult = true) },
                onClearRedactions = viewModel::clearAllRedactions,
                onOpenDecisionMakerSettings = {
                    viewModel.openModelManagerAt(OptionalModelKind.MEDIAPIPE_DECISION_MAKER)
                },
                onCopyRedactedPng = viewModel::copyCurrentRedactedPngToClipboard,
                onSaveRedactedPng = viewModel::exportCurrentRedactedPng,
                onShareRedactedPng = viewModel::shareCurrentRedactedPng,
                onOpenModelManager = viewModel::openModelManagerSheet,
                onSearchWeb = viewModel::searchCurrentImageOnWeb,
                onExportPng = viewModel::exportCurrentTranslatedPng,
                onSharePng = viewModel::shareCurrentTranslatedPng,
                onZoomStateChanged = { modified -> isViewportZoomModified = modified },
                resetZoomTrigger = resetZoomTrigger,
                onMessage = viewModel::emitSnackbar
            )

            // Floating Top Control & Optional Stats Bar (hidden during full-screen Crop & Rotate / Segment / Redact)
            if (uiState.imageStage != ImageStudioStage.CROP_ROTATE &&
                uiState.imageStage != ImageStudioStage.SEGMENT &&
                uiState.imageStage != ImageStudioStage.REDACT
            ) {
                TopOpticalControlBar(
                    uiState = uiState,
                    showResetZoom = isViewportZoomModified && uiState.staticSourceBitmap != null,
                    onResetZoom = {
                        resetZoomTrigger++
                        isViewportZoomModified = false
                    },
                    onOpenLanguagePicker = viewModel::openLanguageSheet,
                    onToggleSplitWipe = viewModel::toggleSplitWipe,
                    onOpenModelManager = viewModel::openModelManagerSheet,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
        }
    }

    // Modal Bottom Sheets
    if (uiState.showTextSelectionSheet) {
        val paragraphs = remember(uiState.detectedParagraphs, uiState.detectedLines) {
            if (uiState.detectedParagraphs.isNotEmpty()) {
                uiState.detectedParagraphs
            } else {
                uiState.detectedLines.map { it.text }.filter { it.isNotBlank() }
            }
        }
        TextSelectionSheet(
            paragraphs = paragraphs,
            onCopyAll = {
                val allText = paragraphs.joinToString("\n\n")
                if (allText.isNotBlank()) {
                    copyTextToClipboard(allText, msgCopiedAllText)
                }
            },
            onTranslateImage = viewModel::switchImageToTranslate,
            onDismiss = viewModel::dismissTextSelectionSheet
        )
    }

    if (uiState.showLanguageSheet) {
        LanguagePickerSheet(
            targetLanguageCode = uiState.targetLanguageCode,
            languagePacks = uiState.languagePacks,
            onSelectLanguage = viewModel::selectTargetLanguage,
            onDownloadLanguage = viewModel::downloadLanguagePack,
            onDeleteLanguage = viewModel::deleteLanguagePack,
            onDownloadCommonPacks = viewModel::downloadCommonLanguagePacks,
            onDismiss = viewModel::dismissLanguageSheet
        )
    }

    if (uiState.showModelManagerSheet) {
        ModelManagerSheet(
            appLanguage = uiState.appLanguage,
            diagnostics = uiState.hardwareDiagnostics,
            ocrScriptProfile = uiState.ocrScriptProfile,
            nuanceModeEnabled = uiState.nuanceModeEnabled,
            showStatsBar = uiState.showStatsBar,
            smartActionIconsEnabled = uiState.smartActionIconsEnabled,
            defaultRedactionStyle = uiState.defaultRedactionStyle,
            lensTextSelectionMode = uiState.lensTextSelectionMode,
            optionalModels = uiState.optionalModels,
            scrollTarget = uiState.modelManagerScrollTarget,
            onScrollTargetConsumed = viewModel::consumeModelManagerScrollTarget,
            onSelectAppLanguage = viewModel::setAppLanguage,
            onToggleShowStatsBar = viewModel::setShowStatsBar,
            onToggleSmartActionIcons = viewModel::setSmartActionIconsEnabled,
            onSelectDefaultRedactionStyle = viewModel::setDefaultRedactionStyle,
            onRequestAddQuickSettingsTile = ::requestAddQuickSettingsTile,
            onSelectTextSelectionMode = viewModel::setLensTextSelectionMode,
            onSelectScriptProfile = viewModel::selectOcrScriptProfile,
            onToggleModelEnabled = viewModel::setOptionalModelEnabled,
            onSetAllModelsEnabled = viewModel::setAllInstalledModelsEnabled,
            onDownloadModel = viewModel::downloadOptionalModel,
            onCancelDownload = viewModel::cancelOptionalModelDownload,
            onImportModelUri = viewModel::importOptionalModelFromUri,
            onRemoveModel = viewModel::removeOptionalModel,
            onDismiss = viewModel::dismissModelManagerSheet
        )
    }

    uiState.inspectedBlock?.let { block ->
        BlockInspectorSheet(
            block = block,
            isRefining = uiState.isRefiningInspectedBlock,
            isLiteRtLmAvailable = uiState.nuanceModeEnabled &&
                (uiState.hardwareDiagnostics.liteRtLmReady || uiState.hardwareDiagnostics.liteRtLmInstalled),
            onCopySuccess = { msg -> viewModel.emitSnackbar(msg) },
            onRefineWithNuance = viewModel::refineSelectedBlockWithNuance,
            onDismiss = viewModel::dismissBlockInspector
        )
    }
}

/**
 * Launches Chrome (or Google Lens / system chooser fallback) with an ACTION_SEND image intent
 * so the browser handles visual web image search directly.
 */
private fun launchChromeImageSearch(
    context: Context,
    imageUri: Uri,
    chooserTitle: String,
    failureMessage: String,
    onFailure: (String) -> Unit
) {
    val pm = context.packageManager

    fun buildImageSendIntent(targetPackage: String? = null): Intent {
        return Intent(Intent.ACTION_SEND).apply {
            type = "image/*"
            putExtra(Intent.EXTRA_STREAM, imageUri)
            clipData = ClipData.newRawUri(chooserTitle, imageUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (targetPackage != null) {
                setPackage(targetPackage)
            }
        }
    }

    val preferredPackages = listOf(
        "com.android.chrome",
        "com.chrome.beta",
        "com.google.ar.lens",
        "com.google.android.googlequicksearchbox"
    )
    for (pkg in preferredPackages) {
        val targeted = buildImageSendIntent(pkg)
        if (targeted.resolveActivity(pm) != null) {
            context.grantUriPermission(pkg, imageUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val launched = runCatching { context.startActivity(targeted) }.isSuccess
            if (launched) return
        }
    }

    val genericIntent = buildImageSendIntent(null)
    if (genericIntent.resolveActivity(pm) != null) {
        val chooser = Intent.createChooser(genericIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                putExtra(
                    Intent.EXTRA_EXCLUDE_COMPONENTS,
                    arrayOf(ComponentName(context, MainActivity::class.java))
                )
            }
        }
        val launched = runCatching { context.startActivity(chooser) }.isSuccess
        if (launched) return
    }

    val webFallback = Intent(Intent.ACTION_VIEW, Uri.parse("https://lens.google.com/")).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
    }
    runCatching {
        context.startActivity(webFallback)
    }.onFailure {
        onFailure(failureMessage)
    }
}

private fun parseDateToMillis(raw: String): Long? {
    val patterns = listOf(
        "yyyy-MM-dd",
        "yyyy/MM/dd",
        "dd/MM/yyyy",
        "MM/dd/yyyy",
        "dd-MM-yyyy",
        "MMM d, yyyy",
        "MMMM d, yyyy",
        "d MMM yyyy",
        "d MMMM yyyy"
    )
    val trimmed = raw.trim()
    for (pattern in patterns) {
        for (locale in listOf(Locale.getDefault(), Locale.US)) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, locale).apply { isLenient = false }.parse(trimmed)
            }.getOrNull()
            if (parsed != null) return parsed.time
        }
    }
    return null
}

@Composable
private fun TopOpticalControlBar(
    uiState: TranslatorUiState,
    showResetZoom: Boolean,
    onResetZoom: () -> Unit,
    onOpenLanguagePicker: () -> Unit,
    onToggleSplitWipe: () -> Unit,
    onOpenModelManager: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            // Target Language Pill (Auto -> System Locale / Selected Target)
            Surface(
                onClick = onOpenLanguagePicker,
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                tonalElevation = 6.dp,
                shadowElevation = 4.dp,
                modifier = Modifier
                    .height(48.dp)
                    .testTag("target_language_pill")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Translate,
                        contentDescription = stringResource(R.string.action_select_target_language),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "${stringResource(R.string.label_auto_detect)} → ${uiState.targetLanguageCode.uppercase(Locale.ROOT)}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (uiState.isDownloadingTargetPack) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp
                        )
                    } else if (uiState.isTargetPackOfflineReady) {
                        Icon(
                            imageVector = Icons.Filled.OfflinePin,
                            contentDescription = stringResource(R.string.label_offline_ready),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (showResetZoom) {
                    FilledTonalIconButton(
                        onClick = onResetZoom,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("reset_zoom_view_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CenterFocusStrong,
                            contentDescription = stringResource(R.string.action_reset_zoom)
                        )
                    }
                }

                // Split-Wipe Comparison Toggle (only in Translate stage)
                if (uiState.imageStage == ImageStudioStage.TRANSLATE &&
                    uiState.staticSourceBitmap != null
                ) {
                    FilledTonalIconToggleButton(
                        checked = uiState.isSplitWipeEnabled,
                        onCheckedChange = { onToggleSplitWipe() },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("toggle_split_wipe_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Compare,
                            contentDescription = stringResource(R.string.action_toggle_split_wipe)
                        )
                    }
                }

                // Settings & Offline AI Engine Manager Trigger
                FilledTonalIconButton(
                    onClick = onOpenModelManager,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("open_model_manager_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Tune,
                        contentDescription = stringResource(R.string.action_open_model_manager)
                    )
                }
            }
        }

        // Optional Processing Stats Pill (hidden by default; controlled by Settings -> Show stats bar)
        val hasImage = uiState.staticSourceBitmap != null
        val telemetryText = if (!uiState.showStatsBar || !hasImage) {
            null
        } else if (uiState.imageStage == ImageStudioStage.DETECT) {
            val lineCount = uiState.detectedLines.size
            val qrCount = uiState.detectedQrCodes.size
            val repairedQr = uiState.detectedQrCodes.count { it.wasAutoRepaired }
            if (lineCount > 0 || qrCount > 0 || uiState.lastProcessingMs > 0L) {
                val linesText = if (lineCount == 1) {
                    stringResource(R.string.stats_one_text_line)
                } else {
                    stringResource(R.string.stats_many_text_lines, lineCount)
                }
                val qrText = if (qrCount > 0) {
                    val baseQr = if (qrCount == 1) {
                        stringResource(R.string.stats_one_qr)
                    } else {
                        stringResource(R.string.stats_many_qrs, qrCount)
                    }
                    if (repairedQr > 0) baseQr + stringResource(R.string.stats_auto_repaired_suffix) else baseQr
                } else {
                    null
                }
                buildString {
                    if (uiState.lastProcessingMs > 0L) append("${uiState.lastProcessingMs} ms • ")
                    append(linesText)
                    if (qrText != null) {
                        append(" • ")
                        append(qrText)
                    }
                }
            } else {
                null
            }
        } else if (uiState.imageStage == ImageStudioStage.TRANSLATE) {
            val activeBlocks = uiState.staticBlocks
            val activeParagraphCount = activeBlocks.map { it.paragraphGroupId }.distinct().size
            val usedNuance = activeBlocks.any { it.backend == TranslationBackend.LITERT_LM }
            if (activeBlocks.isNotEmpty() || uiState.lastProcessingMs > 0L) {
                val statusTag = "${uiState.lastProcessingMs} ms"
                val backendLabel = stringResource(AppLocaleHelper.inpaintBackendLabelRes(uiState.activeInpaintBackend))
                val translatorLabel = if (usedNuance) "Gemma LM" else "ML Kit"
                val countLabel = if (activeParagraphCount == 1) {
                    stringResource(R.string.stats_one_paragraph)
                } else {
                    stringResource(R.string.stats_many_paragraphs, activeParagraphCount)
                }
                "$statusTag • $backendLabel • $translatorLabel • $countLabel"
            } else {
                null
            }
        } else {
            null
        }

        AnimatedVisibility(
            visible = telemetryText != null,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            if (telemetryText != null) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.88f),
                    modifier = Modifier.padding(top = 6.dp)
                ) {
                    Text(
                        text = telemetryText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}
