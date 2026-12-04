package com.smartledger.prototype

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import java.security.MessageDigest

@Entity(
    tableName = "payment_inbox",
    indices = [Index(value = ["pending", "paidAtMillis", "fingerprint"])],
)
data class PaymentInboxRecord(
    @PrimaryKey val fingerprint: String,
    val amountMinor: Long,
    val merchant: String,
    val channel: String,
    val paidAtMillis: Long,
    val simulated: Boolean,
    val pending: Boolean,
    @ColumnInfo(defaultValue = "''") val fundingHint: String = "",
    @ColumnInfo(defaultValue = "'EXPENSE'") val direction: String = "EXPENSE",
    @ColumnInfo(defaultValue = "'PAYMENT'") val eventKind: String = "PAYMENT",
    @ColumnInfo(defaultValue = "0") val reviewRequired: Boolean = false,
    @ColumnInfo(defaultValue = "0") val fromCheckoutScreen: Boolean = false,
    val confirmedLedgerId: String? = null,
    @ColumnInfo(defaultValue = "0") val archived: Boolean = false,
)

internal fun PaymentInboxRecord.asCandidate() = PaymentCandidate(
    amountMinor = amountMinor,
    merchant = merchant,
    channel = channel,
    paidAtMillis = paidAtMillis,
    fingerprint = fingerprint,
    simulated = simulated,
    fundingHint = fundingHint,
    direction = direction,
    eventKind = eventKind,
    reviewRequired = reviewRequired,
    fromCheckoutScreen = fromCheckoutScreen,
)

@Entity(
    tableName = "checkout_payment_matches",
    indices = [Index(value = ["signature", "source", "paidAtMillis"])],
)
data class CheckoutPaymentMatch(
    @PrimaryKey val fingerprint: String,
    val signature: String,
    val source: Int,
    val paidAtMillis: Long,
    val fundingHint: String,
)

internal data class ScreenPaymentOffer(val added: Boolean, val pending: PaymentCandidate?)

private data class PersistedOffer(val added: Boolean, val fingerprint: String)

private const val NOTIFICATION_SOURCE = 1
private const val SCREEN_SOURCE = 2
private const val CHECKOUT_MATCH_WINDOW_MILLIS = 12_000L

@Dao
abstract class PaymentInboxDao {
    @Query("SELECT fingerprint FROM payment_inbox WHERE pending = 1 OR confirmedLedgerId IS NOT NULL")
    internal abstract suspend fun resetNotificationFingerprints(): List<String>

    // Retain only exact-event tombstones so cleared notifications cannot become fresh candidates.
    @Query(
        """
        UPDATE payment_inbox
        SET archived = 1, pending = 0, amountMinor = 0, merchant = '', channel = '', paidAtMillis = 0,
            simulated = 0, fundingHint = '', direction = 'EXPENSE', eventKind = 'PAYMENT',
            reviewRequired = 0, fromCheckoutScreen = 0, confirmedLedgerId = NULL
        """,
    )
    internal abstract suspend fun archiveAllForReset(): Int

    @Query("DELETE FROM checkout_payment_matches")
    internal abstract suspend fun clearCheckoutMatchesForReset(): Int

    @Query(
        """
        SELECT *
        FROM payment_inbox
        WHERE archived = 0 AND (pending = 1 OR confirmedLedgerId IS NOT NULL)
        ORDER BY paidAtMillis DESC, fingerprint DESC
        """,
    )
    abstract fun observeReviewInbox(): Flow<List<PaymentInboxRecord>>

    @Transaction
    open suspend fun archiveReviewInbox(
        earliestMillis: Long? = null,
        beforeMillis: Long? = null,
    ): List<String> {
        val fingerprints = findReviewFingerprints(earliestMillis, beforeMillis)
        if (fingerprints.isNotEmpty()) {
            check(archiveReviewRows(earliestMillis, beforeMillis) == fingerprints.size)
        }
        return fingerprints
    }

