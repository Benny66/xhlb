#!/bin/zsh
# 手感冒烟（refine-peel-feel 3.6 / design D10）——**一条命令**：
#
#   JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" \
#   ANDROID_HOME="$HOME/Library/Android/sdk" tools/feelcheck.sh
#
# 依次做：① 全量 JVM 单测 → ② 装机（`pm clear` 回到默认开关态）+ 启动 → ③ 固定协议 →
# ③b 真人节奏协议 → ④ 8 慢划 → ⑤ 8 快划 → ⑥ 结节区定点划 → ⑦ 开关点击 →
# ⑦b 「静音+关震动」下再跑一遍固定协议 → ⑧ 采 gfxinfo → ⑨ `tools/feelcheck.py` 判据汇总。
# 全过退出码 0，任一项不过退出码 1 并打印 `FAIL <判据> 实测=… 期望=…`。
#
# ============================ 完成协议（100% 口径，钉死不许改） ============================
#
# **口径（2026-12-24 重定标，design D0）**：`fix-peel-completion-accuracy` 把完成阈值
# `COVERAGE_COMPLETE` 收敛到 1.0 后，单一方向的 6 行横划永远到不了 100%：真机实测
# 180 条后最高只到 0.990–0.991（最后约 1% 的 texel 在轮廓列，横划单方向够不到，
# 属 `peel-completion` 写明的「单一方向卡 99.x% 是正确行为」）。所以完成改用已验收的
# 混合协议（同 `tools/peel-100pct-device.sh`）：
#
#   COMPLETE_XS=(400 480 560 640 720 800)   每轮 6 刀竖划（y 470 ↔ 2240，DUR=230，按轮次奇偶换向）
#   4 刀斜划（380,520 ↔ 880,2180 的两条对角线，正反各两刀）—— 每轮共 10 刀
#   每轮再补一遍双向横划（integrate-blender-carrot：新柱身宽仅 ~410px，竖/斜划只覆盖正面中段，
#   不靠横划补边要 210 刀；横划自第 1 轮起补，y = 1000..2270 步长 150、左右各一刀）
#   停手条件 = 日志里出现 `advance=`（= coverage 首次 1.0）；最多 COMPLETE_MAX=280 刀
#
#   真机 344e9023 三次实测（2026-12-24）：**64 / 64 / 102 刀、32 / 32 / 48 秒**
#   （刀数随自转相位波动 → 判据区间 40–160 刀）。
#
# ------------------------- 固定横划爬升回归（6 行稀疏划动，钉死不许改） -------------------------
#
#   ROWS=6      一遍 = 6 条横向划动，y 均匀落在 620..2020
#   LEN=470px   每条划动水平长度（x 400 → 870）
#   DUR=150ms   每条划动的 duration ≈ 3.1 px/ms（高于软处断皮阈值 2.6）
#   GAP=1000ms  相邻两条划动之间的停顿
#   X0=400      划动起点 x
#   跑 CLIMB_PASSES=8 遍（48 条）。判据不是「完成」（100% 口径下它到不了），而是
#   **首笔 → coverage 首次 ≥0.96 ≤45 秒**（实测 35.9 秒）：这是「笔刷外缘放缓
#   （指数 1.2）没有把削皮加速到失真」的爬升守卫（design D8）。
#
# ========================== 慢划 / 快划 / 结节区（同样是常量） ==========================
#
#   SLOW_DUR=900ms  × 8 条：≈0.5 px/ms，远低于软处阈值 2.6 → 期望 tear=0
#   FAST_DUR=120ms  × 8 条：≈3.9 px/ms → 期望 tear=1 pieces=2
#   NODULE_J / NODULE_K：4 个结节中心的**网格顶点号**（= `NoduleField.GRID_J/GRID_K`）。
#     落点不再写死屏幕坐标，而是由 u / vTex 经相机投影**反算**（见 ⑥ 的说明）。
#
# ==================================== 反向校验 ====================================
#
#   tools/feelcheck.sh --reverse
#     把 `TEAR_SPEED_SOFT_PX_PER_MS` 临时调大 10 倍（2.6 → 26），重装后**只跑快划**，
#     判据必须变红（证明「快划必断」这条不是摆设）；跑完无论结果如何都自动改回原值并重装。

