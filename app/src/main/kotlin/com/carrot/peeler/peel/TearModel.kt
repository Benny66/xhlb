package com.carrot.peeler.peel

/**
 * 一次落笔的结果（design D5 / spec「皮断裂的判定与无惩罚约束」）。
 *
 * 四个字段的**求值顺序不可换**：`gained` 必须在任何断皮判定之前算完，
 * 断皮只决定「生成几片皮屑」，因此数学上不可能回退削除量（规格场景「断皮不罚」）。
 *
 * @param gained 本段新增的已削 texel 数（口径与改动前完全一致）
 * @param tear 本段是否断皮
 * @param hardness 命中点的表面硬度（三条通道共用的那个 `h`）
 * @param pieces 本段生成的皮屑片数：断 → 2、不断 → 1
 */
data class StrokeResult(
    val gained: Int,
    val tear: Boolean,
    val hardness: Float,
    val pieces: Int,
)

/**
 * 皮断裂判定（design D5，纯 Kotlin）。
 *
 * ```
 * vTear(h) = 2.6 − (2.6 − 1.3)·h        // px/ms，软处 2.6、硬处 1.3
 * shouldTear = 本段 gained > 0 && v ≥ vTear(h)
 * ```
 *
 * **零惩罚是硬约束（实现方式）**：判定发生在 `submitStroke` 里 `gained` **已经算完之后**
 * （`PeelEngine.applyStroke` 先跑完、掩码已经变了），本类只决定「生成几片、每片多长」。
 * 因此 MUST NOT 把本类挂进 `applyStroke` 内部，也 MUST NOT 按断皮次数给后续落笔降权——
 * 那会让玩家读作「断了反而削不动」（design D5 的「否决的写法」）。
 *
 * 阈值只读 [PeelFeel.tearSpeedPxPerMs]：`h` 高的地方同样速度更容易断（spec 场景「硬处更容易断」）。
 */
object TearModel {

    /** 断皮结果：片数与弧长系数。 */
    data class Plan(
        /** 皮屑片数：1 或 2（MUST NOT 出现其他值）。 */
        val pieces: Int,
        /** 每片弧长系数：断 0.55、不断 1.0。 */
        val arcScale: Float,
    )

    /**
     * 本段是否断皮。
     *
     * @param speedPxPerMs 该触摸段的滑动速度（px/ms）
     * @param hardness 命中点硬度 `[0,1]`
     * @param gained 本段新增的已削 texel 数；`0` 表示「只是在已削区蹭了一下」，
     *   即使甩得再快也不断（凭空断皮会读作「没削到也掉」）
     */
    fun shouldTear(speedPxPerMs: Float, hardness: Float, gained: Int): Boolean {
        if (gained <= 0) return false
        if (!speedPxPerMs.isFinite() || speedPxPerMs <= 0f) return false
        return speedPxPerMs >= PeelFeel.tearSpeedPxPerMs(hardness)
    }

    /** 见 [shouldTear]；断 → `(2, 0.55)`、不断 → `(1, 1.0)`。 */
    fun plan(speedPxPerMs: Float, hardness: Float, gained: Int): Plan =
        if (shouldTear(speedPxPerMs, hardness, gained)) {
            Plan(pieces = PeelTuning.TEAR_PIECE_COUNT, arcScale = PeelTuning.TEAR_PIECE_ARC_SCALE)
        } else {
            Plan(pieces = 1, arcScale = 1f)
        }

    /** 该硬度下的断皮速度阈值（px/ms），供日志与验收脚本读取。 */
    fun thresholdPxPerMs(hardness: Float): Float = PeelFeel.tearSpeedPxPerMs(hardness)
}
