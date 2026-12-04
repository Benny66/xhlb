package com.carrot.peeler.peel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * `CarrotMeshBuilder` 的网格单测（design D2 / D11.2）。
 *
 * 纯 JVM：网格只产出裸数组，不依赖 `android.*`，因此「法线是不是单位且朝外」「有没有退化三角形」
 * 「uv 有没有反序」这类只能靠眼睛看的问题全部变成可判定的断言。
 */
class CarrotMeshBuilderTest {

    private val mesh = CarrotMeshBuilder.build()

    private fun px(i: Int) = mesh.positions[i * 3]
    private fun py(i: Int) = mesh.positions[i * 3 + 1]
    private fun pz(i: Int) = mesh.positions[i * 3 + 2]

    /** 顶点数必须落在 `GL_UNSIGNED_SHORT` 的合法范围内。 */
    @Test
    fun meshFitsUnsignedShortIndices() {
        assertTrue("顶点数 ${mesh.vertexCount} 超出 65535", mesh.vertexCount in 1..65535)
        var i = 0
        while (i < mesh.indices.size) {
            val index = mesh.indices[i].toInt() and 0xFFFF
            assertTrue("索引 $index 越界（顶点数 ${mesh.vertexCount}）", index < mesh.vertexCount)
            i++
        }
    }

    /** 每条法线模长 1（±1e-3），且与「顶点 − 该高度环心」的点积 > 0（朝外）。 */
    @Test
    fun meshNormalsAreUnitAndOutward() {
        var i = 0
        while (i < mesh.vertexCount) {
            val length = sqrt(
                mesh.normals[i * 3] * mesh.normals[i * 3] +
                    mesh.normals[i * 3 + 1] * mesh.normals[i * 3 + 1] +
                    mesh.normals[i * 3 + 2] * mesh.normals[i * 3 + 2],
            )
            assertEquals("顶点 $i 的法线模长", 1f, length, 1e-3f)
            i++
        }

        val columns = mesh.gridColumns
        var ring = 0
        while (ring < mesh.gridRingCount) {
            // 环心 = 该行顶点的水平均值（一圈完整，均值即环心）
            var sumX = 0f
            var sumZ = 0f
            var index = 0
            while (index < columns) {
                val vertex = ring * columns + index
                sumX += px(vertex)
                sumZ += pz(vertex)
                index++
            }
            val centerX = sumX / columns
            val centerZ = sumZ / columns
            val centerY = py(ring * columns)
            index = 0
            while (index < columns) {
                val vertex = ring * columns + index
                val dx = px(vertex) - centerX
                val dy = py(vertex) - centerY
                val dz = pz(vertex) - centerZ
                val dot = dx * mesh.normals[vertex * 3] +
                    dy * mesh.normals[vertex * 3 + 1] +
                    dz * mesh.normals[vertex * 3 + 2]
                assertTrue("ring=$ring col=$index 的法线朝内（dot=$dot）", dot > 0f)
                index++
            }
            ring++
        }
    }

    /** 每个三角形面积 > 1e-6（极点扇形、蒂盘顶盖都不得退化成一条线）。 */
    @Test
    fun meshHasNoDegenerateTriangles() {
        var triangle = 0
        while (triangle < mesh.triangleCount) {
            val a = mesh.indices[triangle * 3].toInt() and 0xFFFF
            val b = mesh.indices[triangle * 3 + 1].toInt() and 0xFFFF
            val c = mesh.indices[triangle * 3 + 2].toInt() and 0xFFFF
            val abx = px(b) - px(a)
            val aby = py(b) - py(a)
            val abz = pz(b) - pz(a)
            val acx = px(c) - px(a)
            val acy = py(c) - py(a)
            val acz = pz(c) - pz(a)
            val cx = aby * acz - abz * acy
            val cy = abz * acx - abx * acz
            val cz = abx * acy - aby * acx
            val area = 0.5f * sqrt(cx * cx + cy * cy + cz * cz)
            assertTrue("三角形 $triangle 面积 $area 退化", area > 1e-6f)
            triangle++
        }
    }

