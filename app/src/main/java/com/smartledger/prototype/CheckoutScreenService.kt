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
import android.view.accessibility.AccessibilityWindowInfo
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

    private enum class WeChatReminderPage(val kind: WeChatReminderKind) {
        PENDING_TRANSFER(WeChatReminderKind.TRANSFER),
        CREDITED_TRANSFER(WeChatReminderKind.TRANSFER),
        RECEIVED_PACKET(WeChatReminderKind.RED_PACKET),
        TRANSFER(WeChatReminderKind.TRANSFER),
        RED_PACKET(WeChatReminderKind.RED_PACKET),
        PACKET_LIST(WeChatReminderKind.RED_PACKET),
    }
    private data class WeChatFrame(
        val windowId: Int,
        val scope: WeChatReadScope,
        val labels: List<String>,
        val eventLabels: List<String>?,
    )
    private data class IncomingTransferFields(val phase: WeChatIncomingTransferPhase, val labels: List<String>)
    private class WeChatPageVisit(val windowId: Int, val page: WeChatReminderPage) {
        val key = UUID.randomUUID().toString()
        val beganAt = SystemClock.elapsedRealtime()
        var outsideSince: Long? = null
        var presented = false
        var packetWrite: Job? = null
        var displayFingerprint: String? = null
        var pageEditorCandidate: PaymentCandidate? = null
    }
    private data class RecentWeChatPacket(
        val windowId: Int,
        val amount: Long,
        val direction: String,
        val fingerprint: String,
        val expiresAt: Long,
    )
    private data class WeChatEventFields(val windowId: Int, val expiresAt: Long, val labels: List<String>)
    private class DirectTransferVisit(
        val pendingWindowId: Int,
        val key: String,
        val preview: PaymentCandidate,
        val identity: String?,
    ) {
        var lastPendingSeenAt: Long? = null
        var receiptWindowId: Int? = null
        var receipt: PaymentCandidate? = null
        var checkedReceipt = false
        var handled = false
        var checking: Job? = null
        var shown = false
        var watchUntil = 0L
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
    private val wechatGate = WeChatWindowGate()
    private var wechatReadWindowId: Int? = null
    private var wechatReadAttempt = 0
    private var wechatVisitWindowId: Int? = null
    private var directTransferVisit: DirectTransferVisit? = null
    private var wechatPageVisit: WeChatPageVisit? = null
    private var recentWeChatPacket: RecentWeChatPacket? = null
    private var wechatEventFields: WeChatEventFields? = null

    private val readWindow = Runnable {
        val packageName = scheduledPackage ?: return@Runnable
        scheduledPackage = null
        inspectForeground(packageName)
    }

    private val readWeChatWindow = Runnable { readWeChatAttempt() }
    private val watchDirectTransfer = Runnable { checkDirectTransferWindow() }
    private val watchWeChatReminderPage = Runnable { checkWeChatReminderPageWindow() }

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
        if (!ready()) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            if (Build.VERSION.SDK_INT < 28 || event.windowChanges and FOREGROUND_WINDOW_CHANGES != 0) checkForegroundWindow()
            return
        }
        val packageName = event.packageName?.toString() ?: return
        if (packageName !in PaymentSources.checkoutPackages) return
        if (event.isPassword || (Build.VERSION.SDK_INT >= 34 && event.isAccessibilityDataSensitive)) {
            if (packageName == PaymentSources.WECHAT && event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                wechatGate.exclude(event.windowId)
                cancelWeChatRead()
                leaveWeChatReminderPage()
                clearDirectTransfer()
            }
            return
        }
        if (packageName == PaymentSources.WECHAT) {
            inspectWeChatPaymentEvent(event)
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
        cancelWeChatRead()
        clearDirectTransfer()
        leaveWeChatReminderPage()
        wechatEventFields = null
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
        wechatGate.clear()
        wechatVisitWindowId = null
        recentWeChatPacket = null
        Diagnostics.checkoutStatus = null
        PaymentOverlay.dismissOrigin(PaymentPromptOrigin.CHECKOUT_SCREEN)
    }

    private fun ready(): Boolean = enabledByUser && Diagnostics.checkoutConnected &&
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false &&
        getSystemService(PowerManager::class.java)?.isInteractive == true

    private fun inspectWeChatPaymentEvent(event: AccessibilityEvent) {
        val stateChanged = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (stateChanged && wechatEventFields?.windowId == event.windowId) wechatEventFields = null
        val accepted = when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ->
                wechatGate.onStateChanged(event.windowId, event.className?.toString().orEmpty())
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_ANNOUNCEMENT -> wechatGate.acceptsContent(event.windowId)
            else -> return
        }
        if (!accepted) {
            if (stateChanged) leaveWeChatReminderPage()
            if (stateChanged && wechatReadWindowId == event.windowId) cancelWeChatRead()
            if (stateChanged && directTransferVisit?.let {
                    it.pendingWindowId == event.windowId || it.receiptWindowId == event.windowId
                } == true) clearDirectTransfer()
            if (stateChanged && wechatVisitWindowId == event.windowId) {
                visits.remove(PaymentSources.WECHAT)
                wechatVisitWindowId = null
            }
            return
        }
        rememberWeChatEventFields(event)
        queueWeChatRead(event.windowId)
    }

    private fun queueWeChatRead(windowId: Int) {
        if (wechatReadWindowId == windowId) return
        cancelWeChatRead()
        wechatReadWindowId = windowId
        handler.postDelayed(readWeChatWindow, WECHAT_READ_DELAYS[0])
    }

    @Suppress("DEPRECATION")
    private fun checkForegroundWindow() {
        val (packageName, windowId) = try {
            val root = checkoutForegroundRoot() ?: return
            try { root.packageName?.toString() to root.windowId } finally { root.recycle() }
        } catch (_: RuntimeException) {
            return
        }
        if (packageName == PaymentSources.WECHAT) {
            if (wechatGate.acceptsContent(windowId)) queueWeChatRead(windowId)
        } else if (packageName != null && packageName != applicationContext.packageName) {
            leaveWeChatReminderPage()
            clearDirectTransfer()
            wechatEventFields = null
        }
    }

    @Suppress("DEPRECATION")
    private fun checkoutForegroundRoot(): AccessibilityNodeInfo? {
        val active = rootInActiveWindow
        if (active?.packageName?.toString() == PaymentSources.WECHAT) return active
        val interactive = try { windows } catch (_: RuntimeException) { return active }
        try {
            if (active != null && interactive.none {
                    it.id == active.windowId && it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
                }) return active
            if (interactive.any {
                    it.isActive && it.type != AccessibilityWindowInfo.TYPE_APPLICATION &&
                        it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD
                }) return active
            val appWindow = interactive.singleOrNull {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION && (it.isActive || it.isFocused)
            } ?: return active
            val appRoot = appWindow.root ?: return active
            if (appRoot.windowId != appWindow.id || appRoot.packageName?.toString() != PaymentSources.WECHAT) {
                appRoot.recycle()
                return active
            }
            active?.recycle()
            return appRoot
        } catch (_: RuntimeException) {
            return active
        } finally {
            interactive.forEach(AccessibilityWindowInfo::recycle)
        }
    }

    private fun rememberWeChatEventFields(event: AccessibilityEvent) {
        val scope = wechatGate.scopeFor(event.windowId) ?: return
        val fromEvent = eventLabels(event).fold(mutableListOf<String>()) { labels, raw ->
            labels.apply { addAll(weChatPaymentLabels(scope.page, raw, lastOrNull())) }
        }
        val labels = if (reminderPage(fromEvent, scope.page) != null) fromEvent else {
            if (scope.page == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
            try {
                val fromSource = readLabels(event.source, PaymentSources.WECHAT, EVENT_NODE_LIMIT, EVENT_LABEL_LIMIT, scope)
                fromSource.takeIf { reminderPage(it, scope.page) != null } ?: fromEvent
            } catch (_: RuntimeException) {
                fromEvent
            }
        }
        if (reminderPage(labels, scope.page) != null ||
            (scope.page == WeChatPaymentPage.TRANSFER && labels.any { it !in WECHAT_PAGE_CHROME })
        ) {
            wechatEventFields = WeChatEventFields(event.windowId, SystemClock.elapsedRealtime() + EVENT_FIELDS_MILLIS, labels)
        }
    }

    private fun cancelWeChatRead() {
        handler.removeCallbacks(readWeChatWindow)
        wechatReadWindowId = null
        wechatReadAttempt = 0
    }

    private fun readWeChatAttempt() {
        if (!ready() || wechatReadWindowId == null) {
            cancelWeChatRead()
            return
        }
        val unmatchedStatus = inspectWeChatForeground()
        if (unmatchedStatus == null) {
            cancelWeChatRead()
            return
        }
        wechatReadAttempt++
        if (wechatReadAttempt < WECHAT_READ_DELAYS.size) {
            handler.postDelayed(readWeChatWindow, WECHAT_READ_DELAYS[wechatReadAttempt])
        } else {
            if (Diagnostics.checkoutStatus != unmatchedStatus &&
                (wechatPageVisit != null || Diagnostics.enabled || wechatGate.scopeFor(wechatReadWindowId ?: -1)?.page != null)) {
                Diagnostics.checkoutStatus = unmatchedStatus
                if (Diagnostics.enabled) Diagnostics.add(unmatchedStatus)
            }
            cancelWeChatRead()
        }
    }

    @Suppress("DEPRECATION")
    private fun readWeChatFrame(): WeChatFrame? {
        val packageName = PaymentSources.WECHAT
        return try {
            val root = checkoutForegroundRoot() ?: return null
            val windowId = root.windowId
            val scope = wechatGate.scopeFor(windowId)
            if (root.packageName?.toString() != packageName || scope == null) {
                root.recycle()
                return null
            }
            var privateFields = false
            val labels = readLabels(root, packageName, WECHAT_RECEIPT_NODE_LIMIT, WECHAT_RECEIPT_LABEL_LIMIT, scope) {
                privateFields = true
            }
            val eventLabels = wechatEventFields?.takeIf {
                !privateFields && it.windowId == windowId && it.expiresAt >= SystemClock.elapsedRealtime()
            }?.labels
            val fullLabels = if (eventLabels != null && labels.all { it in WECHAT_PAGE_CHROME }) eventLabels else labels
            WeChatFrame(windowId, scope, fullLabels, eventLabels.takeIf { scope.page != null && labels.isNotEmpty() })
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun inspectWeChatForeground(): String? {
        val packageName = PaymentSources.WECHAT
        val frame = readWeChatFrame()
        if (frame == null) {
            val direct = directTransferVisit
            if (direct?.receipt == null && direct?.lastPendingSeenAt?.let {
                    SystemClock.elapsedRealtime() - it > DIRECT_TRANSFER_TRANSITION_MILLIS
                } == true) clearDirectTransfer()
            return "微信：暂未获取到前台微信页面"
        }
        val (windowId, scope, labels) = frame
        if (labels.isEmpty()) {
            if (wechatPageVisit?.windowId != windowId) noteWeChatReminderPageNoMatch(windowId)
            return "微信：已收到页面事件，未读到可用交易字段"
        }
        val now = System.currentTimeMillis()
        val current = visits[packageName].takeIf { wechatVisitWindowId == windowId } ?: Visit()
        val direct = directTransferVisit
        val incomingTransfer = incomingTransferFields(frame)
        if (scope.page != WeChatPaymentPage.RED_PACKET) {
            val key = direct?.takeIf { it.pendingWindowId == windowId }?.key ?: current.occurrenceKey
            val pendingTransfer = readPendingWeChatTransfer(frame, incomingTransfer, now, key)
            if (pendingTransfer != null) {
                val visit = enterWeChatReminderPage(windowId, WeChatReminderPage.PENDING_TRANSFER)
                val identity = weChatTransferPageIdentity(labels, now)
                    ?: incomingTransfer?.labels?.let { weChatTransferPageIdentity(it, now) }
                val status = showPendingDirectTransfer(windowId, key, pendingTransfer, identity, now)
                if (status == null) visit.presented = true
                return status
            }
        }
        val claimedAmount = weChatClaimedPacketListAmount(labels)
        if (claimedAmount != null) {
            clearDirectTransfer()
            val previousWrite = wechatPageVisit?.takeIf { it.page == WeChatReminderPage.RED_PACKET }?.packetWrite
            val visit = enterWeChatReminderPage(windowId, WeChatReminderPage.PACKET_LIST)
            showWeChatPacketList(visit, claimedAmount, previousWrite)
            return null
        }
        val receiptKey = direct?.key ?: current.occurrenceKey
        fun recognize(key: String) = recognizeWeChatPaymentPage(
            packageName, labels, now, key, requireCompleteReceipt = scope.page == null,
        ) ?: frame.eventLabels?.let { supplement ->
            recognizeWeChatPaymentPage(packageName, labels + supplement, now, key, requireCompleteReceipt = true)
        }
        val observed = recognize(receiptKey)
        if (observed?.isWeChatTransferReceipt() == true) {
            leaveWeChatReminderPage()
            return showCompletedDirectTransfer(windowId, receiptKey, observed, weChatTransferPageIdentity(labels, now))
        }
        if (incomingTransfer?.phase == WeChatIncomingTransferPhase.CREDITED) {
            val visit = enterWeChatReminderPage(windowId, WeChatReminderPage.CREDITED_TRANSFER)
            clearDirectTransfer()
            val receiptFields = incomingTransfer.labels
            val amount = weChatVisibleReminderAmount(receiptFields, WeChatReminderKind.TRANSFER)
            val transferTime = weChatFieldTransferTimeMillis(receiptFields, now)
            val identity = weChatTransferPageIdentity(receiptFields, now)
            return showWeChatPageEditor(
                visit, amount ?: 0L, transferTime ?: now,
                identity ?: transferTime?.let { "transfer:$it|$amount" } ?: visit.key, direction = "INCOME",
                fundingHint = "WECHAT_BALANCE",
            )
        }
        val candidate = if (observed != null && receiptKey != current.occurrenceKey) recognize(current.occurrenceKey) else observed
        if (candidate == null) {
            val page = reminderPage(frame)
            if (page != null && page != WeChatReminderPage.PENDING_TRANSFER && page != WeChatReminderPage.CREDITED_TRANSFER) {
                val visit = enterWeChatReminderPage(windowId, page)
                val matchedLabels = if (reminderPage(labels, scope.page) == page) labels else frame.eventLabels.orEmpty()
                val amount = weChatVisibleReminderAmount(matchedLabels, page.kind)
                    ?: frame.eventLabels?.let { weChatVisibleReminderAmount(labels + it, page.kind) }
                val timestamp = weChatFieldTransferTimeMillis(matchedLabels, now)
                clearDirectTransfer()
                return showWeChatPageEditor(
                    visit, amount ?: 0L, timestamp ?: now,
                    timestamp?.let { "transfer:$it|$amount" } ?: visit.key,
                    direction = if (page == WeChatReminderPage.RECEIVED_PACKET) "INCOME" else "",
                    fundingHint = if (page == WeChatReminderPage.RECEIVED_PACKET) "WECHAT_BALANCE" else readWeChatFundingHint(matchedLabels),
                )
            }
            if (labels.any { it !in WECHAT_PAGE_CHROME } || wechatPageVisit?.windowId != windowId) {
                noteWeChatReminderPageNoMatch(windowId)
            }
            val stillTransitioning = direct?.lastPendingSeenAt?.let {
                SystemClock.elapsedRealtime() - it <= DIRECT_TRANSFER_TRANSITION_MILLIS
            } == true
            if (!stillTransitioning) clearDirectTransfer()
            return "微信：已读到部分字段，未匹配完整交易结果"
        }
        if (candidate.isWeChatPacket()) {
            clearDirectTransfer()
            val page = if (candidate.direction == "INCOME") WeChatReminderPage.RECEIVED_PACKET else WeChatReminderPage.RED_PACKET
            val visit = enterWeChatReminderPage(windowId, page)
            showWeChatPacketOnEntry(visit, candidate)
            return null
        }
        clearDirectTransfer()
        leaveWeChatReminderPage()
        wechatVisitWindowId = windowId
        visits[packageName] = current
        observe(packageName, current, CheckoutObservation(candidate, CheckoutObservationKind.RESULT))
        return null
    }

    private fun incomingTransferFields(frame: WeChatFrame): IncomingTransferFields? {
        val pageHint = frame.scope.page
        val visiblePhase = recognizeWeChatIncomingTransferPhase(frame.labels, pageHint)
        val supplement = frame.eventLabels
        if (supplement != null && (visiblePhase == null ||
                weChatVisibleReminderAmount(frame.labels, WeChatReminderKind.TRANSFER) == null)
        ) {
            val combined = frame.labels + supplement
            val combinedPhase = recognizeWeChatIncomingTransferPhase(combined, pageHint)
            if (combinedPhase != null && (visiblePhase == null || visiblePhase == combinedPhase)) {
                return IncomingTransferFields(combinedPhase, combined)
            }
        }
        return visiblePhase?.let { IncomingTransferFields(it, frame.labels) }
    }

    private fun readPendingWeChatTransfer(
        frame: WeChatFrame,
        incoming: IncomingTransferFields?,
        now: Long,
        key: String,
    ): WeChatPendingTransfer? {
        recognizeWeChatPendingTransfer(frame.labels, now, key)?.let { return it }
        val labels = incoming?.takeIf { it.phase == WeChatIncomingTransferPhase.PENDING }?.labels ?: return null
        val amount = weChatVisibleReminderAmount(labels, WeChatReminderKind.TRANSFER) ?: 0L
        val timestamp = weChatFieldTransferTimeMillis(labels, now)
        val reference = if (timestamp == null) "visit:$key" else "time:$timestamp"
        return WeChatPendingTransfer(
            amount, checkoutFingerprint("wechat-pending-transfer", PaymentSources.WECHAT, "$reference|$amount"),
        )
    }

    private fun reminderPage(frame: WeChatFrame): WeChatReminderPage? =
        reminderPage(frame.labels, frame.scope.page)
            ?: frame.eventLabels?.let { reminderPage(it, frame.scope.page) }

    private fun reminderPage(labels: List<String>, pageHint: WeChatPaymentPage?): WeChatReminderPage? =
        when (recognizeWeChatIncomingTransferPhase(labels, pageHint)) {
            WeChatIncomingTransferPhase.PENDING -> WeChatReminderPage.PENDING_TRANSFER
            WeChatIncomingTransferPhase.CREDITED -> WeChatReminderPage.CREDITED_TRANSFER
            null -> if (recognizeWeChatIncomeReminderPage(labels) == WeChatIncomeReminderPage.RECEIVED_PACKET) {
                WeChatReminderPage.RECEIVED_PACKET
            } else when (recognizeWeChatFieldReminder(labels, pageHint)) {
                WeChatReminderKind.TRANSFER -> WeChatReminderPage.TRANSFER
                WeChatReminderKind.RED_PACKET -> WeChatReminderPage.RED_PACKET
                null -> null
            }
        }

    private fun enterWeChatReminderPage(windowId: Int, page: WeChatReminderPage): WeChatPageVisit {
        val current = wechatPageVisit
        if (current != null && current.windowId == windowId && current.page == page) {
            current.outsideSince = null
            return current
        }
        leaveWeChatReminderPage()
        val entered = WeChatPageVisit(windowId, page)
        wechatPageVisit = entered
        handler.postDelayed(watchWeChatReminderPage, WECHAT_PAGE_WATCH_INTERVAL_MILLIS)
        return entered
    }

    private fun leaveWeChatReminderPage() {
        handler.removeCallbacks(watchWeChatReminderPage)
        val previous = wechatPageVisit ?: return
        wechatPageVisit = null
        previous.displayFingerprint?.let { PaymentOverlay.dismiss(it) }
    }

    private fun noteWeChatReminderPageNoMatch(windowId: Int) {
        val current = wechatPageVisit ?: return
        val now = SystemClock.elapsedRealtime()
        val since = current.outsideSince ?: now.also { current.outsideSince = it }
        if (windowId != current.windowId || now - since >= WECHAT_PAGE_DEPARTURE_MILLIS) {
            leaveWeChatReminderPage()
            clearDirectTransfer()
        }
    }

    private fun checkWeChatReminderPageWindow() {
        val current = wechatPageVisit ?: return
        if (!ready()) {
            leaveWeChatReminderPage()
            return
        }
        if (SystemClock.elapsedRealtime() - current.beganAt >= WECHAT_PAGE_WATCH_MILLIS) return
        checkForegroundWindow()
        if (wechatPageVisit === current) handler.postDelayed(watchWeChatReminderPage, WECHAT_PAGE_WATCH_INTERVAL_MILLIS)
    }

    private fun isWeChatReminderPageVisible(visit: WeChatPageVisit): Boolean {
        if (!ready() || wechatPageVisit !== visit) return false
        val frame = readWeChatFrame() ?: return false
        if (frame.windowId != visit.windowId) return false
        if (visit.page == WeChatReminderPage.PACKET_LIST) {
            return weChatClaimedPacketListAmount(frame.labels) != null
        }
        if (visit.page == WeChatReminderPage.CREDITED_TRANSFER) {
            return incomingTransferFields(frame)?.phase == WeChatIncomingTransferPhase.CREDITED
        }
        val page = reminderPage(frame)
        if (page == visit.page) return true
        if (visit.page != WeChatReminderPage.RECEIVED_PACKET && visit.page != WeChatReminderPage.RED_PACKET) return false
        val expectedDirection = if (visit.page == WeChatReminderPage.RECEIVED_PACKET) "INCOME" else "EXPENSE"
        return recognizeWeChatPaymentPage(
            PaymentSources.WECHAT, frame.labels, System.currentTimeMillis(), visit.key,
            requireCompleteReceipt = frame.scope.page == null,
        )?.let { it.isWeChatPacket() && it.direction == expectedDirection } == true
    }

    private fun showWeChatPageEditor(
        visit: WeChatPageVisit,
        amount: Long,
        paidAt: Long,
        reference: String = visit.key,
        direction: String = "",
        fundingHint: String = "",
    ): String? {
        if (visit.presented) {
            fillWeChatPageDetails(visit, amount, fundingHint)
            return null
        }
        val candidate = PaymentCandidate(
            amountMinor = amount,
            merchant = "",
            channel = "微信支付",
            paidAtMillis = paidAt,
            fingerprint = checkoutFingerprint("wechat-page-editor", PaymentSources.WECHAT, reference),
            fundingHint = fundingHint,
            direction = direction,
            eventKind = visit.page.kind.name,
            fromCheckoutScreen = true,
        )
        if (!PaymentOverlay.showWeChatPageEditor(applicationContext, candidate) { isWeChatReminderPageVisible(visit) }) {
            return "微信：已识别交易页面，记账弹窗暂未显示"
        }
        visit.displayFingerprint = candidate.fingerprint
        visit.pageEditorCandidate = candidate
        visit.presented = true
        Diagnostics.checkoutStatus = "微信：已提交记账弹窗"
        return null
    }

    private fun showWeChatPacketOnEntry(visit: WeChatPageVisit, candidate: PaymentCandidate) {
        if (visit.presented) {
            fillWeChatPageDetails(visit, candidate.amountMinor, candidate.fundingHint)
            return
        }
        if (visit.packetWrite?.isActive == true) return
        val now = System.currentTimeMillis()
        val noStableId = candidate.fingerprint.startsWith("checkout:")
        visit.packetWrite = scope.launch {
            try {
                val inbox = LedgerDatabase.get(applicationContext).paymentInboxDao()
                val recent = recentWeChatPacket?.takeIf {
                    noStableId && it.expiresAt >= now && it.windowId == visit.windowId &&
                        it.amount == candidate.amountMinor && it.direction == candidate.direction
                }
                val canonical = if (recent == null) inbox.offerScreenPaymentWithPending(candidate).pending
                    else inbox.pendingCandidate(recent.fingerprint)
                if (canonical == null) {
                    visit.presented = true
                    if (wechatPageVisit === visit) Diagnostics.checkoutStatus = "微信：这笔红包已处理"
                    return@launch
                }
                if (noStableId && recent == null) {
                    recentWeChatPacket = RecentWeChatPacket(
                        visit.windowId, candidate.amountMinor, candidate.direction, canonical.fingerprint,
                        now + WECHAT_PACKET_REPEAT_MILLIS,
                    )
                }
                WeChatPacketPrompts.remember(canonical)
                if (!isWeChatReminderPageVisible(visit)) return@launch
                deliverWeChatPacket(visit, canonical) { isWeChatReminderPageVisible(visit) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (wechatPageVisit === visit) Diagnostics.checkoutStatus = "微信：暂时无法读取红包账单"
            }
        }
    }

    private fun fillWeChatPageDetails(visit: WeChatPageVisit, amount: Long, fundingHint: String) {
        val editor = visit.pageEditorCandidate ?: return
        val filled = editor.copy(
            amountMinor = editor.amountMinor.takeIf { it > 0 } ?: amount,
            fundingHint = editor.fundingHint.ifEmpty { fundingHint },
        )
        if (filled == editor) return
        visit.pageEditorCandidate = filled
        PaymentOverlay.enrichCheckout(filled)
    }

    private fun deliverWeChatPacket(visit: WeChatPageVisit, candidate: PaymentCandidate, canShow: () -> Boolean) {
        visit.displayFingerprint = candidate.fingerprint
        Diagnostics.checkoutStatus = "微信：已提交红包记账弹窗"
        visit.presented = true
        PaymentOverlay.deliver(applicationContext, candidate, PaymentPromptOrigin.CHECKOUT_SCREEN, canShow = canShow) {
            visit.presented = false
            if (wechatPageVisit === visit) Diagnostics.checkoutStatus = "微信：已识别红包，记账弹窗暂未显示"
        }
    }

    private fun showPendingDirectTransfer(
        windowId: Int,
        key: String,
        transfer: WeChatPendingTransfer,
        identity: String?,
        observedAtMillis: Long,
    ): String? {
        val visit = directTransferVisit?.takeIf {
            it.pendingWindowId == windowId && it.preview.fingerprint == transfer.fingerprint && it.receipt == null
        } ?: run {
            clearDirectTransfer()
            DirectTransferVisit(windowId, key, PaymentCandidate(
                amountMinor = transfer.amountMinor,
                merchant = "",
                channel = "微信支付",
                paidAtMillis = observedAtMillis,
                fingerprint = transfer.fingerprint,
                fundingHint = "WECHAT_BALANCE",
                direction = "INCOME",
                eventKind = "TRANSFER",
                fromCheckoutScreen = true,
            ), identity).also { directTransferVisit = it }
        }
        visit.lastPendingSeenAt = SystemClock.elapsedRealtime()
        return showDirectTransfer(visit)
    }

    private fun showCompletedDirectTransfer(
        windowId: Int,
        key: String,
        receipt: PaymentCandidate,
        identity: String?,
    ): String? {
        val current = directTransferVisit
        val repeat = current?.receipt?.fingerprint == receipt.fingerprint
        val followsPending = current?.lastPendingSeenAt?.let { seenAt ->
            val sameTransfer = if (current.identity != null || identity != null) {
                current.identity != null && current.identity == identity
            } else {
                current.pendingWindowId == windowId && SystemClock.elapsedRealtime() - seenAt <= DIRECT_TRANSFER_TRANSITION_MILLIS
            }
            val matchAmount = current.preview.amountMinor == receipt.amountMinor ||
                (current.preview.amountMinor == 0L && identity != null && current.identity == identity)
            current.receipt == null && matchAmount && sameTransfer
        } == true
        val visit = if (current != null && (repeat || followsPending)) current else {
            clearDirectTransfer()
            DirectTransferVisit(windowId, key, receipt, identity).also { directTransferVisit = it }
        }
        visit.receipt = receipt
        visit.receiptWindowId = windowId
        handler.removeCallbacks(watchDirectTransfer)
        if (visit.shown) {
            if (!followsPending) return null
            if (PaymentOverlay.completeDirectWeChatTransfer(visit.preview.fingerprint, receipt)) {
                Diagnostics.checkoutStatus = "微信：转账已到账，可直接保存"
                return null
            }
            // The preview may have been dismissed to reach WeChat's own collect button.
            visit.shown = false
        }
        if (!visit.checkedReceipt && visit.checking?.isActive != true) {
            visit.checking = scope.launch {
                try {
                    val state = LedgerDatabase.get(applicationContext).paymentInboxDao().paymentScanState(receipt.fingerprint)
                    if (directTransferVisit !== visit) return@launch
                    visit.handled = state != null && (!state.pending || state.archived || state.confirmed)
                    visit.checkedReceipt = true
                    if (!visit.handled && ready()) showDirectTransfer(visit)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Diagnostics.checkoutStatus = "微信：暂时无法检查这笔收款"
                }
            }
        }
        if (visit.handled || visit.shown) return null
        return if (visit.checkedReceipt) showDirectTransfer(visit) else "微信：正在检查这笔收款"
    }

    private fun showDirectTransfer(visit: DirectTransferVisit): String? {
        if (visit.shown) return null
        val shown = PaymentOverlay.showDirectWeChatTransfer(
            applicationContext, visit.preview.fingerprint, visit.preview, visit.receipt,
        ) { isDirectTransferPageVisible(visit) }
        if (!shown) return "微信：已识别收款，暂未显示记账弹窗"
        visit.shown = true
        if (visit.receipt == null) {
            visit.watchUntil = SystemClock.elapsedRealtime() + DIRECT_TRANSFER_WATCH_MILLIS
            Diagnostics.checkoutStatus = "微信：已打开收款记账弹窗，等待到账"
            handler.removeCallbacks(watchDirectTransfer)
            handler.postDelayed(watchDirectTransfer, DIRECT_TRANSFER_WINDOW_CHECK_MILLIS)
        } else {
            Diagnostics.checkoutStatus = "微信：转账已到账，可直接保存"
        }
        return null
    }

    private fun isDirectTransferPageVisible(visit: DirectTransferVisit): Boolean {
        if (!ready() || directTransferVisit !== visit) return false
        val frame = readWeChatFrame() ?: return false
        val now = System.currentTimeMillis()
        val receipt = visit.receipt
        return if (receipt == null) {
            frame.windowId == visit.pendingWindowId && frame.scope.page != WeChatPaymentPage.RED_PACKET &&
                readPendingWeChatTransfer(frame, incomingTransferFields(frame), now, visit.key)
                    ?.fingerprint == visit.preview.fingerprint
        } else {
            frame.windowId == visit.receiptWindowId && recognizeWeChatPaymentPage(
                PaymentSources.WECHAT, frame.labels, now, visit.key, requireCompleteReceipt = frame.scope.page == null,
            )?.fingerprint == receipt.fingerprint
        }
    }

    private fun checkDirectTransferWindow() {
        val visit = directTransferVisit ?: return
        if (!ready()) {
            clearDirectTransfer()
            return
        }
        if (SystemClock.elapsedRealtime() >= visit.watchUntil) return
        if (visit.receipt == null) inspectWeChatForeground()
        if (directTransferVisit === visit && visit.receipt == null) {
            handler.postDelayed(watchDirectTransfer, DIRECT_TRANSFER_WINDOW_CHECK_MILLIS)
        }
    }

    private fun clearDirectTransfer() {
        handler.removeCallbacks(watchDirectTransfer)
        val visit = directTransferVisit ?: return
        directTransferVisit = null
        visit.checking?.cancel()
        PaymentOverlay.dismissDirectWeChatTransfer()
    }

    private fun showWeChatPacketList(visit: WeChatPageVisit, amount: Long, earlierWrite: Job?) {
        if (visit.presented || visit.packetWrite?.isActive == true) return
        val canShow = { isWeChatPacketListVisible(visit, amount) }
        visit.packetWrite = scope.launch {
            try {
                earlierWrite?.join()
                if (!canShow()) return@launch
                val prior = WeChatPacketPrompts.matching(amount)
                val pending = prior?.let {
                    LedgerDatabase.get(applicationContext).paymentInboxDao().pendingCandidate(it.fingerprint)
                }
                if (!canShow()) return@launch
                if (prior == null || (prior.direction == "INCOME" && pending != null)) {
                    val status = showWeChatPageEditor(visit, amount, System.currentTimeMillis())
                    if (status != null) Diagnostics.checkoutStatus = status
                } else if (pending != null) {
                    deliverWeChatPacket(visit, pending, canShow)
                } else {
                    visit.presented = true
                    Diagnostics.checkoutStatus = "微信：这笔红包已处理"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (canShow()) Diagnostics.checkoutStatus = "微信：暂时无法读取红包账单"
            }
        }
    }

    private fun isWeChatPacketListVisible(visit: WeChatPageVisit, amount: Long): Boolean {
        if (!ready() || wechatPageVisit !== visit) return false
        val frame = readWeChatFrame() ?: return false
        return frame.windowId == visit.windowId && weChatClaimedPacketListAmount(frame.labels) == amount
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
            root.windowId to readLabels(root, packageName, MAX_NODES, MAX_LABELS)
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
        val incomingCandidate = observation.candidate
        val changedPaymentResult = packageName in TYPED_RESULT_PACKAGES && current.candidate?.let {
            it.direction != incomingCandidate.direction || it.eventKind != incomingCandidate.eventKind ||
                it.amountMinor > 0L && incomingCandidate.amountMinor > 0L && it.amountMinor != incomingCandidate.amountMinor
        } == true
        val distinctResult = changedPaymentResult || startsNewCheckoutVisit(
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
                    val added = if (first) inbox.offerScreenPayment(candidate) else inbox.enrichScreenPayment(candidate)
                    visit.persisted = candidate
                    if (!ready()) break
                    if (first && added) {
                        Diagnostics.checkoutStatus = "${candidate.channel}：已生成待确认账单"
                        if (Diagnostics.enabled) Diagnostics.add("${candidate.channel}：已提交页面记账面板")
                        PaymentOverlay.deliver(applicationContext, candidate, PaymentPromptOrigin.CHECKOUT_SCREEN) {
                            if (ready() && alertsEnabled) {
                                PaymentAlertNotification.show(applicationContext, candidate)
                            }
                        }
                    } else if (!first && added) {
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
        wechatScope: WeChatReadScope? = null,
        onPrivateFields: (() -> Unit)? = null,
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
                    val nodePackage = node.packageName?.toString()
                    val privateInput = node.isPassword || node.isEditable
                    val sensitive = Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive
                    if (nodePackage != packageName && (wechatScope == null || nodePackage != null)) continue
                    if (wechatScope != null && node.isVisibleToUser) {
                        if (privateInput || sensitive) onPrivateFields?.invoke()
                        if (node.isPassword || (wechatScope.page == null && privateInput)) return emptyList()
                    }
                    if (privateInput || sensitive) continue
                    if (node.isVisibleToUser && nodePackage == packageName) {
                        if (wechatScope == null) {
                            val label = node.text?.takeUnless(CharSequence::isBlank) ?: node.contentDescription
                            if (label != null && label.isNotBlank() && label.length <= MAX_LABEL_LENGTH) {
                                labels.add(label.toString().trim())
                            }
                        } else {
                            for (raw in listOfNotNull(node.text, node.contentDescription).distinct()) {
                                for (label in weChatPaymentLabels(wechatScope.page, raw.toString(), labels.lastOrNull())) {
                                    if (labels.size == labelLimit) break
                                    if (label != labels.lastOrNull()) labels.add(label)
                                }
                            }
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
        const val WECHAT_RECEIPT_NODE_LIMIT = 320
        const val WECHAT_RECEIPT_LABEL_LIMIT = 72
        val WECHAT_READ_DELAYS = longArrayOf(25L, 120L, 280L, 550L, 900L)
        const val DIRECT_TRANSFER_WINDOW_CHECK_MILLIS = 500L
        const val DIRECT_TRANSFER_TRANSITION_MILLIS = 3_000L
        const val DIRECT_TRANSFER_WATCH_MILLIS = 120_000L
        const val EVENT_FIELDS_MILLIS = 700L
        const val WECHAT_PAGE_DEPARTURE_MILLIS = 250L
        const val WECHAT_PAGE_WATCH_INTERVAL_MILLIS = 800L
        const val WECHAT_PAGE_WATCH_MILLIS = 45_000L
        const val WECHAT_PACKET_REPEAT_MILLIS = 120_000L
        val WECHAT_PAGE_CHROME = setOf("返回", "关闭", "更多")
        const val FOREGROUND_WINDOW_CHANGES = AccessibilityEvent.WINDOWS_CHANGE_ADDED or AccessibilityEvent.WINDOWS_CHANGE_REMOVED or
            AccessibilityEvent.WINDOWS_CHANGE_ACTIVE or AccessibilityEvent.WINDOWS_CHANGE_FOCUSED
        const val FAST_READ_INTERVAL_MILLIS = 45L
        const val WINDOW_SETTLE_MILLIS = 55L
        const val AMOUNT_WAIT_MILLIS = 300L
        const val REARM_MILLIS = 800L
        val STABLE_REFERENCE_KINDS = setOf("transaction", "checkout-order", "wechat-receipt", "wechat-receipt-time")
        val TYPED_RESULT_PACKAGES = setOf(PaymentSources.WECHAT, PaymentSources.ALIPAY)
        val checkoutButtons = setOf("提交订单", "立即支付", "确认支付", "确认付款", "去支付", "确认并支付")
    }
}

