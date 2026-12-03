#!/usr/bin/env python3
"""K卡闪卡离线预览 + 对账（动渲染后、发版前必跑，钉死朝向/镜像/Δ 方法论类错误）。

做法：用与 Java 相同几何和同一份着色器，在本机 GL 下离屏渲染，跑五道门：
  - G1 基准保持：t=0 ∧ 死正 ∧ 不摆动 → 输出应与网站烘焙图逐像素一致（MAE ≤1.5）；
    并断言「零漂移不变量」：t=0 时 drift 开/关输出逐位相同（星点漂移必须 t=0 恒零）；
  - G2 闪烁活性：死正不摆动、drift=0，t=0 vs t=5 必须不同（Δ 参考点若误用当前时间，此项归零）；
  - G3 烫色区分：缓摆两端（±13°），silver/gold/pearl 两两色距下限；
  - G4 星野层：同视角下 fx 开/关必须有可测差异（含网站分层视差）；
  - G5 星野漂移：死正不摆动、固定 t=20，drift 开/关必须有可测差异（t 相同 → 差异只可能来自漂移）。
G2/G4/G5 为稀疏亮点效果，按「均值 + 峰值 + 变化像素数」三指标联合判定（阈值见常量区）。
另出掠射/缓摆/漂移差分预览图供人工目检。

用法: python tools/preview_kcard_shader.py [slug] [finish] [back]
输出写到 build/kcard_preview/。
"""
import os
import re
import sys
import glob
import zipfile

import numpy as np
import moderngl
from PIL import Image

# 缓摆幅度上限（tan13°≈0.23）对应的两端视角；G3/G4 用。
VIEW_POS = (0.23, 0.0, 0.974)
VIEW_NEG = (-0.23, 0.0, 0.974)
# G2/G4 是「稀疏亮点」类效果（星点/星野层），全图均值被大量暗区稀释 →
# 三指标联合判定：均值下限 + 单像素峰值下限 + 明显变化像素数下限。
# 2026-10-04 实测（fx 层改 un-mix/re-mix 含视差后）：G2 均值 0.0147/峰值 17/2004 像素；
# G4 均值 0.50/峰值 120/31392 像素；G5 均值 2.37。（回归时三项全归 0）
ANIM_MEAN_MIN = 0.005
ANIM_PEAK_MIN = 3
ANIM_PIX_MIN = 200
G3_MIN = 3.0    # 烫色两两色距下限（实测 min 8.90，取 3 倍安全边距）

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, ".."))
SHADER_DIR = os.path.join(ROOT, "src", "main", "resources", "assets", "western_cowboy", "shaders", "core")
TEX_DIR = os.path.join(ROOT, "src", "main", "resources", "assets", "western_cowboy", "textures", "kcard")
OUT_DIR = os.path.join(ROOT, "build", "kcard_preview")

# 与 KcardItemRenderHook 保持一致的几何（正面在 z=ZB，法线 +Z，与网站/原版平面物品同构）
ZF, ZB = 0.49, 0.51
YT, YB = 1.25, -0.25
FRONT = [(0, YT, ZB, 0, 0, 0, 0, 1), (0, YB, ZB, 0, 1, 0, 0, 1),
         (1, YB, ZB, 1, 1, 0, 0, 1), (1, YT, ZB, 1, 0, 0, 0, 1)]
BACK = [(1, YT, ZF, 0, 0, 0, 0, -1), (1, YB, ZF, 0, 1, 0, 0, -1),
        (0, YB, ZF, 1, 1, 0, 0, -1), (0, YT, ZF, 1, 0, 0, 0, -1)]

W, H = 512, 768


def find_vanilla_client_jar():
    p = os.path.expanduser("~/.gradle/caches/fabric-loom/1.21.1/minecraft-client.jar")
    if os.path.exists(p):
        return p
    hits = glob.glob(os.path.expanduser("~/.gradle/caches/fabric-loom/**/minecraft-client.jar"), recursive=True)
    if not hits:
        sys.exit("找不到原版 minecraft-client.jar")
    return hits[0]


_inc = {}


