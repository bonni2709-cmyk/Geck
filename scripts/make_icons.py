#!/usr/bin/env python3
"""Generates Geck Remote app icons (Android mipmaps, notification glyph, Windows .ico).

Run from the repo root:
    PYTHONPATH=.cache/py python3 scripts/make_icons.py

The artwork is drawn procedurally (supersampled 4x) so it is reproducible and
needs no binary design sources: a friendly emerald gecko on a dark rounded
square with a soft glow and a small "signal" arc for the remote-control theme.
"""
import math
import os

from PIL import Image, ImageDraw, ImageFilter

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ANDROID_RES = os.path.join(ROOT, "android", "res")
PC_ASSETS = os.path.join(ROOT, "pc", "assets")

S = 1024  # master canvas


def lerp(a, b, t):
    return a + (b - a) * t


def mix(c1, c2, t):
    return tuple(int(round(lerp(c1[i], c2[i], t))) for i in range(3))


def rounded_mask(size, radius, supersample=4):
    m = Image.new("L", (size * supersample, size * supersample), 0)
    d = ImageDraw.Draw(m)
    d.rounded_rectangle([0, 0, m.size[0] - 1, m.size[1] - 1], radius=radius * supersample, fill=255)
    return m.resize((size, size), Image.LANCZOS)


def radial_glow(size, center, radius, color, alpha_max):
    """Soft radial glow as an RGBA layer."""
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    px = img.load()
    cx, cy = center
    for y in range(size):
        for x in range(size):
            d = math.hypot(x - cx, y - cy) / radius
            if d < 1.0:
                a = int(alpha_max * (1.0 - d) ** 2)
                if a > 0:
                    px[x, y] = (color[0], color[1], color[2], a)
    return img


def vertical_gradient(size, top, bottom):
    img = Image.new("RGB", (size, size))
    px = img.load()
    for y in range(size):
        c = mix(top, bottom, y / max(1, size - 1))
        for x in range(size):
            px[x, y] = c
    return img


