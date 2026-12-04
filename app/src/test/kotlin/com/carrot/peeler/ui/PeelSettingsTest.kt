package com.carrot.peeler.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `PeelSettings` 的单测（refine-peel-feel 3.3 / design D9）。
 *
 * 本文件能在 plain JVM 上跑绿，本身就是「`PeelSettings` 不依赖 Android」的证明
 * （`SharedPreferences` 只在 [SharedPrefsPeelSettingsStore] 里出现）。
 *
 * 四条判据：默认值、落盘后重放（模拟重启）、两个键互不干扰、以及「写什么读什么」。
 */
class PeelSettingsTest {

    /** 内存版 [PeelSettingsStore]：与 `PeelStatsTest` 的 FakeStore 同模式。 */
    private class FakeStore(
        val values: MutableMap<String, Boolean> = mutableMapOf(),
    ) : PeelSettingsStore {
        override fun getBoolean(key: String, fallback: Boolean): Boolean =
            values[key] ?: fallback

        override fun putBoolean(key: String, value: Boolean) {
            values[key] = value
        }
    }

    @Test
    fun emptyStoreReturnsSpecDefaults() {
        val settings = PeelSettings(FakeStore())
        assertFalse("默认不静音（首次进入要能听见反馈）", settings.soundMuted())
        assertTrue("默认开震动", settings.hapticsEnabled())
    }

    @Test
    fun valuesSurviveRestart() {
        val store = FakeStore()
        PeelSettings(store).apply {
            setSoundMuted(true)
            setHapticsEnabled(false)
        }
        // 用同一个 store 新建一个实例 = 杀进程重开后重新读盘
        val reopened = PeelSettings(store)
        assertTrue("静音必须保留", reopened.soundMuted())
        assertFalse("关震动必须保留", reopened.hapticsEnabled())
        assertTrue("落盘键名必须是 soundMuted", store.values.containsKey(PeelSettings.KEY_SOUND_MUTED))
        assertTrue(
            "落盘键名必须是 hapticsEnabled",
            store.values.containsKey(PeelSettings.KEY_HAPTICS_ENABLED),
        )
    }

    @Test
    fun togglesAreIndependent() {
        val store = FakeStore()
        val settings = PeelSettings(store)

        settings.setSoundMuted(true)
        assertTrue(settings.soundMuted())
        assertTrue("改静音不得影响震动开关", settings.hapticsEnabled())

        settings.setHapticsEnabled(false)
        assertTrue("改震动不得影响静音开关", settings.soundMuted())
        assertFalse(settings.hapticsEnabled())

        // 再改回默认值，两个键各写各的
        settings.setSoundMuted(false)
        assertFalse(settings.soundMuted())
        assertFalse(settings.hapticsEnabled())
        assertTrue("store 里只应有这两个键", store.values.size <= 2)
    }

    @Test
    fun settersReturnTheAppliedValue() {
        val settings = PeelSettings(FakeStore())
        assertTrue(settings.setSoundMuted(true))
        assertFalse(settings.setHapticsEnabled(false))
    }
}
