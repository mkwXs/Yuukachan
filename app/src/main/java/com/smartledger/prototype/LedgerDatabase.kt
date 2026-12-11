package com.smartledger.prototype

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "ledger_entries",
    indices = [Index(value = ["paidAtMillis", "id"]), Index(value = ["refundOfEntryId"])]
)
data class LedgerEntry(
    @PrimaryKey val id: String,
    val amountMinor: Long,
    val category: String,
    val merchant: String,
    val note: String,
    val paidAtMillis: Long,
    val source: String,
    val currency: String = "CNY",
    val type: String = "EXPENSE",
    @ColumnInfo(defaultValue = "''") val channel: String = "",
    val walletAccountId: String? = null,
    val walletAccountName: String? = null,
    @ColumnInfo(defaultValue = "'PAYMENT'") val eventKind: String = "PAYMENT",
    @ColumnInfo(defaultValue = "0") val tracksCredit: Boolean = false,
    val categoryId: String? = null,
    val transferToAccountId: String? = null,
    val transferToAccountName: String? = null,
    val refundOfEntryId: String? = null,
    @ColumnInfo(defaultValue = "0") val tracksWalletBalance: Boolean = false,
)

@Dao
interface LedgerDao {
    @Query("SELECT * FROM ledger_entries ORDER BY paidAtMillis DESC, id DESC")
    fun observeEntries(): Flow<List<LedgerEntry>>

    @Query("SELECT * FROM ledger_entries WHERE id = :id")
    suspend fun findById(id: String): LedgerEntry?

    @Query("SELECT COALESCE(SUM(amountMinor), 0) FROM ledger_entries WHERE refundOfEntryId = :originalId")
    suspend fun refundedAmountMinor(originalId: String): Long

    @Query(
        """
        SELECT * FROM ledger_entries
        WHERE amountMinor = :amountMinor AND currency = :currency
            AND paidAtMillis BETWEEN :earliest AND :latest
            AND (type IN ('EXPENSE', 'INCOME') OR (:includeRepayments AND type = 'REPAYMENT'))
            AND refundOfEntryId IS NULL
            AND (:direction IS NULL OR type = :direction OR (:direction = 'INCOME' AND type = 'REPAYMENT'))
            AND (:excludedId IS NULL OR id != :excludedId)
            AND (:simulated = (source = 'SIMULATED'))
        """,
    )
    suspend fun findSimilarBillCandidates(
        amountMinor: Long,
        currency: String,
        earliest: Long,
        latest: Long,
        direction: String?,
        excludedId: String?,
        simulated: Boolean,
        includeRepayments: Boolean = false,
    ): List<LedgerEntry>

    @Query(
        """
        SELECT EXISTS (
            SELECT 1 FROM ledger_entries
            WHERE type = 'TRANSFER' AND (walletAccountId = :accountId OR transferToAccountId = :accountId)
        )
        """,
    )
    suspend fun hasWalletTransfer(accountId: String): Boolean

    @Query("SELECT EXISTS (SELECT 1 FROM ledger_entries WHERE walletAccountId = :accountId AND tracksWalletBalance = 1)")
    suspend fun hasTrackedWalletBalance(accountId: String): Boolean

    @Insert
    suspend fun insert(entry: LedgerEntry)

    @Update
    suspend fun update(entry: LedgerEntry): Int

    @Query("DELETE FROM ledger_entries WHERE id = :id")
    suspend fun deleteById(id: String): Int

    @Query("DELETE FROM ledger_entries")
    suspend fun clearAllForReset(): Int
}

@Database(
    entities = [
        LedgerEntry::class,
        PaymentInboxRecord::class,
        WalletAccount::class,
        CheckoutPaymentMatch::class,
        LedgerCategory::class,
    ],
    version = 15,
    exportSchema = true,
)
abstract class LedgerDatabase : RoomDatabase() {
    abstract fun ledgerDao(): LedgerDao
    abstract fun paymentInboxDao(): PaymentInboxDao
    abstract fun walletDao(): WalletDao
    abstract fun categoryDao(): LedgerCategoryDao

