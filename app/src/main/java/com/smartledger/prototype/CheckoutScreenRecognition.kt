package com.smartledger.prototype

import java.security.MessageDigest
import java.text.Normalizer

private const val MAX_CHECKOUT_LABELS = 192
private const val PRIMARY_STATUS_LABELS = 8
private const val AMOUNT_WINDOW = 3
private const val MEITUAN_PACKAGE = "com.sankuai.meituan"
private const val ALIPAY_PACKAGE = "com.eg.android.AlipayGphone"
private const val ALIPAY_RECEIPT_FIELD_LIMIT = 32
private const val MEITUAN_RECEIPT_FIELD_LIMIT = 24
private const val MEITUAN_MONTHLY = "MEITUAN_MONTHLY"
private const val CHECKOUT_SUCCESS = "订单支付成功|订单付款成功|支付成功|付款成功|交易支付成功|下单并支付成功|您已成功支付|订单已支付|已支付成功"
private const val CHECKOUT_NUMBER =
    """(?:0|[1-9][0-9]{0,7}|[1-9][0-9]{0,2}(?:,[0-9]{3}){1,2})(?:\.[0-9]{1,2})?"""
private const val CHECKOUT_CURRENCY = "¥|人民币|RMB|CNY"
private const val PAID_AMOUNT_FIELDS = "实际支付金额|实际支付|实付金额|实付|本次支付|已付金额|支付金额|付款金额|交易金额|实付款|实付价"
private const val NON_PAYMENT_AMOUNT_FIELDS =
    "可用额度|额度|余额|优惠金额|优惠|已优惠|已省|立减|返现|红包|运费|配送费|原价|商品金额|商品总额|订单总额|应付金额|待付金额|应还金额|应付|待付|合计"

private val checkoutStatus = Regex(
    """(?:$CHECKOUT_SUCCESS)(?:[!。:])?(?:[ ]*:?[ ]*((?:(?:$CHECKOUT_CURRENCY)[ ]*$CHECKOUT_NUMBER(?:[ ]*元)?|$CHECKOUT_NUMBER[ ]*元)))?""",
    RegexOption.IGNORE_CASE,
)
private val checkoutLabelBoundary = Regex("""[\r\n；;]|,(?![0-9])""")
private val checkoutShortWhitespace = Regex("""[\t\p{Zs}]+""")
private val checkoutPaddedPunctuation = Regex("""[ 。！!]+$""")
private val checkoutCompleteActions = setOf(
    "查看订单", "查看订单详情", "返回美团", "返回抖音", "返回抖音商城", "返回商城", "返回商家", "返回商户",
    "继续逛逛", "继续购物", "返回店铺", "返回外卖", "查看配送进度",
)
private val checkoutCompletionControls = setOf("完成", "支付完成", "返回", "查看详情")
private val checkoutOtherPageTitles = setOf(
    "订单详情", "历史订单", "全部订单", "我的订单", "支付记录", "收支明细", "账单详情", "支付凭证", "订单列表",
    "消息", "聊天", "私信", "群聊", "评论", "购物车", "确认订单", "提交订单", "确认付款", "确认支付",
    "收银台", "选择支付方式", "选择付款方式", "支付密码", "退款详情", "售后详情", "还款详情",
)
private val checkoutBlockingStatus = Regex(
    """(?:(?:订单|本次订单)(?:已)?[ ]*)?(?:待支付|待付款|支付中|付款中|正在支付|正在付款|支付失败|付款失败|支付未成功|付款未成功|未支付|未付款|未完成支付|尚未支付|支付超时|付款超时|支付取消|取消支付|订单已取消|退款成功|已退款|正在退款|退款中|还款成功|还款中|已还款|还款失败|已结清|充值成功|提现成功|收款成功|转账成功|请(?:输入|验证|核验)(?:支付密码|付款密码|指纹|验证码)|(?:请)?验证身份)(?:$|[ :：。!！].*)""",
)
private val checkoutExplicitAmount = Regex(
    """(?:$PAID_AMOUNT_FIELDS)(?:[ ]*:[ ]*|[ ]+|(?=[¥0-9]|人民币|RMB|CNY)|$)(.*)""",
    RegexOption.IGNORE_CASE,
)
private val checkoutPaymentMethod = checkoutField("支付方式|付款方式|扣款方式")
private val checkoutTransactionField = checkoutField("支付单号|交易单号|交易号")
private val checkoutOrderField = checkoutField("订单号|订单编号")
private val checkoutUnrelatedField = checkoutField("(?:当前|剩余)?(?:$NON_PAYMENT_AMOUNT_FIELDS)")
private val checkoutMoney = Regex(
    """(?:(?:$CHECKOUT_CURRENCY)[ ]*($CHECKOUT_NUMBER)(?:[ ]*元)?|($CHECKOUT_NUMBER)[ ]*元)""",
    RegexOption.IGNORE_CASE,
)
private val checkoutNumberOnly = Regex(CHECKOUT_NUMBER)
private val checkoutCurrencyOnly = Regex(CHECKOUT_CURRENCY, RegexOption.IGNORE_CASE)
private val checkoutReceiptId = Regex("""[A-Za-z0-9_-]{8,64}""")

