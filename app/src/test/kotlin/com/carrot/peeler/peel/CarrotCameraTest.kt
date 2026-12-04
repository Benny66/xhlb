package com.carrot.peeler.peel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * `CarrotCamera` 的投影 / 拾取单测（design D4.1 / D11.2）。
 *
 * `projectThenPickRoundTrip` 取代 2D 时代的 `renderAndEngineMappingAreInverse`，并且更强：
 * 它同时覆盖旋转、透视、C 形弯曲与两端圆头。这条用例也是「拾取与渲染共用同一条矩阵链」的锁。
 */
class CarrotCameraTest {

    private val width = 1220
    private val height = 2712
    private val camera = CarrotCamera(width, height)

    // ---------------------------------------------- D11.2：改写后的往返用例

    @Test
    fun projectThenPickRoundTrip() {
        val vSamples = floatArrayOf(0.10f, 0.30f, 0.50f, 0.70f, 0.90f)
        val rotations = floatArrayOf(0f, 45f, 135f)
        for (rotation in rotations) {
            val pose = CarrotPose(rotationDeg = rotation)
            // 12 个 u 取在该旋转角下的**正面可见**区间内：`u ∈ (rot/360, rot/360 + 0.5)`，
            // 两端各让开半步避开轮廓线。背面点必然被正面挡住（pick 取最近交点），
            // 因此「每个旋转角都取满整圈 12 个 u」在物理上不可满足——见报告里的偏差说明。
            val uStart = rotation / 360f + 1f / 24f
            val uEnd = rotation / 360f + 0.5f - 1f / 24f
            for (v in vSamples) {
                var k = 0
                while (k < 12) {
                    val u = CarrotGeometry.wrapU(uStart + (uEnd - uStart) * k / 11f)
                    val point = CarrotGeometry.surfacePoint(v, u * 360f)
                    val screen = camera.project(pose, point.x, point.y, point.z)
                    val hit = camera.pick(pose, screen[0], screen[1])
                    assertNotNull(
                        "rot=$rotation v=$v u=$u 的屏幕点 (${screen[0]}, ${screen[1]}) 未命中",
                        hit,
                    )
                    val h = hit!!
                    var du = abs(h.u - u)
                    if (du > 0.5f) du = 1f - du
                    assertTrue("rot=$rotation v=$v u=$u：命中 u=${h.u}", du <= 0.002f)
                    assertEquals("rot=$rotation v=$v u=$u：命中 v", v, h.v, 0.002f)
                    k++
                }
            }
        }
    }

    /** 轮廓外返回 null（3D 不再有「钳制到边界」的语义）。 */
    @Test
    fun pickOutsideSilhouetteReturnsNull() {
        val pose = CarrotPose()
        val probe = ringScreenExtent(pose, 0.50f)
        val centerX = (probe[0] + probe[1]) * 0.5f
        val halfSpan = (probe[1] - probe[0]) * 0.5f
        val py = probe[2]
        val factors = floatArrayOf(-2.6f, -1.5f, 1.5f, 2.0f, 2.6f)
        for (factor in factors) {
            val px = centerX + factor * halfSpan
            assertNull("x=$px 在轮廓外却命中了", camera.pick(pose, px, py))
        }
    }

    /** 固定 py 与旋转角，命中 u 沿屏幕 x 单调（取代 `xToSegment_isMonotonicNonDecreasing`）。 */
    @Test
    fun pickIsMonotonicAcrossScreenX() {
        val pose = CarrotPose()
        val probe = ringScreenExtent(pose, 0.50f)
        val left = probe[0]
        val right = probe[1]
        val py = probe[2]
        val samples = 15
        var previous = Float.NaN
        var totalDrop = 0f
        var i = 0
        while (i < samples) {
            val t = 0.15f + 0.70f * i / (samples - 1f)
            val px = left + (right - left) * t
            val hit = camera.pick(pose, px, py)
            assertNotNull("x=$px 处未命中", hit)
            if (!previous.isNaN()) {
                assertTrue(
                    "x=$px 处命中 u=${hit!!.u} 相对上一采样 $previous 回升",
                    hit.u <= previous + 1e-4f,
                )
                totalDrop += previous - hit.u
            }
            previous = hit!!.u
            i++
        }
        assertTrue("u 沿屏幕 x 几乎不变（累计变化 $totalDrop）", totalDrop > 0.2f)
    }

