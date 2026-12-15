package com.example.shiina.settings2

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.example.shiina.settings.SettingsPrefs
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
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * P227 WebSearch destination — NEW settings2 root.
 *
 * The provider toggle IS the real persisted choice: [SettingsPrefs.getWebSearch]
 * / `setWebSearch` (values Off / Built-in / Provider, normalised by
 * [com.example.shiina.settings.normalizeWebSearch]) — the same field the
 * existing `Feature.WEB_SEARCH` page edits (`FeaturePages.kt:136-140`), so this
 * root and that page can never disagree. The endpoint field is this page's own
 * persisted value (`filesDir/settings/websearch.json`, org.json): no
 * SettingsPrefs endpoint field exists today (grep: only `webSearch`), so the
 * endpoint lives here and the page says that. "Test" is reachability only — a
 * real [HttpURLConnection] HEAD/GET to the endpoint, reporting the HTTP status
 * code or the failure; it never claims search results.
 */
private fun webSearchFile(context: Context): File =
    File(context.applicationContext.filesDir, "settings/websearch.json")

private fun loadEndpoint(context: Context): String = runCatching {
    val file = webSearchFile(context)
    if (!file.exists()) "" else JSONObject(file.readText()).optString("endpoint")
}.getOrDefault("")

private fun saveEndpoint(context: Context, endpoint: String) {
    runCatching {
        val file = webSearchFile(context)
        file.parentFile?.mkdirs()
        file.writeText(JSONObject().put("endpoint", endpoint.trim()).toString())
    }
}

/** Reachability only: returns "HTTP <code>" or a short failure reason. Never throws. */
private fun probeEndpoint(endpoint: String): String {
    val url = runCatching { URL(endpoint.trim()) }.getOrNull()
        ?: return "Not a valid URL — enter an http:// or https:// address."
    if (url.protocol != "http" && url.protocol != "https") {
        return "Only http:// and https:// endpoints can be tested."
    }
    return runCatching {
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "HEAD"
            connectTimeout = 8000
            readTimeout = 8000
            instanceFollowRedirects = true
        }
        try {
            "Reachable — HTTP ${conn.responseCode}"
        } finally {
            conn.disconnect()
        }
    }.getOrElse { failure ->
        val message = failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName
        "Not reachable: $message"
    }
}

@Composable
fun WebSearchRoot(onBack: () -> Unit) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var provider by remember(context) { mutableStateOf(SettingsPrefs.getWebSearch(context)) }
    var endpoint by remember(context) { mutableStateOf(loadEndpoint(context)) }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }

    PlainPage(title = "Web search", onBack = onBack) {
        GroupLabel("Provider")
        GroupCard {
            listOf("Off", "Built-in", "Provider").forEachIndexed { idx, option ->
                RadioRow(
                    title = option,
                    selected = provider == option,
                    plain = idx == 0,
                ) {
                    provider = option
                    SettingsPrefs.setWebSearch(context, option)
                    result = null
                }
            }
        }
        GroupLabel("Endpoint")
        GroupCard {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Endpoint URL", style = ShiinaType.Caption, color = c.ink3)
                BasicTextField(
                    value = endpoint, onValueChange = { endpoint = it; result = null }, singleLine = true,
                    textStyle = ShiinaType.Body.copy(color = c.ink, fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                        .clip(RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 10.dp),
                    decorationBox = { inner ->
                        androidx.compose.foundation.layout.Box {
                            if (endpoint.isEmpty()) {
                                Text("https://…", style = ShiinaType.Body, color = c.ink3)
                            }
                            inner()
                        }
                    },
                )
            }
            ListRow(
                "Saved endpoint",
                subtitle = "Stored on this device (filesDir/settings/websearch.json); the provider toggle above is the shared SettingsPrefs choice.",
                first = false, chevron = false,
            )
        }
        ShiinaButton(
            if (testing) "Testing…" else "Test endpoint",
            onClick = {
                if (testing || endpoint.isBlank()) return@ShiinaButton
                saveEndpoint(context, endpoint)
                testing = true
                result = null
                scope.launch {
                    val outcome = withContext(Dispatchers.IO) { probeEndpoint(endpoint) }
                    testing = false
                    result = outcome
                }
            },
            enabled = !testing && endpoint.isNotBlank(),
            large = false,
        )
        if (result != null) {
            Text(result!!, style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }
        FooterNote("The test checks reachability only — it never claims search results.")
    }
}
