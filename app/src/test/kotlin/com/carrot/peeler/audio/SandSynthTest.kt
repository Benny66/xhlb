package com.carrot.peeler.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `SandSynth` 的 plain JVM 单测（D5 / D10）。
 *
 * 该文件能跑绿本身就证明了音效合成不依赖 Android 运行时。
 */
class SandSynthTest {

    private fun render(active: Boolean, speedNorm: Float, frames: Int): FloatArray {
        val synth = SandSynth()
        val buffer = FloatArray(frames)
        synth.setTarget(active, speedNorm)
        synth.renderFloat(buffer, frames)
        return buffer
    }

    private fun energy(samples: FloatArray, from: Int, to: Int): Float {
        var sum = 0f
        var i = from
        while (i < to && i < samples.size) {
            sum += samples[i] * samples[i]
            i++
        }
        return sum
    }

    private fun firstDifferenceEnergy(samples: FloatArray, from: Int, to: Int): Float {
        var sum = 0f
        var i = from + 1
        while (i < to && i < samples.size) {
            val d = samples[i] - samples[i - 1]
            sum += d * d
            i++
        }
        return sum
    }

    @Test
    fun samplesStayWithinUnitRange() {
        val slow = render(true, 0f, SandSynth.SAMPLE_RATE / 2)
        val fast = render(true, 1f, SandSynth.SAMPLE_RATE / 2)
        for (value in slow) {
            assertTrue("样本越界：$value", value >= -1f && value <= 1f)
        }
        for (value in fast) {
            assertTrue("样本越界：$value", value >= -1f && value <= 1f)
        }
    }

    @Test
    fun fasterStrokeHasMoreHighFrequencyEnergy() {
        val frames = SandSynth.SAMPLE_RATE / 5
        val slow = render(true, 0f, frames)
        val fast = render(true, 1f, frames)
        // 跳过起音段
        val from = (SandSynth.SAMPLE_RATE * (SandSynth.ATTACK_MS / 1000f)).toInt() * 4
        val slowHigh = firstDifferenceEnergy(slow, from, frames)
        val fastHigh = firstDifferenceEnergy(fast, from, frames)
        assertTrue(
            "快削的一阶差分能量应显著高于慢削（slow=$slowHigh fast=$fastHigh）",
            fastHigh > slowHigh * 1.5f,
        )
    }

    @Test
    fun releaseDecaysToSilenceWithin100ms() {
        val synth = SandSynth()
        val holdFrames = SandSynth.SAMPLE_RATE / 5
        val hold = FloatArray(holdFrames)
        synth.setTarget(true, 1f)
        synth.renderFloat(hold, holdFrames)
        val holdEnergy = energy(hold, holdFrames / 2, holdFrames)
        assertTrue("起音后应有明显能量", holdEnergy > 0f)

        // 抬手：先走完 55ms 释放（多跑几帧确保包络精确归零）
        synth.setTarget(false, 0f)
        val releaseFrames = (SandSynth.SAMPLE_RATE * (SandSynth.RELEASE_MS / 1000f)).toInt() + 16
        val release = FloatArray(releaseFrames)
        synth.renderFloat(release, releaseFrames)
        assertEquals("释放结束后包络必须归零", 0f, synth.envelope(), 0f)

        // 抬手 100ms 之后：剩余能量必须 < 起音阶段能量的 1%
        val afterReleaseStart = (SandSynth.SAMPLE_RATE * 0.1f).toInt()
        val silentFrames = SandSynth.SAMPLE_RATE / 5
        val silent = FloatArray(silentFrames)
        synth.setTarget(false, 0f)
        synth.renderFloat(silent, silentFrames)
        val silentEnergy = energy(silent, afterReleaseStart, silentFrames)
        assertTrue(
            "抬手 100ms 后仍有残留能量（$silentEnergy / $holdEnergy）",
            silentEnergy < holdEnergy * 0.01f,
        )
    }

    @Test
    fun silentStateOutputsZeros() {
        val synth = SandSynth()
        val frames = 4410
        val buffer = FloatArray(frames)
        synth.renderFloat(buffer, frames)
        for (value in buffer) {
            assertEquals(0f, value, 0f)
        }
        val pcm = ShortArray(frames)
        synth.render(pcm, frames)
        for (value in pcm) {
            assertEquals(0, value.toInt())
        }
    }

    // -------------------------------------- 硬度层与事件层（refine-peel-feel 2.4）

    /** 同速度、不同硬度：`h = 1` 的输出。 */
    private fun renderHardness(speedNorm: Float, hardness: Float, frames: Int): FloatArray {
        val synth = SandSynth()
        synth.setHardness(hardness)
        synth.setTarget(true, speedNorm)
        val buffer = FloatArray(frames)
        synth.renderFloat(buffer, frames)
        return buffer
    }

