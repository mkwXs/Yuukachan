package com.smartledger.prototype

import java.text.Normalizer
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

private const val WECHAT_RECEIPT_NUMBER = "(?:0|[1-9][0-9]{0,7})(?:\\.[0-9]{1,2})?"
private val wechatReceiptMoney = Regex("(?:¥[ ]*($WECHAT_RECEIPT_NUMBER)(?:[ ]*元)?|($WECHAT_RECEIPT_NUMBER)[ ]*元)")
private val wechatSpokenCurrencyAmount = Regex("人民币 *($WECHAT_RECEIPT_NUMBER)(?: *元)?")
private val wechatReceiptNumber = Regex(WECHAT_RECEIPT_NUMBER)
private val wechatGroupedDigits = Regex("(?<![0-9.,])[1-9][0-9]{0,2}(?:,[0-9]{3}){1,2}(?![0-9,])")
private val wechatReceiptStamp = Regex("(20[0-9]{2}年[0-9]{1,2}月[0-9]{1,2}日) *([0-9]{2}:[0-9]{2}:[0-9]{2})")
private val wechatReceiptDate = Regex("20[0-9]{2}年[0-9]{1,2}月[0-9]{1,2}日")
private val wechatReceiptClock = Regex("[0-9]{2}:[0-9]{2}:[0-9]{2}")
private val wechatReceiptFormatter = DateTimeFormatter.ofPattern("uuuu年M月d日 HH:mm:ss", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)
private val wechatReceiptId = Regex("[A-Za-z0-9_-]{8,64}")
private val wechatReceiptWhitespace = Regex("[\\t\\p{Zs}]+")
private val wechatInvisibleFormatting = Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]")
private val wechatLineBoundary = Regex("[\\r\\n|;]+")
private val wechatSuccessIcon = Regex("^[✓✔√☑✅○●◯ ]+")
private const val WECHAT_PACKET_CLOCK = "(?:[01]?[0-9]|2[0-3]):[0-5][0-9]"
private const val WECHAT_FIELD_CLOCK = "$WECHAT_PACKET_CLOCK(?::[0-5][0-9])?"
private const val WECHAT_PACKET_TOTAL_FIELD = "[1-9][0-9]{0,4} *个红包[ ,、]*共"
private val wechatMergedBoundary = Regex(
    "[ ,、]+(?=(?:[✓✔√☑✅○●◯]+ *)?(?:你已收款|资金已存入零钱|支付成功|付款成功|待你收款|待[^,]{0,64}确认收款|完成|返回|关闭|更多|" +
        "转账时间|收款时间|转账金额|付款金额|收款金额|到账金额|领取金额|实领金额|付款方式|支付方式|扣款方式|资金来源|转账单号|支付单号|交易单号|交易号|零钱余额|账单详情|" +
        "收款(?:按钮|[ ,、]|$)|1 *天内未确认|" +
        "已存入零钱|回复表情到聊天|红包金额|等待对方领取|待对方领取|未领取的红包|$WECHAT_PACKET_TOTAL_FIELD|" +
        "(?:(?:该|此)?红包|转账)?(?:已退款|已退回|退款成功|已发起退款|退款中|已过期|已失效|发送失败|支付失败)|" +
        "20[0-9]{2}年[0-9]{1,2}月[0-9]{1,2}日|" +
        "(?:(?:¥|人民币) *$WECHAT_RECEIPT_NUMBER|$WECHAT_RECEIPT_NUMBER *元|$WECHAT_PACKET_CLOCK)(?:[ ,、]|$)))",
)
private val wechatReceiptAmountField = Regex("(?:收款金额|转账金额|交易金额|金额|零钱余额|余额)[ :]*.*[¥元].*")
private val wechatReceiptRejectedStatus = Regex(
    "未收款|待收款|待.{0,64}确认收款|对方已收款|你已转账|已退还|转账已退回|已退回|转账失败|支付失败|付款成功|支付成功|待对方收款|等待对方收款",
)
private val wechatReceiptPrefix = setOf("返回", "关闭", "转账", "微信转账", "✓", "✔", "√")
private val wechatReceiptActions = setOf("零钱余额", "账单详情", "转入", "完成")
private val wechatReceiptFields = listOf("转账时间", "收款时间", "转账单号", "交易单号", "交易号")
private val wechatPaymentIdFields = listOf("转账单号", "支付单号", "交易单号", "交易号")
private val wechatPaymentPageHeadings = setOf("返回", "关闭", "更多", "转账", "微信转账", "✓", "✔", "√")
private val wechatTransferPaid = setOf("支付成功", "付款成功")
private val wechatTransferRecipientParts = setOf("待", "确认收款")
private val wechatTransferAwaitingRecipient = Regex("待[^,、]{0,64}确认收款[。!]*")
private const val WECHAT_PENDING_TRANSFER_STATUS = "待你收款"
private const val WECHAT_MALFORMED_TRANSFER_AMOUNT = "转账金额格式异常"
private const val WECHAT_PENDING_REFUND_MILLIS = 24L * 60 * 60 * 1_000
private val wechatPendingTransferStatusParts = setOf("待你", "你收款")
private val wechatPendingRefundNoticeParts = setOf("1天内未确认", "将退还给对方")
private val wechatPendingRefundNotice = Regex("1 *天内未确认[ ,、]*将退还给对方[。! ]*(?:退还)?")
private val wechatTransferMoneyShape = Regex("(?:[+−-]?¥.+|[+−-]?[0-9][0-9., ]*元)")
private val wechatPacketHeading = Regex("(?:.{0,64}的红包|微信红包|红包详情)")
private val wechatMergedPacketHeading = Regex("^([^,、 ]{1,64}的红包|微信红包|红包详情)[ ,、]+")
private val wechatPacketCredit = Regex("已存入 *零钱(?: *[,、]? *(?:可用于发红包|可直接转账))?[ >›〉》→。]*(?:[ ,]*(?:链接|按钮))?")
private val wechatPacketCreditParts = setOf("已存入", "零钱")
private val wechatPacketAwaitingRecipient = setOf("等待对方领取", "待对方领取")
private val wechatPacketSent = Regex(
    "红包金额[ :]*($WECHAT_RECEIPT_NUMBER) *元[ ,]*(?:等待对方领取|待对方领取)",
)
private val wechatPacketActualFailure = Regex(
    "(?:(?:该|此)?红包)?(?:已退款|已退回|退款成功|已发起退款|退款中|已过期|已失效|发送失败|发放失败|已被领完|已领完)" +
        "(?:[ :]*(?:至|到|原路退回|原路返回|零钱).{0,24})?[。!]*",
)
private val wechatTransferActualFailure = Regex(
    "(?:(?:该笔|这笔|该)?转账)?(?:已退款|已退回|退款成功|已发起退款|退款中|已过期|已失效|已取消|转账失败|支付失败|付款失败|待支付|待付款|支付中|付款中)" +
        "(?:[ :]*(?:至|到|原路退回|原路返回).{0,24})?[。!]*",
)
private val wechatPacketFutureRefund = Regex("未领取的红包[ ,、]*将于 *24 *小时后发起退款[。!]*")
private val wechatClaimedPacketTotal = Regex("1 *个红包 *共 *(?:($WECHAT_RECEIPT_NUMBER) *元)?")
private val wechatClaimedPacketClock = Regex(WECHAT_PACKET_CLOCK)
private val wechatFieldPacketTotal = Regex("$WECHAT_PACKET_TOTAL_FIELD *(?:($WECHAT_RECEIPT_NUMBER) *元)?")
private val wechatFieldAmountNames = listOf("转账金额", "交易金额", "付款金额", "收款金额", "到账金额", "红包金额", "已领金额", "领取金额", "实领金额", "金额")
private val wechatFundingField = Regex("(付款方式|支付方式|扣款方式|资金来源)[ :]*(.{0,48})")
private const val WECHAT_FUNDING_FIELD_OPEN = "付款方式:"
private const val WECHAT_FUNDING_FIELD_HINT = "付款方式提示:"
private val wechatPacketFieldNames = listOf("红包金额", "已领金额", "领取金额", "实领金额", "微信红包", "红包详情", "红包", "金额")
private val wechatBalancePrefixes = listOf("零钱余额", "账户余额", "余额")
private val wechatFieldClock = Regex(WECHAT_FIELD_CLOCK)
private val wechatFieldStamp = Regex("(20[0-9]{2}年[0-9]{1,2}月[0-9]{1,2}日) *$WECHAT_FIELD_CLOCK")
private val wechatFieldDateFormatter = DateTimeFormatter.ofPattern("uuuu年M月d日", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)
private val wechatFieldReturned = Regex("(?:(?:该笔|这笔|该|此)?(?:红包|转账))?(?:已退还|已退款|已退回)(?:给对方|至零钱|到零钱)?[。!]*")
private val wechatPageOtherHeadings = setOf("微信", "聊天", "群聊", "聊天记录", "账单详情", "转账记录", "红包记录", "我的红包")
private val wechatControls = mapOf(
    "返回按钮" to "返回", "关闭按钮" to "关闭", "更多按钮" to "更多", "更多选项" to "更多",
    "完成按钮" to "完成", "按钮 完成" to "完成", "支付成功图标" to "支付成功", "付款成功图标" to "付款成功",
)
private val wechatReceiptControlRole = Regex("(零钱余额|账单详情|收款|回复表情到聊天)[ ,]*(?:按钮|链接)")
private val wechatPendingStatusRole = Regex("待你收款[ ,]*(?:图片|图标)")
private val wechatVisiblePendingStatus = Regex("待 *你 *收款[。!]*")
private val wechatVisibleCreditStatus = Regex("你已收款[ ,、。!]*资金已存入零钱[。!]*")
private val wechatTransferCreditParts = setOf("你已", "资金已存入", "零钱")
private val wechatTransferResultActivities = setOf("RemittanceResultUI", "RemittanceResultNewUI")
private val wechatPacketActivities = setOf(
    "LuckyMoneyDetailUI", "LuckyMoneyReceiveUI", "LuckyMoneyNotHookReceiveUI", "LuckyMoneyNewYearReceiveUI",
)

