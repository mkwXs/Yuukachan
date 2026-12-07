package com.smartledger.prototype

import android.os.Build
import android.os.Handler
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

private const val WECHAT = PaymentSources.WECHAT
private const val ALIPAY = PaymentSources.ALIPAY
private const val TRANSFER_RESULT = "com.tencent.mm.plugin.remittance.ui.RemittanceResultUI"
private const val TRANSFER_DETAIL = "com.tencent.mm.plugin.remittance.ui.RemittanceDetailUI"
private const val PACKET_DETAIL = "com.tencent.mm.plugin.luckymoney.ui.LuckyMoneyDetailUI"
private const val GENERIC = "android.widget.FrameLayout"
private val stampFormat = DateTimeFormatter.ofPattern("uuuu年M月d日 HH:mm:ss")
private val transferSent = LocalDateTime.now().minusMinutes(5)
private val transferSentStamp = transferSent.format(stampFormat)
private val transferReceivedStamp = transferSent.plusSeconds(20).format(stampFormat)

private val sentTransfer = listOf("支付成功", "待某人确认收款", "￥", "0.10", "完成")
private val receivedTransfer = listOf(
    "你已收款", "资金已存入零钱", "¥0.10", "转账时间", transferSentStamp, "收款时间", transferReceivedStamp,
)
private val pendingTransfer = listOf("待你收款", "¥0.01", "转账时间", transferSentStamp, "收款", "1天内未确认，将退还给对方。 退还")
private val pendingTransferNoButton = listOf("待你收款", "¥", "0.01", "转账时间", transferSentStamp)
private val creditedTransferMinimal = listOf("你已收款", "¥", "0.01")
private val creditedTransferWithBalance = listOf(
    "你已收款，资金已存入零钱", "¥", "0.01", "零钱余额", "转账时间", transferSentStamp,
)
private val sentPacket = listOf("某人的红包", "恭喜发财", "红包金额0.10元，等待对方领取", "未领取的红包，将于24小时后发起退款")
private val receivedPacket = listOf("某人的红包", "恭喜发财", "0.10", "元", "已存入零钱，可直接转账〉", "回复表情到聊天")
private val receivedPacketWithId = receivedPacket + "交易单号：92823710141"
private val packetNoAmount = receivedPacket.filterNot { it == "0.10" || it == "元" }
private fun claimedPacketList(amount: String = "0.10") = listOf("某人的红包", "1个红包共${amount}元", "15:22", "${amount}元")

private fun frame(packageName: String, window: Int, labels: List<String>): AccessibilityNodeInfo =
    AccessibilityNodeInfo(packageName, window, children = labels.mapIndexed { index, label ->
        if (index % 2 == 0) AccessibilityNodeInfo(packageName, window, text = label)
        else AccessibilityNodeInfo(packageName, window, contentDescription = label)
    })

private class ServiceFixture(enabled: Boolean = true, alerts: Boolean = false, sdk: Int = 35) : AutoCloseable {
    val service = CheckoutScreenService()
    val candidates get() = LedgerDatabase.offered.toList()

    init {
        Build.VERSION.SDK_INT = sdk
        checkoutEnabled.value = enabled
        alertsEnabled.value = alerts
        LedgerDatabase.reset()
        PaymentOverlay.reset()
        PaymentAlertNotification.shown.clear()
        service.onCreate()
        service.onServiceConnected()
    }

    fun show(
        labels: List<String>,
        type: String,
        packageName: String = WECHAT,
        window: Int = 20,
        eventWindow: Int = window,
        eventType: Int = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
        sensitive: Boolean = false,
    ) {
        service.foregroundRoot = frame(packageName, window, labels)
        sendEvent(type, packageName, eventWindow, eventType, sensitive)
        Handler.advanceBy(600)
    }

    fun sendEvent(
        type: String,
        packageName: String = WECHAT,
        windowId: Int = 20,
        eventType: Int = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
        sensitive: Boolean = false,
    ) {
        service.onAccessibilityEvent(AccessibilityEvent(eventType, packageName, type, windowId, isAccessibilityDataSensitive = sensitive))
    }

