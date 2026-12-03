#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""玥饼手雷（YueBing423 主播周边手雷皮肤）→ mod 静态资源烘焙。

输入：../模型动画/玥饼手雷.bbmodel（format_version 5.0，17 组 / 138 元素 / 贴图 12）
输出（src/main/resources/assets/western_cowboy/）：
  yuebing_grenade_hold.txt          源动画「手持」      len 0        loop  1 份碎片（138 面）
  yuebing_grenade_charge_start.txt  源动画「蓄力开始」  len 0.33333  once  1 份碎片
  yuebing_grenade_charge_loop.txt   源动画「蓄力持续」  len 3        loop  1 份碎片
  yuebing_grenade_fly.txt           源动画「空中飞行」  len 3        loop  1 份碎片，归零
  yuebing_grenade_boom.txt          源动画「爆炸」      len 1.70833  once  8 份碎片（1104 面），归零
  yuebing_grenade_hand_{hold,charge_start,charge_loop}.txt
                                    第一视角纯物品版（3.4.57）：「手持/蓄力开始/蓄力持续」
                                    里月饼自己的 rot/scale 轨，2 根骨，几何居中于原点，
                                    外加一条静态朝向（# srot）让饼面正对第一视角相机
  textures/entity/yuebing_grenade.png   贴图 12 原字节（256×256，uv 空间 128）

规则：
  - 骨骼全量保留（17 骨，DFS 序、父先于子）——月饼挂在 Right Arm 下，靠骨骼链复现手臂带动。
  - 只保留月饼几何：手臂/头/身/腿的 cube 是作者的参考模型，一个都不写；`月饼2` 是爆炸用的
    参考副本（scale 恒 0），全阶段排除。
  - 9 份碎片几何完全一致且重合（md5 同、pivot 同为 (0,16,−25)）：手持/蓄力/飞行只写 1 份，
    爆炸写全 8 份（各自动画不同）。
  - 关键帧先按时间稳定排序（源文件里部分通道时间乱序），interp 原样保留。
  - 归零（fly/boom）：整体平移 c=(0,16,−25) px —— 所有 pivot 与顶点减 c。对整条骨骼链是
    刚体平移（旋转中心跟着走），不改变作者写的旋转/位移动画。
  - 第一视角手部（hand_*，3.4.57）：**只当物品**。两根骨（Hand + 月饼），只搬月饼自己的
    rot/scale 轨（pos 轨属于手臂空间，不要），几何按静止几何中心归零；再解一个最小旋转
    R_pres 把饼面法线转到「月饼中心 → 眼睛」，作为 Hand 骨的静态旋转写进 # srot。
    结果与 fly/boom 同构：没有任何玩家/手臂参与。
  - 写完后用 preview_npc_model.parse_txt 回读做格式往返校验（骨骼/轨道/四边形逐项比对）。

