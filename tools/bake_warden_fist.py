#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""监守者手臂·特殊形态（600 怒以上 / 非监守者持有时）烘焙（3.4.29，3.4.33 起双臂）。

源：``模型动画/监守者手臂600怒以上动画.bbmodel``（format 5.0 / bedrock / 512² 单贴图）。
取**左右两条**悬浮臂 ``punch_right`` + ``punch_left`` 子树（各 41 骨 / 148 元素；
参考人物 ``Root`` 丢弃——用户口径：人物模型只作为手臂与玩家的距离参考，不使用）。
3.4.29~3.4.32 只烘焙了右手，用户实机问「左手呢？」→ 3.4.33 起把左手一起写入；
三条右手动画本身对左右两侧骨骼都有完整轨道（41+41），所以直接合并同一份 txt 即可。

三条动画各自烘焙成一份完整模型 txt（运行时 NpcModelData 一份文件只带一条动画）：
  * ``右手拳击起始`` 1.16667s once → npc_fist_start.txt
  * ``右手拳击循环`` 2.0s loop      → npc_fist_loop.txt
  * ``上勾拳``       0.77083s once → npc_fist_uppercut.txt（同名两条取 loop=once 那条）

另外生成背包图标（单手握拳）：
  * models/item/warden_arm_fist.json（``ysmGlowpunch_right`` 拳头子树 14 个元素，几何居中缩放）
  * textures/entity/warden_fist.png（与悬浮臂共用同一张贴图）

