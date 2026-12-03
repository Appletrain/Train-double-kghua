#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成监守者大范围波纹图标（64×64 实线圆环，抗锯齿）。

2026-10-20 用户口径：原来的 sound_gui.png 是 5 帧精灵图，圆圈变大过程中按帧跳变，
其中第 5 帧本身偏暗，叠加线性淡出后被看成「频闪」。改为单张实线圆环 + 运行时连续
缩放；最后 0.3s 才淡出。

产物：
  src/main/resources/assets/western_cowboy/textures/gui/warden_ripple.png
  src/main/resources/assets/western_cowboy/textures/gui/warden_ripple.png.mcmeta
"""
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, '..'))
OUT_DIR = os.path.join(ROOT, 'src', 'main', 'resources', 'assets', 'western_cowboy', 'textures', 'gui')
sys.path.insert(0, HERE)
from png_util import png_write_rgba  # noqa: E402

SIZE = 64
CENTER = 31.5          # 像素中心（0..63）
RADIUS = 27.0          # 圆环中心线半径
HALF_WIDTH = 3.0       # 线宽 6px（64px 纹理 → 32px 显示时约 3px）
SUPERSAMPLE = 4        # 4×4 超采样抗锯齿


def coverage(x, y):
    hits = 0
    for sy in range(SUPERSAMPLE):
        for sx in range(SUPERSAMPLE):
            px = x + (sx + 0.5) / SUPERSAMPLE
            py = y + (sy + 0.5) / SUPERSAMPLE
            d = ((px - CENTER) ** 2 + (py - CENTER) ** 2) ** 0.5
            if abs(d - RADIUS) <= HALF_WIDTH:
                hits += 1
    return hits / (SUPERSAMPLE * SUPERSAMPLE)


def main():
    rgba = bytearray(SIZE * SIZE * 4)
    for y in range(SIZE):
        for x in range(SIZE):
            a = int(round(coverage(x, y) * 255))
            i = (y * SIZE + x) * 4
            rgba[i] = 255
            rgba[i + 1] = 255
            rgba[i + 2] = 255
            rgba[i + 3] = a
    os.makedirs(OUT_DIR, exist_ok=True)
    png_path = os.path.join(OUT_DIR, 'warden_ripple.png')
    png_write_rgba(png_path, SIZE, SIZE, bytes(rgba))
    # blur=true：GUI 缩放（16→32px）走线性过滤，避免细线锯齿/断续；clamp 防止边缘采样。
    with open(png_path + '.mcmeta', 'w', encoding='utf-8', newline='\n') as f:
        f.write('{\n  "texture": {\n    "blur": true,\n    "clamp": true\n  }\n}\n')
    print('已写入 %s（%d B）与 .mcmeta' % (png_path, os.path.getsize(png_path)))


if __name__ == '__main__':
    main()
