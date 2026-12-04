package com.carrot.peeler.peel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * `PeelMask` 的单测（design D4.2 / D4.3 / 任务 4.1）。
 *
 * 三条被锁死的语义各一条用例：u 方向环形连续（`maskHasNoSeamAtUWrap`）、
 * 脏矩形不漏更新（`dirtyRectCoversModifiedTexels`）、侧面带才是覆盖率分母
 * （`capBandIsExcludedFromCoverage`）。
 */
class PeelMaskTest {

    @Test
    fun maskHasNoSeamAtUWrap() {
        // 在 u = 0.001 落笔：跨接缝的半个笔刷必须同时落在 col = 0 与 col = MASK_U - 1
        val seam = PeelMask()
        seam.stamp(0.001f, 0.5f)
        val row = (0.5f * PeelMask.MASK_V).toInt()
        assertTrue("接缝左侧（col = MASK_U-1）没有被标记", seam.valueAt(PeelMask.MASK_U - 1, row) > 0f)
        assertTrue("接缝右侧（col = 0）没有被标记", seam.valueAt(0, row) > 0f)

        // 落章面积：跨接缝的笔刷必须与完全落在带内的笔刷一样大（±5% 的离散化余量）
        val center = PeelMask()
        center.stamp(0.5f, 0.5f)
        val seamArea = countMarked(seam)
        val centerArea = countMarked(center)
        assertTrue("落章面积统计异常：sev=$seamArea center=$centerArea", centerArea > 1000)
        assertTrue(
            "跨接缝的笔刷只覆盖了 $seamArea / $centerArea 个 texel（< 95%），说明 du 没取环形最短距离",
            seamArea.toFloat() / centerArea >= 0.95f,
        )
    }

    @Test
    fun dirtyRectCoversModifiedTexels() {
        val mask = PeelMask()
        mask.stamp(0.0f, 0.5f)
        mask.stamp(0.37f, 0.12f)
        mask.stamp(0.999f, 0.88f)
        mask.stamp(0.75f, 0.5f)

        val rect = mask.consumeDirtyRect()
        assertTrue("落笔后必须有脏矩形", rect != null)
        val left = rect!![0]
        val top = rect[1]
        val right = rect[2]
        val bottom = rect[3]

        var marked = 0
        var row = 0
        while (row < PeelMask.MASK_V) {
            var col = 0
            while (col < PeelMask.MASK_U) {
                if (mask.valueAt(col, row) > 0f) {
                    marked++
                    assertTrue(
                        "texel ($col, $row) 被改了但落在脏矩形 [$left,$top,$right,$bottom] 外",
                        col in left..right && row in top..bottom,
                    )
                }
                col++
            }
            row++
        }
        assertTrue("一个 texel 都没被改，用例本身失效", marked > 0)
        assertNull("脏矩形消费后必须清空", mask.dirtyRect())
        assertFalse(mask.hasDirty)
    }

    @Test
    fun stampIsClampedTo1() {
        val mask = PeelMask()
        repeat(40) { mask.stamp(0.3f, 0.4f) }
        var highest = 0f
        for (value in mask.value) {
            assertTrue("掩码越上界：$value", value <= 1f)
            assertTrue("掩码不能为负：$value", value >= 0f)
            if (value > highest) highest = value
        }
        assertEquals("重复落章的中心 texel 应已饱和", 1f, highest, 0f)
        assertEquals(
            "中心 texel 应恰好饱和",
            1f,
            mask.valueAt((0.3f * PeelMask.MASK_U).toInt(), (0.4f * PeelMask.MASK_V).toInt()),
            0f,
        )
    }

    @Test
    fun clearResetsCountAndDirty() {
        val mask = PeelMask()
        mask.stamp(0.2f, 0.5f)
        assertTrue(mask.peeledTexelCount > 0)
        assertTrue(mask.coverage > 0f)
        assertTrue(mask.hasDirty)

        mask.clear()
        assertEquals(0, mask.peeledTexelCount)
        assertEquals(0f, mask.coverage, 0f)
        // 语义已变（本变更 1.1）：清空后**保留**一个覆盖整张的脏区，不再返回 null。
        // 断言「清空后无脏区」等于断言 GPU 永远收不到这次清零 —— 正是「换根后带旧削痕」的病根。
        assertTrue("清空后必须留下整张脏区（否则 GPU 上残留上一根的削痕）", mask.hasDirty)
        for (value in mask.value) {
            assertEquals(0f, value, 0f)
        }
    }

