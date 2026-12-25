## 1. 打包管线与资源（批 1：主文件 `pack_carrot.py`）

- [x] 1.1 `assets-src/carrot-blender/pack_carrot.py`：解析 `export/carrot.glb`（通用多 primitive、`COLOR_0` VEC3/VEC4 float 或 normalized），产出 `app/src/main/assets/carrot_mesh.bin`（`CRT1` 头 + 40B 顶点 + u16 索引分段 + 256 层解析表），打印顶点/三角/索引段/字节数/sha1。**验证**：运行退出码 0；连跑两次 sha1 一致；统计与 glb 实读一致（15122 / 27552；3 primitive 12899+483+1740）。
- [x] 1.2 `pack_carrot.py` 复制 5 张 PNG 到 `app/src/main/assets/`（覆盖旧 skin/flesh、新增 normal/roughness/leaf），并支持 `--check`（重算比对 sha1）。**验证**：`ls app/src/main/assets` 恰好 6 个文件；与 textures/ 逐字节一致。
- [x] 1.3 从 `app/src/main/assets/` 移除旧管线产物引用：核对 `assets-src/make_carrot_skin.py` 不再被任何打包路径调用；`RenderTuning` 增加 `NORMAL_ASSET`/`ROUGHNESS_ASSET`/`LEAF_ASSET`。**验证**：`grep -rn "make_carrot_skin" app tools` 只余注释或 0 处。

## 2. 加载器与几何表（批 1）

- [x] 2.1 `peel/CarrotGeometry.kt`：改为加载 `carrot_mesh.bin`（一次读入 direct ByteBuffer，暴露 `vertexBuffer`/`indexBuffer`/计数/`partCounts`/加载耗时）；`profile/bendOffset/axisY/halfWidthAt/uvAt` 改读 256 层表；`halfExtentY`/`lookAtY`/`frameHalf` 按新包围盒重算。**验证**：`CarrotGeometryTest` 通过：表与网格分层半径偏差 ≤0.02；`v=0.158` 附近取 1.0；`v=1` 半径 ∈[0.03,0.07]；`(0.16,1]` 严格递减。
- [x] 2.2 载入时对 `part==0` 顶点按 `NoduleField` 施加 ≤0.012 倍半径的沿法线微凸（内存里，不改 bin）；`NoduleField` 的 v 映射对齐新柱身。**验证**：单测 4 个结节处半径增量 ∈(0, 0.012]；非结节区 0。
- [x] 2.3 `CarrotMeshBuilder` 标 `@Deprecated` 且不再被渲染器调用；清理对旧常量（`LENGTH_TO_DIAMETER`/`MIN_PROFILE`/`TOP_CAP_HEIGHT_RATIO`）的运行期依赖。**验证**：`grep` 渲染路径不出现 `CarrotMeshBuilder`；`./gradlew testDebugUnitTest` 全绿。

## 3. 三分区渲染（批 2：主文件 `CarrotRenderer3D.kt` / `GlShaders.kt`）

- [x] 3.1 `GlTextures`：新增 `carrot_normal.png`（RGB 线性）、`carrot_roughness.png`（单通道/灰度）、`carrot_leaf.png`（RGBA + mipmap + `CLAMP_TO_EDGE`）加载；保留 skin/flesh。**验证**：真机冷启动无 `Resources$NotFoundException`，`glGetError()` 日志 0。
- [x] 3.2 顶点布局改 `pos,normal,uv,part,wind`（40B stride），`CarrotRenderer3D` 上传 VB/IB 一次；两次 `glDrawElements`（body 段剔除背面；leaf 段关剔除、alpha<0.42 discard、`gl_FrontFacing` 翻法线）。**验证**：真机冷启动截图：缨叶为绿色成簇、叶片间是背景色（无黑/白矩形底），冠基 `#6E7B3A` 色相落在 45°–75°。
- [x] 3.3 body 着色：表皮 albedo×法线贴图（`dFdx/dFdy` TBN）×粗糙度调制；削开区按 `PeelMask` 混 `carrot_flesh.png`；冠基常量材质；保留既有光照/凹陷/环带公式。**验证**：真机整根/削开截图无着色错误、无 NaN 黑块；表面五项可被 `lookcheck.py` 量出。
- [x] 3.4 相机取景：`CarrotCamera` 的 `lookAtY`/`frameHalf` 按含缨包围盒重算（整根占屏高 ≈0.70，橙色柱身 ≥0.42）。**验证**：真机整根截图中缨顶与尾尖都在屏内、上下留白接近对称。

