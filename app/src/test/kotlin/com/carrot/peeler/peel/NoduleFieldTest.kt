package com.carrot.peeler.peel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * `NoduleField` 的单测（refine-peel-feel 1.2 / design D2 / spec「结节与硬度同源」）。
 *
 * 四条判据对应规格里唯一可机械验证的四件事：
 * 1. 中心硬、峰值凸起（`hardnessAt ≥ 0.85`、`bump == NODULE_BUMP`）；
 * 2. 结节之间是软的（中垂点 `hardness ≤ 0.15`）；
 * 3. `u` 环形连续（接缝两边同一个值，`u` 与 `u ± 1` 逐位相同）；
 * 4. 沿离开中心的方向硬度单调不增（核函数没有二次凸起）。
 *
 * 这里**不写死任何坐标**：中心的 `u` / `vTex` 一律从
 * `(j, k)` 网格号经 [NoduleField.CENTER_U] / [NoduleField.CENTER_V] 派生，
 * 改结节位置只要改 `GRID_J` / `GRID_K`，用例自动跟着走。
 */
class NoduleFieldTest {

    /** 结节中心（`u`、纹理 `v`）——必须恰好是网格顶点：`j/96` 与 `0.03 + k/96·0.94`。 */
    @Test
    fun centersSitOnMeshVertices() {
        for (i in 0 until PeelTuning.NODULE_COUNT) {
            val j = Math.round(NoduleField.CENTER_U[i] * CarrotMeshBuilder.SEGMENTS)
            val k = Math.round(
                (NoduleField.CENTER_V[i] - CarrotGeometry.CAP_UV_SPAN) /
                    (1f - 2f * CarrotGeometry.CAP_UV_SPAN) * CarrotMeshBuilder.RINGS,
            )
            assertEquals("结节 $i 的 u 不在网格顶点上", NoduleField.CENTER_U[i], j / 96f, 1e-6f)
            assertEquals("结节 $i 的 vTex 不在网格顶点上", NoduleField.CENTER_V[i], NoduleField.vTexOfRing(k), 1e-6f)
        }
    }

    /** ① 4 个中心：`hardnessAt ≥ 0.85`、`bump == NODULE_BUMP`（凸起与硬度同源的第一半）。 */
    @Test
    fun centersAreHardAndBulgeAtPeak() {
        for (i in 0 until PeelTuning.NODULE_COUNT) {
            val u = NoduleField.CENTER_U[i]
            val v = NoduleField.CENTER_V[i]
            val hardness = NoduleField.hardnessAt(u, v)
            val bump = NoduleField.bump(u, v)
            assertTrue("结节 $i 中心硬度 $hardness < 0.85（摸不到）", hardness >= 0.85f)
            assertEquals("结节 $i 中心硬度", 0.90f, hardness, 1e-6f)
            assertEquals("结节 $i 的凸起峰值必须是 NODULE_BUMP", PeelTuning.NODULE_BUMP, bump, 1e-6f)
            assertEquals("结节 $i 的核函数在中心必须为 1", 1f, NoduleField.weight(u, v), 1e-6f)
        }
    }

    /** ② 任意两颗之间的中垂点都是软的（`hardness ≤ 0.15`），否则结节会连成一片硬带。 */
    @Test
    fun midpointsBetweenNodulesAreSoft() {
        for (a in 0 until PeelTuning.NODULE_COUNT) {
            for (b in a + 1 until PeelTuning.NODULE_COUNT) {
                val midU = CarrotGeometry.wrapU(
                    (NoduleField.CENTER_U[a] + wrapDelta(NoduleField.CENTER_U[b] - NoduleField.CENTER_U[a])) * 0.5f,
                )
                val midV = (NoduleField.CENTER_V[a] + NoduleField.CENTER_V[b]) * 0.5f
                val hardness = NoduleField.hardnessAt(midU, midV)
                assertTrue(
                    "结节 $a 与 $b 的中垂点 ($midU, $midV) 硬度 $hardness > 0.15（两个结节连成硬带）",
                    hardness <= 0.15f,
                )
                assertEquals("中垂点就是基线硬度", PeelTuning.NODULE_HARDNESS_BASE, hardness, 1e-6f)
            }
        }
    }

