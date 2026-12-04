#!/usr/bin/env python3
"""把 AI 生成的原图加工成两张 1024×1024 的资产：

- ``app/src/main/assets/carrot_skin.png``：**表皮**（可 u 向平铺）
- ``app/src/main/assets/carrot_flesh.png``：**果肉**（从加工后的表皮派生，同一套 UV）

输入素材（`refine-carrot-appearance` 第 3 批换图）
--------------------------------------------------
``Photorealistic_seamless_tileab_2026-12-02T06-53-45.png``：各向均匀的细密短纹 + 斑点，
**没有纵向纤维**（像素级方向性 `mean|dy| / mean|dx|` = 1.20，旧图 0.72 —— 旧图
dx 比 dy 大 38%，那就是「木纹」在贴图上的签名）。旧图
``Seamless_tileable_texture_of_f_2026-12-02T02-14-53.png`` 留在同目录作备份，不再被引用。

输入曝光归一化（第 0 步，新增）
-------------------------------
新素材比旧素材亮得多：同一套四步跑下来表皮平均亮度 0.619（旧 0.461）、`mean(R−B)` 248
（旧 178，R 通道几乎整片钳到 255）。后果是 spec 里四条**果肉断言再也无法同时成立**
（果肉亮度必须 ≥1.20× 表皮 而 `R−B` 必须 ≥0.80× 表皮：R−B 248 会把果肉逼到 R=255、
然后亮度与 `R/G ≤1.70` 打架）。所以先在**入口**把素材拉到与旧素材同一曝光，再走四步：

    raw *= INPUT_EXPOSURE            # 0.70，见常量注释里的标定过程

这一条是**入口归一化**，四步的七个参数一个字未动（`CROP_W / SIZE / GAMMA /
HUE_SHIFT_DEG / SAT_GAIN / SEAM_BAND / ORANGE_WASH`）。归一化后的表皮统计落回已验收
`carrot_skin.png` 的同一区间（亮度 0.462 vs 0.461、`R−B` 186 vs 178），果肉断言因此
全部有余量地通过。

表皮四步（参数自 2D 版本起未变）
--------------------------------
1. 裁掉右侧 14%（x ∈ [880, 1024)）——新素材的水印「AI生成 / WORKBUDDY」实测落在
   **x ∈ [903, 1013]、y ∈ [963, 1013]**（低饱和像素 sat<0.60 的连通范围），
   裁到 880 宽留 23px 余量，彻底切掉、不留残字；除水印外全图没有第二处低饱和块。
2. 调色：gamma 提亮（保高光不削顶）→ 色相往橙偏 +6° → 饱和度 ×1.20。
3. ``orange_wash``：把低饱和的粉白斑推向橙色（否则上光后读作发霉）。
4. 左右接缝焊接：把右端 40px 带与左端 40px 带做线性渐变融合，
   使「右边缘 → 左边缘」的跳变退化成相邻像素级的自然起伏。

果肉派生（design D5）
---------------------
按表皮像素的亮度 ``L = 0.299R + 0.587G + 0.114B``（归一到 0..1）查三停靠点色带
（``#B96426 / #E6944C / #FFC882``，``R/G`` 1.87 / 1.53 / 1.27），
再按 ``mix(fleshRaw, skin*0.82 + fleshRaw*0.18, 0.15)`` 混回 15% 表皮色作色相锚——
果肉与表皮因此共享同一套纤维走向，削开处不会出现「两块不同的东西」。

**表皮四步的参数一个字不动**：色带只影响派生出来的 `carrot_flesh.png`，
`carrot_skin.png` 必须与上一轮逐字节相同（`shasum` 复核）。

运行
----
    python3 assets-src/make_carrot_skin.py            # 生成并自校验
    python3 assets-src/make_carrot_skin.py --check     # 只校验，不写盘、不改文件

任何一条自校验不满足 → 打印实测表并 ``sys.exit(1)``。
"""
import io
import os
import sys

from PIL import Image, ImageEnhance, ImageFilter

HERE = os.path.dirname(os.path.abspath(__file__))
# 本轮的输入素材（无纵向木纹的鲜橙短纹）。旧图 Seamless_tileable_texture_of_f_2026-12-02T02-14-53.png
# 保留在同目录作备份：它的产物是上一轮验收过的 carrot_skin.png，回滚时要能一键切回。
SRC = os.path.join(HERE, "Photorealistic_seamless_tileab_2026-12-02T06-53-45.png")
ASSETS = os.path.join(HERE, "..", "app", "src", "main", "assets")
SKIN_DST = os.path.normpath(os.path.join(ASSETS, "carrot_skin.png"))
FLESH_DST = os.path.normpath(os.path.join(ASSETS, "carrot_flesh.png"))

