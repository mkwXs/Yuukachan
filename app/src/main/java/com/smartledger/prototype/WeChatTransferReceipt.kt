package com.smartledger.prototype

import java.text.Normalizer
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

private const val WECHAT_RECEIPT_NUMBER = "(?:0|[1-9][0-9]{0,7})(?:\\.[0-9]{1,2})?"
private val wechatReceiptMoney = Regex("(?:¥[ ]*($WECHAT_RECEIPT_NUMBER)(?:[ ]*元)?|($WECHAT_RECEIPT_NUMBER)[ ]*元)")
private val wechatReceiptNumber = Regex(WECHAT_RECEIPT_NUMBER)
private val wechatReceiptStamp = Regex("20[0-9]{2}年[0-9]{1,2}月[0-9]{1,2}日[ ]+[0-9]{2}:[0-9]{2}:[0-9]{2}")
private val wechatReceiptDate = Regex("20[0-9]{2}年[0-9]{1,2}月[0-9]{1,2}日")
private val wechatReceiptClock = Regex("[0-9]{2}:[0-9]{2}:[0-9]{2}")
private val wechatReceiptFormatter = DateTimeFormatter.ofPattern("uuuu年M月d日 HH:mm:ss", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)
private val wechatReceiptId = Regex("[A-Za-z0-9_-]{8,64}")
private val wechatReceiptWhitespace = Regex("[\\t\\p{Zs}]+")
private val wechatReceiptAmountField = Regex("(?:收款金额|转账金额|交易金额|金额|零钱余额|余额)[ :]*.*[¥元].*")
private val wechatReceiptRejectedStatus = Regex(
    "未收款|待收款|待确认收款|对方已收款|你已转账|已退还|转账已退回|已退回|转账失败|支付失败|付款成功|支付成功|待对方收款|等待对方收款",
)
private val wechatReceiptPrefix = setOf("返回", "关闭", "转账", "微信转账", "✓", "✔", "√")
private val wechatReceiptActions = setOf("零钱余额", "账单详情", "转入", "完成")
private val wechatReceiptFields = listOf("转账时间", "收款时间", "转账单号", "交易单号", "交易号")

/** Activity identity is established by WINDOW_STATE_CHANGED, not by generic content-event nodes. */
internal fun isWeChatTransferReceiptActivity(className: String): Boolean =
    className.startsWith("com.tencent.mm.") && className.endsWith(".RemittanceDetailUI")

/** Only these receipt fields are retained by the bounded accessibility collector. No sender/chat text. */
internal fun isWeChatTransferReceiptLabel(label: String): Boolean {
    val value = normalizeWeChatReceiptLabel(label) ?: return false
    return isWeChatReceiptStatus(value) || value == "你已收款" || value == "资金已存入零钱" ||
        value in wechatReceiptPrefix || value in wechatReceiptActions || value == "¥" ||
        wechatReceiptMoney.matches(value) || wechatReceiptNumber.matches(value) ||
        wechatReceiptStamp.matches(value) || wechatReceiptDate.matches(value) || wechatReceiptClock.matches(value) ||
        wechatReceiptAmountField.matches(value) ||
        wechatReceiptRejectedStatus.containsMatchIn(value) ||
        wechatReceiptFields.any { value == it || value.startsWith("$it:") || value.startsWith("$it ") }
}

internal fun isWeChatTransferReceiptIdField(label: String): Boolean =
    normalizeWeChatReceiptLabel(label)?.trimEnd(':', ' ') in setOf("转账单号", "交易单号", "交易号")

