## Why

玩家肉眼还能看到果皮，HUD 却报 **100%** 并自动换根。这是「结果与所见不符」的信任性缺陷——一个解压玩具在玩家最想看到「削干净」的那一刻骗了他。

用户原话：

> 「我肉眼看得到的果皮还在胡萝卜上，但是你就判定为 100%」

追问后确认这是**两层**原因叠在一起，不是单点：

1. **覆盖率统计口径比画面显示口径松**。`PeelTuning.CELL_PEELED_THRESHOLD = 0.35` 决定「一个采样点算不算已削」，而渲染用 `smoothstep(PEEL_EDGE_LO = 0.34, PEEL_EDGE_HI = 0.50, mask)` 决定「一个采样点看着削开了多少」。掩码落在 `[0.35, 0.50)` 的点**计数器算已削、画面上几乎没变**（0.35 处 smoothstep 只输出 0.02）。同一动作的覆盖率因此虚高约 8 个百分点（同一轨迹：旧口径 93.6%、新口径 85.2%）。这是一条可以指着两个常量说清楚的硬矛盾。
2. **完成阈值本身太低**。`COVERAGE_COMPLETE = 0.96` 的语义是「还剩约 4% 侧面带没削」，那在 184,320 个 texel 上是 7,373 个——一条一眼可见的橙皮带。用户最终拍板的口径是：**必须削到 100% 才算完**。

同一次实测还牵出四件相关的事，都是「画面与判定/预期不符」的同一类缺陷，因此并在一个变更里收口：端头断面的橘皮被读作「还有皮」、皮屑尺寸与削除面积完全不成比例、皮屑按住时挂在表面不下落、以及一套会把 HUD 文字和投影阴影算进轮廓的验收脚本（它本身就是上面「误判」的来源）。

## What Changes

**A. 统计口径与渲染口径对齐（根因 1）**
- `peel/PeelTuning.kt`：`CELL_PEELED_THRESHOLD` **0.35 → 0.50**。0.50 正是 `render/RenderTuning.PEEL_EDGE_HI`，即「画面上读作完全削开」那一点。同一动作覆盖率随之从虚高 ~8pt 回到真实。

**B. 完成阈值为 100%（根因 2）**
- `peel/PeelTuning.kt`：`COVERAGE_COMPLETE` **0.96 → 1.0**。
- `peel/PeelEngine.kt`：完成判定只保留覆盖率一条通道（扇区判定已回退，见 D3）。
- `ui/PeelHud.kt`：显示口径 `100` 与自动换根同帧成立；未到 100 时封顶 99，不许提前显示 100。

**C. 端头断面按果肉渲染**
- `render/GlShaders.kt`：新增 `capZone`——`vUv.y` 落在 `CAP_UV_SPAN = 0.03` 内（顶端/末端圆头）时强制按果肉色渲染。这两块笔刷够不到极点、覆盖率也不统计（侧面带外），不改就会被读作「顶端一圈橘皮 = 还有皮」。

**D. 100% 可达性量化（证明 B 不是死局）**
- 新增 `app/src/test/.../peel/PeelReachabilityTest.kt`（3 条）：走真实链路 `camera.pick → PeelEngine.applyStroke → PeelMask.stamp`，量出「划多少刀能到 100%」以及「有没有 texel 在几何上永远够不到」。

**E. 皮屑按削除面积决定尺寸与片数**
- `render/CarrotRenderer3D.kt`：`submitStroke` 内新增 `areaScale = (gained / SHEET_AREA_FULL_TEXELS).coerceIn(0.55, 1.9)`；`piecesByArea`（>420 掉两片、>1100 掉三片）与断皮的 `plan.pieces` 取较大者；面积多片时每片 `× SHEET_PER_PIECE_SHRINK = 0.75`。

**F. 皮屑离开表面就下落**
- `render/PeelSheet3D.kt`：`spawn` 纵向初速 **+120..+320 → −40..−180 px/s**。旧值让每片皮先贴表面向上飘 0.1–0.2 秒，连划时视觉上就是「一层皮挂在胡萝卜上」。

