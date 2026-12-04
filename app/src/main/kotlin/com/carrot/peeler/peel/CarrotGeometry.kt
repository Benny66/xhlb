package com.carrot.peeler.peel

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

private const val DEG_TO_RAD = (PI / 180.0).toFloat()

/** 模型空间里的一个点 / 方向。 */
class Point3(val x: Float, val y: Float, val z: Float) {
    override fun toString(): String = "($x, $y, $z)"
}

/**
 * 胡萝卜的**形体真值**（design D2）。
 *
 * 模型空间：最粗处半径 = [MAX_RADIUS]（= 1.0），主体全长 = 5.76，纵向从 +2.88
 * 到 −2.88，两端再各加一段圆头（顶端圆肩 0.20、末端超椭圆钝口 0.32），顶端再叠蒂盘 0.13
 * （轮廓全长 6.41、长径比 3.205、上伸半高 3.21 / 下伸 3.20 / 取景半高 3.205）。
 *
 * **它是 `object`**（design D11.1 / 任务 2.1 + 9.1）：形体只由常量决定、与设备无关，
 * 没有理由每个视口各持一份。`profile` / `halfWidthAt` / `bendOffset` / `surfacePoint` /
 * `uvAt` / `length` / `topCapHeight` / `tipCapHeight` 全部是单例成员，
 * [CarrotMeshBuilder] 与 [CarrotCamera] 走的就是这一份，**不允许各写一套**（D4.1 / 任务 2.3）。
 *
 * 屏幕空间成员（`screenWidth` / `cx` / `carrotTop` / `vAt` / `xAt` / `edgeLeftXAt` …）是 2D 绘制
 * 通路的遗留，已随 2D 通路一起删除；屏幕空间这件事在 3D 里由 [CarrotCamera] 负责。
 *
 * 纯 Kotlin：本文件禁止 import 任何 `android.*`。
 */
object CarrotGeometry {

    /** 最粗处半径（模型空间单位长度，其余尺寸都由它派生）。 */
    const val MAX_RADIUS = 1f

    /** 主体全长的半高（y ∈ [−[halfLength], +[halfLength]]）。 */
    val halfLength: Float = PeelTuning.LENGTH_TO_DIAMETER * MAX_RADIUS

    /** 主体全长（不含两端圆头）。 */
    const val LENGTH_MULTIPLIER = 2f

    /** 主体全长（不含两端圆头）。 */
    val length: Float get() = halfLength * LENGTH_MULTIPLIER

    /**
     * 顶端圆肩的凸起高度 `b` = 0.20 × 最粗处半径（spec 第 8 条：`b ∈ [0.18, 0.22]×`、`b/a = 0.25`）。
     *
     * 帽高与 [PeelTuning.SHOULDER_PROFILE] 一起决定「顶端下方 6% 处的宽度」（0.806）。
     * 上一轮 0.45 配切面 0.55 = 纺锤的上半截，见 [PeelTuning.TOP_CAP_HEIGHT_RATIO] 的说明。
     */
    val topCapHeight: Float = PeelTuning.TOP_CAP_HEIGHT_RATIO * MAX_RADIUS

    /**
     * **末端超椭圆钝口的高度** = 末端半径 `r(1)` = [PeelTuning.MIN_PROFILE]（0.32）。
     *
     * 语义已改（上一轮是「与端点半径等高的**半球**的高度」）：钝口的参数 `s = 相对钝口高度`
     * 落在 `[0, 1]`，钝口半径 `r(s) = r(1)·(1 − s^[PeelTuning.TIP_CAP_EXPONENT])^0.5`，
     * 因此「钝口高度 = 半径」是唯一的自然取值（`s = 1` 恰好在极点收成 0）。
     *
     * 两轮之间这个数值只从 0.28 涨到 0.32，但**形状完全不同**：等半球在 `s = 0.85` 处只剩
     * `0.53·r(1)`（99% 高度处宽度 0.174 → 尖尾），超椭圆指数 3.5 在同一位置还有 `0.66·r(1)`。
     */
    val tipCapHeight: Float = PeelTuning.MIN_PROFILE * MAX_RADIUS

    /**
     * 模型空间包围盒**向上**的半高（含顶端圆肩与蒂盘），= 2.88 + 0.33 = **3.21**。
     *
     * 轮廓最高点现在是**蒂盘顶点**（`帽顶 0.20 + STEM_PROTRUSION 0.13` = 0.33），不是帽顶；
     * **保留为「上伸半高」**：D6 的纵向明暗归一化分母就是它（语义正确）。
     */
    val halfExtentY: Float
        get() = halfLength +
            maxOf(topCapHeight + CarrotMeshBuilder.STEM_PROTRUSION, tipCapHeight)

