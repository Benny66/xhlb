#!/usr/bin/env python3
"""手感冒烟判据（refine-peel-feel 3.6 / design D10，2026-12-24 按 100% 完成口径重定标 / design D0）。

输入是一个目录，由 `tools/feelcheck.sh` 采集：

    <dir>/complete.log        完成协议（竖/斜/横混合，声音+震动开）期间的 `adb logcat -v epoch -s PEEL`
    <dir>/complete.meta       那一段的自报读数（`SWIPES=` / `COMPLETE_S=` / `COVERAGE_MAX=` / …）
    <dir>/climb.log           固定 6 行横划爬升回归（GAP=1000 × 8 遍）的日志
    <dir>/climb.meta          同上（`COV96_S=` / `COV96_SWIPES=`）
    <dir>/complete_muted.*    「静音 + 关震动」下再跑一遍完成协议
    <dir>/slow.log            8 次慢划期间（冷启动后的干净胡萝卜）的日志
    <dir>/fast.log            8 次快划期间的日志
    <dir>/nodule.log          结节区定点划期间的日志
    <dir>/gfxinfo.txt         `adb shell dumpsys gfxinfo com.carrot.peeler`
    <dir>/gate.log            启动 + 开关点击期间的日志（判 `settings sound=… haptics=…`）

逐项打印 `PASS/FAIL <判据> 实测=… 期望=…`，全部通过退出码 0，否则 1。

`--selftest` 自己造样本验证判据既**不会误判**也**不是摆设**（每类判据都配一条必红的样本）。

------------------------------------- 口径来源（design D0） -------------------------------------

`fix-peel-completion-accuracy`（2026-12-04 归档）把 `COVERAGE_COMPLETE` 0.96→1.0、
`CELL_PEELED_THRESHOLD` 0.35→0.50。此后单一方向的 6 行横划协议最高只到 0.990–0.991
（真机 180 条实测），永远到不了 100%——那是 `peel-completion` 写明的「单一方向卡 99.x%
是正确行为」，不是死局。因此本脚本的判据改为：

- **完成**：混合「完成协议」（同 `tools/peel-100pct-device.sh`）到 `advance=` 出现：
  40–160 刀、耗时 20–120 秒（真机实测 64 / 64 / 102 刀、32 / 32 / 48 秒）；
- **爬升回归**：固定 6 行横划协议首笔到 `coverage ≥ 0.96` ≤45 秒（实测 35.9 秒）——
  这是「笔刷外缘放缓没有把削皮加速到失真」的守卫；
- **开关一致**：「静音 + 关震动」下同样 40–160 刀内到 100%，与有声态刀数差 ≤60 刀；
- 慢划 / 快划段在**冷启动后的干净胡萝卜**上跑（旧版接在卡在 0.98 的胡萝卜后面划，
  `gained = 0` → `tear = 0`，快划 8 次一条都不破）。
"""

import argparse
import os
import re
import sys
import tempfile

COVERAGE_RE = re.compile(r"coverage=([0-9.]+)")
TEAR1_RE = re.compile(r"tear=1 pieces=2")
TEAR0_RE = re.compile(r"tear=0 pieces=1")
HARDNESS_RE = re.compile(r"\bh=([0-9.]+)")
WINDOW_RE = re.compile(r"hapticMsWindow=([0-9]+)")
TIER_RE = re.compile(r"tier=([A-Z]+)")
SETTINGS_RE = re.compile(r"settings sound=([01]) haptics=([01])")
PERCENTILE_RE = re.compile(r"50th percentile:\s*(\d+)ms")

# `logState` 的 500ms 状态行：同时有 `coverage=` / `percent=` / ` t=`。
# 用它把同一条日志里的**另一种行**（`maskhist … coverage=1.0000`）挑出去。
STATE_LINE_RE = re.compile(r"coverage=([0-9.]+).*\bpercent=\d+.*\bt=\d+")

# ---- 判据阈值（全部来自 spec / design D0，不在脚本里另立一套口径） ----

