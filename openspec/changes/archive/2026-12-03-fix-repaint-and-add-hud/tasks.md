## 1. 修复换根残留（根因：掩码清空后未重传 GPU）

- [x] 1.1 修 `peel/PeelMask.kt` 的 `clear()`：清空数据后 MUST 把脏矩形设为**整张掩码**（`0,0,MASK_U-1,MASK_V-1`），而不是 `clearDirty()`（无脏区）。并在方法注释里写清「清空必须让调用方重传一次整图，否则 GPU 上会残留上一根的削痕」。
  - 验证：`test/peel/PeelMaskTest.kt` 新增 `clearMarksWholeMaskDirty`（`stamp` 若干点后 `clear()`，断言 `hasDirty == true` 且 `dirtyRect()` 等于 `[0,0,MASK_U-1,MASK_V-1]`）；原 `clearResetsCountAndDirty` 若断言「清空后无脏区」需按新语义改写（说明理由）；`testDebugUnitTest` 退出码 0

- [x] 1.2 让每根胡萝卜的纹理采样不同：在 `render/CarrotRenderer3D.kt` 里按当前 seed 计算一组 UV 偏移（`uOffset ∈ [0,1)`、`vOffset` 小幅），用于表皮与果肉两张贴图的采样；换根时随 `engine.reset(newSeed)` 一起更新，并传进着色器。**两张贴图必须用同一组偏移**（否则削开处颜色会错位）。
  - 验证：连续换 3 根，逐根截图；人工确认表皮纹理的采样位置两两不同；`testDebugUnitTest` 仍全绿

## 2. HUD：进度、手动换根、计数

- [x] 2.1 新建 `ui/PeelHud.kt`（或等价的 View 组合）：右上角进度文本（如 `削皮 42%`）、右下或右上「换一根」按钮、以及一行统计文本（`今天 6 根 · 累计 23 根`）。`MainActivity` 改成 `FrameLayout`，把 `CarrotGlView` 放底层、HUD 叠在上层（`GLSurfaceView` 之上必须有透明背景的 HUD 容器，注意 `setZOrderMediaOverlay` 不需要，普通 View 叠放即可）。**HUD 不得遮挡胡萝卜主体**，文本与按钮统一放在右上角，统计行紧贴其下。
  - 验证：`assembleDebug` 退出码 0；真机截图 `/tmp/hud-whole.png`；人工确认三块内容都在右上角、不压住胡萝卜主体、按钮可点

- [x] 2.2 计数持久化：新建 `ui/PeelStats.kt`，用 `SharedPreferences` 保存 `todayCount` + `todayDate`（本地日期 `yyyy-MM-dd`）+ `totalCount`。读取时若 `todayDate != 今天` 则 `todayCount` 归零并写回新日期。每次换根（自动或手动）调用 `increment()` 并写入。
  - 验证：新增 JVM 单测 `PeelStatsTest`（把日期与存储抽成可注入的纯逻辑，不直接依赖 `android.content.Context`）：跨天归零、同日累加、累计只增不减；`testDebugUnitTest` 退出码 0

- [x] 2.3 接线：`CarrotGlView` 暴露 `onProgressChanged(percent: Int)` 与 `onRootChanged()` 回调（在 GL 线程产生、投递到主线程更新 UI，注意不要每帧都投递——按整数百分比变化才发）；HUD 的「换一根」按钮调用 `CarrotGlView.requestAdvance()`，走与自动换根**完全相同**的转场路径（不要另写一套）。
  - 验证：手动点「换一根」与削满自动换根，两者都触发 `FINISHED → LEAVING → ENTERING`；日志里都能看到 phase 变化；计数各 +1

## 3. 真机验收

- [x] 3.1 真机逐条走：① 削到自动换根后，新一根**整根橙色、无任何残留果肉色块**、覆盖率回到 0；② 连续换 3 根，纹理两两不同；③ 右上角百分比随削实时上升、换根回 0；④ 点「换一根」立即转场、计数 +1；⑤ 杀进程重开，累计数保留；⑥ 计数文本格式正确。截图 `/tmp/hud-after-advance.png`、`/tmp/hud-peeling.png`。
  - 验证：六条逐条结论 + 三张截图；`adb logcat -s AndroidRuntime` 无 FATAL；削皮期间 fps 仍 ≥55
