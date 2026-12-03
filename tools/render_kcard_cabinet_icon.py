#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""K卡展示柜物品图标渲染（M5.5，照 render 先例的纯 stdlib 软件光栅化）。

从与烘焙同一份数据（bake_kcard_cabinet.bake() 的 GLB 四边形 + 注入卡片）出发，
正交正面投影（+z 看向 -z，即玻璃门侧）+ 画家算法（按面心 z 升序 = 远先近后）+
4× 超采样降采样，渲染 64×64 RGBA 图标：
  - 柜体/玻璃共用白贴图 → 直接用组顶点色平涂（按面法线做简单朗伯照明）；
  - 卡面组引用真实 K 卡贴图（front/*-legendary-pearl.png、back/rainbow.png）→ 逐像素采样；
  - 玻璃（translucent，α=0.35）按源覆盖混合，压在卡片上层 → 与游戏内观感一致。

输出：src/main/resources/assets/western_cowboy/textures/item/kcard_display_cabinet.png

用法：python tools/render_kcard_cabinet_icon.py
"""
import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

from bake_kcard_cabinet import bake, SCALE, WHITE_RL          # noqa: E402
from png_util import png_decode, png_write_rgba, sample       # noqa: E402

ROOT = os.path.dirname(HERE)
RES_ROOT = os.path.join(ROOT, 'src', 'main', 'resources', 'assets', 'western_cowboy')
ICON_PATH = os.path.join(RES_ROOT, 'textures', 'item', 'kcard_display_cabinet.png')

SIZE = 64
SS = 4                    # 超采样倍率
MARGIN = 3                # 模型上下留白（最终像素）
LIGHT = (-0.25, 0.55, 0.80)   # 图标专用光照方向（摄像机系）

_tex_cache = {}


def load_tex(rl):
    """ResourceLocation 字符串 → png_util 纹理（v=0 在图像顶部，与 MC 约定一致）。"""
    if rl in _tex_cache:
        return _tex_cache[rl]
    rel = rl.split(':', 1)[1]
    with open(os.path.join(RES_ROOT, *rel.split('/')), 'rb') as f:
        tex = png_decode(f.read())
    _tex_cache[rl] = tex
    return tex


def main():
    groups, bb, _ = bake()
    # 世界坐标 → 屏幕（正交，4× 超采样像素域）
    h = (bb[4] - bb[1]) * SCALE
    s = (SIZE - 2 * MARGIN) * SS / h
    cx = (bb[0] + bb[3]) / 2.0 * SCALE

    def proj(x, y, z):
        return (SIZE * SS / 2.0 + (x * SCALE - cx) * s,
                (SIZE - MARGIN) * SS - y * SCALE * s,
                z * SCALE)

    def shade(n):
        ln = math.sqrt(n[0] ** 2 + n[1] ** 2 + n[2] ** 2)
        if ln < 1e-9:
            return 0.9
        d = (n[0] * LIGHT[0] + n[1] * LIGHT[1] + n[2] * LIGHT[2]) / ln
        return 0.50 + 0.50 * max(0.0, d)

    # 收集所有面：投影顶点 + 颜色 + uv + 纹理 + alpha + 排序深度
    faces = []
    for mode, r, g, b, a, tex_rl, quads in groups:
        tex = None if tex_rl == WHITE_RL else load_tex(tex_rl)
        for q in quads:
            vs = [proj(p[0], p[1], p[2]) for p in q]
            e1 = (q[1][0] - q[0][0], q[1][1] - q[0][1], q[1][2] - q[0][2])
            e2 = (q[2][0] - q[0][0], q[2][1] - q[0][1], q[2][2] - q[0][2])
            n = (e1[1] * e2[2] - e1[2] * e2[1], e1[2] * e2[0] - e1[0] * e2[2],
                 e1[0] * e2[1] - e1[1] * e2[0])
            sh = 1.0 if mode == 'fullbright' else shade(n)
            depth = sum(p[2] for p in q) / 4.0
            faces.append((depth, vs, [(p[3], p[4]) for p in q], (r, g, b, a, sh, tex)))
    faces.sort(key=lambda f: f[0])          # 远（z 小）先画

    W = SIZE * SS
    buf = [0.0] * (W * W * 4)               # 预乘 RGBA 累积
    for depth, vs, uvs, (r, g, b, a, sh, tex) in faces:
        src = (min(255.0, r * sh), min(255.0, g * sh), min(255.0, b * sh))
        alpha = a / 255.0
        for tri in ((0, 1, 2), (0, 2, 3)):
            (x0, y0, _), (x1, y1, _), (x2, y2, _) = (vs[i] for i in tri)
            area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
            if abs(area) < 1e-9:
                continue
            lo_x = max(0, int(math.floor(min(x0, x1, x2))))
            hi_x = min(W - 1, int(math.ceil(max(x0, x1, x2))))
            lo_y = max(0, int(math.floor(min(y0, y1, y2))))
            hi_y = min(W - 1, int(math.ceil(max(y0, y1, y2))))
            inv = 1.0 / area
            for py in range(lo_y, hi_y + 1):
                fy = py + 0.5
                for px in range(lo_x, hi_x + 1):
                    fx = px + 0.5
                    w0 = ((x1 - fx) * (y2 - fy) - (x2 - fx) * (y1 - fy)) * inv
                    w1 = ((x2 - fx) * (y0 - fy) - (x0 - fx) * (y2 - fy)) * inv
                    w2 = 1.0 - w0 - w1
                    if w0 < 0 or w1 < 0 or w2 < 0:
                        continue
                    sr, sg, sb = src
                    sa = alpha
                    if tex is not None:
                        u = uvs[tri[0]][0] * w0 + uvs[tri[1]][0] * w1 + uvs[tri[2]][0] * w2
                        v = uvs[tri[0]][1] * w0 + uvs[tri[1]][1] * w1 + uvs[tri[2]][1] * w2
                        tr, tg, tb, ta = sample(tex, u % 1.0, v % 1.0)
                        sr, sg, sb = sr * tr / 255.0, sg * tg / 255.0, sb * tb / 255.0
                        sa *= ta / 255.0
                    if sa <= 0.002:
                        continue
                    i = (py * W + px) * 4
                    ia = 1.0 - sa
                    buf[i] = sr * sa + buf[i] * ia
                    buf[i + 1] = sg * sa + buf[i + 1] * ia
                    buf[i + 2] = sb * sa + buf[i + 2] * ia
                    buf[i + 3] = sa + buf[i + 3] * ia

    # 4× 降采样（预乘域平均 → 反预乘）
    out = bytearray(SIZE * SIZE * 4)
    n2 = SS * SS
    for y in range(SIZE):
        for x in range(SIZE):
            r = g = b = a = 0.0
            for dy in range(SS):
                row = (y * SS + dy) * W
                for dx in range(SS):
                    i = (row + x * SS + dx) * 4
                    r += buf[i]
                    g += buf[i + 1]
                    b += buf[i + 2]
                    a += buf[i + 3]
            r, g, b, a = r / n2, g / n2, b / n2, a / n2
            o = (y * SIZE + x) * 4
            if a > 0.004:
                out[o] = min(255, int(round(r / a)))
                out[o + 1] = min(255, int(round(g / a)))
                out[o + 2] = min(255, int(round(b / a)))
                out[o + 3] = min(255, int(round(a * 255)))
    os.makedirs(os.path.dirname(ICON_PATH), exist_ok=True)
    png_write_rgba(ICON_PATH, SIZE, SIZE, bytes(out))

    # 自检：透明底 + 有不透明内容 + 卡片色出现在图标里
    op = sum(1 for i in range(3, len(out), 4) if out[i] > 200)
    assert out[3] == 0, '左上角应为透明'
    assert op > 500, '图标内容过少：不透明像素 %d' % op
    # 卡片贴图色应出现在图标中（珠光卡本身低饱和：用通道展度 >20 统计 ~6×9px×4 的卡面区）
    colored = sum(1 for i in range(0, len(out), 4)
                  if out[i + 3] > 200 and max(out[i], out[i + 1], out[i + 2]) - min(out[i], out[i + 1], out[i + 2]) > 20)
    assert colored > 100, '卡片彩色像素过少：%d' % colored
    print('已写入 %s（%d 个不透明像素，其中彩色卡片像素 %d）' % (ICON_PATH, op, colored))


if __name__ == '__main__':
    main()