    /**
     * uv：柱身段 v **严格递增**且落在 `[CAP_UV_SPAN, 1 − CAP_UV_SPAN]`；
     * 两端极点 v 分别为 0 / 1；u 首末列 wrap 相等（D3.3，修正 spike 的 cap 环 vTex 反序）。
     */
    @Test
    fun meshUvIsMonotoneAndCapsAreNormalized() {
        val columns = mesh.gridColumns
        val firstBody = mesh.gridBodyFirstRing
        var previous = -1f
        var ring = firstBody
        while (ring < firstBody + mesh.gridBodyRingCount) {
            val vTex = mesh.uvs[(ring * columns) * 2 + 1]
            assertTrue("柱身 ring=$ring 的 v=$vTex 未严格递增", vTex > previous)
            assertTrue(
                "柱身 ring=$ring 的 v=$vTex 落在 [${CarrotMeshBuilder.CAP_UV_SPAN}, " +
                    "${1f - CarrotMeshBuilder.CAP_UV_SPAN}] 之外",
                vTex >= CarrotMeshBuilder.CAP_UV_SPAN - 1e-5f &&
                    vTex <= 1f - CarrotMeshBuilder.CAP_UV_SPAN + 1e-5f,
            )
            previous = vTex
            ring++
        }

        // 顶端极点：v=0；末端极点：v=1。极点的 uv 存在主体栅格之后的两个顶点里。
        val apexTop = mesh.gridRingCount * columns
        val apexBottom = apexTop + 1
        assertEquals(0f, mesh.uvs[apexTop * 2 + 1], 1e-6f)
        assertEquals(1f, mesh.uvs[apexBottom * 2 + 1], 1e-6f)

        // u 首末列 wrap 相等（差值为 UV_REPEAT_U 的整数倍）
        val uFirst = mesh.uvs[0]
        val uLast = mesh.uvs[(columns - 1) * 2]
        val delta = abs(uLast - uFirst) / CarrotMeshBuilder.UV_REPEAT_U
        assertEquals("u 首末列未 wrap 对齐（$uFirst / $uLast）", 1f, delta, 1e-5f)
    }

    /**
     * 网格与 [CarrotGeometry] 是**同一份 profile**（D4.1 / 任务 2.3）：
     * 9 个 v 采样点上，网格该环所有顶点的半径均值与 `halfWidthAt(v)` 相差 < 1%。
     */
    @Test
    fun geometryAndMeshAgreeOnRadius() {
        val columns = mesh.gridColumns
        val samples = floatArrayOf(0.18f, 0.28f, 0.38f, 0.48f, 0.58f, 0.68f, 0.78f, 0.88f, 0.98f)
        for (sample in samples) {
            // 采样点吸附到最近的环，再用该环真正的 v 取解析半径（否则比的是两个不同的 v）
            val ringIndex = Math.round(sample * CarrotMeshBuilder.RINGS)
            val v = ringIndex.toFloat() / CarrotMeshBuilder.RINGS
            val ring = mesh.gridBodyFirstRing + ringIndex
            val centerX = CarrotGeometry.bendOffset(v)
            var sum = 0f
            var index = 0
            while (index < columns) {
                val vertex = ring * columns + index
                val dx = px(vertex) - centerX
                val dz = pz(vertex)
                sum += sqrt(dx * dx + dz * dz)
                index++
            }
            val meanRadius = sum / columns
            val expected = CarrotGeometry.halfWidthAt(v)  // 该环真正的 v
            val deviation = abs(meanRadius - expected) / expected
            assertTrue(
                "v=$v：网格半径均值 $meanRadius 与 halfWidthAt $expected 相差 $deviation（≥1%）",
                deviation < 0.01f,
            )
        }
    }

    /** 蒂盘并进同一 mesh，且只有蒂盘顶点带 `aMaterial = 1`（不新增 draw call）。 */
    @Test
    fun stemDiscSharesMeshThroughMaterialAttribute() {
        var stemVertices = 0
        var skinVertices = 0
        for (material in mesh.materials) {
            if (material == CarrotMeshBuilder.MATERIAL_STEM) stemVertices++ else skinVertices++
        }
        assertTrue("蒂盘顶点数应为正", stemVertices > 0)
        assertTrue("表皮顶点数应为正", skinVertices > stemVertices)
        assertEquals(mesh.vertexCount, stemVertices + skinVertices)
    }

