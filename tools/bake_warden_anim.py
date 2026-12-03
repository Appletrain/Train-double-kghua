#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""坚守者 3.3.4：出场/攻击动画 + 手持手臂模型烘焙。

输入（../npc模型动画/）：
  - 坚守者出场.bbmodel     5s 共鸣传送出场（一次），8 骨 / 12 cube / 贴图 0（steve.png 64×64）
  - 坚守者手臂攻击.bbmodel  0.54167s 右键攻击（一次），只有两条手臂的 rot x 0→127.5→0
  - 坚守者手臂位置.bbmodel  java_block 手持模型（17 elements、逐面 UV、display 变换、64×64 贴图）

输出（src/main/resources/assets/western_cowboy/）：
  - npc_emerge.txt       宽体型（Steve/4px 臂）
  - npc_emerge_slim.txt  Alex 体型（3px 臂 + 细臂 box-UV；不是 Alex 皮肤）
  - npc_attack.txt       只含骨骼+轨道的攻击动画（无面/组）
  - textures/entity/warden_player.png   出场模型内嵌贴图（运行时实际用玩家皮肤，仅作资源完整性占位）
  - models/item/warden_arm.json         3D 手持模型（elements + display + texture_size）
  - textures/item/warden_arm.png        64×64 手臂贴图（原字节）

细臂 UV（标准 box UV，texOffs 与原版 PlayerModel 一致）：
  右臂 (40,16)/(40,32)，左臂 (32,48)/(48,48)；dx=3, dy=12, dz=4。
  公式与 bake_npc_model.face_quads 的箱式 UV 映射同源（north/east/south/west/up/down）。

