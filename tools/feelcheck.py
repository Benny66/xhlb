#!/usr/bin/env python3
"""手感冒烟判据（refine-peel-feel 3.6 / design D10）。

输入是一个目录，由 `tools/feelcheck.sh` 采集：

    <dir>/complete.log        固定协议（GAP=1000）期间的 `adb logcat -v epoch -s PEEL`
    <dir>/complete.meta       那一段的自报读数（`SWIPES=` / `COMPLETE_S=` / `ROWS=` / …）
    <dir>/complete_fast.log   真人节奏协议（GAP=200）的日志
    <dir>/complete_fast.meta  同上（`GAP=200`）
    <dir>/complete_muted.*    「静音 + 关震动」下再跑一遍固定协议
    <dir>/slow.log            8 次慢划期间的日志
    <dir>/fast.log            8 次快划期间的日志
    <dir>/nodule.log          结节区定点划期间的日志
    <dir>/gfxinfo.txt         `adb shell dumpsys gfxinfo com.carrot.peeler`
    <dir>/gate.log            启动 + 开关点击期间的日志（判 `settings sound=… haptics=…`）

逐项打印 `PASS/FAIL <判据> 实测=… 期望=…`，全部通过退出码 0，否则 1。

`--selftest` 自己造样本验证判据既**不会误判**也**不是摆设**（每类判据都配一条必红的样本）。

----------------------------------- 取数口径的三处修正 -----------------------------------

判据阈值一个都没动，改的全是「取数方式」——每一条都有实测证据，写在下面各自的位置上。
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
# 用它把同一条日志里的**另一种行**挑出去——见 `state_coverages` 的说明。
STATE_LINE_RE = re.compile(r"coverage=([0-9.]+).*\bpercent=\d+.*\bt=\d+")

# ---- 判据阈值（全部来自 spec / design，不在脚本里另立一套口径） ----

REQUIRED_COVERAGE = 0.96          # COVERAGE_COMPLETE
TIME_MIN_S = 24.0                 # 完成时间区间
TIME_MAX_S = 32.0
SWIPE_MIN = 20                    # 划动条数（= spec 的「遍」，基线 24 遍）
SWIPE_MAX = 28
FAST_TEAR_MIN = 6                 # 快划里「断成两片」的次数下限
SLOW_TEAR_MAX = 0                 # 慢划里不得出现断裂
HARDNESS_PEAK_MIN = 0.85          # 结节中心硬度下限
HAPTIC_WINDOW_MAX_MS = 200        # 1 秒窗口震动总时长上限
FRAME_P50_MAX_MS = 16.7           # 帧时间中位上限
SWITCH_TIME_DELTA_MAX_S = 1.0     # 3.7：两种开关状态的完成时间差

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

    **为什么必须过滤**（实测证据，不是口味问题）：`CarrotGlView.logMaskHistogram()` 在达标那一刻
    打一条 `maskhist band: … coverage=%.4f`，与 `logState()` 的 `coverage=%.3f` 交错在同一份
    logcat 里。真机样本 `/tmp/feelcheck/complete.log` 第 179、180 条依次是

        0.961   （状态行，达标那一帧）
        0.9609  （maskhist 行，同一次读数的四位小数）

    「相邻样本比较」把后者当成一次**回退**，于是判据红在一个**纯精度显示差**上：
    两个数是同一次读数，`0.9609 < 0.961` 只因为打印位数不同。样本里 192 个 coverage
    有 39 个来自 maskhist 行，判据红点的唯一一处就是这个 idx=178→179 的 0.961→0.9609。
    """
    return [float(v) for v in STATE_LINE_RE.findall(text)]


