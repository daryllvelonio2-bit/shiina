package com.example.shiina.media

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.example.shiina.core.model.ImageAspect
import com.example.shiina.core.model.VideoBackends
import com.example.shiina.settings.Ability
import com.example.shiina.settings.MediaSettingsPorts
import com.example.shiina.settings.ProviderModelFactory
import com.example.shiina.settings.ProviderStore
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.settings.StoredProvider
import com.example.shiina.settings.VendorDirectoryRequest
import com.example.shiina.settings.Vendors
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * D3/M16: the image and video model pages.
 *
 * Upstream groups the models by provider — one group per connected vendor that
 * can do the job — and puts a "try draw" / "try clip" action on the selected
 * row; the image/video-only vendors (Kling) get their own key page here
 * instead of the chat form. This file is that page for both abilities:
 *
 * - a group per saved provider that can draw/clip, listing the vendor's
 *   documented model ids plus anything saved for that provider, and the
 *   picked model even when it is in neither;
 * - a group per media-only vendor that has a key saved through
 *   [MediaServiceKeys] (no chat endpoint, so it is connected on this page);
 * - rows to add a provider (the capability-filtered catalogue) and to connect
 *   a media-only vendor on the spot.
 *
 * The try action runs one real request through [MediaSettingsPorts]; the result
 * is written on the row and never invented — a failure shows the reason.
 */

/** One provider (or media service) group on the page. */
private class MediaGroup(
    val id: String,
    val name: String,
    val models: List<String>,
    val provider: StoredProvider?,
    val serviceId: String? = null,
)

private sealed interface TryState {
    data object Idle : TryState
    data object Running : TryState
    data object Ok : TryState
    data class Failed(val reason: String) : TryState
}

@Composable
fun ImageModelPage(
    onBack: () -> Unit,
    onAddProvider: (() -> Unit)? = null,
    onGenerate: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    var picked by remember { mutableStateOf(SettingsPrefs.getImageModel(context)) }
    var version by remember { mutableStateOf(0) }
    var keyPageFor by remember { mutableStateOf<String?>(null) }
    keyPageFor?.let { id ->
        MediaServiceKeyPage(
            vendorId = id,
            onBack = { keyPageFor = null; version++ },
            onSaved = { keyPageFor = null; version++ },
        )
        return
    }
    MediaModelPage(
        title = "Image model",
        lead = "Pick which model draws for you. The pick here is what tasks and the generate page use.",
        ability = Ability.Image,
        groups = remember(context, version, picked) { providerGroups(context, Ability.Image, picked) },
        services = remember(context, version, picked) { serviceGroups(context, Ability.Image, picked) },
        picked = picked,
        onPick = { _, model -> SettingsPrefs.setImageModel(context, model); picked = model },
        onClear = { SettingsPrefs.setImageModel(context, null); picked = null },
        tryOne = { group, model -> tryImage(context, group, model) },
        onVersion = { version++ },
        onAddProvider = onAddProvider,
        onAddService = { keyPageFor = it },
        onDeleteService = { id -> MediaServiceKeys.remove(context, id); version++ },
        onGenerate = onGenerate,
        onBack = onBack,
    )
}

@Composable
fun VideoModelPage(
    onBack: () -> Unit,
    onAddProvider: (() -> Unit)? = null,
    onGenerate: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    var picked by remember { mutableStateOf(SettingsPrefs.getVideoModel(context)) }
    var version by remember { mutableStateOf(0) }
    var keyPageFor by remember { mutableStateOf<String?>(null) }
    keyPageFor?.let { id ->
        MediaServiceKeyPage(
            vendorId = id,
            onBack = { keyPageFor = null; version++ },
            onSaved = { keyPageFor = null; version++ },
        )
        return
    }
    MediaModelPage(
        title = "Video model",
        lead = "Pick which model generates video. Duration, aspect and resolution are chosen per request, not here.",
        ability = Ability.Video,
        groups = remember(context, version, picked) { providerGroups(context, Ability.Video, picked) },
        services = remember(context, version, picked) { serviceGroups(context, Ability.Video, picked) },
        picked = picked,
        onPick = { _, model -> SettingsPrefs.setVideoModel(context, model); picked = model },
        onClear = { SettingsPrefs.setVideoModel(context, null); picked = null },
        tryOne = { group, model -> tryVideo(context, group, model) },
        onVersion = { version++ },
        onAddProvider = onAddProvider,
        onAddService = { keyPageFor = it },
        onDeleteService = { id -> MediaServiceKeys.remove(context, id); version++ },
        onGenerate = onGenerate,
        onBack = onBack,
    )
}

