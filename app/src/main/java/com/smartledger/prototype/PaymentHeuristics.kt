package com.smartledger.prototype

import java.text.Normalizer

internal data class MoneyEvidence(val amountMinor: Long, val direction: String, val eventKind: String)

private const val WECHAT = "com.tencent.mm"
private const val ALIPAY = "com.eg.android.AlipayGphone"
private const val NUMBER = """(?:[1-9][0-9]{0,2}(?:,[0-9]{3}){1,2}|0|[1-9][0-9]{0,7})(?:\.[0-9]{1,2})?"""
private const val NUMBER_END = """(?![0-9.]|,[0-9])"""
private const val CURRENCY = "¥|￥|人民币|RMB|CNY"
private const val EXPLICIT_AMOUNT_LABEL = "实付金额|支付金额|付款金额|消费金额|交易金额|支出金额|扣款金额|到账金额|收款金额|转账金额|转入金额|转出金额|红包金额"

private val currencyAmount = Regex(
    """(?<![0-9.¥￥+−-])(?:(?:$CURRENCY)[ \t]*($NUMBER)$NUMBER_END(?:[ \t]*元)?|(?<![0-9],)($NUMBER)$NUMBER_END[ \t]*元)""",
    RegexOption.IGNORE_CASE,
)
private val labeledAmount = Regex("""(?:^|[\n，,。；;])[ \t]*(?:$EXPLICIT_AMOUNT_LABEL)[ \t]*[:：][ \t]*($NUMBER)(?=[ \t]*(?:$|[\r\n，,。；;]))""")
private val signedAmount = Regex("""(?:(?:$CURRENCY)[ \t]*[-+−][ \t]*[0-9]|[-+−][ \t]*(?:(?:$CURRENCY)[ \t]*[0-9]|$NUMBER[ \t]*元))""", RegexOption.IGNORE_CASE)
private val disqualified = Regex(
    """退款|退回|退货|退还|还款|结清|充值|提现|失败|未成功|已取消|取消支付|待支付|未支付|支付中|""" +
        """待付款|待收款|未收款|未领取|待领取|尚未到账|等待(?:付款|收款|确认)|未确认|预计扣款|即将扣款|""" +
        """请(?:先|你|您|尽快|确认)?(?:支付|付款|转账|收款|领取)|收款请求|付款请求|转账请求|催款|""" +
        """邀请|抽奖|红包封面|优惠券|立即领取|点击领取|去领取|营销|余额不足|验证码|到期提醒|成功了吗|是否成功|月报|年报|账单周期|对账单|信用额度|活动规则""",
)

private val expenseTitle = Regex("""(?:(?:微信支付|支付宝))?(?:支付成功|已支付|付款成功|消费成功|消费提醒|支出提醒|扣款提醒|扣款通知|扣款成功)""")
private val incomeTitle = Regex("""(?:(?:微信支付|支付宝))?(?:收款成功|到账提醒|到账通知|收入提醒|入账通知|收款到账)""")
private val transferTitle = Regex("""(?:(?:微信|支付宝))?(?:转账提醒|转账通知|转账成功|转入通知|转出通知|收到转账)""")
private val redPacketTitle = Regex("""(?:(?:微信|支付宝))?(?:红包提醒|红包通知|红包发送成功|收到红包|红包到账)""")