set -u

ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
DEVICE="${DEVICE:-344e9023}"
PKG=com.carrot.peeler
ACT=$PKG/.MainActivity
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="${OUT:-/tmp/feelcheck}"

# integrate-blender-carrot（D10 复核）：协议结构/时长/刀数全不动，只把**屏幕几何**按新资产重标：
# 新橙色柱身占 y≈940..2290、最粗宽 ~410px（x≈405..815）；旧坐标 620..2020 / x 400..800 有一半
# 划在缨叶/轮廓外，导致 fast 只断 1 次、完成协议 230 刀才到 100%。
ROWS=6
LEN=400
DUR=150
X0=410
ROW_Y_FROM=1090
ROW_Y_TO=2140
# 细尾（尾段屏宽 ~28px，中心 x≈620）只有 x≈606..634 的竖划能摸到：相邻 3 条竖划在细尾上
# 分别落在 u 的不同弧段，配合自转把尾尖盖满；否则只靠 620 一条每轮只涂 40°，要 196 刀才到 100%。
COMPLETE_XS=(440 510 608 620 632 650 720 790)
COMPLETE_DUR=230
COMPLETE_MAX=280
CLIMB_PASSES=8
SLOW_DUR=900
FAST_DUR=120
NODULE_J=(9 37 60 82)
NODULE_K=(27 50 19 68)
NODULE_LOOPS=2

REVERSE=0
[[ "${1:-}" == "--reverse" ]] && REVERSE=1

adb_shell() { $ADB -s "$DEVICE" shell "$@" ; }
log_dump() { $ADB -s "$DEVICE" logcat -d -s PEEL ; }
log_dump_epoch() { $ADB -s "$DEVICE" logcat -d -v epoch -s PEEL ; }
now_s() { python3 -c 'import time;print("%.2f" % time.time())' ; }

# ---------------------------------------------------------------- 反向校验的常量夹
TEAR_CONST_FILE="$ROOT/app/src/main/kotlin/com/carrot/peeler/peel/PeelTuning.kt"
restore_tear_const() {
  python3 - "$TEAR_CONST_FILE" <<'PY'
import re, sys
path = sys.argv[1]
text = open(path).read()
text = re.sub(r'const val TEAR_SPEED_SOFT_PX_PER_MS = [0-9.]+f',
              'const val TEAR_SPEED_SOFT_PX_PER_MS = 2.6f', text)
open(path, 'w').write(text)
PY
}

fail_hard() {
  echo "!! $1" >&2
  exit 1
}

mkdir -p "$OUT"

# ---------------------------------------------------------------- ① JVM 单测
# 先跑不依赖设备的这一段：设备掉线时也能立刻知道「代码层面是不是绿的」。
echo "== ① ./gradlew testDebugUnitTest =="
( cd "$ROOT" && ./gradlew testDebugUnitTest ) || fail_hard "单测失败"

echo "== 设备检查 =="
$ADB devices | grep -q "$DEVICE" || fail_hard "设备 $DEVICE 不在线（adb devices 为空），真机判据无法采集"
# ---------------------------------------------------------------- ①.5 反向校验
# 单测先跑绿（阈值被调大时 TearModelTest 会红，那是另一回事），再改常量做设备侧反向校验。
if (( REVERSE )); then
  echo "== 反向校验：TEAR_SPEED_SOFT_PX_PER_MS 调大 10 倍，快划必须一次都不许断 =="
  python3 - "$TEAR_CONST_FILE" <<'PY'
import re, sys
path = sys.argv[1]
text = open(path).read()
new = re.sub(r'const val TEAR_SPEED_SOFT_PX_PER_MS = [0-9.]+f',
             'const val TEAR_SPEED_SOFT_PX_PER_MS = 26.0f', text)
