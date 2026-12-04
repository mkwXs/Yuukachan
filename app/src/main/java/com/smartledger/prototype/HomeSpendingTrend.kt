package com.smartledger.prototype

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

private val spendingDay = DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.ROOT)
private val spendingMonth = DateTimeFormatter.ofPattern("yyyy年M月", Locale.ROOT)
private val plotHeight = 78.dp

@Composable
internal fun HomeSpendingTrend(entries: List<DatedLedgerEntry>, today: LocalDate) {
    var monthly by rememberSaveable { mutableStateOf(false) }
    var selectedIndex by rememberSaveable(monthly, today.toEpochDay()) { mutableIntStateOf(-1) }
    val buckets = remember(entries, today, monthly) { spendingTrend(entries, today, monthly) }
    val selected = buckets.getOrNull(selectedIndex)
    val colors = MaterialTheme.colorScheme

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            SpendingTrendHeader(monthly, onRangeChange = { monthly = it })
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    selected?.let {
                        "${spendingBucketDate(today, monthly, buckets.lastIndex - selectedIndex)}支出"
                    } ?: if (monthly) "近 6 个月累计支出" else "近 7 日累计支出",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                )
                val shownAmount = selected?.amountMinor ?: buckets.sumOf { it.amountMinor }
                val exactAmount = formatAmountMinor(shownAmount)
                Text(
                    "¥$exactAmount",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            SpendingTrendBars(buckets, today, monthly, selectedIndex) { index ->
                selectedIndex = if (selectedIndex == index) -1 else index
            }
        }
    }
}

@Composable
private fun SpendingTrendHeader(monthly: Boolean, onRangeChange: (Boolean) -> Unit) {
    val title: @Composable () -> Unit = {
        Text("支出趋势", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary)
    }
    val wideText = LocalDensity.current.fontScale >= 1.4f
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 240.dp || wideText) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                title()
                SpendingTrendRange(monthly, onRangeChange)
            }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                title()
                SpendingTrendRange(monthly, onRangeChange)
            }
        }
    }
}

@Composable
private fun SpendingTrendRange(monthly: Boolean, onRangeChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.clip(RoundedCornerShape(6.dp)).background(colors.surfaceContainer)
            .border(1.dp, colors.outlineVariant, RoundedCornerShape(6.dp))
            .selectableGroup().padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        listOf(false to "近7日", true to "近6个月").forEach { (value, label) ->
            val selected = monthly == value
            Box(
                Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(4.dp))
                    .background(if (selected) Color(LedgerVisual.accent) else Color.Transparent)
                    .selectable(selected, role = Role.RadioButton) { onRangeChange(value) }
                    .padding(horizontal = 9.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (selected) Color(LedgerVisual.accentInk) else colors.onSurfaceVariant,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
private fun SpendingTrendBars(
    buckets: List<SpendingBucket>,
    today: LocalDate,
    monthly: Boolean,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    val maxAmount = (buckets.maxOfOrNull { it.amountMinor } ?: 0L).coerceAtLeast(1L)
    val colors = MaterialTheme.colorScheme
    val tracks = colors.outlineVariant
    Box(Modifier.fillMaxWidth()) {
        Canvas(Modifier.fillMaxWidth().height(plotHeight)) {
            val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
            val baseline = size.height - 1.dp.toPx()
            listOf(0.16f, 0.57f).forEach { fraction ->
                val y = baseline * fraction
                drawLine(tracks, Offset(0f, y), Offset(size.width, y), 1.dp.toPx(), pathEffect = dash)
            }
            drawLine(tracks, Offset(0f, baseline), Offset(size.width, baseline), 1.dp.toPx())
        }
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            buckets.forEachIndexed { index, bucket ->
                val selected = index == selectedIndex
                val barColor = when {
                    selected -> Color(LedgerVisual.accent)
                    selectedIndex < 0 -> colors.tertiary
                    else -> colors.onSurfaceVariant
                }
                val bucketDate = spendingBucketDate(today, monthly, buckets.lastIndex - index)
                val exactAmount = formatAmountMinor(bucket.amountMinor)
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(4.dp))
                        .selectable(selected, role = Role.RadioButton) { onSelect(index) }
                        .semantics { contentDescription = "${bucketDate}支出 $exactAmount 元" },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Canvas(Modifier.fillMaxWidth().height(plotHeight)) {
                        val available = size.height - 5.dp.toPx()
                        val height = if (bucket.amountMinor > 0L) {
                            val ratio = bucket.amountMinor.toDouble() / maxAmount.toDouble()
                            (available * ratio.toFloat()).coerceAtLeast(2.dp.toPx())
                        } else {
                            1.dp.toPx()
                        }
                        val width = minOf(size.width * 0.55f, 30.dp.toPx())
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                listOf(
                                    if (bucket.amountMinor > 0L || selected) barColor else tracks,
                                    if (bucket.amountMinor > 0L || selected) barColor.copy(alpha = 0.45f) else tracks,
                                ),
                            ),
                            topLeft = Offset((size.width - width) / 2f, size.height - height - 1.dp.toPx()),
                            size = Size(width, height),
                            cornerRadius = CornerRadius(2.dp.toPx()),
                        )
                    }
                    Text(
                        bucket.label,
                        modifier = Modifier.padding(horizontal = 1.dp, vertical = 4.dp)
                            .clearAndSetSemantics { },
                        color = if (selected) colors.onSurface else colors.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun spendingBucketDate(today: LocalDate, monthly: Boolean, periodsAgo: Int): String =
    if (monthly) {
        YearMonth.from(today).minusMonths(periodsAgo.toLong()).format(spendingMonth)
    } else {
        today.minusDays(periodsAgo.toLong()).format(spendingDay)
    }

