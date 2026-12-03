#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""NPC 动画求值 A/B 最强门（3.2.2 修复批）：Java 运行时 ↔ Python 参考实现，966 点数值对照。

被测：真实 NpcModelData.java（两种运行形态都测）
  ① 源码编译版：javac NpcModelData.java + NpcParseCheck.java → out/（本脚本现编译）
  ② loom 构建产物版：build/classes/java/main（gradlew compileJava 产物；带 mtime 过期门）
参考：tools/bb_anim.py（Blockbench 5.2.1 逐行提取的参考实现）读同一份 npc_model.txt。

对照协议（同序号逐行）：
  DUMP <boneId> <chan> <idx> <t> <x> <y> <z> <ip> <br>
  解析端只认 "DUMP "/"DUMP_END " 前缀（Java 日志同 stdout 一律忽略）；
  轨道顺序 = (boneId, chan) 升序；采样计划 6n+10 点/轨（见 NpcParseCheck 类注释）。
  比较=数值解析后比较（非字符串 diff）：t ≤1e-9、x/y/z ≤1e-6；bid/chan/idx/ip/br 精确相等。

附加门：
  A) 规模：24 轨 / 966 点（6n+10 计划、121 键）；点数与参考逐轨一致。
  B) 分支覆盖：br ∈ {o,r,head,tail,cr,lerp} 各 ≥1；step = 0（该资产无 step，为预期）。
  C) ip 列直方图：'.'/catmullrom/linear 与参考一致（锁回归）。
  D) ablation 元门：bb_anim --aba {no-eps,no-loop-neighbor,left-only-cr,old} 四个劣化
     各必须相对 none 命中 ≥1 采样点（口径=数值差 >1e-9；br 标签变更另打印不计数），
     否则测试计划失明 → FAIL；命中数并与 2026-10-06 实测锁定值精确相等（回归锁）。
