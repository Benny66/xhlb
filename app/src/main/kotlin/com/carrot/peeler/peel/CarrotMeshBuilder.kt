package com.carrot.peeler.peel

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 程序化生成胡萝卜网格（纯 Kotlin，禁止 `android.*`）。
 *
 * 从 `spike/CarrotMesh.kt` 演进，按 design D2 / D2.4 / D2.5 / D3.3 重写形体：
 *
 * 1. **主体**按 [CarrotGeometry.profile] revolve——**与 `CarrotCamera` 的射线求交共用同一份
 *    `profile` 与 [CarrotGeometry.bendOffset]**，禁止各写一套（D4.1）。
 * 2. **顶端平顶 + 圆肩**：[TOP_CAP_RINGS] 圈，
 *    `radius = r(0)·(TOP_FLAT_RATIO + (1 − TOP_FLAT_RATIO)·cos(a))`、`y = +L/2 + 0.20·sin(a)`
 *    （`r(0) = SHOULDER_PROFILE = 0.80`、帽高 `TOP_CAP_HEIGHT_RATIO = 0.20`、
 *    平顶比例 `TOP_FLAT_RATIO = 0.45`，都不写死数值）。极点半径 = `0.45·r(0) = 0.36`（**不是 0**），
 *    且极点**与首环同高**（`a = 75°` 处的 `top + capH·sin(75°)`）—— 顶面因此是一块平盘，
 *    而不是球冠 `r0·cos(a)`。
 * 3. **末端超椭圆钝口**：[TIP_CAP_RINGS] 圈，`radius = r(1)·(1 − s^3.5)^0.5`、
 *    `y = −L/2 − 0.32·s`，`s = k/TIP_CAP_RINGS`。钝口高度 = 末端半径 0.32，指数见
 *    [PeelTuning.TIP_CAP_EXPONENT]。**上一轮这里是「与端点半径等高的半球」**，它在最后一个
 *    高度单位里收得太快，99% 高度处只剩 0.174 宽 → 读作尖尾（design D2.4）。
 * 4. **蒂盘**并进**同一个 mesh**：通过逐顶点 `aMaterial`（0 = 表皮 / 1 = 蒂盘）区分，
 *    **不新增 draw call、不改贴图**（D2.4）。
 * 5. **表面凹凸** = 两个**同时含 θ 与 v** 的斜向格点项，峰值 1.4%（spec 第 10 条）。
 *    角度向只取**整数倍频**（3 与 7），保证 u 接缝连续。
 * 6. **UV**：`v = 0` 在顶端极点、`v = 1` 在末端极点，柱身占 `[CAP_UV_SPAN, 1 − CAP_UV_SPAN]`
 *    （修正 spike 里 cap 环 vTex 反序的问题，D3.3）。
 * 7. **法线**用生成后的顶点栅格做中心差分再叉乘——弯曲 / 锥度 / 凹凸自动吃进去。
 */
@Deprecated(
    "程序化回转体网格已由 Blender 写实资产打包网格（CarrotMeshAsset / assets/carrot_mesh.bin）取代；" +
        "渲染器不再调用本类，仅保留旧单测与历史对照。",
)
object CarrotMeshBuilder {

    /** 角度方向段数（绕 Y 轴一周）。96 段 × 1024 贴图 = 一圈 10.7 texel/段，u 不需要重复。 */
    const val SEGMENTS = 96

    /** 长度方向段数（主体 v ∈ [0,1]）。 */
    const val RINGS = 96

    /**
     * 顶端圆肩的细分数。
     *
     * 帽高从 0.42 涨到 0.72 后，4 圈在极点附近只剩 3 个可辨环 → 圆肩会呈折线；
     * 6 圈让可见帽面有 4 条环线（+2 圈 × 97 列 ≈ 0.6k 顶点，可忽略）。本轮帽高砍到 0.20，
     * 帽面更扁，6 圈仍然够用（帽高变小只会让折线更看不出）。
     */
    const val TOP_CAP_RINGS = 6

