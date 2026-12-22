#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""一一刃（刀皮）/ 一一圣刃（球棒皮）→ 原版物品模型（第三人称 · GUI · 掉落物）。

为什么要单独烘一份物品模型
--------------------------
第一人称由我们自己的渲染器画（YiyiKnifeRenderer），第三人称走原版
`ItemInHandLayer.renderArmWithItem` → 只认 item model 的 `display`。上游
`GeneralModel.emitItemQuads` 对 `IN_HAND = {THIRD_PERSON_LEFT/RIGHT_HAND, HEAD,
FIXED}` 用 `_in_hand.json`，GUI / 掉落物用 `<id>.json`，所以两个文件都要有。

原版挂点链（1.21.1，`ItemInHandLayer.renderArmWithItem`）：
    translateToHand(arm) → Rx(−90) → Ry(180) → translate(±1/16, 0.125, −0.625)
    → ItemRenderer：display 的 translate / rotate / scale → translate(−0.5,−0.5,−0.5)
物品空间单位 = 1/16 格，`ItemTransform.translation` 同样按 1/16 格写，于是

    q = H + F · ( T + D·S·(p − 8) )，      F = Rx(−90)·Ry(180)

用户 2026-11-04 的第二版口径（3.4.73）
-------------------------------------
「我在两个模型动画中都新增了一个第三人称的动画，模型摆的与游戏持刀或球棒姿势差不多
  来放置刀跟球棒的相对位置，你根据这个来参考。」

即：**作者自己在 bbmodel 里摆的第三人称姿势，就是唯一真值**：

  一一刃    动画「第三人称」     （length 0）
  一一圣刃  动画「第三人称位置」 （length 0）

做法：把武器骨在手臂骨局部空间里的刚体变换 (R, t) 整个搬进物品模型。

    M_rel = M_臂⁻¹ · M_武器   = [ R | t ]        （手臂局部帧，t 单位 px）
    D     = F⁻¹ · R                              （display.rotation，XYZ 欧拉）
    G     = Rᵀ · (H + F·T − t)                   （反解「物品原点对应武器上哪一点」）
    p_item = (p − G) + 8

  于是 p ↦ H + F·(T + D·(p_item − 8)) = R·p + t   —— 与作者姿势**逐点相同**。
  手臂在游戏里怎么摆都无所谓：物品是刚体挂在手部帧上的，相对关系就是作者摆的那个。

★ T 是自由规范（改 T 只改 G，最终结果不变），这里一律取 0；G 由公式反解，不再手填。
  这样「握把中点 / 棒尾底端」这类手调参数全部消失，换成可断言的数值等式。
★ 几何仍 **保持模型原生轴向**：R 含 45°/22.5° 等，不能烘进几何——原版
  `elements.rotation` 只认**单轴** ±45/±22.5/0。朝向一律走 display.rotation。
  唯一例外是本来就有非法元素的（一一圣刃卫翼 4 片 ±77.5°）—— 那几个走体素化。

★ 历史：3.4.72 及以前是「挑一个握点 → 钉到手部锚点 H」，朝向另外手调（刀 aim=None、
  棒用最短弧掰到 −X）。作者这次直接用动画把姿势摆出来，手调逻辑全部作废。

输出
----
    assets/starrailexpress/models/item/skins/{knife/yiyi_blade,bat/yiyi_holy_blade}{,_in_hand}.json
    assets/western_cowboy/textures/item/{yiyi_blade,yiyi_holy_blade,yiyi_holy_blade_fx}.png
      ★ 物品模型的贴图必须在 `textures/item/`：原版 blocks 图集只缝 `block/` 和 `item/`，
        `textures/entity/` 不进图集 → "Missing textures in model" → 整个模型 bake 失败
        → 第三人称回落原版物品（3.4.70 踩过的坑）。
