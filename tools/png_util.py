#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""PNG 读写（开发工具共用，不进 jar）：只支持 8 位非隔行 PNG（bake 的两个脚本够用）。

bake_website_model.py 用它生成物品图标，preview_website_scene.py 用它读贴图/写预览图。
"""
import struct
import zlib


def png_decode(data):
    assert data[:8] == b'\x89PNG\r\n\x1a\n'
    pos, idat, plte = 8, b'', None
    w = h = ct = bitd = None
    while pos < len(data):
        ln = int.from_bytes(data[pos:pos + 4], 'big')
        typ = data[pos + 4:pos + 8]
        chunk = data[pos + 8:pos + 8 + ln]
        pos += 12 + ln
        if typ == b'IHDR':
            w, h, bitd, ct, _c, _f, inter = struct.unpack('>IIBBBBB', chunk)
            assert inter == 0 and bitd == 8, '只支持 8 位非隔行 PNG'
        elif typ == b'IDAT':
            idat += chunk
        elif typ == b'PLTE':
            plte = chunk
        elif typ == b'IEND':
            break
    ch = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}[ct]
    raw = zlib.decompress(idat)
    stride = w * ch
    out = bytearray(h * stride)
    prev = bytearray(stride)
    p = 0
    for y in range(h):
        ft = raw[p]
        p += 1
        line = bytearray(raw[p:p + stride])
        p += stride
        if ft == 1:
            for i in range(ch, stride):
                line[i] = (line[i] + line[i - ch]) & 0xFF
        elif ft == 2:
            for i in range(stride):
                line[i] = (line[i] + prev[i]) & 0xFF
        elif ft == 3:
            for i in range(stride):
                a = line[i - ch] if i >= ch else 0
                line[i] = (line[i] + ((a + prev[i]) >> 1)) & 0xFF
        elif ft == 4:
            for i in range(stride):
                a = line[i - ch] if i >= ch else 0
                b = prev[i]
                c = prev[i - ch] if i >= ch else 0
                pa, pb, pc = abs(b - c), abs(a - c), abs(a + b - 2 * c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                line[i] = (line[i] + pr) & 0xFF
        out[y * stride:(y + 1) * stride] = line
        prev = line
    if ct == 6:
        px = [(out[i], out[i + 1], out[i + 2], out[i + 3]) for i in range(0, len(out), 4)]
    elif ct == 2:
        px = [(out[i], out[i + 1], out[i + 2], 255) for i in range(0, len(out), 3)]
    elif ct == 0:
        px = [(out[i], out[i], out[i], 255) for i in range(0, len(out), 1)]
    elif ct == 3:
        px = [(plte[out[i] * 3], plte[out[i] * 3 + 1], plte[out[i] * 3 + 2], 255) for i in range(len(out))]
    else:
        raise ValueError('不支持的颜色类型 %d' % ct)
    return w, h, px


def png_write(path, w, h, rgb):
    """写 8 位 RGB PNG；rgb = 长度 w*h*3 的 bytes。"""
    raw = bytearray()
    for y in range(h):
        raw.append(0)
        raw += rgb[y * w * 3:(y + 1) * w * 3]

    def chunk(typ, data):
        return (struct.pack('>I', len(data)) + typ + data
                + struct.pack('>I', zlib.crc32(typ + data) & 0xFFFFFFFF))

    with open(path, 'wb') as f:
        f.write(b'\x89PNG\r\n\x1a\n')
        f.write(chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, 2, 0, 0, 0)))
        f.write(chunk(b'IDAT', zlib.compress(bytes(raw), 6)))
        f.write(chunk(b'IEND', b''))


def png_write_rgba(path, w, h, rgba):
    """写 8 位 RGBA PNG（带透明通道）；rgba = 长度 w*h*4 的 bytes。"""
    raw = bytearray()
    for y in range(h):
        raw.append(0)
        raw += rgba[y * w * 4:(y + 1) * w * 4]

    def chunk(typ, data):
        return (struct.pack('>I', len(data)) + typ + data
                + struct.pack('>I', zlib.crc32(typ + data) & 0xFFFFFFFF))

    with open(path, 'wb') as f:
        f.write(b'\x89PNG\r\n\x1a\n')
        f.write(chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, 6, 0, 0, 0)))
        f.write(chunk(b'IDAT', zlib.compress(bytes(raw), 6)))
        f.write(chunk(b'IEND', b''))


def sample(tex, u, v):
    """tex = png_decode 的返回值；按 GL 约定 v=0 在图像顶部。"""
    w, h, px = tex
    x = int(u * w) % w
    y = int(v * h) % h
    return px[y * w + x]
