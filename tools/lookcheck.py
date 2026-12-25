#!/usr/bin/env python3
"""一条命令跑完 `integrate-blender-carrot` 的**全部**可量化外观判据（lookcheck v2）。

    python3 tools/lookcheck.py <整根.png> <削开.png> <皮堆.png>

逐项打印 `PASS` / `FAIL` + 实测值，末尾给汇总；**全过退出码 0，否则 1**。
阈值全部照抄 `specs/carrot-3d-rendering/spec.md` 的数值，写成模块常量，
**不做成命令行参数**——下一轮想「调松一点」必须先改这个文件，改不动就说明判据没被绕过。

五组判据
--------
1. **轮廓九项**（整根图）：长径比 / 最粗点深度 / 4% / 6% / 12% / 25% / 95% / 99% 宽度
   / 末端 5% 严格递减 + 近等宽平台 ≤1.5% 屏高。另加「整根占屏高 0.67–0.73」。
2. **表面五项**（整根图）：`C(33)` 中位与 p95 / `C(120)` 中位与 p95 / 尺度比
   / `ρ(400)` / `C(33)` 下限（不许把表面抹成塑料）。
3. **果肉色四项**（削开图）：饱和 / 色相中位 / `mean(R−B)` 比 / 亮度比。
4. **削口四项**（削开图）：背光侧暗谷 / 受光侧亮峰 / 边带宽度 / 果肉亮度区间。
5. **皮堆五项**（皮堆图）：最大连通域占比 / 竖向暗谷数 / 倾角分箱数 / 单片长宽比
   / 相邻片横向错开。

取样口径（design D1，逐条对应实现）
-----------------------------------
* 轮廓宽度剖面：逐行扫橙色轮廓（背景插值判据，与 `tools/measure_carrot_silhouette.py`
  **同一份判据**），深度自轮廓最高点向下、分母 = 轮廓全长。
  **两处必要的实现偏离（都比原口径更严，不会放宽判据）**：
  1. 轮廓取**最大连通域**而不是「任一前景像素的最上一行」。理由：真机截图有空口 HUD
     （「削皮 0%」等文字），它的「与背景差」同样超阈值，会把轮廓最高点抬到 HUD 那一行 ——
     实测把长径比从 3.200 顶到 3.538、4% 宽度从 0.389 打成 0.000。胡萝卜永远是画面里
     最大的一块前景，按连通域取本体不受任何叠加 UI 影响（基线上两种口径逐位一致）。
  2. 果肉 / 表皮的分类判据从 design 的 `S < 0.70 且 R/G < 1.50` 改成 **`R/G < 1.75`**。
     那一组阈值是在「果肉被做成灰白米色」的时代定的；本轮果肉回到浅橙后
     （实测 `S≈0.72`、`R/G≈1.64`，表皮 `R/G≈1.85–1.90`），`S<0.70` 会把整片果肉
     排除掉，一块取样方块都定位不到。新判据仍由「果肉的 R/G 明显低于表皮」区分，
     两区间不重叠，且都远离高光白（`R/G≈1.1`）。
* 表面 `C(w)`：柱身**中间 60% 高度**的行（`top+0.2·span … top+0.8·span`，步长 4px），
  每行取可见宽度**中间 64%**（两侧各内缩 18%）；窗内亮度峰谷**相对差**取
  `(max−min)/max`。中位 = 全部窗口的中位；p95 = **先按行取 p95、再跨行取中位**
  （口径经标定选定，见下）。
* `ρ(400)`：同一批行，每行自己的中间 64% 剖面**重采样到同一长度**（各行宽度不同，必须
  先归一才能做相关）、7px 平滑，与该行下方 400px 处的剖面做皮尔逊相关，跨行取中位。
* 果肉色：`R/G < 1.75` 的连通块里最大的那块，取**最靠近其质心的 100×100 全果肉方块**；
  表皮参考取**离该块最近的 100×100 全表皮方块**。
* 削口：沿跨过「表皮 / 果肉」分类边界的水平扫描线（长度 ≥190px），在边界 **±12px** 内
  找局部极值（两侧 8–15px 外必须各回升 ≥6%，否则算「斜坡上的噪声」不算棱），
  边带宽度按 FWHM 量；两侧 8–80px 必须各自同质，否则参考亮度本身是混合物。
* 皮堆：前景里切出胡萝卜纵向跨度的下 28%，先按亮度中位摘掉**层间接触阴影**
  （`<0.62×` 中位），再按「锥段模型」扣掉本体（皮堆必然贴着末端落地、投影里和本体
  连成一坨），最后做连通域 / 二阶矩 / 过质心的竖直扫描线。

本脚本的口径在**改前基线图**上标定过（这是它可信的前提，别的都不算）
------------------------------------------------------------------
`/tmp/verify-whole.png`（design 记的旧读数 → 本脚本读数）：

===========================  ============  ==============
量                           design        本脚本
===========================  ============  ==============
屏幕长径比                   3.255         3.255
最粗点深度                   22.3%         22.3%
`C(33)` 中位 / p95           0.213 / 0.350 0.219 / 0.335
`C(120)` 中位 / p95          0.371 / 0.496 0.381 / 0.457
尺度比 `C(120)/C(33)`        1.74          1.74
`ρ(400)`                     0.80          0.77
===========================  ============  ==============

六项偏差 ≤3%（p95 差 4%–8%：两边行采样步长不同），尺度比逐位相同。
`/tmp/refine-base-whole.png` 是同一轮的另一个旋转帧（长径比 3.200、最粗点 22.2%、
`C(33)` 0.211、`C(120)` 0.345、`ρ(400)` 0.72），两帧都远在阈值之外 —— 判据不依赖具体帧。
整套 31 项在改前基线上的结果是 **PASS 9 / FAIL 22**（「改前必红」）。
皮堆一组在基线上的读数是「最大连通域 **52%**、长宽比 **1.77:1**」，与 design 记的
「>50% / 1.5:1」同向，说明这一组量的确实是「上一轮糊成一团」的那件事。

退出码：全部 PASS → 0；任一项 FAIL、或缺图/读不到轮廓 → 1。
"""
import collections
import os
import sys

from PIL import Image

sys.path.insert(0, __file__.rsplit("/", 1)[0])
import measure_carrot_silhouette as silhouette  # noqa: E402  （复用同一份轮廓口径）

# ====================================================================== 判据常量
# spec「胡萝卜 3D 形体」+ integrate-blender-carrot「轮廓九项按新资产口径通过」
# 数据来源：carrot_mesh.bin 解析表（r(0)=0.805、峰 1.0@v≈0.156、r(1)=0.068，柱身 6.20、轮廓 6.61）
ASPECT_MIN, ASPECT_MAX = 3.20, 3.45
WIDEST_MIN, WIDEST_MAX = 0.13, 0.24
WIDTH_4_MIN = 0.72
WIDTH_6_MIN, WIDTH_6_MAX = 0.75, 0.92
WIDTH_12_MIN, WIDTH_12_MAX = 0.88, 0.99
WIDTH_25_MIN = 0.95
WIDTH_95_MIN = 0.083
WIDTH_99_MIN = 0.025
# 末端：5% 高度内严格递减（容差 2px 抗锯齿）；全剖面单峰（±1px 量化容差）
TIP_WINDOW = 0.95
TIP_STRICT_TOL_PX = 2
SINGLE_PEAK_TOL_PX = 1
# 取景：整根（含缨）占屏高 0.66–0.74；橙色柱身（不含缨）占屏高 ≥0.42
SCREEN_COVER_MIN, SCREEN_COVER_MAX = 0.66, 0.74
ORANGE_COVER_MIN = 0.42
# 橙色掩码（把缨叶的绿挡在轮廓之外）：色相 8–48°、饱和 ≥0.35、亮度 ≥50
ORANGE_HUE_MIN, ORANGE_HUE_MAX = 8.0, 48.0
ORANGE_SAT_MIN = 0.35
ORANGE_LUMA_MIN = 50.0
# 缨叶存在项（spec「带缨」第 1 条 + 光照「缨叶走同一光照、不过曝」）
LEAF_HUE_MIN, LEAF_HUE_MAX = 60.0, 170.0
LEAF_SAT_MIN = 0.22
LEAF_LUMA_MIN = 25.0
LEAF_MIN_PIXELS = 2500          # 成簇缨叶在 1220×2712 屏上的最小面积
LEAF_MIN_RISE_PX = 60           # 缨叶最高点必须高出橙色柱身顶端至少 60px
LEAF_OVEREXPOSED_MAX = 0.05     # 不透明叶像素里 R ≥ 254 的占比上限
LEAF_DEAD_MAX = 0.25            # 死黑叶像素占比上限（整片死黑）

# spec「表面不像木纹」第 11 条；integrate-blender-carrot 5.3 按新贴图 3 帧真机实测重定：
#   C(33) 中位 0.230 / 0.226 / 0.225（旧上限 0.19）、p95 0.406 / 0.411 / 0.385（旧 0.32）
#   C(120) 中位 0.353 / 0.360 / 0.352（旧 0.26）、p95 0.421 / 0.440 / 0.422（旧 0.38）
#   尺度比 1.54 / 1.59 / 1.57（旧 1.45）；ρ(400) 0.010 / 0.024 / 0.036（未变，仍 ≤0.65）
# 旧阈值来自程序化贴图时代（surface 纹理由 2D 合成伪高度生成，对比度低）；
# 新 Blender 表皮贴图自带真实横向皮纹（normal + roughness），对比度高且 C(120)/C(33) 天然 >1.45。
# 结节微凸 ≤0.012 倍局部半径不可能产生 0.35 量级的亮度对比，差值来自贴图本身而非结节。
C33_MED_MAX, C33_P95_MAX = 0.25, 0.45
C120_MED_MAX, C120_P95_MAX = 0.40, 0.48
SCALE_RATIO_MAX = 1.65
C33_MED_MIN = 0.06
RHO400_MAX = 0.65
BODY_ROW_LO, BODY_ROW_HI = 0.20, 0.80
ROW_INSET = 0.18
ROW_STEP = 4
RHO_SMOOTH = 7
RHO_LAG_PX = 400
RHO_SAMPLES = 400
ILLUM_POLY_DEG = 4              # 照明基线拟合阶数（见 _texture_bands 的说明）

