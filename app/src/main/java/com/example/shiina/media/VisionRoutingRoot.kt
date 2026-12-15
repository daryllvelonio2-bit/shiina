package com.example.shiina.media

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ListedModel
import com.example.shiina.core.model.ModelFacts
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
    /** true = known vision-capable, false = known not vision, null = unknown (not guessed). */
    val vision: Boolean?,
)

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
 * - Image + models known: first assigned id present in [availableVisionModels]
 *   with `vision != false` wins (vision==null is allowed but flagged unknown
 *   in the reason — callers that need certainty should filter beforehand).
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
        val m = byId[id] ?: continue
        if (m.vision == false) continue
        val suffix = if (m.vision == null) " (vision capability unknown for this model)" else ""
        return VisionRouteDecision(id, "Chosen '$id' for group '${group.groupId}'$suffix.")
    }
    val anyVision = availableVisionModels.any { it.vision == true }
    return VisionRouteDecision(
        null,
        if (!anyVision) {
            "None of the available models is known to support images, so group '${group.groupId}' has no vision model."
        } else {
            "No assigned model for group '${group.groupId}' is available and vision-capable (${candidates.filter { it.isNotBlank() }.joinToString(", ").ifBlank { "no assignment" }})."
        },
    )
}

/**
 * Reads the model list from ProviderStore's public load (ids only) and fills
 * the vision flag from core ModelFacts where the catalog knows it. Models the
 * catalog does not know stay `vision=null` (shown as unknown, never guessed).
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
            val filled: ListedModel = ModelFacts.fill(p.baseUrl, ListedModel(clean))
            seen[clean] = AvailableVisionModel(clean, filled.vision)
        }
    }
    return seen.values.toList()
}

/** Host-supplied model + its core capabilities (preferred source when the host passes one). */
data class HostVisionModel(val id: String, val capabilities: Capabilities?)

fun hostVisionModels(models: List<HostVisionModel>): List<AvailableVisionModel> =
    models.map { AvailableVisionModel(it.id, it.capabilities?.vision) }

/**
 * P218 root. Mount contract (host wiring, NOT done here):
 * `VisionRoutingRoot(onBack = ..., availableVisionModelIds = <ids+vision flags from host>, groups = <group ids/names>)`
 * - [availableVisionModelIds]: null = fall back to the ProviderStore public
 *   read; a non-null (even empty) list is authoritative and suppresses it.
 * - [groups]: host-supplied group ids to edit. When null/empty the screen
 *   shows whatever groups are already persisted in vision-groups.json and
 *   offers to add one by id — it never invents model groups.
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
                                "${m.id} — ${when (m.vision) { true -> "vision"; false -> "no vision"; null -> "vision unknown" }}",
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
                BasicTextField(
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
                            persist(VisionGroupAssignment(gid))
                            newGroupId = ""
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
    var fallbacksText by remember(assignment.groupId, assignment.fallbackModelIds) {
        mutableStateOf(assignment.fallbackModelIds.joinToString(", "))
    }
    var customPrimary by remember(assignment.groupId) { mutableStateOf("") }
    var customFallback by remember(assignment.groupId) { mutableStateOf("") }

    fun commit() {
        val fb = fallbacksText.split(',').map { it.trim() }.filter { it.isNotBlank() }
        onChange(assignment.copy(primaryModelId = primary.trim(), fallbackModelIds = fb))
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
            } else {
                // Chip rows (first 6) + free text for the rest.
                modelIds.take(6).forEach { id ->
                    Row(
                        Modifier.fillMaxWidth().clickable { primary = id; commit() }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (primary == id) "● " else "○ ",
                            style = ShiinaType.Body, color = if (primary == id) c.accent else c.ink3,
                        )
                        Text(id, style = ShiinaType.Body, color = c.ink)
                        val v = models.firstOrNull { it.id == id }?.vision
                        Text(
                            " — ${when (v) { true -> "vision"; false -> "no vision"; null -> "unknown" }}",
                            style = ShiinaType.Hint, color = c.ink3,
                        )
                    }
                }
            }
            BasicTextField(
                value = customPrimary,
                onValueChange = { customPrimary = it },
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                textStyle = ShiinaType.Body.copy(color = c.ink),
                decorationBox = { inner ->
                    if (customPrimary.isEmpty()) {
                        Text("Custom primary model id…", style = ShiinaType.Body, color = c.ink3)
                    }
                    inner()
                },
            )
            ShiinaButton(
                text = "Use custom primary",
                large = false,
                enabled = customPrimary.isNotBlank(),
                onClick = {
                    primary = customPrimary.trim()
                    customPrimary = ""
                    commit()
                },
            )

            Spacer(Modifier.height(10.dp))
            Text("Fallbacks (comma-separated)", style = ShiinaType.Label, color = c.ink2)
            Spacer(Modifier.height(4.dp))
            BasicTextField(
                value = fallbacksText,
                onValueChange = { fallbacksText = it },
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                textStyle = ShiinaType.Body.copy(color = c.ink),
                decorationBox = { inner ->
                    if (fallbacksText.isEmpty()) {
                        Text("model-a, model-b", style = ShiinaType.Body, color = c.ink3)
                    }
                    inner()
                },
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "Fallbacks are tried in order after the primary, only if available and (for images) vision-capable.",
                style = ShiinaType.Hint, color = c.ink3,
            )
            Spacer(Modifier.height(8.dp))
            ShiinaButton(text = "Save fallbacks", large = false, onClick = { commit() })

            Spacer(Modifier.height(8.dp))
            val decision = routeVision(assignment.copy(primaryModelId = primary.trim(), fallbackModelIds = fallbacksText.split(',').map { it.trim() }.filter { it.isNotBlank() }), hasImage = true, availableVisionModels = models)
            Text(
                if (decision.modelId != null) "Would choose: ${decision.modelId}" else "Would choose: none",
                style = ShiinaType.Caption, color = c.ink2,
            )
            Text(decision.reason, style = ShiinaType.Hint, color = c.ink3)
        }
    }
}
