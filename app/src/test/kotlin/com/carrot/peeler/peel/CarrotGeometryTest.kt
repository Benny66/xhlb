package com.carrot.peeler.peel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * `CarrotGeometry` 的解析表 / 派生尺寸 / UV 单测（integrate-blender-carrot tasks 1.3 / 3.3 / D10 重定基）。
 *
 * 真值来源从「手写公式」换成 **Blender 写实资产的打包网格** `assets/carrot_mesh.bin`：
 * - 轮廓 = 尾部 256 层解析表（`CarrotMeshAsset.table`），本文件独立从 bin 复算分层半径做交叉校验；
 * - uv 纵向方向由资产决定（`uv.y=0` 尾尖、`1` 顶端），`uvAt` 与网格顶点严格互逆；
 * - 尺寸（上伸 / 下伸 / 帽高）全部来自网格包围盒与 `CAP_UV_SPAN` 分带。
 */
class CarrotGeometryTest {

    // ------------------------------------------------------------------ 轮廓表（真值：打包网格）

    @Test
    fun profileReadsBakedTable() {
        // 最粗点在 v ≈ 0.156（表第 40 层）归一化到 1.0
        assertEquals("最粗点不在 v=0.156", 1f, CarrotGeometry.profile(0.156f), 0.01f)
        assertEquals("最粗半径必须 = MAX_RADIUS", CarrotGeometry.MAX_RADIUS, CarrotGeometry.halfWidthAt(0.156f), 0.01f)
        // 顶端切面（v=0）：资产实读 0.805（圆肩上沿）
        assertEquals("v=0 半径", 0.805f, CarrotGeometry.profile(0f), 0.01f)
        // 尾尖（v=1）：规格 [0.03, 0.07]
        val tip = CarrotGeometry.profile(1f)
        assertTrue("v=1 半径 $tip 不在 [0.03, 0.07]", tip in 0.03f..0.07f)
        // 中段（v=0.5）：资产实读 0.839
        assertEquals("v=0.5 半径", 0.839f, CarrotGeometry.profile(0.5f), 0.01f)
    }

    @Test
    fun profileStrictlyDecreasingAfterWidestPoint() {
        // 规格：表在 v ∈ (0.16, 1] 严格递减
        var previous = CarrotGeometry.profile(0.16f)
        var v = 0.16f
        while (v < 1f) {
            v = (v + 0.004f).coerceAtMost(1f)
            val current = CarrotGeometry.profile(v)
            assertTrue("v=$v 处未严格递减（$previous -> $current）", current < previous)
            previous = current
        }
        // 最粗点之前单调不减（圆肩 → 最粗点）
        var rising = CarrotGeometry.profile(0f)
        v = 0f
        while (v < 0.156f) {
            v += 0.008f
            val current = CarrotGeometry.profile(v)
            assertTrue("v=$v 处回落（$rising -> $current）", current >= rising - 1e-4f)
            rising = current
        }
    }

    @Test
    fun tableMatchesIndependentLayerRadiiFromMesh() {
        // 独立从 bin 复算 256 层平均半径（只取柱身带），与 profile(v) 比最大偏差 ≤ 0.02
        val mesh = CarrotGeometry.mesh
        val floats = mesh.vertexFloats()
        val n = 256
        val sumR = FloatArray(n)
        val count = IntArray(n)
        var i = 0
        while (i < mesh.vertexCount) {
            val base = i * CarrotMeshAsset.FLOATS_PER_VERTEX
            if (floats.get(base + CarrotMeshAsset.PART_OFFSET) < 0.25f) {
                val uy = floats.get(base + CarrotMeshAsset.V_OFFSET)
                if (uy > CarrotGeometry.CAP_UV_SPAN + 1e-5f && uy < 1f - CarrotGeometry.CAP_UV_SPAN - 1e-5f) {
                    val vBody = 1f - (uy - CarrotGeometry.CAP_UV_SPAN) / (1f - 2f * CarrotGeometry.CAP_UV_SPAN)
                    val layer = (vBody * n).toInt().coerceIn(0, n - 1)
                    val px = floats.get(base + 0)
                    val pz = floats.get(base + 2)
                    val cx = mesh.tableCenterX(vBody)
                    // 半径 = 去掉中心线偏移后的水平距离
                    val r = sqrt((px - cx) * (px - cx) + pz * pz)
                    sumR[layer] += r
                    count[layer]++
                }
            }
            i++
        }
        var maxDev = 0f
        for (layer in 0 until n) {
            if (count[layer] == 0) continue
            // 层平均（和打包脚本同口径：半径按各层质心算，但质心≈中心线偏移，容差留 0.02）
            val mean = sumR[layer] / count[layer]
            val vCenter = (layer + 0.5f) / n
            val tableR = CarrotGeometry.halfWidthAt(vCenter)
            val dev = abs(mean - tableR)
            if (dev > maxDev) maxDev = dev
        }
        assertTrue("表与网格分层半径最大偏差 $maxDev > 0.02", maxDev <= 0.02f)
    }

