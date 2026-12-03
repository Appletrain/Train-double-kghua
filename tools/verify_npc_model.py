#!/usr/bin/env python3
"""NPC 模型烘焙产物离线校验（S3-1 发版门；S3-2 落地后 Java 常量段自动转绿）。

一句话：把 bbmodel 源、npc_model.txt、两张手机贴图、物品图标四方对齐，任何一项不符即非零退出。
另有一层运行时第二实现 = preview_npc_model.py（只吃 txt 求值渲染，人眼对照）；本脚本补的是
「txt 是否忠实于源」的数据级对照。

检查面：
  1) 结构：8 骨骼/父子/枢轴(px÷16=格) ↔ outliner 源；组=gid 首现序（骨×贴图）；# part 映射；
     quad 行序（骨 DFS×元素序×面序）逐行 gid 对齐；每 gid 面数、总面数、退化三角形数 ↔ 源逐元素；
  2) 贴图：textures/block/npc_phone_{0,1}.png 与 bbmodel 内嵌 base64 逐字节相等、物理 64×64/256×256；
     tex1 按 uv 空间 32（÷32）归一——由该组 UV 上界 >0.2 反证（若误用 ÷256 上界必 ≤0.125）；
     物品图标 textures/item/npc_model.png 存在且 128×128；
  3) 几何：quad 行 21 字段；cube 面「顶点集=面矩形四角、UV 集=uv 矩形四角（÷uv 空间）」；
     mesh 面「UV 顺序逐一相等、顶点在 origin±|v_rel| 球内」；静止包围盒=# bounds 且
     |x|,|z|≤0.53、y_min≈0、y_max∈[1.95,2.06]；全部 UV∈[0,1]；
  3b) 绕序门：cube 六面顶点序外向（前三顶点叉乘 vs 六向表 dot>0，72 面全覆盖）、mesh 逐面保源
     顶点序（源世界顶点 origin+R·v 叉乘 vs txt 叉乘 dot>0）——10-06 与 bake up 面逆序同批落地；
  4) 动画：# anim 长度/loop ↔ 源；每条 track 逐键 (t, xyz, interp) 与源 animator 完全一致（排序后序比）、
     时间单调、首≥0 末≤length；轨道骨骼集合=骨骼表集合（每骨至少一轨）；# units 行存在且 pos=px
     （运行时 POS_UNIT=1/16 的校准标记）；
  5) Java 对齐（S3-2 落地前 SKIP）：NpcModelData.java 引用 npc_model.txt+POS_UNIT=1/16，
     且不硬编码贴图名（RL 只来自 txt 组头——组头贴图集合 = {npc_phone_0, _1} 另由 §2 校验）。

用法: python tools/verify_npc_model.py
"""
import base64
import glob
import json
import os
import struct
import sys

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)                       # cowboy_build_src
ASSETS = os.path.join(ROOT, "src", "main", "resources", "assets", "western_cowboy")
TXT = os.path.join(ASSETS, "npc_model.txt")
BB = os.path.join(os.path.dirname(ROOT), "npc模型动画", "玩手机摸鱼.bbmodel")
ICON = os.path.join(ASSETS, "textures", "item", "npc_model.png")
UNIT = 1.0 / 16.0
TOL = 2e-6                     # txt 6 位小数舍入上限 5e-7，留 4 倍余量
GATE_XZ = 0.53                 # 烘焙自检同门（bake_npc_model.GATE_XZ）
GATE_YMAX = (1.95, 2.06)
FACE_ORDER = ("north", "east", "south", "west", "up", "down")   # 与烘焙器同序（配对 1:1 用）
TEX_RL = {0: "western_cowboy:textures/block/npc_phone_0.png",
          1: "western_cowboy:textures/block/npc_phone_1.png"}

FAILS = []
SKIPS = []


def ok(name, cond, detail=""):
    print(("  PASS  " if cond else "  FAIL  ") + name + ("" if cond else "   <- " + detail))
    if not cond:
        FAILS.append(name)


def skip(name, why):
    print("  SKIP  %s（%s）" % (name, why))
    SKIPS.append(name)


def near(a, b, tol=TOL):
    return abs(a - b) <= tol


def near3(a, b, tol=TOL):
    return all(near(x, y, tol) for x, y in zip(a, b))