    companion object {
        @Volatile
        private var instance: LedgerDatabase? = null

        fun get(context: Context): LedgerDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    LedgerDatabase::class.java,
                    "smartledger.db",
                ).addMigrations(
                    MIGRATION_1_2,
                    MIGRATION_2_3,
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                    MIGRATION_7_8,
                    MIGRATION_8_9,
                    MIGRATION_9_10,
                    MIGRATION_10_11,
                    MIGRATION_11_12,
                    MIGRATION_12_13,
                    MIGRATION_13_14,
                    MIGRATION_14_15,
                )
                    .addCallback(SEED_LEDGER_CATEGORIES)
                    .build().also { instance = it }
            }
    }
}

private val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE ledger_entries ADD COLUMN channel TEXT NOT NULL DEFAULT ''")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS payment_inbox (
                fingerprint TEXT NOT NULL PRIMARY KEY,
                amountMinor INTEGER NOT NULL,
                merchant TEXT NOT NULL,
                channel TEXT NOT NULL,
                paidAtMillis INTEGER NOT NULL,
                simulated INTEGER NOT NULL,
                pending INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS index_payment_inbox_pending_paidAtMillis_fingerprint
            ON payment_inbox (pending, paidAtMillis, fingerprint)
            """.trimIndent(),
        )
    }
}

private val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS wallet_accounts (
                id TEXT NOT NULL PRIMARY KEY,
                name TEXT NOT NULL,
                kind TEXT NOT NULL,
                amountMinor INTEGER NOT NULL
            )
            """.trimIndent(),
        )
    }
}

private val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE ledger_entries ADD COLUMN walletAccountId TEXT")
        db.execSQL("ALTER TABLE ledger_entries ADD COLUMN walletAccountName TEXT")
        db.execSQL("ALTER TABLE payment_inbox ADD COLUMN fundingHint TEXT NOT NULL DEFAULT ''")
    }
}

private val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE ledger_entries ADD COLUMN eventKind TEXT NOT NULL DEFAULT 'PAYMENT'")
        db.execSQL("ALTER TABLE payment_inbox ADD COLUMN direction TEXT NOT NULL DEFAULT 'EXPENSE'")
        db.execSQL("ALTER TABLE payment_inbox ADD COLUMN eventKind TEXT NOT NULL DEFAULT 'PAYMENT'")
        db.execSQL("ALTER TABLE payment_inbox ADD COLUMN reviewRequired INTEGER NOT NULL DEFAULT 0")
    }
}

private val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE wallet_accounts ADD COLUMN availableCreditMinor INTEGER")
        db.execSQL("ALTER TABLE ledger_entries ADD COLUMN tracksCredit INTEGER NOT NULL DEFAULT 0")
    }
}

private val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE payment_inbox ADD COLUMN fromCheckoutScreen INTEGER NOT NULL DEFAULT 0")
        db.execSQL(
            """
            CREATE TABLE checkout_payment_matches (
                fingerprint TEXT NOT NULL PRIMARY KEY,
                signature TEXT NOT NULL,
                source INTEGER NOT NULL,
                paidAtMillis INTEGER NOT NULL,
                fundingHint TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX index_checkout_payment_matches_signature_source_paidAtMillis
            ON checkout_payment_matches (signature, source, paidAtMillis)
            """.trimIndent(),
        )
    }
}

