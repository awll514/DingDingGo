package com.dingdinggo.app

import com.dingdinggo.app.exec.PunchEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 打卡结果判定测试。
 *
 * ## 为什么这个测试比真机验证更有价值
 *
 * 真机验证一次打卡要在用户的考勤系统里留一条真实记录，
 * 失败重试就是重复记录 —— 代价太高，不能用来跑边界用例。
 *
 * 而判定逻辑（[PunchEngine.judgeResult]）是纯函数，
 * 可以覆盖真机上几乎不可能构造出来的场景：
 *   · 极速打卡（进页面时已经打好了）
 *   · 上班已打、下班未打的混淆态
 *   · 页面同时出现成功与失败文案的脏数据
 *   · 网络异常
 *
 * 这些用例直接决定了"打卡结果能不能被正确返回"。
 */
class PunchResultJudgeTest {

    // ---------- 成功信号 ----------

    @Test
    fun successCardIsRecognized() {
        val blob = "考勤打卡 09:30 打卡成功 查看详情"
        val r = PunchEngine.judgeResult(blob, alreadyDoneBefore = false, doneNow = false)
        assertEquals("打卡成功", r)
    }

    @Test
    fun allSuccessVariantsWork() {
        // 钉钉不同版本/不同班次的成功文案
        listOf("打卡成功", "考勤成功", "打卡完成", "更新成功").forEach { word ->
            val r = PunchEngine.judgeResult(
                "页面文本 $word 其他内容",
                alreadyDoneBefore = false,
                doneNow = false,
            )
            assertEquals(word, r)
        }
    }

    // ---------- 失败信号优先 ----------

    @Test
    fun failureWinsOverSuccess() {
        // 脏数据：同时出现成功与失败文案。
        // 必须判失败 —— 报成功而实际没打上是最坏的结果。
        val blob = "打卡成功 但是 不在打卡范围"
        val r = PunchEngine.judgeResult(blob, alreadyDoneBefore = false, doneNow = true)
        assertNull("失败信号必须优先于成功信号", r)
    }

    @Test
    fun networkErrorIsFailure() {
        val blob = "打卡失败 网络异常，请稍后重试"
        assertNull(PunchEngine.judgeResult(blob, false, false))
    }

    @Test
    fun outOfRangeIsFailure() {
        val blob = "不在打卡范围 请在公司范围内打卡"
        assertNull(PunchEngine.judgeResult(blob, false, false))
    }

    // ---------- 极速打卡 / 状态翻转 ----------

    @Test
    fun fastPunchStateFlipIsSuccess() {
        // 极速打卡：没有"打卡成功"卡片，但状态从"未打卡"变成"已打卡"
        val blob = "上班09:30 09:30已打卡"
        val r = PunchEngine.judgeResult(blob, alreadyDoneBefore = false, doneNow = true)
        assertNotNull("状态由未打卡变为已打卡应判成功", r)
        assertEquals("目标时段由未打卡变为已打卡（极速打卡/卡片更新）", r)
    }

    @Test
    fun alreadyDoneBeforeDoesNotCountAsSuccess() {
        // 【关键用例】上班早就打过了，现在点下班卡但没打上。
        // 页面顶部依然显示"上班 09:30已打卡"。
        // 如果无脑认"已打卡 = 成功"，就会把漏打的下班卡报成成功。
        val blob = "上班09:30 09:30已打卡 下班18:30 未打卡"
        val r = PunchEngine.judgeResult(blob, alreadyDoneBefore = true, doneNow = true)
        assertNull("点击前就已完成，不能算本次成功", r)
    }

    @Test
    fun doneButNoFlipIsNull() {
        // 点击前后都是未完成 → 没打上
        val blob = "上班09:30 未打卡 下班18:30 未打卡"
        assertNull(PunchEngine.judgeResult(blob, false, false))
    }

    @Test
    fun flipAfterClickWithNoSuccessText() {
        // 点了按钮，钉钉只静默更新状态卡，不弹成功提示
        val blob = "上班09:30 09:30已打卡"
        val r = PunchEngine.judgeResult(blob, alreadyDoneBefore = false, doneNow = true)
        assertNotNull(r)
    }

    // ---------- 空/异常输入 ----------

    @Test
    fun emptyBlobIsNotSuccess() {
        assertNull(PunchEngine.judgeResult("", false, false))
    }

    @Test
    fun irrelevantTextIsNotSuccess() {
        val blob = "消息 工作台 通讯录 更多"
        assertNull(PunchEngine.judgeResult(blob, false, false))
    }

