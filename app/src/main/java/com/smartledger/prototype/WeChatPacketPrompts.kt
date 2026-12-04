package com.smartledger.prototype

import android.os.SystemClock

internal fun PaymentCandidate.isWeChatPacket(): Boolean = channel == "微信支付" && eventKind == "RED_PACKET"

internal fun PaymentCandidate.isWeChatTransferReceipt(): Boolean =
    channel == "微信支付" && eventKind == "TRANSFER" && direction == "INCOME"

/** Keeps only recent, confirmed-direction observations for the transition to the claim list. */
internal object WeChatPacketPrompts {
    private const val TRANSITION_MILLIS = 45_000L
    private const val LIMIT = 12
    private data class Observation(val candidate: PaymentCandidate, val expiresAt: Long)
    private val observations = LinkedHashMap<String, Observation>()

    fun remember(candidate: PaymentCandidate) {
        if (!candidate.isWeChatPacket() || candidate.direction !in setOf("INCOME", "EXPENSE") || candidate.amountMinor <= 0) return
        val now = SystemClock.elapsedRealtime()
        observations.clearExpired(now)
        observations.remove(candidate.fingerprint)
        observations[candidate.fingerprint] = Observation(candidate, now + TRANSITION_MILLIS)
        if (observations.size > LIMIT) observations.remove(observations.keys.first())
    }

    fun matching(amount: Long): PaymentCandidate? {
        observations.clearExpired(SystemClock.elapsedRealtime())
        return observations.values.singleOrNull { it.candidate.amountMinor == amount }?.candidate
    }

    private fun MutableMap<String, Observation>.clearExpired(now: Long) {
        entries.removeAll { it.value.expiresAt <= now }
    }
}
