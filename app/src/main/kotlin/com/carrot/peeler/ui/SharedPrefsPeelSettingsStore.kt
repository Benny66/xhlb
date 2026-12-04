package com.carrot.peeler.ui

import android.content.Context

/**
 * [PeelSettingsStore] 的 Android 实现（`peel_settings`，与 `peel_stats` 同一套
 * `SharedPreferences` + `commit()` 机制）。
 *
 * **为什么用 `commit()` 而不是 `apply()`**：开关是「点了就要算数」的东西——用 `apply()` 时
 * 进程被 `am force-stop` 掉可能丢掉最后一次写入，验收「重启后保持」就会偶发翻红。
 * 一次点击只写一次，几毫秒的代价可以接受。
 */
class SharedPrefsPeelSettingsStore(context: Context) : PeelSettingsStore {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun getBoolean(key: String, fallback: Boolean): Boolean =
        prefs.getBoolean(key, fallback)

    override fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).commit()
    }

    private companion object {
        const val PREFS_NAME = "peel_settings"
    }
}
