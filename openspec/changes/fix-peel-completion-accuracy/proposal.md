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
无。理由与代价见 `design.md` 的「D11 只新增能力、不改写既有需求块」：既有主规格里确实有几条需求现在与实现不符（`carrot-peeling`「覆盖率与完成判定」仍写着 `0.92` 与已删除的停滞换根通道），但它们的不一致**在本变更之前就已经存在**，且不属于本变更有权单方面改写的范围。这一条列为待主理人决定的开放问题。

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
