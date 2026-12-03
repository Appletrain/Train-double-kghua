# -*- coding: utf-8 -*-
"""一次性调查：展示屏「边缘宽带/遮罩」来源。对比 死正(swing=0) 屏渲染 ↔ 底图同位置数值截面。
输出 build/kcard_probe/band_*.png 与命令行数字；调查完可删。"""
import os
import sys

import numpy as np
import moderngl
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import preview_kcard_screen as S  # noqa: E402 复用矩阵链/常量/EDGE 数组
import preview_kcard_shader as P  # noqa: E402

OUT = os.path.join(P.ROOT, "build", "kcard_probe")
os.makedirs(OUT, exist_ok=True)

slug, finish, back = "yiduck", "gold", "rainbow"

ctx = moderngl.create_standalone_context()
prog = ctx.program(vertex_shader=P.load_stage(".vsh"), fragment_shader=P.load_stage(".fsh"))


def tex_for(path):
    img = Image.open(path).convert("RGBA")
    if img.size != (P.W, P.H):
        img = img.resize((P.W, P.H))
    t = ctx.texture((P.W, P.H), 4, img.tobytes())
    t.filter = (moderngl.LINEAR, moderngl.LINEAR)
    return t


front_png = os.path.join(P.TEX_DIR, "front", f"{slug}-legendary-{finish}.png")
back_png = os.path.join(P.TEX_DIR, "back", f"{back}.png")
fx_png = os.path.join(P.TEX_DIR, "fx", "legendary.png")
front_tex, back_tex, fx_tex = tex_for(front_png), tex_for(back_png), tex_for(fx_png)
white = ctx.texture((16, 16), 4, b"\xff" * (16 * 16 * 4))
white.use(1)
white.use(2)
for i, n in enumerate(("Sampler0", "Sampler1", "Sampler2", "Sampler3")):
    if n in prog:
        prog[n].value = i
prog["ColorModulator"].value = (1.0, 1.0, 1.0, 1.0)
prog["FogStart"].value = 1e9
prog["FogEnd"].value = 1e9 + 1
prog["FogColor"].value = (0.0, 0.0, 0.0, 0.0)
fid, foil = P.FINISH_IDS.get(finish, P.FINISH_IDS["gold"])
prog["uFoil"].value = foil
prog["uFinish"].value = fid
prog["uBackStyle"].value = P.BACK_IDS.get(back, 0.0)
prog["uHasFx"].value = 1.0
prog["uDrift"].value = 1.0

proj = S.ortho_gui(S.VW, S.VH)
mv_cam = S.cam_shift()
s = S.BASE_COVER * S.VH / S.CARD_HEIGHT * S.ZOOM


def draw(yaw, pitch, time, swing, tag):
    pose = S.pose_matrix(yaw, pitch, s, S.VW, S.VH)
    mv = mv_cam @ pose
    d = np.linalg.inv(pose)[:3, :3] @ np.array([0.0, 0.0, 1.0], dtype=np.float32)
    d = d / np.linalg.norm(d)
    prog["ModelViewMat"].write(mv.T.tobytes())
    prog["ProjMat"].write(proj.T.tobytes())
    prog["uView"].value = tuple(float(v) for v in d)
    prog["uTime"].value = time
    prog["uSwing"].value = swing

    fbo = ctx.simple_framebuffer((S.VW, S.VH), components=4)
    fbo.use()
    ctx.clear(0.07, 0.075, 0.10, 1.0, depth=1.0)
    ctx.enable(moderngl.DEPTH_TEST)
    ctx.depth_mask = True
    ctx.disable(moderngl.BLEND)
    ctx.disable(moderngl.CULL_FACE)

    def one(quads, tex, pass_id, alpha_cut, ldir):
        vbuf = np.concatenate([P.make_vertex_buffer(q) for q in quads])
        vbo = ctx.buffer(vbuf.tobytes())
        vao = ctx.vertex_array(prog, [(vbo, "3f 4f 2f 2i 2i 3f",
                                       "Position", "Color", "UV0", "UV1", "UV2", "Normal")])
        prog["uPass"].value = pass_id
        prog["uAlphaCut"].value = alpha_cut
        prog["Light0_Direction"].value = ldir
        prog["Light1_Direction"].value = ldir
        tex.use(0)
        fx_tex.use(3)
        vao.render(moderngl.TRIANGLES, vertices=len(vbuf))

    one([P.FRONT], front_tex, 0.0, 0.5, (0.0, 0.0, 1.0))
    raw = fbo.read(components=3)
    arr = np.flipud(np.frombuffer(raw, dtype=np.uint8).reshape(S.VH, S.VW, 3))
    Image.fromarray(arr).save(os.path.join(OUT, f"band_{tag}.png"))
    return arr


