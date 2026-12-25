## Context

App 里的胡萝卜是 `peel/CarrotMeshBuilder.kt` 在 Kotlin 里转出来的参数化回转体：96 段 × 96 环柱身 + 6 圈顶端圆肩 + 6 圈超椭圆钝口 + 四圈蒂盘，顶点数约 1 万，贴图是 `assets-src/make_carrot_skin.py` 从一张 AI 表皮图裁水印调色 + 程序化派生果肉得到的两张 1024 图。它的形体口径被 `openspec/specs/carrot-3d-rendering/spec.md` 钉死（9 点半径表、长径比 3.205、顶端切面 0.80 / 帽高 0.20、末端超椭圆钝口 0.32、蒂盘直径 0.40 / 高出 0.13、C 弯曲 0.06、非轴对称 1%–3%），并被 134 个 JVM 单测与 `tools/lookcheck.py` 的 31 项截图判据守着。

上一轮 `refine-carrot-appearance` 已经把「读作辣椒」的问题解决，但观感上限也到了：表皮质感靠着色器拿亮度伪法线顶，粗糙度只有「粗糙表皮 / 湿润果肉」两个常量插值，几何是完美回转体加 1.4% 的低频斜向格点起伏。要做「写实照片级」，正确工具是 Blender（雕刻 / 程序化位移 / 烘焙切线法线 / PBR 预览与渲染），而不是继续往 GLES 着色器里堆噪声。

本机已装 Blender 5.3.1（`/Applications/Blender.app`），blender-mcp 连接器（addon 2.11，protocol 23）已连通，`execute_blender_code` 可以直接在正在运行的 Blender 里跑 bpy。用户拍板的口径：**本轮只做资产与效果图，App 接入下一轮；风格写实照片级；`refine-peel-feel` 原样保留不动。**

## Goals / Non-Goals

**Goals:**

1. 在 Blender 里做出一根**写实照片级**的胡萝卜：几何（有机不对称、肩部肉感、蒂盘纤维感）+ 三张 PBR 贴图（albedo / tangent normal / roughness）+ 派生果肉图，肉眼效果明显好于现在的程序化版本
2. 形体与 UV **继续满足现有口径与契约**：9 点半径表 ±0.03、长径比 3.10–3.50、UV `u = θ/360` 圆周 / `v` 顶 0 → 底 1 / 柱身 `[0.03, 0.97]`、skin / stem 逐顶点分区 —— 下一轮替换 `CarrotMeshBuilder` 的网格数据源时，`PeelMask`、单测、`lookcheck.py` 的形体部分不用改
3. 生成过程**可复现**：一份 `build_carrot.py`，`blender --background --python` 一条命令从零重出全部产物
4. 出一套能直接拿给用户看的效果图（同 App 取景的正面 / 3/4 / 背面 / 表皮特写 / 蒂盘特写 / 拼图）
5. 一条命令的验收脚本 `tools/check_carrot_asset.py`，把可量化的判据全部自动化

**Non-Goals:**

- **不改 `app/` 任何文件**（Kotlin 源码、着色器、assets、gradle）——App 接入是下一个变更，不在本轮
- 不做多根变体 / 随机种子切换 / 动画 / 骨骼 / 绑定
- 不做叶片、不做缨子、不做几何根须（主规格第 12 条禁项）
- 不做削皮后的果肉暴露表现与削口（削皮是渲染器的活，要等 App 接入那轮再调；果肉图只保证与表皮图对齐、色带正确）
- 不碰 `refine-peel-feel` 在途变更、不碰 `openspec/specs/` 主规格（归档时由 `wbspec archive` 合并）

## Decisions

### D1 程序化生成脚本 + 落盘 `.blend` 双轨，而不是纯手工雕刻

主交付是 `assets-src/carrot-blender/build_carrot.py`：一条命令从空场景生成全部产物，保证可复现、可调参、可重跑（这也是 spec「资产可复现生成」的要求）。同时把生成后的工程保存为 `carrot.blend`，方便后续手调（比如某处皮纹不够、蒂盘要再糙一点时可以打开改材质节点或调 `build_carrot.py` 顶部的合成系数再重跑）。

