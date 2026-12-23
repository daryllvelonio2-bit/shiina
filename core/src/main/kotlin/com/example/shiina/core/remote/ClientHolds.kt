package com.example.shiina.core.remote

import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/**
 * How long the phone may hold one call from another AI without answering (waiting for Shiina to speak,
 * or for news worth returning): the phone decides, learned per client. Clients differ in how long they
 * wait for one call and their model does not know its own limit, so the other side is not asked to guess:
 * a client never seen giving up gets [START_MS]; after it was seen giving up at some point, the phone holds
 * for three quarters of that, leaving room for network and forwarding. Giving up loses nothing: Shiina
 * carries on, and the next read continues from the cursor. Kept in [file] so a process restart does not
 * learn it again; a null [file] keeps it in memory only.
 */
class ClientHolds(private val file: File? = null) {
    private val json = ShiinaJson.lenientKeys
    private val serializer = MapSerializer(String.serializer(), Long.serializer())
    private val gaveUpAfter: MutableMap<String, Long> by lazy {
        file?.takeIf { it.isFile }?.let { runCatching { json.decodeFromString(serializer, it.readText()).toMutableMap() }.getOrNull() } ?: mutableMapOf()
    }

    /** How long one call from this client ([key] says who) may be held. */
    @Synchronized fun holdMs(key: String): Long = gaveUpAfter[key]?.let { minOf(START_MS, it * 3 / 4) } ?: START_MS

    /** This client gave up after waiting [afterMs] for one call: remember this one, hold shorter afterwards. */
    @Synchronized fun gaveUp(key: String, afterMs: Long) {
        if (afterMs <= 0) return
        gaveUpAfter[key] = afterMs
        val f = file ?: return
        try {
            f.parentFile?.mkdirs()
            AtomicFiles.write(f, json.encodeToString(serializer, gaveUpAfter), durable = false)
        } catch (_: IOException) {
        }
    }

    companion object {
        /** How long to hold a call from a client never seen giving up: shorter than common clients (30s and up), long enough for the front desk to finish one turn. */
        const val START_MS = 20_000L
    }
}