package com.smartledger.prototype

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.IOException

internal val Context.ledgerPreferences by preferencesDataStore("ledger_preferences")
private val showRedactedLogKey = booleanPreferencesKey("show_redacted_log")
internal val recognizePaymentKey = booleanPreferencesKey("recognize_payment")
internal val paymentAlertKey = booleanPreferencesKey("background_payment_alerts")
private val checkoutScreenRecognitionKey = booleanPreferencesKey("recognize_checkout_screen")

internal fun Context.paymentAlertPreference() = ledgerPreferences.data
    .map { it[paymentAlertKey] ?: false }
    .catch { error ->
        if (error is IOException) emit(false) else throw error
    }
internal fun Context.paymentRecognitionPreference() = ledgerPreferences.data
    .map { it[recognizePaymentKey] ?: false }
    .catch { error ->
        if (error is IOException) emit(false) else throw error
    }

internal fun Context.checkoutScreenRecognitionPreference(): Flow<Boolean> = ledgerPreferences.data
    .map { it[checkoutScreenRecognitionKey] ?: false }
    .catch { error ->
        if (error is IOException) emit(false) else throw error
    }

@Composable
fun PermissionScreen(
    granted: Boolean,
    overlayGranted: Boolean,
    alertsAllowed: Boolean,
    checkoutAccessGranted: Boolean,
    onOpenSettings: () -> Unit,
    onOpenCheckoutAccessibilitySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onRefresh: () -> Unit,
    onReconnect: () -> Unit,
    onPreviewOverlay: () -> Unit,
    onPreviewHuabei: () -> Unit,
    onPreviewRedPacket: () -> Unit,
    onPreviewNotification: () -> Unit,
) {
    val storeContext = LocalContext.current.applicationContext
    val store = storeContext.ledgerPreferences
    val visibility = remember(store) {
        store.data.map { it[showRedactedLogKey] ?: true }
            .catch { error ->
                if (error is IOException) emit(true) else throw error
            }
    }
    val showLogs by visibility.collectAsState(initial = true)
    val recognitionPreference = remember(store) { storeContext.paymentRecognitionPreference() }
    val recognizePayments by recognitionPreference.collectAsState(initial = false)
    val scope = rememberCoroutineScope()
    var changingRecognition by remember { mutableStateOf(false) }
    var recognitionError by remember { mutableStateOf(false) }
    var savingPreference by remember { mutableStateOf(false) }
    var preferenceError by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("通知诊断", style = MaterialTheme.typography.titleLarge)
            val access = if (granted) "已开启" else "未开启"
            val connection = if (Diagnostics.connected) "已连接" else "未连接"
            Text("系统授权：$access\n服务连接：$connection")
            Text("支持微信和支付宝的资金通知，以及美团月付、抖音月付的支出通知。")
            Button(onClick = onOpenSettings) { Text("打开系统通知使用权设置") }
            if (granted && !Diagnostics.connected) {
                OutlinedButton(onClick = onReconnect) { Text("重连通知监听") }
                Diagnostics.reconnectStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            } else {
                OutlinedButton(onClick = onRefresh) { Text("重新检查授权") }
            }
            SettingSwitch(
                label = "启用本次诊断",
                checked = Diagnostics.enabled,
                enabled = granted && Diagnostics.connected,
                onChange = { Diagnostics.enabled = it },
            )
            SettingSwitch(
                label = "启用支付识别",
                checked = recognizePayments,
                enabled = !changingRecognition && (granted || recognizePayments),
                onChange = { enabled ->
                    changingRecognition = true
                    recognitionError = false
                    if (!enabled) PaymentOverlay.dismissOrigin(PaymentPromptOrigin.NOTIFICATION)
                    scope.launch {
                        try {
                            store.edit { it[recognizePaymentKey] = enabled }
                        } catch (_: IOException) {
                            recognitionError = true
                        } finally {
                            changingRecognition = false
                        }
                    }
                },
            )
            if (recognitionError) Text("无法保存识别设置，请重试。", color = MaterialTheme.colorScheme.error)
            if (recognizePayments && !Diagnostics.connected) Text("等待系统连接通知监听服务。")
            Diagnostics.paymentStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            OutlinedButton(
                onClick = { Diagnostics.scanActivePayments?.invoke() },
                enabled = granted && Diagnostics.connected,
            ) { Text("检查通知栏中的支付通知") }
            Text("只检查近 24 小时仍在通知栏的受支持应用通知。", style = MaterialTheme.typography.bodySmall)
            Diagnostics.scanStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
    CheckoutRecognitionSettings(
        accessGranted = checkoutAccessGranted,
        overlayGranted = overlayGranted,
        onOpenAccessibilitySettings = onOpenCheckoutAccessibilitySettings,
    )
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("悬浮提醒", style = MaterialTheme.typography.titleLarge)
            Text(if (overlayGranted) "系统悬浮窗：已开启" else "系统悬浮窗：未开启")
            Diagnostics.overlayStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Text("识别到支付后，可直接在底部面板选择资金账户、分类并保存。")
            OutlinedButton(onClick = onOpenOverlaySettings) { Text("打开系统悬浮窗设置") }
            if (overlayGranted) {
                OutlinedButton(onClick = onPreviewOverlay) { Text("退出到后台并测试记账面板") }
                OutlinedButton(onClick = onPreviewHuabei) { Text("测试支付宝花呗记账面板") }
                OutlinedButton(onClick = onPreviewRedPacket) { Text("测试红包待核对面板") }
            }
        }
    }

    BackgroundAlertSettings(alertsAllowed, onRefresh, onPreviewNotification)

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingSwitch(
                label = "显示脱敏记录",
                checked = showLogs,
                enabled = !savingPreference,
                onChange = { selected ->
                    savingPreference = true
                    preferenceError = false
                    scope.launch {
                        try {
                            store.edit { it[showRedactedLogKey] = selected }
                        } catch (_: IOException) {
                            preferenceError = true
                        } finally {
                            savingPreference = false
                        }
                    }
                },
            )
            if (preferenceError) Text("无法保存显示偏好，请重试。", color = MaterialTheme.colorScheme.error)
            if (showLogs) {
                Text("本次运行的记录", style = MaterialTheme.typography.titleMedium)
                if (Diagnostics.rows.isEmpty()) Text("暂无记录")
                else {
                    OutlinedButton(onClick = Diagnostics::clear) { Text("清空屏幕记录") }
                    Diagnostics.rows.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}

@Composable
private fun CheckoutRecognitionSettings(
    accessGranted: Boolean,
    overlayGranted: Boolean,
    onOpenAccessibilitySettings: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val preference = remember(context) { context.checkoutScreenRecognitionPreference() }
    val enabled by preference.collectAsState(initial = false)
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val serviceName = stringResource(R.string.checkout_screen_service_name)

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("应用内支付识别", style = MaterialTheme.typography.titleLarge)
            Text("开启后在本机检查美团、抖音和支付宝前台页面的可访问文字，识别付款结果；微信仅检查转账收款结果页，识别已收款收入。支付宝页面匹配花呗付款。付款、收款和账单确认都由你操作。")
            val access = if (accessGranted) "已开启" else "未开启"
            val connection = if (Diagnostics.checkoutConnected && accessGranted) "已连接" else "未连接"
            Text("无障碍授权：$access\n服务连接：$connection")
            OutlinedButton(onClick = onOpenAccessibilitySettings) { Text("打开系统无障碍设置") }
            if (!accessGranted) {
                Text("在系统设置中开启「$serviceName」。", style = MaterialTheme.typography.bodySmall)
            }
            SettingSwitch(
                label = "启用应用内支付识别",
                checked = enabled,
                enabled = !saving && (accessGranted || enabled),
                onChange = { selected ->
                    saving = true
                    error = false
                    scope.launch {
                        try {
                            context.ledgerPreferences.edit {
                                it[checkoutScreenRecognitionKey] = selected && accessGranted
                            }
                        } catch (_: IOException) {
                            error = true
                        } finally {
                            saving = false
                        }
                    }
                },
            )
            if (accessGranted && enabled && !Diagnostics.checkoutConnected) {
                Text("正在等待系统连接识别服务。", style = MaterialTheme.typography.bodySmall)
            }
            if (accessGranted && enabled && !overlayGranted) {
                Text("要在其他应用上弹出确认面板，请开启下方的悬浮窗权限。", style = MaterialTheme.typography.bodySmall)
            }
            if (accessGranted && enabled && Diagnostics.checkoutConnected) {
                Diagnostics.checkoutStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            if (error) Text("无法保存应用内识别设置，请重试。", color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun BackgroundAlertSettings(
    alertsAllowed: Boolean,
    onRefresh: () -> Unit,
    onPreview: () -> Unit,
) {
    val context = LocalContext.current
    val storeContext = context.applicationContext
    val preference = remember(storeContext) { storeContext.paymentAlertPreference() }
    val enabled by preference.collectAsState(initial = false)
    val scope = rememberCoroutineScope()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        onRefresh()
    }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("通知栏提醒", style = MaterialTheme.typography.titleLarge)
            Text("优先显示记账面板。面板无法打开时，可在通知栏收到后备提醒。")
            SettingSwitch(
                label = "启用通知栏提醒",
                checked = enabled,
                enabled = !saving,
                onChange = { selected ->
                    saving = true
                    error = null
                    scope.launch {
                        try {
                            storeContext.ledgerPreferences.edit { it[paymentAlertKey] = selected }
                        } catch (_: IOException) {
                            error = "无法保存通知栏提醒设置。"
                        } finally {
                            saving = false
                        }
                    }
                },
            )
            if (enabled) {
                Text(if (alertsAllowed) "系统通知：已允许" else "系统通知：未允许")
                if (alertsAllowed) {
                    OutlinedButton(onClick = onPreview) { Text("发送测试通知") }
                } else {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        OutlinedButton(onClick = { permission.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                            Text("允许发送通知")
                        }
                    }
                    OutlinedButton(onClick = {
                        try {
                            context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                        } catch (_: ActivityNotFoundException) {
                            error = "请在系统的应用通知权限中找到 ${context.getString(R.string.app_name)}。"
                        }
                    }) { Text("打开系统通知设置") }
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun SettingSwitch(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
