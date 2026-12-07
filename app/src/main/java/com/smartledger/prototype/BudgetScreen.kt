package com.smartledger.prototype

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

@Composable
internal fun BudgetScreen(history: LedgerHistory, categories: List<LedgerCategory>, today: LocalDate) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var retry by rememberSaveable { mutableIntStateOf(0) }
    val flow = remember(context, retry) { context.observeMonthlyBudgets() }
    val state by flow.collectAsState(initial = BudgetLoadState.Loading)
    var monthText by rememberSaveable { mutableStateOf(YearMonth.from(today).toString()) }
    val month = YearMonth.parse(monthText)
    val allBudgets = (state as? BudgetLoadState.Ready)?.budgets.orEmpty()
    val budgets = allBudgets.filter { it.month == month }
    val total = budgets.firstOrNull { it.categoryId == null }
    val expenseCategories = categories.filter { it.type == "EXPENSE" }
    val zone = ZoneId.systemDefault()
    val spends = remember(history, categories, zone) {
        (history as? LedgerHistory.Loaded)?.entries.orEmpty().map { entry ->
            BudgetSpend(
                month = YearMonth.from(Instant.ofEpochMilli(entry.paidAtMillis).atZone(zone)),
                amountMinor = entry.amountMinor, type = entry.type, source = entry.source,
                currency = entry.currency, categoryId = categoryForEntry(categories, entry)?.id ?: entry.categoryId,
            )
        }
    }
    val totalUsage = remember(spends, month) { budgetUsage(spends, month, null) }
    val historyReady = history is LedgerHistory.Loaded
    val ready = state is BudgetLoadState.Ready
    var editorKey by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteKey by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var operationError by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    fun findRecord(key: String): MonthlyBudget? = if (key == "total") total
        else budgets.firstOrNull { it.categoryId == key.removePrefix("category:") }
    fun openEditor(key: String) { operationError = null; editorKey = key }

    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { monthText = month.minusMonths(1).toString() }, enabled = !busy && month > YearMonth.of(1, 1),
                    contentPadding = PaddingValues(horizontal = 12.dp)) { Text("上月") }
                Text("${month.year}年${month.monthValue}月", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                OutlinedButton(onClick = { monthText = month.plusMonths(1).toString() }, enabled = !busy && month < YearMonth.of(9999, 12),
                    contentPadding = PaddingValues(horizontal = 12.dp)) { Text("下月") }
            }
            TextButton(onClick = { monthText = YearMonth.from(today).toString() }, enabled = !busy) { Text("回到本月") }
        }
        when (val current = state) {
            BudgetLoadState.Loading -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            is BudgetLoadState.Failed -> item {
                BudgetPanel {
                    Text(current.message, color = MaterialTheme.colorScheme.error)
                    OutlinedButton(onClick = { retry++ }) { Text("重新读取预算") }
                }
            }
            is BudgetLoadState.Ready -> {
                item {
                    BudgetPanel {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("本月总预算", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            TextButton(onClick = { openEditor("total") }, enabled = !busy) { Text(if (total == null) "设置" else "编辑") }
                            if (total != null) TextButton(onClick = { operationError = null; deleteKey = "total" }, enabled = !busy) { Text("删除") }
                        }
                        if (total != null) {
                            Text("¥${formatAmountMinor(total.limitMinor)}", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                            BudgetUsageView(total.limitMinor, totalUsage, historyReady)
                        } else {
                            Text("尚未设置", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            Text(if (historyReady && !totalUsage.overflowed) "本月已支出 ¥${formatAmountMinor(totalUsage.spentMinor)}" else "账单数据尚未就绪", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Button(onClick = { openEditor("total") }, enabled = !busy) { Text("设置本月总预算") }
                        }
                    }
                }
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("分类预算", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        TextButton(onClick = { openEditor("new") }, enabled = !busy && expenseCategories.isNotEmpty()) { Text("＋ 新建预算") }
                    }
                }
                val classified = budgets.filter { it.categoryId != null }
                if (classified.isEmpty()) item {
                    Text("尚未设置分类预算。可以为现有支出分类单独设置额度。", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
                items(classified, key = { it.categoryId!! }) { record ->
                    val category = expenseCategories.firstOrNull { it.id == record.categoryId }
                    val usage = remember(spends, month, record.categoryId) { budgetUsage(spends, month, record.categoryId) }
                    BudgetPanel {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CategoryGlyph(category?.icon ?: "other", Modifier.size(25.dp))
                            Column(Modifier.weight(1f)) {
                                Text(category?.name ?: record.categoryName, fontWeight = FontWeight.Bold)
                                if (category == null) Text("分类暂不可用，已有预算仍保留", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                            }
                            Text("¥${formatAmountMinor(record.limitMinor)}", fontWeight = FontWeight.Bold)
                        }
                        BudgetUsageView(record.limitMinor, usage, historyReady)
                        Row(Modifier.align(Alignment.End)) {
                            TextButton(onClick = { openEditor("category:${record.categoryId}") }, enabled = !busy) { Text("编辑") }
                            TextButton(onClick = { operationError = null; deleteKey = "category:${record.categoryId}" }, enabled = !busy) { Text("删除") }
                        }
                    }
                }
                item {
                    OutlinedButton(onClick = { openEditor("new") }, enabled = !busy && expenseCategories.isNotEmpty(), modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) { Text("＋ 新建预算") }
                    if (expenseCategories.isEmpty()) Text("请先在分类管理中新增支出分类。总预算仍可单独设置。", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    val categoryLimits = classified.sumOf { it.limitMinor }
                    if (total != null && categoryLimits > total.limitMinor) {
                        Text("分类预算合计超过本月总预算；两者独立生效，请按需要调整。", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (history == LedgerHistory.Unavailable) item {
            Text("无法读取支出数据，额度仍可编辑；请到账单页重新加载。", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        message?.let { feedback -> item { Text(feedback, color = MaterialTheme.colorScheme.primary) } }
        item {
            BudgetPanel {
                Text("预算统计口径", fontWeight = FontWeight.Bold)
                Text("与原支出统计一致：只累计所选月份已确认的人民币支出；测试账单、收入和账户转账不计入。收到的退款仍作为收入单列，不抵扣预算。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("总预算与各分类预算独立设置，不自动相加。接近或超过额度时在本页提示；不会发送后台通知。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    val editingKey = editorKey
    if (editingKey != null && ready) {
        val existing = if (editingKey == "new") null else findRecord(editingKey)
        val fixedCategory = when {
            editingKey == "total" -> null
            editingKey.startsWith("category:") -> editingKey.removePrefix("category:")
            else -> expenseCategories.firstOrNull { candidate -> budgets.none { it.categoryId == candidate.id } }?.id
                ?: expenseCategories.firstOrNull()?.id
        }
        key(monthText, editingKey) {
            BudgetEditorDialog(
                month = month, initial = existing, fixedTarget = editingKey != "new", initialCategoryId = fixedCategory,
                categories = expenseCategories, budgets = budgets, busy = busy, error = operationError,
                onDismiss = { if (!busy) { editorKey = null; operationError = null } },
                onSave = { record ->
                    if (!busy) {
                        busy = true; operationError = null; message = null
                        scope.launch {
                            try {
                                context.saveMonthlyBudget(record)
                                editorKey = null; message = "预算已保存到本机"
                            } catch (error: CancellationException) { throw error
                            } catch (error: BudgetDataException) { operationError = error.message
                            } catch (_: Exception) { operationError = "预算保存失败，原预算未清除，请重试。"
                            } finally { busy = false }
                        }
                    }
                },
            )
        }
    }
    val deleting = deleteKey?.let(::findRecord)
    if (deleting != null && ready) {
        val name = if (deleting.categoryId == null) "本月总预算" else expenseCategories.firstOrNull { it.id == deleting.categoryId }?.name ?: deleting.categoryName
        AlertDialog(
            onDismissRequest = { if (!busy) { deleteKey = null; operationError = null } },
            title = { Text("删除$name？") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("只删除${month.year}年${month.monthValue}月的这项预算。账单、分类和其他月份预算都会保留。")
                operationError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            } },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                busy = true; operationError = null; message = null
                scope.launch {
                    try {
                        context.deleteMonthlyBudget(deleting.month, deleting.categoryId)
                        deleteKey = null; message = "预算已删除，账单保持不变"
                    } catch (error: CancellationException) { throw error
                    } catch (_: Exception) { operationError = "删除失败，原预算已保留，请重试。"
                    } finally { busy = false }
                }
            }) { Text(if (busy) "删除中…" else "删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleteKey = null; operationError = null }, enabled = !busy) { Text("取消") } },
        )
    }
}

@Composable
private fun BudgetPanel(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
private fun BudgetUsageView(limitMinor: Long, usage: BudgetUsage, ready: Boolean) {
    if (!ready) {
        Text("账单数据尚未就绪，暂不计算使用比例。", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        return
    }
    if (usage.overflowed) {
        Text("支出累计超出可显示范围，请先核对账单。", color = MaterialTheme.colorScheme.error)
        return
    }
    val progress = budgetProgress(limitMinor, usage.spentMinor)
    val color = if (progress.closeToLimit) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val percent = String.format(Locale.ROOT, "%.1f%%", usage.spentMinor.toDouble() / limitMinor * 100)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("已用 ¥${formatAmountMinor(usage.spentMinor)}", style = MaterialTheme.typography.bodySmall)
        Text(percent, color = color, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
    }
    LinearProgressIndicator(progress = { progress.fraction }, modifier = Modifier.fillMaxWidth().height(8.dp), color = color,
        trackColor = MaterialTheme.colorScheme.surfaceVariant)
    Text(if (progress.exceeded) "已超出 ¥${formatAmountMinor(-progress.remainingMinor)}" else "剩余 ¥${formatAmountMinor(progress.remainingMinor)}", color = color)
    if (progress.closeToLimit) Text(when {
        progress.exceeded -> "已超过预算，请留意后续支出。"
        progress.remainingMinor == 0L -> "本项预算已用完。"
        else -> "预算已使用80%以上。"
    }, color = color, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun BudgetEditorDialog(
    month: YearMonth, initial: MonthlyBudget?, fixedTarget: Boolean, initialCategoryId: String?,
    categories: List<LedgerCategory>, budgets: List<MonthlyBudget>, busy: Boolean, error: String?,
    onDismiss: () -> Unit, onSave: (MonthlyBudget) -> Unit,
) {
    var selectedId by rememberSaveable { mutableStateOf(initial?.categoryId ?: initialCategoryId) }
    var amount by rememberSaveable { mutableStateOf(initial?.limitMinor?.let(::formatAmountMinor).orEmpty()) }
    var menu by remember { mutableStateOf(false) }
    var categoryGroupId by remember { mutableStateOf<String?>(null) }
    val categoryGroups = remember(categories) { groupLedgerCategories(categories) }
    val category = categories.firstOrNull { it.id == selectedId }
    val name = if (selectedId == null) "总预算" else category?.name ?: initial?.categoryName.orEmpty()
    val amountMinor = parseBudgetAmountMinor(amount)
    val targetValid = selectedId == null || category != null || (initial != null && initial.categoryId == selectedId)
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (initial == null) "设置预算" else "编辑预算") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${month.year}年${month.monthValue}月", color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (fixedTarget) Text(name, fontWeight = FontWeight.Bold) else Box {
                    OutlinedButton(onClick = { categoryGroupId = null; menu = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("$name ▾") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        val section = categoryGroups.firstOrNull { it.group.id == categoryGroupId }
                        if (section == null) {
                            DropdownMenuItem(text = { Text("总预算") }, onClick = { selectedId = null; menu = false })
                            categoryGroups.forEach { group ->
                                DropdownMenuItem(text = { Text("${group.group.name} ›") }, onClick = { categoryGroupId = group.group.id })
                            }
                        } else {
                            DropdownMenuItem(text = { Text("‹ 返回大类") }, onClick = { categoryGroupId = null })
                            section.categories.forEach { item ->
                                DropdownMenuItem(text = { Text(item.name) }, onClick = { selectedId = item.id; menu = false })
                            }
                        }
                    }
                }
                if (!fixedTarget && budgets.any { it.categoryId == selectedId }) {
                    Text("这项预算已存在，保存会更新其额度。", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(
                    value = amount, onValueChange = { if (it.length <= 16) amount = it }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth(), label = { Text("预算金额（元）") }, prefix = { Text("¥") },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    isError = amount.isNotBlank() && amountMinor == null,
                )
                if (amount.isNotBlank() && amountMinor == null) Text("请输入大于0、最多两位小数的金额，上限99,999,999.99元。", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                if (!targetValid) Text("分类已变更，请取消后重新选择。", color = MaterialTheme.colorScheme.error)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(enabled = !busy && amountMinor != null && targetValid, onClick = {
                amountMinor?.let { onSave(MonthlyBudget(month, selectedId, name, it)) }
            }) { Text(if (busy) "保存中…" else "保存预算") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") } },
    )
}
