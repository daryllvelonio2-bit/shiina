package com.example.shiina.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.example.shiina.core.agent.Turn
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType

/**
 * Workers (docs/design-worker-sessions.md): persistent workers the user
 * keeps giving jobs to. The list page creates/renames/deletes workers and
 * opens one; the detail page shows its transcript (stored turns, newest
 * last), its live job card while running, queued next jobs, and a
 * composer routed through [ChatState.sendToWorker] (start / answer /
 * steer / queue by live state). All worker state lives in
 * [ConversationStore] + [WorkerStore]; this page paints it.
 */
@Composable
fun WorkersRoot(
    state: ChatState,
    onBack: () -> Unit,
    onOpenWorker: (String) -> Unit,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var tick by remember { mutableStateOf(0) }
    val workers = remember(tick) { WorkerStore.load(context) }
    var creating by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Worker?>(null) }
    var deleting by remember { mutableStateOf<Worker?>(null) }
    // Recompose on every worker state change (running/needs-you/queued).
    val revision = state.workerRevision

    fun refresh() { tick++ }

    PlainPage(
        title = "Workers",
        onBack = onBack,
        right = {
            Text(
                "New",
                style = ShiinaType.Body, color = c.ink,
                modifier = Modifier.clickable { creating = true }.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        },
    ) {
        // `revision` is read above, so status chips recompose live on every worker change.
        if (workers.isEmpty()) {
            GroupCard {
                Column(Modifier.padding(16.dp)) {
                    Text("No workers yet.", style = ShiinaType.Body, color = c.ink2)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "A worker keeps its own conversation: give it a job, come back later, and it remembers everything you gave it before.",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
            }
        } else {
            GroupCard {
                workers.forEach { worker ->
                    val status = state.workerStatus(worker.id)
                    val lastJob = remember(worker.id, tick, revision) {
                        ConversationStore.of(context).turns(worker.id).lastOrNull()?.userText
                    }
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
                                Icon(ShiinaIcons.Person, contentDescription = null, tint = c.ink2, modifier = Modifier.size(24.dp))
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(
                                Modifier.weight(1f).clickable { onOpenWorker(worker.id) },
                            ) {
                                Text(worker.name.ifBlank { "Worker" }, style = ShiinaType.Body, color = c.ink, maxLines = 1)
                                if (worker.description.isNotBlank()) {
                                    Text(worker.description, style = ShiinaType.Caption, color = c.ink2, maxLines = 2)
                                }
                                Text(
                                    when (status) {
                                        is ChatState.WorkerStatus.Running -> status.label
                                        ChatState.WorkerStatus.NeedsYou -> "Needs you"
                                        is ChatState.WorkerStatus.Queued -> "Queued · ${status.count} waiting"
                                        ChatState.WorkerStatus.Idle -> lastJob?.take(60) ?: "No jobs yet"
                                    },
                                    style = ShiinaType.Caption, color = c.ink3, maxLines = 1,
                                )
                            }
                            Icon(
                                Icons.Filled.KeyboardArrowRight, contentDescription = null,
                                tint = c.ink3.copy(alpha = 0.6f), modifier = Modifier.size(18.dp),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(onClick = { renaming = worker }) { Text("Rename", color = c.ink2) }
                            TextButton(onClick = { deleting = worker }) { Text("Delete", color = c.bad) }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        ShiinaButton(text = "New worker", onClick = { creating = true })
    }

    if (creating) {
        WorkerCreateDialog(
            onDismiss = { creating = false },
            onConfirm = { name, description ->
                creating = false
                WorkerStore.create(context, name, description)
                refresh()
            },
        )
    }
    renaming?.let { worker ->
        WorkerNameDialog(
            title = "Rename worker",
            initial = worker.name,
            confirmLabel = "Rename",
            onDismiss = { renaming = null },
            onConfirm = { name ->
                renaming = null
                WorkerStore.rename(context, worker.id, name)
                refresh()
            },
        )
    }
    deleting?.let { worker ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete worker?") },
            text = {
                Text("“${worker.name}” and its whole conversation will be deleted. Queued jobs for it are dropped too.")
            },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    state.stopWorker(worker.id)
                    state.dropWorkerRamQueue(worker.id)
                    ConversationStore.of(context).delete(worker.id)
                    WorkerStore.remove(context, worker.id)
                    refresh()
                }) { Text("Delete", color = c.bad) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

/**
 * One worker open: its stored transcript (job bubbles + collapsed cards),
 * the live card while a job runs, queued next jobs with per-item cancel,
 * and the composer. Sends go through [ChatState.sendToWorker]; the live
 * card's Stop is the per-worker interrupt, its Need options answer the
 * job through the normal resolve path only while this page is the open
 * conversation — typed sends always route correctly via sendToWorker.
 */
@Composable
fun WorkerDetailPage(
    state: ChatState,
    workerId: String,
    onBack: () -> Unit,
    onOpenRunDetail: (String) -> Unit,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val revision = state.workerRevision
    val worker = remember(workerId, revision) { WorkerStore.load(context).firstOrNull { it.id == workerId } }
    val turns = remember(workerId, revision) { ConversationStore.of(context).turns(workerId) }
    val live = state.hasLiveWorkerJob(workerId)
    val queued = state.queuedWorkerJobs(workerId)
    var draft by remember(workerId) { mutableStateOf(TextFieldValue("")) }
    var notice by remember(workerId) { mutableStateOf<String?>(null) }
    var editingInfo by remember(workerId) { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize().background(c.bg)) {
        com.example.shiina.ui.components.TopBar(title = worker?.name?.ifBlank { "Worker" } ?: "Worker", onBack = onBack)
        Column(
            modifier = Modifier.fillMaxSize().weight(1f).verticalScroll(rememberScrollState())
                .navigationBarsPadding().padding(horizontal = 16.dp),
        ) {
            Spacer(Modifier.height(4.dp))
            worker?.let { w ->
                GroupCard {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    w.description.ifBlank { "No description yet — Shiina won't know when to use this worker." },
                                    style = ShiinaType.Body, color = if (w.description.isBlank()) c.ink3 else c.ink,
                                    modifier = Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button) { editingInfo = true },
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    if (w.allowAuto) "Shiina may use this worker without asking (you can turn it off here)."
                                    else "Shiina asks before using this worker.",
                                    style = ShiinaType.Caption, color = c.ink3,
                                )
                            }
                            ShiinaSwitch(
                                checked = w.allowAuto,
                                onCheckedChange = { on ->
                                    WorkerStore.setAllowAuto(context, w.id, on)
                                    state.bumpWorkersForUi()
                                },
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        TextButton(onClick = { editingInfo = true }) { Text("Edit description", color = c.ink2) }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            if (turns.isEmpty() && !live) {
                GroupCard {
                    Column(Modifier.padding(16.dp)) {
                        Text("No jobs yet.", style = ShiinaType.Body, color = c.ink2)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Send the first job below. This worker will remember it — and everything after — for every job you give it next.",
                            style = ShiinaType.Caption, color = c.ink3,
                        )
                    }
                }
            }
            turns.forEach { turn ->
                WorkerTurnRows(
                    turn = turn,
                    onSeeProcess = { onOpenRunDetail(turn.deskTasks.first()) },
                )
            }
            // Live job: its card (stop/need/process) while it runs.
            state.workerLiveCard(workerId)?.let { card ->
                DeskTaskCardView(
                    card = card,
                    onStop = { state.stopWorker(workerId) },
                    onSeeProcess = { onOpenRunDetail(card.id) },
                    onNeed = { state.workerResolveNeed(workerId, it) },
                )
            }
            if (queued.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                queued.forEachIndexed { index, text ->
                    Surface(color = c.fill, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Queued", style = ShiinaType.Micro, color = c.accent)
                            Spacer(Modifier.width(8.dp))
                            Text(text, style = ShiinaType.Hint, color = c.ink2, maxLines = 1, modifier = Modifier.weight(1f))
                            Icon(
                                ShiinaIcons.Close, contentDescription = "Cancel queued job", tint = c.ink3,
                                modifier = Modifier.size(48.dp).clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                    state.cancelQueuedWorkerJob(workerId, index)
                                }.padding(16.dp),
                            )
                        }
                    }
                }
            }
            notice?.let { line ->
                Text(line, style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(top = 8.dp))
            }
            Spacer(Modifier.height(24.dp))
        }
        WorkerComposer(
            draft = draft,
            onDraft = { draft = it },
            onSend = {
                val text = draft.text
                when (state.sendToWorker(workerId, text)) {
                    ChatState.WorkerSend.Started -> { draft = TextFieldValue(""); notice = "Job started." }
                    ChatState.WorkerSend.Answered -> { draft = TextFieldValue(""); notice = "Answer sent." }
                    ChatState.WorkerSend.Steered -> { draft = TextFieldValue(""); notice = "Steer sent to the running job." }
                    ChatState.WorkerSend.Queued -> { draft = TextFieldValue(""); notice = "Queued as the next job." }
                    ChatState.WorkerSend.NoModel -> notice = "Add a model provider first, then Shiina can work.\nSettings › Model › Providers › + Add provider."
                    ChatState.WorkerSend.Blank -> Unit
                }
            },
            stopEnabled = live,
            onStop = { state.stopWorker(workerId) },
        )
    }
    if (editingInfo) {
        val w = worker
        WorkerDescriptionDialog(
            initial = w?.description.orEmpty(),
            onDismiss = { editingInfo = false },
            onConfirm = { desc ->
                editingInfo = false
                if (w != null) {
                    WorkerStore.setDescription(context, w.id, desc)
                    state.bumpWorkersForUi()
                }
            },
        )
    }
}

/** One stored worker turn as the page paints it: user's job words, its answer, and the collapsed job card. */
@Composable
private fun WorkerTurnRows(turn: Turn, onSeeProcess: () -> Unit) {
    if (turn.userText.isNotBlank()) {
        UserTurn(
            ChatMsg(role = Role.User, text = turn.userText, timeMs = turn.atMs),
            state = null,
        )
    }
    if (turn.outcome.isNotBlank()) {
        AssistantTurn(
            ChatMsg(
                role = Role.Assistant, text = turn.outcome, timeMs = turn.atMs,
                notes = turn.memoryNotes,
                audios = turn.audios,
                videos = turn.videos,
                hasScreenshot = turn.photos.isNotEmpty(),
            ),
            onUndoMemory = {},
            state = null,
        )
    }
    if (turn.deskTasks.isNotEmpty() && turn.outcome.isNotBlank()) {
        val taskId = turn.deskTasks.first()
        val phase = when {
            turn.outcomeSystemType == "failed" || turn.status == "failed" -> TaskPhase.Failed
            turn.outcomeSystemType == "cancelled" || turn.status == "cancelled" -> TaskPhase.Cancelled
            else -> TaskPhase.Done
        }
        DeskTaskCardView(
            card = TaskCard(
                id = taskId,
                title = turn.userText.lineSequence().firstOrNull()?.take(60)?.ifBlank { "Task" } ?: "Task",
                phase = phase,
                expanded = false,
                timeMs = turn.atMs,
                keptPage = turn.keptPage,
                audios = turn.audios,
                videos = turn.videos,
                screenshotIds = turn.photos.map { it.path.hashCode() },
                runId = turn.runId,
                liveRun = false,
            ),
            onStop = {},
            onSeeProcess = onSeeProcess,
            onNeed = {},
        )
    }
}

@Composable
private fun WorkerComposer(
    draft: TextFieldValue,
    onDraft: (TextFieldValue) -> Unit,
    onSend: () -> Unit,
    stopEnabled: Boolean,
    onStop: () -> Unit,
) {
    val c = LocalShiinaColors.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(color = c.surface, shape = RoundedCornerShape(20.dp), modifier = Modifier.weight(1f)) {
            BasicTextField(
                value = draft,
                onValueChange = onDraft,
                textStyle = ShiinaType.Body.copy(color = c.ink),
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 14.dp, vertical = 12.dp),
                decorationBox = { inner ->
                    Box {
                        if (draft.text.isEmpty()) {
                            Text("Give this worker a job…", style = ShiinaType.Body, color = c.ink3)
                        }
                        inner()
                    }
                },
            )
        }
        if (stopEnabled) {
            Box(
                modifier = Modifier.size(40.dp).clip(CircleShape).clickable(role = androidx.compose.ui.semantics.Role.Button) { onStop() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(ShiinaIcons.Close, contentDescription = "Stop job", tint = c.bad, modifier = Modifier.size(20.dp))
            }
        }
        val enabled = draft.text.isNotBlank()
        Box(
            modifier = Modifier.size(40.dp).clip(CircleShape)
                .background(if (enabled) c.ink else c.neutralSoft)
                .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button) { onSend() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                ShiinaIcons.UpArrow, contentDescription = "Send",
                tint = if (enabled) c.surface.copy(alpha = 1f) else c.ink2, modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun WorkerNameDialog(
    title: String,
    initial: String = "",
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember { mutableStateOf(TextFieldValue(initial)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            BasicTextField(
                value = value,
                onValueChange = { value = it },
                textStyle = ShiinaType.Body.copy(color = LocalShiinaColors.current.ink),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                decorationBox = { inner ->
                    Box {
                        if (value.text.isEmpty()) Text("Worker name", style = ShiinaType.Body, color = LocalShiinaColors.current.ink3)
                        inner()
                    }
                },
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(value.text) }) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Names and describes a new worker: name + when Shiina should use it. */
@Composable
private fun WorkerCreateDialog(
    onDismiss: () -> Unit,
    onConfirm: (String, String) -> Unit,
) {
    var name by remember { mutableStateOf(TextFieldValue("")) }
    var description by remember { mutableStateOf(TextFieldValue("")) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New worker") },
        text = {
            Column {
                BasicTextField(
                    value = name,
                    onValueChange = { name = it },
                    textStyle = ShiinaType.Body.copy(color = LocalShiinaColors.current.ink),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    decorationBox = { inner ->
                        Box {
                            if (name.text.isEmpty()) Text("Worker name", style = ShiinaType.Body, color = LocalShiinaColors.current.ink3)
                            inner()
                        }
                    },
                )
                Spacer(Modifier.height(12.dp))
                BasicTextField(
                    value = description,
                    onValueChange = { description = it },
                    textStyle = ShiinaType.Body.copy(color = LocalShiinaColors.current.ink),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    decorationBox = { inner ->
                        Box {
                            if (description.text.isEmpty()) {
                                Text(
                                    "When should Shiina use this worker? e.g. Use when coding the Shiina Kotlin app",
                                    style = ShiinaType.Body, color = LocalShiinaColors.current.ink3,
                                )
                            }
                            inner()
                        }
                    },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name.text, description.text) }) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Edits a worker's description (when Shiina should use it); blank clears it. */
@Composable
private fun WorkerDescriptionDialog(
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember { mutableStateOf(TextFieldValue(initial)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Worker description") },
        text = {
            BasicTextField(
                value = value,
                onValueChange = { value = it },
                textStyle = ShiinaType.Body.copy(color = LocalShiinaColors.current.ink),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                decorationBox = { inner ->
                    Box {
                        if (value.text.isEmpty()) {
                            Text(
                                "When should Shiina use this worker? e.g. Use when coding the Shiina Kotlin app",
                                style = ShiinaType.Body, color = LocalShiinaColors.current.ink3,
                            )
                        }
                        inner()
                    }
                },
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(value.text) }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
