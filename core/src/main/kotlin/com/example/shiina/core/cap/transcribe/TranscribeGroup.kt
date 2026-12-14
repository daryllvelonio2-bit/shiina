package com.example.shiina.core.cap.transcribe

import com.example.shiina.core.tool.AgentTool

internal object TranscribeGroup {
    val tools: List<AgentTool> = listOf(AudioTranscribe)
}
