package com.carrot.peeler.haptic

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.carrot.peeler.peel.FeelTier
import com.carrot.peeler.peel.PeelTuning

/**
 * 短促点状震动（design D7）。
 *
 * 三档（顺滑 / 断裂 / 结节）的**全部决策**都在纯 Kotlin 的 [HapticPlanner] 里
 * （间隔、稀疏化、1 秒 200ms 预算），本类只负责「按决策去敲振动器」。
 *
 * 既有 API 一律保留：
 * - [shouldFire]：纯函数节流判据，`HapticsTest` 的 4 条既有用例依赖它；
 * - [HAPTIC_MIN_INTERVAL_MS][PeelTuning.HAPTIC_MIN_INTERVAL_MS] 仍是三档最小间隔的下限
 *   （planner 表里最小的是 50ms）；
 * - [isAvailable]：无振动器时静默降级，不抛异常、不阻塞削皮交互。
 *
 * **已知退化**：部分 ROM（MIUI 尤其）忽略 `createOneShot` 的 amplitude，三档退化为
 * 「时长不同」。这是设备限制，验收记录里写明即可，不改需求。
 */
class Haptics(context: Context) {

    companion object {
        /**
         * 纯函数：距上次震动不足 [PeelTuning.HAPTIC_MIN_INTERVAL_MS] 时跳过本次，
         * 而不是排队补震。首次（[lastMs] 为负数，含 [Long.MIN_VALUE]）总是允许。
         *
         * **语义保留**：这是改动前就有的判据，`HapticsTest` 的 4 条用例锁着它；
         * 三档的实际节奏由 [HapticPlanner] 决定（它的最小间隔都不低于本值）。
         */
        fun shouldFire(nowMs: Long, lastMs: Long): Boolean {
            if (lastMs < 0L) return true
            return nowMs - lastMs >= PeelTuning.HAPTIC_MIN_INTERVAL_MS
        }

        /**
         * 纯函数：这次到底能不能碰振动器。
         *
         * 两条都必须成立才放行：
         * 1. 震动开关是开的（spec「单独关震动」：关掉之后任何路径都不触发）；
         * 2. 设备上真有振动器（无振动器设备静默降级、不抛异常）。
         *
         * 抽成纯函数是为了让这两条能在 plain JVM 里断言——`Haptics` 本身要 `Context`，
         * 单测起不来（项目零 Robolectric 依赖）。
         */
        fun shouldAttempt(enabled: Boolean, available: Boolean): Boolean = enabled && available
    }

    private val appContext = context.applicationContext

    private val vibrator: Vibrator? by lazy { obtainVibrator(appContext) }

    private val available: Boolean by lazy {
        try {
            vibrator?.hasVibrator() == true
        } catch (ignored: Throwable) {
            false
        }
    }

    private val planner = HapticPlanner()

    /** 震动开关（`@Volatile`：UI 线程写、GL 线程读）。 */
    @Volatile
    private var enabled = true

    /** 无振动器时直接返回 false，且不注册任何回调。 */
    fun isAvailable(): Boolean = available

    /** 全局震动开关（spec「单独关震动」）：关掉之后任何路径都不碰振动器。 */
    fun setEnabled(value: Boolean) {
        enabled = value
        if (!value) planner.reset()
    }

    /** 当前是否允许震动。 */
    fun isEnabled(): Boolean = enabled

    /**
     * 尝试按 [tier] 震动一次。返回是否真的触发。
     *
     * @param continuous 当前是否处于「手指一直没离开」的连续削动（顺滑档据此稀疏化）
     */
    fun tryVibrate(nowMs: Long, tier: FeelTier, continuous: Boolean): Boolean {
        if (!shouldAttempt(enabled, available)) return false
        val fired = planner.plan(nowMs, tier, continuous) ?: return false
        val device = vibrator ?: return false
        return try {
            fire(device, fired)
            true
        } catch (ignored: Throwable) {
            false
        }
    }

    /** 1 秒滑动窗口内已经震动过的总时长（ms），供 500ms 日志与验收脚本判定占空比。 */
    fun windowUsedMs(nowMs: Long): Long = planner.windowUsedMs(nowMs)

    /** 换根 / 开关切换时清空决策状态。 */
    fun reset() {
        planner.reset()
    }

    private fun fire(device: Vibrator, fired: HapticPlanner.Fired) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            device.vibrate(
                VibrationEffect.createOneShot(
                    fired.durationMs,
                    fired.amplitude.coerceIn(1, 255),
                ),
            )
        } else {
            @Suppress("DEPRECATION")
            device.vibrate(fired.durationMs)
        }
    }
}

private fun obtainVibrator(context: Context): Vibrator? {
    return try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager =
                context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            manager?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    } catch (ignored: Throwable) {
        null
    }
}
