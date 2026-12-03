#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""模型NPC（npc模型动画/玩手机摸鱼.bbmodel）→ mod 静态资源烘焙（批次四 S3，10-06）。

bbmodel 结构（format_version 5.0，Blockbench 导出，实测 203,409B）：
  - 8 骨骼（groups，pivot 单位=px，rotation 均 [0,0,0]）；元素→骨骼绑定在 outliner（groups[].children 恒空）：
      Waist ├ Head ├ Body ├ Right Arm（├ IPHONE6）/ Left Arm；根：Waist / Right Leg / Left Leg
  - 18 元素 = 12 cube（内嵌贴图0 SkinseedSkin 64×64、标准皮肤布局、box_uv、无元素级旋转）
             + 6 mesh（CAM/PHONE/VOL±/OFF/SILENT，贴图1 物理 256×256 但 uv 空间 32×32；
               顶点相对各自 origin、逐顶点 uv、元素级旋转按 Blockbench euler_order 'ZYX'（=Rz·Ry·Rx）
               绕 origin 预烘焙——10-06 手机姿态修复由 'XYZ' 改为 'ZYX'，依据见 euler_zyx）
  - 1 循环动画 23.95833s / snapping 24：8 animator（键=骨骼 uuid）× rotation/position/scale，
    catmullrom/linear 混合、每帧 1 data_point；rotation=度、position=px（POS_UNIT 存疑项在 Java 侧留常量）

烘焙规则（10-06 全部实证钉死）：
  - 坐标 = bbmodel 原生空间（y 向上、模型正面 −z）直接 ÷16 成格；x/z 轴心天然居中、脚底 y=0（无锚点平移）。
    轴换算依据：vanilla 实体模型内部为 y 向下（x_b=−x_v, y_b=−y_v, z_b=z_v），bbmodel 为 y 向上；
    本 mod 自渲染不走 ModelPart，直接按 bbmodel y-up 坐标 + rotateY(180−toYRot) 出（网站场景方块先例）。
  - cube 六面 UV：原版 ModelPart.Cuboid 反编译实证的面角映射表（见 face_quads；up/down 存储矩形反序
    按 min/max 归一），÷uv_width/uv_height；inflate 先行（from−i, to+i），面序 north/east/south/west/up/down。
  - mesh：顶点 = origin + R_elem·v_rel；3 顶点面 → 退化四边形（v3=v2，先例 bake_kcard_cabinet:243-247）。
  - 贴图：base64 原字节直写（tex0→npc_phone_0.png 64×64 / tex1→npc_phone_1.png 256×256），uv 归一按
    uv 空间（32）而非物理像素（256）——图像整体拉伸铺满 uv 空间（实图目检：内容铺满全图）。
  - 骨骼动画矩阵（与 three.js/Blockbench 逐项等价推导）：
      local(bone) = T(pos) · T(pivot) · R(rot) · S(scale) · T(−pivot)     （pivot 为模型空间绝对坐标；
        R 按 Blockbench Format.euler_order 'ZYX'＝Rz·Ry·Rx，Rx 最先作用——见 euler_zyx）
      world(bone) = world(parent) · local(bone)；顶点直接用模型空间静止坐标进栈。
  - 通道求值 = Blockbench 5.2.1 精确复刻（10-06 修复批 §3.2.2）：任一侧 catmullrom→均匀样条
    （loop 邻位替代 E.at(−2)/E[1]、eps=1/1200 键上吸附、非环绕端点保持）——共享实现
    tools/bb_anim.py（Java 运行时 NpcModelData.sampleTrack 同规，966 点 A/B 钉死）。
  - 面绕序：六面顶点序一律外向（up 面 2026-10-06 修正；verify_npc_model.py 有绕序门）。