private val meituanTransactionStatus = Regex(
    """交易成功(?:[!。:]?[ ]*((?:$CHECKOUT_CURRENCY)[ ]*$CHECKOUT_NUMBER(?:[ ]*元)?|$CHECKOUT_NUMBER[ ]*元))?[!。]?""",
    RegexOption.IGNORE_CASE,
)
private val meituanToast = Regex("""支付成功[ !。:·]*(?:月付[ ]*)?美团月付[!。]?""")
private val meituanMonthlyBill = Regex("""已计入[ ]*[【\[(]?[ ]*美团月付[ ]*[】\])]?[ ]*账单(?:[ ]*点击查看详情)?""")
private val meituanInlineMethod = Regex("""(?:支付方式|付款方式|扣款方式)[ :]*(?:月付[ ]*)?(美团月付)""")
private val meituanDecimalLabel = Regex("""[0-9]{1,8}\.[0-9]{2}""")
private val checkoutAffordance = Regex("""[ !。›»>→]+$""")
private val meituanCheckoutBackgroundTitles = setOf(
    "购物车", "确认订单", "提交订单", "确认付款", "确认支付", "收银台", "选择支付方式", "选择付款方式",
)
private val meituanRejectedHeadings = checkoutOtherPageTitles - meituanCheckoutBackgroundTitles
private val checkoutPendingStatus = Regex(
    """(?:(?:订单|本次订单)(?:已)?[ ]*)?(?:待支付|待付款|支付中|付款中|正在支付|正在付款|未支付|未付款|未完成支付|尚未支付)(?:$|[ :：。!！].*)""",
)
private val meituanReceiptTail = Regex("""(?:今日下单奖励|.*福利待领取|.*立减券)""")

private val alipayReceiptTail = Regex("""(?:支付有礼|到店支付立减红包|支付宝积分|免费领|立即领).*""")
private val alipayReceiptMethod = Regex("""(?:交易方式|支付方式|付款方式|扣款方式)[ :]*(.*)""")
private val huabeiReceiptMethods = setOf("花呗", "蚂蚁花呗", "花呗支付", "花呗分期", "蚂蚁花呗支付")
private val alipayHeaderMarker = Regex("""^[✓✔√☑✅○●◯ ]+""")
private val alipayIncomeStatus = Regex(
    """(?:收款成功|已收到款项|(?:你|您)?已(?:成功)?收款)[!。:]?[ ]*((?:(?:$CHECKOUT_CURRENCY)[ ]*$CHECKOUT_NUMBER(?:[ ]*元)?|$CHECKOUT_NUMBER[ ]*元))?[.!。]?""",
    RegexOption.IGNORE_CASE,
)
private val alipayIncomeAmount = checkoutField("收款金额|到账金额|实收金额|交易金额")
private val alipayCreditedBalance = Regex("""(?:已转入|已存入)(?:支付宝|账户)?余额""")
private val alipayUnsettledReceipt = Regex("""(?:待收款|待确认收款|收款中|收款失败|收款未成功|未收款|未到账|尚未到账)(?:$|[ :。!].*)""")

