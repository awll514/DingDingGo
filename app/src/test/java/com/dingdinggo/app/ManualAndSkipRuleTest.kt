package com.dingdinggo.app

import com.dingdinggo.app.core.NextPunchSlot
import com.dingdinggo.app.core.PunchSchedule
import com.dingdinggo.app.core.ScheduleSettings
import com.dingdinggo.app.data.db.PunchKind
import com.dingdinggo.app.exec.PunchEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/**
 * 跳过目标日期解析、手动打卡班次推断及钉钉「统计」页排除规则单元测试。
 */
class ManualAndSkipRuleTest {

    private val settings = ScheduleSettings(
        clockInMinute = 9 * 60 + 30,
        clockOutMinute = 18 * 60 + 30,
        activeDays = ScheduleSettings.WEEKDAYS,
    )

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance().apply {
            set(year, month, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun skipTargetStaysTodayWhenActiveDayStillHasUnfinishedSlotEvenLateAtNight() {
        // 2027-01-01 为周五（工作日）22:30，nextSlot 已是下周一 09:30，但今天下班未打
        val fridayNight = at(2027, Calendar.JANUARY, 1, 22, 30)
        val nextSlot = NextPunchSlot(
            triggerAtMillis = at(2027, Calendar.JANUARY, 4, 9, 28),
            targetAtMillis = at(2027, Calendar.JANUARY, 4, 9, 30),
            kind = PunchKind.CLOCK_IN,
        )
        assertEquals(
            PunchSchedule.dateKey(fridayNight),
            PunchSchedule.resolveSkipTargetDateKey(
                nowMillis = fridayNight,
                settings = settings,
                todayClockInDone = false,
                todayClockOutDone = false,
                nextSlot = nextSlot,
            ),
        )
        assertEquals(
            PunchSchedule.dateKey(fridayNight),
            PunchSchedule.resolveSkipTargetDateKey(
                nowMillis = fridayNight,
                settings = settings,
                todayClockInDone = true,
                todayClockOutDone = false,
                nextSlot = nextSlot,
            ),
        )
    }

    @Test
    fun skipTargetMovesToNextSlotWhenBothDoneOrInactiveDay() {
        val fridayNight = at(2027, Calendar.JANUARY, 1, 22, 30)
        val mondaySlot = NextPunchSlot(
            triggerAtMillis = at(2027, Calendar.JANUARY, 4, 9, 28),
            targetAtMillis = at(2027, Calendar.JANUARY, 4, 9, 30),
            kind = PunchKind.CLOCK_IN,
        )
        assertEquals(
            PunchSchedule.dateKey(mondaySlot.targetAtMillis),
            PunchSchedule.resolveSkipTargetDateKey(
                nowMillis = fridayNight,
                settings = settings,
                todayClockInDone = true,
                todayClockOutDone = true,
                nextSlot = mondaySlot,
            ),
        )

        val saturday = at(2027, Calendar.JANUARY, 2, 10, 0)
        assertEquals(
            PunchSchedule.dateKey(mondaySlot.targetAtMillis),
            PunchSchedule.resolveSkipTargetDateKey(
                nowMillis = saturday,
                settings = settings,
                todayClockInDone = false,
                todayClockOutDone = false,
                nextSlot = mondaySlot,
            ),
        )
    }

    @Test
    fun inferManualKindPrefersClockInUntilClockOutTimeWhenNeitherDone() {
        assertEquals(
            PunchKind.CLOCK_IN,
            PunchSchedule.inferManualKind(
                nowMillis = at(2027, Calendar.JANUARY, 1, 9, 45),
                settings = settings,
                clockInDoneToday = false,
                clockOutDoneToday = false,
            ),
        )
        assertEquals(
            PunchKind.CLOCK_IN,
            PunchSchedule.inferManualKind(
                nowMillis = at(2027, Calendar.JANUARY, 1, 14, 30),
                settings = settings,
                clockInDoneToday = false,
                clockOutDoneToday = false,
            ),
        )
        assertEquals(
            PunchKind.CLOCK_IN,
            PunchSchedule.inferManualKind(
                nowMillis = at(2027, Calendar.JANUARY, 1, 18, 20),
                settings = settings,
                clockInDoneToday = false,
                clockOutDoneToday = false,
            ),
        )
        assertEquals(
            PunchKind.CLOCK_OUT,
            PunchSchedule.inferManualKind(
                nowMillis = at(2027, Calendar.JANUARY, 1, 18, 35),
                settings = settings,
                clockInDoneToday = false,
                clockOutDoneToday = false,
            ),
        )
        // 上班已打但下班未打 -> 仍推断下班
        assertEquals(
            PunchKind.CLOCK_OUT,
            PunchSchedule.inferManualKind(
                nowMillis = at(2027, Calendar.JANUARY, 1, 14, 30),
                settings = settings,
                clockInDoneToday = true,
                clockOutDoneToday = false,
            ),
        )
    }

    @Test
    fun statsPageTextFromRealScreenshotIsNotMisjudgedAsAttendancePage() {
        val statsBlob = """
            统计
            2027 01.01
            全天考勤正常 当天存在异常：迟到、早退、缺卡
            当日班次：固定上下班 早班 09:30-18:30，同步到日历
            出勤统计：打卡0次，时长0小时
            上班 未打卡 缺卡 处理异常
            统计截至 2027-01-01 22:31
            对统计结果有疑问？ 联系管理员
        """.trimIndent()
        assertFalse(PunchEngine.isAttendancePage(statsBlob))

        val realAttendanceBlob = """
            考勤打卡
            上班 09:30 未打卡 下班 18:30 未打卡
            下班打卡 22:31:40
            已进入考勤范围
        """.trimIndent()
        assertTrue(PunchEngine.isAttendancePage(realAttendanceBlob))
    }
}
