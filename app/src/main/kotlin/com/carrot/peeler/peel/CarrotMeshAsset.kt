package com.carrot.peeler.peel

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer

/**
 * `assets/carrot_mesh.bin`（`CRT1`）的加载器（design D1 / 任务 2.1）。
 *
 * 一次读入 → 解析头 → 把顶点区 / 索引区各自拷进 **direct** `ByteBuffer`（小端），
 * 之后渲染器可以直接 `glBufferData`（零解析、零对象数组），`CarrotGeometry` 读尾部 256 层解析表。
 *
 * 文件布局（全部小端，见 `assets-src/carrot-blender/pack_carrot.py`）：
 * ```
 * header   "CRT1"(4B) | version u32 | vertexCount | indexCount | bodyIndexCount
 *          | leafIndexCount | tableN | 6×f32 bbox(minX,minY,minZ,maxX,maxY,maxZ)   = 52 B
 * vertices vertexCount × 40B：px,py,pz, nx,ny,nz, u,v, part, wind（10×f32）
 * indices  indexCount × u16：先 body（表皮 + 冠基），后 leaf（缨叶）
 * table    tableN × 8B：(radius, centerX) × f32
 * ```
 *
 * 顶点区的 `u,v` 是**资产 uv**：`v = 0` 在尾尖、`v = 1` 在顶端（`uv.y ∈ [0.03, 0.97]` 是柱身带）。
 * App 的柱身参数 `v` 方向相反（0 = 顶端），两者的换算是 [CarrotGeometry.uvAt] 的 `0.97 − 0.94v`。
 *
 * 纯 Kotlin：只依赖 `java.nio` / `java.io.File`，禁止 `android.*`（JVM 单测直接读仓库里的 bin）。
 */