    /**
     * 顶端平顶的口径比例：极点处半径 = `TOP_FLAT_RATIO × r(0)`，再圆角过渡到柱身。
     *
     * 真实胡萝卜削掉缨后的切口直径约为主体的 **40%–50%**，取 0.45。
     * 这是「顶端是圆台还是尖顶」的开关：置 0 会退回旧行为（球冠，顶点收成一点）。
     */
    const val TOP_FLAT_RATIO = 0.45f

    /** 末端超椭圆钝口的细分数（圈数不变，变的是每一圈的半径取法）。 */
    const val TIP_CAP_RINGS = 6

    /** u 方向的贴图重复次数（D3.3：表皮 / 果肉 / 掩码共用同一套 u，不需要换算）。 */
    const val UV_REPEAT_U = CarrotGeometry.UV_REPEAT_U

    /** 两端圆头在 uv 里占用的纵向带宽。 */
    const val CAP_UV_SPAN = CarrotGeometry.CAP_UV_SPAN

    /** 顶点属性 `aMaterial` 的取值：表皮。 */
    const val MATERIAL_SKIN = 0f

    /** 顶点属性 `aMaterial` 的取值：蒂盘。 */
    const val MATERIAL_STEM = 1f

    /**
     * 蒂盘基准半径 = 该比例 × 最粗处**直径**（0.10 × 2 = **0.20**，直径 = 最粗处的 20%，D2.3）。
     *
     * `MUST NOT` 再往下压：spec 的 16% 是「一眼可辨」的地板，0.20 留 4pt 余量。
     */
    const val STEM_RADIUS_RATIO = 0.10f

    /** A 圈（埋入底圈）半径 = 基准半径。直壁段的水平半径，勘误三删掉了 1.10× 外扩冠环。 */
    const val STEM_SHAFT_BASE_RADIUS = 0.20f

    /**
     * A 圈：**埋进帽面**的底圈，`y = 帽顶 − STEM_BURY_DEPTH`。
     *
     * 埋深 0.07 → 底圈在帽顶下方 0.07，而 0.20 半径处帽面在
     * `0.20·sqrt(1 − (0.20/0.80)²)` = **+0.194**（帽顶之上），接缝仍被帽面盖住：
     * 侧看不漏缝、也看不到一圈「底盘」。帽高从 0.45 砍到 0.20 后帽面更扁，
     * 0.20 半径处的帽面高度从 +0.419 掉到 +0.194，埋深相对变浅但**仍然包住**。
     */
    const val STEM_BURY_DEPTH = 0.07f

    /** B 圈（露出口）相对 A 圈的高度 = 直壁段 0.105（**垂直圆柱侧壁**，不是外扩棱）。 */
    const val STEM_SHAFT_HEIGHT = 0.105f

    /** C 圈（收口圈）相对 B 圈的高度 = 锥形收口段 0.080（收到 65% → 顶部是小圆锥）。 */
    const val STEM_TAPER_HEIGHT = 0.080f

    /** D 圈（顶点）相对 C 圈的高度 = 低穹顶 0.015（**MUST NOT 是平顶**）。 */
    const val STEM_DOME_HEIGHT = 0.015f

    /** 蒂盘顶圈相对基准半径的倍数（0.65 收口，顶部是小圆锥而不是平圆盘）。 */
    const val STEM_TOP_RADIUS_RATIO = 0.65f

    /**
     * 蒂盘顶点**高出帽顶**的高度（D2.4）。
     *
     * 相机无俯仰，蒂盘永远只能被侧看——它靠「高出」才能进轮廓，靠直径看不出。
     * 0.13 世界单位 = 屏上约 38px。`CarrotGeometry.halfExtentY` / [CarrotGeometry.frameHalf]
     * 引用它取景（D2.3）。**由四圈偏移累加得到**：`BURY − BURY + SHAFT…` 见 [buildStemRings]。
     */
    const val STEM_PROTRUSION = 0.13f

