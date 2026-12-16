package io.github.panictitan.offlinelens.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.panictitan.offlinelens.domain.model.AppLanguage
import io.github.panictitan.offlinelens.domain.model.LensTextSelectionMode
import io.github.panictitan.offlinelens.domain.model.OcrScriptProfile
import io.github.panictitan.offlinelens.domain.model.OptionalModelKind
import io.github.panictitan.offlinelens.domain.model.RedactionStyle
import com.google.mlkit.nl.translate.TranslateLanguage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.Locale

private val Context.offlineLensDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "offlinelens_prefs"
)

data class UserPreferences(
    val appLanguage: AppLanguage,
    val targetLanguageCode: String,
    val ocrScriptProfile: OcrScriptProfile,
    val nuanceModeEnabled: Boolean,
    val showStatsBar: Boolean,
    val smartActionIconsEnabled: Boolean,
    val defaultRedactionStyle: RedactionStyle,
    val lensTextSelectionMode: LensTextSelectionMode,
    val modelPaths: Map<OptionalModelKind, String>,
    val modelEnabled: Map<OptionalModelKind, Boolean>
)

class PreferencesRepository(private val context: Context) {

    private object Keys {
        val APP_LANGUAGE = stringPreferencesKey("app_language")
        val TARGET_LANGUAGE = stringPreferencesKey("target_language_code")
        val OCR_SCRIPT = stringPreferencesKey("ocr_script_profile")
        val NUANCE_MODE = booleanPreferencesKey("nuance_mode_enabled")
        val SHOW_STATS_BAR = booleanPreferencesKey("show_stats_bar")
        val SMART_ACTION_ICONS_ENABLED = booleanPreferencesKey("smart_action_icons_enabled")
        val DEFAULT_REDACTION_STYLE = stringPreferencesKey("default_redaction_style")
        val TEXT_SELECTION_MODE = stringPreferencesKey("lens_text_selection_mode")
        val MEDIAPIPE_LANG_ENABLED = booleanPreferencesKey("mediapipe_lang_id_enabled")
        val LITERT_LAMA_ENABLED = booleanPreferencesKey("litert_lama_inpaint_enabled")
        val MEDIAPIPE_SEGMENTER_ENABLED = booleanPreferencesKey("mediapipe_interactive_segmenter_enabled")
        val MEDIAPIPE_DECISION_ENABLED = booleanPreferencesKey("mediapipe_decision_maker_enabled")
        val MEDIAPIPE_LANG_PATH = stringPreferencesKey(OptionalModelKind.MEDIAPIPE_LANG_ID.prefKey)
        val LITERT_LAMA_PATH = stringPreferencesKey(OptionalModelKind.LITERT_LAMA_INPAINT.prefKey)
        val LITERT_LM_PATH = stringPreferencesKey(OptionalModelKind.LITERT_LM_NUANCE.prefKey)
        val MEDIAPIPE_SEGMENTER_PATH = stringPreferencesKey(OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER.prefKey)
        val MEDIAPIPE_DECISION_PATH = stringPreferencesKey(OptionalModelKind.MEDIAPIPE_DECISION_MAKER.prefKey)
    }

    val defaultSystemLanguage: String = run {
        val raw = Locale.getDefault().language.lowercase(Locale.ROOT)
        TranslateLanguage.fromLanguageTag(raw) ?: TranslateLanguage.ENGLISH
    }

    val preferencesFlow: Flow<UserPreferences> = context.offlineLensDataStore.data.map { prefs ->
        val appLangName = prefs[Keys.APP_LANGUAGE] ?: AppLanguage.SYSTEM.name
        val appLanguage = runCatching { AppLanguage.valueOf(appLangName) }
            .getOrDefault(AppLanguage.SYSTEM)
        val targetLang = prefs[Keys.TARGET_LANGUAGE] ?: defaultSystemLanguage
        val scriptName = prefs[Keys.OCR_SCRIPT] ?: OcrScriptProfile.AUTO.name
        val script = runCatching { OcrScriptProfile.valueOf(scriptName) }
            .getOrDefault(OcrScriptProfile.AUTO)
        val nuance = prefs[Keys.NUANCE_MODE] ?: false
        val showStatsBar = prefs[Keys.SHOW_STATS_BAR] ?: false
        val smartActionIconsEnabled = prefs[Keys.SMART_ACTION_ICONS_ENABLED] ?: true
        val redactionStyleName = prefs[Keys.DEFAULT_REDACTION_STYLE] ?: RedactionStyle.BLUR.name
        val defaultRedactionStyle = runCatching { RedactionStyle.valueOf(redactionStyleName) }
            .getOrDefault(RedactionStyle.BLUR)
        val selectionModeName = prefs[Keys.TEXT_SELECTION_MODE] ?: LensTextSelectionMode.TAP_AND_SHEET.name
        val selectionMode = runCatching { LensTextSelectionMode.valueOf(selectionModeName) }
            .getOrDefault(LensTextSelectionMode.TAP_AND_SHEET)
        val paths = buildMap {
            prefs[Keys.MEDIAPIPE_LANG_PATH]?.takeIf { it.isNotBlank() }?.let {
                put(OptionalModelKind.MEDIAPIPE_LANG_ID, it)
            }
            prefs[Keys.LITERT_LAMA_PATH]?.takeIf { it.isNotBlank() }?.let {
                put(OptionalModelKind.LITERT_LAMA_INPAINT, it)
            }
            prefs[Keys.LITERT_LM_PATH]?.takeIf { it.isNotBlank() }?.let {
                put(OptionalModelKind.LITERT_LM_NUANCE, it)
            }
            prefs[Keys.MEDIAPIPE_SEGMENTER_PATH]?.takeIf { it.isNotBlank() }?.let {
                put(OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER, it)
            }
            prefs[Keys.MEDIAPIPE_DECISION_PATH]?.takeIf { it.isNotBlank() }?.let {
                put(OptionalModelKind.MEDIAPIPE_DECISION_MAKER, it)
            }
        }
        val enabledMap = mapOf(
            OptionalModelKind.MEDIAPIPE_LANG_ID to (prefs[Keys.MEDIAPIPE_LANG_ENABLED] ?: true),
            OptionalModelKind.LITERT_LAMA_INPAINT to (prefs[Keys.LITERT_LAMA_ENABLED] ?: true),
            OptionalModelKind.LITERT_LM_NUANCE to nuance,
            OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER to (prefs[Keys.MEDIAPIPE_SEGMENTER_ENABLED] ?: true),
            OptionalModelKind.MEDIAPIPE_DECISION_MAKER to (prefs[Keys.MEDIAPIPE_DECISION_ENABLED] ?: true)
        )
        UserPreferences(
            appLanguage = appLanguage,
            targetLanguageCode = targetLang,
            ocrScriptProfile = script,
            nuanceModeEnabled = nuance,
            showStatsBar = showStatsBar,
            smartActionIconsEnabled = smartActionIconsEnabled,
            defaultRedactionStyle = defaultRedactionStyle,
            lensTextSelectionMode = selectionMode,
            modelPaths = paths,
            modelEnabled = enabledMap
        )
    }

