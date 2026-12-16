package com.example.shiina.core.safety.guard

import com.example.shiina.core.tool.Verb
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** Screen reads, image views, screen diagnosis and the like: the guard counts repeats per tool, not per argument. */
internal val DIAGNOSTIC_VERBS = setOf(Verb.Observe, Verb.ListElements, Verb.Screenshot, Verb.Describe, Verb.Diagnose, Verb.ViewPastScreens)
/** Read-only page views and the like: when the page is unchanged they get reused repeatedly, managed by [OperationGuards.read]. */
internal val PAGE_READ_VERBS = DIAGNOSTIC_VERBS + setOf(Verb.ReadPage, Verb.EvaluateJs, Verb.SiteCommand)

/** Fingerprint of a tool result (excluding the screen-read ids that change every time). */
internal fun resultFingerprint(content: JsonObject): Long {
    val text = JsonObject(content - "snapshotId" - "guard" - "advice").toString()
    var h = -0x340d631b7bdddcdbL
    for (b in text.toByteArray(Charsets.UTF_8)) h = (h xor (b.toLong() and 0xff)) * 0x100000001b3L
    return h
}

/** Screen fingerprint: the 64-bit FNV-1a of the element list text. A text-only model without a screenshot can still tell that "the screen is unchanged". */
internal fun elementsHash(elements: JsonArray?): Long? {
    elements ?: return null
    // Excluding ids: with stable ids on, same-named elements on the same screen get fresh ids on every read and must not be mistaken for a changed screen
    val text = JsonArray(elements.map { e -> (e as? JsonObject)?.let { JsonObject(it - "ref") } ?: e }).toString()
    var h = -0x340d631b7bdddcdbL
    for (b in text.toByteArray(Charsets.UTF_8)) {
        h = (h xor (b.toLong() and 0xff)) * 0x100000001b3L
    }
    return h
}