assert new != text, "没找到 TEAR_SPEED_SOFT_PX_PER_MS"
open(path, 'w').write(new)
PY
  ( cd "$ROOT" && ./gradlew assembleDebug -q ) || { restore_tear_const; exit 1; }
  $ADB -s "$DEVICE" install -r "$ROOT/app/build/outputs/apk/debug/app-debug.apk" > /dev/null
  adb_shell am force-stop $PKG
  $ADB -s "$DEVICE" logcat -c
  adb_shell am start -n $ACT > /dev/null
  sleep 4
  for i in {1..8}; do
    adb_shell input swipe $X0 900 $((X0 + LEN)) 900 $FAST_DUR
    sleep 0.2
  done
  sleep 1
  TEARS=$(log_dump | grep -c "tear=1 pieces=2")
  # 无论结果如何都先还原源码并重新装机，避免把一个「阈值被调大」的包装在机器上
  restore_tear_const
  ( cd "$ROOT" && ./gradlew assembleDebug -q > /dev/null 2>&1 )
  $ADB -s "$DEVICE" install -r "$ROOT/app/build/outputs/apk/debug/app-debug.apk" > /dev/null 2>&1
  echo "   阈值 ×10 之后快划 tear=1 次数 = $TEARS"
  if (( TEARS == 0 )); then
    echo "反向校验 PASS：判据确实不是摆设（阈值一改就再也断不了）"
    exit 0
  fi
  echo "反向校验 FAIL：阈值调大 10 倍仍然断皮 $TEARS 次" >&2
  exit 1
fi

# ---------------------------------------------------------------- ② 装机启动
echo "== ② 装机 + 启动 =="
( cd "$ROOT" && ./gradlew assembleDebug -q ) || fail_hard "assembleDebug 失败"
$ADB -s "$DEVICE" install -r "$ROOT/app/build/outputs/apk/debug/app-debug.apk" > /dev/null \
  || fail_hard "install 失败"
adb_shell input keyevent KEYCODE_WAKEUP > /dev/null
adb_shell wm dismiss-keyguard > /dev/null
adb_shell svc power stayon true > /dev/null
adb_shell cmd statusbar collapse > /dev/null 2>&1
# **每次跑都回到默认开关态**（sound=0 haptics=1）。不清的话上一趟留下的「静音+关震动」
# 会让 ⑦ 的两次点击把状态翻回有声态，`开关可切到「静音 + 关震动」` 就会假红。
adb_shell pm clear $PKG > /dev/null 2>&1
adb_shell am force-stop $PKG
$ADB -s "$DEVICE" logcat -c
adb_shell am start -n $ACT > /dev/null
sleep 4

# ---------------------------------------------------------------- ③ 完成协议（100% 口径）
# 产出 <prefix>.log（-v epoch）与 <prefix>.meta（SWIPES / ISSUED / COMPLETE_S / COVERAGE_MAX）。
# **每轮把日志追加出来**：logcat 环形缓冲在 input swipe 连发下十几秒就滚掉，攒到最后再 dump 会丢。
fresh_start() {
  adb_shell am force-stop $PKG
  # 清环形缓冲：不清的话下一段的日志会把上一段（已完成、coverage=1.0）的尾巴带进来，
  # 实测 climb 段就因此把「首笔→0.96」算成了 -43 秒（拿到的是上一段的 1.000）。
  $ADB -s "$DEVICE" logcat -c
  adb_shell am start -n $ACT > /dev/null
  sleep 4
}