    @Test
    fun successTextWithoutDoneFlagStillWorks() {
        // 有些版本成功卡片文案出现，但状态卡的 done 标记还没刷新
        val r = PunchEngine.judgeResult("打卡成功", alreadyDoneBefore = false, doneNow = false)
        assertEquals("打卡成功", r)
    }

    // ---------- 组合场景矩阵 ----------

    @Test
    fun fullMatrix() {
        data class Case(
            val name: String,
            val blob: String,
            val before: Boolean,
            val now: Boolean,
            val expectSuccess: Boolean,
        )

        val cases = listOf(
            Case("普通成功", "打卡成功", false, true, true),
            Case("普通成功但状态未刷新", "打卡成功", false, false, true),
            Case("极速打卡", "09:30已打卡", false, true, true),
            Case("之前就打过", "09:30已打卡", true, true, false),
            Case("完全没反应", "上班09:30 未打卡", false, false, false),
            Case("网络失败", "网络异常", false, false, false),
            Case("失败优先", "打卡成功 不在打卡范围", false, true, false),
            Case("空白页", "", false, false, false),
        )

        for (c in cases) {
            val r = PunchEngine.judgeResult(c.blob, c.before, c.now)
            if (c.expectSuccess) {
                assertNotNull("用例[" + c.name + "] 应判成功", r)
            } else {
                assertNull("用例[" + c.name + "] 应判失败", r)
            }
        }
    }

    @Test
    fun spacedMiddotAndQuickPunchSignalsAreRecognizedRespectingKind() {
        assertEquals(
            "上班打卡·成功",
            PunchEngine.judgeResult("09:30:02 上班打卡 · 成功", alreadyDoneBefore = false, doneNow = false, kind = com.dingdinggo.app.data.db.PunchKind.CLOCK_IN),
        )
        assertNull(
            PunchEngine.judgeResult("09:30:02 上班打卡 · 成功", alreadyDoneBefore = false, doneNow = false, kind = com.dingdinggo.app.data.db.PunchKind.CLOCK_OUT),
        )
        assertEquals(
            "极速打卡·成功",
            PunchEngine.judgeResult("极速打卡·成功 09:29:58", alreadyDoneBefore = false, doneNow = false, kind = com.dingdinggo.app.data.db.PunchKind.CLOCK_IN),
        )
        assertEquals(
            "极速打卡成功",
            PunchEngine.judgeResult("已进入考勤范围 极速打卡成功", alreadyDoneBefore = false, doneNow = false, kind = com.dingdinggo.app.data.db.PunchKind.CLOCK_OUT),
        )
    }

    @Test
    fun alreadyPunchedDialogMatchesClockInAndManualOnlyWhenShiftMatches() {
        val dialogBlob = "你已经打过卡了 已经打过卡了，上班时间以最早打卡时间为准 我知道了"

        // 弹窗遮挡底层状态卡导致 doneNow=false，以及点击前已打过但弹窗确认，均应判上班打卡成功
        assertEquals(
            "钉钉提示已打过卡（已经打过卡了，上班时间以最早打卡时间为准）",
            PunchEngine.judgeResult(dialogBlob, alreadyDoneBefore = false, doneNow = false, kind = com.dingdinggo.app.data.db.PunchKind.CLOCK_IN),
        )
        assertEquals(
            "钉钉提示已打过卡（已经打过卡了，上班时间以最早打卡时间为准）",
            PunchEngine.judgeResult(dialogBlob, alreadyDoneBefore = true, doneNow = true, kind = com.dingdinggo.app.data.db.PunchKind.CLOCK_IN),
        )
        assertNotNull(
            PunchEngine.judgeResult(dialogBlob, alreadyDoneBefore = false, doneNow = false, kind = com.dingdinggo.app.data.db.PunchKind.MANUAL),
        )
        // 上班「已经打过卡了」提示绝不能误判为下班打卡成功
        assertNull(
            PunchEngine.judgeResult(dialogBlob, alreadyDoneBefore = false, doneNow = false, kind = com.dingdinggo.app.data.db.PunchKind.CLOCK_OUT),
        )
        // 失败信号仍优先于「已经打过卡了」弹窗
        assertNull(
            PunchEngine.judgeResult("你已经打过卡了 网络异常", alreadyDoneBefore = false, doneNow = false, kind = com.dingdinggo.app.data.db.PunchKind.CLOCK_IN),
        )
        // 通用「你已经打过卡了」（无班次提示）在点击后判定中放行
        assertNotNull(
            PunchEngine.judgeResult("你已经打过卡了 我知道了", alreadyDoneBefore = false, doneNow = false, kind = com.dingdinggo.app.data.db.PunchKind.CLOCK_IN),
        )
        assertNotNull(
            PunchEngine.judgeResult("你已经打过卡了 我知道了", alreadyDoneBefore = false, doneNow = false, kind = com.dingdinggo.app.data.db.PunchKind.CLOCK_OUT),
        )
        assertNotNull(
            PunchEngine.judgeResult("你已经打过卡了 我知道了", alreadyDoneBefore = false, doneNow = false, kind = com.dingdinggo.app.data.db.PunchKind.MANUAL),
        )
        // 仅可见弹窗窗口文本时仍能识别为考勤页面
        org.junit.Assert.assertTrue(PunchEngine.isAttendancePage(dialogBlob))
    }

