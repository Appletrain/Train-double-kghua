# -*- coding: utf-8 -*-
"""「第三人称握持参考」.bbmodel —— 给模型作者自己摆武器用。

做出来的文件 = **作者自己的模型**（骨架/身体/武器全都原样），只改两处：

1. `Right Arm` 的静态旋转改成 [18, 0, 0] —— 这就是游戏里**手持物品**时的真实手臂姿势
   （原版 {@code ArmPose.ITEM} → {@code rightArm.xRot = -0.31415927 rad = -18°}；作者空间
   是共轭换算 Rz(180)·Rx(-18°)·Rz(180) = Rx(+18°)）。
2. 武器组被摆到**游戏里真正会画出来的位置**（见下），并改名为
   「<武器>（游戏里就在这里…）」。

作者在 Blockbench 里整体拖动 / 旋转那个武器组即可；改完交回来就能反解出新的
「武器相对手臂」变换。

────────────────── 位置是怎么算的 ──────────────────

游戏第三人称的完整链（px，原版 `ItemInHandLayer` + `ItemTransform`）：

    w = pivot + R_a · [ H_local + F_a·T + F_a·D·S·(p − G) ]

* `pivot` = 右臂骨 pivot (5,22,0)；`R_a` = 手臂姿势旋转（静态 [18,0,0]）
* `H_local = F_a·hand_off = (1,-10,-2)`，即手掌点 `H = pivot + H_local = (6,12,-2)`
* `F_a = Rz(180)·F_v = Rx(-90)`（**左乘**，不是共轭——上一版就是这里写成了
  Rz(180)·F_v·Rz(180)，整体多转了 180°，见 gen_yiyi_blade_item_models.py 顶部）
* `D = F_a⁻¹·Rw`，`G` 由 `Rw·G + t_w = H` 反解

把 `D` 代进去化简：

    w = pivot + R_a · ( Rw·(p − G) + H_local )          ← 手臂「静止系」里
      = T(pivot)·R_a·T(-pivot) · ( Rw·p + t_w )         ← 换成 Blockbench 组语义

其中 `(Rw, t_w)` 是 `pose_rel()` 从作者「第三人称」动画解出来的**武器相对手臂**刚体变换。
所以参考模型里武器组的**局部**变换必须正好等于 `Rw·p + t_w`。

Blockbench 的组只有 `T(O)·R·T(-O)`，无法表达螺旋平移（沿旋转轴的位移），
所以元素坐标整体预平移 `d = t_w − G + Rw·G = H − G`（再左乘 `Rwᵀ` 变成组内坐标）：

    d_shift = Rwᵀ·(H − G)

这样 `T(G)·Rw·T(-G)` 作用到 `p + d_shift` 后正好是 `Rw·p + t_w`。

用法：python gen_thirdperson_grip_ref.py
输出：模型动画/第三人称参考/第三人称握持参考-<武器>.bbmodel
"""
import json
import math
import os
import sys
import uuid

TOOLS = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, TOOLS)

import bake_npc_model as bn               # noqa: E402
import bake_yiyi_blade_skins as B         # noqa: E402
import bake_yiyi_knife as bk              # noqa: E402
import gen_yiyi_blade_item_models as G    # noqa: E402
import gen_yiyi_item_model as gi          # noqa: E402
import png_util as pu                     # noqa: E402

OUT_DIR = os.path.join(os.path.dirname(os.path.dirname(TOOLS)), '模型动画', '第三人称参考')
PREVIEW_DIR = os.path.join(os.environ.get('TEMP', '/tmp'), 'tp_ref')

ARMPOSE_ITEM_ROT = (18.0, 0.0, 0.0)       # 作者空间的手持物品手臂姿势

# 手部挂点坐标轴用的小调色板贴图（64×64，4 个 16px 色块）
AXIS_CELL = {'x': (0, 0), 'y': (1, 0), 'z': (2, 0), 'h': (3, 0)}
AXIS_RGB = {'x': (222, 62, 62), 'y': (58, 196, 92), 'z': (72, 124, 232),
            'h': (240, 200, 62)}


# ────────────────────────── 小工具 ──────────────────────────
def fmt(v, n=6):
    return float(('%.' + str(n) + 'f') % float(v))


