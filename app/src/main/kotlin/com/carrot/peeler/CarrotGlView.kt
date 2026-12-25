package com.carrot.peeler

import android.content.Context
import android.opengl.GLSurfaceView
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import com.carrot.peeler.audio.SandAudioPlayer
import com.carrot.peeler.audio.SynthEvent
import com.carrot.peeler.haptic.Haptics
import com.carrot.peeler.peel.CarrotGeometry
import com.carrot.peeler.peel.CarrotPose
import com.carrot.peeler.peel.FeelTier
import com.carrot.peeler.peel.PeelFeel
import com.carrot.peeler.peel.PeelMask
import com.carrot.peeler.peel.PeelTuning
import com.carrot.peeler.peel.SpinState
import com.carrot.peeler.render.CarrotRenderer3D
import com.carrot.peeler.ui.PeelHud
import com.carrot.peeler.ui.PeelSettings
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 3D 胡萝卜的全部玩法（D1 / D7 / D9 / D10）。
 *
 * 这一层只做三件事，别的一律交给下面两个组件：
 * 1. **触摸 → 削除**：UI 线程只跟踪首个 `ACTION_DOWN` 的 pointerId、记一份 `lastTouch` 估算
 *    `fingerVx`，真正的 `engine.applyStroke` 用 `queueEvent` 投到 GL 线程（D9：可变游戏状态
 *    只被 GL 线程碰，不加锁）。
 * 2. **帧泵**：`onDrawFrame`（GL 线程）里 `dt → engine.tick → spin.advance → 转场状态机 →
 *    皮屑 → 音频强度 → 回写 pose`，渲染本身由 [CarrotRenderer3D] 完成。
 * 3. **三类反馈**：沙沙声（[SandAudioPlayer]）、短震（[Haptics]）、皮屑（`PeelSheet3D`），
 *    触发条件都是同一件事 ——「本次拖动产生了新的已削像素」。
 *
 * 换根转场（D10）：`PEELING → FINISHED(280ms) → LEAVING(220ms) → ENTERING(320ms) → PEELING`，
 * 全程零点击。所有时长都是 [PeelTuning] 里的常量，不在这里写第二份。
 *
 * 对外只暴露两个回调给 HUD：[onProgressChanged]（整数百分比变化才投）与 [onRootChanged]
 * （换根时投一次），以及 [requestAdvance]（手动换根，与自动换根共用同一条转场）。
 */
class CarrotGlView(context: Context) : GLSurfaceView(context) {

    private companion object {
        const val TAG = "PEEL"

        const val PHASE_PEELING = 0
        const val PHASE_FINISHED = 1
        const val PHASE_LEAVING = 2
        const val PHASE_ENTERING = 3

        /** 掉帧保护：单帧 dt 上限（与 2D 版一致，避免切回前台时一步跳完整个转场）。 */
        const val MAX_FRAME_MS = 50f

        /** 削除速率的指数平滑时间常数。 */
        const val RATE_SMOOTHING_SEC = 0.1f

        /** 低于该速度视为未削，避免静音时仍判为发声。 */
        const val SOUND_ACTIVE_THRESHOLD = 0.02f

        /**
         * 音效强度归一化用的「满速」削除速率（**掩码 texel / 秒**）。
         *
         * 2D 版这里用的是「格 / 秒」（260 格/秒，量纲随 2D 网格一起删除）。
         * 3D 的掩码是 512×384 = 196,608 个 texel（侧面带 184,320），笔刷一次落章约 3.9k 个 texel，
         * 正常拖动每秒新增 8k–3 万 texel —— 取 **16000** 让一次中速拖动落在 0.5–0.8。
         * 这个量纲只在 3D 成立，所以不放回 `PeelTuning`（那里的常量是手感口径，不含渲染量纲）。
         */
        const val SOUND_REFERENCE_TEXELS_PER_SEC = 16_000f

        /** 抬手/换根后音频强度归零的上限时间（D10 的「150ms 内静音」）。 */
        const val SOUND_SILENCE_MS = 150f

        const val INITIAL_SEED = 0x5DEECE66DL

        /** 换根时推进 seed 的常数（确定性，不依赖时间）。 */
        const val SEED_STEP = 6364136223846793005L
        const val SEED_OFFSET = 1442695040888963407L
    }

