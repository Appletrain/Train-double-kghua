#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Blockbench 5.2.1 通道求值精确复刻（A/B 参考实现；开发工具，不进 jar）。

规范来源：Blockbench bundle.js 的 BoneAnimator.interpolate / getCatmullromLerp 逐行提取。
四方同规（Java 运行时 NpcModelData.sampleTrack / bake_npc_model.py / preview_npc_model.py /
本文件）；数值一致性由 tools/verify_npc_anim.py 的 966 点 A/B（先经 Java harness
build/npc-parse-check 的 dump 模式）钉死。

通道调度（每条轨道键按时间稳定升序；a=采样时刻；eps=1/1200）：
  o = 最后一个 time < a 的键（严格；s=其时间）；r = 第一个 time >= a 的键（l=其时间）。
  h = (a−s)/(l−s)。分支序（Blockbench 原文序）：
    1) |o.time − a| < eps → o（键上吸附）
    2) |r.time − a| < eps → r
    3) o.interp == 'step' → o（保持）
    4) o 存在 ∧ r 不存在 → o（末键后保持；不随时间环绕）
    5) o 不存在 ∧ r 存在 → r（首键前保持）
    6) o/r 任一侧 interp == 'catmullrom' → 样条（下）
    7) o.interp == 'linear' ∧ r.interp ∈ {linear, step} → lerp(o, r, h)
    8) 其余 → lerp(o, r, h)（兜底，同式）

  样条（getCatmullromLerp）：
    E = 全键升序；y = firstEq(o)（首个与 o 等时的索引，复刻 E.indexOf(o)）；
    T = E[y−1]，缺失且 loop=='loop' ∧ len(E) >= 3 → E[len−2]，否则无；
    B = E[y+2]，缺失且 loop=='loop' ∧ len(E) >= 3 → E[1]，否则无；
    （★2026-11-10 修：Blockbench timeline_animators.js 里 before_plus/after_plus 的
      "缺失 → E[len−2]/E[1]" 两个环绕替代**都包在 `if (this.animation.loop == 'loop'
      && sorted.length >= 3)` 里**。旧实现只给 T 加了 loop 门、B 无条件回退 E[1]，
      导致 once 动画最后一段样条被一个毫不相干的早期键当第四控制点拽偏
      （kg 左轮拿出 1.75→2.5s 枪身被拽出 13.7°，Blockbench 里却没有）。）
    pts = [T?, o, r, B?]（(time, value) 点列）；c = (h + (T 存在 ? 1 : 0)) / (len(pts) − 1)；
    均匀 Catmull-Rom（three.js SplineCurve 复刻）在 c 取 .y：
      p = (len−1)·c；i0 = floor(p)；w = p − i0；p0..p3 = pts[clamp(i0−1 .. i0+2)]
      val = 0.5·(2·v1 + (−v0+v2)·w + (2·v0−5·v1+4·v2−v3)·w² + (−v0+3·v1−3·v2+v3)·w³)
      （x/y 双分量照算只取 y；均匀参数化下逐分量独立，本实现只算取值分量。）
  区间外（a < 首键或 a > 末键）：不环绕（animation_loop_wrapping 默认 false），保持端点键。

一致性纪律（Java 复刻时必须逐条照搬）：全程 double；运算次序照抄（不做 FMA/重结合）；
键时间/值解析后为 double；仅渲染出口 cast float。

