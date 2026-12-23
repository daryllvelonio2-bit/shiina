package com.example.shiina.core.agent

import com.example.shiina.core.screen.observation.Place
import com.example.shiina.core.screen.observation.PlaceKind
import com.example.shiina.core.prompt.Feedback
import com.example.shiina.core.run.RunOrigin
import com.example.shiina.core.model.Author
import com.example.shiina.core.learn.knowledge.AppCandidates
import com.example.shiina.core.learn.knowledge.ChannelAdvisor
import com.example.shiina.core.learn.knowledge.KnowledgeEntry
import com.example.shiina.core.learn.memory.MemoryContextLayers
import com.example.shiina.core.learn.memory.MemoryContextLayers.layer0
import com.example.shiina.core.learn.memory.MemoryContextLayers.layer1
import com.example.shiina.core.learn.memory.MemoryContextLayers.layer2
import com.example.shiina.core.learn.memory.MemoryStoreDb
import com.example.shiina.core.learn.memory.MetaView
import com.example.shiina.core.learn.memory.RecordScope
import com.example.shiina.core.miniapp.PageValues
import com.example.shiina.core.learn.knowledge.toolsNote
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.proactive.ObservedContext
import com.example.shiina.core.run.record.Redactor
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.RunInbox
import com.example.shiina.core.learn.replay.RouteAnchors
import com.example.shiina.core.screen.map.ScreenMapRender
import com.example.shiina.core.screen.uistate.interfaces
import kotlinx.coroutines.CancellationException
import com.example.shiina.core.general.HISTORY_READ
import com.example.shiina.core.agent.AgentLoop.LoopHistory
import com.example.shiina.core.agent.AgentLoop.LoopOpening
import com.example.shiina.core.agent.AgentLoop.Companion.APP_CANDIDATES_STATE
import com.example.shiina.core.agent.AgentLoop.Companion.STEER_MARKER

// Agent loop: opening and history preparation, knowledge injection, runtime state, and steer assembly
internal suspend fun AgentLoop.prepareOpening(raw: String, rawPrior: List<Turn>): LoopOpening {
    // P4 scoped memory: L0 identity + L1 essential (global + this thread's
    // session) + L2 relevant (≤8 hits), deduped. Null storeDb (guest/tests)
    // falls back to no injection; legacy MemoryStore path is gone from here.
    val scopedBlock: Pair<String, List<String>>? = storeDb?.let { db ->
        val scopes = listOf(RecordScope.Global, RecordScope.Session(activeThreadId))
        val query = (PageValues.plain(raw) + " " + (rawPrior.lastOrNull()?.userText?.let(PageValues::plain).orEmpty())).trim()
        val (l1, l1Ids) = MemoryContextLayers.layer1WithIds(scopes.flatMap { db.forScope(it) })
        val hits = if (query.isBlank()) emptyList() else db.search(query, scopes, limit = 8)
        val l2Pairs = hits.mapNotNull { hit ->
            val rec = db.readRecord(hit.scope, hit.id) ?: return@mapNotNull null
            val meta = MetaView(
                id = rec.id, scope = hit.scope, folder = rec.folder, subject = rec.subject,
                predicate = rec.predicate, obj = rec.obj, category = rec.category,
                confidence = rec.confidence, pinned = rec.pinned, updatedAt = rec.updatedAt,
                pending = rec.pending, sourceType = rec.sourceType, tags = rec.tags,
            )
            meta to rec.body.ifBlank { hit.snippet }
        }
        val l2 = if (l2Pairs.isEmpty()) null else MemoryContextLayers.layer2(l2Pairs)
        val message = listOfNotNull(
            MemoryContextLayers.layer0(db.identityBody()),
            l1.takeIf { l1Ids.isNotEmpty() },
            l2,
        ).joinToString("\n\n").takeIf { it.isNotBlank() }
        val usedIds = (l1Ids + hits.map { it.id }).distinct()
        message?.let { it to usedIds }
    }
    if (scopedBlock != null) {
        usedMemory = scopedBlock.second
        emit(RunEvent.MemoryUsed(now(), scopedBlock.second))
    }
    // Screens the user sent: this sentence is given in full (the words, screenshot, details), earlier turns are collapsed to one line; everything below uses this rewritten sentence
    val shots = UserScreenTurns(userScreens, zone,
        image = { tools.modelImage(it, null) }, seen = tools::noteUserScreen).also { screens = it }
    user.answerText = shots::asText
    val opening = shots.render(raw)
    val task = opening?.said ?: raw
    taskText = task
    latestWords = ownWords(raw, opening)
    val priorTurns = shots.collapse(rawPrior)
    // The notification-reminder turn has no user words and does not count as "what the user said in earlier turns"
    earlierGoals = priorTurns.filterNot(NoticeTurn::isNotice).map { it.userText }
    // The user's own words from earlier turns also count as said by the user: "remember the address just now" can quote the address from the previous turn
    earlierGoals.forEach { utterances?.addEarlier(UserWords.said(it, tools)) }
    // Tasks dispatched from the foreground: the user said them in the foreground conversation, and those words count the same
    deskWords.forEach { utterances?.addEarlier(UserWords.said(it, tools)) }
    val context = Conversation.context(priorTurns, full = fullHistory)
    // Only "explicit user confirmation last turn + assistant suggestion/question the turn before" may be quoted across turns by memory_save; earlier turns and the assistant's original wording are not collected.
    val confirmation = rawPrior.lastOrNull()
    val proposal = rawPrior.dropLast(1).lastOrNull()
    // This exception is not opened when the conversation has a notification reminder (third-party text): that turn ends with a question, and a user reply of "ok" cannot be grounds for quoting notification content.
    // All stored turns are considered: several turns after a reminder, assistant answers may still be relaying the notification.
    // Nor when this task carries the "from notifications" segment: last turn's suggestion may have been based on that segment, and a user reply of "ok"
    // must not turn its contents into "user-said" memory. What the user explicitly said (present in this turn's original words) can still be saved.
    if (confirmation != null && proposal != null && !NoticeTurn.tainted(rawPrior) && observed == null) {
        utterances?.addPreviousConfirmation(UserWords.said(confirmation.userText, tools), proposal.outcome, proposal.status)
    }
    utterances?.add(UserWords.said(opening?.words ?: raw, tools))
    // Memory block: the P4 scoped block built above (L0+L1+L2); used ids
    // were already emitted. Null = no memory block this run.
    return LoopOpening(task, priorTurns, opening, context, scopedBlock?.first)
}

