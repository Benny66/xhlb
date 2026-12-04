## Why

用户看完 2D 版实机截图后的原话是「现在的胡萝卜看起来不像，纯代码写的不好」。这句话把本项目的验收标准改写了：**「像不像真胡萝卜」是这次变更唯一的成败标准，比任何功能项都重**。功能层面 2D 版其实已经齐了（削皮、覆盖率、音效、震动、自动续根、41 条绿色单测），但它永远跨不过一道结构性天花板——`Canvas` 上的明暗是「横向渐变 + 条纹」，不是光在圆柱上滚，削痕是「格块 + alpha 档位」，皮屑是「填充多边形」。四轮真机调参（旧变更 v2→v5）已经证明：这些是**手段**的问题，调参数调不动。

3D 技术验证（spike）已完成并且结论明确：原生 OpenGL ES 3.0 + 一张 AI 表皮贴图 + Blinn-Phong 双主光，第一版就把「滚光 / 暗面转折 / 边缘光」做出来了，这是 2D 版四次重画都没做到的事。同时 spike 也**证伪了一条旧口径**：旧 design D3 要求的「中段等宽圆柱占全高 60%」在 3D 下明确读作牙膏管 / 蜡烛 / 香肠（`/tmp/spike-carrot-1.png`），而「从肩部起连续收窄」才像胡萝卜（`/tmp/spike-varcrop-1.png`）。这一条必须先纠，否则 3D 化只是把一个不像的形体换成另一个不像的形体。

用户已拍板的四条（视为需求）：① 改成真 3D 且可旋转；② 旋转方式 = 胡萝卜缓慢自转 + 削的时候跟着手的方向微微转；③ 本轮只做削皮，不加玩法层；④ 质感「真实但更诱人」。

## What Changes

- **渲染层整体替换**：删除 2D `Canvas` 绘制通路（`render/CarrotRenderer.kt`、`render/PeelStripSystem.kt`、`render/FleshMask.kt`），改为原生 GLES 3.0（`GLSurfaceView` + 自写着色器），不引入 Filament / SceneView / Unity / three.js 等任何第三方 3D 依赖，运行时依赖仍只有 `kotlin-stdlib`。
- **形体口径重定**：废弃「中段等宽占 60%」，改为「**按真实胡萝卜实测半径表拟合**：顶端半径 0.86 → 最粗点（柱身 16% 高度）→ 连续凹收窄到钝圆末端（半径 0.23），整体长径比 3.2」；新增顶端**有高度的绿褐色蒂盘**与真正的圆肩、末端钝圆、轻微弯曲与非轴对称、把表面凹凸幅度降到「能看出不平、不成木纹」。形体口径写进纯 Kotlin 的 `CarrotGeometry`，由 JVM 单测锁死 9 点半径表与单调/凹性/无平台。
- **贴图管线落地**：`assets-src/make_carrot_skin.py` 扩为「AI 素材 → `app/src/main/assets/`」的唯一可复现入口，输出 `carrot_skin.png`（裁 AI 水印 + 调色 + 接缝焊接）与 `carrot_flesh.png`（**从表皮程序化派生**，与表皮像素级对齐，不引入第二张 AI 图）。
- **削皮改成 UV 掩码**：手指位置由**射线与胡萝卜求交**还原成表面 `(u, v)`，削除量写进一张 UV 空间的掩码（掩码由 `PeelEngine` 维护，仍是纯 Kotlin `FloatArray`，覆盖率/完成判定/停滞换根全部保留可 JVM 断言）；渲染层只把掩码当 R8 纹理上传，着色器按掩码混合表皮/果肉，并在边界做**凹陷 + 一道受光边和一道暗边**。
- **交互新增**：空闲缓慢自转 + 拖动时跟着手同向微转 + 松手惯性收敛。拖动优先削皮，跟随转动是副效应。
- **皮屑 3D 化**：薄片 mesh（复用表皮贴图的一小块 UV）+ 真实光照 + 卷曲 + 重力翻滚 + 落地堆叠，取代 2D 的填充多边形色带。
- **迁移**：`CarrotView` 改为 `CarrotGlView`（`GLSurfaceView` 子类），`MainActivity` 换一行 `setContentView`；`spike/` 包在实现完成后整体删除。
- **41 条既有单测的处置写死在 design 里**：13 条原样保留、13 条保留断言只换取坐标方式、11 条改写校验点、4 条删除（每条都写清替代者），不允许为了让测试变绿而放松断言。
- 明确不做：关卡 / 计分 / 倒计时 / 菜单 / 设置 / 存档 / 网络 / 多指 / 横屏；不做「单指拖动专门用来旋转」的独立手势（旋转按用户拍板的两种方式实现）；不做叶片（真实货架胡萝卜是切掉叶子的，只留蒂盘）。

