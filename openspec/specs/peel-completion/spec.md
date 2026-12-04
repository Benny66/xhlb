# peel-completion Specification

## Purpose

TBD - created by archiving change fix-peel-completion-accuracy. Update Purpose after archive.

## Requirements

### Requirement: 统计口径与渲染口径必须同阈值

系统 MUST 让「一个采样点算不算已削」与「一个采样点在画面上看着削开了多少」用**同一个数**作为分界。

具体口径：`peel/PeelTuning.CELL_PEELED_THRESHOLD` MUST 等于 `render/RenderTuning.PEEL_EDGE_HI`（当前两者均为 `0.50`）；`render/RenderTuning.PEEL_EDGE_LO`（`0.34`）只是果肉混合的下界，**MUST NOT** 被当作「已削」的门槛。

系统 MUST NOT 把 `CELL_PEELED_THRESHOLD` 压到 `PEEL_EDGE_LO` 以下：低于 `0.34` 就是「纯皮也算削了」，那是本需求要消除的缺陷本身。要改这个常量，MUST 同时改 `PEEL_EDGE_HI`，两条一起动。

历史：该常量曾为 `0.35`，比 `PEEL_EDGE_HI` 低 0.15。`smoothstep(0.34, 0.50, 0.35)` 只输出 `0.02`——统计上算削了、视觉上几乎没变，同一动作的覆盖率因此虚高约 8 个百分点（同一轨迹实测：0.35 口径 93.6%、0.50 口径 85.2%）。

#### Scenario: 两个常量必须相等

- **WHEN** 读取 `PeelTuning.CELL_PEELED_THRESHOLD` 与 `RenderTuning.PEEL_EDGE_HI`
- **THEN** 两者相等且均为 `0.50`；若其中一个被改动而另一个未改，视为违反本需求

（当前**没有**自动化断言守住这一条：`app/src/test` 下没有任何用例引用 `RenderTuning`，两个常量各自被单测与着色器消费。这条约束现在只由注释与本规格守住 —— 见 `design.md` 开放问题第 2 条。补一条 `PeelTuning.CELL_PEELED_THRESHOLD == RenderTuning.PEEL_EDGE_HI` 的单测是待办。）

#### Scenario: 旧口径的虚高不再出现

- **WHEN** 玩家在胡萝卜上做一次固定的完整削皮动作序列，分别在 `CELL_PEELED_THRESHOLD = 0.35` 与 `= 0.50` 两种口径下统计覆盖率
- **THEN** 0.35 口径的读数比 0.50 口径高出约 8 个百分点（实测 93.6% 对 85.2%），且屏幕上「橘皮变成浅色果肉」的像素范围与 0.50 口径的已削范围一致——不再出现「覆盖率比画面乐观」

#### Scenario: 不允许把阈值压到果肉混合下界以下

- **WHEN** 有人为了「让 100% 更容易到」把 `CELL_PEELED_THRESHOLD` 调到 `0.34` 或更低
- **THEN** 该改动被拒绝：`0.34` 处 smoothstep 输出 0，那些 texel 在画面上仍是纯橘皮，统计成「已削」就是「明明还有大片皮却判定完成」

### Requirement: 完成判定必须要求 100%

`PeelTuning.COVERAGE_COMPLETE` MUST 为 `1.0`。覆盖率 `coverage = 侧面带已削 texel 数 / 184320` 首次等于 `1.0` 时，该根 MUST 被判定完成并进入换根流程；`coverage < 1.0` 的任何取值（含 `0.998`）MUST NOT 触发自动换根。

`MUST NOT` 用「还剩一点也算完」换速度：把 `COVERAGE_COMPLETE` 调回 `0.96` 等于让「还有皮也算削完」，这正是本需求要否掉的观感。

自动换根与「点换一根按钮」仍共用同一个一次性完成事件：同一根内 MUST 只触发一次。

#### Scenario: 99% 不判定完成

- **WHEN** `coverage = 0.999`（184,320 个 texel 里还差 185 个没到 0.50），玩家停手或继续在已削区划动
- **THEN** 不换根，HUD 显示 `99%`，该根留在原处等待继续削

