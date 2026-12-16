package com.example.shiina.core.model

import kotlinx.coroutines.CancellationException

/**
 * Upstream rejected this key: the HTTP status (429 rate limited; 401/403 invalid or banned) and its suggested cooldown.
 * When [record] is false, only switch to the next untried key for this request, with no pool accounting (no cooldown, no exhausted mark): this key may still work for other models.
 */
data class KeyRejection(val status: Int, val retryAfterMs: Long?, val record: Boolean = true)

/**
 * Every key's result within one request is reported to the key pool here; all rotation entry points (see [withKeyRotation], [withKeyRotationOnFailure]) report through here:
 * an upstream rejection reports [rejected] (429 cools down, 401/403 exhausts), a success reports [accepted] (a key previously marked rejected/cooling down becomes usable again).
 * If the pool only heard about failures and never successes, an exhausted-marked key would keep its "rejected" mark even after a later fallback to it succeeded.
 */
fun interface KeyLedger {
    fun rejected(key: String, retryAfterMs: Long?, status: Int)
    fun accepted(key: String) {}
}

/**
 * Rotate keys from the pool for one logical request: when [rejectionOf] judges [send]'s result as "this key was rejected", recordable rejections ([KeyRejection.record]) go to [ledger] first
 * (wiring records 429 cooldown or 401/403 exhaustion by status), then ask [nextKey] for the next key and resend; each key is tried at most once,
 * and with no other usable key in the pool the last result is returned as-is. A result judged successful by [succeeded] records this key as accepted ([KeyLedger.accepted]).
 * Budget, cancellation, and network errors are not handled here.
 */
suspend fun <T> withKeyRotation(
    nextKey: () -> String?,
    ledger: KeyLedger?,
    rejectionOf: (T) -> KeyRejection?,
    succeeded: (T) -> Boolean,
    send: suspend (String?) -> T,
): T {
    var key = nextKey()
    val attempted = mutableSetOf(key)
    while (true) {
        val result = send(key)
        val rejection = rejectionOf(result)
        if (rejection == null) {
            if (key != null && succeeded(result)) ledger?.accepted(key)
            return result
        }
        if (key == null || ledger == null) return result
        if (rejection.record) ledger.rejected(key, rejection.retryAfterMs, rejection.status)
        val next = nextKey()
        if (next.isNullOrBlank() || !attempted.add(next)) return result
        key = next
    }
}

/**
 * The chat-adapter path: first map the HTTP error through the adapter's own mapping to [ModelError] ([mapError]), then let [keyRejectionOf] judge whether this key was rejected.
 * When rejected and not a cooldown (429), the accounting carries upstream's original status code.
 */
internal suspend fun requestWithKeyRotation(
    nextKey: () -> String?,
    ledger: KeyLedger?,
    mapError: (status: Int, retryAfter: String?, body: String) -> ModelError,
    send: suspend (String?) -> RawResponse,
): RawResponse = withKeyRotation(nextKey, ledger, { response ->
    if (response.status in 200..299) null
    else keyRejectionOf(mapError(response.status, response.retryAfter, response.body))
        ?.let { if (it.status == 429) it else it.copy(status = response.status) }
}, { it.status in 200..299 }, send)

/**
 * The single judgment of "this key was rejected, switch to the next key"; all rotation entry points (chat adapters, image/speech/video/decision/transcription, search grounding) go through here.
 * Walks the cause chain looking for [ModelError]: the speech layer wraps it once before throwing.
 * - Auth failure [ModelError.Auth] (including Gemini's 400 + API_KEY_INVALID for a dead key) -> 401, marked exhausted in the pool;
 * - Rate limiting [ModelError.RateLimited], exhausted quota/balance [ModelError.QuotaExceeded], zero quota for this account on this model
 *   (429 [ModelError.ModelNotAvailable]) -> 429, cooled down in the pool: rate limits and quotas are per account, so another key may work, and it may recover later;
 * - This account has not enabled or has no permission for this model (403 [ModelError.ModelNotAvailable]) -> switch to the next untried key for this request (possibly another account),
 *   with no pool accounting: this key still works for other models;
 * - A 401/403/429 kept verbatim by a provider mapping that recognizes nothing ([ModelError.Server]) is accounted by status.
 * Model not found (404), bad request parameters (400), and network/server failures are not this key's fault; do not rotate.
 */
fun keyRejectionOf(error: Throwable): KeyRejection? = generateSequence(error) { it.cause }
    .take(MAX_CAUSE_DEPTH)
    .firstNotNullOfOrNull { cause ->
        when (cause) {
            is ModelError.Auth -> KeyRejection(401, null)
            is ModelError.RateLimited -> KeyRejection(429, cause.retryAfterMs)
            is ModelError.QuotaExceeded -> KeyRejection(429, null)
            is ModelError.ModelNotAvailable -> when (cause.status) {
                429 -> KeyRejection(429, null)
                403 -> KeyRejection(403, null, record = false)
                else -> null
            }
            is ModelError.Server -> cause.status.takeIf { it in REJECTED_KEY_STATUSES }?.let { KeyRejection(it, null) }
            else -> null
        }
    }

private val REJECTED_KEY_STATUSES = setOf(401, 403, 429)
private const val MAX_CAUSE_DEPTH = 8

/**
 * Calls that throw failures directly without going through [RawResponse] (image, speech, decision, video, etc.) rotate through the key pool:
 * when [keyRejectionOf] judges an exception thrown by [send] as "this key was rejected", account to [ledger] first, then ask [nextKey] for the next key and resend;
 * when [send] returns normally, record this key as accepted ([KeyLedger.accepted]);
 * each key is tried at most once, and with no other usable key in the pool the last exception is rethrown as-is. Other exceptions (budget, cancellation, network, parameters) are thrown as usual.
 * When [mayRetry] is false (e.g. streamed speech already handed out audio) there is no key-switch resend; the exception is thrown as-is.
 */
suspend fun <T> withKeyRotationOnFailure(
    nextKey: () -> String?,
    ledger: KeyLedger?,
    mayRetry: () -> Boolean = { true },
    send: suspend (String?) -> T,
): T {
    var key = nextKey()
    val attempted = mutableSetOf(key)
    while (true) {
        val failure = try {
            val result = send(key)
            key?.let { ledger?.accepted(it) }
            return result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            e
        }
        val rejection = keyRejectionOf(failure)
        if (rejection == null || key == null || ledger == null || !mayRetry()) throw failure
        if (rejection.record) ledger.rejected(key, rejection.retryAfterMs, rejection.status)
        val next = nextKey()
        if (next.isNullOrBlank() || !attempted.add(next)) throw failure
        key = next
    }
}
