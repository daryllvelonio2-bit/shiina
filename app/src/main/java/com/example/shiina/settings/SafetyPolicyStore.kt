package com.example.shiina.settings

import android.content.Context
import com.example.shiina.core.safety.gate.SafetyPolicies

/**
 * IMP-190 store: the user's per-app / per-action safety rules, kept in
 * the same sealed settings document as the rest of Settings (one extra
 * line-encoded field). Loaded once per run construction; null/empty =
 * global Ask/Auto mode only, exactly as before this feature.
 */
object SafetyPolicyStore {
    private const val PREFS = "shiina_safety_policies"

    fun load(context: Context): SafetyPolicies? {
        val text = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("policies", null)
            ?.takeIf { it.isNotBlank() } ?: return null
        return SafetyPolicies.parse(text).takeIf { it.rules.isNotEmpty() }
    }

    fun save(context: Context, policies: SafetyPolicies) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("policies", policies.encode())
            .apply()
    }
}
