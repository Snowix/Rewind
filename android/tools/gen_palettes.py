# -*- coding: utf-8 -*-
"""拾光机 Rewind · 配色方案单一真源（）。

生成 10 套新配色（每套含浅色 / 深色两版）的 CSS 变量块，插入 styles.css；
并把选项追加到 data.js 的 palette options。原有 4 套（aurora/mist/sand/ink）保留。
幂等：用标记包围生成区；data.js 检测到已含新 id 就跳过。
"""
import os
import re

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.normpath(os.path.join(HERE, "..", "..", "web"))
CSS = os.path.join(SRC, "styles.css")
DATA = os.path.join(SRC, "data.js")

BEGIN = "/* ===== BEGIN GENERATED PALETTES (gen_palettes.py) ===== */"
END = "/* ===== END GENERATED PALETTES ===== */"

# (id, 显示名, light{...}, dark{...}, light阴影rgb)
PAL = [
    ("ocean", "深海 · 蔚蓝",
     dict(bg="#f2f7fe", surface="#ffffff", s2="#eaf2fd", s3="#d9e8fa", text="#12243b", t2="#3d5573", muted="#8296ae", line="#dbe7f5", accent="#2563eb", soft="#e2ecff", on="#ffffff"),
     dict(bg="#0c1626", surface="#142036", s2="#1b2a42", s3="#243653", text="#e8f1ff", t2="#adc0d8", muted="#7e93ac", line="#27394f", accent="#6ea8ff", soft="#1b3358", on="#081426"),
     (18, 52, 96)),
    ("forest", "森林 · 翠绿",
     dict(bg="#f2f9f4", surface="#ffffff", s2="#e8f5ec", s3="#d5ecdc", text="#123021", t2="#3c6347", muted="#82a48a", line="#dceee1", accent="#1f9d55", soft="#dcf5e5", on="#ffffff"),
     dict(bg="#0c1a12", surface="#14291c", s2="#1b3826", s3="#244932", text="#e6f8ea", t2="#a8cfb2", muted="#7ea788", line="#284a33", accent="#5ddb8b", soft="#1c4730", on="#081a0e"),
     (20, 80, 42)),
    ("rose", "蔷薇 · 绯红",
     dict(bg="#fdf3f6", surface="#ffffff", s2="#fbe9ef", s3="#f7d5e1", text="#3a1526", t2="#70445a", muted="#ad8194", line="#f3dce5", accent="#db3a72", soft="#fce1ec", on="#ffffff"),
     dict(bg="#1e0f18", surface="#2b1823", s2="#38212f", s3="#472b3b", text="#fff0f6", t2="#dca9bf", muted="#a87a90", line="#4a2d3d", accent="#ff7ba8", soft="#54283d", on="#220c17"),
     (90, 30, 55)),
    ("lavender", "薰衣草 · 紫罗兰",
     dict(bg="#f7f4fd", surface="#ffffff", s2="#efe8fb", s3="#e2d5f6", text="#251a3d", t2="#564573", muted="#9084ac", line="#e7dcf5", accent="#7c3aed", soft="#ece2fd", on="#ffffff"),
     dict(bg="#150f25", surface="#1f1733", s2="#292041", s3="#352a52", text="#f2ecff", t2="#bdb0d8", muted="#8d82a8", line="#392e56", accent="#a78bfa", soft="#3a2a63", on="#120c22"),
     (60, 40, 110)),
    ("sunset", "落日 · 橙红",
     dict(bg="#fdf6f1", surface="#ffffff", s2="#fbeee3", s3="#f7ddc9", text="#3a2415", t2="#70533c", muted="#ad8f78", line="#f3e3d5", accent="#ea6a2e", soft="#fde6d7", on="#ffffff"),
     dict(bg="#1e140d", surface="#2b1e14", s2="#38291c", s3="#473625", text="#fff2e6", t2="#d9b79a", muted="#a88b72", line="#4a3728", accent="#ff9a5c", soft="#5a3520", on="#221008"),
     (100, 55, 25)),
    ("sky", "天青 · 湖蓝",
     dict(bg="#f1fafb", surface="#ffffff", s2="#e3f4f6", s3="#cfe9ed", text="#103039", t2="#3b616b", muted="#7f9ea6", line="#d8ecf0", accent="#0891a5", soft="#d9f2f6", on="#ffffff"),
     dict(bg="#0b1a1e", surface="#13282e", s2="#1a363e", s3="#23454f", text="#e4f6fa", t2="#a5cbd4", muted="#7aa0aa", line="#27464f", accent="#4fd1e0", soft="#1a4550", on="#081a1e"),
     (15, 80, 90)),
    ("plum", "梅子 · 品红",
     dict(bg="#fbf2fa", surface="#ffffff", s2="#f6e3f3", s3="#efcee9", text="#351534", t2="#6b3b68", muted="#a87fa5", line="#f1dcee", accent="#c026a3", soft="#f9dff4", on="#ffffff"),
     dict(bg="#1d0f1d", surface="#29172a", s2="#362037", s3="#452a46", text="#fbecfa", t2="#d8a9d4", muted="#a87ca4", line="#482d49", accent="#f07bd4", soft="#552b53", on="#210c21"),
     (90, 35, 85)),
    ("olive", "橄榄 · 苔绿",
     dict(bg="#f7f9f0", surface="#ffffff", s2="#eff4e2", s3="#e2ebcb", text="#293213", t2="#57653a", muted="#8d9b72", line="#e6edda", accent="#6b8e23", soft="#ecf3d9", on="#ffffff"),
     dict(bg="#151a0d", surface="#1f2716", s2="#29341e", s3="#354227", text="#f2f7e4", t2="#c0cba7", muted="#8f9c7a", line="#3a4730", accent="#a8cc55", soft="#38461f", on="#121608"),
     (70, 80, 30)),
    ("slate", "石板 · 深灰蓝",
     dict(bg="#f4f6f9", surface="#ffffff", s2="#e9edf3", s3="#dbe1eb", text="#1c2636", t2="#4a5668", muted="#8792a3", line="#dfe5ee", accent="#475569", soft="#e7ebf1", on="#ffffff"),
     dict(bg="#11151c", surface="#1a202a", s2="#232b37", s3="#2e3846", text="#eef2f7", t2="#b6c0cd", muted="#8894a5", line="#2f3947", accent="#94a3b8", soft="#303a49", on="#11151c"),
     (40, 50, 70)),
    ("cocoa", "可可 · 棕褐",
     dict(bg="#faf6f2", surface="#fffdfb", s2="#f4ebe2", s3="#e9d9c8", text="#33261a", t2="#67513e", muted="#a28c78", line="#eee0d2", accent="#9a5b32", soft="#f5e5d7", on="#ffffff"),
     dict(bg="#1a1410", surface="#251d17", s2="#30261e", s3="#3d3127", text="#f8efe6", t2="#d2bba4", muted="#a28b76", line="#403328", accent="#d39162", soft="#513722", on="#1c130d"),
     (80, 55, 35)),
]


