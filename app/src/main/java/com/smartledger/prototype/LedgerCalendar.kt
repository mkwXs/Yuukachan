package com.smartledger.prototype

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val calendarWeekdays = listOf("一", "二", "三", "四", "五", "六", "日")
private val calendarDayLabel = DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.SIMPLIFIED_CHINESE)
private val calendarEntryTime = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
private val calendarShape = RoundedCornerShape(10.dp)
private val calendarIncomeInk = Color(0xFF087E91)
private val calendarHolidayInk = Color(0xFF256A9C)
private val calendarWorkdayInk = Color(0xFF5D7B91)

@Composable
internal fun LedgerCalendar(
    entries: List<DatedLedgerEntry>,
    today: LocalDate,
    categories: List<LedgerCategory>,
    onEdit: (LedgerEntry) -> Unit,
) {
    var selectedDay by rememberSaveable { mutableLongStateOf(today.toEpochDay()) }
    val selected = LocalDate.ofEpochDay(selectedDay)
    val month = YearMonth.from(selected)
    val monthEntries = remember(entries, month) {
        val start = month.atDay(1)
        val end = month.atEndOfMonth()
        entries.asSequence().filter { it.date >= start && it.date <= end }.groupBy { it.date }
    }
    val dailyTotals = remember(monthEntries) { monthEntries.mapValues { ledgerTotals(it.value) } }
    val pieEntries = remember(monthEntries) { monthEntries.values.flatten() }
    val lifeDays = remember(month) { chineseLifeMonth(month) }
    val selectedEntries = monthEntries[selected].orEmpty()
    val selectedTotals = dailyTotals[selected] ?: LedgerTotals(income = 0L, expense = 0L)
    val zone = ZoneId.systemDefault()

    fun moveMonth(delta: Long) {
        val target = month.plusMonths(delta)
        selectedDay = target.atDay(minOf(selected.dayOfMonth, target.lengthOfMonth())).toEpochDay()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "month") {
            CalendarMonth(
                month = month,
                selected = selected,
                today = today,
                totals = dailyTotals,
                lifeDays = lifeDays,
                onPrevious = { moveMonth(-1) },
                onNext = { moveMonth(1) },
                onToday = { selectedDay = today.toEpochDay() },
                onSelect = { selectedDay = it.toEpochDay() },
            )
        }
        item(key = "month-pie") {
            MonthlyCalendarPie(entries = pieEntries, month = month, categories = categories)
        }
        item(key = "day-summary") {
            CalendarDaySummary(selected, lifeDays.getValue(selected), selectedTotals)
        }
        if (selectedEntries.isEmpty()) {
            item(key = "day-empty") {
                Text(
                    "这一天暂无账单",
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(selectedEntries, key = { "entry:${it.entry.id}" }) { dated ->
            CalendarEntryRow(dated.entry, categories, zone, onEdit)
        }
    }
}

@Composable
private fun CalendarMonth(
    month: YearMonth,
    selected: LocalDate,
    today: LocalDate,
    totals: Map<LocalDate, LedgerTotals>,
    lifeDays: Map<LocalDate, ChineseLifeDay>,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToday: () -> Unit,
    onSelect: (LocalDate) -> Unit,
) {
    val offset = month.atDay(1).dayOfWeek.value - 1
    val dayCount = month.lengthOfMonth()
    val weekCount = (offset + dayCount + 6) / 7
    val colors = MaterialTheme.colorScheme
    Surface(shape = calendarShape, color = colors.surface, border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CalendarMonthButton(onPrevious, isPrevious = true)
                Text(
                    "${month.year}年${month.monthValue}月",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                TextButton(onClick = onToday, enabled = selected != today) { Text("今天") }
                CalendarMonthButton(onNext, isPrevious = false)
            }
            HorizontalDivider(color = colors.outlineVariant)
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                calendarWeekdays.forEachIndexed { index, label ->
                    Text(
                        label,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelSmall,
                        textAlign = TextAlign.Center,
                        color = if (index >= 5) calendarHolidayInk else colors.onSurfaceVariant,
                    )
                }
            }
            Column(
                modifier = Modifier.selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                repeat(weekCount) { week ->
                    Row(
                        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        repeat(7) { index ->
                            val day = week * 7 + index - offset + 1
                            if (day in 1..dayCount) {
                                val date = month.atDay(day)
                                CalendarDayCell(
                                    date = date,
                                    totals = totals[date],
                                    lifeDay = lifeDays.getValue(date),
                                    selected = date == selected,
                                    isToday = date == today,
                                    onClick = { onSelect(date) },
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                )
                            } else {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
            Text(
                if (hasMainlandHolidaySchedule(month.year)) "中国大陆  ·  休 放假  班 调休上班" else "中国大陆休班数据覆盖 2025–2027 年",
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(start = 3.dp, top = 6.dp, bottom = 2.dp),
            )
        }
    }
}

@Composable
private fun CalendarMonthButton(onClick: () -> Unit, isPrevious: Boolean) {
    val label = if (isPrevious) "上个月" else "下个月"
    val color = MaterialTheme.colorScheme.onSurface
    IconButton(onClick = onClick, modifier = Modifier.semantics { contentDescription = label }) {
        Canvas(Modifier.size(16.dp)) {
            val start = if (isPrevious) 0.67f else 0.33f
            val end = 1f - start
            val top = Offset(size.width * start, size.height * 0.17f)
            val center = Offset(size.width * end, size.height * 0.5f)
            val bottom = Offset(size.width * start, size.height * 0.83f)
            drawLine(color, top, center, strokeWidth = 1.6.dp.toPx(), cap = StrokeCap.Round)
            drawLine(color, center, bottom, strokeWidth = 1.6.dp.toPx(), cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun CalendarDayCell(
    date: LocalDate,
    totals: LedgerTotals?,
    lifeDay: ChineseLifeDay,
    selected: Boolean,
    isToday: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(5.dp)
    val income = totals?.income ?: 0L
    val expense = totals?.expense ?: 0L
    val status = lifeDay.status
    val surface = when {
        selected -> colors.primaryContainer
        isToday -> colors.primaryContainer
        else -> colors.surfaceContainerLow
    }
    val ink = if (selected) colors.onPrimaryContainer else colors.onSurface
    val specialInk = when {
        selected -> colors.onPrimaryContainer
        else -> calendarHolidayInk
    }
    val dayInk = if (status == MainlandDayStatus.Holiday ||
        (date.dayOfWeek.value >= 6 && status != MainlandDayStatus.Workday)
    ) specialInk else ink
    val sublabelInk = when {
        lifeDay.festival != null -> specialInk
        selected -> colors.onPrimaryContainer.copy(alpha = 0.87f)
        else -> colors.onSurfaceVariant
    }
    val incomeColor = calendarIncomeInk
    val description = buildString {
        append(date.year).append("年").append(date.monthValue).append("月").append(date.dayOfMonth).append("日")
        if (isToday) append("，今天")
        append("，").append(lifeDay.fullLunarLabel)
        lifeDay.festival?.let { append("，").append(it) }
        status?.let { append("，").append(it.label) }
        append("，收入 ").append(formatAmountMinor(income)).append(" 元")
        append("，支出 ").append(formatAmountMinor(expense)).append(" 元")
    }
    val edge = when {
        selected -> Modifier.border(1.dp, colors.primary, shape)
        isToday -> Modifier.border(1.dp, colors.secondary, shape)
        else -> Modifier
    }

    Column(
        modifier = modifier.heightIn(min = 61.dp).clip(shape).background(surface).then(edge)
            .selectable(selected = selected, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(horizontal = 1.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                date.dayOfMonth.toString(),
                modifier = Modifier.clearAndSetSemantics {},
                maxLines = 1,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected || isToday) FontWeight.Bold else FontWeight.SemiBold,
                color = dayInk,
            )
            status?.let { CalendarStatusBadge(it) }
        }
        Text(
            text = lifeDay.festival ?: lifeDay.lunarLabel,
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            fontWeight = if (lifeDay.festival != null) FontWeight.Medium else FontWeight.Normal,
            color = sublabelInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        if (income > 0L) CalendarCellAmount("+", income, incomeColor)
        if (expense > 0L) CalendarCellAmount("−", expense, ink)
    }
}

@Composable
private fun CalendarStatusBadge(status: MainlandDayStatus) {
    val holiday = status == MainlandDayStatus.Holiday
    Text(
        status.badge,
        modifier = Modifier.clearAndSetSemantics {}
            .background(
                if (holiday) Color(0xFFE0F3FF) else Color(0xFFEBF5FC),
                RoundedCornerShape(3.dp),
            )
            .padding(horizontal = 2.dp),
        maxLines = 1,
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, lineHeight = 12.sp),
        fontWeight = FontWeight.Medium,
        color = if (holiday) calendarHolidayInk else calendarWorkdayInk,
    )
}

@Composable
private fun CalendarCellAmount(sign: String, minor: Long, color: Color) {
    // Keep cents and every digit. The intrinsic-height week row grows when a long amount wraps.
    val amount = formatAmountMinor(minor)
    Text(
        text = sign + amount,
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
        style = MaterialTheme.typography.labelSmall.copy(
            fontSize = 9.sp,
            lineHeight = 12.sp,
            letterSpacing = 0.sp,
            fontFeatureSettings = "tnum",
        ),
        fontWeight = FontWeight.Medium,
        color = color,
        softWrap = true,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun CalendarDaySummary(date: LocalDate, lifeDay: ChineseLifeDay, totals: LedgerTotals) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = calendarShape, color = colors.surface, border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    date.format(calendarDayLabel),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    listOfNotNull(lifeDay.fullLunarLabel, lifeDay.festival, lifeDay.status?.label).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CalendarDayMetric("收入", totals.income, calendarIncomeInk, Modifier.weight(1f))
                CalendarDayMetric("支出", totals.expense, colors.onSurface, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun CalendarDayMetric(label: String, value: Long, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier.background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(5.dp))
            .border(1.dp, color.copy(alpha = 0.3f), RoundedCornerShape(5.dp)).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            "¥${formatAmountMinor(value)}",
            style = MaterialTheme.typography.titleMedium,
            color = color,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun CalendarEntryRow(
    entry: LedgerEntry,
    categories: List<LedgerCategory>,
    zone: ZoneId,
    onEdit: (LedgerEntry) -> Unit,
) {
    val category = categoryForEntry(categories, entry)
    val categoryName = category?.name ?: entry.category.ifBlank { "未分类" }
    val time = remember(entry.paidAtMillis, zone) {
        Instant.ofEpochMilli(entry.paidAtMillis).atZone(zone).format(calendarEntryTime)
    }
    val isIncome = entry.type == "INCOME"
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = { onEdit(entry) },
        modifier = Modifier.fillMaxWidth(),
        shape = calendarShape,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier.size(32.dp).background(colors.surfaceVariant, RoundedCornerShape(5.dp))
                    .border(1.dp, colors.primary.copy(alpha = 0.4f), RoundedCornerShape(5.dp)),
                contentAlignment = Alignment.Center,
            ) { CategoryGlyph(category?.icon ?: "other", Modifier.size(18.dp)) }
            Column(Modifier.weight(1f)) {
                Text(
                    entry.merchant.ifBlank { categoryName },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "$categoryName · $time",
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = colors.onSurfaceVariant,
                )
            }
            val sign = if (isIncome) "+" else "−"
            Text(
                "${sign}¥${formatAmountMinor(entry.amountMinor)}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (isIncome) calendarIncomeInk else colors.onSurface,
            )
        }
    }
}