private val expenseSignal = Regex(
    """(?:^|[\n。；;，,：:])[ \t]*(?:(?:您|你)(?:已|成功|已成功)?(?:支付|付款|消费)|""" +
        """已(?:成功)?(?:支付|付款|扣款|消费)|成功(?:支付|付款|扣款)|(?:支付|付款|消费|扣款)成功|""" +
        """(?:本次|实际)(?:支付|付款|扣款|支出)|实付金额|支出金额|扣款金额|(?:您|你)有一笔[^\n。；;，,]{1,30}元的支出)""",
)
private val incomeSignal = Regex(
    """(?:^|[\n。；;，,：:])[ \t]*(?:(?:您|你)(?:已)?收到(?:一笔)?(?:付款|收款)|收款(?:成功|到账)|已入账|(?:资金|款项)已到账|到账金额|收款金额)""",
)
private val transferSignal = Regex(
    """(?:^|[\n。；;，,：:])[ \t]*(?:(?:您|你)(?:已)?(?:收到|成功收到)(?:一笔)?转账|(?:收到|成功收到)(?:一笔)?转账|""" +
        """转账(?:成功|到账|收款成功|金额)|已(?:成功)?转[入出账]|转[入出](?:成功|到账|金额)|""" +
        """(?:您|你)已?(?:向|给)[^\n。；;，,]{1,24}?转账|(?:您|你)有一笔[^\n。；;，,]{1,30}元的转[入出])""",
)
private val transferIncome = Regex("""(?:收到(?:一笔)?转账|转账(?:到账|收款成功)|已(?:成功)?转入|转入(?:成功|到账|金额)|元的转入)""")
private val transferExpense = Regex("""(?:已(?:成功)?转出|转出(?:成功|金额)|元的转出|(?:您|你)已?(?:向|给)[^\n。；;，,]{1,24}?转账|(?:您|你)已(?:成功)?转账)""")
private val redPacketSignal = Regex(
    """(?:^|[\n。；;，,：:])[ \t]*(?:(?:(?:您|你)(?:已)?)?(?:收到|成功收到|已领取|领取了|成功领取|已发出|已发送|发出|发送成功)""" +
        """(?:(?:一[笔个份]|微信|支付宝))*红包|红包(?:已到账|到账|已领取|领取成功|已发出|已发送|发送成功|金额)|""" +
        """(?:您|你)(?:已)?(?:向|给)[^\n。；;，,]{1,18}?(?:发出|发送|发了)(?:一[笔个份])?红包)""",
)
private val redPacketIncome = Regex("""(?:(?:收到|成功收到|已领取|领取了|成功领取)(?:(?:一[笔个份]|微信|支付宝))*红包|红包(?:到账|已到账|已领取|领取成功))""")
private val redPacketExpense = Regex("""(?:(?:发出|发送|发了)(?:(?:一[笔个份]|微信|支付宝))*红包|红包(?:已发出|已发送|发送成功))""")

/**
 * This path recognizes only possible transactions. It does not turn an inference into a
 * confirmed balance change or use contact names as merchants.
 */
internal fun detectMoneyEvidence(
    packageName: String,
    title: String,
    text: String,
    messageOnly: Boolean,
): MoneyEvidence? {
    val platform = when (packageName) {
        WECHAT -> "微信"
        ALIPAY -> "支付宝"
        else -> return null
    }
    val heading = normalize(title).trim()
    val body = normalize(text).trim()
    val otherPlatform = if (packageName == WECHAT) "支付宝" else "微信支付"
    if (heading.startsWith(otherPlatform) ||
        body.startsWith("【$otherPlatform】") || body.startsWith("[$otherPlatform]") ||
        disqualified.containsMatchIn(heading)
    ) return null
    val marker = when (body) {
        "[${platform}红包]", "[红包]" -> "RED_PACKET"
        "[${platform}转账]", "[转账]" -> "TRANSFER"
        else -> null
    }
    if (marker != null) return MoneyEvidence(0, "UNKNOWN", marker)
    if (messageOnly || disqualified.containsMatchIn(body)) return null

    // Strip only provider branding, never a contact name or arbitrary sender prefix.
    val details = body.removePrefix("【$platform】").removePrefix("[$platform]").trimStart()
    val isRedPacket = redPacketTitle.matches(heading) || redPacketSignal.containsMatchIn(details)
    val isTransfer = transferTitle.matches(heading) || transferSignal.containsMatchIn(details)
    val hasExpense = expenseTitle.matches(heading) || expenseSignal.containsMatchIn(details)
    val hasIncome = incomeTitle.matches(heading) || incomeSignal.containsMatchIn(details)
    if (!isRedPacket && !isTransfer && !hasExpense && !hasIncome) return null

    val eventKind = when {
        isRedPacket && !isTransfer -> "RED_PACKET"
        isTransfer && !isRedPacket -> "TRANSFER"
        else -> "PAYMENT"
    }
    val direction = when (eventKind) {
        "RED_PACKET" -> direction(
            redPacketExpense.containsMatchIn(details) || redPacketExpense.containsMatchIn(heading),
            redPacketIncome.containsMatchIn(details) || redPacketIncome.containsMatchIn(heading),
        )
        "TRANSFER" -> direction(
            transferExpense.containsMatchIn(details) || transferExpense.containsMatchIn(heading),
            transferIncome.containsMatchIn(details) || transferIncome.containsMatchIn(heading),
        )
        else -> if (isRedPacket || isTransfer) "UNKNOWN" else direction(hasExpense, hasIncome)
    }
    if (signedAmount.containsMatchIn(details) || signedAmount.containsMatchIn(heading)) return null
    val values = amounts(details)
    val titleValues = amounts(heading)
    val amountMinor = when {
        titleValues.size > 1 || values.size > 1 -> 0
        values.isNotEmpty() && titleValues.isNotEmpty() && values.single() != titleValues.single() -> 0
        else -> (values.singleOrNull() ?: titleValues.singleOrNull() ?: return MoneyEvidence(0, direction, eventKind))
            .takeIf { it > 0 } ?: return null
    }
    return MoneyEvidence(amountMinor, direction, eventKind)
}