internal enum class WeChatPaymentPage { TRANSFER, RED_PACKET }
internal enum class WeChatIncomeReminderPage { PENDING_TRANSFER, RECEIVED_PACKET }
internal enum class WeChatReminderKind { TRANSFER, RED_PACKET }
internal enum class WeChatIncomingTransferPhase { PENDING, CREDITED }

/** Activity identity is established by WINDOW_STATE_CHANGED, not by generic content-event nodes. */
internal fun isWeChatTransferReceiptActivity(className: String): Boolean =
    className.startsWith("com.tencent.mm.") && className.endsWith(".RemittanceDetailUI")

internal fun weChatPaymentPageForActivity(className: String): WeChatPaymentPage? = when {
    isWeChatTransferReceiptActivity(className) -> WeChatPaymentPage.TRANSFER
    className.startsWith("com.tencent.mm.plugin.remittance.") &&
        className.substringAfterLast('.') in wechatTransferResultActivities ->
        WeChatPaymentPage.TRANSFER
    className.startsWith("com.tencent.mm.plugin.luckymoney.") &&
        className.substringAfterLast('.') in wechatPacketActivities -> WeChatPaymentPage.RED_PACKET
    else -> null
}

/** Only these receipt fields are retained by the bounded accessibility collector. No sender/chat text. */
internal fun isWeChatTransferReceiptLabel(label: String): Boolean {
    val value = normalizeWeChatReceiptLabel(label) ?: return false
    return isWeChatReceiptStatus(value) || value == "你已收款" || value == "资金已存入零钱" ||
        value in wechatReceiptPrefix || value in wechatReceiptActions || value == "¥" ||
        wechatReceiptMoney.matches(value) || wechatReceiptNumber.matches(value) ||
        wechatReceiptStamp.matches(value) || wechatReceiptDate.matches(value) || wechatReceiptClock.matches(value) ||
        wechatReceiptAmountField.matches(value) ||
        wechatReceiptRejectedStatus.containsMatchIn(value) ||
        wechatReceiptFields.any { isReceiptField(value, it) }
}

internal fun isWeChatTransferReceiptIdValue(label: String): Boolean =
    wechatReceiptId.matches(label) && label.any(Char::isDigit)

/** Retain only payment fields and redact names within both plain and combined View descriptions. */
internal fun weChatPaymentLabels(page: WeChatPaymentPage?, raw: String, previous: String?): List<String> = buildList {
    for (value in expandWeChatLabel(raw).orEmpty()) {
        val previousValue = lastOrNull() ?: previous
        val scoped = if (page == null) scopeWeChatLabel(WeChatPaymentPage.RED_PACKET, value, previousValue)
            ?: scopeWeChatLabel(WeChatPaymentPage.TRANSFER, value, previousValue)
            else scopeWeChatLabel(page, value, previousValue)
        if (scoped != null && scoped != previousValue) add(scoped)
    }
}

