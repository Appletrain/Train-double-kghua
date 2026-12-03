#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""接待 NPC（3.4.0）：接待动画22s.bbmodel → npc_reception.txt + 两张贴图。

输入：../npc模型动画/接待动画22s.bbmodel
  - format 5.0；7 骨 / 12 cube / 内嵌 64×64 Alex 皮肤；animation 22.75s loop
  - 源模型是正常体型（4px 臂），用户材质是 Alex 皮肤 → 本脚本把四条手臂 cube
    （Right/Left Arm + Layer）改成 3px 细臂并重算六面 box-UV（不是换皮肤）。

输出（src/main/resources/assets/western_cowboy/）：
  - npc_reception.txt                 烘焙模型（7 骨 / 12 cube / 22.75s loop）
  - textures/block/npc_reception_0.png 内嵌皮肤原字节（64×64）
  - textures/item/npc_reception_model.png 物品图标（头部正面+帽子 overlay，128×128）

复用：bake_npc_model.face_quads（逐面 UV 映射）、bake_warden_anim.build_quads(slim=True)
（Alex 细臂 + box-UV 重算）、bb_anim（Blockbench-exact 通道求值，运行时同规则）。

用法：python tools/bake_reception_model.py
"""
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
OUT = os.path.join(ROOT, 'src', 'main', 'resources', 'assets', 'western_cowboy')

sys.path.insert(0, HERE)
import bake_warden_anim as bw          # load / texture_info / walk_model / build_quads / bone_name
import png_util as pu                  # png_decode / png_write_rgba

UNIT = bw.UNIT
KNOWN_INTERP = bw.KNOWN_INTERP
SRC_NAME = '接待动画22s.bbmodel'
TEX_RL = 'western_cowboy:textures/block/npc_reception_0.png'
TEX_REL = os.path.join('textures', 'block', 'npc_reception_0.png')
ICON_REL = os.path.join('textures', 'item', 'npc_reception_model.png')


def bone_tracks(d, bones):
    """与 bake_warden_anim.bone_tracks 同规则，但跳过「无关键帧的未知 animator」。

    源文件里有一个乱码名（effects）的 animator：0 关键帧、不对应任何骨骼 → 跳过。
    有键却找不到骨骼仍然报错（防止动画悄悄丢失）。
    """
    anims = d.get('animations', [])
    assert len(anims) == 1, '动画数意外：%d' % len(anims)
    an = anims[0]
    length = float(an['length'])
    loop = an.get('loop', 'once')
    assert loop in ('loop', 'once', 'hold'), '未支持 loop=%s' % loop
    by_uuid = {b['uuid']: b for b in bones}
    trackmap = {}
    for ak, av in an.get('animators', {}).items():
        keyframes = av.get('keyframes', [])
        b = by_uuid.get(ak)
        if b is None:
            assert not keyframes, 'animator 引用未知骨骼且有键：%s' % ak
            print('  [跳过] 无骨骼、无关键帧的 animator：%r' % av.get('name'))
            continue
        chans = {}
        for kf in keyframes:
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


def write_txt(path, bones, quads, group_order, trackmap, length, loop, bbox_px, tex_rl):
    rb = tuple(c * UNIT for c in bbox_px)
    lines = ['# 接待 NPC（baked from npc模型动画/%s by tools/bake_reception_model.py）' % SRC_NAME,
             '# 坐标：模型原生空间（y 向上、正面 −z）、x/z 轴心居中、脚底 y=0；单位=格（px÷16）',
             '# 体型：Alex（3px 细臂 + 细臂 box-UV；源模型为正常体型，仅手臂被转换）',
             '# bounds %.6f %.6f %.6f %.6f %.6f %.6f' % rb,
             '# anim %.6f %s' % (length, loop),
             '# units rot=deg pos=px scale=1 time=s bone=blk']
    for b in bones:
        lines.append('# bone %d %d %.6f %.6f %.6f %s' % (
            b['id'], b['parent'], *(c * UNIT for c in b['pivot_px']), bw.bone_name(b['name'])))
    for (bid, chan), keys in sorted(trackmap.items()):
        parts = ['# track %d %s %d' % (bid, chan, len(keys))]
        for t, v, ip in keys:
            parts.append('%.6f %.6f %.6f %.6f %s' % (t, v[0], v[1], v[2], ip))
        lines.append(' '.join(parts))
    for gid, bid, tex in group_order:
        lines.append('# group %d cutout 255 255 255 255 %s' % (gid, tex_rl))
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


def write_icon(raw):
    """头部正面 + 帽子 overlay → 128×128 物品图标（最近邻放大 16 倍）。"""
    w, h, px = pu.png_decode(raw)
    assert (w, h) == (64, 64), '皮肤尺寸意外：%dx%d' % (w, h)
    scale = 16
    out = bytearray(128 * 128 * 4)
    for y in range(8):
        for x in range(8):
            base = px[(8 + y) * 64 + (8 + x)]
            over = px[(8 + y) * 64 + (40 + x)]
            if over[3] > 0:
                a = over[3] / 255.0
                r = int(over[0] * a + base[0] * (1.0 - a))
                g = int(over[1] * a + base[1] * (1.0 - a))
                b = int(over[2] * a + base[2] * (1.0 - a))
                col = (r, g, b, 255)
            else:
                col = base
            for dy in range(scale):
                for dx in range(scale):
                    i = (((y * scale + dy) * 128) + (x * scale + dx)) * 4
                    out[i:i + 4] = bytes(col)
    path = os.path.join(OUT, ICON_REL)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    pu.png_write_rgba(path, 128, 128, bytes(out))
    print('已写入 %s（128×128）' % path)


def main():
    d = bw.load(SRC_NAME)
    bones, els = bw.walk_model(d)
    texs = bw.texture_info(d)
    assert len(texs) == 1 and 0 in texs, '贴图数量意外：%s' % sorted(texs)
    trackmap, length, loop = bone_tracks(d, bones)
    quads, group_order, bbox = bw.build_quads(d, bones, els, texs, slim=True)

    print('骨骼 %d / 四边形 %d / 动画 %.4fs %s' % (len(bones), len(quads), length, loop))
    for b in bones:
        print('  bone %d %-16s pivot=%s' % (b['id'], bw.bone_name(b['name']), b['pivot_px']))
    for (bid, chan), keys in sorted(trackmap.items()):
        print('  track bone=%d %-5s keys=%d' % (bid, chan, len(keys)))

    write_txt(os.path.join(OUT, 'npc_reception.txt'), bones, quads, group_order,
              trackmap, length, loop, bbox, TEX_RL)

    tex_path = os.path.join(OUT, TEX_REL)
    os.makedirs(os.path.dirname(tex_path), exist_ok=True)
    with open(tex_path, 'wb') as f:
        f.write(texs[0]['raw'])
    print('已写入 %s（64×64，原字节）' % tex_path)

    write_icon(texs[0]['raw'])


if __name__ == '__main__':
    main()
