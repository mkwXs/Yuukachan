package com.smartledger.prototype

import androidx.room.withTransaction

internal suspend fun LedgerDatabase.recordRefund(
    originalId: String,
    refundId: String,
    amountMinor: Long,
    note: String,
    paidAtMillis: Long,
) = withTransaction {
    if (amountMinor <= 0L) throw RefundWriteException("请输入大于零的退款金额。")
    if (paidAtMillis <= 0L) throw RefundWriteException("请选择有效的退款时间。")

    val ledger = ledgerDao()
    val trimmedNote = note.trim()
    val existing = ledger.findById(refundId)
    if (existing != null) {
        if (existing.refundOfEntryId == originalId && existing.amountMinor == amountMinor &&
            existing.note == trimmedNote && existing.paidAtMillis == paidAtMillis
        ) return@withTransaction
        throw RefundWriteException("这笔记录已保存，请从账单明细打开。")
    }

    val original = ledger.findById(originalId) ?: throw RefundWriteException("原账单已不存在。")
    val oppositeType = when (original.type) {
        "EXPENSE" -> "INCOME"
        "INCOME" -> "EXPENSE"
        else -> throw RefundWriteException("这笔账单不支持退款。")
    }
    if (original.refundOfEntryId != null || original.eventKind == "REFUND") {
        throw RefundWriteException("退款记录不能再次退款。")
    }
    val remaining = original.amountMinor - ledger.refundedAmountMinor(originalId)
    if (remaining <= 0L) throw RefundWriteException("这笔账单已全额退款。")
    if (amountMinor > remaining) throw RefundWriteException("退款金额不能超过剩余可退金额。")

    val account = original.walletAccountId?.let { walletDao().findById(it) }
    val creditedAccount = account?.takeIf {
        original.type == "EXPENSE" && original.tracksCredit && WalletKinds.find(it.kind)?.group?.usesCreditLimit == true
    }
    adjustRefundCredit(creditedAccount, amountMinor)
    val refund = LedgerEntry(
        id = refundId,
        amountMinor = amountMinor,
        category = "退款",
        merchant = original.merchant,
        note = trimmedNote,
        paidAtMillis = paidAtMillis,
        source = if (original.source == "SIMULATED") "SIMULATED" else "MANUAL",
        currency = original.currency,
        type = oppositeType,
        channel = original.channel,
        walletAccountId = original.walletAccountId,
        walletAccountName = original.walletAccountName,
        eventKind = "REFUND",
        tracksCredit = creditedAccount != null,
        refundOfEntryId = originalId,
        tracksWalletBalance = original.source != "SIMULATED" && account?.isFundsAccount() == true,
    )
    changeWalletBalance(account, refund.walletBalanceDelta())
    ledger.insert(refund)
}

// Called in the transaction that removes a refund. tracksCredit records whether it restored credit.
internal suspend fun LedgerDatabase.reverseRefundCredit(refund: LedgerEntry) {
    if (!refund.tracksCredit) return
    val account = refund.walletAccountId?.let { walletDao().findById(it) }
    adjustRefundCredit(account, -refund.amountMinor)
}

private suspend fun LedgerDatabase.adjustRefundCredit(account: WalletAccount?, delta: Long) {
    try {
        changeAvailableCredit(account, delta)
    } catch (_: ArithmeticException) {
        throw RefundWriteException("调整后的可用额度超出可记录范围。")
    }
}