    /** 末端是钝圆而不是尖：末端环半径 ≥ 最粗处的 20%。 */
    @Test
    fun tipIsBluntNotNeedle() {
        val columns = mesh.gridColumns
        val lastBodyRing = mesh.gridBodyFirstRing + CarrotMeshBuilder.RINGS
        var sum = 0f
        var index = 0
        while (index < columns) {
            val vertex = lastBodyRing * columns + index
            sum += sqrt(px(vertex) * px(vertex) + pz(vertex) * pz(vertex))
            index++
        }
        val tipRadius = sum / columns
        assertTrue(
            "末端半径 $tipRadius 小于最粗处的 20%",
            tipRadius >= 0.20f * CarrotGeometry.MAX_RADIUS,
        )
    }

    /**
     * 绕序与顶点法线一致（背面剔除开着，绕错就等于剔掉可见面）。
     *
     * 蒂盘栅格的环序与主栅格相反，`.kt` 里两处的四边形绕序也必须相反——这条是那次
     * 「蒂盘在真机上只剩一条翅膀状残片」的唯一可判定守卫。
     */
    @Test
    fun triangleWindingAgreesWithVertexNormals() {
        var triangle = 0
        while (triangle < mesh.triangleCount) {
            val a = mesh.indices[triangle * 3].toInt() and 0xFFFF
            val b = mesh.indices[triangle * 3 + 1].toInt() and 0xFFFF
            val c = mesh.indices[triangle * 3 + 2].toInt() and 0xFFFF
            val abx = px(b) - px(a)
            val aby = py(b) - py(a)
            val abz = pz(b) - pz(a)
            val acx = px(c) - px(a)
            val acy = py(c) - py(a)
            val acz = pz(c) - pz(a)
            val nx = aby * acz - abz * acy
            val ny = abz * acx - abx * acz
            val nz = abx * acy - aby * acx
            var vx = 0f
            var vy = 0f
            var vz = 0f
            for (vertex in intArrayOf(a, b, c)) {
                vx += mesh.normals[vertex * 3]
                vy += mesh.normals[vertex * 3 + 1]
                vz += mesh.normals[vertex * 3 + 2]
            }
            val dot = nx * vx + ny * vy + nz * vz
            assertTrue("三角形 $triangle 的绕序与顶点法线相反（dot=$dot）", dot > 0f)
            triangle++
        }
    }

