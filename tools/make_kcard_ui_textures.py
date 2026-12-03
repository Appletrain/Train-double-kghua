#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""K卡浏览界面（M5 全屏黑金）GUI 九宫格精灵 → mod 资源。开发工具，产物进 jar，本脚本不进 jar。

输出:
  src/main/resources/assets/western_cowboy/textures/gui/sprites/kcard/
    panel.png / cell.png / cell_selected.png / chip.png / chip_on.png
    btn.png / btn_hover.png / btn_primary.png / btn_primary_hover.png / btn_ghost.png
    <同名>.png.mcmeta（nine_slice 九宫格声明）

口径（1.21.1 客户端字节码实证，GuiGraphics.blitNineSlicedSprite / SpriteContents）:
  - mcmeta 的 width/height **必须等于贴图实际尺寸**：它既被当 UV 归一化分母，也参与
    「目标尺寸 == 标称尺寸 → 1:1 快路径」判定；
  - border 是「贴图像素 = 屏幕像素」1:1（目标侧只做 min(border, target/2) 夹取，绝不缩放），
    所以圆角弧线在任何目标尺寸下都不糊；
  - 完整路径里中段（middle）是**平铺**（blitTiledSprite）而非拉伸 → 全部精灵的中段必须
    完全均匀（本脚本内置断言钉死），描边/高光只准出现在边条与角片里；
  - 边条沿其长边（左/右条沿 y、上/下条沿 x）同样会被平铺 → 条内颜色沿长边必须均匀。

颜色 = 网站「高级黑」色板（与 KcardBrowseScreen / KcardUiButton 顶部常量成对，改一起改）。
所有精灵 4× 超采样后 LANCZOS 缩小（圆角/描边抗锯齿），最后整体套圆角 alpha 遮罩，
防描边/高光溢到圆角之外。

用法:
  python tools/make_kcard_ui_textures.py           # 生成/覆盖 + 断言
  python tools/make_kcard_ui_textures.py --verify  # 只校验现有产物，不写入