private val rideDetailsHeadings = setOf("订单详情", "骑行订单详情", "骑行详情")
private val rideOrderActions = Regex("""(?:费用申诉|车辆报修)(?:[ ]*(?:费用申诉|车辆报修))*""")
private val rideContext = Regex("""(?:本次骑行.*|全部行程|去骑车|骑行费.*|骑行(?:时长)?[ :]*[0-9]+(?:时|小时|分|分钟|秒).*)""")
private val rideWaitingStatus = Regex(
    """(?:待支付|待付款)(?:[ :]*(?:(?:$CHECKOUT_CURRENCY)[ ]*$CHECKOUT_NUMBER(?:[ ]*元)?|$CHECKOUT_NUMBER[ ]*元))?[.…]*""",
)
private val rideProcessingStatus = Regex("""(?:支付处理中|付款处理中|支付中|付款中|正在支付|正在付款)[.…]*""")
private val ridePaidStatus = Regex("""(?:已支付|已付款)[ :]*(.*)""")
private val rideStateMarker = Regex("""^(?:待支付|待付款|已支付|已付款|支付处理[中]?|付款处理[中]?|支付中|付款中|正在支付|正在付款)""")
private val rideAffordance = Regex("""[ !。›»>→⌄˅∨﹀▾▼]+$""")
private val rideStatusTrailingControls = Regex("""(?:[ ]*(?:费用申诉|车辆报修|展开明细|收起明细))+$""")
private val rideDate = Regex("""(?<![0-9])20[0-9]{2}[-/][0-9]{1,2}[-/][0-9]{1,2}(?![0-9])""")
private val rideTimestamp = Regex("""(?<![0-9])(20[0-9]{2}[-/][0-9]{1,2}[-/][0-9]{1,2}[ T]+[0-9]{1,2}:[0-9]{2}:[0-9]{2})(?![0-9])""")
private val rideDuration = Regex("""骑行(?:时长)?[ :]*((?:[0-9]{1,3}[ ]*(?:小时|时|分钟|分|秒)[ ]*){1,3})""")

internal enum class CheckoutObservationKind { RESULT, MEITUAN_SUCCESS_TOAST, MEITUAN_PURCHASE_LANDING, MEITUAN_RIDE_PAID }

internal data class CheckoutObservation(val candidate: PaymentCandidate, val kind: CheckoutObservationKind)

private data class CheckoutMatch(
    val kind: CheckoutObservationKind = CheckoutObservationKind.RESULT,
    val amount: Long? = null,
    val funding: String = "",
    val transactionId: String? = null,
    val orderId: String? = null,
    val amountConflict: Boolean = false,
    val stableReference: String? = null,
    val merchant: String = "",
    val direction: String = "EXPENSE",
)

/**
 * Identifies the current native checkout result from ordered, visible labels. The caller supplies a
 * key for the current checkout, because accessible result screens do not all expose an ID.
 */
internal fun recognizeCheckoutScreen(
    packageName: String,
    labels: List<String>,
    observedAtMillis: Long,
    occurrenceKey: String,
): PaymentCandidate? = classifyCheckoutScreen(packageName, labels, observedAtMillis, occurrenceKey)?.candidate

internal fun classifyCheckoutScreen(
    packageName: String,
    labels: List<String>,
    observedAtMillis: Long,
    occurrenceKey: String,
): CheckoutObservation? {
    val channel = PaymentSources.channel(packageName) ?: return null
    if (observedAtMillis <= 0) return null
    if (packageName == PaymentSources.WECHAT) {
        return recognizeWeChatPaymentPage(packageName, labels, observedAtMillis, occurrenceKey)
            ?.let { CheckoutObservation(it, CheckoutObservationKind.RESULT) }
    }

    val screen = normalizedScreen(labels)
    val match = if (packageName == ALIPAY_PACKAGE) {
        matchAlipayCheckout(screen)
    } else {
        val expectedFunding = installmentFundingForSource(packageName) ?: return null
        val platformMatch = if (packageName == MEITUAN_PACKAGE) {
            matchMeituanPaidRide(screen) ?: matchMeituanCheckout(screen)
        } else null
        platformMatch ?: matchStandardCheckout(screen, expectedFunding)
    } ?: return null
    val fingerprint = when {
        match.transactionId != null -> checkoutFingerprint("transaction", packageName, match.transactionId)
        match.stableReference != null -> match.stableReference
        match.orderId != null -> checkoutFingerprint("checkout-order", packageName, match.orderId)
        occurrenceKey.isNotBlank() && occurrenceKey.length <= 128 ->
            checkoutFingerprint("checkout", packageName, occurrenceKey)
        else -> return null
    }

    return CheckoutObservation(
        candidate = PaymentCandidate(
            amountMinor = match.amount ?: 0L,
            merchant = match.merchant,
            channel = channel,
            paidAtMillis = observedAtMillis,
            fingerprint = fingerprint,
            fundingHint = match.funding,
            direction = match.direction,
            reviewRequired = match.amount == null,
            fromCheckoutScreen = true,
        ),
        kind = match.kind,
    )
}

