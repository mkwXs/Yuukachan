package com.smartledger.prototype

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal object LedgerVisual {
    val background = 0xFFF3F9FF.toInt()
    val paper = 0xFFFFFFFF.toInt()
    val panel = 0xFFE8F3FC.toInt()
    val line = 0xFFC9DEEF.toInt()
    val ink = 0xFF18364B.toInt()
    val graphite = 0xFFE1EFFB.toInt()
    val muted = 0xFF526D82.toInt()
    val onGraphite = 0xFF18364B.toInt()
    val accent = 0xFF72C6F5.toInt()
    val accentInk = 0xFF123A52.toInt()
    val warning = 0xFFE2F3FF.toInt()
    val warningLine = 0xFF3DAFEA.toInt()
}

private val duplicateTime = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ROOT)

internal fun possibleDuplicateSummary(entry: LedgerEntry): String {
    val type = if (entry.isCreditRepayment) "还款" else when (entry.eventKind) {
        "TRANSFER" -> "转账"
        "RED_PACKET" -> "红包"
        else -> if (entry.type == "INCOME") "收入" else "支出"
    }
    val time = Instant.ofEpochMilli(entry.paidAtMillis).atZone(ZoneId.systemDefault()).format(duplicateTime)
    val amount = formatAmountMinor(entry.amountMinor)
    val currency = if (entry.currency == "CNY") "¥" else "${entry.currency} "
    return listOf(currency + amount, type, time).joinToString(" · ")
}

