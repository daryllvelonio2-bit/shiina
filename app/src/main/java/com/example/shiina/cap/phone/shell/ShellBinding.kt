package com.example.shiina.cap.phone.shell

import kotlinx.coroutines.flow.StateFlow
import com.example.shiina.shell.IShiinaShell

/** One connection to the shell-identity service; [SharedShell] binds/unbinds by reference counting, and callers see only these. */
interface ShellBinding {
    /** While bound and connected, the service interface; otherwise null. */
    val shell: StateFlow<IShiinaShell?>

    /** Was connected, still needed, but now disconnected. Reset on reconnect or unbind. */
    val dropped: StateFlow<Boolean>

    fun bind()

    /** After unbinding, no virtual displays, mutes, or clipboard changes remain. */
    fun unbind()

    /** 'Reconnect': one manual retry when auto-reconnect after a disconnect failed. */
    fun reconnect()
}
