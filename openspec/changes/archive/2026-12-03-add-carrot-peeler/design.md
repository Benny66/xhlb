## Context

全新项目：仓库根 `/Users/bennywen/project/bennywen/bya` 除 `openspec/` 外**没有任何源码**，本变更是第一次建立工程。技术栈已在 `openspec/config.yaml` 的 `context` 段固定，实现与验收必须复用其中命令，不得改写：

- Kotlin 2.0.21 / AGP 8.7.3 / Gradle 8.13，compileSdk 35、minSdk 24、targetSdk 35、buildTools 36.0.0
- JDK：`/Applications/Android Studio.app/Contents/jbr/Contents/Home`（JBR 21），SDK：`/Users/bennywen/Library/Android/sdk`
- 构建：`JAVA_HOME=... ANDROID_HOME=... ./gradlew assembleDebug`；测试：同前缀 `./gradlew testDebugUnitTest`
- 目标真机：小米 22081212C（Android 15 / API 35，adb 已连接，振动器可用）
- 本机离线缓存已验证可构建（44 秒内出 APK），不依赖本地音频素材

需求侧只有一条硬约束决定所有取舍：**这是解压玩具，唯一的成功标准是「手指划上去的第一秒就想继续划」**。因此凡是会增加「启动到可玩的距离」或「划动到反馈的距离」的方案，一律否决。

### 修订记录 v2（真机截图后，档位由 S 升为 M）

批 1、批 2 已实现并通过 23 条 JVM 单测，APK 已装机。但真机截图（`/tmp/carrot-before-whole.png`、`/tmp/carrot-before-peeled.png`，设备 1220×2712、density 3.0）暴露出三处**设计缺陷**（不是实现 bug），本修订据此改写 D3、重写 D8、新增 D11：

1. **形体是纸筒不是胡萝卜**：D8 v1 用等宽矩形柱 + 平底 + 横跨整个顶端的大绿椭圆，没有任何收势。「削开像横切一刀」也与 D3 的 28 行网格直接相关（行高 ≈70px，削除边界只能按整行跳变）。
2. **削开处像贴了张黄纸**：果肉层是一块不带任何明暗与条纹的纯色，边界是整行跳变 + 矩形格台阶；12 条 alpha 矩形条纹在柱体正中相接，留下一条像接缝的浅色竖线；根须是 8–14 条外抛长弧（胡须），皮条笔宽仅 ≈7px（头发丝）。
3. **存在「永远削不完」的缺陷**：玩家只在柱体中段来回、不触及最外侧列时，覆盖率上限约 0.906 < `COVERAGE_COMPLETE` 0.92，这一根永远不结束，「无限下一根」失效。这是 D3 几何 + 0.92 阈值共同造成的口径缺口。

**升档理由**：外观重画 + 削皮映射改锥度会同时改动 `CarrotRenderer.kt`、`PeelEngine.kt`、`CarrotGeometry.kt` 三个主文件与批 1 单测，超出 S 级「单文件」判据。M 级上限 40 场景 / 24 任务，本修订后为 28 场景 / 18 任务，不构成压力。

实现因此由 2 批变为 3 批：批 1（引擎）、批 2（界面与反馈，已完成）、批 3（本修订：锥度几何 / 反投影 / 停滞换根 / 外观重画）。

### 修订记录 v3（第二轮真机截图后，只精修外观参数）

v2 的架构（锥度几何共用一份、双通道完成判定、四层绘制栈）全部保留，v3 只改形比与绘制参数——因为 v2 装机后的截图（`/tmp/carrot-v2-whole.png`、`/tmp/carrot-v2-peeled.png`）显示**过度修正**：整根成了连续尖锥（像竹笋）、顶端是水平平切面、横纹密布像竹节、蒂叶是两片绿刀片、削除边界从「硬直边」变成「狗牙花边」且果肉没有条纹、皮条卷成弹簧圈。

改动落在三处：D3 的 `profile` 由单段幂次曲线改为**三段式（肩 → 平台 → smoothstep 收窄）**、D8 的六项绘制参数、D9 的常量表。`drawPath` 预算由 ≤8 放宽到 ≤10，档位 4 → 8（受预算约束未取 10–12，理由写在 D8）。未新增主源码文件，未新增需求，只同步 1 条需求的措辞（`胡萝卜外观` 的形比描述——原措辞「明显的锥度」正是尖锥的成因）与 2 个场景的 THEN。场景总数仍为 28。

### 修订记录 v4（第三轮真机截图后，换渲染手段而不是继续调参）

v3 之后**形体已达标**：中段等宽圆柱、末段收窄、圆肩封顶、稀疏横纹、丛生短叶，能认出是胡萝卜（`/tmp/carrot-v3-whole.png`）。因此 **D3 的 `profile`、屏幕↔柱面映射、笔刷几何本轮一律不动**——引擎侧 41 条 JVM 单测（含 `renderAndEngineMappingAreInverse`、`centerOnlyRubReachesCompletion`）锁着互逆性与可达性，动它的代价大于收益。

剩下三处是**手段问题**，前三轮调参已证明调不动（依据：`/tmp/carrot-v3-peeled.png`、`/tmp/carrot-v3-strips.png`）：

1. **削痕边界是马赛克台阶**：剥开区呈一个「圆角矩形」，边界是逐格的方块台阶（8 位游戏观感），外面再裹一圈半透明橙色「磨砂膜」。根因是果肉层按**网格格块 + 8 档 alpha 量化**绘制：每格是一个四边形、每档是一个固定 alpha。只要边界由格块拼出来，它就是网格线组成的折线；只要过渡带有量化，它就是几层等 alpha 平台。加密网格只是把台阶改小，不改变台阶存在这件事——v3 已经把行高做到 35px、把抖动关到 0、把过渡格对半剖到 17px，真机上仍然是方块。
2. **皮条像面条/虫子**：皮条被画成一条 **`STROKE` 描边的曲线**（笔宽 10–16px、圆帽），本质是**线不是面**；颜色又取了偏黄的果肉族 `#F0A85C`，堆在底部读作煮烂的面条或蚯蚓。
3. **圆柱明暗读作塑料管**：右侧约 40% 是一整片**死暗**——体积叠加层的 `#40000000` 停靠点从 t≈0.5 直接落到 0.82 的最暗值，形成一条可见的竖向分界；中间只有一条极窄亮线（t≈0.29 处宽 0.13 的高光）；**没有右缘环境光反射**；竖条纹被压进同一层渐变且幅度只有 7%，几乎看不见。

另有两处小缺陷一并处理：**末端「钝尖」是一个小平头截面**——`quadTo` 控制点只下探 0.6×行高（≈21px），而末端半宽有 59px，等于一段带圆角的平底，像笔杆尾；**根须只有 3–5 条但单条伸出轮廓 ≈46px**，在轮廓外形成细钩（读作刺）。

**手段层面的拍板**：新增 **D12 离屏掩码果肉管线**（果肉不再由格块拼出，改为「屏幕空间逐像素 alpha 掩码 × 果肉色带」），D8 的**果肉 / 皮条 / 明暗**三节按新手段重写。**动的**：`render/CarrotRenderer.kt`、`render/PeelStripSystem.kt`、`render/FleshMask.kt`（新增，唯一新增主源码文件）、`CarrotView.kt`（一行接线）、`PeelTuning.kt`（新增常量、删除被取代的常量）。**不动的**：D3 全部（`profile` / 映射 / 笔刷几何）、`PeelTuning` 里已有的手感参数（`BRUSH_*`、`COVERAGE_COMPLETE`、`AUTO_ADVANCE_*`、`MAX_PEEL_STRIPS`、`STACK_STEP_PX`）、顶部圆肩封顶、横纹与蒂叶参数。

**帧预算的取舍结论（先给结论，推导见 D8 与 D12）**：绘制调用由 v3 的 11 次（10 `drawPath` + 1 `drawBitmap`）降到 **7 次**（5 `drawPath` + 2 `drawBitmap`），果肉层填充由「最多 8 层互相重叠的四边形填充」变成「1 次位图 blit 且只 blit 已削包围盒」，**填充率净下降**；换取的是**逐像素掩码更新**这一项新 CPU 开销（脏矩形内 ≈1.2 万像素/帧，估 0.2–0.4ms）。因此「掩码方案不会比 v3 更差」是结构性结论而不是乐观假设；退路按 D12-H 的顺序逐级降级，不允许回头加网格或加档。

**档位不变**：M 级（上限 40 场景 / 24 任务）。本修订后 **30 场景 / 21 任务**。

### 修订记录 v5（第四轮真机截图后，只改皮屑形态 / 皮堆叠法 / 条纹密度）

v4 之后**削痕边界已达标**：`/tmp/carrot-v4-peeled.png` 上边界是顺着笔刷圆弧的连续曲线，放大看没有沿网格行列的直角台阶，外圈也没有「磨砂膜」环带。因此 **D12 掩码管线、D3 的 `profile` / 映射 / 笔刷几何、以及 `BRUSH_*` / `COVERAGE_COMPLETE` / `AUTO_ADVANCE_*` 手感参数本轮一律不动**——41 条 JVM 单测是这一节的锁。

本轮只依据三张图（`/tmp/carrot-v4-strips.png` 削掉 29%、`/tmp/carrot-v4-peeled.png` 18.2%、`/tmp/carrot-v4-whole.png` 未削）与对像素的实测，只改三处：

1. **皮屑读作血丝/血管/伤口**（性质问题，比「丑」严重得多）。v4 的皮屑在结构上是**有宽度的带状多边形**（这一点 v4 已做对），但形态参数把它推回「线」：弧长 97.6–170.8px、宽 8.5–13.4px → **长宽比 7–20:1（中位 ≈12:1）**；两端在最后 18% 长度内收到 45%，配合 12 个采样点，收出来的不是圆头而是**针尖**（`/tmp/crop-scraps4.png` 放大 3 倍可见多处三角尖刺）；α 235/210 半透明，交叠处能透出下层，密集成团后读作一撮红色细线。红橙色 + 10:1 以上长宽比 + 尖头 + 成团，在人脸上的第一解释就是「划破了」。**判据因此不是颜色而是形态比与端点**：只要长宽比 >8:1 或端点出尖，就一定往面条/血丝上读。
2. **皮堆是一整块实心橙色，外轮廓是阶梯**。实测另有一个 v4 没预料到的成因：每片皮堆记录是**长 68–188px 的近水平四边形**（半长 = 条长 × 0.35–0.55，条长本身 98–171px），所以外轮廓干脆就是这些**长直边**拼出来的——近水平（倾角 ±6°）的长直边必然是「长横段 + 突然竖跳」，看起来像像素化锯齿，但**不是抗锯齿失效，也不能靠调 AA 修**。第二个成因：片的全厚 = `条宽 × 0.6 × 2` ≈ 7–11px，而 `STACK_STEP_PX = 5px`——**每片比它压出的堆高还厚**，于是新片把前一片吞掉，「一片压一片」的缝根本不存在，视觉上必然是一整块。
3. **表面竖条纹太密太规整**。`STRIPE_STOP_COUNT = 17` + `STOP_COUNT = 19` 个**等距**停靠点 → 实测条纹周期 54–58px、宽度方向约 9 对明暗等宽交替，读作瓦楞纸板/珊瑚绒。**一处独立核验的更正**：v4 报告里「果肉近乎纯奶黄、看不出纹理」不成立——实测 `/tmp/carrot-v4-peeled.png` y=900 横穿果肉，G 通道在 195–251 之间随条纹周期起伏，相邻条纹亮度差约 14%，果肉条纹**是可见的**。果肉真正的问题与表皮同一个：纹理**同样过密、同样等距**，所以两边一起读作瓦楞。

**手段层面的拍板**：不换渲染手段（v4 已经换过，且有效），只改**形态参数与叠法**。**动的**：`render/PeelStripSystem.kt`（皮屑几何 + 皮堆叠法）、`render/CarrotRenderer.kt`（`buildStripeStops` 的位置抖动）、`CarrotView.kt`（`spawnStrips` 固定 1 条）、`PeelTuning.kt`（常量增删）。**不动**：D3 全部、D12 全部、顶部圆肩封顶、横纹、蒂叶、根须、末端圆钝、`volume(t)` 三点光。

**帧预算**：`drawPath` 由 3 次升到 5 次（皮堆分两色 2 次 + 皮屑前后两段 2 次 + 1px 亮边 1 次），全帧 **6 `drawPath` + 2 `drawBitmap` = 8 次**，预算上限 12；v4 的 6 次与设计目标 7 次都还有余量，Janky 基线 0.2%，不构成风险。

**档位不变**：M 级（上限 40 场景 / 24 任务）。本修订后 **30 场景 / 22 任务**（只追加 3.10 一条）。

## Goals / Non-Goals

**Goals:**

