package com.smartledger.prototype

import java.security.MessageDigest
import java.text.Normalizer
import java.util.UUID

internal const val UNKNOWN_FUNDING_METHOD = "UNKNOWN_METHOD"

data class PaymentCandidate(
    val amountMinor: Long,
    val merchant: String,
    val channel: String,
    val paidAtMillis: Long,
    val fingerprint: String,
    val simulated: Boolean = false,
    val fundingHint: String = "",
    val direction: String = "EXPENSE",
    val eventKind: String = "PAYMENT",
    val reviewRequired: Boolean = false,
    val fromCheckoutScreen: Boolean = false,
)

object PaymentRecognition {
    private const val WECHAT = "com.tencent.mm"
    private const val WECHAT_PAYMENT_TITLE = "微信支付"
    private const val WECHAT_COMPACT_PREFIX = """已支付[ \u00A0\u3000]*[¥￥][ \u00A0\u3000]*"""
    private const val ALIPAY = "com.eg.android.AlipayGphone"
    private const val ALIPAY_TRANSACTION_TITLE = "交易提醒"
    private const val FIVE_MINUTES_MILLIS = 5 * 60 * 1000L
    private const val MAX_NOTIFICATION_LENGTH = 512
    private const val YUAN_AMOUNT = """(?:0|[1-9][0-9]{0,7})(?:\.[0-9]{1,2})?"""
    private const val ALIPAY_REMINDER_AMOUNT = """(?:[1-9][0-9]{0,2}(?:,[0-9]{3}){1,2}|0|[1-9][0-9]{0,7})(?:\.[0-9]{1,2})?"""

    private const val AMOUNT_LABEL = "支付金额|付款金额|消费金额|交易金额|扣费金额|扣款金额|金额"
    private const val MERCHANT_LABEL = "商户名称|收款商户|商户"
    private const val TRANSACTION_LABEL = "支付单号|交易单号|交易号"
    private const val METHOD_LABEL = "付款方式|支付方式"
    private const val SHORT_CNY_AMOUNT = """(?:[¥￥][ \u00A0\u3000]*($YUAN_AMOUNT)|($YUAN_AMOUNT)[ \u00A0\u3000]*元)"""
    private const val STATUS = "支付成功|付款成功|消费成功"
    private const val FOOTER = "(?:点击)?(?:查看详情|查看账单(?:详情)?|查看交易详情|查看支付详情)"
    private const val DEBIT_STATUS = """(?:您|你)?(?:本次)?(?:已(?:成功)?(?:自动|免密)?扣[费款]|(?:已完成|成功)扣[费款]|(?:自动|免密)?扣[费款](?:成功|已完成))"""

