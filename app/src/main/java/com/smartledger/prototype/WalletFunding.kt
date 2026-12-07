package com.smartledger.prototype

import java.text.Normalizer
import java.util.UUID

internal fun defaultWalletAccountId(candidate: PaymentCandidate, accounts: List<WalletAccount>): String? {
    val hint = candidate.walletSuggestionHint() ?: return null
    return accounts.singleOrNull { account ->
        val name = Normalizer.normalize(account.name, Normalizer.Form.NFKC).filterNot(Char::isWhitespace)
        when (hint) {
            "HUABEI" -> account.kind == "PAY_LATER" && name in huabeiNames
            "MEITUAN_MONTHLY" -> account.kind == "PAY_LATER" && meituanMonthlyName.matches(name)
            "DOUYIN_MONTHLY" -> account.kind == "PAY_LATER" && douyinMonthlyName.matches(name)
            "ALIPAY_BALANCE" -> account.kind in electronicAssets && name in alipayBalanceNames
            "YUEBAO" -> account.kind in electronicAssets && name in yuebaoNames
            "WECHAT_BALANCE" -> account.kind in electronicAssets && name in wechatBalanceNames
            else -> {
                val mask = cardHint.matchEntire(hint)
                mask != null && account.kind in cardKinds && cardSuffix.find(name)?.value == mask.groupValues[1]
            }
        }
    }?.id
}

internal fun PaymentCandidate.walletSuggestionHint(): String? {
    if (fundingHint.isNotEmpty()) return fundingHint.takeIf { walletFundingCaption(it) != null }
    if (simulated || reviewRequired || amountMinor <= 0L || direction !in setOf("EXPENSE", "INCOME")) return null
    return when (channel) {
        "微信支付" -> "WECHAT_BALANCE"
        "支付宝" -> "ALIPAY_BALANCE"
        else -> null
    }
}

private val huabeiNames = setOf("花呗", "花呗账户", "支付宝花呗", "支付宝花呗账户")
private val meituanMonthlyName = Regex("(?:我的)?美团(?:支付)?月付(?:账户|额度)?")
private val douyinMonthlyName = Regex("(?:我的)?抖音(?:支付)?月付(?:账户|额度)?")
private val alipayBalanceNames = setOf("支付宝", "支付宝钱包", "支付宝余额", "支付宝账户", "支付宝账户余额")
private val yuebaoNames = setOf("余额宝", "支付宝余额宝")
private val wechatBalanceNames = setOf("微信", "微信支付", "微信钱包", "微信零钱", "微信零钱账户", "微信余额", "微信支付余额")
private val electronicAssets = setOf("E_WALLET", "OTHER_ASSET")
private val cardKinds = setOf("BANK", "CREDIT_CARD")
private val cardHint = Regex("^CARD:([0-9]{4})$")
private val cardSuffix = Regex("(?<![0-9])[0-9]{4}(?![0-9])(?=[)）\\]]*$)")

internal fun walletFundingCaption(hint: String): String? = when (hint) {
    "HUABEI" -> "花呗"
    "MEITUAN_MONTHLY" -> "美团月付"
    "DOUYIN_MONTHLY" -> "抖音月付"
    "ALIPAY_BALANCE" -> "支付宝余额"
    "YUEBAO" -> "余额宝"
    "WECHAT_BALANCE" -> "微信零钱"
    else -> if (cardHint.matches(hint)) "银行卡" else null
}

internal fun simulateAlipayHuabei(): PaymentCandidate? {
    val key = "simulation:${UUID.randomUUID()}"
    return PaymentRecognition.fromNotification(
        "com.eg.android.AlipayGphone", "支付宝", "已支付¥12.34\n付款方式：花呗",
        key, System.currentTimeMillis(),
    )?.copy(merchant = "示例商户", fingerprint = key, simulated = true)
}
