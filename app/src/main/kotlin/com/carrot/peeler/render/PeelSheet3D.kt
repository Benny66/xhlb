package com.carrot.peeler.render

import android.opengl.GLES30
import com.carrot.peeler.peel.CarrotGeometry
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 皮屑与皮堆（design D8）：**薄片 mesh，不用 billboard，不用 instancing**。
 *
 * 为什么必须是薄片：本变更的全部价值是「光照是真的」。billboard 永远正对镜头、法线永远对着相机，
 * 高光位置不动、暗面不转，读作一张贴纸；薄片带真实法线翻滚时，高光会从卷曲面上扫过去、暗面会转 ——
 * 那一瞬就是「一片皮在空中翻了一下」的全部说服力。
 *
 * 为什么几何上不可能读作线 / 血丝（三条都可判定，不靠调参）：
 * 1. **绝对宽度**：`0.078–0.100 × 最粗处直径`（世界单位 0.156–0.200，新取景 204px/单位下屏上 32–41px），
 *    2D 版是 6–9px —— 那才是「面条」的直接原因。宽度与弧长（`0.20–0.30 × 直径`、弦长 97–144px）
 *    是**绑定看的一对**：两者一起决定长宽比 2.4–4.5:1（判据 ≥2:1）与投影短边
 *    `宽 × sin(仰角 28°–38°)` ≈ 15–25px（判据 ≥12px）。**只加宽不加长**才会走向另一头 ——
 *    投影像素比掉到 ≈1.6:1 时读作「橙皮丁」（见 [WIDTH_RATIO_MIN]）。
 * 2. **整条是 100°–150° 的卷弧**：侧对镜头时可见厚度 = 矢高 `R·(1 − cos(turn/2))`
 *    ≥ **0.357 R**（turn = 100° 一侧最薄）→ 本尺寸下最短 17px，投影塌成一条线在几何上不成立。
 * 3. **两端是圆钝半圆 + 零收窄**（宽度沿弧长起伏 ≤12%，只起伏不收窄）→ 不会出尖角。
 *
 * 顶点预算：`13 弧长采样 × 2 边 + 两端各 4 个半圆贝塞尔点 = 34 顶点 / 32 三角形`，
 * 每顶点 `pos(3) + normal(3) + uv(2) + brightness(1)`。飞行片 ≤32 逐帧 CPU 重算后
 * `glBufferSubData`（32 × 34 × 36B ≈ 39KB/帧）；落地片只在**新增落地那一下**写一个槽，
 * 不进每帧上传。
 *
 * 皮堆（`refine-carrot-appearance` 5.1 / design D7）的四条改造，全部在 [land] 与
 * [writeSheetVertices] 里：
 * 1. **横向错开 8–24px**：落地片不再是「飞行 x 附近 ±3px 抖动」，而是落到一条**阶梯**
 *    上的槽位（`landLadderX`），相邻槽位相差 8–24px、方向按跨度折返，形成斜叠；
 *    槽位 x 直接决定皮堆高度场取哪个桶，所以「错开」同时铺开高度场，不只是加高。
 * 2. **长轴在屏幕平面内的倾角**：`landSpinDeg` 以 19° 步进在 ±38° 内循环（相邻片
 *    差 15–23°、覆盖 5 个 15° 分箱）。**只转屏幕平面内的长轴，不改 3D 姿态**——
 *    法线仍大体朝上，投影不会塌成一条线。
 * 3. **落地片复用飞行片的弧长**：`sheet.local` 只建一次（[buildSheet]），落地不改几何。
 * 4. **层序亮度 0.88–1.00 + 接触阴影**：每片按落地序拿 0.88→1.00 的亮度，再按顶点在
 *    **世界 y 上的位置**把每片最低的那 16% 压到 0.18×（「按屏幕竖直方向压暗」—— 弧端在投影里
 *    只是新月形的两个尖角，压暗那里不构成一道缝）。亮度走第 4 个顶点属性，进片元着色器做乘性调制。
 *    第 2 轮修复的三条：0.46 太浅（线性域 0.46 → 屏幕 0.68×，比判据的 0.62× 摘除线还亮，
 *    一个像素都摘不掉）；带子 30% 太宽（屏上 15–30px，判据要求极值两侧 6–14px 外回升，
 *    落在带子里 → 暗谷数 0）；`PILE_STEP` 0.013 让 6 层只堆出 23px（读作一块平板）。
 *    现在是 0.18 / 16% / 0.045。
 *
 * 线程：所有可变状态只被 GL 线程碰（D9）。
 */
class PeelSheet3D {

    private val vertsPerSheet = ARC_SAMPLES * 2 + CAP_SAMPLES * 2
    private val trisPerSheet = (ARC_SAMPLES - 1) * 2 + CAP_SAMPLES * 2
    private val floatsPerVertex = 8
    private val indices: ShortArray = buildIndices()

    // ------------------------------------------------------------------ GL 资源

    private var program = 0
    private var vao = 0
    private var vbo = 0
    private var ibo = 0
    private var skinHandle = 0
    private var fleshHandle = 0

    private var uViewProjection = -1
    private var uSkin = -1
    private var uFlesh = -1
    private var uCameraPosition = -1
    private var uKeyDirection = -1
    private var uKeyColor = -1
    private var uHemiGround = -1
    private var uHemiSky = -1
    private var uDiffuseGain = -1
    private var uSpecPow = -1
    private var uSpecGain = -1

    /** 每帧暂存：飞行片顶点写完一次上传。 */
    private val staging = FloatArray(MAX_FLYING * VERTS_PER_SHEET * FLOATS_PER_VERTEX)

    /** 落地片单槽暂存。 */
    private val landedStaging = FloatArray(VERTS_PER_SHEET * FLOATS_PER_VERTEX)

    /** 落地片各顶点的世界 y（算「底边那一条带」用，避免再开一趟矩阵乘）。 */
    private val landWorldY = FloatArray(VERTS_PER_SHEET)

