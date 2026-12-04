package com.carrot.peeler.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 今日 / 累计根数（spec「界面显示削皮进度与换根入口」的计数部分）。
 *
 * 三条被锁死的语义：
 * 1. **每次换根 +1**：自动换根与手动换根都会走到同一个 `startEntering`，计数只挂在
 *    `onRootChanged` 上，因此不会出现「手动换根不计数」或「一根算两次」；
 * 2. **今日按本地日期切换**：读的时候若存的日期不是今天，今日归零并写回新日期
 *    （跨天第一次读就归零，不依赖后台定时器）；
 * 3. **累计只增不减**：跨天只重置今日，`totalCount` 一直累加。
 *
 * **纯 Kotlin（不 import 任何 `android.*`）**：存储与「今天」都从构造参数注入，
 * 因此 [PeelStatsTest] 能在 plain JVM 里跑。Android 侧实现见 [SharedPrefsPeelStatsStore]。
 */
class PeelStats(
    private val store: PeelStatsStore,
    /** 本地日期 `yyyy-MM-dd`（注入以便单测跨天，见 [localDate]）。 */
    private val today: () -> String,
) {

    /** 读一次当前计数（必要时先跨天归零）。 */
    fun read(): PeelCounts {
        rolloverIfNeeded()
        return currentCounts()
    }

    /** 换根一次：今日 +1、累计 +1，返回写入后的值。 */
    fun increment(): PeelCounts {
        rolloverIfNeeded()
        val before = currentCounts()
        val next = PeelCounts(today = before.today + 1, total = before.total + 1)
        store.putInt(KEY_TODAY_COUNT, next.today)
        store.putInt(KEY_TOTAL_COUNT, next.total)
        return next
    }

    private fun currentCounts(): PeelCounts = PeelCounts(
        today = store.getInt(KEY_TODAY_COUNT, 0),
        total = store.getInt(KEY_TOTAL_COUNT, 0),
    )

    /**
     * 跨天归零。返回是否发生了归零。
     *
     * 判定只看「存下的日期串 ≠ 今天」——同一自然日内反复读不会重复归零。
     */
    private fun rolloverIfNeeded(): Boolean {
        val now = today()
        if (store.getString(KEY_TODAY_DATE) == now) return false
        store.putString(KEY_TODAY_DATE, now)
        store.putInt(KEY_TODAY_COUNT, 0)
        return true
    }

    companion object {
        const val KEY_TODAY_COUNT = "todayCount"
        const val KEY_TODAY_DATE = "todayDate"
        const val KEY_TOTAL_COUNT = "totalCount"

        /** 本地日期串（`yyyy-MM-dd`，按 [zone]）。单测注入固定时区即可确定性复现跨天。 */
        fun localDate(nowMs: Long, zone: TimeZone = TimeZone.getDefault()): String =
            SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = zone }.format(Date(nowMs))
    }
}

/** 计数快照。 */
data class PeelCounts(val today: Int, val total: Int)

/**
 * 计数持久化的最小后端：只用到 int / 两个 string 键。
 *
 * 抽成接口的唯一目的：让 [PeelStats] 的跨天 / 累加逻辑能在 plain JVM 单测里注入内存实现，
 * 不必拉起 `SharedPreferences`。
 */
interface PeelStatsStore {
    fun getInt(key: String, fallback: Int): Int
    fun putInt(key: String, value: Int)
    fun getString(key: String): String?
    fun putString(key: String, value: String)
}