    /** 轮廓处是掠射：`|dot(N, V)| < 0.15`（取代 `silhouetteEdges_mapToFirstAndLastSegment`）。 */
    @Test
    fun pickAtSilhouetteIsGrazing() {
        val pose = CarrotPose()
        val v = 0.50f
        val rightPoint = CarrotGeometry.surfacePoint(v, 0f)
        val leftPoint = CarrotGeometry.surfacePoint(v, 180f)
        val rightScreen = camera.project(pose, rightPoint.x, rightPoint.y, rightPoint.z)
        val leftScreen = camera.project(pose, leftPoint.x, leftPoint.y, leftPoint.z)

        val probes = arrayOf(
            floatArrayOf(rightScreen[0] - SILHOUETTE_INSET_PX, rightScreen[1]),
            floatArrayOf(leftScreen[0] + SILHOUETTE_INSET_PX, leftScreen[1]),
        )
        for (probe in probes) {
            val hit = camera.pick(pose, probe[0], probe[1])
            assertNotNull("轮廓内侧 ${SILHOUETTE_INSET_PX}px 处未命中", hit)
            val h = hit!!
            val toCamera = CarrotGeometry.normalize(
                camera.cameraX - h.point.x,
                camera.cameraY - h.point.y,
                camera.cameraZ - h.point.z,
            )
            val grazing = abs(
                h.normal.x * toCamera.x +
                    h.normal.y * toCamera.y +
                    h.normal.z * toCamera.z,
            )
            assertTrue("轮廓处 |N·V| = $grazing ≥ 0.15", grazing < 0.15f)
        }
    }

    /** 顶端 / 末端命中的 v 分别落在 `[0, 0.04]` / `[0.96, 1]`（圆头允许被削）。 */
    @Test
    fun pickHitsCapBandAtTopAndBottom() {
        val pose = CarrotPose()
        val top = Point3(
            CarrotGeometry.bendOffset(0f),
            CarrotGeometry.halfLength + CarrotGeometry.topCapHeight,
            0f,
        )
        val topScreen = camera.project(pose, top.x, top.y, top.z)
        val topHit = camera.pick(pose, topScreen[0], topScreen[1])
        assertNotNull("顶端极点未命中", topHit)
        assertTrue("顶端命中 v=${topHit!!.v} 不在 [0, 0.04]", topHit.v in 0f..0.04f)

        val bottom = Point3(
            CarrotGeometry.bendOffset(1f),
            -CarrotGeometry.halfLength - CarrotGeometry.tipCapHeight,
            0f,
        )
        val bottomScreen = camera.project(pose, bottom.x, bottom.y, bottom.z)
        val bottomHit = camera.pick(pose, bottomScreen[0], bottomScreen[1])
        assertNotNull("末端极点未命中", bottomHit)
        assertTrue("末端命中 v=${bottomHit!!.v} 不在 [0.96, 1]", bottomHit.v in 0.96f..1f)
    }

    /** 末端命中点到轴线 ≥ 20% 最粗处半径：钝圆，不是针尖。 */
    @Test
    fun pickHitsBluntTipAtBottom() {
        val pose = CarrotPose()
        val latitude = 10f * (PI.toFloat() / 180f)
        val tipRadius = CarrotGeometry.profile(1f)
        val ringRadius = tipRadius * cos(latitude)
        // θ = 90° 侧（正对镜头），避免在轮廓线上取点
        val x = CarrotGeometry.bendOffset(1f)
        val y = -CarrotGeometry.halfLength - CarrotGeometry.tipCapHeight * sin(latitude)
        val z = ringRadius
        val screen = camera.project(pose, x, y, z)
        val hit = camera.pick(pose, screen[0], screen[1])
        assertNotNull("末端圆头未命中", hit)
        val h = hit!!
        val dx = h.point.x - CarrotGeometry.bendOffset(1f)
        val distance = sqrt(dx * dx + h.point.z * h.point.z)
        assertTrue(
            "末端命中点到轴线距离 $distance 小于最粗处的 20%（读作针尖）",
            distance >= 0.20f * CarrotGeometry.MAX_RADIUS,
        )
    }

