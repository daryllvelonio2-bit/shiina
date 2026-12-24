package com.example.shiina.setup

/**
 * Pure requirement model for the onboarding "App access" step.
 *
 * Every row is backed either by manifest permissions (live state read by the
 * page from `PermissionExplainerData.snapshots`) or by device-access switches
 * with no permission row (`DeviceAccess`: accessibility service, notification
 * listener). This file holds no Android types, so the grouping/visibility/
 * progress logic is plain-JVM testable.
 *
 * Rows whose every backing permission is NOT_APPLICABLE or NOT_DECLARED on
 * this device are hidden by [evaluateAccessRows] (e.g. POST_NOTIFICATIONS
 * below API 33, media permissions below API 33 where the legacy storage
 * permission is the applicable one, CAMERA/health which the manifest does
 * not declare). Install-granted normal permissions (INTERNET, WAKE_LOCK, …)
 * deliberately get no row: the user can do nothing about them.
 */

enum class AccessGroup { Essential, PhoneData }

enum class DeviceAccessKind { Accessibility, NotificationListener }

enum class AccessSettingsAction {
    Overlay,
    Battery,
    ExactAlarm,
    UsageAccess,
    InstallPackages,
    Notifications,
    NotificationListener,
    Accessibility,
    AppDetails,
}

enum class AccessState { On, Partial, Off, NotApplicable, NotDeclared }

data class AccessRequirement(
    val id: String,
    val title: String,
    val subtitle: String,
    val group: AccessGroup,
    /** Manifest permissions backing this row; empty when [deviceAccess] is set. */
    val permissions: List<String> = emptyList(),
    val deviceAccess: DeviceAccessKind? = null,
    /** Runtime permissions requested together when the row is tapped while Off. */
    val runtimePermissions: List<String> = emptyList(),
    val settingsAction: AccessSettingsAction,
)

private const val P = "android.permission."

