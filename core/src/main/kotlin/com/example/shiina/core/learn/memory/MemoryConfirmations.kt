package com.example.shiina.core.learn.memory

/**
 * Three groups of phrasings in one language: "explicit affirmation", "negation or correction", and "the assistant suggesting or asking". [prepare] first normalises the text to judge (lowercases it, strips Arabic pronunciation marks and the like), then matches.
 * Affirmation is judged at the start of the whole utterance, negation anywhere in it, and suggestion in the assistant's previous reply.
 */
private class Confirmations(
    /** The name of this block (a language code; Indonesian is written id); tests pin down the list. */
    val name: String,
    val prepare: (String) -> String = { it },
    val yes: Regex,
    val no: Regex,
    val proposal: Regex,
)

/**
 * The phrasings, in each language, for "the user explicitly affirmed the assistant's suggestion or question from two turns ago" in cross-turn memory references, judged by [UserUtterances.addPreviousConfirmation].
 * One block per language ([Confirmations]), collecting only unambiguous phrasings; the English block's regexes originally lived in [UserUtterances] and were moved here unchanged.
 * No language detection: a phrasing counts for whichever language it matches; a negation in any language vetoes.
 * Adding a language means adding another block; to drop one, delete its whole block -- that language simply goes back to "not recognised", nothing else is affected.
 */
internal object MemoryConfirmations {
    private val AR_DIACRITICS = Regex("[\\u064B-\\u0652\\u0670\\u0640\\u0653-\\u0655]")

    // English: okay, sure, yes ... / no, not, but ... / suggest, how about, shall I ...
    private val zhEn = Confirmations(
        name = "en",
        yes = Regex("""^(?:ok(?:ay)?|yes|yeah|yep|sure|correct|exactly|agreed|sounds\s+good|go\s+ahead)(?=$|[\s,.!?:;~])""", RegexOption.IGNORE_CASE),
        no = Regex("""\b(?:no|not|don't|do\s+not|stop|cancel|wrong|but)\b""", RegexOption.IGNORE_CASE),
        proposal = Regex("""suggest|recommend|how\s+about|would\s+you\s+like|shall\s+(?:i|we)|you\s+can\s+call|i\s+(?:can|could)|let's|name it|call me|what do you think|how does that sound""", RegexOption.IGNORE_CASE),
    )


    // Korean: yes, okay, please go ahead, of course / no, do not do that, stop, not needed, but / shall I ...?, would you like ...?
    private val ko = Confirmations(
        name = "ko",
        yes = Regex("""^(?:네|예|응|그래요|그래|좋아요|좋습니다|좋아|알겠어요|알겠습니다|부탁드려요|부탁드립니다|부탁해요|오케이|오케|okay|ok|맞아요|맞습니다|그렇게 해 주세요|그렇게 해요|해 주세요|진행해 주세요|진행하세요|동의해요|동의합니다|당연하죠|물론이죠|물론이에요|물론입니다)(?=$|[\s,.!?])"""),
        no = Regex("""아니요|아니에요|아니|아닙니다|하지 마세요|하지 마|하지마|하지 말아요|하지 않아요|하지 않겠어요|하지 않기|그만두|그만둬|그만해|그만 하|취소|틀렸|틀린|잘못|필요 없|필요없|안 필요|지워|지우지|잊어버리|잊어 줘|잊어주세요|싫어|됐어요|됐어|말고|안 해요|안해요|안 할래|안 할게|하지만|그런데|근데|그렇지만|아직은|아직 안"""),
        proposal = Regex("""까요|어떨까|좋겠어요|좋을 것 같|추천|제안|제가|저희가|해 드릴게요|드릴게요|하는 게 좋겠|하시겠어요|원하시나요|원하세요|하고 싶으세요|하실래요|해 볼까요|기억해 두면|저장해 두면"""),
    )

    // Russian: yes, of course, let's, good, agree / no, not needed, stop, forget it, but / I can, do you want, I suggest, is it worth it, how about
    private val ru = Confirmations(
        name = "ru",
        prepare = { it.lowercase() },
        yes = Regex("""^(?:да(?!\s*ну(?![\p{L}]))|конечно|разумеется|безусловно|давай(?:те)?|хорошо|ладно|ок|окей|окэй|согласен|согласна|согласны|точно|верно|всё верно|все верно|именно|годится|подходит|иди|валяй|вперёд|вперед|без проблем)(?=$|[\s,;:!.?…])"""),
        no = Regex("""(?:^|[\s,.;:!?])нет(?![\p{L}])|неа|не надо|не нужно|не стоит|не требуется|отмен|стоп|стой(?:те)?(?![\p{L}])|неверно|неправильно|не так|ошибк|забудь|лучше не|ни в коем случае|(?<!\p{L})но(?!\p{L})|(?<!\p{L})однако(?!\p{L})|да ну|да ладно|пока не|пока нет|ещё не|еще не|не сейчас|вряд ли"""),
        proposal = Regex("""могу|мог бы|может быть|хотите|желаете|предлагаю|предложить|рекомендую|советую|стоит ли|надо ли|как насчёт|как насчет|что если|давайте я|давай я|может,? мне|может,? я|стоит запомнить|стоит сохранить"""),
    )

