package com.carrot.peeler.peel

import com.carrot.peeler.render.RenderTuning
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * **覆盖率口径与渲染阈值必须相等**（`fix-peel-completion-accuracy` 的核心约束）。
 *
 * 两个常量分别属于两套口径，运行时彼此看不见：
 * 1. `PeelTuning.CELL_PEELED_THRESHOLD` —— 统计侧，「一个采样点算不算已削」，是覆盖率的分子口径；
 * 2. `RenderTuning.PEEL_EDGE_HI` —— 渲染侧，着色器 `smoothstep(PEEL_EDGE_LO, PEEL_EDGE_HI, mask)`
 *    的上界，掩码到这里果肉混合因子才等于 1.0，即「画面上读作完全削开」。
 *
 * **不等就是灾难**：曾经 `CELL_PEELED_THRESHOLD = 0.35` 而 `PEEL_EDGE_HI = 0.50`，
 * `smoothstep(0.34, 0.50, 0.35)` 只输出 `0.02` —— 统计上算削了、视觉上只有 2% 果肉，
 * 同一轨迹的覆盖率**虚高约 8 个百分点**（实测 0.35 口径 93.6% vs 0.50 口径 85.2%）。
 * 用户报的「还有皮却显示 100%」就是这个差值的直接后果。
 *
 * 这条约束此前**只靠注释与规格守着**（`app/src/test` 下零用例引用 `RenderTuning`），
 * 所以本类补上唯一一条机械可判的断言。`RenderTuning` 是纯 Kotlin（无 `android.*` import），
 * 可以在 plain JVM 单测里直接加载。
 */
class ThresholdAlignmentTest {

    /**
     * 两个阈值必须**精确相等**（delta = 0，不是「接近」）。
     *
     * 若这条红了：先确认改的是哪一个常量，再**两个一起改**——只动统计侧会让读数与画面脱节，
     * 只动渲染侧会把削口的软环带 / 凹陷坡（`PEEL_RING_*`、`PEEL_DENT_*` 一整组都标定在
     * `0.34–0.50` 这条窗口上）挤成阶跃，还会连带动十几个常量重标定。
     *
     * `deltas = 0f` 是刻意的：允许「近似」就等于把 8 个百分点的虚高重新放回来。
     */
    @Test
    fun coverageThresholdEqualsRenderEdgeHi() {
        assertEquals(
            "覆盖率口径与渲染阈值必须相等：不等会让「统计算削了、画面还是皮」",
            PeelTuning.CELL_PEELED_THRESHOLD,
            RenderTuning.PEEL_EDGE_HI,
            0f,
        )
    }
}
