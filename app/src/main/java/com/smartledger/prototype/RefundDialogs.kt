package com.smartledger.prototype

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val refundDateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)

@Composable
internal fun NewRefundDialog(
    original: LedgerEntry,
    remaining: Long,
    saving: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onSave: (Long, String, Long) -> Unit,
) {
    var amount by rememberSaveable { mutableStateOf(formatAmountMinor(remaining)) }
    var note by rememberSaveable { mutableStateOf("") }
    var paidAt by rememberSaveable {
        mutableStateOf(maxOf(System.currentTimeMillis(), original.paidAtMillis))
    }
    val parsedAmount = parseAmountMinor(amount)
    val validAmount = parsedAmount?.takeIf { it <= remaining }
    val amountError = amount.isNotEmpty() && validAmount == null
    val displayName = original.merchant.ifBlank { original.category }
    val title = if (original.type == "EXPENSE") "记录退款" else "记录退还款项"

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        shape = RoundedCornerShape(10.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    listOf(displayName, "原账单 ¥${formatAmountMinor(original.amountMinor)}")
                        .filter(String::isNotBlank).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "还可记录 ¥${formatAmountMinor(remaining)}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                CompactBillField(
                    label = "退款金额",
                    value = amount,
                    onValueChange = { if (it.length <= 12) amount = it },
                    enabled = !saving,
                    keyboardType = KeyboardType.Decimal,
                    isAmount = true,
                    error = amountError,
                )
                if (amountError) {
                    Text(
                        if (parsedAmount == null) "请输入大于零的金额，最多两位小数。" else "金额超过剩余可退金额。",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                CompactBillField(
                    label = "备注（可选）",
                    value = note,
                    onValueChange = { if (it.length <= 200) note = it },
                    enabled = !saving,
                    maxLines = 3,
                )
                EntryDateTime(paidAt, enabled = !saving) { paidAt = it }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(
                enabled = !saving && validAmount != null,
                shape = RoundedCornerShape(10.dp),
                onClick = { validAmount?.let { onSave(it, note, paidAt) } },
            ) { Text(if (saving) "保存中…" else "保存退款记录") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !saving) { Text("返回账单") }
        },
    )
}

@Composable
internal fun RefundRecordDialog(
    entry: LedgerEntry,
    original: LedgerEntry?,
    saving: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
) {
    var deleting by rememberSaveable { mutableStateOf(false) }
    val direction = if (entry.type == "INCOME") "收到退款" else "退还款项"
    val paidAt = Instant.ofEpochMilli(entry.paidAtMillis).atZone(ZoneId.systemDefault()).format(refundDateFormat)

    AlertDialog(
        onDismissRequest = {
            if (!saving) {
                if (deleting) deleting = false else onDismiss()
            }
        },
        shape = RoundedCornerShape(10.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(if (deleting) "删除退款记录？" else "退款订单") },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                if (deleting) {
                    Text("这笔退款将从账单移除，并恢复相应的可退金额。")
                } else {
                    Text(
                        "$direction · ¥${formatAmountMinor(entry.amountMinor)}",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    original?.let {
                        val originalName = it.merchant.ifBlank { it.category }
                        Text(
                            listOf(originalName, "原账单 ¥${formatAmountMinor(it.amountMinor)}")
                                .filter(String::isNotBlank).joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Text(paidAt, style = MaterialTheme.typography.bodySmall)
                    entry.walletAccountName?.takeIf(String::isNotBlank)?.let { Text(it) }
                    if (entry.note.isNotBlank()) Text(entry.note)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !saving,
                onClick = { if (deleting) onDelete() else onDismiss() },
            ) {
                if (deleting) Text("确认删除", color = MaterialTheme.colorScheme.error) else Text("关闭")
            }
        },
        dismissButton = {
            TextButton(
                enabled = !saving,
                onClick = { deleting = !deleting },
            ) { Text(if (deleting) "返回" else "删除记录") }
        },
    )
}

