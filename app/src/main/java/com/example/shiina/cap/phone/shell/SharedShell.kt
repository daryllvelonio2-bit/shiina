package com.example.shiina.cap.phone.shell

import android.os.Handler
import android.os.Looper

/**
 * One shell connection shared within the process, bound/unbound by reference counting; built by [com.example.shiina.cap.phone.PhoneServices].
 * Unbinding undoes shell-side changes such as virtual displays, so tasks and boot restore must not each bind their own connection and release it separately. [create] builds the connection on first use.
 */
class SharedShell(private val create: () -> ShellBinding) {
    private var connection: ShellBinding? = null
    private var users = 0
    private val main = Handler(Looper.getMainLooper())

    @Synchronized
    fun acquire(): ShellBinding {
        val c = connection ?: create().also { connection = it }
        if (users++ == 0) onMain { c.bind() }
        return c
    }

    @Synchronized
    fun release() {
        check(users > 0) { "release without acquire" }
        if (--users == 0) {
            val c = connection
            onMain { synchronized(this) { if (users == 0) c?.unbind() } }
        }
    }

    /** 'Reconnect': when bound but helperless, ask the watchdog to start one again right away; with nobody bound, do nothing. */
    @Synchronized
    fun reconnect() {
        connection?.takeIf { users > 0 }?.reconnect()
    }

    // Bind/unbind uniformly on the main thread, avoiding interleaving with connection callbacks
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }
}
