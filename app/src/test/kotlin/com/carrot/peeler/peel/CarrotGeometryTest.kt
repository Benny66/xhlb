package com.carrot.peeler.peel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `CarrotGeometry` 的形体解析式单测（design D2 / D11.2）。
 *
 * 纯 JVM：该文件能跑绿本身即证明形体几何不依赖 Android 运行时。
 * 所有断言引用 [PeelTuning] 常量，不写死魔数（D9）。
 *
 * **本文件是「形体口径」的锁**：`profileHasNoFlatSection` 与 `profileIsConcave` 一起把
 * 「连续收窄」写死，防止有人把 2D 时代被证伪的「中段等宽 60%」调回去（D2.2）。
 */
class CarrotGeometryTest {

    /** `CarrotGeometry` 已是 `object`（组 9），这里保留一个同名的局部别名，断言写法一字不改。 */
    private val geometry = CarrotGeometry
    private val tolerance = 1e-4f

    // ------------------------------------------------------- D11.2：一字不改

    @Test
    fun profileHitsShoulderAndTip() {
        assertEquals(PeelTuning.SHOULDER_PROFILE, geometry.profile(0f), tolerance)
        assertEquals(1f, geometry.profile(PeelTuning.SHOULDER_V), tolerance)
        assertEquals(PeelTuning.MIN_PROFILE, geometry.profile(1f), tolerance)
    }

    @Test
    fun profileIsMonotonicNonIncreasingBelowShoulder() {
        var previous = geometry.profile(PeelTuning.SHOULDER_V)
        var v = PeelTuning.SHOULDER_V
        // 采样步长取 3D 网格的行高（96 行，比 2D 时代的 56 行更密 → 断言更严而不是更松）
        val step = 1f / CarrotMeshBuilder.RINGS
        while (v <= 1f) {
            val current = geometry.profile(v)
            assertTrue("profile 在 v=$v 处回升（$previous -> $current）", current <= previous + tolerance)
            previous = current
            v += step
        }
        assertTrue(previous > PeelTuning.MIN_PROFILE - tolerance)
    }

    @Test
    fun halfWidthIsAlwaysPositive() {
        var v = 0f
        while (v <= 1f) {
            assertTrue("v=$v 处半径非正", geometry.halfWidthAt(v) > 0f)
            v += 0.01f
        }
    }

    // ------------------------------------------------- D11.2：新增的形体断言

    /**
     * D2.3 的 9 点半径表，容差 ±0.03（写进 spec 第 5 条）。
     *
     * 采样位置随 [PeelTuning.SHOULDER_V] 同步平移：`v = 0.16 + k/8 × 0.84`。
     * **换曲线必须同时换表**。本轮九个值**全换**：`MIN_PROFILE` 0.28 → 0.32 让
     * `(1 − m)` 从 0.72 缩到 0.68，整条锥段按 `r = 1 − (1−m)·f(t)` 上抬 0.000–0.040，
     * 相对上一轮最大偏 0.040（`v = 1.000`）。**这不是重新测量的实测数据**（spec 第 4 条的注）。
     */
    @Test
    fun profileNinePointTable() {
        val table = floatArrayOf(
            0.1600f, 1.0000f,
            0.2650f, 0.9829f,
            0.3700f, 0.9422f,
            0.4750f, 0.8817f,
            0.5800f, 0.8031f,
            0.6850f, 0.7071f,
            0.7900f, 0.5943f,
            0.8950f, 0.4652f,
            1.0000f, 0.3200f,
        )
        val tableTolerance = 0.03f
        var i = 0
        while (i < table.size) {
            val v = table[i]
            val expected = table[i + 1]
            assertEquals("v=$v 处的半径", expected, CarrotGeometry.profile(v), tableTolerance)
            i += 2
        }
    }

    /**
     * 凹性（D2.2 第 2 条）：半径的二阶数值差分在 `(SHOULDER_V, 1)` 上处处 < 0。
     *
     * 这条直接排除「直线锥」（二阶差分为 0）与「先平后弯」（先 0 后负）。
     * 本口径实测最小（最接近 0 的一端）在 `v = 0.99`：**−1.4458**（上一轮 −1.531）。
     * 变小与「末端变钝」是同一个改动的两面：`(1 − MIN_PROFILE)` 从 0.72 缩到 0.68。
     */
    @Test
    fun profileIsConcave() {
        val h = 0.01f
        var v = PeelTuning.SHOULDER_V + h
        while (v <= 1f - h + tolerance) {
            val second = (
                CarrotGeometry.profile(v + h) -
                    2f * CarrotGeometry.profile(v) +
                    CarrotGeometry.profile(v - h)
                ) / (h * h)
            assertTrue("v=$v 处二阶差分 $second >= 0，轮廓不是凹的", second < 0f)
            v += h
        }
    }

