package com.carrot.peeler.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import com.carrot.peeler.peel.PeelTuning
import kotlin.math.roundToInt

/**
 * 右上角的 HUD：**进度百分比** / **「换一根」** / **统计行** / **静音开关** / **震动开关**
 * （spec「界面显示削皮进度与换根入口」+「声音与震动开关（独立、持久化）」）。
 *
 * 三条约束：
 * 1. **不压住胡萝卜主体**：胡萝卜占屏幕中央约 70% 高度（顶端起于约 15% 屏高），所以整块 HUD
 *    右对齐贴在顶部、纵向五行（进度 / 换一根 / 统计 / 静音 / 震动）；宽度 `wrap_content`
 *    （约 140dp），横向不越过屏幕中线。
 * 2. **透明底**：`GLSurfaceView` 的画面就在下面，容器不能有不透明底板；只有「换一根」按钮
 *    自己带一层半透明白底 + 细描边，保证在深色渐变背景上可读。
 * 3. **纯 framework**：项目零 androidx / Material 依赖，所以按钮用可点击的 `TextView` 手搓
 *    （`Button` 的默认样式会带主题色块，和 HUD 的玻璃感不搭）。
 *
 * 本类只管显示与点击回调；换根的实际转场在 [com.carrot.peeler.CarrotGlView.requestAdvance]。
 */
class PeelHud(context: Context) : LinearLayout(context) {

    /** 「换一根」被点击。由 `MainActivity` 接到 `CarrotGlView.requestAdvance()`。 */
    var onAdvanceClick: (() -> Unit)? = null

    /**
     * 静音开关被点击（参数是**切换后**的新值）。由 `MainActivity` 落盘并应用到 View。
     *
     * 回调只报新值、不改自己的状态：状态由 [setSoundMuted] 统一设置，保证「显示值」与
     * 「实际生效值」永远来自同一处（否则落盘失败时会出现 HUD 显示开、实际没静音）。
     */
    var onSoundMutedToggle: ((Boolean) -> Unit)? = null

    /** 震动开关被点击（参数是切换后的新值）。 */
    var onHapticsToggle: ((Boolean) -> Unit)? = null

    private val progressText = TextView(context)
    private val advanceButton = TextView(context)
    private val statsText = TextView(context)
    private val soundToggle = TextView(context)
    private val hapticsToggle = TextView(context)

    private var soundMuted = PeelSettings.DEFAULT_SOUND_MUTED
    private var hapticsEnabled = PeelSettings.DEFAULT_HAPTICS_ENABLED

