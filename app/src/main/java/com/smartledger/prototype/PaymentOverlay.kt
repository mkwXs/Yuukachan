package com.smartledger.prototype

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import androidx.core.widget.doAfterTextChanged
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.roundToInt

internal enum class PaymentPromptOrigin { NOTIFICATION, CHECKOUT_SCREEN, PREVIEW }

object PaymentOverlay {
    const val EXTRA_PAYMENT_FINGERPRINT = "payment_fingerprint"

    private const val WINDOW_TYPE = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    private const val DISPLAY_MILLIS = 45_000L
    private const val PROTECTED_PAGE_DISPLAY_MILLIS = 120_000L
    private const val EDITING_MILLIS = 90_000L
    private const val QUEUE_MILLIS = 120_000L
    private const val QUEUE_LIMIT = 5
    private const val OPEN_TRANSITION_MILLIS = 550L
    private const val ACCOUNT_PREFILL_MILLIS = 350L
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val graphite = LedgerVisual.graphite
    private val ink = LedgerVisual.ink
    private val muted = LedgerVisual.muted
    private val selectedSurface = LedgerVisual.warning
    private val paper = LedgerVisual.paper
    private val softSurface = LedgerVisual.panel
    private val outline = LedgerVisual.line
    private val selectionOutline = LedgerVisual.warningLine

    private data class ActivePrompt(
        val fingerprint: String,
        val origin: PaymentPromptOrigin,
        val context: Context,
        val manager: WindowManager,
        val view: View,
        val enrich: (PaymentCandidate) -> Unit,
        val onDismissed: () -> Unit,
        val params: WindowManager.LayoutParams,
        val screenOffReceiver: BroadcastReceiver,
        val timeout: Runnable,
        val initialDeadline: Long,
        val completeWeChatTransfer: ((PaymentCandidate) -> Boolean)?,
        val pageEditor: Boolean,
        var walletJob: Job? = null,
    )

    private data class PromptContent(
        val view: View,
        val walletPicker: WalletPicker,
        val enrich: (PaymentCandidate) -> Unit,
        val completeWeChatTransfer: ((PaymentCandidate) -> Boolean)?,
        val onShown: () -> Unit,
        val onDismissed: () -> Unit,
    )

    private data class Delivery(
        val context: Context,
        val candidate: PaymentCandidate,
        val origin: PaymentPromptOrigin,
        val expiresAt: Long,
        val canShow: () -> Boolean,
        val onUnavailable: () -> Unit,
    )

    private data class DirectWeChatTransfer(val receipt: PaymentCandidate?)

    private var active: ActivePrompt? = null
    private val waiting = ArrayDeque<Delivery>()
    private val queueWakeup = Runnable { drain() }
    private val afterOpenWakeup = Runnable { drain() }

    fun show(context: Context, candidate: PaymentCandidate) {
        val app = context.applicationContext
        runOnMain {
            if (showOnMain(app, candidate, PaymentPromptOrigin.PREVIEW)) {
                waiting.removeAll { it.candidate.fingerprint == candidate.fingerprint }
                scheduleQueueWakeup()
            }
        }
    }

    internal fun deliver(
        context: Context,
        candidate: PaymentCandidate,
        origin: PaymentPromptOrigin,
        canShow: () -> Boolean = { true },
        onUnavailable: () -> Unit,
    ) {
        val app = context.applicationContext
        runOnMain {
            expireQueuedDeliveries()
            val fingerprint = candidate.fingerprint
            waiting.removeAll { it.candidate.fingerprint == fingerprint && !it.canShow() }
            if (active?.fingerprint == fingerprint || waiting.any { it.candidate.fingerprint == fingerprint }) {
                return@runOnMain
            }
            if (waiting.size >= QUEUE_LIMIT) {
                Diagnostics.overlayStatus = "悬浮窗队列已满，新账单保留在待确认"
                if (candidate.isWeChatPacket() && candidate.direction == "INCOME") runCatching(onUnavailable)
                return@runOnMain
            }
            val expiresAt = SystemClock.elapsedRealtime() + QUEUE_MILLIS
            waiting.addLast(Delivery(app, candidate, origin, expiresAt, canShow, onUnavailable))
            if (active != null || Diagnostics.inForeground) {
                Diagnostics.overlayStatus = "新账单等待显示悬浮窗"
            }
            drain()
        }
    }