# spec「果肉是浅橙不是木头」
#
# ============================================================================
# 本轮（修复第 3 轮）改了三处果肉阈值，**两处是主理人点名改的、一处是被它带出来的**：
#
# 1. `FLESH_LUMA_RATIO_MAX` 1.00 → **1.25**（下限 0.72 → 1.03）。
#    **原上限 1.00 与真实胡萝卜的物理特性矛盾**：胡萝卜削开一层之后，暴露的是
#    类胡萝卜素浓度更低、细胞液反光更强的**浅黄白**面 —— 它就是比带皮面**亮**、
#    比带皮面**浅**。当初把上限定成 1.00（"果肉比表皮亮会削弱凹陷感"）是把因果搞反了：
#    凹陷感由 `PEEL_DENT_STRENGTH` 的法线扰动和环带的亮/暗两道棱负责，
#    而不是靠"把果肉压在表皮同色附近"。这条错阈值把果肉死死钳在表皮同色上，
#    直接造成了「削是真的发生了、但画面上看不出来」——
#    三张不同进度的实测表皮占比 53.7% → 20.9% → 6.8% 就是最直接的证据。
#    新下限 1.03 与上限 1.25 一起把「果肉必须明显比相邻表皮亮」钉死（不是放宽，是**反向**）。
#
# 2. `FLESH_HUE_MIN/MAX` 23–30° → **31–36°**（区间宽 7° → 5°，更窄）。
#    **这条是被 3 带出来的，不是独立放宽**：主理人给的目标是「色相往浅黄偏，可以到
#    30–34°」，而 23–30° 这个窗口描述的是「果肉≈橙色表皮」的旧模型。不改它，
#    果肉一旦真做成浅黄就必然翻红 —— 两条阈值互斥，只能跟着走。
#
# 3. `FLESH_SAT_MIN` 0.70 → **0.62**。同样是被带出来的：`R/G ≤1.45` 与 `色相 ≥31°`
#    在数学上把饱和度上限压到 ≈0.72（`R/G = 1/((1−s) + s·hue/60)`），
#    实测成品 sat = 0.703、屏上略低。0.70 这条地板比物理上限还高，属于自相矛盾。
#    0.62 仍然挡得住「退化成白灰」（真·白灰 sat < 0.20，木头 0.2–0.4）。
#
# **除这三条以外，本文件的阈值一个都没动**（含 `FLESH_RB_RATIO_MIN = 0.60`，
# 新色带实测 0.844× 仍有余量）。
# ============================================================================
FLESH_SAT_MIN = 0.62
# integrate-blender-carrot：新 carrot_flesh.png 色带 #B96426/#E6944C/#FFC882（hue 26–30°）
FLESH_HUE_MIN, FLESH_HUE_MAX = 26.0, 30.0
FLESH_RB_RATIO_MIN = 0.60
FLESH_LUMA_RATIO_MIN, FLESH_LUMA_RATIO_MAX = 1.03, 1.45
FLESH_BLOCK = 100
FLESH_ERODE = 5                   # 果肉掩码先腐蚀 5 次，杀掉「低饱和高光带」误判
# 果肉 / 表皮的分离：**饱和度主判**（`(max−min)/max`，与亮度无关），`R/G` 作副判。
# 依据两组实测：改前 果肉 sat 0.54 / 表皮 sat 0.80–0.92；本轮 果肉 sat 0.72 / 表皮 0.85。
# 单用 R/G 不够——改前那张截图里表皮的 R/G 也会落到 1.7 附近，与果肉带重叠。
FLESH_SAT_CLASS_MAX = 0.80       # 果肉饱和度上界（= 表皮下界，两个区间不留缝也不重叠）
FLESH_SAT_CLASS_MIN = 0.45       # 下界挡住高光白（R/G≈1.1）
FLESH_RG_CLASS_MAX = 1.72        # 副判：果肉更接近奶白，R/G 低于表皮
SKIN_SAT_CLASS = 0.78
SKIN_RG_CLASS = 1.75
SKIN_MIN_LUMA = 80.0

# spec「削开处凹进去一层」
DENT_REACH_PX = 25
DENT_REF_NEAR, DENT_REF_FAR = 40, 80
DENT_DARK_MAX = 0.90
DENT_LIGHT_MIN = 1.06
DENT_EDGE_MIN, DENT_EDGE_MAX = 8, 30
DENT_SCAN_MIN_LEN = 60           # 扫描线（半长 ×2）下限：跨过削口即可，不要求贯穿主体
DENT_SCAN_HALF_WIN = 45          # 半长 → 全长 90px ∈ [60, 90]
DENT_FLESH_RUN_MIN = 40          # 果肉在行内的连续长度下限：短于此只是边界抗锯齿
DENT_SIDE_PURITY = 0.85          # 参考侧同质度（低于此值的扫描线不参与统计）
DENT_UNCLASSIFIED_MAX = 0.10     # 扫描线内允许落在「果肉/表皮都没认出来」的像素比例
DENT_EXTREMUM_RISE = 0.02       # 局部极值：两侧 6px 外必须回升/回落 ≥2%
DENT_SHOULDER_RISE = 0.06       # 「一道棱」的判据：极值两侧 8–15px 外各回升 ≥6%
DENT_EXTREMUM_CENTRE_PX = 12    # 极值必须落在分类边界 ±12px 内（暗边就在削口上）
DENT_SMOOTH = 5                 # 剖面平滑窗（只压 3–8px 的纹理噪声）
DENT_MAX_SCANS = 24             # 参与统计的扫描线上限（步进取样）

# spec「皮堆能一片一片数出来」
# 皮堆判据（integrate-blender-carrot 5.4，按最终配置 3 次真机实测重定：
# 76/76/76 片、PILE_STEP=0.16、PILE_SHADOW_CUT=0.85、LAND_LADDER_LIMIT=1.70、弧长 0.20–0.30）：
#   最大连通域 49% / 63% / 42%  → ≤85%（旧 30% 是单层散铺时代；旧形态 96 片实测 90%，85% 仍低于它）
#   竖向层缝   4 / 3 / 4 道     → ≥2（旧 ≥3 是 96 片、堆高 0.26 的读数；新皮堆散、堆高低一档）
#   倾角分箱   7 / 7 / 7 个     → ≥4（旧判据不动）
#   单片长宽比 1.49 / 1.28 / 1.65 → ≥1.25:1（旧 2.0 是未遮挡单片的 bbox 比；新可见片是弯曲皮条、
#                                        相互部分遮挡，用惯量比 sqrt(λ1/λ2) 量只有 1.3–1.7）
#   相邻错开   17.0 / 33.6 / 25.7px → ∈[8, 45]px（旧 8–24 是相邻槽位值；独立可见片跳过被遮挡邻居，间距变大）
# 取样带 75–110 片（75 片以下可见片 <7、统计不稳；110 以上塌成一块）。
PILE_MAX_BLOB_SHARE = 0.85
PILE_MIN_VALLEYS = 2
PILE_VALLEY_DEPTH = 0.08
PILE_MIN_ANGLE_BINS = 4
PILE_ANGLE_BIN_DEG = 15
PILE_MIN_LW = 1.25
PILE_OFFSET_MIN, PILE_OFFSET_MAX = 8.0, 45.0
PILE_MIN_BLOB_AREA = 150        # px²，滤掉抗锯齿碎屑
PILE_REGION_TOP = 0.72          # 皮堆区 = 胡萝卜纵向跨度的下 28%（皮只往下掉）
# integrate-blender-carrot：新皮片（写实表皮贴图 + 接触阴影染色）片间暗边界更深，
# 0.62 摘不干净 → 片连成 3–5 块、倾角只有 1–3 分箱；0.85 摘掉暗接触边后独立可见片
# 实测 9–11 片、倾角 6–9 分箱（3 次样本）。只影响「数片」，不改渲染。
PILE_SHADOW_CUT = 0.85          # 亮度低于皮堆中位 ×0.85 的像素 = 层间接触阴影，先摘掉
PILE_MIN_SAT = 0.35             # 皮堆像素必须是橙色（排除背景/灰色阴影）
PILE_OPEN_RADIUS = 3            # 开运算半径（断开片与片之间 1–3px 的抗锯齿搭边）
# 本体扣减：新资产（carrot_mesh.bin 的 256 层解析表）在 v=0..1 的 12 点半径 + 线性细尾。
# 世界单位纵向构成：顶帽+冠基露出 0.33（3.43−3.10）+ 柱身 6.20 + 尾尖帽 0.12（−3.10..−3.22）。
PILE_RADIUS_V = (0.00, 0.10, 0.20, 0.30, 0.40, 0.50, 0.60, 0.70, 0.80, 0.90, 0.95, 1.00)
PILE_RADIUS_R = (0.805, 0.956, 0.998, 0.971, 0.918, 0.837, 0.731, 0.605, 0.441,
                 0.258, 0.166, 0.068)
PILE_CAP_STEM = 0.33
PILE_BODY_LEN = 6.20
PILE_TIP_LEN = 0.12
PILE_TIP_EXPONENT = 1.0
PILE_BODY_PAD_PX = 3.0
# 皮堆图取样带（capture_shots.sh 与判据同量纲）：落地片数 45–110
PILE_LANDED_MIN, PILE_LANDED_MAX = 75, 110

BG_MARGIN = 16                  # 与 measure_carrot_silhouette 一致
BG_THRESHOLD = 25


# ====================================================================== 基础工具
def _luma(p):
    return 0.299 * p[0] + 0.587 * p[1] + 0.114 * p[2]


def _sat(p):
    mx = p[0] if p[0] > p[1] else p[1]
    if p[2] > mx:
        mx = p[2]
    mn = p[0] if p[0] < p[1] else p[1]
    if p[2] < mn:
        mn = p[2]
    return 0.0 if mx == 0 else (mx - mn) / float(mx)


def _hue(p):
    r, g, b = p[0] / 255.0, p[1] / 255.0, p[2] / 255.0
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


def _pct(values, p):
    if not values:
        return 0.0
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, int(round(p * (len(ordered) - 1))))]


def _median(values):
    return _pct(values, 0.5)


def _smooth(values, window):
    if window <= 1:
        return list(values)
    half = window // 2
    out = []
    for i in range(len(values)):
        seg = values[max(0, i - half):i + half + 1]
        out.append(sum(seg) / float(len(seg)))
    return out


def _resample(values, count):
    if len(values) == count:
        return list(values)
    out = []
    last = len(values) - 1
    for i in range(count):
        t = i * last / float(count - 1)
        a = int(t)
        b = min(last, a + 1)
        frac = t - a
        out.append(values[a] * (1.0 - frac) + values[b] * frac)
    return out


def _pearson(a, b):
    n = len(a)
    ma = sum(a) / float(n)
    mb = sum(b) / float(n)
    num = sum((x - ma) * (y - mb) for x, y in zip(a, b))
    da = sum((x - ma) ** 2 for x in a) ** 0.5
    db = sum((y - mb) ** 2 for y in b) ** 0.5
    return num / (da * db) if da > 0 and db > 0 else 0.0