    /**
     * 生成好的网格。
     *
     * - [positions]：`[x, y, z]` 连续存放，长度 = 顶点数 × 3
     * - [normals]：同长度，单位向量
     * - [uvs]：`[u, v]` 连续存放，长度 = 顶点数 × 2
     * - [materials]：逐顶点 `aMaterial`（0 = 表皮 / 1 = 蒂盘），长度 = 顶点数
     * - [indices]：`GL_UNSIGNED_SHORT` 三角形索引（顶点数 < 65536）
     */
    class Mesh(
        val positions: FloatArray,
        val normals: FloatArray,
        val uvs: FloatArray,
        val materials: FloatArray,
        val indices: ShortArray,
        /** 主栅格的行数（含两端圆头的中间环，**不含**极点与蒂盘）。 */
        val gridRingCount: Int = 0,
        /** 主栅格每行的列数（= [SEGMENTS] + 1，末列与首列同位）。 */
        val gridColumns: Int = 0,
        /** 主体环（v 从 0 到 1 的 [RINGS] + 1 行）在主栅格里的起始行。 */
        val gridBodyFirstRing: Int = 0,
        /** 主体环的行数（= [RINGS] + 1）。 */
        val gridBodyRingCount: Int = 0,
    ) {
        val vertexCount: Int get() = positions.size / 3
        val indexCount: Int get() = indices.size
        val triangleCount: Int get() = indices.size / 3
    }

    /** 一行顶点环：绕 Y 轴一圈的圆心横坐标、高度、半径，以及该环的 uv.v 与材质。 */
    private class Ring(
        val centerX: Float,
        val y: Float,
        val radius: Float,
        val vTex: Float,
        /** 主体参数 v（0 = 顶端、1 = 末端），凹凸噪声按它取值。 */
        val v: Float,
        val relief: Boolean,
        val material: Float,
    )

    // ---- 表面凹凸的构型（design D4-A，spec 第 10 条） ----
    //
    // 每一项都是 `sin(kθ + φ)·sin(2π·m·v + ψ)`：**θ 与 v 同时进入**，缺一不可。
    // `k` 必须是整数（u 接缝连续），`m` 是纵向周期数（不必是整数，但取整数便于算波长）。

    /** 一圈（2π）的两倍，纵向周期的换算系数。 */
    private const val TWO_PI = (PI * 2.0).toFloat()

    /** 项 A 的幅度（占最粗处半径）。A + B = 0.014 = 1.4%，落在 spec 的 [1%, 3%] 内。 */
    private const val RELIEF_A_AMPLITUDE = 0.008f

    /** 项 A 的角度向倍频（整数 → u 接缝连续；屏上约 610px 弧长）。 */
    private const val RELIEF_A_LOWER_ORDER = 3f

    /** 项 A 的角度向相位。 */
    private const val RELIEF_A_THETA_PHASE = 1.7f

    /** 项 A 的纵向周期数（屏上约 275px）。 */
    private const val RELIEF_A_V_CYCLES = 6f

    /** 项 A 的纵向相位。 */
    private const val RELIEF_A_V_PHASE = 0.4f

    /** 项 B 的幅度（占最粗处半径）。 */
    private const val RELIEF_B_AMPLITUDE = 0.006f

    /** 项 B 的角度向倍频（整数 → u 接缝连续；屏上约 260px 弧长）。 */
    private const val RELIEF_B_LOWER_ORDER = 7f

    /** 项 B 的角度向相位。 */
    private const val RELIEF_B_THETA_PHASE = -0.9f

    /** 项 B 的纵向周期数（屏上约 150px）。 */
    private const val RELIEF_B_V_CYCLES = 11f

    /** 项 B 的纵向相位。 */
    private const val RELIEF_B_V_PHASE = 2.2f

