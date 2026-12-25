## Context

实现方**没有任何对话上下文**，本文件自解释。

### D0 口径重定标（2026-12-24）：对齐 `fix-peel-completion-accuracy` 的 100% 完成口径

本变更 2026-12-03 起草时的判据建立在 `COVERAGE_COMPLETE = 0.96`、`CELL_PEELED_THRESHOLD = 0.35` 之上。2026-12-04 归档的 `fix-peel-completion-accuracy` 把两者收敛为 **1.0 / 0.50**（用户口径「必须削到 100% 才算完」），于是本变更的 0.96 / 0.35 / 24–32s / 20–28 遍口径全部失效：

- **`COVERAGE_COMPLETE` 1.0**：固定 6 行横划协议（单向、`DUR = 150`、`GAP = 1000`）实测在 **180 条**后最高只到 0.990–0.991（`/tmp/measure-feel`），永远到不了 100%——这正是 `peel-completion` 写明的「单一方向卡 99.x% 是正确行为」，不是死局。
- **完成协议改用已验收的混合协议**（即 `tools/peel-100pct-device.sh` 的做法）：每 10 刀 = 6 刀竖划 `x = 400..800`（`y 470 ↔ 2240`，`DUR = 230`）+ 4 刀斜划，走满 80 刀后每轮补一遍双向横划（`y = 520..2200` 步长 168）；判据仍是 `advance=` 出现（= `coverage = 1.0`）。真机 344e9023 三次实测 **64 / 64 / 102 刀、32 / 32 / 48 秒**（刀数与自转相位有关，所以给 40–160 刀的区间；`fix-peel-completion-accuracy` 的归档记录为 110–150 刀）。
- **「外缘放缓不许把削皮加速到失真」的守卫**保留为两问：① 完成协议刀数 ∈ [40, 160]；② 固定 6 行横划协议首笔到 `coverage ≥ 0.96` ≤45 秒（实测 35.9 秒）。
- **阈值口径同步**：`CELL_PEELED_THRESHOLD` 0.35 → 0.50，于是「贴边擦过」的判据从 12 次过线、6 次不到 改成 **16 次过线、12 次不到**（`0.55 × 0.1^1.2 × 12 ≈ 0.41 < 0.50`；`PeelMaskTest.brushEdgeIsForgivingButNotInstant` 已按 0.50 断言）。
- **开关一致性判据**：原先的「静音态与有声态完成时间差 ≤1s」在 100% 口径下不成立（同一协议刀数会差 38 刀以上），改为「两趟都必须 40–160 刀内到 100%、刀数差 ≤60 刀、`muted=true`、帧时间中位 ≤16.7ms」。
- **慢划 / 快划段必须在干净胡萝卜上跑**：旧脚本接在「固定协议卡在 0.98」之后直接划，`gained = 0` → `tear = 0`（快划 8 次一条都不破，实测 `fast.log` 里 `hit=0 gained=0`）。现在慢划段前 `am force-stop` + 冷启动拿一根新的。


### 现在的实现（已归档、已真机验证）

