package com.example.shiina.core.general

import com.example.shiina.core.tool.AgentTool

/** General tools (belonging to no particular screen): wait, look back, ask the user, confirm, hand over to the user, handle obstacles, end when something cannot be done, look up and read knowledge and skills, write down a skill at the user's request, memory, and reading earlier turns of this conversation. In the order sent to the model. */
internal object GeneralGroup {
    val tools: List<AgentTool> = listOf(
        Wait, ViewPastScreens, ViewUserScreen, AskUser, RequestConfirmation, HandToUser, HandleObstacle, EndNotDone,
        KnowledgeSearch, KnowledgeRead, SkillSearch, SkillRead, SkillSave, SkillImportTool, MemorySearch, MemorySave, MemoryEdit, ProfileEdit, HistoryRead, NoticesRead, WebSearchTool, WebFetchTool, ScheduleTask, SpawnAgent, SendWorker, CreateWorker,
        TaskMemorySearch, TaskMemoryTimeline, TaskMemoryStepRead,
        com.example.shiina.core.self.SettingsList, com.example.shiina.core.self.SettingsSet,
    ) + com.example.shiina.core.self.SelfGroup.tools
}