def match_multiset(exp, got, tol=TOL):
    """小集合容差贪心配对（每项恰用一次）。"""
    used = [False] * len(got)
    for e in exp:
        hit = False
        for i, g in enumerate(got):
            if not used[i] and near3(e, g, tol):
                used[i] = True
                hit = True
                break
        if not hit:
            return False
    return True


def png_dims(raw):
    assert raw[:8] == b"\x89PNG\r\n\x1a\n"
    w, h = struct.unpack(">II", raw[16:24])
    return w, h


def rotate_zyx(v, rot):
    """Blockbench euler_order 'ZYX'（R = Rz·Ry·Rx，Rx 最先作用；度）作用于 v——与 bake.euler_zyx
    同语义的独立复刻（绕序门用；bake 侧为矩阵乘，本处为显式三次轴旋转）。"""
    import math
    x, y, z = v
    a, b, c = math.radians(rot[0]), math.radians(rot[1]), math.radians(rot[2])
    ca, sa = math.cos(a), math.sin(a)
    cb, sb = math.cos(b), math.sin(b)
    cc, sc = math.cos(c), math.sin(c)
    y, z = ca * y - sa * z, sa * y + ca * z          # Rx（最先作用）
    x, z = cb * x + sb * z, -sb * x + cb * z         # Ry
    x, y = cc * x - sc * y, sc * x + cc * y          # Rz
    return (x, y, z)


# ────────────────────────── 源（bbmodel）结构重建 ──────────────────────────
def load_src():
    with open(BB, encoding="utf-8") as f:
        d = json.load(f)
    groups_by_uuid = {g["uuid"]: g for g in d["groups"]}
    els_by_uuid = {e["uuid"]: e for e in d["elements"]}
    bones = []

    def walk(items, parent):
        for it in items:
            if isinstance(it, str):
                bones[parent]["elements"].append(it)
            else:
                g = groups_by_uuid[it["uuid"]]
                bones.append({"id": len(bones), "parent": parent, "name": g.get("name"),
                              "uuid": g["uuid"],
                              "pivot_px": tuple(float(c) for c in g["origin"]), "elements": []})
                walk(it.get("children", []), len(bones) - 1)

    walk(d["outliner"], -1)
    texs = {}
    for t in d["textures"]:
        b64 = t["source"].split(",", 1)[1]
        raw = base64.b64decode(b64 + "=" * (-len(b64) % 4))
        texs[int(t["id"])] = {"raw": raw, "dims": png_dims(raw),
                              "uv": (int(t["uv_width"]), int(t["uv_height"]))}
    return d, bones, els_by_uuid, texs


def src_quad_specs(bones, els_by_uuid):
    """按烘焙器同序重建期望 quad 规格：[(kind, face, boneId, texId, 期望)]。
    cube：pos=四角集合(px)、uv=uv 矩形四角集合(uv 空间原始值)；
    mesh：uv_seq=逐顶点 uv 序列、nv=顶点数、radius=顶点 |v_rel| 上界。"""
    specs = []
    for b in bones:
        for el_uuid in b["elements"]:
            el = els_by_uuid[el_uuid]
            if el.get("type") == "cube":
                x0, y0, z0 = (float(c) for c in el["from"])
                x1, y1, z1 = (float(c) for c in el["to"])
                infl = el.get("inflate", 0)
                if isinstance(infl, (int, float)):
                    ix = iy = iz = float(infl)
                else:
                    ix, iy, iz = (float(c) for c in infl)
                x0, y0, z0 = x0 - ix, y0 - iy, z0 - iz
                x1, y1, z1 = x1 + ix, y1 + iy, z1 + iz
                corners = {"north": ((x0, y0, z0), (x1, y0, z0), (x1, y1, z0), (x0, y1, z0)),
                           "south": ((x0, y0, z1), (x1, y0, z1), (x1, y1, z1), (x0, y1, z1)),
                           "up": ((x0, y1, z0), (x1, y1, z0), (x1, y1, z1), (x0, y1, z1)),
                           "down": ((x0, y0, z0), (x1, y0, z0), (x1, y0, z1), (x0, y0, z1))}
                for face in FACE_ORDER:
                    f = el["faces"][face]
                    tid = int(f.get("texture", 0))
                    uv = f["uv"]
                    umin, umax = min(uv[0], uv[2]), max(uv[0], uv[2])
                    vmin, vmax = min(uv[1], uv[3]), max(uv[1], uv[3])
                    uv_set = {(umin, vmin), (umax, vmin), (umin, vmax), (umax, vmax)}
                    if face in corners:
                        pos_set = set(corners[face])
                    else:   # east/west：x 固定为 X1/X0
                        xf = x1 if face == "east" else x0
                        pos_set = {(xf, y0, z0), (xf, y1, z0), (xf, y1, z1), (xf, y0, z1)}
                    specs.append(("cube", face, b["id"], tid, (pos_set, uv_set)))
            elif el.get("type") == "mesh":
                rmax = 0.0
                for v in el["vertices"].values():
                    rmax = max(rmax, sum(float(c) ** 2 for c in v) ** 0.5)
                origin = tuple(float(c) for c in el["origin"])
                rot = el.get("rotation") or (0, 0, 0)
                # 世界顶点（origin + R_elem·v_rel，px）——绕序门用（独立复刻 bake.mesh_quads 变换链）
                world = {k: tuple(o + r for o, r in zip(origin, rotate_zyx(
                    (float(v[0]), float(v[1]), float(v[2])), rot)))
                    for k, v in el["vertices"].items()}
                for fname in sorted(el["faces"].keys()):
                    f = el["faces"][fname]
                    tid = int(f.get("texture", 1))
                    keys = f["vertices"]
                    uvs = f["uv"]
                    seq = tuple((float(uvs[k][0]), float(uvs[k][1])) for k in keys)
                    vseq = tuple(world[k] for k in keys)
                    specs.append(("mesh", fname, b["id"], tid, (seq, len(keys), rmax, origin, vseq)))
            else:
                raise AssertionError("未知元素类型：%s" % el.get("type"))
    return specs


