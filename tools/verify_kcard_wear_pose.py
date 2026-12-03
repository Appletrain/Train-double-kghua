#!/usr/bin/env python3
"""K卡佩戴锚点离线校验（M5.5：锚点 = 演示模型 display 数值驱动；修复批一：朝向重解；修复批三：肩膀瘦臂贴平）。

一键核对（任何一项不符即非零退出，作为发版门）：
  1. Java 常量 ↔ 演示 JSON：translation/scale 逐值一致；rotation = 重解值——**演示姿态叠加
     最终系竖直轴 180° 翻转**（G_const == Ry(180) · G_demo，矩阵等式），等价角
     手腕/胸口 (90,180,0)、肩膀 (0,90,90)。翻转理由：demo rotation 逐字直落在 rotationXYZ
     真实语义（R = Rx·Ry·Rz，**Rz 先作用**，= 原版 ItemTransform.apply，JOML 1.10.5 源码
     实证）下卡面朝 +Z(角色背后)/肩膀朝 +X(臂内) 且上下颠倒 = 实机「卡背朝外」；
  2. 链式复算三个落点（宽臂 + 瘦臂，默认微调三槽全 (0,0,0)；瘦臂肩膀另加
     SHOULDER_SLIM_PUSH 补偿 +0.5px〔修复批三·实机四批「把卡的位置往手臂，也就是身体那边移动」：
     瘦臂右臂盒窄 1px（外表面 −7 vs 宽臂 −8，javap），translateToHand 的瘦臂修正只补 0.5px →
     demo 锚点偏移在瘦臂上贴体距离多出 0.5px〕）：
     手腕 (−6,8.5,−2.25)/(−5.5,9,−2.25)、胸口 (2,3,−2.25)/(2.5,3.5,−2.25)、
     肩膀 (−8.25,3.25,0)/(−7.25,3.75,0) px（落点不随旋转改变）；
     肩膀卡顶边 y=1.09（= 演示锚点保持——修复批三按用户澄清撤销上批向肩头的 y−1）；
     贴体距离门（用户验收「跟手腕跟胸口一样距离、不被双层皮肤盖住」）对宽/瘦两臂分别成立：
     三槽卡片中心恰在「体表+0.25px」的双层皮肤面上（同一公式）、卡面外凸出皮肤面
     ≥0.05px、内侧面离体表 ≥0.1px；
  3. 朝向 / 镜像：修复后卡面一律朝外（手腕/胸口 → −Z 角色正面、肩膀 → −X 臂外侧）、
     卡顶朝上 (−Y)、观察者左=纹理左（x̂ 映射不镜像）、行列式 +1；
     附演示直落对照（说明翻 180° 的必要性）；
  4. 几何对齐：演示 elements 盒 [0,−4,7.84]→[16,20,8.16]px ↔ KcardHoloRenderer 卡片几何
     [0,1]×[−0.25,1.25]×[0.49,0.51] 同中心 (0.5,0.5,0.5) → 无需补偿偏移。

链条（javap 实证自 ItemInHandLayer#renderArmWithItem + PlayerModel）：
  translateToHand(RIGHT)（瘦臂自动 pivot.x+0.5px）或 body+臂架补偿 (−5+Δslim, 2+Δslim, 0)
    → [肩膀+瘦臂：SHOULDER_SLIM_PUSH/16 = +0.5px]   ← 修复批三（瘦臂贴平）
    → nudge/16（config 默认：三槽全 (0,0,0)）
    → X(−90) → Y(180) → T(1/16, 0.125, −0.625)      ← 原版第三人称手持链
    → demo translate → rotationXYZ(rx,ry,rz 度→弧度) → demo scale
    → T(−0.5,−0.5,−0.5)（卡片中心 (0.5,0.5,0.5) 归零）。

用法: python tools/verify_kcard_wear_pose.py
"""
import json
import math
import os
import re
import sys

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)                       # cowboy_build_src
PKG = os.path.join(os.path.dirname(ROOT), "kcard-pose", "kcard-pose-pack",
                   "assets", "western_cowboy", "models", "item")
WEAR_LAYER = os.path.join(ROOT, "src", "main", "java", "com", "cowboymod",
                          "kcard", "client", "KcardWearLayer.java")
KCARD_CLIENT = os.path.join(ROOT, "src", "main", "java", "com", "cowboymod",
                            "kcard", "client", "KcardClient.java")
HOLO = os.path.join(ROOT, "src", "main", "java", "com", "cowboymod",
                    "kcard", "client", "KcardHoloRenderer.java")

