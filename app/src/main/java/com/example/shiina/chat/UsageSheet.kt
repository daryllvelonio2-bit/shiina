package com.example.shiina.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.core.model.usage.AllowanceSource
import com.example.shiina.core.model.usage.ProviderAllowance
import com.example.shiina.core.model.usage.ProviderAllowanceClient
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * P57/A8 ConversationUsageSheet with real numbers.
 *
 * - Calls/tokens: counted in ChatState.noteModelUsage from the metered model's
 *   real Usage (input+output) on every reply, and mirrored to
 *   SettingsPrefs.addUsage(context, calls, tokens) — signature
 *   `fun addUsage(context: Context, calls: Int, tokens: Int)` (read-modify-write
 *   of tokenCalls/tokenTotal). ProviderModelFactory does NOT wrap models with
 *   core MeteredModel, so ChatModels wraps before handing to brain/loop.
 * - Context %: TokenEstimate.of(all visible message text) over the model's
 *   capabilities.contextTokens; labelled "est." — the estimate is over chat
 *   text only, not the full request (system/tools), so it is an estimate.
 * - Current model: chatModel override, else the persisted main model.
 * - Allowance: core ProviderAllowanceClient queried for the current model's
 *   provider when it is a known source (DeepSeek/Kimi/SiliconFlow/OpenRouter);
 *   any other provider, a missing key, or a failed check is shown as such.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationUsageSheet(state: ChatState, onDismiss: () -> Unit) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState()
    val savedCalls = remember { SettingsPrefs.getTokenCalls(context) }
    val savedTokens = remember { SettingsPrefs.getTokenTotal(context) }
    val estTokens = state.estimatedContextTokens()
    val window = state.contextWindowTokens()
    val pct = if (window > 0) (estTokens * 100 / window) else null
    // P57 allowance: query the current model's provider balance/limit with
    // core ProviderAllowanceClient when the provider is a known source;
    // otherwise say so instead of inventing a number.
    val currentModel = state.chatModel ?: com.example.shiina.settings.ProviderStore.loadMainModel(context)
    val allowanceProvider = remember(context, currentModel) {
        com.example.shiina.settings.ProviderStore.load(context)
            .firstOrNull { p -> currentModel != null && currentModel in p.models }
    }
    var allowanceText by remember { mutableStateOf("Checking…") }
    LaunchedEffect(allowanceProvider) {
        val provider = allowanceProvider
        val source = provider?.let { allowanceSourceFor(it.name, it.baseUrl) }
        val key = provider?.apiKeys?.firstOrNull { it.isNotBlank() }
            ?: provider?.apiKey?.takeIf { it.isNotBlank() }
        allowanceText = when {
            provider == null -> "No provider for the current model"
            source == null -> "Not available for ${provider.name}"
            key == null -> "No API key saved for ${provider.name}"
            else -> runCatching {
                withContext(Dispatchers.IO) {
                    ProviderAllowanceClient(OkHttpClient()).query(source, key)
                }
            }.fold(
                { allowanceLabel(it) },
                { "Check failed (${it::class.simpleName ?: "error"})" },
            )
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = c.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text("Conversation usage and context", style = ShiinaType.Title, color = c.ink)
            Spacer(Modifier.height(16.dp))
            UsageRow("Messages in this chat", state.items.size.toString())
            UsageRow("Main model", state.chatModel ?: com.example.shiina.settings.ProviderStore.loadMainModel(context) ?: "Default")
            UsageRow("Provider allowance", allowanceText)
            UsageRow("Model calls (this chat, real)", state.usageCalls.toString())
            UsageRow("Tokens (this chat, real)", state.usageTokens.toString())
            UsageRow("Total calls (saved)", savedCalls.toString())
            UsageRow("Total tokens (saved)", savedTokens.toString())
            UsageRow(
                "Context used (est.)",
                if (pct != null) "$pct% · ~$estTokens / $window tokens (estimate)" else "~$estTokens tokens est. (window unknown)",
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** The official allowance endpoint a saved provider maps to, if it is a known source. */
private fun allowanceSourceFor(name: String, baseUrl: String): AllowanceSource? {
    val hay = ("$name $baseUrl").lowercase()
    return when {
        "deepseek" in hay -> AllowanceSource.DeepSeek
        "moonshot" in hay || "kimi" in hay -> AllowanceSource.Kimi
        "siliconflow" in hay -> AllowanceSource.SiliconFlow
        "openrouter" in hay -> AllowanceSource.OpenRouter
        else -> null
    }
}

private fun allowanceLabel(allowance: ProviderAllowance): String = when (allowance) {
    is ProviderAllowance.Balance -> allowance.amounts
        .joinToString(", ") { "${it.amount} ${it.currency}" }
        .ifBlank { "No balance reported" }
    is ProviderAllowance.KeyLimit -> allowance.remaining?.let { remaining ->
        "${remaining.amount} ${remaining.currency} remaining" +
            (allowance.reset?.let { " · resets $it" } ?: "")
    } ?: "No spending limit set on this key"
}

@Composable
private fun UsageRow(label: String, value: String) {
    val c = LocalShiinaColors.current
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = ShiinaType.Body, color = c.ink2)
        Text(value, style = ShiinaType.Body, color = c.ink)
    }
}