#### Scenario: 100% 与自动换根同帧

- **WHEN** `coverage` 首次达到 `1.0`（`maskhist` 打印 `[0.50,1]=184320`，其余区间全 0）
- **THEN** 同一帧内 HUD 显示 `削皮 100%` 且日志出现 `advance=auto`，两者不出现「显示 100% 但不换根」或「换根了但显示 99%」的错位

#### Scenario: 完成只触发一次

- **WHEN** 完成判定已触发、换根转场正在播放，玩家继续快速划动
- **THEN** 不再触发第二个完成事件或第二次换根，转场动画不叠加、不重入

### Requirement: 100% 必须被正常操作达到（可达性）

`COVERAGE_COMPLETE = 1.0` MUST 是**可达**的，不得是几何上永远够不到的死阈值。「可达」的定义 MUST 由走真实链路（`CarrotCamera.pick → PeelEngine.applyStroke → PeelMask.stamp`）的量化用例给出，MUST NOT 只靠推理或只在 uv 空间盖章的捷径证明。

已量化的三条协议（硬度固定 1.0 = 最坏情况，`peelGain = 0.70`；胡萝卜每遍自转 15°）：

| 协议 | 达标所需遍数 | 达标时覆盖率曲线 |
|---|---|---|
| 竖划 5 刀/遍 | 第 **18** 遍（5 × 18 = 90 刀） | N12 = 80.63% / N16 = 96.36% / N17 = 99.08% / N18 = 100.00% |
| 横划 6 行/遍（每行来回两次） | 第 **17** 遍（用例按「6 行 × 遍数」打印为 102 刀；实际 `applyStroke` 次数为 204） | N16 = 99.81% / N17 = 100.00% |
| 理想稠密（每 6° × 每 0.02v） | 第 **1** 遍 | 第 1 遍即 100% → 不存在几何上够不到的 texel |

**已知代价（是 100% 的物理成本，不是缺陷）**：只用单一方向 + 固定几个落笔位置，真机会卡在 `0.996–0.998`——最后几百个 texel 只在笔刷外缘被扫到，必须换方向（斜划/横划）才盖得住。真机 344e9023 实测 110–146 刀到精确 100%（变更过程记录另有 110–154 刀一档，见 `design.md`「验收证据」的口径差异说明）。若产品上判定过于苛刻，允许的杠杆是 `BRUSH_FALLOFF_EXPONENT`（抬高笔刷边缘增益），**MUST NOT** 反过来把 `COVERAGE_COMPLETE` 调回 0.96。

#### Scenario: 竖划协议削满

- **WHEN** 每遍在正面横向铺 5 条纵向划动（上→下）、每遍自转 15°，最多走 24 遍
- **THEN** 第 18 遍时 `peeledCellCount` 达到 184,320、`coverage` 达到 1.0；第 12/16/17 遍分别为 80.63% / 96.36% / 99.08%

#### Scenario: 横划协议削满

- **WHEN** 每遍在 6 个 v 高度上各横着来回一次、每遍自转 15°，最多走 24 遍
- **THEN** 第 17 遍达到 100%；第 16 遍时为 99.81%（184,320 里差 342 个，那 342 个就是轮廓列）

#### Scenario: 没有几何上够不到的 texel

- **WHEN** 用理想稠密协议（绕圈每 6° 一列 × 每 0.02v 一行落单点笔刷）跑若干遍
- **THEN** 第 1 遍就达到 100%——若稠密协议都上不去，说明存在结构性死区（轮廓外推、锥度过窄处），那时才需要改笔刷或几何

#### Scenario: 单一方向卡在 99.6%–99.8% 时判定为未完成

- **WHEN** 玩家只用单一方向、固定几个位置来回擦，覆盖率停在 0.996–0.998
- **THEN** HUD 停在 `99%`、不换根；玩家换方向后可以继续补齐到 100%——这个「卡住」是设计要求，不是缺陷

### Requirement: 端头断面必须渲染为果肉

着色器 MUST 在两端圆头区域（`vUv.y` 落在 `CarrotGeometry.CAP_UV_SPAN = 0.03` 以内）把表面按**果肉**渲染，因为真胡萝卜削掉缨后断面本就是浅色果肉。

