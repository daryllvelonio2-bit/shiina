package com.example.shiina.core.proactive

import com.example.shiina.core.model.ChatModel

/** The provider and model that triage will actually use (a light model, not the main model); [providerName] is only for telling the UI which provider it is. */
data class TriageTarget(val providerId: String, val providerName: String, val model: String)

/**
 * Replies to background model requests vary greatly in length: triage and topic-learning return a few short markers; span, day, week, and month digests return
 * a dozen-plus sentences of over a hundred characters each ([long]). Model creation sets the reply cap accordingly; one cap cannot cover all of them.
 */
enum class ProactiveCall(val long: Boolean) {
    Triage(false), Learn(false), Notes(true), Day(true), Span(true),
}

/** The built model together with the provider and model it uses: both come from the same configuration read, and consent is checked against this [target] before sending a request. */
class TargetedModel(val target: TriageTarget, val model: ChatModel)

/**
 * Which provider's which model this request goes to: when notification reading is on, it is the model chosen on the model page (never asked separately). Recorded when the request is sent, checked when it returns;
 * if the model was switched or the toggle turned off in between, this result is discarded.
 */
data class TriageConsent(val providerId: String, val model: String) {
    /** Counts as long as a model is available; does not count when there is no model. */
    fun covers(target: TriageTarget?): Boolean = target != null

    /** Whether what was recorded is exactly this provider's this model (when unreachable, records who was unreachable; if it changed, retry immediately). */
    fun isFor(target: TriageTarget?): Boolean = target != null && target.providerId == providerId && target.model == model

    companion object {
        fun of(target: TriageTarget) = TriageConsent(target.providerId, target.model)
    }
}

/** Whether background model requests (triage and learning) may be sent now. */
enum class TriageGate {
    Off,
    /** On, but no model configured. */
    NoModel,
    /** On, but consent has not been given yet (enabled before a model was configured; confirm on the page once configured). */
    NeedsConsent,
    Ready;

    companion object {
        fun of(on: Boolean, consent: TriageConsent?, target: TriageTarget?): TriageGate = when {
            !on -> Off
            target == null -> NoModel
            consent?.covers(target) != true -> NeedsConsent
            else -> Ready
        }
    }
}