| 环节 | 现状 |
|---|---|
| 触摸 | `CarrotGlView.onTouchEvent`（UI 线程）只记坐标与 `fingerVx`，`queueEvent` 投到 GL 线程；`ACTION_MOVE` 里已经算出 `dx / dy / dtSec`，**速度信息现成，只是没往削皮链路传** |
| 削皮 | `CarrotRenderer3D.submitStroke(fromX, fromY, toX, toY)` → `PeelEngine.applyStroke(...)` 按 `STROKE_STEP_DP = 6dp` 补点 → 每点 `CarrotCamera.pick(pose, px, py)` 拿 `SurfaceHit(u, v, point, normal)` → `CarrotGeometry.uvAt(v, u·360)` 转纹理 uv → `PeelMask.stamp(u, v)` |
| 笔刷 | `PeelMask.stamp` 内椭圆距离 `d`，累加 `(1−d)^1.5 × BRUSH_STRENGTH(0.55)`，`accumulate()` 维护侧面带已削计数（阈值 `0.50`，2026-12-24 重定标，原 0.35；见 D0）与脏矩形；指数 `1.5` 是**写死在 `stamp()` 里的字面量** |
| 覆盖率 | 侧面带 `v ∈ [0.03, 0.97]` = 360 行 × 512 列 = 184,320 texel；`COVERAGE_COMPLETE = 1.0`（2026-12-24 重定标，原 0.96；见 D0）；渲染侧 `PEEL_EDGE_LO = 0.34` / `PEEL_EDGE_HI = 0.50` 把掩码值映射成"露多少果肉" |
| 音效 | `SandSynth`（纯 Kotlin）单路：白噪声 → 二阶带通（`f = 1200 + 2200·v`、`Q = 0.9`）→ 6ms 起音 / 55ms 释音 + 12Hz 抖动；`SandAudioPlayer` 在写线程每 10ms 写 441 帧，音量 `0.25..0.9 × 系统媒体音量` |
| 震动 | `Haptics.tryVibrate(nowMs)`：`shouldFire` 节流 50ms、`createOneShot(15ms, DEFAULT_AMPLITUDE)`，由"本段新增已削 texel > 0"直接触发 |
| 皮屑 | `PeelSheet3D.spawn(x,y,z)`：一次削除 1 片，弧长 `0.20–0.30` 世界单位、宽 `0.044–0.054`，重力/自转/阶梯槽位落地堆叠 |
| 计数器 | `CarrotRenderer3D.submitStroke` 返回 `gained`（本段新增已削 texel），`CarrotGlView` 据此决定是否震/发声；`PeelStats` + `SharedPrefsPeelStatsStore`（`peel_stats`、`commit()`）存今日/累计根数 |

### 本变更要解决的五个"没有"

1. 没有硬度（几何全身均匀，削除效率全身相同）；
2. 反馈只有一档（音效单层、震动单一强度）；
3. 皮不会断（固定 1 片、固定弧长）；
4. 擦边不算削（外缘衰减太陡）；
5. 没有开关（静音 / 关震动无入口）。

## Goals / Non-Goals

**Goals**

1. 一张**硬度场**，同时是几何凸起与削除阻力的唯一真源，错位量可量化（≤4° / 0.015）。
2. 三通道（削除效率 / 音色 / 震动）由同一 `(h, v)` 驱动，且阻力**只能**表达为"同距离削得少"。
3. 皮断裂：按速度 × 硬度判定，成 2 片，**对削除量零影响**。
4. 音效三层（摩擦 / 硬度 / 事件）与震动三档，且 1 秒占空比 ≤200ms、长滑自动稀疏化。
5. 静音与震动两个独立开关，持久化，默认「不静音 / 开震动」。
6. 笔刷外缘放缓，中心与覆盖率口径一字不动；完成协议（100%）刀数落在 40–160 刀，固定横划协议 45 秒内推到 ≥0.96（见 D0）。
7. 全部判据可量化：JVM 单测直接断言数值，真机由 `tools/feelcheck.sh` 一条命令判定。

**Non-Goals**

- 不改形体比例、材质光照、贴图派生、相机、自转、换根转场；
- 不做"完美削皮"的评分与展示（本批只采集 `tearCount` / `continuousStreak` / `bestStreak`）；
- 不加任何网络、外部音频素材、物理引擎、新依赖；
- 不做多指、不做手势识别、不引入振动波形序列（`VibrationEffect.Composition`）；
- **不做轮廓外吸附**：`CarrotCamera.pick` 未命中（手指已离开轮廓）时仍然不削，容错只加在"笔刷外缘"，不加在"拾取范围"。理由是吸附会让削痕与手指脱离，"我明明没碰到它也掉了"比"擦边不掉"更难受；
- 不改 `PeelMask` 的纹理分辨率、侧面带定义与覆盖率分母。

## Decisions

### D1 手感信号单源：`PeelFeel`

**决定**：新增 `peel/PeelFeel.kt`（纯 Kotlin，零 `android.*`），它是唯一把 `(h, v)` 翻译成三条通道参数的地方：

