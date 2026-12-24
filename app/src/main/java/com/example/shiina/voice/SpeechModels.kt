package com.example.shiina.voice

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Speech-to-text helpers shared by the voice pages (P153, regrouped by M20).
 *
 * The live vendor protocols and transports are ported in this package
 * (`DoubaoProtocol.kt`, `FunAsrProtocol.kt`, `BailianProtocol.kt`, `LiveAsr.kt`,
 * `DoubaoTransport.kt`, over the shared socket in `StreamingAsrSocket.kt`) and
 * are routed from [SpeechInputScreen]: its "Try" action runs the real protocol
 * handshake ([VendorAsrRouting.probe] — Doubao initial packet / Fun-ASR
 * BaiLian opening via `probeLiveAsr`, no audio sent) and "Listen (vendor, live)"
 * runs a [VendorAsrSession] (config -> protocol -> transport -> mic PCM ->
 * partials -> final via [VendorAsrCallbacks]). Offline packs are transcribed
 * here through the enabled sherpa pack. The chat composer keeps using the
 * phone recognizer; vendor hold-to-talk inside the composer is host wiring
 * outside `voice/`.
 */

/**
 * IMP-024: process-wide trim levels that drop the warm sherpa model.
 * Only genuine pressure counts: UI_HIDDEN is a normal Home press and must
 * keep the model warm (same lesson as IMP-138/KeepAliveService). Numeric
 * comparison is unsafe (UI_HIDDEN=20 > RUNNING_CRITICAL=15 > MODERATE=60),
 * so this matches the exact critical signals plus the running-low point.
 */
internal fun shouldReleaseSherpaForTrim(level: Int): Boolean =
    level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
        level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
        level == android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE

/**
 * IMP-024: one warm sherpa recognizer per pack directory, evicted after
 * 5 minutes idle (daemon timer) instead of reloading the native model on
 * every utterance. Callers must not close the returned instance; the cache
 * owns its lifecycle. Switching the enabled pack evicts the previous entry.
 * [release] is the onTrimMemory-style hook for the host to drop the warm
 * model under memory pressure.
 */
internal object SherpaModelCache {
    private const val IDLE_EVICT_MINUTES = 5L

    @Volatile private var cachedDir: File? = null
    @Volatile private var cachedStt: SherpaOfflineStt? = null
    @Volatile private var evictTask: java.util.concurrent.ScheduledFuture<*>? = null
    private val scheduler: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "sherpa-model-cache").apply { isDaemon = true } }
    private val lock = Any()

    fun get(packDir: File): SherpaOfflineStt = synchronized(lock) {
        val existing = cachedStt
        if (existing != null && cachedDir == packDir) {
            armEvictionLocked()
            return existing
        }
        releaseLocked()
        val created = SherpaOfflineStt(packDir)
        cachedDir = packDir
        cachedStt = created
        armEvictionLocked()
        created
    }

    /** Drop the warm model now (memory-pressure hook). */
    fun release() = synchronized(lock) { releaseLocked() }

    private fun armEvictionLocked() {
        evictTask?.cancel(false)
        evictTask = scheduler.schedule({
            synchronized(lock) { releaseLocked() }
        }, IDLE_EVICT_MINUTES, TimeUnit.MINUTES)
    }

    private fun releaseLocked() {
        evictTask?.cancel(false)
        evictTask = null
        runCatching { cachedStt?.close() }
        cachedStt = null
        cachedDir = null
    }
}

/**
 * Transcribe [pcm] (16 kHz mono s16, the recorder's native rate) with the
 * enabled on-device pack (P152). Native model load is slow, hence IO.
 * Fails loudly when no pack is enabled or the pack shape is unsupported.
 * IMP-024: reuses the warm cached recognizer instead of reloading per call.
 */
internal suspend fun transcribeEnabledPack(context: Context, pcm: ShortArray): String {
    val enabled = VoicePacksStore.enabledPackName(context)
        ?: error("No on-device voice pack is enabled - enable one in Voice packs first.")
    val packDir = File(VoicePacksStore.root(context), enabled)
    return withContext(Dispatchers.IO) {
        SherpaModelCache.get(packDir).transcribe(pcm)
    }
}

/**
 * Language-picker rows the live vendor protocols can actually send (P153):
 * Auto plus every [SpeechLanguages] tag [VendorAsrRouting.languageOf] maps
 * to a concrete [AsrLanguage]. Tags the protocols cannot express (e.g.
 * es-ES, fr-FR) are not offered as choices — silently storing one and then
 * falling back to Auto at listen time would misstate what was selected.
 * The free-text field still preserves/edits any previously saved tag.
 */
internal fun vendorLanguageOptions(): List<Pair<String, String>> =
    SpeechLanguages.OPTIONS.filter { it.second.isEmpty() || VendorAsrRouting.languageOf(it.second) != AsrLanguage.Auto }

/** Human label for the protocol [VendorAsrRouting.kindOf] detects for [config] (P153). */
internal fun vendorKindLabel(config: VoicePrefs.VendorSttConfig): String = when (VendorAsrRouting.kindOf(config)) {
    VendorAsrKind.Doubao -> "Doubao (binary v3)"
    VendorAsrKind.FunAsr -> "Fun-ASR self-hosted"
    VendorAsrKind.Bailian -> "Bailian/DashScope"
}

/** One labelled plain text field row, matching the settings form look. */
@Composable
internal fun VoiceTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    secret: Boolean = false,
) {
    val c = LocalShiinaColors.current
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(label, style = ShiinaType.Caption, color = c.ink3)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            singleLine = true,
            textStyle = ShiinaType.Body.copy(color = c.ink),
            cursorBrush = SolidColor(c.accent),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        )
    }
}
