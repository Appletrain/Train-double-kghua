#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把「列车小网站」场景模型（Blockbench 导出的 GLB）离线烘焙成 mod 静态资源。

输入：C:\\Users\\张大妈\\Desktop\\mc皮肤\\列车小网站.glb
      （场景 = 皮肤人物 + 画架（画布 = 网站画面）+ 椅子，14 节点 / 5 mesh / 7 材质 / 7 PNG）

输出（写入 src/main/resources/assets/western_cowboy/）：
  1. website_scene.txt —— 每行一个四边形："tex x y z u v" × 4 顶点
        tex  = 贴图槽位（0..6，对应 website_scene_<tex>.png）
        x y z = 方块中心为原点、方块底面 y=0 的模型局部坐标（单位=格）
        u v   = 贴图 UV（左上原点，与 MC 一致，直通不翻转）
     文件头 3 行 `#` 注释给出 边界盒 / 画布贴图槽位 / 顶点数，供渲染器与方块形状使用。
  2. textures/block/website_scene_<i>.png —— 7 张贴图，原始字节直出（不缩放/不重新编码）
  3. textures/item/website_board.png —— 物品图标（64×64 RGBA）：裁「标牌正面」区域缩进去，
     让网站方块的物品栏图标一眼认得出（画布贴图那张手写告示牌）

为什么要烘焙：mod 不引入 glTF/GeckoLib 依赖（全仓零 addVertex 之外的模型基建），
把静态场景一次性烘成四边形列表 + PNG，客户端渲染器只做「逐四边形 addVertex」，
零解析开销、零崩溃风险（与基座 CustomPlayerPlushModel / SREPlushBlockEntityRenderer 同范式）。

烘焙算法（glTF 2.0 规范）：
  - 普通网格：顶点用节点世界矩阵（TRS 逐级相乘）变换
  - 蒙皮网格（人物，JOINTS_0 + WEIGHTS_0 + inverseBindMatrices）：
      顶点 = Σ_k w_k · (worldMatrix(joints[ik]) · IBM[ik]) · v
    （规范规定蒙皮网格忽略自身节点变换，故用关节矩阵而非节点矩阵）
  - 四边形还原：每 6 个索引一组，按导出器两种常见三角形拆分顺序还原为 4 个角