REQUIRED_COVERAGE = 1.0           # COVERAGE_COMPLETE（100% 口径）
# integrate-blender-carrot 重标：新资产尾尖屏宽仅 ~28px，横划在细尾上的 u 采样稀疏，
# 最后 ~0.1% 要靠自转把尾侧别转到正面才盖住（最多多等一圈 18s）。实测 140 / 143 / 168 / 196 / 231 刀，
# 旧网格是 64 / 64 / 102（阈值上限 160），新上限 240。
SWIPE_MIN = 40
SWIPE_MAX = 240
TIME_MIN_S = 20.0                 # 完成协议耗时区间（实测 32 / 32 / 48）
TIME_MAX_S = 120.0
CLIMB_COV96_MAX_S = 65.0          # 固定 6 行横划：首笔 → coverage ≥0.96（integrate-blender-carrot 实测 60.8；旧网格 35.9）
MUTED_SWIPE_DELTA_MAX = 100       # 静音态与有声态刀数差（自转相位波动，新网格实测差 25–56）
FAST_TEAR_MIN = 6                 # 快划里「断成两片」的次数下限
SLOW_TEAR_MAX = 0                 # 慢划里不得出现断裂
HARDNESS_PEAK_MIN = 0.85          # 结节中心硬度下限
HAPTIC_WINDOW_MAX_MS = 200        # 1 秒窗口震动总时长上限
FRAME_P50_MAX_MS = 16.7           # 帧时间中位上限

# 换根归零的判据：从「已完成」掉到「几乎为零」。用它切出同根区间。
RESET_FROM = 0.90
RESET_TO = 0.05


class Report:
    def __init__(self):
        self.failed = 0
        self.lines = []

    def check(self, name, ok, actual, expected):
        status = "PASS" if ok else "FAIL"
        if not ok:
            self.failed += 1
        self.lines.append("%s %s 实测=%s 期望=%s" % (status, name, actual, expected))

    def emit(self):
        for line in self.lines:
            print(line)


def read(path):
    try:
        with open(path, "r", encoding="utf-8", errors="replace") as handle:
            return handle.read()
    except OSError:
        return ""


def read_meta(path):
    meta = {}
    for line in read(path).splitlines():
        if "=" in line:
            key, value = line.split("=", 1)
            meta[key.strip()] = value.strip()
    return meta


def state_coverages(text):
    """只从 500ms 状态行取 `coverage=`，**丢掉 `maskhist` 诊断行**。

    达标那一刻 `CarrotGlView.logMaskHistogram()` 会打一条 `maskhist band: … coverage=1.0000`
    （四位小数），与 `logState()` 的 `coverage=1.000`（三位小数）交错在同一份 logcat 里；
    不过滤就会把两位小数的精度差当成「回退」。真机样本见旧版说明（0.961 → 0.9609）。
    """
    return [float(v) for v in STATE_LINE_RE.findall(text)]


def root_segments(coverages):
    """按「真换根归零」切成同根区间（`1.000 → 0.000` 是换根，不是回退）。"""
    if not coverages:
        return []
    segments = [[coverages[0]]]
    for earlier, later in zip(coverages, coverages[1:]):
        if earlier >= RESET_FROM and later <= RESET_TO:
            segments.append([later])
        else:
            segments[-1].append(later)
    return segments


def monotone_within_roots(coverages):
    """每个同根区间内单调不减；换根断崖不算回退。返回 (ok, 说明)。"""
    segments = root_segments(coverages)
    if not segments:
        return False, "样本 0 个"
    for index, segment in enumerate(segments):
        for earlier, later in zip(segment, segment[1:]):
            if later + 1e-6 < earlier:
                return False, "根 %d 内 %.4f→%.4f" % (index, earlier, later)
    return True, "样本 %d 个 / 同根区间 %d 段" % (len(coverages), len(segments))


