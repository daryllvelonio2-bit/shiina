package com.example.shiina.core.cap.github

import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.Entry
import com.example.shiina.core.tool.Risk
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolDef
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.tool.fail
import com.example.shiina.core.tool.okObj
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.put

/**
 * Chat-invoked GitHub sign-in: Shiina starts a device-code grant, shows the
 * code + verification page in chat via ask_user, waits for the user to
 * approve on GitHub and tap “Done”, then polls and saves the sealed token.
 * No answer (timeout / nobody there) is a refusal — nothing is saved and
 * the grant is abandoned. The token never reaches the model, logs, or argv.
 */
internal object GithubLogin : AgentTool {
    override val capability: String get() = GITHUB
    override val verb = Verb.GithubLogin
    override val label = "Sign in to GitHub"
    override val risk = Risk.Write
    override val offScreen = true
    override val logged = true
    override val entry = Entry.Opens
    override val def = ToolDef(
        "github_login",
        Prompts.tool("github_login"),
        emptyMap(),
        emptyList(),
    )

    override fun available(ctx: ToolContext) = ctx[GithubCapability.KEY]?.port != null

    override suspend fun execute(
        a: com.example.shiina.core.tool.Args,
        ctx: ToolContext,
    ): ToolExecution {
        val cap = ctx[GithubCapability.KEY] ?: return fail("github_unavailable", "GitHub sign-in is not available here.")
        val port = cap.port ?: return fail("github_unavailable", "GitHub sign-in is not available here.")
        val existing = port.currentLogin()
        if (existing != null) {
            return ToolExecution(okObj {
                put("ok", true)
                put("alreadySignedIn", true)
                put("login", existing)
            })
        }
        val begin = try {
            port.begin()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return fail("github_login_failed", "Could not start GitHub sign-in: ${e.message?.take(200) ?: e.javaClass.simpleName}")
        }
        val grant = begin.challenge
        val ask = ctx.ask ?: return fail(
            "cannot_ask",
            "Cannot ask you here to approve GitHub sign-in. Open Settings › Models › Accounts and tap “Sign in with GitHub” instead.",
        )
        val url = grant.verificationUriComplete ?: grant.verificationUri
        val prompt = "Sign in to GitHub: open $url and enter code ${grant.userCode} " +
            "(expires in ${grant.expiresInMinutes} min). Approve Shiina there, then tap Done here."
        val answer = ask.awaitAnswer(prompt, listOf("Done", "Cancel"))
            ?: return fail("no_answer", "No answer; GitHub sign-in was cancelled and nothing was saved.")
        if (!answer.trim().equals("Done", ignoreCase = true)) {
            return fail("declined", "GitHub sign-in cancelled; nothing was saved.")
        }
        return try {
            val login = port.finish(begin)
            ToolExecution(okObj {
                put("ok", true)
                put("login", login)
            }).committing()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            fail("github_login_failed", "GitHub sign-in did not finish: ${e.message?.take(200) ?: e.javaClass.simpleName}. " +
                "If you approved on GitHub, try again from Settings › Models › Accounts.")
        }
    }
}
