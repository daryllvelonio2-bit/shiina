package com.example.shiina.core.agent

/**
 * The moment before a reply without calls is accepted as the final answer (the seam): externally, one more sentence can still be inserted here, e.g. words the user sent again mid-task.
 * [Accept] accepts as usual (then goes to review); [Continue] does not accept, gives [note] to the model as a reminder, and the task continues.
 */
sealed interface BeforeAccept {
    data object Accept : BeforeAccept
    data class Continue(val note: String) : BeforeAccept
}
