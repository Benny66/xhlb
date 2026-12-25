package com.carrot.peeler.peel

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

private const val DEG_TO_RAD = (PI / 180.0).toFloat()

/** 模型空间里的一个点 / 方向。 */
class Point3(val x: Float, val y: Float, val z: Float) {
    override fun toString(): String = "($x, $y, $z)"
}

/**
 * 胡萝卜的**形体真值**（integrate-blender-carrot design D2）。
 *
 * 来源从「解析公式」换成 Blender 写实资产的打包网格 `assets/carrot_mesh.bin`（[CarrotMeshAsset]）：
 * 尾部 256 层解析表给出柱身半径轮廓 `profile(v)` 与中心线弯曲 `bendOffset(v)`，
 * 调用点（[CarrotCamera] / [NoduleField] / [PeelSheet3D] / [PeelFeel] / 渲染器）的签名全部不变。
 *
 * 坐标系与口径（从资产实读，见 `assets-src/carrot-blender/README.md`）：
 * - `+Y` 向上：顶端（冠、缨）在 `+Y`，尾尖在 `−Y`；柱身 `y ∈ [−3.10, +3.10]`（全长 6.20）；
 * - 最粗半径 = [MAX_RADIUS] = 1.0，最粗点在 `v ≈ 0.156`（表第 40 层），尾尖 `v = 1` 半径 ≈ 0.068；
 * - 顶端圆肩高 0.29（3.10 → 3.39，平顶切面半径 0.31 上接冠基）、末端钝口高 0.12（3.10 → 3.22）；
 * - 缨叶最高到 `y = +6.08`（`halfExtentY`），取景按含缨整根包围盒居中（[lookAtY] / [frameHalf]）。
 *
 * **uv 方向**：资产 `uv.y` 是 0 = 尾尖、1 = 顶端（柱身带 `[0.03, 0.97]`）；App 的柱身参数 `v`
 * 仍是 0 = 顶端、1 = 尾尖，因此 [uvAt] 的纵向映射是 `vTex = (1 − CAP_UV_SPAN) − v·(1 − 2·CAP_UV_SPAN)`。
 * `u = θ/360` 不变（θ = 0 在 +X、θ = 90° 在 +Z）。
 *
 * 它是 `object`：形体只由资产决定、与设备无关，全应用一份。加载入口两个：
 * - 生产：`CarrotGeometry.install(assets.open("carrot_mesh.bin").readBytes())`（在 [CarrotGlView] 里调用）；
 * - JVM 单测：没显式 install 时，首次访问自动走 [CarrotMeshAsset.loadForTestOrJvm] 读仓库里的 bin。
 *
 * 纯 Kotlin：本文件禁止 import 任何 `android.*`。
 */
object CarrotGeometry {

    /** 最粗处半径（模型空间单位长度，其余尺寸都由它派生）。 */
    const val MAX_RADIUS = 1f

    /** 柱身全长的一半：资产实读 `y ∈ [−3.10, +3.10]`。 */
    const val halfLength: Float = 3.10f

    /** 柱身全长（不含两端圆头）= 6.20。 */
    const val length: Float = halfLength * 2f

    /** 一圈 96 段撑得起 1024 贴图，u 不需要重复。 */
    const val UV_REPEAT_U = 1f

    /** 两端圆头在 uv 里占用的纵向带宽。 */
    const val CAP_UV_SPAN = 0.03f

    @Volatile
    private var installed: CarrotMeshAsset? = null

    /** 加载好的网格资产（没显式 install 时按 JVM 单测路径懒加载）。 */
    val mesh: CarrotMeshAsset
        get() = installed ?: CarrotMeshAsset.loadForTestOrJvm().also { installed = it }

    /** 生产入口：把 assets 里读到的 `carrot_mesh.bin` 字节装上（重复调用会替换）。 */
    fun install(bytes: ByteArray): CarrotMeshAsset {
        val asset = CarrotMeshAsset.parse(bytes)
        installed = asset
        return asset
    }

    /** 直接装上已解析好的资产（单测用）。 */
    fun install(asset: CarrotMeshAsset) {
        installed = asset
    }

    // ---------------------------------------------------------------- 派生尺寸（按网格包围盒）

    /** 顶端圆肩高度 = 网格最高表皮点 − 柱身顶端（3.3898 − 3.10 ≈ 0.29）。 */
    val topCapHeight: Float by lazy { skinMaxY() - halfLength }

    /** 末端钝口高度 = 网格最低点 − 柱身尾端（−3.22 + 3.10 = 0.12）。 */
    val tipCapHeight: Float by lazy { -halfLength - mesh.bboxMin[1] }

