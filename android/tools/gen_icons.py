# -*- coding: utf-8 -*-
"""拾光机 Rewind — 软件启动图标（纯标准库 PNG 生成）。

图形 = 回溯光环 + 回退箭头 + 中心光点 + 四向刻度，
底色 = 沙漏·金砂渐变 #F5DC96 → #A06A18（与 res/drawable/ic_launcher_background.xml 一致）。
几何真源在 tools/logo_geom.py，与 adaptive-icon 前景矢量、Web #i-rewind 同构。
"""
import os
import math
import struct
import zlib

from logo_geom import (
    RING_R, GAP_FROM, GAP_TO, ARROW, DOT_R, TICKS, STROKE, TICK_OPACITY,
    CENTER, dist_to_segment, gradient_at, APP_GLYPH_SCALE,
)

SIZE = 192
SS = 3                      # 每边超采样数（抗锯齿）
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "res", "mipmap-xxxhdpi")
os.makedirs(OUT, exist_ok=True)

# 图形在画布内整体缩小（圆角遮罩下箭头不再被切），底色仍铺满整张画布。
SCALE = (SIZE / 24.0) * APP_GLYPH_SCALE
CX = CY = SIZE / 2.0        # 96：图形中心始终在画布正中
HALF = STROKE * SCALE / 2.0
RING_PX = RING_R * SCALE
DOT_PX = DOT_R * SCALE
WHITE = (255, 255, 255)
# 描边/箭头/光点颜色。底色是浅金到深琥珀，纯白在浅金区对比不足，
# 改用深琥珀棕，与桌面图标和自适应前景的观感一致。
GLYPH = (0x5A, 0x38, 0x08)

# 光环终点（SVG 里 A 命令的终点 17.3,5.7）
RING_END = (17.3, 5.7)
# 弧覆盖角度（屏幕坐标 atan2，0=右、正值向下=顺时针）；缺口 (GAP_FROM, GAP_TO) 不画
ARC_END = GAP_FROM % 360.0  # 310.1

# 箭头 / 刻度换算到像素
ARROW_PX = [(CX + (x - CENTER) * SCALE, CY + (y - CENTER) * SCALE) for x, y in ARROW]
TICKS_PX = [((CX + (x1 - CENTER) * SCALE, CY + (y1 - CENTER) * SCALE),
             (CX + (x2 - CENTER) * SCALE, CY + (y2 - CENTER) * SCALE))
            for (x1, y1), (x2, y2) in TICKS]
RING_START_PX = (CX + RING_PX, CY)
RING_END_PX = (CX + (RING_END[0] - CENTER) * SCALE, CY + (RING_END[1] - CENTER) * SCALE)


def shape_alpha(px, py, round_icon):
    """图标外轮廓覆盖度（超采样点级）：圆角方形 / 圆形。"""
    if round_icon:
        d = math.hypot(px - CX, py - CY)
        return 1.0 if d <= SIZE / 2.0 - 1.5 else 0.0
    r = 42.0
    qx = max(abs(px - CX) - (SIZE / 2.0 - r), 0.0)
    qy = max(abs(py - CY) - (SIZE / 2.0 - r), 0.0)
    d = math.hypot(qx, qy)
    if d <= r - 1:
        return 1.0
    if d >= r + 1:
        return 0.0
    return (r + 1 - d) / 2.0


def white_line(px, py):
    """白色不透明图形：光环 / 回退箭头 / 中心光点。"""
    dx, dy = px - CX, py - CY
    # 中心光点（实心）
    if dx * dx + dy * dy <= DOT_PX * DOT_PX:
        return True
    # 回退箭头（两条线段，round cap/join 由 dist_to_segment 天然得到）
    for a, b in zip(ARROW_PX, ARROW_PX[1:]):
        if dist_to_segment(px, py, a[0], a[1], b[0], b[1]) <= HALF:
            return True
    # 回溯光环
    d = math.hypot(dx, dy)
    if abs(d - RING_PX) <= HALF:
        ang = math.degrees(math.atan2(dy, dx)) % 360.0
        if ang <= ARC_END:
            return True
    # 弧两端的 round cap
    if math.hypot(px - RING_START_PX[0], py - RING_START_PX[1]) <= HALF:
        return True
    if math.hypot(px - RING_END_PX[0], py - RING_END_PX[1]) <= HALF:
        return True
    return False


def tick_alpha(px, py):
    for a, b in TICKS_PX:
        if dist_to_segment(px, py, a[0], a[1], b[0], b[1]) <= HALF:
            return TICK_OPACITY
    return 0.0


def sample(px, py, round_icon):
    """返回一个子采样点的 RGBA。"""
    sa = shape_alpha(px, py, round_icon)
    if sa <= 0:
        return (0, 0, 0, 0)
    bg = gradient_at(px / (SIZE - 1.0), py / (SIZE - 1.0))
    ta = tick_alpha(px, py)
    if ta:
        bg = tuple(int(round(bg[i] * (1 - ta) + GLYPH[i] * ta)) for i in range(3))
    if white_line(px, py):
        col = GLYPH
    else:
        col = bg
    return (col[0], col[1], col[2], int(round(255 * sa)))


def render(round_icon):
    rows = []
    for y in range(SIZE):
        row = bytearray()
        for x in range(SIZE):
            acc = [0, 0, 0, 0]
            for sy in range(SS):
                for sx in range(SS):
                    r, g, b, a = sample(x + (sx + 0.5) / SS, y + (sy + 0.5) / SS, round_icon)
                    acc[0] += r * a
                    acc[1] += g * a
                    acc[2] += b * a
                    acc[3] += a
            n = SS * SS
            if acc[3] == 0:
                row += bytes((0, 0, 0, 0))
            else:
                a = acc[3] / n
                row += bytes((int(round(acc[0] / acc[3])),
                              int(round(acc[1] / acc[3])),
                              int(round(acc[2] / acc[3])),
                              int(round(a))))
        rows.append(bytes(row))
    return b"".join(b"\x00" + r for r in rows)


def chunk(tag, data):
    return (struct.pack(">I", len(data)) + tag + data +
            struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))


def write_png(path, raw):
    ihdr = struct.pack(">IIBBBBB", SIZE, SIZE, 8, 6, 0, 0, 0)
    png = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) +
           chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b""))
    with open(path, "wb") as f:
        f.write(png)
    print("wrote", path, os.path.getsize(path), "bytes")


write_png(os.path.join(OUT, "ic_launcher.png"), render(False))
write_png(os.path.join(OUT, "ic_launcher_round.png"), render(True))
