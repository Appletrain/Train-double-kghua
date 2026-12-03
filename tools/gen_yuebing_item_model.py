#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""玥饼手雷：把作者网格烘成**原版 item model（elements 立方体）**，与「事件视界」同一条路。

## 为什么走这条路（10-30 定位）

事件视界（habitrain_skins 的 grenade/black_hole）在手上是**真建模**，靠的不是任何自定义
渲染器，而是一份普通的 `models/item/.../*_in_hand.json`：`textures` + `elements`（原版立方体）
+ `display`（每种展示上下文的旋转/平移/缩放）。SRE 的 `GeneralModel` 直接把它烤进
`BakedModel`，第一人称（FirstPersonModel 走身体+ItemInHandLayer）、第三人称、GUI、掉落物
全部由原版物品渲染管线画——所以我们任何自写 mixin 都插不进 FirstPersonModel 那条路。

本脚本把作者的月饼网格（`yuebing_grenade_fly.txt` 的静止姿态：圆饼轴 = +Y，直径 0.3125 格、
厚 0.125 格）改写成「一层层薄片拼出来的圆饼」：

* 沿 **Z** 切 N 条，第 i 条是 x ∈ [−w(z), w(z)]、y ∈ [−t, t]、z ∈ [z_i, z_i+1] 的立方体，
  w(z) = √(R² − z²) —— 俯视即正圆（边缘的方角由贴图 alpha 再收一道）。
* **上/下** 面贴 `yuebing_face.png`：由原网格沿 −Y 正交投影渲出来的「月饼正脸」，
  UV 按原版 FaceBakery 的角点表排（见下），所以花纹与作者网格逐像素一致。
* **东/西** 面贴 `yuebing_rim.png`：沿 −X 正交投影渲出来的「饼边」。
* 南北两面只有最外侧两条薄片需要，取饼边贴图的一竖条封口。

UV 角点顺序是从 1.21.1 的 `FaceInfo` / `BlockFaceUV` 字节码里抠出来的（rotation=0）：
顶点 0..3 依次吃 (u1,v1)/(u1,v2)/(u2,v1)/(u2,v2)，各面顶点坐标见 `FACE_CORNERS`。