用法：python tools/bake_yuebing_grenade.py [--report]
"""
import base64
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)                      # cowboy_build_src
SRC = os.path.join(os.path.dirname(ROOT), '模型动画', '玥饼手雷.bbmodel')
OUT_ROOT = os.path.join(ROOT, 'src', 'main', 'resources', 'assets')
OUT = os.path.join(OUT_ROOT, 'western_cowboy')

sys.path.insert(0, HERE)
import bake_npc_model as bn   # noqa: E402  mesh_quads / euler_zyx / png_dims
import bb_anim as ba          # noqa: E402

UNIT = 1.0 / 16.0
TEX_ID = 12
TEX_RL = 'western_cowboy:textures/entity/yuebing_grenade.png'
TEX_FILE = 'yuebing_grenade.png'

FRAG_ONE = '月饼爆炸碎片'
FRAG_ALL = ['月饼爆炸碎片'] + ['月饼爆炸碎片%d' % i for i in range(2, 9)]
HELPER = '月饼2'          # 爆炸用参考副本，scale 恒 0 —— 永远不写

# (输出名, 源动画名, 几何份数, 归零偏移 px 或 None)
JOBS = [
    ('yuebing_grenade_hold',         '手持',     'one',   None),
    ('yuebing_grenade_charge_start', '蓄力开始', 'one',   None),
    ('yuebing_grenade_charge_loop',  '蓄力持续', 'one',   None),
    ('yuebing_grenade_fly',          '空中飞行', 'one',   (0.0, 16.0, -25.0)),
    ('yuebing_grenade_boom',         '爆炸',     'eight', (0.0, 16.0, -25.0)),
]

FACE_ORDER = bn.FACE_ORDER


# ────────────────────────── 读取 ──────────────────────────
def load(path=SRC):
    with open(path, encoding='utf-8') as f:
        d = json.load(f)
    fv = str(d.get('meta', {}).get('format_version', ''))
    assert fv.startswith('5.'), 'format_version 意外（<5.0 需轴迁移）：%s' % fv
    return d


def texture_info(d):
    """→ {tid: {'name','raw','dims','uv'}}（内嵌 base64 PNG）。"""
    texs = {}
    for t in d['textures']:
        tid = int(t['id'])
        src = t.get('source', '')
        assert src.startswith('data:image/png;base64,'), '贴图 %s 非内嵌 PNG' % tid
        b64 = src.split(',', 1)[1]
        raw = base64.b64decode(b64 + '=' * (-len(b64) % 4))
        texs[tid] = {'name': t.get('name'), 'raw': raw, 'dims': bn.png_dims(raw),
                     'uv': (int(t['uv_width']), int(t['uv_height']))}
    return texs


def walk_model(d):
    """outliner DFS → bones（父先于子，id=DFS 序）+ 元素表。静态 rotation 必须全 0。

    pivot 一律写 **模型绝对坐标**（= group.origin）：`NpcModelRenderer.renderBone` 每层做
    `T(p)·R·S·T(−p)`，静止（R=I,S=1）时恒为恒等 → 顶点保持作者坐标；旋转时绕自己的绝对枢轴，
    父级旋转会把这个枢轴一起带走。监守者 151 骨模型即此约定（已实机验证）。

    顶点同样是模型绝对坐标（`build_quads` 原样取 bbmodel 顶点，不做骨骼相对化）。
    """
    groups_by_uuid = {g['uuid']: g for g in d['groups']}
    els_by_uuid = {e['uuid']: e for e in d['elements']}
    fmt = d.get('meta', {}).get('model_format')
    assert fmt == 'free', 'model_format=%s（本工具只处理 Java free 模型：origin 为模型绝对坐标）' % fmt
    bones = []
    seen = set()

    def walk(items, parent):
        for it in items:
            if isinstance(it, str):
                assert it in els_by_uuid, 'outliner 未知元素 %s' % it
                assert parent >= 0, '根层出现裸元素'
                assert it not in seen, '元素重复挂载 %s' % it
                seen.add(it)
                bones[parent]['elements'].append(it)
            else:
                g = groups_by_uuid.get(it.get('uuid'))
                assert g is not None, 'outliner 未知组 %s' % it.get('uuid')
                rot = g.get('rotation')
                assert rot in (None, [0, 0, 0], (0, 0, 0)), '骨骼静态旋转未支持：%s' % g.get('name')
                bid = len(bones)
                origin = tuple(float(c) for c in g['origin'])
                bones.append({'id': bid, 'uuid': g['uuid'], 'parent': parent, 'name': g.get('name'),
                              'origin_px': origin, 'pivot_px': origin, 'elements': []})
                walk(it.get('children', []), bid)

    walk(d['outliner'], -1)
    assert seen == set(els_by_uuid), '元素挂载不全'
    assert len(bones) == len(d['groups']), '骨骼数意外：%d / %d' % (len(bones), len(d['groups']))
    return bones, els_by_uuid


def anim_trackmap(d, bones, anim_name):
    """指定动画的 animators → ({(boneId, chan): [(t,(x,y,z),interp)] 已排序}, length, loop)。"""
    anims = [a for a in d.get('animations', []) if a.get('name') == anim_name]
    assert len(anims) == 1, '动画「%s」命中 %d 次（必须恰好 1 次）' % (anim_name, len(anims))
    an = anims[0]
    length = float(an['length'])
    loop = an.get('loop', 'once')
    assert loop in ('loop', 'once', 'hold'), '未支持 loop=%s' % loop
    by_uuid = {b['uuid']: b for b in bones}
    trackmap = {}
    for ak, av in an.get('animators', {}).items():
        b = by_uuid.get(ak)
        assert b is not None, 'animator 引用未知骨骼 %s' % ak
        chans = {}
        for kf in av.get('keyframes') or []:
            chan = kf['channel']
            assert chan in ('rotation', 'position', 'scale'), '未知通道 %s' % chan
            dp = kf['data_points']
            assert len(dp) == 1, '多 data_point 未支持'
            vals = (float(dp[0]['x']), float(dp[0]['y']), float(dp[0]['z']))
            ip = kf.get('interpolation', 'linear')
            if ip not in bn.KNOWN_INTERP:
                print('  [警告] 未知插值 %r（%s %s）→ 运行时按 linear' % (ip, b.get('name'), chan))
            chans.setdefault(chan, []).append((float(kf['time']), vals, ip))
        for chan, keys in chans.items():
            keys.sort(key=lambda k: k[0])          # 源文件部分通道时间乱序
            for i in range(len(keys) - 1):
                assert keys[i][0] <= keys[i + 1][0], '时间非单调：%s %s' % (b.get('name'), chan)
            assert keys[0][0] >= -1e-6 and keys[-1][0] <= length + 1e-4, \
                '关键帧越界：%s %s length=%s' % (b.get('name'), chan, length)
            trackmap[(b['id'], {'rotation': 'rot', 'position': 'pos', 'scale': 'scale'}[chan])] = keys
    return trackmap, length, loop


# ────────────────────────── 元素 → 四边形 ──────────────────────────
def build_quads(bones, els_by_uuid, texs, frag_names):
    """只取指定碎片组的 mesh → (quads[(gid,bone,tex,(x,y,z,u,v)×4)], group_order[(gid,bone,tex)], bbox_px)"""
    by_name = {b['name']: b for b in bones}
    quads = []
    group_order = []
    for name in frag_names:
        b = by_name.get(name)
        assert b is not None, '找不到碎片组 %s' % name
        tex = None
        for el_uuid in b['elements']:
            el = els_by_uuid[el_uuid]
            assert el.get('type') == 'mesh', '碎片元素非 mesh：%s' % el.get('name')
            assert el.get('export', True), '元素 export=False：%s' % el.get('name')
            for fname, pts, t, _tris in bn.mesh_quads(el):
                assert t == TEX_ID, '面引用贴图 %d（应只有 %d）' % (t, TEX_ID)
                if tex is None:
                    tex = t
                assert t == tex
                uw, vh = texs[t]['uv']
                npts = tuple((x, y, z, uu / uw, vv / vh) for (x, y, z, uu, vv) in pts)
                quads.append((len(group_order), b['id'], t, npts))
        group_order.append((len(group_order), b['id'], tex))
    bbox = [float('inf')] * 3 + [float('-inf')] * 3
    for _g, _b, _t, q in quads:
        for (x, y, z, _u, _v) in q:
            for k in range(3):
                bbox[k] = min(bbox[k], (x, y, z)[k])
                bbox[k + 3] = max(bbox[k + 3], (x, y, z)[k])
    return quads, group_order, bbox


def recenter(bones, quads, c):
    """整体平移 −c（pivot 与顶点同时减）→ 刚体归零。"""
    for b in bones:
        b['pivot_px'] = (b['pivot_px'][0] - c[0], b['pivot_px'][1] - c[1], b['pivot_px'][2] - c[2])
    out = []
    for gid, bid, tex, q in quads:
        out.append((gid, bid, tex, tuple((x - c[0], y - c[1], z - c[2], u, v) for (x, y, z, u, v) in q)))
    return out


# ────────────────────────── 文本输出 ──────────────────────────
def bone_name(raw):
    return (raw or 'bone').replace(' ', '_')


def write_txt(path, title, bones, quads, group_order, trackmap, length, loop, bbox_px,
              static_rot=None):
    rb = tuple(c * UNIT for c in bbox_px)
    lines = ['# ' + title,
             '# 坐标：模型原生空间（y 向上、正面 −z）；pivot=格（px÷16）；动画 pos=px；时间=秒',
             '# bounds %.6f %.6f %.6f %.6f %.6f %.6f' % rb,
             '# anim %.6f %s' % (length, loop),
             '# units rot=deg pos=px scale=1 time=s bone=blk']
    for b in bones:
        lines.append('# bone %d %d %.6f %.6f %.6f %s' % (
            b['id'], b['parent'], *(c * UNIT for c in b['pivot_px']), bone_name(b['name'])))
    for bid, (rx, ry, rz) in sorted((static_rot or {}).items()):
        lines.append('# srot %d %.6f %.6f %.6f' % (bid, rx, ry, rz))
    for (bid, chan), keys in sorted(trackmap.items()):
        parts = ['# track %d %s %d' % (bid, chan, len(keys))]
        for t, v, ip in keys:
            parts.append('%.6f %.6f %.6f %.6f %s' % (t, v[0], v[1], v[2], ip))
        lines.append(' '.join(parts))
    for gid, bid, tex in group_order:
        lines.append('# group %d cutout 255 255 255 255 %s' % (gid, TEX_RL))
        lines.append('# part %d %d' % (gid, bid))
    for gid, bid, tex, q in quads:
        parts = [str(gid)]
        for (x, y, z, u, v) in q:
            parts.extend(('%.6f' % (x * UNIT), '%.6f' % (y * UNIT), '%.6f' % (z * UNIT),
                          '%.6f' % u, '%.6f' % v))
        lines.append(' '.join(parts))
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, 'w', encoding='utf-8', newline='\n') as f:
        f.write('\n'.join(lines) + '\n')
    return len(lines), os.path.getsize(path)


def verify_roundtrip(path, bones, quads, trackmap, length, loop):
    """用预览器的独立解析器回读，逐项比对（格式往返门）。"""
    import preview_npc_model as pv
    bounds, (plen, ploop), pbones, ptracks, parts, groups, pquads = pv.parse_txt(path)
    assert abs(plen - length) < 1e-6, '长度回读不一致：%s vs %s' % (plen, length)
    assert ploop == ('loop' if loop == 'loop' else 'once'), '循环回读不一致：%s' % ploop
    assert len(pbones) == len(bones), '骨骼数回读不一致：%d vs %d' % (len(pbones), len(bones))
    for b in bones:
        pb = pbones[b['id']]
        for k in range(3):
            assert abs(pb['pivot'][k] - b['pivot_px'][k] * UNIT) < 1e-4, '骨骼 pivot 回读不一致 id=%d' % b['id']
        assert pb['parent'] == b['parent'], '骨骼父级回读不一致 id=%d' % b['id']
    # 轨道：键数与首末时间
    assert len(ptracks) == len(trackmap), '轨道数回读不一致：%d vs %d' % (len(ptracks), len(trackmap))
    for key, keys in trackmap.items():
        assert key in ptracks, '回读缺轨道 %s' % (key,)
        assert len(ptracks[key]) == len(keys), '轨道键数不一致 %s' % (key,)
        for a, b in zip(keys, ptracks[key]):
            assert abs(a[0] - b[0]) < 1e-5, '轨道时间不一致 %s' % (key,)
            for k in range(3):
                assert abs(a[1][k] - b[1][k]) < 1e-4, '轨道值不一致 %s' % (key,)
    assert len(pquads) == len(quads), '四边形数回读不一致：%d vs %d' % (len(pquads), len(quads))
    for (gid, bid, tex, q), (pgid, pq) in zip(quads, pquads):
        assert pgid == gid
        for a, b in zip(q, pq):
            for k in range(3):
                assert abs(a[k] * UNIT - b[k]) < 1e-5, '顶点回读不一致 gid=%d' % gid
            assert abs(a[3] - b[3]) < 1e-6 and abs(a[4] - b[4]) < 1e-6, 'UV 回读不一致 gid=%d' % gid
    return len(pbones), len(ptracks), len(pquads)


def verify_ab(path, src_bones, src_trackmap, length, loop, shift, watch):
    """A/B 门：源 .bbmodel（bake_npc_model 求值）↔ 写出的 txt（preview 求值）。

    源侧未归零，txt 侧归零 → 期望关系 W_txt = T(−c)·W_src·T(c)（顶点也同步移 −c，
    合起来正好等于整块几何平移 −c）。两侧矩阵实现相互独立（bn.euler_zyx / pv.mat_r 链）。
    """
    import preview_npc_model as pv
    c_px = shift or (0.0, 0.0, 0.0)
    c = tuple(v * UNIT for v in c_px)      # 矩阵是「格」单位
    src_tracks = {k: ba.Track(v, loop_neighbor=(loop == 'loop'), bid=k[0], chan=k[1])
                  for k, v in src_trackmap.items()}
    _b, (_len, _loop), pbones, ptracks, _parts, _groups, _quads = pv.parse_txt(path)
    pv_tracks = {k: ba.Track(v, loop_neighbor=(_loop == 'loop'), bid=k[0], chan=k[1])
                 for k, v in ptracks.items()}
    # 源骨骼用未归零 pivot（walk_model 原始值）—— src_bones 为深拷贝的未归零副本
    times = [0.0] if length <= 0 else [length * i / 23.0 for i in range(24)]
    worst = 0.0
    for t in times:
        ws = bn.bone_matrices_at(src_bones, src_tracks, t)
        wt = pv.bone_mats(pbones, pv_tracks, t)
        for bid in watch:
            e = bn.mat_mul(bn.mat_mul(bn.mat_translate(-c[0], -c[1], -c[2]), ws[bid]),
                           bn.mat_translate(c[0], c[1], c[2]))
            for k in range(16):
                d = abs(e[k] - wt[bid][k])
                if d > worst:
                    worst = d
    assert worst < 1e-4, 'A/B 偏差过大：%.6g（%s）' % (worst, path)
    return worst


# ────────────────────────── 物品图标 ──────────────────────────
ICON_CAM = (0.18, 0.156, -0.24)      # 右前上 3/4（f=0.6 收紧到 ~78% 画幅）
ICON_SRC = 'yuebing_grenade_fly.txt'


def make_icon():
    """从 fly 的 t=0 姿态渲染 128² → 4×4 box → 32×32 RGBA（= SRE 手雷皮肤图标尺寸）。"""
    import preview_npc_model as pv
    pv.ICON = True
    pv.BPP = 4
    path = os.path.join(OUT, ICON_SRC)
    _b, (length, loop), bones, tracks, parts, groups, quads = pv.parse_txt(path)
    tt = {k: pv.ba.Track(v, loop_neighbor=(loop == 'loop'), bid=k[0], chan=k[1])
          for k, v in tracks.items()}
    texes = pv.load_texes(groups)
    mats = pv.bone_mats(bones, tt, 0.0)
    poseq = [(gid, [(*pv.xf(mats[parts[gid]], (v[0], v[1], v[2])), v[3], v[4]) for v in q])
             for gid, q in quads]
    S = 128
    view = pv.View(ICON_CAM, (0.0, 0.0, 0.0), S, S)
    buf = bytearray(S * S * 4)
    depth = [1e9] * (S * S)
    pv.render_frame(view, poseq, texes, buf, depth, 0, 0, S)
    N = S // 4
    out = bytearray(N * N * 4)
    for y in range(N):
        for x in range(N):
            r = g = b = a = 0
            for dy in range(4):
                for dx in range(4):
                    i = ((y * 4 + dy) * S + x * 4 + dx) * 4
                    al = buf[i + 3]
                    r += buf[i] * al
                    g += buf[i + 1] * al
                    b += buf[i + 2] * al
                    a += al
            j = (y * N + x) * 4
            if a:
                out[j] = r // a
                out[j + 1] = g // a
                out[j + 2] = b // a
            out[j + 3] = a // 16
    dst = os.path.join(OUT_ROOT, 'starrailexpress', 'textures', 'item', 'grenade', 'yuebing.png')
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    pv.png_write_rgba(dst, N, N, bytes(out))
    opaque = sum(1 for i in range(N * N) if out[i * 4 + 3] > 0)
    print('  图标 → %s（%d×%d，不透明 %d px / %.0f%%）'
          % (dst, N, N, opaque, 100.0 * opaque / (N * N)))


# ────────────────────────── 第一视角手部（3.4.57：纯物品口径） ──────────────────────────
HAND_JOBS = [
    ('yuebing_grenade_hand_hold',         '手持'),
    ('yuebing_grenade_hand_charge_start', '蓄力开始'),
    ('yuebing_grenade_hand_charge_loop',  '蓄力持续'),
]
# 月饼静止几何中心 = 月饼骨 pivot（0,16,−25）px；与 fly/boom 用同一个归零点
HAND_SHIFT = (0.0, 16.0, -25.0)
# 原版第一视角手部落点 = arm translate(±0.56, −0.52, −0.72) + 物品展示变换 translation 3/16
FP_ANCHOR = (0.56, -0.3325, -0.72)


def _mat_px(m):
    """平移列「格」→「px」（手部几何按 px 输入求值）。"""
    out = list(m)
    out[12] *= 16.0
    out[13] *= 16.0
    out[14] *= 16.0
    return out


def _unit(v):
    n = (v[0] ** 2 + v[1] ** 2 + v[2] ** 2) ** 0.5 or 1.0
    return (v[0] / n, v[1] / n, v[2] / n)


def _rot_min_zyx(a, b):
    """最小旋转（Rodrigues）把单位向量 a 转到 b；返回 Rz·Ry·Rx 的 (rx, ry, rz) 度。"""
    import math
    a, b = _unit(a), _unit(b)
    cx = a[1] * b[2] - a[2] * b[1]
    cy = a[2] * b[0] - a[0] * b[2]
    cz = a[0] * b[1] - a[1] * b[0]
    s = math.sqrt(cx * cx + cy * cy + cz * cz)
    c = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    if s < 1e-9:
        return (0.0, 0.0, 0.0) if c > 0 else (180.0, 0.0, 0.0)
    k = _unit((cx, cy, cz))
    ang = math.atan2(s, c)
    ca, sa = math.cos(ang), math.sin(ang)
    t = 1.0 - ca
    x, y, z = k
    # R[行][列]
    r = [[ca + x * x * t, x * y * t - z * sa, x * z * t + y * sa],
         [y * x * t + z * sa, ca + y * y * t, y * z * t - x * sa],
         [z * x * t - y * sa, z * y * t + x * sa, ca + z * z * t]]
    # R = Rz(c)·Ry(b)·Rx(a) 分解
    b_ = math.asin(max(-1.0, min(1.0, -r[2][0])))
    if abs(math.cos(b_)) < 1e-6:
        a_ = math.atan2(-r[1][2], r[1][1])
        c_ = 0.0
    else:
        a_ = math.atan2(r[2][1], r[2][2])
        c_ = math.atan2(r[1][0], r[0][0])
    return (math.degrees(a_), math.degrees(b_), math.degrees(c_))


def hand_ab(path, src_bones, src_tracks, src_len, r_pres, quads0, mid):
    """全时段 A/B：手模型任意 t 的顶点 == R_pres·(作者月饼本地姿态·p − 饼心偏移)。

    作者的 pos 轨是「月饼挂在手臂骨下时相对臂骨的位置」（恒 22px 前伸），换成手持后由
    手心锚点接管，所以这里把 pos 扣掉、只保留月饼自身的 rot/scale —— 与 fly/boom 同构。
    """
    import preview_npc_model as pv
    _b, (_l, ploop), pbones, ptracks, parts, _groups, pquads = pv.parse_txt(path)
    pv_tracks = {k: ba.Track(v, loop_neighbor=(ploop == 'loop'), bid=k[0], chan=k[1])
                 for k, v in ptracks.items()}
    times = [0.0] if src_len <= 0 else [src_len * i / 12.0 for i in range(13)]
    worst = 0.0
    for t in times:
        mats = pv.bone_mats(pbones, pv_tracks, t)
        v = src_tracks[(mid, 'pos')].sample(t) if (mid, 'pos') in src_tracks else (0.0, 0.0, 0.0)
        rot = src_tracks[(mid, 'rot')].sample(t)
        scl = src_tracks[(mid, 'scale')].sample(t) if (mid, 'scale') in src_tracks else (1.0, 1.0, 1.0)
        L = _mat_px(bn.bone_matrix(HAND_SHIFT, v, rot, scl))       # px 空间本地姿态
        for (_g0, _b0, _t0, q0), (_pgid, pg) in zip(quads0, pquads):
            for (sx, sy, sz, _u, _v), pvq in zip(q0, pg):
                lp = bn.xform(L, (sx, sy, sz))
                want = bn.xform(r_pres, (lp[0] - HAND_SHIFT[0] - v[0],
                                         lp[1] - HAND_SHIFT[1] - v[1],
                                         lp[2] - HAND_SHIFT[2] - v[2]))
                got = pv.xf(mats[parts[0]], (pvq[0], pvq[1], pvq[2]))
                for k in range(3):
                    worst = max(worst, abs(got[k] - want[k] * UNIT))
    return worst


def make_hand_models(d, bones, els_by_uuid, texs):
    """第一视角手部模型（3 段）：**只播月饼自己的轨道**，与 fly/boom 完全同构。

    用户口径（10-30 第三版）：「也不用绑定玩家动作了，全部都以月饼这个物品为标准，
    手持跟蓄力都走列车原本的样式，像抛出跟爆炸一样，不关联我动画中的玩家模型，
    而是只在乎手雷建模」。所以这一版彻底不碰手臂：

      · 骨骼  两根：Hand（静止，只负责把饼面转向观察者）+ 月饼（作者的动画）
      · 轨道  只取月饼自己的 rot / scale，逐键保留；手臂轨一条不取
      · pos   丢弃：作者的 pos 是「月饼挂在右臂骨下时相对臂骨的位置」（恒 22px 前伸），
              换成手持后由手心锚点接管；扣掉它不影响月饼自身的转动
      · 几何  月饼干，按 (0,16,−25) 归零（与 fly/boom 同一个归零点，饼心=原点）
      · 朝向  R_pres = 把「手持 t=0 的饼面法线」转到指向眼睛的最小旋转，烘成 `# srot`：
              只定观看角度，不动动画本身（渲染结果 = R_pres·R(t)·S(t)·几何）

    输出仍是标准 txt（NpcModelData 同一解析器），复用 NpcModelRenderer.renderModel。
    """
    import copy

    by_name = {b['name']: b for b in bones}
    moon, mid = by_name['月饼'], by_name['月饼']['id']

    ref = copy.deepcopy(bones)
    ref_tm, _ref_len, ref_loop = anim_trackmap(d, ref, '手持')
    ref_tracks = {k: ba.Track(v, loop_neighbor=(ref_loop == 'loop'), bid=k[0], chan=k[1])
                  for k, v in ref_tm.items()}
    quads0, _go0, bbox0 = build_quads(copy.deepcopy(bones), els_by_uuid, texs, [FRAG_ONE])
    centre = ((bbox0[0] + bbox0[3]) / 2.0, (bbox0[1] + bbox0[4]) / 2.0, (bbox0[2] + bbox0[5]) / 2.0)
    for k in range(3):
        assert abs(centre[k] - HAND_SHIFT[k]) < 1e-6, '月饼静止几何中心 != 骨 pivot'
    assert tuple(moon['pivot_px']) == HAND_SHIFT, '月饼骨 pivot 变了：%s' % (moon['pivot_px'],)

    # 朝向：手持 t=0 的饼面法线（静止法线 +y 经作者 rot 后）→ 指向眼睛
    r0 = _mat_px(bn.bone_matrix(HAND_SHIFT, ref_tracks[(mid, 'pos')].sample(0.0),
                                ref_tracks[(mid, 'rot')].sample(0.0),
                                ref_tracks[(mid, 'scale')].sample(0.0)))
    normal = _unit((r0[4], r0[5], r0[6]))               # 列主序第 2 列 = R·S·(0,1,0)，先归一
    view = _unit((-FP_ANCHOR[0], -FP_ANCHOR[1], -FP_ANCHOR[2]))
    srot = _rot_min_zyx(normal, view)
    r_pres = bn.euler_zyx(*srot)
    chk = bn.xform(r_pres, normal)
    assert abs(chk[0] - view[0]) < 1e-6 and abs(chk[1] - view[1]) < 1e-6 \
        and abs(chk[2] - view[2]) < 1e-6, '朝向解算失败'
    print('  第一视角朝向：饼面法线 %s → 视线 %s，srot=(%.3f, %.3f, %.3f)°'
          % (tuple(round(v, 4) for v in normal), tuple(round(v, 4) for v in view), *srot))

    hand_quads = [(0, 1, tex,
                   tuple((x - HAND_SHIFT[0], y - HAND_SHIFT[1], z - HAND_SHIFT[2], u, v)
                         for (x, y, z, u, v) in q))
                  for _gid, _bid, tex, q in quads0]
    hb_bones = [{'id': 0, 'parent': -1, 'name': 'Hand', 'pivot_px': (0.0, 0.0, 0.0), 'elements': []},
                {'id': 1, 'parent': 0, 'name': '月饼', 'pivot_px': (0.0, 0.0, 0.0), 'elements': []}]

    # bounds：手持 t=0 摆好朝向后的实际 AABB
    sc0 = ref_tracks[(mid, 'scale')].sample(0.0) if (mid, 'scale') in ref_tracks else (1.0, 1.0, 1.0)
    m0 = bn.mat_mul(r_pres, bn.mat_scale(*sc0))
    hb = [float('inf')] * 3 + [float('-inf')] * 3
    for _gid, _bid, _tex, q in hand_quads:
        for (x, y, z, _u, _v) in q:
            w = bn.xform(m0, (x, y, z))
            for k in range(3):
                hb[k] = min(hb[k], w[k])
                hb[k + 3] = max(hb[k + 3], w[k])
    print('  第一视角月饼口径：%.3f × %.3f × %.3f 格'
          % ((hb[3] - hb[0]) / 16.0, (hb[4] - hb[1]) / 16.0, (hb[5] - hb[2]) / 16.0))

    out = []
    for name, anim in HAND_JOBS:
        bs = copy.deepcopy(bones)
        tm, length, loop = anim_trackmap(d, bs, anim)
        src_tracks = {k: ba.Track(v, loop_neighbor=(loop == 'loop'), bid=k[0], chan=k[1])
                      for k, v in tm.items()}
        assert (mid, 'rot') in tm, '「%s」缺月饼 rot 轨' % anim
        hb_tracks = {(1, 'rot'): tm[(mid, 'rot')]}
        if (mid, 'scale') in tm:
            hb_tracks[(1, 'scale')] = tm[(mid, 'scale')]
        path = os.path.join(OUT, name + '.txt')
        lines, size = write_txt(
            path, '玥饼手雷 第一视角 %s（纯物品口径：只播月饼自身 rot/scale，朝向 R_pres）' % anim,
            hb_bones, hand_quads, [(0, 1, TEX_ID)], hb_tracks, length, loop, hb,
            static_rot={0: srot})
        nb, ntr, nq = verify_roundtrip(path, hb_bones, hand_quads, hb_tracks, length, loop)
        worst = hand_ab(path, bs, src_tracks, length, r_pres, quads0, mid)
        assert worst < 1e-4, '第一视角全时段偏差 %.3g（%s）' % (worst, path)
        print('  %-38s %-8s len=%-8.5f %-4s 骨%d 轨%d 面%4d %5.1fKB A/B=%.1e'
              % (name + '.txt', anim, length, loop, nb, ntr, nq, size / 1024.0, worst))
        out.append((name, length, loop))
    return out


# ────────────────────────── main ──────────────────────────
def main():
    report = '--report' in sys.argv
    d = load()
    texs = texture_info(d)
    used = {TEX_ID}
    assert set(texs) >= used, '贴图 %s 缺失' % sorted(used)
    bones, els_by_uuid = walk_model(d)
    names = [b['name'] for b in bones]
    print('源：%d 骨 / %d 元素 / %d 贴图（用 %d：%dx%d，uv %d）'
          % (len(bones), len(d['elements']), len(texs), TEX_ID,
             texs[TEX_ID]['dims'][0], texs[TEX_ID]['dims'][1], texs[TEX_ID]['uv'][0]))
    for need in [FRAG_ONE] + FRAG_ALL[1:] + [HELPER, 'Right Arm', 'Left Arm', '月饼', 'Waist']:
        assert need in names, '缺少骨骼「%s」' % need
    assert len(d['animations']) == 5, '动画数意外：%d' % len(d['animations'])

    # 贴图原字节
    tex_dir = os.path.join(OUT, 'textures', 'entity')
    os.makedirs(tex_dir, exist_ok=True)
    tex_path = os.path.join(tex_dir, TEX_FILE)
    with open(tex_path, 'wb') as f:
        f.write(texs[TEX_ID]['raw'])
    print('贴图 → %s（%dx%d %.1fKB）' % (tex_path, *texs[TEX_ID]['dims'], len(texs[TEX_ID]['raw']) / 1024.0))

    for name, anim, which, shift in JOBS:
        # 每段动画独立复制骨骼表（归零会改 pivot）
        import copy
        bs = copy.deepcopy(bones)
        trackmap, length, loop = anim_trackmap(d, bs, anim)
        frags = [FRAG_ONE] if which == 'one' else FRAG_ALL
        quads, group_order, bbox = build_quads(bs, els_by_uuid, texs, frags)
        if shift is not None:
            quads = recenter(bs, quads, shift)
            bbox = [bbox[0] - shift[0], bbox[1] - shift[1], bbox[2] - shift[2],
                    bbox[3] - shift[0], bbox[4] - shift[1], bbox[5] - shift[2]]
        path = os.path.join(OUT, name + '.txt')
        lines, size = write_txt(path, '玥饼手雷 %s（baked from 模型动画/玥饼手雷.bbmodel by tools/bake_yuebing_grenade.py）' % anim,
                                bs, quads, group_order, trackmap, length, loop, bbox)
        nb, ntr, nq = verify_roundtrip(path, bs, quads, trackmap, length, loop)
        by_name = {b['name']: b['id'] for b in bs}
        watch = [by_name[n] for n in ['Right Arm', 'Left Arm', '月饼'] + frags]
        ab = verify_ab(path, bones, trackmap, length, loop, shift, watch)
        print('  %-32s %-8s len=%-8.5f %-4s 骨%2d 轨%2d 组%2d 面%4d %5.1fKB A/B=%.2g  %s'
              % (name + '.txt', anim, length, loop, nb, ntr, len(group_order), nq, size / 1024.0, ab,
                 '归零%s' % (shift,) if shift else ''))
        if report:
            cx = [(bbox[0] + bbox[3]) / 2, (bbox[1] + bbox[4]) / 2, (bbox[2] + bbox[5]) / 2]
            print('      bounds px=%s center=%s' % ([round(v, 2) for v in bbox], [round(v, 2) for v in cx]))

    make_icon()
    print('第一视角手部模型（3.4.55）：')
    make_hand_models(d, bones, els_by_uuid, texs)


if __name__ == '__main__':
    main()