    init {
        orientation = VERTICAL
        gravity = Gravity.END
        isClickable = false
        // 容器本身不吃触摸：空白处（不是按钮的地方）的拖动必须继续传给下层 GLSurfaceView 削皮

        progressText.apply {
            styleText(this, 22f, bold = true)
            gravity = Gravity.END
            text = progressLabel(0)
        }

        advanceButton.apply {
            styleText(this, 15f, bold = false)
            gravity = Gravity.CENTER
            text = ADVANCE_LABEL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18f)
                setColor(0x2EFFFFFF)
                setStroke(dp(1f).toInt(), 0x66FFFFFF)
            }
            setPadding(dp(18f).toInt(), dp(9f).toInt(), dp(18f).toInt(), dp(9f).toInt())
            isClickable = true
            isFocusable = true
            setOnClickListener { onAdvanceClick?.invoke() }
        }

        statsText.apply {
            styleText(this, 13f, bold = false)
            gravity = Gravity.END
            text = countsLabel(0, 0)
        }

        addView(progressText)
        addView(
            advanceButton,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8f).toInt()
            },
        )
        addView(
            statsText,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f).toInt()
            },
        )

        styleToggle(soundToggle)
        styleToggle(hapticsToggle)
        soundToggle.setOnClickListener { onSoundMutedToggle?.invoke(!soundMuted) }
        hapticsToggle.setOnClickListener { onHapticsToggle?.invoke(!hapticsEnabled) }
        addView(soundToggle, wrapWithMargin(topMarginDp = 10f))
        addView(hapticsToggle, wrapWithMargin(topMarginDp = 6f))

        // 初始文案用代码里的默认值；真正的状态由 MainActivity 读盘后经 set* 推下来
        setSoundMuted(soundMuted)
        setHapticsEnabled(hapticsEnabled)
    }

    /** 静音开关的显示状态（`true` = 已静音）。 */
    fun setSoundMuted(muted: Boolean) {
        soundMuted = muted
        applyToggleStyle(soundToggle, active = muted, label = soundLabel(muted))
    }

    /** 震动开关的显示状态（`true` = 开震动）。 */
    fun setHapticsEnabled(enabled: Boolean) {
        hapticsEnabled = enabled
        applyToggleStyle(hapticsToggle, active = enabled, label = hapticsLabel(enabled))
    }

    private fun wrapWithMargin(topMarginDp: Float): LayoutParams =
        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(topMarginDp).toInt()
        }

    /** 与「换一根」同一套描边样式，只是更小；选中态换更亮的底色（design D9）。 */
    private fun styleToggle(view: TextView) {
        styleText(view, 13f, bold = false)
        view.gravity = Gravity.CENTER
        view.isClickable = true
        view.isFocusable = true
        view.setPadding(dp(14f).toInt(), dp(6f).toInt(), dp(14f).toInt(), dp(6f).toInt())
        view.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14f)
            setColor(TOGGLE_BACKGROUND_IDLE)
            setStroke(dp(1f).toInt(), 0x66FFFFFF)
        }
    }

    private fun applyToggleStyle(view: TextView, active: Boolean, label: String) {
        view.text = label
        (view.background as? GradientDrawable)?.setColor(
            if (active) TOGGLE_BACKGROUND_ACTIVE else TOGGLE_BACKGROUND_IDLE,
        )
    }

    /** 进度（0–100）。只在整数百分比变化时被调用（见 `CarrotGlView.publishProgress`）。 */
    fun setProgress(percent: Int) {
        progressText.text = progressLabel(percent.coerceIn(0, 100))
    }

    /** 统计行：`今天 6 根 · 累计 23 根`。 */
    fun setCounts(today: Int, total: Int) {
        statsText.text = countsLabel(today.coerceAtLeast(0), total.coerceAtLeast(0))
    }

    private fun styleText(view: TextView, sizeSp: Float, bold: Boolean) {
        view.setTextColor(Color.WHITE)
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        if (bold) view.setTypeface(view.typeface, Typeface.BOLD)
        // 背景是深色渐变 + 暗角、右上角却偏亮（暗角只压四角），纯白字靠一层投影才站得住：
        // 投影给足半径与不透明度，比加底板更安全 —— 底板会把 HUD 的下沿推到胡萝卜肩部。
        view.setShadowLayer(dp(6f), 0f, dp(1.5f), 0xCC000000.toInt())
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    companion object {
        const val ADVANCE_LABEL = "换一根"

        /** 开关的两种底色（design D9：选中态 `0x2EFFFFFF` → `0x66FFFFFF`）。 */
        const val TOGGLE_BACKGROUND_IDLE = 0x2EFFFFFF
        const val TOGGLE_BACKGROUND_ACTIVE = 0x66FFFFFF

        /** 静音开关文案（spec：`静音：开` 表示**已静音**）。 */
        fun soundLabel(muted: Boolean): String = if (muted) "静音：开" else "静音：关"

        /** 震动开关文案。 */
        fun hapticsLabel(enabled: Boolean): String = if (enabled) "震动：开" else "震动：关"

        /** 进度文案（spec 的例子就是 `削皮 42%`）。 */
        fun progressLabel(percent: Int): String = "削皮 $percent%"

        /** 统计行文案（spec：`今天 6 根 · 累计 23 根`）。 */
        fun countsLabel(today: Int, total: Int): String = "今天 $today 根 · 累计 $total 根"

        /**
         * 覆盖率 → 显示百分比：`min(100, round(coverage / COVERAGE_COMPLETE × 100))`，
         * **未达到完成阈值时封顶 99**。
         *
         * **归一化的口径**：完成判定看的是 `coverage ≥ COVERAGE_COMPLETE`，本函数与它共用
         * 同一个常量，所以「显示 100%」与「触发换根」在数学上是同一件事。
         *
         * 当前 `COVERAGE_COMPLETE = 1.0`（用户口径：必须削到 100% 才能换根），于是归一化退化成
         * 恒等映射，`100` 这个读数的含义精确地是「侧面带 184320 个 texel 全都被削过、画面上
         * 再也没有橘皮」。**为什么不许把这个分母悄悄调小**：分母就是换根阈值，调小等于
         * 「还有皮也算削完」，正是用户否掉的观感。
         *
         * **为什么还要封顶 99**：`round` 在 99.5% 处就进位到 100，而那时 `coverage` 还没到
         * 阈值 —— 这一小段窗口里 HUD 会显示「削皮 100%」却不换根。封顶之后
         * **100 这一个读数只可能出现在 `coverage ≥ COVERAGE_COMPLETE` 的帧上**，
         * 「显示 100%」与「触发换根」严格同帧。
         *
         * 扇区项（[worstSector]）：`coverage = 1.0` 时每一面必然也是 1.0，所以这一项在
         * 1.0 阈值下恒被满足，只是一个防回退的兜底——**它的存在不会让 100% 显示不出来**。
         */
        fun progressPercent(coverage: Float, worstSector: Float = 1f): Int {
            if (!coverage.isFinite() || coverage <= 0f) return 0
            // 显示口径：**按面积走**，但「还有一面没削到」时封顶 99。
            // 取 min(面积进度, 扇区进度) 会让「只削了正面」时直接显示 0% —— 玩家明明削掉了
            // 四成面积却看到 0，会以为坏了。封顶 99 既如实反映进度，又不会在没削全时谎报 100。
            val byArea = coverage / PeelTuning.COVERAGE_COMPLETE
            val bySector = if (worstSector.isFinite()) {
                worstSector / PeelTuning.SECTOR_MIN_COVERAGE
            } else {
                1f
            }
            if (byArea >= 1f && bySector >= 1f) return 100
            return (byArea * 100f).roundToInt().coerceIn(0, 99)
        }
    }
}