这两块区域笔刷够不到极点、覆盖率也不统计（在侧面带 `[0.03, 0.97]` 之外），所以 MUST 由渲染直接兜住；`MUST NOT` 靠「让笔刷能够到极点」来解决（那会打破覆盖率分母与侧面带的既有定义）。

端头兜底 MUST NOT 外溢：侧面带内的果肉混合仍只由 `smoothstep(PEEL_EDGE_LO, PEEL_EDGE_HI, mask)` 决定；蒂盘（`aMaterial = 1`）MUST NOT 被这条兜底染色。

#### Scenario: 顶端与末端显示为浅色断面

- **WHEN** 一根全新的胡萝卜刚出现、一点皮都没削
- **THEN** 顶端与末端的圆头区域显示浅色果肉断面，不显示橘皮；玩家不会把这两块读作「还没削的皮」

#### Scenario: 蒂盘不被端头兜底影响

- **WHEN** 观察顶端蒂盘（绿色、`aMaterial = 1`）
- **THEN** 蒂盘颜色仍是 `#6E7B3A` 绿褐色，不会被端头果肉兜底染成浅色

#### Scenario: 端头兜底不外溢到侧面带

- **WHEN** 削到 40%，中段有明确的一条削痕，顶端/末端是浅色断面
- **THEN** 侧面带内「表皮 ↔ 果肉」的颜色分界仍严格跟着掩码 `0.34–0.50` 走，端头兜底只在 `vUv.y < 0.052` 与 `> 0.948` 的过渡带内生效，不抬高侧面带的果肉范围

### Requirement: 皮屑尺寸与片数必须随削除面积变化

一次拖动产生的皮屑 MUST 反映「这一下削掉多少」：尺寸随本次新增已削 texel 数（`gained`）缩放，片数在面积大时增加。

口径：
- `areaScale = (gained / SHEET_AREA_FULL_TEXELS).coerceIn(0.55, 1.9)`，`SHEET_AREA_FULL_TEXELS = 600`；
- 片数：`gained < 420` → 1 片；`420 ≤ gained < 1100` → 2 片；`gained ≥ 1100` → 3 片；
- 最终片数 MUST 取「面积片数」与「断皮片数（`TearModel.plan().pieces`）」的**较大者**；
- 因面积而多片时，每片弧长 MUST 再乘 `SHEET_PER_PIECE_SHRINK = 0.75`（每片略短，但总皮量更大）；断皮路径仍按 `plan.arcScale` 走，不受此系数影响。

历史：旧实现一片皮固定尺寸、一次只掉一片，实测「削一大片只掉一条小皮」，视觉上完全不成比例。

#### Scenario: 轻擦只掉一小片

- **WHEN** 玩家在胡萝卜上轻轻擦一小条（`gained` 很小）
- **THEN** 掉 1 片、尺寸收到下限（`areaScale = 0.55`）的小皮屑，不掉一串

#### Scenario: 猛划掉一串

- **WHEN** 玩家一次滑动削掉一大片（`gained ≥ 1100`）
- **THEN** 至少掉 3 片皮屑，每片 `areaScale` 放大且各乘 0.75，落地后地上一堆——「削得多」与「掉的皮多」在视觉上成比例

#### Scenario: 断皮与多片同时成立时取较大者

- **WHEN** 一次高速拖动既满足断皮条件（`TearModel` 判 `pieces = 2`）又 `gained ≥ 1100`（面积判 3 片）
- **THEN** 生成 3 片，且各片弧长走面积路径（`areaScale × 0.75`），不出现「断皮把片数压回 2 片」

### Requirement: 皮屑必须离开表面立即下落

皮屑生成时的纵向初速 MUST 向下（屏幕坐标 `−y`），取值 `−40 .. −180 px/s`。`MUST NOT` 给向上的初速。

历史：旧实现 `+120 .. +320 px/s`（向上），每片皮先贴表面向上飘 0.1–0.2 秒；按住连续拖动时每秒生成十几片，视觉上就成了「一层皮挂在胡萝卜上，抬手才掉」。

