package com.example.shiina.notifications

import android.content.Context
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.model.usage.ProactiveBudget
import com.example.shiina.core.model.usage.UsageLedger
import com.example.shiina.core.model.usage.UsagePurpose
import com.example.shiina.core.model.usage.UsageSource
import com.example.shiina.core.proactive.ProactiveCall
import com.example.shiina.core.proactive.TargetedModel
import com.example.shiina.core.proactive.TriageTarget
import com.example.shiina.settings.ProviderModelFactory
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * P191 app-side: builds [TriageHooks] from the persisted provider config
 * and the proactive usage ledger (`filesDir/usage/usage-ledger.json` —
 * core [UsageLedger]).
 *
 * Light-model truth: Shiina persists no light-model role yet (the Role
 * picker shows "Light model" but `pick()` only persists Main/Vision —
 * SettingsScreens), so the triage target is the configured main pick when
 * a provider exists, else null (gate NoModel). Named for the host: persist
 * a light role and resolve it here first.
 *
 * Budget/metering without inventing a wrapper: the built model is wrapped
 * in a thin [ChatModel] that (a) hard-checks [ProactiveBudget] before every
 * call and (b) records the reply's real usage into the ledger with
 * purpose=Proactive. Failed calls record attempts=1 with no tokens, which
 * is what the call-limit half of the budget counts.
 */
object ProactiveTriageHooks {

    private const val LEDGER_DIR = "usage"
    private const val LEDGER_FILE = "usage-ledger.json"

    @Volatile private var sharedLedger: UsageLedger? = null

    /** The one ledger this process meters proactive calls into. */
    fun sharedLedger(context: Context): UsageLedger =
        sharedLedger ?: synchronized(this) {
            sharedLedger ?: UsageLedger(
                file = File(File(context.applicationContext.filesDir, LEDGER_DIR), LEDGER_FILE),
            ).also { sharedLedger = it }
        }

    fun build(context: Context, busy: StateFlow<Boolean>): TriageHooks {
        val app = context.applicationContext
        val ledger = sharedLedger(app)
        return TriageHooks(
            target = { target(app) },
            model = { call -> buildModel(app, ledger, call) },
            tokensToday = { ledger.proactiveTokensToday() },
            callsToday = { ledger.proactiveCallsToday() },
            usageVersion = ledger.version,
            busy = busy,
        )
    }

    /** The provider+model triage would use right now, without building a model. */
    fun target(context: Context): TriageTarget? = resolveLight(context)?.let { (provider, model) ->
        TriageTarget(providerId = provider.name, providerName = provider.name, model = model)
    }

    private fun buildModel(
        context: Context,
        ledger: UsageLedger,
        @Suppress("UNUSED_PARAMETER") call: ProactiveCall,
    ): TargetedModel? {
        val (provider, model) = resolveLight(context) ?: return null
        val inner = ProviderModelFactory.build(provider, model)
        val source = UsageSource(
            providerId = provider.name,
            providerName = provider.name,
            model = model,
            purpose = UsagePurpose.Proactive,
        )
        val wrapped = object : ChatModel {
            override val capabilities get() = inner.capabilities
            override val name: String get() = inner.name

            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                val limit = ProactiveBudget.DEFAULT_DAILY_LIMIT
                ProactiveBudget.check(ledger.proactiveTokensToday(), limit, ledger.proactiveCallsToday())
                return try {
                    val reply = inner.complete(system, messages, tools)
                    runCatching { ledger.record(source, reply.usage, 1) }
                    reply
                } catch (e: Exception) {
                    runCatching { ledger.record(source, null, 1) }
                    throw e
                }
            }
        }
        return TargetedModel(TriageTarget(provider.name, provider.name, model), wrapped)
    }

    /** Light = main pick for now (no light role persisted); same resolve path chat uses. */
    private fun resolveLight(context: Context): Pair<com.example.shiina.settings.StoredProvider, String>? {
        val resolved = ProviderModelFactory.resolve(context, null) ?: return null
        return resolved.provider to resolved.model
    }
}
