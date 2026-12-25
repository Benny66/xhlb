package com.carrot.peeler.peel

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

/**
 * **100% 可达性**的量化单测（`COVERAGE_COMPLETE = 1.0` 能不能真的啃下来）。
 *
 * 为什么需要这一组用例：`COVERAGE_COMPLETE` 是「显示 100%」与「自动换根」共用的阈值。
 * 把它设成 1.0 只有在「玩家按正常节奏划就能让**每一个**侧面带 texel 都累加到
 * [PeelTuning.CELL_PEELED_THRESHOLD]」时才成立；否则就是「永远削不完」的死局。
 * 这是**实测问题、不是推理问题**：笔刷外缘单次只有 `(1−d)^BRUSH_FALLOFF_EXPONENT ×
 * BRUSH_STRENGTH × peelGain` 的增益，边缘 texel 靠笔刷横向重复而不是纵向重复才涨得上去，
 * 所以必须真的把「玩家怎么划」跑一遍。
 *
 * 两条协议（都走 `camera.pick → PeelEngine.applyStroke → PeelMask.stamp` 的真实链路，
 * 任何「直接在 uv 上盖章」的捷径都会绕开被验证的接线）：
 *
 * 1. [realisticSweepSaturation]：**正常玩法**。每遍在正面横向铺 [STROKES_PER_PASS] 条
 *    纵向划动（手指从上划到下），每遍自转 [ROT_STEP_DEG]；24 遍 = 一整圈，
 *    与真机验收协议「6 行 × 24 遍」同一量级。输出 N = 1/2/3/5/8/…/24 的覆盖率曲线。
 * 2. [denseLatticeSaturation]：**理想上界**。绕圈每 6° 一列 × 每 0.02v 一行落单点笔刷，
 *    用来判定「有没有 texel 在几何上永远够不到」（协议再密也上不去就是结构性问题，
 *    不是玩家手法问题）。
 *
 * 硬度固定 1.0（最坏情况，`peelGain = 0.70`）：既是几何可达性的下界，也顺手省掉
 * `NoduleField.weight` 的四核 sin/cos，跑得动。
 *
 * **本模型偏乐观，真机数据以 `PeelTuning.COVERAGE_COMPLETE` 的注释为准**：真机上「只用单一
 * 方向、固定几个落笔位置」的划法会卡在 0.996–0.998（最后几百个 texel 只在笔刷外缘被扫到），
 * 必须换方向（斜划 / 横划）才能到 184320/184320。单测里三向固定落笔的协议比真人手更整齐，
 * 所以这里能给到 100%，而真机需要更多刀。
 */
class PeelReachabilityTest {

    private val viewportWidth = 1080f
    private val viewportHeight = 1920f
    private val deviceDensity = 2.75f

    private val camera = CarrotCamera(viewportWidth.toInt(), viewportHeight.toInt())

    /** 探针笔画长度（px）：见 `stampAtFrontPoint` 的说明。 */
    private val PROBE_PX = 0.5f
    private val pose = CarrotPose()

    /** 正常玩法：每遍在正面横向铺开的纵向划动条数。 */
    private val STROKES_PER_PASS = 5

    /** 每遍之间的自转角：24 遍走完一圈（真机验收协议「24 遍」同口径）。 */
    private val ROT_STEP_DEG = 360f / 24f

    /** 曲线要报告（并断言）的遍数。 */
    private val REPORT_AT = intArrayOf(1, 2, 3, 5, 8, 12, 16, 20, 24)

    /** 横划协议每遍的行数（真机验收协议是 6 行）。 */
    private val ROWS_PER_PASS = 6

    private fun newEngine(): PeelEngine {
        val engine = PeelEngine(20240501L)
        engine.onViewportChanged(viewportWidth, viewportHeight, deviceDensity)
        return engine
    }

    // --------------------------------------------------------------- 几何辅助

    /** 某个 v 的环在屏幕上的 `[minX, maxX, py]`。 */
    private fun ringExtent(spun: CarrotPose, v: Float): FloatArray {
        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var py = 0f
        var k = 0
        while (k < 72) {
            val point = CarrotGeometry.surfacePoint(v, k * 5f)
            val screen = camera.project(spun, point.x, point.y, point.z)
            minX = min(minX, screen[0])
            maxX = max(maxX, screen[0])
            py = screen[1]
            k++
        }
        return floatArrayOf(minX, maxX, py)
    }

    /** 柱身纵向起止的屏幕纵坐标（顶端 / 末端）。 */
    private fun bodyTopPy(spun: CarrotPose): Float = ringExtent(spun, 0.01f)[2]

    private fun bodyBottomPy(spun: CarrotPose): Float = ringExtent(spun, 0.99f)[2]