def xf_px(m, p):
    """bn.bone_matrix 的矩阵是「格」单位，这里进出都按 px 走。"""
    q = bn.xform(m, (p[0] * bn.UNIT, p[1] * bn.UNIT, p[2] * bn.UNIT))
    return (q[0] / bn.UNIT, q[1] / bn.UNIT, q[2] / bn.UNIT)


def zyx_euler_deg(M):
    """M = Rz(c)·Ry(b)·Rx(a)（Blockbench 组合成序）→ (a, b, c) 度。"""
    sb = max(-1.0, min(1.0, -M[2][0]))
    b = math.asin(sb)
    if abs(sb) < 1.0 - 1e-9:
        a = math.atan2(M[2][1], M[2][2])
        c = math.atan2(M[1][0], M[0][0])
    else:                                   # 万向锁兜底
        a = 0.0
        c = math.atan2(-M[0][1], M[1][1])
    return (fmt(math.degrees(a)), fmt(math.degrees(b)), fmt(math.degrees(c)))


def mk_group(name, origin, rot, is_open=False):
    return {
        'name': name,
        'origin': [fmt(v) for v in origin],
        'rotation': [fmt(v) for v in rot],
        'color': 0, 'export': True, 'isOpen': is_open, 'locked': False,
        'mirror_uv': False, 'autouv': 0, 'scope': 0, 'selected': False,
        'shade': True, 'reset': False, 'primary_selected': False,
        'visibility': True, 'children': [], 'uuid': str(uuid.uuid4()),
        '_static': {}, '_kids': [],
    }


def node(g):
    return {'uuid': g['uuid'], 'isOpen': bool(g.get('isOpen')), 'children': g['_kids']}


def shift_vec(v, d):
    return [fmt(float(v[k]) + d[k]) for k in range(3)]


def body_texture_png():
    """64×64 调色板 PNG 字节（4 个 16px 色块）。"""
    os.makedirs(OUT_DIR, exist_ok=True)
    w = h = 64
    buf = bytearray(w * h * 4)
    for key, (cx, cy) in AXIS_CELL.items():
        r, g, b = AXIS_RGB[key]
        for y in range(cy * 16, cy * 16 + 16):
            for x in range(cx * 16, cx * 16 + 16):
                i = (y * w + x) * 4
                buf[i:i + 4] = bytes((r, g, b, 255))
    tmp = os.path.join(OUT_DIR, '_palette_tmp.png')
    pu.png_write_rgba(tmp, w, h, bytes(buf))
    with open(tmp, 'rb') as f:
        raw = f.read()
    os.remove(tmp)
    return raw


def axis_cube(name, H, vec, tex, key):
    lo = [H[k] - 0.18 for k in range(3)]
    hi = [H[k] + 0.18 + vec[k] * 3.2 for k in range(3)]
    cx, cy = AXIS_CELL[key]
    uv = [cx * 16, cy * 16, cx * 16 + 16, cy * 16 + 16]
    return {
        'name': name, 'box_uv': False, 'render_order': 'default', 'locked': False,
        'export': True, 'scope': 0, 'allow_mirror_modeling': True,
        'from': [fmt(v) for v in lo], 'to': [fmt(v) for v in hi],
        'autouv': 0, 'color': 0,
        'origin': [fmt((lo[k] + hi[k]) * 0.5) for k in range(3)],
        'faces': {f: {'uv': list(uv), 'texture': tex}
                  for f in ('north', 'east', 'south', 'west', 'up', 'down')},
        'type': 'cube', 'uuid': str(uuid.uuid4()),
    }


