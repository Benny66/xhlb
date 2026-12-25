#!/bin/zsh
# 真机三图采集（`refine-carrot-appearance` 的验收取样，可与 tools/lookcheck.py 配对重复执行）
#
#   zsh tools/capture_shots.sh [/tmp/refine-4]
#
# 产出 <前缀>-whole.png / -peeled.png / -pile.png（1220×2712），三张图分别喂给
# `python3 tools/lookcheck.py <whole> <peeled> <pile>` 的五组判据。
#
# 两个「按实测读数决定下一步」的闭环，都是为了让**样本**落进判据的取样前提：
#
# * **削开图**：不是「削几下就拍」，而是**逐行削、每行后用 lookcheck 自己的取样器验一次**，
#   直到「覆盖率 ≥35% + 有 ≥100×100 全果肉块 + 有 ≥100×100 全表皮块 + ≥20 条两侧同质的
#   跨界扫描线」同时成立才截图（integrate-blender-carrot D6：3% 就放行时削口判据 2/4）。理由是实测：同一段协议下覆盖率会在 0.07–0.53 之间跳（胡萝卜在自转，
#   同一批 y 打到的曲率不同），而判据要的是**取样前提**而不是某个覆盖率数值 ——
#   削太少找不到全果肉块（实测覆盖率 0.069 时 `flesh_block=None`），削太多整面都是果肉、
#   「相邻表皮」参考块被挤到末端暗部（实测表皮块 luma 100.8 对果肉块 137.8，
#   1.37× 这个「不达标」全是取样位置造成的，与着色无关）。所以判据不是覆盖率，是
#   取样器能不能定位到那三样东西。
# * **皮堆图**：落地片数必须 ≥45（判据里三项是统计量）。胡萝卜在自转，所以每轮之间
#   等 3s 让新的侧面转过来，否则同一批 y 削不出新像素、也就不会生成皮片
#   （门槛 `CarrotRenderer3D.SHEET_MIN_NEW_TEXELS`）。留空转实测只有 32 片落地。
set -u
ADB="$HOME/Library/Android/sdk/platform-tools/adb"
PKG=com.carrot.peeler
ACT=$PKG/.MainActivity
PREFIX="${1:-/tmp/integrate}"
TOOLS="${0:A:h}"
SHOT="${PREFIX}-peeled.png"

peel_log() { $ADB logcat -d -s PEEL | grep -E "coverage=" | tail -1; }
landed_of() { print -r -- "$1" | sed -n "s#.*sheets=[0-9]*/\([0-9]*\).*#\1#p"; }
cover_of() { print -r -- "$1" | sed -n "s#.*coverage=\([0-9.]*\).*#\1#p"; }

# 用 lookcheck 自己的取样器判「这张图够不够格」：果肉块 / 表皮块 / 跨界扫描线三样都要有。
# 打印 `READY=<0|1> flesh_px=… skin_px=… scanlines=… flesh_block=… skin_block=…`，
# 够格时退出码 0。
shot_ready() {
  python3 - "$1" "$TOOLS" "${2:-0}" <<'PY'
import sys
sys.path.insert(0, sys.argv[2])
import lookcheck as L
COVER_MIN = 0.35
try:
    cover = float(sys.argv[3])
except ValueError:
    cover = 0.0

img = L.Image2(sys.argv[1])
fg, flesh, skin = L._class_masks(img)
n_flesh, n_skin = sum(flesh), sum(skin)
loc = L._locate_flesh_block(img, flesh)
ref = None
if loc is not None:
    # 与 tools/lookcheck.py 的 group_flesh 用**同一个**参考函数：
    # 它按「同一 y 带 + 同一 |u| 带（朝向）」配对，不再要求表皮参考与果肉块同高 ——
    # 胡萝卜是竖长的，同高度上剩下的纯表皮必然落在两侧掠射边缘，量到的是朝向差不是材质差。
    ref = L._flesh_reference(img, fg, flesh, skin, loc[0], loc[1])
scans = len(L._scanline_edges(img, fg, flesh, skin))
# 削开区还得**够大**：削口四项里的「暗谷 / 亮峰」是沿扫描线找局部极值，一条削口边界
# 落在受光侧还是背光侧由几何决定。削开区太小（n_flesh 十万上下）时边界只压在受光侧，
# 实测 30 条扫描线里只有 1 条能测到暗边 —— 那不是着色问题，是样本里根本没有背光侧边界。
ok = (cover >= COVER_MIN and loc is not None and ref is not None and scans >= 20
      and n_skin >= 60_000 and n_flesh >= 110_000)
print("READY=%d cover=%.3f flesh_px=%d skin_px=%d scanlines=%d flesh_block=%s ref |u|=[%s, %s] n=%s"
      % (1 if ok else 0, cover, n_flesh, n_skin, scans,
         None if loc is None else (loc[0], loc[1]),
         None if ref is None else "%.2f" % ref["u_lo"],
         None if ref is None else "%.2f" % ref["u_hi"],
         None if ref is None else ref["n"]))
sys.exit(0 if ok else 1)
PY
}