private fun scopeWeChatLabel(page: WeChatPaymentPage, value: String, previous: String?): String? {
    wechatFundingField.matchEntire(value)?.let { field ->
        val method = field.groupValues[2]
        return if (method.isEmpty()) WECHAT_FUNDING_FIELD_OPEN else safeWeChatFundingLabel(method)
    }
    if (previous == WECHAT_FUNDING_FIELD_OPEN) {
        val hint = PaymentRecognition.fundingFromMethod(PaymentSources.WECHAT, value)
        if (hint?.isNotEmpty() == true) return WECHAT_FUNDING_FIELD_HINT + hint
    }
    if (previous?.trimEnd(':', ' ') in wechatPaymentIdFields && isWeChatTransferReceiptIdValue(value)) return value
    if (wechatPaymentIdFields.any { isReceiptField(value, it) }) return value
    if (value in wechatPaymentPageHeadings || value in wechatPageOtherHeadings ||
        value == "¥" || value == "元" || wechatReceiptMoney.matches(value) || wechatReceiptNumber.matches(value)
    ) return value
    if (wechatFieldReturned.matches(value)) return "已退回"
    if (isWeChatFieldFailure(value)) return value
    return when (page) {
        WeChatPaymentPage.TRANSFER -> when {
            wechatTransferAwaitingRecipient.matches(value) -> "待对方确认收款"
            value == WECHAT_PENDING_TRANSFER_STATUS || value == "收款" ||
                value in wechatPendingTransferStatusParts || value in wechatPendingRefundNoticeParts ||
                value in wechatTransferCreditParts || wechatVisibleCreditStatus.matches(value) ||
                wechatPendingRefundNotice.matches(value) -> value
            wechatTransferMoneyShape.matches(value) -> WECHAT_MALFORMED_TRANSFER_AMOUNT
            value in wechatTransferPaid || value in wechatTransferRecipientParts ||
                wechatTransferActualFailure.matches(value) -> value
            isWeChatBalanceLabel(value) -> "零钱余额"
            wechatReceiptRejectedStatus.containsMatchIn(value) -> "转账失败"
            wechatFieldStamp.matches(value) || wechatFieldClock.matches(value) ||
                wechatFieldAmountNames.any { it != "红包金额" && isWeChatNamedAmount(value, it) } -> value
            isWeChatTransferReceiptLabel(value) -> value
            else -> null
        }
        WeChatPaymentPage.RED_PACKET -> when {
            wechatPacketHeading.matches(value) -> "红包详情"
            wechatFieldPacketTotal.matches(value) || wechatPacketFieldNames.any { isWeChatNamedAmount(value, it) } -> value
            wechatPacketCredit.matches(value) -> "已存入零钱"
            value in wechatPacketAwaitingRecipient || value == "红包金额" ||
                value == "回复表情到聊天" || value in wechatPacketCreditParts || wechatPacketSent.matches(value) ||
                wechatPacketActualFailure.matches(value) || wechatPacketFutureRefund.matches(value) ||
                wechatClaimedPacketTotal.matches(value) || wechatClaimedPacketClock.matches(value) ||
                value.startsWith("红包金额") && wechatReceiptMoney.matches(value.removePrefix("红包金额").trimStart(':', ' ')) ->
                value
            else -> null
        }
    }
}

/** Identifies the viewer's incoming transfer state without making a bill or enabling Save. */
internal fun recognizeWeChatIncomingTransferPhase(
    labels: List<String>,
    pageHint: WeChatPaymentPage? = null,
): WeChatIncomingTransferPhase? {
    if (pageHint == WeChatPaymentPage.RED_PACKET) return null
    val core = readWeChatFieldLabels(labels, allowBillDetailsHeading = pageHint == WeChatPaymentPage.TRANSFER) ?: return null
    if (core.any {
        wechatReceiptRejectedStatus.containsMatchIn(it) || isWeChatPacketField(it) ||
            wechatPacketCredit.matches(it) || it in wechatPacketAwaitingRecipient || it == "回复表情到聊天"
    } || core.zipWithNext().any { (first, second) -> first == "待" && second == "确认收款" }) return null

    val pendingHeading = core.any(wechatVisiblePendingStatus::matches)
    val pending = pendingHeading || core.zipWithNext().any { (first, second) ->
        first == "待你" && second == "收款" || first == "待" && second == "你收款"
    }
    val creditedHeading = "你已收款" in core || core.zipWithNext().any { (first, second) ->
        first == "你已" && second == "收款"
    }
    val creditedBalance = "资金已存入零钱" in core || core.zipWithNext().any { (first, second) ->
        first == "资金已存入" && second == "零钱"
    }
    val fullCredit = core.any(wechatVisibleCreditStatus::matches) || (creditedHeading && creditedBalance)
    val receiptTime = readWeChatTransferTimestamps(core)?.second != null
    val sentTime = hasWeChatFieldTransferTime(core)
    val sentField = core.any { isReceiptField(it, "转账时间") }
    val receiptField = core.any { isReceiptField(it, "收款时间") }
    val knownTransfer = pageHint == WeChatPaymentPage.TRANSFER
    val amount = readWeChatFieldAmount(core, packet = false)
    val credited = fullCredit || (receiptTime && (creditedHeading || creditedBalance)) ||
        (creditedHeading && amount != null && (knownTransfer || sentField || receiptField))
    if (pending == credited) return null

    val pendingRefund = hasWeChatPendingRefundNotice(core)
    if (pending) {
        if (creditedHeading || creditedBalance || "零钱余额" in core || receiptField) return null
        val supportingDetail = knownTransfer || sentField || pendingRefund ||
            (pendingHeading && "收款" in core)
        return WeChatIncomingTransferPhase.PENDING.takeIf { sentTime || (amount != null && supportingDetail) }
    }
    if (pendingRefund) return null

    return WeChatIncomingTransferPhase.CREDITED.takeIf { amount != null || sentTime || receiptTime }
}

/** Retains only the kind of a foreground payment page with the expected fields. */
internal fun recognizeWeChatFieldReminder(
    labels: List<String>,
    pageHint: WeChatPaymentPage? = null,
): WeChatReminderKind? = matchWeChatFieldReminder(labels, pageHint)?.kind

/** Returns the amount from the same qualified field match used for the reminder. */
internal fun weChatFieldAmount(
    labels: List<String>,
    kind: WeChatReminderKind,
    pageHint: WeChatPaymentPage? = null,
): Long? = matchWeChatFieldReminder(labels, pageHint)?.takeIf { it.kind == kind }?.amountMinor

/** Extracts a visible amount after the caller independently verifies the payment page. */
internal fun weChatVisibleReminderAmount(labels: List<String>, kind: WeChatReminderKind): Long? {
    val packet = kind == WeChatReminderKind.RED_PACKET
    val core = readWeChatFieldLabels(labels, allowBillDetailsHeading = !packet) ?: return null
    return readWeChatFieldAmount(core, packet)
}

/** Returns the transfer's sent time when the page supplies an explicit, complete timestamp. */
internal fun weChatFieldTransferTimeMillis(
    labels: List<String>,
    observedAtMillis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): Long? {
    if (observedAtMillis <= 0L) return null
    val core = readWeChatFieldLabels(labels) ?: return null
    val transferTime = readWeChatTransferTimestamps(core)?.first?.time ?: return null
    return try {
        transferTime.atZone(zone).toInstant().toEpochMilli().takeIf { it in 1..observedAtMillis }
    } catch (_: DateTimeException) {
        null
    }
}

private data class WeChatFieldMatch(val kind: WeChatReminderKind, val amountMinor: Long)