用法：python tools/bake_website_model.py [--report]
"""
import json
import os
import struct
import sys

GLB_PATH = r"C:\Users\张大妈\Desktop\mc皮肤\列车小网站.glb"
OUT_ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                        '..', 'src', 'main', 'resources', 'assets', 'western_cowboy')
ICON_PATH = os.path.join(OUT_ROOT, 'textures', 'item', 'website_board.png')

# ── 锚点：模型局部坐标原点（模型 (0,0,0) 映射到方块中心底面）──
# y 锚点取作者地面 y=0（模型底 y≈-0.03 是旋转件轻微出界，忽略）
# x/z 锚点 = 场景脚印中心，使整个场景以方块为中心展开（数值见 --report 输出的脚印）
ANCHOR_Y = 0.0

COMPONENT = {5120: ('b', 1), 5121: ('B', 1), 5122: ('h', 2), 5123: ('H', 2),
             5125: ('I', 4), 5126: ('f', 4)}
NCOMP = {'SCALAR': 1, 'VEC2': 2, 'VEC3': 3, 'VEC4': 4, 'MAT4': 16}


# ────────────────────────── GLB / 访问器 ──────────────────────────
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
    """读访问器 → 元组列表（每个元素 NCOMP 个分量）"""
    a = g['accessors'][idx]
    bv = g['bufferViews'][a['bufferView']]
    fmt, size = COMPONENT[a['componentType']]
    n = NCOMP[a['type']]
    base = bv.get('byteOffset', 0) + a.get('byteOffset', 0)
    stride = bv.get('byteStride') or size * n
    un = struct.Struct('<' + fmt * n).unpack_from
    return [un(blob, base + i * stride) for i in range(a['count'])]


# ────────────────────────── 矩阵（列主序，与 glTF 一致） ──────────────────────────
def mat_identity():
    return [1.0 if i % 5 == 0 else 0.0 for i in range(16)]


def mat_mul(a, b):
    """a ∘ b（先 b 后 a），列主序索引 m[col*4+row]"""
    out = [0.0] * 16
    for c in range(4):
        for r in range(4):
            out[c * 4 + r] = (a[r] * b[c * 4] + a[4 + r] * b[c * 4 + 1]
                              + a[8 + r] * b[c * 4 + 2] + a[12 + r] * b[c * 4 + 3])
    return out


def mat_from_trs(t, r, s):
    x, y, z, w = r
    # 四元数 → 旋转矩阵（行主序书写，落到列主序槽位）
    rm = [
        1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w),
        2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w),
        2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y),
    ]
    m = [0.0] * 16
    for c in range(3):
        for rr in range(3):
            m[c * 4 + rr] = rm[rr * 3 + c] * s[c]
    # 平移在「第 3 列」= 下标 12/13/14（列主序；下标 3/7/11 是第 3 行，恒 0）
    m[12], m[13], m[14], m[15] = t[0], t[1], t[2], 1.0
    return m


def node_matrix(node):
    if 'matrix' in node:
        return list(node['matrix'])  # glTF 的 matrix 本身就是列主序
    return mat_from_trs(node.get('translation', (0, 0, 0)),
                        node.get('rotation', (0, 0, 0, 1)),
                        node.get('scale', (1, 1, 1)))


def xform(m, v):
    x, y, z = v
    return (m[0] * x + m[4] * y + m[8] * z + m[12],
            m[1] * x + m[5] * y + m[9] * z + m[13],
            m[2] * x + m[6] * y + m[10] * z + m[14])


def xform_dir(m, v):
    x, y, z = v
    return (m[0] * x + m[4] * y + m[8] * z,
            m[1] * x + m[5] * y + m[9] * z,
            m[2] * x + m[6] * y + m[10] * z)


# ────────────────────────── 四边形还原 ──────────────────────────
def reconstruct_quad(grp, vtx, uvs, eps=1e-6):
    """把「每 6 个索引一组」还原成一个四边形（边界序 4 个顶点，含 UV）。

    Blockbench 的导出按顶点去重拆过点，同一位置可能有多个索引（UV 缝/硬边），
    所以不能靠索引相等判断，要按「位置」合并：
      - 6 个索引恰好覆盖 4 个不同位置 → 四边形；两个三角形的公共边 = 对角线，
        公共边两侧「各自独有」的顶点是对角，按 (独有1 → 公共边→ 独有2) 绕一圈即边界序。
      - 覆盖不足/超过 4 个位置（纯三角形）→ 返回 None，由调用方按三角形退化处理。
    顶点 UV 取该位置首次出现的值；同一位置出现多个不同 UV（UV 缝）时返回 None 保真。
    """
    key = lambda i: (round(vtx[i][0] / eps), round(vtx[i][1] / eps), round(vtx[i][2] / eps))
    groups = {}
    for i in grp:
        groups.setdefault(key(i), []).append(i)
    if len(groups) != 4:
        return None
    # 同一位置出现多个不同 UV（UV 缝）→ 不能合并，交回调用方按三角形处理
    for ids in groups.values():
        u0 = (round(uvs[ids[0]][0], 6), round(uvs[ids[0]][1], 6))
        if any((round(uvs[i][0], 6), round(uvs[i][1], 6)) != u0 for i in ids):
            return None
    tri1 = [key(grp[0]), key(grp[1]), key(grp[2])]
    tri2 = [key(grp[3]), key(grp[4]), key(grp[5])]
    shared = [k for k in tri1 if k in tri2]     # 公共边 = 四边形的对角线
    if len(shared) != 2 or len(set(tri1)) != 3 or len(set(tri2)) != 3:
        return None
    lone1 = [k for k in tri1 if k not in shared]
    lone2 = [k for k in tri2 if k not in shared]
    if len(lone1) != 1 or len(lone2) != 1:
        return None
    # 边界序：从 tri1 的独有顶点出发，绕 tri1 其余两顶点 → tri2 的独有顶点 → 回起点
    i0 = tri1.index(lone1[0])
    rot = tri1[i0:] + tri1[:i0]                 # [独有1, 公共顶点A, 公共顶点B]
    order = [rot[0], rot[1], lone2[0], rot[2]]
    if len(set(order)) != 4:
        return None
    first = {k: groups[k][0] for k in groups}
    return [(*vtx[first[k]], *uvs[first[k]]) for k in order]


# ────────────────────────── 烘焙 ──────────────────────────
def bake(glb_path=GLB_PATH):
    """烘焙 → (quads, images, bbox)
    quads  : [(tex, [(x,y,z,u,v) ×4]), ...]  坐标 = glTF 原始坐标（未加锚点）
    images : [PNG bytes ×N]
    bbox   : (minx, miny, minz, maxx, maxy, maxz)
    """
    g, blob = load_glb(glb_path)
    nodes = g.get('nodes', [])
    meshes = g.get('meshes', [])
    skins = g.get('skins', [])

    # 材质槽位 → 贴图槽位：按 baseColorTexture.index 去重排序（同图共用一个 txt 槽）
    tex_of_material = {}
    seen = {}
    for mi, mat in enumerate(g.get('materials', [])):
        tix = mat.get('pbrMetallicRoughness', {}).get('baseColorTexture', {}).get('index')
        if tix is None:
            raise ValueError('材质 %d 没有 baseColorTexture' % mi)
        tex = g['textures'][tix]
        img = tex.get('source')
        if img is None:
            raise ValueError('贴图 %d 没有 source（不支持扩展纹理）' % tix)
        if img not in seen:
            seen[img] = len(seen)
        tex_of_material[mi] = seen[img]

    images = []
    for img_i in sorted(seen, key=lambda k: seen[k]):
        bv = g['bufferViews'][g['images'][img_i]['bufferView']]
        off = bv.get('byteOffset', 0)
        images.append(blob[off:off + bv['byteLength']])

    # 节点世界矩阵（从场景根往下走；未出现在场景图里的节点也兜底算一遍）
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

    quads = []
    tris_only = 0
    bb = [float('inf')] * 3 + [float('-inf')] * 3

    def track(p):
        for k in range(3):
            if p[k] < bb[k]:
                bb[k] = p[k]
            if p[k] > bb[k + 3]:
                bb[k + 3] = p[k]

    for ni, node in enumerate(nodes):
        if 'mesh' not in node:
            continue
        mesh = meshes[node['mesh']]
        skinned = 'skin' in node
        if skinned:
            skin = skins[node['skin']]
            ibms = read_accessor(g, blob, skin['inverseBindMatrices'])
            joint_mat = [mat_mul(world[j], list(ibm)) for j, ibm in zip(skin['joints'], ibms)]
        else:
            node_mat = world.get(ni, mat_identity())

        for prim in mesh['primitives']:
            if prim.get('mode', 4) != 4:
                raise ValueError('只支持三角形图元（mode=4），遇到 mode=%s' % prim.get('mode'))
            pos = read_accessor(g, blob, prim['attributes']['POSITION'])
            uvs = read_accessor(g, blob, prim['attributes']['TEXCOORD_0'])
            idx = [i[0] for i in read_accessor(g, blob, prim['indices'])]
            mat_i = prim.get('material')
            tex = tex_of_material.get(mat_i, 0)

            if skinned:
                joints = read_accessor(g, blob, prim['attributes']['JOINTS_0'])
                weights = read_accessor(g, blob, prim['attributes']['WEIGHTS_0'])
                vtx = []
                for vi, p in enumerate(pos):
                    acc = [0.0, 0.0, 0.0]
                    wsum = 0.0
                    for k in range(4):
                        w = weights[vi][k]
                        if w == 0.0:
                            continue
                        wsum += w
                        jm = joint_mat[joints[vi][k]]
                        q = xform(jm, p)
                        acc[0] += q[0] * w
                        acc[1] += q[1] * w
                        acc[2] += q[2] * w
                    if wsum and abs(wsum - 1.0) > 1e-6:
                        acc = [c / wsum for c in acc]
                    vtx.append(tuple(acc))
            else:
                vtx = [xform(node_mat, p) for p in pos]

            for p in vtx:
                track(p)

            for s in range(0, len(idx) - 5, 6):
                grp = idx[s:s + 6]
                quad = reconstruct_quad(grp, vtx, uvs)
                if quad is None:
                    # 还原不出四边形：两个三角形各自退化为「末顶点重复」的四边形（零面积三角形不可见）
                    for t in (grp[:3], grp[3:]):
                        quads.append((tex, [(*vtx[t[0]], *uvs[t[0]]), (*vtx[t[1]], *uvs[t[1]]),
                                            (*vtx[t[2]], *uvs[t[2]]), (*vtx[t[2]], *uvs[t[2]])]))
                        tris_only += 1
                    continue
                quads.append((tex, quad))
            if len(idx) % 6:
                raise ValueError('索引数不是 6 的倍数：%d' % len(idx))
    return quads, images, tuple(bb), len(seen), tris_only


def make_item_icon(png_bytes, size=64, u1=0.28125, v1=0.125):
    """画布贴图 → 物品图标（64×64 RGBA、透明底）。

    取「标牌正面」那一块：本模型烘焙时标牌正面用的 UV 区间 = u[0, 0.28125] v[0, 0.125]
    （画布贴图 2048² 上的 576×256 区域，内容 = 手写「点击 ↓ 前往列车小网站」+ 黄色笑脸），
    按面积平均等比缩放进 size×size 居中，四周留透明。
    """
    from png_util import png_write_rgba, png_decode
    w, h, px = png_decode(png_bytes)
    x0, y0, x1, y1 = 0, 0, max(1, int(w * u1)), max(1, int(h * v1))
    rw, rh = x1 - x0, y1 - y0
    scale = min(size / float(rw), size / float(rh))
    dw, dh = max(1, int(round(rw * scale))), max(1, int(round(rh * scale)))
    ox, oy = (size - dw) // 2, (size - dh) // 2
    out = bytearray(size * size * 4)
    for dy in range(dh):
        sy0 = y0 + dy * rh // dh
        sy1 = max(sy0 + 1, y0 + (dy + 1) * rh // dh)
        for dx in range(dw):
            sx0 = x0 + dx * rw // dw
            sx1 = max(sx0 + 1, x0 + (dx + 1) * rw // dw)
            r = g = b = a = n = 0
            for yy in range(sy0, sy1):
                row = yy * w
                for xx in range(sx0, sx1):
                    p = px[row + xx]
                    r += p[0]
                    g += p[1]
                    b += p[2]
                    a += p[3]
                    n += 1
            if a // n < 128:   # 透明处留空
                continue
            i = ((oy + dy) * size + ox + dx) * 4
            out[i], out[i + 1], out[i + 2], out[i + 3] = r // n, g // n, b // n, 255
    path = os.path.join(ICON_PATH)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    png_write_rgba(path, size, size, bytes(out))
    return path, (dw, dh)


def main():
    report = '--report' in sys.argv
    quads, images, bb, n_tex, tris_only = bake()
    print('烘焙完成：%d 个四边形 / %d 张贴图 / %d 顶点(×4)' % (len(quads), n_tex, len(quads)))
    if tris_only:
        print('  （其中 %d 个非常规拆分退化为三角形）' % tris_only)
    print('原始 bbox（glTF 坐标）：x[%.4f, %.4f] y[%.4f, %.4f] z[%.4f, %.4f]'
          % (bb[0], bb[3], bb[1], bb[4], bb[2], bb[5]))
    # 各贴图槽位脚印 + 字节数（用于确认「画布」槽位 = 网站画面那张）
    per = {}
    for tex, vs in quads:
        o = per.setdefault(tex, [float('inf')] * 3 + [float('-inf')] * 3)
        for (x, y, z, _u, _v) in vs:
            for k, val in enumerate((x, y, z)):
                o[k] = min(o[k], val)
                o[k + 3] = max(o[k + 3], val)
    for tex in sorted(per):
        o = per[tex]
        print('  槽 %d: %d 面  bbox x[%.3f,%.3f] y[%.3f,%.3f] z[%.3f,%.3f]  png=%dB'
              % (tex, sum(1 for t, _ in quads if t == tex), o[0], o[3], o[1], o[4], o[2], o[5], len(images[tex])))

    anchor_x = (bb[0] + bb[3]) / 2.0
    anchor_z = (bb[2] + bb[5]) / 2.0
    print('锚点建议：x=%.4f y=%.4f z=%.4f（场景脚印中心 + 地面）' % (anchor_x, ANCHOR_Y, anchor_z))
    if report:
        return

    # ── 落盘 ──
    root = os.path.normpath(OUT_ROOT)
    tex_dir = os.path.join(root, 'textures', 'block')
    os.makedirs(tex_dir, exist_ok=True)

    # 画布槽位 = 贴图槽位中 PNG 最大的一张（用户给的网站画面截图，实测 96KB 量级）
    canvas_tex = max(range(len(images)), key=lambda i: len(images[i]))

    lines = ['# western_cowboy website scene (baked from 列车小网站.glb by tools/bake_website_model.py)',
             '# 坐标：方块中心为原点、方块底面 y=0 的模型局部坐标；tex 见 textures/block/website_scene_<tex>.png',
             '# bounds %.6f %.6f %.6f %.6f %.6f %.6f' % (bb[0] - anchor_x, bb[1] - ANCHOR_Y, bb[2] - anchor_z,
                                                         bb[3] - anchor_x, bb[4] - ANCHOR_Y, bb[5] - anchor_z),
             '# canvas %d' % canvas_tex]
    for tex, vs in quads:
        parts = [str(tex)]
        for (x, y, z, u, v) in vs:
            parts.extend(('%.6f' % (x - anchor_x), '%.6f' % (y - ANCHOR_Y), '%.6f' % (z - anchor_z),
                          '%.6f' % u, '%.6f' % v))
        lines.append(' '.join(parts))
    txt_path = os.path.join(root, 'website_scene.txt')
    with open(txt_path, 'w', encoding='utf-8', newline='\n') as f:
        f.write('\n'.join(lines) + '\n')

    for i, png in enumerate(images):
        with open(os.path.join(tex_dir, 'website_scene_%d.png' % i), 'wb') as f:
            f.write(png)

    print('已写入 %s（%d 行 / %.1f KB）' % (txt_path, len(lines), os.path.getsize(txt_path) / 1024.0))
    print('已写入 %d 张贴图 → %s' % (len(images), tex_dir))
    print('画布槽位 = %d（%d 字节）' % (canvas_tex, len(images[canvas_tex])))

    icon, (dw, dh) = make_item_icon(images[canvas_tex])
    print('已写入物品图标 %s（内容区 %dx%d，居中留透明）' % (icon, dw, dh))


if __name__ == '__main__':
    main()
