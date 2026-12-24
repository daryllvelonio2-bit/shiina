package com.example.shiina.voice

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * Reusable system speech-engine rows (P156), kept after M19 moved the page.
 *
 * The old "Voice model" page (engine list, read-aloud toggle, rate/pitch
 * sliders, preview) is gone: read-aloud is now [ReadAloudRoot], which owns
 * the engine, voice, rate and reader, and [SpeechInputRoot] owns the
 * recognition side. What is left here is the shared engine picker
 * ([SystemTtsRows] + [VoicePickerSheet]) that the read-aloud page opens.
 * Engine choice still persists through [com.example.shiina.settings.SettingsPrefs]
 * (`ttsEngine`) and voice/rate/pitch stay in [VoicePrefs].
 */

/** System TTS engine rows (P156), reusable inside any plain-list page. */
@Composable
fun SystemTtsRows(
    engines: List<String>,
    chosen: String?,
    onPick: (String?) -> Unit,
) {
    GroupCard {
        RadioRow(
            title = "System default",
            subtitle = "Let Android choose the speech engine",
            selected = chosen == null,
            plain = true,
            first = true,
            onClick = { onPick(null) },
        )
        engines.forEachIndexed { index, engine ->
            RadioRow(
                title = engine,
                subtitle = if (index == 0) "Installed on this phone" else null,
                selected = chosen == engine,
                plain = true,
                first = false,
                onClick = { onPick(engine) },
            )
        }
        if (engines.isEmpty()) {
            Text(
                "No text-to-speech engine is installed on this phone.",
                style = ShiinaType.Caption,
                color = LocalShiinaColors.current.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
}

/** Bottom sheet with the installed engines; the read-aloud page opens it from its "Engine" row. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoicePickerSheet(
    engines: List<String>,
    chosen: String?,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.surface,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text("Speech engine", style = ShiinaType.Title, color = c.ink)
            Spacer(Modifier.height(4.dp))
            Text(
                "Installed text-to-speech engines on this phone. The voice itself is picked under Read aloud > Voice.",
                style = ShiinaType.Caption,
                color = c.ink3,
            )
            Spacer(Modifier.height(12.dp))
            SystemTtsRows(
                engines = engines,
                chosen = chosen,
                onPick = { engine ->
                    onPick(engine)
                    onDismiss()
                },
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}
