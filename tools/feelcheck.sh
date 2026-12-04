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
# ============================ 固定协议（钉死，不许改一处） ============================
#
#   ROWS=6      一遍 = 6 条横向划动，y 均匀落在 620..2020
#   LEN=470px   每条划动水平长度（x 400 → 870；胡萝卜轮廓约 314..906，两端各留 ~86px 不蹭轮廓）
#   DUR=150ms   每条划动的 duration ≈ 3.1 px/ms —— **高于软处断皮阈值 2.6**，所以会断皮
#   GAP=1000ms  相邻两条划动之间的停顿（spec 的「6 行稀疏划动」就是这套节奏）
#   X0=400      划动起点 x
#
#   **停手条件 = 日志里出现 `advance=`（换根真的发生了），不是「轮询到 coverage ≥0.96」。**
#   后者是上一版的停手条件，实测它永远停不下来：覆盖率到 0.96 的那一帧引擎立刻自动换根、
#   把 coverage 清零，下一次轮询读到的已经是 0.000，于是循环继续削第二根。真机实测
#   48 条 / 71.1s、`complete.log` 里两处 `0.96x → 0.000`、`COVERAGE_COMPLETE` 5 次 ——
#   **量的是两根**。改成按 `advance=` 停手，并按日志时间戳把「第几条划动达标」切出来：
#   实测一根 **21 条 / 首笔→达标 26.3s**（spec 区间 20–28 遍 / 24–32s）。
#
# ------------------------------ 真人节奏协议（协议无关性交叉校验） ------------------------------
#
#   GAP=200ms：同一套 ROWS/LEN/DUR，只把相邻划动的停顿从 1.0s 缩到 0.2s（「真人不会划一条等一秒」）。
#   两次实测各一遍：条数 **26 / 26 / 26**（GAP=200）对 **21 / 21**（GAP=1000），都在 20–28。
#   两条协议只差「相邻划动之间转过多少度」（20°/s ×1.0s = 20° vs ×0.2s = 4°），
#   所以**条数必须同量纲**；耗时只对固定协议判（spec 的 24–32s 是绑在固定协议上的），
#   真人节奏那一趟的耗时只打印作参考。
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

ROWS=6
LEN=470
DUR=150
GAP_CANON=1000
GAP_REAL=200
X0=400
ROW_Y_FROM=620
ROW_Y_TO=2020
MAX_SWIPES=42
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

# ---------------------------------------------------------------- ③ 固定协议
# 跑一趟固定协议，**按 `advance=` 停手**，条数/耗时按日志时间戳切分（见脚本头的证据）。
# 产出 <prefix>.log（-v epoch，判据要按时间戳归属划动）与 <prefix>.meta。
#
# **每过一遍就把日志追加出来**：logcat 的环形缓冲在「`input swipe` 连发」这种负载下
# 会在大约 13 秒内滚掉（实测：一趟 42 条的日志只剩尾部 27 行，`advance=` 那一行正好被滚掉，
# 于是判据既看不到换根、也数不出条数）。所以不攒到最后再 dump，而是每遍追加、末尾去重。
run_protocol() { # $1=GAP(ms)  $2=产出前缀
  local gap=$1 prefix=$2
  local gapsec
  gapsec=$(python3 -c "print('%.3f' % ($gap / 1000.0))")
  adb_shell am force-stop $PKG
  $ADB -s "$DEVICE" logcat -c
  adb_shell am start -n $ACT > /dev/null
  sleep 4
  : > "$OUT/$prefix.log"
  local -a EP
  local n=0 y step i
  step=$(( (ROW_Y_TO - ROW_Y_FROM) / (ROWS - 1) ))
  while (( n < MAX_SWIPES )); do
    y=$ROW_Y_FROM
    for i in {1..$ROWS}; do
      # 划动前在设备上取一次时钟：判据靠它把「第几条」与日志里的 `advance=` 对上
      EP+=("$($ADB -s "$DEVICE" shell 'date +%s%3N' | tr -d '\r')")
      adb_shell input swipe $X0 $y $((X0 + LEN)) $y $DUR
      n=$((n + 1))
      sleep $gapsec
      y=$((y + step))
    done
    log_dump_epoch >> "$OUT/$prefix.log"
    grep -q 'advance=' "$OUT/$prefix.log" && break
  done
  log_dump_epoch >> "$OUT/$prefix.log"
  awk '!seen[$0]++' "$OUT/$prefix.log" > "$OUT/$prefix.log.dedup" \
    && mv "$OUT/$prefix.log.dedup" "$OUT/$prefix.log"
  python3 - "$OUT/$prefix.log" "$gap" "$ROWS" "$LEN" "$DUR" "${EP[@]}" <<'PY' > "$OUT/$prefix.meta"
import re, sys

path, gap, rows, length, dur = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4], sys.argv[5]
epochs = [int(v) for v in sys.argv[6:]]
log = open(path, encoding="utf-8", errors="replace").read()