CLI：
  python tools/bb_anim.py dump [--txt 路径] [--aba MODE]
      对 txt 每条 # track 按「6n+10 采样计划」输出 DUMP 行（与 Java harness 同格式同序），
      末行 DUMP_END tracks=<T> points=<N>：
        DUMP <boneId> <chan> <idx> <t> <x> <y> <z> <ip> <br>
      t/x/y/z = %.9f 纯 ASCII；idx=采样计划序号（0 起）；ip=严格左键 o 的 interp（无则 '.'）；
      br=分支标签 o|r|step|tail|head|cr|lerp|none。
      轨道顺序 = 按 (boneId, chan) 升序（chan 字符串序 pos<rot<scale；txt 即按此序写出）。
      采样计划（idx 序）：0=T0−1；1=Tn−1+1；2+5i..6+5i=键 i 的五点（t−e, t−e/2, t, t+e/2, t+e）；
      2+5n+i=相邻中点；1+6n+k=k·length/8（k=0..8）；共 6n+10 点。
      --aba {none,no-eps,no-loop-neighbor,left-only-cr,old}：劣化开关（A/B 元门用，
      每个劣化必须至少命中 1 采样点，否则测试计划失明——由 verify_npc_anim.py 断言）。
  python tools/bb_anim.py selftest → 内置数值自检（PASS/FAIL 计数，FAIL=非零退出）。
