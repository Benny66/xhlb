package com.carrot.peeler.peel

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * UV 空间削除掩码 —— **削除的唯一真源**（design D4.2）。
 *
 * 坐标系与网格 / 贴图**完全相同**（D3.3）：`u = θ/360` 绕一圈、`v` 沿长度，
 * `v = 0` 在顶端极点、`v = 1` 在末端极点，柱身占 `[CAP_UV_SPAN, 1 − CAP_UV_SPAN]`。
 * 三者共用同一套 uv → 着色器里没有任何 repeat / 反向换算。
 *
 * 三条不可动摇的语义：
 * 1. **u 方向循环**：落笔时 `du` 取环形最短距离（折到 `[−MASK_U/2, MASK_U/2)`）。否则在
 *    `u ≈ 0` 落笔会漏掉 `u ≈ 1` 的半个笔刷，留一条永远削不到的竖缝，覆盖率卡在 0.9 附近
 *    （design D4.2；用例 `maskHasNoSeamAtUWrap`）。
 * 2. **增量维护侧面带已削计数**：只有 `v ∈ [CAP_UV_SPAN, 1 − CAP_UV_SPAN]` 的行参与覆盖率
 *    （D4.3），两端圆头被削但**不涨**覆盖率。计数在写 texel 时同步维护，覆盖率是 O(1) 读取。
 * 3. **脏矩形**：写时扩张、消费后清空；**换根清空后是整张**（[clear]）——否则 GPU 上会残留
 *    上一根的削痕（见 [clear] 的注释；design D4.2；用例 `dirtyRectCoversModifiedTexels` /
 *    `clearMarksWholeMaskDirty`）。
 *
 * 纯 Kotlin：本文件禁止 import 任何 `android.*`。
 */
class PeelMask {

    /** 掩码值，`[0f, 1f]`，索引 `row * MASK_U + col`。行随 `v` 增大（v = 0 是第 0 行）。 */
    val value: FloatArray = FloatArray(MASK_U * MASK_V)

    private var peeledBandTexelCount: Int = 0

    /**
     * 按 u（绕圆周）切成 [SECTOR_COUNT] 个扇区，各自统计已削 texel。
     *
     * **为什么要扇区**：总覆盖率是「全周平均」。玩家只削正面时，背面整块没动，
     * 平均下来仍可能到 96% —— 于是「显示 100% 时转头一看背面全是皮」（用户实测反馈）。
     * 扇区判定要求**每一面都削过**，堵住这个洞。
     */
    private val sectorPeeled = IntArray(SECTOR_COUNT)

    /** 每个扇区在侧面带内的 texel 总数（列数不等，所以要逐列累加而不是均分）。 */
    private val sectorTotal = IntArray(SECTOR_COUNT).also { total ->
        var bandRows = 0
        var row = CAP_BAND_ROW_FROM
        while (row <= CAP_BAND_ROW_TO) {
            bandRows++
            row++
        }
        for (col in 0 until MASK_U) total[sectorOf(col)] += bandRows
    }

    /** 最脏那一面的削净率（0..1）。完成判定要求它 ≥ [PeelTuning.SECTOR_MIN_COVERAGE]。 */
    fun worstSectorCoverage(): Float {
        var worst = 1f
        var i = 0
        while (i < SECTOR_COUNT) {
            if (sectorTotal[i] > 0) {
                val c = sectorPeeled[i].toFloat() / sectorTotal[i]
                if (c < worst) worst = c
            }
            i++
        }
        return worst
    }

    // 脏矩形（texel 坐标，含边界）；`dirtyRight < dirtyLeft` 表示没有脏区
    private var dirtyLeft: Int = MASK_U
    private var dirtyTop: Int = MASK_V
    private var dirtyRight: Int = -1
    private var dirtyBottom: Int = -1

    /** 侧面带内已达到 [PeelTuning.CELL_PEELED_THRESHOLD] 的 texel 数（= 覆盖率分子）。 */
    val peeledTexelCount: Int get() = peeledBandTexelCount

