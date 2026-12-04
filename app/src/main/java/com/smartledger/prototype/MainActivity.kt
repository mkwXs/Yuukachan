package com.smartledger.prototype

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.ViewModelProvider

class MainActivity : ComponentActivity() {
    private var granted by mutableStateOf(false)
    private var overlayGranted by mutableStateOf(false)
    private var alertsAllowed by mutableStateOf(false)
    private var checkoutAccessGranted by mutableStateOf(false)
    private lateinit var viewModel: LedgerViewModel
    private val mainHandler = Handler(Looper.getMainLooper())
    private var automaticReconnectAttempted = false
    private var reconnectQueued = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val provider = ViewModelProvider(this)
        viewModel = provider[LedgerViewModel::class.java]
        val wallet = provider[WalletViewModel::class.java]
        reviewFromIntent(intent)
        setContent {
            LedgerApp(
                viewModel = viewModel,
                wallet = wallet,
                granted = granted,
                overlayGranted = overlayGranted,
                alertsAllowed = alertsAllowed,
                checkoutAccessGranted = checkoutAccessGranted,
                onOpenSettings = ::openNotificationSettings,
                onOpenCheckoutAccessibilitySettings = ::openCheckoutAccessibilitySettings,
                onOpenOverlaySettings = ::openOverlaySettings,
                onRefresh = ::refresh,
                onReconnect = ::reconnectNotificationListener,
                onPreviewOverlay = { previewOverlay() },
                onPreviewHuabei = { previewOverlay(huabei = true) },
                onPreviewRedPacket = ::previewRedPacket,
                onOpenPendingOverlay = ::openPendingOverlay,
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        reviewFromIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        Diagnostics.inForeground = true
        PaymentOverlay.onHostForeground()
        refresh()
        if (granted && !Diagnostics.connected && !automaticReconnectAttempted) {
            automaticReconnectAttempted = true
            mainHandler.postDelayed({
                if (!isDestroyed && Diagnostics.inForeground && !Diagnostics.connected && granted) {
                    reconnectNotificationListener()
                }
            }, 700)
        }
    }

    override fun onPause() {
        Diagnostics.inForeground = false
        super.onPause()
        PaymentOverlay.onHostBackground()
    }

    private fun reviewFromIntent(intent: Intent) {
        val fingerprint = intent.getStringExtra(PaymentOverlay.EXTRA_PAYMENT_FINGERPRINT) ?: return
        intent.removeExtra(PaymentOverlay.EXTRA_PAYMENT_FINGERPRINT)
        if (fingerprint.length in 1..128) viewModel.requestReview(fingerprint)
    }

    private fun refresh() {
        val listener = ComponentName(this, PaymentNotificationListener::class.java)
        granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            getSystemService(NotificationManager::class.java)
                ?.isNotificationListenerAccessGranted(listener) == true
        } else {
            packageName in NotificationManagerCompat.getEnabledListenerPackages(this)
        }
        overlayGranted = Settings.canDrawOverlays(this)
        alertsAllowed = NotificationManagerCompat.from(this).areNotificationsEnabled()
        val checkoutService = ComponentName(this, CheckoutScreenService::class.java)
        checkoutAccessGranted = getSystemService(AccessibilityManager::class.java)
            ?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_GENERIC)
            ?.any { ComponentName.unflattenFromString(it.id.orEmpty()) == checkoutService } == true
        if (!granted) {
            Diagnostics.enabled = false
        } else if (!Diagnostics.connected) {
            try {
                NotificationListenerService.requestRebind(listener)
            } catch (_: SecurityException) {
                // Notification access may have changed after the status check.
            }
        }
    }

    private fun reconnectNotificationListener() {
        if (!granted || Diagnostics.connected || reconnectQueued) return
        val listener = ComponentName(this, PaymentNotificationListener::class.java)
        reconnectQueued = true
        Diagnostics.reconnectStatus = "正在请求系统重连…"
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                NotificationListenerService.requestUnbind(listener)
            }
        } catch (_: SecurityException) {
            // Attempt the standard rebind even if the system rejected the unbind request.
        }
        // Always finish the rebind, including when the screen closes during the short retry.
        mainHandler.postDelayed({
            try {
                NotificationListenerService.requestRebind(listener)
            } catch (_: SecurityException) {
                // System access may have been revoked while reconnecting.
            } finally {
                reconnectQueued = false
            }
            mainHandler.postDelayed({
                if (!Diagnostics.connected) {
                    Diagnostics.reconnectStatus = "系统尚未连接。可在通知使用权中关掉再打开 ${getString(R.string.app_name)}。"
                }
            }, 1800)
        }, 250)
    }

    private fun openNotificationSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val component = ComponentName(this, PaymentNotificationListener::class.java)
            val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component.flattenToString())
            try {
                startActivity(detail)
                return
            } catch (_: ActivityNotFoundException) {
                // Some devices only expose the list of notification listeners.
            }
        }
        openSystemSettings(
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
            "请在手机设置中搜索「通知使用权」",
        )
    }

    private fun openCheckoutAccessibilitySettings() {
        openSystemSettings(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
            "请在手机设置中搜索「无障碍」",
        )
    }

    private fun openOverlaySettings() {
        openSystemSettings(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", packageName, null)),
            "请在手机设置中搜索「悬浮窗」或「显示在其他应用上层」",
        )
    }

    private fun previewOverlay(huabei: Boolean = false) {
        refresh()
        if (!overlayGranted) return
        if (moveTaskToBack(true)) viewModel.previewOverlay(huabei)
    }

    private fun previewRedPacket() {
        refresh()
        if (overlayGranted && moveTaskToBack(true)) viewModel.previewRedPacket()
    }

    private fun openPendingOverlay(candidate: PaymentCandidate) {
        refresh()
        if (!overlayGranted) return
        if (moveTaskToBack(true)) viewModel.showPendingOverlay(candidate)
    }

    private fun openSystemSettings(intent: Intent, hint: String) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, hint, Toast.LENGTH_LONG).show()
        }
    }
}
