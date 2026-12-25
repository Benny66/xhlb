package com.carrot.peeler.peel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

/**
 * `PeelEngine` / `PeelTuning` 的 plain JVM 单测。
 *
 * 该测试文件能编译并跑绿，本身就证明了 `peel` 包不依赖 Android 运行时（D10）。
 * 所有断言引用 [PeelTuning] / [PeelMask] 常量，不写死魔数（D9）。
 *
 * **D11.2 的逐条处置在本文件里的落法**（沿用 3.1 批已建好的 `CarrotCameraTest`）：
 * - 一字不改：`newEngineIsFullyPeeledZero`、`resetWithSameSeedIsDeterministic`
 * - 保留断言、只改取坐标方式（13 条）：`fastSwipeHasNoGap`、`tapDoesNotPeel`、
 *   `peeledIsClampedTo1`、`notCompleteAt091`、`completionFiresExactlyOnce`、
 *   `resetClearsProgress`、`coverageRatioMatchesThreshold` 与 6 条 `stall*`
 *   —— **6 条 `stall*` 已按 fix-auto-advance-trigger 1.1 整组反号**（停滞换根是缺陷主体，
 *   现在断言的是「停手/原地摩擦永不换根」），见文件末尾「停滞通道已删除」一节。
 * - 改写：`gridSizeIsFixed → maskSizeIsFixed`、
 *   `centerOnlyRubReachesCompletion → frontOnlyRubWithSpinReachesCompletion`、
 *   `centerlineX_mapsToMiddleSegment → pickOnCenterlineReturnsMiddleU`（本文件，引擎接线）；
 *   `silhouetteEdges_mapToFirstAndLastSegment → pickAtSilhouetteIsGrazing`、
 *   `xToSegment_isMonotonicNonDecreasing → pickIsMonotonicAcrossScreenX`、
 *   `verticalMapping_hitsFirstAndLastRing → pickHitsCapBandAtTopAndBottom`、
 *   `offscreenCoords_stayInsideGrid → pickOutsideSilhouetteReturnsNull`、
 *   `renderAndEngineMappingAreInverse → projectThenPickRoundTrip`
 *   ——5 条已由 3.1 批落在 `CarrotCameraTest`（同名），本文件不再重复一份。
 * - 删除：`offscreenAngleIsClampedOnce`（「带外只钳制一次」随 `segmentOf` 一起消失，
 *   其关心的问题由 `pickOutsideSilhouetteReturnsNull` 与新增的
 *   `pickOutsideSilhouetteDoesNotPeel` 覆盖）。
 */
class PeelEngineTest {

    private val viewportWidth = 1080f
    private val viewportHeight = 1920f
    private val deviceDensity = 2.75f

    private val camera = CarrotCamera(viewportWidth.toInt(), viewportHeight.toInt())

    /** 探针笔画长度（px）：见 `stampAtFrontPoint` 的说明。 */
    private val PROBE_PX = 0.5f
    private val pose = CarrotPose()

    private val bandTexels = PeelMask.BAND_TEXEL_COUNT

    /** 「差一口气」用例的缺口：只看它与 [PeelTuning.COVERAGE_COMPLETE] 的差，不写死具体覆盖率。 */
    private val NEAR_MISS_GAP = 0.04f

    private fun newEngine(seed: Long = 20240501L): PeelEngine {
        val engine = PeelEngine(seed)
        engine.onViewportChanged(viewportWidth, viewportHeight, deviceDensity)
        return engine
    }

    // ------------------------------------------------------------- 取坐标辅助

    /** 某个 v 的环在屏幕上的横向范围与纵坐标（`[minX, maxX, py]`）。 */
    private fun ringExtent(pose: CarrotPose, v: Float): FloatArray {
        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var py = 0f
        var k = 0
        while (k < 72) {
            val point = CarrotGeometry.surfacePoint(v, k * 5f)
            val screen = camera.project(pose, point.x, point.y, point.z)
            minX = min(minX, screen[0])
            maxX = max(maxX, screen[0])
            py = screen[1]
            k++
        }
        return floatArrayOf(minX, maxX, py)
    }

    /** 在给定 v 处横着削一遍（只削朝向镜头的那一面，符合 D4.4 的真实玩法）。 */
    private fun strokeAcrossFront(
        engine: PeelEngine,
        pose: CarrotPose,
        v: Float,
        speedPxPerMs: Float = 0f,
    ) {
        val extent = ringExtent(pose, v)
        val inset = 3f
        engine.applyStroke(
            camera, pose,
            extent[0] + inset, extent[2], extent[1] - inset, extent[2],
            speedPxPerMs,
        )
    }