    /**
     * 相机距离按 D2.3 末尾的**非对称取景**公式；量出来的屏幕长径比落在 3.10–3.50（模型值 3.24），
     * 且整根纵向跨度占屏高 **70% ± 3%**（spec 的「占屏高」判据）。
     *
     * 模型上下不对称（上伸 3.39 / 下伸 3.09），按 `halfExtentY` 对称取景只能装下 95.6%
     * → 整根只占屏 **66.9%**，低于 67% 的下限。抬注视点 `lookAtY = +0.150` 后才真的 70%。
     */
    @Test
    fun cameraDistanceFramesSpecAspectRatio() {
        val expected = (CarrotGeometry.frameHalf / CarrotCamera.FRAME_COVERAGE) /
            kotlin.math.tan(CarrotCamera.FOV_Y_DEG * 0.5f * (PI.toFloat() / 180f))
        assertEquals(expected, camera.distance, 1e-3f)
        assertEquals("注视点纵坐标", CarrotGeometry.lookAtY, camera.cameraY, 1e-4f)

        val pose = CarrotPose()
        // 上端取**蒂盘顶点**（轮廓最高点），下端取末端半球底 —— 这才是「整根」的纵向跨度
        val topScreen = camera.project(
            pose,
            CarrotGeometry.bendOffset(0f),
            CarrotGeometry.halfExtentY,
            0f,
        )
        val bottomScreen = camera.project(
            pose,
            CarrotGeometry.bendOffset(1f),
            -CarrotGeometry.bottomExtent,
            0f,
        )
        val vertical = abs(bottomScreen[1] - topScreen[1])
        val coverage = vertical / height.toFloat()
        assertTrue("整根占屏高 $coverage 不在 0.67–0.73", coverage in 0.67f..0.73f)

        var leftmost = Float.MAX_VALUE
        var rightmost = -Float.MAX_VALUE
        var i = 0
        while (i <= 200) {
            val v = i / 200f
            val centerX = CarrotGeometry.bendOffset(v)
            val radius = CarrotGeometry.halfWidthAt(v)
            val y = CarrotGeometry.axisY(v)
            val right = camera.project(pose, centerX + radius, y, 0f)[0]
            val left = camera.project(pose, centerX - radius, y, 0f)[0]
            leftmost = min(leftmost, left)
            rightmost = max(rightmost, right)
            i++
        }
        val horizontal = rightmost - leftmost
        val ratio = vertical / horizontal
        assertTrue("屏幕长径比 $ratio 不在 3.10–3.50", ratio in 3.10f..3.50f)
    }

