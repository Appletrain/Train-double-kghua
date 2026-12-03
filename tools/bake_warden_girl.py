#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""监守者娘 2.0（Blockbench 4.5 / bedrock）→ 运行时模型 txt（3.4.17）。

源：``模型动画/监守者娘2.0.bbmodel`` 的 ``extra2`` 动画（length 6.708333s = 161/24，loop=hold）
产物：
  src/main/resources/assets/western_cowboy/npc_emerge_girl.txt
  src/main/resources/assets/western_cowboy/textures/entity/warden_girl.png

与既有 bake_npc_model.py / bb_anim.py 的差异（本模型特有）：
  * format 4.5：组内联在 outliner（无顶层 groups），元素以 **UUID 字符串** 引用 d['elements']；
  * 可见性：组 visibility+export 逐级继承，隐藏分支（Emotions/Skill/LeftRing/Backgrounds）整棵跳过；
  * 元素级 rotation：Blockbench mesh.position=origin、几何顶点 = from/to − origin，元素先绕
    origin 旋转再进骨骼变换 → 烘焙时 p' = origin + R_zyx(rx,ry,rz)·(p−origin)；
  * 组静态 rotation（10 根）：Blockbench 把动画角 **加到** 静态角（displayRotation 逐轴 +=）
    → 新增 ``# srot <boneId> <rx> <ry> <rz>``（Java NpcModelData 3.4.17 解析）；
  * 插值：源含 bezier 1009 键。运行时求值器只支持 linear/catmullrom/step，故 **含 bezier 的
    通道** 用 Blockbench-exact 求值器（含 getBezierLerp 的 201 点最近点反解）以 60Hz 重采样，
    写回 linear；其余通道保留原生键，由 Java/bb_anim 同规求值。