run_complete_protocol() { # $1=产出前缀
  local prefix=$1
  fresh_start
  : > "$OUT/$prefix.log"
  local -a EP dx
  local n=0 round=0 x y seg pair
  while (( n < COMPLETE_MAX )); do
    round=$((round + 1))
    for x in $COMPLETE_XS; do
      EP+=("$($ADB -s "$DEVICE" shell 'date +%s%3N' | tr -d '\r')")
      if (( round % 2 == 0 )); then
        adb_shell input swipe $x 2250 $x 1010 $COMPLETE_DUR
      else
        adb_shell input swipe $x 1010 $x 2250 $COMPLETE_DUR
      fi
      n=$((n + 1))
    done
    for seg in "470 1060 750 2220" "750 1060 470 2220" "470 2220 750 1060" "750 2220 470 1060"; do
      EP+=("$($ADB -s "$DEVICE" shell 'date +%s%3N' | tr -d '\r')")
      adb_shell input swipe ${=seg} $COMPLETE_DUR
      n=$((n + 1))
    done
    if (( round >= 1 )); then
      y=1000
      while (( y <= 2270 )); do
        for pair in "420 800" "800 420"; do
          dx=(${=pair})
          EP+=("$($ADB -s "$DEVICE" shell 'date +%s%3N' | tr -d '\r')")
          adb_shell input swipe $dx[1] $y $dx[2] $y $COMPLETE_DUR
          n=$((n + 1))
        done
        y=$((y + 150))
      done
    fi
    log_dump_epoch >> "$OUT/$prefix.log"
    grep -q 'advance=' "$OUT/$prefix.log" && break
  done
  awk '!seen[$0]++' "$OUT/$prefix.log" > "$OUT/$prefix.log.dedup" && mv "$OUT/$prefix.log.dedup" "$OUT/$prefix.log"
  python3 - "$OUT/$prefix.log" "${EP[@]}" "$COMPLETE_DUR" <<'PY' > "$OUT/$prefix.meta"
import re, sys

path, dur = sys.argv[1], sys.argv[-1]
epochs = [int(v) for v in sys.argv[2:-1]]
log = open(path, encoding="utf-8", errors="replace").read()
start_ms = epochs[0] - 2000 if epochs else 0
lines = []
for line in log.splitlines():
    t = re.match(r"^\s*([0-9]+\.[0-9]{3})", line)
    if t and float(t.group(1)) * 1000.0 >= start_ms:
        lines.append(line)
log = "\n".join(lines)
marks = re.findall(r"^\s*([0-9]+\.[0-9]{3})\s.*?(?:advance=|phase=ENTERING)", log, re.M)
advance_ms = int(round(float(marks[0]) * 1000)) if marks else None
swipes = len([e for e in epochs if e < advance_ms]) if advance_ms is not None else -1
cov = [float(v) for v in re.findall(r"coverage=([0-9.]+)", log)]
print("PROTOCOL=complete")
print("DUR=%s" % dur)
print("SWIPES=%d" % swipes)
print("ISSUED=%d" % len(epochs))
print("COMPLETE_S=%.2f" % ((advance_ms - epochs[0]) / 1000.0 if advance_ms is not None else -1.0))
print("COVERAGE_MAX=%.4f" % (max(cov) if cov else -1.0))
print("ADVANCE_EPOCH=%s" % advance_ms)
PY
  echo "   $prefix：$(grep -E '^(SWIPES|COMPLETE_S|COVERAGE_MAX)=' "$OUT/$prefix.meta" | tr '\n' ' ')"
}

# ---------------------------------------------------------------- ③b 固定横划爬升回归
run_climb_protocol() { # $1=产出前缀
  local prefix=$1
  fresh_start
  : > "$OUT/$prefix.log"
  local -a EP
  local pass=0 y step i
  step=$(( (ROW_Y_TO - ROW_Y_FROM) / (ROWS - 1) ))
  while (( pass < CLIMB_PASSES )); do
    y=$ROW_Y_FROM
    for i in {1..$ROWS}; do
      EP+=("$($ADB -s "$DEVICE" shell 'date +%s%3N' | tr -d '\r')")
      adb_shell input swipe $X0 $y $((X0 + LEN)) $y $DUR
      sleep 1
      y=$((y + step))
    done
    pass=$((pass + 1))
    log_dump_epoch >> "$OUT/$prefix.log"
  done
  awk '!seen[$0]++' "$OUT/$prefix.log" > "$OUT/$prefix.log.dedup" && mv "$OUT/$prefix.log.dedup" "$OUT/$prefix.log"
  python3 - "$OUT/$prefix.log" "${EP[@]}" <<'PY' > "$OUT/$prefix.meta"
import re, sys

path = sys.argv[1]
epochs = [int(v) for v in sys.argv[2:]]
log = open(path, encoding="utf-8", errors="replace").read()
rows = []
start_ms = epochs[0] - 2000 if epochs else 0
for line in log.splitlines():
    if "percent=" in line and "maskhist" not in line:
        m = re.search(r"coverage=([0-9.]+)", line)
        t = re.match(r"^\s*([0-9]+\.[0-9]{3})", line)
        if m and t and float(t.group(1)) * 1000.0 >= start_ms:
            rows.append((float(t.group(1)) * 1000.0, float(m.group(1))))
hit = next((t for t, c in rows if c >= 0.96), None)
print("PROTOCOL=climb")
print("SWIPES=%d" % len(epochs))
print("COV96_S=%.2f" % ((hit - epochs[0]) / 1000.0 if hit is not None and epochs else -1.0))
print("COV96_SWIPES=%d" % (len([e for e in epochs if e <= hit]) if hit is not None else -1))
print("COVERAGE_MAX=%.4f" % (max(c for _, c in rows) if rows else -1.0))
PY
  echo "   $prefix：$(grep -E '^(COV96_S|COVERAGE_MAX)=' "$OUT/$prefix.meta" | tr '\n' ' ')"
}

