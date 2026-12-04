package com.smartledger.prototype

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.math.BigInteger
import java.util.UUID
import kotlinx.coroutines.launch

@Composable
internal fun WalletScreen(
    viewModel: WalletViewModel,
    history: LedgerHistory,
    categories: List<LedgerCategory>,
    onRetryBills: () -> Unit,
    onOpenBill: (LedgerEntry) -> Unit,
    onExit: () -> Unit,
) {
    var overview by rememberSaveable { mutableStateOf(false) }
    var draftId by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var selectedAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val state = viewModel.state
    val selectedAccount = (state as? WalletState.Ready)?.accounts?.firstOrNull { it.id == selectedAccountId }
    val backToAccounts = {
        overview = false
        selectedAccountId = null
    }
    val nested = overview || selectedAccountId != null

    BackHandler(enabled = nested) { backToAccounts() }
    LaunchedEffect(state, selectedAccountId) {
        if (state is WalletState.Ready && selectedAccountId != null && selectedAccount == null) backToAccounts()
    }

    Column(Modifier.fillMaxSize()) {
        LedgerTopBar(
            title = if (selectedAccountId != null) "账户账单" else "",
            onBack = if (nested) backToAccounts else onExit,
            padStatusBar = false,
        ) {
            if (selectedAccount != null) {
                TextButton(onClick = {
                    viewModel.clearOperationError()
                    editing = true
                    draftId = selectedAccount.id
                }) { Text("编辑账户") }
            }
        }
        when (state) {
            WalletState.Loading -> WalletStateMessage(
                heading = if (overview) "资产总览" else if (nested) "账户账单" else "钱包",
                message = "正在读取账户…",
                loading = true,
            )
            WalletState.Error -> WalletStateMessage(
                heading = if (overview) "资产总览" else if (nested) "账户账单" else "钱包",
                message = "未能读取账户。",
                onRetry = viewModel::reload,
            )
            is WalletState.Ready -> {
                when {
                    selectedAccount != null -> key(selectedAccount.id) {
                        WalletAccountActivity(selectedAccount, history, categories, onRetryBills, onOpenBill)
                    }
                    overview -> WalletOverview(accounts = state.accounts)
                    else -> WalletAccounts(
                        accounts = state.accounts,
                        listState = listState,
                        onOverview = { overview = true },
                        onAdd = {
                            viewModel.clearOperationError()
                            editing = false
                            draftId = UUID.randomUUID().toString()
                        },
                        onOpenAccount = { account -> selectedAccountId = account.id },
                    )
                }

                draftId?.let { id ->
                    val account = state.accounts.firstOrNull { it.id == id }
                    if (!editing || account != null) {
                        key(id) {
                            WalletAccountEditor(
                                id = id,
                                account = account,
                                editing = editing,
                                viewModel = viewModel,
                                onClose = {
                                    viewModel.clearOperationError()
                                    draftId = null
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WalletStateMessage(
    heading: String,
    message: String,
    loading: Boolean = false,
    onRetry: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(heading, style = MaterialTheme.typography.headlineMedium)
        if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (onRetry != null) OutlinedButton(onClick = onRetry) { Text("重新读取") }
    }
}

@Composable
private fun WalletAccounts(
    accounts: List<WalletAccount>,
    listState: LazyListState,
    onOverview: () -> Unit,
    onAdd: () -> Unit,
    onOpenAccount: (WalletAccount) -> Unit,
) {
    val byGroup = remember(accounts) { accounts.groupBy { WalletKinds.find(it.kind)?.group } }
    val totals = remember(accounts) { walletTotals(accounts) }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, top = 20.dp, end = 20.dp, bottom = 24.dp),
    ) {
        item("heading") {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "钱包",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Button(onClick = onAdd) { Text("添加账户") }
                }
                Card(
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    onClick = onOverview,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                ) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("总资产", style = MaterialTheme.typography.labelLarge)
                            Text(
                                "资产总览",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Text(
                            formatWalletAmount(totals.assets),
                            style = MaterialTheme.typography.headlineLarge.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.SemiBold,
                        )
                        HorizontalDivider(Modifier.padding(vertical = 8.dp))
                        WalletTotalRow(if (totals.creditAccountsWithUnknownDebt > 0) "总负债（已知）" else "总负债", totals.totalDebts.negate())
                        WalletTotalRow(if (totals.creditAccountsWithUnknownDebt > 0) "净资产（待补全）" else "净资产", totals.netAssets, emphasized = true)
                        UnknownCreditDebtNotice(totals.creditAccountsWithUnknownDebt)
                    }
                }
            }
        }

        if (accounts.isEmpty()) {
            item("empty") {
                Text(
                    "添加账户后，可以查看资金余额和可用额度。",
                    modifier = Modifier.padding(top = 18.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        for (group in WalletGroup.entries) {
            val entries = byGroup[group].orEmpty()
            if (entries.isEmpty()) continue
            item("group-" + group.name) {
                Text(
                    group.label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 22.dp, bottom = 9.dp, start = 2.dp),
                )
            }
            itemsIndexed(entries, key = { _, account -> "account-" + account.id }) { index, account ->
                WalletAccountRow(
                    account = account,
                    group = group,
                    first = index == 0,
                    last = index == entries.lastIndex,
                    onClick = { onOpenAccount(account) },
                )
            }
        }
    }
}

@Composable
private fun WalletAccountRow(
    account: WalletAccount,
    group: WalletGroup,
    first: Boolean,
    last: Boolean,
    onClick: () -> Unit,
) {
    val funds = group == WalletGroup.FUNDS
    val amount = when {
        group.usesCreditLimit -> account.creditDebtMinor()?.negate()
        funds -> BigInteger.valueOf(account.amountMinor)
        else -> BigInteger.valueOf(account.amountMinor).negate()
    }
    val amountLabel = when {
        group.usesCreditLimit -> "未还欠款"
        funds -> "余额"
        else -> "欠款"
    }

    val amountText = amount?.let(::formatWalletAmount) ?: "待补全"
    val amountStyle = if (amountText.length > 14) MaterialTheme.typography.bodyMedium
        else MaterialTheme.typography.titleMedium
    val shape = when {
        first && last -> RoundedCornerShape(10.dp)
        first -> RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)
        last -> RoundedCornerShape(bottomStart = 10.dp, bottomEnd = 10.dp)
        else -> RectangleShape
    }
    Card(
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WalletAccountBadge(account = account)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    account.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    WalletKinds.find(account.kind)?.label.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    amountText,
                    style = amountStyle.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.End,
                    color = when {
                        amount == null -> MaterialTheme.colorScheme.onSurfaceVariant
                        group == WalletGroup.OTHER_DEBT || amount.signum() < 0 -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                )
                Text(
                    amountLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (group.usesCreditLimit) {
                    Text(
                        account.availableCreditMinor?.let {
                            val label = if (account.totalCreditLimitMinor == null) "原额度" else "可用额度"
                            "$label ${formatWalletAmount(BigInteger.valueOf(it))}"
                        } ?: "额度待填写",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (amount == null || account.totalCreditLimitMinor == null) Text(
                        "点击补充总额度和已用额度",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
        if (!last) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 64.dp, end = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f),
            )
        }
    }
}

@Composable
private fun WalletOverview(accounts: List<WalletAccount>) {
    val totals = remember(accounts) { walletTotals(accounts) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item("overview-heading") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("资产总览", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
            }
        }
        item("net-assets") {
            Card(
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(if (totals.creditAccountsWithUnknownDebt > 0) "净资产（待补全）" else "净资产", style = MaterialTheme.typography.labelLarge)
                    Text(
                        formatWalletAmount(totals.netAssets),
                        style = MaterialTheme.typography.headlineLarge.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text("总资产 − 总负债（普通、分期及信用账户已登记欠款）", style = MaterialTheme.typography.bodySmall)
                    UnknownCreditDebtNotice(totals.creditAccountsWithUnknownDebt)
                }
            }
        }
        item("assets") {
            Card(
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                WalletTotalRow("总资产", totals.assets, emphasized = true)
            }
        }
        item("credit") {
            Card(
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column {
                    WalletTotalRow("已登记可用额度", totals.availableCredit, emphasized = true)
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    WalletTotalRow("信用卡可用额度", totals.creditCardsAvailable)
                    WalletTotalRow("花呗与月付可用额度", totals.payLaterAvailable)
                    if (totals.creditAccountsNeedingSetup > 0) {
                        Text(
                            "还有 ${totals.creditAccountsNeedingSetup} 个账户待填写额度。",
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        item("debts") {
            Card(
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column {
                    WalletTotalRow(if (totals.creditAccountsWithUnknownDebt > 0) "总负债（已知）" else "总负债", totals.totalDebts.negate(), emphasized = true)
                    WalletTotalRow("普通债务", totals.ordinaryDebts.negate())
                    WalletTotalRow("分期债务", totals.installmentDebts.negate())
                    WalletTotalRow(if (totals.creditAccountsWithUnknownDebt > 0) "信用卡未还（已知）" else "信用卡未还", totals.creditCardDebts.negate())
                    WalletTotalRow(if (totals.creditAccountsWithUnknownDebt > 0) "花呗与月付未还（已知）" else "花呗与月付未还", totals.payLaterDebts.negate())
                    Column(Modifier.padding(16.dp)) {
                        UnknownCreditDebtNotice(totals.creditAccountsWithUnknownDebt)
                        Text("总额度和可用额度不计入资产。负债按已用额度显示为负数；请按平台账单补全总额度和已用额度。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun UnknownCreditDebtNotice(count: Int) {
    if (count > 0) Text(
        "有$count 个信用账户的欠款信息待补全；负债和净资产暂按已知金额汇总，请点击相应账户补充。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun WalletTotalRow(label: String, amount: BigInteger, emphasized: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val style = if (emphasized) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium
        Text(label, modifier = Modifier.weight(1f), style = style)
        Text(
            formatWalletAmount(amount),
            modifier = Modifier.weight(1f),
            style = style.copy(fontFeatureSettings = "tnum"),
            fontWeight = if (emphasized) FontWeight.SemiBold else null,
            textAlign = TextAlign.End,
        )
    }
}

@Composable
private fun WalletAccountEditor(
    id: String,
    account: WalletAccount?,
    editing: Boolean,
    viewModel: WalletViewModel,
    onClose: () -> Unit,
) {
    val originalKind = account?.let { WalletKinds.find(it.kind) }
    val creditAccount = originalKind?.group?.usesCreditLimit
    val originalAvailableCredit by rememberSaveable { mutableStateOf(account?.availableCreditMinor) }
    val originalTotalCredit by rememberSaveable { mutableStateOf(account?.totalCreditLimitMinor) }
    val originalBalance by rememberSaveable { mutableStateOf(account?.amountMinor) }
    var name by rememberSaveable { mutableStateOf(account?.name.orEmpty()) }
    var kind by rememberSaveable { mutableStateOf(account?.kind ?: "CASH") }
    var amount by rememberSaveable {
        val openingAmount = if (creditAccount == true) originalTotalCredit ?: originalAvailableCredit else originalBalance
        mutableStateOf(openingAmount?.let { formatWalletAmount(BigInteger.valueOf(it)).replace("¥", "") }.orEmpty())
    }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var usedCredit by rememberSaveable {
        mutableStateOf(account?.creditDebtMinor()?.let(::formatWalletAmount)?.replace("¥", "").orEmpty())
    }
    var typeExpanded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val saving = viewModel.saving
    val error = viewModel.operationError
    val destructiveColor = if (saving) {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    } else {
        MaterialTheme.colorScheme.error
    }

    val cancelDelete = {
        viewModel.clearOperationError()
        confirmDelete = false
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { if (!saving) cancelDelete() },
            shape = RoundedCornerShape(10.dp),
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("删除账户？", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("「" + (account?.name ?: name) + "」将从钱包移除，资产总览也会随之更新。")
                    WalletOperationError(error)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            if (viewModel.deleteAccount(id)) onClose()
                        }
                    },
                    enabled = !saving,
                ) {
                    Text(if (saving) "正在删除…" else "确认删除", color = destructiveColor)
                }
            },
            dismissButton = { TextButton(onClick = cancelDelete, enabled = !saving) { Text("取消") } },
        )
        return
    }

    val selected = WalletKinds.find(kind)
    val usesCreditLimit = selected?.group?.usesCreditLimit == true
    val allowedTypes = WalletKinds.values.filter { creditAccount == null || it.group.usesCreditLimit == creditAccount }
    AlertDialog(
        onDismissRequest = { if (!saving) onClose() },
        shape = RoundedCornerShape(10.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(if (editing) "编辑账户" else "添加账户", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        viewModel.clearOperationError()
                    },
                    label = { Text("账户名称") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = !saving,
                )
                Column {
                    OutlinedButton(
                        onClick = { typeExpanded = true },
                        enabled = !saving,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("账户类型 · " + (selected?.label ?: "请选择"))
                    }
                    DropdownMenu(expanded = typeExpanded, onDismissRequest = { typeExpanded = false }) {
                        allowedTypes.forEach { item ->
                            DropdownMenuItem(
                                text = { Text(item.label) },
                                onClick = {
                                    kind = item.code
                                    typeExpanded = false
                                    viewModel.clearOperationError()
                                },
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = amount,
                    onValueChange = {
                        amount = it
                        viewModel.clearOperationError()
                    },
                    label = {
                        Text(
                            when {
                                usesCreditLimit -> "总额度（元）"
                                selected?.group == WalletGroup.FUNDS -> "余额（元）"
                                else -> "欠款（元）"
                            },
                        )
                    },
                    supportingText = {
                        Text(if (usesCreditLimit) "原来填写的额度按总额度预填，请按平台账单核对。" else "可填 0，最多两位小数。")
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Decimal,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = !saving,
                )
                if (usesCreditLimit) {
                    OutlinedTextField(
                        value = usedCredit,
                        onValueChange = { usedCredit = it; viewModel.clearOperationError() },
                        label = { Text("已用额度（元）") },
                        supportingText = { Text("没有欠款请填写0；未填写时不会当作零负债。") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !saving,
                    )
                    val totalMinor = parseAvailableCredit(amount)?.takeIf { it >= 0L }
                    val usedMinor = parseAvailableCredit(usedCredit)?.takeIf { it >= 0L }
                    if (usedMinor != null) Text(
                        "计入负债 ${formatWalletAmount(BigInteger.valueOf(usedMinor).negate())}",
                        color = if (usedMinor > 0L) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (totalMinor != null && usedMinor != null) Text(
                        "可用额度 ${formatWalletAmount(BigInteger.valueOf(totalMinor).subtract(BigInteger.valueOf(usedMinor)))}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text("可用额度按总额度减去已用额度计算；确认支出、退款或账户还款后会相应更新。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (account != null && creditAccount == true && originalTotalCredit == null) {
                    Text(
                        "此账户尚未登记总额度和已用额度，请补全后保存；已有账单保持不变。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                WalletOperationError(error)
                if (editing) {
                    TextButton(
                        onClick = {
                            viewModel.clearOperationError()
                            confirmDelete = true
                        },
                        enabled = !saving,
                    ) {
                        Text("删除账户", color = destructiveColor)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    scope.launch {
                        if (viewModel.saveAccount(id, editing, name, kind, amount, originalBalance, originalAvailableCredit,
                                usedCredit = if (usesCreditLimit) usedCredit else "", originalTotalCredit = originalTotalCredit)) {
                            onClose()
                        }
                    }
                },
                enabled = !saving,
            ) { Text(if (saving) "正在保存…" else "保存") }
        },
        dismissButton = { TextButton(onClick = onClose, enabled = !saving) { Text("取消") } },
    )
}

@Composable
private fun WalletOperationError(error: String?) {
    if (error != null) {
        Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}
