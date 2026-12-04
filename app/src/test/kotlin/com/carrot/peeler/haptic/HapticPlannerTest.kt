package com.carrot.peeler.haptic

import com.carrot.peeler.peel.FeelTier
import com.carrot.peeler.peel.PeelTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `HapticPlanner` 的单测（refine-peel-feel 3.1 / design D7）。
 *
 * 四条判据对应规格里可机械验证的四件事：
 * 1. **1 秒滑动窗口的总时长 ≤200ms**（按总时长不按次数，且是真正的滑动窗口）；
 * 2. **稀疏化**：连续削动 1.5s 之后顺滑档间隔 70ms → 140ms（14/s → 7/s）；
 * 3. 三档时长全部 ∈ [10, 20]、同档间隔 ≥50ms；
 * 4. 首次调用总放行。
 */
class HapticPlannerTest {

    /**
     * ① 预算池：1 秒内连打 100 次 NODULE（每 10ms 一次）→ 只放行 10 次、累计 200ms。
     *
     * 10 次来自两个约束的合成：间隔 50ms（1 秒最多 20 次）与预算 200/20 = 10 次。
     */
    @Test
    fun budgetCapsOneSecondWindowTo200ms() {
        val planner = HapticPlanner()
        var fired = 0
        var totalMs = 0L
        var nowMs = 0L
        while (nowMs < PeelTuning.HAPTIC_WINDOW_MS) {
            val firedPlan = planner.plan(nowMs, FeelTier.NODULE, continuous = true)
            if (firedPlan != null) {
                fired++
                totalMs += firedPlan.durationMs
            }
            nowMs += 10
        }
        assertEquals("1 秒窗口内 NODULE 应只放行 10 次（200ms / 20ms）", 10, fired)
        assertEquals("放行的总时长必须正好用满预算", PeelTuning.HAPTIC_WINDOW_BUDGET_MS, totalMs)
        assertTrue(
            "累计时长不得超过预算：$totalMs",
            totalMs <= PeelTuning.HAPTIC_WINDOW_BUDGET_MS,
        )
    }

    /**
     * ①（更强的一条）**任意** 1000ms 滑动窗口都不超预算——不是「按整秒对齐的分桶」。
     *
     * 混合三档、不规则节奏（每 7ms 一次请求）、连续与不连续交替，逐个火点独立复算窗口。
     */
    @Test
    fun noSlidingWindowEverExceedsBudget() {
        val planner = HapticPlanner()
        val fires = ArrayList<LongArray>()
        var nowMs = 0L
        while (nowMs <= 5000L) {
            val tier = when ((nowMs / 100) % 3) {
                0L -> FeelTier.NODULE
                1L -> FeelTier.TEAR
                else -> FeelTier.SMOOTH
            }
            val firedPlan = planner.plan(nowMs, tier, continuous = (nowMs / 700) % 2 == 0L)
            if (firedPlan != null) {
                fires.add(longArrayOf(nowMs, firedPlan.durationMs))
                assertEquals(
                    "windowUsedMs 与逐条记录之和必须一致",
                    fires.filter { it[0] > nowMs - 1000 }.sumOf { it[1] },
                    planner.windowUsedMs(nowMs),
                )
            }
            // 独立复算：以当前时刻为右端点的 1000ms 窗口
            var used = 0L
            for (fire in fires) {
                if (fire[0] > nowMs - PeelTuning.HAPTIC_WINDOW_MS) used += fire[1]
            }
            assertTrue("t=$nowMs 的 1 秒窗口累计 $used 超过 ${PeelTuning.HAPTIC_WINDOW_BUDGET_MS}ms", used <= PeelTuning.HAPTIC_WINDOW_BUDGET_MS)
            nowMs += 7
        }
        assertTrue("一次都没放行，用例本身失效", fires.isNotEmpty())
    }

    /** ② 稀疏化：连续削动 1.5s 前 ≈14 次/秒、之后 ≈7 次/秒。 */
    @Test
    fun smoothSparsifiesAfterContinuous() {
        val planner = HapticPlanner()
        var firstHalf = 0
        var secondHalf = 0
        var nowMs = 0L
        while (nowMs < 3000L) {
            if (planner.plan(nowMs, FeelTier.SMOOTH, continuous = true) != null) {
                if (nowMs < PeelTuning.HAPTIC_SMOOTH_SPARSE_AFTER_MS) firstHalf++ else secondHalf++
            }
            nowMs += 5
        }
        // 前 1.5s / 70ms ≈ 21 次；后 1.5s / 140ms ≈ 10 次
        assertTrue("前 1.5s 放行 $firstHalf 次（期望 ≈21，即 14/s）", firstHalf in 20..23)
        assertTrue("后 1.5s 放行 $secondHalf 次（期望 ≈10，即 7/s）", secondHalf in 9..12)
        assertTrue("稀疏化之后必须明显更稀", secondHalf < firstHalf / 2 + 2)
    }

