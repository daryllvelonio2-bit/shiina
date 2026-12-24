package com.example.shiina.capsule

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * P173 persisted capsule shortcut slots (SharedPreferences, real order).
 *
 * Four slots around the capsule arc. Each slot stores one [CapsuleSlot] id;
 * duplicate ids are allowed (the user may park Hide in two slots, say).
 * SAVED_TASK carries a task id after the prefix, e.g. "SAVED_TASK:task-123";
 * the swap picker below only offers the five fixed actions plus Hide — a
 * SAVED_TASK id can only be assigned by the future host picker, and until
 * then the honest label is shown as stored.
 *
 * Drag-to-reorder is out (no drag library): CapsuleSettingsRoot offers
 * up/down buttons + a swap-picker dialog, both persisted immediately.
 * Hold-to-talk and the master capsule switch live here too, so the arc,
 * the chat card and the service all read one prefs file.
 */
object CapsuleShortcutsPrefs {
    private const val PREFS = "shiina_capsule_prefs"
    private const val KEY_SLOTS = "slot_ids"
    private const val KEY_ENABLED = "capsule_enabled"
    private const val KEY_HOLD_TO_TALK = "hold_to_talk_enabled"
    private const val KEY_CARD_SCALE = "card_scale"

    /** Expanded-card window scale bounds (P180): 1f = the service's default size. */
    const val MIN_CARD_SCALE = 0.7f
    const val MAX_CARD_SCALE = 1.4f
    const val DEFAULT_CARD_SCALE = 1f

    const val SLOT_COUNT = 4
    const val SAVED_TASK_PREFIX = "SAVED_TASK:"

    /** The assignable fixed slot ids (SAVED_TASK(id) is host-assigned, see above). */
    val FIXED_SLOT_IDS: List<String> = listOf(
        SLOT_NEW_CHAT,
        SLOT_VOICE_CALL,
        SLOT_VOICE_NOTE,
        SLOT_STOP_TASK,
        SLOT_TEACH,
        SLOT_OPEN_SHIINA,
        SLOT_ASK_SCREEN,
        SLOT_CLIPBOARD_ASK,
        SLOT_HIDE,
    )

    /**
     * IMP-168: configurable quick-action dock. The floating capsule's
     * expanded dock shows [DOCK_SLOT_COUNT] tiles; unlike the four-slot arc
     * above, its member list is persisted separately and defaults to the
     * four one-tap actions named in the item (Ask Screen, Voice note,
     * New chat, Clipboard Ask), plus Stop task while a task is running is
     * added by the UI layer, not persisted here. Duplicates are allowed
     * (the user may park Hide twice, as with the arc). [loadDockSlots] and
     * [setDockSlots] always pass through [normaliseDockSlots], so the dock
     * always renders exactly [DOCK_SLOT_COUNT] ids: missing entries pad
     * with [SLOT_OPEN_SHIINA], extras truncate.
     */
    const val DOCK_SLOT_COUNT = 4

    private const val KEY_DOCK_SLOTS = "dock_slot_ids"

    /**
     * First-run dock defaults: Ask Screen, Voice note, New chat,
     * Clipboard Ask — the item's four named one-tap actions. [SLOT_OPEN_SHIINA]
     * is the pad value for short stored lists, never a first-run default.
     * Kept in the expansion's order so [normaliseDockSlots] of an empty
     * stored list reads as the item's sequence.
     */
    internal val DEFAULT_DOCK_SLOTS: List<String> = listOf(
        SLOT_ASK_SCREEN,
        SLOT_VOICE_NOTE,
        SLOT_NEW_CHAT,
        SLOT_CLIPBOARD_ASK,
    )

    /**
     * IMP-168: funneled pad/truncate normalisation for the persisted dock
     * list, shared by [loadDockSlots]/[setDockSlots] and unit-tested on the
     * JVM (no Context). Blank or whitespace entries are dropped first, the
     * remainder is padded with [SLOT_OPEN_SHIINA] and truncated to exactly
     * [DOCK_SLOT_COUNT]. Pure: no I/O, no android references.
     */
    fun normaliseDockSlots(slots: List<String>): List<String> {
        val cleaned = slots.map { it.trim() }.filter { it.isNotEmpty() }
        return (cleaned + List(DOCK_SLOT_COUNT) { SLOT_OPEN_SHIINA }).take(DOCK_SLOT_COUNT)
    }