坐标：模型原生空间（y 向上、正面 −z）；骨骼 pivot 写「格」（px÷16），动画 pos 原样写 px。
"""
import base64
import bisect
import json
import math
import os
import struct
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, '..'))
PROJ = os.path.normpath(os.path.join(ROOT, '..'))
BB_PATH = os.path.join(PROJ, '模型动画', '监守者娘2.0.bbmodel')
ASSETS = os.path.join(ROOT, 'src', 'main', 'resources', 'assets', 'western_cowboy')
OUT_TXT = os.path.join(ASSETS, 'npc_emerge_girl.txt')
OUT_TEX = os.path.join(ASSETS, 'textures', 'entity', 'warden_girl.png')

ANIM_NAME = 'extra2'
TEX_RL = 'western_cowboy:textures/entity/warden_girl.png'
TEX_REL = 'textures/entity/warden_girl.png'
UNIT = 1.0 / 16.0
# bezier 段自适应细分：midpoint 偏差（pos=px / rot=deg）超过该值就二分，
# 保证 txt 里 linear 键的折线重建足够密（60Hz 定步长在极陡的 punch 段仍有 ~1° 误差）。
RESAMPLE_TOL = {'pos': 0.001, 'rot': 0.001, 'scale': 0.0004}
RESAMPLE_MAX_SUB = 10
EPS = 1.0 / 1200.0
FACE_ORDER = ('north', 'east', 'south', 'west', 'up', 'down')
KNOWN_INTERP = ('linear', 'catmullrom', 'step', 'bezier')

# ────────────────────────── 双臂时间重映射（已停用，代码保留备查） ──────────────────────────
# 3.4.20 曾把 Root_punch 两条手臂的源时间 [start, 3.3333s] 线性压到 [1.0s, 3.3333s]，
# 让「双手入土保持 → 破土」在目标时间轴上更慢；但这样 1.0~3.3333s 内的手臂姿态
# 与 extra2 同时刻不一致（逐帧校验最大偏差 5.3 格），视觉上手臂会贴近身体。
# 3.4.22 用户口径：手臂每一个关键帧都必须与 extra2 完全一致 → 停用时间重映射，
# 按源时间轴 1:1 烘焙（前置 1s 冻结由运行期 EMERGE_FREEZE_SECONDS 提供，不改动画时间轴）。
ARM_TIME_WARP = False
ARM_HOLD_SECONDS = 1.0
ARM_SYNC_SECONDS = 3.333333333333333
ARM_SOURCE_START = {
    'punch_right': 0.0,
    'punch_left': 1.7916666666666665,  # 左拳源动画 scale 0→1 的时刻
}


def project_pre_5(d):
    """bbmodel 项目格式 < 5.0：Blockbench 载入时会把动画的 X（pos/rot）与 Y（rot）
    取反（js/formats/bbmodel.js processCompatibility）。4.5 的显示端同样按
    displayPosition x 取反、displayRotation x/y 取反。烘焙必须照做。"""
    ver = str((d.get('meta') or {}).get('format_version', '5.0'))
    try:
        nums = tuple(int(x) for x in ver.split('.')[:2])
    except ValueError:
        return False
    return nums < (5, 0)


def migrate_anim_value(chan, v, blv, brv, old_project):
    """把 <5.0 项目的原始关键帧值换算到当前 Blockbench 语义（数值直接取反，
    与 util/molang.invertMolang 对数字的行为一致）。scale 不受影响。"""
    if not old_project:
        return v, blv, brv
    if chan == 'position':
        v = (-v[0], v[1], v[2])
        blv = (-blv[0], blv[1], blv[2])
        brv = (-brv[0], brv[1], brv[2])
    elif chan == 'rotation':
        v = (-v[0], -v[1], v[2])
        blv = (-blv[0], -blv[1], blv[2])
        brv = (-brv[0], -brv[1], brv[2])
    return v, blv, brv


def arm_time(root_name, t):
    """目标（txt/运行时）时间 → 源 bbmodel 动画时间。"""
    if not ARM_TIME_WARP:
        return t
    a = ARM_SOURCE_START[root_name]
    if t <= ARM_HOLD_SECONDS:
        return 0.0
    if t >= ARM_SYNC_SECONDS:
        return t
    return a + (t - ARM_HOLD_SECONDS) * (ARM_SYNC_SECONDS - a) / (ARM_SYNC_SECONDS - ARM_HOLD_SECONDS)


# ────────────────────────── 4×4 矩阵（列主序，照 bake_npc_model.py） ──────────────────────────
def mat_identity():
    return [1.0 if i % 5 == 0 else 0.0 for i in range(16)]


def mat_mul(a, b):
    out = [0.0] * 16
    for c in range(4):
        for r in range(4):
            out[c * 4 + r] = (a[r] * b[c * 4] + a[4 + r] * b[c * 4 + 1]
                              + a[8 + r] * b[c * 4 + 2] + a[12 + r] * b[c * 4 + 3])
    return out


def mat_rot_axis(axis, deg):
    c, s = math.cos(math.radians(deg)), math.sin(math.radians(deg))
    m = mat_identity()
    if axis == 'x':
        m[5], m[6], m[9], m[10] = c, s, -s, c
    elif axis == 'y':
        m[0], m[2], m[8], m[10] = c, -s, s, c
    else:
        m[0], m[1], m[4], m[5] = c, s, -s, c
    return m


def euler_zyx(rx, ry, rz):
    """three.js Euler 'ZYX' = Rz·Ry·Rx（Blockbench Format.euler_order 默认）。"""
    return mat_mul(mat_mul(mat_rot_axis('z', rz), mat_rot_axis('y', ry)), mat_rot_axis('x', rx))


def xform(m, v):
    x, y, z = v
    return (m[0] * x + m[4] * y + m[8] * z + m[12],
            m[1] * x + m[5] * y + m[9] * z + m[13],
            m[2] * x + m[6] * y + m[10] * z + m[14])


# ────────────────────────── Blockbench-exact 通道求值（含 bezier） ──────────────────────────
class Track:
    """单通道轨道；keys=[dict(t,v,ip,blt,brt,blv,brv)]，构造期稳定排序。

    分支序逐行照抄 timeline_animators.js:424-560（bedrock 无四元数插值）：
      键上 o → 键上 r → step → 尾键后 → 首键前 → catmullrom（任一侧）→ bezier（任一侧）→ lerp。
    """

    __slots__ = ('n', 't', 'x', 'y', 'z', 'ip', 'blt', 'brt', 'blv', 'brv', 'loop_neighbor')

    def __init__(self, keys, loop_neighbor=False):
        order = sorted(range(len(keys)), key=lambda i: keys[i]['t'])
        k = [keys[i] for i in order]
        self.n = len(k)
        self.t = [float(a['t']) for a in k]
        self.x = [float(a['v'][0]) for a in k]
        self.y = [float(a['v'][1]) for a in k]
        self.z = [float(a['v'][2]) for a in k]
        self.ip = [a['ip'] for a in k]
        self.blt = [a['blt'] for a in k]
        self.brt = [a['brt'] for a in k]
        self.blv = [a['blv'] for a in k]
        self.brv = [a['brv'] for a in k]
        self.loop_neighbor = bool(loop_neighbor)

    def _locate(self, a):
        r = bisect.bisect_left(self.t, a)
        return (r - 1 if r > 0 else -1), (r if r < self.n else -1)

    def _branch(self, a):
        o, r = self._locate(a)
        h = 0.0
        if o >= 0 and r >= 0:
            span = self.t[r] - self.t[o]
            h = (a - self.t[o]) / span if span > 0.0 else 0.0
        if o >= 0 and abs(self.t[o] - a) < EPS:
            return 'o', o, r, h
        if r >= 0 and abs(self.t[r] - a) < EPS:
            return 'r', o, r, h
        if o >= 0 and self.ip[o] == 'step':
            return 'step', o, r, h
        if o >= 0 and r < 0:
            return 'tail', o, r, h
        if o < 0 and r >= 0:
            return 'head', o, r, h
        if o < 0 and r < 0:
            return 'none', o, r, h
        if self.ip[o] == 'catmullrom' or self.ip[r] == 'catmullrom':
            return 'cr', o, r, h
        if self.ip[o] == 'bezier' or self.ip[r] == 'bezier':
            return 'bezier', o, r, h
        return 'lerp', o, r, h

    def _cr_sample(self, o, r, h):
        n = self.n
        y = o
        while y - 1 >= 0 and self.t[y - 1] == self.t[o]:
            y -= 1
        ti = y - 1
        if ti < 0:
            ti = (n - 2) if (self.loop_neighbor and n >= 3) else -1
        bi = y + 2
        if bi >= n:
            # Blockbench 的 B 环绕替代只在 loop 动画里生效（timeline_animators.js）
            bi = 1 if (self.loop_neighbor and n >= 3) else -1
        idxs = ([ti] if ti >= 0 else []) + [o, r] + ([bi] if bi >= 0 else [])
        cnt = len(idxs)
        c = (h + (1.0 if ti >= 0 else 0.0)) / (cnt - 1)
        p = (cnt - 1) * c
        i0 = max(0, min(int(math.floor(p)), cnt - 1))
        w = p - math.floor(p)
        j0, j1 = max(0, i0 - 1), i0
        j2, j3 = min(cnt - 1, i0 + 1), min(cnt - 1, i0 + 2)
        out = []
        for arr in (self.x, self.y, self.z):
            v0, v1, v2, v3 = arr[idxs[j0]], arr[idxs[j1]], arr[idxs[j2]], arr[idxs[j3]]
            out.append(0.5 * ((2.0 * v1) + (-v0 + v2) * w
                              + (2.0 * v0 - 5.0 * v1 + 4.0 * v2 - v3) * w * w
                              + (-v0 + 3.0 * v1 - 3.0 * v2 + v3) * w * w * w))
        return tuple(out)

    def _bezier_sample(self, o, r, h):
        """Keyframe.getBezierLerp 逐行复刻（keyframe.js:240-281）。"""
        out = []
        gap = self.t[r] - self.t[o]
        for ax in range(3):
            vb = (self.x[o], self.y[o], self.z[o])[ax]
            va = (self.x[r], self.y[r], self.z[r])[ax]
            thb = max(0.0, min(gap, float(self.brt[o][ax] or 0.0)))
            tha = max(-gap, min(0.0, float(self.blt[r][ax] or 0.0)))
            p1y = (vb + float(self.brv[o][ax])) or 0.0
            p2y = (va + float(self.blv[r][ax])) or 0.0
            x0, y0 = self.t[o], vb
            x1, y1 = self.t[o] + thb, p1y
            x2, y2 = self.t[r] + tha, p2y
            x3, y3 = self.t[r], va
            tt = self.t[o] + gap * h
            pts = []
            for i in range(201):
                u = i / 200.0
                m = 1.0 - u
                bx = (m * m * m * x0 + 3.0 * m * m * u * x1
                      + 3.0 * m * u * u * x2 + u * u * u * x3)
                by = (m * m * m * y0 + 3.0 * m * m * u * y1
                      + 3.0 * m * u * u * y2 + u * u * u * y3)
                pts.append((bx, by))
            bi, bd = -1, float('inf')
            for i, (px, _py) in enumerate(pts):
                d = abs(px - tt)
                if d < bd:
                    bd, bi = d, i
            si, sd = -1, float('inf')
            for i, (px, _py) in enumerate(pts):
                if i == bi:
                    continue
                d = abs(px - tt)
                if d < sd:
                    sd, si = d, i
            ax0, ay0 = pts[bi]
            ax1, ay1 = pts[si]
            m = (tt - ax0) / (ax1 - ax0) if ax1 != ax0 else 0.0
            m = max(0.0, min(1.0, m))
            out.append(ay0 + (ay1 - ay0) * m)
        return tuple(out)

    def sample(self, a):
        if self.n == 0:
            return (0.0, 0.0, 0.0)
        lbl, o, r, h = self._branch(a)
        if lbl in ('o', 'step', 'tail'):
            return (self.x[o], self.y[o], self.z[o])
        if lbl in ('r', 'head'):
            return (self.x[r], self.y[r], self.z[r])
        if lbl == 'none':
            return (0.0, 0.0, 0.0)
        if lbl == 'cr':
            return self._cr_sample(o, r, h)
        if lbl == 'bezier':
            return self._bezier_sample(o, r, h)
        return (self.x[o] + (self.x[r] - self.x[o]) * h,
                self.y[o] + (self.y[r] - self.y[o]) * h,
                self.z[o] + (self.z[r] - self.z[o]) * h)


# ────────────────────────── 元素 → 四边形 ──────────────────────────
def face_quads(el, uw, vh, counts):
    """cube → [(face, [(x,y,z,u,v)×4], texId)]（映射表照 bake_npc_model.face_quads）。"""
    x0, y0, z0 = (float(c) for c in el['from'])
    x1, y1, z1 = (float(c) for c in el['to'])
    infl = el.get('inflate', 0)
    if isinstance(infl, (int, float)):
        ix = iy = iz = float(infl)
    else:
        ix, iy, iz = (float(c) for c in infl)
    x0, y0, z0 = x0 - ix, y0 - iy, z0 - iz
    x1, y1, z1 = x1 + ix, y1 + iy, z1 + iz
    out = []
    r = el.get('rotation') or (0, 0, 0)
    rx, ry, rz = (float(c) for c in r)
    rotate = (rx != 0.0 or ry != 0.0 or rz != 0.0)
    mat = euler_zyx(rx, ry, rz) if rotate else None
    ox, oy, oz = (float(c) for c in el.get('origin') or (0, 0, 0))
    for face in FACE_ORDER:
        f = el['faces'].get(face)
        if f is None:
            continue
        tex = f.get('texture', 0)
        if tex is None:
            counts['null_faces'] += 1
            continue
        tex = int(tex)
        uv = f['uv']
        umin, umax = min(float(uv[0]), float(uv[2])), max(float(uv[0]), float(uv[2]))
        vmin, vmax = min(float(uv[1]), float(uv[3])), max(float(uv[1]), float(uv[3]))
        if face == 'north':
            pts = ((x0, y1, z0, umax, vmin), (x1, y1, z0, umin, vmin),
                   (x1, y0, z0, umin, vmax), (x0, y0, z0, umax, vmax))
        elif face == 'south':
            pts = ((x1, y1, z1, umin, vmin), (x0, y1, z1, umax, vmin),
                   (x0, y0, z1, umax, vmax), (x1, y0, z1, umin, vmax))
        elif face == 'east':
            pts = ((x1, y1, z0, umax, vmin), (x1, y1, z1, umin, vmin),
                   (x1, y0, z1, umin, vmax), (x1, y0, z0, umax, vmax))
        elif face == 'west':
            pts = ((x0, y1, z1, umax, vmin), (x0, y1, z0, umin, vmin),
                   (x0, y0, z0, umin, vmax), (x0, y0, z1, umax, vmax))
        elif face == 'up':
            pts = ((x0, y1, z1, umax, vmin), (x1, y1, z1, umin, vmin),
                   (x1, y1, z0, umin, vmax), (x0, y1, z0, umax, vmax))
        else:  # down
            pts = ((x0, y0, z0, umax, vmax), (x1, y0, z0, umin, vmax),
                   (x1, y0, z1, umin, vmin), (x0, y0, z1, umax, vmin))
        if rotate:
            pts = tuple((*xform(mat, (px - ox, py - oy, pz - oz)), u, v)
                        for (px, py, pz, u, v) in pts)
            pts = tuple((px + ox, py + oy, pz + oz, u, v) for (px, py, pz, u, v) in pts)
        pts = tuple((px, py, pz, u / uw, v / vh) for (px, py, pz, u, v) in pts)
        out.append((face, pts, tex))
    return out


# ────────────────────────── 烘焙 ──────────────────────────
def main():
    with open(BB_PATH, encoding='utf-8') as f:
        d = json.load(f)
    meta = d.get('meta') or {}
    assert str(meta.get('format_version', '')).startswith('4.'), meta
    assert meta.get('model_format') == 'bedrock', meta.get('model_format')
    res = d.get('resolution') or {'width': 512, 'height': 512}
    textures = d['textures']
    tex = textures[0]
    assert len(textures) == 1, '贴图数意外：%d' % len(textures)
    raw = base64.b64decode(tex['source'].split(',', 1)[1])
    assert raw[:8] == b'\x89PNG\r\n\x1a\n'
    tw, th = struct.unpack('>II', raw[16:24])
    uw = float(tex.get('uv_width') or res['width'])
    vh = float(tex.get('uv_height') or res['height'])
    assert (tw, th) == (int(uw), int(vh)), 'uv 空间与 PNG 尺寸不符 %s/%s vs %dx%d' % (uw, vh, tw, th)
    print('贴图 %s %dx%d（uv 空间 %.0fx%.0f）' % (tex.get('name'), tw, th, uw, vh))

    els = {e['uuid']: e for e in d['elements']}
    groups_meta = {}          # uuid -> {name, origin, rotation}
    bones = []                # [{id,uuid,parent,name,origin,rot,elements:[]}]
    hidden = {'groups': 0, 'elements': 0}

    def walk(items, parent, vis):
        for it in items:
            if isinstance(it, str):
                e = els.get(it)
                assert e is not None, 'outliner 引用未知元素 %s' % it
                if vis and bool(e.get('visibility', True)) and bool(e.get('export', True)):
                    bones[parent]['elements'].append(e)
                else:
                    hidden['elements'] += 1
                continue
            if it.get('type') == 'cube':
                if vis and bool(it.get('visibility', True)) and bool(it.get('export', True)):
                    bones[parent]['elements'].append(it)
                else:
                    hidden['elements'] += 1
                continue
            v = vis and bool(it.get('visibility', True)) and bool(it.get('export', True))
            if not v:
                hidden['groups'] += 1
            bid = len(bones)
            bones.append({'id': bid, 'uuid': it['uuid'], 'parent': parent,
                          'name': it.get('name') or 'bone%d' % bid,
                          'origin': tuple(float(c) for c in (it.get('origin') or (0, 0, 0))),
                          'rot': tuple(float(c) for c in (it.get('rotation') or (0, 0, 0))),
                          'elements': [], 'visible': v})
            walk(it.get('children', []), bid, v)

    walk(d['outliner'], -1, True)
    visible_bones = [b for b in bones if b['visible']]
    assert len(visible_bones) == 151, '可见骨骼数 %d' % len(visible_bones)
    # 父先序 + 可见性继承保证：隐藏父的子树不会出现可见子骨
    for b in visible_bones:
        if b['parent'] >= 0:
            assert bones[b['parent']]['visible'], '可见骨挂在隐藏父下：%s' % b['name']
    print('骨骼 %d（隐藏组 %d / 隐藏元素 %d）' % (len(visible_bones), hidden['groups'], hidden['elements']))

    # 元素 → 四边形（按骨骼 DFS × outliner 序 × 面序；gid = 骨骼首现序，单贴图）
    counts = {'null_faces': 0, 'quads': 0, 'elements': 0}
    quads = []                # (gid, boneId, quad)
    group_order = []          # [(gid, boneId)]
    group_index = {}
    for b in bones:
        if not b['visible']:
            continue
        for el in b['elements']:
            counts['elements'] += 1
            for _face, pts, tidx in face_quads(el, uw, vh, counts):
                assert tidx == 0, '非 0 贴图索引：%s' % tidx
                if b['id'] not in group_index:
                    group_index[b['id']] = len(group_order)
                    group_order.append((len(group_order), b['id']))
                quads.append((group_index[b['id']], b['id'], pts))
                counts['quads'] += 1
    assert counts['elements'] == 538, '可见元素 %d' % counts['elements']
    assert counts['quads'] == 3220, '可见面 %d' % counts['quads']
    assert counts['null_faces'] == 8, '空贴图面 %d' % counts['null_faces']
    print('元素 %d → 四边形 %d（跳过空贴图面 %d）' % (counts['elements'], counts['quads'], counts['null_faces']))

    # 动画
    anims = [a for a in d.get('animations', []) if a.get('name') == ANIM_NAME]
    assert len(anims) == 1, '同名动画 %d 条' % len(anims)
    an = anims[0]
    length = float(an['length'])
    loop = an.get('loop', 'once')
    assert loop in ('once', 'hold', 'loop'), loop
    assert abs(length - 6.708333333333333) < 1e-9, '动画长度 %.9f' % length
    print('动画 %s：%.9fs loop=%s，animators %d' % (ANIM_NAME, length, loop, len(an['animators'])))

    old_project = project_pre_5(d)
    if old_project:
        print('项目格式 %s < 5.0：按 Blockbench 迁移取反 动画X（pos/rot）与 Y（rot）'
              % d['meta'].get('format_version'))
    bone_by_uuid = {b['uuid']: b for b in bones}
    tracks = []               # (bid, chan, [keys], any_bezier)
    for ak, av in an['animators'].items():
        b = bone_by_uuid.get(ak)
        if b is None:
            continue
        if not b['visible']:
            continue
        chans = {}
        for kf in av['keyframes']:
            chan = kf['channel']
            assert chan in ('rotation', 'position', 'scale'), chan
            dp = kf['data_points']
            assert len(dp) == 1, '多 data_point 未支持'
            v = (float(dp[0]['x']), float(dp[0]['y']), float(dp[0]['z']))
            ip = kf.get('interpolation', 'linear')
            assert ip in KNOWN_INTERP, '未知插值 %r' % ip
            blt = tuple(float(x) for x in kf.get('bezier_left_time', (0, 0, 0)))
            brt = tuple(float(x) for x in kf.get('bezier_right_time', (0, 0, 0)))
            blv = tuple(float(x) for x in kf.get('bezier_left_value', (0, 0, 0)))
            brv = tuple(float(x) for x in kf.get('bezier_right_value', (0, 0, 0)))
            for arr in (blt, brt, blv, brv):
                assert len(arr) == 3, 'bezier 字段长度 %d' % len(arr)
            v, blv, brv = migrate_anim_value(chan, v, blv, brv, old_project)
            chans.setdefault(chan, []).append(
                {'t': float(kf['time']), 'v': v, 'ip': ip,
                 'blt': blt, 'brt': brt, 'blv': blv, 'brv': brv})
        for chan, keys in chans.items():
            name = {'rotation': 'rot', 'position': 'pos', 'scale': 'scale'}[chan]
            keys.sort(key=lambda k: k['t'])
            assert keys[0]['t'] >= -1e-6 and keys[-1]['t'] <= length + 1e-4, \
                '关键帧越界：%s %s' % (b['name'], chan)
            tracks.append((b['id'], name, keys,
                           any(k['ip'] == 'bezier' for k in keys)))
    tracks.sort(key=lambda x: (x[0], {'pos': 0, 'rot': 1, 'scale': 2}[x[1]]))
    n_native = sum(1 for t in tracks if not t[3])
    n_bez = sum(1 for t in tracks if t[3])
    print('轨道 %d（bezier 重采样 %d / 原生 %d）' % (len(tracks), n_bez, n_native))

    # 含 bezier 的通道：按「段」自适应细分，写回 linear（step 段原样保留）
    def subdivide(tr, t0, v0, t1, v1, tol, depth, out):
        if depth <= 0:
            return
        tm = (t0 + t1) * 0.5
        # 1/4、1/2、3/4 三处都比：只查中点会漏掉 S 形段（中点恰好落在弦上）。
        probes = ((tm, tr.sample(tm)),
                  ((t0 + tm) * 0.5, tr.sample((t0 + tm) * 0.5)),
                  ((tm + t1) * 0.5, tr.sample((tm + t1) * 0.5)))
        bad = False
        for tq, vq in probes:
            f = (tq - t0) / (t1 - t0)
            lin = tuple(v0[i] + (v1[i] - v0[i]) * f for i in range(3))
            if max(abs(vq[i] - lin[i]) for i in range(3)) > tol:
                bad = True
                break
        if not bad:
            return
        vm = probes[0][1]
        subdivide(tr, t0, v0, tm, vm, tol, depth - 1, out)
        out.append((tm, vm, 'linear'))
        subdivide(tr, tm, vm, t1, v1, tol, depth - 1, out)

    # extra2 前 3.3333s 由 AllBody.scale=0 隐藏：每个通道只保留「该时刻之前
    # 的最后一个原生键」及之后的键。t≥3.3333 的求值逐点不变，txt 体积约减半。
    #
    # 3.4.19 修正：只有 AllBody 子树适用这条裁剪。两条手臂挂在与 AllBody 平级的
    # Root_punch 下（Root_molang → Root_punch → punch_right/punch_left），不受
    # AllBody 缩放影响，而且它们在前 3.3333s 有自己的「入土 → 破土」关键帧
    # （punch_right.position t=0 起 y=-68.3px；punch_left 前 1.79s scale=0，
    # 之后从 y=-76px 升起）。旧版一刀切裁剪会把这两条轨道从 t=3.125 才开始，
    # 手臂便一直卡在地面、姿态也和动画对不上。
    trim_t = None
    allbody = next((b for b in bones if b['visible'] and b['name'] == 'AllBody'), None)
    if allbody is not None:
        for _bid, _chan, _keys, _hb in tracks:
            if _bid == allbody['id'] and _chan == 'scale':
                up = [k['t'] for k in _keys if all(c > 0.5 for c in k['v'])]
                if up:
                    trim_t = min(up)
    allbody_subtree = set()
    if allbody is not None:
        allbody_subtree.add(allbody['id'])
        changed = True
        while changed:
            changed = False
            for b in bones:
                if b['id'] not in allbody_subtree and b['parent'] in allbody_subtree:
                    allbody_subtree.add(b['id'])
                    changed = True
    if trim_t is not None:
        print('裁剪 t<%.4fs（仅 AllBody 子树；Root_punch 双臂保留 0s 起）' % trim_t)

    def trim(keys_out, keys_in, bid):
        if trim_t is None or bid not in allbody_subtree:
            return keys_out
        keep_i = 0
        for i, k in enumerate(keys_in):
            if k['t'] < trim_t - 1e-12:
                keep_i = i
            else:
                break
        # catmullrom 段依赖前一键（E[y−1]），多留一个；否则样条形状会变。
        if any(k['ip'] == 'catmullrom' for k in keys_in) and keep_i > 0:
            keep_i -= 1
        keep_t = keys_in[keep_i]['t']
        return [e for e in keys_out if e[0] >= keep_t - 1e-12]

    out_tracks = []
    n_resampled_keys = 0
    for bid, chan, keys, has_bez in tracks:
        if not has_bez:
            out_tracks.append((bid, chan, trim([(k['t'], k['v'], k['ip']) for k in keys], keys, bid)))
            continue
        tr = Track(keys, loop_neighbor=(loop == 'loop'))
        tol = RESAMPLE_TOL[chan]
        out = []
        n = len(keys)
        for i in range(n - 1):
            k0, k1 = keys[i], keys[i + 1]
            # 分支序照 Blockbench：step 段原样保留；其余段一律用精确求值器
            # 细分后写 linear（本通道只要含 bezier 就整体走这条，避免 B 侧
            # catmullrom 实现与 Blockbench 的微小差异混进来）。
            if k0['ip'] == 'step' or k1['t'] - k0['t'] <= 1e-9:
                out.append((k0['t'], k0['v'], 'step'))
                continue
            out.append((k0['t'], k0['v'], 'linear'))
            subdivide(tr, k0['t'], k0['v'], k1['t'], k1['v'],
                      tol, RESAMPLE_MAX_SUB, out)
        out.append((keys[-1]['t'], keys[-1]['v'], 'linear'))
        n_resampled_keys += len(out) - n
        out_tracks.append((bid, chan, trim(out, keys, bid)))
    print('自适应重采样新增键 %d（tol pos/rot=0.002）' % n_resampled_keys)

    # ── 双臂时间重映射（见文件头注释）──
    assert trim_t is None or abs(trim_t - ARM_SYNC_SECONDS) < 1e-9, \
        'AllBody 显形时刻 %.9f 与手臂同步点不一致' % trim_t
    arm_sets = {}
    for root_name in ARM_SOURCE_START:
        root = next((b for b in bones if b['visible'] and b['name'] == root_name), None)
        assert root is not None, '缺少手臂根骨 %s' % root_name
        ids = {root['id']}
        changed = True
        while changed:
            changed = False
            for b in bones:
                if b['id'] not in ids and b['parent'] in ids:
                    ids.add(b['id'])
                    changed = True
        arm_sets[root_name] = ids

    def warp_arm_keys(keys, root_name):
        a = ARM_SOURCE_START[root_name]
        # 首键之前保持首键值；左拳 scale 的首键 (0s, 0, step) 让 t=0 键也是 step。
        v0 = keys[0][1]
        ip0 = 'step' if (root_name == 'punch_left' and keys[0][2] == 'step'
                         and keys[0][0] <= 1e-9) else 'linear'
        kept = [k for k in keys if k[0] >= a - 1e-9]
        v_a, ip_a = None, 'linear'
        for k in kept:
            if abs(k[0] - a) <= 1e-9:
                v_a, ip_a = k[1], k[2]
                break
        if v_a is None:
            prev = [k for k in keys if k[0] <= a + 1e-12]
            v_a = prev[-1][1] if prev else keys[0][1]
        out = [(0.0, v0, ip0), (ARM_HOLD_SECONDS, v_a, ip_a)]
        for u, v, ip in kept:
            if u >= ARM_SYNC_SECONDS:
                t_out = u
            else:
                t_out = (ARM_HOLD_SECONDS
                         + (u - a) * (ARM_SYNC_SECONDS - ARM_HOLD_SECONDS) / (ARM_SYNC_SECONDS - a))
            out.append((t_out, v, ip))
        out.sort(key=lambda e: e[0])
        dedup = []
        for e in out:
            if dedup and abs(e[0] - dedup[-1][0]) <= 1e-9:
                dedup[-1] = e      # 时刻重合：源键覆盖生成的边界键
            else:
                dedup.append(e)
        return dedup

    def warp_arm_keys_dense(keys, root_name):
        """catmullrom 通道：在目标时间轴 60Hz 重采样（时间重映射让样条形状变了，
        不能只搬键时刻），写 linear；0~1s 保持源起点值。"""
        a = ARM_SOURCE_START[root_name]
        src = Track([{'t': k[0], 'v': k[1], 'ip': k[2],
                      'blt': (0.0, 0.0, 0.0), 'brt': (0.0, 0.0, 0.0),
                      'blv': (0.0, 0.0, 0.0), 'brv': (0.0, 0.0, 0.0)} for k in keys])
        step = 1.0 / 60.0
        out = [(0.0, src.sample(0.0), 'linear'),
               (ARM_HOLD_SECONDS, src.sample(a), 'linear')]
        n = int(math.ceil(length / step)) + 1
        for i in range(int(round(ARM_HOLD_SECONDS / step)) + 1, n + 1):
            t_out = i * step
            if t_out > length + 1e-9:
                break
            out.append((t_out, src.sample(arm_time(root_name, t_out)), 'linear'))
        out.append((ARM_SYNC_SECONDS, src.sample(ARM_SYNC_SECONDS), 'linear'))
        out.sort(key=lambda e: e[0])
        dedup = []
        for e in out:
            if dedup and abs(e[0] - dedup[-1][0]) <= 1e-9:
                dedup[-1] = e
            else:
                dedup.append(e)
        return dedup

    if ARM_TIME_WARP:
        warped_tracks = []
        n_warped = 0
        for bid, chan, keys in out_tracks:
            root_name = next((r for r, ids in arm_sets.items() if bid in ids), None)
            if root_name is None:
                warped_tracks.append((bid, chan, keys))
                continue
            if any(k[2] == 'catmullrom' for k in keys):
                warped_tracks.append((bid, chan, warp_arm_keys_dense(keys, root_name)))
            else:
                warped_tracks.append((bid, chan, warp_arm_keys(keys, root_name)))
            n_warped += 1
        out_tracks = warped_tracks
        print('双臂时间重映射 %d 条轨道：0~%.2fs 入土保持，%.2fs 后破土，%.4fs 与原动画对齐'
              % (n_warped, ARM_HOLD_SECONDS, ARM_HOLD_SECONDS, ARM_SYNC_SECONDS))
    else:
        print('双臂时间重映射停用：按 extra2 源时间轴 1:1 烘焙，全部关键帧与源动画一致')

    # 包围盒（静止姿态）
    pts = [(v[0], v[1], v[2]) for _g, _b, q in quads for v in q]
    bb = [min(p[i] for p in pts) for i in range(3)] + [max(p[i] for p in pts) for i in range(3)]
    bb = [c * UNIT for c in bb]
    print('bounds x[%.3f,%.3f] y[%.3f,%.3f] z[%.3f,%.3f] 高 %.3f 格' %
          (bb[0], bb[3], bb[1], bb[4], bb[2], bb[5], bb[4] - bb[1]))

    # 静态旋转
    srots = [(b['id'], b['rot']) for b in bones if b['visible'] and any(c != 0.0 for c in b['rot'])]
    print('静态旋转 %d 根：%s' % (len(srots), ', '.join('%s%r' % (bones[i]['name'], r) for i, r in srots)))
    assert len(srots) == 10, '静态旋转数 %d' % len(srots)

    # ── 输出 ──
    lines = ['# western_cowboy warden girl emerge model (baked from 模型动画/监守者娘2.0.bbmodel extra2 by tools/bake_warden_girl.py)',
             '# 坐标：模型原生空间（y 向上、正面 −z）；pivot=格（px÷16）；动画 pos=px；时间=秒',
             '# bounds %.6f %.6f %.6f %.6f %.6f %.6f' % tuple(bb),
             '# anim %.6f %s' % (length, loop),
             '# units rot=deg pos=px scale=1 time=s bone=blk']
    for b in bones:
        if not b['visible']:
            continue
        name = ''.join(ch if not ch.isspace() else '_' for ch in b['name'])
        lines.append('# bone %d %d %.6f %.6f %.6f %s' % (
            b['id'], b['parent'], *(c * UNIT for c in b['origin']), name))
    for bid, r in srots:
        lines.append('# srot %d %.6f %.6f %.6f' % (bid, r[0], r[1], r[2]))
    for bid, chan, keys in out_tracks:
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

    os.makedirs(os.path.dirname(OUT_TXT), exist_ok=True)
    os.makedirs(os.path.dirname(OUT_TEX), exist_ok=True)
    with open(OUT_TXT, 'w', encoding='utf-8', newline='\n') as f:
        f.write('\n'.join(lines) + '\n')
    with open(OUT_TEX, 'wb') as f:
        f.write(raw)
    print('已写入 %s（%d 行 / %.1f KB）' % (OUT_TXT, len(lines), os.path.getsize(OUT_TXT) / 1024.0))
    print('已写入 %s（%d B）' % (OUT_TEX, len(raw)))

    # 自检：重采样轨在原生键时刻与原生求值一致（<1e-6），且首末值覆盖
    for bid, chan, keys, has_bez in tracks:
        if not has_bez:
            continue
        tr = Track(keys, loop_neighbor=(loop == 'loop'))
        ok = 0
        for k in keys:
            v0 = tr.sample(k['t'])
            v1 = tr.sample(k['t'] + 1e-7)
            assert max(abs(a - b) for a, b in zip(v0, v1)) < 1e-3, '重采样跳变 %s %s' % (bid, chan)
            ok += 1
        assert ok >= 1
    print('自检通过：%d 条重采样轨在全部原生键时刻连续' % n_bez)


if __name__ == '__main__':
    main()
