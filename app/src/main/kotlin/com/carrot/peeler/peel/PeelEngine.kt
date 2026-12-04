package com.carrot.peeler.peel

import kotlin.math.ceil
import kotlin.math.sqrt

/** xorshift64 的状态不能为 0，用黄金比例常数兜底。 */
private const val XOSHIFT_SEED_FALLBACK = -7046029254386353131L

/**
 * 该根结束的原因。
 *
 * **`STALLED` 已废弃，任何代码路径都不得再产生它**（fix-auto-advance-trigger 1.1：
 * 换根只有「覆盖率达标」与「点按钮」两个触发源，停手绝不换根）。枚举项保留只是为了
 * 不把签名与既有日志口径一起改掉；读到 `STALLED` 一定意味着有暗通道被复活了。
 */
enum class AdvanceReason {
    NONE,
    COVERAGE_COMPLETE,
    STALLED,
}

/**
 * 削皮引擎：**UV 掩码是削除的唯一真源**（design D4.2）+ 射线拾取接线 + 屏幕空间补点 +
 * 覆盖率 / 完成判定 + 换根重置。
 *
 * 与 2D 时代的环形网格版相比，本类只剩三件事：
 * 1. 把一次触摸段按 [PeelTuning.STROKE_STEP_DP] 切分补点（快速滑动不能漏）；
 * 2. 每个补点走 [CarrotCamera.pick] 拿到 `(u, v)`，**命中才落章**，未命中跳过（轮廓外不削）；
 * 3. 落章交给 [PeelMask]，覆盖率直接读掩码的侧面带计数。
 *
 * 没有第二套网格：旧环形网格（环 × 段两个计数的常量族，加上 θ / 列 / 行坐标的那几个
 * 反投影入口）已按 design D4.2 删除。覆盖率的分母是
 * [PeelMask.BAND_TEXEL_COUNT]（侧面带 texel 数），分子与渲染看到的掩码是**同一份数据**。
 *
 * [consumeCompletionEvent] / [isComplete] / [advanceReason] / [tick] / [reset] 的签名与语义
 * 与网格版一字不改（D11.2 的 13 条「保留断言」用例依赖这一点）；其中 [tick] 的**行为**已按
 * fix-auto-advance-trigger 1.1 收窄成「只做覆盖率达标锁存」，停滞换根通道被彻底删除。
 *
 * **纯 Kotlin：本文件禁止 import 任何 `android.*`。** 这是「可在 plain JVM 单测中直接验证」
 * 的前提，也是本项目验收结论能达到「通过」而非「仅构建通过」的基础。
 */
class PeelEngine(seed: Long) {

    /** 削除真值（D4.2）。渲染端只从这里读脏矩形，不再另写一份 UV 掩码。 */
    val mask: PeelMask = PeelMask()

    /** 确定性伪随机相位，供外观条纹与粒子使用。换根时按新 seed 重建。 */
    var phases: FloatArray = FloatArray(PeelTuning.PHASE_COUNT)
        private set

    /** 当前屏幕密度，用于把 [PeelTuning.STROKE_STEP_DP] 折算成像素。 */
    var density: Float = PeelTuning.DEFAULT_DENSITY
        private set

    /** 覆盖率通道的锁存值（`isComplete` 的唯一来源）。 */
    private var complete: Boolean = false

    /** 本根是否已结束——唯一写入口是 [latchFinished]，调用者只有覆盖率通道。 */
    private var finished: Boolean = false

    private var completionConsumed: Boolean = false
    private var advanceReasonValue: AdvanceReason = AdvanceReason.NONE

    /** 侧面带内已达到阈值的 texel 数（= 覆盖率分子）。 */
    val peeledCellCount: Int get() = mask.peeledTexelCount

    /** 覆盖率 = 侧面带已削 texel / 带内 texel 总数（D4.3）。 */
    val coverage: Float get() = mask.coverage

    /**
     * 覆盖率是否达到 [PeelTuning.COVERAGE_COMPLETE]。
     *
     * **本属性只代表覆盖率这一条通道**，也不需要别的通道——按 spec
     * 「换根只能由『削满』或『点按钮』触发」，`isComplete` 为真就是自动换根的唯一依据。
     */
    val isComplete: Boolean get() = complete

    /** 本根是由哪条通道结束的（枚举里只剩覆盖率一条会真的被产生）。 */
    val advanceReason: AdvanceReason get() = advanceReasonValue

    // ------------------------------------------------------ 本段的 (h, v) 读数

    /**
     * 最近一次 [applyStroke] 的**硬度均值**（只对该段命中的补点求平均；全未命中为 0）。
     *
     * `h` 与 [lastStrokeSpeedPxPerMs] 必须在**同一次落笔内**取，日志一行同时打印，
     * 验收据此判「三通道同源」（design D1 / spec 场景「三条通道读同一份硬度与速度」）。
     */
    var lastStrokeHardness: Float = 0f
        private set