    @Test
    fun clearMarksWholeMaskDirty() {
        // 1.1：清空不是「无脏区」，而是「整张脏」——让下一帧把 512×384 全量重传一次
        val mask = PeelMask()
        mask.stamp(0.2f, 0.5f)
        mask.stamp(0.8f, 0.1f)
        mask.consumeDirtyRect() // 模拟渲染端已经把这一帧的增量上传走
        assertFalse(mask.hasDirty)

        mask.clear()
        assertTrue("clear() 之后必须能上传（hasDirty == true）", mask.hasDirty)
        val rect = mask.dirtyRect()
        assertEquals(
            "清空后的脏矩形必须是整张掩码",
            listOf(0, 0, PeelMask.MASK_U - 1, PeelMask.MASK_V - 1),
            rect?.toList(),
        )
        // 整张脏区只消费一次，消费后回到「无脏区」
        assertEquals(listOf(0, 0, PeelMask.MASK_U - 1, PeelMask.MASK_V - 1), mask.consumeDirtyRect()?.toList())
        assertNull(mask.dirtyRect())
    }

    @Test
    fun capBandIsExcludedFromCoverage() {
        // 带边界必须自洽：带内行中心落在 [CAP_UV_SPAN, 1 − CAP_UV_SPAN]，带外行落在外面
        val capSpan = CarrotGeometry.CAP_UV_SPAN
        assertEquals(PeelMask.BAND_TEXEL_COUNT, PeelMask.CAP_BAND_ROW_COUNT * PeelMask.MASK_U)
        assertEquals(360, PeelMask.CAP_BAND_ROW_COUNT)
        assertTrue(
            "带首行的行中心落在带外",
            (PeelMask.CAP_BAND_ROW_FROM + 0.5f) / PeelMask.MASK_V >= capSpan,
        )
        assertTrue(
            "带首行的上一行的行中心落在带内",
            (PeelMask.CAP_BAND_ROW_FROM - 0.5f) / PeelMask.MASK_V < capSpan,
        )
        assertTrue(
            "带尾行的行中心落在带外",
            (PeelMask.CAP_BAND_ROW_TO + 0.5f) / PeelMask.MASK_V <= 1f - capSpan,
        )
        assertTrue(
            "带尾行的下一行的行中心落在带内",
            (PeelMask.CAP_BAND_ROW_TO + 1.5f) / PeelMask.MASK_V > 1f - capSpan,
        )

        val mask = PeelMask()
        // 只填 v < CAP_UV_SPAN 的行（顶端圆头所在的几行）
        var row = 0
        while (row < PeelMask.CAP_BAND_ROW_FROM) {
            var col = 0
            while (col < PeelMask.MASK_U) {
                mask.accumulate(col, row, 1f)
                col++
            }
            row++
        }
        assertEquals("圆头区域确实被填满了", 1f, mask.valueAt(0, 0), 0f)
        assertEquals("圆头不计入覆盖率分子", 0, mask.peeledTexelCount)
        assertEquals("圆头不计入覆盖率", 0f, mask.coverage, 0f)

        // 带内填满一行就该有非零覆盖率，且分母是侧面带 texel 数
        row = PeelMask.CAP_BAND_ROW_FROM
        var col = 0
        while (col < PeelMask.MASK_U) {
            mask.accumulate(col, row, 1f)
            col++
        }
        assertEquals(PeelMask.MASK_U, mask.peeledTexelCount)
        assertEquals(
            PeelMask.MASK_U.toFloat() / PeelMask.BAND_TEXEL_COUNT,
            mask.coverage,
            1e-7f,
        )
    }

    /** 统计值 > 0 的 texel 数（笔刷覆盖面积）。 */
    private fun countMarked(mask: PeelMask): Int {
        var count = 0
        for (value in mask.value) {
            if (value > 0f) count++
        }
        return count
    }

    // ------------------------------------ 笔刷边缘容错与逐 texel 硬度（refine-peel-feel 1.5）

    /** 让笔刷中心**恰好落在一个 texel 中心**上的落笔坐标（`d = 0` 可精确构造）。 */
    private fun texelCenterU(col: Int): Float = (col + 0.5f) / PeelMask.MASK_U

    /** 让笔刷中心恰好落在第 [row] 行行心上的纹理 v。 */
    private fun texelCenterV(row: Int): Float = (row + 0.5f) / PeelMask.MASK_V

