package com.example.shiina.core.cap.phone

import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.Verb

/** Share a workspace video to an app; only opens the share page, sends nothing. */
internal object ShareVideo : ShareFileTool("phone_share_video", "video", "video", "/workspace/out/video/clip.mp4") {
    override val verb = Verb.ShareVideo
    override val label = "Share video to app"
    override fun available(ctx: ToolContext) = ctx.phone.screen.canShareVideo
    override suspend fun share(ctx: ToolContext, packageName: String, path: String, text: String?) =
        ctx.phone.screen.shareVideo(packageName, path, text)
}