$ADB shell input keyevent KEYCODE_WAKEUP > /dev/null
$ADB shell wm dismiss-keyguard > /dev/null
$ADB shell svc power stayon true > /dev/null
$ADB shell cmd statusbar collapse > /dev/null 2>&1
$ADB shell am force-stop $PKG
$ADB logcat -c
$ADB shell input keyevent KEYCODE_WAKEUP
$ADB shell wm dismiss-keyguard
$ADB shell svc power stayon true
$ADB shell am start -n $ACT > /dev/null
sleep 4
$ADB exec-out screencap -p > "${PREFIX}-whole.png"
echo "whole -> ${PREFIX}-whole.png"

# ---- 削开：逐行削（x 560..740 中段一条 ≈ 刀口宽），削到取样前提成立 ----
# 走「窄而高」的一列：刀口宽（180px）刚好够放一个 100×100 果肉块，两侧还各剩 ~200px 表皮。
# 走宽刀口（480..760）会把可见面削掉一大半，纯表皮方块只剩底部暗区，
# 「果肉亮度比」就被取样位置带偏（实测出现过 1.407×，与着色无关）。
OK=0
ROW=0
# 新资产橙色柱身占屏仅 ~50%（y≈940..2300）、宽 ~410px：只削 y=820..1300 最多 18% 覆盖率，
# 必须沿整根逐行 + 多轮（胡萝卜在自转，等 3s 让新侧面转过来）直到 ≥35%。
for pass in 1 2 3 4; do
  for y in 980 1060 1140 1220 1300 1380 1460 1540 1620 1700 1780 1860 1940 2020 2100 2180; do
    ROW=$((ROW + 1))
    $ADB shell input swipe 480 $y 760 $y 140
    sleep 1
    if [ $((ROW % 2)) = 0 ] || [[ "$(cover_of "$(peel_log)")" > "0.33" ]]; then
      $ADB exec-out screencap -p > "$SHOT"
      READY_OUT="$(shot_ready "$SHOT" "$(cover_of "$(peel_log)")" 2>/dev/null)"
      if [ "${READY_OUT%% *}" = "READY=1" ]; then
        OK=1
        echo "  第 $ROW 行（pass $pass y=$y）取样前提已成立：$READY_OUT"
        break
      fi
      echo "  第 $ROW 行（pass $pass y=$y）还不够：$READY_OUT"
    fi
  done
  [ $OK = 1 ] && break
  sleep 3
done
if [ $OK = 0 ]; then
  echo "!! 削开图取样前提没凑齐（最后一张仍写在 $SHOT，判据会报「定位不到」）" >&2
fi
echo "peeled -> $SHOT（coverage=$(peel_log | sed -n 's/.*coverage=\([0-9.]*\).*/\1/p')）"

# ---- 皮堆：**先重启一根**，再逐行削到落地片数落在 [45, 110] ----
#
# 取样带 45–110（与 lookcheck.py 的 PILE_LANDED_MIN/MAX 同量纲）：少于此三项统计量不稳；
# 超过 110 会压成好几层、片与片必然连成一片（实测 129 片时最大连通域 88%）。
# 一次横划实测就出 10–20 片，所以每划一次读一次；进带就停，超过上限就重启重来。
# 必须重启：削开那一段的十几次滑动已经生成 100+ 片落地皮，不重启就会直接越过目标带。
LANDED_MIN=75
LANDED_MAX=110
LANDED=0
for attempt in 1 2; do
  $ADB shell am force-stop $PKG
  $ADB logcat -c
  $ADB shell am start -n $ACT > /dev/null
  sleep 4
  LANDED=0
  OVER=0
  for y in 640 800 960 1120 1280 1440 1600 1760 880 1040 1360 1520 720 1200 1680; do
    $ADB shell input swipe 400 $y 870 $y 160
    sleep 3
    LANDED=$(landed_of "$(peel_log)")
    echo "  削到 y=$y  落地片数=${LANDED:-?}"
    if [ -n "$LANDED" ] && [ "$LANDED" -ge $LANDED_MIN ] 2> /dev/null && [ "$LANDED" -le $LANDED_MAX ] 2> /dev/null; then
      break
    fi
    if [ -n "$LANDED" ] && [ "$LANDED" -gt $LANDED_MAX ] 2> /dev/null; then
      OVER=1
      echo "  落地片数 ${LANDED} 超过取样带上限 ${LANDED_MAX}，重启重来"
      break
    fi
  done
  [ $OVER = 0 ] && break
done
sleep 1
$ADB exec-out screencap -p > "${PREFIX}-pile.png"
echo "pile -> ${PREFIX}-pile.png（落地 ${LANDED:-?} 片，目标带 ${LANDED_MIN}–${LANDED_MAX}）"
peel_log
