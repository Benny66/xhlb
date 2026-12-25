# 变更状态

mode: standard
档位: M
形态: Android 原生 App（单 Activity + GLSurfaceView，离线、无后端）
技术栈: Kotlin 2.0.21 / 原生 OpenGL ES 3.0 / minSdk 24 / compileSdk 35
验收方式: JVM 单测（`./gradlew testDebugUnitTest`）+ 真机 `344e9023` 冒烟脚本 `tools/feelcheck.sh` + 截图判据 `python3 tools/lookcheck.py`
更新: 2026-12-24

## 口径重定标（2026-12-24）

- 在途收尾时发现：2026-12-04 归档的 `fix-peel-completion-accuracy` 已把 `COVERAGE_COMPLETE` 0.96→1.0、`CELL_PEELED_THRESHOLD` 0.35→0.50；本变更 spec/design/tasks 里的 0.96 / 0.35 / 「24–32s、20–28 遍」随之失效。
- 按 design D0 重定标：完成改用混合「完成协议」（40–160 刀到 100%，真机实测 64/64/102 刀），固定 6 行横划协议降为爬升回归（首次 ≥0.96 ≤45 秒，实测 35.9 秒）；`tools/feelcheck.sh` / `tools/feelcheck.py` 同步改写（含慢/快划段前冷启动拿干净胡萝卜）。
- 已完成（2026-12-24）：`./gradlew testDebugUnitTest` 135 条全绿（36s）。

## 验收结论（2026-12-24）

结论：**通过（含待人工确认）**

- 构建与逻辑层：`./gradlew testDebugUnitTest` 135 条 / 0 失败 / 退出码 0（日志 `/tmp/workbuddy-refine-peel-feel-2.6-test.log`）。
- 交互层：`tools/feelcheck.sh` 14 行判据全部 PASS、退出码 0（日志 `/tmp/workbuddy-refine-peel-feel-3.6c.log`）：
  - 完成协议 104 刀 / 42.4s 到 `coverage=1.000` 且出现 `advance=`；固定横划爬升 33.4s 首达 0.96（26 条、峰值 0.977）；
  - 覆盖率同根单调不减（114 个样本 / 2 段）；快划 `tear=1 pieces=2` 12 次、慢划 0 次且整片削除 33 次；结节 h 峰值 0.90；1 秒窗口震动最大 156ms；三档齐全；帧时间中位 5ms；
  - 开关日志 2 行、可切「静音 + 关震动」；静音态 73 刀 / 29.6s 到 100%（与有声态刀数差 −31 刀 ≤60），`muted=true`。
  - `tools/feelcheck.sh --reverse` 反向校验 PASS（阈值 ×10 后快划 0 次断皮，日志 `/tmp/workbuddy-refine-peel-feel-3.6-reverse.log`）；`python3 tools/feelcheck.py --selftest` 8 例全过。
- 3.7 的 `capture_shots.sh` + `lookcheck.py` 已跑：**25/31 PASS、6 项 FAIL**（日志 `/tmp/workbuddy-refine-peel-feel-3.7-lookcheck.log`、`/tmp/workbuddy-refine-peel-feel-3.7-shots.log`）。经用户拍板：先归档，外观偏差转「接入 Blender 写实胡萝卜」变更处理。

## 3.7 实测与偏差（待人工确认项，逐条）

- 通过：轮廓 11/11、果肉色 4/4、削口 3/4（42% 覆盖率样本上边带宽度 22.0px、背光侧暗谷 0.762×）、表面 6/7。
- 偏差 1 — 表面「尺度比 C(120)/C(33) ≤1.45」实测 **1.53**（C(33)=0.159、C(120)=0.244；疑为 4 个结节抬高低频对比，本轮引入）。
- 偏差 2 — 削口「受光侧亮峰 ≥1.06× 参考」实测 **0.984×**（4/25 条扫描线有局部最大）；`fix-peel-completion-accuracy` 归档时即列为未复验项。
- 偏差 3–6 — 皮堆四项（最大连通域 90% >30%、倾角 3 分箱 <4、长宽比 1.74 <2.0、横向错开 63.3px 不在 [8,24]）：`lookcheck.py` 皮堆口径按旧片型（细长单片）标定，与现行 32–41px 宽、一次多片（实测落地 96 片堆成一坨）不符，同为 `fix-peel-completion-accuracy` 归档时未复验项。
- 取样备注：`capture_shots.sh` 在 3% 覆盖率就判「削开图够格」，该样本上削口判据 2/4；补采 42% 覆盖率样本（`/tmp/try-peeled.png`）后为 3/4，`边带宽度` 属取样口径导致，非渲染回归。
- 结论：`lookcheck.py` 五组判据**未全 PASS**，不满足本变更 spec「五组判据全部 PASS」的字面要求；按用户决定不在本变更内修，转入接入 Blender 胡萝卜的新变更统一重标与修复。