"""
import argparse
import json
import sys
from pathlib import Path

from PIL import Image, ImageChops, ImageDraw

ROOT = Path(__file__).resolve().parents[1]
OUT_DIR = ROOT / "src" / "main" / "resources" / "assets" / "western_cowboy" / "textures" / "gui" / "sprites" / "kcard"

SS = 4  # 超采样倍数

# —— 色板（rgba，含 alpha，直接参与 GUI 混合） ——
GLASS = (28, 28, 30, 158)          # 玻璃面板底 rgba(28,28,30,.62)
GLASS_EDGE = (84, 84, 88, 76)      # 描边 rgba(84,84,88,.30)
CELL = (255, 255, 255, 12)         # 卡格底 ~rgba(255,255,255,.047)
CELL_EDGE = (84, 84, 88, 64)       # 卡格描边 rgba(84,84,88,.25)
GOLD_FILL = (232, 182, 76, 26)     # 传说金底 rgba(232,182,76,.10)
GOLD_SOFT = (232, 182, 76, 166)    # 传说金描边 rgba(232,182,76,.65)
GOLD_GLOW = (232, 182, 76, 64)     # 选中内圈微光
CHIP = (255, 255, 255, 13)         # 胶囊底
CHIP_EDGE = (84, 84, 88, 89)       # 胶囊描边 rgba(84,84,88,.35)
BTN = (28, 28, 30, 235)            # 实心按钮 #1c1c1e
BTN_EDGE = (84, 84, 88, 102)       # 按钮描边 rgba(84,84,88,.40)
BTN_HOVER = (44, 44, 46, 240)      # hover #2c2c2e
BTN_HOVER_EDGE = (120, 120, 124, 140)
PRIMARY = (232, 182, 76, 255)      # 主按钮 传说金
PRIMARY_EDGE = (255, 233, 168, 230)  # 箔金亮边
PRIMARY_HL = (255, 255, 255, 64)   # 顶部 1px 内高光
PRIMARY_SH = (0, 0, 0, 40)         # 底部 1px 压暗
PRIMARY_HOVER = (242, 196, 99, 255)  # hover 提亮
GHOST = (255, 255, 255, 15)        # 幽灵按钮底
GHOST_EDGE = (84, 84, 88, 90)


def fill_round(d, box, r, color):
    """逻辑像素圆角矩形填充（box 用 0..w / 0..h 边界坐标，右/下开区间）。"""
    d.rounded_rectangle([box[0] * SS, box[1] * SS, box[2] * SS, box[3] * SS],
                        radius=max(0.0, r) * SS, fill=color)


def stroke_fill(d, box, r, t, fill, edge):
    """内侧描边：先整块描边色，再内缩 t 填底色（描边宽恰为 t，内圆角半径 r−t）。"""
    fill_round(d, box, r, edge)
    fill_round(d, (box[0] + t, box[1] + t, box[2] - t, box[3] - t), r - t, fill)


# —— 各精灵绘制（d 为超采样画布的 Draw；w/h 为逻辑尺寸） ——

def p_panel(d, w, h):
    stroke_fill(d, (0, 0, w, h), 12, 1, GLASS, GLASS_EDGE)


def p_cell(d, w, h):
    stroke_fill(d, (0, 0, w, h), 10, 1, CELL, CELL_EDGE)


def p_cell_selected(d, w, h):
    stroke_fill(d, (0, 0, w, h), 10, 1, GOLD_FILL, GOLD_SOFT)
    stroke_fill(d, (2, 2, w - 2, h - 2), 8, 1, GOLD_FILL, GOLD_GLOW)


def p_chip(d, w, h):
    stroke_fill(d, (0, 0, w, h), 10, 1, CHIP, CHIP_EDGE)


def p_chip_on(d, w, h):
    stroke_fill(d, (0, 0, w, h), 10, 1, GOLD_FILL, GOLD_SOFT)


def p_btn(d, w, h):
    stroke_fill(d, (0, 0, w, h), 8, 1, BTN, BTN_EDGE)


def p_btn_hover(d, w, h):
    stroke_fill(d, (0, 0, w, h), 8, 1, BTN_HOVER, BTN_HOVER_EDGE)


def _primary(d, w, h, base):
    stroke_fill(d, (0, 0, w, h), 8, 1, base, PRIMARY_EDGE)
    # 顶部高光 / 底部压暗：各 1px 横线，沿 x 均匀（会被圆角遮罩裁去角外部分）
    fill_round(d, (1, 1, w - 1, 2), 0, PRIMARY_HL)
    fill_round(d, (1, h - 2, w - 1, h - 1), 0, PRIMARY_SH)


def p_btn_primary(d, w, h):
    _primary(d, w, h, PRIMARY)


def p_btn_primary_hover(d, w, h):
    _primary(d, w, h, PRIMARY_HOVER)


def p_btn_ghost(d, w, h):
    stroke_fill(d, (0, 0, w, h), 8, 1, GHOST, GHOST_EDGE)


# name, w, h, border, 外圆角半径, painter
SPECS = [
    ("panel",             40, 40, 12, 12, p_panel),
    ("cell",              32, 32, 10, 10, p_cell),
    ("cell_selected",     32, 32, 10, 10, p_cell_selected),
    ("chip",              24, 24, 10, 10, p_chip),
    ("chip_on",           24, 24, 10, 10, p_chip_on),
    ("btn",               32, 24,  8,  8, p_btn),
    ("btn_hover",         32, 24,  8,  8, p_btn_hover),
    ("btn_primary",       32, 24,  8,  8, p_btn_primary),
    ("btn_primary_hover", 32, 24,  8,  8, p_btn_primary_hover),
    ("btn_ghost",         32, 24,  8,  8, p_btn_ghost),
]


def render(name, w, h, radius, painter):
    """超采样绘制 → 圆角 alpha 遮罩 → LANCZOS 缩到逻辑尺寸。"""
    big = Image.new("RGBA", (w * SS, h * SS), (0, 0, 0, 0))
    d = ImageDraw.Draw(big)
    painter(d, w, h)
    mask = Image.new("L", (w * SS, h * SS), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, w * SS, h * SS], radius=radius * SS, fill=255)
    big.putalpha(ImageChops.multiply(big.getchannel("A"), mask))
    return big.resize((w, h), Image.LANCZOS)


def write_sprite(name, w, h, border, img):
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    png = OUT_DIR / f"{name}.png"
    img.save(png, "PNG", optimize=True)
    meta = {"gui": {"scaling": {"type": "nine_slice", "width": w, "height": h, "border": border}}}
    (OUT_DIR / f"{name}.png.mcmeta").write_text(json.dumps(meta, ensure_ascii=False), encoding="utf-8")


def middle_uniform(img, border):
    """中段均匀性：九宫格完整路径下中段会被平铺，非均匀会出接缝。"""
    w, h = img.size
    px = img.load()
    ref = px[border, border]
    for y in range(border, h - border):
        for x in range(border, w - border):
            if px[x, y] != ref:
                return ref, (x, y), px[x, y]
    return ref, None, None


def verify(verbose=True):
    """产物验收：存在/尺寸/模式/mcmeta 一致/游戏侧校验镜像/圆角/描边/中段均匀。"""
    errors = []
    for name, w, h, border, _r, _p in SPECS:
        png = OUT_DIR / f"{name}.png"
        meta_path = OUT_DIR / f"{name}.png.mcmeta"
        if not png.exists():
            errors.append(f"{name}: 缺 png")
            continue
        if not meta_path.exists():
            errors.append(f"{name}: 缺 mcmeta")
            continue
        img = Image.open(png)
        if img.size != (w, h):
            errors.append(f"{name}: 尺寸 {img.size} != ({w}, {h})")
        if img.mode != "RGBA":
            errors.append(f"{name}: 模式 {img.mode} != RGBA")
        meta = json.loads(meta_path.read_text(encoding="utf-8"))
        scaling = meta.get("gui", {}).get("scaling", {})
        if scaling != {"type": "nine_slice", "width": w, "height": h, "border": border}:
            errors.append(f"{name}: mcmeta 不符 {scaling}")
        # 游戏侧 GuiSpriteScaling$NineSlice.validate 镜像：left+right < width、top+bottom < height
        if border * 2 >= w or border * 2 >= h:
            errors.append(f"{name}: border*2 必须 < 贴图宽高（游戏侧会判非法）")
        px = img.load()
        if px[0, 0][3] != 0 or px[w - 1, h - 1][3] != 0:
            errors.append(f"{name}: 圆角处 alpha 非 0")
        if px[w // 2, 0][3] == 0 or px[w // 2, h - 1][3] == 0 or px[0, h // 2][3] == 0:
            errors.append(f"{name}: 边中点透明（描边缺失）")
        _ref, bad_xy, _bad = middle_uniform(img, border)
        if bad_xy is not None:
            errors.append(f"{name}: 中段不平铺均匀 @{bad_xy}")
        if verbose:
            ref = px[w // 2, h // 2]
            print(f"  {name:18s} {w:>3d}×{h:<3d} border={border:<3d} 中段 rgba{ref}")
    return errors


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--verify", action="store_true", help="只校验现有产物，不写入")
    args = ap.parse_args()

    if not args.verify:
        for name, w, h, border, radius, painter in SPECS:
            img = render(name, w, h, radius, painter)
            write_sprite(name, w, h, border, img)
        print(f"已生成 {len(SPECS)} 张精灵 + mcmeta → {OUT_DIR.relative_to(ROOT)}")

    print("验收:")
    errors = verify()
    if errors:
        print("断言失败:", file=sys.stderr)
        for e in errors:
            print("  ✗", e, file=sys.stderr)
        print(f"共 {len(errors)} 项", file=sys.stderr)
        return 1
    print(f"全部通过（{len(SPECS)} 张）。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
