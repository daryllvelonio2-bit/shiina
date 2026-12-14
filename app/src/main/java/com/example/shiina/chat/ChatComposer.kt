package com.example.shiina.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.shiina.core.ChatLogic
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.delay

@Composable
fun DockedComposer(
    state: ChatState,
    onShowPlus: () -> Unit,
    onShowModel: () -> Unit,
) {
    val c = LocalShiinaColors.current
    // hold-to-talk elapsed
    LaunchedEffect(state.holding) {
        if (state.holding) {
            state.holdSeconds = 0
            while (true) { delay(1000); state.holdSeconds++ }
        }
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
            .navigationBarsPadding().padding(top = 10.dp, bottom = 6.dp),
    ) {
        if (state.working) {
            DeskPill(state)
            Spacer(Modifier.height(8.dp))
        }
        if (state.attachments.isNotEmpty()) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                state.attachments.forEach { att ->
                    Surface(color = c.fill, shape = RoundedCornerShape(12.dp)) {
                        Row(modifier = Modifier.padding(8.dp).height(42.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(att.name, style = ShiinaType.Caption, color = c.ink, maxLines = 1)
                            Spacer(Modifier.width(6.dp))
                            Icon(Icons.Filled.Close, contentDescription = "Remove", tint = c.ink3, modifier = Modifier.size(16.dp).clickable { state.removeAttachment(att) })
                        }
                    }
                }
            }
        }
        AnimatedVisibility(state.holding) {
            ListeningCard(state)
        }
        ComposerBar(state, onShowPlus, onShowModel)
    }
}

@Composable
private fun DeskPill(state: ChatState) {
    val c = LocalShiinaColors.current
    Surface(color = c.glass, shape = RoundedCornerShape(17.dp), shadowElevation = 6.dp, border = androidx.compose.foundation.BorderStroke(0.5.dp, c.glassEdge)) {
        Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).height(22.dp), verticalAlignment = Alignment.CenterVertically) {
            PulsingDot(c.ink, 8.dp)
            Spacer(Modifier.width(8.dp))
            Text("Do the task", style = ShiinaType.Caption.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = c.ink, maxLines = 1)
            Spacer(Modifier.width(8.dp))
            Text(
                if (state.needsAnswer) "Needs you" else "Working",
                style = ShiinaType.Caption, color = if (state.needsAnswer) c.warn else c.ink2, maxLines = 1,
            )
            Spacer(Modifier.width(8.dp))
            Text(ChatLogic.formatClock(state.elapsed), style = ShiinaType.Hint, color = c.ink3)
        }
    }
}

@Composable
private fun ListeningCard(state: ChatState) {
    val c = LocalShiinaColors.current
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Surface(color = c.ink, shape = RoundedCornerShape(12.dp), modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text("Slide up to send or cancel", style = ShiinaType.Hint, color = c.surface, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
        }
        Spacer(Modifier.height(8.dp))
        Surface(color = c.glass, shape = RoundedCornerShape(20.dp), shadowElevation = 8.dp, border = androidx.compose.foundation.BorderStroke(0.5.dp, c.glassEdge)) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PulsingDot(c.accent, 10.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Listening", style = ShiinaType.Title, color = c.ink)
                    Spacer(Modifier.width(8.dp))
                    Surface(color = c.fill, shape = RoundedCornerShape(8.dp)) {
                        Text("On-device · offline", style = ShiinaType.Hint, color = c.ink2, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                    }
                    Spacer(Modifier.weight(1f))
                    Text(ChatLogic.formatClock(state.holdSeconds), style = ShiinaType.Hint, color = c.ink3)
                }
                Spacer(Modifier.height(10.dp))
                WaveformBars()
                Spacer(Modifier.height(10.dp))
                Text("Go ahead, I’m listening…", style = ShiinaType.Title.copy(fontSize = androidx.compose.ui.unit.TextUnit(17f, androidx.compose.ui.unit.TextUnitType.Sp)), color = c.ink)
                Spacer(Modifier.height(6.dp))
                Text("Let go · the words go into the box to edit", style = ShiinaType.Hint, color = c.ink3)
            }
        }
    }
}