# 换根那一刻的日志时间戳：`advance=auto|manual` 与 `phase=ENTERING` 都在换根的首/尾帧打，
# 取最早的那条即可。达标的是它**之前**最后一条划动。
marks = re.findall(r"^\s*([0-9]+\.[0-9]{3})\s.*?(?:advance=|phase=ENTERING)", log, re.M)
advance_ms = int(round(float(marks[0]) * 1000)) if marks else None

if epochs and advance_ms is not None:
    swipes = len([e for e in epochs if e < advance_ms])
    complete = (advance_ms - epochs[0]) / 1000.0
else:
    swipes = -1
    complete = -1.0
wall = (epochs[-1] - epochs[0]) / 1000.0 if len(epochs) > 1 else -1.0
cadence = wall / (len(epochs) - 1) if len(epochs) > 1 else -1.0

print("ROWS=%s" % rows)
print("LEN=%s" % length)
print("DUR=%s" % dur)
print("GAP=%s" % gap)
print("SWIPES=%d" % swipes)
print("ISSUED=%d" % len(epochs))
print("COMPLETE_S=%.2f" % complete)
print("WALL_S=%.2f" % wall)
print("CADENCE=%.3f" % cadence)
print("ADVANCE_EPOCH=%s" % advance_ms)
PY
  echo "   $prefix：$(grep -E '^(SWIPES|COMPLETE_S|CADENCE)=' "$OUT/$prefix.meta" | tr '\n' ' ')"
}

echo "== ③ 固定协议（ROWS=$ROWS LEN=$LEN DUR=$DUR GAP=$GAP_CANON，按 advance= 停手）=="
adb_shell dumpsys gfxinfo $PKG reset > /dev/null 2>&1
run_protocol $GAP_CANON complete
# 帧时间（就在刚削完的这个负载下取）
adb_shell dumpsys gfxinfo $PKG > "$OUT/gfxinfo.txt" 2>&1

echo "== ③b 真人节奏协议（同一套 ROWS/LEN/DUR，GAP=$GAP_REAL，只用来对条数）=="
run_protocol $GAP_REAL complete_fast

# ---------------------------------------------------------------- ④ 慢划 / ⑤ 快划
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

echo "== ⑤ 8 次快划（duration=$FAST_DUR，期望每划都断）=="
run_strokes $FAST_DUR "$OUT/fast.log"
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
HALF_LEN, LENGTH = 2.88, 5.76
HALF_EXT = 2.88 + 0.33
BOTTOM_EXT = 2.88 + 0.32
FRAME_HALF = (HALF_EXT + BOTTOM_EXT) / 2.0
LOOK_AT = (HALF_EXT - BOTTOM_EXT) / 2.0
DIST = (FRAME_HALF / 0.70) / math.tan(FOV_HALF)
CAP_UV, RINGS, SEGMENTS = 0.03, 96, 96
RATE = 20.0          # OMEGA_IDLE_DEG_PER_SEC
STEP_PX, SWIPE_DUR = 20, 100
START_SLACK = 165    # `input` 启动 + 手势时长的首笔估值（ms），之后按实测自适应


def profile(v):
    sv, sp, sg, minp, tw, tp, tpt = 0.16, 0.80, 0.75, 0.32, 0.95, 1.75, 2.80
    v = min(max(v, 0.0), 1.0)
    if v <= sv:
        t = v / sv
        return sp + (1 - sp) * (t * t * (3 - 2 * t)) ** sg
    t = (v - sv) / (1 - sv)
    return 1 - (1 - minp) * (tw * t ** tp + (1 - tw) * t ** tpt)


def nodule(j, k):
    u = j / float(SEGMENTS)
    vtex = CAP_UV + k / float(RINGS) * (1 - 2 * CAP_UV)
    v = (vtex - CAP_UV) / (1 - 2 * CAP_UV)
    r = profile(v)
    bend = -math.sin(math.pi * v) * 0.06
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
echo "== ⑦b 静音+关震动下的固定协议（3.7）=="
run_protocol $GAP_CANON complete_muted

# ---------------------------------------------------------------- ⑨ 判据
echo "== ⑨ 判据（tools/feelcheck.py）=="
python3 "$ROOT/tools/feelcheck.py" --dir "$OUT"
RC=$?
echo "采集目录：$OUT"
exit $RC
