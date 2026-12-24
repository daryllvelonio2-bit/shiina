package com.example.shiina.core.cap.web

import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.model.wholeEnd
import com.example.shiina.core.screen.uistate.ScreenCheck
import com.example.shiina.core.screen.uistate.ScreenDiagnosis
import com.example.shiina.core.screen.uistate.ScreenFacts
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.time.LocalDate
import java.time.LocalTime

/**
 * What one web_read_page wants: null [url] reads the current tab, a given url reads in a temporary background tab; [unfold] true also gives folded list blocks in full
 * (segment offsets use the same unfold mode).
 */
data class PageRead(
    val maxChars: Int,
    val offset: Int,
    val unfold: Boolean = false,
    val url: String? = null,
    /** Scroll once before reading to trigger lazy loading and let the body settle; false for evidence checks, read-only. */
    val lazy: Boolean = true,
)

/** Body read in segments: [text] is this segment, [nextOffset] the next segment's start, null when finished. */
data class PageSegment(val text: String, val nextOffset: Int?) {
    /** More text follows this segment. */
    val truncated: Boolean get() = nextOffset != null
}

/**
 * This round's segment of the full-page body: from [PageRead.offset], at most [PageRead.maxChars] UTF-16 units.
 * A cut landing mid-surrogate steps back one, leaving the whole emoji to the next segment -- otherwise this segment ends mid-character, the next starts with the other half, and both garble it,
 * with nextOffset pointing inside it so neither segment can read it whole.
 */
fun PageRead.segment(text: String): PageSegment {
    val start = offset.coerceIn(0, text.length)
    val end = text.wholeEnd(start, maxChars)
    return PageSegment(text.substring(start, end), end.takeIf { it < text.length })
}

/** How this page read: enough body, sign-in needed, refusal, or content mainly in images. [wire] is the model-facing rendering. */
enum class ReadVerdict(val wire: String) {
    OK("ok"), THIN("thin"), NEEDS_SIGN_IN("needs_sign_in"), REFUSED("refused"), IMAGE_TEXT("image_text"),
}

/**
 * Read-quality signals: [chars] is the full-page body character count (under this round's folding), [textDensity] the share of body text that is not link text,
 * [cause] a short verdict rationale; [published]/[updated] the page's own declared times; [dialogs] the open dialog count (placed at the body's front),
 * [folded] the number of list blocks folded to one line.
 */
data class ReadQuality(
    val chars: Int,
    val textDensity: Double,
    val verdict: ReadVerdict,
    val cause: String?,
    val published: String? = null,
    val updated: String? = null,
    val dialogs: Int = 0,
    val folded: Int = 0,
)

/**
 * The page-script full-page read result (page.js digest) arrives here: decide folded list blocks, assemble the body, judge quality, extract declared times.
 * The page script collects structure only (landmark roles, link share, repeated substructures, image positions); all judgment lives here, site-agnostic.
 * Candidate thresholds for the page script also come from here ([scriptOptions]), keeping a single copy.
 */
object PageDigest {
    /** Bodies shorter than this count as thin. */
    const val THIN_CHARS = 200
    /** Candidate blocks: at least this many links, link text at least this share (the page script pre-picks by these; final judgment here). */
    const val CANDIDATE_MIN_LINKS = 5
    const val CANDIDATE_LINK_SHARE = 0.5
    /** Link text at this share of a block's text makes it a link list (recommendations, indexes). */
    const val LINK_LIST_SHARE = 0.7
    /** With repeated child structures (card lists), this link share suffices. */
    const val REPEATED_LINK_SHARE = 0.5
    const val MIN_REPEAT = 5
    /** Landmark blocks (nav, footer, sidebar) fold only at this link share; text-heavy sidebars/footers read normally. */
    const val LANDMARK_LINK_SHARE = 0.3
    /** A list block at this share of non-landmark text is the body itself (index/search-result pages); never fold it. */
    const val DOMINANT_SHARE = 0.4
    /** Folding must leave at least this share of text; otherwise restore blocks largest-first. */
    const val MIN_LEFT_SHARE = 0.1
    /** Images/canvas covering this share of the page opening with little text counts as image_text. */
    const val PICTURE_SHARE = 0.5
    const val PICTURE_MAX_CHARS = THIN_CHARS * 4
    /** Images under this side length (CSS pixels) do not count: icons, avatars, dividers. */
    const val MIN_PICTURE_PX = 48
    /** Sign-in box (the block holding the password field) text at this share of page text means a sign-in page. */
    const val SIGN_IN_BOX_SHARE = 0.5
    private const val COVER_GRID = 64
    private const val PREVIEW_ITEMS = 6
    private const val PREVIEW_CHARS = 120
    private val LANDMARKS = setOf("navigation", "footer", "complementary")

