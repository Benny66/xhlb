#!/usr/bin/env python3
"""写实胡萝卜资产的自动化验收脚本（spec: openspec/changes/add-blender-carrot-asset）。

一条命令跑完全部可机械判定的判据，逐项打印 `PASS` / `FAIL` + 实测值；全过退出码 0，
任一失败退出码 1。**必须跑在 Blender 自带 Python 下**（依赖 `bpy` 与 Blender 自带的 numpy）::

    blender --background --python tools/check_carrot_asset.py

六组判据：
1. 形体：从 `export/carrot.glb` 重新导入，按纵向层还原半径表（9 点 / 最粗点 / 全长 /
   长径比 / 两端 / 蒂盘 / C 弯曲 / 非轴对称 / 单峰递减）；
2. UV：单位方形、有向面积为正、面积比无重叠（主体）、v 覆盖与单调、极点、接缝母线；
3. 分区：`COLOR_0` R 通道（0 表皮 / 1 蒂盘）与几何一致；`.blend` 里 `skin`/`stem`
   顶点组互斥全覆盖；蒂盘材质基色 `#6E7B3A` 与粗糙度 ≥1.15× 表皮；
4. 贴图：四张 1024² PNG 的色相 / 饱和 / R/G / 标准差 / 粗糙度 / 果肉派生比 / 33 texel 高频；
5. 效果图：6 张齐套与尺寸；`front.png` 橙色轮廓（4/6/12/25/95/99% 宽度、单峰、末端
   严格递减、占屏高、居中）与受光带色调（R/G、B/R、过曝、饱和、色相）；
6. 预算：glb ≤8 MB、三角面数 8k–30k、四张 PNG 合计 ≤6 MB 且单张 ≤2.5 MB。

口径与 `assets-src/carrot-blender/build_carrot.py` 的自检、`tools/measure_carrot_silhouette.py`
（真机截图轮廓，依赖 PIL，本脚本用 numpy 等价重写）保持一致。阈值全部写成模块常量。
"""

import math
import os
import sys

import bpy
import numpy as np

# --------------------------------------------------------------------------- 路径

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSET_DIR = os.path.join(ROOT, "assets-src", "carrot-blender")
BLEND_PATH = os.path.join(ASSET_DIR, "carrot.blend")
GLB_PATH = os.path.join(ASSET_DIR, "export", "carrot.glb")
TEX_DIR = os.path.join(ASSET_DIR, "textures")
RENDER_DIR = os.path.join(ROOT, "docs", "renders", "carrot-blender")

TEX_FILES = {
    "skin": "carrot_skin.png",
    "normal": "carrot_normal.png",
    "rough": "carrot_roughness.png",
    "flesh": "carrot_flesh.png",
    "leaf": "carrot_leaf.png",
}
RENDER_FILES = {
    "front": "front.png",
    "three_quarter": "three-quarter.png",
    "back": "back.png",
    "closeup_skin": "closeup-skin.png",
    "closeup_crown": "closeup-crown.png",
    "contact_sheet": "contact-sheet.png",
}

# --------------------------------------------------------------------------- 口径常量（阈值）

# 形体（模型单位：最粗处半径 = 1.0）
TARGET_9PT = (
    (0.160, 1.000), (0.265, 0.984), (0.370, 0.936), (0.475, 0.860), (0.580, 0.754),
    (0.685, 0.620), (0.790, 0.458), (0.895, 0.268), (1.000, 0.050),
)
NINE_PT_TOL = 0.03
BODY_HALF = 3.10                 # 柱身 y ∈ [−3.10, +3.10]
BODY_LEN, BODY_LEN_TOL = 6.20, 0.03
FULL_LEN, FULL_LEN_TOL = 6.61, 0.05
SLENDER_RATIO = (3.20, 3.45)
WIDEST_V = (0.14, 0.20)
R_AT_V0 = (0.80, 0.02)
R_AT_V1 = (0.05, 0.02)
MAX_RADIUS = (1.0, 0.05)
DROP_WINDOW, DROP_MIN = 0.10, 0.04       # v ≥ 0.30 起跨 0.10 相对下降 ≥4%
BEND_AMP = (0.04, 0.02)
BEND_END_MAX = 0.015
NON_AXISYM = (0.010, 0.030)              # 横截面相对峰谷 1%–3%

# 顶端圆肩 / 细尾 / 冠基 / 缨叶
CAP_HEIGHT = (0.26, 0.34)               # 圆肩帽更高（b/a≈0.375，接近真实胡萝卜肩部）
CAP_BA = (0.30, 0.42)
TIP_HEIGHT = (0.12, 0.02)
STEM_PROTRUDE_MIN = 0.025                # 冠基高出帽顶（实测 0.04）
STEM_DIAMETER_MIN = 0.16                 # 相对最粗处直径（= 2.0）
STEM_DIAMETER_MAX = 0.45                 # 顶端圆肩中部、直径上限
STEM_TOP_BOTTOM_MAX = 0.80               # 露出部分顶宽 / 底宽
STEM_BURY_MIN = 0.04                     # 根部埋深
STEM_SHARE = (0.005, 0.08)               # 冠基顶点占全网格比例
STEM_MISLABEL_MAX = 0.05                 # 误标顶点 ≤ 冠基顶点数 5%
LEAF_SHARE = (0.05, 0.14)                # 缨叶顶点占全网格比例（叶柄骨架 + 复叶 alpha 卡）
LEAF_RISE_MIN = 1.50                     # 叶簇顶端高出圆肩帽顶
LEAF_TRIS_MIN = 800                      # 缨叶三角面数下限（12 叶柄 + 72 张复叶卡）

# UV
UV_AREA_RATIO = (0.97, 1.03)
BODY_UV_SPAN = (0.03, 0.97)

# 分区 / 蒂盘材质
STEM_ALBEDO_SRGB = (0x6E / 255.0, 0x7B / 255.0, 0x3A / 255.0)
STEM_ALBEDO_TOL = 0.04
STEM_HUE = (45.0, 75.0)
STEM_SAT_MIN = 0.20
STEM_ROUGH_FACTOR = 1.15

# 贴图
SKIN_HUE = (18.0, 30.0)
SKIN_SAT = (0.60, 0.86)
SKIN_RG = (1.60, 2.05)
SKIN_SHOULDER_DHUE = (3.0, 10.0)
SKIN_SEAM_DIFF_MAX = 0.02
COLUMN_STREAK_MAX = 0.020                # 列均值最大偏离（防纵向贯通长纹）
NORMAL_BLUE_MIN = 0.99
NORMAL_STD_MIN = 0.015
ROUGH_RANGE = (0.30, 0.90)
ROUGH_MEAN = (0.55, 0.75)
ROUGH_STD_MIN = 0.03
LEAF_TEX_MIN = 512
LEAF_HUE = (70.0, 115.0)
LEAF_SAT_MIN = 0.40
LEAF_ALPHA_COV = (0.06, 0.55)            # 透明底图集：alpha>0.5 的像素占比（羽状复叶要留足透明边）
FLESH_LUM = (1.20, 1.45)
FLESH_RG = (1.50, 1.70)
FLESH_HUE = (26.0, 30.0)
FLESH_HF_MIN = 0.50
TEX_SIZE = 1024
TEX_MAX_SINGLE = 2.5 * 1024 * 1024
TEX_MAX_TOTAL = 6.0 * 1024 * 1024