**G. 观感三项（果肉要读得出「削开了」）**
- `assets-src/make_carrot_skin.py`：果肉色带 RAMP 改 `#C2701F / #F5B058 / #FFE8C8`；自校验门限 `MIN/MAX_LUMA_GAIN` **1.20/1.45 → 1.30/2.00**（实测果肉对表皮亮度比 1.479×）。
- `render/RenderTuning.kt`：`FLESH_LIT_SCALE` **0.47 → 0.98**（旧值是为迁就旧门限加的压暗，导致果肉发褐）；`PEEL_EDGE_DARK_GAIN` **0.26 → 0.16**（原来像烧焦的线）。

**H. 顶盖从球冠改平顶切口**
- `peel/CarrotMeshBuilder.kt`：顶环半径 `r0·cos(a) → r0·(TOP_FLAT_RATIO + (1−TOP_FLAT_RATIO)·cos(a))`（`TOP_FLAT_RATIO = 0.45`），极点 y 从 `top + topCapHeight` 改为与首环同高；**绕序 `(apex, j+1, j)` 保持不变**。

**I. 遮罩上传（排查中发现的真隐患，与 A/B 的「读数与画面不符」同源）**
- `render/GlTextures.kt`：`uploadMaskDirty` 从逐行 `glTexSubImage2D`（跨接缝可到 360 次/帧）改为打包成 `w×h` 连续字节**一次**上传；校验失败时 `markAllDirty()` 兜成整张重传，不再有「消费了脏区却 return」的分支。
- `peel/PeelMask.kt`：抽出 `markAllDirty()`（`clear()` 复用它）。
- `render/CarrotRenderer3D.kt`：建完掩码纹理立刻整张标脏——修「EGL 上下文重建后纹理全新全 0、而 mask 数据还在，旧削痕丢失」。

**J. 验收工装修复**
- `tools/measure_carrot_silhouette.py`：`rows_of` 从「与背景的差」改为「橙色系判据」（`r>110 && r−b>45 && r>=g`）。旧判据把右上角 HUD 文字与底部投影阴影算进轮廓，长径比 3.178 被算成 2.694、顶端 4% 宽度 0.792 被算成 0.000、蒂盘识别为 0 像素。

**K. 应用外壳**
- `AndroidManifest.xml` 补 `android:icon="@mipmap/ic_launcher"`（此前从未配过，一直用系统默认图标），五档 mipmap 由 `assets-src/logo/` 主图生成；`android:label` 改「削胡萝卜」。

## Capabilities

### New Capabilities
- `peel-completion`: 「什么算削掉了、什么时候算削完」的完整口径 —— 统计阈值与渲染阈值必须同一个数、完成必须要求 100%、100% 必须可被正常操作达到、端头断面按果肉渲染；以及这套口径对外的三处可见后果（皮屑随削除面积、皮屑立即下落、果肉明显亮于表皮）与两处工程保障（掩码上传不丢脏区、轮廓量测只量胡萝卜）。

### Modified Capabilities
共 7 条需求块（delta 里的 `## MODIFIED Requirements`）：

