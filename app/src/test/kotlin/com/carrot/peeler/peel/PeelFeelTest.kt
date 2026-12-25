package com.carrot.peeler.peel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `PeelFeel` 的单测（refine-peel-feel 1.3 / design D1 / spec「手感信号单源」）。
 *
 * 三组判据：
 * 1. **三通道单调且方向正确**：`h` 上升 → 削除增益降、音色变闷（中心频率降、Q 升）、
 *    档位在 `NODULE_HARD_THRESHOLD` 处由 SMOOTH 变 NODULE；
 * 2. **边界值**：`h = 0 / 1` 的四个读数逐个对常量；
 * 3. **同源**：同一 `SurfaceHit` 经 [PeelFeel.hardnessAtHit] 与「手工 `uvOfHit` → `hardnessAt`」
 *    两条路径得到**逐位相同**的 `h`（多一处换算就会在这里露出来）。
 */
class PeelFeelTest {

    // ---------------------------------------------------------------- 三通道单调

    @Test
    fun peelGainDecreasesWithHardness() {
        var previous = PeelFeel.peelGain(0f)
        var step = 1
        while (step <= 100) {
            val h = step / 100f
            val gain = PeelFeel.peelGain(h)
            assertTrue("h=$h 的削除增益 $gain 没有低于上一档 $previous", gain < previous)
            previous = gain
            step++
        }
    }

    @Test
    fun timbreBecomesDarkerAndThickerWithHardness() {
        val speedNorm = 0.5f
        var previousCenter = PeelFeel.soundCenterHz(speedNorm, 0f)
        var previousQ = PeelFeel.soundQ(0f)
        var previousGain = PeelFeel.soundGain(0f)
        var step = 1
        while (step <= 100) {
            val h = step / 100f
            val center = PeelFeel.soundCenterHz(speedNorm, h)
            val q = PeelFeel.soundQ(h)
            val gain = PeelFeel.soundGain(h)
            assertTrue("h=$h 的中心频率 $center 没有随硬度下降", center < previousCenter)
            assertTrue("h=$h 的 Q=$q 没有随硬度上升", q > previousQ)
            assertTrue("h=$h 的增益 $gain 没有随硬度上升", gain > previousGain)
            previousCenter = center
            previousQ = q
            previousGain = gain
            step++
        }
    }

    /** 档位在阈值处由 SMOOTH 变 NODULE；`tear` 优先级最高。 */
    @Test
    fun tierSwitchesAtHardThreshold() {
        val threshold = PeelTuning.NODULE_HARD_THRESHOLD
        assertEquals(FeelTier.SMOOTH, PeelFeel.tier(threshold - 0.01f, tear = false))
        assertEquals(FeelTier.NODULE, PeelFeel.tier(threshold, tear = false))
        assertEquals(FeelTier.NODULE, PeelFeel.tier(1f, tear = false))
        assertEquals(FeelTier.SMOOTH, PeelFeel.tier(0f, tear = false))
        // tear 优先：哪怕落在光滑处也报 TEAR
        assertEquals(FeelTier.TEAR, PeelFeel.tier(0f, tear = true))
        assertEquals(FeelTier.TEAR, PeelFeel.tier(1f, tear = true))
        // 全 1 硬度下只能出现 NODULE 或 TEAR（不存在「硬处报 SMOOTH」）
        assertEquals(FeelTier.NODULE, PeelFeel.tier(PeelTuning.NODULE_HARDNESS_BASE + PeelTuning.NODULE_HARDNESS_PEAK, false))
    }

    // ------------------------------------------------------------------ 边界值