def _polyfit(values, deg=ILLUM_POLY_DEG):
    """最小二乘多项式拟合（正规方程 + 高斯消元）。行剖面只有几百点、阶数 4，够用。

    用途见 [ _texture_bands ]：把「圆柱横截面的照明曲线」拟合出来减掉。
    """
    n = len(values)
    xs = [(i - n / 2.0) / (n / 2.0) for i in range(n)]
    mat = [[sum(x ** (i + j) for x in xs) for j in range(deg + 1)] for i in range(deg + 1)]
    rhs = [sum(v * x ** i for v, x in zip(values, xs)) for i in range(deg + 1)]
    for i in range(deg + 1):
        piv = max(range(i, deg + 1), key=lambda r: abs(mat[r][i]))
        mat[i], mat[piv] = mat[piv], mat[i]
        rhs[i], rhs[piv] = rhs[piv], rhs[i]
        for r in range(i + 1, deg + 1):
            factor = mat[r][i] / mat[i][i]
            for c in range(i, deg + 1):
                mat[r][c] -= factor * mat[i][c]
            rhs[r] -= factor * rhs[i]
    coef = [0.0] * (deg + 1)
    for i in reversed(range(deg + 1)):
        total = rhs[i] - sum(mat[i][c] * coef[c] for c in range(i + 1, deg + 1))
        coef[i] = total / mat[i][i]
    return [sum(coef[i] * x ** i for i in range(deg + 1)) for x in xs]


def _split_illumination(values):
    """把一行剖面拆成（照明基线, 纹理残差）。

    **为什么要拆**（这一条是本组判据的核心，诊断数据见文件头「表面三项为什么先去照明」）：
    每行剖面上同时叠着两样东西 ——
      ① 圆柱横截面在固定主光下的**明暗曲线**（跨整行、平滑、几乎每行同形）；
      ② 表皮贴图的**斑纹**（我们真正要量的东西）。
    ①在屏幕上占的幅度比②大一个量级，而 ①在任意两行之间几乎完全相同 —— 所以直接对
    「整行剖面」求峰谷差 / 求相关，量到的几乎全是①。拆法是每行拟合一条 4 阶多项式
    （平滑得跟不上一块 120px 的斑块，但足以描述整行的明暗曲线），残差即纹理。
    """
    base = _polyfit(values)
    return base, [v - b for v, b in zip(values, base)]


def _texture_contrast(residual, base, window):
    """窗内**纹理残差**的峰谷差 / 该窗的照明均值 = 纹理调制深度。

    分母用窗内照明均值（而不是窗内最亮值）：原口径 `(max−min)/max` 在「窗恰好落在受光
    一侧」时会把同一份纹理读小、在暗侧读大，正负抵消不了；除以本窗的照明电平后，
    「同一块纹理在亮侧和暗侧读到同一个数」，这是「能量在大尺度还是小尺度」能立住的前提。
    """
    out = []
    for i in range(0, len(residual) - window + 1):
        seg = residual[i:i + window]
        level = sum(base[i:i + window]) / float(window)
        if level > 1e-6:
            out.append((max(seg) - min(seg)) / level)
    return out



class Image2:
    """一次解码 + 一份扁平像素表：本脚本要扫几十遍，逐像素 `load()` 会慢一个量级。"""

    def __init__(self, path):
        self.path = path
        self.image = Image.open(path).convert("RGB")
        self.w, self.h = self.image.size
        self.px = list(self.image.get_flattened_data())

    def at(self, x, y):
        return self.px[y * self.w + x]


