package com.smartledger.prototype

import java.time.YearMonth

private val december = YearMonth.of(2026, 12)
private val january = YearMonth.of(2027, 1)
private fun budget(month: YearMonth = december, id: String? = null, name: String = "总预算", limit: Long = 300_000L) =
    MonthlyBudget(month, id, name, limit)
private fun spend(amount: Long, type: String = "EXPENSE", source: String = "MANUAL", currency: String = "CNY",
                  id: String? = "expense:food", month: YearMonth = december) =
    BudgetSpend(month, amount, type, source, currency, id)
private fun fails(block: () -> Unit): Boolean = try { block(); false } catch (_: BudgetDataException) { true }
private fun stored(vararg records: MonthlyBudget): Map<String, String> = records.associate {
    budgetStorageKey(it.month, it.categoryId) to encodeBudgetValue(it)
}

fun main() {
    val checks = listOf<Pair<String, () -> Boolean>>(
        "integer yuan converts exactly to minor units" to { parseBudgetAmountMinor("3000") == 300_000L },
        "single decimal digit is cents padded on the right" to { parseBudgetAmountMinor("36.8") == 3680L },
        "minimum one cent is retained" to { parseBudgetAmountMinor("0.01") == 1L },
        "maximum representable input is accepted exactly" to { parseBudgetAmountMinor("99999999.99") == MAX_BUDGET_MINOR },
        "surrounding whitespace is harmless" to { parseBudgetAmountMinor(" 12.30 ") == 1230L },
        "zero and negative budget limits reject" to { listOf("0", "0.00", "-1", "+1").all { parseBudgetAmountMinor(it) == null } },
        "ambiguous and non-decimal inputs reject" to { listOf("", ".5", "1.", "1,000", "1e3", "NaN", "∞", "￥12", "1 2").all { parseBudgetAmountMinor(it) == null } },
        "more than two decimal places reject rather than round" to { parseBudgetAmountMinor("1.001") == null },
        "amount input cannot overflow" to { parseBudgetAmountMinor("9999999999999999999999999.99") == null },
        "month total round-trips through stored preference strings" to { decodeBudgetRecords(stored(budget())) == listOf(budget()) },
        "Chinese names and delimiters round-trip losslessly" to {
            val original = budget(id = "expense:custom/卡片", name = "餐饮:咖啡 / 美食☕")
            decodeBudgetRecords(stored(original)) == listOf(original)
        },
        "same category in different months has different storage keys" to { budgetStorageKey(december, "food") != budgetStorageKey(january, "food") },
        "month total never collides with category named total" to { budgetStorageKey(december, null) != budgetStorageKey(december, "total") },
        "category key preserves case" to { budgetStorageKey(december, "Food") != budgetStorageKey(december, "food") },
        "all independent scopes survive a decode" to {
            val records = listOf(budget(), budget(id = "food", name = "餐饮", limit = 80_000), budget(january))
            decodeBudgetRecords(stored(*records.toTypedArray())).toSet() == records.toSet()
        },
        "updating one stored key leaves other month and category intact" to {
            val otherMonth = budget(january)
            val category = budget(id = "food", name = "餐饮")
            val changed = budget(limit = 200_000L)
            val values = stored(budget(), otherMonth, category).toMutableMap()
            values[budgetStorageKey(december, null)] = encodeBudgetValue(changed)
            decodeBudgetRecords(values).toSet() == setOf(changed, otherMonth, category)
        },
        "stored snapshot name remains available after rename or removal" to {
            val original = budget(id = "category-id", name = "原分类名称")
            decodeBudgetRecords(stored(original)).single().categoryName == "原分类名称"
        },
        "unknown non-budget preferences are not treated as budgets" to { decodeBudgetRecords(mapOf("other_option" to true)).isEmpty() },
        "invalid existing payload fails instead of silently clearing records" to {
            fails { decodeBudgetRecords(stored(budget()) + (budgetStorageKey(december, "food") to "bad-record")) }
        },
        "unknown persisted record version fails safely" to { fails { decodeBudgetRecords(mapOf(budgetStorageKey(december, null) to "2:100:5oC76aKE566X")) } },
        "non-string preference value fails safely" to { fails { decodeBudgetRecords(mapOf(budgetStorageKey(december, null) to 100L)) } },
        "zero persisted limit rejects" to { fails { decodeBudgetRecords(mapOf(budgetStorageKey(december, null) to "1:0:5oC76aKE566X")) } },
        "overflowing persisted limit rejects" to { fails { decodeBudgetRecords(mapOf(budgetStorageKey(december, null) to "1:99999999999999999999:5oC76aKE566X")) } },
        "noncanonical persisted base64 cannot alias a budget key" to {
            fails { decodeBudgetRecords(mapOf("budget_v1:2026-12:category:Zg==" to "1:100:6aSQ6aWu")) }
        },
        "invalid month is never reinterpreted" to { fails { decodeBudgetRecords(mapOf("budget_v1:2026-13:total" to "1:100:5oC76aKE566X")) } },
        "blank category identifiers reject" to { fails { validateBudget(budget(id = "")) } },
        "control characters in category identifiers reject" to { fails { validateBudget(budget(id = "bad\nkey")) } },
        "blank category snapshot names reject" to { fails { validateBudget(budget(name = "  ")) } },
        "direct invalid model limits reject even without UI validation" to { fails { encodeBudgetValue(budget(limit = -100L)) } },
        "direct oversized model limits reject" to { fails { encodeBudgetValue(budget(limit = MAX_BUDGET_MINOR + 1)) } },
        "gross spending includes confirmed manual and recognized expenses" to {
            budgetUsage(listOf(spend(10_000), spend(2000, source = "CHECKOUT_SCREEN"), spend(3000, source = "NOTIFICATION")), december, null).spentMinor == 15_000L
        },
        "income and received refunds do not silently offset gross budget spending" to {
            budgetUsage(listOf(spend(10_000), spend(5000, type = "INCOME")), december, null).spentMinor == 10_000L
        },
        "simulation, internal transfer, non-CNY and invalid amounts exclude" to {
            budgetUsage(listOf(spend(100, source = "SIMULATED"), spend(100, type = "TRANSFER"), spend(100, currency = "USD"), spend(0), spend(-5)), december, null).spentMinor == 0L
        },
        "budget spending respects its calendar month" to { budgetUsage(listOf(spend(100), spend(200, month = january)), december, null).spentMinor == 100L },
        "category budget sums only the same stable category identifier" to { budgetUsage(listOf(spend(100, id = "food"), spend(200, id = "travel")), december, "food").spentMinor == 100L },
        "uncategorized entries still count in total without leaking into another category" to {
            val entries = listOf(spend(100, id = null))
            budgetUsage(entries, december, null).spentMinor == 100L && budgetUsage(entries, december, "food").spentMinor == 0L
        },
        "sum overflow is explicit and never wraps into a small or negative value" to {
            val used = budgetUsage(listOf(spend(Long.MAX_VALUE), spend(1)), december, null)
            used.overflowed && used.spentMinor == Long.MAX_VALUE
        },
        "no-spend budget has complete remaining allowance" to { budgetProgress(1000, 0) == BudgetProgress(1000, 0f, false, false) },
        "80 percent threshold is exact" to { !budgetProgress(1000, 799).closeToLimit && budgetProgress(1000, 800).closeToLimit },
        "fully used budget is not yet exceeded" to { budgetProgress(1000, 1000).remainingMinor == 0L && !budgetProgress(1000, 1000).exceeded },
        "overspend exposes signed remaining and clamps visual progress" to { budgetProgress(1000, 1200) == BudgetProgress(-200, 1f, true, true) },
        "very large valid usage cannot overflow remaining calculation" to { budgetProgress(1, Long.MAX_VALUE).remainingMinor == 1L - Long.MAX_VALUE },
    )
    var passed = 0
    val failed = mutableListOf<String>()
    for ((name, test) in checks) {
        val result = try { test() } catch (_: Throwable) { false }
        if (result) passed++ else failed.add(name)
    }
    failed.forEach { println("FAILED: $it") }
    println("Budget rules: $passed/${checks.size} passed")
    check(failed.isEmpty()) { "Budget regression failures: ${failed.size}" }
}
