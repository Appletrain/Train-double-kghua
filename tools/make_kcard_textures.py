#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""K卡（传说档）素材 → mod 资源。开发工具，产物进 jar，本脚本不进 jar。

输入（网站 K卡素材唯一本地落点）:
  列车网站/deploy/kcards-dist/holo/<slug>-legendary-<finish>.webp   （139 张，512×768 RGBA）
  列车网站/deploy/kcards-dist/backs/{white,black,gold,rainbow}.webp            （4 张）
  闪卡/web/cards/<slug>/assets/effects_legendary.png               （一/二代共用星野 + 三代/四代星芒层）
  闪卡/web/cards/<slug>/assets/effects_legendary_dot.png           （三代/四代光点层）
  闪卡/web/cards/<slug>/card-config.json                           （逐卡 exclusive 配色 + effectLabels 字标）
数据源（卡名/标签单一来源，绝不手写第二份）:
  列车网站/src/server/kcards.js 的 CARDS / LEVEL_LABEL / FINISH_LABEL / BACK_LABEL / P_FINISH_BY_POOL
输出:
  src/main/resources/assets/western_cowboy/textures/kcard/front/<slug>-legendary-<finish>.png
  src/main/resources/assets/western_cowboy/textures/kcard/back/<back>.png
  src/main/resources/assets/western_cowboy/textures/kcard/fx/legendary.png（一/二代共用）
  src/main/resources/assets/western_cowboy/textures/kcard/fx/<slug>-star.png、<slug>-dot.png（三代 ×11 + 四代 ×8）
  src/main/resources/assets/western_cowboy/textures/kcard/badge/{star,dot}.png（右上角「星芒/光点」字标）
  src/main/resources/assets/western_cowboy/kcard_catalog.json

处理口径:
  - 卡面文件名与网站素材同名（<slug>-legendary-<finish>），便于对账与将来重渲复核。
  - 每卡烫色集按所属池取 P_FINISH_BY_POOL（gen1/gen2 三档；gen3「青苹果」/gen4「红苹果」含专属炫彩共四档）。
  - 透明像素（a=0）RGB 一律归零：源图透明区残留绿幕色（如 89,218,83），
    线性过滤会啃出绿边——归零后在黑底下是黑边、在亮背景下也不显脏。
  - 默认 512×768 调色板 PNG（255 色 + 透明，FASTOCTREE 无抖动）。
    源图 99.97% 完全不透明、仅四角极少透明像素，调色板量化近乎无损；
    如日后觉得大，改 --size 384（LANCZOS 等比缩放）可整体减重约 35%。
  - 星野层（fx）保留真彩 RGBA（alpha 是内容本体，不做调色板量化）。
    10-10 批次九「随机掷出」模型：一/二代星野是固有外观（源素材逐字节相同 → 单张共用
    legendary.png，catalog fx=true）；三代/四代 star/dot 两层逐卡输出（<slug>-star/-dot，
    catalog fx=false）——mod 侧对这些池的旧共用路径全关，按实例掷出的 star/dot 选层
    （见 KcardTextures.fx / KcardHoloRenderer 的加色叠加路径）。
  - catalog 每卡增 fx 标志与 exclusive 配色（color/color2/edge/rim，取自 card-config.json；
    gen1/gen2 的 exclusive 占位条目只有 foil 无配色 → 视为 null，Java 端按网站回退装配）
    + accent（三代/四代专属炫彩提亮色：与网站 viewer exclusiveAccentColor 逐位同式 ——
    线性空间 HSL，s=min(s,0.6)、l=0.72，常量照抄 app.bundle.js 的 SRGBToLinear/LinearToSRGB；
    随 exclusive 块下发，渲染层徽标直接着色）。
  - 徽标 PNG（右上角「星芒/光点」）：KaiTi 25px（1024×1536 设计画布口径）×8 超采样、
    白字面 + rgba(16,21,27,0.86) 描边、紧裁墨迹框；mod 端按 1024×8 px/单位 还原网站
    954/44 右上角锚点（mod 侧常量 KcardTextures.BADGE_TEX_SCALE 必须与本文件 BADGE_SCALE 同值）。
  - 内置断言：40 卡 × 各池烫色齐全（139 张）、4 卡背 + 39 星野层 + 2 徽标齐全、尺寸一致、
    四角透明、星野层非全透明、徽标非空、调色板量化误差（MAE）不超阈值——全部可当自动验收。

