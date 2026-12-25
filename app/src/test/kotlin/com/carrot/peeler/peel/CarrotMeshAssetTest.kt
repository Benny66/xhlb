package com.carrot.peeler.peel

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

/**
 * `CarrotMeshAsset`（`assets/carrot_mesh.bin`）的加载 / 分区 / 绕向 / 表 / 结节微凸单测
 * （替换已弃用的 `CarrotMeshBuilderTest`：程序化网格不再用于最终画面，被验证的对象换成资产网格本身）。
 */
class CarrotMeshAssetTest {

    private val bytes: ByteArray by lazy {
        val candidates = listOf("src/main/assets/carrot_mesh.bin", "app/src/main/assets/carrot_mesh.bin")
        val file = candidates.map { File(it) }.firstOrNull { it.isFile }
            ?: error("找不到 carrot_mesh.bin")
        file.readBytes()
    }

    @Test
    fun headerAndCountsMatchGlb() {
        val mesh = CarrotMeshAsset.parse(bytes)
        // 与 glb 实读一致：3 primitive 12,899 + 483 + 1,740 = 15,122 顶点；27,552 tris
        assertEquals(15_122, mesh.vertexCount)
        assertEquals(82_656, mesh.indexCount)
        assertEquals(27_552, mesh.triangleCount)
        // 段：body = 表皮 25,152 tris + 冠基 576 tris；leaf = 缨叶 1,824 tris
        assertEquals(77_184, mesh.bodyIndexCount)
        assertEquals(5_472, mesh.leafIndexCount)
        assertEquals(25_728, mesh.bodyTriangleCount)
        assertEquals(1_824, mesh.leafTriangleCount)
        assertEquals(256, mesh.tableN)
        assertTrue("顶点缓冲必须是 direct", mesh.vertexBuffer.isDirect)
        assertTrue("索引缓冲必须是 direct", mesh.indexBuffer.isDirect)
        assertEquals(15_122 * 40, mesh.vertexBuffer.capacity())
        assertEquals(82_656 * 2, mesh.indexBuffer.capacity())
    }

    @Test
    fun partitionsMatchGlbPrimitives() {
        val mesh = CarrotMeshAsset.parse(bytes)
        assertEquals(12_899, mesh.partCounts[0])
        assertEquals(483, mesh.partCounts[1])
        assertEquals(1_740, mesh.partCounts[2])
        // 索引分段：body 段全部 part<0.75，leaf 段全部 part≥0.75
        val idx = mesh.indexShorts()
        val floats = mesh.vertexFloats()
        var i = 0
        while (i < mesh.bodyIndexCount) {
            val part = floats.get(idx.get(i) * CarrotMeshAsset.FLOATS_PER_VERTEX + CarrotMeshAsset.PART_OFFSET)
            assertTrue("body 段混入缨叶索引 i=$i part=$part", part < 0.75f)
            i++
        }
        while (i < mesh.indexCount) {
            val part = floats.get(idx.get(i) * CarrotMeshAsset.FLOATS_PER_VERTEX + CarrotMeshAsset.PART_OFFSET)
            assertTrue("leaf 段混入非缨叶索引 i=$i part=$part", part >= 0.75f)
            i++
        }
    }

    @Test
    fun uvRangesAndCapBands() {
        val mesh = CarrotMeshAsset.parse(bytes)
        val floats = mesh.vertexFloats()
        var i = 0
        var skinInBand = 0
        var skinTotal = 0
        while (i < mesh.vertexCount) {
            val base = i * CarrotMeshAsset.FLOATS_PER_VERTEX
            val u = floats.get(base + CarrotMeshAsset.U_OFFSET)
            val v = floats.get(base + CarrotMeshAsset.V_OFFSET)
            assertTrue("u 越界：$u", u in 0f..1f)
            assertTrue("v 越界：$v", v in 0f..1f)
            val part = floats.get(base + CarrotMeshAsset.PART_OFFSET)
            if (part < 0.25f) {
                skinTotal++
                val y = floats.get(base + 1)
                // uv.y<0.03 的顶点只能出现在尾端（y≤-3.09），>0.97 只能出现在顶端（y≥3.09）
                if (v <= 0.0301f) assertTrue("尾帽带顶点不在尾端 y=$y", y <= -3.09f)
                if (v >= 0.9699f) assertTrue("顶帽带顶点不在顶端 y=$y", y >= 3.09f)
                if (v in 0.03f..0.97f) skinInBand++
            }
            i++
        }
        assertTrue("柱身带皮肤顶点占比过低：$skinInBand/$skinTotal", skinInBand >= skinTotal * 0.85)
    }