    private val successfulTitles = mapOf(
        WECHAT to setOf("微信支付成功"),
        ALIPAY to setOf("支付宝支付成功", "支付宝付款成功"),
    )
    private val providerTitles = mapOf(
        WECHAT to setOf("微信支付凭证", WECHAT_PAYMENT_TITLE),
        ALIPAY to setOf(
            "支付宝", "支付宝支付", "支付宝付款", "支付宝支付凭证",
            "花呗", "花呗支付", "花呗付款", "花呗消费", "花呗支付成功", "花呗付款成功",
        ),
    )
    private val wechatUnreadPayment = Regex("""\[[1-9][0-9]{0,5}条\]微信支付[:：][ \u00A0\u3000]*(.+)""")
    private val debitHeadings = mapOf(
        WECHAT to setOf(WECHAT_PAYMENT_TITLE, "微信支付凭证", "微信支付扣费提醒", "微信支付扣款提醒"),
        ALIPAY to setOf(
            "支付宝", "支付宝支付", "支付宝支付凭证", ALIPAY_TRANSACTION_TITLE,
            "支付宝扣款提醒", "扣款提醒", "扣费提醒", "自动扣款通知", "自动扣费通知",
        ),
    )
    private val debitReceiptPrefixes = mapOf(
        WECHAT to Regex("""^(?:\[[1-9][0-9]{0,5}条\][ \t]*)?微信支付[ \t]*[:：][ \t]*"""),
        ALIPAY to Regex("""^(?:\[支付宝\]|【支付宝】|支付宝(?:支付)?[ \t]*[:：])[ \t]*"""),
    )
    private val debitOpening = Regex("""^$DEBIT_STATUS(?=$|[\s:：,，。!！¥￥0-9])""")
    private val debitStandalone = Regex("""$DEBIT_STATUS[。!！:：]?""")
    private val debitWithAmount = Regex(
        """$DEBIT_STATUS[ \t]*(?:[:：,，][ \t]*)?(?:[¥￥][ \t]*($ALIPAY_REMINDER_AMOUNT)(?:[ \t]*元)?|($ALIPAY_REMINDER_AMOUNT)[ \t]*元)[。!！]?""",
    )
    private val wechatCompactPrefix = Regex(WECHAT_COMPACT_PREFIX)
    private val wechatCompactAmount = Regex("""$WECHAT_COMPACT_PREFIX($YUAN_AMOUNT)""")
    private val alipayCompactAmount = Regex(
        """(?:已支付|你已成功支付|(?:$STATUS)[ \u00A0\u3000]*[:：])[ \u00A0\u3000]*$SHORT_CNY_AMOUNT[。]?""",
    )
    private val alipayHuabeiCompactAmount = Regex(
        """(?:已使用(?:蚂蚁)?花呗支付|使用(?:蚂蚁)?花呗支付成功[：:]?)[ \u00A0\u3000]*$SHORT_CNY_AMOUNT[。]?""",
    )
    private val alipayReminderExpense = Regex(
        """(?:你|您)有一笔[ \t]*($ALIPAY_REMINDER_AMOUNT)[ \t]*元的支出(?=$|[\s,，。.!！;；:：…])""",
    )
    private val alipayReminderStatementBreak = Regex("""[。!！;；\r\n]+|(?<!\.)\.(?![0-9.])""")
    private val alipayReminderClauseBreak = Regex("""[，,](?![0-9])""")
    private val alipayReminderAnotherReceipt = Regex(
        """(?:同时|此外|另外)?[ \t]*(?:(?:你|您)(?:另|还|又)?有|另有|还有|又有|另外|另)?一笔[ \t]*(?:$ALIPAY_REMINDER_AMOUNT)[ \t]*元的?(?:支出|收入|转入|转出)""",
    )
    private val alipayReminderStatusConflict = Regex(
        """(?:(?:本次|此笔|该笔|这笔)?(?:交易状态|订单状态|支付状态|付款状态|交易|订单|付款|支付|支出)?[ \t]*[:：]?[ \t]*)""" +
            """(?:已退款|退款(?:成功|到账|中)|已退回|(?:已|被)取消|未支付|待支付|未付款|待付款|支付中|付款中|""" +
            """支付失败|付款失败|未完成|尚未(?:完成|支付|付款)|正在处理|处理失败|交易关闭)(?=$|[\s:：¥￥0-9]|请|了)""",
    )
    private val alipayReminderAmountField = Regex(
        """(?:实付|支付|付款|交易|扣款|支出)金额[ \t]*[:：][ \t]*(?:[¥￥][ \t]*)?($ALIPAY_REMINDER_AMOUNT)(?:[ \t]*元)?""",
    )
    private val alipayReminderMethodField = Regex("""(?:$METHOD_LABEL|交易方式|扣款方式)[ \t]*[:：][ \t]*(.{1,48})""")
    private val alipayReminderCompletedHuabei = Regex(
        """(?:(?:本次|此笔|该笔|这笔)(?:交易|支出)?[ \t]*(?:已)?使用|已(?:成功)?使用|已通过)(?:蚂蚁)?花呗支付(?:成功)?(?:[ \t]*[，,].*)?|使用(?:蚂蚁)?花呗支付成功""",
    )
    private val alipayReminderShorthandHuabei = Regex(
        """使用(?:蚂蚁)?花呗支付(?:[ \t]*[，,][ \t]*确认收货的(?:订单.*|订(?:…|\.{3})))?""",
    )
    private val alipayReminderOfferContinuation = Regex(
        """(?:即|就|还)?(?:可|能)(?:领取|领|得|立减|减|返|享)|有机会|即可获得|可以(?:领取|领|得|参加)""",
    )
    private val standaloneStatus = Regex("""(?:$STATUS)[。！!：:]?""")
    private val statusWithFields = Regex(
        """(?:$STATUS)(?:[ \t]*[：:，,；;。！!][ \t]*|[ \t]+)(?=(?:$AMOUNT_LABEL|$MERCHANT_LABEL|$TRANSACTION_LABEL|$METHOD_LABEL)[ \t]*[：:])(.+)""",
    )
    private val fieldSeparator = Regex(
        """[ \t]*[，,；;。][ \t]*(?=(?:$AMOUNT_LABEL|$MERCHANT_LABEL|$TRANSACTION_LABEL|$METHOD_LABEL)[ \t]*[：:]|(?:$FOOTER)[。]?$)""",
    )
    private val amountPrefix = Regex("""(?:$AMOUNT_LABEL)[ \t]*[：:]""")
    private val amountLine = Regex(
        """(?:$AMOUNT_LABEL)[ \t]*[：:][ \t]*(?:[¥￥][ \t]*($YUAN_AMOUNT)|($YUAN_AMOUNT)[ \t]*元)[。]?""",
    )
    private val merchantLine = Regex("""(?:$MERCHANT_LABEL)[ \t]*[：:][ \t]*(.{1,48})""")
    private val transactionLine = Regex("""(?:$TRANSACTION_LABEL)[ \t]*[：:][ \t]*([A-Za-z0-9_-]{8,64})[。]?""")
    private val footerLine = Regex("""(?:$FOOTER)[。]?""")
    private val methodLine = Regex("""(?:$METHOD_LABEL)[ \t]*[：:][ \t]*(.{1,48})""")
    private val cardMethod = Regex(
        """[\p{L} ]{0,20}(?:银行卡|借记卡|储蓄卡|信用卡)[ \t]*(?:\([ \t]*(?:尾号[：:]?[ \t]*)?([0-9]{4})[ \t]*\)|（[ \t]*(?:尾号[：:]?[ \t]*)?([0-9]{4})[ \t]*）|尾号[：:]?[ \t]*([0-9]{4}))""",
    )
    private val otherAmount = Regex("""[¥￥]|[0-9][ \t]*元""")
    private val otherIntent = Regex("""退款|退回|退货|转账|收款成功|收款到账|充值|提现|还款|结清|逾期|待支付|未支付|支付中|支付失败""")

