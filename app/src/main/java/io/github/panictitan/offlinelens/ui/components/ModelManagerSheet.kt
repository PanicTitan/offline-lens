package io.github.panictitan.offlinelens.ui.components

import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DashboardCustomize
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.panictitan.offlinelens.R
import io.github.panictitan.offlinelens.domain.model.AppLanguage
import io.github.panictitan.offlinelens.domain.model.HardwareDiagnostics
import io.github.panictitan.offlinelens.domain.model.LensTextSelectionMode
import io.github.panictitan.offlinelens.domain.model.OcrScriptProfile
import io.github.panictitan.offlinelens.domain.model.OptionalModelKind
import io.github.panictitan.offlinelens.domain.model.OptionalModelStatus
import io.github.panictitan.offlinelens.domain.model.RedactionStyle
import io.github.panictitan.offlinelens.ui.AppLocaleHelper
import io.github.panictitan.offlinelens.ui.ProvideAppLocale
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * Settings & Offline AI Model Manager Sheet.
 * - Preferences: App Language, Show/Hide Processing Stats Bar, Smart Action Floating Icons,
 *   Default Privacy Redaction Style, Quick Settings Tile, and Text Selection Mode.
 * - Shows live OpenCV 4.10.0, OpenCL GPU, LiteRT GPU, LiteRT-LM & MediaPipe status diagnostics.
 * - Allows selecting multi-script OCR profile and toggling every downloaded local model ON or OFF.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun ModelManagerSheet(
    appLanguage: AppLanguage,
    diagnostics: HardwareDiagnostics,
    ocrScriptProfile: OcrScriptProfile,
    nuanceModeEnabled: Boolean,
    showStatsBar: Boolean,
    smartActionIconsEnabled: Boolean,
    defaultRedactionStyle: RedactionStyle,
    lensTextSelectionMode: LensTextSelectionMode,
    optionalModels: List<OptionalModelStatus>,
    scrollTarget: OptionalModelKind? = null,
    onScrollTargetConsumed: () -> Unit = {},
    onSelectAppLanguage: (AppLanguage) -> Unit,
    onToggleShowStatsBar: (Boolean) -> Unit,
    onToggleSmartActionIcons: (Boolean) -> Unit,
    onSelectDefaultRedactionStyle: (RedactionStyle) -> Unit,
    onRequestAddQuickSettingsTile: () -> Unit,
    onSelectTextSelectionMode: (LensTextSelectionMode) -> Unit,
    onSelectScriptProfile: (OcrScriptProfile) -> Unit,
    onToggleModelEnabled: (OptionalModelKind, Boolean) -> Unit,
    onSetAllModelsEnabled: (Boolean) -> Unit,
    onDownloadModel: (OptionalModelKind, String?) -> Unit,
    onCancelDownload: (OptionalModelKind) -> Unit,
    onImportModelUri: (OptionalModelKind, Uri) -> Unit,
    onRemoveModel: (OptionalModelKind) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var pendingImportKind by remember { mutableStateOf<OptionalModelKind?>(null) }
    val bringIntoViewRequesters = remember {
        OptionalModelKind.entries.associateWith { BringIntoViewRequester() }
    }
    var highlightedKind by remember { mutableStateOf(scrollTarget) }

    LaunchedEffect(scrollTarget) {
        if (scrollTarget != null) {
            highlightedKind = scrollTarget
            delay(220L)
            bringIntoViewRequesters[scrollTarget]?.bringIntoView()
            onScrollTargetConsumed()
        }
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        val kind = pendingImportKind
        pendingImportKind = null
        if (uri != null && kind != null) {
            onImportModelUri(kind, uri)
        }
    }

    val mpStatus = optionalModels.firstOrNull { it.kind == OptionalModelKind.MEDIAPIPE_LANG_ID }
    val lamaStatus = optionalModels.firstOrNull { it.kind == OptionalModelKind.LITERT_LAMA_INPAINT }
    val gemmaStatus = optionalModels.firstOrNull { it.kind == OptionalModelKind.LITERT_LM_NUANCE }
    val segStatus = optionalModels.firstOrNull { it.kind == OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER }
    val decisionStatus = optionalModels.firstOrNull { it.kind == OptionalModelKind.MEDIAPIPE_DECISION_MAKER }
    val installedModels = optionalModels.filter { it.isInstalled }
    val anyInstalledEnabled = installedModels.any { it.isEnabled }
    val anySwitching = installedModels.any { it.isSwitching }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        ProvideAppLocale(appLanguage = appLanguage) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Text(
                text = stringResource(R.string.sheet_models_title),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.sheet_models_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(18.dp))

            // Preferences (App Language + Stats Bar + Direct Overlay Text Selection Mode)
            Text(
                text = stringResource(R.string.section_lens_preferences),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(14.dp)
                ) {
                    // App Interface Language Picker (System default / English / Português BR)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Language,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(R.string.label_app_language),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            AppLanguage.entries.forEach { lang ->
                                FilterChip(
                                    selected = lang == appLanguage,
                                    onClick = { onSelectAppLanguage(lang) },
                                    label = { Text(stringResource(AppLocaleHelper.appLanguageLabelRes(lang))) },
                                    modifier = Modifier.testTag("app_language_chip_${lang.name.lowercase()}")
                                )
                            }
                        }
                        Text(
                            text = stringResource(R.string.desc_app_language),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    // Show Processing Stats Bar Toggle (OFF by default)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Analytics,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.label_show_stats_bar),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(R.string.desc_show_stats_bar),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = showStatsBar,
                            onCheckedChange = onToggleShowStatsBar,
                            modifier = Modifier.testTag("toggle_show_stats_bar_switch")
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    // Text Selection Mode Picker (Tap & Sheet default vs Direct Overlay)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.SelectAll,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(R.string.label_text_selection_mode),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            LensTextSelectionMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = mode == lensTextSelectionMode,
                                    onClick = { onSelectTextSelectionMode(mode) },
                                    label = { Text(stringResource(AppLocaleHelper.textSelectionModeLabelRes(mode))) },
                                    modifier = Modifier.testTag("text_selection_mode_chip_${mode.name.lowercase()}")
                                )
                            }
                        }
                        Text(
                            text = stringResource(AppLocaleHelper.textSelectionModeSubtitleRes(lensTextSelectionMode)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    // Smart Action Floating Icons Toggle (ON by default)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.label_smart_action_icons),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(R.string.desc_smart_action_icons),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = smartActionIconsEnabled,
                            onCheckedChange = onToggleSmartActionIcons,
                            modifier = Modifier.testTag("toggle_smart_action_icons_switch")
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    // Default Privacy Redaction Style Picker (Blur / Black Bar / Pixelate)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Shield,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(R.string.label_default_redaction_style),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            RedactionStyle.entries.forEach { style ->
                                FilterChip(
                                    selected = style == defaultRedactionStyle,
                                    onClick = { onSelectDefaultRedactionStyle(style) },
                                    label = {
                                        Text(stringResource(AppLocaleHelper.redactionStyleLabelRes(style)))
                                    },
                                    modifier = Modifier.testTag("default_redaction_style_chip_${style.name.lowercase()}")
                                )
                            }
                        }
                        Text(
                            text = stringResource(R.string.desc_default_redaction_style),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    // Android Quick Settings Tile Setup
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DashboardCustomize,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.label_qs_tile_setting),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    stringResource(R.string.desc_qs_tile_setting)
                                } else {
                                    stringResource(R.string.desc_qs_tile_manual_hint)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            FilledTonalButton(
                                onClick = onRequestAddQuickSettingsTile,
                                modifier = Modifier
                                    .height(44.dp)
                                    .testTag("add_qs_tile_button")
                            ) {
                                Text(
                                    text = stringResource(R.string.action_add_qs_tile),
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Active Offline Pipeline Summary Card showing exact active vs paused model for each stage
            Text(
                text = stringResource(R.string.section_hardware_diagnostics),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth()
            ) {
                val translatorStatus = when {
                    nuanceModeEnabled && diagnostics.liteRtLmReady ->
                        stringResource(R.string.diag_translator_gemma_loaded)
                    nuanceModeEnabled && gemmaStatus?.isInstalled == true ->
                        stringResource(R.string.diag_translator_gemma_lazy)
                    gemmaStatus?.isInstalled == true ->
                        stringResource(R.string.diag_translator_mlkit_gemma_off)
                    else ->
                        stringResource(R.string.diag_translator_mlkit_fast)
                }
                val inpaintStatus = when {
                    diagnostics.liteRtInpaintReady && lamaStatus?.isEnabled == true ->
                        stringResource(R.string.diag_inpaint_lama_on)
                    lamaStatus?.isInstalled == true && !lamaStatus.isEnabled ->
                        if (diagnostics.openClGpuReady) {
                            stringResource(R.string.diag_inpaint_opencl_lama_off)
                        } else {
                            stringResource(R.string.diag_inpaint_opencv_lama_off)
                        }
                    diagnostics.openClGpuReady -> stringResource(R.string.diag_inpaint_opencl_solid)
                    diagnostics.openCvReady -> stringResource(R.string.diag_inpaint_opencv_solid)
                    else -> stringResource(R.string.diag_inpaint_canvas)
                }
                val langIdStatus = when {
                    diagnostics.mediaPipeLangIdReady && mpStatus?.isEnabled == true ->
                        stringResource(R.string.diag_langid_mp_on)
                    mpStatus?.isInstalled == true && !mpStatus.isEnabled ->
                        stringResource(R.string.diag_langid_mp_off)
                    else -> stringResource(R.string.diag_langid_builtin)
                }
                val segmenterStatus = when {
                    diagnostics.interactiveSegmenterReady && segStatus?.isEnabled == true ->
                        stringResource(R.string.diag_segmenter_ready)
                    segStatus?.isInstalled == true && !segStatus.isEnabled ->
                        stringResource(R.string.diag_segmenter_off)
                    else -> stringResource(R.string.diag_segmenter_not_downloaded)
                }
                val decisionStatusText = when {
                    diagnostics.decisionMakerReady && decisionStatus?.isEnabled == true ->
                        stringResource(R.string.diag_decision_ready)
                    decisionStatus?.isInstalled == true && !decisionStatus.isEnabled ->
                        stringResource(R.string.diag_decision_off)
                    else -> stringResource(R.string.diag_decision_not_downloaded)
                }
                val hardwareRaw = if (diagnostics.liteRtInpaintReady) {
                    diagnostics.liteRtAccelerator
                } else {
                    diagnostics.openClDeviceInfo
                }
                val hardwareStatus = AppLocaleHelper.localizeHardwareStatus(hardwareRaw)

                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(14.dp)
                ) {
                    DiagnosticRow(
                        label = stringResource(R.string.diag_label_translator),
                        status = translatorStatus,
                        isActive = nuanceModeEnabled && (diagnostics.liteRtLmReady || gemmaStatus?.isInstalled == true)
                    )
                    DiagnosticRow(
                        label = stringResource(R.string.diag_label_text_eraser),
                        status = inpaintStatus,
                        isActive = diagnostics.liteRtInpaintReady || diagnostics.openClGpuReady || diagnostics.openCvReady
                    )
                    DiagnosticRow(
                        label = stringResource(R.string.diag_label_language_id),
                        status = langIdStatus,
                        isActive = diagnostics.mediaPipeLangIdReady
                    )
                    DiagnosticRow(
                        label = stringResource(R.string.diag_label_segmenter),
                        status = segmenterStatus,
                        isActive = diagnostics.interactiveSegmenterReady && segStatus?.isEnabled == true
                    )
                    DiagnosticRow(
                        label = stringResource(R.string.diag_label_decision_maker),
                        status = decisionStatusText,
                        isActive = diagnostics.decisionMakerReady && decisionStatus?.isEnabled == true
                    )
                    DiagnosticRow(
                        label = stringResource(R.string.diag_label_hardware),
                        status = hardwareStatus,
                        isActive = diagnostics.liteRtInpaintReady || diagnostics.openClGpuReady
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Multi-Script OCR Profile Selector
            Text(
                text = stringResource(R.string.section_ocr_script),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OcrScriptProfile.entries.forEach { profile ->
                    FilterChip(
                        selected = profile == ocrScriptProfile,
                        onClick = { onSelectScriptProfile(profile) },
                        label = { Text(stringResource(AppLocaleHelper.ocrScriptLabelRes(profile))) },
                        modifier = Modifier.testTag("ocr_script_chip_${profile.name.lowercase()}")
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Optional On-Device AI Models with Per-Model ON/OFF Toggles + 1-Tap Fast Preset
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.section_optional_models),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                if (installedModels.isNotEmpty()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = { onSetAllModelsEnabled(!anyInstalledEnabled) },
                        enabled = !anySwitching,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("toggle_all_optional_models_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Bolt,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (anyInstalledEnabled) {
                                stringResource(R.string.action_disable_all_fast_ar)
                            } else {
                                stringResource(R.string.action_enable_all_models)
                            },
                            maxLines = 1
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.desc_optional_models_toggles),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(10.dp))

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                optionalModels.forEach { modelStatus ->
                    val (usageLabel, isCurrentlyActive) = when {
                        !modelStatus.isInstalled -> (
                            if (modelStatus.kind == OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER ||
                                modelStatus.kind == OptionalModelKind.MEDIAPIPE_DECISION_MAKER
                            ) {
                                stringResource(R.string.model_usage_not_downloaded_optional)
                            } else {
                                stringResource(R.string.model_usage_not_downloaded)
                            }
                            ) to false
                        modelStatus.isSwitching -> (
                            if (modelStatus.isEnabled) {
                                stringResource(R.string.model_usage_loading)
                            } else {
                                stringResource(R.string.model_usage_unloading)
                            }
                            ) to false
                        !modelStatus.isEnabled -> stringResource(R.string.model_usage_disabled) to false
                        else -> when (modelStatus.kind) {
                            OptionalModelKind.MEDIAPIPE_LANG_ID ->
                                if (diagnostics.mediaPipeLangIdReady) {
                                    stringResource(R.string.model_usage_active_langid) to true
                                } else {
                                    stringResource(R.string.model_usage_standby) to true
                                }
                            OptionalModelKind.LITERT_LAMA_INPAINT ->
                                if (diagnostics.liteRtInpaintReady) {
                                    stringResource(
                                        R.string.model_usage_enabled_detail,
                                        AppLocaleHelper.localizeHardwareStatus(diagnostics.liteRtAccelerator)
                                    ) to true
                                } else {
                                    stringResource(R.string.model_usage_standby) to true
                                }
                            OptionalModelKind.LITERT_LM_NUANCE ->
                                if (diagnostics.liteRtLmReady) {
                                    stringResource(R.string.model_usage_active_ram) to true
                                } else {
                                    stringResource(R.string.model_usage_loads_next) to true
                                }
                            OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER ->
                                if (diagnostics.interactiveSegmenterReady) {
                                    stringResource(R.string.model_usage_active_segmenter) to true
                                } else {
                                    stringResource(R.string.model_usage_standby) to true
                                }
                            OptionalModelKind.MEDIAPIPE_DECISION_MAKER ->
                                if (diagnostics.decisionMakerReady) {
                                    stringResource(R.string.model_usage_active_decision_maker) to true
                                } else {
                                    stringResource(R.string.model_usage_standby) to true
                                }
                        }
                    }
                    OptionalModelCard(
                        status = modelStatus,
                        usageLabel = usageLabel,
                        isCurrentlyActive = isCurrentlyActive,
                        isHighlighted = highlightedKind == modelStatus.kind,
                        onToggleEnabled = { enabled -> onToggleModelEnabled(modelStatus.kind, enabled) },
                        onDownload = { customUrl -> onDownloadModel(modelStatus.kind, customUrl) },
                        onCancelDownload = { onCancelDownload(modelStatus.kind) },
                        onImportFile = {
                            pendingImportKind = modelStatus.kind
                            openDocumentLauncher.launch(arrayOf("*/*"))
                        },
                        onRemove = { onRemoveModel(modelStatus.kind) },
                        modifier = Modifier.bringIntoViewRequester(
                            bringIntoViewRequesters.getValue(modelStatus.kind)
                        )
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun DiagnosticRow(
    label: String,
    status: String,
    isActive: Boolean
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (isActive) Icons.Filled.OfflinePin else Icons.Filled.Memory,
                contentDescription = null,
                tint = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Text(
            text = status,
            style = MaterialTheme.typography.labelMedium,
            color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun OptionalModelCard(
    status: OptionalModelStatus,
    usageLabel: String,
    isCurrentlyActive: Boolean,
    isHighlighted: Boolean = false,
    onToggleEnabled: (Boolean) -> Unit,
    onDownload: (String?) -> Unit,
    onCancelDownload: () -> Unit,
    onImportFile: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showCustomUrl by remember { mutableStateOf(false) }
    var customUrl by remember { mutableStateOf("") }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = if (isHighlighted) 4.dp else 1.dp,
        border = if (isHighlighted) {
            BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
        } else {
            null
        },
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(AppLocaleHelper.optionalModelTitleRes(status.kind)),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(AppLocaleHelper.optionalModelSubtitleRes(status.kind)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (status.isInstalled) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    }
                ) {
                    Text(
                        text = if (status.isInstalled) {
                            formatSizeBytes(status.fileSizeBytes)
                        } else {
                            status.kind.sizeHint
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (status.isInstalled) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (isCurrentlyActive) {
                    MaterialTheme.colorScheme.tertiaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                }
            ) {
                Text(
                    text = usageLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isCurrentlyActive) {
                        MaterialTheme.colorScheme.onTertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }

            // Per-Model Enable / Disable Toggle Row for every downloaded model
            if (status.isInstalled && !status.isDownloading) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            if (status.isSwitching) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.PowerSettingsNew,
                                    contentDescription = null,
                                    tint = if (status.isEnabled) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Text(
                                text = if (status.isEnabled) {
                                    stringResource(R.string.label_model_enabled)
                                } else {
                                    stringResource(R.string.label_model_disabled)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (status.isEnabled) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = status.isEnabled,
                            onCheckedChange = onToggleEnabled,
                            enabled = !status.isSwitching,
                            modifier = Modifier.testTag("toggle_model_${status.kind.name.lowercase()}")
                        )
                    }
                }
            }

            if (status.errorMessage != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = status.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (status.isDownloading) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (status.downloadProgress >= 0f) {
                        LinearProgressIndicator(
                            progress = { status.downloadProgress.coerceIn(0f, 1f) },
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "${(status.downloadProgress * 100f).roundToInt()}%",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.weight(1f))
                    }
                    IconButton(
                        onClick = onCancelDownload,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("cancel_download_${status.kind.name.lowercase()}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.action_cancel_download)
                        )
                    }
                }
            } else {
                if (showCustomUrl) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = customUrl,
                        onValueChange = { customUrl = it },
                        placeholder = { Text(stringResource(R.string.hint_custom_model_url)) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (!status.isInstalled) {
                        Button(
                            onClick = { onDownload(customUrl.takeIf { it.isNotBlank() }) },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("download_model_${status.kind.name.lowercase()}")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.CloudDownload,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.action_download_model),
                                maxLines = 1
                            )
                        }
                    } else {
                        OutlinedButton(
                            onClick = onRemove,
                            enabled = !status.isSwitching,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("remove_model_${status.kind.name.lowercase()}")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteOutline,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(text = stringResource(R.string.action_remove_model))
                        }
                    }

                    FilledTonalButton(
                        onClick = onImportFile,
                        enabled = !status.isSwitching,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("import_model_${status.kind.name.lowercase()}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.FolderOpen,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.action_import_model),
                            maxLines = 1
                        )
                    }

                    if (!status.isInstalled) {
                        IconButton(
                            onClick = { showCustomUrl = !showCustomUrl },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("toggle_url_${status.kind.name.lowercase()}")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Link,
                                contentDescription = stringResource(R.string.hint_custom_model_url),
                                tint = if (showCustomUrl) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatSizeBytes(bytes: Long): String {
    if (bytes <= 0L) return "Offline"
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1.0 -> "%.2f GB".format(gb)
        mb >= 1.0 -> "%.1f MB".format(mb)
        else -> "${kb.roundToInt()} KB"
    }
}