    @Test
    fun boundaryValuesMatchConstants() {
        assertEquals("h=0 时不得有任何阻力", 1f, PeelFeel.peelGain(0f), 0f)
        assertEquals("h=1 时的削除增益", 0.70f, PeelFeel.peelGain(1f), 1e-6f)
        assertEquals(
            "结节中心的削除增益（h=0.90）",
            1f - PeelTuning.RESISTANCE_PEEL_DROP * 0.90f,
            PeelFeel.peelGain(0.90f),
            1e-6f,
        )
        assertEquals("软处断皮阈值", 2.6f, PeelFeel.tearSpeedPxPerMs(0f), 1e-6f)
        assertEquals("硬处断皮阈值", 1.3f, PeelFeel.tearSpeedPxPerMs(1f), 1e-6f)
        assertEquals("软处断皮阈值必须读常量", PeelTuning.TEAR_SPEED_SOFT_PX_PER_MS, PeelFeel.tearSpeedPxPerMs(0f), 0f)
        assertEquals("硬处断皮阈值必须读常量", PeelTuning.TEAR_SPEED_HARD_PX_PER_MS, PeelFeel.tearSpeedPxPerMs(1f), 1e-6f)
        // 越界输入必须被钳到 [0,1]，不得让增益跑到 1 以上或负数
        assertEquals(1f, PeelFeel.peelGain(-0.5f), 0f)
        assertEquals(0.70f, PeelFeel.peelGain(3f), 1e-6f)
    }

    // -------------------------------------------------------------------- 同源

    /**
     * 同一 `SurfaceHit`：`hardnessAtHit` 与「手工 uvOfHit → NoduleField.hardnessAt」逐位相同。
     *
     * 同时覆盖三个位置：结节中心附近（取最靠近镜头的那颗）、结节之间、顶端圆头（`v` 被钳到 0）。
     */
    @Test
    fun hardnessAtHitIsBitIdenticalToManualMapping() {
        val camera = CarrotCamera(1080, 1920)
        val pose = CarrotPose()
        var checked = 0
        // 新资产取景更小（整根含缨占屏 70%，柱身宽 ≈250px），24×24 采样只剩几十个命中点不够覆盖；
        // 48×48 把网格步长降到 22px，实测命中 > 200 个屏幕点。
        val samples = 48
        for (i in 0 until samples) {
            for (j in 0 until samples) {
                val px = 1080f * (i + 0.5f) / samples
                val py = 1920f * (j + 0.5f) / samples
                val hit = camera.pick(pose, px, py) ?: continue
                val manualUv = CarrotGeometry.uvAt(hit.v, hit.u * 360f)
                val manual = NoduleField.hardnessAt(manualUv[0], manualUv[1])
                assertEquals(
                    "命中点 ($px, $py) 的硬度不是同一份",
                    manual,
                    PeelFeel.hardnessAtHit(hit),
                    0f,
                )
                assertTrue("硬度必须落在 [0,1]：$manual", manual in 0f..1f)
                checked++
            }
        }
        assertTrue("一个表面点都没命中，用例本身失效", checked > 100)
    }

    /**
     * **同源性判据**：命中结节中心附近的点，`h` 必须真的高；命中远离结节处必须低。
     *
     * 这条把「几何凸起位置」与「硬度峰值位置」在屏幕上对齐了一次（`pick` 走的是同一份
     * `CarrotGeometry`），是 `spec` 场景「凸起位置就是硬的位置」的屏幕空间版本。
     */
    @Test
    fun pickAtNoduleCenterReportsHighHardness() {
        val camera = CarrotCamera(1080, 1920)
        // 把结节转到正面：模型矩阵里 Ry(φ) 把本体角 θ 映射成世界角 θ − φ，
        // 因此「世界角 = 90°（正对镜头）」要求 φ = θ − 90°。
        val noduleIndex = 0
        val noduleThetaDeg = NoduleField.CENTER_U[noduleIndex] * 360f
        val pose = CarrotPose(rotationDeg = noduleThetaDeg - 90f)
        // 结节中心的本体 v（由纹理 v 反解；资产 uv.y 0=尾尖、1=顶端，与 App 的 v 反向）
        val bodyV = (1f - CarrotGeometry.CAP_UV_SPAN - NoduleField.CENTER_V[noduleIndex]) /
            (1f - 2f * CarrotGeometry.CAP_UV_SPAN)
        val point = CarrotGeometry.surfacePoint(bodyV, noduleThetaDeg)
        val screen = camera.project(pose, point.x, point.y, point.z)
        val hit = camera.pick(pose, screen[0], screen[1])
        assertTrue("结节中心没有命中", hit != null)
        val hardness = PeelFeel.hardnessAtHit(hit!!)
        assertTrue("结节中心命中点的硬度 $hardness < 0.85", hardness >= 0.85f)
    }
}
