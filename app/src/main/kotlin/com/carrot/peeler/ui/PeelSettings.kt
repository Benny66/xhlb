package com.carrot.peeler.ui

/**
 * 两个独立开关的纯逻辑（design D9 / spec「声音与震动开关（独立、持久化）」）。
 *
 * ```
 * KEY_SOUND_MUTED     = "soundMuted"       默认 false（首次进入应当听得见反馈）
 * KEY_HAPTICS_ENABLED = "hapticsEnabled"   默认 true
 * ```
 *
 * **为什么另开一个 store 而不是扩 [PeelStatsStore]**：`PeelStatsStore` 只有 int / string，
 * 且 `PeelStats` 的语义是「根数计数」——把布尔开关塞进去会让跨天归零逻辑与开关读写搅在一起。
 * 这里仍是同一套 `SharedPreferences` + `commit()` 机制（spec 要求「同一套机制」，不是同一个文件）。
 *
 * **纯 Kotlin（不 import 任何 `android.*`）**：存储从构造参数注入，`PeelSettingsTest`
 * 在 plain JVM 里用内存实现跑绿即为「无 Android 依赖」的证明。
 */
class PeelSettings(private val store: PeelSettingsStore) {

    /** 是否全局静音。 */
    fun soundMuted(): Boolean = store.getBoolean(KEY_SOUND_MUTED, DEFAULT_SOUND_MUTED)

    /** 设置静音并把状态落盘（`commit()`，一次点击写一次）。 */
    fun setSoundMuted(muted: Boolean): Boolean {
        store.putBoolean(KEY_SOUND_MUTED, muted)
        return muted
    }

    /** 震动是否开启。 */
    fun hapticsEnabled(): Boolean = store.getBoolean(KEY_HAPTICS_ENABLED, DEFAULT_HAPTICS_ENABLED)

    /** 设置震动开关并把状态落盘。 */
    fun setHapticsEnabled(enabled: Boolean): Boolean {
        store.putBoolean(KEY_HAPTICS_ENABLED, enabled)
        return enabled
    }

    companion object {
        const val KEY_SOUND_MUTED = "soundMuted"
        const val KEY_HAPTICS_ENABLED = "hapticsEnabled"

        /** 默认「不静音」：首次进入要能听见削皮反馈，否则会以为坏了。 */
        const val DEFAULT_SOUND_MUTED = false

        /** 默认「开震动」。 */
        const val DEFAULT_HAPTICS_ENABLED = true
    }
}

/**
 * 开关持久化的最小后端：只用到两个布尔键。
 *
 * 抽成接口的唯一目的：让 [PeelSettings] 的默认值 / 落盘语义能在 plain JVM 单测里注入内存实现。
 */
interface PeelSettingsStore {
    fun getBoolean(key: String, fallback: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
}
