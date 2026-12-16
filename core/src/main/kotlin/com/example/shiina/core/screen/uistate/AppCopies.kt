package com.example.shiina.core.screen.uistate

/**
 * An app installed in another user (a clone, work profile, or similar profile): [packageName] is the package name, [userId] that user's id (used to specify it when opening),
 * [userName] is the name the system gave that user (in the system language, not hardcoded; empty when unreadable).
 */
data class AppCopy(val packageName: String, val userId: Int, val userName: String) {
    /** Name shown to the model: "app name (another copy: that user's name)". */
    fun label(appLabel: String): String = "$appLabel (another copy: ${userName.ifBlank { "user $userId" }})"
}

/**
 * Which other users' app copies Shiina may open, and the items listed. Pure logic, shared by the built-in assistant (judging which users are usable) and Shiina (listing and checking).
 *
 * Judge whether a user is usable (using Android's multi-user concepts, reading UserInfo and UserProperties from UserManager and the names the system itself gave the flags, not the user's name):
 * 1. Exclude first, regardless of anything else: user type has private; the system's flag names contain HIDDEN or PRIVATE; the system marks it hidden from other apps
 *    (UserProperties profileApiVisibility); guest, demo, ephemeral, or disabled (flag names GUEST / DEMO / EPHEMERAL / DISABLED,
 *    falling back to these stock flag bits when flag names are unreadable). Private-space-like profiles are never listed or opened, even if running and linked to the current user.
 * 2. Running and unlocked; not in quiet mode (a paused work profile is in quiet mode).
 * 3. Linked to the current user: the same profile group (profileGroupId) as the current user, or the parent user reported by the system (parentId) is the current user.
 * 4. And recognizably a clone or work profile: user type has clone, the system's flag names contain CLONE, or UserProperties says it shares media with its parent user,
 *    or it is the stock work-profile type android.os.usertype.profile.MANAGED.
 * Anything unreadable counts as not satisfied: rather omit one copy than touch a profile the user did not mean to show others.
 */
object AppCopies {
    // UserInfo.FLAG_* (stock values); used only when the system's flag names cannot be read
    const val FLAG_GUEST = 0x4
    const val FLAG_DISABLED = 0x40
    const val FLAG_QUIET_MODE = 0x80
    const val FLAG_EPHEMERAL = 0x100
    const val FLAG_DEMO = 0x200
    private const val EXCLUDED_FLAGS = FLAG_GUEST or FLAG_DISABLED or FLAG_EPHEMERAL or FLAG_DEMO
    private val EXCLUDED_NAMES = setOf("GUEST", "DEMO", "EPHEMERAL", "DISABLED")

    /** UserInfo.NO_PROFILE_GROUP_ID (i.e. UserHandle.USER_NULL): not in any profile group. */
    const val NO_PROFILE_GROUP = -10000
    const val TYPE_MANAGED = "android.os.usertype.profile.MANAGED"

    /**
     * A user as read by the built-in assistant: [flags] the UserInfo flags, [flagNames] the names the system gave these flags (UserInfo.flagsToString, including system-custom ones;
     * null when unreadable), [type] the user type (null when unreadable), [profileGroupId] the profile group, [parentId] the parent user reported by the system (null when there is none),
     * [running] is running, [unlocked] is unlocked, [quiet] is in quiet mode, [mediaShared] is UserProperties.isMediaSharedWithParent,
     * [hidden] UserProperties marks it hidden from other apps; these two are null when unreadable.
     */
    data class User(
        val id: Int,
        val flags: Int,
        val type: String?,
        val profileGroupId: Int,
        val running: Boolean,
        val unlocked: Boolean = running,
        val quiet: Boolean = false,
        val mediaShared: Boolean? = null,
        val hidden: Boolean? = null,
        val flagNames: List<String>? = null,
        val parentId: Int? = null,
        val name: String = "",
    )

    /** Why a user is or is not usable; only [Copy] is usable. */
    enum class Verdict { Copy, Self, Private, Flags, Stopped, Locked, Quiet, NotLinked, NotCopy }