- 冷启动 ≤1s 直接可削，启动路径上没有任何页面、按钮或文字。
- 单指连续拖动即为唯一输入；四种即时反馈（沙沙声 / 轻震 / 卷曲皮粒子与堆叠 / 自动无限续根）全部到位。
- 削皮几何逻辑（`PeelEngine`）与音效合成逻辑（`SandSynth`）为**纯 Kotlin、不引用任何 `android.*`**，可在 plain JVM 单测中直接验证。这是本项目验收结论能达到「通过」而非「仅构建通过」的前提。
- 60fps；同屏皮粒子上限 80（v5：220 → 80，密度一高皮屑就糊成团，见 D8 皮屑节）。
- 工程依赖降到只剩 kotlin-stdlib（+ 测试期 JUnit），离线可构建。
- 锥度形体、削皮映射、完成判定三者必须共用同一份纯 Kotlin 几何（`CarrotGeometry`），手指位置与被削格的对应关系由单测锁死。
- 实现可分 3 批完成：批 1 主文件 `PeelEngine.kt`；批 2 主文件 `CarrotView.kt`（1、2 批均已完成）；批 3 主文件 `CarrotRenderer.kt` + `CarrotGeometry.kt`（本修订）。

**Non-Goals:**

- 不做计分、关卡、成就、排行榜、连续天数、任务系统——任何需要玩家「读字或做决策」的东西都算失败。
- 不做设置页、音量开关、震动开关、语言切换、暂停菜单、退出确认。
- 不做多种蔬菜 / 多种刀型 / 皮肤 / 内购 / 广告。
- 不做真实刚体物理引擎：皮用解析式下落 + 自转 + 高度场堆叠近似。
- 不做存档、账户、云同步、埋点、网络请求（Manifest 不含 `INTERNET`）。
- 不做多指（两指两把刀）与横屏 / 平板专项适配（竖屏锁定）。
- 不打包任何图片或音频素材文件（`assets/`、`res/raw/` 均为空）。
- 不做 Activity 重建后的进度恢复（不引入 ViewModel / SavedState）。

## Decisions

### D1 工程形态：单 Activity + 自定义 View 自绘，零 UI 框架依赖

`com.carrot.peeler.MainActivity` 继承 `android.app.Activity`，`setContentView(CarrotView)`；全屏沉浸（隐藏状态栏与导航栏）、`android:screenOrientation="portrait"`、主题基于 `android:Theme.Material.NoActionBar.Fullscreen`（纯 framework 主题，不引用 appcompat）。

运行时依赖只有 `org.jetbrains.kotlin:kotlin-stdlib`；测试依赖 `testImplementation("junit:junit:4.13.2")`。

**备选与否决理由**

- Jetpack Compose：否决。首帧与冷启动成本更高、额外依赖链、逐帧大量 Canvas 绘制并无优势，还会拉长「点图标到可划」的距离。
- appcompat + Material：否决。唯一诉求是「没有 ActionBar 的全屏主题」，framework 主题一行 XML 即可，不值得为此引入整套依赖。
- XML 布局 + 控件：否决。整个界面只有一个自绘画面，没有控件。

### D2 帧循环：`Choreographer` + 自算 dt

`Choreographer.postFrameCallback` 每帧回调里 `dt = frameTimeNanos - lastNanos`，推进粒子、转场动画、音频强度参数，然后 `invalidate()`。

**备选与否决理由**

- `postInvalidateOnAnimation`：否决。拿不到 dt，动画速度会与帧率耦合，掉帧时慢动作。
- `Thread` + `sleep(16)`：否决。与 vsync 脱耦，抖动明显，且要额外处理线程生命周期。

约束：绘制循环内**零分配**（`Paint`/`Path`/`RectF` 全部复用为字段），避免 GC 抖动。

### D3 削皮几何：带锥度的柱面网格 + 反投影（可用 JVM 单测验证）

> **v4 未改动本节任何一个字的内容**：`profile`、`vAt`/`halfWidthAt`/`centerXAt`/`xAt`、`thetaAt`/`segmentAt`、笔刷的 (θ, v) 椭圆与全部 `BRUSH_*` 常量保持 v2/v3 定稿值。41 条 JVM 单测是这一节的锁。

**v2 重写**。v1 用等宽圆柱 + 固定 `carrotHalfWidth` 做横向反投影：渲染一旦画成上粗下细的胡萝卜，屏幕手指位置与被削格在柱体两侧就会系统性错位。v2 把形体收敛成 `CarrotGeometry` 里的三个解析式，**映射与渲染共用同一份函数**，互逆关系由单测锁死。

**A. 形体解析式（`CarrotGeometry`，纯 Kotlin，禁止 `android.*`）**

- `vAt(py) = clamp((py - carrotTop) / carrotHeight, 0f, 1f)`：v=0 在肩部顶端、v=1 在钝尖。纵向映射仍与 v1 同构（`yToRing` 不变）。
- `profile(v)`——**v3 重订形比**，三段式：
  - v ∈ [0, `SHOULDER_V`=0.08]：`SHOULDER_PROFILE`=0.94 → 1.0 的 smoothstep 过渡（肩部起势，配合 D8 的圆肩封顶）
  - v ∈ [0.08, `TAPER_START_V`=0.68]：**恒为 1.0**（中段柏拉图平台，占全高 60%）
  - v ∈ [0.68, 1]：`1 - (1 - MIN_PROFILE) × smoothstep(t)`，`t=(v-0.68)/0.32`，`MIN_PROFILE=0.23`（末段 32% 收窄，尖端仍保留 23% 宽度）
  - `smoothstep(t) = t²(3-2t)`，两端导数均为 0，与平台段 C1 相接，v=0.68 处不会出现折角。
  - **为什么改**：v2 用 `1 - 0.86 × t^1.6` 从肩部一路收到 `MIN_PROFILE=0.14`，整根是连续尖锥，真机读作竹笋/圆锥筒（见 `/tmp/carrot-v2-whole.png`）。真实胡萝卜是「中段基本等宽的圆柱占约 60%–65%、末段约 30% 才收窄、钝尖仍留 22%–25% 宽度」。三段式是这一形比的直接翻译，代价只是多一个常量。
  - 单调性口径：`profile` 在 `[SHOULDER_V, 1]` 上**不增**（平台段取等号合法），且在 `[TAPER_START_V, 1)` 上**严格递减**。单测按这个口径断言（见 tasks 3.1 / 3.7），不得放宽成「大致递减」。
- `halfWidthAt(v) = carrotHalfWidth × profile(v)`。`carrotHalfWidth` 的尺寸公式 `min(w,h) × 0.21` **不变**，语义变为「最粗处的半径」；`carrotHeight` 公式 `min(h×0.72, w×1.9)` 也不变。
- `centerXAt(v) = cx + carrotHalfWidth × BEND_RATIO × bendProfile(v)`，`bendProfile(v) = -sin(π·v)`、`BEND_RATIO = 0.06`：柱体向左（面向玩家的方向）轻微 C 形歪斜，两端回到 `cx`（真实胡萝卜是歪的）。
  弯曲**只由常量决定、与 seed 无关**。理由：几何是削皮映射与渲染的共同真值；若随 seed 变化，换根瞬间手指位置与格子的对应关系会跳变，且引擎与渲染器各自持有 seed 时极易走偏。
- 渲染端唯一合法的取点函数：`xAt(v, θ) = centerXAt(v) + sin(θ) × halfWidthAt(v)`、`yAt(v) = carrotTop + v × carrotHeight`；轮廓两个端点 `edgeLeftXAt(v) = xAt(v, -HALF_SPAN_DEG)`、`edgeRightXAt(v) = xAt(v, +HALF_SPAN_DEG)`。

**B. 屏幕 → 柱面（`PeelEngine`）**

- `thetaAt(px, py)`：`u = clamp((px - centerXAt(v)) / halfWidthAt(v), -1f, 1f)` → `θ = asin(u)`（度），其中 `v = vAt(py)`。v1 的 `u = (px - cx) / carrotHalfWidth` 作废。
- `segmentAt(px, py) = (θ + HALF_SPAN_DEG) / SEGMENT_SPAN_DEG × SEGMENT_COUNT`，钳制到 `[0, SEGMENT_COUNT-1]`。
- `xToSegment(px)` 保留为**中段快捷重载**，恒等于 `segmentAt(px, carrotTop + carrotHeight × 0.5f)`。保留它只为让批 1 已绿用例与调试日志少改；真实削除路径一律走 `segmentAt(px, py)`。两个函数必须在文档注释里互相指认，避免日后各写一套。
- 互逆性判据：`segmentAt(xAt(v, θ), yAt(v))` 与 `segmentOf(θ) = (θ+75)/150 × SEGMENT_COUNT` 在 θ∈[-75°, 75°]、v∈{0.05,0.3,0.5,0.8,0.95} 上逐点相等（容差 1e-3）。这是「眼睛看到的表面点」与「被削的格」严格对齐的唯一证明，必须进单测。

**C. 网格与笔刷（改为物理单位，与网格分辨率解耦）**

- 网格：`RING_COUNT = 56`、`SEGMENT_COUNT = 40`，总格数 2240。
  加密理由：v1 的 28 行 = 行高 ≈70px，削除边界只能以 70px 为台阶跳变，这是「横切一刀」的主要来源（见 D8）。行数翻倍后行高 ≈35px，配合 4 档 alpha 与顶点抖动，边界才可能是软的。
- 笔刷改成 **(θ, v) 空间上的椭圆**，不再以「格」为单位：
  - `BRUSH_RADIUS_THETA_DEG = 20f`、`BRUSH_RADIUS_V_RATIO = 0.114f`（后者 = v1 的 3.2 格 × 70px ÷ 1953px，纵向手感不动）
  - 单格累计 `(1 - d)^1.5 × BRUSH_STRENGTH`，`d = sqrt((Δθ/Rθ)² + (Δv/Rv)²) < 1`，`BRUSH_STRENGTH = 0.55` 不变
  - 换单位的收益：日后调 `RING_COUNT` 不再连带改变刀的实际大小与完成难度（v1 的 `BRUSH_RADIUS_CELLS` 有这个耦合）
  - `BRUSH_RADIUS_THETA_DEG = 20°` 是**可达性**的关键：要让最外侧一列被吃到，笔刷中心需 `|u| ≥ sin(75° - 20°) = sin(55°) ≈ 0.82`，即手指只要进到离轮廓线约 18% 半宽以内即可；v1 的 3.2 格 (=13.3°) 要求 `|u| ≥ 0.88`。D11 的辅方案就落在这个常量上。
  - **离线复算（同一套盖章模型，标准横向来回、v∈[0.12,0.88]）**：v1 常量下 `|u|≤0.85 → 0.880`、`|u|≤0.87 → 0.926`；v2 常量下 `|u|≤0.80 → 0.892`、`|u|≤0.85 → 0.963`、`|u|≤0.87 → 0.968`。两个结论要一起读：辅方案把「削不完的陷阱区」从 `|u|≲0.87` 推到 `|u|≲0.83`，**改善但不消除**，所以 D11 的兜底通道不可省。这组数字是 D11 与 3.2 单测的取值依据，实现者不要另猜。
- **顺手修掉 v1 的双重钳制问题**：v1 注释写「覆盖 ±75°」，但 `asin` 值域是 ±90°，`u` 钳到 ±1 后 θ 会跑到 ±90°，带外的点又被 `segment` 二次钳制——两处 clamp 语义互相打架，实际行为取决于钳制顺序。v2 明确只有一次语义：**θ 先钳到 ±HALF_SPAN_DEG，再换算 segment**，超出手指范围一律记为最外侧列。

**完成判定**：阈值不动（`CELL_PEELED_THRESHOLD = 0.5`、`COVERAGE_COMPLETE = 0.92`）。「永远削不完」的缺口另开通道解决，见 D11。

**备选与否决理由**

- 位图 mask 采样（削一层就擦一位）：否决。`android.graphics.Bitmap` 进不了 JVM 单测，覆盖率判定依赖像素统计、内存与 GC 压力大，且擦除的笔刷形状难以确定性断言。（这条否决的是**引擎侧用位图做覆盖率判定**；v4 的 D12 掩码是**渲染层的显示手段**，覆盖率仍由网格统计，两者不冲突——不要因为本条否决就否定 D12。）
- 每像素精确碰撞：否决。精度无意义，成本高一个数量级。
- 用 `BufferedImage` 在纯 JVM 侧做 mask：否决。为单测可行而把绘制管线拆成两套表示，实现复杂度翻倍。
- 柱面线性映射（不用 asin）：否决。与 `sin` 渲染组合后，屏幕边缘的「手指位置」与「被削表面」会出现明显错位，玩家会觉得刀不听话。
- 均匀圆柱 + 只用 `drawPath` 的装饰做假锥度（轮廓画锥、映射仍是等宽）：**本次明确否决**。这正是「手指在左、皮在中间掉」的成因，且不可单测。渲染与映射必须共用 `halfWidthAt`。
- 保留 `BRUSH_RADIUS_CELLS` 的「以格为单位」写法、靠调数值补偿加密后的网格：否决。改网格就会连带改手感与完成难度，每次调参都要重跑完成难度的手工验证。

