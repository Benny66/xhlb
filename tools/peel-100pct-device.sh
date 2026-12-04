#!/bin/bash
# 真机验收：从 0% 划到「精确 100%」需要多少刀，并在完成的瞬间抓一张图。
#
# 用法: ./peel-100pct-device.sh [最多刀数] [截图输出路径]
# 前置: 应用已在前台、当前一根是干净的（HUD「削皮 0%」；不是就先点一次「换一根」）。
# 判据: 引擎只在 coverage == 184320/184320 时才 latch（COVERAGE_COMPLETE = 1.0），
#       所以 logcat 出现 `advance=auto` 就等于「真的削到 100%」；同时会打印
#       `maskhist ... [0.50,1]=184320`，那 184320 是全部侧面带 texel。
#
# 协议（为什么不是单纯竖划）：实测只用单一方向、固定 x 的竖划会卡在 0.996–0.998 永不到
# 100% —— 最后几百个 texel 只在笔刷外缘被扫到。所以每 10 刀一轮：6 刀全程竖划（x=400..800）
# + 4 刀斜划；走满 8 轮（80 刀，约 99.9%）之后再补横划把最后那一点点盖掉。
set -u
SERIAL="${SERIAL:-344e9023}"
MAX="${1:-200}"
SHOT="${2:-/tmp/peel-100.png}"
XS=(400 480 560 640 720 800)

adb -s "$SERIAL" logcat -c
n=0
advanced() { adb -s "$SERIAL" logcat -d -s PEEL 2>/dev/null | grep -q 'advance=auto'; }

shot() {
  adb -s "$SERIAL" shell screencap -p /sdcard/peel100.png
  adb -s "$SERIAL" pull /sdcard/peel100.png "$SHOT" >/dev/null
  echo "REACHED_100 刀=$n shot=$SHOT"
}

while [ "$n" -lt "$MAX" ]; do
  # ---- 阶段 1：每 10 刀 = 6 竖划 + 4 斜划 ----
  for i in "${!XS[@]}"; do
    x="${XS[$i]}"
    if [ $(( n / 10 % 2 )) -eq 0 ]; then
      adb -s "$SERIAL" shell input swipe "$x" 470 "$x" 2240 230
    else
      adb -s "$SERIAL" shell input swipe "$x" 2240 "$x" 470 230
    fi
    n=$((n + 1))
    if advanced; then shot; exit 0; fi
  done
  adb -s "$SERIAL" shell input swipe 380 520 880 2180 240
  adb -s "$SERIAL" shell input swipe 880 520 380 2180 240
  adb -s "$SERIAL" shell input swipe 380 2180 880 520 240
  adb -s "$SERIAL" shell input swipe 880 2180 380 520 240
  n=$((n + 4))
  cov=$(adb -s "$SERIAL" logcat -d -s PEEL 2>/dev/null | grep -o 'coverage=[0-9.]*' | tail -1)
  echo "刀=$n ${cov:-coverage=?}"
  if advanced; then shot; exit 0; fi

  # ---- 阶段 2：走满 80 刀后改横划收尾 ----
  if [ "$n" -ge 80 ]; then
    y=520
    while [ "$y" -le 2200 ]; do
      adb -s "$SERIAL" shell input swipe 380 "$y" 880 "$y" 230
      adb -s "$SERIAL" shell input swipe 880 "$y" 380 "$y" 230
      n=$((n + 2))
      y=$((y + 168))
      if advanced; then shot; exit 0; fi
    done
  fi
done

echo "NOT_REACHED 刀=$n"
adb -s "$SERIAL" logcat -d -s PEEL 2>/dev/null | grep -E 'advance=auto|maskhist' | tail -2
exit 1
