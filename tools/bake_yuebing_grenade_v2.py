#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""玥饼手雷 v2（作者 2026-11-11 重制模型）→ mod 静态资源烘焙（3.4.89）。

输入：../模型动画/玥饼/玥饼手雷.bbmodel
      format_version 5.0 / free；96 组 / 225 元素（126 mesh + 99 cube）/ 17 贴图
      ★ 与旧版（自己画的 17 组小模型）**没有任何共用几何**，旧产物全部作废。

输出（src/main/resources/assets/western_cowboy/）：
  yuebing_grenade_hold.txt          源「手持」      len 0        loop  右臂 + 月饼 + 1 份碎片
  yuebing_grenade_charge_start.txt  源「蓄力开始」  len 0.66667  once  同上
  yuebing_grenade_charge_loop.txt   源「蓄力持续」  len 1        loop  同上
  yuebing_grenade_throw.txt         源「扔出」      len 0.5      once  同上
  yuebing_grenade_fly.txt           源「空中飞行」  len 3        loop  月饼 + 1 份碎片，归零
  yuebing_grenade_boom.txt          源「爆炸」      len 1.875    once  月饼 + 8 份碎片 + 兔子 + 奶娃，归零
  textures/entity/yuebing_grenade_body.png   贴图 12「玥」 256×256（uv 128 = 2× 像素画）
  textures/entity/yuebing_grenade_bunny.png  贴图 15 bunnywhite 32×32
  textures/entity/yuebing_grenade_naiwa.png  贴图 16 naiwa 128×128

口径（＝一一刃 / 一一圣刃 / kg 左轮 / K剑 同一套「自定义手持皮肤」机制）：
  - 手部四段（手持 / 蓄力开始 / 蓄力持续 / 扔出）**带作者的右臂**：第一人称由
    YiyiKnifeRenderer 整具画出、手臂贴图运行时换成玩家皮肤；第三人称由手臂 mixin
    摆原版 PlayerModel 的右手 + ItemInHandLayer 只画 `月饼` 子树。左臂作者没做动画、
    也不参与持雷，直接不烘。
  - 手臂元素在作者模型里是**自定义 UV**，运行时贴的是玩家皮肤 → 这里整条重建：
    几何用标准玩家皮肤尺寸（classic 4px / slim 3px），UV 用 64×64 标准皮肤布局，
    内外两层各烘 classic/slim 两套 = 4 组占位 RL（yiyi_arm_right_*）。
  - 空中飞行 / 爆炸：与上一版同构 —— 只留月饼相关几何，整体平移 (0,16,−25) 把饼心
    归到原点（骨骼链是刚体平移，作者写的 rot/pos/scale 一个字不改）。
  - 爆炸里的 `奶娃` / `兔子` 是**子组打散后挂到骨上**：作者的 71 / 6 个子组都没有
    静态旋转和关键帧，几何是模型绝对坐标，父级只有 奶娃/兔子 自己的 pos/rot/scale，
    打散后逐顶点一致。
  - `月饼2`（爆炸用参考副本，scale 恒 0）所有阶段都不写。

