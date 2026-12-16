package com.example.shiina.core.miniapp

import com.example.shiina.core.model.TokenEstimate
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** A query result rendered for the model: [text]'s first line is the column names, then one row per line; [shown] rows entered [text], [total] rows in all. */
data class RenderedRows(val text: String, val shown: Int, val total: Int, val truncated: Boolean)

/**
 * Pre-checks and result rendering for read-only SQL.
 * Checking is only the first gate: a read-only connection guarantees writes truly cannot happen; here the job is giving a comprehensible refusal reason early.
 */
object ReadOnlySql {
    private val FORBIDDEN = Regex(
        "(?<![A-Za-z0-9_$])(ATTACH|DETACH|PRAGMA|INSERT|UPDATE|DELETE|REPLACE|CREATE|DROP|ALTER|VACUUM|REINDEX)(?![A-Za-z0-9_$])",
        RegexOption.IGNORE_CASE,
    )
    private val FIRST_WORD = Regex("^[A-Za-z0-9_$]+")
    private const val INTERNAL = "_shiina_"
    private const val MAX_VALUE_CHARS = 200

    /** Null means it may execute; otherwise an error code: multiple_statements / not_select / forbidden_keyword / internal_table. */
    fun check(sql: String): String? {
        // A literal, identifier or block comment is unclosed: the statement itself is incomplete, do not allow it
        val scanned = strip(sql) ?: return "not_select"
        val code = scanned.code.trim().removeSuffix(";").trimEnd()
        if (';' in code) return "multiple_statements"
        val first = FIRST_WORD.find(code)?.value?.uppercase()
        if (first != "SELECT" && first != "WITH") return "not_select"
        if (FORBIDDEN.containsMatchIn(code)) return "forbidden_keyword"
        // Content inside quotes counts too: SQLite accepts '_shiina_log' and "_shiina_log" as table names, and pragma_table_info('_shiina_log') can read structure;
        // _shiina_ written inside a literal (such as LIKE '%_shiina_%') is rejected along with it, which is acceptable; comments do not count
        if ((listOf(code) + scanned.quoted).any { INTERNAL in it.lowercase() }) return "internal_table"
        return null
    }

    /** [code] is the statement with comments, single-quoted literals and double-quoted identifiers removed (all replaced by spaces); [quoted] is the content inside single and double quotes. */
    private class Scanned(val code: String, val quoted: List<String>)

    /** Removes `--` line comments, block comments, single-quoted literals and double-quoted identifiers following SQLite lexing (a doubled quote is an escape); null when something is unclosed. */
    private fun strip(sql: String): Scanned? {
        val code = StringBuilder(sql.length)
        val quoted = mutableListOf<String>()
        var i = 0
        while (i < sql.length) {
            val c = sql[i]
            when {
                c == '-' && sql.startsWith("--", i) -> {
                    val end = sql.indexOf('\n', i)
                    // A line comment runs to the end of the line; the newline itself is kept
                    i = if (end < 0) sql.length else end
                    code.append(' ')
                }
                c == '/' && sql.startsWith("/*", i) -> {
                    val end = sql.indexOf("*/", i + 2)
                    if (end < 0) return null
                    i = end + 2
                    code.append(' ')
                }
                c == '\'' || c == '"' -> {
                    val body = StringBuilder()
                    var j = i + 1
                    while (true) {
                        if (j >= sql.length) return null
                        if (sql[j] == c) {
                            if (j + 1 < sql.length && sql[j + 1] == c) {
                                body.append(c)
                                j += 2
                                continue
                            }
                            break
                        }
                        body.append(sql[j])
                        j++
                    }
                    quoted += body.toString()
                    i = j + 1
                    code.append(' ')
                }
                else -> {
                    code.append(c)
                    i++
                }
            }
        }
        return Scanned(code.toString(), quoted)
    }

    /**
     * Renders a compact table: the first line's column names joined by ` | `, then one row per line; at most [maxRows] rows, the whole thing roughly within [maxTokens] tokens.
     * A single value over 200 characters is truncated with `...` appended; newlines in values are written as `\n` so one-row-per-line is not disturbed.
     */
    fun render(rows: ActionResult.Rows, maxRows: Int = 50, maxTokens: Int = 2_000): RenderedRows {
        val header = rows.columns.joinToString(" | ")
        val text = StringBuilder(header)
        var tokens = TokenEstimate.of(header)
        var shown = 0
        for (row in rows.rows.take(maxRows)) {
            val line = "\n" + row.joinToString(" | ") { cell(it) }
            // The per-row running estimate is only slightly above the whole-text estimate, never over budget
            val cost = TokenEstimate.of(line)
            if (tokens + cost > maxTokens) break
            text.append(line)
            tokens += cost
            shown++
        }
        val total = maxOf(rows.total, rows.rows.size)
        return RenderedRows(text.toString(), shown, total, truncated = shown < total)
    }

    /** JSON null shows as empty; strings, numbers and booleans show their content; objects and arrays show compact JSON. */
    private fun cell(v: JsonElement): String {
        val raw = when (v) {
            is JsonNull -> ""
            is JsonPrimitive -> v.content
            else -> v.toString()
        }
        val flat = raw.replace("\r\n", "\\n").replace("\n", "\\n").replace("\r", "\\n")
        if (flat.length <= MAX_VALUE_CHARS) return flat
        var cut = MAX_VALUE_CHARS
        // Do not split a surrogate pair in two
        if (flat[cut - 1].isHighSurrogate()) cut--
        return flat.substring(0, cut) + "…"
    }
}
