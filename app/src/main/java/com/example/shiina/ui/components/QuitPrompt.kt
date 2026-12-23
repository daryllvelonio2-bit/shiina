package com.example.shiina.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * Leaving the app asks first. Shiina runs work in a foreground task service,
 * so a silent back press can end a task the user still wants: "Move to
 * background" keeps everything going, "Close" stops it for real.
 * [stopsWork] is true while a task of the open conversation is running, so the
 * wording never promises to keep something that is not there.
 */
@Composable
fun QuitPrompt(
    stopsWork: Boolean,
    onDismiss: () -> Unit,
    onMoveToBackground: () -> Unit,
    onClose: () -> Unit,
) {
    val c = LocalShiinaColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Leave Shiina?", style = ShiinaType.Title, color = c.ink) },
        text = {
            Column {
                Text(
                    if (stopsWork) {
                        "A task is running now. Moving to the background keeps it working; closing stops it."
                    } else {
                        "Moving to the background leaves Shiina ready to answer; closing ends it until you open it again."
                    },
                    style = ShiinaType.Body, color = c.ink2,
                )
                Spacer(Modifier.height(6.dp))
            }
        },
        confirmButton = {
            TextButton(onClick = onMoveToBackground) {
                Text("Move to background", color = c.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onClose) {
                Text("Close", color = c.ink2)
            }
        },
        containerColor = c.surface,
    )
}
