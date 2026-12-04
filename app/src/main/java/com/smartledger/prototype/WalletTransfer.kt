package com.smartledger.prototype

import androidx.room.withTransaction
import java.math.BigInteger

internal fun WalletAccount.canTransfer(): Boolean = when (WalletKinds.find(kind)?.group) {
    WalletGroup.FUNDS -> true
    WalletGroup.CREDIT_CARD, WalletGroup.PAY_LATER -> availableCreditMinor != null
    WalletGroup.OTHER_DEBT, null -> false
}

internal suspend fun LedgerDatabase.saveWalletTransfer(
    id: String,
    editing: Boolean,
    fromId: String,
    toId: String,
    amountMinor: Long,
    note: String,
    paidAtMillis: Long,
) = withTransaction {
    if (amountMinor <= 0) throw WalletTransferWriteException("请输入大于零的转账金额。")
    if (fromId.isBlank() || toId.isBlank()) throw WalletTransferWriteException("请选择转出和转入账户。")
    if (fromId == toId) throw WalletTransferWriteException("请选择两个不同的账户。")
    if (paidAtMillis <= 0) throw WalletTransferWriteException("请选择有效的转账时间。")

    val draft = LedgerEntry(
        id = id,
        amountMinor = amountMinor,
        category = "账户互转",
        merchant = "",
        note = note.trim(),
        paidAtMillis = paidAtMillis,
        source = "MANUAL",
        type = "TRANSFER",
        eventKind = "TRANSFER",
        walletAccountId = fromId,
        transferToAccountId = toId,
    )

    val ledger = ledgerDao()
    val previous = ledger.findById(id)
    if (editing && previous?.type != "TRANSFER") {
        throw WalletTransferWriteException("这笔转账已无法编辑，请返回账单明细。")
    }
    if (!editing && previous != null) {
        val previousWithoutNames = previous.copy(walletAccountName = null, transferToAccountName = null)
        if (previousWithoutNames == draft) return@withTransaction
        throw WalletTransferWriteException("这笔记录已保存，请从账单明细打开。")
    }

    val accounts = applyTransferBalanceChanges(previous, draft)
    val saved = draft.copy(
        walletAccountName = accounts.getValue(fromId).name,
        transferToAccountName = accounts.getValue(toId).name,
    )
    if (previous == null) ledger.insert(saved) else check(ledger.update(saved) == 1)
}

// Called by deleteLedgerEntry in the transaction that removes the ledger row.
internal suspend fun LedgerDatabase.reverseWalletTransfer(entry: LedgerEntry) {
    applyTransferBalanceChanges(previous = entry, current = null)
}

private suspend fun LedgerDatabase.applyTransferBalanceChanges(
    previous: LedgerEntry?,
    current: LedgerEntry?,
): Map<String, WalletAccount> {
    val changes = linkedMapOf<String, BigInteger>()
    fun include(entry: LedgerEntry, reversing: Boolean) {
        val fromId = entry.walletAccountId
        val toId = entry.transferToAccountId
        if (fromId == null || toId == null || fromId == toId || entry.amountMinor <= 0) {
            throw WalletTransferWriteException("这笔转账的账户或金额信息不完整。")
        }
        val amount = BigInteger.valueOf(entry.amountMinor)
        val debit = if (reversing) amount else amount.negate()
        changes[fromId] = changes.getOrDefault(fromId, BigInteger.ZERO).add(debit)
        changes[toId] = changes.getOrDefault(toId, BigInteger.ZERO).subtract(debit)
    }

    previous?.let { include(it, reversing = true) }
    current?.let { include(it, reversing = false) }
    val wallet = walletDao()
    val accounts = mutableMapOf<String, WalletAccount>()
    for ((id, change) in changes) {
        val account = wallet.findById(id) ?: throw WalletAccountUnavailableException()
        if (!account.canTransfer()) throw WalletTransferWriteException("「${account.name}」暂时无法参与转账。")
        accounts[id] = account
        if (change.signum() == 0) continue

        val credit = WalletKinds.find(account.kind)?.group?.usesCreditLimit == true
        val balance = if (credit) checkNotNull(account.availableCreditMinor) else account.amountMinor
        val updated = BigInteger.valueOf(balance).add(change)
        val requiresFunds = !credit || current?.walletAccountId == id
        if (requiresFunds && change.signum() < 0 && updated.signum() < 0) {
            val balanceLabel = if (credit) "可用额度" else "余额"
            throw WalletTransferWriteException("「${account.name}」${balanceLabel}不足，无法完成这次调整。")
        }
        if (updated < BigInteger.valueOf(Long.MIN_VALUE) || updated > BigInteger.valueOf(Long.MAX_VALUE)) {
            throw WalletTransferWriteException("变更后的账户金额超出可记录范围。")
        }

        val updatedRows = if (credit) wallet.setAvailableCredit(id, updated.toLong())
            else wallet.setBalance(id, updated.toLong())
        check(updatedRows == 1)
    }
    return accounts
}