    private enum class CompletedReceiptKind(val direction: String, val eventKind: String, status: String) {
        ALIPAY_INCOME("INCOME", "PAYMENT", "(?:(?:你|您)已(?:成功)?收款|(?:支付宝)?收款(?:成功|到账)|(?:你|您)已收到(?:一笔)?付款)"),
        ALIPAY_EXPENSE("EXPENSE", "PAYMENT", "(?:(?:你|您)已(?:成功)?(?:支付|付款)|(?:支付宝)?(?:支付|付款|消费)成功)"),
        WECHAT_TRANSFER_INCOME("INCOME", "TRANSFER", "(?:(?:微信)?转账(?:已到账|到账|已收款|收款成功)|(?:你|您)已(?:成功)?收取(?:一笔)?转账|(?:你|您)已(?:成功)?收款)"),
        WECHAT_TRANSFER_EXPENSE("EXPENSE", "TRANSFER", "(?:对方已收款|(?:微信)?转账已转出|(?:你|您)已成功转出)"),
        WECHAT_PACKET_INCOME("INCOME", "RED_PACKET", "(?:(?:微信)?红包(?:已到账|到账|已领取|领取成功)|(?:你|您)?(?:已(?:成功)?领取|成功领取)(?:一[个份笔])?(?:微信)?红包)"),
        WECHAT_PACKET_EXPENSE("EXPENSE", "RED_PACKET", "(?:(?:微信)?红包发送成功|(?:你|您)?已成功发送(?:一[个份笔])?(?:微信)?红包)");

        val opening = Regex(
            """$status(?:[ \t]*[:：]?[ \t]*(?:[¥￥][ \t]*($ALIPAY_REMINDER_AMOUNT)[ \t]*元?|($ALIPAY_REMINDER_AMOUNT)[ \t]*元))?""",
        )
    }
    private val alipayReceiptKinds = listOf(CompletedReceiptKind.ALIPAY_INCOME, CompletedReceiptKind.ALIPAY_EXPENSE)
    private val wechatReceiptKinds = listOf(
        CompletedReceiptKind.WECHAT_TRANSFER_INCOME, CompletedReceiptKind.WECHAT_TRANSFER_EXPENSE,
        CompletedReceiptKind.WECHAT_PACKET_INCOME, CompletedReceiptKind.WECHAT_PACKET_EXPENSE,
    )
    private val alipayReceiptHeadings = setOf(
        "支付宝", "支付宝收款", "支付宝收款成功", "收款提醒", "收款成功", "收款到账", "到账通知",
        ALIPAY_TRANSACTION_TITLE,
    )
    private val wechatReceiptHeadings = setOf(
        WECHAT_PAYMENT_TITLE, "微信支付凭证", "微信转账", "微信红包",
        "转账到账通知", "转账收款通知", "红包到账通知", "红包领取通知",
    )
    private val receiptLineBreak = Regex("""[。!！;；\r\n]+|[,，](?![0-9])|(?<!\.)\.(?![0-9.])""")
    private val receiptAmountField = Regex(
        """(?:收款金额|到账金额|转账金额|红包金额|$AMOUNT_LABEL)[ \t]*[:：][ \t]*[¥￥]?[ \t]*($ALIPAY_REMINDER_AMOUNT)[ \t]*元?""",
    )
    private val receiptCurrencyAmount = Regex(
        """(?:[¥￥][ \t]*($ALIPAY_REMINDER_AMOUNT)[ \t]*元?|($ALIPAY_REMINDER_AMOUNT)[ \t]*元)""",
    )
    private val alipayCredited = Regex(
        """(?:款项|资金)?已(?:转入|存入)(?:支付宝)?余额(?:[ \t]+做生意收钱提现免费[ \t]*>>)?""",
    )
    private val wechatCredited = Regex("""(?:款项|资金)?已(?:转入|存入)(?:微信)?零钱""")
    private val receiptAuxiliaryField = Regex(
        """(?:付款方|收款方|转账方|付款时间|收款时间|到账时间|领取时间|转账时间|交易时间)[ \t]*[:：][ \t]*(.{1,48})""",
    )
    private val offerOrReceiptConflict = Regex(
        """退款|退回|未(?:到账|收款|领取|付款)|待(?:确认|收款|领取|付款)|失败|取消|邀请|优惠|抽奖|领取奖励""",
    )

    private val receiptAmountLabels = Regex("""(?:收款金额|到账金额|转账金额|红包金额|$AMOUNT_LABEL)[ \t]*[:：]""")

    private sealed interface BodyResult {
        data class Matched(
            val amountMinor: Long,
            val merchant: String,
            val transactionId: String?,
            val fundingHint: String = "",
            val reviewRequired: Boolean = false,
            val direction: String = "EXPENSE",
            val eventKind: String = "PAYMENT",
        ) : BodyResult
        enum class Rejected(val reason: String) : BodyResult {
            Status("未确认成功状态"),
            Amount("金额缺失或不明确"),
            Format("格式未匹配"),
            Contradiction("通知包含互相矛盾的交易信息"),
        }
    }