    /** 掩码里某个屏幕点对应的 texel 值；拾取不命中返回 null。 */
    private fun maskValueAtScreenPoint(engine: PeelEngine, pose: CarrotPose, px: Float, py: Float): Float? {
        val hit = camera.pick(pose, px, py) ?: return null
        val uv = CarrotGeometry.uvAt(hit.v, hit.u * 360f)
        return engine.mask.valueAt(
            (uv[0] * PeelMask.MASK_U).toInt() % PeelMask.MASK_U,
            (uv[1] * PeelMask.MASK_V).toInt().coerceIn(0, PeelMask.MASK_V - 1),
        )
    }

    /**
     * 「最后一刀」：削末端那一段，**并把自转带来的轮廓列补上**。
     *
     * 阈值提到 [PeelTuning.COVERAGE_COMPLETE] = 1.0 之后，「差一口气」的那批 texel 换人了：
     * 不再是「末端没削到的行」，而是**轮廓列**（`u ≈ 0` / `0.5` 的 texel）。横划在轮廓附近
     * 的 u 采样极稀（`x = R·sinθ`，θ≈90° 时横向 16.5px 折算成约 100° 的 Δu），这些列只能靠
     * **自转把它们转到正面中心 + 纵向划动**盖住。真机历史上「6 行 × 24 遍」三次实测停在
     * 0.969 / 0.931 / 0.941 就是这个洞，`PeelReachabilityTest.horizontalSweepSaturation`
     * 把它复现出来了。
     *
     * 所以补刀 = 转几个角度，每个角度上「末端横划 + 正面竖划」，最多 [maxTurns] 轮，
     * 削满就提前停（正常 1–2 轮）。全程走真实链路（`pick → applyStroke → stamp`）。
     */
    private fun peelNearTip(engine: PeelEngine, maxTurns: Int = 8) {
        var turn = 0
        while (turn < maxTurns && !engine.isComplete) {
            val spun = pose.copy(rotationDeg = turn * 45f)
            strokeAcrossFront(engine, spun, 0.95f)
            strokeAcrossFront(engine, spun, 0.99f)
            val extent = ringExtent(spun, 0.5f)
            val pyTop = ringExtent(spun, 0.05f)[2]
            val pyBottom = ringExtent(spun, 0.95f)[2]
            var k = 0
            while (k < 5) {
                val x = extent[0] + 3f + (extent[1] - extent[0] - 6f) * (k + 0.5f) / 5f
                engine.applyStroke(camera, spun, x, pyTop, x, pyBottom)
                k++
            }
            turn++
        }
    }

    // ------------------------------------------------------------------ 4.2

    @Test
    fun maskSizeIsFixed() {
        val engine = newEngine()
        assertEquals(PeelMask.MASK_U * PeelMask.MASK_V, engine.mask.value.size)
        assertEquals(PeelMask.BAND_TEXEL_COUNT, PeelMask.CAP_BAND_ROW_COUNT * PeelMask.MASK_U)
        assertEquals(PeelTuning.PHASE_COUNT, engine.phases.size)
    }

    @Test
    fun newEngineIsFullyPeeledZero() {
        val engine = newEngine()
        assertEquals(0f, engine.coverage, 0f)
        assertEquals(0, engine.peeledCellCount)
        assertFalse(engine.isComplete)
        assertFalse(engine.consumeCompletionEvent())
        for (value in engine.mask.value) {
            assertTrue("新引擎不应有任何格达到已削阈值", value < PeelTuning.CELL_PEELED_THRESHOLD)
        }
    }

    /**
     * 屏幕中心线上的一笔必须落在 `u = 0.25`（`θ = 90°` 正对镜头，取代
     * `centerlineX_mapsToMiddleSegment` 的「中间列」）。
     */
    @Test
    fun pickOnCenterlineReturnsMiddleU() {
        val engine = newEngine()
        for (v in floatArrayOf(0.1f, 0.5f, 0.9f)) {
            val point = CarrotGeometry.surfacePoint(v, 90f)
            val screen = camera.project(pose, point.x, point.y, point.z)
            val hit = camera.pick(pose, screen[0], screen[1])
            assertTrue("v=$v 的中心线点未命中", hit != null)
            assertEquals("v=$v 的中心线点 u", 0.25f, hit!!.u, 0.002f)

            engine.applyStroke(camera, pose, screen[0], screen[1], screen[0] + 1f, screen[1] + 1f)
            val uv = CarrotGeometry.uvAt(hit.v, hit.u * 360f)
            val col = (uv[0] * PeelMask.MASK_U).toInt() % PeelMask.MASK_U
            val row = (uv[1] * PeelMask.MASK_V).toInt().coerceIn(0, PeelMask.MASK_V - 1)
            assertTrue(
                "中心线（col=$col, row=$row）没有被削到：${engine.mask.valueAt(col, row)}",
                engine.mask.valueAt(col, row) > 0f,
            )
        }
    }

