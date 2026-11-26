package com.mcarplay.app.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HidReportStatsTest {
    @Test
    fun countsAreKeptPerDevice() {
        val stats = HidReportStats()
        stats.report("touch-a", 1_000)
        stats.parsed("touch-a")
        stats.forwarded("touch-a", 1_100)
        stats.report("touch-b", 2_000)
        stats.parsed("touch-b")
        stats.dropped("touch-b", HidReportStats.Drop.NO_TOUCH_CHANNEL)

        val summary = stats.summary(3_000)
        assertTrue(summary.contains("设备=2"))
        assertTrue(summary.contains("收到=2"))
        assertTrue(summary.contains("解析=2"))
        assertTrue(summary.contains("转发=1"))
        assertTrue(summary.contains("丢弃=1"))
        assertTrue(summary.contains("uuid=touch-a 收到=1 解析=1 转发=1 丢弃=0"))
        assertTrue(summary.contains("NO_TOUCH_CHANNEL=1"))
        assertEquals(2, stats.size())
    }

    @Test
    fun missingUuidIsGroupedTogether() {
        val stats = HidReportStats()
        stats.report(null, 1_000)
        stats.report(null, 1_500)
        val summary = stats.summary(2_000)
        assertTrue(summary.contains("uuid=${HidReportStats.NO_UUID} 收到=2"))
    }

    @Test
    fun silenceIsReportedOncePerQuietPeriod() {
        val stats = HidReportStats()
        stats.report("touch", 1_000)
        stats.forwarded("touch", 1_200)

        assertTrue(stats.silentDevices(30_000, 60_000).isEmpty())
        val first = stats.silentDevices(62_000, 60_000)
        assertEquals(1, first.size)
        assertEquals("touch", first[0].uuid)
        assertEquals(60_800L, first[0].silentMs)
        assertEquals(1L, first[0].forwarded)
        assertTrue(stats.silentDevices(90_000, 60_000).isEmpty())

        stats.report("touch", 95_000)
        assertTrue(stats.silentDevices(120_000, 60_000).isEmpty())
        assertEquals(1, stats.silentDevices(156_000, 60_000).size)
    }

    @Test
    fun devicesThatNeverSentAnythingAreNotReportedSilent() {
        val stats = HidReportStats()
        assertTrue(stats.silentDevices(1_000_000, 60_000).isEmpty())
        assertTrue(stats.isEmpty())
    }

    @Test
    fun devicesThatNeverForwardedATouchAreNotReportedSilent() {
        val stats = HidReportStats()
        // 只发过一条媒体键/电话报告就再也没有动静：静默是正常的，不能当成触摸消失。
        stats.report("media-key", 1_000)
        stats.parsed("media-key")
        assertTrue(stats.silentDevices(1_000_000, 60_000).isEmpty())
    }

    @Test
    fun emptySummaryIsExplicit() {
        val stats = HidReportStats()
        assertEquals("HID: 本轮未收到车机 HID 报文", stats.summary(0))
    }
}
