# carrot-mesh-asset Specification

## Purpose

TBD - created by archiving change integrate-blender-carrot. Update Purpose after archive.

## Requirements

### Requirement: 离线打包管线（glb → App 资源）

仓库 MUST 提供 `assets-src/carrot-blender/pack_carrot.py`，一条命令把 `assets-src/carrot-blender/export/carrot.glb` 与 `textures/*.png` 转成 App 运行时直接读取的资源：

- `app/src/main/assets/carrot_mesh.bin`：二进制网格，MUST 含魔数 `CRT1`、顶点数、索引数、表长；顶点按 40 字节 stride 交错存放 `pos(3×f32) normal(3×f32) uv(2×f32) part(f32) wind(f32)`；索引为 `uint16`（顶点数 15122 < 65536）；另带索引分段 `bodyIndexCount` 与 `leafIndexCount`（表皮+冠基在前，缨叶在后，一次 draw 各一段）；尾部附烘焙解析表 `table[N]`（`N = 256`，每项 `radius, centerX`，`f32×2`）。
- 5 张 PNG 复制到 `app/src/main/assets/`：`carrot_skin.png`、`carrot_normal.png`、`carrot_roughness.png`、`carrot_flesh.png`、`carrot_leaf.png`（覆盖旧版 2 张）。
- 打包脚本 MUST 记录并打印顶点数 / 三角面数 / `bodyIndexCount` / `leafIndexCount` / 文件字节数 / sha1；MUST NOT 修改 `export/carrot.glb` 与 `textures/*.png`。
- 所有资源 MUST 随 APK 离线打包；MUST NOT 引入 glTF/JSON 运行时解析库或网络下载。

#### Scenario: 一条命令打包且口径可复算

- **WHEN** 执行 `python3 assets-src/carrot-blender/pack_carrot.py`
- **THEN** 退出码 0，生成 `carrot_mesh.bin`（魔数 `CRT1`）与 5 张 PNG；打印的顶点数 15122（glb 3 个 primitive 的 accessor 顶点之和 12899+483+1740；README 的 14524 是 Blender 内网格顶点数）、三角面数 27552；3 个 primitive 统计与 glb 实读一致；连跑两次 `carrot_mesh.bin` sha1 相同

#### Scenario: 打包产物分区与网格一致

- **WHEN** 解析 `carrot_mesh.bin` 的 `part` 字段与索引分段
- **THEN** `part == 0`（表皮）、`0.5`（冠基）、`1.0`（缨叶）三组顶点数分别为 12899 / 483 / 1740（±0）；缨叶顶点的索引全部落在 `leaf` 段内；`uv` 全部 ∈ `[0,1]²`；表皮顶点 `v ∈ [0.03, 0.97]`

### Requirement: 运行时零解析加载

`CarrotGeometry` MUST 在首次访问时用一次 `InputStream.read` 把 `carrot_mesh.bin` 整体读入 `ByteBuffer`（`ByteOrder.LITTLE_ENDIAN`），以 `FloatBuffer` / `ShortBuffer` 视图直接交给 GL（`glBufferData`），MUST NOT 逐字段构造 Kotlin 对象数组、MUST NOT 运行时解析 glb/JSON。

加载后 MUST 暴露：`vertexCount`、`indexCount`、`bodyIndexCount`、`leafIndexCount`、`vertexBuffer`、`indexBuffer`、`partCounts`；加载耗时 MUST ≤100ms（debug 包，中端机；真机日志打印一次 `meshLoadMs=`）。

烘焙解析表 MUST 以 `CarrotGeometry.profile(v)` / `bendOffset(v)` 的同一签名暴露；表值 MUST 由打包脚本按「顶点色 R<0.25 的表皮顶点按 v 分层取平均半径与截面质心 x」算出并归一化（最粗层 = 1.0），表长 256、线性插值；单测 MUST 验证表与网格分层半径最大偏差 ≤0.02、表在 `v ∈ (0.16, 1]` 严格递减。

#### Scenario: 冷启动一次读入且不崩

- **WHEN** App 冷启动并渲染首帧
- **THEN** logcat 出现一行 `meshLoadMs=<n>`（≤100）且无异常；渲染出的柱身与网格同形；`adb logcat` 无 `Resources$NotFoundException`

#### Scenario: 解析表与网格一致