    /** These words in the sign-in box, title, or dialogs plus a password field mean sign-in first. Compared whitespace-free and case-insensitively. */
    private val SIGN_IN_WORDS = listOf("signin", "sign in", "login", "logon", "account", "password")

    /** Page-script digest parameters (candidate thresholds). */
    val scriptOptions: String get() = """{"minLinks":$CANDIDATE_MIN_LINKS,"linkShare":$CANDIDATE_LINK_SHARE}"""

    /** One link: [group] is its containing list block (-1 outside blocks). */
    data class Link(val text: String, val url: String, val group: Int)

    /** A body segment: one text line, or a foldable list block. */
    sealed interface Part {
        data class Line(val text: String) : Part
        /**
         * [kind] is navigation/footer/complementary (by landmark) or links (recognized by link share); [lines] is the block's text,
         * [chars]/[linkChars] are total and link-text character counts, [repeat] the same-structure child count, [links] the block's link count.
         */
        data class Group(
            val kind: String, val label: String, val lines: List<String>,
            val chars: Int, val linkChars: Int, val repeat: Int, val links: Int,
        ) : Part {
            val landmark: Boolean get() = kind in LANDMARKS
            val linkShare: Double get() = if (chars > 0) linkChars.toDouble() / chars else 0.0
        }
    }

    /** An image's position on the page (document coordinates, CSS pixels). */
    data class Box(val x: Int, val y: Int, val w: Int, val h: Int)

    /** Page signals for judgment (all from the page script). */
    data class Signals(
        val passwordFields: Int = 0,
        /** Sign-in box text share of page text (the largest body-less block upward from the password field, stopping at forms/dialogs). */
        val signInBoxShare: Double = 0.0,
        /** Where sign-in wording is sought: sign-in box text, page title, dialog openings. */
        val signInText: List<String> = emptyList(),
        /** Prominent text (title, h1-h3, dialog openings), used for barrier judgment. */
        val prominent: List<String> = emptyList(),
        /** The page-opening region (width, height) with its images, canvases, and videos. */
        val regionW: Int = 0,
        val regionH: Int = 0,
        val pictures: List<Box> = emptyList(),
        val frames: List<String> = emptyList(),
        val textChars: Int = 0,
        val linkChars: Int = 0,
        /** Page-declared times: (source, raw value); sources like ld:datePublished, meta:article:published_time, itemprop:dateModified, time. */
        val dates: List<Pair<String, String>> = emptyList(),
    )

    data class Digest(
        val url: String,
        val title: String,
        val dialogs: List<List<String>>,
        val parts: List<Part>,
        val links: List<Link>,
        val images: List<Pair<String, String>>,
        val signals: Signals,
    )

    /** Assembled result; [folded] counts blocks folded this round. */
    data class Rendered(val text: String, val links: List<Pair<String, String>>, val folded: Int)

    /**
     * IMP-170: the digest parts as reader blocks (paragraphs/headings),
     * reusing the same fold decision as [render]. Folded landmark/link
     * blocks become one [ReaderBlock] flagged folded (their lines hold
     * the single collapsed marker line) so the reader overlay can omit
     * them instead of printing `<<collapsed ...>>` into the article.
     * Short standalone lines that read as headings (no terminal
     * punctuation, under 90 chars) stay headings.
     */
    fun readerBlocks(d: Digest, unfold: Boolean): List<ReaderBlock> {
        val folded = if (unfold) emptySet() else foldSet(d.parts)
        val out = mutableListOf<ReaderBlock>()
        var groupIndex = -1
        for (p in d.parts) when (p) {
            is Part.Line -> {
                val text = p.text.trim()
                if (text.isNotEmpty()) {
                    val heading = text.length in 3..90 &&
                        text.lastOrNull() !in listOf('.', ',', ';', ':', '!', '?')
                    out += ReaderBlock(listOf(text), heading = heading)
                }
            }
            is Part.Group -> {
                groupIndex++
                if (groupIndex in folded) {
                    out += ReaderBlock(listOf(collapsed(p)), folded = true, kind = p.kind)
                } else if (p.lines.isNotEmpty()) {
                    out += ReaderBlock(p.lines, kind = p.kind)
                }
            }
        }
        // Dialogs lead the rendered body; mirror them as folded blocks so
        // the reader keeps the same opening (overlay text, not article).
        val dialogs = d.dialogs.flatten().filter { it.isNotBlank() }
        return if (dialogs.isEmpty()) out else
            listOf(ReaderBlock(dialogs, folded = true, kind = "dialog")) + out
    }

