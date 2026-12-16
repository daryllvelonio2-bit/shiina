package com.example.shiina.core.miniapp

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.ByteBuffer

/** One find-and-replace in a file: [find] must occur exactly [expect] times (non-overlapping) in the current text; all are replaced by [replace]. */
@Serializable
data class FileEdit(val find: String, val replace: String, val expect: Int = 1)

/** One change to a file, exactly one of: [content] replaces the whole file (creates it when absent), [edits] find-and-replace in order, [delete] deletes it. */
@Serializable
data class FileChange(val path: String, val content: String? = null, val edits: List<FileEdit> = emptyList(), val delete: Boolean = false)

/**
 * Shiina's incremental patch for iterating on a miniapp: for the manifest, a JSON Patch (RFC 6902) add / replace / remove / move subset;
 * for files, find-and-replace. Both apply in order to gradually changed content; any failure fails the whole thing with no partial result;
 * failure messages are in English and name which op failed, or which edit of which file. Path safety is not checked here; it is [MiniAppStore.commit]'s job.
 */
object PackagePatch {
    private val INDEX = Regex("0|[1-9][0-9]*")

    /**
     * Applies [ops] to [base] in order. A move within the same table between `/tables/<t>/columns/<c>` is recorded as [Rename],
     * which migration uses to rename a column rather than delete-and-add; consecutive renames of the same column merge into one, and renaming back to the original name equals no change.
     */
    fun manifest(base: JsonObject, ops: JsonArray): Result<Pair<JsonObject, List<Rename>>> {
        var doc: JsonElement = base
        val renames = mutableListOf<Rename>()
        ops.forEachIndexed { i, op ->
            try {
                doc = apply(doc, op, renames)
            } catch (e: Failure) {
                return Result.failure(IllegalArgumentException("ops[$i]: ${e.message}"))
            }
        }
        // The path may not be the root, so the result is certainly still an object
        val out = doc as JsonObject
        // Keep only columns present in the old manifest and still in the new one: renaming a column added this time does not count as a rename
        val kept = renames.filter { it.from in columnsOf(base, it.table) && it.to in columnsOf(out, it.table) }
        return Result.success(out to kept)
    }

    /** Applies [changes] to [base] (path -> file content) in order and returns the full changed file set. */
    fun files(base: Map<String, ByteArray>, changes: List<FileChange>): Result<Map<String, ByteArray>> {
        val out = LinkedHashMap(base)
        for (c in changes) {
            val modes = listOf(c.content != null, c.edits.isNotEmpty(), c.delete).count { it }
            if (modes != 1) return failure("${c.path}: give exactly one of content, edits, delete")
            when {
                c.content != null -> out[c.path] = c.content.toByteArray()
                c.delete -> out.remove(c.path) ?: return failure("${c.path}: not found")
                else -> {
                    val bytes = out[c.path] ?: return failure("${c.path}: not found")
                    var text = utf8(bytes) ?: return failure("${c.path}: not UTF-8 text")
                    c.edits.forEachIndexed { i, e ->
                        if (e.find.isEmpty()) return failure("${c.path} edits[$i]: find is empty")
                        val found = occurrences(text, e.find)
                        if (found != e.expect) return failure("${c.path} edits[$i]: found $found, expected ${e.expect}")
                        text = text.replace(e.find, e.replace)
                    }
                    out[c.path] = text.toByteArray()
                }
            }
        }
        return Result.success(out)
    }

    private fun apply(doc: JsonElement, raw: JsonElement, renames: MutableList<Rename>): JsonElement {
        val op = raw as? JsonObject ?: fail("not an object")
        val name = op.string("op") ?: fail("missing op")
        val pathText = op.string("path") ?: fail("missing path")
        val path = pointer(pathText)
        return when (name) {
            "add" -> {
                val value = op["value"] ?: fail("missing value")
                at("path") { edit(doc, path, 0) { node, key -> put(node, key, value, append = true) } }
            }
            "replace" -> {
                val value = op["value"] ?: fail("missing value")
                at("path") { edit(doc, path, 0) { node, key -> put(node, key, value, append = false) } }
            }
            "remove" -> {
                // A deleted column (or its table) no longer counts as a rename destination
                renames.removeAll { under(columnPath(it.table, it.to), path) }
                at("path") { edit(doc, path, 0, ::drop) }
            }
            "move" -> {
                val fromText = op.string("from") ?: fail("missing from")
                val from = pointer(fromText)
                if (from == path) return doc
                if (path.size > from.size && under(path, from)) fail("cannot move $fromText into itself")
                val fromCol = columnOf(from)
                val toCol = columnOf(path)
                if (fromCol != null && toCol != null && fromCol.first != toCol.first) fail("cannot move a column between tables")
                val value = at("from") { lookup(doc, from) }
                val moved = at("path") { edit(edit(doc, from, 0, ::drop), path, 0) { node, key -> put(node, key, value, append = true) } }
                if (fromCol != null && toCol != null) rename(renames, fromCol.first, fromCol.second, toCol.second)
                moved
            }
            else -> fail("unknown op ${JsonPrimitive(name)}")
        }
    }