退出码非零 = FAIL。用法：python tools/verify_npc_anim.py
"""
import os
import shutil
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, '..'))
sys.path.insert(0, HERE)
import bb_anim as ba  # noqa: E402

SRC_MAIN = os.path.join(ROOT, 'src', 'main', 'java')
RES_DIR = os.path.join(ROOT, 'src', 'main', 'resources')
HARNESS = os.path.join(ROOT, 'build', 'npc-parse-check')
STUB_DIR = os.path.join(HARNESS, 'stub')
STUB_OUT = os.path.join(HARNESS, 'stub-out')
OUT_DIR = os.path.join(HARNESS, 'out')
LOOM_CLASSES = os.path.join(ROOT, 'build', 'classes', 'java', 'main')
DATA_JAVA = os.path.join(SRC_MAIN, 'com', 'kghua', 'npcai', 'data', 'NpcModelData.java')

JAVA_HOME = os.environ.get('JAVA_HOME') or \
    r'C:\java\zulu21.44.17-ca-jdk21.0.8-win_x64\zulu21.44.17-ca-jdk21.0.8-win_x64'
JAVAC = os.path.join(JAVA_HOME, 'bin', 'javac.exe')
JAVA = os.path.join(JAVA_HOME, 'bin', 'java.exe')

TOL_T = 1e-9
TOL_V = 1e-6
EXPECT_TRACKS = 24
EXPECT_POINTS = 966
EXPECT_KEYS = 121
ABAS = ('no-eps', 'no-loop-neighbor', 'left-only-cr', 'old')
# ablation 元门预期命中数（数值差 >1e-9 的点数；2026-10-06 真实数据实测，锁回归）
ABA_EXPECT_HITS = {'no-eps': 246, 'no-loop-neighbor': 48, 'left-only-cr': 2, 'old': 314}

PASS, FAIL = [0], [0]


def chk(name, cond, detail=''):
    if cond:
        PASS[0] += 1
        print('PASS  %s' % name)
    else:
        FAIL[0] += 1
        print('FAIL  %s  %s' % (name, detail))


def run(cmd, **kw):
    return subprocess.run(cmd, capture_output=True, timeout=300, **kw)


def java_run(classpath, args):
    cmd = [JAVA, '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8',
           '-cp', classpath, 'NpcParseCheck'] + args
    p = run(cmd)
    text = p.stdout.decode('utf-8', errors='replace') + '\n' + p.stderr.decode('utf-8', errors='replace')
    return p.returncode, text


def parse_dump(text):
    """→ (rows, end)；rows=[(bid, chan, idx, t, x, y, z, ip, br)]；end=(tracks, points)。"""
    rows, end = [], None
    for line in text.splitlines():
        if line.startswith('DUMP_END '):
            tok = line.split()
            end = (int(tok[1].split('=')[1]), int(tok[2].split('=')[1]))
        elif line.startswith('DUMP ') and not line.startswith('DUMP_FAIL'):
            p = line.split()
            if len(p) != 10:
                raise AssertionError('DUMP 行字段数 %d：%r' % (len(p), line))
            rows.append((int(p[1]), p[2], int(p[3]), float(p[4]),
                         float(p[5]), float(p[6]), float(p[7]), p[8], p[9]))
    return rows, end


def ref_rows(aba='none'):
    length, loop, tracks = ba.load_txt(ba.DEFAULT_TXT)
    lines, total = ba.dump_lines(length, tracks, aba)
    rows, _end = parse_dump('\n'.join(lines))
    return rows, (len(tracks), total)


def compare(label, got, want):
    """逐行数值对照；返回 (ok, 差异计数, 首个差异描述)。"""
    if len(got) != len(want):
        chk('%s 点数一致' % label, False, 'got=%d want=%d' % (len(got), len(want)))
        return False
    chk('%s 点数一致（%d）' % (label, len(want)), True)
    bad, first = 0, ''
    for i, (g, w) in enumerate(zip(got, want)):
        why = ''
        if g[0] != w[0] or g[1] != w[1] or g[2] != w[2] or g[7] != w[7] or g[8] != w[8]:
            why = 'meta bid/chan/idx/ip/br: %r vs %r' % (g, w)
        elif abs(g[3] - w[3]) > TOL_T:
            why = 't %.12f vs %.12f' % (g[3], w[3])
        elif max(abs(g[4] - w[4]), abs(g[5] - w[5]), abs(g[6] - w[6])) > TOL_V:
            why = 'xyz (%r) vs (%r)' % (g[4:7], w[4:7])
        if why:
            bad += 1
            if not first:
                first = 'idx %d：%s' % (i, why)
    chk('%s 逐点数值一致' % label, bad == 0, '%d 点差异；首个 %s' % (bad, first))
    return bad == 0


def histogram(rows, col):
    h = {}
    for r in rows:
        h[r[col]] = h.get(r[col], 0) + 1
    return h


def main():
    print('== NPC 动画 A/B（bb_anim 参考 ↔ Java NpcModelData）==')
    if not (os.path.isfile(JAVAC) and os.path.isfile(JAVA)):
        chk('JDK 可用', False, JAVA_HOME)
        summary()
        return
    chk('JDK 可用', True, JAVA_HOME)

    # ── 0. 清空重建 harness 输出（防旧 class 幽灵遮蔽：stub-out 曾残留旧 NpcParseCheck.class
    #      使运行时命中旧 API → NoSuchMethodError；两目录每次全清 = 构造性免疫）──
    for d in (STUB_OUT, OUT_DIR):
        shutil.rmtree(d, ignore_errors=True)
        os.makedirs(d, exist_ok=True)
    stubs = []
    for base, _dirs, files in os.walk(STUB_DIR):
        stubs += [os.path.join(base, f) for f in files if f.endswith('.java')]
    p = run([JAVAC, '-encoding', 'UTF-8', '-d', STUB_OUT] + stubs)
    chk('桩编译', p.returncode == 0, p.stderr.decode('utf-8', 'replace')[:400])
    p = run([JAVAC, '-encoding', 'UTF-8', '-cp', STUB_OUT, '-d', OUT_DIR, DATA_JAVA])
    chk('源码版编译（NpcModelData）', p.returncode == 0,
        p.stderr.decode('utf-8', 'replace')[:400])
    # harness 须对「源码版 NpcModelData」（OUT_DIR）编译；loom 运行时 NpcParseCheck 也从 OUT_DIR 取
    p = run([JAVAC, '-encoding', 'UTF-8', '-cp', os.pathsep.join([STUB_OUT, OUT_DIR]),
             '-d', OUT_DIR, os.path.join(HARNESS, 'NpcParseCheck.java')])
    chk('harness 编译（NpcParseCheck）', p.returncode == 0,
        p.stderr.decode('utf-8', 'replace')[:400])

    # ── 1. 参考（Python）──
    want, want_end = ref_rows('none')
    chk('参考轨/点数 = %d/%d' % (EXPECT_TRACKS, EXPECT_POINTS),
        len(want) == EXPECT_POINTS and want_end == (EXPECT_TRACKS, EXPECT_POINTS),
        'rows=%d end=%r' % (len(want), want_end))
    _len, _loop, _tracks = ba.load_txt(ba.DEFAULT_TXT)
    keys_total = sum(t.n for t in _tracks.values())
    chk('参考键数 = %d（6n+10 计划）' % EXPECT_KEYS, keys_total == EXPECT_KEYS, 'keys=%d' % keys_total)

    # ── 2. 源码版 dump ──
    rc, text = java_run(os.pathsep.join([STUB_OUT, OUT_DIR, RES_DIR]), ['dump'])
    got, got_end = parse_dump(text)
    chk('源码版运行（exit 0）', rc == 0, 'rc=%d %s' % (rc, text[-300:]))
    chk('源码版 DUMP_END = tracks=%d points=%d' % (EXPECT_TRACKS, EXPECT_POINTS),
        got_end == (EXPECT_TRACKS, EXPECT_POINTS), repr(got_end))
    compare('源码版', got, want)

    # ── 3. loom 构建产物版（mtime 过期门 + dump）──
    loom_class = os.path.join(LOOM_CLASSES, 'com', 'kghua', 'npcai', 'data', 'NpcModelData.class')
    harness_class = os.path.join(OUT_DIR, 'NpcParseCheck.class')
    if not os.path.isfile(loom_class):
        chk('loom 构建产物存在（build/classes/java/main）', False, loom_class)
    else:
        fresh = os.path.getmtime(loom_class) >= os.path.getmtime(DATA_JAVA)
        chk('loom 产物不旧于源码（mtime 门）', fresh,
            'class %.0f < java %.0f——先跑 gradlew compileJava' % (
                os.path.getmtime(loom_class), os.path.getmtime(DATA_JAVA)))
        chk('harness class 不旧于源（mtime 门）',
            os.path.getmtime(harness_class) >= os.path.getmtime(
                os.path.join(HARNESS, 'NpcParseCheck.java')), '先重编译 harness')
        # STUB_OUT 最前遮 loom 真 NpcAiMod；NpcModelData 从 LOOM_CLASSES 取（源码版不在其后才命中）；
        # NpcParseCheck 不在前两者中 → 落 OUT_DIR。次序不可倒。
        rc, text2 = java_run(os.pathsep.join([STUB_OUT, LOOM_CLASSES, OUT_DIR, RES_DIR]), ['dump'])
        got2, got2_end = parse_dump(text2)
        chk('loom 版运行（exit 0）', rc == 0, 'rc=%d %s' % (rc, text2[-300:]))
        chk('loom 版 DUMP_END = tracks=%d points=%d' % (EXPECT_TRACKS, EXPECT_POINTS),
            got2_end == (EXPECT_TRACKS, EXPECT_POINTS), repr(got2_end))
        compare('loom 版', got2, want)

    # ── 4. 分支覆盖（参考侧；Java 与参考逐点一致已保证同覆盖）──
    brh = histogram(want, 8)
    for br in ('o', 'r', 'head', 'tail', 'cr', 'lerp'):
        chk('分支覆盖含 %r' % br, brh.get(br, 0) >= 1, 'br 直方图=%r' % brh)
    chk('step = 0（该资产无 step，预期）', brh.get('step', 0) == 0, 'br 直方图=%r' % brh)
    iph = histogram(want, 7)
    chk('ip 列 ⊆ {., linear, catmullrom}', set(iph) <= {'.', 'linear', 'catmullrom'}, repr(iph))
    print('  分支直方图 %r' % (brh,))
    print('  ip 直方图   %r' % (iph,))

    # ── 5. ablation 元门：每个劣化相对 none 必须命中 ≥1 点（口径=数值差 >1e-9）；
    #      命中数并与 2026-10-06 实测锁定值精确相等（回归锁）。──
    base_br = [r[8] for r in want]
    base_val = [r[4:7] for r in want]
    for aba in ABAS:
        rows, _end = ref_rows(aba)
        hv = hb = 0
        for i, r in enumerate(rows):
            if max(abs(r[4 + k] - base_val[i][k]) for k in range(3)) > TOL_T:
                hv += 1
            if r[8] != base_br[i]:
                hb += 1
        want_hits = ABA_EXPECT_HITS.get(aba)
        ok = hv >= 1 and (want_hits is None or hv == want_hits)
        chk('ablation %r 数值命中=%d（预期 %s）' % (aba, hv, want_hits), ok,
            'br 变更=%d' % hb)
        print('  aba=%-16s 数值命中 %d 点 / br 变更 %d 点' % (aba, hv, hb))

    summary()


def summary():
    print('\nverify_npc_anim：%d PASS / %d FAIL' % (PASS[0], FAIL[0]))
    sys.exit(0 if FAIL[0] == 0 else 1)


if __name__ == '__main__':
    main()
