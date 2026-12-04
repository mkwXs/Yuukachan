package com.smartledger.prototype

import androidx.compose.runtime.*
import android.util.Log

object Diagnostics {
 var connected by mutableStateOf(false)
 var checkoutConnected by mutableStateOf(false)
 var checkoutStatus by mutableStateOf<String?>(null)
 var enabled by mutableStateOf(false)
 var paymentStatus by mutableStateOf<String?>(null)
 var scanStatus by mutableStateOf<String?>(null)
 internal var paymentScanReport by mutableStateOf<PaymentScanReport?>(null)
 internal var paymentScanRunning by mutableStateOf(false)
 var reconnectStatus by mutableStateOf<String?>(null)
 var overlayStatus by mutableStateOf<String?>(null)
 var scanActivePayments: (() -> Unit)? = null
 var inForeground = false
 var rows by mutableStateOf(listOf<String>())
 fun add(message: String) {
  rows = (listOf(message) + rows).take(30)
  Log.d("SmartLedger", message)
 }
 fun clear() { rows = emptyList() }
}
object PaymentParser {
 val allowed = PaymentSources.packages
 private val amount = Regex("(?:[¥￥]\\s*([0-9]+(?:\\.[0-9]{1,2})?)(?![0-9.])|([0-9]+(?:\\.[0-9]{1,2})?)\\s*元)")
 fun candidates(pkg: String, title: String, text: String): List<String> {
  if (pkg !in allowed) return emptyList()
  return amount.findAll("$title $text").map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.distinct().take(5).toList()
 }
}
