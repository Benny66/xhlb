## MODIFIED Requirements

### Requirement: 胡萝卜 3D 形体

渲染出的胡萝卜 MUST 可被识别为**带缨细长写实胡萝卜**（MUST NOT 读作辣椒、纺锤、雪茄、牙膏管、蜡烛、蒜瓣、胶囊）。**形体唯一真值是 `assets-src/carrot-blender/export/carrot.glb` 经 `pack_carrot.py` 打包的 `app/src/main/assets/carrot_mesh.bin`**；`CarrotMeshBuilder` 的程序化回转体 MUST NOT 再用于最终画面。形体数值口径以 `openspec/specs/carrot-blender-asset/spec.md` 为准（9 点半径表、柱身全长 6.20、轮廓全长 6.61、长径比 3.20–3.45、圆肩/细尾/冠基、弯曲与 1%–3% 起伏），本需求只重述渲染侧 MUST：

1. **带缨**：画面 MUST 显示绿色缨叶（12 根叶柄 + 羽状复叶 alpha 卡，单网格 `part = 1.0`），缨叶 MUST 高出冠基并在头顶成簇；MUST NOT 再是「切掉缨的平顶」。
2. **细尾圆肩**：顶端为圆肩（帽高/半径 ∈ [0.30, 0.42]）、末端为细尾（`v = 1` 半径 0.05±0.02、尾尖帽高 0.12±0.02）；MUST NOT 回到钝口或平顶。
3. **冠基**：圆肩正中保留 `#6E7B3A` 冠基（直径 0.32–0.90、高出帽顶 ≥0.025）；渲染后 `H ∈ [45°, 75°]`、`S ≥ 0.20`。
4. **屏幕取景**：相机取景 MUST 让整根（含缨）完整入画，整根占屏高 ∈ [0.66, 0.74]（标定后写定）；橙色柱身（不含缨）占屏高 ≥0.42，长径比在 1220×2712 截图量得 ∈ [3.20, 3.45]。
5. **四结节**：`refine-peel-feel` 的 4 个结节作为**手感硬度场 + 网格半径微凸**保留：加载后在柱身顶点上按 `NoduleField` 的 (u, v) 权重沿法线施加半径增量 ≤0.012 倍局部半径（与旧实现同量级），MUST NOT 改变分区与 UV。
6. **旋转**：整根（柱身 + 冠基 + 缨叶）MUST 作为同一刚体绕柱身纵轴自转与跟随手指转动；MUST NOT 出现缨叶脱离、反向或滞后。

#### Scenario: 冷启动首帧就是一根带缨写实胡萝卜

- **WHEN** App 冷启动完成首帧渲染
- **THEN** 画面中是一根纵向橙色细长圆锥形胡萝卜：顶部有绿色缨叶成簇、圆肩、最粗点在上部、末端收成细尾、有轻微 C 形弯曲；不是平顶、不是钝口、不是程序化旧形体

#### Scenario: 轮廓九项按新资产口径通过

- **WHEN** 对整根真机截图逐行扫橙色轮廓（缨叶不计），量宽度 / 最粗宽度 对 深度 / 橙色柱身全长
- **THEN** 最粗点深度 ∈ [13%, 24%]；4% ≥0.72、6% ∈ [0.75, 0.92]、12% ∈ [0.88, 0.99]、25% ≥0.95、95% ≥0.08、99% ≥0.025；末端 5% 严格递减；全剖面单峰；长径比 ∈ [3.20, 3.45]

#### Scenario: 转一圈缨叶跟着转

- **WHEN** 胡萝卜自转一周内每 45° 截一帧
- **THEN** 缨叶始终连在冠基上方、随柱身一起转；柱身轮廓每帧仍满足上面九项；缨叶无相对漂移或反向

### Requirement: 表皮与果肉贴图的可复现派生管线

App 的 5 张贴图 MUST 由 `assets-src/carrot-blender/build_carrot.py` 生成并经 `assets-src/carrot-blender/pack_carrot.py` 复制进 `app/src/main/assets/`：`carrot_skin.png`、`carrot_normal.png`、`carrot_roughness.png`、`carrot_flesh.png`、`carrot_leaf.png`（均 1024²，缨叶为 RGBA）。贴图数值口径以 `carrot-blender-asset` 主规格「写实表皮贴图套件」为准（砖橙表皮 22°–30°、法线 `std(ny) > std(nx)`、粗糙度均值 0.50–0.72、果肉色带 `#B96426/#E6944C/#FFC882`、缨叶 alpha 覆盖 0.06–0.55）。

