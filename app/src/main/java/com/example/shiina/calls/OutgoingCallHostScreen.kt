package com.example.shiina.calls

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.example.shiina.remoteapp.TelecomCallPort
import kotlinx.coroutines.launch
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Host wrapper for [OutgoingCallRoot] (checklist #43): the Dial tab's
 * "New outgoing AI call" row now opens the finished form instead of
 * dead-ending. Dialling goes through the real [TelecomCallPort]:
 * plain calls place when the checklist is ready; an AI brief (goal /
 * questions) is reported with the port's honest refusal — this build
 * has no host runtime that runs a briefed AI conversation for
 * phone-originated calls, so nothing here pretends otherwise.
 */
@Composable
fun OutgoingCallHostScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val scope = rememberCoroutineScope()
    val port = remember(appContext) { TelecomCallPort(appContext) }
    OutgoingCallRoot(
        onBack = onBack,
        onDial = { number, simId, goal, questions ->
            scope.launch {
                val result = if (goal.isNotBlank() || questions.isNotEmpty()) {
                    port.dial(
                        number = number,
                        simId = simId,
                        task = com.example.shiina.core.calls.PhoneCallTask(
                            goal = goal,
                            questions = questions,
                        ),
                    )
                } else {
                    port.dial(number = number, simId = simId)
                }
                val message = result["message"]?.jsonPrimitive?.contentOrNull
                    ?: result["error"]?.jsonPrimitive?.contentOrNull
                    ?: "Call request finished."
                // The port returns JSON; surfacing its message is the host's
                // honest result path (no fake "calling" state is invented).
                android.widget.Toast.makeText(appContext, message, android.widget.Toast.LENGTH_LONG).show()
            }
        },
    )
}
