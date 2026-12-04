package com.smartledger.prototype

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.YearMonth
import java.util.Locale
import kotlin.math.atan2

private const val CategoriesPerPage = 4
private const val PieStrokeFraction = 0.18f

private val pieColors = listOf(
    Color(LedgerVisual.accent),
    Color(0xFF2B96D2),
    Color(0xFF53CADC),
    Color(0xFF2378AA),
    Color(0xFF8BCEED),
    Color(0xFF5BA4C9),
    Color(0xFF8DCAE4),
    Color(0xFF48AEAE),
)

private data class PieSlice(
    val category: LedgerCategoryTotal,
    val percentage: String,
    val start: Float,
    val sweep: Float,
    val color: Color,
)

@Composable
internal fun MonthlyCalendarPie(
    entries: List<DatedLedgerEntry>,
    month: YearMonth,
    categories: List<LedgerCategory>,
) {
    var showIncome by rememberSaveable { mutableStateOf(false) }
    var selectedName by rememberSaveable(month.toString(), showIncome) { mutableStateOf<String?>(null) }
    var pageIndex by rememberSaveable(month.toString(), showIncome) { mutableIntStateOf(0) }
    val monthEntries = remember(entries, month) { ledgerPeriodEntries(entries, month, yearly = false) }
    val totals = remember(monthEntries) { ledgerTotals(monthEntries) }
    val totalMinor = if (showIncome) totals.income else totals.expense
    val direction = if (showIncome) "INCOME" else "EXPENSE"
    val slices = remember(monthEntries, categories, direction, totalMinor) {
        val breakdown = ledgerCategoryTotals(monthEntries, categories, direction)
        buildPieSlices(breakdown, totalMinor)
    }
    val selectedIndex = slices.indexOfFirst { it.category.name == selectedName }
    val selected = slices.getOrNull(selectedIndex)
    val pageCount = (slices.size + CategoriesPerPage - 1) / CategoriesPerPage
    val activePage = pageIndex.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
    val start = activePage * CategoriesPerPage
    val directionLabel = if (showIncome) "收入" else "支出"
    val colors = MaterialTheme.colorScheme

    fun select(index: Int) {
        selectedName = slices[index].category.name.takeUnless { index == selectedIndex }
        pageIndex = index / CategoriesPerPage
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PieHeader(month.monthValue, showIncome) { showIncome = it }
            if (slices.isEmpty()) {
                Text(
                    "本月暂无${directionLabel}记录",
                    modifier = Modifier.padding(vertical = 5.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PieRing(slices, selectedIndex, "${month.monthValue}月${directionLabel}占比饼图", ::select)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            selected?.category?.name ?: "本月${directionLabel}合计",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "¥${formatAmountMinor(selected?.category?.amountMinor ?: totalMinor)}",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        if (selected != null) {
                            Text(
                                "占本月${directionLabel} ${selected.percentage}",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }

                HorizontalDivider(color = colors.outlineVariant)
                Column(Modifier.selectableGroup()) {
                    for (index in start until minOf(start + CategoriesPerPage, slices.size)) {
                        PieLegendRow(slices[index], index == selectedIndex) { select(index) }
                    }
                }
                if (pageCount > 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = { pageIndex = activePage - 1 }, enabled = activePage > 0) {
                            Text("上一页")
                        }
                        Text(
                            "${activePage + 1} / $pageCount",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                        )
                        TextButton(onClick = { pageIndex = activePage + 1 }, enabled = activePage + 1 < pageCount) {
                            Text("下一页")
                        }
                    }
                }
            }
        }
    }
}

