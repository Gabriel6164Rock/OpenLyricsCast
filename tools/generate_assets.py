#!/usr/bin/env python3
"""
Pure-Python anti-aliased PNG asset generator for OpenLyrics Cast (TV + Mobile icons & Leanback banner).
Uses cubic Bezier subdivision and rounded SDF typography with zero external dependencies.
"""

import math
import os
import struct
import zlib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def cubic_bezier(p0, p1, p2, p3, steps=18):
    pts = []
    for i in range(steps):
        t = i / float(steps)
        mt = 1.0 - t
        x = mt**3 * p0[0] + 3 * mt**2 * t * p1[0] + 3 * mt * t**2 * p2[0] + t**3 * p3[0]
        y = mt**3 * p0[1] + 3 * mt**2 * t * p1[1] + 3 * mt * t**2 * p2[1] + t**3 * p3[1]
        pts.append((x, y))
    return pts


def poly_bounds(poly):
    xs = [p[0] for p in poly]
    ys = [p[1] for p in poly]
    return (min(xs), min(ys), max(xs), max(ys), poly)


def build_closed_beziers(segments, steps=16):
    pts = []
    for p0, p1, p2, p3 in segments:
        pts.extend(cubic_bezier(p0, p1, p2, p3, steps))
    return poly_bounds(pts)


# Variação 05 — Emblema Radiante polygons in exact SVG 220x160 coordinate space
V5_FAR_WING = build_closed_beziers([
    ((116, 83), (122, 57), (144, 37), (179, 33)),
    ((179, 33), (170, 42), (162, 49), (155, 53)),
    ((155, 53), (163, 50), (170, 49), (175, 50)),
    ((175, 50), (163, 60), (148, 70), (130, 85)),
    ((130, 85), (124, 84), (119, 84), (116, 83)),
], 14)

V5_FAR_COVERT = build_closed_beziers([
    ((123, 81), (132, 63), (148, 49), (168, 43)),
    ((168, 43), (156, 54), (143, 65), (129, 82)),
    ((129, 82), (126, 82), (124, 81), (123, 81)),
], 10)

V5_TAIL_TOP = build_closed_beziers([
    ((84, 103), (66, 105), (50, 112), (39, 121)),
    ((39, 121), (54, 122), (70, 116), (87, 109)),
    ((87, 109), (86, 106), (85, 104), (84, 103)),
], 12)

V5_TAIL_MID = build_closed_beziers([
    ((86, 106), (69, 113), (56, 122), (49, 131)),
    ((49, 131), (63, 130), (76, 122), (91, 112)),
    ((91, 112), (89, 109), (87, 107), (86, 106)),
], 12)

V5_TAIL_BOT = build_closed_beziers([
    ((90, 109), (78, 119), (68, 128), (64, 136)),
    ((64, 136), (76, 132), (86, 123), (96, 113)),
    ((96, 113), (93, 111), (91, 110), (90, 109)),
], 12)

V5_BODY = build_closed_beziers([
    ((83, 105), (92, 92), (107, 84), (124, 80)),
    ((124, 80), (129, 72), (133, 63), (142, 62)),
    ((142, 62), (149, 61), (154, 66), (154, 72)),
    ((154, 72), (154, 78), (148, 82), (144, 87)),
    ((144, 87), (137, 102), (121, 113), (99, 113)),
    ((99, 113), (90, 113), (85, 110), (83, 105)),
], 14)

V5_FRONT_WING = build_closed_beziers([
    ((113, 82), (96, 58), (69, 40), (32, 34)),
    ((32, 34), (41, 43), (52, 49), (64, 53)),
    ((64, 53), (53, 50), (44, 50), (38, 52)),
    ((38, 52), (48, 60), (60, 65), (72, 68)),
    ((72, 68), (61, 67), (53, 68), (48, 70)),
    ((48, 70), (62, 79), (82, 88), (104, 92)),
    ((104, 92), (109, 89), (112, 85), (113, 82)),
], 14)

V5_FRONT_COVERT = build_closed_beziers([
    ((110, 83), (95, 66), (76, 53), (55, 46)),
    ((55, 46), (71, 57), (88, 70), (105, 87)),
    ((105, 87), (108, 85), (109, 84), (110, 83)),
], 12)

