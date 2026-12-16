package io.github.panictitan.offlinelens.ui.components

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.CropRotate
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.panictitan.offlinelens.R
import io.github.panictitan.offlinelens.domain.model.DetectedQrCode
import io.github.panictitan.offlinelens.domain.model.ImageStudioStage
import io.github.panictitan.offlinelens.domain.model.LensTextSelectionMode
import io.github.panictitan.offlinelens.domain.model.RedactionStyle
import io.github.panictitan.offlinelens.domain.model.SegmentBrushMode
import io.github.panictitan.offlinelens.domain.model.SegmentUserStroke
import io.github.panictitan.offlinelens.domain.model.SmartActionItem
import io.github.panictitan.offlinelens.domain.model.SmartActionType
import io.github.panictitan.offlinelens.domain.model.TranslatedOverlayBlock
import io.github.panictitan.offlinelens.ui.TranslatorUiState
import io.github.panictitan.offlinelens.vision.render.ArOverlayCompositor
import java.io.File

/**
 * Offline Google Lens-style Visual Scanner & Translator Studio.
 *
 * Workspace layout:
 * - Safe-framed viewport between the top pill bar and slim bottom chrome (zoomable from 0.5x to 5.0x
 *   with free pan so controls never trap text or image edges).
 * - Cohesive horizontal Smart Action Pill Strip docked neatly above the slim bottom bar.
 * - Single-row slim primary dock with an expandable More Tools drawer for secondary studio tools.
 */
