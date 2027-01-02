package com.example.shiina.ui

import com.example.shiina.core.assembly.knownTools
import com.example.shiina.core.assembly.legacyNames
import com.example.shiina.core.tool.LegacyNames
import com.example.shiina.core.tool.ToolIndex
import com.example.shiina.core.tool.Verb

/**
 * How tools are named on screen: take the UI text by the tool's verb [Verb] (a stable code);
 * tools where the same verb is phrased differently on different surfaces are listed by tool name.
 * Only when neither matches (external tools such as plugins) fall back to the label in the declaration,
 * and if there is none, to the tool name.
 * Old names in run records from before a rename are resolved to the current tool via [legacy].
 *
 * Building the tool declarations for the first time initializes every tool group (over a second in a
 * debug build on a real device), so they are only built when a tool's name is actually needed:
 * places that merely keep them ready, such as startup or opening a conversation, no longer wait on
 * the main thread for nothing. Later lookups cost almost nothing.
 *
 * Porting note (relative to Shiina `ui/ToolLabels.kt`): Shiina looked up `R.string.tool_*` resources
 * by verb and then got the UI-language text via `i18n.tr()`; Shiina's app has no `tool_*` resources
 * yet and no `tr()`/`UiText` UI text source (the P232 string migration has not landed; see the
 * groundwork note in `i18n/AppLanguage.kt` and the precedent of inline text in
 * `chat/RunTimelineModel.kt`), so here Shiina's `values-zh` resource text is inlined as-is into
 * [String] tables. The Chinese resource text matched each tool declaration's label exactly
 * (ToolLabelsTest checks every tool that declares a label), so Chinese-mode behavior matched Shiina;
 * once the resource migration lands, swap both tables back to `R.string` ids + `tr()` and the
 * constructor and [label] API stay unchanged.
 */
class ToolLabels(tools: () -> ToolIndex = ::knownTools, legacy: () -> LegacyNames = ::legacyNames) {
    constructor(tools: ToolIndex) : this({ tools })

    private val tools by lazy(tools)
    private val legacy by lazy(legacy)

    fun label(tool: String): String {
        val info = tools[tool] ?: legacy.resolve(tool)?.let { tools[it] }
        val res = info?.let { BY_NAME[it.name] ?: BY_VERB[it.verb] }
        return res ?: info?.label ?: tool
    }