private val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE ledger_entries ADD COLUMN categoryId TEXT")
        db.execSQL(
            """
            CREATE TABLE ledger_categories (
                id TEXT NOT NULL PRIMARY KEY,
                type TEXT NOT NULL,
                name TEXT NOT NULL,
                icon TEXT NOT NULL,
                sortOrder INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE UNIQUE INDEX index_ledger_categories_type_name ON ledger_categories (type, name)")
        db.seedLedgerCategories(initialLedgerCategories())
        db.execSQL(
            """
            UPDATE ledger_entries SET categoryId = (
                SELECT id FROM ledger_categories
                WHERE ledger_categories.type = ledger_entries.type
                    AND ledger_categories.name = ledger_entries.category
            )
            """.trimIndent(),
        )
    }
}

private val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE ledger_entries ADD COLUMN transferToAccountId TEXT")
        db.execSQL("ALTER TABLE ledger_entries ADD COLUMN transferToAccountName TEXT")
        db.execSQL("ALTER TABLE payment_inbox ADD COLUMN confirmedLedgerId TEXT")
    }
}

private val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE payment_inbox ADD COLUMN archived INTEGER NOT NULL DEFAULT 0")
        // Version 9 kept the link after confirmation and erased the display fields.
        db.execSQL(
            """
            UPDATE payment_inbox SET
                amountMinor = (SELECT amountMinor FROM ledger_entries WHERE id = confirmedLedgerId),
                merchant = (SELECT merchant FROM ledger_entries WHERE id = confirmedLedgerId),
                channel = (SELECT channel FROM ledger_entries WHERE id = confirmedLedgerId),
                paidAtMillis = (SELECT paidAtMillis FROM ledger_entries WHERE id = confirmedLedgerId),
                simulated = (SELECT source = 'SIMULATED' FROM ledger_entries WHERE id = confirmedLedgerId),
                direction = (SELECT type FROM ledger_entries WHERE id = confirmedLedgerId),
                eventKind = (SELECT eventKind FROM ledger_entries WHERE id = confirmedLedgerId),
                fromCheckoutScreen = (SELECT source = 'CHECKOUT_SCREEN' FROM ledger_entries WHERE id = confirmedLedgerId)
            WHERE confirmedLedgerId IS NOT NULL AND paidAtMillis = 0
                AND EXISTS (SELECT 1 FROM ledger_entries WHERE id = confirmedLedgerId)
            """.trimIndent(),
        )
        db.execSQL(
            """
            UPDATE payment_inbox SET archived = 1
            WHERE confirmedLedgerId IS NOT NULL AND paidAtMillis = 0
                AND NOT EXISTS (SELECT 1 FROM ledger_entries WHERE id = confirmedLedgerId)
            """.trimIndent(),
        )
    }
}

private val MIGRATION_10_11 = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE ledger_entries ADD COLUMN refundOfEntryId TEXT")
        db.execSQL("CREATE INDEX index_ledger_entries_refundOfEntryId ON ledger_entries (refundOfEntryId)")
    }
}

private val MIGRATION_11_12 = object : Migration(11, 12) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE wallet_accounts ADD COLUMN totalCreditLimitMinor INTEGER")
    }
}

private val MIGRATION_12_13 = object : Migration(12, 13) {
    override fun migrate(db: SupportSQLiteDatabase) {
        defaultEntertainmentExpenseCategories.forEach { category ->
            db.execSQL(
                """
                INSERT OR IGNORE INTO ledger_categories (id, type, name, icon, sortOrder)
                SELECT ?, ?, ?, ?, COALESCE(MAX(sortOrder), -1) + 1
                FROM ledger_categories WHERE type = ?
                """.trimIndent(),
                arrayOf(category.id, category.type, category.name, category.icon, category.type),
            )
        }
    }
}

internal val MIGRATION_13_14 = object : Migration(13, 14) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // Existing balances were maintained manually. Keep them as entered.
        db.execSQL("ALTER TABLE ledger_entries ADD COLUMN tracksWalletBalance INTEGER NOT NULL DEFAULT 0")
    }
}

internal val MIGRATION_14_15 = object : Migration(14, 15) {
    override fun migrate(db: SupportSQLiteDatabase) {
        val nameKeys = mutableSetOf<Pair<String, String>>()
        db.query("SELECT type, name FROM ledger_categories").use { cursor ->
            while (cursor.moveToNext()) {
                nameKeys += cursor.getString(0) to cursor.getString(1).categoryNameKey()
            }
        }
        expandedLedgerCategories.forEach { category ->
            if (nameKeys.add(category.type to category.name.categoryNameKey())) {
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO ledger_categories (id, type, name, icon, sortOrder)
                    SELECT ?, ?, ?, ?, COALESCE(MAX(sortOrder), -1) + 1
                    FROM ledger_categories WHERE type = ?
                    """.trimIndent(),
                    arrayOf(category.id, category.type, category.name, category.icon, category.type),
                )
            }
        }
    }
}

private val SEED_LEDGER_CATEGORIES = object : RoomDatabase.Callback() {
    override fun onCreate(db: SupportSQLiteDatabase) {
        db.seedLedgerCategories(defaultLedgerCategories())
    }
}

private fun SupportSQLiteDatabase.seedLedgerCategories(categories: List<LedgerCategory>) {
    categories.forEach { category ->
        execSQL(
            "INSERT INTO ledger_categories (id, type, name, icon, sortOrder) VALUES (?, ?, ?, ?, ?)",
            arrayOf(category.id, category.type, category.name, category.icon, category.sortOrder),
        )
    }
}