    /**
     * IMP-170: this read's slice of the reader blocks, mirroring how
     * [PageRead.segment] slices the rendered [render] text: the same
     * [maxChars] UTF-16 budget from [offset], never splitting a block's
     * lines. Blocks fully inside the budget window are taken; a block
     * straddling the window end is deferred whole to the next slice
     * ([next] is its start), except the first block at [offset], which
     * is always taken whole so an over-budget block still progresses.
     * Chaining slices by [next] therefore never repeats or drops a
     * block. The
     * returned offset is block-aligned, NOT the text offset: producers
     * must chain block reads by it (see PageText blockNextOffset), or
     * a text cut landing mid-block would show that block twice.
     * Lengths count the newline [render] joins lines with, including
     * the `<<dialog>>` / `<<end of dialog>>` marker lines, so block
     * positions track the rendered text positions.
     */
    fun readerSegment(
        d: Digest,
        unfold: Boolean,
        maxChars: Int,
        offset: Int,
    ): Pair<List<ReaderBlock>, Int?> {
        val budget = maxChars.coerceAtLeast(1)
        val start = offset.coerceAtLeast(0)
        val end = start + budget
        val blocks = readerBlocks(d, unfold)
        fun blockLen(b: ReaderBlock, index: Int): Int {
            var len = b.lines.sumOf { it.length + 1 }
            // The leading dialog block stands for the marker lines
            // render() adds around each dialog (see render).
            if (index == 0 && b.kind == "dialog" && d.dialogs.isNotEmpty()) {
                len += d.dialogs.size * ("<<dialog>>".length + 1 + "<<end of dialog>>".length + 1)
            }
            return len
        }
        var pos = 0
        val out = ArrayList<ReaderBlock>()
        var next: Int? = null
        for ((index, b) in blocks.withIndex()) {
            val len = blockLen(b, index)
            if (next == null) {
                when {
                    pos + len <= start -> Unit // entirely before this slice
                    pos < start -> { // straddles offset (e.g. text-offset chain): take whole
                        out += b
                        if (pos + len > end) next = pos + len
                    }
                    pos == start || pos + len <= end -> { // at offset (progress) or fully inside
                        out += b
                        if (pos + len > end) next = pos + len
                    }
                    else -> next = pos // straddles the window end: defer whole
                }
            }
            pos += len
        }
        return out to next
    }

    // ---------- Parsing ----------

