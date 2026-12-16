package com.example.shiina.core.cap.phone

import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.Verb

/** Share a workspace image to an app; only opens the share page, sends nothing. */
internal object ShareImage : ShareFileTool("phone_share_image", "image", "image",
    "/workspace/out/images/cat.png or /workspace/inbox/photo.jpg") {
    override val verb = Verb.ShareImage
    override val label = "Share image to app"
    override fun available(ctx: ToolContext) = ctx.phone.screen.canShareImage
    override suspend fun share(ctx: ToolContext, packageName: String, path: String, text: String?) =
        ctx.phone.screen.shareImage(packageName, path, text)
}