    /**
     * 顶端是**宽切面 + 矮帽 + 缓肩**，且蒂盘**高出**帽顶（spec 第 8 / 9 条）。
     *
     * 可机械判定的读数（真机上「锥尖 / 气球肩 / 像素级绿点」就是这几条不满足）：
     * 1. 帽面顶点的半径必须满足 `r = r(0)·cos(a)`、`y = +L/2 + 0.20·sin(a)`；
     * 2. **切面半径 `a ∈ [0.76, 0.84] × 最粗处半径`**（取 0.80）——上一轮 0.55 是「锥尖」的直接来源；
     * 3. **帽高 `b ∈ [0.18, 0.22] × 最粗处半径`**（取 0.20）——上一轮 0.45 让窄切面上又叠了一个高圆顶；
     * 4. `b/a ∈ [0.22, 0.29]`（取 0.25）；
     * 5. `aMaterial = 1` 的顶点最高 y ≥ 帽顶 + 0.12、最大半径 ∈ [0.16, 0.26]、最小半径 ≥ 0.10；
     * 6. 最大半径处的顶点高度 y ≤ 帽顶 + 0.04（证明它是**直壁**而不是外扩冠环）。
     *
     * **旧的 2 / 3 两条（`κ = a²/b ≤ 0.73`、`b/a ≥ 0.76`）已删除**：spec 第 8 条明令 MUST NOT
     * 引入这两类上限判据——它们衡量「帽有多圆」，只适用于防球肩，对防锥尖是反号的门槛。
     */
    @Test
    fun topCapIsRoundAndStemSitsAboveIt() {
        val columns = mesh.gridColumns
        val r0 = CarrotGeometry.halfWidthAt(0f)
        val capHeight = CarrotGeometry.topCapHeight
        val capTopY = CarrotGeometry.halfLength + capHeight

        // 1. 帽面各环贴合椭圆帽（环序是自极点向下，第 0 环是帽面最上一环）
        var ring = 0
        while (ring < CarrotMeshBuilder.TOP_CAP_RINGS - 1) {
            val a = (CarrotMeshBuilder.TOP_CAP_RINGS - 1 - ring).toFloat() /
                CarrotMeshBuilder.TOP_CAP_RINGS * (PI.toFloat() / 2f)
            var sum = 0f
            var index = 0
            while (index < columns) {
                val vertex = ring * columns + index
                sum += sqrt(px(vertex) * px(vertex) + pz(vertex) * pz(vertex))
                assertEquals("帽环 $ring 的 y", CarrotGeometry.halfLength + capHeight * sin(a), py(vertex), 1e-4f)
                index++
            }
            assertEquals(
                "帽环 $ring 的平均半径",
                r0 * (CarrotMeshBuilder.TOP_FLAT_RATIO +
                    (1f - CarrotMeshBuilder.TOP_FLAT_RATIO) * cos(a)),
                sum / columns,
                1e-3f,
            )
            ring++
        }

        // 2 + 3. 极点是一个顶点；切面半径、帽高、b/a 三条一起把「锥尖」与「平顶大圆盘」挡在门外。
        // **MUST NOT 回到 `b/a ≥ 0.76` 或 `κ = a²/b ≤ 0.73` 这类上限判据**（spec 第 8 条明令）：
        // 它们只管「防球肩」，对「防锥尖」是反号的门槛——本口径 κ = 3.20 在旧阈值下会翻红，而它是对的。
        val apexTop = mesh.gridRingCount * columns
        // 极点现在与**首环同高**（平盘顶，不再是球冠最高点）：y = top + capH·sin(75°)
        val apexY = CarrotGeometry.halfLength + capHeight *
            sin(((CarrotMeshBuilder.TOP_CAP_RINGS - 1).toFloat() /
                CarrotMeshBuilder.TOP_CAP_RINGS) * (PI.toFloat() / 2f))
        assertEquals("帽顶极点 y（与首环同高）", apexY, py(apexTop), 1e-4f)
        val cutFaceRadius = r0 / CarrotGeometry.MAX_RADIUS
        assertTrue(
            "切面半径 $cutFaceRadius × 最粗处半径不在 [0.76, 0.84]（<0.76 = 锥尖，>0.84 = 平顶大圆盘）",
            cutFaceRadius >= 0.76f && cutFaceRadius <= 0.84f,
        )
        val capHeightRatio = capHeight / CarrotGeometry.MAX_RADIUS
        assertTrue(
            "帽高 $capHeightRatio × 最粗处半径不在 [0.18, 0.22]（帽太高 = 窄切面上叠高圆顶 = 纺锤上半截）",
            capHeightRatio >= 0.18f && capHeightRatio <= 0.22f,
        )
        val capRatio = capHeight / r0
        assertTrue(
            "帽高/切面半径 b/a=$capRatio 不在 [0.22, 0.29]（≥0.40 就是气球肩 / 球）",
            capRatio >= 0.22f && capRatio <= 0.29f,
        )

        // 4 + 5. 蒂盘：高出帽顶、有可辨直径、是直壁而不是外扩冠环
        var stemTopY = -Float.MAX_VALUE
        var stemMaxRadius = 0f
        var stemMinRadius = Float.MAX_VALUE
        var stemMaxRadiusY = -Float.MAX_VALUE
        var stemVertices = 0
        var vertex = 0
        while (vertex < mesh.vertexCount) {
            if (mesh.materials[vertex] == CarrotMeshBuilder.MATERIAL_STEM) {
                stemVertices++
                stemTopY = maxOf(stemTopY, py(vertex))
                val radius = sqrt(px(vertex) * px(vertex) + pz(vertex) * pz(vertex))
                stemMaxRadius = maxOf(stemMaxRadius, radius)
                if (radius > 1e-3f) {
                    // 最小半径只看**有半径的环**（顶点是一个点，不是一圈平盘）
                    stemMinRadius = minOf(stemMinRadius, radius)
                }
                if (radius > 1e-4f) {
                    val radialDot = px(vertex) * mesh.normals[vertex * 3] +
                        pz(vertex) * mesh.normals[vertex * 3 + 2]
                    assertTrue("蒂盘顶点 $vertex 的法线朝内（径向点积 $radialDot）", radialDot > 0f)
                } else {
                    assertTrue("蒂盘顶点 $vertex（轴心顶点）的法线未朝上", mesh.normals[vertex * 3 + 1] > 0f)
                }
                vertex++
                continue
            }
            vertex++
        }
        assertTrue("没有找到蒂盘顶点", stemVertices > 0)
        assertTrue(
            "蒂盘顶点 y=$stemTopY 未高出帽顶 $capTopY 的 0.12（凸不出轮廓就看不出蒂盘）",
            stemTopY >= capTopY + 0.12f,
        )
        assertTrue("蒂盘最大半径 $stemMaxRadius 不在 [0.16, 0.26]", stemMaxRadius in 0.16f..0.26f)
        assertTrue(
            "蒂盘最小环半径 $stemMinRadius < 0.10（顶圈收到 0 = 平盘，没有收口锥）",
            stemMinRadius >= 0.10f,
        )

        // 最大半径出现在 A/B 两圈（直壁段），它们必须都贴着帽顶而**不是**外扩冠环
        vertex = 0
        while (vertex < mesh.vertexCount) {
            if (mesh.materials[vertex] == CarrotMeshBuilder.MATERIAL_STEM) {
                val radius = sqrt(px(vertex) * px(vertex) + pz(vertex) * pz(vertex))
                if (radius >= stemMaxRadius - 1e-4f) {
                    stemMaxRadiusY = maxOf(stemMaxRadiusY, py(vertex))
                }
            }
            vertex++
        }
        assertTrue(
            "蒂盘最大半径处的高度 y=$stemMaxRadiusY 超过帽顶 $capTopY + 0.04（是一圈外扩冠环）",
            stemMaxRadiusY <= capTopY + 0.04f,
        )
    }

