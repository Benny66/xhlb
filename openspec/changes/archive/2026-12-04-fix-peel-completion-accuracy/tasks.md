本文件是**回溯记录**：全部任务在归档时已实现并验证，因此一律 `- [x]`。每条都写明「文件 → 旧值 → 新值 → 为什么 → 怎么验」，因为这份任务的唯一用途是以后回查取舍。

分组按**文件**：同一文件的相关改动在同一组内按依赖排序，一组可视为一次实现批次（每组 ≤12 条）。

## 1. 口径与完成判定（主文件 `peel/PeelTuning.kt`）

- [x] 1.1 `peel/PeelTuning.kt`：`CELL_PEELED_THRESHOLD` **0.35 → 0.50**。为什么 0.50：它等于 `render/RenderTuning.PEEL_EDGE_HI`，即 `smoothstep(0.34, 0.50, mask)` 的上界——掩码到这里「画面上读作完全削开」。旧的 0.35 处 smoothstep 只输出 `0.02`，等于「统计上算削了、视觉上几乎没变」，同一动作覆盖率虚高约 8pt。**MUST NOT** 再压到 `PEEL_EDGE_LO = 0.34` 以下（那是「纯皮也算削了」）。**验证**：`grep -n 'CELL_PEELED_THRESHOLD = 0.50f' peel/PeelTuning.kt` 与 `grep -n 'PEEL_EDGE_HI = 0.50f' render/RenderTuning.kt` 双双命中 + `PeelMaskTest` 既有的阈值/计数用例全绿。**注意**：没有自动化断言守住「两常量相等」（`app/src/test` 下无任何用例引用 `RenderTuning`），这是本任务的已知缺口，见 design 开放问题 2。

- [x] 1.2 `peel/PeelTuning.kt`：`COVERAGE_COMPLETE` **0.96 → 1.0**，并在 KDoc 里写清可达性证据与「已知代价」（单一方向会卡 99.6–99.8 属正确行为；若判定过苛，杠杆是 `BRUSH_FALLOFF_EXPONENT`，**不许**把本常量调回 0.96）。为什么：0.96 的语义是「还剩约 4% 侧面带没削」= 7,373 个 texel ≈ 一条一眼可见的橙皮带；用户口径是「必须削到 100%」。**验证**：`PeelEngineTest` 既有完成判定用例的阈值引用改为 `PeelTuning.COVERAGE_COMPLETE`（不写死 0.96），全绿；`grep 'COVERAGE_COMPLETE = 1.0f'` 命中。

- [x] 1.3 `peel/PeelEngine.kt`：`updateCompletion()` 只保留覆盖率一条通道（`coverage >= COVERAGE_COMPLETE` → `latchFinished(COVERAGE_COMPLETE)`），删除扇区判定的第二条腿与它的 latch 路径；`PeelTuning.SECTOR_MIN_COVERAGE` **保留 0.90、语义降级**为纯 HUD 归一化兜底（完成判定不再读它）。为什么降级而不删：删掉会让 `PeelMask.worstSectorCoverage()` 与 HUD 的封顶逻辑失去锚点，历史 design 里的名字也对不上。为什么删第二条腿：在 1.0 阈值下「有一面没削到」本身就等价于「覆盖不到 100%」，第二条腿是重复条件，还多一条会误 latch 的路径（历史上双通道出过「停手也换根」的暗通道）。**验证**：`PeelEngineTest` 全绿；`grep -rn 'worstSectorCoverage\|SECTOR_MIN_COVERAGE' app/src/main` 只命中 `PeelTuning.kt` 与 `ui/PeelHud.kt`，`peel/PeelEngine.kt` 零命中。

- [x] 1.4 `ui/PeelHud.kt`：`progressPercent` 保持「按面积走、未削全时封顶 99」：`byArea = coverage / COVERAGE_COMPLETE`，`byArea >= 1 && bySector >= 1` 才返回 `100`，否则 `round(byArea·100).coerceIn(0, 99)`。为什么：100 必须与自动换根同帧成立，不许出现「显示 100% 但不换根」或「换根了但显示 99%」。**验证**：`PeelHudProgressTest` 断言 `coverage = 0.999` → `99`、`coverage = 1.0` 且扇区满 → `100`。

## 2. 可达性量化（`app/src/test/kotlin/com/carrot/peeler/peel/PeelReachabilityTest.kt`，新增）

