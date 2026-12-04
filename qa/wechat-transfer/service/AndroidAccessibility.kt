package android.view.accessibility

import android.os.Build

class AccessibilityEvent(
    val eventType: Int,
    val packageName: CharSequence?,
    val className: CharSequence?,
    val windowId: Int,
    val isPassword: Boolean = false,
    val isAccessibilityDataSensitive: Boolean = false,
    val text: List<CharSequence?> = emptyList(),
    val contentDescription: CharSequence? = null,
    private val sourceNode: AccessibilityNodeInfo? = null,
    windowChanges: Int = 0,
) {
    private val changes = windowChanges
    val windowChanges: Int
        get() {
            check(Build.VERSION.SDK_INT >= 28) { "windowChanges requires API 28" }
            return changes
        }
    var sourceReads = 0
        private set
    val source: AccessibilityNodeInfo?
        get() {
            sourceReads++
            return sourceNode
        }

    companion object {
        const val TYPE_VIEW_CLICKED = 1
        const val TYPE_WINDOW_STATE_CHANGED = 32
        const val TYPE_NOTIFICATION_STATE_CHANGED = 64
        const val TYPE_WINDOW_CONTENT_CHANGED = 2048
        const val TYPE_ANNOUNCEMENT = 16384
        const val TYPE_WINDOWS_CHANGED = 4194304
        const val WINDOWS_CHANGE_ADDED = 1
        const val WINDOWS_CHANGE_REMOVED = 2
        const val WINDOWS_CHANGE_ACTIVE = 32
        const val WINDOWS_CHANGE_FOCUSED = 64
    }
}

class AccessibilityNodeInfo(
    val packageName: CharSequence?,
    val windowId: Int,
    val text: CharSequence? = null,
    val contentDescription: CharSequence? = null,
    val isPassword: Boolean = false,
    val isEditable: Boolean = false,
    val isAccessibilityDataSensitive: Boolean = false,
    val isVisibleToUser: Boolean = true,
    private val children: List<AccessibilityNodeInfo> = emptyList(),
) {
    val childCount: Int get() = children.size
    fun getChild(index: Int): AccessibilityNodeInfo? = children.getOrNull(index)
    fun recycle() = Unit
}

class AccessibilityWindowInfo(
    val id: Int,
    val type: Int,
    val isActive: Boolean = false,
    val isFocused: Boolean = false,
    val root: AccessibilityNodeInfo?,
) {
    fun recycle() = Unit

    companion object {
        const val TYPE_APPLICATION = 1
        const val TYPE_INPUT_METHOD = 2
        const val TYPE_SYSTEM = 3
        const val TYPE_ACCESSIBILITY_OVERLAY = 4
    }
}