def draw_gecko_layer(size, color, eyes=True, pupil=(10, 16, 20)):
    """Top-down gecko silhouette: big round head with eyes, plump torso, splayed
    legs with three toes each, and a tapering tail curled to one side.

    Returns (layer, head_center, eye_radius, eye_dx).
    """
    ss = 4
    W = size * ss
    layer = Image.new("RGBA", (W, W), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)

    def P(u, v):
        return (u * W, v * W)

    def ellipse(cx, cy, rx, ry, fill=None):
        d.ellipse([(cx - rx) * W, (cy - ry) * W, (cx + rx) * W, (cy + ry) * W],
                  fill=fill if fill is not None else color)

    def thick_curve(pts, hw0, hw1):
        """Filled ribbon along pts with half-width tapering from hw0 to hw1."""
        n = len(pts)
        left, right = [], []
        for i, (x, y) in enumerate(pts):
            j = min(n - 1, i + 1)
            k = max(0, i - 1)
            dx = pts[j][0] - pts[k][0]
            dy = pts[j][1] - pts[k][1]
            L = math.hypot(dx, dy) or 1.0
            nx, ny = -dy / L, dx / L
            t = i / (n - 1)
            hw = hw0 + (hw1 - hw0) * t
            left.append(P(x + nx * hw, y + ny * hw))
            right.append(P(x - nx * hw, y - ny * hw))
        d.polygon(left + right[::-1], fill=color)

    def bez(p0, p1, p2, p3, n=72):
        out = []
        for i in range(n + 1):
            t = i / n
            mt = 1 - t
            out.append((mt**3 * p0[0] + 3 * mt**2 * t * p1[0] + 3 * mt * t**2 * p2[0] + t**3 * p3[0],
                        mt**3 * p0[1] + 3 * mt**2 * t * p1[1] + 3 * mt * t**2 * p2[1] + t**3 * p3[1]))
        return out

    # ---- tail: starts at the lower torso, sweeps left and curls back up ----
    tail = bez((0.455, 0.685), (0.36, 0.80), (0.14, 0.78), (0.135, 0.60)) + \
           bez((0.135, 0.60), (0.132, 0.50), (0.20, 0.43), (0.29, 0.45))[1:]
    thick_curve(tail, 0.085, 0.012)
    # round tip
    ellipse(tail[-1][0], tail[-1][1], 0.014, 0.014)

    # ---- torso: soft vertical oval ----
    ellipse(0.50, 0.56, 0.148, 0.175)
    # neck bridging torso and head
    d.rectangle([(0.50 - 0.095) * W, 0.38 * W, (0.50 + 0.095) * W, 0.50 * W], fill=color)

    # ---- legs: thick tapered limbs rooted inside the torso ----
    def leg(root, angle_deg, length, w_root, w_foot, toe_len):
        rx, ry = root
        a = math.radians(angle_deg)
        ux, uy = math.cos(a), math.sin(a)
        px, py = -uy, ux
        ex, ey = rx + ux * length, ry + uy * length
        d.polygon([P(rx + px * w_root, ry + py * w_root), P(rx - px * w_root, ry - py * w_root),
                   P(ex - px * w_foot, ey - py * w_foot), P(ex + px * w_foot, ey + py * w_foot)], fill=color)
        # foot pad
        ellipse(ex, ey, w_foot * 1.1, w_foot * 1.1)
        # three toes fanning from the foot, each with a rounded tip
        for da in (-34, 0, 34):
            ta = math.radians(angle_deg + da)
            fx, fy = ex + math.cos(ta) * toe_len, ey + math.sin(ta) * toe_len
            tx0, ty0 = ex + ux * w_foot * 0.35, ey + uy * w_foot * 0.35
            w = w_foot * 0.72
            pxn, pyn = -math.sin(ta), math.cos(ta)
            d.polygon([P(tx0 + pxn * w, ty0 + pyn * w), P(tx0 - pxn * w, ty0 - pyn * w),
                       P(fx - pxn * w * 0.85, fy - pyn * w * 0.85), P(fx + pxn * w * 0.85, fy + pyn * w * 0.85)],
                      fill=color)
            ellipse(fx, fy, w * 0.92, w * 0.92)

    # front limbs from the shoulders, pointing up-and-out
    leg((0.395, 0.465), -152, 0.150, 0.052, 0.030, 0.085)
    leg((0.605, 0.465), -28, 0.150, 0.052, 0.030, 0.085)
    # rear limbs from the hips, pointing down-and-out
    leg((0.385, 0.640), 148, 0.155, 0.056, 0.030, 0.085)
    leg((0.615, 0.640), 32, 0.155, 0.056, 0.030, 0.085)

    # ---- head: friendly wide dome ----
    hx, hy = 0.50, 0.285
    ellipse(hx, hy, 0.170, 0.150)

    head_center = P(hx, hy)
    eye_r = 0.050 * W
    eye_dx = 0.068 * W
    if eyes:
        ey = hy * W - 0.012 * W
        for sgn in (-1, 1):
            cx = hx * W + sgn * eye_dx
            d.ellipse([cx - eye_r, ey - eye_r, cx + eye_r, ey + eye_r], fill=(245, 252, 249, 255))
            pr = eye_r * 0.54
            px = cx + sgn * eye_r * 0.10
            d.ellipse([px - pr, ey - pr * 0.98, px + pr, ey + pr * 0.98], fill=pupil + (255,))
            gr = pr * 0.36
            d.ellipse([px - pr * 0.42 - gr, ey - pr * 0.46 - gr, px - pr * 0.42 + gr, ey - pr * 0.46 + gr],
                      fill=(255, 255, 255, 235))

    return layer.resize((size, size), Image.LANCZOS), head_center, eye_r, eye_dx


