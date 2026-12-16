package com.example.shiina.core.safety.gate

import com.example.shiina.core.cap.root.ROOT_CONFIRM_APP
import com.example.shiina.core.model.takeWhole

/**
 * 确认卡片和通知上的文字(纯文本规则)。字段都是模型写的:只当纯文本用(不解析任何标记);
 * 换行、行分隔符压成空格,去掉控制字符、零宽字符和文字方向控制符;
 * 字段里的「·」和冒号换成别的符号,拼不出假的「· 金额:」一类字段。
 *
 * 措辞走宿主的字符串资源,这里用固定英文说明交给宿主的通知通道(和 ResultDelivery 同一做法);
 * 宿主的通知/卡片照此拼装,不自己拼模型字段。P31 (core; Mika's ConfirmationCopy 纯子集).
 */
object ConfirmationCopy {
    /** 收起时那一行里内容显示的字数。 */
    const val CONTENT_MAX = 60
    /** 展开的卡片和通知里内容最多显示的字数(和申报时的上限一致)。 */
    const val DETAIL_MAX = 200
    /** 确认卡片上的说明:只有申报里写明的操作要你同意,每次只同意这一次。 */
    const val NOTE = "Only the action shown here is approved, once."

    fun actionLabel(action: IrrevAction): String = when (action) {
        IrrevAction.send -> "Send"
        IrrevAction.pay -> "Pay"
        IrrevAction.delete -> "Delete"
        IrrevAction.order -> "Order"
        IrrevAction.submit -> "Submit"
        IrrevAction.other -> "Action"
    }

    /** root 命令不在哪个 App 里:卡片标题说是 root 命令,「在哪里」说整部手机,命令整条显示(会改动东西的才问)。 */
    private fun root(r: ConfirmationRequest) = r.app == ROOT_CONFIRM_APP

    fun title(r: ConfirmationRequest): String =
        if (root(r)) "Confirm root command" else "Confirm ${actionLabel(r.action)}"

    /** 收起的一行:「在 <App 名> · 对象:<对谁> · 内容:<前 60 字> · 金额:<多少>」;空的字段不写。 */
    fun body(r: ConfirmationRequest, appName: String): String =
        fields(r, appName, CONTENT_MAX).joinToString(" · ")

    /** 展开的卡片和通知大字:一行一个字段,内容显示完整(最多 200 字)。 */
    fun detail(r: ConfirmationRequest, appName: String): String =
        fields(r, appName, if (root(r)) Int.MAX_VALUE else DETAIL_MAX).joinToString("\n")

    private fun fields(r: ConfirmationRequest, appName: String, contentMax: Int): List<String> {
        val content = plain(r.content).let { if (it.length > contentMax) it.takeWhole(contentMax) + "…" else it }
        return listOfNotNull(
            "In ${if (root(r)) "the whole phone" else plain(appName)}",
            plain(r.target).takeIf { it.isNotEmpty() }?.let { "Target: $it" },
            content.takeIf { it.isNotEmpty() }?.let { "Content: $it" },
            r.amount?.let(::plain)?.takeIf { it.isNotEmpty() }?.let { "Amount: $it" },
        )
    }

    private val INVISIBLE = Regex("[\\u061C\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2069\\uFEFF]")
    private val SPACES = Regex("[\\s\\u2028\\u2029\\u0085\\u00A0\\u3000]+")

    private fun plain(s: String): String = s.replace(INVISIBLE, "").replace(SPACES, " ")
        .filterNot { Character.isISOControl(it) }
        .replace('·', '/').replace(':', '∶').replace('：', '∶')
        .trim()
}
