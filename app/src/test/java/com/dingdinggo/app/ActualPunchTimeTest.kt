package com.dingdinggo.app

import com.dingdinggo.app.core.PunchSchedule
import com.dingdinggo.app.data.db.PunchKind
import com.dingdinggo.app.data.db.PunchLogEntity
import com.dingdinggo.app.data.db.PunchOutcome
import com.dingdinggo.app.exec.DingTalkUi
import com.dingdinggo.app.exec.PunchEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar

class ActualPunchTimeTest {

    private fun refMillis(hour: Int = 9, minute: Int = 30): Long =
        Calendar.getInstance().apply {
            set(2026, Calendar.NOVEMBER, 16, hour, minute, 37)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun statusCardExtractsRealTimeInsteadOfScheduledHeader() {
        val blob = "上班09:30 09:29已打卡 下班18:30 未打卡 下班打卡 11月16日 周一 09:55:21"
        val res = PunchEngine.extractActualPunchTime(
            blob = blob,
            lines = listOf("上班09:30", "09:29已打卡", "下班18:30", "未打卡", "09:55:21"),
            kind = PunchKind.CLOCK_IN,
            referenceMillis = refMillis(9, 30),
        )
        assertNotNull(res)
        assertEquals("09:29", res?.displayText)
        val cal = Calendar.getInstance().apply { timeInMillis = res!!.millis }
        assertEquals(9, cal.get(Calendar.HOUR_OF_DAY))
        assertEquals(29, cal.get(Calendar.MINUTE))
        assertEquals(0, cal.get(Calendar.SECOND))
    }

    @Test
    fun twoColumnCardExtractsTargetShiftTimeWithoutCrossContamination() {
        val blob = "上班 09:30 下班 18:30 09:29已打卡 18:30已打卡"
        val clockIn = PunchEngine.extractActualPunchTime(blob, emptyList(), PunchKind.CLOCK_IN, refMillis(9, 30))
        val clockOut = PunchEngine.extractActualPunchTime(blob, emptyList(), PunchKind.CLOCK_OUT, refMillis(18, 30))
        assertEquals("09:29", clockIn?.displayText)
        assertEquals("18:30", clockOut?.displayText)
    }

    @Test
    fun clockOutNotYetDoneIgnoresClockInDoneTime() {
        val blob = "上班09:30 09:29已打卡 下班18:30 未打卡"
        val clockOut = PunchEngine.extractActualPunchTime(
            blob = blob,
            lines = listOf("上班09:30", "09:29已打卡", "下班18:30", "未打卡"),
            kind = PunchKind.CLOCK_OUT,
            referenceMillis = refMillis(18, 30),
        )
        assertNull(clockOut)
    }

    @Test
    fun twoSequentialTopBannersPreferLatestSuccessTime() {
        // 两条顶部横幅：前一条被后一条覆盖，分先后消失后保留在事件缓存中
        val lines = listOf(
            "考勤打卡 极速打卡准备中 09:28:59",
            "09:29:12 上班极速打卡·成功",
        )
        val blob = lines.joinToString(" ")
        val verdict = PunchEngine.judgeResult(blob, alreadyDoneBefore = false, doneNow = false, kind = PunchKind.CLOCK_IN)
        assertNotNull(verdict)
        val extracted = PunchEngine.extractActualPunchTime(blob, lines, PunchKind.CLOCK_IN, refMillis(9, 30))
        assertEquals("09:29:12", extracted?.displayText)
    }

    @Test
    fun fastPunchBannerSuccessVariantsAreRecognized() {
        val variants = listOf(
            "09:29 上班极速打卡成功",
            "已为您极速打卡 09:29:05",
            "极速打卡·成功 18:30",
            "已为您成功打卡 09:30",
            "18:30 下班打卡·成功",
        )
        for (text in variants) {
            assertNotNull("应识别成功文案: $text", DingTalkUi.containsSuccess(text))
            val res = PunchEngine.extractActualPunchTime(text, listOf(text), PunchKind.MANUAL, refMillis())
            assertNotNull("应解析出时间: $text", res)
        }
    }

    @Test
    fun statisticsCardSummaryExtractsTime() {
        val blob = "上班 09:29 极速打卡 下班 18:30 蓝牙打卡"
        val inTime = PunchEngine.extractActualPunchTime(blob, emptyList(), PunchKind.CLOCK_IN, refMillis(9, 30))
        assertEquals("09:29", inTime?.displayText)
    }

    @Test
    fun logDisplayTimePrefersActualTimeThenFinishedAt() {
        val start = refMillis(18, 28)
        val finish = start + 82_000L // 18:29:59
        val withParsed = PunchLogEntity(
            scheduledAt = start,
            startedAt = start,
            finishedAt = finish,
            kind = PunchKind.CLOCK_OUT,
            outcome = PunchOutcome.SUCCESS,
            channel = "accessibility",
            actualAt = refMillis(18, 30),
            actualTimeText = "18:30",
        )
        assertEquals("18:30", withParsed.displayTimeText())

        val withoutParsedSuccess = withParsed.copy(actualAt = 0L, actualTimeText = null)
        assertEquals(PunchSchedule.formatTime(finish), withoutParsedSuccess.displayTimeText())
    }

    @Test
    fun liveFastPunchNotificationFromThisMorningIsRecognizedImmediately() {
        val morningNow = refMillis(9, 28) + 52_000L // 09:28:52
        val targetMorning = refMillis(9, 30)
        val signals = listOf(
            "工作通知:广州丰程商贸有限公司 [14条]考勤打卡：09:28 极速打卡·成功",
        )
        val match = PunchEngine.matchLiveFastPunchEvent(
            signalLines = signals,
            kind = PunchKind.CLOCK_IN,
            nowMillis = morningNow,
            targetAt = targetMorning,
        )
        assertNotNull("今早钉钉通知文案应被实时秒认", match)
        assertEquals("09:28", match?.extractedTime?.displayText)

        // 下午下班打卡不能误认上午 09:28 的通知（即使文案不含"上班"二字）
        val afternoonNow = refMillis(18, 31)
        val targetAfternoon = refMillis(18, 30)
        assertNull(
            "超时效或不同班次的旧通知绝不可误命中",
            PunchEngine.matchLiveFastPunchEvent(
                signalLines = signals,
                kind = PunchKind.CLOCK_OUT,
                nowMillis = afternoonNow,
                targetAt = targetAfternoon,
            ),
        )

        // 下班卡在配置下班时间 + 2 秒红线之前绝不提前放行
        val beforeClockOut = refMillis(18, 29)
        assertNull(
            "下班红线前绝不提前放行",
            PunchEngine.matchLiveFastPunchEvent(
                signalLines = listOf("18:29 极速打卡·成功"),
                kind = PunchKind.CLOCK_OUT,
                nowMillis = beforeClockOut,
                targetAt = targetAfternoon,
            ),
        )

        // 含失败信号时必须拒绝
        assertNull(
            PunchEngine.matchLiveFastPunchEvent(
                signalLines = signals + "网络异常",
                kind = PunchKind.CLOCK_IN,
                nowMillis = morningNow,
                targetAt = targetMorning,
            ),
        )
    }

    @Test
    fun twoColumnSingleTokenAndAdditionalFormatExtraction() {
        val singleCol = "上班 09:30 下班 18:30 09:28已打卡"
        assertEquals(
            "09:28",
            PunchEngine.extractActualPunchTime(singleCol, emptyList(), PunchKind.CLOCK_IN, refMillis(9, 30))?.displayText,
        )
        assertNull(
            PunchEngine.extractActualPunchTime(singleCol, emptyList(), PunchKind.CLOCK_OUT, refMillis(18, 30)),
        )

        val missedInDoneOut = "上班 09:30 下班 18:30 缺卡 18:30已打卡"
        assertNull(
            PunchEngine.extractActualPunchTime(missedInDoneOut, emptyList(), PunchKind.CLOCK_IN, refMillis(9, 30)),
        )
        assertEquals(
            "18:30",
            PunchEngine.extractActualPunchTime(missedInDoneOut, emptyList(), PunchKind.CLOCK_OUT, refMillis(18, 30))?.displayText,
        )

        assertEquals(
            "09:28",
            PunchEngine.extractActualPunchTime("打卡·成功 09:28", listOf("打卡·成功 09:28"), PunchKind.CLOCK_IN, refMillis(9, 30))?.displayText,
        )
        assertEquals(
            "09:28",
            PunchEngine.extractActualPunchTime("上班09:30 09:28 正常 已打卡", emptyList(), PunchKind.CLOCK_IN, refMillis(9, 30))?.displayText,
        )
    }

    @Test
    fun dingTalkUiReadyDetectsSplashVsOperationalPages() {
        org.junit.Assert.assertFalse(PunchEngine.isDingTalkUiReady(""))
        org.junit.Assert.assertFalse(PunchEngine.isDingTalkUiReady("钉钉 让进步发生"))
        org.junit.Assert.assertTrue(PunchEngine.isDingTalkUiReady("消息 通讯录 工作台 我的"))
        org.junit.Assert.assertTrue(PunchEngine.isDingTalkUiReady("上班09:30 09:28已打卡 下班18:30 未打卡"))
        org.junit.Assert.assertTrue(PunchEngine.isDingTalkUiReady("页面停留时间过长，请退出考勤重新进入 取消 确定"))
    }

    @Test
    fun afternoonClockOutNeverExtractsStaleMorningNoticeOrScheduledHeaderTime() {
        val afternoonNow = refMillis(18, 30)
        val morningNotice = "工作通知:广州丰程商贸有限公司 [14条]考勤打卡：09:30 极速打卡·成功"
        val liveAttendance = "上班09:30 09:30已打卡 下班18:30 未打卡 下班打卡"
        val res = PunchEngine.extractActualPunchTime(
            blob = "$morningNotice\n$liveAttendance",
            lines = listOf("上班09:30", "09:30已打卡", "下班18:30", "未打卡", morningNotice),
            kind = PunchKind.CLOCK_OUT,
            referenceMillis = afternoonNow,
            requireFreshBanner = true,
        )
        assertNull("下午下班未打卡时，绝不可从上午 09:30 极速打卡通知抽出 09:30", res)

        // 无「未打卡」文字时，绝不可跨「下班」误抓表头计划时间 18:30
        val noNotDonePage = "上班09:30 09:30已打卡 下班18:30 下班打卡"
        assertNull(
            "已打卡后紧跟「下班18:30」时，绝不可误将表头 18:30 抽出为下班实际打卡时间",
            PunchEngine.extractActualPunchTime(
                blob = noNotDonePage,
                lines = listOf(noNotDonePage),
                kind = PunchKind.CLOCK_OUT,
                referenceMillis = afternoonNow,
                requireFreshBanner = true,
            ),
        )

        // blob 同时含上午成功横幅与下班状态卡时，下班卡绝不可抽出上午 09:30
        val mixedWithMorningBanner = "09:30 上班打卡·成功\n上班09:30 09:30已打卡 下班18:30 未打卡"
        assertNull(
            PunchEngine.extractActualPunchTime(
                blob = mixedWithMorningBanner,
                lines = listOf("09:30 上班打卡·成功", "上班09:30 09:30已打卡 下班18:30 未打卡"),
                kind = PunchKind.CLOCK_OUT,
                referenceMillis = afternoonNow,
            ),
        )

        // 上午与下午成功横幅并存时，下班卡必须抽出 18:30 而非 09:30
        val bothBanners = "09:30 上班打卡·成功 18:30 下班打卡·成功"
        assertEquals(
            "18:30",
            PunchEngine.extractActualPunchTime(
                blob = bothBanners,
                lines = listOf(bothBanners),
                kind = PunchKind.CLOCK_OUT,
                referenceMillis = afternoonNow,
            )?.displayText,
        )

        // 重复采集两栏状态卡时，上班应抽出 09:30，下班必须为 null
        val dupTwoCol = "上班09:30 下班18:30 09:30已打卡 09:30已打卡"
        assertEquals(
            "09:30",
            PunchEngine.extractActualPunchTime(dupTwoCol, emptyList(), PunchKind.CLOCK_IN, refMillis(9, 30))?.displayText,
        )
        assertNull(
            PunchEngine.extractActualPunchTime(dupTwoCol, emptyList(), PunchKind.CLOCK_OUT, afternoonNow),
        )
    }
}