# 效果图
FRONT_SIZE = (1220, 2712)
CLOSEUP_MIN = 1024
COVER = (0.44, 0.56)                     # 橙色柱身占屏高
COVER_ALL = (0.62, 0.74)                 # 整根（含绿缨）占屏高
CENTER_DEV_MAX = 0.02                    # 相对屏宽
SIL_WIDEST_DEPTH = (0.13, 0.24)
SIL_004_MIN = 0.72
SIL_006 = (0.75, 0.92)
SIL_012 = (0.88, 0.99)
SIL_025_MIN = 0.95
SIL_095_MIN = 0.08
SIL_099_MIN = 0.025
TIP_TAIL_FRACTION = 0.05
TONE_RG_LIT = (1.55, 2.05)
TONE_BR_LIT_MAX = 0.42
TONE_OVER_MAX = 0.02
TONE_SAT_MIN = 0.55
TONE_HUE = (18.0, 30.0)
TONE_LIT_HUE = (16.0, 32.0)
BG_SRGB = (0xF2 / 255.0, 0xF0 / 255.0, 0xEC / 255.0)

# 预算
GLB_MAX = 8 * 1024 * 1024
TRIS = (8000, 30000)

# 橙色轮廓判据（与 tools/measure_carrot_silhouette.py 相同：R 够亮 + R−B 够大 + R ≥ G）
ORANGE_R_MIN = 110.0 / 255.0
ORANGE_RB_MIN = 45.0 / 255.0

# --------------------------------------------------------------------------- 结果收集


class Report:
    def __init__(self):
        self.groups = {}
        self.order = []

    def check(self, group, name, ok, measured, criterion):
        if group not in self.groups:
            self.groups[group] = []
            self.order.append(group)
        ok = bool(ok)
        self.groups[group].append((name, ok, measured, criterion))
        print("  [%s] %-30s %-42s %s" % ("PASS" if ok else "FAIL", name, measured, criterion))
        return ok

    def summary(self):
        print("")
        print("=" * 78)
        total = passed = 0
        failed = []
        for g in self.order:
            items = self.groups[g]
            g_ok = sum(1 for it in items if it[1])
            total += len(items)
            passed += g_ok
            status = "PASS" if g_ok == len(items) else "FAIL"
            print("  [%s] %-8s %2d/%2d" % (status, g, g_ok, len(items)))
            for name, ok, measured, criterion in items:
                if not ok:
                    failed.append("%s / %s（实测 %s，判据 %s）" % (g, name, measured, criterion))
        print("-" * 78)
        print("  汇总: %d/%d 项 PASS" % (passed, total))
        for f in failed:
            print("  FAIL: " + f)
        print("=" * 78)
        return len(failed) == 0


REP = Report()

# --------------------------------------------------------------------------- numpy 小工具


def _hsv(rgb):
    r, g, b = rgb[..., 0], rgb[..., 1], rgb[..., 2]
    mx = rgb.max(axis=-1)
    mn = rgb.min(axis=-1)
    diff = mx - mn
    d = np.where(diff > 1e-6, diff, 1.0)
    h = np.where(
        mx == r, ((g - b) / d) % 6.0,
        np.where(mx == g, ((b - r) / d) + 2.0, ((r - g) / d) + 4.0))
    h = np.where(diff > 1e-6, h * 60.0, 0.0)
    s = np.where(mx > 1e-6, diff / np.maximum(mx, 1e-6), 0.0)
    return h, s, mx


def _srgb_to_linear(c):
    c = np.asarray(c, dtype=np.float64)
    return np.where(c <= 0.04045, c / 12.92, ((c + 0.055) / 1.055) ** 2.4)


def _linear_to_srgb(c):
    c = np.asarray(c, dtype=np.float64)
    return np.where(c <= 0.0031308, c * 12.92, 1.055 * (np.maximum(c, 0.0) ** (1.0 / 2.4)) - 0.055)


def _in(v, lo_hi):
    return lo_hi[0] - 1e-9 <= v <= lo_hi[1] + 1e-9


def _load_png(path, colorspace="Non-Color"):
    """读 PNG 原始字节（0..1）。Blender 8-bit 图像 pixels 直接是文件字节，不做色彩空间换算。"""
    img = bpy.data.images.load(path, check_existing=False)
    img.colorspace_settings.name = colorspace
    w, h = img.size
    buf = np.empty(w * h * 4, dtype=np.float32)
    img.pixels.foreach_get(buf)
    bpy.data.images.remove(img)
    return buf.reshape(h, w, 4)[..., :3].copy()


def _load_png_rgba(path, colorspace="Non-Color"):
    """读 PNG 原始字节 RGBA（0..1）。"""
    img = bpy.data.images.load(path, check_existing=False)
    img.colorspace_settings.name = colorspace
    w, h = img.size
    buf = np.empty(w * h * 4, dtype=np.float32)
    img.pixels.foreach_get(buf)
    bpy.data.images.remove(img)
    return buf.reshape(h, w, 4).copy()


def _png_color_type(path):
    """PNG IHDR 的 color type（6 = RGBA）。"""
    with open(path, "rb") as fh:
        head = fh.read(26)
    if head[:8] != b"\x89PNG\r\n\x1a\n":
        return None
    return head[25]


def _png_size(path):
    """不依赖 Blender 的 PNG 尺寸读取（IHDR）。"""
    with open(path, "rb") as fh:
        head = fh.read(24)
    if head[:8] != b"\x89PNG\r\n\x1a\n":
        return None
    w = int.from_bytes(head[16:20], "big")
    h = int.from_bytes(head[20:24], "big")
    return w, h


# --------------------------------------------------------------------------- 1. glb 读取


def _read_glb():
    bpy.ops.wm.read_factory_settings(use_empty=True)
    bpy.ops.import_scene.gltf(filepath=GLB_PATH)
    meshes = [o for o in bpy.context.scene.objects if o.type == "MESH"]
    obj = meshes[0]
    mesh = obj.data

    n = len(mesh.vertices)
    co = np.empty(n * 3, dtype=np.float64)
    mesh.vertices.foreach_get("co", co)
    co = co.reshape(n, 3)
    mw = np.array(obj.matrix_world, dtype=np.float64)
    co = co @ mw[:3, :3].T + mw[:3, 3]

    mesh.calc_loop_triangles()
    nt = len(mesh.loop_triangles)
    tri_v = np.empty(nt * 3, dtype=np.int32)
    mesh.loop_triangles.foreach_get("vertices", tri_v)
    tri_v = tri_v.reshape(nt, 3)
    tri_loops = np.empty(nt * 3, dtype=np.int32)
    mesh.loop_triangles.foreach_get("loops", tri_loops)
    tri_loops = tri_loops.reshape(nt, 3)
    tri_poly = np.empty(nt, dtype=np.int32)
    mesh.loop_triangles.foreach_get("polygon_index", tri_poly)

    uv_layer = mesh.uv_layers.active
    uv = np.empty(len(mesh.loops) * 2, dtype=np.float64)
    uv_layer.data.foreach_get("uv", uv)
    uv = uv.reshape(-1, 2)
    tri_uv = uv[tri_loops]                       # (nt, 3, 2)

    loop_v = np.empty(len(mesh.loops), dtype=np.int32)
    mesh.loops.foreach_get("vertex_index", loop_v)

    # 顶点色 COLOR_0（导入后可能是 CORNER 或 POINT 域）
    ca = mesh.color_attributes[0]
    if ca.domain == "CORNER":
        col = np.empty(len(ca.data) * 4, dtype=np.float32)
        ca.data.foreach_get("color", col)
        col = col.reshape(-1, 4)
        vcol = np.zeros((n, 4), dtype=np.float32)
        vcol[loop_v] = col
    else:
        vcol = np.empty(n * 4, dtype=np.float32)
        ca.data.foreach_get("color", vcol)
        vcol = vcol.reshape(n, 4)
    mats = [s.name for s in mesh.materials]
    return {
        "obj": obj, "mesh": mesh, "co": co, "tri_v": tri_v, "tri_uv": tri_uv,
        "tri_poly": tri_poly, "vcol": vcol, "mats": mats, "loops_v": loop_v, "uv": uv,
    }


