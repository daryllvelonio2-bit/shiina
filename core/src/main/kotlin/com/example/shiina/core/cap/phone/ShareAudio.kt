package com.example.shiina.core.cap.phone

import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.Verb

/** Share a workspace audio file to an app; only opens the share page, sends nothing. */
internal object ShareAudio : ShareFileTool("phone_share_audio", "audio", "audio", "/workspace/out/audio/line.wav") {
    override val verb = Verb.ShareAudio
    override val label = "Share audio to app"
    override fun available(ctx: ToolContext) = ctx.phone.screen.canShareAudio
    override suspend fun share(ctx: ToolContext, packageName: String, path: String, text: String?) =
        ctx.phone.screen.shareAudio(packageName, path, text)
}
