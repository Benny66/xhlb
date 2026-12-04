package com.carrot.peeler.audio

import com.carrot.peeler.peel.PeelFeel
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * 一次性音效事件（design D6 的事件层）。
 *
 * - [TEAR]：皮被拉断（60ms 包络、1800Hz 带通）；
 * - [LAND]：皮屑落地（25ms 包络、700Hz 带通）。
 */
enum class SynthEvent {
    TEAR,
    LAND,
}

/**
 * 沙沙声样本合成器（D5 + refine-peel-feel D6 的三层）。
 *
 * 链路：
 * 1. **摩擦层**（既有）：xorshift 白噪声 → 二阶 biquad 带通 → attack/release 包络 +
 *    12Hz 幅度抖动；
 * 2. **硬度层**（本变更）：滤波中心频率 `f = 1200 + 2200·speedNorm − 500·h`、`Q = 0.9 + 0.45·h`、
 *    输出再乘 `1 + 0.12·h`——三者都经 [PeelFeel] 求值，**不在本文件里另写一套公式**
 *    （design D1 的「三通道同源」：音色与削除量必须由同一个 `h` 决定）；
 * 3. **事件层**（本变更）：[triggerEvent] 写入一次性包络（断裂 60ms / 落地 25ms）+ 独立带通，
 *    在 [nextSample] 里叠加。同一时刻只保留 1 个未播完的事件（新事件覆盖旧事件），
 *    避免连续断裂堆成一段长音；事件层**不受**摩擦层起音/释音影响（抬手后仍自然播完）。
 *
 * **纯 Kotlin：本文件禁止 import 任何 `android.*`**，以便在 plain JVM 单测中直接验证。
 * `hardness` 默认 0、事件层默认静默，因此 `h = 0` 时输出与改动前**逐位一致**。
 */
class SandSynth(seed: Long = DEFAULT_SEED) {

    companion object {
        const val SAMPLE_RATE = 44100

        /** 慢削时的带通中心频率。 */
        const val CENTER_FREQ_MIN_HZ = 1200f

        /** 快削时相对慢削的中心频率增量：`1200 + 2200 × speedNorm`。 */
        const val CENTER_FREQ_SPAN_HZ = 2200f

        /** 带通 Q。 */
        const val FILTER_Q = 0.9f

        /** 起音时长。 */
        const val ATTACK_MS = 6f

        /** 释音时长。 */
        const val RELEASE_MS = 55f

        /** 幅度抖动频率。 */
        const val JITTER_HZ = 12f

        /** 幅度抖动深度（0 表示无抖动）。 */
        const val JITTER_DEPTH = 0.45f

        /** 输出峰值，留出余量避免削波。 */
        const val PEAK = 0.85f

        /** 断裂事件的一次性包络时长（ms，design D6）。 */
        const val EVENT_TEAR_MS = 60f

        /** 落地事件的一次性包络时长（ms，design D6）。 */
        const val EVENT_LAND_MS = 25f

        /** 断裂事件带通的中心频率（Hz）：脆而短，和摩擦层拉得开。 */
        const val EVENT_TEAR_FREQ_HZ = 1800f

        /** 落地事件带通的中心频率（Hz）：闷一点的「啪」。 */
        const val EVENT_LAND_FREQ_HZ = 700f

        /** 断裂事件带通的 Q。 */
        const val EVENT_TEAR_Q = 1.1f

        /** 落地事件带通的 Q。 */
        const val EVENT_LAND_Q = 1.4f

        /** 事件层增益：要比摩擦层明显高（真机上手感判据是「一记」而不是「一抖」）。 */
        const val EVENT_TEAR_GAIN = 5.2f

        /** 落地事件层增益。 */
        const val EVENT_LAND_GAIN = 1.4f

        private const val DEFAULT_SEED = -7046029254386353131L
        private const val TWO_POW_24 = 16777216f
        private const val TWO_POW_23 = 8388608f
    }

    private var noiseState: Long = if (seed == 0L) DEFAULT_SEED else seed

    // biquad 状态与系数
    private var b0 = 0f
    private var b2 = 0f
    private var a1 = 0f
    private var a2 = 0f
    private var x1 = 0f
    private var x2 = 0f
    private var y1 = 0f
    private var y2 = 0f
    private var centerFreq = -1f

    private var envelope = 0f
    private var jitterPhase = 0f
    private var jitterGain = 1f

    private var targetActive = false
    private var speedNorm = 0f

    /** 当前硬度 `[0,1]`（三条通道共用的那个 `h`）。默认 0 = 改动前的行为。 */
    private var hardness = 0f

    /** 滤波 Q（随硬度变）；与 [centerFreq] 一起决定是否需要重算系数。 */
    private var filterQ = FILTER_Q

