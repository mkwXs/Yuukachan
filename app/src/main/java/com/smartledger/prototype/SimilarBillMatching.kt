package com.smartledger.prototype

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

internal data class SimilarBillQuery(
    val amountMinor: Long,
    val type: String,
    val channel: String,
    val eventKind: String,
    val paidAtMillis: Long,
    val merchant: String = "",
    val source: String = "NOTIFICATION",
    val currency: String = "CNY",
    val excludedId: String? = null,
)

private const val MINUTE_MILLIS = 60_000L
internal const val SIMILAR_BILL_MAX_AGE_MILLIS = 120 * MINUTE_MILLIS

internal fun selectPossibleDuplicate(query: SimilarBillQuery, entries: Iterable<LedgerEntry>): LedgerEntry? {
    if (query.amountMinor <= 0 || query.paidAtMillis <= 0) return null
    if (query.type != "EXPENSE" && query.type != "INCOME" && query.type != "UNKNOWN") return null

    val channel = normalizedChannel(query.channel)
    val merchant = normalizedMerchant(query.merchant)
    return entries.asSequence().mapNotNull { entry ->
        val direction = entry.type.paymentDirection()
        if (entry.id == query.excludedId || entry.amountMinor != query.amountMinor ||
            entry.currency != query.currency || entry.paidAtMillis <= 0 ||
            (direction != "EXPENSE" && direction != "INCOME") ||
            (query.type != "UNKNOWN" && direction != query.type) ||
            (entry.source == "SIMULATED") != (query.source == "SIMULATED")
        ) return@mapNotNull null

        val distance = abs(entry.paidAtMillis - query.paidAtMillis)
        if (distance > SIMILAR_BILL_MAX_AGE_MILLIS) return@mapNotNull null

        val sameKind = entry.eventKind == query.eventKind
        // A manually entered record has no transfer or red-packet subtype in the editor.
        if (!sameKind && !isGenericManual(query.source, query.eventKind) &&
            !isGenericManual(entry.source, entry.eventKind)
        ) return@mapNotNull null

        val entryChannel = normalizedChannel(entry.channel)
        val entryMerchant = normalizedMerchant(entry.merchant)
        val sameMerchant = merchant.isNotEmpty() && merchant == entryMerchant
        if (merchant.isNotEmpty() && entryMerchant.isNotEmpty() && !sameMerchant) return@mapNotNull null

        val sameChannel = channel.isNotEmpty() && channel == entryChannel
        val conflictingChannel = channel.isNotEmpty() && entryChannel.isNotEmpty() && !sameChannel
        val limit = when {
            conflictingChannel -> {
                // A checkout platform and its payment provider can describe the same sale.
                if (!sameMerchant || !sameKind || query.eventKind != "PAYMENT") return@mapNotNull null
                5 * MINUTE_MILLIS
            }
            sameMerchant && sameKind -> SIMILAR_BILL_MAX_AGE_MILLIS
            sameChannel && sameKind && (query.eventKind == "TRANSFER" || query.eventKind == "RED_PACKET") ->
                SIMILAR_BILL_MAX_AGE_MILLIS
            sameMerchant -> 10 * MINUTE_MILLIS
            sameChannel -> 5 * MINUTE_MILLIS
            else -> MINUTE_MILLIS
        }
        if (distance > limit) return@mapNotNull null

        val score = (if (sameMerchant) 4 else 0) + (if (sameChannel) 2 else 0) + (if (sameKind) 1 else 0)
        SimilarBillMatch(entry, distance, score)
    }.minWithOrNull(
        compareByDescending<SimilarBillMatch> { it.score }.thenBy { it.distance }
            .thenByDescending { it.entry.paidAtMillis }.thenBy { it.entry.id },
    )?.entry
}

private data class SimilarBillMatch(val entry: LedgerEntry, val distance: Long, val score: Int)

private fun isGenericManual(source: String, eventKind: String): Boolean =
    source == "MANUAL" && eventKind == "PAYMENT"

private fun normalizedChannel(value: String): String = when (val channel = normalizeKey(value)) {
    "微信", "微信零钱", "微信支付" -> "微信支付"
    "支付宝支付", "支付宝余额", "花呗", "蚂蚁花呗", "余额宝" -> "支付宝"
    "美团月付", "美团骑行" -> "美团"
    "抖音商城", "抖音支付", "抖音月付" -> "抖音"
    else -> channel
}

private fun normalizedMerchant(value: String): String = normalizeKey(value).takeUnless {
    it in genericMerchantLabels
}.orEmpty()

private val genericMerchantLabels = setOf(
    "其他", "未知", "未知商户", "微信", "微信支付", "支付宝", "美团", "抖音", "抖音生活服务商家",
)

private fun normalizeKey(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT).filterNot(Char::isWhitespace)