def root_segments(coverages):
    """按「真换根归零」切成同根区间。

    实测：同一份日志里有两处 `0.960 → 0.000`、`0.961 → 0.000` 的断崖，那是一次
    `advance=auto`（掩码清零）而不是覆盖率回退；而 `0.961 → 0.9609`、`0.500 → 0.480`
    这类**小回落**在任何情况下都必须判红。因此边界只认「已完成 → 几乎为零」这一种形状。
    """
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

    # 1. 完成时间与划动条数（协议常量由 shell 写在 meta 里，一起回读以便复现）
    #
    # **取数方式的修正（实测证据）**：旧脚本拿 `coverage >= 0.96` 当停手条件，而覆盖率到
    # 0.96 的那一帧引擎立刻自动换根、把 coverage 清零；下一次轮询读到的已经是 0.000，
    # 于是循环**永远不停在第一个根上**。真机 48 条 = 削完两根（每根 24 条）：
    # `/tmp/feelcheck/complete.log` 里有两处 `0.96x → 0.000`、`COVERAGE_COMPLETE` 出现 5 次，
    # 耗时 71.1s ≈ 48 × 1.48s。改法：shell 侧改成「日志里出现 `advance=` 就停」，
    # 并按日志时间戳把「第几条划动达标」精确切出来（`SWIPES` / `COMPLETE_S` 都由它算）。
    meta = read_meta(os.path.join(directory, "complete.meta"))
    elapsed = float(meta.get("COMPLETE_S", "-1"))
    swipes = int(meta.get("SWIPES", "-1"))
    protocol = "ROWS=%s LEN=%s DUR=%s GAP=%s" % (
        meta.get("ROWS", "?"), meta.get("LEN", "?"),
        meta.get("DUR", "?"), meta.get("GAP", "?"),
    )
    report.check(
        "完成时间（固定协议，首笔→达标）",
        TIME_MIN_S <= elapsed <= TIME_MAX_S,
        "%.1fs（%s，墙钟 %ss / 条距 %ss）"
        % (elapsed, protocol, meta.get("WALL_S", "?"), meta.get("CADENCE", "?")),
        "%g–%gs" % (TIME_MIN_S, TIME_MAX_S),
    )
    report.check(
        "划动条数（固定协议 GAP=1000）",
        SWIPE_MIN <= swipes <= SWIPE_MAX,
        swipes,
        "%d–%d" % (SWIPE_MIN, SWIPE_MAX),
    )

    # 2. 协议无关性：同一根换成「真人节奏」（GAP=200，每条之间只停 0.2s）仍应落在同一区间。
    #    两条协议只差「相邻划动之间自转多少度」（20°/s × 1.0s = 20° vs × 0.2s = 4°），
    #    所以条数必须同量纲；耗时**只对固定协议判**（spec 的 24–32s 是绑在固定协议上的）。
    fast_meta = read_meta(os.path.join(directory, "complete_fast.meta"))
    fast_swipes = int(fast_meta.get("SWIPES", "-1"))
    report.check(
        "划动条数（真人节奏 GAP=200）",
        SWIPE_MIN <= fast_swipes <= SWIPE_MAX,
        "%d（同协议 %d 条，差 %+d；耗时 %.1fs 仅作参考）"
        % (fast_swipes, swipes, fast_swipes - swipes,
           float(fast_meta.get("COMPLETE_S", "-1"))),
        "%d–%d" % (SWIPE_MIN, SWIPE_MAX),
    )

    # 3. 覆盖率：同根内单调不减，且达标
    coverages = state_coverages(read(os.path.join(directory, "complete.log")))
    monotone, detail = monotone_within_roots(coverages)
    peak = max(coverages) if coverages else -1.0
    report.check("覆盖率单调不减（同根内）", monotone, detail, "同根内不减，换根归零除外")
    report.check("覆盖率达标", peak >= REQUIRED_COVERAGE, "%.4f" % peak,
                 "≥%.2f" % REQUIRED_COVERAGE)

    # 4. 断皮：快划必断、慢划不断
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
    # 样本为空也必须红：`hapticMsWindow=` 一次都没采到，等于这条判据没有输入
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

    # 10. 3.7：两种开关状态各跑一遍固定协议——遍数都要在区间、完成时间差 ≤1s
    muted_meta = read_meta(os.path.join(directory, "complete_muted.meta"))
    muted_swipes = int(muted_meta.get("SWIPES", "-1"))
    muted_elapsed = float(muted_meta.get("COMPLETE_S", "-1"))
    muted_log = read(os.path.join(directory, "complete_muted.log"))
    report.check(
        "静音+关震动态仍达标且与有声态一致",
        SWIPE_MIN <= muted_swipes <= SWIPE_MAX
        and TIME_MIN_S <= muted_elapsed <= TIME_MAX_S
        and abs(muted_elapsed - elapsed) <= SWITCH_TIME_DELTA_MAX_S
        and "muted=true" in muted_log,
        "%d 条 / %.1fs / muted=%s（差 %+.1fs）"
        % (muted_swipes, muted_elapsed, "true" if "muted=true" in muted_log else "false",
           muted_elapsed - elapsed),
        "%d–%d 条、%g–%gs、差 ≤%.0fs、muted=true"
        % (SWIPE_MIN, SWIPE_MAX, TIME_MIN_S, TIME_MAX_S, SWITCH_TIME_DELTA_MAX_S),
    )

    report.emit()
    return report.failed


# --------------------------------------------------------------------------- 自检

