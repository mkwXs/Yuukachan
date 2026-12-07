package com.smartledger.prototype

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow

internal val checkoutEnabled = MutableStateFlow(true)
internal val alertsEnabled = MutableStateFlow(false)
internal fun Context.checkoutScreenRecognitionPreference() = checkoutEnabled
internal fun Context.paymentAlertPreference() = alertsEnabled

internal object Diagnostics {
    var checkoutConnected = false
    var checkoutStatus: String? = null
    val enabled = false
    fun add(message: String) = Unit
}

internal object LedgerDatabase {
    val offered = mutableListOf<PaymentCandidate>()
    private val resolved = mutableSetOf<String>()
    private val confirmed = mutableSetOf<String>()
    fun reset() {
        offered.clear()
        resolved.clear()
        confirmed.clear()
    }
    fun resolve(fingerprint: String) {
        resolved.add(fingerprint)
    }
    fun confirm(fingerprint: String) {
        confirmed.add(fingerprint)
    }
    fun get(context: Context) = this
    fun paymentInboxDao() = this
    suspend fun offerScreenPayment(candidate: PaymentCandidate): Boolean {
        if (offered.any { it.fingerprint == candidate.fingerprint }) return false
        offered.add(candidate)
        return true
    }
    suspend fun pendingCandidate(fingerprint: String): PaymentCandidate? =
        offered.singleOrNull { it.fingerprint == fingerprint && fingerprint !in resolved }
    suspend fun offerScreenPaymentWithPending(candidate: PaymentCandidate): ScreenPaymentOffer {
        val added = offerScreenPayment(candidate)
        return ScreenPaymentOffer(added, pendingCandidate(candidate.fingerprint))
    }
    suspend fun paymentScanState(fingerprint: String): PaymentScanState? = when {
        fingerprint in confirmed -> PaymentScanState(pending = false, confirmed = true, archived = false)
        fingerprint in resolved -> PaymentScanState(pending = false, confirmed = false, archived = false)
        offered.any { it.fingerprint == fingerprint } -> PaymentScanState(pending = true, confirmed = false, archived = false)
        else -> null
    }
    suspend fun enrichScreenPayment(candidate: PaymentCandidate): Boolean = false
}

internal data class PaymentScanState(val pending: Boolean, val confirmed: Boolean, val archived: Boolean)
internal data class ScreenPaymentOffer(val added: Boolean, val pending: PaymentCandidate?)

internal enum class PaymentPromptOrigin { CHECKOUT_SCREEN }

internal object PaymentOverlay {
    val delivered = mutableListOf<PaymentCandidate>()
    val dismissed = mutableListOf<String?>()
    data class TransferForm(
        val fingerprint: String,
        val preview: PaymentCandidate,
        val canShow: () -> Boolean,
        var receipt: PaymentCandidate?,
    )
    val transferForms = mutableListOf<TransferForm>()
    val transferUnlocks = mutableListOf<Pair<String, PaymentCandidate>>()
    data class PageEditor(var candidate: PaymentCandidate, val canShow: () -> Boolean)
    val pageEditors = mutableListOf<PageEditor>()
    var activePageEditor: PageEditor? = null
        private set
    var pageOverlayAvailable = true
    var activeTransferForm: TransferForm? = null
        private set
    fun reset() {
        delivered.clear()
        dismissed.clear()
        transferForms.clear()
        transferUnlocks.clear()
        activeTransferForm = null
        pageEditors.clear()
        activePageEditor = null
        pageOverlayAvailable = true
    }
    fun dismissOrigin(origin: PaymentPromptOrigin) = Unit
    fun dismiss(fingerprint: String? = null) {
        dismissed.add(fingerprint)
        if (fingerprint == null || activePageEditor?.candidate?.fingerprint == fingerprint) activePageEditor = null
    }
    fun deliver(
        context: Context,
        candidate: PaymentCandidate,
        origin: PaymentPromptOrigin,
        canShow: () -> Boolean = { true },
        fallback: () -> Unit,
    ) {
        if (!canShow()) return
        if (pageOverlayAvailable) delivered.add(candidate) else fallback()
    }
    fun showDirectWeChatTransfer(
        context: Context,
        fingerprint: String,
        preview: PaymentCandidate,
        receipt: PaymentCandidate? = null,
        canShow: () -> Boolean,
    ): Boolean {
        if (!canShow()) return false
        val active = activeTransferForm
        if (active != null) {
            return active.fingerprint == fingerprint && (receipt == null || completeDirectWeChatTransfer(fingerprint, receipt))
        }
        val form = TransferForm(fingerprint, preview, canShow, receipt)
        check(preview.amountMinor >= 0L && (receipt == null || receipt.amountMinor > 0L))
        activeTransferForm = form
        transferForms.add(form)
        return true
    }
    fun completeDirectWeChatTransfer(fingerprint: String, receipt: PaymentCandidate): Boolean {
        val form = activeTransferForm?.takeIf {
            it.fingerprint == fingerprint && (it.preview.amountMinor == 0L || it.preview.amountMinor == receipt.amountMinor)
        }
            ?: return false
        form.receipt = receipt
        transferUnlocks.add(fingerprint to receipt)
        return true
    }
    fun dismissDirectWeChatTransfer() {
        activeTransferForm = null
    }
    fun showWeChatPageEditor(context: Context, candidate: PaymentCandidate, canShow: () -> Boolean): Boolean {
        if (!pageOverlayAvailable || !canShow()) return false
        val editor = PageEditor(candidate, canShow)
        activePageEditor = editor
        pageEditors.add(editor)
        return true
    }
    fun enrichCheckout(candidate: PaymentCandidate) {
        val editor = activePageEditor ?: return
        if (editor.candidate.fingerprint == candidate.fingerprint) editor.candidate = candidate
    }
}

internal object PaymentAlertNotification {
    val shown = mutableListOf<PaymentCandidate>()
    fun show(context: Context, candidate: PaymentCandidate) {
        shown.add(candidate)
    }
}