    /**
     * Matches only the currently supported structured success formats.
     * Live notifications may omit fields or use a format outside these patterns.
     */
    fun fromNotification(
        packageName: String,
        title: String,
        text: String,
        notificationKey: String,
        postedAtMillis: Long,
    ): PaymentCandidate? =
        recognizeNotification(packageName, title, text, notificationKey, postedAtMillis, messageOnly = false)

    /** Chat content is editable. Only exact receipt layouts and app-style money markers qualify for review. */
    fun fromMoneyMessage(
        packageName: String,
        title: String,
        text: String,
        notificationKey: String,
        postedAtMillis: Long,
        sender: String? = null,
    ): PaymentCandidate? =
        recognizeNotification(packageName, title, text, notificationKey, postedAtMillis, messageOnly = true, receiptSender = sender)

    /** Messaging and group summaries may carry a provider receipt, but cannot use loose text matching. */
    internal fun fromAutomaticDebit(
        packageName: String,
        title: String,
        text: String,
        notificationKey: String,
        postedAtMillis: Long,
        sender: String? = null,
    ): PaymentCandidate? =
        recognizeNotification(
            packageName, title, text, notificationKey, postedAtMillis,
            messageOnly = false, debitOnly = true, debitSender = sender,
        )

    private fun recognizeNotification(
        packageName: String,
        title: String,
        text: String,
        notificationKey: String,
        postedAtMillis: Long,
        messageOnly: Boolean,
        debitOnly: Boolean = false,
        debitSender: String? = null,
        receiptSender: String? = null,
    ): PaymentCandidate? {
        val channel = PaymentSources.channel(packageName) ?: return null
        if (postedAtMillis <= 0 || title.length > 64 || text.length > MAX_NOTIFICATION_LENGTH) return null
        if (messageOnly && installmentFundingForSource(packageName) != null) return null

        val debit = if (messageOnly) null else parseAutomaticDebit(packageName, title, text, debitSender)
        val parsed = debit ?: if (debitOnly) return null else {
            val ordinary = parseBody(packageName, title, text)
            if (ordinary is BodyResult.Matched || ordinary == BodyResult.Rejected.Contradiction) {
                ordinary
            } else {
                when (val receipt = parseCompletedReceipt(packageName, title, text, messageOnly, receiptSender)) {
                    null -> ordinary
                    is BodyResult.Rejected -> return null
                    is BodyResult.Matched -> receipt
                }
            }
        }
        if (parsed == BodyResult.Rejected.Contradiction) return null
        val strict = parsed as? BodyResult.Matched
        if (debitOnly && strict == null) return null
        val evidence = if (strict == null) {
            detectMoneyEvidence(packageName, title, text, messageOnly)?.takeUnless {
                (packageName == WECHAT && it.eventKind != "PAYMENT") ||
                    (packageName == ALIPAY && it.direction != "EXPENSE")
            } ?: return null
        } else {
            null
        }
        val amountMinor = strict?.amountMinor ?: checkNotNull(evidence).amountMinor
        val merchant = strict?.merchant.orEmpty()
        val eventKind = strict?.eventKind ?: checkNotNull(evidence).eventKind
        val direction = strict?.direction ?: checkNotNull(evidence).direction
        val transactionId = strict?.transactionId
        val fingerprint = if (transactionId != null) {
            fingerprint("transaction", packageName, transactionId)
        } else {
            if (notificationKey.isBlank()) return null
            // Limit collisions if Android reuses a notification slot for a later event.
            val timeBucket = postedAtMillis / FIVE_MINUTES_MILLIS
            when {
                eventKind != "PAYMENT" ->
                    fingerprint("notification", packageName, notificationKey, eventKind, amountMinor.toString(), timeBucket.toString())
                direction == "INCOME" ->
                    fingerprint("notification", packageName, notificationKey, direction, amountMinor.toString(), timeBucket.toString())
                else ->
                    fingerprint("notification", packageName, notificationKey, amountMinor.toString(), merchant, timeBucket.toString())
            }
        }
        val fundingHint = when {
            strict != null && direction == "INCOME" -> strict.fundingHint
            messageOnly || direction != "EXPENSE" -> ""
            strict != null -> strict.fundingHint
            else -> fallbackFundingHint(packageName, text).takeUnless {
                isInstallmentFunding(it) && (amountMinor == 0L || eventKind != "PAYMENT")
            }.orEmpty()
        }
        return PaymentCandidate(
            amountMinor, merchant, channel, postedAtMillis, fingerprint,
            fundingHint = fundingHint.ifEmpty {
                // A stated but unmapped funding method must never become a channel balance.
                if (text.lineSequence().flatMap { fieldSeparator.splitToSequence(it) }
                        .any { methodLine.matches(it.trim()) }) UNKNOWN_FUNDING_METHOD else ""
            },
            direction = direction,
            eventKind = eventKind,
            reviewRequired = strict == null || strict.reviewRequired || messageOnly,
        )
    }