    @Test
    fun sessionExpiredDialogIsDetectedAndPreventsReadyAttendancePage() {
        val dialogText = "页面停留时间过长，请退出考勤重新进入 取消 确定"
        assertNotNull(com.dingdinggo.app.exec.DingTalkUi.containsSessionExpiredDialog(dialogText))
        assertNotNull(
            com.dingdinggo.app.exec.DingTalkUi.containsSessionExpiredDialog(
                "页面停留时间过长,请退出考勤重新进入",
            ),
        )
        assertNotNull(
            "真实截图折行（重\\n新进入）与全页文本仍必须命中",
            com.dingdinggo.app.exec.DingTalkUi.containsSessionExpiredDialog(
                "广州丰程商贸有限公司 上班09:30 09:24已打卡 下班18:30 未打卡 页面停留时间过长，请退出考勤重\n新进入 取消 确定 12月8日 周二 18:30:09",
            ),
        )
        org.junit.Assert.assertFalse(
            "考勤页出现停留超时弹窗时，不能再判为就绪考勤页",
            PunchEngine.isAttendancePage(
                "上班09:30 09:28已打卡 下班18:30 18:31已打卡 $dialogText",
            ),
        )
    }

    @Test
    fun evaluateVerifyStepDetectsSessionExpiredImmediatelyWithoutBeingFooledByStaleHistory() {
        val expiredLiveText = "上班09:30 09:24已打卡 下班18:30 未打卡 页面停留时间过长，请退出考勤重\n新进入 取消 确定"
        val decision = PunchEngine.evaluateVerifyStep(
            liveText = expiredLiveText,
            combinedBlob = "历史事件 $expiredLiveText",
            alreadyDoneBefore = false,
            doneNow = false,
            kind = com.dingdinggo.app.data.db.PunchKind.CLOCK_OUT,
        )
        assertEquals(PunchEngine.VerifyStepDecision.SessionExpired, decision)

        // 恢复重进后 liveText 已干净，哪怕 combinedBlob 里仍残存旧弹窗文案也不能误触发 SessionExpired
        val recoveredDecision = PunchEngine.evaluateVerifyStep(
            liveText = "上班09:30 09:24已打卡 下班18:30 未打卡 下班打卡",
            combinedBlob = "残留缓存 页面停留时间过长，请退出考勤重新进入",
            alreadyDoneBefore = false,
            doneNow = false,
            kind = com.dingdinggo.app.data.db.PunchKind.CLOCK_OUT,
        )
        assertEquals(PunchEngine.VerifyStepDecision.Pending, recoveredDecision)

        // 成功信号优先于其他分支
        val successDecision = PunchEngine.evaluateVerifyStep(
            liveText = "18:30 下班打卡·成功",
            combinedBlob = "18:30 下班打卡·成功",
            alreadyDoneBefore = false,
            doneNow = true,
            kind = com.dingdinggo.app.data.db.PunchKind.CLOCK_OUT,
        )
        org.junit.Assert.assertTrue(successDecision is PunchEngine.VerifyStepDecision.Success)

        // 失败信号能正确识别
        val failureDecision = PunchEngine.evaluateVerifyStep(
            liveText = "不在打卡范围",
            combinedBlob = "不在打卡范围",
            alreadyDoneBefore = false,
            doneNow = false,
            kind = com.dingdinggo.app.data.db.PunchKind.CLOCK_OUT,
        )
        assertEquals(PunchEngine.VerifyStepDecision.Failure("不在打卡范围"), failureDecision)
    }