@Composable
private fun MediaModelPage(
    title: String,
    lead: String,
    ability: Ability,
    groups: List<MediaGroup>,
    services: List<MediaGroup>,
    picked: String?,
    onPick: (MediaGroup, String) -> Unit,
    onClear: () -> Unit,
    tryOne: suspend (MediaGroup, String) -> TryState,
    onVersion: () -> Unit,
    onAddProvider: (() -> Unit)?,
    onAddService: (String) -> Unit,
    onDeleteService: (String) -> Unit,
    onGenerate: (() -> Unit)?,
    onBack: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var test by remember { mutableStateOf<TryState>(TryState.Idle) }
    var testTarget by remember { mutableStateOf<String?>(null) }
    PlainPage(title = title, onBack = onBack) {
        Text(lead, style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        GroupCard {
            RadioRow(
                title = "None",
                subtitle = "Nothing is picked; the tools say so instead of guessing.",
                selected = picked == null, plain = true,
            ) { onClear(); test = TryState.Idle }
        }
        val all = groups + services
        if (all.isEmpty()) {
            Spacer(Modifier.height(12.dp))
            FooterNote("No provider here can do that yet. Connect one below.")
        }
        all.forEach { group ->
            GroupLabel(group.name)
            GroupCard {
                // The picked model shows even when the provider does not list it.
                val shown = (group.models + listOfNotNull(picked)).distinct().filter { it.isNotBlank() }
                shown.forEachIndexed { idx, model ->
                    val on = model == picked
                    RadioRow(
                        title = model,
                        subtitle = if (group.serviceId != null) "Media service" else group.provider?.name,
                        selected = on, plain = idx == 0,
                    ) {
                        onPick(group, model)
                        test = TryState.Idle
                        testTarget = model
                    }
                    if (on) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.height(32.dp).clip(RoundedCornerShape(11.dp))
                                    .background(if (test == TryState.Running) c.fill else c.ink)
                                    .clickable(enabled = test != TryState.Running) {
                                        test = TryState.Running
                                        testTarget = model
                                        scope.launch {
                                            val outcome = tryOne(group, model)
                                            test = outcome
                                            onVersion()
                                        }
                                    }.padding(horizontal = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    when (test) {
                                        TryState.Running -> "Trying…"
                                        TryState.Ok -> "Answered"
                                        is TryState.Failed -> "Try again"
                                        TryState.Idle -> if (ability == Ability.Video) "Try a clip" else "Try a draw"
                                    },
                                    style = ShiinaType.Caption,
                                    color = if (test == TryState.Running) c.ink2 else c.surface,
                                )
                            }
                            Text(
                                when {
                                    testTarget != model -> ""
                                    test is TryState.Failed -> (test as TryState.Failed).reason
                                    test == TryState.Ok -> "The service answered; nothing was saved to your library."
                                    else -> ""
                                },
                                style = ShiinaType.Hint,
                                color = if (test is TryState.Failed) c.bad else c.ink3,
                            )
                        }
                    }
                }
                group.serviceId?.let { id ->
                    ListRow(
                        "Remove this service",
                        subtitle = "Deletes the saved key for ${group.name} on this phone.",
                        chevron = false, danger = true,
                    ) { onDeleteService(id) }
                }
                // A model the list does not name (a relay's own id) can be typed
                // in — the same last row upstream puts under every group.
                if (group.serviceId == null) {
                    ManualModelRow(
                        group = group,
                        onUse = { typed ->
                            onPick(group, typed)
                            test = TryState.Idle
                            testTarget = typed
                        },
                    )
                }
            }
        }
        GroupLabel("Add")
        GroupCard {
            ListRow(
                "+ Add provider",
                subtitle = "One catalogue, filtered to what can do this",
                first = true,
            ) {
                VendorDirectoryRequest.pending.value = VendorDirectoryRequest.Ask(ability)
                onAddProvider?.invoke()
            }
            // Only the vendors with no chat endpoint are connected here; Kling is the one.
            Vendors.all.filter { v -> v.chatUrls.isEmpty() && videoOnly(v, ability) }.forEach { v ->
                val saved = MediaServiceKeys.keyFor(context, v.id) != null
                ListRow(
                    v.name,
                    subtitle = if (ability == Ability.Image) "Images only · its own key page" else "Video only · its own key page",
                    value = if (saved) "Connected" else null,
                ) { onAddService(v.id) }
            }
        }
        if (onGenerate != null) {
            Spacer(Modifier.height(8.dp))
            ShiinaButton("Open the generate page", { onGenerate() }, large = false)
        }
        FooterNote("A try action sends one real request with a fixed prompt; it costs what your provider charges.")
    }
}