private fun matchWeChatFieldReminder(labels: List<String>, pageHint: WeChatPaymentPage?): WeChatFieldMatch? {
    val core = readWeChatFieldLabels(labels) ?: return null
    val packet = core.any(::isWeChatPacketField)
    val transferTime = hasWeChatFieldTransferTime(core)
    if (packet && transferTime) return null
    val kind = when {
        packet && pageHint != WeChatPaymentPage.TRANSFER -> WeChatReminderKind.RED_PACKET
        transferTime && pageHint != WeChatPaymentPage.RED_PACKET -> WeChatReminderKind.TRANSFER
        else -> return null
    }
    val amount = readWeChatFieldAmount(core, packet = packet) ?: return null
    return WeChatFieldMatch(kind, amount)
}

private fun readWeChatFieldLabels(labels: List<String>, allowBillDetailsHeading: Boolean = false): List<String>? {
    if (labels.size > 192) return null
    val clean = normalizeWeChatReceiptLabels(labels) ?: return null
    val core = clean.dropWhile { it in wechatPaymentPageHeadings || it == "微信" }
    if ((!allowBillDetailsHeading && core.firstOrNull() == "账单详情") || core.any {
            (it in wechatPageOtherHeadings && it != "账单详情") || isWeChatFieldFailure(it)
        }
    ) return null
    return core
}

private fun isWeChatFieldFailure(value: String): Boolean =
    wechatPacketActualFailure.matches(value) || wechatTransferActualFailure.matches(value) || wechatFieldReturned.matches(value)

private fun isWeChatPacketField(value: String): Boolean =
    wechatPacketHeading.matches(value) || wechatFieldPacketTotal.matches(value) || wechatPacketSent.matches(value) ||
        wechatPacketFieldNames.any { it != "金额" && isWeChatNamedAmount(value, it) }

private fun isWeChatNamedAmount(value: String, name: String): Boolean {
    if (!value.startsWith(name)) return false
    val amount = value.removePrefix(name).trimStart(':', ' ')
    return amount.isEmpty() || wechatReceiptMoney.matches(amount) || wechatReceiptNumber.matches(amount) ||
        wechatSpokenCurrencyAmount.matches(amount)
}

private fun hasWeChatFieldTransferTime(labels: List<String>): Boolean {
    val fields = labels.indices.filter { isReceiptField(labels[it], "转账时间") }
    if (fields.isEmpty()) return false
    if (readWeChatTransferTimestamps(labels)?.first != null) return true
    val index = fields.singleOrNull() ?: return false
    val (value, valueIndex) = receiptFieldValue(labels, index, "转账时间")
    if (wechatFieldClock.matches(value)) return true
    val stamp = if (wechatReceiptDate.matches(value)) "$value " + labels.getOrNull(valueIndex + 1).orEmpty() else value
    val date = wechatFieldStamp.matchEntire(stamp)?.groupValues?.get(1) ?: return false
    return try {
        LocalDate.parse(date, wechatFieldDateFormatter)
        true
    } catch (_: DateTimeException) {
        false
    }
}

private fun readWeChatFieldAmount(labels: List<String>, packet: Boolean): Long? {
    val paymentFields = labels.takeWhile { !isWeChatBalanceLabel(it) }
    val amounts = namedWeChatAmounts(labels, packet).ifEmpty { paymentPageAmounts(paymentFields, allowBareDecimal = true) }
    return amounts.singleOrNull()?.takeIf { it > 0L }
}

private fun isWeChatBalanceLabel(label: String): Boolean = wechatBalancePrefixes.any(label::startsWith)

private fun namedWeChatAmounts(labels: List<String>, packet: Boolean): List<Long> {
    val explicitName = if (packet) wechatPacketFieldNames else wechatFieldAmountNames.filterNot { it in wechatPacketFieldNames && it != "金额" }
    return labels.flatMapIndexed { index, label ->
        val packetTotal = if (packet) wechatFieldPacketTotal.matchEntire(label) else null
        val sent = if (packet) wechatPacketSent.matchEntire(label) else null
        val field = explicitName.firstOrNull {
            isWeChatNamedAmount(label, it) &&
                (it in wechatFieldAmountNames || label.removePrefix(it).trimStart(':', ' ').isNotEmpty())
        }
        when {
            sent != null -> listOf(moneyNumberToMinor(sent.groupValues[1]))
            packetTotal != null && packetTotal.groupValues[1].isNotEmpty() ->
                listOf(moneyNumberToMinor(packetTotal.groupValues[1]))
            packetTotal != null -> paymentPageAmounts(labels.drop(index + 1).take(2))
            field != null -> {
                val value = normalizeWeChatReceiptLabel(label.removePrefix(field).trimStart(':', ' ')).orEmpty()
                val first = value.ifEmpty { labels.getOrNull(index + 1).orEmpty() }
                val second = labels.getOrNull(index + if (value.isEmpty()) 2 else 1).orEmpty()
                if (wechatReceiptNumber.matches(first)) listOf(moneyNumberToMinor(first))
                else paymentPageAmounts(listOf(first, second.takeIf { first == "¥" }.orEmpty()))
            }
            else -> emptyList()
        }
    }.distinct()
}

/** Describes a visible WeChat income phase without supplying money, times or a bill. */
internal fun recognizeWeChatIncomeReminderPage(labels: List<String>): WeChatIncomeReminderPage? {
    if (labels.size > 192) return null
    val clean = normalizeWeChatReceiptLabels(labels) ?: return null
    val core = clean.dropWhile { it in wechatPaymentPageHeadings || it == "微信" }
    if (core.any { it in wechatPageOtherHeadings }) return null
    val pending = core.indices.firstOrNull { index ->
        core[index] == WECHAT_PENDING_TRANSFER_STATUS ||
            (core[index] == "待你" && core.getOrNull(index + 1) == "收款") ||
            (core[index] == "待" && core.getOrNull(index + 1) == "你收款")
    }
    if (pending != null && pending <= 8) {
        val statusEnd = pending + if (core[pending] == WECHAT_PENDING_TRANSFER_STATUS) 1 else 2
        val beforeStatus = core.take(pending)
        val hasCollectControl = "收款" in beforeStatus || "收款" in core.drop(statusEnd)
        val corroborated = core.any { isReceiptField(it, "转账时间") } || hasWeChatPendingRefundNotice(core) ||
            paymentPageAmounts(core).any { it > 0L }
        if (hasCollectControl && corroborated &&
            beforeStatus.all { it == "收款" || isWeChatReceiptHeaderLabel(it) } &&
            core.none { isConflictingPendingTransferLabel(it) || wechatPacketHeading.matches(it) || it == "回复表情到聊天" }
        ) return WeChatIncomeReminderPage.PENDING_TRANSFER
    }

    if (core.firstOrNull()?.let(wechatPacketHeading::matches) != true || "回复表情到聊天" !in core ||
        core.any { it in wechatPacketAwaitingRecipient || wechatPacketSent.matches(it) ||
            it == WECHAT_PENDING_TRANSFER_STATUS || wechatReceiptRejectedStatus.containsMatchIn(it) ||
            wechatPacketActualFailure.matches(it) || wechatTransferActualFailure.matches(it) ||
            wechatPacketFutureRefund.matches(it)
        }
    ) return null
    val credited = core.any(wechatPacketCredit::matches) ||
        core.zipWithNext().any { (first, second) -> first == "已存入" && second == "零钱" }
    return WeChatIncomeReminderPage.RECEIVED_PACKET.takeIf { credited }
}