- [x] 2.1 新增 `PeelReachabilityTest.realisticSweepSaturation`：每遍在正面横向铺 5 条纵向划动（上→下）、每遍自转 `360/24 = 15°`，走 24 遍；硬度 `NoduleField.hardnessOverrideForTest = 1f`（最坏情况，`peelGain = 0.70`）。**实测曲线**：N1/N2/N3/N5/N8 逐步上升，N12 = 80.63%、N16 = 96.36%、N17 = 99.08%、**N18 = 100.00%**。为什么必须有这一条：`COVERAGE_COMPLETE = 1.0` 只有在「正常划法能让每一个侧面带 texel 都累加到 0.50」时才成立，否则是死局——这是实测问题、不是推理问题。**验证**：用例断言 24 遍后 `coverage >= PeelTuning.COVERAGE_COMPLETE`；走真实链路 `camera.pick → PeelEngine.applyStroke → PeelMask.stamp`（任何「直接在 uv 上盖章」的捷径都会绕开被验证的接线）。

- [x] 2.2 新增 `PeelReachabilityTest.horizontalSweepSaturation`：真机同款横划协议——每遍 6 行横向来回（每行 `applyStroke` 两次）、每遍自转 15°。**实测**：N16 = 99.81%（184,320 里差 342 个，那 342 个就是轮廓列）、**N17 = 100.00%**。为什么单独留一条：横划与竖划的 u 采样密度差别很大，轮廓附近 `x = R·sinθ` 会把横向 16.5px 折算成很大的 `Δu`，所以「每笔横划一次盖满正面」在轮廓附近不成立。**验证**：断言 24 遍后 `coverage >= COVERAGE_COMPLETE`。**口径说明**：用例打印的「合计刀数」按「6 行 × 遍数」算（17 遍 = 102），而实际 `applyStroke` 次数是它的两倍（每行来回两次 = 204）；这里以**遍数**为准，刀数只作参考。

- [x] 2.3 新增 `PeelReachabilityTest.denseLatticeSaturation`：理想上界协议——绕圈每 6° 一列 × 每 0.02v 一行落单点笔刷，跑 3 遍。**实测**：**第 1 遍就 100%** → 不存在几何上够不到的 texel。为什么这条最关键：它把「到不了 100%」的原因限定为「玩家手法不够彻底」而不是「结构性死区」；若这条红了，才需要动笔刷或几何。**验证**：断言 3 遍后 `coverage >= COVERAGE_COMPLETE`，并打印遍数曲线。

## 3. 端头断面（`render/GlShaders.kt`）

- [x] 3.1 `render/GlShaders.kt` 的 `CARROT_FRAGMENT`：在 `f = smoothstep(uPeelEdgeLo, uPeelEdgeHi, mCenter)` 之后新增 `capZone` 兜底——`float capZone = 1.0 - smoothstep(0.030, 0.052, min(vUv.y, 1.0 - vUv.y)); f = max(f, capZone * (1.0 - isStem));`。为什么：两端圆头（`CAP_UV_SPAN = 0.03` 内）笔刷够不到极点、覆盖率也不统计（侧面带外），不改就是「顶端一圈橘皮 = 还有皮」；真胡萝卜削缨后断面本就是浅色果肉。为什么用 `max` 而不是加：`f` 必须仍由掩码单调决定，端头只是「补一个下限」。**验证**：真机截图确认整根无橘皮色块（100% 时同帧截图）；`(1.0 - isStem)` 保证蒂盘不被染色；侧面带内（`vUv.y ∈ [0.052, 0.948]`）`capZone = 0`，混合范围不变。**已知偏离**：`0.030 / 0.052` 是着色器字面量，与 `CarrotGeometry.CAP_UV_SPAN` 重复（design 开放问题 7）。

## 4. 遮罩上传（`render/GlTextures.kt` + `peel/PeelMask.kt` + `render/CarrotRenderer3D.kt`）

- [x] 4.1 `peel/PeelMask.kt`：抽出 `fun markAllDirty()`（把脏矩形设成整张 `0..MASK_U-1 / 0..MASK_V-1`），`clear()` 复用它（原先 `clear()` 内联设四边）。为什么：两个调用点语义相同——「CPU 上的掩码是对的，GPU 上那份必须被整体覆盖一次」，抽出来才可能有两处一致的口径。**验证**：`PeelMaskTest.clearMarksWholeMaskDirty` 全绿（清空后 `dirtyRect()` 覆盖整张）；`clear()` 后紧接着 `consumeDirtyRect()` 得到全图矩形。

