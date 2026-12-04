package com.smartledger.prototype

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import java.util.UUID

internal sealed interface LedgerHistory {
    data object Loading : LedgerHistory
    data object Unavailable : LedgerHistory
    data class Loaded(val entries: List<LedgerEntry>) : LedgerHistory
}

internal data class LedgerDraft(
    val original: LedgerEntry? = null,
    val candidate: PaymentCandidate? = null,
    val isWalletTransfer: Boolean = false,
) {
    val isNew: Boolean get() = original == null
    val isManualNew: Boolean get() = original == null && candidate == null
    val isSimulated: Boolean get() = candidate?.simulated ?: (original?.source == "SIMULATED")
}

internal data class DuplicateBillWarning(
    val existing: LedgerEntry,
    val attempted: LedgerEntry,
)

internal sealed interface CategoryCatalog {
    data object Loading : CategoryCatalog
    data object Unavailable : CategoryCatalog
    data class Ready(val categories: List<LedgerCategory>) : CategoryCatalog
}

internal enum class InboxCleanupRange { LastWeek, All }

internal fun lastWeekInboxDates(today: LocalDate): Pair<LocalDate, LocalDate> {
    val thisWeekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    return thisWeekStart.minusWeeks(1) to thisWeekStart
}

class LedgerViewModel(application: Application) : AndroidViewModel(application) {
    private val database by lazy { LedgerDatabase.get(application) }
    private val dao get() = database.ledgerDao()
    private val inbox get() = database.paymentInboxDao()
    private var historyJob: Job? = null
    private var inboxJob: Job? = null
    private var categoryJob: Job? = null
    private var reviewTarget: String? = null
    private var simulating = false

    internal var history by mutableStateOf<LedgerHistory>(LedgerHistory.Loading)
        private set
    internal var reviewInbox by mutableStateOf<List<PaymentInboxRecord>?>(null)
        private set
    internal val pendingCount: Int get() = reviewInbox?.count { it.pending } ?: 0
    internal var inboxError by mutableStateOf(false)
        private set
    internal var inboxCleaning by mutableStateOf(false)
        private set
    internal var lastSimulation by mutableStateOf<PaymentCandidate?>(null)
        private set
    internal var draft by mutableStateOf<LedgerDraft?>(null)
        private set
    internal var refundDraftId by mutableStateOf<String?>(null)
        private set
    internal var saving by mutableStateOf(false)
        private set
    internal var resetting by mutableStateOf(false)
        private set
    internal var saveError by mutableStateOf<String?>(null)
        private set
    internal var duplicateWarning by mutableStateOf<DuplicateBillWarning?>(null)
        private set
    internal var saveResult by mutableStateOf<String?>(null)
        private set
    internal var categoryCatalog by mutableStateOf<CategoryCatalog>(CategoryCatalog.Loading)
        private set

    init {
        loadHistory()
        loadInbox()
        loadCategories()
        viewModelScope.launch {
            try {
                inbox.pruneExpiredCheckoutMatches()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Expired matches will be pruned on the next recognition.
            }
        }
    }

