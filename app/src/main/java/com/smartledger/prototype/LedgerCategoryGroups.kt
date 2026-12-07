package com.smartledger.prototype

internal data class LedgerCategoryGroup(
    val id: String,
    val name: String,
    val icon: String,
    val categoryIds: List<String>,
)

internal data class GroupedLedgerCategories(val group: LedgerCategoryGroup, val categories: List<LedgerCategory>)

private fun group(type: String, id: String, name: String, icon: String, vararg categories: String) =
    LedgerCategoryGroup("$type:$id", name, icon, categories.map { "$type:$it" })

private val expenseGroups = listOf(
    group("expense", "dining", "餐饮生鲜", "food", "food", "breakfast", "delivery", "coffee", "snacks", "groceries", "supermarket"),
    group("expense", "commute", "交通出行", "transit", "transit", "taxi", "cycling", "rail", "flight", "fuel", "parking", "auto_service"),
    group("expense", "household", "居家生活", "home", "home", "rent", "utilities", "telecom", "property", "furniture", "cleaning", "service"),
    group("expense", "retail", "购物美护", "shopping", "shopping", "clothing", "beauty", "haircut", "electronics", "express"),
    group("expense", "wellness", "医疗健康", "health", "hospital", "medicine", "dental", "insurance", "fitness"),
    group("expense", "learning", "学习育儿", "study", "tuition", "books", "children", "office"),
    group("expense", "leisure", "娱乐旅行", "entertainment", "entertainment", "game", "merchandise", "pet", "cinema", "subscription", "hotel", "sightseeing"),
    group("expense", "social", "人情公益", "gift", "gifts", "packet_out", "support", "charity"),
    group("expense", "other", "费用其他", "other", "fees", "tax", "other"),
)

private val incomeGroups = listOf(
    group("income", "work", "工资劳务", "salary", "salary", "bonus", "overtime", "commission", "freelance", "royalty"),
    group("income", "assets", "经营理财", "investment", "business", "rent_income", "interest", "investment", "dividend", "resale"),
    group("income", "personal", "人情往来", "gift_income", "gift_income", "packet_in", "family_income"),
    group("income", "support", "补贴报销", "reimbursement", "rebate", "reimbursement", "scholarship", "benefits", "settlement", "prize"),
    group("income", "other", "其他收入", "other", "other"),
)

private val ledgerCategoryGroups = expenseGroups + incomeGroups
private val groupByCategoryId = ledgerCategoryGroups.flatMap { group -> group.categoryIds.map { it to group.id } }.toMap()

private val groupByDefaultName by lazy {
    defaultLedgerCategories().mapNotNull { category ->
        groupByCategoryId[category.id]?.let { (category.type to category.name.categoryNameKey()) to it }
    }.toMap()
}

internal fun LedgerCategory.groupId(): String =
    groupByCategoryId[id] ?: groupByDefaultName[type to name.categoryNameKey()]
    ?: if (type == "INCOME") incomeGroups.last().id else expenseGroups.last().id

internal fun groupLedgerCategories(categories: List<LedgerCategory>, query: String = ""): List<GroupedLedgerCategories> {
    val queryKey = query.categoryNameKey()
    val grouped = categories.groupBy(LedgerCategory::groupId)
    return ledgerCategoryGroups.mapNotNull { group ->
        val members = grouped[group.id] ?: return@mapNotNull null
        val matching = if (group.name.categoryNameKey().contains(queryKey)) members
            else members.filter { it.name.categoryNameKey().contains(queryKey) }
        matching.takeIf { it.isNotEmpty() }?.let { GroupedLedgerCategories(group, it) }
    }
}