```
h  = NoduleField.hardnessAt(uV, vTex)          // 采样点见 D3
v  = distPx / dtMs                              // 该触摸段的 px/ms（D5）
g  = 1 − RESISTANCE_PEEL_DROP · h               // 削除效率乘子，0.30
fC = SAND_CENTER_BASE(v) − SOUND_HARDNESS_FREQ_DROP_HZ · h
q  = FILTER_Q + SOUND_HARDNESS_Q_GAIN · h
aG = 1 + SOUND_HARDNESS_GAIN · h                // 叠在速度音量上
tier = when { tear -> TEAR; h ≥ NODULE_HARD_THRESHOLD -> NODULE; else -> SMOOTH }
```

**备选与否决**

| 方案 | 否决理由 |
|---|---|
| 三条通道各算各的（音效读速度、震动读 texel 增量、削除读硬度） | 这正是现状，会出现"音色变了削除没变"的分叉；且 `gained` 是**滞后量**（一帧后才看得见），无法与当次触摸段对齐 |
| 用"降低帧率/插帧等待"模拟阻力 | 手感上等同卡顿，直接违反既有 `≤16.7ms` 性能判据；且 120Hz 设备上会被读作"手机卡了" |
| 把阻力做成"手指位移被吃掉"（触摸坐标回弹） | 会让削痕与手指错位，破坏既有需求「锥度柱体上手指与削痕不错位」 |

**边界**：`h` 与 `v` 必须在**同一次落笔**内取，日志一行同时打印，验收据此判"同源"（规格场景 1）。

### D2 结节方案：**选 B（纯程序化 + 单张常量表）**，否决 A（烘焙硬度纹理）

**决定**：`peel/NoduleField.kt` 持有唯一一份结节常量表，并同时提供 `bump(u, vTex)`（几何增量，占半径比例）与 `hardnessAt(u, vTex)`（0..1）。`CarrotMeshBuilder.relief()` 与 `PeelMask.stamp()` 都调它。

```
NODULE_COUNT = 4
结节表（u = j/96；vTex = CAP_UV_SPAN + k/96·(1 − 2·CAP_UV_SPAN)，
       **故意落在网格顶点上**：j 是绕圈的段号，k 是主体的环号）
  i=0: j = 9  → u = 0.093750, k = 27 → vTex = 0.294375
  i=1: j = 37 → u = 0.385417, k = 50 → vTex = 0.519583
  i=2: j = 60 → u = 0.625000, k = 19 → vTex = 0.216042
  i=3: j = 82 → u = 0.854167, k = 68 → vTex = 0.695833
NODULE_RADIUS_U = 0.030   // 圈（10.8°；屏上直径约 111px，跨度约 5.8 段）
NODULE_RADIUS_V = 0.025   // 屏上直径约 91px，跨度约 5.1 环
NODULE_BUMP     = 0.012   // 相对局部半径
核：du = wrapTexelDelta(u − u_i) / R_u（环形最短距离），dv = (vTex − v_i) / R_v
    d² = du² + dv²；d ≥ 1 → 0
    w = (1 − smoothstep(0, 1, d))      // 边缘一阶导为 0，不出现锥形硬边
bump     = NODULE_BUMP · w
hardness = NODULE_HARDNESS_BASE(0.10) + NODULE_HARDNESS_PEAK(0.80) · w
```

**为什么把结节中心对齐到网格顶点**：`CarrotMeshBuilder` 的顶点只落在 `u = j/96`、`vTex = 0.03 + k/96·0.94` 上（`SEGMENTS = RINGS = 96`，柱身 v 线性映射到 `[0.03, 0.97]`）。若结节中心落在两个顶点之间，峰值永远采不到（1.2% 的凸起会被稀释成 0.9% 甚至更低），"峰位对齐"与"峰值 ≥0.010"两条测试就变成在测采样运气。按上表取 `(j, k)` 后，每颗结节的中心都**恰好是一个顶点**，角向 5.8 段 / 纵向 5.1 环跨越核半径，形状与硬度在 JVM 里可复现。

**为什么 vTex 而不是柱身参数 v**：`PeelMask` 的行就是纹理 v（`vTex = (row+0.5)/MASK_V`），而 `CarrotMeshBuilder` 的每个 `Ring` 本来就带 `vTex`。两者用同一套 v 就**不需要任何换算**，"同源"从"靠文档保证"降级为"靠类型保证"（都是 0..1 的纹理 v）。柱身参数 v 只用于既有的 1.4% 起伏，与结节无关。

**为什么不选 A（烘焙一张硬度图）**