private fun normalizedScreen(labels: List<String>): List<String> =
    labels.asSequence().take(MAX_CHECKOUT_LABELS)
        .filter { it.length <= 160 }
        .flatMap { checkoutLabelBoundary.splitToSequence(Normalizer.normalize(it, Normalizer.Form.NFKC)) }
        .map { checkoutShortWhitespace.replace(it.trim(), " ") }
        .filter { it.isNotEmpty() && it.length <= 80 && it.none { char -> char.isISOControl() } }
        .distinctUntilRepeated()
        .take(MAX_CHECKOUT_LABELS)
        .toList()

private fun matchAlipayCheckout(screen: List<String>): CheckoutMatch? {
    val clean = screen.map { alipayHeaderMarker.replace(checkoutAffordance.replace(it, ""), "") }
    val statusIndex = clean.take(PRIMARY_STATUS_LABELS).indexOfFirst {
        checkoutStatus.matches(it) || alipayIncomeStatus.matches(it)
    }
    if (statusIndex < 0 || clean.take(statusIndex).any { it in checkoutOtherPageTitles }) return null
    val receipt = clean.drop(statusIndex + 1).take(ALIPAY_RECEIPT_FIELD_LIMIT)
        .takeWhile { !alipayReceiptTail.matches(it) }
    val incomeStatus = alipayIncomeStatus.matchEntire(clean[statusIndex])
    val income = incomeStatus != null
    if (receipt.any { alipayUnsettledReceipt.matches(it) ||
            (checkoutBlockingStatus.matches(it) && !(income && alipayIncomeStatus.matches(it))) ||
            (income && checkoutStatus.matches(it)) || (!income && alipayIncomeStatus.matches(it))
        }
    ) return null
    val methods = receipt.checkoutFields(alipayReceiptMethod).distinct()
    val huabei = !income && methods.isNotEmpty() && methods.all { it in huabeiReceiptMethods }
    val statuses = if (income) alipayIncomeStatus else checkoutStatus
    val statusAmount = statuses.matchEntire(clean[statusIndex])?.groupValues?.get(1)
        ?.takeIf(String::isNotBlank)?.let(::checkoutAmount)
    val nextAmount = receipt.amountAt(0, allowBareDecimal = true)
    val statedAmounts = receipt.checkoutFields(if (income) alipayIncomeAmount else checkoutExplicitAmount)
        .mapNotNull { checkoutAmount(it, allowUnlabeledNumber = true) }
    val repeatedStatusAmounts = receipt.mapNotNull { label ->
        statuses.matchEntire(label)?.groupValues?.get(1)?.let(::checkoutAmount)
    }
    val amounts = (listOfNotNull(statusAmount, nextAmount) + statedAmounts + repeatedStatusAmounts).distinct()
    val amount = amounts.singleOrNull()
    val transactionId = receipt.checkoutFields(checkoutTransactionField).checkoutSingleId()
    val orderId = receipt.checkoutFields(checkoutOrderField).checkoutSingleId()
    val hasCompletion = receipt.any { it == "完成" || it == "支付完成" || it == "收款完成" }
    val creditedBalance = income && receipt.any(alipayCreditedBalance::matches)

    if (huabei) {
        if (amount == 0L || (amounts.isEmpty() && clean.none { it == "完成" || it == "支付完成" })) return null
    } else {
        if (amount == null || amount <= 0L || methods.size > 1) return null
        if (transactionId == null && orderId == null && !hasCompletion && !creditedBalance &&
            methods.isEmpty() && statedAmounts.isEmpty() && !(income && statusAmount != null)
        ) return null
    }

    val funding = when {
        creditedBalance -> "ALIPAY_BALANCE"
        huabei -> if (amounts.size <= 1) "HUABEI" else ""
        income -> ""
        else -> methods.singleOrNull()?.let { PaymentRecognition.fundingFromMethod(ALIPAY_PACKAGE, it) }.orEmpty()
    }

    return CheckoutMatch(
        amount = amount,
        funding = funding,
        merchant = "抖音生活服务商家".takeIf { !income && it in receipt }.orEmpty(),
        transactionId = transactionId,
        orderId = orderId,
        amountConflict = amounts.size > 1,
        direction = if (income) "INCOME" else "EXPENSE",
    )
}