用法：python tools/bake_warden_anim.py [--report]
"""
import base64
import copy
import json
import os
import struct
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
SRC_ANIM = os.path.join(os.path.dirname(ROOT), 'npc模型动画')
OUT = os.path.join(ROOT, 'src', 'main', 'resources', 'assets', 'western_cowboy')

sys.path.insert(0, HERE)
import bake_npc_model as bn          # face_quads / 矩阵 / png_dims
import bb_anim as ba                 # Blockbench-exact 通道求值

UNIT = 1.0 / 16.0
TEX_RL = 'western_cowboy:textures/entity/warden_player.png'
TEX_FILE = 'warden_player.png'
FACE_ORDER = bn.FACE_ORDER
KNOWN_INTERP = bn.KNOWN_INTERP


# ────────────────────────── 读取 / 骨骼树 ──────────────────────────
def load(name):
    path = os.path.join(SRC_ANIM, name)
    with open(path, encoding='utf-8') as f:
        d = json.load(f)
    assert str(d.get('meta', {}).get('format_version', '')).startswith('5.'), '格式版本意外：%s' % name
    return d


def texture_info(d):
    texs = {}
    for t in d['textures']:
        tid = int(t['id'])
        src = t.get('source', '')
        assert src.startswith('data:image/png;base64,'), '贴图 %s 非内嵌 PNG' % tid
        b64 = src.split(',', 1)[1]
        raw = base64.b64decode(b64 + '=' * (-len(b64) % 4))
        dims = bn.png_dims(raw)
        texs[tid] = {'name': t.get('name'), 'raw': raw, 'dims': dims,
                     'uv': (int(t['uv_width']), int(t['uv_height']))}
    return texs


def walk_model(d):
    """outliner DFS → bones（父先于子，id=DFS 序）+ 元素表。"""
    groups_by_uuid = {g['uuid']: g for g in d['groups']}
    els_by_uuid = {e['uuid']: e for e in d['elements']}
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
                bid = len(bones)
                assert g.get('rotation') in (None, [0, 0, 0]), '骨骼静态旋转未支持：%s' % g.get('name')
                bones.append({'id': bid, 'uuid': g['uuid'], 'parent': parent, 'name': g.get('name'),
                              'pivot_px': tuple(float(c) for c in g['origin']), 'elements': []})
                walk(it.get('children', []), bid)

    walk(d['outliner'], -1)
    assert seen == set(els_by_uuid), '元素挂载不全'
    assert len(bones) == len(d['groups']), '骨骼数意外'
    for b in bones:
        assert b['pivot_px'][2] == 0.0 or True
    return bones, els_by_uuid


def bone_tracks(d, bones):
    """animators → {(boneId, chan): keys}，keys=[(t,(x,y,z),interp)] 文件序。"""
    anims = d.get('animations', [])
    assert len(anims) == 1, '动画数意外：%d' % len(anims)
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
        for kf in av.get('keyframes', []):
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
                '关键帧越界：%s %s length=%s' % (av.get('name'), chan, length)
            trackmap[(b['id'], name)] = keys
    return trackmap, length, loop


# ────────────────────────── 元素 → 四边形 ──────────────────────────
def box_uv_rects(u, v, dx, dy, dz):
    """标准箱式 UV（与 bn.face_quads 的映射同源；uv 单位=px）。"""
    return {
        'east':  [u, v + dz, u + dz, v + dz + dy],
        'north': [u + dz, v + dz, u + dz + dx, v + dz + dy],
        'west':  [u + dz + dx, v + dz, u + 2 * dz + dx, v + dz + dy],
        'south': [u + 2 * dz + dx, v + dz, u + 2 * dz + 2 * dx, v + dz + dy],
        'up':    [u + dz, v, u + dz + dx, v + dz],
        'down':  [u + dz + dx, v, u + dz + 2 * dx, v + dz],
    }


SLIM_ARMS = {
    # 名称: (x0, x1, texOffs)
    'Right Arm':       (4.0, 7.0, (40, 16)),
    'Right Arm Layer': (4.0, 7.0, (40, 32)),
    'Left Arm':        (-7.0, -4.0, (32, 48)),
    'Left Arm Layer':  (-7.0, -4.0, (48, 48)),
}


def slim_element(el):
    """复制元素并把手臂改成 3px 细臂 + 细臂 box-UV。"""
    x0, x1, (u, v) = SLIM_ARMS[el['name']]
    e = copy.deepcopy(el)
    e['from'][0] = x0
    e['to'][0] = x1
    rects = box_uv_rects(u, v, dx=3, dy=12, dz=4)
    for face in FACE_ORDER:
        assert face in e['faces'], '%s 缺 %s 面' % (el['name'], face)
        e['faces'][face]['uv'] = rects[face]
    return e


def build_quads(d, bones, els_by_uuid, texs, slim=False):
    """→ (quads[(gid,bone,tex,(x,y,z,u,v)×4)], group_order[(gid,bone,tex)], rest_bbox_px)"""
    quads = []
    group_order = []
    group_index = {}
    for b in bones:
        for el_uuid in b['elements']:
            el = els_by_uuid[el_uuid]
            assert el.get('export', True), '元素 export=False：%s' % el.get('name')
            assert el.get('type') == 'cube', '出场/攻击模型只支持 cube：%s' % el.get('type')
            if slim and el.get('name') in SLIM_ARMS:
                el = slim_element(el)
            for name, pts, tex in bn.face_quads(el):
                key = (b['id'], tex)
                if key not in group_index:
                    group_index[key] = len(group_order)
                    group_order.append((len(group_order), b['id'], tex))
                gid = group_index[key]
                uw, vh = texs[tex]['uv']
                npts = tuple((x, y, z, uu / uw, vv / vh) for (x, y, z, uu, vv) in pts)
                quads.append((gid, b['id'], tex, npts))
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
             '# 坐标：模型原生空间（y 向上、正面 −z）、x/z 轴心居中、脚底 y=0；单位=格（px÷16）',
             '# bounds %.6f %.6f %.6f %.6f %.6f %.6f' % rb,
             '# anim %.6f %s' % (length, loop),
             '# units rot=deg pos=px scale=1 time=s bone=blk']
    for b in bones:
        lines.append('# bone %d %d %.6f %.6f %.6f %s' % (
            b['id'], b['parent'], *(c * UNIT for c in b['pivot_px']), bone_name(b['name'])))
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
    print('已写入 %s（%d 行 / %.1f KB）' % (path, len(lines), os.path.getsize(path) / 1024.0))
    return rb


def write_attack_txt(path, bones, trackmap, length, bbox_px):
    rb = tuple(c * UNIT for c in bbox_px)
    lines = ['# 坚守者手臂攻击（baked from npc模型动画/坚守者手臂攻击.bbmodel）',
             '# 只含骨骼+轨道：运行时只取 Right_Arm/Left_Arm 的 rot.x，套在原版 PlayerModel 两臂上',
             '# bounds %.6f %.6f %.6f %.6f %.6f %.6f' % rb,
             '# anim %.6f once' % length,
             '# units rot=deg pos=px scale=1 time=s bone=blk']
    for b in bones:
        lines.append('# bone %d %d %.6f %.6f %.6f %s' % (
            b['id'], b['parent'], *(c * UNIT for c in b['pivot_px']), bone_name(b['name'])))
    for (bid, chan), keys in sorted(trackmap.items()):
        parts = ['# track %d %s %d' % (bid, chan, len(keys))]
        for t, v, ip in keys:
            parts.append('%.6f %.6f %.6f %.6f %s' % (t, v[0], v[1], v[2], ip))
        lines.append(' '.join(parts))
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, 'w', encoding='utf-8', newline='\n') as f:
        f.write('\n'.join(lines) + '\n')
    print('已写入 %s（%d 行 / %.1f KB）' % (path, len(lines), os.path.getsize(path) / 1024.0))


# ────────────────────────── 手持手臂 → 物品模型 ──────────────────────────
def write_arm_item(d, texs):
    assert d.get('meta', {}).get('model_format') == 'java_block', '手臂位置模型不是 java_block'
    assert set(texs) == {0}, '手臂贴图集意外：%s' % sorted(texs)
    # 贴图原字节
    tex_dir = os.path.join(OUT, 'textures', 'item')
    os.makedirs(tex_dir, exist_ok=True)
    tex_path = os.path.join(tex_dir, 'warden_arm.png')
    with open(tex_path, 'wb') as f:
        f.write(texs[0]['raw'])
    print('已写入 %s（%s %dx%d %.1fKB）' % (tex_path, texs[0]['name'], *texs[0]['dims'],
                                          len(texs[0]['raw']) / 1024.0))

    # Blockbench java_block 的 face.uv 单位是贴图像素；Minecraft 模型 JSON 的 uv 恒为 0..16。
    # 64×64 贴图必须 ×16/64=0.25，否则 uv>16 会采样到贴图外的乱码区域。
    tex_w = max(1, int(texs[0]['uv'][0]))
    tex_h = max(1, int(texs[0]['uv'][1]))
    su = 16.0 / tex_w
    sv = 16.0 / tex_h
    print('手臂 UV 归一化：%dx%d → ×(%.4f, %.4f)' % (tex_w, tex_h, su, sv))

    elements = []
    for el in d['elements']:
        assert el.get('type') == 'cube', '手臂元素类型意外：%s' % el.get('type')
        out = {'from': list(el['from']), 'to': list(el['to'])}
        if el.get('rotation') and any(abs(float(c)) > 1e-9 for c in el['rotation']):
            out['rotation'] = dict(angle=el['rotation']['angle'], axis=el['rotation']['axis'],
                                   origin=el['rotation'].get('origin', [8, 8, 8]))
        if 'shade' in el:
            out['shade'] = el['shade']
        faces = {}
        for face in FACE_ORDER:
            f = el['faces'].get(face)
            if not f or 'uv' not in f:
                continue
            u0, v0, u1, v1 = (float(c) for c in f['uv'])
            faces[face] = {'uv': [u0 * su, v0 * sv, u1 * su, v1 * sv], 'texture': '#0'}
            if 'rotation' in f:
                faces[face]['rotation'] = f['rotation']
            if 'tintindex' in f:
                faces[face]['tintindex'] = f['tintindex']
            if 'cullface' in f:
                faces[face]['cullface'] = f['cullface']
        out['faces'] = faces
        elements.append(out)

    display = {}
    for k, v in (d.get('display') or {}).items():
        item = {}
        for key in ('rotation', 'translation', 'scale'):
            if key in v:
                item[key] = [float(c) for c in v[key]]
        display[k] = item

    model = {
        'credit': 'Western Cowboy warden arm (Blockbench java_block export, 2026-10-19)',
        'parent': 'block/block',
        'ambientocclusion': bool(d.get('ambientocclusion', False)),
        'texture_size': [int(texs[0]['uv'][0]), int(texs[0]['uv'][1])],
        'textures': {
            '0': 'western_cowboy:item/warden_arm',
            'particle': 'western_cowboy:item/warden_arm',
        },
        'elements': elements,
        'display': display,
    }
    path = os.path.join(OUT, 'models', 'item', 'warden_arm.json')
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, 'w', encoding='utf-8', newline='\n') as f:
        json.dump(model, f, ensure_ascii=False, indent=2)
        f.write('\n')
    print('已写入 %s（%d elements / %d display 项）' % (path, len(elements), len(display)))


# ────────────────────────── 主流程 ──────────────────────────
def main():
    report = '--report' in sys.argv

    # 1) 出场：wide + slim
    emerge = load('坚守者出场.bbmodel')
    e_texs = texture_info(emerge)
    assert set(e_texs) == {0} and e_texs[0]['dims'] == (64, 64) and e_texs[0]['uv'] == (64, 64), \
        '出场贴图期望 64×64'
    e_bones, e_els = walk_model(emerge)
    assert len(e_bones) == 8 and len(e_els) == 12, '出场模型规模意外：%d 骨 / %d 元素' % (len(e_bones), len(e_els))
    e_tracks, e_len, e_loop = bone_tracks(emerge, e_bones)
    assert abs(e_len - 5.0) < 1e-6 and e_loop == 'once', '出场动画期望 5s once：%s/%s' % (e_len, e_loop)

    wide_quads, wide_groups, wide_bbox = build_quads(emerge, e_bones, e_els, e_texs, slim=False)
    slim_quads, slim_groups, slim_bbox = build_quads(emerge, e_bones, e_els, e_texs, slim=True)
    assert len(wide_quads) == len(slim_quads) == 72, '出场模型期望 72 面：%d/%d' % (len(wide_quads), len(slim_quads))
    assert len(wide_groups) == len(slim_groups) == 6, '出场分组期望 6：%d/%d' % (len(wide_groups), len(slim_groups))

    def rb(x):
        return tuple(c * UNIT for c in x)
    print('出场 wide 包围盒：x[%.4f,%.4f] y[%.4f,%.4f] z[%.4f,%.4f]' % (
        rb(wide_bbox)[0], rb(wide_bbox)[3], rb(wide_bbox)[1], rb(wide_bbox)[4],
        rb(wide_bbox)[2], rb(wide_bbox)[5]))
    print('出场 slim 包围盒：x[%.4f,%.4f] y[%.4f,%.4f] z[%.4f,%.4f]' % (
        rb(slim_bbox)[0], rb(slim_bbox)[3], rb(slim_bbox)[1], rb(slim_bbox)[4],
        rb(slim_bbox)[2], rb(slim_bbox)[5]))
    # 细臂自检：右臂最外沿 7.25px、左臂 -7.25px
    assert abs(slim_bbox[3] - 7.25) < 1e-6 and abs(slim_bbox[0] + 7.25) < 1e-6, \
        '细臂 x 范围意外：%s' % (slim_bbox,)

    # 贴图（运行时不用，仅资源完整性）
    tex_dir = os.path.join(OUT, 'textures', 'entity')
    os.makedirs(tex_dir, exist_ok=True)
    tex_path = os.path.join(tex_dir, TEX_FILE)
    with open(tex_path, 'wb') as f:
        f.write(e_texs[0]['raw'])
    print('已写入 %s（%dx%d）' % (tex_path, *e_texs[0]['dims']))

    if not report:
        write_txt(os.path.join(OUT, 'npc_emerge.txt'), '坚守者出场 wide（baked from 坚守者出场.bbmodel）',
                  e_bones, wide_quads, wide_groups, e_tracks, e_len, e_loop, wide_bbox)
        write_txt(os.path.join(OUT, 'npc_emerge_slim.txt'), '坚守者出场 slim/Alex 体型（3px 臂 + 细臂 UV）',
                  e_bones, slim_quads, slim_groups, e_tracks, e_len, e_loop, slim_bbox)

    # 2) 攻击
    attack = load('坚守者手臂攻击.bbmodel')
    a_texs = texture_info(attack)
    a_bones, a_els = walk_model(attack)
    assert len(a_bones) == 8 and len(a_els) == 12, '攻击模型规模意外'
    a_tracks, a_len, a_loop = bone_tracks(attack, a_bones)
    assert a_loop == 'once' and abs(a_len - 0.54167) < 1e-4, '攻击动画期望 0.54167s once：%s/%s' % (a_len, a_loop)
    _q, _g, a_bbox = build_quads(attack, a_bones, a_els, a_texs, slim=False)
    right = next(b for b in a_bones if b['name'] == 'Right Arm')
    left = next(b for b in a_bones if b['name'] == 'Left Arm')
    assert (right['id'], 'rot') in a_tracks and (left['id'], 'rot') in a_tracks, '攻击缺少手臂 rot 轨'
    for bid in (right['id'], left['id']):
        rk = a_tracks[(bid, 'rot')]
        assert [round(v[0], 6) for _t, v, _i in rk] == [0.0, 127.5, 0.0], '攻击 rot.x 关键值意外：%s' % rk
        assert all(abs(v[1]) < 1e-9 and abs(v[2]) < 1e-9 for _t, v, _i in rk), '攻击 rot.y/z 非 0'
    print('攻击：%d 骨 / %.5fs / 两臂 rot.x 0→127.5→0' % (len(a_bones), a_len))
    if not report:
        write_attack_txt(os.path.join(OUT, 'npc_attack.txt'), a_bones, a_tracks, a_len, a_bbox)

    # 3) 手持手臂模型
    arm = load('坚守者手臂位置.bbmodel')
    a_texs2 = texture_info(arm)
    assert len(arm['elements']) == 17, '手臂元素数意外：%d' % len(arm['elements'])
    assert a_texs2[0]['dims'] == (64, 64) and a_texs2[0]['uv'] == (64, 64), '手臂贴图期望 64×64'
    print('手臂 display：%s' % json.dumps(arm.get('display', {}), ensure_ascii=False))
    if not report:
        write_arm_item(arm, a_texs2)


if __name__ == '__main__':
    main()
