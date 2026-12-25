package com.carrot.peeler.render

import android.content.res.AssetManager
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.util.Log
import com.carrot.peeler.peel.CarrotCamera
import com.carrot.peeler.peel.CarrotGeometry
import com.carrot.peeler.peel.CarrotMeshAsset
import com.carrot.peeler.peel.CarrotPose
import com.carrot.peeler.peel.PeelEngine
import com.carrot.peeler.peel.PeelFeel
import com.carrot.peeler.peel.PeelMask
import com.carrot.peeler.peel.PeelTuning
import com.carrot.peeler.peel.StrokeResult
import com.carrot.peeler.peel.TearModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * 3D 胡萝卜的 GLES 3.0 渲染器（`GLSurfaceView.Renderer`）。
 *
 * 渲染 + 削皮两条线在这一层汇合：削除真值在 [PeelEngine] 持有的 UV 掩码里（D4.2），
 * 渲染端只做一件事——把掩码脏矩形转成 `GL_R8` texel 并 `glTexSubImage2D`（[GlTextures]）。
 * 着色器按掩码把表皮混成果肉，并在削口一圈给出凹陷 + 受光亮边 / 背光暗边 + 湿润高光（D5）。
 * 皮屑与换根转场是组 7 / 8，本类不含。
 *
 * 三条硬约束：
 * 1. **`onSurfaceCreated` 每次全量重建**：先把所有句柄清零再建（`setPreserveEGLContextOnPause`
 *    只是尽力而为，**不许假设上下文还在**——按 Home 再回来黑屏就是这么来的）。
 * 2. **相机只有一份**：[CarrotCamera] 出投影 / 视图 / 模型矩阵，渲染端**不另算一套**
 *    （两套矩阵 = 系统性错位）。
 * 3. 背景按 design D6：竖向渐变 + 暗角 + 台面 + 接触阴影。纯黑或纯白平色会把 3D 直接压成玩具。
 */