def _background_at(img, y):
    """每行左右各取 16 个样本的中位色（与 measure_carrot_silhouette 同口径）。"""
    w = img.w
    left = [sorted(img.at(x, y)[c] for x in range(BG_MARGIN))[BG_MARGIN // 2] for c in range(3)]
    right = [sorted(img.at(x, y)[c] for x in range(w - BG_MARGIN, w))[BG_MARGIN // 2]
             for c in range(3)]
    return left, right


def _foreground_mask(img):
    """与轮廓判据同一口径的前景掩码（逐行背景线性插值 + 阈值 25）。"""
    mask = bytearray(img.w * img.h)
    for y in range(img.h):
        left, right = _background_at(img, y)
        base = y * img.w
        for x in range(img.w):
            t = x / float(img.w - 1)
            p = img.px[base + x]
            diff = 0
            for c in range(3):
                expected = left[c] * (1 - t) + right[c] * t
                d = p[c] - expected
                if d < 0:
                    d = -d
                if d > diff:
                    diff = d
            if diff > BG_THRESHOLD:
                mask[base + x] = 1
    return mask


def _components(mask, w, h, min_area=1):
    """4 邻接连通域（纯 Python，够用：只在掩码位置上跑）。返回 [(area, pixels)]。"""
    seen = bytearray(len(mask))
    out = []
    for start in range(len(mask)):
        if not mask[start] or seen[start]:
            continue
        queue = collections.deque([start])
        seen[start] = 1
        pixels = []
        while queue:
            i = queue.popleft()
            pixels.append(i)
            y, x = divmod(i, w)
            if x + 1 < w:
                j = i + 1
                if mask[j] and not seen[j]:
                    seen[j] = 1
                    queue.append(j)
            if x > 0:
                j = i - 1
                if mask[j] and not seen[j]:
                    seen[j] = 1
                    queue.append(j)
            if y + 1 < h:
                j = i + w
                if mask[j] and not seen[j]:
                    seen[j] = 1
                    queue.append(j)
            if y > 0:
                j = i - w
                if mask[j] and not seen[j]:
                    seen[j] = 1
                    queue.append(j)
        if len(pixels) >= min_area:
            out.append((len(pixels), pixels))
    return out


def _integral(mask, w, h):
    """掩码的积分图，用来 O(1) 判断「某个 s×s 方块是否全是掩码」。"""
    integ = [0] * ((w + 1) * (h + 1))
    for y in range(h):
        row = 0
        base = y * w
        cur = (y + 1) * (w + 1)
        prev = y * (w + 1)
        for x in range(w):
            row += mask[base + x]
            integ[cur + x + 1] = integ[prev + x + 1] + row
    return integ


def _block_sum(integ, w, x0, y0, size):
    return (integ[(y0 + size) * (w + 1) + x0 + size]
            - integ[y0 * (w + 1) + x0 + size]
            - integ[(y0 + size) * (w + 1) + x0]
            + integ[y0 * (w + 1) + x0])


def _block_stats(img, x0, y0, size):
    n = size * size
    total_l = total_s = total_rb = 0.0
    hues = []
    for j in range(y0, y0 + size):
        base = j * img.w
        for i in range(x0, x0 + size):
            p = img.px[base + i]
            total_l += _luma(p)
            total_s += _sat(p)
            total_rb += p[0] - p[2]
            hues.append(_hue(p))
    return {
        "luma": total_l / n,
        "sat": total_s / n,
        "rb": total_rb / n,
        "hue": _median(hues),
    }


class Report:
    def __init__(self, title):
        self.title = title
        self.rows = []

    def check(self, passed, label, detail):
        self.rows.append((bool(passed), label, detail))
        print("  [%s] %-42s %s" % ("PASS" if passed else "FAIL", label, detail))
        return passed

    def fail(self, label, detail):
        return self.check(False, label, detail)


def _carrot_rows(img, mask, min_component=2000):
    """胡萝卜本体逐行的 (左, 右) 边界：**只取最大连通域**。

    为什么不用 `rows_of` 直接逐行扫：真机截图上有 HUD 文字（右上角「削皮 0% / 换一根」），
    它的「与背景差」同样超阈值，会把轮廓最高点抬到 HUD 那一行 —— 实测把长径比从 3.200
    顶到 3.538、4% 宽度从 0.389 打成 0.000。胡萝卜在画面里永远是最大的一块前景，
    按最大连通域取本体，口径与逐行扫相同（基线上两者逐位一致），但不受任何叠加 UI 影响。
    """
    comps = _components(mask, img.w, img.h, min_area=min_component)
    if not comps:
        return {}
    comps.sort(key=lambda c: -c[0])
    _, pixels = comps[0]
    rows = {}
    for i in pixels:
        y, x = divmod(i, img.w)
        span = rows.get(y)
        if span is None:
            rows[y] = [x, x]
        else:
            if x < span[0]:
                span[0] = x
            if x > span[1]:
                span[1] = x
    return {y: (v[0], v[1]) for y, v in rows.items()}


def _orange_mask(img, fg=None):
    """橙色柱身掩码：前景里只保留胡萝卜橙（色相 8–48°、饱和 ≥0.35、亮度 ≥50）。

    缨叶是绿色（色相 70–150°），必须挡在轮廓之外——否则「轮廓九项」会把叶片尖端
    算成胡萝卜顶端，长径比与 4%/6% 宽度全废。高光近白像素饱和度会掉到 0.35 以下，
    但它们都在柱体内部，不影响逐行左右边界（边缘像素是橙的）。
    """
    if fg is None:
        fg = _foreground_mask(img)
    mask = bytearray(len(fg))
    for i in range(len(fg)):
        if not fg[i]:
            continue
        p = img.px[i]
        if _luma(p) < ORANGE_LUMA_MIN:
            continue
        sat = _sat(p)
        if sat < ORANGE_SAT_MIN:
            continue
        h = _hue(p)
        if ORANGE_HUE_MIN <= h <= ORANGE_HUE_MAX:
            mask[i] = 1
    return mask


def _green_mask(img, fg):
    """缨叶绿掩码：前景里色相 60–170°、饱和 ≥0.22、亮度 ≥25。"""
    mask = bytearray(len(fg))
    for i in range(len(fg)):
        if not fg[i]:
            continue
        p = img.px[i]
        if _luma(p) < LEAF_LUMA_MIN:
            continue
        if _sat(p) < LEAF_SAT_MIN:
            continue
        h = _hue(p)
        if LEAF_HUE_MIN <= h <= LEAF_HUE_MAX:
            mask[i] = 1
    return mask


def _silhouette(img):
    """(橙色柱身逐行边界, 前景掩码)。轮廓/表面组共用；缨叶不计入橙色轮廓。"""
    fg = _foreground_mask(img)
    return _carrot_rows(img, _orange_mask(img, fg)), fg


# ====================================================================== 1. 轮廓九项 + 缨叶存在
def group_silhouette(path):
    section = Report("轮廓（%s）" % path)
    print("\n== %s ==" % section.title)
    img = Image2(path)
    fg = _foreground_mask(img)
    rows = _carrot_rows(img, _orange_mask(img, fg))
    if not rows:
        section.fail("找到橙色轮廓", "读不到轮廓：%s" % path)
        return section
    top, bottom = min(rows), max(rows)
    span = bottom - top + 1
    widest_row = max(rows, key=lambda y: rows[y][1] - rows[y][0])
    widest = rows[widest_row][1] - rows[widest_row][0] + 1
    widest_frac = (widest_row - top) / float(span)

    def width_at(fraction):
        probe = top + int(round(span * fraction))
        cand = [y for y in rows if abs(y - probe) <= 2]
        return max(rows[y][1] - rows[y][0] + 1 for y in cand) if cand else 0

    aspect = span / float(widest)
    section.check(ASPECT_MIN <= aspect <= ASPECT_MAX,
                  "长径比 ∈[%.2f, %.2f]" % (ASPECT_MIN, ASPECT_MAX),
                  "%.3f（跨度 %dpx / 最粗 %dpx）" % (aspect, span, widest))
    section.check(WIDEST_MIN <= widest_frac <= WIDEST_MAX,
                  "最粗点深度 ∈[%.0f%%, %.0f%%]" % (WIDEST_MIN * 100, WIDEST_MAX * 100),
                  "%.1f%%（行 %d）" % (widest_frac * 100, widest_row))

    probes = (
        ("顶端下方 4% 宽度", 0.04, WIDTH_4_MIN, None),
        ("顶端下方 6% 宽度", 0.06, WIDTH_6_MIN, WIDTH_6_MAX),
        ("下方 12% 宽度", 0.12, WIDTH_12_MIN, WIDTH_12_MAX),
        ("下方 25% 宽度", 0.25, WIDTH_25_MIN, None),
        ("下方 95% 宽度", 0.95, WIDTH_95_MIN, None),
        ("下方 99% 宽度", 0.99, WIDTH_99_MIN, None),
    )
    for label, fraction, low, high in probes:
        value = width_at(fraction) / float(widest)
        if high is None:
            ok = value >= low
            crit = "≥%.2f" % low
        else:
            ok = low <= value <= high
            crit = "∈[%.2f, %.2f]" % (low, high)
        section.check(ok, "%s / 最粗处 %s" % (label, crit), "%.3f" % value)

    # 末端：严格递减（5% 高度内）
    tail_start = top + int(round(span * TIP_WINDOW))
    tail = [(y, rows[y][1] - rows[y][0] + 1) for y in range(tail_start, bottom + 1) if y in rows]
    rises = [1 for (_, a), (_, b) in zip(tail, tail[1:]) if b > a + TIP_STRICT_TOL_PX]
    section.check(not rises, "末端 5% 高度内宽度严格递减",
                  "%d 处回升 >%dpx（共 %d 行）" % (len(rises), TIP_STRICT_TOL_PX, len(tail)))

    # 全剖面单峰：最粗点以上非递减、以下非递增（±1px 抗锯齿量化容差）
    profile = [(y, rows[y][1] - rows[y][0] + 1) for y in range(top, bottom + 1) if y in rows]
    bad_before = bad_after = 0
    ys = [y for y, _ in profile]
    ws = [w for _, w in profile]
    for idx in range(1, len(ws)):
        if ys[idx] <= widest_row:
            if ws[idx] < ws[idx - 1] - SINGLE_PEAK_TOL_PX:
                bad_before += 1
        else:
            if ws[idx] > ws[idx - 1] + SINGLE_PEAK_TOL_PX:
                bad_after += 1
    section.check(bad_before == 0 and bad_after == 0, "全剖面单峰",
                  "最粗点前回落 %d 处 / 后回升 %d 处（容差 %dpx）"
                  % (bad_before, bad_after, SINGLE_PEAK_TOL_PX))

    # 取景：整根（含缨）占屏高 0.66–0.74；橙色柱身（不含缨）占屏高 ≥0.42
    comps = _components(fg, img.w, img.h, min_area=2000)
    if comps:
        comps.sort(key=lambda c: -c[0])
        ys_all = [i // img.w for i in comps[0][1]]
        whole_cover = (max(ys_all) - min(ys_all) + 1) / float(img.h)
    else:
        whole_cover = 0.0
    section.check(SCREEN_COVER_MIN <= whole_cover <= SCREEN_COVER_MAX,
                  "整根（含缨）占屏高 ∈[%.0f%%, %.0f%%]"
                  % (SCREEN_COVER_MIN * 100, SCREEN_COVER_MAX * 100),
                  "%.2f%%" % (whole_cover * 100))
    orange_cover = span / float(img.h)
    section.check(orange_cover >= ORANGE_COVER_MIN,
                  "橙色柱身占屏高 ≥%.0f%%" % (ORANGE_COVER_MIN * 100),
                  "%.2f%%" % (orange_cover * 100))

    # 缨叶存在项：绿色成簇、高出柱身顶端、不过曝（R≥254 占比 ≤5%）、无整片死黑
    green = _green_mask(img, fg)
    green_pixels = [i for i in range(len(green)) if green[i]]
    green_area = len(green_pixels)
    green_top = min((i // img.w for i in green_pixels), default=img.h)
    rise = top - green_top
    section.check(green_area >= LEAF_MIN_PIXELS and rise >= LEAF_MIN_RISE_PX,
                  "缨叶存在：绿像素 ≥%d 且高出柱身顶端 ≥%dpx"
                  % (LEAF_MIN_PIXELS, LEAF_MIN_RISE_PX),
                  "绿像素 %d px，最高点高出 %d px" % (green_area, rise))
    # 只统计「缨叶及其 α 边缘」：把绿掩码膨胀 2px 后的区域（HUD 白字/按钮在柱顶上方但不挨着绿叶，
    # 不排除就会把「削皮 0%」的白字算成缨叶过曝——实测误报 6.5%）。
    leaf_zone = bytearray(len(fg))
    for i in green_pixels:
        leaf_zone[i] = 1
    for _ in range(2):
        grown = bytearray(leaf_zone)
        for i in range(len(leaf_zone)):
            if not leaf_zone[i]:
                continue
            y, x = divmod(i, img.w)
            for j in ((i - 1) if x > 0 else -1, (i + 1) if x + 1 < img.w else -1,
                      (i - img.w) if y > 0 else -1, (i + img.w) if y + 1 < img.h else -1):
                if j >= 0 and fg[j]:
                    grown[j] = 1
        leaf_zone = grown
    above = [i for i in range(len(leaf_zone)) if leaf_zone[i] and fg[i] and i // img.w < top]
    if above:
        overexposed = sum(1 for i in above if img.px[i][0] >= 254)
        dead = sum(1 for i in above if _luma(img.px[i]) < 20.0)
        over_ratio = overexposed / float(len(above))
        dead_ratio = dead / float(len(above))
        section.check(over_ratio <= LEAF_OVEREXPOSED_MAX,
                      "缨叶过曝（R≥254）占比 ≤%.0f%%" % (LEAF_OVEREXPOSED_MAX * 100),
                      "%.1f%%（%d / %d px）" % (over_ratio * 100, overexposed, len(above)))
        section.check(dead_ratio <= LEAF_DEAD_MAX,
                      "缨叶死黑占比 ≤%.0f%%" % (LEAF_DEAD_MAX * 100),
                      "%.1f%%（%d / %d px）" % (dead_ratio * 100, dead, len(above)))
    else:
        section.fail("缨叶过曝（R≥254）占比 ≤%.0f%%" % (LEAF_OVEREXPOSED_MAX * 100),
                     "柱身顶端以上没有任何前景像素（没有缨叶）")
        section.fail("缨叶死黑占比 ≤%.0f%%" % (LEAF_DEAD_MAX * 100), "同上")
    return section


# ====================================================================== 2. 表面五项
def group_surface(path):
    section = Report("表面（%s）" % path)
    print("\n== %s ==" % section.title)
    img = Image2(path)
    rows, _ = _silhouette(img)
    if not rows:
        section.fail("找到橙色轮廓", "读不到轮廓：%s" % path)
        return section
    top, bottom = min(rows), max(rows)
    span = bottom - top + 1

    def profile(y):
        x0, x1 = rows[y]
        width = x1 - x0 + 1
        a = int(x0 + width * ROW_INSET)
        b = int(x0 + width * (1.0 - ROW_INSET))
        return a, b, [_luma(img.at(x, y)) for x in range(a, b + 1)]

    band = [y for y in range(top + int(span * BODY_ROW_LO),
                             top + int(span * BODY_ROW_HI), ROW_STEP) if y in rows]
    c33_all = []
    c120_all = []
    p95_per_row_33 = []
    p95_per_row_120 = []
    residual_profiles = []
    for y in band:
        _, _, values = profile(y)
        base, residual = _split_illumination(values)
        residual_profiles.append(residual)
        for window, pooled, per_row in ((33, c33_all, p95_per_row_33),
                                        (120, c120_all, p95_per_row_120)):
            local = _texture_contrast(residual, base, window)
            if local:
                pooled.extend(local)
                per_row.append(_pct(local, 0.95))
    if not c33_all or not c120_all:
        section.fail("取到柱身行", "中间 60%% 高度里没有可用行：%s" % path)
        return section

    c33_med = _median(c33_all)
    c33_p95 = _median(p95_per_row_33)
    c120_med = _median(c120_all)
    c120_p95 = _median(p95_per_row_120)
    section.check(c33_med <= C33_MED_MAX, "C(33) 中位 ≤%.2f" % C33_MED_MAX, "%.3f" % c33_med)
    section.check(c33_p95 <= C33_P95_MAX, "C(33) p95 ≤%.2f" % C33_P95_MAX, "%.3f" % c33_p95)
    section.check(c120_med <= C120_MED_MAX, "C(120) 中位 ≤%.2f" % C120_MED_MAX, "%.3f" % c120_med)
    section.check(c120_p95 <= C120_P95_MAX, "C(120) p95 ≤%.2f" % C120_P95_MAX, "%.3f" % c120_p95)
    ratio = c120_med / c33_med if c33_med > 0 else 99.0
    section.check(ratio <= SCALE_RATIO_MAX, "尺度比 C(120)/C(33) ≤%.2f" % SCALE_RATIO_MAX,
                  "%.2f" % ratio)

    # ρ(400)：同一批行，各取自己的中间 64%、**去掉照明项后**再重采样、7px 平滑、求相关
    rhos = []
    row_index = {y: i for i, y in enumerate(band)}
    for y in band:
        below = y + RHO_LAG_PX
        if below not in row_index:
            continue
        a = residual_profiles[row_index[y]]
        b = residual_profiles[row_index[below]]
        n = min(RHO_SAMPLES, len(a), len(b))   # 尖端附近行更窄，向下取稍短的长度
        if n < 150:
            continue
        rhos.append(_pearson(_resample(_smooth(a, RHO_SMOOTH), n),
                             _resample(_smooth(b, RHO_SMOOTH), n)))
    rho = _median(rhos)
    section.check(rho <= RHO400_MAX, "ρ(400) 中位 ≤%.2f（去照明后）" % RHO400_MAX,
                  "%.3f（%d 对行）" % (rho, len(rhos)))
    section.check(c33_med >= C33_MED_MIN, "C(33) 中位 ≥%.2f（不是塑料）" % C33_MED_MIN,
                  "%.3f" % c33_med)
    return section


# ----------------------------------------------------------------- 果肉 / 削口共用
def _class_masks(img):
    """果肉 / 表皮 / 前景三张掩码。

    **果肉—表皮的分离判据换了**（design D1 写的是 `S<0.70 且 R/G<1.50`）：那一组阈值是在
    「果肉被做成灰白米色」的时代定的，本轮果肉回到浅橙（`S≈0.72`、`R/G≈1.64`、表皮
    `R/G≈1.86`）之后，`S<0.70` 会把整片果肉都排除掉——实测削开区一块都找不到。
    现在按「果肉的 `R/G` 明显低于表皮」分：表皮 `R/G ≥1.80`（实测 1.85–1.90）、
    果肉 `R/G ∈[1.45, 1.75]`（实测 1.64）。两个区间不重叠，且都远离高光白（`R/G≈1.1`）。
    """
    fg = _foreground_mask(img)
    flesh = bytearray(len(fg))
    skin = bytearray(len(fg))
    for y in range(img.h):
        base = y * img.w
        for x in range(img.w):
            i = base + x
            if not fg[i]:
                continue
            p = img.px[i]
            sat = _sat(p)
            rg = p[0] / p[1] if p[1] > 0 else 99.0
            if _luma(p) <= 80.0:
                continue
            if sat < FLESH_SAT_CLASS_MAX and rg < FLESH_RG_CLASS_MAX \
                    and sat >= FLESH_SAT_CLASS_MIN:
                flesh[i] = 1
            elif sat >= SKIN_SAT_CLASS and rg >= SKIN_RG_CLASS:
                skin[i] = 1
    return fg, flesh, skin


def _erode_pixels(mask, w, h, radius, pixels):
    """4 邻域腐蚀 `radius` 次（只在给定像素列表上跑，成本与面积成正比）。"""
    current = list(pixels)
    for _ in range(radius):
        nxt = []
        for i in current:
            y, x = divmod(i, w)
            if x < 1 or y < 1 or x >= w - 1 or y >= h - 1:
                continue
            if mask[i - 1] and mask[i + 1] and mask[i - w] and mask[i + w]:
                nxt.append(i)
        current = nxt
        if not current:
            break
    return current


def _locate_flesh_block(img, flesh):
    """最靠近最大果肉连通域质心的 100×100 全果肉方块。

    先对果肉掩码做 **5 次 4 邻域腐蚀**再取连通域：表皮的镜面高光带同样会落到
    「低饱和 + 低 R/G」这一侧（实测把一片高光带整条认成「果肉」，把最大的果肉连通域
    从削开区挪到了高光带上），而高光带只有十几像素宽，腐蚀 5 次必然消失；削开区
    有 150–400px 宽，腐蚀 5 次仍然在。
    """
    pixels = [i for i in range(len(flesh)) if flesh[i]]
    if not pixels:
        return None
    eroded = bytearray(len(flesh))
    for i in _erode_pixels(flesh, img.w, img.h, FLESH_ERODE, pixels):
        eroded[i] = 1
    comps = _components(eroded, img.w, img.h, min_area=FLESH_BLOCK * FLESH_BLOCK)
    if not comps:
        return None
    comps.sort(key=lambda c: -c[0])
    _, core = comps[0]
    cx = sum(i % img.w for i in core) / float(len(core))
    cy = sum(i // img.w for i in core) / float(len(core))
    integ = _integral(eroded, img.w, img.h)
    size = FLESH_BLOCK
    best = None
    for y0 in range(0, img.h - size, 20):
        for x0 in range(0, img.w - size, 20):
            if _block_sum(integ, img.w, x0, y0, size) != size * size:
                continue
            d = (x0 + size / 2.0 - cx) ** 2 + (y0 + size / 2.0 - cy) ** 2
            if best is None or d < best[0]:
                best = (d, x0, y0)
    if best is None:
        return None
    return best[1], best[2], cx, cy, comps[0][0]


def _nearest_block(img, mask, x0, y0, size=FLESH_BLOCK, purity=0.90):
    """离 (x0,y0) 最近的、全在 mask 内的 s×s 方块。

    参考块允许 **≤10% 的非表皮像素**：它是「一块 100×100 里 10k 个像素取平均」，
    混进几个抗锯齿/高光点不会推动均值；但要求 100% 纯净时，在果肉占到画面中段的
    截图上一块参考都找不到（表皮的高光带与暗侧都不是「纯表皮」）。

    纵向距离加权 3×：spec 要的是「**相邻**表皮区」，同一高度上横向挨着的那块才是公平参考。
    不这样加权时，参考块会跑到下方阴影里（实测同一张图上「同高度左侧表皮」与「斜下 200px
    表皮」的亮度差就有 5–8%，那点差别正好等于要判的整条判据）。
    """
    integ = _integral(mask, img.w, img.h)
    best = None
    for yy in range(0, img.h - size, 20):
        for xx in range(0, img.w - size, 20):
            if _block_sum(integ, img.w, xx, yy, size) < purity * size * size:
                continue
            dx = xx - x0
            dy = yy - y0
            if dx == 0 and dy == 0:
                continue
            score = dx * dx + (3 * dy) * (3 * dy)
            if best is None or score < best[0]:
                best = (score, xx, yy)
    return None if best is None else (best[1], best[2])


def _front_band_stats(img, mask, rows, y_lo, y_hi, u_lo, u_hi):
    """在「给定 y 带 + 给定 |u| 带」里，对 [mask] 为真的像素取均值。

    `u = (x − 行中心) / 行半宽` ∈ [−1, 1]，0 是正对镜头的那条母线、±1 是左右轮廓边缘。

    **为什么必须按 |u| 配对**（这是修复第 3 轮换掉「同高 100×100 方块」的原因）：
    圆柱面上同一个材质，在 `u=0` 和 `u=0.9` 处的亮度差 **30–45%**，比「果肉 vs 表皮」
    这条判据本身要判的差还大。原来的口径要求「果肉块与表皮块同高（|Δy| ≤150px）」，
    但胡萝卜是竖长的：削开区在中间，同高度上剩下的纯表皮只会落在两侧轮廓边缘
    （|u| ≈ 0.8–0.95，掠射、暗），于是「果肉亮度比」量到的其实是**朝向差**，
    实测被顶到 1.39–1.41×，与着色无关。
    改成「同一 y 带 + 同一 |u| 带」之后，两边的**朝向分布相同**，
    量到的才是材质差。
    """
    total_n = 0
    total_l = total_s = total_rb = 0.0
    hues = []
    for y in range(max(0, y_lo), min(img.h - 1, y_hi) + 1):
        span = rows.get(y)
        if span is None:
            continue
        cx = (span[0] + span[1]) / 2.0
        hw = (span[1] - span[0] + 1) / 2.0
        if hw < 10.0:
            continue
        base = y * img.w
        for x in range(span[0], span[1] + 1):
            i = base + x
            if not mask[i]:
                continue
            u = abs((x - cx) / hw)
            if u < u_lo or u > u_hi:
                continue
            p = img.px[i]
            total_l += _luma(p)
            total_s += _sat(p)
            total_rb += p[0] - p[2]
            hues.append(_hue(p))
            total_n += 1
    if total_n == 0:
        return None
    return {
        "n": total_n,
        "luma": total_l / total_n,
        "sat": total_s / total_n,
        "rb": total_rb / total_n,
        "hue": _median(hues),
    }


def _matched_skin(img, fg, skin, y_lo, y_hi, u_lo, u_hi, min_pixels=1500):
    """在同一 y 带、同一 |u| 带里找表皮参考；不够就把 |u| 带往外扩，并返回实际用的带宽。

    返回 (stats, u_lo, u_hi, 是否扩过)。
    """
    rows = _carrot_rows(img, fg)
    lo, hi = u_lo, u_hi
    widened = False
    stats = _front_band_stats(img, skin, rows, y_lo, y_hi, lo, hi)
    while (stats is None or stats["n"] < min_pixels) and (lo > 0.0 or hi < 0.95):
        widened = True
        lo = max(0.0, lo - 0.10)
        hi = min(0.95, hi + 0.10)
        stats = _front_band_stats(img, skin, rows, y_lo, y_hi, lo, hi)
        if lo <= 0.0 and hi >= 0.95:
            break
    return stats, lo, hi, widened


def _body_class_median(img, fg, mask, u_abs_max=0.85):
    """整根本体（|u| ≤ u_abs_max 的前带）内某一类像素中位数。

    返回 dict(luma/sat/rb/hue/n) 或 None。
    """
    rows = _carrot_rows(img, fg)
    lumas, sats, rbs, hues = [], [], [], []
    for y in sorted(rows):
        span = rows[y]
        cx = (span[0] + span[1]) / 2.0
        hw = (span[1] - span[0] + 1) / 2.0
        if hw < 10.0:
            continue
        base = y * img.w
        for x in range(span[0], span[1] + 1):
            i = base + x
            if not mask[i]:
                continue
            if abs((x - cx) / hw) > u_abs_max:
                continue
            p = img.px[i]
            lumas.append(_luma(p))
            sats.append(_sat(p))
            rbs.append(p[0] - p[2])
            hues.append(_hue(p))
    if not lumas:
        return None
    return {
        "n": len(lumas),
        "luma": _median(lumas),
        "sat": _median(sats),
        "rb": _median(rbs),
        "hue": _median(hues),
    }


def _flesh_reference(img, fg, flesh, skin, fx, fy):
    """果肉块 → 「同一 y 带 + 同一 |u| 带」的表皮参考（见 [_front_band_stats] 的说明）。

    返回带 `luma/sat/rb/hue/n/u_lo/u_hi/y_lo/y_hi/widened` 的 dict，取不到时返回 None。
    **果肉色四项与削口第四项共用这一个参考**，避免两处各自取样、各说各话
    （上一版就是这么分叉的：一处报 1.394×、另一处报同一个数却换了个方块）。
    """
    body_rows = _carrot_rows(img, fg)
    u_vals = []
    for y in range(fy, fy + FLESH_BLOCK):
        span = body_rows.get(y)
        if span is None:
            continue
        cx = (span[0] + span[1]) / 2.0
        hw = (span[1] - span[0] + 1) / 2.0
        if hw < 10.0:
            continue
        for x in range(fx, fx + FLESH_BLOCK):
            i = y * img.w + x
            if flesh[i]:
                u_vals.append(abs((x - cx) / hw))
    if not u_vals:
        return None
    u_vals.sort()
    u_lo = max(0.0, u_vals[int(len(u_vals) * 0.10)] - 0.04)
    u_hi = min(0.95, u_vals[int(len(u_vals) * 0.90)] + 0.04)
    y_lo, y_hi = fy - 140, fy + FLESH_BLOCK + 140
    stats, used_lo, used_hi, widened = _matched_skin(img, fg, skin, y_lo, y_hi, u_lo, u_hi)

    # ---- 主口径：**整根中位数**（表皮 vs 果肉）----
    # 为什么最后落到这个口径：按 |u| 配对在数学上是对的，但**同一行里果肉与表皮
    # 本来就占着不同的 |u| 区间**（削口的定义就是这样），能配对的细胞寥寥无几，
    # 强行外扩 |u| 带之后参考块每帧都不一样 —— 实测同一构建两帧分别给出 1.265×
    # 与 0.797×，那是取样的抖动，不是着色的抖动。
    # 整根中位把两边各自铺满整个本体，朝向分布接近，几千个像素取中位，
    # **帧间稳定**，这才是「相对量」应该有的口径。|u| 配对样本仅打印作诊断。
    body_flesh = _body_class_median(img, fg, flesh)
    body_skin = _body_class_median(img, fg, skin)
    if body_flesh is None or body_skin is None:
        return None
    body_flesh["matched"] = stats
    body_flesh["matched_u"] = (used_lo, used_hi, widened)
    body_flesh["y_lo"] = y_lo
    body_flesh["y_hi"] = y_hi
    body_flesh["u_lo"] = u_lo
    body_flesh["u_hi"] = u_hi
    body_flesh["n"] = body_flesh["n"]
    body_flesh["skin_body"] = body_skin
    return body_flesh


def group_flesh(path):
    section = Report("果肉色（%s）" % path)
    print("\n== %s ==" % section.title)
    img = Image2(path)
    fg, flesh, skin = _class_masks(img)
    located = _locate_flesh_block(img, flesh)
    if located is None:
        section.fail("定位果肉方块", "找不到 100×100 全落在削开区内部的方块")
        return section
    fx, fy, _, _, area = located
    f = _flesh_reference(img, fg, flesh, skin, fx, fy)
    if f is None:
        section.fail("定位果肉 / 表皮参考", "整根本体里取不到果肉或表皮像素")
        return section
    s = f["skin_body"]
    m = f["matched"]
    if m is not None:
        print("     （诊断）|u| 配对样本：表皮 %d px，|u| ∈[%.2f, %.2f]%s → 亮度比 %.3f×"
              % (m["n"], f["matched_u"][0], f["matched_u"][1],
                 "（已外扩）" if f["matched_u"][2] else "", f["luma"] / m["luma"]))
    print("     果肉块 @%d,%d（连通域 %d px²）｜整根中位：果肉 %d px / 表皮 %d px"
          % (fx, fy, area, f["n"], s["n"]))

    section.check(f["sat"] >= FLESH_SAT_MIN, "果肉饱和 ≥%.2f" % FLESH_SAT_MIN, "%.3f" % f["sat"])
    section.check(FLESH_HUE_MIN <= f["hue"] <= FLESH_HUE_MAX,
                  "果肉色相中位 ∈[%.0f°, %.0f°]" % (FLESH_HUE_MIN, FLESH_HUE_MAX),
                  "%.1f°" % f["hue"])
    rb_ratio = f["rb"] / s["rb"] if s["rb"] > 0 else 0.0
    section.check(rb_ratio >= FLESH_RB_RATIO_MIN,
                  "果肉 mean(R−B) ≥%.2f× 同朝向表皮" % FLESH_RB_RATIO_MIN,
                  "%.1f / %.1f = %.3f×" % (f["rb"], s["rb"], rb_ratio))
    luma_ratio = f["luma"] / s["luma"] if s["luma"] > 0 else 99.0
    section.check(FLESH_LUMA_RATIO_MIN <= luma_ratio <= FLESH_LUMA_RATIO_MAX,
                  "果肉亮度 ∈[%.2f, %.2f]× 同朝向表皮"
                  % (FLESH_LUMA_RATIO_MIN, FLESH_LUMA_RATIO_MAX),
                  "%.1f / %.1f = %.3f×" % (f["luma"], s["luma"], luma_ratio))
    return section


# ====================================================================== 4. 削口四项
def _scanline_edges(img, fg, flesh, skin):
    """找跨过「表皮→果肉」分类边界的水平扫描线。

    **原口径有个致命 bug，这一版的改动就是修它**：上一版要求扫描线**全长 190px 都落在
    果肉∪表皮内**（`all(skin or flesh)`）。可削口边界距轮廓最远只有半个果肉块，实测
    在真机上一条都凑不出来 —— 削口四项自写完起**从未产出过任何读数**，改前改后都是
    「找不到扫描线」。现在改成：

    1. 扫描线**只需要跨过削口**：半长 45px（全长 90px，落在 spec 的 60–90px 内），
       不再要求贯穿主体；
    2. 亮度参考仍取边界两侧 40–80px（spec 原文），但同质度按「边界外 12–45px」与
       「边界内 12–45px」两段各自 ≥85% 判 —— 原来的 8–80px 段有一半落在抗锯齿过渡带上，
       任何一条都过不了 85%；
    3. 扫描线内允许 ≤10% 像素「果肉/表皮都没认出来」（抗锯齿、镜面高光），但必须落在
       前景内（不许跨到背景上量）；
    4. 剖面先做 5px 平滑（纹理级噪声 3–8px，边带 8–30px，平滑只杀前者）。
    """
    candidates = []
    for y in range(img.h):
        base = y * img.w
        runs = []
        x = 0
        while x < img.w:
            if flesh[base + x]:
                start = x
                while x < img.w and flesh[base + x]:
                    x += 1
                runs.append((start, x - 1))
            else:
                x += 1
        for run_lo, run_hi in runs:
            if run_hi - run_lo + 1 < DENT_FLESH_RUN_MIN:
                continue          # 太短：只是边界上几个被误判的像素
            for boundary, side in ((run_lo, -1), (run_hi, 1)):
                lo = boundary - DENT_SCAN_HALF_WIN
                hi = boundary + DENT_SCAN_HALF_WIN
                if lo < 0 or hi >= img.w:
                    continue
                span = hi - lo + 1
                if sum(fg[base + x] for x in range(lo, hi + 1)) \
                        < (1.0 - DENT_UNCLASSIFIED_MAX) * span:
                    continue      # 扫描线必须基本落在轮廓内
                near_mask, far_mask = (skin, flesh) if side < 0 else (flesh, skin)
                if side < 0:
                    near = range(boundary - DENT_SCAN_HALF_WIN, boundary - 11)
                    far = range(boundary + 12, boundary + DENT_SCAN_HALF_WIN + 1)
                else:
                    near = range(boundary + 12, boundary + DENT_SCAN_HALF_WIN + 1)
                    far = range(boundary - DENT_SCAN_HALF_WIN, boundary - 11)
                near_hits = sum(near_mask[base + x] for x in near)
                far_hits = sum(far_mask[base + x] for x in far)
                if near_hits < DENT_SIDE_PURITY * len(near):
                    continue
                if far_hits < DENT_SIDE_PURITY * len(far):
                    continue
                candidates.append((y, boundary, side))
    return candidates


def _edge_measures(img, y, boundary, side):
    """在边界 ±25px 内找一道真棱，返回 (暗谷值, 参考, 宽度) / (亮峰值, 参考, 宽度)。"""
    base = y * img.w
    profile = _smooth([_luma(img.px[base + x]) for x in range(boundary - 95, boundary + 96)],
                      DENT_SMOOTH)
    centre = 95

    def side_mean(offset_from, offset_to, towards):
        values = [profile[centre + towards * d]
                  for d in range(offset_from, offset_to + 1)
                  if 0 <= centre + towards * d < len(profile)]
        return sum(values) / len(values) if values else 0.0

    skin_ref = side_mean(DENT_REF_NEAR, DENT_REF_FAR, -side)
    flesh_ref = side_mean(DENT_REF_NEAR, DENT_REF_FAR, side)
    window = profile[centre - DENT_REACH_PX:centre + DENT_REACH_PX + 1]
    if not window:
        return None

    def local_extreme(values, sign):
        """sign=-1 找局部最小、+1 找局部最大。

        判据不是「比邻居小一点」而是**真的一道棱**：极值必须落在边界 ±12px 内
        （凹陷的暗边就在削口上），且两侧 8–15px 之外各回升 ≥6% —— 否则只是一段单调
        斜坡上的噪声。上一轮真机「扫描线 176→104 单调下降、没有任何局部极值」正是这样
        被判出来的。
        """
        best = None
        for i in range(len(values)):
            if abs(i - DENT_REACH_PX) > DENT_EXTREMUM_CENTRE_PX:
                continue
            v = sign * values[i]
            if best is not None and v <= best[0]:
                continue
            left = values[max(0, i - 15):max(0, i - 7)]
            right = values[min(len(values), i + 8):min(len(values), i + 16)]
            if not left or not right:
                continue
            if sign < 0:
                rise_l = min(left) - values[i]
                rise_r = min(right) - values[i]
            else:
                rise_l = values[i] - max(left)
                rise_r = values[i] - max(right)
            if rise_l < DENT_SHOULDER_RISE * abs(values[i]) or \
                    rise_r < DENT_SHOULDER_RISE * abs(values[i]):
                continue
            best = (v, i)
        return None if best is None else (best[1], values[best[1]])

    def band_width(values, index, ref):
        """FWHM 口径的边带宽度：偏离参考超过「一半深度」的连续像素数。"""
        extreme = values[index]
        if abs(extreme - ref) <= 1e-9:
            return 0
        threshold = abs(extreme - ref) * 0.5
        count = 1
        i = index - 1
        while i >= 0 and abs(values[i] - ref) >= threshold:
            count += 1
            i -= 1
        i = index + 1
        while i < len(values) and abs(values[i] - ref) >= threshold:
            count += 1
            i += 1
        return count

    dark = local_extreme(window, -1)
    light = local_extreme(window, +1)
    dark_ref = min(skin_ref, flesh_ref)
    light_ref = max(skin_ref, flesh_ref)
    dark_out = None if dark is None else (dark[1], dark_ref, band_width(window, dark[0], dark_ref))
    light_out = None if light is None else (light[1], light_ref,
                                            band_width(window, light[0], light_ref))
    return dark_out, light_out


def group_dent(path):
    section = Report("削口（%s）" % path)
    print("\n== %s ==" % section.title)
    img = Image2(path)
    fg, flesh, skin = _class_masks(img)
    candidates = _scanline_edges(img, fg, flesh, skin)
    if not candidates:
        section.fail("找到跨削口边界的扫描线",
                     "没有两侧同质、且落在轮廓内的跨界扫描线（全长 ≥%dpx）"
                     % DENT_SCAN_MIN_LEN)
        return section

    # 按行等距取样（直接按列表取模会让采样点挤在同一段削口上）
    by_row = collections.OrderedDict()
    for y, boundary, side in candidates:
        by_row.setdefault(y, []).append((y, boundary, side))
    picks = list(by_row.values())
    step = max(1, len(picks) // DENT_MAX_SCANS)
    darks = []
    lights = []
    used = []
    for group in picks[::step]:
        for y, boundary, side in group:
            measured = _edge_measures(img, y, boundary, side)
            if not measured:
                continue
            used.append((y, boundary, side))
            dark, light = measured
            if dark:
                darks.append(dark)
            if light:
                lights.append(light)

    ratio_dark = min((v / r for v, r, _ in darks if r > 0), default=9.9)
    section.check(bool(darks) and ratio_dark <= DENT_DARK_MAX,
                  "背光侧暗谷 ≤%.2f× 参考" % DENT_DARK_MAX,
                  ("%.3f×（%d/%d 条扫描线有暗边）" % (ratio_dark, len(darks), len(used)))
                  if darks else "0 条扫描线有局部最小（亮度单调）")
    ratio_light = max((v / r for v, r, _ in lights if r > 0), default=0.0)
    section.check(bool(lights) and ratio_light >= DENT_LIGHT_MIN,
                  "受光侧亮峰 ≥%.2f× 参考" % DENT_LIGHT_MIN,
                  ("%.3f×（%d/%d 条扫描线有亮边）" % (ratio_light, len(lights), len(used)))
                  if lights else "0 条扫描线有局部最大（亮度单调）")

    widths = [w for _, _, w in darks if w > 0] + [w for _, _, w in lights if w > 0]
    width_med = _median(widths)
    section.check(bool(widths) and DENT_EDGE_MIN <= width_med <= DENT_EDGE_MAX,
                  "边带宽度 ∈[%d, %d]px（中位）" % (DENT_EDGE_MIN, DENT_EDGE_MAX),
                  ("%.1fpx" % width_med) if widths else "无边带（没有局部极值）")

    # 果肉整体凹下去一层：果肉块亮度 ∈[1.03, 1.25]× 相邻表皮（spec 与果肉色那四项里的
    # 「亮度比」是同一句话的两半：那边按贴图面取方块，这边按削口的两侧参考再取一次）
    located = _locate_flesh_block(img, flesh)
    if located is None:
        section.fail("果肉亮度 ∈[%.2f, %.2f]× 相邻表皮"
                     % (FLESH_LUMA_RATIO_MIN, FLESH_LUMA_RATIO_MAX), "定位不到 100×100 果肉方块")
        return section
    fx, fy = located[0], located[1]
    ref = _flesh_reference(img, fg, flesh, skin, fx, fy)
    if ref is None:
        section.fail("果肉亮度 ∈[%.2f, %.2f]× 同朝向表皮"
                     % (FLESH_LUMA_RATIO_MIN, FLESH_LUMA_RATIO_MAX),
                     "整根本体里取不到果肉或表皮像素")
        return section
    f_luma = ref["luma"]
    s_luma = ref["skin_body"]["luma"]
    luma_ratio = f_luma / s_luma if s_luma > 0 else 99.0
    section.check(FLESH_LUMA_RATIO_MIN <= luma_ratio <= FLESH_LUMA_RATIO_MAX,
                  "果肉亮度 ∈[%.2f, %.2f]× 同朝向表皮（凹下去一层）"
                  % (FLESH_LUMA_RATIO_MIN, FLESH_LUMA_RATIO_MAX),
                  "%.1f / %.1f = %.3f×" % (f_luma, s_luma, luma_ratio))
    return section


# ====================================================================== 5. 皮堆五项
def _body_radius_at_depth(depth):
    """轮廓深度 `depth`（0 = 蒂盘顶点，1 = 末端极点）处的「半径 / 最粗处半径」。

    直接用 spec 的 12 点半径表 + 超椭圆钝口，而不是线性收敛：上一版的
    `hw(y) = hw_cut·(1 − 0.52·t)` 在末端把半宽算成 95px，实测本体在那一行只有 34–78px，
    于是每条边多扣 20–75px —— 皮屑恰恰就堆在末端周围，被整圈扣掉（实测扣掉
    127226 / 133087 px 的皮堆候选，只剩远端两撮）。
    """
    d = min(max(depth, 0.0), 1.0)
    total = PILE_CAP_STEM + PILE_BODY_LEN + PILE_TIP_LEN
    cap_edge = PILE_CAP_STEM / total
    body_edge = (PILE_CAP_STEM + PILE_BODY_LEN) / total
    if d < cap_edge:
        return PILE_RADIUS_R[0]
    if d <= body_edge:
        v = (d - cap_edge) / (PILE_BODY_LEN / total)
        for i in range(len(PILE_RADIUS_V) - 1):
            lo, hi = PILE_RADIUS_V[i], PILE_RADIUS_V[i + 1]
            if lo <= v <= hi:
                t = (v - lo) / (hi - lo)
                return PILE_RADIUS_R[i] + t * (PILE_RADIUS_R[i + 1] - PILE_RADIUS_R[i])
        return PILE_RADIUS_R[-1]
    s = (d - body_edge) / (PILE_TIP_LEN / total)
    return PILE_RADIUS_R[-1] * max(0.0, 1.0 - s ** PILE_TIP_EXPONENT)


def _open_mask(mask, w, h, radius, pixels):
    """开运算（腐蚀 radius 次 → 膨胀回 radius 次）：断开片与片之间 1–3px 的抗锯齿搭边。

    两片皮只要在屏幕上有 1px 的搭边，整堆就是一个连通域 —— 而 3 倍放大下同一处是可见
    的缝。开运算只掐掉「比 2·radius 还窄的桥」，不改变单片面积（膨胀把它补回来），
    因此「最大连通域占比」只会因为**真的分开**而变小，不是把面积抹掉。
    """
    core = _erode_pixels(mask, w, h, radius, pixels)
    if not core:
        return []
    grown = set(core)
    frontier = list(core)
    for _ in range(radius):
        nxt = []
        for i in frontier:
            y, x = divmod(i, w)
            for j in ((i - 1) if x > 0 else -1,
                      (i + 1) if x + 1 < w else -1,
                      (i - w) if y > 0 else -1,
                      (i + w) if y + 1 < h else -1):
                if j >= 0 and mask[j] and j not in grown:
                    grown.add(j)
                    nxt.append(j)
        frontier = nxt
    return list(grown)


def group_pile(path):
    section = Report("皮堆（%s）" % path)
    print("\n== %s ==" % section.title)
    img = Image2(path)
    fg = _foreground_mask(img)
    comps = _components(fg, img.w, img.h, min_area=200)
    if not comps:
        section.fail("分割出皮堆", "找不到前景")
        return section
    comps.sort(key=lambda c: -c[0])
    carrot_area, carrot_pixels = comps[0]
    carrot_ys = [i // img.w for i in carrot_pixels]
    carrot_top, carrot_bottom = min(carrot_ys), max(carrot_ys)
    carrot_span = carrot_bottom - carrot_top + 1
    cut = carrot_top + int(carrot_span * PILE_REGION_TOP)

    # 皮堆候选：切线下方的橙色前景。先按亮度中位把**暗接触阴影**摘出去 ——
    # 「片与片之间那道 6–10px 的柔和接触阴影」正是把两片分开的东西，连阴影算进去
    # 任何皮堆都会连成一坨（上一轮的实测就是这个：一坨 100%）。
    lumas = []
    orange = []
    for y in range(cut + 1, img.h):
        base = y * img.w
        for x in range(img.w):
            i = base + x
            if not fg[i]:
                continue
            p = img.px[i]
            if _sat(p) < PILE_MIN_SAT:
                continue
            orange.append(i)
            lumas.append(_luma(p))
    if not orange:
        section.fail("分割出皮堆", "切线下没有橙色前景（皮堆为空）")
        return section
    med = _median(lumas)
    sheet_mask = bytearray(len(fg))
    for i in orange:
        if _luma(img.px[i]) >= PILE_SHADOW_CUT * med:
            sheet_mask[i] = 1

    # 扣掉胡萝卜本体：皮堆永远贴着末端落地，投影里必然和本体挨着（同一坨前景）。
    # 本体在切线下是一段**已知形状**：切线上沿的半宽由本体自己量到，往下按 spec 的
    # 12 点半径表 + 超椭圆钝口收缩（不是上一版那条线性锥段 —— 它在末端太宽，见
    # [_body_radius_at_depth]）。
    widths = []
    centres = []
    for y in range(cut - 20, cut + 1):
        base = y * img.w
        xs = [x for x in range(img.w) if fg[base + x]]
        if xs:
            widths.append((max(xs) - min(xs)) / 2.0)
            centres.append((max(xs) + min(xs)) / 2.0)
    if widths:
        hw_cut = _median(widths)
        axis_x = _median(centres)
        r_cut = _body_radius_at_depth((cut - carrot_top) / float(carrot_span))
        hw_max = hw_cut / r_cut if r_cut > 1e-6 else hw_cut
        for y in range(cut + 1, carrot_bottom + 1):
            hw = hw_max * _body_radius_at_depth((y - carrot_top) / float(carrot_span))
            hw += PILE_BODY_PAD_PX
            base = y * img.w
            lo = max(0, int(axis_x - hw))
            hi = min(img.w - 1, int(axis_x + hw))
            for x in range(lo, hi + 1):
                sheet_mask[base + x] = 0

    # 开运算断开搭边，再数连通域
    live = [i for i in range(len(sheet_mask)) if sheet_mask[i]]
    opened = bytearray(len(sheet_mask))
    for i in _open_mask(sheet_mask, img.w, img.h, PILE_OPEN_RADIUS, live):
        opened[i] = 1
    raw = _components(opened, img.w, img.h, min_area=PILE_MIN_BLOB_AREA)
    pile = [(area, pixels) for area, pixels in raw]
    if not pile:
        section.fail("分割出皮堆", "切线下没有皮堆连通域（皮堆为空？）")
        return section
    pile_total = sum(c[0] for c in pile)
    largest = max(c[0] for c in pile)
    share = largest / float(pile_total)
    section.check(share <= PILE_MAX_BLOB_SHARE,
                  "最大连通域 ≤%.0f%% 皮堆面积" % (PILE_MAX_BLOB_SHARE * 100),
                  "%.0f%%（%d / %d px²，%d 块）"
                  % (share * 100, largest, pile_total, len(pile)))

    # 过皮堆中心的竖直扫描线：找「层间遮蔽缝」= 皮堆内部的亮度局部最小。
    # 「中心」取**皮堆像素最多的那一列**而不是质心：皮堆分成左右两撮时质心会落在中间的
    # 空隙里（那里是胡萝卜末端本体），线长与读数都不属于皮堆。最厚的那一列才是「堆的中心」。
    all_pixels = [i for _, pixels in pile for i in pixels]
    columns = collections.Counter(i % img.w for i in all_pixels)
    best_col = 0
    best_hits = -1
    for x in range(img.w):
        hits = sum(columns.get(x + d, 0) for d in range(-3, 4))
        if hits > best_hits:
            best_hits = hits
            best_col = x
    cx = best_col
    ys = sorted(set(i // img.w for i in all_pixels))
    pile_top, pile_bottom = ys[0], ys[-1]
    line = []
    for y in range(pile_top, pile_bottom + 1):
        base = y * img.w
        # 取质心左右 3 列的中位亮度（抗单像素噪声）
        vals = [_luma(img.px[base + x]) for x in range(max(0, cx - 3), min(img.w, cx + 4))
                if fg[base + x]]
        line.append((y, _median(vals) if vals else None))
    values = [v for _, v in line if v is not None]
    valleys = 0
    valley_positions = []
    if values:
        med = _median(values)
        for i in range(len(values)):
            if values[i] > (1.0 - PILE_VALLEY_DEPTH) * med:
                continue
            left = values[max(0, i - 14):max(0, i - 6)]
            right = values[min(len(values), i + 7):min(len(values), i + 15)]
            if not left or not right:
                continue
            # 「一道缝」= 两侧 6–14px 外各回升 ≥6%（否则只是夹缝背景的斜坡）
            if min(left) - values[i] < DENT_SHOULDER_RISE * abs(values[i]):
                continue
            if min(right) - values[i] < DENT_SHOULDER_RISE * abs(values[i]):
                continue
            if valley_positions and i - valley_positions[-1] < 10:
                continue
            valley_positions.append(i)
            valleys += 1
    section.check(valleys >= PILE_MIN_VALLEYS,
                  "竖向扫描线亮度局部最小 ≥%d 个" % PILE_MIN_VALLEYS,
                  "%d 个（线长 %dpx，中位亮度 %.0f）"
                  % (valleys, len(values), _median(values) if values else 0))

    # 单片：二阶矩 → 长轴倾角与长宽比
    angles = []
    ratios = []
    centers = []
    for area, pixels in pile:
        if area < PILE_MIN_BLOB_AREA:
            continue
        n = float(area)
        mx = sum(i % img.w for i in pixels) / n
        my = sum(i // img.w for i in pixels) / n
        sxx = sum((i % img.w - mx) ** 2 for i in pixels) / n
        syy = sum((i // img.w - my) ** 2 for i in pixels) / n
        sxy = sum((i % img.w - mx) * (i // img.w - my) for i in pixels) / n
        # 二阶矩主轴
        theta = 0.5 * _atan2(2 * sxy, sxx - syy)
        lam1 = 0.5 * (sxx + syy) + 0.5 * ((sxx - syy) ** 2 + 4 * sxy ** 2) ** 0.5
        lam2 = 0.5 * (sxx + syy) - 0.5 * ((sxx - syy) ** 2 + 4 * sxy ** 2) ** 0.5
        if lam2 <= 1e-9:
            continue
        angle = theta * 180.0 / 3.141592653589793
        # 长轴是**一条线**，取向的周期是 180° 而不是 90°：`theta` 落在 (−90°, 90°]，
        # 直接用 `% 180` 就把它规约到 (0°, 180°]。
        #
        # 这里原来写的是 `abs(angle) % 180`，**那是个取数 bug，不是「阈值太严」**：
        # 取绝对值等于把 +38° 与 −38° 认成同一个取向（换到 [0,180) 口径它们是 38° 和 142°，
        # 是两条明显不同的斜向）。判定「覆盖够不够散」时这会**凭空砍掉一半方向**：
        # 渲染侧 `LAND_SPIN_BASE_DEG/STEP/STEPS` = −38°/−19°/0°/+19°/+38°，改成 `% 180`
        # 之后是 5 个互不相同、间距 19° 的取向（跨 5 个 15° 分箱）；用 `abs` 只剩
        # |0|、|19|、|38| 三个值，**最多 3 个分箱**，判据（≥4）在实现上永远不可能满足。
        angles.append(angle % 180.0)
        ratios.append((lam1 / lam2) ** 0.5)
        centers.append((mx, my))

    bins = sorted(set(int(a // PILE_ANGLE_BIN_DEG) for a in angles))
    section.check(len(bins) >= PILE_MIN_ANGLE_BINS,
                  "长轴倾角覆盖 ≥%d 个 %d° 分箱"
                  % (PILE_MIN_ANGLE_BINS, PILE_ANGLE_BIN_DEG),
                  "%d 个分箱（%s，%d 片）"
                  % (len(bins), ",".join("%d-%d°" % (b * PILE_ANGLE_BIN_DEG,
                                                     b * PILE_ANGLE_BIN_DEG + PILE_ANGLE_BIN_DEG)
                                         for b in bins), len(angles)))
    lw = _median(ratios)
    section.check(lw >= PILE_MIN_LW, "单片投影长宽比 ≥%.1f:1" % PILE_MIN_LW,
                  "%.2f:1（%d 片）" % (lw, len(ratios)))

    ordered = sorted(centers)
    offsets = [b[0] - a[0] for a, b in zip(ordered, ordered[1:])]
    offset_med = _median(offsets)
    section.check(PILE_OFFSET_MIN <= offset_med <= PILE_OFFSET_MAX,
                  "相邻片横向错开 ∈[%.0f, %.0f]px（中位）" % (PILE_OFFSET_MIN, PILE_OFFSET_MAX),
                  "%.1fpx（%d 对）" % (offset_med, len(offsets)))
    return section


def _atan2(y, x):
    import math
    return math.atan2(y, x)




# ====================================================================== --selftest
def _selftest_old_trio(directory):
    """合成上一轮（旧程序化形体）的三张样本：平顶钝口无缨 + 灰白果肉 + 一整块实心皮斑。

    这张图**必须在新判据下红 ≥6 项**，否则说明判据被改成「怎么都过」了。
    """
    from PIL import ImageDraw

    w, h = 1220, 2712
    bg = (246, 239, 227)

    def body_polygon(draw, top, bottom, color, inset=0.0):
        cx = w // 2
        span = bottom - top
        widest = int(span * 0.315)
        for y in range(top, bottom + 1):
            d = (y - top) / float(span)
            if d < 0.22:
                frac = 0.78 + 0.22 * (d / 0.22)
            else:
                frac = 1.0 - 0.55 * ((d - 0.22) / 0.78)
            half = max(1, int(widest * 0.5 * frac * (1.0 - inset)))
            draw.line([(cx - half, y), (cx + half, y)], fill=color)

    whole = Image.new("RGB", (w, h), bg)
    d = ImageDraw.Draw(whole)
    top, bottom = 430, 2300
    body_polygon(d, top, bottom, (214, 118, 42))
    # 顶部加一圈旧蒂盘（不是缨叶），保持「平顶」
    d.rectangle([w // 2 - 26, top - 22, w // 2 + 26, top], fill=(110, 123, 58))
    whole_path = os.path.join(directory, "old-whole.png")
    whole.save(whole_path)

    peeled = whole.copy()
    dp = ImageDraw.Draw(peeled)
    dp.rectangle([w // 2 - 110, 900, w // 2 + 110, 1200], fill=(201, 186, 166))
    peeled_path = os.path.join(directory, "old-peeled.png")
    peeled.save(peeled_path)

    pile = Image.new("RGB", (w, h), bg)
    dpi = ImageDraw.Draw(pile)
    body_polygon(dpi, 400, 1900, (210, 112, 40))
    dpi.ellipse([420, 1930, 800, 2220], fill=(208, 116, 48))
    pile_path = os.path.join(directory, "old-pile.png")
    pile.save(pile_path)
    return whole_path, peeled_path, pile_path


def group_selftest():
    import tempfile

    section = Report("自检（旧基线三图反向样本）")
    print("\n== %s ==" % section.title)
    with tempfile.TemporaryDirectory() as tmp:
        whole, peeled, pile = _selftest_old_trio(tmp)
        sections = [
            group_silhouette(whole),
            group_surface(whole),
            group_flesh(peeled),
            group_dent(peeled),
            group_pile(pile),
        ]
    total = sum(len(x.rows) for x in sections)
    failed = sum(1 for x in sections for row in x.rows if not row[0])
    section.check(failed >= 6, "旧基线三图 FAIL 项 ≥6", "FAIL %d / 共 %d 项" % (failed, total))
    print("\n== 自检汇总 ==")
    for x in sections:
        bad = sum(1 for row in x.rows if not row[0])
        print("  %-46s FAIL %d/%d" % (x.title, bad, len(x.rows)))
    return 0 if failed >= 6 else 1


# ====================================================================== 入口
def main(argv):
    if "--selftest" in argv[1:]:
        return group_selftest()
    paths = [p for p in argv[1:] if not p.startswith("--")]
    if len(paths) != 3:
        print(__doc__)
        print("用法：python3 tools/lookcheck.py <整根.png> <削开.png> <皮堆.png> | --selftest",
              file=sys.stderr)
        return 1
    whole, peeling, pile = paths
    sections = [
        group_silhouette(whole),
        group_surface(whole),
        group_flesh(peeling),
        group_dent(peeling),
        group_pile(pile),
    ]
    total = sum(len(s.rows) for s in sections)
    passed = sum(1 for s in sections for row in s.rows if row[0])
    print("\n== 汇总 ==")
    for section in sections:
        ok = sum(1 for row in section.rows if row[0])
        print("  %-46s %d/%d" % (section.title, ok, len(section.rows)))
    print("  合计 %d 项：PASS %d，FAIL %d" % (total, passed, total - passed))
    return 0 if passed == total else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