    private fun fallbackFundingHint(packageName: String, text: String): String =
        text.lineSequence().flatMap { fieldSeparator.splitToSequence(it) }
            .mapNotNull { methodLine.matchEntire(it.trim())?.groupValues?.get(1) }
            .toList().singleOrNull()?.let { fundingFromMethod(packageName, it) }.orEmpty()

    /** Returns a fixed status for diagnostics without reporting any notification values. */
    fun rejectionReason(packageName: String, title: String, text: String): String =
        ((parseAutomaticDebit(packageName, title, text, null)
            ?: parseCompletedReceipt(packageName, title, text, messageOnly = false, sender = null)
            ?: parseBody(packageName, title, text)) as? BodyResult.Rejected)?.reason
            ?: BodyResult.Rejected.Format.reason

    internal fun hasConflictingReceiptLayout(packageName: String, title: String, text: String): Boolean =
        parseCompletedReceipt(packageName, title, text, messageOnly = false, sender = null) ==
            BodyResult.Rejected.Contradiction

    private fun parseCompletedReceipt(
        packageName: String,
        title: String,
        text: String,
        messageOnly: Boolean,
        sender: String?,
    ): BodyResult? {
        val (kinds, providerHeadings) = when (packageName) {
            ALIPAY -> alipayReceiptKinds to alipayReceiptHeadings
            WECHAT -> wechatReceiptKinds to wechatReceiptHeadings
            else -> return null
        }
        if (messageOnly && (sender == null || sender.trim() !in providerHeadings)) return null
        val heading = normalizeReceiptText(title).trimEnd('.', '。', '!', '！')
        val headingOpening = receiptOpening(kinds, heading)
        if (headingOpening == null && heading !in providerHeadings) return null
        val body = normalizeReceiptText(text)
        val fields = receiptLineBreak.split(body).map(String::trim).filter(String::isNotEmpty)
        val bodyOpening = fields.firstOrNull()?.let { receiptOpening(kinds, it) }
        val kind = headingOpening?.first ?: bodyOpening?.first ?: return null
        if (headingOpening != null && bodyOpening != null && bodyOpening.first != kind) {
            return BodyResult.Rejected.Contradiction
        }
        val remainder = if (bodyOpening != null) fields.drop(1) else fields
        val amounts = listOfNotNull(headingOpening?.second, bodyOpening?.second).toMutableSet()
        val transactionIds = mutableSetOf<String>()
        val hints = mutableSetOf<String>()
        var merchant = ""
        for ((index, field) in remainder.withIndex()) {
            val amount = receiptAmountField.matchEntire(field)?.groupValues?.get(1)
                ?: receiptCurrencyAmount.matchEntire(field)?.groupValues?.drop(1)?.first(String::isNotEmpty)
            val transaction = transactionLine.matchEntire(field)?.groupValues?.get(1)
            val payee = merchantLine.matchEntire(field)?.groupValues?.get(1)
            val method = methodLine.matchEntire(field)?.groupValues?.get(1)
            when {
                amount != null -> amounts.add(toMinorUnits(amount.replace(",", "")))
                transaction != null -> transactionIds.add(transaction)
                kind == CompletedReceiptKind.ALIPAY_INCOME && alipayCredited.matches(field) -> hints.add("ALIPAY_BALANCE")
                kind.direction == "INCOME" && packageName == WECHAT && wechatCredited.matches(field) -> hints.add("WECHAT_BALANCE")
                kind.direction == "EXPENSE" && method != null ->
                    hints.add(fundingFromMethod(packageName, method) ?: return BodyResult.Rejected.Contradiction)
                kind.direction == "EXPENSE" && payee != null && merchant.isEmpty() && isReceiptFieldValue(payee) -> merchant = payee
                receiptAuxiliaryField.matchEntire(field)?.groupValues?.get(1)?.let(::isReceiptFieldValue) == true -> Unit
                index == remainder.lastIndex && footerLine.matches(field) -> Unit
                receiptAmountLabels.containsMatchIn(field) || otherAmount.containsMatchIn(field) ||
                    offerOrReceiptConflict.containsMatchIn(field) -> return BodyResult.Rejected.Contradiction
                else -> return BodyResult.Rejected.Format
            }
        }
        if (amounts.size > 1 || transactionIds.size > 1 || hints.size > 1) return BodyResult.Rejected.Contradiction
        val amountMinor = amounts.singleOrNull()?.takeIf { it > 0 } ?: return BodyResult.Rejected.Amount
        // “已收款” alone also appears in ordinary merchant receipts and can be typed in chat.
        if (kind == CompletedReceiptKind.WECHAT_TRANSFER_INCOME &&
            listOf(heading, fields.firstOrNull().orEmpty()).none { "转账" in it } &&
            "WECHAT_BALANCE" !in hints
        ) return BodyResult.Rejected.Contradiction
        return BodyResult.Matched(
            amountMinor = amountMinor,
            merchant = merchant,
            transactionId = transactionIds.singleOrNull(),
            fundingHint = hints.singleOrNull().orEmpty(),
            direction = kind.direction,
            eventKind = kind.eventKind,
        )
    }