# ────────────────────────── txt 解析 ──────────────────────────
def parse_txt():
    bounds = None
    anim = None
    units_ok = False
    bones = {}          # id → (parent, px,py,pz) 格
    tracks = {}         # (bid, chan) → [(t, (x,y,z), interp)]
    groups = {}         # gid → (mode, rgba, texRL)
    parts = {}          # gid → boneId
    quads = []          # (gid, [(x,y,z,u,v)×4])
    known = ("bounds", "anim", "units", "bone", "track", "group", "part")
    with open(TXT, encoding="utf-8") as f:
        for ln, line in enumerate(f, 1):
            line = line.strip()
            if not line:
                continue
            if line.startswith("#"):
                tok = line.split()
                if tok[1] not in known:
                    continue                      # 头部说明行
                if tok[1] == "bounds":
                    bounds = tuple(float(x) for x in tok[2:8])
                elif tok[1] == "anim":
                    anim = (float(tok[2]), tok[3])
                elif tok[1] == "units":
                    units_ok = "pos=px" in line and "rot=deg" in line and "bone=blk" in line
                elif tok[1] == "bone":
                    assert len(tok) == 7, "bone 行字段数错：line %d" % ln
                    bones[int(tok[2])] = (int(tok[3]), float(tok[4]), float(tok[5]), float(tok[6]))
                elif tok[1] == "track":
                    bid, chan, n = int(tok[2]), tok[3], int(tok[4])
                    assert len(tok) == 5 + n * 5, "track 行字段数错：line %d" % ln
                    keys = []
                    for i in range(n):
                        t, x, y, z, ip = tok[5 + i * 5: 10 + i * 5]
                        keys.append((float(t), (float(x), float(y), float(z)), ip))
                    tracks[(bid, chan)] = keys
                elif tok[1] == "group":
                    assert len(tok) == 9, "group 行字段数 %d≠9：line %d" % (len(tok), ln)
                    groups[int(tok[2])] = (tok[3], tuple(int(x) for x in tok[4:8]), tok[8])
                else:  # part
                    assert len(tok) == 4, "part 行字段数错：line %d" % ln
                    parts[int(tok[2])] = int(tok[3])
            else:
                tok = line.split()
                assert len(tok) == 21, "quad 行字段数 %d≠21：line %d" % (len(tok), ln)
                gid = int(tok[0])
                fv = [float(x) for x in tok[1:]]
                pts = [(fv[i * 5], fv[i * 5 + 1], fv[i * 5 + 2], fv[i * 5 + 3], fv[i * 5 + 4])
                       for i in range(4)]
                quads.append((gid, pts))
    return bounds, anim, units_ok, bones, tracks, groups, parts, quads


