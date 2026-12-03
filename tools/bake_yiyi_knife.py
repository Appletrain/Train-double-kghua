#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""一一纸板画（yiyiyiyi1 主播专属刀皮）→ mod 静态资源烘焙。

★ 一一纸板画皮肤已于 3.4.72 按用户要求<b>删除</b>（Java / 资源 / lang 全部移除）。
  本文件保留下来只作为**公共函数库**给 tools/bake_yiyi_blade_skins.py 引用
  （cube_quads / write_txt / verify_roundtrip / verify_ab）；直接运行会把已删掉的
  资源重新写回 src/main/resources，除非你确实要复活这个皮肤，否则不要跑。

输入：../模型动画/一一圣刃/一一纸板画.bbmodel
      （format_version 5.0 / model_format free；9 组 18 元素；作者做了 5 段动画）
输出（src/main/resources/assets/western_cowboy/）：
  yiyi_knife_hold.txt        源动画「手持」      len 2        loop
  yiyi_knife_draw.txt        源动画「拿出」      len 0.45833  once
  yiyi_knife_raise.txt       源动画「举刀」      len 0.25     once
  yiyi_knife_raise_loop.txt  源动画「举刀持续」  len 0.25     loop
  yiyi_knife_lower.txt       源动画「落刀」      len 3        once
  textures/entity/yiyi_knife_card.png        表情 A 动态贴图（256×2560 = 10 帧 ×256）
  textures/item/yiyi_knife_card_static.png   同上第 0 帧裁切（256×256）——物品模型用，进图集
  textures/item/yiyi_knife_cardboard.png     刀身纸板贴图（64×64，uv 空间 16）——物品模型用，进图集
  textures/item/yiyi_knife_123.png           刀身高光贴图（64×64，uv 空间 16）——物品模型用，进图集

口径（用户 2026-11-02）：
  - 这是 **第一人称** 的手部外观：手臂 + 刀 + 表情卡 **一起** 按作者摆的位置画，
    第三人称完全不动（上游 ItemInHandLayer 照旧画平面物品模型）。
  - 「手臂也算在动画里，要与刀相搭配」→ 模型里的 Right Arm 元素原样烘焙，不换原版手臂。
  - 状态机（YiyiKnifeClient）：拿出刀→「拿出」一次→循环「手持」；右键长按→「举刀」
    一次→循环「举刀持续」；松手→「落刀」一次→回「手持」。