## 4. 命中 / 削皮 / 皮屑（批 3：主文件 `CarrotCamera.kt` / `PeelSheet3D.kt`）

- [x] 4.1 `CarrotCamera` 求交改吃新表（`CarrotGeometry.profile/bendOffset/axisY`），确认缨叶/冠基/空白处不命中。**验证**：真机在缨叶与冠基上快划 8 次 → `coverage` 仍 0.000、`gained=0`；柱身上拖动命中点与手指同屏位（抽查 `uv=` 日志）。
- [x] 4.2 `PeelSheet3D.spawn` 半径/位置改吃新表；按真机实测把 `WIDTH_RATIO_MIN/MAX` 调到屏上片宽 32–41px 等价比例并记录实测值。**验证**：真机削一下有 ≥1 片从命中点附近生成并下落（`sheets` 增长）；皮堆截图实测片宽写入 state。
- [x] 4.3 补单测 `CELL_PEELED_THRESHOLD == RenderTuning.PEEL_EDGE_HI`；重定基旧几何/网格相关单测（不删断言强度，换真值来源）。**验证**：`./gradlew testDebugUnitTest` 退出码 0，条数 ≥135。

## 5. 判据重标与真机验收（批 4：主文件 `tools/lookcheck.py`）

- [x] 5.1 `tools/lookcheck.py` v2：轮廓九项改新资产口径 + 含缨占屏高；新增缨叶存在项；果肉色四项按新 `carrot_flesh.png` 重标；`--selftest` 增加「旧版三图样本至少 6 项 FAIL」反向样本。**验证**：`--selftest` 全过。
- [x] 5.2 真机调 `PEEL_EDGE_LIGHT_GAIN` 逐档（0.70→0.85→1.0→1.15）并 42% 覆盖率样本截图量削口四项，取第一档受光侧亮峰 ≥1.06× 且边带宽度 ∈[8,30]px 的值写入 `RenderTuning` KDoc。**验证**：真机削口四项 PASS，`PEEL_EDGE_DARK_GAIN` 不动、判据不动。
- [x] 5.3 真机各采 3 帧整根图量表面五项（含「去结节/保留结节」对比），按实测重定 `C(33)`/`C(120)`/尺度比/`ρ(400)` 阈值并写进 `lookcheck.py` 与 `carrot-mesh-asset` 规格；若新贴图下尺度比仍 >旧阈值需写明依据。**验证**：`lookcheck.py` 表面五项 PASS，`--selftest` 通过。
- [x] 5.4 真机采 3 次皮堆图（落地 45–110 片），按实测重定「最大连通域占比」与取样带、独立可见片统计口径，写进 `lookcheck.py` 与 design/state；改 `tools/capture_shots.sh` 削开取样加覆盖率 ≥35%、皮堆取样带与判据一致。**验证**：皮堆五项 PASS 3/3 次，阈值有 3 次实测支撑。
- [x] 5.5 全量真机验收：`zsh tools/capture_shots.sh /tmp/integrate` + `python3 tools/lookcheck.py ...` 退出码 0；`tools/feelcheck.sh` 全 PASS（协议未改）+ `--reverse` PASS；`./gradlew testDebugUnitTest` 全绿；`dumpsys gfxinfo` 帧时间中位 ≤16.7ms；日志归 `/tmp/workbuddy-integrate-blender-carrot-*.log`。**验证**：三份日志都退出码 0，state.md 写验收结论。

## 备注

- 批次：4 批（1 打包+加载 / 2 渲染 / 3 命中+皮屑 / 4 判据+验收）。
- 每条勾选前把实测数字写进 `state.md`。