    /**
     * 无平台（D2.2 第 1 条）：自 `v = 0.30` 起，任意跨 0.10 的区间内半径**相对下降 ≥4%**。
     *
     * 这是 `profileHasFlatMiddleSection` 的**反向断言**（D11.2）。被证伪的正是「中段等宽」那套口径，
     * 因此这条断言**不得**被放宽成「大致递减」——放宽它就等于把需求改回去。
     *
     * **本变更最薄的一条余量**：实测最小值 **4.6145% @ v = 0.30**（上一轮 4.894%）。
     * 方向与直觉相反——`MIN_PROFILE` 0.28 → 0.32 让 `(1−m)` 变小 → 每段绝对差变小。
     * **若实测 <4%，修实现、不许改阈值，也不许把 `MIN_PROFILE` 降回 0.28。**
     */
    @Test
    fun profileHasNoFlatSection() {
        val window = 0.10f
        val minRelativeDrop = 0.04f
        var i = 300
        val lastIndex = 900
        while (i <= lastIndex) {
            val v = i / 1000f
            val head = CarrotGeometry.profile(v)
            val tail = CarrotGeometry.profile(v + window)
            val relativeDrop = (head - tail) / head
            assertTrue(
                "v=$v 起的 [v, v+0.10] 区间内半径只下降 $relativeDrop（＜$minRelativeDrop），出现平台段",
                relativeDrop >= minRelativeDrop,
            )
            i++
        }
    }

    /** 自最粗点起**严格**递减（不是「大致递减」）。起点由 2D 时代的锥度起点改为 `SHOULDER_V`。 */
    @Test
    fun profileStrictlyDecreasingFromShoulder() {
        val step = 1f / 1000f
        var i = 1
        while (i <= 1000) {
            val v = PeelTuning.SHOULDER_V + i * step
            if (v > 1f) break
            val current = geometry.profile(v)
            val previous = geometry.profile(v - step)
            assertTrue("v=$v 处未严格递减（$previous -> $current）", current < previous)
            i++
        }
        assertEquals(PeelTuning.MIN_PROFILE, geometry.profile(1f), tolerance)
    }

    /** C 形弯曲：两端回正、中段偏到最左（改为世界坐标 [CarrotGeometry.bendOffset]）。 */
    @Test
    fun bendIsZeroAtBothEndsAndMaxInMiddle() {
        assertEquals(0f, CarrotGeometry.bendOffset(0f), 1e-5f)
        assertEquals(0f, CarrotGeometry.bendOffset(1f), 1e-5f)
        assertTrue("中段应向左歪斜", CarrotGeometry.bendOffset(0.5f) < 0f)
        assertEquals(
            -PeelTuning.BEND_RATIO,
            CarrotGeometry.bendOffset(0.5f),
            1e-4f,
        )
    }

    // ------------------------------------------- 形体的两处恒等式（新增）

    /** `θ = 0` 的表面点必须落在中心线上（取代已删除的 `xAtZeroThetaEqualsCenterline`）。 */
    @Test
    fun surfacePointAtZeroThetaSitsOnAxis() {
        val samples = floatArrayOf(0f, 0.1f, 0.5f, 0.9f, 1f)
        for (v in samples) {
            val point = CarrotGeometry.surfacePoint(v, 0f)
            assertEquals("v=$v", CarrotGeometry.bendOffset(v) + CarrotGeometry.halfWidthAt(v), point.x, 1e-4f)
            assertEquals("v=$v", 0f, point.z, 1e-4f)
            assertEquals("v=$v", CarrotGeometry.axisY(v), point.y, 1e-4f)
        }
    }

    /** 柱身 uv：`v` 落在 `[CAP_UV_SPAN, 1 − CAP_UV_SPAN]`，`u` 随角度绕一圈回到起点。 */
    @Test
    fun uvSpansCapBandsAndWrapsAt360() {
        assertEquals(CarrotGeometry.CAP_UV_SPAN, CarrotGeometry.uvAt(0f, 0f)[1], 1e-5f)
        assertEquals(1f - CarrotGeometry.CAP_UV_SPAN, CarrotGeometry.uvAt(1f, 0f)[1], 1e-5f)
        assertEquals(0f, CarrotGeometry.uvAt(0.5f, 0f)[0], 1e-5f)
        assertEquals(0f, CarrotGeometry.uvAt(0.5f, 360f)[0], 1e-5f)
        assertEquals(0.25f, CarrotGeometry.uvAt(0.5f, 90f)[0], 1e-5f)
    }