    /**
     * 形体真值来自 Blender 资产的打包网格（integrate-blender-carrot）：必须作为**声明在渲染器之前**
     * 的属性先初始化——Kotlin 按声明顺序执行属性初始化，之前写成 `init { install() }` 排在
     * `renderer` 后面，真机冷启动直接 `ExceptionInInitializerError`（CarrotCamera 静态块先读
     * halfExtentY，此时还没 install，走到 JVM 单测路径找不到 bin）。
     */
    private val geometryAsset = CarrotGeometry.install(
        context.assets.open("carrot_mesh.bin").readBytes(),
    ).also { asset ->
        android.util.Log.i(
            "PEEL",
            "geometry ready: vertices=${asset.vertexCount} triangles=${asset.triangleCount} " +
                "body=${asset.bodyTriangleCount} leaf=${asset.leafTriangleCount} " +
                "parts=${asset.partCounts.contentToString()} meshLoadMs=%.1f".format(asset.loadMillis),
        )
    }
    private val renderer = CarrotRenderer3D(context.assets, null, resources.displayMetrics.density)
    private val spin = SpinState()
    private val haptics = Haptics(context)
    private val audio = SandAudioPlayer(context)
    private val density = resources.displayMetrics.density

    // ---- 输入（UI 线程写、GL 线程读；都只是估算值，不需要同步） ----

    private var activePointerId = -1
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var lastTouchMs = 0L

    /** 本次拖动是否命中过本体（轮廓外拖动不转、不削、不出声）。 */
    @Volatile
    private var gestureHitsCarrot = false

    @Volatile
    private var fingerVx = 0f

    @Volatile
    private var gestureActive = false

    /** UI 线程投进来的触摸段数（GL 线程用于判断「本帧有没有拖动」）。 */
    private val pendingSegments = AtomicInteger(0)

    // ---- 帧泵状态（只被 GL 线程碰） ----

    /** 当前转场阶段（UI 线程的 `requestAdvance` / 触摸也会读，故 volatile）。 */
    @Volatile
    private var phase = PHASE_PEELING
    private var phaseElapsedMs = 0f
    private var carrotSeed = INITIAL_SEED

    /**
     * 手动换根请求（UI 线程写、GL 线程消费）。
     *
     * 只是**一个标志位**，真正的转场仍然由 [advancePhase] 的 `PHASE_PEELING` 分支发起 ——
     * 手动与自动因此走**完全相同**的 `FINISHED → LEAVING → ENTERING` 流程，不存在第二套转场。
     */
    @Volatile
    private var advanceRequested = false

    /** 上一次投递出去的整数百分比（-1 = 还没投过）。只在 GL 线程读写。 */
    private var lastProgressPercent = -1

    // ---- 对 HUD 的回调（都在主线程投递） ----

    /** 进度变化回调：**只在整数百分比变化时**投递（不每帧投）；口径见 [PeelHud.progressPercent]。 */
    var onProgressChanged: ((percent: Int) -> Unit)? = null

    /** 换根回调：新一根开始落位（`ENTERING`）时投递一次；自动与手动换根共用。 */
    var onRootChanged: (() -> Unit)? = null

    /**
     * 全局静音开关（UI 线程调）。`SandAudioPlayer` 那边是 `@Volatile`，
     * 因此这里直接写即可，不必投递到 GL 线程。
     */
    fun setSoundMuted(muted: Boolean) {
        soundMuted = muted
        audio.setMuted(muted)
    }

    /**
     * 震动开关（UI 线程调）。关掉后 `Haptics` 的任何路径都不会碰振动器，
     * 并清空 planner 的窗口预算（否则重新打开的第一下会被旧预算挡掉）。
     */
    fun setHapticsEnabled(enabled: Boolean) {
        hapticsEnabled = enabled
        haptics.setEnabled(enabled)
    }

    /** 当前两个开关的镜像值（诊断 / 日志用）。 */
    fun isSoundMuted(): Boolean = soundMuted

    fun isHapticsEnabled(): Boolean = hapticsEnabled

    private var lastFrameNanos = 0L
    private var lastSeenTexels = 0
    private var smoothedRate = 0f
    private var speedNorm = 0f
    private var lastSoundMs = 0L
    private var lastLogMs = 0L
    private var audioStarted = false

    /** 震动触发次数（诊断用：验收要看「每削一下一记、高速往返被节流」）。 */
    private var hapticFires = 0