def render_launcher(size):
    """Full app icon at `size` px."""
    ss = 2
    W = size * ss
    canvas = Image.new("RGBA", (W, W), (0, 0, 0, 0))

    # 1. dark rounded-square plate with a diagonal emerald glow
    plate = vertical_gradient(W, (17, 40, 48), (8, 17, 23)).convert("RGBA")
    glow = radial_glow(W, (W * 0.24, W * 0.86), W * 0.72, (60, 220, 160), 150)
    plate.alpha_composite(glow)
    glow2 = radial_glow(W, (W * 0.86, W * 0.10), W * 0.55, (58, 150, 220), 70)
    plate.alpha_composite(glow2)
    canvas.alpha_composite(plate)

    # 2. subtle inner border ring
    border = Image.new("RGBA", (W, W), (0, 0, 0, 0))
    bd = ImageDraw.Draw(border)
    bd.rounded_rectangle([W * 0.012, W * 0.012, W * 0.988, W * 0.988], radius=W * 0.225,
                         outline=(255, 255, 255, 46), width=max(2, int(W * 0.009)))
    canvas.alpha_composite(border)

    # 3. gecko with a soft emerald glow + drop shadow, gradient tinted
    top_col = (150, 250, 205)
    bot_col = (30, 185, 130)
    # gradient fill through the silhouette mask
    grad = Image.new("RGBA", (W, W))
    gp = grad.load()
    for y in range(W):
        c = mix(top_col, bot_col, y / max(1, W - 1))
        for x in range(W):
            gp[x, y] = (c[0], c[1], c[2], 255)

    # coloured silhouette (keep eyes/pupils from the drawn layer)
    coloured, _, _, _ = draw_gecko_layer(W, (255, 255, 255), eyes=False)
    sil_mask = coloured.split()[3]
    # shadow under the gecko
    shadow = Image.new("RGBA", (W, W), (0, 0, 0, 0))
    shadow.paste(Image.new("RGBA", (W, W), (0, 0, 0, 120)), (0, 0), sil_mask)
    shadow = shadow.filter(ImageFilter.GaussianBlur(W * 0.022))
    shift = int(W * 0.022)
    shifted = Image.new("RGBA", (W, W), (0, 0, 0, 0))
    shifted.paste(shadow, (0, shift))
    canvas.alpha_composite(shifted)

    halo = Image.new("RGBA", (W, W), (0, 0, 0, 0))
    halo.paste(Image.new("RGBA", (W, W), (70, 235, 170, 95)), (0, 0), sil_mask)
    halo = halo.filter(ImageFilter.GaussianBlur(W * 0.035))
    canvas.alpha_composite(halo)

    body = Image.new("RGBA", (W, W), (0, 0, 0, 0))
    body.paste(grad, (0, 0), sil_mask)
    canvas.alpha_composite(body)

    # 4. eyes on top, with the glossy glints
    eyes_layer, head_c, eye_r, eye_dx = draw_gecko_layer_eyes_only(W)
    canvas.alpha_composite(eyes_layer)

    # 5. specular highlight on the head
    spec = Image.new("RGBA", (W, W), (0, 0, 0, 0))
    sd = ImageDraw.Draw(spec)
    sd.ellipse([head_c[0] - W * 0.105, head_c[1] - W * 0.115, head_c[0] - W * 0.015, head_c[1] - W * 0.058],
               fill=(255, 255, 255, 66))
    spec = spec.filter(ImageFilter.GaussianBlur(W * 0.014))
    canvas.alpha_composite(spec)

    # 6. small "signal" arcs top-right (remote control theme)
    sig = Image.new("RGBA", (W, W), (0, 0, 0, 0))
    sgd = ImageDraw.Draw(sig)
    cx, cy = W * 0.855, W * 0.135
    for i, r in enumerate((0.050, 0.086, 0.122)):
        rr = W * r
        sgd.arc([cx - rr, cy - rr, cx + rr, cy + rr], start=100, end=200,
                fill=(160, 250, 215, 210 - i * 45), width=max(2, int(W * 0.016)))
    sgd.ellipse([cx - W * 0.015, cy - W * 0.015, cx + W * 0.015, cy + W * 0.015], fill=(190, 255, 225, 235))
    canvas.alpha_composite(sig)

    # 7. mask to a rounded square and downsample
    mask = rounded_mask(W, int(W * 0.225), supersample=1)
    out = Image.new("RGBA", (W, W), (0, 0, 0, 0))
    out.paste(canvas, (0, 0), mask)
    return out.resize((size, size), Image.LANCZOS)