| 维度 | A（烘焙纹理） | B（程序化常量表） |
|---|---|---|
| 消费者 | 只有 CPU 的 `stamp()` 循环（着色器不用硬度） | 同 |
| 新增产物 | 需 `assets-src/` 增加生成脚本 + PNG + 加载 + 上传 + 显存 | 无 |
| 对齐风险 | 生成脚本与 mesh 各自实现一次结节公式 → **两套实现，天然会漂** | 同一个 `bump()`/`hardnessAt()`，只有一个实现 |
| JVM 可测 | 需读 PNG（Android 侧解码，破坏纯 JVM 用例） | 直接断言数值 |
| 修改成本 | 改结节要重跑脚本 + 重打包 | 改一行常量 |

A 的好处（可在 GPU 里按硬度做着色）本变更用不到——硬度不参与着色，凸起靠网格法线。因此 B 在**每一项上都更优**，选 B。

**同源保证（可执行）**：`NoduleFieldTest` 断言两次映射的峰位一致——对网格顶点求 `radius / halfWidthAt(v) − 1`，找 4 个局部峰值，与 `NODULE` 表比对角向 ≤4°、纵向 ≤0.015；并断言这些位置的 `hardnessAt ≥ 0.85`、结节中垂点 ≤0.15。规格场景 2.1 就是这条测试的文字版。

**取峰必须关掉既有格点起伏**：既有 `relief()` 的峰值是 1.4%，结节是 1.2%，如果一起算，局部峰值会被 1.4% 的噪声推到别处，"峰位对齐"这条判据就测不出真东西。因此 `CarrotMeshBuilder.build()` 增一个**仅供测试**的开关 `applyBaseRelief: Boolean = true`：测试用 `build(applyBaseRelief = false)` 得到"只有结节"的网格再取峰。生产路径永远走默认值 `true`（既有 `CarrotMeshBuilderTest` 的 relief 用例也不受影响）。

**幅度上限的由来**：既有需求规定 `max|relief| ∈ [1%, 3%]`。现有格点项峰值 1.4%，结节 1.2%，总峰值 2.6% —— **留 0.4% 余量**。1.2% × 296px（真机半径）= 3.5px 半径增量，但法线扰动让它在光照下明显；再大就会突破 3% 并读作"疙瘩"。

### D3 硬度采样粒度：**逐 texel 解析求值**，不做缓存数组

**决定**：`PeelMask.stamp(u, v, resistance)` 在遍历笔刷内的每个 texel 时，用该 texel 的 `(uTexel, vTexel)` 求 `h`，`accumulate` 的增量为：

```
delta = (1 − d)^BRUSH_FALLOFF_EXPONENT × BRUSH_STRENGTH × (1 − RESISTANCE_PEEL_DROP · h)
```

**为什么不按笔刷中心取一个 h**：笔刷覆盖约 3.9k texel，横跨角向半径 20°（直径 40°）× 纵向 0.114 v，而结节直径只有 21.6° / 0.05 v —— 一个笔刷会横跨约两颗结节。按中心取一个 h 会出现"笔刷一半压在结节上、整笔都按结节算"或反过来，正是"看起来凸起但削起来不硬"的另一种形态。

**成本**：每 texel 4 个结节 × (1 次环形折叠 + 1 次 hypot² 比较) ≈ 20 flops；一帧按 8 笔算 ≈ 3.9k × 8 × 20 = 0.6M flops，真机可忽略。缓存一张 512×384 的 `FloatArray` 需要 786KB 且要在 `reset` 时判断是否失效，收益不成比例，否决。

### D4 阻力的量级与**可达性**证明

`RESISTANCE_PEEL_DROP = 0.30`：`h = 0.90` 时乘子 0.73，`h = 0.10`（全身基线）时 0.97。

**为什么敢动 `BRUSH_STRENGTH` 的乘子**：完成判定的可达性依赖"边缘 texel 能被反复累加到 0.50"（2026-12-24 重定标），而结节只覆盖 4 个约 21.6°×0.05v 的椭圆小块（占侧面带面积 `4 × π × 0.030 × 0.025 / 0.94 = 1.0%`），且掩码值**饱和在 1.0**，多划两遍就补回来。

