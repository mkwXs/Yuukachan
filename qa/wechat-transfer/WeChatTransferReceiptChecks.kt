package com.smartledger.prototype

import java.time.LocalDateTime
import java.time.ZoneId

private val receiptZone = ZoneId.systemDefault()
private val observed = LocalDateTime.of(2026, 12, 4, 0, 27, 0).atZone(receiptZone).toInstant().toEpochMilli()
private val receiptMillis = LocalDateTime.of(2026, 12, 4, 0, 26, 45).atZone(receiptZone).toInstant().toEpochMilli()
private val transferMillis = LocalDateTime.of(2026, 12, 3, 16, 47, 42).atZone(receiptZone).toInstant().toEpochMilli()
private val base = listOf(
    "返回", "你已收款，资金已存入零钱", "¥89.20", "零钱余额",
    "转账时间", "2026年12月03日 16:47:42", "收款时间", "2026年12月04日 00:26:45",
    "零钱通 七日年化0.91%", "给小金库再添一笔", "转入", "账单详情",
)
private fun parse(labels: List<String> = base, key: String = "visit-1", now: Long = observed): PaymentCandidate? =
    recognizeCheckoutScreen(PaymentSources.WECHAT, labels, now, key)
private fun replaced(old: String, new: String): List<String> = base.map { if (it == old) new else it }