    // -------------------------------------- 末端超椭圆钝口（design D2.4，spec 第 7 条）

    /**
     * **末端是超椭圆钝口**：`r(s) = r(1)·(1 − s^3.5)^0.5`，`s = k/6`（spec 第 7 条）。
     *
     * 四条读数：
     * 1. 钝口第 k 环半径 / 末端半径 = `(1 − (k/6)^3.5)^0.5`（偏差 ≤0.01）；
     * 2. `radius(k = 1) > 0.99·r(1)`——**最后一刻才收圆**，不是一路锥下去；
     * 3. 末端极点落在轴上（半径 0）；
     * 4. 钝口的 y 与半径都**严格单调**（中心差分算法律要求环序 = y 单调下降）。
     *
     * 上一轮这里是「与端点半径等高的半球」（`cos(a)`），`s = 0.85` 处只剩 `0.53·r(1)`，
     * 于是 99% 高度处宽度只有 0.174 → 读作尖尾。
     */
    @Test
    fun tipCapIsSuperEllipse() {
        val columns = mesh.gridColumns
        val lastBodyRing = mesh.gridBodyFirstRing + CarrotMeshBuilder.RINGS
        val tipRadius = CarrotGeometry.halfWidthAt(1f)
        val centerX = CarrotGeometry.bendOffset(1f)

        var previousRadius = tipRadius
        var previousY = py(lastBodyRing * columns)
        for (k in 1 until CarrotMeshBuilder.TIP_CAP_RINGS) {
            val ring = lastBodyRing + k
            var sum = 0f
            var index = 0
            while (index < columns) {
                val vertex = ring * columns + index
                val dx = px(vertex) - centerX
                sum += sqrt(dx * dx + pz(vertex) * pz(vertex))
                index++
            }
            val radius = sum / columns
            val s = k.toFloat() / CarrotMeshBuilder.TIP_CAP_RINGS
            val expected = tipRadius * (1f - s.pow(PeelTuning.TIP_CAP_EXPONENT)).pow(0.5f)
            assertEquals("钝口第 $k 环半径", expected, radius, 0.01f)
            assertTrue("钝口第 $k 环半径 $radius 未小于上一环 $previousRadius", radius < previousRadius)
            val y = py(ring * columns)
            assertTrue(
                "钝口第 $k 环的 y=$y 未低于上一环 $previousY（中心差分法线依赖 y 单调下降）",
                y < previousY,
            )
            previousRadius = radius
            previousY = y
        }

        // 最后一刻才收圆：第 1 环半径仍在末端半径的 99% 以上
        val sFirst = 1f / CarrotMeshBuilder.TIP_CAP_RINGS
        val firstRingRadius = tipRadius * (1f - sFirst.pow(PeelTuning.TIP_CAP_EXPONENT)).pow(0.5f)
        assertTrue(
            "钝口第 1 环半径 $firstRingRadius 未达到末端半径 $tipRadius 的 99%（收得太早 = 尖尾）",
            firstRingRadius > 0.99f * tipRadius,
        )

        // 极点：落在轴上，y = 柱身末端 − 钝口高度
        val apexTip = mesh.gridRingCount * columns + 1
        assertEquals("末端极点 x", centerX, px(apexTip), 1e-4f)
        assertEquals("末端极点 z", 0f, pz(apexTip), 1e-4f)
        assertEquals(
            "末端极点 y",
            -CarrotGeometry.halfLength - CarrotGeometry.tipCapHeight,
            py(apexTip),
            1e-4f,
        )
    }

