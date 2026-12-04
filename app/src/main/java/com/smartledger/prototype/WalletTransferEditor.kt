package com.smartledger.prototype

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private enum class TransferSide(val label: String) { From("转出"), To("转入") }

@Composable
internal fun WalletTransferEditor(
    original: LedgerEntry?,
    walletState: WalletState,
    saving: Boolean,
    saveError: String?,
    onDismiss: () -> Unit,
    onSave: (String, String, Long, String, Long) -> Unit,
    onDelete: () -> Unit,
    onOpenWallet: () -> Unit,
) {
    var fromId by rememberSaveable { mutableStateOf(original?.walletAccountId) }
    var toId by rememberSaveable { mutableStateOf(original?.transferToAccountId) }
    var amount by rememberSaveable { mutableStateOf(original?.let { formatAmountMinor(it.amountMinor) }.orEmpty()) }
    var note by rememberSaveable { mutableStateOf(original?.note.orEmpty()) }
    var paidAt by rememberSaveable { mutableStateOf(original?.paidAtMillis ?: System.currentTimeMillis()) }
    var picking by rememberSaveable { mutableStateOf<TransferSide?>(null) }
    var details by rememberSaveable { mutableStateOf(original?.note?.isNotBlank() == true) }
    var askingDelete by rememberSaveable { mutableStateOf(false) }
    val accounts = (walletState as? WalletState.Ready)?.accounts.orEmpty().filter { it.canTransfer() }
    val from = accounts.firstOrNull { it.id == fromId }
    val to = accounts.firstOrNull { it.id == toId }
    val amountMinor = parseWalletAmount(amount)?.takeIf { it > 0 }
    val colors = MaterialTheme.colorScheme

    if (askingDelete) {
        AlertDialog(
            onDismissRequest = { if (!saving) askingDelete = false },
            shape = RoundedCornerShape(10.dp),
            containerColor = colors.surface,
            title = { Text("删除这笔转账？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("删除后将冲回这笔转账对两个账户的调整。")
                    saveError?.let { Text(it, color = colors.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = onDelete, enabled = !saving) {
                    Text("确认删除", color = colors.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { askingDelete = false }, enabled = !saving) { Text("返回编辑") }
            },
        )
        return
    }

    val close = if (picking == null) onDismiss else ({ picking = null })
    Dialog(onDismissRequest = { if (!saving) close() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(
            Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 14.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth().heightIn(max = minOf(540.dp, maxHeight * 0.86f)),
                color = colors.surface,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, colors.primary.copy(alpha = .55f)),
            ) {
                Column {
                    Column(
                        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            if (original == null) "账户转账" else "编辑转账",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        TransferAccountRow(TransferSide.From, from, picking, !saving) {
                            picking = if (picking == TransferSide.From) null else TransferSide.From
                        }
                        TransferAccountRow(TransferSide.To, to, picking, !saving) {
                            picking = if (picking == TransferSide.To) null else TransferSide.To
                        }
                        when {
                            walletState == WalletState.Loading -> Text("正在读取钱包账户…")
                            walletState == WalletState.Error -> Text("无法读取钱包账户。", color = colors.error)
                            accounts.size < 2 -> Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "转账需要两个可用账户。",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                TextButton(onClick = onOpenWallet, enabled = !saving) { Text("去钱包") }
                            }
                            picking != null -> {
                                val choosingFrom = picking == TransferSide.From
                                val unavailableId = if (choosingFrom) toId else fromId
                                FundingAccountGrid(
                                    accounts = accounts.filter { it.id != unavailableId },
                                    selectedId = if (choosingFrom) fromId else toId,
                                    enabled = !saving,
                                    includeUnlinked = false,
                                ) { id ->
                                    if (choosingFrom) fromId = id else toId = id
                                    picking = null
                                }
                            }
                        }
                        CompactBillField(
                            label = "金额",
                            value = amount,
                            onValueChange = { if (it.length <= 17) amount = it },
                            enabled = !saving,
                            keyboardType = KeyboardType.Decimal,
                            isAmount = true,
                            error = amount.isNotBlank() && amountMinor == null,
                        )
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            TextButton(
                                onClick = { details = !details },
                                enabled = !saving,
                                contentPadding = PaddingValues(horizontal = 4.dp),
                            ) { Text(if (details) "收起备注和时间" else "备注和时间") }
                            if (original != null) TextButton(onClick = { askingDelete = true }, enabled = !saving) {
                                Text("删除", color = colors.error)
                            }
                        }
                        if (details) {
                            CompactBillField(
                                label = "备注",
                                value = note,
                                onValueChange = { if (it.length <= 200) note = it },
                                enabled = !saving,
                            )
                            EntryDateTime(paidAt, enabled = !saving) { paidAt = it }
                        }
                        saveError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.error) }
                    }
                    HorizontalDivider(color = colors.outlineVariant)
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    ) {
                        TextButton(onClick = onDismiss, enabled = !saving) { Text("取消") }
                        Button(
                            onClick = {
                                if (from != null && to != null && amountMinor != null) {
                                    onSave(from.id, to.id, amountMinor, note, paidAt)
                                }
                            },
                            enabled = from != null && to != null && from.id != to.id && amountMinor != null && !saving,
                            shape = RoundedCornerShape(10.dp),
                        ) { Text(if (saving) "保存中…" else "确认转账") }
                    }
                }
            }
        }
    }
}

@Composable
private fun TransferAccountRow(
    side: TransferSide,
    account: WalletAccount?,
    picking: TransferSide?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val active = picking == side
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
        color = if (active) colors.primaryContainer else colors.surfaceContainerLow,
        border = BorderStroke(1.dp, if (active) colors.primary else colors.outlineVariant),
    ) {
        Row(
            Modifier.heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(side.label, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            if (account != null) {
                Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
                    WalletAccountBadge(account, Modifier.size(26.dp))
                }
            }
            Text(
                account?.name ?: "选择账户",
                Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            account?.let {
                Text(
                    walletPickerTileBalance(it),
                    Modifier.widthIn(max = 92.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