private const val MEITUAN_MONTHLY = "MEITUAN_MONTHLY"
private const val DOUYIN_MONTHLY = "DOUYIN_MONTHLY"
private const val INSTALLMENT_BRAND = "美团月付|抖音(?:支付)?月付"
private const val COMPLETED_PAYMENT = "支付成功|付款成功|消费成功|扣款成功|已(?:成功)?(?:支付|付款|消费|扣款)|成功(?:支付|付款|消费|扣款)"

private val brandWithStatus = Regex(
    """^($INSTALLMENT_BRAND)[ \t]*(?:[:：][ \t]*)?(?:订单[ \t]*)?($COMPLETED_PAYMENT)(?=$|[\s，,。；;！!:：¥0-9])""",
)
private val brandedHeading = Regex(
    """($INSTALLMENT_BRAND)(?:[ \t]*(?:支付|付款|消费|交易|扣款)(?:提醒|通知|凭证))?[。！!]?""",
)
private val bracketedBrand = Regex("""^(?:【($INSTALLMENT_BRAND)】|\[($INSTALLMENT_BRAND)\])[ \t]*""")
private val installmentMethodField = Regex(
    """(?:^|[\n，,。；;])[ \t]*(?:付款方式|支付方式)[ \t]*[:：][ \t]*([^\r\n，,。；;]{1,48})""",
)
private val installmentUse = Regex(
    """(?:^|[\n。；;，,：:])[ \t]*(?:您|你)?(?:已成功|已|成功)?(?:使用|通过)($INSTALLMENT_BRAND)[ \t]*(?:已成功|已|成功)?(?:支付|付款|消费)(?:成功)?""",
)
private val installmentSuccess = Regex(
    """(?:^|[\n。；;，,：:])[ \t]*(?:您|你)?(?:订单[ \t]*)?(?:$COMPLETED_PAYMENT)(?=$|[\s，,。；;！!:：¥0-9]|金额|了|一笔|订单)""",
)
private val installmentConsumption = Regex(
    """(?:^|[\n。；;，,：:])[ \t]*(?:本次|实际)(?:消费|支出)(?=[ \t]*(?:[:：¥0-9]|金额))""",
)
private val otherInstallmentNotice = Regex(
    "账单提醒|账单已出|已出账|本期账单|本月账单|账单日|最低还款|还款日|自动还款|还款成功|" +
        "立减|立享|首单|开通|免息活动|可享|促销|转账|红包|逾期|可用额度调整|提额|授信",
)
private val unrelatedInstallmentAmount = Regex(
    """(?:当前|剩余)?(?:可用额度|可用余额|剩余额度|账户余额|授信额度|额度余额|余额|原价|优惠金额|返现(?:金额)?|应还(?:金额)?|累计消费(?:金额)?)[ \t]*(?:为|[:：])?[ \t]*(?:(?:$CURRENCY)[ \t]*)?$NUMBER$NUMBER_END(?:[ \t]*元)?""",
    RegexOption.IGNORE_CASE,
)

