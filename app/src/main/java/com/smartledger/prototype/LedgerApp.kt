package com.smartledger.prototype

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.activity.compose.BackHandler

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Shapes
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import com.smartledger.prototype.update.UpdatePrompt
import com.smartledger.prototype.update.rememberUpdateController
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.time.YearMonth
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

private enum class LedgerIcon { Home, Statistics, Categories, Settings, Calendar, Wallet, Back, Bill, Budget, Profile, Notifications }

private enum class Page(val label: String, val icon: LedgerIcon) {
    Home("首页", LedgerIcon.Home),
    Statistics("统计", LedgerIcon.Statistics),
    Categories("分类", LedgerIcon.Categories),
    Settings("我的", LedgerIcon.Profile),
    Budget("预算", LedgerIcon.Budget),
    // Older versions stored these enum values in the activity's saved state.
    Pending("待确认", LedgerIcon.Home),
    Entries("账单", LedgerIcon.Bill),
    Wallet("钱包", LedgerIcon.Wallet),
}

private val bottomPages = listOf(Page.Home, Page.Entries, Page.Statistics, Page.Budget, Page.Settings)

private enum class HomeDetail { Calendar, Wallet, Pending, Import, PaymentPermissions }

private val palette = lightColorScheme(
    primary = Color(0xFF167DB6),
    onPrimary = Color.White,
    primaryContainer = Color(LedgerVisual.warning),
    onPrimaryContainer = Color(LedgerVisual.ink),
    background = Color(LedgerVisual.background),
    surface = Color(LedgerVisual.paper),
    onSurface = Color(LedgerVisual.ink),
    surfaceVariant = Color(LedgerVisual.panel),
    onSurfaceVariant = Color(LedgerVisual.muted),
    surfaceContainerLowest = Color(LedgerVisual.background),
    surfaceContainerLow = Color(LedgerVisual.background),
    surfaceContainer = Color(LedgerVisual.panel),
    surfaceContainerHigh = Color(0xFFDEEEFA),
    surfaceContainerHighest = Color(0xFFCFE5F6),
    outline = Color(LedgerVisual.muted),
    outlineVariant = Color(LedgerVisual.line),
    secondaryContainer = Color(LedgerVisual.panel),
    onSecondaryContainer = Color(LedgerVisual.ink),
    secondary = Color(0xFF087E91),
    onSecondary = Color.White,
    tertiary = Color(0xFF3D91CF),
    onTertiary = Color.White,
    error = Color(0xFFB42338),
)

private val dateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)
private val closureConfirmationPalette = lightColorScheme(
    primary = Color(0xFF167DB6), onPrimary = Color.White,
    primaryContainer = Color(0xFFDDF1FF), onPrimaryContainer = Color(0xFF18364B),
    background = Color(0xFFF3F9FF), surface = Color.White,
    onSurface = Color(0xFF18364B), onSurfaceVariant = Color(0xFF526D82),
    surfaceVariant = Color(0xFFE8F3FC),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF3F9FF),
    surfaceContainer = Color(0xFFE8F3FC), surfaceContainerHigh = Color(0xFFDEEEFA),
    surfaceContainerHighest = Color(0xFFCFE5F6), outline = Color(0xFF6F95AC),
    outlineVariant = Color(0xFFC9DEEF), secondary = Color(0xFF087E91),
    secondaryContainer = Color(0xFFE2F3FF), onSecondaryContainer = Color(0xFF18364B),
    tertiary = Color(0xFF3D91CF), error = Color(0xFFB42338),
)
private val clockFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

private enum class EntryFilter(val label: String) {
    All("全部"),
    Expense("支出"),
    Income("收入"),
    Refund("退款"),
    Test("测试");

    fun includes(entry: LedgerEntry): Boolean = when (this) {
        All -> true
        Expense -> entry.source != "SIMULATED" && entry.type == "EXPENSE"
        Income -> entry.source != "SIMULATED" && entry.type == "INCOME"
        Refund -> entry.refundOfEntryId != null
        Test -> entry.source == "SIMULATED"
    }
}