    fun parse(o: JsonObject): Digest {
        fun str(e: JsonElement?) = (e as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        fun num(e: JsonElement?) = (e as? JsonPrimitive)?.doubleOrNull ?: 0.0
        fun int(e: JsonElement?) = (e as? JsonPrimitive)?.doubleOrNull?.toInt() ?: 0
        fun strings(e: JsonElement?) = (e as? JsonArray).orEmpty().map(::str).filter { it.isNotEmpty() }
        val parts = (o["parts"] as? JsonArray).orEmpty().mapNotNull { p ->
            when (p) {
                is JsonPrimitive -> str(p).takeIf { it.isNotEmpty() }?.let(Part::Line)
                is JsonObject -> Part.Group(str(p["g"]), str(p["label"]), strings(p["lines"]), int(p["chars"]), int(p["linkChars"]), int(p["repeat"]), int(p["links"]))
                else -> null
            }
        }
        val links = (o["links"] as? JsonArray).orEmpty().mapNotNull { e ->
            val m = e as? JsonObject ?: return@mapNotNull null
            val url = str(m["url"]).takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Link(str(m["text"]), url, (m["p"] as? JsonPrimitive)?.intOrNull ?: -1)
        }
        val images = (o["images"] as? JsonArray).orEmpty().mapNotNull { e ->
            val m = e as? JsonObject ?: return@mapNotNull null
            val url = str(m["url"]).takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            str(m["alt"]) to url
        }
        val s = o["signals"] as? JsonObject
        val dates = (s?.get("dates") as? JsonArray).orEmpty().mapNotNull { e ->
            val m = e as? JsonObject ?: return@mapNotNull null
            val v = str(m["v"]).trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            str(m["k"]) to v
        }
        val region = (s?.get("region") as? JsonArray).orEmpty().map(::int)
        val pictures = (s?.get("pictures") as? JsonArray).orEmpty().mapNotNull { e ->
            val a = (e as? JsonArray)?.map(::int)?.takeIf { it.size == 4 } ?: return@mapNotNull null
            Box(a[0], a[1], a[2], a[3])
        }
        return Digest(
            url = str(o["url"]), title = str(o["title"]),
            dialogs = (o["dialogs"] as? JsonArray).orEmpty().map(::strings).filter { it.isNotEmpty() },
            parts = parts, links = links, images = images,
            signals = Signals(
                passwordFields = int(s?.get("password")),
                signInBoxShare = num(s?.get("signInShare")),
                signInText = strings(s?.get("signInText")),
                prominent = strings(s?.get("prominent")),
                regionW = region.getOrElse(0) { 0 }, regionH = region.getOrElse(1) { 0 },
                pictures = pictures,
                frames = strings(s?.get("frames")),
                textChars = int(s?.get("textChars")),
                linkChars = int(s?.get("linkChars")),
                dates = dates,
            ),
        )
    }

    // ---------- Folding ----------

    /**
     * Which blocks fold (by block index in [Digest.parts], blocks only). Landmarks fold at enough links; link lists need a high link share,
     * and must not dominate non-landmark text (that is the body itself); the largest block, when a link list outweighing outside text, is the body and never folds;
     * when folding leaves under [MIN_LEFT_SHARE] text, restore blocks largest-first.
     */
    fun foldSet(parts: List<Part>): Set<Int> {
        val groups = parts.filterIsInstance<Part.Group>()
        if (groups.isEmpty()) return emptySet()
        fun Part.size() = when (this) { is Part.Line -> text.length + 1; is Part.Group -> lines.sumOf { it.length + 1 } }
        val total = parts.sumOf { it.size() }
        val free = parts.filterIsInstance<Part.Line>().sumOf { it.size() }
        val outsideLandmarks = free + groups.filter { !it.landmark }.sumOf { it.size() }
        val largest = groups.indices.maxBy { groups[it].size() }
        val fold = groups.indices.filter { i ->
            val g = groups[i]
            val wanted = if (g.landmark) g.linkShare >= LANDMARK_LINK_SHARE
            else (g.linkShare >= LINK_LIST_SHARE || (g.repeat >= MIN_REPEAT && g.linkShare >= REPEATED_LINK_SHARE)) &&
                g.size() < outsideLandmarks * DOMINANT_SHARE
            // The largest block, when a link list outweighing outside text, is the body (landmarks still fold per the page's own declaration).
            wanted && !(i == largest && !g.landmark && g.size() > free)
        }.toMutableSet()
        while (fold.isNotEmpty() && total - fold.sumOf { groups[it].size() } < total * MIN_LEFT_SHARE) {
            fold.remove(fold.maxBy { groups[it].size() })
        }
        return fold
    }

    /** Assemble the body: dialogs first, each folded block one line. The link table keeps each visible URL once. */
    fun render(d: Digest, unfold: Boolean): Rendered {
        val folded = if (unfold) emptySet() else foldSet(d.parts)
        val lines = ArrayList<String>()
        for (dl in d.dialogs) {
            lines += "<<dialog>>"
            lines += dl
            lines += "<<end of dialog>>"
        }
        var groupIndex = -1
        for (p in d.parts) when (p) {
            is Part.Line -> lines += p.text
            is Part.Group -> {
                groupIndex++
                if (groupIndex in folded) lines += collapsed(p) else lines += p.lines
            }
        }
        val links = d.links.filter { it.group < 0 || it.group !in folded }.distinctBy { it.url }.map { it.text to it.url }
        return Rendered(lines.joinToString("\n"), links, folded.size)
    }

    private fun collapsed(g: Part.Group): String {
        val name = g.kind + (g.label.takeIf { it.isNotBlank() }?.let { " \"${it.takeWhole(60)}\"" } ?: "")
        val sample = g.lines.take(PREVIEW_ITEMS).joinToString(" | ").let { if (it.length > PREVIEW_CHARS) it.takeWhole(PREVIEW_CHARS) + "…" else it }
        val count = if (g.links > 0) "${g.links} links" else "${g.lines.size} lines"
        return "<<collapsed $name · $count · $sample>>"
    }

    // ---------- Judgment ----------

    /**
     * Judge how this page read. [check] is the web-barrier verdict (from prominent text, cross-origin frames, and HTTP status; see [barrierFacts]),
     * [httpStatus] is the main document's HTTP error status. Order: refusal, then sign-in, then image-dominance, then length.
     */
    fun verdict(chars: Int, s: Signals, check: ScreenCheck?, httpStatus: Int?): Pair<ReadVerdict, String?> {
        val reason = check?.takeoverReason
        if (reason == "captcha" || reason == "access_blocked") return ReadVerdict.REFUSED to (check.cause ?: reason)
        if (reason == ScreenDiagnosis.UNSUPPORTED_BROWSER) return ReadVerdict.REFUSED to "the site refuses this browser"
        if (httpStatus != null && httpStatus >= 400 && chars < PICTURE_MAX_CHARS) return ReadVerdict.REFUSED to "HTTP $httpStatus"
        if (s.passwordFields > 0) {
            val cue = signInCue(s.signInText)
            if (cue != null && (s.signInBoxShare >= SIGN_IN_BOX_SHARE || chars < PICTURE_MAX_CHARS)) return ReadVerdict.NEEDS_SIGN_IN to "password field and \"$cue\""
        } else if (reason == "login" && chars < PICTURE_MAX_CHARS) {
            return ReadVerdict.NEEDS_SIGN_IN to (check.cause ?: "login")
        }
        val cover = pictureShare(s)
        if (cover >= PICTURE_SHARE && chars < PICTURE_MAX_CHARS) return ReadVerdict.IMAGE_TEXT to "pictures cover ${(cover * 100).toInt()}% of the page top"
        if (chars < THIN_CHARS) return ReadVerdict.THIN to "$chars characters of text"
        return ReadVerdict.OK to null
    }

    private fun signInCue(texts: List<String>): String? {
        val text = texts.joinToString("\n").lowercase().filterNot(Char::isWhitespace)
        return SIGN_IN_WORDS.firstOrNull { it in text }
    }

    /**
     * Image-covered share of the opening region: lay a grid over it and count cell centers landing in images; overlapping images count once,
     * Sides under [MIN_PICTURE_PX] do not count.
     */
    fun pictureShare(s: Signals): Double {
        val w = s.regionW
        val h = s.regionH
        if (w <= 0 || h <= 0) return 0.0
        val boxes = s.pictures.filter { it.w >= MIN_PICTURE_PX && it.h >= MIN_PICTURE_PX }
        if (boxes.isEmpty()) return 0.0
        val cols = COVER_GRID
        val rows = maxOf(1, (COVER_GRID.toLong() * h / w).toInt())
        var covered = 0
        for (r in 0 until rows) for (c in 0 until cols) {
            val x = (c + 0.5) * w / cols
            val y = (r + 0.5) * h / rows
            if (boxes.any { x >= it.x && x < it.x + it.w && y >= it.y && y < it.y + it.h }) covered++
        }
        return covered.toDouble() / (rows * cols)
    }

    /** Facts for [WebBarrier.classify]: prominent text only (a "verification code" mentioned in article text does not count); password fields judged separately. */
    fun barrierFacts(d: Digest, httpStatus: Int?, host: String?): WebFacts = WebFacts(
        base = ScreenFacts(
            currentApp = host, hasWindow = true, readableElements = 1, changing = false, blackFrames = emptyList(),
            texts = d.signals.prominent + d.dialogs.flatten(), passwordField = false,
        ),
        httpStatus = httpStatus, frameUrls = d.signals.frames, host = host,
    )

    /** Non-link share of body text, two decimals; no text means 0. */
    fun density(s: Signals): Double {
        if (s.textChars <= 0) return 0.0
        val share = 1.0 - s.linkChars.coerceAtMost(s.textChars).toDouble() / s.textChars
        return Math.round(share * 100) / 100.0
    }

    // ---------- Times ----------

    /**
     * Page-declared publish/update times: structured declarations first (JSON-LD, then meta, then itemprop), body <time> elements last;
     * Within a class, document order. Unparseable values are skipped.
     */
    fun dates(s: Signals): Pair<String?, String?> {
        fun rank(src: String) = when {
            src.startsWith("ld:") -> 0
            src.startsWith("meta:") -> 1
            src.startsWith("itemprop:") -> 2
            else -> 3
        }
        fun pick(kind: (String) -> Boolean) = s.dates.withIndex()
            .filter { kind(it.value.first.lowercase()) }
            .sortedWith(compareBy({ rank(it.value.first) }, { it.index }))
            .firstNotNullOfOrNull { DeclaredTime.read(it.value.second) }
        val published = pick { k -> PUBLISHED_HINTS.any { it in k } || k == "time" || k == "time:pubdate" || k in PLAIN_DATE_KEYS }
        val updated = pick { k -> UPDATED_HINTS.any { it in k } }
        return published to updated
    }

    private val PUBLISHED_HINTS = listOf("published", "datecreated", "issued", "created", "pubdate", "publishdate", "publish_date")
    private val UPDATED_HINTS = listOf("modified", "updated", "lastmod", "revised")
    private val PLAIN_DATE_KEYS = setOf("meta:date", "meta:dc.date")

    /** Full-page read quality. */
    fun quality(d: Digest, r: Rendered, check: ScreenCheck?, httpStatus: Int?): ReadQuality {
        val (v, cause) = verdict(r.text.length, d.signals, check, httpStatus)
        val (pub, upd) = dates(d.signals)
        return ReadQuality(r.text.length, density(d.signals), v, cause, pub, upd, d.dialogs.size, r.folded)
    }
}

/**
 * Parse times written on the page into ISO-8601. Take numeric fields in order: 4-digit year, month, day, then optional hour, minute, second (fractional seconds dropped),
 * A following Z or +/-hour[:minute] is the timezone. Any separator may sit between date fields (-, /, .). Unrecognized or invalid dates are null.
 */
object DeclaredTime {
    private class Scan(val s: String) {
        var i = 0
        fun skipNonDigits() { while (i < s.length && !s[i].isDigit()) i++ }
        fun digits(): String {
            val start = i
            while (i < s.length && s[i].isDigit()) i++
            return s.substring(start, i)
        }
        fun peek(): Char? = s.getOrNull(i)
    }

