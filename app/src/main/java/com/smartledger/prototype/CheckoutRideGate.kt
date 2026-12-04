package com.smartledger.prototype

/**
 * An "已支付" bike detail remains visible in order history. Only a recent pending-to-paid
 * transition can produce a draft. When the order identity is unavailable, require a processing
 * state in the same window and use a shorter interval.
 */
internal class CheckoutRideGate {
    private data class Pending(
        val reference: String?,
        val windowId: Int,
        val seenAt: Long,
        val processingAt: Long?,
        val processingWindowId: Int,
    )

    private var pending: Pending? = null

    /** True when a different attempt needs a new draft. */
    fun observePending(reference: String?, windowId: Int, seenAt: Long, processing: Boolean): Boolean {
        val previous = pending
        val sameAttempt = previous != null && matches(previous, reference, windowId) &&
            seenAt - previous.seenAt in 0L..RIDE_WINDOW_MILLIS
        val currentReference = reference ?: previous?.reference?.takeIf { sameAttempt }
        val currentWindow = if (windowId >= 0) windowId else previous?.windowId?.takeIf { sameAttempt } ?: -1
        val processingInKnownWindow = processing && windowId >= 0
        val processingAt = if (processingInKnownWindow) seenAt else previous?.processingAt?.takeIf { sameAttempt }
        val processingWindow = if (processingInKnownWindow) windowId
            else previous?.processingWindowId?.takeIf { sameAttempt } ?: -1
        pending = Pending(currentReference, currentWindow, seenAt, processingAt, processingWindow)
        return !sameAttempt
    }

    /** Attach a click or processing message from a smaller event to the previously visible ride. */
    fun observeProcessing(windowId: Int, seenAt: Long): Boolean {
        val previous = pending ?: return false
        if (windowId < 0 || previous.windowId != windowId || seenAt - previous.seenAt !in 0L..RIDE_WINDOW_MILLIS) {
            return false
        }
        pending = previous.copy(processingAt = seenAt, processingWindowId = windowId)
        return true
    }

    fun acceptsPaid(reference: String?, windowId: Int, seenAt: Long): Boolean {
        val previous = pending ?: return false
        if (!matches(previous, reference, windowId)) return false
        val elapsed = seenAt - previous.seenAt
        return if (previous.reference != null && reference != null) {
            elapsed in 0L..RIDE_WINDOW_MILLIS
        } else {
            val processingAt = previous.processingAt ?: return false
            previous.processingWindowId == windowId &&
                seenAt - processingAt in 0L..UNIDENTIFIED_RIDE_WINDOW_MILLIS
        }
    }

    fun clear() {
        pending = null
    }

    private fun matches(previous: Pending, reference: String?, windowId: Int): Boolean =
        if (previous.reference != null && reference != null) previous.reference == reference
        else windowId >= 0 && previous.windowId == windowId

    private companion object {
        const val RIDE_WINDOW_MILLIS = 90_000L
        const val UNIDENTIFIED_RIDE_WINDOW_MILLIS = 20_000L
    }
}

