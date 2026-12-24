package com.example.shiina.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import com.example.shiina.core.safety.gate.IrrevAction
import com.example.shiina.core.safety.gate.SafetyPolicies
import com.example.shiina.core.safety.gate.SafetyRule
import com.example.shiina.core.safety.gate.SafetyRuleAction
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainLazyPage
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.components.SearchField
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.lazyGroupRowShape
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaSpacing
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * IMP-190: manage per-app / per-action safety rules.
 *
 * Replaces the two hard-coded package toggles that used to sit on the
 * Decision-model page. Every row here writes through [SafetyPolicyStore]
 * into the same [SafetyPolicies] document the runner loads for each run,
 * and [ConfirmDecision] enforces it next to the irreversible gate:
 * ALWAYS_ASK forces asking even in Auto, AUTO_ALLOW skips asking except
 * for payments and irreversible hits, DENY refuses the step outright.
 *
 * Picking an installed app fills the package field; the action and mode
 * pickers narrow the rule. An exact app-plus-action rule beats a per-app
 * rule, which beats an every-app action rule, which beats the global
 * Ask/Auto mode.
 */
@Composable
fun SafetyPoliciesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    // Reload on every recomposition entry: returning from the editor
    // must never show a stale remember-cached copy.
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    val loaded = SafetyPolicyStore.load(context)
    var rules by remember(context, tick) { mutableStateOf(loaded?.rules.orEmpty()) }
    var selectedPkg by remember { mutableStateOf("") }
    var selectedAction by remember { mutableStateOf<String?>(null) }
    var selectedMode by remember { mutableStateOf(SafetyRuleAction.DEFAULT) }
    var editingIndex by remember { mutableStateOf<Int?>(null) }
    var editingPkg by remember { mutableStateOf("") }
    var packageText by remember { mutableStateOf("") }
    var actionText by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var showEditor by remember { mutableStateOf(false) }
    val apps by produceState<List<InstalledApp>?>(initialValue = null, context) {
        value = withContext(Dispatchers.IO) {
            InstalledApps.list(context.applicationContext)
        }
    }

    fun persist(next: List<SafetyRule>) {
        rules = next
        SafetyPolicyStore.save(context, SafetyPolicies(next))
        tick++
    }

    fun upsert() {
        val pkg = packageText.trim().ifBlank { "*" }
        runCatching {
            SafetyRule(
                app = pkg,
                action = actionText.trim().ifBlank { null },
                mode = selectedMode,
            )
        }.map { rule ->
            val next = rules.toMutableList()
            val idx = editingIndex
            if (idx != null && idx in next.indices) next[idx] = rule else next += rule
            persist(next)
            showEditor = false
            editingIndex = null
        }
    }

    PlainLazyPage(title = "Safety policies", onBack = onBack) {
        item(key = "intro", contentType = { "intro" }) {
            FooterNote(
                "Rules override the global Ask/Auto mode for one app or one kind of action. " +
                    "Payments and irreversible steps can never be auto-allowed.",
            )
        }
        // ---- current rules ----
        item(key = "rules-label", contentType = { "label" }) {
            GroupLabel("Rules (${rules.size})")
        }
        if (rules.isEmpty()) {
            item(key = "rules-empty", contentType = { "row" }) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .clip(lazyGroupRowShape(0, 1)).background(LocalShiinaColors.current.surface),
                ) {
                    ListRow(
                        "No custom rules",
                        subtitle = "Every app follows the global Ask/Auto mode.",
                        first = true, chevron = false,
                    )
                }
            }
        } else {
            items(rules.size, key = { "rule-$it" }, contentType = { "row" }) { idx ->
                val rule = rules[idx]
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .clip(lazyGroupRowShape(idx, rules.size)).background(LocalShiinaColors.current.surface),
                ) {
                    ListRow(
                        title = ruleTitle(rule, apps.orEmpty()),
                        subtitle = ruleSubtitle(rule),
                        first = idx == 0, chevron = false,
                        trailing = {
                            Text(
                                "Edit",
                                style = ShiinaType.Caption,
                                color = LocalShiinaColors.current.accent,
                                modifier = Modifier
                                    .clickable(role = Role.Button) {
                                        editingIndex = idx
                                        editingPkg = rule.app
                                        packageText = rule.app
                                        actionText = rule.action.orEmpty()
                                        selectedPkg = rule.app
                                        selectedAction = rule.action
                                        selectedMode = rule.mode
                                        showEditor = true
                                    }
                                    .padding(ShiinaSpacing.md),
                            )
                            Text(
                                "Remove",
                                style = ShiinaType.Caption,
                                color = LocalShiinaColors.current.bad,
                                modifier = Modifier
                                    .clickable(role = Role.Button) {
                                        persist(rules.filterIndexed { i, _ -> i != idx })
                                    }
                                    .padding(ShiinaSpacing.md),
                            )
                        },
                    )
                }
            }
        }
        item(key = "add", contentType = { "action" }) {
            Spacer(Modifier.height(ShiinaSpacing.md))
            ShiinaButton(
                text = if (showEditor) "Editing rule below" else "+ Add rule",
                onClick = {
                    editingIndex = null
                    editingPkg = ""
                    packageText = ""
                    actionText = ""
                    selectedPkg = ""
                    selectedAction = null
                    selectedMode = SafetyRuleAction.DEFAULT
                    showEditor = true
                },
                enabled = !showEditor,
                large = false,
            )
            Spacer(Modifier.height(ShiinaSpacing.lg))
        }

        if (showEditor) {
            item(key = "editor-label", contentType = { "label" }) {
                GroupLabel(if (editingIndex == null) "New rule" else "Edit rule")
            }
            item(key = "editor-app", contentType = { "row" }) {
                PackageField(
                    value = packageText,
                    onChange = {
                        packageText = it
                        selectedPkg = it.trim()
                    },
                    placeholder = "Package name, or * for every app",
                )
            }
            item(key = "editor-action-label", contentType = { "label" }) {
                GroupLabel("Action (optional)")
            }
            item(key = "editor-action", contentType = { "row" }) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .clip(lazyGroupRowShape(0, 2)).background(LocalShiinaColors.current.surface),
                ) {
                    ActionChoiceRow(
                        title = "Every action in the app",
                        subtitle = "Applies to all taps, sends and deletes there.",
                        selected = actionText.isBlank(),
                    ) {
                        actionText = ""
                        selectedAction = null
                    }
                    ActionDivider()
                    for (action in IrrevAction.entries) {
                        ActionChoiceRow(
                            title = action.name,
                            subtitle = actionBlurb(action),
                            selected = actionText == action.name,
                        ) {
                            actionText = action.name
                            selectedAction = action.name
                        }
                        if (action != IrrevAction.entries.last()) ActionDivider()
                    }
                }
            }
            item(key = "editor-mode-label", contentType = { "label" }) {
                GroupLabel("When this matches")
            }
            item(key = "editor-mode", contentType = { "row" }) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .clip(lazyGroupRowShape(0, 1)).background(LocalShiinaColors.current.surface),
                ) {
                    RadioRow(
                        "Always ask",
                        "Pause for confirmation even in Auto mode.",
                        selected = selectedMode == SafetyRuleAction.ALWAYS_ASK,
                        plain = true,
                        first = true,
                    ) { selectedMode = SafetyRuleAction.ALWAYS_ASK }
                    RadioRow(
                        "Auto-allow",
                        "Skip asking. Never applies to payments or irreversible steps.",
                        selected = selectedMode == SafetyRuleAction.AUTO_ALLOW,
                        plain = true,
                        first = false,
                    ) { selectedMode = SafetyRuleAction.AUTO_ALLOW }
                    RadioRow(
                        "Deny",
                        "Refuse the step outright, in every mode.",
                        selected = selectedMode == SafetyRuleAction.DENY,
                        plain = true,
                        first = false,
                    ) { selectedMode = SafetyRuleAction.DENY }
                    RadioRow(
                        "Use global mode",
                        "Fall back to Ask/Auto for this app.",
                        selected = selectedMode == SafetyRuleAction.DEFAULT,
                        plain = true,
                        first = false,
                    ) { selectedMode = SafetyRuleAction.DEFAULT }
                }
            }
            item(key = "editor-save", contentType = { "action" }) {
                Spacer(Modifier.height(ShiinaSpacing.md))
                ShiinaButton(text = "Save rule", onClick = { upsert() }, large = false)
                Text(
                    "Cancel",
                    style = ShiinaType.Body,
                    color = LocalShiinaColors.current.accent,
                    modifier = Modifier
                        .padding(ShiinaSpacing.md)
                        .clickable(role = Role.Button) {
                            showEditor = false
                            editingIndex = null
                        },
                )
                Spacer(Modifier.height(ShiinaSpacing.lg))
            }
        }

        // ---- installed apps picker ----
        item(key = "apps-label", contentType = { "label" }) {
            GroupLabel("Installed apps")
        }
        item(key = "apps-search", contentType = { "search" }) {
            SearchField(query, { query = it }, "Search apps", Modifier.padding(bottom = 12.dp))
        }
        val appList = apps.orEmpty()
        val shown = appList.filter {
            query.isBlank() || it.label.contains(query, ignoreCase = true) || it.pkg.contains(query, ignoreCase = true)
        }
        when {
            apps == null -> item(key = "apps-loading", contentType = { "row" }) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .clip(lazyGroupRowShape(0, 1)).background(LocalShiinaColors.current.surface),
                ) {
                    ListRow("Reading installed apps…", subtitle = "Listing apps on this phone.", first = true, chevron = false)
                }
            }
            shown.isEmpty() -> item(key = "apps-empty", contentType = { "row" }) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .clip(lazyGroupRowShape(0, 1)).background(LocalShiinaColors.current.surface),
                ) {
                    ListRow(
                        "No apps listed",
                        subtitle = "Type a package name above, or * for every app.",
                        first = true, chevron = false,
                    )
                }
            }
            else -> items(shown.size, key = { "app-$it" }, contentType = { "row" }) { idx ->
                val app = shown[idx]
                val current = rules.firstOrNull { it.app == app.pkg && it.action == null }
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .clip(lazyGroupRowShape(idx, shown.size)).background(LocalShiinaColors.current.surface),
                ) {
                    ListRow(
                        title = app.label,
                        subtitle = app.pkg,
                        first = idx == 0, chevron = false,
                        value = current?.let { modeLabel(it.mode) },
                        onClick = {
                            packageText = app.pkg
                            selectedPkg = app.pkg
                            actionText = ""
                            selectedAction = null
                            if (current != null) {
                                editingIndex = rules.indexOf(current)
                                editingPkg = app.pkg
                                selectedMode = current.mode
                            } else {
                                editingIndex = null
                                editingPkg = ""
                            }
                            showEditor = true
                        },
                    )
                }
            }
        }
        item(key = "footer", contentType = { "footer" }) {
            FooterNote(
                "Tap an app to set its rule. An exact app-plus-action rule beats a per-app rule. " +
                    "Deny and Always ask apply even in Auto mode; payments are never auto-allowed.",
            )
        }
    }
}

