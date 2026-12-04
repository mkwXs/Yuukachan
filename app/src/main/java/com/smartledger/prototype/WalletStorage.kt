package com.smartledger.prototype

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "wallet_accounts")
data class WalletAccount(
    @PrimaryKey val id: String,
    val name: String,
    val kind: String,
    val amountMinor: Long,
    val availableCreditMinor: Long? = null,
    val totalCreditLimitMinor: Long? = null,
)

@Dao
interface WalletDao {
    @Query("SELECT * FROM wallet_accounts ORDER BY name COLLATE NOCASE ASC, id ASC")
    fun observeAccounts(): Flow<List<WalletAccount>>

    @Query("SELECT * FROM wallet_accounts WHERE id = :id")
    suspend fun findById(id: String): WalletAccount?

    @Query("UPDATE wallet_accounts SET availableCreditMinor = :amount WHERE id = :id")
    suspend fun setAvailableCredit(id: String, amount: Long): Int

    @Query("UPDATE wallet_accounts SET amountMinor = :amount WHERE id = :id")
    suspend fun setBalance(id: String, amount: Long): Int

    @Upsert
    suspend fun upsert(account: WalletAccount)

    @Query("DELETE FROM wallet_accounts WHERE id = :id")
    suspend fun deleteById(id: String): Int

    @Query("DELETE FROM wallet_accounts")
    suspend fun clearAllForReset(): Int
}
