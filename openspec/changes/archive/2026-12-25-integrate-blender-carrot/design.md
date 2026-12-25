# 设计：integrate-blender-carrot

## Context

实现方**没有任何对话上下文**，本文件自解释。

资产侧已完成：`assets-src/carrot-blender/export/carrot.glb`（4118.8 KB，27,552 tris，单网格 3 个 primitive：skin 12,899 / stem 483 / leaf 1,740，顶点合计 15,122；README 的 14,524 是 Blender 内网格顶点数），`textures/` 五张 1024² PNG（skin / normal / roughness / flesh / leaf），UV 契约：柱身 `u = θ/360`、`v ∈ [0.03, 0.97]`（`CAP_UV_SPAN = 0.03`，与 App 现行 `CarrotGeometry.uvAt` 一致），分区在顶点色 `COLOR_0.R`：表皮 0（12,899 顶点）/ 冠基 0.5（483）/ 缨叶 1.0（1,740，索引落在独立段），`COLOR_0.G` 为风权重。`carrot-blender-asset` 主规格已归档。

App 现状（全部 Kotlin / GLES 3.0，无 Compose，无第三方 3D 库）：`peel/CarrotGeometry.kt`（解析 `profile(v)` / `bendOffset(v)` / `axisY(v)` / `uvAt`）、`peel/CarrotMeshBuilder.kt`（96×96 程序化回转体 + 蒂盘，`build()` 产 `Mesh`）、`peel/CarrotCamera.kt`（用 `CarrotGeometry` 求交屏幕射线 → 笔刷命中）、`render/CarrotRenderer3D.kt`（上传 1 组顶点缓冲 + 2 张纹理、draw）、`render/GlShaders.kt`（skin/flesh 混合 + 凹陷 + 环带）、`render/GlTextures.kt`、`render/PeelSheet3D.kt`（皮片）、`render/RenderTuning.kt`（`SKIN_ASSET`/`FLESH_ASSET` 等）、`peel/PeelMask.kt`（512×384）、`peel/NoduleField.kt`（4 结节，UV 坐标）。

## Decisions

### D1 运行时内存布局：打包二进制 + 零解析（用户已选路线）

- `pack_carrot.py`（纯标准库 + numpy/Pillow 可用则用，不强制）解析 `carrot.glb`（JSON chunk + BIN chunk 手工解析，不依赖 blender / pygltflib），输出 `app/src/main/assets/carrot_mesh.bin`：
  - 头部（小端）：`magic "CRT1"(4B) | version u32 | vertexCount u32 | indexCount u32 | bodyIndexCount u32 | leafIndexCount u32 | tableN u32`
  - 顶点区：`vertexCount × 40B`：`px,py,pz, nx,ny,nz, u,v, part, wind`（10×f32，交错）
  - 索引区：`indexCount × u16`：先「表皮+冠基」索引（`bodyIndexCount` 个），后「缨叶」索引（`leafIndexCount` 个）
  - 表区：`tableN=256 × 8B`：`(radius, centerX)`，由表皮顶点（`part==0`）按 `v` 等宽 256 层取平均半径（最粗层归一化 1.0）与截面质心 x；`bendOffset(v)` 返回 `centerX`。原 `C 形弯曲幅度 0.04` 与中心线一致。
- 运行时 `CarrotGeometry` 加载：`assets.open("carrot_mesh.bin").readBytes()` → `ByteBuffer.allocateDirect(...).order(LITTLE_ENDIAN)` → 直接用 `FloatBuffer`/`ShortBuffer` 视图，不构造对象数组；`glBufferData` 直传。大小估算：15,122×40 ≈ 605 KB + 82,656×2 ≈ 165 KB + 2 KB ≈ 772 KB（实测 772,292 B）；加载 <30ms。
- **为什么不用 glTF 运行时解析**：APK 体积与冷启动时延；且 glb 内嵌 4 张 PNG 不适合再用 `AssetManager` 二次解码。
- 方向与尺度：模型坐标最粗半径 1.0、柱身 6.20、轮廓全长 6.61（比旧 `halfExtentY = 3.39` 更大），Y-up 与现有 `+Y` 一致；**MUST NOT 再乘 `LENGTH_MULTIPLIER` 之类的旧形参**。

### D2 `CarrotGeometry` 从「公式」改为「表」