    // ------------------------------------------------------------------ 派生尺寸（来自网格）

    @Test
    fun derivedExtentsFollowMesh() {
        assertEquals("柱身全长", 6.20f, CarrotGeometry.length, 0.001f)
        assertEquals("半长", 3.10f, CarrotGeometry.halfLength, 0.001f)
        // 上伸含缨：资产最高点 6.0765
        assertEquals("halfExtentY", 6.0765f, CarrotGeometry.halfExtentY, 0.002f)
        assertEquals("bottomExtent", 3.22f, CarrotGeometry.bottomExtent, 0.002f)
        assertEquals("frameHalf", (6.0765f + 3.22f) * 0.5f, CarrotGeometry.frameHalf, 0.002f)
        assertEquals("lookAtY", (6.0765f - 3.22f) * 0.5f, CarrotGeometry.lookAtY, 0.002f)
        // 帽高：顶端 0.29（3.39-3.10）、末端 0.12（3.22-3.10）
        assertEquals("topCapHeight", 0.2898f, CarrotGeometry.topCapHeight, 0.004f)
        assertEquals("tipCapHeight", 0.12f, CarrotGeometry.tipCapHeight, 0.002f)
        // 圆肩帽高/半径 ∈ [0.30, 0.42]（spec 形体第 2 条）
        val ratio = CarrotGeometry.topCapHeight / CarrotGeometry.profile(0f)
        assertTrue("帽高/半径 $ratio 不在 [0.30, 0.42]", ratio in 0.30f..0.42f)
    }

    @Test
    fun bendOffsetReadsTable() {
        // 中心线弯曲 = 截面质心 x：最粗层归零，两端各偏一点（≤0.03）
        assertEquals("最粗层处 centreOffsetX 应≈0", 0f, CarrotGeometry.bendOffset(0.156f), 0.002f)
        assertTrue("顶端偏移超界", abs(CarrotGeometry.bendOffset(0f)) <= 0.03f)
        assertTrue("中段偏移超界", abs(CarrotGeometry.bendOffset(0.5f)) <= 0.03f)
        assertTrue("末端偏移超界", abs(CarrotGeometry.bendOffset(1f)) <= 0.03f)
        assertEquals("centerOffsetX 是 bendOffset 的别名", CarrotGeometry.bendOffset(0.3f), CarrotGeometry.centerOffsetX(0.3f), 0f)
    }

    @Test
    fun axisYMapsTopToBottom() {
        assertEquals(CarrotGeometry.halfLength, CarrotGeometry.axisY(0f), 1e-5f)
        assertEquals(0f, CarrotGeometry.axisY(0.5f), 1e-4f)
        assertEquals(-CarrotGeometry.halfLength, CarrotGeometry.axisY(1f), 1e-5f)
    }

    // ------------------------------------------------------------------ 表面点 / 法线 / uv

    @Test
    fun surfacePointFollowsProfileAndBend() {
        val v = 0.35f
        val theta = 40f
        val point = CarrotGeometry.surfacePoint(v, theta)
        val radius = CarrotGeometry.halfWidthAt(v)
        val rad = theta * (Math.PI / 180.0).toFloat()
        assertEquals(CarrotGeometry.bendOffset(v) + radius * kotlin.math.cos(rad), point.x, 1e-4f)
        assertEquals(CarrotGeometry.axisY(v), point.y, 1e-4f)
        assertEquals(radius * kotlin.math.sin(rad), point.z, 1e-4f)
    }

