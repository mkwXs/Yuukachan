package com.smartledger.prototype

import java.math.BigInteger

internal enum class WalletGroup(val label: String, val usesCreditLimit: Boolean = false) {
    FUNDS("普通资金"),
    CREDIT_CARD("信用卡", usesCreditLimit = true),
    PAY_LATER("花呗与月付", usesCreditLimit = true),
    OTHER_DEBT("普通与分期债务"),
}

internal data class WalletKind(val code: String, val label: String, val group: WalletGroup)

internal object WalletKinds {
    val values = listOf(
        WalletKind("CASH", "现金", WalletGroup.FUNDS),
        WalletKind("BANK", "银行卡", WalletGroup.FUNDS),
        WalletKind("E_WALLET", "电子钱包", WalletGroup.FUNDS),
        WalletKind("OTHER_ASSET", "其他资产", WalletGroup.FUNDS),
        WalletKind("CREDIT_CARD", "信用卡", WalletGroup.CREDIT_CARD),
        WalletKind("PAY_LATER", "花呗／月付", WalletGroup.PAY_LATER),
        WalletKind("OTHER_DEBT", "普通债务", WalletGroup.OTHER_DEBT),
        WalletKind("INSTALLMENT_DEBT", "分期债务", WalletGroup.OTHER_DEBT),
    )

    fun find(code: String): WalletKind? = values.firstOrNull { it.code == code }
}

internal fun WalletAccount.usesCreditLimit(): Boolean =
    WalletKinds.find(kind)?.group?.usesCreditLimit == true

internal val LedgerEntry.isCreditRepayment: Boolean get() = type == "REPAYMENT"

internal fun String.paymentDirection(): String = if (this == "REPAYMENT") "INCOME" else this

internal fun isCreditRepayment(direction: String, account: WalletAccount?, simulated: Boolean): Boolean =
    direction.paymentDirection() == "INCOME" && account?.usesCreditLimit() == true && !simulated

internal fun shouldRecordCreditRepayment(
    direction: String,
    accountId: String?,
    account: WalletAccount?,
    simulated: Boolean,
    previous: LedgerEntry?,
): Boolean {
    if (accountId != null && accountId == previous?.walletAccountId) {
        // A legacy income entry may already be covered by a manual credit adjustment.
        if (previous.type == "INCOME") return false
        if (previous.isCreditRepayment && account == null) return direction.paymentDirection() == "INCOME" && !simulated
    }
    return isCreditRepayment(direction, account, simulated)
}

internal data class WalletTotals(
    val assets: BigInteger,
    val creditCardsAvailable: BigInteger,
    val payLaterAvailable: BigInteger,
    val otherDebts: BigInteger,
    val creditAccountsNeedingSetup: Int,
    val creditCardDebts: BigInteger = BigInteger.ZERO,
    val payLaterDebts: BigInteger = BigInteger.ZERO,
    val installmentDebts: BigInteger = BigInteger.ZERO,
    val creditAccountsWithUnknownDebt: Int = 0,
) {
    val availableCredit: BigInteger get() = creditCardsAvailable + payLaterAvailable
    val totalDebts: BigInteger get() = otherDebts + creditCardDebts + payLaterDebts
    val ordinaryDebts: BigInteger get() = otherDebts - installmentDebts
    val netAssets: BigInteger get() = assets - totalDebts
}

internal fun WalletAccount.creditDebtMinor(): BigInteger? {
    val limit = totalCreditLimitMinor
    val available = availableCreditMinor
    if (limit != null && available != null) {
        return (BigInteger.valueOf(limit) - BigInteger.valueOf(available)).max(BigInteger.ZERO)
    }
    return amountMinor.takeIf { it > 0L }?.let(BigInteger::valueOf)
}

internal fun walletTotals(accounts: List<WalletAccount>): WalletTotals {
    val amounts = WalletGroup.entries.associateWith { BigInteger.ZERO }.toMutableMap()
    var creditAccountsNeedingSetup = 0
    var creditCardDebts = BigInteger.ZERO
    var payLaterDebts = BigInteger.ZERO
    var installmentDebts = BigInteger.ZERO
    var unknownCreditDebts = 0
    for (account in accounts) {
        val group = WalletKinds.find(account.kind)?.group ?: continue
        if (group.usesCreditLimit) {
            val debt = account.creditDebtMinor()
            when {
                debt == null -> unknownCreditDebts++
                group == WalletGroup.CREDIT_CARD -> creditCardDebts += debt
                else -> payLaterDebts += debt
            }
        }
        if (account.kind == "INSTALLMENT_DEBT") installmentDebts += BigInteger.valueOf(account.amountMinor)
        val amount = if (group.usesCreditLimit) {
            account.availableCreditMinor.takeIf { account.totalCreditLimitMinor != null }
        } else account.amountMinor
        if (amount == null) {
            creditAccountsNeedingSetup++
            continue
        }
        amounts[group] = amounts.getValue(group) + BigInteger.valueOf(amount)
    }
    return WalletTotals(
        assets = amounts.getValue(WalletGroup.FUNDS),
        creditCardsAvailable = amounts.getValue(WalletGroup.CREDIT_CARD),
        payLaterAvailable = amounts.getValue(WalletGroup.PAY_LATER),
        otherDebts = amounts.getValue(WalletGroup.OTHER_DEBT),
        creditAccountsNeedingSetup = creditAccountsNeedingSetup,
        creditCardDebts = creditCardDebts,
        payLaterDebts = payLaterDebts,
        installmentDebts = installmentDebts,
        creditAccountsWithUnknownDebt = unknownCreditDebts,
    )
}

private val walletDecimalInput = Regex("^[0-9]{1,14}(?:\\.[0-9]{1,2})?$")
private val creditDecimalInput = Regex("^-?[0-9]{1,17}(?:\\.[0-9]{1,2})?$")

internal fun parseWalletAmount(input: String): Long? {
    val text = input.trim()
    if (!walletDecimalInput.matches(text)) return null
    val yuan = text.substringBefore('.').toLong()
    val cents = text.substringAfter('.', "").padEnd(2, '0').toLong()
    return yuan * 100L + cents
}

internal fun parseAvailableCredit(input: String): Long? {
    val text = input.trim()
    if (!creditDecimalInput.matches(text)) return null
    return (text.substringBefore('.') + text.substringAfter('.', "").padEnd(2, '0')).toLongOrNull()
}

internal fun formatWalletAmount(value: BigInteger): String {
    val (yuan, cents) = value.abs().divideAndRemainder(BigInteger.valueOf(100L))
    val sign = if (value.signum() < 0) "-" else ""
    return "${sign}¥$yuan.${cents.toString().padStart(2, '0')}"
}