    // --------------------------------------------- 表面凹凸的构型（design D4-A，spec 第 10 条）

    /**
     * 从网格反解 `relief`：`半径 / 解析半径 − 1`（只有柱身环带 relief，两端圆头不带）。
     *
     * @param ringOffset 柱身内的环序号（0 = v=0，[CarrotMeshBuilder.RINGS] = v=1）
     * @param column 列序号（0..[CarrotMeshBuilder.SEGMENTS]，末列与首列同位）
     */
    private fun bodyRelief(ringOffset: Int, column: Int): Float {
        val v = ringOffset.toFloat() / CarrotMeshBuilder.RINGS
        val vertex = (mesh.gridBodyFirstRing + ringOffset) * mesh.gridColumns + column
        val dx = px(vertex) - CarrotGeometry.bendOffset(v)
        val radius = sqrt(dx * dx + pz(vertex) * pz(vertex))
        return radius / CarrotGeometry.halfWidthAt(v) - 1f
    }

    /** 幅度：网格采样 `max|relief|` 必须落在 spec 的 [1%, 3%] 内（本口径实测 1.732%）。 */
    @Test
    fun reliefAmplitudeInRange() {
        var peak = 0f
        var ringOffset = 0
        while (ringOffset <= CarrotMeshBuilder.RINGS) {
            var column = 0
            while (column < CarrotMeshBuilder.SEGMENTS) {
                peak = maxOf(peak, abs(bodyRelief(ringOffset, column)))
                column++
            }
            ringOffset++
        }
        assertTrue(
            "max|relief| = $peak < ${PeelTuning.SURFACE_RELIEF_MIN}（形体会变成完美回转体，绕轴转一周轮廓不变）",
            peak >= PeelTuning.SURFACE_RELIEF_MIN,
        )
        assertTrue(
            "max|relief| = $peak > ${PeelTuning.SURFACE_RELIEF_MAX}（起伏超过 3% 会读作树皮 / 土豆疙瘩）",
            peak <= PeelTuning.SURFACE_RELIEF_MAX,
        )
        // refine-peel-feel 1.4：默认构建 = 1.4% 格点起伏 + 4 个 1.2% 结节。实测峰值
        // 0.01732 恰好落在 2 号结节的中心顶点（j=60/k=19），也就是说最大凸起处就是最硬处
        // —— 上限 3%（SURFACE_RELIEF_MAX）没变，设计留了 0.4pt 余量。
        assertEquals("本口径的实测峰值（含结节）", 0.01732f, peak, 0.001f)
    }

    /**
     * **每一项都必须同时含 θ 与 v**（spec 第 10 条后两条硬约束）。
     *
     * - 固定 θ 扫 v **必须变化**：否则那一项是纯纵向项 = 屏幕上一圈圈**横向波纹**
     *   （上一轮的 `sin(53.0·v)` 就是这个）；
     * - 固定 v 扫 θ **必须变化**：否则那一项是纯角向项 = 一条条**贯通全长的竖直棱**
     *   （木纹在几何上的签名）。
     *
     * 阈值取 5e-4 只是为了区分「结构上恒为 0」与「有变化」——本口径实测最小变化量是
     * 0.00355（固定 θ 扫 v）与 0.00118（固定 v 扫 θ），远高于阈值。
     */
    @Test
    fun reliefHasNoPureSingleAxisTerm() {
        // 固定 θ（逐列）扫 v
        var column = 0
        while (column < CarrotMeshBuilder.SEGMENTS) {
            var lowest = Float.MAX_VALUE
            var highest = -Float.MAX_VALUE
            var ringOffset = 0
            while (ringOffset <= CarrotMeshBuilder.RINGS) {
                val value = bodyRelief(ringOffset, column)
                lowest = minOf(lowest, value)
                highest = maxOf(highest, value)
                ringOffset++
            }
            assertTrue(
                "固定 θ（列 $column）扫 v 的 relief 只变化 ${highest - lowest}：存在纯纵向项 → 横向波纹",
                highest - lowest > 5e-4f,
            )
            column++
        }
        // 固定 v（逐环）扫 θ
        var ringOffset = 0
        while (ringOffset <= CarrotMeshBuilder.RINGS) {
            var lowest = Float.MAX_VALUE
            var highest = -Float.MAX_VALUE
            column = 0
            while (column < CarrotMeshBuilder.SEGMENTS) {
                val value = bodyRelief(ringOffset, column)
                lowest = minOf(lowest, value)
                highest = maxOf(highest, value)
                column++
            }
            assertTrue(
                "固定 v（环 $ringOffset）扫 θ 的 relief 只变化 ${highest - lowest}：存在纯角向项 → 竖直棱",
                highest - lowest > 5e-4f,
            )
            ringOffset++
        }
    }

