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

        // 末端圆头：极点是针尖（射线与其相切，数值上不构成穿越），取尾帽 10° 纬圈上的点探测
        val latitude = 10f * (PI.toFloat() / 180f)
        val tipRadius = CarrotGeometry.profile(1f)
        val bottom = Point3(
            CarrotGeometry.bendOffset(1f),
            -CarrotGeometry.halfLength - CarrotGeometry.tipCapHeight * sin(latitude),
            tipRadius * cos(latitude),
        )
        val bottomScreen = camera.project(pose, bottom.x, bottom.y, bottom.z)
        val bottomHit = camera.pick(pose, bottomScreen[0], bottomScreen[1])
        assertNotNull("末端尾帽未命中", bottomHit)
        assertTrue("末端命中 v=${bottomHit!!.v} 不在 [0.96, 1]", bottomHit.v in 0.96f..1f)
    }

    /**
     * 末端是**细尾**（spec 形体第 2 条：`v = 1` 半径 0.05±0.02、尾尖帽高 0.12±0.02）：
     * 尾帽仍可被拾取（命中 `v ∈ [0.96, 1]`），且命中点到轴线距离不超过尾端半径（不是粗钝口）。
     */
    @Test
    fun pickHitsThinTailAtBottom() {
        val pose = CarrotPose()
        val tipRadius = CarrotGeometry.profile(1f)
        assertTrue("尾端半径 $tipRadius 不在 [0.03, 0.07]", tipRadius in 0.03f..0.07f)
        val latitude = 10f * (PI.toFloat() / 180f)
        val x = CarrotGeometry.bendOffset(1f)
        val y = -CarrotGeometry.halfLength - CarrotGeometry.tipCapHeight * sin(latitude)
        val z = tipRadius * cos(latitude)
        val screen = camera.project(pose, x, y, z)
        val hit = camera.pick(pose, screen[0], screen[1])
        assertNotNull("末端细尾未命中", hit)
        val h = hit!!
        val dx = h.point.x - CarrotGeometry.bendOffset(1f)
        val distance = sqrt(dx * dx + h.point.z * h.point.z)
        assertTrue("末端命中点到轴线距离 $distance 超过尾端半径 $tipRadius（读作钝口）", distance <= tipRadius + 0.01f)
        assertTrue("末端命中 v=${h.v} 不在 [0.96, 1]", h.v in 0.96f..1f)
    }

    /**
     * 相机取景按新资产（含缨叶）包围盒：`d = (frameHalf/0.70)/tan(17.5°)`、`lookAtY = (上伸−下伸)/2`；
     * 整根（含缨）占屏高 ∈ [0.66, 0.74]、橙色柱身占屏高 ≥0.42、柱身长径比 ∈ [3.20, 3.45]。
     *
     * 上伸 6.0765（缨叶最高点）/ 下伸 3.22（尾尖），`frameHalf = 4.648`、`lookAtY = +1.428`。
     */
    @Test
    fun cameraDistanceFramesSpecAspectRatio() {
        val expected = (CarrotGeometry.frameHalf / CarrotCamera.FRAME_COVERAGE) /
            kotlin.math.tan(CarrotCamera.FOV_Y_DEG * 0.5f * (PI.toFloat() / 180f))
        assertEquals(expected, camera.distance, 1e-3f)
        assertEquals("注视点纵坐标", CarrotGeometry.lookAtY, camera.cameraY, 1e-4f)

        val pose = CarrotPose()
        // 整根（含缨）占屏高：把打包网格全部顶点投影，取纵向跨度
        val mesh = CarrotGeometry.mesh
        val floats = mesh.vertexFloats()
        var top = Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        var i = 0
        while (i < mesh.vertexCount) {
            val base = i * CarrotMeshAsset.FLOATS_PER_VERTEX
            val screen = camera.project(pose, floats.get(base), floats.get(base + 1), floats.get(base + 2))
            if (screen[1] < top) top = screen[1]
            if (screen[1] > bottom) bottom = screen[1]
            i++
        }
        val coverage = (bottom - top) / height.toFloat()
        assertTrue("整根（含缨）占屏高 $coverage 不在 [0.66, 0.74]", coverage in 0.66f..0.74f)

        // 橙色柱身：顶端帽顶（3.10+0.29）到尾尖（−3.10−0.12）= 6.61
        val columnTop = camera.project(pose, CarrotGeometry.bendOffset(0f), CarrotGeometry.halfLength + CarrotGeometry.topCapHeight, 0f)[1]
        val columnBottom = camera.project(pose, CarrotGeometry.bendOffset(1f), -CarrotGeometry.halfLength - CarrotGeometry.tipCapHeight, 0f)[1]
        val column = (columnBottom - columnTop) / height.toFloat()
        assertTrue("橙色柱身占屏高 $column < 0.42", column >= 0.42f)

        var leftmost = Float.MAX_VALUE
        var rightmost = -Float.MAX_VALUE
        i = 0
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
        val ratio = ((columnBottom - columnTop)) / horizontal
        assertTrue("屏幕长径比 $ratio 不在 [3.20, 3.45]", ratio in 3.20f..3.45f)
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
     * **屏幕轮廓剖面的新资产闸门**（spec「轮廓九项按新资产口径通过」，仅橙色柱身、缨叶不计）。
     *
     * 这里不取像素：用打包解析表 + 顶/尾帽形状逐点投影，再按行取宽度 —— 与真机截图逐行扫
     * 橙色轮廓量的是同一件事，差别只有抗锯齿那几个像素。真机截图的轮廓九项在 lookcheck v2 里再量一次。
     */
    @Test
    fun silhouetteMatchesShapeGates() {
        val pose = CarrotPose()
        val screenPoints = ArrayList<FloatArray>(8192)
        fun addPoint(x: Float, y: Float, z: Float) {
            val screen = camera.project(pose, x, y, z)
            if (screen[0].isFinite() && screen[1].isFinite()) screenPoints.add(screen)
        }

        // 柱身两侧（θ = 0 / 180 在屏幕左右轮廓）
        var i = 0
        while (i <= 2000) {
            val v = i / 2000f
            val center = CarrotGeometry.bendOffset(v)
            val radius = CarrotGeometry.halfWidthAt(v)
            val y = CarrotGeometry.axisY(v)
            addPoint(center + radius, y, 0f)
            addPoint(center - radius, y, 0f)
            i++
        }
        // 顶端圆肩：切面半径 profile(0) → 平顶切面半径（资产实读 3.3898 处 0.327），高 topCapHeight
        val r0 = CarrotGeometry.profile(0f)
        val rTopFlat = 0.3272f
        i = 0
        while (i <= 600) {
            val t = i / 600f
            val y = CarrotGeometry.halfLength + CarrotGeometry.topCapHeight * t
            val radius = r0 + (rTopFlat - r0) * t
            addPoint(CarrotGeometry.bendOffset(0f) + radius, y, 0f)
            addPoint(CarrotGeometry.bendOffset(0f) - radius, y, 0f)
            i++
        }
        // 末端细尾：半径 profile(1) 收敛到尾尖，高 tipCapHeight
        val r1 = CarrotGeometry.profile(1f)
        i = 0
        while (i <= 600) {
            val t = i / 600f
            val y = -CarrotGeometry.halfLength - CarrotGeometry.tipCapHeight * t
            val radius = r1 * (1f - t)
            addPoint(CarrotGeometry.bendOffset(1f) + radius, y, 0f)
            addPoint(CarrotGeometry.bendOffset(1f) - radius, y, 0f)
            i++
        }

        var topY = Float.MAX_VALUE
        var bottomY = -Float.MAX_VALUE
        for (point in screenPoints) {
            topY = min(topY, point[1])
            bottomY = max(bottomY, point[1])
        }
        val totalHeight = bottomY - topY

        val rows = 2048
        val left = FloatArray(rows) { Float.MAX_VALUE }
        val right = FloatArray(rows) { -Float.MAX_VALUE }
        for (point in screenPoints) {
            var row = (((point[1] - topY) / totalHeight) * (rows - 1)).toInt()
            if (row < 0) row = 0
            if (row > rows - 1) row = rows - 1
            left[row] = min(left[row], point[0])
            right[row] = max(right[row], point[0])
        }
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

        val widths = FloatArray(rows) { right[it] - left[it] }
        var maxWidth = 0f
        var widestRow = 0
        for (row in 0 until rows) {
            if (widths[row] > maxWidth) {
                maxWidth = widths[row]
                widestRow = row
            }
        }
        fun widthAtDepth(depth: Float): Float {
            var row = (depth * (rows - 1)).toInt()
            if (row < 0) row = 0
            if (row > rows - 1) row = rows - 1
            return widths[row] / maxWidth
        }

        val widestDepth = widestRow.toFloat() / (rows - 1)
        val width4 = widthAtDepth(0.04f)
        val width6 = widthAtDepth(0.06f)
        val width12 = widthAtDepth(0.12f)
        val width25 = widthAtDepth(0.25f)
        val width95 = widthAtDepth(0.95f)
        val width99 = widthAtDepth(0.99f)
        val coverage = totalHeight / height.toFloat()
        val aspectRatio = totalHeight / maxWidth

        println(
            (
                "[silhouette] bodyCov=%.4f aspect=%.3f widestDepth=%.4f w4=%.3f w6=%.3f w12=%.3f " +
                    "w25=%.3f w95=%.3f w99=%.3f"
                ).format(
                coverage, aspectRatio, widestDepth, width4, width6, width12, width25,
                width95, width99,
            ),
        )

        // 橙色柱身占屏高 ≥0.42、长径比 [3.20, 3.45]、最粗点深度 [13%, 24%]
        assertTrue("橙色柱身占屏高 $coverage < 0.42", coverage >= 0.42f)
        assertTrue("屏幕长径比 $aspectRatio 不在 [3.20, 3.45]", aspectRatio in 3.20f..3.45f)
        assertTrue("最粗点深度 $widestDepth 不在 [0.13, 0.24]", widestDepth in 0.13f..0.24f)
        assertTrue("4% 深度处宽度 $width4 < 0.72", width4 >= 0.72f)
        assertTrue("6% 深度处宽度 $width6 不在 [0.75, 0.92]", width6 in 0.75f..0.92f)
        assertTrue("12% 深度处宽度 $width12 不在 [0.88, 0.99]", width12 in 0.88f..0.99f)
        assertTrue("25% 深度处宽度 $width25 < 0.95", width25 >= 0.95f)
        assertTrue("95% 深度处宽度 $width95 < 0.08", width95 >= 0.08f)
        assertTrue("99% 深度处宽度 $width99 < 0.025", width99 >= 0.025f)

        // 末端 5% 严格递减（95%→100% 每 1% 一格）
        var previous = widthAtDepth(0.95f)
        var depth = 0.96f
        while (depth <= 1.0f) {
            val current = widthAtDepth(depth)
            assertTrue("末端 5% 没严格递减：depth=$depth $previous -> $current", current < previous)
            previous = current
            depth += 0.01f
        }

        // 全剖面单峰：最粗点之前非递减、之后非递增（允许 0.5px 量化抖动）
        var row = 0
        while (row < widestRow) {
            assertTrue("最粗点之前宽度回落 row=$row", widths[row + 1] >= widths[row] - 0.5f)
            row++
        }
        while (row < rows - 1) {
            assertTrue("最粗点之后宽度回升 row=$row", widths[row + 1] <= widths[row] + 0.5f)
            row++
        }

        // 整根（含缨叶、冠基）占屏高 ∈ [0.66, 0.74]
        val mesh = CarrotGeometry.mesh
        val floats = mesh.vertexFloats()
        var topAll = Float.MAX_VALUE
        var bottomAll = -Float.MAX_VALUE
        var k = 0
        while (k < mesh.vertexCount) {
            val base = k * CarrotMeshAsset.FLOATS_PER_VERTEX
            val screen = camera.project(pose, floats.get(base), floats.get(base + 1), floats.get(base + 2))
            if (screen[1] < topAll) topAll = screen[1]
            if (screen[1] > bottomAll) bottomAll = screen[1]
            k++
        }
        val fullCoverage = (bottomAll - topAll) / height.toFloat()
        println("[silhouette] wholeWithLeaves=%.4f".format(fullCoverage))
        assertTrue("整根（含缨）占屏高 $fullCoverage 不在 [0.66, 0.74]", fullCoverage in 0.66f..0.74f)
    }

    private companion object {
        /**
         * 轮廓内侧的采样距离（px）。
         *
         * 3D 里「正落在轮廓线上」的射线是严格切线，数值上不构成一次穿越；取内侧 2px
         * （≈ 半径的 0.8%，对应 `|N·V| ≈ 0.126`）才是「轮廓处」的可判定读法。
         */
        // 新取景下 1 单位 = 204px（旧 207px），1px 内缩 ≈ 0.28°，|N·V| ≈ 0.11 < 0.15
        const val SILHOUETTE_INSET_PX = 1f
    }
}