    /**
     * 表皮凹凸 `relief(θ, vTex)` = 既有 1.4% 格点项 + **4 个结节**（refine-peel-feel 批 1）。
     *
     * **格点项**（design D4-A，spec 第 10 条）：两个「θ 与 v 都变化」的斜向格点项，各自是
     * `sin(kθ + φ)·sin(2π·m·v + ψ)` 的乘积——屏幕上是一小块一小块的斜向鼓包，既不是环、也不是棱。
     *
     * - 幅度：`max|relief| = 0.008 + 0.006 = 0.014`（1.4%，spec 要求 1%–3%）；网格实测 0.01376。
     * - 角度向只用整数倍频 3 与 7：`θ = 0` 与 `θ = 2π` 处取值必然相同，u 接缝不跳。
     * - 波长：角度向 1/3 与 1/7 圈（屏上 ≈610px / 260px 弧长），纵向 6 与 11 个周期
     *   （屏上 ≈275px / 150px）——比上一轮密得多，这是「细密、几乎看不出」的一半来源。
     *
     * **结节项**：`NoduleField.bump(u, vTex)`，峰值 1.2%（`NODULE_BUMP`），4 个中心落在网格
     * 顶点上。**必须传 `vTex`（纹理 v）而不是柱身参数 `v`**——结节场与 `PeelMask` 的行、
     * 与贴图用的是同一套纹理 v，传柱身 v 会整体偏移，凸起与削痕就错位了（design D2）。
     * 合计峰值 1.4% + 1.2% = 2.6%，仍在 `SURFACE_RELIEF_MAX = 3%` 之内。
     *
     * **上一轮的构型为什么错**（`sin(2θ+6.1v)`、`sin(5θ−11.7v)`、`sin(3θ+29.3v)`、
     * **`sin(53.0·v)`** + 一个 3 瓣缓变项）：最后一项**只随 v 变化**，在屏幕上是一圈圈
     * **横向波纹**；另外三项的相位随 v 线性漂移，形成**斜向流痕**；一个缓变 3 瓣项则是一条条
     * **贯通全长的竖直棱**。三者叠加就是「融化的蜡 / 木纹」的几何签名。
     * **MUST NOT 再引入只随 v 变化或只随 θ 变化的项**（spec 第 10 条后两条硬约束）。
     *
     * @param applyBaseRelief **仅供测试**：`false` 时只留结节项（关掉 1.4% 格点起伏），
     *   让「凸起峰值位置 = 结节中心」这条判据不被格点噪声淹没（design D2 的「取峰必须关掉既有
     *   格点起伏」）。生产路径永远走默认值 `true`。
     */
    private fun relief(theta: Float, v: Float, vTex: Float, applyBaseRelief: Boolean): Float {
        val u = CarrotGeometry.wrapU(theta / TWO_PI)
        val nodules = NoduleField.bump(u, vTex)
        if (!applyBaseRelief) return nodules
        val tierA = RELIEF_A_AMPLITUDE *
            sin(RELIEF_A_LOWER_ORDER * theta + RELIEF_A_THETA_PHASE) *
            sin(TWO_PI * RELIEF_A_V_CYCLES * v + RELIEF_A_V_PHASE)
        val tierB = RELIEF_B_AMPLITUDE *
            sin(RELIEF_B_LOWER_ORDER * theta + RELIEF_B_THETA_PHASE) *
            sin(TWO_PI * RELIEF_B_V_CYCLES * v + RELIEF_B_V_PHASE)
        return tierA + tierB + nodules
    }

