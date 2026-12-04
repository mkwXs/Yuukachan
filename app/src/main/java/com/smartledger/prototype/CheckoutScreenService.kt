package com.smartledger.prototype

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.UUID

class CheckoutScreenService : AccessibilityService() {
    private class Visit {
        val occurrenceKey = UUID.randomUUID().toString()
        var candidate: PaymentCandidate? = null
        var persisted: PaymentCandidate? = null
        var write: Job? = null
        var kind: CheckoutObservationKind? = null
        var reference: String? = null
        var lastResultAt = 0L
        var pendingAmountSince: Long? = null
        var outsideSince: Long? = null
        var leftResult = false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private val visits = mutableMapOf<String, Visit>()
    private val rideGate = CheckoutRideGate()
    private var rideVisit: Visit? = null
    private val fastReads = mutableMapOf<String, Long>()
    private var scheduledPackage: String? = null
    private var scheduledReadAt = 0L
    private var enabledByUser = false
    private var alertsEnabled = false
    private var wechatReceiptWindowId: Int? = null

    private val readWindow = Runnable {
        val packageName = scheduledPackage ?: return@Runnable
        scheduledPackage = null
        inspectForeground(packageName)
    }

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            applicationContext.checkoutScreenRecognitionPreference().collect { enabled ->
                enabledByUser = enabled
                if (!enabled) reset()
            }
        }
        scope.launch {
            applicationContext.paymentAlertPreference().collect { alertsEnabled = it }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        Diagnostics.checkoutConnected = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (!ready() || event.isPassword || (Build.VERSION.SDK_INT >= 34 && event.isAccessibilityDataSensitive)) return
        val packageName = event.packageName?.toString() ?: return
        if (packageName !in PaymentSources.checkoutPackages) return
        if (packageName == PaymentSources.WECHAT) {
            inspectWeChatReceiptEvent(event)
            return
        }

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                if (eventLabels(event).any(checkoutButtons::contains) && isForeground(packageName)) {
                    // A user-submitted checkout can start a new receipt even at the same price.
                    visits[packageName] = Visit()
                    if (packageName == PaymentSources.MEITUAN) inspectForeground(packageName, paymentClicked = true)
                }
            }
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> {
                if (event.className?.toString() != "android.widget.Toast" || !isForeground(packageName)) return
                inspectTransient(packageName, eventLabels(event))
            }
            AccessibilityEvent.TYPE_ANNOUNCEMENT -> {
                if (isForeground(packageName)) inspectTransient(packageName, eventLabels(event))
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                inspectWindowEvent(packageName, event)
                scheduleRead(packageName, WINDOW_SETTLE_MILLIS)
            }
        }
    }

    override fun onInterrupt() {
        handler.removeCallbacks(readWindow)
        scheduledPackage = null
    }

    override fun onUnbind(intent: Intent?): Boolean {
        Diagnostics.checkoutConnected = false
        reset()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        Diagnostics.checkoutConnected = false
        reset()
        scope.cancel()
        super.onDestroy()
    }

    private fun reset() {
        onInterrupt()
        visits.clear()
        rideGate.clear()
        rideVisit = null
        fastReads.clear()
        wechatReceiptWindowId = null
        Diagnostics.checkoutStatus = null
        PaymentOverlay.dismissOrigin(PaymentPromptOrigin.CHECKOUT_SCREEN)
    }

    private fun ready(): Boolean = enabledByUser && Diagnostics.checkoutConnected &&
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false &&
        getSystemService(PowerManager::class.java)?.isInteractive == true

    private fun inspectWeChatReceiptEvent(event: AccessibilityEvent) {
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val className = event.className?.toString().orEmpty()
                when {
                    isWeChatTransferReceiptActivity(className) -> wechatReceiptWindowId = event.windowId
                    className.startsWith("com.tencent.mm.") || event.windowId != wechatReceiptWindowId ->
                        wechatReceiptWindowId = null
                }
                if (event.windowId == wechatReceiptWindowId) scheduleRead(PaymentSources.WECHAT, WINDOW_SETTLE_MILLIS)
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                if (event.windowId == wechatReceiptWindowId) scheduleRead(PaymentSources.WECHAT, WINDOW_SETTLE_MILLIS)
            }
        }
        // No WeChat chat/toast/click/announcement/event-source text is collected.
    }

    private fun inspectWindowEvent(packageName: String, event: AccessibilityEvent) {
        val now = SystemClock.elapsedRealtime()
        val lastRead = fastReads[packageName]
        if (lastRead != null && now - lastRead < FAST_READ_INTERVAL_MILLIS) return
        if (!isForeground(packageName)) return
        fastReads[packageName] = now
        if (lastRead == null && Diagnostics.enabled) {
            val channel = PaymentSources.channel(packageName)
            Diagnostics.add("$channel：已收到应用内页面事件")
        }

        // A short-lived card can disappear before the delayed active-root read.
        val labels = eventLabels(event)
        if (inspectTransient(packageName, labels)) return
        val sourceLabels = try {
            readLabels(event.source, packageName, EVENT_NODE_LIMIT, EVENT_LABEL_LIMIT)
        } catch (_: RuntimeException) {
            emptyList()
        }
        inspect(packageName, labels + sourceLabels, event.windowId, fullWindow = false)
    }

    private fun inspectTransient(packageName: String, labels: List<String>): Boolean {
        if (labels.isEmpty()) return false
        val visit = visits.getOrPut(packageName, ::Visit)
        val observation = classifyCheckoutScreen(packageName, labels, System.currentTimeMillis(), visit.occurrenceKey)
            ?: return false
        if (observation.kind != CheckoutObservationKind.MEITUAN_SUCCESS_TOAST) return false
        observe(packageName, visit, observation)
        return true
    }

    private fun inspectForeground(packageName: String, paymentClicked: Boolean = false) {
        if (!ready()) return
        val (windowId, labels) = try {
            val root = rootInActiveWindow ?: return
            if (packageName == PaymentSources.WECHAT) {
                if (root.windowId != wechatReceiptWindowId) {
                    @Suppress("DEPRECATION")
                    root.recycle()
                    return
                }
                root.windowId to readLabels(root, packageName, WECHAT_RECEIPT_NODE_LIMIT, WECHAT_RECEIPT_LABEL_LIMIT)
            } else root.windowId to readLabels(root, packageName, MAX_NODES, MAX_LABELS)
        } catch (_: RuntimeException) {
            return
        }
        inspect(packageName, labels, windowId, fullWindow = true, paymentClicked = paymentClicked)
    }

    private fun inspect(
        packageName: String,
        labels: List<String>,
        windowId: Int,
        fullWindow: Boolean,
        paymentClicked: Boolean = false,
    ) {
        if (labels.isEmpty()) return
        val visit = visits.getOrPut(packageName, ::Visit)
        val observation = classifyCheckoutScreen(packageName, labels, System.currentTimeMillis(), visit.occurrenceKey)
        if (packageName == PaymentSources.MEITUAN &&
            inspectRide(labels, windowId, observation, paymentClicked)
        ) return
        if (observation != null) {
            observe(packageName, visit, observation)
        } else if (fullWindow) {
            visit.pendingAmountSince = null
            if (visit.candidate != null && !visit.leftResult) {
                val now = SystemClock.elapsedRealtime()
                val since = visit.outsideSince ?: now.also { visit.outsideSince = it }
                val remaining = REARM_MILLIS - (now - since)
                if (remaining <= 0L) visit.leftResult = true else scheduleRead(packageName, remaining)
            }
        }
    }

    private fun inspectRide(
        labels: List<String>,
        windowId: Int,
        observation: CheckoutObservation?,
        paymentClicked: Boolean,
    ): Boolean {
        val packageName = PaymentSources.MEITUAN
        val now = SystemClock.elapsedRealtime()
        if (observation?.kind == CheckoutObservationKind.MEITUAN_RIDE_PAID) {
            val reference = meituanRideReference(packageName, labels)
            val visit = rideVisit
            if (visit != null && rideGate.acceptsPaid(reference, windowId, now)) {
                val candidate = observation.candidate
                val observed = if (candidate.fingerprint.startsWith("checkout:")) {
                    candidate.copy(fingerprint = checkoutFingerprint("checkout", packageName, visit.occurrenceKey))
                } else candidate
                visit.candidate = visit.candidate?.let { enrich(it, observed) } ?: observed
                persist(visit)
            }
            return true
        }

        if (observation != null || !hasMeituanRidePaymentInProgress(packageName, labels)) return false
        if (paymentClicked) rideGate.clear()
        val reference = meituanRideReference(packageName, labels)
        val processing = paymentClicked || hasMeituanRideProcessingStatus(packageName, labels)
        if (rideGate.observePending(reference, windowId, now, processing)) {
            rideVisit = Visit()
            if (Diagnostics.enabled) Diagnostics.add("美团：观察到骑行订单进入付款阶段")
        }
        return true
    }

    private fun observe(packageName: String, current: Visit, observation: CheckoutObservation) {
        val now = SystemClock.elapsedRealtime()
        val kind = observation.kind
        val reference = observation.candidate.fingerprint.takeIf {
            it.substringBefore(':') in STABLE_REFERENCE_KINDS
        }
        val distinctResult = startsNewCheckoutVisit(
            current.kind, kind, current.reference, reference, current.leftResult, now - current.lastResultAt,
        )
        val visit = if (distinctResult) Visit().also { visits[packageName] = it } else current
        val incoming = if (visit === current || reference != null) observation.candidate else {
            observation.candidate.copy(fingerprint = checkoutFingerprint("checkout", packageName, visit.occurrenceKey))
        }

        visit.outsideSince = null
        visit.leftResult = false
        visit.lastResultAt = now
        if (reference != null) visit.reference = reference
        val previous = visit.candidate
        if (previous == null && kind == CheckoutObservationKind.RESULT && incoming.amountMinor == 0L) {
            // Wait briefly for a partly rendered result. The explicit success card is submitted immediately.
            val since = visit.pendingAmountSince ?: now.also { visit.pendingAmountSince = it }
            val remaining = AMOUNT_WAIT_MILLIS - (now - since)
            if (remaining > 0L) {
                scheduleRead(packageName, remaining)
                return
            }
        }
        visit.pendingAmountSince = null
        if (visit.kind == null || kind != CheckoutObservationKind.MEITUAN_SUCCESS_TOAST) visit.kind = kind
        visit.candidate = if (previous == null) incoming else enrich(previous, incoming)
        persist(visit)
    }

    private fun enrich(current: PaymentCandidate, observed: PaymentCandidate): PaymentCandidate {
        if ((current.amountMinor > 0L && observed.amountMinor > 0L && current.amountMinor != observed.amountMinor) ||
            (current.fundingHint.isNotBlank() && observed.fundingHint.isNotBlank() && current.fundingHint != observed.fundingHint)
        ) return current
        val amount = current.amountMinor.takeIf { it > 0L } ?: observed.amountMinor
        val funding = current.fundingHint.ifBlank { observed.fundingHint }
        if (amount == current.amountMinor && funding == current.fundingHint) return current
        return current.copy(
            amountMinor = amount,
            fundingHint = funding,
            reviewRequired = amount == 0L || if (current.amountMinor == 0L) observed.reviewRequired else current.reviewRequired,
        )
    }

    private fun scheduleRead(packageName: String, delayMillis: Long) {
        val readAt = SystemClock.uptimeMillis() + delayMillis
        if (scheduledPackage == packageName && scheduledReadAt <= readAt) return
        handler.removeCallbacks(readWindow)
        scheduledPackage = packageName
        scheduledReadAt = readAt
        handler.postAtTime(readWindow, readAt)
    }

    private fun persist(visit: Visit) {
        if (visit.write?.isActive == true || visit.candidate == visit.persisted) return
        visit.write = scope.launch {
            try {
                val inbox = LedgerDatabase.get(applicationContext).paymentInboxDao()
                while (ready()) {
                    val candidate = visit.candidate ?: break
                    if (candidate == visit.persisted) break
                    val first = visit.persisted == null
                    val changed = if (first) inbox.offerScreenPayment(candidate) else inbox.enrichScreenPayment(candidate)
                    visit.persisted = candidate
                    if (!ready()) break
                    if (first && changed) {
                        val resultType = if (candidate.direction == "INCOME") "收款" else "付款"
                        Diagnostics.checkoutStatus = "${candidate.channel}：已识别${resultType}结果，生成待确认账单"
                        if (Diagnostics.enabled) Diagnostics.add("${candidate.channel}：已提交页面记账面板")
                        PaymentOverlay.deliver(applicationContext, candidate, PaymentPromptOrigin.CHECKOUT_SCREEN) {
                            if (ready() && alertsEnabled) PaymentAlertNotification.show(applicationContext, candidate)
                        }
                    } else if (!first && changed) {
                        Diagnostics.checkoutStatus = "${candidate.channel}：已补充待确认账单"
                        PaymentOverlay.enrichCheckout(candidate)
                    } else if (first) {
                        Diagnostics.checkoutStatus = "${candidate.channel}：同一笔交易已识别"
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Diagnostics.checkoutStatus = "未能保存页面识别结果"
            }
        }
    }

    private fun eventLabels(event: AccessibilityEvent): List<String> =
        (event.text.asSequence().take(4) + sequenceOf(event.contentDescription))
            .filterNotNull()
            .filter { it.isNotBlank() && it.length <= MAX_LABEL_LENGTH }
            .map { it.toString().trim() }
            .distinct()
            .toList()

    @Suppress("DEPRECATION")
    private fun isForeground(packageName: String): Boolean = try {
        val root = rootInActiveWindow
        try {
            root?.packageName?.toString() == packageName
        } finally {
            root?.recycle()
        }
    } catch (_: RuntimeException) {
        false
    }

    @Suppress("DEPRECATION")
    private fun readLabels(
        root: AccessibilityNodeInfo?,
        packageName: String,
        nodeLimit: Int,
        labelLimit: Int,
    ): List<String> {
        if (root == null) return emptyList()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        val labels = mutableListOf<String>()
        var visited = 0
        try {
            if (root.packageName?.toString() != packageName) return emptyList()
            while (stack.isNotEmpty() && visited < nodeLimit && labels.size < labelLimit) {
                val node = stack.removeLast()
                visited++
                try {
                    if (node.packageName?.toString() != packageName || node.isPassword || node.isEditable ||
                        (Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive)
                    ) continue
                    if (node.isVisibleToUser) {
                        val label = node.text?.takeUnless(CharSequence::isBlank) ?: node.contentDescription
                        if (label != null && label.length <= MAX_LABEL_LENGTH) {
                            val value = label.toString().trim()
                            val receiptIdentifier = packageName == PaymentSources.WECHAT &&
                                labels.lastOrNull()?.let(::isWeChatTransferReceiptIdField) == true &&
                                isWeChatTransferReceiptIdValue(value)
                            if (value.isNotEmpty() && (packageName != PaymentSources.WECHAT ||
                                    isWeChatTransferReceiptLabel(value) || receiptIdentifier)) labels.add(value)
                        }
                    }
                    val capacity = nodeLimit - visited - stack.size
                    for (index in minOf(node.childCount, capacity) - 1 downTo 0) {
                        node.getChild(index)?.let(stack::addLast)
                    }
                } finally {
                    node.recycle()
                }
            }
        } finally {
            stack.forEach(AccessibilityNodeInfo::recycle)
        }
        return labels
    }

    private companion object {
        const val MAX_NODES = 420
        const val MAX_LABELS = 160
        const val MAX_LABEL_LENGTH = 144
        const val EVENT_NODE_LIMIT = 120
        const val EVENT_LABEL_LIMIT = 48
        const val WECHAT_RECEIPT_NODE_LIMIT = 160
        const val WECHAT_RECEIPT_LABEL_LIMIT = 48
        const val FAST_READ_INTERVAL_MILLIS = 45L
        const val WINDOW_SETTLE_MILLIS = 55L
        const val AMOUNT_WAIT_MILLIS = 300L
        const val REARM_MILLIS = 800L
        val STABLE_REFERENCE_KINDS = setOf("transaction", "checkout-order", "wechat-receipt")
        val checkoutButtons = setOf("提交订单", "立即支付", "确认支付", "确认付款", "去支付", "确认并支付")
    }
}