    /**
     * 一遍 = 在正面横向 [STROKES_PER_PASS] 个位置各做一次**纵向划动**（上 → 下）。
     *
     * 横向位置取整圈屏幕范围（[ringExtent] 在 v = 0.5 处）的 `(k + 0.5) / n`：
     * 手指始终落在轮廓内，锥度让上端 / 末端较窄的地方自然落空（那里本来就要靠自转补）。
     */
    private fun sweepOnce(engine: PeelEngine, spun: CarrotPose): Int {
        val extent = ringExtent(spun, 0.5f)
        val inset = 2f
        val xFrom = extent[0] + inset
        val xTo = extent[1] - inset
        val pyTop = bodyTopPy(spun)
        val pyBottom = bodyBottomPy(spun)
        var k = 0
        while (k < STROKES_PER_PASS) {
            val x = xFrom + (xTo - xFrom) * (k + 0.5f) / STROKES_PER_PASS
            engine.applyStroke(camera, spun, x, pyTop, x, pyBottom)
            k++
        }
        return STROKES_PER_PASS
    }

    // ------------------------------------------------------------------ 协议 1

    /**
     * 正常玩法的覆盖率饱和曲线。
     *
     * 断言：走满 24 遍（一整圈）后覆盖率必须达到 [PeelTuning.COVERAGE_COMPLETE]。
     * 若这条红了，说明 100% 在当前笔刷口径下不可达 —— 此时**先调 `BRUSH_FALLOFF_EXPONENT` /
     * `BRUSH_STRENGTH` 把边缘增益抬起来**，MUST NOT 反过来把 `COVERAGE_COMPLETE` 调回 0.96。
     */
    @Test
    fun realisticSweepSaturation() {
        val engine = newEngine()
        val curve = StringBuilder()
        val maxPass = REPORT_AT.max()
        var reachedAt = -1
        try {
            NoduleField.hardnessOverrideForTest = 1f
            var pass = 1
            while (pass <= maxPass) {
                val spun = pose.copy(rotationDeg = (pass - 1) * ROT_STEP_DEG)
                sweepOnce(engine, spun)
                curve.append("$pass:${engine.peeledCellCount} ")
                if (pass in REPORT_AT) {
                    curve.append("(N=$pass cov=${fmt(engine.coverage)}) ")
                }
                if (reachedAt < 0 && engine.coverage >= PeelTuning.COVERAGE_COMPLETE) {
                    reachedAt = pass
                }
                pass++
            }
        } finally {
            NoduleField.hardnessOverrideForTest = -1f
        }
        println(
            "[reachability] 正常玩法（每遍 $STROKES_PER_PASS 刀、自转 $ROT_STEP_DEG°/遍）" +
                "COVERAGE_COMPLETE=${PeelTuning.COVERAGE_COMPLETE} 分母=${PeelMask.BAND_TEXEL_COUNT}\n" +
                "$curve\n达标遍数=$reachedAt 刀数=${reachedAt * STROKES_PER_PASS}",
        )
        assertTrue(
            "正常玩法走满 $maxPass 遍只削到 ${engine.coverage}（< ${PeelTuning.COVERAGE_COMPLETE}）：" +
                "100% 不可达，边缘笔刷增益不够",
            engine.coverage >= PeelTuning.COVERAGE_COMPLETE,
        )
    }

    // ------------------------------------------------------------------ 协议 3