#### Scenario: 按住连续拖动时皮不挂在表面

- **WHEN** 玩家按住并连续拖动 2 秒，期间持续产生新的已削 texel
- **THEN** 生成后的下一帧皮屑就开始向下运动，屏幕上不出现「沿胡萝卜表面挂着一层皮」；抬手不是它们开始下落的前提

#### Scenario: 初速区间是负值

- **WHEN** 检查 `PeelSheet3D.spawn` 里纵向初速的取值区间
- **THEN** 该区间完全落在 `−40 .. −180 px/s`（即 `(−40 − nextFloat()·140) / pxPerUnit`），没有任何向上分量

### Requirement: 果肉必须明显亮于表皮

果肉与表皮的**屏上亮度比** MUST 落在 `[1.30, 2.00]×`，且实测值 MUST 被记录下来（当前 `1.479×`）。判据由 `assets-src/make_carrot_skin.py --check` 机械校验，`MUST NOT` 就地放宽门限来让产物过关。

果肉色带 MUST 为 `#C2701F / #F5B058 / #FFE8C8`（起点/中点/终点），它是「浅黄白果肉」的固有色；`RenderTuning.FLESH_LIT_SCALE` MUST 为接近中性的 `(0.98, 0.98, 0.97)`，它只承担亮度标定，不再承担调色。

**因果 MUST NOT 颠倒**：旧上限 `1.45` 是「果肉不应比表皮亮太多」的估算，实测每次都发现「数值达标但看着发褐」；把门限放开到 `2.00` 是承认果肉本来就亮，而不是用 `FLESH_LIT_SCALE` 把果肉压暗去凑旧门限（那正是上一版果肉发褐的直接原因）。

#### Scenario: 果肉与表皮的亮度差达标

- **WHEN** 运行 `python3 assets-src/make_carrot_skin.py --check`
- **THEN** 「果肉平均亮度 ∈ [1.30, 2.00]× 表皮」一项 PASS，打印实测 `0.6829 / 0.4617 = 1.479×`；同时盘上两张产物与本次结果逐字节一致

#### Scenario: 门限与压暗系数必须同向

- **WHEN** 有人只把 `FLESH_LIT_SCALE` 压低（例如回到 `0.47`）而不改门限
- **THEN** 该改动被拒绝：压暗果肉只能让亮度比掉出下门限，同时把果肉推回「发褐」的观感——要动亮度只能动色带或门限，并重跑 `--check`

### Requirement: 掩码上传必须一次传完整块且不许丢脏区

`render/GlTextures.uploadMaskDirty` MUST 把脏矩形打包成 `w × h` 的连续字节后**一次** `glTexSubImage2D` 上传。`MUST NOT` 逐行上传（跨 u 接缝的脏矩形可达 360 行 = 360 次 GL 调用/帧）。

`consumeDirtyRect()` 取走即清空，因此取走之后 MUST NOT 存在「静默 return」的分支：脏矩形不合法时 MUST 调 `PeelMask.markAllDirty()` 兜成下一帧整张重传。

EGL 上下文重建后，新建的掩码纹理是全 0 而 CPU 侧 `PeelMask` 数据仍在，因此 `CarrotRenderer3D.onSurfaceCreated` MUST 立刻 `engine.mask.markAllDirty()`，保证重建前削掉的那片被整张覆盖一次。

#### Scenario: 一帧只发一次上传

- **WHEN** 一次拖动同时跨过 u 接缝，脏矩形合并成接近整行宽的一块
- **THEN** 该帧只产生 1 次 `glTexSubImage2D`（此前是逐行、最多 360 次），上传字节数仍等于 `w × h`，削痕位置不出现「相邻行数据串进来」的错位

#### Scenario: 上下文重建后旧削痕不丢

- **WHEN** 玩家削到 60% 时切后台，EGL 上下文被销毁并重建
- **THEN** 回到前台后画面上仍是 60% 的削痕状态（与 HUD 读数一致），不出现「覆盖率 60%、画面上全橘皮」的失同步

#### Scenario: 脏矩形不合法时兜底整张重传

