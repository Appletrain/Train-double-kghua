#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""一一纸板画：把作者网格烘成**原版 item model（elements 立方体）**——第三人称/背包/掉落物用。

★ 一一纸板画皮肤已于 3.4.72 按用户要求<b>删除</b>。本文件保留下来只作为**公共函数库**
  给 tools/gen_yiyi_blade_item_models.py 引用（FACE_CORNERS / UV_ORDER / LEGAL_ANGLES /
  C / mv3 / cross 等）；直接运行会把已删掉的 yiyi_cardboard 物品模型写回去，别跑。

## 为什么（11-03 用户反馈）

3.4.68 只改了第一人称，第三人称仍是 `item/generated` + 一张 32×32 的模糊缩略图，
用户原话：「第三人称面，还是跟之前一样的乱码……就是完全乱的材质建模」。
这里改走和玥饼手雷 / 事件视界同一条路（见 `gen_yuebing_item_model.py` 的长注释）：
一份普通的 `models/item/skins/knife/yiyi_cardboard[_in_hand].json`，
`textures` + `elements`（原版立方体）+ `display`，由 SRE 的 `GeneralModel` 烤进 `BakedModel`，
第三人称、GUI、掉落物、展示框全部走原版物品渲染管线，不写任何 mixin。

## 几何来源

`yiyi_knife_hold.txt` 的**静止姿态**（不带动画 track，只带 `# srot` 静态旋转）：
刀身沿 +z、握把在 z=0、刀尖在 z=0.4053。三张贴图与原网格一一对应，UV 直接搬。

静止姿态 → 物品空间的变换：

    p_rot  = Rx(-90°) · p            # 刀身从 +z 立起来变成 +y（刀尖朝上）
    p_item = S · (p_rot − grip_rot) + (8, 8, 8)
    grip_rot = (0.375, 0, −0.875)    # 剑骨 pivot (0.375, 0.875, 0) 转过来的
    S = SCALE_BLOCK × 16             # 单位/格

握把落在原版物品旋转中心 (8,8,8)——和 Blockbench 给武器建模的约定一致，
`display` 里再按 `item/handheld` 摆到手里。

## 四边形 → elements

作者的网格大部分是轴对齐的矩形，但「123」高光那 6 片是**绕 Z 轴转了 45° 的矩形**
（法线在 XY 平面里）。这类用原版 `rotation` 字段精确还原：
先把四边形绕该轴转回去变成轴对齐，取 bbox 作为 from/to，再把角度写进 `rotation`
（原版 `rescale:false` 只转不缩放，转回去正好落回原位），**不是近似**。

UV 角点顺序照 1.21.1 `BlockFaceUV.getU/getV`（rotation=0），与玥饼脚本同一张表。

