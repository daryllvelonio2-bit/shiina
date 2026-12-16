package com.example.shiina.core.miniapp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeParseException

/**
 * Column value conversion: action parameters (JSON) -> stored values, stored values -> JSON for the UI and model (design doc section 6.3).
 * Storage: money as integer cents, time as milliseconds, date as yyyy-MM-dd, bool as 0/1, json as compact text, file as a relative path under data/files/.
 * JSON null always stores as NULL; requiredness is checked by actions, not here.
 */
object Values {
    /**
     * Converts [v] to the value [col] stores. On failure the message is one English sentence starting with the column name [name], for example `amount: expected a number`.
     * time's ISO local time is interpreted per [zone], "now" takes [nowMs]; date's "today" is the day of [nowMs] in [zone].
     */
    fun toDb(name: String, col: ColumnDecl, v: JsonElement, nowMs: Long, zone: ZoneId): Result<Any?> {
        if (v is JsonNull) return Result.success(null)
        if (col.type == ColType.json) return Result.success(Json.encodeToString(JsonElement.serializer(), v))
        val p = v as? JsonPrimitive
        val text = p?.content?.trim()
        val value: Any? = when (col.type) {
            ColType.text -> p?.content
            ColType.number -> text?.let(::decimal)?.toDouble()?.takeIf { it.isFinite() }
            // Converts to cents from the decimal text to avoid binary error such as 1.005; scaleByPowerOfTen only moves the decimal point,
            // while movePointRight would pad negative scales into integers in full (1e100000000 would be hundreds of millions of digits)
            ColType.money -> text?.let(::decimal)?.let { roundToLong(it.scaleByPowerOfTen(2)) }
            ColType.bool -> when (text) {
                "true", "1" -> 1L
                "false", "0" -> 0L
                else -> null
            }
            ColType.time -> text?.let { time(it, nowMs, zone) }
            ColType.date -> text?.let { date(it, nowMs, zone) }
            ColType.enum -> text?.takeIf { p.isString && it in col.values }
            ColType.ref -> text?.let(::decimal)?.let { runCatching { it.longValueExact() }.getOrNull() }
            ColType.file -> text?.takeIf { p.isString && isRelativePath(it) }
            ColType.json -> error("handled above")
        }
        return if (value != null) Result.success(value) else Result.failure(IllegalArgumentException("$name: ${expected(col)}"))
    }

    /** Converts a stored value back to JSON; money outputs main-unit amounts, bool outputs true/false, json parses back to its original structure. On a type mismatch (old data) the original value is given. */
    fun fromDb(col: ColumnDecl, v: Any?): JsonElement = when {
        v == null -> JsonNull
        col.type == ColType.money && v is Number -> JsonPrimitive(v.toLong() / 100.0)
        col.type == ColType.bool && v is Number -> JsonPrimitive(v.toLong() != 0L)
        (col.type == ColType.time || col.type == ColType.ref) && v is Number -> JsonPrimitive(v.toLong())
        col.type == ColType.number && v is Number -> JsonPrimitive(v.toDouble())
        col.type == ColType.json && v is String ->
            runCatching { Json.parseToJsonElement(v) }.getOrElse { JsonPrimitive(v) }
        v is Number -> JsonPrimitive(v)
        v is ByteArray -> JsonPrimitive("<${v.size} bytes>")
        else -> JsonPrimitive(v.toString())
    }