烘焙规则：
  - 骨骼只保留参与动画的三根（Right Arm ← Waist 被丢，恒等变换）：
      Right Arm(5,22,0) → 剑(6,14,0, # srot 90 0 90) → 表情A(−3,15,0)
    其余 Head/Body/Left Arm/腿 是作者的参考模型，几何一个都不写。
  - pivot 写模型绝对坐标（= group.origin，NpcModelRenderer 的约定）；顶点也是模型绝对坐标。
  - 立方体元素 **带元素级旋转**（[1] Ry90 / [3] Rx−45,Ry90 / [4] Ry90）且 box_uv=False、
    逐面有 rotation —— bake_npc_model.face_quads 处理不了，这里用 Blockbench 精确实现：
    顶点按 euler_zyx 绕元素 origin 旋转；UV 用**存储矩形原值**（不取 min/max，手臂上下面的
    UV 矩形在存储里就是镜像的）+ 逐面 rotation 的置换。
  - 表情卡是 mesh，front/back 两个面，UV 0..256 归一化到 256×256，**v 还要再除以 10 帧**
    （= /2560）。运行时渲染器按 8.33333fps 给 v 加 frame/10。
  - 手臂烘焙四组（classic 4px / slim 3px × 里层 / 外层）供运行时按玩家皮肤模型二选一、
    两层都画；贴图是占位 ResourceLocation，运行时替换成 player.getSkin().texture()。
    外层在 64×64 皮肤里是右臂 overlay（v 32..48），即袖子/外套那一层，作者模型里也有。
  - 「落刀」有 t=5 的关键帧（长度 3）——Blockbench 里是 catmullrom 控制点，原样保留，
    越界只警告不 assert；渲染器把 t 夹在 [0,length]。
"""
import base64
import copy
import json
import os
import struct
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)                       # cowboy_build_src
SRC = os.path.join(os.path.dirname(ROOT), '模型动画', '一一圣刃', '一一纸板画.bbmodel')
OUT = os.path.join(ROOT, 'src', 'main', 'resources', 'assets', 'western_cowboy')

sys.path.insert(0, HERE)
import bake_npc_model as bn   # noqa: E402  euler_zyx / xform / mat_* / png_dims
import bb_anim as ba          # noqa: E402
import png_util as pu         # noqa: E402  png_decode / png_write_rgba（裁静态帧用）

UNIT = 1.0 / 16.0
FACE_ORDER = bn.FACE_ORDER

# 贴图数组下标（注意：textures[2] 与 textures[3] 的 "id" 字段都是 2，
# 但 Blockbench 面里的 texture 是**数组下标**，已按实测确认）
TEX_CARD = 0
TEX_CARDBOARD = 2
TEX_123 = 3
TEX_SKIN = 4
CARD_FRAMES = 10

# ★ 3.4.71：物品模型引用的贴图必须落在 `textures/item/` 下。
#   原版 `minecraft:atlases/blocks.json` 只把 `block/` 和 `item/` 整目录缝合进 blocks 图集，
#   `entity/` 只有 conduit / bell / 书架那几个 single——`textures/entity/xxx.png` 根本不会
#   被缝进去，物品模型 bake 时会报
#     Missing textures in model …: minecraft:textures/atlas/blocks.png:western_cowboy:entity/…
#   然后整个模型 bake 失败 → pifu 自检 base=false,hand=false → 第三人称回落原版列车小刀。
#   所以：给物品模型用的三张走 `textures/item/`；运行时渲染器（YiyiKnifeRenderer）直接按
#   entity 贴图读的那张 10 帧长条仍放 `textures/entity/`（256×2560 太宽，不塞图集）。
TEX_CARD_RL = 'western_cowboy:textures/entity/yiyi_knife_card.png'
TEX_CARD_STATIC_RL = 'western_cowboy:textures/item/yiyi_knife_card_static.png'   # 只裁第 0 帧给物品模型
TEX_CARDBOARD_RL = 'western_cowboy:textures/item/yiyi_knife_cardboard.png'
TEX_123_RL = 'western_cowboy:textures/item/yiyi_knife_123.png'
TEX_ARM_CLASSIC_RL = 'western_cowboy:textures/entity/yiyi_knife_arm_classic.png'
TEX_ARM_CLASSIC_LAYER_RL = 'western_cowboy:textures/entity/yiyi_knife_arm_classic_layer.png'
TEX_ARM_SLIM_RL = 'western_cowboy:textures/entity/yiyi_knife_arm_slim.png'
TEX_ARM_SLIM_LAYER_RL = 'western_cowboy:textures/entity/yiyi_knife_arm_slim_layer.png'

BONE_ARM = 'Right Arm'
BONE_SWORD = '剑'
BONE_CARD = '表情A（动态 10 帧）'
KEEP_GROUPS = (BONE_ARM, BONE_SWORD, BONE_CARD)

EL_ARM = 9                       # 手臂里层（皮肤 base 层，v 16..32）
EL_ARM_LAYER = 10                # 手臂外层（皮肤 overlay 层，v 32..48，袖子/外套）
EL_KNIFE = (1, 4, 3, 2)          # outliner 顺序
EL_CARD = (0, 17)                # 同一张卡的正反两片

JOBS = [
    ('yiyi_knife_hold', '手持'),
    ('yiyi_knife_draw', '拿出'),
    ('yiyi_knife_raise', '举刀'),
    ('yiyi_knife_raise_loop', '举刀持续'),
    ('yiyi_knife_lower', '落刀'),
]


# ────────────────────────── 读取 ──────────────────────────
def load(path=SRC):
    with open(path, encoding='utf-8') as f:
        d = json.load(f)
    fv = str(d.get('meta', {}).get('format_version', ''))
    assert fv.startswith('5.'), 'format_version 意外（<5.0 需轴迁移）：%s' % fv
    assert d.get('meta', {}).get('model_format') == 'free', \
        'model_format=%s（只处理 free：group.origin 为模型绝对坐标）' % d.get('meta', {}).get('model_format')
    return d


def texture_info(d):
    texs = {}
    for idx, t in enumerate(d['textures']):
        src = t.get('source', '')
        assert src.startswith('data:image/png;base64,'), '贴图 %d 非内嵌 PNG' % idx
        b64 = src.split(',', 1)[1]
        raw = base64.b64decode(b64 + '=' * (-len(b64) % 4))
        texs[idx] = {'name': t.get('name'), 'raw': raw, 'dims': bn.png_dims(raw),
                     'uv': (int(t['uv_width']), int(t['uv_height'])),
                     'fps': float(t.get('fps', 20.0))}
    return texs


def walk_model(d):
    """DFS：只保留 KEEP_GROUPS，中间被丢的组按「透明」处理（不影响子级的绝对变换）。"""
    groups_by_uuid = {g['uuid']: g for g in d['groups']}
    els_by_uuid = {e['uuid']: e for e in d['elements']}
    bones = []
    kept_elems = []

    def walk(items, parent):
        for it in items:
            if isinstance(it, str):
                assert it in els_by_uuid, 'outliner 未知元素 %s' % it
                if parent >= 0:
                    bones[parent]['elements'].append(it)
                    kept_elems.append(it)
            else:
                g = groups_by_uuid.get(it.get('uuid'))
                assert g is not None, 'outliner 未知组 %s' % it.get('uuid')
                if g.get('name') in KEEP_GROUPS:
                    assert not any(b['name'] == g.get('name') for b in bones), \
                        '同名组重复：%s' % g.get('name')
                    rot = g.get('rotation') or (0, 0, 0)
                    bid = len(bones)
                    bones.append({'id': bid, 'parent': parent, 'name': g.get('name'),
                                  'pivot_px': tuple(float(c) for c in g['origin']),
                                  'srot': tuple(float(c) for c in rot),
                                  'elements': []})
                    walk(it.get('children', []), bid)
                else:
                    walk(it.get('children', []), parent)

    walk(d['outliner'], -1)
    assert [b['name'] for b in bones] == [BONE_ARM, BONE_SWORD, BONE_CARD], \
        '骨骼链意外：%s' % [b['name'] for b in bones]
    assert bones[1]['parent'] == 0 and bones[2]['parent'] == 1, '骨骼父级意外'
    return bones, els_by_uuid


def anim_trackmap(d, bones, anim_name):
    """→ ({(boneId, chan): [(t,(x,y,z),interp)] 已排序}, length, loop)。未被保留的骨骼：
    无关键帧的直接跳过；有关键帧的报错（说明我们的骨骼裁剪假设被破坏）。"""
    anims = [a for a in d.get('animations', []) if a.get('name') == anim_name]
    assert len(anims) == 1, '动画「%s」命中 %d 次（必须恰好 1 次）' % (anim_name, len(anims))
    an = anims[0]
    length = float(an['length'])
    loop = an.get('loop', 'once')
    assert loop in ('loop', 'once', 'hold'), '未支持 loop=%s' % loop
    by_uuid = {g['uuid']: g for g in d['groups']}
    by_name = {b['name']: b for b in bones}
    trackmap = {}
    for ak, av in an.get('animators', {}).items():
        g = by_uuid.get(ak)
        assert g is not None, 'animator 引用未知组 %s' % ak
        keys_in = av.get('keyframes') or []
        b = by_name.get(g.get('name'))
        if b is None:
            assert not keys_in, '被裁掉的骨骼「%s」在「%s」里有关键帧' % (g.get('name'), anim_name)
            continue
        chans = {}
        for kf in keys_in:
            chan = kf['channel']
            assert chan in ('rotation', 'position', 'scale'), '未知通道 %s' % chan
            dp = kf['data_points']
            assert len(dp) == 1, '多 data_point 未支持'
            vals = (float(dp[0]['x']), float(dp[0]['y']), float(dp[0]['z']))
            ip = kf.get('interpolation', 'linear')
            if ip not in bn.KNOWN_INTERP:
                print('  [警告] 未知插值 %r（%s %s）→ 运行时按 linear' % (ip, b['name'], chan))
            chans.setdefault(chan, []).append((float(kf['time']), vals, ip))
        for chan, keys in chans.items():
            keys.sort(key=lambda k: k[0])
            for i in range(len(keys) - 1):
                assert keys[i][0] < keys[i + 1][0] + 1e-9, '时间非单调：%s %s' % (b['name'], chan)
            if keys[-1][0] > length + 1e-4:
                print('  [警告] 「%s」%s 末键 t=%.5f 超出长度 %.5f（Blockbench catmullrom 控制点，保留）'
                      % (anim_name, b['name'], keys[-1][0], length))
            trackmap[(b['id'], {'rotation': 'rot', 'position': 'pos', 'scale': 'scale'}[chan])] = keys
    return trackmap, length, loop


# ────────────────────────── 元素 → 四边形 ──────────────────────────
# Blockbench 面 UV 旋转（bundle.js 实测）：m = [TL,TR,BL,BR]（按 BoxGeometry 顶点序），
# 每 90° 做一次 m = [m[2], m[0], m[3], m[1]]。
# 映射到 bake_npc_model.face_quads 的 P0..P3 顶点序：
#   north/east/west/up → [m1,m0,m2,m3]；south → [m0,m1,m3,m2]；down → [m3,m2,m0,m1]。
UV_ORDER = {
    'north': (1, 0, 2, 3),
    'east': (1, 0, 2, 3),
    'west': (1, 0, 2, 3),
    'up': (1, 0, 2, 3),
    'south': (0, 1, 3, 2),
    'down': (3, 2, 0, 1),
}


def face_uvs(el, face):
    """存储矩形原值（含镜像方向）+ 面 rotation 置换 → P0..P3 的 (u,v)。"""
    f = el['faces'][face]
    u1, v1, u2, v2 = (float(c) for c in f['uv'])
    m = [(u1, v1), (u2, v1), (u1, v2), (u2, v2)]
    rot = float(f.get('rotation') or 0.0)
    assert abs(rot) % 90.0 < 1e-9, '面 rotation 非 90° 倍数：%s' % rot
    for _ in range(int(round(abs(rot) / 90.0)) % 4):
        t = m[0]
        m[0], m[1], m[2], m[3] = m[2], t, m[3], m[1]
    return [m[i] for i in UV_ORDER[face]]


def face_points(x0, y0, z0, x1, y1, z1, face):
    """与 bake_npc_model.face_quads 完全一致的顶点序（外向绕序）。"""
    if face == 'north':
        return ((x0, y1, z0), (x1, y1, z0), (x1, y0, z0), (x0, y0, z0))
    if face == 'south':
        return ((x1, y1, z1), (x0, y1, z1), (x0, y0, z1), (x1, y0, z1))
    if face == 'east':
        return ((x1, y1, z0), (x1, y1, z1), (x1, y0, z1), (x1, y0, z0))
    if face == 'west':
        return ((x0, y1, z1), (x0, y1, z0), (x0, y0, z0), (x0, y0, z1))
    if face == 'up':
        return ((x0, y1, z1), (x1, y1, z1), (x1, y1, z0), (x0, y1, z0))
    return ((x0, y0, z0), (x1, y0, z0), (x1, y0, z1), (x0, y0, z1))   # down


def cube_quads(el, uv_scale=(1.0, 1.0)):
    """cube → [(face, [(x,y,z,u,v)×4], texId)]：元素级旋转绕 origin + Blockbench 精确 UV。"""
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
    rot = el.get('rotation') or (0.0, 0.0, 0.0)
    rot = tuple(float(c) for c in rot)
    has_rot = any(abs(c) > 1e-12 for c in rot)
    org = tuple(float(c) for c in (el.get('origin') or (0.0, 0.0, 0.0)))
    R = bn.euler_zyx(*rot) if has_rot else None
    su, sv = uv_scale
    out = []
    for face in FACE_ORDER:
        if face not in el['faces']:
            continue
        # Blockbench 里把某个面的贴图清空 = 该面不渲染（「texture」写成 null）。
        # kg 左轮有 300+ 个这样的面（作者只留需要的面），必须按「不画」处理。
        if el['faces'][face].get('texture') is None:
            continue
        pts = face_points(x0, y0, z0, x1, y1, z1, face)
        uvs = face_uvs(el, face)
        moved = []
        for (x, y, z), (u, v) in zip(pts, uvs):
            if has_rot:
                w = bn.xform(R, (x - org[0], y - org[1], z - org[2]))
                x, y, z = w[0] + org[0], w[1] + org[1], w[2] + org[2]
            moved.append((x, y, z, u * su, v * sv))
        out.append((face, moved, int(el['faces'][face].get('texture', 0))))
    return out


def card_quads(el):
    """mesh 表情卡 → UV 归一化到 256×256，v 再除以帧数（10）→ [0,0.1]。"""
    uw, vh = 256.0, 256.0 * CARD_FRAMES
    out = []
    for face, pts, tex, _tris in bn.mesh_quads(el):
        assert tex == TEX_CARD, '表情卡引用贴图 %d（应为 %d）' % (tex, TEX_CARD)
        out.append((face, tuple((x, y, z, u / uw, v / vh) for (x, y, z, u, v) in pts), tex))
    return out


def slim_arm_element(el, dv=0):
    """同一条手臂缩到 3px 宽（x 4..8 → 4.5..7.5，中心仍是 6），并按 classic 的写法
    把 UV 矩形在 u 方向按「总宽 16 → 14」收窄（east/west 与 up/down 的镜像方向保持一致）。

    {@code dv} = 该皮肤层在 v 方向的行偏移：里层 0、外层 16（64×64 皮肤两层各占 16 行）。"""
    assert el['box_uv'], '手臂不是 box_uv'
    slim = copy.deepcopy(el)
    slim['from'] = [4.5, 12.0, -2.0]
    slim['to'] = [7.5, 24.0, 2.0]
    slim['name'] = 'Right Arm Slim'
    # classic 存储矩形 [u1,v1,u2,v2]（v 不变），按 slim 盒 u 宽 14 重排：
    #   west 40..44 / north 44..47 / east 47..51 / south 51..54；up 47..44(镜像) / down 51..47(镜像)
    slim_uv = {
        'north': [44, 20 + dv, 47, 32 + dv],
        'east': [40, 20 + dv, 44, 32 + dv],
        'south': [51, 20 + dv, 54, 32 + dv],
        'west': [47, 20 + dv, 51, 32 + dv],
        'up': [47, 20 + dv, 44, 16 + dv],
        'down': [51, 16 + dv, 47, 20 + dv],
    }
    for face, uv in slim_uv.items():
        f = slim['faces'][face]
        assert not f.get('rotation'), '手臂面带 rotation，slim 改写未覆盖'
        f['uv'] = uv
    return slim


def build_quads(bones, els_by_idx, texs):
    """→ (quads[(gid,bone,tex,rl,(x,y,z,u,v)×4)], group_order[(gid,bone,tex,rl)], bbox_px)

    UV 一律归一化到 [0,1]：bbmodel 里的 UV 是**贴图自身的 uv 空间**（手臂 64×64、
    刀 16×16），除以 {@code uv_width/uv_height} 才能给 NpcModelData 用。
    表情卡另走 card_quads（还要再除帧数）。
    """
    by_name = {b['name']: b for b in bones}
    quads = []
    group_order = []

    def add_group(bone_id, rl, mode, faces):
        gid = len(group_order)
        group_order.append((gid, bone_id, rl, mode))
        for pts in faces:
            quads.append((gid, bone_id, rl, pts))
        return gid

    def collect(el):
        """→ {texId: [quad...]}（一个元素可能引用多张贴图）；按该贴图的 uv 空间归一化。"""
        res = {}
        for _face, pts, tex in cube_quads(el):
            uw, vh = texs[tex]['uv']
            scaled = tuple((x, y, z, u / uw, v / vh) for (x, y, z, u, v) in pts)
            res.setdefault(tex, []).append(scaled)
        return res

    # 骨 0：手臂四组 = classic/slim × 里层/外层；运行时按玩家皮肤模型二选一、
    # 两层都画（外层是半透明袖子/外套，与皮肤里层用同一张贴图的不同行）。
    arm_el = els_by_idx[EL_ARM]
    layer_el = els_by_idx[EL_ARM_LAYER]
    add_group(by_name[BONE_ARM]['id'], TEX_ARM_CLASSIC_RL, 'cutout',
              collect(arm_el)[TEX_SKIN])
    add_group(by_name[BONE_ARM]['id'], TEX_ARM_CLASSIC_LAYER_RL, 'translucent',
              collect(layer_el)[TEX_SKIN])
    add_group(by_name[BONE_ARM]['id'], TEX_ARM_SLIM_RL, 'cutout',
              collect(slim_arm_element(arm_el, 0))[TEX_SKIN])
    add_group(by_name[BONE_ARM]['id'], TEX_ARM_SLIM_LAYER_RL, 'translucent',
              collect(slim_arm_element(layer_el, 16))[TEX_SKIN])

    # 骨 1：刀身，按面贴图拆两组（纸板 / 123）
    knife_by_tex = {}
    for ei in EL_KNIFE:
        for tex, pts_list in collect(els_by_idx[ei]).items():
            knife_by_tex.setdefault(tex, []).extend(pts_list)
    assert set(knife_by_tex) <= {TEX_CARDBOARD, TEX_123}, \
        '刀身引用意外贴图 %s' % sorted(knife_by_tex)
    for tex in (TEX_CARDBOARD, TEX_123):
        rl = TEX_CARDBOARD_RL if tex == TEX_CARDBOARD else TEX_123_RL
        add_group(by_name[BONE_SWORD]['id'], rl, 'cutout', knife_by_tex[tex])

    # 骨 2：表情卡（两片 mesh）
    card_faces = []
    for ei in EL_CARD:
        card_faces.extend(pts for _f, pts, _t in card_quads(els_by_idx[ei]))
    add_group(by_name[BONE_CARD]['id'], TEX_CARD_RL, 'cutout_fullbright', card_faces)

    bbox = [float('inf')] * 3 + [float('-inf')] * 3
    for _g, _b, _t, q in quads:
        for (x, y, z, _u, _v) in q:
            for k in range(3):
                bbox[k] = min(bbox[k], (x, y, z)[k])
                bbox[k + 3] = max(bbox[k + 3], (x, y, z)[k])
    return quads, group_order, bbox


# ────────────────────────── 文本输出 ──────────────────────────
def bone_name(raw):
    return (raw or 'bone').replace(' ', '_')


def write_txt(path, title, bones, quads, group_order, trackmap, length, loop, bbox_px):
    rb = tuple(c * UNIT for c in bbox_px)
    lines = ['# ' + title,
             '# 坐标：模型原生空间（y 向上、正面 −z）；pivot=格（px÷16）；动画 pos=px；时间=秒',
             '# bounds %.6f %.6f %.6f %.6f %.6f %.6f' % rb,
             '# anim %.6f %s' % (length, loop),
             '# units rot=deg pos=px scale=1 time=s bone=blk']
    for b in bones:
        lines.append('# bone %d %d %.6f %.6f %.6f %s' % (
            b['id'], b['parent'], *(c * UNIT for c in b['pivot_px']), bone_name(b['name'])))
        if any(abs(c) > 1e-9 for c in b['srot']):
            lines.append('# srot %d %.6f %.6f %.6f' % ((b['id'],) + tuple(b['srot'])))
    for (bid, chan), keys in sorted(trackmap.items()):
        parts = ['# track %d %s %d' % (bid, chan, len(keys))]
        for t, v, ip in keys:
            parts.append('%.6f %.6f %.6f %.6f %s' % (t, v[0], v[1], v[2], ip))
        lines.append(' '.join(parts))
    for gid, bid, rl, mode in group_order:
        lines.append('# group %d %s 255 255 255 255 %s' % (gid, mode, rl))
        lines.append('# part %d %d' % (gid, bid))
    for gid, bid, rl, q in quads:
        parts = [str(gid)]
        for (x, y, z, u, v) in q:
            parts.extend(('%.6f' % (x * UNIT), '%.6f' % (y * UNIT), '%.6f' % (z * UNIT),
                          '%.6f' % u, '%.6f' % v))
        lines.append(' '.join(parts))
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, 'w', encoding='utf-8', newline='\n') as f:
        f.write('\n'.join(lines) + '\n')
    return len(lines), os.path.getsize(path)


def verify_roundtrip(path, bones, quads, group_order, trackmap, length, loop):
    import preview_npc_model as pv
    bounds, (plen, ploop), pbones, ptracks, parts, groups, pquads = pv.parse_txt(path)
    assert abs(plen - length) < 1e-6, '长度回读不一致：%s vs %s' % (plen, length)
    assert ploop == ('loop' if loop == 'loop' else 'once'), '循环回读不一致：%s' % ploop
    assert len(pbones) == len(bones), '骨骼数回读不一致：%d vs %d' % (len(pbones), len(bones))
    for b in bones:
        pb = pbones[b['id']]
        for k in range(3):
            assert abs(pb['pivot'][k] - b['pivot_px'][k] * UNIT) < 1e-4, 'pivot 回读不一致 id=%d' % b['id']
            assert abs(pb['rot'][k] - b['srot'][k]) < 1e-4, 'srot 回读不一致 id=%d' % b['id']
        assert pb['parent'] == b['parent'], '父级回读不一致 id=%d' % b['id']
    assert len(ptracks) == len(trackmap), '轨道数回读不一致：%d vs %d' % (len(ptracks), len(trackmap))
    for key, keys in trackmap.items():
        assert key in ptracks, '回读缺轨道 %s' % (key,)
        assert len(ptracks[key]) == len(keys), '轨道键数不一致 %s' % (key,)
        for a, b in zip(keys, ptracks[key]):
            assert abs(a[0] - b[0]) < 1e-5, '轨道时间不一致 %s' % (key,)
            for k in range(3):
                assert abs(a[1][k] - b[1][k]) < 1e-4, '轨道值不一致 %s' % (key,)
    assert len(groups) == len(group_order), '分组数回读不一致'
    for gid, bid, rl, mode in group_order:
        assert groups[gid]['tex'] == rl, '分组贴图回读不一致 gid=%d' % gid
        assert parts[gid] == bid, '分组骨骼回读不一致 gid=%d' % gid
        assert ('fullbright' in mode) == ('fullbright' in groups[gid]['mode']), 'fullbright 回读不一致'
        assert ('translucent' in mode) == ('translucent' in groups[gid]['mode']), 'translucent 回读不一致'
    assert len(pquads) == len(quads), '四边形数回读不一致：%d vs %d' % (len(pquads), len(quads))
    for (gid, bid, rl, q), (pgid, pq) in zip(quads, pquads):
        assert pgid == gid
        for a, b in zip(q, pq):
            for k in range(3):
                assert abs(a[k] * UNIT - b[k]) < 1e-5, '顶点回读不一致 gid=%d' % gid
            assert abs(a[3] - b[3]) < 1e-6 and abs(a[4] - b[4]) < 1e-6, 'UV 回读不一致 gid=%d' % gid
    return len(pbones), len(ptracks), len(group_order), len(pquads)


def src_mats(bones, ttracks, t):
    """源侧求值（与 preview_npc_model.bone_mats 同一规则，含 # srot 逐轴相加）。"""
    out = {}
    for b in bones:
        pos = ttracks[(b['id'], 'pos')].sample(t) if (b['id'], 'pos') in ttracks else (0.0, 0.0, 0.0)
        rot = ttracks[(b['id'], 'rot')].sample(t) if (b['id'], 'rot') in ttracks else (0.0, 0.0, 0.0)
        scl = ttracks[(b['id'], 'scale')].sample(t) if (b['id'], 'scale') in ttracks else (1.0, 1.0, 1.0)
        sr = b['srot']
        rot = (rot[0] + sr[0], rot[1] + sr[1], rot[2] + sr[2])
        local = bn.bone_matrix(b['pivot_px'], pos, rot, scl)
        out[b['id']] = bn.mat_mul(out[b['parent']], local) if b['parent'] >= 0 else local
    return out


def verify_ab(path, src_bones, src_trackmap, length, loop):
    """源 .bbmodel（含 srot）↔ 写出的 txt：全时段骨骼矩阵逐项比对。"""
    import preview_npc_model as pv
    src_tracks = {k: ba.Track(v, loop_neighbor=(loop == 'loop'), bid=k[0], chan=k[1])
                  for k, v in src_trackmap.items()}
    _b, (_len, ploop), pbones, ptracks, _parts, _groups, _quads = pv.parse_txt(path)
    pv_tracks = {k: ba.Track(v, loop_neighbor=(ploop == 'loop'), bid=k[0], chan=k[1])
                 for k, v in ptracks.items()}
    times = [0.0] if length <= 0 else [length * i / 23.0 for i in range(24)]
    worst = 0.0
    for t in times:
        ws = src_mats(src_bones, src_tracks, t)
        wt = pv.bone_mats(pbones, pv_tracks, t)
        for bid in ws:
            for k in range(16):
                worst = max(worst, abs(ws[bid][k] - wt[bid][k]))
    assert worst < 1e-4, 'A/B 偏差过大：%.6g（%s）' % (worst, path)
    return worst


# ────────────────────────── main ──────────────────────────
def main():
    report = '--report' in sys.argv
    d = load()
    texs = texture_info(d)
    bones, els_by_uuid = walk_model(d)
    els_by_idx = {i: e for i, e in enumerate(d['elements'])}
    assert set(els_by_idx) == set(range(len(d['elements'])))
    print('源：%d 组 / %d 元素 / %d 贴图；保留骨骼 %s'
          % (len(d['groups']), len(d['elements']), len(d['textures']),
             ' → '.join('%s(%s)' % (b['name'], b['pivot_px']) for b in bones)))
    for b in bones:
        if any(abs(c) > 1e-9 for c in b['srot']):
            print('  静态旋转 # srot %d = %s' % (b['id'], b['srot']))

    # 贴图原字节
    #   entity/ → 运行时渲染器直接读（长条表情卡 + 手臂占位，不走图集）
    #   item/   → 物品模型（第三人称 / 掉地上）走图集，只有这三张能缝进 blocks.png
    tex_dir = os.path.join(OUT, 'textures', 'entity')
    item_dir = os.path.join(OUT, 'textures', 'item')
    os.makedirs(tex_dir, exist_ok=True)
    os.makedirs(item_dir, exist_ok=True)
    for idx, dirname, fname in ((TEX_CARD, tex_dir, 'yiyi_knife_card.png'),
                                (TEX_CARDBOARD, item_dir, 'yiyi_knife_cardboard.png'),
                                (TEX_123, item_dir, 'yiyi_knife_123.png')):
        p = os.path.join(dirname, fname)
        with open(p, 'wb') as f:
            f.write(texs[idx]['raw'])
        print('贴图 → %-20s %-28s %dx%d %.1fKB'
              % (os.path.basename(dirname) + '/', fname, *texs[idx]['dims'],
                 len(texs[idx]['raw']) / 1024.0))
    assert texs[TEX_CARD]['dims'] == (256, 256 * CARD_FRAMES), \
        '表情卡贴图尺寸意外：%s（应 256×%d）' % (texs[TEX_CARD]['dims'], 256 * CARD_FRAMES)

    # 表情卡静态帧（第 0 帧，顶部 256 行）→ 物品模型专用。
    # 256×2560 的长条缝进 blocks.png 会把图集顶到 4096 高，不划算；物品模型本来就只画第 0 帧。
    cw, ch_, cpx = pu.png_decode(texs[TEX_CARD]['raw'])
    assert (cw, ch_) == (256, 256 * CARD_FRAMES), '表情卡解码尺寸意外：%dx%d' % (cw, ch_)
    crop = bytearray()
    for y in range(256):
        for x in range(256):
            crop += bytes(cpx[y * cw + x])
    static_p = os.path.join(item_dir, 'yiyi_knife_card_static.png')
    pu.png_write_rgba(static_p, 256, 256, bytes(crop))
    print('贴图 → %-20s %-28s %dx%d %.1fKB（第 0 帧裁切）'
          % ('item/', 'yiyi_knife_card_static.png', 256, 256, os.path.getsize(static_p) / 1024.0))

    base_quads, group_order, base_bbox = build_quads(bones, els_by_idx, texs)
    print('几何：%d 组 / %d 面；bounds px=%s'
          % (len(group_order), len(base_quads), [round(v, 2) for v in base_bbox]))
    for gid, bid, rl, mode in group_order:
        n = sum(1 for q in base_quads if q[0] == gid)
        print('  gid %d  bone %d  %-46s %-18s %3d 面' % (gid, bid, rl.split('textures/')[-1], mode, n))

    worst_ab = 0.0
    for name, anim in JOBS:
        bs = copy.deepcopy(bones)
        trackmap, length, loop = anim_trackmap(d, bs, anim)
        path = os.path.join(OUT, name + '.txt')
        lines, size = write_txt(
            path, '一一纸板画 %s（baked from 模型动画/一一圣刃/一一纸板画.bbmodel by tools/bake_yiyi_knife.py）' % anim,
            bs, base_quads, group_order, trackmap, length, loop, base_bbox)
        nb, ntr, ng, nq = verify_roundtrip(path, bs, base_quads, group_order, trackmap, length, loop)
        ab = verify_ab(path, bones, trackmap, length, loop)
        worst_ab = max(worst_ab, ab)
        print('  %-30s %-6s len=%-8.5f %-4s 骨%d 轨%d 组%d 面%3d %5.1fKB A/B=%.1e'
              % (name + '.txt', anim, length, loop, nb, ntr, ng, nq, size / 1024.0, ab))
        if report:
            for k in sorted(trackmap):
                print('      track bone=%d chan=%-5s keys=%d' % (k[0], k[1], len(trackmap[k])))

    # 表情卡帧率 → 运行时 v 偏移
    print('表情卡：%d 帧 @ %.5f fps（%d 帧一轮 %.3fs）；运行时 v += floor(t·%.5f)%%%d / %d'
          % (CARD_FRAMES, texs[TEX_CARD]['fps'], CARD_FRAMES,
             CARD_FRAMES / texs[TEX_CARD]['fps'], texs[TEX_CARD]['fps'], CARD_FRAMES, CARD_FRAMES))
    print('A/B 最差 %.2e' % worst_ab)


if __name__ == '__main__':
    main()