def load_include(name):
    if name not in _inc:
        with zipfile.ZipFile(find_vanilla_client_jar()) as z:
            raw = z.read(f"assets/minecraft/shaders/include/{name}").decode("utf-8")
        _inc[name] = "\n".join(l for l in raw.splitlines() if not l.strip().startswith("#version"))
    return _inc[name]


def preprocess(src):
    return re.sub(r"#moj_import\s*<([^>]+)>", lambda m: load_include(m.group(1)), src)


def load_stage(ext):
    with open(os.path.join(SHADER_DIR, "kcard_holo" + ext), encoding="utf-8") as f:
        return preprocess(f.read())


def make_vertex_buffer(quad):
    # 4 顶点 QUADS → 6 顶点三角形对；属性布局对齐 DefaultVertexFormat.NEW_ENTITY
    # （UV1/UV2 游戏里是 16 位整数，离线测试用 32 位整数等价，着色器都读成 ivec2）
    order = [0, 1, 2, 0, 2, 3]
    dt = np.dtype([("Position", "<f4", 3), ("Color", "<f4", 4), ("UV0", "<f4", 2),
                   ("UV1", "<i4", 2), ("UV2", "<i4", 2), ("Normal", "<f4", 3)])
    buf = np.zeros(len(order), dtype=dt)
    for k, i in enumerate(order):
        x, y, z, u, v, nx, ny, nz = quad[i]
        buf[k] = ((x, y, z), (1, 1, 1, 1), (u, v), (0, 0), (240, 240), (nx, ny, nz))
    return buf


FINISH_IDS = {"pearl": (0.0, 0.9), "silver": (1.0, 0.3), "gold": (3.0, 0.6), "original": (2.0, 0.0)}
BACK_IDS = {"white": 0.0, "black": 1.0, "gold": 2.0, "rainbow": 3.0}


def render(ctx, prog, tex, quad, uview, front, finish="gold", back_style=0.0,
           time=0.0, swing=0.0, fx_tex=None, drift=1.0):
    vbo = ctx.buffer(make_vertex_buffer(quad).tobytes())
    vao = ctx.vertex_array(prog, [(vbo, "3f 4f 2f 2i 2i 3f",
                                   "Position", "Color", "UV0", "UV1", "UV2", "Normal")])
    # 模型空间 x∈[0,1], y∈[-0.25,1.25] 铺满 NDC，并复刻真实观察者的左右：
    #   正面观察者在 +Z（观察者右 = +X）→ x=0 出现在画面左侧（sx=+2, tx=-1）
    #   背面观察者在 -Z（观察者右 = -X）→ x=0 出现在画面右侧（sx=-2, tx=+1）
    sx = 2.0 if front else -2.0
    tx = -1.0 if front else 1.0
    sy = 4.0 / 3.0
    model = np.array([
        [sx, 0, 0, tx],
        [0, sy, 0, -2.0 / 3.0],
        [0, 0, 1, 0],
        [0, 0, 0, 1],
    ], dtype=np.float32)
    proj = np.eye(4, dtype=np.float32)
    prog["ModelViewMat"].write(model.T.tobytes())
    prog["ProjMat"].write(proj.T.tobytes())
    prog["ColorModulator"].value = (1.0, 1.0, 1.0, 1.0)
    # 光照方向顺法线翻转，钉死在满亮（lightAccum=1）：MAE 门只查几何/UV/Δ 恒等，
    # 真实 GUI 平铺光照为 0.976（GlStateManager.setupGuiFlatDiffuseLighting，见 KcardItemRenderHook 注释），
    # 差异 2.4% 属原版平面物品同款，不入此门。
    prog["Light0_Direction"].value = (0.0, 0.0, 1.0 if front else -1.0)
    prog["Light1_Direction"].value = (0.0, 0.0, 1.0 if front else -1.0)
    prog["FogStart"].value = 1e9
    prog["FogEnd"].value = 1e9 + 1
    prog["FogColor"].value = (0.0, 0.0, 0.0, 0.0)
    uv = np.array(uview, dtype=np.float32)
    uv = uv / np.linalg.norm(uv)
    prog["uView"].value = tuple(float(v) for v in uv)
    prog["uTime"].value = time
    prog["uSwing"].value = swing
    prog["uHasFx"].value = 1.0 if fx_tex is not None else 0.0
    prog["uDrift"].value = drift
    fid, foil = FINISH_IDS.get(finish, FINISH_IDS["gold"])
    prog["uFoil"].value = foil
    prog["uFinish"].value = fid
    prog["uBackStyle"].value = back_style
    prog["uPass"].value = 0.0 if front else 1.0
    prog["uAlphaCut"].value = 0.5
    tex.use(0)
    white = ctx.texture((16, 16), 4, b"\xff" * (16 * 16 * 4))
    white.use(1)
    white.use(2)
    # 星野层：缺失时也绑有效贴图（fsh 里 uHasFx=0 贡献为零，同 Java 端纪律）。
    (fx_tex if fx_tex is not None else tex).use(3)
    # 复刻 MC：ShaderInstance.setDefaultUniforms 每次绘制把 RenderSystem.shaderTextures[i]
    # 灌进 samplerMap，apply() 再 glUniform1i(SamplerN = 单元 N)。独立 GL 上下文没有这层，
    # 缺了它 Sampler1/2 会停在默认 0 → 光图/覆盖层错采到卡贴图 → 全黑。
    for i, n in enumerate(("Sampler0", "Sampler1", "Sampler2", "Sampler3")):
        if n in prog:
            prog[n].value = i

    fbo = ctx.simple_framebuffer((W, H))
    fbo.use()
    ctx.clear(0.0, 0.0, 0.0, 0.0)
    ctx.enable(moderngl.NOTHING)
    vao.render(moderngl.TRIANGLES, vertices=6)
    raw = fbo.read(components=3)
    arr = np.frombuffer(raw, dtype=np.uint8).reshape(H, W, 3)
    return np.flipud(arr)  # GL 底行在前 → 翻成图像序