    companion object {
        /** Tools where the same verb is phrased differently on different surfaces, looked up by tool name. */
        val BY_NAME: Map<String, String> = mapOf(
            "web_wait_for" to "Wait for web page change",
            // run_command shares Verb.RunCommand with background-job views only in the table below via BY_VERB;
            // the declared label for the command entry itself is Handle files (core SandboxGroup).
            "run_command" to "Handle files",
        )

        /** Verb -> UI text (the values of the corresponding Shiina `values-zh` resources); the Chinese resource text matched each tool declaration's label exactly (ToolLabelsTest checks every tool that declares a label). */
        val BY_VERB: Map<Verb, String> = mapOf(
            Verb.ListApps to "View installed apps",
            Verb.LaunchApp to "Open app",
            Verb.TakeUserApp to "Take over the app on your screen",
            Verb.PresentToUser to "Put the app back on your screen",
            Verb.ShareText to "Share text to app",
            Verb.ShareAudio to "Share audio to app",
            Verb.ShareImage to "Share image to app",
            Verb.AudioGenerate to "Generate speech",
            Verb.AudioSave to "Save audio",
            Verb.AudioTranscribe to "Transcribe audio",
            Verb.Speak to "Speak",
            Verb.ShareVideo to "Share video to app",
            Verb.VideoGenerate to "Generate video",
            Verb.VideoFrames to "Watch video",
            Verb.VideoInfo to "View video info",
            Verb.VideoSave to "Save video",
            Verb.SetAlarm to "Set alarm",
            Verb.SetTimer to "Set timer",
            Verb.ShowAlarms to "View alarms",
            Verb.AddCalendarEvent to "Add event",
            Verb.BulkAddCalendarEvents to "Add events in batch",
            Verb.SetWheel to "Turn wheel",
            Verb.PhoneFind to "Scroll and find",
            Verb.WaitFor to "Wait for UI condition",
            Verb.PhoneEvent to "Wait for UI event",
            Verb.PhoneExtract to "Extract UI data",
            Verb.PhoneDialog to "Inspect dialog",
            Verb.PhoneGesture to "Multi-point gesture",
            Verb.PhoneCommand to "System command",
            Verb.RootCommand to "root command",
            Verb.CallState to "Call status",
            Verb.CallDial to "Dial call",
            Verb.CallAnswer to "AI answer",
            Verb.CallHangup to "Hang up",
            Verb.CallTakeover to "Human takeover",
            Verb.Query to "Find UI controls",
            Verb.Collect to "Collect multi-screen content",
            Verb.PhoneRun to "Operate the phone in sequence",
            Verb.ListDeviceFiles to "View device files",
            Verb.SearchDeviceFiles to "Search device files",
            Verb.CopyDeviceFile to "Copy device file",
            Verb.CopyMediaToWorkspace to "Copy gallery file",
            Verb.RunCommand to "Run shell command",
            Verb.RunBundledScript to "Run bundled script",
            Verb.ReadFile to "Read file",
            Verb.ViewImage to "View image",
            Verb.WriteFile to "Write file",
            Verb.SearchFiles to "Search files",
            Verb.EditFile to "Edit file",
            Verb.ListFiles to "List files",
            Verb.JobStatus to "View background commands",
            Verb.JobOutput to "Read background command output",
            Verb.JobStop to "Stop background commands",
            Verb.ShareFile to "Export file",
            Verb.ListFolderFiles to "View authorized folders",
            Verb.PhoneDataRead to "Read phone data",
            Verb.PhoneDataWrite to "Modify phone data",
            Verb.SmsSend to "Send SMS",
            Verb.ImageGenerate to "Generate image",
            Verb.ImageEdit to "Edit image",
            Verb.ImageSave to "Save image",
            Verb.Navigate to "Open web page",
            Verb.WebSearch to "Search the web",
            Verb.Tabs to "Switch web tab",
            Verb.SiteMode to "Switch page version",
            Verb.KeepOpen to "Keep web page open",
            Verb.AppAfterTask to "Decide whether to keep or close the app after finishing",
            Verb.WebFetch to "Read web page",
            Verb.ReadPage to "Read web page",
            Verb.Downloads to "View downloads",
            Verb.Capture to "View web page data",
            Verb.EvaluateJs to "Read web page data",
            Verb.SiteCommand to "Run site command",
            Verb.Upload to "Upload file",
            Verb.HandleObstacle to "Hit an obstacle",
            Verb.KnowledgeSearch to "Find App/website knowledge",
            Verb.SkillSearch to "Find skills",
            Verb.KnowledgeRead to "View App/website knowledge",
            Verb.SkillRead to "View skills",
            Verb.SkillSave to "Save skill",
            Verb.SkillImport to "Import skill",
            Verb.MemorySearch to "Search memory",
            Verb.MemorySave to "Write memory",
            Verb.MemoryEdit to "Edit memory",
            Verb.SettingsList to "View settings",
            Verb.SettingsSet to "Change settings",
            Verb.SelfStatus to "View own status",
            Verb.SelfOpenScreen to "Open Shiina page",
            Verb.SelfOpenFile to "Open file",
            Verb.SelfNotify to "Send notification",
            Verb.SelfCopy to "Copy text",
            Verb.SelfOpenBrowser to "Open in browser",
            Verb.SelfSearch to "Search in browser",
            Verb.SelfSites to "View site sign-ins",
            Verb.SelfUserPage to "View page being viewed",
            Verb.SelfLogin to "Please sign in to the site",
            Verb.SelfConfirmLogin to "Verify sign-in",
            Verb.SelfFavorites to "Favorite sites",
            Verb.EndNotDone to "Explain why it could not be done",
            Verb.AskUser to "Ask you a question",
            Verb.HandToUser to "Please take over",
            Verb.RequestConfirmation to "Please confirm",
            Verb.Wait to "Wait",
            Verb.Diagnose to "Check screen",
            Verb.Back to "Back",
            Verb.PressKey to "Key press",
            Verb.Observe to "Look at screen",
            Verb.ListElements to "Read UI elements",
            Verb.Screenshot to "Screenshot",
            Verb.Scroll to "Scroll",
            Verb.Swipe to "Swipe",
            Verb.Tap to "Tap",
            Verb.TypeText to "Type text",
            Verb.ClearText to "Clear input box",
            Verb.ChannelSendOwner to "Send to my channel",
            Verb.MiniAppOpen to "Open miniapp",
            Verb.MiniAppQuery to "Query miniapp",
            Verb.MiniAppRun to "Use miniapp",
            Verb.MiniAppUndo to "Undo changes in miniapp",
            Verb.MiniAppSave to "Save miniapp",
            Verb.OpenLink to "Open link",
            Verb.SpawnAgent to "Dispatch a subtask to research",
            Verb.SendWorker to "Send to a worker",
            Verb.CreateWorker to "Create a worker",
            Verb.ScheduleTask to "Manage scheduled tasks",
            Verb.ProfileEdit to "Edit \"About you\"",
            Verb.DoEach to "Process item by item",
            Verb.HistoryRead to "Look back at earlier content in this conversation",
            Verb.NoticesRead to "Read notifications",
            Verb.ViewUserScreen to "View the screen you sent",
            Verb.ViewPastScreens to "Look back at earlier screens",
            Verb.Describe to "Recognize screen from image",
            Verb.FindVisually to "Find elements visually",
            Verb.Script to "Run web page script",
            // Calls via MCP are named by the connector on screen; this only covers mouse/keyboard operations on web pages
            Verb.Interact to "Mouse/keyboard operation",
            Verb.TaskMemorySearch to "Find earlier tasks",
            Verb.TaskMemoryTimeline to "View steps of earlier tasks",
            Verb.TaskMemoryStep to "View one step of an earlier task",
            Verb.ListDeviceDirectoryHints to "View phone directories",
            Verb.UpdateDeviceDirectoryDescription to "Update directory description",
            Verb.GithubLogin to "Sign in to GitHub",
        )
    }
}
