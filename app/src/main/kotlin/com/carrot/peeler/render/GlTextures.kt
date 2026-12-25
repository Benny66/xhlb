package com.carrot.peeler.render

import android.content.res.AssetManager
import android.graphics.BitmapFactory
import android.opengl.GLES30
import android.opengl.GLUtils
import android.util.Log
import com.carrot.peeler.peel.PeelMask
import java.nio.ByteBuffer

/**
 * 贴图上传（GLES 3.0）。
 *
 * 两张 1024×1024、**共用同一套 UV** 的图：表皮与果肉（D3.3），以及削皮掩码（组 6，
 * `GL_R8` + 脏矩形增量上传，D4.2/D5.1）。三者同一套 uv → 着色器里没有任何 repeat 换算。
 *
 * 三条不可省的采样设置：
 * - `WRAP_S = REPEAT`（u 绕一圈回到起点，接缝必须连续）、`WRAP_T = CLAMP_TO_EDGE`
 *   （v 从肩 0 走到末端 1，不许采样到对面的像素）；
 * - `LINEAR_MIPMAP_LINEAR` + `glGenerateMipmap`：圆柱侧壁是强掠射角；
 * - 有 `GL_EXT_texture_filter_anisotropic` 时开各向异性 cap 8，否则竖纤维会被 mipmap 抹平。
 */
object GlTextures {

    private const val TAG = "PEEL"

    private const val GL_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FE
    private const val GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FF

    /** 掩码整块上传复用的暂存块（打包成行主序连续字节，避免每帧 new）。 */
    private var blockBuffer = ByteArray(0)

    /** 掩码纹理创建以来收到过的最大单次上传字节数（日志与验收用）。 */
    var maxMaskUploadBytes: Int = 0
        private set

    /** 最近一次掩码上传的脏矩形 `[col0, row0, col1, row1]`（聚合日志用：验收要看「典型矩形」多大）。 */
    var lastMaskUploadRect: IntArray? = null
        private set