V5_BEAK = poly_bounds([(153.5, 69.0), (164.5, 72.0), (152.5, 74.8)])

V5_TOP_STAR = poly_bounds([
    (110.0, 12.0), (111.6, 16.0), (115.6, 17.6), (111.6, 19.2),
    (110.0, 23.2), (108.4, 19.2), (104.4, 17.6), (108.4, 16.0)
])

V5_OLIVE_STEM = (
    cubic_bezier((159, 72), (171, 73), (183, 66), (193, 53), 12)
    + [(193.0, 53.0)]
)

V5_OLIVE_LEAVES = [
    ((34.0, 197.0, 94.0, 255.0), build_closed_beziers([
        ((168, 70), (167, 64), (172, 59), (177, 59)),
        ((177, 59), (176, 65), (172, 69), (168, 70)),
    ], 10)),
    ((22.0, 163.0, 74.0, 255.0), build_closed_beziers([
        ((173, 72), (174, 78), (179, 82), (184, 82)),
        ((184, 82), (183, 76), (178, 73), (173, 72)),
    ], 10)),
    ((74.0, 222.0, 128.0, 255.0), build_closed_beziers([
        ((181, 65), (179, 59), (183, 53), (189, 52)),
        ((189, 52), (188, 58), (185, 63), (181, 65)),
    ], 10)),
    ((34.0, 197.0, 94.0, 255.0), build_closed_beziers([
        ((184, 69), (188, 74), (194, 75), (198, 72)),
        ((198, 72), (194, 68), (188, 67), (184, 69)),
    ], 10)),
    ((74.0, 222.0, 128.0, 255.0), build_closed_beziers([
        ((190, 56), (192, 50), (197, 46), (203, 47)),
        ((203, 47), (200, 53), (195, 56), (190, 56)),
    ], 10)),
]

V5_SUN_RAYS = [
    ((110, 30), (110, 44)), ((110, 116), (110, 130)),
    ((60, 80), (74, 80)), ((146, 80), (160, 80)),
    ((75, 45), (85, 55)), ((135, 105), (145, 115)),
    ((145, 45), (135, 55)), ((85, 105), (75, 115)),
]

