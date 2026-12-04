package com.carrot.peeler.haptic

import com.carrot.peeler.peel.FeelTier
import com.carrot.peeler.peel.PeelTuning

/**
 * 震动决策器（design D7，纯 Kotlin，零 `android.*`）。
 *
 * 三档参数（时长全部落在既有需求的 10–20ms 口径内、同档最小间隔都 ≥50ms）：
 *
 * | 档位 | 时长 | 幅度 | 最小间隔 |
 * |---|---|---|---|
 * | [FeelTier.SMOOTH] | 10ms | 48 | 70ms（连续削动 ≥1.5s 后拉到 140ms） |
 * | [FeelTier.TEAR] | 12ms | 130 | 50ms |
 * | [FeelTier.NODULE] | 20ms | 210 | 50ms |
 *
 * **两条防嗡鸣机制**（本类存在的全部理由）：
 *
 * 1. **稀疏化**：连续削动 ≥`HAPTIC_SMOOTH_SPARSE_AFTER_MS`（1.5s）之后，顺滑档的间隔从 70ms
 *    拉到 140ms（占空比 14.3% → 7%）。真机上「高速来回划」读作的糊成一片的嗡鸣就是这一档。
 * 2. **1 秒滚动窗口的总时长预算**（`HAPTIC_WINDOW_BUDGET_MS` = 200ms）：**按总时长而不是次数**
 *    限制——三档时长不同（10/12/20），按次数会让「结节密集」时占空比翻倍；按总时长才真的
 *    锁住「马达开着的比例 ≤20%」。超预算**直接丢弃、不排队**（排队会在抬手后补震，读作怪异）。
 *
 * 窗口是**真正的滑动窗口**（记下每次放行的 `(时刻, 时长)`，判的时候回看 1000ms），
 * 不是「按整秒对齐的分桶」——后者在跨秒边界上能让 1 秒窗口内塞进近 300ms。
 *
 * 纯 Kotlin：本文件禁止 import 任何 `android.*`（[HapticPlannerTest] 在 plain JVM 里断言预算池）。
 */
class HapticPlanner {

    /** 一次放行的决策结果：时长（ms）与幅度（`VibrationEffect` 的 amplitude，1..255）。 */
    data class Fired(val durationMs: Long, val amplitude: Int)

    /** 档位参数（design D7 的三行表）。 */
    private class Params(val durationMs: Long, val amplitude: Int, val intervalMs: Long)

    private var lastFireMs: Long = NEVER

    /** 连续削动的起始时刻；`NEVER` 表示当前不在连续削动里。 */
    private var continuousSinceMs: Long = NEVER

    // 滑动窗口的火花记录（环形缓冲；1 秒内最多约 20 次放行，32 足够）
    private val windowTimes = LongArray(WINDOW_SLOTS)
    private val windowDurations = LongArray(WINDOW_SLOTS)
    private var windowHead = 0
    private var windowCount = 0

    /**
     * 决策一次震动请求。
     *
     * @param nowMs 当前时刻（`SystemClock.uptimeMillis()` 或单测里的假时钟）
     * @param tier 档位（[FeelTier.TEAR] 优先，其次结节，其余顺滑）
     * @param continuous 当前是否处于「手指一直没离开」的连续削动
     * @return 放行时返回 (时长, 幅度)；被间隔或预算挡下时返回 `null`（**不排队**）
     */
    fun plan(nowMs: Long, tier: FeelTier, continuous: Boolean): Fired? {
        trackContinuous(nowMs, continuous)
        val params = paramsOf(tier, nowMs)

        // 1) 同档最小间隔（首次放行的 lastFireMs 是 NEVER，必然通过）
        if (lastFireMs != NEVER && nowMs - lastFireMs < params.intervalMs) return null

        // 2) 1 秒滑动窗口的总时长预算
        pruneWindow(nowMs)
        if (windowUsedMs() + params.durationMs > PeelTuning.HAPTIC_WINDOW_BUDGET_MS) return null

        // 3) 放行并记账
        record(nowMs, params.durationMs)
        lastFireMs = nowMs
        return Fired(params.durationMs, params.amplitude)
    }

    /** 当前滑动窗口内已经放行的总时长（ms），供日志 / 验收读取。 */
    fun windowUsedMs(nowMs: Long): Long {
        pruneWindow(nowMs)
        return windowUsedMs()
    }

    /** 重置全部状态（换根 / 开关切换时用，避免上一根的窗口预算与间隔卡住新的震动）。 */
    fun reset() {
        lastFireMs = NEVER
        continuousSinceMs = NEVER
        windowHead = 0
        windowCount = 0
    }

    // ------------------------------------------------------------------ 内部

    private fun trackContinuous(nowMs: Long, continuous: Boolean) {
        if (!continuous) {
            continuousSinceMs = NEVER
            return
        }
        if (continuousSinceMs == NEVER) continuousSinceMs = nowMs
    }

    private fun paramsOf(tier: FeelTier, nowMs: Long): Params = when (tier) {
        FeelTier.TEAR -> Params(
            PeelTuning.HAPTIC_TEAR_DURATION_MS,
            PeelTuning.HAPTIC_TEAR_AMPLITUDE,
            PeelTuning.HAPTIC_TEAR_INTERVAL_MS,
        )

        FeelTier.NODULE -> Params(
            PeelTuning.HAPTIC_NODULE_DURATION_MS,
            PeelTuning.HAPTIC_NODULE_AMPLITUDE,
            PeelTuning.HAPTIC_NODULE_INTERVAL_MS,
        )

        FeelTier.SMOOTH -> {
            val sparse = continuousSinceMs != NEVER &&
                nowMs - continuousSinceMs >= PeelTuning.HAPTIC_SMOOTH_SPARSE_AFTER_MS
            Params(
                PeelTuning.HAPTIC_SMOOTH_DURATION_MS,
                PeelTuning.HAPTIC_SMOOTH_AMPLITUDE,
                if (sparse) {
                    PeelTuning.HAPTIC_SMOOTH_SPARSE_INTERVAL_MS
                } else {
                    PeelTuning.HAPTIC_SMOOTH_INTERVAL_MS
                },
            )
        }
    }

    /** 丢掉滑出 1000ms 窗口的记录。 */
    private fun pruneWindow(nowMs: Long) {
        while (windowCount > 0) {
            val time = windowTimes[windowHead]
            if (nowMs - time < PeelTuning.HAPTIC_WINDOW_MS) return
            windowHead = (windowHead + 1) % WINDOW_SLOTS
            windowCount--
        }
    }

    private fun windowUsedMs(): Long {
        var sum = 0L
        var i = 0
        while (i < windowCount) {
            sum += windowDurations[(windowHead + i) % WINDOW_SLOTS]
            i++
        }
        return sum
    }

    private fun record(nowMs: Long, durationMs: Long) {
        if (windowCount == WINDOW_SLOTS) {
            // 满了就挤掉最旧的一条（正常节奏下 1 秒内最多 20 次，只有极端伪造输入会走到这里）
            windowHead = (windowHead + 1) % WINDOW_SLOTS
            windowCount--
        }
        val index = (windowHead + windowCount) % WINDOW_SLOTS
        windowTimes[index] = nowMs
        windowDurations[index] = durationMs
        windowCount++
    }

    private companion object {
        /** 「从未发生」的哨兵值（`uptimeMillis` 永远为正，`-1` 不会与真实时刻混淆）。 */
        const val NEVER = -1L

        /** 滑动窗口的环形缓冲槽数（1 秒最多约 20 次放行，32 留足余量）。 */
        const val WINDOW_SLOTS = 32
    }
}
