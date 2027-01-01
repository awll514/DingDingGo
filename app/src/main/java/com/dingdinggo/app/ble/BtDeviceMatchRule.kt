package com.dingdinggo.app.ble

/**
 * 考勤机 BLE 广播特征的纯匹配规则（无 Android 依赖，供 JVM 单测直接覆盖）。
 */
internal object BtDeviceMatchRule {

    /** 蓝牙触发的默认占位名（不作为真实设备名匹配依据） */
    const val PLACEHOLDER_DEVICE_NAME = "钉钉考勤机"

    /** 判断设备名称是否为真实可区分名称（排除空白与默认占位名） */
    fun isRealDeviceName(name: String?): Boolean {
        val trimmed = name?.trim().orEmpty()
        return trimmed.isNotEmpty() && trimmed != PLACEHOLDER_DEVICE_NAME
    }

    /** 将广播厂商数据与服务数据格式化为稳定的十六进制指纹 */
    fun formatAdvFingerprint(
        manufacturerData: Map<Int, ByteArray>,
        serviceData: Map<String, ByteArray>,
    ): String {
        val parts = ArrayList<String>(manufacturerData.size + serviceData.size)
        manufacturerData.entries
            .sortedBy { it.key }
            .forEach { (id, bytes) ->
                if (bytes.isNotEmpty()) {
                    parts.add("m:" + id + "=" + bytes.toHexLower())
                }
            }
        serviceData.entries
            .sortedBy { it.key.lowercase() }
            .forEach { (uuid, bytes) ->
                if (bytes.isNotEmpty()) {
                    parts.add("s:" + uuid.lowercase() + "=" + bytes.toHexLower())
                }
            }
        return parts.joinToString("|")
    }

    /**
     * 严格校验扫描结果是否命中已学习的公司考勤机。
     *
     * 关键防护：
     * - 未学习任何真实特征时一律拒绝（禁止盲目匹配任意陌生 0xFE3C 阿里系设备）；
     * - 已学习 MAC 精确命中直接放行；
     * - 其余情况必须具备 0xFE3C 服务 UUID，且广播载荷指纹或真实设备名精确命中。
     */
    fun isTargetDeviceMatch(
        hasAttendanceUuid: Boolean,
        actualMac: String?,
        actualName: String?,
        actualFingerprint: String,
        learnedMac: String,
        learnedName: String,
        learnedFingerprint: String,
    ): Boolean {
        val hasLearnedMac = learnedMac.isNotBlank()
        val hasLearnedFingerprint = learnedFingerprint.isNotBlank()
        val hasLearnedName = isRealDeviceName(learnedName)

        if (!hasLearnedMac && !hasLearnedFingerprint && !hasLearnedName) {
            return false
        }

        if (hasLearnedMac && !actualMac.isNullOrBlank() &&
            actualMac.equals(learnedMac, ignoreCase = true)
        ) {
            return true
        }

        if (!hasAttendanceUuid) return false

        if (hasLearnedFingerprint && actualFingerprint.isNotBlank() &&
            actualFingerprint == learnedFingerprint
        ) {
            return true
        }

        if (hasLearnedName && !actualName.isNullOrBlank() &&
            actualName.equals(learnedName, ignoreCase = true)
        ) {
            return true
        }

        return false
    }

    private fun ByteArray.toHexLower(): String = buildString(size * 2) {
        for (b in this@toHexLower) {
            val v = b.toInt() and 0xFF
            append("0123456789abcdef"[v ushr 4])
            append("0123456789abcdef"[v and 0x0F])
        }
    }
}
