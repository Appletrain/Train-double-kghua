#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""K卡展示柜（闪卡/kcard_display_cabinet.glb）→ mod 静态资源烘焙（M5.5 → 10-06 展示柜重置：空柜 + 六槽锚点）。

GLB 结构（THREE.GLTFExporter 导出，实测 25,676B）：17 节点 / 11 mesh / 7 材质，纯 PBR 无贴图：
  - 底座(mesh0) + 底搁板(mesh1/4) + 四角柱(mesh2×4) + 顶盖(mesh3) + 背板(mesh7) + 两层搁板(mesh8×2)
    = 深色柜体（材质 0/1/3/4）
  - 四面玻璃（mesh5×2/mesh6×2，材质 2，alphaMode=BLEND α=0.35）
  - 2 盏射灯（mesh9/10，材质 5/6，emissive 1.5）
  尺度：宽深 3.34 单位 → 1×1 格（SCALE=1/3.34），高 5.53 → ≈1.656 格；模型正面 = +z（玻璃门侧）。

10-06 改版（K卡展示柜重置）：**不再烘任何卡片**——柜子放置后为空，卡片由 mod 运行时按
  BE 状态动态绘制（KcardCabinetSlotDraw），玩家花 K币按天租展示位。本脚本额外导出：
    `# slot <i> cx cy cz rx ry rz ux uy uz nx ny nz w h` ×6 —— 展示位锚点（模型局部坐标，单位=格；
      i=0/1/2 上层左中右、3/4/5 下层左中右；normal 朝 +z 玻璃门侧；w/h=卡片宽高）。
    `# plate <i> …` ×6 —— 金色铭牌锚点（同格式）：贴在搁板前立面外 +0.002 格、顶边恒在卡片
      底边之下（构造性保证不遮挡卡片）；铭牌内容（持有者 game id）由 mod 运行时绘制。

输出（assets/western_cowboy/）：
  1. kcard_cabinet.txt —— `# bounds` + 6×`# slot` + 6×`# plate` + 组头
     `# group <id> <mode> <r> <g> <b> <a> <textureRL>`（全部组头连续排列）+
     每行 21 字段（组号 + 4×(x y z u v)）的四边形；坐标为「方块中心为原点、底面 y=0」的模型局部
     坐标（单位=格）。mode：opaque=世界光照 / fullbright=常亮 / translucent=玻璃（渲染时最后请求批次）。
     组输出顺序 = 渲染批次顺序：opaque → fullbright → translucent。
  2. textures/block/kcard_cabinet_white.png —— 柜体与玻璃共用的纯白贴图（实际颜色由顶点色带）。

