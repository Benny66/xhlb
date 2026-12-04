package com.carrot.peeler.ui

import android.content.Context

/**
 * [PeelStatsStore] 的 Android 实现：`SharedPreferences`（私有、无备份，与 manifest 的
 * `allowBackup=false` 一致）。
 *
 * **为什么用 `commit()` 而不是 `apply()`**：计数只在换根时写一次（≥1s 一次），代价是几毫秒；
 * 而验收要求「杀进程重开后累计数保留」——`apply()` 的落盘是异步的，进程被
 * `am force-stop` 之后可能丢掉最后一次写入。
 */
class SharedPrefsPeelStatsStore(context: Context) : PeelStatsStore {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun getInt(key: String, fallback: Int): Int = prefs.getInt(key, fallback)

    override fun putInt(key: String, value: Int) {
        prefs.edit().putInt(key, value).commit()
    }

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).commit()
    }

    private companion object {
        const val PREFS_NAME = "peel_stats"
    }
}