fun main() {
    val checks = listOf<Pair<String, () -> Boolean>>(
        "received transfer retains INCOME/TRANSFER and WeChat balance funding" to {
            val candidate = parse()
            candidate?.amountMinor == 8920L && candidate.direction == "INCOME" && candidate.eventKind == "TRANSFER" &&
                candidate.fundingHint == "WECHAT_BALANCE" && candidate.channel == "微信支付" &&
                candidate.fromCheckoutScreen && !candidate.reviewRequired && !candidate.simulated && candidate.merchant.isEmpty()
        },
        "receipt time is paidAt rather than sender transfer time" to { parse()?.paidAtMillis == receiptMillis && receiptMillis != transferMillis },
        "advertised yield and promotional tail currency never change received amount" to {
            parse(base + listOf("立即转入¥999.00", "七日年化0.91%"))?.amountMinor == 8920L
        },
        "split currency nodes remain supported" to { parse(base.flatMap { if (it == "¥89.20") listOf("¥", "89.20") else listOf(it) })?.amountMinor == 8920L },
        "split explicit success status remains supported" to {
            parse(base.flatMap { if (it == "你已收款，资金已存入零钱") listOf("你已收款", "资金已存入零钱") else listOf(it) })?.direction == "INCOME"
        },
        "fullwidth currency and colon-labelled timestamps normalize safely" to {
            parse(listOf("你已收款， 资金已存入零钱", "￥89.20", "转账时间：2026年12月03日 16:47:42", "收款时间：2026年12月04日 00:26:45"))?.amountMinor == 8920L
        },
        "split date and clock receipt fields are supported" to {
            parse(base.flatMap { if (it == "2026年12月04日 00:26:45") listOf("2026年12月04日", "00:26:45") else listOf(it) })?.paidAtMillis == receiptMillis
        },
        "same receipt reopening ignores observed time and occurrence key" to {
            parse(key = "visit-1")?.fingerprint == parse(key = "visit-2", now = observed + 86400000L)?.fingerprint
        },
        "different receipt timestamps create separate stable identities" to {
            val first = parse()!!
            val next = parse(replaced("2026年12月04日 00:26:45", "2026年12月04日 00:26:46"))!!
            first.fingerprint.startsWith("wechat-receipt:") && first.fingerprint != next.fingerprint &&
                startsNewCheckoutVisit(CheckoutObservationKind.RESULT, CheckoutObservationKind.RESULT,
                    first.fingerprint, next.fingerprint, false, 1000L)
        },
        "same timestamp different amounts do not collapse" to { parse()?.fingerprint != parse(replaced("¥89.20", "¥90.20"))?.fingerprint },
        "separate transfers received at same second and amount retain separate identities" to {
            parse()?.fingerprint != parse(replaced("2026年12月03日 16:47:42", "2026年12月03日 16:47:43"))?.fingerprint
        },
        "real transaction identifier uses shared hashed transaction identity" to {
            parse(base + listOf("交易单号", "TEST202612040001"))?.fingerprint ==
                checkoutFingerprint("transaction", PaymentSources.WECHAT, "TEST202612040001")
        },
        "other app package cannot use WeChat receipt matcher" to { recognizeWeChatTransferReceipt(PaymentSources.ALIPAY, base, observed) == null },
        "unreceived transfer is rejected" to { parse(replaced("你已收款，资金已存入零钱", "待收款")) == null },
        "sent transfer is rejected" to { parse(replaced("你已收款，资金已存入零钱", "对方已收款")) == null },
        "partial success text without credited balance is rejected" to { parse(replaced("你已收款，资金已存入零钱", "你已收款")) == null },
        "credited balance alone is rejected" to { parse(replaced("你已收款，资金已存入零钱", "资金已存入零钱")) == null },
        "quoted confirmation in a chat is rejected" to { parse(listOf("聊天") + base) == null },
        "transaction history heading is rejected" to { parse(listOf("账单详情") + base) == null },
        "unrelated sender or chat text before status is rejected" to { parse(listOf("任意聊天内容") + base) == null },
        "outgoing status conflict is rejected" to { parse(base + "你已转账") == null },
        "balance or advert amount cannot supply missing receipt amount" to { parse(base.filterNot { it == "¥89.20" } + "¥999.00") == null },
        "zero amount is rejected" to { parse(replaced("¥89.20", "¥0.00")) == null },
        "negative amount is rejected" to { parse(replaced("¥89.20", "-¥89.20")) == null },
        "three decimal currency is rejected" to { parse(replaced("¥89.20", "¥89.201")) == null },
        "annual yield percentage cannot be a receipt amount" to { parse(replaced("¥89.20", "0.91%")) == null },
        "conflicting adjacent currency amounts are rejected" to {
            parse(base.flatMap { if (it == "¥89.20") listOf(it, "¥90.00") else listOf(it) }) == null
        },
        "conflicting inline receipt field amount is rejected" to {
            parse(base.flatMap { if (it == "零钱余额") listOf("收款金额:¥90.00", it) else listOf(it) }) == null
        },
        "missing receipt timestamp is rejected" to { parse(base.filterNot { it == "收款时间" || it == "2026年12月04日 00:26:45" }) == null },
        "missing transfer timestamp is rejected" to { parse(base.filterNot { it == "转账时间" || it == "2026年12月03日 16:47:42" }) == null },
        "invalid calendar date is rejected strictly" to { parse(replaced("2026年12月04日 00:26:45", "2026年02月30日 00:26:45")) == null },
        "receipt before transfer is rejected" to { parse(replaced("2026年12月03日 16:47:42", "2026年12月04日 00:26:46")) == null },
        "future receipt timestamp is rejected" to { parse(replaced("2026年12月04日 00:26:45", "2026年12月04日 00:27:01")) == null },
        "duplicate receipt timestamp field is rejected" to { parse(base + listOf("收款时间", "2026年12月04日 00:26:46")) == null },
        "conflicting transaction identifiers are rejected" to { parse(base + listOf("交易单号", "TEST202612040001", "转账单号", "TEST202612040002")) == null },
        "invalid transaction identifier is rejected" to { parse(base + listOf("交易单号", "invalid!")) == null },
        "nonpositive observation time is rejected" to { parse(now = 0L) == null },
        "receipt activity gate rejects generic content and chat classes" to {
            isWeChatTransferReceiptActivity("com.tencent.mm.plugin.remittance.ui.RemittanceDetailUI") &&
                !isWeChatTransferReceiptActivity("android.widget.FrameLayout") &&
                !isWeChatTransferReceiptActivity("com.tencent.mm.ui.chatting.ChattingUI") &&
                !isWeChatTransferReceiptActivity("com.other.RemittanceDetailUI")
        },
        "collector never retains chat names or advertised yield labels" to {
            isWeChatTransferReceiptLabel("收款时间") && isWeChatTransferReceiptLabel("2026年12月04日 00:26:45") &&
                !isWeChatTransferReceiptLabel("任意聊天内容") && !isWeChatTransferReceiptLabel("SenderName123") &&
                !isWeChatTransferReceiptLabel("零钱通 七日年化0.91%")
        },
    )
    val failed = checks.filterNot { (label, run) ->
        try { run() } catch (error: Throwable) { System.err.println("ERROR: $label (${error.javaClass.simpleName})"); false }
    }
    println("WeChat received transfer: ${checks.size - failed.size}/${checks.size} passed")
    failed.forEach { System.err.println("FAIL: ${it.first}") }
    check(failed.isEmpty())
}
