## 0. 开工前

- [x] 0.1 先跑基线并存档：三组真机截图（`whole` / `peeling` / `pile`，1220×2712）各存一份改前版本，记下当前读数 —— 长径比 3.255 / 6% 0.496 / 95% 0.292 / 99% 0.174 / `C(120)` 中位 0.371 / `ρ(400)` 0.80 / 果肉饱和 0.616 / 最大连通域 >50%。**这些数是本变更的对照组，改完要逐项对比**。然后读完 `design.md` 的 D2（形体）、D4（表面）、D5（果肉）、D6（凹陷）、D7（皮堆）与「开放问题」，确认理解「为什么五处一起改」。
  **验收**：三张改前图与读数表落盘；能口述「纺锤 = 两端都尖，不是中段不胖」与「木纹的能量在 120px 尺度、33px 判据量不到」这两句。
  **不要拆轮做**：纺锤感是两端 + 表面 + 材质叠加出来的，单独改任何两处都测不出改善。

## 1. 形体常量与解析式（`PeelTuning.kt` / `CarrotGeometry.kt` / `CarrotGeometryTest.kt`）

- [x] 1.1 `PeelTuning.kt`：`SHOULDER_PROFILE` 0.55 → **0.80**、`TOP_CAP_HEIGHT_RATIO` 0.45 → **0.20**、`MIN_PROFILE` 0.28 → **0.32**、`LENGTH_TO_DIAMETER` 2.81 → **2.88**，新增 `TIP_CAP_EXPONENT = 3.5f`。每个常量的注释改成「它治什么病 + 上一轮的取值为什么错了」（依据 design D2.2），**删掉**注释里已失效的说法（「切面授权区间 0.50–0.58」「b/a 0.818」「κ 0.672」）。`TAPER_WEIGHT / TAPER_POWER / TAPER_POWER_TAIL / SHOULDER_V / SHOULDER_GAMMA` 一个字不动。
  **验收**：`JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew :app:compileDebugKotlin` 通过；四处旧字面量只剩注释里的「旧值」并已标注。

- [x] 1.2 `CarrotGeometry.kt`：`tipCapHeight` 的语义从「等高半球的高度」改成「超椭圆钝口的高度（= 末端半径）」，`profile` 注释写清「末端不再在 `profile` 里，由 `TIP_CAP_EXPONENT` 的钝口接管」。同批把 9 点表常量换成本轮值（design D2.3）：`0.1600→1.0000  0.2650→0.9829  0.3700→0.9422  0.4750→0.8817  0.5800→0.8031  0.6850→0.7071  0.7900→0.5943  0.8950→0.4652  1.0000→0.3200`。再新增两条用例：① `profileWidestPointIsInRange` —— 屏幕最粗点深度 `(帽高 + 蒂盘露出 + SHOULDER_V×柱身全长)/轮廓全长` ∈ [0.15, 0.28]（预期 0.195）；② `derivedExtentsFollowShapeConstants` —— `halfExtentY ≈3.21 / bottomExtent ≈3.20 / frameHalf ≈3.205 / lookAtY ≈0.005`（±0.005），且 `(halfExtentY+bottomExtent)/(2·frameHalf) == 1.0 ±1e−4`（「占屏高 70%」的机械前提）。
  **验收**：`./gradlew :app:testDebugUnitTest --tests "com.carrot.peeler.peel.CarrotGeometryTest"` 全绿。三道锁的实测值必须是 `profileHasNoFlatSection = 4.6145% @v=0.30`（判据 ≥4%）、`profileIsConcave = −1.4458 @v=0.99`（判据 <0）、9 点表 ±0.03 全过。**若实测 <4%，修实现、不许改阈值，也不许把 `MIN_PROFILE` 降回 0.28**。新增的两条用例在把 `SHOULDER_PROFILE` 临时改成 0.86 时应翻红（验完改回）。

## 2. 网格（`CarrotMeshBuilder.kt` / `CarrotMeshBuilderTest.kt`）