    /**
     * 生成整根网格。
     *
     * @param applyBaseRelief **仅供测试**的开关（默认 `true`）：`false` 时只叠加结节、不叠加
     *   1.4% 格点起伏，供 `CarrotMeshBuilderTest` 取结节峰值位置；生产路径永远走默认值。
     */
    fun build(applyBaseRelief: Boolean = true): Mesh {
        val r0 = CarrotGeometry.profile(0f)
        val r1 = CarrotGeometry.profile(1f)
        val top = CarrotGeometry.halfLength
        val bottom = -CarrotGeometry.halfLength
        val halfPi = (PI / 2.0).toFloat()

        val rings = ArrayList<Ring>(TOP_CAP_RINGS + RINGS + 1 + TIP_CAP_RINGS)

        // 顶端圆肩：从极点下方往肩部排（环列表必须**按 y 单调下降**，否则中心差分会把法线算反），
        // 极点本身单独一个顶点，避免退化三角形。
        //
        // **顶面必须留平面**：旧实现 `radius = r0 · cos(a)` 是球冠，极点半径恒为 0 —— 帽高 0.45 时
        // 球冠饱满、蒂盘盖住顶点，看着像圆台；帽高砍到 0.20 后球冠变扁、顶点裸露，就成了一根尖顶。
        // 真实胡萝卜削掉缨后是**一个圆形切口**，所以极点处保留 [TOP_FLAT_RATIO] × r0 的平顶，
        // 再圆角过渡到柱身。
        for (k in TOP_CAP_RINGS - 1 downTo 1) {
            val a = (k.toFloat() / TOP_CAP_RINGS) * halfPi
            rings += Ring(
                centerX = CarrotGeometry.bendOffset(0f),
                y = top + CarrotGeometry.topCapHeight * sin(a),
                radius = r0 * (TOP_FLAT_RATIO + (1f - TOP_FLAT_RATIO) * cos(a)),
                vTex = CAP_UV_SPAN * (1f - sin(a)),
                v = 0f,
                relief = false,
                material = MATERIAL_SKIN,
            )
        }

        // 主体：v 从 0（最粗点之上、肩部起势的顶端）到 1（钝口）
        for (i in 0..RINGS) {
            val v = i.toFloat() / RINGS
            rings += Ring(
                centerX = CarrotGeometry.bendOffset(v),
                y = CarrotGeometry.axisY(v),
                radius = CarrotGeometry.halfWidthAt(v),
                vTex = CAP_UV_SPAN + v * (1f - 2f * CAP_UV_SPAN),
                v = v,
                relief = true,
                material = MATERIAL_SKIN,
            )
        }

        // 末端**超椭圆钝口**（D2.4）：`radius = r1·(1 − s^3.5)^0.5`、`y = bottom − tipCapHeight·s`、
        // `s = k / TIP_CAP_RINGS`。钝口高度 = 末端半径（0.32），s = 1 恰好在极点收成 0。
        // 与上一轮「等高半球」的区别：半球在 s = 0.85 处只剩 0.53·r1（99% 高度处读作尖尾），
        // 超椭圆指数 3.5 在同一位置还有 0.66·r1 —— **最后 2–3% 才快速收圆**。
        // **y 必须保持单调下降**：中心差分法线依赖「环序 = y 递减」这个前提。
        // vTex 映射不变（仍在 [1 − CAP_UV_SPAN, 1] 内按 sin(a) 分布，a = s·π/2）。
        for (k in 1 until TIP_CAP_RINGS) {
            val s = k.toFloat() / TIP_CAP_RINGS
            val a = s * halfPi
            val radiusRatio = (1f - s.pow(PeelTuning.TIP_CAP_EXPONENT)).pow(0.5f)
            rings += Ring(
                centerX = CarrotGeometry.bendOffset(1f),
                y = bottom - CarrotGeometry.tipCapHeight * s,
                radius = r1 * radiusRatio,
                vTex = (1f - CAP_UV_SPAN) + CAP_UV_SPAN * sin(a),
                v = 1f,
                relief = false,
                material = MATERIAL_SKIN,
            )
        }

        // 蒂盘（D2.4 勘误三/四）：四圈剖面，y 一律写成「帽顶 ± 偏移」，**不许写死**：
        //   A 埋入底圈 = 帽顶 − BURY(0.07)，半径 Rs
        //   B 露出口   = A + SHAFT(0.105)，半径 Rs（垂直圆柱侧壁，**没有外扩冠环**）
        //   C 收口圈   = B + TAPER(0.080)，半径 0.65·Rs
        //   D 顶点     = C + DOME(0.015)，半径 0 → 高出帽顶 0.13 = STEM_PROTRUSION
        // 勘误三删掉了 1.10× 外扩棱：那一圈亮边 + 平顶圆盘就是「瓶盖 / 创可贴」观感的全部来源，
        // **颜色改不动它，几何才能**。
        val stemRadius = STEM_SHAFT_BASE_RADIUS
        val capApexY = top + CarrotGeometry.topCapHeight
        val stemBaseY = capApexY - STEM_BURY_DEPTH
        val stemRings = arrayListOf(
            Ring(0f, stemBaseY, stemRadius, 0f, 0f, false, MATERIAL_STEM),
            Ring(
                0f,
                stemBaseY + STEM_SHAFT_HEIGHT,
                stemRadius,
                0f,
                0f,
                false,
                MATERIAL_STEM,
            ),
            Ring(
                0f,
                stemBaseY + STEM_SHAFT_HEIGHT + STEM_TAPER_HEIGHT,
                stemRadius * STEM_TOP_RADIUS_RATIO,
                0f,
                0f,
                false,
                MATERIAL_STEM,
            ),
        )
        val stemApexY =
            stemBaseY + STEM_SHAFT_HEIGHT + STEM_TAPER_HEIGHT + STEM_DOME_HEIGHT

        val columns = SEGMENTS + 1 // 末列与首列同位，只为让 u 从 0 连续走到 UV_REPEAT_U
        val ringCount = rings.size
        val gridVertexCount = ringCount * columns
        val stemVertexCount = stemRings.size * columns

        val apexTop = gridVertexCount
        val apexTip = gridVertexCount + 1
        val stemBase = gridVertexCount + 2
        val stemApex = stemBase + stemVertexCount

        val vertexCount = stemApex + 1
        val positions = FloatArray(vertexCount * 3)
        val normals = FloatArray(vertexCount * 3)
        val uvs = FloatArray(vertexCount * 2)
        val materials = FloatArray(vertexCount)

        val twoPi = (PI * 2.0).toFloat()

        // ---- 位置 ----
        for (i in 0 until ringCount) {
            val ring = rings[i]
            for (j in 0 until columns) {
                val theta = j.toFloat() / SEGMENTS * twoPi
                val wobble = if (ring.relief) 1f + relief(theta, ring.v, ring.vTex, applyBaseRelief) else 1f
                val radius = ring.radius * wobble
                val target = (i * columns + j) * 3
                positions[target] = ring.centerX + radius * cos(theta)
                positions[target + 1] = ring.y
                positions[target + 2] = radius * sin(theta)
                materials[i * columns + j] = ring.material
            }
        }
        // **极点必须与首环同高**：这是「顶端是平盘还是漏斗」的开关。
        // 旧实现把极点放在帽顶最高处（top + topCapHeight），而首环在 top + capH·sin(75°)，
        // 两者差 0.034·capH —— 帽高 0.45 时只是一点点凸起，帽高砍到 0.20 后就显形成漏斗。
        val topFirstRingY = top + CarrotGeometry.topCapHeight *
            sin(((TOP_CAP_RINGS - 1).toFloat() / TOP_CAP_RINGS) * (PI.toFloat() / 2f))
        setVertex(positions, apexTop, CarrotGeometry.bendOffset(0f), topFirstRingY, 0f)
        setVertex(positions, apexTip, CarrotGeometry.bendOffset(1f), bottom - CarrotGeometry.tipCapHeight, 0f)

        for (i in stemRings.indices) {
            val ring = stemRings[i]
            for (j in 0 until columns) {
                val theta = j.toFloat() / SEGMENTS * twoPi
                val target = ((stemBase + i * columns) + j) * 3
                positions[target] = ring.centerX + ring.radius * cos(theta)
                positions[target + 1] = ring.y
                positions[target + 2] = ring.radius * sin(theta)
                materials[stemBase + i * columns + j] = ring.material
            }
        }
        setVertex(positions, stemApex, 0f, stemApexY, 0f)
        // 蒂盘顶点也必须带 aMaterial = 1，否则 `materials` 的默认值 0（表皮）会让
        // 「高出帽顶的那 0.10」变成表皮色——真机上就退回成「像素级绿点」（D2.4）。
        materials[stemApex] = MATERIAL_STEM

        // ---- 法线：对生成后的顶点栅格做中心差分再叉乘 ----
        val du = FloatArray(3)
        val dv = FloatArray(3)
        for (i in 0 until ringCount) {
            for (j in 0 until columns) {
                val jp = (j + 1) % SEGMENTS
                val jm = (j - 1 + SEGMENTS) % SEGMENTS
                sub(positions, columns, 0, i, jp, i, jm, du)
                val up = i - 1
                val down = i + 1
                when {
                    up >= 0 && down < ringCount -> sub(positions, columns, 0, down, j, up, j, dv)
                    down < ringCount -> sub(positions, columns, 0, down, j, i, j, dv)
                    else -> sub(positions, columns, 0, i, j, up, j, dv)
                }
                writeCross(du, dv, normals, (i * columns + j) * 3, i == 0)
            }
        }
        setVertex(normals, apexTop, 0f, 1f, 0f)
        setVertex(normals, apexTip, 0f, -1f, 0f)

        // 蒂盘栅格的环序是**自下而上**（与主栅格相反），因此 dv 要取 `p(up) − p(down)`：
        // 差分方向必须与主栅格一致（指向 −Y），否则 `cross(du, dv)` 会给出朝内的法线。
        for (i in stemRings.indices) {
            for (j in 0 until columns) {
                val jp = (j + 1) % SEGMENTS
                val jm = (j - 1 + SEGMENTS) % SEGMENTS
                sub(positions, columns, stemBase, i, jp, i, jm, du)
                val up = i - 1
                val down = i + 1
                when {
                    up >= 0 && down < stemRings.size ->
                        sub(positions, columns, stemBase, up, j, down, j, dv)
                    down < stemRings.size ->
                        sub(positions, columns, stemBase, i, j, down, j, dv)
                    else ->
                        sub(positions, columns, stemBase, up, j, i, j, dv)
                }
                writeCross(du, dv, normals, (stemBase + i * columns + j) * 3, i == 0)
            }
        }
        setVertex(normals, stemApex, 0f, 1f, 0f)

        // ---- uv ----
        for (i in 0 until ringCount) {
            val vTex = rings[i].vTex
            for (j in 0 until columns) {
                val target = (i * columns + j) * 2
                uvs[target] = j.toFloat() / SEGMENTS * UV_REPEAT_U
                uvs[target + 1] = vTex
            }
        }
        uvs[apexTop * 2] = 0f
        uvs[apexTop * 2 + 1] = 0f
        uvs[apexTip * 2] = 0f
        uvs[apexTip * 2 + 1] = 1f
        for (i in stemRings.indices) {
            for (j in 0 until columns) {
                val target = (stemBase + i * columns + j) * 2
                uvs[target] = j.toFloat() / SEGMENTS * UV_REPEAT_U
                uvs[target + 1] = 0f
            }
        }
        uvs[stemApex * 2] = 0f
        uvs[stemApex * 2 + 1] = 0f

        // ---- 索引 ----
        val quadCount = (ringCount - 1) * SEGMENTS + stemRings.size * SEGMENTS
        val fanCount = SEGMENTS * 3
        val indices = ShortArray(quadCount * 6 + fanCount)
        var k = 0

        // 柱身 / 圆头：每个四边形切成两个三角形，逆时针朝外
        for (i in 0 until ringCount - 1) {
            for (j in 0 until SEGMENTS) {
                k = quad(
                    indices, k,
                    i * columns + j,
                    i * columns + j + 1,
                    (i + 1) * columns + j,
                    (i + 1) * columns + j + 1,
                )
            }
        }
        // 顶端极点扇形（第三个退化角与极点重合，故只有一个三角形）。
        // 绕序保持 `(apex, j+1, j)` 不动 —— 它与顶点法线 `(0,1,0)` 同向（有测试守着）。
        // 「顶端开成漏斗」的正确修法是把**极点降到与首环同高**（见上面的 apexTop y），
        // 让顶面成为一个平盘；翻绕序只会让法线与绕序相反、光照发暗。
        for (j in 0 until SEGMENTS) {
            k = triangle(indices, k, apexTop, j + 1, j)
        }
        // 末端极点扇形
        val lastRing = (ringCount - 1) * columns
        for (j in 0 until SEGMENTS) {
            k = triangle(indices, k, lastRing + j, lastRing + j + 1, apexTip)
        }
        // 蒂盘：环序自下而上（与主栅格相反），因此四边形必须**反向**绕序，否则
        // 背面剔除会把可见的一侧剔掉、只留下一条"翅膀"状残片（真机上就是这样露出来的）。
        for (i in 0 until stemRings.size - 1) {
            for (j in 0 until SEGMENTS) {
                k = quad(
                    indices, k,
                    stemBase + i * columns + j,
                    stemBase + (i + 1) * columns + j,
                    stemBase + i * columns + j + 1,
                    stemBase + (i + 1) * columns + j + 1,
                )
            }
        }
        // 蒂盘顶盖
        val stemTopRing = stemBase + (stemRings.size - 1) * columns
        for (j in 0 until SEGMENTS) {
            k = triangle(indices, k, stemApex, stemTopRing + j + 1, stemTopRing + j)
        }

        return Mesh(
            positions = positions,
            normals = normals,
            uvs = uvs,
            materials = materials,
            indices = indices,
            gridRingCount = ringCount,
            gridColumns = columns,
            gridBodyFirstRing = TOP_CAP_RINGS - 1,
            gridBodyRingCount = RINGS + 1,
        )
    }