echo "== ③ 完成协议（100% 口径：竖/斜/横混合，按 advance= 停手）=="
adb_shell dumpsys gfxinfo $PKG reset > /dev/null 2>&1
run_complete_protocol complete
# 帧时间（就在刚削完的这种负载下取）
adb_shell dumpsys gfxinfo $PKG > "$OUT/gfxinfo.txt" 2>&1

echo "== ③b 固定横划爬升回归（ROWS=$ROWS DUR=$DUR GAP=1000 × $CLIMB_PASSES 遍）=="
run_climb_protocol climb

# ---------------------------------------------------------------- ④ 慢划 / ⑤ 快划
# 冷启动拿一根**干净**的胡萝卜：旧版接在「固定协议卡在 0.98」的胡萝卜后面直接划，
# 日志里 hit=0 gained=0 → 快划 8 次一条都不破（2026-12-24 实测）。
echo "== ④ 前冷启动（force-stop + start，拿一根干净的胡萝卜）=="
fresh_start

run_strokes() { # $1=duration  $2=输出文件
  $ADB -s "$DEVICE" logcat -c
  y=$ROW_Y_FROM
  step=$(( (ROW_Y_TO - ROW_Y_FROM) / 7 ))
  for i in {1..8}; do
    adb_shell input swipe $X0 $y $((X0 + LEN)) $y $1
    sleep 0.9
    y=$((y + step))
  done
  sleep 1
  log_dump > "$2"
}

echo "== ④ 8 次慢划（duration=$SLOW_DUR，期望零断裂）=="
run_strokes $SLOW_DUR "$OUT/slow.log"
echo "   tear=1 次数 = $(grep -c 'tear=1 pieces=2' "$OUT/slow.log")"

# integrate-blender-carrot：慢划 8 条已把整面削掉大半，快划再划同一根 hit=0 只剩 1 次断裂；
# 快划前同样冷启动拿干净胡萝卜（protocol 语义：断皮只看「快划本身」）。
fresh_start
echo "== ⑤ 8 次快划（duration=$FAST_DUR，期望每划都断）=="
# integrate-blender-carrot：快划必须「落指在柱身内」才命中（新资产下段窄到 x<410 时起手在轮廓外
# 的横划直接 hit=0）；改在最宽段（v≈0.12–0.28，y 1170..1350、x 430→790）打 4 行×2 轮，
# 同点第二遍靠自转（4×1.05s ≈ 84°）落在未削的新弧段上。实测 7–8 次断皮（≥6）。
$ADB -s "$DEVICE" logcat -c
for y in 1170 1230 1290 1350 1170 1230 1290 1350; do
  adb_shell input swipe 430 $y 790 $y $FAST_DUR
  sleep 0.9
done
sleep 1
log_dump > "$OUT/fast.log"
echo "   tear=1 次数 = $(grep -c 'tear=1 pieces=2' "$OUT/fast.log")"

