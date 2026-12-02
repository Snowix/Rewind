# -*- coding: utf-8 -*-
"""拾光机 Rewind · 软件 logo 的唯一几何真源。

几何完全取自旧版关于页的 #i-rewind 符号（24 viewBox），不再做任何二次发挥：
  - 回溯光环：M20.2 12 a8.2 8.2 0 1 1 -2.9 -6.3   （圆心 12,12 / r=8.2 / 右上缺口）
  - 回退箭头：M20.2 3.5 v5.2 h-5.2
  - 中心光点：circle(12,12,r=2) 实心
  - 四向刻度：M12 5.6v2.2 M12 16.2v2.2 M5.6 12h2.2 M16.2 12h2.2，opacity .42
  - 描边 1.85 / round cap、join（来自 styles.css 的 .icon）

四端载体（SVG 源 240 / Android 自适应前景 108 / PNG 192 / Web 符号 24）
全部由 paths(scale) 等比换算，避免手抄坐标导致「预览与成品不符」。

底色取关于页 hero 的渐变：linear-gradient(135deg, #5B63E6, #8B5CF6)。
"""
import math

VIEW = 24.0
CENTER = 12.0

RING_R = 8.2
# 光环终点相对圆心 (5.3, -6.3)，起点在正右 (8.2, 0)
RING_END_X = 17.3
RING_END_Y = 5.7
GAP_FROM = -49.9     # 缺口角度下界（SVG 屏幕坐标 atan2）
GAP_TO = 0.0         # 缺口角度上界

ARROW = ((20.2, 3.5), (20.2, 8.7), (15.0, 8.7))
DOT_R = 2.0
TICKS = (
    ((12.0, 5.6), (12.0, 7.8)),
    ((12.0, 16.2), (12.0, 18.4)),
    ((5.6, 12.0), (7.8, 12.0)),
    ((16.2, 12.0), (18.4, 12.0)),
)
STROKE = 1.85
TICK_OPACITY = 0.42

# 桌面图标整体的缩放系数（24 视图为基准）：原 PNG 用全幅 SCALE=8（未缩），
# 比自适应前景大 28%，桌面圆角遮罩下箭头尖被切。统一到 0.72 —— PNG 与自适应
# 前景用同一个系数（换算到 192 画布后完全一致），箭头尖离边足够远。
# 关于页 Web #i-rewind 不受影响（保持 scale=1）。
APP_GLYPH_SCALE = 0.72

# 图标底色 = 沙漏·金砂（琥珀），与 ic_launcher_background.xml 的 #A06A18 → #F5DC96 一致。
# 曾经用过紫蓝 #5B63E6 → #8B5CF6（早期关于页渐变），已废弃，不要再改回去。
BG_FROM = (0xF5, 0xDC, 0x96)   # 左上：浅金
BG_TO = (0xA0, 0x6A, 0x18)     # 右下：深琥珀


def fmt(v):
    r = round(v, 3)
    return int(r) if r == int(r) else ("%g" % r)


def paths(scale, cx=None, cy=None):
    """按 scale 返回 {ring, arrow, ticks, dot:{cx,cy,r}, sw, tick_sw}。"""
    cx = CENTER * scale if cx is None else cx
    cy = CENTER * scale if cy is None else cy
    r = RING_R * scale
    sx, sy = cx + r, cy                       # 起点 (20.2,12)*scale
    ex = cx + (RING_END_X - CENTER) * scale
    ey = cy + (RING_END_Y - CENTER) * scale

    ring = "M%s %sA%s %s 0 1 1 %s %s" % (fmt(sx), fmt(sy), fmt(r), fmt(r), fmt(ex), fmt(ey))

    a = [(cx + (x - CENTER) * scale, cy + (y - CENTER) * scale) for x, y in ARROW]
    arrow = "M%s %sV%sH%s" % (fmt(a[0][0]), fmt(a[0][1]), fmt(a[1][1]), fmt(a[2][0]))

    tk = []
    for (x1, y1), (x2, y2) in TICKS:
        p1 = (cx + (x1 - CENTER) * scale, cy + (y1 - CENTER) * scale)
        p2 = (cx + (x2 - CENTER) * scale, cy + (y2 - CENTER) * scale)
        if abs(p1[0] - p2[0]) < 1e-6:
            tk.append("M%s %sV%s" % (fmt(p1[0]), fmt(p1[1]), fmt(p2[1])))
        else:
            tk.append("M%s %sH%s" % (fmt(p1[0]), fmt(p1[1]), fmt(p2[0])))

    return {
        "ring": ring,
        "arrow": arrow,
        "ticks": "".join(tk),
        "dot": {"cx": fmt(cx), "cy": fmt(cy), "r": fmt(DOT_R * scale)},
        "sw": fmt(STROKE * scale),
        "scale": scale,
    }


def web_symbol():
    """原样返回旧版关于页的 #i-rewind 内容（24 viewBox）。"""
    p = paths(1.0)
    return ('<path d="%s"/><path d="%s"/><circle cx="%s" cy="%s" r="%s" fill="currentColor" stroke="none"/>'
            '<path d="%s" opacity=".42"/>') % (
        p["ring"], p["arrow"], p["dot"]["cx"], p["dot"]["cy"], p["dot"]["r"], p["ticks"])


def dist_to_segment(px, py, ax, ay, bx, by):
    dx, dy = bx - ax, by - ay
    L = dx * dx + dy * dy
    if L == 0:
        return math.hypot(px - ax, py - ay)
    t = max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / L))
    return math.hypot(px - (ax + t * dx), py - (ay + t * dy))


def gradient_at(tx, ty):
    """135deg 渐变：tx,ty ∈ [0,1]（左上→右下）。"""
    t = max(0.0, min(1.0, (tx + ty) / 2.0))
    return tuple(int(round(BG_FROM[i] + (BG_TO[i] - BG_FROM[i]) * t)) for i in range(3))