def spark_stats(a, b):
    """两帧差的三指标：(均值, 峰值, 差值>2 的像素数)。稀疏亮点效果用。"""
    d = np.abs(a.astype(np.int16) - b.astype(np.int16))
    return float(d.mean()), float(d.max()), int((d > 2).sum())


def anim_pass(stats):
    m, peak, n = stats
    return m >= ANIM_MEAN_MIN and peak >= ANIM_PEAK_MIN and n >= ANIM_PIX_MIN


def main():
    slug = sys.argv[1] if len(sys.argv) > 1 else "abstract"
    finish = sys.argv[2] if len(sys.argv) > 2 else "gold"
    back = sys.argv[3] if len(sys.argv) > 3 else "rainbow"
    os.makedirs(OUT_DIR, exist_ok=True)

    ctx = moderngl.create_standalone_context()
    prog = ctx.program(vertex_shader=load_stage(".vsh"), fragment_shader=load_stage(".fsh"))

    def tex_for(path):
        img = Image.open(path).convert("RGBA")
        if img.size != (W, H):
            img = img.resize((W, H))
        # 与 MC 一致：不翻转上传，纹理 v=0 = PNG 顶行
        t = ctx.texture((W, H), 4, img.tobytes())
        t.filter = (moderngl.LINEAR, moderngl.LINEAR)
        return t

    front_png = os.path.join(TEX_DIR, "front", f"{slug}-legendary-{finish}.png")
    back_png = os.path.join(TEX_DIR, "back", f"{back}.png")
    fx_png = os.path.join(TEX_DIR, "fx", f"{slug}.png")   # 先探 per-slug（同 KcardTextures.fx）
    if not os.path.exists(fx_png):
        fx_png = os.path.join(TEX_DIR, "fx", "legendary.png")
    if not os.path.exists(front_png):
        sys.exit(f"卡面贴图不存在: {front_png}")

    front_tex = tex_for(front_png)
    fx_tex = tex_for(fx_png) if os.path.exists(fx_png) else None
    print(f"[素材] 卡面={os.path.basename(front_png)}  星野层={os.path.basename(fx_png) if fx_tex else '（无）'}")

    ok = True
    bs = BACK_IDS.get(back, 0.0)

    # ---- G1 基准保持：t=0 ∧ 死正 ∧ 不摆动 → 输出应等于烘焙图（Δ 恒等） ----
    # drift=1（出厂默认）下跑：同时验证「零漂移不变量」（t=0 位移逐位为 0）。
    ref = np.asarray(Image.open(front_png).convert("RGB"), dtype=np.int16)
    got = render(ctx, prog, front_tex, FRONT, (0, 0, 1), True, finish, bs,
                 time=0.0, swing=0.0, fx_tex=fx_tex).astype(np.int16)
    g1 = float(np.abs(ref - got).mean())
    print(f"[G1 基准保持] 正面 死正·t0·不摆动 vs 烘焙图 MAE = {g1:.2f}（≤1.5）")
    Image.fromarray(got.astype(np.uint8)).save(os.path.join(OUT_DIR, f"dead_front_{slug}_{finish}.png"))
    if g1 > 1.5:
        ok = False
        Image.fromarray(np.abs(ref - got).astype(np.uint8)).save(os.path.join(OUT_DIR, "diff_front.png"))
    got0 = render(ctx, prog, front_tex, FRONT, (0, 0, 1), True, finish, bs,
                  time=0.0, swing=0.0, fx_tex=fx_tex, drift=0.0).astype(np.int16)
    neq = int(np.abs(got - got0).max())
    print(f"[G1 零漂移不变量] t=0 死正 drift=1 vs drift=0：最大像素差 = {neq}（须 =0，逐位一致）")
    if neq != 0:
        ok = False

    if os.path.exists(back_png):
        refb = np.asarray(Image.open(back_png).convert("RGB"), dtype=np.int16)
        gotb = render(ctx, prog, tex_for(back_png), BACK, (0, 0, -1), False, finish, bs,
                      time=0.0, swing=0.0).astype(np.int16)
        g1b = float(np.abs(refb - gotb).mean())
        print(f"[G1 基准保持] 背面 死正·t0 vs 烘焙图 MAE = {g1b:.2f}（≤1.5）")
        Image.fromarray(gotb.astype(np.uint8)).save(os.path.join(OUT_DIR, f"dead_back_{back}.png"))
        if g1b > 1.5:
            ok = False
            Image.fromarray(np.abs(refb - gotb).astype(np.uint8)).save(os.path.join(OUT_DIR, "diff_back.png"))

    # ---- G2 闪烁活性：死正不摆动、drift=0，星点必须随时间变化（时间项若被 Δ 差没 → 此项归零） ----
    t0d0 = render(ctx, prog, front_tex, FRONT, (0, 0, 1), True, finish, bs,
                  time=0.0, swing=0.0, fx_tex=fx_tex, drift=0.0).astype(np.int16)
    t5 = render(ctx, prog, front_tex, FRONT, (0, 0, 1), True, finish, bs,
                time=5.0, swing=0.0, fx_tex=fx_tex, drift=0.0).astype(np.int16)
    s2 = spark_stats(t0d0, t5)
    print(f"[G2 闪烁活性] 死正 t0 vs t5（drift=0）：帧差均值={s2[0]:.4f} 峰值={s2[1]:.0f} 变化像素={s2[2]}"
          f"（门：≥{ANIM_MEAN_MIN} / ≥{ANIM_PEAK_MIN} / ≥{ANIM_PIX_MIN}）")
    # 差分放大图（×8）供目检星点分布
    d = np.abs(t5 - t0d0)
    Image.fromarray(np.clip(d * 8, 0, 255).astype(np.uint8)).save(
        os.path.join(OUT_DIR, f"twinkle_diff_{slug}_{finish}.png"))
    Image.fromarray(t5.astype(np.uint8)).save(os.path.join(OUT_DIR, f"twinkle_front_{slug}_{finish}.png"))
    if not anim_pass(s2):
        ok = False

    # ---- G3 烫色区分：缓摆两端视角下 silver/gold/pearl 两两色距 ----
    for label, view in (("+13°", VIEW_POS), ("-13°", VIEW_NEG)):
        frames = {}
        for f in ("silver", "gold", "pearl"):
            p = os.path.join(TEX_DIR, "front", f"{slug}-legendary-{f}.png")
            if os.path.exists(p):
                frames[f] = render(ctx, prog, tex_for(p), FRONT, view, True, f, bs,
                                   time=2.0, swing=0.0, fx_tex=fx_tex, drift=0.0).astype(np.int16)
        names = sorted(frames)
        dists = {}
        for i in range(len(names)):
            for j in range(i + 1, len(names)):
                dists[f"{names[i]}/{names[j]}"] = float(np.abs(frames[names[i]] - frames[names[j]]).mean())
        dmin = min(dists.values()) if dists else 0.0
        print(f"[G3 烫色区分 {label}] " + "  ".join(f"{k}={v:.2f}" for k, v in dists.items())
              + f"  min={dmin:.2f}（≥{G3_MIN}）")
        if len(frames) < 2 or dmin < G3_MIN:
            ok = False

    # ---- G4 星野层：同视角下 fx 开/关必须有可测差异 ----
    with_fx = render(ctx, prog, front_tex, FRONT, VIEW_POS, True, finish, bs,
                     time=2.0, swing=0.0, fx_tex=fx_tex, drift=0.0)
    no_fx = render(ctx, prog, front_tex, FRONT, VIEW_POS, True, finish, bs,
                   time=2.0, swing=0.0, fx_tex=None, drift=0.0)
    s4 = spark_stats(with_fx, no_fx)
    print(f"[G4 星野层] fx 开 vs 关：帧差均值={s4[0]:.4f} 峰值={s4[1]:.0f} 变化像素={s4[2]}"
          f"（门：≥{ANIM_MEAN_MIN} / ≥{ANIM_PEAK_MIN} / ≥{ANIM_PIX_MIN}）")
    if fx_tex is None or not anim_pass(s4):
        ok = False

    # ---- G5 星野漂移：死正不摆动、固定 t=20，drift 开/关必须有可测差异 ----
    # t 相同 → 闪烁项/视差项两边一致，差异只可能来自漂移位移（漂移若被误差没/恒零 → 此项归零）。
    t20_on = render(ctx, prog, front_tex, FRONT, (0, 0, 1), True, finish, bs,
                    time=20.0, swing=0.0, fx_tex=fx_tex, drift=1.0)
    t20_off = render(ctx, prog, front_tex, FRONT, (0, 0, 1), True, finish, bs,
                     time=20.0, swing=0.0, fx_tex=fx_tex, drift=0.0)
    s5 = spark_stats(t20_on, t20_off)
    print(f"[G5 星野漂移] t=20 死正 drift 开 vs 关：帧差均值={s5[0]:.4f} 峰值={s5[1]:.0f} 变化像素={s5[2]}"
          f"（门：≥{ANIM_MEAN_MIN} / ≥{ANIM_PEAK_MIN} / ≥{ANIM_PIX_MIN}）")
    Image.fromarray(np.clip(np.abs(t20_on.astype(np.int16) - t20_off.astype(np.int16)) * 8, 0, 255)
                    .astype(np.uint8)).save(os.path.join(OUT_DIR, f"drift_diff_{slug}_{finish}.png"))
    Image.fromarray(t20_on).save(os.path.join(OUT_DIR, f"drift_front_{slug}_{finish}.png"))
    if not anim_pass(s5):
        ok = False
    if float(t20_on.mean()) < 1.0:   # 有限性 sanity：着色器崩/NaN 时整片会变黑
        ok = False
        print(f"[G5] drift=1 输出异常（均值 {float(t20_on.mean()):.2f}，近全黑）")

    # ---- 观感预览（人工目检） ----
    preview = render(ctx, prog, front_tex, FRONT, (0.62, 0.28, 0.73), True, finish, bs,
                     time=2.0, swing=0.0, fx_tex=fx_tex)
    Image.fromarray(preview).save(os.path.join(OUT_DIR, f"tilt_front_{slug}_{finish}.png"))
    swing_t = render(ctx, prog, front_tex, FRONT, (0, 0, 1), True, finish, bs,
                     time=7.0, swing=1.0, fx_tex=fx_tex)
    Image.fromarray(swing_t).save(os.path.join(OUT_DIR, f"swing_front_{slug}_{finish}.png"))

    if os.path.exists(back_png):
        pb = render(ctx, prog, tex_for(back_png), BACK, (-0.5, 0.3, -0.8), False, finish, bs, time=2.0)
        Image.fromarray(pb).save(os.path.join(OUT_DIR, f"tilt_back_{back}.png"))

    print(f"预览输出: {OUT_DIR}")
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