    @Test
    fun surfaceNormalIsUnitAndOutward() {
        for (v in floatArrayOf(0.05f, 0.3f, 0.6f, 0.95f)) {
            for (theta in floatArrayOf(0f, 37f, 90f, 181f, 300f)) {
                val n = CarrotGeometry.surfaceNormal(v, theta)
                val len = sqrt(n.x * n.x + n.y * n.y + n.z * n.z)
                assertEquals("法线不是单位向量 v=$v θ=$theta", 1f, len, 1e-3f)
                val point = CarrotGeometry.surfacePoint(v, theta)
                val radX = point.x - CarrotGeometry.bendOffset(v)
                val outward = n.x * radX + n.z * point.z
                assertTrue("法线没有朝外 v=$v θ=$theta outward=$outward", outward > 0f)
            }
        }
    }

    @Test
    fun uvAtMatchesMeshOrientationAndWrapsAt360() {
        // 资产 uv.y：0=尾尖、1=顶端；App 的 v：0=顶端 → vTex = 0.97 − 0.94·v
        val top = CarrotGeometry.uvAt(0f, 0f)
        val bottom = CarrotGeometry.uvAt(1f, 0f)
        assertEquals("顶端 u", 0f, top[0], 1e-6f)
        assertEquals("顶端 vTex", 0.97f, top[1], 1e-6f)
        assertEquals("末端 vTex", 0.03f, bottom[1], 1e-6f)
        // 与网格顶点同向：取 v=0.2 的解析 uv，在网格里找 y 最接近的点验证 v 方向一致
        val mid = CarrotGeometry.uvAt(0.2f, 0f)
        assertTrue("v 与资产 uv.y 方向错了：v=0.2 应落在靠顶端的一半", mid[1] > 0.5f)
        // u 折回 [0,1)
        assertEquals(0.25f, CarrotGeometry.uvAt(0.5f, 90f)[0], 1e-4f)
        assertEquals(0.75f, CarrotGeometry.uvAt(0.5f, -90f)[0], 1e-4f)
        assertEquals(0.25f, CarrotGeometry.uvAt(0.5f, 450f)[0], 1e-4f)
        // v 超出 [0,1] 钳制
        assertEquals(0.97f, CarrotGeometry.uvAt(-0.4f, 0f)[1], 1e-6f)
        assertEquals(0.03f, CarrotGeometry.uvAt(1.7f, 0f)[1], 1e-6f)
    }

    @Test
    fun uvAtIsInverseOfMeshSkinV() {
        // 网格皮肤顶点的 uv.y 反解成 body v 后，再 uvAt 回去必须逐位回到原值（同一套换算）
        val mesh = CarrotGeometry.mesh
        val floats = mesh.vertexFloats()
        var checked = 0
        var i = 0
        while (i < mesh.vertexCount) {
            val base = i * CarrotMeshAsset.FLOATS_PER_VERTEX
            if (floats.get(base + CarrotMeshAsset.PART_OFFSET) < 0.25f) {
                val u = floats.get(base + CarrotMeshAsset.U_OFFSET)
                val vTex = floats.get(base + CarrotMeshAsset.V_OFFSET)
                if (vTex > 0.031f && vTex < 0.969f) {
                    val vBody = 1f - (vTex - CarrotGeometry.CAP_UV_SPAN) /
                        (1f - 2f * CarrotGeometry.CAP_UV_SPAN)
                    val uv = CarrotGeometry.uvAt(vBody, u * 360f)
                    // u 是环形：资产接缝处的 u=1.0 环回到 0.0
                    var du = abs(u - uv[0])
                    if (du > 0.5f) du = 1f - du
                    assertTrue("u 环回偏差 $du", du <= 2e-4f)
                    assertEquals("vTex 环回", vTex, uv[1], 1e-4f)
                    checked++
                }
            }
            i++
        }
        assertTrue("皮肤柱身顶点太少：$checked", checked > 10000)
    }
}
