#!/usr/bin/env python3
"""量真机截图里胡萝卜的**轮廓**（spec 第 1 / 8 / 9 条的验数工具）。

只回答九个可机械判定的数（不靠眼睛）。前五项是上一轮就有的，后四项是
`refine-carrot-appearance` 补上的——**上一轮的病灶恰好落在四个新读数上**：

1. 屏幕长径比 = 纵向像素跨度 / 最粗处横向像素跨度（判据 3.10–3.50）；
2. 最粗点高度 = 最粗处行到轮廓最高点的行数 / 纵向跨度（判据 15%–28%）；
3. **4% 处宽度** / 最粗处宽度（判据 ≥0.70；切面在 4% 高度内就该被读到「接近满宽的盘」）；
4. **6% 处宽度** / 最粗处宽度（判据 ∈ [0.72, 0.88]；上一轮 0.496 →「锥尖」）；
5. **12% 处宽度** / 最粗处宽度（判据 ∈ [0.86, 0.96]；「慢升」的真闸门，球肩在这里只有 0.85）；
6. **25% 处宽度** / 最粗处宽度（判据 ≥0.96；肩膀在 25% 深度前已经「转平」）；
7. **95% 处宽度** / 最粗处宽度（判据 ≥0.30；末端钝圆的读数）；
8. **99% 处宽度** / 最粗处宽度（判据 ≥0.22；上一轮 0.174 →「尖尾」）；
9. 蒂盘：黄绿色像素（`R≈G` 且 `B` 明显更低）的行范围——它必须**顶着轮廓最高点**
   （蒂盘高出帽顶才进轮廓），并报出它占屏高的百分比。

**口径**（spec 第 8 条）：深度自**轮廓最高点（蒂盘顶点）**向下、分母 = **轮廓全长**。
自帽顶量会让读数随「蒂盘露多高」漂移，上一轮已踩过（同一个形状两种口径差 4–5pt）。

**轮廓判定用「与背景的差」，不用 `R−B > 45`**：灰模阶段的着色对比很强，胡萝卜的暗侧
（如 `(88,85,69)`，`R−B = 19`）会被纯色判据判成背景，实测把 90% 高度处的宽度低估成
0.204（真值 0.368，差 45%）。背景是平滑的水平渐变，因此按行取左右两端的背景色做线性
插值，逐像素比对（阈值 25）——这样暗侧与亮侧一视同仁。

用法::

    python3 tools/measure_carrot_silhouette.py /tmp/refine-1-whole.png
    python3 tools/measure_carrot_silhouette.py /tmp/a.png /tmp/b.png      # 批量

退出码：全部文件量完为 0；某个文件读不到/没有轮廓为 1。判据是否满足由调用方（单测/验官）核对。
"""
import sys

from PIL import Image

BG_MARGIN = 16             # 左右各取该宽度的背景样本
BG_THRESHOLD = 25          # 与背景插值色的最大通道差
STEM_R_MIN = 120           # 蒂盘黄绿的最低头通道（避免把背景/暗部算进来）
STEM_RG_MAX = 20           # 蒂盘是黄绿（R≈G），表皮是橙（R−G ≈ 70+）
STEM_B_GAP = 40            # 蒂盘的 B 比 G 低一大截
TIP_LAST_WINDOW = 0.995    # 末端最后 0.5%（仅供参考）

# 宽度读数：深度（占轮廓全长的比例）→ (标签, 判据文字)。
# 九项齐全，逐项打印 `[判据]` 后缀；阈值写在这里，**不做成命令行参数**。
WIDTH_PROBES = (
    (0.04, "顶端下方 4% 宽度 ", "[判据 ≥0.70]"),
    (0.06, "顶端下方 6% 宽度 ", "[判据 ∈0.72–0.88]"),
    (0.12, "下方 12% 宽度    ", "[判据 ∈0.86–0.96]"),
    (0.25, "下方 25% 宽度    ", "[判据 ≥0.96]"),
    (0.95, "下方 95% 宽度    ", "[判据 ≥0.30]"),
    (0.99, "下方 99% 宽度    ", "[判据 ≥0.22]"),
)


