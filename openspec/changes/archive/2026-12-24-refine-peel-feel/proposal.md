## Why

「把皮削下来」这件事现在**只有结果、没有过程**。一根胡萝卜 28 秒削完，全程的手感是一条平线：

- **硬度不存在**：`CarrotMeshBuilder.relief()` 是 1.4% 的低频起伏，环向均值为 0、全身均匀，几何上**没有"这里更难削"的位置**；`PeelMask.stamp()` 对每个 texel 落同一份 `(1−d)^1.5 × 0.55`，跨越全身任何位置削除效率完全一样。
- **反馈只有一档**：每次产生新削除 texel 就震一下（`HAPTIC_DURATION_MS = 15`、`HAPTIC_MIN_INTERVAL_MS = 50`）、放一层砂纸声（`SandSynth` 单带通，中心频率只随速度走）。高速来回划时马达按最小间隔连续点，**真机上手感是一片糊的嗡鸣**，没有"这一下轻、那一下重"的区别。
- **皮没有"断"这回事**：`PeelSheet3D.spawn()` 一次削除固定 1 片、固定弧长。手指甩过去和慢慢蹭过去，落下来的皮一模一样，真实感缺一大块。
- **容错只在拾取那一层**：手指偏出轮廓就不削（这已经够用），但**贴边擦过**时笔刷外缘 `d = 0.9` 处单次只有 `0.55 × 0.1^1.5 = 0.017`，要 20 次才能到已削阈值 0.35 —— 玩家读作"我明明划到了，怎么不掉"。
- **没有开关**：`MainActivity` 只接了进度、换根、计数三件事。玩家在会议室想静音、或者嫌震动麻，**没有任何入口**。

用户本轮提的六条（容错 / 阻力随结节变化 / 削断皮 / 音效分层 / 震动随动作分级 / 静音与单独关震动）指向同一件事：**给"削"这个动作补上过程信息**。这是"手感根基"，也是下一批「完美削皮」的输入（连续不断的记录本批只采集、不上屏）。

## What Changes

引入一张**唯一的硬度场** `NoduleField`（UV 与 `PeelMask` 同坐标系），让"结节"同时具备几何意义与削除意义，并用同一个信号（硬度 `h` + 速度 `v`）驱动三条通道：

| 通道 | 现在的行为 | 本变更之后 |
|---|---|---|
| 削除效率 | 全身相同 | `× (1 − 0.30·h)`，硬处（`h = 0.90`）同样滑动距离削掉的 texel 少 27% |
| 音色 | 单层，只随速度变亮 | 三层：基础摩擦（速度）+ 硬度层（低频 +14%、Q 0.9→1.35）+ 事件层（断裂 / 落地，一次性） |
| 震动 | 单档 15ms / 最小间隔 50ms | 三档：顺滑 10ms 弱幅、断裂 12ms、结节 20ms 强幅；1 秒滚动窗口总时长 ≤200ms；连续 1.5s 后自动稀疏化 |

**MUST NOT 用降低帧率、掉帧、卡顿来模拟阻力**：阻力必须是"同样距离削得少"，帧率判据保持既有 `≤16.7ms` 中位。

同批落地四件配套：皮断裂（只改视觉呈现，**不影响削除量**）、连续不断记录（只采集）、全局静音与单独关震动（`SharedPreferences` 持久化）、笔刷外缘衰减从 `(1−d)^1.5` 放缓到 `(1−d)^1.2`（中心强度与覆盖率口径一字不动）。

## Capabilities

### New Capabilities

- `carrot-peel-feel`：削皮手感的三通道一致性（硬度 / 速度单源）、结节与硬度同源、皮断裂判定与无惩罚约束、连续不断记录、音效三层与事件音、声音与震动开关及其持久化、震动三档与占空比上限、笔刷边缘容错。

### Modified Capabilities

- `carrot-peeling`：两条需求的文字需要扩写，否则与新增开关冲突——
  1. **`沙沙音效（代码合成，无素材）`**：原文「玩家产生削除动作时系统 SHALL 输出沙沙声」在全局静音时不可能成立；补「静音开关关闭时不输出任何非零样本」与「硬度层参与音色」两段，其余（合成、无素材、150ms 静音、随速度变化）一字不改。
  2. **`震动反馈（短促且节流）`**：原文只有一档 10–20ms / ≥50ms，本变更加三档与占空比上限（三档时长仍落在 10–20ms、最小间隔仍 ≥50ms，**不放宽原文任何一条**；补「单独关闭震动后完全不震」一段）。

## Impact

**改动的文件（全部已存在于仓库）**

