## Why

现在的胡萝卜是 `CarrotMeshBuilder` 在 Kotlin 里程序化转出来的回转体：96 段 × 96 环、两张 1024 程序生成贴图、表面质感靠着色器拿亮度伪法线顶。形体口径已经被单测盯住了（9 点半径表、长径比 3.205、钝口、蒂盘），**但观感停在「像一根胡萝卜」**：

- **表皮只有颜色**：没有真实胡萝卜的横向皮纹、须根凹点、肩部微青、零星泥点与擦痕，法线是着色器里把亮度当高度的近似，侧光下读作「带噪点的光滑塑料」；
- **几何是车床件**：解析回转 + 1.4% 的低频斜向格点起伏，没有自然的不对称、肩部凹凸和结节处的肉感；
- **蒂盘只是色块 + 几何小凸台**，没有干枯纤维质感；
- **光照与材质没有分离**：颜色、粗糙度、伪法线全靠同一张图推导，调到「有质感」就偏暗、调到「鲜橙」就偏平。

Blender 能把这几件事分开做对：程序化写实位移 → 同一高度场派生切线空间法线与粗糙度 → 固有色只负责颜色。本轮先把资产和效果图做出来、定住口径，App 接入作为下一轮独立变更，避免同时在 Blender 和 GLES 管线两边来回改。

## What Changes

新增 `assets-src/carrot-blender/`（**只新增，不动 `app/` 与 `openspec/specs/`**）：

| 产物 | 说明 |
|---|---|
| `build_carrot.py` | Blender Python 生成脚本：从现有 `CarrotGeometry` / `CarrotMeshBuilder` 的形体口径出发生成基网格 → 叠加写实不规则 → 按 (θ, v) 解析赋 UV → 标记 skin / stem 分区 → numpy 合成四张贴图（表皮 / 法线 / 粗糙度 / 果肉，同一高度场同源）→ 建 Blender 材质节点（渲染用）→ 保存 `.blend` → 导出 glb → 渲染效果图，一份脚本可重跑 |
| `carrot.blend` | 生成后的 Blender 工程（含物体、UV、材质、灯光、相机），供后续手调与复用 |
| `export/carrot.glb` | 给 App 接入用的导出件（Y-up、最粗半径 1.0、含 UV 与顶点色分区、内嵌贴图） |
| `textures/carrot_skin.png` `carrot_normal.png` `carrot_roughness.png` `carrot_flesh.png` | 1024×1024 贴图套件，果肉图由表皮图按现有三停靠点色带程序化派生、逐像素对齐 |
| `docs/renders/carrot-blender/*.png` | 效果图：同 App 取景的正面整根（1220×2712）、3/4 视角、背面、表皮特写、蒂盘特写、拼图 |
| `tools/check_carrot_asset.py` | 一条命令的验收脚本：解析 glb + 贴图 + 正面效果图，逐项断言 |

## Capabilities

### New Capabilities

- `carrot-blender-asset`：写实胡萝卜资产的生成、形体与 UV 兼容、贴图套件、效果图与预算口径。

### Modified Capabilities

无（本轮不改 Any 既有主规格）。

## Impact

- **新增目录**：`assets-src/carrot-blender/`、`docs/renders/carrot-blender/`、`tools/check_carrot_asset.py`
- **不改动**：`app/src/**`（Kotlin 源码、着色器、贴图）、`openspec/specs/**`、`openspec/changes/refine-peel-feel/**`
- **工具依赖**：Blender 5.3.1（本机 `/Applications/Blender.app` 已装、blender-mcp 连接器已连通）；验收脚本跑在 Blender 自带 Python（含 numpy），不引入新依赖
- **下一轮接口**：glb 的轴向、尺度、UV 布局、skin / stem 顶点色分区与现有 `CarrotMeshBuilder` / `PeelMask` / `CarrotRenderer3D` 的契约一致，接入时不需要改削皮口径