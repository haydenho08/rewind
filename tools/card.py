"""Draws docs/media/rewind-card.png: the project card for a portfolio site (1600x900).

The right half illustrates lag compensation, the idea the name comes from. Needs Pillow and
the Segoe UI fonts that ship with Windows. Run: python tools/card.py
"""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont, ImageFilter, ImageChops
import math
S = 2                      # supersample, then downscale for smooth edges
W, H = 1600, 900
F = "C:/Windows/Fonts/"
def font(name, size): return ImageFont.truetype(F + name, size * S)
def P(*v): return tuple(int(round(x * S)) for x in v)

BG = (11, 14, 19); PANEL = (17, 21, 28); GRID = (28, 35, 46); EDGE = (35, 43, 56)
TEXT = (213, 219, 229); MUTED = (139, 150, 168); GOLD = (255, 209, 102)
GREEN = (90, 209, 122); PURPLE = (166, 91, 224); RED = (255, 77, 109); BLUE = (77, 163, 255); GREY = (154, 164, 178)

img = Image.new("RGB", P(W, H), BG)
d = ImageDraw.Draw(img)

# ---- right: the arena with the rewind scene ----
ax0, ay0, ax1, ay1 = 820, 90, 1510, 810
d.rounded_rectangle(P(ax0, ay0, ax1, ay1), radius=18 * S, fill=PANEL, outline=EDGE, width=2 * S)
for x in range(ax0 + 40, ax1, 46): d.line(P(x, ay0 + 2, x, ay1 - 2), fill=GRID, width=S)
for y in range(ay0 + 40, ay1, 46): d.line(P(ax0 + 2, y, ax1 - 2, y), fill=GRID, width=S)

R = 26
shooter = (960, 560)
seen = (1300, 330)            # where the shooter saw the target (= where the server rewinds it)
now = (1395, 470)             # where the target really is now
# target's path: from seen to now, faint dots
for i in range(1, 12):
    t = i / 12
    x = seen[0] + (now[0] - seen[0]) * t; y = seen[1] + (now[1] - seen[1]) * t
    r = 3 + 2 * t
    d.ellipse(P(x - r, y - r, x + r, y + r), fill=(70, 78, 92))

def ring(c, color, width=3, dash=None, grow=0):
    x, y = c
    R2 = R + grow
    if dash is None:
        d.ellipse(P(x - R2, y - R2, x + R2, y + R2), outline=color, width=width * S); return
    for a in range(0, 360, dash * 2):
        d.arc(P(x - R2, y - R2, x + R2, y + R2), a, a + dash, fill=color, width=width * S)

# glow under the tracer
glow = Image.new("RGB", img.size, (0, 0, 0)); g = ImageDraw.Draw(glow)
g.line(P(*shooter, seen[0] - 18, seen[1] + 12), fill=(120, 95, 30), width=14 * S)
glow = glow.filter(ImageFilter.GaussianBlur(10 * S))
img = ImageChops.add(img, glow)
d = ImageDraw.Draw(img)

d.line(P(*shooter, seen[0] - 18, seen[1] + 12), fill=(255, 236, 140), width=4 * S)  # tracer, own shot colour
ring(seen, RED, 4, dash=14, grow=9)          # what you saw
ring(seen, BLUE, 3)                  # server rewound hitbox
ring(now, GREY, 3, dash=10)          # where they are now
d.ellipse(P(now[0] - R + 4, now[1] - R + 4, now[0] + R - 4, now[1] + R - 4), fill=PURPLE)

# shooter
x, y = shooter
d.ellipse(P(x - R, y - R, x + R, y + R), fill=GREEN, outline=(255, 255, 255), width=3 * S)
# another opponent for life
ox, oy = 1150, 700
d.ellipse(P(ox - R, oy - R, ox + R, oy + R), fill=PURPLE)

# rewind arrow: a curve from where the target is now back to where it was seen
p0 = (now[0] + 22, now[1] - 34); p2 = (seen[0] + 44, seen[1] - 14); c1 = (now[0] + 80, seen[1] - 30)
pts = []
for k in range(41):
    t = k / 40
    pts.append(((1-t)**2*p0[0] + 2*(1-t)*t*c1[0] + t*t*p2[0], (1-t)**2*p0[1] + 2*(1-t)*t*c1[1] + t*t*p2[1]))
d.line([P(*q) for q in pts], fill=GOLD, width=3 * S, joint="curve")
tx, ty = p2[0] - pts[-3][0], p2[1] - pts[-3][1]; L = math.hypot(tx, ty); tx, ty = tx / L, ty / L
nx, ny = -ty, tx
tip = (p2[0] + tx * 6, p2[1] + ty * 6)
d.polygon([P(*tip), P(p2[0] - tx * 14 + nx * 8, p2[1] - ty * 14 + ny * 8), P(p2[0] - tx * 14 - nx * 8, p2[1] - ty * 14 - ny * 8)], fill=GOLD)

lab = font("segoeuib.ttf", 17); small = font("segoeui.ttf", 16)
d.text(P(1352, 246), "server rewinds\n100 ms", font=lab, fill=GOLD)
def legend(y, color, text, dash=False):
    x = ax0 + 34
    if dash:
        for a in range(0, 360, 40): d.arc(P(x - 9, y - 9, x + 9, y + 9), a, a + 20, fill=color, width=3 * S)
    else:
        d.ellipse(P(x - 9, y - 9, x + 9, y + 9), outline=color, width=3 * S)
    d.text(P(x + 20, y - 11), text, font=small, fill=TEXT)
legend(ay0 + 40, RED, "what you saw", dash=True)
legend(ay0 + 72, BLUE, "where the server checks the hit")
legend(ay0 + 104, GREY, "where they really are now", dash=True)

# ---- left: words ----
x0 = 90
d.text(P(x0, 120), "MULTIPLAYER NETCODE", font=font("segoeuib.ttf", 20), fill=GOLD)
d.text(P(x0 - 6, 140), "Rewind", font=font("segoeuib.ttf", 140), fill=(255, 255, 255))
body = font("segoeui.ttf", 27)
for i, line in enumerate(["A real-time browser arena on an authoritative",
                          "Java server, with client-side prediction, entity",
                          "interpolation and lag compensation."]):
    d.text(P(x0, 340 + i * 40), line, font=body, fill=TEXT)

stats = [("<33 ms", "input lag at 150 ms ping", "(from ~207 ms)"),
         ("17×", "less bandwidth with", "delta snapshots"),
         ("512", "players on one server", "at 6% CPU")]
big = font("segoeuib.ttf", 46); cap = font("segoeui.ttf", 19)
for i, (n, a, b) in enumerate(stats):
    sx = x0 + i * 225
    d.text(P(sx, 520), n, font=big, fill=(255, 255, 255))
    d.text(P(sx, 584), a, font=cap, fill=MUTED)
    d.text(P(sx, 608), b, font=cap, fill=MUTED)

chipf = font("segoeuib.ttf", 18); cx = x0
for t in ["Java 21", "Netty", "TypeScript", "Canvas", "Docker", "CI"]:
    w = d.textlength(t, font=chipf) / S + 30
    d.rounded_rectangle(P(cx, 720, cx + w, 760), radius=20 * S, fill=(21, 26, 35), outline=EDGE, width=2 * S)
    d.text(P(cx + 15, 728), t, font=chipf, fill=TEXT)
    cx += w + 10

out = img.resize((W, H), Image.LANCZOS)
OUT = Path(__file__).resolve().parents[1] / "docs" / "media" / "rewind-card.png"
out.save(OUT, optimize=True)
print(OUT)