@Composable
fun ImageModeView(
    uiState: TranslatorUiState,
    compositor: ArOverlayCompositor,
    onPhotoPicked: (Uri) -> Unit,
    onSplitWipeRatioChange: (Float) -> Unit,
    onBlockTapped: (TranslatedOverlayBlock) -> Unit,
    onToggleLineSelection: (Int) -> Unit,
    onClearLineSelection: () -> Unit,
    onOpenTextSelection: () -> Unit,
    onCopyText: (text: String, feedbackMessage: String) -> Unit,
    onCopyQrCode: (DetectedQrCode) -> Unit,
    onOpenQrUrl: (String) -> Unit,
    onSelectSmartActionCluster: (SmartActionType) -> Unit,
    onDismissSmartActionPopover: () -> Unit,
    onExecuteSmartAction: (SmartActionItem) -> Unit,
    onCopySmartAction: (SmartActionItem) -> Unit,
    onEnterCropRotate: () -> Unit,
    onApplyCropRotate: (Bitmap) -> Unit,
    onCancelCropRotate: () -> Unit,
    onSwitchToTranslate: () -> Unit,
    onSwitchToDetect: () -> Unit,
    onOpenSegment: () -> Unit,
    onSelectSegmentBrushMode: (SegmentBrushMode) -> Unit,
    onAddSegmentStroke: (SegmentUserStroke, Int) -> Unit,
    onUndoSegmentStroke: (Int) -> Unit,
    onClearSegmentStrokes: () -> Unit,
    onCopySegmentCutout: () -> Unit,
    onSaveSegmentCutoutPng: () -> Unit,
    onShareSegmentCutout: () -> Unit,
    onOpenRedact: () -> Unit,
    onToggleLineRedaction: (Int) -> Unit,
    onSelectRedactionStyle: (RedactionStyle) -> Unit,
    onAutoDetectPii: () -> Unit,
    onClearRedactions: () -> Unit,
    onOpenDecisionMakerSettings: () -> Unit,
    onCopyRedactedPng: () -> Unit,
    onSaveRedactedPng: () -> Unit,
    onShareRedactedPng: () -> Unit,
    onOpenModelManager: () -> Unit,
    onSearchWeb: () -> Unit,
    onExportPng: () -> Unit,
    onSharePng: () -> Unit,
    onZoomStateChanged: (Boolean) -> Unit = {},
    resetZoomTrigger: Int = 0,
    onMessage: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    var pendingCaptureUri by remember { mutableStateOf<Uri?>(null) }
    var showMoreToolsMenu by remember(uiState.imageStage, uiState.staticSourceBitmap) {
        mutableStateOf(false)
    }
    var restingBottomChromeHeightPx by remember { mutableIntStateOf(0) }

    LaunchedEffect(uiState.activeSmartActionType) {
        if (uiState.activeSmartActionType != null && showMoreToolsMenu) {
            showMoreToolsMenu = false
        }
    }

    BackHandler(enabled = showMoreToolsMenu) {
        showMoreToolsMenu = false
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        uri?.let(onPhotoPicked)
    }

    val takePhotoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val capturedUri = pendingCaptureUri
        pendingCaptureUri = null
        if (success && capturedUri != null) {
            onPhotoPicked(capturedUri)
        }
    }

    val msgUnableOpenCamera = stringResource(R.string.msg_unable_open_camera)
    val msgCopiedAllText = stringResource(R.string.msg_copied_all_text)
    val msgNoTextDetected = stringResource(R.string.label_no_text_detected)

    fun launchPhotoPicker() {
        photoPickerLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        )
    }

    fun requestCameraAndCapture() {
        try {
            val captureDir = File(context.cacheDir, "captured_photos").apply {
                if (!exists()) mkdirs()
            }
            captureDir.listFiles()?.forEach { oldFile ->
                if (System.currentTimeMillis() - oldFile.lastModified() > 5 * 60 * 1000L) {
                    oldFile.delete()
                }
            }
            val photoFile = File(captureDir, "capture_${System.currentTimeMillis()}.jpg")
            val photoUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                photoFile
            )
            pendingCaptureUri = photoUri
            takePhotoLauncher.launch(photoUri)
        } catch (t: Throwable) {
            pendingCaptureUri = null
            Log.w("ImageModeView", "Unable to launch camera capture intent", t)
            onMessage(msgUnableOpenCamera)
        }
    }

    val srcBitmap = uiState.staticSourceBitmap

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        if (srcBitmap == null || srcBitmap.isRecycled) {
            // Empty Studio State with Photo Picker and Full-Resolution Camera Capture
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    tonalElevation = 2.dp,
                    modifier = Modifier.widthIn(max = 440.dp)
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(28.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(72.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Filled.ImageSearch,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(34.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(20.dp))
                        Text(
                            text = stringResource(R.string.image_empty_title),
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = stringResource(R.string.image_empty_desc),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(24.dp))
                        Button(
                            onClick = { launchPhotoPicker() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("pick_photo_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.PhotoLibrary,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(text = stringResource(R.string.action_pick_photo))
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        FilledTonalButton(
                            onClick = { requestCameraAndCapture() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("take_photo_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.CameraAlt,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(text = stringResource(R.string.action_capture_photo))
                        }
                    }
                }
            }
            return@Box
        }

        // Crop & Rotate Interactive Editor Stage
        if (uiState.imageStage == ImageStudioStage.CROP_ROTATE) {
            ImageCropRotateView(
                sourceBitmap = srcBitmap,
                onApplyCropRotate = onApplyCropRotate,
                onCancel = onCancelCropRotate,
                modifier = Modifier.fillMaxSize()
            )
            return@Box
        }

        // Interactive Object Cutout (MagicTouch Segmentation) Stage
        if (uiState.imageStage == ImageStudioStage.SEGMENT) {
            ImageSegmentView(
                sourceBitmap = srcBitmap,
                previewOverlayBitmap = uiState.segmentPreviewOverlay,
                cutoutBitmap = uiState.segmentCutoutBitmap,
                brushMode = uiState.segmentBrushMode,
                strokeCount = uiState.segmentStrokes.size,
                coveragePct = uiState.segmentCoveragePct,
                lastProcessingMs = uiState.lastProcessingMs,
                showStatsBar = uiState.showStatsBar,
                isSegmenting = uiState.isSegmenting,
                onSelectBrushMode = onSelectSegmentBrushMode,
                onAddStroke = onAddSegmentStroke,
                onUndoStroke = onUndoSegmentStroke,
                onClearStrokes = onClearSegmentStrokes,
                onCopyCutout = onCopySegmentCutout,
                onSaveCutoutPng = onSaveSegmentCutoutPng,
                onShareCutout = onShareSegmentCutout,
                onBackToDetect = onSwitchToDetect,
                onOpenModelManager = onOpenModelManager,
                modifier = Modifier.fillMaxSize()
            )
            return@Box
        }

        // Privacy Redact Studio Stage
        if (uiState.imageStage == ImageStudioStage.REDACT) {
            ImageRedactView(
                sourceBitmap = srcBitmap,
                redactedPreviewBitmap = uiState.redactedPreviewBitmap,
                detectedLines = uiState.detectedLines,
                redactedLineIds = uiState.redactedLineIds,
                redactionStyle = uiState.activeRedactionStyle,
                isScanningPii = uiState.isScanningPii,
                isDecisionMakerReady = uiState.hardwareDiagnostics.decisionMakerReady,
                showStatsBar = uiState.showStatsBar,
                lastProcessingMs = uiState.lastProcessingMs,
                onToggleLineRedaction = onToggleLineRedaction,
                onSelectRedactionStyle = onSelectRedactionStyle,
                onAutoDetectPii = onAutoDetectPii,
                onClearRedactions = onClearRedactions,
                onOpenDecisionMakerSettings = onOpenDecisionMakerSettings,
                onCopyRedactedPng = onCopyRedactedPng,
                onSaveRedactedPng = onSaveRedactedPng,
                onShareRedactedPng = onShareRedactedPng,
                onBackToDetect = onSwitchToDetect,
                onOpenModelManager = onOpenModelManager,
                modifier = Modifier.fillMaxSize()
            )
            return@Box
        }

        val statusTopPx = WindowInsets.statusBars.getTop(density).toFloat()
        val topSafeInsetPx = statusTopPx + with(density) {
            (if (uiState.showStatsBar) 104.dp else 72.dp).toPx()
        }
        val showSmartActionStrip = uiState.imageStage == ImageStudioStage.DETECT &&
            uiState.smartActionIconsEnabled &&
            uiState.smartActionClusters.isNotEmpty()
        val fallbackBottomSafePx = with(density) {
            (if (showSmartActionStrip) 144.dp else 94.dp).toPx()
        }
        val bottomSafeInsetPx = if (restingBottomChromeHeightPx > 0) {
            restingBottomChromeHeightPx.toFloat() + with(density) { 22.dp.toPx() }
        } else {
            fallbackBottomSafePx
        }

        // Main Viewport: Safe-Framed Detect Lens Viewport OR Translated AR Viewport (0.5x to 5.0x)
        if (uiState.imageStage == ImageStudioStage.DETECT) {
            ImageLensViewport(
                sourceBitmap = srcBitmap,
                detectedLines = uiState.detectedLines,
                selectedLineIds = uiState.selectedLineIds,
                detectedQrCodes = uiState.detectedQrCodes,
                textSelectionMode = uiState.lensTextSelectionMode,
                topSafeInsetPx = topSafeInsetPx,
                bottomSafeInsetPx = bottomSafeInsetPx,
                onToggleLineSelection = onToggleLineSelection,
                onClearLineSelection = onClearLineSelection,
                onOpenNativeTextSelection = onOpenTextSelection,
                onCopyQrCode = onCopyQrCode,
                onOpenQrUrl = onOpenQrUrl,
                onZoomStateChanged = onZoomStateChanged,
                resetZoomTrigger = resetZoomTrigger,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            val compBitmap = uiState.staticCompositedBitmap ?: srcBitmap
            ArSplitViewport(
                sourceBitmap = srcBitmap,
                translatedBitmap = compBitmap,
                blocks = uiState.staticBlocks,
                compositor = compositor,
                isSplitWipeEnabled = uiState.isSplitWipeEnabled,
                splitWipeRatio = uiState.splitWipeRatio,
                onSplitWipeRatioChange = onSplitWipeRatioChange,
                onBlockTapped = onBlockTapped,
                selectedBlockId = uiState.inspectedBlock?.trackingId,
                enableZoomPan = true,
                topSafeInsetPx = topSafeInsetPx,
                bottomSafeInsetPx = bottomSafeInsetPx,
                onZoomStateChanged = onZoomStateChanged,
                resetZoomTrigger = resetZoomTrigger,
                modifier = Modifier.fillMaxSize()
            )
        }

        // Subtle dismiss scrim when More Tools drawer is expanded
        AnimatedVisibility(
            visible = showMoreToolsMenu,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.24f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { showMoreToolsMenu = false }
                    )
            )
        }

        // Processing overlay pill
        if (uiState.isProcessingFrame) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
                tonalElevation = 6.dp,
                modifier = Modifier.align(Alignment.Center)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.5.dp
                    )
                    Text(
                        text = if (uiState.imageStage == ImageStudioStage.DETECT) {
                            stringResource(R.string.label_detecting_image)
                        } else {
                            stringResource(R.string.label_translating_image)
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

        // Bottom Floating Studio Chrome (Contextual Panels + Smart Action Pill Strip + Slim Single-Row Dock)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 14.dp, start = 12.dp, end = 12.dp)
                .widthIn(max = 480.dp)
                .fillMaxWidth()
        ) {
            // Contextual floating bar when user taps 1+ text lines on the image (Tap & Sheet mode)
            AnimatedVisibility(
                visible = !showMoreToolsMenu &&
                    uiState.imageStage == ImageStudioStage.DETECT &&
                    uiState.lensTextSelectionMode == LensTextSelectionMode.TAP_AND_SHEET &&
                    uiState.selectedLineIds.isNotEmpty(),
                enter = fadeIn() + expandVertically(expandFrom = Alignment.Bottom),
                exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Bottom)
            ) {
                val selectedText = remember(uiState.detectedLines, uiState.selectedLineIds) {
                    uiState.detectedLines
                        .filter { it.trackingId in uiState.selectedLineIds }
                        .joinToString("\n") { it.text }
                }
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.96f),
                    tonalElevation = 6.dp,
                    shadowElevation = 6.dp
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp)
                    ) {
                        val selectedCount = uiState.selectedLineIds.size
                        val copiedSelectedMsg = if (selectedCount == 1) {
                            stringResource(R.string.msg_copied_selected_one)
                        } else {
                            stringResource(R.string.msg_copied_selected_many, selectedCount)
                        }
                        Button(
                            onClick = {
                                if (selectedText.isNotBlank()) {
                                    onCopyText(selectedText, copiedSelectedMsg)
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 14.dp),
                            modifier = Modifier
                                .height(40.dp)
                                .testTag("copy_selected_lines_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "${stringResource(R.string.action_copy_selected)} (${uiState.selectedLineIds.size})",
                                maxLines = 1
                            )
                        }
                        FilledTonalIconButton(
                            onClick = onOpenTextSelection,
                            modifier = Modifier
                                .size(42.dp)
                                .testTag("open_native_select_from_pill_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.SelectAll,
                                contentDescription = stringResource(R.string.action_select_text),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = onClearLineSelection,
                            modifier = Modifier
                                .size(42.dp)
                                .testTag("clear_selected_lines_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.action_clear_selection),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            // Anchored Smart Action Popover Card when user taps any pill on the Smart Action Bar
            val activeSmartCluster = remember(uiState.smartActionClusters, uiState.activeSmartActionType) {
                uiState.activeSmartActionType?.let { activeType ->
                    uiState.smartActionClusters.firstOrNull { it.type == activeType }
                }
            }
            AnimatedVisibility(
                visible = !showMoreToolsMenu &&
                    showSmartActionStrip &&
                    activeSmartCluster != null,
                enter = fadeIn() + expandVertically(expandFrom = Alignment.Bottom),
                exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Bottom)
            ) {
                if (activeSmartCluster != null) {
                    SmartActionPopoverCard(
                        cluster = activeSmartCluster,
                        onExecutePrimaryAction = onExecuteSmartAction,
                        onCopyItem = onCopySmartAction,
                        onDismiss = onDismissSmartActionPopover
                    )
                }
            }

            // Expandable More Tools Drawer anchored cleanly above the slim bottom bar
            AnimatedVisibility(
                visible = showMoreToolsMenu,
                enter = fadeIn() + expandVertically(expandFrom = Alignment.Bottom),
                exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Bottom)
            ) {
                MoreToolsDrawerCard(
                    isDetectStage = uiState.imageStage == ImageStudioStage.DETECT,
                    hasDetectedLines = uiState.detectedLines.isNotEmpty(),
                    onOpenRedact = {
                        showMoreToolsMenu = false
                        onOpenRedact()
                    },
                    onOpenSegment = {
                        showMoreToolsMenu = false
                        onOpenSegment()
                    },
                    onEnterCropRotate = {
                        showMoreToolsMenu = false
                        onEnterCropRotate()
                    },
                    onOpenTextSelection = {
                        showMoreToolsMenu = false
                        onOpenTextSelection()
                    },
                    onSwitchToDetect = {
                        showMoreToolsMenu = false
                        onSwitchToDetect()
                    },
                    onPickPhoto = {
                        showMoreToolsMenu = false
                        launchPhotoPicker()
                    },
                    onTakePhoto = {
                        showMoreToolsMenu = false
                        requestCameraAndCapture()
                    },
                    onSearchWeb = {
                        showMoreToolsMenu = false
                        onSearchWeb()
                    }
                )
            }

            // Resting Bottom Stack (measured so the viewport frames the default 1.0x photo cleanly above it)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .onSizeChanged { size ->
                        restingBottomChromeHeightPx = size.height
                    }
            ) {
                // Cohesive Scrollable Smart Action Pill Strip (matches Copy All & Translate style)
                AnimatedVisibility(
                    visible = showSmartActionStrip,
                    enter = fadeIn() + expandVertically(expandFrom = Alignment.Bottom),
                    exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Bottom)
                ) {
                    SmartActionPillStrip(
                        clusters = uiState.smartActionClusters,
                        selectedType = uiState.activeSmartActionType,
                        onSelectCluster = { type ->
                            if (showMoreToolsMenu) showMoreToolsMenu = false
                            onSelectSmartActionCluster(type)
                        }
                    )
                }

                // Slim Single-Row Primary Dock
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.95f),
                    tonalElevation = 6.dp,
                    shadowElevation = 6.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (uiState.imageStage == ImageStudioStage.DETECT) {
                        val allText = remember(uiState.detectedParagraphs, uiState.detectedLines) {
                            if (uiState.detectedParagraphs.isNotEmpty()) {
                                uiState.detectedParagraphs.joinToString("\n\n")
                            } else {
                                uiState.detectedLines.joinToString("\n") { it.text }
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 10.dp)
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    showMoreToolsMenu = false
                                    if (allText.isNotBlank()) {
                                        onCopyText(allText, msgCopiedAllText)
                                    } else {
                                        onMessage(msgNoTextDetected)
                                    }
                                },
                                enabled = allText.isNotBlank(),
                                contentPadding = PaddingValues(horizontal = 14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("copy_all_text_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.action_copy_all),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Button(
                                onClick = {
                                    showMoreToolsMenu = false
                                    onSwitchToTranslate()
                                },
                                contentPadding = PaddingValues(horizontal = 14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("translate_image_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Translate,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.action_translate),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            FilledTonalIconToggleButton(
                                checked = showMoreToolsMenu,
                                onCheckedChange = { expanded ->
                                    if (expanded) onDismissSmartActionPopover()
                                    showMoreToolsMenu = expanded
                                },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("toggle_more_tools_button")
                            ) {
                                Icon(
                                    imageVector = if (showMoreToolsMenu) Icons.Filled.Close else Icons.Filled.Apps,
                                    contentDescription = stringResource(R.string.action_more_tools)
                                )
                            }
                        }
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 10.dp)
                        ) {
                            FilledTonalIconButton(
                                onClick = {
                                    showMoreToolsMenu = false
                                    onSwitchToDetect()
                                },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("back_to_detect_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.TextFields,
                                    contentDescription = stringResource(R.string.action_back_to_detect)
                                )
                            }

                            Button(
                                onClick = {
                                    showMoreToolsMenu = false
                                    onExportPng()
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("export_image_png_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.action_save_image),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            FilledTonalButton(
                                onClick = {
                                    showMoreToolsMenu = false
                                    onSharePng()
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("share_image_png_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Share,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.action_share),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            FilledTonalIconToggleButton(
                                checked = showMoreToolsMenu,
                                onCheckedChange = { expanded ->
                                    showMoreToolsMenu = expanded
                                },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("toggle_more_tools_button")
                            ) {
                                Icon(
                                    imageVector = if (showMoreToolsMenu) Icons.Filled.Close else Icons.Filled.Apps,
                                    contentDescription = stringResource(R.string.action_more_tools)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MoreToolsDrawerCard(
    isDetectStage: Boolean,
    hasDetectedLines: Boolean,
    onOpenRedact: () -> Unit,
    onOpenSegment: () -> Unit,
    onEnterCropRotate: () -> Unit,
    onOpenTextSelection: () -> Unit,
    onSwitchToDetect: () -> Unit,
    onPickPhoto: () -> Unit,
    onTakePhoto: () -> Unit,
    onSearchWeb: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.97f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        tonalElevation = 8.dp,
        shadowElevation = 8.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("more_tools_drawer_card")
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(12.dp)
        ) {
            Text(
                text = stringResource(R.string.label_more_tools_title),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp)
            )

            // Row 1: Creative & Privacy Studio Tools
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                MoreToolTile(
                    icon = Icons.Filled.Shield,
                    label = stringResource(R.string.tool_short_redact),
                    contentDescription = stringResource(R.string.action_redact_privacy),
                    onClick = onOpenRedact,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("open_redact_button")
                )
                MoreToolTile(
                    icon = Icons.Filled.ContentCut,
                    label = stringResource(R.string.tool_short_cutout),
                    contentDescription = stringResource(R.string.action_segment_object),
                    onClick = onOpenSegment,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("open_segment_button")
                )
                MoreToolTile(
                    icon = Icons.Filled.CropRotate,
                    label = stringResource(R.string.tool_short_crop),
                    contentDescription = stringResource(R.string.action_crop_rotate),
                    onClick = onEnterCropRotate,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("crop_rotate_button")
                )
                if (isDetectStage) {
                    MoreToolTile(
                        icon = Icons.Filled.SelectAll,
                        label = stringResource(R.string.tool_short_select),
                        contentDescription = stringResource(R.string.action_select_text),
                        enabled = hasDetectedLines,
                        onClick = onOpenTextSelection,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("open_text_selection_sheet_button")
                    )
                } else {
                    MoreToolTile(
                        icon = Icons.Filled.TextFields,
                        label = stringResource(R.string.tool_short_detect),
                        contentDescription = stringResource(R.string.action_back_to_detect),
                        onClick = onSwitchToDetect,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("drawer_back_to_detect_button")
                    )
                }
            }

            // Row 2: Photo Sources & Visual Web Search
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                MoreToolTile(
                    icon = Icons.Filled.PhotoLibrary,
                    label = stringResource(R.string.tool_short_gallery),
                    contentDescription = stringResource(R.string.action_pick_photo),
                    onClick = onPickPhoto,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("change_photo_button")
                )
                MoreToolTile(
                    icon = Icons.Filled.CameraAlt,
                    label = stringResource(R.string.tool_short_camera),
                    contentDescription = stringResource(R.string.action_capture_photo),
                    onClick = onTakePhoto,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("retake_photo_button")
                )
                MoreToolTile(
                    icon = Icons.Filled.ImageSearch,
                    label = stringResource(R.string.tool_short_web),
                    contentDescription = stringResource(R.string.action_search_web),
                    onClick = onSearchWeb,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("search_image_web_button")
                )
            }
        }
    }
}

@Composable
private fun MoreToolTile(
    icon: ImageVector,
    label: String,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        color = if (enabled) {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.45f)
        },
        contentColor = if (enabled) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        },
        modifier = modifier.height(60.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}
