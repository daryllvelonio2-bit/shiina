package com.example.shiina.core.remote

/**
 * What another AI hands over through MCP goes here: into the front desk of one conversation, the same
 * path and the same reply queue as text the user types in Shiina. The tasks it dispatches, the words it
 * says and the files belong to that conversation, so opening it on the phone continues the same chat.
 * The implementation lives in the app. An authorized source is the owner: it can do what the user can do
 * on the phone.
 */
interface ExternalDesk {
    /**
     * Hand over one utterance [text] (the user's own words). With no [conversation], continue this AI's
     * latest conversation (start a new one when [new] is true). Returns once that front-desk turn has
     * finished, waiting at most [waitMs] (decided by [holdMs]); when it is still replying,
     * [Reply.replying] is true and [read] picks it up. [attachments] are completely uploaded upload ids;
     * a message with attachments becomes a task straight away, the same as in Shiina itself.
     */
    suspend fun send(caller: Caller, text: String, conversation: String?, new: Boolean, attachments: List<String>, waitMs: Long): Reply

    /**
     * What is new in one conversation after [cursor]; without a cursor, all of it. With nothing worth
     * telling the other AI it waits, at most [waitMs]: Shiina spoke, something needs the user, or the work
     * finished returns at once; plain step-by-step progress does not wake the caller on its own but comes
     * along with the next return, never skipped.
     */
    suspend fun read(caller: Caller, conversation: String, cursor: String?, waitMs: Long): Reply

    /** Recent conversations (including ones started on the phone), newest first. */
    fun list(caller: Caller): List<Line>

    /** One file of a conversation, read from [offset]. */
    fun file(conversation: String, id: String, offset: Long): FileChunk

    /** Take a file in: the same chunked uploads as the task API; null when this phone cannot take files. */
    val uploads: RemoteUploads?

    /** How long one call from [caller] may be held without answering (see [ClientHolds]); not chosen by the other side. */
    fun holdMs(caller: Caller): Long = ClientHolds.START_MS

    /** The client behind [caller] gave up after one call waited [afterMs] (closed the connection). */
    fun gaveUp(caller: Caller, afterMs: Long) {}

    /** Who is talking: [key] says which AI (which conversation to continue), [label] is the name a person reads ("via Claude"). */
    data class Caller(val key: String, val label: String)

    /**
     * One return: [conversation] is the conversation id; [text] is what is new in that conversation
     * (written the way a transcript reads); [cursor] goes back on the next call. [note] is a sentence to
     * pass to the user as it is (for example that the previous conversation was deleted).
     */
    data class Reply(
        val conversation: String,
        val text: String,
        val cursor: String,
        val replying: Boolean = false,
        val note: String? = null,
    )

    /** One conversation in the list: title, where it came from (null when started on the phone), when it last changed, what is in progress (the task-board lines). */
    data class Line(val conversation: String, val title: String, val via: String?, val updatedAt: Long?, val active: String?)

    /** One piece read out: [nextOffset] is null at the end; an image ([mime]) comes whole so the other AI can look at it. */
    class FileChunk(val name: String, val mime: String, val size: Long, val sha256: String?, val offset: Long, val data: ByteArray, val nextOffset: Long?)

    /** A sentence that can be passed to the user as it is (no model configured, conversation not found, ...). */
    class Refused(message: String) : Exception(message)
}