FAILS = []


def ok(name, cond, detail=""):
    print(("  PASS  " if cond else "  FAIL  ") + name + ("" if cond else "   <- " + detail))
    if not cond:
        FAILS.append(name)


# ---------- 4x4 矩阵（row-major，列向量约定，与 PoseStack 右乘一致） ----------

def ident():
    return [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1]


def mul(a, b):
    r = [0.0] * 16
    for i in range(4):
        for j in range(4):
            r[i * 4 + j] = sum(a[i * 4 + k] * b[k * 4 + j] for k in range(4))
    return r


def T(x, y, z):
    m = ident()
    m[3], m[7], m[11] = x, y, z
    return m


def S(x, y, z):
    m = ident()
    m[0], m[5], m[10] = x, y, z
    return m


def Rx(d):
    c, s = math.cos(math.radians(d)), math.sin(math.radians(d))
    return [1, 0, 0, 0, 0, c, -s, 0, 0, s, c, 0, 0, 0, 0, 1]


def Ry(d):
    c, s = math.cos(math.radians(d)), math.sin(math.radians(d))
    return [c, 0, s, 0, 0, 1, 0, 0, -s, 0, c, 0, 0, 0, 0, 1]


def Rz(d):
    c, s = math.cos(math.radians(d)), math.sin(math.radians(d))
    return [c, -s, 0, 0, s, c, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1]


def Rxyz(rx, ry, rz):
    """= Quaternionf().rotationXYZ：JOML 1.10.5 源码 doc「rotationX(x).rotateY(y).rotateZ(z)」
    + rotateY/rotateZ 后乘（this = this * q）→ 矩阵 R = Rx·Ry·Rz，**Rz 最先作用于模型**
    （与上批脚本的 Rz·Ry·Rx 注释相反，此为更正后的唯一正确序；= 原版 ItemTransform.apply）。"""
    return mul(Rx(rx), mul(Ry(ry), Rz(rz)))


def apply(m, v):
    x, y, z = v
    return (m[0] * x + m[1] * y + m[2] * z + m[3],
            m[4] * x + m[5] * y + m[6] * z + m[7],
            m[8] * x + m[9] * y + m[10] * z + m[11])


def rot_part(m):
    return [m[0], m[1], m[2], 0, m[4], m[5], m[6], 0, m[8], m[9], m[10], 0, 0, 0, 0, 1]


def mat_near(a, b, eps=1e-6):
    return all(abs(x - y) < eps for x, y in zip(a, b))


def det3(m):
    (a, b, c), (d, e, f), (g, h, i) = (m[0:3], m[4:7], m[8:11])
    return a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)


# ---------- 数据源 ----------

def java_constants():
    src = open(WEAR_LAYER, encoding="utf-8").read()
    out = {}
    for name in ("WEAR_WRIST", "WEAR_CHEST", "WEAR_SHOULDER"):
        m = re.search(name + r"\s*=\s*\{([^}]*)\}", src)
        assert m, "KcardWearLayer.java 里找不到 " + name
        vals = [float(v) for v in m.group(1).replace("f", "").split(",")]
        assert len(vals) == 9, name + " 应为 9 个数"
        out[name] = vals
    return out


def client_nudges():
    src = open(KCARD_CLIENT, encoding="utf-8").read()
    out = {}
    for name in ("WRIST", "CHEST", "SHOULDER"):
        m = re.search(r"WEAR_NUDGE_" + name + r"\s*=\s*\{([^}]*)\}", src)
        assert m, "KcardClient.java 里找不到 WEAR_NUDGE_" + name
        out[name] = [float(v) for v in m.group(1).replace("f", "").split(",")]
    return out


def demo_json(fname):
    path = os.path.join(PKG, fname)
    with open(path, encoding="utf-8") as f:
        d = json.load(f)
    disp = d["display"]["thirdperson_righthand"]
    t = disp.get("translation", [0, 0, 0])
    r = disp.get("rotation", [0, 0, 0])
    s = disp.get("scale", [1, 1, 1])
    elem = d["elements"][0]
    return {"t": t, "r": r, "s": s, "from": elem["from"], "to": elem["to"]}


