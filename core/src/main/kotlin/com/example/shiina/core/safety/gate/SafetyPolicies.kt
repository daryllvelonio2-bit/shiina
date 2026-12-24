package com.example.shiina.core.safety.gate

import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.Serializable

/**
 * IMP-190: granular per-app / per-action safety overrides, on top of the
 * global Ask/Auto approval mode. A user rule says: for this app (or this
 * action kind everywhere) always ask (ALWAYS_ASK), auto-allow (AUTO_ALLOW),
 * deny outright (DENY), or fall back to the global policy (DEFAULT).
 *
 * Resolution order (most specific first): exact app+action, then app,
 * then action, then the global default. Payments and irreversible hits
 * can be made stricter (ALWAYS_ASK) but never auto-allowed by a rule —
 * an AUTO_ALLOW rule for a payment/irreversible step is ignored, so a
 * stray rule can never silently spend the user's money.
 */
enum class SafetyRuleAction { DEFAULT, ALWAYS_ASK, AUTO_ALLOW, DENY }

@Serializable
data class SafetyRule(
    /** Package name, or "*" for every app. */
    val app: String = "*",
    /** Action kind name (IrrevAction), or null for every action in the app. */
    val action: String? = null,
    val mode: SafetyRuleAction = SafetyRuleAction.DEFAULT,
) {
    init {
        require(app.isNotBlank()) { "safety rule app must not be blank" }
        require(action == null || action.isNotBlank()) { "safety rule action must not be blank" }
    }

    /** Specificity score: exact app+action beats app beats action beats global. */
    fun specificity(): Int = (if (app != "*") 2 else 0) + (if (action != null) 1 else 0)

    fun matches(pkg: String?, actionName: String?): Boolean {
        if (this.app != "*" && this.app != pkg) return false
        if (action != null && action != actionName) return false
        return true
    }

    companion object {
        /** Parse a stored rule line "app|action|MODE" (action may be empty). Returns null when malformed. */
        fun parse(line: String): SafetyRule? {
            val parts = line.trim().split('|')
            if (parts.size != 3) return null
            val app = parts[0].trim().ifBlank { return null }
            val action = parts[1].trim().takeIf { it.isNotEmpty() }
            val mode = runCatching { SafetyRuleAction.valueOf(parts[2].trim().uppercase()) }.getOrNull() ?: return null
            return SafetyRule(app, action, mode)
        }

        fun encode(rule: SafetyRule): String = "${rule.app}|${rule.action.orEmpty()}|${rule.mode.name}"
    }
}

/** IMP-190's policy set: an ordered rule list resolved by specificity. Pure. */
@Serializable
data class SafetyPolicies(val rules: List<SafetyRule> = emptyList()) {
    /** The winning mode for ([pkg], [actionName]), or DEFAULT when no rule matches. */
    fun resolve(pkg: String?, actionName: String? = null): SafetyRuleAction {
        var best: SafetyRule? = null
        var bestSpec = -1
        for (rule in rules) {
            if (!rule.matches(pkg, actionName)) continue
            val s = rule.specificity()
            if (s >= bestSpec) { best = rule; bestSpec = s }
        }
        return best?.mode ?: SafetyRuleAction.DEFAULT
    }

    /** Whether [mode] should force asking for a step in ([pkg], [actionName]). */
    fun alwaysAsk(pkg: String?, actionName: String? = null): Boolean =
        resolve(pkg, actionName) == SafetyRuleAction.ALWAYS_ASK

    /** Whether a user rule denies this step outright (see class KDoc). */
    fun deny(pkg: String?, actionName: String? = null): Boolean =
        resolve(pkg, actionName) == SafetyRuleAction.DENY

    /**
     * Whether [mode] auto-allows this step. Payments and irreversible
     * steps are never auto-allowed by a rule (see class KDoc).
     */
    fun autoAllows(pkg: String?, actionName: String?, payment: Boolean, irreversible: Boolean): Boolean {
        if (payment || irreversible) return false
        return resolve(pkg, actionName) == SafetyRuleAction.AUTO_ALLOW
    }

    fun encode(): String = rules.joinToString("\n") { SafetyRule.encode(it) }

    companion object {
        val EMPTY = SafetyPolicies()

        fun parse(text: String?): SafetyPolicies {
            if (text.isNullOrBlank()) return EMPTY
            return SafetyPolicies(text.lines().mapNotNull(SafetyRule::parse))
        }

        fun codecEncode(policies: SafetyPolicies): String =
            ShiinaJson.lenientKeysEncodeDefaults.encodeToString(SafetyPolicies.serializer(), policies)

        fun codecDecode(text: String): SafetyPolicies =
            runCatching { ShiinaJson.lenientKeysEncodeDefaults.decodeFromString(SafetyPolicies.serializer(), text) }
                .getOrDefault(EMPTY)
    }
}