# Smooth vector stroke glyphs in [0..1] x [0..1] cell
GLYPHS = {
    'H': [((0.1, 0.0), (0.1, 1.0)), ((0.9, 0.0), (0.9, 1.0)), ((0.1, 0.5), (0.9, 0.5))],
    'O': [((0.2, 0.0), (0.8, 0.0)), ((0.8, 0.0), (0.95, 0.2)), ((0.95, 0.2), (0.95, 0.8)), ((0.95, 0.8), (0.8, 1.0)),
          ((0.8, 1.0), (0.2, 1.0)), ((0.2, 1.0), (0.05, 0.8)), ((0.05, 0.8), (0.05, 0.2)), ((0.05, 0.2), (0.2, 0.0))],
    'P': [((0.1, 0.0), (0.1, 1.0)), ((0.1, 0.0), (0.78, 0.0)), ((0.78, 0.0), (0.92, 0.16)),
          ((0.92, 0.16), (0.92, 0.38)), ((0.92, 0.38), (0.78, 0.52)), ((0.78, 0.52), (0.1, 0.52))],
    'E': [((0.9, 0.0), (0.1, 0.0)), ((0.1, 0.0), (0.1, 1.0)), ((0.1, 1.0), (0.9, 1.0)), ((0.1, 0.5), (0.78, 0.5))],
    'L': [((0.15, 0.0), (0.15, 1.0)), ((0.15, 1.0), (0.9, 1.0))],
    'Y': [((0.08, 0.0), (0.5, 0.52)), ((0.92, 0.0), (0.5, 0.52)), ((0.5, 0.52), (0.5, 1.0))],
    'R': [((0.1, 0.0), (0.1, 1.0)), ((0.1, 0.0), (0.78, 0.0)), ((0.78, 0.0), (0.92, 0.15)),
          ((0.92, 0.15), (0.92, 0.36)), ((0.92, 0.36), (0.78, 0.5)), ((0.78, 0.5), (0.1, 0.5)), ((0.48, 0.5), (0.92, 1.0))],
    'I': [((0.22, 0.0), (0.78, 0.0)), ((0.5, 0.0), (0.5, 1.0)), ((0.22, 1.0), (0.78, 1.0))],
    'C': [((0.9, 0.15), (0.75, 0.0)), ((0.75, 0.0), (0.25, 0.0)), ((0.25, 0.0), (0.08, 0.2)),
          ((0.08, 0.2), (0.08, 0.8)), ((0.08, 0.8), (0.25, 1.0)), ((0.25, 1.0), (0.75, 1.0)), ((0.75, 1.0), (0.9, 0.85))],
    'S': [((0.88, 0.14), (0.72, 0.0)), ((0.72, 0.0), (0.24, 0.0)), ((0.24, 0.0), (0.1, 0.16)),
          ((0.1, 0.16), (0.1, 0.36)), ((0.1, 0.36), (0.25, 0.48)), ((0.25, 0.48), (0.75, 0.52)),
          ((0.75, 0.52), (0.92, 0.66)), ((0.92, 0.66), (0.92, 0.86)), ((0.92, 0.86), (0.74, 1.0)),
          ((0.74, 1.0), (0.24, 1.0)), ((0.24, 1.0), (0.08, 0.84))],
    'T': [((0.05, 0.0), (0.95, 0.0)), ((0.5, 0.0), (0.5, 1.0))],
    'V': [((0.08, 0.0), (0.5, 1.0)), ((0.92, 0.0), (0.5, 1.0))],
    'U': [((0.12, 0.0), (0.12, 0.8)), ((0.12, 0.8), (0.28, 1.0)), ((0.28, 1.0), (0.72, 1.0)),
          ((0.72, 1.0), (0.88, 0.8)), ((0.88, 0.8), (0.88, 0.0))],
    'A': [((0.08, 1.0), (0.5, 0.0)), ((0.5, 0.0), (0.92, 1.0)), ((0.22, 0.64), (0.78, 0.64))],
    'N': [((0.12, 1.0), (0.12, 0.0)), ((0.12, 0.0), (0.88, 1.0)), ((0.88, 1.0), (0.88, 0.0))],
    ' ': [],
}


def write_png(path, width, height, rgba_bytes):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    raw = bytearray()
    stride = width * 4
    for y in range(height):
        raw.append(0)
        raw.extend(rgba_bytes[y * stride:(y + 1) * stride])

    def chunk(tag, data):
        return (
            struct.pack(">I", len(data))
            + tag
            + data
            + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
        )

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    compressed = zlib.compress(bytes(raw), 9)
    png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", compressed) + chunk(b"IEND", b"")
    with open(path, "wb") as f:
        f.write(png)


def clamp(v, lo=0.0, hi=255.0):
    return lo if v < lo else (hi if v > hi else v)


def lerp(a, b, t):
    return a + (b - a) * t


def blend(dst, src, alpha):
    if alpha <= 0.0:
        return dst
    if alpha >= 1.0:
        return src
    return (
        lerp(dst[0], src[0], alpha),
        lerp(dst[1], src[1], alpha),
        lerp(dst[2], src[2], alpha),
        min(255.0, dst[3] + src[3] * alpha * (1.0 - dst[3] / 255.0)),
    )


def in_polygon(x, y, poly):
    inside = False
    n = len(poly)
    j = n - 1
    for i in range(n):
        xi, yi = poly[i]
        xj, yj = poly[j]
        if ((yi > y) != (yj > y)) and (x < (xj - xi) * (y - yi) / ((yj - yi) or 1e-9) + xi):
            inside = not inside
        j = i
    return inside


def dist_segment(px, py, ax, ay, bx, by):
    vx, vy = bx - ax, by - ay
    wx, wy = px - ax, py - ay
    c1 = wx * vx + wy * vy
    if c1 <= 0:
        return math.hypot(px - ax, py - ay)
    c2 = vx * vx + vy * vy
    if c2 <= c1:
        return math.hypot(px - bx, py - by)
    b = c1 / c2
    return math.hypot(px - (ax + b * vx), py - (ay + b * vy))


