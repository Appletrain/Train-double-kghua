# -*- coding: utf-8 -*-
"""一次性调查：展示屏「特定角度遮罩」猎捕。1280×900 大尺寸扫掠角度出图目检。调查完可删。
复刻 preview_kcard_screen 的矩阵链/三 pass，仅放大窗口。
输出 build/kcard_mask_hunt/*.png
"""
import os
import sys

import numpy as np
import moderngl
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import preview_kcard_screen as S  # noqa: E402
import preview_kcard_shader as P  # noqa: E402

OUT = os.path.join(P.ROOT, "build", "kcard_mask_hunt")
os.makedirs(OUT, exist_ok=True)

VW, VH = 1280, 900
s = S.BASE_COVER * VH / S.CARD_HEIGHT  # 0.55*900/1.5 = 330px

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
fid, foil = P.FINISH_IDS[finish]
prog["uFoil"].value = foil
prog["uFinish"].value = fid
prog["uBackStyle"].value = P.BACK_IDS[back]
prog["uHasFx"].value = 1.0
prog["uDrift"].value = 1.0

proj = S.ortho_gui(VW, VH)
mv_cam = S.cam_shift()


def draw(yaw, pitch, time, swing, tag):
    pose = S.pose_matrix(yaw, pitch, s, VW, VH)
    mv = mv_cam @ pose
    d = np.linalg.inv(pose)[:3, :3] @ np.array([0.0, 0.0, 1.0], dtype=np.float32)
    d = d / np.linalg.norm(d)
    prog["ModelViewMat"].write(mv.T.tobytes())
    prog["ProjMat"].write(proj.T.tobytes())
    prog["uView"].value = tuple(float(v) for v in d)
    prog["uTime"].value = time
    prog["uSwing"].value = swing

    fbo = ctx.simple_framebuffer((VW, VH), components=4)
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
    one([P.BACK], back_tex, 1.0, 0.5, (0.0, 0.0, -1.0))
    one([S.EDGE_TOP, S.EDGE_BOTTOM, S.EDGE_LEFT, S.EDGE_RIGHT], front_tex, 2.0, 0.0, (0.0, 0.0, 1.0))

    raw = fbo.read(components=3)
    arr = np.flipud(np.frombuffer(raw, dtype=np.uint8).reshape(VH, VW, 3))
    Image.fromarray(arr).save(os.path.join(OUT, f"{tag}.png"))
    fbo.release()
    return arr


for yaw, pitch in [(0, 0), (30, 0), (60, 0), (85, 0), (95, 0), (130, 0),
                   (0, 30), (0, 60), (0, -60), (40, 40), (60, -60), (85, 30), (140, 40)]:
    draw(yaw, pitch, 3.0, 1.0, f"yaw{yaw:03d}_p{pitch:+03d}")
print("输出:", OUT)