    /** 覆盖率 = 侧面带已削 texel / 带内 texel 总数（D4.3）。两端圆头不计。 */
    val coverage: Float get() = peeledBandTexelCount.toFloat() / BAND_TEXEL_COUNT

    /** 是否有待上传的脏区。 */
    val hasDirty: Boolean get() = dirtyRight >= dirtyLeft

    // ------------------------------------------------------------------ 落笔

    /**
     * 在 `(uCenter, vCenter)` 处落一个椭圆笔刷（`u`、`v` 都是归一化 uv，与贴图同一套）。
     *
     * 笔刷半径在 texel 空间里代入：`u` 半径 = `MASK_U × BRUSH_RADIUS_THETA_DEG / 360`、
     * `v` 半径 = `BRUSH_RADIUS_V_RATIO × MASK_V`。落章强度
     * `(1 − d)^BRUSH_FALLOFF_EXPONENT × BRUSH_STRENGTH × peelGain(h)`，累加后钳到 `[0, 1]`。
     *
     * 两处手感改动（refine-peel-feel 批 1）：
     *
     * 1. **衰减指数 1.5 → 1.2**（`BRUSH_FALLOFF_EXPONENT`，design D8）：`d = 0` 处仍是 1.0
     *    （中心不变），`d = 0.9` 处从 0.0316 涨到 0.0631 —— 外缘翻倍，「擦 12 次过阈值、
     *    擦 6 次不过」。`CELL_PEELED_THRESHOLD` 一个字没改，改的只是掩码增长速度。
     * 2. **逐 texel 采样硬度**（design D3）：`h = NoduleField.hardnessAt(uTexel, vTexel)`，
     *    增益 `1 − 0.30·h`。**按笔刷中心取一个 h 是不允许的**——笔刷横跨 40°，
     *    而结节直径只有 21.6°，按中心取会出现「笔刷一半压在结节上、整笔都按结节算」。
     */
    fun stamp(uCenter: Float, vCenter: Float) {
        if (!uCenter.isFinite() || !vCenter.isFinite()) return
        val radiusU = MASK_U * PeelTuning.BRUSH_RADIUS_THETA_DEG / 360f
        val radiusV = PeelTuning.BRUSH_RADIUS_V_RATIO * MASK_V
        if (!(radiusU > 0f) || !(radiusV > 0f)) return

        val uTexel = CarrotGeometry.wrapU(uCenter) * MASK_U
        val vTexel = vCenter.coerceIn(0f, 1f) * MASK_V

        val rowFrom = max(0, floor(vTexel - radiusV).toInt())
        val rowTo = min(MASK_V - 1, ceil(vTexel + radiusV).toInt())
        // u 方向不钳制区间上下界，越界列在 [wrapCol] 里折回（这是环形连续的全部实现）
        val colFrom = floor(uTexel - radiusU).toInt()
        val colTo = ceil(uTexel + radiusU).toInt()

        var row = rowFrom
        while (row <= rowTo) {
            val dv = ((row + 0.5f) - vTexel) / radiusV
            val dv2 = dv * dv
            if (dv2 < 1f) {
                // 该行的纹理 v（行心）——与 `NoduleField` / `CarrotMeshBuilder.Ring.vTex` 同一套
                val vTexRow = (row + 0.5f) / MASK_V
                var col = colFrom
                while (col <= colTo) {
                    val du = wrapTexelDelta((col + 0.5f) - uTexel) / radiusU
                    val d2 = du * du + dv2
                    if (d2 < 1f) {
                        val wrappedCol = wrapCol(col)
                        // 逐 texel 的硬度（design D3）：与几何凸起同一份结节数据
                        val uTexel = CarrotGeometry.wrapU((wrappedCol + 0.5f) / MASK_U)
                        val gain = PeelFeel.peelGain(NoduleField.hardnessAt(uTexel, vTexRow))
                        accumulate(
                            wrappedCol,
                            row,
                            (1f - sqrt(d2)).pow(PeelTuning.BRUSH_FALLOFF_EXPONENT) *
                                PeelTuning.BRUSH_STRENGTH * gain,
                        )
                    }
                    col++
                }
            }
            row++
        }
    }