    /**
     * A value already stored in someone else's database (an imported data.db) goes through the same [toDb] used at write time again: first restore it to what an action parameter would look like per its storage form,
     * then convert to the value to store. A wrong storage type, an enum value outside the options, a bool that is not 0/1, a corrupt date or JSON, or an out-of-bounds file path all fail;
     * dates must also already be in canonical form (a stored "today" is not a date). Messages start with the column name [name], as in [toDb].
     */
    fun fromStored(name: String, col: ColumnDecl, v: Any?): Result<Any?> {
        if (v == null) return Result.success(null)
        val input: JsonElement? = when (col.type) {
            ColType.text, ColType.date, ColType.enum, ColType.file -> (v as? String)?.let(::JsonPrimitive)
            ColType.json -> (v as? String)?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() }
            // Stored as cents; restore to the decimal text in main units to avoid precision loss through Double
            ColType.money -> (v as? Long)?.let { JsonPrimitive(BigDecimal.valueOf(it, 2).toPlainString()) }
            ColType.number -> (v as? Number)?.let(::JsonPrimitive)
            ColType.bool, ColType.time, ColType.ref -> (v as? Long)?.let(::JsonPrimitive)
        }
        val fail = { Result.failure<Any?>(IllegalArgumentException("$name: ${expected(col)}")) }
        if (input == null) return fail()
        // Times and dates are already in stored form, so "now" and the timezone are not needed; fixed at 0 and UTC, the result does not vary by device
        val out = toDb(name, col, input, 0L, ZoneOffset.UTC)
        return if (col.type == ColType.date && out.getOrNull() != v) fail() else out
    }

    /**
     * Converts a column's declared default to its stored value; null when no default was written. An illegal default itself (such as an enum whose values changed)
     * throws IllegalArgumentException and migration rolls back as a whole on it. "today" is computed per [zone].
     */
    fun defaultOf(col: ColumnDecl, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Any? =
        col.default?.let { toDb("default", col, it, nowMs, zone).getOrThrow() }

    /**
     * Whether [col]'s default varies with the write moment (time's "now" and "today", date's "today"). No separate keyword list:
     * convert at two different moments and compare, sharing one source with what [time] and [date] accept, so extra spellings accepted there are picked up here automatically.
     * An illegal default throws just as in [defaultOf].
     */
    fun defaultDependsOnNow(col: ColumnDecl, zone: ZoneId): Boolean =
        col.default != null && defaultOf(col, 0L, zone) != defaultOf(col, TWO_DAYS_MS, zone)

    /** The second moment [defaultDependsOnNow] compares against: two days apart, so "today" falls on another day in any timezone. */
    private const val TWO_DAYS_MS = 2 * 86_400_000L

    private fun expected(col: ColumnDecl): String = when (col.type) {
        ColType.text -> "expected a string"
        ColType.number, ColType.money -> "expected a number"
        ColType.bool -> "expected true, false, 0 or 1"
        ColType.time -> "expected milliseconds, \"now\", a local time like 2026-11-30T12:00, a date like 2026-11-30 or \"today\""
        ColType.date -> "expected a date like 2026-11-30 or \"today\""
        ColType.enum -> "expected one of ${col.values.joinToString(", ")}"
        ColType.ref -> "expected an integer row id"
        ColType.file -> "expected a relative path under data/files/"
        ColType.json -> "expected JSON"
    }

    /** A number or numeric string; BigDecimal does not accept NaN, Infinity and such, which is exactly the rejection wanted. */
    private fun decimal(s: String): BigDecimal? = s.toBigDecimalOrNull()

    /**
     * Rounds to a Long; null when it does not fit. First blocked by magnitude: a short string like 1e100000000 going straight to setScale
     * would create a hundred-million-digit integer (tens of seconds of hang, then out of memory), and 1e-100000000 would divide by ten to the hundred-millionth power.
     */
    private fun roundToLong(d: BigDecimal): Long? {
        val intDigits = d.precision() - d.scale()
        return when {
            intDigits > 19 -> null
            // Absolute value below 0.1: rounding surely gives 0
            intDigits < 0 -> 0L
            else -> runCatching { d.setScale(0, RoundingMode.HALF_UP).longValueExact() }.getOrNull()
        }
    }

    /**
     * A value that is only a date (2026-12-01, "today"): given to a time column it means that whole day. Callers extend the upper bound to the end of that day from this ([ActionEngine] filtering);
     * null when it is not a string or carries a time of day.
     */
    fun dayOnly(v: JsonElement, nowMs: Long, zone: ZoneId): LocalDate? {
        val s = (v as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: return null
        if (s == "today") return Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return runCatching { LocalDate.parse(s) }.getOrNull()
    }

    /**
     * A moment: milliseconds, "now", an ISO local time (per [zone]) or a zoned time; a space between date and time is accepted, and a date alone (or "today") means that day at 00:00.
     * Time parameters and date parameters both go through here, gathering the model's and UI's common spellings in one place.
     */
    private fun time(s: String, nowMs: Long, zone: ZoneId): Long? {
        if (s == "now") return nowMs
        // Date columns accept "today", and so do time columns: like a date alone, it is today at 00:00
        if (s == "today") return Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        decimal(s)?.let { return roundToLong(it) }
        instant(s, zone)?.let { return it }
        return runCatching { LocalDate.parse(s).atStartOfDay(zone).toInstant().toEpochMilli() }.getOrNull()
    }

    /** An ISO-style moment (local per [zone], or zoned); "2026-11-30 12:00" with a space in the middle and one-digit hours like "9:00" are accepted. Null when not a moment. */
    private fun instant(s: String, zone: ZoneId): Long? {
        val iso = DATE_TIME.matchEntire(s)?.let { "${it.groupValues[1]}T${it.groupValues[2].padStart(2, '0')}${it.groupValues[3]}" } ?: s
        return try {
            LocalDateTime.parse(iso).atZone(zone).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            // Zoned spellings (2026-11-30T04:00:00Z, +08:00) are accepted too
            runCatching { OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrNull()
        }
    }

    /** A date: yyyy-MM-dd, "today", or a moment (take which day it is in [zone]). */
    private fun date(s: String, nowMs: Long, zone: ZoneId): String? {
        if (s == "today") return Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().toString()
        runCatching { LocalDate.parse(s).toString() }.getOrNull()?.let { return it }
        return instant(s, zone)?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate().toString() }
    }

    /** Date, separator (T or space), hour, and the rest; one-digit hours are zero-padded to two, since LocalDateTime only accepts two. */
    private val DATE_TIME = Regex("""(\d{4}-\d{2}-\d{2})(?:T| +)(\d{1,2})(:\d{2}.*)""")

    /** Only a relative path under data/files/ is accepted: must not start with /, and must have no .. segments or empty segments. */
    private fun isRelativePath(s: String): Boolean =
        s.isNotEmpty() && !s.startsWith("/") && '\\' !in s && s.split('/').none { it.isEmpty() || it == "." || it == ".." }
}