    fun activateWindow(packageName: String, labels: List<String>, windowId: Int = 20) {
        service.foregroundRoot = frame(packageName, windowId, labels)
        val event = AccessibilityEvent(AccessibilityEvent.TYPE_WINDOWS_CHANGED, null, null, windowId,
            windowChanges = AccessibilityEvent.WINDOWS_CHANGE_ACTIVE or AccessibilityEvent.WINDOWS_CHANGE_FOCUSED)
        service.onAccessibilityEvent(event)
        Handler.advanceBy(600)
    }

    fun expect(direction: String, kind: String, amount: Long = 10L) {
        if (direction == "INCOME" && kind == "TRANSFER") {
            check(candidates.isEmpty() && PaymentOverlay.delivered.isEmpty())
            val receipt = checkNotNull(PaymentOverlay.transferForms.single().receipt)
            check(receipt.direction == direction && receipt.eventKind == kind && receipt.amountMinor == amount) { receipt }
            return
        }
        val candidate = candidates.single()
        check(candidate.direction == direction && candidate.eventKind == kind && candidate.amountMinor == amount) { candidate }
        check(candidate.fromCheckoutScreen)
        check(displayedEditors().single() == candidate)
    }

    override fun close() {
        service.onDestroy()
        Handler.advanceBy(46_000)
    }
}

private fun scenario(name: String, test: () -> Unit) {
    try {
        test()
    } catch (e: Exception) {
        throw AssertionError(name, e)
    }
    println("PASS $name")
}

private fun displayedEditors(): List<PaymentCandidate> =
    PaymentOverlay.delivered + PaymentOverlay.pageEditors.map(PaymentOverlay.PageEditor::candidate)

private fun expectPageEditors(kind: String, amount: Long, count: Int = 1, direction: String = "") {
    val previews = PaymentOverlay.pageEditors.map(PaymentOverlay.PageEditor::candidate)
    check(previews.size == count && previews.all {
        it.eventKind == kind && it.amountMinor == amount && it.channel == "微信支付" && it.direction == direction
    }) { previews }
}