    @Test
    fun mainScreenWithPunchNotificationPreviewIsNotAttendancePage() {
        val mainWithMorningSuccess =
            "消息 协作 工作台 通讯录 日历 待办 打卡 通话 工作通知 考勤打卡：09:31 上班打卡·成功"
        org.junit.Assert.assertTrue(PunchEngine.isDingTalkMainScreen(mainWithMorningSuccess))
        org.junit.Assert.assertFalse(
            "主界面含「考勤打卡：09:31 上班打卡·成功」绝不能误判为考勤页",
            PunchEngine.isAttendancePage(mainWithMorningSuccess),
        )

        val mainWithLatePreview =
            "消息 工作台 通讯录 日历 待办 打卡 通话 考勤打卡：09:31 上班打卡·迟到"
        org.junit.Assert.assertFalse(PunchEngine.isAttendancePage(mainWithLatePreview))

        val mainWithClockOutSuccess =
            "消息 工作台 通讯录 考勤打卡：18:30 下班打卡·成功"
        org.junit.Assert.assertFalse(PunchEngine.isAttendancePage(mainWithClockOutSuccess))

        val mainWithChatKeywords =
            "消息 协作 工作台 通讯录 下班打卡提醒 上班 09:30 已打卡 下班 18:30"
        org.junit.Assert.assertFalse(PunchEngine.isAttendancePage(mainWithChatKeywords))

        val workNoticeList =
            "工作通知 09:31 上班打卡·成功 查看详情 18:30 下班打卡·成功"
        org.junit.Assert.assertFalse(PunchEngine.isAttendancePage(workNoticeList))

        org.junit.Assert.assertFalse(
            PunchEngine.isAttendancePage("考勤打卡：09:31 上班打卡·成功"),
        )
        org.junit.Assert.assertFalse(
            PunchEngine.isAttendancePage("考勤打卡: 18:25 下班打卡提醒"),
        )
    }

    @Test
    fun realAttendancePageIsStillRecognizedEvenWithNotificationBanner() {
        val normalAttendance =
            "考勤打卡 上班09:30 未打卡 下班18:30 未打卡 上班打卡 09:29:55 已进入考勤范围 打卡 统计 设置"
        org.junit.Assert.assertFalse(PunchEngine.isDingTalkMainScreen(normalAttendance))
        org.junit.Assert.assertTrue(PunchEngine.isAttendancePage(normalAttendance))

        val attendanceWithHeadsUpBanner =
            "考勤打卡：09:21 极速打卡·成功 上班09:30 09:21已打卡 下班18:30 未打卡 下班打卡 18:30:02"
        org.junit.Assert.assertTrue(PunchEngine.isAttendancePage(attendanceWithHeadsUpBanner))

        val outdoorAttendance =
            "上班09:30 09:19已打卡 下班18:30 未打卡 外勤 下班打卡 未进入考勤范围，可外勤打卡"
        org.junit.Assert.assertTrue(PunchEngine.isAttendancePage(outdoorAttendance))

        org.junit.Assert.assertTrue(PunchEngine.isAttendancePage("上班打卡 09:29:58"))
        org.junit.Assert.assertTrue(PunchEngine.isAttendancePage("下班打卡 18:30:05"))
    }

    @Test
    fun nonAttendanceActivityDetection() {
        org.junit.Assert.assertTrue(
            PunchEngine.isNonAttendanceActivity("com.alibaba.android.rimet.biz.LaunchHomeActivity"),
        )
        org.junit.Assert.assertTrue(
            PunchEngine.isNonAttendanceActivity("com.alibaba.android.dingtalkim.activities.EnterpriseOAListActivity"),
        )
        org.junit.Assert.assertFalse(
            PunchEngine.isNonAttendanceActivity("com.alibaba.lightapp.runtime.ariver.TheOneActivityMainTask"),
        )
        org.junit.Assert.assertFalse(PunchEngine.isNonAttendanceActivity(null))
    }