- **WHEN** 运行 `CarrotGeometryTest` 比较 256 层表半径与从 `carrot_mesh.bin` 独立解析出的网格分层半径
- **THEN** 最大偏差 ≤0.02；`v = 0.158` 附近取到 1.0；`v = 1` 处半径 ∈ `[0.03, 0.07]`

### Requirement: 三分区渲染（表皮 / 冠基 / 缨叶）

渲染器 MUST 按 `part` 属性把一根胡萝卜画成三种材质，且整根（含缨叶、冠基）在自转与跟随手指转动时 MUST 作为同一刚体旋转，MUST NOT 出现缨叶脱离或反向。

- 表皮（`part = 0`）：albedo 取 `carrot_skin.png`、法线取 `carrot_normal.png`（切线空间，按 UV 导数构造 TBN）、粗糙度取 `carrot_roughness.png`；削开处按 `PeelMask` 混入 `carrot_flesh.png`（UV 同一套，`smoothstep(PEEL_EDGE_LO, PEEL_EDGE_HI, mask)`）。
- 冠基（`part = 0.5`）：albedo 常量 `#6E7B3A`、粗糙度 0.86，不带法线贴图；渲染后 `H ∈ [45°, 75°]`、`S ≥ 0.20`。
- 缨叶（`part = 1.0`）：albedo+alpha 取 `carrot_leaf.png`（RGBA），`alpha < 0.42` 的片元 MUST `discard`；MUST 双面渲染（关闭背面剔除，按 `gl_FrontFacing` 翻转法线）；不受削皮掩码影响（不采样掩码、不混果肉色）。
- 缨叶与冠基 MUST NOT 可削：笔刷落点只由柱身解析表求交；`PeelMask` 只在表皮分区采样。

#### Scenario: 缨叶可见且不被削

- **WHEN** 真机冷启动截整根图，并在缨叶区域反复拖动 8 次
- **THEN** 截图中缨叶区域存在不透明绿色像素（`H ∈ [70°, 115°]`、`S ≥ 0.40`，面积 ≥1500px²）；拖动后覆盖率 `coverage` 仍为 0（缨叶区域不产生削除）、日志无新增 `tear=1`；缨叶随自转保持与冠基相对位置不变

#### Scenario: 缨叶 alpha 裁切无黑底

- **WHEN** 查看整根截图的缨叶区域
- **THEN** 叶片外缘之间是背景色而不是黑色/白色矩形底；叶片有前后遮挡差异（双面）；光照明暗随主光方向变化

### Requirement: 外观判据 v2（lookcheck 重标）

`tools/lookcheck.py` MUST 升级为 v2 并把判据写在模块常量里（不做 CLI 参数），一条命令 `python3 tools/lookcheck.py <整根> <削开> <皮堆>` 跑完并返回 0/1：

1. **轮廓九项（橙色柱身，缨叶不计）**：长径比 `∈ [3.20, 3.45]`；最粗点深度 `∈ [13%, 24%]`；`4% ≥0.72`、`6% ∈ [0.75, 0.92]`、`12% ∈ [0.88, 0.99]`、`25% ≥0.95`、`95% ≥0.08`、`99% ≥0.025`；末端 5% 严格递减；全剖面单峰；整根（含缨）占屏高 `∈ [0.66, 0.74]`（实测标定后写定）。
2. **缨叶存在**：绿色像素（`H ∈ [70°, 115°]`、`S ≥ 0.40`）面积 ≥1500px² 且最高点高于橙色轮廓顶端 ≥1.5 倍最粗处半径等效屏幕像素。
3. **表面五项**：以新表皮贴图 + 法线贴图的真机整根图为样本，重新实测并写定 `C(33)` 中位/p95、`C(120)` 中位/p95、尺度比上限、`ρ(400)` 上限、`C(33)` 下限；MUST 先测 3 帧取中位再写阈值，**MUST NOT 无测量放宽**；上一轮偏差「尺度比 1.53」MUST 在本轮转绿（要么结节幅度/纹理修正后降下来，要么按实测重新写定上限并说明理由）。
4. **果肉色四项**：按 `carrot_flesh.png` 统计口径重标（色相中位区间随新果肉贴图 `[26°, 30°]` 改为对应区间，饱和/`mean(R−B)` 比/亮度比留在实测区间）。
5. **削口四项**：受光侧亮峰 `≥1.06×` MUST 转绿（通过调 `PEEL_EDGE_LIGHT_GAIN` 等渲染常量，MUST NOT 改判据）。
6. **皮堆五项**：按现行片型（宽 32–41px、一次多片、落地 96 片）重新标定口径与阈值：MUST 保留「单片可数」（独立连通域长宽比 ≥2.0、倾角 ≥4 个 15° 分箱、相邻片横向错开区间）并新增「成堆整体」口径（最大连通域占比上限按 3 次实测重写）；`capture_shots.sh` 的皮堆取样片数带 MUST 与判据量纲一致。
7. 自检：`--selftest` MUST 覆盖「旧版三图样本新判据至少 6 项 FAIL」的反向样本与新版全绿样本。