    // Spanish: yes, okay, of course, agree, perfect / no, but, better not, not yet, forget it / I can, do you want me to, I suggest, what do you think
    private val es = Confirmations(
        name = "es",
        prepare = { it.lowercase() },
        yes = Regex("""^(?:sí(?![\p{L}])|si(?=$|[,.;:!?…])|vale|ok(?:ay)?(?![\p{L}])|claro|por supuesto|desde luego|de acuerdo|está bien|esta bien|está perfecto|está perfecta|perfecto|perfecta|adelante|correcto|exacto|afirmativo|me parece bien|me parece perfecto|me parece buena idea|me parece perfect|buena idea|genial|venga)(?=$|[\s,;:!.?…])"""),
        no = Regex("""(?<!\p{L})no(?![\p{L}])|pero|sin embargo|aunque|no lo hagas|no hace falta|no es necesario|cancela|cancelar|anula|anular|detente|espera|mal(?![\p{L}])|incorrect|erróne|errone|equivocad|olvídalo|olvidalo|olvída(?![\p{L}])|olvida(?![\p{L}])|mejor no|todavía no|todavia no|aún no|aun no|ahora no|de momento no|en absoluto"""),
        proposal = Regex("""puedo|podría|podria|quieres que|te gustaría|te gustaria|qué te parece|que te parece|te sugiero|sugiero|recomiendo|te recomiendo|te propongo|propongo|cómo sería|como seria|sería (?:buena idea|bueno|útil|util)|seria (?:buena idea|bueno|util)|conviene|deberíamos|deberiamos|lo hago|lo guardo|lo recuerdo|lo apunto|te lo guardo|te lo apunto"""),
    )

    // Portuguese: yes, of course, certainly, agree, all right / no, however, better not, forget it, not yet / I can, do you want, how about, what do you think
    private val pt = Confirmations(
        name = "pt",
        prepare = { it.lowercase() },
        yes = Regex("""^(?:sim(?=$|[,.;:!?…])|claro|com certeza|de acordo|sem problema|sem problemas|tá bom|ta bom|está bom|esta bom|está bem|esta bem|tudo certo|correto|exato|exacto|perfeito|pode fazer|pode guardar|pode salvar|pode anotar|tranquilo|ok(?:ay)?(?![\p{L}]))(?=$|[\s,;:!.?…])"""),
        no = Regex("""não|mas (?:mais tarde|ainda não|não|por enquanto|depois|calma)|porém|porem|contudo|todavia|não precisa|não é preciso|não é necessário|cancela|cancelar|anula|anular|pare(?![\p{L}])|espere|espera|errad|incorret|esquece|esqueça|esqueca|melhor não|melhor nao|ainda não|agora não|de jeito nenhum|de forma alguma|jamais"""),
        proposal = Regex("""posso|quer que|gostaria|gostarias|sugiro|recomendo|te sugiro|te recomendo|te proponho|proponho|que tal|o que acha|o que você acha|o que você acharia|seria (?:bom|boa|uma boa|útil|util)|convém|conviém|aconselho|eu faço|eu lembro|eu guardo|eu anoto|vou lembrar|vou guardar|vou anotar"""),
    )