    /** 最近一次 [applyStroke] 的滑动速度（px/ms），`applyStroke` 未传则为 0。 */
    var lastStrokeSpeedPxPerMs: Float = 0f
        private set

    /** 最近一次 [applyStroke] 命中的补点数（0 表示这一笔全在轮廓外，没有产生削除）。 */
    var lastHitCount: Int = 0
        private set

    // ------------------------------------------------------ 连续不断记录（spec「连续不断记录」）

    /** 本根断裂次数。 */
    var tearCount: Int = 0
        private set

    /** 自上次断裂以来「产生削除且未断裂」的次数（本根内累计，换根清零）。 */
    var continuousStreak: Int = 0
        private set

    /** 本根 [continuousStreak] 的历史最大值（断裂不清零，换根清零）。 */
    var bestStreak: Int = 0
        private set

    /**
     * 记一次**产生削除**的落笔（批 2 的 `submitStroke` 调用）。
     *
     * @param noTear 本段没有断皮。为 `true` 时连击 +1 并刷新 [bestStreak]；为 `false` 时
     *   **不增**（断裂已由 [recordTear] 归零，断皮那一下不算连击，否则「断了还算一次」）。
     */
    fun recordPeel(noTear: Boolean) {
        if (!noTear) return
        continuousStreak++
        if (continuousStreak > bestStreak) bestStreak = continuousStreak
    }

    /** 记一次断裂：[tearCount] +1、连击归零、[bestStreak] 保留（spec 场景「断皮清零、最佳值保留」）。 */
    fun recordTear() {
        tearCount++
        continuousStreak = 0
    }

    init {
        reset(seed)
    }

    // ------------------------------------------------------------------ 视口

    /**
     * 屏幕尺寸或 density 变化时调用。
     *
     * 3D 通路里只有 `density`（补点步长）需要它；射线拾取用的 [CarrotCamera] 由调用方各自
     * 持有（视口尺寸也从这里知道）。屏幕空间不再由本类建模——那正是 D4.2 要消除的第二套真值。
     */
    fun onViewportChanged(width: Float, height: Float, density: Float) {
        this.density =
            if (density > 0f && density.isFinite()) density else PeelTuning.DEFAULT_DENSITY
    }

    // ------------------------------------------------------------------ 削除

    /**
     * 把一次触摸段（相邻两个采样点）按 [PeelTuning.STROKE_STEP_DP] 的屏幕步长切分补点，
     * 每个补点做一次射线拾取，命中才在掩码上落椭圆笔刷。
     *
     * 起止点完全重合时不做任何事——「按下不动」不能把胡萝卜刷满。
     * 补点必须保留在屏幕空间：掩码是 uv 的、手指是屏幕的，两者之间的映射只有
     * [CarrotCamera.pick] 一条（D4.1），在 uv 空间插值会在轮廓与旋转后系统性错位。
     *
     * @param speedPxPerMs 该触摸段的滑动速度（px/ms）。默认 0 让既有调用与用例一字不改；
     *   本条数据只被写进 [lastStrokeSpeedPxPerMs] 供日志与断皮判定（批 2）读取，
     *   **不参与削除量**——阻力只由硬度决定（design D1：阻力 = 同距离削得少，
     *   MUST NOT 用掉帧 / 丢补点 / 降采样表达）。
     */
    fun applyStroke(
        camera: CarrotCamera,
        pose: CarrotPose,
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        speedPxPerMs: Float = 0f,
    ) {
        if (!fromX.isFinite() || !fromY.isFinite() || !toX.isFinite() || !toY.isFinite()) return
        if (!pose.scale.isFinite() || pose.scale <= 0f) return
        val dx = toX - fromX
        val dy = toY - fromY
        val distance = sqrt(dx * dx + dy * dy)
        if (!(distance > 0f)) return

        val stepPx = (PeelTuning.STROKE_STEP_DP * density).coerceAtLeast(PeelTuning.MIN_STROKE_STEP_PX)
        val steps = ceil(distance / stepPx).toInt().coerceAtLeast(1)

        var hardnessSum = 0f
        var hits = 0
        var i = 1
        while (i <= steps) {
            val t = i.toFloat() / steps
            val hardness = stampAt(camera, pose, fromX + dx * t, fromY + dy * t)
            if (!hardness.isNaN()) {
                hardnessSum += hardness
                hits++
            }
            i++
        }
        // 本段的 (h 均值, v) 落在可读字段上：500ms 观测日志从这两个字段取 `h=` / `speed=`，
        // 保证「同一次落笔的 h 与 v」是同一份来源（design D1 的「同源」可被日志判定）。
        lastStrokeHardness = if (hits > 0) hardnessSum / hits else 0f
        lastHitCount = hits
        lastStrokeSpeedPxPerMs =
            if (speedPxPerMs.isFinite() && speedPxPerMs > 0f) speedPxPerMs else 0f
        updateCompletion()
    }