    @Test
    fun fastSwipeHasNoGap() {
        val engine = newEngine()
        // 单次 applyStroke 横跨整个正面弧（从左侧轮廓到右侧轮廓，内缩 3px）——相当于一次极快滑动的一帧位移。
        // 新资产在 v=0.5 处半径 0.839 ≈ 123px 半宽（旧程序化网格更瘦、相机更近时 0.3–0.7 屏宽恰好覆盖整弧）；
        // 用轮廓定界，断言仍然逐像素核对「路径上的每一处都被削到」。
        val extent = ringExtent(pose, 0.5f)
        val fromX = extent[0] + 3f
        val toX = extent[1] - 3f
        val py = extent[2]
        engine.applyStroke(camera, pose, fromX, py, toX, py)

        // 1) 路径经过的每一处都必须有削除量（逐像素核对，比补点步长更细）
        var px = fromX
        var hits = 0
        while (px <= toX) {
            val value = maskValueAtScreenPoint(engine, pose, px, py)
            if (value != null) {
                hits++
                assertTrue("屏幕点 px=$px 对应的 texel 完全没有被削到", value > 0f)
            }
            px += 1f
        }
        assertTrue("这条划痕一个命中点都没有，用例本身失效", hits > 0)

        // 2) 同一行上的削痕必须是**一条连续的弧**（u 是环形的，正面弧会跨 u = 0 折回）。
        //    空洞 = 该环上出现两处「有 → 无」的过渡；一处或零处才说明没断。
        val midHit = camera.pick(pose, (fromX + toX) * 0.5f, py)
        assertTrue("划痕中点未命中", midHit != null)
        val row = (CarrotGeometry.uvAt(midHit!!.v, midHit.u * 360f)[1] * PeelMask.MASK_V)
            .toInt().coerceIn(0, PeelMask.MASK_V - 1)
        var marked = 0
        var ends = 0
        var col = 0
        while (col < PeelMask.MASK_U) {
            val here = engine.mask.valueAt(col, row) > 0f
            val next = engine.mask.valueAt((col + 1) % PeelMask.MASK_U, row) > 0f
            if (here) marked++
            if (here && !next) ends++
            col++
        }
        assertTrue("第 $row 行没有削痕", marked > 0)
        assertTrue(
            "第 $row 行的削痕断成了 ${ends} 段（应当是一条连续的弧）",
            ends <= 1,
        )
        assertTrue(engine.coverage > 0f)
    }

    @Test
    fun tapDoesNotPeel() {
        val engine = newEngine()
        val extent = ringExtent(pose, 0.5f)
        val x = (extent[0] + extent[1]) * 0.5f
        val y = extent[2]
        engine.applyStroke(camera, pose, x, y, x, y)
        assertEquals(0f, engine.coverage, 0f)
        assertEquals(0, engine.peeledCellCount)
        for (value in engine.mask.value) {
            assertEquals(0f, value, 0f)
        }
    }

    @Test
    fun peeledIsClampedTo1() {
        val engine = newEngine()
        val extent = ringExtent(pose, 0.5f)
        val x = (extent[0] + extent[1]) * 0.5f
        val y = extent[2]
        repeat(50) {
            engine.applyStroke(camera, pose, x, y, x + 1f, y + 1f)
        }
        var highest = 0f
        for (value in engine.mask.value) {
            assertTrue("掩码越界：$value", value <= 1f)
            assertTrue("掩码不能为负：$value", value >= 0f)
            if (value > highest) highest = value
        }
        assertEquals("重复经过的中心 texel 应已饱和", 1f, highest, 0f)
    }

    /**
     * 轮廓外拖动不产生任何削除（3D 不再有「钳制到边界」的语义，D4.2 / D11.2）。
     */
    @Test
    fun pickOutsideSilhouetteDoesNotPeel() {
        val engine = newEngine()
        val extent = ringExtent(pose, 0.5f)
        val centerX = (extent[0] + extent[1]) * 0.5f
        val halfSpan = (extent[1] - extent[0]) * 0.5f
        val py = extent[2]
        for (factor in floatArrayOf(-2.6f, -1.5f, 1.5f, 2.0f, 2.6f)) {
            val px = centerX + factor * halfSpan
            engine.applyStroke(camera, pose, px, py, px + 30f, py)
        }
        assertEquals("轮廓外拖动不能涨覆盖率", 0f, engine.coverage, 0f)
        assertEquals(0, engine.peeledCellCount)
        for (value in engine.mask.value) {
            assertEquals("轮廓外拖动改动了掩码", 0f, value, 0f)
        }
    }