internal suspend fun AgentLoop.prepareHistory(opening: LoopOpening): LoopHistory {
    val installed = try { installedApps() } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
    val labels = installed.toMap()
    openingMark("apps")
    // Matching apps, knowledge, and skills by text uses the original words (mini-app page-value markers stripped, see PageValues); the model still gets opening.task
    val words = PageValues.plain(opening.task)
    val matched = knowledge?.matchTask(words, Int.MAX_VALUE, installed).orEmpty()
    openingMark("knowledge")
    stages?.prepare(latestWords, installed, matched)
    openingMark("stages")
    // Installed apps possibly referred to in the words: knowledge entries whose package was already given are not repeated
    val candidates = AppCandidates.resolve(words, installed, appKinds,
        covered = matched.flatMap { it.packages }.toSet(),
        otherNames = matched.flatMap { listOf(it.display, it.name) + it.aliases }).also { c ->
        if (c.isNotEmpty()) emit(RunEvent.State(now(), APP_CANDIDATES_STATE, c.joinToString(",") { it.pkg }))
    }
    openingMark("candidates")
    val index = if (skills != null && recommendSkills) GuideRecommender.index(skills, words, effectiveContextTokens) else null
    val start = ctx.start(
        opening.task, priorTurns = opening.context?.let { (it.parts.single() as Part.Text).text }?.let { prior ->
            // Mention it when earlier turns' reads can be looked up (only for turns with recorded runs when history_read is provided)
            if (tools.definitions().any { it.name == HISTORY_READ }) Feedback.format("history_hint", "turns" to prior) else prior
        },
        memory = opening.memoryMessage,
        observed = observed,
        deskNote = deskNote,
        taskSource = taskSourceNote(provenance.origin),
        channel = listOfNotNull(if (knowledge != null) channelLine(matched) else null, AppCandidates.line(candidates)).joinToString("\n").ifEmpty { null },
        knowledge = matched, knowledgeNote = toolsNote(tools.scriptsOffered()), withLinks = flags.deepLinks,
        miniapps = miniapps,
        skillsIndex = index,
        priorTurnsUnbounded = fullHistory,
        // Goal attachments ride the opening words as real images; the Attachment: lines
        // stay in the text either way, so the copied inbox file remains reachable by tools.
        taskImages = opening.screen?.images.orEmpty() + goalImages,
        screens = opening.screen?.details.orEmpty(),
    )
    val history = start.messages.toMutableList()
    openingMark("context")
    // Carried the "from notifications" segment: note it (length only). It counts as given regardless of whether it finally fit
    observed?.let { emit(RunEvent.State(now(), ObservedContext.RUN_STATE, it.length.toString())) }
    start.knowledge.filter { it.trial }.forEach { emit(RunEvent.State(now(), "knowledge_trial_used", it.name)) }
    // Links are given only when open_link is available, and only those actually given to the model are passed through
    if (flags.deepLinks) start.knowledge.forEach { tools.allowLinks(it) }
    return LoopHistory(history, labels)
}