用法：`python tools/gen_yiyi_item_model.py`
"""

import json
import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import png_util as pu              # noqa: E402
import preview_npc_model as pv     # noqa: E402

RES = os.path.join(HERE, '..', 'src', 'main', 'resources')
SRC_TXT = os.path.join(RES, 'assets', 'western_cowboy', 'yiyi_knife_hold.txt')
# 物品模型只能引用 `textures/item/` 下的贴图：原版 `minecraft:atlases/blocks.json` 只把
# `block/` 和 `item/` 整目录缝进 blocks 图集，`textures/entity/` 不在里面——引了就是
# 「Missing textures in model …」+「no such model could be baked」→ pifu 自检 base=false、
# 第三人称直接回落原版列车小刀（3.4.70 的老毛病）。
ITEM_TEX_DIR = os.path.join(RES, 'assets', 'western_cowboy', 'textures', 'item')
CARD_FRAMES = 10                                   # 表情卡 10 帧，长条 256×2560
MODEL_DIR = os.path.join(RES, 'assets', 'starrailexpress', 'models', 'item', 'skins', 'knife')
MODEL_IN_HAND = os.path.join(MODEL_DIR, 'yiyi_cardboard_in_hand.json')
MODEL_DEFAULT = os.path.join(MODEL_DIR, 'yiyi_cardboard.json')
PREVIEW_DIR = os.path.join(os.environ.get('TEMP', '/tmp'), 'yiyi_item')

# 贴图键 → (目录, 源文件)；三张都在 textures/item/ 下（见上）
TEX_KEYS = {
    'cardboard': (ITEM_TEX_DIR, 'yiyi_knife_cardboard.png'),
    'highlight': (ITEM_TEX_DIR, 'yiyi_knife_123.png'),
    'card': (ITEM_TEX_DIR, 'yiyi_knife_card_static.png'),
}


def item_uv(key, u, v):
    """烘焙 txt 的 uv（0..16 空间）→ 物品模型贴图的 uv。

    表情卡在 txt 里 v 预先除过帧数（10 帧 → v 落在 0..1.6，只取第 0 帧）；
    物品模型用的是单帧 256×256 裁切图（yiyi_knife_card_static.png），v 要乘回去。
    """
    return (u, v * CARD_FRAMES) if key == 'card' else (u, v)

# 按**贴图 RL 尾名**认组，不按 gid——烘焙脚本加组（3.4.69 加了手臂外层）时 gid 会整体后移。
GROUP_TEX_BY_RL = {
    'yiyi_knife_cardboard.png': 'cardboard',
    'yiyi_knife_123.png': 'highlight',
    'yiyi_knife_card.png': 'card',
}


def group_tex_key(groups, gid):
    """gid → 物品模型的贴图键；不属于刀身/表情卡的组（手臂）返回 None。"""
    rl = groups[gid]['tex']
    return GROUP_TEX_BY_RL.get(rl.rsplit('/', 1)[-1])

# 刀在静止姿态下的全长（格）——比例尺按它算，改动画不影响
KNIFE_LEN = 0.40533
SCALE_BLOCK = 2.4                 # 放大倍率：全长 0.4053 格 × 2.4 ≈ 0.973 格，和原版剑一个量级
C = 8.0                           # 物品模型旋转中心
GRIP_UV = (2.5, 13.5)             # 握把在「剑贴图」里的位置（左下角），与铁剑同构

# 原版 FaceBakery：每个面的 4 个顶点在 (x0,y0,z0,x1,y1,z1) 里的索引（MIN=0 / MAX=1）
MIN, MAX = 0, 1
FACE_CORNERS = {
    'down':  [(MIN, MIN, MAX), (MIN, MIN, MIN), (MAX, MIN, MIN), (MAX, MIN, MAX)],
    'up':    [(MIN, MAX, MIN), (MIN, MAX, MAX), (MAX, MAX, MAX), (MAX, MAX, MIN)],
    'north': [(MAX, MAX, MIN), (MAX, MIN, MIN), (MIN, MIN, MIN), (MIN, MAX, MIN)],
    'south': [(MIN, MAX, MAX), (MIN, MIN, MAX), (MAX, MIN, MAX), (MAX, MAX, MAX)],
    'west':  [(MIN, MAX, MIN), (MIN, MIN, MIN), (MIN, MIN, MAX), (MIN, MAX, MAX)],
    'east':  [(MAX, MAX, MAX), (MAX, MIN, MAX), (MAX, MIN, MIN), (MAX, MAX, MIN)],
}
UV_ORDER = [(0, 0), (0, 1), (1, 1), (1, 0)]

# 原版 BlockElement$Rotation 只认这五个角度（1.21.1 的硬校验，别的一律 JsonParseException）。
# ★ 3.4.69 就是踩在这里：生成器写进了 ±135°，整个模型加载失败 → GeneralModel 找不到皮肤
#   → 回落到 item/knife 的原版刀，用户看到「第三人称完全没皮肤了」。
LEGAL_ANGLES = (-45.0, -22.5, 0.0, 22.5, 45.0)

# 轴 → 正方向的 FaceBakery 面名
POS_FACE = {'x': 'east', 'y': 'up', 'z': 'south'}
NEG_FACE = {'x': 'west', 'y': 'down', 'z': 'north'}
AXIS_NAME = {0: 'x', 1: 'y', 2: 'z'}
# 右手系下「绕 axis 正转 90°」把 i 轴送到 j 轴；法线在这个平面里量角度
AXIS_PAIR = {0: (1, 2), 1: (2, 0), 2: (0, 1)}


# ────────────────────────── 小工具 ──────────────────────────
def sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def cross(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def norm(v):
    n = math.sqrt(v[0] ** 2 + v[1] ** 2 + v[2] ** 2)
    return (v[0] / n, v[1] / n, v[2] / n) if n > 1e-12 else (0.0, 0.0, 0.0)


def rot_axis(p, origin, axis, deg):
    """绕经过 origin 的 axis 轴（0/1/2）右手旋转 deg 度。"""
    a = math.radians(deg)
    ca, sa = math.cos(a), math.sin(a)
    x, y, z = p[0] - origin[0], p[1] - origin[1], p[2] - origin[2]
    if axis == 0:
        y, z = y * ca - z * sa, y * sa + z * ca
    elif axis == 1:
        z, x = z * ca - x * sa, z * sa + x * ca
    else:
        x, y = x * ca - y * sa, x * sa + y * ca
    return (x + origin[0], y + origin[1], z + origin[2])


def make_transform():
    """静止姿态 → **原版剑贴图那种摆法**的物品空间（0..16，1 单位 = 1/16 格）。

    为什么不直接把握把摆在 (8,8,8)、刀尖朝上：那样就得自己猜 `display` 的
    旋转/平移（猜错就是「刀插在手里」）。改成和铁剑贴图**完全同构**——
    握把在左下 (2.5, 13.5)、刀尖指向右上、平面对着 ±z——`display` 就能原样抄
    `item/handheld`，实机表现和原版剑一模一样，这是唯一不靠试错的做法。
    """
    S = SCALE_BLOCK * 16.0
    grip_rot = (0.375, 0.0, -0.875)      # Rx(-90°) · (0.375, 0.875, 0)
    a = math.radians(-135.0)             # 刀身 +y → 贴图里的右上斜向 (+x, −y)
    ca, sa = math.cos(a), math.sin(a)

    def f(p):
        # 1) Rx(-90°)：刀身 +z → +y；握把移到原点
        x, y, z = p[0] - grip_rot[0], p[2] - grip_rot[1], -p[1] - grip_rot[2]
        x, y, z = x * S, y * S, z * S
        # 2) Ry(90°)：平面对着 ±z（(x,y,z) → (z,y,−x)）
        x, y, z = z, y, -x
        # 3) Rz(−135°)：刀身指向 (+0.707, −0.707)
        x, y = x * ca - y * sa, x * sa + y * ca
        # 4) 握把落到贴图里的握把位置（铁剑左下角）
        return (x + GRIP_UV[0], y + GRIP_UV[1], z + C)

    return f


# ────────────────────────── 四边形 → element ──────────────────────────
TOL = 1e-3


def rect_plane(pts):
    """四边形是轴对齐矩形时返回它所在的平面轴（法线轴），否则 None。"""
    vals = []
    for k in range(3):
        uniq = []
        for p in pts:
            if not any(abs(p[k] - v) <= TOL for v in uniq):
                uniq.append(p[k])
        vals.append(uniq)
    singles = [k for k in range(3) if len(vals[k]) == 1]
    doubles = [k for k in range(3) if len(vals[k]) == 2]
    return singles[0] if len(singles) == 1 and len(doubles) == 2 else None


def quad_element(pts, uvs, tex_key, warn):
    """把一个四边形变成 element dict；不是轴对齐矩形就带 rotation 转回去。

    候选角度来自「让法线或任一条边对齐坐标轴」——法线本来就轴对齐的菱形（「123」的
    四个侧棱）需要的角度从边里来，法线在坐标平面里的斜片需要的角度从法线里来。
    """
    n = norm(cross(sub(pts[1], pts[0]), sub(pts[2], pts[0])))
    c = tuple(sum(p[k] for p in pts) / 4.0 for k in range(3))

    cands = [(None, 0.0)]
    for a in range(3):
        i, j = AXIS_PAIR[a]
        if abs(n[a]) < 1e-6:
            cands.append((a, -math.degrees(math.atan2(n[j], n[i]))))
        for e in (sub(pts[1], pts[0]), sub(pts[2], pts[1])):
            if abs(e[i]) + abs(e[j]) > 1e-9:
                cands.append((a, -math.degrees(math.atan2(e[j], e[i]))))

    for a, theta in cands:
        back = pts if a is None else [rot_axis(p, c, a, theta) for p in pts]
        if rect_plane(back) is None:
            continue
        nr = norm(cross(sub(back[1], back[0]), sub(back[2], back[0])))
        k = max(range(3), key=lambda t: abs(nr[t]))
        if abs(nr[k]) < 0.999:
            continue                         # 转完法线仍不正对坐标轴
        if a is not None:
            # 收进原版白名单：多出来的 ±180° 对「绕坐标轴、以自身中心为 origin 的
            # 轴对齐立方体」是形状对称的（转 180° 覆盖到自身），所以可以精确等价替换，
            # 只是 back 要按新角度重转一次，面和 UV 跟着重算——不是近似。
            angle, delta = snap_angle(-theta)
            theta = theta - delta
            back = [rot_axis(p, c, a, theta) for p in pts]
            if rect_plane(back) is None:
                raise SystemExit('白名单角度回代后不再轴对齐（%r）' % (angle,))
            nr = norm(cross(sub(back[1], back[0]), sub(back[2], back[0])))
            k = max(range(3), key=lambda t: abs(nr[t]))
        face = POS_FACE[AXIS_NAME[k]] if nr[k] > 0 else NEG_FACE[AXIS_NAME[k]]
        b = bbox(back)
        # back = R(theta)·原四边形，所以元素要写 **相反** 的角度才能转回原位
        rot = None if a is None else {'origin': [round(v, 5) for v in c],
                                      'axis': AXIS_NAME[a], 'angle': round(angle, 5),
                                      'rescale': False}
        return element(b, face, uvs_from_face(back, uvs, b, face, warn), tex_key, rot)

    raise SystemExit('四边形无法用 elements 表示（法线 %r）' % (n,))


def snap_angle(angle):
    """把元素旋转角收进原版白名单，返回 (合法角度, 与原始的差 d)，d ∈ {0, ±180, ±360}。

    差 d 表示「元素比原角度少转了 d 度」，调用方据此把 theta 改成 theta − d 重算背面。
    """
    for d in (0.0, -180.0, 180.0, -360.0, 360.0):
        for legal in LEGAL_ANGLES:
            if abs(angle + d - legal) < 1e-4:
                return legal, d
    raise SystemExit('元素旋转角 %.4f° 不在原版白名单 %r 的 180° 等价类里'
                     % (angle, LEGAL_ANGLES))


def bbox(pts):
    return [(min(p[k] for p in pts), max(p[k] for p in pts)) for k in range(3)]


def uvs_from_face(pts, uvs, b, face, warn):
    """按 FaceBakery 的角点表把四边形的逐顶点 UV 压成一个矩形 UV（含逐面 rotation）。

    原版 `BlockFaceUV.getShiftedIndex(i) = (i + rotation/90) % 4`，再套 UV_ORDER。
    作者的面在 Blockbench 里有各自的 face rotation，所以这里**反解**出 0/90/180/270 里
    能让四个角自洽的那个（不是所有面都是 0）。
    """
    per_corner = []
    for k, corner in enumerate(FACE_CORNERS[face]):
        target = tuple(b[ax][corner[ax]] for ax in range(3))
        best, bestd = None, 1e9
        for idx, p in enumerate(pts):
            d = max(abs(p[ax] - target[ax]) for ax in range(3))
            if d < bestd:
                best, bestd = idx, d
        if bestd > 5e-4:
            raise SystemExit('面 %s 角点 %r 找不到对应顶点（偏差 %.5f）' % (face, target, bestd))
        per_corner.append(uvs[best])

    for rot in (0, 90, 180, 270):
        shift = rot // 90
        vals = {}
        ok = True
        for k in range(4):
            du, dv = UV_ORDER[(k + shift) % 4]
            for slot, val in (((0 if du == 0 else 2), per_corner[k][0]),
                              ((1 if dv == 0 else 3), per_corner[k][1])):
                if slot in vals and abs(vals[slot] - val) > 2e-4:
                    ok = False
                    break
                vals[slot] = val
            if not ok:
                break
        if ok and len(vals) == 4:
            return [vals[0] * 16.0, vals[1] * 16.0, vals[2] * 16.0, vals[3] * 16.0], rot

    warn.append('面 %s 的 UV 无法压成矩形（逐角 %r）' % (face, per_corner))
    return [0.0, 0.0, 16.0, 16.0], 0


def element(b, face, uv_rot, tex_key, rot):
    uv, uv_rotation = uv_rot
    spec = {'texture': '#%s' % tex_key, 'uv': [round(v, 4) for v in uv]}
    if uv_rotation:
        spec['rotation'] = uv_rotation
    el = {
        'from': [round(b[0][0], 5), round(b[1][0], 5), round(b[2][0], 5)],
        'to': [round(b[0][1], 5), round(b[1][1], 5), round(b[2][1], 5)],
        'shade': True,
        'faces': {face: spec},
    }
    if rot:
        el['rotation'] = rot
    return el


# ────────────────────────── 主流程 ──────────────────────────
def main():
    _, _, bones, tracks, parts, groups, quads = pv.parse_txt(SRC_TXT)
    mats = pv.bone_mats(bones, {}, 0.0)            # 静止姿态：不带任何动画 track
    xf = make_transform()

    warn = []
    elements = []
    for gid, q in quads:
        key = group_tex_key(groups, gid)
        if key is None:
            continue                                # 手臂四组：物品模型只要刀身 + 表情卡
        m = mats[parts[gid]]
        pts = [xf(pv.xf(m, v[:3])) for v in q]
        uvs = [item_uv(key, v[3], v[4]) for v in q]
        elements.append(quad_element(pts, uvs, key, warn))

    # 出门校验：任何一个角度不在白名单，客户端会整个模型加载失败（3.4.69 的教训）
    angles = [e['rotation']['angle'] for e in elements if e.get('rotation')]
    bad = [a for a in angles if not any(abs(a - l) < 1e-6 for l in LEGAL_ANGLES)]
    if bad:
        raise SystemExit('元素旋转角不在原版白名单里：%r' % sorted(set(bad)))
    print('旋转角分布 %r（全部在原版白名单内）'
          % {a: angles.count(a) for a in sorted(set(angles))})

    if warn:
        print('! UV 不一致 %d 处（前 5 条）：%s' % (len(warn), warn[:5]))
    else:
        print('OK 所有四边形的 UV 都能精确压成矩形')

    xs = [e['from'][0] for e in elements] + [e['to'][0] for e in elements]
    ys = [e['from'][1] for e in elements] + [e['to'][1] for e in elements]
    zs = [e['from'][2] for e in elements] + [e['to'][2] for e in elements]
    print('模型 AABB  x %.2f..%.2f  y %.2f..%.2f  z %.2f..%.2f（单位：1/16 格）'
          % (min(xs), max(xs), min(ys), max(ys), min(zs), max(zs)))

    model = {
        'credit': '一一纸板画 —— 由 tools/gen_yiyi_item_model.py 从 模型动画/一一圣刃/一一纸板画.bbmodel '
                  '的静止姿态生成，请勿手改',
        'ambientocclusion': False,
        'gui_light': 'front',
        'textures': {
            # 必须是 item/：只有 block/ 和 item/ 会被缝进 minecraft:blocks 图集
            'particle': 'western_cowboy:item/yiyi_knife_cardboard',
            'cardboard': 'western_cowboy:item/yiyi_knife_cardboard',
            'highlight': 'western_cowboy:item/yiyi_knife_123',
            'card': 'western_cowboy:item/yiyi_knife_card_static',
        },
        'elements': elements,
        # 手部三种上下文原样抄 1.21.1 的 `item/handheld`（模型摆法已与剑贴图同构，
        # 所以实机效果 = 原版剑）；其余上下文照 `item/generated` 的默认值。
        'display': {
            'thirdperson_righthand': {'rotation': [0, -90, 55], 'translation': [0, 4.0, 0.5],
                                      'scale': [0.85, 0.85, 0.85]},
            'thirdperson_lefthand': {'rotation': [0, 90, -55], 'translation': [0, 4.0, 0.5],
                                     'scale': [0.85, 0.85, 0.85]},
            'firstperson_righthand': {'rotation': [0, -90, 25], 'translation': [1.13, 3.2, 1.13],
                                      'scale': [0.68, 0.68, 0.68]},
            'firstperson_lefthand': {'rotation': [0, 90, -25], 'translation': [1.13, 3.2, 1.13],
                                     'scale': [0.68, 0.68, 0.68]},
            'gui': {'rotation': [0, 0, 0], 'translation': [0, 0, 0], 'scale': [1.0, 1.0, 1.0]},
            'ground': {'rotation': [0, 0, 0], 'translation': [0, 2, 0], 'scale': [0.5, 0.5, 0.5]},
            'fixed': {'rotation': [0, 0, 0], 'translation': [0, 0, 0], 'scale': [1.0, 1.0, 1.0]},
            'head': {'rotation': [0, 0, 0], 'translation': [0, 0, 0], 'scale': [1.0, 1.0, 1.0]},
        },
    }
    for path in (MODEL_DEFAULT, MODEL_IN_HAND):
        with open(path, 'w', encoding='utf-8') as f:
            json.dump(model, f, ensure_ascii=False, indent=2)
            f.write('\n')
        print('写出 %s (%d B, %d elements)' % (path, os.path.getsize(path), len(elements)))

    preview(model)


# ────────────────────────── 预览（原网格 vs 生成的 elements） ──────────────────────────
def element_quads(model):
    out = []
    for el in model['elements']:
        f, t = el['from'], el['to']
        shape = [f[0], f[1], f[2], t[0], t[1], t[2]]
        rot = el.get('rotation')
        for face, spec in el['faces'].items():
            uv = spec.get('uv') or [0, 0, 16, 16]
            shift = spec.get('rotation', 0) // 90
            quad = []
            for k, corner in enumerate(FACE_CORNERS[face]):
                du, dv = UV_ORDER[(k + shift) % 4]
                x = shape[0 + (3 if corner[0] else 0)]
                y = shape[1 + (3 if corner[1] else 0)]
                z = shape[2 + (3 if corner[2] else 0)]
                p = (x, y, z)
                if rot:
                    p = rot_axis(p, rot['origin'], 'xyz'.index(rot['axis']), rot['angle'])
                quad.append((p[0], p[1], p[2],
                             (uv[0] if du == 0 else uv[2]) / 16.0,
                             (uv[1] if dv == 0 else uv[3]) / 16.0))
            out.append((spec['texture'].lstrip('#'), quad))
    return out


def preview(model):
    os.makedirs(PREVIEW_DIR, exist_ok=True)
    texes = {}
    for key, (d, fn) in TEX_KEYS.items():
        with open(os.path.join(d, fn), 'rb') as f:
            texes[key] = pu.png_decode(f.read())
    gen = element_quads(model)

    _, _, bones, _, parts, groups, quads = pv.parse_txt(SRC_TXT)
    mats = pv.bone_mats(bones, {}, 0.0)
    xf = make_transform()
    src = []
    for gid, q in quads:
        key = group_tex_key(groups, gid)
        if key is None:
            continue
        m = mats[parts[gid]]
        src.append((key, [(xf(pv.xf(m, v[:3])) + item_uv(key, v[3], v[4])) for v in q]))

    for name, (az, el) in (('front', (0.0, 0.0)), ('side', (90.0, 0.0)),
                           ('top', (0.0, 90.0)), ('threequarter', (35.0, 25.0))):
        a = render_ortho(src, texes, az, el, 240)
        b = render_ortho(gen, texes, az, el, 240)
        sheet(name, a, b, 240)
    print('预览写到 %s（左=作者网格，右=生成的 elements）' % PREVIEW_DIR)


def _basis(az_deg, el_deg):
    az, el = math.radians(az_deg), math.radians(el_deg)
    d = (math.sin(az) * math.cos(el), -math.sin(el), math.cos(az) * math.cos(el))
    up = (0.0, 1.0, 0.0)
    if abs(d[1]) > 0.99:
        up = (0.0, 0.0, -1.0)
    r = norm(cross(d, up))
    u = cross(r, d)
    return d, r, u


def render_ortho(quads, texes, az, el, px, span=11.0):
    d, rx, uy = _basis(az, el)
    size = px
    depth = [-1e30] * (size * size)
    img = [(0, 0, 0, 0)] * (size * size)
    for key, q in quads:
        tex = texes[key]
        pts = []
        for (x, y, z, u, v) in q:
            sz = (x - C) * d[0] + (y - C) * d[1] + (z - C) * d[2]
            cx = (x - C) * rx[0] + (y - C) * rx[1] + (z - C) * rx[2]
            cy = (x - C) * uy[0] + (y - C) * uy[1] + (z - C) * uy[2]
            pts.append((size / 2 + cx / span * (size / 2),
                        size / 2 - cy / span * (size / 2), -sz, u, v))
        p0, p1, p2 = [v[:3] for v in q[:3]]
        nrm = cross(sub(p1, p0), sub(p2, p0))
        if nrm[0] * d[0] + nrm[1] * d[1] + nrm[2] * d[2] > 0:
            continue
        for tri in ((0, 1, 2), (0, 2, 3)):
            a, b, c = pts[tri[0]], pts[tri[1]], pts[tri[2]]
            area = (b[0] - a[0]) * (c[1] - a[1]) - (c[0] - a[0]) * (b[1] - a[1])
            if abs(area) < 1e-9:
                continue
            inv = 1.0 / area
            for py in range(max(0, int(min(a[1], b[1], c[1]))),
                            min(size - 1, int(max(a[1], b[1], c[1])) + 1)):
                for pxx in range(max(0, int(min(a[0], b[0], c[0]))),
                                 min(size - 1, int(max(a[0], b[0], c[0])) + 1)):
                    cxx, cyy = pxx + 0.5, py + 0.5
                    w0 = ((b[0] - cxx) * (c[1] - cyy) - (c[0] - cxx) * (b[1] - cyy)) * inv
                    w1 = ((c[0] - cxx) * (a[1] - cyy) - (a[0] - cxx) * (c[1] - cyy)) * inv
                    w2 = 1.0 - w0 - w1
                    if w0 < -1e-6 or w1 < -1e-6 or w2 < -1e-6:
                        continue
                    dd = w0 * a[2] + w1 * b[2] + w2 * c[2]
                    i = py * size + pxx
                    if dd <= depth[i]:
                        continue
                    uu = w0 * a[3] + w1 * b[3] + w2 * c[3]
                    vv = w0 * a[4] + w1 * b[4] + w2 * c[4]
                    r, g, bb, al = sample(tex, uu, vv)
                    if al < 5:
                        continue
                    depth[i] = dd
                    img[i] = (int(r), int(g), int(bb), 255)
    out = bytearray(size * size * 4)
    for i, p in enumerate(img):
        out[i * 4:i * 4 + 4] = bytes(p)
    return out


def sample(tex, u, v):
    w, h, pxs = tex
    fx = (u * w - 0.5) % w
    fy = (v * h - 0.5) % h
    if fx >= w:          # 浮点舍入：(-1e-16) % 1 == 1.0
        fx = 0.0
    if fy >= h:
        fy = 0.0
    x0, y0 = int(fx), int(fy)
    tx, ty = fx - x0, fy - y0
    x1, y1 = (x0 + 1) % w, (y0 + 1) % h
    p00, p10 = pxs[y0 * w + x0], pxs[y0 * w + x1]
    p01, p11 = pxs[y1 * w + x0], pxs[y1 * w + x1]
    out = []
    for k in range(4):
        top = p00[k] + (p10[k] - p00[k]) * tx
        bot = p01[k] + (p11[k] - p01[k]) * tx
        out.append(top + (bot - top) * ty)
    return out[0], out[1], out[2], out[3]


def sheet(name, left, right, px):
    gap = 8
    W = px * 2 + gap
    out = bytearray(W * px * 4)
    for y in range(px):
        for x in range(px):
            c = 70 if ((x // 16) + (y // 16)) % 2 else 95
            for ox in (0, px + gap):
                i = (y * W + ox + x) * 4
                out[i:i + 4] = bytes((c, c, c, 255))
    for ox, src in ((0, left), (px + gap, right)):
        for y in range(px):
            for x in range(px):
                i = (y * px + x) * 4
                if src[i + 3]:
                    j = (y * W + ox + x) * 4
                    out[j:j + 4] = src[i:i + 4]
    pu.png_write_rgba(os.path.join(PREVIEW_DIR, 'cmp_%s.png' % name), W, px, out)


if __name__ == '__main__':
    main()