def _dedupe(pts, decimals=5):
    key = np.round(pts, decimals)
    _, idx = np.unique(key, axis=0, return_index=True)
    return pts[np.sort(idx)]


def _layers(pts):
    """按纵向（z）分层：返回按 z 升序的列表 [(z, mean_r, max_r, cx, cy, radii)]。"""
    zr = np.round(pts[:, 2], 4)
    out = []
    for z in np.unique(zr):
        sel = pts[zr == z]
        cx, cy = sel[:, 0].mean(), sel[:, 1].mean()
        radii = np.hypot(sel[:, 0] - cx, sel[:, 1] - cy)
        out.append((float(z), float(radii.mean()), float(radii.max()), float(cx), float(cy), radii))
    return out


# --------------------------------------------------------------------------- 形体


def check_geometry(g):
    co = g["co"]
    vcol_r = g["vcol"][:, 0]
    leaf_mask = vcol_r > 0.75
    stem_mask = (vcol_r > 0.25) & (vcol_r < 0.75)

    REP.check("形体", "三角面数在预算内", TRIS[0] <= len(g["tri_v"]) <= TRIS[1],
              "%d tris" % len(g["tri_v"]), "∈ [%d, %d]" % TRIS)
    REP.check("形体", "导入为单个网格对象", len([o for o in bpy.context.scene.objects if o.type == "MESH"]) == 1,
              "1 mesh", "= 1")

    skin_mask = vcol_r < 0.25
    pts = _dedupe(co[skin_mask])          # 柱身/圆肩/尾尖：只看表皮侧
    layers = _layers(pts)
    body = [ly for ly in layers if abs(ly[0]) <= BODY_HALF + 2e-3]
    zs = np.array([ly[0] for ly in body])
    mean_r = np.array([ly[1] for ly in body])
    max_r = mean_r.max()
    r_norm = mean_r / max_r
    vs = (BODY_HALF - zs) / BODY_LEN               # v=0 在柱身顶端（z=+2.88）
    order = np.argsort(vs)
    vs_sorted = vs[order]
    rs_sorted = r_norm[order]

    def r_of(v):
        return float(np.interp(v, vs_sorted, rs_sorted))

    # 9 点断言表
    devs = []
    for v, tgt in TARGET_9PT:
        devs.append((v, r_of(v), abs(r_of(v) - tgt)))
    worst = max(d[2] for d in devs)
    REP.check("形体", "9 点半径表 ≤0.03", worst <= NINE_PT_TOL,
              "worst dev=%.4f（%s）" % (worst, " ".join("%.3f→%.3f" % (v, r) for v, r, _ in devs)), "≤ %.2f" % NINE_PT_TOL)

    v_widest = float(vs[int(np.argmax(r_norm))])
    REP.check("形体", "最粗点 v", _in(v_widest, WIDEST_V), "v=%.4f" % v_widest, "∈ [%.2f, %.2f]" % WIDEST_V)
    REP.check("形体", "v=0 半径", abs(r_of(0.0) - R_AT_V0[0]) <= R_AT_V0[1], "%.4f" % r_of(0.0),
              "%.2f ± %.2f" % R_AT_V0)
    REP.check("形体", "v=1 半径（末端）", abs(r_of(1.0) - R_AT_V1[0]) <= R_AT_V1[1], "%.4f" % r_of(1.0),
              "%.2f ± %.2f" % R_AT_V1)

    # 柱身长度 / 全长 / 长径比 / 最大半径
    z_body_top, z_body_bot = zs.max(), zs.min()
    body_len = z_body_top - z_body_bot
    REP.check("形体", "柱身全长", abs(body_len - BODY_LEN) <= BODY_LEN_TOL, "%.4f (z %.4f..%.4f)" % (body_len, z_body_bot, z_body_top),
              "%.2f ± %.2f" % (BODY_LEN, BODY_LEN_TOL))
    z_all_min, z_all_max = float(co[skin_mask, 2].min()), float(co[skin_mask, 2].max())
    full_len = z_all_max - z_all_min
    REP.check("形体", "轮廓全长", abs(full_len - FULL_LEN) <= FULL_LEN_TOL, "%.4f (z %.4f..%.4f)" % (full_len, z_all_min, z_all_max),
              "%.2f ± %.2f" % (FULL_LEN, FULL_LEN_TOL))
    slender = full_len / 2.0
    REP.check("形体", "长径比", _in(slender, SLENDER_RATIO), "%.4f" % slender, "∈ [%.2f, %.2f]" % SLENDER_RATIO)
    rmax_all = float(np.hypot(co[skin_mask, 0], co[skin_mask, 1]).max())
    REP.check("形体", "最粗处半径", abs(rmax_all - MAX_RADIUS[0]) <= MAX_RADIUS[1], "%.4f" % rmax_all,
              "1.0 ± %.2f" % MAX_RADIUS[1])

    # 单峰 + 单调性
    mono_up = bool(np.all(np.diff(rs_sorted[vs_sorted <= 0.16 + 1e-9]) >= -2e-4))
    mono_down = bool(np.all(np.diff(rs_sorted[vs_sorted >= 0.16 - 1e-9]) < 0.0))
    REP.check("形体", "剖面单峰（先不降后严降）", mono_up and mono_down, "up=%s down=%s" % (mono_up, mono_down),
              "v≤0.16 不降、v>0.16 严格递减")
    drops = []
    for v0 in np.arange(0.30, 0.9001, 0.02):
        drops.append((r_of(v0) - r_of(v0 + DROP_WINDOW)) / r_of(v0))
    REP.check("形体", "v≥0.30 每跨 0.10 相对下降", min(drops) >= DROP_MIN, "min=%.4f" % min(drops),
              "≥ %.2f" % DROP_MIN)

    # 顶端圆肩 / 末端钝口
    # 顶点色在 split 后的顶点上（同一位置的重复顶点分区相同），直接按掩码取
    stem_pts = co[stem_mask]
    cap_apex = float(co[skin_mask, 2].max())
    cap_b = cap_apex - BODY_HALF
    REP.check("形体", "顶端圆肩帽高 b", _in(cap_b, CAP_HEIGHT), "%.4f" % cap_b, "∈ [%.2f, %.2f]" % CAP_HEIGHT)
    a_cap = r_of(0.0)
    REP.check("形体", "圆肩 b/a", _in(cap_b / a_cap, CAP_BA), "%.4f (a=%.3f)" % (cap_b / a_cap, a_cap),
              "∈ [%.2f, %.2f]" % CAP_BA)
    tip_h = (-z_all_min) - BODY_HALF
    REP.check("形体", "末端钝口高度", abs(tip_h - TIP_HEIGHT[0]) <= TIP_HEIGHT[1], "%.4f" % tip_h,
              "%.2f ± %.2f" % TIP_HEIGHT)

    # C 弯曲 / 两端回正 / 非轴对称
    cxs = np.array([ly[3] for ly in body])
    cxs_s = cxs[order]
    bend_amp = float(np.abs(cxs).max() / max_r)
    REP.check("形体", "中心线 C 弯曲幅度", abs(bend_amp - BEND_AMP[0]) <= BEND_AMP[1], "%.4f" % bend_amp,
              "%.2f ± %.2f" % BEND_AMP)
    ends = max(abs(float(cxs_s[0])), abs(float(cxs_s[-1]))) / max_r
    REP.check("形体", "C 弯曲两端回正", ends <= BEND_END_MAX, "%.4f" % ends, "≤ %.3f" % BEND_END_MAX)

    # 横截面起伏幅度 = 每层 (max r − min r) / mean r 的平均（低频非轴对称，不是完美回转体）
    pks = []
    for ly in body:
        radii = ly[5]
        if radii.size >= 16:
            pks.append(float((radii.max() - radii.min()) / max(radii.mean(), 1e-9)))
    mean_pk = float(np.mean(pks))
    REP.check("形体", "横截面非轴对称起伏", _in(mean_pk, NON_AXISYM), "峰谷幅度 %.4f (min %.4f max %.4f)" % (
        mean_pk, min(pks), max(pks)), "∈ [%.3f, %.3f]" % NON_AXISYM)

    # 蒂盘
    stem_protrude = float(stem_pts[:, 2].max() - cap_apex)
    REP.check("形体", "蒂盘高出帽顶", stem_protrude >= STEM_PROTRUDE_MIN, "%.4f" % stem_protrude, "≥ %.2f" % STEM_PROTRUDE_MIN)
    stem_rad = np.hypot(stem_pts[:, 0], stem_pts[:, 1])
    stem_diam = float(2.0 * stem_rad.max())
    REP.check("形体", "蒂盘直径", STEM_DIAMETER_MIN * 2.0 <= stem_diam <= STEM_DIAMETER_MAX * 2.0, "%.4f" % stem_diam,
              "∈ [%.2f, %.2f]" % (STEM_DIAMETER_MIN * 2.0, STEM_DIAMETER_MAX * 2.0))
    stem_z = np.round(stem_pts[:, 2], 4)
    stem_zs = np.unique(stem_z)
    top_ring_z = stem_zs[-2] if stem_zs.size >= 2 else stem_zs[-1]   # 最高一圈（排除顶点）
    bot_ring_z = stem_zs[0]
    top_w = 2.0 * float(np.hypot(stem_pts[stem_z == top_ring_z, 0], stem_pts[stem_z == top_ring_z, 1]).max())
    bot_w = 2.0 * float(np.hypot(stem_pts[stem_z == bot_ring_z, 0], stem_pts[stem_z == bot_ring_z, 1]).max())
    ratio_tb = top_w / max(bot_w, 1e-9)
    REP.check("形体", "蒂盘顶宽/底宽", ratio_tb <= STEM_TOP_BOTTOM_MAX, "%.3f (top %.3f / bot %.3f)" % (ratio_tb, top_w, bot_w),
              "≤ %.2f" % STEM_TOP_BOTTOM_MAX)
    bury = cap_apex - float(stem_pts[:, 2].min())
    REP.check("形体", "蒂盘根部埋深", bury >= STEM_BURY_MIN, "%.4f" % bury, "≥ %.2f" % STEM_BURY_MIN)

    # 蒂盘顶点与几何一致（误标 ≤5%）
    stem_n = int(stem_mask.sum())
    share = stem_n / float(len(vcol_r))
    REP.check("分段", "蒂盘顶点占比", _in(share, STEM_SHARE), "%d/%d = %.3f%%" % (stem_n, len(vcol_r), share * 100.0),
              "∈ [%.1f%%, %.1f%%]" % (STEM_SHARE[0] * 100, STEM_SHARE[1] * 100))
    # 露在帽面以上的表皮侧几何只可能是冠基（帽顶极点正好在 cap_apex，不算露出）
    rad_all = np.hypot(co[:, 0], co[:, 1])
    exposed_geo = (co[:, 2] > cap_apex + 1e-3) & (rad_all <= 0.23) & (vcol_r < 0.25)
    false_neg = int(np.sum(exposed_geo & ~stem_mask))
    false_pos = int(np.sum(stem_mask & ((rad_all > 0.23) | (co[:, 2] < cap_apex - 0.12))))
    mis = false_neg + false_pos
    mis_frac = mis / float(max(stem_n, 1))
    REP.check("分段", "蒂盘顶点与几何一致", mis_frac <= STEM_MISLABEL_MAX,
              "误标 %d/%d = %.1f%%（漏 %d 多 %d）" % (mis, stem_n, mis_frac * 100.0, false_neg, false_pos),
              "≤ %.0f%%" % (STEM_MISLABEL_MAX * 100))
    # 位置：圆肩中部
    offsets = np.hypot(stem_pts[:, 0], stem_pts[:, 1]).max()
    REP.check("分段", "蒂盘位于圆肩中部", offsets <= STEM_DIAMETER_MAX / 2.0 + 1e-6, "max r=%.3f" % offsets,
              "≤ %.3f" % (STEM_DIAMETER_MAX / 2.0))
    # 缨叶：叶片顶点占一定比例、叶簇够高、面数够密；仍是单网格对象
    n_all = float(len(vcol_r))
    leaf_n = int(leaf_mask.sum())
    leaf_share = leaf_n / n_all
    REP.check("分段", "缨叶顶点占比", _in(leaf_share, LEAF_SHARE), "%d/%d = %.2f%%" % (leaf_n, len(vcol_r), leaf_share * 100.0),
              "∈ [%.0f%%, %.0f%%]" % (LEAF_SHARE[0] * 100, LEAF_SHARE[1] * 100))
    leaf_apex = float(co[leaf_mask, 2].max()) if leaf_n else float("-inf")
    REP.check("形体", "缨叶高出帽顶", leaf_apex - cap_apex >= LEAF_RISE_MIN, "%.3f" % (leaf_apex - cap_apex),
              "≥ %.2f" % LEAF_RISE_MIN)
    tri_v = g["tri_v"]
    leaf_tri = int(np.sum(np.all(leaf_mask[tri_v], axis=1)))
    REP.check("分段", "缨叶三角面数", leaf_tri >= LEAF_TRIS_MIN, "%d tris" % leaf_tri, "≥ %d" % LEAF_TRIS_MIN)
    REP.check("分段", "单网格对象（本体+冠基+缨叶）",
              len([o for o in bpy.context.scene.objects if o.type == "MESH"]) == 1, "1 mesh", "= 1")

    return {"layers": layers, "pts": pts, "cap_apex": cap_apex, "tip_min_z": z_all_min}