    @MainThread
    internal fun showWeChatPageEditor(
        context: Context,
        candidate: PaymentCandidate,
        canShow: () -> Boolean,
    ): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper() || Diagnostics.inForeground ||
            !candidate.isEditableWeChatPage()
        ) return false
        val current = active
        if (current != null) return current.pageEditor && current.fingerprint == candidate.fingerprint
        if (!canShow()) return false

        return showOnMain(
            context.applicationContext, candidate, PaymentPromptOrigin.CHECKOUT_SCREEN, pageEditor = true,
        )
    }

    @MainThread
    internal fun showDirectWeChatTransfer(
        context: Context,
        fingerprint: String,
        preview: PaymentCandidate,
        receipt: PaymentCandidate? = null,
        canShow: () -> Boolean,
    ): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper() || Diagnostics.inForeground) return false
        if (!preview.isDirectWeChatTransfer() ||
            receipt != null && !preview.matchesVerifiedWeChatReceipt(receipt)
        ) return false
        val showing = active
        if (showing != null) {
            val complete = showing.completeWeChatTransfer ?: return false
            if (showing.fingerprint != fingerprint) return false
            return receipt?.let(complete) ?: true
        }
        if (!canShow()) return false
        return showOnMain(
            context.applicationContext,
            preview.copy(fingerprint = fingerprint),
            PaymentPromptOrigin.CHECKOUT_SCREEN,
            direct = DirectWeChatTransfer(receipt),
        )
    }

    @MainThread
    internal fun completeDirectWeChatTransfer(fingerprint: String, receipt: PaymentCandidate): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) return false
        val current = active?.takeIf { it.fingerprint == fingerprint } ?: return false
        return current.completeWeChatTransfer?.invoke(receipt) ?: false
    }

    internal fun dismissDirectWeChatTransfer() {
        runOnMain {
            active?.takeIf { it.completeWeChatTransfer != null }?.let { dismissOnMain(it.fingerprint) }
        }
    }

    private fun PaymentCandidate.isDirectWeChatTransfer() =
        channel == "微信支付" && direction == "INCOME" && eventKind == "TRANSFER" && !simulated && amountMinor >= 0L

    private fun PaymentCandidate.isVerifiedWeChatTransfer() =
        isDirectWeChatTransfer() && amountMinor > 0L && fromCheckoutScreen &&
            paidAtMillis > 0L && fingerprint.isNotBlank()

    private fun PaymentCandidate.matchesVerifiedWeChatReceipt(receipt: PaymentCandidate) =
        receipt.isVerifiedWeChatTransfer() && (amountMinor == 0L || receipt.amountMinor == amountMinor)

    internal fun enrichCheckout(candidate: PaymentCandidate) {
        if (!candidate.fromCheckoutScreen) return
        runOnMain {
            val fingerprint = candidate.fingerprint
            active?.takeIf { it.fingerprint == fingerprint }?.enrich?.invoke(candidate)
            val index = waiting.indexOfFirst { it.candidate.fingerprint == fingerprint }
            if (index >= 0) {
                val delivery = waiting[index]
                waiting[index] = delivery.copy(candidate = delivery.candidate.withCheckoutDetails(candidate))
            }
        }
    }

    fun onHostForeground() {
        runOnMain {
            handler.removeCallbacks(afterOpenWakeup)
            dismissOnMain(null, "已返回应用，悬浮窗已收起", drainQueue = false)
        }
    }

    fun onHostBackground() {
        runOnMain { drain() }
    }

    fun dismiss(fingerprint: String? = null) {
        runOnMain {
            if (fingerprint == null) {
                waiting.clear()
                handler.removeCallbacks(queueWakeup)
                handler.removeCallbacks(afterOpenWakeup)
            } else {
                waiting.removeAll { it.candidate.fingerprint == fingerprint }
            }
            dismissOnMain(fingerprint, drainQueue = false)
            if (fingerprint != null) drain()
        }
    }

    internal fun dismissOrigin(origin: PaymentPromptOrigin) {
        runOnMain {
            waiting.removeAll { it.origin == origin }
            if (active?.origin == origin) dismissOnMain(null, drainQueue = false)
            drain()
        }
    }

    private fun drain() {
        expireQueuedDeliveries()
        while (active == null && !Diagnostics.inForeground) {
            val delivery = waiting.removeFirstOrNull() ?: break
            if (!delivery.canShow()) continue
            if (showOnMain(delivery.context, delivery.candidate, delivery.origin)) break
            notifyUnavailable(delivery)
        }
        scheduleQueueWakeup()
    }

    private fun expireQueuedDeliveries() {
        val now = SystemClock.elapsedRealtime()
        while (waiting.firstOrNull()?.let { it.expiresAt <= now } == true) {
            val expired = waiting.removeFirst()
            Diagnostics.overlayStatus = "悬浮窗等待超时，账单保留在待确认"
            if (!Diagnostics.inForeground && expired.canShow()) notifyUnavailable(expired)
        }
    }

    private fun scheduleQueueWakeup() {
        handler.removeCallbacks(queueWakeup)
        val next = waiting.firstOrNull() ?: return
        handler.postDelayed(queueWakeup, (next.expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
    }

    private fun notifyUnavailable(delivery: Delivery) {
        try {
            delivery.onUnavailable()
        } catch (_: RuntimeException) {
            // A fallback notification must not interrupt the display queue.
        }
    }

    private fun showOnMain(
        app: Context,
        candidate: PaymentCandidate,
        origin: PaymentPromptOrigin,
        direct: DirectWeChatTransfer? = null,
        pageEditor: Boolean = false,
    ): Boolean {
        val unavailable = unavailableReason(app)
        if (unavailable != null) {
            Diagnostics.overlayStatus = unavailable
            return false
        }
        val current = active
        if (current != null) {
            if (current.fingerprint == candidate.fingerprint) return true
            Diagnostics.overlayStatus = "已有悬浮账单，新账单保留在待确认"
            return false
        }

        val windowContext = windowContext(app)
        val manager = windowContext?.getSystemService(WindowManager::class.java)
        if (windowContext == null || manager == null) {
            Diagnostics.overlayStatus = "系统当前无法显示悬浮窗"
            return false
        }
        val content = try {
            createPrompt(windowContext, app, manager, candidate, direct, pageEditor)
        } catch (_: RuntimeException) {
            Diagnostics.overlayStatus = when {
                pageEditor -> "无法创建微信记账窗口"
                direct != null -> "无法创建微信转账记账窗口"
                else -> "无法创建悬浮窗，账单保留在待确认"
            }
            return false
        }
        val card = content.view
        if (content.walletPicker.waitingForSuggestedAccount) card.visibility = View.INVISIBLE
        val widthDp = (windowContext.resources.configuration.screenWidthDp - 12).coerceIn(180, 460)
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            (if (candidate.simulated) 0 else WindowManager.LayoutParams.FLAG_SECURE)
        val params = WindowManager.LayoutParams(
            windowContext.dp(widthDp), WRAP_CONTENT, WINDOW_TYPE, flags, PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = windowContext.dp(4)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            setTitle(app.getString(R.string.app_name))
        }

        val screenOffReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) {
                    dismissOnMain(candidate.fingerprint, "屏幕关闭，悬浮窗已收起")
                }
            }
        }
        try {
            ContextCompat.registerReceiver(
                app,
                screenOffReceiver,
                IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        } catch (_: RuntimeException) {
            Diagnostics.overlayStatus = "系统当前无法显示悬浮窗"
            return false
        }
        try {
            manager.addView(card, params)
        } catch (_: RuntimeException) {
            unregister(app, screenOffReceiver)
            Diagnostics.overlayStatus = "系统未接受悬浮窗"
            return false
        }

        // Keep the same window attached while Android suppresses third-party overlays.
        // The window manager can reveal it when the protected page is no longer visible.
        val stayOnProtectedPage = origin == PaymentPromptOrigin.CHECKOUT_SCREEN ||
            (!candidate.simulated && candidate.channel == "支付宝")
        val duration = if (stayOnProtectedPage) {
            PROTECTED_PAGE_DISPLAY_MILLIS
        } else {
            DISPLAY_MILLIS
        }
        val timeout = Runnable { dismissOnMain(candidate.fingerprint, "悬浮窗已超时收起") }
        val prompt = ActivePrompt(
            candidate.fingerprint, origin, app, manager, card, content.enrich, content.onDismissed,
            params, screenOffReceiver, timeout, SystemClock.elapsedRealtime() + duration,
            content.completeWeChatTransfer, pageEditor,
        )
        active = prompt
        val changed = unavailableReason(app)
        if (changed == null) {
            Diagnostics.overlayStatus = "已提交悬浮窗"
            handler.postDelayed(timeout, duration)
            content.onShown()
            if (card.visibility == View.INVISIBLE) {
                handler.postDelayed({ if (active === prompt) card.visibility = View.VISIBLE }, ACCOUNT_PREFILL_MILLIS)
            }
            prompt.walletJob = scope.launch {
                try {
                    LedgerDatabase.get(app).walletDao().observeAccounts().collect { accounts ->
                        if (active === prompt) {
                            content.walletPicker.updateAccounts(accounts)
                            card.visibility = View.VISIBLE
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (active === prompt) {
                        content.walletPicker.accountLoadFailed()
                        card.visibility = View.VISIBLE
                    }
                }
            }
            return true
        }
        dismissOnMain(candidate.fingerprint, changed, drainQueue = false)
        return false
    }

    private fun windowContext(app: Context): Context? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return app
        val display = app.getSystemService(DisplayManager::class.java)
            ?.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
        return try {
            app.createDisplayContext(display).createWindowContext(WINDOW_TYPE, null)
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun createPrompt(
        context: Context,
        app: Context,
        manager: WindowManager,
        candidate: PaymentCandidate,
        direct: DirectWeChatTransfer?,
        pageEditor: Boolean,
    ): PromptContent {
        val fingerprint = candidate.fingerprint
        val inboxBacked = direct == null && !pageEditor
        val source = when {
            candidate.simulated -> "SIMULATED"
            direct != null || candidate.fromCheckoutScreen -> "CHECKOUT_SCREEN"
            else -> "NOTIFICATION"
        }
        var directReceipt = direct?.receipt
        var checkoutDetails = directReceipt ?: candidate
        val walletPicker = WalletPicker(
            context,
            if (pageEditor && candidate.direction.isEmpty()) checkoutDetails.copy(fundingHint = "") else checkoutDetails,
        )
        var amountEdited = false
        var fillingAmount = false
        var direction = candidate.direction.takeIf { it == "EXPENSE" || it == "INCOME" }
        var categoryCatalog: List<LedgerCategory>? = null
        var categoryLoadFailed = false
        var categoryJob: Job? = null
        var formSaving = false
        val categorySelections = mutableMapOf<String, String>()
        val expandedCategoryGroups = mutableMapOf<String, String>()
        val categoryButtons = mutableListOf<Button>()
        val categoryStatus = label(context, "", 12f, muted)
        val categoryTitle = label(context, "分类", 12f, muted, bold = true).apply {
            setSingleLine(true)
            maxWidth = context.dp(92)
            ellipsize = TextUtils.TruncateAt.END
        }
        val categorySearchButton = button(context, "搜索分类")
        val categorySearch = EditText(context).apply {
            visibility = View.GONE
            hint = "输入分类名称"
            textSize = 14f
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_DONE
            setSingleLine(true)
            filters = arrayOf(InputFilter.LengthFilter(CATEGORY_NAME_MAX_LENGTH))
            filterTouchesWhenObscured = true
            setTextColor(ink)
            setHintTextColor(muted)
        }
        val categoryRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val categoryViewport = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(categoryRow, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        val categoriesView = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(categoryTitle, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                marginEnd = context.dp(7)
            })
            addView(categoryStatus, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(categoryViewport, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(categorySearchButton, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        val directionOptions = if (direct == null) {
            listOf("EXPENSE" to button(context, "支出"), "INCOME" to button(context, "收入"))
        } else {
            emptyList()
        }

        fun selectedCategory(forDirection: String, catalog: List<LedgerCategory>): LedgerCategory? =
            catalog.firstOrNull { it.type == forDirection && it.id == categorySelections[forDirection] }
                ?: chooseLedgerCategory(catalog, forDirection, candidate.merchant, candidate.eventKind)

        fun recordsRepayment() = direction?.let {
            isCreditRepayment(it, walletPicker.selectedAccount, candidate.simulated)
        } == true

        fun renderDirectionAndCategories() {
            directionOptions.forEach { (value, option) ->
                if (value == "INCOME") {
                    option.text = if (isCreditRepayment(value, walletPicker.selectedAccount, candidate.simulated)) "还款" else "收入"
                }
                styleChoice(option, value == direction)
            }
            categoryRow.removeAllViews()
            categoryButtons.clear()
            if (recordsRepayment()) {
                categoryTitle.text = "还款"
                categoryTitle.contentDescription = "还款"
                categorySearchButton.visibility = View.GONE
                categoryStatus.text = "恢复可用额度"
                categoryStatus.visibility = View.VISIBLE
                categoryViewport.visibility = View.GONE
                return
            }
            val activeDirection = direction
            val catalog = categoryCatalog
            val query = categorySearch.text.toString().categoryNameKey()
            val groups = groupLedgerCategories(catalog.orEmpty().filter { it.type == activeDirection }, query)
            val selected = if (activeDirection == null || catalog == null) null else selectedCategory(activeDirection, catalog)
            categoryTitle.text = selected?.name ?: "分类"
            categoryTitle.contentDescription = selected?.let { "已选分类，${it.name}" } ?: "分类"
            categorySearchButton.visibility = if (activeDirection != null && catalog != null) View.VISIBLE else View.GONE
            categoryStatus.text = when {
                activeDirection == null -> "请先选择收支"
                categoryLoadFailed -> "无法读取，请在应用内处理"
                catalog == null -> "正在加载…"
                groups.isEmpty() -> if (query.isEmpty()) "请在应用内添加" else "没有匹配分类"
                else -> ""
            }
            categoryStatus.visibility = if (groups.isEmpty()) View.VISIBLE else View.GONE
            categoryViewport.visibility = if (groups.isEmpty()) View.GONE else View.VISIBLE
            if (activeDirection == null || catalog == null) return
            fun addCategoryOption(title: String, iconId: String, checked: Boolean, onClick: () -> Unit) {
                val option = button(context, title, selected = checked).apply {
                    textSize = 12f
                    setSingleLine(true)
                    includeFontPadding = false
                    maxWidth = context.dp(122)
                    ellipsize = TextUtils.TruncateAt.END
                    compoundDrawablePadding = context.dp(3)
                    setPadding(context.dp(5), 0, context.dp(5), 0)
                    categoryIconDrawable(context, iconId, ink)?.let { icon ->
                        icon.setBounds(0, 0, context.dp(15), context.dp(15))
                        setCompoundDrawablesRelative(icon, null, null, null)
                    }
                    isEnabled = !formSaving
                    setOnClickListener { onClick() }
                }
                categoryButtons.add(option)
                categoryRow.addView(option, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    marginEnd = context.dp(4)
                })
            }
            fun addMember(item: LedgerCategory) {
                addCategoryOption(item.name, item.icon, item.id == selected?.id) {
                    categorySelections[activeDirection] = item.id
                    expandedCategoryGroups.remove(activeDirection)
                    renderDirectionAndCategories()
                    categoryViewport.scrollTo(0, 0)
                }
            }
            val activeGroup = groups.firstOrNull { it.group.id == expandedCategoryGroups[activeDirection] }
            when {
                query.isNotEmpty() -> groups.forEach { section -> section.categories.forEach(::addMember) }
                activeGroup != null -> {
                    addCategoryOption("‹ 大类", activeGroup.group.icon, false) {
                        expandedCategoryGroups.remove(activeDirection)
                        renderDirectionAndCategories()
                        categoryViewport.scrollTo(0, 0)
                    }
                    activeGroup.categories.forEach(::addMember)
                }
                else -> groups.sortedBy { it.group.id != selected?.groupId() }.forEach { section ->
                    val group = section.group
                    addCategoryOption("${group.name} ›", group.icon, group.id == selected?.groupId()) {
                        expandedCategoryGroups[activeDirection] = group.id
                        renderDirectionAndCategories()
                        categoryViewport.scrollTo(0, 0)
                    }
                }
            }
        }

        val amountDisplay = label(context, "", 28f, LedgerVisual.onGraphite, bold = true).apply {
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val amountButton = button(context, "").apply {
            setTextColor(LedgerVisual.onGraphite)
            background = roundedRipple(context, LedgerVisual.panel, 10, outline)
        }
        val amount = EditText(context).apply {
            visibility = View.GONE
            hint = "金额（元）"
            contentDescription = "金额（元）"
            textSize = 18f
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            imeOptions = EditorInfo.IME_ACTION_DONE
            setSingleLine(true)
            filters = arrayOf(InputFilter.LengthFilter(12))
            filterTouchesWhenObscured = true
            setTextColor(LedgerVisual.onGraphite)
            setHintTextColor(muted)
            backgroundTintList = ColorStateList.valueOf(outline)
            if (checkoutDetails.amountMinor > 0) setText(formatAmountMinor(checkoutDetails.amountMinor))
        }
        val note = EditText(context).apply {
            visibility = View.GONE
            hint = "备注（选填）"
            textSize = 15f
            maxLines = 2
            filters = arrayOf(InputFilter.LengthFilter(200))
            filterTouchesWhenObscured = true
            setTextColor(ink)
            setHintTextColor(muted)
        }
        val error = label(context, "", 13f, Color.rgb(180, 35, 56)).apply { visibility = View.GONE }
        val noteButton = button(context, "添加备注")
        var editingField: EditText? = null

        fun updateAmountDisplay() {
            val value = parseAmountMinor(amount.text.toString())
            amountDisplay.text = value?.let { "¥${formatAmountMinor(it)}" } ?: "金额待填"
            amountButton.text = when {
                editingField === amount -> "完成金额编辑"
                value == null -> "填写金额"
                else -> "修改金额"
            }
        }

        fun closeEditor() {
            val field = editingField ?: return
            stopFieldInput(fingerprint, field)
            if (field === amount) amount.visibility = View.GONE
            if (field === categorySearch) {
                categorySearch.visibility = View.GONE
                categorySearch.setText("")
                categorySearchButton.text = "搜索分类"
            }
            editingField = null
            if (note.visibility == View.VISIBLE) noteButton.text = "编辑备注"
            updateAmountDisplay()
        }

        fun openEditor(field: EditText) {
            if (editingField === field) return
            closeEditor()
            if (startFieldInput(fingerprint, field)) {
                editingField = field
                if (field === note) noteButton.text = "收起键盘"
                if (field === amount) updateAmountDisplay()
                field.setSelection(field.text.length)
                field.post { if (field.isShown) field.requestRectangleOnScreen(Rect(0, 0, field.width, field.height)) }
            } else {
                error.text = "暂时无法打开键盘，可在应用内完成编辑。"
                error.visibility = View.VISIBLE
            }
        }

        updateAmountDisplay()
        amount.doAfterTextChanged {
            if (editingField === amount && !fillingAmount) amountEdited = true
            updateAmountDisplay()
        }
        amountButton.setOnClickListener {
            if (editingField === amount) closeEditor() else openEditor(amount)
        }
        amount.setOnEditorActionListener { _, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_DONE) {
                false
            } else {
                closeEditor()
                true
            }
        }
        noteButton.setOnClickListener {
            if (editingField === note) closeEditor() else openEditor(note)
        }
        categorySearchButton.setOnClickListener {
            if (editingField === categorySearch) {
                closeEditor()
            } else {
                categorySearch.visibility = View.VISIBLE
                openEditor(categorySearch)
                if (editingField === categorySearch) categorySearchButton.text = "完成"
                else categorySearch.visibility = View.GONE
            }
        }
        categorySearch.doAfterTextChanged {
            renderDirectionAndCategories()
            categoryViewport.scrollTo(0, 0)
        }
        categorySearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_DONE) false else {
                closeEditor()
                true
            }
        }
        walletPicker.onAccountChanged = {
            if (recordsRepayment() && editingField === categorySearch) closeEditor()
            renderDirectionAndCategories()
        }
        directionOptions.forEach { (value, option) ->
            option.setOnClickListener {
                if (direction == value) return@setOnClickListener
                direction = value
                walletPicker.updateFunding(checkoutDetails.takeIf { it.direction == value }
                    ?: checkoutDetails.copy(direction = "UNKNOWN", fundingHint = ""))
                error.visibility = View.GONE
                categoryViewport.scrollTo(0, 0)
                renderDirectionAndCategories()
            }
        }
        renderDirectionAndCategories()
        val cancel = button(context, "取消").apply {
            setOnClickListener { dismissOnMain(fingerprint) }
        }
        val open = button(context, "打开应用").apply {
            setOnClickListener {
                val blocked = unavailableReason(app)
                if (blocked != null) {
                    dismissOnMain(fingerprint, blocked)
                    return@setOnClickListener
                }
                val intent = Intent(app, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(EXTRA_PAYMENT_FINGERPRINT, fingerprint)
                try {
                    app.startActivity(intent)
                    dismissOnMain(fingerprint, "已从悬浮窗打开应用", drainQueue = false)
                    handler.removeCallbacks(afterOpenWakeup)
                    handler.postDelayed(afterOpenWakeup, OPEN_TRANSITION_MILLIS)
                } catch (_: RuntimeException) {
                    error.text = "请从桌面打开 ${app.getString(R.string.app_name)} 查看待确认账单。"
                    error.visibility = View.VISIBLE
                }
            }
        }
        val confirm = prominentButton(context, "确认保存")
        val kindCaption = paymentKindLabel(candidate.eventKind)
        val initialKindLabel = when {
            direct != null -> when {
                directReceipt == null -> "待收款"
                directReceipt?.reviewRequired == true -> "已收款 · 时间待核对"
                else -> "已收款"
            }
            pageEditor -> "待核对"
            candidate.reviewRequired -> "$kindCaption · 需核对"
            else -> kindCaption
        }
        val kindLabel = label(context, initialKindLabel, 12f, ink, bold = true).apply {
            setPadding(context.dp(6), context.dp(3), context.dp(6), context.dp(3))
            background = shape(context, softSurface, 8)
        }
        val awaitingWeChatReceipt = label(context, "请先在微信点「收款」", 12f, muted).apply {
            visibility = if (direct != null && directReceipt == null) View.VISIBLE else View.GONE
        }
        val formBody = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val title = when {
                direct != null -> "微信转账记账"
                pageEditor -> "微信记账"
                candidate.simulated -> "测试账单"
                else -> "确认账单"
            }
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(graphite, softSurface),
                ).apply {
                    cornerRadius = context.dp(10).toFloat()
                    setStroke(context.dp(1), outline)
                }
                setPadding(context.dp(6), context.dp(2), context.dp(7), context.dp(2))
                addView(ImageView(context).apply {
                    setImageResource(R.drawable.yuuka_abacus)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    isFocusable = false
                    isClickable = false
                }, LinearLayout.LayoutParams(context.dp(48), context.dp(42)).apply {
                    marginEnd = context.dp(6)
                })
                addView(label(context, title, 17f, ink, bold = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(kindLabel)
            }, context.fullRow(0))
            val details = listOf(candidate.channel, candidate.merchant).filter(String::isNotBlank).joinToString(" · ")
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = shape(context, graphite, 10)
                setPadding(context.dp(10), context.dp(4), context.dp(6), context.dp(6))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(amountDisplay, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    addView(amountButton, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                }, context.fullRow(0))
                addView(amount, context.fullRow(2))
                if (details.isNotEmpty()) addView(
                    label(context, details, 12f, LedgerVisual.onGraphite).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    context.fullRow(1),
                )
            }, context.fullRow(6))
            if (direct != null) addView(awaitingWeChatReceipt, context.fullRow(5))
            addView(walletPicker.view, context.fullRow(7))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                directionOptions.forEach { (_, option) -> addView(option, context.actionSlot()) }
                addView(noteButton, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.3f))
            }, context.fullRow(5))
            addView(categoriesView, context.fullRow(4))
            addView(categorySearch, context.fullRow(2))
            addView(note, context.fullRow(2))
            addView(error, context.fullRow(3))
        }
        val formPanel = receiptPanel(context, formBody) {
            addView(cancel, context.actionSlot())
            if (inboxBacked) addView(open, context.actionSlot(1.1f))
            addView(confirm, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.45f))
        }

        val existingSummary = label(context, "", 14f, ink, bold = true)
        val duplicateError = label(context, "", 12f, Color.rgb(180, 35, 56)).apply { visibility = View.GONE }
        val ignoreDuplicate = button(context, if (inboxBacked) "忽略" else "关闭").apply { minHeight = context.dp(48) }
        val keepDuplicate = prominentButton(context, "继续记录")
        val duplicateBody = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(context, LedgerVisual.warning, 10).apply {
                setStroke(context.dp(1), LedgerVisual.warningLine)
            }
            setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
            addView(label(context, "疑似重复账单", 17f, ink, bold = true), context.fullRow(0))
            addView(existingSummary, context.fullRow(5))
            addView(duplicateError, context.fullRow(3))
        }
        val duplicatePanel = receiptPanel(context, duplicateBody) {
            addView(ignoreDuplicate, context.actionSlot())
            addView(keepDuplicate, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.25f))
        }.apply { visibility = View.GONE }

        val panel = ReceiptHeightLimit(context, manager, heightPercent = if (inboxBacked) 40 else 33).apply {
            background = shape(context, paper, 12).apply { setStroke(context.dp(1), outline) }
            addView(formPanel, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(duplicatePanel, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        var duplicate: LedgerEntry? = null
        var acknowledgedDuplicateId: String? = null
        var duplicateJob: Job? = null

        fun setFormSaving(saving: Boolean) {
            formSaving = saving
            val controls = listOf(confirm, cancel, open, noteButton, note, amountButton, amount, categorySearchButton, categorySearch) +
                categoryButtons + directionOptions.map { it.second }
            controls.forEach { it.isEnabled = !saving }
            walletPicker.allowSelection(!saving)
            val waitingForReceipt = direct != null && directReceipt == null
            if (waitingForReceipt) {
                amountButton.isEnabled = false
                noteButton.isEnabled = false
            }
            confirm.isEnabled = !saving && !waitingForReceipt
            confirm.alpha = if (waitingForReceipt) 0.55f else 1f
            confirm.text = when {
                saving -> "保存中…"
                waitingForReceipt -> "收款后保存"
                else -> "确认保存"
            }
        }
        if (direct != null) setFormSaving(false)

        fun showError(message: String) {
            error.text = message
            error.visibility = View.VISIBLE
            error.post {
                if (error.isShown) error.requestRectangleOnScreen(Rect(0, 0, error.width, error.height))
            }
        }

        fun showDuplicate(existing: LedgerEntry) {
            closeEditor()
            duplicate = existing
            error.visibility = View.GONE
            duplicateError.visibility = View.GONE
            existingSummary.text = "已入账：${possibleDuplicateSummary(existing)}"
            formPanel.visibility = View.GONE
            duplicatePanel.visibility = View.VISIBLE
            duplicatePanel.announceForAccessibility("疑似重复账单")
        }

        fun duplicateQuery() = SimilarBillQuery(
            amountMinor = parseAmountMinor(amount.text.toString()) ?: 0L,
            type = direction ?: "UNKNOWN",
            channel = checkoutDetails.channel,
            eventKind = checkoutDetails.eventKind,
            paidAtMillis = checkoutDetails.paidAtMillis,
            merchant = checkoutDetails.merchant,
            source = source,
        )

        fun checkDuplicate() {
            if (direct != null && directReceipt == null || pageEditor && direction == null) return
            val query = duplicateQuery()
            duplicateJob?.cancel()
            if (query.amountMinor <= 0 || acknowledgedDuplicateId != null || duplicate != null) return
            duplicateJob = scope.launch {
                val existing = try {
                    LedgerDatabase.get(app).findPossibleDuplicate(query)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    return@launch // Saving repeats the check inside the transaction.
                }
                if (existing != null && active?.view === panel && confirm.isEnabled && editingField == null &&
                    duplicate == null && acknowledgedDuplicateId == null && query == duplicateQuery()
                ) {
                    showDuplicate(existing)
                }
            }
        }

        fun finishReceipt(result: String) {
            try {
                PaymentAlertNotification.dismiss(app, directReceipt?.fingerprint ?: fingerprint)
            } catch (_: RuntimeException) {
                // Clearing the system notification is separate from the committed write.
            }
            if (active?.view === panel) dismissOnMain(fingerprint, result)
            Toast.makeText(app, result, Toast.LENGTH_SHORT).show()
        }

        keepDuplicate.setOnClickListener {
            if (active?.view !== panel) return@setOnClickListener
            acknowledgedDuplicateId = duplicate?.id
            duplicate = null
            duplicatePanel.visibility = View.GONE
            formPanel.visibility = View.VISIBLE
        }
        ignoreDuplicate.setOnClickListener {
            if (active?.view !== panel || duplicate == null) return@setOnClickListener
            if (!inboxBacked) {
                dismissOnMain(fingerprint)
                return@setOnClickListener
            }
            ignoreDuplicate.isEnabled = false
            keepDuplicate.isEnabled = false
            duplicateError.visibility = View.GONE
            scope.launch {
                val ignored = try {
                    LedgerDatabase.get(app).paymentInboxDao().ignore(fingerprint)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (active?.view === panel) {
                        duplicateError.text = "无法忽略，请重试。"
                        duplicateError.visibility = View.VISIBLE
                        ignoreDuplicate.isEnabled = true
                        keepDuplicate.isEnabled = true
                    }
                    return@launch
                }
                finishReceipt(if (ignored) "已忽略这笔待确认账单" else "这笔账单已处理")
            }
        }
        confirm.setOnClickListener {
            if (active?.view !== panel || !confirm.isEnabled) return@setOnClickListener
            val verifiedReceipt = directReceipt
            if (direct != null && verifiedReceipt == null) return@setOnClickListener
            val detailsForSave = verifiedReceipt ?: candidate
            val blocked = unavailableReason(app)
            if (blocked != null) {
                dismissOnMain(fingerprint, blocked)
                return@setOnClickListener
            }
            val chosenDirection = direction
            if (chosenDirection == null) {
                showError("请选择收入或支出。")
                return@setOnClickListener
            }
            val chosenAmount = parseAmountMinor(amount.text.toString())
            if (chosenAmount == null) {
                showError("请输入大于 0 的金额，最多两位小数。")
                openEditor(amount)
                return@setOnClickListener
            }
            if (walletPicker.waitingForSuggestedAccount) {
                showError("正在加载钱包账户，请稍候。")
                return@setOnClickListener
            }
            val repayment = recordsRepayment()
            val category = if (repayment) null else {
                val catalog = categoryCatalog
                if (catalog == null) {
                    showError(if (categoryLoadFailed) "无法加载分类，请打开应用处理。" else "正在加载分类，请稍候。")
                    return@setOnClickListener
                }
                selectedCategory(chosenDirection, catalog) ?: run {
                    showError("请先在应用内添加该收支方向的分类。")
                    return@setOnClickListener
                }
            }
            val selectedWallet = walletPicker.selectedAccount
            val entry = LedgerEntry(
                id = UUID.randomUUID().toString(),
                amountMinor = chosenAmount,
                category = category?.name ?: "还款",
                merchant = detailsForSave.merchant,
                note = note.text.toString().trim(),
                paidAtMillis = detailsForSave.paidAtMillis,
                source = source,
                channel = detailsForSave.channel,
                walletAccountId = selectedWallet?.id,
                walletAccountName = selectedWallet?.name,
                type = chosenDirection,
                eventKind = detailsForSave.eventKind,
                categoryId = category?.id,
            )
            val acknowledged = acknowledgedDuplicateId
            duplicateJob?.cancel()
            setFormSaving(true)
            error.visibility = View.GONE
            scope.launch {
                val saved = try {
                    val database = LedgerDatabase.get(app)
                    when {
                        verifiedReceipt != null -> database.saveConfirmedWeChatTransfer(verifiedReceipt, entry, acknowledged)
                        pageEditor -> database.saveConfirmedWeChatPage(detailsForSave, entry, acknowledged)
                        else -> database.confirmPayment(fingerprint, entry, acknowledged)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (match: PossibleDuplicateBillException) {
                    if (active?.view === panel) {
                        setFormSaving(false)
                        showDuplicate(match.existing)
                    }
                    return@launch
                } catch (failure: Exception) {
                    if (active?.view === panel) {
                        Diagnostics.overlayStatus = when {
                            pageEditor -> "微信账单保存失败"
                            inboxBacked -> "悬浮窗保存失败，账单仍可从待确认查看"
                            else -> "微信转账账单保存失败"
                        }
                        setFormSaving(false)
                        val retry = if (inboxBacked) "未能保存。请重试，或打开应用处理。" else "未能保存，请重试。"
                        showError((failure as? LedgerWriteException)?.message ?: retry)
                    }
                    return@launch
                }
                if (saved != null) ExpenseVoice.play(app, saved)
                finishReceipt(when {
                    saved == null -> "这笔账单已处理"
                    candidate.simulated -> "测试账单已保存"
                    else -> "账单已保存"
                })
            }
        }

        return PromptContent(
            view = panel,
            walletPicker = walletPicker,
            enrich = update@{ revision ->
                if ((!inboxBacked && !pageEditor) || !confirm.isEnabled) return@update
                val previous = checkoutDetails
                val merged = previous.withCheckoutDetails(revision)
                if (merged === previous) return@update
                checkoutDetails = merged
                if (merged.amountMinor != previous.amountMinor && !amountEdited) {
                    fillingAmount = true
                    try {
                        amount.setText(formatAmountMinor(merged.amountMinor))
                        if (editingField === amount) amount.setSelection(amount.length())
                    } finally {
                        fillingAmount = false
                    }
                    checkDuplicate()
                }
                if (merged.fundingHint != previous.fundingHint || merged.amountMinor != previous.amountMinor) {
                    walletPicker.updateFunding(merged.takeIf { it.direction == direction }
                        ?: merged.copy(direction = "UNKNOWN", fundingHint = ""))
                }
                kindLabel.text = kindCaption + if (merged.reviewRequired) " · 需核对" else ""
            },
            completeWeChatTransfer = direct?.let {
                complete@{ receipt ->
                    if (!candidate.matchesVerifiedWeChatReceipt(receipt)) return@complete false
                    val previous = directReceipt
                    if (previous != null) {
                        return@complete previous.fingerprint == receipt.fingerprint && previous.amountMinor == receipt.amountMinor
                    }
                    directReceipt = receipt
                    checkoutDetails = receipt
                    if (candidate.amountMinor == 0L) amount.setText(formatAmountMinor(receipt.amountMinor))
                    walletPicker.updateFunding(receipt)
                    kindLabel.text = if (receipt.reviewRequired) "已收款 · 时间待核对" else "已收款"
                    awaitingWeChatReceipt.visibility = View.GONE
                    setFormSaving(false)
                    checkDuplicate()
                    true
                }
            },
            onShown = {
                checkDuplicate()
                categoryJob = scope.launch {
                    try {
                        LedgerDatabase.get(app).categoryDao().observeAll().collect { categories ->
                            if (active?.view === panel) {
                                categoryCatalog = categories
                                renderDirectionAndCategories()
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        if (active?.view === panel) {
                            categoryLoadFailed = true
                            renderDirectionAndCategories()
                        }
                    }
                }
            },
            onDismissed = {
                categoryJob?.cancel()
                duplicateJob?.cancel()
            },
        )
    }

    private fun receiptPanel(
        context: Context,
        body: View,
        addActions: LinearLayout.() -> Unit,
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(7))
        addView(NestedScrollView(context).apply {
            addView(body, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addActions()
        }, context.fullRow(6))
    }

    private class ReceiptHeightLimit(
        context: Context,
        private val manager: WindowManager,
        private val heightPercent: Int,
    ) : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val cap = (displayHeight().toLong() * heightPercent / 100).toInt().coerceAtLeast(1)
            val available = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) cap
                else minOf(cap, View.MeasureSpec.getSize(heightMeasureSpec))
            super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.AT_MOST))
        }

        @Suppress("DEPRECATION")
        private fun displayHeight(): Int = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                manager.maximumWindowMetrics.bounds.height()
            } else {
                DisplayMetrics().also { manager.defaultDisplay.getRealMetrics(it) }.heightPixels
            }
        } catch (_: RuntimeException) {
            context.dp(context.resources.configuration.screenHeightDp)
        }
    }

    private fun PaymentCandidate.withCheckoutDetails(revision: PaymentCandidate): PaymentCandidate {
        if (!fromCheckoutScreen || fingerprint != revision.fingerprint || channel != revision.channel) return this
        if (amountMinor > 0L && revision.amountMinor > 0L && amountMinor != revision.amountMinor) return this
        if (fundingHint.isNotEmpty() && revision.fundingHint.isNotEmpty() && fundingHint != revision.fundingHint) {
            return this
        }
        val fillAmount = amountMinor == 0L && revision.amountMinor > 0L
        val fillFunding = fundingHint.isEmpty() && revision.fundingHint.isNotEmpty()
        if (!fillAmount && !fillFunding) return this
        return copy(
            amountMinor = if (fillAmount) revision.amountMinor else amountMinor,
            fundingHint = if (fillFunding) revision.fundingHint else fundingHint,
            reviewRequired = if (fillAmount) revision.reviewRequired else reviewRequired,
        )
    }

    private class WalletPicker(private val context: Context, private var candidate: PaymentCandidate) {
        private var accounts = emptyList<WalletAccount>()
        private var selectedId: String? = null
        private var hasUserChoice = false
        private var hasLoadedAccounts = false
        private var loadFailed = false
        private var selectionRemoved = false
        private var isExpanded = false
        private var selectionAllowed = true
        private var renderedAccountId: String? = null

        val selectedAccount: WalletAccount? get() = accounts.firstOrNull { it.id == selectedId }
        var onAccountChanged: (() -> Unit)? = null
        val waitingForSuggestedAccount: Boolean
            get() = candidate.walletSuggestionHint() != null && !hasLoadedAccounts && !hasUserChoice && !loadFailed

        private val summaryIcon = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        private val summaryName = singleLineLabel("", 13f, ink, bold = true)
        private val summaryAmount = singleLineLabel("", 11f, muted).apply { maxWidth = context.dp(110) }
        private val summaryAction = singleLineLabel("", 12f, 0xFF167DB6.toInt(), bold = true)
        private val summary = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(46)
            setPadding(context.dp(8), context.dp(4), context.dp(9), context.dp(4))
            filterTouchesWhenObscured = true
            isFocusable = true
            accessibilityDelegate = AccountControlAccessibility()
            addView(FrameLayout(context).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                addView(summaryIcon, FrameLayout.LayoutParams(context.dp(17), context.dp(17), Gravity.CENTER))
            }, LinearLayout.LayoutParams(context.dp(30), context.dp(30)))
            addView(summaryName, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = context.dp(7) })
            addView(summaryAmount, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                marginStart = context.dp(5)
            })
            addView(summaryAction, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                marginStart = context.dp(6)
            })
        }
        private val choices = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        private val choicesViewport = AccountGridViewport(context).apply {
            addView(choices, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        private val stateLabel = label(context, "", 12f, muted)
        val view = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(summary, context.fullRow(0))
            addView(stateLabel, context.fullRow(4))
            addView(choicesViewport, context.fullRow(5))
        }

        init {
            summaryName.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            summaryAmount.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            summaryAction.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            summary.setOnClickListener {
                isExpanded = !isExpanded
                render()
                if (isExpanded) choicesViewport.post {
                    if (isExpanded && choicesViewport.isShown) {
                        choicesViewport.requestRectangleOnScreen(
                            Rect(0, 0, choicesViewport.width, minOf(choicesViewport.height, context.dp(96))),
                            false,
                        )
                    }
                }
            }
            render()
        }

        fun updateAccounts(newAccounts: List<WalletAccount>) {
            accounts = newAccounts
            if (!hasLoadedAccounts && !hasUserChoice) {
                selectedId = defaultWalletAccountId(candidate, accounts)
            }
            hasLoadedAccounts = true
            loadFailed = false
            if (selectedId != null && selectedAccount == null) {
                selectedId = null
                selectionRemoved = true
            }
            render()
        }

        fun updateFunding(revised: PaymentCandidate) {
            candidate = revised
            if (!hasUserChoice && hasLoadedAccounts) selectedId = defaultWalletAccountId(candidate, accounts)
            render()
        }

        fun accountLoadFailed() {
            loadFailed = true
            render()
        }

        fun allowSelection(allowed: Boolean) {
            selectionAllowed = allowed
            render()
        }

        private fun render() {
            val current = selectedAccount
            if (renderedAccountId != current?.id) {
                renderedAccountId = current?.id
                onAccountChanged?.invoke()
            }
            val currentName = current?.name ?: "不关联账户"
            val currentAmount = current?.let(::walletPickerBalance)
            val action = if (isExpanded) "收起" else "选账户"
            setBadge(summaryIcon, current)
            summaryName.text = currentName
            summaryAmount.text = currentAmount.orEmpty()
            summaryAmount.visibility = if (currentAmount != null) View.VISIBLE else View.GONE
            summaryAction.text = action
            summary.contentDescription = listOfNotNull("资金账户", currentName, currentAmount, action)
                .joinToString("，")
            summary.background = roundedRipple(
                context,
                if (isExpanded) selectedSurface else softSurface,
                6,
                if (isExpanded) selectionOutline else outline,
            )
            summary.isEnabled = selectionAllowed
            summary.alpha = if (selectionAllowed) 1f else .62f
            val message = when {
                selectionRemoved -> "所选账户已移除，可重新选择。"
                waitingForSuggestedAccount -> "正在匹配钱包账户…"
                !isExpanded && current != null && !hasUserChoice && candidate.fundingHint.isEmpty() -> "按支付渠道预填，请核对"
                !isExpanded -> candidate.walletSuggestionHint()?.let(::walletFundingCaption)
                    ?.takeIf { current == null }
                    ?.let { "$it · 请在钱包中核对对应账户" }
                loadFailed -> "无法加载钱包账户。"
                !hasLoadedAccounts -> "正在加载钱包账户…"
                accounts.isEmpty() -> "钱包中还没有账户。"
                else -> null
            }
            stateLabel.text = message.orEmpty()
            stateLabel.visibility = if (message == null) View.GONE else View.VISIBLE
            choices.removeAllViews()
            choicesViewport.visibility = if (isExpanded) View.VISIBLE else View.GONE
            if (!isExpanded) return

            val config = context.resources.configuration
            val columns = walletPickerColumns(config.screenWidthDp, config.fontScale)
            for (section in walletPickerSections(accounts, columns)) {
                section.label?.let { title ->
                    choices.addView(label(context, title, 12f, muted, bold = true).apply {
                        setPadding(context.dp(4), context.dp(3), 0, 0)
                    }, context.fullRow(5))
                }
                addRows(section.accounts, columns)
            }
        }

        private fun addRows(options: List<WalletAccount?>, columns: Int) {
            options.chunked(columns).forEach { group ->
                val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                group.forEach { account ->
                    row.addView(createTile(account), gridSlot())
                }
                repeat(columns - group.size) { row.addView(View(context), gridSlot()) }
                choices.addView(row, context.fullRow(4))
            }
        }

        private fun gridSlot() = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginEnd = context.dp(3)
        }

        private fun createTile(account: WalletAccount?): View {
            val name = account?.name ?: "不关联账户"
            val balance = account?.let(::walletPickerBalance)
            val selected = selectedId == account?.id
            return FrameLayout(context).apply {
                minimumHeight = context.dp(77)
                isSelected = selected
                isFocusable = true
                isEnabled = selectionAllowed
                alpha = if (selectionAllowed) 1f else .62f
                filterTouchesWhenObscured = true
                contentDescription = listOfNotNull(name, balance).joinToString("，")
                accessibilityDelegate = AccountControlAccessibility(radio = true)
                background = roundedRipple(
                    context,
                    if (selected) selectedSurface else paper,
                    6,
                    if (selected) selectionOutline else outline,
                )
                val fields = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    setPadding(context.dp(3), context.dp(6), context.dp(3), context.dp(6))
                    addView(FrameLayout(context).apply {
                        val icon = ImageView(context)
                        addView(icon, FrameLayout.LayoutParams(context.dp(20), context.dp(20), Gravity.CENTER))
                        setBadge(icon, account)
                    }, LinearLayout.LayoutParams(context.dp(36), context.dp(36)))
                    addView(singleLineLabel(account?.name ?: "不关联", 12f, ink, bold = selected).apply {
                        gravity = Gravity.CENTER
                    }, context.fullRow(3))
                    if (account != null) addView(singleLineLabel(walletPickerTileBalance(account), 10f, muted).apply {
                        gravity = Gravity.CENTER
                    }, context.fullRow(2))
                }
                addView(fields, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                if (selected) addView(label(context, "✓", 9f, LedgerVisual.accentInk, bold = true).apply {
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    background = shape(context, LedgerVisual.accent, 14)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, FrameLayout.LayoutParams(context.dp(15), context.dp(15), Gravity.TOP or Gravity.END).apply {
                    topMargin = context.dp(5)
                    marginEnd = context.dp(4)
                })
                setOnClickListener {
                    selectedId = account?.id
                    hasUserChoice = true
                    selectionRemoved = false
                    isExpanded = false
                    render()
                }
            }
        }

        private fun setBadge(icon: ImageView, account: WalletAccount?) {
            val appearance = walletAccountAppearance(account)
            (icon.parent as View).background = shape(context, appearance.backgroundArgb, 36)
            icon.setImageResource(appearance.iconRes)
            icon.imageTintList = ColorStateList.valueOf(appearance.foregroundArgb)
        }

        private fun singleLineLabel(value: String, size: Float, color: Int, bold: Boolean = false) =
            label(context, value, size, color, bold).apply {
                includeFontPadding = false
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
    }

    private class AccountGridViewport(context: Context) : NestedScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val height = context.resources.configuration.screenHeightDp
            val cap = context.dp((height / 3).coerceIn(112, 220))
            val available = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) cap
                else minOf(cap, View.MeasureSpec.getSize(heightMeasureSpec))
            super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.AT_MOST))
        }
    }

    private class AccountControlAccessibility(private val radio: Boolean = false) : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = if (radio) "android.widget.RadioButton" else "android.widget.Button"
            if (radio) {
                info.isCheckable = true
                info.isChecked = host.isSelected
            }
        }
    }

    private fun startFieldInput(fingerprint: String, field: EditText): Boolean {
        val prompt = active?.takeIf { it.fingerprint == fingerprint } ?: return false
        val fieldWasVisible = field.visibility == View.VISIBLE
        val previousFlags = prompt.params.flags
        return try {
            field.visibility = View.VISIBLE
            prompt.params.flags = previousFlags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            prompt.manager.updateViewLayout(prompt.view, prompt.params)
            field.requestFocus()
            field.postDelayed({
                if (active === prompt && field.hasFocus()) {
                    field.context.getSystemService(InputMethodManager::class.java)
                        ?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
                }
            }, 150)
            handler.removeCallbacks(prompt.timeout)
            val remaining = prompt.initialDeadline - SystemClock.elapsedRealtime()
            handler.postDelayed(prompt.timeout, maxOf(remaining, EDITING_MILLIS))
            true
        } catch (_: RuntimeException) {
            prompt.params.flags = previousFlags
            if (!fieldWasVisible) field.visibility = View.GONE
            false
        }
    }

    private fun stopFieldInput(fingerprint: String, field: EditText) {
        val prompt = active?.takeIf { it.fingerprint == fingerprint } ?: return
        field.context.getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(field.windowToken, 0)
        field.clearFocus()
        prompt.params.flags = prompt.params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        try {
            prompt.manager.updateViewLayout(prompt.view, prompt.params)
        } catch (_: RuntimeException) {
            dismissOnMain(fingerprint, "系统已收起悬浮窗")
        }
    }

    private fun label(context: Context, value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(context).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(null, Typeface.BOLD)
        }

    private fun button(context: Context, value: String, selected: Boolean = false) =
        Button(context).apply {
            text = value
            textSize = 14f
            setAllCaps(false)
            minHeight = context.dp(44)
            minimumHeight = context.dp(44)
            minWidth = 0
            minimumWidth = 0
            setPadding(context.dp(7), context.dp(5), context.dp(7), context.dp(5))
            filterTouchesWhenObscured = true
            stateListAnimator = null
            styleChoice(this, selected)
        }

    private fun prominentButton(context: Context, value: String) = button(context, value).apply {
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(LedgerVisual.accentInk)
        minHeight = context.dp(48)
        background = roundedRipple(context, LedgerVisual.accent, 10)
    }

    private fun styleChoice(button: Button, selected: Boolean) {
        button.isSelected = selected
        button.setTextColor(ink)
        button.background = roundedRipple(
            button.context, if (selected) selectedSurface else softSurface, 10,
            if (selected) selectionOutline else null,
        )
    }

    private fun roundedRipple(
        context: Context,
        color: Int,
        radius: Int,
        border: Int? = null,
        rippleColor: Int = Color.argb(28, 22, 125, 182),
    ) = RippleDrawable(
        ColorStateList.valueOf(rippleColor),
        shape(context, color, radius).apply {
            border?.let { setStroke(context.dp(1), it) }
        },
        null,
    )

    private fun shape(context: Context, color: Int, radius: Int) = GradientDrawable().apply {
        cornerRadius = context.dp(radius).toFloat()
        setColor(color)
    }

    private fun Context.fullRow(top: Int) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        topMargin = dp(top)
    }

    private fun Context.actionSlot(weight: Float = 1f) = LinearLayout.LayoutParams(0, WRAP_CONTENT, weight).apply {
        marginEnd = dp(4)
    }

    private fun unavailableReason(context: Context): String? = when {
        !Settings.canDrawOverlays(context) -> "悬浮窗未授权"
        context.getSystemService(PowerManager::class.java)?.isInteractive != true -> "屏幕已关闭"
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false -> "屏幕已锁定"
        else -> null
    }

    private fun dismissOnMain(
        fingerprint: String?,
        status: String = "悬浮窗已关闭",
        drainQueue: Boolean = true,
    ) {
        val prompt = active ?: return
        if (fingerprint != null && prompt.fingerprint != fingerprint) return
        active = null
        handler.removeCallbacks(prompt.timeout)
        prompt.walletJob?.cancel()
        prompt.onDismissed()
        unregister(prompt.context, prompt.screenOffReceiver)
        try {
            prompt.manager.removeViewImmediate(prompt.view)
        } catch (_: IllegalArgumentException) {
            // The system may have already removed the view.
        }
        Diagnostics.overlayStatus = status
        if (drainQueue) drain()
    }

    private fun unregister(context: Context, receiver: BroadcastReceiver) {
        try {
            context.unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
            // The receiver may already be unregistered.
        }
    }

    private fun runOnMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else handler.post { action() }
    }

    private fun Context.dp(units: Int): Int = (units * resources.displayMetrics.density).roundToInt()
}