用法:
  python tools/make_kcard_textures.py            # 生成/覆盖
  python tools/make_kcard_textures.py --size 384 # 降分辨率重出
  python tools/make_kcard_textures.py --verify   # 只校验现有产物，不写入
"""
import argparse
import colorsys
import hashlib
import json
import math
import os
import re
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

HERE = Path(__file__).resolve().parent                      # cowboy_build_src/tools
MOD = HERE.parent                                           # cowboy_build_src
ROOT = MOD.parent                                           # 列车ai客服
WEB = ROOT / '列车网站'

WEB_DIST = WEB / 'deploy' / 'kcards-dist'
WEB_KCARDS_JS = WEB / 'src' / 'server' / 'kcards.js'
FX_SRC = ROOT / '闪卡' / 'web' / 'cards'

RES = MOD / 'src' / 'main' / 'resources' / 'assets' / 'western_cowboy'
FRONT_DIR = RES / 'textures' / 'kcard' / 'front'
BACK_DIR = RES / 'textures' / 'kcard' / 'back'
FX_DIR = RES / 'textures' / 'kcard' / 'fx'
BADGE_DIR = RES / 'textures' / 'kcard' / 'badge'
CATALOG = RES / 'kcard_catalog.json'

LEVEL = 'legendary'
SHARED_FX = 'legendary.png'   # 一/二代全卡共用星野层文件名（见 fx_plan 说明）
BADGE_SCALE = 8               # 徽标超采样倍率（PNG px = 1024 设计画布 px × 8；mod 侧同值）
FX_ROLL_GENS = {'gen3', 'gen4'}   # 参与随机掷出 fx 的池（三代青苹果 / 四代红苹果）
QUANT_MAE_LIMIT = 10.0   # 调色板量化平均绝对误差上限（0~255 标度）


def parse_js():
    """从 kcards.js 解析 CARDS、三个标签表与分池烫色表（不做二次手抄）。"""
    src = WEB_KCARDS_JS.read_text(encoding='utf-8')

    m = re.search(r'export const CARDS = \[(.*?)\n\];', src, re.S)
    assert m, 'kcards.js 里没找到 CARDS 数组'
    cards = []
    for line in m.group(1).splitlines():
        line = line.strip().rstrip(',')
        if not line.startswith('{'):
            continue
        c = {}
        for key, val in re.findall(r"(\w+):\s*('[^']*'|\d+|true|false)", line):
            if val.startswith("'"):
                c[key] = val[1:-1]
            elif val in ('true', 'false'):
                c[key] = (val == 'true')
            else:
                c[key] = int(val)
        assert 'slug' in c and 'title' in c, f'CARDS 条目解析失败: {line}'
        cards.append(c)

    def labels(name):
        mm = re.search(rf'export const {name} = \{{([^}}]*)\}}', src)
        assert mm, f'kcards.js 里没找到 {name}'
        return dict(re.findall(r"(\w+):\s*'([^']*)'", mm.group(1)))

    levels = labels('LEVEL_LABEL')
    finishes = labels('FINISH_LABEL')
    backs = labels('BACK_LABEL')
    assert len(cards) == 40, f'期望 40 张卡（16+5+11 含冷眸 + 四代 8），解析到 {len(cards)}'
    assert set(finishes) == {'silver', 'gold', 'pearl', 'exclusive'}, finishes
    assert set(backs) == {'white', 'black', 'gold', 'rainbow'}, backs
    assert levels.get(LEVEL), levels

    # 分池烫色表（键序即抽取序，也是每卡的卡面文件集）：gen1/gen2 三档、gen3 四档。
    m = re.search(r'export const P_FINISH_BY_POOL = \{(.*?)\n\};', src, re.S)
    assert m, 'kcards.js 里没找到 P_FINISH_BY_POOL'
    pool_finishes = {}
    for pool, body in re.findall(r'(\w+):\s*\{([^}]*)\}', m.group(1)):
        keys = re.findall(r'(\w+):\s*[\d.]+', body)
        assert keys, f'P_FINISH_BY_POOL.{pool} 解析不到烫色键'
        pool_finishes[pool] = keys
    for c in cards:
        assert c.get('gen') in pool_finishes, f'卡 {c["slug"]} 的池 {c.get("gen")} 不在 P_FINISH_BY_POOL'
        for f in pool_finishes[c['gen']]:
            assert f in finishes, f'P_FINISH_BY_POOL.{c["gen"]} 的烫色 {f} 不在 FINISH_LABEL'
    return cards, levels, finishes, backs, pool_finishes


def normalize_alpha(im):
    """RGBA 透明像素 RGB 归零（去绿幕残色），半透明保留。"""
    im = im.convert('RGBA')
    px = im.load()
    w, h = im.size
    for y in range(h):
        for x in range(w):
            r, g, b, a = px[x, y]
            if a == 0 and (r or g or b):
                px[x, y] = (0, 0, 0, 0)
    return im


def convert(src: Path, dst: Path, size):
    im = normalize_alpha(Image.open(src))
    if (im.width, im.height) != size:
        im = im.resize(size, Image.LANCZOS)
    q = im.quantize(colors=255, method=Image.FASTOCTREE, dither=Image.Dither.NONE)
    q.save(dst, optimize=True, compress_level=9)
    return im, q


def convert_fx(src: Path, dst: Path, size):
    """星野层（fx）：alpha 是内容本体 → 保留真彩 RGBA，不做调色板量化。"""
    im = normalize_alpha(Image.open(src))
    if (im.width, im.height) != size:
        im = im.resize(size, Image.LANCZOS)
    im.save(dst, optimize=True, compress_level=9)
    return im


def mae(orig: Image.Image, pal: Image.Image):
    """调色板量化误差：逐像素（采样 1/16）RGB 平均绝对差，只算两边都可见的像素。"""
    a = orig.convert('RGBA')
    b = pal.convert('RGBA')
    pa, pb = a.load(), b.load()
    tot, n = 0, 0
    for y in range(0, a.height, 16):
        for x in range(0, a.width, 16):
            ra, ga, ba, aa = pa[x, y]
            rb, gb, bb, ab = pb[x, y]
            if aa < 8 or ab < 8:
                continue
            tot += abs(ra - rb) + abs(ga - gb) + abs(ba - bb)
            n += 3
    return tot / max(1, n)


def expected_names(cards, pool_finishes, backs):
    fronts = [f'{c["slug"]}-{LEVEL}-{f}.png' for c in cards for f in pool_finishes[c['gen']]]
    backf = [f'{b}.png' for b in ('white', 'black', 'gold', 'rainbow')]
    return fronts, backf


def _srgb_to_linear(c):
    """照抄 app.bundle.js 的 SRGBToLinear（常量勿换近似式，accent 色需与网站逐位一致）。"""
    return c * 0.0773993808 if c < 0.04045 else (c * 0.9478672986 + 0.0521327014) ** 2.4


def _linear_to_srgb(c):
    """照抄 app.bundle.js 的 LinearToSRGB。"""
    return c * 12.92 if c < 31308e-7 else 1.055 * c ** 0.41666 - 0.055


def lift_accent_linear(hexstr):
    """专属炫彩提亮色 = 网站 viewer exclusiveAccentColor 的 Python 逐位镜像。

    网站走 three.js：new Color(hex)（sRGB→线性工作空间）→ getHSL/setHSL(l=0.72,
    s=min(s,0.6))（默认在**线性空间**做 HSL）→ getHexString()（线性→sRGB）。
    样例锚点：kg #c0392b → #f2c6c4、kotoba #a06ee8 → #d3c4f2（已与已上线
    holo 内圈线实拍像素对照吻合）。
    """
    r, g, b = (int(hexstr.lstrip('#')[i:i + 2], 16) / 255 for i in (0, 2, 4))
    hh, ll, ss = colorsys.rgb_to_hls(_srgb_to_linear(r), _srgb_to_linear(g), _srgb_to_linear(b))
    r, g, b = colorsys.hls_to_rgb(hh, 0.72, min(ss, 0.6))
    to = lambda c: min(255, max(0, math.floor(_linear_to_srgb(min(1.0, max(0.0, c))) * 255 + 0.5)))
    return '#%02x%02x%02x' % (to(r), to(g), to(b))


def exclusive_of(slug):
    """逐卡读取 闪卡/web/cards/<slug>/card-config.json 的 exclusive 烫色配色。

    gen1/gen2 的 config 里也有 key=exclusive 的占位条目，但只有 foil、无 color/edge
    （那些池根本不抽专属炫彩）→ 视为无配色（None），Java 端按网站 uniform 初值装配。
    只有带 color/edge 的真实配置（三代 11 张 + 四代 8 张）才写进 catalog；字段缺省即不写入
    （Java 端回退规则照网站：color2→color、edge→[color,color2]、rim→无）。
    accent（10-10 批次九）= 网站 viewer exclusiveAccentColor 的预计算镜像：
    base = color2 || color；hasPalette = edge || rim || color2；两者齐才提亮
    （不齐时网站回退 #c9a24a，写进 catalog 反而是错的 → 省略，Java 端同回退）。
    """
    p = FX_SRC / slug / 'card-config.json'
    assert p.exists(), f'缺 card-config {p}'
    cfg = json.loads(p.read_text(encoding='utf-8'))
    for f in cfg.get('finishes', []):
        if f.get('key') != 'exclusive':
            continue
        if not (f.get('color') or f.get('edge')):
            return None
        out = {}
        for k in ('color', 'color2'):
            if f.get(k):
                out[k] = f[k]
        for k in ('edge', 'rim'):
            if f.get(k):
                out[k] = list(f[k])
        base = out.get('color2') or out.get('color')
        if base and (out.get('edge') or out.get('rim') or out.get('color2')):
            out['accent'] = lift_accent_linear(base)
        return out
    return None


def fx_plan(cards):
    """星野层输出计划（10-10 批次九「随机掷出」模型；10-24 四代沿用）。

    一/二代 = 固有星野（21 张源素材逐字节相同 → 单张共用 fx/legendary.png，
    catalog fx=true，mod 侧走旧 un-mix/re-mix 路径）；
    三代/四代 = 实例掷出 star/dot 两层，逐卡输出 <slug>-star.png（源 effects_legendary.png）
    与 <slug>-dot.png（源 effects_legendary_dot.png），catalog fx=false
    （mod 侧旧共用路径对这些池全关、绝不套共用图）。
    返回 (期望输出文件名列表, [(源路径, 目标文件名), ...])——目标文件名全局唯一，
    调用方按 keep 集清理旧模式残留。
    """
    old = [c for c in cards if c.get('gen') not in FX_ROLL_GENS]
    modern = [c for c in cards if c.get('gen') in FX_ROLL_GENS]
    assert old, '没有一/二代卡？'
    assert modern, '没有三代/四代卡？'

    old_srcs = {c['slug']: FX_SRC / c['slug'] / 'assets' / 'effects_legendary.png' for c in old}
    for p in old_srcs.values():
        assert p.exists(), f'缺星野层素材 {p}'
    assert len({hashlib.md5(p.read_bytes()).hexdigest() for p in old_srcs.values()}) == 1, \
        '一/二代星野层不再是同一张图？共用模式失效，需改回 per-slug 输出'
    jobs = [(next(iter(old_srcs.values())), SHARED_FX)]

    for c in modern:
        star = FX_SRC / c['slug'] / 'assets' / 'effects_legendary.png'
        dot = FX_SRC / c['slug'] / 'assets' / 'effects_legendary_dot.png'
        assert star.exists(), f'缺星芒层素材 {star}'
        assert dot.exists(), f'缺光点层素材 {dot}'
        jobs.append((star, f'{c["slug"]}-star.png'))
        jobs.append((dot, f'{c["slug"]}-dot.png'))
    return [name for _src, name in jobs], jobs


def badge_labels(cards):
    """「星芒/光点」字标文本：从三代/四代 card-config 的 legendary.effectLabels 读
    （单一来源，绝不手抄），断言 19 张完全一致。"""
    labels = None
    for c in cards:
        if c.get('gen') not in FX_ROLL_GENS:
            continue
        cfg = json.loads((FX_SRC / c['slug'] / 'card-config.json').read_text(encoding='utf-8'))
        lv = next((l for l in cfg.get('levels', []) if l.get('key') == LEVEL), None)
        assert lv and lv.get('effectLabels'), f'{c["slug"]} 的 legendary 档缺 effectLabels'
        if labels is None:
            labels = lv['effectLabels']
        else:
            assert labels == lv['effectLabels'], \
                f'{c["slug"]} 的 effectLabels 与首卡不一致: {lv["effectLabels"]} != {labels}'
    assert labels and labels.get('star') and labels.get('dot'), labels
    return labels


def badge_font():
    """徽标字体：必须与网站 badgeTexture 同族（KaiTi=simkai.ttf）；找不到直接失败。"""
    cands = [
        Path(os.environ.get('WINDIR', 'C:/Windows')) / 'Fonts' / 'simkai.ttf',
        '/System/Library/Fonts/STHeiti Light.ttc',
        '/usr/share/fonts/opentype/noto/NotoSerifCJK-Regular.ttc',
    ]
    p = next((c for c in cands if c.is_file()), None)
    assert p, '找不到楷体字体（simkai.ttf）——徽标字面必须与网站 badgeTexture 同字体'
    return str(p)


def write_badges(labels):
    """徽标 PNG（白字面 + 深色描边，渲染时按烫色顶点着色）。

    照网站 viewer badgeTexture 观感：字号 25px（1024×1536 设计画布）、
    textAlign right / textBaseline top、stroke rgba(16,21,27,0.86) lineWidth=1、
    位置 (954, 44)。本脚本按 BADGE_SCALE 超采样渲染、紧裁墨迹框 —— mod 端
    按「1024×BADGE_SCALE px/单位」把 PNG 右缘/顶缘贴到 954/44 锚点
    （紧裁与浏览器的行距空隙差 ~1px 设计坐标，512 贴图下不可见）。
    """
    font_path = badge_font()
    sweep = max(1, round(BADGE_SCALE / 2))   # 浏览器 lineWidth=1 居中 → 外向 0.5px × 缩放
    font = ImageFont.truetype(font_path, 25 * BADGE_SCALE)
    outs = []
    for kind in ('star', 'dot'):
        text = labels[kind]
        probe = ImageDraw.Draw(Image.new('RGBA', (1, 1)))
        bbox = probe.textbbox((0, 0), text, font=font, stroke_width=sweep)
        pad = sweep + 4
        im = Image.new('RGBA', (bbox[2] - bbox[0] + 2 * pad, bbox[3] - bbox[1] + 2 * pad), (0, 0, 0, 0))
        ImageDraw.Draw(im).text((pad - bbox[0], pad - bbox[1]), text, font=font,
                                fill=(255, 255, 255, 255), stroke_width=sweep,
                                stroke_fill=(16, 21, 27, 219))
        im = im.crop(im.getbbox())   # 紧裁：PNG 框 = 墨迹框（含描边）
        dst = BADGE_DIR / f'{kind}.png'
        im.save(dst, optimize=True, compress_level=9)
        outs.append(dst)
    return outs


def verify(size, fronts, backf, fxf, badgef):
    ok = True
    got_front = sorted(p.name for p in FRONT_DIR.glob('*.png'))
    got_back = sorted(p.name for p in BACK_DIR.glob('*.png'))
    got_fx = sorted(p.name for p in FX_DIR.glob('*.png'))
    got_badge = sorted(p.name for p in BADGE_DIR.glob('*.png'))
    for name, want, have in (('front', fronts, got_front), ('back', backf, got_back),
                             ('fx', fxf, got_fx), ('badge', badgef, got_badge)):
        missing = sorted(set(want) - set(have))
        extra = sorted(set(have) - set(want))
        if missing:
            ok = False
            print(f'[X] {name} 缺 {len(missing)} 张: {missing[:5]}…')
        if extra:
            print(f'[!] {name} 多出 {len(extra)} 张（旧批次残留？）: {extra[:5]}…')
    for d in (FRONT_DIR, BACK_DIR):
        for p in sorted(d.glob('*.png')):
            im = Image.open(p).convert('RGBA')
            if im.size != size:
                ok = False
                print(f'[X] {p.name} 尺寸 {im.size} ≠ {size}')
            w, h = im.size
            for xy in ((0, 0), (w - 1, 0), (0, h - 1), (w - 1, h - 1)):
                if im.getpixel(xy)[3] != 0:
                    ok = False
                    print(f'[X] {p.name} 角 {xy} 不透明')
                    break
    for p in sorted(FX_DIR.glob('*.png')):
        im = Image.open(p).convert('RGBA')
        if im.size != size:
            ok = False
            print(f'[X] {p.name} 尺寸 {im.size} ≠ {size}')
            continue
        # 星野层必须有内容：抽样统计 a>32 覆盖率，全空 = 素材/管线出错。
        a = im.getchannel('A')
        w, h = im.size
        lit = sum(1 for y in range(0, h, 4) for x in range(0, w, 4) if a.getpixel((x, y)) > 32)
        cover = lit / ((w // 4) * (h // 4))
        if cover < 0.0005:
            ok = False
            print(f'[X] {p.name} 星野层几乎全透明（覆盖率 {cover * 100:.3f}%）')
    # 徽标：非空墨迹 + 尺寸合理（两个双字标 K=8 超采样应 ~300-450×~170-260）
    for name in badgef:
        p = BADGE_DIR / name
        if not p.exists():
            continue   # 缺失已在上面的集合比对报过
        im = Image.open(p).convert('RGBA')
        w, h = im.size
        if not (200 <= w <= 640 and 120 <= h <= 320):
            ok = False
            print(f'[X] {name} 尺寸异常 {im.size}（期望 K={BADGE_SCALE} 超采样紧裁框）')
            continue
        a = im.getchannel('A')
        lit = sum(1 for y in range(0, h, 2) for x in range(0, w, 2) if a.getpixel((x, y)) > 32)
        if lit / ((w // 2) * (h // 2)) < 0.15:
            ok = False
            print(f'[X] {name} 墨迹覆盖率过低（{lit / ((w // 2) * (h // 2)):.3f}）')
    return ok


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--size', type=int, default=512,
                    help='卡面宽（默认 512，高=宽×1.5；建议 512 或 384）')
    ap.add_argument('--verify', action='store_true', help='只校验现有产物，不写入')
    args = ap.parse_args()
    size = (args.size, int(args.size * 1.5))

    cards, levels, finishes, backs, pool_finishes = parse_js()
    fronts, backf = expected_names(cards, pool_finishes, backs)
    fxf, fx_jobs = fx_plan(cards)
    badgef = ['star.png', 'dot.png']

    if args.verify:
        if verify(size, fronts, backf, fxf, badgef):
            print(f'[OK] 产物齐全且规格正确（{len(fronts)}+{len(backf)}+{len(fxf)}+{len(badgef)} 张，'
                  f'{size[0]}×{size[1]}）')
            return 0
        return 1

    FRONT_DIR.mkdir(parents=True, exist_ok=True)
    BACK_DIR.mkdir(parents=True, exist_ok=True)
    FX_DIR.mkdir(parents=True, exist_ok=True)
    BADGE_DIR.mkdir(parents=True, exist_ok=True)

    total = 0
    worst = (0.0, '')
    for c in cards:
        for f in pool_finishes[c['gen']]:
            src = WEB_DIST / 'holo' / f'{c["slug"]}-{LEVEL}-{f}.webp'
            assert src.exists(), f'缺素材 {src}'
            dst = FRONT_DIR / f'{c["slug"]}-{LEVEL}-{f}.png'
            orig, _ = convert(src, dst, size)
            total += dst.stat().st_size
            e = mae(orig, Image.open(dst))
            if e > worst[0]:
                worst = (e, dst.name)
            if e > QUANT_MAE_LIMIT:
                print(f'[!] 量化误差偏大 {dst.name}: MAE={e:.1f}')

    for b in backs:
        src = WEB_DIST / 'backs' / f'{b}.webp'
        assert src.exists(), f'缺素材 {src}'
        dst = BACK_DIR / f'{b}.png'
        orig, _ = convert(src, dst, size)
        total += dst.stat().st_size

    for src, name in fx_jobs:
        dst = FX_DIR / name
        convert_fx(src, dst, size)
        total += dst.stat().st_size
    keep = set(fxf)
    for p in FX_DIR.glob('*.png'):   # 清掉旧模式残留（共用/逐卡切换、改名）
        if p.name not in keep:
            p.unlink()

    fx_labels = badge_labels(cards)   # 单一来源：三代/四代 card-config 的 effectLabels（徽标字面与 mod 文案共用）
    for p in write_badges(fx_labels):
        total += p.stat().st_size

    catalog = {
        'level': LEVEL,
        'levelLabel': levels[LEVEL],
        'fxLabels': {'star': fx_labels['star'], 'dot': fx_labels['dot']},   # mod 文案「星芒/光点」（没有就不加由 Java 侧 fxLabel() 归一）
        'finishes': {k: finishes[k] for k in ('silver', 'gold', 'pearl', 'exclusive')},
        'backs': {k: backs[k] for k in ('white', 'black', 'gold', 'rainbow')},
        'cards': [{'slug': c['slug'], 'title': c['title'], 'english': c.get('english', ''),
                   'num': c.get('num', 0), 'gen': c.get('gen', ''), 'rare': bool(c.get('rare')),
                   'fx': c.get('gen') not in FX_ROLL_GENS,   # 旧代固有星野=true；三代/四代掷出模型=false（见 fx_plan）
                   'exclusive': exclusive_of(c['slug'])}
                  for c in cards],
    }
    CATALOG.write_text(json.dumps(catalog, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')

    print(f'[OK] 生成 {len(fronts)} 张卡面 + {len(backf)} 张卡背 + {len(fxf)} 张星野层 + '
          f'{len(badgef)} 张徽标 @ {size[0]}×{size[1]}，'
          f'合计 {total / 1024 / 1024:.1f} MB；最差量化 MAE={worst[0]:.1f}（{worst[1]}）')
    print(f'[OK] catalog: {CATALOG.name}（{len(catalog["cards"])} 卡，供物品名/提示用）')
    return 0 if verify(size, fronts, backf, fxf, badgef) else 1


if __name__ == '__main__':
    sys.exit(main())
