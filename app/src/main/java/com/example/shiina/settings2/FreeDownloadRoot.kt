package com.example.shiina.settings2

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.core.model.ZenFreeCatalog
import com.example.shiina.files.SandboxPortImpl
import com.example.shiina.files.sandbox.ZenFreeTransport
import com.example.shiina.settings.ProviderInfo
import com.example.shiina.settings.ProviderModelFactory
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Checklist #52: the Free provider's whole add flow, simplified to one tap.
 *
 * Before (settings/FreeDownloadPage): the provider was saved only after
 * ZenFreeTransport.ensureStarted() succeeded, inside the page's own
 * rememberCoroutineScope — so leaving the page mid-download (which the
 * page itself invited: "the download keeps going in the background")
 * cancelled the save too, and a failed download left nothing saved at all.
 *
 * After: the provider is saved immediately — its model list is the bundled
 * static ZenFreeCatalog, not a fetch (ProviderModelFactory.fetchModels
 * returns it with no network call for KIND_ZEN_FREE) — and the sandbox
 * download runs in a detached scope, so it truly outlives this page,
 * exactly as the copy promises. The next chat call retries the same
 * ensureStarted() lazily (ZenFreeModel.delegate), so an offline first
 * download never blocks saving Free.
 *
 * Same payload, same route, same transport: name "Free", base URL
 * ZEN_FREE_BASE_URL, empty key, kind ZenFree, models = ZenFreeCatalog.ids.
 * No new persistence keys or formats.
 */
object FreeDownloadStarter {

    /**
     * Detached from any page scope: leaving the Free page never cancels the
     * sandbox download. Same pattern as ZenFreeTransport.drainScope.
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Kick the one-time sandbox setup (runtime ready + CLI install +
     * forwarder start). Serialized by ZenFreeTransport's own lock, so a
     * retry or a concurrent chat call coalesces instead of double-downloading.
     * Failures surface on the page while it is open, and again — honestly —
     * as a plain error on the next chat attempt; nothing is hidden here.
     */
    fun start(context: android.content.Context, onFailure: (String) -> Unit) {
        scope.launch {
            try {
                ZenFreeTransport.bind(context)
                val sandbox = SandboxPortImpl(context.applicationContext)
                if (!sandbox.networkAllowed()) sandbox.setNetworkAllowed(true)
                ZenFreeTransport.ensureStarted()
            } catch (e: Exception) {
                onFailure("Could not set up the sandbox for Free. Check your connection, then try again.")
            }
        }
    }
}

/** The exact provider payload saved by tapping Free — one place, JVM-testable. */
fun freeProviderInfo(): ProviderInfo = ProviderInfo(
    name = ProviderModelFactory.FREE_PROVIDER_NAME,
    models = ZenFreeCatalog.ids,
    baseUrl = ProviderModelFactory.ZEN_FREE_BASE_URL,
    apiKey = "",
    kind = ProviderModelFactory.KIND_ZEN_FREE,
)

@Composable
fun FreeDownloadRoot(
    onBack: () -> Unit,
    onSaved: (ProviderInfo) -> Unit,
    onDone: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    // Live download line from the transport ("Downloading sandbox…" … null).
    val download by ZenFreeTransport.downloadState.collectAsState()

    fun run() {
        failed = false
        FreeDownloadStarter.start(context.applicationContext) { failed = true }
    }

    // Save first (the model list is local and static), then download in the
    // background. The save no longer waits on — or dies with — the download.
    LaunchedEffect(Unit) {
        onSaved(freeProviderInfo())
        run()
    }

    PlainPage(title = ProviderModelFactory.FREE_PROVIDER_NAME, onBack = onBack) {
        GroupCard {
            ListRow(
                "Saved · models read: ${ZenFreeCatalog.ids.size}",
                subtitle = "Free runs in your Linux sandbox. Nothing to type — this finishes on its own.",
                first = true,
                chevron = false,
            )
            ListRow(
                "First model",
                subtitle = ZenFreeCatalog.ids.firstOrNull() ?: "",
                value = "From sandbox",
                chevron = false,
            )
            ListRow("${ProviderModelFactory.canDoFor()} · ${ZenFreeCatalog.ids.size}", chevron = false)
            if (failed) {
                ListRow(
                    "Couldn't set up Free",
                    subtitle = "Check your connection, then tap Try again. Your saved Free provider stays — the next chat retries the setup.",
                    chevron = false,
                )
            }
        }
        // Show the live download line only while the transport reports work
        // in flight; a completed download (or one that already failed and
        // was reported above) hides the spinner instead of spinning forever.
        if (download != null) {
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = c.accent,
                )
            }
            Spacer(Modifier.height(12.dp))
            FooterNote("Leave this page any time — the download keeps going in the background.")
        }
        if (failed) {
            Spacer(Modifier.height(12.dp))
            ShiinaButton("Try again", { run() })
        }
        Spacer(Modifier.height(12.dp))
        ShiinaButton("Done", onDone)
    }
}
