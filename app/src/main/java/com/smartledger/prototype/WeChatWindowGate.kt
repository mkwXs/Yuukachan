package com.smartledger.prototype

internal data class WeChatReadScope(val page: WeChatPaymentPage?)

/** Activity names are hints. An unnamed or mismatched active window must prove the full receipt. */
internal class WeChatWindowGate {
    private var activityWindowId: Int? = null
    private var page: WeChatPaymentPage? = null
    private var excludedWindowId: Int? = null

    fun onStateChanged(windowId: Int, className: String): Boolean {
        val knownPage = weChatPaymentPageForActivity(className)
        if (className.startsWith("com.tencent.mm.") && !genericContainer.any(className::startsWith)) {
            if (knownPage == null && (excludedClassPrefixes.any(className::startsWith) ||
                    excludedScreenSuffixes.any(className::endsWith))) {
                exclude(windowId)
            } else {
                activityWindowId = windowId
                page = knownPage
                if (excludedWindowId == windowId) excludedWindowId = null
            }
        } else if (excludedWindowId == windowId &&
            (className in genericWindowStates || genericContainer.any(className::startsWith))
        ) {
            // An OEM can reuse the chat host window ID for a native receipt. Only full structure
            // can then qualify, since this event does not establish a payment activity identity.
            excludedWindowId = null
        }
        return acceptsContent(windowId)
    }

    fun acceptsContent(windowId: Int): Boolean = windowId != excludedWindowId

    fun scopeFor(activeWindowId: Int): WeChatReadScope? =
        if (!acceptsContent(activeWindowId)) null else WeChatReadScope(page.takeIf { activityWindowId == activeWindowId })

    fun exclude(windowId: Int) {
        excludedWindowId = windowId
        if (activityWindowId == windowId) page = null
    }

    fun clear() {
        activityWindowId = null
        page = null
        excludedWindowId = null
    }

    private companion object {
        val excludedClassPrefixes = listOf(
            "com.tencent.mm.ui.chatting.", "com.tencent.mm.plugin.fts.", "com.tencent.mm.plugin.sns.",
        )
        val genericContainer = listOf("com.tencent.mm.ui.widget.", "com.tencent.mm.framework.app.")
        val genericWindowStates = setOf(
            "android.widget.FrameLayout", "android.app.Dialog", "android.widget.LinearLayout", "android.view.ViewGroup",
        )
        val excludedScreenSuffixes = listOf(
            "LauncherUI", "ChattingUI", "HistoryUI", "RecordUI", "RecordsUI", "PrepareUI", "PwdUI", "PasswordUI",
        )
    }
}