    /**
     * **真机同款横划协议**：每遍 [ROWS_PER_PASS] 行横向来回、每遍自转 [ROT_STEP_DEG]°，
     * 24 遍走完一圈（= 真机验收用的「6 行 × 24 遍」，共 144 刀）。
     *
     * 单独留一条的原因：横划与竖划的 u 采样密度差别很大。横划在轮廓附近 `x = R·sin θ`
     * 的映射会把横向 16.5px 折算成很大的 `Δu`（θ≈88° 时约 100°），于是「每一笔横划一次
     * 盖满正面」这句话在**轮廓附近其实不成立**，那里的 texel 只能等到自转把它转到正面中心。
     * 实测：横划比竖划**多要 2 遍**才满（第 17 遍 / 102 刀 vs 第 18 遍 / 90 刀——横划每遍
     * 刀数更多），而且第 16 遍时卡在 99.81%（184320 里差 342 个 texel），那 342 个就是轮廓列。
     *
     * 真机历史上「6 行 × 24 遍」三次实测停在 0.969 / 0.931 / 0.941：本用例证明**那不是
     * 几何不可达**（理想执行下同一协议能到 184320/184320），而是最后一段需要的遍数比
     * 当时给的多、且真机手法比模型更糙。
     *
     * **真机已复验（不是待验）**：按 `tools/peel-100pct-device.sh` 的协议（每 10 刀 = 6 刀竖划
     * + 4 刀斜划）实测 **0 → 100% 约 110–150 刀**：约 80 刀到 99.9x%，再补横划盖掉最后几百个
     * texel。到 100% 时 `advance=auto` 与 `maskhist [0.50,1]=184320` 同帧出现，HUD 显示
     * `削皮 100%`，截图**整根纯果肉、没有一处橘块**。也就是说「卡在 0.99x」只是刀数不够，
     * 不是几何死区 —— 本模型与真机结论一致。
     */
    @Test
    fun horizontalSweepSaturation() {
        val engine = newEngine()
        val curve = StringBuilder()
        var reachedAt = -1
        try {
            NoduleField.hardnessOverrideForTest = 1f
            var pass = 1
            while (pass <= REPORT_AT.max()) {
                val spun = pose.copy(rotationDeg = (pass - 1) * ROT_STEP_DEG)
                sweepRowsOnce(engine, spun)
                curve.append("$pass:${engine.peeledCellCount} ")
                if (pass in REPORT_AT) {
                    curve.append("(N=$pass cov=${fmt(engine.coverage)}) ")
                }
                if (reachedAt < 0 && engine.coverage >= PeelTuning.COVERAGE_COMPLETE) {
                    reachedAt = pass
                }
                pass++
            }
        } finally {
            NoduleField.hardnessOverrideForTest = -1f
        }
        println(
            "[reachability] 横划协议（每遍 $ROWS_PER_PASS 行来回、自转 $ROT_STEP_DEG°/遍）\n$curve\n" +
                "达标遍数=$reachedAt（合计 ${reachedAt * ROWS_PER_PASS} 刀）",
        )
        assertTrue(
            "横划协议走满 ${REPORT_AT.max()} 遍只到 ${engine.coverage}",
            engine.coverage >= PeelTuning.COVERAGE_COMPLETE,
        )
    }

    /** 一遍横划：在 [ROWS_PER_PASS] 个 v 高度上各横着来回一次。 */
    private fun sweepRowsOnce(engine: PeelEngine, spun: CarrotPose) {
        val inset = 3f
        var row = 0
        while (row < ROWS_PER_PASS) {
            val v = 0.06f + row * (0.88f / (ROWS_PER_PASS - 1))
            val extent = ringExtent(spun, v)
            val py = extent[2]
            engine.applyStroke(camera, spun, extent[0] + inset, py, extent[1] - inset, py)
            engine.applyStroke(camera, spun, extent[1] - inset, py, extent[0] + inset, py)
            row++
        }
    }

    // ------------------------------------------------------------------ 协议 2

    /**
     * 理想上界：绕圈每 6° 一列 × 每 0.02v 一行的单点笔刷，跑 3 遍。
     *
     * 这条只回答一个问题：**有没有 texel 在几何上永远够不到**。协议已经密到笔刷横向
     * 重叠 6 倍以上，若还有 texel 上不去 1.0，那就是结构性的（例如轮廓外推、锥度过窄处），
     * 玩家手法再好也没用。
     */
    @Test
    fun denseLatticeSaturation() {
        val engine = newEngine()
        val curve = StringBuilder()
        try {
            NoduleField.hardnessOverrideForTest = 1f
            var pass = 1
            while (pass <= 3) {
                var rotation = 0f
                while (rotation < 360f) {
                    val spun = pose.copy(rotationDeg = rotation)
                    var v = 0.01f
                    while (v <= 0.99f) {
                        stampAtFrontPoint(engine, spun, v)
                        v += 0.02f
                    }
                    rotation += 6f
                }
                curve.append("pass=$pass cov=${fmt(engine.coverage)} ")
                pass++
            }
        } finally {
            NoduleField.hardnessOverrideForTest = -1f
        }
        println("[reachability] 理想稠密协议\n$curve")
        assertTrue(
            "稠密协议 3 遍只到 ${engine.coverage}：存在永远够不到的 texel",
            engine.coverage >= PeelTuning.COVERAGE_COMPLETE,
        )
    }

    /** 在「该 v 处的正面中心点」落一个极短笔（1 个补点）。 */
    private fun stampAtFrontPoint(engine: PeelEngine, spun: CarrotPose, v: Float) {
        val point = CarrotGeometry.surfacePoint(v, 90f)
        val screen = camera.project(spun, point.x, point.y, point.z)
        // 笔画探针只挪 0.5px（`applyStroke` 忽略零长度段）：新资产尾尖 `v=0.99` 半径仅 0.069 ≈ 10px，
        // 探针若偏 3px（≈30% 半径）会把落点推到轮廓外/绕到另一侧，制造「网格探针漏洞」而不是真不可达。
        engine.applyStroke(camera, spun, screen[0], screen[1], screen[0] + PROBE_PX, screen[1])
    }

    private fun fmt(value: Float): String {
        val scaled = (value * 10000f).toInt()
        return "${scaled / 100}.${(scaled % 100).toString().padStart(2, '0')}%"
    }
}