# ────────────────────────── Java 常量对齐（S3-2 前 SKIP） ──────────────────────────
def find_java(name):
    hits = glob.glob(os.path.join(ROOT, "src", "main", "java", "**", name), recursive=True)
    return hits[0] if hits else None


def check_java():
    print("\n-- 5) Java 常量对齐（S3-2 落地前 SKIP）--")
    jd = find_java("NpcModelData.java")
    if jd is None:
        skip("NpcModelData.java ↔ txt", "S3-2 未落地")
    else:
        src = open(jd, encoding="utf-8").read()
        ok("NpcModelData 引用 npc_model.txt", "npc_model.txt" in src, jd)
        # 设计约定：贴图 RL 只来自 txt 组头（NpcModelData 逐组读 texture 列），Java 不得硬编码
        # npc_phone_*.png——否则 txt 组头与 Java 可各自漂移。贴图字节正确性已由 §2 覆盖。
        ok("NpcModelData 不硬编码贴图名（RL 只来自 txt 组头）", "npc_phone" not in src, jd)
        ok("NpcModelData 含 POS_UNIT=1/16（px→格）",
           ("1.0F / 16" in src or "1.0f / 16" in src or "0.0625" in src
            or "/ 16.0" in src or "/16.0" in src), jd)
    jr = find_java("NpcModelRenderer.java")
    if jr is None:
        skip("NpcModelRenderer.java ↔ 求值规则", "S3-2 未落地")
    else:
        src = open(jr, encoding="utf-8").read()
        ok("NpcModelRenderer 引用 NpcModelData", "NpcModelData" in src, jr)


