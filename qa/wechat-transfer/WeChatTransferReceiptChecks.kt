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
private val packetReceived = listOf(
    "返回", "更多", "示例甲的红包", "合成测试祝福语", "0.10", "元", "已存入零钱，可用于发红包〉", "回复表情到聊天",
)
private val packetSent = listOf(
    "返回", "更多", "示例乙的红包", "合成测试祝福语", "红包金额0.20元，等待对方领取",
    "未领取的红包，将于24小时后发起退款",
)
private val transferPaid = listOf("支付成功", "待示例甲确认收款", "¥ 0.30", "完成")
private val claimedPacket = listOf(
    "返回", "示例甲的红包", "合成测试祝福语", "1个红包共0.01元", "示例乙", "15:22", "0.01元",
)
private val repeatedTransfer = listOf(
    "返回", "你已收款，资金已存入零钱", "￥0.10", "零钱余额", "转账时间", "2026年12月04日 15:26:19",
    "收款时间", "2026年12月04日 15:26:27", "零钱通 七日年化0.91%", "转入", "账单详情",
)
private val repeatedObserved =
    LocalDateTime.of(2026, 12, 4, 15, 26, 45).atZone(receiptZone).toInstant().toEpochMilli()
private val pendingTransfer = listOf(
    "返回", "待你收款", "¥", "0.01", "转账时间", "2026年12月04日 15:36:13", "收款",
    "1天内未确认，将退还给对方。 退还",
)
private val pendingObserved =
    LocalDateTime.of(2026, 12, 4, 15, 47).atZone(receiptZone).toInstant().toEpochMilli()