    // -------------------------------------------------------------- 写 texel

    /**
     * 单 texel 累加并钳制到 `[0f, 1f]`，同时维护侧面带计数与脏矩形。
     *
     * 真实落笔与单测构造（`forceFillBand`）走的是同一条路径，因此计数 / 完成判定
     * 不会被测试绕过。
     */
    internal fun accumulate(col: Int, row: Int, delta: Float) {
        if (delta <= 0f) return
        if (col !in 0 until MASK_U || row !in 0 until MASK_V) return
        val index = row * MASK_U + col
        val before = value[index]
        if (before >= 1f) return
        var after = before + delta
        if (after > 1f) after = 1f
        value[index] = after
        if (before < PeelTuning.CELL_PEELED_THRESHOLD &&
            after >= PeelTuning.CELL_PEELED_THRESHOLD &&
            isBandRow(row)
        ) {
            peeledBandTexelCount++
            sectorPeeled[sectorOf(col)]++
        }
        expandDirty(col, row)
    }

    /** 填侧面带内**前** [texelCount] 个 texel（行优先）。仅供构造覆盖率用的测试助手。 */
    internal fun forceFillBand(texelCount: Int) {
        var remaining = texelCount.coerceIn(0, BAND_TEXEL_COUNT)
        var row = CAP_BAND_ROW_FROM
        while (remaining > 0 && row <= CAP_BAND_ROW_TO) {
            var col = 0
            while (col < MASK_U && remaining > 0) {
                accumulate(col, row, 1f)
                col++
                remaining--
            }
            row++
        }
    }

    /** 读 texel（列已折回，行钳制），供单测与调试使用。 */
    fun valueAt(col: Int, row: Int): Float {
        if (row !in 0 until MASK_V) return 0f
        return value[row * MASK_U + wrapCol(col)]
    }

    // ------------------------------------------------------------------ 脏区

    /** 只读查看脏矩形：`[col0, row0, col1, row1]`（含边界），无脏区返回 null。 */
    fun dirtyRect(): IntArray? {
        if (!hasDirty) return null
        return intArrayOf(dirtyLeft, dirtyTop, dirtyRight, dirtyBottom)
    }

    /** 取走脏矩形并清空（渲染端上传后调用）。 */
    fun consumeDirtyRect(): IntArray? {
        val rect = dirtyRect()
        clearDirty()
        return rect
    }

    /**
     * 清空掩码与侧面带计数（换根，D10），并把脏矩形设成**整张掩码**。
     *
     * **清空必须让调用方重传一次整图**：`render/CarrotRenderer3D` 只在 [hasDirty] 为真时才调
     * `GlTextures.uploadMaskDirty(...)`。若这里把脏区重置成「无脏区」，CPU 侧掩码清空了、
     * GPU 上的掩码纹理却仍是上一根削出来的果肉区 —— 屏幕上就是「新的一根带着旧削痕」
     * （后果：削口位置错位、覆盖率读数 0% 但画面有浅色色块）。
     *
     * 代价：单次全量上传约 196KB（`MASK_U × MASK_V × 1B`），只在换根时发生一次，
     * 不需要为此引入第二套增量逻辑。
     */
    fun clear() {
        value.fill(0f)
        peeledBandTexelCount = 0
        sectorPeeled.fill(0)
        markAllDirty()
    }

    /**
     * 把**整张**掩码标脏，让渲染端下一帧全量重传（`MASK_U × MASK_V × 1B` ≈ 192KB）。
     *
     * 两个调用点，语义相同 —— 「CPU 上的掩码内容是对的，GPU 上那份必须被整体覆盖一次」：
     * 1. [clear]（换根）：清空后的空掩码要覆盖掉 GPU 上上一根的削痕；
     * 2. `render/CarrotRenderer3D.onSurfaceCreated`（EGL 上下文重建）：新生成的掩码纹理是全 0 的，
     *    而本对象里的数据还在。**这条是「覆盖率读数 95%、画面上却是全橘皮」的可能来源之一**：
     *    只上传增量脏区的话，上下文重建之前削掉的那片永远不会再被传一次。
     */
    fun markAllDirty() {
        dirtyLeft = 0
        dirtyTop = 0
        dirtyRight = MASK_U - 1
        dirtyBottom = MASK_V - 1
    }