@Composable
private fun WaveformBars() {
    val c = LocalShiinaColors.current
    val heights = listOf(10, 18, 26, 14, 30, 20, 12, 24, 16, 28, 12, 22, 16, 8)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(32.dp)) {
        heights.forEach { h ->
            Box(Modifier.width(3.dp).height(h.dp).clip(RoundedCornerShape(2.dp)).background(c.accent))
        }
    }
}

@Composable
private fun ComposerBar(state: ChatState, onShowPlus: () -> Unit, onShowModel: () -> Unit) {
    val c = LocalShiinaColors.current
    val twoLines = state.focused || state.draft.isNotEmpty() || state.working || state.chatModel != null
    val placeholder = ChatLogic.placeholder(state.hasHistory, state.working, state.needsAnswer, hasVoice = true)
    Surface(
        color = c.surface, shape = RoundedCornerShape(24.dp), shadowElevation = 10.dp,
        border = androidx.compose.foundation.BorderStroke(0.5.dp, c.glassEdge),
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
    ) {
        Column(Modifier.padding(6.dp)) {
            if (twoLines) {
                ComposerField(state, placeholder)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 2.dp)) {
                    PlusButton(onShowPlus)
                    if (state.chatModel != null) {
                        ModelChip(state)
                    }
                    Spacer(Modifier.weight(1f))
                    MicButton(state)
                    SendOrStop(state)
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    PlusButton(onShowPlus)
                    ComposerField(state, placeholder, Modifier.weight(1f))
                    MicButton(state)
                    SendOrStop(state)
                }
            }
        }
    }
}

