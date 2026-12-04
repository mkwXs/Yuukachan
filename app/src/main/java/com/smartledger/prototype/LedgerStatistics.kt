package com.smartledger.prototype

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

@Composable
internal fun LedgerStatistics(
    entries: List<DatedLedgerEntry>,
    today: LocalDate,
    categories: List<LedgerCategory>,
) {
    val currentMonth = YearMonth.from(today)
    var selectedMonthText by rememberSaveable { mutableStateOf(currentMonth.toString()) }
    var yearly by rememberSaveable { mutableStateOf(false) }
    var showIncome by rememberSaveable { mutableStateOf(false) }
    val selectedMonth = minOf(YearMonth.parse(selectedMonthText), currentMonth)
    val canGoForward = if (yearly) selectedMonth.year < currentMonth.year else selectedMonth < currentMonth
    val periodEntries = remember(entries, selectedMonth, yearly) {
        ledgerPeriodEntries(entries, selectedMonth, yearly)
    }
    val totals = remember(periodEntries) { ledgerTotals(periodEntries) }
    val direction = if (showIncome) "INCOME" else "EXPENSE"
    val breakdown = remember(periodEntries, categories, direction) {
        ledgerCategoryTotals(periodEntries, categories, direction)
    }
    val activeTotal = if (showIncome) totals.income else totals.expense
    val barColor = if (showIncome) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.tertiary
    val periodLabel = if (yearly) "${selectedMonth.year}年"
        else "${selectedMonth.year}年${selectedMonth.monthValue}月"
    val context = LocalContext.current.applicationContext
    val exportScope = rememberCoroutineScope()
    var pendingExportMonth by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingExportYearly by rememberSaveable { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var exportMessage by remember { mutableStateOf<String?>(null) }
    val saveExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val month = pendingExportMonth
        pendingExportMonth = null
        if (uri != null && month != null) {
            val period = LedgerExportPeriod(YearMonth.parse(month), pendingExportYearly)
            exporting = true
            exportScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val output = checkNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                        output.bufferedWriter(Charsets.UTF_8).use { writer ->
                            writeLedgerCsv(writer, period, entries, categories)
                        }
                    }
                    exportMessage = "已保存 ${period.label} 的分类收支账单"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    exportMessage = "无法保存账单，请换一个保存位置后重试"
                } finally {
                    exporting = false
                }
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            StatisticsSwitch("按月", "按年", yearly) { yearly = it }
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                PeriodArrow(
                    forward = false,
                    label = if (yearly) "上一年" else "上个月",
                    onClick = {
                        selectedMonthText = if (yearly) selectedMonth.minusYears(1).toString()
                            else selectedMonth.minusMonths(1).toString()
                    },
                )
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(periodLabel, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                }
                PeriodArrow(
                    forward = true,
                    enabled = canGoForward,
                    label = if (yearly) "下一年" else "下个月",
                    onClick = {
                        val next = if (yearly) selectedMonth.plusYears(1) else selectedMonth.plusMonths(1)
                        selectedMonthText = minOf(next, currentMonth).toString()
                    },
                )
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                OutlinedButton(
                    onClick = {
                        val period = LedgerExportPeriod(selectedMonth, yearly)
                        pendingExportMonth = selectedMonth.toString()
                        pendingExportYearly = yearly
                        exportMessage = null
                        try {
                            saveExport.launch(period.filename)
                        } catch (_: RuntimeException) {
                            pendingExportMonth = null
                            exportMessage = "无法打开系统保存窗口"
                        }
                    },
                    enabled = !exporting && pendingExportMonth == null,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(if (exporting) "正在导出…" else if (yearly) "导出年度账单 CSV" else "导出月度账单 CSV")
                }
                exportMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
        item {
            StatisticsSwitch("支出分类", "收入分类", showIncome) { showIncome = it }
        }
        item {
            StatisticsDonut(breakdown, activeTotal, if (showIncome) "收入总额" else "支出总额")
        }
        item {
            StatisticsTrend(periodEntries, selectedMonth, yearly, showIncome)
        }
        item {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StatisticsAmount(
                    "支出合计", totals.expense, Modifier.weight(1f),
                    container = MaterialTheme.colorScheme.surfaceContainerHigh, content = MaterialTheme.colorScheme.onSurface,
                )
                StatisticsAmount(
                    "收入合计", totals.income, Modifier.weight(1f),
                    container = MaterialTheme.colorScheme.surfaceContainerHigh, content = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "分类明细",
                    modifier = Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        if (breakdown.isEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    Text(
                        if (showIncome) "这个时段暂无收入" else "这个时段暂无支出",
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            items(breakdown) { category ->
                StatisticsBar(category, activeTotal, barColor)
            }
        }
        item {
            Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                YuukaMascot(R.drawable.yuuka_seated, Modifier.fillMaxWidth(0.65f).height(150.dp), "优香陪你查看收支")
            }
        }
    }
}

@Composable
private fun StatisticsSwitch(
    first: String,
    second: String,
    secondSelected: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().background(scheme.surfaceContainer, shape)
            .border(1.dp, scheme.outlineVariant, shape)
            .padding(3.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        listOf(first, second).forEachIndexed { index, label ->
            val selected = (index == 1) == secondSelected
            Box(
                Modifier.weight(1f).heightIn(min = 48.dp).clip(shape)
                    .background(if (selected) scheme.primaryContainer else Color.Transparent)
                    .selectable(selected = selected, role = Role.RadioButton) { onChange(index == 1) }
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PeriodArrow(forward: Boolean, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.35f)
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.semantics { contentDescription = label }) {
        Canvas(Modifier.size(18.dp)) {
            val xStart = size.width * if (forward) 0.36f else 0.64f
            val xTip = size.width * if (forward) 0.64f else 0.36f
            val point = Offset(xTip, size.height * 0.5f)
            drawLine(tint, Offset(xStart, size.height * 0.23f), point, 1.8.dp.toPx(), StrokeCap.Round)
            drawLine(tint, point, Offset(xStart, size.height * 0.77f), 1.8.dp.toPx(), StrokeCap.Round)
        }
    }
}

@Composable
private fun StatisticsAmount(
    label: String,
    amount: Long,
    modifier: Modifier,
    container: Color,
    content: Color,
) {
    Surface(
        modifier, shape = RoundedCornerShape(10.dp), color = container, contentColor = content,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                "¥${formatAmountMinor(amount)}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                softWrap = true,
            )
        }
    }
}

@Composable
private fun StatisticsBar(category: LedgerCategoryTotal, activeTotal: Long, color: Color) {
    val fraction = if (activeTotal <= 0L) 0.0 else (category.amountMinor.toDouble() / activeTotal.toDouble()).coerceIn(0.0, 1.0)
    val share = when {
        fraction > 0 && fraction < 0.001 -> "<0.1%"
        else -> String.format(Locale.ROOT, "%.1f%%", fraction * 100)
    }
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        shape = RoundedCornerShape(10.dp),
        color = scheme.surface,
        border = BorderStroke(1.dp, scheme.outlineVariant),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CategoryGlyph(category.icon, Modifier.size(16.dp))
                Text(
                    category.name,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        "¥${formatAmountMinor(category.amountMinor)}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(share, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                }
            }
            Canvas(Modifier.fillMaxWidth().height(6.dp)) {
                val radius = CornerRadius(size.height / 2)
                drawRoundRect(scheme.surfaceContainerHigh, cornerRadius = radius)
                drawRoundRect(
                    Brush.horizontalGradient(listOf(color.copy(alpha = 0.55f), color)),
                    size = Size(size.width * fraction.toFloat(), size.height), cornerRadius = radius,
                )
            }
        }
    }
}