- [x] 4.2 `render/GlTextures.kt`：`uploadMaskDirty` 从**逐行** `glTexSubImage2D`（跨 u 接缝时脏矩形接近整行宽，一帧可达 360 次）改为先把脏区打包成 `w × h` 的连续字节块（复用 `blockBuffer`），再**一次**上传；`glPixelStorei(GL_UNPACK_ALIGNMENT, 1)`（`w` 常不是 4 的倍数，57 就不是）。为什么不能把 `value` 的连续内存直接丢给 GL：脏区宽 `w` 与掩码行宽 `512` 不是一个量，GL 会按行宽读、相邻行数据串进来 → 削痕错位。同一次改动里删掉「消费了脏区却静默 return」的分支——`consumeDirtyRect()` 取走即清空，旧实现 `width <= 0` 时直接 `return 0`，那块 texel 就永远不同步；现在反向矩形一律 `Log.w(...)` + `mask.markAllDirty()`，下一帧整张重传。**验证**：`maxMaskUploadBytes` / `lastMaskUploadRect` 两个观测字段在真机日志里给出「典型矩形」大小；跨接缝拖动时帧内只产生 1 次上传，`mask upload ...B` 的字节数等于 `w × h`；注入反向矩形时日志出现「mask dirty rect 反向 … 改为下一帧整张重传」，随后一帧出现 `mask full upload`。

- [x] 4.3 `render/CarrotRenderer3D.kt`：`onSurfaceCreated` 里 `createMaskTexture(...)` 之后立刻 `engine.mask.markAllDirty()`。为什么：EGL 上下文重建后新纹理是全 0 而 CPU 侧掩码数据还在，只传增量的话「重建之前削掉的那片」永远不会再被传一次——屏幕上就是「HUD 60%、画面全橘皮」，与用户报的「读数与画面不符」同类。**验证**：真机削到 60% → 切后台 → 回前台，画面削痕与 HUD 一致，不回到全橘皮；日志出现一次 `mask full upload`（`196608B` 量级，不再按拖动预算告警）。

## 5. 皮屑（`render/CarrotRenderer3D.kt` + `render/PeelSheet3D.kt`）

- [x] 5.1 `render/CarrotRenderer3D.kt`：`submitStroke` 内新增按削除面积决定皮的尺寸与片数——`areaScale = (gained / SHEET_AREA_FULL_TEXELS).coerceIn(SHEET_AREA_SCALE_MIN, SHEET_AREA_SCALE_MAX)`（`600 / 0.55 / 1.9`）、`piecesByArea`（`gained < 420` → 1、`< 1100` → 2、否则 3）、`pieceCount = maxOf(plan.pieces, piecesByArea)`、面积多片时每片 `× SHEET_PER_PIECE_SHRINK = 0.75`（断皮路径仍走 `plan.arcScale`，不受 0.75 影响）。为什么用 `gained` 而不是手指划过的距离：`gained` 是真实削掉了多少，划过距离包含「在已削区蹭」的部分——后者不该掉皮，且 `gained = 0` 时天然满足「按住不动不掉皮」。**验证**：真机轻擦掉 3–4 片小皮、猛划掉一串 + 地上一堆；`gained` 与 `pieceCount` 写进 `PEEL` 日志后可由脚本核对分档（<420 → 1、420–1099 → 2、≥1100 → 3）。

- [x] 5.2 `render/PeelSheet3D.kt`：`spawn` 纵向初速 `+120..+320 px/s`（向上）→ **`−40..−180 px/s`**（`sheet.vy = (-40f - nextFloat() * 140f) / pxPerUnit`）。为什么：旧值让每片皮先贴表面向上飘 0.1–0.2 秒，按住连续拖动时每秒生成十几片，视觉上就是「一层皮挂在胡萝卜上，抬手才掉」；真实削皮是皮被刀推离表面直接下落。**验证**：按住连续拖动 2 秒，生成后的下一帧皮就开始向下（真机录屏/连拍确认无「挂着」的中间态）；`grep 'vy = (-40f' ` 命中；横向初速 `−60..60 px/s` 一字未动（落点集中度不变）。

