package com.smartledger.prototype

import android.app.Notification
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs

class PaymentNotificationListener : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var recognitionEnabled = false
    private var alertsEnabled = false
    private var scanJob: Job? = null
    private var scanGeneration = 0L
    private val inboxWrites = Mutex()

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            applicationContext.paymentAlertPreference().collect { alertsEnabled = it }
        }
        scope.launch {
            applicationContext.paymentRecognitionPreference().collect { enabled ->
                recognitionEnabled = enabled
                if (!enabled) PaymentOverlay.dismissOrigin(PaymentPromptOrigin.NOTIFICATION)
            }
        }
    }

    override fun onListenerConnected() {
        Diagnostics.connected = true
        Diagnostics.reconnectStatus = null
        Diagnostics.scanActivePayments = ::scanActivePayments
        Diagnostics.add("监听服务已连接")
    }

    override fun onListenerDisconnected() {
        stopRecognition()
        Diagnostics.add("监听服务已断开")
    }

    override fun onDestroy() {
        stopRecognition()
        scope.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val receivedAt = SystemClock.elapsedRealtime()
        if (!Diagnostics.connected || (!Diagnostics.enabled && !recognitionEnabled)) return
        val channel = PaymentSources.channel(sbn.packageName) ?: return
        val check = inspectSafely(sbn, channel)
        if (Diagnostics.enabled) Diagnostics.add(check.summary)
        if (!recognitionEnabled) {
            Diagnostics.paymentStatus = "${check.channel}：已收到通知，支付识别开关关闭"
            return
        }

        if (check.candidate == null) {
            Diagnostics.paymentStatus = "${check.channel}：${check.reason}"
            return
        }
        if (check.candidate.isWeChatTransferReceipt()) {
            Diagnostics.paymentStatus = "微信：转账收款可在微信收款页直接记账"
            return
        }
        scope.launch {
            try {
                if (!recognitionEnabled || !Diagnostics.connected) return@launch
                // Give the direct child notification a chance to arrive before recording its group summary.
                if (check.groupSummary) delay(300)
                val siblings = matchingGroupChecks(sbn, check)
                if (!recognitionEnabled || !Diagnostics.connected) return@launch
                val inbox = inbox()
                val (candidate, added) = inboxWrites.withLock {
                    val selected = primaryCandidate(check, siblings, inbox)
                    selected to inbox.offer(selected)
                }
                Diagnostics.paymentStatus = if (added) {
                    "${check.channel}：已生成待确认账单"
                } else {
                    "${check.channel}：同一通知已处理"
                }
                if (added && candidate.isWeChatPacket()) {
                    WeChatPacketPrompts.remember(candidate)
                } else if (added && recognitionEnabled && Diagnostics.connected) {
                    PaymentOverlay.deliver(applicationContext, candidate, PaymentPromptOrigin.NOTIFICATION) {
                        if (recognitionEnabled && alertsEnabled && Diagnostics.connected) {
                            val sent = PaymentAlertNotification.show(applicationContext, candidate)
                            if (Diagnostics.enabled) {
                                Diagnostics.add(if (sent) "悬浮窗未能显示，已发送后备通知" else "后备通知未能发送")
                            }
                        }
                    }
                    if (Diagnostics.enabled) {
                        val elapsed = SystemClock.elapsedRealtime() - receivedAt
                        Diagnostics.add("已请求记账面板，应用内耗时 ${elapsed}ms")
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Diagnostics.paymentStatus = "无法保存待确认账单"
            }
        }
    }

    private fun scanActivePayments() {
        if (Diagnostics.paymentScanRunning || !Diagnostics.connected) return
        val generation = ++scanGeneration
        scanJob?.cancel()
        Diagnostics.paymentScanRunning = true
        Diagnostics.paymentScanReport = null
        Diagnostics.scanStatus = "正在检查…"
        scanJob = scope.launch {
            try {
                val checks = withContext(Dispatchers.Default) {
                    activeNotifications.orEmpty()
                        .filter { it.packageName in PaymentSources.packages }
                        .sortedByDescending { it.postTime }
                        .mapNotNull { notification ->
                            val channel = PaymentSources.channel(notification.packageName) ?: return@mapNotNull null
                            inspectSafely(notification, channel)
                        }
                }
                if (generation != scanGeneration) return@launch
                if (Diagnostics.enabled) checks.forEach { Diagnostics.add(it.summary) }
                val matchedChecks = checks.filter { it.candidate?.isWeChatTransferReceipt() == false }
                if (matchedChecks.isEmpty()) {
                    Diagnostics.paymentScanReport = PaymentScanReport(checks.size, emptyList())
                    Diagnostics.scanStatus = checks.firstOrNull()?.let {
                        "检查 ${checks.size} 条通知，未识别到支付。最近未匹配项：${it.channel}：${it.reason}"
                    } ?: "没有找到仍在通知栏的受支持应用通知。"
                    return@launch
                }
                val database = LedgerDatabase.get(applicationContext)
                val inbox = database.paymentInboxDao()
                val candidates = inboxWrites.withLock {
                    if (generation != scanGeneration || !Diagnostics.connected) return@launch
                    matchedChecks.map { check -> primaryCandidate(check, matchedChecks, inbox) }
                        .distinctBy { it.fingerprint }
                        .onEach { inbox.offer(it) }
                }
                database.observePaymentScan(checks.size, candidates).collect { report ->
                    if (generation != scanGeneration) return@collect
                    Diagnostics.paymentScanReport = report
                    Diagnostics.paymentScanRunning = false
                    Diagnostics.scanStatus = "检查 ${report.checked} 条通知，识别 ${report.hits.size} 笔。"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation == scanGeneration) {
                    Diagnostics.scanStatus = "无法检查通知。请确认监听服务仍已连接。"
                }
            } finally {
                if (generation == scanGeneration) Diagnostics.paymentScanRunning = false
            }
        }
    }

    private fun inspectSafely(sbn: StatusBarNotification, channel: String): PaymentCheck = try {
        inspect(sbn, channel).copy(
            groupKey = sbn.groupKey.takeIf { sbn.isGroup },
            groupSummary = sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0,
        )
    } catch (_: RuntimeException) {
        PaymentCheck(channel, channel, "无法读取该通知", null)
    }

    private fun inspect(sbn: StatusBarNotification, channel: String): PaymentCheck {
        val extras = sbn.notification.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val expandedTitle = extras?.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()
        val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val expanded = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val lines = extras?.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.map { it?.toString().orEmpty() }.orEmpty()
        val groups = sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0
        val messages = extras?.containsKey(Notification.EXTRA_MESSAGES) == true
        val listPresence = if (lines.any(String::isNotBlank)) "有" else "无"
        val summary = "$channel · 标题${presence(title)} · 正文${presence(text)} · 展开内容${presence(expanded)} · 列表内容$listPresence"
        if (groups || messages) {
            val latest = if (messages) try {
                NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(sbn.notification)
                    ?.messages?.lastOrNull()
            } catch (_: RuntimeException) {
                null
            } else null
            val recentMessage = latest?.text?.toString().orEmpty()
            val sender = latest?.person?.name?.toString()
            val detailTitle = expandedTitle?.takeIf(String::isNotBlank) ?: title
            val layouts = listOf(
                title to recentMessage, title to text, detailTitle to expanded,
                detailTitle to if (lines.size <= 16) lines.joinToString("\n") else "",
            ).distinct()
            val debits = layouts.filter { it.second.isNotBlank() }.mapNotNull { (heading, body) ->
                PaymentRecognition.fromAutomaticDebit(sbn.packageName, heading, body, sbn.key, sbn.postTime, sender)
            }
            if (debits.isNotEmpty()) {
                val references = debits.map { it.fingerprint }.filter { it.startsWith("transaction:") }.distinct()
                val debit = if (debits.map { it.amountMinor }.distinct().size == 1 && references.size <= 1) {
                    debits.firstOrNull { it.fingerprint == references.singleOrNull() } ?: debits.first()
                } else {
                    null
                }
                return PaymentCheck(
                    channel, summary, if (debit == null) "扣费记录内容不一致，请核对" else "已识别扣费", debit,
                )
            }
            if (groups) return PaymentCheck(channel, summary, "通知分组摘要", null)
            val candidate = PaymentRecognition.fromMoneyMessage(
                sbn.packageName, title, recentMessage.ifBlank { text }, sbn.key, sbn.postTime, sender = sender,
            )
            val reason = if (candidate != null) "资金消息待核对" else "普通消息，未生成账单"
            return PaymentCheck(channel, summary, reason, candidate)
        }

        val result = evaluatePaymentContent(
            sbn.packageName, title, text, expanded, lines, sbn.key, sbn.postTime, expandedTitle,
        )
        return PaymentCheck(channel, summary, result.reason, result.candidate)
    }

    private suspend fun matchingGroupChecks(sbn: StatusBarNotification, check: PaymentCheck): List<PaymentCheck> {
        val groupKey = check.groupKey ?: return emptyList()
        return withContext(Dispatchers.Default) {
            try {
                activeNotifications.orEmpty().filter { sibling ->
                    sibling.key != sbn.key && sibling.packageName == sbn.packageName && sibling.groupKey == groupKey
                }.map { inspectSafely(it, check.channel) }
            } catch (_: RuntimeException) {
                emptyList()
            }
        }
    }

    private suspend fun primaryCandidate(
        check: PaymentCheck,
        related: List<PaymentCheck>,
        inbox: PaymentInboxDao,
    ): PaymentCandidate {
        val candidate = checkNotNull(check.candidate)
        val groupKey = check.groupKey ?: return candidate
        val inGroup = related.filter { it.groupKey == groupKey }
        val summary = if (check.groupSummary) candidate else inGroup.asSequence()
            .filter { it.groupSummary }.mapNotNull { it.candidate }
            .filter { candidate.sameGroupedPayment(it) }.minWithOrNull(preferGroupMatch(candidate))
            ?: return candidate
        val child = (sequenceOf(check) + inGroup.asSequence()).filterNot { it.groupSummary }
            .mapNotNull { it.candidate }.filter { summary.sameGroupedPayment(it) }
            .minWithOrNull(preferGroupMatch(summary)) ?: return candidate
        // A group summary describes at most one payment. Leave other child payments independent.
        if (!check.groupSummary && child.fingerprint != candidate.fingerprint) return candidate
        // If only a summary was visible earlier, preserve its existing inbox/confirmation identity.
        return if (inbox.paymentScanState(child.fingerprint) == null && inbox.paymentScanState(summary.fingerprint) != null) {
            summary
        } else {
            child
        }
    }

    private fun preferGroupMatch(reference: PaymentCandidate): Comparator<PaymentCandidate> =
        compareBy<PaymentCandidate> { it.fingerprint != reference.fingerprint }
            .thenBy { abs(it.paidAtMillis - reference.paidAtMillis) }
            .thenBy { it.fingerprint }

    private fun PaymentCandidate.sameGroupedPayment(other: PaymentCandidate): Boolean {
        if (fingerprint == other.fingerprint) return true
        if (fingerprint.startsWith("transaction:") && other.fingerprint.startsWith("transaction:")) return false
        return amountMinor > 0 && amountMinor == other.amountMinor && eventKind == other.eventKind &&
            direction == other.direction && channel == other.channel &&
            (merchant.isBlank() || other.merchant.isBlank() || merchant == other.merchant) &&
            abs(paidAtMillis - other.paidAtMillis) <= 12_000L
    }

    private fun inbox() = LedgerDatabase.get(applicationContext).paymentInboxDao()

    private fun stopRecognition() {
        Diagnostics.connected = false
        Diagnostics.enabled = false
        Diagnostics.scanActivePayments = null
        if (Diagnostics.paymentScanRunning) Diagnostics.scanStatus = "监听服务断开，检查已停止。"
        scanGeneration++
        scanJob?.cancel()
        scanJob = null
        Diagnostics.paymentScanRunning = false
        Diagnostics.paymentScanReport = null
        PaymentOverlay.dismissOrigin(PaymentPromptOrigin.NOTIFICATION)
    }

    private fun presence(value: String) = if (value.isBlank()) "无" else "有"

    private data class PaymentCheck(
        val channel: String,
        val fields: String,
        val reason: String,
        val candidate: PaymentCandidate?,
        val groupKey: String? = null,
        val groupSummary: Boolean = false,
    ) {
        val summary: String get() = "$fields · $reason"
    }
}
