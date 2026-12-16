package com.example.shiina.core.agent

import com.example.shiina.core.capability.PromptEnv
import com.example.shiina.core.capability.PromptSections
import com.example.shiina.core.prompt.PersonaPrompt
import com.example.shiina.core.prompt.Prompts

/**
 * System prompt: P0 identity (prompts/system/identity.md), P1 general principles (system/principles.md, naming no tools),
 * then the general-tool rules (capabilities/general.md, the general tools are always present), then the core's own sections and each capability's sections.
 * A section is present only when that group of tools appears in this task's tool list sent to the model: the description and the tools come from the same decision.
 * Assembled once at task start and unchanged within the task.
 */
object SystemPrompt {
    /**
     * [assistant] is the assistant's self-name (the "what to call it" in the persona), Shiina by default; cleaned here by [PersonaPrompt.nickname] before entering the prompt.
     * When it is not Shiina, the identity sentence uses it, immediately followed by a note: Shiina is the name of the app it lives in, and later Shiina mentions in the prompt and tool descriptions refer to that app and itself.
     * When it is Shiina, byte-for-byte the same as before this parameter existed.
     */
    fun identity(assistant: String = PersonaPrompt.DEFAULT_NICKNAME): String {
        // The name lands outside the fence; clean it again here rather than trusting the caller to have cleaned it
        val name = PersonaPrompt.nickname(assistant)
        return listOfNotNull(
            Prompts.fill(Prompts.system("identity"), mapOf("assistant" to name)),
            if (name == PersonaPrompt.DEFAULT_NICKNAME) null else Prompts.fill(Prompts.read("persona/renamed.md"), mapOf("assistant" to name)),
            Prompts.system("principles"),
            read(GENERAL),
        ).joinToString("\n\n")
    }

    /** Append the persona layer after identity, principles and general rules; return as-is when there is no persona. */
    fun withPersona(base: String, layer: String?): String = if (layer == null) base else "$base\n\n$layer"

    /**
     * Build the language-directive section from the language preference.
     * When a specific language is selected (such as English or Chinese), instruct the model to think, write step notes, tool reasons and the final reply in that language.
     * When empty or system-adaptive, instruct the model to mirror the language of the user's prompt exactly.
     */
    fun languageDirective(languageTag: String?): String {
        val tag = languageTag?.trim()?.lowercase()
        return when {
            tag == null || tag.isEmpty() || tag == "system" ->
                "## Communication & Reasoning Language\nAlways mirror the language of the user's prompt for all internal thinking, progress notes, tool call reasons, and final replies."
            tag.startsWith("en") ->
                "## Communication & Reasoning Language\nYou must think, formulate all progress notes, tool call reasons, and final replies in English."
            tag.startsWith("zh") ->
                "## Communication & Reasoning Language\nYou must think, formulate all progress notes, tool call reasons, and final replies in Chinese."
            tag.startsWith("ja") ->
                "## Communication & Reasoning Language\nYou must think, formulate all progress notes, tool call reasons, and final replies in Japanese."
            tag.startsWith("es") ->
                "## Directiva de idioma\nDebes pensar, formular todas las notas de progreso, motivos de llamadas a herramientas y respuestas finales en español."
            tag.startsWith("ko") ->
                "## 언어 설정\n모든 생각, 진행 상황 메모, 도구 호출 이유 및 최종 답변은 한국어로 작성해야 합니다."
            tag.startsWith("ar") ->
                "## توجيه اللغة\nيجب عليك التفكير وكتابة جميع ملاحظات التقدم وأسباب استخدام الأدوات والردود النهائية باللغة العربية."
            tag.startsWith("fa") ->
                "## راهنمای زبان\nباید تمام افکار، یادداشت‌های پیشرفت، دلایل فراخوانی ابزارها و پاسخ‌های نهایی را به فارسی بنویسید."
            tag.startsWith("pt") ->
                "## Diretriz de idioma\nVocê deve pensar, formular todas as notas de progresso, motivos de chamada de ferramentas e respostas finais em português."
            tag.startsWith("id") || tag.startsWith("in") ->
                "## Arahan Bahasa\nAnda harus berpikir, menulis semua catatan kemajuan, alasan pemanggilan alat, dan balasan akhir dalam bahasa Indonesia."
            tag.startsWith("ru") ->
                "## Языковая директива\nВы должны думать, формулировать все заметки о ходе выполнения, причины вызова инструментов и окончательные ответы на русском языке."
            tag.startsWith("tr") ->
                "## Dil Yönergesi\nTüm düşünceleri, ilerleme notlarını, araç çağrı nedenlerini ve nihai yanıtları Türkçe olarak oluşturmalısınız."
            else ->
                "## Communication & Reasoning Language\nAlways mirror the language of the user's prompt for all internal thinking, progress notes, tool call reasons, and final replies."
        }
    }

    /** Append the language-directive layer after the base prompt. */
    fun withLanguage(base: String, languageTag: String?): String {
        val directive = languageDirective(languageTag)
        return if (directive.isBlank()) base else "$base\n\n$directive"
    }

    /**
     * That turn in the group: explain this is a group chat and whether the current speaker is the user themself. When not the user,
     * write the other party's id in the group ([member]) so the model does not mistake a group member for the user or tell group members the user's business.
     */
    fun inGroup(base: String, owner: Boolean, member: String): String = "$base\n\n" +
        if (owner) Prompts.system("group_owner") else Prompts.fill(Prompts.system("group_member"), mapOf("member" to member))

    fun assemble(identity: String, sections: List<String>): String = (listOf(identity) + sections).joinToString("\n\n")

    private const val GENERAL = "general"

    /** One capability description section. */
    internal fun read(name: String): String = Prompts.capability(name)
}

/**
 * The core's own sections, ahead of each capability's: which entry point the groups that expand only when used are reached from (groups, listing only groups opened in this task; kept after expansion so the system prompt changes less);
 * how to choose between two or more screens and cooperate across them (channels); what to hand to the user once a screen is expanded, and the check before ordering or sending (handover);
 * how to read a screen that an action result carries inline (inline-screen); doing many steps at once (batch).
 */
internal object CoreSections : PromptSections {
    override fun sections(env: PromptEnv): List<String> = listOfNotNull(
        env.gate(SystemPrompt.read("groups")).takeIf { it.lines().size > 1 },
        SystemPrompt.read("channels").takeIf { env.screens >= 2 },
        SystemPrompt.read("handover").takeIf { env.openScreens >= 1 },
        SystemPrompt.read("inline-screen").takeIf { env.inlineScreen && env.openScreens >= 1 },
        SystemPrompt.read("batch").takeIf { DO_STEPS_TOOL in env.offered },
    ).map(env::gate)
}