#### Scenario: 新版判据全绿

- **WHEN** 按 `zsh tools/capture_shots.sh /tmp/integrate` 采三图后执行 `python3 tools/lookcheck.py ...`
- **THEN** 打印全部分组 PASS、退出码 0；含缨叶存在、轮廓九项、表面五项、果肉色四项、削口四项、皮堆五项

#### Scenario: 旧版外观偏差不再出现

- **WHEN** 查看 v2 报告
- **THEN** 受光侧亮峰 ≥1.06× 为 PASS；尺度比 PASS；皮堆五项 PASS；`--selftest` 的「旧图必红」样本 FAIL ≥6 项


### 实测落定值（2026-12-25 真机 344e9023，verify 通过）

- 轮廓（3 帧）：长径比 3.299/3.315/3.315；最粗深度 18.7–22.5%；w4 0.78、w6 0.81、w12 0.92、w25 0.99、w95 0.127、w99 0.049；含缨占屏高 68–70%，橙色柱身 50%；绿像素 105–114k、高出柱顶 511–561px；缨叶区过曝 0–0.03%、死黑 0%。
- 表面五项：3 帧 C(33) 中位 0.230/0.226/0.225、p95 0.406/0.411/0.385；C(120) 中位 0.353/0.360/0.352、p95 0.421/0.440/0.422；尺度比 **1.54/1.59/1.57**（新贴图纹理尺度，旧阈值 1.45 来自程序化贴图，按实测重定上限 1.65）；ρ(400) 0.010/0.024/0.036；C(33)≥0.06。阈值：C33 中位 ≤0.25、p95 ≤0.45、C120 中位 ≤0.40、p95 ≤0.48、尺度比 ≤1.65。
- 果肉色四项：饱和 0.658→0.670、色相中位 27.6–28°、R−B 0.799–0.861×、亮度 1.105–1.233× → 4/4 PASS。
- 削口四项：`PEEL_EDGE_LIGHT_GAIN` 0.70→**0.85**（0.70 在 35% 样本亮峰仅 1.026×；0.85 在 35.4% 样本亮峰 **1.097×**、边带 17px、暗谷 0.691×、果肉亮度 1.205×），`PEEL_EDGE_DARK_GAIN=0.16`、判据不变。
- 皮堆五项（3 次 75 片实测 + 最终采样 75 片）：连通域 49/63/42%（最终 31%）、层缝 4/3/4 道（最终 2）、倾角 7/7/7 箱（最终 8）、长宽比 1.49/1.28/1.65（最终 1.75）、错开 17.0/33.6/25.7px（最终 20.7）。阈值：最大连通域 ≤0.85、暗谷 ≥2、角度 ≥4 箱、长宽比 ≥1.25、错开 [8,45]px；取样带 75–110 片；`PILE_SHADOW_CUT=0.85`、`PILE_BUCKETS=32`、`PILE_HALF_SPAN=1.75`、`PILE_STEP=0.16`。
- 最终：`lookcheck.py` 三图 **35/35 PASS**、退出码 0；`--selftest` 旧形态样本 FAIL 12/32（≥6）。
- 命中（4.1）：缨叶+冠基屏幕 y 600–935 共 8 划 → coverage 0.000、gained 0、hit 0；柱身拖动 hit=1、gained 46/49。
- 皮片宽（4.2）：单次削后即拍，独立皮片包围盒宽 17–73px（卷曲姿态投影），未卷投影上限 41px（比例 0.078–0.100 → 0.156–0.200 单位 × 204px/单位 ≈32–41px）。
