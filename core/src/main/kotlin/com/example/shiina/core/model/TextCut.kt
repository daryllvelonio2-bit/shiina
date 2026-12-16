package com.example.shiina.core.model

/**
 * Truncate to at most [max] UTF-16 units without splitting a character in half: supplementary characters such as emoji are a surrogate pair taking two units, so a cut landing between them backs off one unit --
 * half a surrogate sent in a request encodes to `3F` in UTF-8 before hitting disk, and both model and user see "?" instead. When backing off would empty the result ([max] is 1 and it starts with an emoji), do not back off.
 */
fun String.takeWhole(max: Int): String = substring(0, wholeEnd(0, max))

/** The end (exclusive) of at most [max] units starting at [from]; backs off one unit when the cut lands inside a surrogate pair (see [takeWhole]). */
fun String.wholeEnd(from: Int, max: Int): Int {
    val end = from + max.coerceIn(0, (length - from).coerceAtLeast(0))
    return if (end - 1 > from && end < length && this[end - 1].isHighSurrogate() && this[end].isLowSurrogate()) end - 1 else end
}

/** Take the last at most [max] UTF-16 units, advancing one unit when the start lands inside a surrogate pair (mirror of [takeWhole]). */
fun String.takeLastWhole(max: Int): String {
    val start = length - max.coerceIn(0, length)
    val whole = if (start in 1 until length && this[start].isLowSurrogate() && this[start - 1].isHighSurrogate()) start + 1 else start
    return substring(whole)
}