- **怎么执行**：开发阶段用 blender-mcp 的 `execute_blender_code` 在实时会话里小步试（每步 `print` 关键数值：顶点数、半径表、UV 范围），验证通了再把同一套逻辑固化进 `build_carrot.py`，最后用 `blender --background --python build_carrot.py` 从干净目录重跑一次作为验收证据。
- **不选纯手工**：手工雕刻不可复现、没法重跑对比、下一轮接 App 时说不清口径。
- **不选纯节点几何**（Geometry Nodes 程序化）作为唯一真源：节点树落盘为二进制 `.blend` 里的节点组，diff 不可读；脚本里「按 profile 生成环 → 叠加写实起伏 → 解析 UV → 顶点色分区 → numpy 合成贴图」每一步都是可读代码。

### D2 基网格直接照 `CarrotGeometry` 的公式生成，写实变形作为叠加层

网格分两层叠加，**口径层和写实层解耦**：

1. **口径层（必须精确）**：按 `CarrotGeometry.profile(v)`（双幂加权：`SHOULDER_PROFILE = 0.80`、`SHOULDER_V = 0.16`、`MIN_PROFILE = 0.32` 等常量照抄）+ 顶端圆肩 + 末端超椭圆钝口 + 蒂盘四圈，生成 96 段柱身环 × 120 环（比 App 的 96 环略密，给位移留采样）、6 圈顶帽、6 圈钝口、4 圈蒂盘；带宽 `CAP_UV_SPAN = 0.03`。
   - 这样 9 点表天然落在 ±0.005 内，留出 ±0.03 的余量全给写实起伏。
2. **写实层（叠加，幅度受控）**：
   - C 弯曲 `bend(v)`：照 `CarrotGeometry.bendOffset` 的形（0.06 倍半径、两端回正）；
   - 低频非轴对称：2 个整数倍频（3、5、7）的 `sin(kθ + φ)` 项 **同时乘 `sin(πv)` 或 `sin(k'πv)`**（保证不含纯 `v` 或纯 `θ` 项，不产生横向波纹 / 竖棱），峰值合起来 ≤3%；
   - 块根感结节：4 个局部隆起（与 `NoduleField` 同一套 4 中心 `(u, v)` 位置，峰值 ≤1.2%），让「看起来凸起的地方就是削起来硬的地方」在下一轮仍然成立；
   - 微起伏：1–2 个更高频的格点项，峰值 ≤0.5%，只负责轮廓上「不是车床件」的细节。
   - 叠加后重新跑一遍解析半径表，确认仍在 9 点容差内 —— 这是脚本里的自检，不是验收时才查。

**为什么不在 Blender 里重新设计一套形体**：主规格第 1 条的总纲是「必须读作真胡萝卜」，上一轮已用 9 点表把它量化到了能跟辣椒分开的程度。重设计等于把两轮踩过的坑（气球肩、尖顶、尖尾、胶囊底、木纹）再踩一遍，且下一轮接入时必须同步改 4 个 Kotlin 文件 + 134 个单测 + 31 项截图判据闸门。沿用口径的代价是造型自由度小一点，但写实感的主要来源应该是**贴图、法线、粗糙度与布光**，不是把轮廓改胖。

### D3 UV 契约一字不动

`u = θ/360`（θ = 0 在 +X，`x = bend + r cosθ`、`z = r sinθ`，与 `CarrotMeshBuilder` 完全一致），`vTex = 0.03 + v·0.94`，顶端极点 `vTex = 0`、末端极点 `vTex = 1`，圆头各占 0.03。**主体（表皮）是单 UV 岛、无重叠**；蒂盘（材料槽 1、分区 1）复用顶端带 `v ∈ [0, 0.03]`，且其 `v` 方向与柱身反向（底座高 v → 顶低 v），保证蒂盘三角形 UV 有向面积与柱身同号（无翻转）——与 `CarrotMeshBuilder` 一致，不额外开第二个 UV 岛（AO 不烘，不需要 lightmap UV）。这样 `PeelMask` 的 512×384 栅格、`NoduleField` 的 4 个结节 `(u, v)`、`CarrotRenderer3D` 的采样全都不动。

- **代价**：圆周接缝在 θ = 0 的母线上，如果贴图生成不严格周期，正面或侧光下可能看到一条竖线。脚本里所有程序化纹理的 `u` 方向噪声都必须用「圆周可平铺」坐标（`cos/sin` 或整数倍频），烘焙后用「u 接缝两侧像素差」自检（均值差 ≤0.02）。接缝在 +X 侧（等效于屏幕右侧轮廓边），侧视时正好在轮廓上，不显眼。