private val statisticsSliceColors = listOf(
    Color(0xFF2B96D2), Color(0xFF67BDEB), Color(0xFF53CADC), Color(0xFF2378AA),
    Color(0xFF8BCEED), Color(0xFF5BA4C9), Color(0xFF8DCAE4), Color(0xFF48AEAE),
)

@Composable
private fun StatisticsDonut(categories: List<LedgerCategoryTotal>, total: Long, label: String) {
    val colors = MaterialTheme.colorScheme
    val chart: @Composable () -> Unit = {
        Box(Modifier.size(142.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize().semantics {
                contentDescription = if (total <= 0L) "$label 0元，暂无分类数据" else
                    categories.joinToString("，") { "${it.name} ${formatAmountMinor(it.amountMinor)}元" }
            }) {
                val stroke = size.minDimension * .18f
                val inset = stroke / 2 + 2.dp.toPx()
                val diameter = size.minDimension - inset * 2
                drawArc(colors.surfaceContainerHigh, -90f, 360f, false,
                    Offset(inset, inset), Size(diameter, diameter), style = Stroke(stroke))
                if (total > 0L) {
                    var start = -90f
                    categories.forEachIndexed { index, category ->
                        val sweep = (category.amountMinor.toDouble() / total * 360).toFloat()
                        drawArc(statisticsSliceColors[index % statisticsSliceColors.size], start, sweep, false,
                            Offset(inset, inset), Size(diameter, diameter), style = Stroke(stroke))
                        start += sweep
                    }
                }
            }
            Column(Modifier.width(101.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                Text("¥${formatAmountMinor(total)}", fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    val legend: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (categories.isEmpty()) {
                Text("暂无分类数据", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            categories.take(5).forEachIndexed { index, category ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(8.dp).background(statisticsSliceColors[index], RoundedCornerShape(2.dp)))
                    Text(category.name, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val share = if (total > 0L) category.amountMinor.toDouble() / total * 100 else 0.0
                    Text(if (share > 0 && share < .1) "<0.1%" else String.format(Locale.ROOT, "%.1f%%", share),
                        style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
            }
            if (categories.size > 5) {
                Text("其余 ${categories.size - 5} 类见下方明细", style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant)
            }
        }
    }
    Surface(
        Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp), color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        BoxWithConstraints(Modifier.padding(14.dp)) {
            if (maxWidth < 270.dp || LocalDensity.current.fontScale >= 1.35f) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    chart()
                    Box(Modifier.fillMaxWidth()) { legend() }
                }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    chart()
                    Box(Modifier.weight(1f)) { legend() }
                }
            }
        }
    }
}

@Composable
private fun StatisticsTrend(entries: List<DatedLedgerEntry>, month: YearMonth, yearly: Boolean, income: Boolean) {
    // Only transforms the already-filtered real period entries for chart presentation.
    val amounts = remember(entries, month, yearly, income) {
        val grouped = entries.groupBy { if (yearly) it.date.monthValue else it.date.dayOfMonth }
        List(if (yearly) 12 else month.lengthOfMonth()) { index ->
            val totals = ledgerTotals(grouped[index + 1].orEmpty())
            if (income) totals.income else totals.expense
        }
    }
    val colors = MaterialTheme.colorScheme
    val color = if (income) colors.secondary else colors.tertiary
    val direction = if (income) "收入" else "支出"
    val title = if (yearly) "月${direction}趋势" else "日${direction}趋势"
    val max = (amounts.maxOrNull() ?: 0L).coerceAtLeast(1L)
    Surface(
        Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp), color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (amounts.all { it == 0L }) {
                Text("这个时段暂无${direction}", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
            Canvas(Modifier.fillMaxWidth().height(106.dp).semantics {
                contentDescription = amounts.mapIndexed { index, amount ->
                    "${index + 1}${if (yearly) "月" else "日"}${direction} ${formatAmountMinor(amount)}元"
                }.joinToString("，")
            }) {
                val floor = size.height - 1.dp.toPx()
                val slot = size.width / amounts.size
                listOf(0f, .5f, 1f).forEach { fraction ->
                    val y = floor * fraction
                    drawLine(colors.outlineVariant.copy(alpha = .55f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                }
                amounts.forEachIndexed { index, amount ->
                    if (amount > 0L) {
                        val barHeight = ((floor - 4.dp.toPx()) * (amount.toDouble() / max).toFloat()).coerceAtLeast(2.dp.toPx())
                        val width = slot * .58f
                        drawRoundRect(
                            Brush.verticalGradient(listOf(color, colors.primary.copy(alpha = .6f))),
                            Offset(slot * index + (slot - width) / 2, floor - barHeight),
                            Size(width, barHeight), CornerRadius(2.dp.toPx()),
                        )
                    }
                }
            }
            Row(Modifier.fillMaxWidth()) {
                amounts.indices.forEach { index ->
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        if ((yearly && (index == 0 || (index + 1) % 3 == 0)) ||
                            (!yearly && (index == 0 || (index + 1) % 5 == 0 || index == amounts.lastIndex))) {
                            Text("${index + 1}", fontSize = 9.sp, color = colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