def in_ellipse(px, py, cx, cy, rx, ry, angle_deg=0.0):
    rad = math.radians(-angle_deg)
    ca, sa = math.cos(rad), math.sin(rad)
    dx, dy = px - cx, py - cy
    ux = dx * ca - dy * sa
    uy = dx * sa + dy * ca
    return (ux / rx) ** 2 + (uy / ry) ** 2 <= 1.0


def rounded_rect_sdf(px, py, x0, y0, x1, y1, r):
    cx = min(max(px, x0 + r), x1 - r)
    cy = min(max(py, y0 + r), y1 - r)
    return math.hypot(px - cx, py - cy) - r


def sample_vector_text(px, py, text, x0, y0, char_w, char_h, gap, stroke_r, color):
    stride = char_w + gap
    if py < y0 - stroke_r or py > y0 + char_h + stroke_r or px < x0 - stroke_r:
        return None
    idx = int((px - x0) // stride)
    if idx < 0 or idx >= len(text):
        return None
    lx = (px - x0) - idx * stride
    ly = py - y0
    if lx > char_w + stroke_r or lx < -stroke_r:
        return None
    segs = GLYPHS.get(text[idx].upper(), [])
    min_d = 1e9
    for (ax, ay), (bx, by) in segs:
        d = dist_segment(lx, ly, ax * char_w, ay * char_h, bx * char_w, by * char_h)
        if d < min_d:
            min_d = d
    if min_d <= stroke_r + 0.8:
        a = clamp((stroke_r + 0.8 - min_d) / 1.4, 0.0, 1.0)
        return (color[0], color[1], color[2], 255.0 * a), a
    return None


def in_bounded_poly(x, y, bpoly):
    minx, miny, maxx, maxy, poly = bpoly
    if x < minx or x > maxx or y < miny or y > maxy:
        return False
    return in_polygon(x, y, poly)


def sample_dove(nx, ny, base_col):
    col = base_col
    # Map normalized [0..1]^2 nicely onto V5 Emblema Radiante SVG space (centered around 114, 79)
    sx = 114.0 + (nx - 0.5) * 188.0
    sy = 79.0 + (ny - 0.5) * 188.0

    # Celestial halo glow & concentric ring seal centered at (110, 80)
    dx = sx - 110.0
    dy = sy - 80.0
    d_halo = math.hypot(dx, dy)
    if d_halo < 68.0:
        glow = (1.0 - d_halo / 68.0) ** 1.5
        col = blend(col, (20.0, 200.0, 255.0, 255.0), glow * 0.28)

    for (ax, ay), (bx, by) in V5_SUN_RAYS:
        if dist_segment(sx, sy, ax, ay, bx, by) <= 0.9:
            col = blend(col, (56.0, 189.0, 248.0, 255.0), 0.28)
            break

    if abs(d_halo - 51.0) <= 0.75:
        col = blend(col, (56.0, 189.0, 248.0, 255.0), 0.36)

    if abs(d_halo - 64.0) <= 1.05:
        ang = (math.degrees(math.atan2(dy, dx)) + 360.0) % 360.0
        if not ((18.0 < ang < 36.0) or (128.0 < ang < 146.0) or (235.0 < ang < 252.0)):
            col = blend(col, (140.0, 232.0, 255.0, 255.0), 0.72)

    if in_bounded_poly(sx, sy, V5_TOP_STAR):
        col = blend(col, (20.0, 200.0, 255.0, 255.0), 0.92)
    if math.hypot(sx - 110.0, sy - 144.0) <= 2.1:
        col = blend(col, (186.0, 230.0, 253.0, 255.0), 0.88)
    if math.hypot(sx - 46.0, sy - 80.0) <= 2.0:
        col = blend(col, (56.0, 189.0, 248.0, 255.0), 0.85)

    # Far wing + covert
    if in_bounded_poly(sx, sy, V5_FAR_WING):
        t = clamp((sy - 33.0) / 52.0, 0.0, 1.0)
        col = (lerp(186.0, 56.0, t), lerp(230.0, 189.0, t), lerp(253.0, 248.0, t), 255.0)
        if in_bounded_poly(sx, sy, V5_FAR_COVERT):
            col = blend(col, (224.0, 242.0, 254.0, 255.0), 0.45)

    # Fanned tail feathers
    if in_bounded_poly(sx, sy, V5_TAIL_TOP) or in_bounded_poly(sx, sy, V5_TAIL_BOT):
        col = (140.0, 214.0, 252.0, 255.0)
    if in_bounded_poly(sx, sy, V5_TAIL_MID):
        col = (240.0, 249.0, 255.0, 255.0)

    # Sculpted body, neck & head
    if in_bounded_poly(sx, sy, V5_BODY):
        t = clamp((sy - 61.0) / 52.0, 0.0, 1.0)
        col = (lerp(255.0, 224.0, t), lerp(255.0, 244.0, t), 255.0, 255.0)

    # Eye + specular catchlight
    if math.hypot(sx - 145.5, sy - 69.0) <= 2.2:
        col = (4.0, 16.0, 54.0, 255.0)
    if math.hypot(sx - 146.2, sy - 68.3) <= 0.75:
        col = (255.0, 255.0, 255.0, 255.0)

    # Golden Beak
    if in_bounded_poly(sx, sy, V5_BEAK):
        col = (251.0, 191.0, 36.0, 255.0)

    # Olive Branch stem + 5 tapered leaves
    if 157.0 <= sx <= 195.0 and 50.0 <= sy <= 76.0:
        for i in range(len(V5_OLIVE_STEM) - 1):
            p0, p1 = V5_OLIVE_STEM[i], V5_OLIVE_STEM[i + 1]
            if dist_segment(sx, sy, p0[0], p0[1], p1[0], p1[1]) <= 1.25:
                col = (21.0, 128.0, 61.0, 255.0)
                break
    for leaf_col, bpoly in V5_OLIVE_LEAVES:
        if in_bounded_poly(sx, sy, bpoly):
            col = leaf_col

    # Front wide arched wing + pure white covert sheen
    if in_bounded_poly(sx, sy, V5_FRONT_WING):
        t = clamp((sy - 34.0) / 58.0, 0.0, 1.0)
        col = (lerp(255.0, 212.0, t), lerp(255.0, 238.0, t), 255.0, 255.0)
        if in_bounded_poly(sx, sy, V5_FRONT_COVERT):
            col = blend(col, (255.0, 255.0, 255.0, 255.0), 0.75)

    return col


def render_icon(size, is_tv):
    buf = bytearray(size * size * 4)
    ss = 2
    margin = size * 0.06
    rad = size * 0.22
    for py in range(size):
        for px in range(size):
            r_acc = g_acc = b_acc = a_acc = 0.0
            for sy in range(ss):
                for sx in range(ss):
                    x = px + (sx + 0.5) / ss
                    y = py + (sy + 0.5) / ss
                    sdf = rounded_rect_sdf(x, y, margin, margin, size - margin, size - margin, rad)
                    if sdf > 1.0:
                        col = (0.0, 0.0, 0.0, 0.0)
                    else:
                        edge_a = clamp(1.0 - max(0.0, sdf), 0.0, 1.0)
                        dx = (x - size * 0.5) / (size * 0.5)
                        dy = (y - size * 0.46) / (size * 0.5)
                        dist = math.hypot(dx, dy)
                        glow = max(0.0, 1.0 - dist / 0.95)
                        col = (
                            lerp(3.0, 20.0, glow * glow * 0.7),
                            lerp(10.0, 120.0, glow * 0.85),
                            lerp(36.0, 220.0, glow * 0.9),
                            255.0,
                        )
                        if sdf > -size * 0.025:
                            col = blend(col, (20.0, 200.0, 255.0, 255.0), 0.55)

                        dove_scale = 0.80 if not is_tv else 0.72
                        nx = (x / size - (1.0 - dove_scale) * 0.5) / dove_scale
                        ny = (y / size - ((1.0 - dove_scale) * 0.5 if not is_tv else 0.035)) / dove_scale
                        if 0.0 <= nx <= 1.0 and 0.0 <= ny <= 1.0:
                            col = sample_dove(nx, ny, col)

                        if is_tv:
                            pill_sdf = rounded_rect_sdf(
                                x, y,
                                size * 0.27, size * 0.73,
                                size * 0.73, size * 0.89,
                                size * 0.06
                            )
                            if pill_sdf <= 0.0:
                                col = (20.0, 200.0, 255.0, 255.0)
                                cw = size * 0.11
                                ch = size * 0.095
                                gap = size * 0.04
                                tx = size * 0.5 - (2 * cw + gap) * 0.5
                                ty = size * 0.81 - ch * 0.5
                                hit = sample_vector_text(x, y, "TV", tx, ty, cw, ch, gap, max(1.0, size * 0.018), (3.0, 10.0, 36.0))
                                if hit:
                                    col = blend(col, hit[0], hit[1])

                        col = (col[0], col[1], col[2], col[3] * edge_a)

                    r_acc += col[0] * (col[3] / 255.0)
                    g_acc += col[1] * (col[3] / 255.0)
                    b_acc += col[2] * (col[3] / 255.0)
                    a_acc += col[3]

            n = ss * ss
            alpha = clamp(a_acc / n, 0.0, 255.0)
            idx = (py * size + px) * 4
            if alpha > 0.5:
                scale_rgb = 255.0 / alpha
                buf[idx]     = int(clamp(r_acc / n * scale_rgb))
                buf[idx + 1] = int(clamp(g_acc / n * scale_rgb))
                buf[idx + 2] = int(clamp(b_acc / n * scale_rgb))
                buf[idx + 3] = int(round(alpha))
            else:
                buf[idx:idx + 4] = b"\x00\x00\x00\x00"
    return bytes(buf)


def render_tv_banner(w=320, h=180):
    buf = bytearray(w * h * 4)
    for py in range(h):
        for px in range(w):
            dx = (px - w * 0.25) / (w * 0.7)
            dy = (py - h * 0.45) / (h * 0.75)
            dist = math.hypot(dx, dy)
            glow = max(0.0, 1.0 - dist)
            col = (
                lerp(3.0, 18.0, glow * glow * 0.8),
                lerp(10.0, 110.0, glow * 0.9),
                lerp(36.0, 215.0, glow * 0.95),
                255.0,
            )
            if px < 3 or px >= w - 3 or py < 3 or py >= h - 3:
                col = blend(col, (20.0, 200.0, 255.0, 255.0), 0.35)

            nx = (px - 14.0) / 124.0
            ny = (py - 28.0) / 124.0
            if 0.0 <= nx <= 1.0 and 0.0 <= ny <= 1.0:
                col = sample_dove(nx, ny, col)

            for args in [
                ("OPEN",   144, 34, 29, 40, 8, 3.6, (20.0, 200.0, 255.0)),
                ("LYRICS", 144, 92, 18, 28, 6, 2.5, (255.0, 255.0, 255.0)),
                ("CAST TV", 144, 136, 11, 14, 5, 1.5, (186.0, 230.0, 253.0)),
            ]:
                hit = sample_vector_text(px, py, *args)
                if hit:
                    col = blend(col, hit[0], hit[1])

            idx = (py * w + px) * 4
            buf[idx]     = int(clamp(col[0]))
            buf[idx + 1] = int(clamp(col[1]))
            buf[idx + 2] = int(clamp(col[2]))
            buf[idx + 3] = 255
    return bytes(buf)


def main():
    densities = [
        ("mipmap-mdpi", 48),
        ("mipmap-hdpi", 72),
        ("mipmap-xhdpi", 96),
        ("mipmap-xxhdpi", 144),
        ("mipmap-xxxhdpi", 192),
    ]
    for folder, sz in densities:
        write_png(
            os.path.join(ROOT, "tv-app", "res", folder, "ic_launcher.png"),
            sz, sz, render_icon(sz, is_tv=True)
        )
        write_png(
            os.path.join(ROOT, "mobile-app", "res", folder, "ic_launcher.png"),
            sz, sz, render_icon(sz, is_tv=False)
        )

    write_png(
        os.path.join(ROOT, "tv-app", "res", "drawable-xhdpi", "tv_banner.png"),
        320, 180, render_tv_banner(320, 180)
    )
    print("Generated smooth OpenLyrics Cast launcher icons and Android TV banner successfully.")


if __name__ == "__main__":
    main()