**可达性由测试兜底（不是靠推理）**：`PeelEngineTest` 新增用例——把硬度固定为 1.0（最坏情况），按"覆盖全部 u（每 6° 一列）× 全部 v（每 0.02 一行）× 3 遍"的协议落笔，断言 `coverage ≥ 1.0`（100% 口径）。若这条红了，说明阻力吃掉了可达性，必须先降 `RESISTANCE_PEEL_DROP`。

### D5 断皮：阈值随硬度递减，且**零惩罚**

**判定**（`peel/TearModel.kt`，纯 Kotlin）：

```
vTear(h) = TEAR_SPEED_SOFT_PX_PER_MS(2.6) − (2.6 − 1.3) · h        // px/ms
shouldTear = 本段 gained > 0  &&  v ≥ vTear(h)
plan: tear → pieces = 2, arcScale = 0.55；否则 pieces = 1, arcScale = 1.0
```

依据：真机 1220px 宽，正常拖动 300–900 px/s = 0.3–0.9 px/ms；"甩一下"实测 2–4 px/ms。取 2.6 作软处阈值 = "明显甩才断"，1.3 作硬处阈值 = "快一点就断"，中间线性。

**零惩罚是硬约束，实现方式**：断皮决策发生在 `submitStroke` 里 **`gained` 已经算完之后**（`engine.applyStroke` 先跑完、掩码已经变了），断皮只决定"生成几片、每片多长"。因此数学上不可能回退削除量。用例直接断言：同一条轨迹开/关断皮，`mask.peeledTexelCount` 增量差为 0。

**否决的写法**：把断皮挂在 `applyStroke` 内部、按"断皮次数"降权后续落笔 —— 玩家会读作"断了反而削不动"，被明确禁止。

### D6 音效三层：在同一 `SandSynth` 内做，不开多实例

**决定**：

1. **硬度层**只改滤波系数（`f −= 500·h`、`Q += 0.45·h`）与增益（`×(1 + 0.12·h)`）——仍是同一个 biquad，无额外成本，且**音色**与**音量**解耦（音量主体仍由速度决定，规格要求硬度不主要靠音量表达）。
2. **事件层**旁路叠加：`SandSynth.triggerEvent(TEAR | LAND)` 把一次性包络（TEAR 60ms、LAND 25ms）+ 独立带通写进 `nextSample()` 的混合项。同一时刻只保留 1 个未播完的事件（新事件覆盖旧事件），避免连续断裂堆成一段长音。
3. **静音**在 `SandAudioPlayer` 侧实现为"写零样本"，`SandSynth` 的包络路径不变（仍 150ms 淡出，防爆音）——这与既有"禁止硬停"一致。

**为什么不开两个 `SandSynth` 实例**：写线程是单线程、441 帧/写；两个实例各自维护 12Hz 抖动相位与噪声状态，混合后相位对齐无从验证（JVM 断言会变成"大概对"）；且事件层本身极短，塞进同一条链路更省。

**可测性（这是选择这套实现的第二个理由）**：`renderFloat` 已经输出给单测分析，`<800Hz 能量占比`、`事件窗口能量/稳态能量`、`只发一次` 都能在 plain JVM 断言，不需要真机录音。

**音色可测的判据**：同速度 `h=1` 对比 `h=0`，`<800Hz` 能量占比上升 ≥15%。为什么是 800Hz：`h=0` 时中心频率 1200+2200v，`h=1` 时降到 700+2200v，800Hz 分界能同时吃掉"中心频率下移"与"Q 变高后低频裙边变厚"两件事。

### D7 震动：三档 + 稀疏化 + **1 秒总时长预算**

**决定**：`haptic/HapticPlanner.kt`（纯 Kotlin，零 `android.*`）持有全部决策状态：

```
state: lastFireMs, continuousSinceMs, windowStartMs, windowFiredMs
tier → (durationMs, amplitude, minIntervalMs)
  SMOOTH (10, 48, 70ms；连续 ≥1500ms 后 140ms)
  TEAR   (12, 130, 50ms)
  NODULE (20, 210, 50ms)
plan(nowMs, tier, continuous):
  1) nowMs − lastFireMs < minInterval → 跳过
  2) 若 nowMs − windowStartMs ≥ 1000 → windowStartMs = nowMs, windowFiredMs = 0
  3) windowFiredMs + duration > 200 → 跳过（不排队）
  4) 放行：windowFiredMs += duration, lastFireMs = nowMs
```

