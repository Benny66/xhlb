package com.carrot.peeler.peel

import com.carrot.peeler.audio.SandSynth
import kotlin.math.sqrt

/**
 * 手感三档（design D7 的震动档位，也是音效 / 震动的唯一分档依据）。
 *
 * - [SMOOTH]：普通削动（`h < NODULE_HARD_THRESHOLD`，未断裂）；
 * - [TEAR]：本段断皮（优先级最高）；
 * - [NODULE]：压在结节上（`h ≥ NODULE_HARD_THRESHOLD`）。
 */
enum class FeelTier {
    SMOOTH,
    TEAR,
    NODULE,
}

/**
 * **手感信号的唯一翻译层**（design D1）：把 `(h, v)` 翻成三条通道的参数。
 *
 * | 通道 | 入口 | 本批是否消费 |
 * |---|---|---|
 * | 削除效率 | [peelGain] | **是**（`PeelMask.stamp` 逐 texel × `PeelEngine` 的落笔） |
 * | 音色 | [soundCenterHz] / [soundQ] / [soundGain] | 否（批 2 的 `SandSynth`） |
 * | 震动档位 | [tier] | 否（批 3 的 `Haptics`） |
 * | 断皮阈值 | [tearSpeedPxPerMs] | 否（批 2 的 `TearModel`） |
 *
 * **为什么必须集中在这里**：现状是三条通道各算各的（音效读速度、震动读 texel 增量、削除
 * 不知道硬度），必然出现「音色变了削除没变」的分叉；且 `gained` 是滞后量（一帧后才看得见），
 * 无法与当次触摸段对齐（design D1 的否决理由）。集中到纯函数之后，「同源」可以被单测断言。
 *
 * **阻力 MUST NOT 表现为掉帧 / 插帧等待 / 丢补点**（spec「阻力不靠掉帧」）：它唯一的物理表达
 * 就是 [peelGain] —— 相同滑动距离内累加的削除量减少。
 *
 * 纯 Kotlin：本文件禁止 import 任何 `android.*`。唯一的外部 import 是
 * `audio/SandSynth` 的三个 `const val`（编译期内联，零运行时依赖）——它们是 1200 / 2200 / 0.9
 * 三个基础音色的**定义处**，引常量而不是抄数字，避免「两处音色基线」这种分叉。
 */
object PeelFeel {

    /** 削除效率乘子：`1 − RESISTANCE_PEEL_DROP · h`（`h = 0 → 1.0`、`h = 1 → 0.70`）。 */
    fun peelGain(hardness: Float): Float =
        1f - PeelTuning.RESISTANCE_PEEL_DROP * hardness.coerceIn(0f, 1f)

    /**
     * 摩擦音的中心频率：`1200 + 2200·speedNorm − 500·h`（design D6 的硬度层）。
     *
     * @param speedNorm 该触摸段的速度归一化值 `[0, 1]`（`SandSynth` 已有一层 px/ms → [0,1] 的映射）
     * @param hardness 命中点硬度 `[0, 1]`
     */
    fun soundCenterHz(speedNorm: Float, hardness: Float): Float =
        SandSynth.CENTER_FREQ_MIN_HZ +
            SandSynth.CENTER_FREQ_SPAN_HZ * speedNorm.coerceIn(0f, 1f) -
            PeelTuning.SOUND_HARDNESS_FREQ_DROP_HZ * hardness.coerceIn(0f, 1f)

    /** 摩擦音的带通 Q：`0.9 + 0.45·h`（硬处低频裙边变厚）。 */
    fun soundQ(hardness: Float): Float =
        SandSynth.FILTER_Q + PeelTuning.SOUND_HARDNESS_Q_GAIN * hardness.coerceIn(0f, 1f)

    /** 摩擦音的总音量系数：`1 + 0.12·h`——只做微调，硬度主要靠音色表达（design D6）。 */
    fun soundGain(hardness: Float): Float =
        1f + PeelTuning.SOUND_HARDNESS_GAIN * hardness.coerceIn(0f, 1f)

    /**
     * **带宽补偿**（1.0 或更大）：硬度把带通 Q 抬高、中心频率压低，同一份白噪声通过更窄的带通
     * 之后总输出会掉约 20%——那等于「硬度顺带把音量压小了」，与规格「硬度不主要靠音量表达」
     * 相悖，也让 `h = 1` 的 RMS 只有 `h = 0` 的 0.80×。
     *
     * 补偿量取带宽比的平方根倒数：`1 / sqrt((f/f₀) / (Q/Q₀))`——白噪声经带通后的输出功率
     * 正比于带宽，因此开方就是「把总响度拉回去」的量。
     *
     * `h = 0` 时**恒为 1.0f**（提前返回，不做浮点除法），因此既有音色逐位不变。
     */
    fun soundLoudnessNorm(speedNorm: Float, hardness: Float): Float {
        val h = hardness.coerceIn(0f, 1f)
        if (h <= 0f) return 1f
        val bandwidthRatio = (soundCenterHz(speedNorm, h) / soundCenterHz(speedNorm, 0f)) /
            (soundQ(h) / soundQ(0f))
        if (!(bandwidthRatio > 0f) || !bandwidthRatio.isFinite()) return 1f
        return 1f / sqrt(bandwidthRatio)
    }

    /**
     * 断皮速度阈值（px/ms）：`TEAR_SPEED_SOFT − (SOFT − HARD)·h`，软处 2.6、硬处 1.3。
     *
     * 阈值随硬度**递减**：同样的甩动在结节上更容易把皮拉断（design D5 / spec「硬处更容易断」）。
     */
    fun tearSpeedPxPerMs(hardness: Float): Float {
        val h = hardness.coerceIn(0f, 1f)
        return PeelTuning.TEAR_SPEED_SOFT_PX_PER_MS -
            (PeelTuning.TEAR_SPEED_SOFT_PX_PER_MS - PeelTuning.TEAR_SPEED_HARD_PX_PER_MS) * h
    }

    /**
     * 震动 / 音效的档位：`tear` 优先，其次 `h ≥ NODULE_HARD_THRESHOLD` → [FeelTier.NODULE]。
     *
     * 分档只在**本次落笔的命中点**取一次值（不逐帧比较），因此不会在 `h ≈ 0.55` 附近抖动
     * （design 风险表的缓解措施）。
     */
    fun tier(hardness: Float, tear: Boolean): FeelTier = when {
        tear -> FeelTier.TEAR
        hardness >= PeelTuning.NODULE_HARD_THRESHOLD -> FeelTier.NODULE
        else -> FeelTier.SMOOTH
    }

    /**
     * 命中点 → **纹理 uv**：`[u, vTex]`。**全项目唯一**的 body-v → 纹理-v 换算入口。
     *
     * `SurfaceHit` 带的是本体参数 `(u, v)`，掩码 / 结节场 / 贴图三者用的都是纹理 uv
     * （`vTex = CAP_UV_SPAN + v·(1 − 2·CAP_UV_SPAN)`）。这条换算只允许存在于此处：
     * 多一处就多一个「结节与削痕错位半个环」的机会（design D2 的同源要求）。
     */
    fun uvOfHit(hit: CarrotCamera.SurfaceHit): FloatArray =
        CarrotGeometry.uvAt(hit.v, hit.u * 360f)

    /** 命中点的表面硬度（= 三条通道共用的那个 `h`）。 */
    fun hardnessAtHit(hit: CarrotCamera.SurfaceHit): Float {
        val uv = uvOfHit(hit)
        return NoduleField.hardnessAt(uv[0], uv[1])
    }
}