坐标：模型原生空间（y 向上、正面 −z）；骨骼 pivot 写「格」（px÷16），动画 pos 原样 px。
"""
import base64
import json
import math
import os
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bake_warden_girl as B

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, '..'))
PROJ = os.path.normpath(os.path.join(ROOT, '..'))
BB_PATH = os.path.join(PROJ, '模型动画', '监守者手臂600怒以上动画.bbmodel')
ASSETS = os.path.join(ROOT, 'src', 'main', 'resources', 'assets', 'western_cowboy')
OUT_TEX = os.path.join(ASSETS, 'textures', 'entity', 'warden_fist.png')
OUT_ITEM = os.path.join(ASSETS, 'models', 'item', 'warden_arm_fist.json')

ROOT_BONE = 'punch_right'
ROOT_BONE_LEFT = 'punch_left'
FIST_BONE = 'ysmGlowpunch_right'
TEX_RL = 'western_cowboy:textures/entity/warden_fist.png'
TEX_REL = 'textures/entity/warden_fist.png'
# 模型 JSON 的材质引用是「图集 sprite 名」，不带 textures/ 前缀与 .png；
# 而 txt 的 # group 行是 RenderType 直接用的完整贴图路径。两者不能混用。
TEX_SPRITE = 'western_cowboy:entity/warden_fist'
ANIMS = [
    # (动画名, 输出 txt, loop 偏好)
    ('右手拳击起始', 'npc_fist_start.txt', 'once'),
    ('右手拳击循环', 'npc_fist_loop.txt', 'loop'),
    ('上勾拳', 'npc_fist_uppercut.txt', 'once'),
]
RESAMPLE_TOL = {'pos': 0.001, 'rot': 0.001, 'scale': 0.0004}
RESAMPLE_MAX_SUB = 10
UNIT = 1.0 / 16.0


def mat_translate(x, y, z):
    m = B.mat_identity()
    m[12], m[13], m[14] = x, y, z
    return m


def mat_scale(x, y, z):
    m = B.mat_identity()
    m[0], m[5], m[10] = x, y, z
    return m


def build_subtree(d, els, root_name):
    """按 outliner 取 root_name 子树；名字/pivot/rotation 来自 d['groups']（format 5.0）。"""
    gmeta = {g['uuid']: g for g in d.get('groups', [])}
    bones = []

    def make(it, parent):
        meta = gmeta.get(it['uuid'], {})
        bid = len(bones)
        bones.append({
            'id': bid, 'uuid': it['uuid'], 'parent': parent,
            'name': meta.get('name') or 'bone%d' % bid,
            'origin': tuple(float(c) for c in (meta.get('origin') or (0, 0, 0))),
            'rot': tuple(float(c) for c in (meta.get('rotation') or (0, 0, 0))),
            'visible': bool(meta.get('visibility', True)) and bool(meta.get('export', True)),
            'elements': [],
        })
        return bid

    def walk(items, parent, vis):
        for it in items:
            if isinstance(it, str):
                e = els.get(it)
                if e is None:
                    raise SystemExit('outliner 引用未知元素 %s' % it)
                if vis and bool(e.get('visibility', True)) and bool(e.get('export', True)):
                    bones[parent]['elements'].append(e)
                continue
            if it.get('type') == 'cube':
                if vis and bool(it.get('visibility', True)) and bool(it.get('export', True)):
                    bones[parent]['elements'].append(it)
                continue
            bid = make(it, parent)
            walk(it.get('children') or [], bid, vis and bones[bid]['visible'])

    def find(items):
        for it in items:
            if isinstance(it, str) or it.get('type') == 'cube':
                continue
            if gmeta.get(it['uuid'], {}).get('name') == root_name:
                return it
            r = find(it.get('children') or [])
            if r is not None:
                return r
        return None

    node = find(d['outliner'])
    if node is None:
        raise SystemExit('找不到骨骼：%s' % root_name)
    make(node, -1)
    walk(node.get('children') or [], 0, True)
    return bones


def build_tracks(d, bones, anim_name, prefer_loop):
    """取一条动画；同名多条按 loop 偏好选一条。只保留子树内骨骼（跳过 Root_punch 的 Molang 头动）。"""
    cands = [a for a in d.get('animations', []) if a.get('name') == anim_name]
    if not cands:
        raise SystemExit('找不到动画：%s' % anim_name)
    chosen = None
    for a in cands:
        if a.get('loop') == prefer_loop:
            chosen = a
            break
    if chosen is None:
        chosen = cands[0]
    length = float(chosen['length'])
    loop = chosen.get('loop', 'once')
    bone_by_uuid = {b['uuid']: b for b in bones}
    tracks = []
    for ak, av in chosen.get('animators', {}).items():
        b = bone_by_uuid.get(ak)
        if b is None:
            continue  # 非子树（Root_punch 头动 Molang / 参考人物）
        chans = {}
        for kf in (av.get('keyframes') or []):
            chan = kf.get('channel')
            if chan not in ('rotation', 'position', 'scale'):
                continue
            dp = kf.get('data_points') or []
            if len(dp) != 1:
                continue
            v = tuple(float(dp[0][k]) for k in ('x', 'y', 'z'))
            ip = kf.get('interpolation', 'linear')
            if ip not in B.KNOWN_INTERP:
                continue
            chans.setdefault(chan, []).append({
                't': float(kf['time']), 'v': v, 'ip': ip,
                'blt': tuple(float(x) for x in kf.get('bezier_left_time', (0, 0, 0))),
                'brt': tuple(float(x) for x in kf.get('bezier_right_time', (0, 0, 0))),
                'blv': tuple(float(x) for x in kf.get('bezier_left_value', (0, 0, 0))),
                'brv': tuple(float(x) for x in kf.get('bezier_right_value', (0, 0, 0))),
            })
        for chan, keys in chans.items():
            name = {'rotation': 'rot', 'position': 'pos', 'scale': 'scale'}[chan]
            keys.sort(key=lambda k: k['t'])
            tracks.append([b['id'], name, keys, any(k['ip'] == 'bezier' for k in keys)])
    tracks.sort(key=lambda x: (x[0], {'pos': 0, 'rot': 1, 'scale': 2}[x[1]]))

    # bezier → 自适应细分写 linear（照 bake_warden_girl.py）
    def subdivide(tr, t0, v0, t1, v1, tol, depth, out):
        if depth <= 0:
            return
        tm = (t0 + t1) * 0.5
        probes = ((tm, tr.sample(tm)),
                  ((t0 + tm) * 0.5, tr.sample((t0 + tm) * 0.5)),
                  ((tm + t1) * 0.5, tr.sample((tm + t1) * 0.5)))
        for tq, vq in probes:
            f = (tq - t0) / (t1 - t0)
            lin = tuple(v0[i] + (v1[i] - v0[i]) * f for i in range(3))
            if max(abs(vq[i] - lin[i]) for i in range(3)) > tol:
                break
        else:
            return
        tm = (t0 + t1) * 0.5
        vm = tr.sample(tm)
        subdivide(tr, t0, v0, tm, vm, tol, depth - 1, out)
        out.append((tm, vm, 'linear'))
        subdivide(tr, tm, vm, t1, v1, tol, depth - 1, out)

    out_tracks = []
    for bid, chan, keys, has_bez in tracks:
        if not has_bez:
            out_tracks.append((bid, chan, [(k['t'], k['v'], k['ip']) for k in keys]))
            continue
        tr = B.Track(keys, loop_neighbor=(loop == 'loop'))
        tol = RESAMPLE_TOL[chan]
        out = []
        for i in range(len(keys) - 1):
            k0, k1 = keys[i], keys[i + 1]
            if k0['ip'] == 'step' or k1['t'] - k0['t'] <= 1e-9:
                out.append((k0['t'], k0['v'], 'step'))
                continue
            out.append((k0['t'], k0['v'], 'linear'))
            subdivide(tr, k0['t'], k0['v'], k1['t'], k1['v'], tol, RESAMPLE_MAX_SUB, out)
        out.append((keys[-1]['t'], keys[-1]['v'], 'linear'))
        out_tracks.append((bid, chan, out))
    return length, loop, out_tracks


def animated_bounds(bones, tracks, t):
    """按运行时同一套矩阵求 t 时刻的包围盒（格），用于校验悬浮位置。"""
    by_id = {b['id']: b for b in bones}
    chan = {}
    for bid, name, keys in tracks:
        chan.setdefault(bid, {})[name] = keys

    def sample(keys, tt):
        if not keys:
            return (0.0, 0.0, 0.0)
        if tt <= keys[0][0]:
            return keys[0][1]
        for i in range(len(keys) - 1):
            t0, v0, _ = keys[i]
            t1, v1, ip = keys[i + 1]
            if tt <= t1 + 1e-12:
                if ip == 'step' or t1 - t0 <= 1e-12:
                    return v0
                f = (tt - t0) / (t1 - t0)
                return tuple(v0[j] + (v1[j] - v0[j]) * f for j in range(3))
        return keys[-1][1]

    mats = {}

    def mat_of(b):
        pos = sample(chan.get(b['id'], {}).get('pos'), t)
        out_rot = sample(chan.get(b['id'], {}).get('rot'), t)
        sc = sample(chan.get(b['id'], {}).get('scale'), t) if chan.get(b['id'], {}).get('scale') else (1.0, 1.0, 1.0)
        rot = [b['rot'][i] + out_rot[i] for i in range(3)]
        m = B.mat_identity()
        m = B.mat_mul(m, mat_translate(pos[0] * UNIT, pos[1] * UNIT, pos[2] * UNIT))
        m = B.mat_mul(m, mat_translate(b['origin'][0] * UNIT, b['origin'][1] * UNIT, b['origin'][2] * UNIT))
        m = B.mat_mul(m, B.euler_zyx(math.radians(rot[0]), math.radians(rot[1]), math.radians(rot[2])))
        m = B.mat_mul(m, mat_scale(sc[0], sc[1], sc[2]))
        m = B.mat_mul(m, mat_translate(-b['origin'][0] * UNIT, -b['origin'][1] * UNIT, -b['origin'][2] * UNIT))
        if b['parent'] >= 0:
            m = B.mat_mul(mats[b['parent']], m)
        mats[b['id']] = m

    def build(bid):
        b = by_id[bid]
        if b['parent'] >= 0 and b['parent'] not in mats:
            build(b['parent'])
        mat_of(b)

    for b in bones:
        build(b['id'])

    pts = []
    for b in bones:
        for el in b['elements']:
            for _face, q, _ti in B.face_quads(el, 512.0, 512.0,
                                             {'null_faces': 0, 'quads': 0, 'elements': 0}):
                for p in q:
                    pts.append(B.xform(mats[b['id']], (p[0] * UNIT, p[1] * UNIT, p[2] * UNIT)))
    lo = [min(p[i] for p in pts) for i in range(3)]
    hi = [max(p[i] for p in pts) for i in range(3)]
    return lo, hi


def write_txt(path, title, length, loop, bounds, bones, tracks, quads, group_order):
    lines = [
        '# western_cowboy warden floating fist (%s, baked by tools/bake_warden_fist.py)' % title,
        '# 坐标：模型原生空间（y 向上、正面 −z）；pivot=格（px÷16）；动画 pos=px；时间=秒',
        '# bounds %.6f %.6f %.6f %.6f %.6f %.6f' % tuple(bounds),
        '# anim %.6f %s' % (length, loop),
        '# units rot=deg pos=px scale=1 time=s bone=blk',
    ]
    for b in bones:
        name = ''.join(ch if not ch.isspace() else '_' for ch in b['name'])
        lines.append('# bone %d %d %.6f %.6f %.6f %s' % (
            b['id'], b['parent'], *(c * UNIT for c in b['origin']), name))
    for bid, r in [(b['id'], b['rot']) for b in bones if any(c != 0.0 for c in b['rot'])]:
        lines.append('# srot %d %.6f %.6f %.6f' % (bid, r[0], r[1], r[2]))
    for bid, chan, keys in tracks:
        parts = ['# track %d %s %d' % (bid, chan, len(keys))]
        for t, v, ip in keys:
            parts.append('%.6f %.6f %.6f %.6f %s' % (t, v[0], v[1], v[2], ip))
        lines.append(' '.join(parts))
    for gid, bid in group_order:
        lines.append('# group %d cutout 255 255 255 255 %s' % (gid, TEX_RL))
        lines.append('# part %d %d' % (gid, bid))
    for gid, _bid, q in quads:
        parts = [str(gid)]
        for (x, y, z, u, v) in q:
            parts.extend(('%.6f' % (x * UNIT), '%.6f' % (y * UNIT), '%.6f' % (z * UNIT),
                          '%.6f' % u, '%.6f' % v))
        lines.append(' '.join(parts))
    with open(path, 'w', encoding='utf-8', newline='\n') as f:
        f.write('\n'.join(lines) + '\n')
    print('已写入 %s（%d 行 / %.1f KB）' % (path, len(lines), os.path.getsize(path) / 1024.0))


def write_item_model(d, els, fist_name, out_path, texture_size):
    """拳头子树 → 原版 item model JSON（几何居中到 (8,8,8) 并缩放到图标大小）。"""
    gmeta = {g['uuid']: g for g in d.get('groups', [])}
    bones = build_subtree(d, els, fist_name)
    elems = [e for b in bones for e in b['elements']]
    if not elems:
        raise SystemExit('拳头子树没有元素')

    lo = [min(float(e['from'][i]) for e in elems) for i in range(3)]
    hi = [max(float(e['to'][i]) for e in elems) for i in range(3)]
    center = [(lo[i] + hi[i]) * 0.5 for i in range(3)]
    size = [hi[i] - lo[i] for i in range(3)]
    scale = min(10.0 / max(size[0], 1e-6), 10.0 / max(size[1], 1e-6), 10.0 / max(size[2], 1e-6))
    print('拳头 bbox from=%s to=%s 归一化 scale=%.4f' % (lo, hi, scale))

    def conv(v, axis):
        return round((float(v) - center[axis]) * scale + 8.0, 4)

    elements = []
    for el in elems:
        faces = {}
        for face, fv in (el.get('faces') or {}).items():
            uv = fv.get('uv')
            if uv is None:
                continue
            faces[face] = {
                'uv': [round(float(uv[0]) * 16.0 / texture_size, 4),
                       round(float(uv[1]) * 16.0 / texture_size, 4),
                       round(float(uv[2]) * 16.0 / texture_size, 4),
                       round(float(uv[3]) * 16.0 / texture_size, 4)],
                'texture': '#0',
            }
        if not faces:
            continue
        elements.append({
            'from': [conv(el['from'][0], 0), conv(el['from'][1], 1), conv(el['from'][2], 2)],
            'to': [conv(el['to'][0], 0), conv(el['to'][1], 1), conv(el['to'][2], 2)],
            'faces': faces,
        })

    model = {
        'credit': 'Western Cowboy warden arm special form fist (baked from 模型动画/监守者手臂600怒以上动画.bbmodel)',
        'parent': 'block/block',
        'ambientocclusion': True,
        'gui_light': 'front',
        'texture_size': [512, 512],
        'textures': {'0': TEX_SPRITE, 'particle': TEX_SPRITE},
        'display': {
            # 模型正面（拳面）朝 −z；GUI 相机从 +z 看，y≈180 才看得到拳峰，
            # 再加 20° 侧转/18° 俯角露出体积。
            'gui': {'rotation': [18, 200, 0], 'translation': [0, 0, 0], 'scale': [1, 1, 1]},
            'ground': {'rotation': [0, 0, 0], 'translation': [0, -0.25, 0], 'scale': [0.5, 0.5, 0.5]},
            'fixed': {'rotation': [0, 180, 0], 'translation': [0, 0, 0], 'scale': [0.5, 0.5, 0.5]},
            'thirdperson_righthand': {'rotation': [0, 0, 0], 'translation': [0, 0, 0], 'scale': [0.4, 0.4, 0.4]},
            'thirdperson_lefthand': {'rotation': [0, 0, 0], 'translation': [0, 0, 0], 'scale': [0.4, 0.4, 0.4]},
            'firstperson_righthand': {'rotation': [0, 0, 0], 'translation': [0, 0, 0], 'scale': [0.4, 0.4, 0.4]},
            'firstperson_lefthand': {'rotation': [0, 0, 0], 'translation': [0, 0, 0], 'scale': [0.4, 0.4, 0.4]},
        },
        'elements': elements,
    }
    with open(out_path, 'w', encoding='utf-8', newline='\n') as f:
        json.dump(model, f, ensure_ascii=False, indent=2)
        f.write('\n')
    print('已写入 %s（%d 元素 / %.1f KB）' % (out_path, len(elements), os.path.getsize(out_path) / 1024.0))


def main():
    with open(BB_PATH, encoding='utf-8') as f:
        d = json.load(f)
    meta = d.get('meta') or {}
    print('format %s / elements %d / animations %d' % (
        meta.get('format_version'), len(d['elements']), len(d['animations'])))
    assert str(meta.get('format_version', '')).startswith('5.'), '此模型应为 format 5.0'
    tex = d['textures'][0]
    raw = base64.b64decode(tex['source'].split(',', 1)[1])
    assert raw[:8] == b'\x89PNG\r\n\x1a\n'
    tw, th = struct.unpack('>II', raw[16:24])
    print('贴图 %s %dx%d' % (tex.get('name'), tw, th))
    els = {e['uuid']: e for e in d['elements']}

    bones = build_subtree(d, els, ROOT_BONE)
    left = build_subtree(d, els, ROOT_BONE_LEFT)
    # 两棵子树各自从 0 编号，合并时把左手整体平移；根骨 parent=-1 保持
    offset = len(bones)
    for b in left:
        b['id'] += offset
        if b['parent'] >= 0:
            b['parent'] += offset
    bones += left
    print('子树 %s+%s：%d 骨 / %d 元素' % (
        ROOT_BONE, ROOT_BONE_LEFT, len(bones), sum(len(b['elements']) for b in bones)))
    srots = [b for b in bones if any(c != 0.0 for c in b['rot'])]
    print('静态旋转 %d 根' % len(srots))

    # 元素 → 四边形 + 分组
    counts = {'null_faces': 0, 'quads': 0, 'elements': 0}
    quads = []
    group_order = []
    group_index = {}
    for b in bones:
        for el in b['elements']:
            counts['elements'] += 1
            for _face, pts, tidx in B.face_quads(el, float(tw), float(th), counts):
                assert tidx == 0, '非 0 贴图索引：%s' % tidx
                if b['id'] not in group_index:
                    group_index[b['id']] = len(group_order)
                    group_order.append((len(group_order), b['id']))
                quads.append((group_index[b['id']], b['id'], pts))
                counts['quads'] += 1
    print('元素 %d → 四边形 %d（空贴图面 %d）' % (counts['elements'], counts['quads'], counts['null_faces']))

    os.makedirs(os.path.dirname(OUT_TEX), exist_ok=True)
    with open(OUT_TEX, 'wb') as f:
        f.write(raw)

    for anim_name, fname, prefer in ANIMS:
        length, loop, tracks = build_tracks(d, bones, anim_name, prefer)
        print('%s：%.5fs loop=%s 轨道 %d' % (anim_name, length, loop, len(tracks)))
        lo, hi = animated_bounds(bones, tracks, 0.0)
        print('  t=0 bounds x[%.3f,%.3f] y[%.3f,%.3f] z[%.3f,%.3f]' % (
            lo[0], hi[0], lo[1], hi[1], lo[2], hi[2]))
        all_lo = [0.0, 0.0, 0.0]
        all_hi = [0.0, 0.0, 0.0]
        # 包围盒写全动画：给运行时/文档参考
        first = True
        for i in range(21):
            t = length * i / 20.0
            a, b = animated_bounds(bones, tracks, t)
            if first:
                all_lo, all_hi = list(a), list(b)
                first = False
            else:
                all_lo = [min(all_lo[j], a[j]) for j in range(3)]
                all_hi = [max(all_hi[j], b[j]) for j in range(3)]
        print('  全段 bounds x[%.3f,%.3f] y[%.3f,%.3f] z[%.3f,%.3f]' % (
            all_lo[0], all_hi[0], all_lo[1], all_hi[1], all_lo[2], all_hi[2]))
        write_txt(os.path.join(ASSETS, fname), anim_name, length, loop,
                  (all_lo[0], all_lo[1], all_lo[2], all_hi[0], all_hi[1], all_hi[2]),
                  bones, tracks, quads, group_order)

    write_item_model(d, els, FIST_BONE, OUT_ITEM, float(tw))
    print('贴图 %s %d B' % (OUT_TEX, os.path.getsize(OUT_TEX)))


if __name__ == '__main__':
    main()