    @Query(
        """
        SELECT fingerprint FROM payment_inbox
        WHERE archived = 0 AND (pending = 1 OR confirmedLedgerId IS NOT NULL)
            AND (:earliestMillis IS NULL OR paidAtMillis >= :earliestMillis)
            AND (:beforeMillis IS NULL OR paidAtMillis < :beforeMillis)
        """,
    )
    protected abstract suspend fun findReviewFingerprints(earliestMillis: Long?, beforeMillis: Long?): List<String>

    @Query(
        """
        UPDATE payment_inbox
        SET archived = 1, pending = 0, amountMinor = 0, merchant = '', channel = '', paidAtMillis = 0,
            simulated = 0, fundingHint = '', direction = 'EXPENSE', eventKind = 'PAYMENT',
            reviewRequired = 0, fromCheckoutScreen = 0
        WHERE archived = 0 AND (pending = 1 OR confirmedLedgerId IS NOT NULL)
            AND (:earliestMillis IS NULL OR paidAtMillis >= :earliestMillis)
            AND (:beforeMillis IS NULL OR paidAtMillis < :beforeMillis)
        """,
    )
    protected abstract suspend fun archiveReviewRows(earliestMillis: Long?, beforeMillis: Long?): Int

    @Transaction
    open suspend fun offer(candidate: PaymentCandidate): Boolean =
        offerCandidate(candidate, NOTIFICATION_SOURCE).added

    @Transaction
    open suspend fun offerScreenPayment(candidate: PaymentCandidate): Boolean =
        offerCandidate(candidate, SCREEN_SOURCE).added

    @Transaction
    internal open suspend fun offerScreenPaymentWithPending(candidate: PaymentCandidate): ScreenPaymentOffer {
        val offer = offerCandidate(candidate, SCREEN_SOURCE)
        val pending = pendingCandidate(offer.fingerprint)?.takeIf {
            it.channel == candidate.channel && it.direction == candidate.direction &&
                it.eventKind == candidate.eventKind &&
                (it.amountMinor == 0L || candidate.amountMinor == 0L || it.amountMinor == candidate.amountMinor)
        }
        return ScreenPaymentOffer(offer.added, pending)
    }

    internal suspend fun pendingCandidate(fingerprint: String): PaymentCandidate? =
        findPendingCandidate(fingerprint)?.asCandidate()

    @Transaction
    open suspend fun enrichScreenPayment(candidate: PaymentCandidate): Boolean {
        if (!candidate.fromCheckoutScreen || candidate.simulated ||
            candidate.direction != "EXPENSE" || candidate.eventKind != "PAYMENT"
        ) return false
        val hint = candidate.fundingHint
        val supportedHint = when (candidate.channel) {
            "美团" -> hint.isEmpty() || hint == "MEITUAN_MONTHLY"
            "抖音" -> hint.isEmpty() || hint == "DOUYIN_MONTHLY"
            "支付宝" -> hint in alipayFundingHints ||
                (hint.startsWith("CARD:") && walletFundingCaption(hint) != null)
            else -> false
        }
        if (!supportedHint) return false

        val updated = fillPendingScreenDetails(
            candidate.fingerprint, candidate.channel, candidate.amountMinor,
            candidate.fundingHint, candidate.reviewRequired,
        ) != 0
        if (updated && candidate.fundingHint.isNotEmpty()) {
            fillCheckoutMatchHint(candidate.fingerprint, SCREEN_SOURCE, candidate.fundingHint)
        }
        return updated
    }

    suspend fun pruneExpiredCheckoutMatches() {
        deleteExpiredCheckoutMatches(System.currentTimeMillis() - CHECKOUT_MATCH_WINDOW_MILLIS)
    }