用法：python -I tools/bake_yuebing_grenade_v2.py [--report] [--icon]
"""
import copy
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, HERE)

import bake_npc_model as bn              # noqa: E402
import bb_anim as ba                     # noqa: E402
import bake_yiyi_knife as bk             # noqa: E402
import bake_yiyi_blade_skins as bsk      # noqa: E402

UNIT = 1.0 / 16.0
BB = os.path.join(os.path.dirname(ROOT), '模型动画', '玥饼', '玥饼手雷.bbmodel')
OUT = os.path.join(ROOT, 'src', 'main', 'resources', 'assets', 'western_cowboy')

TEX_BODY, TEX_BUNNY, TEX_NAIWA = 12, 15, 16

FRAG_ONE = '月饼爆炸碎片'
FRAG_ALL = [FRAG_ONE] + ['月饼爆炸碎片%d' % i for i in range(2, 9)]
HELPER = '月饼2'

HAND_KEEP = ('Right Arm', '月饼', FRAG_ONE)
FLY_KEEP = ('月饼', FRAG_ONE)
BOOM_KEEP = ('月饼',) + tuple(FRAG_ALL) + ('奶娃', '兔子')
HAND_DROP = ('兔子', '奶娃')
FLY_DROP = ('兔子', '奶娃')
BOOM_DROP = (HELPER,)
# 被裁掉的子树整棵丢掉。★ 与 bake_yiyi_blade_skins.walk_model 的区别：
#   那边的「透传」是给「作者参考骨架」用的（丢掉头/身/腿，但它们的子元素本来就该丢）；
#   这里 奶娃/兔子 挂在 **保留下来的 月饼** 下面，若不整棵剪掉，它们的几百个元素会
#   被挂到 月饼 骨上 → 手部/飞行模型里跑出一整只奶娃（1764 面）。
HAND_PRUNE = ('兔子', '奶娃', HELPER) + tuple(FRAG_ALL[1:])
FLY_PRUNE = ('兔子', '奶娃', HELPER) + tuple(FRAG_ALL[1:])
BOOM_PRUNE = (HELPER,)

SHIFT = (0.0, 16.0, -25.0)

SKIN = dict(
    title='玥饼手雷 v2',
    frames={},
    # 贴图 12 是 256×256 / uv 空间 128 的 2× 像素画；15/16 图片 = uv 空间
    scale={TEX_BODY: 2},
    glow=(),
    export=[(TEX_BODY, 'yuebing_grenade_body.png'),
            (TEX_BUNNY, 'yuebing_grenade_bunny.png'),
            (TEX_NAIWA, 'yuebing_grenade_naiwa.png')],
)

# (输出名, 源动画名, keep, drop, prune, 归零)
JOBS = [
    ('yuebing_grenade_hold', '手持', HAND_KEEP, HAND_DROP, HAND_PRUNE, None),
    ('yuebing_grenade_charge_start', '蓄力开始', HAND_KEEP, HAND_DROP, HAND_PRUNE, None),
    ('yuebing_grenade_charge_loop', '蓄力持续', HAND_KEEP, HAND_DROP, HAND_PRUNE, None),
    ('yuebing_grenade_throw', '扔出', HAND_KEEP, HAND_DROP, HAND_PRUNE, None),
    ('yuebing_grenade_fly', '空中飞行', FLY_KEEP, FLY_DROP, FLY_PRUNE, SHIFT),
    ('yuebing_grenade_boom', '爆炸', BOOM_KEEP, BOOM_DROP, BOOM_PRUNE, SHIFT),
]

# ────────────────────────── 标准玩家皮肤手臂 ──────────────────────────
# 作者的手臂元素是自定义 UV（贴图 12 的 21..31 列），运行时贴的是玩家皮肤，
# 所以这里**不读作者元素**，直接按原版 64×64 皮肤布局重建几何 + UV。
ARM_UV0 = {
    'classic': (40, 16), 'classic_layer': (40, 32),
    'slim': (40, 16), 'slim_layer': (40, 32),
}


def std_arm_element(kind, variant):
    """右臂元素（标准皮肤）。classic 4px / slim 3px；外层 inflate 0.25。"""
    if variant == 'classic':
        x0, x1 = 4.0, 8.0
    else:
        x0, x1 = 4.5, 7.5
    du, dv = ARM_UV0[variant]
    if variant == 'classic':
        uv = {'east': [du + 0, dv + 4, du + 4, dv + 16],
              'north': [du + 4, dv + 4, du + 8, dv + 16],
              'west': [du + 8, dv + 4, du + 12, dv + 16],
              'south': [du + 12, dv + 4, du + 16, dv + 16],
              'up': [du + 8, dv + 4, du + 4, dv + 0],
              'down': [du + 12, dv + 0, du + 8, dv + 4]}
    else:
        uv = {'east': [du + 0, dv + 4, du + 4, dv + 16],
              'north': [du + 4, dv + 4, du + 7, dv + 16],
              'west': [du + 7, dv + 4, du + 11, dv + 16],
              'south': [du + 11, dv + 4, du + 14, dv + 16],
              'up': [du + 7, dv + 4, du + 4, dv + 0],
              'down': [du + 11, dv + 0, du + 7, dv + 4]}
    return {'name': 'Right Arm' + (' Layer' if kind == 'outer' else ''),
            'from': [x0, 12.0, -2.0], 'to': [x1, 24.0, 2.0],
            'origin': [0.0, 0.0, 0.0], 'rotation': None, 'box_uv': True,
            'inflate': 0.25 if kind == 'outer' else 0.0,
            # texture 不能缺：bk.cube_quads 把 texture=None 当「该面不画」（作者清空贴图的做法）
            'faces': {f: dict(uv=uv[f], texture=TEX_BODY) for f in uv}}


def collect_arm(el):
    """标准皮肤 UV 的归一化：除 **64**（皮肤贴图边长），不是作者的 uv 空间 128。"""
    out = []
    for _face, pts, _tex in bk.cube_quads(bsk.inflate_element(el)):
        out.append(tuple((x, y, z, u / 64.0, v / 64.0) for (x, y, z, u, v) in pts))
    return out


def build_quads(bones, els_by_uuid, texs):
    """→ (quads[(gid,bone,tex_rl,q)], group_order[(gid,bone,rl,mode)], bbox_px)"""
    quads = []
    group_order = []

    def add_group(bone_id, rl, mode, faces):
        gid = len(group_order)
        group_order.append((gid, bone_id, rl, mode))
        for pts in faces:
            quads.append((gid, bone_id, rl, pts))

    for b in bones:
        els = [els_by_uuid[u] for u in b['elements']]
        if b['name'] == 'Right Arm':
            for kind in ('inner', 'outer'):
                for variant in ('classic', 'slim'):
                    key = variant + ('_layer' if kind == 'outer' else '')
                    add_group(b['id'], bsk.ARM_RL[('right', key)],
                              'cutout' if kind == 'inner' else 'translucent',
                              collect_arm(std_arm_element(kind, variant)))
            continue

        by_tex = {}
        for el in els:
            if el.get('type') == 'mesh':
                keys = sorted(el['faces'])
                for q, k in zip(bsk.mesh_quads_norm(el, SKIN, texs), keys):
                    by_tex.setdefault(int(el['faces'][k]['texture']), []).append(q)
            else:
                for t, qs in bsk.collect(el, SKIN, texs).items():
                    by_tex.setdefault(t, []).extend(qs)

        for tex in sorted(by_tex):
            add_group(b['id'], texs[tex]['rl'],
                      'cutout_fullbright' if bsk.tex_glow(SKIN, texs, tex) else 'cutout',
                      by_tex[tex])

    bbox = [float('inf')] * 3 + [float('-inf')] * 3
    for _g, _b, _t, q in quads:
        for (x, y, z, _u, _v) in q:
            for k in range(3):
                bbox[k] = min(bbox[k], (x, y, z)[k])
                bbox[k + 3] = max(bbox[k + 3], (x, y, z)[k])
    return quads, group_order, bbox


# ────────────────────────── 归零 / 文本 / 校验 ──────────────────────────
def walk_model(d, keep, prune):
    """DFS：只保留 keep 里的组；prune 里的组**整棵子树**丢掉；
    其余（奶娃的 71 个子组 / 兔子的 6 个）把元素透传给最近的保留祖先。"""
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
                elif name in prune:
                    continue
                else:
                    walk(it.get('children', []), parent)

    walk(d['outliner'], -1)
    for b in bones:
        assert b['parent'] < b['id'], '骨骼 %s 的父级晚于它自己' % b['name']
    return bones, els_by_uuid


def recenter(bones, quads, c):
    """整体平移 −c（pivot 与顶点同时减）→ 刚体归零。"""
    for b in bones:
        b['pivot_px'] = (b['pivot_px'][0] - c[0], b['pivot_px'][1] - c[1],
                         b['pivot_px'][2] - c[2])
    out = []
    for gid, bid, rl, q in quads:
        out.append((gid, bid, rl,
                    tuple((x - c[0], y - c[1], z - c[2], u, v) for (x, y, z, u, v) in q)))
    return out


def verify_ab(path, src_bones, src_trackmap, length, loop, shift, watch):
    """A/B 门：源 .bbmodel（bake_npc_model 求值）↔ 写出的 txt（preview 求值）。

    源侧未归零，txt 侧归零 → 期望 W_txt = T(−c)·W_src·T(c)。
    """
    import preview_npc_model as pv
    c_px = shift or (0.0, 0.0, 0.0)
    c = tuple(v * UNIT for v in c_px)
    src_tracks = {k: ba.Track(v, loop_neighbor=(loop == 'loop'), bid=k[0], chan=k[1])
                  for k, v in src_trackmap.items()}
    _b, (_len, _loop), pbones, ptracks, _parts, _groups, _quads = pv.parse_txt(path)
    pv_tracks = {k: ba.Track(v, loop_neighbor=(_loop == 'loop'), bid=k[0], chan=k[1])
                 for k, v in ptracks.items()}
    times = [0.0] if length <= 0 else [length * i / 23.0 for i in range(24)]
    worst = 0.0
    for t in times:
        # ★ 必须用 bk.src_mats：它会按 # srot 与轨道逐轴相加（bn.bone_matrices_at 不认 srot，
        #   兔子有 rot=(0,−180,0) → 用错求值器 A/B 会假报 8.7 的偏差）
        ws = bk.src_mats(src_bones, src_tracks, t)
        wt = pv.bone_mats(pbones, pv_tracks, t)
        for bid in watch:
            e = bn.mat_mul(bn.mat_mul(bn.mat_translate(-c[0], -c[1], -c[2]), ws[bid]),
                           bn.mat_translate(c[0], c[1], c[2]))
            for k in range(16):
                worst = max(worst, abs(e[k] - wt[bid][k]))
    assert worst < 1e-4, 'A/B 偏差过大：%.6g（%s）' % (worst, path)
    return worst


# ────────────────────────── 物品图标 ──────────────────────────
ICON_CAM = (0.18, 0.156, -0.24)
ICON_SRC = 'yuebing_grenade_fly.txt'


def make_icon():
    """从 fly 的 t=0 姿态渲染 128² → 4×4 box → 32×32 RGBA。"""
    import preview_npc_model as pv
    pv.ICON = True
    pv.BPP = 4
    path = os.path.join(OUT, ICON_SRC)
    _b, (length, loop), bones, tracks, parts, groups, quads = pv.parse_txt(path)
    tt = {k: ba.Track(v, loop_neighbor=(loop == 'loop'), bid=k[0], chan=k[1])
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
    dst = os.path.join(ROOT, 'src', 'main', 'resources', 'assets', 'starrailexpress',
                       'textures', 'item', 'grenade', 'yuebing.png')
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    pv.png_write_rgba(dst, N, N, bytes(out))
    opaque = sum(1 for i in range(N * N) if out[i * 4 + 3] > 0)
    print('  图标 → %s（%d×%d，不透明 %d px / %.0f%%）'
          % (dst, N, N, opaque, 100.0 * opaque / (N * N)))


# ────────────────────────── main ──────────────────────────
def main():
    report = '--report' in sys.argv
    d = bsk.load(BB)
    texs = bsk.texture_info(d)
    for idx in (TEX_BODY, TEX_BUNNY, TEX_NAIWA):
        assert idx in texs, '缺贴图 %d' % idx

    print('源：%d 组 / %d 元素 / %d 贴图' % (len(d['groups']), len(d['elements']), len(d['textures'])))
    bsk.export_textures(SKIN, texs)

    # 导出贴图按 (名字, 尺寸, uv) 归并到导出 RL；其余给个占位名（本模型里没有）
    exported = dict(SKIN['export'])
    rl_by_key = {bsk.tex_key(texs, i): 'western_cowboy:textures/entity/%s' % f
                 for i, f in exported.items()}
    for idx, t in texs.items():
        t['rl'] = rl_by_key.get(bsk.tex_key(texs, idx)) \
            or 'western_cowboy:textures/entity/unused_yuebing_%d.png' % idx

    worst = 0.0
    for out_name, anim, keep, drop, prune, shift in JOBS:
        bones, els_by_uuid = walk_model(d, set(keep), set(prune))
        src_bones = copy.deepcopy(bones)
        trackmap, length, loop = bsk.anim_trackmap(d, bones, anim, set(drop))
        quads, group_order, bbox = build_quads(bones, els_by_uuid, texs)
        if shift:
            quads = recenter(bones, quads, shift)
            bbox = [bbox[0] - shift[0], bbox[1] - shift[1], bbox[2] - shift[2],
                    bbox[3] - shift[0], bbox[4] - shift[1], bbox[5] - shift[2]]
        path = os.path.join(OUT, out_name + '.txt')
        title = ('玥饼手雷 v2 %s（baked from 模型动画/玥饼/玥饼手雷.bbmodel '
                 'by tools/bake_yuebing_grenade_v2.py）' % anim)
        lines, size = bk.write_txt(path, title, bones, quads, group_order,
                                   trackmap, length, loop, bbox)
        nb, ntr, ng, nq = bk.verify_roundtrip(path, bones, quads, group_order,
                                              trackmap, length, loop)
        by_name = {b['name']: b['id'] for b in src_bones}
        watch = [by_name[n] for n in keep]
        ab = verify_ab(path, src_bones, trackmap, length, loop, shift, watch)
        worst = max(worst, ab)
        print('  %-32s %-8s len=%-8.5f %-4s 骨%2d 轨%2d 组%2d 面%4d %6.1fKB A/B=%.1e  %s'
              % (out_name + '.txt', anim, length, loop, nb, ntr, ng, nq, size / 1024.0,
                 ab, '归零%s' % (shift,) if shift else ''))
        if report:
            cx = [(bbox[0] + bbox[3]) / 2, (bbox[1] + bbox[4]) / 2, (bbox[2] + bbox[5]) / 2]
            print('      bounds px=%s center=%s' % ([round(v, 2) for v in bbox],
                                                    [round(v, 2) for v in cx]))

    print('  A/B 最差 %.2e' % worst)
    if '--icon' in sys.argv:
        make_icon()


if __name__ == '__main__':
    main()
