package android.accessibilityservice

import android.content.Context
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

abstract class AccessibilityService : Context() {
    var foregroundRoot: AccessibilityNodeInfo? = null
    var interactiveWindows: List<AccessibilityWindowInfo> = emptyList()
    val windows: List<AccessibilityWindowInfo> get() = interactiveWindows
    var rootReads = 0
        private set
    val rootInActiveWindow: AccessibilityNodeInfo?
        get() {
            rootReads++
            return foregroundRoot
        }

    open fun onCreate() = Unit
    open fun onServiceConnected() = Unit
    abstract fun onAccessibilityEvent(event: AccessibilityEvent)
    abstract fun onInterrupt()
    open fun onUnbind(intent: Intent?): Boolean = false
    open fun onDestroy() = Unit
}
