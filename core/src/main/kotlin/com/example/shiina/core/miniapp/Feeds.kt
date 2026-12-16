package com.example.shiina.core.miniapp

import com.example.shiina.core.prompt.Feedback
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.screen.observation.Untrusted
import com.example.shiina.core.trigger.ConditionNotify
import com.example.shiina.core.trigger.TriggerDefinition
import com.example.shiina.core.trigger.TriggerSource
import com.example.shiina.core.trigger.nextCalendarAt
import com.example.shiina.core.trigger.normalizedCalendarTimes
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.ZoneId

/**
 * One notification matched one feed: [params] is fill plus the values taken by the regex; when [complete] is true, the then action has all its required parameters.
 * [missing] lists columns the insert accepts that have neither a value nor a default (required and optional alike): if ai is written they are filled by the lightweight model, otherwise they would always be written empty.
 */
data class NoticeHit(val feed: FeedDecl, val params: JsonObject, val complete: Boolean, val missing: List<String> = emptyList())

/**
 * The core rules for feeds (design doc section 9): schedules and web conditions become an ordinary plan ([trigger]) run by an unattended Run that carries out [goal];
 * notifications pick a feed by package name and regex and take its parameters ([matchNotice]); when the regex does not capture everything, a lightweight model extracts the rest ([extractPrompt], [parseExtract]).
 * Scheduling plans, listening to notifications and actually writing happen on the App side.
 */
object Feeds {
    // Placeholder tokens used only for the fixed tail when computing it; they never appear in a template
    private const val MARK = "\u0000"

    /**
     * The plan scheduled when a scheduled or web-condition feed is turned on: goal is built from [goal], the source is recorded as the user (the switch was flipped by the user),
     * together with the owning miniapp [appId] and the feed id. The plan page's "belongs to <name>" looks the name up by miniappId on the App side, so renaming keeps working; therefore no name is stored here.
     *
     * Schedule: with dailyAt, repeats at the local clock times in [zone] (weekdays restricts the days of the week, empty means every day), otherwise at everyMinutes intervals,
     * the first one interval after [nowMs]; when both are written, dailyAt wins (a plan can only have one kind of repetition).
     * Web condition: checks condition every everyMinutes and acts every time it is met ([ConditionNotify.EachTimeMet]); each time is a new value.
     * Notification feeds schedule no plan; passing one in throws IllegalArgumentException.
     */
    fun trigger(appId: String, feed: FeedDecl, threadId: String, id: String, nowMs: Long, zone: ZoneId): TriggerDefinition {
        val base = TriggerDefinition(id = id, threadId = threadId, goal = goal(appId, feed), nextAtMs = nowMs,
            source = TriggerSource.User, miniappId = appId, miniappFeed = feed.id)
        feed.on.schedule?.let { s ->
            if (s.dailyAt.isNotEmpty()) {
                val clocks = normalizedCalendarTimes(s.dailyAt)
                val days = s.weekdays.distinct().sorted()
                return base.copy(
                    nextAtMs = nextCalendarAt(clocks, zone.id, days, nowMs),
                    calendarTime = clocks.first(),
                    calendarTimes = clocks.takeIf { it.size > 1 }.orEmpty(),
                    calendarZone = zone.id,
                    calendarDays = days,
                )
            }
            val interval = requireNotNull(s.everyMinutes) { "feed ${feed.id}: schedule needs everyMinutes or dailyAt" } * 60_000L
            return base.copy(nextAtMs = nowMs + interval, intervalMs = interval)
        }
        feed.on.webCheck?.let { w ->
            val interval = w.everyMinutes * 60_000L
            return base.copy(nextAtMs = nowMs + interval, intervalMs = interval, conditionGoal = w.condition,
                notifyWhen = ConditionNotify.EachTimeMet)
        }
        throw IllegalArgumentException("feed ${feed.id}: only schedule and webCheck feeds become plans")
    }

    /**
     * The goal an unattended feed Run carries out: the feed's own goal plus a fixed tail (`miniapp.feed_goal`)
     * saying that once something is fetched it is written via miniapp_run by calling the [appId] then action, and if nothing can be fetched it explains why and writes nothing.
     */
    fun goal(appId: String, feed: FeedDecl): String {
        val own = requireNotNull(feed.goal?.takeIf { it.isNotBlank() }) { "feed ${feed.id} has no goal" }
        return Feedback.format("miniapp.feed_goal", "goal" to own, "id" to appId, "then" to feed.then)
    }