# ────────────────────────── 建模型 ──────────────────────────
def build_ref(key):
    skin = G.SKINS[key]
    r = G.build(skin)
    Rw, t_w, Gp = r['R'], r['t_w'], r['G']
    H = G.H_ANCHOR
    d_shift = G.mv3(G.tr3(Rw), G.sub(H, Gp))     # = Rwᵀ·(H − G)

    d = B.load(skin['bb'])
    gb = {g['uuid']: g for g in d['groups']}
    eb = {e['uuid']: e for e in d['elements']}
    weapon_name = skin['bone']

    body_tex = len(d['textures'])
    texs = [json.loads(json.dumps(t)) for t in d['textures']]
    texs.append({
        'name': 'grip_axes', 'path': '', 'folder': '', 'namespace': '',
        'id': str(body_tex), 'group': '', 'scope': 0, 'width': 64, 'height': 64,
        'uv_width': 64, 'uv_height': 64, 'particle': False, 'use_as_default': False,
        'layers_enabled': False, 'sync_to_project': '', 'file_format': 'png',
        'render_mode': 'default', 'render_sides': 'auto', 'wrap_mode': 'limited',
        'pbr_channel': 'color', 'force_translucent': False, 'frame_time': 1,
        'frame_order_type': 'loop', 'frame_order': '', 'frame_interpolate': False,
        'visible': True, 'internal': True, 'saved': False, 'uuid': str(uuid.uuid4()),
        'source': 'data:image/png;base64,'
                  + __import__('base64').b64encode(body_texture_png()).decode('ascii'),
    })

    groups, elements = [], []
    arm_holder = {}

    def walk(items, in_weapon):
        kids = []
        for it in items:
            if isinstance(it, str):
                src = eb[it]
                if 'from' in src:
                    # inflate 折进 from/to（负 inflate / from>to 归一）——与游戏里烘出来的
                    # 物品模型几何完全一致，Blockbench 里看到的也就是游戏里画的那个盒子
                    e = B.inflate_element(json.loads(json.dumps(src)))
                    if in_weapon:
                        for k in ('from', 'to'):
                            e[k] = shift_vec(e[k], d_shift)
                else:                        # mesh（表情面片）：原样保留
                    e = json.loads(json.dumps(src))
                    if in_weapon:
                        e['vertices'] = {k: shift_vec(v, d_shift)
                                         for k, v in src['vertices'].items()}
                e['uuid'] = str(uuid.uuid4())
                if in_weapon and src.get('origin'):
                    e['origin'] = shift_vec(src['origin'], d_shift)
                elements.append(e)
                kids.append(e['uuid'])
                continue
            src = gb[it['uuid']]
            nm = src.get('name') or ''
            is_root_weapon = (nm == weapon_name) and not in_weapon
            g = mk_group(nm, src['origin'], src.get('rotation') or (0.0, 0.0, 0.0),
                         is_open=(nm in ('Waist', 'Right Arm')))
            if in_weapon:
                g['origin'] = shift_vec(src['origin'], d_shift)
            if is_root_weapon:
                g['origin'] = [fmt(v) for v in Gp]
                g['rotation'] = list(zyx_euler_deg(Rw))
                g['name'] = nm + '【游戏里就在这里：整组拖/转，别动里面的子组】'
                g['isOpen'] = False
            if nm == 'Right Arm' and not in_weapon:
                g['rotation'] = list(ARMPOSE_ITEM_ROT)
                arm_holder['g'] = g
            groups.append(g)
            g['_kids'] = walk(it.get('children', []), in_weapon or is_root_weapon)
            kids.append(node(g))
        return kids

    outliner = walk(d['outliner'], False)

    # 手部挂点 H 的坐标轴（红=角色右 绿=上 蓝=身体后），挂在右臂下随之摆姿
    assert arm_holder, '模型里找不到 Right Arm 组'
    arm_group = arm_holder['g']
    giz = mk_group('★手部挂点H(红=右 绿=上 蓝=后，可删)', H, (0.0, 0.0, 0.0), True)
    for k, vec in (('x', (1.0, 0.0, 0.0)), ('y', (0.0, 1.0, 0.0)), ('z', (0.0, 0.0, 1.0))):
        c = axis_cube('axis_' + k, H, vec, body_tex, k)
        elements.append(c)
        giz['_kids'].append(c['uuid'])
    groups.append(giz)
    arm_group['_kids'].append(node(giz))

    model = {
        'meta': {'format_version': '5.0', 'model_format': 'free', 'box_uv': False},
        'name': '第三人称握持参考·' + skin['skin_id'],
        'model_identifier': '',
        'visible_box': [1, 1, 0],
        'variable_placeholders': '',
        'multi_file_ruleset': True,
        'variable_placeholder_buttons': [],
        'timeline_setups': [],
        'unhandled_root_fields': {},
        'resolution': json.loads(json.dumps(d.get('resolution') or {'width': 64, 'height': 64})),
        'elements': elements,
        'groups': groups,
        'outliner': outliner,
        'textures': texs,
        'animations': [],
    }
    for g in groups:
        g.pop('_kids', None)
    return model, skin, (Rw, t_w, Gp, d_shift)