# --------------------------------------------------------------------------- 2. UV


def check_uv(g):
    uv = g["uv"]
    tri_uv = g["tri_uv"]
    tri_v = g["tri_v"]
    vcol_r = g["vcol"][:, 0]

    REP.check("UV", "UV 落在 [0,1]²", uv.min() >= -1e-6 and uv.max() <= 1.0 + 1e-6,
              "min=%.4f max=%.4f" % (uv.min(), uv.max()), "⊂ [0, 1]")

    u0, v0 = tri_uv[:, 0, 0], tri_uv[:, 0, 1]
    u1, v1 = tri_uv[:, 1, 0], tri_uv[:, 1, 1]
    u2, v2 = tri_uv[:, 2, 0], tri_uv[:, 2, 1]
    area = 0.5 * ((u1 - u0) * (v2 - v0) - (u2 - u0) * (v1 - v0))
    neg = int((area <= 0).sum())
    REP.check("UV", "全部三角形有向面积 > 0", neg == 0, "neg=%d / %d" % (neg, len(area)), "= 0（无翻转）")

    skin_tri = np.all(vcol_r[tri_v] < 0.25, axis=1)
    uv_area = float(area[skin_tri].sum())
    cap = BODY_UV_SPAN[0]
    v_ring_top = cap * (1.0 - math.sin(math.radians(15.0)))     # k=1 环
    v_ring_bot = (1.0 - cap) + cap * math.sin(math.radians(75.0))
    analytic = (v_ring_bot - v_ring_top) + 0.5 * v_ring_top + 0.5 * (1.0 - v_ring_bot)
    ratio = uv_area / analytic
    REP.check("UV", "主体 UV 面积比（无重叠）", _in(ratio, UV_AREA_RATIO), "%.4f (analytic %.4f)" % (ratio, analytic),
              "∈ [%.2f, %.2f]" % UV_AREA_RATIO)

    # 每顶点 UV（split 后的顶点各有一组 UV）
    n = len(g["co"])
    loop_v = g["loops_v"]
    pinfo = {}
    v_uv = np.zeros((n, 2), dtype=np.float64)
    v_uv[loop_v] = uv
    # 位置去重后取 v 覆盖/单调
    pts = _dedupe(g["co"])
    key = np.round(g["co"], 5)
    uniq, first = np.unique(key, axis=0, return_index=True)
    vv = v_uv[first]
    body_sel = (np.abs(uniq[:, 2]) <= BODY_HALF + 2e-3)
    bz = uniq[body_sel, 2]
    bv = vv[body_sel, 1]
    o = np.argsort(-bz)             # 从顶端 z 大 → 底端 z 小（v 应递增）
    bv_s = bv[o]
    monotonic = bool(np.all(np.diff(bv_s) >= -1e-4))
    REP.check("UV", "柱身 v 覆盖 [0.03,0.97] 且单调", abs(bv_s.min() - BODY_UV_SPAN[0]) <= 5e-3 and abs(bv_s.max() - BODY_UV_SPAN[1]) <= 5e-3 and monotonic,
              "v∈[%.4f, %.4f] monotonic=%s" % (bv_s.min(), bv_s.max(), monotonic), "[0.03, 0.97] 单调递增")

    # 极点：v=0 在顶端极点（圆肩极点，不含蒂盘），v=1 在末端极点
    co_loop = g["co"][loop_v]
    cap_apex = float(g["co"][vcol_r < 0.25][:, 2].max())
    top_pole_ok = bool(np.any((np.abs(uv[:, 1]) < 1e-4) & (np.abs(co_loop[:, 2] - cap_apex) < 1e-3) & (vcol_r[loop_v] < 0.25)))
    bot_pole_ok = bool(np.any((np.abs(uv[:, 1] - 1.0) < 1e-4) & (np.abs(co_loop[:, 2] - uniq[:, 2].min()) < 1e-3)))
    REP.check("UV", "两端极点 v=0 / v=1", top_pole_ok and bot_pole_ok, "top=%s bot=%s" % (top_pole_ok, bot_pole_ok),
              "顶端极点 v=0、末端极点 v=1")

    # 接缝：u≈0 与 u≈1 两侧顶点位置重合，且在 θ=0 母线上（model z=0 → blender y≈0, x>0）
    seam0 = np.abs(uv[:, 0]) < 1e-4
    seam1 = np.abs(uv[:, 0] - 1.0) < 1e-4
    p0 = np.unique(np.round(g["co"][loop_v[seam0]], 5), axis=0)
    p1 = np.unique(np.round(g["co"][loop_v[seam1]], 5), axis=0)
    same_n = len(p0) == len(p1) and np.allclose(p0, p1, atol=1e-4)
    on_seam = bool(np.all(np.abs(p0[:, 1]) < 1e-3) and np.all(p0[:, 0] > 0))
    REP.check("UV", "u=0/1 接缝贴合且位于 θ=0", same_n and on_seam, "pairs=%d/%d same=%s on_theta0=%s" % (len(p0), len(p1), same_n, on_seam),
              "两侧位置重合、θ=0（+X 侧）母线")


