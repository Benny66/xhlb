package com.carrot.peeler.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Process
import android.util.Log
import com.carrot.peeler.peel.PeelTuning
import java.util.concurrent.atomic.AtomicInteger

/**
 * 沙沙声播放侧（D5）：唯一允许引用 `android.media.*` 的音效文件。
 *
 * `MODE_STREAM` + `PERFORMANCE_MODE_LOW_LATENCY`，44100Hz / 16bit / mono，每次写 441 帧（10ms）。
 * 写线程按 `speedNorm` 更新音量（`0.25..0.9` × 系统媒体音量）与滤波中心频率。
 *
 * 抬手后由 [SandSynth] 的包络释放淡出，**禁止硬停**（防爆音）：即使静音也继续写零样本，
 * 停线程前再额外写若干帧静音缓冲。
 *
 * refine-peel-feel 2.5 的两条接线：
 * 1. [setMuted]（`@Volatile`）：静音时把**写完的样本替换成零**，`SandSynth` 的包络路径
 *    与 150ms 淡出**一字不改**（禁止硬停）；关静音后立刻有声。
 * 2. [triggerEvent]：GL 线程只能碰 `AtomicInteger` 计数，真正的 `synth.triggerEvent`
 *    由写线程消费（`AudioTrack` 只允许写线程碰）。
 */
class SandAudioPlayer(context: Context) {

    companion object {
        private const val TAG = "PEEL"
        private const val FRAMES_PER_WRITE = 441
        private const val FADE_OUT_WRITES = 8
        private const val VOLUME_UPDATE_EVERY = 4
        private const val CHANNEL_MASK = AudioFormat.CHANNEL_OUT_MONO
        private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
    }

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val synth = SandSynth()
    private val buffer = ShortArray(FRAMES_PER_WRITE)

    @Volatile
    private var active = false

    @Volatile
    private var speedNorm = 0f

    @Volatile
    private var running = false

    /** 全局静音（refine-peel-feel 2.5）。写线程读到它就把样本换成 0，包络路径不变。 */
    @Volatile
    private var muted = false

    /** 当前硬度（三条通道共用的 `h`），随 [VOLUME_UPDATE_EVERY] 的节奏推给 `SandSynth`。 */
    @Volatile
    private var hardness = 0f

    /** 待消费的事件计数：GL 线程只加不减，写线程减（无锁、无队列、不阻塞）。 */
    private val pendingTear = AtomicInteger(0)
    private val pendingLand = AtomicInteger(0)

    private var track: AudioTrack? = null
    private var writer: Thread? = null
    private var lastAppliedVolume = -1f
    private var silentWrites = 0

    /** 每帧调用：`active` 为是否正在削，`speedNorm ∈ [0,1]` 为削皮速度。 */
    fun setIntensity(active: Boolean, speedNorm: Float) {
        this.active = active
        this.speedNorm = if (speedNorm.isNaN()) 0f else speedNorm.coerceIn(0f, 1f)
    }

    /** 设置命中点硬度（`[0,1]`）。参与音色的中心频率 / Q 与增益，见 `SandSynth.setHardness`。 */
    fun setHardness(value: Float) {
        hardness = if (value.isNaN()) 0f else value.coerceIn(0f, 1f)
    }

    /**
     * 全局静音开关（`@Volatile`，UI / GL 线程都可以写）。
     *
     * 静音**不改包络路径**：合成器照常起音 / 释音，只是写出去的样本被换成 0，
     * 因此开合静音都不会有「咔」声（禁止硬停）。
     */
    fun setMuted(value: Boolean) {
        muted = value
    }

    /** 当前是否静音（诊断 / 日志用）。 */
    fun isMuted(): Boolean = muted

    /**
     * 触发一次性音效事件（断裂 / 落地）。**GL 线程可直接调用**：只做一次原子自增，
     * 真正的合成器调用发生在写线程。
     */
    fun triggerEvent(event: SynthEvent) {
        when (event) {
            SynthEvent.TEAR -> pendingTear.incrementAndGet()
            SynthEvent.LAND -> pendingLand.incrementAndGet()
        }
    }