    private fun triangle(indices: ShortArray, cursor: Int, a: Int, b: Int, c: Int): Int {
        indices[cursor] = a.toShort()
        indices[cursor + 1] = b.toShort()
        indices[cursor + 2] = c.toShort()
        return cursor + 3
    }

    private fun quad(
        indices: ShortArray,
        cursor: Int,
        a: Int,
        b: Int,
        c: Int,
        d: Int,
    ): Int {
        indices[cursor] = a.toShort()
        indices[cursor + 1] = b.toShort()
        indices[cursor + 2] = c.toShort()
        indices[cursor + 3] = b.toShort()
        indices[cursor + 4] = d.toShort()
        indices[cursor + 5] = c.toShort()
        return cursor + 6
    }

    private fun setVertex(target: FloatArray, vertex: Int, x: Float, y: Float, z: Float) {
        target[vertex * 3] = x
        target[vertex * 3 + 1] = y
        target[vertex * 3 + 2] = z
    }

    /** `out = cross(du, dv)` 归一化后写进 [normals]；退化时按 [upward] 给 ±Y。 */
    private fun writeCross(
        du: FloatArray,
        dv: FloatArray,
        normals: FloatArray,
        target: Int,
        upward: Boolean,
    ) {
        val nx = du[1] * dv[2] - du[2] * dv[1]
        val ny = du[2] * dv[0] - du[0] * dv[2]
        val nz = du[0] * dv[1] - du[1] * dv[0]
        val len = sqrt(nx * nx + ny * ny + nz * nz)
        if (len < 1e-9f) {
            normals[target] = 0f
            normals[target + 1] = if (upward) 1f else -1f
            normals[target + 2] = 0f
            return
        }
        normals[target] = nx / len
        normals[target + 1] = ny / len
        normals[target + 2] = nz / len
    }

    /**
     * `out = src[ringA, colA] - src[ringB, colB]`，按 [columns] 列的行主序排布，
     * 顶点数组起点为 [baseVertex]（蒂盘不是从 0 开始的独立栅格）。
     */
    private fun sub(
        src: FloatArray,
        columns: Int,
        baseVertex: Int,
        ringA: Int,
        colA: Int,
        ringB: Int,
        colB: Int,
        out: FloatArray,
    ) {
        val ia = (baseVertex + ringA * columns + colA) * 3
        val ib = (baseVertex + ringB * columns + colB) * 3
        out[0] = src[ia] - src[ib]
        out[1] = src[ia + 1] - src[ib + 1]
        out[2] = src[ia + 2] - src[ib + 2]
    }
}