    // Turkish: yes, of course, okay, fine, certainly / no, but, don't do it, not needed, forget it / shall I ...?, would that work?, would you like, I recommend
    private val tr = Confirmations(
        name = "tr",
        prepare = { it.lowercase().replace("\u0307", "") },
        yes = Regex("""^(?:evet|tabii(?: ki)?|tabi(?: ki)?|tamam|olur(?!\s*(?:mu|mı)(?![\p{L}]))(?![\p{L}])|elbette|kesinlikle|kesin(?![\p{L}])|doğru|dogru|aynen|peki|haklısın|haklısınız|memnuniyetle)(?=$|[\s,;:!.?…])"""),
        no = Regex("""(?<!\p{L})hayır(?!\p{L})|(?<!\p{L})hayir(?!\p{L})|(?<!\p{L})ama(?!\p{L})|(?<!\p{L})fakat(?!\p{L})|(?<!\p{L})ancak(?!\p{L})|(?<!\p{L})lakin(?!\p{L})|(?<!\p{L})yapma(?!\p{L})|(?<!\p{L})yapmayın(?!\p{L})|(?<!\p{L})yapmayin(?!\p{L})|(?<!\p{L})iptal(?!\p{L})|(?<!\p{L})yanlış(?!\p{L})|(?<!\p{L})yanlis(?!\p{L})|gerek yok|gerekmez|gerekmiyor|unut|olmaz|olmasın|olmasin|sakın|sakin|(?<!\p{L})dur(?!\p{L})|henüz değil|henuz degil|şimdilik değil|simdilik degil|(?<!\p{L})bekle(?!\p{L})|(?<!\p{L})bırak(?!\p{L})"""),
        proposal = Regex("""(?:yım|yim|ım|im|ayım|eyim|layım|leyim)\s+(?:mı|mi)|olur mu|ister misin|ister misiniz|ister mi(?![\p{L}])|öneririm|öneriyorum|tavsiye ederim|ne dersin|ne dersiniz|nasıl olur|güzel olur|iyi olur|faydalı olur|abilirim|abilir miyim|abilir miyiz|hatırlayayım mı|kaydedeyim mi|not alayım mı|ekleyeyim mi|alayım mı"""),
    )

    // Arabic: yes, of course, fine, agree, sure, no problem / no, do not, no need, cancel, stop, wrong, but, forget it / is it ...?, I suggest, I can, what do you think
    private val ar = Confirmations(
        name = "ar",
        prepare = { AR_DIACRITICS.replace(it, "") },
        yes = Regex("""^(?:نعم|بلى|[أإآٱا]جل|حسنا|طيب|تمام|موافق|[أإآٱا]وافق|بالت[أإآٱا]كيد|[أإآٱا]كيد|ماشي|تفضل|حاضر|بكل سرور|لا مشكلة|ولا يهمك)(?=$|[\s،,.!؟?…])"""),
        no = Regex("""(?:^|[\s،,.!؟?])[وف]?لا(?![\p{L}]|\s*(?:مشكلة|بأس|باس|تقلق|خلاف))|(?<!\p{L})لن(?!\p{L})|(?<!\p{L})بدون(?!\p{L})|(?<!\p{L})بلا(?!\p{L})|لا داعي|لا حاجة|لا تقم|لا تفعل|[أإآٱا]لغاء|توقف|خط[أإآٱا]|غير صحيح|غير صحيحة|ليس صحيح|لكن|ولكن|انس(?:[أإآٱا]|ى|ي|اه|ها|ه)?(?![\p{L}])|ليس [أإآٱا]لآن|ليس الان|[أإآٱا]لآن لا|الان لا|لم لا"""),
        proposal = Regex("""[وف]?هل(?![\p{L}])|[أإآٱا]قترح|اقتراح|[أإآٱا]رى [أإآٱا]ن|[أإآٱا]رى من|من ال[أإآٱا]فضل|يفضل|[أإآٱا]نصح|يمكنني|[أإآٱا]ستطيع|استطيع|ب[أإآٱا]مكاني|بامكاني|ما ر[أإآٱا]يك|ماذا عن|كيف لو|[أإآٱا]ذا [أإآٱا]ردت|في ر[أإآٱا]يي|من الجيد|من المفيد"""),
    )

    // Persian: yes, of course, okay, fine, right / no, don't, don't remember it, cancel, but, forget it / I can, do you want, I suggest, shall I ...?
    private val fa = Confirmations(
        name = "fa",
        prepare = { it.replace('\u200C', ' ') },
        yes = Regex("""^(?:بله|آره|اره|باشه|حتما|حتماً|خوبه|درسته|درست است|قبول|قبول کردم|اوکی|اوکیه|لطفا|ادامه بده|مشکلی نیست|بی مشکل)(?=$|[\s،,.!؟?…])"""),
        no = Regex("""(?<!\p{L})نه(?!\p{L})|نکن(?:ید|م|ید لطفا)?|یادت(?:ون)? نباش(?:ه|د)|(?<!\p{L})لغو(?!\p{L})|(?<!\p{L})توقف(?!\p{L})|(?<!\p{L})غلط(?!\p{L})|(?<!\p{L})اشتباه(?!\p{L})|درست نیست|(?<!\p{L})اما(?!\p{L})|(?<!\p{L})ولی(?!\p{L})|فراموش(?:ش)? کن|لازم نیست|نیازی نیست|هنوز نه|(?<!\p{L})الان(?!\p{L}) نه|(?<!\p{L})الآن(?!\p{L}) نه|بهتره نه"""),
        proposal = Regex("""می\s*تونم|می\s*توانم|بتوانم|می\s*خوای|می\s*خواهی|پیشنهاد|نظرت\s+(?:چیه|چطور)|بهتره|بهتر است|(?<!\p{L})آیا(?!\p{L})|بسپارم|ذخیره\s+کنم|یادت\s+باشه\s*\?|می\s*تونی یادت|می\s*تونید یادت"""),
    )

