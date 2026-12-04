package com.carrot.peeler.peel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `TearModel` 的单测（refine-peel-feel 2.1 / design D5 / spec「皮断裂的判定与无惩罚约束」）。
 *
 * 阈值本身不写死：一律从 [TearModel.thresholdPxPerMs] 取（它又只读 [PeelFeel] 的 `h`），
 * 因此调 `TEAR_SPEED_*` 不会让本文件失效。
 *
 * 判据四条：
 * 1. 软处（`h = 0.10`）快甩才断、慢拖不断；
 * 2. 硬处（`h = 0.90`）同样的速度就断（spec 场景「硬处更容易断」）；
 * 3. 阈值边界：`vTear − 0.01` 不断、`= vTear` 断；
 * 4. `gained = 0`（只在已削区蹭）时任何速度都不断，且片数只可能是 1 或 2。
 */
class TearModelTest {

    /** 软处：1.8 px/ms 拖不断、5.0 px/ms 甩得断。 */
    @Test
    fun softSurfaceNeedsARealFlick() {
        val soft = 0.10f
        assertFalse(
            "软处 1.8px/ms 不该断（阈值 ${TearModel.thresholdPxPerMs(soft)}）",
            TearModel.shouldTear(1.8f, soft, gained = 500),
        )
        assertTrue(
            "软处 5.0px/ms 必须断",
            TearModel.shouldTear(5.0f, soft, gained = 500),
        )
    }

    /** 硬处：同样的 1.8 px/ms 就断（阈值随硬度递减）。 */
    @Test
    fun hardSurfaceTearsAtTheSameSpeed() {
        val hard = 0.90f
        assertTrue(
            "硬处 1.8px/ms 必须断（阈值 ${TearModel.thresholdPxPerMs(hard)}）",
            TearModel.shouldTear(1.8f, hard, gained = 500),
        )
        assertTrue(
            "硬处阈值必须低于软处",
            TearModel.thresholdPxPerMs(hard) < TearModel.thresholdPxPerMs(0.10f),
        )
    }

    /** 边界：阈值 −0.01 不断、恰好等于阈值断（`>=` 语义）。 */
    @Test
    fun thresholdBoundaryIsInclusive() {
        for (h in floatArrayOf(0f, 0.10f, 0.55f, 0.90f, 1f)) {
            val threshold = TearModel.thresholdPxPerMs(h)
            assertFalse(
                "h=$h：${threshold - 0.01f} 不该断",
                TearModel.shouldTear(threshold - 0.01f, h, gained = 300),
            )
            assertTrue(
                "h=$h：恰好等于阈值 $threshold 必须断",
                TearModel.shouldTear(threshold, h, gained = 300),
            )
        }
    }

    /** `gained = 0`（只是蹭到已削区）时任何速度都不断；速度非有限值也不断。 */
    @Test
    fun noPeelMeansNoTear() {
        for (speed in floatArrayOf(0f, 1f, 3f, 10f, 100f)) {
            assertFalse(
                "gained=0 时速度 $speed 不得断皮（凭空掉皮会读作「没削到也掉」）",
                TearModel.shouldTear(speed, 0.90f, gained = 0),
            )
        }
        assertFalse(TearModel.shouldTear(Float.NaN, 0.90f, gained = 100))
        assertFalse(TearModel.shouldTear(Float.POSITIVE_INFINITY, 0.90f, gained = 100))
        assertFalse(TearModel.shouldTear(-1f, 0.90f, gained = 100))
    }

    /** `plan` 只可能给出 1 或 2 片；断时弧长系数 0.55，不断时 1.0。 */
    @Test
    fun planOnlyReturnsOneOrTwoPieces() {
        var speed = 0f
        while (speed <= 6.0001f) {
            var h = 0f
            while (h <= 1.0001f) {
                for (gained in intArrayOf(0, 1, 200, 5000)) {
                    val plan = TearModel.plan(speed, h, gained)
                    assertTrue("片数 ${plan.pieces} 不是 1 或 2", plan.pieces == 1 || plan.pieces == 2)
                    if (plan.pieces == 2) {
                        assertEquals(
                            "断皮每片的弧长系数",
                            PeelTuning.TEAR_PIECE_ARC_SCALE,
                            plan.arcScale,
                            0f,
                        )
                    } else {
                        assertEquals("整片的弧长系数", 1f, plan.arcScale, 0f)
                    }
                    assertEquals(
                        "断皮判定与片数必须自洽",
                        TearModel.shouldTear(speed, h, gained),
                        plan.pieces == 2,
                    )
                }
                h += 0.05f
            }
            speed += 0.1f
        }
    }
}