    // --------------------------------------- 顶端「切面 + 矮帽 + 缓肩」的两把锁（本轮新增）

    /**
     * **屏幕最粗点必须落在距轮廓最高点 15%–28% 的高度内**（spec 第 1 条，预期 **19.5%**）。
     *
     * 屏幕深度 = `(帽高 + 蒂盘露出 + SHOULDER_V × 柱身全长) / 轮廓全长`，分母是**轮廓全长**
     * （上伸 + 下伸），不是柱身长——自帽顶量会让读数随「蒂盘露多高」漂移。
     * 上一轮是 22.8%（帽高 0.45 太大），本轮 19.5%。
     *
     * 同时锁住**切面半径 `a ∈ [0.76, 0.84] × 最粗处半径**（spec 第 8 条第一项）——这是
     * 「锥尖」的直接病因：上一轮 0.55 时 6% 高度处只有半个宽。把切面推到 0.86 会当场翻红。
     */
    @Test
    fun profileWidestPointIsInRange() {
        val capHeight = CarrotGeometry.topCapHeight
        val stemProtrusion = CarrotMeshBuilder.STEM_PROTRUSION
        val fullLength = CarrotGeometry.halfExtentY + CarrotGeometry.bottomExtent
        assertTrue("轮廓全长应为正", fullLength > 0f)
        val widestDepth = (
            capHeight + stemProtrusion + PeelTuning.SHOULDER_V * CarrotGeometry.length
            ) / fullLength
        assertEquals("屏幕最粗点深度的模型预期", 0.195f, widestDepth, 0.005f)
        assertTrue(
            "屏幕最粗点深度 $widestDepth 不在 [0.15, 0.28]（>0.28 读作纺锤 / 气球肩）",
            widestDepth in 0.15f..0.28f,
        )

        val cutFaceRadius = geometry.profile(0f) / CarrotGeometry.MAX_RADIUS
        assertTrue(
            "切面半径 $cutFaceRadius × 最粗处半径不在 [0.76, 0.84]（<0.76 = 锥尖，>0.84 = 平顶大圆盘）",
            cutFaceRadius >= 0.76f && cutFaceRadius <= 0.84f,
        )
        assertEquals("切面半径就是 v=0 处的 profile", PeelTuning.SHOULDER_PROFILE, geometry.profile(0f), tolerance)
        // 帽高与切面半径的比率（spec 第 8 条第三项：b/a ∈ [0.22, 0.29]）——「矮帽」的另一半
        val capRatio = capHeight / geometry.profile(0f)
        assertTrue(
            "帽高/切面半径 b/a=$capRatio 不在 [0.22, 0.29]（≥0.40 就是气球肩 / 球）",
            capRatio >= 0.22f && capRatio <= 0.29f,
        )
    }

    /**
     * **四个派生量必须随形体常量一起走**（design D2.7，容差 ±0.005）。
     *
     * 这四个量是 `[PeelTuning]` 形体常量的**函数**：相机取景（`frameHalf` / `lookAtY`）与纵向
     * 明暗归一化（`halfExtentY`）都从它们派生。上一轮 3.39 / 3.09 / 3.24 / +0.150，
     * 本轮帽高砍 0.25 + 钝口涨 0.04 + 柱身补 0.07 → **3.21 / 3.20 / 3.205 / +0.005**。
     *
     * 最后一条比率是本轮「整根占屏 70%」的**机械前提**：上下伸之和正好等于两倍取景半高，
     * 于是 `(上伸 + 下伸) / (2·frameHalf) = 1.0` 恒成立，占屏高不会因取景而缩水。
     */
    @Test
    fun derivedExtentsFollowShapeConstants() {
        assertEquals("上伸半高", 3.21f, CarrotGeometry.halfExtentY, 0.005f)
        assertEquals("下伸半高", 3.20f, CarrotGeometry.bottomExtent, 0.005f)
        assertEquals("取景半高", 3.205f, CarrotGeometry.frameHalf, 0.005f)
        assertEquals("取景注视点", 0.005f, CarrotGeometry.lookAtY, 0.005f)

        val fill = (CarrotGeometry.halfExtentY + CarrotGeometry.bottomExtent) /
            (2f * CarrotGeometry.frameHalf)
        assertEquals("(上伸 + 下伸) / (2·frameHalf)（整根占屏 70% 的机械前提）", 1f, fill, 1e-4f)
    }
}