fun main() {
    scenario("Minimal transfer time and amount open one unsaved editor per visit") {
        ServiceFixture().use {
            val fields = listOf("0.01", "转账时间", transferSentStamp)
            it.show(fields, GENERIC, eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            it.show(fields, GENERIC)
            it.show(fields, GENERIC, eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            expectPageEditors("TRANSFER", 1L)
            val first = PaymentOverlay.pageEditors.single()
            it.show(listOf("微信", "聊天"), "com.tencent.mm.ui.LauncherUI")
            check(!first.canShow() && PaymentOverlay.activePageEditor == null)
            it.show(fields, GENERIC)
            expectPageEditors("TRANSFER", 1L, count = 2)
            check(it.candidates.isEmpty() && PaymentOverlay.delivered.isEmpty() && PaymentOverlay.transferForms.isEmpty())
        }
    }
    scenario("Minimal packet heading and amount open an editor without guessing the direction") {
        ServiceFixture().use {
            val fields = listOf("某人的红包", "0.01")
            it.show(fields, GENERIC, eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            it.show(fields, GENERIC, eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            expectPageEditors("RED_PACKET", 1L)
            check(it.candidates.isEmpty() && PaymentOverlay.delivered.isEmpty())
        }
    }
    scenario("An amount without WeChat transfer or packet fields does not open an editor") {
        ServiceFixture().use {
            it.show(listOf("¥0.01"), GENERIC, eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            check(PaymentOverlay.pageEditors.isEmpty() && it.candidates.isEmpty())
        }
    }
    scenario("A receipt with unreadable timestamps does not create a pending bill") {
        ServiceFixture().use {
            it.show(listOf("你已收款，资金已存入零钱", "¥0.10", "零钱余额", "账单详情"), GENERIC)
            check(it.candidates.isEmpty() && PaymentOverlay.delivered.isEmpty())
        }
    }
    scenario("WeChat standalone credited transfer opens a direct form and never enters pending") {
        ServiceFixture().use {
            it.show(receivedTransfer, TRANSFER_DETAIL)
            it.expect("INCOME", "TRANSFER")
        }
    }
    scenario("A waiting transfer without an accessible collect button opens the locked form") {
        ServiceFixture().use {
            it.show(pendingTransferNoButton, TRANSFER_DETAIL)
            val form = PaymentOverlay.transferForms.single()
            check(form.preview.amountMinor == 1L && form.receipt == null && form.canShow())
            check(it.candidates.isEmpty() && displayedEditors().isEmpty())
        }
    }
    scenario("The active amount and matching native event's transfer status and time combine into a locked preview") {
        ServiceFixture().use {
            it.service.foregroundRoot = frame(WECHAT, 20, listOf("返回", "¥", "0.01"))
            it.service.onAccessibilityEvent(AccessibilityEvent(
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, WECHAT, TRANSFER_DETAIL, 20,
                text = listOf("待你收款", "转账时间：$transferSentStamp"),
            ))
            Handler.advanceBy(600)
            val form = PaymentOverlay.transferForms.single()
            check(form.preview.amountMinor == 1L && form.receipt == null && it.candidates.isEmpty())
        }
    }
    scenario("Protected input cannot fill in a receipt from the event or the active root") {
        for (locked in listOf(true, false)) {
            ServiceFixture(alerts = true).use {
                it.service.keyguardManager.isKeyguardLocked = locked
                val amount = frame(WECHAT, 20, listOf("¥", "0.01"))
                val password = AccessibilityNodeInfo(WECHAT, 20, text = "••••", isPassword = true, isEditable = true)
                it.service.foregroundRoot = AccessibilityNodeInfo(WECHAT, 20, children = listOf(amount, password))
                it.service.onAccessibilityEvent(AccessibilityEvent(
                    AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, WECHAT, TRANSFER_DETAIL, 20,
                    text = listOf("待你收款", "转账时间：$transferSentStamp"),
                ))
                Handler.advanceBy(600)
                check(PaymentOverlay.transferForms.isEmpty() && displayedEditors().isEmpty())
                check(it.candidates.isEmpty() && PaymentAlertNotification.shown.isEmpty())
            }
        }
    }
    scenario("A credited transfer with only status and split amount opens its own income editor") {
        ServiceFixture().use {
            it.show(creditedTransferMinimal, TRANSFER_DETAIL)
            expectPageEditors("TRANSFER", 1L, direction = "INCOME")
            check(PaymentOverlay.transferForms.isEmpty() && it.candidates.isEmpty())
        }
    }
    scenario("A credited transfer with balance and sent-date fields needs no preceding waiting page") {
        ServiceFixture().use {
            it.show(creditedTransferWithBalance, TRANSFER_DETAIL)
            expectPageEditors("TRANSFER", 1L, direction = "INCOME")
            check(PaymentOverlay.transferForms.isEmpty() && it.candidates.isEmpty())
        }
    }
    scenario("Known WeChat password activity stays silent even if a receipt is underneath it") {
        ServiceFixture(alerts = true).use {
            it.show(pendingTransferNoButton, "com.tencent.mm.plugin.wallet_core.ui.WalletPwdUI")
            check(PaymentOverlay.transferForms.isEmpty() && displayedEditors().isEmpty())
            check(it.candidates.isEmpty() && PaymentAlertNotification.shown.isEmpty())
        }
    }
    scenario("Input method focus can use the single active native WeChat receipt window") {
        ServiceFixture().use {
            val keyboard = frame("com.example.keyboard", 99, emptyList())
            it.service.foregroundRoot = keyboard
            it.service.interactiveWindows = listOf(
                AccessibilityWindowInfo(99, AccessibilityWindowInfo.TYPE_INPUT_METHOD, true, true, keyboard),
                AccessibilityWindowInfo(20, AccessibilityWindowInfo.TYPE_APPLICATION, true, false, frame(WECHAT, 20, pendingTransferNoButton)),
            )
            it.sendEvent(TRANSFER_DETAIL)
            Handler.advanceBy(600)
            val form = PaymentOverlay.transferForms.single()
            check(form.preview.amountMinor == 1L && form.receipt == null && it.candidates.isEmpty())
        }
    }
    scenario("A temporarily missing active root can use a single focused WeChat window") {
        ServiceFixture().use {
            it.service.interactiveWindows = listOf(
                AccessibilityWindowInfo(20, AccessibilityWindowInfo.TYPE_APPLICATION, false, true, frame(WECHAT, 20, creditedTransferMinimal)),
            )
            it.sendEvent(TRANSFER_DETAIL)
            Handler.advanceBy(600)
            expectPageEditors("TRANSFER", 1L, direction = "INCOME")
            check(it.candidates.isEmpty())
        }
    }
    scenario("System or foreign application focus does not reveal the underlying WeChat receipt") {
        for ((type, packageName) in listOf(
            AccessibilityWindowInfo.TYPE_SYSTEM to "com.android.systemui",
            AccessibilityWindowInfo.TYPE_APPLICATION to "com.example.otherapp",
        )) {
            ServiceFixture(alerts = true).use {
                val foreign = frame(packageName, 99, emptyList())
                it.service.foregroundRoot = foreign
                it.service.interactiveWindows = listOf(
                    AccessibilityWindowInfo(99, type, true, true, foreign),
                    AccessibilityWindowInfo(20, AccessibilityWindowInfo.TYPE_APPLICATION, true, false, frame(WECHAT, 20, pendingTransferNoButton)),
                )
                it.sendEvent(TRANSFER_DETAIL)
                Handler.advanceBy(600)
                check(PaymentOverlay.transferForms.isEmpty() && displayedEditors().isEmpty())
                check(it.candidates.isEmpty() && PaymentAlertNotification.shown.isEmpty())
            }
        }
    }
    scenario("Ambiguous active application windows cannot open a hidden receipt") {
        ServiceFixture().use {
            it.service.interactiveWindows = listOf(
                AccessibilityWindowInfo(20, AccessibilityWindowInfo.TYPE_APPLICATION, true, false, frame(WECHAT, 20, pendingTransferNoButton)),
                AccessibilityWindowInfo(21, AccessibilityWindowInfo.TYPE_APPLICATION, false, true, frame(WECHAT, 21, pendingTransferNoButton)),
            )
            it.sendEvent(TRANSFER_DETAIL)
            Handler.advanceBy(600)
            check(PaymentOverlay.transferForms.isEmpty() && displayedEditors().isEmpty() && it.candidates.isEmpty())
        }
    }
    scenario("WeChat pending transfer opens one form and unlocks it on the same receipt") {
        ServiceFixture().use {
            it.show(pendingTransfer, GENERIC, eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            it.show(pendingTransfer, GENERIC, eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            val form = PaymentOverlay.transferForms.single()
            check(form.preview.amountMinor == 1L && form.receipt == null && form.canShow())
            check(it.candidates.isEmpty() && PaymentOverlay.delivered.isEmpty())

            val complete = receivedTransfer.map { label -> label.replace("0.10", "0.01") }
            it.show(complete, GENERIC, eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            it.expect("INCOME", "TRANSFER", amount = 1L)
            check(PaymentOverlay.transferForms.single() === form && PaymentOverlay.activeTransferForm === form)
            check(PaymentOverlay.transferUnlocks.single().first == form.fingerprint)
        }
    }
    scenario("Closing the waiting overlay still allows the matching credited page to open a form") {
        ServiceFixture().use {
            it.show(pendingTransfer, TRANSFER_DETAIL)
            val preview = PaymentOverlay.transferForms.single()
            PaymentOverlay.dismissDirectWeChatTransfer()
            val complete = receivedTransfer.map { label -> label.replace("0.10", "0.01") }
            it.show(complete, TRANSFER_DETAIL)
            val credited = PaymentOverlay.activeTransferForm ?: error("missing credited form")
            check(credited !== preview && credited.receipt?.amountMinor == 1L && credited.canShow())
            check(it.candidates.isEmpty() && PaymentOverlay.delivered.isEmpty())
        }
    }
    scenario("A different receipt does not unlock the open transfer form") {
        ServiceFixture().use {
            it.show(pendingTransfer, TRANSFER_DETAIL)
            val form = PaymentOverlay.transferForms.single()
            val distinct = receivedTransfer.map { label -> when (label) {
                "¥0.10" -> "¥0.01"
                transferSentStamp -> transferSent.minusMinutes(2).format(stampFormat)
                else -> label
            } }
            it.show(distinct, TRANSFER_DETAIL)
            check(form.receipt == null && PaymentOverlay.transferUnlocks.none { (id, _) -> id == form.fingerprint })
            check(it.candidates.isEmpty() && PaymentOverlay.delivered.isEmpty())
        }
    }
    scenario("A direct form cannot show after the active WeChat page changes") {
        ServiceFixture().use {
            it.show(pendingTransfer, TRANSFER_DETAIL)
            val reminder = PaymentOverlay.transferForms.single()
            it.service.foregroundRoot = frame(WECHAT, 20, listOf("微信", "聊天"))
            check(!reminder.canShow())
            it.show(listOf("微信", "聊天"), "com.tencent.mm.ui.LauncherUI")
            check(PaymentOverlay.activeTransferForm == null)
            check(it.candidates.isEmpty() && PaymentOverlay.delivered.isEmpty())
        }
    }
    scenario("Incomplete, cancelled, and wrong-direction transfer pages cannot open a direct form") {
        val incomplete = listOf("待你收款")
        val cancelled = pendingTransfer + "已退还"
        val wrongDirection = pendingTransfer.map { if (it == "待你收款") "待对方确认收款" else it }
        for (bad in listOf(incomplete, cancelled, wrongDirection)) {
            ServiceFixture().use {
                it.show(bad, GENERIC, eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
                check(it.candidates.isEmpty() && PaymentOverlay.delivered.isEmpty() && PaymentOverlay.transferForms.isEmpty())
            }
        }
    }
    scenario("WeChat sent transfer enters the inbox as an expense") {
        ServiceFixture().use {
            it.show(sentTransfer, TRANSFER_RESULT)
            it.expect("EXPENSE", "TRANSFER")
        }
    }
    scenario("WeChat claimed red packet enters the inbox as income only once") {
        ServiceFixture().use {
            it.show(receivedPacket, PACKET_DETAIL)
            it.show(receivedPacket, GENERIC, eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            it.expect("INCOME", "RED_PACKET")
        }
    }
    scenario("Reopening a confirmed red packet stays silent without creating a second bill") {
        ServiceFixture().use {
            it.show(receivedPacketWithId, PACKET_DETAIL)
            it.expect("INCOME", "RED_PACKET")
            val receipt = it.candidates.single()
            LedgerDatabase.confirm(receipt.fingerprint)
            LedgerDatabase.resolve(receipt.fingerprint)
            it.show(listOf("微信", "聊天"), "com.tencent.mm.ui.LauncherUI")
            check(receipt.fingerprint in PaymentOverlay.dismissed)
            it.show(receivedPacketWithId, PACKET_DETAIL)
            it.show(receivedPacketWithId, PACKET_DETAIL)
            it.show(receivedPacketWithId, GENERIC, eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            check(displayedEditors().single() == receipt && it.candidates.single() == receipt)
        }
    }
    scenario("A package-less active-window event can recognize a complete WeChat receipt") {
        ServiceFixture().use {
            it.activateWindow(WECHAT, receivedPacketWithId)
            it.expect("INCOME", "RED_PACKET")
        }
    }
    scenario("Complete window-event fields can open the waiting transfer form when the active root has no receipt fields") {
        ServiceFixture().use {
            it.service.foregroundRoot = frame(WECHAT, 20, listOf("返回"))
            it.service.onAccessibilityEvent(AccessibilityEvent(
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, WECHAT, TRANSFER_DETAIL, 20,
                text = listOf("待你收款", "¥0.01", "转账时间：$transferSentStamp", "收款"),
            ))
            Handler.advanceBy(600)
            check(PaymentOverlay.transferForms.single().preview.amountMinor == 1L)
            check(it.candidates.isEmpty())
        }
    }
    scenario("API 26 still reads verified pages without newer window-change accessors") {
        ServiceFixture(sdk = 26).use {
            it.activateWindow(WECHAT, receivedPacketWithId)
            it.show(receivedPacketWithId, PACKET_DETAIL)
            it.expect("INCOME", "RED_PACKET")
        }
    }
    scenario("Reopening an ignored red packet after leaving its page does not create another editor or bill") {
        ServiceFixture().use { fixture ->
            fixture.show(receivedPacketWithId, PACKET_DETAIL)
            fixture.expect("INCOME", "RED_PACKET")
            val receipt = fixture.candidates.single()
            LedgerDatabase.resolve(receipt.fingerprint)
            repeat(2) {
                // WeChat can reuse the same native window ID on both pages.
                fixture.show(listOf("微信", "聊天"), GENERIC, eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
                fixture.show(receivedPacketWithId, GENERIC, eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            }
            check(displayedEditors().single() == receipt && fixture.candidates.single() == receipt)
        }
    }
    scenario("Leaving WeChat via a foreground event rearms its transfer form even with the same window ID") {
        ServiceFixture().use {
            it.show(pendingTransfer, TRANSFER_DETAIL)
            val first = PaymentOverlay.transferForms.single()
            it.activateWindow("com.example.home", listOf("Home"))
            check(!first.canShow())
            it.activateWindow(WECHAT, pendingTransfer)
            check(PaymentOverlay.transferForms.size == 2)
            check(it.candidates.isEmpty() && PaymentOverlay.delivered.isEmpty())
        }
    }
    scenario("A focus event from Yuukachan's own overlay does not rearm the WeChat transfer form") {
        ServiceFixture().use {
            it.show(pendingTransfer, TRANSFER_DETAIL)
            val first = PaymentOverlay.transferForms.single()
            it.activateWindow(it.service.packageName, listOf("收款"))
            it.activateWindow(WECHAT, pendingTransfer)
            check(PaymentOverlay.transferForms.single() === first)
            check(it.candidates.isEmpty())
        }
    }
    scenario("A credited red packet missing the amount opens an unsaved income editor with blank amount") {
        ServiceFixture().use {
            it.show(packetNoAmount, PACKET_DETAIL)
            it.show(packetNoAmount, PACKET_DETAIL)
            expectPageEditors("RED_PACKET", 0L, direction = "INCOME")
            check(it.candidates.isEmpty() && PaymentOverlay.delivered.isEmpty())
            val editor = PaymentOverlay.pageEditors.single()
            it.service.foregroundRoot = frame(WECHAT, 20, listOf("微信", "聊天"))
            check(!editor.canShow())
        }
    }
    scenario("A late red packet amount fills the existing editor without another prompt") {
        ServiceFixture().use {
            it.show(packetNoAmount, PACKET_DETAIL)
            val editor = PaymentOverlay.pageEditors.single()
            check(editor.candidate.amountMinor == 0L)
            it.show(packetNoAmount + "领取金额：0.35元", PACKET_DETAIL)
            check(PaymentOverlay.pageEditors.single() === editor)
            check(editor.candidate.amountMinor == 35L && editor.candidate.direction == "INCOME")
            check(it.candidates.isEmpty())
        }
    }
    scenario("A proven waiting transfer with unreadable amount opens a locked blank preview") {
        ServiceFixture(alerts = true).use {
            val transferNoAmount = pendingTransfer - "¥0.01"
            it.show(transferNoAmount, TRANSFER_DETAIL)
            check(PaymentAlertNotification.shown.isEmpty() && displayedEditors().isEmpty())
            val form = PaymentOverlay.transferForms.single()
            check(form.preview.amountMinor == 0L && form.receipt == null && it.candidates.isEmpty())
        }
    }
    scenario("Unavailable editors do not post WeChat notifications") {
        ServiceFixture(alerts = true).use {
            PaymentOverlay.pageOverlayAvailable = false
            val fields = listOf("0.01", "转账时间", transferSentStamp)
            it.show(fields, GENERIC, eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            it.show(fields, GENERIC)
            check(PaymentAlertNotification.shown.isEmpty() && displayedEditors().isEmpty())
            check(PaymentOverlay.transferForms.isEmpty() && it.candidates.isEmpty())
        }
        ServiceFixture(enabled = false, alerts = true).use {
            it.show(receivedPacketWithId, PACKET_DETAIL)
            check(PaymentAlertNotification.shown.isEmpty() && displayedEditors().isEmpty() && it.candidates.isEmpty())
        }
        ServiceFixture(alerts = true).use {
            PaymentOverlay.pageOverlayAvailable = false
            it.show(receivedPacketWithId, PACKET_DETAIL)
            check(PaymentAlertNotification.shown.isEmpty() && displayedEditors().isEmpty())
            check(it.candidates.single().direction == "INCOME")
        }
    }
    scenario("An unreadable window does not create a candidate") {
        ServiceFixture().use {
            it.show(emptyList(), PACKET_DETAIL)
            Handler.advanceBy(1_500)
            check(it.candidates.isEmpty() && PaymentOverlay.delivered.isEmpty() && PaymentOverlay.transferForms.isEmpty())
            check(PaymentOverlay.pageEditors.isEmpty())
        }
    }
    scenario("An outgoing packet awaiting claim opens its original expense editor") {
        ServiceFixture().use {
            it.show(sentPacket, PACKET_DETAIL)
            it.expect("EXPENSE", "RED_PACKET")
        }
    }
    scenario("Outgoing red packet claim list reuses the pending receipt and prompts once") {
        ServiceFixture().use {
            it.show(sentPacket, PACKET_DETAIL)
            it.expect("EXPENSE", "RED_PACKET")
            val candidate = it.candidates.single()
            it.show(claimedPacketList(), PACKET_DETAIL, window = 21)
            it.show(claimedPacketList(), GENERIC, window = 21, eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            check(displayedEditors() == listOf(candidate, candidate) && it.candidates.single() == candidate)
        }
    }
    scenario("An incoming packet claim list offers an unsaved editor without an inferred direction") {
        ServiceFixture().use {
            it.show(receivedPacket, PACKET_DETAIL)
            it.expect("INCOME", "RED_PACKET")
            val candidate = it.candidates.single()
            it.show(claimedPacketList(), PACKET_DETAIL, window = 21)
            it.show(claimedPacketList(), GENERIC, window = 21, eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            check(PaymentOverlay.delivered.single() == candidate && it.candidates.single() == candidate)
            expectPageEditors("RED_PACKET", 10L)
        }
    }
    scenario("A historical claim list opens an editor with the amount and no selected direction") {
        ServiceFixture().use {
            it.show(claimedPacketList("0.01"), GENERIC, eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            check(it.candidates.isEmpty() && PaymentOverlay.delivered.isEmpty())
            expectPageEditors("RED_PACKET", 1L)
        }
    }
    scenario("A prior incoming notification does not set a claim list editor's direction or create a second bill") {
        ServiceFixture().use {
            val notification = PaymentCandidate(
                amountMinor = 1L, merchant = "", channel = "微信支付", paidAtMillis = System.currentTimeMillis(),
                fingerprint = "notification:packet", direction = "INCOME", eventKind = "RED_PACKET",
            )
            LedgerDatabase.offered.add(notification)
            WeChatPacketPrompts.remember(notification)
            it.show(claimedPacketList("0.01"), GENERIC, eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            check(it.candidates.single() == notification && PaymentOverlay.delivered.isEmpty())
            expectPageEditors("RED_PACKET", 1L)
        }
    }
    scenario("Opening the claim list does not reopen a resolved red packet") {
        ServiceFixture().use {
            it.show(receivedPacket, PACKET_DETAIL)
            LedgerDatabase.resolve(it.candidates.single().fingerprint)
            it.show(claimedPacketList(), PACKET_DETAIL, window = 21)
            check(displayedEditors().single() == it.candidates.single())
        }
    }
    scenario("Repeating a completed transfer frame opens only one direct form and no pending bill") {
        ServiceFixture().use {
            it.show(receivedTransfer, TRANSFER_DETAIL)
            it.expect("INCOME", "TRANSFER")
            it.show(receivedTransfer, GENERIC, eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            it.expect("INCOME", "TRANSFER")
        }
    }
    scenario("Previously confirmed transfer does not open a direct form or pending bill") {
        ServiceFixture().use {
            val receipt = checkNotNull(recognizeWeChatPaymentPage(WECHAT, receivedTransfer, System.currentTimeMillis(), "fixture"))
            LedgerDatabase.confirm(receipt.fingerprint)
            it.show(receivedTransfer, TRANSFER_DETAIL)
            check(it.candidates.isEmpty() && PaymentOverlay.delivered.isEmpty() && PaymentOverlay.transferForms.isEmpty())
        }
    }
    scenario("WeChat generic result class can carry a complete red packet receipt") {
        ServiceFixture().use {
            it.show(receivedPacket, GENERIC)
            it.expect("INCOME", "RED_PACKET")
        }
    }
    val genericMovements = listOf(
        Triple(receivedTransfer, "INCOME", "TRANSFER"),
        Triple(sentTransfer, "EXPENSE", "TRANSFER"),
        Triple(receivedPacket, "INCOME", "RED_PACKET"),
        Triple(sentPacket, "EXPENSE", "RED_PACKET"),
    )
    for ((labels, direction, kind) in genericMovements) {
        scenario("WeChat content-only generic receipt accepts $direction $kind without a prior state event") {
            ServiceFixture().use {
                it.show(labels.map { label -> label.replace("0.10", "0.01") }, GENERIC,
                    eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
                it.expect(direction, kind, amount = 1L)
            }
        }
    }
    scenario("Alipay outgoing and incoming result pages use the correct direction") {
        ServiceFixture().use {
            it.show(listOf("支付成功", "¥0.10", "付款方式：余额", "完成"), GENERIC, ALIPAY)
            it.expect("EXPENSE", "PAYMENT")
            it.show(listOf("收款成功", "¥0.10", "已转入余额", "完成"), GENERIC, ALIPAY, window = 21)
            check(it.candidates.map(PaymentCandidate::direction) == listOf("EXPENSE", "INCOME")) { it.candidates }
        }
    }
    scenario("A mismatched event window requires a complete active-window receipt") {
        ServiceFixture().use {
            it.show(receivedPacket.dropLast(1), PACKET_DETAIL, eventWindow = 21)
            check(it.candidates.isEmpty())
        }
        ServiceFixture().use {
            it.show(receivedPacket, PACKET_DETAIL, eventWindow = 21)
            it.expect("INCOME", "RED_PACKET")
        }
    }
    scenario("A delayed receipt is recognized by a bounded reread") {
        ServiceFixture().use {
            it.service.foregroundRoot = frame(WECHAT, 20, receivedPacket.take(2))
            it.sendEvent(PACKET_DETAIL)
            Handler.advanceBy(60)
            check(it.candidates.isEmpty() && it.service.rootReads == 1)
            it.service.foregroundRoot = frame(WECHAT, 20, receivedPacket)
            Handler.advanceBy(160)
            it.expect("INCOME", "RED_PACKET")
        }
    }
    scenario("An unfamiliar activity offers a manual editor until a complete packet result appears") {
        ServiceFixture().use {
            it.show(receivedPacket.dropLast(1), "com.tencent.mm.ui.NewPaymentResultUI")
            check(it.candidates.isEmpty())
            expectPageEditors("RED_PACKET", 10L)
            val editor = PaymentOverlay.pageEditors.single()
            it.show(receivedPacket, "com.tencent.mm.ui.NewPaymentResultUI")
            val receipt = it.candidates.single()
            check(receipt.direction == "INCOME" && receipt.eventKind == "RED_PACKET" && receipt.amountMinor == 10L)
            check(PaymentOverlay.delivered.single() == receipt && !editor.canShow())
        }
    }
    scenario("Sensitive and foreign nodes cannot contribute amounts") {
        ServiceFixture().use {
            val hiddenMoney = AccessibilityNodeInfo(WECHAT, 20, text = "¥99.99", isAccessibilityDataSensitive = true)
            val foreignMoney = AccessibilityNodeInfo(ALIPAY, 20, text = "¥88.88")
            it.service.foregroundRoot = AccessibilityNodeInfo(WECHAT, 20, children = listOf(
                hiddenMoney, foreignMoney, frame(WECHAT, 20, receivedPacket),
            ))
            it.sendEvent(PACKET_DETAIL)
            Handler.advanceBy(500)
            it.expect("INCOME", "RED_PACKET")
        }
    }
    scenario("A generic window with visible editable chat input does not yield a bill") {
        ServiceFixture().use {
            val input = AccessibilityNodeInfo(WECHAT, 20, text = "消息", isEditable = true)
            it.service.foregroundRoot = AccessibilityNodeInfo(WECHAT, 20, children = listOf(
                frame(WECHAT, 20, receivedPacket), input,
            ))
            it.sendEvent(GENERIC)
            Handler.advanceBy(1_000)
            check(it.candidates.isEmpty())
        }
    }
    scenario("Chat windows do not read text or yield a bill") {
        ServiceFixture().use {
            it.show(receivedPacket, "com.tencent.mm.ui.LauncherUI")
            check(it.candidates.isEmpty())
            check(it.service.rootReads == 0)
        }
    }
    scenario("Foreign, sensitive, and disabled events cannot offer a bill") {
        ServiceFixture().use {
            it.show(receivedPacket, PACKET_DETAIL, packageName = "com.example.foreign")
            it.show(receivedPacket, PACKET_DETAIL, sensitive = true)
            check(it.candidates.isEmpty())
            check(it.service.rootReads == 0)
        }
        ServiceFixture(enabled = false).use {
            it.show(receivedPacket, PACKET_DETAIL)
            check(it.candidates.isEmpty())
            check(it.service.rootReads == 0)
        }
    }
}
