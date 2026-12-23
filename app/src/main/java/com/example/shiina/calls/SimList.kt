package com.example.shiina.calls

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat

/**
 * One real SIM as read from [SubscriptionManager] (P164). [simId] is the
 * subscription id string the core dial tool accepts as `simId`; carrier/name
 * come straight from the subscription record.
 */
data class SimOption(
    val simId: String,
    val label: String,
    val carrier: String = "",
)

/**
 * Real SIM list (P164). Requires `READ_PHONE_STATE` at runtime; without it
 * (or on a read failure) returns an empty list plus the honest reason —
 * dialling then falls back to "system default SIM" only when the host's
 * onDial accepts a null simId. Never invents a SIM.
 */
@SuppressLint("MissingPermission")
fun realSimList(context: Context): Pair<List<SimOption>, String?> {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
        != PackageManager.PERMISSION_GRANTED
    ) {
        return emptyList<SimOption>() to "permission_missing: READ_PHONE_STATE (SIM list unavailable)"
    }
    val sm = context.getSystemService(SubscriptionManager::class.java)
        ?: return emptyList<SimOption>() to "SubscriptionManager unavailable on this phone"
    return runCatching {
        val infos: List<SubscriptionInfo> = sm.activeSubscriptionInfoList.orEmpty()
        infos.map { info ->
            val carrier = info.carrierName?.toString().orEmpty()
            val label = listOf(info.displayName?.toString().orEmpty(), carrier)
                .filter { it.isNotBlank() }.distinct().joinToString(" · ")
                .ifBlank { "SIM ${info.subscriptionId}" }
            SimOption(simId = info.subscriptionId.toString(), label = label, carrier = carrier)
        } to null
    }.getOrElse { e ->
        emptyList<SimOption>() to "SIM list failed: ${e.message ?: e.javaClass.simpleName}"
    }
}