- [x] 5.3 `render/PeelSheet3D.kt`：`WIDTH_RATIO_MIN/MAX` **0.044 / 0.054 → 0.055 / 0.068**（屏上约 26–32px → 32–41px）。为什么：26–32px 配 97–144px 弦长，真机 3 倍放大下读作「碎屑」。加宽后长宽比仍 2.4–4.5:1（判据 ≥2:1），投影短边 `宽 × sin(28°–38°)` ≈ 15–25px（判据 ≥12px）。**为什么不能只加宽不加长**：宽了不长会读作「橙皮丁」（像素比 ≈1.6:1）——所以宽度与弧长（`0.20–0.30` 倍直径）是绑定看的一对。**验证**：真机截图皮屑读作「条」而不是「点」；`tools/lookcheck.py` 的「单片投影长宽比 ≥2.0」「短边 ≥12px」两项待复验（见 design 开放问题 5）。

## 6. 果肉与削口观感（`render/RenderTuning.kt` + `assets-src/make_carrot_skin.py`）

- [x] 6.1 `assets-src/make_carrot_skin.py`：果肉色带 `RAMP` 改为 `(0.0, #C2701F) / (0.5, #F5B058) / (1.0, #FFE8C8)`（浅黄白果肉）；自校验门限 `MIN_LUMA_GAIN / MAX_LUMA_GAIN` **1.20 / 1.45 → 1.30 / 2.00**。为什么放到 2.00：旧上限是按「果肉 ≈ 橙色表皮」估的，而实测果肉对表皮亮度比是 `1.479×`——旧门限把正确亮度判成超标，于是每次「数值达标」的产物看着都发褐。**MUST NOT** 就地放宽门限之外的其它阈值来凑（`MIN/MAX_FLESH_SAT`、`MIN/MAX_FLESH_RG`、`MIN/MAX_FLESH_RB_RATIO` 均未动）。**验证**：`python3 assets-src/make_carrot_skin.py --check` 全 PASS，含「果肉平均亮度 ∈ [1.30, 2.00]× 表皮：`0.6829 / 0.4617 = 1.479×`」与「盘上产物与本次结果逐字节一致」两项（归档时重跑复现成功）。

- [x] 6.2 `render/RenderTuning.kt`：`FLESH_LIT_SCALE` **0.47 → (0.98, 0.98, 0.97)**（接近中性）。为什么：旧值是**为迁就上面那个错误门限而加的压暗补丁**——它一边压亮度一边靠「压绿蓝留红」调色，结果果肉 `R/G` 被顶到分类边界、果肉掩码被切碎、果肉发褐。门限改对之后，色相全部交给贴图，这里只做亮度标定（镜面项不缩，削开面仍是湿的）。**因果关系 MUST NOT 颠倒**：先错的是门限。**验证**：真机截图整根纯果肉无色块（100% 时）；`tools/lookcheck.py` 的果肉色 4 项待复验（同开放问题 5）。

- [x] 6.3 `render/RenderTuning.kt`：`PEEL_EDGE_DARK_GAIN` **0.26 → 0.16**。为什么：暗边是 `−DARK·(1−ndl)^1.5`，按 `uKeyColor` 从整条光谱里减光，减多了色相往红塌、近看像用红笔勾了一圈；0.16 时暗边读数落在 0.55–0.70× 参考亮度（目标是「阴影」而不是「描边」），凹陷感由法线扰动与亮边承担。**验证**：真机削口暗边读作柔和阴影而非描边；`lookcheck.py` 的削口暗/亮边两项待复验。

## 7. 顶盖几何（`peel/CarrotMeshBuilder.kt` + `app/src/test/.../CarrotMeshBuilderTest.kt`）

- [x] 7.1 `peel/CarrotMeshBuilder.kt`：新增 `TOP_FLAT_RATIO = 0.45`，顶环半径 `r0 · cos(a)` → `r0 · (TOP_FLAT_RATIO + (1 − TOP_FLAT_RATIO) · cos(a))`；顶端极点 y 从 `top + topCapHeight`（球冠最高点）改为**与首环同高** `top + capH · sin(75°)`（`TOP_CAP_RINGS = 6` 时首环 `a = 75°`）；顶端扇形**绕序保持 `(apex, j+1, j)` 一个字不动**，并在代码里写清「翻绕序只会让法线与绕序相反、光照发暗」。根因：旧式是**球冠**（极点半径恒为 0），帽高 `0.45` 时代球冠饱满且蒂盘盖住顶点，看不出问题；帽高砍到 `0.20` 后球冠变扁、顶点裸露，就显形成尖顶/漏斗。0.45 对应「真胡萝卜削缨后切口直径约主体的 40%–50%」。为什么三件事必须一条任务：只改半径 → 极点仍高出首环 0.034·capH，顶面是浅锥；只降极点 → 半径仍从 0 张开，嘴巴还是尖的；而「翻绕序」是最想动却最不能动的一件——翻了之后背面剔除把可见面剔掉，表现是「顶面发暗/缺一块」，极易被误读成「形状更坏了」。**验证**：`CarrotMeshBuilderTest.topCapIsRoundAndStemSitsAboveIt` 断言帽环平均半径等于新式（含 `TOP_FLAT_RATIO`）且 `py(apexTop) == top + capH · sin(75°)`（误差 ≤1e-4）；`triangleWindingAgreesWithVertexNormals` 断言每个三角形的绕序与顶点法线 `dot > 0`；两条全绿。

