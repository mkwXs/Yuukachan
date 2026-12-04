package com.smartledger.prototype

import java.util.UUID

internal fun paymentKindLabel(eventKind: String): String = when (eventKind) {
    "TRANSFER" -> "转账"
    "RED_PACKET" -> "红包"
    "REFUND" -> "退款"
    else -> "付款"
}

internal fun simulateRedPacketReview() = PaymentCandidate(
    amountMinor = 0L,
    merchant = "",
    channel = "微信支付",
    paidAtMillis = System.currentTimeMillis(),
    fingerprint = "simulation:${UUID.randomUUID()}",
    simulated = true,
    direction = "UNKNOWN",
    eventKind = "RED_PACKET",
    reviewRequired = true,
)