    /**
     * ① `d = 0` 处单次累加**与旧实现逐位相同**。
     *
     * 两段断言：
     * 1. 把硬度覆盖成 0（`peelGain = 1`）时，`d = 0` 的增量恰好是 `BRUSH_STRENGTH`（0.55）
     *    —— 证明指数从 1.5 改成 1.2 **没有碰中心**；
     * 2. 正常路径下 `d = 0` 的增量是 `BRUSH_STRENGTH × peelGain(基线硬度)`，
     *    即阻力乘子只作用在「硬处削得少」，不是把整笔等比缩小（design D4）。
     */
    @Test
    fun brushCenterStrengthIsUnchanged() {
        val u = texelCenterU(256)
        val v = texelCenterV(192)
        val col = 256
        val row = 192

        try {
            NoduleField.hardnessOverrideForTest = 0f
            val plain = PeelMask()
            plain.stamp(u, v)
            assertEquals(
                "d=0 处单次累加必须仍是 BRUSH_STRENGTH（指数改动不许碰中心）",
                PeelTuning.BRUSH_STRENGTH,
                plain.valueAt(col, row),
                0f,
            )
        } finally {
            NoduleField.hardnessOverrideForTest = -1f
        }

        val baseline = PeelMask()
        baseline.stamp(u, v)
        assertEquals(
            "正常路径的 d=0 增量 = BRUSH_STRENGTH × peelGain(基线硬度)",
            PeelTuning.BRUSH_STRENGTH * PeelFeel.peelGain(PeelTuning.NODULE_HARDNESS_BASE),
            baseline.valueAt(col, row),
            1e-6f,
        )
    }

    /**
     * ② 外缘：`d ≈ 0.9` 处单次 ≥0.030，**擦 12 次跨过 0.35、擦 6 次仍不到**。
     *
     * `d` 由 texel 偏移**算出来**（不写死），断言里同时核对实测增量等于
     * `(1−d)^BRUSH_FALLOFF_EXPONENT × BRUSH_STRENGTH × gain`，这样指数一旦被改回去立刻翻红。
     */
    @Test
    fun brushEdgeIsForgivingButNotInstant() {
        val centerCol = 256
        val row = 192
        val radiusU = PeelMask.MASK_U * PeelTuning.BRUSH_RADIUS_THETA_DEG / 360f
        val radiusV = PeelTuning.BRUSH_RADIUS_V_RATIO * PeelMask.MASK_V
        // 在 (列偏移, 行偏移) 上找**最接近 d = 0.9** 的那个 texel（texel 中心是半整数，
        // 单一方向的偏移只能取到 0.879 / 0.914，必须二维凑才落在 0.9 附近）
        var bestCol = centerCol
        var bestRow = row
        var bestD = 0f
        var bestErr = Float.MAX_VALUE
        var dc = 20
        while (dc <= 32) {
            var dr = -10
            while (dr <= 10) {
                val du = dc / radiusU
                val dv = dr / radiusV
                val d = sqrt(du * du + dv * dv)
                val err = abs(d - 0.9f)
                if (err < bestErr) {
                    bestErr = err
                    bestD = d
                    bestCol = centerCol + dc
                    bestRow = row + dr
                }
                dr++
            }
            dc++
        }
        val d = bestD
        assertTrue("构造出的归一化距离 d=$d 与 0.9 差 ${abs(d - 0.9f)}（用例本身要贴近 0.9）", abs(d - 0.9f) <= 0.01f)

        val u = texelCenterU(centerCol)
        val v = texelCenterV(row)
        val gain = PeelFeel.peelGain(NoduleField.hardnessAt(texelCenterU(bestCol), texelCenterV(bestRow)))

        val single = PeelMask()
        single.stamp(u, v)
        val once = single.valueAt(bestCol, bestRow)
        val expected = (1f - d).pow(PeelTuning.BRUSH_FALLOFF_EXPONENT) * PeelTuning.BRUSH_STRENGTH * gain
        assertEquals("d=$d 处单次累加与「(1−d)^${PeelTuning.BRUSH_FALLOFF_EXPONENT} × 0.55 × gain」不符", expected, once, 1e-6f)
        assertTrue("d=$d 处单次累加 $once < 0.030（外缘没变缓）", once >= 0.030f)

        val six = PeelMask()
        repeat(6) { six.stamp(u, v) }
        assertTrue(
            "擦 6 次就到了 ${six.valueAt(bestCol, bestRow)}（≥ ${PeelTuning.CELL_PEELED_THRESHOLD}）：一碰就掉一大块",
            six.valueAt(bestCol, bestRow) < PeelTuning.CELL_PEELED_THRESHOLD,
        )

        // 计数门槛从 0.35 提到 0.50（与渲染的「满果肉」对齐）后，擦边需要更多次才计入已削：
        // 单次 ≈0.0345，12 次只有 0.414，要 16 次才过 0.50。
        val many = PeelMask()
        repeat(16) { many.stamp(u, v) }
        assertTrue(
            "擦 16 次只有 ${many.valueAt(bestCol, bestRow)}（< ${PeelTuning.CELL_PEELED_THRESHOLD}）：擦边还是不掉",
            many.valueAt(bestCol, bestRow) >= PeelTuning.CELL_PEELED_THRESHOLD,
        )
        assertTrue("外缘 texel 必须被计入已削", many.peeledTexelCount > 0)
    }

