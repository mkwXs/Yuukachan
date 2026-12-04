package com.smartledger.prototype

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

object PaymentAlertNotification {
    private const val CHANNEL_ID = "smartledger_pending_payments"
    private const val NOTIFICATION_ID = 1

    fun show(context: Context, candidate: PaymentCandidate): Boolean {
        if (!canPostNotifications(context)) return false

        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        val appName = context.getString(R.string.app_name)
        return try {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "待确认账单提醒", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "提示打开 $appName 查看待确认记录"
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                    setShowBadge(false)
                },
            )
            val channel = manager.getNotificationChannel(CHANNEL_ID)
            if (channel == null || channel.importance == NotificationManager.IMPORTANCE_NONE) return false

            val reviewIntent = Intent(context, MainActivity::class.java)
                .setData(
                    Uri.Builder()
                        .scheme("smartledger")
                        .authority("payment-review")
                        .appendPath(candidate.fingerprint)
                        .build(),
                )
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(PaymentOverlay.EXTRA_PAYMENT_FINGERPRINT, candidate.fingerprint)
            // Intent extras do not identify a PendingIntent. The data URI distinguishes each record.
            val review = PendingIntent.getActivity(context, 0, reviewIntent, PendingIntent.FLAG_IMMUTABLE)
            val alert = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(if (candidate.simulated) "$appName · 测试提醒" else "$appName · 待确认账单")
                .setContentText("打开应用查看。")
                .setCategory(Notification.CATEGORY_REMINDER)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setShowWhen(false)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setContentIntent(review)
                .build()

            manager.notify(candidate.fingerprint, NOTIFICATION_ID, alert)
            true
        } catch (_: SecurityException) {
            // Notification permission may have changed after the permission check.
            false
        }
    }

    private fun canPostNotifications(context: Context): Boolean =
        (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun dismiss(context: Context, fingerprint: String) {
        context.getSystemService(NotificationManager::class.java)?.cancel(fingerprint, NOTIFICATION_ID)
    }
}
