"""Copy the web layer into the APK assets and inject the native adapter.

The design prototype in web/ stays usable on its own; the only
Android-specific change is one extra <script> tag plus a few WebView CSS tweaks.
"""
import os
import shutil

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WORKSPACE = os.path.dirname(ROOT)
SRC = os.path.join(WORKSPACE, "web")
DST = os.path.join(ROOT, "assets", "www")
os.makedirs(DST, exist_ok=True)


def read(path):
    with open(path, "r", encoding="utf-8") as f:
        return f.read()


def write(path, text):
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def patch(text, old, new, label):
    n = text.count(old)
    if n != 1:
        raise SystemExit("PATCH FAILED [%s]: expected 1 occurrence, found %d" % (label, n))
    return text.replace(old, new, 1)


for name in ("index.html", "styles.css", "data.js", "app.js"):
    shutil.copyfile(os.path.join(SRC, name), os.path.join(DST, name))

# 全局动效 + 现代 UI 增强层（独立文件，追加到 styles.css 末尾，避免污染真源）
MOTION = os.path.join(SRC, "motion-ui.css")
if os.path.isfile(MOTION):
    with open(os.path.join(DST, "styles.css"), "a", encoding="utf-8", newline="\n") as _f:
        _f.write("\n\n/* ====  motion-ui.css ==== */\n")
        _f.write(read(MOTION))

# 赞赏码（二进制资产）：关于页长按保存到相册时使用
shutil.copyfile(os.path.join(SRC, "reward_qrcode.png"),
                os.path.join(DST, "reward_qrcode.png"))

html = read(os.path.join(DST, "index.html"))
html = patch(html,
             '<script src="data.js"></script>',
             '<script src="data.js"></script>\n<script src="android-bridge.js"></script>',
             "bridge script")
html = patch(html, '<title>拾光机 · Rewind</title>', '<title>拾光机 · Rewind</title>', "title")
write(os.path.join(DST, "index.html"), html)

css = read(os.path.join(DST, "styles.css")) + """

/* ---------------- Android WebView tweaks ---------------- */
html, body { -webkit-tap-highlight-color: transparent; overscroll-behavior: none; }
body { -webkit-user-select: none; user-select: none; }
input, textarea, select, [contenteditable], .detail-text, .replay-screen, .snip-text, .data-text {
  -webkit-user-select: text; user-select: text;
}
.toast-stack { padding-bottom: env(safe-area-inset-bottom, 0px); }
.fab-group { bottom: calc(24px + env(safe-area-inset-bottom, 0px)); }
"""
write(os.path.join(DST, "styles.css"), css)

bridge = os.path.join(DST, "android-bridge.js")
if not os.path.isfile(bridge):
    raise SystemExit("MISSING android-bridge.js")

# 基础版不再包含 adb / 二维码模块，残留脚本一并清掉。
for stale in ("adb-protocol.js", "qr.js"):
    p = os.path.join(DST, stale)
    if os.path.isfile(p):
        os.remove(p)

# Smoke-test artifacts must never ship inside the APK.
# 改成清掉 assets/www 下所有下划线开头的临时页 —— 之前 _arrow.html 这种
# 早期冒烟驱动页一直被打进包里，属于典型的测试残留。
for name in sorted(os.listdir(DST)):
    if name.startswith("_") and os.path.isfile(os.path.join(DST, name)):
        os.remove(os.path.join(DST, name))

# Headless browser profiles accidentally created under www/ are build artifacts too.
for name in (".smokeprofile", ".chromeprofile"):
    tmp = os.path.join(DST, name)
    if os.path.isdir(tmp):
        shutil.rmtree(tmp)

print("prepared web assets:")
for name in sorted(os.listdir(DST)):
    print("  %-22s %7d bytes" % (name, os.path.getsize(os.path.join(DST, name))))
