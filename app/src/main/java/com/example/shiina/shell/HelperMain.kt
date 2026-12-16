package com.example.shiina.shell

import com.example.shiina.cap.phone.shell.HelperProcess

/** Entry point of the built-in helper process: the launch command names this fully-qualified class (see HelperHandoff.HELPER_CLASS); implemented in phone capabilities. */
object HelperMain {
    @JvmStatic
    fun main(args: Array<String>) = HelperProcess.main(args)
}