def judge(directory):
    report = Report()

    # 1. 完成协议（声音 + 震动开）：刀数 / 耗时 / 真的出现 `advance=`
    meta = read_meta(os.path.join(directory, "complete.meta"))
    elapsed = float(meta.get("COMPLETE_S", "-1"))
    swipes = int(meta.get("SWIPES", "-1"))
    complete_log = read(os.path.join(directory, "complete.log"))
    report.check(
        "完成协议到 100%（声音+震动开）",
        SWIPE_MIN <= swipes <= SWIPE_MAX
        and TIME_MIN_S <= elapsed <= TIME_MAX_S
        and "advance=" in complete_log,
        "%d 刀 / %.1fs / advance=%s（DUR=%s，实发 %s 刀）"
        % (swipes, elapsed, "有" if "advance=" in complete_log else "无",
           meta.get("DUR", "?"), meta.get("ISSUED", "?")),
        "%d–%d 刀、%g–%gs、出现 advance=" % (SWIPE_MIN, SWIPE_MAX, TIME_MIN_S, TIME_MAX_S),
    )

    # 2. 固定横划爬升回归：首笔 → coverage 首次 ≥0.96 ≤45 秒
    climb = read_meta(os.path.join(directory, "climb.meta"))
    cov96_s = float(climb.get("COV96_S", "-1"))
    report.check(
        "固定横划爬升（首笔→coverage ≥0.96）",
        0 < cov96_s <= CLIMB_COV96_MAX_S,
        "%.1fs（%s 条，峰值 %s）" % (cov96_s, climb.get("COV96_SWIPES", "?"),
                               climb.get("COVERAGE_MAX", "?")),
        "≤%.0fs" % CLIMB_COV96_MAX_S,
    )

    # 3. 覆盖率：同根内单调不减，且削满 100%
    coverages = state_coverages(complete_log)
    monotone, detail = monotone_within_roots(coverages)
    peak = max(coverages) if coverages else -1.0
    report.check("覆盖率单调不减（同根内）", monotone, detail, "同根内不减，换根归零除外")
    report.check("覆盖率达标", peak >= REQUIRED_COVERAGE, "%.4f" % peak,
                 "≥%.2f" % REQUIRED_COVERAGE)

    # 4. 断皮：快划必断、慢划不断（两段都在冷启动后的干净胡萝卜上跑）
    fast_log = read(os.path.join(directory, "fast.log"))
    slow_log = read(os.path.join(directory, "slow.log"))
    fast_tears = len(TEAR1_RE.findall(fast_log))
    slow_tears = len(TEAR1_RE.findall(slow_log))
    slow_whole = len(TEAR0_RE.findall(slow_log))
    report.check("快划断成两片", fast_tears >= FAST_TEAR_MIN, fast_tears, "≥%d" % FAST_TEAR_MIN)
    report.check("慢划零断裂", slow_tears <= SLOW_TEAR_MAX, slow_tears, "≤%d" % SLOW_TEAR_MAX)
    report.check("慢划确有削除（不断但有整片皮）", slow_whole >= 1, slow_whole, "≥1")

    # 5. 结节硬度峰值
    nodule_log = read(os.path.join(directory, "nodule.log"))
    hardness = [float(v) for v in HARDNESS_RE.findall(nodule_log)]
    peak_h = max(hardness) if hardness else -1.0
    report.check("结节区 h 峰值", peak_h >= HARDNESS_PEAK_MIN, "%.2f" % peak_h,
                 "≥%.2f" % HARDNESS_PEAK_MIN)

    # 6. 震动占空比（全部日志都要满足）
    windows = []
    for name in ("complete.log", "slow.log", "fast.log", "nodule.log", "complete_muted.log"):
        windows.extend(int(v) for v in WINDOW_RE.findall(read(os.path.join(directory, name))))
    worst_window = max(windows) if windows else -1
    report.check("1 秒窗口震动总时长", bool(windows) and worst_window <= HAPTIC_WINDOW_MAX_MS,
                 "%dms（%d 个样本）" % (worst_window, len(windows)),
                 "≤%dms" % HAPTIC_WINDOW_MAX_MS)

    # 7. 三档是否都出现过（顺滑 / 断裂 / 结节）
    tiers = set()
    for name in ("complete.log", "slow.log", "fast.log", "nodule.log"):
        tiers.update(TIER_RE.findall(read(os.path.join(directory, name))))
    report.check("震动三档都出现过", {"SMOOTH", "TEAR", "NODULE"} <= tiers, sorted(tiers),
                 "SMOOTH/TEAR/NODULE")

    # 8. 帧时间中位
    gfxinfo = read(os.path.join(directory, "gfxinfo.txt"))
    match = PERCENTILE_RE.search(gfxinfo)
    p50 = float(match.group(1)) if match else -1.0
    report.check("帧时间中位", 0 <= p50 <= FRAME_P50_MAX_MS, "%gms" % p50,
                 "≤%.1fms" % FRAME_P50_MAX_MS)

    # 9. 开关落盘日志（点击两个开关各一次，顺序：先开后关）
    gate = read(os.path.join(directory, "gate.log"))
    settings = SETTINGS_RE.findall(gate)
    report.check("开关日志齐全", len(settings) >= 2, "%d 行" % len(settings), "≥2")
    if len(settings) >= 2:
        report.check(
            "开关可切到「静音 + 关震动」",
            any(sound == "1" and haptics == "0" for sound, haptics in settings),
            settings,
            "出现过 sound=1 haptics=0",
        )

    # 10. 3.7：静音 + 关震动下再跑一遍完成协议——也要 40–160 刀到 100%，刀数差 ≤60
    muted_meta = read_meta(os.path.join(directory, "complete_muted.meta"))
    muted_swipes = int(muted_meta.get("SWIPES", "-1"))
    muted_elapsed = float(muted_meta.get("COMPLETE_S", "-1"))
    muted_log = read(os.path.join(directory, "complete_muted.log"))
    muted_coverages = state_coverages(muted_log)
    muted_peak = max(muted_coverages) if muted_coverages else -1.0
    report.check(
        "静音+关震动态仍削到 100% 且与有声态一致",
        SWIPE_MIN <= muted_swipes <= SWIPE_MAX
        and TIME_MIN_S <= muted_elapsed <= TIME_MAX_S
        and abs(muted_swipes - swipes) <= MUTED_SWIPE_DELTA_MAX
        and "muted=true" in muted_log
        and "advance=" in muted_log
        and muted_peak >= REQUIRED_COVERAGE,
        "%d 刀 / %.1fs / 峰值 %.4f / muted=%s（刀数差 %+d）"
        % (muted_swipes, muted_elapsed, muted_peak,
           "true" if "muted=true" in muted_log else "false", muted_swipes - swipes),
        "%d–%d 刀、%g–%gs、刀数差 ≤%d、muted=true、advance=、峰值 ≥%.2f"
        % (SWIPE_MIN, SWIPE_MAX, TIME_MIN_S, TIME_MAX_S, MUTED_SWIPE_DELTA_MAX,
           REQUIRED_COVERAGE),
    )

    report.emit()
    return report.failed