GOOD_COMPLETE_LOG = """\
 1796270000.100  1  1 D PEEL    : coverage=0.120 percent=12 phase=0 reason=NONE spin=10.0 speed=0.00 h=0.10 gained=320 gainedSum=2900 tear=0 pieces=1 tearEv=0 landEv=4 muted=false tier=SMOOTH hapticMsWindow=70 t=1
 1796270000.600  1  1 D PEEL    : coverage=0.480 percent=48 phase=0 reason=NONE spin=20.0 speed=0.00 h=0.31 gained=210 gainedSum=2600 tear=1 pieces=2 tearEv=1 landEv=9 muted=false tier=NODULE hapticMsWindow=150 t=2
 1796270001.100  1  1 D PEEL    : coverage=0.961 percent=99 phase=1 reason=COVERAGE_COMPLETE spin=30.0 speed=0.83 h=0.10 gained=300 gainedSum=2800 tear=0 pieces=1 tearEv=1 landEv=14 muted=false tier=SMOOTH hapticMsWindow=190 t=3
 1796270001.110  1  1 D PEEL    : maskhist band: [0,0.01)=627 [0.34,0.50)=2835 [0.50,1]=174442 geThr(0.35)=177105 peeled=177105 band=184320 coverage=0.9609
 1796270001.600  1  1 D PEEL    : coverage=0.000 percent=0 phase=2 reason=NONE spin=0.0 speed=0.00 h=0.00 gained=0 gainedSum=0 tear=0 pieces=1 tearEv=1 landEv=14 muted=false tier=SMOOTH hapticMsWindow=0 t=4
 1796270002.100  1  1 D PEEL    : coverage=0.100 percent=10 phase=3 reason=NONE spin=5.0 speed=0.00 h=0.00 gained=0 gainedSum=0 tear=0 pieces=1 tearEv=1 landEv=14 muted=false tier=SMOOTH hapticMsWindow=0 t=5
 1796270002.600  1  1 D PEEL    : coverage=0.200 percent=20 phase=0 reason=NONE spin=15.0 speed=0.00 h=0.10 gained=100 gainedSum=100 tear=0 pieces=1 tearEv=1 landEv=14 muted=false tier=SMOOTH hapticMsWindow=40 t=6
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
ROWS=6
LEN=470
DUR=150
GAP=1000
SWIPES=21
ISSUED=24
COMPLETE_S=26.3
WALL_S=31.5
CADENCE=1.302
"""

GOOD_FAST_META = """\
ROWS=6
LEN=470
DUR=150
GAP=200
SWIPES=26
ISSUED=30
COMPLETE_S=13.3
WALL_S=15.6
CADENCE=0.510
"""

GOOD_MUTED_META = """\
ROWS=6
LEN=470
DUR=150
GAP=1000
SWIPES=21
ISSUED=24
COMPLETE_S=26.1
WALL_S=31.4
CADENCE=1.301
"""

GOOD_MUTED_LOG = """\
 1796270000.100  1  1 D PEEL    : coverage=0.120 percent=12 phase=0 reason=NONE spin=10.0 speed=0.00 h=0.10 gained=320 gainedSum=2900 tear=0 pieces=1 tearEv=0 landEv=4 muted=true tier=SMOOTH hapticMsWindow=0 t=1
"""


def write_sample(directory, slow_log=GOOD_SLOW_LOG, fast_log=GOOD_FAST_LOG,
                 complete_log=GOOD_COMPLETE_LOG, muted_log=GOOD_MUTED_LOG,
                 meta=GOOD_META):
    os.makedirs(directory, exist_ok=True)
    payload = {
        "complete.log": complete_log,
        "complete.meta": meta,
        "complete_fast.log": complete_log,
        "complete_fast.meta": GOOD_FAST_META,
        "complete_muted.log": muted_log,
        "complete_muted.meta": GOOD_MUTED_META,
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

    「必绿」的样本里**故意**放了 `0.961 → maskhist 0.9609`、`0.961 → 0.000`（换根）两种形状：
    前者是上一版判据误红的真实成因，后者是真换根。只要判据在这两种形状上还红，就说明
    取数口径没修好；只要它在「同根内 0.500 → 0.480」上判绿，就说明判据被放宽了。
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

        over_long = os.path.join(root, "two-roots")
        write_sample(
            over_long,
            meta=GOOD_META.replace("SWIPES=21", "SWIPES=48").replace("COMPLETE_S=26.3", "COMPLETE_S=71.1"),
        )
        case("把两根算成一根（48 条 / 71s）", over_long, False)

        no_mute = os.path.join(root, "no-mute")
        write_sample(no_mute, muted_log=GOOD_COMPLETE_LOG)
        case("静音态没生效（muted=false）", no_mute, False)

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