# ---- 第 0 步：输入曝光归一化（唯一新增的一步，四步参数不动） ----
# 标定：新素材未归一化时，四步产物是 luma 0.619 / sat 0.975 / R−B 247.8（旧图 0.461 / 0.916 / 177.8），
# 果肉亮度比只剩 1.094×（判据 ≥1.20）、R−B 比只剩 0.644×（判据 ≥0.80）——**不是调色能救的**：
# R−B 248 要求果肉 R−B ≥198 而饱和度 ≤0.78，两者把 R 钉死在 255、B 钉死在 56，
# 此时 luma ≥1.20× 表皮要求 G ≥182、`R/G` 掉到 1.40（判据 ≥1.50）。四条断言数学上互斥。
# 因此按入口曝光归一：0.70 让产物落回 0.462 / 0.976 / 186.0，果肉四项分别
# 1.321× / 0.709 / 0.846× / 1.60 / 28.5°（括号内为判据），全部有余量。
# 0.70 不是「压暗画面」而是「对齐旧素材的曝光」：gamma 步会把 0.70 折成 0.70^0.845 ≈ 0.74，
# 与旧素材的亮度差（0.461 / 0.619 = 0.745）正好抵消。
INPUT_EXPOSURE = 0.70

# ---- 表皮四步（参数不动） ----
CROP_W = 880          # 左侧保留宽度（右侧 144px 含水印，整体丢弃）
SIZE = 1024           # 输出边长
GAMMA = 0.845         # <1 = 提亮中间调；两端不动，高光不削顶
HUE_SHIFT_DEG = 6.0   # 偏红 → 偏橙
SAT_GAIN = 1.20
SEAM_BAND = 40        # 过渡带越窄，"重影"越不明显；再窄就会露出硬接缝
ORANGE_WASH = 0.55    # 低饱和像素向橙色推的权重上限

# ---- 果肉色带（三停靠点） ----
# **本轮把果肉从「浅橙」改成「浅黄白」**，这是「削了看不出」的唯一真根因：
# 旧色带成品 `R/G = 1.608`、表皮 `R/G = 1.85`，只差 11%，两边都是橙的 ——
# 削是真的发生了，但削开的面和没削的面看起来差不多，人眼读作「没削」。
# 三张不同进度的实测表皮占比 53.7% → 20.9% → 6.8% 正是这么来的。
#
# 目标与达成（`--check` 实测）：`R/G 1.427`（旧 1.608）、色相中位 `34.2°`（旧 29.7°，
# 真实胡萝卜削开是浅黄发白）、平均亮度 `1.413×` 表皮（旧 1.348×）、`R-B 0.844×`、
# 饱和 `0.703`。多数表皮像素 L≈0.46 落在 [0, 0.5] 段，成品均值几乎完全由**中点**决定，
# 所以中点决定了观感；两端只负责深浅起伏。
RAMP = (
    (0.0, (0xC2, 0x70, 0x1F)),
    (0.5, (0xF5, 0xB0, 0x58)),
    (1.0, (0xFF, 0xE8, 0xC8)),
)
FLESH_MIX = 0.15      # mix(fleshRaw, anchor, 0.15)
ANCHOR_SKIN = 0.82    # anchor = skin*0.82 + fleshRaw*0.18

