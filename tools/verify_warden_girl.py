#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""A/B 校验：npc_emerge_girl.txt 是否忠实于 bbmodel 的 extra2（Blockbench 语义第二实现）。

对每个可见元素、每个面四角，比较两条独立链路的世界坐标（格）：
  A) bbmodel 直算（Blockbench 组语义）：
       group local = T(origin_g − origin_parent + animPos) · R(static+anim, ZYX) · S
       element     = T(origin_e − origin_g) · R_e · (p − origin_e)
  B) 烘焙 txt（bake_warden_girl.face_quads 的模型空间点 q·UNIT）+ 运行时骨骼链：
       world = (∏ T(pos) T(pivot) R(static+anim) S T(−pivot)) · q·UNIT

代数等价；本脚本用数值钉死。同时校验结构数、10 条 # srot、组无静态 scale。

用法：python tools/verify_warden_girl.py
"""
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, '..'))
PROJ = os.path.normpath(os.path.join(ROOT, '..'))
BB = os.path.join(PROJ, '模型动画', '监守者娘2.0.bbmodel')
TXT = os.path.join(ROOT, 'src', 'main', 'resources', 'assets', 'western_cowboy', 'npc_emerge_girl.txt')

sys.path.insert(0, HERE)
import bake_warden_girl as bk          # noqa: E402
import preview_npc_model as pv         # noqa: E402

ANIM = 'extra2'
# 前三个时刻专门覆盖双臂重映射：0s/1s 必须仍在地底，1.3s 必须已破土。
TIMES = (0.0, 1.0, 1.3, 2.0, 2.6, 3.2, 3.34, 3.55, 4.0, 4.7, 5.5, 6.0, 6.7)
U = bk.UNIT


def mat_t(x, y, z):
    m = bk.mat_identity()
    m[12], m[13], m[14] = x, y, z
    return m


def mat_s(x, y, z):
    m = bk.mat_identity()
    m[0], m[5], m[10] = x, y, z
    return m


def main():
    d = json.load(open(BB, encoding='utf-8'))
    els = {e['uuid']: e for e in d['elements']}

    groups = {}
    order = []
    bone_of_group = {}

    def walk(items, parent, vis):
        for it in items:
            if isinstance(it, str) or it.get('type') == 'cube':
                continue
            v = vis and bool(it.get('visibility', True)) and bool(it.get('export', True))
            assert 'scale' not in it, '组存在静态 scale：%s' % it.get('name')
            groups[it['uuid']] = {
                'name': it.get('name'),
                'origin': tuple(float(c) for c in (it.get('origin') or (0, 0, 0))),
                'rot': tuple(float(c) for c in (it.get('rotation') or (0, 0, 0))),
                'parent': parent, 'visible': v,
            }
            bone_of_group[it['uuid']] = len(bone_of_group)
            order.append(it['uuid'])
            walk(it.get('children', []), it['uuid'], v)

    walk(d['outliner'], None, True)
    assert len([g for g in groups.values() if g['visible']]) == 151

    # 双臂子树（punch_right / punch_left）在烘焙时做了时间重映射（0~1s 保持入土，
    # 1s 后破土，3.3333s 对齐）；A 侧必须用同一映射采样源动画。
    arm_root_of = {}
    for root_name in bk.ARM_SOURCE_START:
        root = next(gu for gu in order
                    if groups[gu]['visible'] and groups[gu]['name'] == root_name)
        ids = {root}
        changed = True
        while changed:
            changed = False
            for gu in order:
                if gu not in ids and groups[gu]['parent'] in ids:
                    ids.add(gu)
                    changed = True
        for gu in ids:
            arm_root_of[gu] = root_name
    print('双臂子树：%s'
          % '；'.join('%s %d 组' % (r, sum(1 for v in arm_root_of.values() if v == r))
                     for r in bk.ARM_SOURCE_START))

    an = [a for a in d['animations'] if a.get('name') == ANIM][0]
    old_project = bk.project_pre_5(d)
    anim = {}
    for auuid, av in an['animators'].items():
        chans = {}
        for kf in av['keyframes']:
            dp = kf['data_points'][0]
            blv = tuple(float(x) for x in kf.get('bezier_left_value', (0, 0, 0)))
            brv = tuple(float(x) for x in kf.get('bezier_right_value', (0, 0, 0)))
            v, blv, brv = bk.migrate_anim_value(
                kf['channel'], (float(dp['x']), float(dp['y']), float(dp['z'])),
                blv, brv, old_project)
            chans.setdefault(kf['channel'], []).append({
                't': float(kf['time']),
                'v': v,
                'ip': kf.get('interpolation', 'linear'),
                'blt': tuple(float(x) for x in kf.get('bezier_left_time', (0, 0, 0))),
                'brt': tuple(float(x) for x in kf.get('bezier_right_time', (0, 0, 0))),
                'blv': blv,
                'brv': brv,
            })
        anim[auuid] = {ch: bk.Track(v, loop_neighbor=(an.get('loop') == 'loop'))
                       for ch, v in chans.items()}
    assert len(anim) == 83

    def grp_world(guuid, t, cache):
        if guuid in cache:
            return cache[guuid]
        g = groups[guuid]
        gp = groups[g['parent']]['origin'] if g['parent'] is not None else (0.0, 0.0, 0.0)
        tr = anim.get(guuid, {})
        t_anim = bk.arm_time(arm_root_of[guuid], t) if guuid in arm_root_of else t
        pos = tr['position'].sample(t_anim) if 'position' in tr else (0.0, 0.0, 0.0)
        arot = tr['rotation'].sample(t_anim) if 'rotation' in tr else (0.0, 0.0, 0.0)
        scl = tr['scale'].sample(t_anim) if 'scale' in tr else (1.0, 1.0, 1.0)
        rot = tuple(g['rot'][i] + arot[i] for i in range(3))
        local = bk.mat_mul(
            bk.mat_mul(
                bk.mat_mul(mat_t((g['origin'][0] - gp[0] + pos[0]) * U,
                                 (g['origin'][1] - gp[1] + pos[1]) * U,
                                 (g['origin'][2] - gp[2] + pos[2]) * U),
                           bk.euler_zyx(rot[0], rot[1], rot[2])),
                mat_s(*scl)),
            bk.mat_identity())
        world = bk.mat_mul(grp_world(g['parent'], t, cache), local) if g['parent'] else local
        cache[guuid] = world
        return world

    # 元素 → 可见组
    owner = {}

    def walk2(items, parent, vis):
        for it in items:
            if isinstance(it, str):
                e = els[it]
                if vis and bool(e.get('visibility', True)) and bool(e.get('export', True)):
                    owner[e['uuid']] = parent
                continue
            if it.get('type') == 'cube':
                if vis and bool(it.get('visibility', True)) and bool(it.get('export', True)):
                    owner[it['uuid']] = parent
                continue
            v = vis and bool(it.get('visibility', True)) and bool(it.get('export', True))
            walk2(it.get('children', []), it['uuid'], v)

    walk2(d['outliner'], None, True)
    assert len(owner) == 538

    bounds, (length, loop), bones, tracks, parts, tgroups, quads = pv.parse_txt(TXT)
    assert len(bones) == 151 and len(quads) == 3220
    assert abs(length - 6.708333333333333) < 1e-5 and loop == 'hold'
    assert len([1 for line in open(TXT, encoding='utf-8') if line.startswith('# srot')]) == 10
    ttracks = {k: pv.ba.Track(v, loop_neighbor=(loop == 'loop'), bid=k[0], chan=k[1])
               for k, v in tracks.items()}

    # 3.4.22 口径：手臂按 extra2 源时间轴 1:1 播放（时间重映射已停用）。
    # 源动画：右拳 t=0 在地底、约 0.3~0.5s 破土；左拳 t<1.7917 为 scale=0（不可见），
    # 1.7917s 起在地底出现，约 2.5s 破土。前置 1s 冻结由运行期提供，不在这里体现。
    arm_bone_sets = {}
    for root_name in bk.ARM_SOURCE_START:
        root_gu = next(gu for gu in order
                       if groups[gu]['visible'] and groups[gu]['name'] == root_name)
        root_bid = bone_of_group[root_gu]
        ids = {root_bid}
        changed = True
        while changed:
            changed = False
            for bid, b in bones.items():
                if bid not in ids and b['parent'] in ids:
                    ids.add(bid)
                    changed = True
        arm_bone_sets[root_name] = ids

    def arm_ground(t):
        mats = pv.bone_mats(bones, ttracks, t, aba='no-eps')
        out = {}
        for name, ids in arm_bone_sets.items():
            lo, hi = 1e9, -1e9
            for gid, q in quads:
                bid = parts[gid]
                if bid not in ids:
                    continue
                m = mats[bid]
                for (x, y, z, _u, _v) in q:
                    wy = pv.xf(m, (x, y, z))[1]
                    lo = min(lo, wy)
                    hi = max(hi, wy)
            out[name] = (lo, hi)
        return out

    b0 = arm_ground(0.0)
    assert b0['punch_right'][1] < 0.0, '右拳 0s 露出地面'
    assert b0['punch_left'][1] - b0['punch_left'][0] < 1e-6, '左拳 0s 未隐藏（scale 0）'
    b10 = arm_ground(1.0)
    assert b10['punch_right'][1] > 0.0, '右拳 1.0s 应已破土'
    assert b10['punch_left'][1] - b10['punch_left'][0] < 1e-6, '左拳 1.0s 应仍隐藏'
    b179 = arm_ground(1.7916666666666667 - 1e-3)
    assert b179['punch_left'][1] - b179['punch_left'][0] < 1e-6, '左拳 1.7917s 前应隐藏'
    b180 = arm_ground(1.80)
    assert b180['punch_left'][1] - b180['punch_left'][0] > 1e-6, '左拳 1.80s 应已出现'
    assert b180['punch_left'][1] < 0.0, '左拳 1.80s 应在地底'
    b260 = arm_ground(2.60)
    assert b260['punch_left'][1] > 0.0, '左拳 2.60s 应已破土'
    print('双臂源时间轴校验通过：0s 右拳入土/左拳隐藏；1.7917s 左拳出现；2.6s 双臂破土')

    counts = {'quads': 0, 'null_faces': 0}
    max_err = 0.0
    n_checked = 0
    worst = None
    # extra2 前 3.3333s：AllBody.scale=0 → AllBody 子树退化为一个点，此时比较这些
    # 顶点坐标没有意义（烘焙 txt 会裁掉该段之前的多余键）。
    # 但 Root_punch 双臂是与 AllBody 平级的独立分支（不受该缩放影响，且 0~3.33s
    # 有自己的入土/升起关键帧），必须照样比对——3.4.19 的手臂贴地 bug 就是被
    # 「整帧跳过」漏掉的。
    allbody = next(gu for gu in order
                   if groups[gu]['visible'] and groups[gu]['name'] == 'AllBody')
    ab_scale = anim.get(allbody, {}).get('scale')
    allbody_subtree = set()
    if allbody:
        allbody_subtree.add(allbody)
        changed = True
        while changed:
            changed = False
            for gu in order:
                if gu not in allbody_subtree and groups[gu]['parent'] in allbody_subtree:
                    allbody_subtree.add(gu)
                    changed = True
    skipped = []
    for t in TIMES:
        hide_allbody = (ab_scale is not None
                        and max(abs(c) for c in ab_scale.sample(t)) < 1e-9)
        if hide_allbody:
            skipped.append(t)
        cache = {}
        for guuid in order:
            if groups[guuid]['visible']:
                grp_world(guuid, t, cache)
        # no-eps：B 侧关闭合成键（自适应重采样键）吸附；原生键值本身完全一致。
        mats = pv.bone_mats(bones, ttracks, t, aba='no-eps')
        for euuid, guuid in owner.items():
            if guuid is None:
                continue
            if hide_allbody and guuid in allbody_subtree:
                continue
            e = els.get(euuid)
            if e is None:
                e = next(x for x in d['elements'] if x['uuid'] == euuid)
            bid = bone_of_group[guuid]
            if bid not in mats:
                continue
            g = groups[guuid]
            og = tuple(c * U for c in g['origin'])
            wa = cache[guuid]
            wb = mats[bid]
            for _face, pts, _tex in bk.face_quads(e, 512.0, 512.0, counts):
                for (x, y, z, _u, _v) in pts:
                    qb = (x * U, y * U, z * U)
                    qa = (qb[0] - og[0], qb[1] - og[1], qb[2] - og[2])
                    pa = bk.xform(wa, qa)
                    pb = bk.xform(wb, qb)
                    err = max(abs(pa[i] - pb[i]) for i in range(3))
                    if err > max_err:
                        max_err = err
                        worst = (g['name'], _face, t, pa, pb)
                    n_checked += 1
    print('检查点 %d 个；最大坐标误差 %.3e 格' % (n_checked, max_err))
    if skipped:
        print('  这些时刻仅跳过 AllBody 子树（scale=0）：%s；Root_punch 双臂仍已比对' % skipped)
    if worst:
        print('  最差：组=%s 面=%s t=%.2f bb=%r mod=%r' % worst)
    assert max_err < 5e-4, 'A/B 不一致：%.3e' % max_err
    print('A/B 通过（<5e-4 格，含 txt 6 位小数舍入 + bezier 自适应重采样误差）')


if __name__ == '__main__':
    main()