internal fun installmentFundingForSource(packageName: String): String? = when (packageName) {
    "com.sankuai.meituan" -> MEITUAN_MONTHLY
    "com.ss.android.ugc.aweme" -> DOUYIN_MONTHLY
    else -> null
}

internal fun installmentFundingFromMethod(method: String): String? = when (method) {
    "美团月付" -> MEITUAN_MONTHLY
    "抖音月付", "抖音支付月付" -> DOUYIN_MONTHLY
    else -> null
}

internal fun isInstallmentFunding(hint: String): Boolean =
    hint == MEITUAN_MONTHLY || hint == DOUYIN_MONTHLY

internal data class InstallmentExpenseEvidence(val amountMinor: Long, val amountConflict: Boolean)

/**
 * Requires an explicit link to the source app's monthly payment product and an outgoing success signal.
 * A zero amount asks the user to supply or reconcile the amount.
 */
internal fun detectInstallmentExpense(
    expectedFunding: String,
    title: String,
    text: String,
): InstallmentExpenseEvidence? {
    val heading = normalize(title).trim()
    val body = normalize(text).trim()
    if (sequenceOf(heading, body).any {
            disqualified.containsMatchIn(it) || otherInstallmentNotice.containsMatchIn(it) ||
                signedAmount.containsMatchIn(it)
        }
    ) return null

    val titledSuccess = brandWithStatus.find(heading)
    val providerHeading = brandedHeading.matchEntire(heading)
    val bodyPrefix = bracketedBrand.find(body)
    val details = body.removePrefix(bodyPrefix?.value.orEmpty()).trimStart()
    val brandedSuccess = brandWithStatus.find(details)
    val successfulUse = installmentUse.findAll(details).filter { "已" in it.value || "成功" in it.value }
    val explicitMethods = installmentMethodField.findAll(details)
        .map { installmentFundingFromMethod(it.groupValues[1].trim()) }.toList()
    if (explicitMethods.any { it != expectedFunding }) return null
    val brands = sequenceOf(
        titledSuccess?.groupValues?.get(1),
        providerHeading?.groupValues?.get(1),
        bodyPrefix?.groupValues?.drop(1)?.first(String::isNotEmpty),
        brandedSuccess?.groupValues?.get(1),
    ).filterNotNull() + successfulUse.map { it.groupValues[1] }
    val funding = (brands.mapNotNull(::installmentFundingFromMethod) + explicitMethods.filterNotNull()).toSet()
    if (funding.singleOrNull() != expectedFunding) return null

    val completed = titledSuccess != null || brandedSuccess != null || successfulUse.any() ||
        installmentSuccess.containsMatchIn(heading) || installmentSuccess.containsMatchIn(details) ||
        (providerHeading != null && installmentConsumption.containsMatchIn(details))
    if (!completed) return null
    val values = (amounts(unrelatedInstallmentAmount.replace(heading, "")) +
        amounts(unrelatedInstallmentAmount.replace(details, ""))).distinct()
    val amount = values.singleOrNull()
    if (amount == 0L) return null
    return InstallmentExpenseEvidence(amount ?: 0L, amountConflict = values.size > 1)
}

private fun normalize(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC)

private fun direction(expense: Boolean, income: Boolean) = when {
    expense && !income -> "EXPENSE"
    income && !expense -> "INCOME"
    else -> "UNKNOWN"
}

private fun amounts(value: String): List<Long> {
    val currency = currencyAmount.findAll(value).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }
    val labeled = labeledAmount.findAll(value).map { it.groupValues[1] }
    return (currency + labeled).map { amount ->
        val digits = amount.replace(",", "")
        digits.substringBefore('.').toLong() * 100 +
            digits.substringAfter('.', "").padEnd(2, '0').toLong()
    }.toList()
}