    /**
     * 最近一段削除产生的**新增已削 texel 数**（`gained`），只供 500ms 观测日志使用。
     *
     * 与 `h` 配对读：`h` 高（结节）而 `gained` 小是「阻力生效」的唯一真机证据
     * （refine-peel-feel 批 1 验收项）。
     */
    private var lastGained = 0

    /**
     * 上一个 500ms 窗口内累计的 `gained`。
     *
     * 单段的 `gained` 是**边际量**（同一次滑动的第 2..n 个补点只补一条细边），
     * 一笔的总削除量要看窗口累计值——它才等于「这一笔新削掉多少 texel」，
     * 因此才是「结节处削得少」的可读证据。
     */
    private var gainedSum = 0

    /** 最近一段是否断皮 / 生成几片（只供 500ms 日志与验收脚本）。 */
    private var lastTear = false
    private var lastPieces = 1

    /** 音效事件层的实际触发次数（断裂 / 落地），供「三层是否都接上」的验收读数。 */
    private var tearEvents = 0
    private var landEvents = 0

    /** 最近一次震动档位（只供日志；`tier=` 字段）。 */
    private var lastTier = FeelTier.SMOOTH

    /** 两个开关的镜像（`@Volatile`：UI 线程写、GL 线程读，与 `gestureActive` 同模式）。 */
    @Volatile
    private var soundMuted = PeelSettings.DEFAULT_SOUND_MUTED

    @Volatile
    private var hapticsEnabled = PeelSettings.DEFAULT_HAPTICS_ENABLED

    /** 首帧之后再起音频线程（AudioTrack 创建约 10–30ms，别挡「打开即玩」）。 */
    private val startAudioTask = Runnable { audio.start() }

    /** 可见世界高度（渲染器按相机算好后由帧泵读），转场位移按它换算。 */
    private var visibleWorldHeight = 9.257f

    /** 每帧复用的 pose（避免 120Hz 下每帧分配）。 */
    private var offsetX = 0f
    private var offsetY = 0f
    private var scale = 1f
    private var keyLightGain = 1f

    init {
        setEGLContextClientVersion(3)
        // 默认配置是 RGB_565：背景渐变会直接出色带，必须显式要 8/8/8 + 16 位深度
        setEGLConfigChooser(8, 8, 8, 0, 16, 0)
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
        isFocusable = true
        // 帧泵挂在渲染器里：GL 线程每帧渲染前先推进一切（D9）
        renderer.externalFrame = ::advanceFrame
        // 落地音：皮屑落到堆上的那一帧打一记 25ms 的细碎音（refine-peel-feel 2.5）
        renderer.onSheetLanded = {
            audio.triggerEvent(SynthEvent.LAND)
            landEvents++
        }
        spin.onViewportChanged(resources.displayMetrics.widthPixels.toFloat())
    }

    // ------------------------------------------------------------ 生命周期

    override fun onResume() {
        super.onResume()
        lastFrameNanos = 0L
        gestureActive = false
        activePointerId = -1
        fingerVx = 0f
        // 音频初始化推迟到首帧之后，避免 AudioTrack 创建拖慢「打开即玩」
        postDelayed(startAudioTask, 32L)
        queueEvent {
            audioStarted = true
            lastSeenTexels = renderer.engine.peeledCellCount
        }
    }