    suspend fun setAppLanguage(language: AppLanguage) {
        context.offlineLensDataStore.edit { it[Keys.APP_LANGUAGE] = language.name }
    }

    suspend fun setTargetLanguage(languageCode: String) {
        context.offlineLensDataStore.edit { it[Keys.TARGET_LANGUAGE] = languageCode }
    }

    suspend fun setOcrScriptProfile(profile: OcrScriptProfile) {
        context.offlineLensDataStore.edit { it[Keys.OCR_SCRIPT] = profile.name }
    }

    suspend fun setShowStatsBar(enabled: Boolean) {
        context.offlineLensDataStore.edit { it[Keys.SHOW_STATS_BAR] = enabled }
    }

    suspend fun setSmartActionIconsEnabled(enabled: Boolean) {
        context.offlineLensDataStore.edit { it[Keys.SMART_ACTION_ICONS_ENABLED] = enabled }
    }

    suspend fun setDefaultRedactionStyle(style: RedactionStyle) {
        context.offlineLensDataStore.edit { it[Keys.DEFAULT_REDACTION_STYLE] = style.name }
    }

    suspend fun setLensTextSelectionMode(mode: LensTextSelectionMode) {
        context.offlineLensDataStore.edit { it[Keys.TEXT_SELECTION_MODE] = mode.name }
    }

    suspend fun setNuanceModeEnabled(enabled: Boolean) {
        setModelEnabled(OptionalModelKind.LITERT_LM_NUANCE, enabled)
    }

    suspend fun setModelEnabled(kind: OptionalModelKind, enabled: Boolean) {
        context.offlineLensDataStore.edit { prefs ->
            val key = when (kind) {
                OptionalModelKind.MEDIAPIPE_LANG_ID -> Keys.MEDIAPIPE_LANG_ENABLED
                OptionalModelKind.LITERT_LAMA_INPAINT -> Keys.LITERT_LAMA_ENABLED
                OptionalModelKind.LITERT_LM_NUANCE -> Keys.NUANCE_MODE
                OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER -> Keys.MEDIAPIPE_SEGMENTER_ENABLED
                OptionalModelKind.MEDIAPIPE_DECISION_MAKER -> Keys.MEDIAPIPE_DECISION_ENABLED
            }
            prefs[key] = enabled
        }
    }

    suspend fun setAllModelsEnabled(enabled: Boolean) {
        context.offlineLensDataStore.edit { prefs ->
            prefs[Keys.MEDIAPIPE_LANG_ENABLED] = enabled
            prefs[Keys.LITERT_LAMA_ENABLED] = enabled
            prefs[Keys.NUANCE_MODE] = enabled
            prefs[Keys.MEDIAPIPE_SEGMENTER_ENABLED] = enabled
            prefs[Keys.MEDIAPIPE_DECISION_ENABLED] = enabled
        }
    }

    suspend fun setModelPath(kind: OptionalModelKind, path: String?) {
        context.offlineLensDataStore.edit { prefs ->
            val key = when (kind) {
                OptionalModelKind.MEDIAPIPE_LANG_ID -> Keys.MEDIAPIPE_LANG_PATH
                OptionalModelKind.LITERT_LAMA_INPAINT -> Keys.LITERT_LAMA_PATH
                OptionalModelKind.LITERT_LM_NUANCE -> Keys.LITERT_LM_PATH
                OptionalModelKind.MEDIAPIPE_INTERACTIVE_SEGMENTER -> Keys.MEDIAPIPE_SEGMENTER_PATH
                OptionalModelKind.MEDIAPIPE_DECISION_MAKER -> Keys.MEDIAPIPE_DECISION_PATH
            }
            if (path.isNullOrBlank()) {
                prefs.remove(key)
            } else {
                prefs[key] = path
            }
        }
    }
}