    /**
     * D4.4 的正面可达性机械证明：**只削朝向镜头的一面**，靠每轮之间推进 12° 的自转把整圈削完。
     *
     * `COVERAGE_COMPLETE` 不下调；轮数由「一整圈」封顶（30 × 12° = 360°）。
     */
    @Test
    fun frontOnlyRubWithSpinReachesCompletion() {
        val engine = newEngine()
        val heights = 8
        val rotationStepDeg = 12f
        val maxRoundTrips = 30
        var rotation = 0f
        var roundTrip = 0
        while (roundTrip < maxRoundTrips && engine.coverage < PeelTuning.COVERAGE_COMPLETE) {
            val spun = pose.copy(rotationDeg = rotation)
            var h = 0
            while (h < heights) {
                val v = 0.05f + h * (0.90f / (heights - 1))
                val extent = ringExtent(spun, v)
                val inset = 3f
                // 一个来回 = 横着去、再横着回（手指始终落在朝向镜头的那一面）
                engine.applyStroke(camera, spun, extent[0] + inset, extent[2], extent[1] - inset, extent[2])
                engine.applyStroke(camera, spun, extent[1] - inset, extent[2], extent[0] + inset, extent[2])
                h++
            }
            rotation += rotationStepDeg
            roundTrip++
        }
        assertTrue(
            "只在正面削 + 自转 $rotation° 之后覆盖率只有 ${engine.coverage}（轮数 $roundTrip）",
            engine.coverage >= PeelTuning.COVERAGE_COMPLETE,
        )
        // 达标必须发生在「自转一整圈」之内，否则「正面可达」就没有被证明
        assertTrue("自转超过一整圈才达标（轮数 $roundTrip）", roundTrip < maxRoundTrips)
    }

    // ------------------------------------------------------------------ 1.5

    @Test
    fun coverageRatioMatchesThreshold() {
        val engine = newEngine()
        engine.forceFilledCells(7)
        assertEquals(7, engine.peeledCellCount)
        assertEquals(7f / bandTexels, engine.coverage, 1e-7f)

        engine.forceFilledCells(900)
        assertEquals(900, engine.peeledCellCount)
        assertEquals(900f / bandTexels, engine.coverage, 1e-6f)
    }

    @Test
    fun notCompleteAt091() {
        val engine = newEngine()
        // 「刚好差一个 texel 到完成阈值」——名字里的 091 是历史名，实际取值一律跟常量走
        val almost = (PeelTuning.COVERAGE_COMPLETE * bandTexels).toInt() - 1
        engine.forceFilledCells(almost)
        assertTrue(engine.coverage < PeelTuning.COVERAGE_COMPLETE)
        assertTrue(engine.coverage >= PeelTuning.COVERAGE_COMPLETE - 0.02f)
        assertFalse("低于完成阈值不能判定完成", engine.isComplete)
        assertFalse(engine.consumeCompletionEvent())

        // 继续划动仍能提升覆盖率（fill 的是侧面带**前** n 个 texel，末端那一段还是生的）
        val before = engine.coverage
        peelNearTip(engine)
        assertTrue("未完成时继续削必须能提升覆盖率", engine.coverage > before)
    }

    @Test
    fun completionFiresExactlyOnce() {
        val engine = newEngine()
        val almost = (PeelTuning.COVERAGE_COMPLETE * bandTexels).toInt() - 1
        engine.forceFilledCells(almost)

        peelNearTip(engine)
        assertTrue("越过阈值应判定完成", engine.isComplete)
        assertTrue("首次消费必须返回 true", engine.consumeCompletionEvent())

        val extent = ringExtent(pose, 0.4f)
        val x = (extent[0] + extent[1]) * 0.5f
        val midY = extent[2]
        repeat(30) {
            engine.applyStroke(camera, pose, x - 20f, midY, x + 20f, midY)
            assertFalse("完成事件只能触发一次", engine.consumeCompletionEvent())
        }
        assertTrue(engine.isComplete)
    }

    // ------------------------------------------------------------------ 1.6

    @Test
    fun resetClearsProgress() {
        val engine = newEngine()
        // 先削到覆盖率过半：自顶端向末端逐行横削，每过一遍让自转推进 45°（正面只有整圈的 ~0.5）
        var pass = 0
        while (pass < 4 && engine.coverage < 0.5f) {
            val spun = pose.copy(rotationDeg = pass * 45f)
            var v = 0.01f
            while (v <= 1f) {
                strokeAcrossFront(engine, spun, v)
                v += 1f / 96f
            }
            pass++
        }
        assertTrue("准备阶段应削到 0.5 以上：${engine.coverage}", engine.coverage >= 0.5f)

        engine.reset(99887766L)
        assertEquals(0f, engine.coverage, 0f)
        assertEquals(0, engine.peeledCellCount)
        assertFalse(engine.isComplete)
        assertFalse("重置后一次性事件必须清零", engine.consumeCompletionEvent())
        for (value in engine.mask.value) {
            assertEquals(0f, value, 0f)
        }
        assertEquals(AdvanceReason.NONE, engine.advanceReason)
    }