用法：python tools/bake_kcard_cabinet.py [--report]
"""
import json
import os
import struct
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)                      # cowboy_build_src
GLB_PATH = os.path.join(os.path.dirname(ROOT), '闪卡', 'kcard_display_cabinet.glb')
OUT_ROOT = os.path.join(ROOT, 'src', 'main', 'resources', 'assets', 'western_cowboy')

# ── 尺度与展示位布置（原始 glTF 坐标；烘焙时统一 ×SCALE、减锚点） ──
SCALE = 1.0 / 3.34          # 宽深 3.34 → 1.00 格（用户拍板：占地 1×1）
SHELF_TOPS = (0.87, 3.532)  # 两层搁板顶面 y（mesh8 两节点：0.85±0.02 / 3.512±0.02）
CARD_HW = 0.30              # 卡片半宽（0.6×0.9 = 2:3）
CARD_HH = 0.45              # 卡片半高
CARD_X3 = (-0.75, 0.0, 0.75)  # 每层三列（左中右）卡中心 x（raw；|x|+0.30=1.05 < 玻璃内沿）
GLASS_INNER = 1.42          # 玻璃内沿 x（raw，M5.5 自检沿用）
# 展示位索引：0/1/2 = 上层（SHELF_TOPS[1]）左中右；3/4/5 = 下层（SHELF_TOPS[0]）左中右。
# 卡片中心平面 z=0（柜深中点），正/背面 ±0.002 格的错开由 mod 运行时绘制时加（防 z-fight）。

# 金色铭牌（持有者 game id）：贴搁板前立面之外、顶边压在搁板顶面（=卡底边）之下。
PLATE_W = 0.60              # 铭牌宽（raw，= 卡片同宽）
PLATE_H = 0.24              # 铭牌高（raw）
PLATE_GAP = 0.01            # 铭牌顶边 ÷ 搁板顶面（卡底边）的间隙（raw；恒不越卡——构造性保证）
PLATE_EPS = 0.002 / SCALE   # 铭牌 z 在搁板前立面之外 +0.002 格（raw，防 z-fight）

# 玻璃透明度：GLB 原值 α=0.35（配合 KHR_materials_transmission 0.92 的物理玻璃，近似全透明），
# MC 只有普通 alpha 混合，照搬 0.35 会把整个柜面洗成一片白灰（卡片也看不清）→ 折中到 0.20：
# 仍有玻璃质感与高光倾向，柜内卡片/背板可读。
GLASS_ALPHA = 51

WHITE_RL = 'western_cowboy:textures/block/kcard_cabinet_white.png'

COMPONENT = {5120: ('b', 1), 5121: ('B', 1), 5122: ('h', 2), 5123: ('H', 2),
             5125: ('I', 4), 5126: ('f', 4)}
NCOMP = {'SCALAR': 1, 'VEC2': 2, 'VEC3': 3, 'VEC4': 4, 'MAT4': 16}


# ────────────────────────── GLB / 访问器 / 矩阵（照 bake_website_model.py） ──────────────────────────
def load_glb(path):
    with open(path, 'rb') as f:
        data = f.read()
    magic, _version, length = struct.unpack_from('<4sII', data, 0)
    if magic != b'glTF':
        raise ValueError('不是 GLB 文件: %r' % magic)
    off, js, blob = 12, None, None
    while off < length:
        clen, ctype = struct.unpack_from('<I4s', data, off)
        off += 8
        chunk = data[off:off + clen]
        off += clen
        if ctype == b'JSON':
            js = json.loads(chunk.decode('utf-8'))
        elif ctype == b'BIN\x00':
            blob = chunk
    return js, blob


def read_accessor(g, blob, idx):
    a = g['accessors'][idx]
    bv = g['bufferViews'][a['bufferView']]
    fmt, size = COMPONENT[a['componentType']]
    n = NCOMP[a['type']]
    base = bv.get('byteOffset', 0) + a.get('byteOffset', 0)
    stride = bv.get('byteStride') or size * n
    un = struct.Struct('<' + fmt * n).unpack_from
    return [un(blob, base + i * stride) for i in range(a['count'])]


def mat_identity():
    return [1.0 if i % 5 == 0 else 0.0 for i in range(16)]


def mat_mul(a, b):
    out = [0.0] * 16
    for c in range(4):
        for r in range(4):
            out[c * 4 + r] = (a[r] * b[c * 4] + a[4 + r] * b[c * 4 + 1]
                              + a[8 + r] * b[c * 4 + 2] + a[12 + r] * b[c * 4 + 3])
    return out


def mat_from_trs(t, r, s):
    x, y, z, w = r
    rm = [
        1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w),
        2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w),
        2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y),
    ]
    m = [0.0] * 16
    for c in range(3):
        for rr in range(3):
            m[c * 4 + rr] = rm[rr * 3 + c] * s[c]
    m[12], m[13], m[14], m[15] = t[0], t[1], t[2], 1.0
    return m


def node_matrix(node):
    if 'matrix' in node:
        return list(node['matrix'])
    return mat_from_trs(node.get('translation', (0, 0, 0)),
                        node.get('rotation', (0, 0, 0, 1)),
                        node.get('scale', (1, 1, 1)))


def xform(m, v):
    x, y, z = v
    return (m[0] * x + m[4] * y + m[8] * z + m[12],
            m[1] * x + m[5] * y + m[9] * z + m[13],
            m[2] * x + m[6] * y + m[10] * z + m[14])


def reconstruct_quad(grp, vtx, uvs, eps=1e-6):
    """每 6 个索引还原四边形（照 bake_website_model.py；纯三角形返回 None 由调用方退化）。"""
    key = lambda i: (round(vtx[i][0] / eps), round(vtx[i][1] / eps), round(vtx[i][2] / eps))
    groups = {}
    for i in grp:
        groups.setdefault(key(i), []).append(i)
    if len(groups) != 4:
        return None
    for ids in groups.values():
        u0 = (round(uvs[ids[0]][0], 6), round(uvs[ids[0]][1], 6))
        if any((round(uvs[i][0], 6), round(uvs[i][1], 6)) != u0 for i in ids):
            return None
    tri1 = [key(grp[0]), key(grp[1]), key(grp[2])]
    tri2 = [key(grp[3]), key(grp[4]), key(grp[5])]
    shared = [k for k in tri1 if k in tri2]
    if len(shared) != 2 or len(set(tri1)) != 3 or len(set(tri2)) != 3:
        return None
    lone1 = [k for k in tri1 if k not in shared]
    lone2 = [k for k in tri2 if k not in shared]
    if len(lone1) != 1 or len(lone2) != 1:
        return None
    i0 = tri1.index(lone1[0])
    rot = tri1[i0:] + tri1[:i0]
    order = [rot[0], rot[1], lone2[0], rot[2]]
    if len(set(order)) != 4:
        return None
    first = {k: groups[k][0] for k in groups}
    return [(*vtx[first[k]], *uvs[first[k]]) for k in order]


# ────────────────────────── 材质 → 组属性 ──────────────────────────
def srgb8(c):
    """线性颜色分量 → 8bit sRGB（顶点色按 c^(1/2.2) 编码）。"""
    return max(0, min(255, int(round((max(0.0, c) ** (1.0 / 2.2)) * 255.0))))


def material_mode(mat):
    if mat.get('alphaMode') == 'BLEND':
        return 'translucent'
    if mat.get('emissiveFactor', [0, 0, 0]) != [0, 0, 0] or 'KHR_materials_emissive_strength' in mat.get('extensions', {}):
        return 'fullbright'
    return 'opaque'


def material_rgba(mat):
    f = mat.get('pbrMetallicRoughness', {}).get('baseColorFactor', [1, 1, 1, 1])
    if mat.get('alphaMode') == 'BLEND':
        return (srgb8(f[0]), srgb8(f[1]), srgb8(f[2]), GLASS_ALPHA)  # 见 GLASS_ALPHA 注释
    return (srgb8(f[0]), srgb8(f[1]), srgb8(f[2]), max(0, min(255, int(round(f[3] * 255)))))


# ────────────────────────── 烘焙 ──────────────────────────
def bake(glb_path=GLB_PATH):
    """→ (groups, bbox_raw)
    groups : [(mode, r, g, b, a, textureRL, [quad...])]，quad = [(x,y,z,u,v) ×4]，原始 glTF 坐标。
    组顺序 = 渲染批次顺序：opaque（按材质序）→ fullbright（射灯 → 卡面）→ translucent（玻璃）。
    """
    g, blob = load_glb(glb_path)
    nodes = g.get('nodes', [])
    meshes = g.get('meshes', [])
    if any('skin' in n for n in nodes):
        raise ValueError('展示柜不应含蒙皮网格')

    mats = g.get('materials', [])
    mat_attr = [(*material_rgba(m), material_mode(m)) for m in mats]

    world = {}
    def walk(i, parent):
        m = mat_mul(parent, node_matrix(nodes[i]))
        world[i] = m
        for ch in nodes[i].get('children', []):
            walk(ch, m)
    roots = []
    for sc in g.get('scenes', []):
        roots.extend(sc.get('nodes', []))
    for i in range(len(nodes)):
        if i not in roots and not any(i in n.get('children', []) for n in nodes):
            roots.append(i)
    for r in roots:
        walk(r, mat_identity())

    bb = [float('inf')] * 3 + [float('-inf')] * 3
    def track(p):
        for k in range(3):
            bb[k] = min(bb[k], p[k])
            bb[k + 3] = max(bb[k + 3], p[k])

    by_key = {}   # key(mode,r,g,b,a,texRL) → list[quad]，保持首次出现顺序
    tris_only = 0
    for ni, node in enumerate(nodes):
        if 'mesh' not in node:
            continue
        mesh = meshes[node['mesh']]
        node_mat = world.get(ni, mat_identity())
        for prim in mesh['primitives']:
            if prim.get('mode', 4) != 4:
                raise ValueError('只支持三角形图元（mode=4）')
            pos = read_accessor(g, blob, prim['attributes']['POSITION'])
            uvs = read_accessor(g, blob, prim['attributes']['TEXCOORD_0'])
            idx = [i[0] for i in read_accessor(g, blob, prim['indices'])]
            r, gg, b, a, mode = mat_attr[prim.get('material', 0)]
            key = (mode, r, gg, b, a, WHITE_RL)
            quads = by_key.setdefault(key, [])
            vtx = [xform(node_mat, p) for p in pos]
            for p in vtx:
                track(p)
            for s in range(0, len(idx) - 5, 6):
                grp = idx[s:s + 6]
                quad = reconstruct_quad(grp, vtx, uvs)
                if quad is None:
                    for t in (grp[:3], grp[3:]):
                        quads.append([(*vtx[t[0]], *uvs[t[0]]), (*vtx[t[1]], *uvs[t[1]]),
                                      (*vtx[t[2]], *uvs[t[2]]), (*vtx[t[2]], *uvs[t[2]])])
                        tris_only += 1
                    continue
                quads.append(quad)
            if len(idx) % 6:
                raise ValueError('索引数不是 6 的倍数：%d' % len(idx))

    # 组顺序 = 渲染批次顺序：opaque → fullbright（射灯）→ translucent（玻璃最后）
    grouped = {mode: [] for mode in ('opaque', 'fullbright', 'translucent')}
    for (mode, r, gg, b, a, tex), quads in by_key.items():
        if quads:
            grouped[mode].append((mode, r, gg, b, a, tex, quads))
    groups = grouped['opaque'] + grouped['fullbright'] + grouped['translucent']
    return groups, tuple(bb), tris_only


def main():
    report = '--report' in sys.argv
    groups, bb, tris_only = bake()
    n_quads = sum(len(q) for *_x, q in groups)
    print('烘焙完成：%d 组 / %d 个四边形%s' % (len(groups), n_quads,
          ('（其中 %d 个退化为三角形）' % tris_only) if tris_only else ''))
    print('原始 bbox（glTF 坐标）：x[%.4f, %.4f] y[%.4f, %.4f] z[%.4f, %.4f]'
          % (bb[0], bb[3], bb[1], bb[4], bb[2], bb[5]))

    ax, az = (bb[0] + bb[3]) / 2.0, (bb[2] + bb[5]) / 2.0
    an_y = 0.0
    print('锚点：x=%.4f y=%.4f z=%.4f；SCALE=%.6f → 缩放后 x[%.4f,%.4f] y[%.4f,%.4f] z[%.4f,%.4f]'
          % (ax, an_y, az, SCALE, (bb[0]-ax)*SCALE, (bb[3]-ax)*SCALE,
             (bb[1]-an_y)*SCALE, (bb[4]-an_y)*SCALE, (bb[2]-az)*SCALE, (bb[5]-az)*SCALE))

    # 自检 1：占地 ≈ 1×1、高 ≈ 1.656
    w, h, d = (bb[3]-bb[0])*SCALE, (bb[4]-bb[1])*SCALE, (bb[5]-bb[2])*SCALE
    assert abs(w - 1.0) < 0.01 and abs(d - 1.0) < 0.01, '占地不是 1×1：%.4f×%.4f' % (w, d)
    assert abs(h - 1.656) < 0.01, '高度不符：%.4f' % h

    # 分组建模（缩放 + 锚点）
    def tx(p):
        return ((p[0] - ax) * SCALE, (p[1] - an_y) * SCALE, (p[2] - az) * SCALE)

    # 自检 2：两层搁板顶面存在（+y 法线的大水平面），并记下每层顶面的 x/z 范围
    top_ext = {}   # y(round3) → [xmin, xmax, zmin, zmax]
    for mode, *_c, tex, quads in groups:
        if tex != WHITE_RL:
            continue
        for q in quads:
            (x0, y0, z0, *_r0), (x1, y1, z1, *_r1), (x2, y2, z2, *_r2), *_ = q
            e1 = (x1 - x0, y1 - y0, z1 - z0)
            e2 = (x2 - x0, y2 - y0, z2 - z0)
            n = (e1[1] * e2[2] - e1[2] * e2[1], e1[2] * e2[0] - e1[0] * e2[2], e1[0] * e2[1] - e1[1] * e2[0])
            ln = (n[0] ** 2 + n[1] ** 2 + n[2] ** 2) ** 0.5
            if ln > 0.1 and n[1] / ln > 0.99 and abs(y0 - y1) < 1e-3 and abs(y0 - y2) < 1e-3:
                area = abs(e1[0] * e2[2] - e1[2] * e2[0]) * 0.5
                if area > 2.0:
                    e = top_ext.setdefault(round(y0, 3),
                                           [float('inf'), float('-inf'), float('inf'), float('-inf')])
                    e[0], e[1] = min(e[0], min(x0, x1, x2)), max(e[1], max(x0, x1, x2))
                    e[2], e[3] = min(e[2], min(z0, z1, z2)), max(e[3], max(z0, z1, z2))
    for st in SHELF_TOPS:
        assert round(st, 3) in top_ext, '搁板顶面 y=%.3f 未找到（实际大水平面：%s）' % (st, sorted(top_ext))
    print('搁板自检：两层顶面 %s 均在烘焙结果中（x/z 范围已记录）' % list(SHELF_TOPS))

    # 自检 3：搁板前立面（+z 法线的竖立面、位于搁板 y 带内、前伸最深）→ 铭牌贴附平面
    def shelf_front(st, band=0.30, z_eps=1e-3):
        best_z = None
        for mode, *_c, tex, quads in groups:
            if tex != WHITE_RL:
                continue
            for q in quads:
                (x0, y0, z0, *_r0), (x1, y1, z1, *_r1), (x2, y2, z2, *_r2), *_ = q
                if max(abs(z0 - z1), abs(z0 - z2)) > z_eps:
                    continue                                  # 非等 z 面
                ys = (y0, y1, y2)
                if min(ys) < st - band or max(ys) > st + z_eps:
                    continue                                  # 不在搁板 y 带内
                e1 = (x1 - x0, y1 - y0, z1 - z0)
                e2 = (x2 - x0, y2 - y0, z2 - z0)
                n = (e1[1] * e2[2] - e1[2] * e2[1], e1[2] * e2[0] - e1[0] * e2[2], e1[0] * e2[1] - e1[1] * e2[0])
                ln = (n[0] ** 2 + n[1] ** 2 + n[2] ** 2) ** 0.5
                if ln < 0.1 or n[2] / ln < 0.99:
                    continue                                  # 不朝 +z（玻璃门侧）
                if best_z is None or z0 > best_z:
                    best_z = z0
        assert best_z is not None, '搁板 y=%.3f 前立面（+z 竖面）未找到' % st
        return best_z

    shelf_front_z = [shelf_front(st) for st in SHELF_TOPS]
    print('搁板前立面 z：下层 %.4f / 上层 %.4f（铭牌外贴 +%.4f raw = +0.002 格）'
          % (shelf_front_z[0], shelf_front_z[1], PLATE_EPS))

    # 自检 4：六个展示位 —— 在玻璃内、落在搁板 x/z 范围内、底贴搁板顶面
    slots = []   # (i, cx, cy, cz, shelf_top)
    for i in range(6):
        shelf_top = SHELF_TOPS[1] if i < 3 else SHELF_TOPS[0]   # 前 3 槽上层、后 3 槽下层
        cx = CARD_X3[i % 3]
        slots.append((i, cx, shelf_top + CARD_HH, 0.0, shelf_top))
        assert abs(cx) + CARD_HW < GLASS_INNER, '槽 %d x=%.3f 超出玻璃内沿 %.2f' % (i, cx, GLASS_INNER)
        e = top_ext[round(shelf_top, 3)]
        assert e[0] <= cx - CARD_HW and cx + CARD_HW <= e[1], '槽 %d 卡片 x 超出搁板范围' % i
        assert e[2] <= 0.0 <= e[3], '槽 %d 卡片 z=0 不在搁板 z 范围内' % i

    # 自检 5：六块铭牌 —— 顶边压在卡底边（搁板顶面）之下、贴前立面之外、不越柜体前缘
    card_front_z = 0.002 / SCALE            # mod 运行时卡片前片 z（+0.002 格）
    plates = []   # (i, cx, cy, cz)
    for i, cx, _cy, _cz, shelf_top in slots:
        front_z = shelf_front_z[1] if i < 3 else shelf_front_z[0]
        pcz = front_z + PLATE_EPS
        pcy = shelf_top - PLATE_GAP - PLATE_H / 2.0
        plates.append((i, cx, pcy, pcz))
        assert pcy + PLATE_H / 2.0 <= shelf_top + 1e-9, '铭牌 %d 顶边越过卡底边' % i
        assert pcz > card_front_z, '铭牌 %d z=%.4f 未越过卡片前脸 %.4f' % (i, pcz, card_front_z)
        assert pcz < bb[5] - 0.02, '铭牌 %d z 超出柜体前缘' % i
    print('展示位自检：6 槽（3 列×2 层）卡 %.3f×%.3f 格、列距 %.4f 格；铭牌 %.3f×%.3f 格、'
          '顶边压在卡底边下 %.3f 格、贴前立面 +0.002 格（不遮挡：构造性保证）'
          % (CARD_HW * 2 * SCALE, CARD_HH * 2 * SCALE, (CARD_X3[1] - CARD_X3[0]) * SCALE,
             PLATE_W * SCALE, PLATE_H * SCALE, PLATE_GAP * SCALE))
    print('  槽位表（模型局部坐标，单位=格）：')
    for i, cx, cy, cz, st in slots:
        sx, sy, sz = tx((cx, cy, cz))
        print('    # slot %d（%s层%s） center=(%.4f, %.4f, %.4f)  卡底 y=%.4f  %d K币/天'
              % (i, '上' if i < 3 else '下', '左中右'[i % 3], sx, sy, sz, (st - an_y) * SCALE,
                 (10, 15, 10, 5, 5, 5)[i]))

    lines = ['# western_cowboy kcard display cabinet (baked from 闪卡/kcard_display_cabinet.glb'
             ' by tools/bake_kcard_cabinet.py)',
             '# 坐标：方块中心为原点、方块底面 y=0 的模型局部坐标（单位=格）；tex 见 textures/block/*.png',
             '# bounds %.6f %.6f %.6f %.6f %.6f %.6f' % ((bb[0]-ax)*SCALE, (bb[1]-an_y)*SCALE, (bb[2]-az)*SCALE,
                                                          (bb[3]-ax)*SCALE, (bb[4]-an_y)*SCALE, (bb[5]-az)*SCALE)]
    # 六个展示位锚点（卡面平面 z=0；mod 运行时卡片前/后片各 ±0.002 格防 z-fight）
    # 格式：中心(3) + right(3) + up(3) + normal(3) + w h（w/h 已缩放）
    for i, cx, cy, cz, _st in slots:
        sx, sy, sz = tx((cx, cy, cz))
        lines.append('# slot %d %.6f %.6f %.6f 1 0 0 0 1 0 0 0 1 %.6f %.6f'
                     % (i, sx, sy, sz, CARD_HW * 2 * SCALE, CARD_HH * 2 * SCALE))
    # 六块金色铭牌锚点（贴搁板前立面 +2px raw；顶边恒在卡底边之下 → 构造性不遮挡）
    for i, cx, cy, cz in plates:
        sx, sy, sz = tx((cx, cy, cz))
        lines.append('# plate %d %.6f %.6f %.6f 1 0 0 0 1 0 0 0 1 %.6f %.6f'
                     % (i, sx, sy, sz, PLATE_W * SCALE, PLATE_H * SCALE))
    body = []
    for gid, (mode, r, gg, b, a, tex, quads) in enumerate(groups):
        lines.append('# group %d %s %d %d %d %d %s' % (gid, mode, r, gg, b, a, tex))
    for gid, (mode, r, gg, b, a, tex, quads) in enumerate(groups):
        for q in quads:
            parts = [str(gid)]
            for (x, y, z, u, v) in q:
                sx, sy, sz = tx((x, y, z))
                parts.extend(('%.6f' % sx, '%.6f' % sy, '%.6f' % sz, '%.6f' % u, '%.6f' % v))
            body.append(' '.join(parts))
    lines.extend(body)

    for gid, (mode, r, gg, b, a, tex, quads) in enumerate(groups):
        o = [float('inf')] * 3 + [float('-inf')] * 3
        for q in quads:
            for (x, y, z, _u, _v) in q:
                sx, sy, sz = tx((x, y, z))
                for k, val in enumerate((sx, sy, sz)):
                    o[k] = min(o[k], val)
                    o[k + 3] = max(o[k + 3], val)
        print('  组 %2d %-11s rgb(%3d,%3d,%3d,a=%3d) %3d 面  bbox x[%.3f,%.3f] y[%.3f,%.3f] z[%.3f,%.3f]  %s'
              % (gid, mode, r, gg, b, a, len(quads), o[0], o[3], o[1], o[4], o[2], o[5],
                 tex.split('/')[-1]))

    if report:
        return

    root = os.path.normpath(OUT_ROOT)
    os.makedirs(os.path.join(root, 'textures', 'block'), exist_ok=True)
    txt_path = os.path.join(root, 'kcard_cabinet.txt')
    with open(txt_path, 'w', encoding='utf-8', newline='\n') as f:
        f.write('\n'.join(lines) + '\n')

    from png_util import png_write_rgba
    white_path = os.path.join(root, 'textures', 'block', 'kcard_cabinet_white.png')
    png_write_rgba(white_path, 8, 8, bytes([255, 255, 255, 255] * 64))

    print('已写入 %s（%d 行 / %.1f KB）' % (txt_path, len(lines), os.path.getsize(txt_path) / 1024.0))
    print('已写入 %s' % white_path)


if __name__ == '__main__':
    main()