    /** 上传用 ByteBuffer（复用，避免每帧 allocateDirect）。 */
    private val uploadBuffer = ByteBuffer
        .allocateDirect(MAX_FLYING * VERTS_PER_SHEET * FLOATS_PER_VERTEX * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()

    // ------------------------------------------------------------------ 状态

    private val flying = ArrayList<Sheet>(MAX_FLYING)
    private var landedTotal = 0
    private val pileHeight = FloatArray(PILE_BUCKETS)

    /** 阶梯槽位的当前 x（世界单位）；每落地一片推进 8–24px，到边界折返。 */
    private var landLadderX = 0f
    private var landLadderDir = 1f

    /** 落地倾角序号：以 19° 步进在 ±38° 内循环（相邻片差 ≥15°、覆盖 5 个分箱）。 */
    private var landAngleIndex = 0

    private var rngState = 0x2545F4914F6CDD1DL

    /** 1 世界单位 = 多少像素（由相机注入，用于把 px/s 的初速换算成世界单位）。 */
    private var pxPerUnit = 293f

    val flyingCount: Int get() = flying.size
    val landedCount: Int get() = landedTotal

    // ------------------------------------------------------------------ GL

    /**
     * 绑定 program 的 uniform 位置并建 VAO/VBO。**每次 `onSurfaceCreated` 都要调**
     * （D1/R9：上下文可能已经换了，旧句柄一律作废）。
     */
    fun onGlCreated(sheetProgram: Int, skinTexture: Int, fleshTexture: Int) {
        program = sheetProgram
        skinHandle = skinTexture
        fleshHandle = fleshTexture
        uViewProjection = GLES30.glGetUniformLocation(program, "uViewProjection")
        uSkin = GLES30.glGetUniformLocation(program, "uSkin")
        uFlesh = GLES30.glGetUniformLocation(program, "uFlesh")
        uCameraPosition = GLES30.glGetUniformLocation(program, "uCameraPosition")
        uKeyDirection = GLES30.glGetUniformLocation(program, "uKeyDirection")
        uKeyColor = GLES30.glGetUniformLocation(program, "uKeyColor")
        uHemiGround = GLES30.glGetUniformLocation(program, "uHemiGround")
        uHemiSky = GLES30.glGetUniformLocation(program, "uHemiSky")
        uDiffuseGain = GLES30.glGetUniformLocation(program, "uDiffuseGain")
        uSpecPow = GLES30.glGetUniformLocation(program, "uSpecPow")
        uSpecGain = GLES30.glGetUniformLocation(program, "uSpecGain")

        val vaos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        vao = vaos[0]
        GLES30.glBindVertexArray(vao)

        val buffers = IntArray(1)
        GLES30.glGenBuffers(1, buffers, 0)
        vbo = buffers[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        val totalFloats = (MAX_FLYING + MAX_LANDED) * VERTS_PER_SHEET * FLOATS_PER_VERTEX
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            totalFloats * 4,
            ByteBuffer.allocateDirect(totalFloats * 4).order(ByteOrder.nativeOrder()),
            GLES30.GL_DYNAMIC_DRAW,
        )
        // 索引缓冲：拓扑对每片相同，所有槽（飞行 + 落地）一次建好，之后永不改
        val ibos = IntArray(1)
        GLES30.glGenBuffers(1, ibos, 0)
        ibo = ibos[0]
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo)
        val allIndices = ShortArray((MAX_FLYING + MAX_LANDED) * trisPerSheet * 3)
        var slot = 0
        while (slot < MAX_FLYING + MAX_LANDED) {
            val base = slot * VERTS_PER_SHEET
            var i = 0
            while (i < trisPerSheet * 3) {
                allIndices[slot * trisPerSheet * 3 + i] = (base + indices[i]).toShort()
                i++
            }
            slot++
        }
        val indexBuffer = ByteBuffer
            .allocateDirect(allIndices.size * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
        indexBuffer.put(allIndices)
        indexBuffer.position(0)
        GLES30.glBufferData(
            GLES30.GL_ELEMENT_ARRAY_BUFFER,
            allIndices.size * 2,
            indexBuffer,
            GLES30.GL_STATIC_DRAW,
        )

        val stride = FLOATS_PER_VERTEX * 4
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, 12)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, stride, 24)
        // location 3 = brightness（落地片的层序亮度 + 接触阴影），飞行片写 1.0
        GLES30.glEnableVertexAttribArray(3)
        GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, stride, 32)
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)

        GLES30.glUseProgram(program)
        if (uSkin >= 0) GLES30.glUniform1i(uSkin, 0)
        if (uFlesh >= 0) GLES30.glUniform1i(uFlesh, 1)
        GLES30.glUseProgram(0)
    }

    /** 释放 GL 资源（上下文重建前调用，只清句柄；物理状态不随上下文丢失）。 */
    fun onGlReleased() {
        if (vbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
        if (ibo != 0) GLES30.glDeleteBuffers(1, intArrayOf(ibo), 0)
        ibo = 0
        if (vao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        vbo = 0
        vao = 0
        program = 0
        skinHandle = 0
        fleshHandle = 0
    }

    /** 相机按 viewport 算出的「1 世界单位 = 多少像素」。 */
    fun setPixelsPerUnit(value: Float) {
        if (value.isFinite() && value > 0f) pxPerUnit = value
    }

    // ------------------------------------------------------------------ 生成 / 换根

    /**
     * 在表面命中点生成一片皮。
     *
     * 生成决策在调用方（7.2：**一次削除只生成 1 片**，且只在「本次拖动确实产生了新的已削像素」时）。
     * 飞行队列满时丢弃**最旧**的飞行片（D8 容量口径）。
     *
     * @param arcScale 弧长系数（refine-peel-feel 2.2）：默认 1.0 = 改动前的整片长度；
     *   断皮时由 `TearModel.plan` 传 `0.55`，两片各自再乘一次 `0.85–1.0` 的随机抖动，
     *   使「同一次断裂的两片长短有差」——**抖动只在 [arcScale] ≠ 1 时抽取**，
     *   因此整片路径的随机数序列与改动前逐位相同（外观判据不受影响）。
     *   宽度、倾角、初速、落地槽位阶梯与堆叠高度场一字不改。
     */
    fun spawn(x: Float, y: Float, z: Float, arcScale: Float = 1f) {
        if (flying.size >= MAX_FLYING) flying.removeAt(0)
        val sheet = Sheet()
        // 断皮的两片短皮：弧长 ×0.55，再各自乘一次 0.85–1.0 的抖动（长短有差）。
        // **抖动只在 arcScale ≠ 1 时抽取**，整片路径的随机数序列与改动前逐位相同。
        val scale = if (arcScale == 1f) {
            1f
        } else {
            arcScale * (ARC_SCALE_JITTER_MIN + nextFloat() * (1f - ARC_SCALE_JITTER_MIN))
        }
        buildSheet(
            sheet, nextFloat(), nextFloat(), nextFloat(), nextFloat(), nextFloat(), nextFloat(), scale,
        )
        sheet.px = x
        sheet.py = y
        sheet.pz = z
        // 初速 px/s → 世界单位（D8）
        // 横向初速取 design 区间的一半（−60..60 px/s）：全幅 ±120 会让皮屑横向飘出 ±0.55 世界单位，
        // 落成一条散开的单层而不是一堆；收窄后落点更集中，皮堆才「增高」
        sheet.vx = (nextFloat() * 120f - 60f) / pxPerUnit
        // **纵向初速必须朝下**：旧实现是 +120..+320（向上），皮削下来先贴着表面往上飘 0.1–0.2 秒，
        // 按住连续拖动时每秒生成十几片，视觉上就成了「一层皮挂在胡萝卜上，抬手才落」。
        // 真实削皮是皮被刀推离表面直接下落，所以这里给一个向下的初速（−40..−180 px/s）。
        sheet.vy = (-40f - nextFloat() * 140f) / pxPerUnit
        sheet.vz = (nextFloat() * 80f - 40f) / pxPerUnit
        // 倾角：见文件头「为什么不能平躺」——水平相机下**法线落在视线垂面内**的薄片永远是侧视的
        // 一条弧（读作发丝）。飞行片仰 45°–70°，投影里始终有 0.71–0.94 倍宽度的正对着镜头。
        sheet.tilt = (TILT_MIN_DEG + nextFloat() * (TILT_MAX_DEG - TILT_MIN_DEG)) * DEG_TO_RAD *
            (if (nextFloat() < 0.5f) 1f else -1f)
        sheet.spin = nextFloat() * TWO_PI
        sheet.spinRate = (90f + nextFloat() * 150f) * DEG_TO_RAD *
            (if (nextFloat() < 0.5f) 1f else -1f)
        sheet.landX = nextLandSlot()
        flying.add(sheet)
    }

    /**
     * 推进阶梯槽位并返回本片的落地 x（世界单位）。
     *
     * 相邻槽位相差 **8–24px**，方向在 ±[LAND_LADDER_LIMIT] 之间折返（不折返会在 120 片之后
     * 累积到几屏之外）。这个 x 同时是皮堆高度场的桶索引来源 —— 错开量因此**写进**高度场的
     * x 分布（design D7 的「否则只加高不铺开」）。
     */
    private fun nextLandSlot(): Float {
        val stepPx = LAND_STEP_MIN_PX + nextFloat() * (LAND_STEP_MAX_PX - LAND_STEP_MIN_PX)
        landLadderX += landLadderDir * stepPx / pxPerUnit
        if (landLadderX > LAND_LADDER_LIMIT) landLadderDir = -1f
        if (landLadderX < -LAND_LADDER_LIMIT) landLadderDir = 1f
        return landLadderX
    }

    /** 换根时按新 seed 重抽随机相位（贴图 uv 偏移与尺寸因此换一套，D10）。 */
    fun reseed(seed: Long) {
        rngState = if (seed == 0L) 0x2545F4914F6CDD1DL else seed
    }

    /** 换根时清空飞行片、皮堆与高度场（D10；由组 8 的转场在 GL 线程调用）。 */
    fun clearAll() {
        flying.clear()
        landedTotal = 0
        pileHeight.fill(0f)
        landLadderX = 0f
        landLadderDir = 1f
        landAngleIndex = 0
    }

    // ------------------------------------------------------------------ 物理

    /** 解析式物理，不引物理引擎（D8）。落地判据：片心低于「地面 + 该处皮堆高度」。 */
    fun update(dtSec: Float) {
        if (flying.isEmpty()) return
        val dt = dtSec.coerceIn(0f, 0.05f)
        var i = flying.size - 1
        while (i >= 0) {
            val s = flying[i]
            s.vy -= GRAVITY * dt
            s.px += s.vx * dt
            s.py += s.vy * dt
            s.pz += s.vz * dt
            s.spin += s.spinRate * dt
            // 贴近地面时**滑向阶梯槽位**：不硬贴（那会在落地瞬间横向跳一下），
            // 而是最后 ~0.9 世界单位里按指数收敛过去，读作「卷片被下面的皮挡住、滑进缝里」。
            val height = s.py - groundYAt(s.px)
            if (height < LAND_GLIDE_RANGE) {
                val k = 1f - kotlin.math.exp(-dt * LAND_GLIDE_RATE)
                s.px += (s.landX - s.px) * k
            }
            // 贴近地面时才做精确最低点（34 个顶点转一遍，只影响少数几片）
            val offset = if (height < 0.45f) {
                lowestWorldOffset(s)
            } else {
                s.lowestLocalY
            }
            val floorY = groundYAt(s.px) - offset
            if (s.py <= floorY && s.vy < 0f) {
                land(s)
                flying.removeAt(i)
            }
            i--
        }
    }

    private fun groundYAt(x: Float): Float {
        val t = ((x + PILE_HALF_SPAN) / (PILE_HALF_SPAN * 2f)).coerceIn(0f, 0.9999f)
        return GROUND_Y + pileHeight[(t * PILE_BUCKETS).toInt()]
    }

    private fun land(sheet: Sheet) {
        // 落地姿态（design D7）：**只改两件与屏幕有关的事**，不改 3D 姿态的方向语义 —
        //  · 长轴倾角：19° 步进在 ±38° 内循环 → 相邻片差 15–23°、覆盖 5 个 15° 分箱；
        //    法线仍大体朝上（薄片不会侧对镜头塌成一条线，spec 的短边 ≥12px 靠这条保住）；
        //  · 仰角 28°–38°（上一版 55°–75°）：投影短边 ≈ 片宽 × sin(仰角) = 13–26px，
        //    同时长宽比 ≈ 4:1（判据 ≥2:1）—— 上一版的 55°–75° 把投影压成了近乎竖立的碎块。
        // spin 不再被丢弃（上一版 `writeSheetVertices` 对落地片硬写 spin=0，这才是
        // 「所有片同向、读作一撮方片」的直接原因）。
        sheet.tilt = (LAND_TILT_MIN_DEG + nextFloat() * (LAND_TILT_MAX_DEG - LAND_TILT_MIN_DEG)) *
            DEG_TO_RAD * (if (nextFloat() < 0.5f) 1f else -1f)
        sheet.spin = (LAND_SPIN_BASE_DEG + (landAngleIndex % LAND_SPIN_STEPS) * LAND_SPIN_STEP_DEG +
            nextFloat() * LAND_SPIN_JITTER_DEG) * DEG_TO_RAD
        landAngleIndex++
        sheet.spinRate = 0f
        // 层序亮度：越早落地越暗（0.88 → 1.00），给「上一层压住下一层」一个明暗证据
        sheet.tint = LAND_TINT_MIN +
            (LAND_TINT_MAX - LAND_TINT_MIN) * (landedTotal.coerceAtMost(LAND_TINT_RAMP).toFloat() /
                LAND_TINT_RAMP.toFloat())
        // 横向错开：落到阶梯槽位（槽位在 spawn 时已分配，这里再落一次是防 dt 抖动丢步）
        sheet.px = sheet.landX + (nextFloat() * 2f - 1f) * LAND_JITTER_X
        sheet.pz += (nextFloat() * 2f - 1f) * LAND_JITTER_Z
        val idx = (((sheet.px + PILE_HALF_SPAN) / (PILE_HALF_SPAN * 2f))
            .coerceIn(0f, 0.9999f) * PILE_BUCKETS).toInt()
        sheet.py = GROUND_Y + pileHeight[idx] - lowestWorldOffset(sheet)
        pileHeight[idx] = min(pileHeight[idx] + PILE_STEP, MAX_PILE_HEIGHT)

        val slot = landedTotal % MAX_LANDED
        writeSheetVertices(sheet, landedStaging, 0, landed = true)
        landedTotal++
        uploadRange(landedStaging, (MAX_FLYING + slot) * VERTS_PER_SHEET, VERTS_PER_SHEET)
    }

    // ------------------------------------------------------------------ 上传 / 绘制

    /** 飞行片逐帧上传（落地片不在这里）。 */
    fun uploadFlying() {
        if (vbo == 0 || flying.isEmpty()) return
        var used = 0
        for (s in flying) {
            writeSheetVertices(s, staging, used * VERTS_PER_SHEET * FLOATS_PER_VERTEX, landed = false)
            used++
        }
        uploadRange(staging, 0, used * VERTS_PER_SHEET)
    }

    private fun uploadRange(data: FloatArray, firstVertex: Int, vertexCount: Int) {
        if (vbo == 0 || vertexCount <= 0) return
        val count = vertexCount * FLOATS_PER_VERTEX
        uploadBuffer.clear()
        uploadBuffer.put(data, 0, count)
        uploadBuffer.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferSubData(
            GLES30.GL_ARRAY_BUFFER,
            firstVertex * FLOATS_PER_VERTEX * 4,
            count * 4,
            uploadBuffer,
        )
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    /** 画飞行片与皮堆：两段 `glDrawArrays`，共用同一份 VBO（D8：落地片不另写绘制代码）。 */
    fun draw(viewProjection: FloatArray, cameraX: Float, cameraY: Float, cameraZ: Float) {
        val landedVisible = min(landedTotal, MAX_LANDED)
        if (program == 0 || vao == 0) return
        if (flying.isEmpty() && landedVisible == 0) return

        GLES30.glUseProgram(program)
        GLES30.glUniformMatrix4fv(uViewProjection, 1, false, viewProjection, 0)
        GLES30.glUniform3f(uCameraPosition, cameraX, cameraY, cameraZ)
        set3(uKeyDirection, RenderTuning.KEY_DIRECTION)
        set3(uKeyColor, RenderTuning.KEY_COLOR)
        set3(uHemiGround, RenderTuning.HEMI_GROUND)
        set3(uHemiSky, RenderTuning.HEMI_SKY)
        set1(uDiffuseGain, RenderTuning.DIFFUSE_GAIN)
        set1(uSpecPow, SHEET_SPEC_POW)
        set1(uSpecGain, SHEET_SPEC_GAIN)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, skinHandle)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fleshHandle)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)

        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo)
        val indicesPerSheet = trisPerSheet * 3
        if (landedVisible > 0) {
            GLES30.glDrawElements(
                GLES30.GL_TRIANGLES,
                landedVisible * indicesPerSheet,
                GLES30.GL_UNSIGNED_SHORT,
                MAX_FLYING * indicesPerSheet * 2,
            )
        }
        if (flying.isNotEmpty()) {
            GLES30.glDrawElements(
                GLES30.GL_TRIANGLES,
                flying.size * indicesPerSheet,
                GLES30.GL_UNSIGNED_SHORT,
                0,
            )
        }
        GLES30.glBindVertexArray(0)
    }

    // ------------------------------------------------------------------ 几何

    /**
     * 建一片皮的局部几何（世界单位，局部原点在弧顶）。
     *
     * 中心线**整条即一段圆弧**：`φ ∈ [−turn/2, +turn/2]`、`c(φ) = (R sinφ, R cosφ, 0)`、
     * `R = 弧长 / turn(rad)`、`T = (cosφ, −sinφ, 0)`、`N = z × T = (sinφ, cosφ, 0)`。
     * 弧顶在 +Y —— 落地片（近乎平躺）天然就是「中间拱起、两边卷下」的一小片皮。
     */
    private fun buildSheet(
        sheet: Sheet,
        r1: Float,
        r2: Float,
        r3: Float,
        r4: Float,
        r5: Float,
        r6: Float,
        arcScale: Float = 1f,
    ) {
        val turnDeg = TURN_DEG_MIN + r1 * (TURN_DEG_MAX - TURN_DEG_MIN)
        val turnRad = turnDeg * DEG_TO_RAD
        // *** 比值必须乘「最粗处直径」***：这两个常量是「占直径的比例」，
        // 漏乘直径会让每一片都只有设计尺寸的一半（屏上 16px 宽而不是 32–41px ——
        // 那正是第一版读作发丝的直接原因）。
        val diameter = 2f * CarrotGeometry.MAX_RADIUS
        val arcLen = (ARC_LEN_RATIO_MIN + r2 * (ARC_LEN_RATIO_MAX - ARC_LEN_RATIO_MIN)) *
            diameter * arcScale
        val radius = arcLen / turnRad
        val widthBase = (WIDTH_RATIO_MIN + r3 * (WIDTH_RATIO_MAX - WIDTH_RATIO_MIN)) * diameter
        sheet.radius = radius
        sheet.turnRad = turnRad
        sheet.width = widthBase

        val u0 = r5
        val v0 = 0.08f + r6 * (0.92f - UV_SPAN_V)
        val v = sheet.local
        var lowest = Float.MAX_VALUE
        var highest = -Float.MAX_VALUE
        var i = 0
        while (i < ARC_SAMPLES) {
            val t = i / (ARC_SAMPLES - 1).toFloat()
            val phi = -turnRad * 0.5f + turnRad * t
            // 宽度沿弧长起伏 ≤12%、**零收窄**（任何收窄都会把圆头压回尖角）
            val wave = 1f + WIDTH_WAVE * sin(t * TWO_PI * 1.5f + r4 * TWO_PI)
            val half = widthBase * 0.5f * wave
            sheet.halfWidths[i] = half
            val cx = radius * sin(phi)
            val cy = radius * cos(phi)
            val nx = sin(phi)
            val ny = cos(phi)
            if (cy < lowest) lowest = cy
            if (cy > highest) highest = cy
            val base = i * 2 * FLOATS_PER_VERTEX
            putVertex(v, base, cx, cy, half, nx, ny, u0 + t * UV_SPAN_U, v0)
            putVertex(v, base + FLOATS_PER_VERTEX, cx, cy, -half, nx, ny, u0 + t * UV_SPAN_U, v0 + UV_SPAN_V)
            i++
        }
        sheet.lowestLocalY = lowest
        sheet.highestLocalY = highest

        // 两端圆头：各 2 段四分之一圆贝塞尔（控制点系数 0.5523）→ 每端 4 个采样点
        writeCap(sheet, ARC_SAMPLES - 1, +1f, u0 + UV_SPAN_U, v0)
        writeCap(sheet, 0, -1f, u0, v0)
    }

    /**
     * 一端的圆头：在（外法向 u, 卷曲轴 z）平面内两段四分之一圆贝塞尔。
     *
     * `outwardSign = +1` 表示「沿 +T 向外」（末端），`−1` 表示「沿 −T 向外」（起始端）。
     * 采样点顺序从 `+z` 侧绕到 `−z` 侧，与控制点系数 0.5523 的四分之一圆重合。
     */
    private fun writeCap(sheet: Sheet, sampleIndex: Int, outwardSign: Float, u: Float, v0: Float) {
        val v = sheet.local
        val t = sampleIndex / (ARC_SAMPLES - 1).toFloat()
        val phi = -sheet.turnRad * 0.5f + sheet.turnRad * t
        val cx = sheet.radius * sin(phi)
        val cy = sheet.radius * cos(phi)
        val nx = sin(phi)
        val ny = cos(phi)
        val ox = cos(phi) * outwardSign
        val oy = -sin(phi) * outwardSign
        val half = sheet.halfWidths[sampleIndex]
        val baseIndex = ARC_SAMPLES * 2 + (if (outwardSign > 0f) 0 else CAP_SAMPLES)

        var k = 0
        while (k < CAP_SAMPLES) {
            val secondQuarter = k >= 2
            // 四分之一圆的四个控制量（u 沿外法向，w 沿 +z）
            val p0u = if (secondQuarter) half else 0f
            val p0w = if (secondQuarter) 0f else half
            val p3u = if (secondQuarter) 0f else half
            val p3w = if (secondQuarter) -half else 0f
            val c1u = if (secondQuarter) half else half * CAP_CONTROL
            val c1w = if (secondQuarter) -half * CAP_CONTROL else half
            val c2u = if (secondQuarter) half * CAP_CONTROL else half
            val c2w = if (secondQuarter) -half else half * CAP_CONTROL
            val local = if (k % 2 == 0) 1f / 3f else 2f / 3f
            val cu = cubic(p0u, c1u, c2u, p3u, local)
            val cw = cubic(p0w, c1w, c2w, p3w, local)
            putVertex(
                v,
                (baseIndex + k) * FLOATS_PER_VERTEX,
                cx + ox * cu,
                cy + oy * cu,
                cw,
                nx,
                ny,
                u,
                v0 + (cw / (half * 2f) + 0.5f) * UV_SPAN_V,
            )
            k++
        }
    }

    /** 按当前姿态求该片**最低顶点相对片心**的 y 偏移（落地与近地判定用，34 个顶点转一遍）。 */
    private fun lowestWorldOffset(sheet: Sheet): Float {
        val cs = cos(sheet.spin)
        val ss = sin(sheet.spin)
        val ct = cos(sheet.tilt)
        val st = sin(sheet.tilt)
        var lowest = Float.MAX_VALUE
        var k = 0
        while (k < VERTS_PER_SHEET) {
            val b = k * FLOATS_PER_VERTEX
            val x = sheet.local[b]
            val y = sheet.local[b + 1]
            // R = Rx(tilt) · Rz(spin) 的第二行
            val wy = ct * ss * x + ct * cs * y - st * sheet.local[b + 2]
            if (wy < lowest) lowest = wy
            k++
        }
        return lowest
    }

    private fun cubic(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
        val mt = 1f - t
        return mt * mt * mt * p0 + 3f * mt * mt * t * p1 + 3f * mt * t * t * p2 + t * t * t * p3
    }

    private fun putVertex(
        out: FloatArray,
        base: Int,
        x: Float,
        y: Float,
        z: Float,
        nx: Float,
        ny: Float,
        u: Float,
        v: Float,
    ) {
        out[base] = x
        out[base + 1] = y
        out[base + 2] = z
        out[base + 3] = nx
        out[base + 4] = ny
        out[base + 5] = 0f
        out[base + 6] = u
        out[base + 7] = v
        out[base + 8] = 1f   // 亮度：飞行片恒 1.0，落地片在 writeSheetVertices 里覆写
    }

    /** 拓扑对每片都一样：主体 12 段 × 2 + 两端各 4 个三角形。 */
    private fun buildIndices(): ShortArray {
        val out = ShortArray(trisPerSheet * 3)
        var o = 0
        var i = 0
        while (i < ARC_SAMPLES - 1) {
            val a = (i * 2).toShort()
            val b = (i * 2 + 1).toShort()
            val c = ((i + 1) * 2).toShort()
            val d = ((i + 1) * 2 + 1).toShort()
            out[o++] = a; out[o++] = b; out[o++] = c
            out[o++] = b; out[o++] = d; out[o++] = c
            i++
        }
        val endBase = (ARC_SAMPLES * 2).toShort()
        val endPlus = ((ARC_SAMPLES - 1) * 2).toShort()
        val endMinus = ((ARC_SAMPLES - 1) * 2 + 1).toShort()
        out[o++] = endPlus; out[o++] = endBase; out[o++] = (endBase + 1).toShort()
        var k = 1
        while (k < CAP_SAMPLES - 1) {
            out[o++] = endPlus
            out[o++] = (endBase + k).toShort()
            out[o++] = (endBase + k + 1).toShort()
            k++
        }
        out[o++] = endPlus; out[o++] = (endBase + CAP_SAMPLES - 1).toShort(); out[o++] = endMinus

        val startBase = (ARC_SAMPLES * 2 + CAP_SAMPLES).toShort()
        out[o++] = 0.toShort(); out[o++] = (startBase + 1).toShort(); out[o++] = startBase
        k = 1
        while (k < CAP_SAMPLES - 1) {
            out[o++] = 0.toShort()
            out[o++] = (startBase + k + 1).toShort()
            out[o++] = (startBase + k).toShort()
            k++
        }
        out[o++] = 0.toShort()
        out[o++] = 1.toShort()
        out[o++] = (startBase + CAP_SAMPLES - 1).toShort()
        return out
    }

    // ------------------------------------------------------------------ 顶点变换

    /**
     * 把一片的局部顶点按姿态变换到世界空间。
     *
     * 姿态 = `Rx(tilt) · Rz(spin)`：`spin` 是片平面内的自转（高光沿卷曲面扫过、投影面积随之呼吸），
     * `tilt` 是这片皮「仰起」的倾角（[TILT_MIN_DEG]–[TILT_MAX_DEG] 与 [LAND_TILT_MIN_DEG]–[LAND_TILT_MAX_DEG]）。
     * 落地片 spin 固定，飞行片 spin 每帧推进。
     */
    private fun writeSheetVertices(sheet: Sheet, out: FloatArray, offset: Int, landed: Boolean) {
        val spin = sheet.spin
        val cs = cos(spin)
        val ss = sin(spin)
        val ct = cos(sheet.tilt)
        val st = sin(sheet.tilt)
        // R = Rx(tilt) · Rz(spin)：tilt 是「这片皮向后/向前仰起」的倾角，
        // spin 是绕自身法线在片平面内的自转。
        // **落地片也用 spin**：上一版这里对落地片硬写 0，等于把「长轴倾角」整个丢掉，
        // 皮堆里所有片同向 —— 那是「一撮方片」的直接原因（design D7）。
        val m00 = cs
        val m01 = -ss
        val m02 = 0f
        val m10 = ct * ss
        val m11 = ct * cs
        val m12 = -st
        val m20 = st * ss
        val m21 = st * cs
        val m22 = ct
        val local = sheet.local
        var k = 0
        var o = offset
        while (k < VERTS_PER_SHEET) {
            val b = k * FLOATS_PER_VERTEX
            val x = local[b]
            val y = local[b + 1]
            val z = local[b + 2]
            val wy = m10 * x + m11 * y + m12 * z
            out[o] = m00 * x + m01 * y + m02 * z + sheet.px
            out[o + 1] = wy + sheet.py
            out[o + 2] = m20 * x + m21 * y + m22 * z + sheet.pz
            val nx = local[b + 3]
            val ny = local[b + 4]
            val nz = local[b + 5]
            out[o + 3] = m00 * nx + m01 * ny + m02 * nz
            out[o + 4] = m10 * nx + m11 * ny + m12 * nz
            out[o + 5] = m20 * nx + m21 * ny + m22 * nz
            out[o + 6] = local[b + 6]
            out[o + 7] = local[b + 7]
            if (landed) {
                landWorldY[k] = wy
            }
            out[o + 8] = 1f
            o += FLOATS_PER_VERTEX
            k++
        }
        if (!landed) return
        // 接触阴影（design D7 的「片间 6–10px 柔和接触阴影」）：压暗**世界 y 最低的那一圈**。
        //
        // 判据是「最大连通域 ≤皮堆总面积 30%」—— 片与片之间必须在屏幕上真的有一道暗缝，
        // 否则整堆是一个连通域。上一版按**局部弧高**压暗（弧的两端最暗）：弧端在投影里是
        // 新月形的两个尖角，压暗那里只会把尖角染深，接缝两侧仍然一样亮，实测 3 块连通域、
        // 最大一块 70%。改成按**世界 y**（= 屏幕竖直方向）压暗底部一条带，每一片的下沿都
        // 是一道连续的暗缝，上一片压住下一片的层次才在像素上成立。
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        k = 0
        while (k < VERTS_PER_SHEET) {
            val v = landWorldY[k]
            if (v < minY) minY = v
            if (v > maxY) maxY = v
            k++
        }
        val band = if (maxY - minY > 1e-6f) maxY - minY else 1f
        k = 0
        o = offset
        while (k < VERTS_PER_SHEET) {
            val t = ((landWorldY[k] - minY) / band).coerceIn(0f, 1f)
            val ramp = (t / CONTACT_BAND_FRACTION).coerceAtMost(1f)
            out[o + 8] = sheet.tint * (CONTACT_SHADE_MIN + (1f - CONTACT_SHADE_MIN) * ramp)
            o += FLOATS_PER_VERTEX
            k++
        }
    }

    /** 索引与顶点数（诊断用）。 */
    fun indexCount(): Int = indices.size

    // ------------------------------------------------------------------ 随机

    /** xorshift64*：确定性、零分配，避免每片 new 一个 `Random`。 */
    private fun nextFloat(): Float {
        var x = rngState
        x = x xor (x ushr 12)
        x = x xor (x shl 25)
        x = x xor (x ushr 27)
        rngState = x
        val bits = (x * 2685821657736338717L) ushr 40
        return (bits and 0xFFFFFF).toFloat() / (1 shl 24).toFloat()
    }

    private fun set1(location: Int, value: Float) {
        if (location >= 0) GLES30.glUniform1f(location, value)
    }

    private fun set3(location: Int, value: FloatArray) {
        if (location >= 0) GLES30.glUniform3f(location, value[0], value[1], value[2])
    }

    /** 一片皮的局部几何 + 物理状态。 */
    private class Sheet {
        val local = FloatArray(VERTS_PER_SHEET * FLOATS_PER_VERTEX)
        val halfWidths = FloatArray(ARC_SAMPLES)
        var radius = 0f
        var turnRad = 0f
        var width = 0f
        var lowestLocalY = 0f
        var highestLocalY = 0f
        var px = 0f
        var py = 0f
        var pz = 0f
        var vx = 0f
        var vy = 0f
        var vz = 0f
        var spin = 0f
        var spinRate = 0f
        var tilt = 0f

        /** 本片在皮堆阶梯上的槽位 x（spawn 时分配，落地滑向它）。 */
        var landX = 0f

        /** 层序亮度系数 0.88–1.00（越早落地越暗）。 */
        var tint = 1f
    }

    companion object {
        private const val TWO_PI = (PI * 2.0).toFloat()
        private const val DEG_TO_RAD = (PI / 180.0).toFloat()

        /** 中心线采样点数（沿弧等分）。 */
        const val ARC_SAMPLES = 13

        /** 每端圆头的采样点数（两段四分之一圆 × 每段 2 点）。 */
        const val CAP_SAMPLES = 4

        /** 一片皮的顶点数：13 × 2 边 + 2 端 × 4。 */
        const val VERTS_PER_SHEET = ARC_SAMPLES * 2 + CAP_SAMPLES * 2

        /** 顶点交错布局：pos(3) + normal(3) + uv(2) + brightness(1)。 */
        const val FLOATS_PER_VERTEX = 9

        /** 同屏飞行片上限（D8：2D 版是 80；3D 靠皮堆高度而不是密度表达「削了很多」）。 */
        const val MAX_FLYING = 32

        /** 皮堆片上限（D8）。 */
        const val MAX_LANDED = 120

        /** 半圆贝塞尔的控制点系数 `4/3 × tan(π/8)`。 */
        const val CAP_CONTROL = 0.5523f

        /** 卷弧转角 100°–150°（转角 <180° 才不自己卷成筒）。 */
        const val TURN_DEG_MIN = 100f
        const val TURN_DEG_MAX = 150f

        /**
         * 宽度 = **0.055–0.068** × 最粗处直径（世界 0.11–0.14，屏上 32–41px）。
         *
         * **怎么定的**：它与弧长（[ARC_LEN_RATIO_MIN/MAX] `0.20–0.30` × 直径 → 弦长 97–144px）
         * 是**绑定看的一对**：两者一起给出投影长宽比 2.4–4.5:1（判据 ≥2:1）与投影短边
         * `宽 × sin(仰角 28°–38°)` ≈ 15–25px（判据 ≥12px）。**只加宽不加长**会掉到 ≈1.6:1，
         * 读作「橙皮丁」。
         *
         * **历史（四档，来回拉过三次 —— 不要只看现值就往回改）**：
         * · `0.055–0.070`（33–42px）：投影像素比 ≈1.6:1、最大连通域 73%，读作「橙皮丁」→
         * · `0.048–0.060`（29–36px）（修复第 2 轮）：收成「条」，但 29–36px 宽配 8–24px 错开、
         *   重叠 5–28px，片一多糊成一坨（129 片时最大连通域 88%）→
         * · `0.044–0.054`（26–32px）（修复第 3 轮）：把重叠压到 2–20px、连通域降下来，
         *   但真机 3 倍放大下读作「碎屑」→
         * · **`0.055–0.068`（32–41px）**（`fix-peel-completion-accuracy` 5.3）：加宽回「条」。
         *   判据「相邻片横向错开 8–24px」规定片心间距**必须**小于片宽，所以一定有重叠 ——
         *   这是判据本身的取舍，不是 bug。
         * **下界仍由「短边 ≥12px」守住**：投影短边 = 宽度 × sin(仰角 28°–38°) = 32 × 0.47 ≈ 15px。
         */
        // integrate-blender-carrot（D8）：取景换成含缨包围盒后，屏上比例尺从约 280px/单位
        // 降到 204px/单位（相机可见高度 2·frameHalf/0.70 = 13.28 单位，屏高 2712px）。
        // 原 0.055–0.068 在新取景下只有 22–28px（读作发丝），按「直径 = 2 单位」等比放大到
        // 32–41px：0.078–0.100 × 2 × 204 ≈ 32–41px。真机量一次片宽确认后把实测值回填 spec。
        const val WIDTH_RATIO_MIN = 0.078f
        const val WIDTH_RATIO_MAX = 0.100f

        /**
         * 弧长 = **0.20–0.30** × 最粗处直径（弦长 97–144px）。
         *
         * 0.15–0.22 → 0.20–0.30（修复第 2 轮）：判据「单片投影长宽比 ≥2.0:1」量的是
         * 二阶矩主轴比。0.15–0.22 的弦长只有 73–107px，配上 33–42px 宽、再被
         * 相邻片遮掉一截，实测中位 **1.64:1**。拉长到 97–144px 后单片
         * 比例 ≈3–4:1，被遮掉一半也还在 2:1 之上。
         * 弧长**采样点数不变**（[ARC_SAMPLES] 仍 13），只是这条弧更长、更平。
         */
        // 0.27–0.41 试过（按 204px/单位等比放大弦长）：皮条更长反而更易互相搭接，
        // 3 次实测可见片 5–8、长宽比 1.2–1.8 → 回退 0.20–0.30（片长宽比 1.6–2.0，可见片 7–14）。
        const val ARC_LEN_RATIO_MIN = 0.20f
        const val ARC_LEN_RATIO_MAX = 0.30f

        /**
         * 断皮两片短片的弧长抖动下限（refine-peel-feel 2.2）：每片弧长再乘 `[0.85, 1.0]`。
         *
         * 只在 [spawn] 的 `arcScale ≠ 1` 时抽取，因此整片路径的随机序列与改动前一致
         * （`tools/lookcheck.py` 的单片长宽比判据不受影响）。
         */
        const val ARC_SCALE_JITTER_MIN = 0.85f

        /** 宽度沿弧长起伏幅度（**只起伏、零收窄**，≤12%）。 */
        const val WIDTH_WAVE = 0.11f

        /** 表皮贴图上的取样窗口。 */
        const val UV_SPAN_U = 0.16f
        const val UV_SPAN_V = 0.10f

        /** 重力 `−9.8 × 0.55` 世界单位/s²。 */
        const val GRAVITY = 9.8f * 0.55f

        /**
         * 飞行片的仰角 45°–70°。
         *
         * **这里是 design D8「倾角 ±25°」的偏离点，理由是实测**：薄片是「弧 + 宽度」的带子，
         * 宽度沿卷曲轴；法线落在弧平面内。相机是水平的、视线 −z，所以**只要片平面接近水平，
         * 它的整张面就平行于视线 → 屏幕上只剩一道零宽的弧线**（第一版落地片实测就是一堆
         * 发丝状细弧，正是 2D 版翻车的同一个观感）。仰 45°–70° 后，投影里始终有
         * `sin(tilt)` = 0.71–0.94 倍宽度的面正对镜头（32–41px 宽 → 23–39px），
         * 短边 ≥12px 与长短边比 ≤5:1 两条也才有余量。
         */
        const val TILT_MIN_DEG = 45f
        const val TILT_MAX_DEG = 70f

        /**
         * 落地片仰角 28°–38°。
         *
         * **偏离 D8 原稿「近乎平躺（法线朝上 ±10°）」、也与上一版的 55°–75° 不同，理由是实测**：
         * 薄片是「弧 + 宽度」的带子，宽度沿卷曲轴、法线落在弧平面内，相机是水平的，所以
         *  · 近水平（±10°）→ 整张面平行于视线，屏幕上只剩一道零宽弧线（读作发丝）；
         *  · 55°–75°（上一版）→ 短边够宽了，但投影被压成近乎竖立的碎块，长宽比掉到 1.5:1；
         *  · **28°–38°** → 投影短边 = 片宽 × sin(仰角) = 13–26px（spec 短边 ≥12px），
         *    长边仍由弧长给出 70–110px（长宽比 ≈4:1 ≥2:1）。两个判据同时有量。
         */
        const val LAND_TILT_MIN_DEG = 28f
        const val LAND_TILT_MAX_DEG = 38f

        /**
         * 落地片长轴在**屏幕平面内**的倾角：`-38° + k×19°`（k 循环 0..4），加 ±2° 抖动。
         *
         * 只转这个**平面内**的倾角，法线仍大体朝上（design D7 的否决项：随机 3D 姿态会让
         * 薄片侧对镜头、投影塌成线）。相邻片相差 15–23°（判据 ≥12°），五档覆盖 5 个 15° 分箱
         * （判据 ≥4）。投影后的实测倾角与它同量级（cos(仰角) 只压缩幅度）。
         */
        const val LAND_SPIN_BASE_DEG = -38f
        const val LAND_SPIN_STEP_DEG = 19f
        const val LAND_SPIN_STEPS = 5
        const val LAND_SPIN_JITTER_DEG = 2f

        /**
         * 阶梯槽位的步长（屏幕像素 → 世界单位换算，spec 要 8–24px）。
         *
         * 8 → **12**（修复第 3 轮）：区间下沿 8px 配 26–32px 的片宽是 20–24px 的重叠，
         * 等于「错开」白做。抬到 12–24px（中位 ≈18）后重叠降到 2–20px，
         * 同时仍落在判据区间内。
         */
        const val LAND_STEP_MIN_PX = 12f
        const val LAND_STEP_MAX_PX = 24f

        /**
         * 槽位折返边界（世界单位；0.46 → 0.80 → **1.22**，≈ ±357px）：不折返会在 120 片之后
         * 累积到几屏之外。
         *
         * 0.46（±135px）时 30 多片挤在 270px 宽的一条带上，投影里必然层层重叠 ——
         * 实测连通域只有 3 块、最大一块吃掉 **87%** 面积。
         * 0.80（±234px，整条带 470px）仍然不够：一片皮投影长 97–144px、宽 29–36px，
         * 而 40–60 片按 8–24px 的步长要走 640–1440px —— 470px 的带上必然压成
         * 2–3 层，实测 129 片时最大连通域 **88%**、竖向扫描线 0 个暗谷。
         * 1.22 → 带子 715px（屏宽的 59%），同样片数基本只走一趟，片与片之间才留得下缝。
         */
        // integrate-blender-carrot：新取景比例尺 204px/单位（旧 293），同一世界跨度只盖 498px；
        // 75 片按 12–24px 步长走 1000–1800px，要折返 2–3 趟 → 压成 4 块、最大一块 65–68%。
        // 2.25（带 918px）摊得太平、竖向只有 2 道层缝（判据 ≥3 暗谷）→ 折中 1.70（±347px、带 694px，
        // 76 片折返约 2 趟）：连通域散开与层缝高度同时有量。
        const val LAND_LADDER_LIMIT = 1.70f

        /** 落地前最后这段高度里向槽位滑动（避免落地瞬间横向硬跳）。 */
        const val LAND_GLIDE_RANGE = 0.9f
        const val LAND_GLIDE_RATE = 14f

        /** 落地横向抖动（在槽位附近的残余随机量，不是「错开」本身）。 */
        const val LAND_JITTER_X = 0.004f
        const val LAND_JITTER_Z = 0.05f

        /** 层序亮度：越早落地越暗（0.88 → 1.00，前 24 片爬满）。 */
        const val LAND_TINT_MIN = 0.88f
        const val LAND_TINT_MAX = 1.00f
        const val LAND_TINT_RAMP = 24

        /**
         * 接触阴影：**世界 y 最低的那 [CONTACT_BAND_FRACTION] 段**压到这个亮度比例
         * （0.60 → 0.46 → 0.20 → 0.18 → 0.30 → **0.40，修复第 4 轮**）。
         *
         * **0.18 改过头了**（主理人点出的「竖向暗谷从 4 退到 2/0/1」就是它）：
         * 带子一深，暗像素就占掉皮堆的一大片，**中位被自己拖下去**、判据的
         * 「亮度 < 0.62× 中位」摘除线跟着降，于是更摘不掉；同时整堆压暗后
         * 「亮度局部最小」的对比度反而变小。0.30 在线性域 → 屏幕 0.55×，
         * 仍低于 0.62× 中位（摘得掉），但不再把中位拖垮。
         *
         * 判据是「最大连通域 ≤皮堆总面积 30%」，而 `tools/lookcheck.py` 判分离时先按
         * **亮度 < 0.62× 皮堆中位**把接触阴影摘掉、再做 3px 开运算。0.46 太浅：
         * 它乘性作用在线性域，屏幕亮度是 `sqrt()`，0.46 → **0.68×** 自身亮度；皮堆中位
         * 88 而单片受光在 110–130，0.68×120 = 82 > 0.62×88 = 55 —— **一个像素都摘不掉**，
         * 实测 96 片落地后整堆仍是 2 块连通域、最大一块 62%。
         * 0.18 → 0.40×自身亮度（≈48），落到 55 以下，缝才真的成缝。
         */
        const val CONTACT_SHADE_MIN = 0.20f

        /**
         * 接触阴影带占片高的比例（从最低点往上算）：**0.12**。
         *
         * **怎么定的**：`0.12` 的定值过程**没有留档**（未进任何 openspec 文档）。
         * 有留档的是上一档 `0.10` 的实测依据（见历史）；现值比它宽 2 个百分点，原因不明。
         *
         * **历史（`0.35 → 0.30 → 0.16 → 0.10 → 0.12`）**，`0.10` 那一步的三个理由是整条线的由来：
         * 1. 「竖向扫描线 ≥3 个暗谷」要求极值两侧 **6–14px 外各自回升 ≥6%**。`0.30` 时带上屏
         *    15–30px 宽、两侧仍落在带子里 → **0 个暗谷**（实测）。
         * 2. 「最大连通域 ≤30%」的判据先按 **亮度 < 0.62× 皮堆中位**摘阴影再数连通域。带子一宽，
         *    暗像素就占了皮堆一小半，**中位自己被拖到 61**、摘除线降到 38，于是 0.18×（屏幕 0.42×）
         *    的带子反而**永远摘不掉** —— 这是个自洽的死循环。
         * 3. `0.10` 让带子只占面积的 ~10%，中位回到单片亮度附近、摘除线升上去，缝才真的被摘掉；
         *    屏上宽度也正好落在 design D7 写的 6–10px。
         * **必须窄**：上面第 1、2 条是一件事的两面，放宽会同时破「≥3 个暗谷」与「连通域 ≤30%」，
         * 所以往回调只能很小步，且要重量化这两项。
         */
        const val CONTACT_BAND_FRACTION = 0.12f

        /** 地面平面：胡萝卜末端在 −3.09，皮堆落在它下方一点。 */
        const val GROUND_Y = -3.10f

        /**
         * 皮堆高度场：横向分桶与半跨度。
         *
         * 跨度必须 ≥ [LAND_LADDER_LIMIT]，否则槽位落在 ±跨度 之外的片会被
         * `groundYAt` / `land` 的 `coerceIn` 压到边桶上、全堆叠成两座塔。
         * 桶宽 = 2×1.30/26 = 0.10 世界单位 **≈29px**，与 8–24px 的错开步长同量级：
         * 相邻一两片常落在同一桶里、彼此抬高，堆才有层次而不是一张平铺的片阵。
         */
        const val PILE_BUCKETS = 32
        const val PILE_HALF_SPAN = 1.75f

        /**
         * 每落一片抬高多少：**0.070**（`pileHeight[idx] = min(pileHeight[idx] + PILE_STEP, MAX_PILE_HEIGHT)`）。
         *
         * **怎么定的**：`0.070` 的定值过程**没有留档**（未进任何 openspec 文档）。
         * 有留档的是上一档 `0.045` 的推导（见历史），方向仍成立；从 0.045 抬到 0.070 的原因不明。
         *
         * **历史（`0.0070 → 0.0105 → 0.0130 → 0.045 → 0.070`）**，`0.045` 那一步的推导是整条线的由来：
         * 阶梯槽位每片只推进 8–24px，而一片皮投影宽 32–41px —— 96 片落在 ±234px 的带子里，
         * 每个 x 位置压着 ≈6 片。`0.013` 时 6 层加起来才 0.078 世界单位（≈23px），屏幕上就是一块
         * 3px 一层、谁也看不见谁的平板：整堆一个连通域、竖向扫描线 0 个暗谷（实测）。`0.045` 让
         * 每层在屏幕上抬 ≈13px，堆成真正的「一摞」，竖向扫描线才有 ≥3 道层缝。
         *
         * **三个数联动，改一个必须重算另两个**：单桶堆高 = `min(片数/PILE_BUCKETS × PILE_STEP,
         * [MAX_PILE_HEIGHT])`。按现值：96 片时 `96/26 ≈ 3.7 片/桶` → 堆高 ≈ **0.26**；
         * 片堆满到 `MAX_LANDED = 120` 时 `120/26 ≈ 4.6 片/桶` → ≈ **0.32**，正好顶到上限
         * （`0.32 / 0.070 ≈ 4.6`，即一个桶落 5 片就封顶）。也就是说满堆时高度是被夹住的，
         * 再抬 `PILE_STEP` 只会让封顶来得更早、不会更高。
         */
        // 0.070 → 0.16（integrate-blender-carrot 5.4 实测）：新资产皮堆更散（带宽 694px），
        // 0.070 时 75 片竖向只堆出 43px、暗谷 3/3/2 抖动；0.10 堆高 ~61px 仍偶发 1 道；
        // 0.16 → 76 片竖向 203–250px，3 次实测暗谷 4/3/4（见 state）。
        // MAX_PILE_HEIGHT 同步 0.32 → 0.55（112 片封顶 112/32×0.16=0.56）。
        const val PILE_STEP = 0.16f

        /**
         * 皮堆高度上限（`0.42 → 0.32`）：单桶高度被 `min(片数 / [PILE_BUCKETS] × [PILE_STEP], 本值)` 夹住。
         * 按现值算：96 片时 `96 / 26 × 0.070 ≈ 0.26`（留出顶部余量）；满 [MAX_LANDED] = 120 片时
         * `120 / 26 ≈ 4.6 片/桶 × 0.070 ≈ 0.32`，正好封顶。
         * 旧注释写「96 片 / 20 桶 × 0.045 ≈ 0.22」，**那两个数都已过期**（桶数 26、步长 0.070），
         * 别拿它反推本值。
         */
        const val MAX_PILE_HEIGHT = 0.55f

        /** 皮屑高光：比表皮更散（它不是刚削开的面）。 */
        const val SHEET_SPEC_POW = 40f
        const val SHEET_SPEC_GAIN = 0.10f
    }
}