"""
import io
import json
import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, HERE)

import bake_npc_model as bn          # noqa: E402
import bb_anim as ba                 # noqa: E402  通道求值（与烘焙器同一实现）
import bake_yiyi_blade_skins as B    # noqa: E402  load / texture_info / walk_model / inflate_element
import bake_yiyi_knife as bk         # noqa: E402  Blockbench 精确 face_points / face_uvs
import gen_yiyi_item_model as gi     # noqa: E402  FACE_CORNERS / UV_ORDER / LEGAL_ANGLES / sample
import png_util as pu                # noqa: E402

RES = os.path.join(ROOT, 'src', 'main', 'resources')
ASSETS = os.path.join(RES, 'assets')
ITEM_TEX_DIR = os.path.join(ASSETS, 'western_cowboy', 'textures', 'item')
MODEL_ROOT = os.path.join(ASSETS, 'starrailexpress', 'models', 'item', 'skins')
PREVIEW_DIR = os.path.join(os.environ.get('TEMP', '/tmp'), 'yiyi_blade_item')

C = gi.C                      # 物品模型旋转中心 8
LEGAL = gi.LEGAL_ANGLES


def _load_third_rel(skin_id):
    """作者手改的「第三人称握持参考」反解结果（tools/third_rel_<skin>.json）。

    由 tools/read_grip_ref.py 生成。存在就用它覆盖作者动画解出来的 (Rw, t_w)——
    作者在 Blockbench 里直接拖位置比摆动画更直观，这份是最终口径。
    """
    p = os.path.join(HERE, 'third_rel_%s.json' % skin_id)
    if not os.path.exists(p):
        return None
    with open(p, encoding='utf-8') as f:
        d = json.load(f)
    Rw = [[float(v) for v in row] for row in d['Rw']]
    t = tuple(float(v) for v in d['t_w'])
    for i in range(3):
        for j in range(3):
            dot = sum(Rw[k][i] * Rw[k][j] for k in range(3))
            assert abs(dot - (1.0 if i == j else 0.0)) < 1e-6, \
                'third_rel_%s.json 的旋转不是正交阵' % skin_id
    det = (Rw[0][0] * (Rw[1][1] * Rw[2][2] - Rw[1][2] * Rw[2][1])
           - Rw[0][1] * (Rw[1][0] * Rw[2][2] - Rw[1][2] * Rw[2][0])
           + Rw[0][2] * (Rw[1][0] * Rw[2][1] - Rw[1][1] * Rw[2][0]))
    assert det > 0, 'third_rel_%s.json 的旋转含镜像（det=%.6f）' % (skin_id, det)
    return Rw, t, d.get('source', '')
FACE_CORNERS = gi.FACE_CORNERS
UV_ORDER = gi.UV_ORDER
FACE_ORDER = bn.FACE_ORDER

# ────────────────────────── 3×3 小工具 ──────────────────────────
def m3(m):
    """4×4（列主序，bn 的存储）→ 3×3 行列表。"""
    return [[m[0], m[4], m[8]], [m[1], m[5], m[9]], [m[2], m[6], m[10]]]


def mul3(a, b):
    return [[sum(a[r][k] * b[k][c] for k in range(3)) for c in range(3)] for r in range(3)]


def mv3(a, v):
    return (sum(a[0][k] * v[k] for k in range(3)),
            sum(a[1][k] * v[k] for k in range(3)),
            sum(a[2][k] * v[k] for k in range(3)))


def tr3(a):
    return [[a[c][r] for c in range(3)] for r in range(3)]


def axis_mat(axis, deg):
    return m3(bn.mat_rot_axis('xyz'[axis], deg))


def norm3(v):
    n = math.sqrt(dot(v, v))
    assert n > 1e-12, '零向量不能当旋转轴'
    return (v[0] / n, v[1] / n, v[2] / n)


def axis_rot(frm, to):
    """最短弧旋转（Rodrigues）：把单位向量 frm 转到 to。"""
    a, b = norm3(frm), norm3(to)
    c = dot(a, b)
    v = (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    s = math.sqrt(dot(v, v))
    if s < 1e-9:
        if c > 0:
            return [[1.0 if i == j else 0.0 for j in range(3)] for i in range(3)]
        # 反向 180°：绕任意与 a 垂直的轴
        h = (1.0, 0.0, 0.0) if abs(a[0]) < 0.9 else (0.0, 1.0, 0.0)
        h = norm3(h)
        ax = norm3((a[1] * h[2] - a[2] * h[1], a[2] * h[0] - a[0] * h[2], a[0] * h[1] - a[1] * h[0]))
        return axis_rot_about(ax, math.pi)
    return axis_rot_about(norm3(v), math.atan2(s, c))


def aim_rot(aim, R):
    """朝向修正 R_user：把静止姿态下武器的长轴掰到指定世界方向（aim=None → 不动）。"""
    if aim is None:
        return [[1.0 if i == j else 0.0 for j in range(3)] for i in range(3)]
    return axis_rot(mv3(R, aim[0]), aim[1])


def axis_rot_about(u, rad):
    """Rodrigues：绕单位轴 u 转 rad 弧度。"""
    c, s = math.cos(rad), math.sin(rad)
    x, y, z = u
    C = 1.0 - c
    return [
        [c + x * x * C,     x * y * C - z * s, x * z * C + y * s],
        [y * x * C + z * s, c + y * y * C,     y * z * C - x * s],
        [z * x * C - y * s, z * y * C + x * s, c + z * z * C],
    ]


def sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def add(a, b):
    return (a[0] + b[0], a[1] + b[1], a[2] + b[2])


def dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def maxabs(a, b):
    return max(abs(a[r][c] - b[r][c]) for r in range(3) for c in range(3))


def rnd(p):
    return (round(p[0], 5), round(p[1], 5), round(p[2], 5))


# ── 原版第三人称手部帧 F，以及手部锚点 H ─────────────────────────────────
# 原版链（`ItemInHandLayer.renderArmWithItem` + `ItemRenderer.render` 字节码）：
#   translateToHand(arm) → mulPose(Rx(−90)) → mulPose(Ry(180))
#     → translate(±1/16, 0.125, −0.625)            ← 手部偏移，单位格
#     → ItemTransform.apply = translate(T) → rotationXYZ(D) → scale(S)
#     → translate(−0.5, −0.5, −0.5)                ← 把物品 0..16 的盒子居中
# 即（原版模型空间，px）：
#   w_V = B_V · F_v · ( hand_off + T + D·S·(p_item − 8) )
#   F_v = Rx(−90)·Ry(180)，hand_off = (1, 2, −10) px（右手）
#
# 作者的 .bbmodel 是另一个空间：右臂 pivot (5, 22, 0)、y 向上、脚在 0、朝 −z；
# 原版是右臂 pivot (−5, 2, 0)、y 向下、脚在 24、朝 −z。两空间映射
#   G = Rz(180) + (0, 24, 0)：点 (x, y, z) → (−x, 24 − y, z)
#   校验：原版右臂 pivot (−5,2,0) → (5,22,0) = 作者 Right Arm origin ✓
#         原版左臂 pivot ( 5,2,0) → (−5,22,0) ✓
#         原版头 cube y −8..0      → 24..32    = Blockbench 头部方块 ✓
#
# ★ G 作用在**整条链的最外层**：`G·T(pivot_v) = T(pivot_a)·Rz(180)`，所以
#   手部帧在作者空间里是 **F_a = Rz(180)·F_v（左乘，不是共轭！）**：
#     F_a = Rz(180)·Rx(−90)·Ry(180) = Rx(−90) = [[1,0,0],[0,0,1],[0,−1,0]]
#     F_a·(x, y, z) = (x, z, −y)  →  物品 +X = 角色右手边，+Y = 身体正前，+Z = 正上
#   3.4.73 第一版误写成共轭 Rz(180)·F_v·Rz(180)（= F_a·Rz(180)），等价于把整把武器
#   绕竖轴再转 180°：刀尖朝前、棒头朝右 —— 就是用户说的「第三人称还是不对」。
#
# 手部锚点（物品中心 p_item = (8,8,8) 的落点，单位 px）：
#   H_local = F_a·hand_off = (1, −10, −2)                     ← 相对手臂 pivot
#   H       = 手臂 pivot (5, 22, 0) + (1, −10, −2) = (6, 12, −2)
#           ← 右臂方块 x 4..8 / y 12..24 / z −2..2 的「底部·前沿·中点」，正是掌心的位置。
#   ★ 这条同时验证了 F_a 的**平移**：若误用 F_code，H 会落到 (4, 12, 2)——手臂外侧后下角，
#     根本不是手掌的位置。H_ANCHOR 一直是按 F_a 推的，F_ROT 却写成了 F_code，两者此前不自洽。
F_ROT = axis_mat(0, -90.0)
H_ANCHOR = (6.0, 12.0, -2.0)

SKINS = {
    'yiyi_blade': dict(
        bkey='yiyi_blade',
        bb=B.SKINS['yiyi_blade']['bb'],
        type='knife', skin_id='yiyi_blade', bone='一一刃',
        arm='Right Arm',
        # 作者新增的第三人称参考姿势（length 0，只有一帧）
        pose_anim='第三人称',
        # 武器长轴（本地坐标，从刀把指向刀尖）—— 只用来打印核对方向，不参与计算
        axis=(-0.70711, -0.70711, 0.0),
        # 物品模型贴图键 → 源贴图下标（只取第 0 帧）
        tex={0: 'yiyi_blade'},
        frames={0: 10},
        third=dict(translation=[0.0, 0.0, 0.0], scale=1.0),
        cull=True,
    ),
    'yiyi_holy_blade': dict(
        bkey='yiyi_holy_blade',
        bb=B.SKINS['yiyi_holy_blade']['bb'],
        type='bat', skin_id='yiyi_holy_blade', bone='Midas_sword',
        arm='Right Arm',
        pose_anim='第三人称位置',
        # 棒身长轴（本地坐标，从棒尾指向棒头）
        axis=(0.0, 1.0, 0.0),
        tex={2: 'yiyi_holy_blade', 3: 'yiyi_holy_blade_fx'},
        frames={2: 1, 3: 24},
        # scale 用 1.0：物品原点是缩放中心，缩放不改变锚点位置；上游的 0.6 是
        # **平面 16×16 图标**的口径，套到按玩家比例做的 3D 模型上会缩成 60%，
        # 且与第一人称 viewmodel 不一致。
        third=dict(translation=[0.0, 0.0, 0.0], scale=1.0),
        cull=False,
    ),
    # ── kg 左轮（3.4.80）──────────────────────────────────────────────
    # 作者没有单独的「第三人称参考姿势」动画，但武器骨 `枪` 是 `Right Arm` 的子骨，
    # 它在手臂局部空间里的刚体变换与手臂怎么摆无关 —— 取「待机」t=0 的握持关系即可
    # （这时枪正处于作者设计的待机握姿）。
    'kg_revolver': dict(
        bkey='kg_revolver',
        bb=B.SKINS['kg_revolver']['bb'],
        type='revolver', skin_id='kg_revolver', bone='枪',
        arm='Right Arm',
        pose_anim='待机',
        axis=(0.0, 0.0, -1.0),      # 枪管长轴（`枪` 组本地坐标，朝 −Z）
        tex={13: 'kg_revolver_gun'},
        frames={13: 1},
        third=dict(translation=[0.0, 0.0, 0.0], scale=1.0),
        cull=False,
        # 静态握持沿用 3.4.81 已发布的 display 旋转 + 握点（「待机」t=0 的解，
        # 作者已删该动画；G 用 shipped JSON 的元素偏移反推，171 个元素完全一致）
        pose_display=(15.000093, -17.500047, -0.000112),
        pose_grip=(6.07783, 11.03407, -2.75316),
        # 图标（GUI / 仓库 / 网站皮肤图）转 90° 看**侧面**：枪管长轴在 Z 上，
        # 正对相机只能看到枪尾的握把+弹巢端面（用户 2026-11-10 反馈「从后面拍的」）。
        # 只影响 display.gui，第三人称/第一人称的 hand 变换不受影响。
        gui_rot=(0.0, 90.0, 0.0),
    ),
    # ── 元旦限定左轮三套（3.5.3）：同一骨架/动作/姿势，只有枪身贴图不同 ──
    **{
        key: dict(
            bkey=key,
            bb=B.SKINS[key]['bb'],
            type='revolver', skin_id=key, bone='枪',
            arm='Right Arm',
            pose_anim='待机',
            axis=(0.0, 0.0, -1.0),
            tex={1: key + '_gun', 2: 'kg_revolver_gun'},
            frames={1: 1, 2: 1},
            skip_tex_export={2},
            third=dict(translation=[0.0, 0.0, 0.0], scale=1.0),
            cull=False,
            gui_rot=(0.0, 90.0, 0.0),
        )
        for key in ('newyear_crimson', 'newyear_lantern', 'newyear_midnight')
    },
    # ── K护手剑（球棒皮，3.4.85）────────────────────────────────────────
    # 作者没有单独的「第三人称参考姿势」动画；`剑` 是 `Right Arm` 的子骨，且它在
    # 手臂局部空间里的位姿是纯静态（srot [-80,0,180]，动画里 `剑` 的旋转是**叠加值**），
    # 所以取「拿出」t=0 的握持关系即可（与手臂怎么摆无关）。
    # 剑身是零厚度平面、剑格/柄头是楔形/三棱柱 → mesh 体素化进物品模型；
    # `光` 挥砍光面没有体积，不进静态模型（第一人称照常画）。
    'kg_sword': dict(
        bkey='kg_sword',
        bb=B.SKINS['kg_sword']['bb'],
        type='bat', skin_id='kg_sword', bone='剑',
        arm='Right Arm',
        pose_anim='拿出',
        # 剑身长轴（`剑` 组本地坐标，剑柄 → 剑尖）
        axis=(0.0, 1.0, 0.0),
        tex={13: 'kg_sword_hilt', 14: 'kg_sword_guard_furnish',
             15: 'kg_sword_guard', 16: 'kg_sword_back', 17: 'kg_sword_blade'},
        frames={13: 1, 14: 1, 15: 1, 16: 1, 17: 1},
        third=dict(translation=[0.0, 0.0, 0.0], scale=1.0),
        cull=False,
        # 体素口径：最长边 8 格 + 最小 0.12px/格（整把剑只有 20px 长，再细就是浪费；
        # 812 元素/1MB 的 24 格版本实机不会多看出任何东西）
        mesh_voxel=dict(steps=8, floor=0.12),
        # GUI 图标绕 Y 转 90°：剑身是 x 向零厚度的平面，正对相机（0°）只能看到
        # 一条竖线，转 90° 后看到剑身正面（与 kg 左轮同样的口径）。
        gui_rot=(0.0, 90.0, 0.0),
    ),
}


def euler_xyz_deg(M):
    """M = Rx(a)·Ry(b)·Rz(c)（JOML `Quaternionf().rotationXYZ` 的合成序）→ (a,b,c) 度。"""
    sb = max(-1.0, min(1.0, M[0][2]))
    b = math.asin(sb)
    if abs(sb) < 1.0 - 1e-9:
        a = math.atan2(-M[1][2], M[2][2])
        c = math.atan2(-M[0][1], M[0][0])
    else:                                   # 万向锁兜底
        a = math.atan2(M[2][1], M[1][1])
        c = 0.0
    return (math.degrees(a), math.degrees(b), math.degrees(c))


# ────────────────────────── 作者第三人称姿势 → 武器相对手臂的刚体变换 ──────────────────────────
def pose_bones(d):
    """outliner DFS → 全骨骼（父先于子）。

    与 {@code B.walk_model} 不同：这里**一个组都不裁**，因为手臂骨的变换也要算进来。
    """
    groups = {g['uuid']: g for g in d['groups']}
    bones = []

    def walk(items, parent):
        for it in items:
            if isinstance(it, str):
                continue
            g = groups[it['uuid']]
            rot = g.get('rotation') or (0, 0, 0)
            bones.append({'id': len(bones), 'parent': parent, 'name': g.get('name'),
                          'pivot': tuple(float(c) for c in g['origin']),
                          'srot': tuple(float(c) for c in rot)})
            walk(it.get('children', []), len(bones) - 1)

    walk(d['outliner'], -1)
    return bones


def inv_aff(m):
    """4×4 仿射（列主序）求逆；只有刚体+缩放，直接余子式即可。"""
    R = m3(m)
    det = (R[0][0] * (R[1][1] * R[2][2] - R[1][2] * R[2][1])
           - R[0][1] * (R[1][0] * R[2][2] - R[1][2] * R[2][0])
           + R[0][2] * (R[1][0] * R[2][1] - R[1][1] * R[2][0]))
    assert abs(det) > 1e-9, '手臂骨矩阵不可逆（det=%.3e）' % det
    cof = [[0.0] * 3 for _ in range(3)]
    for i in range(3):
        for j in range(3):
            sub_m = [[R[r][c] for c in range(3) if c != j] for r in range(3) if r != i]
            cof[i][j] = ((-1) ** (i + j)) * (sub_m[0][0] * sub_m[1][1] - sub_m[0][1] * sub_m[1][0])
    out = [0.0] * 16
    for j in range(3):
        for i in range(3):
            out[j * 4 + i] = cof[j][i] / det
    t = (m[12], m[13], m[14])
    for i in range(3):
        out[12 + i] = -sum(out[j * 4 + i] * t[j] for j in range(3))
    return out


def pose_rel(d, anim_name, arm_name, weapon_name):
    """作者「第三人称」姿势在 t=0 的武器骨相对手臂骨刚体变换 → (R, t_px, info)。

    R 是 3×3 行表；t_px 是平移，**px**（{@code bn.bone_matrix} 内部按格算，这里乘回 16）。
    因为武器是手臂的子骨，M_rel 只由武器自己的 srot + 该动画的 rotation/position 决定，
    与手臂在这段动画里怎么摆无关（手臂怎么动人手都跟着走）。
    """
    bones = pose_bones(d)
    by_name = {b['name']: b for b in bones}
    arm = by_name.get(arm_name)
    wpn = by_name.get(weapon_name)
    assert arm is not None and wpn is not None, '找不到骨骼：%s / %s' % (arm_name, weapon_name)
    assert is_under(bones, wpn, arm), '武器骨「%s」不是「%s」的子骨' % (weapon_name, arm_name)

    hits = [a for a in d.get('animations', []) if a.get('name') == anim_name]
    assert len(hits) == 1, '动画「%s」命中 %d 次（必须恰好 1 次）' % (anim_name, len(hits))
    anim = hits[0]
    gb = {g['uuid']: g for g in d['groups']}
    raw = {}
    for ak, av in anim.get('animators', {}).items():
        if ak == 'effects':
            continue      # Blockbench「效果」轨道（声音节点），不产生骨骼通道
        g = gb[ak]
        b = by_name.get(g.get('name'))
        assert b is not None, '动画引用了未知组 %s' % g.get('name')
        for kf in (av.get('keyframes') or []):
            chan = {'rotation': 'rot', 'position': 'pos', 'scale': 'scale'}[kf['channel']]
            dp = kf['data_points']
            assert len(dp) == 1, '多 data_point 未支持'
            raw.setdefault((b['id'], chan), []).append(
                (float(kf['time']),
                 (float(dp[0]['x']), float(dp[0]['y']), float(dp[0]['z'])),
                 kf.get('interpolation', 'linear')))
    tr = {k: ba.Track(sorted(v), bid=k[0], chan=k[1]) for k, v in raw.items()}

    M = {}
    for b in bones:
        pos = tr[(b['id'], 'pos')].sample(0.0) if (b['id'], 'pos') in tr else (0.0, 0.0, 0.0)
        rot = tr[(b['id'], 'rot')].sample(0.0) if (b['id'], 'rot') in tr else (0.0, 0.0, 0.0)
        scl = tr[(b['id'], 'scale')].sample(0.0) if (b['id'], 'scale') in tr else (1.0, 1.0, 1.0)
        sr = b['srot']
        local = bn.bone_matrix(b['pivot'], pos,
                               (rot[0] + sr[0], rot[1] + sr[1], rot[2] + sr[2]), scl)
        M[b['id']] = bn.mat_mul(M[b['parent']], local) if b['parent'] >= 0 else local

    rel = bn.mat_mul(inv_aff(M[arm['id']]), M[wpn['id']])
    R = m3(rel)
    t = (rel[12] * 16.0, rel[13] * 16.0, rel[14] * 16.0)
    # 武器骨的动画通道（用于日志核对）
    wrot = tr[(wpn['id'], 'rot')].sample(0.0) if (wpn['id'], 'rot') in tr else (0.0, 0.0, 0.0)
    wpos = tr[(wpn['id'], 'pos')].sample(0.0) if (wpn['id'], 'pos') in tr else (0.0, 0.0, 0.0)
    info = {'anim': anim_name, 'length': float(anim['length']),
            'loop': anim.get('loop') == 'loop',
            'arm_pivot': arm['pivot'], 'weapon_pivot': wpn['pivot'],
            'weapon_srot': wpn['srot'], 'weapon_anim_rot': wrot, 'weapon_anim_pos': wpos}
    return R, t, info


def is_under(bones, b, root):
    cur = b
    while cur is not None:
        if cur is root:
            return True
        cur = bones[cur['parent']] if cur['parent'] >= 0 else None
    return False


# ────────────────────────── 元素旋转合法性 ──────────────────────────
def rot_spec(rot):
    """→ None（无旋转）| (轴下标, 角度) | 'ILLEGAL'。"""
    nz = [k for k in range(3) if abs(rot[k]) > 1e-9]
    if not nz:
        return None
    if len(nz) > 1:
        return 'ILLEGAL'
    a = nz[0]
    ang = rot[a] % 360.0
    if abs(ang) < 1e-9:
        return None
    for legal in LEGAL:
        for d in (0.0, 360.0, -360.0):
            if abs(ang - (legal % 360.0) - d) < 1e-4:
                return (a, legal)
    return 'ILLEGAL'


# ────────────────────────── UV：逐角 → 原版矩形 + rotation ──────────────────────────
def solve_uv(corners):
    """corners[k] = 原版面角点 k 的 (u,v)（0..1）→ ([u1,v1,u2,v2]*16, rotation)。"""
    for rot in (0, 90, 180, 270):
        shift = rot // 90
        vals = {}
        ok = True
        for k in range(4):
            du, dv = UV_ORDER[(k + shift) % 4]
            for slot, val in (((0 if du == 0 else 2), corners[k][0]),
                              ((1 if dv == 0 else 3), corners[k][1])):
                if slot in vals and abs(vals[slot] - val) > 2e-4:
                    ok = False
                    break
                vals[slot] = val
            if not ok:
                break
        if ok and len(vals) == 4:
            return ([vals[0] * 16.0, vals[1] * 16.0, vals[2] * 16.0, vals[3] * 16.0], rot)
    return None


def face_uv_rect(e, face, uv_w, uv_h):
    """模型的一个面 → (原版 uv 矩形, rotation)；失败返回 None。

    `bk.face_points` 给 **未旋转** 盒子的四角（与 `bk.face_uvs` 同序），原版角点表
    FACE_CORNERS 是另一套顺序，这里按坐标把两套对齐（同一个 from/to，坐标完全相等）。
    """
    x0, y0, z0 = e['from']
    x1, y1, z1 = e['to']
    pts = bk.face_points(x0, y0, z0, x1, y1, z1, face)
    uvs = bk.face_uvs(e, face)
    by_pos = {}
    for p, uv in zip(pts, uvs):
        by_pos[rnd(p)] = (uv[0] / uv_w, uv[1] / uv_h)
    b = ((x0, x1), (y0, y1), (z0, z1))
    corners = []
    for corner in FACE_CORNERS[face]:
        p = (b[0][corner[0]], b[1][corner[1]], b[2][corner[2]])
        if rnd(p) not in by_pos:
            return None
        corners.append(by_pos[rnd(p)])
    return solve_uv(corners)


# ────────────────────────── 合法旋转的元素 ──────────────────────────
def cube_element(e, spec, org, texs, skin, G, warn):
    x0, y0, z0 = e['from']
    x1, y1, z1 = e['to']
    faces = {}
    for face in FACE_ORDER:
        if face not in e['faces']:
            continue
        # Blockbench 把某个面的贴图清空 = 该面不渲染（kg 左轮有 300+ 个这种面）
        if e['faces'][face].get('texture') is None:
            continue
        t = int(e['faces'][face].get('texture', 0))
        if t not in skin['tex']:
            warn.append('元素「%s」面 %s 引用贴图 %d（不进物品模型）' % (e.get('name'), face, t))
            continue
        uv_w, uv_h = texs[t]['uv']
        solved = face_uv_rect(e, face, uv_w, uv_h)
        if solved is None:
            raise SystemExit('元素「%s」面 %s 的 UV 压不成矩形' % (e.get('name'), face))
        uv, uv_rot = solved
        spec_face = {'texture': '#%s' % skin['tex'][t], 'uv': [round(v, 5) for v in uv]}
        if uv_rot:
            spec_face['rotation'] = uv_rot
        faces[face] = spec_face
    if not faces:
        return None
    el = {
        'from': [round(x0 - G[0] + C, 5), round(y0 - G[1] + C, 5), round(z0 - G[2] + C, 5)],
        'to': [round(x1 - G[0] + C, 5), round(y1 - G[1] + C, 5), round(z1 - G[2] + C, 5)],
        'shade': True,
        'faces': faces,
    }
    if spec is not None:
        el['rotation'] = {
            'origin': [round(org[0] - G[0] + C, 5), round(org[1] - G[1] + C, 5),
                       round(org[2] - G[2] + C, 5)],
            'axis': 'xyz'[spec[0]],
            'angle': spec[1],
            'rescale': False,
        }
    return el


# ────────────────────────── 非法旋转的元素 → 体素化 ──────────────────────────
def sample_texel(e, loc, uv_w, uv_h):
    """体素中心（元素本地坐标）→ 源贴图上的一个 texel (tu,tv)。"""
    x0, y0, z0 = e['from']
    x1, y1, z1 = e['to']
    if z1 - z0 > 1e-6:
        face = 'south'
    elif y1 - y0 > 1e-6:
        face = 'up'
    else:
        face = 'east'
    if face not in e['faces']:
        face = sorted(e['faces'])[0]
    pts = bk.face_points(x0, y0, z0, x1, y1, z1, face)
    uvs = bk.face_uvs(e, face)
    p0 = pts[0]
    e1 = sub(pts[1], p0)
    e2 = sub(pts[3], p0)
    d = sub(loc, p0)
    a11, a12, a22 = dot(e1, e1), dot(e1, e2), dot(e2, e2)
    den = a11 * a22 - a12 * a12
    if abs(den) < 1e-12:
        s = t = 0.0
    else:
        b1, b2 = dot(d, e1), dot(d, e2)
        s = (b1 * a22 - b2 * a12) / den
        t = (b2 * a11 - b1 * a12) / den
    u = uvs[0][0] + (uvs[1][0] - uvs[0][0]) * s + (uvs[3][0] - uvs[0][0]) * t
    v = uvs[0][1] + (uvs[1][1] - uvs[0][1]) * s + (uvs[3][1] - uvs[0][1]) * t
    return (int(min(max(math.floor(u), 0), uv_w - 1)),
            int(min(max(math.floor(v), 0), uv_h - 1)))


def greedy_merge(cells):
    """{(i,j,k): color} → [(i0,i1,j0,j1,k0,k1,color)]，贪心长方体合并。"""
    used = set()
    out = []
    for (i, j, k) in sorted(cells):
        if (i, j, k) in used:
            continue
        col = cells[(i, j, k)]
        i2 = i
        while cells.get((i2 + 1, j, k)) == col and (i2 + 1, j, k) not in used:
            i2 += 1
        j2 = j
        while all(cells.get((ii, j2 + 1, k)) == col and (ii, j2 + 1, k) not in used
                  for ii in range(i, i2 + 1)):
            j2 += 1
        k2 = k
        while all(cells.get((ii, jj, k2 + 1)) == col and (ii, jj, k2 + 1) not in used
                  for ii in range(i, i2 + 1) for jj in range(j, j2 + 1)):
            k2 += 1
        for ii in range(i, i2 + 1):
            for jj in range(j, j2 + 1):
                for kk in range(k, k2 + 1):
                    used.add((ii, jj, kk))
        out.append((i, i2, j, j2, k, k2, col))
    return out


def voxelize(e, rot, org, texs, skin, G, warn, nsteps=8):
    """±77.5° 这类原版写不进去的盒子 → 体素化 + 贪心合并（每块单色）。"""
    x0, y0, z0 = e['from']
    x1, y1, z1 = e['to']
    nz = [k for k in range(3) if abs(rot[k]) > 1e-9]
    assert len(nz) == 1, '体素化只支持单轴旋转'
    a = nz[0]
    Rm = axis_mat(a, rot[a])
    Rv = tr3(Rm)
    corners = [(x, y, z) for x in (x0, x1) for y in (y0, y1) for z in (z0, z1)]
    w = [add(org, mv3(Rm, sub(c, org))) for c in corners]
    lo = tuple(min(p[k] for p in w) for k in range(3))
    hi = tuple(max(p[k] for p in w) for k in range(3))
    h = max(hi[k] - lo[k] for k in range(3)) / float(nsteps)
    n = [max(1, int(math.ceil((hi[k] - lo[k]) / h - 1e-9))) for k in range(3)]

    t = next(int(v['texture']) for _k, v in sorted(e['faces'].items())
             if v.get('texture') is not None)
    uv_w, uv_h = texs[t]['uv']
    cells = {}
    for i in range(n[0]):
        for j in range(n[1]):
            for k in range(n[2]):
                c = (lo[0] + (i + 0.5) * h, lo[1] + (j + 0.5) * h, lo[2] + (k + 0.5) * h)
                loc = add(org, mv3(Rv, sub(c, org)))
                if (x0 - 1e-9 <= loc[0] <= x1 + 1e-9
                        and y0 - 1e-9 <= loc[1] <= y1 + 1e-9
                        and z0 - 1e-9 <= loc[2] <= z1 + 1e-9):
                    cells[(i, j, k)] = sample_texel(e, loc, uv_w, uv_h)

    su, sv = 16.0 / uv_w, 16.0 / uv_h
    out = []
    for (i0, i1, j0, j1, k0, k1, (tu, tv)) in greedy_merge(cells):
        uv = [tu * su, tv * sv, (tu + 1) * su, (tv + 1) * sv]
        f = {'texture': '#%s' % skin['tex'][t], 'uv': [round(v, 5) for v in uv]}
        out.append({
            'from': [round(lo[0] + i0 * h - G[0] + C, 5), round(lo[1] + j0 * h - G[1] + C, 5),
                     round(lo[2] + k0 * h - G[2] + C, 5)],
            'to': [round(lo[0] + (i1 + 1) * h - G[0] + C, 5),
                   round(lo[1] + (j1 + 1) * h - G[1] + C, 5),
                   round(lo[2] + (k1 + 1) * h - G[2] + C, 5)],
            'shade': True,
            'faces': {fc: dict(f) for fc in ('down', 'up', 'north', 'south', 'west', 'east')},
        })
    warn.append('元素「%s」旋转 %s 不在原版白名单 → 体素化 %d→%d 块（%.4f 格/块）'
                % (e.get('name'), rot, len(cells), len(out), h))
    return out


# ────────────────────────── mesh 元素 → 体素 ──────────────────────────
def mesh_triangles(e):
    """mesh → [((p0,p1,p2), texId)]；pi = (x,y,z,u,v)，**模型空间 px**。

    `bn.mesh_quads` 对三角形面会把第 3 点复制成第 4 点（tris=1），这里还原成三角形。
    """
    out = []
    for _face, pts, tex, tris in bn.mesh_quads(e):
        idxs = [(0, 1, 2)] if tris else [(0, 1, 2), (0, 2, 3)]
        for a, b, c in idxs:
            out.append(((pts[a], pts[b], pts[c]), int(tex)))
    return out


def voxelize_mesh(e, texs, skin, G, warn, steps=24, floor=0.0):
    """任意 mesh（楔形 / 三棱柱…）→ 单色小立方体（贪心合并）。

    Minecraft 的 `elements` 只能表示轴对齐盒子（+ 单轴 45° 家族旋转），作者的
    剑格/柄头小零件是楔形和三棱柱，原样写不进物品模型。这里把三角面栅格化成
    体素（每个体素取命中面的重心 UV 所在 texel 的颜色），再贪心合并成盒子；
    只保留**表面**，不做实体填充（内部本来也看不见）。

    零厚度的面片（`光` 挥砍光面）直接跳过：它没有体积，做成 1 体素厚的墙
    在手里只会是一块脏贴图，第一人称里照常由烘焙骨架画。
    """
    tris = [(t, tex) for (t, tex) in mesh_triangles(e) if tex in skin['tex']]
    if not tris:
        warn.append('mesh 元素「%s」没有可用贴图（不进物品模型）' % e.get('name'))
        return []
    pts = [p for tri, _t in tris for p in tri]
    lo = [min(p[k] for p in pts) for k in range(3)]
    hi = [max(p[k] for p in pts) for k in range(3)]
    ext = [hi[k] - lo[k] for k in range(3)]
    if min(ext) < 1e-6:
        warn.append('mesh 元素「%s」是零厚度面片（不进物品模型）' % e.get('name'))
        return []

    h = max(max(ext) / float(steps), floor)
    n = [max(1, int(math.ceil(ext[k] / h - 1e-9))) for k in range(3)]
    best = {}      # (i,j,k) → (dist, tex, tu, tv)
    for tri, tex in tris:
        p0, p1, p2 = tri
        e1 = sub(p1, p0)
        e2 = sub(p2, p0)
        nrm = (e1[1] * e2[2] - e1[2] * e2[1],
               e1[2] * e2[0] - e1[0] * e2[2],
               e1[0] * e2[1] - e1[1] * e2[0])
        area2 = math.sqrt(dot(nrm, nrm))
        if area2 < 1e-12:
            continue
        nhat = (nrm[0] / area2, nrm[1] / area2, nrm[2] / area2)
        tlo = [min(p[k] for p in tri) for k in range(3)]
        thi = [max(p[k] for p in tri) for k in range(3)]
        i0 = [max(0, int(math.floor((tlo[k] - lo[k]) / h - 0.75))) for k in range(3)]
        i1 = [min(n[k] - 1, int(math.ceil((thi[k] - lo[k]) / h + 0.75))) for k in range(3)]
        for i in range(i0[0], i1[0] + 1):
            for j in range(i0[1], i1[1] + 1):
                for k in range(i0[2], i1[2] + 1):
                    c = (lo[0] + (i + 0.5) * h, lo[1] + (j + 0.5) * h, lo[2] + (k + 0.5) * h)
                    d = sub(c, p0)
                    # 重心坐标（在三角形所在平面上解 2×2）
                    a11, a12, a22 = dot(e1, e1), dot(e1, e2), dot(e2, e2)
                    den = a11 * a22 - a12 * a12
                    if abs(den) < 1e-14:
                        continue
                    b1, b2 = dot(d, e1), dot(d, e2)
                    s = (b1 * a22 - b2 * a12) / den
                    t = (b2 * a11 - b1 * a12) / den
                    if s < -1e-6 or t < -1e-6 or s + t > 1.0 + 1e-6:
                        continue
                    dist = abs(dot(d, nhat))
                    if dist > h * 0.75:
                        continue
                    u = p0[3] + (p1[3] - p0[3]) * s + (p2[3] - p0[3]) * t
                    v = p0[4] + (p1[4] - p0[4]) * s + (p2[4] - p0[4]) * t
                    uw, vh = texs[tex]['uv']
                    tu = int(min(max(math.floor(u), 0), uw - 1))
                    tv = int(min(max(math.floor(v), 0), vh - 1))
                    cell = (i, j, k)
                    prev = best.get(cell)
                    if prev is None or dist < prev[0]:
                        best[cell] = (dist, tex, tu, tv)

    out = []
    for (i0, i1, j0, j1, k0, k1, (_dist, tex, tu, tv)) in greedy_merge(best):
        uw, vh = texs[tex]['uv']
        su, sv = 16.0 / uw, 16.0 / vh
        uv = [tu * su, tv * sv, (tu + 1) * su, (tv + 1) * sv]
        f = {'texture': '#%s' % skin['tex'][tex], 'uv': [round(v, 5) for v in uv]}
        out.append({
            'from': [round(lo[0] + i0 * h - G[0] + C, 5), round(lo[1] + j0 * h - G[1] + C, 5),
                     round(lo[2] + k0 * h - G[2] + C, 5)],
            'to': [round(lo[0] + (i1 + 1) * h - G[0] + C, 5),
                   round(lo[1] + (j1 + 1) * h - G[1] + C, 5),
                   round(lo[2] + (k1 + 1) * h - G[2] + C, 5)],
            'shade': True,
            'faces': {fc: dict(f) for fc in ('down', 'up', 'north', 'south', 'west', 'east')},
        })
    warn.append('mesh 元素「%s」→ 体素化 %d 格 → %d 块（%.4f 格/体素）'
                % (e.get('name'), len(best), len(out), h))
    return out


# ────────────────────────── 相邻面剔除 ──────────────────────────
DELTA = {
    'east': (1, 0, 0), 'west': (-1, 0, 0),
    'up': (0, 1, 0), 'down': (0, -1, 0),
    'south': (0, 0, 1), 'north': (0, 0, -1),
}


def rnd4(p):
    return (round(p[0], 4), round(p[1], 4), round(p[2], 4))


def cull_faces(items):
    """items=[(element, from_px, to_px)]；同尺寸立方体阵列里被邻居完全挡住的面删掉。

    只在「所有盒子尺寸一致」时启用（一一刃就是 301 个 1/6 立方体），否则原样返回。
    坐标在 bbmodel 里只存到 5 位小数（1/6 = 0.16667），所以比较一律按 4 位判等。
    """
    if len(items) < 2:
        return 0
    sz = sub(items[0][2], items[0][1])
    for _el, f, t in items:
        for k in range(3):
            if abs((t[k] - f[k]) - sz[k]) > 1e-4:
                return 0
    occ = set(rnd4(f) for _el, f, _t in items)
    dropped = 0
    for el, f, _t in items:
        for face in list(el['faces']):
            d = DELTA[face]
            nb = rnd4((f[0] + d[0] * sz[0], f[1] + d[1] * sz[1], f[2] + d[2] * sz[2]))
            if nb in occ:
                del el['faces'][face]
                dropped += 1
    return dropped


# ────────────────────────── 组装 ──────────────────────────
def export_item_textures(skin, texs):
    """源贴图第 0 帧 → textures/item/<name>.png（物品模型用）。"""
    from PIL import Image
    os.makedirs(ITEM_TEX_DIR, exist_ok=True)
    for idx, name in sorted(skin['tex'].items()):
        if idx in skin.get('skip_tex_export', ()):
            continue
        t = texs[idx]
        nf = skin['frames'][idx]
        im = Image.open(io.BytesIO(t['raw'])).convert('RGBA')
        w, h = im.size
        assert h % nf == 0, '%s 高度 %d 不是帧数 %d 的整数倍' % (name, h, nf)
        crop = im.crop((0, 0, w, h // nf))
        crop.save(os.path.join(ITEM_TEX_DIR, name + '.png'))
        print('  贴图 → item/%-24s %dx%d（源 %dx%d / %d 帧）'
              % (name + '.png', crop.width, crop.height, w, h, nf))


def build(skin):
    d = B.load(skin['bb'])
    texs = B.texture_info(d)
    bones, els = B.walk_model(d, set(B.SKINS[skin['bkey']]['keep']))

    wb = None
    for b in bones:
        if b['name'] == skin['bone']:
            wb = b
    assert wb is not None, '找不到武器骨「%s」' % skin['bone']

    # ── 作者第三人称姿势 → 武器相对手臂的刚体变换 (R, t)，单位 px ──
    if skin.get('pose_display'):
        # 握持冻结：静态物品模型的 hand 变换固定为已发布的 (display 旋转, 握点 G)。
        # kg 左轮原本取「待机」t=0，作者 2026-11-10 把待机动画删了（改成每段结尾
        # 即常态手持）；静态模型只是第三人称兜底/左手玩家用，冻结旧值避免重新
        # 生成时悄悄改姿势。Rw = F·D（与 build 末尾 D = Fᵀ·Rw 互逆），
        # t_w = H + F·T − R·G（与 build 里 G = Rᵀ·(H + F·T − t) 互逆）。
        dx, dy, dz = [float(v) for v in skin['pose_display']]
        Rw = mul3(F_ROT, mul3(mul3(axis_mat(0, dx), axis_mat(1, dy)), axis_mat(2, dz)))
        G0 = tuple(float(v) for v in skin['pose_grip'])
        T0 = tuple(float(v) for v in skin['third']['translation'])
        t_w = sub(add(H_ANCHOR, mv3(F_ROT, T0)), mv3(Rw, G0))
        pose = {'anim': '(冻结 display %s / grip %s)'
                        % (list(skin['pose_display']), list(skin['pose_grip'])),
                'length': 0.0, 'loop': False}
    else:
        Rw, t_w, pose = pose_rel(d, skin['pose_anim'], skin['arm'], skin['bone'])
    ov = _load_third_rel(skin['skin_id'])
    if ov is not None:
        Rw, t_w, _src = ov
        pose = dict(pose, override=_src)
    T = tuple(float(v) for v in skin['third']['translation'])
    # 反解「物品原点（item origin）对应武器上哪一点」
    #   H + F·T − R·G = t  ⇒  G = Rᵀ·(H + F·T − t)
    G = mv3(tr3(Rw), sub(add(H_ANCHOR, mv3(F_ROT, T)), t_w))
    if skin.get('aim'):
        raise SystemExit('aim 已废弃：朝向一律取作者第三人称动画，别再手调')
    if skin.get('grip'):
        raise SystemExit('grip 已废弃：握点由 G 反解，别再手填')

    warn = []
    elements = []
    pairs = []          # [(源元素, 生成的 element)]，只对合法旋转的元素
    grid = []           # [(element, from, to)]，相邻面剔除用
    for b in bones:
        if not is_under(bones, b, wb):
            continue
        for uid in b['elements']:
            src = els[uid]
            if src.get('type') == 'mesh':
                # 楔形/三棱柱零件 → 体素（K护手剑的剑格、柄头；3.4.85）
                elements.extend(voxelize_mesh(src, texs, skin, G, warn,
                                              **skin.get('mesh_voxel', {})))
                continue
            e = B.inflate_element(src)
            rot = tuple(float(c) for c in (e.get('rotation') or (0, 0, 0)))
            org = tuple(float(c) for c in (e.get('origin') or (0, 0, 0)))
            spec = rot_spec(rot)
            if spec == 'ILLEGAL':
                elements.extend(voxelize(e, rot, org, texs, skin, G, warn))
                continue
            el = cube_element(e, spec, org, texs, skin, G, warn)
            if el is None:
                continue
            pairs.append((e, el))
            grid.append((el, tuple(e['from']), tuple(e['to'])))
            elements.append(el)

    dropped = cull_faces(grid) if skin['cull'] else 0

    # ── 校验 1：原版白名单 ──────────────────────────────────────────
    angles = [e['rotation']['angle'] for e in elements if e.get('rotation')]
    bad = [a for a in angles if not any(abs(a - l) < 1e-9 for l in LEGAL)]
    assert not bad, '元素旋转角不在原版白名单：%r' % sorted(set(bad))

    # ── 校验 2：生成的元素角点 == 源模型角点（含元素级旋转），逐角 < 1e-3 ──
    worst = 0.0
    for src, el in pairs:
        want = set()
        for _face, pts, _tex in bk.cube_quads(src):
            for (x, y, z, _u, _v) in pts:
                want.add(rnd((x - G[0] + C, y - G[1] + C, z - G[2] + C)))
        got = set()
        f, t = el['from'], el['to']
        raw = [(x, y, z) for x in (f[0], t[0]) for y in (f[1], t[1]) for z in (f[2], t[2])]
        rot = el.get('rotation')
        for p in raw:
            if rot:
                p = gi.rot_axis(p, rot['origin'], 'xyz'.index(rot['axis']), rot['angle'])
            got.add(rnd(p))
        # 源模型可能关掉部分面（Blockbench 面贴图 null = 不渲染），那样 `want` 只是
        # 8 个角点的子集；所以只要求「want ⊆ got」，不要求角点数相等。
        assert 1 <= len(want) <= 8, '角点数不对（%d 个唯一角点）' % len(want)
        miss = want - got
        if miss:
            d0 = max(min(max(abs(a[k] - b[k]) for k in range(3)) for b in got) for a in miss)
            worst = max(worst, d0)
        assert not miss or worst < 1e-3, '元素「%s」角点偏差 %.2e' % (src.get('name'), worst)

    # ── display：D = F⁻¹·R ─────────────────────────────────────────
    D = mul3(tr3(F_ROT), Rw)
    chk = mul3(F_ROT, D)
    assert maxabs(chk, Rw) < 1e-9, 'F·D ≠ R（%.2e）' % maxabs(chk, Rw)
    rx, ry, rz = euler_xyz_deg(D)
    back = mul3(mul3(axis_mat(0, rx), axis_mat(1, ry)), axis_mat(2, rz))
    assert maxabs(back, D) < 1e-9, '欧拉分解不可逆（%.2e）' % maxabs(back, D)

    # ── 校验 3：整条链逐点还原作者的第三人称姿势 ────────────────────
    # 物品链：p_item → C 中心；最终 p_world = H + F·(T + D·S·(p_item − C))
    # 作者侧：p（模型本地 px）→ R·p + t
    S = float(skin['third']['scale'])
    worst_chain = 0.0
    for src, el in pairs:
        want = set()
        for _face, pts, _tex in bk.cube_quads(src):
            for (x, y, z, _u, _v) in pts:
                want.add(rnd(add(mv3(Rw, (x, y, z)), t_w)))
        got = set()
        f, t = el['from'], el['to']
        raw = [(x, y, z) for x in (f[0], t[0]) for y in (f[1], t[1]) for z in (f[2], t[2])]
        rot_e = el.get('rotation')
        if rot_e:
            raw = [gi.rot_axis(p, rot_e['origin'], 'xyz'.index(rot_e['axis']), rot_e['angle'])
                   for p in raw]
        for p in raw:
            q = mv3(D, ((p[0] - C) * S, (p[1] - C) * S, (p[2] - C) * S))
            got.add(rnd(add(H_ANCHOR, mv3(F_ROT, add(T, q)))))
        assert 1 <= len(want) <= 8, '逐点校验角点数异常（%d 个唯一角点）' % len(want)
        miss = want - got
        if miss:
            d0 = max(min(max(abs(a[k] - b[k]) for k in range(3)) for b in got) for a in miss)
            worst_chain = max(worst_chain, d0)
    if pairs:
        assert worst_chain < 2e-3, '第三人称姿势逐点偏差过大：%.2e' % worst_chain

    # 握点：G 在作者姿势里的落点必须正好是原版手部锚点 H + F·T
    grip_world = add(mv3(Rw, G), t_w)
    want_grip = add(H_ANCHOR, mv3(F_ROT, T))
    assert max(abs(grip_world[k] - want_grip[k]) for k in range(3)) < 1e-9, \
        'G 反解失败：%s ≠ %s' % (grip_world, want_grip)

    return dict(skin=skin, R=Rw, R_static_entry=None, Rw=Rw, D=(rx, ry, rz),
                elements=elements, G=G, T=T, t_w=t_w, pose=pose,
                warn=warn, dropped=dropped, worst=worst, worst_chain=worst_chain,
                texs=texs, grip_world=grip_world)


def write_model(skin, D, elements):
    keys = sorted(skin['tex'].items())
    textures = {'particle': 'western_cowboy:item/%s' % skin['tex'][keys[0][0]]}
    for idx, nm in keys:
        textures[nm] = 'western_cowboy:item/%s' % nm

    # 元素角点（含 element 自身的 rotation），物品空间 0..16
    corners = []
    for el in elements:
        f, t = el['from'], el['to']
        rot = el.get('rotation')
        for x in (f[0], t[0]):
            for y in (f[1], t[1]):
                for z in (f[2], t[2]):
                    p = (x, y, z)
                    if rot:
                        p = gi.rot_axis(p, rot['origin'], 'xyz'.index(rot['axis']), rot['angle'])
                    corners.append(p)
    lo = [min(p[k] for p in corners) for k in range(3)]
    hi = [max(p[k] for p in corners) for k in range(3)]
    ext = [hi[k] - lo[k] for k in range(3)]
    ctr = [(hi[k] + lo[k]) * 0.5 for k in range(3)]

    # GUI：把整把武器摆正、居中、填满图标框。
    # Minecraft 的 display 变换序 = 平移 → Rz → Ry → Rx → 缩放，作用在
    # (元素坐标 − 8) 上（物品渲染器随后再 translate(-0.5,-0.5,-0.5)），
    # 所以先把角点按同样的顺序转 gui_rot、再按**转完以后**的包围盒求中心与缩放——
    # 任意角度都能摆正。gui_rot 默认 0（正对相机）；kg 左轮用 [0,90,0]
    # 让图标看到**侧面**（正对相机时看到的是枪尾，用户 2026-11-10 反馈）。
    grx, gry, grz = [float(v) for v in skin.get('gui_rot', (0.0, 0.0, 0.0))]
    Rg = mul3(mul3(axis_mat(2, grz), axis_mat(1, gry)), axis_mat(0, grx))
    rc = [mv3(Rg, (p[0] - C, p[1] - C, p[2] - C)) for p in corners]
    rlo = [min(p[k] for p in rc) for k in range(3)]
    rhi = [max(p[k] for p in rc) for k in range(3)]
    rext = [rhi[k] - rlo[k] for k in range(3)]
    rctr = [(rhi[k] + rlo[k]) * 0.5 for k in range(3)]
    gs = 14.0 / max(rext[0], rext[1], 1e-6)
    gui = {'rotation': [round(grx, 4), round(gry, 4), round(grz, 4)],
           'translation': [round(-gs * rctr[0], 4), round(-gs * rctr[1], 4), 0],
           'scale': [round(gs, 4)] * 3}

    T = [float(v) for v in skin['third']['translation']]
    S = float(skin['third']['scale'])
    hand = {'rotation': [round(v, 6) for v in D],
            'translation': T, 'scale': [S, S, S]}
    model = {
        'credit': '%s —— 由 tools/gen_yiyi_blade_item_models.py 从模型静止姿态生成，请勿手改'
                  % skin['skin_id'],
        'ambientocclusion': False,
        'gui_light': 'front',
        'textures': textures,
        'elements': elements,
        'display': {
            'thirdperson_righthand': hand,
            'thirdperson_lefthand': hand,
            'firstperson_righthand': hand,
            'firstperson_lefthand': hand,
            'gui': gui,
            'ground': {'rotation': [0, 0, 0], 'translation': [0, 2, 0], 'scale': [0.5, 0.5, 0.5]},
            'fixed': {'rotation': [0, 0, 0], 'translation': [0, 0, 0], 'scale': [1.0, 1.0, 1.0]},
            'head': {'rotation': [0, 0, 0], 'translation': [0, 0, 0], 'scale': [1.0, 1.0, 1.0]},
        },
    }
    out = os.path.join(MODEL_ROOT, skin['type'])
    os.makedirs(out, exist_ok=True)
    paths = [os.path.join(out, skin['skin_id'] + '.json'),
             os.path.join(out, skin['skin_id'] + '_in_hand.json')]
    for p in paths:
        with open(p, 'w', encoding='utf-8') as f:
            json.dump(model, f, ensure_ascii=False, indent=2)
            f.write('\n')
    return paths, (lo, hi, ctr, gs, gui)


# ────────────────────────── 预览光栅器 ──────────────────────────
def basis(az_deg, el_deg):
    az, el = math.radians(az_deg), math.radians(el_deg)
    d = (math.sin(az) * math.cos(el), -math.sin(el), math.cos(az) * math.cos(el))
    up = (0.0, 1.0, 0.0)
    if abs(d[1]) > 0.99:
        up = (0.0, 0.0, -1.0)
    r = gi.norm(gi.cross(d, up))
    u = gi.cross(r, d)
    return d, r, u


def raster(quads, texes, cam, size, span, center, bg=(26, 28, 34)):
    d, r, u = cam
    depth = [-1e30] * (size * size)
    img = [bg + (255,)] * (size * size)
    sc = size / 2.0 / span
    for key, q in quads:
        tex = texes[key]
        pts = []
        for (x, y, z, uu, vv) in q:
            p = (x - center[0], y - center[1], z - center[2])
            pts.append((size / 2.0 + dot(p, r) * sc, size / 2.0 - dot(p, u) * sc,
                        -dot(p, d), uu, vv))
        n = gi.norm(gi.cross(gi.sub(q[1][:3], q[0][:3]), gi.sub(q[2][:3], q[0][:3])))
        if dot(n, d) > 0:
            continue
        for tri in ((0, 1, 2), (0, 2, 3)):
            a, b, c = pts[tri[0]], pts[tri[1]], pts[tri[2]]
            area = (b[0] - a[0]) * (c[1] - a[1]) - (c[0] - a[0]) * (b[1] - a[1])
            if abs(area) < 1e-9:
                continue
            inv = 1.0 / area
            for py in range(max(0, int(min(a[1], b[1], c[1]))),
                            min(size - 1, int(max(a[1], b[1], c[1])) + 1)):
                for pxx in range(max(0, int(min(a[0], b[0], c[0]))),
                                 min(size - 1, int(max(a[0], b[0], c[0])) + 1)):
                    cx, cy = pxx + 0.5, py + 0.5
                    w0 = ((b[0] - cx) * (c[1] - cy) - (c[0] - cx) * (b[1] - cy)) * inv
                    w1 = ((c[0] - cx) * (a[1] - cy) - (a[0] - cx) * (c[1] - cy)) * inv
                    w2 = 1.0 - w0 - w1
                    if w0 < -1e-6 or w1 < -1e-6 or w2 < -1e-6:
                        continue
                    dz = w0 * a[2] + w1 * b[2] + w2 * c[2]
                    i = py * size + pxx
                    if dz <= depth[i]:
                        continue
                    uu = w0 * a[3] + w1 * b[3] + w2 * c[3]
                    vv = w0 * a[4] + w1 * b[4] + w2 * c[4]
                    sr, sg, sb, sa = gi.sample(tex, uu, vv)
                    if sa < 26:
                        continue
                    depth[i] = dz
                    img[i] = (int(sr), int(sg), int(sb), 255)
    out = bytearray(size * size * 4)
    for i, p in enumerate(img):
        out[i * 4:i * 4 + 4] = bytes(p)
    return out


def write_png(name, buf, w, h):
    os.makedirs(PREVIEW_DIR, exist_ok=True)
    pu.png_write_rgba(os.path.join(PREVIEW_DIR, name), w, h, buf)


def sheet(name, panels, size, gap=8):
    n = len(panels)
    W = size * n + gap * (n - 1)
    out = bytearray(W * size * 4)
    for y in range(size):
        for x in range(W):
            i = (y * W + x) * 4
            out[i:i + 4] = bytes((46, 48, 54, 255))
    for k, src in enumerate(panels):
        ox = k * (size + gap)
        for y in range(size):
            for x in range(size):
                i = (y * size + x) * 4
                j = (y * W + ox + x) * 4
                out[j:j + 4] = src[i:i + 4]
    write_png(name, out, W, size)


def _checker(w, h):
    px = []
    for y in range(h):
        for x in range(w):
            px.append((226, 206, 128, 255) if ((x // 4) + (y // 4)) % 2
                      else (140, 122, 66, 255))
    return px


def _solid(w, h, col):
    return [tuple(col)] * (w * h)


BOX_FACES = {
    'north': ((0, 1, 0), (1, 1, 0), (1, 0, 0), (0, 0, 0)),
    'south': ((1, 1, 1), (0, 1, 1), (0, 0, 1), (1, 0, 1)),
    'east': ((1, 1, 0), (1, 1, 1), (1, 0, 1), (1, 0, 0)),
    'west': ((0, 1, 1), (0, 1, 0), (0, 0, 0), (0, 0, 1)),
    'up': ((0, 1, 1), (1, 1, 1), (1, 1, 0), (0, 1, 0)),
    'down': ((0, 0, 0), (1, 0, 0), (1, 0, 1), (0, 0, 1)),
}


def box_quads(lo, hi, key, skip=()):
    out = []
    for fc, corners in BOX_FACES.items():
        if fc in skip:
            continue
        pts = []
        for c in corners:
            pts.append(((lo[0] if c[0] == 0 else hi[0]), (lo[1] if c[1] == 0 else hi[1]),
                        (lo[2] if c[2] == 0 else hi[2]), 0.5, 0.5))
        out.append((key, pts))
    return out


def wire_box(lo, hi, key, r=0.3):
    """12 条棱画成细长方体：实心方块会把手里的武器整个挡住，线框才看得见握点。"""
    out = []
    for y in (lo[1], hi[1]):
        for z in (lo[2], hi[2]):
            out += box_quads((lo[0], y - r, z - r), (hi[0], y + r, z + r), key)
    for x in (lo[0], hi[0]):
        for z in (lo[2], hi[2]):
            out += box_quads((x - r, lo[1], z - r), (x + r, hi[1], z + r), key)
    for x in (lo[0], hi[0]):
        for y in (lo[1], hi[1]):
            out += box_quads((x - r, y - r, lo[2]), (x + r, y + r, hi[2]), key)
    return out


def preview_item(skin, D, elements, info):
    os.makedirs(PREVIEW_DIR, exist_ok=True)
    texes = {}
    for idx, nm in skin['tex'].items():
        with open(os.path.join(ITEM_TEX_DIR, nm + '.png'), 'rb') as f:
            texes[nm] = pu.png_decode(f.read())
    texes['arm'] = (1, 1, _solid(1, 1, (96, 118, 158, 255)))
    texes['ref'] = (16, 16, _checker(16, 16))

    quads = gi.element_quads({'elements': elements})
    lo, hi, ctr, gs, gui = info

    # ── GUI：按 display.gui 逐字复刻（缩放 → 旋转 → 平移），与游戏内图标同源 ──
    gr = gui['rotation']
    Rg = mul3(mul3(axis_mat(2, gr[2]), axis_mat(1, gr[1])), axis_mat(0, gr[0]))
    gt = gui['translation']
    gsc = gui['scale'][0]
    gq = []
    for key, q in quads:
        out = []
        for v in q:
            w = mv3(Rg, ((v[0] - C) * gsc, (v[1] - C) * gsc, (v[2] - C) * gsc))
            out.append((C + gt[0] + w[0], C + gt[1] + w[1], w[2], v[3], v[4]))
        gq.append((key, out))
    xs = [v[0] for _k, q in gq for v in q]
    ys = [v[1] for _k, q in gq for v in q]
    span = max(max(xs) - min(xs), max(ys) - min(ys)) * 0.5 * 1.12
    img = raster(gq, texes, basis(0.0, 0.0), 256, span,
                 ((min(xs) + max(xs)) * 0.5, (min(ys) + max(ys)) * 0.5, 0.0))
    write_png('gui_%s.png' % skin['skin_id'], img, 256, 256)

    # ── 第三人称：原版手部帧 + display，画出手臂线框对照 ──
    # 面板 a = 本模型；面板 b = 上游球棒的平面贴图（同一机位/取景）→ 落点是否一致一眼可见
    T = skin['third']['translation']
    S = skin['third']['scale']
    dd = mul3(mul3(axis_mat(0, D[0]), axis_mat(1, D[1])), axis_mat(2, D[2]))

    def xf(p, H=H_ANCHOR):
        q = mv3(dd, ((p[0] - C) * S, (p[1] - C) * S, (p[2] - C) * S))
        return add(H, mv3(F_ROT, (q[0] + T[0], q[1] + T[1], q[2] + T[2])))

    hand = [(k, [xf((v[0], v[1], v[2])) + (v[3], v[4]) for v in q]) for k, q in quads]

    # 上游球棒皮肤：item/generated 平面图（16×16），rotation [0,−90,0] / translation [0,2,0] / scale 0.6
    Dref = axis_mat(1, -90.0)
    ref = []
    for z in (C - 0.5, C + 0.5):
        pts = [(0, 0, z, 0, 1), (16, 0, z, 1, 1), (16, 16, z, 1, 0), (0, 16, z, 0, 0)]
        out = []
        for (x, y, zz, uu, vv) in pts:
            q = mv3(Dref, ((x - C) * 0.6, (y - C) * 0.6, (zz - C) * 0.6))
            out.append(add(H_ANCHOR, mv3(F_ROT, (q[0], q[1] + 2.0, q[2]))) + (uu, vv))
        ref.append(('ref', out))

    # 手臂线框（作者模型里的真实方块）：右臂 x4..8 y12..24 z−2..2；左手 x−8..−4（球棒双手握）
    arms = [((4.0, 12.0, -2.0), (8.0, 24.0, 2.0))]
    if skin['type'] == 'bat':
        arms.append(((-8.0, 12.0, -2.0), (-4.0, 24.0, 2.0)))
    arm = []
    for alo, ahi in arms:
        arm += wire_box(alo, ahi, 'arm')

    cam = basis(-38.0, 10.0)
    scene = arm + hand + ref
    lo2 = [1e30] * 3
    hi2 = [-1e30] * 3
    for _k, q in scene:
        for v in q:
            for k in range(3):
                lo2[k] = min(lo2[k], v[k])
                hi2[k] = max(hi2[k], v[k])
    cen = [(hi2[k] + lo2[k]) * 0.5 for k in range(3)]
    sp = max(hi2[k] - lo2[k] for k in range(2)) * 0.5 * 1.1
    a = raster(arm + hand, texes, cam, 320, sp, cen)
    b = raster(arm + ref, texes, cam, 320, sp, cen)
    sheet('third_%s.png' % skin['skin_id'], [a, b], 320)
    print('  预览 → %s/gui_%s.png, third_%s.png（线框=手臂，左=本模型，右=上游球棒平面图）'
          % (PREVIEW_DIR, skin['skin_id'], skin['skin_id']))


# ────────────────────────── 第一人称预览（读回烘焙好的 .txt） ──────────────────────────
ARM_FALLBACK = (96, 118, 158, 255)


def _fp_texes(groups):
    import preview_npc_model as pv
    cache = {}
    texes = {}
    for gid, g in groups.items():
        rl = g['tex']
        if rl in cache:
            texes[gid] = cache[rl]
            continue
        p = os.path.join(pv.ASSETS, *rl.split(':')[1].split('/'))
        if os.path.exists(p):
            with open(p, 'rb') as f:
                cache[rl] = pv.png_decode(f.read())
        else:                                   # 手臂占位 RL（运行时换成玩家皮肤）
            cache[rl] = (64, 64, _solid(64, 64, ARM_FALLBACK))
        texes[gid] = cache[rl]
    return texes


def preview_fp(key, times, out):
    import bb_anim as ba
    import preview_npc_model as pv
    txt = os.path.join(ASSETS, 'western_cowboy', key + '.txt')
    if not os.path.exists(txt):
        return
    bounds, (length, loop), bones, tracks, parts, groups, quads = pv.parse_txt(txt)
    tt = {k: ba.Track(v, loop_neighbor=(loop == 'loop'), bid=k[0], chan=k[1])
          for k, v in tracks.items()}
    texes = _fp_texes(groups)
    pv.BPP = 4
    pv.ICON = True
    N = 300
    W = N * len(times)
    buf = bytearray(W * N * 4)
    depth = [1e9] * (W * N)
    view = pv.View((0.0, 1.62, 0.0), (0.0, 1.55, -1.0), N, N, fov=70.0)
    for ti, t in enumerate(times):
        mats = pv.bone_mats(bones, tt, t)
        pq = []
        for gid, q in quads:
            m = mats[parts[gid]]
            vs5 = []
            for v in q:
                p = pv.xf(m, (v[0], v[1], v[2]))
                vs5.append((p[0], p[1], p[2], v[3], v[4]))
            pq.append((gid, vs5))
        pv.render_frame(view, pq, texes, buf, depth, ti * N, 0, W)
    write_png(out, bytes(buf), W, N)
    print('  第一人称预览 → %s（%s，t=%s）'
          % (os.path.join(PREVIEW_DIR, out), key, ','.join('%.2f' % t for t in times)))


def main():
    os.makedirs(PREVIEW_DIR, exist_ok=True)
    out = {}
    only = [a for a in sys.argv[1:] if not a.startswith('-')]
    for key, skin in SKINS.items():
        if only and key not in only:
            continue
        print('=' * 78)
        print('%s → %s/%s' % (key, skin['type'], skin['skin_id']))
        r = build(skin)
        for w in r['warn']:
            print('  ! %s' % w)
        export_item_textures(skin, r['texs'])
        paths, info = write_model(skin, r['D'], r['elements'])
        lo, hi, ctr, gs, gui = info
        po = r['pose']
        print('  参考姿势 = 动画「%s」（%gs，%s）' % (po['anim'], po['length'], 'loop' if po['loop'] else 'once'))
        if po.get('override'):
            print('  ★ 握持已用作者手改的参考覆盖：%s' % po['override'])
        print('  R（武器骨相对手臂的旋转，作者姿势）:')
        for row in r['Rw']:
            print('     %s' % '  '.join('%9.5f' % v for v in row))
        print('  t（武器骨相对手臂的平移）= (%.5f, %.5f, %.5f) px' % r['t_w'])
        print('  display 旋转 D = Finv*R = [%.4f, %.4f, %.4f] 度（F*D = R 已验证）' % r['D'])
        print('  反解握点 G = (%.5f, %.5f, %.5f) px' % r['G'])
        print('  物品空间 AABB x %.3f..%.3f  y %.3f..%.3f  z %.3f..%.3f  → gui scale %.3f'
              % (lo[0], hi[0], lo[1], hi[1], lo[2], hi[2], gs))
        print('  %d elements（相邻面剔除 %d 面），角点最大偏差 %.1e；'
              '整链还原最大偏差 %.1e'
              % (len(r['elements']), r['dropped'], r['worst'], r['worst_chain']))
        gw = r['grip_world']
        print('  握点落点 = (%.4f, %.4f, %.4f) px；相对手部锚点 H(%g,%g,%g) = (%.4f, %.4f, %.4f) px'
              % (gw[0], gw[1], gw[2], H_ANCHOR[0], H_ANCHOR[1], H_ANCHOR[2],
                 gw[0] - H_ANCHOR[0], gw[1] - H_ANCHOR[1], gw[2] - H_ANCHOR[2]))
        for p in paths:
            print('  写出 %s（%d B）' % (p, os.path.getsize(p)))
        preview_item(skin, r['D'], r['elements'], info)
        out[key] = r

    preview_fp('yiyi_blade_hold',
               (0.0, 0.5, 1.0, 1.6), 'fp_yiyi_blade_hold.png')
    preview_fp('yiyi_holy_blade_idle',
               (0.0, 0.3, 0.6, 0.9), 'fp_yiyi_holy_blade_idle.png')
    preview_fp('yiyi_holy_blade_swing',
               (0.0, 0.25, 0.5, 0.75), 'fp_yiyi_holy_blade_swing.png')


if __name__ == '__main__':
    main()
