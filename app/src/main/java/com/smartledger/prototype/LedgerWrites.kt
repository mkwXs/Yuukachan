package com.smartledger.prototype

import androidx.room.withTransaction
import java.math.BigInteger

internal sealed class LedgerWriteException(message: String) : IllegalStateException(message)

internal class CreditLimitNotConfiguredException :
    LedgerWriteException("请先到钱包为该账户填写可用额度，再保存这笔账单。")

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
        includeRepayments = query.source != "IMPORTED",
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
        val creditDelta = previous.creditDelta()
        if (creditDelta.signum() != 0) {
            val account = previous.walletAccountId?.let { walletDao().findById(it) }
            changeAvailableCredit(account, creditDelta.negate())
        }
    }
    if (previous.tracksWalletBalance) {
        val account = previous.walletAccountId?.let { walletDao().findById(it) }
        changeWalletBalance(account, previous.walletBalanceDelta().negate())
    }
    check(ledgerDao().deleteById(id) == 1)
}

internal suspend fun LedgerDatabase.confirmPayment(
    fingerprint: String,
    entry: LedgerEntry,
    acknowledgedDuplicateId: String? = null,
): LedgerEntry? = withTransaction {
    confirmPendingPayment(fingerprint, entry, acknowledgedDuplicateId)
}

internal suspend fun LedgerDatabase.saveConfirmedWeChatTransfer(
    candidate: PaymentCandidate,
    entry: LedgerEntry,
    acknowledgedDuplicateId: String? = null,
): LedgerEntry? = withTransaction {
    require(candidate.isWeChatTransferReceipt() && candidate.fromCheckoutScreen && !candidate.simulated &&
        candidate.amountMinor > 0L && candidate.paidAtMillis > 0L && candidate.fingerprint.isNotBlank())
    require(entry.type == candidate.direction && entry.eventKind == candidate.eventKind &&
        entry.channel == candidate.channel && entry.source != "SIMULATED")
    registerAndConfirmWeChatPayment(candidate, entry, acknowledgedDuplicateId)
}

internal fun PaymentCandidate.isEditableWeChatPage(): Boolean =
    channel == "微信支付" && fromCheckoutScreen && !simulated && amountMinor >= 0L &&
        paidAtMillis > 0L && fingerprint.length in 1..128 && fingerprint.isNotBlank() &&
        direction in setOf("", "INCOME", "EXPENSE") && eventKind in setOf("PAYMENT", "TRANSFER", "RED_PACKET")

internal suspend fun LedgerDatabase.saveConfirmedWeChatPage(
    candidate: PaymentCandidate,
    entry: LedgerEntry,
    acknowledgedDuplicateId: String? = null,
): LedgerEntry? = withTransaction {
    require(candidate.isEditableWeChatPage())
    require(entry.type == "INCOME" || entry.type == "EXPENSE")
    require(entry.amountMinor > 0L && entry.channel == candidate.channel && entry.eventKind == candidate.eventKind &&
        entry.paidAtMillis == candidate.paidAtMillis && entry.source == "CHECKOUT_SCREEN")

    val confirmed = candidate.copy(
        amountMinor = entry.amountMinor,
        direction = entry.type,
        fundingHint = candidate.fundingHint.takeIf { entry.type == candidate.direction }.orEmpty(),
        // A correction made in the form is not independent evidence for matching two sources.
        reviewRequired = candidate.reviewRequired || entry.amountMinor != candidate.amountMinor ||
            entry.type != candidate.direction,
    )
    val exactPending = paymentInboxDao().pendingCandidate(candidate.fingerprint)?.takeIf {
        it.channel == candidate.channel && it.eventKind == candidate.eventKind && !it.simulated
    }
    registerAndConfirmWeChatPayment(confirmed, entry, acknowledgedDuplicateId, exactPending)
}

private suspend fun LedgerDatabase.registerAndConfirmWeChatPayment(
    candidate: PaymentCandidate,
    entry: LedgerEntry,
    acknowledgedDuplicateId: String?,
    exactPending: PaymentCandidate? = null,
): LedgerEntry? {
    if (ledgerDao().findById(candidate.fingerprint) != null) return null

    // The transient pending row and its confirmation share one transaction.
    val pending = exactPending ?: paymentInboxDao().offerScreenPaymentWithPending(candidate).pending ?: return null
    return checkNotNull(
        confirmPendingPayment(pending.fingerprint, entry.copy(id = candidate.fingerprint), acknowledgedDuplicateId),
    )
}

private suspend fun LedgerDatabase.confirmPendingPayment(
    fingerprint: String,
    entry: LedgerEntry,
    acknowledgedDuplicateId: String?,
): LedgerEntry? {
    if (!paymentInboxDao().resolvePending(fingerprint)) return null
    val saved = saveLedgerEntry(entry, previous = null, acknowledgedDuplicateId = acknowledgedDuplicateId)
    paymentInboxDao().linkConfirmedLedger(fingerprint, entry.id)
    return saved
}