    private suspend fun offerCandidate(candidate: PaymentCandidate, source: Int): PersistedOffer {
        val inserted = insertCandidate(
            PaymentInboxRecord(
                fingerprint = candidate.fingerprint,
                amountMinor = candidate.amountMinor,
                merchant = candidate.merchant,
                channel = candidate.channel,
                paidAtMillis = candidate.paidAtMillis,
                simulated = candidate.simulated,
                pending = true,
                fundingHint = candidate.fundingHint,
                direction = candidate.direction,
                eventKind = candidate.eventKind,
                reviewRequired = candidate.reviewRequired,
                fromCheckoutScreen = source == SCREEN_SOURCE,
            ),
        ) != -1L
        if (!inserted) {
            // Exact transaction identities already dedupe. If both sources reported the same
            // identity, do not leave the first marker available to pair with a later purchase.
            consumeExactCheckoutMatch(candidate.fingerprint, source)
            return PersistedOffer(false, candidate.fingerprint)
        }
        val offered = PersistedOffer(true, candidate.fingerprint)
        if (!candidate.isCheckoutMatchable()) return offered

        val now = System.currentTimeMillis()
        val oldest = now - CHECKOUT_MATCH_WINDOW_MILLIS
        deleteExpiredCheckoutMatches(oldest)
        if (candidate.paidAtMillis !in oldest..now) return offered

        val signature = candidate.checkoutSignature()
        val otherSource = if (source == SCREEN_SOURCE) NOTIFICATION_SOURCE else SCREEN_SOURCE
        val other = findCheckoutMatches(
            signature = signature,
            source = otherSource,
            earliest = maxOf(oldest, candidate.paidAtMillis - CHECKOUT_MATCH_WINDOW_MILLIS),
            latest = candidate.paidAtMillis + CHECKOUT_MATCH_WINDOW_MILLIS,
            fundingHint = candidate.fundingHint,
            hasTransactionId = candidate.fingerprint.startsWith("transaction:"),
        ).singleOrNull()
        if (other != null) {
            // Keep a tombstone for repeat deliveries of the second source's fingerprint.
            resolve(candidate.fingerprint)
            deleteCheckoutMatch(other.fingerprint)
            return PersistedOffer(false, other.fingerprint)
        }
        insertCheckoutMatch(
            CheckoutPaymentMatch(
                fingerprint = candidate.fingerprint,
                signature = signature,
                source = source,
                paidAtMillis = candidate.paidAtMillis,
                fundingHint = candidate.fundingHint,
            ),
        )
        return offered
    }

    suspend fun ignore(fingerprint: String): Boolean = resolve(fingerprint) != 0

    internal suspend fun resolvePending(fingerprint: String): Boolean = markResolvedForConfirmation(fingerprint) != 0

    @Query("UPDATE payment_inbox SET pending = 0 WHERE fingerprint = :fingerprint AND pending = 1 AND archived = 0")
    protected abstract suspend fun markResolvedForConfirmation(fingerprint: String): Int

    internal suspend fun linkConfirmedLedger(fingerprint: String, ledgerId: String) {
        check(writeConfirmedLedgerLink(fingerprint, ledgerId) == 1)
    }

    @Query(
        """
        UPDATE payment_inbox SET confirmedLedgerId = :ledgerId
        WHERE fingerprint = :fingerprint AND pending = 0 AND archived = 0 AND confirmedLedgerId IS NULL
        """,
    )
    protected abstract suspend fun writeConfirmedLedgerLink(fingerprint: String, ledgerId: String): Int

    @Query(
        """
        SELECT pending, archived, EXISTS(SELECT 1 FROM ledger_entries WHERE id = item.confirmedLedgerId) AS confirmed
        FROM payment_inbox AS item
        WHERE fingerprint = :fingerprint
        """,
    )
    internal abstract suspend fun paymentScanState(fingerprint: String): PaymentScanState?

    @Query("SELECT * FROM payment_inbox WHERE fingerprint = :fingerprint AND pending = 1 AND archived = 0")
    protected abstract suspend fun findPendingCandidate(fingerprint: String): PaymentInboxRecord?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertCandidate(record: PaymentInboxRecord): Long

    @Insert
    protected abstract suspend fun insertCheckoutMatch(match: CheckoutPaymentMatch)

    @Query(
        """
        SELECT * FROM checkout_payment_matches
        WHERE signature = :signature AND source = :source
            AND paidAtMillis BETWEEN :earliest AND :latest
            AND (fundingHint = '' OR :fundingHint = '' OR fundingHint = :fundingHint)
            AND (:hasTransactionId = 0 OR fingerprint NOT LIKE 'transaction:%')
        LIMIT 2
        """,
    )
    protected abstract suspend fun findCheckoutMatches(
        signature: String,
        source: Int,
        earliest: Long,
        latest: Long,
        fundingHint: String,
        hasTransactionId: Boolean,
    ): List<CheckoutPaymentMatch>

