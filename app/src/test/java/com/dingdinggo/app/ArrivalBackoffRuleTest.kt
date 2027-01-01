package com.dingdinggo.app

import com.dingdinggo.app.core.ArrivalBackoffRule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ArrivalBackoffRule] 到岗触发失败退避与当日熔断规则单元测试。
 */
class ArrivalBackoffRuleTest {

    @Test
    fun firstAttemptIsAllowedWhenNoFailureAndNotDone() {
        assertTrue(
            ArrivalBackoffRule.shouldAllowArrivalTrigger(
                nowMillis = 1_000_000L,
                failCount = 0,
                lastFailAt = 0L,
                circuitOpen = false,
                slotDoneToday = false,
            ),
        )
    }

    @Test
    fun firstFailureAppliesTenMinuteCooldownThenAllowsSecondTry() {
        val failedAt = 1_000_000L
        assertFalse(
            ArrivalBackoffRule.shouldAllowArrivalTrigger(
                nowMillis = failedAt + 60_000L,
                failCount = 1,
                lastFailAt = failedAt,
                circuitOpen = false,
                slotDoneToday = false,
            ),
        )
        assertFalse(
            ArrivalBackoffRule.shouldAllowArrivalTrigger(
                nowMillis = failedAt + ArrivalBackoffRule.FAILURE_COOLDOWN_MS - 1L,
                failCount = 1,
                lastFailAt = failedAt,
                circuitOpen = false,
                slotDoneToday = false,
            ),
        )
        assertTrue(
            ArrivalBackoffRule.shouldAllowArrivalTrigger(
                nowMillis = failedAt + ArrivalBackoffRule.FAILURE_COOLDOWN_MS,
                failCount = 1,
                lastFailAt = failedAt,
                circuitOpen = false,
                slotDoneToday = false,
            ),
        )
    }

    @Test
    fun secondFailureOpensCircuitAndBlocksRemainingDay() {
        assertFalse(ArrivalBackoffRule.shouldOpenCircuitAfterFailure(1))
        assertTrue(ArrivalBackoffRule.shouldOpenCircuitAfterFailure(ArrivalBackoffRule.MAX_ARRIVAL_FAILURES_PER_SLOT))

        val failedAt = 1_000_000L
        assertFalse(
            ArrivalBackoffRule.shouldAllowArrivalTrigger(
                nowMillis = failedAt + 6 * 60 * 60_000L,
                failCount = 2,
                lastFailAt = failedAt,
                circuitOpen = false,
                slotDoneToday = false,
            ),
        )
    }

    @Test
    fun manualCancelCircuitOrSlotDoneAlwaysBlocks() {
        assertFalse(
            ArrivalBackoffRule.shouldAllowArrivalTrigger(
                nowMillis = 10_000_000L,
                failCount = 0,
                lastFailAt = 0L,
                circuitOpen = true,
                slotDoneToday = false,
            ),
        )
        assertFalse(
            ArrivalBackoffRule.shouldAllowArrivalTrigger(
                nowMillis = 10_000_000L,
                failCount = 0,
                lastFailAt = 0L,
                circuitOpen = false,
                slotDoneToday = true,
            ),
        )
    }
}