# ---------------------------------------------------------------- ⑥ 结节区定点划
# **落点不再写死屏幕坐标**。上一版写死 `NODULE_Y=(984 1393 842 1713)` 并固定划 `x 600→620`，
# 实测 h 峰值只有 0.82，两个误差源都能算清：
#
# 1. **纵向**：那四个 y 是按 `z = 0`（轴线平面）投影算的，而手指要在**正面表面**（`z ≈ r`）
#    命中结节，透视下同高的表面点更靠屏幕外缘 —— 实测偏差 26.5 / 2.3 / 37.7 / 17.5 px。
#    换算成核函数：`dv/RADIUS_V = 0.55`（k=27）与 `0.78`（k=19，h 上限只有 0.19）。
#    日志里的 0.10 / 0.11 / 0.18 / 0.19 就是这两个结节的读数——**根本没打中**。
# 2. **横向 + 时刻**：整段划动只有一个补点（`steps = ceil(20/18) = 2` 但每段 MOVE 各自提交，
#    末尾段只有 1 个点），落在 `to` 点 x=620；而结节正面中心在投影里是 x≈598–622。
#    同时脚本读的是 `spin=` 的**最后一条 500ms 日志**（最多 10° 陈旧 = 半个结节宽），
#    再固定减 0.30s 猜 `input` 的启动延迟 —— 实测该延迟 108–173ms，猜错就是 0.3–3°。
#
# 正确做法（本段实现）：`u / vTex` → 相机投影反算屏幕点（含 `bend(v)` 的横向偏移与
# `z = r − bend·sinφ` 的深度），并**用设备自己的时钟等到旋转角对准目标值再划**：
# 状态日志的 `(epoch, spin)` 建立 `spin(t) = spin₀ + 20°/s·(t − epoch)`，目标时刻由
# `date +%s%3N` 在**同一个 shell 里**忙等到点再执行 `input swipe`（主机→设备的往返延迟因此不进误差）。
# `input` 自身的启动延迟用「前后两次 `date`」实测出来，作为下一笔的提前量（首笔用 165ms 起步）。
#
# 实测（本项目 344e9023）：同一批 8 笔的 h = 0.84 / 0.89 / 0.89 / **0.90** / 0.89 / 0.87 / 0.86 / 0.83，
# 即 0.90 = `NODULE_HARDNESS_BASE + NODULE_HARDNESS_PEAK` —— 打中中心时能读到满值。
echo "== ⑥ 结节区定点划（按 u/vTex 反算屏幕点 + 等到旋转角对准再划）=="
$ADB -s "$DEVICE" logcat -c
VIEWPORT=$(adb_shell wm size | sed -n 's/.*: \([0-9]*\)x\([0-9]*\).*/\1 \2/p' | tail -1)
VIEWPORT=${VIEWPORT:-1220 2712}
# zsh 的 ${VAR%% *} 在含多个空格/换行时不可靠（实测会把 "1220 2712" 整体当一个参数传下去，
# 导致 Python 侧 float() 抛 ValueError、下游全部读到 -1 哨兵值）。改用 awk 显式取字段。
VW=$(printf '%s' "$VIEWPORT" | awk '{print $1}')
VH=$(printf '%s' "$VIEWPORT" | awk '{print $2}')
if ! [[ "$VW" =~ ^[0-9]+$ && "$VH" =~ ^[0-9]+$ ]]; then
  echo "!! 屏幕尺寸解析失败：wm size 原始输出 = [$VIEWPORT]" >&2
  echo "!! 期望形如 'Physical size: 1220x2712'，请检查 adb 连接后重跑" >&2
  exit 2
fi
python3 - "$ADB" "$DEVICE" "$PKG" "$ACT" "$VW" "$VH" "$NODULE_LOOPS" "${NODULE_J[@]}" "${NODULE_K[@]}" <<'PY'
import math, re, subprocess, sys, time

adb, device, pkg, act = sys.argv[1:5]
vw, vh = float(sys.argv[5]), float(sys.argv[6])
loops = int(sys.argv[7])
js = [int(v) for v in sys.argv[8:12]]
ks = [int(v) for v in sys.argv[12:16]]