def _edge_background(pixels, width, y):
    left = [sorted(pixels[x, y][c] for x in range(BG_MARGIN))[BG_MARGIN // 2] for c in range(3)]
    right = [
        sorted(pixels[x, y][c] for x in range(width - BG_MARGIN, width))[BG_MARGIN // 2]
        for c in range(3)
    ]
    return left, right


def rows_of(image):
    """逐行取胡萝卜像素的左右边界：{row: (left, right)}。

    **判据用「橙色系」而不是「与背景的差」**：后者会把右上角 HUD 文字、底部投影阴影
    一起算进前景 —— 实测后果是顶端宽度算成 0.000（真值 0.785）、长径比算成 2.694
    （真值 3.178）、蒂盘识别为 0 像素。这三个错误都是同一个根因。

    橙色系判据（`R 够亮` + `R−B 够大` + `R ≥ G`）同时覆盖表皮与浅褐果肉，
    对灰白 HUD、灰阶阴影都不成立，天然排除。
    """
    width, height = image.size
    pixels = image.load()
    rows = {}
    for y in range(height):
        left = -1
        right = -1
        for x in range(width):
            r, g, b = pixels[x, y][:3]
            if r > 110 and r - b > 45 and r >= g:
                if left < 0:
                    left = x
                right = x
        if left >= 0 and right > left:
            rows[y] = (left, right)
    return rows


def stem_region(image, top_row, bottom_row):
    """蒂盘：黄绿色像素（`R≈G`、`B` 明显更低）的行范围与像素数。"""
    width = image.size[0]
    pixels = image.load()
    limit = top_row + max(6, int((bottom_row - top_row) * 0.06))
    count = 0
    min_y = None
    max_y = None
    for y in range(top_row, min(bottom_row, limit) + 1):
        for x in range(width):
            r, g, b = pixels[x, y][:3]
            if abs(r - g) <= STEM_RG_MAX and b < g - STEM_B_GAP and r >= STEM_R_MIN:
                count += 1
                if min_y is None:
                    min_y = y
                max_y = y
    return count, min_y, max_y


def measure(path):
    image = Image.open(path).convert("RGB")
    rows = rows_of(image)
    if not rows:
        print("%s: 没有找到轮廓（背景/判据都不对？）" % path)
        return False

    top = min(rows)
    bottom = max(rows)
    span = bottom - top + 1

    widest_row = max(rows, key=lambda y: rows[y][1] - rows[y][0])
    widest = rows[widest_row][1] - rows[widest_row][0] + 1
    widest_fraction = (widest_row - top) / float(span)

    def width_near(fraction):
        probe_row = top + int(round(span * fraction))
        probe = [y for y in rows if abs(y - probe_row) <= 2]
        return max(rows[y][1] - rows[y][0] + 1 for y in probe) if probe else 0

    probes = [(fraction, label, criterion, width_near(fraction))
              for fraction, label, criterion in WIDTH_PROBES]
    last_rows = [y for y in rows if y >= bottom - max(1, span // 200)]
    last_width = max(rows[y][1] - rows[y][0] + 1 for y in last_rows)

    stem_count, stem_top, stem_bottom = stem_region(image, top, bottom)

    print("%s" % path)
    print("  轮廓行范围      : %d..%d（跨度 %d px）" % (top, bottom, span))
    print("  长径比          : %.3f  [判据 3.10–3.50]" % (span / float(widest)))
    print("  最粗处          : %d px 宽 @ 行 %d（距顶端 %.1f%%）[判据 15%%–28%%]"
          % (widest, widest_row, widest_fraction * 100))
    for fraction, label, criterion, width in probes:
        print("  %s: %d px = %.3f × 最粗处  %s"
              % (label, width, width / float(widest), criterion))
    print("  末端最后 0.5%% 宽: %d px = %.3f × 最粗处（钝口收圆，仅供参考）"
          % (last_width, last_width / float(widest)))
    print("  轮廓占屏高      : %.2f%%  [判据 67%%–73%%]"
          % (span * 100.0 / image.size[1]))
    if stem_count:
        print("  蒂盘黄绿像素    : %d 个，行 %d..%d（轮廓最高行 %d，高出 %d px = 屏高 %.2f%%）"
              % (stem_count, stem_top, stem_bottom, top, stem_bottom - top,
                 (stem_bottom - top) * 100.0 / image.size[1]))
    else:
        print("  蒂盘黄绿像素    : 0 个（顶端没有蒂盘色块）")
    return True


def main(argv):
    paths = argv[1:]
    if not paths:
        print(__doc__)
        return 1
    ok = True
    for path in paths:
        ok = measure(path) and ok
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