    private fun clearDirty() {
        dirtyLeft = MASK_U
        dirtyTop = MASK_V
        dirtyRight = -1
        dirtyBottom = -1
    }

    private fun expandDirty(col: Int, row: Int) {
        if (col < dirtyLeft) dirtyLeft = col
        if (col > dirtyRight) dirtyRight = col
        if (row < dirtyTop) dirtyTop = row
        if (row > dirtyBottom) dirtyBottom = row
    }

    // ------------------------------------------------------------------ 环形

    /** 把任意列号折回 `[0, MASK_U)`。 */
    private fun wrapCol(col: Int): Int {
        var c = col % MASK_U
        if (c < 0) c += MASK_U
        return c
    }

    /**
     * 把 texel 方向的差值折到 `[−MASK_U/2, MASK_U/2)` —— 环形最短距离。
     *
     * 缺了这一步就是那条「永远削不到的竖缝」：`u ≈ 0` 落笔时右侧半个笔刷会跑成
     * `col ≈ MASK_U`，与 `col ≈ 0` 的距离被算成 512 而不是 0.5。
     */
    private fun wrapTexelDelta(delta: Float): Float {
        val half = MASK_U * 0.5f
        if (delta >= half || delta < -half) {
            return delta - MASK_U * floor((delta + half) / MASK_U)
        }
        return delta
    }

    companion object {
        /** u 向分辨率（绕一圈，循环）。 */
        const val MASK_U = 512

        /** v 向分辨率（沿长度）。 */
        const val MASK_V = 384

        /**
         * 侧面带起始行：**行中心** `(row + 0.5) / MASK_V >= CAP_UV_SPAN` 的第一行。
         *
         * `0.03 × 384 = 11.52` → 第 12 行（中心 0.03255）是第一行落在带内的行，第 11 行中心
         * 0.02995 < 0.03 不算。带尾同理（第 371 行中心 0.9674，第 372 行 0.9701 不算）。
         */
        val CAP_BAND_ROW_FROM: Int = ceil(CarrotGeometry.CAP_UV_SPAN * MASK_V).toInt()

        /** 侧面带结束行（含）。 */
        val CAP_BAND_ROW_TO: Int =
            floor((1f - CarrotGeometry.CAP_UV_SPAN) * MASK_V).toInt() - 1

        /**
         * 侧面带行数 = 360。
         *
         * **与 design D4.3 写的 361 行差 1 行**：D4.3 的 361 是 `0.94 × 384 = 360.96` 取整得到的，
         * 而「行中心落在 `[0.03, 0.97]`」这条判据在 384 行上只能得到 360 行。这里取**判据**
         * （360 行）而不是取整数字，因为分母必须与「哪些行参与计数」严格一致，否则
         * `capBandIsExcludedFromCoverage` 与实现会互相矛盾。偏差 1/361 = 0.28%。
         */
        val CAP_BAND_ROW_COUNT: Int = CAP_BAND_ROW_TO - CAP_BAND_ROW_FROM + 1

        /** 覆盖率分母（= 侧面带 texel 数 = 360 × 512 = 184,320）。由行判据派生，不手写。 */
        val BAND_TEXEL_COUNT: Int = CAP_BAND_ROW_COUNT * MASK_U

        /** 该行是否参与覆盖率统计。 */
        /** 绕圆周切成的扇区数：12 个 = 每 30°。 */
        const val SECTOR_COUNT = 12

        /** texel 列 → 扇区下标。 */
        fun sectorOf(col: Int): Int = (col * SECTOR_COUNT) / MASK_U

        fun isBandRow(row: Int): Boolean = row in CAP_BAND_ROW_FROM..CAP_BAND_ROW_TO
    }
}