class CarrotRenderer3D(
    private val assets: AssetManager,
    /** 固定旋转角（度）：null = 按 [SPIN_DEG_PER_SEC] 自转。截图闸门用固定角逐帧比对。 */
    private val fixedRotationDeg: Float? = null,
    /** 屏幕密度，只用于把 [PeelTuning.STROKE_STEP_DP] 折算成像素（补点步长）。 */
    private val density: Float = PeelTuning.DEFAULT_DENSITY,
) : GLSurfaceView.Renderer {

    /** 打包网格（`assets/carrot_mesh.bin`，零解析）：顶点 / 索引 direct buffer 直接传 GL。 */
    private val mesh: CarrotMeshAsset get() = CarrotGeometry.mesh

    /**
     * 削除引擎（掩码是唯一真值）。**公开给 [com.carrot.peeler.CarrotGlView]**：
     * 组 8 之后引擎由 View 持有并驱动（D9：可变游戏状态只被 GL 线程碰），渲染器只负责画。
     */
    val engine = PeelEngine(SEED)

    private val viewProjection = FloatArray(16)
    private val model = FloatArray(16)
    private val normalMatrix = FloatArray(9)

    /**
     * 当前帧的模型姿态：`submitStroke` 必须用「画面上这一帧」的旋转角，否则削的位置会漂。
     *
     * 两个来源：外部帧泵（[externalFrame]）每帧写进来（自转 + 转场位移/缩放）；
     * 或没有外部帧泵时按 [SPIN_DEG_PER_SEC] / [fixedRotationDeg] 自算（spike 页用）。
     */
    var pose: CarrotPose = CarrotPose()

    /**
     * 外部帧泵，**在 GL 线程、每帧渲染之前调用**（D9 的「帧泵放 onDrawFrame」）。
     *
     * 注入后本类不再自算旋转角：由 View 在里面推进 `engine.tick` / `spin.advance` / 转场状态机 /
     * 皮屑 / 音频，并回写 [pose] 与 [keyLightGain]。
     */
    var externalFrame: ((dtSec: Float) -> Unit)? = null

    /** 主光强度倍数（D10 的 FINISHED「完成的一亮」×1.06）。 */
    var keyLightGain: Float = 1f

    /**
     * 本根的贴图采样偏移（`[uOffset, vOffset]`），由 seed 决定，换根时随 [resetForSeed] 重算。
     *
     * 表皮与果肉**共用这一组偏移**（着色器里 `texUv = vUv + uTextureUvOffset` 只算一次）：
     * 两张图共用同一套 uv，偏移若不一致，削开处的颜色分界就会与掩码错位。
     * 掩码本身**不参与偏移**（掩码是几何 uv 的真源，挪了就等于削口位置漂移）。
     */
    var uvOffset: FloatArray = uvOffsetOf(engine.phases)
        private set

    /** 可见世界高度（由相机与视口算出）：转场位移与皮屑初速的换算都按它。 */
    var visibleWorldHeight: Float = 0f
        private set

    private var carrotProgram = 0
    private var backgroundProgram = 0
    private var carrotVao = 0
    private var backgroundVao = 0
    private var vertexBuffer = 0
    private var indexBuffer = 0
    private var backgroundBuffer = 0
    private var skinTexture = 0
    private var fleshTexture = 0
    private var normalTexture = 0
    private var roughnessTexture = 0
    private var leafTexture = 0
    private var maskTexture = 0

    /** 皮屑与皮堆（组 7，design D8）。所有可变状态只在 GL 线程碰。 */
    val sheets = PeelSheet3D()
    private var sheetProgram = 0

    /** 主光颜色暂存（不就地改 RenderTuning 的常量数组）。 */
    private val keyColorScratch = FloatArray(3)

    /** 上一帧时间戳（算 dt）与逐帧暂存的姿态矩阵（把表面命中点转到世界空间）。 */
    private var lastFrameNanos = 0L
    private val pointWorld = FloatArray(4)

    /** 射线拾取与投影都用这一台（D6：相机只有一份）。视图层做手势估算时也要读它。 */
    var camera: CarrotCamera = CarrotCamera()
        private set
    private var startedNanos = 0L
    private var frameCount = 0
    private var fpsWindowStartNanos = 0L

    /** 本统计窗口内掩码上传的字节数 / 次数（验收：只在有拖动时上传、单次 ≤16KB）。 */
    private var maskUploadBytesWindow = 0
    private var maskUploadCountWindow = 0

    // uniform 位置（一次性查好，逐帧复用；-1 表示被优化掉了，直接跳过 glUniform*）
    private var uMvp = -1
    private var uModel = -1
    private var uNormalMatrix = -1
    private var uSkin = -1
    private var uFlesh = -1
    private var uNormalMap = -1
    private var uRoughness = -1
    private var uLeaf = -1
    private var uLeafAlphaCutoff = -1
    private var uTextureUvOffset = -1
    private var uCameraPosition = -1
    private var uKeyDirection = -1
    private var uKeyColor = -1
    private var uHemiGround = -1
    private var uHemiSky = -1
    private var uRimColor = -1
    private var uStemAlbedo = -1
    private var uDiffuseGain = -1
    private var uSkinSpecNarrowPow = -1
    private var uSkinSpecNarrowGain = -1
    private var uSkinSpecWidePow = -1
    private var uSkinSpecWideGain = -1
    private var uStemSpecScale = -1
    private var uRimGain = -1
    private var uRimPower = -1
    private var uVerticalShadeLow = -1
    private var uVerticalShadeEdgeLo = -1
    private var uVerticalShadeEdgeHi = -1
    private var uHalfExtentY = -1
    private var uPeelMask = -1
    private var uMaskTexelSize = -1
    private var uPeelEdgeLo = -1
    private var uPeelEdgeHi = -1
    private var uPeelRingLo = -1
    private var uPeelRingHi = -1
    private var uPeelEdgeDarkGain = -1
    private var uPeelEdgeLightGain = -1
    private var uPeelDentNeighborTexels = -1
    private var uPeelRingNeighborTexels = -1
    private var uPeelDentStrength = -1
    private var uPeelDentSlopeRef = -1
    private var uPeelDentVScale = -1
    private var uFleshSpecNarrowPow = -1
    private var uFleshSpecNarrowGain = -1
    private var uFleshSpecWidePow = -1
    private var uFleshSpecWideGain = -1
    private var uFleshLitScale = -1

    private var bTopColor = -1
    private var bBottomColor = -1
    private var bTableColor = -1
    private var bTableHeightRatio = -1
    private var bTableStrength = -1
    private var bVignetteCenter = -1
    private var bVignetteCorner = -1
    private var bVignetteStart = -1
    private var bVignetteEnd = -1
    private var bShadowAlpha = -1
    private var bShadowCenterY = -1
    private var bShadowRadiusX = -1
    private var bShadowRadiusY = -1

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // 每次全量重建：先清句柄（旧上下文已失效，旧句柄不能再被信任）
        releaseAll()

        GLES30.glClearColor(
            RenderTuning.BACKGROUND_BOTTOM[0],
            RenderTuning.BACKGROUND_BOTTOM[1],
            RenderTuning.BACKGROUND_BOTTOM[2],
            1f,
        )
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glCullFace(GLES30.GL_BACK)
        GLES30.glFrontFace(GLES30.GL_CCW)
        GLES30.glDisable(GLES30.GL_BLEND)

        backgroundProgram = GlShaders.buildProgram(
            GlShaders.BACKGROUND_VERTEX,
            GlShaders.BACKGROUND_FRAGMENT,
        )
        carrotProgram = GlShaders.buildProgram(
            GlShaders.CARROT_VERTEX,
            GlShaders.CARROT_FRAGMENT,
        )
        cacheUniforms()

        uploadMesh()
        uploadBackground()
        skinTexture = GlTextures.uploadFromAsset(assets, RenderTuning.SKIN_ASSET)
        fleshTexture = GlTextures.uploadFromAsset(assets, RenderTuning.FLESH_ASSET)
        normalTexture = GlTextures.uploadFromAsset(assets, RenderTuning.NORMAL_ASSET)
        roughnessTexture = GlTextures.uploadFromAsset(assets, RenderTuning.ROUGHNESS_ASSET)
        // 缨叶是 RGBA 图集：不预乘 alpha、横纵都 CLAMP_TO_EDGE（图集不可重复）
        leafTexture = GlTextures.uploadFromAsset(
            assets,
            RenderTuning.LEAF_ASSET,
            wrapS = GLES30.GL_CLAMP_TO_EDGE,
            wrapT = GLES30.GL_CLAMP_TO_EDGE,
            unpremultiplied = true,
        )
        // 削皮掩码（GL_R8，512×384，S=REPEAT / T=CLAMP_TO_EDGE / LINEAR，不生成 mipmap）
        maskTexture = GlTextures.createMaskTexture(PeelMask.MASK_U, PeelMask.MASK_V)
        // **上下文重建后必须整张重传**：这张新纹理是全 0 的，而 `engine.mask` 里的数据还在。
        // 增量上传只覆盖「新脏区」，重建之前削掉的那片永远不会再被传一次 —— 屏幕上表现为
        // 「覆盖率 95%、整根却还是橘皮」（本批修的正是这一类失同步）。换根走 `engine.reset`
        // → `mask.clear()`，同样会把整张标脏，两条路径口径一致。
        engine.mask.markAllDirty()
        // 皮屑（组 7）：program + 一段 VBO（飞行段 + 落地段），每次上下文重建都重来
        sheetProgram = GlShaders.buildProgram(GlShaders.SHEET_VERTEX, GlShaders.SHEET_FRAGMENT)
        sheets.onGlCreated(sheetProgram, skinTexture, fleshTexture)

        startedNanos = System.nanoTime()
        fpsWindowStartNanos = startedNanos
        frameCount = 0
        maskUploadBytesWindow = 0
        maskUploadCountWindow = 0

        Log.i(
            TAG,
            "mesh ready: ${mesh.vertexCount} vertices, ${mesh.triangleCount} triangles " +
                "(body=${mesh.bodyTriangleCount} leaf=${mesh.leafTriangleCount}) " +
                "parts=${mesh.partCounts.contentToString()} meshLoadMs=%.1f ".format(mesh.loadMillis) +
                "length=${CarrotGeometry.length} frameHalf=${CarrotGeometry.frameHalf} " +
                "lookAtY=${CarrotGeometry.lookAtY} halfExtentY=${CarrotGeometry.halfExtentY} " +
                // 采样偏移与 uniform 位置：`uUvLoc < 0` 就说明着色器把这个 uniform 优化掉了，
                // 「每根纹理一样」会当场复现，所以这一项必须在日志里可见
                "uvOffset=${uvOffset[0]},${uvOffset[1]} uUvLoc=$uTextureUvOffset",
        )
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
        // 复用 CarrotCamera（D6）：注视 (0, lookAtY, 0)、d = (frameHalf / 0.70) / tan(17.5°)
        // 透视矩阵由 CarrotCamera 内部按 viewport 建好，本类不另算一套（D11）
        camera = CarrotCamera(width, height)
        // 引擎只需要 density（补点步长）与 stall 判定的参考高度；射线拾取用的 camera 由本类持有
        engine.onViewportChanged(width.toFloat(), height.toFloat(), density)
        // 皮屑初速以 px/s 给出（D8），这里把「1 世界单位 = 多少像素」按当前相机注入
        val visibleHeight = 2f * camera.distance *
            kotlin.math.tan(CarrotCamera.FOV_Y_DEG * 0.5f * Math.PI.toFloat() / 180f)
        visibleWorldHeight = visibleHeight
        sheets.setPixelsPerUnit(height / visibleHeight)
        Log.i(TAG, "surface $width x $height, camera distance=${camera.distance} lookAtY=${camera.lookAtY}")
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()
        val dtSec = if (lastFrameNanos == 0L) 0f else (now - lastFrameNanos) / 1_000_000_000f
        lastFrameNanos = now

        val frame = externalFrame
        if (frame != null) {
            // 帧泵（GL 线程）：推进 spin / 引擎 / 转场 / 音频，并回写 pose 与主光倍数
            frame(dtSec)
        } else {
            val seconds = (now - startedNanos) / 1_000_000_000f
            val angleDeg = fixedRotationDeg ?: ((seconds * SPIN_DEG_PER_SEC) % 360f)
            pose = CarrotPose(rotationDeg = angleDeg)
        }

        // 掩码增量上传：没有脏矩形就一次 GL 调用都不发（「只在有拖动时上传」）
        val uploaded = GlTextures.uploadMaskDirty(maskTexture, engine.mask)
        if (uploaded > 0) {
            maskUploadBytesWindow += uploaded
            maskUploadCountWindow++
        }

        val landedBefore = sheets.landedCount
        sheets.update(dtSec)
        // 落地音（refine-peel-feel 2.5）：每帧最多一记，避免一次落十几片时叠成爆音
        if (sheets.landedCount > landedBefore) onSheetLanded?.invoke()
        sheets.uploadFlying()

        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        drawBackground()
        drawCarrot()
        // 皮屑最后画：它要开双面（关闭背面剔除），画完把剔除恢复给下一帧的胡萝卜
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        sheets.draw(
            viewProjection,
            camera.cameraX,
            camera.cameraY,
            camera.cameraZ,
        )
        GLES30.glEnable(GLES30.GL_CULL_FACE)

        frameCount++
        val windowNanos = now - fpsWindowStartNanos
        if (windowNanos >= 2_000_000_000L) {
            val fps = frameCount * 1_000_000_000f / windowNanos
            // 掩码上传的「典型脏矩形」：只在 2s 聚合行里打一条，不逐帧刷屏。
            // 它是「CPU 削掉了 / GPU 有没有收到」这条链路唯一的现场读数（rect=[c0,r0,c1,r1]）。
            val rect = GlTextures.lastMaskUploadRect
            val rectText = if (rect == null) "none" else "[${rect[0]},${rect[1]},${rect[2]},${rect[3]}]"
            Log.i(
                TAG,
                "fps=%.1f coverage=%.3f maskUpload=%dB/%d次(单次最大=%dB lastRect=%s) sheets=%d飞/%d落"
                    .format(
                        fps,
                        engine.coverage,
                        maskUploadBytesWindow,
                        maskUploadCountWindow,
                        GlTextures.maxMaskUploadBytes,
                        rectText,
                        sheets.flyingCount,
                        sheets.landedCount,
                    ),
            )
            frameCount = 0
            maskUploadBytesWindow = 0
            maskUploadCountWindow = 0
            fpsWindowStartNanos = now
        }
    }

    // ------------------------------------------------------------------ 换根

    /**
     * 换根：重置引擎（掩码清空 + 新 seed 的确定性相位）并**同批**重算贴图采样偏移。
     *
     * 两件事必须一起做：只 reset 引擎，新根纹理与上一根一模一样（偏移没变）；
     * 只换偏移，掩码里还是上一根的削痕。所以调用方只走这一个入口，不再直接碰 `engine.reset`。
     *
     * **必须在 GL 线程调用**（D9）。
     */
    fun resetForSeed(seed: Long) {
        engine.reset(seed)
        uvOffset = uvOffsetOf(engine.phases)
    }

    /**
     * 由本根的确定性相位算贴图采样偏移：`uOffset ∈ [0,1)`、`vOffset ∈ ±[UV_V_OFFSET_MAX]`。
     *
     * `u` 方向是 `REPEAT`，整数偏移视觉上完全等价，所以取满整个 `[0,1)`；
     * `v` 方向是 `CLAMP_TO_EDGE`，偏移大了两端圆头会被拉成条带，只允许小幅。
     * 复用 [PeelEngine.phases]（同一个 xorshift64）——同 seed 必得同偏移，不引入第二个随机源。
     */
    private fun uvOffsetOf(phases: FloatArray): FloatArray =
        floatArrayOf(phases[0], (phases[1] - 0.5f) * 2f * UV_V_OFFSET_MAX)

    /**
     * 皮屑落地回调（**GL 线程**，每帧最多一次）。由 `CarrotGlView` 接上「落地音」。
     */
    var onSheetLanded: (() -> Unit)? = null

    // ------------------------------------------------------------------ 削除

    /**
     * 削除一段（相邻两个触摸采样点）。**必须在 GL 线程调用**（D9：可变游戏状态只被 GL 线程碰），
     * 由 [android.opengl.GLSurfaceView.queueEvent] 投递进来。
     *
     * 姿态取「上一帧画出来的那个角度」：手指看到的是哪一面，就削哪一面。
     *
     * **求值顺序是硬约束（refine-peel-feel 2.3 / design D5）**：
     * 1. 先跑完 `engine.applyStroke` 并算出 `gained`（口径与改动前完全一致）；
     * 2. 再取命中点硬度、走 [TearModel.plan] 决定片数与弧长；
     * 3. 最后按 `pieces` 生成皮屑。
     *
     * 断皮因此在数学上不可能回退削除量 —— 它只决定「生成几片、每片多长」。
     * MUST NOT 把断皮判定挪进 `applyStroke`，也 MUST NOT 按断皮次数给后续落笔降权。
     */
    fun submitStroke(
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        speedPxPerMs: Float = 0f,
    ): StrokeResult {
        val before = engine.mask.peeledTexelCount
        engine.applyStroke(camera, pose, fromX, fromY, toX, toY, speedPxPerMs)
        val gained = engine.mask.peeledTexelCount - before
        // 7.2：生成条件接到「本次拖动产生**新的已削像素**」上。
        // 门槛是新削 texel 数 —— 手指按住不动或只是在已削区蹭，不产生皮屑。
        val hit = camera.pick(pose, toX, toY) ?: camera.pick(pose, fromX, fromY)
        val hardness = if (hit != null) PeelFeel.hardnessAtHit(hit) else 0f
        val plan = TearModel.plan(speedPxPerMs, hardness, gained)
        val tear = plan.pieces > 1
        if (gained > 0) engine.recordPeel(noTear = !tear)
        if (tear) engine.recordTear()
        if (gained < SHEET_MIN_NEW_TEXELS || hit == null) {
            return StrokeResult(gained, tear, hardness, plan.pieces)
        }

        // 表面命中点是**本体坐标**，皮屑活在世界坐标里（模型矩阵已经绕 Y 转过）
        camera.modelMatrix(pose, model)
        val px = hit.point.x
        val py = hit.point.y
        val pz = hit.point.z
        pointWorld[0] = model[0] * px + model[4] * py + model[8] * pz + model[12]
        pointWorld[1] = model[1] * px + model[5] * py + model[9] * pz + model[13]
        pointWorld[2] = model[2] * px + model[6] * py + model[10] * pz + model[14]

        // 按「这一下削掉多少」决定皮的尺寸与片数（用户要求：削的面积大，掉下来的皮就该更大更多）
        val areaScale = (gained / SHEET_AREA_FULL_TEXELS)
            .coerceIn(SHEET_AREA_SCALE_MIN, SHEET_AREA_SCALE_MAX)
        val piecesByArea = when {
            gained < SHEET_PIECES_2_TEXELS -> 1
            gained < SHEET_PIECES_3_TEXELS -> 2
            else -> 3
        }
        val pieceCount = maxOf(plan.pieces, piecesByArea)
        val perScale = when {
            plan.pieces > 1 -> areaScale * plan.arcScale        // 断皮：一条断成两段，总长≈基准
            pieceCount > 1 -> areaScale * SHEET_PER_PIECE_SHRINK // 面积大：多片，每片略短但总量更大
            else -> areaScale
        }
        if (pieceCount <= 1) {
            sheets.spawn(pointWorld[0], pointWorld[1], pointWorld[2], perScale)
            return StrokeResult(gained, tear, hardness, pieceCount)
        }

        // 两片：出生点沿命中点的**切向**各错开 SHEET_SPLIT_OFFSET 世界单位，
        // 否则两片完全重合、读作「只飞了一片」（spec 场景「两片都飞落并堆起」）
        val normal = hit.normal
        var tx = UP_Y * normal.z - UP_Z * normal.y
        var ty = UP_Z * normal.x - UP_X * normal.z
        var tz = UP_X * normal.y - UP_Y * normal.x
        val len = kotlin.math.sqrt(tx * tx + ty * ty + tz * tz)
        val sign = if (engine.tearCount % 2 == 0) 1f else -1f
        if (len > 1e-6f) {
            tx = tx / len * SHEET_SPLIT_OFFSET * sign
            ty = ty / len * SHEET_SPLIT_OFFSET * sign
            tz = tz / len * SHEET_SPLIT_OFFSET * sign
        } else {
            tx = SHEET_SPLIT_OFFSET * sign
            ty = 0f
            tz = 0f
        }
        var i = 0
        while (i < pieceCount) {
            val offsetSign = if (i == 0) 1f else -1f
            sheets.spawn(
                pointWorld[0] + tx * offsetSign,
                pointWorld[1] + ty * offsetSign,
                pointWorld[2] + tz * offsetSign,
                perScale,
            )
            i++
        }
        return StrokeResult(gained, tear, hardness, pieceCount)
    }

    // ------------------------------------------------------------------ 绘制

    private fun drawBackground() {
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(backgroundProgram)
        set3(bTopColor, RenderTuning.BACKGROUND_TOP)
        set3(bBottomColor, RenderTuning.BACKGROUND_BOTTOM)
        set3(bTableColor, RenderTuning.TABLE_COLOR)
        set1(bTableHeightRatio, RenderTuning.TABLE_HEIGHT_RATIO)
        set1(bTableStrength, RenderTuning.TABLE_STRENGTH)
        set1(bVignetteCenter, RenderTuning.VIGNETTE_CENTER)
        set1(bVignetteCorner, RenderTuning.VIGNETTE_CORNER)
        set1(bVignetteStart, RenderTuning.VIGNETTE_START)
        set1(bVignetteEnd, RenderTuning.VIGNETTE_END)
        set1(bShadowAlpha, RenderTuning.CONTACT_SHADOW_ALPHA)
        set1(bShadowCenterY, RenderTuning.CONTACT_SHADOW_CENTER_Y)
        set1(bShadowRadiusX, RenderTuning.CONTACT_SHADOW_RADIUS_X)
        set1(bShadowRadiusY, RenderTuning.CONTACT_SHADOW_RADIUS_Y)
        GLES30.glBindVertexArray(backgroundVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindVertexArray(0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun drawCarrot() {
        val pose = this.pose
        camera.viewProjection(pose, viewProjection)
        camera.modelMatrix(pose, model)

        // 模型矩阵只有绕 Y 旋转（无缩放 / 平移），左上 3×3 即法线矩阵
        normalMatrix[0] = model[0]
        normalMatrix[1] = model[1]
        normalMatrix[2] = model[2]
        normalMatrix[3] = model[4]
        normalMatrix[4] = model[5]
        normalMatrix[5] = model[6]
        normalMatrix[6] = model[8]
        normalMatrix[7] = model[9]
        normalMatrix[8] = model[10]

        GLES30.glUseProgram(carrotProgram)
        GLES30.glUniformMatrix4fv(uMvp, 1, false, viewProjection, 0)
        GLES30.glUniformMatrix4fv(uModel, 1, false, model, 0)
        GLES30.glUniformMatrix3fv(uNormalMatrix, 1, false, normalMatrix, 0)
        set3(uCameraPosition, floatArrayOf(camera.cameraX, camera.cameraY, camera.cameraZ))
        set3(uKeyDirection, RenderTuning.KEY_DIRECTION)
        // 主光倍数：转场 FINISHED 的「完成的一亮」（D10）
        keyColorScratch[0] = RenderTuning.KEY_COLOR[0] * keyLightGain
        keyColorScratch[1] = RenderTuning.KEY_COLOR[1] * keyLightGain
        keyColorScratch[2] = RenderTuning.KEY_COLOR[2] * keyLightGain
        set3(uKeyColor, keyColorScratch)
        set3(uHemiGround, RenderTuning.HEMI_GROUND)
        set3(uHemiSky, RenderTuning.HEMI_SKY)
        set3(uRimColor, RenderTuning.RIM_COLOR)
        set3(uStemAlbedo, RenderTuning.STEM_ALBEDO)
        set1(uDiffuseGain, RenderTuning.DIFFUSE_GAIN)
        set1(uSkinSpecNarrowPow, RenderTuning.SKIN_SPEC_NARROW_POW)
        set1(uSkinSpecNarrowGain, RenderTuning.SKIN_SPEC_NARROW_GAIN)
        set1(uSkinSpecWidePow, RenderTuning.SKIN_SPEC_WIDE_POW)
        set1(uSkinSpecWideGain, RenderTuning.SKIN_SPEC_WIDE_GAIN)
        set1(uStemSpecScale, RenderTuning.STEM_SPEC_SCALE)
        set1(uRimGain, RenderTuning.RIM_GAIN)
        set1(uRimPower, RenderTuning.RIM_POWER)
        set1(uVerticalShadeLow, RenderTuning.VERTICAL_SHADE_LOW)
        set1(uVerticalShadeEdgeLo, RenderTuning.VERTICAL_SHADE_EDGE_LO)
        set1(uVerticalShadeEdgeHi, RenderTuning.VERTICAL_SHADE_EDGE_HI)
        // 分母引用形体真值（CarrotGeometry.halfExtentY = 3.39），**不写死**
        set1(uHalfExtentY, CarrotGeometry.halfExtentY)
        set1(uLeafAlphaCutoff, RenderTuning.LEAF_ALPHA_CUTOFF)
        // 削开处（D5）：掩码 uv 就是贴图 uv，texel 尺寸是掩码自己的分辨率，不是 1/1024
        set1(uPeelEdgeLo, RenderTuning.PEEL_EDGE_LO)
        set1(uPeelEdgeHi, RenderTuning.PEEL_EDGE_HI)
        set1(uPeelRingLo, RenderTuning.PEEL_RING_LO)
        set1(uPeelRingHi, RenderTuning.PEEL_RING_HI)
        set1(uPeelEdgeDarkGain, RenderTuning.PEEL_EDGE_DARK_GAIN)
        set1(uPeelEdgeLightGain, RenderTuning.PEEL_EDGE_LIGHT_GAIN)
        set1(uPeelDentNeighborTexels, RenderTuning.PEEL_DENT_NEIGHBOR_TEXELS)
        set1(uPeelRingNeighborTexels, RenderTuning.PEEL_RING_NEIGHBOR_TEXELS)
        set1(uPeelDentStrength, RenderTuning.PEEL_DENT_STRENGTH)
        set1(uPeelDentSlopeRef, RenderTuning.PEEL_DENT_SLOPE_REF)
        set1(uPeelDentVScale, RenderTuning.PEEL_DENT_V_SCALE)
        set1(uFleshSpecNarrowPow, RenderTuning.FLESH_SPEC_NARROW_POW)
        set1(uFleshSpecNarrowGain, RenderTuning.FLESH_SPEC_NARROW_GAIN)
        set1(uFleshSpecWidePow, RenderTuning.FLESH_SPEC_WIDE_POW)
        set1(uFleshSpecWideGain, RenderTuning.FLESH_SPEC_WIDE_GAIN)
        set3(uFleshLitScale, RenderTuning.FLESH_LIT_SCALE)
        GLES30.glUniform2f(
            uMaskTexelSize,
            1f / PeelMask.MASK_U,
            1f / PeelMask.MASK_V,
        )

        // 两张贴图共用的一组采样偏移（按 seed 变，换根时两两不同）。掩码不吃这个偏移：
        // 掩码与几何是同一套 uv，挪了削口就与手指位置错位。
        GLES30.glUniform2f(uTextureUvOffset, uvOffset[0], uvOffset[1])

        bindTexture(0, skinTexture, uSkin)
        bindTexture(1, fleshTexture, uFlesh)
        bindTexture(2, normalTexture, uNormalMap)
        bindTexture(3, roughnessTexture, uRoughness)
        bindTexture(4, leafTexture, uLeaf)
        bindTexture(5, maskTexture, uPeelMask)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)

        // 两次 draw：先 body 段（表皮 + 冠基，保留背面剔除），再 leaf 段（缨叶，双面）
        GLES30.glBindVertexArray(carrotVao)
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glDrawElements(
            GLES30.GL_TRIANGLES, mesh.bodyIndexCount, GLES30.GL_UNSIGNED_SHORT, 0,
        )
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDrawElements(
            GLES30.GL_TRIANGLES,
            mesh.leafIndexCount,
            GLES30.GL_UNSIGNED_SHORT,
            mesh.bodyIndexCount * 2,
        )
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glBindVertexArray(0)
    }

    private fun bindTexture(unit: Int, texture: Int, uniform: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        if (uniform >= 0) GLES30.glUniform1i(uniform, unit)
    }

    // ------------------------------------------------------------------ 资源

    /** 清空全部缓存句柄（上下文可能已换，旧 id 一律作废）。 */
    private fun releaseAll() {
        sheets.onGlReleased()
        if (sheetProgram != 0) GLES30.glDeleteProgram(sheetProgram)
        sheetProgram = 0
        GlTextures.release(
            skinTexture, fleshTexture, normalTexture, roughnessTexture, leafTexture, maskTexture,
        )
        skinTexture = 0
        fleshTexture = 0
        normalTexture = 0
        roughnessTexture = 0
        leafTexture = 0
        maskTexture = 0
        if (carrotProgram != 0) GLES30.glDeleteProgram(carrotProgram)
        if (backgroundProgram != 0) GLES30.glDeleteProgram(backgroundProgram)
        carrotProgram = 0
        backgroundProgram = 0
        val buffers = intArrayOf(vertexBuffer, indexBuffer, backgroundBuffer)
            .filter { it != 0 }.toIntArray()
        if (buffers.isNotEmpty()) GLES30.glDeleteBuffers(buffers.size, buffers, 0)
        vertexBuffer = 0
        indexBuffer = 0
        backgroundBuffer = 0
        val vaos = intArrayOf(carrotVao, backgroundVao).filter { it != 0 }.toIntArray()
        if (vaos.isNotEmpty()) GLES30.glDeleteVertexArrays(vaos.size, vaos, 0)
        carrotVao = 0
        backgroundVao = 0
    }

    private fun cacheUniforms() {
        uMvp = GLES30.glGetUniformLocation(carrotProgram, "uModelViewProjection")
        uModel = GLES30.glGetUniformLocation(carrotProgram, "uModel")
        uNormalMatrix = GLES30.glGetUniformLocation(carrotProgram, "uNormalMatrix")
        uSkin = GLES30.glGetUniformLocation(carrotProgram, "uSkin")
        uFlesh = GLES30.glGetUniformLocation(carrotProgram, "uFlesh")
        uNormalMap = GLES30.glGetUniformLocation(carrotProgram, "uNormalMap")
        uRoughness = GLES30.glGetUniformLocation(carrotProgram, "uRoughness")
        uLeaf = GLES30.glGetUniformLocation(carrotProgram, "uLeaf")
        uLeafAlphaCutoff = GLES30.glGetUniformLocation(carrotProgram, "uLeafAlphaCutoff")
        uTextureUvOffset = GLES30.glGetUniformLocation(carrotProgram, "uTextureUvOffset")
        uCameraPosition = GLES30.glGetUniformLocation(carrotProgram, "uCameraPosition")
        uKeyDirection = GLES30.glGetUniformLocation(carrotProgram, "uKeyDirection")
        uKeyColor = GLES30.glGetUniformLocation(carrotProgram, "uKeyColor")
        uHemiGround = GLES30.glGetUniformLocation(carrotProgram, "uHemiGround")
        uHemiSky = GLES30.glGetUniformLocation(carrotProgram, "uHemiSky")
        uRimColor = GLES30.glGetUniformLocation(carrotProgram, "uRimColor")
        uStemAlbedo = GLES30.glGetUniformLocation(carrotProgram, "uStemAlbedo")
        uDiffuseGain = GLES30.glGetUniformLocation(carrotProgram, "uDiffuseGain")
        uSkinSpecNarrowPow = GLES30.glGetUniformLocation(carrotProgram, "uSkinSpecNarrowPow")
        uSkinSpecNarrowGain = GLES30.glGetUniformLocation(carrotProgram, "uSkinSpecNarrowGain")
        uSkinSpecWidePow = GLES30.glGetUniformLocation(carrotProgram, "uSkinSpecWidePow")
        uSkinSpecWideGain = GLES30.glGetUniformLocation(carrotProgram, "uSkinSpecWideGain")
        uStemSpecScale = GLES30.glGetUniformLocation(carrotProgram, "uStemSpecScale")
        uRimGain = GLES30.glGetUniformLocation(carrotProgram, "uRimGain")
        uRimPower = GLES30.glGetUniformLocation(carrotProgram, "uRimPower")
        uVerticalShadeLow = GLES30.glGetUniformLocation(carrotProgram, "uVerticalShadeLow")
        uVerticalShadeEdgeLo = GLES30.glGetUniformLocation(carrotProgram, "uVerticalShadeEdgeLo")
        uVerticalShadeEdgeHi = GLES30.glGetUniformLocation(carrotProgram, "uVerticalShadeEdgeHi")
        uHalfExtentY = GLES30.glGetUniformLocation(carrotProgram, "uHalfExtentY")
        uPeelMask = GLES30.glGetUniformLocation(carrotProgram, "uPeelMask")
        uMaskTexelSize = GLES30.glGetUniformLocation(carrotProgram, "uMaskTexelSize")
        uPeelEdgeLo = GLES30.glGetUniformLocation(carrotProgram, "uPeelEdgeLo")
        uPeelEdgeHi = GLES30.glGetUniformLocation(carrotProgram, "uPeelEdgeHi")
        uPeelRingLo = GLES30.glGetUniformLocation(carrotProgram, "uPeelRingLo")
        uPeelRingHi = GLES30.glGetUniformLocation(carrotProgram, "uPeelRingHi")
        uPeelEdgeDarkGain = GLES30.glGetUniformLocation(carrotProgram, "uPeelEdgeDarkGain")
        uPeelEdgeLightGain = GLES30.glGetUniformLocation(carrotProgram, "uPeelEdgeLightGain")
        uPeelDentNeighborTexels = GLES30.glGetUniformLocation(carrotProgram, "uPeelDentNeighborTexels")
        uPeelRingNeighborTexels = GLES30.glGetUniformLocation(carrotProgram, "uPeelRingNeighborTexels")
        uPeelDentStrength = GLES30.glGetUniformLocation(carrotProgram, "uPeelDentStrength")
        uPeelDentSlopeRef = GLES30.glGetUniformLocation(carrotProgram, "uPeelDentSlopeRef")
        uPeelDentVScale = GLES30.glGetUniformLocation(carrotProgram, "uPeelDentVScale")
        uFleshSpecNarrowPow = GLES30.glGetUniformLocation(carrotProgram, "uFleshSpecNarrowPow")
        uFleshSpecNarrowGain = GLES30.glGetUniformLocation(carrotProgram, "uFleshSpecNarrowGain")
        uFleshSpecWidePow = GLES30.glGetUniformLocation(carrotProgram, "uFleshSpecWidePow")
        uFleshSpecWideGain = GLES30.glGetUniformLocation(carrotProgram, "uFleshSpecWideGain")
        uFleshLitScale = GLES30.glGetUniformLocation(carrotProgram, "uFleshLitScale")

        bTopColor = GLES30.glGetUniformLocation(backgroundProgram, "uTopColor")
        bBottomColor = GLES30.glGetUniformLocation(backgroundProgram, "uBottomColor")
        bTableColor = GLES30.glGetUniformLocation(backgroundProgram, "uTableColor")
        bTableHeightRatio = GLES30.glGetUniformLocation(backgroundProgram, "uTableHeightRatio")
        bTableStrength = GLES30.glGetUniformLocation(backgroundProgram, "uTableStrength")
        bVignetteCenter = GLES30.glGetUniformLocation(backgroundProgram, "uVignetteCenter")
        bVignetteCorner = GLES30.glGetUniformLocation(backgroundProgram, "uVignetteCorner")
        bVignetteStart = GLES30.glGetUniformLocation(backgroundProgram, "uVignetteStart")
        bVignetteEnd = GLES30.glGetUniformLocation(backgroundProgram, "uVignetteEnd")
        bShadowAlpha = GLES30.glGetUniformLocation(backgroundProgram, "uShadowAlpha")
        bShadowCenterY = GLES30.glGetUniformLocation(backgroundProgram, "uShadowCenterY")
        bShadowRadiusX = GLES30.glGetUniformLocation(backgroundProgram, "uShadowRadiusX")
        bShadowRadiusY = GLES30.glGetUniformLocation(backgroundProgram, "uShadowRadiusY")
    }

    /**
     * 上传打包网格：**一个交错顶点缓冲（40B stride）+ 一个索引缓冲**，按属性偏移建 VAO。
     *
     * 布局：`pos@0(3f) normal@12(3f) uv@24(2f) part@32(1f) wind@36(1f)`——与 `pack_carrot.py` 一致。
     * `glBufferData` 直接用 [CarrotMeshAsset.vertexBuffer] / [CarrotMeshAsset.indexBuffer]（direct、小端、position=0），
     * 不复制成 FloatArray / ShortArray。
     */
    private fun uploadMesh() {
        val vao = IntArray(1)
        GLES30.glGenVertexArrays(1, vao, 0)
        carrotVao = vao[0]
        GLES30.glBindVertexArray(carrotVao)

        val buffers = IntArray(2)
        GLES30.glGenBuffers(2, buffers, 0)
        vertexBuffer = buffers[0]
        indexBuffer = buffers[1]

        val stride = CarrotMeshAsset.VERTEX_STRIDE_BYTES
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vertexBuffer)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            mesh.vertexBuffer.capacity(),
            mesh.vertexBuffer,
            GLES30.GL_STATIC_DRAW,
        )
        bindAttribPointer(0, 3, stride, 0)
        bindAttribPointer(1, 3, stride, 12)
        bindAttribPointer(2, 2, stride, 24)
        bindAttribPointer(3, 1, stride, 32)
        bindAttribPointer(4, 1, stride, 36)

        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, indexBuffer)
        GLES30.glBufferData(
            GLES30.GL_ELEMENT_ARRAY_BUFFER,
            mesh.indexBuffer.capacity(),
            mesh.indexBuffer,
            GLES30.GL_STATIC_DRAW,
        )
        GLES30.glBindVertexArray(0)
    }

    private fun bindAttribPointer(location: Int, size: Int, stride: Int, offsetBytes: Int) {
        GLES30.glEnableVertexAttribArray(location)
        GLES30.glVertexAttribPointer(location, size, GLES30.GL_FLOAT, false, stride, offsetBytes)
    }

    private fun floatBuffer(data: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder())
            .asFloatBuffer().put(data).also { it.position(0) }

    private fun bindAttribute(buffer: Int, data: FloatArray, location: Int, size: Int) {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffer)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER, data.size * 4, floatBuffer(data), GLES30.GL_STATIC_DRAW,
        )
        GLES30.glEnableVertexAttribArray(location)
        GLES30.glVertexAttribPointer(location, size, GLES30.GL_FLOAT, false, 0, 0)
    }

    private fun uploadBackground() {
        val vao = IntArray(1)
        GLES30.glGenVertexArrays(1, vao, 0)
        backgroundVao = vao[0]
        GLES30.glBindVertexArray(backgroundVao)

        val buffers = IntArray(1)
        GLES30.glGenBuffers(1, buffers, 0)
        backgroundBuffer = buffers[0]
        // 覆盖整个屏幕的大三角形（比两个三角形少一条对角线接缝）
        bindAttribute(backgroundBuffer, FULLSCREEN_TRIANGLE, 0, 2)
        GLES30.glBindVertexArray(0)
    }

    private fun set1(location: Int, value: Float) {
        if (location >= 0) GLES30.glUniform1f(location, value)
    }

    private fun set3(location: Int, value: FloatArray) {
        if (location >= 0) GLES30.glUniform3f(location, value[0], value[1], value[2])
    }

    private companion object {
        const val TAG = "PEEL"

        /** 自转角速度（度/秒）：截图闸门可以固定角度，真机观察时用这个慢速自转。 */
        const val SPIN_DEG_PER_SEC = 20f

        /** 每根胡萝卜的确定性种子（相位用；换根时由组 8 换成新 seed）。 */
        const val SEED = 20261202L

        /**
         * `v` 方向采样偏移的最大幅度（占贴图高度）。
         *
         * `WRAP_T = CLAMP_TO_EDGE`：偏移超出贴图边界会被钳到边缘像素，两端圆头读作被拉花的条带。
         * 4% 在 1024 高的图上是 41 texel，足够让相邻两根的皮纹错开，又不会碰到圆头的拉伸区。
         */
        const val UV_V_OFFSET_MAX = 0.04f

        /**
         * 一段拖动至少要削掉这么多个**新** texel 才生成一片皮（7.2「一次削除只生成 1 片」）。
         *
         * 笔刷一次落章覆盖数千 texel，但在已削区反复蹭只增加很少的新 texel —— 这个门槛
         * 正好把「真的削下来一层」与「在削口上摩擦」分开。
         */
        const val SHEET_MIN_NEW_TEXELS = 120

        /**
         * 断皮两片的出生点沿命中点切向各错开的距离（世界单位，refine-peel-feel 2.3）。
         *
         * 规格要求「≥0.02 世界单位，避免完全重合」：两片如果同点出生，投影里就是一片，
         * 读作「只飞了一片、另一片消失」。
         */
        const val SHEET_SPLIT_OFFSET = 0.02f

        /**
         * 皮屑的**尺寸与片数随这一下削掉多少变化**（用户要求：削得面积大，掉下来的皮就该更大更多）。
         *
         * 旧实现一片皮固定尺寸、一次只掉一片，结果「削掉一大块也只飞一条细皮」，视觉上完全不成比例。
         * 现在按 `gained`（本次新增已削 texel 数）缩放：
         * - 尺寸：`gained / SHEET_AREA_FULL_TEXELS`，夹在 [MIN, MAX] —— 轻轻擦掉一小条 vs 狠狠划一大片
         * - 片数：过 420 掉两片、过 1100 掉三片（与断皮取较大者，断皮那套逻辑不变）
         */
        const val SHEET_AREA_FULL_TEXELS = 600f
        const val SHEET_AREA_SCALE_MIN = 0.55f
        const val SHEET_AREA_SCALE_MAX = 1.9f
        const val SHEET_PIECES_2_TEXELS = 420
        const val SHEET_PIECES_3_TEXELS = 1100

        /** 因面积大而多片时，每片相对基准略短（总皮量仍更大）；断皮另有 [TearModel] 的 0.55 系数。 */
        const val SHEET_PER_PIECE_SHRINK = 0.75f

        /** 世界坐标的 +Y（算切向用）。 */
        private const val UP_X = 0f
        private const val UP_Y = 1f
        private const val UP_Z = 0f

        /** 全屏三角形（NDC）。 */
        val FULLSCREEN_TRIANGLE = floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f)
    }
}