### D4 轨迹插值补点：按屏幕步长细分

`applyStroke(fromX, fromY, toX, toY)` 内部把线段按 `STROKE_STEP_DP = 6dp` 的屏幕步长（换算成 px，按 density）切成若干等分点，每点调用一次椭圆笔刷盖章（v2 起笔刷形态见 D3-C）。2500px/s 的手速约每帧 42px，会补出 ≥7 个点，保证不漏格。

**备选与否决理由**

- 按时间插值（固定时间步长）：否决。结果依赖帧率，单测无法确定性复现，且掉帧时仍会漏格。

多指处理：只跟踪首个 `ACTION_DOWN` 的 `pointerId`，`ACTION_POINTER_DOWN`/`ACTION_POINTER_UP` 一律忽略，`ACTION_CANCEL` 等同于抬手（结束当前段落）。这样「第二根手指压上来」不会污染轨迹，也不会产生第二条削痕。

### D5 音效：纯代码实时合成，零素材

- **生成侧 `SandSynth`（纯 Kotlin，无 `android.*`）**：16-bit 单声道 44100Hz 实时产出样本
  1. 白噪声：xorshift 伪随机（固定种子，可复现）
  2. 二阶 biquad **带通**：中心频率 `1200 + 2200 × speedNorm` Hz，Q = 0.9
  3. 幅度包络：attack 6ms、release 55ms；再叠一个 12Hz 的随机幅度抖动——这个抖动是「颗粒感」的来源，去掉就变成电流噪声
- **播放侧 `SandAudioPlayer`（薄封装，仅此处引用 `android.media.*`）**：单个 `AudioTrack`，`MODE_STREAM`、`PERFORMANCE_MODE_LOW_LATENCY`，专用写线程每次写 441 帧（10ms）；`speedNorm ∈ [0,1]` 由 `CarrotView` 每帧按最近 100ms 的削除速率给出，映射到音量 `0.25..0.9`（再乘系统媒体音量）与上述中心频率。
- 抬手后包络 release 55ms 收尾，`≤150ms` 内静音达标；淡出用 `setVolume` 线性下降，**禁止硬停**（防爆音）。

**备选与否决理由**

- MediaPlayer + 录音素材：否决。没有素材、有版权风险、增体积。
- SoundPool + 素材：否决。同样需要素材。
- `AudioTrack` static 模式短颗粒池并发播放：否决。每次切换要创建/启动 ≈50ms 抖动，多颗粒还要自己混音，延迟不可控。

**与需求的张力**：实时合成音色上限低于真实录音。用「噪声 + 双滤波 + 随机抖动」补偿，宁可音色朴素也不要「电子音」。

### D6 震动：`createOneShot` + 时间戳节流

`HAPTIC_DURATION_MS = 15`（落在需求的 10–20ms 内），`HAPTIC_MIN_INTERVAL_MS = 50`。API ≥31 用 `VibratorManager.getDefaultVibrator()`，否则 `getSystemService(VIBRATOR_SERVICE)`；`hasVibrator() == false` 时静默降级（不注册、不抛异常）。时间戳用 `SystemClock.uptimeMillis()`。

节流判定抽成纯函数 `Haptics.shouldFire(nowMs, lastMs): Boolean`，以便 JVM 单测覆盖（不依赖 Android 运行时）。

**备选与否决理由**

- 连续 waveform 长震随削皮强度变化：否决。马达会「糊」成持续嗡鸣，既没手感又费电，且与「每削一下一下」的节奏感冲突。

### D7 换根状态机：820ms 自动续上

`PEELING → FINISHED(280ms) → LEAVING(220ms) → ENTERING(320ms) → PEELING`，总计 820ms < 需求的 1000ms 上限。

- `FINISHED`：成品轻微回弹，皮堆保持不动（给玩家一瞬间「削完了」的满足感）
- `LEAVING`：成品向右下方抛出并淡出
- `ENTERING`：新一根从屏幕上方 `-1.2 × carrotHeight` 处 ease-out 落到目标位；进入该状态的同时清空皮堆、`engine.reset(newSeed)`
- 全部状态切换由帧循环推进，**没有任何点击监听**

状态机的**进入条件**有两条（v2 补充，见 D11）：覆盖率首次达阈值、或停滞换根通道触发。两条通道共用同一个一次性事件与同一套转场，转场本身不为「没削干净」的胡萝卜做任何特殊处理——在半削的胡萝卜上播出「完成回弹 + 抛出」，读作「这根就这样了，下一根」，不需要额外解释。

**备选与否决理由**

- 玩家点击才换：否决。违反「不停手」的口径。
- 立即硬切：否决。完成没有回报、节奏断裂，解压感消失。
- 无限保留皮堆：否决。皮堆会盖住屏幕且内存/绘制成本无限增长；改为本根内保留、换根清空（与需求「越削越爽」不冲突，因为单根内是持续累积的）。

### D8 外观绘制：锥度轮廓 + 离屏掩码果肉 + 三点光（v4 重写手段，v5 只修皮屑/皮堆/条纹；每帧 8 次绘制）

**v2 重写 → v3 精修参数 → v4 换手段**。v1 的失败（等宽矩形平底、条纹接缝、纯色果肉 + 整行跳变、外抛长弧胡须）在 v2 已修掉；v3 针对真机第二轮截图（`/tmp/carrot-v2-whole.png`、`/tmp/carrot-v2-peeled.png`）暴露的**过度修正**：

1. 形比成了连续尖锥（见 D3 三段式 profile）；
2. **顶端是一条水平硬边**，像被切断的管子；
3. **横纹密布全身**（12–20 条均匀铺满），读作竹节/绷带；
4. **蒂叶是两片绿刀片**（尖三角）；
5. 削除边界从「硬直边」变成了**狗牙花边**（抖动 + 4 档量化的叠加痕迹）；果肉只有明暗、**没有竖条纹**，看着像去皮香蕉；
6. **皮条卷成弹簧圈**（弯曲幅度过大导致弧形闭合）。

**每帧绘制栈（v4）。第 1–2 层在 `bodyPath` 的 save/clip 内；第 3 层画在裁剪之外**（横纹、根须、蒂叶都要能越过轮廓边缘，与 v3 的实现一致）

| # | 层 | 实现 | 调用 |
|---|---|---|---|
| 1 | 表皮 + 体积 + 条纹 | `bodyPath` + 横向多停靠点 `LinearGradient`；**体积（三点光）与竖条纹全部烘进停靠点颜色** | 1 `drawPath` |
| 2 | 果肉（掩码裁剪） | `clipPath(bodyPath)` 内 blit 一张**屏幕空间、预乘 ARGB** 的位图：alpha 来自 D12 的掩码，颜色来自与表皮**同一份停靠点表**的果肉色族 | 1 `drawBitmap` |
| 3 | 蒂盘 / 稀疏横纹 / 短根须 / 丛生短叶 | 换根或视口变化时预渲染进一张复用 `Bitmap`（与 v3 相同） | 1 `drawBitmap` |
| ~~4~~ | ~~体积叠加~~ | **删除**。体积已烘进第 1 层的停靠点颜色与第 2 层的色族；保留它等于对果肉做第二次独立明暗，边缘会叠出第三条暗带 | 省 1 |

本体合计 **1 `drawPath` + 2 `drawBitmap`**；加上 `PeelStripSystem` 的 **5 次 `drawPath`**（v5：皮堆暗色 / 皮堆亮色 / 皮屑后段 / 皮屑前段 / 1px 亮边），全帧 **6 `drawPath` + 2 `drawBitmap` = 8 次**（v3 为 11 次、v4 为 7 次），预算上限仍是「`drawPath` + `drawBitmap` ≤12」。`PeelStripSystem` 由 3 次升到 5 次是 v5 用「一条合并 Path 一次画完同类」换「能看出是片而不是块」，理由见下面「皮屑」与「皮堆」两节。

**为什么加档/加密网格这条路已经走死（写清，避免下一轮再问）**
台阶来自**几何**：每格一个四边形，边界必然是沿网格行列的折线；量化只决定台阶上有几层色。v3 的三项补救（关抖动、过渡格对半剖分、8 档）分别把台阶从「狗牙花边」降到「整齐方块」、从 35px 降到 17px——但方块还在。v4 把边界从**几何**换成**逐像素 alpha**（D12），8 位 alpha 在 25–35px 的过渡带上给出 30 级以上的连续梯度，台阶的物理来源被移除。因此 **`FLESH_BUCKETS` 与 `CELL_JITTER_RATIO` 一并删除**（不再有格块、不再有顶点，抖动无对象可抖），`RING_COUNT` / `SEGMENT_COUNT` 保持 56 / 40 不动。

**关键手法 1（v3 保留并加强）：果肉与表皮共用同一份条纹停靠点**
条纹位置与幅度只由 seed 生成一次，表皮渐变与果肉色带引用**同一份** `stopPositions` / `stripeFactors`，只是颜色族不同。v4 再进一步：果肉颜色由该停靠点表做**分段线性插值**算出（与 `LinearGradient` 的求值方式逐点一致），而不是另算一个「近似值」——所以「果肉保留与未削表皮同一套纵向条纹与明暗」在结构上不可能不一致。

**关键手法 2（v4 新增）：场平滑只做一遍**
每帧若有脏矩形，先对整张 56×40 = 2240 格的场做**一遍** 3×3 加权平滑（中心权重 3，≈20K 次乘加 ≈50µs，不参与脏矩形优化——它本来就很便宜）。保留一遍的理由：笔刷边缘的原始场在相邻格之间可能有 0.9→0 的单格落差，双线性插值只能在**一格内**过渡，边界会偏硬；一遍平滑把落差摊到两格以上，「柔和过渡 ≥1 个网格」才有保证。**不做三遍**：三遍把低值摊到 3 格外，重新出现宽而平的半透明环带——那正是 v3「磨砂膜」的成因。

**明暗：简化三点光，条纹必须真的看得见**
表皮与果肉共用同一个亮度函数 `volume(t)`（t = 横向归一化位置，0 = 左轮廓、1 = 右轮廓），全部常量进 `PeelTuning`（D9）：

- **主光（key）**：中间偏左一道**宽亮带**，峰值 `KEY_CENTER_T = 0.36`、σ = `KEY_WIDTH_T = 0.17`（宽度约占柱体 34%）、强度 `KEY_GAIN = 0.22`
- **圆柱衰减**：`1 - CYLINDER_DARKEN(0.34) × |2t-1|^1.8`——两侧都渐暗，**没有任何一侧死暗**
- **右缘反光（rim）**：`RIM_CENTER_T = 0.972`、σ = `RIM_WIDTH_T = 0.028`、强度 `RIM_GAIN = 0.10`。这是「环境光反射」，塑料管感的主因就是它缺了
- **左缘接触阴影**：t < 0.10 处 `CONTACT_SHADOW_GAIN = 0.16` 的压暗，给出轮廓贴合感
- **提亮不用纯乘法**：`k > 1` 时按 `mixToward(基色, HIGHLIGHT_TINT #FFE9C8, (k-1) × 0.6)` 混色。纯乘法会把 R 通道 232×1.22 削到 255，高光区色相塌成一片橙黄——那正是「塑料管」的另一半成因

条纹（**v5 降密降对比**，取代 v4 的「13 → 17 + 对比 0.15」）：
- **条数**：`STRIPE_STOP_COUNT` 17 → **10**（含两端共 `STOP_COUNT = 12` 个停靠点、11 个区间），即宽度方向 **5 对左右**明暗交替。折算到 1220px 屏：渐变跨度 `edgeRightXAt - edgeLeftXAt` ≈ 512px，条纹周期 = `2/11 × 512 ≈ 93px`（v4 实测 54–58px）。spec 的可判定口径写「条纹周期 ≥45px、明暗对 ≤6 对」，v5 的 93px / 5.5 对留足余量。
- **间距不等距（关键，v4 的「读作瓦楞」一半来自等距）**：基础位置仍是 `k/(STOP_COUNT-1)`，但每点叠加 seed 抖动 `±STRIPE_POS_JITTER(0.35) × 基础间距 Δ`，生成后**逐点钳制**使相邻间距落在 `[0.55Δ, 1.65Δ]`。两个边界都是算出来的、不是拍的：
  - **下界 0.55Δ** 保证「条纹周期 ≥45px」：周期 = `2 × 间距 × 渐变跨度`，跨度 ≈512px @1220、Δ = 1/11，`2 × 0.55 × 0.0909 × 512 ≈ 51px ≥ 45px`（若取 0.45Δ 只有 ≈42px，会**违反** spec 的 45px 下限——所以这个数字不能随手调小）。
  - **上界 1.65Δ** 与下界一起给出最大可能比 3.0，但**不保证每次随机都 ≥1.4**。因此再加一条确定性规则：生成后若「最大间距 / 最小间距 < 1.4」，**用同一 seed 序列重抽至多 3 次**（只在换根 / 视口变化时发生，成本 O(1) 且不涉帧内），仍不满足则按 `1.65Δ / 0.55Δ` 强制拉伸到两端。这样 spec 的「间距比 ≥1.4」是**必然成立**的可判定项，不是概率项。
  - 抖动只由 seed 决定，同一根内稳定、换根才变（与 `stopPositions` 的重建时机一致）。
