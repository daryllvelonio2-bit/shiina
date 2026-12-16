package com.example.shiina.core.cap.audio

import com.example.shiina.core.tool.AgentTool

/** Audio group: synthesize a passage into a file, save workspace audio to the music library, and let Shiina speak up on its own. Save/speak tools are offered only when the user allows them. */
internal object AudioGroup {
    val tools: List<AgentTool> = listOf(AudioGenerate, AudioSave(ask = true), Speak)

    fun forTask(saveEnabled: Boolean, askBeforeSave: Boolean, speakTool: Boolean): List<AgentTool> = buildList {
        add(AudioGenerate)
        if (speakTool) add(Speak)
        if (saveEnabled) add(AudioSave(askBeforeSave))
    }
}