    private fun receiptOpening(kinds: List<CompletedReceiptKind>, text: String): Pair<CompletedReceiptKind, Long?>? {
        for (kind in kinds) {
            val match = kind.opening.matchEntire(text) ?: continue
            val amount = match.groupValues[1].ifEmpty { match.groupValues[2] }
            return kind to amount.takeIf(String::isNotEmpty)?.let { toMinorUnits(it.replace(",", "")) }
        }
        return null
    }

    private fun normalizeReceiptText(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKC).trim()

    private fun isReceiptFieldValue(value: String): Boolean =
        value.isNotBlank() && value.none(::isInvisibleControl) &&
            !otherAmount.containsMatchIn(value) && !offerOrReceiptConflict.containsMatchIn(value)

    private fun parseAutomaticDebit(packageName: String, title: String, text: String, sender: String?): BodyResult? {
        val providerHeadings = debitHeadings[packageName] ?: return null
        if (title.length > 64 || text.length > MAX_NOTIFICATION_LENGTH) return null
        val heading = Normalizer.normalize(title, Normalizer.Form.NFKC).trim()
        val body = Normalizer.normalize(text, Normalizer.Form.NFKC).trim()
        val prefix = debitReceiptPrefixes.getValue(packageName).find(body)
        val receipt = body.removePrefix(prefix?.value.orEmpty())
        if (!debitOpening.containsMatchIn(receipt)) return null

        val providerSender = sender?.trim()?.takeIf(String::isNotBlank)
        val providerIdentity = if (providerSender != null) {
            providerSender in providerHeadings
        } else {
            heading in providerHeadings ||
                (packageName == WECHAT && heading == "微信" && prefix?.value?.startsWith('[') == true)
        }
        if (!providerIdentity) return BodyResult.Rejected.Contradiction

        val lines = receipt.lineSequence()
            .flatMap { fieldSeparator.splitToSequence(it) }
            .map(String::trim).filter(String::isNotEmpty).toList()
        val opening = lines.first()
        val compact = debitWithAmount.matchEntire(opening)
        var remaining = lines.drop(1)
        val amountField = if (compact != null) {
            val digits = compact.groupValues[1].ifEmpty { compact.groupValues[2] }.replace(",", "")
            val amount = toMinorUnits(digits)
            remaining = remaining.filterNot { line ->
                amountLine.matchEntire(line)?.let { labeled ->
                    toMinorUnits(labeled.groupValues[1].ifEmpty { labeled.groupValues[2] }) == amount
                } ?: false
            }
            listOf("支付金额：¥$digits")
        } else {
            if (!debitStandalone.matches(opening)) return BodyResult.Rejected.Contradiction
            emptyList()
        }
        val structured = (listOf("支付成功") + amountField + remaining).joinToString("\n")
        val receiptTitle = if (packageName == WECHAT) "微信支付凭证" else "支付宝支付凭证"
        return (parseBody(packageName, receiptTitle, structured) as? BodyResult.Matched)
            ?: BodyResult.Rejected.Contradiction
    }

    private fun parseBody(packageName: String, title: String, text: String): BodyResult {
        if (title.length > 64 || text.length > MAX_NOTIFICATION_LENGTH) return BodyResult.Rejected.Format
        val installmentFunding = installmentFundingForSource(packageName)
        if (installmentFunding != null) {
            val evidence = detectInstallmentExpense(installmentFunding, title, text)
                ?: return BodyResult.Rejected.Status
            val transactionId = text.lineSequence()
                .flatMap { fieldSeparator.splitToSequence(it) }
                .mapNotNull { transactionLine.matchEntire(it.trim())?.groupValues?.get(1) }
                .distinct().toList().singleOrNull()
            return BodyResult.Matched(
                amountMinor = evidence.amountMinor,
                merchant = "",
                transactionId = transactionId,
                fundingHint = if (evidence.amountConflict) "" else installmentFunding,
                reviewRequired = evidence.amountMinor == 0L,
            )
        }
        if (packageName == ALIPAY && title.trim() == ALIPAY_TRANSACTION_TITLE) {
            return parseAlipayTransactionReminder(text) ?: BodyResult.Rejected.Format
        }
        val heading = title.trim()
        val headingConfirmsSuccess = successfulTitles[packageName]?.contains(heading) == true
        if (!headingConfirmsSuccess && providerTitles[packageName]?.contains(heading) != true) {
            return BodyResult.Rejected.Status
        }
        if ((packageName == WECHAT && title == WECHAT_PAYMENT_TITLE) || packageName == ALIPAY) {
            parseCompactBody(packageName, text)?.let { return it }
        }

        val lines = text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        val firstLine = lines.firstOrNull().orEmpty()
        val inlineFields = statusWithFields.matchEntire(firstLine)?.groupValues?.get(1)
        val hasStandaloneStatus = standaloneStatus.matches(firstLine)
        if (!headingConfirmsSuccess && !hasStandaloneStatus && inlineFields == null) {
            return BodyResult.Rejected.Status
        }
        val bodyLines = when {
            inlineFields != null -> listOf(inlineFields) + lines.drop(1)
            hasStandaloneStatus -> lines.drop(1)
            else -> lines
        }
        val fields = bodyLines.flatMap { fieldSeparator.split(it) }.map(String::trim)
        val amounts = fields.filter { amountPrefix.containsMatchIn(it) }
        val amount = amounts.singleOrNull()?.let(amountLine::matchEntire) ?: return BodyResult.Rejected.Amount
        val value = amount.groupValues[1].ifEmpty { amount.groupValues[2] }
        val amountMinor = toMinorUnits(value)
        if (amountMinor == 0L) return BodyResult.Rejected.Amount

        var merchant: String? = null
        var transactionId: String? = null
        var fundingHint: String? = null
        for ((index, field) in fields.withIndex()) {
            if (field == amount.value) continue
            val payee = merchantLine.matchEntire(field)
            val transaction = transactionLine.matchEntire(field)
            val method = methodLine.matchEntire(field)
            when {
                payee != null && merchant == null -> {
                    val name = payee.groupValues[1].trim()
                    if (name.isBlank() || name.any(::isInvisibleControl) || otherIntent.containsMatchIn(name)) {
                        return BodyResult.Rejected.Format
                    }
                    if (otherAmount.containsMatchIn(name)) return BodyResult.Rejected.Amount
                    merchant = name
                }
                transaction != null && transactionId == null -> transactionId = transaction.groupValues[1]
                method != null && fundingHint == null -> {
                    fundingHint = fundingFromMethod(packageName, method.groupValues[1])
                        ?: return BodyResult.Rejected.Format
                }
                index == fields.lastIndex && footerLine.matches(field) -> Unit
                else -> return BodyResult.Rejected.Format
            }
        }
        return BodyResult.Matched(amountMinor, merchant.orEmpty(), transactionId, fundingHint.orEmpty())
    }