    private fun testTimeMillis(hour: Int, minute: Int, second: Int = 0): Long =
        java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.DECEMBER, 12, hour, minute, second)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun staleMorningFastPunchNoticeNeverTriggersAfternoonClockOutSuccess() {
        val afternoonNow = testTimeMillis(18, 30, 5)
        val clockOutTarget = testTimeMillis(18, 30, 0)
        val liveAttendance = "上班09:30 09:30已打卡 下班18:30 未打卡 下班打卡 18:30:05"
        val combinedWithMorningNotice =
            "工作通知:广州丰程商贸有限公司 [14条]考勤打卡：09:30 极速打卡·成功\n$liveAttendance"

        assertNull(
            "下午 18:30 下班卡绝不能被上午 09:30 极速打卡通知误判为成功",
            PunchEngine.judgeResult(
                blob = combinedWithMorningNotice,
                alreadyDoneBefore = false,
                doneNow = false,
                kind = com.dingdinggo.app.data.db.PunchKind.CLOCK_OUT,
                nowMillis = afternoonNow,
                targetAt = clockOutTarget,
            ),
        )
        assertEquals(
            PunchEngine.VerifyStepDecision.Pending,
            PunchEngine.evaluateVerifyStep(
                liveText = liveAttendance,
                combinedBlob = combinedWithMorningNotice,
                alreadyDoneBefore = false,
                doneNow = false,
                kind = com.dingdinggo.app.data.db.PunchKind.CLOCK_OUT,
                nowMillis = afternoonNow,
                targetAt = clockOutTarget,
            ),
        )

        // 真实下午 18:30 的极速打卡通知在 18:30:05 仍必须立即识别成功
        val freshAfternoonNotice =
            "工作通知:广州丰程商贸有限公司 [15条]考勤打卡：18:30 极速打卡·成功\n$liveAttendance"
        assertEquals(
            "极速打卡·成功",
            PunchEngine.judgeResult(
                blob = freshAfternoonNotice,
                alreadyDoneBefore = false,
                doneNow = false,
                kind = com.dingdinggo.app.data.db.PunchKind.CLOCK_OUT,
                nowMillis = afternoonNow,
                targetAt = clockOutTarget,
            ),
        )
    }

    @Test
    fun morningClockInSuccessDoesNotShadowOrSpoofAfternoonClockOut() {
        val afternoonNow = testTimeMillis(18, 30, 8)
        val clockOutTarget = testTimeMillis(18, 30, 0)

        // 仅有上午「上班打卡·成功」时，下班卡绝不能被其中子串「打卡·成功」误判成功
        assertNull(
            "通用子串「打卡·成功」绝不可误命中「上班打卡·成功」",
            PunchEngine.judgeResult(
                blob = "09:30 上班打卡·成功\n上班09:30 09:30已打卡 下班18:30 未打卡",
                alreadyDoneBefore = false,
                doneNow = false,
                kind = com.dingdinggo.app.data.db.PunchKind.CLOCK_OUT,
                nowMillis = afternoonNow,
                targetAt = clockOutTarget,
            ),
        )

        // 上午与下午成功文案并存时，下班卡必须命中「下班打卡·成功」，不被列表靠前的「上班打卡·成功」遮蔽
        assertEquals(
            "下班打卡·成功",
            PunchEngine.judgeResult(
                blob = "09:30 上班打卡·成功\n18:30 下班打卡·成功",
                alreadyDoneBefore = false,
                doneNow = false,
                kind = com.dingdinggo.app.data.db.PunchKind.CLOCK_OUT,
                nowMillis = afternoonNow,
                targetAt = clockOutTarget,
            ),
        )
    }

    @Test
    fun accessibilityEventCacheFilterBlocksMainScreenAndNoticePreviews() {
        org.junit.Assert.assertFalse(
            "主界面非通知事件不得写入历史缓存",
            com.dingdinggo.app.exec.AccessibilityWindowFilter.shouldCacheAccessibilityEvent(
                isNotificationEvent = false,
                activityClassName = "com.alibaba.android.rimet.biz.LaunchHomeActivity",
                snapshot = "消息 协作 工作台 通讯录 考勤打卡：09:30 极速打卡·成功",
            ),
        )
        org.junit.Assert.assertFalse(
            "消息列表工作通知预览（非通知事件）不得写入历史缓存",
            com.dingdinggo.app.exec.AccessibilityWindowFilter.shouldCacheAccessibilityEvent(
                isNotificationEvent = false,
                activityClassName = "com.alibaba.android.rimet.biz.LaunchHomeActivity",
                snapshot = "工作通知:广州丰程商贸有限公司 [14条]考勤打卡：09:30 极速打卡·成功",
            ),
        )
        org.junit.Assert.assertTrue(
            "真实系统通知事件必须放行（由上层时效窗口校验）",
            com.dingdinggo.app.exec.AccessibilityWindowFilter.shouldCacheAccessibilityEvent(
                isNotificationEvent = true,
                activityClassName = "com.alibaba.android.rimet.biz.LaunchHomeActivity",
                snapshot = "工作通知:广州丰程商贸有限公司 [15条]考勤打卡：18:30 极速打卡·成功",
            ),
        )
        org.junit.Assert.assertTrue(
            "考勤页内弹窗/横幅事件应正常写入缓存",
            com.dingdinggo.app.exec.AccessibilityWindowFilter.shouldCacheAccessibilityEvent(
                isNotificationEvent = false,
                activityClassName = "com.alibaba.lightapp.runtime.ariver.TheOneActivityMainTask",
                snapshot = "18:30 下班打卡·成功",
            ),
        )
    }
}
