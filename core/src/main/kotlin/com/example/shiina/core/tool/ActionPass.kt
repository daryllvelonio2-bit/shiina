package com.example.shiina.core.tool

/**
 * Credential for executing a tool that changes the outside world: [ToolDispatcher.execute] requires it.
 * The constructor is internal, so the App module cannot mint one; in core only the execution entry point
 * (core.action.ActionExecutor) creates it, guarded by SingleEntryTest. Read-only calls go through
 * [ToolDispatcher.executeRead].
 */
class ActionPass internal constructor()