private fun LedgerEntry.similarBillQuery() = SimilarBillQuery(
    amountMinor = amountMinor,
    type = type.paymentDirection(),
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
    val account = entry.walletAccountId?.let { id ->
        walletDao().findById(id) ?: run {
            if (id != previous?.walletAccountId) throw WalletAccountUnavailableException()
            null
        }
    }
    val sameAccount = previous != null && previous.walletAccountId == entry.walletAccountId
    val repayment = shouldRecordCreditRepayment(entry.type, entry.walletAccountId, account, entry.source == "SIMULATED", previous)
    val savedType = if (repayment) "REPAYMENT" else entry.type.paymentDirection()
    if (previous != null) {
        val directionOrAccountChanged = savedType != previous.type || !sameAccount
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
    val categoryId = entry.categoryId.takeUnless { repayment }
    val category = categoryId?.let { id ->
        categoryDao().findById(id)?.takeIf { it.type == savedType }
            ?: throw LedgerCategoryUnavailableException()
    }
    val saved = entry.copy(
        type = savedType,
        categoryId = categoryId,
        category = if (repayment) "还款" else category?.name ?: entry.category,
        // Do not deduct migrated expenses from the starting credit the user enters.
        tracksCredit = repayment || (previous?.tracksCredit ?: (entry.source != "SIMULATED")),
        // Only new postings and explicit account assignments enter the balance. A
        // same-account edit cannot tell us whether an old bill was reconciled by hand.
        tracksWalletBalance = entry.source != "SIMULATED" &&
            (savedType == "INCOME" || savedType == "EXPENSE") && account?.isFundsAccount() == true &&
            (!sameAccount || previous?.tracksWalletBalance == true),
        walletAccountName = account?.name ?: previous?.walletAccountName?.takeIf { sameAccount },
    )

    val previousCreditDelta = previous?.creditDelta() ?: BigInteger.ZERO
    val currentCreditDelta = saved.creditDelta()
    if (sameAccount) {
        changeAvailableCredit(account, currentCreditDelta - previousCreditDelta)
    } else {
        if (previousCreditDelta.signum() != 0) {
            val previousAccount = previous?.walletAccountId?.let { walletDao().findById(it) }
            changeAvailableCredit(previousAccount, previousCreditDelta.negate())
        }
        changeAvailableCredit(account, currentCreditDelta)
    }

    val previousWalletDelta = previous?.walletBalanceDelta() ?: BigInteger.ZERO
    val currentWalletDelta = saved.walletBalanceDelta()
    if (previous?.walletAccountId == saved.walletAccountId) {
        changeWalletBalance(account, currentWalletDelta - previousWalletDelta)
    } else {
        if (previousWalletDelta.signum() != 0) {
            val previousAccount = previous?.walletAccountId?.let { walletDao().findById(it) }
            changeWalletBalance(previousAccount, previousWalletDelta.negate())
        }
        changeWalletBalance(account, currentWalletDelta)
    }

    if (previous == null) ledgerDao().insert(saved) else check(ledgerDao().update(saved) == 1)
    return saved
}

private fun LedgerEntry.creditDelta(): BigInteger {
    if (!tracksCredit || walletAccountId == null) return BigInteger.ZERO
    return when (type) {
        "EXPENSE" -> amountMinor.toBigInteger().negate()
        "REPAYMENT" -> amountMinor.toBigInteger()
        else -> BigInteger.ZERO
    }
}

internal fun WalletAccount.isFundsAccount(): Boolean = WalletKinds.find(kind)?.group == WalletGroup.FUNDS

internal fun LedgerEntry.walletBalanceDelta(): BigInteger {
    if (!tracksWalletBalance) return BigInteger.ZERO
    return when (type) {
        "INCOME" -> amountMinor.toBigInteger()
        "EXPENSE" -> amountMinor.toBigInteger().negate()
        else -> error("Unsupported wallet balance posting type: $type")
    }
}

internal suspend fun LedgerDatabase.changeWalletBalance(account: WalletAccount?, delta: BigInteger) {
    if (delta.signum() == 0 || account == null) return
    check(account.isFundsAccount())
    val updated = account.amountMinor.toBigInteger() + delta
    if (updated.bitLength() > 63) throw ArithmeticException("Wallet balance exceeds integer range")
    check(walletDao().setBalance(account.id, updated.toLong()) == 1)
}

internal suspend fun LedgerDatabase.changeAvailableCredit(account: WalletAccount?, delta: Long) =
    changeAvailableCredit(account, delta.toBigInteger())

private suspend fun LedgerDatabase.changeAvailableCredit(account: WalletAccount?, delta: BigInteger) {
    if (delta.signum() == 0 || account?.usesCreditLimit() != true) return
    val available = account.availableCreditMinor ?: throw CreditLimitNotConfiguredException()
    val updated = available.toBigInteger() + delta
    if (updated.bitLength() > 63) throw ArithmeticException("Available credit exceeds integer range")
    check(walletDao().setAvailableCredit(account.id, updated.toLong()) == 1)
}
