# -*- coding: utf-8 -*-
"""一次性调查：星野层(fx)与烘焙底图的对位/透明度/去混合可逆性 + 边缘 alpha 剖面。
输出到 build/kcard_probe/，调查完可删。"""
import os
import sys

import numpy as np
from PIL import Image, ImageFilter

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
TEX_DIR = os.path.join(ROOT, "src", "main", "resources", "assets", "western_cowboy", "textures", "kcard")
OUT_DIR = os.path.join(ROOT, "build", "kcard_probe")
os.makedirs(OUT_DIR, exist_ok=True)

slug = sys.argv[1] if len(sys.argv) > 1 else "yiduck"
fin = sys.argv[2] if len(sys.argv) > 2 else "pearl"

front = Image.open(os.path.join(TEX_DIR, "front", f"{slug}-legendary-{fin}.png")).convert("RGBA")
fx = Image.open(os.path.join(TEX_DIR, "fx", "legendary.png")).convert("RGBA")
print(f"front size {front.size}  fx size {fx.size}")

fa = np.asarray(fx, dtype=np.float32) / 255.0
ba = np.asarray(front, dtype=np.float32) / 255.0
al = fa[..., 3]
print("fx alpha: max %.3f  p99 %.3f  mean %.4f  >0.90 %.4f%%  >0.50 %.4f%%  >0.05 %.2f%%" % (
    al.max(), np.percentile(al, 99), al.mean(),
    (al > 0.90).mean() * 100, (al > 0.50).mean() * 100, (al > 0.05).mean() * 100))
core = al[al > 0.5]
if core.size:
    print("fx alpha(>0.5) 分布: p50 %.3f  p90 %.3f  p99 %.3f" % (
        np.percentile(core, 50), np.percentile(core, 90), np.percentile(core, 99)))

H, W = ba.shape[:2]
row = ba[H // 2, :, 3] * 255
col = ba[:, W // 2, 3] * 255
print("front alpha y=H/2 x=0..23  :", " ".join(f"{v:3.0f}" for v in row[:24]))
print("front alpha y=H/2 x=W-24..W:", " ".join(f"{v:3.0f}" for v in row[-24:]))
print("front alpha x=W/2 y=0..23  :", " ".join(f"{v:3.0f}" for v in col[:24]))
print("front alpha x=W/2 y=H-24..W:", " ".join(f"{v:3.0f}" for v in col[-24:]))

# ---- 对位：底图高通残差 vs fx alpha 归一化互相关（平移搜索 ±24px） ----
gray = 0.2126 * ba[..., 0] + 0.7152 * ba[..., 1] + 0.0722 * ba[..., 2]
blur = np.asarray(Image.fromarray((gray * 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(8)),
                  dtype=np.float32) / 255.0
resid = gray - blur
m = 64
results = []
for dy in range(-24, 25, 2):
    for dx in range(-24, 25, 2):
        r = np.roll(np.roll(al, dy, axis=0), dx, axis=1)[m:-m, m:-m]
        s = resid[m:-m, m:-m]
        rn = r - r.mean()
        sn = s - s.mean()
        den = np.sqrt((rn ** 2).sum()) * np.sqrt((sn ** 2).sum())
        results.append((float((rn * sn).sum() / den) if den > 0 else 0.0, dx, dy))
results.sort(reverse=True)
print("对位互相关 top6 (corr, dx, dy)  [dx>0 = fx 右移后与底图最合]:")
for c, dx, dy in results[:6]:
    print(f"  {c:+.4f}  dx={dx:+d} dy={dy:+d}")

# ---- 去混合可逆性：under = (col - s*a)/(1-a)，再按同点重合成，看残差 ----
s = fa[..., :3]
a = al[..., None]
under = (ba[..., :3] - s * a) / np.maximum(1.0 - a, 0.10)
roundtrip = under * (1.0 - a) + s * a
err = np.abs(roundtrip - ba[..., :3])
mask = al > 0.05
print("去混合往返误差（仅在 fx.a>0.05 像素）: mean %.4f  p99 %.4f  max %.4f  (0-255: mean %.2f)" % (
    float(err[mask].mean()), float(np.percentile(err[mask], 99)), float(err[mask].max()),
    float(err[mask].mean()) * 255))
Image.fromarray((np.clip(err * 8, 0, 1) * 255).astype(np.uint8)).save(
    os.path.join(OUT_DIR, f"unmix_err_x8_{slug}_{fin}.png"))

# ---- 模拟：星点整体位移 (dx,dy)（按网站 over-composite 的真实形态） ----
def shifted(arr, dx, dy):
    xs = np.clip(np.arange(W) + dx, 0, W - 1)
    ys = np.clip(np.arange(H) + dy, 0, H - 1)
    return arr[np.ix_(ys, xs)]

for tag, (ddx, ddy) in {"dx40": (40, -18), "dx110": (110, -50)}.items():
    sS = shifted(s, ddx, ddy)
    aS = shifted(al, ddx, ddy)[..., None]
    sim = under * (1.0 - aS) + sS * aS
    # 用 claw 后的解出值往返：先解旧星、再落新星(=under 已解出的情况)
    Image.fromarray((np.clip(sim, 0, 1) * 255).astype(np.uint8)).save(
        os.path.join(OUT_DIR, f"star_moved_{tag}_{slug}_{fin}.png"))
print("输出:", OUT_DIR)