    /** u 接缝：`relief(0, v) == relief(2π, v)`（±1e−6）——角度向只取整数倍频才能成立。 */
    @Test
    fun reliefIsSeamContinuous() {
        var ringOffset = 0
        while (ringOffset <= CarrotMeshBuilder.RINGS) {
            val first = bodyRelief(ringOffset, 0)
            val last = bodyRelief(ringOffset, CarrotMeshBuilder.SEGMENTS)
            assertEquals("环 $ringOffset 的 u 接缝不连续", first, last, 1e-6f)
            ringOffset++
        }
    }

    // -------------------------------- 结节：凸起位置 = 硬度峰值位置（refine-peel-feel 1.4）

    /**
     * **只含结节**的网格（关掉 1.4% 格点起伏）。
     *
     * 取峰必须这么做：格点起伏 1.4% 比结节 1.2% 还高，两者一起算时局部峰值会被噪声推到
     * 别的位置，「峰位对齐」这条判据就测不出真东西（design D2 的「取峰必须关掉既有格点起伏」）。
     */
    private val noduleOnlyMesh: CarrotMeshBuilder.Mesh by lazy {
        CarrotMeshBuilder.build(applyBaseRelief = false)
    }

    /** 从任意网格反解该环该列的 `relief`（与 [bodyRelief] 同一个式子）。 */
    private fun bodyReliefOf(mesh: CarrotMeshBuilder.Mesh, ringOffset: Int, column: Int): Float {
        val v = ringOffset.toFloat() / CarrotMeshBuilder.RINGS
        val wrapped = ((column % CarrotMeshBuilder.SEGMENTS) + CarrotMeshBuilder.SEGMENTS) %
            CarrotMeshBuilder.SEGMENTS
        val vertex = (mesh.gridBodyFirstRing + ringOffset) * mesh.gridColumns + wrapped
        val dx = mesh.positions[vertex * 3] - CarrotGeometry.bendOffset(v)
        val dz = mesh.positions[vertex * 3 + 2]
        val radius = sqrt(dx * dx + dz * dz)
        return radius / CarrotGeometry.halfWidthAt(v) - 1f
    }

    /**
     * ① 4 个结节中心（**网格顶点**上）的凸起 ≥1.0%（实测 = `NODULE_BUMP` = 1.2%），
     * 4 个中垂点 ≤0.2%（那里既不该凸、也不该凹）。
     */
    @Test
    fun noduleCentersBulgeAndMidpointsAreFlat() {
        for (i in 0 until PeelTuning.NODULE_COUNT) {
            val ringOffset = ringOfNodule(i)
            val column = columnOfNodule(i)
            val relief = bodyReliefOf(noduleOnlyMesh, ringOffset, column)
            assertTrue("结节 $i 中心的凸起 $relief < 0.010（凸不出来）", relief >= 0.010f)
            assertEquals(
                "结节 $i 中心的凸起必须是 NODULE_BUMP",
                PeelTuning.NODULE_BUMP,
                relief,
                1e-5f,
            )
        }

        for (a in 0 until PeelTuning.NODULE_COUNT) {
            for (b in a + 1 until PeelTuning.NODULE_COUNT) {
                val delta = wrapU(NoduleField.CENTER_U[b] - NoduleField.CENTER_U[a])
                val midU = CarrotGeometry.wrapU(NoduleField.CENTER_U[a] + delta * 0.5f)
                val midV = (NoduleField.CENTER_V[a] + NoduleField.CENTER_V[b]) * 0.5f
                // 吸附到最近的网格顶点（顶点只落在 j/96 与 0.03 + k/96·0.94 上）
                val ring = Math.round(
                    (midV - CarrotGeometry.CAP_UV_SPAN) / (1f - 2f * CarrotGeometry.CAP_UV_SPAN) *
                        CarrotMeshBuilder.RINGS,
                )
                val column = Math.round(midU * CarrotMeshBuilder.SEGMENTS)
                val relief = abs(bodyReliefOf(noduleOnlyMesh, ring, column))
                assertTrue(
                    "结节 $a 与 $b 的中垂点凸起 $relief > 0.002（结节连成了一条硬带）",
                    relief <= 0.002f,
                )
            }
        }
    }