    /**
     * 硬度层的总增益 = `soundGain(h) × soundLoudnessNorm(v, h)`。
     *
     * 后一项补偿「Q 升高 → 带宽变窄 → 总输出变小」，否则 `h = 1` 会比 `h = 0` 安静 20%，
     * 与规格「硬度不主要靠音量表达」相悖。`h = 0` 时两项都是 1.0，样本逐位不变。
     */
    private var hardnessGain = 1f

    // ---- 事件层（独立的一套 biquad 状态，与摩擦层互不干扰） ----
    private var evB0 = 0f
    private var evB2 = 0f
    private var evA1 = 0f
    private var evA2 = 0f
    private var evX1 = 0f
    private var evX2 = 0f
    private var evY1 = 0f
    private var evY2 = 0f
    private var evFramesLeft = 0
    private var evFramesTotal = 0
    private var evGain = 0f

    private val attackStep = 1f / (ATTACK_MS * 0.001f * SAMPLE_RATE)
    private val releaseStep = 1f / (RELEASE_MS * 0.001f * SAMPLE_RATE)
    private val jitterStep = JITTER_HZ / SAMPLE_RATE

    init {
        updateFilter()
    }

    /**
     * 每帧调用一次：`active` 表示当前是否正在削，`speedNorm ∈ [0,1]` 表示削皮速度。
     */
    fun setTarget(active: Boolean, speedNorm: Float) {
        targetActive = active
        this.speedNorm = if (speedNorm.isNaN()) 0f else speedNorm.coerceIn(0f, 1f)
        updateFilter()
    }

    /**
     * 设置当前硬度（三条通道共用的 `h`）：参与 [updateFilter] 的中心频率与 Q，
     * 以及输出的 `× (1 + 0.12·h)`。
     *
     * 每帧由 [SandAudioPlayer] 按 `VOLUME_UPDATE_EVERY` 的节奏推一次，不在 `nextSample` 里算。
     */
    fun setHardness(value: Float) {
        val clamped = if (value.isNaN()) 0f else value.coerceIn(0f, 1f)
        if (clamped == hardness) return
        hardness = clamped
        updateFilter()
    }

    /** 当前硬度（诊断用）。 */
    fun hardness(): Float = hardness

    /** 是否已经完全静音（包络归零、目标为不发声、且没有未播完的事件）。 */
    fun isSilent(): Boolean = !targetActive && envelope <= 0f && evFramesLeft <= 0

    /**
     * 触发一次性事件（断裂 / 落地）。**新事件覆盖旧事件**（同一时刻只保留 1 个），
     * 因此连续断裂是「一记一记」，不会叠成一段长音。
     */
    fun triggerEvent(event: SynthEvent) {
        val (durationMs, freq, gain) = when (event) {
            SynthEvent.TEAR -> Triple(EVENT_TEAR_MS, EVENT_TEAR_FREQ_HZ, EVENT_TEAR_GAIN)
            SynthEvent.LAND -> Triple(EVENT_LAND_MS, EVENT_LAND_FREQ_HZ, EVENT_LAND_GAIN)
        }
        evFramesTotal = (SAMPLE_RATE * durationMs * 0.001f).toInt().coerceAtLeast(1)
        evFramesLeft = evFramesTotal
        evGain = gain
        updateEventFilter(freq, if (event == SynthEvent.TEAR) EVENT_TEAR_Q else EVENT_LAND_Q)
    }

    /** 事件层当前是否还在播（诊断 / 单测用）。 */
    fun eventActive(): Boolean = evFramesLeft > 0

    /** 当前包络值，便于单测观测释放过程。 */
    fun envelope(): Float = envelope

    /** 渲染 [frames] 个样本到 16-bit 单声道缓冲。 */
    fun render(out: ShortArray, frames: Int) {
        var i = 0
        while (i < frames) {
            val sample = nextSample()
            val scaled = (sample * Short.MAX_VALUE).toInt()
            out[i] = scaled.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            i++
        }
    }

    /** 渲染 [frames] 个样本到浮点缓冲（`[-1f, 1f]`），供单测分析。 */
    fun renderFloat(out: FloatArray, frames: Int) {
        var i = 0
        while (i < frames) {
            out[i] = nextSample()
            i++
        }
    }