internal fun hasMeituanRidePaymentInProgress(packageName: String, labels: List<String>): Boolean =
    hasMeituanRideStatus(packageName, labels, ::isRidePending)

internal fun hasMeituanRideProcessingStatus(packageName: String, labels: List<String>): Boolean =
    hasMeituanRideStatus(packageName, labels, rideProcessingStatus::matches)

internal fun meituanRideHasStateLabel(labels: List<String>): Boolean = labels.any {
    rideStateMarker.containsMatchIn(it.trimStart())
}

private fun hasMeituanRideStatus(packageName: String, labels: List<String>, status: (String) -> Boolean): Boolean {
    if (packageName != MEITUAN_PACKAGE) return false
    val clean = normalizedScreen(labels).rideLabels()
    return clean.hasRideDetails() && clean.any(status) &&
        clean.none { ridePaidStatus.matches(it) || (checkoutBlockingStatus.matches(it) && !isRidePending(it)) }
}

internal fun meituanRideReference(packageName: String, labels: List<String>): String? {
    if (packageName != MEITUAN_PACKAGE) return null
    val clean = normalizedScreen(labels).rideLabels()
    return if (clean.hasRideDetails()) rideReference(clean) else null
}

private fun List<String>.rideLabels(): List<String> = map { label ->
    val clean = rideAffordance.replace(label, "")
    if (rideStateMarker.containsMatchIn(clean)) {
        rideAffordance.replace(rideStatusTrailingControls.replace(clean, ""), "")
    } else clean
}

private fun isRidePending(label: String): Boolean =
    rideWaitingStatus.matches(label) || rideProcessingStatus.matches(label)

private fun List<String>.hasRideDetails(): Boolean =
    any(rideDetailsHeadings::contains) &&
        (any(rideOrderActions::matches) || any(rideDuration::containsMatchIn)) &&
        (any(rideContext::matches) || rideReference(this) != null)

private fun matchMeituanPaidRide(screen: List<String>): CheckoutMatch? {
    val clean = screen.rideLabels()
    if (!clean.hasRideDetails() || clean.any { isRidePending(it) || checkoutBlockingStatus.matches(it) }) {
        return null
    }
    val paidAmounts = clean.mapIndexedNotNull { index, label ->
        val status = ridePaidStatus.matchEntire(label) ?: return@mapIndexedNotNull null
        clean.ridePaidAmount(index, status.groupValues[1])
    }.distinct()
    val amount = paidAmounts.singleOrNull()?.takeIf { it > 0L } ?: return null

    return CheckoutMatch(
        kind = CheckoutObservationKind.MEITUAN_RIDE_PAID,
        amount = amount,
        funding = clean.checkoutFields(checkoutPaymentMethod).distinct().singleOrNull()
            ?.let(::installmentFundingFromMethod).takeIf { it == MEITUAN_MONTHLY }.orEmpty(),
        transactionId = clean.checkoutFields(checkoutTransactionField).checkoutSingleId(),
        stableReference = rideReference(clean),
    )
}

private fun List<String>.ridePaidAmount(index: Int, inline: String): Long? {
    if (inline.isEmpty()) return amountAt(index + 1, allowBareDecimal = true)
    checkoutAmount(inline)?.let { return it }
    if (checkoutCurrencyOnly.matches(inline)) {
        val next = getOrNull(index + 1) ?: return null
        return checkoutAmount(inline + next)
    }
    if (getOrNull(index + 1) == "元") checkoutAmount(inline + "元")?.let { return it }
    return checkoutAmount(inline, allowUnlabeledNumber = meituanDecimalLabel.matches(inline))
}

