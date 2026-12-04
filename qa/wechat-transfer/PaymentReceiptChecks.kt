package com.smartledger.prototype

private const val OBSERVED = 1_796_367_000_000L

private fun alipayPage(vararg labels: String): PaymentCandidate? =
    recognizeCheckoutScreen(PaymentSources.ALIPAY, labels.toList(), OBSERVED, "receipt-visit")

private fun notice(packageName: String, title: String, body: String): PaymentCandidate? =
    PaymentRecognition.fromNotification(packageName, title, body, "receipt-notice", OBSERVED)

private fun expectBill(
    candidate: PaymentCandidate?,
    amount: Long,
    direction: String,
    event: String = "PAYMENT",
    funding: String = "",
) {
    checkNotNull(candidate)
    check(candidate.amountMinor == amount && candidate.direction == direction && candidate.eventKind == event) {
        "Unexpected receipt amount, direction or kind: $candidate"
    }
    check(candidate.fundingHint == funding && !candidate.reviewRequired)
}

fun main() {
    val alipay = PaymentSources.ALIPAY
    val wechat = PaymentSources.WECHAT

    val receiptNotice = "你已成功收款0.01元."
    val credited = "已转入余额 做生意收钱提现免费 >>"
    expectBill(notice(alipay, receiptNotice, credited), 1, "INCOME", funding = "ALIPAY_BALANCE")
    expectBill(
        evaluatePaymentContent(alipay, receiptNotice, "", "", emptyList(), "title-only", OBSERVED).candidate,
        1, "INCOME",
    )
    expectBill(notice(alipay, "你已成功支付0.01元.", "付款方式：余额"), 1, "EXPENSE", funding = "ALIPAY_BALANCE")
    check(notice(alipay, "支付宝", "收款邀请 0.01元") == null)
    check(notice(alipay, receiptNotice, "已退款") == null)
    check(notice(alipay, receiptNotice, "收款金额：0.02元") == null)
    check(evaluatePaymentContent(alipay, receiptNotice, credited, "收款成功 0.02元", emptyList(), "conflict", OBSERVED, "支付宝").candidate == null)

    expectBill(alipayPage("支付成功", "¥", "0.10", "完成"), 10, "EXPENSE")
    expectBill(alipayPage("付款成功", "付款金额：￥1.23", "支付方式：银行卡（尾号1234）"), 123, "EXPENSE", funding = "CARD:1234")
    expectBill(alipayPage("支付成功", "¥0.10", "交易方式", "余额宝"), 10, "EXPENSE", funding = "YUEBAO")
    expectBill(alipayPage("收款成功", "0.10", "元", "已转入余额", "完成"), 10, "INCOME", funding = "ALIPAY_BALANCE")
    expectBill(alipayPage("你已成功收款0.01元."), 1, "INCOME")
    check(alipayPage("待付款", "¥0.10", "完成") == null)
    check(alipayPage("收款成功", "¥0.10", "收款失败", "完成") == null)
    check(alipayPage("收款成功", "¥0.10", "付款成功", "完成") == null)
    check(alipayPage("付款成功", "¥0.10", "实付金额：¥0.20", "完成") == null)
    check(alipayPage("支付成功", "¥0.00", "完成") == null)

    expectBill(
        notice(wechat, "微信转账", "你已收款，资金已存入零钱\n收款金额：¥0.01"),
        1, "INCOME", "TRANSFER", "WECHAT_BALANCE",
    )
    expectBill(
        notice(wechat, "微信红包", "你已成功领取微信红包\n红包金额：¥0.01\n资金已存入零钱"),
        1, "INCOME", "RED_PACKET", "WECHAT_BALANCE",
    )
    expectBill(notice(wechat, "微信红包", "红包发送成功\n红包金额：¥0.01"), 1, "EXPENSE", "RED_PACKET")
    check(notice(wechat, "示例联系人", "[微信红包]") == null)
    check(notice(wechat, "微信红包", "收到一个红包，请领取") == null)
    check(notice(wechat, "微信转账", "待收款\n转账金额：¥0.01") == null)
    check(PaymentRecognition.fromMoneyMessage(wechat, "微信红包", "红包领取成功\n红包金额：¥0.01", "chat", OBSERVED, "示例联系人") == null)

    val transaction = "TEST123456789"
    val noticeId = notice(alipay, "你已成功支付0.10元.", "支付单号：$transaction")?.fingerprint
    val pageId = alipayPage("支付成功", "¥0.10", "支付单号", transaction, "完成")?.fingerprint
    check(noticeId != null && noticeId == pageId && pageId.startsWith("transaction:"))
    println("Alipay and WeChat payment notices and Alipay checkout fixtures passed")
}