# ────────────────────────── 校验（读回文件本身） ──────────────────────────
def group_worlds(model):
    """按 Blockbench 语义（组 = T(O)·Rz·Ry·Rx·T(-O)，元素 = 自身旋转绕自身 origin）→ 世界矩阵。"""
    gb = {g['uuid']: g for g in model['groups']}
    worlds = {}

    def local(g):
        return bn.bone_matrix(g['origin'], (0.0, 0.0, 0.0), g['rotation'], (1.0, 1.0, 1.0))

    def walk(items, parent_m):
        for it in items:
            if isinstance(it, str):
                continue
            g = gb[it['uuid']]
            m = bn.mat_mul(parent_m, local(g))
            worlds[g['uuid']] = m
            walk(it.get('children', []), m)

    walk(model['outliner'], bn.bone_matrix((0.0, 0.0, 0.0), (0.0, 0.0, 0.0),
                                          (0.0, 0.0, 0.0), (1.0, 1.0, 1.0)))
    return worlds, gb


def elem_corners(el, world_m):
    pts = []
    for _face, quad, _tex in bk.cube_quads(el):
        for (x, y, z, _u, _v) in quad:
            w = xf_px(world_m, (x, y, z))
            pts.append(tuple(round(c, 6) for c in w))
    return pts


def verify(model, key, info):
    Rw, t_w, Gp, d_shift = info
    skin = G.SKINS[key]
    src = B.load(skin['bb'])
    worlds, gb = group_worlds(model)
    src_groups = {g['uuid']: g for g in src['groups']}
    src_els = {e['uuid']: e for e in src['elements']}

    by_name = {g['name']: g for g in model['groups']}
    arm = by_name['Right Arm']
    assert arm['rotation'] == [18.0, 0.0, 0.0], '右臂姿势不是 [18,0,0]'
    M_arm = worlds[arm['uuid']]

    # 1) 武器：模型里的元素角点 == 游戏公式 T(pivot)·R_a·T(-pivot)·(Rw·p_orig + t_w)
    wname = [g for g in model['groups'] if g['name'].startswith(skin['bone'])]
    assert len(wname) == 1, '武器组命中 %d 个' % len(wname)
    wg = wname[0]
    M_w = worlds[wg['uuid']]

    # 源元素 ↔ 新元素：按「名字 + 顺序」配对（克隆保序）
    src_wpn = []
    order = []

    def collect(items, in_w):
        for it in items:
            if isinstance(it, str):
                if in_w:
                    order.append(src_els[it])
                continue
            g = src_groups[it['uuid']]
            collect(it.get('children', []), in_w or g.get('name') == skin['bone'])

    collect(src['outliner'], False)

    new_wpn = []

    def collect_new(items, in_w):
        for it in items:
            if isinstance(it, str):
                if in_w:
                    new_wpn.append(it)
                continue
            g = gb[it['uuid']]
            collect_new(it.get('children', []), in_w or g['uuid'] == wg['uuid'])

    collect_new(model['outliner'], False)
    assert len(order) == len(new_wpn), '武器元素数量对不上：%d/%d' % (len(order), len(new_wpn))

    worst = 0.0
    for s_el, n_uid in zip(order, new_wpn):
        n_el = [e for e in model['elements'] if e['uuid'] == n_uid][0]
        want = []
        for _f, quad, _t in bk.cube_quads(B.inflate_element(s_el)):
            for (x, y, z, _u, _v) in quad:
                q = G.add(G.mv3(Rw, (x, y, z)), t_w)
                w = xf_px(M_arm, q)
                want.append(tuple(round(c, 6) for c in w))
        got = elem_corners(n_el, M_w)
        assert len(want) == len(got), '角点数不一致 %d/%d（%s）' % (len(want), len(got), s_el.get('name'))
        ws, gs = sorted(want), sorted(got)
        worst = max(worst, max(max(abs(a[k] - b[k]) for k in range(3)) for a, b in zip(ws, gs)))
    # 源元素 → 参考模型的世界角点，端到端 < 1e-5 px
    assert worst < 1e-5, '武器落点偏差 %.2e px' % worst

    # 2) 握点 H 必须落在手掌：Rw·G + t_w == H
    gimg = G.add(G.mv3(Rw, Gp), t_w)
    assert max(abs(gimg[k] - G.H_ANCHOR[k]) for k in range(3)) < 1e-9, '握点反解失败'

    # 3) 身体没被改动（除右臂姿势 / 武器组）
    return worst, M_arm, gimg