    fun verdict(u: User, current: Int, group: Int): Verdict {
        val type = u.type.orEmpty()
        val names = u.flagNames.orEmpty().map { it.uppercase() }
        return when {
            u.id == current -> Verdict.Self
            type.contains("private", ignoreCase = true) || u.hidden == true ||
                names.any { "HIDDEN" in it || "PRIVATE" in it } -> Verdict.Private
            (if (u.flagNames != null) names.any { it in EXCLUDED_NAMES } else u.flags and EXCLUDED_FLAGS != 0) -> Verdict.Flags
            !u.running -> Verdict.Stopped
            !u.unlocked -> Verdict.Locked
            u.quiet || u.flags and FLAG_QUIET_MODE != 0 || "QUIET_MODE" in names -> Verdict.Quiet
            !(u.profileGroupId == group && group != NO_PROFILE_GROUP) && u.parentId != current -> Verdict.NotLinked
            type.contains("clone", ignoreCase = true) || names.any { "CLONE" in it } || u.mediaShared == true || type == TYPE_MANAGED -> Verdict.Copy
            else -> Verdict.NotCopy
        }
    }

    /** The profile group of the current user [current]; the current user itself when it cannot be read or is in no group. */
    fun groupOf(current: Int, users: List<User>): Int =
        users.firstOrNull { it.id == current }?.profileGroupId?.takeIf { it != NO_PROFILE_GROUP } ?: current

    /** Ids of the other users whose apps can be opened. */
    fun usable(current: Int, users: List<User>): List<Int> {
        val group = groupOf(current, users)
        return users.filter { verdict(it, current, group) == Verdict.Copy }.map { it.id }
    }

    /** One line of diagnostics: each other user's id, flags (and the system's flag names), type, profile group, parent, verdict; contains neither names nor installed apps. */
    fun summary(current: Int, users: List<User>): String {
        val group = groupOf(current, users)
        val others = users.filter { it.id != current }
        val usable = others.count { verdict(it, current, group) == Verdict.Copy }
        if (others.isEmpty()) return "no other users"
        return "${others.size} other, $usable usable: " + others.joinToString("; ") { u ->
            "${u.id} flags=0x${Integer.toHexString(u.flags)}" + (u.flagNames?.let { " (${it.joinToString("|")})" } ?: "") +
                " type=${u.type ?: "?"} group=${u.profileGroupId}" + (u.parentId?.let { " parent=$it" } ?: "") +
                (if (!u.running) " stopped" else if (u.unlocked) " unlocked" else " locked") +
                " -> ${verdict(u, current, group).name.lowercase()}"
        }
    }

    /** A few fields of one user in `dumpsys user`: the names the system gave the flags (in parentheses), and the parent user (parentId). */
    data class Dumped(val flagNames: List<String>?, val parentId: Int?)

    private val DUMP_USER = Regex("""UserInfo\{(\d+):""")
    private val DUMP_PARENT = Regex("""parentId=(-?\d+)""")
    private val DUMP_FLAGS = Regex("""^\s*Flags:\s*-?\d+\s*\(([^)]*)\)""")

    /** Read `dumpsys user`: each user's (by id) flag names and parent user; null when flag names cannot be read. Used when reflection cannot read flag names. */
    fun parseDumpsys(output: String): Map<Int, Dumped> {
        val out = linkedMapOf<Int, Dumped>()
        var id: Int? = null
        for (line in output.lineSequence()) {
            val user = DUMP_USER.find(line)
            if (user != null) {
                val u = user.groupValues[1].toInt()
                id = u
                out[u] = Dumped(null, DUMP_PARENT.find(line)?.groupValues?.get(1)?.toInt())
                continue
            }
            val u = id ?: continue
            val flags = DUMP_FLAGS.find(line) ?: continue
            out[u] = out.getValue(u).copy(flagNames = flags.groupValues[1].split('|').map(String::trim).filter(String::isNotEmpty))
        }
        return out
    }

    /**
     * A listed another-copy: [apps] apps the current user can open (package name, display name), [users] the usable other users (with names),
     * [packages] the packages installed for each user. Only list ones the current user also has installed (matching the apps in the list), ordered as in [apps].
     */
    fun copies(apps: List<Pair<String, String>>, users: List<UserProfile>, packages: Map<Int, Set<String>>): List<AppCopy> =
        apps.flatMap { (pkg, _) ->
            users.filter { pkg in packages[it.id].orEmpty() }.map { AppCopy(pkg, it.id, it.name) }
        }
}