**为什么用"总时长预算"而不是"次数上限"**：三档时长不同（10/12/20ms），按次数限制会让"结节密集"时占空比翻倍；按总时长才真正锁住"马达开着的比例 ≤20%"。

**为什么 200ms**：顺滑档 10ms / 70ms = 14.3%，加稀疏化后 7%；留出结节与断裂的插入空间到 20% 上限。300ms 时真机仍读作"贴着震"，200ms 是本轮取的上限。

**三档时长全部落在 10–20ms**：这是既有需求的口径（原文「10–20ms」），`HAPTIC_SMOOTH_DURATION_MS` 取 10（下界）而不是 8，就是为了**不改既有口径**。

**阈值 0.55 的由来**：`h = 0.10 + 0.80w`，`w ≥ 0.5625` 即"进结节核的一半以上"；按核函数换算约在结节半径的 35% 以内，读作"压在凸起上"。

**既有 API**：`Haptics.shouldFire(nowMs, lastMs)` 与 `HapticPlanner` 共存（`HapticsTest` 的 4 条既有用例不动），`Haptics.tryVibrate` 改为走 planner；`HAPTIC_DURATION_MS = 15` / `HAPTIC_MIN_INTERVAL_MS = 50` 保留（后者被 planner 当作"同档最小间隔"的下限）。

**已知退化**：部分 ROM 忽略 `createOneShot` 的 amplitude（MIUI 尤其），三档退化为"时长不同"。这是设备限制，验收记录里写明，不改需求。

### D8 容错：指数 1.5 → 1.2（不是 1.0）

| d | `(1−d)^1.5` | `(1−d)^1.2` | 提升 | 说明 |
|---|---|---|---|---|
| 0 | 1.000 | 1.000 | 1.00× | 中心**不变**（0.55） |
| 0.5 | 0.354 | 0.435 | 1.23× | 中段小幅提升 |
| 0.75 | 0.125 | 0.190 | 1.52× | |
| 0.9 | 0.032 | 0.063 | 2.00× | 单次 0.0174 → 0.0347；**16 次到 0.50（≈0.52），12 次仍不到（≈0.41）** |

**为什么不是 1.0**：`d = 0.5` 处变成 0.55（1.55×），笔刷整体有效面积涨得太多，按面积积分估算覆盖率上涨会快 ~25%，完成时间可能掉到 20s 以下，且"一擦就掉一片"会削弱"越准越快"的成就感。1.2 是"外缘翻倍、中段 +23%"的折中。

**覆盖率口径为什么不会乱**：`CELL_PEELED_THRESHOLD`(0.50，2026-12-24 重定标；原 0.35) 与 `PEEL_EDGE_LO/HI`(0.34/0.50) 关系没变（两者严格相等），改的只是掩码值增长的**速度**。渲染看到的仍是同一个 `smoothstep(0.34, 0.50, mask)`，因此"算作已削"与"看着露果肉"的对应关系不变；变的是"同一段轨迹留下的软边界略微变宽"，这在此前需求里是被允许的方向（要求是"过渡宽度 ≥1 个网格宽、单调渐变"，放宽只会更宽更软）。

**守卫（2026-12-24 重定标，见 D0）**：完成协议（混合竖/斜/横划）40–160 刀到 100%（实测 64 / 64 / 102 刀）；固定 6 行横划协议首笔到 `coverage ≥ 0.96` ≤45 秒（实测 35.9 秒）。越界先调 `RESISTANCE_PEEL_DROP`，再考虑回到 1.5；**禁止**动 `COVERAGE_COMPLETE` / `CELL_PEELED_THRESHOLD` 或放宽爬升判据。

### D9 开关：独立 store，复用"注入 store + commit"这套模式

**决定**：`ui/PeelSettings.kt`（纯 Kotlin：`soundMuted` / `hapticsEnabled` + 变更回调）与 `ui/SharedPrefsPeelSettingsStore.kt`（`peel_settings`，`commit()`）。