    @Query(
        """
        UPDATE payment_inbox
        SET amountMinor = CASE WHEN amountMinor = 0 AND :amountMinor > 0 THEN :amountMinor ELSE amountMinor END,
            fundingHint = CASE WHEN fundingHint = '' THEN :fundingHint ELSE fundingHint END,
            reviewRequired = CASE WHEN amountMinor = 0 AND :amountMinor > 0 THEN :reviewRequired ELSE reviewRequired END
        WHERE fingerprint = :fingerprint AND channel = :channel AND pending = 1
            AND fromCheckoutScreen = 1 AND simulated = 0 AND direction = 'EXPENSE' AND eventKind = 'PAYMENT'
            AND (amountMinor = 0 OR :amountMinor <= 0 OR amountMinor = :amountMinor)
            AND (fundingHint = '' OR :fundingHint = '' OR fundingHint = :fundingHint)
            AND ((amountMinor = 0 AND :amountMinor > 0) OR (fundingHint = '' AND :fundingHint != ''))
        """,
    )
    protected abstract suspend fun fillPendingScreenDetails(
        fingerprint: String,
        channel: String,
        amountMinor: Long,
        fundingHint: String,
        reviewRequired: Boolean,
    ): Int

    @Query(
        """
        UPDATE checkout_payment_matches SET fundingHint = :fundingHint
        WHERE fingerprint = :fingerprint AND source = :source AND fundingHint = ''
        """,
    )
    protected abstract suspend fun fillCheckoutMatchHint(
        fingerprint: String,
        source: Int,
        fundingHint: String,
    )

    @Query("DELETE FROM checkout_payment_matches WHERE fingerprint = :fingerprint")
    protected abstract suspend fun deleteCheckoutMatch(fingerprint: String)

    @Query("DELETE FROM checkout_payment_matches WHERE fingerprint = :fingerprint AND source != :source")
    protected abstract suspend fun consumeExactCheckoutMatch(fingerprint: String, source: Int)

    @Query("DELETE FROM checkout_payment_matches WHERE paidAtMillis < :oldest")
    protected abstract suspend fun deleteExpiredCheckoutMatches(oldest: Long)

    // Ignored and paired records only need the fingerprint for duplicate detection.
    @Query(
        """
        UPDATE payment_inbox
        SET pending = 0, amountMinor = 0, merchant = '', channel = '', paidAtMillis = 0, simulated = 0,
            fundingHint = '', direction = 'EXPENSE', eventKind = 'PAYMENT', reviewRequired = 0, fromCheckoutScreen = 0
        WHERE fingerprint = :fingerprint AND pending = 1 AND archived = 0
        """,
    )
    protected abstract suspend fun resolve(fingerprint: String): Int
}

private val alipayFundingHints = setOf("", "HUABEI", "ALIPAY_BALANCE", "YUEBAO")

private fun PaymentCandidate.isCheckoutMatchable(): Boolean {
    if (simulated || amountMinor <= 0L || (direction != "EXPENSE" && direction != "INCOME")) return false
    return when (channel) {
        "美团", "抖音" -> direction == "EXPENSE" && eventKind == "PAYMENT"
        "支付宝" -> eventKind == "PAYMENT" && (!reviewRequired ||
            (direction == "EXPENSE" && (fundingHint == "HUABEI" || (!fromCheckoutScreen && fundingHint.isEmpty()))))
        "微信支付" -> !reviewRequired && (eventKind == "TRANSFER" || eventKind == "RED_PACKET")
        else -> false
    }
}

private fun PaymentCandidate.checkoutSignature(): String {
    // Existing outgoing-payment markers can still be matched when the app upgrades mid-payment.
    val key = if (direction == "EXPENSE" && eventKind == "PAYMENT") "$channel:$amountMinor"
        else "$channel:$amountMinor:$direction:$eventKind"
    return MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
