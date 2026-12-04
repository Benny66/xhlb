package com.carrot.peeler

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.util.Log
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import com.carrot.peeler.ui.PeelCounts
import com.carrot.peeler.ui.PeelHud
import com.carrot.peeler.ui.PeelSettings
import com.carrot.peeler.ui.PeelStats
import com.carrot.peeler.ui.SharedPrefsPeelSettingsStore
import com.carrot.peeler.ui.SharedPrefsPeelStatsStore

/**
 * 唯一的 Activity：全屏沉浸 + [CarrotGlView] 在底层 + [PeelHud] 叠在上层右上角。
 *
 * `GLSurfaceView` 的 surface 在窗口**之后**，普通 View 直接叠放就能盖在画面上，
 * 不需要 `setZOrderMediaOverlay`。HUD 容器透明、右对齐、只有三行，避开屏幕中央的胡萝卜主体。
 *
 * 计数（今日 / 累计）走 [PeelStats]：换根回调只有一处（`onRootChanged`），自动与手动换根
 * 都经过它，因此一根只 +1 一次。
 *
 * 两个开关（静音 / 震动）走 [PeelSettings]（`peel_settings`，`commit()`）：启动时读一次并应用到
 * `view`，点击后先落盘再应用，因此「显示的文案」与「实际生效值」永远一致。
 */
class MainActivity : Activity() {

    private lateinit var carrotView: CarrotGlView
    private lateinit var hud: PeelHud
    private lateinit var stats: PeelStats
    private lateinit var settings: PeelSettings

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        carrotView = CarrotGlView(this)
        hud = PeelHud(this)
        stats = PeelStats(SharedPrefsPeelStatsStore(this)) {
            PeelStats.localDate(System.currentTimeMillis())
        }
        settings = PeelSettings(SharedPrefsPeelSettingsStore(this))

        // FrameLayout：GL 在底层，HUD 叠在右上角
        val root = FrameLayout(this)
        root.addView(
            carrotView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        root.addView(
            hud,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END,
            ).apply {
                topMargin = dp(HUD_TOP_MARGIN_DP)
                rightMargin = dp(HUD_END_MARGIN_DP)
            },
        )
        setContentView(root)

        // 三块内容与两条回调接线
        hud.setProgress(0)
        renderCounts()
        hud.onAdvanceClick = { carrotView.requestAdvance() }
        // 两个开关：先落盘再应用（顺序不能反——否则写盘失败时显示值与生效值会分叉）
        hud.onSoundMutedToggle = { muted ->
            settings.setSoundMuted(muted)
            applySettings()
        }
        hud.onHapticsToggle = { enabled ->
            settings.setHapticsEnabled(enabled)
            applySettings()
        }
        carrotView.onProgressChanged = { percent -> hud.setProgress(percent) }
        carrotView.onRootChanged = {
            hud.setProgress(0)
            renderCounts(stats.increment())
        }
        applySettings()
    }

    override fun onResume() {
        super.onResume()
        applyImmersiveMode()
        carrotView.onResume()
        // 可能跨天了：重新读一次（今日归零由 PeelStats 自己处理）
        renderCounts()
        applySettings()
    }

    override fun onPause() {
        carrotView.onPause()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveMode()
    }

    private fun renderCounts(counts: PeelCounts = stats.read()) {
        hud.setCounts(counts.today, counts.total)
    }

    /**
     * 读一次设置并应用到 HUD 与 View（启动、切换开关、`onResume` 各调一次）。
     *
     * 日志一行 `settings sound=… haptics=…`（1 = 静音 / 开震动），验收脚本据此判开关是否生效。
     */
    private fun applySettings() {
        val muted = settings.soundMuted()
        val hapticsOn = settings.hapticsEnabled()
        hud.setSoundMuted(muted)
        hud.setHapticsEnabled(hapticsOn)
        carrotView.setSoundMuted(muted)
        carrotView.setHapticsEnabled(hapticsOn)
        Log.d(TAG, "settings sound=${if (muted) 1 else 0} haptics=${if (hapticsOn) 1 else 0}")
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun applyImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val controller = window.insetsController ?: return
            controller.hide(WindowInsets.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
    }

    private companion object {
        const val TAG = "PEEL"

        /** HUD 距屏幕顶端的边距（沉浸模式下没有状态栏，40dp 够避开圆角/摄像头挖孔）。 */
        const val HUD_TOP_MARGIN_DP = 40

        /** HUD 距屏幕右侧的边距。 */
        const val HUD_END_MARGIN_DP = 14
    }
}