    private fun parseAlipayTransactionReminder(text: String): BodyResult? {
        val body = Normalizer.normalize(text.trim(), Normalizer.Form.NFKC)
        val receipt = alipayReminderExpense.matchAt(body, 0)
            ?: return BodyResult.Rejected.Contradiction.takeIf { alipayReminderExpense.containsMatchIn(body) }
        val amountMinor = toMinorUnits(receipt.groupValues[1].replace(",", ""))
        if (amountMinor == 0L) return BodyResult.Rejected.Contradiction

        // Only the opening expense carries an amount. Inspect the remaining clauses for actual
        // receipt evidence without interpreting amounts or wording embedded in an offer.
        val tail = body.substring(receipt.range.last + 1).trimStart { char ->
            char.isWhitespace() || char in ",，。.!！;；:：…"
        }
        val statements = alipayReminderStatementBreak.split(tail).map(String::trim).filter(String::isNotEmpty)
        val clauses = statements.flatMap { statement -> alipayReminderClauseBreak.split(statement).map(String::trim) }
        if (clauses.any { clause ->
                alipayReminderAnotherReceipt.matchAt(clause, 0) != null ||
                    alipayReminderStatusConflict.matchAt(clause.removePrefix("确认收货的"), 0) != null ||
                    alipayReminderAmountField.matchEntire(clause)?.groupValues?.get(1)?.let {
                        toMinorUnits(it.replace(",", "")) != amountMinor
                    } == true
            }
        ) return BodyResult.Rejected.Contradiction

        val methodHints = statements.mapIndexedNotNull { index, statement ->
            val methodField = alipayReminderMethodField.matchEntire(alipayReminderClauseBreak.split(statement, limit = 2).first())
            when {
                methodField != null -> fundingFromMethod(ALIPAY, methodField.groupValues[1]).orEmpty()
                alipayReminderCompletedHuabei.matches(statement) -> "HUABEI"
                alipayReminderShorthandHuabei.matches(statement) &&
                    alipayReminderOfferContinuation.matchAt(statements.getOrNull(index + 1).orEmpty(), 0) == null -> "HUABEI"
                else -> null
            }
        }.distinct()
        return BodyResult.Matched(
            amountMinor, merchant = "", transactionId = null, fundingHint = methodHints.singleOrNull().orEmpty(),
        )
    }

    private fun parseCompactBody(packageName: String, text: String): BodyResult? {
        val parts = text.lineSequence().flatMap { fieldSeparator.splitToSequence(it) }.toList()
        val first = parts.firstOrNull().orEmpty()
        val block = if (packageName == WECHAT) {
            // Android may deliver WeChat's unread-count prefix even when the card hides it.
            wechatUnreadPayment.matchEntire(first)?.groupValues?.get(1) ?: first
        } else {
            first
        }
        val huabei = if (packageName == ALIPAY) {
            alipayHuabeiCompactAmount.matchEntire(block)
        } else {
            null
        }
        val ordinary = when {
            packageName == WECHAT -> wechatCompactAmount.matchEntire(block)
            else -> alipayCompactAmount.matchEntire(block)
        }
        val amount = huabei ?: ordinary
        if (amount == null) {
            if (packageName == WECHAT && (block == "已支付" || wechatCompactPrefix.matchAt(block, 0) != null)) {
                return BodyResult.Rejected.Amount
            }
            return null
        }

        val value = amount.groupValues.drop(1).first(String::isNotEmpty)
        val amountMinor = toMinorUnits(value)
        if (amountMinor == 0L) return BodyResult.Rejected.Amount

        val embeddedHint = if (huabei != null) "HUABEI" else ""
        val methodHint = when (parts.size) {
            1 -> ""
            2 -> {
                val method = methodLine.matchEntire(parts[1].trim()) ?: return BodyResult.Rejected.Format
                fundingFromMethod(packageName, method.groupValues[1]) ?: return BodyResult.Rejected.Format
            }
            else -> return BodyResult.Rejected.Format
        }
        val hint = when {
            embeddedHint.isBlank() -> methodHint
            parts.size == 1 || methodHint == embeddedHint -> embeddedHint
            else -> ""
        }
        return BodyResult.Matched(amountMinor, merchant = "", transactionId = null, fundingHint = hint)
    }