"""
import bisect
import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULT_TXT = os.path.normpath(os.path.join(
    HERE, '..', 'src', 'main', 'resources', 'assets', 'western_cowboy', 'npc_model.txt'))

EPS = 1.0 / 1200.0            # Blockbench 键上吸附阈值
LIN, CR, STEP = 'linear', 'catmullrom', 'step'

# 分支标签（与 Java 侧 BR_* 名表逐字一致）
BR_O, BR_R, BR_STEP, BR_TAIL, BR_HEAD, BR_CR, BR_LERP, BR_NONE = \
    'o', 'r', 'step', 'tail', 'head', 'cr', 'lerp', 'none'

ABA_MODES = ('none', 'no-eps', 'no-loop-neighbor', 'left-only-cr', 'old')


class Track:
    """单通道轨道。keys=[(t,(x,y,z),ip)]；构造期稳定排序（等时保文件序）。

    loop_neighbor：'loop' 的精确判定（=txt # anim 第三字段 == 'loop'）；控制样条
    首段 T 缺失时的 E.at(−2) 环绕替代（与播放环绕 animation_loop_wrapping 无关）。"""

    __slots__ = ('bid', 'chan', 'loop_neighbor', 'n', 'time', 'x', 'y', 'z', 'ip')

    def __init__(self, keys, loop_neighbor=False, bid=-1, chan=''):
        order = sorted(range(len(keys)), key=lambda i: keys[i][0])   # TimSort 稳定：等时保序
        self.bid = bid
        self.chan = chan
        self.loop_neighbor = bool(loop_neighbor)
        self.n = len(keys)
        self.time = [float(keys[i][0]) for i in order]
        self.x = [float(keys[i][1][0]) for i in order]
        self.y = [float(keys[i][1][1]) for i in order]
        self.z = [float(keys[i][1][2]) for i in order]
        self.ip = [keys[i][2] for i in order]

    # ── 定位：o=最后 time<a（严格）、r=首个 time>=a（bisect_left == Java 手写二分的同语义） ──
    def _locate(self, a):
        r = bisect.bisect_left(self.time, a)
        o = r - 1
        return (o if o >= 0 else -1), (r if r < self.n else -1)

    # ── 分支调度（Blockbench 原文分支序） ──
    def branch(self, a, aba='none'):
        """→ (label, o_idx, r_idx, h)。"""
        eps = 0.0 if aba == 'no-eps' else EPS       # no-eps：abs(...) < 0 恒假 = 不吸附
        o, r = self._locate(a)
        h = 0.0
        if o >= 0 and r >= 0:
            span = self.time[r] - self.time[o]
            h = (a - self.time[o]) / span if span > 0.0 else 0.0
        if o >= 0 and abs(self.time[o] - a) < eps:
            return BR_O, o, r, h
        if r >= 0 and abs(self.time[r] - a) < eps:
            return BR_R, o, r, h
        if o >= 0 and self.ip[o] == STEP:
            return BR_STEP, o, r, h
        if o >= 0 and r < 0:
            return BR_TAIL, o, r, h
        if o < 0 and r >= 0:
            return BR_HEAD, o, r, h
        if o < 0 and r < 0:
            return BR_NONE, o, r, h
        cr_right = self.ip[r] == CR
        if self.ip[o] == CR or (cr_right and aba != 'left-only-cr'):
            return BR_CR, o, r, h
        return BR_LERP, o, r, h

    # ── 样条（任一侧 catmullrom） ──
    def _cr_sample(self, o, r, h, aba):
        n = self.n
        # y = firstEq(o)：首个与 o 等时的索引（复刻 E.indexOf(o)）
        y = o
        while y - 1 >= 0 and self.time[y - 1] == self.time[o]:
            y -= 1
        # T = E[y−1]（缺失且 loop + n>=3 → E[n−2]；no-loop-neighbor 禁用替代）
        t_idx = y - 1
        if t_idx < 0:
            t_idx = (n - 2) if (self.loop_neighbor and n >= 3 and aba != 'no-loop-neighbor') else -1
        # B = E[y+2]（缺失且 loop + n>=3 → E[1]；与 T 的环绕替代同门，见文件头）
        b_idx = y + 2
        if b_idx >= n:
            b_idx = 1 if (self.loop_neighbor and n >= 3 and aba != 'no-loop-neighbor') else -1
        idxs = ([t_idx] if t_idx >= 0 else []) + [o, r] + ([b_idx] if b_idx >= 0 else [])
        cnt = len(idxs)
        c = (h + (1.0 if t_idx >= 0 else 0.0)) / (cnt - 1)
        p = (cnt - 1) * c
        i0 = int(math.floor(p))
        i0 = max(0, min(i0, cnt - 1))
        w = p - math.floor(p)           # 小数部分（数值保险的夹取不影响 w）
        j0 = max(0, i0 - 1)
        j1 = i0
        j2 = min(cnt - 1, i0 + 1)
        j3 = min(cnt - 1, i0 + 2)
        out = []
        for arr in (self.x, self.y, self.z):
            v0 = arr[idxs[j0]]
            v1 = arr[idxs[j1]]
            v2 = arr[idxs[j2]]
            v3 = arr[idxs[j3]]
            out.append(0.5 * ((2.0 * v1) + (-v0 + v2) * w
                              + (2.0 * v0 - 5.0 * v1 + 4.0 * v2 - v3) * w * w
                              + (-v0 + 3.0 * v1 - 3.0 * v2 + v3) * w * w * w))
        return tuple(out)

    def _sample_old(self, a):
        """旧实现（2026-10-06 前 bake/preview）：left-governs、端点夹取、len>=3 样条门。
        仅供 --aba old 对照（历史行为），游戏路径永不使用。"""
        n = self.n
        if a <= self.time[0]:
            return BR_HEAD, (self.x[0], self.y[0], self.z[0])
        if a >= self.time[n - 1]:
            return BR_TAIL, (self.x[n - 1], self.y[n - 1], self.z[n - 1])
        for i in range(n - 1):
            t0, t1 = self.time[i], self.time[i + 1]
            if t0 <= a <= t1:
                span = t1 - t0
                u = 0.0 if span <= 0.0 else (a - t0) / span
                if self.ip[i] == CR and n >= 3 and span > 0.0:
                    pm = max(0, i - 1)
                    pp = min(n - 1, i + 2)
                    out = []
                    for arr in (self.x, self.y, self.z):
                        v0, v1, v2, v3 = arr[pm], arr[i], arr[i + 1], arr[pp]
                        out.append(0.5 * ((2.0 * v1) + (-v0 + v2) * u
                                          + (2.0 * v0 - 5.0 * v1 + 4.0 * v2 - v3) * u * u
                                          + (-v0 + 3.0 * v1 - 3.0 * v2 + v3) * u * u * u))
                    return BR_CR, tuple(out)
                return BR_LERP, (self.x[i] + (self.x[i + 1] - self.x[i]) * u,
                                 self.y[i] + (self.y[i + 1] - self.y[i]) * u,
                                 self.z[i] + (self.z[i + 1] - self.z[i]) * u)
        return BR_TAIL, (self.x[n - 1], self.y[n - 1], self.z[n - 1])

    # ── 求值 ──
    def sample_full(self, a, aba='none'):
        """→ ((x,y,z), br 标签, ip 列)。ip 列 = 严格左键 o 的 interp（无则 '.'）。"""
        o0, _r0 = self._locate(a)
        ip_col = self.ip[o0] if o0 >= 0 else '.'
        if self.n == 0:
            return (0.0, 0.0, 0.0), BR_NONE, ip_col
        if aba == 'old':
            lbl, val = self._sample_old(a)
            return val, lbl, ip_col
        lbl, o, r, h = self.branch(a, aba)
        if lbl == BR_O or lbl == BR_STEP or lbl == BR_TAIL:
            val = (self.x[o], self.y[o], self.z[o])
        elif lbl == BR_R or lbl == BR_HEAD:
            val = (self.x[r], self.y[r], self.z[r])
        elif lbl == BR_CR:
            val = self._cr_sample(o, r, h, aba)
        elif lbl == BR_NONE:
            val = (0.0, 0.0, 0.0)
        else:   # BR_LERP（linear×{linear,step} 与兜底同式）
            val = (self.x[o] + (self.x[r] - self.x[o]) * h,
                   self.y[o] + (self.y[r] - self.y[o]) * h,
                   self.z[o] + (self.z[r] - self.z[o]) * h)
        return val, lbl, ip_col

    def sample(self, a, aba='none'):
        """→ (x, y, z)（兼容 bake/preview 调用）。"""
        return self.sample_full(a, aba)[0]


def sample_track(keys, t, loop_neighbor=False):
    """兼容旧调用：keys=[(t,(x,y,z),ip)] 或 Track；返回 (x,y,z)。"""
    tr = keys if isinstance(keys, Track) else Track(keys, loop_neighbor=loop_neighbor)
    return tr.sample(t)


# ────────────────────────── 采样计划与 dump ──────────────────────────
def plan_points(track, length):
    """6n+10 采样计划（与 Java harness 同式同序；见模块头 idx 说明）。"""
    ts = track.time
    n = track.n
    pts = [ts[0] - 1.0, ts[-1] + 1.0]
    for t in ts:
        pts.extend((t - EPS, t - EPS / 2.0, t, t + EPS / 2.0, t + EPS))
    for i in range(n - 1):
        pts.append((ts[i] + ts[i + 1]) / 2.0)
    for k in range(9):
        pts.append(length * k / 8.0)
    return pts


def dump_lines(length, tracks, aba='none'):
    """→ (DUMP 行列表, 总点数)。tracks={(bid,chan): Track}；顺序=按 (bid,chan) 升序。"""
    lines = []
    total = 0
    for (bid, chan), tr in sorted(tracks.items()):
        pts = plan_points(tr, length)
        for idx, a in enumerate(pts):
            (x, y, z), br, ip = tr.sample_full(a, aba)
            lines.append('DUMP %d %s %d %.9f %.9f %.9f %.9f %s %s'
                         % (bid, chan, idx, a, x, y, z, ip, br))
            total += 1
    return lines, total


def load_txt(path=DEFAULT_TXT):
    """从烘焙 txt 读 (length, loop_token, tracks{(bid,chan): Track})；只认 # anim/# track。"""
    length, loop = 0.0, 'loop'
    tracks = {}
    with open(path, encoding='utf-8') as f:
        for line in f:
            line = line.strip()
            if not line or line[0] != '#':
                continue
            tok = line.split()
            if tok[0] == '#anim' or (len(tok) > 1 and tok[0] == '#' and tok[1] == 'anim'):
                length, loop = float(tok[2]), tok[3]
            elif len(tok) > 4 and tok[0] == '#' and tok[1] == 'track':
                bid, chan, n = int(tok[2]), tok[3], int(tok[4])
                keys = []
                for i in range(n):
                    a = tok[5 + i * 5:10 + i * 5]
                    keys.append((float(a[0]), (float(a[1]), float(a[2]), float(a[3])), a[4]))
                tracks[(bid, chan)] = Track(keys, loop_neighbor=(loop == 'loop'),
                                            bid=bid, chan=chan)
    return length, loop, tracks