internal data class WeChatPendingTransfer(val amountMinor: Long, val fingerprint: String)
internal const val WECHAT_TRANSFER_REMINDER_MILLIS = 8_000L

/** A native incoming transfer that is still waiting for the viewer to accept it. */
internal fun recognizeWeChatPendingTransfer(
    labels: List<String>,
    observedAtMillis: Long,
    occurrenceKey: String,
    zone: ZoneId = ZoneId.systemDefault(),
): WeChatPendingTransfer? {
    if (observedAtMillis <= 0L || labels.size > 192) return null
    val clean = normalizeWeChatReceiptLabels(labels) ?: return null
    val status = clean.indexOf(WECHAT_PENDING_TRANSFER_STATUS)
    if (status !in 0..8 || "收款" !in clean ||
        clean.take(status).any { it != "收款" && !isWeChatReceiptHeaderLabel(it) }
    ) return null
    if (clean.any {
        isConflictingPendingTransferLabel(it) || it == WECHAT_MALFORMED_TRANSFER_AMOUNT ||
            (wechatTransferMoneyShape.matches(it) && !wechatReceiptMoney.matches(it))
    }) return null
    val amount = (paymentPageAmounts(clean.takeWhile { !isWeChatBalanceLabel(it) }) + namedWeChatAmounts(clean, packet = false))
        .distinct().singleOrNull()?.takeIf { it > 0L } ?: return null
    val transfer = receiptTimestamp(clean, "转账时间")
    if (transfer == null && clean.any { isReceiptField(it, "转账时间") }) return null
    val key = if (transfer == null) {
        occurrenceKey.takeIf { it.isNotBlank() && it.length <= 128 }?.let { "visit:$it|$amount" } ?: return null
    } else {
        val sentMillis = try {
            transfer.time.atZone(zone).toInstant().toEpochMilli()
        } catch (_: DateTimeException) {
            return null
        }
        if (sentMillis !in 1..observedAtMillis ||
            (hasWeChatPendingRefundNotice(clean) && observedAtMillis - sentMillis >= WECHAT_PENDING_REFUND_MILLIS)
        ) return null
        "time:$sentMillis|$amount"
    }
    return WeChatPendingTransfer(amount, checkoutFingerprint("wechat-pending-transfer", PaymentSources.WECHAT, key))
}

private fun isConflictingPendingTransferLabel(label: String): Boolean =
    label in wechatPageOtherHeadings || label == "你已收款" || label == "资金已存入零钱" || label == "零钱余额" ||
        isWeChatReceiptStatus(label) || wechatPacketCredit.matches(label) || wechatReceiptRejectedStatus.containsMatchIn(label) ||
        wechatTransferActualFailure.matches(label) || isReceiptField(label, "收款时间")

private fun hasWeChatPendingRefundNotice(labels: List<String>): Boolean =
    labels.any(wechatPendingRefundNotice::matches) ||
        labels.zipWithNext().any { (first, second) -> first == "1天内未确认" && second == "将退还给对方" }

/** Correlates already recognized pending and credited views without exposing a transaction ID. */
internal fun weChatTransferPageIdentity(
    labels: List<String>,
    observedAtMillis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): String? {
    if (observedAtMillis <= 0L || labels.size > 192) return null
    val clean = normalizeWeChatReceiptLabels(labels) ?: return null
    val (transfer, receipt) = readWeChatTransferTimestamps(clean) ?: return null
    val identifiers = receiptIdentifiers(clean, wechatPaymentIdFields) ?: return null
    val transactionId = identifiers.singleOrNull()
    val sentMillis = try {
        val sent = transfer?.time?.atZone(zone)?.toInstant()?.toEpochMilli()
        val received = receipt?.time?.atZone(zone)?.toInstant()?.toEpochMilli()
        if (received != null && received !in 1..observedAtMillis) return null
        if (sent != null && sent !in 1..(received ?: observedAtMillis)) return null
        sent
    } catch (_: DateTimeException) {
        return null
    }
    val key = when {
        transactionId != null -> "id:$transactionId"
        sentMillis != null -> "sent:$sentMillis"
        else -> return null
    }
    return checkoutFingerprint("wechat-transfer-link", PaymentSources.WECHAT, key)
}

/** New payment pages require a complete success layout inside the service's WeChat activity gate. */
internal fun recognizeWeChatPaymentPage(
    packageName: String,
    labels: List<String>,
    observedAtMillis: Long,
    occurrenceKey: String,
    zone: ZoneId = ZoneId.systemDefault(),
    requireCompleteReceipt: Boolean = false,
): PaymentCandidate? {
    if (packageName != PaymentSources.WECHAT || observedAtMillis <= 0 || labels.size > 192) return null
    val clean = normalizeWeChatReceiptLabels(labels) ?: return null
    receivedWeChatTransfer(
        packageName, clean, observedAtMillis, zone, requireCompleteReceipt, fallbackOccurrenceKey = occurrenceKey,
    )?.let { return it }
    val result = outgoingWeChatTransfer(clean, requireCompleteReceipt) ?: weChatRedPacket(clean, requireCompleteReceipt) ?: return null
    val ids = receiptIdentifiers(clean, wechatPaymentIdFields) ?: return null
    val fingerprint = ids.singleOrNull()?.let { checkoutFingerprint("transaction", packageName, it) }
        ?: occurrenceKey.takeIf { it.isNotBlank() && it.length <= 128 }?.let {
            checkoutFingerprint("checkout", packageName, it)
        } ?: return null
    return PaymentCandidate(
        amountMinor = result.amountMinor,
        merchant = "",
        channel = PaymentSources.channel(packageName) ?: return null,
        paidAtMillis = observedAtMillis,
        fingerprint = fingerprint,
        fundingHint = if (result.direction == "INCOME") "WECHAT_BALANCE" else readWeChatFundingHint(clean),
        direction = result.direction,
        eventKind = result.eventKind,
        fromCheckoutScreen = true,
    )
}

private data class WeChatPaymentResult(val amountMinor: Long, val direction: String, val eventKind: String)

private fun safeWeChatFundingLabel(method: String): String =
    WECHAT_FUNDING_FIELD_HINT + PaymentRecognition.fundingFromMethod(PaymentSources.WECHAT, method)
        .orEmpty().ifEmpty { UNKNOWN_FUNDING_METHOD }

internal fun readWeChatFundingHint(labels: List<String>): String {
    val hints = labels.mapNotNull { label ->
        if (label.startsWith(WECHAT_FUNDING_FIELD_HINT)) label.removePrefix(WECHAT_FUNDING_FIELD_HINT)
        else wechatFundingField.matchEntire(label)?.groupValues?.get(2)?.takeIf(String::isNotBlank)
            ?.let { safeWeChatFundingLabel(it).removePrefix(WECHAT_FUNDING_FIELD_HINT) }
    }.distinct()
    return hints.singleOrNull() ?: if (hints.isNotEmpty() || WECHAT_FUNDING_FIELD_OPEN in labels) UNKNOWN_FUNDING_METHOD else ""
}