- **对比**：`STRIPE_CONTRAST` 0.15 → **0.10**。由常量推算的相邻条纹亮度差：`|stripe|` 最小 0.55 时 `1.055 / 0.945` → 相对差 **11.0%**，`|stripe| = 1.0` 时 20%——**仍高于 spec 的 ≥8% 下限**，但余量不大，故立一条专门的风险与调节杆（见 Risks：果肉不达标时**加深 `FLESH_BASE`**，不许把对比抬回 0.15）。
- 停靠点**奇偶交替明暗**、幅度由 seed 在 0.55–1.0 之间变化（v4 保留）。
- 硬边问题结构性不存在：`LinearGradient` 在停靠点之间线性插值，任何幅度都连续；v1 的「12 条平行矩形色带」是每条纹一个矩形 `Path` 的另一套写法，已删除，**不得复活**。
- 条纹在**果肉上也可见**：果肉色带由同一份停靠点表插值。**v5 独立核验的更正**：v4 截图里果肉条纹其实已经可见（`/tmp/carrot-v4-peeled.png` y=900 横穿果肉，G 通道 195–251、相邻差 ≈14%），所以本轮**不要**为果肉单独加对比增益——那会破坏「表皮与果肉同一套」的结构保证，也会把瓦楞感带回来。果肉的病与表皮是同一条：**太密、太等距**，降密降间距规则后两边一起好转。

**轮廓（`bodyPath`）**
- 右半沿 v 采样 `RING_COUNT` 个点 `edgeRightXAt(v)`，左半对称回程。
- **顶部圆肩封顶**：从 `edgeRightXAt(0)` 用 `quadTo` 越过顶端中线上方（凸起深度 `CAP_DEPTH_RATIO × 行高` ≈0.45）收回到 `edgeLeftXAt(0)`。**闭合处不得出现水平线段**——v2 的平切面就是这笔直线造成的「被切断的管子」。**本轮不动**：顶部已达标，而它是 `bodyPath` 的采样结构，改了收益不抵风险。
- **底部圆钝收口（v4 改，取代 v3 的「钝尖」写法）**：v3 用 `quadTo(centerXAt(1f), bottomY + 0.60 × rowHeight, edgeLeftXAt(1f), bottomY)`，有两处错——① 控制点深度用**行高**做单位（0.60 × 34.9 ≈ 21px），二次贝塞尔的实际弧深只有控制偏移的一半（≈10px，是末端半宽 59px 的 1/6），等于一段带圆角的平底；② 起终点同高、入切线不连续，接缝处有折角。v4 改用**以末端半宽为单位**的半圆三次贝塞尔：

  ```
  r = halfWidthAt(1f)                                   // ≈59px @1220×2712
  cubicTo(cx + r, bottomY + TIP_ROUND_CONTROL_RATIO * r,  // 控制点 1（竖直向下出发）
          cx - r, bottomY + TIP_ROUND_CONTROL_RATIO * r,  // 控制点 2
          cx - r, bottomY)                                // 终点 = 左轮廓末端
  ```

  `TIP_ROUND_CONTROL_RATIO = 4f/3f` 是半圆的贝塞尔标准近似：弧深 = r（≈59px，是 v3 的 2.8 倍），两端切线**竖直**，与侧轮廓 C1 相接，既不会出现平底也不会出现折角。控制在「末端半宽」单位上而不是行高单位上，是为了让 `RING_COUNT` 再变也不会连带改末端形状。
- 蒂盘：圆肩正中一个小椭圆（宽 ≈0.30 × 最粗处半径、高 ≈0.7 行高），#7A8F3A，表达茎附着点，**不承担封顶职责**（封顶由圆肩弧完成）。
- 叶：见下「丛生短叶」。

**丛生短叶（v3 改，取代 v2 的 2–3 片叶）**
- `LEAF_COUNT` = 5–7 根**短细叶**，用 `Paint(Style.STROKE, Cap.ROUND, Join.ROUND)` 画在一条合并 `Path` 上，笔宽 ≈`0.022 × carrotHalfWidth`（1220px 上 ≈6px）。
- 每片：从蒂盘附近出发的一段二次曲线，发散角 −55°…+55°，长度 `0.06–0.13 × carrotHeight`，**长短要有差**（由 seed 决定，避免像梳子）。
- 圆头由 `Cap.ROUND` 天然给出，因此**不会出现尖三角**（v2 的绿刀片来自闭合的三角路径）。
- 全部并入第 3 层装饰位图，每帧 0 成本。

**稀疏横纹（v3 参数保留，本轮不动）**
- 横纹 **4–6 条**（`WRINKLE_COUNT_MIN/MAX`），位置由 seed 非均匀取自柱身，**允许局部聚集**；单条水平跨度 0.25–0.75 × 局部半宽、纵向厚度 0.18–0.40 行高、α 0.10–0.22（深浅有别）、颜色 #A8491C。目标是「稀疏浅皱」，不是「绷带缠绕」。v3 的截图证明这一项已达标。

**根须：6–10 条、贴身、短（v4 改，取代 v3 的 3–5 条外抛）**
v3 是 3–5 条、长度 0.18 × 局部半宽（≈46px）、两段递进外抛，真机上在轮廓外形成细钩（`/tmp/carrot-v3-whole.png` 左右各一两条，读作刺）。v4：

- 条数 `ROOT_HAIR_COUNT_MIN/MAX = 6/10`，沿柱身两侧交替分布
- 长度 `ROOT_HAIR_LENGTH_RATIO = 0.10 × halfWidthAt(v)`（≈26px 上限，是 v3 的一半）
- 走向 55°–85°（接近竖直向下），**不允许横着支出去**
- **其中 ≥`ROOT_HAIR_INSIDE_RATIO = 0.6` 完全画在轮廓内侧**（读作贴身的小疙瘩/绒毛），伸出轮廓的部分 ≤ `0.08 × 最粗处半径`（≈20px @1220px）
- 笔宽 `max(1.3f, 最粗处半径 × ROOT_HAIR_STROKE_RATIO = 0.008f)` ≈2.0px
- 全部并入第 3 层装饰位图，每帧 0 成本

**皮屑：从「细长的带状条」改成「粗短的圆头卷弧」（v5 重写，取代 v4 的带状长条）**

v4 把皮从「描边的线」改成「填充的面」，方向是对的——**这一层不要退回去**。但形态参数把它推回了「线」：弧长 97.6–170.8px / 宽 8.5–13.4px → **长宽比 7–20:1（中位 ≈12:1）**；两端在最后 18% 长度内收窄到 45%，配合 12 个采样点，收出来的是**针尖**（`/tmp/crop-scraps4.png` 放大 3 倍，可见多处三角尖刺）；α 235/210 半透明、交叠处互相透出，密集成团后读作一撮红色细线。红橙 + 10:1 以上长宽比 + 尖头 + 成团，在浅黄果肉上的第一解释是「划破了在流血」——这是**性质问题，比丑严重**。

**判据（写死，避免下一轮再讨论颜色）**：读成「线」只由**长宽比与端点**决定，与颜色无关。

| | v4（读作线） | v5（读作一片卷起来的皮） |
|---|---|---|
| 弧长 | 97.6–170.8px | **25–45px** |
| 宽度 | 8.5–13.4px | **6–9px** |
| 长宽比 | 7–20:1（中位 12:1） | **2.8–7.5:1（中位 ≈4.5:1）** |
| 端点 | 收窄到 45% → 针尖 | **几何圆头（半圆），零收窄** |
| 转角 | 60°–120°（实际因直线段占比被压到 ≈40°） | **100–150°（整条即弧）** |
| 透明度 | 235 / 210（0.92 / 0.82） | **217–242（0.85–0.95）单条取值** |
| 生成频率 | 1–2 条/次 | **1 条/次** |
| 同屏上限 | 220 | **80** |

- **中心线改成纯圆弧，取消直线段**（这一条是必须的，不只是参数）：v4 的结构是「直线段占 65%–75% + 末端单侧圆弧，半径 = 长度 × (0.30–0.45) 且 ≥2.2 × 条宽」。长度压到 25–45px 后，`straight = 0.65 × 35 ≈ 22.8px` 已吃掉七成，剩余约 12px 在半径 ≥`2.2 × 7.5 = 16.5px` 上只能转 **≈42°**——**在数学上拿不到 100–150° 的卷曲**。v5 直接把整条中心线作为一段圆弧：`R = 弧长 / 转角(rad)`，弧长 25–45px、转角 100–150° → `R = 9.5–25.8px`。转角 <180° 且 `R ≥ 1.6 × 半宽`，因此**不自交成环**（这条约束现在是几何推论，不再需要 v4 的 `MIN_RADIUS_PER_WIDTH` 硬下限，该常量随之删除）。
- **端点是几何圆头，不是 `Cap.ROUND`。** `Cap.ROUND` 是 `Paint(STROKE)` 的属性，对 `Paint(FILL)` 没有意义——这是 v4 遗留的一处口径混淆，v5 明确：圆头在**填充多边形里用几何实现**，每端追加一段近似半圆的贝塞尔（2 段 `cubicTo`，控制点系数 0.5523，半径 = 该端半宽，每端 +2 顶点）。观感等价于 `Cap.ROUND`，但主体仍然是「面」。**禁止**为拿圆头而把皮的主体改回 `STROKE`。
- **宽度**：由屏宽比例改为**绝对像素 6–9px**（`STRIP_WIDTH_MIN_PX = 6` / `STRIP_WIDTH_MAX_PX = 9`，条宽在区间内按 seed 取）。`STRIP_WIDTH_RATIO` 与 `STRIP_WIDTH_RANGE_RATIO` **删除**（不保留双份口径；spec 的宽度也是绝对 px，两者同一单位）。长度同理改绝对像素：`STRIP_ARC_LEN_MIN_PX = 25` / `STRIP_ARC_LEN_MAX_PX = 45`，`STRIP_LENGTH_BASE_RATIO` / `STRIP_LENGTH_RANGE_RATIO` 删除。
- **宽度沿弧长基本等宽**：`STRIP_EDGE_WAVE_AMPLITUDE` 0.30 → **0.12**。v4 的 0.30 起伏叠加在 30px 短弧上，会把刚做好的圆头重新压成尖角（这是「像血丝」的第二个来源）。两端收窄的全部常量（`STRIP_END_TAPER_RATIO`、`END_TAPER_WIDTH`）**删除**——见判据表：零收窄是硬要求。
- **颜色与厚度**：沿弧长分两段——前 55%–65% 用 `STRIP_COLOR_HEAD = #F07030`、后段用 `STRIP_COLOR_TAIL = #E8551F`（这就是「`#E8551F` → `#F07030` 的渐变」的两段实现，比逐条 `LinearGradient` 便宜、且不需要 per-strip shader；两段在弧中相接，接缝是直线边、恰好对齐，看不出断口）。两段各合并进一条 `Path` → **仍是 2 次 `drawPath`，不新增绘制结构**。单条 α 由 seed 在 **217–242** 内取，v4 的 235/210 **删除**（210 = 0.82 已跌破 0.85 下限，也是「成团发闷」的来源之一）。
- **1px 亮边（「有厚度」的关键，别省）**：把每条弧的**外侧边线**合并进第 3 条 `Path`，`Paint(STROKE, strokeWidth = 1f, STRIP_EDGE_COLOR = #FFC08A, STRIP_EDGE_ALPHA = 140)`，画在两段填充**之上**。它模拟卷边的受光面，是「一片卷起来的皮」与「一条色带」之间的主要差别。**这不违反「不许用描边代替面」**：禁令针对皮**主体**——主体是填充多边形；亮边是 1px 宽的受光边，不承担形状、也不随粒子数增加绘制次数（全部合并进 1 条 `Path`）。
- **一次只生成 1 条**：`CarrotView.spawnStrips` 现为 `if (gained >= 6) 2 else 1`，v5 固定 **1 条**（该函数只改这一行）。密度是「糊成团」的直接原因，而单条已从「细长条」变成「短卷」，视觉重量本来就更高。同屏上限 `MAX_PEEL_STRIPS` 220 → **80**（spec 的「≤220」同步改为「≤80」）。
- **明确禁止**（写进 spec 的可判定措辞）：主体用 `STROKE` 细线、单条宽度 <5px、靠半透明叠加成团、任何会把端点收成尖角的收窄。