    /** ③ 跨 `u = 0/1` 接缝连续：接缝两侧差 ≤1e-4，且 `u` 与 `u ± 1` 逐位相同（环形折法生效）。 */
    @Test
    fun fieldIsContinuousAcrossSeam() {
        val vSamples = floatArrayOf(0.10f, 0.20f, 0.30f) + NoduleField.CENTER_V
        for (v in vSamples) {
            val left = NoduleField.hardnessAt(0.999f, v)
            val right = NoduleField.hardnessAt(0.001f, v)
            assertTrue("v=$v 处接缝两侧硬度差 ${abs(left - right)} > 1e-4", abs(left - right) <= 1e-4f)
        }
        // 环形折法的直接证据：`u` 与 `u − 1` 是同一个点（对每个结节各验一次，含最靠近接缝的那颗）
        for (i in 0 until PeelTuning.NODULE_COUNT) {
            val u = NoduleField.CENTER_U[i]
            val v = NoduleField.CENTER_V[i]
            assertEquals(
                "结节 $i：u=$u 与 u-1 不是同一个点（u 方向没取环形最短距离）",
                NoduleField.hardnessAt(u, v),
                NoduleField.hardnessAt(u - 1f, v),
                0f,
            )
            assertEquals(
                "结节 $i：u=$u 与 u+1 的 bump 不一致",
                NoduleField.bump(u, v),
                NoduleField.bump(u + 1f, v),
                0f,
            )
        }
    }

    /** ④ 单调性：沿离开中心的方向（+u、−u、+vTex、−vTex 四个方向）硬度单调不增。 */
    @Test
    fun hardnessIsMonotoneAwayFromCenter() {
        for (i in 0 until PeelTuning.NODULE_COUNT) {
            val u = NoduleField.CENTER_U[i]
            val v = NoduleField.CENTER_V[i]
            assertMonotone(u, v, 0.002f, 0f)
            assertMonotone(u, v, -0.002f, 0f)
            assertMonotone(u, v, 0f, 0.002f)
            assertMonotone(u, v, 0f, -0.002f)
        }
    }

    private fun assertMonotone(u: Float, v: Float, du: Float, dv: Float) {
        var previous = NoduleField.hardnessAt(u, v)
        var step = 1
        while (step <= 20) {
            val hardness = NoduleField.hardnessAt(u + du * step, v + dv * step)
            assertTrue(
                "从 ($u, $v) 沿 ($du, $dv) 第 $step 步硬度回升：$previous → $hardness",
                hardness <= previous + 1e-7f,
            )
            previous = hardness
            step++
        }
    }

    /** `du` 的环形最短距离（`[−0.5, 0.5)`），与 [NoduleField] 内部同一个折法。 */
    private fun wrapDelta(delta: Float): Float = CarrotGeometry.wrapU(delta + 0.5f) - 0.5f

    /** 四个中心的裸坐标（诊断用，失败时打印出来便于和 design D2 的表对照）。 */
    @Test
    fun centersMatchDesignTable() {
        val expectedU = floatArrayOf(0.093750f, 0.385417f, 0.625000f, 0.854167f)
        val expectedV = floatArrayOf(0.294375f, 0.519583f, 0.216042f, 0.695833f)
        for (i in 0 until PeelTuning.NODULE_COUNT) {
            assertEquals("结节 $i 的 u", expectedU[i], NoduleField.CENTER_U[i], 1e-5f)
            assertEquals("结节 $i 的 vTex", expectedV[i], NoduleField.CENTER_V[i], 1e-5f)
        }
    }
}