    override fun onPause() {
        gestureActive = false
        activePointerId = -1
        fingerVx = 0f
        removeCallbacks(startAudioTask)
        audio.setIntensity(false, 0f)
        audio.stop()
        audioStarted = false
        queueEvent { audio.setIntensity(false, 0f) }
        super.onPause()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0) spin.onViewportChanged(w.toFloat())
    }

    // ---------------------------------------------------------------- 输入

    /**
     * UI 线程：只记坐标 + 投递。**不碰引擎**（D9）。
     *
     * 多指一律忽略（第二条手指不产生第二条削痕）；`ACTION_CANCEL` 等同抬手。
     */
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val index = event.actionIndex
                activePointerId = event.getPointerId(index)
                lastTouchX = event.getX(index)
                lastTouchY = event.getY(index)
                lastTouchMs = SystemClock.uptimeMillis()
                fingerVx = 0f
                gestureHitsCarrot = false
                gestureActive = phase == PHASE_PEELING
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (activePointerId < 0) return true
                val index = event.findPointerIndex(activePointerId)
                if (index < 0) return true
                val x = event.getX(index)
                val y = event.getY(index)
                val now = SystemClock.uptimeMillis()
                val dx = x - lastTouchX
                val dy = y - lastTouchY
                if (dx == 0f && dy == 0f) return true
                // 只用横向速度做「跟随转动」（D7：纵向不产生转动）
                val dtMs = (now - lastTouchMs).coerceAtLeast(1L)
                val dtSec = dtMs / 1000f
                fingerVx = (dx / dtSec).coerceIn(-8000f, 8000f)
                lastTouchX = x
                lastTouchY = y
                lastTouchMs = now

                // 本段速度（px/ms）：断皮与日志都读它（refine-peel-feel 2.3 / 3.5）
                val speedPxPerMs = sqrt(dx * dx + dy * dy) / dtMs

                val fromX = x - dx
                val fromY = y - dy
                pendingSegments.incrementAndGet()
                queueEvent { applySegmentOnGlThread(fromX, fromY, x, y, speedPxPerMs) }
                return true
            }

            // 多指一律忽略：第二根手指压上来不产生第二条削痕
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> return true

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activePointerId = -1
                gestureActive = false
                fingerVx = 0f
                gestureHitsCarrot = false
                return true
            }
        }
        return true
    }

    /**
     * GL 线程：真正落章 + 决定是否震 / 断皮音 / 出皮屑。
     *
     * 返回值 [StrokeResult] 的四个字段**同源**（同一次落笔的 `gained` / `tear` / `h` / `pieces`），
     * 断皮判定发生在 `gained` 算完之后，因此断皮不影响削除量（design D5）。
     */
    private fun applySegmentOnGlThread(
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        speedPxPerMs: Float,
    ) {
        pendingSegments.decrementAndGet()
        if (phase != PHASE_PEELING) return
        val result = renderer.submitStroke(fromX, fromY, toX, toY, speedPxPerMs)
        lastGained = result.gained
        gainedSum += result.gained
        lastTear = result.tear
        lastPieces = result.pieces
        if (result.tear) {
            audio.triggerEvent(SynthEvent.TEAR)
            tearEvents++
        }
        if (result.gained > 0) {
            // 命中本体：跟随转动的输入才生效（轮廓外拖动时「胡萝卜不转」）
            gestureHitsCarrot = true
            // 档位由同一个 (h, tear) 决定（与削除、音色同源），`continuous` 就是「手指还在屏幕上」
            val tier = PeelFeel.tier(result.hardness, result.tear)
            lastTier = tier
            if (haptics.tryVibrate(SystemClock.uptimeMillis(), tier, continuous = gestureActive)) {
                hapticFires++
            }
        }
    }

    // -------------------------------------------------------------- 帧泵

    /**
     * GL 线程每帧一次（由 [CarrotRenderer3D.externalFrame] 调用，渲染之前）。
     *
     * 顺序按 D9：`dt → engine.tick → spin.advance → 转场 → 皮屑 → 音频强度`，
     * 最后把姿态与主光倍数写回渲染器。
     */
    private fun advanceFrame(dtSec: Float) {
        val dtMs = min(dtSec * 1000f, MAX_FRAME_MS)
        val nowMs = SystemClock.uptimeMillis()

        if (!audioStarted) {
            audioStarted = true
            lastSeenTexels = renderer.engine.peeledCellCount
        }
        visibleWorldHeight = renderer.visibleWorldHeight.takeIf { it > 0f } ?: visibleWorldHeight

        // 1) 引擎的心跳（停滞换根已删除，它现在只做「覆盖率达标就锁存」）
        renderer.engine.tick(nowMs)

        // 2) 自转与跟随转动（只在命中本体、且处于可削阶段的拖动才跟随）
        if (gestureActive && gestureHitsCarrot && phase == PHASE_PEELING) {
            spin.onFingerMove(fingerVx)
        } else {
            spin.onFingerUp()
        }
        spin.advance(dtSec)

        // 3) 转场状态机
        advancePhase(dtMs, nowMs)

        // 4) 音频强度（只看「本帧新增了多少已削 texel」）
        updateSound(dtSec, nowMs)

        // 5) 姿态与主光（转场视觉全部折进 pose，渲染器只有一份矩阵）
        computePose(dtMs)

        // 6) 进度回调（只在整数百分比变化时投递到主线程）
        publishProgress()

        // 7) 500ms 一条观测日志：覆盖率 / 阶段 / 换根原因 / 速度
        logIfDue(nowMs)
    }

    /**
     * 手动换根（HUD 的「换一根」按钮）。
     *
     * 只置标志位，转场由 [advancePhase] 在 GL 线程发起 —— 与削满自动换根是同一条路径
     * （`PEELING → FINISHED → LEAVING → ENTERING`），不另写一套。
     * 非 `PEELING` 阶段（正在转场）忽略点击，避免排队成「连换两根」。
     */
    fun requestAdvance() {
        if (phase != PHASE_PEELING) return
        advanceRequested = true
    }

    /**
     * 把当前覆盖率折算成整数百分比，**变化时才**投到主线程。
     *
     * 口径与完成判定同源：一律走 [PeelHud.progressPercent]（`coverage / COVERAGE_COMPLETE`），
     * 因此「显示 100%」与「引擎判定完成」是同一帧的事实，不是两套刻度。
     *
     * 120Hz 下每帧都投会白占主线程队列；覆盖率一帧最多涨 0.x%，按整数变化过滤后
     * 一根最多 101 次回调。
     */
    private fun publishProgress() {
        val percent = PeelHud.progressPercent(
            renderer.engine.coverage,
            renderer.engine.mask.worstSectorCoverage(),
        )
        if (percent == lastProgressPercent) return
        lastProgressPercent = percent
        val listener = onProgressChanged ?: return
        post { listener(percent) }
    }

    private fun advancePhase(dtMs: Float, nowMs: Long) {
        when (phase) {
            PHASE_PEELING -> {
                // 手动换根（HUD 按钮）与自动换根（覆盖率到 100%）在这里合流：谁先来都进同一条转场。
                // 除此之外没有第三个触发源——停手不换根（fix-auto-advance-trigger 1.1）。
                val requested = advanceRequested
                advanceRequested = false
                val completed = renderer.engine.consumeCompletionEvent()
                if (requested || completed) {
                    phase = PHASE_FINISHED
                    phaseElapsedMs = 0f
                    gestureActive = false
                    activePointerId = -1
                    spin.onFingerUp()
                    // 换根原因只在 820ms 的转场里存在，立即打一条（避免被 500ms 节流漏掉）
                    Log.d(TAG, "advance=" + if (requested) "manual" else "auto")
                    logState(nowMs)
                    // 达标那一刻的掩码值分布：诊断「覆盖率说的已削」与「画面上看着已削」是否同一批 texel
                    logMaskHistogram()
                }
            }

            PHASE_FINISHED -> {
                phaseElapsedMs += dtMs
                if (phaseElapsedMs >= PeelTuning.FINISHED_DURATION_MS) {
                    phase = PHASE_LEAVING
                    phaseElapsedMs = 0f
                }
            }

            PHASE_LEAVING -> {
                phaseElapsedMs += dtMs
                if (phaseElapsedMs >= PeelTuning.LEAVING_DURATION_MS) startEntering()
            }

            PHASE_ENTERING -> {
                phaseElapsedMs += dtMs
                if (phaseElapsedMs >= PeelTuning.ENTERING_DURATION_MS) {
                    phase = PHASE_PEELING
                    phaseElapsedMs = 0f
                }
            }
        }
    }

    /**
     * 换上新的一根（D10）：掩码清零、皮堆清空、皮屑随机相位重抽、自转归零、音频静音。
     *
     * **只在 GL 线程发生**，因此不存在「渲染到一半状态被换掉」。
     */
    private fun startEntering() {
        phase = PHASE_ENTERING
        phaseElapsedMs = 0f
        renderer.sheets.clearAll()
        carrotSeed = carrotSeed * SEED_STEP + SEED_OFFSET
        // 掩码清空 + 新 seed 的相位 + **同批**重算贴图采样偏移（1.2：相邻两根皮纹必须可区分）
        renderer.resetForSeed(carrotSeed)
        // 转场的三段在 500ms 采样日志里常常只撞到前两段，这里把 ENTERING 单独打一条（验收要看）
        Log.d(
            TAG,
            "phase=ENTERING seed=$carrotSeed uv=" +
                "%.3f,%.3f".format(renderer.uvOffset[0], renderer.uvOffset[1]),
        )
        renderer.sheets.reseed(carrotSeed)
        spin.reset()
        lastSeenTexels = 0
        smoothedRate = 0f
        speedNorm = 0f
        fingerVx = 0f
        gestureHitsCarrot = false
        gestureActive = false
        activePointerId = -1
        advanceRequested = false
        // -1 = 强制下一帧把 0% 投出去（换根后进度必须回到 0）
        lastProgressPercent = -1
        onRootChanged?.let { callback -> post { callback() } }
        audio.setIntensity(false, 0f)
        lastSoundMs = SystemClock.uptimeMillis()
    }

    private fun updateSound(dtSec: Float, nowMs: Long) {
        val texels = renderer.engine.peeledCellCount
        val delta = texels - lastSeenTexels
        lastSeenTexels = texels
        if (dtSec > 0f) {
            val instantRate = delta / dtSec
            val blend = (dtSec / RATE_SMOOTHING_SEC).coerceIn(0f, 1f)
            smoothedRate += (instantRate - smoothedRate) * blend
        }
        speedNorm = (smoothedRate / SOUND_REFERENCE_TEXELS_PER_SEC).coerceIn(0f, 1f)
        val peeling = gestureActive && phase == PHASE_PEELING && speedNorm > SOUND_ACTIVE_THRESHOLD
        if (peeling) lastSoundMs = nowMs
        // 抬手后 150ms 内一定静音（与 2D 版同一条判据，D10 的「无爆音」靠它）
        val withinSilenceWindow = nowMs - lastSoundMs < SOUND_SILENCE_MS.toLong()
        audio.setIntensity(peeling && withinSilenceWindow && !soundMuted, if (peeling) speedNorm else 0f)
        // 硬度层：与削除、震动读同一个 h（PeelEngine 在最近一次落笔里记下的那个均值）
        audio.setHardness(renderer.engine.lastStrokeHardness)
    }

    /**
     * 把转场折成 pose（D10）：
     * - `FINISHED`：上提 `0.06 × 全长` + 缩放 1→1.04→1 + 主光 ×1.06
     * - `LEAVING`：向右下加速抛出（`t²`）+ 缩到 0.90，**不做 alpha 淡出**
     * - `ENTERING`：新根从 `+1.2 × 全长` ease-out 落位
     */
    private fun computePose(dtMs: Float) {
        offsetX = 0f
        offsetY = 0f
        scale = 1f
        keyLightGain = 1f
        val length = CarrotGeometry.length
        when (phase) {
            PHASE_FINISHED -> {
                val t = (phaseElapsedMs / PeelTuning.FINISHED_DURATION_MS).coerceIn(0f, 1f)
                val bell = sin(t * PI.toFloat())
                offsetY = 0.06f * length * smooth(t)
                scale = 1f + 0.04f * bell
                keyLightGain = 1f + 0.06f * bell
            }

            PHASE_LEAVING -> {
                val t = (phaseElapsedMs / PeelTuning.LEAVING_DURATION_MS).coerceIn(0f, 1f)
                val eased = t * t
                // 屏宽/屏高按可见世界尺寸换算：`0.55·w`、`−0.65·h`（design D10）
                val worldWidth = visibleWorldHeight * width / height.coerceAtLeast(1)
                offsetX = 0.06f * length + 0.55f * worldWidth * eased
                offsetY = 0.06f * length - 0.65f * visibleWorldHeight * eased
                scale = 1f - 0.10f * eased
            }

            PHASE_ENTERING -> {
                val t = (phaseElapsedMs / PeelTuning.ENTERING_DURATION_MS).coerceIn(0f, 1f)
                val inverse = 1f - t
                val eased = 1f - inverse * inverse * inverse
                offsetY = (1f - eased) * 1.2f * length
            }
        }
        renderer.pose = CarrotPose(
            rotationDeg = spin.rotationDeg % 360f,
            offsetX = offsetX,
            offsetY = offsetY,
            scale = scale,
        )
        renderer.keyLightGain = keyLightGain
    }

    private fun smooth(t: Float): Float = t * t * (3f - 2f * t)

    // -------------------------------------------------------------- 日志

    private fun logIfDue(nowMs: Long) {
        if (lastLogMs != 0L && nowMs - lastLogMs < PeelTuning.DEBUG_LOG_INTERVAL_MS) return
        lastLogMs = nowMs
        logState(nowMs)
    }

    /**
     * 达标那一刻的掩码值分布（诊断用，每根只在换根瞬间打一次）。
     *
     * **为什么需要它**：覆盖率分子是「`value >= CELL_PEELED_THRESHOLD` 的 texel 数」，
     * 而画面把 texel 读作「明显露果肉」靠的是 `smoothstep(PEEL_EDGE_LO, PEEL_EDGE_HI, value)`
     * （0.34 → 0.50）。两者不是同一个门槛：落在 `[0.35, 0.50)` 的 texel 会被计数，
     * 但画面上只有 0.6%–100% 的果肉混合，多数看着仍是皮。把四个区间的 texel 数打出来，
     * 就能判断「统计虚高」是口径太松（数据落在 `[0.35,0.50)`）还是渲染没跟上（数据落在 `[0.5,1]`）。
     */
    private fun logMaskHistogram() {
        val mask = renderer.engine.mask
        val values = mask.value
        var bucket0 = 0
        var bucket1 = 0
        var bucket2 = 0
        var bucket3 = 0
        var atLeastThreshold = 0
        var row = PeelMask.CAP_BAND_ROW_FROM
        while (row <= PeelMask.CAP_BAND_ROW_TO) {
            val base = row * PeelMask.MASK_U
            var col = 0
            while (col < PeelMask.MASK_U) {
                val v = values[base + col]
                when {
                    v < 0.01f -> bucket0++
                    v < 0.34f -> bucket1++
                    v < 0.5f -> bucket2++
                    else -> bucket3++
                }
                if (v >= PeelTuning.CELL_PEELED_THRESHOLD) atLeastThreshold++
                col++
            }
            row++
        }
        Log.d(
            TAG,
            "maskhist band: [0,0.01)=$bucket0 [0.01,0.34)=$bucket1 [0.34,0.50)=$bucket2 " +
                "[0.50,1]=$bucket3 geThr(${PeelTuning.CELL_PEELED_THRESHOLD})=$atLeastThreshold " +
                "peeled=${renderer.engine.peeledCellCount} band=${PeelMask.BAND_TEXEL_COUNT} " +
                "coverage=%.4f".format(renderer.engine.coverage),
        )
    }

    /** 一行覆盖全部验收观测点：覆盖率、阶段、换根原因、音效强度、皮屑数。 */
    private fun logState(nowMs: Long) {
        Log.d(
            TAG,
            "coverage=" + "%.3f".format(renderer.engine.coverage) +
                " percent=" + lastProgressPercent +
                " phase=" + phase +
                " reason=" + renderer.engine.advanceReason +
                " uv=" + "%.3f,%.3f".format(renderer.uvOffset[0], renderer.uvOffset[1]) +
                " spin=" + "%.1f".format(spin.rotationDeg % 360f) +
                " speed=" + "%.2f".format(speedNorm) +
                " sound=" + (speedNorm > SOUND_ACTIVE_THRESHOLD) +
                // refine-peel-feel 1.6：本段硬度 / 本段新增已削 texel 数 / 命中补点数。
                // 三者与削除量、音色、震动同源（都是同一次 applyStroke 的读数）。
                " h=" + "%.2f".format(renderer.engine.lastStrokeHardness) +
                " gained=" + lastGained +
                " gainedSum=" + gainedSum +
                " tear=" + (if (lastTear) 1 else 0) +
                " pieces=" + lastPieces +
                " tearEv=" + tearEvents +
                " landEv=" + landEvents +
                " muted=" + audio.isMuted() +
                " tier=" + lastTier +
                " hapticMsWindow=" + haptics.windowUsedMs(nowMs) +
                " hit=" + renderer.engine.lastHitCount +
                " sheets=" + renderer.sheets.flyingCount + "/" + renderer.sheets.landedCount +
                " haptic=" + hapticFires +
                " gesture=" + gestureActive +
                " pending=" + pendingSegments.get() +
                " t=" + nowMs,
        )
        gainedSum = 0
    }

    // -------------------------------------------------------------- 诊断

    /** 当前阶段（诊断/日志用；0=削 1=完成 2=离场 3=落位）。 */
    val currentPhase: Int get() = phase

    /** 最近一次测得的音效强度（诊断用）。 */
    val currentSpeedNorm: Float get() = speedNorm
}