    /**
     * 一个屏幕补点：拾取命中才落章（轮廓外不削，D4.2）。返回该命中点的硬度，
     * 未命中返回 [Float.NaN]（本段硬度均值只对命中点求平均）。
     */
    private fun stampAt(camera: CarrotCamera, pose: CarrotPose, px: Float, py: Float): Float {
        val hit = camera.pick(pose, px, py) ?: return Float.NaN
        // uv 走 PeelFeel.uvOfHit（全项目唯一的 body-v → 纹理-v 换算，与结节场 / 掩码同一套）
        val uv = PeelFeel.uvOfHit(hit)
        // 逐 texel 的阻力在 PeelMask.stamp 内部按同一份结节数据取；这里只是把本次落笔的
        // 「h」写进可读字段供日志，两者同源（都走 NoduleField.hardnessAt）。
        val hardness = NoduleField.hardnessAt(uv[0], uv[1])
        mask.stamp(uv[0], uv[1])
        return hardness
    }

    // -------------------------------------------------------------- 完成判定

    private fun updateCompletion() {
        if (coverage >= PeelTuning.COVERAGE_COMPLETE) {
            complete = true
            latchFinished(AdvanceReason.COVERAGE_COMPLETE)
        }
    }

    /** 唯一写 `finished` 的地方；现在只有覆盖率通道会调它。 */
    private fun latchFinished(reason: AdvanceReason) {
        if (finished) return
        finished = true
        advanceReasonValue = reason
    }

    /**
     * 帧泵（签名保留 D11 时代的形状）：由 View 每帧调用。
     *
     * **停滞换根通道已按 fix-auto-advance-trigger 1.1 彻底删除**：时间不再是本引擎的输入，
     * 不划动就什么都不会发生，停手 10 秒、10 分钟都不换根。这里只剩「覆盖率达标就锁存」——
     * 与 [applyStroke] 末尾的判定同源，重复调用是幂等的（[latchFinished] 自己会挡住）。
     *
     * 保留本方法（而不是删掉）只为不动帧泵的调用顺序：`CarrotGlView.advanceFrame` 的
     * `engine.tick` 一行不改。
     */
    fun tick(@Suppress("UNUSED_PARAMETER") nowMs: Long) {
        updateCompletion()
    }

    /**
     * 取走一次性完成事件：同一根内只有首次返回 `true`，之后恒为 `false`。
     *
     * 出口只剩覆盖率达标一条（签名与语义与批 1 完全一致）。
     */
    fun consumeCompletionEvent(): Boolean {
        if (!finished || completionConsumed) return false
        completionConsumed = true
        return true
    }

    // ------------------------------------------------------------------ 换根

    /**
     * 换根重置：清空掩码、完成锁存、一次性事件与 `advanceReason`，
     * 并用新 seed 重建确定性相位。
     *
     * `lastStroke*` 三个读数与 `tearCount` / `continuousStreak` / `bestStreak` 一并清零
     * （spec 场景「换根重置」：三个计数在换根时全部归零）。
     *
     * 不触碰几何与 density（视口与本根无关）。同 seed 重复调用得到完全相同的内部状态。
     */
    fun reset(seed: Long) {
        mask.clear()
        complete = false
        finished = false
        completionConsumed = false
        advanceReasonValue = AdvanceReason.NONE
        lastStrokeHardness = 0f
        lastStrokeSpeedPxPerMs = 0f
        lastHitCount = 0
        tearCount = 0
        continuousStreak = 0
        bestStreak = 0
        seedPhases(seed)
    }

    private fun seedPhases(seed: Long) {
        var state = if (seed == 0L) XOSHIFT_SEED_FALLBACK else seed
        val target = phases
        var i = 0
        while (i < target.size) {
            state = nextState(state)
            // 取高 24 位，归一化到 [0f, 1f)
            target[i] = (state ushr 40).toFloat() / (1 shl 24).toFloat()
            i++
        }
    }

    private fun nextState(state: Long): Long {
        var x = state
        x = x xor (x shl 13)
        x = x xor (x ushr 7)
        x = x xor (x shl 17)
        return x
    }

    // -------------------------------------------------------------- 测试助手

    /**
     * 仅供单测：把侧面带**前** [texelCount] 个 texel 直接置为已削（行优先），
     * 用于精确构造覆盖率。
     *
     * 走的是与真实落笔相同的计数 / 完成判定路径（[PeelMask.accumulate]），
     * 因此不绕过被验证的逻辑。
     */
    internal fun forceFilledCells(texelCount: Int) {
        mask.clear()
        mask.forceFillBand(texelCount)
        complete = false
        finished = false
        completionConsumed = false
        advanceReasonValue = AdvanceReason.NONE
        updateCompletion()
    }
}