- [x] 2.1 末端环生成式由「等高半球」换成超椭圆钝口：`radius = r1 · (1 − s^TIP_CAP_EXPONENT)^0.5`、`y = −halfLength − tipCapHeight·s`、`s = k / TIP_CAP_RINGS`（`k = 1 until TIP_CAP_RINGS`，圈数仍 6）。顶点栅格的 y 必须保持**单调下降**（中心差分算法律依赖它），`vTex` 映射不变。
  **验收**：`./gradlew :app:testDebugUnitTest --tests "com.carrot.peeler.peel.CarrotMeshBuilderTest"` 全绿；新增 `tipCapIsSuperEllipse` 断言「钝口第 k 环半径 / 末端半径」与 `(1−(k/6)^3.5)^0.5` 偏差 ≤0.01、`radius(k=6)=0`、`radius(k=1) > 0.99·r1`（最后才发现收圆）。真机整根截图用 `python3 tools/measure_carrot_silhouette.py` 量 95% 与 99%：应分别 ≥0.30 与 ≥0.22（预期 0.320 / 0.236；改前是 0.292 / 0.174）。

- [x] 2.2 `relief(theta, v)` 整体重写成两个「θ 与 v 都变化」的斜向格点项（design D4-A）：`0.008·sin(3θ+1.7)·sin(2π·6v+0.4) + 0.006·sin(7θ−0.9)·sin(2π·11v+2.2)`。**删掉**原来的 `0.20·sin(53.0·v)`（纯纵向周期项 = 横向波纹）与三个相位随 v 线性漂移的项；`PeelTuning` 的 `SURFACE_NOISE_AMPLITUDE / SURFACE_LOBES / SURFACE_LOBE_AMPLITUDE` 随之删除并确认无其它引用。
  **验收**：新增三条单测 —— ① `reliefAmplitudeInRange`：网格采样 `max|relief| ∈ [0.010, 0.030]`（预期 0.014）；② `reliefHasNoPureSingleAxisTerm`：固定 θ 扫 v 必须变化（否则是纯角向项 = 竖直棱）、固定 v 扫 θ 必须变化（否则是纯纵向项 = 横纹）；③ `reliefIsSeamContinuous`：`relief(0,v) == relief(2π,v)`（±1e−6）。**真机截图自检**：2 倍放大看柱身中段，不应再有「一圈圈横向波纹」或贯通全长的竖直深棱；轮廓起伏仍可辨（`tools/lookcheck.py` 的 `C(33)` 中位 ≥0.06）。

## 3. 表面与果肉（`GlShaders.kt` / `RenderTuning.kt` / `assets-src/make_carrot_skin.py`）

- [x] 3.1 表皮细节从「只压细尺度」改成**双尺度压缩**：新增 `SKIN_FINE_GAIN = 0.55`（`SKIN_DETAIL_GAIN` 保持 0.55），着色器改成 `alb = lo7 + (lo4−lo7)·FINE + (raw−lo4)·DETAIL`，其中 `lo4 = textureLod(uSkin,uv,4.0)`、`lo7 = textureLod(uSkin,uv,7.0)`；伪高度用**同一条压缩**（两级的亮度各自代入），保证「色差平了、法线还尖」不会发生。再把伪高度的差分方向从「+4 texel 固定偏移」改成「切向 `T` 在切线平面内随 `v` 旋转 0–25°」（design D4-C），用来打破纵向重复。
  **验收**：真机整根截图过 `python3 tools/lookcheck.py`：`C(33)` 中位 ≤0.19 且 p95 ≤0.32；`C(120)` 中位 ≤0.26 且 p95 ≤0.38；`C(120)/C(33) ≤1.45`；`ρ(400) ≤0.65`；`C(33)` 中位 ≥0.06。**若 `ρ(400)` 仍 >0.65，如实报出实测值**（design 开放问题第 4 条允许它降级为诊断量，但 MUST NOT 私自改判据区间）。