**皮堆：从「一整块实心」改成「参差叠放的一片片」（v5 重写）**

v4 的皮堆记录是「长 68–188px、全厚 7–11px、倾角 ±6° 的四边形」，两个成因让它只能是块不是堆：

1. **外轮廓由长直边拼出**。近水平（±6°）的 68–188px 长直边必然是「长横段 + 突然竖跳」，读作像素化锯齿。**这不是抗锯齿失效，调 AA 修不掉**——换掉长直边才是修法。
2. **片比堆高还厚**。全厚 `= 条宽 × PILE_HALF_THICK_RATIO(0.6) × 2` ≈ 7–11px，而 `STACK_STEP_PX = 5px`：新片必然把前一片吞掉，「一片压一片」的缝在设计上就不存在。

v5：

- **形状改「一段压扁的弧片」**：每片用上下两条 `quadTo` 弧围成（上边凸、下边凹），横向跨度 **20–45px**、全厚 `= 条宽 × PILE_HALF_THICK_RATIO(0.42) × 2` ≈ **5.0–7.6px**。厚度是一个**双边窗口**，两个边界都是硬约束：
  - **下界 `≥ STACK_STEP_PX (5px)`**：片比堆高薄 → 相邻片之间出现 1px 级的横向缝，能透过缝看到背景，皮堆会读成一排悬空的板条。
  - **上界 `≤ 1.55 × STACK_STEP_PX (7.75px)`**：片太厚 → 回到 v4 的「新片吞掉前片」，缝在设计上不存在。（上界取 1.55 而不是 1.5 是**由常量算出来的**：`0.84 × 9px(最宽条) = 7.56px`，取 1.5 会被自身取值打破。）
  - 因此实际是 1.0–1.55 × 堆高（相邻片纵向重叠 0–2.6px，**不断开**），「留缝」改由**横向错开**与**两色交替**给出（见下两条）。轮廓由许多**短弧**拼成，v4 的长横段消失。
- **片间必须留缝**：每片落地按 `PILE_OFFSET_MIN/MAX = 2..4px` 左右交替错开（由皮堆的确定性 RNG 决定），倾角 `±PILE_TILT_HALF_DEG(8°)`；于是相邻片在**轮廓**上留下高度不等的缺口，而纵向仍然压住（不断开、不透背景）。**不得**用一整块实心形状代替，也不得把缺口填掉。
- **宽度递增**：片半长的基准随堆内序号线性增加 `PILE_WIDEN_STEP = 0.02 / 片`，封顶 `PILE_WIDEN_MAX = 1.35×`——越往上堆越宽，整堆呈「底窄、往上变宽、边缘参差」的一堆，而不是 v3 那种等腰尖山。
- **两色交替**：按落地序号奇偶分到 `PILE_COLOR_LIGHT = #C4400F` 与 `PILE_COLOR_DARK = #B23A0C`（都**深于**飞行中的 `#E8551F / #F07030`，表达落地受压的阴影），两条合并 `Path` 各画一次。**单一纯色填满是禁止项**：留缝 + 两色才读成「一堆皮」，而不是「拿橙色彩笔涂了一块」。
- **物理一点不动**：`stackHeights` 仍按 `STACK_STEP_PX`（5px）增高、`STACK_BUCKETS = 40`、`MAX_STACK_RATIO = 0.22`、`PILE_SEGMENT_CAP = 320`（环形缓冲溢出整体重建）、重力与速度随机全部保留。

**v5 删除清单**（删的时候必须同步删掉所有引用，一个都不许留双份）：`STRIP_WIDTH_RATIO`、`STRIP_WIDTH_RANGE_RATIO`、`STRIP_LENGTH_BASE_RATIO`、`STRIP_LENGTH_RANGE_RATIO`、`STRIP_CURL_RADIUS_BASE`、`STRIP_CURL_RADIUS_RANGE`、`STRIP_END_TAPER_RATIO`、`MIN_RADIUS_PER_WIDTH`（含 `PeelStripSystem` 内的同名私有常量 `MIN_RADIUS_PER_WIDTH` / `END_TAPER_WIDTH`）、`STRIP_ALPHA_LIGHT`、`STRIP_ALPHA_DARK`、`PILE_COLOR`（被 `PILE_COLOR_LIGHT/DARK` 取代）、`PILE_TILT_DEG`（被 ±8° 的两片倾角取代口径）。**v5 只动这些常量与 `PeelStripSystem` / `buildStripeStops` / `spawnStrips` 三处代码**；D3、D12、圆肩、横纹、蒂叶、根须、末端圆钝、`volume(t)` 一律不动。

**备选与否决理由**

- 逐格 `drawRoundRect`：否决。2240 次绘制在低端机上直接破 16.7ms 预算。
- **屏幕空间掩码（v4 采纳，方案见 D12）**：注意它与 v2/v3 否决过的「低分辨率位图 + `BitmapShader` 做双线性果肉」**不是同一条路**。当时否决的是「把 (segment, v) 矩形空间的位图用单个 `Matrix` 映到锥面」——最粗处与钝尖的横向比例差约 4 倍，果肉边界在尖端必然横向错位。v4 的掩码是**屏幕空间、逐像素反投影生成**的，从头到尾不存在「矩形 → 锥面」的映射问题。**不要因为本文件旧文本里有那条否决就否定 v4。**
- `drawBitmapMesh` 把 (segment, v) 位图变形贴到锥面：否决。一次绘制、边界也能平滑，但需要 57×41 的 mesh（两套坐标 ≈4700 个浮点/帧），(segment,v) → 屏幕是非仿射映射只能靠 mesh 近似，且 mesh 变形在部分 GPU 上走慢路径；风险高于收益。
- 等值线（marching squares）取等值线得到光滑边界：边界最平滑，但**否决**——需新增约 200 行、且渲染器依赖 `android.graphics` 完全无法在 JVM 侧断言；本轮首要风险是「又改坏」。
- 档位提到 10 / 12 / 16：**v4 明确否决**。台阶来自几何（每格一个四边形）而不是档数，v3 的截图已经证明；12 档等于 14 次 `drawPath`，直接破 12 次预算。
- 保留顶点抖动并调小幅度：否决，且已随网格几何一起消失。`CELL_JITTER_RATIO` **删除常量**（没有顶点可抖），不得复活。
- 用 `drawVertices` 一次画完整张带逐顶点 α 的三角网：技术上能一次搞定且没有量化，但仍**不作为首选**（换成另一套 API、不可 JVM 断言、不同 GPU 路径表现未知）。v4 把它降级为 D12-H 的**第 4 级退路**：只有掩码路线连「降采样 + 降频」都不达标时才用。
- 皮条继续用 `STROKE`，只是加粗并给 `strokeWidth` 加起伏：否决。`strokeWidth` 是整条 `Path` 统一的，无法逐段变宽；要实现边缘起伏只能拆成多条子路径，`drawPath` 次数会随粒子数增长，破预算。
- 皮堆保留山形轮廓只换颜色：否决。`/tmp/carrot-v3-strips.png` 底部那一排锯齿尖山既不像皮也不像堆；皮的堆叠语义是「一片压一片」，必须画成片。
- **皮屑只把 α 调成不透明、宽度/长度不动**（v5 明确否决）：否决。α 只影响「透不透」，长宽比不变就仍然是线；「像血丝」的成因是长宽比 12:1 + 针尖，不是透明度。
- **皮屑改用 `STROKE` + `Cap.ROUND` 拿圆头**（v5 明确否决）：否决。那会退回 v3 的「软管」语义（`strokeWidth` 对整条统一、两端只能圆帽），而且一旦允许描边，后续任何人把宽度调细就立刻回到「线」。圆头的观感用**几何半圆**在填充多边形里等价拿到，见上。
- **皮屑靠「多生成几条 + 更细」来表现「削了很多」**：否决。皮屑的视觉密度已经过头；削得多应该由**皮堆高度**表达（`STACK_STEP_PX` 累积），而不是靠空中同时飞更多条。
- **皮堆加密记录条数或把倾角调小来消锯齿**：否决。锯齿来自**长直边的方向**，倾角变小只会让横段更长、台阶更明显；必须换成短弧片。
- **条纹保留 17 个停靠点、只把对比降到 0.10**：否决。瓦楞感主要来自**等距**（`k/(STOP_COUNT-1)`），降对比只会让瓦楞变淡但仍然是瓦楞；必须同时把条数降到 10 并加 seed 抖动。
- **给果肉条纹单独加对比增益（表位置共用、幅度乘一个系数）**：否决。实测果肉条纹已经可见（相邻差 ≈14%），加增益会把瓦楞感带回来，也破坏了「表皮与果肉严格同一套」的结构保证。果肉不达标时改基色，见 Risks。
- 保留 v3 的体积叠加层、只调它的停靠点数值：否决。它叠在果肉**之上**，与果肉自身的明暗是两次独立叠加，边界处两者相乘会叠出第三条暗带；把体积烘进表皮停靠点与果肉色族（v4）是唯一能保证「果肉与表皮明暗严格同一套」的写法。
- 把果肉画成「表皮色 → 果肉色」的竖向渐变（不做区块）：仍然否决。那样削除进度只看颜色深浅，弧形削痕与覆盖率都表达不出来。

### D9 参数集中：`PeelTuning`

上述所有可调数值统一定义在纯 Kotlin 的 `PeelTuning` object 中。**单测断言必须引用常量，不得写死魔数**，否则一次手感调参会连带改测试。

v2 新增、v3 重订、v4 新增、v5 重订的常量分组（都在 `PeelTuning`，供 D3 / D8 / D11 / D12 共用）：

