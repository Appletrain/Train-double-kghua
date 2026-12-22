#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""一一刃（刀皮）+ 一一圣刃（球棒皮）→ mod 静态资源烘焙（3.4.73）。

输入（作者 2026-11-04 第二版最终模型）：
  ../模型动画/一一圣刃/最终模型/一一刃.bbmodel     刀皮  313 元素 / 8 组 / 7 段动画
  ../模型动画/一一圣刃/最终模型/一一圣刃.bbmodel   球棒  44 元素 / 11 组 / 4 段动画
  ★ 两个模型里新增的「第三人称 / 第三人称位置」**不烘**：它们是作者给物品模型
    摆放位置用的参考姿势，由 tools/gen_yiyi_blade_item_models.py 读。

输出（src/main/resources/assets/western_cowboy/）：
  yiyi_blade_{draw,hold,raise,raise_loop,lower,attack}.txt
  yiyi_holy_blade_{draw,idle,swing}.txt
  textures/entity/yiyi_blade_blade.png        刀身 10 帧长条 259×2590（运行时按 10fps 偏移 v）
  textures/entity/yiyi_holy_blade_body.png    剑身 64×64（uv 空间 32 → 2× 像素画，**单帧**）
  textures/entity/yiyi_holy_blade_fx.png      特效 128×3072（24 帧 @20fps）
  textures/entity/yiyi_holy_blade_face_a.png  表情 A 256×2560（10 帧 @8.33333fps）
  textures/entity/yiyi_holy_blade_face_b.png  表情 B 256×2304（9 帧 @7.14286fps）

口径（第一人称「自定义手持皮肤」同一套机制）：
  - 第一人称：作者模型原样画（连手臂），骨骼 = 作者骨架；手臂贴图运行时换成玩家皮肤。
  - 第三人称 / GUI：由 tools/gen_yiyi_blade_item_models.py 从同一份 bbmodel 生成
    原版 `elements` 物品模型，**几何保持模型原始坐标轴、朝向写进 display.rotation**，
    握点落到原版右手锚点（刀 = 刀把中点、刀尖朝身体后；棒 = 棒尾底端、棒头朝角色左侧）。
  - 只烘 `keep` 里的组；其余（头/身/腿）是作者的参考骨架，一个顶点都不写。

烘焙规则（与 bake_yiyi_knife.py 完全一致，见那边的长注释）：
  - pivot / 顶点都写模型绝对坐标；pivot 单位是格（px÷16），顶点也是格。
  - 立方体元素若带元素级旋转，用 Blockbench 的 euler_zyx 绕元素 origin 旋转顶点。
  - UV 按**该贴图的 uv 空间**归一化；逐帧长条图的 v 还要再除帧数（烘出来落在
    [0, 1/帧数]，运行时加 frame/帧数 的偏移 —— 见 collect() 的注释）。
  - 手臂烘四组（classic/slim × 里层/外层），外层走 translucent。