@Composable
internal fun LedgerApp(
    viewModel: LedgerViewModel,
    wallet: WalletViewModel,
    granted: Boolean,
    overlayGranted: Boolean,
    alertsAllowed: Boolean,
    checkoutAccessGranted: Boolean,
    onOpenSettings: () -> Unit,
    onOpenCheckoutAccessibilitySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onRefresh: () -> Unit,
    onReconnect: () -> Unit,
    onPreviewOverlay: () -> Unit,
    onPreviewHuabei: () -> Unit,
    onPreviewRedPacket: () -> Unit,
    onOpenPendingOverlay: (PaymentCandidate) -> Unit,
) {
    MaterialTheme(colorScheme = palette, shapes = Shapes(
        small = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
        medium = androidx.compose.foundation.shape.RoundedCornerShape(11.dp),
        large = androidx.compose.foundation.shape.RoundedCornerShape(15.dp),
    )) {
        var splashFinished by rememberSaveable { mutableStateOf(false) }
        if (!splashFinished) {
            val startupVoice = rememberClosureVoice()
            LaunchedEffect(startupVoice) {
                val finished = CompletableDeferred<Unit>()
                startupVoice.play(R.raw.closure_startup) { finished.complete(Unit) }
                delay(450)
                withTimeoutOrNull(1600) { finished.await() }
                splashFinished = true
            }
            ClosureSplash()
            return@MaterialTheme
        }
        var savedPage by rememberSaveable { mutableStateOf(Page.Home) }
        val page = savedPage.takeUnless { it == Page.Pending || it == Page.Wallet } ?: Page.Home
        var selectedBillFilter by rememberSaveable { mutableStateOf(EntryFilter.All) }
        var unavailableFeature by rememberSaveable { mutableStateOf<String?>(null) }
        var confirmReset by rememberSaveable { mutableStateOf(false) }
        var homeDetail by rememberSaveable { mutableStateOf<HomeDetail?>(null) }
        var importCommitting by remember { mutableStateOf(false) }
        var managingCategories by rememberSaveable { mutableStateOf<String?>(null) }
        var categoryTabDirection by rememberSaveable { mutableStateOf("EXPENSE") }
        val updates = rememberUpdateController()
        val tabState = rememberSaveableStateHolder()
        val catalog = viewModel.categoryCatalog
        val ledgerCategories = (catalog as? CategoryCatalog.Ready)?.categories ?: defaultLedgerCategories()
        val history = viewModel.history
        val preferenceContext = LocalContext.current.applicationContext
        val recognitionPreference = remember(preferenceContext) { preferenceContext.paymentRecognitionPreference() }
        val recognitionEnabled by recognitionPreference.collectAsState(initial = false)
        val checkoutRecognitionPreference = remember(preferenceContext) { preferenceContext.checkoutScreenRecognitionPreference() }
        val checkoutRecognitionEnabled by checkoutRecognitionPreference.collectAsState(initial = false)
        val localDate = rememberLedgerDate()
        val analyticsEntries = remember(history, localDate.zone) {
            datedLedgerEntries((history as? LedgerHistory.Loaded)?.entries.orEmpty(), localDate.zone)
        }
        val messages = remember { SnackbarHostState() }
        val result = viewModel.saveResult
        LaunchedEffect(result) {
            if (result != null) {
                messages.showSnackbar(result)
                viewModel.clearResult()
            }
        }
        BackHandler(enabled = managingCategories == null && (homeDetail != null || page != Page.Home)) {
            if (homeDetail == HomeDetail.Import && importCommitting) return@BackHandler
            if (homeDetail != null) homeDetail = null else savedPage = Page.Home
        }

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(messages) },
            topBar = {
                if (managingCategories == null) {
                    when (homeDetail) {
                        HomeDetail.Calendar -> LedgerTopBar("收支日历", onBack = { homeDetail = null })
                        HomeDetail.Wallet -> Unit
                        HomeDetail.Pending -> LedgerTopBar("待确认账单", onBack = { homeDetail = null })
                        HomeDetail.PaymentPermissions -> LedgerTopBar("支付识别与权限", onBack = { homeDetail = null })
                        HomeDetail.Import -> LedgerTopBar(if (importCommitting) "正在导入账单" else "账单导入", onBack = if (importCommitting) null else ({ homeDetail = null }))
                        null -> when (page) {
                            Page.Home -> LedgerTopBar(stringResource(R.string.app_name)) {
                                LedgerToolbarIcon("待确认", LedgerIcon.Notifications) { homeDetail = HomeDetail.Pending }
                                LedgerToolbarIcon("日历", LedgerIcon.Calendar) { homeDetail = HomeDetail.Calendar }
                                LedgerToolbarIcon("钱包", LedgerIcon.Wallet) { homeDetail = HomeDetail.Wallet }
                            }
                            Page.Entries -> LedgerTopBar("账单")
                            Page.Statistics -> LedgerTopBar("统计")
                            Page.Budget -> LedgerTopBar("预算")
                            Page.Settings -> LedgerTopBar("设置")
                            else -> Unit
                        }
                    }
                }
            },
            bottomBar = {
                if (managingCategories == null && homeDetail == null) NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                ) {
                    bottomPages.forEach { item ->
                        val isSelected = page == item || (page == Page.Categories && item == Page.Settings)
                        NavigationBarItem(
                            selected = isSelected,
                            onClick = { savedPage = item },
                            icon = {
                                Box(Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                                    .background(if (isSelected) Brush.verticalGradient(listOf(Color(0xFFC7ECFF), Color(0xFFE4F4FF))) else Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent)))
                                    .padding(horizontal = 10.dp, vertical = 5.dp)) { DrawLedgerIcon(item.icon, isSelected) }
                            },
                            label = { Text(item.label) },
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = Color.Transparent,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        )
                    }
                }
            },
        ) { insets ->
            Box(Modifier.fillMaxSize().padding(insets)) {
                val inlineDirection = managingCategories
                if (inlineDirection != null) {
                    CategoryManager(
                        direction = inlineDirection,
                        catalog = catalog,
                        onDirection = { managingCategories = it },
                        onBack = { managingCategories = null },
                        onRetry = viewModel::loadCategories,
                        onSave = viewModel::saveCategory,
                    )
                } else when (homeDetail) {
                    HomeDetail.Calendar -> LedgerDataPage(history, viewModel::loadHistory) {
                        LedgerCalendar(analyticsEntries, localDate.today, ledgerCategories, viewModel::edit)
                    }
                    HomeDetail.Wallet -> WalletScreen(
                        viewModel = wallet,
                        history = history,
                        categories = ledgerCategories,
                        onRetryBills = viewModel::loadHistory,
                        onOpenBill = viewModel::edit,
                        onExit = { homeDetail = null },
                    )
                    HomeDetail.Import -> LedgerImportScreen(ledgerCategories, onCommittingChanged = { importCommitting = it })
                    HomeDetail.Pending -> PendingPage(
                        viewModel,
                        onOpenPendingOverlay.takeIf { overlayGranted },
                        onOpenSettings,
                    )
                    HomeDetail.PaymentPermissions -> Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        OutlinedButton(onClick = viewModel::simulatePayment) { Text("模拟支付") }
                        PermissionScreen(
                            granted = granted,
                            overlayGranted = overlayGranted,
                            alertsAllowed = alertsAllowed,
                            checkoutAccessGranted = checkoutAccessGranted,
                            onOpenSettings = onOpenSettings,
                            onOpenCheckoutAccessibilitySettings = onOpenCheckoutAccessibilitySettings,
                            onOpenOverlaySettings = onOpenOverlaySettings,
                            onRefresh = onRefresh,
                            onReconnect = onReconnect,
                            onPreviewOverlay = onPreviewOverlay,
                            onPreviewHuabei = onPreviewHuabei,
                            onPreviewRedPacket = onPreviewRedPacket,
                            onPreviewNotification = viewModel::previewNotificationAlert,
                        )
                    }
                    null -> tabState.SaveableStateProvider(page.name) {
                        when (page) {
                            Page.Home -> ClosureDashboard(
                                entries = analyticsEntries,
                                today = localDate.today,
                                history = history,
                                actions = ClosureHomeActions(
                                    manual = viewModel::addManualEntry,
                                    pending = { homeDetail = HomeDetail.Pending },
                                    importBills = { homeDetail = HomeDetail.Import },
                                    refunds = { selectedBillFilter = EntryFilter.Refund; savedPage = Page.Entries },
                                    budget = { savedPage = Page.Budget },
                                    statistics = { savedPage = Page.Statistics },
                                    categories = { savedPage = Page.Categories },
                                    wallet = { homeDetail = HomeDetail.Wallet },
                                    calendar = { homeDetail = HomeDetail.Calendar },
                                    transfer = viewModel::addWalletTransfer,
                                    settings = { homeDetail = HomeDetail.PaymentPermissions },
                                    bills = { selectedBillFilter = EntryFilter.All; savedPage = Page.Entries },
                                ),
                                pendingCount = viewModel.pendingCount,
                                recognitionEnabled = recognitionEnabled,
                                listenerReady = granted && Diagnostics.connected,
                                checkoutEnabled = checkoutRecognitionEnabled,
                                checkoutReady = checkoutAccessGranted && Diagnostics.checkoutConnected,
                                onRetry = viewModel::loadHistory,
                            )
                            Page.Entries -> LedgerPage(
                                history = history,
                                analyticsEntries = analyticsEntries,
                                today = localDate.today,
                                ledgerCategories = ledgerCategories,
                                pendingCount = viewModel.pendingCount,
                                onAddManual = viewModel::addManualEntry,
                                onAddTransfer = viewModel::addWalletTransfer,
                                onEdit = viewModel::edit,
                                onRetry = viewModel::loadHistory,
                                onOpenPending = { homeDetail = HomeDetail.Pending },
                                listenerReady = granted && Diagnostics.connected,
                                onOpenListener = { homeDetail = HomeDetail.PaymentPermissions },
                                filter = selectedBillFilter,
                                onFilterChange = { selectedBillFilter = it },
                            )
                            Page.Budget -> when (catalog) {
                                is CategoryCatalog.Ready -> BudgetScreen(history, ledgerCategories, localDate.today)
                                CategoryCatalog.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                                CategoryCatalog.Unavailable -> Column(Modifier.padding(20.dp)) {
                                    Text("无法读取预算所需的分类信息")
                                    OutlinedButton(viewModel::loadCategories) { Text("重新加载分类") }
                                }
                            }
                            Page.Statistics -> LedgerDataPage(history, viewModel::loadHistory) {
                                LedgerStatistics(analyticsEntries, localDate.today, ledgerCategories)
                            }
                            Page.Categories -> CategoryManager(
                                direction = categoryTabDirection,
                                catalog = catalog,
                                onDirection = { categoryTabDirection = it },
                                onBack = null,
                                onRetry = viewModel::loadCategories,
                                onSave = viewModel::saveCategory,
                            )
                            Page.Settings -> Column(
                                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                ClosureSettingsHeader()
                                ClosureSettingsLink("检查更新", updates.status, "notification") {
                                    updates.check(manual = true)
                                }
                                ClosureSettingsLink("支付识别与权限", "开关与诊断", "notification") {
                                    homeDetail = HomeDetail.PaymentPermissions
                                }
                                ClosureSettingsLink("分类管理", "新增 / 编辑 / 图片图标", "categories") { savedPage = Page.Categories }
                                ClosureSettingsLink("钱包与资产", "余额 / 额度 / 账户", "wallet") { homeDetail = HomeDetail.Wallet }
                                ClosureSettingsLink("收支日历", "农历 / 明细", "calendar") { homeDetail = HomeDetail.Calendar }
                                ClosureSettingsLink("数据导出", "月度 / 年度 CSV", "import") { savedPage = Page.Statistics }
                                ClosureSettingsLink("账单导入", "CSV · 预览与防重复", "import") { homeDetail = HomeDetail.Import }
                                ClosureSettingsLink("预算管理", "月度 / 分类预算", "budget") { savedPage = Page.Budget }
                                ClosureSettingsLink("云备份与同步", "原项目未实现", "wallet") { unavailableFeature = "云备份与同步" }
                                OutlinedButton(
                                    onClick = { confirmReset = true },
                                    enabled = !viewModel.resetting && !viewModel.saving && !wallet.saving && !viewModel.inboxCleaning,
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text("重置账单与资产", color = MaterialTheme.colorScheme.error) }
                                YuukaMascot(R.drawable.yuuka_seated, Modifier.fillMaxWidth().height(170.dp))
                            }
                            else -> Unit
                        }
                    }
                }
            }
        }

        UpdatePrompt(
            controller = updates,
            allowDialog = (page == Page.Home || page == Page.Settings) && homeDetail == null &&
                managingCategories == null && unavailableFeature == null && viewModel.draft == null &&
                !importCommitting && !confirmReset && !viewModel.resetting && !viewModel.saving &&
                !viewModel.inboxCleaning && !wallet.saving,
        )

        if (confirmReset || viewModel.resetting) {
            val resetting = viewModel.resetting
            AlertDialog(
                onDismissRequest = { if (!resetting) confirmReset = false },
                title = { Text(if (resetting) "正在重置" else "重置账单与资产？") },
                text = {
                    if (resetting) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else Text("此操作会删除所有历史账单、待确认记录和钱包账户，包括余额、信用额度及欠款配置。删除后无法恢复。")
                },
                confirmButton = {
                    if (!resetting) TextButton(onClick = {
                        confirmReset = false
                        viewModel.resetLedgerAndWallet()
                    }) { Text("清空账单与资产", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = {
                    if (!resetting) TextButton(onClick = { confirmReset = false }) { Text("取消") }
                },
            )
        }

        unavailableFeature?.let { feature ->
            AlertDialog(
                onDismissRequest = { unavailableFeature = null },
                title = { Text("$feature · 尚未实现") },
                text = { Text("当前版本尚未提供${feature}。账本保存在本机；可以使用统计页的 CSV 导出保存账单。") },
                confirmButton = { TextButton(onClick = { unavailableFeature = null }) { Text("知道了") } },
            )
        }

        viewModel.draft?.let { draft ->
            key(draft) {
                val draftState = rememberSaveableStateHolder()
                val refundId = viewModel.refundDraftId
                val entries = (history as? LedgerHistory.Loaded)?.entries
                val original = draft.original?.let { opened -> entries?.firstOrNull { it.id == opened.id } ?: opened }
                val refundLink = original?.refundOfEntryId
                val remainingRefund = remember(original, entries) {
                    original?.takeIf { entries != null && it.refundOfEntryId == null &&
                        (it.type == "EXPENSE" || it.type == "INCOME")
                    }?.let { bill ->
                        val refunded = entries.orEmpty().asSequence()
                            .filter { it.refundOfEntryId == bill.id }.sumOf { it.amountMinor }
                        (bill.amountMinor - refunded).coerceAtLeast(0L)
                    }
                }
                val editorKey = refundId?.let { "refund-$it" } ?: "bill-editor"
                if (managingCategories == null) draftState.SaveableStateProvider(editorKey) {
                    when {
                        refundId != null && original != null -> NewRefundDialog(
                            original = original,
                            remaining = remainingRefund ?: 0L,
                            saving = viewModel.saving,
                            error = viewModel.saveError,
                            onDismiss = {
                                viewModel.dismissRefund()
                                draftState.removeState(editorKey)
                            },
                            onSave = viewModel::confirmRefund,
                        )
                        original != null && refundLink != null -> RefundRecordDialog(
                            entry = original,
                            original = entries?.firstOrNull { it.id == refundLink },
                            saving = viewModel.saving,
                            error = viewModel.saveError,
                            onDismiss = viewModel::dismissDraft,
                            onDelete = viewModel::deleteDraft,
                        )
                        draft.isWalletTransfer -> WalletTransferEditor(
                            original = draft.original,
                            walletState = wallet.state,
                            saving = viewModel.saving,
                            saveError = viewModel.saveError,
                            onDismiss = viewModel::dismissDraft,
                            onSave = viewModel::confirmWalletTransfer,
                            onDelete = viewModel::deleteDraft,
                            onOpenWallet = {
                                viewModel.dismissDraft()
                                homeDetail = HomeDetail.Wallet
                            },
                        )
                        else -> LedgerEditor(
                            draft = draft,
                            walletState = wallet.state,
                            ledgerCategories = ledgerCategories,
                            saving = viewModel.saving,
                            saveError = viewModel.saveError,
                            duplicateWarning = viewModel.duplicateWarning,
                            onDismiss = viewModel::dismissDraft,
                            onConfirm = viewModel::confirm,
                            onIgnore = viewModel::ignoreDraft,
                            onDelete = viewModel::deleteDraft,
                            refundRemaining = remainingRefund,
                            onRefund = viewModel::startRefund,
                            onReturnToDraft = viewModel::returnToDraft,
                            onIgnoreDuplicate = viewModel::ignoreDuplicate,
                            onContinueDuplicate = viewModel::continueDuplicate,
                            onManageCategories = { managingCategories = it },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LedgerPage(
    history: LedgerHistory,
    analyticsEntries: List<DatedLedgerEntry>,
    today: LocalDate,
    ledgerCategories: List<LedgerCategory>,
    pendingCount: Int,
    onAddManual: () -> Unit,
    onAddTransfer: () -> Unit,
    onEdit: (LedgerEntry) -> Unit,
    onRetry: () -> Unit,
    onOpenPending: () -> Unit,
    listenerReady: Boolean,
    onOpenListener: () -> Unit,
    filter: EntryFilter,
    onFilterChange: (EntryFilter) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var selectedMonthText by rememberSaveable { mutableStateOf<String?>(null) }
    var monthMenu by remember { mutableStateOf(false) }
    val zone = ZoneId.systemDefault()
    val selectedMonth = selectedMonthText?.let(YearMonth::parse)
    val summaryEntries = remember(analyticsEntries, selectedMonth) {
        if (selectedMonth == null) analyticsEntries else ledgerPeriodEntries(analyticsEntries, selectedMonth, false)
    }
    val summary = remember(summaryEntries) { ledgerTotals(summaryEntries) }
    val availableMonths = remember(history, today, zone) {
        ((history as? LedgerHistory.Loaded)?.entries.orEmpty().map { YearMonth.from(Instant.ofEpochMilli(it.paidAtMillis).atZone(zone)) } + YearMonth.from(today)).distinct().sortedDescending()
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 10.dp, end = 16.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onAddManual,
                    shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                ) { Text("＋ 记一笔") }
                OutlinedButton(
                    onClick = onAddTransfer,
                    shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                ) { Text("转账") }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onOpenPending, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(if (pendingCount > 0) "待确认 · $pendingCount" else "待确认")
                }
            }
        }

        item(key = "bill-month") {
            CyberPanel(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        TextButton(onClick = { monthMenu = true }, contentPadding = PaddingValues(0.dp)) {
                            Text(selectedMonth?.let { "${it.year}年${it.monthValue}月 ▾" } ?: "全部月份 ▾", fontWeight = FontWeight.Bold)
                        }
                        DropdownMenu(monthMenu, { monthMenu = false }) {
                            DropdownMenuItem(text = { Text("全部月份") }, onClick = { selectedMonthText = null; monthMenu = false })
                            availableMonths.forEach { month -> DropdownMenuItem(text = { Text("${month.year}年${month.monthValue}月") }, onClick = { selectedMonthText = month.toString(); monthMenu = false }) }
                        }
                    }
                    TextButton(onClick = { searchOpen = !searchOpen; if (!searchOpen) query = "" }) { Text("搜索") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(if (history is LedgerHistory.Loaded) "支出 ¥${formatAmountMinor(summary.expense)}" else "支出 —", color = MaterialTheme.colorScheme.tertiary)
                    Text(if (history is LedgerHistory.Loaded) "收入 ¥${formatAmountMinor(summary.income)}" else "收入 —", color = MaterialTheme.colorScheme.secondary)
                }
                Text("已确认人民币收支 · 不含测试账单与账户转账", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (searchOpen) {
            item(key = "bill-search") {
                OutlinedTextField(value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("搜索商户、分类、备注或账户") })
            }
        }

        if (!listenerReady) {
            item {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("通知监听未连接", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onOpenListener) { Text("去设置") }
                }
            }
        }

        item(key = "bill-filters") {
            Text("账单明细", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()).selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                EntryFilter.entries.forEach { item ->
                    LedgerChoiceChip(
                        label = item.label,
                        selected = filter == item,
                        onClick = { onFilterChange(item) },
                    )
                }
            }
        }

        when (history) {
            LedgerHistory.Loading -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            LedgerHistory.Unavailable -> item {
                Text("无法读取本机账单。")
                OutlinedButton(onClick = onRetry) { Text("重新加载") }
            }
            is LedgerHistory.Loaded -> {
                val visibleEntries = history.entries.filter { entry ->
                    filter.includes(entry) &&
                        (selectedMonth == null || YearMonth.from(Instant.ofEpochMilli(entry.paidAtMillis).atZone(zone)) == selectedMonth) &&
                        (query.isBlank() || listOf(entry.merchant, categoryForEntry(ledgerCategories, entry)?.name ?: entry.category, entry.note, entry.channel, entry.walletAccountName.orEmpty(), entry.transferToAccountName.orEmpty()).any { it.contains(query.trim(), ignoreCase = true) })
                }
                if (visibleEntries.isEmpty()) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        ) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                val emptyText = if (filter == EntryFilter.All) "暂无账单" else "没有符合筛选的账单"
                                Text(emptyText, style = MaterialTheme.typography.titleMedium)
                            }
                        }
                    }
                }
                visibleEntries.groupBy { Instant.ofEpochMilli(it.paidAtMillis).atZone(zone).toLocalDate() }.forEach { (day, dayEntries) ->
                    item(key = "date-$day") {
                        Text("${day.year}年${day.monthValue}月${day.dayOfMonth}日${if (day == today) " · 今天" else ""}  · ${dayEntries.size}笔", modifier = Modifier.padding(top = 8.dp, bottom = 3.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    items(dayEntries, key = { it.id }) { entry ->
                        EntryCard(entry, categoryForEntry(ledgerCategories, entry), onEdit)
                    }
                }
            }
        }
    }
}

@Composable
internal fun LedgerTopBar(
    title: String,
    onBack: (() -> Unit)? = null,
    padStatusBar: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(if (padStatusBar) Modifier.statusBarsPadding() else Modifier) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onBack != null) LedgerToolbarAction("返回", LedgerIcon.Back, onBack)
                if (title.isBlank()) {
                    Spacer(Modifier.weight(1f))
                } else {
                    Text(
                        title,
                        modifier = Modifier.weight(1f).padding(start = 4.dp),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }
                actions()
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
private fun LedgerToolbarIcon(label: String, icon: LedgerIcon, onClick: () -> Unit) {
    IconButton(onClick, modifier = Modifier.semantics { contentDescription = label }) { DrawLedgerIcon(icon, selected = true) }
}

@Composable
private fun LedgerToolbarAction(label: String, icon: LedgerIcon, onClick: () -> Unit) {
    TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 7.dp, vertical = 6.dp)) {
        DrawLedgerIcon(icon, selected = true)
        Text(label, modifier = Modifier.padding(start = 5.dp), maxLines = 1)
    }
}