def hex_rgb(h):
    h = h.lstrip("#")
    return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4))


def block(pid, d, theme, shadow_rgb=None):
    ar, ag, ab = hex_rgb(d["accent"])
    if theme == "light":
        sr, sg, sb = shadow_rgb
        sh = ("  --shadow-sm:0 1px 3px rgba(%d,%d,%d,.05),0 6px 16px rgba(%d,%d,%d,.06);\n"
              "  --shadow:0 10px 30px rgba(%d,%d,%d,.11); --shadow-lg:0 24px 64px rgba(%d,%d,%d,.19);\n") % (
                  sr, sg, sb, sr, sg, sb, sr, sg, sb, sr, sg, sb)
        alpha = ".05"
    else:
        sh = ("  --shadow-sm:0 2px 8px rgba(0,0,0,.28); --shadow:0 12px 32px rgba(0,0,0,.38);\n"
              "  --shadow-lg:0 28px 70px rgba(0,0,0,.58);\n")
        alpha = ".07"
    return ('[data-palette="%s"][data-theme="%s"] {\n'
            '  --bg:%s; --surface:%s; --surface-2:%s; --surface-3:%s;\n'
            '  --text:%s; --text-2:%s; --muted:%s; --line:%s;\n'
            '  --accent:%s; --accent-soft:%s; --on-accent:%s;\n'
            '  --text-surface:rgba(%d,%d,%d,%s);\n%s}') % (
        pid, theme, d["bg"], d["surface"], d["s2"], d["s3"],
        d["text"], d["t2"], d["muted"], d["line"],
        d["accent"], d["soft"], d["on"], ar, ag, ab, alpha, sh)


def main():
    # ---- styles.css ----
    css = open(CSS, encoding="utf-8").read()
    chunks = [BEGIN, "/* 10 套新配色（各含浅 / 深两版），与上方原 4 套并存。由 tools/gen_palettes.py 生成。 */"]
    for pid, name, light, dark, srgb in PAL:
        chunks.append("/* %s */" % name)
        chunks.append(block(pid, light, "light", srgb))
        chunks.append(block(pid, dark, "dark"))
    chunks.append(END)
    generated = "\n".join(chunks)

    if BEGIN in css:
        css = re.sub(re.escape(BEGIN) + r".*?" + re.escape(END), generated, css, flags=re.S)
    else:
        anchor = "/* 用户自选强调色仍然优先于配色方案的基底色 */"
        if anchor not in css:
            raise SystemExit("CSS anchor not found")
        css = css.replace(anchor, generated + "\n\n" + anchor, 1)
    css = css.replace("/* ---------- 四套配色风格，每套均有独立浅色 / 深色适配 ---------- */",
                      "/* ---------- 十四套配色风格（原 4 + 新 10），每套均有独立浅色 / 深色适配 ---------- */")
    open(CSS, "w", encoding="utf-8").write(css)
    print("styles.css: inserted %d palette blocks" % (len(PAL) * 2))

    # ---- data.js ----
    data = open(DATA, encoding="utf-8").read()
    if "'ocean'" not in data:
        extra = "".join(",['%s','%s']" % (p[0], p[1]) for p in PAL)
        old = "['ink','墨色 · 石墨']] "
        # 精确替换 palette options 结尾（ink 是最后一项）
        target = "['ink','墨色 · 石墨']]"
        if target not in data:
            raise SystemExit("data.js palette options anchor not found")
        data = data.replace(target, "['ink','墨色 · 石墨']" + extra + "]", 1)
        open(DATA, "w", encoding="utf-8").write(data)
        print("data.js: appended %d palette options" % len(PAL))
    else:
        print("data.js: options already present, skip")


if __name__ == "__main__":
    main()