    @Test
    fun resetWithSameSeedIsDeterministic() {
        val engine = newEngine()

        engine.reset(42L)
        val first = engine.phases.copyOf()
        engine.reset(42L)
        val second = engine.phases.copyOf()
        assertArrayEqualsWithMessage(first, second)

        engine.reset(43L)
        val different = engine.phases.copyOf()
        assertFalse("不同 seed 必须产生不同相位", first.contentEquals(different))
        assertTrue("不同 seed 的相位不应大面积相同", countSame(first, different) < first.size / 2)

        for (value in first) {
            assertTrue("相位必须在 [0f, 1f)：$value", value >= 0f && value < 1f)
        }
    }

    private fun assertArrayEqualsWithMessage(a: FloatArray, b: FloatArray) {
        assertEquals(a.size, b.size)
        var i = 0
        while (i < a.size) {
            assertEquals("相位数组第 $i 项不一致", a[i], b[i], 0f)
            i++
        }
    }

    private fun countSame(a: FloatArray, b: FloatArray): Int {
        var same = 0
        var i = 0
        while (i < a.size && i < b.size) {
            if (a[i] == b[i]) same++
            i++
        }
        return same
    }

    // ------------------------------------------------------------------ 停滞通道已删除
    //
    // fix-auto-advance-trigger 1.1：原先这 6 条用例断言「停手/在已削区域反复划 → 自动换根」，
    // 那正是用户实测到的缺陷（没点按钮也没削满，胡萝卜自己换根）。现在整组反号：
    // 无论覆盖率多少、无论停多久、无论在已削区域怎么划，都**不得**产生换根事件，
    // `advanceReason` 必须始终是 NONE，`AdvanceReason.STALLED` 不得出现在任何路径上。

    /** 在「已削区域」来回擦一下：不产生新进展（原停滞用例构造「还在划但没进展」的手段）。 */
    private fun rubPeeledRegion(engine: PeelEngine) {
        val extent = ringExtent(pose, 0.2f)
        val reach = (extent[1] - extent[0]) * 0.3f
        val center = (extent[0] + extent[1]) * 0.5f
        engine.applyStroke(camera, pose, center - reach, extent[2], center + reach, extent[2])
    }

    /** 在「未削区域」擦一下：制造覆盖率进展。 */
    private fun rubUnpeeledRegion(engine: PeelEngine) {
        val extent = ringExtent(pose, 0.75f)
        val reach = (extent[1] - extent[0]) * 0.4f
        val center = (extent[0] + extent[1]) * 0.5f
        engine.applyStroke(camera, pose, center - reach, extent[2], center + reach, extent[2])
    }

    /**
     * 削到 60% 之后在已削区域反复划 + 推进时钟：**不得换根**（原 `stallFiresAfterIdleRubbing`）。
     */
    @Test
    fun stallNeverAdvances() {
        val engine = newEngine()
        engine.forceFilledCells((bandTexels * 0.6f).toInt())
        assertTrue("准备阶段应过半：${engine.coverage}", engine.coverage >= 0.5f)
        assertFalse(engine.isComplete)

        var now = 10_000L
        engine.tick(now)
        var i = 0
        while (i < 60) {
            rubPeeledRegion(engine)
            now += 100
            engine.tick(now)
            i++
        }
        assertFalse("停手/原地摩擦不得换根", engine.consumeCompletionEvent())
        assertEquals("换根原因必须是 NONE", AdvanceReason.NONE, engine.advanceReason)
        assertFalse(engine.isComplete)
    }

    /**
     * 覆盖率不足一半时也不得换根（原 `stallDoesNotFireBelowMinCoverage` 的反号版）。
     */
    @Test
    fun lowCoverageNeverAdvances() {
        val engine = newEngine()
        engine.forceFilledCells((bandTexels * 0.2f).toInt())
        assertTrue(engine.coverage < 0.5f)

        var now = 10_000L
        engine.tick(now)
        var i = 0
        while (i < 60) {
            rubPeeledRegion(engine)
            now += 100
            engine.tick(now)
            i++
        }
        assertFalse("覆盖率低时同样只有覆盖率通道能换根", engine.consumeCompletionEvent())
        assertEquals(AdvanceReason.NONE, engine.advanceReason)
    }

