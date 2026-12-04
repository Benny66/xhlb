# 削胡萝卜 · Carrot Peeler

一根胡萝卜，一根手指，把皮削到只剩果肉。安卓离线小玩具，也可以当 ASMR 解压用。

<p align="center">
  <img src="docs/screenshots/whole.jpg" width="250" alt="一根没削的胡萝卜">
  <img src="docs/screenshots/peeled.jpg" width="250" alt="削到 54%，皮屑堆在底下">
</p>

没有关卡、没有教程、没有广告、没有登录、没有联网权限。点开图标就是一根 3D 胡萝卜，直接开削。

---

## 怎么玩

| 操作 | 效果 |
|---|---|
| 单指在胡萝卜上拖动 | 削皮，刀跟着手指走（只认第一根手指，第二根手指无效） |
| 削到 100% | 自动换下一根，计数 +1 |
| 点「换一根」 | 随时手动换，进度清零 |
| 「静音」/「震动」 | 两个开关各自独立，重启后保留 |

一根按正常速度划大约 **26–30 秒**削完。右上角除了进度，还有今日 / 累计根数。

## 下载安装

APK 放在 [`dist/`](dist/)：**`削胡萝卜-v1.0.apk`**（约 3.1 MB）

- **Android 8.0 及以上**（minSdk 24），不支持 iPhone
- 需要 **OpenGL ES 3.0**。不支持的机器是直接装不上，而不是装上去黑屏
- 发到手机点开安装，提示「未知来源」时去设置允许一次；小米 / 华为提示「未经安全检测」选继续安装
- **debug 签名**：个人分享、内部测试都能用，但不能上架应用商店
- **没有 INTERNET 权限**，完全离线，唯一的权限是振动

## 技术要点

整个 App 只有一个 Activity + 一个 `GLSurfaceView`，26 个 Kotlin 文件、约 8000 行。

**1. 零 UI 框架依赖。** 不引入 androidx / appcompat / Material（`android.useAndroidX=false`），HUD 是手搓的 `TextView` + `GradientDrawable`。依赖只有 `kotlin-stdlib`，运行期没有任何第三方库。

**2. UV 掩码是削除的唯一真源。** `PeelMask` 是一张 512×384 的 UV 栅格，同一份数据同时承担三件事：拾取落章的目标、覆盖率的分母、GPU 上的削除纹理。没有第二套网格，所以「显示削干净了但画面上还有皮」这类不一致在结构上就不可能出现。掩码按圆周切成扇区独立统计，避免「只削正面、背面没动、平均下来也到 100%」。

**3. 一个硬度场驱动三条反馈通道。** `NoduleField` 给出 UV 空间的硬度 `h`，同一个 `h` 同时决定：削除效率 `×(1 − 0.30·h)`、音色的滤波中心频率与 Q、震动的档位。三个通道同源，才不会出现「手感硬但声音软」。

**4. 音效全部代码合成，仓库里没有音频素材。** `SandSynth` 用 xorshift 白噪声 → 二阶 biquad 带通 → attack/release 包络，分三层：摩擦层（随速度变亮）、硬度层、事件层（皮断裂 60ms / 皮屑落地 25ms）。`carrot_skin.png` / `carrot_flesh.png` 两张贴图也是生成的，`assets-src/make_carrot_skin.py` 可复现。

**5. 震动三档 + 预算。** 顺滑 10ms / 断裂 12ms / 结节 20ms，1 秒滚动窗口总时长 ≤200ms，连续划 1.5 秒后自动稀疏化，避免马达糊成一片嗡鸣。

**6. 几何口径写进单测。** 胡萝卜的形体不是「看着像就行」：9 点半径表、最粗点位置、末端钝口的超椭圆曲线、全长/直径比都写成了断言。上一轮所有数值判据全绿、成品却读作辣椒——所以现在每条判据都要求在真机截图上量得出来，且能区分「辣椒」和「胡萝卜」。

**7. 手感不许靠掉帧模拟。** 阻力必须是「同样距离削得少」，帧时间中位数保持 ≤16.7ms。