# --------------------------------------------------------------------------- 自检

GOOD_COMPLETE_LOG = """\
 1796270000.100  1  1 D PEEL    : coverage=0.400 percent=40 phase=0 reason=NONE spin=10.0 speed=0.00 h=0.10 gained=320 gainedSum=2900 tear=0 pieces=1 tearEv=0 landEv=4 muted=false tier=SMOOTH hapticMsWindow=70 t=1
 1796270000.600  1  1 D PEEL    : coverage=0.980 percent=98 phase=0 reason=NONE spin=20.0 speed=0.00 h=0.31 gained=210 gainedSum=2600 tear=1 pieces=2 tearEv=1 landEv=9 muted=false tier=NODULE hapticMsWindow=150 t=2
 1796270001.100  1  1 D PEEL    : coverage=1.000 percent=100 phase=1 reason=COVERAGE_COMPLETE spin=30.0 speed=0.83 h=0.10 gained=300 gainedSum=2800 tear=0 pieces=1 tearEv=1 landEv=14 muted=false tier=SMOOTH hapticMsWindow=190 t=3
 1796270001.110  1  1 D PEEL    : maskhist band: [0,0.01)=0 [0.34,0.50)=0 [0.50,1]=184320 geThr(0.50)=184320 peeled=184320 band=184320 coverage=1.0000
 1796270001.120  1  1 D PEEL    : advance=auto
 1796270001.600  1  1 D PEEL    : coverage=0.000 percent=0 phase=2 reason=NONE spin=0.0 speed=0.00 h=0.00 gained=0 gainedSum=0 tear=0 pieces=1 tearEv=1 landEv=14 muted=false tier=SMOOTH hapticMsWindow=0 t=4
 1796270002.100  1  1 D PEEL    : coverage=0.100 percent=10 phase=3 reason=NONE spin=5.0 speed=0.00 h=0.00 gained=0 gainedSum=0 tear=0 pieces=1 tearEv=1 landEv=14 muted=false tier=SMOOTH hapticMsWindow=0 t=5
"""