### D4 贴图：Blender 自带 numpy 程序化合成四张图（实现偏离：原方案是节点 + Cycles 烘焙）

> **实现偏离说明**：本节原方案是「Blender 程序化节点 + Cycles 烘焙」。实现时改成在 Blender 自带 Python（numpy 2.3）里直接合成 1024×1024 贴图数组，用同一份 `H_skin` 高度场派生 albedo / 切线法线 / 粗糙度，再派生果肉图。原因：① 合成整张图 1.2 s、完全确定性（同 seed 两次重跑逐字节一致），Cycles 烘焙采样噪声、重跑对比要多一道容差；② 高度场、颜色、粗糙度、法线在同一段 numpy 代码里逐像素同源，对齐不需要靠节点图约束；③ 圆周可平铺噪声（u 方向整数倍频）和「接缝列差」自检都能直接算。`textures/` 落盘后 Blender 材质节点只负责**预览/渲染**（Principled BSDF 接 `carrot_skin.png` / `carrot_normal.png` / `carrot_roughness.png`）。spec 对贴图的要求是产物口径，不受实现路径影响。

- **合成源**：`synthesize_textures()`，固定 `SEED = 20261224`、`1024×1024`、`U = 列 θ`、`V = 行`（行 0 = 贴图 v=0）：
  - **横向皮纹**：`sin(2π·64·v + 0.85·warp)` + 二次谐波 + 148 周期细纹，`warp` 含圆周模式与低频噪声，幅度按 (u, v) 低频调制；再叠 8–150 周期的带限微噪声 / 毛孔；
  - **须根凹点与细丝**：13 行 × 11–14 列环形错位分布，每点 `(ru 0.007–0.013, rv 0.005–0.009)` 的软椭圆坑 + 1.12 倍半径浅色唇边，13% 概率拖一根向下的细丝；
  - **泥点与擦痕**：170 个不规则小泥斑 + 20 条随机方向浅擦痕；
  - **高度场** `H_skin = 0.50·ridge + 0.13·micro − 0.85·pits + 0.26·rim − 0.70·hair − 0.42·dirt + 0.40·pores`，用中心差分出切线空间法线（`NORMAL_STRENGTH = 3.2`，`nz` 重归一化）；顶端切面带（v < 0.03）另用放射纤维 + 中心微陷的弱高度场；
  - **albedo**：暖橙底沿 v 分 5 段渐变（肩亮、腹亮、尾深），乘大尺度色斑（±4.5%）与皮纹明暗（脊亮沟暗），凹点混深褐、唇边提亮、细丝/泥点混褐，微颗粒；**肩部微青** = `v < 0.165` 区域按 smoothstep 权重最高 60% 混入 `(0.80, 0.675, 0.285)`（顶端 15% 行色相中位比整体高 ~3.5°）；顶端切面（`v < 0.03`）混入浅橙果肉 + 放射纤维；
  - **roughness**：`0.585 + 0.075·groove − 0.045·ridge + 0.105·pits + 0.06·dirt + 0.035·hair − 0.10·rim + 0.10·pores + 0.025·micro`，切面带单独 0.52 基准，钳制到 [0.30, 0.90]；
  - **果肉图**：由 `carrot_skin.png` 的亮度 `L` 按三停靠点 `#B96426 / #E6944C / #FFC882` 线性插值，混 15% 表皮色锚色相，再按 33 texel 高通回填 0.62 倍表皮高频亮度（色带插值会把局部对比压到 ~0.4×），整体 ×1.018。
- **落盘**：`textures/` 下 PNG（RGB 8bit；skin/flesh 标 sRGB，normal/rough 不标），脚本内断言色相 / 饱和 / `R/G` / 接缝列差 / 法线 std / 粗糙度值域 / 果肉四项，与 `tools/check_carrot_asset.py` 同一套口径。
- **不选 AI 生图当贴图**：不可复现、接缝和水印问题重复踩坑（`make_carrot_skin.py` 已经为此写了一段裁水印逻辑），而且 AI 图的细节位置无法与法线高度场对齐。
- **蒂盘材质不进四张贴图**：蒂盘用独立材质槽 `carrot_stem`（程序化噪声 `#6E7B3A` 基准、Roughness 0.86），`COLOR_0` R=1 标记分区；四张贴图的统计只对表皮负责。

### D5 几何写实细节走「置换/法线」，不猛加面