- `carrot-peeling`「覆盖率与完成判定」：完成阈值 0.92 → **1.00**、覆盖率改为 texel 掩码口径（分母 184,320）且「已削」阈值必须等于渲染的 `PEEL_EDGE_HI = 0.50`、删除停滞换根通道、端头按果肉渲染但不计入覆盖率。
- `carrot-peeling`「无限下一根（自动续根）」：删掉「停滞换根」这条结束通道（只剩覆盖率 1.0 与按钮），重置对象改为「掩码进度 + 皮堆」。
- `carrot-3d-rendering`「3D 表面削皮映射与覆盖率口径」：「完成阈值 0.92 与停滞换根的三个条件 MUST 原样继承」→ 覆盖率 = 1.0 且无停滞通道；场景「只削正面也能削完」的 `≥0.92` → `1.0`。
- `carrot-3d-rendering`「换根转场与既有反馈的接线」：「两条结束通道（覆盖率达阈值、停滞换根）」→ 覆盖率 1.0 + 按钮；场景「停手换根同样节奏」→「停手不换根」。
- `carrot-3d-rendering`「3D 皮屑与皮堆」：「MUST 一次生成 1 片、MUST NOT 多片」→ 按 `gained` 生成 1–3 片（420 / 1100 两个门槛，断皮取较大者），并校正弧长 `0.15–0.24 → 0.20–0.30`。
- `carrot-3d-rendering`「削开处的视觉」：「果肉 MUST 比相邻表皮暗（≤1.00×，下限 0.72×）」→ 渲染后 `∈ [1.03, 1.45]×`，并写清「为什么可以比表皮亮」与旧口径的因果错位。
- `carrot-advance-trigger`「进度必须真的能到 100%」：「实测只能到约 0.90，而阈值是 0.92」→ 实测可达 1.00（竖划 18 遍 / 横划 17 遍 / 稠密 1 遍；真机 110–150 刀）；显示口径补上「未完成时封顶 99」。

- 这些都**必须在本次一并改**：它们是本变更（阈值 0.96→1.00、删停滞通道、皮屑按面积多片、果肉亮度重定标）的直接后果，主规格不跟着改就成了假文档。仍然没改的 2D 遗留条款见 `design.md` 的「已知失效条款」表。

## Impact

**代码（10 个源文件 + 1 个工具脚本 + 1 个资源目录）**

| 文件 | 改动 |
|---|---|
| `peel/PeelTuning.kt` | `CELL_PEELED_THRESHOLD` 0.35→0.50、`COVERAGE_COMPLETE` 0.96→1.0、`SECTOR_MIN_COVERAGE` 降级为 HUD 专用 |
| `peel/PeelEngine.kt` | 完成判定只留覆盖率通道 |
| `peel/PeelMask.kt` | 新增 `markAllDirty()`，`clear()` 复用它 |
| `peel/CarrotMeshBuilder.kt` | 顶盖平顶（`TOP_FLAT_RATIO`）+ 极点降到首环高度 |
| `render/GlShaders.kt` | `capZone` 端头果肉 |
| `render/GlTextures.kt` | 掩码整块一次上传 + 失败兜底 |
| `render/PeelSheet3D.kt` | 纵向初速转负、皮片加宽 |
| `render/CarrotRenderer3D.kt` | 上下文重建后整张标脏、皮屑面积缩放 |
| `render/RenderTuning.kt` | `FLESH_LIT_SCALE`、`PEEL_EDGE_DARK_GAIN` |
| `ui/PeelHud.kt` | 100% 与换根同帧、99 封顶 |
| `tools/measure_carrot_silhouette.py` | 轮廓判据改橙色系 |
| `openspec/specs/**`（经本变更的 delta 重写 7 条需求块） | `carrot-peeling` ×2、`carrot-3d-rendering` ×4、`carrot-advance-trigger` ×1，见上「Modified Capabilities」 |
| `assets-src/make_carrot_skin.py` | 果肉色带 + 亮度门限 |
| `app/src/test/.../PeelReachabilityTest.kt` | 新增（3 条） |
| `AndroidManifest.xml` + `res/mipmap-*` | 图标与名称 |

**行为影响（玩家可见）**
- 一根胡萝卜从「约 60–90 刀」变成「约 110–150 刀」才能削完，单根时长约 1.5 分钟；**这是用户明确要的代价**（「必须削到 100%」）。
- 只用单一方向、固定几个位置擦会卡在 99.6%–99.8%，必须换方向才盖得住最后几百个 texel。判定上视为正确行为（真实削皮也是转着削），不视为缺陷。
- 果肉明显更亮、皮屑更大更多且立刻下落、顶端是浅色切口而不是橘皮。

**不变的部分**
- 笔刷半径/强度/衰减指数、掩码分辨率 512×384、侧面带 `[0.03, 0.97]` 与分母 184,320、换根转场节奏、音效与震动、自转速度、结节与硬度、断皮判定——一个字都没动。
- 不加任何依赖、不加网络、不加外部素材。
