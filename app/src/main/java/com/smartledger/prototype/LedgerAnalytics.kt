package com.smartledger.prototype

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

internal data class DatedLedgerEntry(val date: LocalDate, val entry: LedgerEntry)

internal data class LedgerTotals(val income: Long, val expense: Long)

internal data class LedgerCategoryTotal(val name: String, val icon: String, val amountMinor: Long)

internal data class SpendingBucket(val label: String, val amountMinor: Long)

internal fun datedLedgerEntries(entries: List<LedgerEntry>, zone: ZoneId): List<DatedLedgerEntry> =
    entries.mapNotNull { entry ->
        if (entry.source == "SIMULATED" || entry.currency != "CNY" || entry.amountMinor <= 0L ||
            (entry.type != "EXPENSE" && entry.type != "INCOME")
        ) {
            null
        } else {
            val localDate = Instant.ofEpochMilli(entry.paidAtMillis).atZone(zone).toLocalDate()
            DatedLedgerEntry(localDate, entry)
        }
    }

internal fun ledgerTotals(entries: Iterable<DatedLedgerEntry>): LedgerTotals {
    var income = 0L
    var expense = 0L
    for ((_, entry) in entries) {
        when (entry.type) {
            "INCOME" -> income += entry.amountMinor
            "EXPENSE" -> expense += entry.amountMinor
        }
    }
    return LedgerTotals(income, expense)
}

internal fun ledgerPeriodEntries(
    entries: List<DatedLedgerEntry>,
    month: YearMonth,
    yearly: Boolean,
): List<DatedLedgerEntry> {
    val start = if (yearly) LocalDate.of(month.year, 1, 1) else month.atDay(1)
    val end = if (yearly) start.plusYears(1) else start.plusMonths(1)
    return entries.filter { it.date >= start && it.date < end }
}

internal fun ledgerCategoryTotals(
    entries: Iterable<DatedLedgerEntry>,
    categories: List<LedgerCategory>,
    type: String,
): List<LedgerCategoryTotal> {
    val totals = mutableMapOf<Pair<String?, String?>, LedgerCategoryTotal>()
    for ((_, entry) in entries) {
        if (entry.type != type) continue
        val category = categoryForEntry(categories, entry)
        val key = if (category != null) category.id to null else entry.categoryId to entry.category
        val existing = totals[key]
        totals[key] = LedgerCategoryTotal(
            name = category?.name ?: entry.category.ifBlank { "未分类" },
            icon = category?.icon ?: "other",
            amountMinor = (existing?.amountMinor ?: 0L) + entry.amountMinor,
        )
    }
    return totals.values.sortedWith(compareByDescending<LedgerCategoryTotal> { it.amountMinor }.thenBy { it.name })
}

internal fun spendingTrend(
    entries: List<DatedLedgerEntry>,
    today: LocalDate,
    monthly: Boolean,
): List<SpendingBucket> {
    val start = if (monthly) YearMonth.from(today).minusMonths(5).atDay(1) else today.minusDays(6)
    val totalsByDate = mutableMapOf<LocalDate, Long>()
    for ((date, entry) in entries) {
        if (entry.type != "EXPENSE" || date < start || date > today) continue
        val bucketDate = if (monthly) date.withDayOfMonth(1) else date
        totalsByDate[bucketDate] = totalsByDate.getOrDefault(bucketDate, 0L) + entry.amountMinor
    }
    return List(if (monthly) 6 else 7) { index ->
        val date = if (monthly) start.plusMonths(index.toLong()) else start.plusDays(index.toLong())
        val label = if (monthly) "${date.monthValue}月" else "${date.monthValue}/${date.dayOfMonth}"
        SpendingBucket(label, totalsByDate.getOrDefault(date, 0L))
    }
}

