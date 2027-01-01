package com.dingdinggo.app.core

/**
 * 到岗触发（蓝牙考勤机 + 公司 Wi-Fi 共用）的失败退避与当日熔断规则（纯函数，可单测）。
 *
 * 目的：防止不在公司或考勤页点击失败时，每 60 秒无限次强行拉起钉钉打扰用户。
 */
object ArrivalBackoffRule {

    /** 同一班次单日最多允许到岗自动触发失败的次数，达到后当日熔断不再触发 */
    const val MAX_ARRIVAL_FAILURES_PER_SLOT = 2

    /** 第 1 次到岗触发失败后的退避冷却时间（10 分钟） */
    const val FAILURE_COOLDOWN_MS = 10 * 60_000L

    /**
     * 判断当前是否允许针对某一班次发起到岗自动触发。
     *
     * @param nowMillis 当前时间戳
     * @param failCount 该班次今日已累计的到岗失败次数
     * @param lastFailAt 该班次今日最近一次到岗失败时间戳（0 表示无）
     * @param circuitOpen 该班次今日是否已熔断（例如达到失败上限、外勤超时放弃或用户手动点「X 取消」）
     * @param slotDoneToday 该班次今日是否已由 AlarmScheduler 标记结案（成功或超窗放弃）
     */
    fun shouldAllowArrivalTrigger(
        nowMillis: Long,
        failCount: Int,
        lastFailAt: Long,
        circuitOpen: Boolean,
        slotDoneToday: Boolean,
    ): Boolean {
        if (slotDoneToday || circuitOpen || failCount >= MAX_ARRIVAL_FAILURES_PER_SLOT) {
            return false
        }
        if (failCount > 0 && lastFailAt > 0L && nowMillis - lastFailAt < FAILURE_COOLDOWN_MS) {
            return false
        }
        return true
    }

    /** 失败次数递增至 [nextFailCount] 后是否应当打开当日熔断开关 */
    fun shouldOpenCircuitAfterFailure(nextFailCount: Int): Boolean =
        nextFailCount >= MAX_ARRIVAL_FAILURES_PER_SLOT
}