/**
 * The last row of a provider group: type a model id the list does not name and
 * use it (upstream keeps the same escape hatch under every media group).
 */
@Composable
private fun ManualModelRow(group: MediaGroup, onUse: (String) -> Unit) {
    val c = LocalShiinaColors.current
    var typed by remember(group.id) { mutableStateOf("") }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Other model", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.width(104.dp))
        BasicTextField(
            value = typed, onValueChange = { typed = it }, modifier = Modifier.weight(1f), singleLine = true,
            textStyle = ShiinaType.Body.copy(color = c.ink, fontFamily = FontFamily.Monospace),
            decorationBox = { inner ->
                Box {
                    if (typed.isEmpty()) {
                        Text(
                            group.models.firstOrNull() ?: "model id",
                            style = ShiinaType.Body, color = c.ink3,
                        )
                    }
                    inner()
                }
            },
        )
        Text(
            "Use",
            style = ShiinaType.Caption,
            color = if (typed.isNotBlank()) c.accent else c.ink3,
            modifier = Modifier.padding(start = 8.dp).clickable(enabled = typed.isNotBlank()) { onUse(typed.trim()) },
        )
    }
}

/** True when this media-only vendor does [ability] (image vendors are not video-only). */
private fun videoOnly(v: com.example.shiina.settings.Vendor, ability: Ability): Boolean =
    if (ability == Ability.Image) v.image != null && v.video.isEmpty() else v.video.isNotEmpty()

/** The saved providers that can do [ability], one group each. */
private fun providerGroups(context: Context, ability: Ability, picked: String?): List<MediaGroup> =
    ProviderStore.load(context).mapNotNull { provider ->
        val canDo = when (ability) {
            Ability.Image -> ProviderModelFactory.kindOf(provider) != ProviderModelFactory.KIND_ANTHROPIC
            else -> VideoBackends.forBaseUrl(provider.baseUrl) != null
        }
        if (!canDo) null else MediaGroup(provider.name, provider.name, modelsFor(provider, ability, picked), provider)
    }

/** The media-only vendors with a saved key, one group each. */
private fun serviceGroups(context: Context, ability: Ability, picked: String?): List<MediaGroup> =
    Vendors.all.filter { v ->
        v.chatUrls.isEmpty() && MediaServiceKeys.keyFor(context, v.id) != null && when (ability) {
            Ability.Image -> v.image != null
            else -> v.video.isNotEmpty()
        }
    }.map { v ->
        val documented = if (ability == Ability.Image) v.imageModels else v.videoModels
        MediaGroup(v.id, v.name, (documented + listOfNotNull(picked)).distinct(), null, v.id)
    }

/**
 * The model ids one provider's group offers: the vendor's documented ids when
 * the catalogue knows the vendor, otherwise exactly what the provider reports,
 * plus the picked model when it is neither. Never invented.
 */
private fun modelsFor(provider: StoredProvider, ability: Ability, picked: String?): List<String> {
    val vendor = Vendors.of(provider)
    val documented = when {
        vendor == null -> emptyList()
        ability == Ability.Image -> vendor.imageModels
        else -> vendor.videoModels
    }
    val saved = provider.models
    val base = if (documented.isNotEmpty()) documented else saved
    return (base + saved + listOfNotNull(picked)).filter { it.isNotBlank() }.distinct()
}

private suspend fun tryImage(context: Context, group: MediaGroup, model: String): TryState {
    val port = if (group.serviceId != null) {
        MediaSettingsPorts.imagePortForService(context, group.serviceId, model)
    } else {
        group.provider?.let { MediaSettingsPorts.imagePortFor(context, it, model) }
    } ?: return TryState.Failed("This model has no working image client on this phone.")
    return try {
        val images = withContext(Dispatchers.IO) { port.generate("a red apple on a white table", ImageAspect.Square, 1) }
        if (images.isEmpty()) TryState.Failed("The service returned no image.") else TryState.Ok
    } catch (t: Throwable) {
        TryState.Failed(t.message?.take(200) ?: "The attempt failed.")
    }
}

