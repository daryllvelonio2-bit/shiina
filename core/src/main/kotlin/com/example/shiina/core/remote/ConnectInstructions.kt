package com.example.shiina.core.remote

/**
 * The text the "use Shiina from other AIs" page copies out. One copy carries everything the receiving AI
 * needs: the address it connects to and the token, and the rule that the token goes into a private token
 * file and is never echoed back into the conversation. Built here, not in the page, so the wording is the
 * same for every connection way and can be checked with a plain JVM test.
 */
object ConnectInstructions {
    /** The header the other AI fills in; the same one MCP configs use. */
    const val HEADER = "Authorization"

    /** The rule every copy block repeats: the token is a secret the other AI keeps to itself. */
    const val TOKEN_RULE = "Save the token as a private token file; don't print it or paste it back into the chat."

    fun bearer(token: String) = "Bearer $token"

    /** Only the ends of a token, for showing on screen; the copy buttons always copy the whole token. */
    fun masked(token: String) = if (token.length <= 12) "\u2026" else token.take(6) + "\u2026" + token.takeLast(4)

    /**
     * The paragraph to paste into the other AI's chat. [publicMcp] is the public address (https://.../mcp)
     * once the remote path is ready; without it the paragraph points at the address reachable at hand
     * (USB or Wi-Fi) and says so.
     */
    fun message(publicMcp: String?, token: String): String = MESSAGE + " " + when {
        publicMcp != null -> "Remote access is on. Connect to this phone remotely, not over a USB cable: " +
            "$publicMcp (MCP: $publicMcp), access token $token. $TOKEN_RULE"
        else -> "Access token: $token, for connecting over USB, Wi-Fi or a private VPN when there's no cable, " +
            "or after remote access is turned on. $TOKEN_RULE"
    }

    /** The fragment a computer's MCP client takes: address plus the Authorization header. */
    fun config(url: String, token: String): String = """
        {
          "mcpServers": {
            "shiina": {
              "type": "http",
              "url": "$url",
              "headers": { "$HEADER": "${bearer(token)}" }
            }
          }
        }
    """.trimIndent()

    private const val MESSAGE = "Connect this computer to Shiina on my phone: if you can add MCP servers, add " +
        "Shiina as an MCP server; otherwise install the Skill if you support Skills, or the Shiina CLI if you can " +
        "run commands. If the phone is plugged in, use authorized ADB. Verify by listing the MCP tools. Afterwards, " +
        "when I ask Shiina for something, pass on my own words with shiina_send and show me Shiina's replies as " +
        "they are. Do not send Shiina anything while connecting."
}