private fun modeLabel(mode: SafetyRuleAction): String = when (mode) {
    SafetyRuleAction.DEFAULT -> "Global"
    SafetyRuleAction.ALWAYS_ASK -> "Always ask"
    SafetyRuleAction.AUTO_ALLOW -> "Auto-allow"
    SafetyRuleAction.DENY -> "Deny"
}

private fun ruleTitle(rule: SafetyRule, apps: List<InstalledApp>): String {
    val label = apps.firstOrNull { it.pkg == rule.app }?.label
    val appName = label ?: rule.app
    return if (rule.action == null) appName else "$appName · ${rule.action}"
}

private fun ruleSubtitle(rule: SafetyRule): String = when (rule.mode) {
    SafetyRuleAction.DEFAULT -> "Uses the global Ask/Auto mode."
    SafetyRuleAction.ALWAYS_ASK -> "Always ask before acting."
    SafetyRuleAction.AUTO_ALLOW -> "Auto-allow (payments and irreversible steps still ask)."
    SafetyRuleAction.DENY -> "Deny: refuse these steps outright."
}

private fun actionBlurb(action: IrrevAction): String = when (action) {
    IrrevAction.send -> "Sending a message or file."
    IrrevAction.pay -> "Paying money."
    IrrevAction.delete -> "Deleting something."
    IrrevAction.order -> "Placing an order."
    IrrevAction.submit -> "Submitting a form."
    IrrevAction.other -> "Any other irreversible-looking step."
}