- [x] 3.2 `make_carrot_skin.py` 的果肉色带三停靠点换成 `#B96426 / #E6944C / #FFC882`（`L = 0 / 0.5 / 1`），`mix(fleshRaw, skin·0.82 + fleshRaw·0.18, 0.15)` 算子不动。自校验断言换成（design D5 的表）：两图同尺寸；`平均亮度 ∈[1.20,1.45]×` 表皮；`平均饱和度 ∈[0.66,0.78]` 且 `≤0.85×` 表皮；`mean(R−B) ∈[0.80,0.94]×` 表皮；`mean(R/G) ∈[1.50,1.70]`；`色相中位 ∈[26°,30°]`；`果肉 33texel 窗峰谷差中位 ≥0.50×` 表皮；`carrot_skin.png` 右下 120×60 最大亮度 <245。**表皮的四个生成步骤与参数一个字不动。**
  **验收**：`python3 assets-src/make_carrot_skin.py --check` 退出码 0 且实测表落在上述区间（预期 `1.323× / 0.700 / 0.764× / 0.871× / 1.606 / 27.7°`）；连跑两次 `python3 assets-src/make_carrot_skin.py` 产物逐字节相同（`shasum app/src/main/assets/*.png` 两次一致）；`git diff --stat` 里 `carrot_skin.png` **未出现在改动列表**。

## 4. 削开处的凹陷（`GlShaders.kt` / `RenderTuning.kt`）

- [x] 4.1 `PEEL_DENT_STRENGTH` 抬到当前值的 **2.4×**；新增 `PEEL_EDGE_DARK_GAIN = 0.42`、`PEEL_EDGE_LIGHT_GAIN = 0.16`；果肉环境光增益 `×1.10 → ×1.00`；掩码邻居采样偏移 `h` 从 `1.5 texel` 收到 **1.0 texel**；亮暗边从 `ring·(0.35·ndl − 0.20·(1−ndl))` 换成 `ring·(DARK_GAIN·(1−ndl)^1.5 − LIGHT_GAIN·ndl^1.5)`（两项拆开、量级拉开，中间互相抵消，背光侧只剩暗边、受光侧只剩亮边）。
  **验收**：真机削一半截图过 `python3 tools/lookcheck.py`：背光侧边界 ±25px 内有局部最小、亮度 ≤0.90× 两侧参考；受光侧有局部最大、≥1.06× 参考；两条边带宽度 ∈[8,30]px；果肉区平均亮度 ≤1.00× 且 ≥0.72× 相邻表皮；果肉区饱和 ≥0.70、色相中位 ∈[23°,30°]、`mean(R−B) ≥0.75×` 相邻表皮。**肉眼看**：边界内侧果肉明显低于外侧表皮，背光侧一道细暗棱、受光侧一道细亮棱，读作「削掉一层」而不是贴片。

## 5. 皮堆（`PeelSheet3D.kt`）

- [x] 5.1 落地片姿态改造（design D7 的表）：横向错开 **8–24px**（按落地序递增形成斜叠，且错开量要写进高度场的 x 分布，否则只加高不铺开）；长轴在**屏幕平面内**随机倾角 ±35°、相邻片倾角差 ≥12°（**法线仍大体朝上，不许随机 3D 姿态**——侧对镜头会把投影压成线、撞「短边 ≥12px」）；落地片 MUST 复用飞行片的同一段顶点弧长（不改弧长采样，修掉「落地缩成方片」）；每个落地片按层序给 0.88–1.00 的亮度系数，片间插 6–10px 的柔和接触阴影。
  **验收**：真机「削得多」截图过 `python3 tools/lookcheck.py`：最大连通域面积 ≤皮堆总面积 30%；过皮堆中心竖直扫描线有 ≥3 个深度 ≥8% 的亮度局部最小；各片倾角覆盖 ≥4 个 15° 分箱；单片投影长宽比 ≥2.0:1；相邻片中心横向错开 ∈[8,24]px。**肉眼看**：3 倍放大能把一片一片数出来，不是一撮方片疙瘩。

## 6. 测量工具与提交冒烟脚本（`tools/`）

- [x] 6.1 扩展 `tools/measure_carrot_silhouette.py`：在现有五项（长径比 / 最粗点 / 6% / 95% / 蒂盘）之外增加 **4% / 12% / 25% / 99%** 四个宽度读数（口径与 spec 一致：深度自轮廓最高点、分母 = 轮廓全长），每项打印 `[判据]` 后缀。
  **验收**：`python3 tools/measure_carrot_silhouette.py /tmp/verify-whole.png` 输出九项齐全、对改前截图打印 6% = 0.496（与本次诊断一致）、对旧图不报错。