| 文件 | 改什么 |
|---|---|
| `app/src/main/kotlin/com/carrot/peeler/peel/PeelTuning.kt` | 新增手感常量组（`NODULE_*` / `RESISTANCE_PEEL_DROP` / `BRUSH_FALLOFF_EXPONENT` / `TEAR_*` / `SOUND_HARDNESS_*` / `HAPTIC_SMOOTH|TEAR|NODULE_*` / `HAPTIC_WINDOW_*`）；既有 6 组禁动常量一字不改 |
| `peel/NoduleField.kt`（新增） | 结节常量表 + `bump(u, v)`（几何增量）+ `hardnessAt(u, v)`（0..1，u 取环形最短距离）；纯 Kotlin |
| `peel/CarrotMeshBuilder.kt` | `relief()` 叠加 `NoduleField.bump()`，总起伏峰值仍 ≤3% |
| `peel/PeelMask.kt` | `stamp()` 衰减指数改读 `BRUSH_FALLOFF_EXPONENT`，逐 texel 采样硬度乘 `(1 − 0.30·h)` |
| `peel/PeelEngine.kt` | `applyStroke(...)` 增 `speedPxPerMs`（默认 0，旧调用不变）；新增 `tearCount` / `continuousStreak` / `bestStreak` 的采集与 `reset()` 清零 |
| `peel/TearModel.kt`（新增） | `shouldTear(speed, h)` 与 `plan()`（片数 / 弧长系数），阈值随硬度递减 |
| `render/CarrotRenderer3D.kt` | `submitStroke` 接速度，取命中点硬度 → 断皮决策 → 按片数生成皮屑；`gained` 口径不动 |
| `render/PeelSheet3D.kt` | `spawn(...)` 增弧长系数，断皮时生成两片短皮 |
| `audio/SandSynth.kt` | `setHardness()`（中心频率 −500Hz、Q +0.45）+ 事件层（断裂 / 落地，一次性包络） |
| `audio/SandAudioPlayer.kt` | 透传硬度与事件；静音时只写零样本、路径与淡出不变 |
| `haptic/HapticPlanner.kt`（新增） | 纯 Kotlin：三档参数、稀疏化、1 秒预算，返回 (是否触发, 时长, 幅度) |
| `haptic/Haptics.kt` | 改由 `HapticPlanner` 决策；`createOneShot(duration, amplitude)`；保留 `shouldFire` 供既有用例 |
| `ui/PeelSettings.kt` + `ui/SharedPrefsPeelSettingsStore.kt`（新增） | 静音 / 震动两个开关的纯逻辑与 `SharedPreferences` 持久化（`commit()`） |
| `ui/PeelHud.kt` + `MainActivity.kt` | HUD 增两行开关（文案随状态变化），Activity 读设置并接线 |
| `CarrotGlView.kt` | 每段算 `speedPxPerMs` 并透传；按 planner 结果震动；500ms 日志增 `h=` / `tear=` / `tier=` / `hapticMsWindow=` |
| `tools/feelcheck.sh` + `tools/feelcheck.py`（新增） | 冒烟脚本：JVM 用例 + 真机划动协议 + 判据汇总，全过退出码 0 |
| `app/src/test/kotlin/com/carrot/peeler/{peel,audio,haptic,ui}/` | 新增 `NoduleFieldTest` / `PeelFeelTest` / `TearModelTest` / `HapticPlannerTest` / `PeelSettingsTest`，并扩既有 `PeelMaskTest` / `SandSynthTest` / `CarrotMeshBuilderTest` / `PeelEngineTest` |

**不改动的文件（MUST NOT 触碰）**

- 削皮口径的六个既有常量：`COVERAGE_COMPLETE = 1.0`、`CELL_PEELED_THRESHOLD = 0.50`（两者由 `fix-peel-completion-accuracy` 收敛，本变更不得回退到 0.96 / 0.35，见 design D0）、`BRUSH_RADIUS_THETA_DEG = 20`、`BRUSH_RADIUS_V_RATIO = 0.114`、`BRUSH_STRENGTH = 0.55`、`STROKE_STEP_DP = 6`；渲染侧 `RenderTuning.PEEL_EDGE_LO = 0.34` / `PEEL_EDGE_HI = 0.50`
- 形体与材质常量（`SHOULDER_*` / `MIN_PROFILE` / `TIP_CAP_EXPONENT` / `LENGTH_TO_DIAMETER` / `TOP_CAP_HEIGHT_RATIO` / `SURFACE_RELIEF_MIN|MAX` / `BEND_RATIO`）与 `RenderTuning` 全部光照/材质参数
- 自转 `OMEGA_IDLE_DEG_PER_SEC = 20` / `SPIN_FOLLOW_*`、换根三段时长、`peel/CarrotCamera.kt`、`peel/CarrotPose.kt`、`peel/CarrotGeometry.kt`、贴图派生脚本 `assets-src/`
- `.codebuddy/skills/openspec-*`、`openspec/changes/archive/**`

**风险面**

- 笔刷外缘变缓会抬高覆盖率上涨速度。这是**设计内**的联动，但必须留在守卫区间内（100% 完成口径下：完成协议 40–160 刀到 100%、固定横划 45 秒内到 0.96，见 design D0），否则退回指数 1.5 或提高 `RESISTANCE_PEEL_DROP`，**不许**为此下调 `COVERAGE_COMPLETE`、上调 `CELL_PEELED_THRESHOLD` 或放宽爬升判据。
- 结节会在轮廓上引入 4 个局部凸起（≤1.2% 半径 ≈3.5px，屏上约 111×91px 的椭圆核），必须重新跑 `tools/lookcheck.py` 确认「长径比 / 4%–99% 宽度表 / 表面多尺度对比」九项仍全 PASS。
- 震动分档依赖 `VibrationEffect` 的 amplitude 通道，部分 ROM（含 MIUI 省电模式）会把它压成固定强度；此时三档退化为「时长不同」，须在验收记录里写明实测结果，不得当作缺陷改需求。
