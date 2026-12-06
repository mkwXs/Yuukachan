package com.smartledger.prototype

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import java.math.BigInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal sealed interface WalletState {
    data object Loading : WalletState
    data object Error : WalletState
    data class Ready(val accounts: List<WalletAccount>) : WalletState
}

internal class WalletViewModel(application: Application) : AndroidViewModel(application) {
    private val database by lazy { LedgerDatabase.get(application) }
    private val dao get() = database.walletDao()
    private var accountsJob: Job? = null

    var state by mutableStateOf<WalletState>(WalletState.Loading)
        private set
    var saving by mutableStateOf(false)
        private set
    var operationError by mutableStateOf<String?>(null)
        private set

    init {
        reload()
    }

    fun reload() {
        accountsJob?.cancel()
        state = WalletState.Loading
        accountsJob = viewModelScope.launch {
            try {
                dao.observeAccounts().collect { state = WalletState.Ready(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                state = WalletState.Error
            }
        }
    }

    suspend fun saveAccount(
        id: String,
        editing: Boolean,
        name: String,
        kind: String,
        amount: String,
        originalBalance: Long?,
        originalAvailableCredit: Long?,
        usedCredit: String = "",
        originalTotalCredit: Long? = null,
    ): Boolean {
        if (saving) return false
        val trimmed = name.trim()
        val walletKind = WalletKinds.find(kind)
        val usesCreditLimit = walletKind?.group?.usesCreditLimit == true
        val amountMinor = if (usesCreditLimit) {
            parseAvailableCredit(amount)?.takeIf { it >= 0L }
        } else {
            // A posted balance can be negative or exceed the manual entry range.
            // Keeping the current amount still permits changes to account metadata.
            parseWalletAmount(amount) ?: parseAvailableCredit(amount)?.takeIf {
                editing && walletKind?.group == WalletGroup.FUNDS && it == originalBalance
            }
        }
        val usedMinor = if (usesCreditLimit) parseAvailableCredit(usedCredit)?.takeIf { it >= 0L } else null
        operationError = when {
            trimmed.isEmpty() -> "请填写账户名称。"
            trimmed.length > 40 -> "账户名称最多 40 个字。"
            walletKind == null -> "请选择账户类型。"
            amountMinor == null && usesCreditLimit -> "请填写大于或等于 0 的总额度，最多两位小数。"
            usesCreditLimit && usedMinor == null -> "请填写已用额度。没有欠款时填 0，最多两位小数。"
            amountMinor == null -> "请输入大于或等于 0 的金额，最多两位小数。"
            else -> null
        }
        if (operationError != null || amountMinor == null) return false
        return perform("账户未能保存，请重试。") {
            database.withTransaction {
                val existing = dao.findById(id)
                if (editing && existing == null) return@withTransaction "该账户已从钱包移除。"
                if (!editing && existing != null) return@withTransaction "该账户已添加，请从钱包打开。"
                val existingGroup = existing?.let { WalletKinds.find(it.kind)?.group }
                if (existingGroup != null && existingGroup.usesCreditLimit != usesCreditLimit) {
                    return@withTransaction "请根据所需类型添加一个新账户。"
                }
                if (existingGroup == WalletGroup.FUNDS && walletKind?.group == WalletGroup.OTHER_DEBT &&
                    database.ledgerDao().hasWalletTransfer(id)
                ) {
                    return@withTransaction "此账户有关联的转账账单，无法改为欠款账户。"
                }
                if (existingGroup == WalletGroup.FUNDS && walletKind?.group == WalletGroup.OTHER_DEBT &&
                    database.ledgerDao().hasTrackedWalletBalance(id)
                ) {
                    return@withTransaction "此账户有关联的收支账单，无法改为欠款账户。"
                }

                val currentBalance = existing?.amountMinor
                if (usesCreditLimit && editing && (existing?.availableCreditMinor != originalAvailableCredit ||
                        existing?.totalCreditLimitMinor != originalTotalCredit || currentBalance != originalBalance)
                ) {
                    return@withTransaction "账户额度已更新，请重新打开账户后再保存。"
                }
                val updatingBalance = amountMinor != originalBalance
                if (!usesCreditLimit && editing && updatingBalance && currentBalance != originalBalance &&
                    amountMinor != currentBalance
                ) {
                    return@withTransaction "账户余额已更新，请重新打开账户后再修改。"
                }
                val availableCredit = usedMinor?.let { used ->
                    if (existing != null && existing.totalCreditLimitMinor == amountMinor &&
                        existing.creditDebtMinor() == BigInteger.valueOf(used)
                    ) existing.availableCreditMinor else amountMinor - used
                }
                dao.upsert(
                    WalletAccount(
                        id = id,
                        name = trimmed,
                        kind = kind,
                        amountMinor = when {
                            usesCreditLimit -> currentBalance ?: 0L
                            editing && !updatingBalance -> currentBalance ?: amountMinor
                            else -> amountMinor
                        },
                        availableCreditMinor = availableCredit,
                        totalCreditLimitMinor = amountMinor.takeIf { usesCreditLimit },
                    ),
                )
                null
            }
        }
    }

    suspend fun deleteAccount(id: String): Boolean {
        if (saving) return false
        return perform("账户未能删除，请重试。") {
            database.withTransaction {
                if (database.ledgerDao().hasWalletTransfer(id)) {
                    return@withTransaction "此账户有关联的转账账单，请先处理相关记录。"
                }
                dao.deleteById(id)
                null
            }
        }
    }

    fun clearOperationError() {
        operationError = null
    }

    private suspend fun perform(failure: String, operation: suspend () -> String?): Boolean {
        saving = true
        operationError = null
        return try {
            operationError = operation()
            operationError == null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            operationError = failure
            false
        } finally {
            saving = false
        }
    }
}
