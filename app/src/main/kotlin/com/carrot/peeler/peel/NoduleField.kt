package com.carrot.peeler.peel

import kotlin.math.sqrt

/**
 * **结节场** —— 全项目唯一的一份结节数据（design D2「方案 B：纯程序化 + 单张常量表」）。
 *
 * 同一份数据同时产出两件事，这是 spec「结节与硬度同源」的全部实现：
 *
 * 1. [bump]：几何上的局部凸起（占局部半径的比例），由 [CarrotMeshAsset] 载入时沿法线叠加到
 *    `part == 0` 顶点上（内存里，不改 bin）；
 * 2. [hardnessAt]：削皮时的表面硬度 `[0, 1]`，由 [PeelMask.stamp]（逐 texel）与
 *    [PeelFeel.hardnessAtHit]（命中点）读取。
 *
 * **同源的三条硬要求**（任一破掉就是「看着凸起、削起来不硬」）：
 *
 * 1. **同一个 uv 坐标系**：两个函数都吃**纹理 v**（`vTex`），不接柱身参数 v。`PeelMask` 的行
 *    就是 `vTex = (row+0.5)/MASK_V`，网格顶点本来就带 `uv.y = vTex`——两侧零换算，
 *    「同源」从「靠文档保证」降级为「靠类型保证」（design D2 的第二个「为什么」）。
 * 2. **结节中心落在网格顶点上**：`(j, k) = (9,27) / (37,50) / (60,19) / (82,68)`，即
 *    `u = j/96`、`vTex = 0.03 + k/96 × 0.94`。顶点只落在这套格点上，若中心落在两顶点之间，
 *    1.2% 的凸起会被采样稀释（design D2 的第一个「为什么」）。
 * 3. **不引入任何独立采样**：没有第二张贴图、没有缓存数组、没有渲染侧字面量。
 *
 * 核函数（design D2）：
 *
 * ```
 * du = 环形最短距离(u − u_i) / NODULE_RADIUS_U      // u 折到 [−0.5, 0.5)，复用 CarrotGeometry.wrapU
 * dv = (vTex − v_i) / NODULE_RADIUS_V
 * d² = du² + dv² ;  d ≥ 1 → w = 0
 * w  = 1 − smoothstep(0, 1, d)                     // 边缘一阶导为 0，不出锥形硬边
 * bump     = NODULE_BUMP · w                        // 峰值 0.012（1.2%）
 * hardness = NODULE_HARDNESS_BASE + NODULE_HARDNESS_PEAK · w   // 中心 0.90、远处 0.10
 * ```
 *
 * **纯 Kotlin：本文件禁止 import 任何 `android.*`**（`NoduleFieldTest` 在 plain JVM 里断言
 * 峰值位置与硬度，这是「同源」可被判定的前提）。
 */
object NoduleField {

    /**
     * 4 个结节中心的**绕圈段号** `j`（`u = j / SEGMENTS`）。
     *
     * 与 [GRID_K] 一一对应；改这里等于改结节位置，`CarrotMeshBuilderTest` 的峰位用例与
     * `NoduleFieldTest` 的中心硬度用例会同时跟着动（它们都从本表派生，不写死坐标）。
     */
    private val GRID_J = intArrayOf(9, 37, 60, 82)

    /** 4 个结节中心的**主体环号** `k`（`vTex = CAP_UV_SPAN + k / RINGS × (1 − 2·CAP_UV_SPAN)`）。 */
    private val GRID_K = intArrayOf(27, 50, 19, 68)

    /** 结节中心的角度向坐标 `u = j / SEGMENTS`（= 0.09375 / 0.38542 / 0.625 / 0.85417）。 */
    val CENTER_U: FloatArray = FloatArray(PeelTuning.NODULE_COUNT) { j ->
        GRID_J[j] / GRID_SEGMENTS.toFloat()
    }