柱身网格约 96×120 环 = 23k 三角面，加两端 + 蒂盘 = 约 26k，落在预算 [8k, 30k] 内。表皮皮纹、凹点、毛孔全部走法线贴图，**不**在 26k 面上再细分。理由：GLES 3.0 移动端 60fps 的预算是整个场景（胡萝卜 + 皮屑 + 背景）≤60k 三角面，而且现有渲染器是单一 VBO、单 draw call，面数翻倍对老机型不友好。写实感靠法线 + 粗糙度在侧光下出，而不是靠顶点密度。

- 蒂盘：单独 3 圈 + 中心底/顶点，顶点色 `COLOR_0` R=1；干枯纤维感由 `carrot_stem` 材质（噪声色带 + Bump，Roughness 0.86）表达，不占四张贴图的 UV。
- 顶端平切面：真实胡萝卜切掉缨后是一块平的、略内凹的圆盘，边缘带一圈圆肩。口径层的 `TOP_FLAT_RATIO = 0.45` 已经给出平顶 + 圆肩，写实层只给切面加一点点中心凹陷（≤0.01，不影响 4% / 6% 宽度）。

### D6 效果图：相机与 App 同口径，渲染用 Cycles（CPU）

- **取景**：复刻 `CarrotCamera` 的约定 —— 相机在 `(0, lookAtY, d)` 沿 −Z 看 `(0, lookAtY, 0)`、无俯仰、纵向 FOV 让整根占屏高 70%。Blender 里换算成 `ORTHO` 还是 `PERSP`？App 是透视（有 `distance` 与 `fovY`），照 `CarrotCamera` 的 `distance` / `fovY` 直接填 Blender 相机（`sensor_fit = VERTICAL`、`angle_y = fovY`），保证轮廓透视与真机一致。分辨率 1220×2712，背景用浅色纯底（世界色 `#F2F0EC`，不用带阴影的地面，避免干扰轮廓扫描）。
- **渲染器**：Cycles + OpenImageDenoise，samples 64，`Standard` 视图变换（不套 Filmic/AgX，避免把橙色拽灰）。**默认 CPU**：实测 Metal GPU 首帧编译 + 采样 289 s 一张，反而比 CPU 慢；CPU 全量 5 图约 2 分钟（1220×2712 每张 33–46 s）。dev 调参可用 `--res 0.35 --samples 16` 出小图预览（`--cpu` 是默认）。
- **布光**：三盏 DISK area 灯——主光 310 W `(-3.4, -5.2, 4.2)`、补光 100 W `(4.2, -4.0, 0.4)`、轮廓光 180 W `(2.0, 4.2, 3.4)`；世界相机射线 = 纯底 `#F2F0EC`、非相机射线 = 0.32 强度暖环境光 `(1.0, 0.91, 0.78)`。`setup_world_and_lights()` 幂等（先清旧灯），否则 `--stage all` 里保存 `.blend` 和渲染各调一次会把灯光叠成两套、全分辨率过曝。实测受光带 `R/G = 1.62–1.64`、过曝像素 0.01%。
- **转台视角**：3/4 = 绕模型 Y 轴 35°，背面 = 180°；等价于转胡萝卜而不是转相机（与 App 「转的是胡萝卜」一致）。

### D7 验收脚本跑在 Blender 自带 Python 下

本机系统 `python3`（沙箱 runtime）没有 Pillow / numpy，而 Blender 自带 Python 有 numpy 2.3。所以 `tools/check_carrot_asset.py` 设计成 `blender --background --python tools/check_carrot_asset.py` 运行：

- **glb 解析**：不用自己解二进制 —— `bpy.ops.import_scene.gltf(filepath=...)` 进空场景，直接读 `mesh.vertices / loops / polygons / color_attributes / uv_layers`，顺手也验证了「glb 能重新导入」；
- **贴图统计**：`bpy.data.images.load()` + `pixels.foreach_get` 到 numpy，自己算 HSV / 均值 / 标准差 / 33-texel 窗峰谷差（与 `lookcheck.py` 同口径）；
- **效果图轮廓**：`bpy.data.images.load(front.png)` 的像素按 `tools/measure_carrot_silhouette.py` 同一套**橙色系**判据（`R > 110/255`、`R−B > 45/255`、`R ≥ G`）分割，逐行取左右边界量宽度剖面（不用连通域，背景纯色但蒂盘是绿的，橙色判据天然把它排除在轮廓外——与真机截图口径一致）；单峰 = 平滑（窗 = 4% 轮廓全长）后 ≥0.98×最粗 的峰区连续且峰前不降、峰后不升；末端 5% 「严格递减」在 1 px 量化下判为原始增量 ≤1 px、平滑后单调不增、整段净收窄 ≥30%；
- **阈值**：写成模块顶部常量，与 spec / `lookcheck.py` 数值一致，不做 CLI 参数（沿用 `lookcheck.py` 的规矩）。