旧管线 `assets-src/make_carrot_skin.py` 的产物 MUST NOT 再打进 APK；`app/src/main/assets/` MUST NOT 残留旧版 `carrot_skin.png`（程序化口径）或任何未在清单中的贴图。运行时 MUST 通过 `RenderTuning.SKIN_ASSET` 等常量取文件名，MUST NOT 在代码里写死第二份路径。

果肉与表皮 MUST 同尺寸、同 UV、逐像素对齐（同一张 skin 派生）；削开边界 MUST 与 `PeelMask` 的 `v ∈ [0.03, 0.97]` 带对齐，MUST NOT 出现错位或重影。

#### Scenario: 资源清单与打包脚本一致

- **WHEN** 执行 `pack_carrot.py` 后列出 `app/src/main/assets/`
- **THEN** 仅含 `carrot_mesh.bin` 与上述 5 张 PNG；每张 PNG 与 `assets-src/carrot-blender/textures/` 对应文件逐字节一致；`grep` 不到旧版 `make_carrot_skin.py` 产物引用

#### Scenario: 果肉与表皮对齐

- **WHEN** 在真机上削开一处并放大
- **THEN** 果肉边界的形状与 `PeelMask` 削口完全重合，无错位色块、无旧版米色果肉

### Requirement: 光照与相机

相机与光照 MUST 为带缨新形体重标：

- **取景**：`CarrotCamera` 的注视点与 `frameHalf` MUST 改按新资产包围盒（含缨叶最高点）计算，使整根（含缨）占屏高 ∈ [0.66, 0.74]；`lookAtY` MUST 使橙色柱身垂直居中略偏下（缨叶占上部）；
- **光源**：沿用 Key / Fill / Rim 三灯向量与色温（方向与强度以 `RenderTuning` 常量为准），MUST NOT 为迁就新贴图改光源方向；
- **着色**：表皮 MUST 使用 skin albedo ×（Lambert + Rim + 环境光）并乘 normal 贴图与 roughness 调制的高光抑制；果肉走同一光照但用 flesh albedo，亮度 MUST 保持 `∈ [1.03, 1.45] ×` 同朝向表皮；缨叶走同一光照（双面、按 `gl_FrontFacing` 翻法线），亮度 MUST NOT 过曝（不透明叶像素 `R ≥ 254` 占比 ≤5%）；
- **背景与 HUD**：背景暖米白与 HUD 布局不变。

#### Scenario: 取景把整根含缨装进画面

- **WHEN** 冷启动截整根图
- **THEN** 缨叶最高点与尾尖都在屏内、上下留白对称（整根占屏高 0.66–0.74）；橙色柱身长径比仍落在 [3.20, 3.45]

#### Scenario: 三种材质光照一致

- **WHEN** 查看整根图与削开图
- **THEN** 表皮、冠基、缨叶、果肉都受同一主光方向影响（明暗侧一致）；缨叶无过曝白块、无整片死黑

### Requirement: 3D 表面削皮映射与覆盖率口径

削皮掩码口径 MUST 保持不变并适配新网格：

- `PeelMask` 仍为 512×384，侧面带 `v ∈ [0.03, 0.97]` = 184,320 texel，`CELL_PEELED_THRESHOLD = 0.50`、`COVERAGE_COMPLETE = 1.0`、`BRUSH_FALLOFF_EXPONENT = 1.2` 等手感常量 MUST NOT 改动；
- **笔刷命中**：`CarrotCamera` 的屏幕射线 MUST 与**打包解析表驱动的 `CarrotGeometry.profile(v)` / `bendOffset(v)` / `axisY(v)`** 求交（MUST NOT 读旧 `CarrotMeshBuilder` 或旧常量 `PeelTuning.LENGTH_TO_DIAMETER`/`MIN_PROFILE` 等程序化形参）；命中点 `(v, u)` 满足 `u = θ/360`、`v` 沿柱身；
- **不可削区域**：命中只落在柱身表面（`v ∈ [0,1]` 对应纹理 `v ∈ [0.03, 0.97]`）；缨叶与冠基 MUST NOT 被求交命中，MUST NOT 被笔刷落点写入掩码；在缨叶/画面空白处拖动 MUST 不增加覆盖率、不产生断皮；
- **覆盖率分母**：仍为 184,320 texel；`coverage = 1.0` 判完成、`advance=` 换根逻辑不变。

