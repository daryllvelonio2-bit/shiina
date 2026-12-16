package com.example.shiina.cap.phone.shell

import com.example.shiina.core.device.shell.HelperLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import com.example.shiina.shell.IShiinaShell

/**
 * Connection to the built-in helper. The helper process is resident and does not end on unbind: on unbind, have it undo this session's changes ([IShiinaShell.releaseAll]),
 * with the same effect as the service ending; on rebind, use the Binder already held. With no helper, ask the watchdog to start one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BuiltinShellConnection(hub: HelperHub, need: () -> Unit) : ShellBinding {
    // Single thread: undo and the next publish run in order; undo is a synchronous binder call, kept off the main thread
    private val link = HelperLink(
        hub.shell,
        CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1)),
        release = { it.releaseAll() },
        need = need,
    )

    override val shell: StateFlow<IShiinaShell?> get() = link.shell
    override val dropped: StateFlow<Boolean> get() = link.dropped
    override fun bind() = link.bind()
    override fun unbind() = link.unbind()
    override fun reconnect() = link.reconnect()
}