    /** Null means the labeled field is unsafe or malformed; blank means a valid but unknown method. */
    internal fun fundingFromMethod(packageName: String, value: String): String? {
        val method = value.trim().removeSuffix("。").trimEnd()
        if (method.isBlank() || method.any(::isInvisibleControl) ||
            otherAmount.containsMatchIn(method) || otherIntent.containsMatchIn(method)
        ) return null

        installmentFundingFromMethod(method)?.let { return it }
        val card = cardMethod.matchEntire(method)
        if (card != null) return "CARD:" + card.groupValues.drop(1).first(String::isNotEmpty)
        return when (packageName) {
            ALIPAY -> when (method) {
                "花呗", "蚂蚁花呗" -> "HUABEI"
                "余额", "支付宝余额" -> "ALIPAY_BALANCE"
                "余额宝" -> "YUEBAO"
                else -> ""
            }
            WECHAT -> when (method) {
                "零钱", "微信零钱", "微信余额", "微信支付余额" -> "WECHAT_BALANCE"
                else -> ""
            }
            else -> ""
        }
    }

    private fun toMinorUnits(value: String): Long {
        val yuan = value.substringBefore('.').toLong()
        val cents = value.substringAfter('.', "").padEnd(2, '0').toLong()
        return yuan * 100 + cents
    }

    fun simulation(): PaymentCandidate {
        val simulationKey = "simulation:${UUID.randomUUID()}"
        val parsed = checkNotNull(
            fromNotification(
                WECHAT, WECHAT_PAYMENT_TITLE, "[2条]微信支付: 已支付¥12.80",
                simulationKey, System.currentTimeMillis(),
            ),
        )
        return parsed.copy(merchant = "示例咖啡店", fingerprint = simulationKey, simulated = true)
    }

    private fun fingerprint(kind: String, vararg parts: String): String {
        val encoded = parts.joinToString("") { part -> "${part.length}:$part" }
        val digest = MessageDigest.getInstance("SHA-256").digest("$kind:$encoded".toByteArray(Charsets.UTF_8))
        val hex = "0123456789abcdef"
        return buildString {
            append(kind)
            append(':')
            for (byte in digest) {
                val value = byte.toInt() and 0xff
                append(hex[value shr 4])
                append(hex[value and 0x0f])
            }
        }
    }

    private fun isInvisibleControl(char: Char): Boolean =
        char.isISOControl() || Character.getType(char) == Character.FORMAT.toInt()
}

internal fun suggestCategory(merchant: String): String {
    val specific = specificCategoryKeywords.filterValues { words -> words.any(merchant::contains) }
    if (specific.isNotEmpty()) return specific.keys.singleOrNull() ?: "其他"
    val matches = categoryKeywords.filterValues { words -> words.any(merchant::contains) }
    return matches.keys.singleOrNull() ?: "其他"
}

private val specificCategoryKeywords = mapOf(
    "外卖" to listOf("美团外卖", "饿了么"),
    "咖啡茶饮" to listOf("咖啡", "奶茶", "茶饮"),
    "买菜生鲜" to listOf("买菜", "朴朴", "叮咚买菜"),
    "打车网约" to listOf("滴滴出行", "出租车", "网约车"),
    "火车高铁" to listOf("12306", "铁路客票", "高铁"),
    "加油充电" to listOf("加油站", "充电桩", "充电站"),
    "停车过路" to listOf("停车费", "停车场", "通行费"),
    "水电燃气" to listOf("水费", "电费", "燃气费"),
    "话费宽带" to listOf("话费充值", "宽带续费"),
    "看病门诊" to listOf("挂号费", "门诊缴费"),
    "买药保健" to listOf("药房", "药店"),
    "电影演出" to listOf("电影院", "电影票", "演唱会门票"),
    "酒店住宿" to listOf("酒店", "宾馆", "民宿"),
    "快递邮寄" to listOf("顺丰速运", "邮政速递", "快递运费"),
)

private val categoryKeywords = mapOf(
    "餐饮" to listOf("咖啡", "奶茶", "茶饮", "餐厅", "餐饮", "火锅", "面馆", "烧烤", "食堂", "小吃", "外卖"),
    "交通" to listOf("地铁", "公交", "铁路", "停车", "加油站", "滴滴出行", "出租车", "高铁"),
    "购物" to listOf("淘宝", "京东", "拼多多", "天猫", "旗舰店", "百货", "服饰"),
    "日用" to listOf("超市", "便利店", "药房", "盒马", "买菜"),
)
