package com.smartledger.prototype

import java.io.Writer
import java.time.YearMonth

internal data class LedgerExportPeriod(val month: YearMonth, val yearly: Boolean) {
    val label: String get() = if (yearly) month.year.toString() else month.toString()
    val filename: String get() = "Yuukachan-$label-分类收支.csv"
}

internal fun writeLedgerCsv(
    writer: Writer,
    period: LedgerExportPeriod,
    entries: List<DatedLedgerEntry>,
    categories: List<LedgerCategory>,
) {
    val selected = ledgerPeriodEntries(entries, period.month, period.yearly)
    val totals = ledgerTotals(selected)
    writer.append('\uFEFF')
    writer.csvRow("记录类型", "统计期间", "日期", "收支方向", "分类", "金额（元）", "商户或来源", "账户", "渠道", "备注")

    for ((type, direction, total) in listOf(
        Triple("EXPENSE", "支出", totals.expense),
        Triple("INCOME", "收入", totals.income),
    )) {
        writer.csvRow("期间合计", period.label, "", direction, "合计", formatAmountMinor(total), "", "", "", "")
        for (category in ledgerCategoryTotals(selected, categories, type)) {
            writer.csvRow(
                "分类汇总", period.label, "", direction, category.name,
                formatAmountMinor(category.amountMinor), "", "", "", "",
            )
        }
    }

    for ((date, entry) in selected) {
        val category = categoryForEntry(categories, entry)?.name ?: entry.category.ifBlank { "未分类" }
        writer.csvRow(
            if (entry.eventKind == "REFUND") "退款明细" else "账单明细",
            period.label, date.toString(), if (entry.type == "INCOME") "收入" else "支出",
            category, formatAmountMinor(entry.amountMinor), entry.merchant, entry.walletAccountName.orEmpty(),
            entry.channel, entry.note,
        )
    }
}

private fun Writer.csvRow(vararg fields: String) {
    fields.forEachIndexed { index, field ->
        if (index > 0) append(',')
        append('"')
        append(spreadsheetText(field).replace("\"", "\"\""))
        append('"')
    }
    append("\r\n")
}

private fun spreadsheetText(value: String): String {
    val text = value.replace('\u0000', '\uFFFD')
    val content = text.firstOrNull { !it.isWhitespace() && !it.isISOControl() && it.category != CharCategory.FORMAT }
    val leadingControl = text.firstOrNull()?.isISOControl() == true
    // Quoting handles CSV syntax. A leading apostrophe keeps formula-like text as text.
    return if (leadingControl || (content != null && content in "=+-@＝＋－＠")) "'$text" else text
}
