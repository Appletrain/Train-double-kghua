#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""离线预览烘焙结果（开发工具，不进 jar）：纯 Python 软件光栅化 website_scene.txt，输出 PNG。

用途：在动 Java 之前肉眼核对「人物 + 画架 + 椅子」是否组装正确、贴图/UV 是否对、
朝向与锚点（方块格）是否合理。四视图拼一张图：正面 / 背面 / 俯视 / 四分之三。

用法：python tools/preview_website_scene.py [输出路径] [--anchor x,z]
"""
import math
import os
import struct
import sys
import zlib

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from bake_website_model import bake, GLB_PATH  # noqa: E402
from png_util import png_decode, png_write, sample  # noqa: E402

ROOT = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                     '..', 'src', 'main', 'resources', 'assets', 'western_cowboy'))
VIEW = 420          # 单视图边长
GRID = 3            # 地面网格 ±3 格
SLOT_COLORS = {0: (220, 60, 60), 1: (60, 200, 60), 2: (60, 60, 220), 3: (220, 200, 40),
               4: (220, 60, 220), 5: (40, 220, 220), 6: (240, 240, 240)}
SLOTS_MODE = False  # --slots：每槽纯色（红0 绿1 蓝2 黄3 品红4 青5 白6）


# ────────────────────────── 向量/矩阵 ──────────────────────────
def sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def cross(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def norm(a):
    d = math.sqrt(a[0] ** 2 + a[1] ** 2 + a[2] ** 2) or 1.0
    return (a[0] / d, a[1] / d, a[2] / d)


def dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


class View:
    def __init__(self, eye, target, vw, vh, fov=70.0):
        self.eye, self.vw, self.vh = eye, vw, vh
        f = norm(sub(target, eye))
        r = norm(cross(f, (0.0, 1.0, 0.0)))
        u = cross(r, f)
        self.axes = (r, u, f)
        self.fpix = (vh / 2.0) / math.tan(math.radians(fov) / 2.0)

    def cam(self, p):
        r, u, f = self.axes
        d = sub(p, self.eye)
        return (dot(r, d), dot(u, d), dot(f, d))

    def project(self, c):
        z = max(c[2], 1e-4)
        return (self.vw / 2.0 + self.fpix * c[0] / z, self.vh / 2.0 - self.fpix * c[1] / z, c[2])


def clip_near(poly, near=0.05):
    """Sutherland-Hodgman：裁掉 z<near 的部分（相机空间，z=前）"""
    out = []
    n = len(poly)
    for i in range(n):
        a, b = poly[i], poly[(i + 1) % n]
        ain, bin_ = a[2] >= near, b[2] >= near
        if ain:
            out.append(a)
        if ain != bin_:
            t = (near - a[2]) / (b[2] - a[2])
            out.append(tuple(a[k] + (b[k] - a[k]) * t for k in range(len(a))))
    return out


def shade(face_normal):
    n = max(range(3), key=lambda k: abs(face_normal[k]))
    s = face_normal[n]
    if n == 1:
        return 1.0 if s > 0 else 0.5
    if n == 0:
        return 0.6 if s > 0 else 0.6
    return 0.8 if s > 0 else 0.8


def render(view, quads, texes, buf, depth, ox, oy):
    bg_top, bg_bot = (150, 190, 235), (100, 130, 160)
    for y in range(VIEW):
        col = bg_top if y < VIEW // 2 else bg_bot
        for x in range(VIEW):
            i = ((oy + y) * (VIEW * 2) + ox + x) * 3
            buf[i], buf[i + 1], buf[i + 2] = col
    # 地面网格（y=0）：格心在整数上，方块格 = [-0.5,0.5]²（原点=方块中心）高亮，便于核对锚点
    for gx in range(-GRID, GRID):
        for gz in range(-GRID, GRID):
            x0, z0 = gx - 0.5, gz - 0.5
            is_block = (gx == 0) and (gz == 0)
            base = (235, 220, 170) if is_block else ((205, 205, 205) if (gx + gz) % 2 else (175, 175, 175))
            quad = [(x0, 0.0, z0), (x0, 0.0, z0 + 1), (x0 + 1, 0.0, z0 + 1), (x0 + 1, 0.0, z0)]
            draw_quad(view, quad, [(0.0, 0.0)] * 4, base, None, buf, depth, ox, oy)
    for tex_i, vs in quads:
        pts = [(v[0], v[1], v[2]) for v in vs]
        uvs = [(v[3], v[4]) for v in vs]
        # 面法线（仅用于明暗）
        e1 = sub(pts[1], pts[0])
        e2 = sub(pts[2], pts[0])
        n = norm(cross(e1, e2))
        col = shade(n)
        draw_quad(view, pts, uvs, SLOT_COLORS[tex_i] if SLOTS_MODE else None,
                  (texes[tex_i], col), buf, depth, ox, oy)


def draw_quad(view, pts, uvs, flat, tex, buf, depth, ox, oy):
    cam = [view.cam(p) for p in pts]
    for tri in ((0, 1, 2), (0, 2, 3)):
        poly = [(*cam[i], uvs[i][0], uvs[i][1]) for i in tri]
        clipped = clip_near(poly)
        for k in range(1, len(clipped) - 1):
            raster(view, [clipped[0], clipped[k], clipped[k + 1]], flat, tex, buf, depth, ox, oy)


def raster(view, tri, flat, tex, buf, depth, ox, oy):
    scr = [view.project(t) for t in tri]
    minx = max(0, int(min(s[0] for s in scr)))
    maxx = min(VIEW - 1, int(max(s[0] for s in scr)) + 1)
    miny = max(0, int(min(s[1] for s in scr)))
    maxy = min(VIEW - 1, int(max(s[1] for s in scr)) + 1)
    if minx > maxx or miny > maxy:
        return
    (x0, y0, z0), (x1, y1, z1), (x2, y2, z2) = scr
    area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
    if abs(area) < 1e-9:
        return
    inv = 1.0 / area
    iz = [1.0 / t[2] for t in tri]
    for py in range(miny, maxy + 1):
        for px in range(minx, maxx + 1):
            cx, cy = px + 0.5, py + 0.5
            w0 = ((x1 - cx) * (y2 - cy) - (x2 - cx) * (y1 - cy)) * inv
            w1 = ((x2 - cx) * (y0 - cy) - (x0 - cx) * (y2 - cy)) * inv
            w2 = 1.0 - w0 - w1
            if w0 < 0 or w1 < 0 or w2 < 0:
                continue
            zc = 1.0 / (w0 * iz[0] + w1 * iz[1] + w2 * iz[2])
            di = (oy + py) * (VIEW * 2) + ox + px
            if zc >= depth[di]:
                continue
            depth[di] = zc
            if flat is not None:
                r, g, b = flat
            else:
                (tw, th, tpx), brightness = tex
                u = (w0 * tri[0][3] * iz[0] + w1 * tri[1][3] * iz[1] + w2 * tri[2][3] * iz[2]) * zc
                v = (w0 * tri[0][4] * iz[0] + w1 * tri[1][4] * iz[1] + w2 * tri[2][4] * iz[2]) * zc
                sr, sg, sb, sa = sample((tw, th, tpx), u, v)
                if sa < 26:      # alpha cutoff（≈ MC entityCutout 的 0.1）
                    continue
                r, g, b = int(sr * brightness), int(sg * brightness), int(sb * brightness)
            i = di * 3
            buf[i], buf[i + 1], buf[i + 2] = r, g, b


def main():
    out = sys.argv[1] if len(sys.argv) > 1 and not sys.argv[1].startswith('--') else 'tools/website_scene_preview.png'
    global SLOTS_MODE
    SLOTS_MODE = '--slots' in sys.argv     # 诊断：每个贴图槽用纯色，直观区分各部件
    quads, images, bb, _n_tex, _t = bake()

    # 临时目录解码 GLB 内嵌 PNG
    import tempfile
    texes = []
    with tempfile.TemporaryDirectory() as td:
        for i, png in enumerate(images):
            p = os.path.join(td, '%d.png' % i)
            with open(p, 'wb') as f:
                f.write(png)
            texes.append(png_decode(png))
    print('贴图：%s' % ', '.join('%d=%dx%d' % (i, t[0], t[1]) for i, t in enumerate(texes)))

    # 锚点：方块中心为原点（模型 y=0 落地）
    ax = (bb[0] + bb[3]) / 2.0
    az = (bb[2] + bb[5]) / 2.0
    for i, a in enumerate(sys.argv):
        if a == '--anchor':
            ax, az = (float(x) for x in sys.argv[i + 1].split(','))
    local = [(t, [(v[0] - ax, v[1], v[2] - az, v[3], v[4]) for v in vs]) for t, vs in quads]
    bx = [v[0] for _t, vs in local for v in vs]
    by = [v[1] for _t, vs in local for v in vs]
    bz = [v[2] for _t, vs in local for v in vs]
    print('锚点 (%.4f, 0, %.4f) → 局部 bbox x[%.2f, %.2f] y[%.2f, %.2f] z[%.2f, %.2f]'
          % (ax, az, min(bx), max(bx), min(by), max(by), min(bz), max(bz)))

    W = H = VIEW * 2
    buf = bytearray(W * H * 3)
    depth = [1e9] * (W * H)
    views = [
        View((0.0, 1.4, 2.6), (0.0, 1.1, 0.0), VIEW, VIEW),     # 正面（南侧看向北）
        View((0.0, 1.4, -2.6), (0.0, 1.1, 0.0), VIEW, VIEW),    # 背面
        View((0.0, 5.0, 0.001), (0.0, 0.0, 0.0), VIEW, VIEW),   # 俯视
        View((2.2, 2.0, 2.2), (0.0, 0.9, 0.0), VIEW, VIEW),     # 四分之三
    ]
    for vi, v in enumerate(views):
        render(v, local, texes, buf, depth, (vi % 2) * VIEW, (vi // 2) * VIEW)
    png_write(out, W, H, bytes(buf))
    print('已写出 %s（%dx%d：左上=正面 右上=背面 左下=俯视 右下=四分之三）' % (out, W, H))


if __name__ == '__main__':
    main()