- **WHEN** 传入的脏矩形出现反向（`col1 < col0` 或 `row1 < row0`）
- **THEN** 记一条 W 日志并 `markAllDirty()`，下一帧整张重传；那块 texel 不会因为「脏区已被取走」而永远不同步

### Requirement: 顶盖必须是平顶切口而不是球冠

`CarrotMeshBuilder` 的顶端 MUST 是「平顶切口 + 圆角过渡」：顶环半径 `r0 · (TOP_FLAT_RATIO + (1 − TOP_FLAT_RATIO) · cos(a))`，`TOP_FLAT_RATIO = 0.45`；极点 y MUST 与该首环同高（`top + capH · sin(75°)`），`MUST NOT` 高于首环。

顶点绕序 MUST 保持 `(apex, j+1, j)` 不变。`MUST NOT` 用「翻绕序」去修形状：翻了之后法线与绕序相反、背面剔除会把可见面剔掉，光照发暗。

历史：旧实现 `r0 · cos(a)` 是球冠、极点半径恒为 0。帽高 `0.45` 时球冠饱满、蒂盘盖住顶点，看不出问题；帽高砍到 `0.20` 后球冠变扁、顶点裸露，就成了一根尖顶 / 漏斗。

#### Scenario: 首环半径含平顶比例

- **WHEN** 取顶端帽面最上一环（`a = 75°`）的顶点半径
- **THEN** 它等于 `r0 · (0.45 + 0.55 · cos 75°)`，`MUST NOT` 等于 `r0 · cos 75°`（球冠口径）

#### Scenario: 极点与首环同高

- **WHEN** 比较顶端极点顶点与首环顶点的 y
- **THEN** 两者相等（误差 ≤1e-4），顶面是一个平盘；极点 `MUST NOT` 高出首环（那会读作漏斗）

#### Scenario: 绕序不许被翻转

- **WHEN** 检查顶端扇形的三角形绕序与顶点法线
- **THEN** 每个三角形的绕序与顶点法线 `(0, 1, 0)` 同向（`dot > 0`）；翻绕序会让法线与绕序相反、光照发暗

### Requirement: 轮廓量测工具必须只量胡萝卜

`tools/measure_carrot_silhouette.py` 的轮廓判定 MUST 用「橙色系」判据（`r > 110 && r − b > 45 && r >= g`），`MUST NOT` 用「与背景色的差」。

原因：后者会把右上角 HUD 文字与底部投影阴影一起算进前景。实测后果是长径比 `3.178` 被算成 `2.694`、顶端 4% 宽度 `0.792` 被算成 `0.000`、蒂盘识别为 0 像素——三个错读数同一个根因，且曾导致一次「形状坏了」的误判与一轮白改。

#### Scenario: HUD 与阴影不计入轮廓

- **WHEN** 用该脚本量一张带 HUD 文字（右上角）与底下投影（底部）的真机截图
- **THEN** 轮廓只覆盖胡萝卜本身：长径比读数为 `3.178`（判据 3.10–3.50），顶端 4% 宽度为 `0.792`，蒂盘黄绿像素不为 0

#### Scenario: 灰白与灰阶像素天然排除

- **WHEN** 截图里存在灰白 HUD 文字、灰阶阴影、浅灰背景渐变
- **THEN** 它们都不满足 `r > 110 && r − b > 45 && r >= g`，不进入任何一行轮廓的左右边界

### Requirement: 应用外壳必须有独立图标与中文名

`AndroidManifest.xml` MUST 配置 `android:icon="@mipmap/ic_launcher"`，五档 mipmap（mdpi/hdpi/xhdpi/xxhdpi/xxxhdpi）MUST 由 `assets-src/logo/` 主图生成；`android:label` MUST 为「削胡萝卜」。

历史：此前 manifest 从未配过 `android:icon`，装机后一直是系统默认的安卓机器人图标。

#### Scenario: 桌面图标不是系统默认

- **WHEN** 在真机上安装 `dist/削胡萝卜-v1.0.apk`
- **THEN** 桌面图标是胡萝卜 logo（五档密度各不相同、都不是系统默认图标），应用名为「削胡萝卜」