/** A claim list confirms the packet's amount, but does not identify the viewer as sender or receiver. */
internal fun weChatClaimedPacketListAmount(labels: List<String>): Long? {
    if (labels.size > 192) return null
    val core = normalizeWeChatReceiptLabels(labels)?.dropWhile(wechatPaymentPageHeadings::contains) ?: return null
    if (core.firstOrNull()?.let(wechatPacketHeading::matches) != true) return null
    val details = core.drop(1)
    if (details.any {
        it in wechatPageOtherHeadings || it in wechatPacketAwaitingRecipient || it == "回复表情到聊天" ||
            wechatPacketCredit.matches(it) || wechatPacketSent.matches(it) || wechatPacketActualFailure.matches(it)
    }) return null
    val totalIndex = details.indices.firstOrNull { wechatClaimedPacketTotal.matches(details[it]) } ?: return null
    val totals = details.mapNotNull { wechatClaimedPacketTotal.matchEntire(it)?.groupValues?.get(1)?.ifEmpty { null } }.distinct()
    val inline = totals.singleOrNull()
    if (totals.size > 1) return null
    val (total, rowStart) = if (inline != null) {
        moneyNumberToMinor(inline) to totalIndex + 1
    } else {
        val first = details.getOrNull(totalIndex + 1) ?: return null
        val length = if (wechatReceiptNumber.matches(first) && details.getOrNull(totalIndex + 2) == "元") 2 else 1
        val end = totalIndex + 1 + length
        val amount = paymentPageAmounts(details.subList(totalIndex + 1, end)).singleOrNull() ?: return null
        amount to end
    }
    if (total <= 0L) return null
    val row = details.drop(rowStart).filterNot(wechatClaimedPacketTotal::matches)
    if (row.filter(wechatClaimedPacketClock::matches).distinct().size != 1) return null
    return total.takeIf { paymentPageAmounts(row) == listOf(it) }
}

private fun outgoingWeChatTransfer(labels: List<String>, requireCompleteReceipt: Boolean): WeChatPaymentResult? {
    val core = labels.dropWhile(wechatPaymentPageHeadings::contains)
    if (core.any { it in wechatPageOtherHeadings || it == WECHAT_PENDING_TRANSFER_STATUS } ||
        core.any(wechatTransferActualFailure::matches)
    ) return null
    val header = core.take(12)
    val first = header.firstOrNull() ?: return null
    if (first !in wechatTransferPaid && first != "完成" && first != "¥" && first != "待" &&
        !wechatTransferAwaitingRecipient.matches(first) && !wechatReceiptMoney.matches(first) &&
        !wechatReceiptNumber.matches(first) && wechatFieldAmountNames.none { isWeChatNamedAmount(first, it) }
    ) return null
    if (header.none(wechatTransferPaid::contains) || "完成" !in header) return null
    val hasRecipient = header.any(wechatTransferAwaitingRecipient::matches) ||
        header.zipWithNext().any { (left, right) -> left == "待" && right == "确认收款" }
    if (!hasRecipient) return null
    val amount = (paymentPageAmounts(header.takeWhile { !isWeChatBalanceLabel(it) }, allowBareDecimal = !requireCompleteReceipt) +
        namedWeChatAmounts(header, packet = false)).distinct().singleOrNull()?.takeIf { it > 0L } ?: return null
    return WeChatPaymentResult(amount, "EXPENSE", "TRANSFER")
}

private fun weChatRedPacket(labels: List<String>, requireCompleteReceipt: Boolean): WeChatPaymentResult? {
    val core = labels.dropWhile(wechatPaymentPageHeadings::contains)
    if (core.firstOrNull()?.let(wechatPacketHeading::matches) != true ||
        labels.any(wechatPacketActualFailure::matches) || core.drop(1).any { it in wechatPageOtherHeadings }
    ) return null
    val details = core.drop(1)
    val credits = details.indices.filter { wechatPacketCredit.matches(details[it]) }
    val sent = details.indices.filter {
        wechatPacketSent.matches(details[it]) || details[it] in wechatPacketAwaitingRecipient
    }
    if (credits.isNotEmpty() && sent.isEmpty()) {
        if (requireCompleteReceipt && "回复表情到聊天" !in details) return null
        val header = details.take(12)
        val amount = (paymentPageAmounts(header, allowBareDecimal = !requireCompleteReceipt) +
            namedWeChatAmounts(header, packet = true)).distinct().singleOrNull()?.takeIf { it > 0L } ?: return null
        return WeChatPaymentResult(amount, "INCOME", "RED_PACKET")
    }
    if (sent.isEmpty() || credits.isNotEmpty()) return null
    if (requireCompleteReceipt && details.none(wechatPacketFutureRefund::matches)) return null
    val amounts = details.take(12).flatMapIndexed { index, value ->
        val inline = wechatPacketSent.matchEntire(value)
        if (inline != null) {
            listOf(moneyNumberToMinor(inline.groupValues[1]))
        } else if (value.startsWith("红包金额")) {
            namedWeChatAmounts(listOf(value) + details.drop(index + 1).take(2), packet = true)
        } else emptyList()
    }.distinct()
    val amount = amounts.singleOrNull()?.takeIf { it > 0L } ?: return null
    return WeChatPaymentResult(amount, "EXPENSE", "RED_PACKET")
}

private val wechatBareDecimal = Regex("(?:0|[1-9][0-9]{0,7})\\.[0-9]{1,2}")

private fun paymentPageAmounts(labels: List<String>, allowBareDecimal: Boolean = false): List<Long> {
    val withUnits = labels.mapIndexed { index, value ->
        if (wechatReceiptNumber.matches(value) && labels.getOrNull(index + 1) == "元") "$value 元" else value
    }
    val amounts = receiptAmounts(withUnits)
    val candidates = if (allowBareDecimal) amounts + labels.filter(wechatBareDecimal::matches).map(::moneyNumberToMinor)
        else amounts
    return candidates.distinct().takeUnless { 0L in it }.orEmpty()
}

/**
 * Conservative native WeChat received-transfer receipt only. No OCR, notifications, chat messages,
 * pending transfers, sent transfers, transaction history or marketing amounts are accepted here.
 */
internal fun recognizeWeChatTransferReceipt(
    packageName: String,
    labels: List<String>,
    observedAtMillis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): PaymentCandidate? {
    if (packageName != PaymentSources.WECHAT || observedAtMillis <= 0 || labels.size > 192) return null
    val clean = normalizeWeChatReceiptLabels(labels) ?: return null
    return receivedWeChatTransfer(packageName, clean, observedAtMillis, zone, requireCompleteReceipt = false)
}

