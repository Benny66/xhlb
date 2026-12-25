package com.carrot.peeler.peel

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

private const val DEG_TO_RAD = (PI / 180.0).toFloat()
private const val RAD_TO_DEG = (180.0 / PI).toFloat()
private const val TWO_PI = (PI * 2.0).toFloat()

/**
 * 固定相机 + 拾取（纯 Kotlin，禁止 `android.*`）。
 *
 * 相机固定、**转的是胡萝卜**（design 的 Non-Goal）：`(0, lookAtY, d)` 注视 `(0, lookAtY, 0)`、
 * `up = +Y`、无俯仰。`d = (frameHalf / 0.70) / tan(17.5°)`、`frameHalf = 3.24`、
 * `lookAtY = +0.150` —— 模型上下不对称（上伸 3.39 / 下伸 3.09），对称取景只能占屏 66.9%，
 * 抬注视点后整根才真的占 70%（D2.3 末尾 / D6）。
 *
 * 本类输出的三个矩阵（[projectionMatrix] / [viewProjection] / [modelMatrix]）是 `FloatArray(16)`
 * 列主序，**直接交给 `glUniformMatrix4fv`**；渲染端不得另算一套（D11 风险表：两套矩阵 = 系统性错位）。
 * [project] 与 [pick] 走的是同一条矩阵链，这是 `projectThenPickRoundTrip` 能成立的前提。
 *
 * [pick] 按 design D4.1：屏幕 → NDC → 相机射线 → 反旋转到本体坐标 → 64 步扫描 + 12 次二分
 * （判据 `f(t) = horiz² − r(v)²`）→ 侧壁无命中时解析求两个圆头 → 命中圆头时 `v` 钳制到 0/1。
 *
 * **[SurfaceHit.point] / [SurfaceHit.normal] 是本体经过 pose 之后的坐标**（与屏幕上看到的同一个
 * 空间），因此 `|N·V|` 可以直接用相机位置算，不需要再做一次变换。
 */