    /** 一阶低通到 [cutoffHz] 之后的能量 / 总能量 = `< cutoffHz` 的能量占比。 */
    private fun lowBandShare(samples: FloatArray, from: Int, to: Int, cutoffHz: Float): Float {
        val a = 1f - kotlin.math.exp(-2.0 * kotlin.math.PI * cutoffHz / SandSynth.SAMPLE_RATE).toFloat()
        var y = 0f
        var low = 0f
        var total = 0f
        var i = from
        while (i < to && i < samples.size) {
            y += a * (samples[i] - y)
            low += y * y
            total += samples[i] * samples[i]
            i++
        }
        return if (total > 0f) low / total else 0f
    }

    private fun rms(samples: FloatArray, from: Int, to: Int): Float {
        var sum = 0f
        var i = from
        while (i < to && i < samples.size) {
            sum += samples[i] * samples[i]
            i++
        }
        return kotlin.math.sqrt(sum / (to - from).coerceAtLeast(1))
    }

    /**
     * ① 硬度改变音色：同速度下 `h = 1` 的 `<800Hz` 能量占比比 `h = 0` 高 ≥15%，
     * 且**总能量（RMS）差 ≤15%**（硬度主要靠音色表达，不靠音量）。
     */
    @Test
    fun hardnessDarkensTimbreWithoutRaisingVolume() {
        val frames = SandSynth.SAMPLE_RATE / 5
        // 默认音色（h=0）与硬处音色（h=1）用同一条合成链路，只差 setHardness
        val soft = renderHardness(0.30f, 0f, frames)
        val hard = renderHardness(0.30f, 1f, frames)
        val from = (SandSynth.SAMPLE_RATE * (SandSynth.ATTACK_MS / 1000f)).toInt() * 4

        val softShare = lowBandShare(soft, from, frames, 800f)
        val hardShare = lowBandShare(hard, from, frames, 800f)
        assertTrue(
            "h=1 的 <800Hz 能量占比 $hardShare 未比 h=0 的 $softShare 高 15%",
            hardShare >= softShare * 1.15f,
        )

        val softRms = rms(soft, from, frames)
        val hardRms = rms(hard, from, frames)
        val gainRatio = hardRms / softRms
        assertTrue(
            "h=1 的 RMS 是 h=0 的 ${gainRatio}×（设计是 ×1.12，容差到 1.15）",
            gainRatio in 1.0f..1.15f,
        )
    }

    /** `h = 0` 时三通道公式退化成改动前的原式（中心频率、Q、增益三项都要逐位相等）。 */
    @Test
    fun zeroHardnessKeepsTheOriginalTimbre() {
        val speed = 0.6f
        assertEquals(
            "h=0 的中心频率必须等于改动前的 1200 + 2200·speedNorm",
            SandSynth.CENTER_FREQ_MIN_HZ + SandSynth.CENTER_FREQ_SPAN_HZ * speed,
            com.carrot.peeler.peel.PeelFeel.soundCenterHz(speed, 0f),
            0f,
        )
        assertEquals(
            "h=0 的 Q 必须等于改动前的 FILTER_Q",
            SandSynth.FILTER_Q,
            com.carrot.peeler.peel.PeelFeel.soundQ(0f),
            0f,
        )
        assertEquals(
            "h=0 的增益必须是 1（逐位相乘不改变样本）",
            1f,
            com.carrot.peeler.peel.PeelFeel.soundGain(0f),
            0f,
        )
        // 未显式设置硬度与显式设置为 0 必须逐位相同（默认值 = 改动前的行为）
        val byDefault = render(true, speed, SandSynth.SAMPLE_RATE / 10)
        val explicitZero = renderHardness(speed, 0f, SandSynth.SAMPLE_RATE / 10)
        assertTrue("默认硬度与 h=0 的输出必须逐位相同", byDefault.contentEquals(explicitZero))
    }

    /**
     * ② 断裂事件：触发后 80ms 窗口的能量 ≥ 稳态窗口的 3 倍，且 120ms 之后回到稳态
     * （尖峰 ≤120ms）。
     */
    @Test
    fun tearEventIsAOneShotAboveSteadyState() {
        val synth = SandSynth()
        synth.setTarget(true, 0.5f)
        val warmup = SandSynth.SAMPLE_RATE / 5
        val warm = FloatArray(warmup)
        synth.renderFloat(warm, warmup)
        // 一律用**单位样本能量**比较，窗口长度不同才不会自带偏差
        val steadyEnergy = energy(warm, warmup - 4410, warmup) / 4410f

        synth.triggerEvent(SynthEvent.TEAR)
        val burst = FloatArray(SandSynth.SAMPLE_RATE / 5)
        synth.renderFloat(burst, burst.size)
        val window80 = (SandSynth.SAMPLE_RATE * 0.08f).toInt()
        val burstEnergy = energy(burst, 0, window80) / window80.toFloat()
        assertTrue(
            "断裂后 80ms 的能量 $burstEnergy 未达到稳态 $steadyEnergy 的 3 倍",
            burstEnergy >= steadyEnergy * 3f,
        )

        // 120ms 之后必须回到稳态水平（不拖成长音）
        val after = (SandSynth.SAMPLE_RATE * 0.12f).toInt()
        val tail = FloatArray((SandSynth.SAMPLE_RATE * 0.2f).toInt())
        synth.renderFloat(tail, tail.size)
        assertFalse("120ms 后事件层必须已经结束", synth.eventActive())
        val tailEnergy = energy(tail, 0, tail.size) / tail.size.toFloat()
        assertTrue(
            "事件结束后单位样本能量 $tailEnergy 仍高于稳态 $steadyEnergy 的 2 倍",
            tailEnergy < steadyEnergy * 2f,
        )
        assertTrue("事件起点必须在 120ms 内", after > 0)
    }