    internal fun loadCategories() {
        categoryJob?.cancel()
        categoryCatalog = CategoryCatalog.Loading
        categoryJob = viewModelScope.launch {
            try {
                database.categoryDao().observeAll().collect { categoryCatalog = CategoryCatalog.Ready(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                categoryCatalog = CategoryCatalog.Unavailable
            }
        }
    }

    internal suspend fun saveCategory(id: String?, type: String, name: String, icon: String) {
        database.saveCategory(id, type, name, icon)
    }

    internal fun loadHistory() {
        historyJob?.cancel()
        history = LedgerHistory.Loading
        historyJob = viewModelScope.launch {
            try {
                dao.observeEntries().collect { entries -> history = LedgerHistory.Loaded(entries) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                history = LedgerHistory.Unavailable
            }
        }
    }

    internal fun loadInbox() {
        inboxJob?.cancel()
        inboxError = false
        inboxJob = viewModelScope.launch {
            try {
                inbox.observeReviewInbox().collect { entries ->
                    reviewInbox = entries
                    openRequestedDraft()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                inboxError = true
            }
        }
    }

    internal fun requestReview(fingerprint: String) {
        if (draft != null || saving || inboxCleaning || resetting) {
            saveResult = "请先处理当前账单，再到待确认页查看新记录"
            return
        }
        reviewTarget = fingerprint
        openRequestedDraft()
    }

    private fun openRequestedDraft() {
        if (resetting) return
        val entries = reviewInbox ?: return
        val fingerprint = reviewTarget ?: return
        reviewTarget = null
        val record = entries.firstOrNull { it.fingerprint == fingerprint }
        if (record?.pending != true) {
            saveResult = "这笔账单已处理或已不在待确认列表"
        } else {
            review(record.asCandidate())
        }
    }

    internal fun clearReviewInbox(range: InboxCleanupRange) {
        if (inboxCleaning || saving || resetting) return
        inboxCleaning = true
        viewModelScope.launch {
            try {
                val archived = when (range) {
                    InboxCleanupRange.LastWeek -> {
                        val zone = ZoneId.systemDefault()
                        val (fromDate, untilDate) = lastWeekInboxDates(LocalDate.now(zone))
                        inbox.archiveReviewInbox(
                            fromDate.atStartOfDay(zone).toInstant().toEpochMilli(),
                            untilDate.atStartOfDay(zone).toInstant().toEpochMilli(),
                        )
                    }
                    InboxCleanupRange.All -> inbox.archiveReviewInbox()
                }.toSet()
                reviewInbox = reviewInbox?.filterNot { it.fingerprint in archived }
                val activeFingerprint = draft?.candidate?.fingerprint
                if (activeFingerprint != null && activeFingerprint in archived) dismissDraft()
                for (fingerprint in archived) {
                    PaymentOverlay.dismiss(fingerprint)
                    try {
                        PaymentAlertNotification.dismiss(getApplication(), fingerprint)
                    } catch (_: RuntimeException) {
                        // The list cleanup has already committed.
                    }
                }
                saveResult = if (archived.isEmpty()) "此范围内没有可清理的记录" else "已从待确认列表清理 ${archived.size} 条记录"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                saveResult = "无法清理待确认列表，请重试"
            } finally {
                inboxCleaning = false
            }
        }
    }

    internal fun simulatePayment() {
        offerSimulation(PaymentRecognition.simulation(), previewOverlay = false, open = true)
    }

    internal fun replaySimulation() {
        val candidate = lastSimulation ?: return
        offerSimulation(candidate, previewOverlay = false, open = false)
    }

    internal fun previewOverlay(huabei: Boolean = false) {
        val candidate = if (huabei) simulateAlipayHuabei() else PaymentRecognition.simulation()
        if (candidate == null) {
            saveResult = "支付宝花呗测试样本未匹配"
            return
        }
        offerSimulation(candidate, previewOverlay = true, open = false)
    }

    internal fun previewNotificationAlert() {
        offerSimulation(
            PaymentRecognition.simulation(),
            previewOverlay = false,
            open = false,
            previewNotification = true,
        )
    }

    internal fun previewRedPacket() {
        offerSimulation(simulateRedPacketReview(), previewOverlay = true, open = false)
    }

    internal fun showPendingOverlay(candidate: PaymentCandidate) {
        if (resetting) return
        viewModelScope.launch {
            delay(350)
            if (resetting) return@launch
            val current = reviewInbox?.firstOrNull { it.pending && it.fingerprint == candidate.fingerprint }
                ?: return@launch
            if (!Diagnostics.inForeground) PaymentOverlay.show(getApplication(), current.asCandidate())
        }
    }

    private fun offerSimulation(
        candidate: PaymentCandidate,
        previewOverlay: Boolean,
        open: Boolean,
        previewNotification: Boolean = false,
    ) {
        if (simulating || saving || resetting) return
        simulating = true
        viewModelScope.launch {
            try {
                val added = inbox.offer(candidate)
                if (!added) {
                    saveResult = "重复事件已忽略"
                    return@launch
                }
                lastSimulation = candidate
                if (open) review(candidate)
                if (previewOverlay) {
                    delay(350)
                    PaymentOverlay.deliver(getApplication(), candidate, PaymentPromptOrigin.PREVIEW) {}
                }
                if (previewNotification) {
                    saveResult = if (PaymentAlertNotification.show(getApplication(), candidate)) {
                        "已发送测试通知"
                    } else {
                        "测试账单已进入待确认，系统通知未能发送"
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                saveResult = "无法创建模拟支付，请重试"
            } finally {
                simulating = false
            }
        }
    }

    internal fun review(candidate: PaymentCandidate) {
        openDraft(LedgerDraft(candidate = candidate))
    }

    internal fun addManualEntry() {
        openDraft(LedgerDraft())
    }

    internal fun addWalletTransfer() {
        openDraft(LedgerDraft(isWalletTransfer = true))
    }

    internal fun edit(entry: LedgerEntry) {
        openDraft(LedgerDraft(original = entry, isWalletTransfer = entry.type == "TRANSFER"))
    }

    private fun openDraft(value: LedgerDraft) {
        if (saving || draft != null || resetting) return
        saveError = null
        duplicateWarning = null
        draft = value
    }

    internal fun dismissDraft() {
        if (saving) return
        draft = null
        refundDraftId = null
        duplicateWarning = null
        saveError = null
    }

    internal fun startRefund() {
        val original = draft?.original ?: return
        if (saving || original.refundOfEntryId != null || original.type !in setOf("EXPENSE", "INCOME")) return
        refundDraftId = UUID.randomUUID().toString()
        saveError = null
    }

    internal fun dismissRefund() {
        if (saving) return
        refundDraftId = null
        saveError = null
    }

    internal fun confirmRefund(amountMinor: Long, note: String, paidAtMillis: Long) {
        val original = draft?.original ?: return
        val refundId = refundDraftId ?: return
        resolveDraft {
            database.recordRefund(original.id, refundId, amountMinor, note, paidAtMillis)
            "退款已记录到首页账单"
        }
    }

    internal fun returnToDraft() {
        if (saving) return
        duplicateWarning = null
        saveError = null
    }

    internal fun ignoreDuplicate() {
        if (duplicateWarning == null || saving) return
        if (draft?.candidate != null) ignoreDraft() else dismissDraft()
    }

    internal fun continueDuplicate() {
        val warning = duplicateWarning ?: return
        val active = draft ?: return
        if (saving) return
        duplicateWarning = null
        saveEntry(active, warning.attempted, acknowledgedDuplicateId = warning.existing.id)
    }

    internal fun clearResult() {
        saveResult = null
    }

    internal fun resetLedgerAndWallet() {
        if (resetting) {
            saveResult = "正在重置，请稍候。"
            return
        }
        if (saving || inboxCleaning || simulating || Diagnostics.paymentScanRunning) {
            saveResult = "当前记账、测试或通知扫描尚未完成，请稍后再重置。"
            return
        }
        resetting = true
        viewModelScope.launch {
            try {
                // Prevent queued panels from showing rows while their financial records are cleared.
                try { PaymentOverlay.dismiss() } catch (_: RuntimeException) { /* Retry after commit. */ }
                val reminders = database.resetLedgerAndWalletData()
                reviewTarget = null
                draft = null
                refundDraftId = null
                duplicateWarning = null
                lastSimulation = null
                saveError = null
                Diagnostics.paymentScanReport = null
                Diagnostics.scanStatus = null
                Diagnostics.overlayStatus = null
                Diagnostics.checkoutStatus = null
                var reminderCleanupFailed = false
                try { PaymentOverlay.dismiss() } catch (_: RuntimeException) { reminderCleanupFailed = true }
                for (fingerprint in reminders) {
                    try { PaymentAlertNotification.dismiss(getApplication(), fingerprint) }
                    catch (_: RuntimeException) { reminderCleanupFailed = true }
                }
                // Resubscribe rather than overwrite a new legitimate event that arrives after commit.
                reviewInbox = null
                loadInbox()
                loadHistory()
                saveResult = if (reminderCleanupFailed) {
                    "历史账单和资产已重置；部分系统提醒未能收起，可手动清除。"
                } else {
                    "历史账单、资产账户和待确认记录已重置；分类、预算和识别设置已保留。"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                saveResult = "重置未完成，本次数据变更已回滚，请重试。"
            } finally {
                resetting = false
            }
        }
    }

    internal fun ignoreDraft() {
        val candidate = draft?.candidate ?: return
        resolveDraft {
            if (inbox.ignore(candidate.fingerprint)) "已忽略这笔待确认账单" else "这笔账单已处理"
        }
    }

    internal fun confirm(
        amountMinor: Long,
        category: String,
        merchant: String,
        note: String,
        type: String,
        channel: String,
        paidAtMillis: Long,
        walletAccountId: String?,
        walletAccountName: String?,
        categoryId: String?,
    ) {
        val active = draft ?: return
        val original = active.original
        val candidate = active.candidate
        // Imported bills are user-reviewed records and can correct date/channel like manual bills.
        val manual = active.isManualNew || original?.source in setOf("MANUAL", "IMPORTED")

        if (amountMinor <= 0) {
            saveError = "请输入大于零的金额。"
            return
        }
        if (type != "EXPENSE" && type != "INCOME") {
            saveError = "请选择支出或收入。"
            return
        }

        val entry = original?.copy(
            amountMinor = amountMinor,
            category = category,
            categoryId = categoryId,
            merchant = merchant.trim(),
            note = note.trim(),
            type = type,
            channel = if (manual) channel.trim() else original.channel,
            paidAtMillis = if (manual) paidAtMillis else original.paidAtMillis,
            walletAccountId = walletAccountId,
            walletAccountName = walletAccountName,
        ) ?: LedgerEntry(
            id = UUID.randomUUID().toString(),
            amountMinor = amountMinor,
            category = category,
            merchant = merchant.trim(),
            note = note.trim(),
            paidAtMillis = candidate?.paidAtMillis ?: paidAtMillis,
            categoryId = categoryId,
            source = when {
                candidate == null -> "MANUAL"
                candidate.simulated -> "SIMULATED"
                candidate.fromCheckoutScreen -> "CHECKOUT_SCREEN"
                else -> "NOTIFICATION"
            },
            type = type,
            eventKind = candidate?.eventKind ?: "PAYMENT",
            channel = candidate?.channel ?: channel.trim(),
            walletAccountId = walletAccountId,
            walletAccountName = walletAccountName,
        )

        saveEntry(active, entry)
    }

    private fun saveEntry(
        active: LedgerDraft,
        entry: LedgerEntry,
        acknowledgedDuplicateId: String? = null,
    ) {
        val candidate = active.candidate
        resolveDraft(attemptedEntry = entry) {
            when {
                active.original != null -> {
                    database.editLedgerEntry(entry, acknowledgedDuplicateId)
                    "账单修改已保存"
                }
                candidate == null -> {
                    val saved = database.addLedgerEntry(entry, acknowledgedDuplicateId)
                    ExpenseVoice.play(getApplication(), saved)
                    "账单已保存到本机"
                }
                else -> {
                    val saved = database.confirmPayment(candidate.fingerprint, entry, acknowledgedDuplicateId)
                    if (saved != null) ExpenseVoice.play(getApplication(), saved)
                    when {
                        saved == null -> "这笔账单已处理"
                        candidate.simulated -> "测试账单已保存到本机"
                        else -> "账单已保存到本机"
                    }
                }
            }
        }
    }

    internal fun deleteDraft() {
        val entry = draft?.original ?: return
        resolveDraft {
            database.deleteLedgerEntry(entry.id)
            "账单已删除"
        }
    }

    internal fun confirmWalletTransfer(fromId: String, toId: String, amount: Long, note: String, paidAt: Long) {
        val active = draft?.takeIf { it.isWalletTransfer } ?: return
        if (saving) return
        val id = active.original?.id ?: UUID.randomUUID().toString()
        resolveDraft {
            database.saveWalletTransfer(id, active.original != null, fromId, toId, amount, note, paidAt)
            if (active.original == null) "转账已记录" else "转账修改已保存"
        }
    }

    private fun resolveDraft(attemptedEntry: LedgerEntry? = null, action: suspend () -> String) {
        if (saving || resetting) return
        saving = true
        saveError = null
        viewModelScope.launch {
            try {
                saveResult = action()
                draft?.candidate?.let {
                    PaymentOverlay.dismiss(it.fingerprint)
                    PaymentAlertNotification.dismiss(getApplication(), it.fingerprint)
                }
                draft = null
                refundDraftId = null
                duplicateWarning = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (duplicate: PossibleDuplicateBillException) {
                if (attemptedEntry != null) {
                    duplicateWarning = DuplicateBillWarning(duplicate.existing, attemptedEntry)
                } else {
                    saveError = duplicate.message
                }
            } catch (error: LedgerWriteException) {
                saveError = error.message
            } catch (_: Exception) {
                saveError = "操作未完成。请重试，输入已保留。"
            } finally {
                saving = false
            }
        }
    }
}

private val moneyInput = Regex("^[0-9]{1,8}(?:\\.[0-9]{1,2})?$")

internal fun parseAmountMinor(input: String): Long? {
    val amount = input.trim()
    if (!moneyInput.matches(amount)) return null
    val yuan = amount.substringBefore('.').toLong()
    val minor = amount.substringAfter('.', "").padEnd(2, '0').toLong()
    return (yuan * 100 + minor).takeIf { it > 0 }
}

internal fun formatAmountMinor(amountMinor: Long): String =
    String.format(Locale.ROOT, "%d.%02d", amountMinor / 100, amountMinor % 100)
