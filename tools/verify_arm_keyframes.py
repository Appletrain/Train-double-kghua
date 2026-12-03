# -*- coding: utf-8 -*-
"""手臂逐关键帧独立校验（3.4.22）

目的：不再让「烘焙器 vs 预览器」共用同一套矩阵自证，而是用 **Blockbench 的相对坐标链路**
（group.position = origin − parent.origin + animPos；顶点 = v − group.origin；
parentWorld · local）独立求值源 bbmodel，再与 txt 的 **绝对枢轴链路**（运行期同一套
T(pos)·T(pivot)·R·S·T(−pivot)）逐顶点对比。

对每条手臂骨（punch_right/punch_left 全子树 + RightArm/LeftArm 双臂链）：
  · 取该骨所有通道关键帧的时间并集；
  · 在**每个关键帧时刻**比较该骨直属可见立方体的全部顶点世界坐标；
  · 报出最大误差（格）与对应时间/骨名。

用法：
  python -I tools/verify_arm_keyframes.py [bbmodel] [txt]
"""
import json
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from preview_npc_model import parse_txt, bone_mats, POS_UNIT  # noqa: E402
import bake_warden_girl as bb  # noqa: E402  仅插值与 <5.0 项目轴迁移
from bake_warden_girl import Track  # noqa: E402  仅插值求值；关键帧时刻取值与插值无关

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
DEF_BB = os.path.join(ROOT, '..', '模型动画', '监守者娘2.0.bbmodel')
DEF_TXT = os.path.join(ROOT, 'src', 'main', 'resources', 'assets', 'western_cowboy',
                       'npc_emerge_girl.txt')
ANIM = 'extra2'

# 需要逐帧核对的手臂骨（含整条子树）
ARM_ROOTS = ('punch_right', 'punch_left', 'RightArm', 'LeftArm')

# txt 的键时刻只写 6 位小数，源键 1.7916666666666667 会写成 1.791667；
# 在源键时刻直接取烘焙轨会落在 step 键前 3e-7s（左拳 scale 仍是 0）。
# 比较时给烘焙侧 +1µs，跨过这个十进制舍入（远小于 1 帧 16.7ms，无视觉意义）。
TIME_EPS = 1e-6


# ───────────────────────────── 最小矩阵工具（3×3 + 平移） ─────────────────────────────
def ident():
    return ([[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]], [0.0, 0.0, 0.0])


def mul(a, b):
    ra, ta = a
    rb, tb = b
    r = [[sum(ra[i][k] * rb[k][j] for k in range(3)) for j in range(3)] for i in range(3)]
    t = [sum(ra[i][k] * tb[k] for k in range(3)) + ta[i] for i in range(3)]
    return (r, t)


def tx(x, y, z):
    return ([[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]], [x, y, z])


def sc(x, y, z):
    return ([[x, 0.0, 0.0], [0.0, y, 0.0], [0.0, 0.0, z]], [0.0, 0.0, 0.0])


def rot_axis(axis, deg):
    a = math.radians(deg)
    c, s = math.cos(a), math.sin(a)
    if axis == 0:
        return ([[1, 0, 0], [0, c, -s], [0, s, c]], [0.0, 0.0, 0.0])
    if axis == 1:
        return ([[c, 0, s], [0, 1, 0], [-s, 0, c]], [0.0, 0.0, 0.0])
    return ([[c, -s, 0], [s, c, 0], [0, 0, 1]], [0.0, 0.0, 0.0])


def euler_zyx(rx, ry, rz):
    return mul(mul(rot_axis(2, rz), rot_axis(1, ry)), rot_axis(0, rx))


def apply(m, p):
    r, t = m
    return [sum(r[i][k] * p[k] for k in range(3)) + t[i] for i in range(3)]


def apply16(m, p):
    """preview_npc_model 的 4×4 列主序矩阵。"""
    x, y, z = p
    return [m[0] * x + m[4] * y + m[8] * z + m[12],
            m[1] * x + m[5] * y + m[9] * z + m[13],
            m[2] * x + m[6] * y + m[10] * z + m[14]]


