package com.example.shiina.core.agent

import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.learn.knowledge.KNOWLEDGE_KINDS
import com.example.shiina.core.learn.knowledge.KnowledgeIndex
import com.example.shiina.core.learn.knowledge.PERSONAL_KIND
import com.example.shiina.core.learn.knowledge.RECOMMEND_MIN_SCORE
import com.example.shiina.core.learn.knowledge.SKILL_KINDS
import com.example.shiina.core.learn.knowledge.GuideCatalog
import com.example.shiina.core.learn.knowledge.GuideInfo
import com.example.shiina.core.learn.skills.PLUGIN_KIND
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import com.example.shiina.core.tool.Verb

internal const val SKILL_INDEX_HEADER = "All skills you have, one line each (when one fits this task, read its full text with skill_read before acting on it):"
internal const val KNOWLEDGE_INDEX_HEADER = "App and website knowledge you can refer to (read the full text with knowledge_read when needed):"
private const val RECOMMEND_COUNT = 3
/** Index descriptions are first truncated to this length; skill_search and skill_read still use the full description. */
internal const val INDEX_DESCRIPTION_CHARS = 200
/** Skill-index budget (characters) when the context size is unknown. */
internal const val INDEX_DEFAULT_BUDGET = 8000
private const val INDEX_MIN_DESCRIPTION = 60

/**
 * Index at task start (written once in the opening context, never changed mid-task):
 * App/site knowledge is retrieved from the task text as before (top 3 taken together with skills, knowledge only);
 * Skills are not filtered, listed within budget - built-ins first, Shiina's own personal skills next, plugin skills, imported skills last, each sorted by name, one line per skill (id, display name, description) -
 * the model judges from descriptions whether and which to use, reading the full text itself via skill_read when needed.
 * The budget ([budget]) governs only this first layer: descriptions first truncated to [INDEX_DESCRIPTION_CHARS] characters; if still over, shortened proportionally; if still over, kept in the order above,
 * with a closing line saying how many more exist unlisted, to find via skill_search. Imported skills marked manual-only in the original are excluded.
 */
internal object GuideRecommender {
    fun id(info: GuideInfo) = "${info.kind}:${info.name}"
    fun line(info: GuideInfo) = "- ${id(info)}(${info.display}):${info.description}"

    /** Knowledge and skills each under their own heading; null when neither exists. Personal skills are only those in use and on trial (see [GuideCatalog.items]). */
    fun index(catalog: GuideCatalog, task: String, contextTokens: Int? = null): String? {
        val knowledge = catalog.find(task, limit = RECOMMEND_COUNT, minScore = RECOMMEND_MIN_SCORE).filter { it.kind in KNOWLEDGE_KINDS }
        val skills = catalog.items.filter { it.kind in SKILL_KINDS && it.indexed }.sortedWith(compareBy({ rank(it) }, { it.name }))
        val parts = listOfNotNull(
            knowledge.takeIf { it.isNotEmpty() }?.let { KNOWLEDGE_INDEX_HEADER + "\n" + it.joinToString("\n", transform = ::line) },
            skills.takeIf { it.isNotEmpty() }?.let { SKILL_INDEX_HEADER + "\n" + skillLines(it, budget(contextTokens)) },
        )
        return parts.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    /** Skill-index budget (characters): about 2% of context (at roughly 3 characters per token), [INDEX_DEFAULT_BUDGET] when the context is unknown. */
    fun budget(contextTokens: Int?): Int =
        contextTokens?.takeIf { it > 0 }?.let { (it * 0.02 * 3).toInt().coerceAtLeast(4000) } ?: INDEX_DEFAULT_BUDGET

    /** Built-in > Shiina's own personal skills > plugin skills > imported skills. */
    private fun rank(info: GuideInfo): Int = when {
        info.kind == KnowledgeIndex.SKILL -> 0
        info.kind == PERSONAL_KIND && !info.imported -> 1
        info.kind == PLUGIN_KIND -> 2
        else -> 3
    }

    internal fun skillLines(skills: List<GuideInfo>, budget: Int): String {
        fun render(limit: Int) = skills.map { line(it, limit) }
        var lines = render(INDEX_DESCRIPTION_CHARS)
        val total = lines.sumOf { it.length + 1 }
        if (total > budget) lines = render((INDEX_DESCRIPTION_CHARS * budget / total).coerceAtLeast(INDEX_MIN_DESCRIPTION))
        if (lines.sumOf { it.length + 1 } <= budget) return lines.joinToString("\n")
        val kept = mutableListOf<String>()
        var used = 0
        for (l in lines) {
            if (used + l.length + 1 > budget) break
            kept += l; used += l.length + 1
        }
        val more = lines.size - kept.size
        return (kept + "($more more skills are not listed here; find them with skill_search by what the task needs.)").joinToString("\n")
    }

    private fun line(info: GuideInfo, limit: Int): String {
        val d = info.description.replace(Regex("\\s+"), " ").trim()
        return "- ${id(info)}(${info.display}):" + if (d.length > limit) d.takeWhole(limit - 1) + "…" else d
    }

    /** Give the skill name when skill_read successfully reads a personal skill. */
    fun viewedPersonal(verb: Verb?, content: JsonObject): String? {
        if (verb != Verb.SkillRead || content["ok"] != JsonPrimitive(true)) return null
        if ((content["kind"] as? JsonPrimitive)?.contentOrNull != PERSONAL_KIND) return null
        return (content["name"] as? JsonPrimitive)?.contentOrNull
    }
}