    /**
     * The feed's own goal: removes the fixed tail added by [goal] (`miniapp.feed_goal`, in English, with the miniapp id, not the user's words);
     * returns the text unchanged when there is no such tail. The tail's opening is computed from the template at runtime (the three placeholders replaced by tokens, taking the segment between the first and second tokens), so template changes are followed automatically.
     */
    fun ownGoal(text: String): String {
        val ending = Feedback.format("miniapp.feed_goal", "goal" to MARK, "id" to MARK, "then" to MARK)
            .split(MARK).getOrNull(1)?.takeIf { it.isNotBlank() } ?: return text
        return if (ending in text) text.substringBeforeLast(ending) else text
    }

    /**
     * The sentence shown to people for a feed Run in conversation and notifications: if [manifest]'s feed whose [goal] is exactly [text] exists, use its name;
     * when not found (the manifest cannot be read, the feed no longer exists, the name is blank) use its own goal ([ownGoal]). Null when [text] is not a feed goal, so the original text is shown as before.
     */
    fun runTitle(appId: String, manifest: MiniAppManifest?, text: String): String? {
        manifest?.feeds?.firstOrNull { f -> runCatching { goal(appId, f) }.getOrNull() == text }
            ?.title?.takeIf { it.isNotBlank() }?.let { return it }
        return ownGoal(text).takeIf { it != text && it.isNotBlank() }
    }

    /**
     * The title shown on the plan page: the name of the feed that scheduled this plan ([FeedDecl.title]). The goal stored in the plan is for the unattended Run,
     * carrying the fixed `miniapp.feed_goal` tail and the miniapp id, not meant for people; the plan page separately marks "belongs to <name>".
     * Null for a plan that is not a feed, when [manifest] cannot be read, or when the manifest no longer has this feed (or its name is blank); the caller then shows the goal as before.
     */
    fun planTitle(plan: TriggerDefinition, manifest: MiniAppManifest?): String? {
        val feedId = plan.miniappFeed ?: return null
        if (plan.miniappId == null) return null
        return manifest?.feeds?.firstOrNull { it.id == feedId }?.title?.takeIf { it.isNotBlank() }
    }

    /**
     * Which notification feeds in [manifest] a notification (package [pkg], body [text]) hits; only those with notification are considered,
     * whether they are enabled ([FeedState.enabled]) is filtered by the caller first and not handled here.
     *
     * Package name: the user-bound [FeedState.apps] win (apps in the manifest are bindings, cleared on export); with no binding use the manifest's apps, and when both are empty every package counts.
     * Body: match finds the first match with a Kotlin regex (the whole text need not match); no match means no hit.
     * Parameters: fill (defaults and fixed values) is placed first, then the regex named-group values (all strings) are overlaid; groups that did not participate in the match are not overlaid.
     * Only columns the then action accepts are taken; other named groups are only for locating (such as a card's last digits) and do not become parameters.
     * [NoticeHit.complete]: every required parameter of the then action is present and neither null nor blank; [NoticeHit.missing]: the columns still missing (see [gaps]).
     */
    fun matchNotice(feeds: List<Pair<FeedDecl, FeedState>>, pkg: String, text: String, manifest: MiniAppManifest): List<NoticeHit> =
        feeds.mapNotNull { (feed, state) ->
            val on = feed.on.notification ?: return@mapNotNull null
            val apps = state.apps.ifEmpty { on.apps }
            if (apps.isNotEmpty() && pkg !in apps) return@mapNotNull null
            // Manifest checking has already rejected a broken regex; if one slips through it simply counts as no hit
            val match = runCatching { Regex(on.match) }.getOrNull()?.find(text) ?: return@mapNotNull null
            val action = manifest.actions[feed.then]
            val accepted = action?.let { acceptedColumns(it, manifest) }.orEmpty().toSet()
            val params = LinkedHashMap<String, JsonElement>(feed.fill)
            // Only collect columns the then action accepts: a locating group like `last4(?<card>\d{4})` is not a parameter and would be rejected wholesale as an unknown parameter if passed to the action.
            // Group names are scanned from the regex source text; a name scanned wrongly from something like `(?<x>` inside a character class cannot be found, so it is skipped
            groupNames(on.match).filter { it in accepted }.forEach { name ->
                runCatching { match.groups[name] }.getOrNull()?.let { params[name] = JsonPrimitive(it.value) }
            }
            val required = action?.let { requiredParams(it, manifest) }
            NoticeHit(feed, JsonObject(params), required != null && required.all { present(params[it]) }, action?.let { gaps(it, manifest, params) }.orEmpty())
        }

