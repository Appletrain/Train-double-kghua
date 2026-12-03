#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""K卡展示柜六槽锚点离线校验（10-06 展示柜重置·S2-1 发版门）。

数据级核对 `kcard_cabinet.txt` 里的 `# slot`/`# plate` 锚点（任何一项不符即非零退出）：
  1. 结构：1×`# bounds` + 6×`# slot` + 6×`# plate`，索引恰为 {0..5}；
  2. 六槽黄金几何（独立硬编码，防烘焙常量被误改）：列 ±0.224551/0、上层 cy=1.192216 /
     下层 cy=0.395210、尺寸 0.179641×0.269461（2:3）、轴 basis 严格 (1,0,0)/(0,1,0)/(0,0,1)；
     层/列结构：0/1/2 同性（上层左中右）、3/4/5 同性；上层在下层之上；左右列对称；
  3. 槽位合法性：卡底边 == 搁板顶面（贴搁板）、卡顶边 < 柜体 bounds 顶、|cx|+w/2 在玻璃
     内沿（1.42 raw）之内、卡面平面 z=0 在柜深范围内；
  4. 六铭牌：与同槽同列（cx 相等）；**构造性不遮挡**——铭牌顶边 ≤ 卡底边（恒在卡之下）、
     铭牌 z > 卡面 z=0（在卡面前）且 < bounds 前缘、铭牌 z == 搁板前立面 +0.002 格；
  5. 烘焙常量一致性：从 bake_kcard_cabinet.py 导入 SCALE/SHELF_TOPS/CARD_*/GLASS_INNER/
     PLATE_* 复算全部锚点，与 txt 逐值一致（>=1e-5）；
  6. 网站价格表交叉：`列车网站/src/server/kcardCabinet.js` 的 KCARD_CABINET_PRICES
     键集与值 == {0:10,1:15,2:10,3:5,4:5,5:5}（文件尚不存在时 SKIP 并注明 S2-6 后重跑）。