    /** Records a rename; when [from] is a column already renamed this time, it attaches to the original record. */
    private fun rename(renames: MutableList<Rename>, table: String, from: String, to: String) {
        val prior = renames.indexOfFirst { it.table == table && it.to == from }
        if (prior < 0) {
            renames += Rename(table, from, to)
            return
        }
        val origin = renames.removeAt(prior).from
        if (origin != to) renames.add(prior, Rename(table, origin, to))
    }

    /** Walks [tokens] to depth [depth] and lets [leaf] change the last level; a missing level throws with the path up to that level. */
    private fun edit(node: JsonElement, tokens: List<String>, depth: Int, leaf: (JsonElement, String) -> JsonElement?): JsonElement {
        val key = tokens[depth]
        if (depth == tokens.lastIndex) return leaf(node, key) ?: throw Missing(tokens)
        val next = child(node, key) ?: throw Missing(tokens.take(depth + 1))
        return when (node) {
            is JsonObject -> JsonObject(node + (key to edit(next, tokens, depth + 1, leaf)))
            is JsonArray -> JsonArray(node.toMutableList().also { it[key.toInt()] = edit(next, tokens, depth + 1, leaf) })
            else -> throw Missing(tokens.take(depth + 1))
        }
    }

    private fun lookup(doc: JsonElement, tokens: List<String>): JsonElement =
        tokens.indices.fold(doc) { node, i -> child(node, tokens[i]) ?: throw Missing(tokens.take(i + 1)) }

    private fun child(node: JsonElement, key: String): JsonElement? = when (node) {
        is JsonObject -> node[key]
        is JsonArray -> index(key, node.size - 1)?.let { node[it] }
        else -> null
    }

    /** add ([append]) overwrites an existing key on an object, inserts at the position in an array, `-` appends at the end; replace requires the item to exist. */
    private fun put(node: JsonElement, key: String, value: JsonElement, append: Boolean): JsonElement? = when (node) {
        is JsonObject -> if (append || key in node) JsonObject(node + (key to value)) else null
        is JsonArray -> {
            val i = if (append && key == "-") node.size else index(key, if (append) node.size else node.size - 1)
            i?.let { node.toMutableList().apply { if (append) add(it, value) else set(it, value) }.let(::JsonArray) }
        }
        else -> null
    }

    private fun drop(node: JsonElement, key: String): JsonElement? = when (node) {
        is JsonObject -> if (key in node) JsonObject(node - key) else null
        is JsonArray -> index(key, node.size - 1)?.let { i -> JsonArray(node.toMutableList().apply { removeAt(i) }) }
        else -> null
    }

    /** An array index: decimal without leading zeros, and at most [max]. */
    private fun index(token: String, max: Int): Int? = token.takeIf { INDEX.matches(it) }?.toIntOrNull()?.takeIf { it <= max }

    /** JSON Pointer (RFC 6901): must start with / (the whole document may not be changed); `~1` -> `/`, `~0` -> `~`. */
    private fun pointer(text: String): List<String> {
        if (!text.startsWith("/")) fail("bad path ${JsonPrimitive(text)}")
        return text.substring(1).split("/").map { it.replace("~1", "/").replace("~0", "~") }
    }

    private fun encode(tokens: List<String>) = tokens.joinToString("") { "/" + it.replace("~", "~0").replace("/", "~1") }

    /** `/tables/<t>/columns/<c>` -> (t, c); other paths are null. */
    private fun columnOf(tokens: List<String>): Pair<String, String>? =
        if (tokens.size == 4 && tokens[0] == "tables" && tokens[2] == "columns") tokens[1] to tokens[3] else null

    private fun columnPath(table: String, column: String) = listOf("tables", table, "columns", column)

    /** [tokens] is [prefix] itself or below it. */
    private fun under(tokens: List<String>, prefix: List<String>) = tokens.size >= prefix.size && tokens.subList(0, prefix.size) == prefix

    private fun columnsOf(doc: JsonObject, table: String): Set<String> =
        (((doc["tables"] as? JsonObject)?.get(table) as? JsonObject)?.get("columns") as? JsonObject)?.keys.orEmpty()

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private inline fun <T> at(label: String, block: () -> T): T =
        try { block() } catch (e: Missing) { fail("$label ${encode(e.at)} not found") }

    /** Decodes strictly as UTF-8; bad bytes return null (binary files are not find-and-replaced). */
    private fun utf8(bytes: ByteArray): String? = runCatching { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() }.getOrNull()

    private fun occurrences(text: String, find: String): Int {
        var n = 0
        var from = text.indexOf(find)
        while (from >= 0) {
            n++
            from = text.indexOf(find, from + find.length)
        }
        return n
    }

    private fun <T> failure(message: String): Result<T> = Result.failure(IllegalArgumentException(message))

    private fun fail(message: String): Nothing = throw Failure(message)

    private class Failure(message: String) : Exception(message, null, false, false)

    /** Level [at] of the path does not exist. */
    private class Missing(val at: List<String>) : Exception(null, null, false, false)
}