@Composable
private fun ActionDivider() {
    val c = LocalShiinaColors.current
    Box(
        Modifier.fillMaxWidth().padding(start = 60.dp).height(0.5.dp).background(c.hair),
    )
}

@Composable
private fun ActionChoiceRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalShiinaColors.current
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .clickable(role = Role.RadioButton) { onClick() }
            .semantics {
                this.selected = selected
                role = Role.RadioButton
                stateDescription = if (selected) "Selected" else "Not selected"
            }
            .padding(horizontal = ShiinaSpacing.xl, vertical = ShiinaSpacing.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(22.dp).clip(CircleShape)
                .background(if (selected) c.ink else androidx.compose.ui.graphics.Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Box(Modifier.size(10.dp).clip(CircleShape).background(c.surface))
        }
        Spacer(Modifier.width(ShiinaSpacing.lg))
        Column(Modifier.weight(1f)) {
            Text(title, style = ShiinaType.Body, color = c.ink)
            Text(subtitle, style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(top = ShiinaSpacing.xxs))
        }
    }
}

@Composable
private fun PackageField(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
) {
    val c = LocalShiinaColors.current
    Column(
        modifier = Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp)).background(c.surface)
            .padding(horizontal = ShiinaSpacing.lg, vertical = ShiinaSpacing.md),
    ) {
        Text("Package", style = ShiinaType.Caption, color = c.ink3)
        Spacer(Modifier.height(ShiinaSpacing.xxs))
        BasicTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth()
                .semantics {
                    testTag = "safety/package-field"
                    contentDescription = "Package name"
                },
            singleLine = true,
            cursorBrush = SolidColor(c.accent),
            textStyle = ShiinaType.Body.copy(color = c.ink),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) Text(placeholder, style = ShiinaType.Body, color = c.ink3)
                    inner()
                }
            },
        )
    }
}
