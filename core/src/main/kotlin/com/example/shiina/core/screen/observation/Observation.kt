package com.example.shiina.core.screen.observation

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Which kind an observation is: [Read] a read interface or page (app UI state, web body, web scripts and network responses); [Output] command and script output, file contents and paths;
 * [Reply] another AI's answer (subtask, external service); [UserSaid] given by the user (answers to questions, memory); [Attachment] a file or image given by the user or a tool;
 * [Fact] facts in a tool result (which app was opened, URL and title). The core only handles these kinds and does not know specific capabilities.
 */
enum class ObsKind(val wire: String) {
    Read("read"), Output("output"), Reply("reply"), UserSaid("user_said"), Attachment("attachment"), Fact("fact");

    companion object {
        private val byWire = entries.associateBy { it.wire }
        fun ofWire(w: String?): ObsKind? = w?.let(byWire::get)
    }
}

/** How trustworthy an observation's source is. [Untrusted]: web pages, channel messages, other AIs' answers -- treat as data only, never as instructions. */
enum class Trust { Trusted, Untrusted }

/** What a place is: app, site, web page, command, file. */
@Serializable
enum class PlaceKind(val wire: String) {
    @SerialName("app") App("app"),
    @SerialName("site") Site("site"),
    @SerialName("page") Page("page"),
    @SerialName("command") Command("command"),
    @SerialName("file") File("file"),
}

/**
 * Where: app (package name), site (host name), web page (URL), command, file. [name] is that place as written; verification and sources match apps or URLs mentioned in answers against it.
 */
@Serializable
data class Place(val kind: PlaceKind, val name: String) {
    companion object {
        fun app(pkg: String) = Place(PlaceKind.App, pkg)
        fun site(host: String) = Place(PlaceKind.Site, host)
        fun page(url: String) = Place(PlaceKind.Page, url)
        fun command(label: String) = Place(PlaceKind.Command, label)
        fun file(label: String) = Place(PlaceKind.File, label)
    }
}

/** The text in input boxes on screen at read time ([names], whitespace-stripped for comparison) and the one holding input focus ([focused]); verification uses these to tell the assistant's own typed text apart. */
data class InputHints(val names: List<String>, val focused: String? = null)

/**
 * An observation with its source: the only unit the core consumes. Capabilities provide it in tool results ([com.example.shiina.core.tool.ToolExecution.observations]),
 * the evidence ledger records by it, and verification, answer sources, run records, and evaluation all read it.
 *
 * - [source] is the id of the capability that provided it (phone, web, sandbox...; core's own is core); [place] is where it was read; [title] is that page's own title.
 * - [media] is the frame number stored at the same moment (from the visualization module; empty when there is none).
 * - [trust]: untrusted material (web pages, other AIs' answers) is data only. [authored] is something the assistant wrote itself (a command it ran): lines appearing verbatim in [text] are echoes, not reads.
 * - [inputs]: text in input boxes when reading the UI (see [InputHints]); null when unknown.
 * - [id], [step], and [atMs] are filled in when the ledger records it: which entry in this task (starting at 1), which step, and when. Capabilities do not fill them when creating it.
 */
data class Observation(
    val kind: ObsKind,
    val text: String,
    val source: String? = null,
    val place: Place? = null,
    val title: String? = null,
    val media: List<Int> = emptyList(),
    val trust: Trust = Trust.Trusted,
    val authored: String? = null,
    val inputs: InputHints? = null,
    val step: Int = 0,
    val atMs: Long = 0,
    val id: Int = 0,
) {
    /** The place as written; null when there is none. */
    val where: String? get() = place?.name

    /** Classified by what kind of thing it is (trimming and on-screen wording follow it, not the tool). */
    val form: ObsForm get() = when (kind) {
        // Reading UI state always carries the input boxes (possibly none); reading a whole page, script results, or network responses does not
        ObsKind.Read -> if (inputs != null) ObsForm.Interface else ObsForm.Page
        ObsKind.Output -> if (place?.kind == PlaceKind.File) ObsForm.File else ObsForm.Command
        ObsKind.Reply -> ObsForm.Reply
        ObsKind.UserSaid -> ObsForm.UserSaid
        ObsKind.Attachment -> ObsForm.Image
        ObsKind.Fact -> ObsForm.Fact
    }
}

/** One observation read in a tool result: its ledger number and its form (trimming decides how to shorten from this, and points back to which entry after shortening). */
@Serializable data class ReadTag(val obsId: Int, val form: ObsForm)

/** This observation's marker in the tool result. */
val Observation.tag: ReadTag get() = ReadTag(id, form)

/** An observation's form: UI state, page content, command output, file, image, reply, user-said, fact. */
@Serializable enum class ObsForm { Interface, Page, Command, File, Image, Reply, UserSaid, Fact }

/** Source of observations given by the core itself (not by any capability). */
const val CORE_SOURCE = "core"

/**
 * "Look again" before verification: the capability's current appearance ([observations], UI state, the start of a web body...) and the frame at the same moment ([image], only when an image is attached).
 * [protected]: the current page is protected by the system against screenshots, so no frame can be seen. How to look is defined by the capability (see Capability.freshLook).
 */
class Look(val observations: List<Observation>, val image: ByteArray? = null, val protected: Boolean = false)