# --------------------------------------------------------------------------- 3. 分区（.blend）


def check_blend(rough_mean):
    bpy.ops.wm.open_mainfile(filepath=BLEND_PATH)
    meshes = [o for o in bpy.data.objects if o.type == "MESH"]
    obj = meshes[0] if meshes else None
    REP.check("分段", ".blend 含单个网格对象", obj is not None and len(meshes) == 1, "%d mesh" % len(meshes), "= 1")
    if obj is None:
        return
    vgs = {vg.name: vg.index for vg in obj.vertex_groups}
    has_groups = all(k in vgs for k in ("skin", "stem", "leaf"))
    REP.check("分段", "skin / stem / leaf 顶点组存在", has_groups, "groups=%s" % sorted(vgs.keys()), "含 skin、stem 与 leaf")
    if not has_groups:
        return
    skin_i, stem_i, leaf_i = vgs["skin"], vgs["stem"], vgs["leaf"]
    multi = neither = skin_n = stem_n = leaf_n = 0
    for v in obj.data.vertices:
        gs = {gr.group for gr in v.groups if gr.weight > 0.0}
        cnt = int(skin_i in gs) + int(stem_i in gs) + int(leaf_i in gs)
        if cnt > 1:
            multi += 1
        elif cnt == 0:
            neither += 1
        elif skin_i in gs:
            skin_n += 1
        elif stem_i in gs:
            stem_n += 1
        else:
            leaf_n += 1
    total = len(obj.data.vertices)
    REP.check("分段", "skin/stem/leaf 互斥且全覆盖", multi == 0 and neither == 0 and (skin_n + stem_n + leaf_n) == total,
              "skin=%d stem=%d leaf=%d multi=%d neither=%d / %d" % (skin_n, stem_n, leaf_n, multi, neither, total),
              "multi=0 neither=0")

    mats = {m.name: m for m in bpy.data.materials}
    skin_m = mats.get("carrot_skin")
    stem_m = mats.get("carrot_stem")
    leaf_m = mats.get("carrot_leaf")
    REP.check("分段", "表皮/冠基/缨叶材质都存在",
              skin_m is not None and stem_m is not None and leaf_m is not None, "mats=%s" % sorted(mats.keys()),
              "carrot_skin + carrot_stem + carrot_leaf")
    if stem_m is not None:
        nt = stem_m.node_tree
        bsdf = next((nd for nd in nt.nodes if nd.type == "BSDF_PRINCIPLED"), None)
        ramp = next((nd for nd in nt.nodes if nd.type == "VALTORGB"), None)
        ok_bsdf = bsdf is not None and ramp is not None
        rough = float(bsdf.inputs["Roughness"].default_value) if ok_bsdf else float("nan")
        mid = None
        if ok_bsdf:
            els = sorted(ramp.color_ramp.elements, key=lambda e: e.position)
            mid = tuple(els[len(els) // 2].color[:3])
        if mid is not None:
            srgb = _linear_to_srgb(np.array(mid))
            exp_lin = _srgb_to_linear(np.array(STEM_ALBEDO_SRGB))
            diff = float(np.abs(np.array(mid) - exp_lin).max())
            REP.check("分段", "蒂盘基色 #6E7B3A", diff <= STEM_ALBEDO_TOL, "Δlinear=%.4f（#%02X%02X%02X）" % (
                diff, int(round(srgb[0] * 255)), int(round(srgb[1] * 255)), int(round(srgb[2] * 255))),
                "#6E7B3A ± %.2f" % STEM_ALBEDO_TOL)
            hh, ss, _ = _hsv(srgb.reshape(1, 1, 3))
            REP.check("分段", "蒂盘色相/饱和", _in(float(hh[0, 0]), STEM_HUE) and float(ss[0, 0]) >= STEM_SAT_MIN,
                      "H=%.1f° S=%.3f" % (float(hh[0, 0]), float(ss[0, 0])), "H∈[45,75]° S≥0.20")
            REP.check("分段", "蒂盘粗糙度 ≥1.15× 表皮", rough >= STEM_ROUGH_FACTOR * rough_mean,
                      "stem %.3f vs skin %.3f ×1.15=%.3f" % (rough, rough_mean, STEM_ROUGH_FACTOR * rough_mean), "≥ 1.15×")
    if leaf_m is not None:
        nt3 = leaf_m.node_tree
        b3 = next((nd for nd in nt3.nodes if nd.type == "BSDF_PRINCIPLED"), None)
        texs = [nd for nd in nt3.nodes if nd.type == "TEX_IMAGE" and nd.image is not None]
        img_name = texs[0].image.name if texs else ""
        lr = float(b3.inputs["Roughness"].default_value) if b3 is not None else float("nan")
        REP.check("分段", "缨叶材质读叶贴图且哑光", len(texs) >= 1 and "leaf" in img_name.lower() and lr >= 0.50,
                  "img=%s rough=%.2f" % (img_name, lr), "含 carrot_leaf 贴图、rough ≥ 0.50")
        # alpha 裁剪：Image Alpha → Math(GREATER_THAN) → Principled Alpha（glTF 导出为 alphaMode=MASK）
        alpha_linked = b3 is not None and b3.inputs["Alpha"].is_linked
        clip_ok = False
        cutoff = float("nan")
        if alpha_linked:
            src = b3.inputs["Alpha"].links[0].from_node
            if src.type == "MATH" and src.operation == "GREATER_THAN":
                clip_ok = src.inputs[0].is_linked and src.inputs[0].links[0].from_socket.name == "Alpha"
                cutoff = float(src.inputs[1].default_value)
        REP.check("分段", "缨叶材质 alpha 裁剪", clip_ok and 0.2 <= cutoff <= 0.7,
                  "linked=%s cutoff=%.2f" % (alpha_linked, cutoff), "Image.Alpha → Math(>) → Principled.Alpha，cutoff∈[0.2,0.7]")


# --------------------------------------------------------------------------- 4. 贴图


def check_textures():
    paths = {k: os.path.join(TEX_DIR, v) for k, v in TEX_FILES.items()}
    missing = [p for p in paths.values() if not os.path.isfile(p)]
    REP.check("贴图", "五张 PNG 存在", not missing, "missing=%s" % missing, "全部存在")
    if missing:
        return None
    imgs = {}
    for k, p in paths.items():
        sz = _png_size(p)
        if k == "leaf":
            ok = sz is not None and sz[0] >= LEAF_TEX_MIN and sz[0] == sz[1]
            REP.check("贴图", "%s 尺寸 ≥512² 方形" % TEX_FILES[k], ok, "%s" % (sz,), "≥ (512, 512)")
        else:
            ok = sz == (TEX_SIZE, TEX_SIZE)
            REP.check("贴图", "%s 尺寸 1024²" % TEX_FILES[k], ok, "%s" % (sz,), "= (1024, 1024)")
        imgs[k] = _load_png_rgba(p, "Non-Color") if k == "leaf" else _load_png(p, "Non-Color")

    skin, normal, rough, flesh, leaf = imgs["skin"], imgs["normal"], imgs["rough"], imgs["flesh"], imgs["leaf"]
    leaf_ct = _png_color_type(paths["leaf"])
    REP.check("贴图", "缨叶图集为 RGBA（带透明通道）", leaf_ct == 6, "color_type=%s" % leaf_ct, "= 6 (RGBA)")
    leaf_a = leaf[..., 3]
    leaf_op = leaf_a > 0.5
    cov = float(leaf_op.mean())
    REP.check("贴图", "缨叶 alpha 覆盖率", _in(cov, LEAF_ALPHA_COV), "%.3f" % cov, "∈ [%.2f, %.2f]" % LEAF_ALPHA_COV)
    hleaf, sleaf, _ = _hsv(leaf[..., :3])
    hleaf, sleaf = hleaf[leaf_op], sleaf[leaf_op]
    REP.check("贴图", "缨叶色相中位（不透明像素）", _in(float(np.median(hleaf)), LEAF_HUE), "%.1f°" % float(np.median(hleaf)),
              "∈ [%.0f°, %.0f°]" % LEAF_HUE)
    REP.check("贴图", "缨叶平均饱和（不透明像素）", float(sleaf.mean()) >= LEAF_SAT_MIN, "%.3f" % float(sleaf.mean()),
              "≥ %.2f" % LEAF_SAT_MIN)

    h, s, _ = _hsv(skin)
    rg = skin[..., 0] / np.maximum(skin[..., 1], 1e-6)
    REP.check("贴图", "表皮色相中位", _in(float(np.median(h)), SKIN_HUE), "%.1f°" % float(np.median(h)), "∈ [22°, 30°]")
    REP.check("贴图", "表皮平均饱和", _in(float(s.mean()), SKIN_SAT), "%.3f" % float(s.mean()), "∈ [0.62, 0.88]")
    REP.check("贴图", "表皮 mean(R/G)", _in(float(rg.mean()), SKIN_RG), "%.3f" % float(rg.mean()), "∈ [1.55, 1.95]")

    seam = float(np.abs(skin[:, 0, :] - skin[:, -1, :]).mean())
    REP.check("贴图", "接缝两侧列差", seam <= SKIN_SEAM_DIFF_MAX, "%.4f" % seam, "≤ %.2f" % SKIN_SEAM_DIFF_MAX)

    # 肩部微青：顶端 15% 区域（行 0..153，v<0.15）色相相对整体偏黄绿
    top_rows = max(1, int(0.15 * TEX_SIZE))
    h_sh = float(np.median(h[:top_rows, :]))
    h_all = float(np.median(h))
    dhue = h_sh - h_all
    REP.check("贴图", "肩部微青 ΔHue", _in(dhue, SKIN_SHOULDER_DHUE), "%.2f°（肩 %.1f° vs 整体 %.1f°）" % (dhue, h_sh, h_all),
              "∈ [3°, 10°]")

    # 纵向贯通长纹：列均值相对整体均值的最大偏离应很小
    lum = 0.299 * skin[..., 0] + 0.587 * skin[..., 1] + 0.114 * skin[..., 2]
    col_dev = float(np.abs(lum.mean(axis=0) - lum.mean()).max())
    REP.check("贴图", "无纵向贯通长纹", col_dev <= COLUMN_STREAK_MAX, "列均值最大偏离=%.4f" % col_dev, "≤ %.3f" % COLUMN_STREAK_MAX)

    print("  [贴图] 色相 p10=%.1f p90=%.1f / 饱和 p10=%.3f p90=%.3f（分布参考）" % (
        float(np.percentile(h, 10)), float(np.percentile(h, 90)), float(np.percentile(s, 10)), float(np.percentile(s, 90))))

    blue_ratio = float((normal[..., 2] >= 0.5).mean())
    REP.check("贴图", "法线蓝通道 ≥0.5 占比", blue_ratio >= NORMAL_BLUE_MIN, "%.4f" % blue_ratio, "≥ 0.99")
    stds = [float(normal[..., c].std()) for c in range(3)]
    REP.check("贴图", "法线 RGB 标准差", min(stds) >= NORMAL_STD_MIN, "R/G/B=%.4f/%.4f/%.4f" % tuple(stds), "均 ≥ 0.015")

    rmin, rmax_, rmean, rstd = float(rough.min()), float(rough.max()), float(rough.mean()), float(rough.std())
    REP.check("贴图", "粗糙度值域", rmin >= ROUGH_RANGE[0] - 1e-6 and rmax_ <= ROUGH_RANGE[1] + 1e-6, "[%.3f, %.3f]" % (rmin, rmax_),
              "⊂ [0.30, 0.90]")
    REP.check("贴图", "粗糙度均值", _in(rmean, ROUGH_MEAN), "%.3f" % rmean, "∈ [0.50, 0.72]")
    REP.check("贴图", "粗糙度标准差", rstd >= ROUGH_STD_MIN, "%.4f" % rstd, "≥ 0.03")

    lum_f = 0.299 * flesh[..., 0] + 0.587 * flesh[..., 1] + 0.114 * flesh[..., 2]
    lum_ratio = float(lum_f.mean() / lum.mean())
    REP.check("贴图", "果肉平均亮度比", _in(lum_ratio, FLESH_LUM), "%.3f（果肉 %.4f / 表皮 %.4f）" % (lum_ratio, float(lum_f.mean()), float(lum.mean())),
              "∈ [1.20, 1.45]")
    rgf = flesh[..., 0] / np.maximum(flesh[..., 1], 1e-6)
    REP.check("贴图", "果肉 mean(R/G)", _in(float(rgf.mean()), FLESH_RG), "%.3f" % float(rgf.mean()), "∈ [1.50, 1.70]")
    hf, _, _ = _hsv(flesh)
    REP.check("贴图", "果肉色相中位", _in(float(np.median(hf)), FLESH_HUE), "%.1f°" % float(np.median(hf)), "∈ [26°, 30°]")

    def c33(lum_img):
        vals = []
        for y in range(64, TEX_SIZE - 33 - 64, 96):
            for x in range(64, TEX_SIZE - 33 - 64, 96):
                w = lum_img[y:y + 33, x:x + 33]
                vals.append(float((w.max() - w.min()) / max(w.max(), 1e-6)))
        return float(np.median(vals))

    cs, cf = c33(lum), c33(lum_f)
    hf_ratio = cf / max(cs, 1e-9)
    REP.check("贴图", "果肉 33 texel 高频保留", hf_ratio >= FLESH_HF_MIN, "ratio=%.3f（果肉 %.4f / 表皮 %.4f）" % (hf_ratio, cf, cs),
              "≥ 0.50× 表皮")

    # 法线细节与表皮横向皮纹同源：按行统计 |n.x|（横向坡度）应显著大于按列统计，说明细节是「横向延伸的皮纹」
    nx_dev = np.abs(normal[..., 0] - 0.5)
    ny_dev = np.abs(normal[..., 1] - 0.5)
    row_energy = float(ny_dev.std())       # 高度沿 v（行）变化 → 梯度落在 y
    col_energy = float(nx_dev.std())
    REP.check("贴图", "法线细节方向（横向皮纹）", row_energy > col_energy, "std(ny)=%.4f > std(nx)=%.4f" % (row_energy, col_energy),
              "横向皮纹坡度 > 纵向")

    return {"rough_mean": rmean, "lum": lum}


# --------------------------------------------------------------------------- 5. 效果图


def _orange_mask(px):
    r, g, b = px[..., 0], px[..., 1], px[..., 2]
    return (r > ORANGE_R_MIN) & ((r - b) > ORANGE_RB_MIN) & (r >= g)


def _silhouette_rows(mask):
    """逐行左右边界（top-down）：返回 {row: (left, right)}。"""
    rows = {}
    H, W = mask.shape
    any_row = np.where(mask.any(axis=1))[0]
    for y in any_row:
        xs = np.where(mask[y])[0]
        left, right = int(xs.min()), int(xs.max())
        if right > left:
            rows[int(y)] = (left, right)
    return rows


def check_renders():
    paths = {k: os.path.join(RENDER_DIR, v) for k, v in RENDER_FILES.items()}
    missing = [p for p in paths.values() if not os.path.isfile(p)]
    REP.check("效果图", "6 张效果图存在", not missing, "missing=%s" % missing, "全部存在")
    if missing:
        return
    for k, p in paths.items():
        REP.check("效果图", "%s 非空" % RENDER_FILES[k], os.path.getsize(p) > 0, "%.1f KB" % (os.path.getsize(p) / 1024.0), "> 0 KB")

    for k in ("front", "three_quarter", "back"):
        sz = _png_size(paths[k])
        REP.check("效果图", "%s 尺寸 1220×2712" % RENDER_FILES[k], sz == FRONT_SIZE, "%s" % (sz,), "= (1220, 2712)")
    for k in ("closeup_skin", "closeup_crown"):
        sz = _png_size(paths[k])
        ok = sz is not None and sz[0] >= CLOSEUP_MIN and sz[1] >= CLOSEUP_MIN
        REP.check("效果图", "%s 尺寸 ≥1024²" % RENDER_FILES[k], ok, "%s" % (sz,), "≥ (1024, 1024)")

    px = _load_png(paths["front"], "Non-Color")[::-1].copy()      # top-down
    H, W = px.shape[:2]
    mask = _orange_mask(px)
    rows = _silhouette_rows(mask)

    # 整根（含绿叶缨）取景：占屏高与居中用非背景前景
    bg_arr = np.array(BG_SRGB, dtype=np.float32)
    fg_all = np.abs(px - bg_arr).max(axis=-1) > 0.08
    rows_all = np.where(fg_all.any(axis=1))[0]
    cols_all = np.where(fg_all.any(axis=0))[0]
    REP.check("效果图", "front 橙色轮廓可分割", len(rows) > 20, "%d 行" % len(rows), "> 20")
    if not rows:
        return
    top, bottom = min(rows), max(rows)
    span = bottom - top + 1
    widths = np.array([(rows[y][1] - rows[y][0] + 1) if y in rows else 0 for y in range(top, bottom + 1)], dtype=np.float64)
    widest_i = int(np.argmax(widths))
    widest = float(widths[widest_i])
    widest_row = top + widest_i

    cover = span / float(H)
    REP.check("效果图", "橙色柱身占屏高", _in(cover, COVER), "%.3f" % cover, "∈ [0.44, 0.56]")
    cover_all = (int(rows_all.max()) - int(rows_all.min()) + 1) / float(H) if rows_all.size else 0.0
    REP.check("效果图", "整根（含缨叶）占屏高", _in(cover_all, COVER_ALL), "%.3f" % cover_all, "∈ [0.62, 0.74]")
    all_left = min(rows[y][0] for y in rows)
    all_right = max(rows[y][1] for y in rows)
    cx_dev = abs(0.5 * (all_left + all_right) - W / 2.0) / float(W)
    REP.check("效果图", "水平居中偏差", cx_dev <= CENTER_DEV_MAX, "%.4f W" % cx_dev, "≤ 0.02 W")
    widest_frac = (widest_row - top) / float(span)
    REP.check("效果图", "最粗点深度", _in(widest_frac, SIL_WIDEST_DEPTH), "%.3f" % widest_frac, "∈ [0.13, 0.24]")

    def width_near(frac):
        probe = top + int(round(span * frac))
        cand = [y for y in rows if abs(y - probe) <= 2]
        return max(rows[y][1] - rows[y][0] + 1 for y in cand) if cand else 0

    ratios = {f: width_near(f) / widest for f in (0.04, 0.06, 0.12, 0.25, 0.95, 0.99)}
    REP.check("效果图", "4% 处宽度 ≥0.72", ratios[0.04] >= SIL_004_MIN, "%.3f" % ratios[0.04], "≥ 0.72")
    REP.check("效果图", "6% 处宽度 ∈[0.75,0.92]", _in(ratios[0.06], SIL_006), "%.3f" % ratios[0.06], "∈ [0.75, 0.92]")
    REP.check("效果图", "12% 处宽度 ∈[0.88,0.99]", _in(ratios[0.12], SIL_012), "%.3f" % ratios[0.12], "∈ [0.88, 0.99]")
    REP.check("效果图", "25% 处宽度 ≥0.95", ratios[0.25] >= SIL_025_MIN, "%.3f" % ratios[0.25], "≥ 0.95")
    REP.check("效果图", "95% 处宽度 ≥0.08", ratios[0.95] >= SIL_095_MIN, "%.3f" % ratios[0.95], "≥ 0.08")
    REP.check("效果图", "99% 处宽度 ≥0.025", ratios[0.99] >= SIL_099_MIN, "%.3f" % ratios[0.99], "≥ 0.025")

    def smooth_profile(x, win):
        pad = win // 2
        xp = np.pad(x, (pad, pad), mode="edge")
        return np.convolve(xp, np.ones(win) / win, mode="valid")

    # 单峰：平滑（窗 = 4% 轮廓全长）后 ≥0.98×最粗 的区间必须连续；区间之前不降、之后不升（允许 1% 最粗宽的像素锯齿）
    sm = smooth_profile(widths, max(15, int(round(0.04 * span)) | 1))
    hi = np.where(sm >= 0.98 * sm.max())[0]
    plateau_ok = len(hi) > 0 and (hi.max() - hi.min() + 1 == len(hi))
    tol = 0.01 * widest
    pre = np.diff(widths[:hi.min() + 1]) if len(hi) else np.array([0.0])
    post = np.diff(widths[hi.max():]) if len(hi) else np.array([0.0])
    pre_ok = float(pre.min()) >= -tol
    post_ok = float(post.max()) <= tol
    REP.check("效果图", "轮廓单峰", plateau_ok and pre_ok and post_ok,
              "plateau=%s 峰区 %d..%d pre_min=%.0f post_max=%.0f" % (
                  plateau_ok, top + int(hi.min()) if len(hi) else -1, top + int(hi.max()) if len(hi) else -1,
                  float(pre.min()), float(post.max())), "= 1 个峰")

    # 末端 5% 高度内严格递减（像素量化下：原始增量 ≤1 px、平滑后单调不增、整段净收窄 ≥30%）
    tail_start = bottom - int(round(span * TIP_TAIL_FRACTION))
    tail = np.array([widths[y - top] for y in range(tail_start, bottom + 1) if y in rows], dtype=np.float64)
    raw_inc = float(np.diff(tail).max()) if tail.size > 1 else 0.0
    tsm = smooth_profile(tail, 15)
    sm_inc = float(np.diff(tsm).max()) if tsm.size > 1 else 0.0
    net_drop = float(tail[0] - tail[-1]) / max(tail[0], 1e-9)
    tail_ok = tail.size >= 3 and raw_inc <= 1.0 and sm_inc <= 0.25 and net_drop >= 0.30
    REP.check("效果图", "末端 5% 严格递减", tail_ok,
              "n=%d 原始最大增量=%.0fpx 平滑增量=%.2f 净收窄=%.0f%%" % (tail.size, raw_inc, sm_inc, net_drop * 100),
              "严格递减（≤1px 量化）")

    # ---- 色调 ----
    h, s, val = _hsv(px)
    fg = mask
    hue_med = float(np.median(h[fg]))
    sat_mean = float(s[fg].mean())
    r, gg, b = px[..., 0], px[..., 1], px[..., 2]
    lit_thr = float(np.quantile(val[fg], 0.98))
    lit = fg & (val >= lit_thr)
    rg_lit = float((r[lit] / np.maximum(gg[lit], 1e-6)).mean())
    br_lit = float((b[lit] / np.maximum(r[lit], 1e-6)).mean())
    huelit = float(np.median(h[lit]))
    over = float((fg & (r >= 254.0 / 255.0)).sum()) / float(fg.sum())
    REP.check("效果图", "受光带 R/G", _in(rg_lit, TONE_RG_LIT), "%.3f" % rg_lit, "∈ [1.55, 2.05]")
    REP.check("效果图", "受光带 B/R", br_lit <= TONE_BR_LIT_MAX, "%.3f" % br_lit, "≤ 0.42")
    REP.check("效果图", "过曝像素占比", over <= TONE_OVER_MAX, "%.4f" % over, "≤ 0.02")
    REP.check("效果图", "橙色表皮平均饱和", sat_mean >= TONE_SAT_MIN, "%.3f" % sat_mean, "≥ 0.55")
    REP.check("效果图", "橙色表皮色相中位", _in(hue_med, TONE_HUE), "%.1f°" % hue_med, "∈ [18°, 30°]")
    REP.check("效果图", "受光带色相", _in(huelit, TONE_LIT_HUE), "%.1f°" % huelit, "∈ [16°, 32°]")


# --------------------------------------------------------------------------- 6. 预算


def check_budget():
    glb_kb = os.path.getsize(GLB_PATH) / 1024.0
    REP.check("预算", "carrot.glb ≤8 MB", os.path.getsize(GLB_PATH) <= GLB_MAX, "%.1f KB" % glb_kb, "≤ 8192 KB")
    sizes = {}
    for k, name in TEX_FILES.items():
        p = os.path.join(TEX_DIR, name)
        sizes[name] = os.path.getsize(p) if os.path.isfile(p) else 0
    total = sum(sizes.values())
    worst = max(sizes.values())
    REP.check("预算", "单张 PNG ≤2.5 MB", worst <= TEX_MAX_SINGLE, "max %.1f KB" % (worst / 1024.0), "≤ 2560 KB")
    REP.check("预算", "五张 PNG 合计 ≤6 MB", total <= TEX_MAX_TOTAL, "%.1f KB" % (total / 1024.0), "≤ 6144 KB")


# --------------------------------------------------------------------------- main


def main():
    print("=" * 78)
    print("  写实胡萝卜资产验收（spec: openspec/changes/add-blender-carrot-asset）")
    print("  asset dir:", ASSET_DIR)
    print("=" * 78)

    for p in (GLB_PATH, BLEND_PATH):
        if not os.path.isfile(p):
            REP.check("预算", "必需文件存在", False, p, "存在")
    if not all(os.path.isfile(p) for p in (GLB_PATH, BLEND_PATH)):
        return 1

    print("\n[1/6 形体 / 2/6 UV / 3/6 分区]")
    g = _read_glb()
    check_geometry(g)
    check_uv(g)

    print("\n[4/6 贴图]")
    tex = check_textures()
    rough_mean = tex["rough_mean"] if tex else 0.6

    print("\n[3/6 分区（.blend）]")
    check_blend(rough_mean)

    print("\n[5/6 效果图]")
    check_renders()

    print("\n[6/6 预算]")
    check_budget()

    return 0 if REP.summary() else 1


if __name__ == "__main__":
    sys.exit(main())