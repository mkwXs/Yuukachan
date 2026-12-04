package com.smartledger.prototype

import androidx.room.withTransaction
import java.time.ZoneId

internal data class LedgerImportResult(val imported: Int, val duplicates: Int, val issues: List<LedgerImportIssue>)

/** All accepted rows commit in one transaction. No wallet links, overwrites or silent partial writes. */
internal suspend fun LedgerDatabase.commitLedgerImport(rows: List<LedgerImportRow>, zone: ZoneId = ZoneId.systemDefault()): LedgerImportResult = withTransaction {
    require(rows.size <= MAX_IMPORT_ROWS)
    var imported = 0
    var duplicates = 0
    val issues = mutableListOf<LedgerImportIssue>()
    val expenseCategories = categoryDao().findByType("EXPENSE")
    val incomeCategories = categoryDao().findByType("INCOME")
    val allCategories = expenseCategories + incomeCategories
    for (row in rows) {
        if (ledgerDao().findById(row.id) != null) { duplicates++; continue }
        val catalog = if (row.type == "INCOME") incomeCategories else expenseCategories
        val category = if (row.category.isNotBlank()) catalog.firstOrNull { it.name == row.category }
            else chooseLedgerCategory(catalog, row.type, row.merchant)
        val categoryName = category?.name ?: row.category.ifBlank { "其他" }
        // SmartLedger CSV intentionally exports date without time. Compare the full day as well.
        if (row.format == LedgerImportFormat.SMARTLEDGER && row.dateOnly) {
            val start = row.localDate.atStartOfDay(zone).toInstant().toEpochMilli()
            val end = row.localDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
            val sameDay = ledgerDao().findSimilarBillCandidates(row.amountMinor, "CNY", start, end, row.type, null, false)
            if (sameDay.any { existing ->
                csvExportEquivalent(existing.merchant, row.merchant) && csvExportEquivalent(existing.note, row.note) &&
                    csvExportEquivalent(existing.channel, row.channel) &&
                    (csvExportEquivalent(categoryForEntry(allCategories, existing)?.name ?: existing.category, categoryName) ||
                        csvExportEquivalent(existing.category, categoryName))
            }) { duplicates++; issues += LedgerImportIssue(row.line, "与已有同日同内容账单相符；原导出不含时间，已保守跳过。"); continue }
        }
        val entry = LedgerEntry(
            id = row.id, amountMinor = row.amountMinor, category = categoryName, merchant = row.merchant,
            note = row.note, paidAtMillis = row.paidAtMillis, source = "IMPORTED", type = row.type,
            channel = row.channel, categoryId = category?.id, eventKind = row.eventKind,
        )
        val query = SimilarBillQuery(
            amountMinor = entry.amountMinor, type = entry.type, channel = entry.channel,
            eventKind = entry.eventKind, paidAtMillis = entry.paidAtMillis, merchant = entry.merchant,
            source = entry.source, currency = entry.currency, excludedId = entry.id,
        )
        val nearby = ledgerDao().findSimilarBillCandidates(
            row.amountMinor, "CNY", maxOf(1L, row.paidAtMillis - SIMILAR_BILL_MAX_AGE_MILLIS),
            minOf(row.paidAtMillis, Long.MAX_VALUE - SIMILAR_BILL_MAX_AGE_MILLIS) + SIMILAR_BILL_MAX_AGE_MILLIS,
            row.type, entry.id, false,
        )
        val matches = nearby.filter { selectPossibleDuplicate(query, listOf(it)) != null }
        val distinctExternal = allImportedMatchesDistinct(row, matches.map { it.id to it.source })
        if (matches.isNotEmpty() && !distinctExternal) {
            duplicates++
            issues += LedgerImportIssue(row.line, "与已有账单相似，已跳过，请先核对原账单。")
            continue
        }
        addLedgerEntry(entry, acknowledgedDuplicateId = selectPossibleDuplicate(query, matches)?.id.takeIf { distinctExternal })
        imported++
    }
    LedgerImportResult(imported, duplicates, issues)
}

private fun csvExportEquivalent(original: String, imported: String): Boolean {
    if (original == imported) return true
    val significant = original.firstOrNull { !it.isWhitespace() && !it.isISOControl() && it.category != CharCategory.FORMAT }
    val protected = original.firstOrNull()?.isISOControl() == true || (significant != null && significant in "=+-@＝＋－＠")
    return protected && "'$original" == imported
}
