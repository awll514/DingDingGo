package com.dingdinggo.app

import com.dingdinggo.app.exec.AccessibilityTextMatcher
import com.dingdinggo.app.exec.AccessibilityWindowFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * H5 / UCWebView 打卡按钮文案标准化与匹配规则测试。
 */
class AccessibilityLabelMatchTest {

    @Test
    fun compactLabelRemovesSpacesTabsAndNewlines() {
        assertEquals("下班打卡", AccessibilityTextMatcher.compactLabel("下班 \n\t 打卡"))
        assertEquals("上班打卡", AccessibilityTextMatcher.compactLabel(" 上班\r\n打卡 "))
    }

    @Test
    fun exactMatchHandlesSplitWhitespaceInsideButton() {
        assertTrue(AccessibilityTextMatcher.matchesExactLabel("下班打卡", "下班打卡"))
        assertTrue(AccessibilityTextMatcher.matchesExactLabel("下班 打卡", "下班打卡"))
        assertTrue(AccessibilityTextMatcher.matchesExactLabel("下班\n 打卡", "下班打卡"))
        assertFalse(AccessibilityTextMatcher.matchesExactLabel("上班打卡", "下班打卡"))
    }

    @Test
    fun containsMatchHandlesButtonWithClockAndFieldSubtitle() {
        assertTrue(AccessibilityTextMatcher.matchesContainsLabel("外勤\n下班 打卡\n18:30:02", "下班打卡"))
        assertTrue(AccessibilityTextMatcher.matchesContainsLabel("下班打卡 18:30:05", "下班打卡"))
        assertFalse(AccessibilityTextMatcher.matchesContainsLabel("考勤记录", "下班打卡"))
    }

    @Test
    fun auxiliaryActiveRootFilterIncludesDialogHostAndBlocksSystemOrSelf() {
        val self = "com.dingdinggo.app"
        assertTrue(AccessibilityWindowFilter.shouldIncludeAuxiliaryActiveRoot("android", self, hasDingTalkWindow = true))
        assertTrue(AccessibilityWindowFilter.shouldIncludeAuxiliaryActiveRoot(null, self, hasDingTalkWindow = true))
        assertTrue(AccessibilityWindowFilter.shouldIncludeAuxiliaryActiveRoot("com.google.android.webview", self, hasDingTalkWindow = true))

        assertFalse(AccessibilityWindowFilter.shouldIncludeAuxiliaryActiveRoot(self, self, hasDingTalkWindow = true))
        assertFalse(AccessibilityWindowFilter.shouldIncludeAuxiliaryActiveRoot("com.android.systemui", self, hasDingTalkWindow = true))
        assertFalse(AccessibilityWindowFilter.shouldIncludeAuxiliaryActiveRoot("com.miui.home", self, hasDingTalkWindow = true))
        assertFalse(AccessibilityWindowFilter.shouldIncludeAuxiliaryActiveRoot("com.bytedance.android.doubaoime", self, hasDingTalkWindow = true))
        assertFalse(AccessibilityWindowFilter.shouldIncludeAuxiliaryActiveRoot("com.google.android.inputmethod.latin", self, hasDingTalkWindow = true))
        assertFalse(AccessibilityWindowFilter.shouldIncludeAuxiliaryActiveRoot("android", self, hasDingTalkWindow = false))
    }
}