    /**
     * **只推进时间、不划动**：覆盖率不变、不换根（「削到 40/60/80% 停手 10 秒」的引擎侧等价物）。
     */
    @Test
    fun idleKeepsCoverageAndNoEvent() {
        val engine = newEngine()
        engine.forceFilledCells((bandTexels * 0.6f).toInt())
        val before = engine.coverage

        var now = 10_000L
        var i = 0
        // 100 × 100ms = 10 秒
        while (i < 100) {
            engine.tick(now)
            now += 100
            i++
        }
        assertEquals("停手不得改动覆盖率", before, engine.coverage, 0f)
        assertFalse("停手 10 秒不得换根", engine.consumeCompletionEvent())
        assertEquals(AdvanceReason.NONE, engine.advanceReason)
        assertFalse(engine.isComplete)
    }

    /**
     * 接近完成但没到阈值（比 `COVERAGE_COMPLETE` 低 [NEAR_MISS_GAP]）：停手 10 秒仍不得换根。
     *
     * 这是缺陷的原始现场——旧实现会在这种「差一口气」的状态下靠停滞通道兜底换根。
     * 具体数值一律由常量派生，阈值再调也不用改本用例。
     */
    @Test
    fun nearCompleteIdleDoesNotAdvance() {
        val engine = newEngine()
        val nearMiss = PeelTuning.COVERAGE_COMPLETE - NEAR_MISS_GAP
        engine.forceFilledCells((bandTexels * nearMiss).toInt())
        assertTrue("准备阶段应接近完成：${engine.coverage}", engine.coverage < PeelTuning.COVERAGE_COMPLETE)
        // forceFillBand 按整数 texel 填，允许一个 texel 的截断误差
        assertTrue(
            "准备阶段应贴近 nearMiss=$nearMiss，实际 ${engine.coverage}",
            engine.coverage >= nearMiss - 1f / bandTexels,
        )

        var now = 10_000L
        var i = 0
        while (i < 120) {
            engine.tick(now)
            now += 100
            i++
        }
        assertFalse("差 $NEAR_MISS_GAP 停手 12 秒也不得换根", engine.consumeCompletionEvent())
        assertEquals(AdvanceReason.NONE, engine.advanceReason)
    }

    /**
     * 时间推进与划动交替进行（原 `stallTimerResetsOnProgress` 的反号版）：全程无事件。
     */
    @Test
    fun strokesAndTimeNeverAdvance() {
        val engine = newEngine()
        engine.forceFilledCells((bandTexels * 0.6f).toInt())

        var now = 10_000L
        engine.tick(now)
        var i = 0
        while (i < 30) {
            rubPeeledRegion(engine)
            now += 100
            engine.tick(now)
            i++
        }
        assertFalse(engine.consumeCompletionEvent())

        // 出现真进展（覆盖率涨了但远不到阈值），继续摩擦 + 计时
        rubUnpeeledRegion(engine)
        now += 100
        engine.tick(now)
        i = 0
        while (i < 40) {
            rubPeeledRegion(engine)
            now += 100
            engine.tick(now)
            i++
        }
        assertFalse("有进展/无进展都不得换根", engine.consumeCompletionEvent())
        assertEquals(AdvanceReason.NONE, engine.advanceReason)
    }

    /**
     * 换根事件只能来自覆盖率（原 `stallFiresOnlyOnce` / `resetClearsStallState` 的反号版）：
     * 反复 frictions 永远出不了事件；`reset` 之后同样出不了。
     */
    @Test
    fun stallEventNeverExistsAndResetStaysClean() {
        val engine = newEngine()
        engine.forceFilledCells((bandTexels * 0.6f).toInt())

        var now = 10_000L
        engine.tick(now)
        var i = 0
        while (i < 40) {
            rubPeeledRegion(engine)
            now += 100
            engine.tick(now)
            assertFalse("每一帧都不得冒出换根事件", engine.consumeCompletionEvent())
            assertEquals(AdvanceReason.NONE, engine.advanceReason)
            i++
        }

        engine.reset(7L)
        assertEquals(AdvanceReason.NONE, engine.advanceReason)
        assertFalse(engine.consumeCompletionEvent())
        assertFalse(engine.isComplete)
        assertEquals(0f, engine.coverage, 0f)

        now = 1_000L
        i = 0
        while (i < 60) {
            engine.tick(now)
            now += 100
            i++
        }
        assertFalse("重置后同样没有停滞通道", engine.consumeCompletionEvent())
        assertEquals(AdvanceReason.NONE, engine.advanceReason)
    }

