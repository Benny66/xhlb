package com.carrot.peeler.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/**
 * `PeelStats` 的单测（任务 2.2）：跨天归零、同日累加、累计只增不减。
 *
 * 全部在 plain JVM 上跑：存储用内存实现、日期用可变字符串注入，
 * 不碰 `SharedPreferences`，也不需要 `Robolectric`。
 */
class PeelStatsTest {

    /** 内存版 [PeelStatsStore]（键值都当字符串存，够验证语义）。 */
    private class FakeStore(
        private val values: MutableMap<String, Any> = mutableMapOf(),
    ) : PeelStatsStore {
        override fun getInt(key: String, fallback: Int): Int = values[key] as? Int ?: fallback
        override fun putInt(key: String, value: Int) {
            values[key] = value
        }

        override fun getString(key: String): String? = values[key] as? String
        override fun putString(key: String, value: String) {
            values[key] = value
        }
    }

    private var today = "2026-12-02"
    private val store = FakeStore()
    private val stats = PeelStats(store) { today }

    @Test
    fun sameDayAccumulates() {
        assertEquals(PeelCounts(0, 0), stats.read())

        assertEquals(PeelCounts(1, 1), stats.increment())
        assertEquals(PeelCounts(2, 2), stats.increment())
        // 同一天反复读不归零、也不自增
        assertEquals(PeelCounts(2, 2), stats.read())
        assertEquals(PeelCounts(2, 2), stats.read())
    }

    @Test
    fun nextDayResetsTodayAndKeepsTotal() {
        stats.increment()
        stats.increment()
        stats.increment()
        assertEquals(PeelCounts(3, 3), stats.read())

        // 跨天：今日归零、累计保留
        today = "2026-12-03"
        assertEquals("跨天后今日必须归零、累计不能跟着清", PeelCounts(0, 3), stats.read())

        // 新的一天第一次换根：今日 1、累计 4
        assertEquals(PeelCounts(1, 4), stats.increment())
    }

    @Test
    fun rolloverWritesNewDateSoItHappensOnlyOnce() {
        stats.increment()
        today = "2026-12-03"
        stats.read()
        assertEquals("归零后必须写回新日期", "2026-12-03", store.getString(PeelStats.KEY_TODAY_DATE))
        assertEquals(0, store.getInt(PeelStats.KEY_TODAY_COUNT, -1))

        // 同一天再读一次不能再归零（否则刚削的一根会被抹掉）
        stats.increment()
        assertEquals(PeelCounts(1, 2), stats.read())
    }

    @Test
    fun totalNeverDecreasesAcrossDays() {
        var lastTotal = 0
        for (day in 1..5) {
            today = "2026-12-%02d".format(day)
            stats.increment()
            stats.increment()
            val counts = stats.read()
            assertTrue("累计数掉了：$lastTotal → ${counts.total}", counts.total > lastTotal)
            lastTotal = counts.total
        }
        assertEquals(10, lastTotal)
    }

    @Test
    fun localDateIsZeroPaddedLocalFormat() {
        val utc = TimeZone.getTimeZone("UTC")
        val calendar = Calendar.getInstance(utc).apply {
            clear()
            set(2026, Calendar.JANUARY, 5, 9, 7, 3)
        }
        assertEquals("2026-01-05", PeelStats.localDate(calendar.timeInMillis, utc))

        // 时区必须真的生效：UTC 1999-12-31 23:30 = 东八区 2000-01-01 07:30
        val crossing = Calendar.getInstance(utc).apply {
            clear()
            set(1999, Calendar.DECEMBER, 31, 23, 30, 0)
        }
        assertEquals("1999-12-31", PeelStats.localDate(crossing.timeInMillis, utc))
        assertEquals(
            "跨时区必须换日（「今日」按本地日期切）",
            "2000-01-01",
            PeelStats.localDate(crossing.timeInMillis, TimeZone.getTimeZone("Asia/Shanghai")),
        )
    }

    @Test
    fun readDoesNotCreateCountThatWasNeverWritten() {
        assertEquals(PeelCounts(0, 0), stats.read())
        // 首次读会把日期写进去（供后续跨天比较），但不应凭空产生计数
        assertEquals(0, store.getInt(PeelStats.KEY_TODAY_COUNT, 0))
        assertEquals("2026-12-02", store.getString(PeelStats.KEY_TODAY_DATE))
    }
}
