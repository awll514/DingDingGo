package com.dingdinggo.app

import com.dingdinggo.app.ble.BtDeviceMatchRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [BtDeviceMatchRule] 与载荷指纹规则单元测试。
 *
 * 保护核心安全边界：未学习或家里出现其他阿里系 0xFE3C / 空 UUID 设备时绝不误触发。
 */
class BtDeviceMatchTest {

    @Test
    fun unlearnedTargetRejectsAnyDeviceIncludingAttendanceUuid() {
        assertFalse(
            BtDeviceMatchRule.isTargetDeviceMatch(
                hasAttendanceUuid = true,
                actualMac = "AA:BB:CC:DD:EE:FF",
                actualName = "DingTalk-M1",
                actualFingerprint = "m:65535=010203",
                learnedMac = "",
                learnedName = "",
                learnedFingerprint = "",
            ),
        )
        assertFalse(
            BtDeviceMatchRule.isTargetDeviceMatch(
                hasAttendanceUuid = true,
                actualMac = "AA:BB:CC:DD:EE:FF",
                actualName = "钉钉考勤机",
                actualFingerprint = "",
                learnedMac = "",
                learnedName = BtDeviceMatchRule.PLACEHOLDER_DEVICE_NAME,
                learnedFingerprint = "",
            ),
        )
    }

    @Test
    fun learnedMacMatchesCaseInsensitively() {
        assertTrue(
            BtDeviceMatchRule.isTargetDeviceMatch(
                hasAttendanceUuid = false,
                actualMac = "fa:a8:9a:57:9f:60",
                actualName = null,
                actualFingerprint = "",
                learnedMac = "FA:A8:9A:57:9F:60",
                learnedName = BtDeviceMatchRule.PLACEHOLDER_DEVICE_NAME,
                learnedFingerprint = "",
            ),
        )
    }

    @Test
    fun unknownHomeFe3cDeviceIsRejectedWhenMacNameAndFingerprintDoNotMatch() {
        assertFalse(
            BtDeviceMatchRule.isTargetDeviceMatch(
                hasAttendanceUuid = true,
                actualMac = "11:22:33:44:55:66",
                actualName = "TmallGenie",
                actualFingerprint = "m:424=deadbeef",
                learnedMac = "FA:A8:9A:57:9F:60",
                learnedName = BtDeviceMatchRule.PLACEHOLDER_DEVICE_NAME,
                learnedFingerprint = "",
            ),
        )
        assertFalse(
            BtDeviceMatchRule.isTargetDeviceMatch(
                hasAttendanceUuid = false,
                actualMac = "11:22:33:44:55:66",
                actualName = null,
                actualFingerprint = "",
                learnedMac = "FA:A8:9A:57:9F:60",
                learnedName = BtDeviceMatchRule.PLACEHOLDER_DEVICE_NAME,
                learnedFingerprint = "",
            ),
        )
    }

    @Test
    fun placeholderNameNeverMatchesOtherDevice() {
        assertFalse(BtDeviceMatchRule.isRealDeviceName(null))
        assertFalse(BtDeviceMatchRule.isRealDeviceName(""))
        assertFalse(BtDeviceMatchRule.isRealDeviceName("   "))
        assertFalse(BtDeviceMatchRule.isRealDeviceName(BtDeviceMatchRule.PLACEHOLDER_DEVICE_NAME))
        assertFalse(
            BtDeviceMatchRule.isTargetDeviceMatch(
                hasAttendanceUuid = true,
                actualMac = "11:22:33:44:55:66",
                actualName = BtDeviceMatchRule.PLACEHOLDER_DEVICE_NAME,
                actualFingerprint = "",
                learnedMac = "FA:A8:9A:57:9F:60",
                learnedName = BtDeviceMatchRule.PLACEHOLDER_DEVICE_NAME,
                learnedFingerprint = "",
            ),
        )
    }

    @Test
    fun realDeviceNameMatchesOnlyWithAttendanceUuid() {
        assertTrue(BtDeviceMatchRule.isRealDeviceName("M1-0012"))
        assertTrue(
            BtDeviceMatchRule.isTargetDeviceMatch(
                hasAttendanceUuid = true,
                actualMac = "99:88:77:66:55:44",
                actualName = "m1-0012",
                actualFingerprint = "",
                learnedMac = "FA:A8:9A:57:9F:60",
                learnedName = "M1-0012",
                learnedFingerprint = "",
            ),
        )
        assertFalse(
            BtDeviceMatchRule.isTargetDeviceMatch(
                hasAttendanceUuid = false,
                actualMac = "99:88:77:66:55:44",
                actualName = "M1-0012",
                actualFingerprint = "",
                learnedMac = "FA:A8:9A:57:9F:60",
                learnedName = "M1-0012",
                learnedFingerprint = "",
            ),
        )
    }

    @Test
    fun advFingerprintMatchesAcrossRpaMacRotationWhenUuidPresent() {
        val fp = BtDeviceMatchRule.formatAdvFingerprint(
            manufacturerData = mapOf(
                0x01A8 to byteArrayOf(0x01, 0xAB.toByte()),
                0x0001 to byteArrayOf(0x0F),
            ),
            serviceData = mapOf(
                "0000FE3C-0000-1000-8000-00805F9B34FB" to byteArrayOf(0x10, 0x20),
            ),
        )
        assertEquals("m:1=0f|m:424=01ab|s:0000fe3c-0000-1000-8000-00805f9b34fb=1020", fp)

        assertTrue(
            BtDeviceMatchRule.isTargetDeviceMatch(
                hasAttendanceUuid = true,
                actualMac = "DE:AD:BE:EF:00:01",
                actualName = null,
                actualFingerprint = fp,
                learnedMac = "FA:A8:9A:57:9F:60",
                learnedName = BtDeviceMatchRule.PLACEHOLDER_DEVICE_NAME,
                learnedFingerprint = fp,
            ),
        )
        assertFalse(
            BtDeviceMatchRule.isTargetDeviceMatch(
                hasAttendanceUuid = false,
                actualMac = "DE:AD:BE:EF:00:01",
                actualName = null,
                actualFingerprint = fp,
                learnedMac = "FA:A8:9A:57:9F:60",
                learnedName = BtDeviceMatchRule.PLACEHOLDER_DEVICE_NAME,
                learnedFingerprint = fp,
            ),
        )
    }
}
