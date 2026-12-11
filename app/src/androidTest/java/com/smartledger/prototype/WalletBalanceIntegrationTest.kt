package com.smartledger.prototype

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WalletBalanceIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val paidAt = Instant.parse("2025-03-02T12:00:00Z").toEpochMilli()

    @Test
    fun manualIncomeExpenseAndDeletion() = withDb {
        addAccount()
        val income = addLedgerEntry(bill("salary", 1_001, "INCOME"))
        val expense = addLedgerEntry(bill("shop", 235))
        assertTrue(income.tracksWalletBalance)
        assertTrue(expense.tracksWalletBalance)
        assertEquals("funds", expense.walletAccountId)
        assertEquals("funds", expense.walletAccountName)
        assertEquals(10_766L, balance())
        deleteLedgerEntry(income.id)
        assertEquals(9_765L, balance())
        deleteLedgerEntry(expense.id)
        deleteLedgerEntry(expense.id)
        assertEquals(10_000L, balance())
        assertTrue(ledgerDao().observeEntries().first().isEmpty())
    }

    @Test
    fun amountDirectionAndAccountEdits() = withDb {
        addAccount()
        addAccount("other", 2_000)
        val original = addLedgerEntry(bill("purchase", 300))
        val edited = editLedgerEntry(original.copy(amountMinor = 415))
        assertEquals(9_585L, balance())
        val reassigned = editLedgerEntry(edited.copy(walletAccountId = "other"))
        assertEquals(10_000L, balance())
        assertEquals(1_585L, balance("other"))
        val income = editLedgerEntry(reassigned.copy(type = "INCOME"))
        assertEquals(2_415L, balance("other"))
        val unlinked = editLedgerEntry(income.copy(walletAccountId = null))
        assertFalse(unlinked.tracksWalletBalance)
        assertEquals(2_000L, balance("other"))
        editLedgerEntry(unlinked.copy(walletAccountId = "funds"))
        assertEquals(10_415L, balance())
    }

    @Test
    fun notificationIncomeAndExpenseUseTheSelectedAccount() = withDb {
        addAccount()
        val income = candidate("income", 2_000, "INCOME")
        val expense = candidate("expense", 125)
        for (candidate in listOf(income, expense)) {
            assertTrue(paymentInboxDao().offer(candidate))
            assertEquals("funds", confirmPayment(candidate.fingerprint, candidate.bill("funds"))?.walletAccountId)
        }
        val unknown = candidate("unknown-account", 55)
        assertTrue(paymentInboxDao().offer(unknown))
        val saved = checkNotNull(confirmPayment(unknown.fingerprint, unknown.bill(null)))
        assertNull(saved.walletAccountId)
        assertFalse(saved.tracksWalletBalance)
        assertEquals(11_875L, balance())
    }

    @Test
    fun directWeChatPaymentAndReceiptUseTheSameBalanceRules() = withDb {
        addAccount()
        val expense = candidate("page", 74).copy(fromCheckoutScreen = true)
        val receipt = candidate("receipt", 250, "INCOME").copy(eventKind = "TRANSFER", fromCheckoutScreen = true)
        assertNotNull(saveConfirmedWeChatPage(expense, expense.bill("funds")))
        assertNotNull(saveConfirmedWeChatTransfer(receipt, receipt.bill("funds")))
        assertNull(saveConfirmedWeChatPage(expense, expense.bill("funds")))
        assertNull(saveConfirmedWeChatTransfer(receipt, receipt.bill("funds")))
        assertEquals(10_176L, balance())
    }

    @Test
    fun repeatedDetectionAndConcurrentConfirmationOnlyPostOnce() = withDb {
        addAccount()
        val candidate = candidate("repeated", 535)
        assertTrue(paymentInboxDao().offer(candidate))
        assertFalse(paymentInboxDao().offer(candidate))
        val results = kotlinx.coroutines.coroutineScope {
            List(4) {
                async { confirmPayment(candidate.fingerprint, candidate.bill("funds").copy(id = "concurrent-$it")) }
            }.awaitAll()
        }
        assertEquals(1, results.count { it != null })
        assertFalse(paymentInboxDao().offer(candidate))
        assertEquals(9_465L, balance())
        assertEquals(1, ledgerDao().observeEntries().first().size)
        deleteLedgerEntry(checkNotNull(results.single { it != null }).id)
        assertFalse(paymentInboxDao().offer(candidate))
        assertEquals(10_000L, balance())

        val manual = bill("manual-retry", 42)
        addLedgerEntry(manual)
        expectFailure<SQLiteConstraintException> { addLedgerEntry(manual) }
        assertEquals(9_958L, balance())
    }

    @Test
    fun cancelledAndSimulatedPaymentsDoNotAlterBalance() = withDb {
        addAccount()
        val ignored = candidate("ignored", 40)
        assertTrue(paymentInboxDao().offer(ignored))
        assertTrue(paymentInboxDao().ignore(ignored.fingerprint))
        assertNull(confirmPayment(ignored.fingerprint, ignored.bill("funds")))
        assertTrue(ledgerDao().observeEntries().first().isEmpty())

        val simulated = candidate("simulation", 50).copy(simulated = true)
        assertTrue(paymentInboxDao().offer(simulated))
        val record = checkNotNull(confirmPayment(simulated.fingerprint, simulated.bill("funds")))
        assertFalse(record.tracksWalletBalance)
        deleteLedgerEntry(record.id)
        assertEquals(10_000L, balance())
    }

    @Test
    fun refundsUseOriginalAccountAndReverseTheirOwnEffect() = withDb {
        addAccount()
        addAccount("other", 1_000)
        val expense = addLedgerEntry(bill("expense", 500))
        recordRefund(expense.id, "refund", 150, "", paidAt)
        recordRefund(expense.id, "refund", 150, "", paidAt)
        assertEquals("funds", ledgerDao().findById("refund")?.walletAccountId)
        assertEquals(9_650L, balance())
        assertEquals(1_000L, balance("other"))
        expectFailure<RefundWriteException> { recordRefund(expense.id, "over-refund", 351, "", paidAt) }
        expectFailure<RefundWriteException> { deleteLedgerEntry(expense.id) }
        deleteLedgerEntry("refund")
        assertEquals(9_500L, balance())

        val income = addLedgerEntry(bill("income", 892, "INCOME"))
        recordRefund(income.id, "return", 100, "", paidAt)
        assertEquals("EXPENSE", ledgerDao().findById("return")?.type)
        assertEquals(10_292L, balance())
        deleteLedgerEntry("return")
        assertEquals(10_392L, balance())
    }

    @Test
    fun transfersAndCreditAccountsRetainTheirRules() = withDb {
        addAccount()
        addAccount("bank", 3_000, "BANK")
        walletDao().upsert(WalletAccount("credit", "card", "CREDIT_CARD", 0, 900, 1_000))
        walletDao().upsert(WalletAccount("later", "later", "PAY_LATER", 0, 500, 500))

        saveWalletTransfer("transfer", false, "funds", "bank", 250, "", paidAt)
        saveWalletTransfer("transfer", false, "funds", "bank", 250, "", paidAt)
        assertEquals(9_750L, balance())
        assertEquals(3_250L, balance("bank"))
        saveWalletTransfer("transfer", true, "funds", "bank", 300, "", paidAt)
        assertEquals(9_700L, balance())
        assertEquals(3_300L, balance("bank"))
        deleteLedgerEntry("transfer")
        assertEquals(10_000L, balance())
        assertEquals(3_000L, balance("bank"))

        val expense = addLedgerEntry(bill("card-expense", 75, accountId = "credit"))
        assertEquals(825L, available("credit"))
        assertEquals(0L, balance("credit"))
        recordRefund(expense.id, "card-refund", 25, "", paidAt)
        assertEquals(850L, available("credit"))
        deleteLedgerEntry("card-refund")
        assertEquals(825L, available("credit"))

        val moved = editLedgerEntry(expense.copy(amountMinor = 65, walletAccountId = "later"))
        assertEquals(900L, available("credit"))
        assertEquals(435L, available("later"))
        deleteLedgerEntry(moved.id)
        saveWalletTransfer("repay", false, "funds", "credit", 50, "", paidAt)
        assertEquals(9_950L, balance())
        assertEquals(950L, available("credit"))
        deleteLedgerEntry("repay")
        assertEquals(10_000L, balance())
        assertEquals(900L, available("credit"))
        assertEquals(500L, available("later"))
    }

    @Test
    fun creditRepaymentsRestoreAvailableCreditWithoutPostingIncome() = withDb {
        addAccount()
        walletDao().upsert(WalletAccount("credit", "信用卡", "CREDIT_CARD", 0, 900, 1_000))
        walletDao().upsert(WalletAccount("later", "花呗", "PAY_LATER", 0, 350, 500))

        val repayments = listOf(
            addLedgerEntry(bill("card-payment", 50, "INCOME", "credit")),
            addLedgerEntry(bill("later-payment", 75, "INCOME", "later")),
        )
        for (repayment in repayments) {
            assertEquals("REPAYMENT", repayment.type)
            assertEquals("还款", repayment.category)
            assertTrue(repayment.tracksCredit)
            assertFalse(repayment.tracksWalletBalance)
            assertEquals(repayment, ledgerDao().findById(repayment.id))
        }
        val accounts = walletDao().observeAccounts().first()
        val totals = walletTotals(accounts)
        assertEquals(950L, available("credit"))
        assertEquals(425L, available("later"))
        assertEquals(50L.toBigInteger(), totals.creditCardDebts)
        assertEquals(75L.toBigInteger(), totals.payLaterDebts)
        assertEquals(10_000L.toBigInteger(), totals.assets)
        assertEquals(9_875L.toBigInteger(), totals.netAssets)

        addLedgerEntry(bill("actual-income", 100, "INCOME"))
        val dated = datedLedgerEntries(ledgerDao().observeEntries().first(), ZoneOffset.UTC)
        assertEquals(LedgerTotals(income = 100, expense = 0), ledgerTotals(dated))

        for (repayment in repayments) {
            deleteLedgerEntry(repayment.id)
            deleteLedgerEntry(repayment.id)
        }
        assertEquals(900L, available("credit"))
        assertEquals(350L, available("later"))
        assertEquals(10_100L, balance())
    }

    @Test
    fun confirmedCreditRepaymentRollsBackOnFailureAndOnlyPostsOnce() = withDb {
        walletDao().upsert(WalletAccount("later", "月付", "PAY_LATER", 0))
        val detected = candidate("repayment", 40, "INCOME")
        assertTrue(paymentInboxDao().offer(detected))
        expectFailure<CreditLimitNotConfiguredException> {
            confirmPayment(detected.fingerprint, detected.bill("later"))
        }
        assertNotNull(paymentInboxDao().pendingCandidate(detected.fingerprint))
        assertNull(ledgerDao().findById(detected.fingerprint))

        walletDao().upsert(WalletAccount("later", "月付", "PAY_LATER", 0, 400, 500))
        val saved = checkNotNull(confirmPayment(detected.fingerprint, detected.bill("later")))
        assertEquals("REPAYMENT", saved.type)
        assertEquals("later", saved.walletAccountId)
        assertNull(confirmPayment(detected.fingerprint, detected.bill("later")))
        assertFalse(paymentInboxDao().offer(detected))

        val repeated = detected.copy(fingerprint = "other-fingerprint")
        assertTrue(paymentInboxDao().offer(repeated))
        expectFailure<PossibleDuplicateBillException> {
            confirmPayment(repeated.fingerprint, repeated.bill("later"))
        }
        assertTrue(paymentInboxDao().ignore(repeated.fingerprint))
        assertNull(confirmPayment(repeated.fingerprint, repeated.bill("later")))
        assertEquals(440L, available("later"))
        assertEquals(listOf(saved), ledgerDao().observeEntries().first())

        val simulated = detected.copy(fingerprint = "simulated-repayment", simulated = true)
        assertTrue(paymentInboxDao().offer(simulated))
        val testBill = checkNotNull(confirmPayment(simulated.fingerprint, simulated.bill("later")))
        assertEquals("INCOME", testBill.type)
        assertFalse(testBill.tracksCredit)
        assertEquals(440L, available("later"))
    }

    @Test
    fun directWeChatReceiptKeepsItsSubtypeWhenRecordedAsRepayment() = withDb {
        walletDao().upsert(WalletAccount("credit", "信用卡", "CREDIT_CARD", 0, 600, 710))
        val receipt = candidate("receipt-to-credit", 65, "INCOME")
            .copy(eventKind = "TRANSFER", fromCheckoutScreen = true)
        val saved = checkNotNull(saveConfirmedWeChatTransfer(receipt, receipt.bill("credit")))
        assertEquals("REPAYMENT", saved.type)
        assertEquals("TRANSFER", saved.eventKind)
        assertEquals(665L, available("credit"))
        assertNull(saveConfirmedWeChatTransfer(receipt, receipt.bill("credit")))
        deleteLedgerEntry(saved.id)
        assertEquals(600L, available("credit"))
    }

    @Test
    fun repaymentEditsReverseTheOldPostingAndApplyTheNewOne() = withDb {
        addAccount()
        walletDao().upsert(WalletAccount("credit", "信用卡", "CREDIT_CARD", 0, 900, 1_000))
        walletDao().upsert(WalletAccount("later", "月付", "PAY_LATER", 0, 380, 500))
        walletDao().upsert(WalletAccount("incomplete", "花呗", "PAY_LATER", 0))

        val original = addLedgerEntry(bill("repayment", 60, "INCOME", "credit"))
        val edited = editLedgerEntry(original.copy(amountMinor = 40))
        assertEquals(940L, available("credit"))
        expectFailure<CreditLimitNotConfiguredException> {
            editLedgerEntry(edited.copy(walletAccountId = "incomplete"))
        }
        assertEquals(edited, ledgerDao().findById(edited.id))
        assertEquals(940L, available("credit"))

        val moved = editLedgerEntry(edited.copy(walletAccountId = "later"))
        assertEquals("REPAYMENT", moved.type)
        assertEquals(900L, available("credit"))
        assertEquals(420L, available("later"))

        val expense = editLedgerEntry(moved.copy(type = "EXPENSE"))
        assertEquals(340L, available("later"))
        val income = editLedgerEntry(expense.copy(type = "INCOME", walletAccountId = "funds"))
        assertEquals("INCOME", income.type)
        assertEquals(380L, available("later"))
        assertEquals(10_040L, balance())
        deleteLedgerEntry(income.id)
        assertEquals(10_000L, balance())
    }

    @Test
    fun existingCreditIncomeDoesNotChangeCreditWhenEditedOrDeleted() = withDb {
        walletDao().upsert(WalletAccount("credit", "信用卡", "CREDIT_CARD", 0, 800, 1_000))
        val legacy = bill("legacy-income", 90, "INCOME", "credit").copy(tracksCredit = true)
        ledgerDao().insert(legacy)

        val edited = editLedgerEntry(legacy.copy(amountMinor = 50, note = "旧记录"))
        assertEquals("INCOME", edited.type)
        assertEquals(800L, available("credit"))
        deleteLedgerEntry(edited.id)
        assertEquals(800L, available("credit"))
    }

    @Test
    fun creditDirectionEditChecksTheFinalExactAmountAndRollsBackOverflow() = withDb {
        walletDao().upsert(WalletAccount("credit", "信用卡", "CREDIT_CARD", 0, -1, Long.MAX_VALUE))
        val expense = addLedgerEntry(bill("large-entry", Long.MAX_VALUE, accountId = "credit"))
        assertEquals(Long.MIN_VALUE, available("credit"))

        val repayment = editLedgerEntry(expense.copy(type = "INCOME"))
        assertEquals("REPAYMENT", repayment.type)
        assertEquals(Long.MAX_VALUE - 1, available("credit"))
        expectFailure<ArithmeticException> { addLedgerEntry(bill("overflow", 2, "INCOME", "credit")) }
        assertNull(ledgerDao().findById("overflow"))
        assertEquals(Long.MAX_VALUE - 1, available("credit"))

        deleteLedgerEntry(repayment.id)
        assertEquals(-1L, available("credit"))
    }

    @Test
    fun failedLedgerInsertRevertsWalletAndPendingStatus() = withDb {
        addAccount()
        val candidate = candidate("fails", 321)
        paymentInboxDao().offer(candidate)
        val sql = openHelper.writableDatabase
        sql.execSQL(
            "CREATE TRIGGER reject_ledger BEFORE INSERT ON ledger_entries " +
                "BEGIN SELECT RAISE(ABORT, 'injected ledger insert failure'); END",
        )
        expectFailure<SQLiteConstraintException> { confirmPayment(candidate.fingerprint, candidate.bill("funds")) }
        assertEquals(10_000L, balance())
        assertNull(ledgerDao().findById(candidate.fingerprint))
        assertNotNull(paymentInboxDao().pendingCandidate(candidate.fingerprint))

        sql.execSQL("DROP TRIGGER reject_ledger")
        assertNotNull(confirmPayment(candidate.fingerprint, candidate.bill("funds")))
        assertEquals(9_679L, balance())
    }

    @Test
    fun failedAccountMoveAndBalanceOverflowLeavePreviousState() = withDb {
        addAccount()
        addAccount("full", Long.MAX_VALUE)
        val income = addLedgerEntry(bill("income", 20, "INCOME"))
        expectFailure<ArithmeticException> { editLedgerEntry(income.copy(walletAccountId = "full")) }
        assertEquals(income, ledgerDao().findById(income.id))
        assertEquals(10_020L, balance())
        assertEquals(Long.MAX_VALUE, balance("full"))

        addAccount("low", 0)
        addLedgerEntry(bill("overdrawn", 1, accountId = "low"))
        assertEquals(-1L, balance("low"))
    }

    @Test
    fun csvWithoutLocalAccountIsSafeAndCanBeLinkedExplicitly() = withDb {
        addAccount()
        val row = LedgerImportRow(
            2, "csv", LedgerImportFormat.WECHAT, 400, "EXPENSE", paidAt,
            LocalDate.parse("2025-03-02"), false, "食品", "shop", "微信支付", "",
            true, "PAYMENT", "funds",
        )
        assertEquals(1, commitLedgerImport(listOf(row), ZoneOffset.UTC).imported)
        assertEquals(1, commitLedgerImport(listOf(row), ZoneOffset.UTC).duplicates)
        val imported = checkNotNull(ledgerDao().findById("csv"))
        assertNull(imported.walletAccountId)
        assertFalse(imported.tracksWalletBalance)
        assertEquals(10_000L, balance())
        editLedgerEntry(imported.copy(walletAccountId = "funds"))
        assertEquals(9_600L, balance())
        deleteLedgerEntry(imported.id)
        assertEquals(10_000L, balance())
    }

    @Test
    fun existingFlowsInvalidateAndTheirDerivedTotalsRefresh() = withDb {
        addAccount()
        coroutineScope {
            withTimeout(10_000) {
                val walletStarted = CompletableDeferred<Unit>()
                val ledgerStarted = CompletableDeferred<Unit>()
                val accounts = async {
                    walletDao().observeAccounts().first { accounts ->
                        walletStarted.complete(Unit)
                        accounts.single().amountMinor == 9_345L
                    }
                }
                val entries = async {
                    ledgerDao().observeEntries().first { entries ->
                        ledgerStarted.complete(Unit)
                        entries.any { it.id == "live" }
                    }
                }
                walletStarted.await()
                ledgerStarted.await()
                addLedgerEntry(bill("live", 655))

                assertEquals(9_345L.toBigInteger(), walletTotals(accounts.await()).netAssets)
                val records = entries.await()
                val dated = datedLedgerEntries(records, ZoneOffset.UTC)
                val month = YearMonth.of(2025, 3)
                assertEquals(655L, ledgerTotals(dated).expense)
                val spends = dated.map { (date, entry) ->
                    BudgetSpend(YearMonth.from(date), entry.amountMinor, entry.type, entry.source, entry.currency, entry.categoryId)
                }
                assertEquals(655L, budgetUsage(spends, month, null).spentMinor)
            }
        }
    }

    @Test
    fun v13MigrationPreservesBalancesAndLegacyRowsAcrossReopen() = runBlocking {
        val name = "wallet-balance-test-${UUID.randomUUID()}.db"
        try {
            val schema = instrumentation.context.assets.open(
                "com.smartledger.prototype.LedgerDatabase/13.json",
            ).bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
            context.openOrCreateDatabase(name, 0, null).use { old ->
                val entities = schema.getJSONArray("entities")
                for (i in 0 until entities.length()) {
                    val entity = entities.getJSONObject(i)
                    fun sql(obj: JSONObject) = obj.getString("createSql")
                        .replace("\${TABLE_NAME}", entity.getString("tableName"))
                    old.execSQL(sql(entity))
                    val indices = entity.optJSONArray("indices")
                    for (j in 0 until (indices?.length() ?: 0)) old.execSQL(sql(checkNotNull(indices).getJSONObject(j)))
                }
                val setup = schema.getJSONArray("setupQueries")
                for (i in 0 until setup.length()) old.execSQL(setup.getString(i))
                old.execSQL("INSERT INTO wallet_accounts (id, name, kind, amountMinor) VALUES ('funds', 'Original', 'BANK', 8123)")
                old.execSQL("INSERT INTO ledger_categories (id, type, name, icon, sortOrder) VALUES ('custom-coffee', 'EXPENSE', '咖啡茶饮', 'heart', 40)")
                old.execSQL(
                    "INSERT INTO ledger_entries (id, amountMinor, category, merchant, note, paidAtMillis, source, currency, " +
                        "type, walletAccountId, walletAccountName, tracksCredit) VALUES " +
                        "('legacy', 500, '其他', 'legacy', 'old note', $paidAt, 'NOTIFICATION', 'CNY', 'EXPENSE', 'funds', 'Original', 1)",
                )
                old.version = 13
            }
            fun open() = Room.databaseBuilder(context, LedgerDatabase::class.java, name)
                .addMigrations(MIGRATION_13_14, MIGRATION_14_15).build()
            open().useDatabase { db ->
                val old = checkNotNull(db.ledgerDao().findById("legacy"))
                assertEquals(8_123L, db.balance())
                assertFalse(old.tracksWalletBalance)
                assertTrue(old.tracksCredit)
                assertEquals("old note", old.note)
                assertEquals("funds", old.walletAccountId)
                assertEquals("heart", db.categoryDao().findById("custom-coffee")?.icon)
                assertNull(db.categoryDao().findById("expense:coffee"))
                assertEquals("收到红包", db.categoryDao().findById("income:packet_in")?.name)
                assertTrue(defaultLedgerCategories().all { CategoryIcon.fromId(it.icon).id == it.icon })
                db.editLedgerEntry(old.copy(amountMinor = 550))
                assertEquals(8_123L, db.balance())
                db.recordRefund(old.id, "new-refund", 50, "", paidAt)
                assertEquals(8_173L, db.balance())
                db.deleteLedgerEntry("new-refund")
                db.deleteLedgerEntry(old.id)
                assertEquals(8_123L, db.balance())
                db.addLedgerEntry(bill("new", 33))
            }
            open().useDatabase { db ->
                assertEquals(8_090L, db.balance())
                assertTrue(checkNotNull(db.ledgerDao().findById("new")).tracksWalletBalance)
                db.deleteLedgerEntry("new")
                assertEquals(8_123L, db.balance())
            }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }

    private fun withDb(test: suspend LedgerDatabase.() -> Unit) = runBlocking {
        Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build().useDatabase { it.test() }
    }

    private inline fun LedgerDatabase.useDatabase(test: (LedgerDatabase) -> Unit) {
        try {
            test(this)
        } finally {
            close()
        }
    }

    private suspend fun LedgerDatabase.addAccount(id: String = "funds", amount: Long = 10_000, kind: String = "CASH") {
        walletDao().upsert(WalletAccount(id, id, kind, amount))
    }

    private suspend fun LedgerDatabase.balance(id: String = "funds"): Long =
        checkNotNull(walletDao().findById(id)).amountMinor

    private suspend fun LedgerDatabase.available(id: String): Long =
        checkNotNull(walletDao().findById(id)?.availableCreditMinor)

    private fun bill(id: String, amount: Long, type: String = "EXPENSE", accountId: String? = "funds") = LedgerEntry(
        id, amount, "其他", id, "", paidAt, "MANUAL", type = type, walletAccountId = accountId,
    )

    private fun candidate(id: String, amount: Long, type: String = "EXPENSE") =
        PaymentCandidate(amount, id, "微信支付", paidAt, id, direction = type)

    private fun PaymentCandidate.bill(accountId: String?) = LedgerEntry(
        fingerprint, amountMinor, "其他", merchant, "", paidAtMillis,
        when {
            simulated -> "SIMULATED"
            fromCheckoutScreen -> "CHECKOUT_SCREEN"
            else -> "NOTIFICATION"
        },
        type = direction, walletAccountId = accountId, channel = channel, eventKind = eventKind,
    )

    private inline fun <reified T : Throwable> expectFailure(action: () -> Unit) {
        try {
            action()
        } catch (error: Throwable) {
            if (error is T) return
            throw error
        }
        throw AssertionError("Expected ${T::class.java.simpleName}")
    }
}
