package com.smartledger.prototype

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val importPreviewTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

@Composable
internal fun LedgerImportScreen(categories: List<LedgerCategory>, onImported: () -> Unit = {}, onCommittingChanged: (Boolean) -> Unit = {}) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf<LedgerImportPreview?>(null) }
    var fileName by remember { mutableStateOf("") }
    var reading by remember { mutableStateOf(false) }
    var committing by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<LedgerImportResult?>(null) }
    var confirmation by remember { mutableStateOf(false) }
    val working = reading || committing
    DisposableEffect(Unit) { onDispose { onCommittingChanged(false) } }
    BackHandler(enabled = committing) { /* The atomic write finishes before leaving via system Back. */ }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !working) {
            reading = true; failure = null; result = null; preview = null
            scope.launch {
                try {
                    val loaded = withContext(Dispatchers.IO) {
                        importDisplayName(context, uri) to parseLedgerImport(readImportBytes(context, uri))
                    }
                    fileName = loaded.first; preview = loaded.second
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (invalid: LedgerImportException) { failure = invalid.message }
                catch (_: Exception) { failure = "无法读取 CSV，请确认文件可访问、未加密且未损坏。" }
                finally { reading = false }
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            ImportPanel {
                Text("从 CSV 导入账单", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("支持 Yuukachan 导出、微信、支付宝及通用模板 CSV。先预览，确认后再写入。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("UTF-8 / GB18030 · 最大 5 MB · 最多 5000 行。暂不支持 XLS / XLSX、加密文件或 PDF。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = {
                    failure = null
                    try { picker.launch(arrayOf("text/*", "application/csv", "application/vnd.ms-excel", "application/octet-stream")) }
                    catch (_: RuntimeException) { failure = "无法打开系统文件选择器。" }
                }, enabled = !working, modifier = Modifier.fillMaxWidth()) { Text(if (reading) "正在读取…" else "选择 CSV 文件") }
                if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        item {
            Text("导入边界", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("导入记录不自动关联资金账户，不会重复扣减信用额度。非成功交易、内部互转、充值提现和无法关联原单的退款行会明确跳过。既有账单不会被覆盖。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("相同交易号重复导入会跳过；无交易号且内容相同的记录无法区分，会保守跳过。Yuukachan 导出只含日期，导入时间为当日 00:00。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        failure?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
        result?.let { summary ->
            item {
                ImportPanel {
                    Text("导入完成", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    Text("已保存 ${summary.imported} 笔，已有或疑似重复 ${summary.duplicates} 笔未导入。")
                    Text("可在账单与统计中查看；预算使用实际保存的支出自动更新。", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
            items(summary.issues, key = { "result-${it.line}-${it.reason}" }) { issue -> ImportIssueRow(issue) }
        }
        val current = preview
        if (current != null && result == null) {
            item {
                ImportPanel {
                    Text(fileName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("${current.format.label} · ${current.encoding}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("可导入 ${current.rows.size} 笔 · 无效或跳过 ${current.issues.size} 行 · 汇总行 ${current.ignoredSummaries} 行不导入")
                    Text("下面是写入前预览。确认时还会检查本机已有账单和分类。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = { confirmation = true }, enabled = current.rows.isNotEmpty() && !working, modifier = Modifier.fillMaxWidth()) { Text(if (committing) "正在导入…" else "确认导入 ${current.rows.size} 笔有效记录") }
                    TextButton(onClick = { preview = null; fileName = "" }, enabled = !working) { Text("取消本次导入") }
                }
            }
            if (current.issues.isNotEmpty()) {
                item { Text("不会导入的行与原因", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
                items(current.issues, key = { "issue-${it.line}" }) { issue -> ImportIssueRow(issue) }
            }
            item { Text("有效账单预览", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
            items(current.rows, key = { it.id }) { row ->
                ImportPanel {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("第 ${row.line} 行 · ${if (row.type == "INCOME") "收入" else "支出"}", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                        Text("¥${formatAmountMinor(row.amountMinor)}", color = if (row.type == "INCOME") MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    }
                    Text(row.merchant.ifBlank { "未提供商户或来源" }, style = MaterialTheme.typography.bodyMedium)
                    val category = row.category.ifBlank { chooseLedgerCategory(categories, row.type, row.merchant)?.name ?: "其他" }
                    val time = Instant.ofEpochMilli(row.paidAtMillis).atZone(ZoneId.systemDefault()).format(importPreviewTime)
                    Text("$time${if (row.dateOnly) "（文件仅含日期）" else ""} · $category · ${row.channel}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    if (row.note.isNotBlank()) Text(row.note, style = MaterialTheme.typography.bodySmall)
                    if (row.originalAccount.isNotBlank()) Text("文件账户：${row.originalAccount}（仅预览，不关联钱包）", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        if (preview == null && !working && result == null) {
            item {
                ImportPanel {
                    Text("通用 CSV 表头", fontWeight = FontWeight.Bold)
                    Text("日期,收支方向,金额,分类,商户,渠道,备注", style = MaterialTheme.typography.bodySmall)
                    Text("示例：2026-12-04 12:00:00,支出,36.80,餐饮,食堂,现金,午餐", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("收支方向填写“收入”或“支出”，金额为正数。日期支持 yyyy-MM-dd 或 yyyy-MM-dd HH:mm:ss。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    if (confirmation && preview != null) {
        AlertDialog(onDismissRequest = { if (!committing) confirmation = false }, title = { Text("确认导入账单？") }, text = {
            Text("仅写入预览中 ${preview!!.rows.size} 笔有效记录；文件中的其他行不导入。写入时会再次跳过已有或疑似重复账单。所有新账单一起提交，失败会回滚，不覆盖现有数据。")
        }, confirmButton = {
            TextButton(enabled = !committing, onClick = {
                val accepted = preview ?: return@TextButton
                confirmation = false; committing = true; onCommittingChanged(true); failure = null
                scope.launch {
                    try {
                        result = withContext(Dispatchers.IO) { LedgerDatabase.get(context).commitLedgerImport(accepted.rows) }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { failure = "导入未完成，本批次新账单已回滚。请重新预览后重试。" }
                    finally { committing = false; onCommittingChanged(false) }
                    if (result != null) runCatching { onImported() }
                }
            }) { Text("确认导入") }
        }, dismissButton = { TextButton(enabled = !committing, onClick = { confirmation = false }) { Text("返回预览") } })
    }
}

@Composable
private fun ImportPanel(content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
private fun ImportIssueRow(issue: LedgerImportIssue) {
    Text("第 ${issue.line} 行：${issue.reason}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

private fun importDisplayName(context: Context, uri: Uri): String =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0)?.take(120) else null
    } ?: "所选 CSV"

private fun readImportBytes(context: Context, uri: Uri): ByteArray {
    val input = context.contentResolver.openInputStream(uri) ?: throw LedgerImportException("无法打开文件。")
    return input.use {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = it.read(buffer)
            if (count < 0) break
            if (count == 0) continue
            if (output.size() + count > MAX_IMPORT_BYTES) throw LedgerImportException("CSV 文件不能超过 5 MB。")
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    }
}
