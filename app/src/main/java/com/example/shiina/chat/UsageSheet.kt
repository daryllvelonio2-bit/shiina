package com.example.shiina.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.shiina.core.model.usage.ProviderAllowance
import com.example.shiina.core.model.usage.ProviderAllowanceClient
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * P57/A8 ConversationUsageSheet with real numbers.
 *
 * - Calls/tokens: counted in ChatState.noteModelUsage from the metered model's
 *   real Usage (input+output) on every reply, and mirrored to
 *   SettingsPrefs.addUsage(context, calls, tokens) — signature
 *   `fun addUsage(context: Context, calls: Int, tokens: Int)` (read-modify-write
 *   of tokenCalls/tokenTotal). ProviderModelFactory does NOT wrap models with
 *   core MeteredModel, so ChatModels wraps before handing to brain/loop.
 * - Conversation context: the provider-reported total input of the latest
 *   main-loop call in this chat (system prompt + tools + injected
 *   memory/knowledge + history + tool results), persisted per conversation
 *   by ChatState's ConversationMeter; null until such a call succeeds.
 *   The percentage uses the effective window in effect for this session
 *   (per-session pick clamped to 500k, else the model's declared window).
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
    // IMP-187: per-run + monthly budget caps (blank = unlimited), editable here.
    var runBudget by remember { mutableStateOf(SettingsPrefs.getRunTokenBudget(context)?.toString() ?: "") }
    var monthlyBudget by remember { mutableStateOf(SettingsPrefs.getMonthlyTokenBudget(context)?.toString() ?: "") }
    var costBudget by remember { mutableStateOf(SettingsPrefs.getRunCostBudget(context) ?: "") }
    val usedTokens = state.realContextTokens()
    val window = state.effectiveContextWindowTokens()
    val pct = usedTokens?.let { contextPercent(it, window) }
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
        val source = provider?.let { com.example.shiina.settings.allowanceRouteFor(it).source }
        val key = provider?.apiKeys?.firstOrNull { it.isNotBlank() }
            ?: provider?.apiKey?.takeIf { it.isNotBlank() }
        allowanceText = when {
            provider == null -> "No provider for the current model"
            source == null -> "Not available for ${provider.name}"
            key == null -> "No API key saved for ${provider.name}"
            else -> runCatching {
                withContext(Dispatchers.IO) {
                    ProviderAllowanceClient(com.example.shiina.core.net.NetProxy.shared.client()).query(source, key)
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
            UsageRow("Messages in this chat", state.items.count { it is ChatItem.Msg }.toString())
            UsageRow("Main model", state.chatModel ?: com.example.shiina.settings.ProviderStore.loadMainModel(context) ?: "Default")
            UsageRow("Provider allowance", allowanceText)
            UsageRow("Model calls (this chat, real)", state.usageCalls.toString())
            UsageRow("Tokens (this chat, real)", state.usageTokens.toString())
            UsageRow("Total calls (saved)", savedCalls.toString())
            UsageRow("Total tokens (saved)", savedTokens.toString())
            // IMP-187: budgets. Blank = unlimited. At 80% of the per-run
            // budget the model is told to wrap up with a summary; at the
            // monthly cap new sends are refused.
            UsageRow("Per-run token budget (blank = none)", runBudget.ifBlank { "—" })
            UsageRow("Monthly token budget (blank = none)", monthlyBudget.ifBlank { "—" })
            UsageRow("Per-run cost budget CNY (blank = none)", costBudget.ifBlank { "—" })
            Spacer(Modifier.height(8.dp))
            Text("Run budget:", style = ShiinaType.Caption, color = c.ink2)
            BasicTextField(
                value = runBudget,
                onValueChange = { v ->
                    runBudget = v.filter(Char::isDigit)
                    SettingsPrefs.setRunTokenBudget(context, runBudget.toLongOrNull())
                },
                textStyle = ShiinaType.Body.copy(color = c.ink),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            )
            Text("Monthly budget:", style = ShiinaType.Caption, color = c.ink2)
            BasicTextField(
                value = monthlyBudget,
                onValueChange = { v ->
                    monthlyBudget = v.filter(Char::isDigit)
                    SettingsPrefs.setMonthlyTokenBudget(context, monthlyBudget.toLongOrNull())
                },
                textStyle = ShiinaType.Body.copy(color = c.ink),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            )
            Text("Run cost budget CNY (DeepSeek official only):", style = ShiinaType.Caption, color = c.ink2)
            BasicTextField(
                value = costBudget,
                onValueChange = { v ->
                    costBudget = v.filter { it.isDigit() || it == '.' }
                    SettingsPrefs.setRunCostBudget(context, costBudget.ifBlank { null })
                },
                textStyle = ShiinaType.Body.copy(color = c.ink),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            )
            UsageRow(
                "Conversation context",
                when {
                    usedTokens == null -> "No model call yet in this chat"
                    pct != null -> "$pct% · $usedTokens / $window tokens (real, last call)"
                    window > 0 -> "$usedTokens tokens (real, last call)"
                    else -> "$usedTokens tokens (real, last call; window unknown)"
                },
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

/**
 * The official allowance endpoint a saved provider maps to (see
 * `settings/Allowance.kt`); nothing is invented here.
 */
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
        Text(
            value, style = ShiinaType.Body, color = c.ink,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}