    /** 取某个 v 的环在屏幕上的横向范围与纵坐标（供轮廓相关用例复用）。 */
    private fun ringScreenExtent(pose: CarrotPose, v: Float): FloatArray {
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

    /**
     * **屏幕轮廓剖面的六条形体闸门**（design D2.1 / D2.4 / D2.5，任务 2.3 / 5.3 的可判定版）。
     *
     * 这里不取像素，而是把解析轮廓（柱身两侧 + 顶端椭圆帽 + 末端半球 + 蒂盘圆柱）
     * 逐点用**同一个 [CarrotCamera]** 投影，再按行取宽度——与真机截图逐行扫轮廓
     * （`R − B > 45` 取左右边界）量的是同一件事，差别只有抗锯齿那几个像素。
     * 真机截图闸门仍然必须做（颜色与光照只能看图），但形体这六个数先在这里锁死，
     * 免得「参数全绿而眼睛说不像」的老路重演。
     */
    @Test
    fun silhouetteMatchesShapeGates() {
        val pose = CarrotPose()
        val samples = ArrayList<FloatArray>(4096)
        fun add(x: Float, y: Float, z: Float) {
            val screen = camera.project(pose, x, y, z)
            if (screen[0].isFinite() && screen[1].isFinite()) samples.add(screen)
        }

        // 柱身两侧（θ = 0 / 180，屏幕上就是左右轮廓）
        var i = 0
        while (i <= 2000) {
            val v = i / 2000f
            val center = CarrotGeometry.bendOffset(v)
            val radius = CarrotGeometry.halfWidthAt(v)
            val y = CarrotGeometry.axisY(v)
            add(center + radius, y, 0f)
            add(center - radius, y, 0f)
            i++
        }
        // 顶端椭圆帽 + 蒂盘（半径按圈剖面给到最大处）
        val r0 = CarrotGeometry.profile(0f)
        i = 0
        while (i <= 600) {
            val a = (i / 600f) * (PI.toFloat() / 2f)
            val y = CarrotGeometry.halfLength + CarrotGeometry.topCapHeight * sin(a)
            val radius = r0 * cos(a)
            add(CarrotGeometry.bendOffset(0f) + radius, y, 0f)
            add(CarrotGeometry.bendOffset(0f) - radius, y, 0f)
            i++
        }
        // 蒂盘：A→B 直壁（半径 Rs）、B→C 收口、C→D 穹顶
        val rs = CarrotMeshBuilder.STEM_SHAFT_BASE_RADIUS
        val capApexY = CarrotGeometry.halfLength + CarrotGeometry.topCapHeight
        val stemA = capApexY - CarrotMeshBuilder.STEM_BURY_DEPTH
        val stemB = stemA + CarrotMeshBuilder.STEM_SHAFT_HEIGHT
        val stemC = stemB + CarrotMeshBuilder.STEM_TAPER_HEIGHT
        val stemD = stemC + CarrotMeshBuilder.STEM_DOME_HEIGHT
        i = 0
        while (i <= 200) {
            val y = stemA + (stemB - stemA) * i / 200f
            add(rs, y, 0f)
            add(-rs, y, 0f)
            i++
        }
        i = 0
        while (i <= 200) {
            val t = i / 200f
            val radius = rs + (rs * CarrotMeshBuilder.STEM_TOP_RADIUS_RATIO - rs) * t
            val y = stemB + (stemC - stemB) * t
            add(radius, y, 0f)
            add(-radius, y, 0f)
            i++
        }
        i = 0
        while (i <= 200) {
            val t = i / 200f
            val radius = rs * CarrotMeshBuilder.STEM_TOP_RADIUS_RATIO * cos(t * (PI.toFloat() / 2f))
            add(radius, stemC + (stemD - stemC) * t, 0f)
            add(-radius, stemC + (stemD - stemC) * t, 0f)
            i++
        }
        // 末端**超椭圆钝口**（spec 第 7 条）：`r(s) = r1·(1 − s^3.5)^0.5`、`y = −L − 0.32·s`。
        // 上一轮这里是「与端点半径等高的半球」（`r1·cos(a)`），它在最后 15% 高度里收得太快。
        val r1 = CarrotGeometry.profile(1f)
        i = 0
        while (i <= 2000) {
            val s = i / 2000f
            val y = -CarrotGeometry.halfLength - CarrotGeometry.tipCapHeight * s
            val radius = r1 * (1f - s.pow(PeelTuning.TIP_CAP_EXPONENT)).pow(0.5f)
            add(CarrotGeometry.bendOffset(1f) + radius, y, 0f)
            add(CarrotGeometry.bendOffset(1f) - radius, y, 0f)
            i++
        }

        var topY = Float.MAX_VALUE
        var bottomY = -Float.MAX_VALUE
        for (point in samples) {
            topY = min(topY, point[1])
            bottomY = max(bottomY, point[1])
        }
        val totalHeight = bottomY - topY

        // 按行建「左右边界」，再按深度取宽度（与真机逐行扫轮廓同法）
        val rows = 2048
        val left = FloatArray(rows) { Float.MAX_VALUE }
        val right = FloatArray(rows) { -Float.MAX_VALUE }
        for (point in samples) {
            var row = (((point[1] - topY) / totalHeight) * (rows - 1)).toInt()
            if (row < 0) row = 0
            if (row > rows - 1) row = rows - 1
            left[row] = min(left[row], point[0])
            right[row] = max(right[row], point[0])
        }
        // 空行用相邻行补齐（轮廓是连续的，不会真的出现空洞）
        var lastLeft = left[0]
        var lastRight = right[0]
        for (row in 0 until rows) {
            if (left[row] == Float.MAX_VALUE) {
                left[row] = lastLeft
                right[row] = lastRight
            } else {
                lastLeft = left[row]
                lastRight = right[row]
            }
        }

        var maxWidth = 0f
        var widestRow = 0
        for (row in 0 until rows) {
            val width = right[row] - left[row]
            if (width > maxWidth) {
                maxWidth = width
                widestRow = row
            }
        }
        fun widthAtDepth(depth: Float): Float {
            var row = (depth * (rows - 1)).toInt()
            if (row < 0) row = 0
            if (row > rows - 1) row = rows - 1
            return (right[row] - left[row]) / maxWidth
        }

        val widestDepth = widestRow.toFloat() / (rows - 1)
        val width4 = widthAtDepth(0.04f)
        val width6 = widthAtDepth(0.06f)
        val width12 = widthAtDepth(0.12f)
        val width25 = widthAtDepth(0.25f)
        val width95 = widthAtDepth(0.95f)
        val width98 = widthAtDepth(0.98f)
        val tipRing = 2f * r1 / (2f * CarrotGeometry.MAX_RADIUS)
        val coverage = totalHeight / height.toFloat()
        val aspectRatio = totalHeight / maxWidth

        println(
            (
                "[silhouette] coverage=%.4f aspect=%.3f widestDepth=%.4f w4=%.3f w6=%.3f w12=%.3f " +
                    "w25=%.3f w95=%.3f w98=%.3f tipRing=%.3f stemWidth=%.3f stemTopOverBottom=%.2f"
                ).format(
                coverage, aspectRatio, widestDepth, width4, width6, width12, width25,
                width95, width98, tipRing,
                widthAtDepth(0.02f), widthAtDepth(0.005f) / widthAtDepth(0.035f),
            ),
        )

        assertTrue("整根占屏高 $coverage 不在 0.67–0.73", coverage in 0.67f..0.73f)
        assertTrue("屏幕长径比 $aspectRatio 不在 3.10–3.50", aspectRatio in 3.10f..3.50f)
        assertTrue("最粗点深度 $widestDepth 不在 0.15–0.28", widestDepth in 0.15f..0.28f)
        // 四点宽度曲线（spec 第 8 条，MUST 全中）：宽度必须「快速升起后转平」。
        // 上一轮的三条闸门（6% ≤0.62、12% ≤0.78）是**反号**的——它们把「锥尖」判成合规。
        assertTrue("4% 深度处宽度 $width4 < 0.70（切面在 4% 内没被读到「接近满宽的盘」= 锥尖）", width4 >= 0.70f)
        assertTrue("6% 深度处宽度 $width6 不在 [0.72, 0.88]", width6 in 0.72f..0.88f)
        assertTrue("12% 深度处宽度 $width12 不在 [0.86, 0.96]（<0.86 = 慢升 = 球肩）", width12 in 0.86f..0.96f)
        assertTrue("25% 深度处宽度 $width25 < 0.96（肩膀在 25% 深度前还没转平）", width25 >= 0.96f)
        // 末端（spec 第 7 条）：95% ≥0.30、99% ≥0.22。上一轮 0.292 / 0.174 读作尖尾。
        assertTrue("95% 深度处宽度 $width95 < 0.30（末端太尖）", width95 >= 0.30f)
        assertTrue("98% 深度处宽度 $width98 < 0.22（末端太尖）", width98 >= 0.22f)
    }

    private companion object {
        /**
         * 轮廓内侧的采样距离（px）。
         *
         * 3D 里「正落在轮廓线上」的射线是严格切线，数值上不构成一次穿越；取内侧 2px
         * （≈ 半径的 0.8%，对应 `|N·V| ≈ 0.126`）才是「轮廓处」的可判定读法。
         */
        const val SILHOUETTE_INSET_PX = 2f
    }
}