# ---- 与 CarrotCamera / CarrotGeometry / PeelTuning 逐字对应的常量（只读拷贝，不参与实现） ----
FOV_HALF = math.radians(17.5)
F = 1.0 / math.tan(FOV_HALF)
ASPECT = vw / vh
# integrate-blender-carrot：新资产从 carrot_mesh.bin 解析表读出的尺寸与 12 点半径/偏弯
# （顶点只落在这套格点上；uv.y=0 在尾尖、1 在顶端，柱身带 [0.03, 0.97]）
HALF_LEN, LENGTH = 3.10, 6.20
HALF_EXT = 6.0765          # 含缨顶
BOTTOM_EXT = 3.22
FRAME_HALF = (HALF_EXT + BOTTOM_EXT) / 2.0
LOOK_AT = 1.4283
DIST = (FRAME_HALF / 0.70) / math.tan(FOV_HALF)
CAP_UV, RINGS, SEGMENTS = 0.03, 96, 96
TV = (0.0, 0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9, 0.95, 1.0)
TR = (0.8054, 0.9561, 0.9980, 0.9712, 0.9175, 0.8373, 0.7308, 0.6048, 0.4410, 0.2581, 0.1658, 0.0683)
TB = (0.0161, 0.0057, -0.0046, -0.0136, -0.0198, -0.0226, -0.0218, -0.0176, -0.0102, -0.0009, 0.0037, 0.0084)


def _lerp(tab, v):
    v = min(max(v, 0.0), 1.0)
    for i in range(1, len(TV)):
        if v <= TV[i]:
            t = (v - TV[i - 1]) / (TV[i] - TV[i - 1])
            return tab[i - 1] + (tab[i] - tab[i - 1]) * t
    return tab[-1]
RATE = 20.0          # OMEGA_IDLE_DEG_PER_SEC
STEP_PX, SWIPE_DUR = 20, 100
START_SLACK = 165    # `input` 启动 + 手势时长的首笔估值（ms），之后按实测自适应


def profile(v):
    return _lerp(TR, v)


def nodule(j, k):
    u = j / float(SEGMENTS)
    vtex = CAP_UV + k / float(RINGS) * (1 - 2 * CAP_UV)
    # 新资产 uv.y：0.03→顶端(v=0)、0.97→尾尖(v=1)，方向与旧网格相反
    v = (1.0 - CAP_UV - vtex) / (1 - 2 * CAP_UV)
    r = profile(v)
    bend = _lerp(TB, v)
    phi = (u * 360.0 - 90.0) % 360.0      # 该结节转到「正对镜头」时的 spin
    rad = math.radians(phi)
    xw = bend * math.cos(rad)             # 正面表面点的世界 x
    zw = r - bend * math.sin(rad)         # 正面表面点的世界 z（≈ r）
    yl = HALF_LEN - v * LENGTH
    ndc_y = F * (yl - LOOK_AT) / (DIST - zw)
    ndc_x = (F / ASPECT) * xw / (DIST - zw)
    return dict(u=u, phi=phi,
                px=int(round((ndc_x + 1) * 0.5 * vw)),
                py=int(round((1 - ndc_y) * 0.5 * vh)))


def shell(cmd):
    return subprocess.run([adb, "-s", device, "shell", cmd],
                          capture_output=True, text=True).stdout


STATE = re.compile(r"^\s*([0-9]+)\.([0-9]{3})\s.*coverage=[0-9.]+.*?spin=([0-9.]+)"
                   r".*?\bh=([0-9.]+).*\bt=([0-9]+)")


def states():
    out = subprocess.run([adb, "-s", device, "logcat", "-d", "-v", "epoch", "-s", "PEEL"],
                         capture_output=True, text=True).stdout
    found = []
    for line in out.splitlines():
        m = STATE.search(line)
        if m:
            found.append(dict(epoch=int(m.group(1)) * 1000 + int(m.group(2)),
                              spin=float(m.group(3)), h=float(m.group(4))))
    return found


shell("am force-stop " + pkg)
subprocess.run([adb, "-s", device, "logcat", "-c"], capture_output=True)
shell("am start -n " + act)
time.sleep(4)