"""
import base64
import copy
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, HERE)

import bake_npc_model as bn          # noqa: E402
import bb_anim as ba                 # noqa: E402
import bake_yiyi_knife as bk         # noqa: E402  复用 cube_quads / write_txt / verify_*

UNIT = 1.0 / 16.0
FACE_ORDER = bn.FACE_ORDER
ANIM_ROOT = os.environ.get('TRAIN_ANIM_ROOT') or os.path.join(os.path.dirname(ROOT), '模型动画')
MODELS = os.path.join(ANIM_ROOT, '一一圣刃', '最终模型')
OUT = os.path.join(ROOT, 'src', 'main', 'resources', 'assets', 'western_cowboy')

# 手臂四类 × 左右 = 8 个占位 RL（jar 内没有这些贴图，运行时换成玩家皮肤）。
# 只有「哪条胳膊 / 什么模型 / 里层还是外层」这三个信息，两个皮肤共用同一套。
ARM_RL = {
    ('right', 'classic'):       'western_cowboy:textures/entity/yiyi_arm_right_classic.png',
    ('right', 'classic_layer'): 'western_cowboy:textures/entity/yiyi_arm_right_classic_layer.png',
    ('right', 'slim'):          'western_cowboy:textures/entity/yiyi_arm_right_slim.png',
    ('right', 'slim_layer'):    'western_cowboy:textures/entity/yiyi_arm_right_slim_layer.png',
    ('left', 'classic'):        'western_cowboy:textures/entity/yiyi_arm_left_classic.png',
    ('left', 'classic_layer'):  'western_cowboy:textures/entity/yiyi_arm_left_classic_layer.png',
    ('left', 'slim'):           'western_cowboy:textures/entity/yiyi_arm_left_slim.png',
    ('left', 'slim_layer'):     'western_cowboy:textures/entity/yiyi_arm_left_slim_layer.png',
}

# 每个手臂元素在 64×64 皮肤里的 u0/v0（标准皮肤布局；模型里已核对）
ARM_UV0 = {
    ('Right Arm', 'inner'): (40, 16),
    ('Right Arm', 'outer'): (40, 32),
    ('Left Arm', 'inner'):  (32, 48),
    ('Left Arm', 'outer'):  (48, 48),
}

# 逐帧长条图的帧数（Blockbench 的 image_height/uv_height 对 2× 像素画会误判，
# 例如 Midas_sword_bluepurple 是 64×64 / uv 32 的**单帧** 2× 像素画）。
SKINS = {
    'yiyi_blade': dict(
        bb=os.path.join(MODELS, '一一刃.bbmodel'),
        title='一一刃（刀皮）',
        keep=('Right Arm', '一一刃'),
        weapon='一一刃',
        clips=[('yiyi_blade_draw', '拿出'),
               ('yiyi_blade_hold', '手持'),
               ('yiyi_blade_raise', '举刀'),
               ('yiyi_blade_raise_loop', '举刀持续'),
               ('yiyi_blade_lower', '落刀'),
               ('yiyi_blade_attack', '左键')],
        frames={0: 10},
        glow=(),
        # 运行时渲染器要读的长条贴图 → 导出文件名（textures/entity/）
        export=[(0, 'yiyi_blade_blade.png')],
    ),
    'yiyi_holy_blade': dict(
        bb=os.path.join(MODELS, '一一聖刃.bbmodel'.replace('聖', '圣')),
        title='一一圣刃（球棒皮）',
        keep=('Right Arm', 'Left Arm',
              'Midas_sword', 'MIdas_sword_fx',
              '表情A（动态 10 帧）', '表情B（动态 9 帧）'),
        weapon='Midas_sword',
        clips=[('yiyi_holy_blade_draw', '拿出球棒'),
               ('yiyi_holy_blade_idle', '待机'),
               ('yiyi_holy_blade_swing', '挥动球棒')],
        frames={0: 10, 1: 9, 3: 24},
        # 剑身贴图是 64×64 / uv 空间 32×32 的 2× 像素画（单帧），不是两帧
        scale={2: 2},
        glow=(0, 1, 3),
        export=[(2, 'yiyi_holy_blade_body.png'),
                (3, 'yiyi_holy_blade_fx.png'),
                (0, 'yiyi_holy_blade_face_a.png'),
                (1, 'yiyi_holy_blade_face_b.png')],
    ),
    # ── kg 左轮（主播枪皮，3.4.80）──────────────────────────────────────
    # 作者 2026-11-10 21:35 的 `k左轮g.bbmodel`：193 元素 / 17 组 / 3 段动画
    # （拿出 2.5s / 开枪 4.75s / 左键 7.75s；**待机段已删**，用户口径「就一直正常手持」，
    # 三段动画的结尾都落在同一个持枪姿势上，运行时用「拿出」的末帧当常态），
    # 「效果」轨道上已经按秒摆好 8 个音效节点（见 KG_CLIP_SOUNDS 注释），
    # 这里只烘骨架；音效由 KgRevolverClient 按同一张秒表播。
    'kg_revolver': dict(
        bb=os.path.join(ANIM_ROOT, 'k左轮g', 'k左轮g.bbmodel'),
        title='kg 左轮（枪皮）',
        # 枪 + 双手；头/身/腿是作者的参考骨架，一个顶点都不烘
        keep=('Right Arm', 'Left Arm',
              '枪', 'group', 'octagon4', 'group3', 'group2', 'octagon3',
              'octagon2', '子弹', 'muzzle'),
        weapon='枪',
        clips=[('kg_revolver_draw', '拿出'),
               ('kg_revolver_fire', '开枪'),
               ('kg_revolver_melee', '左键')],
        # 枪身贴图 256×256 / uv 空间 128×128 的 2× 像素画，单帧
        frames={}, scale={13: 2}, glow=(),
        # 作者在「左键」里给 Head / Left Leg（参考骨架，不在 keep 里）也打了关键帧
        drop=('Head', 'Left Leg'),
        export=[(13, 'kg_revolver_gun.png')],
    ),
    # ── 元旦限定左轮三套（赤焰跨年 / 瑞雪红灯 / 零点星河，3.5.3）──────────
    # 模型 = 用户 2026-12-23 完成的 `元旦枪/成稿/<名字>（元旦限定）.bbmodel`：
    # 沿用 `k左轮g.bbmodel` 的人物骨架与动作挂点（Right Arm → 枪），枪身换成本枪并缩到
    # 与原 K左轮G 同尺寸；三段动画：拿出 3.54167s / 开枪 4.70833s / 待机 4s。
    # 三套只有 1 号贴图（枪身）不同，动作与音效同表；音效由 NewYearRevolverAnim 按秒表播。
    **{
        key: dict(
            bb=os.path.join(ANIM_ROOT, '元旦枪', '成稿', name + '.bbmodel'),
            title=name + '（枪皮）',
            keep=('Right Arm', 'Left Arm',
                  '枪', 'group', 'octagon', 'octagon4', 'group3', 'group2', 'octagon3',
                  'octagon2', '子弹', 'muzzle',
                  'group4', 'group5', 'group6', 'group7'),
            weapon='枪',
            clips=[(key + '_draw', '拿出'),
                   (key + '_fire', '开枪'),
                   (key + '_idle', '待机')],
            frames={}, scale={1: 2, 2: 2}, glow=(),
            # 2 号贴图（子弹用）与 K左轮G 枪身贴图字节相同，复用同一个 jar 内文件。
            export=[(1, key + '_gun.png'), (2, 'kg_revolver_gun.png')],
        )
        for key, name in (
            ('newyear_crimson', '赤焰跨年（元旦限定）'),
            ('newyear_lantern', '瑞雪红灯（元旦限定）'),
            ('newyear_midnight', '零点星河（元旦限定）'),
        )
    },
    # ── K护手剑（球棒皮，3.4.85）────────────────────────────────────────
    # 用户 2026-11-11 的 `K剑.bbmodel`：17 元素（10 cube + 7 mesh）/ 13 组，
    # 剑 = 前一版 kg 配色的刺剑缩到 1/3（`swept-rapier-kg.bbmodel` 换骨架导入），
    # 5 段动画**首尾相接成一圈**（拿出→挥动1→挥动2→挥动3→挥动4→挥动1，末帧 == 下段首帧），
    # 运行时每段播完停在末帧（用户口径），所以衔接处不会跳。
    # 2026-11-11 作者重做动画：挥动2 改为 0.66667s，并新增挥动4（0.75s），共四段挥击。
    # `光` = 剑身侧面的 15×8 px 挥砍光面（scale 0→1→0），跟着 剑 走，一起烘。
    'kg_sword': dict(
        bb=os.path.join(os.path.dirname(os.path.dirname(MODELS)), 'kg剑', 'K剑.bbmodel'),
        title='K护手剑（球棒皮）',
        keep=('Right Arm', 'Left Arm', '剑',
              'HiltFurnishings', 'HiltBack', 'HiltFron', 'Hilt', '光'),
        weapon='剑',
        clips=[('kg_sword_draw', '拿出'),
               ('kg_sword_swing1', '挥动1'),
               ('kg_sword_swing2', '挥动2'),
               ('kg_sword_swing3', '挥动3'),
               ('kg_sword_swing4', '挥动4')],
        # 六张贴图都是 2×/4× 像素画（图片 = uv 空间 × 放大倍率），没有逐帧长条图
        frames={}, scale={13: 4, 14: 4, 15: 4, 16: 4, 17: 4, 18: 2},
        glow=(18,),
        export=[(13, 'kg_sword_hilt.png'),
                (14, 'kg_sword_guard_furnish.png'),
                (15, 'kg_sword_guard.png'),
                (16, 'kg_sword_back.png'),
                (17, 'kg_sword_blade.png'),
                (18, 'kg_sword_light.png')],
    ),
}


# ────────────────────────── 读取 ──────────────────────────
def load(path):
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


def walk_model(d, keep):
    """DFS：只保留 keep 里的组；被丢的组按「透明」透传，子级仍挂在最近的保留祖先上。"""
    groups_by_uuid = {g['uuid']: g for g in d['groups']}
    els_by_uuid = {e['uuid']: e for e in d['elements']}
    bones = []
    seen = {}

    def walk(items, parent):
        for it in items:
            if isinstance(it, str):
                assert it in els_by_uuid, 'outliner 未知元素 %s' % it
                if parent >= 0:
                    bones[parent]['elements'].append(it)
            else:
                g = groups_by_uuid.get(it.get('uuid'))
                assert g is not None, 'outliner 未知组 %s' % it.get('uuid')
                name = g.get('name')
                if name in keep:
                    assert name not in seen, '同名组重复：%s' % name
                    rot = g.get('rotation') or (0, 0, 0)
                    bid = len(bones)
                    seen[name] = bid
                    bones.append({'id': bid, 'parent': parent, 'name': name,
                                  'pivot_px': tuple(float(c) for c in g['origin']),
                                  'srot': tuple(float(c) for c in rot),
                                  'elements': []})
                    walk(it.get('children', []), bid)
                else:
                    walk(it.get('children', []), parent)

    walk(d['outliner'], -1)
    # DFS 顺序必须父先于子（bone_matrix 依赖）
    for b in bones:
        assert b['parent'] < b['id'], '骨骼 %s 的父级晚于它自己' % b['name']
    return bones, els_by_uuid


def anim_trackmap(d, bones, anim_name, drop=()):
    """→ ({(boneId, chan): [(t,(x,y,z),interp)] 已排序}, length, loop)。

    被裁掉的骨骼若有关键帧 → 直接报错（说明「不烘参考骨骼」的假设被破坏）。
    两种情况例外：
      * animator 键是 {@code "effects"}（Blockbench 的「效果」轨道，声音/粒子）——
        里面只有 {@code channel="sound"}，不产生骨骼通道，直接跳过；
      * 骨骼名在 skin 的 {@code drop} 白名单里（作者在参考骨头上顺手打了关键帧，
        但这些骨头不是武器的祖先，丢掉对画面零影响）。"""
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
        keys_in = av.get('keyframes') or []
        if ak == 'effects':
            bad = [k for k in keys_in if k.get('channel') != 'sound']
            assert not bad, '「效果」轨道里出现非声音关键帧：%s' % sorted(
                set(k.get('channel') for k in bad))
            continue
        g = by_uuid.get(ak)
        assert g is not None, 'animator 引用未知组 %s' % ak
        b = by_name.get(g.get('name'))
        if b is None:
            if keys_in and g.get('name') in drop:
                print('  [警告] 「%s」里骨骼「%s」有关键帧但被裁掉（drop 白名单）'
                      % (anim_name, g.get('name')))
                continue
            assert not keys_in, '被裁掉的骨骼「%s」在「%s」里有关键帧' % (g.get('name'), anim_name)
            continue
        chans = {}
        for kf in keys_in:
            chan = kf['channel']
            assert chan in ('rotation', 'position', 'scale'), '未知通道 %s' % chan
            dp = kf['data_points']
            assert len(dp) == 1, '多 data_point 未支持'
            # ★ data_points 的值在 bbmodel 里是**字符串**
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
                print('  [警告] 「%s」%s 末键 t=%.5f 超出长度 %.5f（Blockbench 控制点，保留）'
                      % (anim_name, b['name'], keys[-1][0], length))
            trackmap[(b['id'], {'rotation': 'rot', 'position': 'pos', 'scale': 'scale'}[chan])] = keys
    return trackmap, length, loop


# ────────────────────────── 元素 → 四边形 ──────────────────────────
def slim_arm_element(el, u0, v0, left):
    """同一条 4px 手臂缩到 3px 宽，并把 UV 矩形按标准 slim 布局重排。

    classic 布局（宽 16）：east 4px / north 4px / west 4px / south 4px；
    slim   布局（宽 14）：east 4px / north 3px / west 4px / south 3px —— 只把
    north/south 各收 1px，其它面平移。up/down 保持原镜像写法（矩形首尾反向）。"""
    assert el['box_uv'], '手臂不是 box_uv'
    slim = copy.deepcopy(el)
    if left:
        slim['from'] = [-7.5, 12.0, -2.0]
        slim['to'] = [-4.5, 24.0, 2.0]
    else:
        slim['from'] = [4.5, 12.0, -2.0]
        slim['to'] = [7.5, 24.0, 2.0]
    du, dv = u0, v0
    slim_uv = {
        'north': [du + 4, dv + 4, du + 7, dv + 16],
        'east': [du + 0, dv + 4, du + 4, dv + 16],
        'south': [du + 11, dv + 4, du + 14, dv + 16],
        'west': [du + 7, dv + 4, du + 11, dv + 16],
        'up': [du + 7, dv + 4, du + 4, dv + 0],
        'down': [du + 11, dv + 0, du + 7, dv + 4],
    }
    for face, uv in slim_uv.items():
        f = slim['faces'][face]
        assert not f.get('rotation'), '手臂面带 rotation，slim 改写未覆盖'
        f['uv'] = uv
    return slim


def inflate_element(el):
    """把 inflate 折进 from/to（Blockbench 允许负 inflate = 收缩；bk.cube_quads 只收 ≥0），
    并把 from/to 归一成 min/max。

    作者有两个盒子在 z 轴上是反的（from.z > to.z，Blockbench 双面渲染所以看不出来）；
    不归一的话 bk.cube_quads 出来的面绕序朝内，实机被背面剔除。
    """
    infl = el.get('inflate', 0)
    if isinstance(infl, (int, float)):
        ix = iy = iz = float(infl)
    else:
        ix, iy, iz = (float(c) for c in infl)
    lo = [min(el['from'][k], el['to'][k]) for k in range(3)]
    hi = [max(el['from'][k], el['to'][k]) for k in range(3)]
    e = dict(el)
    e['from'] = [lo[0] - ix, lo[1] - iy, lo[2] - iz]
    e['to'] = [hi[0] + ix, hi[1] + iy, hi[2] + iz]
    # 特效面片本来就是零厚度（y0 == y1），负 inflate 只会把它压成负的 → 夹回零厚度
    for k in range(3):
        if e['to'][k] < e['from'][k]:
            e['to'][k] = e['from'][k]
    e['inflate'] = 0
    return e


def tex_key(texs, tex):
    """贴图下标 → (名字, 像素尺寸, uv 空间)。

    作者把**同一张图**在 `textures[]` 里放了好几份（下标不同、字节相同）：
    一一圣刃的表情 A 同时是 0 / 4 / 10，表情 B 是 1 / 5 / 11，而 mesh 元素引用的是
    **10 / 11**。所以帧数/发光一律按这个键归并后再查表，用裸下标必然查空。

    ★ 3.4.85 起键里带上 uv 空间：K剑 里 12 号（残留自合并文件，未使用）和 17 号
    （剑身）同名 'texture'、像素同为 256×256，但 uv 空间一个 32 一个 64 ——
    只按 (名字, 尺寸) 归并会把两张不同的图判成「同名同尺寸但字节不一致」。
    """
    t = texs[tex]
    return (t['name'], t['dims'], tuple(t['uv']))


def tex_frames(skin, texs, tex):
    """贴图下标 → 帧数（逐帧长条图为 n>1；普通贴图 1）。按 {@link tex_key} 归并。"""
    key = tex_key(texs, tex)
    for idx, n in skin['frames'].items():
        if tex_key(texs, idx) == key:
            return n
    return 1


def tex_glow(skin, texs, tex):
    """贴图下标 → 是否走 cutout_fullbright。同样按 {@link tex_key} 归并。"""
    key = tex_key(texs, tex)
    return any(tex_key(texs, idx) == key for idx in skin['glow'])


def collect(el, skin, texs):
    """元素 → {texId: [quad]}，UV 按该贴图的 uv 空间归一化。

    ★ 逐帧长条图的 v 必须除 `uv_h × 帧数`：Blockbench 里 UV 坐标是 **uv 空间**的，
    而运行时只加 `frame/帧数` 的 v 偏移（{@link FrameTex#vOffset}）。只除 uv_h 的话
    每个面会横跨整条 10 / 24 帧的图 → 实机刀身/特效"完全错乱"（3.4.72 修）。
    """
    res = {}
    for _face, pts, tex in bk.cube_quads(inflate_element(el)):
        uw, vh = texs[tex]['uv']
        n = tex_frames(skin, texs, tex)
        res.setdefault(tex, []).append(
            tuple((x, y, z, u / uw, v / (vh * n)) for (x, y, z, u, v) in pts))
    return res


def mesh_quads_norm(el, skin, texs):
    """mesh 元素 → [quad]，u 除 uv_w、v 除 uv_h×帧数（逐帧长条图）。

    mesh 的 UV 是**整张图的像素坐标**（0..图片宽/高），所以 u/uv_w 与 v/(uv_h×n)
    正好落回 [0,1/n] —— 与 cube 元素同一套归一化口径。
    """
    out = []
    for _face, pts, tex, _tris in bn.mesh_quads(el):
        uw, vh = texs[tex]['uv']
        n = tex_frames(skin, texs, tex)
        out.append(tuple((x, y, z, u / uw, v / (vh * n)) for (x, y, z, u, v) in pts))
    return out


def build_quads(skin, bones, els_by_uuid, texs):
    """→ (quads[(gid,bone,tex,rl,(x,y,z,u,v)×4)], group_order[(gid,bone,rl,mode)], bbox_px)"""
    quads = []
    group_order = []

    def add_group(bone_id, rl, mode, faces):
        gid = len(group_order)
        group_order.append((gid, bone_id, rl, mode))
        for pts in faces:
            quads.append((gid, bone_id, rl, pts))

    for b in bones:
        els = [els_by_uuid[u] for u in b['elements']]
        if b['name'] in ('Right Arm', 'Left Arm'):
            side = 'right' if b['name'] == 'Right Arm' else 'left'
            inner = [e for e in els if e.get('name') == b['name']]
            outer = [e for e in els if e.get('name') == b['name'] + ' Layer']
            assert len(inner) == 1 and len(outer) == 1, \
                '%s 的元素意外：%s' % (b['name'], [e.get('name') for e in els])
            for kind, el in (('inner', inner[0]), ('outer', outer[0])):
                u0, v0 = ARM_UV0[(b['name'], kind)]
                tex = int(el['faces']['north']['texture'])
                base = collect(el, skin, texs)[tex]
                add_group(b['id'], ARM_RL[(side, 'classic' if kind == 'inner' else 'classic_layer')],
                          'cutout' if kind == 'inner' else 'translucent', base)
                slim = slim_arm_element(el, u0, v0, side == 'left')
                add_group(b['id'], ARM_RL[(side, 'slim' if kind == 'inner' else 'slim_layer')],
                          'cutout' if kind == 'inner' else 'translucent', collect(slim, skin, texs)[tex])
            continue

        by_tex = {}
        for el in els:
            if el.get('type') == 'mesh':
                # mesh 的贴图按面存在 faces[*]['texture']；bn.mesh_quads 按 sorted(face) 出，
                # 这里必须用同一个顺序配对
                keys = sorted(el['faces'])
                for q, k in zip(mesh_quads_norm(el, skin, texs), keys):
                    by_tex.setdefault(int(el['faces'][k]['texture']), []).append(q)
            else:
                for t, qs in collect(el, skin, texs).items():
                    by_tex.setdefault(t, []).extend(qs)

        for tex in sorted(by_tex):
            add_group(b['id'], texs[tex]['rl'],
                      'cutout_fullbright' if tex_glow(skin, texs, tex) else 'cutout', by_tex[tex])

    bbox = [float('inf')] * 3 + [float('-inf')] * 3
    for _g, _b, _t, q in quads:
        for (x, y, z, _u, _v) in q:
            for k in range(3):
                bbox[k] = min(bbox[k], (x, y, z)[k])
                bbox[k + 3] = max(bbox[k + 3], (x, y, z)[k])
    return quads, group_order, bbox


# ────────────────────────── main ──────────────────────────
def export_textures(skin, texs):
    """把运行时要读的长条贴图原字节导到 textures/entity/。"""
    tex_dir = os.path.join(OUT, 'textures', 'entity')
    os.makedirs(tex_dir, exist_ok=True)
    for idx, fname in skin['export']:
        p = os.path.join(tex_dir, fname)
        with open(p, 'wb') as f:
            f.write(texs[idx]['raw'])
        t = texs[idx]
        nf = skin['frames'].get(idx, 1)
        sc = skin.get('scale', {}).get(idx, 1)
        print('  贴图 → entity/%-30s %dx%d %.1fKB  %d 帧 ×%d 像素'
              % (fname, t['dims'][0], t['dims'][1], len(t['raw']) / 1024.0, nf, sc))
        # 自检：图片尺寸必须正好是 uv 空间 × 帧数 × 放大倍率
        assert t['dims'] == (t['uv'][0] * sc, t['uv'][1] * sc * nf), \
            '%s 尺寸 %s ≠ uv %s × 帧 %d × 放大 %d' % (fname, t['dims'], t['uv'], nf, sc)


def bake_skin(key, skin, report=False):
    print('=' * 78)
    print('%s  ←  %s' % (key, os.path.basename(skin['bb'])))
    d = load(skin['bb'])
    texs = texture_info(d)
    # 作者把同一张图在 textures[] 里放了 2~3 份（下标不同、字节相同），
    # 这里按 (名字, 尺寸, uv) 归并到同一个导出 RL，别让渲染器去找不存在的 unused_*.png。
    exported = dict(skin['export'])
    rl_by_key = {}
    for idx, fname in exported.items():
        rl_by_key[tex_key(texs, idx)] = 'western_cowboy:textures/entity/%s' % fname
    for idx, t in texs.items():
        rl = rl_by_key.get(tex_key(texs, idx))
        if rl is not None and idx not in exported:
            src = texs[[i for i in exported
                        if tex_key(texs, i) == tex_key(texs, idx)][0]]
            assert src['raw'] == t['raw'], '同名同尺寸贴图字节不一致：%s' % t['name']
        t['rl'] = rl or 'western_cowboy:textures/entity/unused_%s_%d.png' % (key, idx)
    bones, els_by_uuid = walk_model(d, set(skin['keep']))
    print('  源：%d 组 / %d 元素 / %d 贴图；保留骨骼 %s'
          % (len(d['groups']), len(d['elements']), len(d['textures']),
             ' → '.join('%s(pivot=%s)' % (b['name'], b['pivot_px']) for b in bones)))
    for b in bones:
        if any(abs(c) > 1e-9 for c in b['srot']):
            print('    静态旋转 # srot %d（%s）= %s' % (b['id'], b['name'], b['srot']))

    export_textures(skin, texs)

    base_quads, group_order, base_bbox = build_quads(skin, bones, els_by_uuid, texs)
    print('  几何：%d 组 / %d 面；bounds px=%s'
          % (len(group_order), len(base_quads), [round(v, 2) for v in base_bbox]))
    for gid, bid, rl, mode in group_order:
        n = sum(1 for q in base_quads if q[0] == gid)
        print('    gid %d  bone %d  %-44s %-18s %4d 面'
              % (gid, bid, rl.split('textures/')[-1], mode, n))

    worst = 0.0
    for name, anim in skin['clips']:
        bs = copy.deepcopy(bones)
        trackmap, length, loop = anim_trackmap(d, bs, anim, set(skin.get('drop', ())))
        path = os.path.join(OUT, name + '.txt')
        lines, size = bk.write_txt(
            path, '%s %s（baked from %s by tools/bake_yiyi_blade_skins.py）'
            % (skin['title'], anim, os.path.basename(skin['bb'])),
            bs, base_quads, group_order, trackmap, length, loop, base_bbox)
        nb, ntr, ng, nq = bk.verify_roundtrip(path, bs, base_quads, group_order,
                                              trackmap, length, loop)
        ab = bk.verify_ab(path, bones, trackmap, length, loop)
        worst = max(worst, ab)
        print('    %-32s %-8s len=%-8.5f %-4s 骨%d 轨%d 组%d 面%4d %6.1fKB A/B=%.1e'
              % (name + '.txt', anim, length, loop, nb, ntr, ng, nq, size / 1024.0, ab))
        if report:
            for k in sorted(trackmap):
                print('        track bone=%d chan=%-5s keys=%d' % (k[0], k[1], len(trackmap[k])))
    print('  A/B 最差 %.2e' % worst)


def main():
    report = '--report' in sys.argv
    only = [a for a in sys.argv[1:] if not a.startswith('--')]
    for key, skin in SKINS.items():
        if only and key not in only:
            continue
        bake_skin(key, skin, report)


if __name__ == '__main__':
    main()