## Capabilities

### New Capabilities

- `carrot-3d-rendering`: 胡萝卜的 3D 形体口径与可判定形比、表皮/果肉贴图的可复现派生管线、真实光照与相机取景、3D 表面削皮（射线拾取 + UV 掩码 + 削开处凹陷与湿润高光）、可旋转（自转 + 跟随 + 惯性）、3D 皮屑与皮堆、换根转场与既有反馈的接线、以及 60fps 与 GL 上下文重建健壮性。

### Modified Capabilities

无 delta 级修改。旧变更 `add-carrot-peeler` 的 `carrot-peeling` 能力中「胡萝卜外观」需求里由 2D 绘制手段推出的判据（中段等宽 60%、条纹周期 ≥45px、明暗对 ≤6 对、削痕边界由屏幕空间掩码保证）已被本变更证伪或取代，但 `openspec/specs/` 当前为空（旧变更尚未归档），任何跨能力的 `MODIFIED` / `REMOVED` delta 都会让归档在「找不到同名需求」处硬中止。因此本变更**只新建能力**，并在 `carrot-3d-rendering` 的「胡萝卜 3D 形体」需求正文里显式声明「凡与旧 `胡萝卜外观` 冲突，以本规格为准」。取舍与替代方案见 `design.md` 的 D0。

## Impact

- **代码**：删除 7 个文件（`CarrotView.kt`、`render/CarrotRenderer.kt`、`render/PeelStripSystem.kt`、`render/FleshMask.kt`、`spike/CarrotMesh.kt`、`spike/CarrotSpikeRenderer.kt`、`spike/SpikeActivity.kt`）与 manifest 里的 spike 条目；新增 10 个主源码文件（`CarrotGlView`、`CarrotRenderer3D`、`GlShaders`、`GlTextures`、`PeelSheet3D`、`RenderTuning`、`CarrotMeshBuilder`、`CarrotCamera`、`CarrotPose`、`PeelMask`）；改造 `PeelEngine` / `CarrotGeometry` / `PeelTuning` / `MainActivity` / `AndroidManifest.xml` / `make_carrot_skin.py`。
- **依赖**：**不新增任何依赖**。`GLSurfaceView` 是 framework 类，GLES 3.0 由系统提供；`app/build.gradle.kts` 的 `dependencies` 不变。
- **权限与素材**：权限仍只有 `VIBRATE`；新增一个 manifest `<uses-feature>` 声明 GLES 3.0（required）。`assets/` 新增 1 张程序化派生的 `carrot_flesh.png`（约 1MB），**不新增第二张 AI 素材**，不新增音频素材。
- **既有能力的影响面**：削皮引擎的「手感参数」（`BRUSH_*`、`COVERAGE_COMPLETE`、`AUTO_ADVANCE_*`、`CELL_PEELED_THRESHOLD`）、音效（`SandSynth` / `SandAudioPlayer`）、震动（`Haptics`）、换根状态机时长（820ms）**全部原样继承**；仅「屏幕坐标 → 表面」这一段被射线拾取取代，以及覆盖率的分母改成「圆柱侧面带」。
- **验收影响**：感官项（像不像、诱不诱人）仍然只能人看，但本轮把它拆成了 12 条可判定的量化口径（形比表、暗面亮度比、皮屑长宽比与可见短边、帧间隔分位数……），并且**每一批实现都必须交真机截图**，不接受只用单测交付。
- **不受影响且不得手改**：`openspec/specs/**`、`openspec/changes/archive/**`、`openspec/changes/add-carrot-peeler/**`（旧变更的产物与勾选状态一律不动）、`openspec/config.yaml`、本变更的 `.openspec.yaml`。
