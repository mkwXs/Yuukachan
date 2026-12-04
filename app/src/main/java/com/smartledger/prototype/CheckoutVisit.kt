package com.smartledger.prototype

internal fun startsNewCheckoutVisit(
    previousKind: CheckoutObservationKind?,
    observedKind: CheckoutObservationKind,
    previousReference: String?,
    observedReference: String?,
    leftResult: Boolean,
    sinceLastResultMillis: Long,
): Boolean {
    if (previousReference != null && observedReference != null &&
        previousReference.substringBefore(':') == observedReference.substringBefore(':')
    ) return previousReference != observedReference

    if (!leftResult) return false
    val continuesRecentResult = sinceLastResultMillis <= CHECKOUT_CONTINUATION_MILLIS &&
        ((previousKind == CheckoutObservationKind.MEITUAN_SUCCESS_TOAST &&
            observedKind == CheckoutObservationKind.RESULT) ||
            (previousKind != null && observedKind == CheckoutObservationKind.MEITUAN_PURCHASE_LANDING))
    return !continuesRecentResult
}

private const val CHECKOUT_CONTINUATION_MILLIS = 45_000L