class CarrotCamera(
    val viewportWidth: Int = DEFAULT_VIEWPORT_WIDTH,
    val viewportHeight: Int = DEFAULT_VIEWPORT_HEIGHT,
) {

    /** 视口宽高比，透视矩阵用。 */
    val aspect: Float =
        viewportWidth.toFloat() / viewportHeight.coerceAtLeast(1).toFloat()

    /** 相机到注视平面的距离（模型空间单位）：`d = (frameHalf / 0.70) / tan(17.5°)` = 14.680。 */
    val distance: Float =
        (CarrotGeometry.frameHalf / FRAME_COVERAGE) / tan(HALF_FOV_RAD)

    /** 相机位置（世界坐标）。视线沿 −Z 无俯仰，只把注视点抬到 [CarrotGeometry.lookAtY]。 */
    val cameraX: Float get() = 0f
    val cameraY: Float get() = lookAtY
    val cameraZ: Float get() = distance

    /** 相机视线的纵坐标 = `CarrotGeometry.lookAtY`（= +0.150）。 */
    val lookAtY: Float get() = CarrotGeometry.lookAtY

    // ------------------------------------------------------------------ 矩阵

    /** 透视矩阵（列主序，直接给 `glUniformMatrix4fv`）。 */
    fun projectionMatrix(out: FloatArray = FloatArray(16)): FloatArray {
        val f = 1f / tan(HALF_FOV_RAD)
        val depth = FAR_PLANE - NEAR_PLANE
        out.fill(0f)
        out[0] = f / aspect
        out[5] = f
        out[10] = (FAR_PLANE + NEAR_PLANE) / (NEAR_PLANE - FAR_PLANE)
        // 列主序：P[3][2] = -1 在 m[2*4+3] = m[11]，P[2][3] = 2fn/(n−f) 在 m[3*4+2] = m[14]
        out[11] = -1f
        out[14] = -(2f * FAR_PLANE * NEAR_PLANE) / depth
        return out
    }

    /**
     * 视图矩阵：把世界平移 (0, −lookAtY, −d)（相机 `(0, lookAtY, d)` 沿 −Z 看 `(0, lookAtY, 0)`）。
     *
     * 上下不对称的取景就靠这一个平移量：`lookAtY = +0.150` 让整根（上伸 3.39 / 下伸 3.09）
     * 居中占据 70% 屏高（D2.3 末尾、D6）。
     */
    fun viewMatrix(out: FloatArray = FloatArray(16)): FloatArray {
        out.fill(0f)
        out[0] = 1f
        out[5] = 1f
        out[10] = 1f
        out[13] = -lookAtY
        out[14] = -distance
        out[15] = 1f
        return out
    }

    /**
     * 模型矩阵：`T(offsetX, offsetY) · S(scale) · Ry(rotationDeg)`。
     *
     * 绕 **+Y 正向**旋转：正面点 `(0, y, R)` 转到 `x' = R·sinφ > 0`，即「手指向右 → 胡萝卜
     * 正面表面向右移动」（D7）。
     */
    fun modelMatrix(pose: CarrotPose, out: FloatArray = FloatArray(16)): FloatArray {
        val theta = pose.rotationDeg * DEG_TO_RAD
        val c = cos(theta) * pose.scale
        val s = sin(theta) * pose.scale
        out.fill(0f)
        out[0] = c
        out[2] = -s
        out[5] = pose.scale
        out[8] = s
        out[10] = c
        out[12] = pose.offsetX
        out[13] = pose.offsetY
        out[15] = 1f
        return out
    }

    /** `projection × view × model`，直接给 `glUniformMatrix4fv`。 */
    fun viewProjection(pose: CarrotPose, out: FloatArray = FloatArray(16)): FloatArray {
        val vp = FloatArray(16)
        multiply(vp, projectionMatrix(FloatArray(16)), viewMatrix(FloatArray(16)))
        return multiply(out, vp, modelMatrix(pose, FloatArray(16)))
    }

    // ---------------------------------------------------------------- 投影

    /** 模型空间点 → 屏幕像素坐标 `[px, py]`（py 向下）。 */
    fun project(pose: CarrotPose, x: Float, y: Float, z: Float): FloatArray {
        val mvp = viewProjection(pose, FloatArray(16))
        val cx = mvp[0] * x + mvp[4] * y + mvp[8] * z + mvp[12]
        val cy = mvp[1] * x + mvp[5] * y + mvp[9] * z + mvp[13]
        val cw = mvp[3] * x + mvp[7] * y + mvp[11] * z + mvp[15]
        if (abs(cw) < 1e-9f) return floatArrayOf(Float.NaN, Float.NaN)
        val ndcX = cx / cw
        val ndcY = cy / cw
        return floatArrayOf(
            (ndcX + 1f) * 0.5f * viewportWidth,
            (1f - ndcY) * 0.5f * viewportHeight,
        )
    }

    // ---------------------------------------------------------------- 拾取

    /**
     * 屏幕像素 → 本体表面命中。
     *
     * 返回 null 表示射线没有与胡萝卜相交（轮廓外拖动因此**不会**削皮）。
     */
    fun pick(pose: CarrotPose, px: Float, py: Float): SurfaceHit? {
        if (!px.isFinite() || !py.isFinite()) return null
        val ndcX = 2f * px / viewportWidth - 1f
        val ndcY = 1f - 2f * py / viewportHeight
        val tanHalf = tan(HALF_FOV_RAD)

        // 相机空间射线
        var dirX = ndcX * tanHalf * aspect
        var dirY = ndcY * tanHalf
        var dirZ = -1f
        val dirLen = sqrt(dirX * dirX + dirY * dirY + dirZ * dirZ)
        dirX /= dirLen
        dirY /= dirLen
        dirZ /= dirLen

        // 反解到本体坐标（与 modelMatrix / viewMatrix 严格互逆）；射线起点 = 相机位置
        // `(0, lookAtY, d)`，因此 y 分量要减去 lookAtY 与 pose 的位移。
        val theta = pose.rotationDeg * DEG_TO_RAD
        val cosT = cos(theta)
        val sinT = sin(theta)
        val invScale = 1f / pose.scale
        val ox = (0f - pose.offsetX) * invScale
        val oy = (lookAtY - pose.offsetY) * invScale
        val oz = distance * invScale
        val originX = cosT * ox - sinT * oz
        val originY = oy
        val originZ = sinT * ox + cosT * oz
        val dx = cosT * dirX - sinT * dirZ
        val dy = dirY
        val dz = sinT * dirX + cosT * dirZ

        val side = if (abs(dy) < TINY_DIR_Y) {
            pickAtFixedHeight(originX, originY, originZ, dx, dy, dz)
        } else {
            pickSide(originX, originY, originZ, dx, dy, dz)
        }
        val local = side ?: pickCaps(originX, originY, originZ, dx, dy, dz) ?: return null
        return toWorld(pose, local)
    }

    /**
     * 侧壁扫描：把 t 限制到「主体高度区间（v ∈ [0,1]）」∩「本体包围球的弦」，
     * 64 步等距扫描 + 12 次二分。
     *
     * 与包围球求交这一步是必需的：`|dir.y|` 很小（手指在屏幕上下来回）时 `v ∈ [0,1]`
     * 对应的 t 区间长达数千单位，直接 64 等分会整整跨过本体、把命中漏掉。
     */
    private fun pickSide(
        ox: Float,
        oy: Float,
        oz: Float,
        dx: Float,
        dy: Float,
        dz: Float,
    ): LocalHit? {
        val sphere = boundingSphereRange(ox, oy, oz, dx, dy, dz) ?: return null
        val tTop = (CarrotGeometry.halfLength - oy) / dy
        val tBottom = (-CarrotGeometry.halfLength - oy) / dy
        val lo = max(sphere[0], min(tTop, tBottom))
        val hi = min(sphere[1], max(tTop, tBottom))
        if (!(hi > lo)) return null

        val span = hi - lo
        var previousF = bodyFunction(ox, oy, oz, dx, dy, dz, lo)
        var bestIndex = 0
        var bestF = previousF
        var i = 1
        while (i <= SCAN_STEPS) {
            val t = lo + span * i.toFloat() / SCAN_STEPS
            val f = bodyFunction(ox, oy, oz, dx, dy, dz, t)
            if (f < bestF) {
                bestF = f
                bestIndex = i
            }
            if (f < 0f && previousF >= 0f) {
                val from = lo + span * (i - 1).toFloat() / SCAN_STEPS
                return hitFromT(ox, oy, oz, dx, dy, dz, bisect(ox, oy, oz, dx, dy, dz, from, t))
            }
            previousF = f
            i++
        }

        // 掠射：`f` 只是贴到 0 而没穿越（手指正好压在轮廓线上）。
        // 放一点容差，否则真机上「轮廓线附近削不动」；容差远小于 1 个屏幕像素。
        if (bestF > GRAZING_EPSILON) return null
        val windowLo = lo + span * max(0, bestIndex - 1).toFloat() / SCAN_STEPS
        val windowHi = lo + span * min(SCAN_STEPS, bestIndex + 1).toFloat() / SCAN_STEPS
        return hitFromT(
            ox, oy, oz, dx, dy, dz,
            refineMinimum(ox, oy, oz, dx, dy, dz, windowLo, windowHi),
        )
    }

    /** 射线与「以原点为中心、半径 [BOUNDING_RADIUS] 的包围球」的交区间。`d` 必须已归一化。 */
    private fun boundingSphereRange(
        ox: Float,
        oy: Float,
        oz: Float,
        dx: Float,
        dy: Float,
        dz: Float,
    ): FloatArray? {
        val b = ox * dx + oy * dy + oz * dz
        val c = ox * ox + oy * oy + oz * oz - BOUNDING_RADIUS * BOUNDING_RADIUS
        val discriminant = b * b - c
        if (discriminant < 0f) return null
        val root = sqrt(discriminant)
        val near = -b - root
        val far = -b + root
        if (far < 0f) return null
        return floatArrayOf(max(0f, near), far)
    }

    /** 三分法求 `f` 在 [lo, hi] 上的极小点（掠射时用，精度远高于扫描步长）。 */
    private fun refineMinimum(
        ox: Float,
        oy: Float,
        oz: Float,
        dx: Float,
        dy: Float,
        dz: Float,
        lo: Float,
        hi: Float,
    ): Float {
        var low = lo
        var high = hi
        var i = 0
        while (i < REFINE_STEPS) {
            val third = (high - low) / 3f
            val left = low + third
            val right = high - third
            val fLeft = bodyFunction(ox, oy, oz, dx, dy, dz, left)
            val fRight = bodyFunction(ox, oy, oz, dx, dy, dz, right)
            if (fLeft < fRight) high = right else low = left
            i++
        }
        return (low + high) * 0.5f
    }

    /**
     * 相机与胡萝卜同高时的退化分支：固定高度上求 2D 圆与射线的交点（D4.1 第 4 步）。
     *
     * 严格说高度不是常数（`dy` 只是「很小」而不是 0），因此对「命中高度 → v → 半径」做
     * 定点迭代。否则 `dy = 1e-3` 在 17 个单位的行程上会漂 0.017，v 就要偏 0.0025。
     */
    private fun pickAtFixedHeight(
        ox: Float,
        oy: Float,
        oz: Float,
        dx: Float,
        dy: Float,
        dz: Float,
    ): LocalHit? {
        val a = dx * dx + dz * dz
        if (a < 1e-12f) return null
        var v = (CarrotGeometry.halfLength - oy) / CarrotGeometry.length
        if (v < 0f || v > 1f) return null
        var bestT = -1f
        var iteration = 0
        while (iteration < HEIGHT_ITERATIONS) {
            val cx = CarrotGeometry.bendOffset(v)
            val radius = CarrotGeometry.halfWidthAt(v)
            val relX = ox - cx
            val b = 2f * (dx * relX + dz * oz)
            val c = relX * relX + oz * oz - radius * radius
            val discriminant = b * b - 4f * a * c
            if (discriminant < 0f) return null
            val root = sqrt(discriminant)
            var t = (-b - root) / (2f * a)
            if (t < 0f) t = (-b + root) / (2f * a)
            if (t < 0f) return null
            bestT = t
            val hitY = oy + dy * t
            val next = ((CarrotGeometry.halfLength - hitY) / CarrotGeometry.length).coerceIn(0f, 1f)
            if (abs(next - v) < 1e-6f) break
            v = next
            iteration++
        }
        if (bestT < 0f) return null
        return hitFromT(ox, oy, oz, dx, dy, dz, bestT)
    }

    /** 侧壁无命中时解析求两个圆头（D4.1 第 5 步）：顶端压扁椭球、末端正半球。 */
    private fun pickCaps(
        ox: Float,
        oy: Float,
        oz: Float,
        dx: Float,
        dy: Float,
        dz: Float,
    ): LocalHit? {
        val r0 = CarrotGeometry.profile(0f)
        val r1 = CarrotGeometry.profile(1f)
        val top = intersectEllipsoid(
            ox, oy, oz, dx, dy, dz,
            CarrotGeometry.bendOffset(0f), CarrotGeometry.halfLength, 0f,
            r0, CarrotGeometry.topCapHeight, r0,
            upperHalf = true,
        )
        if (top != null) return LocalHit(top[0], top[1], top[2], 0f)
        val bottom = intersectEllipsoid(
            ox, oy, oz, dx, dy, dz,
            CarrotGeometry.bendOffset(1f), -CarrotGeometry.halfLength, 0f,
            r1, CarrotGeometry.tipCapHeight, r1,
            upperHalf = false,
        )
        if (bottom != null) return LocalHit(bottom[0], bottom[1], bottom[2], 1f)
        return null
    }

    /**
     * 射线与轴对齐椭球求交，返回最近的正根对应的点。
     *
     * [upperHalf] 为 true 时只接受 `y >= 中心 y`（顶端圆肩），false 时只接受 `y <= 中心 y`（末端半球）。
     */
    private fun intersectEllipsoid(
        ox: Float,
        oy: Float,
        oz: Float,
        dx: Float,
        dy: Float,
        dz: Float,
        centerX: Float,
        centerY: Float,
        centerZ: Float,
        radiusX: Float,
        radiusY: Float,
        radiusZ: Float,
        upperHalf: Boolean,
    ): FloatArray? {
        if (radiusX <= 0f || radiusY <= 0f || radiusZ <= 0f) return null
        val px = ox - centerX
        val py = oy - centerY
        val pz = oz - centerZ
        val a = (dx * dx) / (radiusX * radiusX) +
            (dy * dy) / (radiusY * radiusY) +
            (dz * dz) / (radiusZ * radiusZ)
        if (a < 1e-12f) return null
        val b = 2f * (
            px * dx / (radiusX * radiusX) +
                py * dy / (radiusY * radiusY) +
                pz * dz / (radiusZ * radiusZ)
            )
        val c = (px * px) / (radiusX * radiusX) +
            (py * py) / (radiusY * radiusY) +
            (pz * pz) / (radiusZ * radiusZ) - 1f
        val discriminant = b * b - 4f * a * c
        if (discriminant < 0f) return null
        val root = sqrt(discriminant)
        val tNear = (-b - root) / (2f * a)
        val tFar = (-b + root) / (2f * a)
        for (t in floatArrayOf(tNear, tFar)) {
            if (t < 0f) continue
            val y = oy + dy * t
            val inHalf = if (upperHalf) y >= centerY else y <= centerY
            if (!inHalf) continue
            return floatArrayOf(ox + dx * t, y, oz + dz * t)
        }
        return null
    }

    /** 判据 `f(t) = horiz^2 - r(v)^2`；负值表示射线在表面内侧。 */
    private fun bodyFunction(
        ox: Float,
        oy: Float,
        oz: Float,
        dx: Float,
        dy: Float,
        dz: Float,
        t: Float,
    ): Float {
        val y = oy + dy * t
        val v = ((CarrotGeometry.halfLength - y) / CarrotGeometry.length).coerceIn(0f, 1f)
        val x = ox + dx * t
        val z = oz + dz * t
        val relX = x - CarrotGeometry.bendOffset(v)
        val radius = CarrotGeometry.halfWidthAt(v)
        return relX * relX + z * z - radius * radius
    }

    private fun bisect(
        ox: Float,
        oy: Float,
        oz: Float,
        dx: Float,
        dy: Float,
        dz: Float,
        from: Float,
        to: Float,
    ): Float {
        var low = from
        var high = to
        var i = 0
        while (i < BISECT_STEPS) {
            val mid = (low + high) * 0.5f
            if (bodyFunction(ox, oy, oz, dx, dy, dz, mid) < 0f) high = mid else low = mid
            i++
        }
        return (low + high) * 0.5f
    }

    /** 由射线参数 t 生成本体坐标命中点。 */
    private fun hitFromT(
        ox: Float,
        oy: Float,
        oz: Float,
        dx: Float,
        dy: Float,
        dz: Float,
        t: Float,
    ): LocalHit = LocalHit(ox + dx * t, oy + dy * t, oz + dz * t, null)

    /** 本体坐标的命中点，`forcedV` 非 null 时表示命中圆头、`v` 钳制到 0/1。 */
    private class LocalHit(
        val x: Float,
        val y: Float,
        val z: Float,
        val forcedV: Float?,
    )

    private fun toWorld(pose: CarrotPose, local: LocalHit): SurfaceHit {
        val v = local.forcedV
            ?: ((CarrotGeometry.halfLength - local.y) / CarrotGeometry.length).coerceIn(0f, 1f)
        val u = CarrotGeometry.wrapU(
            atan2(local.z, local.x - CarrotGeometry.bendOffset(v)) / TWO_PI,
        )
        val thetaDeg = u * 360f

        val normalLocal = if (local.forcedV == null) {
            CarrotGeometry.surfaceNormal(v, thetaDeg)
        } else if (local.forcedV == 0f) {
            capNormal(local, CarrotGeometry.bendOffset(0f), CarrotGeometry.halfLength, 0f,
                CarrotGeometry.profile(0f), CarrotGeometry.topCapHeight, CarrotGeometry.profile(0f))
        } else {
            capNormal(local, CarrotGeometry.bendOffset(1f), -CarrotGeometry.halfLength, 0f,
                CarrotGeometry.profile(1f), CarrotGeometry.tipCapHeight, CarrotGeometry.profile(1f))
        }

        val theta = pose.rotationDeg * DEG_TO_RAD
        val cosT = cos(theta)
        val sinT = sin(theta)
        val scale = pose.scale

        return SurfaceHit(
            u = u,
            v = v,
            point = Point3(
                x = scale * (cosT * local.x + sinT * local.z) + pose.offsetX,
                y = scale * local.y + pose.offsetY,
                z = scale * (-sinT * local.x + cosT * local.z),
            ),
            normal = CarrotGeometry.normalize(
                cosT * normalLocal.x + sinT * normalLocal.z,
                normalLocal.y,
                -sinT * normalLocal.x + cosT * normalLocal.z,
            ),
        )
    }

    private fun capNormal(
        local: LocalHit,
        centerX: Float,
        centerY: Float,
        centerZ: Float,
        radiusX: Float,
        radiusY: Float,
        radiusZ: Float,
    ): Point3 = CarrotGeometry.normalize(
        (local.x - centerX) / (radiusX * radiusX),
        (local.y - centerY) / (radiusY * radiusY),
        (local.z - centerZ) / (radiusZ * radiusZ),
    )

    /** 屏幕点 → 本体表面命中。 */
    class SurfaceHit(
        val u: Float,
        val v: Float,
        val point: Point3,
        val normal: Point3,
    )

    companion object {
        /** 纵向 FOV：35° 接近手机主摄人像焦段，透视不夸张。 */
        const val FOV_Y_DEG = 35f

        /** 胡萝卜占屏高的比例。 */
        const val FRAME_COVERAGE = 0.70f

        const val NEAR_PLANE = 0.1f
        const val FAR_PLANE = 100f

        /** 扫描 / 二分步数（D4.1）。 */
        const val SCAN_STEPS = 64
        const val BISECT_STEPS = 12

        /** 掠射时的极小点细化迭代次数。 */
        const val REFINE_STEPS = 40

        /** 退化分支里「命中高度 → v → 半径」的定点迭代上限。 */
        const val HEIGHT_ITERATIONS = 4

        /** 本体包围球半径（最粗处 1.0 + 表面凹凸余量 + C 形弯曲余量，再叠加纵向半高）。 */
        // getter 而不是静态 val：静态初始化会在 CarrotGlView 安装解析表之前触发 halfExtentY 的读表，
        // 真机冷启动直接崩（CarrotCamera.<clinit> → CarrotGeometry.mesh → 找不到 bin）。
        val BOUNDING_RADIUS: Float
            get() = sqrt(
                (CarrotGeometry.MAX_RADIUS * 1.05f) * (CarrotGeometry.MAX_RADIUS * 1.05f) +
                    CarrotGeometry.halfExtentY * CarrotGeometry.halfExtentY,
            ) + 0.2f

        /** `|dir.y|` 低于该值时走「固定高度 2D 圆交点」的退化分支。 */
        const val TINY_DIR_Y = 1e-3f

        /** 掠射容差（`f` 的量纲是长度²，最粗处 r² = 1，因此 ≈0.5 个屏幕像素）。 */
        const val GRAZING_EPSILON = 2e-3f

        const val DEFAULT_VIEWPORT_WIDTH = 1080
        const val DEFAULT_VIEWPORT_HEIGHT = 1920

        private val HALF_FOV_RAD = (FOV_Y_DEG * 0.5f) * DEG_TO_RAD

        private fun multiply(out: FloatArray, a: FloatArray, b: FloatArray): FloatArray {
            var c = 0
            while (c < 4) {
                var r = 0
                while (r < 4) {
                    out[c * 4 + r] =
                        a[r] * b[c * 4] +
                            a[4 + r] * b[c * 4 + 1] +
                            a[8 + r] * b[c * 4 + 2] +
                            a[12 + r] * b[c * 4 + 3]
                    r++
                }
                c++
            }
            return out
        }
    }
}