## 项目结构

```
app/src/main/kotlin/com/carrot/peeler/
├── MainActivity.kt          唯一的 Activity：GL 视图 + HUD 叠层
├── CarrotGlView.kt          触摸 → 削除、帧泵、换根转场状态机
├── peel/                    纯 Kotlin，禁止 import android.*
│   ├── PeelMask.kt          UV 掩码（削除唯一真源、覆盖率、脏矩形）
│   ├── PeelEngine.kt        补点、射线拾取、覆盖率与完成判定
│   ├── NoduleField.kt       硬度场
│   ├── CarrotGeometry.kt    形体口径（半径曲线、钝口、蒂盘）
│   ├── CarrotMeshBuilder.kt 网格生成
│   ├── CarrotCamera.kt      相机 / 拾取
│   ├── TearModel.kt         皮断裂判定
│   └── PeelTuning.kt        手感常量集中地
├── render/                  原生 GLES 3.0
│   ├── CarrotRenderer3D.kt  主渲染
│   ├── PeelSheet3D.kt       皮屑与皮堆
│   ├── GlShaders.kt         着色器源码 + 光照
│   └── RenderTuning.kt      渲染常量，着色器里没有第二份魔数
├── audio/SandSynth.kt       沙沙声合成（纯 Kotlin）
├── haptic/                  三档震动（HapticPlanner 为纯 Kotlin）
└── ui/                      HUD、设置与统计（SharedPreferences 持久化）

app/src/test/kotlin/         134 个 JVM 单测，跑在普通 JVM 上，不需要模拟器
openspec/                    需求 / 设计 / 验收口径的变更记录
tools/                       真机验收脚本与截图判据
```

`peel/`、`audio/SandSynth.kt`、`haptic/HapticPlanner.kt` 全部是纯 Kotlin——这是「业务逻辑能直接在普通 JVM 单测里验证」的前提，也是验收结论能说「通过」而不是「构建通过」的原因。

## 构建

需要 JDK 17+、Android SDK Platform 35、Build-Tools 36.0.0。

```bash
# 出 APK
JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" \
ANDROID_HOME="$HOME/Library/Android/sdk" \
./gradlew assembleDebug

# 全量单测（134 个用例，几秒钟）
./gradlew testDebugUnitTest

# 装到已连接的设备并启动
./gradlew installDebug && adb shell am start -n com.carrot.peeler/.MainActivity
```

依赖走阿里云镜像 + 腾讯云 Gradle 分发，国内网络可直接构建。

## 验收

不是「编译过了就算完成」，每个变更都要过三关：

- `./gradlew testDebugUnitTest` —— 134 个 JVM 单测，覆盖掩码回绕、覆盖率扇区、拾取边界、形体 9 点表、音色单调性、震动预算等
- `tools/feelcheck.sh` —— 真机手感回归，一条命令跑完：装机 → 固定划线协议（6 行 × 470px / 150ms）→ 真人节奏 → 慢划 / 快划 / 结节区 → 开关点击 → 采 `gfxinfo` → 判据汇总，任一项不过退出码非 0
- `tools/lookcheck.py` —— 截图判据：形体比例、表皮与果肉的色差、削口光照、皮堆连通域

`openspec/` 里每个变更都有 `proposal / design / tasks / spec`，验收口径写在 spec 里。判据和数据打架时以产物为准——上面第 6 条就是这么来的。

## 已知不足

- 削到 100% 时，模型上可能还残留几条笔尖粗细的浅缝（覆盖率按 texel 算，视觉上更严）
- 部分 ROM（MIUI 尤其）忽略 `createOneShot` 的 amplitude，三档震动退化成「时长不同」
- 纹理尺度比、削口背光暗谷、皮堆连通域三项量化判据仍在调，肉眼基本看不出
- 只有 debug 签名，没有 release keystore
- 只做了竖屏、单指、一种胡萝卜

## 说明

个人项目，代码可以随便看。没有选开源协议，如果要拿去用，说一声。
