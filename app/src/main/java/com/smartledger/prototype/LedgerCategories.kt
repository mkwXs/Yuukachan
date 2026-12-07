package com.smartledger.prototype

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import androidx.room.withTransaction
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "ledger_categories", indices = [Index(value = ["type", "name"], unique = true)])
data class LedgerCategory(
    @PrimaryKey val id: String,
    val type: String,
    val name: String,
    val icon: String,
    val sortOrder: Int,
)

@Dao
interface LedgerCategoryDao {
    @Query("SELECT * FROM ledger_categories ORDER BY type, sortOrder, id")
    fun observeAll(): Flow<List<LedgerCategory>>

    @Query("SELECT * FROM ledger_categories WHERE type = :type")
    suspend fun findByType(type: String): List<LedgerCategory>

    @Query("SELECT * FROM ledger_categories WHERE id = :id")
    suspend fun findById(id: String): LedgerCategory?

    @Insert
    suspend fun insert(category: LedgerCategory)

    @Update
    suspend fun update(category: LedgerCategory): Int
}

internal val defaultEntertainmentExpenseCategories = listOf(
    LedgerCategory("expense:entertainment", "EXPENSE", "娱乐", "entertainment", 5),
    LedgerCategory("expense:game", "EXPENSE", "游戏", "entertainment", 6),
    LedgerCategory("expense:merchandise", "EXPENSE", "周边", "gift", 7),
)

private val originalLedgerCategories = listOf(
    LedgerCategory("expense:food", "EXPENSE", "餐饮", "food", 0),
    LedgerCategory("expense:transit", "EXPENSE", "交通", "transit", 1),
    LedgerCategory("expense:shopping", "EXPENSE", "购物", "shopping", 2),
    LedgerCategory("expense:home", "EXPENSE", "日用", "home", 3),
    LedgerCategory("expense:other", "EXPENSE", "其他", "other", 4),
    LedgerCategory("income:salary", "INCOME", "工资", "salary", 0),
    LedgerCategory("income:bonus", "INCOME", "奖金", "bonus", 1),
    LedgerCategory("income:business", "INCOME", "经营", "business", 2),
    LedgerCategory("income:other", "INCOME", "其他", "other", 3),
)

private val builtInLedgerCategories = originalLedgerCategories + defaultEntertainmentExpenseCategories.map {
    when (it.id) {
        "expense:game" -> it.copy(icon = "games")
        "expense:merchandise" -> it.copy(icon = "merch")
        else -> it
    }
} + expandedLedgerCategories

internal fun defaultLedgerCategories(): List<LedgerCategory> = builtInLedgerCategories

internal fun initialLedgerCategories(): List<LedgerCategory> = originalLedgerCategories

internal fun chooseLedgerCategory(
    categories: List<LedgerCategory>,
    type: String,
    merchant: String,
    eventKind: String = "PAYMENT",
): LedgerCategory? {
    val suggestedName = if (type == "EXPENSE") suggestCategory(merchant) else "其他"
    val suggestedId = builtInLedgerCategories.firstOrNull { it.type == type && it.name == suggestedName }?.id
    val defaultId = builtInLedgerCategories.firstOrNull { it.type == type && it.icon == "other" }?.id
    val packetId = if (type == "INCOME") "income:packet_in" else "expense:packet_out"
    return categories.firstOrNull { eventKind == "RED_PACKET" && it.id == packetId && it.type == type }
        ?: categories.firstOrNull { it.id == suggestedId && it.type == type }
        ?: categories.firstOrNull { it.id == defaultId && it.type == type }
        ?: categories.firstOrNull { it.type == type }
}

internal fun categoryForEntry(categories: List<LedgerCategory>, entry: LedgerEntry): LedgerCategory? =
    if (entry.categoryId != null) {
        categories.firstOrNull { it.id == entry.categoryId && it.type == entry.type }
    } else {
        categories.firstOrNull { it.name == entry.category && it.type == entry.type }
    }

internal const val CATEGORY_NAME_MAX_LENGTH = 20
private val categoryNameWhitespace = Regex("[\\s\\p{Z}]+")

internal class CategoryWriteException(message: String) : IllegalArgumentException(message)

internal suspend fun LedgerDatabase.saveCategory(id: String?, type: String, name: String, icon: String) = withTransaction {
    val title = name.trim()
    if (type != "EXPENSE" && type != "INCOME") throw CategoryWriteException("请选择收入或支出分类。")
    if (title.all { it.isWhitespace() || Character.getType(it) == Character.FORMAT.toInt() }) {
        throw CategoryWriteException("请输入分类名称。")
    }
    if (title.codePointCount(0, title.length) > CATEGORY_NAME_MAX_LENGTH ||
        title.any { it.isISOControl() || it == '\u2028' || it == '\u2029' }
    ) {
        throw CategoryWriteException("分类名称最多 ${CATEGORY_NAME_MAX_LENGTH} 个字符，请使用单行文字。")
    }
    if (CategoryIcon.entries.none { it.id == icon }) {
        val thumbnail = decodeCategoryImage(icon) ?: throw CategoryWriteException("请选择有效的分类图标。")
        thumbnail.recycle()
    }

    val dao = categoryDao()
    val existing = dao.findByType(type)
    val current = id?.let { categoryId ->
        existing.firstOrNull { it.id == categoryId }
            ?: throw CategoryWriteException("这项分类已无法编辑，请返回后重试。")
    }
    val nameKey = title.categoryNameKey()
    if (existing.any { it.id != current?.id && it.name.categoryNameKey() == nameKey }) {
        throw CategoryWriteException("当前收支类型已有同名分类。")
    }
    if (current == null) {
        val sortOrder = (existing.maxOfOrNull { it.sortOrder } ?: -1) + 1
        dao.insert(LedgerCategory(UUID.randomUUID().toString(), type, title, icon, sortOrder))
    } else {
        check(dao.update(current.copy(name = title, icon = icon)) == 1)
    }
}

internal fun String.categoryNameKey(): String = Normalizer.normalize(this, Normalizer.Form.NFKC)
    .lowercase(Locale.ROOT)
    .replace(categoryNameWhitespace, " ")
    .trim()