    @Test
    fun normalsAreUnitAndWindingIsOutward() {
        val mesh = CarrotMeshAsset.parse(bytes)
        val floats = mesh.vertexFloats()
        var i = 0
        while (i < mesh.vertexCount) {
            val base = i * CarrotMeshAsset.FLOATS_PER_VERTEX
            val nx = floats.get(base + 3)
            val ny = floats.get(base + 4)
            val nz = floats.get(base + 5)
            val len = sqrt(nx * nx + ny * ny + nz * nz)
            assertEquals("法线长度 v=$i", 1f, len, 1e-3f)
            i++
        }
        // GL 默认 CCW 为正面：三角形绕向叉积与顶点法线同向（外法线朝外，CULL_FACE back 正确）
        val idx = mesh.indexShorts()
        var negative = 0
        var t = 0
        while (t < mesh.indexCount) {
            val a = idx.get(t) * CarrotMeshAsset.FLOATS_PER_VERTEX
            val b = idx.get(t + 1) * CarrotMeshAsset.FLOATS_PER_VERTEX
            val c = idx.get(t + 2) * CarrotMeshAsset.FLOATS_PER_VERTEX
            val ux = floats.get(b) - floats.get(a)
            val uy = floats.get(b + 1) - floats.get(a + 1)
            val uz = floats.get(b + 2) - floats.get(a + 2)
            val vx = floats.get(c) - floats.get(a)
            val vy = floats.get(c + 1) - floats.get(a + 1)
            val vz = floats.get(c + 2) - floats.get(a + 2)
            val cx = uy * vz - uz * vy
            val cy = uz * vx - ux * vz
            val cz = ux * vy - uy * vx
            val sx = floats.get(a + 3) + floats.get(b + 3) + floats.get(c + 3)
            val sy = floats.get(a + 4) + floats.get(b + 4) + floats.get(c + 4)
            val sz = floats.get(a + 5) + floats.get(b + 5) + floats.get(c + 5)
            if (cx * sx + cy * sy + cz * sz <= 0f) negative++
            t += 3
        }
        assertEquals("绕向与法线不一致的三角形数", 0, negative)
    }

    @Test
    fun leafRegionSitsAboveCrown() {
        val mesh = CarrotMeshAsset.parse(bytes)
        val floats = mesh.vertexFloats()
        var leafMinY = Float.MAX_VALUE
        var leafMaxY = -Float.MAX_VALUE
        var stemMinY = Float.MAX_VALUE
        var stemMaxY = -Float.MAX_VALUE
        var i = 0
        while (i < mesh.vertexCount) {
            val base = i * CarrotMeshAsset.FLOATS_PER_VERTEX
            val part = floats.get(base + CarrotMeshAsset.PART_OFFSET)
            val y = floats.get(base + 1)
            if (part >= 0.75f) {
                if (y < leafMinY) leafMinY = y
                if (y > leafMaxY) leafMaxY = y
            } else if (part >= 0.25f) {
                if (y < stemMinY) stemMinY = y
                if (y > stemMaxY) stemMaxY = y
            }
            i++
        }
        assertEquals("缨叶最高点", 6.0765f, leafMaxY, 0.002f)
        assertTrue("缨叶必须长在冠基上方：leafMinY=$leafMinY stemMaxY=$stemMaxY", leafMinY >= stemMinY)
        // 冠基高出帽顶（格顶 3.3898）≥0.025（spec 形体第 3 条）
        assertTrue("冠基没有高出帽顶：stemMaxY=$stemMaxY", stemMaxY - 3.3898f >= 0.025f)
    }

    @Test
    fun noduleBumpsOnlyTouchNoduleVerticesAndStayWithinLimit() {
        val mesh = CarrotMeshAsset.parse(bytes)
        assertTrue("一个顶点都没凸起，结节场没接上", mesh.bumpedVertexCount > 50)
        // 重新读未凸起的原始顶点（直接按 bin 字节解），逐顶点核对：
        // 1) 位移只发生在 NoduleField.bump>0 的顶点；2) 位移 ≤ 0.012 × 局部半径
        val floats = mesh.vertexFloats()
        var checkedNodule = 0
        var checkedFlat = 0
        var i = 0
        while (i < mesh.vertexCount) {
            val base = i * CarrotMeshAsset.FLOATS_PER_VERTEX
            if (floats.get(base + CarrotMeshAsset.PART_OFFSET) < 0.25f) {
                val u = floats.get(base + CarrotMeshAsset.U_OFFSET)
                val vTex = floats.get(base + CarrotMeshAsset.V_OFFSET)
                val frac = NoduleField.bump(u, vTex)
                val origBase = CarrotMeshAsset.HEADER_BYTES + i * CarrotMeshAsset.VERTEX_STRIDE_BYTES
                val ox = readFloat(origBase)
                val oy = readFloat(origBase + 4)
                val oz = readFloat(origBase + 8)
                val dx = floats.get(base) - ox
                val dy = floats.get(base + 1) - oy
                val dz = floats.get(base + 2) - oz
                val disp = sqrt(dx * dx + dy * dy + dz * dz)
                if (frac > 0f) {
                    assertTrue("结节顶点 $i 没被凸起", disp > 0f)
                    val vBody = 1f - (vTex - CarrotGeometry.CAP_UV_SPAN) /
                        (1f - 2f * CarrotGeometry.CAP_UV_SPAN)
                    val localR = CarrotGeometry.halfWidthAt(vBody)
                    assertTrue(
                        "结节位移 $disp 超上限 ${0.012f * localR}",
                        disp <= 0.012f * localR + 1e-4f,
                    )
                    checkedNodule++
                } else {
                    if (disp > 0f) {
                        // 非结节区必须为 0
                        assertTrue("非结节顶点 $i 被移动了 $disp", disp < 1e-6f)
                    }
                    checkedFlat++
                }
            }
            i++
        }
        assertTrue("结节顶点计数异常：bumped=${mesh.bumpedVertexCount} checked=$checkedNodule", checkedNodule == mesh.bumpedVertexCount)
        assertTrue("非结节顶点太少：$checkedFlat", checkedFlat > 8000)
        assertTrue("最大位移 ${mesh.maxBumpDisplacement} 超过 0.012", mesh.maxBumpDisplacement <= 0.012f + 1e-4f)
    }

    private fun readFloat(offset: Int): Float {
        val le = (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
        return Float.fromBits(le)
    }
}