private fun receivedWeChatTransfer(
    packageName: String,
    clean: List<String>,
    observedAtMillis: Long,
    zone: ZoneId,
    requireCompleteReceipt: Boolean,
    fallbackOccurrenceKey: String? = null,
): PaymentCandidate? {
    val (status, statusEnd) = clean.indices.firstNotNullOfOrNull { index ->
        when {
            isWeChatReceiptStatus(clean[index]) -> index to index + 1
            clean[index] == "你已收款" -> {
                val next = (index + 1 until minOf(clean.size, index + 5))
                    .firstOrNull { !isWeChatReceiptHeaderLabel(clean[it]) }
                next?.takeIf { clean[it] == "资金已存入零钱" }?.let { index to it + 1 }
            }
            else -> null
        }
    } ?: return null
    val beforeStatus = clean.take(status)
    if (status > 10 || beforeStatus.any { !isWeChatReceiptHeaderLabel(it) }) return null
    if (WECHAT_PENDING_TRANSFER_STATUS in clean || clean.any(wechatReceiptRejectedStatus::containsMatchIn) ||
        clean.any(wechatTransferActualFailure::matches)
    ) return null
    if (clean.drop(statusEnd).any(::isWeChatReceiptStatus)) return null

    val (transfer, receipt) = readWeChatTransferTimestamps(clean) ?: return null
    if (transfer != null && transfer.index < statusEnd) return null
    if (receipt != null && receipt.index < statusEnd) return null
    val uniqueId = receiptIdentifiers(clean, wechatPaymentIdFields) ?: return null
    val missingReceiptIdentity = receipt == null && uniqueId.isEmpty()
    val estimatedTimeKey = if (missingReceiptIdentity) {
        val details = clean.drop(statusEnd)
        if ("零钱余额" !in details || "账单详情" !in details) return null
        fallbackOccurrenceKey?.takeIf { it.isNotBlank() && it.length <= 128 } ?: return null
    } else null
    if (requireCompleteReceipt && !missingReceiptIdentity &&
        (receipt == null || transfer == null && uniqueId.isEmpty())
    ) return null
    val receiptMillis = try {
        val time = receipt?.time?.atZone(zone)?.toInstant()?.toEpochMilli() ?: observedAtMillis
        val sentMillis = transfer?.time?.atZone(zone)?.toInstant()?.toEpochMilli()
        if (time !in 1..observedAtMillis || sentMillis != null && sentMillis !in 1..time) return null
        time
    } catch (_: DateTimeException) {
        return null
    }

    // The received amount must be immediately after the success heading, before balance/time links.
    val timeIndex = minOf(transfer?.index ?: clean.size, receipt?.index ?: clean.size)
    val idIndex = clean.indexOfFirst { label -> wechatPaymentIdFields.any { isReceiptField(label, it) } }
        .takeIf { it >= 0 } ?: clean.size
    val headerEnd = minOf(timeIndex, idIndex, statusEnd + 6)
    if (headerEnd < statusEnd) return null
    val betweenStatus = clean.subList(status + 1, maxOf(status + 1, statusEnd - 1))
    val header = beforeStatus + betweenStatus + clean.subList(statusEnd, headerEnd).takeWhile { !it.startsWith("零钱余额") }
    val declaredAmounts = header.filter { it.startsWith("收款金额") || it.startsWith("转账金额") }
    val hasReceiptControls = transfer != null && receipt != null &&
        "零钱余额" in clean.subList(statusEnd, timeIndex) &&
        "账单详情" in clean.drop(maxOf(transfer.endIndex, receipt.endIndex) + 1)
    val allowBareDecimal = !missingReceiptIdentity && (!requireCompleteReceipt || hasReceiptControls)
    val amounts = (paymentPageAmounts(header, allowBareDecimal = allowBareDecimal) +
        receiptAmounts(declaredAmounts, includeInline = true) + namedWeChatAmounts(header, packet = false)).distinct()
    val amount = amounts.singleOrNull()?.takeIf { it > 0L } ?: return null
    if (missingReceiptIdentity && (paymentPageAmounts(clean) + namedWeChatAmounts(clean, packet = false)).distinct() != listOf(amount)) return null
    // Conflicting amounts inside the actual receipt are unsafe. The promotional tail is excluded.
    val coreEnd = maxOf(receipt?.endIndex ?: -1, transfer?.endIndex ?: -1).takeIf { it >= 0 }?.plus(1) ?: headerEnd
    val coreAmounts = receiptAmounts(clean.subList(statusEnd, coreEnd), includeInline = true).distinct()
    if (coreAmounts.any { it != amount }) return null
    val fingerprint = when {
        estimatedTimeKey != null -> checkoutFingerprint("checkout", packageName, estimatedTimeKey)
        uniqueId.isNotEmpty() -> checkoutFingerprint("transaction", packageName, uniqueId.single())
        transfer != null && receipt != null ->
            checkoutFingerprint("wechat-receipt", packageName, "${transfer.time}|${receipt.time}|$amount")
        else -> checkoutFingerprint("wechat-receipt-time", packageName, "$receiptMillis|$amount")
    }
    return PaymentCandidate(
        amountMinor = amount,
        merchant = "", // The receipt does not require the sender's name.
        channel = PaymentSources.channel(packageName) ?: return null,
        paidAtMillis = receiptMillis,
        fingerprint = fingerprint,
        fundingHint = "WECHAT_BALANCE",
        direction = "INCOME",
        eventKind = "TRANSFER",
        reviewRequired = missingReceiptIdentity,
        fromCheckoutScreen = true,
    )
}

private data class WeChatReceiptTimestamp(val time: LocalDateTime, val index: Int, val endIndex: Int)

private fun readWeChatTransferTimestamps(
    labels: List<String>,
): Pair<WeChatReceiptTimestamp?, WeChatReceiptTimestamp?>? {
    val inlineTransfer = receiptTimestamp(labels, "转账时间")
    val inlineReceipt = receiptTimestamp(labels, "收款时间")
    val columns = if (inlineTransfer == null || inlineReceipt == null) receiptTimestampColumns(labels) else null
    val transfer = columns?.first ?: inlineTransfer
    val receipt = columns?.second ?: inlineReceipt
    if (transfer == null && labels.any { isReceiptField(it, "转账时间") }) return null
    if (receipt == null && labels.any { isReceiptField(it, "收款时间") }) return null
    return transfer to receipt
}

private fun receiptTimestamp(labels: List<String>, field: String): WeChatReceiptTimestamp? {
    val timestamps = labels.indices.filter { isReceiptField(labels[it], field) }.map { index ->
        val (first, valueIndex) = receiptFieldValue(labels, index, field)
        parseReceiptTimestamp(labels, index, first, valueIndex) ?: return null
    }
    val first = timestamps.firstOrNull() ?: return null
    if (timestamps.any { it.time != first.time }) return null
    return first.copy(endIndex = timestamps.maxOf { it.endIndex })
}