    fun read(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty() || text.length > 60) return null
        val sc = Scan(text)
        sc.skipNonDigits()
        val year = sc.digits().takeIf { it.length == 4 }?.toInt() ?: return null
        val nums = ArrayList<Int>()
        // Month/day: separated by one separator character.
        repeat(2) {
            val sep = sc.peek() ?: return null
            if (sep.isDigit() || sep.isWhitespace() && nums.isEmpty()) return null
            sc.i++
            val n = sc.digits().takeIf { it.length in 1..2 } ?: return null
            nums += n.toInt()
        }
        val date = runCatching { LocalDate.of(year, nums[0], nums[1]) }.getOrNull() ?: return null
                // Time: T or space then hour:minute[:second].
        val tStart = sc.i
        if (sc.peek() == 'T' || sc.peek() == 't' || sc.peek() == ' ') sc.i++ else return date.toString()
        val hour = sc.digits().takeIf { it.length in 1..2 }?.toInt()
        if (hour == null || sc.peek() != ':') { sc.i = tStart; return date.toString() }
        sc.i++
        val minute = sc.digits().takeIf { it.length == 2 }?.toInt() ?: return date.toString()
        var second = 0
        if (sc.peek() == ':') {
            sc.i++
            second = sc.digits().takeIf { it.length == 2 }?.toInt() ?: return null
        }
        if (sc.peek() == '.' || sc.peek() == ',') { sc.i++; sc.digits() }
        val time = runCatching { LocalTime.of(hour, minute, second) }.getOrNull() ?: return null
        val local = "$date" + "T" + "%02d:%02d:%02d".format(time.hour, time.minute, time.second)
        return local + (zone(sc) ?: "")
    }

    /** Timezones like Z, +08:00, +0800, -05; null when absent. */
    private fun zone(sc: Scan): String? {
        while (sc.peek() == ' ') sc.i++
        val c = sc.peek() ?: return null
        if (c == 'Z' || c == 'z') return "Z"
        if (c != '+' && c != '-') return null
        sc.i++
        val a = sc.digits()
        val (hh, mm) = when {
            a.length == 4 -> a.substring(0, 2) to a.substring(2)
            a.length in 1..2 && sc.peek() == ':' -> { sc.i++; a to sc.digits() }
            a.length in 1..2 -> a to "00"
            else -> return null
        }
        val h = hh.toIntOrNull() ?: return null
        val m = mm.toIntOrNull() ?: return null
        if (h > 14 || m > 59) return null
        if (h == 0 && m == 0) return "Z"
        return "%c%02d:%02d".format(c, h, m)
    }
}