# 槽定义：
#   landing      = 演示 translate 锚点 + 默认微调（px，宽臂）——落点不随旋转改变
#   landing_slim = 瘦臂落点（臂架 +0.5px x/ +0.5px y；肩膀另含 SHOULDER_SLIM_PUSH +0.5px x）
#   nudge    = 默认微调期望（1/16 格；修复批三：三槽全 (0,0,0)——肩膀撤销上批向肩头的 y−1）
#   rot_new  = 重解旋转（演示 + 竖直轴 180° 翻转的等价角）
#   face/top/right = 修复后最终系方向期望（模型系单位向量）
#   face_demo = 演示直落时的卡面方向（实机旧状：卡背朝外——来自用户反馈）
#   standoff = (坐标轴, 体表坐标)：手腕/胸口用 z（臂前/躯干前面 −2，宽瘦同），肩膀用 x
#              （宽臂外侧面 −8；瘦臂 −7，校验时 +1——臂盒窄 1px，javap createMesh），
#              向外方向均为负；双层皮肤面 = 体表 + 0.25px。
SLOTS = [
    {
        "label": "手腕", "cname": "WEAR_WRIST", "jname": "手腕位置.json",
        "landing": (-6.0, 8.5, -2.25), "landing_slim": (-5.5, 9.0, -2.25),
        "nudge": (0.0, 0.0, 0.0), "rot_new": (90.0, 180.0, 0.0),
        "face": (0.0, 0.0, -1.0), "top": (0.0, -1.0, 0.0), "right": (1.0, 0.0, 0.0),
        "face_demo": (0.0, 0.0, 1.0), "standoff": ("z", -2.0),
    },
    {
        "label": "胸口", "cname": "WEAR_CHEST", "jname": "胸口位置.json",
        "landing": (2.0, 3.0, -2.25), "landing_slim": (2.5, 3.5, -2.25),
        "nudge": (0.0, 0.0, 0.0), "rot_new": (90.0, 180.0, 0.0),
        "face": (0.0, 0.0, -1.0), "top": (0.0, -1.0, 0.0), "right": (1.0, 0.0, 0.0),
        "face_demo": (0.0, 0.0, 1.0), "standoff": ("z", -2.0),
    },
    {
        "label": "肩膀", "cname": "WEAR_SHOULDER", "jname": "肩膀位置.json",
        "landing": (-8.25, 3.25, 0.0), "landing_slim": (-7.25, 3.75, 0.0),
        "nudge": (0.0, 0.0, 0.0), "rot_new": (0.0, 90.0, 90.0),
        "face": (-1.0, 0.0, 0.0), "top": (0.0, -1.0, 0.0), "right": (0.0, 0.0, -1.0),
        "face_demo": (1.0, 0.0, 0.0), "standoff": ("x", -8.0),
    },
]

WIDE_ARM = (-5.0, 2.0, 0.0)     # 宽臂臂架 pivot（javap：createMesh 宽臂分支）
SLIM_ARM = (-4.5, 2.5, 0.0)     # 瘦臂臂架 pivot (−5,2.5,0) + translateToHand 的 x+0.5


def slim_push_px():
    """肩膀瘦臂贴平补偿（KcardWearLayer.SHOULDER_SLIM_PUSH），单一事实源 = Java 常量。"""
    src = open(WEAR_LAYER, encoding="utf-8").read()
    m = re.search(r"SHOULDER_SLIM_PUSH\s*=\s*([0-9.]+)f", src)
    assert m, "KcardWearLayer.java 里找不到 SHOULDER_SLIM_PUSH"
    return float(m.group(1))


def chain_center_px(t, r, s, nudge, arm):
    """复算卡片中心落点（模型系 px）：完整链条（含末尾 T(−0.5)）作用于中心 (0.5,0.5,0.5)。"""
    m = T(arm[0] / 16.0, arm[1] / 16.0, arm[2] / 16.0)
    m = mul(m, T(nudge[0] / 16.0, nudge[1] / 16.0, nudge[2] / 16.0))
    m = mul(m, Rx(-90.0))
    m = mul(m, Ry(180.0))
    m = mul(m, T(1.0 / 16.0, 0.125, -0.625))
    m = mul(m, T(t[0] / 16.0, t[1] / 16.0, t[2] / 16.0))
    m = mul(m, Rxyz(r[0], r[1], r[2]))
    m = mul(m, S(s[0], s[1], s[2]))
    m = mul(m, T(-0.5, -0.5, -0.5))
    p = apply(m, (0.5, 0.5, 0.5))
    return (p[0] * 16.0, p[1] * 16.0, p[2] * 16.0)


def final_rot(const_r):
    """常量旋转 → 最终系方向矩阵（含原版链 F = Rx(−90)·Ry(180)）。"""
    return mul(Rx(-90.0), mul(Ry(180.0), Rxyz(const_r[0], const_r[1], const_r[2])))


