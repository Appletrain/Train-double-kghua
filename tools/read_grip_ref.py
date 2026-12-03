# -*- coding: utf-8 -*-
"""读回作者改过的「第三人称握持参考」.bbmodel → 新的 (Rw, t_w)。

不再假设「只动了武器组的 origin/rotation」——Blockbench 拖动组时会把平移
**烘进子元素的 from/to**，所以这里直接从几何反解刚体变换：

    对武器子树里的每个方块角点，取
        源坐标 p（作者原始模型，`bk.cube_quads` 口径，含元素级旋转）
        参考模型里的世界坐标 w（按 Blockbench 组语义 T(O)·R·T(-O) 逐级相乘）
    组旋转 R' 就是映射的线性部分（元素自身的旋转两侧口径一致），
    平移取最小二乘 t = mean(w − R'·p)，再用逐点残差验证「整组确实是刚体」。

用法：
    python read_grip_ref.py <bbmodel 路径> [--write]

`--write` 会写 tools/third_rel_<skin>.json，gen_yiyi_blade_item_models.py 见到就用它
代替作者「第三人称」动画里解出来的值。
"""
import json
import os
import sys

TOOLS = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, TOOLS)

import bake_npc_model as bn               # noqa: E402
import bake_yiyi_blade_skins as B         # noqa: E402
import bake_yiyi_knife as bk              # noqa: E402
import gen_yiyi_blade_item_models as G    # noqa: E402

TOL = 2e-3          # px，逐角点残差上限


def xf_px(m, p):
    q = bn.xform(m, (p[0] * bn.UNIT, p[1] * bn.UNIT, p[2] * bn.UNIT))
    return (q[0] / bn.UNIT, q[1] / bn.UNIT, q[2] / bn.UNIT)


def inv_rigid(m):
    """4×4 列主序刚体矩阵求逆（Rᵀ, −Rᵀt）。"""
    R = [[m[0], m[4], m[8]], [m[1], m[5], m[9]], [m[2], m[6], m[10]]]
    t = (m[12], m[13], m[14])
    out = [0.0] * 16
    for c in range(3):
        for r in range(3):
            out[c * 4 + r] = R[c][r]               # 转置
    for r in range(3):
        out[12 + r] = -sum(R[c][r] * t[c] for c in range(3))
    out[15] = 1.0
    return out


def m3_of_deg(rot):
    m = bn.euler_zyx(rot[0], rot[1], rot[2])
    return [[m[0], m[4], m[8]], [m[1], m[5], m[9]], [m[2], m[6], m[10]]]


def mv(R, v):
    return tuple(sum(R[i][k] * v[k] for k in range(3)) for i in range(3))


def add(a, b):
    return tuple(a[k] + b[k] for k in range(3))


def sub(a, b):
    return tuple(a[k] - b[k] for k in range(3))


def corners(el):
    out = []
    for _f, q, _t in bk.cube_quads(el):
        for (x, y, z, _u, _v) in q:
            out.append((x, y, z))
    return out


def identify(model):
    """按模型名尾部的 skin_id 认出是哪张皮肤。"""
    nm = model.get('name') or ''
    for key, skin in G.SKINS.items():
        if skin['skin_id'] in nm:
            return key, skin
    raise SystemExit('认不出这是哪张皮肤（模型名 %r）' % nm)


def walk_src(model, root_name):
    """源模型：武器子树里的方块元素（原始坐标口径），按 DFS 顺序。"""
    gb = {g['uuid']: g for g in model['groups']}
    es = {e['uuid']: e for e in model['elements']}
    out = []

    def rec(items, in_w):
        for it in items:
            if isinstance(it, str):
                if in_w and 'from' in es[it]:
                    out.append(es[it])
            else:
                g = gb[it['uuid']]
                rec(it.get('children', []), in_w or g['name'].startswith(root_name))

    rec(model['outliner'], False)
    return out


