#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""离线预览模型NPC烘焙结果（开发工具，不进 jar）。

解析 npc_model.txt，按 Java 运行时「同一求值规则」摆姿势（第二实现，数据级对照）：
  local(bone) = T(pos×POS_UNIT) · T(pivot) · R(deg, Blockbench euler_order 'ZYX'=Rz·Ry·Rx) · S · T(−pivot)；
  world = parent·local
  通道求值 = Blockbench-exact（共享实现 tools/bb_anim.py：任一侧 catmullrom→样条、loop 邻位替代、
  eps 吸附、非环绕端点保持）；pos 单位=px。
再用软件光栅化渲染 PNG（View/clip/raster 照 preview_website_scene.py），供人眼比对：
  - 正面视线必须看到「脸」（north 面 UV 表正确性）；脚底应站进高亮方块格（锚点/落地）
  - 四帧看站立→坐下→玩手机→收起的循环动作与贴图（手机贴图在 IPHONE6 组）
用法：python tools/preview_npc_model.py [输出路径] [--frames t0,t1,t2,t3] [--icon [路径]]
"""
import os
import struct
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from png_util import png_decode, png_write, png_write_rgba, sample  # noqa: E402
import bb_anim as ba  # noqa: E402  共享 Blockbench-exact 求值器（bake/verify/Java 同规范）

ASSETS = os.path.normpath(os.path.join(HERE, '..', 'src', 'main', 'resources', 'assets', 'western_cowboy'))
TXT = os.path.join(ASSETS, 'npc_model.txt')
VIEW = 400            # 单视图边长
GRID = 3
BPP = 3               # 每像素字节数（--icon 时 4，透明底）
ICON = False
POS_UNIT = 1.0 / 16.0     # px → 格（Java 侧同常量；实机校准点）


# ────────────────────────── 向量/矩阵 ──────────────────────────
def mat_identity():
    return [1.0 if i % 5 == 0 else 0.0 for i in range(16)]


def mat_mul(a, b):
    out = [0.0] * 16
    for c in range(4):
        for r in range(4):
            out[c * 4 + r] = (a[r] * b[c * 4] + a[4 + r] * b[c * 4 + 1]
                              + a[8 + r] * b[c * 4 + 2] + a[12 + r] * b[c * 4 + 3])
    return out


def mat_t(x, y, z):
    m = mat_identity()
    m[12], m[13], m[14] = x, y, z
    return m


def mat_s(x, y, z):
    m = mat_identity()
    m[0], m[5], m[10] = x, y, z
    return m


def mat_r(axis, deg):
    import math
    c, s = math.cos(math.radians(deg)), math.sin(math.radians(deg))
    m = mat_identity()
    if axis == 0:
        m[5], m[6], m[9], m[10] = c, s, -s, c
    elif axis == 1:
        m[0], m[2], m[8], m[10] = c, -s, s, c
    else:
        m[0], m[1], m[4], m[5] = c, s, -s, c
    return m


def xf(m, v):
    x, y, z = v
    return (m[0] * x + m[4] * y + m[8] * z + m[12],
            m[1] * x + m[5] * y + m[9] * z + m[13],
            m[2] * x + m[6] * y + m[10] * z + m[14])


# ────────────────────────── 解析烘焙 txt ──────────────────────────
def parse_txt(path=TXT):
    bones, tracks, parts, groups = {}, {}, {}, {}
    quads = []
    bounds = anim = None
    with open(path, encoding='utf-8') as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            if line.startswith('# bounds'):
                bounds = tuple(float(x) for x in line.split()[2:8])
            elif line.startswith('# anim'):
                t = line.split()
                anim = (float(t[2]), t[3])
            elif line.startswith('# bone'):
                t = line.split()
                bones[int(t[2])] = {'parent': int(t[3]), 'pivot': (float(t[4]), float(t[5]), float(t[6])),
                                    'rot': (0.0, 0.0, 0.0)}
            elif line.startswith('# srot'):
                # 3.4.17：组静态旋转（Blockbench 组 rotation；动画角逐轴相加）
                t = line.split()
                bones[int(t[2])]['rot'] = (float(t[3]), float(t[4]), float(t[5]))
            elif line.startswith('# track'):
                t = line.split()
                bid, chan, n = int(t[2]), t[3], int(t[4])
                vals = t[5:]
                keys = []
                for i in range(n):
                    a = vals[i * 5:i * 5 + 5]
                    keys.append((float(a[0]), (float(a[1]), float(a[2]), float(a[3])), a[4]))
                assert len(vals) == n * 5, 'track 字段数不符'
                tracks[(bid, chan)] = keys
            elif line.startswith('# group'):
                t = line.split()
                groups[int(t[2])] = {'mode': t[3], 'tex': t[8]}
            elif line.startswith('# part'):
                t = line.split()
                parts[int(t[2])] = int(t[3])
            elif line.startswith('#'):
                continue    # 说明性注释行（头两行/units 等）
            else:
                t = line.split()
                assert len(t) == 21, '四边形行字段数 %d' % len(t)
                gid = int(t[0])
                q = []
                for i in range(4):
                    a = t[1 + i * 5:6 + i * 5]
                    q.append((float(a[0]), float(a[1]), float(a[2]), float(a[3]), float(a[4])))
                quads.append((gid, q))
    assert bounds and anim and bones and quads
    assert len(bones) >= 1 and len(groups) >= 1, '结构数意外：骨头 %d 组 %d' % (len(bones), len(groups))
    for gid in groups:
        assert gid in parts, '组 %d 无 # part' % gid
    for bid, b in bones.items():
        assert b['parent'] < bid, '骨骼 id 非父先序'
    return bounds, anim, bones, tracks, parts, groups, quads


# ────────────────────────── 动画求值（bb_anim 共享实现，与 Java 同规则） ──────────────────────────
def bone_mats(bones, ttracks, t, aba='none'):
    # aba='no-eps'：关闭“键时刻吸附”。A/B 校验用——txt 里 60Hz/自适应重采样
    # 生成的合成键会让吸附区变密，而 bbmodel 原文只在原生键处吸附。
    out = {}
    for bid in sorted(bones):
        b = bones[bid]
        pos = ttracks[(bid, 'pos')].sample(t, aba) if (bid, 'pos') in ttracks else (0.0, 0.0, 0.0)
        rot = ttracks[(bid, 'rot')].sample(t, aba) if (bid, 'rot') in ttracks else (0.0, 0.0, 0.0)
        scl = ttracks[(bid, 'scale')].sample(t, aba) if (bid, 'scale') in ttracks else (1.0, 1.0, 1.0)
        sr = b.get('rot', (0.0, 0.0, 0.0))
        rot = (rot[0] + sr[0], rot[1] + sr[1], rot[2] + sr[2])
        px, py, pz = b['pivot']
        m = mat_t(pos[0] * POS_UNIT, pos[1] * POS_UNIT, pos[2] * POS_UNIT)
        m = mat_mul(m, mat_t(px, py, pz))
        m = mat_mul(m, mat_mul(mat_mul(mat_r(2, rot[2]), mat_r(1, rot[1])), mat_r(0, rot[0])))
        m = mat_mul(m, mat_s(*scl))
        m = mat_mul(m, mat_t(-px, -py, -pz))
        out[bid] = mat_mul(out[b['parent']], m) if b['parent'] >= 0 else m
    return out


# ────────────────────────── 光栅化（照 preview_website_scene.py） ──────────────────────────
def sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def cross(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def norm(a):
    d = (a[0] ** 2 + a[1] ** 2 + a[2] ** 2) ** 0.5 or 1.0
    return (a[0] / d, a[1] / d, a[2] / d)


def dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


class View:
    def __init__(self, eye, target, vw, vh, fov=70.0):
        import math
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
    out = []
    n = len(poly)
    for i in range(n):
        a, b = poly[i], poly[(i + 1) % n]
        ain, binn = a[2] >= near, b[2] >= near
        if ain:
            out.append(a)
        if ain != binn:
            t = (near - a[2]) / (b[2] - a[2])
            out.append(tuple(a[k] + (b[k] - a[k]) * t for k in range(len(a))))
    return out


def shade(n):
    k = max(range(3), key=lambda i: abs(n[i]))
    s = n[k]
    if k == 1:
        return 1.0 if s > 0 else 0.5
    if k == 0:
        return 0.6
    return 0.8


def fill_bg(buf, ox, oy, vw, vh, W):
    if ICON:
        for y in range(vh):
            for x in range(vw):
                i = ((oy + y) * W + ox + x) * BPP
                buf[i:i + 4] = b'\x00\x00\x00\x00'
        return
    bg_top, bg_bot = (150, 190, 235), (100, 130, 160)
    for y in range(vh):
        col = bg_top if y < vh // 2 else bg_bot
        for x in range(vw):
            i = ((oy + y) * W + ox + x) * BPP
            buf[i], buf[i + 1], buf[i + 2] = col


def draw_quad(view, pts, uvs, tex_i, texes, buf, depth, ox, oy, W):
    cam = [view.cam(p) for p in pts]
    for tri in ((0, 1, 2), (0, 2, 3)):
        poly = [(*cam[i], uvs[i][0], uvs[i][1]) for i in tri]
        clipped = clip_near(poly)
        for k in range(1, len(clipped) - 1):
            raster(view, [clipped[0], clipped[k], clipped[k + 1]], tex_i, texes, buf, depth, ox, oy, W)


def raster(view, tri, tex_i, texes, buf, depth, ox, oy, W):
    scr = [view.project(t) for t in tri]
    minx = max(0, int(min(s[0] for s in scr)))
    maxx = min(view.vw - 1, int(max(s[0] for s in scr)) + 1)
    miny = max(0, int(min(s[1] for s in scr)))
    maxy = min(view.vh - 1, int(max(s[1] for s in scr)) + 1)
    if minx > maxx or miny > maxy:
        return
    (x0, y0, _z0), (x1, y1, _z1), (x2, y2, _z2) = scr
    area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
    if abs(area) < 1e-9:
        return
    inv = 1.0 / area
    iz = [1.0 / t[2] for t in tri]
    e1 = sub(tri[1][:3], tri[0][:3])
    e2 = sub(tri[2][:3], tri[0][:3])
    br = shade(norm(cross(e1, e2)))
    tw, th, tpx = texes[tex_i]
    for py in range(miny, maxy + 1):
        for px in range(minx, maxx + 1):
            cx, cy = px + 0.5, py + 0.5
            w0 = ((x1 - cx) * (y2 - cy) - (x2 - cx) * (y1 - cy)) * inv
            w1 = ((x2 - cx) * (y0 - cy) - (x0 - cx) * (y2 - cy)) * inv
            w2 = 1.0 - w0 - w1
            if w0 < 0 or w1 < 0 or w2 < 0:
                continue
            zc = 1.0 / (w0 * iz[0] + w1 * iz[1] + w2 * iz[2])
            di = (oy + py) * W + ox + px
            if zc >= depth[di]:
                continue
            u = (w0 * tri[0][3] * iz[0] + w1 * tri[1][3] * iz[1] + w2 * tri[2][3] * iz[2]) * zc
            v = (w0 * tri[0][4] * iz[0] + w1 * tri[1][4] * iz[1] + w2 * tri[2][4] * iz[2]) * zc
            sr, sg, sb, sa = sample((tw, th, tpx), u, v)
            if sa < 26:      # alpha cutoff ≈ MC entityCutout 0.1
                continue
            depth[di] = zc
            i = di * BPP
            buf[i] = int(sr * br)
            buf[i + 1] = int(sg * br)
            buf[i + 2] = int(sb * br)
            if BPP == 4:
                buf[i + 3] = 255


def render_frame(view, pose_quads, texes, buf, depth, ox, oy, W):
    fill_bg(buf, ox, oy, view.vw, view.vh, W)
    if not ICON:
        for gx in range(-GRID, GRID):
            for gz in range(-GRID, GRID):
                x0, z0 = gx - 0.5, gz - 0.5
                is_block = (gx == 0) and (gz == 0)
                base = (235, 220, 170) if is_block else ((205, 205, 205) if (gx + gz) % 2 else (175, 175, 175))
                quad = [(x0, 0.0, z0), (x0, 0.0, z0 + 1), (x0 + 1, 0.0, z0 + 1), (x0 + 1, 0.0, z0)]
                # 地面纯色：借 depth+buf 直接写（无贴图）——用 1×1 白贴图 + 顶点无 uv（此处简单画四边形）
                draw_ground(view, quad, base, buf, depth, ox, oy, W)
    for tex_id, vs in pose_quads:
        pts = [(v[0], v[1], v[2]) for v in vs]
        uvs = [(v[3], v[4]) for v in vs]
        draw_quad(view, pts, uvs, tex_id, texes, buf, depth, ox, oy, W)


def draw_ground(view, quad, color, buf, depth, ox, oy, W):
    """地面格：投到屏幕后用深度插值直接填色（不采样贴图）。"""
    cam = [view.cam(p) for p in quad]
    clipped = clip_near([(c[0], c[1], c[2], 0.0, 0.0) for c in cam])
    if len(clipped) < 3:
        return
    scr = [view.project(c) for c in clipped]
    minx = max(0, int(min(s[0] for s in scr)))
    maxx = min(view.vw - 1, int(max(s[0] for s in scr)) + 1)
    miny = max(0, int(min(s[1] for s in scr)))
    maxy = min(view.vh - 1, int(max(s[1] for s in scr)) + 1)
    for py in range(miny, maxy + 1):
        for px in range(minx, maxx + 1):
            cx, cy = px + 0.5, py + 0.5
            inside = False
            for k in range(1, len(scr) - 1):
                a, b, c = scr[0], scr[k], scr[k + 1]
                area = (b[0] - a[0]) * (c[1] - a[1]) - (c[0] - a[0]) * (b[1] - a[1])
                if abs(area) < 1e-9:
                    continue
                inv = 1.0 / area
                w0 = ((b[0] - cx) * (c[1] - cy) - (c[0] - cx) * (b[1] - cy)) * inv
                w1 = ((c[0] - cx) * (a[1] - cy) - (a[0] - cx) * (c[1] - cy)) * inv
                w2 = 1.0 - w0 - w1
                if w0 < 0 or w1 < 0 or w2 < 0:
                    continue
                inside = True
                break
            if not inside:
                continue
            zc = sum(scr[k][2] for k in (0, 1, 2)) / 3.0   # 近似深度（地面视角下足够）
            di = (oy + py) * W + ox + px
            if zc >= depth[di]:
                continue
            depth[di] = zc
            i = di * BPP
            buf[i], buf[i + 1], buf[i + 2] = color


def load_texes(groups):
    cache = {}
    texes = {}
    for gid, g in groups.items():
        rl = g['tex']
        if rl not in cache:
            p = os.path.join(ASSETS, *rl.split(':')[1].split('/'))
            with open(p, 'rb') as f:
                cache[rl] = png_decode(f.read())
        texes[gid] = cache[rl]
    return texes


def main():
    out = 'tools/npc_model_preview.png'
    frames = (0.0, 0.25, 0.5, 0.75)
    icon_path = None
    icon_t = 12.0
    icon_cam = (1.05, 1.05, -0.95, 0.0, 0.70, 0.10)
    txt_path = TXT
    girl = False
    frames_given = False
    args = sys.argv[1:]
    while args:
        a = args.pop(0)
        if a == '--icon':
            icon_path = args.pop(0) if args and not args[0].startswith('--') else os.path.join(
                ASSETS, 'textures', 'item', 'npc_model.png')
        elif a == '--frames':
            frames = tuple(float(x) for x in args.pop(0).split(','))
            frames_given = True
        elif a == '--txt':
            txt_path = args.pop(0)
        elif a == '--icon-t':
            icon_t = float(args.pop(0))
        elif a == '--icon-cam':
            c = tuple(float(x) for x in args.pop(0).split(','))
            assert len(c) == 6, '--icon-cam 需要 6 个数：ex,ey,ez,tx,ty,tz'
            icon_cam = c
        elif a == '--girl':
            girl = True
        else:
            out = a
    if girl:
        # 监守者娘出场：贴地 → 地底升起 → 站定（extra2 前 3.33s 全模型 scale=0）
        txt_path = os.path.join(ASSETS, 'npc_emerge_girl.txt')
        if not frames_given:
            frames = (0.0, 3.20, 3.35, 3.80, 4.60, 6.70)
    global ICON, BPP
    ICON = icon_path is not None
    BPP = 4 if ICON else 3

    bounds, (length, loop), bones, tracks, parts, groups, quads = parse_txt(txt_path)
    # Blockbench-exact 求值器（共享实现；loop 邻位替代门=loop=="loop"，与源文件一致）
    ttracks = {k: ba.Track(v, loop_neighbor=(loop == 'loop'), bid=k[0], chan=k[1])
               for k, v in tracks.items()}
    texes = load_texes(groups)
    print('解析：%d 面 / %d 组 / 动画 %.5fs %s / bounds x[%.3f,%.3f] y[%.3f,%.3f] z[%.3f,%.3f]'
          % (len(quads), len(groups), length, loop, bounds[0], bounds[3], bounds[1], bounds[4], bounds[2], bounds[5]))

    def pose_at(t):
        mats = bone_mats(bones, ttracks, t)
        out_q = []
        for gid, q in quads:
            m = mats[parts[gid]]
            out_q.append((gid, [(*xf(m, (v[0], v[1], v[2])), v[3], v[4]) for v in q]))
        return out_q

    if ICON:
        # 物品图标：默认 t=12s 玩手机主姿态（站立→坐地玩手机中段）、右前 3/4、透明底
        # 机位按 t=12s 实测 AABB（center≈(0.02,0.69,0.12) size≈1.15×1.45×1.06）收紧到 ~1.5 格，
        # 使人物填满图标框（原 3.1 格只占约四成）
        # 其它模型（如手雷皮肤）用 --icon-t / --icon-cam 指定姿态与机位。
        v = View(icon_cam[0:3], icon_cam[3:6], 128, 128)
        buf = bytearray(128 * 128 * BPP)
        depth = [1e9] * (128 * 128)
        render_frame(v, pose_at(icon_t), texes, buf, depth, 0, 0, 128)
        png_write_rgba(icon_path, 128, 128, bytes(buf))
        print('已写出图标 %s（t=%.3fs 128×128 RGBA）' % (icon_path, icon_t))
        return

    if girl:
        import math
        # 游戏内固定机位：模型正前 3 格、脚底 +0.5 格、仰角 10°（模型正面 −z，预览不转体）
        eye = (0.0, 0.5, -3.0)
        target = (0.0, 0.5 + 3.0 * math.tan(math.radians(10.0)), 0.0)
        times = list(frames)
        views = [View(eye, target, VIEW, VIEW),                              # 玩家实际看到的画面
                 View((2.4, 2.1, -4.8), (0.0, 1.55, 0.0), VIEW, VIEW)]       # 全身 3/4 校对
    else:
        times = [length * f for f in frames]
        views = [View((0.0, 1.35, -3.0), (0.0, 1.0, 0.0), VIEW, VIEW),      # 正面（模型面向 −z）
                 View((2.0, 1.75, -2.1), (0.0, 0.95, 0.0), VIEW, VIEW)]     # 右前四分之三（手机侧）
    W, H = VIEW * len(times), VIEW * len(views)
    buf = bytearray(W * H * BPP)
    depth = [1e9] * (W * H)
    for vi, view in enumerate(views):
        for ti, t in enumerate(times):
            render_frame(view, pose_at(t), texes, buf, depth, ti * VIEW, vi * VIEW, W)
            print('  渲染 行%d 列%d t=%.3fs' % (vi, ti, t))
    png_write(out, W, H, bytes(buf))
    if girl:
        print('已写出 %s（%dx%d：上=游戏固定机位〔正前3格/高0.5/仰角10°〕、下=全身3/4；列=t %s 秒）'
              % (out, W, H, ','.join('%.2f' % f for f in frames)))
    else:
        print('已写出 %s（%dx%d：上行正面、下行右前 3/4；列=t %s；灰格=方块格）'
              % (out, W, H, ','.join('%.1f%%' % (f * 100) for f in frames)))


if __name__ == '__main__':
    main()