/** The task was not said by the user in conversation on the spot: dispatched via MCP from a computer, automation, or a schedule - say one line; otherwise (in conversation, from a chat channel, subtasks) attach nothing. */
internal fun taskSourceNote(origin: RunOrigin): String? = when (origin) {
    RunOrigin.Mcp -> Feedback["task_source.mcp"]
    RunOrigin.Trigger -> Feedback["task_source.trigger"]
    RunOrigin.Ui, RunOrigin.Channel, RunOrigin.Child -> null
}

/** Add reference material for the foreground app/site to history (deterministically, not by guessing keywords); skills were all listed at the opening and are not added here. Apps with screen maps also get a page-structure section after APP.md. */
internal suspend fun AgentLoop.injectKnowledge(history: MutableList<Message>, e: KnowledgeEntry?, pkg: String?) {
    ctx.knowledge(e, toolsNote(tools.scriptsOffered()), flags.deepLinks)?.let { m ->
        if (flags.deepLinks) tools.allowLinks(e!!)
        history += m
        if (e?.trial == true) emit(RunEvent.State(now(), "knowledge_trial_used", e.name))
    }
    // Try a screen map only once: dedupe first; unwired, already tried, or no map means no more screen/disk reads
    if (pkg == null || screenMaps == null || !ctx.firstScreenMapAttempt(pkg)) return
    val graph = screenMaps.load(pkg)
    if (graph == null || graph.nodes.isEmpty()) return
    val skeleton = tools.interfaces.peek()?.let { s -> RouteAnchors.texts(s).toSet() }
    ScreenMapRender.renderMapFor(graph, skeleton)?.let { map ->
        history += ctx.screenMap(pkg, map)
    }
}

/**
 * This step's runtime state attaches to the end of this step's last message (the not-yet-sent one) and is trimmed/folded together with this step;
 * Sent messages are never changed, and the request prefix only grows step by step. If the last message is an assistant message (never in the normal flow), append a separate one.
 * The web version is read from the version the browser's current tab actually uses.
 */
internal suspend fun AgentLoop.appendRuntimeState(history: MutableList<Message>, place: Place?, labels: Map<String, String>, step: Int, pending: String?) {
    val mode = if (place?.kind == PlaceKind.Site) tools.placeMode() else null
    val state = ctx.runtimeState(place, place?.name?.let(labels::get), mode, step, maxSteps, now(), latestWords,
        listOfNotNull(pending, stages?.hint()).takeIf { it.isNotEmpty() }?.joinToString("\n"))
    val last = history.lastOrNull()
    if (last == null || last.role == Role.Assistant) history += Message(Role.User, listOf(state), Author.Shiina)
    else history[history.lastIndex] = last.copy(parts = last.parts + state)
}

/**
 * What the user typed this time in this sentence: strip the screen description, browser-page description, quoted segment, and attachment lines in turn (see [UserWords.typed]; strip all when several are present),
 * the original words when none are present; empty when only a screen was sent, only a segment quoted, only text selected, or only attachments carried.
 * The sentence given to the model carries fixed English descriptions and steer markers, and runtime state may follow it, so it cannot be used to judge the user's language.
 */
internal fun AgentLoop.ownWords(raw: String, shown: UserScreenTurns.Rendered?): String = UserWords.typed(shown?.words ?: raw, tools)

internal suspend fun AgentLoop.channelLine(matched: List<KnowledgeEntry>): String? {
    val facts = channelFacts ?: return null
    val f = try { facts() } catch (e: CancellationException) { throw e } catch (e: Exception) { return null }
    return ChannelAdvisor.line(matched, tools.skillCatalog, f)
}

/**
 * A steer is an independent real user line; appended only between steps, never rewriting messages already sent to the model.
 * When a steer carries the user's current screen, rewrite it like the opening words: the sentence with its screenshot, followed by the screen details.
 */
internal suspend fun AgentLoop.appendSteers(history: MutableList<Message>, inbox: RunInbox?): Boolean =
    appendSteers(history, inbox?.takeSteers().orEmpty())

internal suspend fun AgentLoop.appendSteers(history: MutableList<Message>, updates: List<RunInbox.UserSteer>): Boolean {
    updates.forEach { update ->
        val shown = screens?.render(update.text)
        val words = ownWords(update.text, shown)
        if (words.isNotBlank()) latestWords = words
        history += Message(Role.User, listOf(Part.Text("$STEER_MARKER\n${shown?.said ?: update.text}")) + shown?.images.orEmpty(), Author.User)
        shown?.details?.forEach { (source, body) -> history += ctx.userScreen(source, body) }
        utterances?.add(UserWords.said(shown?.words ?: update.text, tools))
        emit(RunEvent.State(now(), "steer_received", RunEvent.clip(Redactor.text(update.messageId))))
    }
    return updates.isNotEmpty()
}