- 形体（v3 三段式）：`SHOULDER_V = 0.08`、`SHOULDER_PROFILE = 0.94`、`TAPER_START_V = 0.68`、`MIN_PROFILE = 0.23`、`BEND_RATIO = 0.06`；`CAP_DEPTH_RATIO = 0.45`（圆肩封顶的凸起深度，单位：行高）
- 笔刷（物理单位，取代 `BRUSH_RADIUS_CELLS`）：`BRUSH_RADIUS_THETA_DEG = 20`、`BRUSH_RADIUS_V_RATIO = 0.114`
- 渲染（**v5 改条数与新增抖动**）：`STRIPE_STOP_COUNT = 10`（v3 的 13 → v4 的 17 → **v5 的 10**）、`STRIPE_POS_JITTER = 0.35f`（新增，停靠点位置抖动的幅度，单位 = 基础间距 Δ）、`STRIPE_POS_MIN_FACTOR = 0.55f` / `STRIPE_POS_MAX_FACTOR = 1.65f`（新增，抖动后相邻间距的钳制窗口，下界由「周期 ≥45px」反算）、`STRIPE_MIN_SPREAD_RATIO = 1.4f`（新增，间距比下限，不满足则重抽至多 3 次）、`WRINKLE_COUNT_MIN = 4`、`WRINKLE_COUNT_MAX = 6`、`LEAF_COUNT_MIN = 5`、`LEAF_COUNT_MAX = 7`、`LEAF_STROKE_RATIO = 0.022`。**v4 删除** `FLESH_BUCKETS` 与 `CELL_JITTER_RATIO`：果肉不再分档、不再有顶点栅格（见 D8 / D12）
- 皮屑（**v5 重订**，取代 v3 的笔宽口径与 v4 的屏宽比例口径）：`MAX_PEEL_STRIPS = 80`（220 → **80**）、`STRIP_WIDTH_MIN_PX = 6`、`STRIP_WIDTH_MAX_PX = 9`、`STRIP_ARC_LEN_MIN_PX = 25`、`STRIP_ARC_LEN_MAX_PX = 45`、`STRIP_CURL_TURN_DEG_MIN = 100`、`STRIP_CURL_TURN_DEG_MAX = 150`、`STRIP_EDGE_WAVE_COUNT_MIN = 1`、`STRIP_EDGE_WAVE_COUNT_MAX = 2`、`STRIP_EDGE_WAVE_AMPLITUDE = 0.12`、`STRIP_COLOR_HEAD = 0xFFF07030`、`STRIP_COLOR_TAIL = 0xFFE8551F`、`STRIP_ALPHA_MIN = 217`、`STRIP_ALPHA_MAX = 242`、`STRIP_EDGE_COLOR = 0xFFFFC08A`、`STRIP_EDGE_ALPHA = 140`、`STRIP_EDGE_STROKE_PX = 1f`
- 皮堆（**v5 重订**）：`PILE_COLOR_LIGHT = 0xFFC4400F`、`PILE_COLOR_DARK = 0xFFB23A0C`、`PILE_HALF_THICK_RATIO = 0.42`（**双边窗口**：全厚须落在 `[STACK_STEP_PX, 1.5 × STACK_STEP_PX]`，见 D8 皮堆节）、`PILE_HALF_LENGTH_BASE_RATIO = 0.45`、`PILE_HALF_LENGTH_RANGE_RATIO = 0.20`、`PILE_OFFSET_MIN_PX = 2f`、`PILE_OFFSET_MAX_PX = 4f`、`PILE_TILT_HALF_DEG = 8f`、`PILE_WIDEN_STEP = 0.02f`、`PILE_WIDEN_MAX = 1.35f`、`PILE_SEGMENT_CAP = 320`、`STACK_STEP_PX = 5`
- 明暗三点光（D8 v4，**v5 只改 `STRIPE_CONTRAST`**）：`KEY_CENTER_T = 0.36f`、`KEY_WIDTH_T = 0.17f`、`KEY_GAIN = 0.22f`、`CYLINDER_DARKEN = 0.34f`、`CYLINDER_EXPONENT = 1.8f`、`RIM_CENTER_T = 0.972f`、`RIM_WIDTH_T = 0.028f`、`RIM_GAIN = 0.10f`、`CONTACT_SHADOW_GAIN = 0.16f`、`CONTACT_SHADOW_WIDTH_T = 0.10f`、`HIGHLIGHT_TINT = 0xFFE9C8`、`HIGHLIGHT_MIX = 0.6f`、`STRIPE_CONTRAST = 0.10f`（0.15 → **0.10**）
- 末端圆钝（D8 v4）：`TIP_ROUND_CONTROL_RATIO = 4f/3f`（单位 = 末端半宽 `halfWidthAt(1f)`，**不是行高**）
- 根须（D8 v4）：`ROOT_HAIR_COUNT_MIN = 6`、`ROOT_HAIR_COUNT_MAX = 10`、`ROOT_HAIR_LENGTH_RATIO = 0.10f`、`ROOT_HAIR_INSIDE_RATIO = 0.6f`、`ROOT_HAIR_STROKE_RATIO = 0.008f`
- 掩码管线（D12 v4）：`MASK_DOWNSCALE = 2`、`MASK_MAX_PIXELS = 400_000`、`MASK_EDGE_LO = 0.34f`（上界直接用 `CELL_PEELED_THRESHOLD = 0.5f`）、`ASIN_LUT_SIZE = 512`（表长 513）、`MASK_MAX_DIRTY_RECTS = 3`、`MASK_DIRTY_PAD_RATIO = 0.45f`、`MASK_DIRTY_SMOOTH_CELLS = 2`、`MASK_FULL_REBUILD_RATIO = 0.70f`
- 停滞换根（D11）：`AUTO_ADVANCE_STALL_MS`、`AUTO_ADVANCE_MIN_COVERAGE`、`AUTO_ADVANCE_MIN_STROKE_V_RATIO`、`AUTO_ADVANCE_PROGRESS_EPSILON`

`RING_COUNT` 28 → 56、`SEGMENT_COUNT` 36 → 40；`BRUSH_RADIUS_CELLS` 删除（由物理单位两个常量取代），删除时必须同步删掉对它的所有引用，不得留双份参数。v3 删除 `PROFILE_EXPONENT`（线性幂次曲线已被三段式 smoothstep 取代）与 `STRIP_CURL_RATIO`（被转角/半径两个常量取代），同样不得留双份。

**v4 的删除清单**（删的时候必须同步删掉所有引用，一个都不许留双份）：`FLESH_BUCKETS`、`CELL_JITTER_RATIO`（果肉改掩码后两者都无对象）、`CarrotRenderer` 内的 `EDGE_SHADOW` / `HIGHLIGHT` / `overlayPaint` / `overlayPath`（体积叠加层删除）、`skinShade` / `fleshShade` 两个旧亮度函数（被同一个 `volume(t)` 取代，**不许留两套明暗**）、`fleshPaints` / `fleshPaths` / 顶点栅格（`vertexX` / `vertexY` / `addFullQuad` / `addSplitCell` / `quantize` / 三遍 `smoothPass` 中的后两遍）、`PeelStripSystem` 内的 `COLOR_LIGHT = #F0A85C` / `COLOR_DARK = #D9773B`（换成 `STRIP_COLOR_*`）与山形皮堆的 `quadTo` 轮廓。`MAX_STACK_RATIO = 0.22` 与 `STACK_BUCKETS = 40` 保留——皮堆的高度上限与横向分桶语义不变，只换绘制方式。

**v5 的删除清单**（同样一个都不许留双份）：`STRIP_WIDTH_RATIO`、`STRIP_WIDTH_RANGE_RATIO`、`STRIP_LENGTH_BASE_RATIO`、`STRIP_LENGTH_RANGE_RATIO`、`STRIP_CURL_RADIUS_BASE`、`STRIP_CURL_RADIUS_RANGE`、`STRIP_END_TAPER_RATIO`、`STRIP_ALPHA_LIGHT`、`STRIP_ALPHA_DARK`、`PILE_COLOR`、`PILE_TILT_DEG`，以及 `PeelStripSystem` 内的两个私有常量 `MIN_RADIUS_PER_WIDTH`、`END_TAPER_WIDTH`（它们的职责已被「整条即弧」与「零收窄」取代）。`MAX_STACK_RATIO` / `STACK_BUCKETS` / `STACK_STEP_PX` / `PILE_SEGMENT_CAP` / `PILE_RNG_STEP` / `PILE_RNG_OFFSET` **保留并沿用**（物理与确定性伪随机不动）。

**41 条单测一条都不用改**：`app/src/test/` 下没有任何用例引用 `MAX_PEEL_STRIPS`、`STRIP_*`、`PILE_*`、`STRIPE_*`（已用 `grep` 核验），因此 v5 改这些常量在机械上不可能改动引擎行为断言。这也是 v5 敢在「最后一轮」动 `MAX_PEEL_STRIPS` 的前提——它不是手感参数，是渲染侧容量。

### D10 验收自动化边界

- 可自动验证：`PeelEngine`（网格初始化、锥度反投影与渲染取点的互逆性、「只在中段划也能达完成阈值」的可达性、插值补点、累加与钳制、覆盖率、完成事件一次性、停滞换根的三条件与边界、换根重置）与 `SandSynth`（样本范围、能量、滤波器随 `speedNorm` 的变化趋势、包络释放）→ `./gradlew testDebugUnitTest`。
- 停滞换根的时间维度靠 `PeelEngine.tick(nowMs)` 注入假时间驱动，**不需要** `Thread.sleep`、不依赖真实时钟，因此可确定性复现。
- 只能手工确认：手感、听感、视感、震动质感、外观是否「像胡萝卜」（形比是否「中段等宽 + 圆肩 + 钝尖」、果肉是否有竖条纹、削痕边界是否顺着笔刷圆弧、皮条是否不自交）、换根节奏是否舒服。
- 因此验收结论按契约取「通过」（构建 + 测试退出码 0），但摘要必须标注「感官项为手工确认，未纳入自动断言」。
- 本修订**没有**把任何一个原本可自动断言的点推到手工：D3 的锥度、D11 的计时全部留在纯 Kotlin 层。唯一被「降级」的是 D8 的分档色阶是否可见——那本来就是观感问题，退路写在 D8 里。
- **v4 的手工确认项变多了，但不是「降级」**：掩码管线（D12）整体落在 `android.graphics` 里——逐像素 alpha、双线性边界、带状皮条都无法在 JVM 侧断言，故 v4 的验收证据是「`assembleDebug` + 41 条既有单测全绿（一行不改）」+「3 张真机截图逐条人工确认」+「`dumpsys gfxinfo` 的 Janky」。之所以不算降级：v4 **没有改动任何一个已自动断言的行为**（`peel` 包零改动，D3 映射、D11 计时、D5 合成、D6 节流全部原样），而且 v3 那条「分档色阶是否可见」的手工项已随分档删除而消失。
- **v5 的手工确认项就是外观本身，没有新增自动断言，也没有降级任何既有断言**：皮屑/皮堆/条纹全部落在 `android.graphics` 的绘制路径上，JVM 侧无法断言「看起来像皮」。v5 的证据是「`assembleDebug` + 41 条既有单测一行不改全绿」+「3 张真机截图逐条人工确认」+「`paths=` ≤8」+「`dumpsys gfxinfo` 的 Janky」。之所以不算降级：v5 **没有改动任何一个已自动断言的行为**（`peel` 包零改动），而且改动的常量在 `app/src/test/` 里**一次都没被引用**（已 `grep` 核验），所以「单测全绿」在 v5 是机械事实而不是运气。新增的手工项（皮屑长宽比 ≤7.5:1 与圆头、皮堆能数出一片片、条纹周期 ≥45px 且间距不等）全部写进了 spec 的可判定措辞，验收时逐条对照，不使用「更好看了」这类不可判定表述。

### D11 「永远削不完」的口径：停滞自动换根（完成判定的第二通道）

真机实测缺口：`asin` 反投影把物理宽度压到角度上，最外侧两列对应的屏幕带极窄，笔刷要吃到最后列必须让手指进到轮廓线附近。按 D3 的离线复算，v1 常量下当玩家的横向划动宽度落在 `|u| ≈ 0.83–0.87` 这个区间时，覆盖率会停在 **0.87–0.92 之间任意值**（实测抓到 0.906）而永远到不了 `COVERAGE_COMPLETE = 0.92` —— 这一根永远结束不了，玩家卡死在同一根胡萝卜上，「无限下一根」直接失效。区间不宽，正是「有的人能削完、有的人削不完」的成因，也让纯靠构造很容易漏掉。这是 D3 几何与 0.92 阈值共同造成的**口径缺口**，不是实现的 bug。

**拍板：允许「停手换根」。** 解压玩具不需要强迫玩家把皮削干净；被划到不想再划的那一根，应该自己走掉。

**触发口径（三条同时满足，缺一不可）**

1. **还没完成**：`isComplete == false`（已走覆盖率达阈值通道的不再重复）。
2. **削够了**：`coverage ≥ AUTO_ADVANCE_MIN_COVERAGE = 0.5f`。防止「碰一下就被换根」——那会让胡萝卜像在逃避手指。
3. **还在划、但没进展**：
   - 自「进展断点」起累计划动距离 ≥ `AUTO_ADVANCE_MIN_STROKE_V_RATIO = 0.25` × `carrotHeight`，**且**
   - 距该断点已过 ≥ `AUTO_ADVANCE_STALL_MS = 1200` ms。
   - 「进展断点」在 `coverage` 比断点值上涨 ≥ `AUTO_ADVANCE_PROGRESS_EPSILON = 0.01` 时前移（同时清零距离与计时）。

第 3 条里的「还在划」是**对纯计时口径的否决点**：若只看「1.2 秒没有新的削除累加」，玩家削到 60% 撒手歇一下，胡萝卜就会自己跑掉——玩家会认定丢进度是 bug。加上「期间确实还在划」才把两种情形分开：卡住削不完的人在划、没涨幅；歇手看效果的人根本没划。

**为什么不下调 `COVERAGE_COMPLETE`**
降到 0.88 会让「明明还剩一大片皮」的胡萝卜被判定完成并扔掉，比卡住更不像削完。阈值不动，另开通道。

**接口（纯 Kotlin，可在 JVM 单测里用假时间驱动）**

- `PeelEngine.tick(nowMs: Long)`：帧循环泵。`CarrotView.step()` 每帧调一次，引擎据此推进停滞计时并锁存完成状态。不引用任何 `android.*`，时间由调用方给，测试传假时间即可。
- 内部只有一个私有锁存 `finished: Boolean`，覆盖率通道与停滞通道都只写它；`advanceReason` 记录是谁写进去的。**不新增第二个一次性事件**。
- `PeelEngine.applyStroke(...)` 内部累加本次划动距离（屏幕 px），供第 3 条判定——不需要 View 额外配合。
- 已有的 `consumeCompletionEvent(): Boolean` **签名与语义不变**（首次 true、之后恒 false），只是当 `finished` 由停滞通道锁存时也会返回 true。这样批 1 已绿的 `completionFiresExactlyOnce`、`resetClearsProgress`、`newEngineIsFullyPeeledZero` 一行都不用改——这是本设计刻意保全的既有契约。
- 新增只读属性 `advanceReason: AdvanceReason`（`NONE` / `COVERAGE_COMPLETE` / `STALLED`），供 logcat 与验收区分「削完了」和「停手了」，也供单测断言走的是哪条通道。
- `reset(seed)` 一并清零停滞状态（断点覆盖率、累计划动距离、断点时刻、完成锁存、`advanceReason`）。
- `isComplete` 的语义**保持**「覆盖率达阈值」，不因停滞换根变成 true——否则日志里 `coverage=0.6 complete=true` 会非常难解释。**术语对齐**：spec 里的「判定完成 / 该根结束」对应引擎的 `finished` + `consumeCompletionEvent()`（两条通道都算），不对应 `isComplete`（只代表覆盖率这一条）。

