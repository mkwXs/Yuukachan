package com.smartledger.prototype

import androidx.room.withTransaction

/** Clear financial history/configuration atomically; category/budget/settings stores are untouched. */
internal suspend fun LedgerDatabase.resetLedgerAndWalletData(): List<String> = withTransaction {
    val inbox = paymentInboxDao()
    val reminders = inbox.resetNotificationFingerprints()
    // Archive and detach links before removing rows. Fingerprints remain as dedupe tombstones.
    inbox.archiveAllForReset()
    inbox.clearCheckoutMatchesForReset()
    ledgerDao().clearAllForReset()
    walletDao().clearAllForReset()
    reminders
}