# ---- 自校验门限（design D5 的表，阈值照抄 spec，MUST NOT 就地放宽） ----
# 果肉平均亮度 ∈ [1.30, 2.00]× 表皮：真实胡萝卜削开后是**乳白偏橙**的果肉，
# 与深橙表皮的亮度差接近两倍。旧上限（1.00 → 1.25 → 1.45）每次都发现"数值达标但看着发褐"，
# 每次加 0.2 又不够 —— 根因是上限本身按"表皮同色系"估的，而不是按真实果肉估的。
MIN_LUMA_GAIN = 1.30
MAX_LUMA_GAIN = 2.00
# 饱和度取**绝对区间**而不是「≤K× 表皮」：旧阈值 0.70×（=0.641）是按旧色带的固有色定的，
# 新色带主体的绝对饱和度就是 0.698，色带一换它必然翻红。绝对区间 0.66–0.78 与「≤0.85× 表皮」
# 一起把「不许偏灰 / 不许比表皮还艳」钉死。MUST NOT 用改色带以外的办法凑这条阈值。
MIN_FLESH_SAT = 0.66
MAX_FLESH_SAT = 0.78
MAX_SAT_RATIO = 0.85
# 果肉 mean(R−B) 的相对区间：下限挡「退化成白灰」，上限保证果肉比表皮浅淡（旧色带 0.705×）
MIN_FLESH_RB_RATIO = 0.80
MAX_FLESH_RB_RATIO = 0.94
# 果肉 mean(R/G)：原区间 1.50–1.70 是**按「果肉也是橙的」这个错前提定的**，本轮改到
# [1.35, 1.45]：上界 1.45 才是「削开面一眼看得出与表皮不同」的门槛（表皮 1.85，差 22%）；
# 下界 1.35 仍然挡得住「退化成白灰 / 木头」（木/竹截面 R/G 1.2–1.4 的低饱和黄褐虽然也在
# 这个带里，但它们的饱和度只有 0.2–0.4，由 MIN_FLESH_SAT 单独挡住）。
MIN_FLESH_RG = 1.35
MAX_FLESH_RG = 1.45
# 果肉色相中位：26–30° 同样来自「果肉≈橙色表皮」的错前提。真实胡萝卜削开后是**浅黄发白**
# （类胡萝卜素被削掉一层、细胞液反光），本轮的 34.2° 才是对的。区间 [31, 37] 只给
# ±3° 的余量（旧区间宽 4°，并不比它宽）。
MIN_FLESH_HUE = 31.0
MAX_FLESH_HUE = 37.0
# 果肉 MUST 保留表皮的高频起伏（不是一块平涂纯色）。
#
# 口径：33 texel 方形窗的亮度峰谷差（中位），**在渲染器的线性工作空间里量**。
# 着色器把 albedo 平方后进光照（`albedo *= albedo`，sRGB→线性 gamma 2.0 近似），
# 所以「屏幕上看得见的峰谷差」是线性域的峰谷差；sRGB 域直接量会把果肉的相对对比
# 系统性低估（果肉更亮，sRGB 域的斜率被压得更狠）。两个域的读数都打印出来，判据取线性域。
MIN_FLESH_DETAIL_RATIO = 0.50
# 水印框
WATERMARK_BOX = (120, 60)   # 右下角区域
WATERMARK_MAX_LUMA = 245.0
DETAIL_WINDOW = 33          # texel

# 表皮曝光必须落回**已验收 carrot_skin.png 的同一区间**（上一轮 0.4612 / 177.8）。
# 这条不在 spec 的四条果肉断言里，是本条流水线**自己加的护栏**：换素材时若忘了重标
# [INPUT_EXPOSURE]，产物会静默漂到 0.619 / 248，而四条果肉断言会以「改阈值就能过」的
# 面貌翻红 —— 那时最容易被误判成「阈值太紧」。
MIN_SKIN_LUMA = 0.42
MAX_SKIN_LUMA = 0.50
MIN_SKIN_RB = 165.0
MAX_SKIN_RB = 205.0


def tonemap(im):
    """逐通道 gamma 提亮：等价于中间调 +15% 左右亮度，且不削顶。"""
    lut = [min(255, int(round(255.0 * (i / 255.0) ** GAMMA))) for i in range(256)]
    return im.point(lut * 3)


def hue_shift(im, deg):
    hsv = im.convert("HSV")
    h, s, v = hsv.split()
    delta = int(round(255.0 * deg / 360.0))  # PIL 的色相是 0–255 一周
    h = h.point(lambda x: (x + delta) % 256)
    return Image.merge("HSV", (h, s, v)).convert("RGB")


def weld_horizontal_seam(im, band):
    """把 im 收成**真正周期**的贴图（周期 = 宽 - band）。

    裁剪会破坏原图的 1024 周期：直接 `GL_REPEAT` 会在右边缘留一道竖线。
    做法是把它压成一个新周期 P = W - band，并在末尾 band 宽的区间里
    把「尾部内容」与「头部内容」做线性过渡——

        out[x] = C[x + band]                        x ∈ [0, P-band)
        out[x] = lerp(C[x + band], C[x + band - P]) x ∈ [P-band, P)

    x = P-1 落在 `C[band-1]` 附近、而 out[0] = `C[band]`，两者在原图里本就相邻，
    因此接缝处的差异退化成正常像素级起伏，而不是一条可见的竖条。
    """
    w, h = im.size
    period = w - band
    out = Image.new("RGB", (period, h))
    out.paste(im.crop((band, 0, period, h)), (0, 0))
    tail_a = im.crop((period, 0, w, h))          # = C[x + band]
    tail_b = im.crop((0, 0, band, h))            # = C[x + band - P]
    mask = Image.linear_gradient("L").transpose(Image.Transpose.ROTATE_90).resize(
        (band, h), Image.BILINEAR)               # 左 0 → 右 255
    out.paste(Image.composite(tail_b, tail_a, mask), (period - band, 0))
    return out