输出（assets/western_cowboy/）：
  1. npc_model.txt ——
       # bounds <6>                        静止姿态包围盒（模型局部坐标，单位=格）
       # anim <len> <loop>                 动画时长（秒）/ 循环模式
       # units rot=deg pos=px scale=1 time=s bone=blk
       # bone <id> <parent|-1> <px> <py> <pz>            骨骼 pivot（单位=格）
       # track <boneId> <rot|pos|scale> <n> [t x y z <interp>]×n   （interp 按 Blockbench 调度规则参与求值）
       # group <gid> <mode> <r> <g> <b> <a> <textureRL>   （gid 连续组头）
       # part <gid> <boneId>                             组→骨骼绑定
       每行 21 字段（组号 + 4×(x y z u v)）的四边形；mode=cutout → entityCutoutNoCull。
  2. textures/block/npc_phone_0.png / npc_phone_1.png —— 两张内嵌贴图原样导出。

用法：python tools/bake_npc_model.py [--report]
"""
import base64
import json
import math
import os
import struct
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)                      # cowboy_build_src
BB_PATH = os.path.join(os.path.dirname(ROOT), 'npc模型动画', '玩手机摸鱼.bbmodel')
OUT_ROOT = os.path.join(ROOT, 'src', 'main', 'resources', 'assets', 'western_cowboy')

sys.path.insert(0, HERE)
import bb_anim as ba  # noqa: E402  通道求值共享实现（Blockbench-exact，A/B 参考）

UNIT = 1.0 / 16.0            # px → 格
MODE = 'cutout'              # → entityCutoutNoCull（皮肤镂空/未绘像素一律丢弃，无排序需求）
ALPHA = 255
TEX_RL = {0: 'western_cowboy:textures/block/npc_phone_0.png',
          1: 'western_cowboy:textures/block/npc_phone_1.png'}
TEX_FILE = {0: 'npc_phone_0.png', 1: 'npc_phone_1.png'}
# 静止姿态自检门（不含动画；动画与推荐碰撞盒数值见 --report）
GATE_XZ = 0.53               # |x|/|z| 半宽上限（层件 inflate 0.25px → 8.25px = 0.5156）
GATE_YMAX = (1.95, 2.06)     # 头顶（帽层 32.5px = 2.03125）
FACE_ORDER = ('north', 'east', 'south', 'west', 'up', 'down')
KNOWN_INTERP = ('linear', 'catmullrom')


# ────────────────────────── 4×4 矩阵（列主序，照 bake_kcard_cabinet） ──────────────────────────
def mat_identity():
    return [1.0 if i % 5 == 0 else 0.0 for i in range(16)]


def mat_mul(a, b):
    out = [0.0] * 16
    for c in range(4):
        for r in range(4):
            out[c * 4 + r] = (a[r] * b[c * 4] + a[4 + r] * b[c * 4 + 1]
                              + a[8 + r] * b[c * 4 + 2] + a[12 + r] * b[c * 4 + 3])
    return out


def mat_translate(x, y, z):
    m = mat_identity()
    m[12], m[13], m[14] = x, y, z
    return m


def mat_scale(x, y, z):
    m = mat_identity()
    m[0], m[5], m[10] = x, y, z
    return m


def mat_rot_axis(axis, deg):
    c, s = _cos(deg), _sin(deg)
    m = mat_identity()
    if axis == 'x':
        m[5], m[6], m[9], m[10] = c, s, -s, c
    elif axis == 'y':
        m[0], m[2], m[8], m[10] = c, -s, s, c
    else:
        m[0], m[1], m[4], m[5] = c, s, -s, c
    return m


def _cos(deg):
    return math.cos(math.radians(deg))


def _sin(deg):
    return math.sin(math.radians(deg))


def euler_zyx(rx, ry, rz):
    """three.js Euler 'ZYX'：R = Rz·Ry·Rx（Rx 最先作用）。

    2026-10-06 手机姿态修复（源码取证）：Blockbench {@code Format.euler_order} 默认 'ZYX'
    （js/io/format.ts:717），free 格式无覆盖（js/formats/generic.ts）；骨骼 mesh 的
    rotation.order = Format.euler_order，displayRotation 按该序把关键帧欧拉角加到对象
    （timeline_animators.js:375-400）。旧码按 XYZ 合成致实机「手机应横着在手上」姿态错；
    JOML 侧 Quaternionf().rotationZYX(z, y, x) 与该序等价（探针 maxdiff 1.19e-7）。
    """
    return mat_mul(mat_mul(mat_rot_axis('z', rz), mat_rot_axis('y', ry)), mat_rot_axis('x', rx))


def xform(m, v):
    x, y, z = v
    return (m[0] * x + m[4] * y + m[8] * z + m[12],
            m[1] * x + m[5] * y + m[9] * z + m[13],
            m[2] * x + m[6] * y + m[10] * z + m[14])


# ────────────────────────── 元素 → 四边形 ──────────────────────────
def face_quads(el):
    """cube → [(face, [(x,y,z,u,v)×4], texId)]。uv 为存储矩形 min/max 归一后的映射（见 docstring 表）。
    映射表（X0/Y0/Z0=from、X1/Y1/Z1=to，inflate 已加）：
      north(z=Z0)： (X0,Y1)→(umax,vmin) (X1,Y1)→(umin,vmin) (X1,Y0)→(umin,vmax) (X0,Y0)→(umax,vmax)
      south(z=Z1)： (X1,Y1)→(umin,vmin) (X0,Y1)→(umax,vmin) (X0,Y0)→(umax,vmax) (X1,Y0)→(umin,vmax)
      east(x=X1) ： (X1,Y1,Z0)→(umax,vmin) (X1,Y1,Z1)→(umin,vmin) (X1,Y0,Z1)→(umin,vmax) (X1,Y0,Z0)→(umax,vmax)
      west(x=X0) ： (X0,Y1,Z1)→(umax,vmin) (X0,Y1,Z0)→(umin,vmin) (X0,Y0,Z0)→(umin,vmax) (X0,Y0,Z1)→(umax,vmax)
      up(y=Y1)   ： (X0,Z1)→(umax,vmin) (X1,Z1)→(umin,vmin) (X1,Z0)→(umin,vmax) (X0,Z0)→(umax,vmax)   ← 10-06 绕序修正（外向 +y）
      down(y=Y0) ： (X0,Z0)→(umax,vmax) (X1,Z0)→(umin,vmax) (X1,Z1)→(umin,vmin) (X0,Z1)→(umax,vmin)
    （已用贴图跨面连续性验证：north–east/north–up/north–down 共享边两端点完全吻合；与标准皮肤
      头部布局（0-8 右脸 / 8-16 正脸 / 16-24 左脸 / 24-32 后脑 / 8-16,0-8 头顶 / 16-24,0-8 头底）一致。）"""
    assert el.get('rotation') in (None, [0, 0, 0]), 'cube 元素级旋转未支持：%s' % el.get('name')
    box_uv = el.get('box_uv', True)
    assert box_uv, 'cube 非 box_uv：%s' % el.get('name')
    x0, y0, z0 = (float(c) for c in el['from'])
    x1, y1, z1 = (float(c) for c in el['to'])
    infl = el.get('inflate', 0)
    if isinstance(infl, (int, float)):
        ix = iy = iz = float(infl)
    else:
        ix, iy, iz = (float(c) for c in infl)
    assert ix >= 0 and iy >= 0 and iz >= 0, '负 inflate 未支持'
    x0, y0, z0 = x0 - ix, y0 - iy, z0 - iz
    x1, y1, z1 = x1 + ix, y1 + iy, z1 + iz
    out = []
    for face in FACE_ORDER:
        f = el['faces'][face]
        assert set(f.keys()) <= {'uv', 'texture'}, 'cube 面含未支持键 %s：%s' % (sorted(f.keys()), el.get('name'))
        uv = f['uv']
        assert len(uv) == 4, 'cube 面 uv 不是 4 元组'
        umin, umax = min(uv[0], uv[2]), max(uv[0], uv[2])
        vmin, vmax = min(uv[1], uv[3]), max(uv[1], uv[3])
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
            # 2026-10-06 绕序修正：原四顶点序叉乘指向 −y（内向）→ 逆序翻转（角点↔uv 配对不变）；
            # 顶点序=外向（+y），与 north/south/east/west/down 一致（verify_npc_model.py 绕序门钉死）
            pts = ((x0, y1, z1, umax, vmin), (x1, y1, z1, umin, vmin),
                   (x1, y1, z0, umin, vmax), (x0, y1, z0, umax, vmax))
        else:  # down
            pts = ((x0, y0, z0, umax, vmax), (x1, y0, z0, umin, vmax),
                   (x1, y0, z1, umin, vmin), (x0, y0, z1, umax, vmin))
        out.append((face, pts, int(f.get('texture', 0))))
    return out


def mesh_quads(el):
    """mesh → [(face, [(x,y,z,u,v)×4], texId)]。顶点=origin+R_elem·v_rel；3 顶点面退化四边形。"""
    ox, oy, oz = (float(c) for c in el['origin'])
    rot = el.get('rotation') or (0, 0, 0)
    R = euler_zyx(float(rot[0]), float(rot[1]), float(rot[2]))
    verts = el['vertices']
    world = {}
    for k, v in verts.items():
        rx, ry, rz = (float(c) for c in v)
        wx, wy, wz = xform(R, (rx, ry, rz))
        world[k] = (wx + ox, wy + oy, wz + oz)
    out = []
    for fname in sorted(el['faces'].keys()):
        f = el['faces'][fname]
        keys = f['vertices']
        uvs = f['uv']
        assert len(keys) in (3, 4), 'mesh 面非 3/4 边：%s' % el.get('name')
        assert all(k in world and k in uvs for k in keys), 'mesh 面顶点/uv 缺失：%s' % el.get('name')
        pts = [(world[k][0], world[k][1], world[k][2], float(uvs[k][0]), float(uvs[k][1])) for k in keys]
        if len(pts) == 3:
            pts = pts + [pts[2]]     # 退化四边形（先例 bake_kcard_cabinet:243-247）
            tris = 1
        else:
            tris = 0
        out.append((fname, tuple(pts), int(f.get('texture', 1)), tris))
    return out


# ────────────────────────── 动画求值（Blockbench-exact，共享实现见 bb_anim.py） ──────────────────────────
def bone_matrix(pivot_px, pos_px, rot_deg, scl):
    """local = T(pos) · T(pivot) · R · S · T(−pivot)（three.js 对象重心在 pivot 的逐项等价式）。"""
    px, py, pz = (c * UNIT for c in pivot_px)
    m = mat_translate(pos_px[0] * UNIT, pos_px[1] * UNIT, pos_px[2] * UNIT)
    m = mat_mul(m, mat_translate(px, py, pz))
    m = mat_mul(m, euler_zyx(rot_deg[0], rot_deg[1], rot_deg[2]))
    m = mat_mul(m, mat_scale(scl[0], scl[1], scl[2]))
    m = mat_mul(m, mat_translate(-px, -py, -pz))
    return m


def bone_matrices_at(bones, ttracks, t):
    """t 时刻全骨骼 world 矩阵（bones 为 DFS 序，父先于子；ttracks={(bid,chan): ba.Track}）。"""
    out = {}
    for b in bones:
        pos = ttracks[(b['id'], 'pos')].sample(t) if (b['id'], 'pos') in ttracks else (0.0, 0.0, 0.0)
        rot = ttracks[(b['id'], 'rot')].sample(t) if (b['id'], 'rot') in ttracks else (0.0, 0.0, 0.0)
        scl = ttracks[(b['id'], 'scale')].sample(t) if (b['id'], 'scale') in ttracks else (1.0, 1.0, 1.0)
        local = bone_matrix(b['pivot_px'], pos, rot, scl)
        out[b['id']] = mat_mul(out[b['parent']], local) if b['parent'] >= 0 else local
    return out


# ────────────────────────── 烘焙 ──────────────────────────
def png_dims(raw):
    assert raw[:8] == b'\x89PNG\r\n\x1a\n', '内嵌贴图不是 PNG'
    return struct.unpack('>II', raw[16:24])


def bake(bb_path=BB_PATH):
    with open(bb_path, encoding='utf-8') as f:
        d = json.load(f)
    fv = d.get('meta', {}).get('format_version')
    assert str(fv).startswith('5.'), 'bbmodel format_version 意外：%s' % fv

    # ── 贴图 ──
    texs = {}
    for t in d['textures']:
        tid = int(t['id'])
        src = t.get('source', '')
        assert src.startswith('data:image/png;base64,'), '贴图 %s 非内嵌 PNG' % tid
        b64 = src.split(',', 1)[1]
        raw = base64.b64decode(b64 + '=' * (-len(b64) % 4))
        dims = png_dims(raw)
        uv_wh = (int(t['uv_width']), int(t['uv_height']))
        texs[tid] = {'name': t.get('name'), 'raw': raw, 'dims': dims, 'uv': uv_wh}
    assert set(texs) == {0, 1}, '贴图集意外：%s' % sorted(texs)
    assert texs[0]['dims'] == (64, 64) and texs[0]['uv'] == (64, 64), 'tex0 期望 64×64'
    assert texs[1]['dims'] == (256, 256) and texs[1]['uv'] == (32, 32), 'tex1 期望物理 256×256 / uv 32×32'

    # ── 骨骼树（outliner DFS） ──
    groups_by_uuid = {g['uuid']: g for g in d['groups']}
    els_by_uuid = {e['uuid']: e for e in d['elements']}
    bones = []          # [{id,uuid,parent,name,pivot_px,elements:[elUuid...]}]
    seen_el = set()

    def walk(items, parent):
        for it in items:
            if isinstance(it, str):
                assert it in els_by_uuid, 'outliner 未知元素 %s' % it
                assert parent >= 0, '根层出现裸元素'
                assert it not in seen_el, '元素 %s 在 outliner 重复' % it
                seen_el.add(it)
                bones[parent]['elements'].append(it)
            else:
                g = groups_by_uuid.get(it.get('uuid'))
                assert g is not None, 'outliner 未知组 %s' % it.get('uuid')
                bid = len(bones)
                assert g.get('rotation') in (None, [0, 0, 0]), '骨骼静态旋转未支持：%s' % g.get('name')
                bones.append({'id': bid, 'uuid': g['uuid'], 'parent': parent, 'name': g.get('name'),
                              'pivot_px': tuple(float(c) for c in g['origin']), 'elements': []})
                walk(it.get('children', []), bid)

    walk(d['outliner'], -1)
    assert len(bones) == len(d['groups']) == 8, '骨骼数意外：%d/%d' % (len(bones), len(d['groups']))
    assert seen_el == set(els_by_uuid) and len(seen_el) == len(d['elements']) == 18, '元素挂载不全'
    bone_by_uuid = {b['uuid']: b for b in bones}

    # ── 元素 → 组（按骨骼 DFS × 元素序 × 面序，gid=首现序） ──
    quads = []          # (gid, boneId, texId, quad[(x,y,z,u,v)×4])
    group_order = []    # [(gid, boneId, texId)]
    group_index = {}
    tris_only = 0
    for b in bones:
        for el_uuid in b['elements']:
            el = els_by_uuid[el_uuid]
            etype = el.get('type')
            assert el.get('export', True), '元素 export=False：%s' % el.get('name')
            if etype == 'cube':
                fqs = [(name, pts, tex, 0) for (name, pts, tex) in face_quads(el)]
            elif etype == 'mesh':
                fqs = mesh_quads(el)
            else:
                raise ValueError('未知元素类型 %s' % etype)
            for name, pts, tex, tri in fqs:
                key = (b['id'], tex)
                if key not in group_index:
                    group_index[key] = len(group_order)
                    group_order.append((len(group_order), b['id'], tex))
                gid = group_index[key]
                tris_only += tri
                # uv 归一化（÷uv 空间）
                uw, vh = texs[tex]['uv']
                npts = tuple((x, y, z, u / uw, v / vh) for (x, y, z, u, v) in pts)
                quads.append((gid, b['id'], tex, npts))
    n_quads = len(quads)

    # ── 动画 ──
    anims = d.get('animations', [])
    assert len(anims) == 1, '动画数意外：%d' % len(anims)
    an = anims[0]
    length = float(an['length'])
    loop = an.get('loop', 'loop')
    assert loop in ('loop', 'once', 'hold'), '未支持 loop=%s' % loop
    trackmap = {}       # (boneId, chan) → [(t,(x,y,z),interp)]
    for ak, av in an['animators'].items():
        b = bone_by_uuid.get(ak)
        assert b is not None, 'animator 引用未知骨骼 %s' % ak
        chans = {}
        for kf in av['keyframes']:
            chan = kf['channel']
            assert chan in ('rotation', 'position', 'scale'), '未知通道 %s' % chan
            dp = kf['data_points']
            assert len(dp) == 1, '多 data_point 未支持'
            vals = (float(dp[0]['x']), float(dp[0]['y']), float(dp[0]['z']))
            ip = kf.get('interpolation', 'linear')
            if ip not in KNOWN_INTERP:
                print('  [警告] 未知插值 %r（%s %s）→ 运行时按 linear' % (ip, av.get('name'), chan))
            chans.setdefault(chan, []).append((float(kf['time']), vals, ip))
        for chan, keys in chans.items():
            keys.sort(key=lambda k: k[0])
            name = {'rotation': 'rot', 'position': 'pos', 'scale': 'scale'}[chan]
            for i in range(len(keys) - 1):
                assert keys[i][0] <= keys[i + 1][0], '时间非单调：%s %s' % (av.get('name'), chan)
            assert keys[0][0] >= -1e-6 and keys[-1][0] <= length + 1e-4, \
                '关键帧越界：%s %s [%s..%s] length=%s' % (av.get('name'), chan, keys[0][0], keys[-1][0], length)
            trackmap[(b['id'], name)] = keys
    assert {k[0] for k in trackmap} == {b['id'] for b in bones}, '骨骼与轨道不齐'

    # Blockbench-exact 求值器（bb_anim 共享实现；loop 邻位替代按 'loop' 精确判定）
    ttracks = {k: ba.Track(v, loop_neighbor=(loop == 'loop'), bid=k[0], chan=k[1])
               for k, v in trackmap.items()}

    # ── 包围盒与自检 ──
    def bbox_of(pts_iter):
        bb = [float('inf')] * 3 + [float('-inf')] * 3
        for p in pts_iter:
            for k in range(3):
                bb[k] = min(bb[k], p[k])
                bb[k + 3] = max(bb[k + 3], p[k])
        return bb

    rest_px = bbox_of((x, y, z) for _g, _b, _t, q in quads for (x, y, z, _u, _v) in q)
    rest_blk = (rest_px[0] * UNIT, rest_px[1] * UNIT, rest_px[2] * UNIT,
                rest_px[3] * UNIT, rest_px[4] * UNIT, rest_px[5] * UNIT)
    assert abs(rest_blk[0]) <= GATE_XZ and abs(rest_blk[3]) <= GATE_XZ, 'x 半宽超限：%.4f/%.4f' % (rest_blk[0], rest_blk[3])
    assert abs(rest_blk[2]) <= GATE_XZ and abs(rest_blk[5]) <= GATE_XZ, 'z 半宽超限：%.4f/%.4f' % (rest_blk[2], rest_blk[5])
    assert GATE_YMAX[0] <= rest_blk[4] <= GATE_YMAX[1], '高度超限：%.4f' % rest_blk[4]
    assert -0.02 <= rest_blk[1] <= 0.02, '脚底不为 0：%.4f' % rest_blk[1]

    for _g, _b, _t, q in quads:
        for (_x, _y, _z, u, v) in q:
            assert -1e-6 <= u <= 1 + 1e-6 and -1e-6 <= v <= 1 + 1e-6, 'uv 越界：%s, %s' % (u, v)

    # 逐 part 局部 AABB（供动画包围盒与报告）
    part_boxes = {}
    for b in bones:
        pts = [(x, y, z) for gid, bid, _t, q in quads if bid == b['id'] for (x, y, z, _u, _v) in q]
        if pts:
            part_boxes[b['id']] = bbox_of(pts)

    # 动画包围盒（保守：逐 part AABB 8 角进栈，96 采样）
    anim_bb = [float('inf')] * 3 + [float('-inf')] * 3
    pos_amp = 0.0
    for t in [length * i / 96.0 for i in range(96)]:
        mats = bone_matrices_at(bones, ttracks, t)
        for bid, lb in part_boxes.items():
            for corner_i in range(8):
                c = ((lb[0] if corner_i & 1 else lb[3]) * UNIT,
                     (lb[1] if corner_i & 2 else lb[4]) * UNIT,
                     (lb[2] if corner_i & 4 else lb[5]) * UNIT)
                w = xform(mats[bid], c)
                for k in range(3):
                    anim_bb[k] = min(anim_bb[k], w[k])
                    anim_bb[k + 3] = max(anim_bb[k + 3], w[k])
    for (bid, chan), keys in trackmap.items():
        if chan == 'pos':
            for _t, v, _ip in keys:
                pos_amp = max(pos_amp, abs(v[0]), abs(v[1]), abs(v[2]))

    assert n_quads >= 500, '四边形过少：%d' % n_quads

    return {'bones': bones, 'quads': quads, 'group_order': group_order, 'tracks': trackmap,
            'ttracks': ttracks,
            'length': length, 'loop': loop, 'texs': texs, 'rest_blk': rest_blk,
            'anim_bb_blk': tuple(anim_bb), 'n_quads': n_quads,
            'tris_only': tris_only, 'pos_amp_px': pos_amp}


def main():
    report = '--report' in sys.argv
    r = bake()
    bones, quads, tracks = r['bones'], r['quads'], r['tracks']
    ttracks = r['ttracks']
    rb = r['rest_blk']
    print('烘焙完成：%d 四边形%s / %d 组 / 8 骨骼 / 动画 %.5fs %s'
          % (r['n_quads'], ('（其中 %d 个退化为三角形）' % r['tris_only']) if r['tris_only'] else '',
             len(r['group_order']), r['length'], r['loop']))
    print('静止包围盒（格，模型原点=底面轴心）：x[%.4f, %.4f] y[%.4f, %.4f] z[%.4f, %.4f]'
          % (rb[0], rb[3], rb[1], rb[4], rb[2], rb[5]))
    ab = r['anim_bb_blk']
    print('动画包围盒（保守估算 ×96 采样）：x[%.4f, %.4f] y[%.4f, %.4f] z[%.4f, %.4f]；position 最大幅度 %.2fpx=%.3f格'
          % (ab[0], ab[3], ab[1], ab[4], ab[2], ab[5], r['pos_amp_px'], r['pos_amp_px'] * UNIT))
    print('碰撞候选（Block.box 16 制）：全模型 bbox = (%.2f, 0, %.2f, %.2f, %.2f, %.2f)；'
          '建议核心 = (3, 0, 3, 13, 30, 13)（覆盖躯干+腿，越界部分由点击补命中兜底）'
          % (8 + rb[0] * 16, 8 + rb[2] * 16, 8 + rb[3] * 16, rb[4] * 16, 8 + rb[5] * 16))

    print('骨骼表：')
    for b in bones:
        print('  # bone %d parent=%s %-10s pivot=(%.3f, %.3f, %.3f)px 元素×%d' % (
            b['id'], b['parent'], b['name'], b['pivot_px'][0], b['pivot_px'][1], b['pivot_px'][2], len(b['elements'])))

    print('轨道表：')
    for (bid, chan), keys in sorted(tracks.items()):
        rng = 't=[%.5f..%.5f]' % (keys[0][0], keys[-1][0])
        print('  # track %d %-5s n=%-2d %s 首值=(%.4f, %.4f, %.4f)%s' % (
            bid, chan, len(keys), rng, keys[0][1][0], keys[0][1][1], keys[0][1][2],
            ' 插值=%s' % sorted({k[2] for k in keys}) if len(keys) > 1 else ''))

    print('组表：')
    for gid, bid, tex in r['group_order']:
        n = sum(1 for g, _b, _t, _q in quads if g == gid)
        print('  # group %d %-10s tex%d %s %d 面' % (gid, bones[bid]['name'], tex, TEX_FILE[tex], n))
    for tid, tx in sorted(r['texs'].items()):
        print('  贴图 %d %r 物理 %dx%d / uv 空间 %dx%d / %.1fKB'
              % (tid, tx['name'], tx['dims'][0], tx['dims'][1], tx['uv'][0], tx['uv'][1], len(tx['raw']) / 1024.0))

    # t=0 姿态采样（实机校准用）
    mats = bone_matrices_at(bones, ttracks, 0.0)
    print('t=0 姿态采样：')
    for b in bones:
        if (b['id'], 'rot') in tracks or (b['id'], 'pos') in tracks:
            pos = ttracks[(b['id'], 'pos')].sample(0.0) if (b['id'], 'pos') in tracks else (0, 0, 0)
            rot = ttracks[(b['id'], 'rot')].sample(0.0) if (b['id'], 'rot') in tracks else (0, 0, 0)
            print('  %-10s pos=(%.3f, %.3f, %.3f)px rot=(%.2f, %.2f, %.2f)°' % (b['name'], *pos, *rot))
    phone = next((b['id'] for b in bones if b['name'] == 'IPHONE6'), None)
    if phone is not None:
        w = xform(mats[phone], bones[phone]['pivot_px'])
        print('  IPHONE6 world(挂点) = (%.3f, %.3f, %.3f)px = (%.3f, %.3f, %.3f)格'
              % (*w, w[0] * UNIT, w[1] * UNIT, w[2] * UNIT))

    if report:
        return

    # ── 输出 ──
    lines = ['# western_cowboy npc model (baked from npc模型动画/玩手机摸鱼.bbmodel by tools/bake_npc_model.py)',
             '# 坐标：模型原生空间（y 向上、正面 −z）、x/z 轴心居中、脚底 y=0；单位=格（px÷16）',
             '# bounds %.6f %.6f %.6f %.6f %.6f %.6f' % rb,
             '# anim %.6f %s' % (r['length'], r['loop']),
             '# units rot=deg pos=px scale=1 time=s bone=blk']
    for b in bones:
        lines.append('# bone %d %d %.6f %.6f %.6f' % (b['id'], b['parent'], *(c * UNIT for c in b['pivot_px'])))
    for (bid, chan), keys in sorted(tracks.items()):
        parts = ['# track %d %s %d' % (bid, chan, len(keys))]
        for t, v, ip in keys:
            parts.append('%.6f %.6f %.6f %.6f %s' % (t, v[0], v[1], v[2], ip))
        lines.append(' '.join(parts))
    for gid, bid, tex in r['group_order']:
        lines.append('# group %d %s %d %d %d %d %s' % (gid, MODE, ALPHA, ALPHA, ALPHA, ALPHA, TEX_RL[tex]))
        lines.append('# part %d %d' % (gid, bid))
    for gid, bid, tex, q in quads:
        parts = [str(gid)]
        for (x, y, z, u, v) in q:
            parts.extend(('%.6f' % (x * UNIT), '%.6f' % (y * UNIT), '%.6f' % (z * UNIT),
                          '%.6f' % u, '%.6f' % v))
        lines.append(' '.join(parts))

    root = os.path.normpath(OUT_ROOT)
    os.makedirs(os.path.join(root, 'textures', 'block'), exist_ok=True)
    txt_path = os.path.join(root, 'npc_model.txt')
    with open(txt_path, 'w', encoding='utf-8', newline='\n') as f:
        f.write('\n'.join(lines) + '\n')
    print('已写入 %s（%d 行 / %.1f KB）' % (txt_path, len(lines), os.path.getsize(txt_path) / 1024.0))
    for tid, tx in sorted(r['texs'].items()):
        p = os.path.join(root, 'textures', 'block', TEX_FILE[tid])
        with open(p, 'wb') as f:
            f.write(tx['raw'])
        print('已写入 %s（%s %dx%d %.1fKB）' % (p, tx['name'], *tx['dims'], len(tx['raw']) / 1024.0))


if __name__ == '__main__':
    main()
