package com.mcarplay.app.input

/**
 * 车机 HID 报文（AirPlay `hidSendReport` → CarWith 触摸/硬按键）的可观测性统计。
 *
 * 2026-11-26 实测：触摸在 07:25:06 之后完全没有解析记录，视频/音频却持续到 07:30。
 * 旧日志只有「已转发」的计数，无法区分「车机没发」「发了没解析」「解析了没转发」，
 * 只能靠车机现象猜。这里按设备 uuid 分别累计收到/解析/转发/丢弃原因，并在某台设备
 * 由活跃转为长时间静默时给出一次性告警。
 *
 * 纯内存、线程安全（事件通道线程写，会话结束/看门狗线程读），便于 JVM 单测。
 */
class HidReportStats {
    /** 触摸报文未能交给 CarWith 的原因。 */
    enum class Drop(
        val label: String,
    ) {
        NOT_VIDEO_RUNNING("CarWith 未进入视频阶段"),
        NO_TOUCH_CHANNEL("CarWith TOUCH 通道未连接"),
        NO_CARWITH_SESSION("CarWith 会话未建立"),
        UNMAPPED("坐标/尺寸映射失败"),
        GESTURE_REJECTED("手势状态不接受（坐标越界或重复释放）"),
        UNRECOGNIZED("报文未被任何解析器识别"),
        WRITE_FAILED("写入 CarWith TOUCH 通道失败"),
    }

    /** 一台由活跃转为静默的设备（同一段静默期只会被 [silentDevices] 返回一次）。 */
    data class SilentDevice(
        val uuid: String,
        val silentMs: Long,
        val reports: Long,
        val forwarded: Long,
    )

    private class Device {
        var reports: Long = 0
        var parsed: Long = 0
        var forwarded: Long = 0
        var lastReportAtMs: Long = 0
        var lastForwardedAtMs: Long = 0
        var silentAlerted: Boolean = false
        val drops = LinkedHashMap<Drop, Long>()

        fun droppedTotal(): Long = drops.values.sum()
    }

    private val devices = LinkedHashMap<String, Device>()

    /** 收到一帧 HID 报告（无论后续是否解析成功）。 */
    @Synchronized
    fun report(
        uuid: String?,
        atMs: Long,
    ) {
        val device = device(uuid)
        device.reports++
        device.lastReportAtMs = atMs
        device.silentAlerted = false
    }

    /** 从报文里解析出触摸/旋钮等可用事件。 */
    @Synchronized
    fun parsed(uuid: String?) {
        device(uuid).parsed++
    }

    /** 触摸已交给 CarWith 的 TOUCH 通道。 */
    @Synchronized
    fun forwarded(
        uuid: String?,
        atMs: Long,
        count: Long = 1,
    ) {
        val device = device(uuid)
        device.forwarded += count
        device.lastForwardedAtMs = atMs
    }

    /** 解析成功但没能转发，记录具体原因。 */
    @Synchronized
    fun dropped(
        uuid: String?,
        drop: Drop,
        count: Long = 1,
    ) {
        val device = device(uuid)
        device.drops[drop] = (device.drops[drop] ?: 0) + count
    }

    /**
     * 曾经**转发过触摸**、现在静默超过 [thresholdMs] 的设备。
     * 只报这类设备：只发过一两条媒体键/电话报告的设备静默是正常的，报告会刷噪声。
     * 同一段静默期只返回一次；设备再次发来报文后重新布防。
     */
    @Synchronized
    fun silentDevices(
        nowMs: Long,
        thresholdMs: Long,
    ): List<SilentDevice> =
        devices.mapNotNull { (uuid, device) ->
            val lastAtMs = maxOf(device.lastReportAtMs, device.lastForwardedAtMs)
            if (device.silentAlerted || device.forwarded == 0L || lastAtMs == 0L || nowMs - lastAtMs < thresholdMs) {
                null
            } else {
                device.silentAlerted = true
                SilentDevice(uuid, nowMs - lastAtMs, device.reports, device.forwarded)
            }
        }

    @Synchronized
    fun isEmpty(): Boolean = devices.isEmpty()

    /** 单行汇总：总量 + 每个 uuid 的细项（丢弃附原因），用于会话结束日志。 */
    @Synchronized
    fun summary(nowMs: Long): String {
        if (devices.isEmpty()) return "HID: 本轮未收到车机 HID 报文"
        val totalReports = devices.values.sumOf { it.reports }
        val totalParsed = devices.values.sumOf { it.parsed }
        val totalForwarded = devices.values.sumOf { it.forwarded }
        val totalDropped = devices.values.sumOf { it.droppedTotal() }
        val perDevice =
            devices.entries.joinToString(" | ") { (uuid, device) ->
                buildString {
                    append("uuid=$uuid 收到=${device.reports} 解析=${device.parsed} 转发=${device.forwarded}")
                    append(" 丢弃=${device.droppedTotal()}")
                    if (device.drops.isNotEmpty()) {
                        append(
                            device.drops.entries.joinToString(",", "[", "]") { (drop, count) ->
                                "${drop.name}=$count"
                            },
                        )
                    }
                    val lastAtMs = maxOf(device.lastReportAtMs, device.lastForwardedAtMs)
                    if (lastAtMs > 0) append(" 最后=${(nowMs - lastAtMs).coerceAtLeast(0) / 1000}s前")
                }
            }
        return "HID: 设备=${devices.size} 收到=$totalReports 解析=$totalParsed " +
            "转发=$totalForwarded 丢弃=$totalDropped | $perDevice"
    }

    @Synchronized
    internal fun size(): Int = devices.size

    private fun device(uuid: String?): Device = devices.getOrPut(uuid ?: NO_UUID) { Device() }

    companion object {
        internal const val NO_UUID = "(无 uuid)"
    }
}