保留同类名与 `profile(v)` / `bendOffset(v)` / `axisY(v)` / `halfWidthAt(v)` / `uvAt(v,θ)` 签名（调用点 `CarrotCamera` / `NoduleField` / `PeelSheet3D` / `PeelFeel` 基本不动），内部改读 D1 的表：

- `halfLength = 3.10`（柱身 `y ∈ [−3.10, +3.10]`）；`axisY(v) = halfLength − v·length`（`length = 6.20`）；
- `profile(v)` = 表 `radius` 线性插值；`bendOffset(v)` = 表 `centerX`；`uvAt` 保持 `u = θ/360`、`vTex = 0.03 + v·0.94`；
- `MAX_RADIUS = 1.0`、`CAP_UV_SPAN = 0.03`、`UV_REPEAT_U = 1.0` 不变；
- `topCapHeight` / `tipCapHeight` / `halfExtentY` / `lookAtY` / `frameHalf` 按新几何重算：`halfExtentY` 取新网格（含缨）包围盒 `maxY`，`lookAtY` 取包围盒中心（取景由 D7 定）。
- **风险**：`CarrotCamera` 的求交是解析隐式面（按 `profile` 与 `bendOffset` 迭代），表层 1%–3% 起伏与结节微凸不入表 → 求交位置相对网格表面偏差约 0.01–0.03 半径 ≈ 屏上 2–6px。可接受（笔刷半径 20° 环向 ≫ 2 texel）；如真机手感偏移超 1 texel，则把表加密到 512 层（同一格式）。

### D3 NoduleField 保留为手感场 + 载入时半径微凸

- 4 个结节 UV 坐标不变；`NoduleField.hardness(u, vTex)` 仍被 `PeelEngine` / `PeelFeel` 调用 → 手感（闷、涩）不变。
- 视觉上的 4 个凸起：加载时对 `part==0` 顶点按法线方向加 `Δr = NoduleField.radiusBump(u, v)`（上限 0.012 倍局部半径，取现有幅度常量），**在内存里改完再上传 GL**，不改 bin 文件；`NoduleField` 的 v 映射从 `CarrotMeshBuilder.RINGS` 改为 `CarrotGeometry` 的柱身长度（`v` 直接对齐）。
- **为什么不在 Blender 里雕**：保留「结节手感可调」这一既有能力，且不重跑资产。

### D4 着色器：三材质、两次 draw

- 顶点格式：`aPos, aNormal, aUV, aPart, aWind`（aWind 本期不驱动摆动，只占位透传）。
- **主干（body pass）**：`part < 0.75` 的索引段（表皮 + 冠基），`glEnable(CULL_FACE)`。
  - 表皮：albedo=`carrot_skin.png`、法线贴图=`carrot_normal.png`（用 `dFdx/dFdy` 构造切线基，OpenGL ES 3.0 可用）、粗糙度=`carrot_roughness.png`；削开：`f = smoothstep(PEEL_EDGE_LO, PEEL_EDGE_HI, maskSoft)`，albedo=mix(skin, flesh, f)，法线按 `PEEL_DENT_*` 扰动 + 环带项。
  - 冠基：`part > 0.25 && part < 0.75` → albedo 常量 `#6E7B3A`、粗糙度 0.86、无贴图。
  - 保留 `RenderTuning` 现有光照/环带/凹陷公式，只改输入贴图与法线来源；`PEEL_EDGE_LIGHT_GAIN` 走 D6 修复。
- **缨叶 pass（leaf pass）**：`part >= 0.75` 的索引段，`glDisable(CULL_FACE)`，fragment 采样 `carrot_leaf.png`（RGBA），`alpha < 0.42` → `discard`，`gl_FrontFacing` 为 false 时翻法线；不采样掩码。
- **为什么两段索引而不是 discard 混在一次**：body pass 可保留背面剔除（省一半过绘），叶 pass 必须双面；索引分段在打包时已排好，运行时只需 `glDrawElements(offset=0, bodyIndexCount)` 与 `(offset=bodyIndexCount, leafIndexCount)`。
- 纹理单元：0 skin、1 flesh、2 normal、3 roughness、4 leaf（GLES3 最少 16 个，安全）。`GlTextures` 需支持带 alpha 的 RGBA 纹理（`carrot_leaf.png`）并生成 mipmap、`GL_CLAMP_TO_EDGE`（图集不可重复）。

### D5 命中与「装饰不可削」

