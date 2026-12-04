package com.smartledger.prototype

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal enum class PaymentScanDisposition { CONFIRMED, POSSIBLE, PENDING, PROCESSED }

internal data class ScannedPayment(
    val candidate: PaymentCandidate,
    val disposition: PaymentScanDisposition,
    val canReview: Boolean = disposition == PaymentScanDisposition.PENDING,
)

internal data class PaymentScanReport(val checked: Int, val hits: List<ScannedPayment>)

internal data class PaymentScanState(val pending: Boolean, val confirmed: Boolean, val archived: Boolean)

internal fun LedgerDatabase.observePaymentScan(
    checked: Int,
    candidates: List<PaymentCandidate>,
): Flow<PaymentScanReport> = invalidationTracker.createFlow("payment_inbox", "ledger_entries")
    .conflate()
    .map {
        withTransaction {
            val inbox = paymentInboxDao()
            val hits = candidates.mapNotNull { candidate ->
                val state = inbox.paymentScanState(candidate.fingerprint)
                if (state?.archived == true) return@mapNotNull null
                val isPending = state?.pending == true
                val disposition = when {
                    state?.confirmed == true -> PaymentScanDisposition.CONFIRMED
                    findPossibleDuplicate(candidate.similarScanQuery()) != null -> PaymentScanDisposition.POSSIBLE
                    isPending -> PaymentScanDisposition.PENDING
                    else -> PaymentScanDisposition.PROCESSED
                }
                ScannedPayment(candidate, disposition, canReview = isPending)
            }
            PaymentScanReport(checked, hits)
        }
    }
    .distinctUntilChanged()

private fun PaymentCandidate.similarScanQuery() = SimilarBillQuery(
    amountMinor = amountMinor,
    type = direction,
    channel = channel,
    eventKind = eventKind,
    paidAtMillis = paidAtMillis,
    merchant = merchant,
    source = when {
        simulated -> "SIMULATED"
        fromCheckoutScreen -> "CHECKOUT_SCREEN"
        else -> "NOTIFICATION"
    },
)

