package com.example.shiina.core.screen.uistate

import com.example.shiina.core.device.access.AppAccessDenied

/** The best-effort fallback for screen reading must not downgrade a permission denial into empty content. */
internal fun Exception.rethrowAppAccess() {
    if (this is AppAccessDenied) throw this
}

/** Ordinary capture failures may fall back; permission denials and cancellations must return to the caller. */
internal suspend inline fun <T> screenAttempt(body: () -> T): T? = try {
    body()
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (e: Exception) {
    e.rethrowAppAccess()
    null
}