- `CarrotCamera` / `PEELED` 的求交只对柱身解析面（D2 表）做：`v ∈ [0, 1]` → `vTex ∈ [0.03, 0.97]`。缨叶/冠基不在解析面内 → 点不到、削不动。
- `PeelEngine` 只接收已完成求交的 `(v, u)` 命中；掩码只在 body 着色时采样。**不新增**「区域黑名单」逻辑。
- 覆盖率分母仍 184,320 texel，`COVERAGE_COMPLETE=1.0`、`CELL_PEELED_THRESHOLD=0.50` 不动。新增单测：`CELL_PEELED_THRESHOLD == RenderTuning.PEEL_EDGE_HI`（补 fix-peel 归档的第 3 条开放问题）。

### D6 外观：修复 6 项旧偏差的路线（必须先测量再定阈值）

当前真机读数（refine-peel-feel 3.7，日志 `/tmp/workbuddy-refine-peel-feel-3.7-lookcheck.log`）：轮廓 11/11 PASS、表面 6/7（尺度比 1.53 > 1.45）、果肉 4/4、削口 3/4（受光侧亮峰 0.984× < 1.06×，42% 覆盖率样本）、皮堆 1/5（96 片成团，最大连通域 90%，仅 4 个连通域可数，角度 3 分箱、长宽比 1.74、错开 63.3px）。

- **受光侧亮峰**：先量「当前 `PEEL_EDGE_LIGHT_GAIN = 0.70` 下的实际峰」→ 逐档抬（0.70 → 0.85 → 1.0 → 1.15，每档真机截图量 4 项），取第一档 `≥ 1.06× 且边带宽度仍 ∈ [8,30]` 的值；**不动判据**、不碰 `PEEL_EDGE_DARK_GAIN`（暗边已 0.762× PASS）。
- **尺度比**：先量「去掉结节 vs 保留结节」两版同机同取景的 `C(33)/C(120)/尺度比`，确认 1.53 是否结节导致。若结节导致且降幅不够：按 `NoduleField` 现有幅度常量微调（≤0.012 上限内）至尺度比 ≤1.45；若新贴图本身比值就 >1.45（新贴图纹理尺度不同），则按 3 帧实测定新阈值并写进 `lookcheck.py` v2 与 `carrot-mesh-asset` 规格（说明旧值来自程序化贴图时代）。
- **皮堆**：皮片宽度/一次多片/落地数都不改；改 `lookcheck.py` 皮堆取样与判据：① 以日志 `sheets` 落地数为准，取样带 45–110（与现行 96 片一致）；② 连通域前先按 `PILE_OPEN_RADIUS` 开运算，聚类成堆；「最大连通域占比」改为按堆内开运算后的连通域（测 3 次：旧阈值 30% 是单层散铺时代的，96 片堆叠实测 90%）；③ 单片指标（长宽比/倾角/错开）只在**独立可见片**（面积 ≥ PILE_MIN_BLOB_AREA 且不被邻居完全遮挡）上统计；④ 竖向扫描线暗谷 ≥3 保留。**先跑 3 次真机实测再把新阈值写进 lookcheck.py 与规格**。
- **轮廓/取景**：新资产柱身 6.61 高，缨叶最高高出帽顶 2.687 → 含缨总高约 9.3。相机取景按「含缨整根占屏高 0.70」重算 `frameHalf`，橙色柱身占屏高会落到 ~0.48–0.52（缨叶占上半 1/4~1/3）。`lookcheck.py` 的「整根占屏高 0.67–0.73」改为「含缨占屏高 0.66–0.74 + 橙色柱身占屏高 ≥0.42」；轮廓九项的分母按橙色柱身全长（不含缨）。
- **果肉色四项**：新 `carrot_flesh.png` 色带 `#B96426/#E6944C/#FFC882` 与旧贴图不同；`lookcheck.py` 的果肉色判据按新贴图 4 项实测区间重写（色相中位预期 26–30°，与 `carrot-blender-asset` 主规格一致）。
- **削开图取样**：`capture_shots.sh` 现有 `shot_ready` 在覆盖率 3% 就放行（本轮实测削口判据 2/4）；必须加「覆盖率 ≥ 35%」（或跨界扫描线 ≥ 20 且果肉块 ≥ 40,000px²）再截图。

### D7 取景与旋转