def walk_world(model, root_name):
    """参考模型：武器子树里的方块元素 + 其所属组的累积世界矩阵，按 DFS 顺序。
    另返回 {组名: 世界矩阵}（要拿 Right Arm 把世界坐标换回「相对手臂」）。"""
    gb = {g['uuid']: g for g in model['groups']}
    es = {e['uuid']: e for e in model['elements']}
    ident = bn.bone_matrix((0.0, 0.0, 0.0), (0.0, 0.0, 0.0), (0.0, 0.0, 0.0), (1.0, 1.0, 1.0))
    out = []
    worlds = {}

    def rec(items, parent_m, in_w):
        for it in items:
            if isinstance(it, str):
                if in_w and 'from' in es[it]:
                    out.append((es[it], parent_m))
            else:
                g = gb[it['uuid']]
                m = bn.mat_mul(parent_m, bn.bone_matrix(
                    g['origin'], (0.0, 0.0, 0.0), g['rotation'], (1.0, 1.0, 1.0)))
                worlds[g['name']] = m
                rec(it.get('children', []), m, in_w or g['name'].startswith(root_name))

    rec(model['outliner'], ident, False)
    return out, worlds


def weapon_group(ref, root_name):
    hit = [g for g in ref['groups'] if g['name'].startswith(root_name)]
    assert len(hit) == 1, '武器组命中 %d 个' % len(hit)
    return hit[0]


def main():
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    path = sys.argv[1]
    write = '--write' in sys.argv[2:]
    with open(path, encoding='utf-8') as f:
        ref = json.load(f)

    key, skin = identify(ref)
    r = G.build(skin)
    Rw0, t_w0, Gp0 = r['R'], r['t_w'], r['G']

    src = B.load(skin['bb'])
    s_els = walk_src(src, skin['bone'])
    r_els, worlds = walk_world(ref, skin['bone'])
    assert len(s_els) == len(r_els), \
        '武器元素数量变了（%d → %d）：是不是加了/删了方块？' % (len(s_els), len(r_els))

    # 参考模型里右臂是摆好姿势的（[18,0,0]），(Rw,t_w) 要的是「相对手臂」，
    # 所以先把世界坐标乘 inv(M_arm) 换回手臂空间。
    assert 'Right Arm' in worlds, '参考模型里没有 Right Arm'
    inv_arm = inv_rigid(worlds['Right Arm'])

    wg = weapon_group(ref, skin['bone'])
    Rw = m3_of_deg(tuple(float(c) for c in wg['rotation']))

    ps, ws = [], []
    for s_el, (n_el, m) in zip(s_els, r_els):
        for p, q in zip(corners(B.inflate_element(s_el)), corners(n_el)):
            ps.append(p)
            ws.append(xf_px(inv_arm, xf_px(m, q)))
    assert len(ps) == len(ws) and ps, '没有可用的武器角点'

    # t = mean(w − R·p)
    t = [0.0, 0.0, 0.0]
    for p, w in zip(ps, ws):
        rp = mv(Rw, p)
        for k in range(3):
            t[k] += w[k] - rp[k]
    t = tuple(v / len(ps) for v in t)

    worst = 0.0
    for p, w in zip(ps, ws):
        q = add(mv(Rw, p), t)
        worst = max(worst, max(abs(w[k] - q[k]) for k in range(3)))
    if worst > TOL:
        print('！对不上：逐角点残差 %.3f px（容差 %.0e）' % (worst, TOL))
        print('  武器子树不是整体刚体移动 —— 多半是动了组里面的子组/单个方块。')
        print('  只拖/转最外层那个【】组才能反解；或者把改法说一下我另算。')
        raise SystemExit(2)

    print('皮肤        : %s' % skin['skin_id'])
    print('反解校验    : 逐角点残差 %.3e px（容差 %.0e，%d 个角点）' % (worst, TOL, len(ps)))
    print('Rw (3×3)    :')
    for row in Rw:
        print('              [%12.7f, %12.7f, %12.7f]' % tuple(row))
    print('t_w (px)    : (%.7f, %.7f, %.7f)' % t)
    print('握点 G (px) : (%.7f, %.7f, %.7f)   （武器上落到手掌 H 的那一点）'
          % G.mv3(G.tr3(Rw), G.sub(G.H_ANCHOR, t)))
    print('相对旧值    : |ΔRw| 最大 %.4f，|Δt_w| %.3f px'
          % (max(abs(Rw[i][j] - Rw0[i][j]) for i in range(3) for j in range(3)),
             max(abs(t[k] - t_w0[k]) for k in range(3))))

    if write:
        p = os.path.join(TOOLS, 'third_rel_%s.json' % skin['skin_id'])
        with open(p, 'w', encoding='utf-8') as f:
            json.dump({'skin': skin['skin_id'], 'Rw': Rw, 't_w': list(t),
                       'source': os.path.basename(path)}, f, ensure_ascii=False, indent=2)
        print('已写出 → %s' % p)


if __name__ == '__main__':
    main()