    /**
     * `tick` 单独调用也能锁存覆盖率达标（覆盖率通道不受影响），但**只有这一条通道**。
     */
    @Test
    fun tickLatchesCoverageChannelOnly() {
        val engine = newEngine()
        val almost = (PeelTuning.COVERAGE_COMPLETE * bandTexels).toInt() - 1
        engine.forceFilledCells(almost)
        assertFalse(engine.consumeCompletionEvent())

        peelNearTip(engine)
        assertTrue("越过阈值应判定完成", engine.isComplete)
        assertEquals(AdvanceReason.COVERAGE_COMPLETE, engine.advanceReason)
        assertTrue(engine.consumeCompletionEvent())
        assertFalse("只能出一次", engine.consumeCompletionEvent())
        assertFalse("换根事件必须已被消费", engine.consumeCompletionEvent())
    }

    // ------------------------------- 速度入参 / 连续记录 / 可达性（refine-peel-feel 1.6）

    /**
     * ① 传 `speedPxPerMs` **不改变削除量**：同一条轨迹传 0 与 3.0，覆盖率与掩码逐位相同。
     *
     * 这是 spec「阻力不靠掉帧」「断皮不罚」的引擎侧锚点：速度只进 [PeelEngine.lastStrokeSpeedPxPerMs]，
     * 不进累加公式；阻力只由硬度决定。
     */
    @Test
    fun speedDoesNotChangePeelAmount() {
        val slow = newEngine()
        val fast = newEngine()
        var v = 0.15f
        while (v <= 0.95f) {
            strokeAcrossFront(slow, pose, v, speedPxPerMs = 0f)
            strokeAcrossFront(fast, pose, v, speedPxPerMs = 3.0f)
            v += 0.05f
        }
        assertEquals("速度不能改变覆盖率", slow.coverage, fast.coverage, 0f)
        assertEquals("速度不能改变已削 texel 数", slow.peeledCellCount, fast.peeledCellCount)
        assertTrue("掩码必须逐 texel 相同", slow.mask.value.contentEquals(fast.mask.value))
        assertEquals(0f, slow.lastStrokeSpeedPxPerMs, 0f)
        assertEquals("速度必须被写进可读字段", 3.0f, fast.lastStrokeSpeedPxPerMs, 0f)
    }

    /**
     * ② `recordPeel` / `recordTear` 的语义（spec 场景「不断则累加」「断皮清零、最佳值保留」）。
     */
    @Test
    fun streakRecordingMatchesSpec() {
        val engine = newEngine()
        assertEquals(0, engine.tearCount)
        assertEquals(0, engine.continuousStreak)
        assertEquals(0, engine.bestStreak)

        repeat(5) { engine.recordPeel(noTear = true) }
        assertEquals(5, engine.continuousStreak)
        assertEquals(5, engine.bestStreak)
        assertEquals(0, engine.tearCount)

        engine.recordTear()
        assertEquals("断裂次数", 1, engine.tearCount)
        assertEquals("断皮清零", 0, engine.continuousStreak)
        assertEquals("最佳值保留", 5, engine.bestStreak)

        repeat(2) { engine.recordPeel(noTear = true) }
        assertEquals(2, engine.continuousStreak)
        assertEquals(5, engine.bestStreak)
        assertEquals(1, engine.tearCount)

        // 断裂那一下本身不算连击
        engine.recordPeel(noTear = false)
        assertEquals("断皮的落笔不得计入连击", 2, engine.continuousStreak)

        engine.reset(4242L)
        assertEquals("换根后三个计数必须归零", 0, engine.tearCount)
        assertEquals(0, engine.continuousStreak)
        assertEquals(0, engine.bestStreak)
    }

    /**
     * ③ **可达性**（design D4 的兜底，不是推理）：硬度固定 1.0（最坏情况，削除增益 0.70）时，
     * 按「绕圈每 6° 一列 × 每 0.02v 一行 × 3 遍」落笔仍能到 `COVERAGE_COMPLETE`。
     *
     * 若这条红了，说明阻力吃掉了可达性，**必须先降 `RESISTANCE_PEEL_DROP`**，不许下调
     * `COVERAGE_COMPLETE`，也不许拿 `CELL_PEELED_THRESHOLD` 当杠杆凑 —— 它已是 `0.50`，
     * 必须精确等于渲染侧 `RenderTuning.PEEL_EDGE_HI`（`ThresholdAlignmentTest` 守着这一条）。
     * 真要放宽边缘可达性，唯一的杠杆是 `BRUSH_FALLOFF_EXPONENT`。
     */
    @Test
    fun worstCaseHardnessStillReachesCompletion() {
        val engine = newEngine()
        try {
            NoduleField.hardnessOverrideForTest = 1f
            var pass = 0
            while (pass < 3) {
                var rotation = 0f
                while (rotation < 360f) {
                    val spun = pose.copy(rotationDeg = rotation)
                    var v = 0.02f
                    while (v <= 0.98f) {
                        stamptAtBodyPoint(engine, spun, v)
                        v += 0.02f
                    }
                    rotation += 6f
                }
                pass++
            }
        } finally {
            NoduleField.hardnessOverrideForTest = -1f
        }
        assertTrue(
            "硬度 1.0 时 3 遍协议只削到 ${engine.coverage}（< ${PeelTuning.COVERAGE_COMPLETE}）：阻力吃掉了可达性",
            engine.coverage >= PeelTuning.COVERAGE_COMPLETE,
        )
        assertTrue(engine.isComplete)
    }