private fun scoped(page: WeChatPaymentPage?, labels: List<String>): List<String> = buildList {
    for (label in labels) addAll(weChatPaymentLabels(page, label, lastOrNull()))
}
private fun complete(labels: List<String>): PaymentCandidate? =
    recognizeWeChatPaymentPage(PaymentSources.WECHAT, scoped(null, labels), observed, "complete", requireCompleteReceipt = true)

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
        "strict receipt parser still rejects a missing receipt timestamp without a transaction identifier" to {
            val withoutReceipt = base.filterNot { it == "收款时间" || it == "2026年12月04日 00:26:45" }
            recognizeWeChatTransferReceipt(PaymentSources.WECHAT, withoutReceipt, observed) == null
        },
        "receipt time alone gives an independent stable receipt key" to {
            val receiptOnly = base.filterNot { it == "转账时间" || it == "2026年12月03日 16:47:42" }
            val first = parse(receiptOnly)
            first?.paidAtMillis == receiptMillis && first.fingerprint.startsWith("wechat-receipt-time:") &&
                first.fingerprint == parse(receiptOnly, key = "reopen", now = observed + 900_000L)?.fingerprint
        },
        "identified incoming transfer can use observation time when receipt time is absent" to {
            val candidate = parse(base.take(4) + listOf("交易单号", "SYNTHETIC2026120401"))
            candidate?.amountMinor == 8920L && candidate.paidAtMillis == observed &&
                candidate.fingerprint == checkoutFingerprint("transaction", PaymentSources.WECHAT, "SYNTHETIC2026120401")
        },
        "explicit but invalid receipt timestamp cannot be replaced even with a transaction ID" to {
            parse(replaced("2026年12月04日 00:26:45", "时间不明") + listOf("交易单号", "SYNTHETIC2026120401")) == null
        },
        "incoming transfer without a receipt time or identifier is rejected" to { parse(base.take(4)) == null },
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
        "outgoing transfer requires payment success, recipient confirmation status, amount and completion" to {
            val paid = parse(scoped(WeChatPaymentPage.TRANSFER, transferPaid))
            paid?.amountMinor == 30L && paid.direction == "EXPENSE" && paid.eventKind == "TRANSFER" &&
                paid.fundingHint.isEmpty() && paid.merchant.isEmpty() && !paid.reviewRequired &&
                parse(transferPaid.filterNot { it == "完成" }) == null &&
                parse(transferPaid.filterNot { it == "支付成功" }) == null &&
                parse(transferPaid.filterNot { it == "待示例甲确认收款" }) == null
        },
        "outgoing transfer rejects failed payments and competing amounts" to {
            parse(transferPaid + "支付失败") == null &&
                parse(transferPaid.flatMap { if (it == "¥ 0.30") listOf(it, "¥ 0.40") else listOf(it) }) == null
        },
        "received packet uses its own amount and credited balance evidence" to {
            val received = parse(scoped(WeChatPaymentPage.RED_PACKET, packetReceived))
            received?.amountMinor == 10L && received.direction == "INCOME" && received.eventKind == "RED_PACKET" &&
                received.fundingHint == "WECHAT_BALANCE" && received.merchant.isEmpty() &&
                parse(packetReceived.filterNot { it.startsWith("已存入零钱") }) == null
        },
        "waiting recipient is an outgoing packet, without confusing future and actual refunds" to {
            val sent = parse(scoped(WeChatPaymentPage.RED_PACKET, packetSent))
            sent?.amountMinor == 20L && sent.direction == "EXPENSE" && sent.eventKind == "RED_PACKET" &&
                sent.fundingHint.isEmpty() && parse(packetSent + "红包已退回") == null
        },
        "split outgoing packet amount and refund footer are supported" to {
            parse(packetSent.flatMap {
                if (it.startsWith("红包金额")) listOf("红包金额", "0.20", "元", "等待对方领取") else listOf(it)
            })?.amountMinor == 20L
        },
        "wrong packet headings and conflicting credit and send statuses are rejected" to {
            parse(listOf("群聊") + packetReceived) == null &&
                parse(packetReceived + "红包金额0.10元，等待对方领取") == null
        },
        "packet keys are per visit unless an actual transaction identifier exists" to {
            val first = parse(packetReceived, key = "visit-1")
            val second = parse(packetReceived, key = "visit-2")
            val identified = packetReceived + listOf("交易单号", "SYNTHETIC2026120402")
            first?.fingerprint?.startsWith("checkout:") == true && first.fingerprint != second?.fingerprint &&
                parse(identified, key = "visit-1")?.fingerprint ==
                checkoutFingerprint("transaction", PaymentSources.WECHAT, "SYNTHETIC2026120402") &&
                parse(identified, key = "visit-1")?.fingerprint == parse(identified, key = "visit-2")?.fingerprint
        },
        "payment windows are scoped and collection removes names and greetings before recognition" to {
            weChatPaymentPageForActivity("com.tencent.mm.plugin.luckymoney.ui.LuckyMoneyDetailUI") == WeChatPaymentPage.RED_PACKET &&
                weChatPaymentPageForActivity("com.tencent.mm.plugin.remittance.ui.RemittanceResultNewUI") == WeChatPaymentPage.TRANSFER &&
                weChatPaymentPageForActivity("com.tencent.mm.ui.chatting.ChattingUI") == null &&
                weChatPaymentPageForActivity("com.tencent.mm.plugin.luckymoney.ui.LuckyMoneyNewYearSendUI") == null &&
                weChatPaymentPageForActivity("com.other.plugin.luckymoney.ui.LuckyMoneyDetailUI") == null &&
                scoped(WeChatPaymentPage.RED_PACKET, packetReceived).none { "示例甲" in it || "合成测试祝福语" in it } &&
                scoped(WeChatPaymentPage.TRANSFER, transferPaid).none { "示例甲" in it }
        },
        "merged outgoing transfer tolerates controls and reordered amount and recipient" to {
            val merged = listOf("返回按钮", "✔ 支付成功，￥0.01，待示例甲确认收款，完成按钮")
            val candidate = complete(merged)
            candidate?.amountMinor == 1L && candidate.direction == "EXPENSE" &&
                scoped(null, merged).none { "示例甲" in it }
        },
        "named transfer fields accept integer amounts and grouped currency without using balance" to {
            val outgoing = listOf("支付成功", "付款金额", "¥", "1,234.50", "待示例甲确认收款", "完成")
            val incoming = base.flatMap {
                if (it == "¥89.20") listOf("收款金额", "21") else listOf(it)
            }
            complete(outgoing)?.amountMinor == 123450L && complete(incoming)?.amountMinor == 2100L &&
                complete(incoming.flatMap { if (it == "21") listOf("21", "收款金额: 22.00") else listOf(it) }) == null
        },
        "a balance without a transfer amount never prefills the receipt" to {
            val labels = listOf("你已收款，资金已存入零钱", "余额", "153.21")
            weChatVisibleReminderAmount(scoped(WeChatPaymentPage.TRANSFER, labels), WeChatReminderKind.TRANSFER) == null
        },
        "red packet receipt reads named yuan amounts while retaining the correct direction" to {
            val received = packetReceived.filterNot { it == "0.10" || it == "元" } + "实领金额：人民币0.70元"
            val sent = listOf("红包详情", "红包金额", "8", "等待对方领取", "未领取的红包，将于24小时后发起退款")
            complete(received)?.let { it.amountMinor == 70L && it.direction == "INCOME" } == true &&
                complete(sent)?.let { it.amountMinor == 800L && it.direction == "EXPENSE" } == true
        },
        "outgoing transfer reads a labeled payment account without retaining the bank name" to {
            val labels = transferPaid + listOf("付款方式", "招商银行卡（尾号1234）")
            val scoped = scoped(WeChatPaymentPage.TRANSFER, labels)
            complete(labels)?.fundingHint == "CARD:1234" &&
                complete(transferPaid + "支付方式：零钱")?.fundingHint == "WECHAT_BALANCE" &&
                complete(transferPaid + "支付方式：零钱通")?.fundingHint == UNKNOWN_FUNDING_METHOD &&
                scoped.none { "招商" in it }
        },
        "split outgoing transfer combines amount and currency without assuming exact sibling order" to {
            val split = listOf("完成按钮", "支付成功图标", "¥", "0.01", "待", "示例甲", "确认收款")
            complete(split)?.amountMinor == 1L
        },
        "merged incoming transfer preserves the original stable key when receipt fields are reordered" to {
            val merged = listOf(
                "更多选项", "￥89.20，✓ 你已收款，资金已存入零钱",
                "收款时间：2026年12月04日\n00:26:45\n转账时间2026年12月03日16:47:42",
            )
            val candidate = complete(merged)
            candidate?.paidAtMillis == receiptMillis && candidate.amountMinor == 8920L &&
                candidate.fingerprint == parse()?.fingerprint
        },
        "identical timestamps in both parent and child views are accepted" to {
            val merged = base + listOf("转账时间:2026年12月03日16:47:42", "收款时间:2026年12月04日00:26:45")
            complete(merged)?.fingerprint == parse()?.fingerprint
        },
        "unqualified window needs more than one timestamp on a transfer receipt without an ID" to {
            val receiptOnly = base.filterNot { it == "转账时间" || it == "2026年12月03日 16:47:42" }
            complete(receiptOnly) == null && complete(receiptOnly + "交易号：SYNTHETIC2026120403")?.amountMinor == 8920L
        },
        "aggregate red packet accepts credit before framed amount and requires reply evidence in an unqualified window" to {
            val merged = listOf("更多选项", "示例甲的红包，恭喜发财，大吉大利\n已存入零钱，可用于发红包〉 0.01 元 回复表情到聊天")
            val candidate = complete(merged)
            candidate?.amountMinor == 1L && candidate.eventKind == "RED_PACKET" && candidate.direction == "INCOME" &&
                complete(merged.map { it.replace("回复表情到聊天", "") }) == null
        },
        "complete sent packet recognizes its future-only refund footer" to {
            val assembled = listOf("示例甲的红包\n红包金额0.10元,等待对方领取\n未领取的红包，将于24小时后发起退款")
            complete(assembled)?.amountMinor == 10L && complete(assembled + "该红包已退款至零钱") == null &&
                complete(assembled.map { it.substringBefore("未领取的红包") }) == null
        },
        "generic scan rejects explicit chat context and payment-like text without a complete result" to {
            complete(listOf("聊天记录", "示例甲的红包\n0.01 元\n已存入零钱,可用于发红包\n回复表情到聊天")) == null &&
                complete(listOf("待示例甲确认收款", "￥0.01", "完成")) == null
        },
        "claimed red packet list establishes amount but no viewer direction" to {
            val labels = scoped(WeChatPaymentPage.RED_PACKET, claimedPacket)
            weChatClaimedPacketListAmount(labels) == 1L && weChatClaimedPacketListAmount(claimedPacket) == 1L &&
                labels.none { "示例甲" in it || "示例乙" in it } && parse(labels) == null && complete(claimedPacket) == null
        },
        "split total and aggregate claimant row can establish claimed packet evidence" to {
            val labels = listOf("示例甲的红包", "1 个红包共", "0.01", "元", "示例乙 15:22 ￥0.01")
            weChatClaimedPacketListAmount(scoped(null, labels)) == 1L
        },
        "inconsistent, incomplete or refunded claim lists cannot confirm a payment transition" to {
            weChatClaimedPacketListAmount(claimedPacket.dropLast(1)) == null &&
                weChatClaimedPacketListAmount(claimedPacket.dropLast(1) + "0.02元") == null &&
                weChatClaimedPacketListAmount(claimedPacket + "该红包已退款至零钱") == null &&
                weChatClaimedPacketListAmount(claimedPacket.map { it.replace("1个红包", "2个红包") }) == null &&
                weChatClaimedPacketListAmount(claimedPacket.filterNot { it == "15:22" }) == null
        },
        "repeat WeChat transfer in figure 1 creates exactly its own stable receipt identity" to {
            val first = parse(repeatedTransfer, key = "spot-first", now = repeatedObserved)
            val reopened = parse(repeatedTransfer, key = "spot-reopened", now = repeatedObserved + 60_000L)
            val new = parse(repeatedTransfer.map {
                it.replace("15:26:19", "15:26:29").replace("15:26:27", "15:26:37")
            }, key = "spot-new", now = repeatedObserved)
            val paidAt = LocalDateTime.of(2026, 12, 4, 15, 26, 27).atZone(receiptZone).toInstant().toEpochMilli()
            first?.amountMinor == 10L && first.paidAtMillis == paidAt && first.direction == "INCOME" &&
                first.fingerprint == reopened?.fingerprint && first.fingerprint != new?.fingerprint
        },
        "both timestamp headings followed by both split values preserve the figure 1 receipt key" to {
            val columns = repeatedTransfer.take(4) + listOf(
                "转账时间　收款时间", "2026年12月04日 15:26:19 2026年12月04日", "15:26:27", "账单详情",
            )
            val candidate = recognizeWeChatPaymentPage(
                PaymentSources.WECHAT, scoped(null, columns), repeatedObserved, "columns", requireCompleteReceipt = true,
            )
            candidate?.amountMinor == 10L &&
                candidate.fingerprint == parse(repeatedTransfer, now = repeatedObserved)?.fingerprint
        },
        "two-column receipt rejects wrong time order and extra ambiguous values" to {
            val columns = repeatedTransfer.take(4) + listOf(
                "转账时间", "收款时间", "2026年12月04日 15:26:27", "2026年12月04日 15:26:19",
            )
            parse(columns, now = repeatedObserved) == null &&
                parse(columns.take(6) + columns.takeLast(2).reversed() + "2026年12月04日 15:26:40", now = repeatedObserved) == null
        },
        "figure 1 receipt can retain amount between split success labels without a separate currency node" to {
            val split = listOf("返回", "你已收款", "0.10", "资金已存入零钱") + repeatedTransfer.drop(3)
            val candidate = recognizeWeChatPaymentPage(
                PaymentSources.WECHAT, scoped(null, split), repeatedObserved, "split", requireCompleteReceipt = true,
            )
            candidate?.amountMinor == 10L
        },
        "explicit receipt heading, framed amount and both controls allow a manual-review estimate" to {
            val labels = listOf("返回", "你已收款，资金已存入零钱", "￥", "0.10", "零钱余额按钮", "账单详情，链接")
            val scoped = scoped(null, labels)
            val candidate = complete(labels)
            candidate?.amountMinor == 10L && candidate.direction == "INCOME" && candidate.eventKind == "TRANSFER" &&
                candidate.reviewRequired && candidate.paidAtMillis == observed &&
                candidate.fingerprint == checkoutFingerprint("checkout", PaymentSources.WECHAT, "complete") &&
                "零钱余额" in scoped && "账单详情" in scoped &&
                recognizeWeChatTransferReceipt(PaymentSources.WECHAT, scoped, observed) == null
        },
        "manual-review estimate rejects missing controls, bare number, amount conflict and malformed explicit time" to {
            val labels = listOf("你已收款，资金已存入零钱", "￥0.10", "零钱余额", "账单详情")
            complete(labels.dropLast(1)) == null && complete(labels.map { it.removePrefix("￥") }) == null &&
                complete(labels + "￥0.20") == null &&
                complete(labels + "收款时间：2026年13月04日 00:26:45") == null
        },
        "pending incoming transfer is recognized as a waiting cue only and keyed by normalized sent time and amount" to {
            val first = recognizeWeChatPendingTransfer(scoped(WeChatPaymentPage.TRANSFER, pendingTransfer), pendingObserved, "visit-1")
            val reopened = recognizeWeChatPendingTransfer(scoped(null, pendingTransfer.map {
                it.replace("2026年12月04日 15:36:13", "2026年12月4日15:36:13")
            }), pendingObserved + 60_000L, "visit-2")
            val next = recognizeWeChatPendingTransfer(pendingTransfer.map {
                it.replace("15:36:13", "15:36:14")
            }, pendingObserved, "visit-1")
            first?.amountMinor == 1L && first.fingerprint.startsWith("wechat-pending-transfer:") &&
                first.fingerprint == reopened?.fingerprint && first.fingerprint != next?.fingerprint &&
                parse(pendingTransfer, now = pendingObserved) == null
        },
        "pending transfer recognizes merged status and button descriptions without inferring a missing timestamp" to {
            val labels = scoped(null, listOf("返回按钮，待你收款。 ￥0.01，收款，按钮"))
            val first = recognizeWeChatPendingTransfer(labels, pendingObserved, "waiting-1")
            val second = recognizeWeChatPendingTransfer(labels, pendingObserved, "waiting-2")
            first?.amountMinor == 1L && second?.amountMinor == 1L && first.fingerprint != second.fingerprint &&
                recognizeWeChatPendingTransfer(labels, pendingObserved, "waiting-1") == first
        },
        "pending transfer rejects missing collect button, credited or outgoing status and expired views" to {
            fun pending(labels: List<String>, now: Long = pendingObserved) =
                recognizeWeChatPendingTransfer(scoped(null, labels), now, "visit")
            pending(pendingTransfer.filterNot { it == "收款" }) == null &&
                pending(pendingTransfer + "你已收款，资金已存入零钱") == null &&
                pending(pendingTransfer + "待示例联系人确认收款") == null &&
                pending(pendingTransfer + "该笔转账已过期") == null &&
                pending(pendingTransfer, pendingObserved + 86_400_000L) == null &&
                pending(listOf("聊天记录") + pendingTransfer) == null
        },
        "pending transfer rejects malformed or conflicting currency and timestamp evidence" to {
            fun pending(labels: List<String>) =
                recognizeWeChatPendingTransfer(scoped(null, labels), pendingObserved, "visit")
            pending(pendingTransfer + "￥0.012") == null &&
                pending(pendingTransfer + "￥0.20") == null &&
                pending(pendingTransfer.filterNot { it == "¥" }) == null &&
                pending(pendingTransfer + "转账时间：2026年13月04日 15:36:13") == null &&
                pending(pendingTransfer + "转账时间：2026年12月04日 15:36:14") == null
        },
        "new credited packet variant is income with WeChat balance and still requires complete generic layout" to {
            val labels = listOf(
                "返回", "更多", "示例甲的红包", "恭喜发财，大吉大利", "0.10", "元",
                "已存入零钱，可直接转账〉", "回复表情到聊天",
            )
            val candidate = complete(labels)
            candidate?.amountMinor == 10L && candidate.direction == "INCOME" && candidate.eventKind == "RED_PACKET" &&
                candidate.fundingHint == "WECHAT_BALANCE" && complete(labels.dropLast(1)) == null &&
                complete(labels + "红包已退回") == null
        },
        "pending and credited views share an identity from the normalized sent time" to {
            val pending = scoped(null, pendingTransfer)
            val credited = scoped(null, listOf(
                "你已收款，资金已存入零钱", "¥0.01", "零钱余额", "收款时间", "转账时间",
                "2026年12月04日 15:46:10", "2026年12月4日15:36:13", "账单详情",
            ))
            val expected = weChatTransferPageIdentity(pending, pendingObserved)
            expected != null && expected == weChatTransferPageIdentity(credited, pendingObserved) &&
                expected != weChatTransferPageIdentity(credited.map { it.replace("15:36:13", "15:36:14") }, pendingObserved)
        },
        "transfer correlation prefers and obscures a validated transaction ID" to {
            val tx = "CORRELATION0001"
            val first = weChatTransferPageIdentity(pendingTransfer + listOf("交易单号", tx), pendingObserved)
            val second = weChatTransferPageIdentity(listOf("交易单号", tx), pendingObserved)
            val conflicting = weChatTransferPageIdentity(pendingTransfer + listOf("交易单号", "CORRELATION0002"), pendingObserved)
            first != null && !first.contains(tx) && first == second && first != conflicting &&
                first != weChatTransferPageIdentity(pendingTransfer, pendingObserved)
        },
        "missing, malformed and conflicting identities do not correlate pages" to {
            weChatTransferPageIdentity(listOf("待你收款", "¥0.01", "收款"), pendingObserved) == null &&
                weChatTransferPageIdentity(pendingTransfer + listOf("交易号", "invalid!"), pendingObserved) == null &&
                weChatTransferPageIdentity(pendingTransfer + "转账时间：2026年13月04日 15:36:13", pendingObserved) == null &&
                weChatTransferPageIdentity(pendingTransfer + "收款时间：2026年12月04日 15:35:13", pendingObserved) == null
        },
        "visible pending transfer can remind even when the system omits the currency amount and time value" to {
            val labels = scoped(null, listOf("微信", "待你收款，图标", "转账时间", "收款，按钮"))
            recognizeWeChatIncomeReminderPage(labels) == WeChatIncomeReminderPage.PENDING_TRANSFER &&
                recognizeWeChatPendingTransfer(labels, pendingObserved, "no-visible-values") == null &&
                parse(labels, now = pendingObserved) == null
        },
        "split pending heading and refund advisory still require a separate collect button" to {
            val labels = listOf("待你", "收款", "1天内未确认", "将退还给对方。")
            recognizeWeChatIncomeReminderPage(scoped(null, labels)) == null &&
                recognizeWeChatIncomeReminderPage(scoped(null, listOf("收款按钮", "返回") + labels)) ==
                WeChatIncomeReminderPage.PENDING_TRANSFER &&
                recognizeWeChatIncomeReminderPage(scoped(null, labels + "收款按钮" + "转账已退回")) == null
        },
        "credited packet is eligible for a neutral reminder without accessible money" to {
            val labels = listOf("微信", "示例甲的红包", "已存入", "零钱", "回复表情到聊天，按钮")
            recognizeWeChatIncomeReminderPage(scoped(null, labels)) == WeChatIncomeReminderPage.RECEIVED_PACKET &&
                complete(labels) == null &&
                recognizeWeChatIncomeReminderPage(scoped(null, listOf("聊天记录") + labels)) == null &&
                recognizeWeChatIncomeReminderPage(scoped(null, labels + "红包金额0.10元，等待对方领取")) == null &&
                recognizeWeChatIncomeReminderPage(scoped(null, labels + "该红包已退款至零钱")) == null
        },
        "explicit spoken RMB remains tied to complete native payment evidence" to {
            val amountSpoken = pendingTransfer.filterNot { it == "¥" || it == "0.01" } + "人民币 0.01"
            val pending = recognizeWeChatPendingTransfer(scoped(null, amountSpoken), pendingObserved, "with-currency-word")
            val packet = packetReceived.filterNot { it == "0.10" || it == "元" } + "人民币 0.10元"
            pending?.amountMinor == 1L && complete(packet)?.amountMinor == 10L &&
                complete(listOf("人民币 0.10元")) == null
        },
        "field reminder accepts minimal transfer amount and real split time without creating a bill" to {
            val labels = listOf("返回", "人民币", "0.01", "转账时间", "2026年12月04日", "15:36")
            val scoped = scoped(null, labels)
            recognizeWeChatFieldReminder(scoped) == WeChatReminderKind.TRANSFER &&
                recognizeWeChatFieldReminder(scoped(null, labels - "人民币")) == WeChatReminderKind.TRANSFER &&
                recognizeWeChatFieldReminder(scoped, WeChatPaymentPage.RED_PACKET) == null &&
                parse(scoped, now = pendingObserved) == null
        },
        "field reminder rejects absent or invalid times and amounts" to {
            recognizeWeChatFieldReminder(scoped(null, listOf("转账时间", "￥0.01"))) == null &&
                recognizeWeChatFieldReminder(scoped(null, listOf("转账时间", "2026年02月30日", "15:36", "￥0.01"))) == null &&
                recognizeWeChatFieldReminder(scoped(null, listOf("转账时间", "15:36", "￥0.00"))) == null &&
                recognizeWeChatFieldReminder(scoped(null, listOf("转账时间", "15:36", "￥0.01", "￥0.20"))) == null
        },
        "field reminder accepts standalone packet, sent detail and claimed totals without deciding direction" to {
            val bareHeader = scoped(null, listOf("红包", "0.10", "元"))
            val combinedHeader = scoped(WeChatPaymentPage.RED_PACKET, listOf("红包：人民币0.10元"))
            val waiting = scoped(null, packetSent)
            val claim = scoped(null, listOf("示例甲的红包", "3个红包，共0.10元", "0.03元", "0.07元"))
            recognizeWeChatFieldReminder(bareHeader) == WeChatReminderKind.RED_PACKET &&
                recognizeWeChatFieldReminder(scoped(null, listOf("红包", "0.10"))) == WeChatReminderKind.RED_PACKET &&
                recognizeWeChatFieldReminder(combinedHeader) == WeChatReminderKind.RED_PACKET &&
                parse(bareHeader) == null &&
                recognizeWeChatFieldReminder(waiting) == WeChatReminderKind.RED_PACKET &&
                recognizeWeChatFieldReminder(claim) == WeChatReminderKind.RED_PACKET && parse(claim) == null
        },
        "field reminder rejects chat, expired transactions and mismatched page hints" to {
            val packet = listOf("微信红包", "￥0.10")
            recognizeWeChatFieldReminder(scoped(null, listOf("聊天记录") + packet)) == null &&
                recognizeWeChatFieldReminder(scoped(null, packet + "红包已退回")) == null &&
                recognizeWeChatFieldReminder(scoped(null, packet + "红包已过期")) == null &&
                recognizeWeChatFieldReminder(scoped(null, packet), WeChatPaymentPage.TRANSFER) == null &&
                recognizeWeChatFieldReminder(scoped(null, packet + listOf("转账时间", "15:36"))) == null
        },
        "manual confirmation amount shares the exact minimal reminder classification" to {
            val transfer = scoped(null, listOf("0.01", "转账时间", "15:36"))
            val packet = scoped(null, listOf("示例甲的红包", "3个红包，共0.10元", "0.03元", "0.07元"))
            weChatFieldAmount(transfer, WeChatReminderKind.TRANSFER) == 1L &&
                weChatFieldAmount(transfer, WeChatReminderKind.RED_PACKET) == null &&
                weChatFieldAmount(transfer, WeChatReminderKind.TRANSFER, WeChatPaymentPage.RED_PACKET) == null &&
                weChatFieldAmount(packet, WeChatReminderKind.RED_PACKET) == 10L &&
                weChatFieldAmount(transfer + "0.02", WeChatReminderKind.TRANSFER) == null
        },
        "independently verified stronger status can expose amount without minimum receipt time" to {
            val pending = scoped(null, listOf("待你收款", "¥0.01", "收款"))
            recognizeWeChatIncomeReminderPage(pending) == WeChatIncomeReminderPage.PENDING_TRANSFER &&
                weChatFieldAmount(pending, WeChatReminderKind.TRANSFER) == null &&
                weChatVisibleReminderAmount(pending, WeChatReminderKind.TRANSFER) == 1L &&
                weChatVisibleReminderAmount(pending + "¥0.02", WeChatReminderKind.TRANSFER) == null &&
                weChatVisibleReminderAmount(pending + "已退回", WeChatReminderKind.TRANSFER) == null
        },
        "manual time only exposes a complete nonfuture sent timestamp" to {
            val expected = LocalDateTime.of(2026, 12, 4, 15, 36, 13).atZone(receiptZone).toInstant().toEpochMilli()
            weChatFieldTransferTimeMillis(scoped(null, pendingTransfer), pendingObserved, receiptZone) == expected &&
                weChatFieldTransferTimeMillis(scoped(null, pendingTransfer), expected - 1, receiptZone) == null &&
                weChatFieldTransferTimeMillis(listOf("转账时间", "15:36"), pendingObserved, receiptZone) == null &&
                weChatFieldTransferTimeMillis(listOf("收款时间：2026年12月04日 15:36:13"), pendingObserved, receiptZone) == null
        },
        "pending transfer phase still matches when the native collect control is inaccessible" to {
            val labels = scoped(null, pendingTransfer.filterNot { it == "收款" })
            recognizeWeChatIncomingTransferPhase(labels) == WeChatIncomingTransferPhase.PENDING &&
                weChatVisibleReminderAmount(labels, WeChatReminderKind.TRANSFER) == 1L &&
                recognizeWeChatPendingTransfer(labels, pendingObserved, "missing-native-button") == null &&
                parse(labels, now = pendingObserved) == null
        },
        "split pending status is supported with an independent time or a known transfer page" to {
            val split = scoped(null, listOf("返回", "待你", "收款", "转账时间", "15:36"))
            val amountOnly = scoped(null, listOf("待 你 收款", "人民币0.01"))
            recognizeWeChatIncomingTransferPhase(split) == WeChatIncomingTransferPhase.PENDING &&
                recognizeWeChatIncomingTransferPhase(amountOnly, WeChatPaymentPage.TRANSFER) ==
                WeChatIncomingTransferPhase.PENDING &&
                recognizeWeChatIncomingTransferPhase(amountOnly) == null &&
                recognizeWeChatIncomingTransferPhase(scoped(null, listOf("待你", "收款", "¥0.01"))) == null
        },
        "split and coalesced credited states tolerate missing receipt fields without creating a ledger candidate" to {
            val split = scoped(null, listOf(
                "返回", "你已", "收款", "资金已存入", "零钱", "转账时间", "15:36",
            ))
            val coalesced = scoped(WeChatPaymentPage.TRANSFER, listOf(
                "账单详情", "你已收款。资金已存入零钱", "¥0.10",
            ))
            recognizeWeChatIncomingTransferPhase(split) == WeChatIncomingTransferPhase.CREDITED &&
                recognizeWeChatIncomingTransferPhase(coalesced, WeChatPaymentPage.TRANSFER) ==
                WeChatIncomingTransferPhase.CREDITED &&
                weChatVisibleReminderAmount(coalesced, WeChatReminderKind.TRANSFER) == 10L &&
                parse(split, now = pendingObserved) == null &&
                parse(coalesced, now = pendingObserved) == null
        },
        "figure 2 credited transfer phase keeps the amount and exact strict receipt unchanged" to {
            val labels = scoped(null, repeatedTransfer)
            recognizeWeChatIncomingTransferPhase(labels) == WeChatIncomingTransferPhase.CREDITED &&
                weChatVisibleReminderAmount(labels, WeChatReminderKind.TRANSFER) == 10L &&
                parse(labels, now = repeatedObserved)?.amountMinor == 10L
        },
        "partial incoming credit heading requires known transfer context or readable transfer field evidence" to {
            val partial = scoped(null, listOf("你已收款", "¥0.10"))
            val full = scoped(null, listOf("你已收款，资金已存入零钱", "¥0.10"))
            recognizeWeChatIncomingTransferPhase(partial) == null &&
                recognizeWeChatIncomingTransferPhase(partial, WeChatPaymentPage.TRANSFER) ==
                WeChatIncomingTransferPhase.CREDITED &&
                recognizeWeChatIncomingTransferPhase(partial + "收款时间") == WeChatIncomingTransferPhase.CREDITED &&
                recognizeWeChatIncomingTransferPhase(partial + "转账时间") == WeChatIncomingTransferPhase.CREDITED &&
                recognizeWeChatIncomingTransferPhase(full) == WeChatIncomingTransferPhase.CREDITED &&
                parse(partial + "收款时间", now = pendingObserved) == null && parse(full, now = pendingObserved) == null
        },
        "visible transfer phase rejects outgoing, refunded, mixed, and chat contexts" to {
            val receipt = listOf("你已收款", "资金已存入零钱", "¥0.10", "转账时间", "15:36")
            recognizeWeChatIncomingTransferPhase(scoped(null, transferPaid)) == null &&
                recognizeWeChatIncomingTransferPhase(scoped(null, receipt + "待示例甲确认收款")) == null &&
                recognizeWeChatIncomingTransferPhase(scoped(null, receipt + "待你收款")) == null &&
                recognizeWeChatIncomingTransferPhase(scoped(null, receipt + "该笔转账已退回")) == null &&
                recognizeWeChatIncomingTransferPhase(scoped(null, listOf("聊天记录") + receipt)) == null &&
                recognizeWeChatIncomingTransferPhase(scoped(null, receipt), WeChatPaymentPage.RED_PACKET) == null &&
                recognizeWeChatIncomingTransferPhase(scoped(null, receipt + "红包金额0.10元")) == null
        },
    )
    val failed = checks.filterNot { (label, run) ->
        try { run() } catch (error: Throwable) { System.err.println("ERROR: $label (${error.javaClass.simpleName})"); false }
    }
    println("WeChat received transfer: ${checks.size - failed.size}/${checks.size} passed")
    failed.forEach { System.err.println("FAIL: ${it.first}") }
    check(failed.isEmpty())
}
