package com.smartledger.prototype

import androidx.room.withTransaction

internal sealed class LedgerWriteException(message: String) : IllegalStateException(message)

internal class CreditLimitNotConfiguredException :
    LedgerWriteException("请先到钱包为该账户填写可用额度，再确认这笔支出。")

internal class WalletAccountUnavailableException :
    LedgerWriteException("所选账户已删除，请重新选择账户。")

internal class LedgerCategoryUnavailableException :
    LedgerWriteException("所选分类已变更，请重新选择分类。")

internal class PossibleDuplicateBillException(val existing: LedgerEntry) :
    LedgerWriteException("发现疑似重复账单，请核对后再记录。")

internal class WalletTransferWriteException(message: String) : LedgerWriteException(message)

internal class RefundWriteException(message: String) : LedgerWriteException(message)

internal suspend fun LedgerDatabase.findPossibleDuplicate(query: SimilarBillQuery): LedgerEntry? {
    if (query.amountMinor <= 0 || query.paidAtMillis <= 0) return null
    if (query.type != "EXPENSE" && query.type != "INCOME" && query.type != "UNKNOWN") return null
    val range = SIMILAR_BILL_MAX_AGE_MILLIS
    val candidates = ledgerDao().findSimilarBillCandidates(
        amountMinor = query.amountMinor,
        currency = query.currency,
        earliest = maxOf(1L, query.paidAtMillis - range),
        latest = minOf(query.paidAtMillis, Long.MAX_VALUE - range) + range,
        direction = query.type.takeUnless { it == "UNKNOWN" },
        excludedId = query.excludedId,
        simulated = query.source == "SIMULATED",
    )
    return selectPossibleDuplicate(query, candidates)
}

internal suspend fun LedgerDatabase.addLedgerEntry(
    entry: LedgerEntry,
    acknowledgedDuplicateId: String? = null,
) = withTransaction {
    saveLedgerEntry(entry, previous = null, acknowledgedDuplicateId = acknowledgedDuplicateId)
}

internal suspend fun LedgerDatabase.editLedgerEntry(
    entry: LedgerEntry,
    acknowledgedDuplicateId: String? = null,
) = withTransaction {
    val previous = checkNotNull(ledgerDao().findById(entry.id))
    saveLedgerEntry(entry, previous, acknowledgedDuplicateId)
}

internal suspend fun LedgerDatabase.deleteLedgerEntry(id: String) = withTransaction {
    val previous = ledgerDao().findById(id) ?: return@withTransaction
    if (previous.refundOfEntryId != null) {
        reverseRefundCredit(previous)
    } else if (previous.type == "TRANSFER") {
        reverseWalletTransfer(previous)
    } else {
        if (ledgerDao().refundedAmountMinor(id) > 0L) {
            throw RefundWriteException("请先删除关联退款，再删除原账单。")
        }
        val expense = previous.creditExpense()
        if (expense != 0L) {
            val account = previous.walletAccountId?.let { walletDao().findById(it) }
            changeAvailableCredit(account, expense)
        }
    }
    check(ledgerDao().deleteById(id) == 1)
}

internal suspend fun LedgerDatabase.confirmPayment(
    fingerprint: String,
    entry: LedgerEntry,
    acknowledgedDuplicateId: String? = null,
): LedgerEntry? = withTransaction {
    if (!paymentInboxDao().resolvePending(fingerprint)) return@withTransaction null
    val saved = saveLedgerEntry(entry, previous = null, acknowledgedDuplicateId = acknowledgedDuplicateId)
    paymentInboxDao().linkConfirmedLedger(fingerprint, entry.id)
    saved
}

private fun LedgerEntry.similarBillQuery() = SimilarBillQuery(
    amountMinor = amountMinor,
    type = type,
    channel = channel,
    eventKind = eventKind,
    paidAtMillis = paidAtMillis,
    merchant = merchant,
    source = source,
    currency = currency,
    excludedId = id,
)

private suspend fun LedgerDatabase.saveLedgerEntry(
    entry: LedgerEntry,
    previous: LedgerEntry?,
    acknowledgedDuplicateId: String?,
): LedgerEntry {
    require(entry.amountMinor > 0)
    if (entry.refundOfEntryId != null || entry.eventKind == "REFUND" || previous?.refundOfEntryId != null) {
        throw RefundWriteException("请从原账单记录退款。退款记录可在账单中删除后重新记录。")
    }
    if (entry.type == "TRANSFER" || previous?.type == "TRANSFER") {
        throw WalletTransferWriteException("请通过转账编辑页处理账户互转。")
    }
    if (previous != null) {
        val directionOrAccountChanged = entry.type != previous.type || entry.walletAccountId != previous.walletAccountId
        if (directionOrAccountChanged || entry.amountMinor < previous.amountMinor) {
            val refunded = ledgerDao().refundedAmountMinor(previous.id)
            if (refunded > 0L && directionOrAccountChanged) {
                throw RefundWriteException("原账单已有退款，请先删除关联退款，再调整收支类型或账户。")
            }
            if (entry.amountMinor < refunded) {
                throw RefundWriteException("账单金额不能低于已退款金额。")
            }
        }
    }
    val query = entry.similarBillQuery()
    if (query != previous?.similarBillQuery()) {
        val existing = findPossibleDuplicate(query)
        if (existing != null && existing.id != acknowledgedDuplicateId) {
            // An exception rolls the pending resolution back along with this ledger transaction.
            throw PossibleDuplicateBillException(existing)
        }
    }
    val account = entry.walletAccountId?.let { id ->
        walletDao().findById(id) ?: run {
            if (id != previous?.walletAccountId) throw WalletAccountUnavailableException()
            null
        }
    }
    val previousAccountName = previous?.takeIf { it.walletAccountId == entry.walletAccountId }
        ?.walletAccountName
    val category = entry.categoryId?.let { id ->
        categoryDao().findById(id)?.takeIf { it.type == entry.type }
            ?: throw LedgerCategoryUnavailableException()
    }
    val saved = entry.copy(
        category = category?.name ?: entry.category,
        // Do not deduct migrated expenses from the starting credit the user enters.
        tracksCredit = previous?.tracksCredit ?: (entry.source != "SIMULATED"),
        walletAccountName = account?.name ?: previousAccountName,
    )

    val previousExpense = previous?.creditExpense() ?: 0L
    val currentExpense = saved.creditExpense()
    if (previous?.walletAccountId == saved.walletAccountId) {
        changeAvailableCredit(account, Math.subtractExact(previousExpense, currentExpense))
    } else {
        if (previousExpense != 0L) {
            val previousAccount = previous?.walletAccountId?.let { walletDao().findById(it) }
            changeAvailableCredit(previousAccount, previousExpense)
        }
        changeAvailableCredit(account, -currentExpense)
    }

    if (previous == null) ledgerDao().insert(saved) else check(ledgerDao().update(saved) == 1)
    return saved
}

private fun LedgerEntry.creditExpense(): Long =
    if (tracksCredit && type == "EXPENSE" && walletAccountId != null) amountMinor else 0L

internal suspend fun LedgerDatabase.changeAvailableCredit(account: WalletAccount?, delta: Long) {
    if (delta == 0L || account == null || WalletKinds.find(account.kind)?.group?.usesCreditLimit != true) return
    val available = account.availableCreditMinor ?: throw CreditLimitNotConfiguredException()
    check(walletDao().setAvailableCredit(account.id, Math.addExact(available, delta)) == 1)
}