    /** 模型空间包围盒**向下**的半高：柱身末端 + 末端钝口 = 2.88 + 0.32 = **3.20**。 */
    val bottomExtent: Float
        get() = halfLength + tipCapHeight

    /**
     * 相机取景用的**对称半高** = (上伸 + 下伸) / 2 = **3.205**（D2.7）。
     *
     * 模型上下不对称（上伸 3.21 / 下伸 3.20），按 [halfExtentY] 对称取景只能装下
     * `6.41 / 6.42 = 99.8%` → 整根占屏 69.9%，低于 spec 的 70% 中心值。
     */
    val frameHalf: Float
        get() = (halfExtentY + bottomExtent) * 0.5f

    /**
     * 相机视线注视点的纵坐标 = (上伸 − 下伸) / 2 = **+0.005**（D2.7）。
     *
     * 相机沿 −Z 无俯仰，只把注视点抬这 0.005，整根就居中占据 70% ± 3% 的屏高。
     * 上一轮这个值是 +0.150（上伸 3.39 vs 下伸 3.09 的不对称）；帽高砍掉 0.25 后两端几乎对称。
     */
    val lookAtY: Float
        get() = (halfExtentY - bottomExtent) * 0.5f

    /** 一圈 96 段撑得起 1024 贴图，u 不需要重复（D3.3）。 */
    const val UV_REPEAT_U = 1f

    /** 两端圆头在 uv 里占用的纵向带宽（D3.3）。 */
    const val CAP_UV_SPAN = 0.03f

    /**
     * 柱身半径轮廓（D2.1，逐字对应 design 的双幂加权拟合）。
     *
     * - `v ≤ SHOULDER_V`：`SHOULDER_PROFILE + (1 − SHOULDER_PROFILE)·smoothstep(v / SHOULDER_V)^SHOULDER_GAMMA`
     *   —— 肩部起势，`SHOULDER_V` 是**最粗点**（不是 2D 时代语义里的「肩部终点」）。
     * - `v > SHOULDER_V`：`1 − (1 − MIN_PROFILE)·[TAPER_WEIGHT·t^TAPER_POWER + (1 − TAPER_WEIGHT)·t^TAPER_POWER_TAIL]`，
     *   `t = (v − SHOULDER_V) / (1 − SHOULDER_V)`。两个幂次都 > 1 → 二阶差分恒为负（凹）；
     *   `t = 0` 处导数为 0 → 与肩部 C1 相接、不留折角。
     *
     * **末端不在这里**：`v = 1` 是柱身末端（半径 = [PeelTuning.MIN_PROFILE]），再往下的一段
     * **超椭圆钝口**由 [CarrotMeshBuilder] 按 `r(s) = r(1)·(1 − s^[PeelTuning.TIP_CAP_EXPONENT])^0.5`
     * 生成，高度 = [tipCapHeight]。上一轮的末端是「等高半球」，与 `profile` 是两套口径；
     * 本轮把末端整个交给钝口接管，`profile` 只负责柱身。
     *
     * **MUST NOT 退回单幂**：最优单幂贴表更准，但 `[0.30, 0.40]` 的相对下降不足 4%，
     * `profileHasNoFlatSection` 当场翻红（理由见 design D2.1 的拟合方案表）。
     *
     * **全程连续收窄、没有任何平台段**（本口径实测最小相对下降 4.6145% @ v=0.30，余量 0.61pt）。
     * 2D 时代「中段等宽 60%」的口径已被真机证伪（读作牙膏管，见 design D2.2），
     * 由单测 `profileHasNoFlatSection` 锁死。
     */
    fun profile(v: Float): Float {
        val clamped = v.coerceIn(0f, 1f)
        val shoulderV = PeelTuning.SHOULDER_V
        if (clamped <= shoulderV) {
            if (shoulderV <= 0f) return 1f
            val t = clamped / shoulderV
            val eased = smoothstep(t).pow(PeelTuning.SHOULDER_GAMMA)
            return PeelTuning.SHOULDER_PROFILE +
                (1f - PeelTuning.SHOULDER_PROFILE) * eased
        }
        val span = 1f - shoulderV
        if (span <= 0f) return PeelTuning.MIN_PROFILE
        val t = (clamped - shoulderV) / span
        val weight = PeelTuning.TAPER_WEIGHT
        val taper = weight * t.pow(PeelTuning.TAPER_POWER) +
            (1f - weight) * t.pow(PeelTuning.TAPER_POWER_TAIL)
        return 1f - (1f - PeelTuning.MIN_PROFILE) * taper
    }