class CarrotMeshAsset private constructor(
    /** 顶点区（direct，可写：载入后沿法线叠加结节微凸）：`vertexCount × 40B`。 */
    val vertexBuffer: ByteBuffer,
    /** 索引区（direct，只读视图）：`indexCount × u16`。 */
    val indexBuffer: ByteBuffer,
    val vertexCount: Int,
    val indexCount: Int,
    val bodyIndexCount: Int,
    val leafIndexCount: Int,
    val tableN: Int,
    /** `tableN × 2`：`[radius_0, centerX_0, radius_1, centerX_1, …]`。 */
    val table: FloatArray,
    val bboxMin: FloatArray,
    val bboxMax: FloatArray,
    /** bin 总字节数。 */
    val byteCount: Int,
) {
    /** 三类分区的顶点数：`[表皮 part=0, 冠基 part=0.5, 缨叶 part=1]`。 */
    var partCounts: IntArray = IntArray(3)
        private set
    /** 解析 + 建 direct buffer + 叠加结节的总耗时（毫秒，日志与规格验收用）。 */
    var loadMillis: Float = 0f
        private set
    /** 载入时叠加了结节微凸的顶点数（验证「非结节区 0」用）。 */
    var bumpedVertexCount: Int = 0
        private set
    /** 单顶点最大位移（模型空间单位）与相对最粗半径的比例（验证 ≤0.012 用）。 */
    var maxBumpDisplacement: Float = 0f
        private set

    val triangleCount: Int get() = indexCount / 3
    val bodyTriangleCount: Int get() = bodyIndexCount / 3
    val leafTriangleCount: Int get() = leafIndexCount / 3

    /** 顶点 10 个 float 的视图（第 0 个顶点在 position 0；每次调用返回新视图，不共享 position）。 */
    fun vertexFloats(): FloatBuffer = vertexBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()

    /** 索引的只读视图（第 0 个索引在 position 0）。 */
    fun indexShorts(): ShortBuffer = indexBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()

    /** 按 `part` 值统计三类顶点数：0 表皮 / 0.5 冠基 / 1 缨叶。 */
    private fun countParts(floats: FloatBuffer): IntArray {
        var skin = 0
        var stem = 0
        var leaf = 0
        var i = 0
        while (i < vertexCount) {
            val part = floats.get(i * FLOATS_PER_VERTEX + PART_OFFSET)
            if (part >= 0.75f) leaf++ else if (part >= 0.25f) stem++ else skin++
            i++
        }
        return intArrayOf(skin, stem, leaf)
    }

    /**
     * 对 `part == 0` 顶点沿法线叠加结节微凸（任务 2.2 / design D3）：位移 = `NoduleField.bump(u, vTex) × 局部半径`。
     *
     * 只改内存里的顶点坐标（法线不动）；`NoduleField.bump` 在结节椭圆外恒 0，所以非结节区一个顶点都不动。
     */
    internal fun applyNoduleBumps(radiusAt: (Float) -> Float) {
        val floats = vertexFloats()
        var bumped = 0
        var maxDisp = 0f
        var i = 0
        while (i < vertexCount) {
            val base = i * FLOATS_PER_VERTEX
            val part = floats.get(base + PART_OFFSET)
            if (part < 0.25f) {
                val u = floats.get(base + U_OFFSET)
                val vTex = floats.get(base + V_OFFSET)
                val frac = NoduleField.bump(u, vTex)
                if (frac > 0f) {
                    // App 柱身 v（0 = 顶端）与资产 uv.y 相反，与 CarrotGeometry.uvAt 互逆
                    val vBody = 1f - (vTex - CarrotGeometry.CAP_UV_SPAN) /
                        (1f - 2f * CarrotGeometry.CAP_UV_SPAN)
                    val disp = frac * radiusAt(vBody)
                    floats.put(base + 0, floats.get(base + 0) + floats.get(base + 3) * disp)
                    floats.put(base + 1, floats.get(base + 1) + floats.get(base + 4) * disp)
                    floats.put(base + 2, floats.get(base + 2) + floats.get(base + 5) * disp)
                    bumped++
                    if (disp > maxDisp) maxDisp = disp
                }
            }
            i++
        }
        bumpedVertexCount = bumped
        maxBumpDisplacement = maxDisp
    }

    companion object {
        const val MAGIC = "CRT1"
        const val VERSION = 1
        const val HEADER_BYTES = 52
        const val VERTEX_STRIDE_BYTES = 40
        const val FLOATS_PER_VERTEX = 10
        const val U_OFFSET = 6
        const val V_OFFSET = 7
        const val PART_OFFSET = 8
        const val WIND_OFFSET = 9

        /** JVM 单测的 bin 位置：Gradle 单测工作目录是模块目录 `app/`；也兼容仓库根运行。 */
        private val TEST_CANDIDATES = arrayOf(
            "src/main/assets/carrot_mesh.bin",
            "app/src/main/assets/carrot_mesh.bin",
        )

        /** JVM 单测 / 非 Android 环境：从仓库里的 bin 读（生产路径走 `CarrotGeometry.install(bytes)`）。 */
        fun loadForTestOrJvm(): CarrotMeshAsset {
            for (path in TEST_CANDIDATES) {
                val file = File(path)
                if (file.isFile) return parse(file.readBytes())
            }
            error("找不到 carrot_mesh.bin（在 ${TEST_CANDIDATES.joinToString()} 都没有）")
        }

        fun parse(bytes: ByteArray): CarrotMeshAsset {
            val t0 = System.nanoTime()
            require(bytes.size >= HEADER_BYTES) { "carrot_mesh.bin 太短：${bytes.size} B" }
            val header = ByteBuffer.wrap(bytes, 0, HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(4)
            header.get(magic)
            require(String(magic, Charsets.US_ASCII) == MAGIC) {
                "carrot_mesh.bin 魔数不对：${String(magic, Charsets.US_ASCII)}（期望 $MAGIC）"
            }
            val version = header.getInt()
            require(version == VERSION) { "carrot_mesh.bin 版本 $version（期望 $VERSION）" }
            val vertexCount = header.getInt()
            val indexCount = header.getInt()
            val bodyIndexCount = header.getInt()
            val leafIndexCount = header.getInt()
            val tableN = header.getInt()
            val bboxMin = floatArrayOf(header.getFloat(), header.getFloat(), header.getFloat())
            val bboxMax = floatArrayOf(header.getFloat(), header.getFloat(), header.getFloat())
            require(bodyIndexCount + leafIndexCount == indexCount) {
                "索引分段不一致：body=$bodyIndexCount leaf=$leafIndexCount index=$indexCount"
            }
            require(indexCount % 3 == 0) { "索引数 $indexCount 不是 3 的倍数" }
            val vertexBytes = vertexCount * VERTEX_STRIDE_BYTES
            val indexBytes = indexCount * 2
            val tableBytes = tableN * 8
            val expected = HEADER_BYTES + vertexBytes + indexBytes + tableBytes
            require(bytes.size == expected) {
                "carrot_mesh.bin 长度 ${bytes.size} B，按头应为 $expected B"
            }

            val vertexBuffer = ByteBuffer.allocateDirect(vertexBytes).order(ByteOrder.LITTLE_ENDIAN)
            vertexBuffer.put(bytes, HEADER_BYTES, vertexBytes)
            vertexBuffer.position(0)
            val indexBuffer = ByteBuffer.allocateDirect(indexBytes).order(ByteOrder.LITTLE_ENDIAN)
            indexBuffer.put(bytes, HEADER_BYTES + vertexBytes, indexBytes)
            indexBuffer.position(0)
            val tableBuf = ByteBuffer.wrap(bytes, HEADER_BYTES + vertexBytes + indexBytes, tableBytes)
                .order(ByteOrder.LITTLE_ENDIAN)
            val table = FloatArray(tableN * 2)
            tableBuf.asFloatBuffer().get(table)

            val asset = CarrotMeshAsset(
                vertexBuffer = vertexBuffer,
                indexBuffer = indexBuffer,
                vertexCount = vertexCount,
                indexCount = indexCount,
                bodyIndexCount = bodyIndexCount,
                leafIndexCount = leafIndexCount,
                tableN = tableN,
                table = table,
                bboxMin = bboxMin,
                bboxMax = bboxMax,
                byteCount = bytes.size,
            )
            asset.partCounts = asset.countParts(asset.vertexFloats())
            asset.applyNoduleBumps { v -> asset.tableRadius(v) }
            asset.loadMillis = (System.nanoTime() - t0) / 1_000_000f
            return asset
        }
    }

    /** 解析表：线性插值取柱身参数 `v ∈ [0,1]`（0 = 顶端）处的半径。 */
    fun tableRadius(v: Float): Float = tableSample(table, v, 0)

    /** 解析表：线性插值取 `v` 处的中心线横坐标偏移。 */
    fun tableCenterX(v: Float): Float = tableSample(table, v, 1)

    private fun tableSample(table: FloatArray, v: Float, component: Int): Float {
        val clamped = v.coerceIn(0f, 1f)
        val pos = clamped * tableN - 0.5f
        if (pos <= 0f) {
            val a = table[component]
            val b = table[2 + component]
            return a + (b - a) * pos
        }
        if (pos >= tableN - 1) {
            val a = table[(tableN - 2) * 2 + component]
            val b = table[(tableN - 1) * 2 + component]
            return a + (b - a) * (pos - (tableN - 1))
        }
        val i = pos.toInt()
        val f = pos - i
        val a = table[i * 2 + component]
        val b = table[(i + 1) * 2 + component]
        return a + (b - a) * f
    }
}