private fun rideReference(screen: List<String>): String? {
    val order = screen.checkoutFields(checkoutOrderField).checkoutSingleId()
    if (order != null) return checkoutFingerprint("meituan-ride", MEITUAN_PACKAGE, "order:$order")

    val rideKeys = screen.indices.mapNotNull { index ->
        if (!rideDate.containsMatchIn(screen[index])) return@mapNotNull null
        val detail = screen.asSequence().drop(index).take(6).joinToString(" ")
        val stamp = rideTimestamp.find(detail) ?: return@mapNotNull null
        val afterStamp = detail.substring(stamp.range.last + 1)
        val duration = rideDuration.find(afterStamp.substringBeforeNextRideDate())
            ?.groupValues?.get(1) ?: return@mapNotNull null
        val date = checkoutShortWhitespace.replace(stamp.value.replace('/', '-').replace('T', ' '), " ")
        val length = duration.replace(" ", "").replace("分钟", "分").replace("小时", "时")
        "$date|$length"
    }.distinct()
    return rideKeys.singleOrNull()?.let { checkoutFingerprint("meituan-ride", MEITUAN_PACKAGE, it) }
}

private fun String.substringBeforeNextRideDate(): String =
    rideDate.find(this)?.let { substring(0, it.range.first) } ?: this

private fun List<String>.amountAt(index: Int, allowBareDecimal: Boolean): Long? {
    val first = getOrNull(index) ?: return null
    val count = if (checkoutCurrencyOnly.matches(first)) 2 else 1
    val money = drop(index).take(count).joinToString("")
    checkoutAmount(money)?.let { return it }
    val next = getOrNull(index + count)
    if (next == "元") checkoutAmount(money + next)?.let { return it }
    return checkoutAmount(money, allowUnlabeledNumber = allowBareDecimal && meituanDecimalLabel.matches(money))
}

private fun matchMeituanCheckout(screen: List<String>): CheckoutMatch? {
    val clean = screen.map { checkoutAffordance.replace(it, "") }
    if (clean.any { checkoutBlockingStatus.matches(it) && !checkoutPendingStatus.matches(it) }) return null

    // The result sheets can sit above the order form, so their status can occur after its labels.
    val eligibleLabels = clean.indexOfFirst { it in meituanRejectedHeadings }
        .takeIf { it >= 0 } ?: clean.size
    val results = (0 until eligibleLabels).mapNotNull { index ->
        val status = meituanTransactionStatus.matchEntire(screen[index]) ?: return@mapNotNull null
        matchMeituanTransaction(screen, clean, index, status)
    }
    if (results.isNotEmpty()) {
        val amounts = results.mapNotNull(CheckoutMatch::amount).distinct()
        val references = results.mapNotNull(CheckoutMatch::transactionId).distinct()
        val orders = results.mapNotNull(CheckoutMatch::orderId).distinct()
        if (amounts.size > 1 || references.size > 1 || orders.size > 1 || results.any(CheckoutMatch::amountConflict)) {
            return CheckoutMatch()
        }
        return CheckoutMatch(
            amount = amounts.singleOrNull(),
            funding = results.map(CheckoutMatch::funding).filter(String::isNotBlank).distinct().singleOrNull().orEmpty(),
            transactionId = references.singleOrNull(),
            orderId = orders.singleOrNull(),
        )
    }

    for (index in 0 until eligibleLabels) {
        val label = clean[index]
        val pairedToast = label == "支付成功" && (
            clean.getOrNull(index + 1) == "美团月付" ||
                (clean.getOrNull(index + 1) == "月付" && clean.getOrNull(index + 2) == "美团月付")
            )
        if (meituanToast.matches(label) || pairedToast) {
            return CheckoutMatch(kind = CheckoutObservationKind.MEITUAN_SUCCESS_TOAST, funding = MEITUAN_MONTHLY)
        }
    }

    val landingIndex = clean.take(PRIMARY_STATUS_LABELS).indexOf("购买成功")
    if (landingIndex < 0 || clean.take(landingIndex).any { it in checkoutOtherPageTitles } ||
        clean.any(checkoutPendingStatus::matches)
    ) return null
    val landingActions = clean.drop(landingIndex + 1).take(8)
    val hasOrderAction = landingActions.any { it == "查看订单" || it == "查看订单详情" }
    val hasVoucherActions = landingActions.any { it == "适用门店列表" || it == "赠送好友" }
    return if (hasOrderAction && (landingIndex < 3 || hasVoucherActions)) {
        CheckoutMatch(kind = CheckoutObservationKind.MEITUAN_PURCHASE_LANDING)
    } else null
}

