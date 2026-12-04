package com.smartledger.prototype

import java.nio.charset.StandardCharsets
import java.time.YearMonth
import java.util.Base64

internal const val MAX_BUDGET_MINOR = 9_999_999_999L
private const val BUDGET_KEY_PREFIX = "budget_v1:"
private val budgetAmountInput = Regex("[0-9]{1,8}(?:\\.[0-9]{1,2})?")

internal class BudgetDataException(message: String) : IllegalArgumentException(message)

internal data class MonthlyBudget(
    val month: YearMonth,
    val categoryId: String?,
    val categoryName: String,
    val limitMinor: Long,
)

internal data class BudgetSpend(
    val month: YearMonth,
    val amountMinor: Long,
    val type: String,
    val source: String,
    val currency: String,
    val categoryId: String?,
)

internal data class BudgetUsage(val spentMinor: Long, val overflowed: Boolean = false)

internal data class BudgetProgress(val remainingMinor: Long, val fraction: Float, val closeToLimit: Boolean, val exceeded: Boolean)

internal fun parseBudgetAmountMinor(input: String): Long? {
    val text = input.trim()
    if (!budgetAmountInput.matches(text)) return null
    val yuan = text.substringBefore('.').toLongOrNull() ?: return null
    val minor = text.substringAfter('.', "").padEnd(2, '0').toLongOrNull() ?: return null
    return (yuan * 100 + minor).takeIf { it in 1..MAX_BUDGET_MINOR }
}

internal fun validateBudget(budget: MonthlyBudget) {
    if (budget.month.year !in 1..9999) throw BudgetDataException("请选择有效的预算月份。")
    if (budget.limitMinor !in 1..MAX_BUDGET_MINOR) throw BudgetDataException("请输入大于0、最多两位小数的预算，上限为99,999,999.99元。")
    if (budget.categoryId != null && (budget.categoryId.isBlank() || budget.categoryId.length > 128 || budget.categoryId.any(Char::isISOControl))) {
        throw BudgetDataException("预算分类无效，请重新选择。")
    }
    if (budget.categoryName.isBlank() || budget.categoryName.length > 80 || budget.categoryName.any(Char::isISOControl)) {
        throw BudgetDataException("预算分类名称无效，请重新选择。")
    }
}

internal fun budgetStorageKey(month: YearMonth, categoryId: String?): String {
    validateBudget(MonthlyBudget(month, categoryId, "预算", 1L))
    val scope = categoryId?.let { "category:${budgetBase64(it)}" } ?: "total"
    return "$BUDGET_KEY_PREFIX$month:$scope"
}

internal fun encodeBudgetValue(budget: MonthlyBudget): String {
    validateBudget(budget)
    return "1:${budget.limitMinor}:${budgetBase64(budget.categoryName)}"
}

/** A malformed existing budget is an error, never an instruction to replace the store with empty data. */
internal fun decodeBudgetRecords(values: Map<String, *>): List<MonthlyBudget> = values.mapNotNull { (key, raw) ->
    if (!key.startsWith(BUDGET_KEY_PREFIX)) return@mapNotNull null
    try {
        val name = key.removePrefix(BUDGET_KEY_PREFIX)
        if (name.length < 13 || name[7] != ':') throw BudgetDataException("预算数据格式无效。")
        val monthText = name.substring(0, 7)
        if (!Regex("[0-9]{4}-[0-9]{2}").matches(monthText)) throw BudgetDataException("预算月份格式无效。")
        val month = YearMonth.parse(monthText)
        val scope = name.substring(8)
        val categoryId = when {
            scope == "total" -> null
            scope.startsWith("category:") -> budgetUnbase64(scope.removePrefix("category:"))
            else -> throw BudgetDataException("预算范围无效。")
        }
        if (raw !is String) throw BudgetDataException("预算额度格式无效。")
        val parts = raw.split(':', limit = 3)
        if (parts.size != 3 || parts[0] != "1" || !Regex("[0-9]{1,10}").matches(parts[1])) {
            throw BudgetDataException("预算数据版本或额度无效。")
        }
        val record = MonthlyBudget(month, categoryId, budgetUnbase64(parts[2]), parts[1].toLong())
        validateBudget(record)
        if (budgetStorageKey(month, categoryId) != key) throw BudgetDataException("预算标识无效。")
        record
    } catch (error: BudgetDataException) {
        throw error
    } catch (_: Exception) {
        throw BudgetDataException("预算数据无法读取，原数据已保留，请重试。")
    }
}.sortedWith(compareBy<MonthlyBudget> { it.month }.thenBy { it.categoryId ?: "" })

/** Gross confirmed CNY expense, matching the existing ledger expense statistics. */
internal fun budgetUsage(entries: Iterable<BudgetSpend>, month: YearMonth, categoryId: String?): BudgetUsage {
    var total = 0L
    for (entry in entries) {
        if (entry.month != month || entry.type != "EXPENSE" || entry.source == "SIMULATED" ||
            entry.currency != "CNY" || entry.amountMinor <= 0 ||
            (categoryId != null && entry.categoryId != categoryId)
        ) continue
        if (Long.MAX_VALUE - total < entry.amountMinor) return BudgetUsage(Long.MAX_VALUE, overflowed = true)
        total += entry.amountMinor
    }
    return BudgetUsage(total)
}

internal fun budgetProgress(limitMinor: Long, spentMinor: Long): BudgetProgress {
    require(limitMinor > 0 && spentMinor >= 0)
    val ratio = spentMinor.toDouble() / limitMinor
    return BudgetProgress(
        remainingMinor = limitMinor - spentMinor,
        fraction = ratio.coerceIn(0.0, 1.0).toFloat(),
        closeToLimit = ratio >= .8,
        exceeded = spentMinor > limitMinor,
    )
}

private fun budgetBase64(value: String): String = Base64.getUrlEncoder().withoutPadding()
    .encodeToString(value.toByteArray(StandardCharsets.UTF_8))

private fun budgetUnbase64(value: String): String {
    val bytes = Base64.getUrlDecoder().decode(value)
    val text = String(bytes, StandardCharsets.UTF_8)
    if (!text.toByteArray(StandardCharsets.UTF_8).contentEquals(bytes) || budgetBase64(text) != value) {
        throw BudgetDataException("预算文字编码无效。")
    }
    return text
}