    /** 模型空间包围盒**向上**的半高（含缨叶与冠基）= 网格 `maxY` ≈ 6.0765。 */
    val halfExtentY: Float by lazy {
        var maxY = mesh.bboxMax[1]
        val floats = mesh.vertexFloats()
        var i = 0
        while (i < mesh.vertexCount) {
            val y = floats.get(i * CarrotMeshAsset.FLOATS_PER_VERTEX + 1)
            if (y > maxY) maxY = y
            i++
        }
        maxY
    }

    /** 模型空间包围盒**向下**的半高 = −网格 `minY` ≈ 3.22。 */
    val bottomExtent: Float by lazy { -mesh.bboxMin[1] }

    /** 相机取景用的对称半高 = (上伸 + 下伸) / 2 ≈ 4.648（含缨整根占屏 70% 的分母）。 */
    val frameHalf: Float by lazy { (halfExtentY + bottomExtent) * 0.5f }

    /** 相机视线注视点的纵坐标 = (上伸 − 下伸) / 2 ≈ +1.428（含缨包围盒中心）。 */
    val lookAtY: Float by lazy { (halfExtentY - bottomExtent) * 0.5f }

    private fun skinMaxY(): Float {
        val floats = mesh.vertexFloats()
        var maxY = Float.NEGATIVE_INFINITY
        var i = 0
        while (i < mesh.vertexCount) {
            val base = i * CarrotMeshAsset.FLOATS_PER_VERTEX
            if (floats.get(base + CarrotMeshAsset.PART_OFFSET) < 0.25f) {
                val y = floats.get(base + 1)
                if (y > maxY) maxY = y
            }
            i++
        }
        return if (maxY.isFinite()) maxY else halfLength
    }

    // ---------------------------------------------------------------- 解析表（柱身）

    /**
     * 柱身半径轮廓：读打包表（256 层线性插值，最粗层归一化到 1.0）。
     *
     * 实测：`v = 0` → 0.805（顶端切面），`v = 0.156` → 1.0（最粗点），`v = 0.5` → 0.839，
     * `v = 1` → 0.068；最粗点之后逐层严格递减。
     */
    fun profile(v: Float): Float = mesh.tableRadius(v)

    /** `smoothstep(t) = t²(3-2t)`，两端导数为 0。 */
    fun smoothstep(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return c * c * (3f - 2f * c)
    }

    /** v 处的半径（模型空间，最粗处 = [MAX_RADIUS]）。 */
    fun halfWidthAt(v: Float): Float = MAX_RADIUS * profile(v)

    /** v 处中心线的横向偏移（模型空间）：读打包表的截面质心 x（相对最粗层质心）。 */
    fun bendOffset(v: Float): Float = mesh.tableCenterX(v)

    /** [bendOffset] 的别名：v 处的中心线横向偏移。 */
    fun centerOffsetX(v: Float): Float = bendOffset(v)

    /** v 处的轴线纵坐标（v = 0 在顶端、v = 1 在尾尖）。 */
    fun axisY(v: Float): Float = halfLength - v.coerceIn(0f, 1f) * length

    /** 柱面上的解析点（模型空间，不含法线贴图/结节微凸）。角度：θ = 0 在 +X、θ = 90° 在 +Z。 */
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
     * 表面点的 uv：`u = θ / 360`（循环），纵向 `vTex = (1 − CAP_UV_SPAN) − v·(1 − 2·CAP_UV_SPAN)`。
     *
     * 方向由资产决定：`uv.y = 0` 是尾尖极点、`1` 是顶端极点，柱身带落在 `[0.03, 0.97]`；
     * 与 [CarrotMeshAsset] 里顶点的 `uv` 严格一致（掩码、表皮、果肉共用这一套）。
     */
    fun uvAt(v: Float, thetaDeg: Float): FloatArray {
        val clamped = v.coerceIn(0f, 1f)
        val u = wrapU(thetaDeg / 360f)
        val vTex = (1f - CAP_UV_SPAN) - clamped * (1f - 2f * CAP_UV_SPAN)
        return floatArrayOf(u, vTex)
    }

    /** 把任意「圈数」折进 `[0, 1)`。 */
    fun wrapU(u: Float): Float {
        val wrapped = u % 1f
        return if (wrapped < 0f) wrapped + 1f else wrapped
    }

    /** 柱面上某点的解析法线（模型空间，单位向量，朝外）：`(L·cosθ, off'·cosθ + r', L·sinθ)` 归一化。 */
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