    /** 启动写线程（幂等）。音频设备不可用时静默降级，不抛异常、不阻塞交互。 */
    fun start() {
        if (running) return
        val output = createTrack() ?: return
        track = output
        running = true
        synth.setTarget(false, 0f)
        try {
            output.play()
        } catch (t: Throwable) {
            Log.w(TAG, "AudioTrack play failed: ${t.message}")
            releaseTrack()
            return
        }
        writer = Thread({ writeLoop(output) }, "sand-audio").apply {
            isDaemon = true
            start()
        }
    }

    /** 收尾：先写若干帧静音做淡出，再停线程并释放，绝不硬停。 */
    fun stop() {
        if (!running) {
            releaseTrack()
            return
        }
        active = false
        speedNorm = 0f
        running = false
        val thread = writer
        writer = null
        try {
            thread?.join(400)
        } catch (ignored: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        releaseTrack()
    }

    private fun writeLoop(output: AudioTrack) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        } catch (ignored: Throwable) {
            // 部分 ROM 不允许提优先级，忽略
        }
        var writes = 0
        var fadeWrites = 0
        while (true) {
            if (!running) {
                // 淡出阶段：继续写静音样本，等包络归零后再退出
                synth.setTarget(false, 0f)
                fadeWrites++
                if (fadeWrites > FADE_OUT_WRITES) break
            } else {
                synth.setTarget(active, speedNorm)
                if (!active && synth.isSilent()) silentWrites++
            }

            drainEvents()
            synth.render(buffer, FRAMES_PER_WRITE)
            if (muted) {
                // 静音：只把样本换成 0，包络与滤波照常推进（禁止硬停）
                buffer.fill(0)
            }
            val written = try {
                output.write(buffer, 0, FRAMES_PER_WRITE)
            } catch (t: Throwable) {
                Log.w(TAG, "AudioTrack write failed: ${t.message}")
                break
            }
            if (written < 0) break

            writes++
            if (writes % VOLUME_UPDATE_EVERY == 0) {
                synth.setHardness(hardness)
                applyVolume(output)
            }
        }
    }

    /** 把待处理的事件计数交给合成器（写线程侧，一次一记）。 */
    private fun drainEvents() {
        // getAndSet(0) 而不是自减：自减在空闲时会把计数压成负数，之后要等它爬回正数
        if (pendingTear.getAndSet(0) > 0) synth.triggerEvent(SynthEvent.TEAR)
        if (pendingLand.getAndSet(0) > 0) synth.triggerEvent(SynthEvent.LAND)
    }

    /** 音量 = 削皮速度映射（0.25..0.9）× 系统媒体音量。 */
    private fun applyVolume(output: AudioTrack) {
        val ratio = currentMediaVolumeRatio()
        val target = (PeelTuning.SOUND_VOLUME_MIN +
            (PeelTuning.SOUND_VOLUME_MAX - PeelTuning.SOUND_VOLUME_MIN) * speedNorm) * ratio
        if (lastAppliedVolume >= 0f && kotlin.math.abs(target - lastAppliedVolume) < 0.01f) return
        lastAppliedVolume = target
        try {
            output.setVolume(target.coerceIn(0f, 1f))
        } catch (ignored: Throwable) {
            // 音量设置失败不影响出声
        }
    }

    private fun currentMediaVolumeRatio(): Float {
        val manager = audioManager ?: return 1f
        return try {
            val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (max <= 0) 1f else manager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
        } catch (ignored: Throwable) {
            1f
        }
    }

    private fun createTrack(): AudioTrack? {
        return try {
            val minBuffer = AudioTrack.getMinBufferSize(SandSynth.SAMPLE_RATE, CHANNEL_MASK, ENCODING)
            val bufferSize = maxOf(minBuffer, FRAMES_PER_WRITE * 4 * 2)
            val builder = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(ENCODING)
                        .setSampleRate(SandSynth.SAMPLE_RATE)
                        .setChannelMask(CHANNEL_MASK)
                        .build(),
                )
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            }
            builder.build()
        } catch (t: Throwable) {
            Log.w(TAG, "AudioTrack unavailable: ${t.message}")
            null
        }
    }

    private fun releaseTrack() {
        val current = track
        track = null
        lastAppliedVolume = -1f
        silentWrites = 0
        if (current == null) return
        try {
            current.pause()
            current.flush()
        } catch (ignored: Throwable) {
            // ignore
        }
        try {
            current.release()
        } catch (ignored: Throwable) {
            // ignore
        }
    }
}
