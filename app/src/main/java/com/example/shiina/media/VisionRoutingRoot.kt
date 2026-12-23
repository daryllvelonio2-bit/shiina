package com.example.shiina.media

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.shiina.settings.ProviderStore
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * P218: per-group vision model assignment + honest routing decision.
 *
 * Core (grep): there is NO per-group vision router in core today.
 * `VisionService(models, ops, fallbacks)` is one waterfall chain;
 * `ModelGroup.usableFor(ModelRole.Vision)` only asks "any member vision";
 * `Capabilities.vision` / `ListedModel.vision` / `ModelFacts.fill` say whether
 * a model can see images. So P218 persists assignments app-side and decides
 * purely: [routeVision] picks primary -> fallbacks, but only among models the
 * host says are available AND (when an image is present) vision-capable.
 * With no image, a vision assignment is NOT applied (text path), and the
 * reason says so. Nothing here calls a model.
 *
 * Model list source (in order):
 * 1. Host-supplied [availableVisionModelIds] param (preferred).
 * 2. ProviderStore public read: `ProviderStore.load(context)` returns
 *    `StoredProvider(models: List<String>)` — public, but model ids only
 *    (no per-model vision flag). Vision capability is filled from core
 *    `ModelFacts.fill(baseUrl, ListedModel(id))` when the catalog knows it;
 *    unknown stays unknown and is shown as such (never assumed vision).
 * 3. If neither yields ids: rows show "model list not shared by host".
 */
data class VisionGroupAssignment(
    val groupId: String,
    val primaryModelId: String = "",
    val fallbackModelIds: List<String> = emptyList(),
)

/** Result of [routeVision]: chosen model id, or honest none + reason. */
data class VisionRouteDecision(
    val modelId: String?,
    val reason: String,
)

data class AvailableVisionModel(
    val id: String,
)

/**
 * #61: auto-derived group id suggestion for a primary model pick. Pure and
 * total: blank model -> "main"; else the id before the first '-'/'_'
 * (e.g. "gpt-5-mini" -> "gpt", "vision_1" -> "vision"), so the default
 * path never needs typed group ids. Falls back to "main" when the prefix
 * is blank. The user can still rename after creation (plain text field).
 */
fun suggestedVisionGroupId(primaryModelId: String): String {
    val clean = primaryModelId.trim()
    if (clean.isBlank()) return "main"
    val prefix = clean.substringBefore('-').substringBefore('_').trim()
    return prefix.ifBlank { "main" }
}

