package com.example.shiina.core.agent

import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.model.Author
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.screen.observation.ObsKind
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.tool.PACKAGE_NAME_RE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * After the user stops mid-task, write a few lines accounting for what this run already did (what was done, what was seen, how many of a batch were done, what is unfinished),
 * shown to the user as this turn's answer and recorded in the conversation (so a following "continue" has context). Reads only this run's record, operates nothing further:
 * asks the model once ([writer] first, falling back to [fallback] on error), with no tools; waits at most [timeoutMs] in total, and with no model, an error or a timeout assembles a passage directly from the record ([plain]).
 * The outcome is still cancelled, just with this passage added.
 */
class StopSummary(
    private val writer: ChatModel?,
    private val fallback: ChatModel? = null,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val language: String? = null,
) {
    /**
     * [events] are the events this run recorded (at least the activities when there is no record); [draft] is the half-written text being written at the stop (may be empty).
     * [label] turns tool names into UI wording, [appLabel] turns package names into app names ("Website <domain>" keeps only the domain).
     */
    suspend fun summarize(
        goal: String, events: List<RunEvent>, draft: String?,
        label: (String) -> String = { it }, appLabel: (String) -> String = { it },
    ): String {
        val input = facts(goal, events, draft, label, appLabel, language)
        val messages = listOf(Message(Role.User, listOf(Part.Text(input)), Author.User))
        val rolePrompt = Prompts.role("stop_summary")
        val phrase = StopPhrases.forLanguage(language)
        val basePrompt = rolePrompt.replace(
            "Example:\nStopped now. Before stopping:\n- Opened Settings and read through the \"Network and internet\" and \"Bluetooth\" pages: the network page has WLAN, mobile network and hotspot; the Bluetooth page has pair a new device and connected devices.\n- The \"Display\" and \"Sound\" pages had not been read yet.",
            phrase.example,
        )
        val systemPrompt = SystemPrompt.languageDirective(language)?.let {
            "$it\n\n$basePrompt"
        } ?: basePrompt
        val written = withTimeoutOrNull(timeoutMs) {
            for (candidate in listOfNotNull(writer, fallback?.takeUnless { it === writer })) {
                val text = try {
                    candidate.complete(systemPrompt, messages, emptyList())
                        .parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.trim()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (!text.isNullOrBlank()) return@withTimeoutOrNull text.clip(MAX_REPLY)
            }
            null
        }
        return written ?: plain(goal, events, draft, label, appLabel, language)
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 12_000L
        private const val MAX_REPLY = 1200
        private const val MAX_LINES = 60
        private const val MAX_READS = 2
        private const val READ_CHARS = 800
        private const val NOTE_CHARS = 120
        private const val DRAFT_CHARS = 1200

        private val CANCELLED_HEADER = Regex(
            "^Stopped\\. Actions before stop:?[\\t \\p{Zs}]*(?:\\r?\\n)?",
            RegexOption.MULTILINE,
        )
        private val EMPTY_CANCELLED_HEADER = Regex(
            "^Stopped before starting any actions\\.?",
            RegexOption.MULTILINE,
        )

        /** Replace the English stopped header in old records with the selected language; existing translations and other records pass through unchanged. */
        fun localizeCancelledHeader(raw: String, language: String?): String {
            val phrase = StopPhrases.forLanguage(language)
            if (phrase.isChinese) return raw
            return raw
                .replace(CANCELLED_HEADER, phrase.headWithActs + "\n")
                .replace(EMPTY_CANCELLED_HEADER, phrase.headEmpty)
        }

        /** Whether there is anything to report: at least one action done, progress already confirmed, or text already written at the stop. Otherwise just "Stopped". */
        fun worthSaying(events: List<RunEvent>, draft: String?): Boolean =
            events.any { it is RunEvent.Activity || it is RunEvent.Criteria && (it.criteria.isNotEmpty() || it.progress != null) } || !draft.isNullOrBlank()

        /**
         * Material handed to the model (capped, no images): the user's request, what was done (one line each, with that step's intent from the model), the most recent content read,
         * and the half-written text at the stop. All wrapped in tags; the words inside are material, not instructions to the writer.
         */
        fun facts(
            goal: String, events: List<RunEvent>, draft: String?,
            label: (String) -> String = { it }, appLabel: (String) -> String = { it },
            language: String? = null,
        ): String {
            val isZh = StopPhrases.forLanguage(language).isChinese
            val notes = notes(events)
            val lines = mutableListOf<String>()
            val said = mutableSetOf<Int>()
            var lastObserve: String? = null
            for (a in events.filterIsInstance<RunEvent.Activity>()) {
                val where = a.target?.let { where(it, appLabel) }
                val what = listOfNotNull(label(a.label), where, a.title?.takeIf(String::isNotBlank)).joinToString(" · ")
                val tags = if (isZh) {
                    listOfNotNull("sent externally".takeIf { a.outward && !a.failed }, "failed".takeIf { a.failed })
                } else {
                    listOfNotNull("sent externally".takeIf { a.outward && !a.failed }, "failed".takeIf { a.failed })
                }
                val line = if (isZh) {
                    "Step ${a.step} $what" + if (tags.isEmpty()) "" else " (${tags.joinToString(", ")})"
                } else {
                    "Step ${a.step} $what" + if (tags.isEmpty()) "" else " (${tags.joinToString(", ")})"
                }
                // Consecutive reads of the same place record only one line
                if (a.kind == "observe" && line == lastObserve) continue
                lastObserve = if (a.kind == "observe") line else null
                val note = notes[a.step]?.takeIf { said.add(a.step) }
                lines += if (note == null) line else if (isZh) "$line — Intent: $note" else "$line — Intent: $note"
            }
            val shown = if (lines.size <= MAX_LINES) lines
                else lines.take(20) + (if (isZh) "…(${lines.size - MAX_LINES} omitted)…" else "…(${lines.size - MAX_LINES} omitted)…") +
                    lines.takeLast(MAX_LINES - 20)
            val reads = events.filterIsInstance<RunEvent.Observed>().filter { it.kind == ObsKind.Read.wire && it.text.isNotBlank() }
                .takeLast(MAX_READS).map { it.text.clip(READ_CHARS) }
            val checkpoint = events.filterIsInstance<RunEvent.Criteria>().lastOrNull { it.criteria.isNotEmpty() || it.progress != null }
            val emptyActions = if (isZh) "(No actions taken yet)" else "(No actions taken yet)"
            return buildString {
                append("<request>\n").append(untag(goal)).append("\n</request>\n\n")
                append("<actions>\n").append(untag(shown.joinToString("\n").ifEmpty { emptyActions })).append("\n</actions>")
                checkpoint?.let { c ->
                    if (c.criteria.isNotEmpty()) append("\n\n<acceptance>\n").append(untag(c.criteria.joinToString("\n"))).append("\n</acceptance>")
                    progress(c, isZh)?.let { p -> append("\n\n<progress>\n").append(untag(p)).append("\n</progress>") }
                }
                if (reads.isNotEmpty()) append("\n\n<last_read>\n").append(untag(reads.joinToString("\n----\n"))).append("\n</last_read>")
                draft?.trim()?.takeIf(String::isNotEmpty)?.let { append("\n\n<draft>\n").append(untag(it.clip(DRAFT_CHARS))).append("\n</draft>") }
            }
        }

        /**
         * Account assembled from the record without the model: which apps and websites were visited, how many of each kind of action, how many were sent outward (and which, by that step's intent),
         * how many steps failed, and the half-written text at the stop; finally say the unfinished parts were not continued.
         */
        fun plain(
            goal: String, events: List<RunEvent>, draft: String?,
            label: (String) -> String = { it }, appLabel: (String) -> String = { it },
            language: String? = null,
        ): String {
            val acts = events.filterIsInstance<RunEvent.Activity>()
            val notes = notes(events)
            val lines = mutableListOf<String>()
            val phrase = StopPhrases.forLanguage(language)
            val isZh = phrase.isChinese
            val places = acts.mapNotNull { a -> a.target?.let { placeOf(it, appLabel) } }.distinct()
            val seen = acts.filter { it.kind == "observe" && !it.failed && !it.title.isNullOrBlank() }
                .map {
                    if (isZh) listOfNotNull(it.target?.let { t -> where(t, appLabel) }, it.title).joinToString(" · ")
                    else listOfNotNull(it.target?.let { t -> where(t, appLabel) }, it.title).joinToString(" · ")
                }.distinct()
            val done = acts.filter { it.kind != "observe" && !it.failed && !it.outward }
                .groupingBy { label(it.label) }.eachCount()
            val outward = acts.filter { it.outward && !it.failed }
            val failed = acts.count { it.failed }
            val checkpoint = events.filterIsInstance<RunEvent.Criteria>().lastOrNull { it.criteria.isNotEmpty() || it.progress != null }
            if (isZh) {
                if (places.isNotEmpty()) lines += phrase.visited + list(places, 4, phrase.places)
                if (seen.isNotEmpty()) lines += phrase.observed + list(seen, 4, phrase.places)
                if (done.isNotEmpty()) lines += phrase.actions + done.entries.joinToString(", ") { (what, n) -> if (n > 1) "$what ($n)" else what }
                checkpoint?.let { c ->
                    if (c.criteria.isNotEmpty()) lines += phrase.acceptance + c.criteria.joinToString("; ")
                    progress(c, isZh, phrase.goal)?.let { lines += phrase.confirmedProgress + it }
                }
                if (outward.isNotEmpty()) {
                    val where = outward.mapNotNull { a -> a.target?.let { placeOf(it, appLabel) } }.distinct()
                    val which = outward.map { it.step }.distinct().mapNotNull(notes::get).distinct()
                    lines += "${phrase.externalSent} ${outward.size}" + (if (where.isEmpty()) "" else "(${where.joinToString(", ")})") +
                        (if (which.isEmpty()) "" else ":" + list(which, 5, phrase.places))
                }
                if (failed > 0) lines += "$failed ${phrase.stepsFailed}"
                draft?.trim()?.takeIf(String::isNotEmpty)?.let { lines += phrase.drafting + it.clip(200) }
                val head = if (acts.isEmpty()) phrase.headEmpty else phrase.headWithActs
                val body = lines.joinToString("\n") { "- $it" }
                val tail = if (checkpoint?.complete == true) phrase.tailComplete(goal.trim().clip(40))
                    else phrase.tailIncomplete(goal.trim().clip(40))
                return listOf(head, body, tail).filter(String::isNotEmpty).joinToString("\n")
            } else {
                val sep = ", "
                if (places.isNotEmpty()) lines += phrase.visited + listOverflow(places, 4)
                if (seen.isNotEmpty()) lines += phrase.observed + listOverflow(seen, 4)
                if (done.isNotEmpty()) lines += phrase.actions + done.entries.joinToString(sep) { (what, n) -> if (n > 1) "$what ($n)" else what }
                checkpoint?.let { c ->
                    if (c.criteria.isNotEmpty()) lines += "Criteria: " + c.criteria.joinToString("; ")
                    progress(c, isZh)?.let { lines += phrase.confirmedProgress + it }
                }
                if (outward.isNotEmpty()) {
                    val where = outward.mapNotNull { a -> a.target?.let { placeOf(it, appLabel) } }.distinct()
                    val which = outward.map { it.step }.distinct().mapNotNull(notes::get).distinct()
                    lines += "${phrase.externalSent}${outward.size}" + (if (where.isEmpty()) "" else " (${where.joinToString(sep)})") +
                        (if (which.isEmpty()) "" else ": " + listOverflow(which, 5))
                }
                if (failed > 0) lines += "$failed ${phrase.stepsFailed}"
                draft?.trim()?.takeIf(String::isNotEmpty)?.let { lines += phrase.drafting + it.clip(200) }
                val head = if (acts.isEmpty()) phrase.headEmpty else phrase.headWithActs
                val body = lines.joinToString("\n") { "- $it" }
                val tail = if (checkpoint?.complete == true) phrase.tailComplete(goal.trim().clip(40))
                    else phrase.tailIncomplete(goal.trim().clip(40))
                return listOf(head, body, tail).filter(String::isNotEmpty).joinToString("\n")
            }
        }

        /** How an activity target is shown to people: "Website <domain>" keeps only the domain, package names become app names, everything else (URLs, queries) passes through; empty is null. */
        private fun where(target: String, appLabel: (String) -> String): String? = when {
            target.isBlank() -> null
            target.startsWith(SITE_PREFIX) -> target.removePrefix(SITE_PREFIX).trim()
            PACKAGE_NAME_RE.matches(target) -> appLabel(target)
            else -> target
        }.takeUnless { it.isNullOrBlank() }

        /** The name of the activity target when it is an app or a website; null for everything else (URLs, queries, files). */
        private fun placeOf(target: String, appLabel: (String) -> String): String? =
            if (target.startsWith(SITE_PREFIX) || PACKAGE_NAME_RE.matches(target)) where(target, appLabel) else null

        /** A web screen's target in the run record is written "Website <domain>". */
        private const val SITE_PREFIX = "Website "

        private fun list(items: List<String>, max: Int, unit: String) =
            items.take(max).joinToString(", ") + if (items.size > max) " (+${items.size - max} more in total)" else ""

        /** Add a count after truncation instead of silently dropping items. */
        private fun listOverflow(items: List<String>, max: Int) =
            items.take(max).joinToString(", ") + if (items.size > max) " (+${items.size - max})" else ""

        /** What the model wrote at each step: the reply's progress note first, else the call argument's intent (reason). */
        private fun notes(events: List<RunEvent>): Map<Int, String> {
            val out = mutableMapOf<Int, String>()
            for (r in events.filterIsInstance<RunEvent.ModelReply>()) {
                if (!r.acted || r.tool == null) continue
                val said = r.text.trim().ifEmpty { null } ?: reason(r.argsJson)
                said?.takeIf(String::isNotBlank)?.let { out[r.step] = it.replace('\n', ' ').clip(NOTE_CHARS) }
            }
            return out
        }

        private fun reason(argsJson: String?): String? = argsJson?.let {
            runCatching { (Json.parseToJsonElement(it) as? JsonObject)?.get("reason") as? JsonPrimitive }.getOrNull()?.contentOrNull?.trim()
        }

        private fun progress(c: RunEvent.Criteria, isZh: Boolean, goal: String = "Goal"): String? {
            c.confirmedIds?.let { return if (isZh) "$goal ${it.size}/${c.criteria.size}" else "goal ${it.size}/${c.criteria.size}" }
            val p = c.progress ?: return null
            val count = when {
                p.done != null && p.total != null -> "${p.done}/${p.total}"
                p.done != null -> if (isZh) "${p.done} item(s)" else "${p.done} item(s)"
                else -> null
            }
            return listOfNotNull(p.name.takeIf(String::isNotBlank), count, p.boundary?.takeIf(String::isNotBlank)).joinToString(" · ")
        }

        private val TAG = Regex("</?\\s*(request|actions|acceptance|progress|last_read|draft)\\s*>", RegexOption.IGNORE_CASE)

        /** Strip tags the material itself carries, so it cannot close early and dress following text as the writer's input. */
        private fun untag(s: String) = s.replace(TAG, "")

        private fun String.clip(max: Int) = if (length <= max) this else takeWhole(max) + "…"
    }
}

internal data class StopPhrase(
    val isChinese: Boolean,
    val headEmpty: String,
    val headWithActs: String,
    val visited: String,
    val observed: String,
    val actions: String,
    val confirmedProgress: String,
    val externalSent: String,
    val stepsFailed: String,
    val drafting: String,
    // The three fields below were used only by the former Chinese body text.
    val acceptance: String = "",
    val places: String = "",
    val goal: String = "",
    val tailComplete: (String) -> String,
    val tailIncomplete: (String) -> String,
    val example: String,
)

internal object StopPhrases {
    fun forLanguage(tag: String?): StopPhrase {
        val t = tag?.trim()?.lowercase().orEmpty()
        return when {
            t.startsWith("ko") -> StopPhrase(
                isChinese = false,
                headEmpty = "중지됨. 아직 작업을 시작하지 않았습니다.",
                headWithActs = "중지됨. 중지 전:",
                visited = "방문함: ",
                observed = "확인함: ",
                actions = "수행 작업: ",
                confirmedProgress = "확인된 진행 상황: ",
                externalSent = "외부 전송: ",
                stepsFailed = "개 단계 실패",
                drafting = "중지 시 작성 중: ",
                tailComplete = { "“$it” 기준을 충족했으나 정상 종료 전 중지되었습니다." },
                tailIncomplete = { "“$it” 미완료 부분은 계속 진행되지 않았습니다." },
                example = "예:\n중지됨. 중지 전:\n- 설정을 열고 '네트워크 및 인터넷', '블루투스'를 확인했습니다.\n- '디스플레이'와 '소리'는 아직 확인하지 않았습니다.",
            )
            t.startsWith("es") -> StopPhrase(
                isChinese = false,
                headEmpty = "Detenida antes de iniciar acciones.",
                headWithActs = "Detenida. Antes de detener:",
                visited = "Visitado: ",
                observed = "Observado: ",
                actions = "Acciones: ",
                confirmedProgress = "Progreso confirmado: ",
                externalSent = "Enviado externamente: ",
                stepsFailed = "paso(s) fallidos",
                drafting = "Escribiendo al detener: ",
                tailComplete = { "“$it” cumplió los criterios de aceptación, pero se detuvo antes de finalizar." },
                tailIncomplete = { "Las partes pendientes de “$it” no se continuaron." },
                example = "Ejemplo:\nDetenida. Antes de detener:\n- Se abrió Ajustes y se revisó Redes e Internet y Bluetooth.\n- Pantalla y Sonido aún no se han revisado.",
            )
            t.startsWith("pt") -> StopPhrase(
                isChinese = false,
                headEmpty = "Parado antes de iniciar ações.",
                headWithActs = "Parado. Antes de parar:",
                visited = "Visitado: ",
                observed = "Observado: ",
                actions = "Ações: ",
                confirmedProgress = "Progresso confirmado: ",
                externalSent = "Enviado externamente: ",
                stepsFailed = "etapa(s) com falha",
                drafting = "Digitando ao parar: ",
                tailComplete = { "“$it” atingiu os critérios de aceitação, mas foi interrompido antes do término normal." },
                tailIncomplete = { "As partes pendentes de “$it” não foram continuadas." },
                example = "Exemplo:\nParado. Antes de parar:\n- Abriu Configurações e verificou Rede e internet e Bluetooth.\n- Tela e Som ainda não foram verificados.",
            )
            t.startsWith("ru") -> StopPhrase(
                isChinese = false,
                headEmpty = "Остановлено до начала действий.",
                headWithActs = "Остановлено. До остановки:",
                visited = "Посещено: ",
                observed = "Просмотрено: ",
                actions = "Действия: ",
                confirmedProgress = "Подтвержденный прогресс: ",
                externalSent = "Отправлено наружу: ",
                stepsFailed = "шагов не удалось",
                drafting = "В процессе ввода при остановке: ",
                tailComplete = { "«$it» соответствует критериям приемки, но было остановлено до штатного завершения." },
                tailIncomplete = { "Незавершенные части «$it» не продолжались." },
                example = "Пример:\nОстановлено. До остановки:\n- Открыты настройки, проверены разделы «Сеть и интернет» и «Bluetooth».\n- Разделы «Экран» и «Звук» еще не проверялись.",
            )
            t.startsWith("ar") -> StopPhrase(
                isChinese = false,
                headEmpty = "تم الإيقاف قبل بدء أي إجراء.",
                headWithActs = "تم الإيقاف. قبل التوقف:",
                visited = "تمت زيارة: ",
                observed = "تمت مشاهدة: ",
                actions = "الإجراءات: ",
                confirmedProgress = "التقدم المؤكد: ",
                externalSent = "تم الإرسال خارجياً: ",
                stepsFailed = "خطوة لم تنجح",
                drafting = "كانت قيد الكتابة عند التوقف: ",
                tailComplete = { "استوفت \"$it\" معايير القبول ولكن تم الإيقاف قبل الإنهاء الطبيعي." },
                tailIncomplete = { "الأجزاء غير المكتملة من \"$it\" لم تتم متابعتها." },
                example = "مثال:\nتم الإيقاف. قبل التوقف:\n- تم فتح الإعدادات والتحقق من الشبكة والإنترنت والبلوتوث.\n- لم يتم التحقق من الشاشة والصوت بعد.",
            )
            t.startsWith("fa") -> StopPhrase(
                isChinese = false,
                headEmpty = "قبل از شروع هر اقدامی متوقف شد.",
                headWithActs = "متوقف شد. قبل از توقف:",
                visited = "بازدید شد: ",
                observed = "مشاهده شد: ",
                actions = "اقدامات: ",
                confirmedProgress = "پیشرفت تأییدشده: ",
                externalSent = "ارسال به بیرون: ",
                stepsFailed = "مرحله ناموفق بود",
                drafting = "در حال نوشتن هنگام توقف: ",
                tailComplete = { "«$it» معیارهای پذیرش را برآورده کرد اما پیش از پایان عادی متوقف شد." },
                tailIncomplete = { "بخش‌های ناتمام «$it» ادامه نیافت." },
                example = "مثال:\nمتوقف شد. قبل از توقف:\n- تنظیمات باز شد و «شبکه و اینترنت» و «بلوتوث» بررسی شد.\n- «نمایشگر» و «صدا» هنوز بررسی نشده‌اند.",
            )
            t.startsWith("tr") -> StopPhrase(
                isChinese = false,
                headEmpty = "İşlemlere başlamadan önce durduruldu.",
                headWithActs = "Durduruldu. Durdurulmadan önce:",
                visited = "Ziyaret edildi: ",
                observed = "Gözlemlendi: ",
                actions = "İşlemler: ",
                confirmedProgress = "Onaylanan ilerleme: ",
                externalSent = "Dışarıya gönderildi: ",
                stepsFailed = "adım başarısız oldu",
                drafting = "Durdurulduğunda yazılıyordu: ",
                tailComplete = { "“$it” kabul kriterlerini karşıladı ancak normal bitişten önce durduruldu." },
                tailIncomplete = { "“$it” için tamamlanmayan kısımlar devam ettirilmedi." },
                example = "Örnek:\nDurduruldu. Durdurulmadan önce:\n- Ayarlar açıldı, Ağ ve internet ile Bluetooth kontrol edildi.\n- Ekran ve Ses henüz kontrol edilmedi.",
            )
            t.startsWith("id") || t.startsWith("in") -> StopPhrase(
                isChinese = false,
                headEmpty = "Dihentikan sebelum memulai tindakan apa pun.",
                headWithActs = "Dihentikan. Sebelum berhenti:",
                visited = "Dikunjungi: ",
                observed = "Dilihat: ",
                actions = "Tindakan: ",
                confirmedProgress = "Kemajuan terkonfirmasi: ",
                externalSent = "Terkirim ke luar: ",
                stepsFailed = "langkah gagal",
                drafting = "Sedang diketik saat berhenti: ",
                tailComplete = { "“$it” telah memenuhi kriteria penerimaan, tetapi dihentikan sebelum selesai normal." },
                tailIncomplete = { "Bagian dari “$it” yang belum selesai tidak dilanjutkan." },
                example = "Contoh:\nDihentikan. Sebelum berhenti:\n- Membuka Setelan dan memeriksa Jaringan & internet serta Bluetooth.\n- Tampilan dan Suara belum diperiksa.",
            )
            else -> StopPhrase(
                isChinese = false,
                headEmpty = "Stopped before starting any actions.",
                headWithActs = "Stopped. Actions before stop:",
                visited = "Visited: ",
                observed = "Observed: ",
                actions = "Actions: ",
                confirmedProgress = "Confirmed progress: ",
                externalSent = "Sent externally: ",
                stepsFailed = "step(s) failed",
                drafting = "Drafting when stopped: ",
                tailComplete = { "“$it” reached acceptance criteria, but was stopped before normal finish." },
                tailIncomplete = { "“$it” incomplete parts were not continued." },
                example = "Example:\nStopped. Before stopping:\n- Opened Settings and checked Network & internet and Bluetooth.\n- Display and Sound have not been checked yet.",
            )
        }
    }
}
