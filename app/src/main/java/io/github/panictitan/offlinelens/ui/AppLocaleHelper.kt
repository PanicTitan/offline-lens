package io.github.panictitan.offlinelens.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.panictitan.offlinelens.R
import io.github.panictitan.offlinelens.domain.model.AppLanguage
import io.github.panictitan.offlinelens.domain.model.DetectedFontFamily
import io.github.panictitan.offlinelens.domain.model.DetectedTextStyle
import io.github.panictitan.offlinelens.domain.model.InpaintBackend
import io.github.panictitan.offlinelens.domain.model.LensTextSelectionMode
import io.github.panictitan.offlinelens.domain.model.OcrScriptProfile
import io.github.panictitan.offlinelens.domain.model.OptionalModelKind
import io.github.panictitan.offlinelens.domain.model.RedactionStyle
import io.github.panictitan.offlinelens.domain.model.SmartActionType
import io.github.panictitan.offlinelens.domain.model.TranslationBackend
import java.util.Locale

/**
 * Carries the active [AppLanguage] down the Compose tree, including across ModalBottomSheet
 * dialog boundaries where AndroidComposeView resets LocalContext and LocalConfiguration.
 */
val LocalAppLanguage = compositionLocalOf { AppLanguage.SYSTEM }

/**
 * Resolves the active app UI [Locale] (System default maps Portuguese devices to pt-BR and all
 * others to English, or applies an explicit English or Portuguese BR override) and supplies a
 * localized [Context] and [Configuration] to Jetpack Compose without losing the underlying
 * Activity context for intents or FileProvider.
 */
object AppLocaleHelper {

    private val ptBrLocale: Locale = Locale.forLanguageTag("pt-BR")