**否决的其它口径**

- 只把 `COVERAGE_COMPLETE` 从 0.92 降到 0.88：见上。
- 做成 `shouldAutoAdvance(nowMs)` 纯谓词 + 独立的一次性事件：否决。一根胡萝卜会有两个一次性事件（覆盖率事件 + 停滞事件），View 必须同时消费两者，正是「两条通道各触发一次」这个漏洞的来源；纯读谓词还得每帧重复求值才能对外表现为一次性。改为 `tick(nowMs)` 单点写入私有 `finished`，既有事件继续充当唯一出口——判定逻辑本身仍是纯的（输入只有 `coverage` 与注入的时间）。
- 靠收窄角度带（±75° → ±65°）或放大角向笔刷让「只在中间划」也能到 0.95：作为**辅方案已采纳**（D3 的 `BRUSH_RADIUS_THETA_DEG = 20°`），但它只让「更容易削完」，不构成**保证**——D3 的离线复算已给出它把陷阱区从 `|u|≲0.87` 推到 `|u|≲0.83`，仍留一段。所以必须保留停滞通道作为兜底：任何一根都会在玩家停止有效削除后结束。
- 让 View 自己起 `Handler.postDelayed` 计时器：否决。不可单测，且 Activity 重建 / 切后台会漏取消，是典型的「实现里有、验收里没有」的逻辑。

### D12 离屏掩码果肉管线（v4 新增）

**目标**：让「已削 / 未削」的边界成为**像素级连续**的曲线，跟着笔刷圆弧走，既没有沿网格行列的直角台阶，也没有等 alpha 平台造成的「磨砂膜」；同时**不得让帧预算变差**。

**A. 掩码的坐标空间、分辨率与内存**

- 掩码是**屏幕空间**位图（`Bitmap.Config.ARGB_8888`，预乘），覆盖胡萝卜的**静止位**包围盒（不含转场平移/缩放——转场变换仍由 `Canvas` 在绘制时施加，与 v3 相同）：
  `left/right = min/max over v ∈ [0,1] of edgeLeft/RightXAt(v)`；`top = yAt(0) - 0.5 × rowHeight`；`bottom = yAt(1) + 1.3 × halfWidthAt(1f)`（末端圆钝要留够）。@1220×2712 ≈ **528 × 2027 px**。
- 采样率 `MASK_DOWNSCALE = 2`（半分辨率）→ 位图 ≈ **264 × 1014 = 268K 像素 ≈ 1.07MB**。若面积超过 `MASK_MAX_PIXELS = 400_000`，自动把 downscale 提到 3（更大屏 / 折叠屏自动降级）。
- **为什么不是全分辨率**：全分辨率内存 4.3MB、逐像素工作量 ×4；而边界柔度本来就要 ≥1 个网格（≈16–35px），半分辨率位图经双线性放大后的有效柔度 2–4px，远细于需求，肉眼不可辨。
- **复用**：只在 `onViewportChanged`（尺寸变化）时重建，旧位图 `recycle()`。**绝不在帧内 `Bitmap.create`**（D2 的零分配约束）。

**B. 逐像素怎么算（`FleshMask.update(engine, rects)`）**

对脏矩形内每个掩码像素（像素中心换算到屏幕坐标 `sx, sy`）：

1. `v = (sy - carrotTop) / carrotHeight`；`v < 0` 或 `v > 1` → alpha 0。（末端圆钝区没有网格格，保持表皮色，与 v3 一致。）
2. **每行只算一次** `cx = centerXAt(v)`、`hw = halfWidthAt(v)`——这是把 `asin` 从二维降到一维的关键，逐像素不再调几何函数。
3. `u = (sx - cx) / hw`；`|u| ≥ 1` → alpha 0。
4. `θ = asinLut(u)`：**513 点查表 + 线性插值**。用表替代 `Math.asin`（≈50ns/次）是把逐像素成本压进预算的前提；0.5° 的角度误差折算到屏幕 ≤2px，不影响「边界跟着笔刷走」。
5. `segF = (θ + HALF_SPAN_DEG) / SEGMENT_SPAN_DEG × SEGMENT_COUNT - 0.5`、`ringF = v × RING_COUNT - 0.5`（转到**格中心**坐标系，再 floor/ceil 并钳制到合法区间）。
6. `value = bilerp(smoothedField, segF, ringF)`。**双线性插值是「没有台阶」的核心**：场本身在格之间连续，等值线因此是光滑曲线，与网格行列无关。
7. `alpha = smoothstep(clamp((value - MASK_EDGE_LO) / (CELL_PEELED_THRESHOLD - MASK_EDGE_LO), 0, 1))`，`MASK_EDGE_LO = 0.34`、上界就是 `CELL_PEELED_THRESHOLD = 0.5`。过渡带在场上宽 0.16，折算到屏幕 ≈25–35px（满足 spec「过渡宽度 ≥1 个网格」的下限），并且**是单调渐变、没有一个等值平台**。
8. `dst = premultiply(fleshRowLut[col], alpha)`，写进复用的 `IntArray`。
9. 一个脏矩形全部填完后 **一次** `bitmap.setPixels(...)`。**不要逐行调用**：矩形高 ~170 行，那就是 170 次 JNI 往返，直接吃掉 1ms+。

**C. 果肉颜色 `fleshRowLut`**

- 长度 = 掩码宽度；构造时机 = 条纹停靠点重建时（换根 / 视口变化），成本 O(宽)。
- 每个元素 = 用 `stopPositions` 对 `fleshColors` 做**分段线性插值**——这与 `LinearGradient` 的求值方式逐点一致，所以「果肉保留与未削表皮同一套条纹与明暗」是同一份表的两次使用，而不是两次近似。
- 存**预乘 ARGB**。乘上 alpha 后即为可直接 `SRC_OVER` 上屏的预乘值，blit 时 `Paint` 不需要任何 `xfermode`（也就不需要 `saveLayer`）。

**D. 场平滑：整网格，不参与脏矩形优化**

每帧若有脏矩形，先对整张 56×40 = 2240 格的 `peeled` 做**一遍** 3×3 加权平滑（中心权重 3，≈20K 次乘加 ≈50µs）。脏矩形只用来限定**逐像素光栅化**的范围，不用来限定平滑——平滑本来就便宜，而它的扩散必须精确覆盖，否则边界会出现错位缝。**只做一遍**（三遍会重现 v3 的宽环带，理由见 D8「关键手法 2」）。

**E. 脏矩形合并策略**

- 入口：`renderer.markPeelDirty(x0, y0, x1, y1)`（屏幕坐标）。由 `CarrotView.ACTION_MOVE` 在每次 `applyStroke` 之后调用。
- 每段先外扩**可见影响半径**：
  - `padH = carrotHalfWidth × sin(BRUSH_RADIUS_THETA_DEG) × MASK_DIRTY_PAD_RATIO + MASK_DIRTY_SMOOTH_CELLS × 列宽`
  - `padV = carrotHeight × BRUSH_RADIUS_V_RATIO × MASK_DIRTY_PAD_RATIO + MASK_DIRTY_SMOOTH_CELLS × 行高`
  - `MASK_DIRTY_PAD_RATIO = 0.45`。取值依据：单次落笔在笔刷内加 `(1-d)^1.5 × 0.55`，值越过 `MASK_EDGE_LO = 0.34` 的半径只有笔刷半径的 **≈0.33**（解 `(1-d)^1.5 × 0.55 = 0.34`），取 0.45 留 36% 余量，再加 2 格覆盖平滑的扩散。**这是本设计唯一的近似**，验证方式见下与 Risks。
- 合并：维护至多 `MASK_MAX_DIRTY_RECTS = 3` 个矩形；新矩形与任一矩形相交（或间距 < 4px）→ 取并集；超过 3 个 → 合并成一个并集；并集面积 > `MASK_FULL_REBUILD_RATIO = 0.70` × 包围盒面积 → 直接整体重建（合并成 3 个大矩形会比整体重建更贵）。
- 典型量级（1220×2712）：单个脏矩形 ≈ **143 × 341 px** → 半分辨率 **72 × 171 ≈ 1.23 万像素/帧**。按 15–30ns/像素（查表 + 双线性 + 预乘）计 **0.2–0.4ms/帧**。一次 `applyStroke` 在一帧内补 3–7 个点，但它们都落在同一个笔刷盒里，合并后仍是 1 个矩形。
- 消费后清空列表（每帧一次）。

**F. 必须同时改 `CarrotView` 的一行（否则会原样重现台阶）**

v3 的 `ACTION_MOVE` 只在 `gained > 0`（有新格跨过 0.5 阈值）时调 `markFleshDirty()`。v4 的 alpha 取自**原始场**，亚阈值累积同样会移动边界——因此必须**每次 MOVE 都调** `markPeelDirty(fromX, fromY, x, y)`（`fromX/fromY` 用**覆盖 `lastTouch` 之前**的值）。否则边界只会在「有格跨阈值」的瞬间整块跳一次，读起来正是马赛克台阶。皮粒子与震动仍按 `gained > 0` 触发，不受影响。

**G. 每帧怎么用这张掩码**

```
canvas.save()
canvas.clipPath(bodyPath)                              // 与 v3 相同，不算绘制调用
canvas.drawBitmap(maskBitmap, srcRect, dstRect, blitPaint)
canvas.restore()
```

- 只 blit **已削包围盒** `peeledBounds`（掩码非零区域的并集，随脏矩形扩张），不 blit 整张位图：开局只削一小片时 blit 面积很小，成本随进度增长。
- `blitPaint` 必须开 `FILTER_BITMAP_FLAG`（双线性放大），否则半分辨率位图放大后边界会有 2px 级方块。
- 不用 `saveLayer` + `DST_IN`：那会在每帧申请一张全屏（3.3M px）离屏缓冲，是本方案最容易踩的性能坑。预乘位图 + `SRC_OVER` 已经把「alpha 裁剪」这件事做完了。

**H. 性能退路（按顺序试，不许跳步，更不许回头加网格/加档）**

1. `MASK_DOWNSCALE` 2 → 3：逐像素工作量 ÷2.25、内存 ÷2.25，边界柔度增加 1–2px（可接受）。
2. 掩码更新降到 **30Hz**（隔帧更新），blit 仍每帧做：边界最多滞后一帧，肉眼不可辨。
3. 只保留 1 个脏矩形（放弃多矩形，直接取并集）。
4. 仍不达标（Janky ≥5% 或帧时间中位 >16.7ms）：换 D8 备选里的 `drawVertices` 逐顶点 α 三角网。这是**退路**，不是首选。

**I. 内存与生命周期**

- 掩码位图 1.07MB；`IntArray` 脏矩形缓冲按 `MASK_MAX_PIXELS` 上限一次分配（≤1.6MB 的极端上限，实际按最大脏矩形 ≈70KB）；`asinLut` 513 float ≈2KB；`fleshRowLut` ≤1.4KB。全部在 `FleshMask` 内复用，帧内零分配。
- `MASK_DOWNSCALE` 变化或尺寸变化时重建并 `recycle()` 旧位图。
- **`peel` 包仍然不许 import `android.*`**：掩码属 render 层，`render/FleshMask.kt` 可以引 `android.graphics`。

**J. 换根首帧的捷径**

对外只有三个入口，名字固定（避免 `CarrotRenderer` 与 `FleshMask` 各叫一套）：`markPeelDirty(x0, y0, x1, y1)`（增量）、`markFullDirty()`（整体重建）、`draw(canvas)`。`CarrotRenderer.markFleshDirty()` 保留原名与语义，内部转调 `markFullDirty()`——`CarrotView` 里换根 / 视口变化那几处调用因此一行不用改。

换根后 `peeled` 全 0，不必跑逐像素循环：若自上次整体重建以来**一次 `markPeelDirty` 都没发生**，说明掩码全域为 0，直接 `bitmap.eraseColor(Color.TRANSPARENT)`（native memset）。只有「视口变化且已有进度」才需要全量重建（≈0.27M 像素 ≈5ms，一次性，且发生在 320ms 的 `ENTERING` 转场中，不会被打断）。

## 预期新增文件清单（实现阶段创建，供执行者对齐）

