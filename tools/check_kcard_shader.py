#!/usr/bin/env python3
"""K卡闪卡着色器离线编译检查（发版前跑一次，避免「GLSL 编译失败 → 游戏资源重载崩」）。

模拟原版 GlslPreprocessor 的 #moj_import 行为（字节码实证：被导入文件的 #version 被剥离并替换为 #line），
从 loom 缓存的原版 jar 里取 include 文件，然后用本地 GL 上下文编译 + 链接 kcard_holo.{vsh,fsh}。

用法: python tools/check_kcard_shader.py
退出码 0 = 编译链接全过。
"""
import glob
import os
import re
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
SHADER_DIR = os.path.join(HERE, "..", "src", "main", "resources", "assets",
                          "western_cowboy", "shaders", "core")


def find_vanilla_client_jar():
    pat = os.path.expanduser(
        "~/.gradle/caches/fabric-loom/1.21.1/minecraft-client.jar")
    if os.path.exists(pat):
        return pat
    hits = glob.glob(os.path.expanduser(
        "~/.gradle/caches/fabric-loom/**/minecraft-client.jar"), recursive=True)
    if not hits:
        sys.exit("找不到原版 minecraft-client.jar（loom 缓存）")
    return hits[0]


JAR = find_vanilla_client_jar()
_include_cache = {}


def load_include(name):
    if name not in _include_cache:
        with zipfile.ZipFile(JAR) as z:
            raw = z.read(f"assets/minecraft/shaders/include/{name}").decode("utf-8")
        # 原版：导入文件的 #version 行被剥离（GlslPreprocessor.setVersion）
        lines = [l for l in raw.splitlines() if not l.strip().startswith("#version")]
        _include_cache[name] = "\n".join(lines)
    return _include_cache[name]


def preprocess(src):
    def repl(m):
        return load_include(m.group(1))
    return re.sub(r"#moj_import\s*<([^>]+)>", repl, src)


def main():
    import moderngl
    ctx = moderngl.create_standalone_context()
    print("GL:", ctx.info["GL_VERSION"], "|", ctx.info["GL_RENDERER"])
    srcs = {}
    for ext in (".vsh", ".fsh"):
        with open(os.path.join(SHADER_DIR, "kcard_holo" + ext), encoding="utf-8") as f:
            srcs[ext] = preprocess(f.read())
    try:
        ctx.program(vertex_shader=srcs[".vsh"], fragment_shader=srcs[".fsh"])
        print("[OK] vsh+fsh 编译并链接通过")
        sys.exit(0)
    except Exception as e:
        # GL 的错误日志自带阶段与行号
        print(f"[FAIL] 编译/链接失败:\n{e}")
        sys.exit(1)


if __name__ == "__main__":
    main()
