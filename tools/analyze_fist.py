#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""分析 监守者手臂600怒以上动画.bbmodel 的右手子树与三条动画（临时分析脚本）。"""
import json
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bake_warden_girl as B

BB = os.path.join(B.PROJ, '模型动画', '监守者手臂600怒以上动画.bbmodel')


def mat_translate(x, y, z):
    m = B.mat_identity()
    m[12], m[13], m[14] = x, y, z
    return m


def mat_scale(x, y, z):
    m = B.mat_identity()
    m[0], m[5], m[10] = x, y, z
    return m


def subset(root_name, d, els):
    bones = []
    gmeta = {g['uuid']: g for g in d['groups']}

    def make(it, parent):
        bid = len(bones)
        meta = gmeta.get(it['uuid'], {})
        bones.append({'id': bid, 'uuid': it['uuid'], 'parent': parent,
                      'name': meta.get('name') or 'bone%d' % bid,
                      'origin': tuple(float(c) for c in (meta.get('origin') or (0, 0, 0))),
                      'rot': tuple(float(c) for c in (meta.get('rotation') or (0, 0, 0))),
                      'elements': []})
        return bid

    def walk(items, parent):
        for it in items:
            if isinstance(it, str):
                if parent >= 0:
                    bones[parent]['elements'].append(els.get(it))
                continue
            if it.get('type') == 'cube':
                if parent >= 0:
                    bones[parent]['elements'].append(it)
                continue
            bid = make(it, parent)
            walk(it.get('children', []), bid)

    # find node and walk from it
    def find(items):
        for it in items:
            if isinstance(it, str) or it.get('type') == 'cube':
                continue
            if gmeta.get(it['uuid'], {}).get('name') == root_name:
                return it
            r = find(it.get('children', []) or [])
            if r is not None:
                return r
        return None

    node = find(d['outliner'])
    if node is None:
        raise SystemExit('not found: ' + root_name)
    make(node, -1)
    walk(node.get('children', []), 0)
    return bones


def main():
    with open(BB, encoding='utf-8') as f:
        d = json.load(f)
    print('format', d['meta'].get('format_version'), 'elements', len(d['elements']),
          'animations', len(d['animations']))
    els = {e['uuid']: e for e in d['elements']}
    bones = subset('punch_right', d, els)
    print('punch_right subtree bones', len(bones), 'elements', sum(len(b['elements']) for b in bones))
    for b in bones:
        print('  %3d parent=%3d %-28s pivot=%s rot=%s elems=%d' % (
            b['id'], b['parent'], b['name'], b['origin'], b['rot'], len(b['elements'])))

    # 三条动画
    names = ['右手拳击起始', '右手拳击循环', '上勾拳']
    for an in d['animations']:
        if an.get('name') not in names:
            continue
        n = 0
        animated_bones = set()
        for ak, av in an['animators'].items():
            for kf in (av.get('keyframes') or []):
                n += 1
                animated_bones.add(ak)
        print('anim %-10s len=%.6f loop=%s keys=%d bones=%d' % (
            an.get('name'), float(an['length']), an.get('loop'), n, len(animated_bones)))

    # 选中的三条
    chosen = {}
    for an in d['animations']:
        if an.get('name') in names:
            # 上勾拳有两个变体：优先 loop=once
            prev = chosen.get(an.get('name'))
            if prev is None or (prev.get('loop') != 'once' and an.get('loop') == 'once'):
                chosen[an.get('name')] = an
    for nm in names:
        an = chosen[nm]
        print('chosen %-10s len=%.6f loop=%s' % (nm, float(an['length']), an.get('loop')))

    # 采样 bbox：复刻运行时变换
    bone_uuids = {b['uuid'] for b in bones}

    def sample_bbox(an, t, scale_mul=1.0):
        # uuid -> tracks
        tr = {}
        for ak, av in an['animators'].items():
            if ak not in bone_uuids:
                continue  # Root_punch 等父级/参考人物的 Molang 轨道不参与
            chans = {}
            for kf in (av.get('keyframes') or []):
                dp = kf['data_points']
                v = (float(dp[0]['x']), float(dp[0]['y']), float(dp[0]['z']))
                chans.setdefault(kf['channel'], []).append({
                    't': float(kf['time']), 'v': v,
                    'ip': kf.get('interpolation', 'linear'),
                    'blt': tuple(float(x) for x in kf.get('bezier_left_time', (0, 0, 0))),
                    'brt': tuple(float(x) for x in kf.get('bezier_right_time', (0, 0, 0))),
                    'blv': tuple(float(x) for x in kf.get('bezier_left_value', (0, 0, 0))),
                    'brv': tuple(float(x) for x in kf.get('bezier_right_value', (0, 0, 0))),
                })
            tr[ak] = chans

        mats = {}
        for b in bones:
            ch = tr.get(b['uuid'], {})
            pos = [0.0, 0.0, 0.0]
            rot = list(b['rot'])
            sc = [1.0, 1.0, 1.0]
            for chan, dst, idx in (('position', pos, 0), ('rotation', rot, 1), ('scale', sc, 2)):
                keys = ch.get(chan)
                if not keys:
                    continue
                tk = B.Track([dict(k) for k in keys])
                out = list(tk.sample(t))
                for i in range(3):
                    if chan == 'rotation':
                        rot[i] = b['rot'][i] + out[i]
                    else:
                        dst[i] = out[i]
            m = B.mat_identity()
            m = B.mat_mul(m, mat_translate(pos[0] * B.UNIT, pos[1] * B.UNIT, pos[2] * B.UNIT))
            m = B.mat_mul(m, mat_translate(b['origin'][0] * B.UNIT, b['origin'][1] * B.UNIT, b['origin'][2] * B.UNIT))
            m = B.mat_mul(m, B.euler_zyx(math.radians(rot[0]), math.radians(rot[1]), math.radians(rot[2])))
            m = B.mat_mul(m, mat_scale(sc[0] * scale_mul, sc[1] * scale_mul, sc[2] * scale_mul))
            m = B.mat_mul(m, mat_translate(-b['origin'][0] * B.UNIT, -b['origin'][1] * B.UNIT, -b['origin'][2] * B.UNIT))
            if b['parent'] >= 0:
                m = B.mat_mul(mats[b['parent']], m)
            mats[b['id']] = m

        pts = []
        for b in bones:
            for el in b['elements']:
                if el is None:
                    continue
                for _face, q, _ti in B.face_quads(el, 512.0, 512.0, {'null_faces': 0, 'quads': 0, 'elements': 0}):
                    for p in q:
                        v = B.xform(mats[b['id']], (p[0] * B.UNIT, p[1] * B.UNIT, p[2] * B.UNIT))
                        pts.append(v)
        lo = [min(p[i] for p in pts) for i in range(3)]
        hi = [max(p[i] for p in pts) for i in range(3)]
        return lo, hi

    for nm in names:
        an = chosen[nm]
        length = float(an['length'])
        print('--- %s samples ---' % nm)
        for frac in (0.0, 0.25, 0.5, 0.75, 1.0):
            lo, hi = sample_bbox(an, length * frac)
            print('  t=%.3f x[%.3f,%.3f] y[%.3f,%.3f] z[%.3f,%.3f] size=(%.3f,%.3f,%.3f)' % (
                length * frac, lo[0], hi[0], lo[1], hi[1], lo[2], hi[2],
                hi[0] - lo[0], hi[1] - lo[1], hi[2] - lo[2]))


if __name__ == '__main__':
    main()