val ACCESS_REQUIREMENTS: List<AccessRequirement> = listOf(
    // ---- Essential: Shiina cannot really work without these ----
    AccessRequirement(
        "notifications", "Notifications",
        "Task progress, keep-alive and call notices. Without them Shiina runs silently.",
        AccessGroup.Essential,
        permissions = listOf(P + "POST_NOTIFICATIONS"),
        runtimePermissions = listOf(P + "POST_NOTIFICATIONS"),
        settingsAction = AccessSettingsAction.Notifications,
    ),
    AccessRequirement(
        "microphone", "Microphone",
        "Voice input and calls. Without it, voice features stay off.",
        AccessGroup.Essential,
        permissions = listOf(P + "RECORD_AUDIO"),
        runtimePermissions = listOf(P + "RECORD_AUDIO"),
        settingsAction = AccessSettingsAction.AppDetails,
    ),
    AccessRequirement(
        "exact_alarms", "Exact alarms",
        "Scheduled tasks fire on time, even in Doze. Without it, schedules are approximate.",
        AccessGroup.Essential,
        permissions = listOf(P + "SCHEDULE_EXACT_ALARM"),
        settingsAction = AccessSettingsAction.ExactAlarm,
    ),
    AccessRequirement(
        "overlay", "Display over other apps",
        "The floating capsule. Without it, the capsule cannot appear.",
        AccessGroup.Essential,
        permissions = listOf(P + "SYSTEM_ALERT_WINDOW"),
        settingsAction = AccessSettingsAction.Overlay,
    ),
    AccessRequirement(
        "battery", "Unrestricted battery",
        "Keeps Shiina's helper and scheduled work alive in the background.",
        AccessGroup.Essential,
        permissions = listOf(P + "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"),
        settingsAction = AccessSettingsAction.Battery,
    ),
    AccessRequirement(
        "notification_access", "Notification access",
        "Lets Shiina read notifications when you ask about them.",
        AccessGroup.Essential,
        deviceAccess = DeviceAccessKind.NotificationListener,
        settingsAction = AccessSettingsAction.NotificationListener,
    ),
    AccessRequirement(
        "usage_access", "Usage access",
        "Which app is in front, for phone-control answers. Granted on the system page.",
        AccessGroup.Essential,
        permissions = listOf(P + "PACKAGE_USAGE_STATS"),
        settingsAction = AccessSettingsAction.UsageAccess,
    ),
    AccessRequirement(
        "install_apps", "Install unknown apps",
        "Lets the in-app updater hand downloaded APKs to the system installer.",
        AccessGroup.Essential,
        permissions = listOf(P + "REQUEST_INSTALL_PACKAGES"),
        settingsAction = AccessSettingsAction.InstallPackages,
    ),
    AccessRequirement(
        "accessibility", "Accessibility service",
        "Set in Phone control; shown here so its state is visible in one place.",
        AccessGroup.Essential,
        deviceAccess = DeviceAccessKind.Accessibility,
        settingsAction = AccessSettingsAction.Accessibility,
    ),

    // ---- Phone & personal data: features ask again in context, but granting
    // them here means those features work the first time they are used ----
    AccessRequirement(
        "messages", "Messages (SMS)",
        "Read and send texts when you ask Shiina to.",
        AccessGroup.PhoneData,
        permissions = listOf(P + "READ_SMS", P + "SEND_SMS"),
        runtimePermissions = listOf(P + "READ_SMS", P + "SEND_SMS"),
        settingsAction = AccessSettingsAction.AppDetails,
    ),
    AccessRequirement(
        "call_log", "Call log",
        "Read recent calls, and add entries when a feature needs it.",
        AccessGroup.PhoneData,
        permissions = listOf(P + "READ_CALL_LOG", P + "WRITE_CALL_LOG"),
        runtimePermissions = listOf(P + "READ_CALL_LOG", P + "WRITE_CALL_LOG"),
        settingsAction = AccessSettingsAction.AppDetails,
    ),
    AccessRequirement(
        "contacts", "Contacts",
        "Names behind numbers, and saving contacts you ask for.",
        AccessGroup.PhoneData,
        permissions = listOf(P + "READ_CONTACTS", P + "WRITE_CONTACTS"),
        runtimePermissions = listOf(P + "READ_CONTACTS", P + "WRITE_CONTACTS"),
        settingsAction = AccessSettingsAction.AppDetails,
    ),
    AccessRequirement(
        "calendar", "Calendar",
        "Read events and add ones you ask Shiina to schedule.",
        AccessGroup.PhoneData,
        permissions = listOf(P + "READ_CALENDAR", P + "WRITE_CALENDAR"),
        runtimePermissions = listOf(P + "READ_CALENDAR", P + "WRITE_CALENDAR"),
        settingsAction = AccessSettingsAction.AppDetails,
    ),
    AccessRequirement(
        "location", "Location",
        "Precise or approximate place, only when you ask where something is.",
        AccessGroup.PhoneData,
        permissions = listOf(P + "ACCESS_FINE_LOCATION", P + "ACCESS_COARSE_LOCATION"),
        runtimePermissions = listOf(P + "ACCESS_FINE_LOCATION", P + "ACCESS_COARSE_LOCATION"),
        settingsAction = AccessSettingsAction.AppDetails,
    ),
    AccessRequirement(
        "media", "Photos, videos & audio",
        "Work with media in your library when you ask. (Legacy storage permission below Android 13; API 34+ may grant selected photos only.)",
        AccessGroup.PhoneData,
        permissions = listOf(
            P + "READ_MEDIA_IMAGES", P + "READ_MEDIA_VIDEO", P + "READ_MEDIA_AUDIO",
            P + "READ_MEDIA_VISUAL_USER_SELECTED", P + "READ_EXTERNAL_STORAGE",
        ),
        runtimePermissions = listOf(P + "READ_MEDIA_IMAGES", P + "READ_MEDIA_VIDEO", P + "READ_MEDIA_AUDIO", P + "READ_MEDIA_VISUAL_USER_SELECTED"),
        settingsAction = AccessSettingsAction.AppDetails,
    ),
    AccessRequirement(
        "phone_bluetooth", "Phone & Bluetooth",
        "Phone state, own numbers, answering calls (as default phone app) and Bluetooth audio devices.",
        AccessGroup.PhoneData,
        permissions = listOf(
            P + "BLUETOOTH_CONNECT", P + "READ_PHONE_STATE",
            P + "READ_PHONE_NUMBERS", P + "ANSWER_PHONE_CALLS",
        ),
        runtimePermissions = listOf(
            P + "BLUETOOTH_CONNECT", P + "READ_PHONE_STATE",
            P + "READ_PHONE_NUMBERS", P + "ANSWER_PHONE_CALLS",
        ),
        settingsAction = AccessSettingsAction.AppDetails,
    ),
)