/** A native two-column table may expose both field names before exposing the two values. */
private fun receiptTimestampColumns(labels: List<String>): Pair<WeChatReceiptTimestamp, WeChatReceiptTimestamp>? {
    val transfer = labels.indices.filter { isReceiptField(labels[it], "转账时间") }.singleOrNull() ?: return null
    val receipt = labels.indices.filter { isReceiptField(labels[it], "收款时间") }.singleOrNull() ?: return null
    val first = minOf(transfer, receipt)
    val second = maxOf(transfer, receipt)
    if (second != first + 1 || labels[transfer].trimEnd(':', ' ') != "转账时间" ||
        labels[receipt].trimEnd(':', ' ') != "收款时间"
    ) return null
    val firstValue = second + 1
    val firstTime = parseReceiptTimestamp(labels, first, labels.getOrNull(firstValue).orEmpty(), firstValue) ?: return null
    val secondValue = firstTime.endIndex + 1
    val secondTime = parseReceiptTimestamp(labels, second, labels.getOrNull(secondValue).orEmpty(), secondValue) ?: return null
    val extraValue = secondTime.endIndex + 1
    if (parseReceiptTimestamp(labels, extraValue, labels.getOrNull(extraValue).orEmpty(), extraValue) != null) return null
    return if (transfer == first) firstTime to secondTime else secondTime to firstTime
}

private fun parseReceiptTimestamp(
    labels: List<String>,
    fieldIndex: Int,
    first: String,
    valueIndex: Int,
): WeChatReceiptTimestamp? {
    val split = wechatReceiptDate.matches(first)
    val value = if (split) first + " " + labels.getOrNull(valueIndex + 1).orEmpty() else first
    val stamp = wechatReceiptStamp.matchEntire(value) ?: return null
    val date = try {
        LocalDateTime.parse(stamp.groupValues[1] + " " + stamp.groupValues[2], wechatReceiptFormatter)
    } catch (_: DateTimeException) {
        return null
    }
    return WeChatReceiptTimestamp(date, fieldIndex, valueIndex + if (split) 1 else 0)
}

private fun isReceiptField(value: String, field: String): Boolean =
    value == field || value.startsWith("$field:") || value.startsWith("$field ") ||
        (field.endsWith("时间") && value.startsWith(field) && value.getOrNull(field.length)?.isDigit() == true)

private fun receiptFieldValue(labels: List<String>, index: Int, field: String): Pair<String, Int> {
    val inline = labels[index].removePrefix(field).trimStart(' ', ':')
    return if (inline.isNotEmpty()) inline to index else labels.getOrElse(index + 1) { "" } to (index + 1)
}

private fun receiptIdentifiers(labels: List<String>, fields: List<String>): List<String>? {
    val ids = mutableSetOf<String>()
    for (field in fields) {
        for (index in labels.indices.filter { isReceiptField(labels[it], field) }) {
            val value = receiptFieldValue(labels, index, field).first
            if (!isWeChatTransferReceiptIdValue(value)) return null
            ids.add(value)
        }
    }
    return ids.toList().takeIf { it.size <= 1 }
}

private fun receiptAmounts(labels: List<String>, includeInline: Boolean = false): List<Long> = labels.flatMapIndexed { index, label ->
    val value = if (label == "¥") "¥${labels.getOrElse(index + 1) { "" }}" else label
    val matches = if (includeInline) wechatReceiptMoney.findAll(value).toList()
        else listOfNotNull(wechatReceiptMoney.matchEntire(value))
    matches.map { match ->
        val number = match.groupValues[1].ifEmpty { match.groupValues[2] }
        moneyNumberToMinor(number)
    }
}

private fun moneyNumberToMinor(number: String): Long =
    number.substringBefore('.').toLong() * 100 + number.substringAfter('.', "").padEnd(2, '0').toLong()

private fun isWeChatReceiptStatus(label: String): Boolean =
    label.replace(" ", "") == "你已收款,资金已存入零钱"

private fun isWeChatReceiptHeaderLabel(label: String): Boolean =
    label in wechatPaymentPageHeadings || label == "¥" || label == "元" ||
        wechatReceiptMoney.matches(label) || wechatReceiptNumber.matches(label) || wechatReceiptAmountField.matches(label) ||
        wechatFieldAmountNames.any { isWeChatNamedAmount(label, it) }

private fun normalizeWeChatReceiptLabels(labels: List<String>): List<String>? = buildList {
    for (label in labels) {
        val values = expandWeChatLabel(label) ?: return null
        for (value in values) {
            if (value != lastOrNull()) add(value)
            if (size > 192) return null
        }
    }
}

private fun expandWeChatLabel(label: String): List<String>? {
    if (label.length > 512 || label.any { it.isISOControl() && it != '\t' && it != '\r' && it != '\n' }) return null
    val normalized = Normalizer.normalize(label, Normalizer.Form.NFKC).replace(wechatInvisibleFormatting, "")
    return buildList {
        for (line in wechatLineBoundary.split(normalized)) {
            val clean = wechatGroupedDigits.replace(wechatReceiptWhitespace.replace(line.trim(), " ")) { it.value.replace(",", "") }
            if (clean.isEmpty()) continue
            if (wechatVisiblePendingStatus.matches(clean)) {
                add(WECHAT_PENDING_TRANSFER_STATUS)
                continue
            }
            if (wechatPacketFutureRefund.matches(clean)) {
                add(clean)
                continue
            }
            val packetHeading = wechatMergedPacketHeading.find(clean)
            if (packetHeading != null) add(packetHeading.groupValues[1])
            val content = if (packetHeading == null) clean else clean.substring(packetHeading.range.last + 1)
            for (part in wechatMergedBoundary.split(content)) {
                val value = normalizeWeChatReceiptLabel(part.trim(' ', ',', '、')) ?: return null
                if (value.isNotEmpty()) add(value)
            }
        }
    }
}

private fun normalizeWeChatReceiptLabel(label: String): String? {
    if (label.length > 160 || label.any { it.isISOControl() && it != '\t' }) return null
    val normalized = wechatReceiptWhitespace.replace(
        Normalizer.normalize(label, Normalizer.Form.NFKC).replace(wechatInvisibleFormatting, "").trim(), " ",
    )
    val withoutIcon = normalized.replaceFirst(wechatSuccessIcon, "").ifEmpty { normalized }
    if (withoutIcon == "人民币") return "¥"
    wechatSpokenCurrencyAmount.matchEntire(withoutIcon)?.let { return "¥" + it.groupValues[1] }
    val control = wechatControls[withoutIcon]
        ?: wechatReceiptControlRole.matchEntire(withoutIcon)?.groupValues?.get(1)
        ?: WECHAT_PENDING_TRANSFER_STATUS.takeIf { wechatPendingStatusRole.matches(withoutIcon) }
        ?: withoutIcon
    val withoutPunctuation = control.trimEnd('。', '!')
    return if (withoutPunctuation in wechatTransferPaid || withoutPunctuation == "你已收款" ||
        withoutPunctuation == "资金已存入零钱" || withoutPunctuation == WECHAT_PENDING_TRANSFER_STATUS ||
        withoutPunctuation in wechatPendingRefundNoticeParts
    ) withoutPunctuation else control
}