private fun matchMeituanTransaction(
    screen: List<String>,
    clean: List<String>,
    index: Int,
    status: MatchResult,
): CheckoutMatch? {
    val afterStatus = clean.drop(index + 1).takeWhile { !meituanTransactionStatus.matches(it) }
    val fields = afterStatus.take(MEITUAN_RECEIPT_FIELD_LIMIT)
        .takeWhile { !meituanReceiptTail.matches(it) && it !in meituanCheckoutBackgroundTitles }
    val hasMonthlyBill = fields.indices.any { offset ->
        val last = minOf(fields.size, offset + 3)
        (offset + 1..last).any { end -> meituanMonthlyBill.matches(fields.subList(offset, end).joinToString("")) }
    }
    val methods = fields.mapIndexedNotNull { offset, label ->
        meituanInlineMethod.matchEntire(label)?.let { return@mapIndexedNotNull it.groupValues[1] }
        val field = checkoutPaymentMethod.matchEntire(label) ?: return@mapIndexedNotNull null
        val inline = field.groupValues[1].trim()
        val method = inline.ifEmpty { fields.getOrElse(offset + 1) { "" } }
        if (method == "月付") fields.getOrElse(offset + 2) { method } else method
    }
    val headerAmount = status.groupValues[1].takeIf(String::isNotBlank)?.let { checkoutAmount(it) }
        ?: fields.firstOrNull()?.let { next ->
            val amountText = screen.checkoutValue(index + 1)
            checkoutAmount(amountText, allowUnlabeledNumber = meituanDecimalLabel.matches(next))
        }
    val statedAmounts = fields.checkoutFields(checkoutExplicitAmount)
        .mapNotNull { checkoutAmount(it, allowUnlabeledNumber = true) }
    val hasCompletion = afterStatus.any { it == "完成" || it == "支付完成" || it in checkoutCompleteActions }
    if (!hasMonthlyBill && methods.none(String::isNotBlank) &&
        !(hasCompletion && (headerAmount != null || statedAmounts.isNotEmpty()))
    ) return null

    val amounts = (listOfNotNull(headerAmount) + statedAmounts).distinct()
    val amount = amounts.singleOrNull()
    if (amount == 0L) return null
    val nonblankMethods = methods.filter(String::isNotBlank)
    val pointsToMonthly = hasMonthlyBill || nonblankMethods.any { it == "美团月付" }
    val hasContradictoryMethod = nonblankMethods.any { it != "美团月付" }
    val funding = if (pointsToMonthly && !hasContradictoryMethod && amounts.size <= 1) MEITUAN_MONTHLY else ""
    return CheckoutMatch(
        amount = amount,
        funding = funding,
        transactionId = fields.checkoutFields(checkoutTransactionField).checkoutSingleId(),
        orderId = fields.checkoutFields(checkoutOrderField).checkoutSingleId(),
        amountConflict = amounts.size > 1,
    )
}