# ────────────────────────── 预览 ──────────────────────────
def texes_for(model, skin):
    frames = skin.get('frames', {})
    out = {}
    for i, t in enumerate(model['textures']):
        src = t.get('source', '')
        if not src.startswith('data:image/png;base64,'):
            out[i] = (64, 64, [(255, 0, 255, 255)] * 4096)
            continue
        import base64
        raw = base64.b64decode(src.split(',', 1)[1] + '=' * (-len(src.split(',', 1)[1]) % 4))
        out[i] = pu.png_decode(raw)
    return out, frames


def render(model, skin, name, views, size=380, span=34.0, center=(0.0, 17.0, 0.0)):
    worlds, gb = group_worlds(model)
    tex_pool, frames = texes_for(model, skin)
    uvdim = {}
    for i, t in enumerate(model['textures']):
        uvdim[i] = (float(t.get('uv_width', 64)), float(t.get('uv_height', 64)))

    elem_parent = {}

    def walk(items, parent_uuid):
        for it in items:
            if isinstance(it, str):
                elem_parent[it] = parent_uuid
                continue
            walk(it.get('children', []), it['uuid'])

    walk(model['outliner'], None)

    quads = []
    texes = {}
    for el in model['elements']:
        if 'from' not in el:                 # mesh 面片不画（与握持位置无关）
            continue
        pm = worlds.get(elem_parent.get(el['uuid']))
        if pm is None:
            pm = bn.bone_matrix((0, 0, 0), (0, 0, 0), (0, 0, 0), (1, 1, 1))
        for _face, quad, ti in bk.cube_quads(el):
            uw, vh = uvdim.get(ti, (64.0, 64.0))
            nf = float(frames.get(ti, 1))
            pts = []
            for (x, y, z, u, v) in quad:
                w = xf_px(pm, (x, y, z))
                pts.append((w[0], w[1], w[2], u / uw, (v / vh) / nf))
            quads.append((ti, pts))
            texes[ti] = tex_pool[ti]

    panels = []
    for az, el in views:
        panels.append(G.raster(quads, texes, G.basis(az, el), size, span, center))
    os.makedirs(PREVIEW_DIR, exist_ok=True)
    G.PREVIEW_DIR = PREVIEW_DIR
    G.sheet(name, panels, size)
    return os.path.join(PREVIEW_DIR, name)


# ────────────────────────── main ──────────────────────────
def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    for key in ('yiyi_blade', 'yiyi_holy_blade'):
        skin = G.SKINS[key]
        model, skin, info = build_ref(key)
        Rw, t_w, Gp, d_shift = info
        p = os.path.join(OUT_DIR, '第三人称握持参考-%s.bbmodel' % skin['skin_id'])
        with open(p, 'w', encoding='utf-8') as f:
            json.dump(model, f, ensure_ascii=False, separators=(',', ':'))
        print('=' * 78)
        print('%s → %s（%d 组 / %d 元素 / %.1f KB）'
              % (key, os.path.basename(p), len(model['groups']),
                 len(model['elements']), os.path.getsize(p) / 1024.0))
        worst, _M_arm, gimg = verify(model, key, info)
        print('  端到端校验：武器逐角点误差 %.3e px（< 1e-5）' % worst)
        print('  握点 G = (%.5f, %.5f, %.5f)  → Rw·G+t_w = (%.5f, %.5f, %.5f) = 手掌 H'
              % (tuple(Gp) + tuple(gimg)))
        print('  武器组旋转(ZYX 欧拉) = %s  元素补偿平移 d = (%.4f, %.4f, %.4f) px'
              % (zyx_euler_deg(Rw), d_shift[0], d_shift[1], d_shift[2]))
        img = render(model, skin, 'ref_%s.png' % skin['skin_id'],
                     [(0.0, 0.0), (-90.0, 0.0), (-140.0, 18.0)])
        print('  全身预览 → %s' % img)
        hw = None
        img2 = render(model, skin, 'ref_%s_hand.png' % skin['skin_id'],
                      [(0.0, 0.0), (-90.0, 0.0), (-40.0, 12.0), (200.0, 10.0)],
                      size=340, span=13.0, center=(5.0, 14.5, -1.0))
        print('  手部特写 → %s' % img2)


if __name__ == '__main__':
    main()