internal fun isWeChatTransferReceiptIdValue(label: String): Boolean =
    wechatReceiptId.matches(label) && label.any(Char::isDigit)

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
    val clean = mutableListOf<String>()
    for (label in labels) {
        val value = normalizeWeChatReceiptLabel(label) ?: return null
        if (value.isNotEmpty() && value != clean.lastOrNull()) clean.add(value)
    }
    val status = clean.indices.firstOrNull { index ->
        isWeChatReceiptStatus(clean[index]) ||
            (clean[index] == "你已收款" && clean.getOrNull(index + 1) == "资金已存入零钱")
    } ?: return null
    if (status > 6 || clean.take(status).any { it !in wechatReceiptPrefix }) return null
    if (clean.any(wechatReceiptRejectedStatus::containsMatchIn)) return null
    val statusEnd = status + if (isWeChatReceiptStatus(clean[status])) 1 else 2
    if (clean.drop(statusEnd).any(::isWeChatReceiptStatus)) return null

    val transfer = receiptTimestamp(clean, "转账时间") ?: return null
    val receipt = receiptTimestamp(clean, "收款时间") ?: return null
    if (transfer.index < statusEnd || receipt.index <= transfer.endIndex) return null
    if (transfer.time > receipt.time) return null
    val receiptMillis = try { receipt.time.atZone(zone).toInstant().toEpochMilli() }
        catch (_: DateTimeException) { return null }
    if (receiptMillis <= 0L || receiptMillis > observedAtMillis) return null

    // The received amount must be immediately after the success heading, before balance/time links.
    val header = clean.subList(statusEnd, minOf(transfer.index, statusEnd + 4))
        .takeWhile { it != "零钱余额" }
    val amounts = receiptAmounts(header).distinct()
    val amount = amounts.singleOrNull()?.takeIf { it > 0L } ?: return null
    // Conflicting amounts inside the actual receipt are unsafe. The promotional tail is excluded.
    val coreAmounts = receiptAmounts(clean.subList(statusEnd, receipt.endIndex + 1), includeInline = true).distinct()
    if (coreAmounts.any { it != amount }) return null
    val identifiers = mutableListOf<String>()
    for (field in listOf("转账单号", "交易单号", "交易号")) {
        for (index in clean.indices.filter { isReceiptField(clean[it], field) }) {
            val value = receiptFieldValue(clean, index, field).first
            if (!wechatReceiptId.matches(value) || value.none(Char::isDigit)) return null
            identifiers.add(value)
        }
    }
    val uniqueId = identifiers.distinct()
    if (uniqueId.size > 1) return null
    val fingerprint = uniqueId.singleOrNull()?.let {
        checkoutFingerprint("transaction", packageName, it)
    } ?: checkoutFingerprint("wechat-receipt", packageName, "${transfer.time}|${receipt.time}|$amount")
    return PaymentCandidate(
        amountMinor = amount,
        merchant = "", // The receipt does not require the sender's name.
        channel = PaymentSources.channel(packageName) ?: return null,
        paidAtMillis = receiptMillis,
        fingerprint = fingerprint,
        fundingHint = "WECHAT_BALANCE",
        direction = "INCOME",
        eventKind = "TRANSFER",
        fromCheckoutScreen = true,
    )
}

private data class WeChatReceiptTimestamp(val time: LocalDateTime, val index: Int, val endIndex: Int)

private fun receiptTimestamp(labels: List<String>, field: String): WeChatReceiptTimestamp? {
    val index = labels.indices.filter { isReceiptField(labels[it], field) }.singleOrNull() ?: return null
    val (first, valueIndex) = receiptFieldValue(labels, index, field)
    val split = wechatReceiptDate.matches(first)
    val value = if (split) "$first ${labels.getOrNull(valueIndex + 1).orEmpty()}" else first
    if (!wechatReceiptStamp.matches(value)) return null
    val date = try { LocalDateTime.parse(value, wechatReceiptFormatter) }
        catch (_: DateTimeException) { return null }
    return WeChatReceiptTimestamp(date, index, valueIndex + if (split) 1 else 0)
}

private fun isReceiptField(value: String, field: String): Boolean =
    value == field || value.startsWith("$field:") || value.startsWith("$field ")

private fun receiptFieldValue(labels: List<String>, index: Int, field: String): Pair<String, Int> {
    val inline = labels[index].removePrefix(field).trimStart(' ', ':')
    return if (inline.isNotEmpty()) inline to index else labels.getOrElse(index + 1) { "" } to (index + 1)
}

private fun receiptAmounts(labels: List<String>, includeInline: Boolean = false): List<Long> = labels.flatMapIndexed { index, label ->
    val value = if (label == "¥") "¥${labels.getOrElse(index + 1) { "" }}" else label
    val matches = if (includeInline) wechatReceiptMoney.findAll(value).toList()
        else listOfNotNull(wechatReceiptMoney.matchEntire(value))
    matches.map { match ->
        val number = match.groupValues[1].ifEmpty { match.groupValues[2] }
        number.substringBefore('.').toLong() * 100 + number.substringAfter('.', "").padEnd(2, '0').toLong()
    }
}

private fun isWeChatReceiptStatus(label: String): Boolean =
    label.replace(" ", "") == "你已收款,资金已存入零钱"

private fun normalizeWeChatReceiptLabel(label: String): String? {
    if (label.length > 160 || label.any { it.isISOControl() && it != '\t' }) return null
    return wechatReceiptWhitespace.replace(Normalizer.normalize(label, Normalizer.Form.NFKC).trim(), " ")
}