data class AccessRowState(val requirement: AccessRequirement, val state: AccessState)

/**
 * Live state of one requirement. Device-access rows read [deviceStates];
 * permission rows are On only when every *applicable* backing permission is
 * on (partially granted groups read Off). When no backing permission is
 * applicable, the row reports why: NotApplicable if any backing permission
 * reported so, else NotDeclared. Pure.
 *
 * IMP-113 (media row only): on API 34+ the "Select photos and videos" grant
 * is [AccessState.Partial] — the user granted media access, but not the
 * full library. Full library (the READ_MEDIA_* trio, or legacy storage
 * below API 33) still reads On; selected-photos-only reads Partial; the
 * group logic itself stays pure, so callers map the selected-only grant to
 * Partial here. Partial keeps the row visible (see [evaluateAccessRows])
 * and the row tap still re-asks/opens settings like Off.
 */
fun requirementState(
    requirement: AccessRequirement,
    permissionStates: Map<String, AccessState>,
    deviceStates: Map<DeviceAccessKind, Boolean>,
): AccessState {
    requirement.deviceAccess?.let { kind ->
        return if (deviceStates[kind] == true) AccessState.On else AccessState.Off
    }
    val applicable = requirement.permissions
        .map { permissionStates[it] ?: AccessState.NotDeclared }
        .filter { it == AccessState.On || it == AccessState.Off || it == AccessState.Partial }
    if (applicable.isEmpty()) {
        val states = requirement.permissions.map { permissionStates[it] }
        return if (AccessState.NotApplicable in states) AccessState.NotApplicable else AccessState.NotDeclared
    }
    if (requirement.id == "media") {
        val images = permissionStates[P + "READ_MEDIA_IMAGES"]
        val video = permissionStates[P + "READ_MEDIA_VIDEO"]
        val audio = permissionStates[P + "READ_MEDIA_AUDIO"]
        val selected = permissionStates[P + "READ_MEDIA_VISUAL_USER_SELECTED"]
        val legacy = permissionStates[P + "READ_EXTERNAL_STORAGE"]
        // Legacy below API 33: trio are NotApplicable there, storage is the grant.
        if (legacy == AccessState.On) return AccessState.On
        val trioApplicable = listOf(images, video, audio).any { it == AccessState.On || it == AccessState.Off }
        if (!trioApplicable && selected != AccessState.On && selected != AccessState.Partial) {
            return AccessState.Off
        }
        // All three full media permissions granted -> full access.
        if (listOf(images, video, audio).all { it == AccessState.On }) return AccessState.On
        // Any full grant, or the selected-photos grant alone, is partial access.
        if (listOf(images, video, audio, selected).any { it == AccessState.On || it == AccessState.Partial }) {
            return AccessState.Partial
        }
        return AccessState.Off
    }
    return if (applicable.all { it == AccessState.On }) AccessState.On else AccessState.Off
}

/** Visible rows only: NotApplicable / NotDeclared requirements are hidden. Pure. */
fun evaluateAccessRows(
    permissionStates: Map<String, AccessState>,
    deviceStates: Map<DeviceAccessKind, Boolean>,
    requirements: List<AccessRequirement> = ACCESS_REQUIREMENTS,
): List<AccessRowState> = requirements.map { req ->
    AccessRowState(req, requirementState(req, permissionStates, deviceStates))
}.filter { it.state == AccessState.On || it.state == AccessState.Partial || it.state == AccessState.Off }

/** "X of Y ready" over the visible rows. Pure. Partial (IMP-113) counts ready: media access exists, just selected-only. */
fun grantedCount(rows: List<AccessRowState>): Int = rows.count { it.state == AccessState.On || it.state == AccessState.Partial }

