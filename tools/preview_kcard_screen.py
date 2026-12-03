#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""K卡展示界面离线复现：KcardDisplayScreen 的矩阵链 / 三 pass 顺序 / 深度策略逐一复刻。

目的：在没有实机的情况下复现屏内观感（含「特定角度遮罩」类问题），扫角度出图目检。

复刻要点（与 Java 端逐值一致）：
  - 投影 = JOML ortho(0, W, H, 0, 1000, 21000)（GUI 正交，y 向下）；
  - 模型视图 = T(0,0,-11000) · [ T(w/2,h/2,100) · Ry(yaw) · Rx(pitch) · S(s) · diag(1,-1,1) · T(-0.5,-0.5,-0.5) ]；
  - uView = inv(姿态)·(0,0,1) 归一化（对应 viewFromLocalToScreen）；
  - 三 pass 顺序 FRONT(uPass=0, cut .5) → BACK(1, .5) → EDGES(2, 0)，同一 FBO、深度测试开 + 写深度、无剔除无混合。

用法: python tools/preview_kcard_screen.py [slug] [finish] [back]
输出: build/kcard_screen/
"""
import math
import os
import sys

import numpy as np
import moderngl
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import preview_kcard_shader as P  # noqa: E402  复用 load_stage / make_vertex_buffer / 常量

OUT_DIR = os.path.join(P.ROOT, "build", "kcard_screen")

VW, VH = 720, 540          # 虚拟窗口（凑近实机 16:9 小窗）
BASE_COVER = 0.55          # 与 KcardDisplayScreen.BASE_COVER 一致
CARD_HEIGHT = 1.5          # 与 Java 一致
ZOOM = 1.0

# 侧边四 strip（照 KcardHoloRenderer.EDGE_*；x y z u v nx ny nz）
EDGE_TOP = [(0, 1.25, 0.51, 0, 0, 0, 1, 0), (1, 1.25, 0.51, 1, 0, 0, 1, 0),
            (1, 1.25, 0.49, 1, 1, 0, 1, 0), (0, 1.25, 0.49, 0, 1, 0, 1, 0)]
EDGE_BOTTOM = [(1, -0.25, 0.51, 0, 0, 0, -1, 0), (0, -0.25, 0.51, 1, 0, 0, -1, 0),
               (0, -0.25, 0.49, 1, 1, 0, -1, 0), (1, -0.25, 0.49, 0, 1, 0, -1, 0)]
EDGE_LEFT = [(0, -0.25, 0.51, 0, 0, 1, 0, 0), (0, 1.25, 0.51, 1, 0, 1, 0, 0),
             (0, 1.25, 0.49, 1, 1, 1, 0, 0), (0, -0.25, 0.49, 0, 1, 1, 0, 0)]
EDGE_RIGHT = [(1, 1.25, 0.51, 0, 0, -1, 0, 0), (1, -0.25, 0.51, 1, 0, -1, 0, 0),
              (1, -0.25, 0.49, 1, 1, -1, 0, 0), (1, 1.25, 0.49, 0, 1, -1, 0, 0)]


def _mat(rows):
    return np.array(rows, dtype=np.float32)


def pose_matrix(yaw_deg, pitch_deg, s, w, h):
    cy, sy = math.cos(math.radians(yaw_deg)), math.sin(math.radians(yaw_deg))
    cp, sp = math.cos(math.radians(pitch_deg)), math.sin(math.radians(pitch_deg))
    T1 = _mat([[1, 0, 0, w / 2], [0, 1, 0, h / 2], [0, 0, 1, 100.0], [0, 0, 0, 1]])
    Ry = _mat([[cy, 0, sy, 0], [0, 1, 0, 0], [-sy, 0, cy, 0], [0, 0, 0, 1]])
    Rx = _mat([[1, 0, 0, 0], [0, cp, -sp, 0], [0, sp, cp, 0], [0, 0, 0, 1]])
    S = np.diag([s, s, s, 1.0]).astype(np.float32)
    YF = np.diag([1.0, -1.0, 1.0, 1.0]).astype(np.float32)
    T2 = _mat([[1, 0, 0, -0.5], [0, 1, 0, -0.5], [0, 0, 1, -0.5], [0, 0, 0, 1]])
    return T1 @ Ry @ Rx @ S @ YF @ T2


def ortho_gui(w, h):
    near, far = 1000.0, 21000.0
    return _mat([
        [2.0 / w, 0, 0, -1.0],
        [0, -2.0 / h, 0, 1.0],
        [0, 0, -2.0 / (far - near), -(far + near) / (far - near)],
        [0, 0, 0, 1],
    ])


def cam_shift(z=11000.0):
    return _mat([[1, 0, 0, 0], [0, 1, 0, 0], [0, 0, 1, -z], [0, 0, 0, 1]])


def main():
    slug = sys.argv[1] if len(sys.argv) > 1 else "yiduck"
    finish = sys.argv[2] if len(sys.argv) > 2 else "gold"
    back = sys.argv[3] if len(sys.argv) > 3 else "rainbow"
    os.makedirs(OUT_DIR, exist_ok=True)

    front_png = os.path.join(P.TEX_DIR, "front", f"{slug}-legendary-{finish}.png")
    back_png = os.path.join(P.TEX_DIR, "back", f"{back}.png")
    fx_png = os.path.join(P.TEX_DIR, "fx", f"{slug}.png")
    if not os.path.exists(fx_png):
        fx_png = os.path.join(P.TEX_DIR, "fx", "legendary.png")

    # 底图/背面/星野 alpha 体检
    for tag, path in (("front", front_png), ("back", back_png), ("fx", fx_png)):
        a = np.asarray(Image.open(path).convert("RGBA"), dtype=np.uint8)[..., 3]
        n_lt = int((a < 128).sum())
        print(f"[alpha] {tag}: min={a.min()} max={a.max()} <128 像素={n_lt} ({n_lt / a.size * 100:.2f}%)")

    ctx = moderngl.create_standalone_context()
    prog = ctx.program(vertex_shader=P.load_stage(".vsh"), fragment_shader=P.load_stage(".fsh"))

    def tex_for(path):
        img = Image.open(path).convert("RGBA")
        if img.size != (P.W, P.H):
            img = img.resize((P.W, P.H))
        t = ctx.texture((P.W, P.H), 4, img.tobytes())
        t.filter = (moderngl.LINEAR, moderngl.LINEAR)
        return t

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

    proj = ortho_gui(VW, VH)
    mv_cam = cam_shift()
    s = BASE_COVER * VH / CARD_HEIGHT * ZOOM

    def draw(passes, yaw, pitch, time, swing, tag):
        pose = pose_matrix(yaw, pitch, s, VW, VH)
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

        if "F" in passes:
            one([P.FRONT], front_tex, 0.0, 0.5, (0.0, 0.0, 1.0))
        if "B" in passes:
            one([P.BACK], back_tex, 1.0, 0.5, (0.0, 0.0, -1.0))
        if "E" in passes:
            one([EDGE_TOP, EDGE_BOTTOM, EDGE_LEFT, EDGE_RIGHT], front_tex, 2.0, 0.0, (0.0, 0.0, 1.0))

        raw = fbo.read(components=3)
        arr = np.flipud(np.frombuffer(raw, dtype=np.uint8).reshape(VH, VW, 3))
        Image.fromarray(arr).save(os.path.join(OUT_DIR, f"{tag}.png"))
        return arr

    print(f"[复现] {slug}/{finish}/{back}  s={s:.1f}px  uView 抽样 yaw45 = "
          f"{tuple(round(float(v), 3) for v in (np.linalg.inv(pose_matrix(45, 0, s, VW, VH))[:3, :3] @ np.array([0, 0, 1.])))}")

    for yaw in (0, 20, 40, 60, 80, 100, 120, 150, 180):
        draw("FBE", yaw, 0, 3.0, 1.0, f"yaw{yaw:03d}_p0")
    for pitch in (30, 60):
        for yaw in (0, 30, 60):
            draw("FBE", yaw, pitch, 3.0, 1.0, f"yaw{yaw:03d}_p{pitch:02d}")
    # 单独面层做隔离（找遮罩来源）
    draw("F", 40, 0, 3.0, 1.0, "iso_front_only_y040")
    draw("FE", 40, 0, 3.0, 1.0, "iso_front_edge_y040")
    draw("BE", 40, 0, 3.0, 1.0, "iso_back_edge_y040")
    print(f"输出: {OUT_DIR}")


if __name__ == "__main__":
    main()
