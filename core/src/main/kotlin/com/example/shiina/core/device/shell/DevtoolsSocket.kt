package com.example.shiina.core.device.shell

/**
 * Local abstract socket for the WebView debugging interface: one per process with debugging open, named `webview_devtools_remote_<pid>`.
 * The built-in helper acting as a proxy only recognizes names of this shape, and the pid must belong to Shiina's uid.
 */
object DevtoolsSocket {
    private const val PREFIX = "webview_devtools_remote_"
    private val NAME = Regex("""webview_devtools_remote_([1-9][0-9]{0,9})""")

    fun name(pid: Int): String = "$PREFIX$pid"

    /** The pid in the name; return null when not of this shape (extra prefix/suffix, leading zero, out of range). */
    fun pidOf(name: String): Int? = NAME.matchEntire(name)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }

    /** The real uid from `/proc/<pid>/status` (first column of the Uid line); return null when there is no such line. */
    fun procUid(status: String): Int? =
        status.lineSequence().firstOrNull { it.startsWith("Uid:") }
            ?.removePrefix("Uid:")?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.toIntOrNull()
}