```
KEY_SOUND_MUTED    = "soundMuted"     默认 false
KEY_HAPTICS_ENABLED= "hapticsEnabled" 默认 true
```

**为什么另开 store 而不是扩 `PeelStatsStore`**：`PeelStatsStore` 只有 `getInt/putInt/getString/putString`，且 `PeelStats` 的语义是"根数计数"，塞布尔开关会让跨天归零逻辑与开关读写搅在一起；另开一个 20 行的 store 更安全，也仍然是同一个 `SharedPreferences` 机制（spec 要求"同一套机制"，不是"同一个文件"）。

**HUD 布局**：现有三行（`削皮 N%` / `换一根` / `今天 N 根 · 累计 N 根`）下**再加两行**开关，整块仍在右上角、`wrap_content`、右对齐、不越屏幕中线；容器 `isClickable = false` 保持不变（否则会吃掉空白处的削皮触摸）。开关文案随状态变化（`静音：关` / `静音：开`），并用与「换一根」同一套描边样式，选中态换底色（`0x2EFFFFFF` → `0x66FFFFFF`），保证截图可判。

### D10 冒烟脚本契约（`tools/feelcheck.sh` + `tools/feelcheck.py`）

一条命令：

```bash
JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" \
ANDROID_HOME="$HOME/Library/Android/sdk" tools/feelcheck.sh
```

做四件事，全过退出码 0、任一不过退出码 1 并打印 `FAIL <判据> 实测=… 期望=…`：

1. `./gradlew testDebugUnitTest`（JVM 层：`NoduleFieldTest` / `TearModelTest` / `HapticPlannerTest` / `PeelSettingsTest` / `PeelFeelTest` + 既有 84 条）；
2. 装机并启动，用 `adb shell input swipe` 依次跑：**完成协议**（混合竖/斜/横划，到 `advance=` 停）、**固定横划爬升回归**（6 行 × 8 遍）、**冷启动后**慢划 8 次（`duration=900`，期望不裂断）、快划 8 次（`duration=120`，期望断裂）、**结节区定点划**（期望 `h ≥ 0.85` 且 `tier=NODULE`）；开关点击后在「静音 + 关震动」下再跑一遍完成协议；
3. 解析 `adb logcat -d -s PEEL`，逐项判定：完成协议 40–160 刀到 100%（`advance=` 出现、`coverage=1.000`）、固定横划首笔到 `coverage ≥ 0.96` ≤45 秒、`tear=1 pieces=2` 出现次数 ≥6、慢划段 `tear=0`、`h` 峰值 ≥0.85、`hapticMsWindow` 每秒 ≤200、`coverage` 单调不减；
4. `adb shell dumpsys gfxinfo com.carrot.peeler framestats` 取帧时间中位数 ≤16.7ms。

**为什么用 logcat 而不是截图**：这些判据是**时序量**（断没断、几片、占空比），截图取不到；视觉判据（结节不破坏轮廓、HUD 两行开关）由 `tools/lookcheck.py` + 截图另行判定，两者互补。

### D11 推断口径（待确认）与开放问题

**推断口径（待确认，不影响规格骨架，均为可调参数/布局选择）**

| 编号 | 推断内容 | 依据 | 若否决的影响 |
|---|---|---|---|
| I1 | 默认值「不静音、开启震动」 | 首次进入应听见反馈，否则会以为坏了 | 改成默认静音只需改两个常量与一条用例 |
| I2 | 开关放在 HUD 右上角第四、五行 | HUD 是唯一已有 UI 容器，且已避开胡萝卜主体 | 挪位置要重拍 HUD 截图判据 |
| I3 | `continuousStreak` 以"产削次数"为单位（不是 texel 数/秒数） | 下一批「完美削皮」要有整数连击感 | 换单位要改采集口径与用例 |
| I4 | 断皮阈值 2.6 / 1.3 px/ms | 真机甩手实测 2–4 px/ms | 阈值纯调参 |
| I5 | 结节数 4、幅度 1.2% | 兼顾"摸得到"与"不突破 3% 起伏上限" | 改常数 + 重跑外观判据 |
| I6 | 硬度音色参数 −500Hz / Q+0.45 / 增益+0.12 | 听感目标"更闷更涩" | 纯调参，用例判据（≥15% 低频占比）不变 |

