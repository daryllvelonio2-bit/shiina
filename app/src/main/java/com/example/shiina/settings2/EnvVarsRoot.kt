package com.example.shiina.settings2

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.settings.KeyCipher
import com.example.shiina.settings.KeystoreKeyCipher
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.LabeledField
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.SecretField
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * P227 EnvVars destination — NEW settings2 root.
 *
 * Persisted name → sealed-value map at `filesDir/settings/env.json`
 * (org.json, same library [com.example.shiina.settings.SettingsPrefs] and
 * [com.example.shiina.settings.ProviderStore] use). Values are sealed through
 * the existing public pair — [com.example.shiina.settings.KeystoreKeyCipher]
 * (the app's `KeyCipher`, AndroidKeyStore) + [SecretEnvelope.sealText] /
 * [SecretEnvelope.openText] from `:core` — exactly the way ProviderStore seals
 * API keys. The file therefore never holds a plaintext value; the UI shows
 * only a masked "••••••" plus, while editing, the value just typed. A value
 * that cannot be sealed (keystore unusable) is refused with an honest error
 * and nothing is written — the same fail-closed rule ProviderStore follows
 * (`ProviderStore.kt:137-142`), never a plaintext fallback.
 *
 * Consumer (P121/P207): plugin scripts read these through [loadValues]
 * (ChatLoopRunner passes it as PluginScriptRunner's envProvider). They do
 * not reach model calls — the page says so instead of claiming they do.
 *
 * Checklist #81: the add form now uses the shared [LabeledField] /
 * [SecretField] components (ui/components) instead of this file's private
 * EnvField + inline masked value field, and deleting a variable asks for
 * confirmation first (the TEST-163/IMP-108 expectation) instead of firing
 * on the row tap. Storage, sealing and the save flow are untouched.
 *
 * UNWIRED (P227/P240): no host caller mounts `EnvVarsRoot` yet (missing
 * ShiinaApp/FeaturePages mount, host-owned). Its storage helpers are
 * `internal` (not private) so the P240 eval harness can bind them from
 * `app/src/androidTest/.../evalharness/` without a UI drive. (Stale note:
 * FeaturePages now mounts this root for Feature.ENV_VARS.)
 */
internal fun envFile(context: Context): File =
    File(context.applicationContext.filesDir, "settings/env.json")

internal fun envCipher(): KeyCipher = KeystoreKeyCipher()

/** Names only — values stay sealed in the file. Returns empty on a missing/unreadable file. */
internal fun loadEnvNames(context: Context): List<String> = runCatching {
    val file = envFile(context)
    if (!file.exists()) emptyList()
    else {
        val doc = JSONObject(file.readText())
        buildList {
            doc.keys().forEach { name -> if (name.isNotBlank()) add(name) }
        }.sorted()
    }
}.getOrDefault(emptyList())

/** Seals every value first; writes nothing at all if any seal fails. Returns the error or null. */
internal fun saveEnv(context: Context, entries: Map<String, String>): String? {
    val cipher = envCipher()
    val sealed = LinkedHashMap<String, String>()
    for ((name, value) in entries) {
        val text = runCatching { SecretEnvelope.sealText(cipher, value) }.getOrNull()
            ?: return "Could not seal \"$name\" (keystore unusable right now); nothing was saved."
        sealed[name] = text
    }
    return runCatching {
        val file = envFile(context)
        file.parentFile?.mkdirs()
        val doc = JSONObject()
        sealed.forEach { (name, text) -> doc.put(name, text) }
        file.writeText(doc.toString())
        null
    }.getOrElse { "Could not write ${fileLabel(filePath(context))}: ${it.message ?: "I/O error"}" }
}

private fun filePath(context: Context): String = envFile(context).absolutePath
private fun fileLabel(path: String): String = path.substringAfterLast('/')

internal fun deleteEnv(context: Context, name: String): Boolean = runCatching {
    val file = envFile(context)
    if (!file.exists()) return@runCatching false
    val doc = JSONObject(file.readText())
    doc.remove(name)
    file.writeText(doc.toString())
    true
}.getOrDefault(false)

/**
 * Sealed values for plugin scripts (P121/P207): opens every entry through
 * the same [envCipher] + [SecretEnvelope.openText] pair [saveEnv] sealed
 * with. Fail-closed: a missing/unreadable/corrupt file yields an empty
 * map, and an entry that will not open (or whose name cannot be a process
 * env key) is skipped — never a plaintext fallback. Call off the main
 * thread (file + keystore reads).
 */
internal fun loadValues(context: Context): Map<String, String> = runCatching {
    val file = envFile(context)
    if (!file.exists()) {
        emptyMap()
    } else {
        val doc = JSONObject(file.readText())
        val cipher = envCipher()
        buildMap {
            doc.keys().forEach { key ->
                if (key.isBlank() || key.contains('=') || key.contains('\u0000')) return@forEach
                val plain = runCatching { SecretEnvelope.openText(cipher, doc.optString(key)) }.getOrNull()
                if (plain != null) put(key, plain)
            }
        }
    }
}.getOrDefault(emptyMap())

/** Masked, never the plaintext: "••••••". */
private const val MASK = "••••••"

@Composable
fun EnvVarsRoot(onBack: () -> Unit) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var names by remember(context) { mutableStateOf(loadEnvNames(context)) }
    var newName by remember { mutableStateOf("") }
    var newValue by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var savedNote by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<String?>(null) }

    fun add() {
        val name = newName.trim()
        when {
            name.isBlank() -> error = "Enter a variable name first."
            name in names -> error = "\"$name\" already exists; delete it first to replace it."
            else -> {
                error = null
                savedNote = null
                scope.launch(Dispatchers.IO) {
                    // Re-read + merge inside the one write so an existing entry is never dropped.
                    val current = runCatching {
                        val file = envFile(context)
                        if (!file.exists()) emptyMap<String, String>() else {
                            val doc = JSONObject(file.readText())
                            val cipher = envCipher()
                            buildMap {
                                doc.keys().forEach { key ->
                                    val plain = runCatching { SecretEnvelope.openText(cipher, doc.optString(key)) }.getOrNull()
                                    if (plain != null) put(key, plain)
                                }
                            }
                        }
                    }.getOrDefault(emptyMap())
                    val failure = saveEnv(context, current + (name to newValue))
                    withContext(Dispatchers.Main) {
                        if (failure == null) {
                            names = loadEnvNames(context)
                            newName = ""
                            newValue = ""
                            savedNote = "Saved \"$name\" sealed on this phone."
                        } else {
                            error = failure
                        }
                    }
                }
            }
        }
    }

    PlainPage(title = "Environment variables", onBack = onBack) {
        GroupLabel("Saved on this phone")
        GroupCard {
            if (names.isEmpty()) {
                ListRow(
                    "No variables yet",
                    subtitle = "Add one below. Values are sealed and shown masked.",
                    first = true, chevron = false,
                )
            } else {
                names.forEachIndexed { idx, name ->
                    ListRow(
                        title = name,
                        value = MASK,
                        first = idx == 0,
                        chevron = false,
                        trailing = {
                            // IMP-108: deletion lives on this Delete button
                            // only — tapping the row does nothing (no onClick
                            // below), so the secret cannot be removed by a
                            // stray row tap. The button opens the confirmation
                            // dialog; only its Delete button deletes.
                            Text(
                                "Delete", style = ShiinaType.Caption, color = c.bad,
                                modifier = Modifier.clickable(role = Role.Button) { pendingDelete = name }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                            )
                        },
                    )
                }
            }
        }
        GroupLabel("Add variable")
        GroupCard {
            LabeledField("Name", newName, { newName = it })
            SecretField("Value", newValue, { newValue = it })
        }
        if (error != null) {
            Text(error!!, style = ShiinaType.Caption, color = c.bad, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        }
        if (savedNote != null) {
            Text(savedNote!!, style = ShiinaType.Caption, color = c.ok, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        }
        ShiinaButton("Save variable", { add() }, enabled = newName.isNotBlank(), large = false)
        FooterNote(
            "Stored sealed at filesDir/settings/env.json (AndroidKeyStore via SecretEnvelope). " +
                "Plugin scripts read these at run time; they do not change model calls."
        )
    }

    val target = pendingDelete
    if (target != null) {
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(target, style = ShiinaType.BodyStrong, color = c.ink) },
            text = {
                Text(
                    "Delete this sealed variable from this phone? Plugin scripts will no longer receive it. This cannot be undone.",
                    style = ShiinaType.Caption, color = c.ink2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    scope.launch(Dispatchers.IO) {
                        deleteEnv(context, target)
                        withContext(Dispatchers.Main) { names = loadEnvNames(context) }
                    }
                }) { Text("Delete", color = c.bad) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel", color = c.ink) }
            },
        )
    }
}
