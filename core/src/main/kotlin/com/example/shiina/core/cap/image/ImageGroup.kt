package com.example.shiina.core.cap.image

import com.example.shiina.core.tool.AgentTool

/** Image group: spend once to generate/edit, and save workspace images to the gallery. Save tools are offered only when the user allows them. */
internal object ImageGroup {
    /** All declarations (unaware of this task's toggles); used by knownTools and run records to recognize names. */
    val tools: List<AgentTool> = listOf(ImageGenerate, ImageEdit, ImageSave(ask = true))

    /** Tools actually given to this task: with saving off, not even declarations are sent. */
    fun forTask(saveEnabled: Boolean, askBeforeSave: Boolean): List<AgentTool> = buildList {
        add(ImageGenerate)
        add(ImageEdit)
        if (saveEnabled) add(ImageSave(askBeforeSave))
    }
}