@Composable
private fun LedgerDataPage(history: LedgerHistory, onRetry: () -> Unit, content: @Composable () -> Unit) {
    when (history) {
        LedgerHistory.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
        LedgerHistory.Unavailable -> Column(Modifier.padding(16.dp)) {
            Text("无法读取本机账单。")
            OutlinedButton(onClick = onRetry) { Text("重新加载") }
        }
        is LedgerHistory.Loaded -> content()
    }
}

@Composable
private fun PendingPage(
    viewModel: LedgerViewModel,
    onOpenOverlay: ((PaymentCandidate) -> Unit)?,
    onOpenListenerSettings: () -> Unit,
) {
    val records = viewModel.reviewInbox
    val history = viewModel.history as? LedgerHistory.Loaded
    val ledgerById = remember(history) { history?.entries.orEmpty().associateBy { it.id } }
    val report = Diagnostics.paymentScanReport
    val scanRunning = Diagnostics.paymentScanRunning
    val scan = Diagnostics.scanActivePayments
    val cleaning = viewModel.inboxCleaning
    val canClean = !cleaning && !scanRunning && !viewModel.saving && !viewModel.inboxError && !records.isNullOrEmpty()
    var cleanupRange by rememberSaveable { mutableStateOf<InboxCleanupRange?>(null) }
    val zone = ZoneId.systemDefault()
    val (lastWeekStart, thisWeekStart) = lastWeekInboxDates(LocalDate.now(zone))
    val lastWeekCount = remember(records, lastWeekStart, thisWeekStart, zone) {
        val start = lastWeekStart.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = thisWeekStart.atStartOfDay(zone).toInstant().toEpochMilli()
        records.orEmpty().count { it.paidAtMillis >= start && it.paidAtMillis < end }
    }
    val scannedById = remember(report) { report?.hits.orEmpty().associateBy { it.candidate.fingerprint } }
    val unmatchedScanHits = remember(records, report) {
        val visibleFingerprints = records.orEmpty().mapTo(mutableSetOf()) { it.fingerprint }
        report?.hits.orEmpty().filter {
            !it.canReview && it.disposition == PaymentScanDisposition.POSSIBLE &&
                it.candidate.fingerprint !in visibleFingerprints
        }
    }
    val requestedRange = cleanupRange
    if (requestedRange != null) {
        val lastWeekOnly = requestedRange == InboxCleanupRange.LastWeek
        val count = if (lastWeekOnly) lastWeekCount else records.orEmpty().size
        val title = if (lastWeekOnly) "清理上周" else "清除全部"
        AlertDialog(
            onDismissRequest = { cleanupRange = null },
            title = { Text(title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (lastWeekOnly) {
                        Text("上一个自然周（周一至周日）\n$lastWeekStart 至 ${thisWeekStart.minusDays(1)}")
                    }
                    Text(if (count == 0) "此范围内没有可清理的记录。" else "将从待确认列表移除 $count 条记录。")
                    if (count > 0) Text("已入账的账单和钱包余额会保留。")
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        cleanupRange = null
                        viewModel.clearReviewInbox(requestedRange)
                    },
                    enabled = canClean && count > 0,
                ) {
                    val color = if (canClean && count > 0) MaterialTheme.colorScheme.error else Color.Unspecified
                    Text(title, color = color)
                }
            },
            dismissButton = {
                TextButton(onClick = { cleanupRange = null }) { Text("取消") }
            },
        )
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "scan") {
            Card(
                shape = RoundedCornerShape(8.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("通知栏支付", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        Button(
                            onClick = { scan?.invoke() },
                            enabled = scan != null && Diagnostics.connected && !scanRunning && !cleaning,
                            shape = RoundedCornerShape(6.dp),
                        ) { Text(if (scanRunning) "识别中…" else "一键识别") }
                    }
                    if (!Diagnostics.connected) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("请连接通知监听", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = onOpenListenerSettings) { Text("去设置") }
                        }
                    } else if (Diagnostics.scanStatus != null) {
                        Text(
                            Diagnostics.scanStatus.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        item(key = "cleanup") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    OutlinedButton(
                        onClick = { cleanupRange = InboxCleanupRange.LastWeek },
                        enabled = canClean,
                        shape = RoundedCornerShape(6.dp),
                    ) { Text("清理上周") }
                    OutlinedButton(
                        onClick = { cleanupRange = InboxCleanupRange.All },
                        enabled = canClean,
                        shape = RoundedCornerShape(6.dp),
                    ) { Text("清除全部") }
                }
                if (cleaning) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        when {
            viewModel.inboxError -> item {
                Text("无法加载待确认账单。")
                OutlinedButton(onClick = viewModel::loadInbox) { Text("重新加载") }
            }
            records == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            records.isEmpty() -> item { Text("暂无记录") }
            else -> items(records, key = { it.fingerprint }) { record ->
                val candidate = record.asCandidate()
                val linked = record.confirmedLedgerId?.let(ledgerById::get)
                val state = when {
                    linked != null || (record.confirmedLedgerId != null && history == null) ->
                        PaymentScanDisposition.CONFIRMED
                    !record.pending -> PaymentScanDisposition.PROCESSED
                    scannedById[record.fingerprint]?.disposition == PaymentScanDisposition.POSSIBLE ->
                        PaymentScanDisposition.POSSIBLE
                    else -> PaymentScanDisposition.PENDING
                }
                val onView: (() -> Unit)? = when {
                    linked != null -> { { viewModel.edit(linked) } }
                    record.pending -> { { viewModel.review(candidate) } }
                    else -> null
                }
                ReviewInboxCard(
                    entry = candidate,
                    linked = linked,
                    state = state,
                    zone = zone,
                    enabled = !cleaning,
                    onView = onView,
                    onOverlay = onOpenOverlay?.takeIf { record.pending }?.let { open -> { open(candidate) } },
                )
            }
        }
        if (records != null && !viewModel.inboxError && unmatchedScanHits.isNotEmpty()) {
            item(key = "scanned-heading") {
                Text("本次识别的相似记录", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            items(unmatchedScanHits, key = { "scanned:${it.candidate.fingerprint}" }) { hit ->
                ReviewInboxCard(entry = hit.candidate, linked = null, state = hit.disposition, zone = zone)
            }
        }
        if (viewModel.lastSimulation != null) {
            item { OutlinedButton(onClick = viewModel::replaySimulation) { Text("重放上次模拟事件") } }
        }
    }
}

@Composable
private fun ReviewInboxCard(
    entry: PaymentCandidate,
    linked: LedgerEntry?,
    state: PaymentScanDisposition,
    zone: ZoneId,
    enabled: Boolean = true,
    onView: (() -> Unit)? = null,
    onOverlay: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val confirmed = state == PaymentScanDisposition.CONFIRMED
    val amountMinor = linked?.amountMinor ?: entry.amountMinor
    val amount = if (amountMinor > 0L) "¥${formatAmountMinor(amountMinor)}" else "金额待核对"
    val channel = linked?.channel?.ifBlank { entry.channel } ?: entry.channel
    val merchant = linked?.merchant ?: entry.merchant
    val paidAt = linked?.paidAtMillis ?: entry.paidAtMillis
    val eventKind = linked?.eventKind ?: entry.eventKind
    val direction = linked?.type ?: entry.direction
    val description = listOfNotNull(
        "模拟支付".takeIf { entry.simulated },
        "付款页识别".takeIf { entry.fromCheckoutScreen },
        channel.takeIf(String::isNotBlank),
        paymentKindLabel(eventKind).takeUnless { eventKind == "PAYMENT" },
        when (direction) {
            "INCOME" -> "收入"
            "EXPENSE" -> "支出"
            "UNKNOWN" -> "方向待核对"
            else -> null
        },
        "待核对".takeIf { onView != null && !confirmed && entry.reviewRequired },
    ).joinToString(" · ")
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = colors.surface,
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(if (confirmed) 1.5.dp else 1.dp, if (confirmed) colors.primary else colors.outlineVariant),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    amount,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                PaymentScanBadge(state)
            }
            if (description.isNotBlank()) {
                Text(description, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            if (merchant.isNotBlank()) {
                Text(merchant, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (paidAt > 0L) {
                    Text(
                        Instant.ofEpochMilli(paidAt).atZone(zone).format(dateFormat),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (onOverlay != null) {
                    TextButton(
                        onClick = onOverlay,
                        enabled = enabled,
                        contentPadding = PaddingValues(horizontal = 5.dp),
                    ) { Text("弹窗查看") }
                }
                if (onView != null) {
                    TextButton(
                        onClick = onView,
                        enabled = enabled,
                        contentPadding = PaddingValues(horizontal = 5.dp),
                    ) { Text(if (confirmed) "查看账单" else "查看") }
                }
            }
        }
    }
}

@Composable
private fun PaymentScanBadge(disposition: PaymentScanDisposition) {
    val colors = MaterialTheme.colorScheme
    val label = when (disposition) {
        PaymentScanDisposition.CONFIRMED -> "已确认"
        PaymentScanDisposition.POSSIBLE -> "疑似已入账"
        PaymentScanDisposition.PENDING -> "待确认"
        PaymentScanDisposition.PROCESSED -> "已处理"
    }
    val background = when (disposition) {
        PaymentScanDisposition.CONFIRMED -> colors.primary
        PaymentScanDisposition.POSSIBLE -> colors.primaryContainer
        else -> colors.surfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(5.dp),
        color = background,
        contentColor = if (disposition == PaymentScanDisposition.CONFIRMED) colors.onPrimary else colors.onSurface,
    ) {
        Text(
            label,
            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (disposition == PaymentScanDisposition.CONFIRMED) FontWeight.Bold else FontWeight.Medium,
        )
    }
}

@Composable
private fun EntryCard(entry: LedgerEntry, category: LedgerCategory?, onEdit: (LedgerEntry) -> Unit) {
    val isTransfer = entry.type == "TRANSFER"
    val isRefund = entry.refundOfEntryId != null
    val isRepayment = entry.isCreditRepayment
    val categoryName = category?.name ?: entry.category
    val paidAt = remember(entry.paidAtMillis) {
        Instant.ofEpochMilli(entry.paidAtMillis).atZone(ZoneId.systemDefault()).format(dateFormat)
    }
    Card(
        onClick = { onEdit(entry) },
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, if (isRefund) Color(LedgerVisual.warningLine) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = .65f)),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val categoryTint = when (category?.icon) {
                "food" -> MaterialTheme.colorScheme.tertiary
                "transit" -> MaterialTheme.colorScheme.secondary
                "shopping" -> Color(0xFFF2D15B)
                else -> MaterialTheme.colorScheme.primary
            }
            Box(Modifier.background(categoryTint.copy(alpha = .13f), RoundedCornerShape(8.dp)).padding(8.dp)) {
                CategoryGlyph(if (isTransfer || isRepayment) "transfer" else category?.icon ?: "bill", Modifier.size(25.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val title = when {
                    isTransfer -> "账户转账"
                    isRefund -> "退款订单"
                    isRepayment -> "还款"
                    else -> entry.merchant.ifBlank { categoryName }
                }
                Text(title, style = MaterialTheme.typography.titleMedium)
                val sourceLabel = when (entry.source) {
                    "SIMULATED" -> "测试账单"
                    "MANUAL" -> if (entry.type == "INCOME") "收入" else "支出"
                    else -> entry.channel
                }
                val channel = if (entry.source == "CHECKOUT_SCREEN") "页面识别"
                    else entry.channel.takeIf { entry.source == "MANUAL" }.orEmpty()
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    val description = when {
                        isTransfer -> {
                            CategoryGlyph("transfer", Modifier.size(15.dp))
                            "${entry.walletAccountName.orEmpty()} → ${entry.transferToAccountName.orEmpty()}"
                        }
                        isRefund -> {
                            CategoryGlyph(category?.icon ?: "bill", Modifier.size(15.dp))
                            listOf(
                                if (entry.type == "INCOME") "收到退款" else "退还款项",
                                entry.merchant,
                                "测试账单".takeIf { entry.source == "SIMULATED" }.orEmpty(),
                            ).filter(String::isNotBlank).joinToString(" · ")
                        }
                        isRepayment -> {
                            listOf(entry.merchant, entry.channel, channel).filter(String::isNotBlank)
                                .distinct().joinToString(" · ")
                        }
                        else -> {
                            category?.let { CategoryGlyph(it.icon, Modifier.size(15.dp)) }
                            listOf(categoryName, sourceLabel, channel,
                                paymentKindLabel(entry.eventKind).takeUnless { entry.eventKind == "PAYMENT" }.orEmpty(),
                            ).filter(String::isNotBlank).joinToString(" · ")
                        }
                    }
                    if (!isRepayment || description.isNotBlank()) {
                        Text(description, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text(paidAt, style = MaterialTheme.typography.bodySmall)
                entry.walletAccountName?.takeUnless { isTransfer }?.let {
                    Text("资金账户：$it", style = MaterialTheme.typography.bodySmall)
                }
                if (entry.note.isNotEmpty()) Text(entry.note, style = MaterialTheme.typography.bodyMedium)
            }
            Column(horizontalAlignment = Alignment.End) {
                val isIncome = entry.type == "INCOME"
                val sign = if (isIncome) "+" else if (isTransfer || isRepayment) "" else "−"
                Text(
                    "${sign}¥${formatAmountMinor(entry.amountMinor)}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isIncome) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    if (isRefund) "查看" else "编辑",
                    modifier = Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun LedgerEditor(
    draft: LedgerDraft,
    walletState: WalletState,
    ledgerCategories: List<LedgerCategory>,
    saving: Boolean,
    saveError: String?,
    duplicateWarning: DuplicateBillWarning?,
    onDismiss: () -> Unit,
    onConfirm: (Long, String, String, String, String, String, Long, String?, String?, String?) -> Unit,
    onManageCategories: (String) -> Unit,
    onIgnore: () -> Unit,
    onDelete: () -> Unit,
    refundRemaining: Long?,
    onRefund: () -> Unit,
    onReturnToDraft: () -> Unit,
    onIgnoreDuplicate: () -> Unit,
    onContinueDuplicate: () -> Unit,
) {
    val candidate = draft.candidate
    val original = draft.original
    val startingMerchant = original?.merchant ?: candidate?.merchant.orEmpty()
    val startingAmount = (draft.original?.amountMinor ?: candidate?.amountMinor)?.takeIf { it > 0L }
    var amount by rememberSaveable { mutableStateOf(startingAmount?.let(::formatAmountMinor).orEmpty()) }
    var expenseCategoryId by rememberSaveable { mutableStateOf<String?>(null) }
    var incomeCategoryId by rememberSaveable { mutableStateOf<String?>(null) }
    var merchant by rememberSaveable { mutableStateOf(startingMerchant) }
    var note by rememberSaveable { mutableStateOf(draft.original?.note.orEmpty()) }
    var triedSave by rememberSaveable { mutableStateOf(false) }
    var type by rememberSaveable {
        mutableStateOf(original?.type?.paymentDirection() ?: candidate?.direction ?: "EXPENSE")
    }
    var channel by rememberSaveable { mutableStateOf(draft.original?.channel ?: candidate?.channel.orEmpty()) }
    var paidAtMillis by rememberSaveable {
        mutableStateOf(draft.original?.paidAtMillis ?: candidate?.paidAtMillis ?: System.currentTimeMillis())
    }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var detailsExpanded by rememberSaveable { mutableStateOf(false) }
    val manual = draft.isManualNew || draft.original?.source in setOf("MANUAL", "IMPORTED")
    val activeCategories = ledgerCategories.filter { it.type == type }
    val categoryId = if (type == "INCOME") incomeCategoryId else expenseCategoryId
    val sameDirectionEntry = original?.takeIf { it.type == type }
    val originalCategory = sameDirectionEntry?.let { categoryForEntry(ledgerCategories, it) }
    val legacyName = sameDirectionEntry?.category?.takeIf { originalCategory == null && categoryId == null }
    val selectedCategory = activeCategories.firstOrNull { it.id == categoryId } ?: originalCategory
        ?: if (legacyName == null) {
            chooseLedgerCategory(ledgerCategories, type, startingMerchant, candidate?.eventKind ?: "PAYMENT")
        } else null
    val selectableDirection = manual || candidate != null
    val directionValid = type == "EXPENSE" || type == "INCOME"
    val amountMinor = parseAmountMinor(amount)
    val walletAccounts = (walletState as? WalletState.Ready)?.accounts.orEmpty()
    var walletOverridden by rememberSaveable { mutableStateOf(false) }
    var walletOverrideId by rememberSaveable { mutableStateOf<String?>(null) }
    val walletCandidate = candidate?.takeIf { it.direction == type }
    val defaultWalletId = walletCandidate?.let { defaultWalletAccountId(it, walletAccounts) }
    val selectedWalletId = if (walletOverridden) walletOverrideId else draft.original?.walletAccountId ?: defaultWalletId
    val selectedWallet = walletAccounts.firstOrNull { it.id == selectedWalletId }
    val repayment = shouldRecordCreditRepayment(type, selectedWalletId, selectedWallet, draft.isSimulated, original)
    val snapshotName = original?.takeIf { it.walletAccountId == selectedWalletId }?.walletAccountName
    val selectedWalletName = selectedWallet?.name ?: snapshotName
    val walletMissing = selectedWalletId != null && selectedWalletName == null
    val waitingForWallet = walletCandidate?.walletSuggestionHint() != null &&
        walletState == WalletState.Loading && !walletOverridden
    if (duplicateWarning != null) {
        AlertDialog(
            onDismissRequest = onReturnToDraft,
            shape = RoundedCornerShape(8.dp),
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("疑似重复账单", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("已入账的相似记录", style = MaterialTheme.typography.labelLarge)
                    Text(
                        possibleDuplicateSummary(duplicateWarning.existing),
                        modifier = Modifier.fillMaxWidth()
                            .background(Color(LedgerVisual.warning), RoundedCornerShape(4.dp))
                            .padding(12.dp),
                        fontWeight = FontWeight.SemiBold,
                        color = Color(LedgerVisual.ink),
                    )
                    if (saveError != null) Text(saveError, color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                Button(onClick = onContinueDuplicate, enabled = !saving, shape = RoundedCornerShape(6.dp)) {
                    Text("继续记录")
                }
            },
            dismissButton = {
                TextButton(onClick = onIgnoreDuplicate, enabled = !saving) { Text("忽略") }
            },
        )
        return
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { if (!saving) confirmDelete = false },
            title = { Text("删除这笔账单？") },
            text = {
                Text(saveError ?: "这笔记录会从本机账本移除。")
            },
            confirmButton = {
                TextButton(onClick = onDelete, enabled = !saving) {
                    Text("确认删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }, enabled = !saving) { Text("返回编辑") }
            },
        )
        return
    }


    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        BoxWithConstraints(
            Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 14.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            val focusManager = LocalFocusManager.current
            val compactHeight = minOf(560.dp, maxHeight * 0.8f)
            val title = when {
                repayment && draft.isManualNew -> "记录还款"
                repayment && draft.isNew -> "确认还款"
                repayment -> "编辑还款"
                draft.isManualNew -> "手动记账"
                draft.isNew && draft.isSimulated -> "确认测试账单"
                draft.isNew && candidate?.reviewRequired == false -> "识别成功 · 确认${paymentKindLabel(candidate.eventKind)}"
                draft.isNew -> "确认${paymentKindLabel(candidate?.eventKind.orEmpty())}账单"
                draft.isSimulated -> "编辑测试账单"
                else -> "编辑账单"
            }
            MaterialTheme(colorScheme = if (candidate != null) closureConfirmationPalette else MaterialTheme.colorScheme) {
            Surface(
                modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth().heightIn(max = compactHeight),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                shadowElevation = 8.dp,
            ) {
                Column {
                    Column(
                        modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ClosureReviewAccent()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                title,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            candidate?.let {
                                Text(
                                    "${it.channel} · ${paymentKindLabel(it.eventKind)}",
                                    modifier = Modifier.widthIn(max = 120.dp),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (candidate?.reviewRequired == true) {
                            Text("请核对收支方向和金额。", style = MaterialTheme.typography.bodySmall)
                        }
                        BillAmountRow(
                            amount = amount,
                            onAmountChange = { if (it.length <= 12) amount = it },
                            type = type,
                            repayment = repayment,
                            onTypeChange = { type = it },
                            selectableDirection = selectableDirection,
                            enabled = !saving,
                            amountError = triedSave && amountMinor == null,
                        )
                        if (triedSave && !directionValid) {
                            Text("请选择支出或收入。", color = MaterialTheme.colorScheme.error)
                        }
                        if (triedSave && amountMinor == null) {
                            Text(
                                "请输入大于 0 的金额，最多两位小数。",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        FundingAccountPicker(
                            accounts = walletAccounts,
                            selectedId = selectedWalletId,
                            selectedName = selectedWalletName,
                            inferred = !walletOverridden && defaultWalletId != null && selectedWalletId == defaultWalletId,
                            hint = walletCandidate?.let { payment ->
                                payment.walletSuggestionHint()?.let(::walletFundingCaption)?.let {
                                    if (payment.fundingHint.isEmpty()) "$it · 按支付渠道推荐" else it
                                }
                            },
                            state = walletState,
                            enabled = !saving,
                            onSelect = {
                                walletOverridden = true
                                walletOverrideId = it
                            },
                        )
                        if (repayment) {
                            Text(
                                if (selectedWallet != null) "还款用于恢复所选账户的可用额度。" else "将保留这笔还款记录。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else if (directionValid) {
                            BillCategoryRow(
                                categories = activeCategories,
                                selectedId = selectedCategory?.id,
                                legacyName = legacyName,
                                enabled = !saving,
                                onSelect = { id ->
                                    if (type == "INCOME") incomeCategoryId = id else expenseCategoryId = id
                                },
                                onManage = {
                                    focusManager.clearFocus()
                                    onManageCategories(type)
                                },
                            )
                        }
                        CompactBillField(
                            label = if (type == "INCOME") "来源" else "商户",
                            value = merchant,
                            onValueChange = { if (it.length <= 60) merchant = it },
                            enabled = !saving,
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            TextButton(
                                onClick = {
                                    if (detailsExpanded) focusManager.clearFocus()
                                    detailsExpanded = !detailsExpanded
                                },
                                enabled = !saving,
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                            ) {
                                val label = if (manual) "备注、方式与时间" else "备注"
                                Text(if (detailsExpanded) "收起 · $label" else label)
                            }
                            Row {
                                if (refundRemaining != null && refundRemaining > 0L) {
                                    TextButton(onClick = {
                                        focusManager.clearFocus()
                                        onRefund()
                                    }, enabled = !saving) { Text("退款", fontWeight = FontWeight.SemiBold) }
                                } else if (refundRemaining == 0L) {
                                    Text(
                                        "已全额退款",
                                        modifier = Modifier.align(Alignment.CenterVertically),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (draft.original != null) {
                                    TextButton(onClick = { confirmDelete = true }, enabled = !saving) {
                                        Text("删除", color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                        if (detailsExpanded) {
                            CompactBillField(
                                label = "备注",
                                value = note,
                                onValueChange = { if (it.length <= 200) note = it },
                                enabled = !saving,
                                maxLines = 3,
                            )
                            if (manual) {
                                CompactBillField(
                                    label = "收付款方式",
                                    value = channel,
                                    onValueChange = { if (it.length <= 30) channel = it },
                                    enabled = !saving,
                                )
                                EntryDateTime(paidAtMillis, enabled = !saving) { paidAtMillis = it }
                            }
                        }
                        if (saveError != null) {
                            Text(saveError, color = MaterialTheme.colorScheme.error)
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (candidate != null) {
                            TextButton(onClick = onIgnore, enabled = !saving, contentPadding = PaddingValues(6.dp)) {
                                Text("忽略", maxLines = 1)
                            }
                        }
                        TextButton(onClick = onDismiss, enabled = !saving, contentPadding = PaddingValues(6.dp)) {
                            Text("取消", maxLines = 1)
                        }
                        Button(
                            enabled = !saving && !walletMissing && !waitingForWallet,
                            shape = RoundedCornerShape(6.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = Color.White,
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            onClick = {
                                triedSave = true
                                amountMinor?.takeIf { directionValid }?.let {
                                    focusManager.clearFocus()
                                    onConfirm(
                                        it, if (repayment) "还款" else selectedCategory?.name ?: legacyName ?: "其他",
                                        merchant, note, type, channel, paidAtMillis, selectedWalletId, selectedWalletName,
                                        if (repayment) null else selectedCategory?.id
                                            ?: sameDirectionEntry?.categoryId?.takeIf { legacyName != null },
                                    )
                                }
                            },
                        ) { Text(if (saving) "保存中…" else "确认保存", maxLines = 1) }
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun BillAmountRow(
    amount: String,
    onAmountChange: (String) -> Unit,
    type: String,
    repayment: Boolean,
    onTypeChange: (String) -> Unit,
    selectableDirection: Boolean,
    enabled: Boolean,
    amountError: Boolean,
) {
    val fontScale = LocalConfiguration.current.fontScale
    val field: @Composable (Modifier) -> Unit = { modifier ->
        CompactBillField(
            label = "金额 ¥",
            value = amount,
            onValueChange = onAmountChange,
            enabled = enabled,
            modifier = modifier,
            keyboardType = KeyboardType.Decimal,
            isAmount = true,
            error = amountError,
        )
    }
    if (!selectableDirection) {
        field(Modifier.fillMaxWidth())
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= (232 * fontScale).dp) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                field(Modifier.weight(1f))
                BillDirectionPicker(type, repayment, enabled, onTypeChange)
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                field(Modifier.fillMaxWidth())
                BillDirectionPicker(type, repayment, enabled, onTypeChange)
            }
        }
    }
}

@Composable
private fun BillDirectionPicker(type: String, repayment: Boolean, enabled: Boolean, onChange: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val options = listOf("EXPENSE" to "支出", "INCOME" to (if (repayment) "还款" else "收入"))
    val shape = RoundedCornerShape(6.dp)
    Row(
        Modifier.clip(shape).background(colors.surfaceContainer).selectableGroup().padding(horizontal = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { (value, label) ->
            val selected = value == type
            Box(
                Modifier.widthIn(min = 44.dp).heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (selected) Color(LedgerVisual.accent) else Color.Transparent)
                    .selectable(selected, enabled = enabled, role = Role.RadioButton) { onChange(value) }
                    .padding(horizontal = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) Color(LedgerVisual.accentInk) else colors.onSurface,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun CompactBillField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier.fillMaxWidth(),
    keyboardType: KeyboardType = KeyboardType.Text,
    isAmount: Boolean = false,
    error: Boolean = false,
    maxLines: Int = 1,
) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(6.dp)
    val outline = when {
        error -> colors.error
        focused -> colors.primary
        else -> colors.outlineVariant
    }
    val valueStyle = if (isAmount) {
        MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
    } else {
        MaterialTheme.typography.bodyMedium
    }
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.onFocusChanged { focused = it.isFocused }.semantics { contentDescription = label },
        enabled = enabled,
        singleLine = maxLines == 1,
        maxLines = maxLines,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        textStyle = valueStyle.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        decorationBox = { innerTextField ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 44.dp).background(colors.surfaceContainerLow, shape)
                    .border(width = 1.dp, color = outline, shape = shape)
                    .padding(horizontal = 9.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                )
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) {
                        Text(
                            if (isAmount) "0.00" else "选填",
                            style = if (isAmount) valueStyle else MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    innerTextField()
                }
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BillCategoryRow(
    categories: List<LedgerCategory>,
    selectedId: String?,
    legacyName: String?,
    enabled: Boolean,
    onSelect: (String) -> Unit,
    onManage: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var expandedGroupId by rememberSaveable(categories.firstOrNull()?.type) { mutableStateOf<String?>(null) }
    val groups = groupLedgerCategories(categories, query)
    val expanded = groups.firstOrNull { it.group.id == expandedGroupId }
    val selected = categories.firstOrNull { it.id == selectedId }
    Column {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text("分类", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                (selected?.name ?: legacyName)?.let { name ->
                    Text(name, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
            }
            TextButton(onClick = {
                searching = !searching
                if (!searching) query = ""
            }, enabled = enabled) { Text(if (searching) "收起搜索" else "搜索") }
            TextButton(
                onClick = onManage,
                enabled = enabled,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
            ) { Text("编辑分类", style = MaterialTheme.typography.labelMedium) }
        }
        if (searching) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it.take(CATEGORY_NAME_MAX_LENGTH) },
                label = { Text("搜索分类") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                enabled = enabled,
            )
            if (groups.isEmpty()) Text("没有匹配的分类", style = MaterialTheme.typography.bodySmall)
        }
        if (query.isBlank()) {
            FlowRow(
                Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                groups.forEach { section ->
                    val group = section.group
                    BillCategoryTile(group.name, group.icon, group.id == expandedGroupId, enabled) {
                        expandedGroupId = if (expandedGroupId == group.id) null else group.id
                    }
                }
            }
        }
        val shownGroups = if (query.isNotBlank()) groups else listOfNotNull(expanded)
        shownGroups.forEach { section ->
            key(section.group.id) {
                Text(section.group.name, Modifier.padding(top = 6.dp, bottom = 3.dp),
                    style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                FlowRow(
                    Modifier.fillMaxWidth().selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    section.categories.forEach { category ->
                        BillCategoryTile(category.name, category.icon, category.id == selectedId, enabled) {
                            onSelect(category.id)
                            expandedGroupId = null
                            query = ""
                            searching = false
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BillCategoryTile(
    label: String,
    iconId: String,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(6.dp)
    val selection = if (selected) {
        Modifier.border(1.dp, Color(LedgerVisual.warningLine), shape)
    } else {
        Modifier
    }
    Column(
        Modifier.widthIn(min = 48.dp, max = 108.dp).heightIn(min = 48.dp).clip(shape)
            .background(if (selected) colors.primaryContainer else colors.surfaceContainerLow)
            .then(selection).selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 7.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CategoryGlyph(iconId, Modifier.size(17.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun FundingAccountPicker(
    accounts: List<WalletAccount>,
    selectedId: String?,
    selectedName: String?,
    inferred: Boolean,
    hint: String?,
    state: WalletState,
    enabled: Boolean,
    onSelect: (String?) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val selectedAccount = accounts.firstOrNull { it.id == selectedId }
    val selectedLabel = when {
        selectedName != null -> selectedName
        selectedId != null -> "账户不可用"
        else -> "不关联账户"
    }
    val caption = selectedAccount?.let(::walletPickerTileBalance)
    val colorScheme = MaterialTheme.colorScheme

    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Surface(
            onClick = {
                focusManager.clearFocus()
                expanded = !expanded
            },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(6.dp),
            color = colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, if (expanded) colorScheme.primary else colorScheme.outlineVariant),
        ) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("账户", style = MaterialTheme.typography.labelMedium, color = colorScheme.onSurfaceVariant)
                WalletAccountBadge(selectedAccount, Modifier.size(26.dp))
                Text(
                    selectedLabel,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (inferred) {
                    Text("已匹配", style = MaterialTheme.typography.labelSmall, color = colorScheme.onSurfaceVariant)
                }
                if (caption != null && !inferred) {
                    Text(
                        caption,
                        modifier = Modifier.widthIn(max = 88.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    if (expanded) "收起" else "更换",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (enabled) colorScheme.primary else colorScheme.onSurfaceVariant,
                )
            }
        }
        if (expanded) {
            FundingAccountGrid(accounts, selectedId, enabled) { id ->
                onSelect(id)
                expanded = false
            }
        }
        val description = when {
            state == WalletState.Loading -> "正在读取钱包账户…"
            state == WalletState.Error -> "无法读取钱包，仍可不关联账户保存。"
            selectedId != null && selectedName == null -> "请选择其他账户，或设为不关联。"
            hint != null && selectedId == null -> "识别到付款方式：$hint。可选择对应账户。"
            expanded && accounts.isEmpty() -> "添加钱包账户后可在此选择。"
            else -> null
        }
        description?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun FundingAccountGrid(
    accounts: List<WalletAccount>,
    selectedId: String?,
    enabled: Boolean,
    includeUnlinked: Boolean = true,
    onSelect: (String?) -> Unit,
) {
    val configuration = LocalConfiguration.current
    val columns = walletPickerColumns(configuration.screenWidthDp, configuration.fontScale)
    val sections = remember(accounts, columns) { walletPickerSections(accounts, columns) }
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        modifier = Modifier.fillMaxWidth().heightIn(max = 216.dp).selectableGroup(),
        contentPadding = PaddingValues(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        sections.forEach { (title, wallets) ->
            if (title != null) {
                item(key = "group:$title", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        title,
                        modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val visibleAccounts = if (includeUnlinked) wallets else wallets.filterNotNull()
            items(visibleAccounts, key = { if (it == null) "unlinked-wallet" else "wallet:${it.id}" }) { account ->
                FundingAccountTile(account, selected = account?.id == selectedId, enabled = enabled) {
                    onSelect(account?.id)
                }
            }
        }
    }
}

@Composable
private fun FundingAccountTile(
    account: WalletAccount?,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(6.dp)
    val tile = if (selected) {
        Modifier
            .background(colorScheme.primaryContainer)
            .border(1.dp, colorScheme.primary.copy(alpha = 0.5f), shape)
    } else {
        Modifier.background(colorScheme.surfaceContainerLow)
    }
    Column(
        Modifier.fillMaxWidth().heightIn(min = 84.dp).clip(shape).then(tile)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 2.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Box(Modifier.size(36.dp)) {
            WalletAccountBadge(account)
            if (selected) {
                val checkColor = colorScheme.onPrimary
                Canvas(
                    Modifier.align(Alignment.BottomEnd).size(14.dp)
                        .background(colorScheme.primary, CircleShape)
                        .border(1.dp, colorScheme.surface, CircleShape),
                ) {
                    val stroke = size.width * 0.10f
                    val a = Offset(size.width * 0.27f, size.height * 0.52f)
                    val b = Offset(size.width * 0.44f, size.height * 0.68f)
                    val c = Offset(size.width * 0.73f, size.height * 0.36f)
                    drawLine(checkColor, a, b, stroke, StrokeCap.Round)
                    drawLine(checkColor, b, c, stroke, StrokeCap.Round)
                }
            }
        }
        Text(
            account?.name ?: "不关联",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        account?.let {
            Text(
                walletPickerTileBalance(it),
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun EntryDateTime(paidAtMillis: Long, enabled: Boolean, onChange: (Long) -> Unit) {
    val context = LocalContext.current
    val local = Instant.ofEpochMilli(paidAtMillis).atZone(ZoneId.systemDefault())
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            "时间",
            modifier = Modifier.padding(start = 8.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(
            enabled = enabled,
            contentPadding = PaddingValues(horizontal = 5.dp),
            onClick = {
                DatePickerDialog(context, { _, year, month, day ->
                    val date = java.time.LocalDate.of(year, month + 1, day)
                    onChange(date.atTime(local.toLocalTime()).atZone(local.zone).toInstant().toEpochMilli())
                }, local.year, local.monthValue - 1, local.dayOfMonth).show()
            },
        ) { Text(local.toLocalDate().toString()) }
        TextButton(
            enabled = enabled,
            contentPadding = PaddingValues(horizontal = 5.dp),
            onClick = {
                TimePickerDialog(context, { _, hour, minutes ->
                    onChange(local.withHour(hour).withMinute(minutes).toInstant().toEpochMilli())
                }, local.hour, local.minute, true).show()
            },
        ) { Text(local.format(clockFormat)) }
    }
}

@Composable
private fun DrawLedgerIcon(icon: LedgerIcon, selected: Boolean) {
    val tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    if (icon == LedgerIcon.Bill || icon == LedgerIcon.Budget || icon == LedgerIcon.Profile || icon == LedgerIcon.Notifications) {
        CyberGlyph(when (icon) { LedgerIcon.Budget -> "budget"; LedgerIcon.Profile -> "profile"; LedgerIcon.Notifications -> "notification"; else -> "import" }, Modifier.size(22.dp), tint)
        return
    }
    Canvas(Modifier.size(22.dp)) {
        val unit = size.width / 24
        val pen = 1.7f * unit
        fun at(x: Int, y: Int) = Offset(x * unit, y * unit)
        fun line(x1: Int, y1: Int, x2: Int, y2: Int) =
            drawLine(tint, at(x1, y1), at(x2, y2), pen, StrokeCap.Round)

        when (icon) {
            LedgerIcon.Bill, LedgerIcon.Budget, LedgerIcon.Profile, LedgerIcon.Notifications -> Unit
            LedgerIcon.Home -> drawPath(
                Path().apply {
                    moveTo(3 * unit, 11 * unit)
                    lineTo(12 * unit, 4 * unit)
                    lineTo(21 * unit, 11 * unit)
                    lineTo(19 * unit, 11 * unit)
                    lineTo(19 * unit, 20 * unit)
                    lineTo(5 * unit, 20 * unit)
                    lineTo(5 * unit, 11 * unit)
                    close()
                },
                color = tint,
                style = Stroke(pen, cap = StrokeCap.Round),
            )
            LedgerIcon.Statistics -> {
                line(4, 20, 21, 20)
                line(7, 16, 7, 10)
                line(12, 16, 12, 5)
                line(17, 16, 17, 8)
            }
            LedgerIcon.Categories -> {
                for (x in listOf(4, 14)) {
                    for (y in listOf(4, 14)) {
                        drawRect(tint, at(x, y), Size(6 * unit, 6 * unit), style = Stroke(pen))
                    }
                }
            }
            LedgerIcon.Calendar -> {
                drawRect(tint, at(4, 5), Size(16 * unit, 15 * unit), style = Stroke(pen))
                line(4, 10, 20, 10)
                line(8, 3, 8, 7)
                line(16, 3, 16, 7)
                line(8, 15, 11, 15)
            }
            LedgerIcon.Wallet -> {
                drawRect(tint, at(3, 6), Size(18 * unit, 13 * unit), style = Stroke(pen))
                line(4, 10, 20, 10)
                line(15, 15, 19, 15)
            }
            LedgerIcon.Settings -> {
                line(4, 7, 20, 7)
                line(4, 12, 20, 12)
                line(4, 17, 20, 17)
                drawCircle(tint, 2.2f * unit, at(9, 7))
                drawCircle(tint, 2.2f * unit, at(15, 12))
                drawCircle(tint, 2.2f * unit, at(10, 17))
            }
            LedgerIcon.Back -> {
                line(5, 12, 20, 12)
                line(5, 12, 11, 6)
                line(5, 12, 11, 18)
            }
        }
    }
}