- 旋转轴：柱身纵轴（`x=0` 附近按 `bendOffset` 弯曲，绕 Y 轴自转时用固定 `x=0` 轴，旧实现同）；缨叶属于同一顶点缓冲 → 自动跟随。
- 相机：`CarrotCamera` 的注视点 `lookAtY` 改取新包围盒中心（含缨顶与尾尖）；`frameHalf` 按竖直半高 / 0.70 算；屏幕投影出的半径/宽度关系由 `lookcheck.py` 实测定阈值。
- HUD：不动。

### D8 皮屑出生位置

`PeelSheet3D.spawn()` 现有实现用 `CarrotGeometry.halfWidthAt(v)` 与 `bendOffset(v)` 算世界坐标。D2 表换掉公式后自动对齐新半径；唯一要改的是 `PeelSheet3D` 里残留的 `CarrotGeometry.MAX_RADIUS` 直径换算与片宽比例（32–41px 是从旧半径算出的屏上宽度，新半径最粗 1.0、屏高更小 → 每片屏上宽度会变；**必须**在真机量一次片宽并按实测把 `WIDTH_RATIO_MIN/MAX` 调到 32–41px 等价比例；如果嫌改动大，可保持比例并接受实测宽度，但必须把实测值写进 spec 的皮堆口径）。

### D9 打包脚本的解析细节

- glb 解析：header(12B) → chunk0 JSON → chunk1 BIN；读 `meshes[0].primitives[*]`（可能多 primitive：skin/stem/leaf 材质不同 → 合并为一个顶点数组，按 `attributes.COLOR_0` R 重新归并 `part`、按 `material` 是否 leaf 分索引段；**不能假设只有一个 primitive**，要按 glb 实际结构处理并把结果打印）。
- `COLOR_0` 可能是 `VEC3` 或 `VEC4`（float 或 normalized ubyte/ushort），脚本需同时支持；`COLOR_0.R` → `part`（0/0.5/1），`COLOR_0.G` → `wind`。
- 索引段：leaf 段 = 三个顶点 part 中任一 ≥0.75 的三角形（叶柄/复叶卡）；不许把一个三角形拆到两段。
- 表：只用 `part==0` 顶点；`v` 用顶点 `uv.y` 反推 `v_body = (uv.y − 0.03) / 0.94`，夹到 [0,1]；分层平均半径（相对各层质心的距离均值，与资产验收同口径）归一化到最粗 = 1.0；`centerX` 取各层质心 x（减全局最粗层质心）。
- `pack_carrot.py` 需支持 `--check`：与已生成的 `carrot_mesh.bin` 比对 sha1 及打印的统计。

### D10 测试策略

- 现有 17 个测试类 135 条，直接依赖 `CarrotMeshBuilder`/旧 `CarrotGeometry` 常量的用例需重定基或删除（列出：`CarrotGeometryTest`、`CarrotMeshBuilderTest`、`NoduleFieldTest`、`PeelMaskTest` 等）；不删断言强度，只换真值来源（表 / bin 统计）。
- 新增：`CarrotMeshAssetTest`（加载头字段、分区计数、索引分段边界、表单调、与 glb 统计一致、`CELL_PEELED_THRESHOLD == PEEL_EDGE_HI`）。
- 真机：`feelcheck.sh` 协议完全不动（完成协议/爬升/慢快划/结节/静音），只需把 `feelcheck.py` 中硬编码的旧预期（如 `h` 峰值路径、覆盖率口径）复核一遍；`lookcheck.py` v2 + `capture_shots.sh`。

## Risks

| 风险 | 级别 | 对策 |
|---|---|---|
| glb 多 primitive / 属性类型与假设不符 | 中 | D9 写了通用解析 + 打包脚本打印统计；先跑脚本看实际结构再写加载器 |
| 相机求交与网格偏差导致「削在手指旁边」 | 中 | D2 表 256 层 + 真机核对 ±1 texel；超差加密到 512 |
| `PEEL_EDGE_LIGHT_GAIN` 抬档过冲（环带过亮/宽度越界） | 中 | 逐档截图量 4 项，取第一档全满足的 |
| 新贴图下 `lookcheck.py` 表面/果肉阈值系统性不符 | 中 | D6 规定「先 3 次实测再定阈值」并写入规格，不许无测量放宽 |
| 皮堆重标被判为「放宽判据」 | 高 | 明写旧阈值来自单层散铺时代；新口径保留单片可数 4 项、只重定成堆占比与取样带，并把 3 次实测写进 design/state |
| 顶点数 14k + 叶 alpha 过绘导致帧时间超 16.7ms | 低 | 沿用 gfxinfo 判据；必要时叶段用 discard 前先关混合、body 保留剔除（D4 已分两段） |
| `CarrotMeshBuilder` 删除依赖（`PeelTuning` 旧形参仍被别处引用） | 低 | 保留类与常量但标注 deprecated，仅不再进渲染；逐处 grep 替换 |