    fun loadDockSlots(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_DOCK_SLOTS, null)
        val parsed = raw?.split(",").orEmpty()
        // null/blank stored value = never customised -> first-run defaults.
        // A non-empty stored value normalises through the shared pad/truncate.
        if (parsed.all { it.isBlank() }) return DEFAULT_DOCK_SLOTS
        return normaliseDockSlots(parsed)
    }

    fun setDockSlots(context: Context, slots: List<String>) {
        val normalised = normaliseDockSlots(slots)
        prefs(context).edit().putString(KEY_DOCK_SLOTS, normalised.joinToString(",")).apply()
    }

    /** IMP-168: set one dock slot's id (settings swap-picker target), persisted immediately. */
    fun setDockSlot(context: Context, index: Int, slotId: String) {
        if (index !in 0 until DOCK_SLOT_COUNT) return
        val slots = loadDockSlots(context).toMutableList()
        slots[index] = slotId
        setDockSlots(context, slots)
    }

    /** IMP-168: move a dock slot up/down by one (settings reorder buttons), persisted. */
    fun moveDockSlot(context: Context, index: Int, delta: Int) {
        val slots = loadDockSlots(context).toMutableList()
        val target = index + delta
        if (index !in slots.indices || target !in slots.indices) return
        val tmp = slots[index]
        slots[index] = slots[target]
        slots[target] = tmp
        setDockSlots(context, slots)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Shared with SettingsPrefs' #82 reconciliation: the capsule prefs
     * file + enabled key, so the settings document can tell "capsule
     * file never written" apart from "written false". Internal: every
     * other caller goes through [isCapsuleEnabled]/[setCapsuleEnabled].
     */
    internal fun capsulePrefs(context: Context) = prefs(context)

    internal const val KEY_ENABLED_NAME: String = KEY_ENABLED

    /**
     * IMP-005: live capsule-enabled state. [RestoreWishSync] combines this
     * flow, so toggling the capsule in Settings (or the QS tile) reaches the
     * helper's restore wish without a process restart — previously the host
     * handed `RestoreWishSync` a frozen one-shot `MutableStateFlow`, so the
     * wish never changed after process start. Seeded lazily on first read
     * (needs a Context for the initial persisted value); [setCapsuleEnabled]
     * and [isCapsuleEnabled] keep it current thereafter, and
     * [ensureCapsuleEnabledFlow] re-seeds it from disk on host (re)start.
     *
     * All seeding/toggle writes go through [capsuleLock]: [isCapsuleEnabled],
     * [setCapsuleEnabled] and [ensureCapsuleEnabledFlow] race legitimately
     * (Main-thread Settings toggle, tile service, deferred IO startup), and
     * an unsynchronized `capsuleEnabledSeeded` flag could let a stale
     * first-read seed overwrite a newer toggle. Every mutator also re-syncs
     * the flow from the persisted value, so a toggle written behind this
     * object's back (direct prefs edit, backup restore) still surfaces on
     * the next read instead of leaving a stale value frozen in the flow.
     */
    private val _capsuleEnabled = MutableStateFlow(false)
    private val capsuleLock = Any()
    private var capsuleEnabledSeeded = false

    val capsuleEnabledFlow: StateFlow<Boolean> = _capsuleEnabled.asStateFlow()

    /** (Re)seed [capsuleEnabledFlow] from the persisted value; called by the host at process start. */
    fun ensureCapsuleEnabledFlow(context: Context): StateFlow<Boolean> {
        synchronized(capsuleLock) {
            _capsuleEnabled.value = prefs(context).getBoolean(KEY_ENABLED, false)
            capsuleEnabledSeeded = true
        }
        return capsuleEnabledFlow
    }

    /** First-run defaults: New chat, Voice call, Teach, Hide. No sample tasks. */
    private val DEFAULT_SLOTS: List<String> = listOf(SLOT_NEW_CHAT, SLOT_VOICE_CALL, SLOT_TEACH, SLOT_HIDE)

    fun loadSlots(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_SLOTS, null)
        if (raw.isNullOrBlank()) return DEFAULT_SLOTS
        val parsed = raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (parsed.isEmpty()) return DEFAULT_SLOTS
        // Always exactly SLOT_COUNT slots: pad with Hide, truncate extras.
        return (parsed + List(SLOT_COUNT) { SLOT_HIDE }).take(SLOT_COUNT)
    }

    fun saveSlots(context: Context, slots: List<String>) {
        val normalised = (slots.map { it.trim() }.filter { it.isNotEmpty() } +
            List(SLOT_COUNT) { SLOT_HIDE }).take(SLOT_COUNT)
        prefs(context).edit().putString(KEY_SLOTS, normalised.joinToString(",")).apply()
    }

    /** Set one slot's id (swap-picker target), persisted immediately. */
    fun setSlot(context: Context, index: Int, slotId: String) {
        if (index !in 0 until SLOT_COUNT) return
        val slots = loadSlots(context).toMutableList()
        slots[index] = slotId
        saveSlots(context, slots)
    }

    /** Move a slot up/down by one (settings reorder buttons), persisted. */
    fun moveSlot(context: Context, index: Int, delta: Int) {
        val slots = loadSlots(context).toMutableList()
        val target = index + delta
        if (index !in slots.indices || target !in slots.indices) return
        val tmp = slots[index]
        slots[index] = slots[target]
        slots[target] = tmp
        saveSlots(context, slots)
    }

    fun isCapsuleEnabled(context: Context): Boolean {
        val persisted = prefs(context).getBoolean(KEY_ENABLED, false)
        synchronized(capsuleLock) {
            // Re-sync on first seed AND whenever the flow has drifted from
            // disk (an out-of-band toggle must not stay frozen in the flow
            // that RestoreWishSync collects).
            if (!capsuleEnabledSeeded || _capsuleEnabled.value != persisted) {
                capsuleEnabledSeeded = true
                _capsuleEnabled.value = persisted
            }
        }
        return persisted
    }

    fun setCapsuleEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, value).apply()
        synchronized(capsuleLock) {
            capsuleEnabledSeeded = true
            _capsuleEnabled.value = value
        }
    }

    fun isHoldToTalkEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HOLD_TO_TALK, true)

    fun setHoldToTalkEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_HOLD_TO_TALK, value).apply()
    }

    /** Expanded capsule card scale (P180), clamped to [MIN_CARD_SCALE]..[MAX_CARD_SCALE]. */
    fun getCardScale(context: Context): Float =
        prefs(context).getFloat(KEY_CARD_SCALE, DEFAULT_CARD_SCALE)
            .coerceIn(MIN_CARD_SCALE, MAX_CARD_SCALE)

    fun setCardScale(context: Context, value: Float) {
        prefs(context).edit().putFloat(
            KEY_CARD_SCALE,
            value.coerceIn(MIN_CARD_SCALE, MAX_CARD_SCALE),
        ).apply()
    }

    /** Human label for a stored slot id; SAVED_TASK shows its id honestly. */
    fun labelFor(slotId: String): String = when {
        slotId == SLOT_NEW_CHAT -> "New chat"
        slotId == SLOT_VOICE_CALL -> "Voice call"
        slotId == SLOT_VOICE_NOTE -> "Voice note"
        slotId == SLOT_STOP_TASK -> "Stop task"
        slotId == SLOT_TEACH -> "Teach"
        slotId == SLOT_OPEN_SHIINA -> "Open Shiina"
        slotId == SLOT_ASK_SCREEN -> "Ask Screen"
        slotId == SLOT_CLIPBOARD_ASK -> "Clipboard Ask"
        slotId == SLOT_HIDE -> "Hide"
        slotId.startsWith(SAVED_TASK_PREFIX) ->
            slotId.removePrefix(SAVED_TASK_PREFIX).trim().ifBlank { "Saved task" }
        else -> slotId
    }

    const val SLOT_NEW_CHAT = "NEW_CHAT"
    const val SLOT_VOICE_CALL = "VOICE_CALL"
    const val SLOT_VOICE_NOTE = "VOICE_NOTE"
    const val SLOT_STOP_TASK = "STOP_TASK"
    const val SLOT_TEACH = "TEACH"
    const val SLOT_OPEN_SHIINA = "OPEN_SHIINA"
    const val SLOT_ASK_SCREEN = "ASK_SCREEN"
    const val SLOT_CLIPBOARD_ASK = "CLIPBOARD_ASK"
    const val SLOT_HIDE = "HIDE"
}