    /**
     * ③ 结节中心单次累加 ≤ 光滑处的 0.80×，且两者笔刷覆盖的 texel 数**完全相同**。
     *
     * 覆盖数相同是「阻力 = 同距离削得少，不是笔刷变小」的判据（spec 场景「结节处削得更慢」）。
     */
    @Test
    fun noduleCenterPeelsSlowerButCoversSameArea() {
        val centerCol = 256
        val row = 192
        val smooth = PeelMask()
        smooth.stamp(texelCenterU(centerCol), texelCenterV(row))

        // 找一个 texel 恰好落在结节中心（列、行都对齐到 texel 中心）
        var noduleCol = -1
        var noduleRow = -1
        var bestHardness = 0f
        var col = 0
        while (col < PeelMask.MASK_U) {
            val hardness = NoduleField.hardnessAt(texelCenterU(col), texelCenterV(row))
            if (hardness > bestHardness) {
                bestHardness = hardness
                noduleCol = col
            }
            col++
        }
        assertTrue("第 $row 行上没有结节（用例本身失效）", noduleCol >= 0 && bestHardness > 0.15f)

        // 垂直方向上再挑最硬的那一行（结节是椭圆，行方向也有核）
        var hardRow = row
        bestHardness = 0f
        var r = 0
        while (r < PeelMask.MASK_V) {
            val hardness = NoduleField.hardnessAt(texelCenterU(noduleCol), texelCenterV(r))
            if (hardness > bestHardness) {
                bestHardness = hardness
                hardRow = r
            }
            r++
        }
        noduleRow = hardRow
        assertTrue("结节中心的硬度只有 $bestHardness（应当 ≥0.85）", bestHardness >= 0.85f)

        val nodule = PeelMask()
        nodule.stamp(texelCenterU(noduleCol), texelCenterV(noduleRow))

        val smoothCenter = smooth.valueAt(centerCol, row)
        val noduleCenter = nodule.valueAt(noduleCol, noduleRow)
        assertTrue(
            "结节中心单次累加 $noduleCenter 超过光滑处 $smoothCenter 的 0.80×",
            noduleCenter <= 0.80f * smoothCenter,
        )
        assertEquals(
            "阻力只能表现为「削得少」，笔刷覆盖的 texel 数必须相同",
            countMarked(smooth),
            countMarked(nodule),
        )
    }

    /** 覆盖率口径一字不改：阈值仍是 0.35，侧面带分母仍是 360 × 512（既有用例之外的独立读数）。 */
    @Test
    fun coverageThresholdsAreUntouched() {
        assertEquals(0.50f, PeelTuning.CELL_PEELED_THRESHOLD, 0f)
        // 0.96 → 1.0（用户口径：必须削到 100% 才能换根，不许留一条橘皮带就判完成）。
        // 这条用例的本意是防偷改阈值凑绿，不是阈值永远不许按产品要求调整——本次是产品行为修正。
        // 1.0 的可达性由 `PeelReachabilityTest` 三条协议实测兜住（含「理想稠密协议 1 遍就满」）。
        assertEquals(1.0f, PeelTuning.COVERAGE_COMPLETE, 0f)
        assertEquals(20f, PeelTuning.BRUSH_RADIUS_THETA_DEG, 0f)
        assertEquals(0.114f, PeelTuning.BRUSH_RADIUS_V_RATIO, 0f)
        assertEquals(0.55f, PeelTuning.BRUSH_STRENGTH, 0f)
        assertEquals(6f, PeelTuning.STROKE_STEP_DP, 0f)
        assertEquals(360 * 512, PeelMask.BAND_TEXEL_COUNT)
    }
}