#### Scenario: 转到任何角度手指都削在手指下面

- **WHEN** 在屏幕任一处胡萝卜柱身上按下并沿表面拖动
- **THEN** 被削的 `(u, v)` 与手指下方屏幕位置一致（±1 个掩码 texel 的邻域内）

#### Scenario: 缨叶、冠基与空白处拖不动削皮

- **WHEN** 在缨叶区域、冠基位置或轮廓外空白处快速来回拖动 8 次
- **THEN** `coverage` 保持 0.000，`gained=0`，`tear=1` 不出现

#### Scenario: 只削正面也能削完

- **WHEN** 在真机上按完成协议反复削
- **THEN** 覆盖率达到 1.0 并出现 `advance=`；两端（`v < 0.03` / `v > 0.97`）圆头不计入分母

### Requirement: 削开处的视觉

削开处 MUST 用新贴图与新光照表达「湿的浅橙果肉凹下一层」：

1. **果肉色**：果肉 albedo MUST 来自 `carrot_flesh.png`（色相中位 [26°, 30°]），削开区饱和 ≥0.62、`mean(R−B) ≥0.60 ×` 同朝向表皮、亮度 ∈ [1.03, 1.45] × 同朝向表皮；
2. **凹下一层**：MUST 保留 `PEEL_DENT_*` 法线凹陷扰动，坡宽落在 8–30px；
3. **削口环带**：背光侧暗谷 ≤0.90× 参考、受光侧亮峰 **≥1.06× 参考**（上一轮实测 0.984×，本变更 MUST 修绿——通过调 `PEEL_EDGE_LIGHT_GAIN` 等常量，MUST NOT 改判据）、边带宽度中位 ∈ [8, 30]px；
4. **锐边**：果肉与表皮的颜色分界 MUST 仍按 `smoothstep(PEEL_EDGE_LO=0.34, PEEL_EDGE_HI=0.50, mask)`，`PEEL_EDGE_HI` MUST 等于 `PeelTuning.CELL_PEELED_THRESHOLD`（JVM 单测断言）。

#### Scenario: 削开处是凹的、亮的、果肉是浅橙

- **WHEN** 在覆盖率 ≥40% 的削开截图上跑 `lookcheck.py` 削口四项与果肉色四项
- **THEN** 全部 PASS：受光侧亮峰 ≥1.06×、背光侧暗谷 ≤0.90×、边带宽度 8–30px、果肉亮度比与色相饱和都落在合格区间

#### Scenario: 阈值口径由单测守卫

- **WHEN** 运行 `./gradlew testDebugUnitTest`
- **THEN** 存在一条断言 `CELL_PEELED_THRESHOLD == PEEL_EDGE_HI` 的用例并通过

### Requirement: 3D 皮屑与皮堆

皮屑 MUST 沿用 `fix-peel-completion-accuracy` 的片型（每片宽 32–41px、一次多片、弧长随机抖动），只把出生位置与半径改读新解析表：

1. **生成位置**：皮片 MUST 在命中点对应的新网格表面处生成（半径取 `CarrotGeometry.halfWidthAt(v)` 的新表值），MUST NOT 悬空或埋进柱身；
2. **方向与落地**：生成即下落，落地后进皮堆槽位；换根 MUST 清空；
3. **皮堆可数**：落地片数 ≥45 片时，皮堆 MUST 呈散堆（不是一整块实心橙斑）：`lookcheck.py` v2 皮堆五项 MUST 全部 PASS——「最大连通域占比」上限按 3 次真机实测重写、「竖向扫描线 ≥3 个暗谷」、「单片倾角 ≥4 个 15° 分箱」、「单片投影长宽比 ≥2.0:1」、「相邻片横向错开区间」；`capture_shots.sh` 取样片数带 MUST 与判据同量纲；
4. **皮屑材质**：皮片内外两面 MUST 分别取表皮 / 果肉贴图对应区域的色（沿用既有实现，随新贴图自动更新）。

#### Scenario: 削一下就掉皮

- **WHEN** 在柱身上完成一次快划（产生削除）
- **THEN** 至少 1 片皮屑从命中点附近生成并向下落；日志 `sheets` 计数增加；皮片不悬空

#### Scenario: 皮堆满足 v2 判据

- **WHEN** 按 `capture_shots.sh` 采到落地片数在取样带内的皮堆图并跑 `lookcheck.py`
- **THEN** 皮堆五项全部 PASS；皮堆不是一整块实心色斑；至少可数出 4 个不同倾角分箱