    // Vietnamese: yes, of course, fine, right, agree, okay / no, not yet, don't, that's enough, but, forget it / can I ..., would you like, ...?, right?
    private val vi = Confirmations(
        name = "vi",
        prepare = { it.lowercase() },
        yes = Regex("""^(?:vâng|dạ|được(?!\s*(?:không|chưa|gì|bao giờ|đâu))(?![\p{L}])|đúng rồi|đúng vậy|đúng(?![\p{L}])|đồng ý|yes(?![\p{L}])|ừ|ừm|hoàn toàn đồng ý|tất nhiên|chắc chắn rồi|chắc chắn|ổn|không vấn đề gì|không sao|hay đấy|hay quá|tốt đấy|quá tốt|đúng cái rồi|cứ làm đi|làm đi|được rồi)(?=$|[\s,;:!.?…])"""),
        no = Regex("""không(?!\s+(?:vấn đề|sao|có gì|có vấn đề|ngại))(?![\p{L}])|chưa|đừng|chớ|^thôi(?=$|[\s,.!?])|hủy|huỷ|dừng|sai(?![\p{L}])|nhưng|tuy nhiên|thế nhưng|quên đi|thôi khỏi|để sau|bỏ đi|chưa muốn"""),
        proposal = Regex("""có thể|có muốn|có nên|đề xuất|gợi ý|nên nhớ|nên lưu|nên ghi|không\s*(?:[?.]|$)|nh(?:é|è|nha|nhỉ)\s*(?:[?]|$)|chứ\s*(?:[?]|$)|được không|hay không|bạn nghĩ|bạn thấy|mình lưu|mình nhớ|mình ghi|tôi lưu|tôi nhớ|tôi ghi"""),
    )

    // Indonesian: yes, sure, please go ahead, of course, agree, right / no, don't, not yet, but, cancel, wrong / shall I ...?, would you like, I can, perhaps, how about
    private val id = Confirmations(
        name = "id",
        prepare = { it.lowercase() },
        yes = Regex("""^(?:iya|ya(?=$|[,.;:!?…])|boleh(?=$|[,.;:!?…])|silakan|silahkan|monggo|ok(?:ay)?(?![\p{L}])|oke(?![\p{L}])|tentu|setuju|sepakat|pasti|benar|betul|sudah benar|sip|mantap|yoi|lanjut|lanjutkan)(?=$|[\s,;:!.?…])"""),
        no = Regex("""tidak|nggak|gak(?![\p{L}])|bukan|jangan|belum|tak perlu|tapi|namun|tetapi|batal|batalkan|berhenti|stop|salah|keliru|lupakan|nanti saja|kecuali"""),
        proposal = Regex("""apakah|maukah|inginkah|mau\s+(?:saya|aku|kami)|saya bisa|saya dapat|sarankan|saran saya|sebaiknya|baiknya|mungkin baiknya|mungkin lebih baik|bagaimana kalau|gimana kalau|bagaimana jika|gimana jika|boleh saya|boleh aku|akan saya|saya akan|saya usulkan|usul saya"""),
    )

    private val blocks = listOf(zhEn, ko, ru, es, pt, tr, ar, fa, vi, id)

    /** The question marks of the various scripts: if the assistant's reply contains one, it counts as a question. */
    private const val QUESTIONS = "?؟"

    /** Whether this text starts with an explicit affirmation. */
    fun confirms(text: String): Boolean = blocks.any { it.yes.containsMatchIn(it.prepare(text)) }

    /** Whether this text contains a negation, a correction, or a "not yet". */
    fun negates(text: String): Boolean = blocks.any { it.no.containsMatchIn(it.prepare(text)) }

    /** Whether the assistant's previous reply was a suggestion or a question: it contains a question mark, or a suggestion/question phrasing in some language. */
    fun isProposal(text: String): Boolean =
        text.any { it in QUESTIONS } || blocks.any { it.proposal.containsMatchIn(it.prepare(text)) }

    /** Which blocks there are (language codes); tests pin down the list. */
    internal val languages: List<String> get() = blocks.map { it.name }
}