用法：`python tools/gen_yuebing_item_model.py`
"""

import json
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import png_util as pu
import preview_npc_model as pv

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, '..', 'src', 'main', 'resources')
SRC_TXT = os.path.join(RES, 'assets', 'western_cowboy', 'yuebing_grenade_fly.txt')
SRC_TEX = os.path.join(RES, 'assets', 'western_cowboy', 'textures', 'entity', 'yuebing_grenade_body.png')
OUT_FACE = os.path.join(RES, 'assets', 'western_cowboy', 'textures', 'item', 'yuebing_face.png')
OUT_RIM = os.path.join(RES, 'assets', 'western_cowboy', 'textures', 'item', 'yuebing_rim.png')
MODEL_IN_HAND = os.path.join(RES, 'assets', 'starrailexpress', 'models', 'item', 'skins', 'grenade',
                             'yuebing_in_hand.json')
MODEL_DEFAULT = os.path.join(RES, 'assets', 'starrailexpress', 'models', 'item', 'skins', 'grenade',
                             'yuebing.json')
PREVIEW_DIR = os.path.join(os.environ.get('TEMP', '/tmp'), 'ypfix')

# 模型空间：直径 12 单位（0.75 格），厚 4.8 单位（比例照原网格 0.125/0.3125 = 0.4）
C = 8.0     # 原版 elements 的模型中心（0..16 空间）
R = 6.0
T = 2.4
N_STRIPS = 64
FACE_PX = 128
RIM_PX = 128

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
# 顶点 0..3 吃哪一对 UV，照 1.21.1 BlockFaceUV.getU/getV（rotation=0）的字节码：
#   getU: 0,1 → uvs[0]；2,3 → uvs[2]
#   getV: 0,3 → uvs[1]；1,2 → uvs[3]
UV_ORDER = [(0, 0), (0, 1), (1, 1), (1, 0)]


# ────────────────────────── 正交光栅化（RGBA + 深度） ──────────────────────────
def raster(quads, tex, w, h, project):
    """project(v) -> (px, py, depth)；depth 越大越近。返回 rgba bytes（未覆盖处全 0）。"""
    depth = [-1e30] * (w * h)
    img = [(0, 0, 0, 0)] * (w * h)
    for vs in quads:
        pts = [project(v) for v in vs]
        for tri in ((0, 1, 2), (0, 2, 3)):
            a, b, c = pts[tri[0]], pts[tri[1]], pts[tri[2]]
            area = (b[0] - a[0]) * (c[1] - a[1]) - (c[0] - a[0]) * (b[1] - a[1])
            if abs(area) < 1e-9:
                continue
            minx = max(0, int(math.floor(min(a[0], b[0], c[0]))))
            maxx = min(w - 1, int(math.ceil(max(a[0], b[0], c[0]))))
            miny = max(0, int(math.floor(min(a[1], b[1], c[1]))))
            maxy = min(h - 1, int(math.ceil(max(a[1], b[1], c[1]))))
            inv = 1.0 / area
            for py in range(miny, maxy + 1):
                cy = py + 0.5
                for px in range(minx, maxx + 1):
                    cx = px + 0.5
                    w0 = ((b[0] - cx) * (c[1] - cy) - (c[0] - cx) * (b[1] - cy)) * inv
                    w1 = ((c[0] - cx) * (a[1] - cy) - (a[0] - cx) * (c[1] - cy)) * inv
                    w2 = 1.0 - w0 - w1
                    if w0 < -1e-6 or w1 < -1e-6 or w2 < -1e-6:
                        continue
                    d = w0 * a[2] + w1 * b[2] + w2 * c[2]
                    i = py * w + px
                    if d <= depth[i]:
                        continue
                    # 逐像素采样（不能插值顶点色：alpha 与 RGB 会被边缘混合成脏色）
                    uu = w0 * a[3] + w1 * b[3] + w2 * c[3]
                    vv = w0 * a[4] + w1 * b[4] + w2 * c[4]
                    r, g, bb, al = _sample(tex, uu, vv)
                    if al < 5:
                        continue
                    depth[i] = d
                    img[i] = (int(min(255, max(0, r))), int(min(255, max(0, g))),
                              int(min(255, max(0, bb))), int(min(255, max(0, al))))
    out = bytearray(w * h * 4)
    for i, p in enumerate(img):
        out[i * 4:i * 4 + 4] = bytes(p)
    return out


def _sample(tex, u, v):
    """tex = (w,h,px)；u,v ∈ [0,1)，v=0 在图像顶部。双线性，返回 (r,g,b,a)。"""
    w, h, px = tex
    fx = (u * w - 0.5) % w
    fy = (v * h - 0.5) % h
    x0, y0 = int(fx), int(fy)
    tx, ty = fx - x0, fy - y0
    x1, y1 = (x0 + 1) % w, (y0 + 1) % h
    p00, p10 = px[y0 * w + x0], px[y0 * w + x1]
    p01, p11 = px[y1 * w + x0], px[y1 * w + x1]
    out = []
    for k in range(4):
        top = p00[k] + (p10[k] - p00[k]) * tx
        bot = p01[k] + (p11[k] - p01[k]) * tx
        out.append(top + (bot - top) * ty)
    return out[0], out[1], out[2], out[3]


# ────────────────────────── 主流程 ──────────────────────────
def main():
    _, anim, bones, tracks, parts, groups, raw = pv.parse_txt(SRC_TXT)
    with open(SRC_TEX, 'rb') as f:
        tex = pu.png_decode(f.read())
    print('源贴图 %dx%d，四边形 %d 条' % (tex[0], tex[1], len(raw)))

    quads = [[(v[0], v[1], v[2], v[3], v[4]) for v in q] for _gid, q in raw]
    xs = [v[0] for q in quads for v in q]
    ys = [v[1] for q in quads for v in q]
    zs = [v[2] for q in quads for v in q]
    X0, X1 = min(xs), max(xs)
    Y0, Y1 = min(ys), max(ys)
    Z0, Z1 = min(zs), max(zs)
    print('原网格 AABB  x[%.5f %.5f]  y[%.5f %.5f]  z[%.5f %.5f]' % (X0, X1, Y0, Y1, Z0, Z1))
    assert abs((X1 - X0) - (Z1 - Z0)) < 1e-4, '底面不是圆（x/z 直径不等）'
    assert (Y1 - Y0) < (X1 - X0), '厚轴不是 +Y'

    # 源空间 → 模型单位（居中、缩放到直径 2R）
    s = (2.0 * R) / (X1 - X0)
    cx, cy, cz = (X0 + X1) / 2, (Y0 + Y1) / 2, (Z0 + Z1) / 2

    def to_model(x, y, z):
        return ((x - cx) * s, (y - cy) * s, (z - cz) * s)

    mq = [[(to_model(*v[:3]) + v[3:]) for v in q] for q in quads]
    half_t = (Y1 - Y0) / 2 * s
    print('模型空间：半径 R=%.2f（直径 %.1f 单位），半厚 %.2f' % (R, 2 * R, half_t))
    assert abs(half_t - T) < 0.35, '厚度比例偏离预期：%.3f vs %.3f' % (half_t, T)

    # ── 正脸贴图：从上往下看（−Y），屏幕 x=+X、屏幕 y=+Z、深度=+Y ──
    def proj_top(v):
        px, py, pz, u, vv = v
        col = (px + R) / (2 * R) * FACE_PX
        row = (pz + R) / (2 * R) * FACE_PX
        return (col, row, py, u, vv)

    face_px = raster(mq, tex, FACE_PX, FACE_PX, proj_top)
    pu.png_write_rgba(OUT_FACE, FACE_PX, FACE_PX, face_px)
    print('写出 %s (%dx%d)' % (OUT_FACE, FACE_PX, FACE_PX))

    # ── 饼边贴图：从 +X 往 −X 看，屏幕 x=−Z、屏幕 y=−Y、深度=+X ──
    rim_h = max(4, int(round(RIM_PX * (2 * T) / (2 * R))))

    def proj_side(v):
        px, py, pz, u, vv = v
        col = (R - pz) / (2 * R) * RIM_PX
        row = (T - py) / (2 * T) * rim_h
        return (col, row, px, u, vv)

    rim_px = raster(mq, tex, RIM_PX, rim_h, proj_side)
    pu.png_write_rgba(OUT_RIM, RIM_PX, rim_h, rim_px)
    print('写出 %s (%dx%d)' % (OUT_RIM, RIM_PX, rim_h))

    # ── 切片 ──
    def u_face(x):
        return (x + R) / (2 * R) * 16.0

    def v_face(z):
        return (z + R) / (2 * R) * 16.0

    def u_rim(z):
        return (R - z) / (2 * R) * 16.0

    # 轮廓半宽：直接量正脸贴图的 alpha（原网格是八棱柱，不是正圆——照它自己的轮廓走）
    def half_width(z_lo, z_hi):
        rows = [int(round((z + R) / (2 * R) * FACE_PX)) for z in (z_lo, z_hi)]
        best = 0.0
        for row in range(max(0, min(rows)), min(FACE_PX, max(rows) + 1)):
            for col in range(FACE_PX):
                a = face_px[(row * FACE_PX + col) * 4 + 3]
                if a > 8:
                    x = (col + 0.5) / FACE_PX * (2 * R) - R
                    best = max(best, abs(x))
        return best

    elements = []
    step = 2 * R / N_STRIPS
    for i in range(N_STRIPS):
        z0 = -R + i * step
        z1 = z0 + step
        w = half_width(z0, z1)
        if w < 0.02:
            continue
        faces = {
            # UV 演进（按实机反馈反推，别从几何重新推——推出来的和游戏里看到的会打架）：
            #   3.4.58 原始：只按 (x→u, z→v) 直贴   → 实机：左右镜像（用户：「玥字还是反着的」）
            #   3.4.59     ：u、v 两端同时对调（整体 180°）→ 实机：上下颠倒（用户：「依旧是倒着的，
            #                 甚至连玥字都已经不是玥字了，中间多了好几道横」）
            #   3.4.61     ：在 3.4.59 基础上只对调 v 两端（= 纯上下翻转）→ 上面正了。
            # 3.4.62 实测（离线渲染上下两面各自看）：
            #   up   从 +Y 俯视 → 「王月」= 正的玥 ✓
            #   down 从 −Y 仰视 → 「月王」= 镜像的玥 ✗（3.4.61 的 down 和 up 是同一套
            #   x↔u 关系，但两面从两侧看，同一套关系必然差一次镜像）
            # 所以 down 必须是 up 的 **u 镜像**：x=−w 这一侧改吃低 u。改完两面各自看都是「王月」。
            'up': {'texture': '#face', 'uv': [u_face(w), v_face(z0), u_face(-w), v_face(z1)]},
            'down': {'texture': '#face', 'uv': [u_face(-w), v_face(z1), u_face(w), v_face(z0)]},
            'east': {'texture': '#rim', 'uv': [u_rim(z1), 0.0, u_rim(z0), 16.0]},
            'west': {'texture': '#rim', 'uv': [16.0 - u_rim(z0), 0.0, 16.0 - u_rim(z1), 16.0]},
        }
        # 南北封口：每条都要有，否则这些切片拼出来的台阶体在 ±Z 方向是空的（正面看是洞）。
        # 相邻切片同平面重面由原版物品渲染的背面剔除解决（只会画朝向镜头的那一张）。
        faces['north'] = {'texture': '#rim', 'uv': [8.0, 0.0, 8.0, 16.0]}
        faces['south'] = {'texture': '#rim', 'uv': [8.0, 0.0, 8.0, 16.0]}
        # 原版 ItemRenderer 会先把模型平移到以 (8,8,8) 为中心，所以元素坐标必须围绕 8 而不是 0
        elements.append({
            'from': [round(C - w, 5), round(C - T, 5), round(C + z0, 5)],
            'to': [round(C + w, 5), round(C + T, 5), round(C + z1, 5)],
            'shade': True,
            'faces': {k: {'texture': v['texture'], 'uv': [round(a, 4) for a in v['uv']]}
                      for k, v in faces.items()},
        })
    print('切片 %d 条，面 %d 个' % (len(elements), sum(len(e['faces']) for e in elements)))

    # ── 模型 JSON（两份内容一致，与 black_hole / black_hole_in_hand 同构） ──
    model = {
        'credit': '玥饼手雷 —— 由 tools/gen_yuebing_item_model.py 从 模型动画/玥饼手雷.bbmodel 生成，请勿手改',
        'ambientocclusion': False,
        'gui_light': 'front',
        'textures': {
            'particle': 'western_cowboy:item/yuebing_face',
            'face': 'western_cowboy:item/yuebing_face',
            'rim': 'western_cowboy:item/yuebing_rim',
        },
        'elements': elements,
        'display': {
            # 直径 12 单位 × 0.5 ≈ 0.375 格，和事件视界（6.8 × 0.72 ≈ 0.31 格）同一量级、略大一点好认
            'thirdperson_righthand': {'rotation': [58, 0, 0], 'translation': [0, 3, 0.5], 'scale': [0.5, 0.5, 0.5]},
            'thirdperson_lefthand': {'rotation': [58, 0, 0], 'translation': [0, 3, 0.5], 'scale': [0.5, 0.5, 0.5]},
            'firstperson_righthand': {'rotation': [68, 0, 0], 'translation': [1.13, 3.2, 1.13], 'scale': [0.5, 0.5, 0.5]},
            'firstperson_lefthand': {'rotation': [68, 0, 0], 'translation': [1.13, 3.2, 1.13], 'scale': [0.5, 0.5, 0.5]},
            'gui': {'rotation': [58, 0, 0], 'translation': [0, 0, 0], 'scale': [0.9, 0.9, 0.9]},
            'ground': {'rotation': [58, 0, 0], 'translation': [0, 2, 0], 'scale': [0.42, 0.42, 0.42]},
            'fixed': {'rotation': [58, 0, 0], 'translation': [0, 0, 0], 'scale': [0.75, 0.75, 0.75]},
            'head': {'rotation': [0, 180, 0], 'translation': [0, 13, 7], 'scale': [0.7, 0.7, 0.7]},
        },
    }
    for path in (MODEL_IN_HAND, MODEL_DEFAULT):
        with open(path, 'w', encoding='utf-8') as f:
            json.dump(model, f, ensure_ascii=False, indent=2)
            f.write('\n')
        print('写出 %s (%d B)' % (path, os.path.getsize(path)))

    # ── 预览：左=作者原网格，右=生成的 elements 模型，同一机位并排比对 ──
    os.makedirs(PREVIEW_DIR, exist_ok=True)
    gen = element_quads(model)
    src_quads = [('src', [(v[0] + C, v[1] + C, v[2] + C, v[3], v[4]) for v in q]) for q in mq]
    for name, (az, el) in (('top', (0.0, 90.0)), ('front', (0.0, 0.0)),
                           ('threequarter', (35.0, 30.0)), ('side', (90.0, 0.0))):
        a = render_ortho(src_quads, {'src': (tex[0], tex[1], tex[2])}, az, el, 220)
        b = render_ortho(gen, {'face': pu.png_decode(open(OUT_FACE, 'rb').read()),
                               'rim': pu.png_decode(open(OUT_RIM, 'rb').read())}, az, el, 220)
        sheet(name, a, b, 220)
    print('预览写到 %s' % PREVIEW_DIR)


def element_quads(model):
    """elements → [(4 个 (x,y,z,u,v)，用的贴图键)]，坐标仍是模型单位（0..16）。"""
    out = []
    for el in model['elements']:
        f, t = el['from'], el['to']
        shape = [f[0], f[1], f[2], t[0], t[1], t[2]]
        for face, spec in el['faces'].items():
            uv = spec.get('uv') or [0, 0, 16, 16]
            quad = []
            for idx, (corner, (du, dv)) in enumerate(zip(FACE_CORNERS[face], UV_ORDER)):
                # corner 的每一项是「轴 0/1/2 → 取 from 还是 to」的标记，不是直接下标
                x = shape[0 + (3 if corner[0] else 0)]
                y = shape[1 + (3 if corner[1] else 0)]
                z = shape[2 + (3 if corner[2] else 0)]
                u = (uv[0] if du == 0 else uv[2]) / 16.0
                v = (uv[1] if dv == 0 else uv[3]) / 16.0
                quad.append((x, y, z, u, v))
            out.append((spec['texture'].lstrip('#'), quad))
    return out


def _basis(az_deg, el_deg):
    az, el = math.radians(az_deg), math.radians(el_deg)
    d = (math.sin(az) * math.cos(el), -math.sin(el), math.cos(az) * math.cos(el))
    up = (0.0, 1.0, 0.0)
    if abs(d[1]) > 0.99:            # 俯视/仰视：换一个 up，避免叉积退化
        up = (0.0, 0.0, -1.0)
    r = (d[1] * up[2] - d[2] * up[1], d[2] * up[0] - d[0] * up[2], d[0] * up[1] - d[1] * up[0])
    n = math.sqrt(sum(c * c for c in r)) or 1.0
    r = tuple(c / n for c in r)
    u = (r[1] * d[2] - r[2] * d[1], r[2] * d[0] - r[0] * d[2], r[0] * d[1] - r[1] * d[0])
    return d, r, u


def render_ortho(quads, texes, az, el, px, span=9.0):
    """正交渲染（相机看向 az/el 方向），返回 px×px RGBA。quads = [(贴图键, 4×(x,y,z,u,v))]。"""
    d, rx, uy = _basis(az, el)
    size = px
    depth = [-1e30] * (size * size)
    img = [(0, 0, 0, 0)] * (size * size)
    # span = 视野半宽（模型单位），模型直径 12；传 6.0 即与 yuebing_face.png 1:1
    for key, q in quads:
        tex = texes[key]
        pts = []
        for (x, y, z, u, v) in q:
            sz = (x - 8.0) * d[0] + (y - 8.0) * d[1] + (z - 8.0) * d[2]
            cx = (x - 8.0) * rx[0] + (y - 8.0) * rx[1] + (z - 8.0) * rx[2]
            cy = (x - 8.0) * uy[0] + (y - 8.0) * uy[1] + (z - 8.0) * uy[2]
            sx = size / 2 + cx / span * (size / 2)
            sy = size / 2 - cy / span * (size / 2)
            pts.append((sx, sy, -sz, u, v))
        # 背面剔除：用世界空间法线判断朝向（与 GPU 的 CULL 一致）
        p0, p1, p2 = [v[:3] for v in q[:3]]
        e1 = [p1[i] - p0[i] for i in range(3)]
        e2 = [p2[i] - p0[i] for i in range(3)]
        nrm = (e1[1] * e2[2] - e1[2] * e2[1], e1[2] * e2[0] - e1[0] * e2[2], e1[0] * e2[1] - e1[1] * e2[0])
        if nrm[0] * d[0] + nrm[1] * d[1] + nrm[2] * d[2] > 0:
            continue                    # 法线朝外(+视线方向) = 背面，剔掉
        for tri in ((0, 1, 2), (0, 2, 3)):
            a, b, c = pts[tri[0]], pts[tri[1]], pts[tri[2]]
            area = (b[0] - a[0]) * (c[1] - a[1]) - (c[0] - a[0]) * (b[1] - a[1])
            if abs(area) < 1e-9:
                continue
            inv = 1.0 / area
            for py in range(max(0, int(min(a[1], b[1], c[1]))), min(size - 1, int(max(a[1], b[1], c[1])) + 1)):
                for pxx in range(max(0, int(min(a[0], b[0], c[0]))), min(size - 1, int(max(a[0], b[0], c[0])) + 1)):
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
                    r, gg, bb, al = _sample(tex, uu, vv)
                    if al < 5:
                        continue
                    depth[i] = dd
                    img[i] = (int(r), int(gg), int(bb), 255)
    out = bytearray(size * size * 4)
    for i, p in enumerate(img):
        out[i * 4:i * 4 + 4] = bytes(p)
    return out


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
