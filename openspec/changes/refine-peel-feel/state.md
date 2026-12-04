# 变更状态

mode: standard
档位: M
形态: Android 原生 App（单 Activity + GLSurfaceView，离线、无后端）
技术栈: Kotlin 2.0.21 / 原生 OpenGL ES 3.0 / minSdk 24 / compileSdk 35
验收方式: JVM 单测（`./gradlew testDebugUnitTest`）+ 真机 `344e9023` 冒烟脚本 `tools/feelcheck.sh` + 截图判据 `python3 tools/lookcheck.py`
更新: 2026-12-03