# ───────────────────────────── 源模型：组树 / 动画 ─────────────────────────────
def load_source(path):
    d = json.load(open(path, encoding='utf-8'))
    els = {e['uuid']: e for e in d.get('elements', [])}
    groups = {}
    order = []

    def visible(it, parent_vis):
        return (parent_vis and bool(it.get('visibility', True))
                and bool(it.get('export', True)) and not it.get('hidden', False))

    def walk(o, parent_uuid=None, parent_vis=True):
        if not isinstance(o, dict) or 'children' not in o:
            return
        uuid = o.get('uuid')
        v = visible(o, parent_vis)
        g = {
            'uuid': uuid,
            'name': o.get('name'),
            'origin': [float(v2) for v2 in (o.get('origin') or (0, 0, 0))],
            'rotation': [float(v2) for v2 in (o.get('rotation') or (0, 0, 0))],
            'parent': parent_uuid,
            'elements': [els[c] for c in o.get('children', [])
                         if isinstance(c, str) and c in els and visible(els[c], v)],
            'visible': v,
        }
        groups[uuid] = g
        order.append(uuid)
        for c in o.get('children', []):
            if isinstance(c, dict):
                walk(c, uuid, v)

    for g in d.get('outliner', []):
        walk(g, None)

    anim = next(a for a in d['animations'] if a.get('name') == ANIM)
    tracks = {}  # uuid -> {channel: Track}
    old_project = bb.project_pre_5(d)

    def mk(kf):
        dp = kf['data_points'][0]
        blt = tuple(float(x) for x in kf.get('bezier_left_time', (0, 0, 0)))
        brt = tuple(float(x) for x in kf.get('bezier_right_time', (0, 0, 0)))
        blv = tuple(float(x) for x in kf.get('bezier_left_value', (0, 0, 0)))
        brv = tuple(float(x) for x in kf.get('bezier_right_value', (0, 0, 0)))
        v, blv, brv = bb.migrate_anim_value(
            kf['channel'], (float(dp['x']), float(dp['y']), float(dp['z'])),
            blv, brv, old_project)
        return {'t': float(kf['time']),
                'v': v,
                'ip': kf.get('interpolation', 'linear'),
                'blt': blt, 'brt': brt, 'blv': blv, 'brv': brv}

    for auid, an in anim['animators'].items():
        if auid not in groups:
            continue
        by_chan = {}
        for kf in (an or {}).get('keyframes') or []:
            by_chan.setdefault(kf['channel'], []).append(mk(kf))
        for chan, ks in by_chan.items():
            if chan in ('position', 'rotation', 'scale'):
                tracks.setdefault(auid, {})[chan] = Track(ks)
    return d, groups, order, tracks


def anim_values(tracks, uuid, t):
    tr = tracks.get(uuid, {})
    pos = tr['position'].sample(t) if 'position' in tr else (0.0, 0.0, 0.0)
    rot = tr['rotation'].sample(t) if 'rotation' in tr else (0.0, 0.0, 0.0)
    scl = tr['scale'].sample(t) if 'scale' in tr else (1.0, 1.0, 1.0)
    return pos, rot, scl


def descends(groups, uuid, root_uuid):
    cur = uuid
    while cur is not None:
        if cur == root_uuid:
            return True
        cur = groups[cur]['parent']
    return False


def group_world(groups, tracks, uuid, t, cache):
    if uuid in cache:
        return cache[uuid]
    g = groups[uuid]
    par = g['parent']
    pos, rot, scl = anim_values(tracks, uuid, t)
    base = g['rotation']
    # Blockbench 相对链路：position = origin − parent.origin + animPos（根组不减）
    p = [g['origin'][i] + pos[i] - (groups[par]['origin'][i] if par else 0.0) for i in range(3)]
    local = mul(tx(*p), euler_zyx(base[0] + rot[0], base[1] + rot[1], base[2] + rot[2]))
    local = mul(local, sc(*scl))
    world = local if par is None else mul(group_world(groups, tracks, par, t, cache), local)
    cache[uuid] = world
    return world


FACE_ORDER = ('north', 'east', 'south', 'west', 'up', 'down')


def face_corners(face, x0, y0, z0, x1, y1, z1):
    """Minecraft cube 六面四角（与 Blockbench/烘焙器同一面顶点约定）。"""
    if face == 'north':
        return ((x0, y1, z0), (x1, y1, z0), (x1, y0, z0), (x0, y0, z0))
    if face == 'south':
        return ((x1, y1, z1), (x0, y1, z1), (x0, y0, z1), (x1, y0, z1))
    if face == 'east':
        return ((x1, y1, z0), (x1, y1, z1), (x1, y0, z1), (x1, y0, z0))
    if face == 'west':
        return ((x0, y1, z1), (x0, y1, z0), (x0, y0, z0), (x0, y0, z1))
    if face == 'up':
        return ((x0, y1, z1), (x1, y1, z1), (x1, y1, z0), (x0, y1, z0))
    return ((x0, y0, z0), (x1, y0, z0), (x1, y0, z1), (x0, y0, z1))