private suspend fun tryVideo(context: Context, group: MediaGroup, model: String): TryState {
    val port = if (group.serviceId != null) {
        MediaSettingsPorts.videoPortForService(context, group.serviceId, model)
    } else {
        group.provider?.let { MediaSettingsPorts.videoPortFor(context, it, model) }
    } ?: return TryState.Failed("This model has no working video client on this phone.")
    return try {
        val caps = port.capabilities
        val out = withContext(Dispatchers.IO) {
            port.generate(
                "A red apple slowly rotating on a white table",
                caps.durations.first, caps.aspects.first(),
                caps.resolutions.minBy { r -> r.filter(Char::isDigit).toIntOrNull() ?: Int.MAX_VALUE },
            )
        }
        if (out.file == null && out.uri == null) TryState.Failed("The service returned no video.") else TryState.Ok
    } catch (t: Throwable) {
        TryState.Failed(t.message?.take(200) ?: "The attempt failed.")
    }
}

/**
 * D3/M16: the key page of a media-only vendor (Kling). Its official address is
 * shown, not editable; the key is saved into [MediaServiceKeys] and the
 * vendor's first documented model becomes the saved pick.
 */
@Composable
fun MediaServiceKeyPage(vendorId: String, onBack: () -> Unit, onSaved: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val vendor = Vendors.byId(vendorId)
    if (vendor == null) {
        PlainPage(title = vendorId, onBack = onBack) {
            GroupCard { ListRow("Unknown service", first = true, chevron = false, subtitle = "This id is not in the catalogue.") }
        }
        return
    }
    val backend = vendor.video.firstNotNullOfOrNull { VideoBackends.of(it) }
    val official = backend?.defaultBaseUrl ?: vendor.baseUrl.orEmpty()
    var key by remember(vendorId) { mutableStateOf(MediaServiceKeys.keyFor(context, vendorId).orEmpty()) }
    var saved by remember(vendorId) { mutableStateOf(false) }
    PlainPage(title = vendor.name, onBack = onBack) {
        GroupCard {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text("Address", style = ShiinaType.Body, color = c.ink3)
                Text(
                    official.ifBlank { "Set by the service" },
                    Modifier.padding(top = 4.dp),
                    style = ShiinaType.Caption.copy(fontFamily = FontFamily.Monospace), color = c.ink2,
                )
            }
            Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp).background(c.hair))
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("API Key", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.width(84.dp))
                BasicTextField(
                    value = key, onValueChange = { key = it }, modifier = Modifier.weight(1f), singleLine = true,
                    textStyle = ShiinaType.Body.copy(color = c.ink, fontFamily = FontFamily.Monospace),
                    decorationBox = { inner -> Box { if (key.isEmpty()) Text("sk-…", style = ShiinaType.Body, color = c.ink3); inner() } },
                )
            }
        }
        vendor.keyUrl?.let { site ->
            Text(
                "Get an API key ↗", style = ShiinaType.Caption, color = c.accent,
                modifier = Modifier.padding(vertical = 8.dp).clickable {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(site))) }
                },
            )
        }
        FooterNote(
            if (saved) "Saved. The model list above now offers this service." else
                "The key stays on this phone, sealed with this phone's keystore key, and survives backup/restore.",
        )
        Spacer(Modifier.height(8.dp))
        ShiinaButton(
            "Save",
            onClick = {
                if (MediaServiceKeys.put(context, vendorId, key.trim())) {
                    val first = vendor.imageModels.firstOrNull() ?: vendor.videoModels.firstOrNull()
                    if (first != null) {
                        if (ability(vendor) == Ability.Image) SettingsPrefs.setImageModel(context, first)
                        if (ability(vendor) == Ability.Video) SettingsPrefs.setVideoModel(context, first)
                    }
                    saved = true
                    onSaved()
                }
            },
            enabled = key.isNotBlank(),
        )
    }
}

/** The one ability a media-only vendor is connected for here. */
private fun ability(vendor: com.example.shiina.settings.Vendor): Ability =
    if (vendor.video.isNotEmpty()) Ability.Video else Ability.Image