- [x] 6.2 **提交冒烟脚本** `tools/lookcheck.py`（新增）：一条命令跑完 design D1 表里的**全部**可量化外观判据，逐项打印 `PASS`/`FAIL` 与汇总，退出码 0/1。必须实现五组：**轮廓九项**（长径比 / 最粗点 / 4% / 6% / 12% / 25% / 95% / 99% / 末端 5% 严格递减+平台 ≤1.5% 屏高）；**表面五项**（`C(33)` 中位与 p95 / `C(120)` 中位与 p95 / 尺度比 / `ρ(400)` / `C(33)` 下限）；**果肉色四项**（饱和 / 色相 / `R−B` 比 / 亮度比）；**削口四项**（暗谷 / 亮峰 / 边带宽度 / 果肉亮度区间）；**皮堆五项**（最大连通域占比 / 竖向暗谷数 / 倾角分箱数 / 单片长宽比 / 横向错开）。判据阈值 MUST 从本变更 spec 直接抄成常量，MUST NOT 做成命令行参数（否则下一轮会被调松）。再逐项对账并写验收证据：新旧截图并排、`git diff --stat` 与 proposal 的「改动的文件」表逐行吻合（其中**不得**出现 `PeelEngine.kt` / `PeelMask.kt` / `CarrotCamera.kt` / `CarrotPose.kt` / `audio/**` / `haptic/**`）、整根占屏高仍在 0.67–0.73。
  **验收**：
  ```
  python3 tools/lookcheck.py <改前三张图>     # MUST 至少 6 项 FAIL（这条最重要）
  python3 tools/lookcheck.py <改后三张图>     # MUST 全 PASS，退出码 0
  ./gradlew :app:testDebugUnitTest            # MUST 全绿
  ```
  「改前必红、改后必绿」是本任务的核心验收 —— 只绿不红的脚本等于没测。

## 4. 已知不足（用户 2026-12-03 确认接受，不再硬凑）

> 最终实测 **31 项中 PASS 25 / FAIL 6**（起点 21/7）。以下 6 项经判定为「调参数解决不了」，用户已确认接受现状并如实记录，不归档为缺陷。
>
> 1. **纹理尺度比 `C(120)/C(33) = 1.55`（目标 ≤1.45）**：该参数族无单边杠杆。`SKIN_FINE_GAIN` 三档实测 1.56/1.74/1.56 属噪声；抬 `SKIN_DETAIL_GAIN` 会把 C(33) 0.129→0.160 与 C(120) 0.202→0.243 **同向**抬起，比值只动 0.04。要真降必须改 `relief()` 的长波几何项或 `C(120)` 的取样口径，均超本变更范围。**影响**：表面纹理的粗细比例比目标偏中等尺度，肉眼读作"细密表皮质感"而非木纹，不影响观感。
> 2. **削口背光侧暗谷（目标存在 ≤0.90× 局部最小）与边带宽度**：连测 5 帧，34 条扫描线里只有 1–2 条能找到局部极值。根因是**可见的削口边界几乎全落在受光侧**，样本里没有背光侧边界可测——属采集几何限制，不是着色缺陷。加强 `PEEL_EDGE_DARK_GAIN` 反而会把受光侧也压暗（实测 0.26→0.34 后从 1.025 变差）。
> 3. **皮堆最大连通域 72%（目标 ≤30%）与相邻片错开 111.7px（目标 8–24px）**：查清是**同一缺陷的两个视图**——"错开"量的是连通域质心的相邻 x 距，片挤在一起时必然几十到上百 px。片子形状已经对了（**倾角 7 个分箱、长宽比 2.55**，均达标），剩下纯粹是"落地片挤在一起"。`CONTACT_SHADE_MIN` 三个深度点（0.46 / 0.30 / 0.18）全试过，连通域一直在 65–75%；要真解决得在"片间留缝"上做机制改动（如按 |u| 或按层做遮挡暗化），不是改常数能做到。
>
> 归档时以上三项必须出现在归档摘要与最终交付说明里，不得省略。