targets = [nodule(j, k) for j, k in zip(js, ks)]
for t in targets:
    print("   结节 u=%.5f 目标 spin=%6.2f° 屏幕点=(%d,%d)" % (t["u"], t["phi"], t["px"], t["py"]))

slack = START_SLACK
for loop in range(loops):
    for t in targets:
        history = states()
        if not history:
            time.sleep(0.6)
            continue
        anchor = history[-1]
        now = int(shell("date +%s%3N").strip())
        phase = (anchor["spin"] + RATE * 0.001 * (now - anchor["epoch"])) % 360.0
        delta = ((t["phi"] - phase) % 360.0) / RATE * 1000.0
        target = now + delta
        while target - now < 1200:                 # 留出发命令的余量；不够就等下一圈
            target += 360.0 / RATE * 1000.0
        touch = int(round(target - slack))
        cmd = ("T=%d; while :; do n=$(date +%%s%%3N); if [ $((T-n)) -le 0 ]; then break; fi; done; "
               "date +%%s%%3N; input swipe %d %d %d %d %d; date +%%s%%3N"
               % (touch, t["px"] - STEP_PX, t["py"], t["px"], t["py"], SWIPE_DUR))
        out = shell(cmd)
        stamps = [int(x) for x in re.findall(r"^(\d{13})$", out, re.M)]
        if len(stamps) >= 2:
            slack = 0.5 * slack + 0.5 * (stamps[1] - stamps[0])   # 下一笔的提前量按实测跟
        time.sleep(0.6)
        after = states()
        h = after[-1]["h"] if after else -1.0
        print("   第 %d 轮 u=%.5f 提前量 %3dms 实测 %dms → h=%.2f"
              % (loop + 1, t["u"], slack,
                 (stamps[1] - stamps[0]) if len(stamps) >= 2 else -1, h))
PY
log_dump > "$OUT/nodule.log"
echo "   h 峰值 = $(grep -oE '\bh=[0-9.]+' "$OUT/nodule.log" | cut -d= -f2 | sort -rn | head -1)"

# ---------------------------------------------------------------- ⑦ 开关点击
# HUD 的两行开关在右上角：由 MainActivity 的 40dp 顶边距 + 各行高度推出 y，
# 由 14dp 右边距 + 半个开关宽度推出 x。脚本开头 `pm clear` 过，所以起点一定是默认态
# （sound=0 haptics=1），两次点击后必然得到 `settings sound=1 haptics=0`。
echo "== ⑦ 点击两个开关 =="
$ADB -s "$DEVICE" logcat -c
DENSITY=$(adb_shell wm density | sed -n 's/.*Physical density: \([0-9]*\).*/\1/p')
DENSITY=${DENSITY:-480}
python3 - "$ADB" "$DEVICE" "$DENSITY" "$VW" <<'PY'
import subprocess, sys, time
adb, device, density, width = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4])
scale = density / 160.0
# HUD：topMargin 40dp / rightMargin 14dp；两个开关距 HUD 顶 ≈170dp 与 ≈206dp（行高实测算得）
x = int(width - (14 + 45) * scale)
y_sound = int((40 + 130) * scale)
y_haptics = int((40 + 166) * scale)
for y in (y_sound, y_haptics):
    subprocess.run([adb, "-s", device, "shell", "input", "tap", str(x), str(y)],
                   capture_output=True, text=True)
    time.sleep(0.6)
PY
sleep 0.5
log_dump > "$OUT/gate.log"
echo "   settings 行：$(grep -c 'settings sound=' "$OUT/gate.log")"

# ---------------------------------------------------------------- ⑦b 静音 + 关震动下的固定协议
# 3.7 要求「两种开关状态各跑一次固定协议」。上一步已经把开关切到「静音 + 关震动」，
# 重启后设置从 SharedPreferences 读回，于是这一趟就是静音态。
echo "== ⑦b 静音+关震动下的完成协议（3.7）=="
run_complete_protocol complete_muted

# ---------------------------------------------------------------- ⑨ 判据
echo "== ⑨ 判据（tools/feelcheck.py）=="
python3 "$ROOT/tools/feelcheck.py" --dir "$OUT"
RC=$?
echo "采集目录：$OUT"
exit $RC