    /** `smoothstep(t) = t²(3-2t)`，两端导数为 0。 */
    fun smoothstep(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return c * c * (3f - 2f * c)
    }

    /** v 处的半径（模型空间，最粗处 = [MAX_RADIUS]）。 */
    fun halfWidthAt(v: Float): Float = MAX_RADIUS * profile(v)

    /**
     * v 处中心线相对轴线的横向偏移（模型空间）：`−sin(π·v) × BEND_RATIO × 最粗处半径`。
     * 两端回正、中段向左的 C 形弯曲（D2.1）。
     *
     * **只由常量决定、与 seed 无关**：几何是映射与渲染的共同真值，随 seed 变化会让对应关系在换根瞬间跳变。
     */
    fun bendOffset(v: Float): Float =
        -sin(PI.toFloat() * v.coerceIn(0f, 1f)) * PeelTuning.BEND_RATIO * MAX_RADIUS

    /** [bendOffset] 的别名（D2.3 列出的名字，语义相同：v 处的中心线横向偏移）。 */
    fun centerOffsetX(v: Float): Float = bendOffset(v)

    /** v 处的轴线纵坐标（v = 0 在顶端、v = 1 在末端）。 */
    fun axisY(v: Float): Float = halfLength - v.coerceIn(0f, 1f) * length

    /**
     * 柱面上的解析点（模型空间，**不含**表面凹凸）。
     *
     * 凹凸只有 1%–3% 且环向均值为 0；[CarrotCamera] 的射线求交与网格 revolve 共用同一份
     * `profile`，因此「手指拾取到的表面」与「渲染出来的表面」是同一根胡萝卜（D4.1）。
     *
     * 角度约定：`θ = 0` 在 +X、`θ = 90°` 在 +Z（正对镜头）。
     */
    fun surfacePoint(v: Float, thetaDeg: Float): Point3 {
        val clamped = v.coerceIn(0f, 1f)
        val theta = thetaDeg * DEG_TO_RAD
        val radius = halfWidthAt(clamped)
        return Point3(
            x = bendOffset(clamped) + radius * cos(theta),
            y = axisY(clamped),
            z = radius * sin(theta),
        )
    }

    /**
     * 表面点的 uv：`u = θ / 360`（循环），`v` 在柱身段线性映射到
     * `[CAP_UV_SPAN, 1 − CAP_UV_SPAN]`。D3.3：v = 0 在顶端极点、v = 1 在末端极点，
     * 表皮 / 果肉 / 削皮掩码三者共用同一套 u。
     */
    fun uvAt(v: Float, thetaDeg: Float): FloatArray {
        val clamped = v.coerceIn(0f, 1f)
        val u = wrapU(thetaDeg / 360f)
        val vTex = CAP_UV_SPAN + clamped * (1f - 2f * CAP_UV_SPAN)
        return floatArrayOf(u, vTex)
    }

    /** 把任意「圈数」折进 `[0, 1)`。 */
    fun wrapU(u: Float): Float {
        val wrapped = u % 1f
        return if (wrapped < 0f) wrapped + 1f else wrapped
    }

    /**
     * 柱面上某点的解析法线（模型空间，单位向量，朝外）。
     *
     * `N ∝ dP/dθ × dP/dv`，约掉公因子 r 后是 `(L·cosθ, off'·cosθ + r', L·sinθ)`。
     * 与网格的中心差分法线同源，因此轮廓处的 `|N·V|` 才会趋近 0。
     */
    fun surfaceNormal(v: Float, thetaDeg: Float): Point3 {
        val clamped = v.coerceIn(0f, 1f)
        val theta = thetaDeg * DEG_TO_RAD
        val cosT = cos(theta)
        val sinT = sin(theta)
        val epsilon = 1e-3f
        val rPlus = profile((clamped + epsilon).coerceAtMost(1f))
        val rMinus = profile((clamped - epsilon).coerceAtLeast(0f))
        val dr = (rPlus - rMinus) / (2f * epsilon)
        val bPlus = bendOffset((clamped + epsilon).coerceAtMost(1f))
        val bMinus = bendOffset((clamped - epsilon).coerceAtLeast(0f))
        val db = (bPlus - bMinus) / (2f * epsilon)
        return normalize(
            length * cosT,
            db * cosT + dr,
            length * sinT,
        )
    }

    /** 模型空间单位化，长度退化时给 +Y。 */
    fun normalize(x: Float, y: Float, z: Float): Point3 {
        val len = sqrt(x * x + y * y + z * z)
        if (len < 1e-9f) return Point3(0f, 1f, 0f)
        return Point3(x / len, y / len, z / len)
    }
}