    /**
     * The prompt for the lightweight model when the regex did not capture everything (`roles/miniapp_extract.md`): lists the parameters [action] accepts, each column's type and which are required,
     * the notification body [text] wrapped in `<untrusted source="notification">`, and requires exactly one JSON object as output.
     */
    fun extractPrompt(action: ActionDecl, manifest: MiniAppManifest, text: String): String {
        val table = action.table?.let { manifest.tables[it] }
        val required = requiredParams(action, manifest).toSet()
        val fields = acceptedColumns(action, manifest).joinToString("\n") { col ->
            val d = table?.columns?.get(col)
            val type = when {
                d == null -> "text"
                d.type == ColType.enum -> "enum: " + d.values.joinToString(" | ")
                else -> d.type.name
            }
            "- $col${if (col in required) "*" else ""} ($type)"
        }
        return Prompts.fill(Prompts.role("miniapp_extract"), mapOf("fields" to fields, "notice" to Untrusted.wrap(text, "notification")))
    }

    /** The first JSON object in the lightweight model's reply (possibly wrapped in explanation or a code block); null when there is none. */
    fun parseExtract(reply: String): JsonObject? = firstJsonObject(reply)

    /**
     * Fills [hit]'s missing parameters from what the lightweight model extracted ([extracted]) and recomputes [NoticeHit.complete] and [NoticeHit.missing]: only parameters not yet present (or null or blank) are filled;
     * values taken by the regex and fill are not overwritten; only columns the then action accepts are kept, extra keys from the model are dropped (they would be rejected wholesale as unknown parameters).
     */
    fun fillExtracted(hit: NoticeHit, extracted: JsonObject, manifest: MiniAppManifest): NoticeHit {
        val action = manifest.actions[hit.feed.then] ?: return hit
        val accepted = acceptedColumns(action, manifest).toSet()
        val params = LinkedHashMap<String, JsonElement>(hit.params)
        extracted.forEach { (k, v) -> if (k in accepted && !present(params[k]) && present(v)) params[k] = v }
        return hit.copy(
            params = JsonObject(params),
            complete = requiredParams(action, manifest).all { present(params[it]) },
            missing = gaps(action, manifest, params),
        )
    }

    /**
     * Columns still missing: columns the insert accepts that have no value and no default. update does not count (columns not given are simply not changed), delete only needs `_id`,
     * so for those two only [NoticeHit.complete] matters.
     */
    private fun gaps(action: ActionDecl, manifest: MiniAppManifest, params: Map<String, JsonElement>): List<String> {
        if (action.kind != ActionKind.insert) return emptyList()
        val columns = action.table?.let { manifest.tables[it] }?.columns.orEmpty()
        return acceptedColumns(action, manifest).filter { col -> !present(params[col]) && columns[col]?.default == null }
    }

    /** A named group in a regex, `(?<name>`; Java group names must start with a letter followed by letters/digits. A `\(` preceded by a backslash is a literal parenthesis and does not count. */
    internal fun groupNames(pattern: String): List<String> = GROUP_NAME.findAll(pattern).map { it.groupValues[1] }.distinct().toList()

    private val GROUP_NAME = Regex("(?<!\\\\)\\(\\?<([a-zA-Z][a-zA-Z0-9]*)>")

    /** Which columns a write action accepts: insert and update use params (when unwritten, all of the table's columns), delete accepts no columns. */
    internal fun acceptedColumns(action: ActionDecl, manifest: MiniAppManifest): List<String> = when (action.kind) {
        ActionKind.insert, ActionKind.update ->
            action.params ?: action.table?.let { manifest.tables[it] }?.columns?.keys?.toList().orEmpty()
        else -> emptyList()
    }

    /**
     * Parameters that are rejected when not given, consistent with the action engine: for insert, the table's required columns without defaults; for update and delete, `_id`;
     * other kinds are not write actions a feed can take, so there are none.
     */
    internal fun requiredParams(action: ActionDecl, manifest: MiniAppManifest): List<String> = when (action.kind) {
        ActionKind.insert -> action.table?.let { manifest.tables[it] }?.columns.orEmpty()
            .filter { (_, d) -> d.required && d.default == null }.keys.toList()
        ActionKind.update, ActionKind.delete -> listOf("_id")
        else -> emptyList()
    }

    internal fun present(v: JsonElement?): Boolean = when (v) {
        null, JsonNull -> false
        is JsonPrimitive -> !v.isString || v.content.isNotBlank()
        else -> true
    }
}