arr_dead = draw(0, 0, 0.0, 0.0, "dead0_swing0")          # G1：应 == 底图（重投影）
arr_live = draw(0, 0, 3.0, 1.0, "yaw0_swing1_t3")         # 死正+缓摆（展示屏实际默认）
arr_viewonly = draw(0, 0, 0.0, 1.0, "yaw0_swing1_t0")     # 仅视角（swing1, t0）
arr_timeonly = draw(0, 0, 3.0, 0.0, "yaw0_swing0_t3")     # 仅时间（swing0, t3）
prog["uHasFx"].value = 0.0                               # 分解：同 live 但关 fx 层
arr_nofx = draw(0, 0, 3.0, 1.0, "yaw0_swing1_t3_nofx")
prog["uHasFx"].value = 1.0


base = np.asarray(Image.open(front_png).convert("RGB"), dtype=np.uint8)
# 卡片屏幕矩形（front 面 1×1.5 world）
cx, cy = S.VW / 2.0, S.VH / 2.0
x0, x1 = int(round(cx - s * 0.5)), int(round(cx + s * 0.5))
y0, y1 = int(round(cy + s * 1.25)), int(round(cy + s * -0.25))  # screen y: 模型 +y 向上
print(f"卡矩形 screen x[{x0},{x1}] y[{y1},{y0}]  宽{x1-x0} 高{y0-y1}")

row = int(cy)
left_screen = arr_dead[row, x0:x0 + 44].astype(int)
# 底图同行（把屏幕像素映射回贴图 x：屏幕44px ↔ 44/(x1-x0)*512 texel）
k = 512.0 / (x1 - x0)
xs = np.clip((np.arange(44) * k).astype(int), 0, 511)
left_base = base[int(round(384)), xs].astype(int)
print("左缘截面（外→内 44px）")
print("  dead(swing0) R:", " ".join(f"{v:3d}" for v in left_screen[:, 0]))
print("  base        R:", " ".join(f"{v:3d}" for v in left_base[:, 0]))
print("  live(swing1) R:", " ".join(f"{v:3d}" for v in arr_live[row, x0:x0 + 44, 0]))
d_live = arr_live[row, x0:x0 + 44].astype(int) - left_screen
d_view = arr_viewonly[row, x0:x0 + 44].astype(int) - left_screen
d_time = arr_timeonly[row, x0:x0 + 44].astype(int) - left_screen
print("  live-dead  ΔR:", " ".join(f"{v:+3d}" for v in d_live[:, 0]))
print("  view-dead  ΔR:", " ".join(f"{v:+3d}" for v in d_view[:, 0]), "(仅视角 swing1·t0)")
print("  time-dead  ΔR:", " ".join(f"{v:+3d}" for v in d_time[:, 0]), "(仅时间 t3·swing0)")
if arr_nofx is not None:
    d_nofx = arr_nofx[row, x0:x0 + 44].astype(int) - left_screen
    d_fx = arr_live[row, x0:x0 + 44].astype(int) - arr_nofx[row, x0:x0 + 44].astype(int)
    print("  nofx-dead  ΔR:", " ".join(f"{v:+3d}" for v in d_nofx[:, 0]), "(live 但关 fx)")
    print("  live-nofx  ΔR:", " ".join(f"{v:+3d}" for v in d_fx[:, 0]), "(fx 层贡献)")

colx = int(cx)
top_screen = arr_dead[y1 - 44:y1, colx].astype(int)
ys = np.clip((np.arange(44) * (768.0 / (y0 - y1))).astype(int), 0, 767)
top_base = base[ys, 256].astype(int)
print("上缘截面（外→内 44px）")
print("  dead(swing0) R:", " ".join(f"{v:3d}" for v in top_screen[:, 0]))
print("  base        R:", " ".join(f"{v:3d}" for v in top_base[:, 0]))
print("  live(swing1) R:", " ".join(f"{v:3d}" for v in arr_live[y1 - 44:y1, colx, 0]))
print("  live-dead  ΔR:", " ".join(f"{v:+3d}" for v in (arr_live[y1 - 44:y1, colx].astype(int) - top_screen)[:, 0]))

# 中央差分图（live-dead 放大 8 倍）
diff = np.clip(np.abs(arr_live.astype(int) - arr_dead.astype(int)) * 8, 0, 255).astype(np.uint8)
Image.fromarray(diff).save(os.path.join(OUT, "band_live_minus_dead_x8.png"))
print("输出:", OUT)