    /** ②反面：只有「连续」才稀疏化；抬手再按下（`continuous = false`）立刻恢复 70ms。 */
    @Test
    fun sparsificationResetsWhenFingerLifts() {
        val planner = HapticPlanner()
        // 连续 2 秒 → 进入稀疏态
        var nowMs = 0L
        while (nowMs < 2000L) {
            planner.plan(nowMs, FeelTier.SMOOTH, continuous = true)
            nowMs += 5
        }
        // 抬手：重置连续起点
        planner.plan(nowMs, FeelTier.SMOOTH, continuous = false)
        nowMs += 200
        val start = nowMs
        var fired = 0
        while (nowMs < start + 1000L) {
            if (planner.plan(nowMs, FeelTier.SMOOTH, continuous = true) != null) fired++
            nowMs += 5
        }
        // 1 秒内按 70ms 间隔 ≈14 次（稀疏态只会给 7 次）
        assertTrue("抬手后必须回到 70ms 间隔（1 秒放行 $fired 次）", fired in 12..15)
    }

    /** ③ 三档时长全部落在 10–20ms，且同档两次放行之间的间隔 ≥50ms。 */
    @Test
    fun tiersStayWithinSpecRanges() {
        for (tier in FeelTier.values()) {
            val planner = HapticPlanner()
            var nowMs = 0L
            var lastFireMs = -1L
            var fires = 0
            while (nowMs < 1000L && fires < 3) {
                val firedPlan = planner.plan(nowMs, tier, continuous = false)
                if (firedPlan != null) {
                    assertTrue(
                        "$tier 的时长 ${firedPlan.durationMs}ms 不在 [10, 20]",
                        firedPlan.durationMs in 10L..20L,
                    )
                    assertTrue(
                        "$tier 的幅度 ${firedPlan.amplitude} 不在 [1, 255]",
                        firedPlan.amplitude in 1..255,
                    )
                    if (lastFireMs >= 0L) {
                        assertTrue(
                            "$tier 的同档间隔 ${nowMs - lastFireMs}ms < 50ms",
                            nowMs - lastFireMs >= PeelTuning.HAPTIC_MIN_INTERVAL_MS,
                        )
                    }
                    lastFireMs = nowMs
                    fires++
                }
                nowMs += 1
            }
            assertTrue("$tier 一次都没放行", fires >= 1)
        }
        assertEquals("档位必须是三档（顺滑 / 断裂 / 结节）", 3, FeelTier.values().size)
    }

    /** ④ 首次调用总放行（三档各一次）。 */
    @Test
    fun firstCallAlwaysFires() {
        for (tier in FeelTier.values()) {
            val planner = HapticPlanner()
            assertNotNull("$tier 的首次调用必须放行", planner.plan(0L, tier, continuous = false))
            assertNull("同档紧接着的第二次必须被间隔挡下", planner.plan(1L, tier, continuous = false))
        }
    }

    /** 换根 / 开关切换后 `reset()` 把间隔与窗口预算一起清掉。 */
    @Test
    fun resetClearsIntervalAndBudget() {
        val planner = HapticPlanner()
        var nowMs = 0L
        while (nowMs < 600L) {
            planner.plan(nowMs, FeelTier.NODULE, continuous = true)
            nowMs += 10
        }
        assertNull("预算用满后必须挡下", planner.plan(nowMs, FeelTier.NODULE, continuous = true))

        planner.reset()
        assertEquals(0L, planner.windowUsedMs(nowMs))
        assertNotNull("reset 之后必须立刻能震", planner.plan(nowMs, FeelTier.NODULE, continuous = true))
    }

    /** 超预算的请求**直接丢弃、不排队**：预算放开后的第一次只震一记，不会补震。 */
    @Test
    fun overBudgetRequestsAreDroppedNotQueued() {
        val planner = HapticPlanner()
        var nowMs = 0L
        var fired = 0
        while (nowMs < 600L) {
            if (planner.plan(nowMs, FeelTier.NODULE, continuous = true) != null) fired++
            nowMs += 10
        }
        assertEquals("600ms 内应放行 10 次", 10, fired)

        // 窗口滑过 1000ms 之后，一次性补一记（不是把之前挡下的都补上）
        assertNull("窗口未放开时仍然挡下", planner.plan(900L, FeelTier.NODULE, continuous = true))
        val afterReset = planner.plan(1200L, FeelTier.NODULE, continuous = true)
        assertNotNull("窗口滑过之后应放行一记", afterReset)
        assertEquals(
            "放行时长仍然只有一记",
            PeelTuning.HAPTIC_NODULE_DURATION_MS,
            afterReset!!.durationMs,
        )
    }
}