**为什么不把轮廓判据直接 `import lookcheck`**：`lookcheck.py` 顶层 `from PIL import Image`，在 Blender Python 里跑不起来；也不往 Blender Python 里装 Pillow（污染工具链）。轮廓口径重写 60 行是值得的。

### D8 目录与命名

```
assets-src/carrot-blender/
├── build_carrot.py          # 唯一入口：合成贴图 → 建模 → 导出 → 渲染
├── carrot.blend             # 生成后的工程（入库）
├── export/carrot.glb
├── textures/carrot_skin.png / carrot_normal.png / carrot_roughness.png / carrot_flesh.png
└── README.md                # 命令、清单、预算、下一轮接入要点
docs/renders/carrot-blender/
├── front.png / three-quarter.png / back.png / closeup-skin.png / closeup-crown.png / contact-sheet.png
tools/check_carrot_asset.py
```

目录名沿用 `assets-src/` 已有惯例（`make_carrot_skin.py` 就放这里），效果图放 `docs/renders/`（与 `docs/screenshots/` 并列，不混进真机截图）。

## Risks / Trade-offs

| 风险 | 影响 | 缓解 |
|---|---|---|
| 渲染在后台模式超时或显存吃紧 | 一次跑不完，卡在中间 | 脚本按「贴图 → 建模 → 导出 → 渲染」分阶段写文件（`--stage textures|mesh|export|render|all`），`--background` 分步验证；渲染分辨率高，先 `--res 0.35 --samples 16` 出小图确认布光再出 1220×2712 |
| 写实贴图与现有「表面不像木纹」判据打架 | 下一轮接入时 `lookcheck.py` 的表面五项（`C(33)` / `C(120)` / 尺度比 / `ρ(400)`）可能翻红 | 本轮**不**拿那五项当验收（它们是为程序化伪法线时代定的）；用「轮廓九项 + 色调 + 细节目视」验收。接入那轮再按写实贴图重标定表面判据，并在变更里写明 |
| 程序化噪声做不出照片级质感 | 效果图「像塑料」或「像卡通」 | 细节拆成 5 层（横向皮纹 / 须根凹点 / 泥点擦痕 / 肩部微青 / 微起伏）叠；用 3/4 侧光与特写图验证；不够就调 `synthesize_textures()` 里的系数重跑（1.2 s 一轮） |
| UV 接缝可见 | 侧光下一条竖线 | 噪声用圆周可平铺（u 方向整数倍频）坐标；合成后脚本自检接缝两侧列差 ≤0.02；接缝放在 +X 轮廓边 |
| UV 展开做不标准 → 掩码对不上 | 下一轮 PeelMask 错位 | UV 不「智能展开」，直接由 `(θ, v)` 解析赋值（D3）；验收脚本查全部三角形有向面积为正、主体面积比 ∈ [0.97, 1.03] |
| 蒂盘分区靠顶点色，glTF 导出器行为不确定 | `COLOR_0` 丢失或通道顺序不对 | 导出前在 Blender 里建名为 `Col` 的颜色属性（FLOAT_COLOR）；导出后验收脚本立刻读 `color_attributes` 验证；不行就改导出参数或补写 fallback 材质槽 |
| 1220×2712 正面图轮廓分割阈值被背景 / 阴影干扰 | 轮廓量不准导致误判 | 背景纯色、无地面阴影；分割用 `measure_carrot_silhouette.py` 同款橙色系判据（绿蒂盘自动排除） |
| 文件体积超预算 | APK 下一轮接入时变大 | PNG 预算单张 ≤2.5 MB；albedo/roughness 用 1024 PNG 的优化压缩；超了就降 roughness 为 512 或改用调色板（本轮先按 1024 做，超预算再议） |

**假设（待用户确认，不影响 Skeletons）**：下一轮 App 接入时是「预烘网格 + 静态贴图」路线，不是运行时解析 glb（要引入解析器 / 改 VBO 构建）；如果用户更想运行时读 glb，本轮资产格式不用改，接入方案另议。