package com.carrot.peeler.peel

import kotlin.math.exp

/**
 * 一根胡萝卜的姿态（不可变），由 `SpinState` 推进，交给 [CarrotCamera] 生成模型矩阵。
 *
 * 纯数据：`rotationDeg` 绕 +Y、`offsetX/offsetY` 为世界位移、`scale` 为均匀缩放
 * （换根转场的上提 / 抛出 / 落位都靠这三个量表达，见 design D10）。
 */
data class CarrotPose(
    val rotationDeg: Float = 0f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val scale: Float = 1f,
)

/**
 * 自转与跟随转动（design D7，纯 Kotlin）。
 *
 * ```
 * ω_idle   = 12 °/s
 * targetExtra = clamp(fingerVx / screenWidth × 90 °/s, ±90 °/s)   // 抬手时 = 0
 * ω_extra += (targetExtra − ω_extra) × (1 − exp(−dt / 0.35))
 * φ += (ω_idle + ω_extra) × dt
 * ```
 *
 * 三条不可动摇的语义：
 * 1. **同向**：`fingerVx > 0` → `φ` 增大 → 正面表面向右移动（与手指同向）。
 * 2. **只取决于横向速度**：纵向拖动不产生转动（纵向是「哪一段」的维度）。
 * 3. **抬手后平滑衰减、不反冲**：`ω_extra` 一阶趋近 0，且不会越过 0 变成负值。
 */
class SpinState {

    /** 累计旋转角（度，不折返：单测按「累计角度 / 360」核算圈数）。 */
    var rotationDeg: Float = 0f
        private set

    /** 叠加在空闲自转之上的额外角速度（度/秒）。 */
    var omegaExtra: Float = 0f
        private set

    /** 当前由手指提供的横向速度（px/s），抬手时为 0。 */
    var fingerVx: Float = 0f
        private set

    /** 视口宽度，用于把 `fingerVx` 归一化（换设备不改变手感）。 */
    var screenWidth: Float = DEFAULT_SCREEN_WIDTH
        private set

    /** 当前帧的瞬时角速度（度/秒）。 */
    val omegaDegPerSec: Float get() = PeelTuning.OMEGA_IDLE_DEG_PER_SEC + omegaExtra

    /** 视口宽度变化时注入。非正值被忽略，避免除以 0。 */
    fun onViewportChanged(width: Float) {
        if (width > 0f && width.isFinite()) screenWidth = width
    }

    /** 手指横向速度（px/s，右为正）。只应在 `pick` 命中本体时调用。 */
    fun onFingerMove(vx: Float) {
        fingerVx = if (vx.isFinite()) vx else 0f
    }

    /** 抬手：目标速度归零，`omegaExtra` 随后一阶衰减。 */
    fun onFingerUp() {
        fingerVx = 0f
    }

    /** 推进 [dtSec] 秒。`dt` 非正或非有限时不做任何事。 */
    fun advance(dtSec: Float) {
        if (!(dtSec > 0f) || !dtSec.isFinite()) return
        val target = (fingerVx / screenWidth * PeelTuning.SPIN_FOLLOW_GAIN)
            .coerceIn(-PeelTuning.SPIN_FOLLOW_MAX, PeelTuning.SPIN_FOLLOW_MAX)
        val blend = 1f - exp(-dtSec / PeelTuning.SPIN_INERTIA_TAU)
        omegaExtra += (target - omegaExtra) * blend
        rotationDeg += omegaDegPerSec * dtSec
    }

    /** 换根时归零：新一根从正面开始（D10）。 */
    fun reset() {
        rotationDeg = 0f
        omegaExtra = 0f
        fingerVx = 0f
    }

    /** 当前姿态。 */
    fun pose(): CarrotPose = CarrotPose(rotationDeg = rotationDeg)

    private companion object {
        /** `screenWidth` 未知时的兜底（plain JVM 单测与首帧之前）。 */
        const val DEFAULT_SCREEN_WIDTH = 1080f
    }
}
