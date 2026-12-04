package com.smartledger.prototype

internal data class PaymentContentResult(val candidate: PaymentCandidate?, val reason: String)

private const val MAX_INBOX_LINES = 16
private const val MAX_INBOX_CHARS = 512

/**
 * Checks compact, expanded and list-style bodies separately. Combining pieces between layouts
 * could make an unsupported notification appear to match a success template.
 */
internal fun evaluatePaymentContent(
    packageName: String,
    title: String,
    text: String,
    expanded: String,
    lines: List<String>,
    key: String,
    postedAtMillis: Long,
    expandedTitle: String? = null,
): PaymentContentResult {
    val inboxText = joinInboxLines(lines)
    val detailTitle = expandedTitle?.takeIf(String::isNotBlank) ?: title
    val readableLayouts = listOfNotNull(
        NotificationLayout(detailTitle, expanded),
        inboxText?.let { NotificationLayout(detailTitle, it) },
        NotificationLayout(title, text),
    ).filter { it.body.isNotBlank() }.distinct()
    val layouts = readableLayouts.ifEmpty { listOf(NotificationLayout(title, text)) }
    val candidates = layouts.mapNotNull { layout ->
        PaymentRecognition.fromNotification(packageName, layout.title, layout.body, key, postedAtMillis)
    }

    if (candidates.isEmpty()) {
        val reasons = readableLayouts.map { PaymentRecognition.rejectionReason(packageName, it.title, it.body) }
        val reason = when {
            "格式未匹配" in reasons -> "格式未匹配"
            "金额缺失或不明确" in reasons -> "金额缺失或不明确"
            "未确认成功状态" in reasons -> "未确认成功状态"
            lines.isNotEmpty() && inboxText == null -> "列表内容过长或不完整"
            else -> "通知正文缺失"
        }
        return PaymentContentResult(null, reason)
    }

    val amounts = candidates.map(PaymentCandidate::amountMinor).filter { it > 0 }.distinct()
    val directions = candidates.map(PaymentCandidate::direction).filter { it != "UNKNOWN" }.distinct()
    val eventKinds = candidates.map(PaymentCandidate::eventKind).distinct()
    val merchants = candidates.map(PaymentCandidate::merchant).filter(String::isNotBlank).distinct()
    val transactions = candidates.filter(PaymentCandidate::hasTransactionReference)
        .map(PaymentCandidate::fingerprint).distinct()
    val fundingHints = candidates.map(PaymentCandidate::fundingHint).filter(String::isNotBlank).distinct()
    val identityConflict = eventKinds.size > 1 || transactions.size > 1
    // Installment layouts keep the funding hint when the amount is absent and clear it when amounts conflict.
    val installmentAmountConflict = installmentFundingForSource(packageName) != null &&
        candidates.any { it.amountMinor == 0L && it.fundingHint.isEmpty() }
    val amountConflict = amounts.size > 1 || transactions.size > 1 || installmentAmountConflict
    val directionConflict = directions.size > 1 || identityConflict
    val completedReceipt = candidates.any { !it.reviewRequired && (it.direction == "INCOME" || it.eventKind != "PAYMENT") }
    if (completedReceipt && (amountConflict || directionConflict || layouts.any {
            PaymentRecognition.hasConflictingReceiptLayout(packageName, it.title, it.body)
        })
    ) {
        return PaymentContentResult(null, "收款或转账通知内容不一致")
    }
    val hasConflict = amountConflict || directionConflict || merchants.size > 1 || fundingHints.size > 1

    val best = candidates.maxWith(
        compareBy<PaymentCandidate>(
            PaymentCandidate::hasTransactionReference,
            { !it.reviewRequired },
            { it.amountMinor > 0 },
            { it.direction != "UNKNOWN" },
            { it.merchant.isNotBlank() },
        ),
    )
    val amountMinor = if (amountConflict) 0 else amounts.singleOrNull() ?: 0
    val direction = if (directionConflict) "UNKNOWN" else directions.singleOrNull() ?: "UNKNOWN"
    val candidate = best.copy(
        amountMinor = amountMinor,
        merchant = merchants.singleOrNull().orEmpty(),
        direction = direction,
        fundingHint = if (hasConflict) "" else fundingHints.singleOrNull().orEmpty(),
        reviewRequired = best.reviewRequired || hasConflict || amountMinor == 0L || direction == "UNKNOWN",
    )
    val reason = when {
        amountConflict -> "通知金额不一致，请补填金额"
        directionConflict -> "通知收支方向不明确，请核对"
        merchants.size > 1 -> "通知商户信息不一致，请核对"
        fundingHints.size > 1 -> "付款方式不一致，需核对"
        amountMinor == 0L -> "发现可能的资金通知，请补填金额"
        direction == "UNKNOWN" -> "发现可能的资金通知，请选择收支"
        candidate.reviewRequired -> "发现可能的资金通知，请核对"
        else -> "已匹配支付规则"
    }
    return PaymentContentResult(candidate, reason)
}

private data class NotificationLayout(val title: String, val body: String)

private fun joinInboxLines(lines: List<String>): String? {
    if (lines.isEmpty() || lines.size > MAX_INBOX_LINES) return null
    var length = lines.size - 1 // The line separators use one character each.
    for (line in lines) {
        if (line.length > MAX_INBOX_CHARS - length) return null
        val ending = line.trimEnd()
        if (ending.endsWith('…') || ending.endsWith("...")) return null
        length += line.length
    }
    return lines.joinToString("\n")
}

private fun PaymentCandidate.hasTransactionReference(): Boolean = fingerprint.startsWith("transaction:")
