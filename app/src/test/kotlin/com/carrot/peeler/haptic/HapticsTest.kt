package com.carrot.peeler.haptic

import com.carrot.peeler.peel.PeelTuning
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `Haptics.shouldFire` 的 plain JVM 单测（D6）。
 *
 * 只调用纯函数，不实例化 [Haptics]，因此不需要 Android 运行时。
 */
class HapticsTest {

    @Test
    fun intervalBelowMinimumIsThrottled() {
        val lastMs = 1000L
        val nowMs = lastMs + PeelTuning.HAPTIC_MIN_INTERVAL_MS - 1
        assertFalse(Haptics.shouldFire(nowMs, lastMs))
    }

    @Test
    fun intervalAtMinimumFires() {
        val lastMs = 1000L
        val nowMs = lastMs + PeelTuning.HAPTIC_MIN_INTERVAL_MS
        assertTrue(Haptics.shouldFire(nowMs, lastMs))
    }

    @Test
    fun firstCallAlwaysFires() {
        assertTrue(Haptics.shouldFire(0L, -1L))
        assertTrue(Haptics.shouldFire(123456L, -1L))
        assertTrue(Haptics.shouldFire(123456L, Long.MIN_VALUE))
    }

    @Test
    fun longIntervalFires() {
        val lastMs = 5000L
        assertTrue(Haptics.shouldFire(5000L + PeelTuning.HAPTIC_MIN_INTERVAL_MS * 4, lastMs))
    }

    // ------------------------------------- 关闭开关 / 无振动器（refine-peel-feel 3.2 新增两条）

    /** 关掉开关之后任何路径都不该碰振动器，哪怕设备有振动器、时间也放行。 */
    @Test
    fun disabledSwitchBlocksEveryPath() {
        assertFalse("开关关掉后不得触发", Haptics.shouldAttempt(enabled = false, available = true))
        // 与时间无关：即使间隔早就过了也不能放行
        assertTrue(Haptics.shouldFire(999_999L, -1L))
        assertFalse(Haptics.shouldAttempt(enabled = false, available = true))
    }

    /** 无振动器设备静默降级：返回 false、不抛异常（调用点只看返回值）。 */
    @Test
    fun deviceWithoutVibratorNeverFires() {
        assertFalse("无振动器时必须静默降级", Haptics.shouldAttempt(enabled = true, available = false))
        assertFalse(Haptics.shouldAttempt(enabled = false, available = false))
        assertTrue("两者都成立才放行", Haptics.shouldAttempt(enabled = true, available = true))
    }
}
