package com.example.shiina.core.workspace

/** Known errors reported by the sandbox implementation to the tool layer; [code] becomes the tool result's error verbatim (e.g. sandbox_network_isolation_unavailable). */
class SandboxError(val code: String, message: String, val recoverable: Boolean = false) : Exception(message)
