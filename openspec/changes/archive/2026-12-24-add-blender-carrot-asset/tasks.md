# 任务清单

## 1. 批 1：建模脚本与资产产出（主文件 `assets-src/carrot-blender/build_carrot.py`）

- [x] 1.1 **基网格（口径层）**：在 `build_carrot.py` 里照抄 `CarrotGeometry` / `CarrotMeshBuilder` 的常量与公式，生成柱身（96 段 × 120 环）、顶端圆肩（6 圈）、末端超椭圆钝口（6 圈）、蒂盘（4 圈）；按 `(θ, v)` 解析赋 UV（`u = θ/360`、柱身 `vTex ∈ [0.03, 0.97]`、极点 0 / 1）；建 `skin` / `stem` 顶点组与 `Col` 顶点色（R 通道 0 / 1）；脚本内打印 9 点半径表、最粗点 v、轮廓全长自检通过。
  **验证**：`blender --background --python assets-src/carrot-blender/build_carrot.py -- --stage mesh` 输出自检表，9 点偏差 ≤0.01、全长 6.41±0.05、顶点全在 UV 单位方形内。

- [x] 1.2 **写实变形（写实层）**：叠加 C 弯曲（0.06 倍半径、两端回正）、低频非轴对称（整数倍频 3/5/7 × 纵向 sin，幅度合计 ≤3%）、4 个结节隆起（与 `NoduleField` 同 `(u, v)` 中心、峰值 ≤1.2%）、高频微起伏（≤0.5%）；叠加后重新自检 9 点表仍在 ±0.03 内、轮廓剖面仍单峰。
  **验证**：叠加后脚本自检 9 点表 worst dev=0.0004（≤0.03）；`v ∈ [0.30, 1]` 跨 0.10 区间相对下降最小值 0.0462（≥0.04）；`check_carrot_asset.py` 复核横截面峰谷幅度 0.0200。

- [x] 1.3 **numpy 程序化合成三张表皮贴图**（实现偏离：原方案节点 + Cycles 烘焙，改为 Blender 自带 numpy 直接合成，见 design.md D4 偏离说明）：在 `synthesize_textures()` 里合成暖橙底 + 肩部微青 + 横向皮纹 + 成行须根凹点 + 泥点擦痕 + 微起伏高度场，用同一高度场出切线法线；落盘 `textures/carrot_skin.png`（albedo，sRGB）、`carrot_normal.png`、`carrot_roughness.png`（1024×1024，固定 seed）；自检接缝两侧列差 ≤0.02、肩部微青 ΔHue ∈ [3°, 10°]。
  **验证**：三张 PNG 落盘且非空；脚本打印色相中位 / 平均饱和度 / `mean(R/G)` / 法线 RGB 标准差 / 粗糙度均值与值域 / 肩部 ΔHue，落在 spec 区间内。

- [x] 1.4 **果肉派生 + glb 导出 + `.blend` 落盘**：由 `carrot_skin.png` 按三停靠点色带派生 `carrot_flesh.png` 并脚本内断言（亮度比 1.20–1.45、`R/G` 1.50–1.70、色相 26°–30°、高频 ≥0.50×）；保存 `carrot.blend`；导出 `export/carrot.glb`（Y-up、内嵌三张贴图、带 `COLOR_0` 与 UV）；打印三角面数、glb 体积、四张 PNG 体积。
  **验证**：三角面数 ∈ [8000, 30000]；`carrot.glb` ≤8 MB；四张 PNG 合计 ≤6 MB、单张 ≤2.5 MB；Blender 新场景导入 glb 成功。

- [x] 1.5 **效果图**：建与 `CarrotCamera` 同口径的相机（透视、无俯仰、整根占屏 67%–73%）与三点布光，读入三张合成贴图；渲染 `docs/renders/carrot-blender/front.png`、`three-quarter.png`、`back.png`（1220×2712）、`closeup-skin.png`、`closeup-crown.png`（≥1024×1024）与 `contact-sheet.png`；确认受光带不过曝、暗面不沉成暗红。
  **验证**：6 张 PNG 存在且尺寸正确；目视 `front.png` 读作写实胡萝卜（非塑料、非卡通、非辣椒）；受光带 `R/G ∈ [1.55, 1.95]`、过曝像素 ≤2%。

## 2. 批 2：验收脚本与说明（主文件 `tools/check_carrot_asset.py`）

- [x] 2.1 **提交冒烟脚本 `tools/check_carrot_asset.py`**（跑在 Blender 自带 Python 下）：`bpy` 导入 glb 校验形体（9 点表 / 最粗点 / 全长 / 长径比 / 两端 / 蒂盘）与 UV（有向面积 / v 覆盖 / 接缝）、读 `COLOR_0` 校验分区；`bpy.data.images` + numpy 统计四张贴图的色相 / 饱和 / `R/G` / 标准差 / 33-texel 高频保留；对 `front.png` 分割橙色轮廓校验 4% / 6% / 12% / 25% / 95% / 99% 宽度与单峰、占屏高、水平居中；校验 glb 与 PNG 体积；逐项打印 `PASS/FAIL` + 实测值，全过退出码 0。
  **验证**：`blender --background --python tools/check_carrot_asset.py` 全项 PASS、退出码 0；临时把 glb 里 9 点某点半径改偏 0.05（或改一张图均值）时该项 FAIL、退出码 1。

- [x] 2.2 **干净目录重跑**：删除 `export/`、`textures/`、`docs/renders/carrot-blender/`，跑 `blender --background --python assets-src/carrot-blender/build_carrot.py` 重新产出全部产物，再跑 2.1 的验收脚本；比较连续两次重跑的网格口径与贴图均值差；确认 `app/`、`openspec/specs/`、`openspec/changes/refine-peel-feel/` 零改动。
  **验证**：重跑退出码 0；验收脚本仍全 PASS；两次顶点数 / 三角面数 / 包围盒一致、贴图均值差 ≤0.01；`git status --short` 只出现本变更新增 / 修改的文件。

- [x] 2.3 **资产说明**：写 `assets-src/carrot-blender/README.md`（生成命令、产物清单、面数与体积实测、效果图链接、参数在哪里调、下一轮 App 接入要点：UV 契约 / 分区 / 1024 贴图 / 预算）。
  **验证**：README 里的命令照抄能跑通；数字与验收脚本实测一致。