@Composable
private fun ComposerField(state: ChatState, placeholder: String, modifier: Modifier = Modifier.fillMaxWidth()) {
    val c = LocalShiinaColors.current
    BasicTextField(
        value = state.draft,
        onValueChange = { state.draft = it },
        modifier = modifier.padding(horizontal = 8.dp)
            .onFocusChanged { state.focused = it.isFocused },
        textStyle = ShiinaType.Body.copy(color = c.ink, fontSize = androidx.compose.ui.unit.TextUnit(15.5f, androidx.compose.ui.unit.TextUnitType.Sp)),
        cursorBrush = SolidColor(c.accent),
        maxLines = 5,
        decorationBox = { inner ->
            Box {
                if (state.draft.isEmpty()) {
                    Text(placeholder, style = ShiinaType.Body, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                inner()
            }
        },
    )
}

@Composable
private fun PlusButton(onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Box(
        modifier = Modifier.size(40.dp).clip(CircleShape).clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) { Icon(ShiinaIcons.Plus, contentDescription = "Add attachment", tint = c.ink, modifier = Modifier.size(20.dp)) }
}

@Composable
private fun MicButton(state: ChatState) {
    val c = LocalShiinaColors.current
    Box(
        modifier = Modifier.size(40.dp).clip(CircleShape)
            .pointerInput(state) {
                detectTapGestures(onPress = {
                    state.holding = true
                    try { tryAwaitRelease() } finally { state.holding = false }
                })
            },
        contentAlignment = Alignment.Center,
    ) { Icon(ShiinaIcons.Waveform, contentDescription = "Hold to talk", tint = c.ink, modifier = Modifier.size(22.dp)) }
}

@Composable
private fun SendOrStop(state: ChatState) {
    val c = LocalShiinaColors.current
    val busyStop = state.working && !state.canSend
    if (busyStop) {
        Box(
            modifier = Modifier.size(40.dp).clip(CircleShape).clickable { state.stop() },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Filled.Stop, contentDescription = "Stop", tint = c.ink, modifier = Modifier.size(26.dp)) }
    } else {
        val enabled = state.canSend
        Box(
            modifier = Modifier.size(40.dp).clip(CircleShape)
                .background(if (enabled) c.ink else c.neutralSoft)
                .clickable(enabled = enabled) { state.send() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                ShiinaIcons.UpArrow, contentDescription = "Send",
                tint = if (enabled) c.bg else c.ink3, modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun ModelChip(state: ChatState) {
    val c = LocalShiinaColors.current
    Surface(color = c.neutralSoft, shape = RoundedCornerShape(14.dp), modifier = Modifier.padding(start = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 8.dp, end = 2.dp).height(28.dp)) {
            Text("✦", style = ShiinaType.Hint, color = c.ink2)
            Spacer(Modifier.width(4.dp))
            Text(state.chatModel ?: "", style = ShiinaType.Hint, color = c.ink2, maxLines = 1, modifier = Modifier.widthIn(max = 120.dp))
            Box(Modifier.size(28.dp).clip(CircleShape).clickable { state.chatModel = null }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Close, contentDescription = "Reset model", tint = c.ink2, modifier = Modifier.size(14.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlusSheet(
    state: ChatState,
    onDismiss: () -> Unit,
    onChangeModel: () -> Unit,
    onInfo: (String) -> Unit,
) {
    val c = LocalShiinaColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = c.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                QuickAction(Icons.Filled.CameraAlt, "Camera") { state.addAttachment(Attachment("Photo.jpg", "image")); onDismiss() }
                QuickAction(Icons.Filled.Photo, "Photos") { state.addAttachment(Attachment("IMG_0001.jpg", "image")); onDismiss() }
                QuickAction(Icons.Filled.FolderOpen, "Files") { state.addAttachment(Attachment("report.pdf", "file")); onDismiss() }
                QuickAction(Icons.Filled.ContentPaste, "Clipboard") { state.addAttachment(Attachment("Clipboard text", "text")); onDismiss() }
            }
            Spacer(Modifier.height(8.dp))
            Surface(color = c.surface, shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(0.5.dp, c.edge)) {
                Column {
                    PlusRowImage(Icons.Filled.CameraAlt, "Change model", state.chatModel ?: "Default") { onDismiss(); onChangeModel() }
                    PlusRowImage(Icons.Filled.ArrowUpward, "Thinking effort", "Standard") { onInfo("Thinking effort") }
                    PlusRowImage(Icons.Filled.Mic, "Teach Shiina", "Show it once and Shiina learns") { onInfo("Teach Shiina") }
                    PlusRowImage(Icons.Filled.Photo, "Skills", "3 skills") { onInfo("Skills") }
                    PlusRowImage(Icons.Filled.FolderOpen, "Saved tasks", null) { onInfo("Saved tasks") }
                    PlusRowImage(Icons.Filled.FolderOpen, "Device files", null) { onInfo("Device files") }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun QuickAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { onClick() }.padding(8.dp)) {
        Icon(icon, contentDescription = label, tint = c.ink, modifier = Modifier.size(26.dp))
        Spacer(Modifier.height(4.dp))
        Text(label, style = ShiinaType.Caption, color = c.ink2)
    }
}

@Composable
private fun PlusRowImage(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, trailing: String?, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onClick() }.padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = c.ink2, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Text(label, style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
        if (trailing != null) Text(trailing, style = ShiinaType.Caption, color = c.ink3)
        Text("  ›", style = ShiinaType.Caption, color = c.ink3)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainModelSheet(state: ChatState, defaultModel: String?, onDismiss: () -> Unit, onMoreModels: () -> Unit, options: List<Pair<String, String>>) {
    val c = LocalShiinaColors.current
    val sheetState = rememberModalBottomSheetState()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = c.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text("Main model for this chat", style = ShiinaType.Title, color = c.ink)
            Spacer(Modifier.height(4.dp))
            Text("Applies to the next task in this chat. A running task keeps its model.", style = ShiinaType.Caption, color = c.ink3)
            Spacer(Modifier.height(12.dp))
            Surface(color = c.surface, shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(0.5.dp, c.edge)) {
                Column {
                    RadioRow("Default", "Main model: ${defaultModel ?: "No main model selected"}", selected = state.chatModel == null) {
                        state.chatModel = null; onDismiss()
                    }
                    options.forEach { (name, provider) ->
                        RadioRow(name, provider, selected = state.chatModel == name) {
                            state.chatModel = name; onDismiss()
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth().clickable { onDismiss(); onMoreModels() }.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("More models", style = ShiinaType.Body, color = c.ink)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