## 8. 验收工装（`tools/measure_carrot_silhouette.py`）

- [x] 8.1 `tools/measure_carrot_silhouette.py`：`rows_of` 的轮廓判据从「与背景插值色的差（阈值 25）」改为**橙色系判据** `r > 110 && r − b > 45 && r >= g`。为什么：旧判据把右上角 HUD 文字与底部投影阴影算进前景，长径比 `3.178` 读成 `2.694`、顶端 4% 宽度 `0.792` 读成 `0.000`、蒂盘 0 像素；这套错读数曾导致「形状坏了」的误判与一轮白改。橙色系判据同时覆盖表皮与浅褐果肉，对灰白 HUD、灰阶阴影天然不成立。**MUST NOT** 用「调大 `BG_THRESHOLD`」代替：背景是水平渐变、阴影是垂直软阴影，这个度量无法区分「暗侧果皮」与「浅阴影」（历史上把 90% 高度处宽度低估成 0.204，真值 0.368）。**验证**：`python3 tools/measure_carrot_silhouette.py <真机截图>` 输出长径比 3.178、顶端 4% 宽度 0.792、蒂盘像素数非 0。

## 9. 应用外壳（`app/src/main/AndroidManifest.xml` + `app/src/main/res/mipmap-*`）

- [x] 9.1 `AndroidManifest.xml` 补 `android:icon="@mipmap/ic_launcher"`（此前从未配过，装机后一直是系统默认的安卓机器人图标），五档 mipmap（mdpi/hdpi/xhdpi/xxhdpi/xxxhdpi）由 `assets-src/logo/` 主图生成；`android:label` 改「削胡萝卜」。**验证**：真机安装 `dist/削胡萝卜-v1.0.apk` 后，桌面图标是胡萝卜 logo、应用名是「削胡萝卜」；`ls app/src/main/res/mipmap-*/ic_launcher.png` 五档齐全。

## 10. 收口（构建 / 单测 / 真机协议）

- [x] 10.1 跑 `./gradlew assembleDebug` 与 `./gradlew testDebugUnitTest`（`JAVA_HOME` 指向 Android Studio 的 jbr，`ANDROID_HOME` 指向本机 sdk）。**实测**：构建通过；单测 **134 条 / 0 失败 / 0 错误**（`app/build/test-results/testDebugUnitTest/` 16 个 class 逐文件累加 134），其中新增 `PeelReachabilityTest` 3 条。**验证**：退出码 0；`app/build/reports/tests/testDebugUnitTest/index.html` 用例数与上述一致。

- [x] 10.2 真机按 `tools/peel-100pct-device.sh` 的协议复跑从 0% 到精确 100%：每 10 刀 = 6 刀全程竖划（x = 400..800）+ 4 刀斜划，走满 8 轮（约 80 刀到 99.9x%）之后再补横划把最后几百个 texel 盖掉。**实测**：`advance=auto` 与 `maskhist [0.50,1]=184320`（184,320 个侧面带 texel 全部 ≥0.50）同帧出现，HUD 显示 `削皮 100%`，截图整根纯果肉无色块。**为什么不是单纯竖划**：单一方向 + 固定 x 会卡在 0.996–0.998 永不到 100%（design 里记为 100% 的物理成本，不是缺陷）。**验证**：脚本打印 `REACHED_100 刀=<n> shot=<path>`；`adb logcat -d -s PEEL | grep -E 'advance=auto|maskhist'` 两行齐全。**口径说明**：刀数在不同记录里有 110–146 与 110–154 两档，本任务不合并成一个假精确值（见 design「验收证据」第 4 条）。

- [x] 10.3 打分发件 `dist/削胡萝卜-v1.0.apk` 并保留 `dist/README.md`。**验证**：`ls -l dist/削胡萝卜-v1.0.apk` 存在且可安装（10.2 的真机验证用的就是这一版）。