    /**
     * 上传一张 asset 里的 2D 贴图，返回纹理句柄。解码失败直接抛异常。
     *
     * @param wrapS 横向 wrap（表皮 / 果肉 / 法线 / 粗糙度 = `REPEAT`；缨叶图集 = `CLAMP_TO_EDGE`）
     * @param wrapT 纵向 wrap（始终 `CLAMP_TO_EDGE`）
     * @param unpremultiplied 缨叶（RGBA 图集）必须 true：默认解码会把 RGB 预乘 alpha，
     *   边缘像素在 alpha 裁切后变成发暗的黑边。
     */
    fun uploadFromAsset(
        assets: AssetManager,
        assetName: String,
        wrapS: Int = GLES30.GL_REPEAT,
        wrapT: Int = GLES30.GL_CLAMP_TO_EDGE,
        unpremultiplied: Boolean = false,
    ): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        val id = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)

        val options = BitmapFactory.Options().apply {
            inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
            inPremultiplied = !unpremultiplied
        }
        val bitmap = assets.open(assetName).use { BitmapFactory.decodeStream(it, null, options) }
            ?: error("无法解码 assets/$assetName")
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        val width = bitmap.width
        val height = bitmap.height
        bitmap.recycle()
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)

        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, wrapS)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, wrapT)
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR,
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR,
        )
        applyAnisotropyIfAvailable()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        Log.i(TAG, "texture ready: $assetName ${width}x$height id=$id")
        return id
    }

    /** 释放纹理（上下文重建时旧句柄已失效，这里只是不留悬挂 id）。 */
    fun release(vararg ids: Int) {
        val alive = ids.filter { it != 0 }.toIntArray()
        if (alive.isEmpty()) return
        GLES30.glDeleteTextures(alive.size, alive, 0)
    }

    // ---------------------------------------------------------------- 削皮掩码

    /**
     * 创建削皮掩码纹理：`GL_R8`、[width] × [height]、`WRAP_S = REPEAT`、
     * `WRAP_T = CLAMP_TO_EDGE`、`LINEAR`（**不生成 mipmap**）。
     *
     * 为什么 `GL_R8` 而不是 RGBA：掩码只有一个通道（`value: FloatArray`），
     * 8 位在 0..1 上是 1/255 = 0.0039 的量化，相对过渡带宽度（0.34→0.50 = 0.16）是 2.4%，
     * 肉眼不可见；显存从 786KB（float32 单通道）降到 196KB（512×384×1B）。
     *
     * 为什么不生成 mipmap：边界就是「削到哪儿」的唯一视觉真值，mip 会让远处削口的
     * 位置随视距漂移。`LINEAR` + 无 mip 在柱面上是各向异性取样，但掩码是低频的
     * （笔刷半径 28×44 texel），不取样到高频噪声。
     */
    fun createMaskTexture(width: Int, height: Int): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        val id = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)

        // 全 0 初始化：不给驱动留「未定义内容」，否则第一帧可能闪一片果肉
        val zeros = ByteArray(width * height)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, width, height, 0,
            GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, ByteBuffer.wrap(zeros),
        )
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)

        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT,
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE,
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR,
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR,
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        blockBuffer = ByteArray(width * height)
        maxMaskUploadBytes = 0
        lastMaskUploadRect = null
        Log.i(TAG, "peel mask texture ready: ${width}x$height id=$id format=GL_R8")
        return id
    }

    /**
     * 只上传 `mask.dirtyRect` 覆盖的那一块（float ×255 → `GL_R8`），返回本次上传的字节数。
     *
     * 三个必须照做的细节：
     * 1. **先打包成行主序连续字节，再一次 `glTexSubImage2D`**：脏矩形宽 `w` 与掩码行宽
     *    [PeelMask.MASK_U] 不是同一个量，直接把 `value` 的一段连续内存丢给 GL 会把相邻行的数据
     *    串进来（屏幕上表现为削痕错位）。上一版为此**逐行**调用（`h` 行 = `h` 次 GL 调用，跨接缝时
     *    一帧能到 360 次）；现在先在 [blockBuffer] 里压成 `w × h` 的连续块，一次调用传完 ——
     *    带宽一样、GL 调用数从 O(行数) 降到 1，也不再依赖 `GL_UNPACK_ROW_LENGTH`；
     * 2. **`glPixelStorei(GL_UNPACK_ALIGNMENT, 1)`**：`w` 通常不是 4 的倍数（57 就不是），
     *    默认对齐 4 会让 GL 每行多读/少读字节；
     * 3. **`consumeDirtyRect()` 取走即清空**：不清就会每帧重传同一块（白耗带宽，也会让
     *    「只在有拖动时上传」这条验收项失效）。因此**取走之后不允许再有「悄悄 return」的分支**——
     *    上一版在 `width <= 0` 时直接 return，脏区已被清空，那块 texel 就永远不同步了。这里改成
     *    反向矩形一律 `markAllDirty()` 兜成整张重传。
     */
    fun uploadMaskDirty(textureId: Int, mask: PeelMask): Int {
        if (textureId == 0) return 0
        val rect = mask.consumeDirtyRect() ?: return 0
        // 脏矩形由 `PeelMask.expandDirty` 用**折回后**的列 / 行号维护，正常必然 col0 ≤ col1、
        // row0 ≤ row1；这里只做越界钳制 + 一致性校验，校验失败时把整张标脏兜住。
        val col0 = rect[0].coerceIn(0, PeelMask.MASK_U - 1)
        val row0 = rect[1].coerceIn(0, PeelMask.MASK_V - 1)
        val col1 = rect[2].coerceIn(0, PeelMask.MASK_U - 1)
        val row1 = rect[3].coerceIn(0, PeelMask.MASK_V - 1)
        val width = col1 - col0 + 1
        val rows = row1 - row0 + 1
        if (width <= 0 || rows <= 0) {
            Log.w(
                TAG,
                "mask dirty rect 反向 [${rect[0]},${rect[1]},${rect[2]},${rect[3]}]，" +
                    "改为下一帧整张重传（脏区已经被取走，这里绝不能直接丢）",
            )
            mask.markAllDirty()
            return 0
        }

        val size = width * rows
        if (blockBuffer.size < size) blockBuffer = ByteArray(size)
        val block = blockBuffer
        val values = mask.value
        var r = row0
        var o = 0
        while (r <= row1) {
            val base = r * PeelMask.MASK_U + col0
            var i = 0
            while (i < width) {
                val v = values[base + i]
                block[o] = when {
                    v <= 0f -> 0
                    v >= 1f -> 255.toByte()
                    else -> (v * 255f + 0.5f).toInt().toByte()
                }
                i++
                o++
            }
            r++
        }

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexSubImage2D(
            GLES30.GL_TEXTURE_2D, 0, col0, row0, width, rows,
            GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, ByteBuffer.wrap(block, 0, size),
        )
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        lastMaskUploadRect = intArrayOf(col0, row0, col1, row1)
        if (size > maxMaskUploadBytes) maxMaskUploadBytes = size
        // 换根后 `PeelMask.clear()` 把脏矩形设成整张：这是一次**有意**的全量重传（约 196KB），
        // 目的是让 GPU 上不残留上一根的削痕。它不该按「拖动预算」告警，否则真机验收会看到
        // 一条听起来像 bug 的 W 日志。
        val fullMask = width == PeelMask.MASK_U && rows == PeelMask.MASK_V
        if (fullMask) {
            Log.i(TAG, "mask full upload ${size}B（换根 / 上下文重建后一次性重传整图）")
        } else if (size > RenderTuning.MASK_UPLOAD_BUDGET_BYTES) {
            Log.w(
                TAG,
                "mask upload ${size}B 超过预算 ${RenderTuning.MASK_UPLOAD_BUDGET_BYTES}B " +
                    "rect=[$col0,$row0,$col1,$row1]（u 接缝被同一次拖动跨过时脏矩形会合并成整行宽）",
            )
        }
        return size
    }

    private fun applyAnisotropyIfAvailable() {
        val extensions = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: return
        if (!extensions.contains("GL_EXT_texture_filter_anisotropic")) return
        val maxAniso = FloatArray(1)
        GLES30.glGetFloatv(GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT, maxAniso, 0)
        if (maxAniso[0] <= 0f) return
        GLES30.glTexParameterf(
            GLES30.GL_TEXTURE_2D,
            GL_TEXTURE_MAX_ANISOTROPY_EXT,
            minOf(maxAniso[0], RenderTuning.ANISOTROPY_CAP),
        )
    }
}
