package com.smartledger.prototype

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.time.YearMonth

private val Context.budgetPreferences by preferencesDataStore("smartledger_budgets")

internal sealed interface BudgetLoadState {
    data object Loading : BudgetLoadState
    data class Ready(val budgets: List<MonthlyBudget>) : BudgetLoadState
    data class Failed(val message: String) : BudgetLoadState
}

internal fun Context.observeMonthlyBudgets(): Flow<BudgetLoadState> = applicationContext.budgetPreferences.data
    .map { preferences ->
        BudgetLoadState.Ready(decodeBudgetRecords(preferences.asMap().mapKeys { it.key.name })) as BudgetLoadState
    }
    .catch { error ->
        if (error is CancellationException) throw error
        emit(BudgetLoadState.Failed(if (error is BudgetDataException) error.message.orEmpty() else "无法读取本机预算，原数据未清除，请重试。"))
    }

internal suspend fun Context.saveMonthlyBudget(record: MonthlyBudget) = withContext(Dispatchers.IO) {
    validateBudget(record)
    applicationContext.budgetPreferences.edit { preferences ->
        // Do not overwrite an unreadable existing store or replace other months/categories.
        decodeBudgetRecords(preferences.asMap().mapKeys { it.key.name })
        preferences[stringPreferencesKey(budgetStorageKey(record.month, record.categoryId))] = encodeBudgetValue(record)
    }
    Unit
}

internal suspend fun Context.deleteMonthlyBudget(month: YearMonth, categoryId: String?) = withContext(Dispatchers.IO) {
    val key = stringPreferencesKey(budgetStorageKey(month, categoryId))
    applicationContext.budgetPreferences.edit { preferences ->
        decodeBudgetRecords(preferences.asMap().mapKeys { it.key.name })
        preferences.remove(key)
    }
    Unit
}
