package com.example.shiina.core.cap.video

import com.example.shiina.core.tool.AgentTool

internal object VideoGroup {
    val tools: List<AgentTool> = listOf(VideoFrames, VideoInfoTool, VideoSave, VideoGenerate)
}
