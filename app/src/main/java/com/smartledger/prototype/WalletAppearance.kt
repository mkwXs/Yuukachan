package com.smartledger.prototype

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import java.math.BigInteger

internal data class WalletAccountAppearance(
    val iconRes: Int,
    val backgroundArgb: Int,
    val foregroundArgb: Int,
)

private enum class AccountIcon(val appearance: WalletAccountAppearance) {
    UNLINKED(WalletAccountAppearance(R.drawable.ic_account_unlinked, LedgerVisual.panel, LedgerVisual.muted)),
    CASH(WalletAccountAppearance(R.drawable.ic_account_cash, LedgerVisual.panel, LedgerVisual.ink)),
    BANK(WalletAccountAppearance(R.drawable.ic_account_card, 0xFFE4F1FD.toInt(), 0xFF226EAE.toInt())),
    CARD(WalletAccountAppearance(R.drawable.ic_account_card, LedgerVisual.graphite, LedgerVisual.onGraphite)),
    WALLET(WalletAccountAppearance(R.drawable.ic_account_wallet, LedgerVisual.panel, LedgerVisual.ink)),
    ALIPAY(WalletAccountAppearance(R.drawable.ic_account_wallet, 0xFFE1F3FF.toInt(), 0xFF137EBA.toInt())),
    WECHAT(WalletAccountAppearance(R.drawable.ic_account_message, 0xFFE5F7F1.toInt(), 0xFF20826D.toInt())),
    HUABEI(WalletAccountAppearance(R.drawable.ic_account_calendar, 0xFFE6F0FC.toInt(), 0xFF297BA7.toInt())),
    MEITUAN(WalletAccountAppearance(R.drawable.ic_account_calendar, LedgerVisual.accent, LedgerVisual.accentInk)),
    DOUYIN(WalletAccountAppearance(R.drawable.ic_account_calendar, LedgerVisual.graphite, LedgerVisual.onGraphite)),
    MONTHLY(WalletAccountAppearance(R.drawable.ic_account_calendar, LedgerVisual.panel, LedgerVisual.ink)),
    DEBT(WalletAccountAppearance(R.drawable.ic_account_receipt, 0xFFFBEAF0.toInt(), 0xFFB44969.toInt())),
}

internal fun walletAccountAppearance(account: WalletAccount?): WalletAccountAppearance {
    val icon = when (account?.kind) {
        null -> AccountIcon.UNLINKED
        "BANK" -> AccountIcon.BANK
        "CREDIT_CARD" -> AccountIcon.CARD
        "PAY_LATER" -> when {
            "花呗" in account.name -> AccountIcon.HUABEI
            "美团" in account.name -> AccountIcon.MEITUAN
            "抖音" in account.name -> AccountIcon.DOUYIN
            else -> AccountIcon.MONTHLY
        }
        "CASH", "E_WALLET" -> when {
            "支付宝" in account.name || "余额宝" in account.name -> AccountIcon.ALIPAY
            "微信" in account.name -> AccountIcon.WECHAT
            account.kind == "CASH" -> AccountIcon.CASH
            else -> AccountIcon.WALLET
        }
        "OTHER_DEBT", "INSTALLMENT_DEBT" -> AccountIcon.DEBT
        else -> AccountIcon.WALLET
    }
    return icon.appearance
}

internal fun walletPickerBalance(account: WalletAccount): String {
    val group = WalletKinds.find(account.kind)?.group
    if (group?.usesCreditLimit == true) {
        val available = account.availableCreditMinor ?: return "额度待设置"
        return "可用 " + formatWalletAmount(BigInteger.valueOf(available))
    }
    val amount = BigInteger.valueOf(account.amountMinor)
    return if (group == WalletGroup.OTHER_DEBT) {
        "欠款 " + formatWalletAmount(amount)
    } else {
        formatWalletAmount(amount)
    }
}

internal fun walletPickerTileBalance(account: WalletAccount): String =
    walletPickerBalance(account).removeSuffix(".00")

internal fun walletPickerColumns(screenWidthDp: Int, fontScale: Float): Int = when {
    screenWidthDp < 280 || fontScale >= 1.6f -> 2
    screenWidthDp < 340 || fontScale >= 1.3f -> 3
    else -> 4
}

internal data class WalletPickerSection(val label: String?, val accounts: List<WalletAccount?>)

internal fun walletPickerSections(accounts: List<WalletAccount>, columns: Int): List<WalletPickerSection> {
    val (credit, other) = accounts.partition { WalletKinds.find(it.kind)?.group?.usesCreditLimit == true }
    val regular = listOf(null) + other
    if (credit.isEmpty() || other.isEmpty() || accounts.size + 1 <= columns * 2) {
        return listOf(WalletPickerSection(null, regular + credit))
    }
    return listOf(WalletPickerSection(null, regular), WalletPickerSection("信用账户", credit))
}

@Composable
internal fun WalletAccountBadge(account: WalletAccount?, modifier: Modifier = Modifier) {
    val appearance = remember(account?.kind, account?.name) { walletAccountAppearance(account) }
    Box(
        modifier = modifier.size(36.dp)
            .background(Color(appearance.backgroundArgb), RoundedCornerShape(10.dp))
            .border(1.dp, Color(appearance.foregroundArgb).copy(alpha = .4f), RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(appearance.iconRes),
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = Color(appearance.foregroundArgb),
        )
    }
}
