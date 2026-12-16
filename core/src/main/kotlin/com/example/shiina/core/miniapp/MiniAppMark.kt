package com.example.shiina.core.miniapp

/**
 * One thing done with a mini app by Shiina in one conversation turn, drawn by the chat page below the answer (design draft §8.4):
 * [batch] null means the mini app was saved (created or modified, drawn as a mini app card), non-null means a batch was written into it (drawn as "Recorded in <name> - Undo").
 * [name] is the name at the time (if the mini app is later renamed or deleted, the record keeps the then-current name). For the UI only, not included in the context sent to the model.
 */
@kotlinx.serialization.Serializable
data class MiniAppMark(val id: String, val name: String, val batch: Long? = null)