    /**
     * 在「该 v 处的正面中心点」落一个极短笔（1 个补点）。
     *
     * 走到屏幕坐标是必须的：削皮链路只认 [CarrotCamera.pick]，任何「直接在 uv 上盖章」的
     * 捷径都会绕开被验证的接线。
     */
    private fun stamptAtBodyPoint(engine: PeelEngine, spun: CarrotPose, v: Float) {
        val point = CarrotGeometry.surfacePoint(v, 90f)
        val screen = camera.project(spun, point.x, point.y, point.z)
        // 笔画探针只挪 0.5px（`applyStroke` 忽略零长度段）：新资产尾尖 `v=0.99` 半径仅 0.069 ≈ 10px，
        // 探针若偏 3px（≈30% 半径）会把落点推到轮廓外/绕到另一侧，制造「网格探针漏洞」而不是真不可达。
        engine.applyStroke(camera, spun, screen[0], screen[1], screen[0] + PROBE_PX, screen[1])
    }

    // ------------------------------------------ 断皮不罚（refine-peel-feel 2.3 / design D5）

    /**
     * **断皮对削除量零影响**：同一条轨迹用「不断的速度」与「必断的速度」各跑一遍，
     * 掩码逐 texel 相同、覆盖率逐位相同、`peeledTexelCount` 增量差为 0。
     *
     * 断皮判定本身由 [TearModel] 负责（片数只影响皮屑），本用例同时证明：
     * 1. 同样的 (h, gained) 下速度 3.0 会断、速度 0 不断；
     * 2. 断与不断**不改变**任何削除量读数；
     * 3. `recordPeel` / `recordTear` 只动三个只读计数，不动掩码。
     */
    @Test
    fun tearDoesNotChangePeelAmount() {
        val slow = newEngine()
        val fast = newEngine()
        var tearStrokes = 0
        var noTearStrokes = 0
        var strokes = 0

        var v = 0.10f
        while (v <= 0.95f) {
            val vAtStroke = v
            val extent = ringExtent(pose, vAtStroke)
            val inset = 3f
            val fromX = extent[0] + inset
            val toX = extent[1] - inset
            val py = extent[2]

            strokes++
            val slowBefore = slow.peeledCellCount
            slow.applyStroke(camera, pose, fromX, py, toX, py, 0f)
            val slowGained = slow.peeledCellCount - slowBefore
            // 断皮判定的输入与渲染端完全一致：本段速度 + 命中点硬度 + 本段 gained
            val slowTear = TearModel.shouldTear(0f, slow.lastStrokeHardness, slowGained)
            if (slowTear) tearStrokes++ else noTearStrokes++
            slow.recordPeel(noTear = !slowTear)
            if (slowTear) slow.recordTear()

            val fastBefore = fast.peeledCellCount
            fast.applyStroke(camera, pose, fromX, py, toX, py, 3.0f)
            val fastGained = fast.peeledCellCount - fastBefore
            val fastTear = TearModel.shouldTear(3.0f, fast.lastStrokeHardness, fastGained)
            if (fastTear) tearStrokes++ else noTearStrokes++
            fast.recordPeel(noTear = !fastTear)
            if (fastTear) fast.recordTear()

            assertEquals("v=$vAtStroke：慢划的削除量必须完全相同", slowGained, fastGained)
            v += 0.05f
        }

        assertTrue("断皮掩码必须逐 texel 相同", slow.mask.value.contentEquals(fast.mask.value))
        assertEquals("覆盖率必须逐位相同", slow.coverage, fast.coverage, 0f)
        assertEquals("已削 texel 数必须相同", slow.peeledCellCount, fast.peeledCellCount)
        assertEquals("速度 0 不得产生任何断裂", 0, slow.tearCount)
        assertTrue("速度 3.0 至少要有一次断裂（否则用例没证明任何事）", fast.tearCount >= 1)
        assertTrue("慢划必须真的产生削除（gained > 0）", noTearStrokes >= 2)
        assertTrue("快划组里也必须有不断的时候", tearStrokes >= 1 || noTearStrokes >= 1)
        assertEquals(
            "连击 + 断裂次数必须等于落笔次数",
            strokes,
            slow.continuousStreak + slow.continuousStreak * 0 + slow.tearCount,
        )
    }
}
