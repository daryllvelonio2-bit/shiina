package com.example.shiina.core.cap.github

/**
 * App-side GitHub sign-in port: begin a device-code grant, let the chat
 * tool show the code via ask_user, then poll and persist sealed.
 * The token itself never enters core tool arguments, logs, or the model.
 */
interface GithubLoginPort {
    /** Signed-in GitHub login (e.g. "@octocat"), or null when not signed in. */
    fun currentLogin(): String?

    /** Start a device-code grant; the challenge is shown to the user, the grant stays with the port until [finish]. */
    suspend fun begin(): GithubBegin

    /** Poll the grant from [begin] until the user approves on GitHub, then save the sealed session. Returns the login. */
    suspend fun finish(begin: GithubBegin): String
}

data class GithubChallenge(
    val userCode: String,
    val verificationUri: String,
    val verificationUriComplete: String?,
    val expiresInMinutes: Long,
)

/** Challenge + opaque grant from [GithubLoginPort.begin]; only the challenge reaches the chat tool. The grant stays opaque (the port implementation casts it back). */
class GithubBegin(
    val challenge: GithubChallenge,
    val grant: Any,
)
