package com.smartledger.prototype

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private enum class AccountActivityFilter(val label: String) {
    All("全部"), Income("收入"), Expense("支出"), Transfer("转账");

    fun includes(entry: LedgerEntry): Boolean = when (this) {
        All -> true
        Income -> entry.type == "INCOME"
        Expense -> entry.type == "EXPENSE"
        Transfer -> entry.type == "TRANSFER"
    }
}

private val accountActivityDate = DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.ROOT)
private val accountActivityClock = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

/** Account relationships use persisted IDs, never a name match or an inferred transaction source. */
@Composable
internal fun WalletAccountActivity(
    account: WalletAccount,
    history: LedgerHistory,
    categories: List<LedgerCategory>,
    onRetry: () -> Unit,
    onOpenBill: (LedgerEntry) -> Unit,
) {
    val date = rememberLedgerDate()
    var filter by rememberSaveable(account.id) { mutableStateOf(AccountActivityFilter.All) }
    val linked = remember(history, account.id) {
        (history as? LedgerHistory.Loaded)?.entries.orEmpty()
            .filter { entry ->
                entry.walletAccountId == account.id ||
                    (entry.type == "TRANSFER" && entry.transferToAccountId == account.id)
            }
            .sortedWith(compareByDescending<LedgerEntry> { it.paidAtMillis }.thenByDescending { it.id })
    }
    val visible = remember(linked, filter) { linked.filter(filter::includes) }
    val byDate = remember(visible, date.zone) {
        visible.groupBy { Instant.ofEpochMilli(it.paidAtMillis).atZone(date.zone).toLocalDate() }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item("account-header") { AccountActivityHeader(account) }
        item("activity-filters") {
            Text("账户流水", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AccountActivityFilter.entries.forEach { item ->
                    LedgerChoiceChip(item.label, filter == item) { filter = item }
                }
            }
            Text(
                "仅显示已关联此账户的账单，未关联记录不会自动归入。测试账单会单独标记，不调整余额或额度。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            if (history is LedgerHistory.Loaded) {
                Text("共 ${visible.size} 笔", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 5.dp))
            }
        }
        when (history) {
            LedgerHistory.Loading -> item("loading") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            LedgerHistory.Unavailable -> item("load-error") {
                ActivityPanel {
                    Text("无法读取账户流水", color = MaterialTheme.colorScheme.error)
                    OutlinedButton(onClick = onRetry) { Text("重新读取账单") }
                }
            }
            is LedgerHistory.Loaded -> {
                if (visible.isEmpty()) {
                    item("empty") {
                        ActivityPanel {
                            Text(if (linked.isEmpty()) "此账户暂无已关联账单" else "没有符合筛选的流水",
                                style = MaterialTheme.typography.titleMedium)
                            Text(
                                "保存账单时选择此资金账户后，记录才会出现在这里。账户转入、转出和关联退款也会显示；未关联账单请到账单页核对并编辑。",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                } else {
                    byDate.forEach { (day, entries) ->
                        item("account-date-$day") {
                            Text(
                                "${day.format(accountActivityDate)}${if (day == date.today) " · 今天" else ""}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                        items(entries, key = { it.id }) { entry ->
                            AccountActivityRow(account.id, entry, categories, date.zone) { onOpenBill(entry) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountActivityHeader(account: WalletAccount) {
    val kind = WalletKinds.find(account.kind)
    val group = kind?.group
    val credit = group?.usesCreditLimit == true
    val amount = when {
        credit -> account.creditDebtMinor()?.negate()
        group == WalletGroup.OTHER_DEBT -> BigInteger.valueOf(account.amountMinor).negate()
        else -> BigInteger.valueOf(account.amountMinor)
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                WalletAccountBadge(account)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(account.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(kind?.label.orEmpty(), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(if (credit || group == WalletGroup.OTHER_DEBT) "未还欠款" else "账户余额",
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(amount?.let(::formatWalletAmount) ?: "待补全", style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold, color = if (amount?.signum() == -1) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            if (credit) {
                Text(
                    account.availableCreditMinor?.let {
                        val label = if (account.totalCreditLimitMinor == null) "原额度" else "可用额度"
                        "$label ${formatWalletAmount(BigInteger.valueOf(it))}"
                    } ?: "额度待填写",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (amount == null) Text("请点右上角编辑，补全总额度和已用额度。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun AccountActivityRow(
    accountId: String,
    entry: LedgerEntry,
    categories: List<LedgerCategory>,
    zone: ZoneId,
    onClick: () -> Unit,
) {
    val transfer = entry.type == "TRANSFER"
    val outgoing = transfer && entry.walletAccountId == accountId
    val repayment = entry.isCreditRepayment
    val creditsAccount = if (transfer) !outgoing else entry.type == "INCOME" || repayment
    val refund = entry.refundOfEntryId != null || entry.eventKind == "REFUND"
    val category = categoryForEntry(categories, entry)
    val categoryName = category?.name ?: entry.category.ifBlank { "未分类" }
    val direction = when {
        transfer -> if (outgoing) "账户转出" else "账户转入"
        refund -> if (creditsAccount) "收到退款" else "退还款项"
        repayment -> "还款"
        creditsAccount -> "收入"
        else -> "支出"
    }
    val counterpart = if (outgoing) entry.transferToAccountName else entry.walletAccountName
    val title = if (transfer) counterpart?.takeIf(String::isNotBlank)?.let { "$direction · $it" } ?: direction
        else entry.merchant.ifBlank { if (refund || repayment) direction else categoryName }
    val value = BigInteger.valueOf(entry.amountMinor).abs()
    val number = formatWalletAmount(value).removePrefix("¥")
    val sign = if (creditsAccount) "+" else "−"
    val currency = if (entry.currency == "CNY") "¥" else "${entry.currency} "
    val clock = remember(entry.paidAtMillis, zone) { Instant.ofEpochMilli(entry.paidAtMillis).atZone(zone).format(accountActivityClock) }
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            CategoryGlyph(if (transfer || repayment) "transfer" else category?.icon ?: if (refund) "bill" else "other", Modifier.size(24.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOf(clock, direction, categoryName.takeUnless { transfer || repayment }.orEmpty(), entry.channel)
                    .filter(String::isNotBlank).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (entry.source == "SIMULATED") Text("测试账单 · 不调整余额或额度",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                if (entry.note.isNotBlank()) Text(entry.note, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text("$sign$currency$number", modifier = Modifier.widthIn(max = 155.dp),
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, textAlign = TextAlign.End,
                color = if (creditsAccount) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun ActivityPanel(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}
