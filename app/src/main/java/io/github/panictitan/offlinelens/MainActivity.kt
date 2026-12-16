package io.github.panictitan.offlinelens

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.panictitan.offlinelens.qs.OfflineLensTileService
import io.github.panictitan.offlinelens.ui.ProvideAppLocale
import io.github.panictitan.offlinelens.ui.TranslatorScreen
import io.github.panictitan.offlinelens.ui.TranslatorViewModel
import io.github.panictitan.offlinelens.ui.theme.OfflineLensTheme

class MainActivity : ComponentActivity() {

    private val translatorViewModel: TranslatorViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (savedInstanceState == null) {
            dispatchIncomingIntent(intent)
        }

        setContent {
            val uiState by translatorViewModel.uiState.collectAsStateWithLifecycle()
            ProvideAppLocale(appLanguage = uiState.appLanguage) {
                OfflineLensTheme {
                    TranslatorScreen(viewModel = translatorViewModel)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dispatchIncomingIntent(intent)
    }

    private fun dispatchIncomingIntent(incoming: Intent?) {
        if (incoming == null) return
        val action = incoming.action ?: return
        if (action == OfflineLensTileService.ACTION_OPEN_LANDING) {
            translatorViewModel.openFreshLandingScreen()
            return
        }
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_VIEW) return

        val uri: Uri = when (action) {
            Intent.ACTION_SEND -> {
                IntentCompat.getParcelableExtra(incoming, Intent.EXTRA_STREAM, Uri::class.java)
                    ?: incoming.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            }
            Intent.ACTION_VIEW -> {
                incoming.data
                    ?: incoming.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            }
            else -> null
        } ?: return

        val scheme = uri.scheme?.lowercase()
        if (scheme != "content" && scheme != "file") return

        val resolvedMime = incoming.type
            ?.takeIf { it.startsWith("image/") }
            ?: runCatching { contentResolver.getType(uri) }.getOrNull()
            ?: ""

        if (resolvedMime.isBlank() || resolvedMime.startsWith("image/")) {
            translatorViewModel.handleSharedImage(uri = uri)
        }
    }
}
