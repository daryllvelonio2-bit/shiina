package com.example.shiina.core.tool

/**
 * A tool waits inside its own execute for the user to answer a question (the same consent as the operation itself).
 * Returns null when there is nobody to ask (unattended, timed out, the channel cannot answer); the caller
 * must treat that as a refusal and never auto-approve.
 */
internal interface AskPort {
    suspend fun awaitAnswer(prompt: String, options: List<String>?): String?
}