    /** 结节中心的纹理 v（= 0.294375 / 0.519583 / 0.216042 / 0.695833）。 */
    val CENTER_V: FloatArray = FloatArray(PeelTuning.NODULE_COUNT) { i -> vTexOfRing(GRID_K[i]) }

    /**
     * 主体第 [k] 环的纹理 v（`vTex = CAP_UV_SPAN + k/96 × (1 − 2·CAP_UV_SPAN)`）。
     *
     * 与旧程序化网格的格点保持同一组数值（结节位置、硬度场都不随换资产而挪动）；
     * 这里自己持有 96 这一分度，不再依赖已弃用的 `CarrotMeshBuilder` 运行期常量。
     */
    fun vTexOfRing(k: Int): Float =
        CarrotGeometry.CAP_UV_SPAN + k / GRID_RINGS.toFloat() *
            (1f - 2f * CarrotGeometry.CAP_UV_SPAN)

    /** 旧网格的角度分度（结节中心 `u = j / 96`）。 */
    private const val GRID_SEGMENTS = 96

    /** 旧网格的纵向分度（结节中心 `vTex = 0.03 + k / 96 × 0.94`）。 */
    private const val GRID_RINGS = 96

    /**
     * **仅供单测**的硬度覆盖值：`>= 0` 时 [hardnessAt] 一律返回它，默认 `-1f` = 不覆盖。
     *
     * 唯一使用者是 `PeelEngineTest` 的可达性用例（把硬度固定成 1.0 构造最坏情况，断言
     * `coverage` 仍能到 0.96）。与旧 `CarrotMeshBuilder.build(applyBaseRelief)` 同一个模式：
     * 生产路径永远不写它，因此不存在「线上被覆盖」的可能。
     */
    internal var hardnessOverrideForTest: Float = -1f

    /**
     * 结节核函数值 `w ∈ [0, 1]`（[bump] 与 [hardnessAt] 共用的唯一形状）。
     *
     * `w = 1` 在中心、`w → 0` 在椭圆边缘、边缘外恒 0；`u` 方向取环形最短距离，
     * 因此 `u = 0` 与 `u = 1` 是同一个点（接缝连续，design D2）。
     */
    fun weight(u: Float, vTex: Float): Float {
        if (!u.isFinite() || !vTex.isFinite()) return 0f
        var best = 0f
        var i = 0
        while (i < PeelTuning.NODULE_COUNT) {
            val du = CarrotGeometry.wrapU(u - CENTER_U[i] + 0.5f) - 0.5f
            val du2 = du / PeelTuning.NODULE_RADIUS_U
            val dv = (vTex - CENTER_V[i]) / PeelTuning.NODULE_RADIUS_V
            val d2 = du2 * du2 + dv * dv
            if (d2 < 1f) {
                val w = 1f - CarrotGeometry.smoothstep(sqrt(d2))
                if (w > best) best = w
            }
            i++
        }
        return best
    }

    /**
     * 几何增量（占局部半径）：`NODULE_BUMP · w`，峰值 0.012。
     *
     * 由 [CarrotMeshAsset] 载入时沿顶点法线叠加（占局部半径 1.2%，≤0.012 上限）。
     */
    fun bump(u: Float, vTex: Float): Float = PeelTuning.NODULE_BUMP * weight(u, vTex)

    /**
     * 表面硬度 `[0, 1]`：`NODULE_HARDNESS_BASE + NODULE_HARDNESS_PEAK · w`（中心 0.90、基线 0.10）。
     *
     * 消费者只有两处，且都直接吃返回值：`PeelMask.stamp` 逐 texel 乘 `peelGain`、
     * `PeelFeel.hardnessAtHit` 给音色 / 震动档位。**没有任何第二份硬度数据**。
     */
    fun hardnessAt(u: Float, vTex: Float): Float {
        val override = hardnessOverrideForTest
        if (override >= 0f) return override
        return PeelTuning.NODULE_HARDNESS_BASE + PeelTuning.NODULE_HARDNESS_PEAK * weight(u, vTex)
    }
}