/** True when every visible Essential row is On. Pure. Partial (IMP-113) counts ready. */
fun allEssentialGranted(rows: List<AccessRowState>): Boolean =
    rows.filter { it.requirement.group == AccessGroup.Essential }
        .all { it.state == AccessState.On || it.state == AccessState.Partial }

fun essentialGrantedCount(rows: List<AccessRowState>): Int =
    rows.count { it.requirement.group == AccessGroup.Essential && (it.state == AccessState.On || it.state == AccessState.Partial) }

fun essentialTotal(rows: List<AccessRowState>): Int =
    rows.count { it.requirement.group == AccessGroup.Essential }

// --- IMP-163 Readiness Dashboard ---------------------------------------------
// Pure grouping of the same access rows by the capability they enable, so
// the setup page and the self-check page share one readiness model. Every
// requirement belongs to exactly one capability; rows hidden by
// evaluateAccessRows (not applicable on this device) never appear.

/** Capability a group of access rows enables (IMP-163 dashboard headings). */
enum class ReadinessCapability(val label: String) {
    Chat("Chat"),
    PhoneControl("Phone Control"),
    AiCalls("AI Calls"),
    BackgroundSchedules("Background Schedules"),
}

/** Capability for a requirement id; unknown ids fall back to Chat. Pure. */
fun readinessCapability(requirementId: String): ReadinessCapability = when (requirementId) {
    "notifications" -> ReadinessCapability.Chat
    "microphone" -> ReadinessCapability.AiCalls
    "exact_alarms", "battery" -> ReadinessCapability.BackgroundSchedules
    "overlay", "notification_access", "usage_access", "install_apps", "accessibility" ->
        ReadinessCapability.PhoneControl
    "messages", "call_log", "contacts", "calendar", "location", "media", "phone_bluetooth" ->
        ReadinessCapability.PhoneControl
    else -> ReadinessCapability.Chat
}

/** What still works without a capability (shown in the Fix-next flow). Pure. */
fun withoutCapabilityText(capability: ReadinessCapability): String = when (capability) {
    ReadinessCapability.Chat ->
        "Without these, chat still works — you just miss task progress and call notices."
    ReadinessCapability.PhoneControl ->
        "Without these, chat and answers still work; Shiina answers from what you type instead of doing it on the phone."
    ReadinessCapability.AiCalls ->
        "Without the microphone, typing chat and phone tasks still work; voice input and AI calls stay off."
    ReadinessCapability.BackgroundSchedules ->
        "Without these, scheduled tasks still run when Shiina is open; they may fire late or not at all in the background."
}

/** One capability's rows plus its ready count. Pure. */
data class ReadinessGroup(val capability: ReadinessCapability, val rows: List<AccessRowState>) {
    val granted: Int get() = rows.count { it.state == AccessState.On || it.state == AccessState.Partial }
    val total: Int get() = rows.size
    // Partial (IMP-113 selected-photos media) counts ready above, so it is
    // not a Fix-next step either — only genuinely Off rows are missing.
    val missing: List<AccessRowState> get() = rows.filter { it.state == AccessState.Off }
}

/** Rows grouped by capability, in dashboard order; empty groups omitted. Pure. */
fun readinessGroups(rows: List<AccessRowState>): List<ReadinessGroup> =
    ReadinessCapability.entries.mapNotNull { capability ->
        val groupRows = rows.filter { readinessCapability(it.requirement.id) == capability }
        if (groupRows.isEmpty()) null else ReadinessGroup(capability, groupRows)
    }

/** Overall readiness as a percentage (0 when there are no visible rows). Pure. */
fun readinessPercent(rows: List<AccessRowState>): Int =
    if (rows.isEmpty()) 0 else (grantedCount(rows) * 100 / rows.size)

/** Missing rows in Fix-next order (dashboard order, then row order). Pure. */
fun fixNextRows(rows: List<AccessRowState>): List<AccessRowState> =
    readinessGroups(rows).flatMap { it.missing }


/** IMP-163: what still works without this grant (the requirement's own subtitle). Pure. */
fun whatWorksWithout(requirement: AccessRequirement): String =
    requirement.subtitle.ifBlank { "Works without it" }