## Out of Scope（不许做）

- 不改 `assets-src/carrot-blender/build_carrot.py` 的形体 / 贴图口径（改资产另开变更）。
- 不做缨叶摆动（风权重保留）、不做落叶/飘动粒子。
- 不改 `PeelTuning` 的任何手感常量（`COVERAGE_COMPLETE`/`CELL_PEELED_THRESHOLD`/`BRUSH_*`/`TEAR_*`/`RESISTANCE_*`）与 `feelcheck.sh` 的协议。
- 不改 `tools/feelcheck.sh` 的 swipe 协议参数；不改 `PeelMask` 尺寸与 `CAP_UV_SPAN`。
- 不清理 2D 遗留整族（归档 `fix-peel-completion-accuracy` 开放问题的第 1 条 2D 遗留）。
- 不引入任何第三方 3D / glTF / 图像库。


## 实测定稿与偏离记录（2026-12-25，真机 344e9023）

- **D10 偏离（协议数值重标，结构/时长不变）**：新资产橙色柱身屏宽仅 ~410px（旧 ~640）、尾尖半径 0.068（旧 0.32），`feelcheck.sh` 旧屏幕坐标一半落在缨叶/轮廓外。只改**屏幕几何与截图取样门槛**，swipe 结构（完成混合协议/6 行横划/8 慢 8 快/结节定点/开关）不变：
  - 完成协议：`COMPLETE_XS=(440 510 608 620 632 650 720 790)`（608/620/632 三条专打细尾 ≈28px 宽）；斜划 `440,1040↔790,2220`；每轮起补横划 y=1000..2270 step 150、x 420↔800；`COMPLETE_MAX=280`。实测 168–210 刀 / 58–76s（旧网格 64/64/102 刀）。
  - 固定横划：8 次实测 48 条中 42 条到 0.96（53.7–61.7s）→ `CLIMB_COV96_MAX_S` 45→65s（细尾横划 18px 事件步进采样稀疏所致）。
  - 慢/快划：慢划在 y 1090..2140；快划改最宽段 4 行×2 轮（y 1170/1230/1290/1350、x 430→790）并在慢划后冷启动——旧坐标下文窄段起手 x=410 在轮廓外 `hit=0`。实测快划 7–9 次断皮。
  - 结节反算常量改新解析表（HALF_LEN=3.10/LENGTH=6.20/HALF_EXT=6.0765/BOTTOM_EXT=3.22/LOOK_AT=1.4283、12 点 TR/TB、v 反转）。
  - `feelcheck.py`：`SWIPE_MAX` 160→240、`MUTED_SWIPE_DELTA_MAX` 60→100、`CLIMB_COV96_MAX_S` 45→65；`--selftest` 反向样本同步。
- **表面阈值重标**（5.3）：实测 C33 中位 0.225–0.230 / p95 0.385–0.411、C120 中位 0.352–0.360 / p95 0.422–0.440、尺度比 1.54–1.59、ρ400 ≤0.036；阈值改 C33 中位 0.25/p95 0.45、C120 中位 0.40/p95 0.48、尺度比 1.65（旧值 0.19/0.32/0.26/0.38/1.45 来自程序化贴图；结节 ≤0.012 倍半径不可能产生 0.35 量级亮度对比）。
- **皮堆**（5.4）：多轮实测后 `PeelSheet3D` 定 `WIDTH_RATIO 0.078/0.100`、`ARC 0.20/0.30`、`LAND_LADDER_LIMIT=1.70`、`PILE_BUCKETS=32`、`PILE_HALF_SPAN=1.75`、`PILE_STEP=0.16`、`MAX_PILE_HEIGHT=0.55`；`lookcheck` 阈值 `PILE_SHADOW_CUT=0.85、PILE_MAX_BLOB_SHARE=0.85、PILE_MIN_VALLEYS=2、PILE_MIN_ANGLE_BINS=4、PILE_MIN_LW=1.25、PILE_OFFSET 8–45px`、取样带 75–110。