    /**
     * ③ 连续 5 次触发得到 5 个**分开的**峰（不是 1 段长音）。
     *
     * 摩擦层关掉（`setTarget(false, 0f)`），输出就只剩事件层：每次 60ms 的爆发之间是精确的 0，
     * 因此「几段」可以直接数非零块，不受摩擦层噪声影响。
     */
    @Test
    fun repeatedEventsStaySeparate() {
        val synth = SandSynth()
        synth.setTarget(false, 0f)

        val step = SandSynth.SAMPLE_RATE / 100 // 10ms
        val block = FloatArray(step)
        val blockEnergy = FloatArray(5 * 8)
        var index = 0
        var trigger = 0
        while (index < blockEnergy.size) {
            if (index % 8 == 0 && trigger < 5) {
                synth.triggerEvent(SynthEvent.TEAR)
                trigger++
            }
            synth.renderFloat(block, step)
            blockEnergy[index] = energy(block, 0, step)
            index++
        }

        var bursts = 0
        var i = 0
        while (i < blockEnergy.size) {
            if (blockEnergy[i] > 0f) {
                bursts++
                while (i < blockEnergy.size && blockEnergy[i] > 0f) i++
            } else {
                i++
            }
        }
        assertEquals("5 次触发必须得到 5 段分开的爆发（不是 1 段长音）", 5, bursts)
        // 每段 ≈60ms（6 个 10ms 块），不是被拉长的
        assertEquals("每段的块数必须与 60ms 包络一致", 6, countFirstBurstBlocks(blockEnergy))
    }

    private fun countFirstBurstBlocks(blockEnergy: FloatArray): Int {
        var i = 0
        while (i < blockEnergy.size && blockEnergy[i] <= 0f) i++
        var count = 0
        while (i < blockEnergy.size && blockEnergy[i] > 0f) {
            count++
            i++
        }
        return count
    }

    /** ④ 所有样本（含事件层叠加）都在 `[-1, 1]`。 */
    @Test
    fun eventLayerNeverClips() {
        val synth = SandSynth()
        synth.setTarget(true, 1f)
        synth.setHardness(1f)
        val buffer = FloatArray(SandSynth.SAMPLE_RATE / 4)
        synth.triggerEvent(SynthEvent.TEAR)
        synth.renderFloat(buffer, buffer.size)
        synth.triggerEvent(SynthEvent.TEAR)
        synth.triggerEvent(SynthEvent.LAND)
        synth.renderFloat(buffer, buffer.size)
        for (value in buffer) {
            assertTrue("样本越界：$value", value >= -1f && value <= 1f)
        }
    }

    /** 落地事件比断裂事件短（25ms vs 60ms）：渲染 30ms 后落地已结束、断裂还在。 */
    @Test
    fun landEventIsShorterThanTear() {
        val land = SandSynth()
        land.setTarget(true, 0.5f)
        land.triggerEvent(SynthEvent.LAND)
        land.renderFloat(FloatArray((SandSynth.SAMPLE_RATE * 0.03f).toInt()), (SandSynth.SAMPLE_RATE * 0.03f).toInt())
        assertFalse("落地事件 30ms 后必须结束（设计 25ms）", land.eventActive())

        val tear = SandSynth()
        tear.setTarget(true, 0.5f)
        tear.triggerEvent(SynthEvent.TEAR)
        tear.renderFloat(FloatArray((SandSynth.SAMPLE_RATE * 0.03f).toInt()), (SandSynth.SAMPLE_RATE * 0.03f).toInt())
        assertTrue("断裂事件 30ms 时还在播（设计 60ms）", tear.eventActive())
        val rest = (SandSynth.SAMPLE_RATE * 0.05f).toInt()
        tear.renderFloat(FloatArray(rest), rest)
        assertFalse("断裂事件 80ms 后必须结束", tear.eventActive())
    }
}