    private fun nextSample(): Float {
        // 0. 事件层先取：它**不受**摩擦层起音/释音影响（抬手后仍自然播完 ≤120ms）
        val event = nextEventSample()

        // 1. 包络：起音 6ms 线性抬升，释音 55ms 线性衰减到精确 0
        if (targetActive) {
            if (envelope < 1f) {
                envelope += attackStep
                if (envelope > 1f) envelope = 1f
            }
        } else if (envelope > 0f) {
            envelope -= releaseStep
            if (envelope < 0f) envelope = 0f
        }

        // 摩擦层完全静音时只输出事件层（h=0 且无事件时仍是精确的 0f）
        if (envelope <= 0f) return clampSample(event)

        // 2. 12Hz 随机幅度抖动：每 1/12 秒换一个新的幅度系数
        jitterPhase += jitterStep
        if (jitterPhase >= 1f) {
            jitterPhase -= 1f
            jitterGain = 1f - JITTER_DEPTH * nextRandom01()
        }

        // 3. 白噪声 → 带通
        val noise = nextNoise()
        val filtered = b0 * noise + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1
        x1 = noise
        y2 = y1
        y1 = filtered

        // 4. 硬度层只改增益（音色由 updateFilter 改），与速度音量相乘
        val sample = filtered * envelope * jitterGain * PEAK * hardnessGain
        return clampSample(sample + event)
    }

    /**
     * 事件层的下一个样本：一次性包络 `t²`（`t` 从 1 线性落到 0）+ 独立带通白噪声。
     *
     * 独立 biquad 状态是必需的：与摩擦层共用状态会让事件的宽频冲击改变摩擦音的音色，
     * 而「h=0 时输出逐位一致」的判据正是靠「事件层不碰摩擦层的状态」成立的。
     */
    private fun nextEventSample(): Float {
        if (evFramesLeft <= 0) return 0f
        val t = evFramesLeft.toFloat() / evFramesTotal.toFloat()
        val env = t * t
        val noise = nextNoise()
        val filtered = evB0 * noise + evB2 * evX2 - evA1 * evY1 - evA2 * evY2
        evX2 = evX1
        evX1 = noise
        evY2 = evY1
        evY1 = filtered
        evFramesLeft--
        return filtered * env * evGain
    }

    private fun clampSample(value: Float): Float {
        if (value > 1f) return 1f
        if (value < -1f) return -1f
        return value
    }

    /**
     * 中心频率：随速度升高（更亮）、随硬度降低（更闷）；Q 随硬度升高（裙边更厚）。
     *
     * 两个目标值都从 [PeelFeel] 取，本文件不再持有 1200 / 2200 / 0.9 / 500 这些数字
     * （design D1：三通道同源，音色与削除量必须由同一个 `h` 与同一份公式决定）。
     */
    private fun updateFilter() {
        val freq = PeelFeel.soundCenterHz(speedNorm, hardness)
            .coerceIn(200f, SAMPLE_RATE * 0.45f)
        val q = PeelFeel.soundQ(hardness)
        val gain = PeelFeel.soundGain(hardness) * PeelFeel.soundLoudnessNorm(speedNorm, hardness)
        if (centerFreq > 0f && abs(freq - centerFreq) < 1f && abs(q - filterQ) < 1e-4f) {
            hardnessGain = gain
            return
        }
        centerFreq = freq
        filterQ = q
        hardnessGain = gain

        val w0 = 2.0 * PI * freq / SAMPLE_RATE
        val sinW0 = sin(w0).toFloat()
        val cosW0 = cos(w0).toFloat()
        val alpha = sinW0 / (2f * q)
        val a0 = 1f + alpha

        b0 = alpha / a0
        b2 = -alpha / a0
        a1 = -2f * cosW0 / a0
        a2 = (1f - alpha) / a0
    }

    /** 事件层的独立带通系数（与摩擦层的 [updateFilter] 同一套公式，状态互不相干）。 */
    private fun updateEventFilter(freq: Float, q: Float) {
        val clamped = freq.coerceIn(100f, SAMPLE_RATE * 0.45f)
        val w0 = 2.0 * PI * clamped / SAMPLE_RATE
        val sinW0 = sin(w0).toFloat()
        val cosW0 = cos(w0).toFloat()
        val alpha = sinW0 / (2f * q)
        val a0 = 1f + alpha
        evB0 = alpha / a0
        evB2 = -alpha / a0
        evA1 = -2f * cosW0 / a0
        evA2 = (1f - alpha) / a0
    }

    /** 白噪声，落在 `[-1f, 1f)`。 */
    private fun nextNoise(): Float {
        noiseState = nextState(noiseState)
        return (noiseState ushr 40).toFloat() / TWO_POW_23 - 1f
    }

    private fun nextRandom01(): Float {
        noiseState = nextState(noiseState)
        return (noiseState ushr 40).toFloat() / TWO_POW_24
    }

    private fun nextState(state: Long): Long {
        var x = state
        x = x xor (x shl 13)
        x = x xor (x ushr 7)
        x = x xor (x shl 17)
        return if (x == 0L) DEFAULT_SEED else x
    }
}
