## Why

Blender 写实胡萝卜资产（`assets-src/carrot-blender/`，已归档 `add-blender-carrot-asset`）已产出 `carrot.glb` 与 5 张 1024² 贴图，但 App 里渲染的仍是 `peel/CarrotGeometry.kt` + `peel/CarrotMeshBuilder.kt` 在 Kotlin 里程序化转出来的旧回转体（平顶、钝口、无缨叶、程序化伪法线）。主规格 `openspec/specs/carrot-3d-rendering/spec.md` 里「MUST NOT 做叶片」「末端钝口」「顶端平顶」「旧贴图管线」等条款与新资产冲突；上一轮归档的两个变更还留下 6 项未修的 `tools/lookcheck.py` 外观偏差（尺度比 1.53 > 1.45、受光侧亮峰 0.984× < 1.06×、皮堆四项）与 1 条未补的阈值相等断言。

本变更把 Blender 资产真正接入 App：运行时渲染带缨细长写实胡萝卜，削皮只作用柱身，缨叶与冠基随整根自转、不可削；同步重标外观判据与外观偏差。

## What Changes

- 打包：新增离线打包脚本，把 `carrot.glb` 转成 App 用的二进制网格 `app/src/main/assets/carrot_mesh.bin`（顶点/法线/UV/分区/风权重 + 索引 + 烘焙解析表），5 张 PNG 进 `app/src/main/assets/`；运行时零解析（直接读 FloatBuffer/ShortBuffer），不引入 glTF 解析库。
- 渲染：`CarrotRenderer3D` / `GlShaders` / `GlTextures` 支持三分区（表皮 + 冠基 + 缨叶）：表皮走 albedo + 切线空间法线 + 粗糙度贴图；削开处走 `carrot_flesh.png` 与既有 `PeelMask`；缨叶走 RGBA 图集 alpha 裁切 + 双面；整根（含缨）作为一个刚体自转。
- 命中与削皮：`CarrotGeometry` 的解析 `profile/bendOffset` 改吃打包时烘焙的解析表（与网格逐层一致）；`PeelMask` 512×384 与 `v ∈ [0.03, 0.97]` 契约不变，覆盖率分母仍 184,320 texel；缨叶与冠基在 UV 上不落在掩码带内 → 不可削。
- 皮屑：`PeelSheet3D` 的生成半径改读新解析表；皮片宽度/一次多片（32–41px）保留。
- 判据：`tools/lookcheck.py` 改为 v2（新轮廓九项口径 + 缨叶存在 + 表面五项重标 + 削口亮峰修复 + 皮堆按多片成堆重标），`tools/feelcheck.sh` 仅适配（协议不变），`tools/capture_shots.sh` 取样口径适配（削开取样覆盖率下限、皮堆取样片数带）。
- 补断言：`CELL_PEELED_THRESHOLD == RenderTuning.PEEL_EDGE_HI` 进 JVM 单测。

## Capabilities

### New Capabilities
- `carrot-mesh-asset`: 二进制网格打包与零解析加载、三分区（表皮/冠基/缨叶）渲染契约、烘焙解析表与命中、外观判据 v2 重标。

### Modified Capabilities
- `carrot-3d-rendering`: 形体真值改为打包网格（含缨叶、细尾、圆肩、冠基）；贴图派生管线改为 Blender 出图 + 打包；光照与取景含缨；削皮映射改用烘焙表；削开处视觉改用新果肉贴图并修亮边；皮堆重标。

## Impact

- 代码：`app/src/main/kotlin/com/carrot/peeler/{peel,render}/`（`CarrotGeometry`、`CarrotMeshBuilder`、`CarrotCamera`、`CarrotRenderer3D`、`GlShaders`、`GlTextures`、`PeelSheet3D`、`RenderTuning`、`PeelTuning` KDoc）、`app/src/main/assets/`（新增 bin + 3 张 PNG，替换 2 张）、`app/src/test`（135 条单测重定基 + 新增）。
- 工具：新增 `assets-src/carrot-blender/pack_carrot.py`；改 `tools/lookcheck.py`、`tools/capture_shots.sh`、`tools/feelcheck.py`（仅阈值口径，协议不动）。
- 规格：`carrot-3d-rendering` 六条需求重写；新增 `carrot-mesh-asset`。
- 非目标：不做缨叶随风摆动（风权重随网格保留）、不改削皮手感常量与协议、不做 2D 遗留清理、不改 `assets-src/carrot-blender/build_carrot.py` 的形体/贴图口径。