    fun resolveLocale(appLanguage: AppLanguage): Locale {
        return when (appLanguage) {
            AppLanguage.ENGLISH -> Locale.ENGLISH
            AppLanguage.PORTUGUESE_BR -> ptBrLocale
            AppLanguage.SYSTEM -> {
                val sysLocale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    Resources.getSystem().configuration.locales[0]
                } else {
                    @Suppress("DEPRECATION")
                    Resources.getSystem().configuration.locale
                }
                if (sysLocale != null && sysLocale.language.equals("pt", ignoreCase = true)) {
                    ptBrLocale
                } else {
                    Locale.ENGLISH
                }
            }
        }
    }

    fun localizedConfiguration(baseConfig: Configuration, appLanguage: AppLanguage): Configuration {
        val targetLocale = resolveLocale(appLanguage)
        return Configuration(baseConfig).apply {
            setLocale(targetLocale)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                setLocales(LocaleList(targetLocale))
            }
        }
    }

    private fun unwrapBaseContext(context: Context): Context {
        var current = context
        while (current is LocalizedResourcesContextWrapper) {
            current = current.baseContext
        }
        return current
    }

    fun localizedContext(base: Context, appLanguage: AppLanguage): Context {
        val unwrappedBase = unwrapBaseContext(base)
        val config = localizedConfiguration(unwrappedBase.resources.configuration, appLanguage)
        val configContext = unwrappedBase.createConfigurationContext(config)
        return LocalizedResourcesContextWrapper(unwrappedBase, configContext.resources)
    }

    @StringRes
    fun optionalModelTitleRes(kind: OptionalModelKind): Int = when (kind) {
        OptionalModelKind.MEDIAPIPE_LANG_ID -> R.string.model_mediapipe_title
        OptionalModelKind.LITERT_LAMA_INPAINT -> R.string.model_lama_title
        OptionalModelKind.LITERT_LM_NUANCE -> R.string.model_gemma_title
        OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER -> R.string.model_segmenter_title
        OptionalModelKind.MEDIAPIPE_DECISION_MAKER -> R.string.model_decision_maker_title
    }

    @StringRes
    fun optionalModelSubtitleRes(kind: OptionalModelKind): Int = when (kind) {
        OptionalModelKind.MEDIAPIPE_LANG_ID -> R.string.model_mediapipe_subtitle
        OptionalModelKind.LITERT_LAMA_INPAINT -> R.string.model_lama_subtitle
        OptionalModelKind.LITERT_LM_NUANCE -> R.string.model_gemma_subtitle
        OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER -> R.string.model_segmenter_subtitle
        OptionalModelKind.MEDIAPIPE_DECISION_MAKER -> R.string.model_decision_maker_subtitle
    }

    @StringRes
    fun redactionStyleLabelRes(style: RedactionStyle): Int = when (style) {
        RedactionStyle.BLUR -> R.string.redact_style_blur
        RedactionStyle.BLACK_BAR -> R.string.redact_style_black_bar
        RedactionStyle.PIXELATE -> R.string.redact_style_pixelate
    }

    @StringRes
    fun smartActionTypeLabelRes(type: SmartActionType): Int = when (type) {
        SmartActionType.WIFI -> R.string.smart_action_wifi
        SmartActionType.URL -> R.string.smart_action_url
        SmartActionType.PHONE -> R.string.smart_action_phone
        SmartActionType.EMAIL -> R.string.smart_action_email
        SmartActionType.ADDRESS -> R.string.smart_action_address
        SmartActionType.DATE -> R.string.smart_action_date
    }

    @StringRes
    fun smartActionPrimaryVerbRes(type: SmartActionType): Int = when (type) {
        SmartActionType.WIFI -> R.string.smart_action_verb_copy_wifi
        SmartActionType.URL -> R.string.smart_action_verb_open
        SmartActionType.PHONE -> R.string.smart_action_verb_dial
        SmartActionType.EMAIL -> R.string.smart_action_verb_email
        SmartActionType.ADDRESS -> R.string.smart_action_verb_maps
        SmartActionType.DATE -> R.string.smart_action_verb_calendar
    }

    @StringRes
    fun ocrScriptLabelRes(profile: OcrScriptProfile): Int = when (profile) {
        OcrScriptProfile.AUTO -> R.string.script_auto
        OcrScriptProfile.LATIN -> R.string.script_latin
        OcrScriptProfile.CHINESE -> R.string.script_chinese
        OcrScriptProfile.JAPANESE -> R.string.script_japanese
        OcrScriptProfile.KOREAN -> R.string.script_korean
        OcrScriptProfile.DEVANAGARI -> R.string.script_devanagari
    }

    @StringRes
    fun textSelectionModeLabelRes(mode: LensTextSelectionMode): Int = when (mode) {
        LensTextSelectionMode.TAP_AND_SHEET -> R.string.selection_mode_tap_sheet_label
        LensTextSelectionMode.DIRECT_OVERLAY -> R.string.selection_mode_direct_overlay_label
    }

    @StringRes
    fun textSelectionModeSubtitleRes(mode: LensTextSelectionMode): Int = when (mode) {
        LensTextSelectionMode.TAP_AND_SHEET -> R.string.selection_mode_tap_sheet_subtitle
        LensTextSelectionMode.DIRECT_OVERLAY -> R.string.selection_mode_direct_overlay_subtitle
    }

    @StringRes
    fun appLanguageLabelRes(language: AppLanguage): Int = when (language) {
        AppLanguage.SYSTEM -> R.string.app_lang_system
        AppLanguage.ENGLISH -> R.string.app_lang_english
        AppLanguage.PORTUGUESE_BR -> R.string.app_lang_portuguese_br
    }

    @StringRes
    fun inpaintBackendLabelRes(backend: InpaintBackend): Int = when (backend) {
        InpaintBackend.SOLID_FILL -> R.string.inpaint_backend_solid_fill
        InpaintBackend.OPENCL_GPU -> R.string.inpaint_backend_opencl_gpu
        InpaintBackend.OPENCV_TELEA -> R.string.inpaint_backend_opencv_telea
        InpaintBackend.LITERT_GPU_LAMA -> R.string.inpaint_backend_litert_lama
        InpaintBackend.ANDROID_FALLBACK -> R.string.inpaint_backend_canvas
    }

    @StringRes
    fun translationBackendLabelRes(backend: TranslationBackend): Int = when (backend) {
        TranslationBackend.ML_KIT -> R.string.translation_backend_mlkit
        TranslationBackend.LITERT_LM -> R.string.translation_backend_litert_lm
    }

    @StringRes
    fun fontFamilyLabelRes(family: DetectedFontFamily): Int = when (family) {
        DetectedFontFamily.SANS_SERIF -> R.string.font_family_sans_serif
        DetectedFontFamily.SERIF -> R.string.font_family_serif
        DetectedFontFamily.MONOSPACE -> R.string.font_family_monospace
    }

    @StringRes
    fun fontWeightLabelRes(weight: Int): Int = when {
        weight >= 800 -> R.string.font_weight_extrabold
        weight >= 700 -> R.string.font_weight_bold
        weight >= 600 -> R.string.font_weight_semibold
        weight >= 500 -> R.string.font_weight_medium
        weight <= 350 -> R.string.font_weight_light
        else -> R.string.font_weight_regular
    }

    /**
     * Localizes known technical engine status strings returned by lower-level inpainting engines
     * while preserving raw GPU/hardware device strings unchanged.
     */
    @Composable
    fun localizeHardwareStatus(raw: String): String {
        return when (raw) {
            "Standby (OpenCV Telea)" -> stringResource(R.string.hw_standby_opencv)
            "Fallback (OpenCV Telea)" -> stringResource(R.string.hw_fallback_opencv)
            "OpenCV CPU Fallback" -> stringResource(R.string.hw_opencv_cpu_fallback)
            "OpenCV 4.10.0 Native Telea (CPU)" -> stringResource(R.string.hw_opencv_native_cpu)
            "Canvas Fallback" -> stringResource(R.string.hw_canvas_fallback)
            "LiteRT GPU Delegate" -> stringResource(R.string.hw_litert_gpu)
            "LiteRT CPU XNNPACK" -> stringResource(R.string.hw_litert_cpu)
            else -> raw
        }
    }

    @Composable
    fun formatTextStyleSummary(style: DetectedTextStyle): String {
        val family = stringResource(fontFamilyLabelRes(style.fontFamily))
        val weight = stringResource(fontWeightLabelRes(style.fontWeight))
        val italic = stringResource(R.string.font_style_italic)
        return buildString {
            append(family)
            append(" • ")
            append(weight)
            if (style.isItalic) {
                append(" • ")
                append(italic)
                if (style.slantDegrees >= 4f) {
                    append(" (${style.slantDegrees.toInt()}°)")
                }
            }
        }
    }
}

private class LocalizedResourcesContextWrapper(
    base: Context,
    private val localizedResources: Resources
) : ContextWrapper(base) {
    override fun getResources(): Resources = localizedResources
}

/**
 * Provides localized [LocalConfiguration] and [LocalContext] across the entire Compose hierarchy
 * (including ModalBottomSheets) so switching between System, English, and Portuguese (BR)
 * updates every string immediately without recreating the Activity.
 */
@Composable
fun ProvideAppLocale(
    appLanguage: AppLanguage,
    content: @Composable () -> Unit
) {
    val baseContext = LocalContext.current
    val baseConfig = LocalConfiguration.current

    val localizedConfig = remember(baseConfig, appLanguage) {
        AppLocaleHelper.localizedConfiguration(baseConfig, appLanguage)
    }
    val localizedContext = remember(baseContext, baseConfig, appLanguage) {
        AppLocaleHelper.localizedContext(baseContext, appLanguage)
    }

    CompositionLocalProvider(
        LocalAppLanguage provides appLanguage,
        LocalConfiguration provides localizedConfig,
        LocalContext provides localizedContext,
        content = content
    )
}