def near(a, b, eps=1e-4):
    return all(abs(x - y) < eps for x, y in zip(a, b))


def main():
    print("== K卡佩戴锚点离线校验（M5.5 + 朝向修复批 + 肩膀瘦臂贴平批〔修复批三〕）==")
    jc = java_constants()
    nudges = client_nudges()

    print("\n-- 1) Java 常量 ↔ 演示 JSON（thirdperson_righthand）--")
    demos = {}
    for slot in SLOTS:
        cname, jname = slot["cname"], slot["jname"]
        d = demo_json(jname)
        demos[cname] = d
        jt = jc[cname][0:3]
        jr = jc[cname][3:6]
        js = jc[cname][6:9]
        ok(f"{slot['label']} translate 逐值一致 {jt}",
           near(jt, [float(v) for v in d["t"]]), f"java={jt} json={d['t']}")
        ok(f"{slot['label']} scale 逐值一致 {js}",
           near(js, [float(v) for v in d["s"]]), f"java={js} json={d['s']}")
        ok(f"{slot['label']} rotation 常量 = 重解值 {slot['rot_new']}",
           near(jr, list(slot["rot_new"])), f"java={jr}")
        g_demo = final_rot([float(v) for v in d["r"]])
        g_new = final_rot(jr)
        ok(f"{slot['label']} 设计不变量 G_const == Ry(180)·G_demo（演示原地竖直翻转）",
           mat_near(g_new, mul(Ry(180.0), g_demo)),
           f"const={[round(v, 3) for v in g_new[:3]]} demo={[round(v, 3) for v in g_demo[:3]]}")

    print("\n-- 2) 落点复算（宽臂 + 瘦臂；模型系 px）与贴体距离 --")
    hsrc = open(HOLO, encoding="utf-8").read()
    thick = float(re.search(r"THICK\s*=\s*([0-9.]+)f", hsrc).group(1))
    push = slim_push_px()
    ok(f"SHOULDER_SLIM_PUSH = {push}px == 0.5（瘦臂贴平补偿，修复批三「往手臂/身体方向」）",
       abs(push - 0.5) < 1e-6, f"got={push}")
    for slot in SLOTS:
        cname = slot["cname"]
        d = demos[cname]
        nudge = nudges[cname.split("_")[1]]
        exp_nudge = [float(v) for v in slot["nudge"]]
        if cname == "WEAR_SHOULDER":
            note = "修复批三：按用户澄清归零（不向肩头）；贴平改由瘦臂补偿承担"
        else:
            note = "贴体距离由 demo 锚点决定，历来为 0"
        ok(f"{slot['label']} 默认微调 {tuple(nudge)} == {tuple(exp_nudge)}（{note}）",
           near(nudge, exp_nudge), f"got={nudge}")
        for arm_label, arm, is_slim in (("宽臂", WIDE_ARM, False), ("瘦臂", SLIM_ARM, True)):
            use_push = push if (is_slim and cname == "WEAR_SHOULDER") else 0.0
            n_arm = (nudge[0] + use_push, nudge[1], nudge[2])
            p = chain_center_px(d["t"], d["r"], d["s"], n_arm, arm)
            exp = slot["landing"] if not is_slim else slot["landing_slim"]
            tag = "（含 SHOULDER_SLIM_PUSH +0.5px）" if use_push else ""
            ok(f"{slot['label']} {arm_label}落点 {tuple(round(v, 2) for v in p)} == {tuple(exp)}{tag}",
               near(p, exp, 1e-3), f"got={p}")
            # —— 贴体距离（用户验收：「跟手腕跟胸口一样距离、不被双层皮肤盖住」）——
            axis, surf = slot["standoff"]
            if axis == "x" and is_slim:
                surf += 1.0                  # 瘦臂臂盒窄 1px：外表面 −7（宽臂 −8）——javap createMesh
            ai = 0 if axis == "x" else 2
            u_body = -surf                       # 向外坐标 u = −坐标（向外均为负方向）
            u_jacket = u_body + 0.25
            u_center = -p[ai]
            half = thick * jc[cname][8] / 2.0 * 16.0   # 卡厚半量（px，沿法线）
            u_out = u_center + half
            u_in = u_center - half
            ok(f"{slot['label']} {arm_label}中心贴体距离 == 0.25px 且与手腕/胸口同公式（u={u_center:.2f}，皮肤面 {u_jacket:.2f}）",
               abs(u_center - u_jacket) < 1e-3, f"u_center={u_center} u_jacket={u_jacket}")
            ok(f"{slot['label']} {arm_label}卡面外凸双层皮肤 {u_out - u_jacket:.3f}px ≥ 0.05（不被盖住）",
               u_out - u_jacket >= 0.05, f"u_out={u_out}")
            ok(f"{slot['label']} {arm_label}内侧离体表 {u_in - u_body:.3f}px ≥ 0.1（不穿皮肤）",
               u_in - u_body >= 0.1, f"u_in={u_in}")
            if cname == "WEAR_SHOULDER" and not is_slim:
                # 修复批三回归：撤销向肩头位移——卡顶边 = 落点 y − 半高（24 单位 × sy / 2）= 1.09
                top_edge = p[1] - 24.0 * jc[cname][7] / 2.0
                ok(f"肩膀 卡顶边 y={top_edge:.2f}px == 演示锚点值 1.09（修复批三：不向肩头，撤销 y−1）",
                   abs(top_edge - 1.09) <= 0.05, f"top_edge={top_edge}")

    print("\n-- 3) 朝向 / 镜像 / 单位换算 --")
    for slot in SLOTS:
        cname = slot["cname"]
        g = final_rot(jc[cname][3:6])
        face = apply(g, (0, 0, 1))
        top = apply(g, (0, 1, 0))
        right = apply(g, (1, 0, 0))
        ok(f"{slot['label']} 卡面 → {tuple(round(v, 2) for v in face)}（朝外）",
           near(face, slot["face"], 1e-6), f"got={face}")
        ok(f"{slot['label']} 卡顶 → {tuple(round(v, 2) for v in top)}（朝上，不颠倒）",
           near(top, slot["top"], 1e-6), f"got={top}")
        ok(f"{slot['label']} x̂ → {tuple(round(v, 2) for v in right)}（观察者左=纹理左，不镜像）",
           near(right, slot["right"], 1e-6), f"got={right}")
        ok(f"{slot['label']} 旋转行列式 det={det3(g):.3f}（+1=不镜像）",
           abs(det3(g) - 1.0) < 1e-6, f"det={det3(g)}")
        # 演示直落对照（修复前实机现象：卡背朝外——翻 180° 的必要性证据）
        g_demo = final_rot([float(v) for v in demos[cname]["r"]])
        face_demo = apply(g_demo, (0, 0, 1))
        ok(f"{slot['label']} 演示直落卡面 → {tuple(round(v, 2) for v in face_demo)}（朝内/朝后 = 实机「卡背朝外」根因）",
           near(face_demo, slot["face_demo"], 1e-6), f"got={face_demo}")
        # 单位换算：1/16 与 Deserializer 的 ×0.0625 对演示值逐位相等（全是二进制可精确表示的数）
        t = [float(v) for v in demos[cname]["t"]]
        exact = all((v / 16.0) == (v * 0.0625) for v in t)
        clamp_pass = all(abs(v * 0.0625) <= 5.0 for v in t) and \
            all(abs(float(v)) <= 4.0 for v in demos[cname]["s"])
        ok(f"{slot['label']} t/16 == t×0.0625（精确等价）且 demo 值不触发 clamp(±5 块/±4 缩放)",
           exact and clamp_pass, f"t={t}")

    print("\n-- 4) 几何对齐（演示 elements ↔ KcardHoloRenderer）--")
    zf, zb = 0.5 - thick / 2.0, 0.5 + thick / 2.0
    for slot in SLOTS:
        d = demos[slot["cname"]]
        box = (d["from"][0] / 16.0, d["from"][1] / 16.0, d["from"][2] / 16.0,
               d["to"][0] / 16.0, d["to"][1] / 16.0, d["to"][2] / 16.0)
        ok(f"{slot['label']} 盒 [0,−0.25,{zf:.2f}]→[1,1.25,{zb:.2f}] 与渲染几何一致",
           box[0] == 0.0 and box[1] == -0.25 and box[2] == round(zf, 2)
           and box[3] == 1.0 and box[4] == 1.25 and box[5] == round(zb, 2),
           f"box={box} thick={thick}")

    print()
    if FAILS:
        print(f"结果：{len(FAILS)} 项 FAIL -> " + "; ".join(FAILS))
        sys.exit(1)
    print("结果：全部 PASS（演示数值/翻转不变量/宽瘦双落点/贴体距离/肩顶回归/朝向/镜像/换算/几何 全绿）")


if __name__ == "__main__":
    main()