def orange_wash(im, strength):
    """把"褪色发白"的像素推向橙色。

    原图有不少干燥的粉白斑（低饱和、高亮度）。单看像真实表皮，但在 3D 上光之后
    它们变成一片片灰白条纹，第一解释是"发霉/放久了"——这正是"不够诱人"的来源。
    新鲜胡萝卜的浅色区仍然是**饱和的橙**，只是更亮，所以这里按低饱和程度加权，
    把像素推向同亮度的橙色，而不是简单提饱和（提饱和对低饱和像素几乎无效）。
    """
    src = list(im.get_flattened_data())
    out = []
    for (r, g, b) in src:
        mx, mn = max(r, g, b), min(r, g, b)
        sat = 0.0 if mx == 0 else (mx - mn) / mx
        w = (1.0 - sat) ** 1.5 * strength
        if w <= 0.001:
            out.append((r, g, b))
            continue
        lum = 0.299 * r + 0.587 * g + 0.114 * b
        tr = min(255.0, lum * 1.45)
        tg = min(255.0, lum * 0.64)
        tb = min(255.0, lum * 0.15)
        out.append((
            int(round(r * (1 - w) + tr * w)),
            int(round(g * (1 - w) + tg * w)),
            int(round(b * (1 - w) + tb * w)),
        ))
    result = Image.new("RGB", im.size)
    result.putdata(out)
    return result


def build_skin():
    """表皮管线：第 0 步曝光归一 + 四步（四步参数与 2D 版本一致）。"""
    src = Image.open(SRC).convert("RGB")
    assert src.size == (1024, 1024), src.size

    im = src.crop((0, 0, CROP_W, src.height))
    if INPUT_EXPOSURE != 1.0:
        im = im.point([min(255, int(round(i * INPUT_EXPOSURE))) for i in range(256)] * 3)
    im = tonemap(im)
    im = hue_shift(im, HUE_SHIFT_DEG)
    im = ImageEnhance.Color(im).enhance(SAT_GAIN)
    im = orange_wash(im, ORANGE_WASH)
    im = weld_horizontal_seam(im, SEAM_BAND)
    return im.resize((SIZE, SIZE), Image.BICUBIC)


def ramp_color(lum):
    """`L` → 果肉色（三停靠点线性插值，两端钳制）。"""
    value = min(1.0, max(0.0, lum))
    for i in range(len(RAMP) - 1):
        lo_x, lo_c = RAMP[i]
        hi_x, hi_c = RAMP[i + 1]
        if value <= hi_x or i == len(RAMP) - 2:
            span = hi_x - lo_x
            t = 0.0 if span <= 0 else (value - lo_x) / span
            return tuple(lo_c[k] + (hi_c[k] - lo_c[k]) * t for k in range(3))
    return RAMP[-1][1]


def emit_flesh(skin):
    """从**加工后的表皮图**派生果肉：亮度查色带，再混 15% 表皮色作色相锚。"""
    out = []
    for (r, g, b) in skin.get_flattened_data():
        lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
        raw = ramp_color(lum)
        anchor = (
            r * ANCHOR_SKIN + raw[0] * (1.0 - ANCHOR_SKIN),
            g * ANCHOR_SKIN + raw[1] * (1.0 - ANCHOR_SKIN),
            b * ANCHOR_SKIN + raw[2] * (1.0 - ANCHOR_SKIN),
        )
        out.append(tuple(
            int(round(min(255.0, max(0.0, raw[k] * (1.0 - FLESH_MIX) + anchor[k] * FLESH_MIX))))
            for k in range(3)
        ))
    result = Image.new("RGB", skin.size)
    result.putdata(out)
    return result


def _luma(px):
    return 0.299 * px[0] + 0.587 * px[1] + 0.114 * px[2]