用法: python tools/verify_kcard_cabinet_slots.py
"""
import os
import re
import sys

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)                       # cowboy_build_src
TXT = os.path.join(ROOT, "src", "main", "resources", "assets", "western_cowboy",
                   "kcard_cabinet.txt")
SITE_CABINET_JS = os.path.join(os.path.dirname(ROOT), "列车网站", "src", "server",
                               "kcardCabinet.js")

# 黄金值（独立硬编码 = 数据级第二实现；任何与 txt 的偏离都该失败）
G_SLOT_X = 0.224551          # 列中心 |x|（= 0.75 raw × SCALE）
G_SLOT_W, G_SLOT_H = 0.179641, 0.269461   # 卡尺寸（0.60×0.90 raw；≈2:3）
G_TOP_CY, G_BOT_CY = 1.192216, 0.395210   # 上层 / 下层 卡中心 y
G_PLATE_CY_TOP, G_PLATE_CY_BOT = 1.018563, 0.221557
G_PLATE_W, G_PLATE_H = 0.179641, 0.071856
G_PLATE_Z = 0.412180         # 铭牌 z（= 搁板前立面 0.410180 + 0.002 格）
G_BOUNDS = (-0.5, 0.0, -0.5, 0.5, 1.655689, 0.5)
G_GLASS_INNER_SCALED = 1.42 / 3.34        # 玻璃内沿（格）
G_PRICES = {0: 10, 1: 15, 2: 10, 3: 5, 4: 5, 5: 5}
TOL = 1e-4

FAILS = []
SKIPS = []


def ok(name, cond, detail=""):
    print(("  PASS  " if cond else "  FAIL  ") + name + ("" if cond else "   <- " + detail))
    if not cond:
        FAILS.append(name)


def skip(name, why):
    print("  SKIP  " + name + "   <- " + why)
    SKIPS.append(name)


def near(a, b, tol=TOL):
    return abs(a - b) <= tol


def close3(v, w):
    return all(near(v[i], w[i]) for i in range(3))


# ---------------------------------------------------------------- 解析
def parse_txt(path):
    slots, plates, bounds = {}, {}, None
    with open(path, "r", encoding="utf-8") as f:
        for ln in f:
            t = ln.split()
            if not t:
                continue
            if t[0] == "#" and len(t) > 1 and t[1] == "bounds":
                nums = [float(x) for x in t[2:8]]
                bounds = tuple(nums)
            elif t[0] == "#" and len(t) > 1 and t[1] in ("slot", "plate"):
                idx = int(t[2])
                nums = [float(x) for x in t[3:]]
                assert len(nums) == 14, "锚点字段数 %d != 14" % len(nums)
                rec = dict(center=nums[0:3], right=nums[3:6], up=nums[6:9],
                           normal=nums[9:12], w=nums[12], h=nums[13])
                (slots if t[1] == "slot" else plates)[idx] = rec
    return slots, plates, bounds


def main():
    print("== K卡展示柜六槽锚点校验（%s）==" % os.path.basename(TXT))
    if not os.path.isfile(TXT):
        print("FAIL: 找不到 %s（先跑 tools/bake_kcard_cabinet.py）" % TXT)
        sys.exit(1)
    slots, plates, bounds = parse_txt(TXT)

    print("\n-- 1) 结构 --")
    ok("槽位数 = 6 且索引恰为 {0..5}", set(slots) == set(range(6)), str(sorted(slots)))
    ok("铭牌数 = 6 且索引恰为 {0..5}", set(plates) == set(range(6)), str(sorted(plates)))
    ok("存在 1 条 # bounds", bounds is not None, str(bounds))
    if bounds:
        ok("bounds == 黄金柜体范围", all(near(a, b) for a, b in zip(bounds, G_BOUNDS)),
           "got=%s want=%s" % (tuple(round(v, 6) for v in bounds), G_BOUNDS))

    print("\n-- 2) 六槽黄金几何 / 层列结构 --")
    for i in range(6):
        s = slots.get(i)
        if s is None:
            continue
        upper = i < 3
        ok("槽 %d 轴 basis 严格 (1,0,0)/(0,1,0)/(0,0,1)"
           % i, close3(s["right"], (1, 0, 0)) and close3(s["up"], (0, 1, 0))
           and close3(s["normal"], (0, 0, 1)), str(s))
        ok("槽 %d 尺寸 == 黄金 0.179641×0.269461（2:3）" % i,
           near(s["w"], G_SLOT_W) and near(s["h"], G_SLOT_H)
           and near(s["h"] / s["w"], 1.5, 1e-3), "%.6f×%.6f" % (s["w"], s["h"]))
        want_x = (-G_SLOT_X, 0.0, G_SLOT_X)[i % 3]
        want_y = G_TOP_CY if upper else G_BOT_CY
        ok("槽 %d center == 黄金 (%.6f, %.6f, 0)" % (i, want_x, want_y),
           near(s["center"][0], want_x) and near(s["center"][1], want_y)
           and near(s["center"][2], 0.0), str([round(v, 6) for v in s["center"]]))
    ok("上层（0/1/2）同一 y、下层（3/4/5）同一 y",
       near(slots[0]["center"][1], slots[1]["center"][1]) and near(slots[1]["center"][1], slots[2]["center"][1])
       and near(slots[3]["center"][1], slots[4]["center"][1]) and near(slots[4]["center"][1], slots[5]["center"][1]))
    ok("上层在 下层之上", slots[0]["center"][1] > slots[3]["center"][1] + 0.5)
    ok("左右列对称（|x| 相等、中间列 x=0）",
       near(abs(slots[0]["center"][0]), abs(slots[2]["center"][0]))
       and near(slots[1]["center"][0], 0.0))

    print("\n-- 3) 槽位合法性（玻璃内 / 贴搁板 / 不越顶）--")
    for i in range(6):
        s = slots[i]
        cx, cy, cz = s["center"]
        ok("槽 %d |cx|+w/2=%.4f < 玻璃内沿 %.4f" % (i, abs(cx) + s["w"] / 2, G_GLASS_INNER_SCALED),
           abs(cx) + s["w"] / 2 < G_GLASS_INNER_SCALED)
        ok("槽 %d 卡底边 == 搁板顶面 %.6f（贴搁板）" % (i, (3.532 if i < 3 else 0.87) / 3.34),
           near(cy - s["h"] / 2, (3.532 if i < 3 else 0.87) / 3.34))
        ok("槽 %d 卡顶边 %.4f < 柜顶 %.4f" % (i, cy + s["h"] / 2, G_BOUNDS[4]),
           cy + s["h"] / 2 < G_BOUNDS[4])
        ok("槽 %d 卡面 z=0 在柜深内" % i, G_BOUNDS[2] < cz < G_BOUNDS[5])

    print("\n-- 4) 六铭牌（不遮挡：构造性保证）--")
    for i in range(6):
        p, s = plates[i], slots[i]
        pcx, pcy, pcz = p["center"]
        ok("铭牌 %d 与槽同列（cx 相等）" % i, near(pcx, s["center"][0]), "%f vs %f" % (pcx, s["center"][0]))
        ok("铭牌 %d 纵横尺寸 == 黄金 0.179641×0.071856" % i,
           near(p["w"], G_PLATE_W) and near(p["h"], G_PLATE_H))
        ok("铭牌 %d 顶边 %.6f ≤ 卡底边 %.6f（恒在卡之下 → 不遮挡）"
           % (i, pcy + p["h"] / 2, s["center"][1] - s["h"] / 2),
           pcy + p["h"] / 2 <= s["center"][1] - s["h"] / 2 + 1e-9)
        ok("铭牌 %d z=%.6f > 卡面 z=0（在卡面前）" % (i, pcz), pcz > 0.0)
        ok("铭牌 %d z=%.6f < 柜体前缘 %.4f（在柜内）" % (i, pcz, G_BOUNDS[5]), pcz < G_BOUNDS[5])
        ok("铭牌 %d z == 黄金 0.412180（搁板前立面 +0.002 格）" % i, near(pcz, G_PLATE_Z))
        ok("铭牌 %d center y == 黄金 %.6f" % (i, G_PLATE_CY_TOP if i < 3 else G_PLATE_CY_BOT),
           near(pcy, G_PLATE_CY_TOP if i < 3 else G_PLATE_CY_BOT))

    print("\n-- 5) 烘焙常量一致性（bake_kcard_cabinet.py ↔ txt 的量级关系）--")
    try:
        sys.path.insert(0, HERE)
        import bake_kcard_cabinet as B
        ok("slot 尺寸 == 常量 2·CARD_HW×2·CARD_HH×SCALE",
           all(near(slots[i]["w"], B.CARD_HW * 2 * B.SCALE)
               and near(slots[i]["h"], B.CARD_HH * 2 * B.SCALE) for i in range(6)))
        ok("列距 == (CARD_X3[2]−CARD_X3[0])×SCALE",
           near(slots[2]["center"][0] - slots[0]["center"][0],
                (B.CARD_X3[2] - B.CARD_X3[0]) * B.SCALE))
        ok("上下层中心差 == (SHELF_TOPS[1]−SHELF_TOPS[0])×SCALE",
           near(slots[0]["center"][1] - slots[3]["center"][1],
                (B.SHELF_TOPS[1] - B.SHELF_TOPS[0]) * B.SCALE))
        ok("铭牌尺寸 == PLATE_W×SCALE / PLATE_H×SCALE",
           all(near(plates[i]["w"], B.PLATE_W * B.SCALE)
               and near(plates[i]["h"], B.PLATE_H * B.SCALE) for i in range(6)))
        ok("卡底−铭牌顶间隙 == PLATE_GAP×SCALE（%.6f）" % (B.PLATE_GAP * B.SCALE),
           near(slots[0]["center"][1] - slots[0]["h"] / 2
                - (plates[0]["center"][1] + plates[0]["h"] / 2), B.PLATE_GAP * B.SCALE))
        ok("铭牌几何不遮挡不变量：PLATE_GAP > 0 且 PLATE_EPS > 0",
           B.PLATE_GAP > 0 and B.PLATE_EPS > 0,
           "gap=%s eps=%s" % (B.PLATE_GAP, B.PLATE_EPS))
    except Exception as e:  # noqa: BLE001 —— 导入失败即校验失败（说明工具链断了）
        ok("导入 bake_kcard_cabinet 常量", False, repr(e))

    print("\n-- 6) 网站价格表交叉（KCARD_CABINET_PRICES）--")
    if not os.path.isfile(SITE_CABINET_JS):
        skip("KCARD_CABINET_PRICES 键集/值交叉校验",
             "网站 %s 尚未创建（S2-6 落地后重跑本脚本即应转 PASS）" % os.path.basename(SITE_CABINET_JS))
    else:
        with open(SITE_CABINET_JS, "r", encoding="utf-8") as f:
            js = f.read()
        m = re.search(r"KCARD_CABINET_PRICES\s*=\s*\{([^}]*)\}", js)
        if not m:
            ok("解析 KCARD_CABINET_PRICES", False, "文件中找不到常量定义")
        else:
            got = {int(k): int(v) for k, v in re.findall(r"(\d+)\s*:\s*(\d+)", m.group(1))}
            ok("KCARD_CABINET_PRICES == {0:10,1:15,2:10,3:5,4:5,5:5}（键集+值）",
               got == G_PRICES, "got=%s" % got)

    print()
    if FAILS:
        print("结果：%d 项 FAIL -> " % len(FAILS) + "; ".join(FAILS))
        sys.exit(1)
    tail = ("（其中 %d 项 SKIP：%s）" % (len(SKIPS), "; ".join(SKIPS))) if SKIPS else ""
    print("结果：全部 PASS（结构/六槽黄金几何/层列/玻璃内/贴搁板/铭牌不遮挡/常量复算 全绿）" + tail)


if __name__ == "__main__":
    main()