## 11. 主规格收敛（归档前，`openspec/changes/.../specs/` 下三份 delta，共 7 条需求块）

- [x] 11.1 三份 `## MODIFIED Requirements` delta，一次收敛全部「阈值 / 结束通道 / 片数 / 果肉亮度」冲突（一个批次、一条验证）：①`carrot-peeling/spec.md`「覆盖率与完成判定」——完成阈值 `0.92 → 1.00`、覆盖率改 texel 掩码口径（分母 184,320 = 360 行 × 512 列，分子 = 采样值 ≥ `CELL_PEELED_THRESHOLD` 的 texel 数）、「已削」阈值 MUST 等于 `PEEL_EDGE_HI = 0.50` 且 MUST NOT 低于 `PEEL_EDGE_LO = 0.34`、明文废止 `RING_COUNT × SEGMENT_COUNT` 网格口径（并说明顶盖平顶只影响几何三角面、不影响覆盖率）、端头（`CAP_UV_SPAN` 内）按果肉渲染但不计入覆盖率、删除停滞换根通道与扇区第二把 latch、写入 1.0 可达性与「单一方向卡 99.6–99.8 属正确行为」；②同文件「无限下一根（自动续根）」——删掉停滞换根这条结束通道（只剩覆盖率 1.0 与按钮），重置对象从「网格进度」改为「掩码进度 + 皮堆」；③`carrot-3d-rendering/spec.md`「3D 表面削皮映射与覆盖率口径」——「完成阈值 0.92 与停滞换根的三个条件原样继承」→「覆盖率 = 1.0，唯一自动通道」，场景 `≥0.92` → `1.0` 并写明需划够遍数；④同文件「换根转场与既有反馈的接线」——「两条结束通道」→ 覆盖率 1.0 + 按钮，场景「停手换根同样节奏」→「停手不换根」；⑤同文件「3D 皮屑与皮堆」——「MUST 一次生成 1 片」→ 按 `gained` 生成 1–3 片（<420 → 1、420–1099 → 2、≥1100 → 3，断皮取较大者，面积多片每片弧长 ×0.75），并校正同块弧长 `0.15–0.24 → 0.20–0.30`（代码现值、已真机验收），新增场景「削得面积大就掉更多片」；⑥同文件「削开处的视觉」——「果肉必须比相邻表皮暗（≤1.00×，下限 0.72×）」→ 渲染后 `∈ [1.03, 1.45]×`，写清「为什么可以比表皮亮」（真实果肉乳白偏橙、贴图层实测 1.479×；旧上限一路 1.00→1.25→1.45 放宽都是同一病因，压暗补丁 `FLESH_LIT_SCALE = 0.47` 才是发褐的直接原因），未复验的色相三项显式标「本轮未复验」；⑦`carrot-advance-trigger/spec.md`「进度必须真的能到 100%」——「实测只能到约 0.90，而阈值是 0.92」→「实测可达 1.00（竖划第 18 遍 / 横划第 17 遍 / 稠密第 1 遍；真机约 110–150 刀）」，显示口径补全为 `if (byArea >= 1 && bySector >= 1) 100 else min(99, round(byArea × 100))`（阈值 1.0 时 `round` 在 0.995 就算出 100，不封顶 99 会出现「显示 100% 但不换根」）。**验证**：`wbspec validate fix-peel-completion-accuracy` 通过；7 条需求名与主规格逐字相同；在 `/tmp` 副本上 `wbspec archive` 试跑，输出 `carrot-peeling +0 ~2`、`carrot-3d-rendering +0 ~4`、`carrot-advance-trigger +0 ~1`、`peel-completion +11`，合并后各能力需求条数与顺序不变。

## 计数

任务 **24** 条，全部 `- [x]`（11 组，组内 ≤4 条）。

场景：新能力 `peel-completion` **29** 条（真新增）+ 7 条 MODIFIED 块里的 **29** 条重述（`carrot-peeling` 6+3、`carrot-3d-rendering` 5+4+5+3、`carrot-advance-trigger` 3）。重述部分与原文逐块对应，**净新增只有 1 条**（「削得面积大就掉更多片」），其余是把被替换的行为改写到位（如「停手换根」→「停手不换根」）。若按字面把重述也计入 M 档 ~40 的判据则总数 58，超限的是**文档字数**而不是**范围**——选择不删既有场景，因为删场景等于静默删需求条款。