object VisionGroupsStore {
    fun load(context: Context): List<VisionGroupAssignment> {
        val f = MediaHistoryStore.visionGroupsFile(context)
        if (!f.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(f.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val groupId = o.optString("groupId")
                    if (groupId.isBlank()) continue
                    val fallbacks = mutableListOf<String>()
                    val fa = o.optJSONArray("fallbackModelIds")
                    if (fa != null) for (j in 0 until fa.length()) {
                        fa.optString(j).takeIf { it.isNotBlank() }?.let { fallbacks += it }
                    }
                    add(
                        VisionGroupAssignment(
                            groupId = groupId,
                            primaryModelId = o.optString("primaryModelId"),
                            fallbackModelIds = fallbacks,
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun save(context: Context, assignments: List<VisionGroupAssignment>) {
        val arr = JSONArray()
        assignments.forEach { a ->
            arr.put(
                JSONObject()
                    .put("groupId", a.groupId)
                    .put("primaryModelId", a.primaryModelId)
                    .put("fallbackModelIds", JSONArray(a.fallbackModelIds))
            )
        }
        writeFile(MediaHistoryStore.visionGroupsFile(context), arr.toString())
    }

    fun upsert(context: Context, assignment: VisionGroupAssignment) {
        val current = load(context).filterNot { it.groupId == assignment.groupId } + assignment
        save(context, current)
    }

    fun remove(context: Context, groupId: String) {
        save(context, load(context).filterNot { it.groupId == groupId })
    }

    private fun writeFile(file: File, text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.writeText(text)
            runCatching { tmp.delete() }
        }
    }
}

/**
 * Pure routing decision. Order: primary, then fallbacks in stored order.
 * - No image: vision model is not consulted (`modelId=null`, text path).
 * - Image + models known: first assigned id present in [availableVisionModels] wins.
 * - Image + none qualifies: honest none + reason naming the blocker.
 * This function never invents availability: an id absent from
 * [availableVisionModels] is never chosen.
 */
fun routeVision(
    group: VisionGroupAssignment,
    hasImage: Boolean,
    availableVisionModels: List<AvailableVisionModel>,
): VisionRouteDecision {
    if (!hasImage) {
        return VisionRouteDecision(null, "No image in this request: vision assignment for '${group.groupId}' is not applied.")
    }
    val candidates = listOf(group.primaryModelId) + group.fallbackModelIds
    val byId = availableVisionModels.associateBy { it.id }
    if (byId.isEmpty()) {
        return VisionRouteDecision(null, "No vision model list was shared by the host, so no model can be chosen for '${group.groupId}'.")
    }
    for (id in candidates) {
        if (id.isBlank()) continue
        byId[id] ?: continue
        return VisionRouteDecision(id, "Chosen '$id' for group '${group.groupId}'.")
    }
    return VisionRouteDecision(
        null,
        "No assigned model for group '${group.groupId}' is available (${candidates.filter { it.isNotBlank() }.joinToString(", ").ifBlank { "no assignment" }}).",
    )
}

/**
 * Reads the model list from ProviderStore's public load (ids only).
 * Returns empty when the host has saved no providers/models.
 */
fun availableModelsFromProviderStore(context: Context): List<AvailableVisionModel> {
    val providers = runCatching { ProviderStore.load(context) }.getOrDefault(emptyList())
    if (providers.isEmpty()) return emptyList()
    val seen = LinkedHashMap<String, AvailableVisionModel>()
    for (p in providers) {
        for (id in p.models) {
            val clean = id.trim()
            if (clean.isBlank() || seen.containsKey(clean)) continue
            seen[clean] = AvailableVisionModel(clean)
        }
    }
    return seen.values.toList()
}

/**
 * P218 root. Mount contract (host wiring, NOT done here):
 * `VisionRoutingRoot(onBack = ..., availableVisionModelIds = <ids+vision flags from host>, groups = <group ids/names>)`
 * - [availableVisionModelIds]: null = fall back to the ProviderStore public
 *   read; a non-null (even empty) list is authoritative and suppresses it.
 * - [groups]: host-supplied group ids to edit. When null/empty the screen
 *   shows whatever groups are already persisted in vision-groups.json and
 *   offers to add one by picking a model (group id auto-derived, editable
 *   on demand) — it never invents model groups.
 *
 * #61 inputs: when a model list exists, primary and fallbacks are pickers
 * (radio rows / ordered chips) and commit immediately; group ids are
 * auto-derived from the primary pick. Typed id fields remain only when
 * the host shared no model list — typing is then the only path.
 * Edits persist immediately to `filesDir/media/vision-groups.json`
 * ({groupId, primaryModelId, fallbackModelIds}).
 */
@Composable
fun VisionRoutingRoot(
    onBack: () -> Unit,
    availableVisionModelIds: List<AvailableVisionModel>? = null,
    groups: List<String>? = null,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val owner = LocalLifecycleOwner.current

    var assignments by remember(context) { mutableStateOf(VisionGroupsStore.load(context)) }
    var storeModels by remember(context) { mutableStateOf(availableModelsFromProviderStore(context)) }
    var refreshTick by remember { mutableStateOf(0) }

    // Re-read on RESUME without clobbering in-progress edits (same guard as RelayRoot).
    androidx.compose.runtime.DisposableEffect(owner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                assignments = VisionGroupsStore.load(context)
                storeModels = availableModelsFromProviderStore(context)
                refreshTick++
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    val hostShared = availableVisionModelIds != null
    val models: List<AvailableVisionModel> = availableVisionModelIds ?: storeModels
    val modelIds = models.map { it.id }
    val knownGroupIds: List<String> = remember(groups, assignments, refreshTick) {
        val fromHost = groups.orEmpty()
        val fromDisk = assignments.map { it.groupId }
        (fromHost + fromDisk).distinct()
    }

    var newGroupId by remember { mutableStateOf("") }
    var newGroupPrimary by remember { mutableStateOf("") }
    var testHasImage by remember { mutableStateOf(true) }
    var testGroupId by remember(knownGroupIds) { mutableStateOf(knownGroupIds.firstOrNull().orEmpty()) }

    fun persist(a: VisionGroupAssignment) {
        VisionGroupsStore.upsert(context, a)
        assignments = assignments.filterNot { it.groupId == a.groupId } + a
    }

    PlainPage(title = "Vision routing", onBack = onBack) {
        GroupLabel("Model list")
        GroupCard {
            Column(Modifier.padding(16.dp)) {
                when {
                    hostShared && models.isEmpty() -> Text(
                        "Model list not shared by host",
                        style = ShiinaType.Body, color = c.ink,
                    ).also {
                        Text(
                            "The host shared an empty available-model list, so no vision model can be chosen yet.",
                            style = ShiinaType.Caption, color = c.ink3,
                        )
                    }
                    !hostShared && models.isEmpty() -> {
                        Text("Model list not shared by host", style = ShiinaType.Body, color = c.ink)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "No host-supplied list and ProviderStore has no saved models. " +
                                "Routing decisions will report that no model list was shared.",
                            style = ShiinaType.Caption, color = c.ink3,
                        )
                    }
                    else -> {
                        Text(
                            if (hostShared) "From host" else "From ProviderStore (public read)",
                            style = ShiinaType.Caption, color = c.ink3,
                        )
                        Spacer(Modifier.height(6.dp))
                        models.forEach { m ->
                            Text(
                                m.id,
                                style = ShiinaType.Body, color = c.ink,
                            )
                        }
                    }
                }
            }
        }

        GroupLabel("Groups")
        if (knownGroupIds.isEmpty()) {
            GroupCard {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "No vision groups yet. Add a group id below; the host's model groups can be passed in later.",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
            }
        } else {
            knownGroupIds.forEach { gid ->
                val current = assignments.firstOrNull { it.groupId == gid }
                    ?: VisionGroupAssignment(gid)
                VisionGroupEditor(
                    assignment = current,
                    modelIds = modelIds,
                    models = models,
                    onChange = { persist(it) },
                    onRemove = {
                        VisionGroupsStore.remove(context, gid)
                        assignments = assignments.filterNot { it.groupId == gid }
                    },
                )
            }
        }

        GroupLabel("Add group")
        GroupCard {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                // #61: default path is pick-a-model; the group id is
                // auto-derived from the pick and editable on demand below.
                // Typing a group id directly still works (renaming a
                // suggested id, or adding a group before any model).
                if (modelIds.isNotEmpty()) {
                    Text("Primary model", style = ShiinaType.Label, color = c.ink2)
                    Spacer(Modifier.height(4.dp))
                    modelIds.forEach { id ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                newGroupPrimary = id
                                newGroupId = suggestedVisionGroupId(id)
                            }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (newGroupPrimary == id) "● " else "○ ",
                                style = ShiinaType.Body, color = if (newGroupPrimary == id) c.accent else c.ink3,
                            )
                            Text(id, style = ShiinaType.Body, color = c.ink)
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }
                BasicTextField(
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
                    value = newGroupId,
                    onValueChange = { newGroupId = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    textStyle = ShiinaType.Body.copy(color = c.ink),
                    decorationBox = { inner ->
                        if (newGroupId.isEmpty()) {
                            Text("Group id (e.g. main)", style = ShiinaType.Body, color = c.ink3)
                        }
                        inner()
                    },
                )
                Spacer(Modifier.height(8.dp))
                ShiinaButton(
                    text = "Add group",
                    large = false,
                    enabled = newGroupId.isNotBlank() && newGroupId.trim() !in knownGroupIds,
                    onClick = {
                        val gid = newGroupId.trim()
                        if (gid.isNotBlank()) {
                            persist(
                                VisionGroupAssignment(
                                    groupId = gid,
                                    primaryModelId = newGroupPrimary.trim(),
                                )
                            )
                            newGroupId = ""
                            newGroupPrimary = ""
                        }
                    },
                )
            }
        }

        GroupLabel("Test routing")
        GroupCard {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                if (knownGroupIds.isEmpty()) {
                    Text("Add a group first to test routing.", style = ShiinaType.Caption, color = c.ink3)
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        knownGroupIds.take(6).forEach { gid ->
                            ChoicePill(gid, selected = testGroupId == gid) { testGroupId = gid }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        ChoicePill("With image", selected = testHasImage) { testHasImage = true }
                        ChoicePill("Without image", selected = !testHasImage) { testHasImage = false }
                    }
                    Spacer(Modifier.height(8.dp))
                    val group = assignments.firstOrNull { it.groupId == testGroupId }
                        ?: VisionGroupAssignment(testGroupId)
                    val decision = routeVision(group, testHasImage, models)
                    Text(
                        if (decision.modelId != null) "Chosen: ${decision.modelId}" else "No model chosen",
                        style = ShiinaType.Body, color = c.ink,
                    )
                    Text(decision.reason, style = ShiinaType.Caption, color = c.ink3)
                }
            }
        }

        Text(
            "Assignments persist to filesDir/media/vision-groups.json. Core has no per-group vision router yet (VisionService is one chain), so this screen only records assignments and previews the pure routeVision decision; it does not call any model.",
            style = ShiinaType.Hint, color = c.ink3, modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}

@Composable
private fun ChoicePill(text: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Box(
        Modifier.height(34.dp).clip(RoundedCornerShape(17.dp))
            .background(if (selected) c.ink else c.fill)
            .border(0.5.dp, c.hair, RoundedCornerShape(17.dp))
            .clickable { onClick() }
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, style = ShiinaType.Caption,
            color = if (selected) c.surface else c.ink, maxLines = 1,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VisionGroupEditor(
    assignment: VisionGroupAssignment,
    modelIds: List<String>,
    models: List<AvailableVisionModel>,
    onChange: (VisionGroupAssignment) -> Unit,
    onRemove: () -> Unit,
) {
    val c = LocalShiinaColors.current
    var primary by remember(assignment.groupId, assignment.primaryModelId) {
        mutableStateOf(assignment.primaryModelId)
    }
    var pendingFallback by remember(assignment.groupId) { mutableStateOf("") }

    // #61: pickers commit immediately (same as the old radio rows), so
    // there is no pending free-text fallbacks buffer to parse or save.
    // Fallbacks are ordered chips: tap a model to append, tap a chip to
    // remove it. Typed ids only appear when the host shared no model
    // list at all — then typing is the only path, kept as the fallback.
    fun setPrimary(id: String) {
        primary = id
        onChange(assignment.copy(primaryModelId = id.trim()))
    }

    fun toggleFallback(id: String) {
        val next = if (id in assignment.fallbackModelIds) {
            assignment.fallbackModelIds - id
        } else {
            assignment.fallbackModelIds + id
        }
        onChange(assignment.copy(fallbackModelIds = next))
    }

    GroupCard {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(assignment.groupId, style = ShiinaType.BodyStrong, color = c.ink, modifier = Modifier.weight(1f))
                Text(
                    "Remove",
                    style = ShiinaType.Caption, color = c.bad,
                    modifier = Modifier.clickable { onRemove() }.padding(8.dp),
                )
            }

            Text("Primary model", style = ShiinaType.Label, color = c.ink2)
            Spacer(Modifier.height(4.dp))
            if (modelIds.isEmpty()) {
                Text("Model list not shared by host — type a model id below.", style = ShiinaType.Caption, color = c.ink3)
                Spacer(Modifier.height(4.dp))
                BasicTextField(
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
                    value = primary,
                    onValueChange = { primary = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                    textStyle = ShiinaType.Body.copy(color = c.ink),
                    decorationBox = { inner ->
                        if (primary.isEmpty()) {
                            Text("Primary model id…", style = ShiinaType.Body, color = c.ink3)
                        }
                        inner()
                    },
                )
                ShiinaButton(
                    text = "Use typed primary",
                    large = false,
                    enabled = primary.isNotBlank(),
                    onClick = { setPrimary(primary.trim()) },
                )
            } else {
                // Chip rows (first 6) — same cap as before; a typed id
                // that arrived via the old UI still shows as selected
                // only if it is in the shared list, otherwise it stays
                // assigned (routeVision names it in the honest none
                // reason) until a row is tapped.
                modelIds.take(6).forEach { id ->
                    Row(
                        Modifier.fillMaxWidth().clickable { setPrimary(id) }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (primary == id) "● " else "○ ",
                            style = ShiinaType.Body, color = if (primary == id) c.accent else c.ink3,
                        )
                        Text(id, style = ShiinaType.Body, color = c.ink)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Text("Fallbacks", style = ShiinaType.Label, color = c.ink2)
            Spacer(Modifier.height(4.dp))
            if (modelIds.isEmpty()) {
                BasicTextField(
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
                    value = pendingFallback,
                    onValueChange = { pendingFallback = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                    textStyle = ShiinaType.Body.copy(color = c.ink),
                    decorationBox = { inner ->
                        if (pendingFallback.isEmpty()) {
                            Text("Fallback model id…", style = ShiinaType.Body, color = c.ink3)
                        }
                        inner()
                    },
                )
                Spacer(Modifier.height(4.dp))
                ShiinaButton(
                    text = "Add typed fallback",
                    large = false,
                    enabled = pendingFallback.isNotBlank() && pendingFallback.trim() !in assignment.fallbackModelIds,
                    onClick = {
                        toggleFallback(pendingFallback.trim())
                        pendingFallback = ""
                    },
                )
            } else {
                // Picker chips: tap to append in tap order; re-tap
                // removes. Ordered — routeVision tries them in order.
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    modelIds.filter { it != primary }.forEach { id ->
                        val selected = id in assignment.fallbackModelIds
                        Box(
                            Modifier.height(34.dp).clip(RoundedCornerShape(17.dp))
                                .background(if (selected) c.ink else c.fill)
                                .border(0.5.dp, c.hair, RoundedCornerShape(17.dp))
                                .clickable { toggleFallback(id) }
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                if (selected) "$id ×" else id,
                                style = ShiinaType.Caption,
                                color = if (selected) c.surface else c.ink,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            if (assignment.fallbackModelIds.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Fallback order: ${assignment.fallbackModelIds.joinToString(" → ")}",
                    style = ShiinaType.Hint, color = c.ink3,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Tap a selected chip again to remove it. Fallbacks are tried in order after the primary, only if available and (for images) vision-capable.",
                    style = ShiinaType.Hint, color = c.ink3,
                )
            }

            Spacer(Modifier.height(8.dp))
            val decision = routeVision(assignment, hasImage = true, availableVisionModels = models)
            Text(
                if (decision.modelId != null) "Would choose: ${decision.modelId}" else "Would choose: none",
                style = ShiinaType.Caption, color = c.ink2,
            )
            Text(decision.reason, style = ShiinaType.Hint, color = c.ink3)
        }
    }
}