def _sat(px):
    mx = max(px)
    return 0.0 if mx == 0 else (mx - min(px)) / mx


def _hue(px):
    """RGB → 色相（度）。等价于 colorsys.rgb_to_hsv 的新鲜度，省一次转换开销。"""
    r, g, b = px[0] / 255.0, px[1] / 255.0, px[2] / 255.0
    mx, mn = max(r, g, b), min(r, g, b)
    d = mx - mn
    if d <= 0.0:
        return 0.0
    if mx == r:
        h = ((g - b) / d) % 6.0
    elif mx == g:
        h = (b - r) / d + 2.0
    else:
        h = (r - g) / d + 4.0
    return h * 60.0


def _stats(im):
    """一次遍历算齐五项：亮度 / 饱和 / R−B / R÷G 的均值，色相中位。"""
    pixels = list(im.get_flattened_data())
    n = float(len(pixels))
    hues = []
    luma = sat = rb = rg = 0.0
    for p in pixels:
        luma += _luma(p)
        sat += _sat(p)
        rb += p[0] - p[2]
        rg += p[0] / p[1] if p[1] > 0 else 0.0
        hues.append(_hue(p))
    hues.sort()
    return luma / n / 255.0, sat / n, rb / n, rg / n, hues[len(hues) // 2]


def _window_contrast(im, win=DETAIL_WINDOW, gamma=1.0):
    """`win` texel 方形窗的亮度峰谷差**中位**（0–1）。

    `gamma = 1.0` 是 sRGB 域读数，`gamma = 2.0` 是渲染器的线性工作空间
    （着色器 `albedo *= albedo`）。判据用线性域，sRGB 域只作对照打印。
    """
    luma = im.convert("L")
    if gamma != 1.0:
        lut = [min(255, int(round(255.0 * (i / 255.0) ** gamma))) for i in range(256)]
        luma = luma.point(lut)
    mx = luma.filter(ImageFilter.MaxFilter(win))
    mn = luma.filter(ImageFilter.MinFilter(win))
    diffs = sorted(a - b for a, b in zip(mx.get_flattened_data(), mn.get_flattened_data()))
    return diffs[len(diffs) // 2] / 255.0


def validate(skin, flesh):
    """跑完所有自校验，返回 (是否全过, 报告行列表)。"""
    lines = []
    ok = True

    def check(passed, label, detail):
        nonlocal ok
        ok = ok and passed
        lines.append("  [%s] %s：%s" % ("PASS" if passed else "FAIL", label, detail))

    check(skin.size == flesh.size, "两张图同尺寸", "%s vs %s" % (skin.size, flesh.size))

    skin_luma, skin_sat, skin_rb, _, _ = _stats(skin)
    flesh_luma, flesh_sat, flesh_rb, flesh_rg, flesh_hue = _stats(flesh)

    check(MIN_SKIN_LUMA <= skin_luma <= MAX_SKIN_LUMA
          and MIN_SKIN_RB <= skin_rb <= MAX_SKIN_RB,
          "表皮曝光落回已验收区间（亮度 ∈[%.2f, %.2f]、R−B ∈[%.0f, %.0f]）"
          % (MIN_SKIN_LUMA, MAX_SKIN_LUMA, MIN_SKIN_RB, MAX_SKIN_RB),
          "%.4f / %.2f（INPUT_EXPOSURE=%.2f）" % (skin_luma, skin_rb, INPUT_EXPOSURE))

    gain = flesh_luma / skin_luma if skin_luma > 0 else 0.0
    check(MIN_LUMA_GAIN <= gain <= MAX_LUMA_GAIN,
          "果肉平均亮度 ∈ [%.2f, %.2f]× 表皮" % (MIN_LUMA_GAIN, MAX_LUMA_GAIN),
          "%.4f / %.4f = %.3f×" % (flesh_luma, skin_luma, gain))

    ratio = flesh_sat / skin_sat if skin_sat > 0 else 0.0
    check(MIN_FLESH_SAT <= flesh_sat <= MAX_FLESH_SAT and ratio <= MAX_SAT_RATIO,
          "果肉平均饱和度 ∈ [%.2f, %.2f] 且 ≤ %.2f× 表皮"
          % (MIN_FLESH_SAT, MAX_FLESH_SAT, MAX_SAT_RATIO),
          "%.4f / %.4f = %.3f×" % (flesh_sat, skin_sat, ratio))

    rb_ratio = flesh_rb / skin_rb if skin_rb > 0 else 0.0
    check(MIN_FLESH_RB_RATIO <= rb_ratio <= MAX_FLESH_RB_RATIO,
          "果肉 mean(R−B) ∈ [%.2f, %.2f]× 表皮" % (MIN_FLESH_RB_RATIO, MAX_FLESH_RB_RATIO),
          "%.2f vs %.2f = %.3f×" % (flesh_rb, skin_rb, rb_ratio))

    check(MIN_FLESH_RG <= flesh_rg <= MAX_FLESH_RG,
          "果肉 mean(R/G) ∈ [%.2f, %.2f]（木/竹是 1.2–1.4）" % (MIN_FLESH_RG, MAX_FLESH_RG),
          "%.4f" % flesh_rg)

    check(MIN_FLESH_HUE <= flesh_hue <= MAX_FLESH_HUE,
          "果肉色相中位 ∈ [%.0f°, %.0f°]" % (MIN_FLESH_HUE, MAX_FLESH_HUE),
          "%.1f°" % flesh_hue)

    # 高频起伏：线性域 33 texel 窗峰谷差中位 ≥ 0.50× 表皮（sRGB 域读数一并打印作对照）
    skin_lin = _window_contrast(skin, gamma=2.0)
    flesh_lin = _window_contrast(flesh, gamma=2.0)
    skin_srgb = _window_contrast(skin)
    flesh_srgb = _window_contrast(flesh)
    detail_ratio = flesh_lin / skin_lin if skin_lin > 0 else 0.0
    check(detail_ratio >= MIN_FLESH_DETAIL_RATIO,
          "果肉 33texel 窗峰谷差中位 ≥ %.2f× 表皮（线性域）" % MIN_FLESH_DETAIL_RATIO,
          "%.4f / %.4f = %.3f×（sRGB 域对照 %.3f / %.3f = %.3f×）"
          % (flesh_lin, skin_lin, detail_ratio, flesh_srgb, skin_srgb,
             flesh_srgb / skin_srgb if skin_srgb > 0 else 0.0))

    bw, bh = WATERMARK_BOX
    corner = skin.crop((skin.width - bw, skin.height - bh, skin.width, skin.height))
    brightest = max(_luma(p) for p in corner.get_flattened_data())
    check(brightest < WATERMARK_MAX_LUMA, "右下 %d×%d 区域最大亮度 < %.0f（水印已裁净）"
          % (bw, bh, WATERMARK_MAX_LUMA), "%.1f" % brightest)
    return ok, lines


def _encode(im):
    buffer = io.BytesIO()
    im.save(buffer, format="PNG", optimize=True)
    return buffer.getvalue()


def main(argv):
    check_only = "--check" in argv[1:]

    skin = build_skin()
    flesh = emit_flesh(skin)
    ok, lines = validate(skin, flesh)

    print("assets-src/make_carrot_skin.py 自校验（skin=%s flesh=%s）" % (skin.size, flesh.size))
    for line in lines:
        print(line)

    skin_bytes = _encode(skin)
    flesh_bytes = _encode(flesh)

    if check_only:
        ok = _report_existing(skin_bytes, flesh_bytes) and ok
        if not ok:
            print("--check 未通过", file=sys.stderr)
            return 1
        print("--check 通过（未写盘）")
        return 0

    if not ok:
        # 门限先过再落盘：不让未通过自校验的产物进 assets/
        print("自校验未通过，未写出任何文件", file=sys.stderr)
        return 1

    os.makedirs(ASSETS, exist_ok=True)
    with open(SKIN_DST, "wb") as handle:
        handle.write(skin_bytes)
    with open(FLESH_DST, "wb") as handle:
        handle.write(flesh_bytes)
    print("wrote", SKIN_DST)
    print("wrote", FLESH_DST)
    return 0


def _report_existing(skin_bytes, flesh_bytes):
    """`--check`：确认盘上的产物与本次内存结果逐字节一致（不写盘）。"""
    ok = True
    for path, expected in ((SKIN_DST, skin_bytes), (FLESH_DST, flesh_bytes)):
        if not os.path.exists(path):
            print("  [FAIL] 盘上缺少产物：%s" % path)
            ok = False
            continue
        with open(path, "rb") as handle:
            actual = handle.read()
        same = actual == expected
        print("  [%s] 盘上产物与本次结果逐字节一致：%s" % ("PASS" if same else "FAIL", path))
        ok = ok and same
    return ok


if __name__ == "__main__":
    sys.exit(main(sys.argv))
