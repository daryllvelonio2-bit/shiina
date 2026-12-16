package com.example.shiina.ui

import com.example.shiina.core.assembly.knownTools
import com.example.shiina.core.assembly.legacyNames
import com.example.shiina.core.tool.LegacyNames
import com.example.shiina.core.tool.ToolIndex
import com.example.shiina.core.tool.Verb

/**
 * 工具在界面上的说法:按工具的动作 [Verb](稳定的码)取界面文字;同一动作在不同界面上说法不同的,按工具名单列。
 * 都查不到(插件等外来工具)才显示声明里的 label,再没有就显示工具名。
 * 改名前的运行记录里的旧名按 [legacy] 认成现在的工具。
 *
 * 工具声明第一次建起来要把所有工具组初始化一遍(真机调试包上一秒多),所以到第一次真要叫出某个工具的名字时才建:
 * 启动、打开对话这些只是「拿着备用」的地方不再在主线程上白等。之后再取几乎不花时间。
 *
 * 移植说明(相对 Mika `ui/ToolLabels.kt`):Mika 按动作查 `R.string.tool_*` 资源再经 `i18n.tr()` 取界面语言的文字;
 * Shiina 的 app 还没有 `tool_*` 资源、也没有 `tr()`/`UiText` 界面文字源(P232 字符串迁移未落地,见
 * `i18n/AppLanguage.kt` 的 groundwork 说明与 `chat/RunTimelineModel.kt` 内联文案的先例),所以这里把
 * Mika 的 `values-zh` 资源文字原样内联成 [String] 表。中文资源与工具声明的 label 一字不差(ToolLabelsTest 核对
 * 每个声明了 label 的工具),故中文模式行为与 Mika 相同;资源迁移落地后把两张表换回 `R.string` id + `tr()`
 * 即可,构造器与 [label] 的 API 不变。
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
        /** 同一动作在不同界面上说法不同的工具,按工具名取。 */
        val BY_NAME: Map<String, String> = mapOf(
            "web_wait_for" to "等网页变化",
        )

        /** 动作 → 界面文字(Mika `values-zh` 对应资源的值);中文资源与工具声明的 label 一字不差(ToolLabelsTest 核对每个声明了 label 的工具)。 */
        val BY_VERB: Map<Verb, String> = mapOf(
            Verb.ListApps to "查看已装的 App",
            Verb.LaunchApp to "打开 App",
            Verb.TakeUserApp to "接手你屏幕上的 App",
            Verb.PresentToUser to "把 App 放回你的屏幕",
            Verb.ShareText to "分享文字到 App",
            Verb.ShareAudio to "分享音频到 App",
            Verb.ShareImage to "分享图片到 App",
            Verb.AudioGenerate to "生成语音",
            Verb.AudioSave to "保存音频",
            Verb.AudioTranscribe to "转写音频",
            Verb.Speak to "说话",
            Verb.ShareVideo to "分享视频到 App",
            Verb.VideoGenerate to "生成视频",
            Verb.VideoFrames to "看视频",
            Verb.VideoInfo to "查看视频信息",
            Verb.VideoSave to "保存视频",
            Verb.SetAlarm to "设闹钟",
            Verb.SetTimer to "设计时器",
            Verb.ShowAlarms to "查看闹钟",
            Verb.AddCalendarEvent to "添加日程",
            Verb.BulkAddCalendarEvents to "批量添加日程",
            Verb.SetWheel to "拨滚轮",
            Verb.PhoneFind to "滚动查找",
            Verb.WaitFor to "等待界面条件",
            Verb.PhoneEvent to "等待界面事件",
            Verb.PhoneExtract to "提取界面数据",
            Verb.PhoneDialog to "检查弹窗",
            Verb.PhoneGesture to "多点手势",
            Verb.PhoneCommand to "系统命令",
            Verb.RootCommand to "root 命令",
            Verb.CallState to "通话状态",
            Verb.CallDial to "拨打电话",
            Verb.CallAnswer to "AI 接听",
            Verb.CallHangup to "挂断电话",
            Verb.CallTakeover to "人工接管",
            Verb.Query to "查找界面控件",
            Verb.Collect to "采集多屏内容",
            Verb.PhoneRun to "连续操作手机",
            Verb.ListDeviceFiles to "查看设备文件",
            Verb.SearchDeviceFiles to "搜索设备文件",
            Verb.CopyDeviceFile to "复制设备文件",
            Verb.CopyMediaToWorkspace to "复制相册文件",
            Verb.RunCommand to "处理文件",
            Verb.RunBundledScript to "运行自带脚本",
            Verb.ReadFile to "读文件",
            Verb.ViewImage to "看图",
            Verb.WriteFile to "写文件",
            Verb.SearchFiles to "搜索文件",
            Verb.EditFile to "改文件",
            Verb.ListFiles to "列出文件",
            Verb.JobStatus to "查看后台命令",
            Verb.JobOutput to "读后台命令输出",
            Verb.JobStop to "停止后台命令",
            Verb.ShareFile to "导出文件",
            Verb.ListFolderFiles to "查看授权文件夹",
            Verb.PhoneDataRead to "读取手机数据",
            Verb.PhoneDataWrite to "修改手机数据",
            Verb.SmsSend to "发送短信",
            Verb.ImageGenerate to "生成图片",
            Verb.ImageEdit to "修改图片",
            Verb.ImageSave to "保存图片",
            Verb.Navigate to "打开网页",
            Verb.WebSearch to "搜索网页",
            Verb.Tabs to "切换网页标签",
            Verb.SiteMode to "切换网页版本",
            Verb.KeepOpen to "保持网页开着",
            Verb.AppAfterTask to "定下 App 做完后留着还是关掉",
            Verb.WebFetch to "读网页",
            Verb.ReadPage to "读网页",
            Verb.Downloads to "查看下载",
            Verb.Capture to "查看网页收到的数据",
            Verb.EvaluateJs to "读取网页数据",
            Verb.SiteCommand to "运行站点命令",
            Verb.Upload to "上传文件",
            Verb.HandleObstacle to "遇到障碍",
            Verb.KnowledgeSearch to "查找 App/网站知识",
            Verb.SkillSearch to "查找技能",
            Verb.KnowledgeRead to "查看 App/网站知识",
            Verb.SkillRead to "查看技能",
            Verb.SkillSave to "保存技能",
            Verb.SkillImport to "导入技能",
            Verb.MemorySearch to "查找记忆",
            Verb.MemorySave to "写入记忆",
            Verb.MemoryEdit to "修改记忆",
            Verb.SettingsList to "查看设置",
            Verb.SettingsSet to "改设置",
            Verb.SelfStatus to "查看自身状态",
            Verb.SelfOpenScreen to "打开 Mika 的页面",
            Verb.SelfOpenFile to "打开文件",
            Verb.SelfNotify to "发通知",
            Verb.SelfCopy to "复制文字",
            Verb.SelfOpenBrowser to "在浏览器里打开",
            Verb.SelfSearch to "在浏览器里搜索",
            Verb.SelfSites to "查看网站登录",
            Verb.SelfUserPage to "查看正在看的网页",
            Verb.SelfLogin to "请你登录网站",
            Verb.SelfConfirmLogin to "核对登录",
            Verb.SelfFavorites to "常用网站",
            Verb.EndNotDone to "说明没办成的原因",
            Verb.AskUser to "问你一个问题",
            Verb.HandToUser to "请你接手",
            Verb.RequestConfirmation to "请你同意",
            Verb.Wait to "等待",
            Verb.Diagnose to "检查屏幕",
            Verb.Back to "返回",
            Verb.PressKey to "按键",
            Verb.Observe to "看屏幕",
            Verb.ListElements to "读取界面元素",
            Verb.Screenshot to "截图",
            Verb.Scroll to "滚动",
            Verb.Swipe to "滑动",
            Verb.Tap to "点击",
            Verb.TypeText to "输入文字",
            Verb.ClearText to "清空输入框",
            Verb.ChannelSendOwner to "发送到我的渠道",
            Verb.MiniAppOpen to "打开小应用",
            Verb.MiniAppQuery to "查小应用",
            Verb.MiniAppRun to "用小应用",
            Verb.MiniAppUndo to "撤销小应用里的改动",
            Verb.MiniAppSave to "保存小应用",
            Verb.OpenLink to "打开链接",
            Verb.SpawnAgent to "派子任务查资料",
            Verb.ScheduleTask to "管理定时任务",
            Verb.ProfileEdit to "修改「关于你」",
            Verb.DoEach to "逐项处理",
            Verb.HistoryRead to "回看这个对话之前的内容",
            Verb.NoticesRead to "读通知",
            Verb.ViewUserScreen to "查看你发来的屏幕",
            Verb.ViewPastScreens to "回看之前的屏幕",
            Verb.Describe to "看图识别屏幕",
            Verb.FindVisually to "看图查找控件",
            Verb.Script to "运行网页脚本",
            // 经 MCP 的调用在界面上说连接器名,这里只管网页上的鼠标键盘操作
            Verb.Interact to "鼠标键盘操作",
            Verb.TaskMemorySearch to "查找以前的任务",
            Verb.TaskMemoryTimeline to "查看以前任务的步骤",
            Verb.TaskMemoryStep to "查看以前任务的一步",
            Verb.ListDeviceDirectoryHints to "查看手机目录",
            Verb.UpdateDeviceDirectoryDescription to "更新目录说明",
        )
    }
}