def draw_gecko_layer_eyes_only(W):
    """Only the two eyes (so they sit above the body gradient)."""
    img = Image.new("RGBA", (W, W), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    hx, hy = 0.50, 0.285
    eye_r = 0.050 * W
    eye_dx = 0.068 * W
    ey = hy * W - 0.012 * W
    for sgn in (-1, 1):
        cx = hx * W + sgn * eye_dx
        d.ellipse([cx - eye_r, ey - eye_r, cx + eye_r, ey + eye_r], fill=(247, 253, 250, 255))
        pr = eye_r * 0.56
        px = cx + sgn * eye_r * 0.10
        d.ellipse([px - pr, ey - pr, px + pr, ey + pr], fill=(9, 20, 24, 255))
        gr = pr * 0.38
        d.ellipse([px - pr * 0.42 - gr, ey - pr * 0.50 - gr, px - pr * 0.42 + gr, ey - pr * 0.50 + gr],
                  fill=(255, 255, 255, 240))
    return img, (hx * W, hy * W), eye_r, eye_dx


def render_notification(size):
    """Android status-bar glyph: pure white silhouette on transparency (24dp grid)."""
    ss = 4
    W = size * ss
    layer = Image.new("RGBA", (W, W), (0, 0, 0, 0))
    # inset a bit so the glyph has the usual 24dp safe margin
    inner = int(W * 0.86)
    off = (W - inner) // 2
    g, _, _, _ = draw_gecko_layer(inner, (255, 255, 255, 255), eyes=False)
    layer.alpha_composite(g, (off, off))
    return layer.resize((size, size), Image.LANCZOS)


def main():
    launcher_sizes = {
        "mipmap-mdpi": 48,
        "mipmap-hdpi": 72,
        "mipmap-xhdpi": 96,
        "mipmap-xxhdpi": 144,
        "mipmap-xxxhdpi": 192,
    }
    # master at 1024 for reference / ico
    master = render_launcher(1024)
    for folder, px in launcher_sizes.items():
        d = os.path.join(ANDROID_RES, folder)
        os.makedirs(d, exist_ok=True)
        img = master.resize((px, px), Image.LANCZOS)
        img.save(os.path.join(d, "ic_launcher.png"), optimize=True)
        print("wrote", os.path.join(d, "ic_launcher.png"), img.size)

    if os.path.isdir(os.path.join(ANDROID_RES, "mipmap-anydpi-v26")):
        pass  # no adaptive icon xml in this project (plain PNG mipmaps)

    stat_sizes = {
        "drawable-mdpi": 24,
        "drawable-hdpi": 36,
        "drawable-xhdpi": 48,
        "drawable-xxhdpi": 72,
        "drawable-xxxhdpi": 96,
    }
    for folder, px in stat_sizes.items():
        d = os.path.join(ANDROID_RES, folder)
        os.makedirs(d, exist_ok=True)
        img = render_notification(px)
        img.save(os.path.join(d, "ic_stat_geck.png"), optimize=True)
        print("wrote", os.path.join(d, "ic_stat_geck.png"), img.size)

    os.makedirs(PC_ASSETS, exist_ok=True)
    ico_path = os.path.join(PC_ASSETS, "geck.ico")
    ico_sizes = [(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)]
    master.save(ico_path, format="ICO", sizes=ico_sizes)
    print("wrote", ico_path, os.path.getsize(ico_path), "bytes")


if __name__ == "__main__":
    main()