# 同根内**真的**回退（不是精度差、也不是换根）：必须判红
REGRESS_COMPLETE_LOG = """\
 1796270000.100  1  1 D PEEL    : coverage=0.500 percent=50 phase=0 reason=NONE spin=10.0 speed=0.00 h=0.10 gained=320 gainedSum=2900 tear=0 pieces=1 tearEv=0 landEv=4 muted=false tier=SMOOTH hapticMsWindow=70 t=1
 1796270000.600  1  1 D PEEL    : coverage=0.480 percent=48 phase=0 reason=NONE spin=20.0 speed=0.00 h=0.31 gained=210 gainedSum=2600 tear=1 pieces=2 tearEv=1 landEv=9 muted=false tier=NODULE hapticMsWindow=150 t=2
"""

GOOD_SLOW_LOG = """\
 1796270000.100  1  1 D PEEL    : coverage=0.100 percent=10 phase=0 reason=NONE spin=10.0 speed=0.00 h=0.10 gained=280 gainedSum=2800 tear=0 pieces=1 tearEv=0 landEv=3 muted=false tier=SMOOTH hapticMsWindow=60 t=1
 1796270000.600  1  1 D PEEL    : coverage=0.200 percent=20 phase=0 reason=NONE spin=20.0 speed=0.00 h=0.20 gained=260 gainedSum=2700 tear=0 pieces=1 tearEv=0 landEv=6 muted=false tier=SMOOTH hapticMsWindow=120 t=2
"""

GOOD_FAST_LOG = "".join(
    " 17962700%02d.100  1  1 D PEEL    : coverage=0.%02d percent=%d phase=0 reason=NONE spin=0.0 "
    "speed=3.90 h=0.10 gained=900 gainedSum=3000 tear=1 pieces=2 tearEv=%d landEv=%d muted=false "
    "tier=TEAR hapticMsWindow=180 t=%d\n" % (i, 10 + i, 10 + i, i + 1, 10 + i, i)
    for i in range(8)
)

GOOD_NODULE_LOG = """\
 1796270000.100  1  1 D PEEL    : coverage=0.300 percent=30 phase=0 reason=NONE spin=10.0 speed=0.20 h=0.90 gained=120 gainedSum=900 tear=0 pieces=1 tearEv=0 landEv=3 muted=false tier=NODULE hapticMsWindow=200 t=1
 1796270000.600  1  1 D PEEL    : coverage=0.320 percent=32 phase=0 reason=NONE spin=20.0 speed=0.20 h=0.47 gained=219 gainedSum=800 tear=0 pieces=1 tearEv=0 landEv=4 muted=false tier=SMOOTH hapticMsWindow=120 t=2
"""

GOOD_GFXINFO = """\
** Graphics info for pid 1234 [com.carrot.peeler] **
50th percentile: 5ms
90th percentile: 9ms
95th percentile: 10ms
99th percentile: 11ms
"""

GOOD_GATE_LOG = """\
 1796270000.100  1  1 D PEEL    : settings sound=0 haptics=1
 1796270000.700  1  1 D PEEL    : settings sound=1 haptics=1
 1796270001.300  1  1 D PEEL    : settings sound=1 haptics=0
"""

GOOD_META = """\
PROTOCOL=complete
DUR=230
SWIPES=64
ISSUED=64
COMPLETE_S=32.4
COVERAGE_MAX=1.0000
"""

GOOD_CLIMB_META = """\
PROTOCOL=climb
SWIPES=48
COV96_S=60.8
COV96_SWIPES=48
COVERAGE_MAX=0.9850
"""

GOOD_MUTED_META = """\
PROTOCOL=complete
DUR=230
SWIPES=102
ISSUED=102
COMPLETE_S=48.0
COVERAGE_MAX=1.0000
"""

GOOD_MUTED_LOG = GOOD_COMPLETE_LOG.replace("muted=false", "muted=true")