```
settings.gradle.kts
build.gradle.kts
gradle.properties
gradlew / gradlew.bat / gradle/wrapper/gradle-wrapper.properties / gradle-wrapper.jar
app/build.gradle.kts
app/src/main/AndroidManifest.xml
app/src/main/res/values/themes.xml
app/src/main/kotlin/com/carrot/peeler/MainActivity.kt
app/src/main/kotlin/com/carrot/peeler/CarrotView.kt
app/src/main/kotlin/com/carrot/peeler/render/CarrotRenderer.kt
app/src/main/kotlin/com/carrot/peeler/render/PeelStripSystem.kt
app/src/main/kotlin/com/carrot/peeler/render/FleshMask.kt        ← v4 新增（掩码管线，可引 android.graphics）
app/src/main/kotlin/com/carrot/peeler/peel/PeelEngine.kt        ← 纯 Kotlin，禁止 android.*
app/src/main/kotlin/com/carrot/peeler/peel/PeelTuning.kt        ← 纯 Kotlin，禁止 android.*
app/src/main/kotlin/com/carrot/peeler/peel/CarrotGeometry.kt    ← 纯 Kotlin，禁止 android.*
app/src/main/kotlin/com/carrot/peeler/audio/SandSynth.kt        ← 纯 Kotlin，禁止 android.*
app/src/main/kotlin/com/carrot/peeler/audio/SandAudioPlayer.kt  ← 唯一允许 android.media.*
app/src/main/kotlin/com/carrot/peeler/haptic/Haptics.kt
app/src/test/kotlin/com/carrot/peeler/peel/PeelEngineTest.kt
app/src/test/kotlin/com/carrot/peeler/peel/CarrotGeometryTest.kt   ← 批 3 新增（锥度/弯曲解析式）
app/src/test/kotlin/com/carrot/peeler/audio/SandSynthTest.kt
app/src/test/kotlin/com/carrot/peeler/haptic/HapticsTest.kt
```

批 3 的 v2 / v3 段**不新增主源码文件**：锥度几何进现有 `CarrotGeometry.kt`，停滞换根进现有 `PeelEngine.kt`，外观重画在现有 `CarrotRenderer.kt` 内完成；那两段的唯一新增文件是上面那一份纯 JVM 测试。

**v4 新增恰好 1 个主源码文件**：`render/FleshMask.kt`（掩码位图 + 逐像素光栅化 + 脏矩形合并）。这是 D12 的全部新逻辑，独立成文件是为了让 `CarrotRenderer.kt` 只负责「层怎么叠」，不把逐像素循环混进外观代码。`CarrotGeometry.kt` / `PeelEngine.kt` / `PeelTuning.kt` 的**逻辑**不动（`PeelTuning` 只增删常量）。

## 不要动的文件

- `openspec/specs/**` —— 主规格由 `wbspec archive` 从 delta 合并生成，实现阶段不得手写或改。
- `openspec/changes/archive/**` —— 已归档变更，任何情况下不改。
- `openspec/config.yaml` —— 技术栈档案，只读；构建/测试命令一律从它取用，不得改写。
- `openspec/changes/add-carrot-peeler/.openspec.yaml` —— schema 与创建日期，两行固定。
- 不新增 `app/src/main/assets/` 或 `app/src/main/res/raw/` 下的任何音视频文件。

## Risks / Trade-offs

| 风险 | 说明 | 缓解 |
|---|---|---|
| 手感参数需要真机调 | 笔刷角半径、强度、阈值决定「爽不爽」，纸上算不出来 | 全部集中到 `PeelTuning`，一次调参；单测引用常量而非魔数 |
| JUnit 可能不在离线缓存 | `testDebugUnitTest` 若因依赖缺失失败，会挡住「通过」结论 | 先试 `junit:junit:4.13.2`；失败则改用 Kotlin 插件自带的 `kotlin("test")`，全程不联网 |
| Android 15 音频延迟不可保证 | `MODE_STREAM` 小 buffer 仍可能有爆音/卡顿 | `PERFORMANCE_MODE_LOW_LATENCY` + 441 帧；若仍不稳退化为 882 帧；淡出用线性 `setVolume` 不用硬停 |
| 网格加密破帧预算（v2 新增，v4 更新） | 56×40=2240 格的果肉四边形 + 8 档量化 = 10 次 `drawPath`，填充率贴 16.7ms | v4 把果肉换成 **1 次位图 blit**（只 blit 已削包围盒）：全帧绘制 11 → **7 次**（5 `drawPath` + 2 `drawBitmap`），果肉层从「最多 8 层互相重叠的四边形填充」变成单层 blit，**填充率净下降**；新增的逐像素掩码成本 0.2–0.4ms 已单独列行。Janky ≥5% 时按 D12-H 的顺序降级，**不得**下调 `RING_COUNT` 或回退成格块 |
| 掩码逐像素更新的 CPU 成本（v4 新增） | 每帧对脏矩形内 ≈1.2 万像素做查表 + 双线性 + 预乘，估 0.2–0.4ms；若实现成逐行 `setPixels` 会涨到 1ms+ | ① 每行只算一次 `centerXAt/halfWidthAt`；② `asin` 换成 513 点查表；③ 一个矩形一次 `setPixels`；④ 只 blit 已削包围盒；⑤ 退路：downscale 2→3、掩码降到 30Hz、单脏矩形（D12-H 顺序，不许跳步） |
| 脏矩形近似会漏更新一条边（v4 新增） | 脏矩形按「笔刷可见影响半径 0.45×笔刷半径 + 2 格」外扩，是有意取的近似；若某次落笔的亚阈值累积刚好落在框外，会在边界留下一小段**未更新**的旧 alpha（表现为一条细的硬边或滞后） | 常量 `MASK_DIRTY_PAD_RATIO = 0.45` 的依据是「值越过 `MASK_EDGE_LO` 的半径只有笔刷半径的 ≈0.33」，已留 36% 余量；**验收必须做一项针对性检查：极慢速单次轻划**，看边界是否连续变宽。若发现漏更新，把 `MASK_DIRTY_PAD_RATIO` 调到 1.0（成本回到 ≈0.5ms/帧，仍可接受） |
| 掩码放大后边界过硬或过糊（v4 新增） | 半分辨率位图经双线性放大后有效柔度 2–4px；若 `MASK_EDGE_LO` 取错，边界要么像剪纸要么像开了强柔光 | 柔度由**一个**常量控制（`MASK_EDGE_LO`，0.34），调它一个就能双向修正；spec 的可判定下限是「过渡宽度 ≥1 个网格、单调递减、无等值平台」，与 25–35px 的当前取值一致 |
| 皮屑几何的 `Path` 顶点数（v4 新增，v5 更新） | 每条皮 12 个采样点 × 2 侧 + 两端圆头 ≈28 个顶点 | v5 把同屏上限从 220 降到 **80**，全帧最多 ≈2200 个顶点 + 一条 ≤80 段的亮边折线，比 v4 的 ≈5700 个**少一半以上**；顶点在 spawn 时算好，帧内仍只做刚性旋转 + 平移（零分配） |
| 皮屑变小后可能「读不清是皮」（v5 新增） | 25–45px 的弧在 1220px 屏上只有 2.0%–3.7% 屏宽，比 v4 的 8%–14% 小得多 | 用三个手段补辨识度：1px 亮边、6–9px 的宽度（长宽比仍在 ≤7.5:1 内）、皮堆承担「削了多少」的表达。若真机仍读不清，**先加宽到 9–10px**（长宽比不破阈值），**不许加长**——加长就回到「线」 |
| 条纹对比降到 0.10 后果肉相邻亮度差可能跌破 8%（v5 新增） | 按常量推算最坏情形（相邻两侧 `|stripe|` 都取 0.55）为 11.0%，实测会因预乘 blit 再损一点 | 若真机测量 <8%：**改 `FLESH_BASE`（`#F9DFA6` → 略深的 `#F5D79A`）**，把绝对差抬回来；**不得**把 `STRIPE_CONTRAST` 抬回 0.15（那会把瓦楞感带回来），也**不得**给果肉单独加增益 |
| 皮堆留缝过头会读作「散沙」或透背景（v5 新增） | 厚度低于 `STACK_STEP_PX` 会露出 1px 横向缝；错开幅度过大同样会散 | 厚度是**双边窗口**（`[5, 7.75]px`，由 `PILE_HALF_THICK_RATIO` 一个常量同时决定两端），错开只有 2–4px，缝只出现在轮廓上；验收项写成「堆是一整堆，但能数出一片片」——两个方向都要过 |
| 绘制调用由 6 升到 8（v5 新增） | `PeelStripSystem` 由 3 次 `drawPath` 升到 5 次（皮堆两色 + 皮屑两段 + 亮边） | 预算上限 12，余量 4 次；若 Janky ≥5%，**先**把皮堆两色合并回单色（回到 7 次），**不许**回退形状或取消亮边 |
| 删除体积叠加层后明暗只能改 `volume()`（v4 新增） | 少了独立叠加层这个「总亮度旋钮」，若真机觉得某侧太暗/太亮，只能改函数与常量 | `volume(t)` 的每一项各有一个独立常量（key / rim / cylinder / contact shadow），单改一项就能复测；停靠点表在换根或视口变化时重建，调参不需要改绘制结构 |
| 锥度映射与渲染走偏（v2 新增） | 反投影用 `halfWidthAt`、渲染若另算一套 `sin` 轮廓，两侧就会错位，且肉眼很难定位 | 两端只允许调用 `CarrotGeometry.xAt/vAt/centerXAt`，`CarrotRenderer` 里不得出现自己的 `sin(θ)×半宽` 写法；互逆性由 `renderAndEngineMappingAreInverse` 逐点断言 |
| 加密网格改变手感与完成难度（v2 新增） | 笔刷若仍以「格」为单位，改网格就改刀的实际大小 | 笔刷半径改用 `BRUSH_RADIUS_THETA_DEG` / `BRUSH_RADIUS_V_RATIO` 物理单位，与网格分辨率解耦；`BRUSH_RADIUS_CELLS` 删除 |
| 停滞换根误触发（v2 新增） | 玩家只是削到一半歇手，胡萝卜自己跑掉会被当成丢进度的 bug | 三个条件同时满足才触发（未完成 + 覆盖率 ≥0.5 + 期间仍在划且无涨幅 ≥1.2s）；只划两下就停手不会换根 |
| 形比参数需真机校准（v3 新增） | 平台段长度、`MIN_PROFILE`、圆肩凸起深度三者共同决定「像不像胡萝卜」，纸上算不出 | 三个常量彼此独立（`TAPER_START_V` / `MIN_PROFILE` / `CAP_DEPTH_RATIO`），单改一个就能复测；profile 结构由 JVM 单测锁住（端点值 + 分段单调性），调参不会破坏结构 |
| v3 的三项补救经真机证伪（v4 记录，历史风险结案） | v3 把台阶归因于「抖动 + 行高 + 档数」，于是关抖动、过渡格对半剖分、档数 4→8；真机（`/tmp/carrot-v3-peeled.png`）证明方块台阶仍在，且多出一圈半透明「磨砂膜」 | 结案方式：根因不是参数而是**几何**（边界由格块拼出）。v4 用 D12 的逐像素掩码取代格块，`FLESH_BUCKETS` 与 `CELL_JITTER_RATIO` 删除。**不要再回到「加密网格 / 加档 / 加抖动」这三个方向** |
| 部分 ROM 限制震动或全局静音 | 小米机型可能有省电策略 | `hasVibrator()` 降级 + 全程 try/catch 静默；不阻塞交互 |
| 感官项无法自动断言 | 音色、手感、外观只能人听人看 | 验收摘要显式标注「感官项手工确认」，不伪装成自动通过 |
| 不保留进度 | Activity 重建后从新根开始 | 有意为之（引入 ViewModel 会增加依赖与复杂度）；需求已明确「重置为新根同样算通过」 |
| 合成音色上限 | 代码合成不如真实录音 | 噪声 + 双滤波 + 随机幅度抖动堆出颗粒感；宁可朴素不要电子音 |
| wrapper 缺失 | 新项目可能没有 `gradle-wrapper.jar`，离线无法下载 | 用本机已装的 Gradle 8.13 执行 `gradle wrapper --gradle-version 8.13` 生成；不联网下载发行包 |

## 开放问题（实现阶段不阻塞，但需要用户后续定夺）

1. **要不要 App 内的静音 / 关震动开关**？当前决策是不做（遵循系统媒体音量与系统震动设置），因为任何开关都意味着一个按钮或菜单，与「无菜单、不读字」的核心约束直接冲突。若用户后续坚持要开关，需要重新定档（至少 M 级，并重新讨论「如何在无菜单前提下暴露开关」，例如长按角落）。
2. **折叠屏与极窄屏的柱体比例**：当前按屏幕短边比例计算，未做专项适配。若要在折叠屏上验证，需要额外定一个「内屏展开态」的尺寸策略。
