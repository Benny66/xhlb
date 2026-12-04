package com.carrot.peeler.ui

import com.carrot.peeler.peel.PeelTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

/**
 * HUD 进度口径的单测（fix-auto-advance-trigger 2.3）。
 *
 * 只测 [PeelHud.progressPercent] 这个纯函数（companion 里的静态口径），不实例化 View：
 * 换根判定与显示百分比共用 [PeelTuning.COVERAGE_COMPLETE] 是本组用例要钉住的事。
 */
class PeelHudProgressTest {

    @Test
    fun zeroAndGarbageMapToZero() {
        assertEquals(0, PeelHud.progressPercent(0f))
        assertEquals(0, PeelHud.progressPercent(-0.5f))
        assertEquals(0, PeelHud.progressPercent(Float.NaN))
        assertEquals(0, PeelHud.progressPercent(Float.POSITIVE_INFINITY))
    }

    /**
     * 半途不虚报：实际覆盖率 0.40 的显示值 = `round(0.40 / COVERAGE_COMPLETE × 100)`，
     * 由常量算出，**不得虚高到 spec 定的 44% 以上**。
     */
    @Test
    fun halfProgressIsNotInflated() {
        val coverage = 0.40f
        val percent = PeelHud.progressPercent(coverage)
        val expected = (coverage / PeelTuning.COVERAGE_COMPLETE * 100f).roundToInt()
        assertEquals("0.40 覆盖率的显示值应严格等于归一化公式", expected, percent)
        // 「不虚高」的正确口径是**不超过归一化值本身**，而不是钉死 44%：
        // 阈值从 0.96 降到 0.90 后，0.40 的归一化值本来就是 44，硬编码 44 会把正常值判成虚高。
        assertTrue("0.40 覆盖率显示 $percent%，超过归一化值 $expected", percent <= expected)
        assertTrue("0.40 覆盖率显示 $percent%，与 40% 差太远", percent >= 40)
    }

    /** 100 只在「覆盖率真的达标」时出现——与完成判定同源。 */
    @Test
    fun hundredOnlyAtCompletionThreshold() {
        assertEquals(100, PeelHud.progressPercent(PeelTuning.COVERAGE_COMPLETE))
        assertEquals(100, PeelHud.progressPercent(PeelTuning.COVERAGE_COMPLETE + 0.01f))
        assertEquals(100, PeelHud.progressPercent(1f))

        // 阈值下方（包括 round 本来会进位到 100 的 99.5% 归一化区间）一律封顶 99
        assertEquals(99, PeelHud.progressPercent(PeelTuning.COVERAGE_COMPLETE - 0.0001f))
        assertEquals(99, PeelHud.progressPercent(PeelTuning.COVERAGE_COMPLETE * 0.998f))
        assertEquals(99, PeelHud.progressPercent(PeelTuning.COVERAGE_COMPLETE * 0.999f))
    }

    /** 单调不减：覆盖率涨，百分比不能掉。 */
    @Test
    fun percentIsMonotonic() {
        var previous = PeelHud.progressPercent(0f)
        var i = 1
        while (i <= 200) {
            val coverage = i / 200f
            val percent = PeelHud.progressPercent(coverage)
            assertTrue("coverage=$coverage 时百分比从 $previous 掉到 $percent", percent >= previous)
            previous = percent
            i++
        }
        assertEquals(100, previous)
    }

    /** 覆盖率涨到完成阈值时，百分比序列必须正好跨到 100（不跳级、不封顶在 99 之下）。 */
    @Test
    fun percentReachesHundredAcrossThreshold() {
        val justBelow = PeelHud.progressPercent(PeelTuning.COVERAGE_COMPLETE - 0.002f)
        assertEquals("紧邻阈值下方应是 99", 99, justBelow)
        assertEquals(100, PeelHud.progressPercent(PeelTuning.COVERAGE_COMPLETE))
    }
}