# ────────────────────────── 自检 ──────────────────────────
def selftest():
    passed, failed = [0], [0]

    def chk(name, cond, detail=''):
        if cond:
            passed[0] += 1
            print('PASS  %s' % name)
        else:
            failed[0] += 1
            print('FAIL  %s  %s' % (name, detail))

    def near(a, b, tol=1e-12):
        return abs(a - b) <= tol

    tr4 = Track([(0.0, (0.0, 0, 0), 'linear'), (1.0, (1.0, 0, 0), 'linear'),
                 (2.0, (2.0, 0, 0), 'linear'), (3.0, (3.0, 0, 0), 'linear')])

    chk('6n+10 采样点数', len(plan_points(tr4, 4.0)) == 6 * 4 + 10,
        'n=%d' % len(plan_points(tr4, 4.0)))
    chk('linear 段中点', near(tr4.sample(0.5)[0], 0.5), '%.9f' % tr4.sample(0.5)[0])

    val, br, _ip = tr4.sample_full(1.0)
    chk('键上 → r 吸附（o 严格 time<a）', br == BR_R and near(val[0], 1.0),
        'br=%s v=%.9f' % (br, val[0]))
    val, br, _ip = tr4.sample_full(1.0 - EPS / 2.0)
    chk('键−e/2 → r 吸附', br == BR_R, 'br=%s' % br)
    val, br, _ip = tr4.sample_full(1.0 - EPS)
    chk('键−e → 不吸附（临界严格 <）', br == BR_LERP, 'br=%s' % br)
    chk('尾后保持末键', near(tr4.sample(99.0)[0], 3.0))
    chk('首前保持首键', near(tr4.sample(-5.0)[0], 0.0))

    # n=2 catmullrom 退化样条闭式：pts=[o,r,B=r]，i0=0/w=h：
    # val = o + (r−o)·(0.5h + 1.5h² − h³)（手推独立式）
    tr2 = Track([(0.0, (0.0, 0, 0), 'catmullrom'), (1.0, (1.0, 0, 0), 'catmullrom')],
                loop_neighbor=True)
    h = 0.25
    exp = 0.5 * h + 1.5 * h * h - h * h * h
    got = tr2.sample(h)[0]
    chk('n=2 退化样条闭式（h=0.25）', near(got, exp, 1e-12), '%.12f vs %.12f' % (got, exp))
    chk('n=2 退化样条 h=0.5 = 中点', near(tr2.sample(0.5)[0], 0.5))

    # loop 邻位替代：n=3、E[n−2] ≠ E[0] 值 → 首段样条值不同
    # （首段 o=k0、r=k1；loop → T=E[n−2]=k1、pts=[k1,k0,k1,k2]；noloop → T 缺、pts=[k0,k1,k2]。
    #   h=0.5 手推：loop w=(1+0.5)/3·3−1=0.5 → 1.875；noloop w=0.5 → 2.1875）
    keys3 = [(0.0, (0.0, 0, 0), 'catmullrom'), (1.0, (5.0, 0, 0), 'catmullrom'),
             (2.0, (10.0, 0, 0), 'catmullrom')]
    tl = Track(keys3, loop_neighbor=True)
    tn = Track(keys3, loop_neighbor=False)
    chk('loop 邻位替代改变首段样条（±手推黄金值）',
        abs(tl.sample(0.5)[0] - 1.875) < 1e-12 and abs(tn.sample(0.5)[0] - 2.1875) < 1e-12,
        'loop=%.9f noloop=%.9f' % (tl.sample(0.5)[0], tn.sample(0.5)[0]))

    # 任一侧 catmullrom：左 linear 右 CR → 样条（≠ lerp）
    trm = Track([(0.0, (0.0, 0, 0), 'linear'), (1.0, (0.0, 0, 0), 'catmullrom'),
                 (2.0, (10.0, 0, 0), 'catmullrom')])
    _v, br, _ip = trm.sample_full(0.5)
    chk('任一侧 CR → 样条分支', br == BR_CR, 'br=%s' % br)

    # step 保持
    trs = Track([(0.0, (0.0, 0, 0), 'step'), (1.0, (5.0, 0, 0), 'linear')])
    chk('step 段保持左键', near(trs.sample(0.9)[0], 0.0) and near(trs.sample(1.0)[0], 5.0),
        '0.9→%.3f 1.0→%.3f' % (trs.sample(0.9)[0], trs.sample(1.0)[0]))

    # 单键轨：head/tail 均返回该键
    tr1 = Track([(0.5, (7.0, 8.0, 9.0), 'linear')])
    chk('单键轨 head/tail 均返回该键',
        near(tr1.sample(0.0)[0], 7.0) and near(tr1.sample(9.0)[0], 7.0)
        and near(tr1.sample(0.5)[0], 7.0))

    # 等时键：构造期稳定保序（第二个 dup 的值在后）
    trd = Track([(1.0, (0.0, 0, 0), 'linear'), (1.0, (4.0, 0, 0), 'linear'),
                 (2.0, (5.0, 0, 0), 'linear')])
    chk('等时键稳定排序（文件序保持）', near(trd.x[0], 0.0) and near(trd.x[1], 4.0))

    # --aba 劣化各命中：old / no-eps / no-loop-neighbor / left-only-cr 与 none 有差异
    base = tl.sample(0.5)[0]
    chk('aba no-loop-neighbor 命中（值变）',
        abs(tl.sample(0.5, 'no-loop-neighbor')[0] - base) > 1e-9)
    chk('aba no-eps 命中（键上仍同值、但标签变）',
        tl.sample_full(1.0, 'no-eps')[1] != tl.sample_full(1.0)[1]
        or tl.sample_full(1.0 - EPS / 2.0, 'no-eps')[1] != BR_R)
    chk('aba left-only-cr 命中（右 CR 左 linear → lerp）',
        trm.sample_full(0.5, 'left-only-cr')[1] == BR_LERP)
    chk('aba old 命中（n=2 CR 退化段旧=lerp）',
        abs(tr2.sample(0.25, 'old')[0] - 0.25) < 1e-12
        and abs(tr2.sample(0.25)[0] - 0.25) > 1e-9)

    print('\nselftest：%d PASS / %d FAIL' % (passed[0], failed[0]))
    return 0 if failed[0] == 0 else 1


def main(argv):
    if not argv or argv[0] == 'selftest':
        return selftest()
    if argv[0] == 'dump':
        txt, aba = DEFAULT_TXT, 'none'
        i = 1
        while i < len(argv):
            if argv[i] == '--txt' and i + 1 < len(argv):
                txt = argv[i + 1]
                i += 2
            elif argv[i] == '--aba' and i + 1 < len(argv):
                aba = argv[i + 1]
                i += 2
            else:
                sys.stderr.write('未知参数：%s\n' % argv[i])
                return 2
        if aba not in ABA_MODES:
            sys.stderr.write('--aba 取 %s 之一\n' % (ABA_MODES,))
            return 2
        length, loop, tracks = load_txt(txt)
        lines, n_points = dump_lines(length, tracks, aba)
        out = sys.stdout
        for ln in lines:
            out.write(ln + '\n')
        out.write('DUMP_END tracks=%d points=%d\n' % (len(tracks), n_points))
        return 0
    sys.stderr.write('用法：bb_anim.py {selftest | dump [--txt PATH] [--aba MODE]}\n')
    return 2


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