def elem_vertices(e, group_origin):
    """元素**实际导出面**的顶点相对所属组：
    R(元素) (v − e.origin) + e.origin − group.origin。

    只取 texture != null 的面（null 面不烘焙、不可见；按整盒 8 角点比会误报）。
    """
    x0, y0, z0 = (float(c) for c in e['from'])
    x1, y1, z1 = (float(c) for c in e['to'])
    infl = e.get('inflate', 0)
    if isinstance(infl, (int, float)):
        ix = iy = iz = float(infl)
    else:
        ix, iy, iz = (float(c) for c in infl)
    x0, y0, z0 = x0 - ix, y0 - iy, z0 - iz
    x1, y1, z1 = x1 + ix, y1 + iy, z1 + iz
    eo = e.get('origin') or e['from']
    er = e.get('rotation') or (0, 0, 0)
    rot = euler_zyx(er[0], er[1], er[2])
    out = []
    for face in FACE_ORDER:
        f = e['faces'].get(face)
        if f is None or f.get('texture') is None:
            continue
        for p in face_corners(face, x0, y0, z0, x1, y1, z1):
            v = apply(rot, [p[0] - eo[0], p[1] - eo[1], p[2] - eo[2]])
            v = [v[i] + eo[i] - group_origin[i] for i in range(3)]
            out.append(v)
    return out


# ───────────────────────────── 烘焙 txt ─────────────────────────────
def load_baked(path):
    bounds, anim, bones, tracks, parts, groups, quads = parse_txt(path)
    import bb_anim
    tracks = {k: bb_anim.Track(v, loop_neighbor=(anim[1] == 'loop'), bid=k[0], chan=k[1])
              for k, v in tracks.items()}
    names = {}
    for line in open(path, encoding='utf-8'):
        t = line.split()
        if t and t[0] == '#' and len(t) >= 7 and t[1] == 'bone':
            names[int(t[2])] = t[7] if len(t) > 7 else None
    gid_bone = parts
    bone_quads = {}
    for gid, q in quads:
        bid = gid_bone.get(gid, -1)
        bone_quads.setdefault(bid, []).extend((v[0], v[1], v[2]) for v in q)
    return bones, tracks, names, bone_quads, anim


def main():
    import io
    sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='replace')
    bb = sys.argv[1] if len(sys.argv) > 1 else DEF_BB
    txt = sys.argv[2] if len(sys.argv) > 2 else DEF_TXT
    d, groups, order, src_tracks = load_source(bb)
    bones, b_tracks, names, bone_quads, anim = load_baked(txt)

    roots = []
    for uuid, g in groups.items():
        if g['name'] in ARM_ROOTS:
            roots.append(uuid)
    print('手臂根组：', [groups[u]['name'] for u in roots])

    # 收集每个源骨（含子树）的关键帧时间
    bone_of_group = {}
    for uuid, g in groups.items():
        nm = g['name']
        bid = next((k for k, v in names.items() if v == nm), None)
        if bid is not None:
            bone_of_group[uuid] = bid

    worst = (0.0, None)
    checks = 0
    for root in roots:
        members = [u for u in order if descends(groups, u, root)]
        for uuid in members:
            g = groups[uuid]
            if not g['visible']:
                continue
            bid = bone_of_group.get(uuid)
            if bid is None:
                print('  [跳过] 源组无对应烘焙骨：', g['name'])
                continue
            times = set()
            for tr in (src_tracks.get(uuid) or {}).values():
                times.update(tr.t)
            if not times:
                times = {0.0}
            qv = bone_quads.get(bid, [])
            for t in sorted(times):
                cache = {}
                world = group_world(groups, src_tracks, uuid, t, cache)
                src = []
                for e in g['elements']:
                    if e.get('visibility', True) is False or e.get('export', True) is False:
                        continue
                    for v in elem_vertices(e, g['origin']):
                        w = apply(world, v)
                        src.append([w[0] * POS_UNIT, w[1] * POS_UNIT, w[2] * POS_UNIT])
                if not src or not qv:
                    continue
                # 烘焙侧：绝对枢轴链 + 绝对顶点（运行期同款）
                mats = bone_mats(bones, b_tracks, t + TIME_EPS, aba='no-eps')
                m = mats[bid]
                dst = [apply16(m, v) for v in qv]   # txt 四边形已是格
                # 每个源顶点找最近的烘焙顶点（8 角点集合）
                err = 0.0
                for a in src:
                    dmin = min(math.dist(a, b) for b in dst)
                    err = max(err, dmin)
                checks += 1
                if err > worst[0]:
                    worst = (err, (g['name'], t))
                if err > 5e-4:
                    print('  ✗ %-16s t=%9.6f  最大顶点误差 %.6f 格' % (g['name'], t, err))
    print('单点校验 %d 次；最大误差 %.6f 格 @ %s' % (checks, worst[0], worst[1]))
    if worst[0] > 5e-4:
        print('FAIL')
        sys.exit(1)
    print('PASS：手臂全部关键帧与源模型逐顶点一致（≤5e-4 格）')


if __name__ == '__main__':
    main()