**开放问题（不影响本批实现，留给下一批）**

1. 落地音是否应按皮堆高度变化（越高越闷）——本批固定单一音色；
2. `continuousStreak` 是否需要跨根累计（本批只本根、换根清零）；
3. 转场（FINISHED/LEAVING/ENTERING）期间点开关是否应该被忽略——本批允许，无副作用。

## Risks / Trade-offs

| 风险 | 概率 | 缓解 |
|---|---|---|
| 容错放宽导致完成刀数掉出 40–160 刀 / 固定横划爬升过快过慢 | 中 | 规格把区间写成硬判据，`feelcheck` 直接判；越界先调 `RESISTANCE_PEEL_DROP`，禁止动阈值或放宽判据 |
| 4 个结节破坏轮廓判据（长径比 / 4%–99% 宽度表） | 中 | 幅度上限 1.2%、叠加后 ≤3%；任务里强制跑 `tools/lookcheck.py` 九项回归 |
| 硬度逐 texel 采样拖慢 stamp 循环 | 低 | 每 texel 仅 4 个结节的距离比较；帧时间判据由 `gfxinfo` 兜底 |
| MIUI 忽略 amplitude，三档退化为三档时长 | 高 | 验收记录写明实测；不因此改需求；若完全无差别，后续再评估波形序列 |
| 事件层与摩擦层混音导致削波 | 中 | `PEAK = 0.85` 留余量；事件增益单独限幅；单测断言样本 ∈ [−1, 1] |
| 开关状态读写与 GL 线程竞争 | 低 | 开关在 UI 线程读写、以 `@Volatile` 字段投给 GL 线程（与 `gestureActive` 同模式）；落盘在 UI 线程 `commit()`（一次点击一次） |
| 断皮两片同时进飞行队列，极端下超过 `MAX_FLYING = 32` | 低 | 队列满时丢最旧（既有策略），断皮只让满得更快，不改变策略 |
| 在结节上按硬阈值分档出现"档位抖动"（`h` 在 0.55 附近来回） | 中 | 分档只在**本次落笔命中点**取一次值，不逐帧比较；且结节核边缘 `dh/dv` 最大处远离 0.55（`0.55` 对应 `w ≈ 0.56`，在核半径 35% 处） |

## 不许动的既有参数（MUST NOT 修改，验收会逐条 grep）

| 常量 | 值 | 位置 |
|---|---|---|
| `COVERAGE_COMPLETE` | 1.0（现行口径，由 `fix-peel-completion-accuracy` 收敛；本变更不得回退到 0.96） | `peel/PeelTuning.kt` |
| `CELL_PEELED_THRESHOLD` | 0.50（同上；须与 `PEEL_EDGE_HI` 相等） | 同上 |
| `BRUSH_RADIUS_THETA_DEG` | 20 | 同上 |
| `BRUSH_RADIUS_V_RATIO` | 0.114 | 同上 |
| `BRUSH_STRENGTH` | 0.55 | 同上 |
| `STROKE_STEP_DP` | 6 | 同上 |
| `OMEGA_IDLE_DEG_PER_SEC` | 20 | 同上（自转） |
| `SHOULDER_*` / `MIN_PROFILE` / `TIP_CAP_EXPONENT` / `LENGTH_TO_DIAMETER` / `TOP_CAP_HEIGHT_RATIO` / `SURFACE_RELIEF_MIN|MAX` / `BEND_RATIO` | 现值 | 同上（形体） |
| `PEEL_EDGE_LO` / `PEEL_EDGE_HI` | 0.34 / 0.50 | `render/RenderTuning.kt` |
| 光照 / 材质全部常量 | 现值 | `render/RenderTuning.kt` |
| `FINISHED_DURATION_MS` / `LEAVING_DURATION_MS` / `ENTERING_DURATION_MS` | 280 / 220 / 320 | `peel/PeelTuning.kt` |

**MUST NOT 修改的文件**：`peel/CarrotCamera.kt`、`peel/CarrotPose.kt`、`peel/CarrotGeometry.kt`、`assets-src/**`、`openspec/specs/**`（本变更只在 `changes/` 下写 delta）、`openspec/changes/archive/**`、`.codebuddy/skills/openspec-*`。