def main():
    print("== NPC 模型烘焙产物校验（源 ↔ txt ↔ 贴图 ↔ 图标）==")
    d, bones, els_by_uuid, texs = load_src()
    specs = src_quad_specs(bones, els_by_uuid)
    bounds, anim, units_ok, b_bones, b_tracks, b_groups, b_parts, b_quads = parse_txt()

    # ── 1) 结构 ──
    print("\n-- 1) 结构（骨骼/组/面数 ↔ outliner 源）--")
    ok("骨骼数=8 且 id 序 = outliner DFS 序", len(b_bones) == len(bones) == 8
       and sorted(b_bones) == list(range(8)),
       "txt=%d src=%d" % (len(b_bones), len(bones)))
    par_ok, piv_ok = True, True
    par_bad, piv_bad = [], []
    for b in bones:
        got = b_bones.get(b["id"])
        if got is None or got[0] != b["parent"]:
            par_ok = False
            par_bad.append(b["id"])
        if got is None or not near3(got[1:], tuple(c * UNIT for c in b["pivot_px"])):
            piv_ok = False
            piv_bad.append("%d want=%s got=%s" % (
                b["id"], tuple(round(c * UNIT, 5) for c in b["pivot_px"]),
                tuple(round(x, 5) for x in (got[1:] if got else ()))))
    ok("父子关系逐骨一致（parent 索引）", par_ok, "差=%s" % par_bad)
    ok("枢轴逐骨一致（px÷16 格）", piv_ok, "; ".join(piv_bad[:3]))

    gindex = {}
    exp_groups, exp_parts = {}, {}
    for s in specs:
        key = (s[2], s[3])
        if key not in gindex:
            gindex[key] = len(gindex)
        gid = gindex[key]
        exp_groups[gid] = exp_groups.get(gid, 0) + 1
        exp_parts[gid] = s[2]
    gid_of_quad = [gindex[(s[2], s[3])] for s in specs]
    ok("组数=7 且 gid=骨×贴图首现序（含 # part 映射）",
       set(b_groups) == set(exp_groups) == set(range(len(exp_groups)))
       and all(b_parts.get(g) == exp_parts[g] for g in exp_parts),
       "txt组=%s src组=%s parts=%s" % (sorted(b_groups), sorted(exp_groups),
                                      {g: b_parts.get(g) for g in sorted(b_parts)}))
    same_order = len(b_quads) == len(gid_of_quad) and \
        all(g == gid_of_quad[i] for i, (g, _q) in enumerate(b_quads))
    ok("quad 行序（骨 DFS×元素序×面序）与源逐行 gid 对齐", same_order)
    per_gid_txt = {}
    for gid, _q in b_quads:
        per_gid_txt[gid] = per_gid_txt.get(gid, 0) + 1
    n_src_tri = sum(1 for s in specs if s[0] == "mesh" and s[4][1] == 3)
    n_txt_tri = sum(1 for _g, q in b_quads if near3((q[2][0], q[2][1], q[2][2]),
                                                    (q[3][0], q[3][1], q[3][2]), 1e-9))
    ok("每 gid 面数与源一致（cube=2 层×6 面、mesh=面数）",
       per_gid_txt == exp_groups and len(b_quads) == len(specs),
       "txt=%s src=%s n=%d/%d" % (sorted(per_gid_txt.items()), sorted(exp_groups.items()),
                                  len(b_quads), len(specs)))
    ok("总面数=865 且退化三角形=14（mesh 3 顶点面 → v3=v2）",
       len(b_quads) == 865 and n_txt_tri == n_src_tri == 14,
       "n=%d tri=%d src_tri=%d" % (len(b_quads), n_txt_tri, n_src_tri))

    # ── 2) 贴图 ──
    print("\n-- 2) 贴图（块贴图逐字节 ↔ 内嵌源；图标）--")
    for tid in (0, 1):
        p = os.path.join(ASSETS, "textures", "block", "npc_phone_%d.png" % tid)
        disk = open(p, "rb").read() if os.path.exists(p) else b""
        ok("npc_phone_%d.png 逐字节 = bbmodel 内嵌源" % tid, disk == texs[tid]["raw"],
           "%d B vs %d B" % (len(disk), len(texs[tid]["raw"])))
    ok("物理尺寸 64×64 / 256×256、uv 空间 64×64 / 32×32（tex1 必按 ÷32 归一）",
       texs[0]["dims"] == (64, 64) and texs[0]["uv"] == (64, 64)
       and texs[1]["dims"] == (256, 256) and texs[1]["uv"] == (32, 32))
    g3 = next((g for g in b_groups if b_groups[g][2].endswith("npc_phone_1.png")), None)
    m3 = max((max(p[3], p[4]) for gid, q in b_quads if gid == g3 for p in q), default=0.0)
    ok("tex1 组 UV 上界 >0.2（反证 ÷32 而非 ÷256：÷256 必 ≤0.125）", 0.2 < m3 <= 1.0 + 1e-6,
       "max=%.4f gid=%s" % (m3, g3))
    ok("组头贴图 RL 集合 = {npc_phone_0, _1}",
       {b_groups[g][2] for g in b_groups} == set(TEX_RL.values()),
       str(sorted({b_groups[g][2] for g in b_groups})))
    if os.path.exists(ICON):
        with open(ICON, "rb") as f:
            w, h = png_dims(f.read(33))
        ok("物品图标 npc_model.png 存在且 128×128", (w, h) == (128, 128), "%dx%d" % (w, h))
    else:
        ok("物品图标 npc_model.png 存在且 128×128", False, "缺失：%s" % ICON)

    # ── 3) 几何 ──
    print("\n-- 3) 几何（quad ↔ 源矩形/序列；包围盒；UV 域）--")
    pos_ok, uv_ok, mesh_uv_ok, mesh_sphere_ok = True, True, True, True
    bad_pos, bad_uv, bad_muv, bad_sph = [], [], [], []
    per_gid_uv_max = 0.0
    for idx, (s, (gid, q)) in enumerate(zip(specs, b_quads)):
        uw, vh = texs[s[3]]["uv"]
        if s[0] == "cube":
            pos_set, uv_set = s[4]
            exp_pos = [tuple(c * UNIT for c in p) for p in pos_set]
            exp_uv = [(u / uw, v / vh) for (u, v) in uv_set]
            got_pos = [(p[0], p[1], p[2]) for p in q]
            got_uv = [(p[3], p[4]) for p in q]
            if not match_multiset(exp_pos, got_pos):
                pos_ok = False
                bad_pos.append("#%d b%d %s" % (idx, s[2], s[1]))
            if not match_multiset(exp_uv, got_uv):
                uv_ok = False
                bad_uv.append("#%d b%d %s src=%s txt=%s" % (idx, s[2], s[1],
                                                            sorted(exp_uv), sorted(got_uv)))
        else:
            seq, nv, rmax, origin, _vseq = s[4]
            exp_uv = [(u / uw, v / vh) for (u, v) in seq]
            got_uv = [(p[3], p[4]) for p in q]
            if nv not in (3, 4) or not all(near(a[0], b_[0]) and near(a[1], b_[1])
                                           for a, b_ in zip(exp_uv, got_uv)):
                mesh_uv_ok = False
                bad_muv.append("#%d b%d %s" % (idx, s[2], s[1]))
            for p in q:
                d3 = ((p[0] / UNIT - origin[0]) ** 2 + (p[1] / UNIT - origin[1]) ** 2
                      + (p[2] / UNIT - origin[2]) ** 2) ** 0.5
                if d3 > rmax + 2e-5:
                    mesh_sphere_ok = False
                    bad_sph.append("#%d b%d %s d=%.3f r=%.3f" % (idx, s[2], s[1], d3, rmax))
                    break
        per_gid_uv_max = max(per_gid_uv_max, max(max(p[3], p[4]) for p in q))
    ok("cube 面：顶点集=面矩形四角（px÷16）", pos_ok, "%d 处不符 e.g. %s" % (len(bad_pos), bad_pos[:3]))
    ok("cube 面：UV 集=uv 矩形四角（÷uv 空间）", uv_ok, "%d 处不符 e.g. %s" % (len(bad_uv), bad_uv[:3]))
    ok("mesh 面：UV 顺序逐一相等且顶点数 3/4 保持", mesh_uv_ok,
       "%d 处不符 e.g. %s" % (len(bad_muv), bad_muv[:3]))
    ok("mesh 面：顶点均在 origin±max|v_rel| 球内（origin 已加、无野变换）", mesh_sphere_ok,
       "%d 处不符 e.g. %s" % (len(bad_sph), bad_sph[:3]))
    ok("全部 UV ∈ [0,1]", per_gid_uv_max <= 1.0 + 1e-6, "max=%.6f" % per_gid_uv_max)

    # ── 3b) 绕序（10-06 修复批：cube 六面外向 + mesh 保源顶点序；与 bake up 面逆序同批） ──
    face_normal = {"north": (0, 0, -1), "south": (0, 0, 1), "east": (1, 0, 0),
                   "west": (-1, 0, 0), "up": (0, 1, 0), "down": (0, -1, 0)}
    wind_ok, wind_bad = True, []
    n_cube_wind = n_mesh_wind = 0
    for idx, (s, (gid, q)) in enumerate(zip(specs, b_quads)):
        a = (q[1][0] - q[0][0], q[1][1] - q[0][1], q[1][2] - q[0][2])
        b_ = (q[2][0] - q[1][0], q[2][1] - q[1][1], q[2][2] - q[1][2])
        n = (a[1] * b_[2] - a[2] * b_[1], a[2] * b_[0] - a[0] * b_[2], a[0] * b_[1] - a[1] * b_[0])
        ln = (n[0] ** 2 + n[1] ** 2 + n[2] ** 2) ** 0.5
        if s[0] == "cube":
            exp = face_normal[s[1]]
            n_cube_wind += 1
        else:
            vseq = s[4][4]
            a2 = tuple(vseq[1][i] - vseq[0][i] for i in range(3))
            b2 = tuple(vseq[2][i] - vseq[1][i] for i in range(3))
            exp = (a2[1] * b2[2] - a2[2] * b2[1], a2[2] * b2[0] - a2[0] * b2[2],
                   a2[0] * b2[1] - a2[1] * b2[0])
            n_mesh_wind += 1
        le = (exp[0] ** 2 + exp[1] ** 2 + exp[2] ** 2) ** 0.5
        if ln < 1e-12 or le < 1e-12:
            wind_ok = False
            wind_bad.append("#%d b%d %s 退化" % (idx, s[2], s[1]))
            continue
        dot = (n[0] * exp[0] + n[1] * exp[1] + n[2] * exp[2]) / (ln * le)
        if dot <= 1e-6:
            wind_ok = False
            wind_bad.append("#%d b%d %s dot=%.3f" % (idx, s[2], s[1], dot))
    ok("绕序门：cube 六面外向 + mesh 逐面保源顶点序（%d cube / %d mesh）"
       % (n_cube_wind, n_mesh_wind), wind_ok,
       "%d 处不符 e.g. %s" % (len(wind_bad), wind_bad[:4]))
    ok("绕序门覆盖数 = 12 cube×6 面 = 72", n_cube_wind == 72,
       "cube=%d mesh=%d" % (n_cube_wind, n_mesh_wind))

    rec = [min(p[k] for _g, q in b_quads for p in q) for k in range(3)]
    rec += [max(p[k] for _g, q in b_quads for p in q) for k in range(3)]
    ok("# bounds = 由 quad 重算的静止包围盒", bounds is not None
       and all(near(a, b, 2e-6) for a, b in zip(bounds, rec)),
       "hdr=%s rec=%s" % (bounds, tuple(round(x, 5) for x in rec)))
    ok("占地 |x|,|z| ≤ %.2f、y_min≈0（∈±0.02）、y_max∈[%.2f,%.2f]（2 格高）" % ((GATE_XZ,) + GATE_YMAX),
       abs(rec[0]) <= GATE_XZ and abs(rec[3]) <= GATE_XZ and abs(rec[2]) <= GATE_XZ
       and abs(rec[5]) <= GATE_XZ and -0.02 <= rec[1] <= 0.02
       and GATE_YMAX[0] <= rec[4] <= GATE_YMAX[1],
       "bbox=%s" % (tuple(round(x, 4) for x in rec),))

    # ── 4) 动画 ──
    print("\n-- 4) 动画（track 逐键 ↔ animator 源）--")
    an = d["animations"][0]
    ok("# anim 长度/loop = 源 %.5fs/%s" % (float(an["length"]), an.get("loop", "loop")),
       anim is not None and near(anim[0], float(an["length"]), 1e-5)
       and anim[1] == an.get("loop", "loop"), "txt=%s" % (anim,))
    ok("# units 行含 rot=deg pos=px bone=blk（POS_UNIT=1/16 校准标记）", units_ok)
    src_tracks = {}
    for ak, av in an["animators"].items():
        bid = next(b["id"] for b in bones if b["uuid"] == ak)
        chans = {}
        for kf in av["keyframes"]:
            nm = {"rotation": "rot", "position": "pos", "scale": "scale"}[kf["channel"]]
            dp = kf["data_points"][0]
            chans.setdefault(nm, []).append((float(kf["time"]),
                                             (float(dp["x"]), float(dp["y"]), float(dp["z"])),
                                             kf.get("interpolation", "linear")))
        for nm, keys in chans.items():
            src_tracks[(bid, nm)] = sorted(keys, key=lambda k: k[0])
    ok("轨道集合（骨×通道）与源 animator 完全一致",
       set(b_tracks) == set(src_tracks),
       "txt=%d src=%d 差集=%s" % (len(b_tracks), len(src_tracks),
                                  sorted(set(b_tracks) ^ set(src_tracks))[:6]))
    tk_ok, tk_bad = True, []
    for k in set(b_tracks) & set(src_tracks):
        a, b_ = b_tracks[k], src_tracks[k]
        if len(a) != len(b_) or not all(near(x[0], y[0], 2e-6) and near3(x[1], y[1], 2e-6) and x[2] == y[2]
                                        for x, y in zip(a, b_)):
            tk_ok = False
            tk_bad.append(k)
    ok("每条 track 逐键 (t, xyz, interp) 与源相等（排序后序比）", tk_ok, "差轨=%s" % tk_bad[:5])
    mono_ok, range_ok = True, True
    for (bid, nm), keys in b_tracks.items():
        ts = [k[0] for k in keys]
        mono_ok &= all(ts[i] <= ts[i + 1] for i in range(len(ts) - 1))
        range_ok &= ts[0] >= -1e-6 and ts[-1] <= anim[0] + 1e-4
    ok("时间单调且 ∈ [0, length]", mono_ok and range_ok)
    ok("骨骼表集合 = 轨道骨骼集合（每骨至少一轨；含无元素根 Waist）",
       {bid for bid, _ in b_tracks} == set(b_bones))

    check_java()

    print()
    if FAILS:
        print("结果：%d 项 FAIL -> %s" % (len(FAILS), "; ".join(FAILS)))
        sys.exit(1)
    tail = "（%d 项 SKIP：%s，S3-2 落地后自动转绿）" % (len(SKIPS), "、".join(SKIPS)) if SKIPS else ""
    print("结果：全部 PASS%s" % tail)


if __name__ == "__main__":
    main()