    /**
     * ② 峰值位置与 `NoduleField` 的结节表**角向 ≤4°、纵向 ≤0.015**
     * （spec 场景「凸起位置就是硬的位置」的几何侧）。
     *
     * 做法：在每个结节中心附近的小窗口里取 `relief` 的 argmax，再把这个 argmax 的
     * `(u, vTex)` 与结节表比较。窗口内除本结节外没有别的核，因此 argmax 就是**采样到的**峰值。
     */
    @Test
    fun nodulePeaksAlignWithNoduleField() {
        for (i in 0 until PeelTuning.NODULE_COUNT) {
            val expectU = NoduleField.CENTER_U[i]
            val expectV = NoduleField.CENTER_V[i]
            val centerRing = ringOfNodule(i)
            val centerColumn = columnOfNodule(i)

            var bestRelief = -Float.MAX_VALUE
            var bestRing = centerRing
            var bestColumn = centerColumn
            var dr = -5
            while (dr <= 5) {
                var dc = -8
                while (dc <= 8) {
                    val relief = bodyReliefOf(noduleOnlyMesh, centerRing + dr, centerColumn + dc)
                    if (relief > bestRelief) {
                        bestRelief = relief
                        bestRing = centerRing + dr
                        bestColumn = centerColumn + dc
                    }
                    dc++
                }
                dr++
            }

            val peakU = CarrotGeometry.wrapU(bestColumn / CarrotMeshBuilder.SEGMENTS.toFloat())
            val peakV = NoduleField.vTexOfRing(bestRing)
            val angleDiffDeg = abs(wrapSigned(peakU - expectU)) * 360f
            val vDiff = abs(peakV - expectV)
            assertTrue(
                "结节 $i 的峰位角向偏差 $angleDiffDeg° > 4°（凸起与硬度错位）",
                angleDiffDeg <= 4f,
            )
            assertTrue("结节 $i 的峰位纵向偏差 $vDiff > 0.015", vDiff <= 0.015f)
            assertTrue("结节 $i 的峰值只有 $bestRelief", bestRelief >= 0.010f)
            // 峰位上的硬度必须也高（同一份数据 → 同一个位置）
            assertTrue(
                "结节 $i 的峰值位置硬度只有 ${NoduleField.hardnessAt(peakU, peakV)}",
                NoduleField.hardnessAt(peakU, peakV) >= 0.85f,
            )
        }
    }

    /** 结节 `i` 所在的**网格环号** `k`（由结节表反解，不写死坐标）。 */
    private fun ringOfNodule(i: Int): Int = Math.round(
        (NoduleField.CENTER_V[i] - CarrotGeometry.CAP_UV_SPAN) /
            (1f - 2f * CarrotGeometry.CAP_UV_SPAN) * CarrotMeshBuilder.RINGS,
    )

    /** 结节 `i` 所在的**网格列号** `j`。 */
    private fun columnOfNodule(i: Int): Int =
        Math.round(NoduleField.CENTER_U[i] * CarrotMeshBuilder.SEGMENTS)

    private fun wrapU(value: Float): Float = CarrotGeometry.wrapU(value)

    /** 折到 `[−0.5, 0.5)` 的角向最短差（与 `NoduleField` 内部同一个折法）。 */
    private fun wrapSigned(value: Float): Float = CarrotGeometry.wrapU(value + 0.5f) - 0.5f
}
