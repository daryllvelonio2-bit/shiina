package com.example.shiina.chat

import com.example.shiina.core.agent.Turn
import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * P86 — retired personal-assistant history import (adapted from Shiina's
 * `chat/PersonalHistoryImport.kt`, Apache-2.0): the predecessor app's long
 * main conversation (`files/personal/main-v1.json`) becomes one ordinary
 * drawer conversation with its original texts kept. Runs once at startup:
 * the old file present → moved into [ConversationStore] under
 * [CONVERSATION_ID], then the whole `personal/` directory (incl. replay
 * frames) is deleted; an unreadable old file is left exactly as-is.
 *
 * HOST LINE (wired 2026-12-16): `ShiinaApplication.onCreate` runs this
 * once per process on IO dispatchers with
 * `ConversationStore.of(applicationContext)` — ShiinaApp parity.
 */
object PersonalHistoryImport {
    const val CONVERSATION_ID = "personal-main"

    @Serializable internal data class Message(val role: String, val text: String, val at: Long = 0)
    @Serializable internal data class State(val messages: List<Message> = emptyList())

    private val json = ShiinaJson.lenientKeys

    /** Moved → true. An unreadable old file stays untouched (returns false, nothing deleted). */
    fun run(filesDir: File, store: ConversationStore, title: String): Boolean {
        val dir = File(filesDir, "personal")
        val file = File(dir, "main-v1.json").takeIf { it.isFile } ?: File(dir, "main-v1.json.bak").takeIf { it.isFile }
        if (file == null) {
            if (dir.isDirectory) dir.deleteRecursively()
            return false
        }
        val state = runCatching { json.decodeFromString(State.serializer(), file.readText()) }.getOrNull() ?: return false
        val imported = store.importConversation(CONVERSATION_ID, turns(state.messages))
        if (imported) store.rename(CONVERSATION_ID, title)
        dir.deleteRecursively()
        return imported
    }

    /** Each user line opens a turn; following assistant lines join that turn's outcome; leading assistant lines fold into the first turn. */
    internal fun turns(messages: List<Message>): List<Turn> {
        val out = mutableListOf<Turn>()
        val lead = mutableListOf<String>()
        for (m in messages) {
            val text = m.text.trim()
            if (text.isEmpty()) continue
            if (m.role == "user") {
                out += Turn(userText = text, status = "succeeded", atMs = m.at.takeIf { it > 0 })
            } else if (out.isEmpty()) {
                lead += text
            } else {
                val last = out.last()
                out[out.lastIndex] = last.copy(outcome = listOf(last.outcome, text).filter { it.isNotEmpty() }.joinToString("\n\n"))
            }
        }
        if (lead.isNotEmpty() && out.isNotEmpty()) {
            out[0] = out[0].copy(outcome = (lead + out[0].outcome).filter { it.isNotEmpty() }.joinToString("\n\n"))
        }
        return out
    }
}