private fun matchStandardCheckout(screen: List<String>, expectedFunding: String): CheckoutMatch? {
    val statusIndex = screen.take(PRIMARY_STATUS_LABELS).indexOfFirst(checkoutStatus::matches)
    if (statusIndex < 0 || screen.take(statusIndex).any { it in checkoutOtherPageTitles } ||
        screen.any(checkoutBlockingStatus::matches)
    ) return null

    val amountFields = screen.checkoutFields(checkoutExplicitAmount)
    val methodFields = screen.checkoutFields(checkoutPaymentMethod)
    val transactionId = screen.checkoutFields(checkoutTransactionField).checkoutSingleId()
    val orderId = screen.checkoutFields(checkoutOrderField).checkoutSingleId()
    val statusAmount = checkoutStatus.matchEntire(screen[statusIndex])?.groupValues?.get(1)
        ?.takeIf(String::isNotBlank)?.let { checkoutAmount(it) }
    val hasCompletionAction = screen.any { it in checkoutCompleteActions } ||
        (statusIndex < 3 && screen.any { it in checkoutCompletionControls })
    val isCheckout = hasCompletionAction || transactionId != null || orderId != null ||
        statusAmount != null || amountFields.any { checkoutAmount(it, allowUnlabeledNumber = true) != null }
    if (!isCheckout) return null

    val explicitAmounts = amountFields.mapNotNull { checkoutAmount(it, allowUnlabeledNumber = true) } +
        listOfNotNull(statusAmount)
    val plausibleAmounts = explicitAmounts.ifEmpty {
        screen.indices.asSequence()
            .filter { it > statusIndex && it <= statusIndex + AMOUNT_WINDOW }
            .filterNot { index ->
                checkoutUnrelatedField.matches(screen[index - 1]) ||
                    (index > 1 && checkoutCurrencyOnly.matches(screen[index - 1]) &&
                        checkoutUnrelatedField.matches(screen[index - 2]))
            }
            .mapNotNull { checkoutAmount(screen.checkoutValue(it)) }
            .toList()
    }.distinct()
    val amount = plausibleAmounts.singleOrNull()
    if (amount == 0L) return null
    val funding = methodFields.distinct().singleOrNull()
        ?.let(::installmentFundingFromMethod)
        ?.takeIf { it == expectedFunding && plausibleAmounts.size <= 1 }
        .orEmpty()
    return CheckoutMatch(amount = amount, funding = funding, transactionId = transactionId, orderId = orderId)
}

private fun checkoutField(names: String) = Regex("""(?:$names)(?:[ ]*:[ ]*|[ ]+|$)(.*)""")

private fun List<String>.checkoutFields(field: Regex): List<String> = mapIndexedNotNull { index, label ->
    val match = field.matchEntire(label) ?: return@mapIndexedNotNull null
    val inline = match.groupValues[1].trim()
    if (inline.isEmpty()) checkoutValue(index + 1)
    else if (checkoutCurrencyOnly.matches(inline)) inline + getOrElse(index + 1) { "" }
    else inline
}.filter(String::isNotBlank)

private fun List<String>.checkoutValue(index: Int): String {
    val value = getOrElse(index) { "" }
    return if (checkoutCurrencyOnly.matches(value)) value + getOrElse(index + 1) { "" } else value
}

private fun List<String>.checkoutSingleId(): String? =
    map { checkoutPaddedPunctuation.replace(it, "") }
        .filter { checkoutReceiptId.matches(it) && it.any(Char::isDigit) }
        .distinct().singleOrNull()

private fun checkoutAmount(value: String, allowUnlabeledNumber: Boolean = false): Long? {
    val amount = checkoutPaddedPunctuation.replace(value.trim(), "")
    val currency = checkoutMoney.matchEntire(amount)
    val number = currency?.groupValues?.drop(1)?.first(String::isNotEmpty)
        ?: amount.takeIf { allowUnlabeledNumber && checkoutNumberOnly.matches(it) }
        ?: return null
    val plain = number.replace(",", "")
    return plain.substringBefore('.').toLong() * 100 +
        plain.substringAfter('.', "").padEnd(2, '0').toLong()
}

// Keep this encoding aligned with notification transaction fingerprints so a shared receipt deduplicates.
internal fun checkoutFingerprint(kind: String, packageName: String, identifier: String): String {
    val encoded = "$kind:${packageName.length}:$packageName${identifier.length}:$identifier"
    val digest = MessageDigest.getInstance("SHA-256").digest(encoded.toByteArray(Charsets.UTF_8))
    val hex = digest.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    return "$kind:$hex"
}

private fun Sequence<String>.distinctUntilRepeated(): Sequence<String> = sequence {
    var previous: String? = null
    for (label in this@distinctUntilRepeated) {
        if (label != previous) yield(label)
        previous = label
    }
}