def write_sample(directory, slow_log=GOOD_SLOW_LOG, fast_log=GOOD_FAST_LOG,
                 complete_log=GOOD_COMPLETE_LOG, muted_log=GOOD_MUTED_LOG,
                 meta=GOOD_META, climb_meta=GOOD_CLIMB_META, muted_meta=GOOD_MUTED_META):
    os.makedirs(directory, exist_ok=True)
    payload = {
        "complete.log": complete_log,
        "complete.meta": meta,
        "climb.log": complete_log,
        "climb.meta": climb_meta,
        "complete_muted.log": muted_log,
        "complete_muted.meta": muted_meta,
        "slow.log": slow_log,
        "fast.log": fast_log,
        "nodule.log": GOOD_NODULE_LOG,
        "gfxinfo.txt": GOOD_GFXINFO,
        "gate.log": GOOD_GATE_LOG,
    }
    for name, content in payload.items():
        with open(os.path.join(directory, name), "w", encoding="utf-8") as handle:
            handle.write(content)


def selftest():
    """每类判据配一条必红样本，另配「不许误判」的反向样本。

    「必绿」样本里**故意**放了 `coverage=1.000` 状态行 + `maskhist coverage=1.0000` 诊断行
    + `1.000 → 0.000`（换根）三种形状：精度差不能被当成回退，换根不能被当成回退。
    """
    results = []

    def case(name, directory, want_zero):
        print("=== 自检：%s（期望%s） ===" % (name, "全绿" if want_zero else "变红"))
        failures = judge(directory)
        ok = (failures == 0) if want_zero else (failures >= 1)
        print("自检 %s：%s（%d 项 FAIL）" % ("PASS" if ok else "FAIL", name, failures))
        results.append(ok)

    with tempfile.TemporaryDirectory() as root:
        good = os.path.join(root, "good")
        write_sample(good)
        case("正常样本", good, True)

        bad_fast = os.path.join(root, "no-tear")
        write_sample(bad_fast, fast_log="")
        case("快划不断皮", bad_fast, False)

        bad_slow = os.path.join(root, "slow-tear")
        write_sample(bad_slow, slow_log=GOOD_FAST_LOG)
        case("慢划也断皮", bad_slow, False)

        regression = os.path.join(root, "regress")
        write_sample(regression, complete_log=REGRESS_COMPLETE_LOG)
        case("同根内覆盖率回退", regression, False)

        too_many = os.path.join(root, "too-many")
        write_sample(too_many, meta=GOOD_META.replace("SWIPES=64", "SWIPES=190")
                     .replace("COMPLETE_S=32.4", "COMPLETE_S=150.0"))
        case("完成协议超出刀数/耗时区间（190 刀 / 150s）", too_many, False)

        slow_climb = os.path.join(root, "slow-climb")
        write_sample(slow_climb, climb_meta=GOOD_CLIMB_META.replace("COV96_S=60.8", "COV96_S=70.0"))
        case("固定横划爬升太慢（60s 才到 0.96）", slow_climb, False)

        no_mute = os.path.join(root, "no-mute")
        write_sample(no_mute, muted_log=GOOD_COMPLETE_LOG)
        case("静音态没生效（muted=false）", no_mute, False)

        far_muted = os.path.join(root, "far-muted")
        write_sample(far_muted, muted_meta=GOOD_MUTED_META.replace("SWIPES=102", "SWIPES=260"))
        case("静音态与有声态刀数差过大（64 vs 260）", far_muted, False)

    return 0 if all(results) else 1


def main():
    parser = argparse.ArgumentParser(description="refine-peel-feel 手感冒烟判据")
    parser.add_argument("--dir", help="feelcheck.sh 采集到的目录")
    parser.add_argument("--selftest", action="store_true", help="用内置样本自检判据")
    args = parser.parse_args()

    if args.selftest:
        return selftest()
    if not args.dir:
        parser.error("需要 --dir（或用 --selftest）")
    failures = judge(args.dir)
    if failures == 0:
        print("feelcheck: 全部判据 PASS")
        return 0
    print("feelcheck: %d 项 FAIL" % failures)
    return 1


if __name__ == "__main__":
    sys.exit(main())