private fun buildPieSlices(categories: List<LedgerCategoryTotal>, totalMinor: Long): List<PieSlice> {
    if (totalMinor <= 0L) return emptyList()
    var accrued = 0.0
    return categories.mapIndexed { index, category ->
        val fraction = category.amountMinor.toDouble() / totalMinor
        val start = (accrued * 360).toFloat()
        accrued += fraction
        val end = if (index == categories.lastIndex) 360f else (accrued * 360).toFloat()
        PieSlice(
            category = category,
            percentage = if (fraction > 0 && fraction < 0.001) "<0.1%"
                else String.format(Locale.ROOT, "%.1f%%", fraction * 100),
            start = start,
            sweep = (end - start).coerceAtLeast(0f),
            color = pieColors[index % pieColors.size],
        )
    }
}

@Composable
private fun PieHeader(month: Int, showIncome: Boolean, onChange: (Boolean) -> Unit) {
    val title: @Composable () -> Unit = {
        Text("${month}月分类占比", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary)
    }
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 240.dp || fontScale >= 1.35f) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                title()
                PieDirectionControl(showIncome, onChange)
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                title()
                PieDirectionControl(showIncome, onChange)
            }
        }
    }
}

@Composable
private fun PieDirectionControl(showIncome: Boolean, onChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(6.dp)
    Row(
        Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        listOf(false to "支出", true to "收入").forEach { (isIncome, label) ->
            val selected = showIncome == isIncome
            Box(
                Modifier.heightIn(min = 44.dp)
                    .clip(shape)
                    .background(if (selected) colors.primaryContainer else colors.surface)
                    .border(1.dp, if (selected) colors.primary else colors.outlineVariant, shape)
                    .selectable(selected, role = Role.RadioButton) { onChange(isIncome) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PieRing(slices: List<PieSlice>, selectedIndex: Int, description: String, onSelect: (Int) -> Unit) {
    val handleSelection by rememberUpdatedState(onSelect)
    val track = MaterialTheme.colorScheme.surfaceVariant
    Canvas(
        Modifier.size(110.dp)
            .semantics { contentDescription = description }
            .pointerInput(slices) {
                detectTapGestures { point ->
                    val delta = point - Offset(size.width / 2f, size.height / 2f)
                    val radius = minOf(size.width, size.height) / 2f
                    val distance = delta.getDistance()
                    if (distance !in radius * 0.58f..radius) return@detectTapGestures
                    val angle = ((Math.toDegrees(atan2(delta.y.toDouble(), delta.x.toDouble())) + 450) % 360).toFloat()
                    val index = slices.indexOfFirst { angle >= it.start && angle < it.start + it.sweep }
                    if (index >= 0) handleSelection(index)
                }
            },
    ) {
        val stroke = size.minDimension * PieStrokeFraction
        val padding = stroke / 2f + 1.dp.toPx()
        val corner = Offset(padding, padding)
        val arc = Size(size.width - 2 * padding, size.height - 2 * padding)
        drawArc(track, -90f, 360f, useCenter = false, topLeft = corner, size = arc, style = Stroke(stroke))
        slices.forEachIndexed { index, slice ->
            val emphasized = selectedIndex < 0 || index == selectedIndex
            drawArc(
                slice.color.copy(alpha = if (emphasized) 1f else 0.35f),
                startAngle = slice.start - 90f,
                sweepAngle = slice.sweep,
                useCenter = false,
                topLeft = corner,
                size = arc,
                style = Stroke(stroke),
            )
        }
    }
}

@Composable
private fun PieLegendRow(slice: PieSlice, selected: Boolean, onSelect: () -> Unit) {
    val shape = RoundedCornerShape(6.dp)
    val colors = MaterialTheme.colorScheme
    val selectedBorder = if (selected) Modifier.border(1.dp, slice.color, shape) else Modifier
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp).clip(shape)
            .background(if (selected) colors.primaryContainer else Color.Transparent)
            .then(selectedBorder)
            .selectable(selected, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 6.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).background(slice.color, RoundedCornerShape(2.dp)))
        CategoryGlyph(slice.category.icon, Modifier.size(16.dp))
        Text(
            slice.category.name,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Column(horizontalAlignment = Alignment.End) {
            Text(
                "¥${formatAmountMinor(slice.category.amountMinor)}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                slice.percentage,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

